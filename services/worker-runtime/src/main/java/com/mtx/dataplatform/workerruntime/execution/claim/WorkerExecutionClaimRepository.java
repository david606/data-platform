package com.mtx.dataplatform.workerruntime.execution.claim;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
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
     * 不限制 taskId，保持原有全局扫描。
     */
    public Claim claimNext(String runnerId, Duration leaseDuration) {
        return claimNext(runnerId, leaseDuration, null);
    }

    /**
     * 原子领取一条到期 READY 工作，或接管同一 taskId 下已过期的 CLAIMED/RUNNING。
     * targetTaskId 为空时与 {@link #claimNext(String, Duration)} 相同。
     * 非空时，候选查询、锁定复查和更新条件都在 SQL 中限定 task_id，不会先领到其他任务再放弃。
     */
    public Claim claimNext(String runnerId, Duration leaseDuration, String targetTaskId) {
        return claimNext(runnerId, leaseDuration, targetTaskId, null);
    }

    /**
     * 在 taskId 范围上再按 attemptId 限定。
     * attemptId 非空而 taskId 为空时直接失败，避免只按 attempt 扫到其他任务。
     * 两个值都非空时，候选、锁定和更新 SQL 同时包含 task_id 与 attempt_id。
     */
    public Claim claimNext(
            String runnerId,
            Duration leaseDuration,
            String targetTaskId,
            String targetAttemptId) {
        requireText(runnerId, "runnerId");
        if (runnerId.length() > 128) {
            throw new IllegalArgumentException("RUNNER_ID_TOO_LONG");
        }
        String scopedTaskId = normalizeTargetTaskId(targetTaskId);
        String scopedAttemptId = normalizeTargetAttemptId(targetAttemptId);
        if (scopedAttemptId != null && scopedTaskId == null) {
            throw new IllegalArgumentException("RUNNER_TARGET_ATTEMPT_REQUIRES_TASK");
        }
        long leaseMicros = toPositiveMicros(leaseDuration);

        return transactions.execute(status -> {
            // Discover candidates without locks, then lock exactly one Work Item by its
            // primary key. Holding several state-specific candidate locks while comparing
            // them can deadlock concurrent takeovers; the current locking read below
            // rechecks eligibility against the database clock before any mutation.
            final int pageSize = 100;
            int offset = 0;
            while (true) {
                java.util.List<Long> candidateIds = queryEligibleCandidates(
                        scopedTaskId, scopedAttemptId, pageSize, offset);
                if (candidateIds.isEmpty()) return null;

                for (Long candidateId : candidateIds) {
                    Candidate candidate = lockEligibleCandidate(
                            candidateId, scopedTaskId, scopedAttemptId);
                    if (candidate == null) continue;

                    BigInteger generation = candidate.previousGeneration().toBigIntegerExact();
                    if (generation.compareTo(MAX_JAVA_GENERATION) >= 0) {
                        throw new IllegalStateException("WORKER_CLAIM_GENERATION_EXHAUSTED");
                    }
                    BigDecimal fencingValue = jdbc.queryForObject("""
                            SELECT fencing_token
                            FROM worker_execution_registration
                            WHERE registration_id = ?
                            """, BigDecimal.class, candidate.registrationId());
                    if (fencingValue == null) {
                        throw new IllegalStateException("WORKER_EXECUTION_REGISTRATION_MISSING");
                    }
                    BigInteger fencing = fencingValue.toBigIntegerExact();
                    if (fencing.signum() <= 0 || fencing.compareTo(MAX_JAVA_GENERATION) > 0) {
                        throw new IllegalStateException("WORKER_FENCING_TOKEN_OUT_OF_RANGE");
                    }

                    long previousGeneration = generation.longValueExact();
                    long fencingToken = fencing.longValueExact();
                    String claimToken = UUID.randomUUID().toString();
                    int changed = claimCandidate(
                            claimToken, runnerId, leaseMicros, candidate, previousGeneration,
                            scopedTaskId, scopedAttemptId);
                    if (changed != 1) {
                        throw new IllegalStateException("WORKER_EXECUTION_CLAIM_LOST");
                    }

                    Instant leaseUntil = jdbc.queryForObject("""
                            SELECT lease_until FROM worker_execution_work_item WHERE work_item_id = ?
                            """, (rs, rowNum) -> rs.getTimestamp(1).toInstant(), candidate.workItemId());
                    return new Claim(candidate.workItemId(), candidate.taskId(), candidate.attemptId(),
                            fencingToken, previousGeneration + 1, claimToken, runnerId, leaseUntil);
                }

                // A page may consist entirely of rows another Runner currently locks.
                // Advance without retaining locks; later pages remain eligible candidates.
                offset += candidateIds.size();
                if (candidateIds.size() < pageSize) return null;
            }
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

    private java.util.List<Long> queryEligibleCandidates(
            String taskId, String attemptId, int pageSize, int offset) {
        if (taskId == null) {
            return queryEligibleCandidates(pageSize, offset);
        }
        if (attemptId == null) {
            return queryEligibleCandidates(taskId, pageSize, offset);
        }
        return jdbc.query("""
                SELECT work_item_id
                FROM (
                    SELECT work_item_id, available_at AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'READY'
                      AND available_at <= UTC_TIMESTAMP(6)
                      AND task_id = ?
                      AND attempt_id = ?
                    UNION ALL
                    SELECT work_item_id, lease_until AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'CLAIMED'
                      AND lease_until <= UTC_TIMESTAMP(6)
                      AND task_id = ?
                      AND attempt_id = ?
                    UNION ALL
                    SELECT work_item_id, lease_until AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'RUNNING'
                      AND lease_until <= UTC_TIMESTAMP(6)
                      AND task_id = ?
                      AND attempt_id = ?
                ) eligible
                ORDER BY eligible_at, work_item_id
                LIMIT ? OFFSET ?
                """, (rs, rowNum) -> rs.getLong(1),
                taskId, attemptId, taskId, attemptId, taskId, attemptId, pageSize, offset);
    }

    private java.util.List<Long> queryEligibleCandidates(int pageSize, int offset) {
        return jdbc.query("""
                SELECT work_item_id
                FROM (
                    SELECT work_item_id, available_at AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'READY'
                      AND available_at <= UTC_TIMESTAMP(6)
                    UNION ALL
                    SELECT work_item_id, lease_until AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'CLAIMED'
                      AND lease_until <= UTC_TIMESTAMP(6)
                    UNION ALL
                    SELECT work_item_id, lease_until AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'RUNNING'
                      AND lease_until <= UTC_TIMESTAMP(6)
                ) eligible
                ORDER BY eligible_at, work_item_id
                LIMIT ? OFFSET ?
                """, (rs, rowNum) -> rs.getLong(1), pageSize, offset);
    }

    private java.util.List<Long> queryEligibleCandidates(String taskId, int pageSize, int offset) {
        return jdbc.query("""
                SELECT work_item_id
                FROM (
                    SELECT work_item_id, available_at AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'READY'
                      AND available_at <= UTC_TIMESTAMP(6)
                      AND task_id = ?
                    UNION ALL
                    SELECT work_item_id, lease_until AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'CLAIMED'
                      AND lease_until <= UTC_TIMESTAMP(6)
                      AND task_id = ?
                    UNION ALL
                    SELECT work_item_id, lease_until AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'RUNNING'
                      AND lease_until <= UTC_TIMESTAMP(6)
                      AND task_id = ?
                ) eligible
                ORDER BY eligible_at, work_item_id
                LIMIT ? OFFSET ?
                """, (rs, rowNum) -> rs.getLong(1), taskId, taskId, taskId, pageSize, offset);
    }

    private Candidate lockEligibleCandidate(long workItemId, String targetTaskId, String targetAttemptId) {
        if (targetTaskId == null) {
            return lockEligibleCandidate(workItemId);
        }
        if (targetAttemptId == null) {
            return jdbc.query("""
                    SELECT work_item_id, task_id, attempt_id, registration_id,
                           claim_generation, work_status
                    FROM worker_execution_work_item
                    WHERE work_item_id = ?
                      AND task_id = ?
                      AND (
                          (work_status = 'READY' AND available_at <= UTC_TIMESTAMP(6))
                          OR (work_status IN ('CLAIMED', 'RUNNING')
                              AND lease_until <= UTC_TIMESTAMP(6))
                      )
                    FOR UPDATE SKIP LOCKED
                    """, rs -> rs.next() ? readCandidate(rs) : null, workItemId, targetTaskId);
        }
        return jdbc.query("""
                SELECT work_item_id, task_id, attempt_id, registration_id,
                       claim_generation, work_status
                FROM worker_execution_work_item
                WHERE work_item_id = ?
                  AND task_id = ?
                  AND attempt_id = ?
                  AND (
                      (work_status = 'READY' AND available_at <= UTC_TIMESTAMP(6))
                      OR (work_status IN ('CLAIMED', 'RUNNING')
                          AND lease_until <= UTC_TIMESTAMP(6))
                  )
                FOR UPDATE SKIP LOCKED
                """, rs -> rs.next() ? readCandidate(rs) : null,
                workItemId, targetTaskId, targetAttemptId);
    }

    private Candidate lockEligibleCandidate(long workItemId) {
        return jdbc.query("""
                SELECT work_item_id, task_id, attempt_id, registration_id,
                       claim_generation, work_status
                FROM worker_execution_work_item
                WHERE work_item_id = ?
                  AND (
                      (work_status = 'READY' AND available_at <= UTC_TIMESTAMP(6))
                      OR (work_status IN ('CLAIMED', 'RUNNING')
                          AND lease_until <= UTC_TIMESTAMP(6))
                  )
                FOR UPDATE SKIP LOCKED
                """, rs -> rs.next() ? readCandidate(rs) : null, workItemId);
    }

    private int claimCandidate(
            String claimToken,
            String runnerId,
            long leaseMicros,
            Candidate candidate,
            long previousGeneration,
            String targetTaskId,
            String targetAttemptId
    ) {
        if (targetTaskId == null) {
            return claimCandidate(claimToken, runnerId, leaseMicros, candidate, previousGeneration);
        }
        if (targetAttemptId == null) {
            return claimCandidate(claimToken, runnerId, leaseMicros, candidate, previousGeneration, targetTaskId);
        }
        return jdbc.update("""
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
                  AND task_id = ?
                  AND attempt_id = ?
                  AND work_status = ?
                  AND claim_generation = ?
                  AND (
                      (work_status = 'READY' AND available_at <= UTC_TIMESTAMP(6))
                      OR (work_status IN ('CLAIMED', 'RUNNING')
                          AND lease_until <= UTC_TIMESTAMP(6))
                  )
                """, claimToken, runnerId, leaseMicros, candidate.workItemId(),
                targetTaskId, targetAttemptId, candidate.previousStatus(), previousGeneration);
    }

    private int claimCandidate(
            String claimToken,
            String runnerId,
            long leaseMicros,
            Candidate candidate,
            long previousGeneration
    ) {
        return jdbc.update("""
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
    }

    private int claimCandidate(
            String claimToken,
            String runnerId,
            long leaseMicros,
            Candidate candidate,
            long previousGeneration,
            String targetTaskId
    ) {
        return jdbc.update("""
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
                  AND task_id = ?
                  AND work_status = ?
                  AND claim_generation = ?
                  AND (
                      (work_status = 'READY' AND available_at <= UTC_TIMESTAMP(6))
                      OR (work_status IN ('CLAIMED', 'RUNNING')
                          AND lease_until <= UTC_TIMESTAMP(6))
                  )
                """, claimToken, runnerId, leaseMicros, candidate.workItemId(), targetTaskId,
                candidate.previousStatus(), previousGeneration);
    }

    private static Candidate readCandidate(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Candidate(
                rs.getLong("work_item_id"),
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("registration_id"),
                rs.getBigDecimal("claim_generation"),
                rs.getString("work_status"));
    }

    private static String normalizeTargetTaskId(String targetTaskId) {
        return normalizeTargetIdentity(targetTaskId, "RUNNER_TARGET_TASK_ID_INVALID");
    }

    private static String normalizeTargetAttemptId(String targetAttemptId) {
        return normalizeTargetIdentity(targetAttemptId, "RUNNER_TARGET_ATTEMPT_ID_INVALID");
    }

    private static String normalizeTargetIdentity(String value, String tooLongCode) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (value.length() > 64) {
            throw new IllegalArgumentException(tooLongCode);
        }
        return value;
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
                             long registrationId, BigDecimal previousGeneration,
                             String previousStatus) {}

    public record Claim(long workItemId, String taskId, String attemptId, long fencingToken,
                        long claimGeneration, String claimToken, String runnerId,
                        Instant leaseUntil) {}

    public static class ClaimFencedException extends RuntimeException {
        public ClaimFencedException(String message) { super(message); }
    }
}
