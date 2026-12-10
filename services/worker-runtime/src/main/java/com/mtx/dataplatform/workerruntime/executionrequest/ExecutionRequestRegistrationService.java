package com.mtx.dataplatform.workerruntime.executionrequest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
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

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RegistrationOutcome register(
            String eventId, String eventType, int schemaVersion, String correlationId,
            String topic, int partition, long offset, byte[] rawMessage,
            TaskExecutionRequestedPayload payload) {
        String digest = sha256(rawMessage);
        var existingEvent = jdbc.query("""
                SELECT payload_sha256 FROM worker_execution_request_inbox WHERE event_id = ?
                """, rs -> rs.next() ? rs.getString(1) : null, eventId);
        if (existingEvent != null) {
            if (existingEvent.equals(digest)) {
                verifyDuplicateRegistration(eventId, payload.taskId(), payload.attemptId());
                return RegistrationOutcome.DUPLICATE;
            }
            quarantine(topic, partition, offset, eventId, "EVENT_ID_PAYLOAD_CONFLICT",
                    rawMessage, digest);
            return RegistrationOutcome.QUARANTINED;
        }

        var existingAttempt = jdbc.query("""
                SELECT event_id FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ?
                """, rs -> rs.next() ? rs.getString(1) : null,
                payload.taskId(), payload.attemptId());
        if (existingAttempt != null) {
            // Under READ_COMMITTED, a concurrent delivery can pass the first Inbox read
            // before the winning transaction commits, then observe its Registration here.
            // If that Registration belongs to this same event, classify it as a duplicate
            // only after checking the committed Inbox digest and complete Work Item.
            if (existingAttempt.equals(eventId)) {
                var committedDigest = jdbc.query("""
                        SELECT payload_sha256 FROM worker_execution_request_inbox
                        WHERE event_id = ?
                        """, rs -> rs.next() ? rs.getString(1) : null, eventId);
                if (committedDigest == null) {
                    throw new IllegalStateException(
                            "EXECUTION_REQUEST_DUPLICATE_REGISTRATION_INCOMPLETE");
                }
                if (!committedDigest.equals(digest)) {
                    quarantine(topic, partition, offset, eventId, "EVENT_ID_PAYLOAD_CONFLICT",
                            rawMessage, digest);
                    return RegistrationOutcome.QUARANTINED;
                }
                verifyDuplicateRegistration(eventId, payload.taskId(), payload.attemptId());
                return RegistrationOutcome.DUPLICATE;
            }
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

        try {
            jdbc.update("""
                    INSERT INTO worker_execution_request_inbox
                        (event_id, event_type, schema_version, correlation_id, task_id, attempt_id,
                         payload_sha256, raw_message, source_topic, source_partition, source_offset,
                         received_at, processing_status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), 'REGISTERED')
                    """, eventId, eventType, schemaVersion, correlationId, payload.taskId(),
                    payload.attemptId(), digest, rawMessage, topic, partition, offset);
        } catch (DuplicateKeyException concurrentInsert) {
            // Concurrent deliveries can both observe no inbox row before either inserts.
            // The unique event_id constraint elects one winner; the loser may acknowledge
            // only after verifying that the winner committed the complete registration.
            var committedDigest = jdbc.query("""
                    SELECT payload_sha256 FROM worker_execution_request_inbox
                    WHERE event_id = ?
                    """, rs -> rs.next() ? rs.getString(1) : null, eventId);
            if (committedDigest == null) {
                // A different unique constraint (for example, a task/attempt collision)
                // is not an idempotent duplicate and must retain normal retry handling.
                throw concurrentInsert;
            }
            if (!committedDigest.equals(digest)) {
                quarantine(topic, partition, offset, eventId, "EVENT_ID_PAYLOAD_CONFLICT",
                        rawMessage, digest);
                return RegistrationOutcome.QUARANTINED;
            }
            verifyDuplicateRegistration(eventId, payload.taskId(), payload.attemptId());
            return RegistrationOutcome.DUPLICATE;
        }

        jdbc.update("""
                INSERT INTO worker_execution_registration
                    (task_id, attempt_id, event_id, fencing_token, pipeline_id, pipeline_version,
                     execution_context, registration_status, registered_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'REGISTERED', UTC_TIMESTAMP(6))
                """, payload.taskId(), payload.attemptId(), eventId, payload.fencingToken(),
                payload.pipelineId(), payload.pipelineVersion(), snapshot);

        // The Registration is the immutable authorization snapshot; the Work Item is the
        // independently claimable execution queue entry. They must become visible together.
        Long registrationId = jdbc.queryForObject("""
                SELECT registration_id FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ? AND event_id = ?
                """, Long.class, payload.taskId(), payload.attemptId(), eventId);
        if (registrationId == null) {
            throw new IllegalStateException("EXECUTION_REGISTRATION_ID_MISSING");
        }
        jdbc.update("""
                INSERT INTO worker_execution_work_item
                    (task_id, attempt_id, registration_id, work_status, available_at,
                     claim_generation, created_at, updated_at)
                VALUES (?, ?, ?, 'READY', UTC_TIMESTAMP(6), 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, payload.taskId(), payload.attemptId(), registrationId);

        return RegistrationOutcome.REGISTERED;
    }

    /**
     * A repeated Kafka event is safe to acknowledge only when the complete registration
     * transaction from the original delivery is still present and internally consistent.
     */
    private void verifyDuplicateRegistration(String eventId, String taskId, String attemptId) {
        var rows = jdbc.queryForList("""
                SELECT r.registration_id, r.task_id AS registration_task_id,
                       r.attempt_id AS registration_attempt_id, r.event_id AS registration_event_id,
                       w.work_item_id, w.task_id AS work_item_task_id,
                       w.attempt_id AS work_item_attempt_id, w.registration_id AS work_item_registration_id
                FROM worker_execution_registration r
                LEFT JOIN worker_execution_work_item w ON w.registration_id = r.registration_id
                WHERE r.event_id = ?
                """, eventId);
        if (rows.size() != 1) {
            throw new IllegalStateException("EXECUTION_REQUEST_DUPLICATE_REGISTRATION_INCOMPLETE");
        }
        var row = rows.getFirst();
        boolean consistent = taskId.equals(row.get("registration_task_id"))
                && attemptId.equals(row.get("registration_attempt_id"))
                && eventId.equals(row.get("registration_event_id"))
                && row.get("work_item_id") != null
                && taskId.equals(row.get("work_item_task_id"))
                && attemptId.equals(row.get("work_item_attempt_id"))
                && row.get("registration_id").equals(row.get("work_item_registration_id"));
        // A missing Work Item means the original atomic registration transaction is
        // incomplete; mismatched fields indicate corruption of an existing Work Item.
        if (row.get("work_item_id") == null) {
            throw new IllegalStateException("EXECUTION_REQUEST_DUPLICATE_REGISTRATION_INCOMPLETE");
        }
        if (!consistent) {
            throw new IllegalStateException("EXECUTION_REQUEST_DUPLICATE_WORK_ITEM_INCONSISTENT");
        }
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

    public enum RegistrationOutcome { REGISTERED, DUPLICATE, QUARANTINED }
}
