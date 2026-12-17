package com.mtx.dataplatform.ingestion.outbox;

import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Publishes committed Outbox rows. The legacy route remains drainable during rolling migration;
 * new intake records are validated and sent only through the accepted-record v1 contract.
 */
@Component
public class IngestionOutboxPublisher {
    private final IngestionOutboxStore store;
    private final KafkaTemplate<String, byte[]> kafka;
    private final EventPayloadSchemaRegistry schemaRegistry;
    private final boolean enabled;
    private final Duration leaseDuration;
    private final Duration sendTimeout;
    private final int batchSize;
    private final String acceptedRecordTopic;
    private final String legacyBusinessEventTopic;

    public IngestionOutboxPublisher(IngestionOutboxStore store, KafkaTemplate<String, byte[]> kafka,
            EventPayloadSchemaRegistry schemaRegistry,
            @Value("${ingestion.outbox.publisher.enabled:true}") boolean enabled,
            @Value("${ingestion.outbox.publisher.lease-duration:30s}") Duration leaseDuration,
            @Value("${ingestion.outbox.publisher.send-timeout:10s}") Duration sendTimeout,
            @Value("${ingestion.outbox.publisher.batch-size:20}") int batchSize,
            @Value("${ingestion.kafka.record-accepted-topic:dp.ingestion.record-accepted.v1}") String acceptedRecordTopic,
            @Value("${ingestion.kafka.legacy-business-event-topic:dp.ingestion.business-event.v1}") String legacyBusinessEventTopic) {
        this.store = store;
        this.kafka = kafka;
        this.schemaRegistry = schemaRegistry;
        this.enabled = enabled;
        this.leaseDuration = leaseDuration;
        this.sendTimeout = sendTimeout;
        this.batchSize = batchSize;
        this.acceptedRecordTopic = acceptedRecordTopic;
        this.legacyBusinessEventTopic = legacyBusinessEventTopic;
        if (batchSize < 1) throw new IllegalArgumentException("INGESTION_OUTBOX_BATCH_SIZE_INVALID");
    }

    @Scheduled(fixedDelayString = "${ingestion.outbox.publisher.poll-delay:1000}")
    public void publishPending() {
        if (!enabled) return;
        for (int i = 0; i < batchSize; i++) {
            IngestionOutboxStore.Claim claim = store.claimNext(leaseDuration);
            if (claim == null) return;
            try {
                EventPayloadSchemaRegistry.ValidatedEvent event = schemaRegistry.validate(claim.eventPayload());
                validateRoute(claim, event);
                ProducerRecord<String, byte[]> record = new ProducerRecord<>(claim.topic(), claim.kafkaKey(),
                        claim.eventPayload().getBytes(StandardCharsets.UTF_8));
                add(record, "eventId", event.eventId());
                add(record, "eventType", event.eventType());
                add(record, "schemaVersion", Integer.toString(event.schemaVersion()));
                add(record, "correlationId", event.correlationId());
                add(record, "content-type", "application/json; charset=utf-8");
                var metadata = kafka.send(record).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS)
                        .getRecordMetadata();
                store.markPublished(claim, metadata.partition(), metadata.offset());
            } catch (EventPayloadSchemaRegistry.ContractValidationException exception) {
                store.markQuarantined(claim, exception.errorCode());
            } catch (Exception exception) {
                store.markRetry(claim, safeErrorCode(exception));
            }
        }
    }

    private void validateRoute(IngestionOutboxStore.Claim claim,
            EventPayloadSchemaRegistry.ValidatedEvent event) {
        var payload = event.payload();
        boolean identityMatches = claim.eventId().equals(event.eventId())
                && claim.correlationId().equals(event.correlationId());
        if (!identityMatches) throw routeMismatch();

        if ("ingestion.record.accepted".equals(event.eventType())) {
            String recordId = payload.path("ingestionRecordId").asText();
            String expectedSubject = "ingestion-record/" + recordId;
            String expectedRef = expectedSubject + "/raw-payload";
            if (!acceptedRecordTopic.equals(claim.topic())
                    || !recordId.equals(claim.kafkaKey())
                    || !expectedSubject.equals(event.subject())
                    || !expectedRef.equals(payload.path("rawPayloadRef").asText())) {
                throw routeMismatch();
            }
            return;
        }

        // Existing committed Outbox rows are allowed to drain on their original route unchanged.
        String sourceId = payload.path("sourceId").asText();
        String sourceEventId = payload.path("sourceEventId").asText();
        String expectedLegacySubject = "source/" + sourceId + "/event/" + sourceEventId;
        if (!legacyBusinessEventTopic.equals(claim.topic())
                || !claim.kafkaKey().equals(sourceId)
                || !expectedLegacySubject.equals(event.subject())) {
            throw routeMismatch();
        }
    }

    private static EventPayloadSchemaRegistry.ContractValidationException routeMismatch() {
        return new EventPayloadSchemaRegistry.ContractValidationException(
                "INGESTION_OUTBOX_IDENTITY_OR_ROUTE_MISMATCH");
    }

    private static void add(ProducerRecord<String, byte[]> record, String name, String value) {
        record.headers().add(new RecordHeader(name, value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String safeErrorCode(Exception exception) {
        Throwable cause = exception;
        while (cause.getCause() != null) cause = cause.getCause();
        String name = cause.getClass().getSimpleName().toUpperCase();
        return name.matches("[A-Z][A-Z0-9_]{0,127}") ? name : "KAFKA_PUBLISH_FAILED";
    }
}
