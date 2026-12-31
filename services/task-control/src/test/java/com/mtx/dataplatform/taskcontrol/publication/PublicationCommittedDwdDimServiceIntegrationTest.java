package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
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
 * DWD COMMITTED → DIM 任务在真实 MySQL 上的行为。
 *
 * <p>证明四件事：</p>
 * <ol>
 *   <li><b>幂等身份是 {@code (task_type, ods_row_ref)}</b>：同一个 {@code ods_row_ref}
 *       被不同 DWD Publication 引用时只创建一个 DIM 任务（Publication ID 只做审计）；</li>
 *   <li><b>重复投递与并发消费</b>只建一个任务；</li>
 *   <li><b>事务回滚</b>后不留下账本行、不留任务，可重试恢复；</li>
 *   <li><b>重启恢复</b>：已终态账本在进程重启后仍判为重复，不再建任务。</li>
 * </ol>
 *
 * <p>数据库为真实 MySQL（Flyway 已建好独立账本表），因此唯一键、行锁与事务回滚
 * 都是真实语义，不是 mock 出来的。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "task-control.outbox.publisher.enabled=false",
        "task-control.meituan-dim.task-creation.pipeline-id=203cdb3f-0a84-430a-9973-c227736524e2",
        "task-control.meituan-dim.task-creation.pipeline-version=v1",
        "spring.datasource.hikari.maximum-pool-size=4"
})
class PublicationCommittedDwdDimServiceIntegrationTest {

    private static final String DWD_DATASET = "dataset.example.dwd-meituan-order";
    private static final String DIM_TASK_TYPE = "MEITUAN_ORDER_STATUS_DIM_TRANSFORM";
    private static final String DIGEST =
            "377dcee0381a4f25af63323a3214a4adf553e65e289211642e53d4bd393e8c3b";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transaction;
    @Autowired private TaskExecutionService taskExecutionService;
    @Autowired private TaskExecutionConsumerRetryService retryService;
    @Autowired private ObjectMapper objectMapper;

    private final List<String> createdTaskIds = new ArrayList<>();
    private final List<String> createdOdsRowRefs = new ArrayList<>();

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
            jdbc.update("DELETE FROM task_dim_downstream_creation WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
        for (String odsRowRef : createdOdsRowRefs) {
            jdbc.update("DELETE FROM task_dim_downstream_creation WHERE ods_row_ref = ?", odsRowRef);
        }
        createdTaskIds.clear();
        createdOdsRowRefs.clear();
    }

    private PublicationCommittedDwdDimService newService() {
        return new PublicationCommittedDwdDimService(
                objectMapper, jdbc, transaction, taskExecutionService, retryService,
                "203cdb3f-0a84-430a-9973-c227736524e2", "v1");
    }

    // ---------- 幂等身份：(task_type, ods_row_ref) ----------

    @Test
    void sameOdsRowRefReferencedByTwoDifferentDwdPublicationsCreatesOneDimTask() {
        // 这是需求明确要求的验收项：不同 DWD Publication 引用同一 ods_row_ref 时不得重复建任务。
        String odsRowRef = newOdsRowRef();
        String publicationA = "publication-dwd-a-" + shortId();
        String publicationB = "publication-dwd-b-" + shortId();
        PublicationCommittedDwdDimService service = newService();

        var first = service.process(message(UUID.randomUUID().toString(), publicationA, odsRowRef)
                .getBytes(StandardCharsets.UTF_8));
        createdTaskIds.add(first.taskId());
        var second = service.process(message(UUID.randomUUID().toString(), publicationB, odsRowRef)
                .getBytes(StandardCharsets.UTF_8));

        assertThat(first.disposition()).isEqualTo(PublicationCommittedDwdDimService.LEDGER_TASK_CREATED);
        assertThat(second.disposition()).isEqualTo("DUPLICATE");
        assertThat(second.taskId()).isEqualTo(first.taskId());
        assertThat(dimTaskCountFor(odsRowRef)).isEqualTo(1);
        assertThat(ledgerCountFor(odsRowRef)).isEqualTo(1);
        // Publication ID 只做审计：账本记录的是首次触发者，第二个 Publication 不覆盖它。
        assertThat(jdbc.queryForObject(
                "SELECT upstream_publication_id FROM task_dim_downstream_creation WHERE ods_row_ref = ?",
                String.class, odsRowRef)).isEqualTo(publicationA);
    }

    @Test
    void duplicateDeliveryOfSameEventCreatesOneDimTask() {
        String odsRowRef = newOdsRowRef();
        String publicationId = "publication-dwd-dup-" + shortId();
        String eventId = UUID.randomUUID().toString();
        byte[] message = message(eventId, publicationId, odsRowRef).getBytes(StandardCharsets.UTF_8);
        PublicationCommittedDwdDimService service = newService();

        var first = service.process(message);
        createdTaskIds.add(first.taskId());
        var second = service.process(message);

        assertThat(first.disposition()).isEqualTo(PublicationCommittedDwdDimService.LEDGER_TASK_CREATED);
        assertThat(second.disposition()).isEqualTo("DUPLICATE");
        assertThat(second.taskId()).isEqualTo(first.taskId());
        assertThat(dimTaskCountFor(odsRowRef)).isEqualTo(1);
        assertThat(ledgerCountFor(odsRowRef)).isEqualTo(1);
    }

    @Test
    void differentOdsRowRefsCreateDistinctDimTasks() {
        // 不同 ODS 行必须各自建任务：幂等不能退化成「全局只建一个」。
        String refA = newOdsRowRef();
        String refB = newOdsRowRef();
        PublicationCommittedDwdDimService service = newService();

        var first = service.process(message(UUID.randomUUID().toString(),
                "publication-dwd-x-" + shortId(), refA).getBytes(StandardCharsets.UTF_8));
        createdTaskIds.add(first.taskId());
        var second = service.process(message(UUID.randomUUID().toString(),
                "publication-dwd-y-" + shortId(), refB).getBytes(StandardCharsets.UTF_8));
        createdTaskIds.add(second.taskId());

        assertThat(first.taskId()).isNotEqualTo(second.taskId());
        assertThat(dimTaskCountFor(refA)).isEqualTo(1);
        assertThat(dimTaskCountFor(refB)).isEqualTo(1);
    }

    // ---------- 并发 ----------

    @Test
    void concurrentDeliveriesOfSameOdsRowRefCreateExactlyOneDimTask() throws Exception {
        String odsRowRef = newOdsRowRef();
        int concurrency = 4;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        List<Future<PublicationCommittedDwdDimService.ProcessResult>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < concurrency; i++) {
                // 每个线程用不同 eventId 与不同 publicationId，但共享同一个 ods_row_ref。
                byte[] payload = message(UUID.randomUUID().toString(),
                        "publication-dwd-conc-" + shortId(), odsRowRef).getBytes(StandardCharsets.UTF_8);
                PublicationCommittedDwdDimService service = newService();
                Callable<PublicationCommittedDwdDimService.ProcessResult> task = () -> {
                    start.await();
                    return service.process(payload);
                };
                futures.add(pool.submit(task));
            }
            start.countDown();

            List<String> taskIds = new ArrayList<>();
            int duplicateCount = 0;
            int failClosedCount = 0;
            for (Future<PublicationCommittedDwdDimService.ProcessResult> future : futures) {
                try {
                    var result = future.get(60, TimeUnit.SECONDS);
                    if ("DUPLICATE".equals(result.disposition())) {
                        duplicateCount++;
                    }
                    if (result.taskId() != null) {
                        taskIds.add(result.taskId());
                    }
                } catch (java.util.concurrent.ExecutionException conflict) {
                    // 并发竞争允许落败者失败关闭：它看到非终态账本（赢家尚未提交）或
                    // 撞上真实 MySQL 死锁回滚，两种情况都不建任务、不 ACK，重试会重新判定。
                    // 关键是绝不能出现第二个任务。
                    failClosedCount++;
                }
            }

            // 不变量：无论竞争如何，账本恰好一行、任务恰好一个。
            assertThat(ledgerCountFor(odsRowRef)).isEqualTo(1);
            assertThat(dimTaskCountFor(odsRowRef)).isEqualTo(1);
            assertThat(taskIds.stream().distinct().count()).isLessThanOrEqualTo(1);
            // 至少有一个消费者成功或判定为重复，且失败关闭者数量不超过总并发数。
            assertThat(duplicateCount + taskIds.stream().distinct().count()).isGreaterThanOrEqualTo(1);
            assertThat(failClosedCount).isLessThanOrEqualTo(concurrency);
        } finally {
            pool.shutdownNow();
            createdOdsRowRefs.add(odsRowRef);
            // 收集可能已创建的任务用于清理。
            createdTaskIds.addAll(jdbc.queryForList(
                    "SELECT task_id FROM task_dim_downstream_creation WHERE ods_row_ref = ? AND task_id IS NOT NULL",
                    String.class, odsRowRef));
        }
    }

    // ---------- 事务回滚 ----------

    @Test
    void taskCreationFailureRollsBackLedgerAndLeavesNoDimTask() {
        // 用不存在的 Pipeline 触发 createTask 的校验失败，验证「账本与任务要么都在、要么都不在」。
        String odsRowRef = newOdsRowRef();
        PublicationCommittedDwdDimService brokenService = new PublicationCommittedDwdDimService(
                objectMapper, jdbc, transaction, taskExecutionService, retryService,
                "203cdb3f-0a84-430a-9973-c227736524e2", "latest");
        byte[] payload = message(UUID.randomUUID().toString(),
                "publication-dwd-rollback-" + shortId(), odsRowRef).getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> brokenService.process(payload))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MEITUAN_ORDER_DIM_ROUTE_NOT_CONFIGURED");

        assertThat(ledgerCountFor(odsRowRef)).isZero();
        assertThat(dimTaskCountFor(odsRowRef)).isZero();
    }

    @Test
    void failureInsideCreateTaskLeavesNoLedgerRowAndAllowsSuccessfulRetry() {
        // 真实事务回滚：publicationId 含 "/" 能通过本服务的非空校验，
        // 但会被 TaskExecutionService 的 correlationId 格式校验拒绝 ——
        // 此时账本行已插入，必须随外层事务一起回滚，之后正常消息可成功建任务。
        String odsRowRef = newOdsRowRef();
        byte[] badPayload = message(UUID.randomUUID().toString(),
                "publication/dwd/invalid-" + shortId(), odsRowRef).getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> newService().process(badPayload))
                .isInstanceOf(IllegalArgumentException.class);

        // 事务回滚：既没有账本行，也没有任务。
        assertThat(ledgerCountFor(odsRowRef)).isZero();
        assertThat(dimTaskCountFor(odsRowRef)).isZero();

        // 重试恢复：同一 ods_row_ref 用合法消息可以成功建任务。
        byte[] goodPayload = message(UUID.randomUUID().toString(),
                "publication-dwd-retry-" + shortId(), odsRowRef).getBytes(StandardCharsets.UTF_8);
        var recovered = newService().process(goodPayload);
        createdTaskIds.add(recovered.taskId());
        assertThat(recovered.disposition()).isEqualTo(PublicationCommittedDwdDimService.LEDGER_TASK_CREATED);
        assertThat(ledgerCountFor(odsRowRef)).isEqualTo(1);
        assertThat(dimTaskCountFor(odsRowRef)).isEqualTo(1);
    }

    // ---------- 重启恢复 ----------

    @Test
    void terminalLedgerSurvivesProcessRestartAndPreventsSecondTask() {
        String odsRowRef = newOdsRowRef();
        String publicationId = "publication-dwd-restart-" + shortId();

        // 第一个「进程」建任务。
        var first = newService().process(message(UUID.randomUUID().toString(), publicationId, odsRowRef)
                .getBytes(StandardCharsets.UTF_8));
        createdTaskIds.add(first.taskId());

        // 模拟重启：完全新建服务实例与连接（无内存状态可依赖）。
        var afterRestart = newService().process(message(UUID.randomUUID().toString(),
                publicationId, odsRowRef).getBytes(StandardCharsets.UTF_8));

        assertThat(afterRestart.disposition()).isEqualTo("DUPLICATE");
        assertThat(afterRestart.taskId()).isEqualTo(first.taskId());
        assertThat(dimTaskCountFor(odsRowRef)).isEqualTo(1);
    }

    @Test
    void taskCarriesPublishedInputReferenceVerbatim() {
        // DIM 任务的输入必须是上游 DWD 发布登记的那一对值，不得重新推导。
        String odsRowRef = newOdsRowRef();
        var result = newService().process(message(UUID.randomUUID().toString(),
                "publication-dwd-input-" + shortId(), odsRowRef).getBytes(StandardCharsets.UTF_8));
        createdTaskIds.add(result.taskId());

        String inputRefs = jdbc.queryForObject(
                "SELECT input_refs_json FROM task_execution_context_snapshot WHERE task_id = ?",
                String.class, result.taskId());
        String pipelineId = jdbc.queryForObject(
                "SELECT pipeline_id FROM task_execution_context_snapshot WHERE task_id = ?",
                String.class, result.taskId());

        assertThat(inputRefs).contains(odsRowRef).contains(DIGEST);
        assertThat(pipelineId).isEqualTo("203cdb3f-0a84-430a-9973-c227736524e2");
    }

    // ---------- 失败关闭：Pipeline 未配置 ----------

    @Test
    void unconfiguredPipelineFailsClosedWithoutLedgerOrTask() {
        String odsRowRef = newOdsRowRef();
        PublicationCommittedDwdDimService unconfigured = new PublicationCommittedDwdDimService(
                objectMapper, jdbc, transaction, taskExecutionService, retryService, "", "v1");

        assertThatThrownBy(() -> unconfigured.process(message(UUID.randomUUID().toString(),
                "publication-dwd-noconfig-" + shortId(), odsRowRef).getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MEITUAN_ORDER_DIM_ROUTE_NOT_CONFIGURED");

        assertThat(ledgerCountFor(odsRowRef)).isZero();
        assertThat(dimTaskCountFor(odsRowRef)).isZero();
    }

    // ---------- 辅助 ----------

    private int dimTaskCountFor(String odsRowRef) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM task_dim_downstream_creation
                WHERE ods_row_ref = ? AND task_id IS NOT NULL
                """, Integer.class, odsRowRef);
    }

    private int ledgerCountFor(String odsRowRef) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_dim_downstream_creation WHERE ods_row_ref = ?",
                Integer.class, odsRowRef);
    }

    private String newOdsRowRef() {
        String ref = "ods-row://ods_meituan_order/" + shortId() + "/" + shortId() + "/1/1";
        createdOdsRowRefs.add(ref);
        return ref;
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    }

    private static String message(String eventId, String publicationId, String odsRowRef) {
        return """
                {"eventId":"%s","eventType":"dataset.publication.committed","schemaVersion":3,
                 "occurredAt":"2026-12-31T00:00:00Z","createdAt":"2026-12-31T00:00:01Z",
                 "producer":"platform-management","subject":"publication/%s",
                 "correlationId":"%s","payload":{
                 "publicationId":"%s","datasetId":"%s","datasetVersionId":"version-dwd-1",
                 "odsRowRef":"%s","inputManifestDigest":"%s"}}
                """.formatted(eventId, publicationId, publicationId, publicationId,
                DWD_DATASET, odsRowRef, DIGEST);
    }
}
