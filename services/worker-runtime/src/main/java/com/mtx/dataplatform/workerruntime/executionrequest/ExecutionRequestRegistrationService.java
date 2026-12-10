package com.mtx.dataplatform.workerruntime.executionrequest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Persists Worker-owned execution request facts.
 * Inbox and registration are committed together; this service never updates Task Control state.
 */
@Service
public class ExecutionRequestRegistrationService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public ExecutionRequestRegistrationService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public RegistrationOutcome register(
            String eventId, String eventType, int schemaVersion, String correlationId,
            String topic, int partition, long offset, byte[] rawMessage,
            TaskExecutionRequestedPayload payload) {
        String digest = sha256(rawMessage);
        var existingEvent = jdbc.query("""
                SELECT payload_sha256 FROM worker_execution_request_inbox WHERE event_id = ?
                """, rs -> rs.next() ? rs.getString(1) : null, eventId);
        if (existingEvent != null) {
            if (existingEvent.equals(digest)) return RegistrationOutcome.DUPLICATE;
            quarantine(topic, partition, offset, eventId, "EVENT_ID_PAYLOAD_CONFLICT",
                    rawMessage, digest);
            return RegistrationOutcome.QUARANTINED;
        }

        var existingAttempt = jdbc.query("""
                SELECT event_id, payload_sha256 FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ?
                """, rs -> rs.next() ? new ExistingAttempt(rs.getString(1), rs.getString(2)) : null,
                payload.taskId(), payload.attemptId());
        if (existingAttempt != null) {
            quarantine(topic, partition, offset, eventId,
                    "EXECUTION_ATTEMPT_AUTHORIZATION_CONFLICT", rawMessage, digest);
            return RegistrationOutcome.QUARANTINED;
        }

        String snapshot;
        try {
            snapshot = objectMapper.writeValueAsString(payload);
        } catch (Exception exception) {
            throw new IllegalStateException("EXECUTION_CONTEXT_SERIALIZATION_FAILED", exception);
        }

        jdbc.update("""
                INSERT INTO worker_execution_request_inbox
                    (event_id, event_type, schema_version, correlation_id, task_id, attempt_id,
                     payload_sha256, raw_message, source_topic, source_partition, source_offset,
                     received_at, processing_status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), 'REGISTERED')
                """, eventId, eventType, schemaVersion, correlationId, payload.taskId(),
                payload.attemptId(), digest, rawMessage, topic, partition, offset);

        jdbc.update("""
                INSERT INTO worker_execution_registration
                    (task_id, attempt_id, event_id, fencing_token, pipeline_id, pipeline_version,
                     execution_context, registration_status, registered_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'REGISTERED', UTC_TIMESTAMP(6))
                """, payload.taskId(), payload.attemptId(), eventId, payload.fencingToken(),
                payload.pipelineId(), payload.pipelineVersion(), snapshot);

        return RegistrationOutcome.REGISTERED;
    }

    @Transactional
    public void quarantineInvalid(
            String topic, int partition, long offset, String eventId,
            String errorCode, byte[] rawMessage) {
        quarantine(topic, partition, offset, eventId, errorCode, rawMessage, sha256(rawMessage));
    }

    private void quarantine(String topic, int partition, long offset, String eventId,
                            String errorCode, byte[] rawMessage, String digest) {
        jdbc.update("""
                INSERT IGNORE INTO worker_execution_request_quarantine
                    (source_topic, source_partition, source_offset, event_id, error_code,
                     payload_sha256, raw_message, quarantined_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                """, topic, partition, offset, eventId, errorCode, digest, rawMessage);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", exception);
        }
    }

    private record ExistingAttempt(String eventId, String payloadSha256) {}

    public enum RegistrationOutcome { REGISTERED, DUPLICATE, QUARANTINED }
}
