package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * Validation Run 完成与 Intent 裁决真实 MySQL 集成测试。
 * 覆盖成功、必需规则失败、不确定结果、迟到令牌和规则覆盖不完整。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class ValidationRunCompletionServiceIntegrationTest {

    @Autowired private ValidationRunLifecycleService lifecycle;
    @Autowired private ValidationRunCompletionService completion;
    @Autowired private ValidationRuleSetRegistryService ruleSets;
    @Autowired private JdbcTemplate jdbcTemplate;

    private String intentId;
    private String manifestId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        intentId = "complete-intent-" + suffix;
        manifestId = "complete-manifest-" + suffix;
        ruleSets.register(new ValidationRuleSetRegistryService.RegisterRuleSetCommand(
                "completion-quality", "v1", List.of(
                        new ValidationRuleSetRegistryService.RuleDefinition("schema-valid", "1", true),
                        new ValidationRuleSetRegistryService.RuleDefinition("row-count", "1", false)
                )
        ));
        jdbcTemplate.update("""
                INSERT INTO dataset_write_intent (
                    write_intent_id, dataset_id, task_id, attempt_id, fencing_token,
                    accepted_event_id, worker_output_manifest_ref, worker_result_digest,
                    caller_scope, idempotency_key, request_hash,
                    pipeline_id, pipeline_version, input_manifest_ref, input_manifest_digest,
                    contract_id, contract_version, output_schema_version,
                    expected_pointer_revision, expected_dataset_version_id,
                    selected_validation_run_id, status, state_revision,
                    created_at, updated_at, terminal_at
                ) VALUES (
                    ?, ?, ?, ?, 1, ?, ?, UNHEX(?),
                    'validation-completion-test', ?, UNHEX(?),
                    'orders-pipeline', 'v1', 'manifest://input', UNHEX(?),
                    'orders-contract', 'contract-v1', 'schema-v1',
                    0, NULL, NULL, 'OUTPUT_REGISTERED', 1,
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), NULL
                )
                """,
                intentId, "dataset-" + suffix, "task-" + suffix, "attempt-" + suffix,
                "event-" + suffix, "manifest://worker/" + suffix, "a".repeat(64),
                "key-" + suffix, "b".repeat(64), "c".repeat(64)
        );
        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, member_count, registered_at
                ) VALUES (?, ?, ?, UNHEX(?), 'manifest-schema-v1', 1, UTC_TIMESTAMP(6))
                """, manifestId, intentId, "manifest://worker/" + suffix, "d".repeat(64));
    }

    @AfterEach
    void cleanUp() {
        if (intentId == null) return;
        // Release the composite selected-run FK before deleting the referenced Run rows.
        jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET selected_validation_run_id = NULL
                WHERE write_intent_id = ?
                """, intentId);
        jdbcTemplate.update("""
                DELETE FROM dataset_validation_rule_result
                WHERE validation_run_id IN (
                    SELECT validation_run_id FROM dataset_validation_run WHERE write_intent_id = ?
                )
                """, intentId);
        jdbcTemplate.update("DELETE FROM dataset_validation_run WHERE write_intent_id = ?", intentId);
        jdbcTemplate.update("""
                DELETE FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                """, intentId);
        jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE write_intent_id = ?", intentId);
        jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", intentId);
    }

    @Test
    void shouldSelectPassedRunAndMoveIntentToReadyToPublishAtomically() {
        var started = start();
        var completed = completion.complete(command(started.executionToken(), passedOutcomes()));

        assertThat(completed.result()).isEqualTo("PASSED");
        assertThat(completed.intentState()).isEqualTo("READY_TO_PUBLISH");
        assertThat(completed.requiredRuleCount()).isEqualTo(1);
        assertThat(completed.passedRuleCount()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT selected_validation_run_id FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, intentId)).isEqualTo(started.validationRunId());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_validation_rule_result WHERE validation_run_id = ?
                """, Integer.class, started.validationRunId())).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_id = ? AND from_state = 'VALIDATING' AND to_state = 'READY_TO_PUBLISH'
                """, Integer.class, intentId)).isEqualTo(1);
        assertThatThrownBy(() -> completion.complete(command(started.executionToken(), passedOutcomes())))
                .isInstanceOf(ValidationRunCompletionService.ValidationExecutionFencedException.class);
    }

    @Test
    void shouldRejectIntentWhenRequiredRuleFails() {
        var started = start();
        var outcomes = List.of(
                new ValidationRunCompletionService.RuleOutcome(
                        "schema-valid", "1", "FAILED", "SCHEMA_MISMATCH", null, 10L, 1L),
                new ValidationRunCompletionService.RuleOutcome(
                        "row-count", "1", "PASSED", null, null, 10L, 0L)
        );
        var completed = completion.complete(command(started.executionToken(), outcomes));

        assertThat(completed.result()).isEqualTo("FAILED");
        assertThat(completed.intentState()).isEqualTo("REJECTED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, intentId)).isEqualTo("REJECTED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT selected_validation_run_id FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, intentId)).isNull();
    }

    @Test
    void shouldReturnIntentToOutputRegisteredWhenRequiredRuleIsIndeterminate() {
        var started = start();
        var outcomes = List.of(
                new ValidationRunCompletionService.RuleOutcome(
                        "schema-valid", "1", "INDETERMINATE", "DEPENDENCY_UNAVAILABLE", null, null, null),
                new ValidationRunCompletionService.RuleOutcome(
                        "row-count", "1", "SKIPPED", null, null, null, null)
        );
        var completed = completion.complete(command(started.executionToken(), outcomes));

        assertThat(completed.result()).isEqualTo("INDETERMINATE");
        assertThat(completed.intentState()).isEqualTo("OUTPUT_REGISTERED");
    }

    @Test
    void shouldRejectStaleTokenAndIncompleteRuleCoverageWithoutPartialWrites() {
        var started = start();
        assertThatThrownBy(() -> completion.complete(command("stale-token", passedOutcomes())))
                .isInstanceOf(ValidationRunCompletionService.ValidationExecutionFencedException.class);
        assertThatThrownBy(() -> completion.complete(command(started.executionToken(), List.of(
                new ValidationRunCompletionService.RuleOutcome(
                        "schema-valid", "1", "PASSED", null, null, 1L, 0L)
        )))).isInstanceOf(ValidationRunCompletionService.ValidationRuleCoverageException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_validation_rule_result WHERE validation_run_id = ?
                """, Integer.class, started.validationRunId())).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT run_status FROM dataset_validation_run WHERE validation_run_id = ?
                """, String.class, started.validationRunId())).isEqualTo("RUNNING");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, intentId)).isEqualTo("VALIDATING");
    }

    private ValidationRunLifecycleService.ValidationRunStarted start() {
        return lifecycle.start(new ValidationRunLifecycleService.StartValidationRunCommand(
                intentId, "completion-quality", "v1", Duration.ofMinutes(2),
                "completion-test", intentId
        ));
    }

    private ValidationRunCompletionService.CompleteValidationRunCommand command(
            String token, List<ValidationRunCompletionService.RuleOutcome> outcomes
    ) {
        return new ValidationRunCompletionService.CompleteValidationRunCommand(
                jdbcTemplate.queryForObject("""
                        SELECT validation_run_id FROM dataset_validation_run WHERE write_intent_id = ?
                        """, String.class, intentId),
                token, outcomes, "completion-test", intentId
        );
    }

    private List<ValidationRunCompletionService.RuleOutcome> passedOutcomes() {
        return List.of(
                new ValidationRunCompletionService.RuleOutcome(
                        "schema-valid", "1", "PASSED", null, null, 10L, 0L),
                new ValidationRunCompletionService.RuleOutcome(
                        "row-count", "1", "PASSED", null, null, 10L, 0L)
        );
    }
}
