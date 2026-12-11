package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointerRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * Dataset Publication 准备集成测试
 * 用途：使用真实 MySQL 验证 READY_TO_PUBLISH 到 PREPARED Publication 的事务边界。
 * 覆盖首次准备、幂等重试、并发重复命令、Pointer 冲突和 Validation 门禁。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class DatasetPublicationPreparationServiceIntegrationTest {

    private static final byte[] HASH = new byte[32];

    @Autowired
    private DatasetPublicationPreparationService preparationService;

    @Autowired
    private DatasetPublicationService publicationService;

    @Autowired
    private com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedDatasetVersionResolver publishedDatasetResolver;

    @Autowired
    private PublishedPointerRepository pointerRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String datasetId;
    private String intentId;
    private String manifestId;
    private String validationRunId;
    private String competingIntentId;
    private String competingManifestId;
    private String competingValidationRunId;

    @BeforeEach
    void createReadyIntent() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        datasetId = "prep-" + suffix;
        intentId = datasetId + "-intent";
        manifestId = datasetId + "-manifest";
        validationRunId = datasetId + "-validation";

        pointerRepository.initialize(datasetId);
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
                    'publication-preparation-test', ?, ?, 'pipeline', 'v1',
                    'input-manifest', ?, 'contract', 'contract-v1', 'schema-v1', ?,
                    0, NULL, NULL, 'READY_TO_PUBLISH', 3, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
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
                ) VALUES (?, ?, 'object-1', 'orders', 'TABLE',
                          'doris://staging/orders', 'object-v1', ?, ?, 1, 128, UTC_TIMESTAMP(6))
                """, datasetId + "-object", manifestId, HASH, HASH);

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
                """, validationRunId, intentId, manifestId, HASH);

        jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET selected_validation_run_id = ?
                WHERE write_intent_id = ?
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
                    ) VALUES (?, 'WRITE_INTENT', ?, ?, ?, ?, ?, 'preparation-test', UTC_TIMESTAMP(6))
                    """,
                    datasetId + "-audit-" + i, intentId, i,
                    transition[0], transition[1], transition[2]);
        }
    }

    @AfterEach
    void deleteFixtures() {
        if (datasetId == null) {
            return;
        }
        jdbcTemplate.update("""
                DELETE FROM dataset_publication_state_transition
                WHERE (aggregate_type = 'POINTER' AND aggregate_id = ?)
                   OR (aggregate_type = 'PUBLICATION' AND aggregate_id IN
                       (SELECT publication_id FROM dataset_publication WHERE write_intent_id = ?))
                   OR (aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?)
                """, datasetId, intentId, intentId);
        jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", datasetId);
        jdbcTemplate.update("DELETE FROM dataset_publication WHERE write_intent_id = ?", intentId);
        jdbcTemplate.update("DELETE FROM dataset_version WHERE write_intent_id = ?", intentId);
        jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET selected_validation_run_id = NULL
                WHERE write_intent_id = ?
                """, intentId);
        jdbcTemplate.update("DELETE FROM dataset_validation_rule_result WHERE validation_run_id = ?", validationRunId);
        jdbcTemplate.update("DELETE FROM dataset_validation_run WHERE validation_run_id = ?", validationRunId);
        jdbcTemplate.update("DELETE FROM dataset_manifest_object WHERE manifest_id = ?", manifestId);
        jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE manifest_id = ?", manifestId);
        jdbcTemplate.update("DELETE FROM dataset_publication_state_transition WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?", competingIntentId);
        jdbcTemplate.update("DELETE FROM dataset_publication_state_transition WHERE aggregate_type = 'PUBLICATION' AND aggregate_id IN (SELECT publication_id FROM dataset_publication WHERE write_intent_id = ?)", competingIntentId);
        jdbcTemplate.update("DELETE FROM dataset_publication WHERE write_intent_id = ?", competingIntentId);
        jdbcTemplate.update("DELETE FROM dataset_version WHERE write_intent_id = ?", competingIntentId);
        jdbcTemplate.update("UPDATE dataset_write_intent SET selected_validation_run_id = NULL WHERE write_intent_id = ?", competingIntentId);
        jdbcTemplate.update("DELETE FROM dataset_validation_rule_result WHERE validation_run_id = ?", competingValidationRunId);
        jdbcTemplate.update("DELETE FROM dataset_validation_run WHERE validation_run_id = ?", competingValidationRunId);
        jdbcTemplate.update("DELETE FROM dataset_manifest_object WHERE manifest_id = ?", competingManifestId);
        jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE manifest_id = ?", competingManifestId);
        jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", competingIntentId);
        jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", intentId);
    }

    @Test
    void shouldPrepareVersionPublicationAndIntentInOneTransaction() {
        var result = preparationService.prepare(intentId, "preparation-test");

        assertThat(result.status()).isEqualTo("PREPARED");
        assertThat(result.publicationId()).startsWith("publication-");
        assertThat(result.datasetVersionId()).startsWith("version-");
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("PUBLISHING");
        assertThat(status("dataset_publication", "publication_id", result.publicationId())).isEqualTo("PREPARED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT content_state FROM dataset_version WHERE dataset_version_id = ?
                """, String.class, result.datasetVersionId())).isEqualTo("PREPARED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT contract_id = 'contract' AND contract_version = 'contract-v1'
                   AND schema_version = 'schema-v1' AND contract_digest = ?
                FROM dataset_version WHERE dataset_version_id = ?
                """, Boolean.class, HASH, result.datasetVersionId())).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE (aggregate_type = 'WRITE_INTENT' AND aggregate_id = ? AND transition_no = 4
                       AND from_state = 'READY_TO_PUBLISH' AND to_state = 'PUBLISHING')
                   OR (aggregate_type = 'PUBLICATION' AND aggregate_id = ? AND transition_no = 0
                       AND to_state = 'PREPARED')
                """, Integer.class, intentId, result.publicationId())).isEqualTo(2);
    }

    @Test
    void shouldReturnTheSamePublicationForSequentialRetry() {
        var first = preparationService.prepare(intentId, "preparation-test");
        var retry = preparationService.prepare(intentId, "preparation-test");

        assertThat(retry).isEqualTo(first);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication WHERE write_intent_id = ?
                """, Integer.class, intentId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_version WHERE write_intent_id = ?
                """, Integer.class, intentId)).isEqualTo(1);
    }

    @Test
    void shouldSerializeConcurrentPreparationRequestsToOnePublication() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<DatasetPublicationPreparationService.PreparationResult> first = executor.submit(() -> {
                ready.countDown();
                start.await();
                return preparationService.prepare(intentId, "preparation-test");
            });
            Future<DatasetPublicationPreparationService.PreparationResult> second = executor.submit(() -> {
                ready.countDown();
                start.await();
                return preparationService.prepare(intentId, "preparation-test");
            });
            ready.await();
            start.countDown();

            assertThat(first.get()).isEqualTo(second.get());
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM dataset_publication WHERE write_intent_id = ?
                    """, Integer.class, intentId)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM dataset_version WHERE write_intent_id = ?
                    """, Integer.class, intentId)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void shouldMarkIntentConflictedWithoutCreatingCandidateWhenPointerSnapshotChanged() {
        jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET expected_pointer_revision = 1
                WHERE write_intent_id = ?
                """, intentId);

        var result = preparationService.prepare(intentId, "preparation-test");

        assertThat(result.status()).isEqualTo("CONFLICTED");
        assertThat(result.publicationId()).isNull();
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("CONFLICTED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication WHERE write_intent_id = ?
                """, Integer.class, intentId)).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_version WHERE write_intent_id = ?
                """, Integer.class, intentId)).isZero();
    }

    @Test
    void shouldRejectIntentWithoutSelectedPassedValidation() {
        jdbcTemplate.update("""
                UPDATE dataset_validation_run
                SET result = 'FAILED', failed_rule_count = 1, passed_rule_count = 0
                WHERE validation_run_id = ?
                """, validationRunId);

        assertThatThrownBy(() -> preparationService.prepare(intentId, "preparation-test"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Validation Run");
        assertThat(status("dataset_write_intent", "write_intent_id", intentId))
                .isEqualTo("READY_TO_PUBLISH");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication WHERE write_intent_id = ?
                """, Integer.class, intentId)).isZero();
    }

    @Test
    void shouldRollbackCandidateVersionPublicationAndIntentWhenAuditInsertFails() {
        jdbcTemplate.update("""
                INSERT INTO dataset_publication_state_transition (
                    transition_id, aggregate_type, aggregate_id, transition_no,
                    from_state, to_state, reason_code, actor_id, occurred_at
                ) VALUES (?, 'WRITE_INTENT', ?, 4, 'READY_TO_PUBLISH', 'CONFLICTED',
                          'test-collision', 'preparation-test', UTC_TIMESTAMP(6))
                """, datasetId + "-audit-collision", intentId);

        assertThatThrownBy(() -> preparationService.prepare(intentId, "preparation-test"))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(status("dataset_write_intent", "write_intent_id", intentId))
                .isEqualTo("READY_TO_PUBLISH");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication WHERE write_intent_id = ?
                """, Integer.class, intentId)).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_version WHERE write_intent_id = ?
                """, Integer.class, intentId)).isZero();
    }


    @Test
    void shouldResolveOnlyTheCommittedPublishedVersionAndItsManifestMembers() {
        var prepared = preparationService.prepare(intentId, "publication-read-resolution-test");
        publicationService.publish(prepared.publicationId());

        var snapshot = publishedDatasetResolver.resolve(datasetId);

        assertThat(snapshot.datasetId()).isEqualTo(datasetId);
        assertThat(snapshot.datasetVersionId()).isEqualTo(prepared.datasetVersionId());
        assertThat(snapshot.publicationId()).isEqualTo(prepared.publicationId());
        assertThat(snapshot.pointerRevision()).isEqualTo(1L);
        assertThat(snapshot.manifestId()).isEqualTo(manifestId);
        assertThat(snapshot.memberCount()).isEqualTo(1);
        assertThat(snapshot.members()).hasSize(1);
        assertThat(snapshot.members().getFirst().physicalLocator()).isEqualTo("doris://staging/orders");
    }

    @Test
    void shouldPrepareAndPublishDatasetVersionThroughTheCompleteControlFlow() {
        var prepared = preparationService.prepare(intentId, "preparation-test");

        assertThat(prepared.status()).isEqualTo("PREPARED");
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("PUBLISHING");

        var repeatedPreparation = preparationService.prepare(intentId, "preparation-test");
        assertThat(repeatedPreparation).isEqualTo(prepared);

        var published = publicationService.publish(prepared.publicationId());
        var repeatedPublication = publicationService.publish(prepared.publicationId());

        assertThat(repeatedPublication).isEqualTo(published);
        assertThat(published.datasetVersionId()).isEqualTo(prepared.datasetVersionId());
        assertThat(published.pointerRevision()).isEqualTo(1L);
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("PUBLISHED");
        assertThat(status("dataset_publication", "publication_id", prepared.publicationId()))
                .isEqualTo("COMMITTED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT content_state FROM dataset_version WHERE dataset_version_id = ?
                """, String.class, prepared.datasetVersionId())).isEqualTo("AVAILABLE");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT current_dataset_version_id = ?
                   AND current_publication_id = ?
                   AND pointer_revision = 1
                FROM dataset_published_pointer WHERE dataset_id = ?
                """, Boolean.class, prepared.datasetVersionId(), prepared.publicationId(), datasetId))
                .isTrue();
    }

    @Test
    void shouldSerializeConcurrentPublishRequestsAfterPreparation() throws Exception {
        var prepared = preparationService.prepare(intentId, "preparation-test");
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<DatasetPublicationService.PublishResult> first = executor.submit(() -> {
                ready.countDown();
                start.await();
                return publicationService.publish(prepared.publicationId());
            });
            Future<DatasetPublicationService.PublishResult> second = executor.submit(() -> {
                ready.countDown();
                start.await();
                return publicationService.publish(prepared.publicationId());
            });
            ready.await();
            start.countDown();

            var firstResult = first.get();
            var secondResult = second.get();
            assertThat(firstResult).isEqualTo(secondResult);
            assertThat(firstResult.pointerRevision()).isEqualTo(1L);
            assertThat(status("dataset_publication", "publication_id", prepared.publicationId()))
                    .isEqualTo("COMMITTED");
            assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("PUBLISHED");
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                    """, Long.class, datasetId)).isEqualTo(1L);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM dataset_publication_state_transition
                    WHERE aggregate_type = 'POINTER' AND aggregate_id = ? AND transition_no = 1
                    """, Integer.class, datasetId)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }


    @Test
    void shouldMarkPreparedPublicationConflictedWhenPointerRevisionIsStale() {
        var prepared = preparationService.prepare(intentId, "preparation-test");

        // 模拟准备完成后发布命令携带的 Pointer 快照已过期。
        jdbcTemplate.update("""
                UPDATE dataset_publication
                SET expected_pointer_revision = 1
                WHERE publication_id = ?
                """, prepared.publicationId());

        assertThatThrownBy(() -> publicationService.publish(prepared.publicationId()))
                .isInstanceOf(DatasetPublicationService.PointerRevisionConflictException.class);

        assertThat(status("dataset_publication", "publication_id", prepared.publicationId()))
                .isEqualTo("CONFLICTED");
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("CONFLICTED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                """, Long.class, datasetId)).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT content_state FROM dataset_version WHERE write_intent_id = ?
                """, String.class, intentId)).isEqualTo("PREPARED");
    }

    @Test
    void shouldRollbackCompletePublicationWhenPointerAuditInsertFails() {
        var prepared = preparationService.prepare(intentId, "preparation-test");

        jdbcTemplate.update("""
                INSERT INTO dataset_publication_state_transition (
                    transition_id, aggregate_type, aggregate_id, transition_no,
                    from_state, to_state, reason_code, actor_id, occurred_at
                ) VALUES (?, 'POINTER', ?, 1, NULL, 'conflicting-version',
                          'test-collision', 'preparation-test', UTC_TIMESTAMP(6))
                """, datasetId + "-pointer-audit-collision", datasetId);

        assertThatThrownBy(() -> publicationService.publish(prepared.publicationId()))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT pointer_revision = 0
                   AND current_dataset_version_id IS NULL
                   AND current_publication_id IS NULL
                FROM dataset_published_pointer WHERE dataset_id = ?
                """, Boolean.class, datasetId)).isTrue();
        assertThat(status("dataset_publication", "publication_id", prepared.publicationId()))
                .isEqualTo("PREPARED");
        assertThat(status("dataset_write_intent", "write_intent_id", intentId)).isEqualTo("PUBLISHING");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT content_state FROM dataset_version WHERE dataset_version_id = ?
                """, String.class, prepared.datasetVersionId())).isEqualTo("PREPARED");
    }

    @Test
    void shouldAllowOnlyOneOfTwoPublicationsToWinTheSamePointerRevision() throws Exception {
        createCompetingReadyIntent();
        var firstPrepared = preparationService.prepare(intentId, "preparation-test");
        var secondPrepared = preparationService.prepare(competingIntentId, "preparation-test");

        assertThat(firstPrepared.status()).isEqualTo("PREPARED");
        assertThat(secondPrepared.status()).isEqualTo("PREPARED");
        assertThat(firstPrepared.publicationId()).isNotEqualTo(secondPrepared.publicationId());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<PublishAttempt> first = executor.submit(() ->
                    publishAfterBarrier(firstPrepared.publicationId(), ready, start));
            Future<PublishAttempt> second = executor.submit(() ->
                    publishAfterBarrier(secondPrepared.publicationId(), ready, start));
            ready.await();
            start.countDown();

            PublishAttempt firstAttempt = first.get();
            PublishAttempt secondAttempt = second.get();
            assertThat((firstAttempt.conflict() ? 1 : 0) + (secondAttempt.conflict() ? 1 : 0)).isEqualTo(1);
            assertThat((firstAttempt.result() == null ? 0 : 1) + (secondAttempt.result() == null ? 0 : 1)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                    """, Long.class, datasetId)).isEqualTo(1L);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM dataset_publication
                    WHERE write_intent_id IN (?, ?) AND status = 'COMMITTED'
                    """, Integer.class, intentId, competingIntentId)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM dataset_publication
                    WHERE write_intent_id IN (?, ?) AND status = 'CONFLICTED'
                    """, Integer.class, intentId, competingIntentId)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM dataset_write_intent
                    WHERE write_intent_id IN (?, ?) AND status = 'PUBLISHED'
                    """, Integer.class, intentId, competingIntentId)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM dataset_write_intent
                    WHERE write_intent_id IN (?, ?) AND status = 'CONFLICTED'
                    """, Integer.class, intentId, competingIntentId)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM dataset_version
                    WHERE write_intent_id IN (?, ?) AND content_state = 'AVAILABLE'
                    """, Integer.class, intentId, competingIntentId)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM dataset_version
                    WHERE write_intent_id IN (?, ?) AND content_state = 'PREPARED'
                    """, Integer.class, intentId, competingIntentId)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    private PublishAttempt publishAfterBarrier(
            String publicationId,
            CountDownLatch ready,
            CountDownLatch start
    ) throws InterruptedException {
        ready.countDown();
        start.await();
        try {
            return new PublishAttempt(publicationService.publish(publicationId), false);
        } catch (DatasetPublicationService.PointerRevisionConflictException conflict) {
            return new PublishAttempt(null, true);
        }
    }

    private void createCompetingReadyIntent() {
        // Schema IDs are VARCHAR(64); keep fixture identifiers bounded independently of datasetId.
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        competingIntentId = "ci-" + suffix;
        competingManifestId = "cm-" + suffix;
        competingValidationRunId = "cv-" + suffix;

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
                    'publication-preparation-test', ?, ?, 'pipeline', 'v1',
                    'input-manifest', ?, 'contract', 'contract-v1', 'schema-v1', ?,
                    0, NULL, NULL, 'READY_TO_PUBLISH', 3, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """,
                competingIntentId, datasetId, competingIntentId + "-task", competingIntentId + "-attempt",
                competingIntentId, HASH, HASH, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, member_count, registered_at
                ) VALUES (?, ?, 'manifest-ref-2', ?, 'manifest-v1', 1, UTC_TIMESTAMP(6))
                """, competingManifestId, competingIntentId, HASH);
        jdbcTemplate.update("""
                INSERT INTO dataset_manifest_object (
                    manifest_object_id, manifest_id, object_key, logical_object_id,
                    object_kind, physical_locator, physical_object_version, schema_digest,
                    content_digest, row_count, byte_size, registered_at
                ) VALUES (?, ?, 'object-2', 'orders', 'TABLE',
                          'doris://staging/orders-2', 'object-v2', ?, ?, 1, 128, UTC_TIMESTAMP(6))
                """, competingIntentId + "-object", competingManifestId, HASH, HASH);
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
                """, competingValidationRunId, competingIntentId, competingManifestId, HASH);
        jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET selected_validation_run_id = ?
                WHERE write_intent_id = ?
                """, competingValidationRunId, competingIntentId);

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
                    ) VALUES (?, 'WRITE_INTENT', ?, ?, ?, ?, ?, 'preparation-test', UTC_TIMESTAMP(6))
                    """,
                    competingIntentId + "-audit-" + i, competingIntentId, i,
                    transition[0], transition[1], transition[2]);
        }
    }

    private record PublishAttempt(DatasetPublicationService.PublishResult result, boolean conflict) {
    }

    private String status(String table, String keyColumn, String key) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM " + table + " WHERE " + keyColumn + " = ?",
                String.class, key
        );
    }
}
