package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.platformmanagement.publication.pointer.PointerInitializationResult;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointerRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.mtx.dataplatform.platformmanagement.JacksonObjectMapperTestConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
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
@ActiveProfiles("test")
@Import(JacksonObjectMapperTestConfiguration.class)
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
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
    private String competingPublicationId;

    /**


     * <pre>


     * 构造 PREPARED Publication 测试夹具


     * 用途：在真实测试库中创建 Pointer、Intent、Manifest、Validation、Dataset Version 和 PREPARED Publication，供最终提交事务测试使用。


     * </pre>


     */


    @BeforeEach
    void createPreparedPublication() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        datasetId = "pub-" + suffix;
        intentId = datasetId + "-intent";
        manifestId = datasetId + "-manifest";
        validationRunId = datasetId + "-validation";
        versionId = datasetId + "-version";
        publicationId = datasetId + "-publication";
        competingPublicationId = datasetId + "-competing-publication";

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
                    'publication-service-test', ?, ?,
                    'pipeline', 'v1', 'input-manifest', ?,
                    'contract', 'v1', 'schema-v1', ?,
                    0, NULL, NULL, 'PUBLISHING', 4, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """,
                intentId, datasetId, datasetId + "-task", datasetId + "-attempt",
                intentId, HASH, HASH, HASH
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
                    manifest_id, manifest_digest, schema_version, contract_id, contract_version,
                    contract_digest, created_at, content_state
                ) VALUES (?, ?, 'v1', ?, ?, ?, 'schema-v1', 'contract', 'v1', ?, UTC_TIMESTAMP(6), 'PREPARED')
                """, versionId, datasetId, intentId, manifestId, HASH, HASH);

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

        String[][] intentTransitions = {
                {null, "OPEN", "WRITE_INTENT_CREATED"},
                {"OPEN", "OUTPUT_REGISTERED", "OUTPUT_MANIFEST_REGISTERED"},
                {"OUTPUT_REGISTERED", "VALIDATING", "VALIDATION_STARTED"},
                {"VALIDATING", "READY_TO_PUBLISH", "REQUIRED_VALIDATION_PASSED"},
                {"READY_TO_PUBLISH", "PUBLISHING", "PUBLISH_PREPARED"}
        };
        for (int i = 0; i < intentTransitions.length; i++) {
            String[] transition = intentTransitions[i];
            jdbcTemplate.update("""
                    INSERT INTO dataset_publication_state_transition (
                        transition_id, aggregate_type, aggregate_id, transition_no,
                        from_state, to_state, reason_code, actor_id, occurred_at
                    ) VALUES (?, 'WRITE_INTENT', ?, ?, ?, ?, ?,
                              'publication-service-test', UTC_TIMESTAMP(6))
                    """,
                    datasetId + "-intent-audit-" + i,
                    intentId,
                    i,
                    transition[0],
                    transition[1],
                    transition[2]
            );
        }
    }

    /**


     * <pre>


     * 清理当前测试创建的数据


     * 用途：按外键依赖顺序删除本测试使用的记录，不触碰其他 Dataset 的测试数据。


     * </pre>


     */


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
        jdbcTemplate.update("DELETE FROM dataset_publication_event_outbox WHERE publication_id IN (?, ?)",
                publicationId, competingPublicationId);
        jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", datasetId);
        jdbcTemplate.update("DELETE FROM dataset_publication WHERE publication_id IN (?, ?)", publicationId, competingPublicationId);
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

    /**


     * <pre>


     * 验证发布原子提交和重复请求幂等


     * 用途：确认 Pointer、Version、Publication、Intent 与审计一起提交，重复提交返回同一结果且不再次推进 Revision。


     * </pre>


     */


    /**
     * <pre>
     * 验证 Pointer 已被其他 Publication 推进时只报告冲突候选
     * 用途：确保对账接口识别 PREPARED Publication 的预期 Revision 已过期，
     *       但不擅自修改 Publication、Intent、Dataset Version 或 Published Pointer。
     * </pre>
     */
    @Test
    void shouldReportConflictCandidateWithoutMutatingPublicationOrPointer() {
        // 使用独立的 ROLLBACK Publication 代表已完成的后续指针推进者。
        jdbcTemplate.update("""
                INSERT INTO dataset_publication (
                    publication_id, dataset_id, publication_type, write_intent_id,
                    target_dataset_version_id, previous_dataset_version_id,
                    expected_pointer_revision, request_hash, status, state_revision,
                    actor_id, created_at, updated_at, committed_at
                ) VALUES (?, ?, 'ROLLBACK', NULL, ?, NULL, 0, ?, 'COMMITTED', 1,
                          'publication-service-test', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, competingPublicationId, datasetId, versionId, HASH);
        jdbcTemplate.update("""
                UPDATE dataset_published_pointer
                SET current_dataset_version_id = ?,
                    current_publication_id = ?,
                    pointer_revision = 1,
                    updated_at = UTC_TIMESTAMP(6)
                WHERE dataset_id = ?
                """, versionId, competingPublicationId, datasetId);

        DatasetPublicationService.PublicationReconciliation result = publicationService.reconcile(publicationId);

        assertThat(result.classification()).isEqualTo("CONFLICT_CANDIDATE");
        assertThat(result.currentPointerRevision()).isEqualTo(1L);
        assertThat(result.currentPublicationId()).isEqualTo(competingPublicationId);
        assertThat(result.reason()).contains("advanced beyond");

        // 对账是诊断操作，不得执行冲突裁决或修改任何持久化状态。
        assertThat(status("dataset_publication", "publication_id", publicationId)).isEqualTo("PREPARED");
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("PUBLISHING");
        assertThat(contentState()).isEqualTo("PREPARED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                """, Long.class, datasetId)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT current_publication_id FROM dataset_published_pointer WHERE dataset_id = ?
                """, String.class, datasetId)).isEqualTo(competingPublicationId);
    }

    /**
     * <pre>
     * 验证 PREPARED Publication 已被 Pointer 引用时报告不变量违例
     * 用途：覆盖 Pointer 已指向本 Publication、但 Publication 仍未提交的异常组合。
     * 对账只能报告持久化事实，不得自动补写 COMMITTED 或推进其他状态。
     * </pre>
     */
    @Test
    void shouldReportInvariantViolationWhenPreparedPublicationIsAlreadyReferencedByPointer() {
        jdbcTemplate.update("""
                UPDATE dataset_published_pointer
                SET current_dataset_version_id = ?,
                    current_publication_id = ?,
                    pointer_revision = 1,
                    updated_at = UTC_TIMESTAMP(6)
                WHERE dataset_id = ?
                """, versionId, publicationId, datasetId);

        DatasetPublicationService.PublicationReconciliation result = publicationService.reconcile(publicationId);

        assertThat(result.classification()).isEqualTo("INVARIANT_VIOLATION");
        assertThat(result.publicationStatus()).isEqualTo("PREPARED");
        assertThat(result.currentPointerRevision()).isEqualTo(1L);
        assertThat(result.currentDatasetVersionId()).isEqualTo(versionId);
        assertThat(result.currentPublicationId()).isEqualTo(publicationId);
        assertThat(result.reason()).contains("already referenced");

        // 诊断不得把不完整的控制面状态自动修复成已提交状态。
        assertThat(status("dataset_publication", "publication_id", publicationId)).isEqualTo("PREPARED");
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("PUBLISHING");
        assertThat(contentState()).isEqualTo("PREPARED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                """, Long.class, datasetId)).isEqualTo(1L);
    }

    @Test
    void shouldReadPersistedPublicationAndPointerFactsBeforeCommit() {
        DatasetPublicationService.PublicationStatus status = publicationService.getStatus(publicationId);

        assertThat(status.publicationId()).isEqualTo(publicationId);
        assertThat(status.publicationStatus()).isEqualTo("PREPARED");
        assertThat(status.intentStatus()).isEqualTo("PUBLISHING");
        assertThat(status.expectedPointerRevision()).isZero();
        assertThat(status.currentPointerRevision()).isZero();
        assertThat(status.currentDatasetVersionId()).isNull();
        assertThat(status.currentPublicationId()).isNull();
        assertThat(status.committedAt()).isNull();
    }

    @Test
    void shouldClassifyPreparedPublicationAsRecoveryBlockedWhenControlFactsAreConsistent() {
        DatasetPublicationService.PublicationReconciliation result = publicationService.reconcile(publicationId);
        assertThat(result.classification()).isEqualTo("RECOVERY_BLOCKED");
        assertThat(result.publicationStatus()).isEqualTo("PREPARED");
        assertThat(result.intentStatus()).isEqualTo("PUBLISHING");
        assertThat(result.versionContentState()).isEqualTo("PREPARED");
        assertThat(result.validationRunStatus()).isEqualTo("COMPLETED");
        assertThat(result.validationResult()).isEqualTo("PASSED");
        assertThat(result.manifestMemberCount()).isEqualTo(1);
        assertThat(result.actualManifestMemberCount()).isEqualTo(1L);
        assertThat(result.currentPointerRevision()).isZero();
        assertThat(result.reason()).contains("physical output verification");
    }

    @Test
    void shouldClassifyCommittedPublicationAsAlreadyCommitted() {
        publicationService.publish(publicationId);
        DatasetPublicationService.PublicationReconciliation result = publicationService.reconcile(publicationId);
        assertThat(result.classification()).isEqualTo("ALREADY_COMMITTED");
        assertThat(result.publicationStatus()).isEqualTo("COMMITTED");
        assertThat(result.intentStatus()).isEqualTo("PUBLISHED");
        assertThat(result.versionContentState()).isEqualTo("AVAILABLE");
    }

    @Test
    void shouldReportControlFactsMismatchWhenPreparedIntentIsNoLongerPublishing() {
        jdbcTemplate.update("UPDATE dataset_write_intent SET status = 'FAILED_FINAL' WHERE write_intent_id = ?", intentId);
        DatasetPublicationService.PublicationReconciliation result = publicationService.reconcile(publicationId);
        assertThat(result.classification()).isEqualTo("CONTROL_FACTS_MISMATCH");
        assertThat(result.reason()).contains("inconsistent");
        assertThat(status("dataset_publication", "publication_id", publicationId)).isEqualTo("PREPARED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?",
                Long.class, datasetId)).isZero();
    }

    @Test
    void shouldReportControlFactsMismatchWhenDatasetVersionContractIdentityDiffersFromIntent() {
        jdbcTemplate.update("""
                UPDATE dataset_version
                SET contract_id = 'different-contract'
                WHERE dataset_version_id = ?
                """, versionId);

        DatasetPublicationService.PublicationReconciliation result = publicationService.reconcile(publicationId);

        assertThat(result.classification()).isEqualTo("CONTROL_FACTS_MISMATCH");
        assertThat(result.reason()).contains("Contract identity");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?",
                Long.class, datasetId)).isZero();
    }

    @Test
    void shouldRejectCommitWhenDatasetVersionContractDigestDiffersFromIntent() {
        byte[] differentDigest = new byte[32];
        differentDigest[0] = 1;
        jdbcTemplate.update("""
                UPDATE dataset_version
                SET contract_digest = ?
                WHERE dataset_version_id = ?
                """, differentDigest, versionId);

        assertThatThrownBy(() -> publicationService.publish(publicationId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("target Dataset Version");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?",
                Long.class, datasetId)).isZero();
        assertThat(status("dataset_publication", "publication_id", publicationId)).isEqualTo("PREPARED");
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
                   OR (aggregate_type = 'WRITE_INTENT' AND aggregate_id = ? AND transition_no = 5)
                """, Integer.class, datasetId, publicationId, intentId)).isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_publication_event_outbox WHERE publication_id = ?",
                Integer.class, publicationId)).isZero();
    }

    /**


     * <pre>


     * 验证审计写入失败时整体回滚


     * 用途：通过制造审计唯一键冲突，确认 Pointer 和所有发布状态均保持提交前状态。


     * </pre>


     */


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

    /**


     * <pre>


     * 验证未通过的 Validation 阻止发布


     * 用途：确认选定 Validation Run 非 PASSED 时不推进 Pointer，也不改变 Publication、Version 和 Intent。


     * </pre>


     */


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

    /**
     * <pre>
     * 读取测试 Dataset Version 内容状态
     * 用途：查询当前测试版本的 content_state，用于断言发布前后状态。
     * </pre>
     */
    private String contentState() {
        return jdbcTemplate.queryForObject(
                "SELECT content_state FROM dataset_version WHERE dataset_version_id = ?",
                String.class,
                versionId
        );
    }

    /**
     * <pre>
     * 读取测试聚合状态
     * 用途：按受控表名和主键查询状态字段，供集成测试断言状态转换结果。
     * </pre>
     */
    private String status(String table, String keyColumn, String key) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM " + table + " WHERE " + keyColumn + " = ?",
                String.class,
                key
        );
    }
}
