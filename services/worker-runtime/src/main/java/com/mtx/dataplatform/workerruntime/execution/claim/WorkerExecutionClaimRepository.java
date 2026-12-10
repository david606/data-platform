package com.mtx.dataplatform.workerruntime.execution.claim;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Objects;
import java.util.UUID;

/**
 * Worker 本地执行工作领取仓库。
 * 管理 READY 首次领取、过期 Claim 接管、租约续期和 CLAIMED -> RUNNING 转换；
 * 不执行 Pipeline，也不承诺 Executor 物理执行 exactly-once。
 */
@Repository
public class WorkerExecutionClaimRepository {
    private static final BigInteger MAX_JAVA_GENERATION = BigInteger.valueOf(Long.MAX_VALUE);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public WorkerExecutionClaimRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /**
     * 原子领取一条到期 READY 工作。
     * 数据库行锁只覆盖本方法事务；返回后不持有数据库锁。
     */
    public Claim claimNext(String runnerId, Duration leaseDuration) {
        requireText(runnerId, "runnerId");
        if (runnerId.length() > 128) {
            throw new IllegalArgumentException("RUNNER_ID_TOO_LONG");
        }
        long leaseMicros = toPositiveMicros(leaseDuration);

        return transactions.execute(status -> {
            // Keep each state class on its own indexed locking read. Combining READY
            // and expired rows with OR/CASE can make MySQL lock multiple candidate rows
            // before LIMIT, defeating the intended SKIP LOCKED parallelism.
            Candidate ready = findCandidate("""
                    SELECT w.work_item_id, w.task_id, w.attempt_id, w.claim_generation,
                           w.work_status, r.fencing_token, w.available_at AS eligible_at
                    FROM worker_execution_work_item w
                    JOIN worker_execution_registration r
                      ON r.registration_id = w.registration_id
                    WHERE w.work_status = 'READY'
                      AND w.available_at <= UTC_TIMESTAMP(6)
                    ORDER BY w.available_at, w.work_item_id
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                    """);
            Candidate expiredClaimed = findCandidate("""
                    SELECT w.work_item_id, w.task_id, w.attempt_id, w.claim_generation,
                           w.work_status, r.fencing_token, w.lease_until AS eligible_at
                    FROM worker_execution_work_item w
                    JOIN worker_execution_registration r
                      ON r.registration_id = w.registration_id
                    WHERE w.work_status = 'CLAIMED'
                      AND w.lease_until <= UTC_TIMESTAMP(6)
                    ORDER BY w.lease_until, w.work_item_id
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                    """);
            Candidate expiredRunning = findCandidate("""
                    SELECT w.work_item_id, w.task_id, w.attempt_id, w.claim_generation,
                           w.work_status, r.fencing_token, w.lease_until AS eligible_at
                    FROM worker_execution_work_item w
                    JOIN worker_execution_registration r
                      ON r.registration_id = w.registration_id
                    WHERE w.work_status = 'RUNNING'
                      AND w.lease_until <= UTC_TIMESTAMP(6)
                    ORDER BY w.lease_until, w.work_item_id
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                    """);
            Candidate candidate = java.util.stream.Stream.of(ready, expiredClaimed, expiredRunning)
                    .filter(Objects::nonNull)
                    .min(Comparator.comparing(Candidate::eligibleAt)
                            .thenComparingLong(Candidate::workItemId))
                    .orElse(null);
            if (candidate == null) return null;
            BigInteger generation = candidate.previousGeneration().toBigIntegerExact();
            if (generation.compareTo(MAX_JAVA_GENERATION) >= 0) {
                throw new IllegalStateException("WORKER_CLAIM_GENERATION_EXHAUSTED");
            }
            BigInteger fencing = candidate.fencingToken().toBigIntegerExact();
            if (fencing.signum() <= 0 || fencing.compareTo(MAX_JAVA_GENERATION) > 0) {
                throw new IllegalStateException("WORKER_FENCING_TOKEN_OUT_OF_RANGE");
            }
            long previousGeneration = generation.longValueExact();
            long fencingToken = fencing.longValueExact();
            String claimToken = UUID.randomUUID().toString();
            int changed = jdbc.update("""
                    UPDATE worker_execution_work_item
                    SET work_status = 'CLAIMED',
                        claim_generation = claim_generation + 1,
                        claim_token = ?,
                        runner_id = ?,
                        claimed_at = UTC_TIMESTAMP(6),
                        lease_until = TIMESTAMPADD(MICROSECOND, ?, UTC_TIMESTAMP(6)),
                        execution_started_at = NULL,
                        updated_at = UTC_TIMESTAMP(6)
                    WHERE work_item_id = ?
                      AND work_status = ?
                      AND claim_generation = ?
                      AND (
                          (work_status = 'READY' AND available_at <= UTC_TIMESTAMP(6))
                          OR (work_status IN ('CLAIMED', 'RUNNING')
                              AND lease_until <= UTC_TIMESTAMP(6))
                      )
                    """, claimToken, runnerId, leaseMicros, candidate.workItemId(),
                    candidate.previousStatus(), previousGeneration);
            if (changed != 1) {
                throw new IllegalStateException("WORKER_EXECUTION_CLAIM_LOST");
            }

            Instant leaseUntil = jdbc.queryForObject("""
                    SELECT lease_until FROM worker_execution_work_item WHERE work_item_id = ?
                    """, (rs, rowNum) -> rs.getTimestamp(1).toInstant(), candidate.workItemId());
            return new Claim(candidate.workItemId(), candidate.taskId(), candidate.attemptId(),
                    fencingToken, previousGeneration + 1,
                    claimToken, runnerId, leaseUntil);
        });
    }

    /**
     * 当前 Claim 在租约尚未到期时续租。过期 Claim 不允许通过迟到 Heartbeat 复活；
     * 必须先由 claimNext 接管并递增 Generation。
     */
    public Claim renew(Claim claim, Duration leaseDuration) {
        if (claim == null) throw new IllegalArgumentException("CLAIM_REQUIRED");
        long leaseMicros = toPositiveMicros(leaseDuration);
        return transactions.execute(status -> {
            int changed = jdbc.update("""
                    UPDATE worker_execution_work_item
                    SET lease_until = TIMESTAMPADD(MICROSECOND, ?, UTC_TIMESTAMP(6)),
                        updated_at = UTC_TIMESTAMP(6)
                    WHERE work_item_id = ?
                      AND task_id = ?
                      AND attempt_id = ?
                      AND work_status IN ('CLAIMED', 'RUNNING')
                      AND claim_generation = ?
                      AND claim_token = ?
                      AND runner_id = ?
                      AND lease_until > UTC_TIMESTAMP(6)
                    """, leaseMicros, claim.workItemId(), claim.taskId(), claim.attemptId(),
                    claim.claimGeneration(), claim.claimToken(), claim.runnerId());
            if (changed != 1) {
                throw new ClaimFencedException("WORKER_EXECUTION_CLAIM_FENCED");
            }
            Instant leaseUntil = jdbc.queryForObject("""
                    SELECT lease_until FROM worker_execution_work_item WHERE work_item_id = ?
                    """, (rs, rowNum) -> rs.getTimestamp(1).toInstant(), claim.workItemId());
            return new Claim(claim.workItemId(), claim.taskId(), claim.attemptId(),
                    claim.fencingToken(), claim.claimGeneration(), claim.claimToken(),
                    claim.runnerId(), leaseUntil);
        });
    }

    /**
     * 仅当前 Claim 凭证可将工作从 CLAIMED 推进到 RUNNING。
     * 租约已到期时即使尚无新领取者，也拒绝旧 Runner 开始执行。
     */
    public void markRunning(Claim claim) {
        if (claim == null) throw new IllegalArgumentException("CLAIM_REQUIRED");
        int changed = jdbc.update("""
                UPDATE worker_execution_work_item w
                JOIN worker_execution_registration r
                  ON r.registration_id = w.registration_id
                SET w.work_status = 'RUNNING',
                    w.execution_started_at = UTC_TIMESTAMP(6),
                    w.updated_at = UTC_TIMESTAMP(6)
                WHERE w.work_item_id = ?
                  AND w.task_id = ?
                  AND w.attempt_id = ?
                  AND r.fencing_token = ?
                  AND w.work_status = 'CLAIMED'
                  AND w.claim_generation = ?
                  AND w.claim_token = ?
                  AND w.runner_id = ?
                  AND w.lease_until > UTC_TIMESTAMP(6)
                """, claim.workItemId(), claim.taskId(), claim.attemptId(),
                claim.fencingToken(), claim.claimGeneration(), claim.claimToken(), claim.runnerId());
        if (changed != 1) {
            throw new ClaimFencedException("WORKER_EXECUTION_CLAIM_FENCED");
        }
    }

    private Candidate findCandidate(String sql) {
        return jdbc.query(sql, rs -> {
            if (!rs.next()) return null;
            return new Candidate(
                    rs.getLong("work_item_id"),
                    rs.getString("task_id"),
                    rs.getString("attempt_id"),
                    rs.getBigDecimal("claim_generation"),
                    rs.getString("work_status"),
                    rs.getBigDecimal("fencing_token"),
                    rs.getTimestamp("eligible_at").toInstant());
        });
    }

    private static long toPositiveMicros(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("INVALID_CLAIM_LEASE_DURATION");
        }
        try {
            long micros = Math.addExact(
                    Math.multiplyExact(duration.getSeconds(), 1_000_000L),
                    duration.getNano() / 1_000L);
            if (micros <= 0) throw new IllegalArgumentException("INVALID_CLAIM_LEASE_DURATION");
            return micros;
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("CLAIM_LEASE_DURATION_OUT_OF_RANGE", exception);
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("INVALID_" + field.toUpperCase());
        }
    }

    private record Candidate(long workItemId, String taskId, String attemptId,
                             BigDecimal previousGeneration, String previousStatus,
                             BigDecimal fencingToken, Instant eligibleAt) {}

    public record Claim(long workItemId, String taskId, String attemptId, long fencingToken,
                        long claimGeneration, String claimToken, String runnerId,
                        Instant leaseUntil) {}

    public static class ClaimFencedException extends RuntimeException {
        public ClaimFencedException(String message) { super(message); }
    }
}
