package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * <pre>
 * 物理输出验证发布前链路真实 MySQL 集成测试。
 * 用途：验证固定 Rule Set → Snapshot Loader → Rule Registry → Local Physical Verifier → Completion
 *      在真实数据库和真实文件系统中形成闭环，而不是仅验证 Mock SPI 调用。
 * 1. Rule Set 将 PHYSICAL_OUTPUT_INTEGRITY/1 声明为 required。
 * 2. 真实文件内容、对象版本、Schema Digest、Content Digest、Byte Size 与 Manifest 成员相互绑定。
 * 3. 对象被篡改时必须 REJECTED；存储无法证明 Row Count 时必须保持 OUTPUT_REGISTERED。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "platform.publication.manifest-registration.enabled=true")
@AutoConfigureMockMvc
class PhysicalOutputIntegrityValidationIntegrationTest {

    private static final Path OUTPUT_ROOT = Path.of(
            System.getProperty("java.io.tmpdir"),
            "platform-physical-output-validation-" + UUID.randomUUID()
    );
    private static final String SCHEMA_DIGEST = sha256(
            "worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8)
    );

    @DynamicPropertySource
    static void outputRoot(DynamicPropertyRegistry registry) {
        registry.add("platform.publication.manifest-registration.local.root", OUTPUT_ROOT::toString);
    }

    @Autowired private ValidationRunExecutionCoordinator coordinator;
    @Autowired private MockMvc mockMvc;
    @Autowired private ValidationRuleSetRegistryService ruleSets;
    @Autowired private ValidationRuleRegistry ruleRegistry;
    @Autowired private JdbcTemplate jdbcTemplate;

    private String suffix;
    private String intentId;
    private String manifestId;
    private String taskId;
    private String attemptId;
    private String ruleSetId;
    private Path outputFile;
    private byte[] outputBytes;

    @BeforeEach
    void setUp() throws IOException {
        suffix = UUID.randomUUID().toString().replace("-", "");
        intentId = "physical-intent-" + suffix;
        manifestId = "physical-manifest-" + suffix;
        taskId = "physical-task-" + suffix;
        attemptId = "physical-attempt-" + suffix;
        ruleSetId = "physical-integrity-" + suffix;
        outputBytes = "{\"orders\":[{\"id\":1}]}".getBytes(StandardCharsets.UTF_8);
        outputFile = OUTPUT_ROOT.resolve(taskId).resolve(attemptId).resolve("7")
                .resolve("3").resolve("objects").resolve("output.json");
        Files.createDirectories(outputFile.getParent());
        Files.write(outputFile, outputBytes);

        ruleSets.register(new ValidationRuleSetRegistryService.RegisterRuleSetCommand(
                ruleSetId, "v1", List.of(new ValidationRuleSetRegistryService.RuleDefinition(
                        PhysicalOutputIntegrityValidationRule.RULE_ID,
                        PhysicalOutputIntegrityValidationRule.RULE_VERSION,
                        true
                ))
        ));
        assertThat(ruleRegistry.resolve(
                PhysicalOutputIntegrityValidationRule.RULE_ID,
                PhysicalOutputIntegrityValidationRule.RULE_VERSION
        )).isInstanceOf(PhysicalOutputIntegrityValidationRule.class);

        String digest = sha256(outputBytes);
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
                    ?, ?, ?, ?, 7, ?, ?, UNHEX(?),
                    'physical-output-validation-test', ?, UNHEX(?),
                    'orders-pipeline', 'v1', 'manifest://input', UNHEX(?),
                    'orders-contract', 'contract-v1', 'schema-v1',
                    0, NULL, NULL, 'OUTPUT_REGISTERED', 1,
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), NULL
                )
                """,
                intentId, "physical-dataset-" + suffix, taskId, attemptId,
                "physical-event-" + suffix, "localmanifest://" + taskId + "/" + attemptId + "/7/3/manifest.json",
                "a".repeat(64), "physical-key-" + suffix, "b".repeat(64), "c".repeat(64)
        );
        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, claim_generation, member_count, registered_at
                ) VALUES (?, ?, ?, UNHEX(?), '1', 3, 1, UTC_TIMESTAMP(6))
                """,
                manifestId, intentId,
                "localmanifest://" + taskId + "/" + attemptId + "/7/3/manifest.json",
                "d".repeat(64)
        );
        jdbcTemplate.update("""
                INSERT INTO dataset_manifest_object (
                    manifest_object_id, manifest_id, object_key, logical_object_id, object_kind,
                    physical_locator, physical_object_version, schema_digest, content_digest,
                    row_count, byte_size, registered_at
                ) VALUES (?, ?, 'output.json', 'worker-output', 'OBJECT',
                          ?, ?, UNHEX(?), UNHEX(?), ?, ?, UTC_TIMESTAMP(6))
                """,
                "physical-member-" + suffix, manifestId,
                "localobject://" + taskId + "/" + attemptId + "/7/3/objects/output.json",
                "sha256:" + digest, SCHEMA_DIGEST, digest, null, (long) outputBytes.length
        );
    }

    @AfterEach
    void cleanUp() throws IOException {
        if (intentId != null) {
            jdbcTemplate.update(
                    "UPDATE dataset_write_intent SET selected_validation_run_id = NULL WHERE write_intent_id = ?",
                    intentId
            );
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
        if (taskId != null) {
            Path taskDirectory = OUTPUT_ROOT.resolve(taskId);
            if (Files.exists(taskDirectory)) {
                try (var paths = Files.walk(taskDirectory)) {
                    for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
            }
        }
    }

    @Test
    void shouldRegisterFixedPocRuleSetAndExecutePhysicalValidationThroughInternalHttpEndpoint() throws Exception {
        assertThat(ruleSets.findRules(
                PocValidationRuleSetConfiguration.RULE_SET_ID,
                PocValidationRuleSetConfiguration.RULE_SET_VERSION
        )).containsExactly(new ValidationRuleSetRegistryService.RuleDefinition(
                PhysicalOutputIntegrityValidationRule.RULE_ID,
                PhysicalOutputIntegrityValidationRule.RULE_VERSION,
                true
        ));

        mockMvc.perform(post("/internal/write-intents/{writeIntentId}/validation", intentId)
                        .contentType("application/json")
                        .content("""
                                {"actorId":"physical-output-http-test","correlationId":"%s"}
                                """.formatted(intentId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.writeIntentId").value(intentId))
                .andExpect(jsonPath("$.result").value("PASSED"))
                .andExpect(jsonPath("$.intentState").value("READY_TO_PUBLISH"));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_validation_run WHERE write_intent_id = ?",
                Integer.class, intentId
        )).isEqualTo(1);
    }

    @Test
    void shouldVerifyRealPhysicalObjectBeforeRequiredRuleAllowsPublication() {
        var result = execute();

        assertThat(result.completed().result()).isEqualTo("PASSED");
        assertThat(result.completed().intentState()).isEqualTo("READY_TO_PUBLISH");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dataset_write_intent WHERE write_intent_id = ?",
                String.class, intentId
        )).isEqualTo("READY_TO_PUBLISH");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT result FROM dataset_validation_rule_result
                WHERE validation_run_id = ? AND rule_id = ?
                """, String.class, result.started().validationRunId(),
                PhysicalOutputIntegrityValidationRule.RULE_ID)).isEqualTo("PASSED");
    }

    @Test
    void shouldRejectPublicationWhenPhysicalContentWasTampered() throws IOException {
        Files.write(outputFile, "{\"orders\":[{\"id\":999}]}".getBytes(StandardCharsets.UTF_8));

        var result = execute();

        assertThat(result.completed().result()).isEqualTo("FAILED");
        assertThat(result.completed().intentState()).isEqualTo("REJECTED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dataset_write_intent WHERE write_intent_id = ?",
                String.class, intentId
        )).isEqualTo("REJECTED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT diagnostic_code FROM dataset_validation_rule_result
                WHERE validation_run_id = ? AND rule_id = ?
                """, String.class, result.started().validationRunId(),
                PhysicalOutputIntegrityValidationRule.RULE_ID)).isEqualTo("PHYSICAL_OBJECT_VERSION_MISMATCH");
    }

    @Test
    void shouldKeepIntentBlockedWhenLocalVerifierCannotProveDeclaredRowCount() {
        jdbcTemplate.update(
                "UPDATE dataset_manifest_object SET row_count = 1 WHERE manifest_id = ?", manifestId
        );

        var result = execute();

        assertThat(result.completed().result()).isEqualTo("INDETERMINATE");
        assertThat(result.completed().intentState()).isEqualTo("OUTPUT_REGISTERED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dataset_write_intent WHERE write_intent_id = ?",
                String.class, intentId
        )).isEqualTo("OUTPUT_REGISTERED");
    }

    private ValidationRunExecutionCoordinator.ValidationRunExecutionCompleted execute() {
        return coordinator.execute(new ValidationRunExecutionCoordinator.ExecuteValidationRunCommand(
                intentId, ruleSetId, "v1", Duration.ofMinutes(1),
                "physical-output-validation-test", intentId
        ));
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content)
            );
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
