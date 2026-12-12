package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Validation Coordinator 的真实 MySQL 集成测试。
 *
 * <p>使用真实 Rule Set、Snapshot Loader、Lease Lifecycle 和 Completion Service；
 * 测试规则仅用于延长执行窗口并观测数据库租约，验证 Coordinator 的心跳确实续租。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class ValidationRunExecutionCoordinatorIntegrationTest {

    @Autowired private ValidationRunExecutionCoordinator coordinator;
    @Autowired private ValidationRuleSetRegistryService ruleSets;
    @Autowired private JdbcTemplate jdbcTemplate;

    private String intentId;
    private String manifestId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        intentId = "coordinator-intent-" + suffix;
        manifestId = "coordinator-manifest-" + suffix;
        ruleSets.register(new ValidationRuleSetRegistryService.RegisterRuleSetCommand(
                "coordinator-heartbeat", "v1",
                List.of(new ValidationRuleSetRegistryService.RuleDefinition("heartbeat-probe", "1", true))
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
                    'validation-coordinator-test', ?, UNHEX(?),
                    'orders-pipeline', 'v1', 'manifest://input', UNHEX(?),
                    'orders-contract', 'contract-v1', 'schema-v1',
                    0, NULL, NULL, 'OUTPUT_REGISTERED', 1,
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), NULL
                )
                """,
                intentId, "dataset-" + suffix, "task-" + suffix, "attempt-" + suffix,
                "event-" + suffix, "manifest://worker/" + suffix, "a".repeat(64),
                "key-" + suffix, "b".repeat(64), "c".repeat(64));
        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, member_count, registered_at
                ) VALUES (?, ?, ?, UNHEX(?), 'manifest-schema-v1', 1, UTC_TIMESTAMP(6))
                """, manifestId, intentId, "manifest://worker/" + suffix, "d".repeat(64));
        jdbcTemplate.update("""
                INSERT INTO dataset_manifest_object (
                    manifest_object_id, manifest_id, object_key, logical_object_id, object_kind,
                    physical_locator, physical_object_version, schema_digest, content_digest,
                    row_count, byte_size, registered_at
                ) VALUES (?, ?, 'orders', 'orders-table', 'TABLE',
                          'doris://warehouse/orders', 'physical-v1', UNHEX(?), UNHEX(?),
                          25, 4096, UTC_TIMESTAMP(6))
                """, "member-" + suffix, manifestId, "e".repeat(64), "f".repeat(64));
    }

    @AfterEach
    void cleanUp() {
        if (intentId == null) return;
        jdbcTemplate.update("UPDATE dataset_write_intent SET selected_validation_run_id = NULL WHERE write_intent_id = ?", intentId);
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
        jdbcTemplate.update("DELETE FROM dataset_manifest_object WHERE manifest_id = ?", manifestId);
        jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE write_intent_id = ?", intentId);
        jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", intentId);
    }

    @Test
    void shouldKeepRealMysqlValidationRunAliveDuringLongRuleEvaluationAndCompleteIt() {
        var result = coordinator.execute(new ValidationRunExecutionCoordinator.ExecuteValidationRunCommand(
                intentId, "coordinator-heartbeat", "v1", Duration.ofSeconds(2),
                "coordinator-integration-test", intentId
        ));

        assertThat(result.completed().result()).isEqualTo("PASSED");
        assertThat(result.completed().intentState()).isEqualTo("READY_TO_PUBLISH");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT run_status FROM dataset_validation_run WHERE validation_run_id = ?
                """, String.class, result.started().validationRunId())).isEqualTo("COMPLETED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, intentId)).isEqualTo("READY_TO_PUBLISH");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_validation_rule_result WHERE validation_run_id = ?
                """, Integer.class, result.started().validationRunId())).isEqualTo(1);
    }

    @TestConfiguration
    static class TestRules {
        @Bean
        ValidationRule coordinatorHeartbeatProbeRule(JdbcTemplate jdbcTemplate) {
            return new ValidationRule() {
                @Override public String ruleId() { return "heartbeat-probe"; }
                @Override public String ruleVersion() { return "1"; }

                @Override
                public ValidationRuleResult evaluate(ValidationRuleContext context) {
                    try {
                        // Run longer than the initial lease; a 6 s rule can finish only while heartbeats renew it.
                        Thread.sleep(6_000);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Heartbeat probe interrupted", interrupted);
                    }
                    Integer liveLease = jdbcTemplate.queryForObject("""
                            SELECT COUNT(*) FROM dataset_validation_run
                            WHERE validation_run_id = ? AND run_status = 'RUNNING'
                              AND execution_token IS NOT NULL
                              AND lease_expires_at > UTC_TIMESTAMP(6)
                            """, Integer.class, context.validationRunId());
                    if (liveLease == null || liveLease != 1) {
                        throw new IllegalStateException("Validation lease was not renewed during rule evaluation");
                    }
                    return new ValidationRuleResult(
                            "heartbeat-probe", "1", "PASSED", null, null, 1L, 0L);
                }
            };
        }
    }
}
