package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <pre>
 * 物理输出完整性规则端到端集成测试。
 * 使用真实 MySQL、固定 Rule Set、Snapshot Loader、LocalFilePhysicalOutputVerifier、
 * Validation Coordinator 和 Completion Service，验证物理对象证据实际参与发布前裁决。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "platform.publication.manifest-registration.enabled=true",
        "platform.publication.manifest-registration.local.root=/tmp/data-platform-physical-validation-it"
})
class PhysicalOutputIntegrityValidationIntegrationTest {

    private static final Path ROOT = Path.of("/tmp/data-platform-physical-validation-it");

    @Autowired private ValidationRunExecutionCoordinator coordinator;
    @Autowired private ValidationRuleSetRegistryService ruleSets;
    @Autowired private JdbcTemplate jdbcTemplate;

    private String suffix;
    private String intentId;
    private String taskId;
    private String attemptId;
    private String manifestId;
    private String ruleSetId;
    private String objectKey;
    private String content;
    private String contentDigest;
    private String schemaDigest;
    private String manifestDigest;
    private Path objectPath;

    @BeforeEach
    void setUp() throws Exception {
        suffix = UUID.randomUUID().toString().replace("-", "");
        intentId = "physical-intent-" + suffix;
        taskId = "physical-task-" + suffix;
        attemptId = "physical-attempt-" + suffix;
        manifestId = "physical-manifest-" + suffix;
        ruleSetId = "physical-rule-set-" + suffix;
        objectKey = "output.json";
        content = "{\"records\":[{\"id\":1}]}";
        contentDigest = sha256(content.getBytes(StandardCharsets.UTF_8));
        schemaDigest = sha256("worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8));
        manifestDigest = "a".repeat(64);
        objectPath = ROOT.resolve(taskId).resolve(attemptId).resolve("1").resolve("3")
                .resolve("objects").resolve(objectKey);

        ruleSets.register(new ValidationRuleSetRegistryService.RegisterRuleSetCommand(
                ruleSetId, "v1",
                List.of(new ValidationRuleSetRegistryService.RuleDefinition(
                        PhysicalOutputIntegrityValidationRule.RULE_ID,
                        PhysicalOutputIntegrityValidationRule.RULE_VERSION,
                        true
                ))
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
                    'physical-output-validation-test', ?, UNHEX(?),
                    'orders-pipeline', 'v1', 'manifest://input', UNHEX(?),
                    'orders-contract', 'contract-v1', 'schema-v1',
                    0, NULL, NULL, 'OUTPUT_REGISTERED', 1,
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), NULL
                )
                """,
                intentId, "dataset-" + suffix, taskId, attemptId,
                "event-" + suffix, "localmanifest://" + taskId + "/" + attemptId + "/1/3/manifest.json",
                "b".repeat(64), "key-" + suffix, "c".repeat(64), "d".repeat(64));

        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, claim_generation, member_count, registered_at
                ) VALUES (?, ?, ?, UNHEX(?), 'manifest-schema-v1', 3, 1, UTC_TIMESTAMP(6))
                """,
                manifestId, intentId,
                "localmanifest://" + taskId + "/" + attemptId + "/1/3/manifest.json",
                manifestDigest);

        jdbcTemplate.update("""
                INSERT INTO dataset_manifest_object (
                    manifest_object_id, manifest_id, object_key, logical_object_id, object_kind,
                    physical_locator, physical_object_version, schema_digest, content_digest,
                    row_count, byte_size, registered_at
                ) VALUES (?, ?, ?, 'worker-output', 'OBJECT',
                          ?, ?, UNHEX(?), UNHEX(?), NULL, ?, UTC_TIMESTAMP(6))
                """,
                "member-" + suffix, manifestId, objectKey,
                "localobject://" + taskId + "/" + attemptId + "/1/3/objects/" + objectKey,
                "sha256:" + contentDigest, schemaDigest, contentDigest,
                (long) content.getBytes(StandardCharsets.UTF_8).length);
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
        jdbcTemplate.update("DELETE FROM dataset_validation_rule_set_rule WHERE rule_set_id = ?", ruleSetId);
        jdbcTemplate.update("DELETE FROM dataset_validation_rule_set WHERE rule_set_id = ?", ruleSetId);
        try {
            Files.deleteIfExists(objectPath);
            Path directory = objectPath.getParent();
            while (directory != null && !directory.equals(ROOT)) {
                try {
                    Files.delete(directory);
                } catch (java.nio.file.DirectoryNotEmptyException ignored) {
                    break;
                }
                directory = directory.getParent();
            }
        } catch (Exception ignored) {
            // 测试清理失败不应覆盖原始断言；目录位于隔离的测试根目录。
        }
    }

    @Test
    void shouldRequireRealPhysicalObjectEvidenceBeforeValidationCanPass() throws Exception {
        writePhysicalObject();

        var execution = execute();

        assertThat(execution.completed().result()).isEqualTo("PASSED");
        assertThat(execution.completed().intentState()).isEqualTo("READY_TO_PUBLISH");
        assertThat(ruleResult(execution.started().validationRunId())).isEqualTo("PASSED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT claim_generation FROM dataset_output_manifest WHERE write_intent_id = ?
                """, Long.class, intentId)).isEqualTo(3L);
    }

    @Test
    void shouldRejectValidationWhenManifestObjectDoesNotExist() {
        var execution = execute();

        assertThat(execution.completed().result()).isEqualTo("FAILED");
        assertThat(execution.completed().intentState()).isEqualTo("REJECTED");
        assertThat(ruleResult(execution.started().validationRunId())).isEqualTo("FAILED");
        assertThat(ruleDiagnostic(execution.started().validationRunId()))
                .isEqualTo("PHYSICAL_OBJECT_NOT_FOUND");
    }

    @Test
    void shouldKeepValidationIndeterminateWhenLocalVerifierCannotProveRowCount() throws Exception {
        writePhysicalObject();
        jdbcTemplate.update(
                "UPDATE dataset_manifest_object SET row_count = 1 WHERE manifest_id = ?",
                manifestId
        );

        var execution = execute();

        assertThat(execution.completed().result()).isEqualTo("INDETERMINATE");
        assertThat(execution.completed().intentState()).isEqualTo("OUTPUT_REGISTERED");
        assertThat(ruleResult(execution.started().validationRunId())).isEqualTo("INDETERMINATE");
        assertThat(ruleDiagnostic(execution.started().validationRunId()))
                .isEqualTo("ROW_COUNT_NOT_AVAILABLE_FOR_OPAQUE_LOCAL_FILE");
    }

    private ValidationRunExecutionCoordinator.ValidationRunExecutionCompleted execute() {
        return coordinator.execute(new ValidationRunExecutionCoordinator.ExecuteValidationRunCommand(
                intentId, ruleSetId, "v1", Duration.ofSeconds(5),
                "physical-output-validation-test", intentId
        ));
    }

    private void writePhysicalObject() throws Exception {
        Files.createDirectories(objectPath.getParent());
        Files.writeString(objectPath, content, StandardCharsets.UTF_8);
    }

    private String ruleResult(String runId) {
        return jdbcTemplate.queryForObject("""
                SELECT result FROM dataset_validation_rule_result
                WHERE validation_run_id = ? AND rule_id = ?
                """, String.class, runId, PhysicalOutputIntegrityValidationRule.RULE_ID);
    }

    private String ruleDiagnostic(String runId) {
        return jdbcTemplate.queryForObject("""
                SELECT diagnostic_code FROM dataset_validation_rule_result
                WHERE validation_run_id = ? AND rule_id = ?
                """, String.class, runId, PhysicalOutputIntegrityValidationRule.RULE_ID);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
