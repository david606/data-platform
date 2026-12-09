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

    /**
     * <pre>
     * 构造 Task Execution Inbox 服务
     * 用途：注入 Inbox 事务资源、Task 状态服务和重试账本，协调事件幂等与业务判定。
     * </pre>
     */
    public TaskExecutionInboxService(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate,
                                     TaskExecutionService taskExecutionService,
                                     TaskExecutionConsumerRetryService retryService) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.taskExecutionService = taskExecutionService;
        this.retryService = retryService;
    }

    /**
     * <pre>
     * 处理不带重试 Claim 的事件记录
     * 用途：为聚焦服务测试保留直接入口；生产 Kafka 消费路径必须使用 processClaimed。
     * </pre>
     */
    public TaskExecutionService.ResultDecision process(
            String eventId, String eventType, int schemaVersion, String sourceTopic,
            int sourcePartition, long sourceOffset, String taskId, String messageSha256,
            TaskExecutionResultPayload payload) {
        return processInternal(eventId, eventType, schemaVersion, sourceTopic, sourcePartition,
                sourceOffset, taskId, messageSha256, payload, null, null);
    }

    /**
     * <pre>
     * 处理已领取的 Kafka 事件
     * 用途：在 Inbox 和 Task 状态事务中校验并完成 Retry Claim。
     * 1. Claim 检查、Inbox 记录、Task 判定和 Claim 完成都在同一事务内执行。
     * 2. Claim 已被接管的旧消费者不能提交任何业务副作用。
     * </pre>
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

    /**
     * <pre>
     * 执行 Inbox 与 Task 结果处理
     * 用途：统一处理事件幂等登记、Task 状态判定和可选 Retry Claim 完成。
     * 1. Inbox 插入或重复/冲突判定与 Task 结果处理处于同一事务。
     * 2. 带 Claim 的生产消费路径必须在本事务内校验并完成 Claim Token。
     * 3. 任一业务步骤失败时，Inbox 和 Task 变更一起回滚。
     * </pre>
     */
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
            // INSERT IGNORE 的插入与重复判定不依赖 Connector/J 的 CLIENT_FOUND_ROWS 配置。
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

    /**
     * <pre>
     * 校验必填文本
     * 用途：拒绝空值或纯空白字段，避免无效事件身份进入 Inbox。
     * </pre>
     */
    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }
}
