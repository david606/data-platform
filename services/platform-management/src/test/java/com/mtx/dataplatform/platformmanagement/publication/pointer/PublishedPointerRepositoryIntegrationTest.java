package com.mtx.dataplatform.platformmanagement.publication.pointer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 使用平台管理库中的独立 Dataset ID 做 MySQL 集成验证。
 * 每个用例只清理自己写入的 Dataset，避免回滚或删除其他测试数据。
 */
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class PublishedPointerRepositoryIntegrationTest {

    private static final byte[] HASH = new byte[32];

    @Autowired
    private PublishedPointerRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> datasetIds = new ArrayList<>();

    @AfterEach
    void deleteFixtures() {
        for (String datasetId : datasetIds) {
            jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", datasetId);
            jdbcTemplate.update("DELETE FROM dataset_publication WHERE dataset_id = ?", datasetId);
            jdbcTemplate.update("DELETE FROM dataset_version WHERE dataset_id = ?", datasetId);
            jdbcTemplate.update("""
                    DELETE manifest FROM dataset_output_manifest manifest
                    INNER JOIN dataset_write_intent intent
                        ON intent.write_intent_id = manifest.write_intent_id
                    WHERE intent.dataset_id = ?
                    """, datasetId);
            jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE dataset_id = ?", datasetId);
        }
    }

    @Test
    void shouldReturnEmptyWhenPointerDoesNotExist() {
        var result = repository.findByDatasetId("test-dataset-pointer-not-exist");

        assertThat(result).isEmpty();
    }

    @Test
    void shouldRejectBlankDatasetId() {
        assertThatThrownBy(() -> repository.findByDatasetId(" "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldInitializePointerAtRevisionZero() {
        String datasetId = newDatasetId();

        PointerInitializationResult result = repository.initialize(datasetId);

        assertThat(result.outcome()).isEqualTo(PointerInitializationResult.Outcome.CREATED);
        assertThat(result.pointer().datasetId()).isEqualTo(datasetId);
        assertThat(result.pointer().pointerRevision()).isZero();
        assertThat(result.pointer().currentDatasetVersionId()).isNull();
        assertThat(result.pointer().currentPublicationId()).isNull();
        assertThat(result.pointer().updatedAt()).isNotNull();
        assertThat(repository.findByDatasetId(datasetId)).contains(result.pointer());
    }

    @Test
    void shouldNotOverwritePointerWhenInitializationIsRepeated() {
        String datasetId = newDatasetId();
        PointerInitializationResult created = repository.initialize(datasetId);

        PointerInitializationResult repeated = repository.initialize(datasetId);

        assertThat(repeated.outcome()).isEqualTo(PointerInitializationResult.Outcome.ALREADY_EXISTS);
        assertThat(repeated.pointer()).isEqualTo(created.pointer());
        assertThat(countPointers(datasetId)).isEqualTo(1);
    }

    @Test
    void shouldKeepASingleInitialPointerWhenInitializationRaces() throws Exception {
        String datasetId = newDatasetId();

        List<PointerInitializationResult> results = race(
                () -> repository.initialize(datasetId),
                () -> repository.initialize(datasetId)
        );

        assertThat(results)
                .extracting(PointerInitializationResult::outcome)
                .containsExactlyInAnyOrder(
                        PointerInitializationResult.Outcome.CREATED,
                        PointerInitializationResult.Outcome.ALREADY_EXISTS
                );
        assertThat(countPointers(datasetId)).isEqualTo(1);
        PublishedPointer pointer = repository.findByDatasetId(datasetId).orElseThrow();
        assertThat(pointer.pointerRevision()).isZero();
        assertThat(pointer.currentDatasetVersionId()).isNull();
        assertThat(pointer.currentPublicationId()).isNull();
    }

    @Test
    void shouldAdvanceRevisionWhenCompareAndSetMatches() {
        String datasetId = newDatasetId();
        repository.initialize(datasetId);
        PublicationTarget target = insertPublicationTarget(datasetId, "a");

        PointerCompareAndSetResult result = repository.compareAndSet(
                datasetId,
                PublishedPointerRepository.INITIAL_POINTER_REVISION,
                target.versionId(),
                target.publicationId()
        );

        assertThat(result.outcome()).isEqualTo(PointerCompareAndSetResult.Outcome.APPLIED);
        assertThat(result.diagnostic()).isEmpty();
        PublishedPointer pointer = repository.findByDatasetId(datasetId).orElseThrow();
        assertThat(pointer.pointerRevision()).isEqualTo(1L);
        assertThat(pointer.currentDatasetVersionId()).isEqualTo(target.versionId());
        assertThat(pointer.currentPublicationId()).isEqualTo(target.publicationId());

        PointerInitializationResult repeated = repository.initialize(datasetId);
        assertThat(repeated.outcome()).isEqualTo(PointerInitializationResult.Outcome.ALREADY_EXISTS);
        assertThat(repeated.pointer()).isEqualTo(pointer);
    }

    @Test
    void shouldRejectCompareAndSetWhenRevisionDoesNotMatch() {
        String datasetId = newDatasetId();
        PublishedPointer initial = repository.initialize(datasetId).pointer();
        PublicationTarget target = insertPublicationTarget(datasetId, "a");

        PointerCompareAndSetResult result = repository.compareAndSet(
                datasetId,
                4L,
                target.versionId(),
                target.publicationId()
        );

        assertThat(result.outcome()).isEqualTo(PointerCompareAndSetResult.Outcome.REVISION_CONFLICT);
        assertThat(result.diagnostic()).contains(initial);
        assertThat(repository.findByDatasetId(datasetId)).contains(initial);
    }

    @Test
    void shouldRejectCompareAndSetWhenPointerDoesNotExist() {
        String datasetId = newDatasetId();

        PointerCompareAndSetResult result = repository.compareAndSet(
                datasetId,
                PublishedPointerRepository.INITIAL_POINTER_REVISION,
                "missing-version",
                "missing-publication"
        );

        assertThat(result.outcome()).isEqualTo(PointerCompareAndSetResult.Outcome.POINTER_NOT_FOUND);
        assertThat(result.diagnostic()).isEmpty();
        assertThat(repository.findByDatasetId(datasetId)).isEmpty();
    }

    @Test
    void shouldLetOnlyOneTransactionWinTheSameRevision() throws Exception {
        String datasetId = newDatasetId();
        repository.initialize(datasetId);
        PublicationTarget first = insertPublicationTarget(datasetId, "a");
        PublicationTarget second = insertPublicationTarget(datasetId, "b");

        List<PointerCompareAndSetResult> results = race(() -> repository.compareAndSet(
                datasetId,
                PublishedPointerRepository.INITIAL_POINTER_REVISION,
                first.versionId(),
                first.publicationId()
        ), () -> repository.compareAndSet(
                datasetId,
                PublishedPointerRepository.INITIAL_POINTER_REVISION,
                second.versionId(),
                second.publicationId()
        ));

        assertThat(results)
                .filteredOn(result -> result.outcome() == PointerCompareAndSetResult.Outcome.APPLIED)
                .hasSize(1);
        assertThat(results)
                .filteredOn(result -> result.outcome() == PointerCompareAndSetResult.Outcome.REVISION_CONFLICT)
                .hasSize(1);
        PublishedPointer pointer = repository.findByDatasetId(datasetId).orElseThrow();
        assertThat(pointer.pointerRevision()).isEqualTo(1L);
        assertThat(List.of(first, second))
                .anySatisfy(winner -> {
                    assertThat(pointer.currentDatasetVersionId()).isEqualTo(winner.versionId());
                    assertThat(pointer.currentPublicationId()).isEqualTo(winner.publicationId());
                });
        assertThat(results)
                .filteredOn(result -> result.outcome() == PointerCompareAndSetResult.Outcome.REVISION_CONFLICT)
                .singleElement()
                .satisfies(conflict -> assertThat(conflict.diagnostic()).contains(pointer));
    }

    @Test
    void shouldRejectInvalidCompareAndSetArguments() {
        assertThatThrownBy(() -> repository.compareAndSet(" ", 0L, "version", "publication"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.compareAndSet("dataset", 0L, " ", "publication"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.compareAndSet("dataset", 0L, "version", " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.compareAndSet("dataset", -1L, "version", "publication"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.initialize(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private String newDatasetId() {
        String datasetId = "ptr-" + UUID.randomUUID().toString().replace("-", "");
        datasetIds.add(datasetId);
        return datasetId;
    }

    private int countPointers(String datasetId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_published_pointer WHERE dataset_id = ?",
                Integer.class,
                datasetId
        );
        return count == null ? 0 : count;
    }

    /**
     * 两个调用分别在独立线程和独立数据库连接上执行。
     * 条件更新由 Repository 自己的短事务提交，测试只观察提交后的行。
     */
    @SafeVarargs
    private final <T> List<T> race(ThrowingSupplier<T>... attempts)
            throws ExecutionException, InterruptedException, TimeoutException {
        ExecutorService executor = Executors.newFixedThreadPool(attempts.length);
        try {
            var ready = new CountDownLatch(attempts.length);
            var start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (ThrowingSupplier<T> attempt : attempts) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("race did not start");
                    }
                    return attempt.get();
                }));
            }
            if (!ready.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("race participants did not become ready");
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private PublicationTarget insertPublicationTarget(String datasetId, String suffix) {
        String intentId = datasetId + "-i" + suffix;
        String manifestId = datasetId + "-m" + suffix;
        String versionId = datasetId + "-v" + suffix;
        String publicationId = datasetId + "-p" + suffix;
        jdbcTemplate.update("""
                INSERT INTO dataset_write_intent (
                    write_intent_id, dataset_id, task_id, attempt_id, fencing_token,
                    caller_scope, idempotency_key, request_hash,
                    pipeline_id, pipeline_version, input_manifest_ref, input_manifest_digest,
                    contract_id, contract_version, output_schema_version,
                    expected_pointer_revision, status, state_revision, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, 1,
                    'pointer-repository-test', ?, ?,
                    'pipeline', 'v1', 'manifest-ref', ?,
                    'contract', 'v1', 'schema-v1',
                    0, 'PUBLISHING', 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, intentId, datasetId, datasetId + "-t" + suffix, "attempt-" + suffix,
                intentId, HASH, HASH);
        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, member_count, registered_at
                ) VALUES (?, ?, 'manifest-ref', ?, 'manifest-schema-v1', 1, UTC_TIMESTAMP(6))
                """, manifestId, intentId, HASH);
        jdbcTemplate.update("""
                INSERT INTO dataset_version (
                    dataset_version_id, dataset_id, dataset_version, write_intent_id,
                    manifest_id, manifest_digest, schema_version, contract_version,
                    created_at, content_state
                ) VALUES (?, ?, ?, ?, ?, ?, 'schema-v1', 'v1', UTC_TIMESTAMP(6), 'PREPARED')
                """, versionId, datasetId, "version-" + suffix, intentId, manifestId, HASH);
        jdbcTemplate.update("""
                INSERT INTO dataset_publication (
                    publication_id, dataset_id, publication_type, write_intent_id,
                    target_dataset_version_id, expected_pointer_revision, request_hash,
                    status, state_revision, actor_id, created_at, updated_at
                ) VALUES (
                    ?, ?, 'PUBLISH', ?,
                    ?, 0, ?,
                    'PREPARED', 0, 'pointer-repository-test', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, publicationId, datasetId, intentId, versionId, HASH);
        return new PublicationTarget(versionId, publicationId);
    }

    private record PublicationTarget(String versionId, String publicationId) {
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }
}
