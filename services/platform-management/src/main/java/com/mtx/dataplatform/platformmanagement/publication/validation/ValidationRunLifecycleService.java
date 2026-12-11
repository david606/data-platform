package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * <pre>
 * Validation Run 执行生命周期服务。
 * 用途：在 Publication Control 本地事务中启动验证运行，并将租约过期的执行安全收敛为 INDETERMINATE。
 * 规则执行不在数据库事务内；本服务不判定数据质量，也不产生 PASSED 结果。
 * </pre>
 */
@Service
public class ValidationRunLifecycleService {

    private static final String OUTPUT_REGISTERED = "OUTPUT_REGISTERED";
    private static final String VALIDATING = "VALIDATING";
    private static final String RUNNING = "RUNNING";
    private static final String COMPLETED = "COMPLETED";
    private static final String INDETERMINATE = "INDETERMINATE";

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public ValidationRunLifecycleService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 创建 RUNNING Run 并将 Intent 原子推进至 VALIDATING。
     * 执行令牌是当前 Run 的 fencing 凭证；后续完成操作必须原样提交该令牌。
     */
    public ValidationRunStarted start(StartValidationRunCommand command) {
        validate(command);
        ValidationRunStarted result = transactionTemplate.execute(status -> startInTransaction(command));
        if (result == null) {
            throw new IllegalStateException("Validation Run start transaction produced no result");
        }
        return result;
    }

    private ValidationRunStarted startInTransaction(StartValidationRunCommand command) {
        IntentSnapshot intent = jdbcTemplate.query("""
                SELECT write_intent_id, status, state_revision, contract_version
                FROM dataset_write_intent
                WHERE write_intent_id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new IntentSnapshot(
                        rs.getString("write_intent_id"),
                        rs.getString("status"),
                        rs.getLong("state_revision"),
                        rs.getString("contract_version")
                ),
                command.writeIntentId()
        ).stream().findFirst().orElseThrow(() -> new WriteIntentNotFoundException(command.writeIntentId()));

        if (!OUTPUT_REGISTERED.equals(intent.status())) {
            throw new WriteIntentStateConflictException(command.writeIntentId(), intent.status());
        }

        List<Integer> registeredRuleCounts = jdbcTemplate.query("""
                SELECT rule_count FROM dataset_validation_rule_set
                WHERE rule_set_id = ? AND rule_set_version = ?
                """,
                (rs, rowNum) -> rs.getInt("rule_count"),
                command.ruleSetId(),
                command.ruleSetVersion()
        );
        if (registeredRuleCounts.isEmpty() || registeredRuleCounts.getFirst() < 1) {
            throw new RuleSetNotFoundException(command.ruleSetId(), command.ruleSetVersion());
        }

        ManifestSnapshot manifest = jdbcTemplate.query("""
                SELECT manifest_id, manifest_digest
                FROM dataset_output_manifest
                WHERE write_intent_id = ?
                """,
                (rs, rowNum) -> new ManifestSnapshot(
                        rs.getString("manifest_id"),
                        rs.getBytes("manifest_digest")
                ),
                command.writeIntentId()
        ).stream().findFirst().orElseThrow(
                () -> new ManifestNotFoundException(command.writeIntentId())
        );

        String runId = newId();
        String executionToken = newId();
        long leaseMicros = command.leaseDuration().toNanos() / 1_000L;

        jdbcTemplate.update("""
                INSERT INTO dataset_validation_run (
                    validation_run_id, write_intent_id, manifest_id, manifest_digest,
                    contract_version, rule_set_id, rule_set_version,
                    run_status, execution_token, lease_expires_at, result,
                    required_rule_count, passed_rule_count, failed_rule_count,
                    indeterminate_rule_count, started_at, completed_at, created_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?, ?, 'RUNNING', ?,
                    DATE_ADD(UTC_TIMESTAMP(6), INTERVAL ? MICROSECOND), NULL,
                    0, 0, 0, 0, UTC_TIMESTAMP(6), NULL, UTC_TIMESTAMP(6)
                )
                """,
                runId,
                intent.writeIntentId(),
                manifest.manifestId(),
                manifest.manifestDigest(),
                intent.contractVersion(),
                command.ruleSetId(),
                command.ruleSetVersion(),
                executionToken,
                leaseMicros
        );

        int updated = jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET status = ?, state_revision = state_revision + 1, updated_at = UTC_TIMESTAMP(6)
                WHERE write_intent_id = ? AND status = ? AND state_revision = ?
                """,
                VALIDATING,
                intent.writeIntentId(),
                OUTPUT_REGISTERED,
                intent.stateRevision()
        );
        if (updated != 1) {
            throw new WriteIntentChangedException(command.writeIntentId());
        }

        insertTransition(
                intent.writeIntentId(),
                intent.stateRevision() + 1,
                OUTPUT_REGISTERED,
                VALIDATING,
                "VALIDATION_RUN_STARTED",
                command.actorId(),
                command.correlationId(),
                runId
        );

        LocalDateTime startedAt = jdbcTemplate.queryForObject(
                "SELECT started_at FROM dataset_validation_run WHERE validation_run_id = ?",
                LocalDateTime.class,
                runId
        );
        return new ValidationRunStarted(
                runId,
                intent.writeIntentId(),
                manifest.manifestId(),
                command.ruleSetId(),
                command.ruleSetVersion(),
                executionToken,
                startedAt
        );
    }

    /**
     * 续租当前 Validation Run。续租只允许原执行令牌在租约尚未过期时进行；
     * 过期令牌不能复活，避免与到期恢复流程争夺执行权。
     */
    public ValidationRunLeaseRenewed renewLease(RenewValidationRunLeaseCommand command) {
        Objects.requireNonNull(command, "command");
        requireText(command.validationRunId(), "validationRunId");
        requireText(command.executionToken(), "executionToken");
        Objects.requireNonNull(command.leaseDuration(), "leaseDuration");
        if (command.leaseDuration().isNegative()
                || command.leaseDuration().isZero()
                || command.leaseDuration().toNanos() < 1_000L) {
            throw new IllegalArgumentException("leaseDuration must be at least one microsecond");
        }
        long leaseMicros = command.leaseDuration().toNanos() / 1_000L;

        ValidationRunLeaseRenewed renewed = transactionTemplate.execute(status -> {
            RunLeaseSnapshot run = jdbcTemplate.query("""
                    SELECT validation_run_id, write_intent_id, run_status, execution_token,
                           lease_expires_at
                    FROM dataset_validation_run
                    WHERE validation_run_id = ?
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> new RunLeaseSnapshot(
                            rs.getString("validation_run_id"),
                            rs.getString("write_intent_id"),
                            rs.getString("run_status"),
                            rs.getString("execution_token"),
                            rs.getTimestamp("lease_expires_at") == null
                                    ? null : rs.getTimestamp("lease_expires_at").toLocalDateTime()
                    ),
                    command.validationRunId()
            ).stream().findFirst().orElseThrow(
                    () -> new ValidationRunCompletionService.ValidationRunNotFoundException(command.validationRunId())
            );

            if (!RUNNING.equals(run.runStatus())
                    || !command.executionToken().equals(run.executionToken())
                    || run.leaseExpiresAt() == null) {
                throw new ValidationRunCompletionService.ValidationExecutionFencedException(command.validationRunId());
            }

            IntentSnapshot intent = jdbcTemplate.query("""
                    SELECT write_intent_id, status, state_revision, contract_version
                    FROM dataset_write_intent
                    WHERE write_intent_id = ?
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> new IntentSnapshot(
                            rs.getString("write_intent_id"),
                            rs.getString("status"),
                            rs.getLong("state_revision"),
                            rs.getString("contract_version")
                    ),
                    run.writeIntentId()
            ).stream().findFirst().orElseThrow(
                    () -> new IllegalStateException("Validation Run references a missing Write Intent")
            );
            if (!VALIDATING.equals(intent.status())) {
                throw new ValidationRunCompletionService.ValidationIntentStateConflictException(intent.writeIntentId(), intent.status());
            }

            int updated = jdbcTemplate.update("""
                    UPDATE dataset_validation_run
                    SET lease_expires_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL ? MICROSECOND)
                    WHERE validation_run_id = ? AND run_status = 'RUNNING'
                      AND execution_token = ? AND lease_expires_at > UTC_TIMESTAMP(6)
                    """,
                    leaseMicros, command.validationRunId(), command.executionToken()
            );
            if (updated != 1) {
                throw new ValidationRunCompletionService.ValidationExecutionFencedException(command.validationRunId());
            }

            LocalDateTime expiresAt = jdbcTemplate.queryForObject("""
                    SELECT lease_expires_at FROM dataset_validation_run
                    WHERE validation_run_id = ?
                    """, LocalDateTime.class, command.validationRunId());
            return new ValidationRunLeaseRenewed(command.validationRunId(), expiresAt);
        });
        return Objects.requireNonNull(renewed, "Validation Run lease renewal transaction returned no result");
    }

    /**
     * 将到期的 RUNNING Run 完成为 INDETERMINATE，并将对应 Intent 退回 OUTPUT_REGISTERED。
     * 使用短事务、行锁和 SKIP LOCKED，允许多个恢复实例并行扫描而不重复处理同一 Run。
     */
    public int recoverExpiredRuns(int batchSize, String actorId) {
        if (batchSize < 1 || batchSize > 500) {
            throw new IllegalArgumentException("batchSize must be between 1 and 500");
        }
        requireText(actorId, "actorId");

        Integer recovered = transactionTemplate.execute(status -> {
            List<ExpiredRun> expiredRuns = jdbcTemplate.query("""
                    SELECT validation_run_id, write_intent_id, execution_token
                    FROM dataset_validation_run
                    WHERE run_status = 'RUNNING'
                      AND lease_expires_at <= UTC_TIMESTAMP(6)
                    ORDER BY lease_expires_at, validation_run_id
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                    """,
                    (rs, rowNum) -> new ExpiredRun(
                            rs.getString("validation_run_id"),
                            rs.getString("write_intent_id"),
                            rs.getString("execution_token")
                    ),
                    batchSize
            );

            for (ExpiredRun run : expiredRuns) {
                IntentSnapshot intent = jdbcTemplate.query("""
                        SELECT write_intent_id, status, state_revision, contract_version
                        FROM dataset_write_intent
                        WHERE write_intent_id = ?
                        FOR UPDATE
                        """,
                        (rs, rowNum) -> new IntentSnapshot(
                                rs.getString("write_intent_id"),
                                rs.getString("status"),
                                rs.getLong("state_revision"),
                                rs.getString("contract_version")
                        ),
                        run.writeIntentId()
                ).stream().findFirst().orElseThrow(
                        () -> new IllegalStateException("Validation Run references a missing Write Intent")
                );

                if (!VALIDATING.equals(intent.status())) {
                    throw new WriteIntentStateConflictException(run.writeIntentId(), intent.status());
                }

                int completed = jdbcTemplate.update("""
                        UPDATE dataset_validation_run
                        SET run_status = 'COMPLETED', result = 'INDETERMINATE',
                            completed_at = UTC_TIMESTAMP(6),
                            execution_token = NULL, lease_expires_at = NULL
                        WHERE validation_run_id = ? AND run_status = 'RUNNING'
                          AND execution_token = ? AND lease_expires_at <= UTC_TIMESTAMP(6)
                        """,
                        run.validationRunId(),
                        run.executionToken()
                );
                if (completed != 1) {
                    throw new ValidationRunChangedException(run.validationRunId());
                }

                int updated = jdbcTemplate.update("""
                        UPDATE dataset_write_intent
                        SET status = ?, state_revision = state_revision + 1, updated_at = UTC_TIMESTAMP(6)
                        WHERE write_intent_id = ? AND status = ? AND state_revision = ?
                        """,
                        OUTPUT_REGISTERED,
                        intent.writeIntentId(),
                        VALIDATING,
                        intent.stateRevision()
                );
                if (updated != 1) {
                    throw new WriteIntentChangedException(intent.writeIntentId());
                }

                insertTransition(
                        intent.writeIntentId(),
                        intent.stateRevision() + 1,
                        VALIDATING,
                        OUTPUT_REGISTERED,
                        "VALIDATION_LEASE_EXPIRED",
                        actorId,
                        intent.writeIntentId(),
                        run.validationRunId()
                );
            }
            return expiredRuns.size();
        });

        return Objects.requireNonNullElse(recovered, 0);
    }

    private void insertTransition(
            String intentId,
            long transitionNo,
            String fromState,
            String toState,
            String reasonCode,
            String actorId,
            String correlationId,
            String commandId
    ) {
        jdbcTemplate.update("""
                INSERT INTO dataset_publication_state_transition (
                    transition_id, aggregate_type, aggregate_id, transition_no,
                    from_state, to_state, reason_code, actor_id, correlation_id,
                    command_id, occurred_at
                ) VALUES (?, 'WRITE_INTENT', ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                """,
                newId(), intentId, transitionNo, fromState, toState, reasonCode,
                actorId, correlationId, commandId
        );
    }

    private static void validate(StartValidationRunCommand command) {
        Objects.requireNonNull(command, "command");
        requireText(command.writeIntentId(), "writeIntentId");
        requireText(command.ruleSetId(), "ruleSetId");
        requireText(command.ruleSetVersion(), "ruleSetVersion");
        requireText(command.actorId(), "actorId");
        requireText(command.correlationId(), "correlationId");
        Objects.requireNonNull(command.leaseDuration(), "leaseDuration");
        if (command.leaseDuration().isNegative()
                || command.leaseDuration().isZero()
                || command.leaseDuration().toNanos() < 1_000L) {
            throw new IllegalArgumentException("leaseDuration must be at least one microsecond");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public record RenewValidationRunLeaseCommand(
            String validationRunId, String executionToken, Duration leaseDuration
    ) { }

    public record ValidationRunLeaseRenewed(String validationRunId, LocalDateTime leaseExpiresAt) { }

    public record StartValidationRunCommand(
            String writeIntentId,
            String ruleSetId,
            String ruleSetVersion,
            Duration leaseDuration,
            String actorId,
            String correlationId
    ) { }

    public record ValidationRunStarted(
            String validationRunId,
            String writeIntentId,
            String manifestId,
            String ruleSetId,
            String ruleSetVersion,
            String executionToken,
            LocalDateTime startedAt
    ) { }

    private record RunLeaseSnapshot(
            String validationRunId, String writeIntentId, String runStatus,
            String executionToken, LocalDateTime leaseExpiresAt
    ) { }
    private record IntentSnapshot(String writeIntentId, String status, long stateRevision, String contractVersion) { }
    private record ManifestSnapshot(String manifestId, byte[] manifestDigest) { }
    private record ExpiredRun(String validationRunId, String writeIntentId, String executionToken) { }

    public static class WriteIntentNotFoundException extends RuntimeException {
        public WriteIntentNotFoundException(String id) { super("Write Intent not found: " + id); }
    }

    public static class ManifestNotFoundException extends RuntimeException {
        public ManifestNotFoundException(String id) { super("Registered Manifest not found for Write Intent: " + id); }
    }

    public static class RuleSetNotFoundException extends RuntimeException {
        public RuleSetNotFoundException(String id, String version) {
            super("Validation Rule Set version is not registered: " + id + "/" + version);
        }
    }

    public static class WriteIntentStateConflictException extends RuntimeException {
        public WriteIntentStateConflictException(String id, String state) {
            super("Write Intent " + id + " is not OUTPUT_REGISTERED/VALIDATING; current state: " + state);
        }
    }

    public static class WriteIntentChangedException extends RuntimeException {
        public WriteIntentChangedException(String id) { super("Write Intent changed concurrently: " + id); }
    }

    public static class ValidationRunChangedException extends RuntimeException {
        public ValidationRunChangedException(String id) { super("Validation Run changed concurrently: " + id); }
    }
}
