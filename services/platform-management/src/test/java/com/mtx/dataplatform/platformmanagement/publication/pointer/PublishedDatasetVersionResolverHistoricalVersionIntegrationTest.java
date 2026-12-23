package com.mtx.dataplatform.platformmanagement.publication.pointer;

import com.mtx.dataplatform.platformmanagement.publication.DatasetPublicationPreparationService;
import com.mtx.dataplatform.platformmanagement.publication.DatasetPublicationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * 历史 Dataset Version 解析集成测试
 * 用途：使用真实 MySQL 验证「显式 datasetVersionId 查询历史已发布版本」的控制面解析行为。
 * 1. 通过真实 Preparation + Publication 提交路径产生多个已发布版本，不伪造 COMMITTED 状态。
 * 2. 每个用例使用独立 Dataset ID，只清理自己创建的记录，不影响其他测试或 dev 数据。
 * 3. 覆盖默认 Pointer 行为不变、历史版本可解析、未发布/跨 Dataset/缺 Manifest 明确失败。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.discovery.enabled=false")
class PublishedDatasetVersionResolverHistoricalVersionIntegrationTest {

    private static final byte[] DIGEST_ONE = filled(0x11);
    private static final byte[] DIGEST_TWO = filled(0x22);

    @Autowired
    private PublishedDatasetVersionResolver resolver;

    @Autowired
    private DatasetPublicationPreparationService preparationService;

    @Autowired
    private DatasetPublicationService publicationService;

    @Autowired
    private PublishedPointerRepository pointerRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> datasetIds = new ArrayList<>();
    private final List<String> writeIntentIds = new ArrayList<>();

    @AfterEach
    void deleteFixtures() {
        for (String datasetId : datasetIds) {
            jdbcTemplate.update("""
                    DELETE FROM dataset_publication_state_transition
                    WHERE aggregate_id IN (
                        SELECT write_intent_id FROM dataset_write_intent WHERE dataset_id = ?
                    )
                       OR (aggregate_type = 'POINTER' AND aggregate_id = ?)
                       OR aggregate_id IN (
                        SELECT publication_id FROM dataset_publication WHERE dataset_id = ?
                    )
                    """, datasetId, datasetId, datasetId);
            jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", datasetId);
            jdbcTemplate.update("DELETE FROM dataset_publication WHERE dataset_id = ?", datasetId);
            // Intent 通过 expected_dataset_version_id 引用 Version，必须先解除该引用才能删除 Version。
            jdbcTemplate.update("""
                    UPDATE dataset_write_intent SET expected_dataset_version_id = NULL
                    WHERE dataset_id = ?
                    """, datasetId);
            jdbcTemplate.update("DELETE FROM dataset_version WHERE dataset_id = ?", datasetId);
            jdbcTemplate.update("""
                    UPDATE dataset_write_intent SET selected_validation_run_id = NULL
                    WHERE dataset_id = ?
                    """, datasetId);
            jdbcTemplate.update("""
                    DELETE result FROM dataset_validation_rule_result result
                    INNER JOIN dataset_validation_run run
                        ON run.validation_run_id = result.validation_run_id
                    INNER JOIN dataset_write_intent intent
                        ON intent.write_intent_id = run.write_intent_id
                    WHERE intent.dataset_id = ?
                    """, datasetId);
            jdbcTemplate.update("""
                    DELETE run FROM dataset_validation_run run
                    INNER JOIN dataset_write_intent intent
                        ON intent.write_intent_id = run.write_intent_id
                    WHERE intent.dataset_id = ?
                    """, datasetId);
            jdbcTemplate.update("""
                    DELETE object FROM dataset_manifest_object object
                    INNER JOIN dataset_output_manifest manifest
                        ON manifest.manifest_id = object.manifest_id
                    INNER JOIN dataset_write_intent intent
                        ON intent.write_intent_id = manifest.write_intent_id
                    WHERE intent.dataset_id = ?
                    """, datasetId);
            jdbcTemplate.update("""
                    DELETE manifest FROM dataset_output_manifest manifest
                    INNER JOIN dataset_write_intent intent
                        ON intent.write_intent_id = manifest.write_intent_id
                    WHERE intent.dataset_id = ?
                    """, datasetId);
            jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE dataset_id = ?", datasetId);
        }
    }

    /**
     * 默认解析行为必须保持不变：不传版本时仍返回 Pointer 当前指向的版本。
     */
    @Test
    void shouldKeepDefaultPointerResolutionUnchangedAfterSecondPublication() {
        String datasetId = newDatasetId();
        PublishedVersion first = publishNewVersion(datasetId, "a", 0L, null, DIGEST_ONE);
        PublishedVersion second = publishNewVersion(datasetId, "b", 1L, first.versionId(), DIGEST_TWO);

        var defaultSnapshot = resolver.resolve(datasetId);

        assertThat(defaultSnapshot.datasetVersionId()).isEqualTo(second.versionId());
        assertThat(defaultSnapshot.publicationId()).isEqualTo(second.publicationId());
        assertThat(defaultSnapshot.pointerRevision()).isEqualTo(2L);
    }

    /**
     * 显式指定当前版本时，结果必须与默认查询一致。
     */
    @Test
    void shouldResolveCurrentVersionIdenticallyThroughExplicitVersionQuery() {
        String datasetId = newDatasetId();
        PublishedVersion first = publishNewVersion(datasetId, "a", 0L, null, DIGEST_ONE);
        PublishedVersion second = publishNewVersion(datasetId, "b", 1L, first.versionId(), DIGEST_TWO);

        var defaultSnapshot = resolver.resolve(datasetId);
        var explicitSnapshot = resolver.resolveVersion(datasetId, second.versionId());

        assertThat(explicitSnapshot).isEqualTo(defaultSnapshot);
    }

    /**
     * 发布新版本后，旧版本仍然可以按其 datasetVersionId 解析到自身的 Manifest 成员。
     */
    @Test
    void shouldResolveHistoricalVersionAfterANewerVersionWasPublished() {
        String datasetId = newDatasetId();
        PublishedVersion first = publishNewVersion(datasetId, "a", 0L, null, DIGEST_ONE);
        PublishedVersion second = publishNewVersion(datasetId, "b", 1L, first.versionId(), DIGEST_TWO);

        var historical = resolver.resolveVersion(datasetId, first.versionId());
        var current = resolver.resolve(datasetId);

        assertThat(historical.datasetVersionId()).isEqualTo(first.versionId());
        assertThat(historical.publicationId()).isEqualTo(first.publicationId());
        assertThat(historical.manifestId()).isEqualTo(first.manifestId());
        // 该版本成为当前版本时的 Pointer Revision 应保留为发布当时的值，而不是当前 Revision。
        assertThat(historical.pointerRevision()).isEqualTo(1L);
        assertThat(historical.members()).hasSize(1);
        assertThat(historical.members().getFirst().objectKey()).isEqualTo(first.objectKey());

        assertThat(current.datasetVersionId()).isEqualTo(second.versionId());
        assertThat(current.pointerRevision()).isEqualTo(2L);
        assertThat(current.members().getFirst().objectKey()).isEqualTo(second.objectKey());
    }

    /**
     * 不存在的版本必须明确返回「版本不存在」。
     */
    @Test
    void shouldRejectUnknownDatasetVersion() {
        String datasetId = newDatasetId();
        publishNewVersion(datasetId, "a", 0L, null, DIGEST_ONE);

        assertThatThrownBy(() -> resolver.resolveVersion(datasetId, "version-does-not-exist"))
                .isInstanceOf(PublishedDatasetVersionResolver.DatasetVersionNotFoundException.class);
    }

    /**
     * 其他数据集的版本必须被拒绝，且不能借错误差异探测其存在性。
     */
    @Test
    void shouldRejectVersionOwnedByAnotherDataset() {
        String datasetId = newDatasetId();
        String otherDatasetId = newDatasetId();
        publishNewVersion(datasetId, "a", 0L, null, DIGEST_ONE);
        PublishedVersion otherVersion = publishNewVersion(otherDatasetId, "a", 0L, null, DIGEST_ONE);

        assertThatThrownBy(() -> resolver.resolveVersion(datasetId, otherVersion.versionId()))
                .isInstanceOf(PublishedDatasetVersionResolver.DatasetVersionNotFoundException.class);
    }

    /**
     * 已准备但未提交的版本必须被拒绝，不能按已发布版本返回。
     */
    @Test
    void shouldRejectPreparedButUnpublishedVersion() {
        String datasetId = newDatasetId();
        var prepared = prepareIntent(datasetId, "a", 0L, null, DIGEST_ONE);

        assertThatThrownBy(() -> resolver.resolveVersion(datasetId, prepared.datasetVersionId()))
                .isInstanceOf(PublishedDatasetVersionResolver.DatasetVersionNotPublishedException.class)
                .hasMessageContaining("PREPARED");
    }

    /**
     * 已发布版本缺少 Manifest 成员证据时必须明确失败，且不回退到当前版本。
     */
    @Test
    void shouldRejectPublishedVersionWhoseManifestMembersAreMissing() {
        String datasetId = newDatasetId();
        PublishedVersion first = publishNewVersion(datasetId, "a", 0L, null, DIGEST_ONE);
        PublishedVersion second = publishNewVersion(datasetId, "b", 1L, first.versionId(), DIGEST_TWO);

        jdbcTemplate.update("DELETE FROM dataset_manifest_object WHERE manifest_id = ?", first.manifestId());

        assertThatThrownBy(() -> resolver.resolveVersion(datasetId, first.versionId()))
                .isInstanceOf(PublishedDatasetVersionResolver.DatasetVersionManifestException.class);
        // 默认查询仍然解析当前版本，证明失败没有被静默替换为其他版本。
        assertThat(resolver.resolve(datasetId).datasetVersionId()).isEqualTo(second.versionId());
    }

    // ---------------------------------------------------------------- fixtures

    private String newDatasetId() {
        String datasetId = "hist-" + UUID.randomUUID().toString().replace("-", "");
        datasetIds.add(datasetId);
        pointerRepository.initialize(datasetId);
        return datasetId;
    }

    private record PublishedVersion(String versionId, String publicationId, String manifestId, String objectKey) { }

    private PublishedVersion publishNewVersion(
            String datasetId,
            String suffix,
            long expectedPointerRevision,
            String expectedDatasetVersionId,
            byte[] digest
    ) {
        var prepared = prepareIntent(datasetId, suffix, expectedPointerRevision, expectedDatasetVersionId, digest);
        publicationService.publish(prepared.publicationId());
        return new PublishedVersion(
                prepared.datasetVersionId(),
                prepared.publicationId(),
                manifestIdOf(datasetId, suffix),
                objectKeyOf(datasetId, suffix));
    }

    private DatasetPublicationPreparationService.PreparationResult prepareIntent(
            String datasetId,
            String suffix,
            long expectedPointerRevision,
            String expectedDatasetVersionId,
            byte[] digest
    ) {
        String intentId = datasetId + "-i" + suffix;
        String manifestId = manifestIdOf(datasetId, suffix);
        String objectKey = objectKeyOf(datasetId, suffix);
        String validationRunId = datasetId + "-val" + suffix;
        writeIntentIds.add(intentId);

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
                    'historical-version-test', ?, ?,
                    'pipeline', 'v1', 'input-manifest', ?,
                    'contract', 'contract-v1', 'schema-v1', ?,
                    ?, ?, NULL, 'READY_TO_PUBLISH', 3, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """,
                intentId, datasetId, datasetId + "-task" + suffix, datasetId + "-attempt" + suffix,
                intentId, digest, digest, digest,
                expectedPointerRevision, expectedDatasetVersionId
        );

        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, member_count, registered_at
                ) VALUES (?, ?, 'manifest-ref', ?, 'manifest-v1', 1, UTC_TIMESTAMP(6))
                """, manifestId, intentId, digest);

        jdbcTemplate.update("""
                INSERT INTO dataset_manifest_object (
                    manifest_object_id, manifest_id, object_key, logical_object_id,
                    object_kind, physical_locator, physical_object_version, schema_digest,
                    content_digest, row_count, byte_size, registered_at
                ) VALUES (?, ?, ?, 'orders', 'OBJECT',
                          ?, 'sha256:object', ?, ?, 1, 128, UTC_TIMESTAMP(6))
                """,
                datasetId + "-obj" + suffix, manifestId, objectKey,
                "doris://staging/" + suffix, digest, digest
        );

        jdbcTemplate.update("""
                INSERT INTO dataset_validation_run (
                    validation_run_id, write_intent_id, manifest_id, manifest_digest,
                    contract_version, rule_set_id, rule_set_version, run_status, result,
                    execution_token, lease_expires_at,
                    required_rule_count, passed_rule_count, failed_rule_count,
                    indeterminate_rule_count, started_at, completed_at, created_at
                ) VALUES (?, ?, ?, ?, 'contract-v1', 'rules', 'v1', 'COMPLETED', 'PASSED',
                          NULL, NULL, 1, 1, 0, 0,
                          UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, validationRunId, intentId, manifestId, digest);

        jdbcTemplate.update("""
                UPDATE dataset_write_intent SET selected_validation_run_id = ? WHERE write_intent_id = ?
                """, validationRunId, intentId);

        String[][] transitions = {
                {null, "OPEN", "WRITE_INTENT_CREATED"},
                {"OPEN", "OUTPUT_REGISTERED", "OUTPUT_MANIFEST_REGISTERED"},
                {"OUTPUT_REGISTERED", "VALIDATING", "VALIDATION_STARTED"},
                {"VALIDATING", "READY_TO_PUBLISH", "REQUIRED_VALIDATION_PASSED"}
        };
        for (int i = 0; i < transitions.length; i++) {
            String[] transition = transitions[i];
            jdbcTemplate.update("""
                    INSERT INTO dataset_publication_state_transition (
                        transition_id, aggregate_type, aggregate_id, transition_no,
                        from_state, to_state, reason_code, actor_id, occurred_at
                    ) VALUES (?, 'WRITE_INTENT', ?, ?, ?, ?, ?, 'historical-version-test', UTC_TIMESTAMP(6))
                    """,
                    datasetId + "-audit" + suffix + "-" + i, intentId, i,
                    transition[0], transition[1], transition[2]);
        }

        return preparationService.prepare(intentId, "historical-version-test");
    }

    private static String manifestIdOf(String datasetId, String suffix) {
        return datasetId + "-manifest" + suffix;
    }

    private static String objectKeyOf(String datasetId, String suffix) {
        return "object-" + suffix;
    }

    private static byte[] filled(int value) {
        byte[] digest = new byte[32];
        java.util.Arrays.fill(digest, (byte) value);
        return digest;
    }
}
