package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.TaskExecutionResultPayload;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;

/**
 * Persists execution-result consumption and its Task Control decision atomically.
 *
 * <p>The inbox row and the task state transition share this service's local
 * MySQL transaction. Kafka offsets must only be acknowledged after this method
 * returns successfully. A repeated eventId with different bytes is rejected
 * rather than silently treated as a harmless redelivery.</p>
 */
@Service
public class TaskExecutionInboxService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final TaskExecutionService taskExecutionService;

    public TaskExecutionInboxService(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            TaskExecutionService taskExecutionService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.taskExecutionService = taskExecutionService;
    }

    public TaskExecutionService.ResultDecision process(
            String eventId,
            String eventType,
            int schemaVersion,
            String sourceTopic,
            int sourcePartition,
            long sourceOffset,
            String taskId,
            String messageSha256,
            TaskExecutionResultPayload payload
    ) {
        requireText(eventId, "eventId");
        requireText(eventType, "eventType");
        requireText(sourceTopic, "sourceTopic");
        requireText(taskId, "taskId");
        requireText(messageSha256, "messageSha256");
        if (eventId.length() > 64 || taskId.length() > 64 || sourceTopic.length() > 249) {
            throw new IllegalArgumentException("Event identity exceeds the supported storage length");
        }
        if (schemaVersion < 1 || sourcePartition < 0 || sourceOffset < 0) {
            throw new IllegalArgumentException("Invalid event version or Kafka source position");
        }
        if (!messageSha256.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("messageSha256 must be a SHA-256 hex digest");
        }
        if (payload == null || !taskId.equals(payload.taskId())) {
            throw new IllegalArgumentException("Inbox task identity must match the result payload");
        }

        return transactionTemplate.execute(status -> {
            // INSERT IGNORE reports 1 for a new row and 0 for a duplicate key.
            // Unlike a no-op ON DUPLICATE KEY UPDATE, this does not depend on
            // Connector/J's CLIENT_FOUND_ROWS handling for unchanged updates.
            int inserted = jdbcTemplate.update("""
                    INSERT IGNORE INTO task_execution_inbox (
                        event_id, event_type, schema_version, source_topic,
                        source_partition, source_offset, message_sha256, task_id,
                        disposition, received_at, processed_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACCEPTED',
                              UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                    """,
                    eventId, eventType, schemaVersion, sourceTopic,
                    sourcePartition, sourceOffset, messageSha256, taskId);

            if (inserted == 0) {
                String originalDigest = jdbcTemplate.queryForObject(
                        "SELECT message_sha256 FROM task_execution_inbox WHERE event_id = ? FOR UPDATE",
                        String.class, eventId);
                if (!Objects.equals(originalDigest, messageSha256)) {
                    throw new IllegalStateException("EVENT_ID_PAYLOAD_CONFLICT");
                }
                return new TaskExecutionService.ResultDecision("DUPLICATE", "EVENT_ALREADY_IN_INBOX");
            }

            TaskExecutionService.ResultDecision decision =
                    taskExecutionService.acceptResult(eventId, eventType, payload);
            jdbcTemplate.update("""
                    UPDATE task_execution_inbox
                    SET disposition = ?, reason_code = ?, processed_at = UTC_TIMESTAMP(6)
                    WHERE event_id = ?
                    """, decision.disposition(), decision.reasonCode(), eventId);
            return decision;
        });
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }
}
