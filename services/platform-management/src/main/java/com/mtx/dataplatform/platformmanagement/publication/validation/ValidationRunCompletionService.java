package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * <pre>
 * Validation Run 结果提交与 Write Intent 裁决服务。
 * 规则执行发生在事务外；本服务只接受与不可变 Rule Set 完全匹配的结果快照。
 * Run 完成、规则结果、Intent 状态和状态审计在同一 MySQL 事务内提交。
 * </pre>
 */
@Service
public class ValidationRunCompletionService {

    private static final String RUNNING = "RUNNING";
    private static final String COMPLETED = "COMPLETED";
    private static final String VALIDATING = "VALIDATING";
    private static final String PASSED = "PASSED";
    private static final String FAILED = "FAILED";
    private static final String INDETERMINATE = "INDETERMINATE";

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public ValidationRunCompletionService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public ValidationRunCompleted complete(CompleteValidationRunCommand command) {
        validate(command);
        ValidationRunCompleted result = transactionTemplate.execute(status -> completeInTransaction(command));
        return Objects.requireNonNull(result, "Validation completion transaction returned no result");
    }

    private ValidationRunCompleted completeInTransaction(CompleteValidationRunCommand command) {
        // Lock order matches lease recovery: Validation Run first, then its Write Intent.
        RunSnapshot run = jdbcTemplate.query("""
                SELECT validation_run_id, write_intent_id, manifest_id, manifest_digest,
                       contract_version, rule_set_id, rule_set_version, run_status,
                       execution_token, lease_expires_at
                FROM dataset_validation_run
                WHERE validation_run_id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new RunSnapshot(
                        rs.getString("validation_run_id"),
                        rs.getString("write_intent_id"),
                        rs.getString("manifest_id"),
                        rs.getBytes("manifest_digest"),
                        rs.getString("contract_version"),
                        rs.getString("rule_set_id"),
                        rs.getString("rule_set_version"),
                        rs.getString("run_status"),
                        rs.getString("execution_token"),
                        rs.getTimestamp("lease_expires_at") == null
                                ? null : rs.getTimestamp("lease_expires_at").toLocalDateTime()
                ),
                command.validationRunId()
        ).stream().findFirst().orElseThrow(
                () -> new ValidationRunNotFoundException(command.validationRunId())
        );

        if (!RUNNING.equals(run.runStatus()) || !command.executionToken().equals(run.executionToken())) {
            throw new ValidationExecutionFencedException(command.validationRunId());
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
            throw new ValidationIntentStateConflictException(intent.writeIntentId(), intent.status());
        }
        if (!Objects.equals(intent.contractVersion(), run.contractVersion())) {
            throw new ValidationSnapshotMismatchException("Contract Version no longer matches the Write Intent");
        }

        ManifestSnapshot manifest = jdbcTemplate.query("""
                SELECT manifest_id, manifest_digest
                FROM dataset_output_manifest
                WHERE write_intent_id = ?
                """,
                (rs, rowNum) -> new ManifestSnapshot(rs.getString("manifest_id"), rs.getBytes("manifest_digest")),
                intent.writeIntentId()
        ).stream().findFirst().orElseThrow(
                () -> new ValidationSnapshotMismatchException("Registered Manifest is missing")
        );
        if (!manifest.manifestId().equals(run.manifestId())
                || !MessageDigest.isEqual(manifest.manifestDigest(), run.manifestDigest())) {
            throw new ValidationSnapshotMismatchException("Manifest identity or digest does not match the Run");
        }

        List<RuleDefinition> definitions = jdbcTemplate.query("""
                SELECT rule_id, rule_version, required
                FROM dataset_validation_rule_set_rule
                WHERE rule_set_id = ? AND rule_set_version = ?
                ORDER BY rule_id
                """,
                (rs, rowNum) -> new RuleDefinition(
                        rs.getString("rule_id"),
                        rs.getString("rule_version"),
                        rs.getBoolean("required")
                ),
                run.ruleSetId(), run.ruleSetVersion()
        );
        if (definitions.isEmpty()) {
            throw new ValidationRuleSetMissingException(run.ruleSetId(), run.ruleSetVersion());
        }

        Map<String, RuleOutcome> submitted = new HashMap<>();
        for (RuleOutcome outcome : command.ruleOutcomes()) {
            if (submitted.putIfAbsent(outcome.ruleId(), outcome) != null) {
                throw new ValidationRuleCoverageException("Duplicate rule outcome: " + outcome.ruleId());
            }
        }
        if (submitted.size() != definitions.size()
                || definitions.stream().anyMatch(rule -> !submitted.containsKey(rule.ruleId()))) {
            throw new ValidationRuleCoverageException("Submitted outcomes must cover the registered Rule Set exactly");
        }

        int requiredCount = 0;
        int passedCount = 0;
        int failedCount = 0;
        int indeterminateCount = 0;

        for (RuleDefinition definition : definitions) {
            RuleOutcome outcome = submitted.get(definition.ruleId());
            if (!definition.ruleVersion().equals(outcome.ruleVersion())) {
                throw new ValidationRuleCoverageException(
                        "Rule version mismatch for " + definition.ruleId()
                );
            }
            if ("SKIPPED".equals(outcome.result()) && definition.required()) {
                throw new ValidationRuleCoverageException(
                        "A required rule cannot be SKIPPED: " + definition.ruleId()
                );
            }
            if (definition.required()) {
                requiredCount++;
                switch (outcome.result()) {
                    case PASSED -> passedCount++;
                    case FAILED -> failedCount++;
                    case INDETERMINATE -> indeterminateCount++;
                    default -> throw new ValidationRuleCoverageException(
                            "Unsupported result for required rule " + definition.ruleId()
                    );
                }
            }
        }

        String finalResult;
        String targetIntentState;
        String reasonCode;
        if (failedCount > 0) {
            finalResult = FAILED;
            targetIntentState = "REJECTED";
            reasonCode = "VALIDATION_FAILED";
        } else if (indeterminateCount > 0) {
            finalResult = INDETERMINATE;
            targetIntentState = "OUTPUT_REGISTERED";
            reasonCode = "VALIDATION_INDETERMINATE";
        } else {
            finalResult = PASSED;
            targetIntentState = "READY_TO_PUBLISH";
            reasonCode = "VALIDATION_PASSED";
        }

        for (RuleDefinition definition : definitions) {
            RuleOutcome outcome = submitted.get(definition.ruleId());
            jdbcTemplate.update("""
                    INSERT INTO dataset_validation_rule_result (
                        rule_result_id, validation_run_id, rule_id, rule_version,
                        required, result, diagnostic_code, diagnostic_ref,
                        evaluated_count, failed_count, evaluated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                    """,
                    newId(), run.validationRunId(), definition.ruleId(), definition.ruleVersion(),
                    definition.required(), outcome.result(), outcome.diagnosticCode(), outcome.diagnosticRef(),
                    outcome.evaluatedCount(), outcome.failedCount()
            );
        }

        int runUpdated = jdbcTemplate.update("""
                UPDATE dataset_validation_run
                SET run_status = 'COMPLETED', result = ?, required_rule_count = ?,
                    passed_rule_count = ?, failed_rule_count = ?, indeterminate_rule_count = ?,
                    completed_at = UTC_TIMESTAMP(6), execution_token = NULL, lease_expires_at = NULL
                WHERE validation_run_id = ? AND run_status = 'RUNNING'
                  AND execution_token = ? AND lease_expires_at > UTC_TIMESTAMP(6)
                  AND manifest_id = ? AND manifest_digest = ? AND contract_version = ?
                  AND rule_set_id = ? AND rule_set_version = ?
                """,
                finalResult, requiredCount, passedCount, failedCount, indeterminateCount,
                run.validationRunId(), command.executionToken(), run.manifestId(), run.manifestDigest(),
                run.contractVersion(), run.ruleSetId(), run.ruleSetVersion()
        );
        if (runUpdated != 1) {
            throw new ValidationExecutionFencedException(command.validationRunId());
        }

        int intentUpdated = jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET status = ?, selected_validation_run_id = ?,
                    state_revision = state_revision + 1, updated_at = UTC_TIMESTAMP(6)
                WHERE write_intent_id = ? AND status = ? AND state_revision = ?
                  AND contract_version = ?
                """,
                targetIntentState, PASSED.equals(finalResult) ? run.validationRunId() : null,
                intent.writeIntentId(), VALIDATING, intent.stateRevision(), run.contractVersion()
        );
        if (intentUpdated != 1) {
            throw new ValidationIntentChangedException(intent.writeIntentId());
        }

        jdbcTemplate.update("""
                INSERT INTO dataset_publication_state_transition (
                    transition_id, aggregate_type, aggregate_id, transition_no,
                    from_state, to_state, reason_code, actor_id, correlation_id,
                    command_id, occurred_at
                ) VALUES (?, 'WRITE_INTENT', ?, ?, 'VALIDATING', ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                """,
                newId(), intent.writeIntentId(), intent.stateRevision() + 1,
                targetIntentState, reasonCode, command.actorId(), command.correlationId(), run.validationRunId()
        );

        return new ValidationRunCompleted(
                run.validationRunId(), intent.writeIntentId(), finalResult,
                targetIntentState, requiredCount, passedCount, failedCount, indeterminateCount
        );
    }

    private static void validate(CompleteValidationRunCommand command) {
        Objects.requireNonNull(command, "command");
        requireText(command.validationRunId(), "validationRunId");
        requireText(command.executionToken(), "executionToken");
        requireText(command.actorId(), "actorId");
        requireText(command.correlationId(), "correlationId");
        if (command.ruleOutcomes() == null || command.ruleOutcomes().isEmpty()) {
            throw new IllegalArgumentException("ruleOutcomes must not be empty");
        }
        for (RuleOutcome outcome : command.ruleOutcomes()) {
            Objects.requireNonNull(outcome, "ruleOutcome");
            requireText(outcome.ruleId(), "ruleId");
            requireText(outcome.ruleVersion(), "ruleVersion");
            requireText(outcome.result(), "result");
            if (!List.of(PASSED, FAILED, INDETERMINATE, "SKIPPED").contains(outcome.result())) {
                throw new IllegalArgumentException("Unsupported rule result: " + outcome.result());
            }
            if (outcome.evaluatedCount() != null && outcome.evaluatedCount() < 0
                    || outcome.failedCount() != null && outcome.failedCount() < 0) {
                throw new IllegalArgumentException("Rule counts must not be negative");
            }
            if (outcome.evaluatedCount() != null && outcome.failedCount() != null
                    && outcome.failedCount() > outcome.evaluatedCount()) {
                throw new IllegalArgumentException("failedCount must not exceed evaluatedCount");
            }
            if (outcome.diagnosticCode() != null && outcome.diagnosticCode().length() > 128
                    || outcome.diagnosticRef() != null && outcome.diagnosticRef().length() > 512) {
                throw new IllegalArgumentException("Rule diagnostic field exceeds storage limits");
            }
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

    public record CompleteValidationRunCommand(
            String validationRunId, String executionToken, List<RuleOutcome> ruleOutcomes,
            String actorId, String correlationId
    ) { }

    public record RuleOutcome(
            String ruleId, String ruleVersion, String result,
            String diagnosticCode, String diagnosticRef, Long evaluatedCount, Long failedCount
    ) { }

    public record ValidationRunCompleted(
            String validationRunId, String writeIntentId, String result, String intentState,
            int requiredRuleCount, int passedRuleCount, int failedRuleCount, int indeterminateRuleCount
    ) { }

    private record RunSnapshot(
            String validationRunId, String writeIntentId, String manifestId, byte[] manifestDigest,
            String contractVersion, String ruleSetId, String ruleSetVersion, String runStatus,
            String executionToken, LocalDateTime leaseExpiresAt
    ) { }
    private record IntentSnapshot(String writeIntentId, String status, long stateRevision, String contractVersion) { }
    private record ManifestSnapshot(String manifestId, byte[] manifestDigest) { }
    private record RuleDefinition(String ruleId, String ruleVersion, boolean required) { }

    public static class ValidationRunNotFoundException extends RuntimeException {
        public ValidationRunNotFoundException(String id) { super("Validation Run not found: " + id); }
    }
    public static class ValidationExecutionFencedException extends RuntimeException {
        public ValidationExecutionFencedException(String id) { super("Validation Run execution token is stale or lease expired: " + id); }
    }
    public static class ValidationIntentStateConflictException extends RuntimeException {
        public ValidationIntentStateConflictException(String id, String state) {
            super("Write Intent is not VALIDATING: " + id + " (" + state + ")");
        }
    }
    public static class ValidationSnapshotMismatchException extends RuntimeException {
        public ValidationSnapshotMismatchException(String message) { super(message); }
    }
    public static class ValidationRuleSetMissingException extends RuntimeException {
        public ValidationRuleSetMissingException(String id, String version) {
            super("Validation Rule Set not found: " + id + "/" + version);
        }
    }
    public static class ValidationRuleCoverageException extends RuntimeException {
        public ValidationRuleCoverageException(String message) { super(message); }
    }
    public static class ValidationIntentChangedException extends RuntimeException {
        public ValidationIntentChangedException(String id) { super("Write Intent changed concurrently: " + id); }
    }
}
