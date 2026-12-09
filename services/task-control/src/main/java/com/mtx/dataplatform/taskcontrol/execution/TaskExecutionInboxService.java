package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.TaskExecutionResultPayload;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;

/**
 * <pre>
 * Task Execution Inbox 服务
 * 用途：在同一个 Task Control 本地事务中登记事件接收、执行业务判定和重试领取完成。
 * 1. Inbox 是 Event ID 与消息摘要的幂等账本，不替代 Kafka 物理记录重试账本。
 * 2. 相同 Event ID、相同消息摘要按重复事件处理；摘要不同则作为冲突隔离。
 * 3. Kafka 消费路径必须使用 processClaimed，确保 Claim Token 完成与业务判定原子提交。
 * </pre>
 */
@Service
public class TaskExecutionInboxService {
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final TaskExecutionService taskExecutionService;
    private final TaskExecutionConsumerRetryService retryService;

    public TaskExecutionInboxService(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate,
                                     TaskExecutionService taskExecutionService,
                                     TaskExecutionConsumerRetryService retryService) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.taskExecutionService = taskExecutionService;
        this.retryService = retryService;
    }

    /** Direct entry point retained for focused service tests; Kafka must use processClaimed. */
    public TaskExecutionService.ResultDecision process(
            String eventId, String eventType, int schemaVersion, String sourceTopic,
            int sourcePartition, long sourceOffset, String taskId, String messageSha256,
            TaskExecutionResultPayload payload) {
        return processInternal(eventId, eventType, schemaVersion, sourceTopic, sourcePartition,
                sourceOffset, taskId, messageSha256, payload, null, null);
    }

    /**
     * The retry claim is checked and completed in the same transaction as Inbox
     * and Task state. A consumer whose claim was taken over cannot commit effects.
     */
    public TaskExecutionService.ResultDecision processClaimed(
            String eventId, String eventType, int schemaVersion, String sourceTopic,
            int sourcePartition, long sourceOffset, String taskId, String messageSha256,
            TaskExecutionResultPayload payload,
            TaskExecutionConsumerRetryService.RecordIdentity recordIdentity, long claimToken) {
        Objects.requireNonNull(recordIdentity, "recordIdentity");
        if (!Objects.equals(eventId, recordIdentity.eventId())
                || !Objects.equals(sourceTopic, recordIdentity.sourceTopic())
                || sourcePartition != recordIdentity.sourcePartition()
                || sourceOffset != recordIdentity.sourceOffset()) {
            throw new IllegalArgumentException("Retry ledger identity must match the Kafka record");
        }
        return processInternal(eventId, eventType, schemaVersion, sourceTopic, sourcePartition,
                sourceOffset, taskId, messageSha256, payload, recordIdentity, claimToken);
    }

    private TaskExecutionService.ResultDecision processInternal(
            String eventId, String eventType, int schemaVersion, String sourceTopic,
            int sourcePartition, long sourceOffset, String taskId, String messageSha256,
            TaskExecutionResultPayload payload,
            TaskExecutionConsumerRetryService.RecordIdentity recordIdentity, Long claimToken) {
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
            if (recordIdentity != null) {
                retryService.assertClaimCurrentInTransaction(recordIdentity, claimToken);
            }
            // INSERT IGNORE has stable insert-vs-duplicate semantics independent
            // of Connector/J's CLIENT_FOUND_ROWS setting.
            int inserted = jdbcTemplate.update("""
                    INSERT IGNORE INTO task_execution_inbox (
                        event_id, event_type, schema_version, source_topic,
                        source_partition, source_offset, message_sha256, task_id,
                        disposition, received_at, processed_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACCEPTED',
                              UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                    """, eventId, eventType, schemaVersion, sourceTopic,
                    sourcePartition, sourceOffset, messageSha256, taskId);

            if (inserted == 0) {
                String originalDigest = jdbcTemplate.queryForObject(
                        "SELECT message_sha256 FROM task_execution_inbox WHERE event_id = ? FOR UPDATE",
                        String.class, eventId);
                if (!Objects.equals(originalDigest, messageSha256)) {
                    throw new IllegalStateException("EVENT_ID_PAYLOAD_CONFLICT");
                }
                if (recordIdentity != null) {
                    retryService.markProcessedInTransaction(recordIdentity, claimToken);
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
            if (recordIdentity != null) {
                retryService.markProcessedInTransaction(recordIdentity, claimToken);
            }
            return decision;
        });
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }
}
