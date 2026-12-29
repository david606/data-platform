package com.mtx.dataplatform.platformmanagement.publication.pointer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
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
 * <pre>
 * Published Pointer 仓库集成测试
 * 用途：使用真实 MySQL 测试库验证 Pointer 初始化、Revision CAS 和并发竞争行为。
 * 1. 每个用例使用独立 Dataset ID，并只清理自己创建的记录。
 * 2. 并发用例使用独立线程和数据库连接，验证数据库约束而非单线程模拟。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class PublishedPointerRepositoryIntegrationTest {

    private static final byte[] HASH = new byte[32];

    @Autowired
    private PublishedPointerRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> datasetIds = new ArrayList<>();

    /**


     * <pre>


     * 清理 Pointer 仓库测试夹具


     * 用途：按外键依赖顺序删除本测试创建的 Dataset 相关记录，不影响其他测试数据。


     * </pre>


     */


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

    /**


     * <pre>


     * 验证不存在的 Pointer 返回空结果


     * 用途：确认普通读取不会隐式创建 Pointer 行。


     * </pre>


     */


    @Test
    void shouldReturnEmptyWhenPointerDoesNotExist() {
        var result = repository.findByDatasetId("test-dataset-pointer-not-exist");

        assertThat(result).isEmpty();
    }

    /**


     * <pre>


     * 验证空白 Dataset ID 被拒绝


     * 用途：确认查询入口在访问数据库前拒绝无效 Dataset 标识。


     * </pre>


     */


    @Test
    void shouldRejectBlankDatasetId() {
        assertThatThrownBy(() -> repository.findByDatasetId(" "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**


     * <pre>


     * 验证 Pointer 初始化为 Revision 0


     * 用途：确认新建行的当前版本和 Publication 为空，且可被普通读取返回。


     * </pre>


     */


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

    /**


     * <pre>


     * 验证重复初始化不会覆盖已有 Pointer


     * 用途：确认重复调用返回 ALREADY_EXISTS，原 Pointer 快照不变且数据库仅有一行。


     * </pre>


     */


    @Test
    void shouldNotOverwritePointerWhenInitializationIsRepeated() {
        String datasetId = newDatasetId();
        PointerInitializationResult created = repository.initialize(datasetId);

        PointerInitializationResult repeated = repository.initialize(datasetId);

        assertThat(repeated.outcome()).isEqualTo(PointerInitializationResult.Outcome.ALREADY_EXISTS);
        assertThat(repeated.pointer()).isEqualTo(created.pointer());
        assertThat(countPointers(datasetId)).isEqualTo(1);
    }

    /**


     * <pre>


     * 验证并发初始化最终只产生一行


     * 用途：确认两个独立事务竞争初始化时只有一个创建成功，另一个识别既有行。


     * </pre>


     */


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

    /**


     * <pre>


     * 验证匹配 Revision 时 CAS 推进 Pointer


     * 用途：确认 CAS 更新当前 Dataset Version/Publication 并将 Revision 递增一次。


     * </pre>


     */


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

    /**


     * <pre>


     * 验证 Revision 不匹配时 CAS 冲突


     * 用途：确认冲突返回当前 Pointer 诊断快照，但不修改原行。


     * </pre>


     */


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

    /**


     * <pre>


     * 验证 Pointer 不存在时 CAS 返回未找到


     * 用途：确认 CAS 不会隐式初始化 Pointer，也不会产生诊断行。


     * </pre>


     */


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

    /**


     * <pre>


     * 验证相同 Revision 的并发 CAS 只有一个胜出


     * 用途：确认同一预期 Revision 下仅一个事务能够推进 Pointer，另一个得到冲突诊断。


     * </pre>


     */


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

    /**


     * <pre>


     * 验证 CAS 参数校验


     * 用途：确认空白 Dataset/Version/Publication 和负 Revision 在访问数据库前被拒绝。


     * </pre>


     */


    @Test
    void shouldLeaveSiblingDatasetPointersUnchangedWhenAnotherDatasetAdvances() {
        String paymentOds = newDatasetId();
        String orderOds = newDatasetId();
        String paymentFact = newDatasetId();
        PublishedPointer paymentOdsBefore = publishUntil(paymentOds, 2L);
        PublishedPointer orderOdsBefore = publishUntil(orderOds, 7L);
        PublishedPointer factBefore = publishUntil(paymentFact, 1L);
        PublicationTarget nextFact = insertPublicationTarget(paymentFact, "retry");

        PointerCompareAndSetResult retryWrongRevision = repository.compareAndSet(
                paymentFact, 0L, nextFact.versionId(), nextFact.publicationId());
        assertThat(retryWrongRevision.outcome())
                .isEqualTo(PointerCompareAndSetResult.Outcome.REVISION_CONFLICT);

        assertThat(repository.findByDatasetId(paymentOds)).contains(paymentOdsBefore);
        assertThat(repository.findByDatasetId(orderOds)).contains(orderOdsBefore);
        assertThat(repository.findByDatasetId(paymentFact)).contains(factBefore);
        assertThat(paymentOdsBefore.pointerRevision()).isEqualTo(2L);
        assertThat(orderOdsBefore.pointerRevision()).isEqualTo(7L);
        assertThat(factBefore.pointerRevision()).isEqualTo(1L);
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

    /**
     * <pre>
     * 生成并登记测试 Dataset ID
     * 用途：创建本测试类独占的随机 Dataset 标识，并加入清理集合。
     * </pre>
     */
    private String newDatasetId() {
        String datasetId = "ptr-" + UUID.randomUUID().toString().replace("-", "");
        datasetIds.add(datasetId);
        return datasetId;
    }

    /**
     * <pre>
     * 查询 Pointer 行数量
     * 用途：验证初始化和并发竞争后数据库中实际存在的 Pointer 行数。
     * </pre>
     */
    private PublishedPointer publishUntil(String datasetId, long targetRevision) {
        repository.initialize(datasetId);
        for (long expected = 0; expected < targetRevision; expected++) {
            PublicationTarget target = insertPublicationTarget(datasetId, String.valueOf(expected));
            PointerCompareAndSetResult result = repository.compareAndSet(
                    datasetId, expected, target.versionId(), target.publicationId());
            assertThat(result.outcome()).isEqualTo(PointerCompareAndSetResult.Outcome.APPLIED);
        }
        return repository.findByDatasetId(datasetId).orElseThrow();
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
     * <pre>
     * 并发执行多个数据库操作
     * 用途：在独立线程和连接上同时启动调用，观察各自短事务提交后的结果。
     * 1. 使用闩锁尽量对齐开始时刻，制造真实数据库竞争。
     * 2. 所有 Future 必须在限定时间内完成，超时视为测试失败。
     * </pre>
     */    /**
     * <pre>
     * 并发执行多个数据库操作
     * 用途：在独立线程和连接上同时启动调用，观察各自短事务提交后的结果。
     * 1. 使用闩锁尽量对齐开始时刻，制造真实数据库竞争。
     * 2. 所有 Future 必须在限定时间内完成，超时视为测试失败。
     * </pre>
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

    /**
     * <pre>
     * 创建 CAS 测试所需的发布目标
     * 用途：插入满足外键关系的 Intent、Manifest、Dataset Version 和 PREPARED Publication。
     * </pre>
     */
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

    /**
     * <pre>
     * Pointer CAS 测试目标
     * 用途：保存待写入 Pointer 的 Dataset Version ID 和 Publication ID。
     * </pre>
     */
    private record PublicationTarget(String versionId, String publicationId) {
    }

    /**
     * <pre>
     * 可抛出异常的并发测试操作
     * 用途：允许 race 辅助方法统一执行可能抛出受检异常的任务。
     * </pre>
     */
    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }
}
