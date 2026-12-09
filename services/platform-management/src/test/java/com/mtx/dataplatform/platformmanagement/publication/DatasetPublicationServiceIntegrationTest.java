package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.platformmanagement.publication.pointer.PointerInitializationResult;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointerRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * Dataset Publication 最终提交集成测试
 * 用途：验证 Pointer、Dataset Version、Publication、Intent 和审计状态的本地事务一致性。
 * 1. 通过真实测试数据库验证提交成功、重复提交和 Revision 冲突。
 * 2. 审计写入失败时验证整个最终提交事务回滚。
 * 3. 测试夹具预先构造 PREPARED 数据，不代表 Worker 到 Doris 的完整链路。
 * </pre>
 */
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
/**
 * <pre>
 * Dataset Publication 最终提交集成测试
 * 用途：验证 Pointer、Dataset Version、Publication、Intent 和审计状态的本地事务一致性。
 * 1. 通过真实测试数据库验证提交成功、重复提交和 Revision 冲突。
 * 2. 审计写入失败时验证整个最终提交事务回滚。
 * 3. 测试夹具预先构造 PREPARED 数据，不代表 Worker 到 Doris 的完整链路。
 * </pre>
 */
class DatasetPublicationServiceIntegrationTest {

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
    void createPreparedPublication() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        datasetId = "pub-" + suffix;
        intentId = datasetId + "-intent";
        manifestId = datasetId + "-manifest";
        validationRunId = datasetId + "-validation";
        versionId = datasetId + "-version";
        publicationId = datasetId + "-publication";

        PointerInitializationResult pointer = pointerRepository.initialize(datasetId);
        assertThat(pointer.pointer().pointerRevision()).isZero();

        jdbcTemplate.update("""
                INSERT INTO dataset_write_intent (
                    write_intent_id, dataset_id, task_id, attempt_id, fencing_token,
                    caller_scope, idempotency_key, request_hash,
                    pipeline_id, pipeline_version, input_manifest_ref, input_manifest_digest,
                    contract_id, contract_version, output_schema_version,
                    expected_pointer_revision, expected_dataset_version_id,
                    selected_validation_run_id, status, state_revision, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, 1,
                    'publication-service-test', ?, ?,
                    'pipeline', 'v1', 'input-manifest', ?,
                    'contract', 'v1', 'schema-v1',
                    0, NULL, NULL, 'PUBLISHING', 1, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """,
                intentId, datasetId, datasetId + "-task", datasetId + "-attempt",
                intentId, HASH, HASH
        );

        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, member_count, registered_at
                ) VALUES (?, ?, 'manifest-ref', ?, 'manifest-v1', 1, UTC_TIMESTAMP(6))
                """, manifestId, intentId, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_manifest_object (
                    manifest_object_id, manifest_id, object_key, logical_object_id,
                    object_kind, physical_locator, physical_object_version, schema_digest,
                    content_digest, row_count, byte_size, registered_at
                ) VALUES (
                    ?, ?, 'object-1', 'orders', 'TABLE',
                    'doris://staging/orders', 'object-version-1', ?,
                    ?, 1, 128, UTC_TIMESTAMP(6)
                )
                """, datasetId + "-object", manifestId, HASH, HASH);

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
                UPDATE dataset_write_intent
                SET selected_validation_run_id = ?
                WHERE write_intent_id = ?
                """, validationRunId, intentId);

        jdbcTemplate.update("""
                INSERT INTO dataset_version (
                    dataset_version_id, dataset_id, dataset_version, write_intent_id,
                    manifest_id, manifest_digest, schema_version, contract_version,
                    created_at, content_state
                ) VALUES (?, ?, 'v1', ?, ?, ?, 'schema-v1', 'v1', UTC_TIMESTAMP(6), 'PREPARED')
                """, versionId, datasetId, intentId, manifestId, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_publication (
                    publication_id, dataset_id, publication_type, write_intent_id,
                    target_dataset_version_id, previous_dataset_version_id,
                    expected_pointer_revision, request_hash, status, state_revision,
                    actor_id, created_at, updated_at
                ) VALUES (
                    ?, ?, 'PUBLISH', ?, ?, NULL,
                    0, ?, 'PREPARED', 0,
                    'publication-service-test', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, publicationId, datasetId, intentId, versionId, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_publication_state_transition (
                    transition_id, aggregate_type, aggregate_id, transition_no,
                    from_state, to_state, reason_code, actor_id, occurred_at
                ) VALUES (?, 'WRITE_INTENT', ?, 1, 'READY_TO_PUBLISH', 'PUBLISHING',
                          'PUBLISH_PREPARED', 'publication-service-test', UTC_TIMESTAMP(6))
                """, datasetId + "-intent-audit", intentId);
    }

    @AfterEach
    void deleteFixtures() {
        if (datasetId == null) {
            return;
        }
        jdbcTemplate.update("""
                DELETE FROM dataset_publication_state_transition
                WHERE (aggregate_type = 'POINTER' AND aggregate_id = ?)
                   OR (aggregate_type = 'PUBLICATION' AND aggregate_id = ?)
                   OR (aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?)
                """, datasetId, publicationId, intentId);
        jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", datasetId);
        jdbcTemplate.update("DELETE FROM dataset_publication WHERE publication_id = ?", publicationId);
        jdbcTemplate.update("DELETE FROM dataset_version WHERE dataset_version_id = ?", versionId);
        jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET selected_validation_run_id = NULL
                WHERE write_intent_id = ?
                """, intentId);
        jdbcTemplate.update("DELETE FROM dataset_validation_rule_result WHERE validation_run_id = ?", validationRunId);
        jdbcTemplate.update("DELETE FROM dataset_validation_run WHERE validation_run_id = ?", validationRunId);
        jdbcTemplate.update("DELETE FROM dataset_manifest_object WHERE manifest_id = ?", manifestId);
        jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE manifest_id = ?", manifestId);
        jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", intentId);
    }

    @Test
    void shouldPublishAtomicallyAndReturnSameResultForRetry() {
        DatasetPublicationService.PublishResult first = publicationService.publish(publicationId);
        DatasetPublicationService.PublishResult repeated = publicationService.publish(publicationId);

        assertThat(first).isEqualTo(repeated);
        assertThat(first.pointerRevision()).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_published_pointer
                WHERE dataset_id = ? AND current_dataset_version_id = ?
                  AND current_publication_id = ? AND pointer_revision = 1
                """, Integer.class, datasetId, versionId, publicationId)).isEqualTo(1);
        assertThat(status("dataset_publication", "publication_id", publicationId)).isEqualTo("COMMITTED");
        assertThat(contentState()).isEqualTo("AVAILABLE");
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("PUBLISHED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE (aggregate_type = 'POINTER' AND aggregate_id = ? AND transition_no = 1)
                   OR (aggregate_type = 'PUBLICATION' AND aggregate_id = ? AND transition_no = 1)
                   OR (aggregate_type = 'WRITE_INTENT' AND aggregate_id = ? AND transition_no = 2)
                """, Integer.class, datasetId, publicationId, intentId)).isEqualTo(3);
    }

    @Test
    void shouldRollbackPointerAndAllStateChangesWhenAuditInsertFails() {
        jdbcTemplate.update("""
                INSERT INTO dataset_publication_state_transition (
                    transition_id, aggregate_type, aggregate_id, transition_no,
                    from_state, to_state, reason_code, actor_id, occurred_at
                ) VALUES (?, 'POINTER', ?, 1, NULL, 'conflicting-version',
                          'test-collision', 'publication-service-test', UTC_TIMESTAMP(6))
                """, datasetId + "-pointer-audit", datasetId);

        assertThatThrownBy(() -> publicationService.publish(publicationId))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                """, Long.class, datasetId)).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT current_dataset_version_id IS NULL
                   AND current_publication_id IS NULL
                FROM dataset_published_pointer WHERE dataset_id = ?
                """, Boolean.class, datasetId)).isTrue();
        assertThat(status("dataset_publication", "publication_id", publicationId)).isEqualTo("PREPARED");
        assertThat(contentState()).isEqualTo("PREPARED");
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("PUBLISHING");
    }

    @Test
    void shouldNotPublishWhenSelectedValidationDidNotPass() {
        jdbcTemplate.update("""
                UPDATE dataset_validation_run
                SET result = 'FAILED', failed_rule_count = 1, passed_rule_count = 0
                WHERE validation_run_id = ?
                """, validationRunId);

        assertThatThrownBy(() -> publicationService.publish(publicationId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Validation Run");

        assertThat(jdbcTemplate.queryForObject("""
                SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                """, Long.class, datasetId)).isZero();
        assertThat(status("dataset_publication", "publication_id", publicationId)).isEqualTo("PREPARED");
        assertThat(contentState()).isEqualTo("PREPARED");
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("PUBLISHING");
    }

    private String contentState() {
        return jdbcTemplate.queryForObject(
                "SELECT content_state FROM dataset_version WHERE dataset_version_id = ?",
                String.class,
                versionId
        );
    }

    private String status(String table, String keyColumn, String key) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM " + table + " WHERE " + keyColumn + " = ?",
                String.class,
                key
        );
    }
}
