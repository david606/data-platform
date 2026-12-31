package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.example.OdsMeituanOrderReadModel;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PointerInitializationResult;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointerRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.mtx.dataplatform.platformmanagement.JacksonObjectMapperTestConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 美团 441 ODS Publication COMMITTED 必须在同一事务写入 DWD 触发 Outbox；
 * 重复提交不得插入第二行。
 */
@ActiveProfiles("test")
@Import(JacksonObjectMapperTestConfiguration.class)
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class MeituanOdsDwdTriggerPublicationIntegrationTest {

    private static final byte[] HASH = new byte[32];

    @Autowired
    private DatasetPublicationService publicationService;
    @Autowired
    private PublishedPointerRepository pointerRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String datasetId;
    private String intentId;
    private String manifestId;
    private String validationRunId;
    private String versionId;
    private String publicationId;

    @BeforeEach
    void createPreparedMeituanOdsPublication() {
        datasetId = OdsMeituanOrderReadModel.DATASET_ID;
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        intentId = "mt-dwd-intent-" + suffix;
        manifestId = "mt-dwd-manifest-" + suffix;
        validationRunId = "mt-dwd-validation-" + suffix;
        versionId = "mt-dwd-version-" + suffix;
        publicationId = "mt-dwd-publication-" + suffix;

        jdbcTemplate.update("DELETE FROM dataset_publication_event_outbox WHERE publication_id LIKE 'mt-dwd-publication-%'");
        jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", datasetId);
        jdbcTemplate.update("DELETE FROM dataset_publication WHERE dataset_id = ?", datasetId);
        jdbcTemplate.update("DELETE FROM dataset_version WHERE dataset_id = ?", datasetId);

        PointerInitializationResult pointer = pointerRepository.initialize(datasetId);
        assertThat(pointer.pointer().pointerRevision()).isZero();

        jdbcTemplate.update("""
                INSERT INTO dataset_write_intent (
                    write_intent_id, dataset_id, task_id, attempt_id, fencing_token,
                    caller_scope, idempotency_key, request_hash,
                    pipeline_id, pipeline_version, input_manifest_ref, input_manifest_digest,
                    contract_id, contract_version, output_schema_version, contract_digest,
                    expected_pointer_revision, expected_dataset_version_id,
                    selected_validation_run_id, status, state_revision, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, 1,
                    'meituan-dwd-trigger-test', ?, ?,
                    'pipeline', 'v1', 'input-manifest', ?,
                    'contract', 'v1', 'schema-v1', ?,
                    0, NULL, NULL, 'PUBLISHING', 4, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """,
                intentId, datasetId, "ods-task-" + suffix, "ods-attempt-" + suffix,
                intentId, HASH, HASH, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, claim_generation, member_count, registered_at
                ) VALUES (?, ?, 'manifest-ref', ?, 'manifest-v1', 1, 1, UTC_TIMESTAMP(6))
                """, manifestId, intentId, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_manifest_object (
                    manifest_object_id, manifest_id, object_key, logical_object_id,
                    object_kind, physical_locator, physical_object_version, schema_digest,
                    content_digest, row_count, byte_size, registered_at
                ) VALUES (
                    ?, ?, 'object-1', 'ods-meituan-order', 'TABLE',
                    'doris://data_platform_poc/ods_meituan_order/t/a/1/1', 'object-version-1', ?,
                    ?, 1, 128, UTC_TIMESTAMP(6)
                )
                """, "mt-dwd-object-" + suffix, manifestId, HASH, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_validation_run (
                    validation_run_id, write_intent_id, manifest_id, manifest_digest,
                    contract_version, rule_set_id, rule_set_version, result,
                    required_rule_count, passed_rule_count, failed_rule_count,
                    indeterminate_rule_count, started_at, completed_at, created_at
                ) VALUES (
                    ?, ?, ?, ?, 'v1', 'default', 'v1', 'PASSED',
                    1, 1, 0, 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, validationRunId, intentId, manifestId, HASH);

        jdbcTemplate.update("""
                UPDATE dataset_write_intent SET selected_validation_run_id = ? WHERE write_intent_id = ?
                """, validationRunId, intentId);

        jdbcTemplate.update("""
                INSERT INTO dataset_version (
                    dataset_version_id, dataset_id, dataset_version, write_intent_id,
                    manifest_id, manifest_digest, schema_version, contract_id, contract_version,
                    contract_digest, created_at, content_state
                ) VALUES (?, ?, ?, ?, ?, ?, 'schema-v1', 'contract', 'v1', ?, UTC_TIMESTAMP(6), 'PREPARED')
                """, versionId, datasetId, "v-" + suffix, intentId, manifestId, HASH, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_publication (
                    publication_id, dataset_id, publication_type, write_intent_id,
                    target_dataset_version_id, previous_dataset_version_id,
                    expected_pointer_revision, request_hash, status, state_revision,
                    actor_id, created_at, updated_at
                ) VALUES (
                    ?, ?, 'PUBLISH', ?, ?, NULL,
                    0, ?, 'PREPARED', 0,
                    'meituan-dwd-trigger-test', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, publicationId, datasetId, intentId, versionId, HASH);

        String[][] intentTransitions = {
                {null, "OPEN", "WRITE_INTENT_CREATED"},
                {"OPEN", "OUTPUT_REGISTERED", "OUTPUT_MANIFEST_REGISTERED"},
                {"OUTPUT_REGISTERED", "VALIDATING", "VALIDATION_STARTED"},
                {"VALIDATING", "READY_TO_PUBLISH", "REQUIRED_VALIDATION_PASSED"},
                {"READY_TO_PUBLISH", "PUBLISHING", "PUBLISH_PREPARED"}
        };
        for (int i = 0; i < intentTransitions.length; i++) {
            jdbcTemplate.update("""
                    INSERT INTO dataset_publication_state_transition (
                        transition_id, aggregate_type, aggregate_id, transition_no,
                        from_state, to_state, reason_code, actor_id, occurred_at
                    ) VALUES (?, 'WRITE_INTENT', ?, ?, ?, ?, ?,
                              'meituan-dwd-trigger-test', UTC_TIMESTAMP(6))
                    """,
                    "mt-dwd-intent-audit-" + suffix + "-" + i,
                    intentId, i,
                    intentTransitions[i][0],
                    intentTransitions[i][1],
                    intentTransitions[i][2]);
        }
    }

    @AfterEach
    void deleteFixtures() {
        if (publicationId == null) {
            return;
        }
        jdbcTemplate.update("""
                DELETE FROM dataset_publication_state_transition
                WHERE (aggregate_type = 'POINTER' AND aggregate_id = ?)
                   OR (aggregate_type = 'PUBLICATION' AND aggregate_id = ?)
                   OR (aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?)
                """, datasetId, publicationId, intentId);
        jdbcTemplate.update("DELETE FROM dataset_publication_event_outbox WHERE publication_id = ?", publicationId);
        jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", datasetId);
        jdbcTemplate.update("DELETE FROM dataset_publication WHERE publication_id = ?", publicationId);
        jdbcTemplate.update("DELETE FROM dataset_version WHERE dataset_version_id = ?", versionId);
        jdbcTemplate.update("UPDATE dataset_write_intent SET selected_validation_run_id = NULL WHERE write_intent_id = ?",
                intentId);
        jdbcTemplate.update("DELETE FROM dataset_validation_run WHERE validation_run_id = ?", validationRunId);
        jdbcTemplate.update("DELETE FROM dataset_manifest_object WHERE manifest_id = ?", manifestId);
        jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE manifest_id = ?", manifestId);
        jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", intentId);
    }

    @Test
    void incompleteClaimFactsRollBackPublicationAndDoNotWriteOutbox() {
        jdbcTemplate.update(
                "UPDATE dataset_output_manifest SET claim_generation = NULL WHERE manifest_id = ?",
                manifestId);

        assertThatThrownBy(() -> publicationService.publish(publicationId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MeituanOdsDwdTriggerOutboxWriter.ODS_CLAIM_FACTS_INCOMPLETE);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dataset_publication WHERE publication_id = ?",
                String.class, publicationId)).isEqualTo("PREPARED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_publication_event_outbox WHERE publication_id = ?",
                Integer.class, publicationId)).isZero();
    }

    @Test
    void committedMeituanOdsPublicationWritesOneOutboxRowAndRetryDoesNotDuplicate() {
        publicationService.publish(publicationId);
        publicationService.publish(publicationId);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_publication_event_outbox WHERE publication_id = ?",
                Integer.class, publicationId)).isEqualTo(1);
        String payload = jdbcTemplate.queryForObject(
                "SELECT event_payload FROM dataset_publication_event_outbox WHERE publication_id = ?",
                String.class, publicationId);
        assertThat(payload).contains("\"eventType\":\"dataset.publication.committed\"");
        assertThat(payload).contains("\"datasetId\":\"dataset.example.meituan-order\"");
        assertThat(payload).contains("ods-row://ods_meituan_order/ods-task-");
    }
}
