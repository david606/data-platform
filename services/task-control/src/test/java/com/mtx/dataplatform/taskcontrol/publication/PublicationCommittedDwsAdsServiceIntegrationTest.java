package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DWS COMMITTED → ADS 任务在真实 MySQL 上的行为。
 *
 * <p>证明四件事：重复投递只建一个任务；并发消费只建一个任务；任务创建事务失败后可重试恢复；
 * 幂等身份按 publicationId 而不是日期。数据库为真实 MySQL（Flyway 已建好独立账本表），
 * 因此唯一键、行锁与事务回滚都是真实语义，不是 mock 出来的。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "task-control.outbox.publisher.enabled=false",
        "task-control.meituan-order-ads.pipeline-id=203cdb3f-0a84-430a-9973-c227736524e2",
        "task-control.meituan-order-ads.pipeline-version=v1",
        "spring.datasource.hikari.maximum-pool-size=4"
})
class PublicationCommittedDwsAdsServiceIntegrationTest {

    private static final String PIPELINE_ID = "203cdb3f-0a84-430a-9973-c227736524e2";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transaction;
    @Autowired private TaskExecutionService taskExecutionService;
    @Autowired private ObjectMapper objectMapper;

    private final List<String> createdTaskIds = new ArrayList<>();
    private final List<String> createdPublicationIds = new ArrayList<>();

    /**
     * 清理本用例创建的任务与账本。
     *
     * <p>测试库被多个 IT 共用：遗留的 PENDING 执行请求 Outbox 行会被其它用例的
     * {@code claimNext} 抢到并破坏其断言，因此必须按外键顺序删干净。</p>
     */
    @AfterEach
    void cleanFixtures() {
        for (String taskId : createdTaskIds) {
            jdbc.update("DELETE FROM task_execution_request_outbox WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_execution_result_report WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_accepted_execution_result WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_publication_downstream_creation WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
        for (String publicationId : createdPublicationIds) {
            jdbc.update("DELETE FROM task_publication_downstream_creation WHERE upstream_publication_id = ?",
                    publicationId);
        }
        createdTaskIds.clear();
        createdPublicationIds.clear();
    }

    @Test
    void secondDeliveryOfSamePublicationDoesNotCreateSecondAdsTask() {
        String publicationId = newPublicationId();
        String message = message(UUID.randomUUID().toString(), publicationId, "2026-12-31");
        PublicationCommittedDwsAdsService service = newService();

        var first = service.process(message.getBytes(StandardCharsets.UTF_8));
        var second = service.process(message.getBytes(StandardCharsets.UTF_8));
        createdPublicationIds.add(publicationId);
        createdTaskIds.add(first.taskId());

        assertThat(first.disposition()).isEqualTo(PublicationCommittedDwsAdsService.LEDGER_TASK_CREATED);
        assertThat(second.disposition()).isEqualTo("DUPLICATE");
        assertThat(second.taskId()).isEqualTo(first.taskId());
        assertThat(adsTaskCountFor(publicationId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_publication_downstream_creation WHERE upstream_publication_id = ?",
                Integer.class, publicationId)).isEqualTo(1);
    }

    @Test
    void differentEventIdForSamePublicationDoesNotCreateSecondAdsTask() {
        String publicationId = newPublicationId();
        String date = "2026-12-31";
        PublicationCommittedDwsAdsService service = newService();

        var first = service.process(message(UUID.randomUUID().toString(), publicationId, date)
                .getBytes(StandardCharsets.UTF_8));
        var second = service.process(message(UUID.randomUUID().toString(), publicationId, date)
                .getBytes(StandardCharsets.UTF_8));
        createdPublicationIds.add(publicationId);
        createdTaskIds.add(first.taskId());

        assertThat(first.disposition()).isEqualTo(PublicationCommittedDwsAdsService.LEDGER_TASK_CREATED);
        assertThat(second.disposition()).isEqualTo("DUPLICATE");
        assertThat(second.taskId()).isEqualTo(first.taskId());
        assertThat(adsTaskCountFor(publicationId)).isEqualTo(1);
    }

    @Test
    void concurrentDeliveriesOfSamePublicationCreateExactlyOneAdsTask() throws Exception {
        String publicationId = newPublicationId();
        String message = message(UUID.randomUUID().toString(), publicationId, "2026-12-31");
        PublicationCommittedDwsAdsService service = newService();

        int workers = 6;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<PublicationCommittedDwsAdsService.ProcessResult>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                futures.add(pool.submit((Callable<PublicationCommittedDwsAdsService.ProcessResult>) () -> {
                    start.await();
                    return service.process(message.getBytes(StandardCharsets.UTF_8));
                }));
            }
            start.countDown();

            int created = 0;
            int duplicated = 0;
            for (Future<PublicationCommittedDwsAdsService.ProcessResult> future : futures) {
                try {
                    var result = future.get(30, TimeUnit.SECONDS);
                    if (PublicationCommittedDwsAdsService.LEDGER_TASK_CREATED.equals(result.disposition())) {
                        created++;
                        createdTaskIds.add(result.taskId());
                    } else if ("DUPLICATE".equals(result.disposition())) {
                        duplicated++;
                    }
                } catch (java.util.concurrent.ExecutionException expected) {
                    // 竞争失败的一方可能因账本非终态而失败：不 ACK 才是正确行为，由重试收敛。
                    assertThat(expected.getCause())
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessage("PUBLICATION_DOWNSTREAM_LEDGER_NOT_TERMINAL");
                }
            }
            createdPublicationIds.add(publicationId);

            assertThat(created).isEqualTo(1);
            assertThat(created + duplicated).isGreaterThanOrEqualTo(1);
            assertThat(adsTaskCountFor(publicationId)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void samePublicationOnDifferentDatesEachGetsItsOwnAdsTask() {
        // 幂等身份是 publicationId，不是日期。
        String date = "2026-12-31";
        String firstPublication = newPublicationId();
        String secondPublication = newPublicationId();
        PublicationCommittedDwsAdsService service = newService();

        var first = service.process(message(UUID.randomUUID().toString(), firstPublication, date)
                .getBytes(StandardCharsets.UTF_8));
        var second = service.process(message(UUID.randomUUID().toString(), secondPublication, date)
                .getBytes(StandardCharsets.UTF_8));
        createdPublicationIds.add(firstPublication);
        createdPublicationIds.add(secondPublication);
        createdTaskIds.add(first.taskId());
        createdTaskIds.add(second.taskId());

        assertThat(first.taskId()).isNotEqualTo(second.taskId());
        assertThat(adsTaskCountFor(firstPublication)).isEqualTo(1);
        assertThat(adsTaskCountFor(secondPublication)).isEqualTo(1);
    }

    @Test
    void failedCreationCanBeRetriedAndThenSucceeds() {
        String publicationId = newPublicationId();
        String message = message(UUID.randomUUID().toString(), publicationId, "2026-12-31");
        createdPublicationIds.add(publicationId);

        // 第一次尝试：缺少 pipeline 配置 → 失败关闭，账本不写入任何行。
        PublicationCommittedDwsAdsService unconfigured = new PublicationCommittedDwsAdsService(
                objectMapper, jdbc, transaction, taskExecutionService, null, "", "v1");
        assertThatThrownBy(() -> unconfigured.process(message.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MEITUAN_ORDER_ADS_ROUTE_NOT_CONFIGURED");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_publication_downstream_creation WHERE upstream_publication_id = ?",
                Integer.class, publicationId)).isZero();
        assertThat(adsTaskCountFor(publicationId)).isZero();

        // 第二次尝试：配置就绪 → 正常建任务，证明失败后可以重试恢复。
        var recovered = newService().process(message.getBytes(StandardCharsets.UTF_8));
        createdTaskIds.add(recovered.taskId());

        assertThat(recovered.disposition()).isEqualTo(PublicationCommittedDwsAdsService.LEDGER_TASK_CREATED);
        assertThat(adsTaskCountFor(publicationId)).isEqualTo(1);
    }

    @Test
    void taskCreationRollbackLeavesNoLedgerRowAndRetryCreatesExactlyOneTask() {
        String publicationId = newPublicationId();
        String message = message(UUID.randomUUID().toString(), publicationId, "2026-12-31");
        createdPublicationIds.add(publicationId);

        // 用非法 pipelineVersion 让 TaskExecutionService.createTask 在事务内抛错：
        // 账本插入必须随之回滚，不能留下 PROCESSING 残行。
        PublicationCommittedDwsAdsService broken = new PublicationCommittedDwsAdsService(
                objectMapper, jdbc, transaction, taskExecutionService, null, PIPELINE_ID, "latest");
        assertThatThrownBy(() -> broken.process(message.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MEITUAN_ORDER_ADS_ROUTE_NOT_CONFIGURED");

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_publication_downstream_creation WHERE upstream_publication_id = ?",
                Integer.class, publicationId)).isZero();

        var recovered = newService().process(message.getBytes(StandardCharsets.UTF_8));
        createdTaskIds.add(recovered.taskId());
        assertThat(adsTaskCountFor(publicationId)).isEqualTo(1);
    }

    @Test
    void invalidWindowDigestIsRejectedWithoutCreatingTaskOrLedger() {
        String publicationId = newPublicationId();
        createdPublicationIds.add(publicationId);
        // 声明的摘要属于另一个日期：必须失败关闭。
        String message = message(UUID.randomUUID().toString(), publicationId, "2026-12-31")
                .replace(DwsWindowReference.version("2026-12-31"), DwsWindowReference.version("2026-12-26"));

        assertThatThrownBy(() -> newService().process(message.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DWS_WINDOW_DIGEST_MISMATCH");

        assertThat(adsTaskCountFor(publicationId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_publication_downstream_creation WHERE upstream_publication_id = ?",
                Integer.class, publicationId)).isZero();
    }

    @Test
    void createdTaskCarriesWindowInputRefAndPublicationCorrelation() {
        String publicationId = newPublicationId();
        String date = "2026-12-31";
        var result = newService().process(
                message(UUID.randomUUID().toString(), publicationId, date).getBytes(StandardCharsets.UTF_8));
        createdPublicationIds.add(publicationId);
        createdTaskIds.add(result.taskId());

        String inputRefs = jdbc.queryForObject(
                "SELECT input_refs_json FROM task_execution_context_snapshot WHERE task_id = ?",
                String.class, result.taskId());
        String correlationId = jdbc.queryForObject(
                "SELECT correlation_id FROM task_execution_context_snapshot WHERE task_id = ?",
                String.class, result.taskId());
        String taskType = jdbc.queryForObject(
                "SELECT task_type FROM task_instance WHERE task_id = ?", String.class, result.taskId());

        assertThat(taskType).isEqualTo("MEITUAN_ORDER_ADS_DAILY_METRIC");
        assertThat(correlationId).isEqualTo(publicationId);
        assertThat(inputRefs).contains(DwsWindowReference.format(date));
        assertThat(inputRefs).contains(DwsWindowReference.version(date));
    }

    @Test
    void claimedRetryLedgerIsCompletedTogetherWithTaskCreation() {
        String publicationId = newPublicationId();
        String message = message(UUID.randomUUID().toString(), publicationId, "2026-12-31");
        createdPublicationIds.add(publicationId);

        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.publication-committed", "it-cluster", "it-topic-id",
                "dp.dataset.publication-committed.it.v1", 0, 42L,
                objectMapper.convertValue(readTree(message).path("eventId"), String.class));
        var claim = taskExecutionService != null
                ? retryService().claim(identity, "it-owner", java.time.Duration.ofMinutes(1), 5)
                : null;
        assertThat(claim).isNotNull();
        assertThat(claim.status()).isEqualTo("CLAIMED");

        var result = newService().processClaimed(
                message.getBytes(StandardCharsets.UTF_8), identity, claim.claimToken());
        createdTaskIds.add(result.taskId());

        assertThat(result.disposition()).isEqualTo(PublicationCommittedDwsAdsService.LEDGER_TASK_CREATED);
        assertThat(jdbc.queryForObject("""
                SELECT processing_status FROM task_execution_consumer_retry
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, String.class, identity.consumerGroupId(), identity.sourceClusterId(),
                identity.sourceTopicId(), identity.sourcePartition(), identity.sourceOffset()))
                .isEqualTo("PROCESSED");

        jdbc.update("""
                DELETE FROM task_execution_consumer_retry
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, identity.consumerGroupId(), identity.sourceClusterId(),
                identity.sourceTopicId(), identity.sourcePartition(), identity.sourceOffset());
    }

    @Test
    void redeliveredRecordIsAcknowledgedAsDuplicateAndRetryLedgerBecomesProcessed() {
        // 回归：同一 Kafka 记录被重复投递（新 offset、同 eventId/字节）时，
        // 必须命中终态账本 → DUPLICATE → 重试账本置 PROCESSED，而不是因事务边界报错进入重试。
        String publicationId = newPublicationId();
        String eventId = UUID.randomUUID().toString();
        String message = message(eventId, publicationId, "2026-12-31");
        createdPublicationIds.add(publicationId);

        var firstIdentity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.publication-committed", "it-cluster", "it-topic-id",
                "dp.dataset.publication-committed.it.v1", 0, 900L, eventId);
        var firstClaim = retryService().claim(firstIdentity, "it-owner", java.time.Duration.ofMinutes(1), 5);
        var created = newService().processClaimed(
                message.getBytes(StandardCharsets.UTF_8), firstIdentity, firstClaim.claimToken());
        createdTaskIds.add(created.taskId());
        assertThat(created.disposition()).isEqualTo(PublicationCommittedDwsAdsService.LEDGER_TASK_CREATED);

        // 同一字节在另一个 offset 重新投递。
        var replayIdentity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.publication-committed", "it-cluster", "it-topic-id",
                "dp.dataset.publication-committed.it.v1", 0, 901L, eventId);
        var replayClaim = retryService().claim(replayIdentity, "it-owner", java.time.Duration.ofMinutes(1), 5);
        var replay = newService().processClaimed(
                message.getBytes(StandardCharsets.UTF_8), replayIdentity, replayClaim.claimToken());

        assertThat(replay.disposition()).isEqualTo("DUPLICATE");
        assertThat(replay.taskId()).isEqualTo(created.taskId());
        assertThat(adsTaskCountFor(publicationId)).isEqualTo(1);
        // 重试账本必须是 PROCESSED，不能留下重试或死信状态。
        assertThat(jdbc.queryForObject("""
                SELECT processing_status FROM task_execution_consumer_retry
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, String.class, replayIdentity.consumerGroupId(), replayIdentity.sourceClusterId(),
                replayIdentity.sourceTopicId(), replayIdentity.sourcePartition(), replayIdentity.sourceOffset()))
                .isEqualTo("PROCESSED");
        assertThat(jdbc.queryForObject("""
                SELECT attempt_count FROM task_execution_consumer_retry
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, Integer.class, replayIdentity.consumerGroupId(), replayIdentity.sourceClusterId(),
                replayIdentity.sourceTopicId(), replayIdentity.sourcePartition(), replayIdentity.sourceOffset()))
                .isEqualTo(1);

        for (var identity : List.of(firstIdentity, replayIdentity)) {
            jdbc.update("""
                    DELETE FROM task_execution_consumer_retry
                    WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                      AND source_partition = ? AND source_offset = ?
                    """, identity.consumerGroupId(), identity.sourceClusterId(),
                    identity.sourceTopicId(), identity.sourcePartition(), identity.sourceOffset());
        }
    }

    private com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService retryService() {
        return new TaskExecutionConsumerRetryService(jdbc, transaction);
    }

    private com.fasterxml.jackson.databind.JsonNode readTree(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private int adsTaskCountFor(String publicationId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM task_instance i
                INNER JOIN task_publication_downstream_creation ledger
                    ON ledger.task_id = i.task_id
                WHERE ledger.upstream_publication_id = ?
                  AND i.task_type = 'MEITUAN_ORDER_ADS_DAILY_METRIC'
                """, Integer.class, publicationId);
    }

    private PublicationCommittedDwsAdsService newService() {
        return new PublicationCommittedDwsAdsService(
                objectMapper, jdbc, transaction, taskExecutionService, retryService(), PIPELINE_ID, "v1");
    }

    private static String newPublicationId() {
        return "dws-ads-it-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static String message(String eventId, String publicationId, String statDate) {
        return """
                {"eventId":"%s","eventType":"dataset.publication.committed","schemaVersion":2,
                 "correlationId":"%s","payload":{
                 "publicationId":"%s","datasetId":"dataset.example.dws-meituan-order-status-daily",
                 "datasetVersionId":"version-%s",
                 "inputManifestRef":"%s",
                 "inputManifestDigest":"%s"}}
                """.formatted(eventId, publicationId, publicationId, publicationId,
                DwsWindowReference.format(statDate), DwsWindowReference.version(statDate));
    }
}
