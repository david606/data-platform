package com.mtx.dataplatform.workerruntime.outbox;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.UUID;

/**
 * <pre>
 * Worker Outbox 持久化仓库
 * 用途：管理 Outbox 记录的领取租约、发送确认和失败重试状态。
 * 1. 通过 MySQL 行锁和 SKIP LOCKED 避免多个发布实例领取同一条待处理记录。
 * 2. Claim Token 对过期租约接管进行 fencing，旧发布者不能覆盖新发布者状态。
 * 3. 该仓库只管理本地 Outbox，不直接发送 Kafka 消息。
 * </pre>
 */
@Repository
public class OutboxStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    /**
     * <pre>
     * 构造 Worker Outbox 仓库
     * 用途：注入 JDBC 和事务模板，管理本地 Outbox 的领取与投递状态。
     * </pre>
     */
    public OutboxStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /**
     * <pre>
     * 领取下一条可发送 Outbox 记录。
     * 用途：在事务中选择到期 PENDING 或租约过期 IN_FLIGHT 记录，使用行锁和新 Claim Token 完成领取；无记录时返回 null。
     * 1. 选择到期 PENDING 或租约过期 IN_FLIGHT 记录。
     * 2. 使用行锁领取并生成新的 Claim Token。
     * 3. 无可领取记录时返回 null。
     * </pre>
     */
    public Claim claimNext(Duration leaseDuration) {
        return transactions.execute(status -> {
            Candidate candidate = jdbc.query("""
                    SELECT outbox_id, event_id, event_type, task_id, event_payload
                    FROM worker_event_outbox
                    WHERE (delivery_status = 'PENDING' AND next_attempt_at <= UTC_TIMESTAMP(6))
                       OR (delivery_status = 'IN_FLIGHT' AND lease_until < UTC_TIMESTAMP(6))
                    ORDER BY outbox_id
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                    """, rs -> rs.next() ? new Candidate(rs.getLong("outbox_id"),
                    rs.getString("event_id"), rs.getString("event_type"), rs.getString("task_id"),
                    rs.getString("event_payload")) : null);
            if (candidate == null) return null;
            String token = UUID.randomUUID().toString();
            int changed = jdbc.update("""
                    UPDATE worker_event_outbox
                    SET delivery_status = 'IN_FLIGHT', claim_token = ?,
                        lease_until = TIMESTAMPADD(MICROSECOND, ?, UTC_TIMESTAMP(6)),
                        updated_at = UTC_TIMESTAMP(6)
                    WHERE outbox_id = ?
                    """, token, leaseDuration.toNanos() / 1_000L, candidate.id());
            if (changed != 1) throw new IllegalStateException("OUTBOX_CLAIM_LOST");
            return new Claim(candidate.id(), candidate.eventId(), candidate.eventType(),
                    candidate.taskId(), candidate.eventPayload(), token);
        });
    }

    /**
     * <pre>
     * 将 Outbox 记录标记为 SENT。
     * 用途：仅当 Outbox 仍处于 IN_FLIGHT 且 Claim Token 匹配时标记 SENT，并保存 Broker Partition/Offset。
     * 仅允许匹配当前 Claim Token 的领取者完成状态更新，并保存 Kafka 分区与 Offset。
     * </pre>
     */
    public void markSent(Claim claim, int partition, long offset) {
        int changed = jdbc.update("""
                UPDATE worker_event_outbox
                SET delivery_status = 'SENT', broker_partition = ?, broker_offset = ?,
                    published_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6),
                    claim_token = NULL, lease_until = NULL, last_error_code = NULL
                WHERE outbox_id = ? AND delivery_status = 'IN_FLIGHT' AND claim_token = ?
                """, partition, offset, claim.id(), claim.claimToken());
        if (changed != 1) throw new IllegalStateException("OUTBOX_SENT_CLAIM_FENCED");
    }

    /**
     * <pre>
     * 记录 Kafka 发送失败并安排下一次重试。
     * 用途：仅允许当前 Claim Token 对应的发送者安排重试，避免过期发送者覆盖新领取者的状态。
     * 仅允许当前 Claim Token 对应的领取者更新，防止过期发布者覆盖新状态。
     * </pre>
     */
    public void markRetry(Claim claim, String errorCode) {
        jdbc.update("""
                UPDATE worker_event_outbox
                SET delivery_status = 'PENDING', attempt_count = attempt_count + 1,
                    next_attempt_at = TIMESTAMPADD(SECOND,
                        LEAST(60, POW(2, LEAST(attempt_count, 6))), UTC_TIMESTAMP(6)),
                    last_error_code = ?, updated_at = UTC_TIMESTAMP(6),
                    claim_token = NULL, lease_until = NULL
                WHERE outbox_id = ? AND delivery_status = 'IN_FLIGHT' AND claim_token = ?
                """, errorCode, claim.id(), claim.claimToken());
    }

    /**
     * <pre>
     * Outbox 待领取记录
     * 用途：保存领取前查询到的事件标识、类型、Task 和序列化内容。
     * </pre>
     */
    private record Candidate(long id, String eventId, String eventType, String taskId, String eventPayload) {}
    /**
     * <pre>
     * Outbox 领取凭证
     * 用途：将一次发送任务与 Claim Token 绑定，供 SENT/RETRY 完成操作执行 fencing。
     * </pre>
     */
    public record Claim(long id, String eventId, String eventType, String taskId,
                        String eventPayload, String claimToken) {}
}
