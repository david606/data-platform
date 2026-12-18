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
 * Validation Rule Context Snapshot Loader 的真实 MySQL 集成测试。
 * 验证 Run/Intent/Manifest/Rule Set/成员从同一数据库快照装载并受执行令牌 fencing。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class ValidationRuleContextSnapshotLoaderIntegrationTest {

    @Autowired private ValidationRunLifecycleService lifecycle;
    @Autowired private ValidationRuleContextSnapshotLoader loader;
    @Autowired private ValidationRuleSetRegistryService ruleSets;
    @Autowired private JdbcTemplate jdbcTemplate;

    private String intentId;
    private String manifestId;
    private String ruleSetId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        intentId = "snapshot-intent-" + suffix;
        manifestId = "snapshot-manifest-" + suffix;
        ruleSetId = "snapshot-quality-" + suffix;
        ruleSets.register(new ValidationRuleSetRegistryService.RegisterRuleSetCommand(
                ruleSetId, "v1", List.of(
                        new ValidationRuleSetRegistryService.RuleDefinition("schema-valid", "1", true),
                        new ValidationRuleSetRegistryService.RuleDefinition("row-count", "2", false)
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
                    'validation-snapshot-test', ?, UNHEX(?),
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
                    manifest_schema_version, claim_generation, member_count, registered_at
                ) VALUES (?, ?, ?, UNHEX(?), 'manifest-schema-v1', 3, 1, UTC_TIMESTAMP(6))
                """,
                manifestId, intentId, "manifest://worker/" + suffix, "d".repeat(64)
        );
        jdbcTemplate.update("""
                INSERT INTO dataset_manifest_object (
                    manifest_object_id, manifest_id, object_key, logical_object_id, object_kind,
                    physical_locator, physical_object_version, schema_digest, content_digest,
                    row_count, byte_size, registered_at
                ) VALUES (?, ?, 'orders', 'orders-table', 'TABLE',
                          'doris://warehouse/orders', 'physical-v1', UNHEX(?), UNHEX(?),
                          25, 4096, UTC_TIMESTAMP(6))
                """,
                "member-" + suffix, manifestId, "e".repeat(64), "f".repeat(64)
        );
    }

    @AfterEach
    void cleanUp() {
        if (intentId == null) return;
        jdbcTemplate.update("UPDATE dataset_write_intent SET selected_validation_run_id = NULL WHERE write_intent_id = ?", intentId);
        jdbcTemplate.update("""
                DELETE FROM dataset_validation_rule_result
                WHERE validation_run_id IN (SELECT validation_run_id FROM dataset_validation_run WHERE write_intent_id = ?)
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

    private ValidationRunLifecycleService.ValidationRunStarted start() {
        return lifecycle.start(new ValidationRunLifecycleService.StartValidationRunCommand(
                intentId, ruleSetId, "v1", Duration.ofMinutes(5),
                "snapshot-test", "snapshot-correlation"
        ));
    }

    @Test
    void shouldPreserveManifestStorageEvidenceFromDatabaseSnapshot() {
        jdbcTemplate.update("""
                UPDATE dataset_manifest_object
                SET storage_engine = 'DORIS', storage_profile_id = 'doris-ods-order-poc-v1'
                WHERE manifest_id = ?
                """, manifestId);

        var started = start();
        var member = loader.load(started.validationRunId(), started.executionToken())
                .manifestMembers().getFirst();

        assertThat(member.storageEngine()).isEqualTo("DORIS");
        assertThat(member.storageProfileId()).isEqualTo("doris-ods-order-poc-v1");
    }

    @Test
    void shouldLoadImmutableContextAndRuleDefinitionsFromOneSnapshot() {
        var started = start();
        var snapshot = loader.loadSnapshot(started.validationRunId(), started.executionToken());

        assertThat(snapshot.context().validationRunId()).isEqualTo(started.validationRunId());
        assertThat(snapshot.context().writeIntentId()).isEqualTo(intentId);
        assertThat(snapshot.context().contractVersion()).isEqualTo("contract-v1");
        assertThat(snapshot.context().manifestId()).isEqualTo(manifestId);
        assertThat(snapshot.context().manifestDigest()).isEqualTo("d".repeat(64));
        assertThat(snapshot.context().manifestMembers()).hasSize(1);
        assertThat(snapshot.context().manifestMembers().getFirst())
                .satisfies(member -> {
                    assertThat(member.objectKey()).isEqualTo("orders");
                    assertThat(member.logicalObjectId()).isEqualTo("orders-table");
                    assertThat(member.physicalLocator()).isEqualTo("doris://warehouse/orders");
                    assertThat(member.schemaDigest()).isEqualTo("e".repeat(64));
                    assertThat(member.contentDigest()).isEqualTo("f".repeat(64));
                    assertThat(member.rowCount()).isEqualTo(25L);
                    assertThat(member.byteSize()).isEqualTo(4096L);
                });
        assertThat(snapshot.context().attributes())
                .containsEntry("manifestSchemaVersion", "manifest-schema-v1")
                .containsEntry("manifestMemberCount", "1")
                .containsEntry("claimGeneration", "3");
        assertThat(snapshot.ruleDefinitions()).containsExactly(
                new ValidationRuleSetRegistryService.RuleDefinition("row-count", "2", false),
                new ValidationRuleSetRegistryService.RuleDefinition("schema-valid", "1", true)
        );
        assertThatThrownBy(() -> snapshot.context().manifestMembers().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void shouldRejectWrongExecutionTokenAndExpiredLease() {
        var started = start();
        assertThatThrownBy(() -> loader.load(started.validationRunId(), "stale-token"))
                .isInstanceOf(ValidationRunCompletionService.ValidationExecutionFencedException.class);
        jdbcTemplate.update("""
                UPDATE dataset_validation_run
                SET lease_expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                WHERE validation_run_id = ?
                """, started.validationRunId());
        assertThatThrownBy(() -> loader.load(started.validationRunId(), started.executionToken()))
                .isInstanceOf(ValidationRunCompletionService.ValidationExecutionFencedException.class);
    }

    @Test
    void shouldRejectIntentOutsideValidatingState() {
        var started = start();
        jdbcTemplate.update("UPDATE dataset_write_intent SET status = 'OUTPUT_REGISTERED' WHERE write_intent_id = ?", intentId);
        assertThatThrownBy(() -> loader.load(started.validationRunId(), started.executionToken()))
                .isInstanceOf(ValidationRunCompletionService.ValidationIntentStateConflictException.class);
    }

    @Test
    void shouldRejectManifestDigestMismatch() {
        var started = start();
        jdbcTemplate.update("""
                UPDATE dataset_output_manifest SET manifest_digest = UNHEX(?)
                WHERE manifest_id = ?
                """, "9".repeat(64), manifestId);
        assertThatThrownBy(() -> loader.load(started.validationRunId(), started.executionToken()))
                .isInstanceOf(ValidationRunCompletionService.ValidationSnapshotMismatchException.class);
    }

    @Test
    void shouldRejectManifestMemberCountMismatch() {
        var started = start();
        jdbcTemplate.update("UPDATE dataset_output_manifest SET member_count = 2 WHERE manifest_id = ?", manifestId);
        assertThatThrownBy(() -> loader.load(started.validationRunId(), started.executionToken()))
                .isInstanceOf(ValidationRunCompletionService.ValidationSnapshotMismatchException.class);
    }

    @Test
    void shouldRejectContractVersionMismatch() {
        var started = start();
        jdbcTemplate.update("UPDATE dataset_write_intent SET contract_version = 'contract-v2' WHERE write_intent_id = ?", intentId);
        assertThatThrownBy(() -> loader.load(started.validationRunId(), started.executionToken()))
                .isInstanceOf(ValidationRunCompletionService.ValidationSnapshotMismatchException.class);
    }
}
