package com.mtx.dataplatform.ingestion.event;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.PlatformEventEnvelope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Owns the intake transaction: immutable raw evidence and its Kafka publication intent
 * are committed together. Kafka is never called from this request transaction.
 */
@Service
public class IngestionEventService {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper objectMapper;
    private final int maxPayloadBytes;
    private final String topic;

    public IngestionEventService(JdbcTemplate jdbc, TransactionTemplate transactions,
            ObjectMapper objectMapper,
            @Value("${ingestion.event.max-payload-bytes:1048576}") int maxPayloadBytes,
            @Value("${ingestion.kafka.record-accepted-topic:dp.ingestion.record-accepted.v1}") String topic) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.objectMapper = objectMapper;
        this.maxPayloadBytes = maxPayloadBytes;
        this.topic = topic;
        if (maxPayloadBytes < 1) throw new IllegalArgumentException("INGESTION_MAX_PAYLOAD_BYTES_INVALID");
        if (topic == null || topic.isBlank()) throw new IllegalArgumentException("INGESTION_KAFKA_TOPIC_REQUIRED");
    }

    public IngestionReceipt ingest(String sourceId, String sourceInstanceId, String sourceEventId,
            BusinessEventType eventType, Instant occurredAt, String contentType,
            String correlationId, byte[] rawPayload) {
        requireIdentifier(sourceId, "SOURCE_ID_INVALID");
        requireIdentifier(sourceInstanceId, "SOURCE_INSTANCE_ID_INVALID");
        requireIdentifier(sourceEventId, "SOURCE_EVENT_ID_INVALID");
        if (eventType == null) throw new IllegalArgumentException("BUSINESS_EVENT_TYPE_REQUIRED");
        if (occurredAt == null) throw new IllegalArgumentException("OCCURRED_AT_REQUIRED");
        if (!"application/json".equalsIgnoreCase(baseContentType(contentType))) {
            throw new IllegalArgumentException("CONTENT_TYPE_UNSUPPORTED");
        }
        if (rawPayload == null || rawPayload.length == 0 || rawPayload.length > maxPayloadBytes) {
            throw new IllegalArgumentException("PAYLOAD_SIZE_INVALID");
        }
        String normalizedCorrelationId = correlationId == null || correlationId.isBlank()
                ? UUID.randomUUID().toString() : correlationId.trim();
        requireIdentifier(normalizedCorrelationId, "CORRELATION_ID_INVALID");

        final JsonNode rawPayloadNode;
        try {
            rawPayloadNode = objectMapper.readTree(rawPayload);
        } catch (java.io.IOException exception) {
            throw new IllegalArgumentException("PAYLOAD_JSON_INVALID");
        }
        if (rawPayloadNode == null || !rawPayloadNode.isObject()) {
            throw new IllegalArgumentException("PAYLOAD_JSON_OBJECT_REQUIRED");
        }

        String digest = sha256(rawPayload);
        Instant receivedAt = Instant.now();
        try {
            return transactions.execute(status -> ingestInTransaction(sourceId, sourceInstanceId,
                    sourceEventId, eventType, occurredAt, baseContentType(contentType),
                    normalizedCorrelationId, rawPayload, rawPayloadNode, digest, receivedAt));
        } catch (DataAccessException race) {
            // A concurrent request may win the unique idempotency key after our initial lookup.
            ExistingRecord winner = findExisting(sourceId, sourceInstanceId, sourceEventId, eventType);
            if (winner == null) throw race;
            return receiptOrConflict(winner, sourceId, sourceInstanceId, sourceEventId, eventType, digest);
        }
    }

    private IngestionReceipt ingestInTransaction(String sourceId, String sourceInstanceId,
            String sourceEventId, BusinessEventType eventType, Instant occurredAt, String contentType,
            String correlationId, byte[] rawPayload, JsonNode rawPayloadNode, String digest, Instant receivedAt) {
        ExistingRecord existing = findExistingForUpdate(sourceId, sourceInstanceId, sourceEventId, eventType);
        if (existing != null) {
            return receiptOrConflict(existing, sourceId, sourceInstanceId, sourceEventId, eventType, digest);
        }

        String ingestionId = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();
        String rawPayloadRef = "ingestion-record/" + ingestionId + "/raw-payload";
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ingestionRecordId", ingestionId);
        payload.put("sourceId", sourceId);
        payload.put("sourceInstanceId", sourceInstanceId);
        payload.put("sourceEventId", sourceEventId);
        payload.put("payloadSha256", digest);
        payload.put("rawPayloadRef", rawPayloadRef);

        PlatformEventEnvelope<Map<String, Object>> envelope = new PlatformEventEnvelope<>(
                eventId, "ingestion.record.accepted", 1, occurredAt, receivedAt,
                "ingestion", "ingestion-record/" + ingestionId,
                correlationId, null, payload);
        final String serializedEnvelope;
        try {
            serializedEnvelope = objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("INGESTION_EVENT_SERIALIZATION_FAILED", exception);
        }

        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO ingestion_record (
                        ingestion_id, event_id, source_id, source_instance_id, business_event_type, source_event_id,
                        occurred_at, received_at, content_type, raw_payload, payload_sha256,
                        correlation_id, record_status, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACCEPTED', UTC_TIMESTAMP(6))
                    """);
            statement.setString(1, ingestionId);
            statement.setString(2, eventId);
            statement.setString(3, sourceId);
            statement.setString(4, sourceInstanceId);
            statement.setString(5, eventType.name());
            statement.setString(6, sourceEventId);
            statement.setTimestamp(7, Timestamp.from(occurredAt));
            statement.setTimestamp(8, Timestamp.from(receivedAt));
            statement.setString(9, contentType);
            statement.setBytes(10, rawPayload);
            statement.setString(11, digest);
            statement.setString(12, correlationId);
            return statement;
        });

        jdbc.update("""
                INSERT INTO ingestion_event_outbox (
                    event_id, topic, kafka_key, correlation_id, event_payload, delivery_status,
                    attempt_count, next_attempt_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, 'PENDING', 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, eventId, topic, ingestionId, correlationId, serializedEnvelope);

        return new IngestionReceipt(ingestionId, eventId, sourceId, sourceInstanceId, sourceEventId,
                eventType.name(), receivedAt, false);
    }

    /** Resolves the logical rawPayloadRef without exposing physical storage addresses. */
    public RawPayload loadRawPayload(String ingestionRecordId) {
        return jdbc.query("""
                SELECT raw_payload, content_type, payload_sha256
                FROM ingestion_record WHERE ingestion_id = ?
                """, rs -> rs.next()
                ? new RawPayload(rs.getBytes("raw_payload"), rs.getString("content_type"), rs.getString("payload_sha256"))
                : null, ingestionRecordId);
    }

    private ExistingRecord findExistingForUpdate(String sourceId, String sourceInstanceId,
            String sourceEventId, BusinessEventType eventType) {
        return jdbc.query("""
                SELECT ingestion_id, event_id, payload_sha256, received_at
                FROM ingestion_record
                WHERE source_id = ? AND source_instance_id = ? AND source_event_id = ? AND business_event_type = ?
                FOR UPDATE
                """, rs -> rs.next() ? new ExistingRecord(rs.getString("ingestion_id"), rs.getString("event_id"),
                rs.getString("payload_sha256"), rs.getTimestamp("received_at").toInstant()) : null,
                sourceId, sourceInstanceId, sourceEventId, eventType.name());
    }

    private ExistingRecord findExisting(String sourceId, String sourceInstanceId,
            String sourceEventId, BusinessEventType eventType) {
        return jdbc.query("""
                SELECT ingestion_id, event_id, payload_sha256, received_at
                FROM ingestion_record
                WHERE source_id = ? AND source_instance_id = ? AND source_event_id = ? AND business_event_type = ?
                """, rs -> rs.next() ? new ExistingRecord(rs.getString("ingestion_id"), rs.getString("event_id"),
                rs.getString("payload_sha256"), rs.getTimestamp("received_at").toInstant()) : null,
                sourceId, sourceInstanceId, sourceEventId, eventType.name());
    }

    private static IngestionReceipt receiptOrConflict(ExistingRecord existing, String sourceId,
            String sourceInstanceId, String sourceEventId, BusinessEventType eventType, String digest) {
        if (!existing.payloadSha256().equals(digest)) throw new IngestionConflictException();
        return new IngestionReceipt(existing.ingestionId(), existing.eventId(), sourceId, sourceInstanceId,
                sourceEventId, eventType.name(), existing.receivedAt(), true);
    }

    private static String baseContentType(String contentType) {
        if (contentType == null) return "";
        int separator = contentType.indexOf(';');
        return (separator < 0 ? contentType : contentType.substring(0, separator))
                .trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static void requireIdentifier(String value, String errorCode) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException(errorCode);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private record ExistingRecord(String ingestionId, String eventId, String payloadSha256, Instant receivedAt) {}
    public record RawPayload(byte[] bytes, String contentType, String sha256) {}
}
