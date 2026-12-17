package com.mtx.dataplatform.taskcontrol.execution;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.Objects;

/**
 * <pre>
 * Task Execution Consumer 重试账本服务
 * 用途：持久化 Kafka 记录的重试次数、租约和 Claim Token，隔离并发消费者。
 * 1. 账本主键使用 Kafka 物理记录身份，不依赖可能缺失或非法的 eventId。
 * 2. 只有新领取或租约过期接管才更新 Claim Token，旧消费者不能完成新消费者的领取。
 * 3. 重试账本与 Task Attempt 的 Fencing Token 是不同层级的并发控制机制。
 * </pre>
 */
@Service
public class TaskExecutionConsumerRetryService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    /**
     * <pre>
     * 构造 Kafka 消费重试账本服务
     * 用途：注入 JDBC 和事务模板，保证 Claim、租约与重试状态通过数据库事务协调。
     * </pre>
     */
    public TaskExecutionConsumerRetryService(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * <pre>
     * 领取 Kafka 记录的处理权。
     * 用途：在同一事务内锁定 Retry Ledger 行，校验 Claim Token 与租约状态，阻止已被接管的消费者继续写入。
     * 1. 新领取或租约过期接管时生成新的 Claim Token。
     * 2. 租约仍有效时不允许其他消费者抢占。
     * 3. 达到最大尝试次数后进入死信待转发状态，不直接丢弃源记录。
     * </pre>
     */
    public ClaimDecision claim(
            RecordIdentity identity,
            String leaseOwner,
            Duration leaseDuration,
            int maxAttempts
    ) {
        validate(identity);
        requireText(leaseOwner, "leaseOwner");
        if (leaseOwner.length() > 128 || leaseDuration == null
                || leaseDuration.isZero() || leaseDuration.isNegative()
                || maxAttempts < 1) {
            throw new IllegalArgumentException("Invalid retry claim settings");
        }
        long leaseMicros = leaseDuration.toNanos() / 1_000L;
        if (leaseMicros < 1) {
            throw new IllegalArgumentException("leaseDuration must be at least one microsecond");
        }

        return transactionTemplate.execute(status -> {
            int inserted = jdbcTemplate.update("""
                    INSERT IGNORE INTO task_execution_consumer_retry (
                        consumer_group_id, source_cluster_id, source_topic_id, source_topic,
                        source_partition, source_offset, event_id, attempt_count,
                        processing_status, lease_owner, lease_expires_at, claim_token,
                        created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, 1, 'PROCESSING', ?,
                              DATE_ADD(UTC_TIMESTAMP(6), INTERVAL ? MICROSECOND), 1,
                              UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                    """,
                    identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                    identity.sourceTopic(), identity.sourcePartition(), identity.sourceOffset(),
                    identity.eventId(), leaseOwner, leaseMicros);

            if (inserted == 1) {
                return new ClaimDecision("CLAIMED", 1L, 1);
            }

            RetryRow row = lock(identity);
            if ("PROCESSED".equals(row.status())) {
                return new ClaimDecision("ALREADY_PROCESSED", row.claimToken(), row.attemptCount());
            }
            if ("DLT_PENDING".equals(row.status()) || "DLT_CONFIRMED".equals(row.status())) {
                return new ClaimDecision("DLT_PENDING", row.claimToken(), row.attemptCount());
            }
            if ("PROCESSING".equals(row.status()) && !row.leaseExpired()) {
                return new ClaimDecision("BUSY", row.claimToken(), row.attemptCount());
            }
            if ("RETRY_WAIT".equals(row.status()) && !row.retryDue()) {
                return new ClaimDecision("NOT_DUE", row.claimToken(), row.attemptCount());
            }
            if (row.attemptCount() >= maxAttempts) {
                jdbcTemplate.update("""
                        UPDATE task_execution_consumer_retry
                        SET processing_status = 'DLT_PENDING', lease_owner = NULL,
                            lease_expires_at = NULL, next_attempt_at = NULL,
                            updated_at = UTC_TIMESTAMP(6)
                        WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                          AND source_partition = ? AND source_offset = ?
                        """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                        identity.sourcePartition(), identity.sourceOffset());
                return new ClaimDecision("DLT_PENDING", row.claimToken(), row.attemptCount());
            }

            long nextToken = Math.addExact(row.claimToken(), 1L);
            int nextAttempt = Math.addExact(row.attemptCount(), 1);
            jdbcTemplate.update("""
                    UPDATE task_execution_consumer_retry
                    SET attempt_count = ?, processing_status = 'PROCESSING',
                        lease_owner = ?, lease_expires_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL ? MICROSECOND),
                        next_attempt_at = NULL, claim_token = ?, updated_at = UTC_TIMESTAMP(6)
                    WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                      AND source_partition = ? AND source_offset = ?
                    """, nextAttempt, leaseOwner, leaseMicros, nextToken,
                    identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                    identity.sourcePartition(), identity.sourceOffset());
            return new ClaimDecision("CLAIMED", nextToken, nextAttempt);
        });
    }

    /**
     * <pre>
     * 记录一次可重试的消费失败
     * 用途：在业务事务回滚后更新重试账本并安排下一次领取。
     * 1. 达到最大尝试次数时直接进入 DLT_PENDING，不再发放下一次 Claim。
     * 2. 本方法独立记录失败，不能与已回滚的业务事务混为同一次提交。
     * </pre>
     */
    public void markRetry(
            RecordIdentity identity,
            long claimToken,
            String failureCategory,
            String errorCode,
            Duration delay,
            int maxAttempts
    ) {
        validate(identity);
        requireText(failureCategory, "failureCategory");
        requireText(errorCode, "errorCode");
        if (failureCategory.length() > 64 || errorCode.length() > 128
                || delay == null || delay.isNegative() || maxAttempts < 1) {
            throw new IllegalArgumentException("Invalid retry failure details");
        }
        long delayMicros = delay.toNanos() / 1_000L;

        transactionTemplate.executeWithoutResult(status -> {
            RetryRow row = lock(identity);
            requireCurrentClaim(row, claimToken);
            String nextStatus = row.attemptCount() >= maxAttempts ? "DLT_PENDING" : "RETRY_WAIT";
            if ("DLT_PENDING".equals(nextStatus)) {
                jdbcTemplate.update("""
                        UPDATE task_execution_consumer_retry
                        SET processing_status = 'DLT_PENDING', first_failed_at = COALESCE(first_failed_at, UTC_TIMESTAMP(6)),
                            last_failure_category = ?, last_error_code = ?, next_attempt_at = NULL,
                            lease_owner = NULL, lease_expires_at = NULL, updated_at = UTC_TIMESTAMP(6)
                        WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                          AND source_partition = ? AND source_offset = ? AND claim_token = ?
                        """, failureCategory, errorCode, identity.consumerGroupId(), identity.sourceClusterId(),
                        identity.sourceTopicId(), identity.sourcePartition(), identity.sourceOffset(), claimToken);
            } else {
                jdbcTemplate.update("""
                        UPDATE task_execution_consumer_retry
                        SET processing_status = 'RETRY_WAIT', first_failed_at = COALESCE(first_failed_at, UTC_TIMESTAMP(6)),
                            last_failure_category = ?, last_error_code = ?,
                            next_attempt_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL ? MICROSECOND),
                            lease_owner = NULL, lease_expires_at = NULL, updated_at = UTC_TIMESTAMP(6)
                        WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                          AND source_partition = ? AND source_offset = ? AND claim_token = ?
                        """, failureCategory, errorCode, delayMicros, identity.consumerGroupId(),
                        identity.sourceClusterId(), identity.sourceTopicId(), identity.sourcePartition(),
                        identity.sourceOffset(), claimToken);
            }
        });
    }

    /**
     * <pre>
     * 校验当前 Claim 是否仍然有效
     * 用途：在 Inbox 和 Task 状态事务中确认当前消费者仍持有处理权。
     * 1. 必须在业务事务内调用，并锁定重试账本行。
     * 2. 租约接管后旧 Claim Token 失效，旧消费者不得提交业务副作用。
     * </pre>
     */
    public void assertClaimCurrentInTransaction(RecordIdentity identity, long claimToken) {
        requireActiveTransaction();
        requireCurrentClaim(lock(identity), claimToken);
    }

    /**
     * <pre>
     * 在业务事务内完成重试账本
     * 用途：将当前领取标记为已处理，并与 Inbox、Task 状态变更原子提交。
     * </pre>
     */
    public void markProcessedInTransaction(RecordIdentity identity, long claimToken) {
        requireActiveTransaction();
        RetryRow row = lock(identity);
        requireCurrentClaim(row, claimToken);
        jdbcTemplate.update("""
                UPDATE task_execution_consumer_retry
                SET processing_status = 'PROCESSED', lease_owner = NULL,
                    lease_expires_at = NULL, next_attempt_at = NULL,
                    updated_at = UTC_TIMESTAMP(6)
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ? AND claim_token = ?
                """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                identity.sourcePartition(), identity.sourceOffset(), claimToken);
    }

    /**
     * <pre>
     * 锁定并读取重试账本行
     * 用途：在领取或完成操作前对指定 Kafka 物理记录执行当前读。
     * </pre>
     */
    private RetryRow lock(RecordIdentity identity) {
        return jdbcTemplate.query("""
                SELECT attempt_count, processing_status, claim_token,
                       (lease_expires_at IS NULL OR lease_expires_at <= UTC_TIMESTAMP(6)) AS lease_expired,
                       (next_attempt_at IS NULL OR next_attempt_at <= UTC_TIMESTAMP(6)) AS retry_due
                FROM task_execution_consumer_retry
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                FOR UPDATE
                """, rs -> {
            if (!rs.next()) {
                throw new IllegalStateException("RETRY_LEDGER_RECORD_NOT_FOUND");
            }
            return new RetryRow(rs.getInt("attempt_count"), rs.getString("processing_status"),
                    rs.getLong("claim_token"), rs.getBoolean("lease_expired"), rs.getBoolean("retry_due"));
        }, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                identity.sourcePartition(), identity.sourceOffset());
    }

    /**
     * <pre>
     * 校验 Claim Token
     * 用途：拒绝已过期或已被其他消费者接管的领取凭证。
     * </pre>
     */
    private static void requireCurrentClaim(RetryRow row, long claimToken) {
        if (!"PROCESSING".equals(row.status()) || row.claimToken() != claimToken) {
            throw new IllegalStateException("RETRY_CLAIM_TOKEN_STALE");
        }
    }

    /**
     * <pre>
     * 校验当前数据库事务
     * 用途：确保 Claim 检查和完成操作只能加入调用方 Inbox/业务事务。
     * </pre>
     */
    private static void requireActiveTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Retry ledger completion must join the business transaction");
        }
    }

    /**
     * <pre>
     * 校验 Kafka 物理记录身份
     * 用途：确保重试账本键包含有效的消费者组、集群、Topic、Partition 和 Offset。
     * </pre>
     */
    private static void validate(RecordIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        requireText(identity.consumerGroupId(), "consumerGroupId");
        requireText(identity.sourceClusterId(), "sourceClusterId");
        requireText(identity.sourceTopicId(), "sourceTopicId");
        requireText(identity.sourceTopic(), "sourceTopic");
        if (identity.consumerGroupId().length() > 128 || identity.sourceClusterId().length() > 64
                || identity.sourceTopicId().length() > 64 || identity.sourceTopic().length() > 249
                || identity.sourcePartition() < 0 || identity.sourceOffset() < 0
                || (identity.eventId() != null && identity.eventId().length() > 64)) {
            throw new IllegalArgumentException("Invalid Kafka record identity");
        }
    }

    /**
     * <pre>
     * 校验重试账本必填文本
     * 用途：拒绝空白物理身份或诊断字段，避免不完整键值写入重试账本。
     * </pre>
     */
    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }

    /**
     * <pre>
     * 重试账本行快照
     * 用途：承载锁定读取到的重试次数、处理状态、Claim Token 和租约信息。
     * </pre>
     */
    private record RetryRow(int attemptCount, String status, long claimToken,
                            boolean leaseExpired, boolean retryDue) {
    }

    /**
     * <pre>
     * Kafka 源记录身份
     * 用途：以消费者组和 Kafka 物理记录位置唯一标识一条待处理记录。
     * </pre>
     */
    public record RecordIdentity(
            String consumerGroupId,
            String sourceClusterId,
            String sourceTopicId,
            String sourceTopic,
            int sourcePartition,
            long sourceOffset,
            String eventId
    ) {
    }

    /**
     * <pre>
     * Kafka 记录领取判定
     * 用途：返回本次领取状态、Claim Token 和累计处理尝试次数。
     * </pre>
     */
    public record ClaimDecision(String status, long claimToken, int attemptCount) {
    }
}
