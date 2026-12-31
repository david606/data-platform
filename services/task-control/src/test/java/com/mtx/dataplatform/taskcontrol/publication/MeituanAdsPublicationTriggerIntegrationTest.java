package com.mtx.dataplatform.taskcontrol.publication;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.mtx.dataplatform.contracts.TaskExecutionResultPayload;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.HttpServerErrorException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * ADS 自动发布触发器的真实 MySQL 集成测试。
 *
 * <p>覆盖只能在数据库层证明的语义：候选筛选（只看已成功且结果已被接受的 ADS 任务）、
 * 进度发现按 (dataset_id, task_id, attempt_id) 幂等、完成后移出批次、
 * 失败保持 OPEN 并退避、并发 markCompleted 不会把 COMPLETED 回退、
 * 以及任务重放后旧 Attempt 的进度行不再产生候选。</p>
 *
 * <p>同时证明 ADS 进度表与 ODS / DWD / DIM / DWS 的进度语义相互隔离：
 * 其它层任务不会在 ADS 进度表里留下任何行。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "task-control.outbox.publisher.enabled=false",
        "task-control.meituan-ads.publication-trigger.enabled=false"
})
class MeituanAdsPublicationTriggerIntegrationTest {

    private static final String PIPELINE = "203cdb3f-0a84-430a-9973-c227736524e2";
    private static final String WINDOW_DIGEST = "a".repeat(64);

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TaskExecutionService taskExecutionService;

    private final List<String> createdTaskIds = new ArrayList<>();

    /**
     * 清理本测试创建的 Task 全链路数据。
     *
     * <p>测试库由多个 IT 共用；遗留的 PENDING Outbox 行会让其它用例的
     * {@code claimNext} 抢到不属于自己的行，因此必须按外键顺序删干净。</p>
     */
    @AfterEach
    void cleanFixtures() {
        for (String taskId : createdTaskIds) {
            jdbc.update("DELETE FROM task_ads_publication_progress WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_execution_request_outbox WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_execution_result_report WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_accepted_execution_result WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
        createdTaskIds.clear();
    }

    @Test
    void seedCreatesOpenProgressOnlyForSucceededAcceptedAdsTasks() {
        String succeeded = createAdsTask("SUCCEEDED");
        String failed = createAdsTask("FAILED");
        String otherType = createTaskWithType("MEITUAN_ORDER_DWS_DAILY_AGGREGATE", "SUCCEEDED");

        trigger().seedMissingProgress();

        assertThat(progressRowCount(succeeded)).isEqualTo(1);
        assertThat(status(succeeded)).isEqualTo("OPEN");
        assertThat(progressRowCount(failed)).isZero();
        assertThat(progressRowCount(otherType)).isZero();
    }

    @Test
    void succeededAdsTaskIsCandidateAndCompletedTaskIsNot() {
        String candidateTask = createAdsTask("SUCCEEDED");
        String completedTask = createAdsTask("SUCCEEDED");
        trigger().seedMissingProgress();
        trigger().markCompleted(completedTask, currentAttemptId(completedTask));

        List<String> candidateIds = trigger().loadCandidates().stream()
                .map(MeituanAdsPublicationTrigger.Candidate::taskId)
                .toList();

        assertThat(candidateIds).contains(candidateTask);
        assertThat(candidateIds).doesNotContain(completedTask);
    }

    @Test
    void failedAdsTaskAndOtherTaskTypesAreNeverCandidates() {
        String failed = createAdsTask("FAILED");
        String otherType = createTaskWithType("MEITUAN_ORDER_DWS_DAILY_AGGREGATE", "SUCCEEDED");
        trigger().seedMissingProgress();

        List<String> candidateIds = trigger().loadCandidates().stream()
                .map(MeituanAdsPublicationTrigger.Candidate::taskId)
                .toList();

        assertThat(candidateIds).doesNotContain(failed, otherType);
    }

    /**
     * ADS 的失败关闭在任务层就是「没有 Accepted SUCCEEDED 结果」：
     * 无已发布 DWS 输入、已发布 DWS 值不一致都会让 Executor 返回 failed，
     * 因此这类任务不会成为候选，也就不会产生虚假的零值指标。
     */
    @Test
    void adsTaskThatFailedClosedOnMissingPublishedDwsInputIsNeverPublished() {
        String taskId = createTaskWithTypeAndFailure(
                MeituanAdsPublicationTrigger.ADS_TASK_TYPE,
                "TRANSFORM_VALIDATION",
                "MEITUAN_ADS_NO_PUBLISHED_DWS_INPUT");

        trigger().seedMissingProgress();

        assertThat(progressRowCount(taskId)).isZero();
        assertThat(trigger().loadCandidates().stream()
                .map(MeituanAdsPublicationTrigger.Candidate::taskId))
                .doesNotContain(taskId);
    }

    @Test
    void seedIsIdempotentAndDoesNotResetCompletedOrBackoff() {
        String taskId = createAdsTask("SUCCEEDED");
        String attemptId = currentAttemptId(taskId);

        trigger().seedMissingProgress();
        trigger().markCompleted(taskId, attemptId);
        trigger().seedMissingProgress();

        assertThat(progressRowCount(taskId)).isEqualTo(1);
        assertThat(status(taskId)).isEqualTo("COMPLETED");

        String retried = createAdsTask("SUCCEEDED");
        String retriedAttempt = currentAttemptId(retried);
        trigger().seedMissingProgress();
        trigger().markRetry(retried, retriedAttempt);
        trigger().seedMissingProgress();

        assertThat(progressRowCount(retried)).isEqualTo(1);
        assertThat(status(retried)).isEqualTo("OPEN");
        assertThat(attempts(retried)).isEqualTo(1);
    }

    @Test
    void candidateCarriesDwsWindowInputReferenceFromExecutionContext() {
        String taskId = createAdsTask("SUCCEEDED");
        trigger().seedMissingProgress();

        MeituanAdsPublicationTrigger.Candidate candidate = trigger().loadCandidates().stream()
                .filter(item -> taskId.equals(item.taskId()))
                .findFirst()
                .orElseThrow();

        assertThat(candidate.inputManifestRef()).startsWith("dws-window://");
        assertThat(candidate.inputManifestDigest()).isEqualTo(WINDOW_DIGEST);
        assertThat(candidate.attemptId()).isEqualTo(currentAttemptId(taskId));
        assertThat(candidate.pipelineId()).isEqualTo(PIPELINE);
        assertThat(candidate.pipelineVersion()).isEqualTo("v1");
    }

    @Test
    void successfulPublishWritesCompletedAndLeavesRound() {
        String taskId = createAdsTask("SUCCEEDED");
        trigger().seedMissingProgress();

        trigger().publishSucceeded();

        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(trigger().loadCandidates().stream().map(MeituanAdsPublicationTrigger.Candidate::taskId))
                .doesNotContain(taskId);
    }

    @Test
    void http5xxKeepsOpenWithBackoffAndDoesNotBlockLaterTask() {
        String failing = createAdsTask("SUCCEEDED");
        String later = createAdsTask("SUCCEEDED");
        trigger().seedMissingProgress();
        MeituanAdsPublicationClient client = mock(MeituanAdsPublicationClient.class);
        doAnswer(invocation -> {
            MeituanAdsPublicationTrigger.Candidate candidate = invocation.getArgument(0);
            if (failing.equals(candidate.taskId())) {
                throw HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "err", null, null, null);
            }
            return null;
        }).when(client).publish(any());

        // 让其它历史候选不参与本轮，只观察本次两个任务。
        jdbc.update("""
                UPDATE task_ads_publication_progress
                SET next_attempt_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 1 HOUR)
                WHERE status = 'OPEN' AND task_id NOT IN (?, ?)
                """, failing, later);

        trigger(client).publishSucceeded();

        assertThat(status(failing)).isEqualTo("OPEN");
        assertThat(attempts(failing)).isGreaterThanOrEqualTo(1);
        Boolean retryInFuture = jdbc.queryForObject("""
                SELECT next_attempt_at > UTC_TIMESTAMP(6)
                FROM task_ads_publication_progress WHERE task_id = ?
                """, Boolean.class, failing);
        assertThat(retryInFuture).isTrue();
        assertThat(status(later)).isEqualTo("COMPLETED");
    }

    @Test
    void concurrentCompleteThenRetryCannotRevertCompleted() throws Exception {
        String taskId = createAdsTask("SUCCEEDED");
        String attemptId = currentAttemptId(taskId);
        trigger().seedMissingProgress();
        MeituanAdsPublicationTrigger trigger = trigger();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> first = executor.submit(() -> {
                await(start);
                trigger.markCompleted(taskId, attemptId);
            });
            Future<?> second = executor.submit(() -> {
                await(start);
                trigger.markCompleted(taskId, attemptId);
                trigger.markRetry(taskId, attemptId);
            });
            start.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(attempts(taskId)).isZero();
        assertThat(trigger.loadCandidates().stream().map(MeituanAdsPublicationTrigger.Candidate::taskId))
                .doesNotContain(taskId);
    }

    /**
     * 进度行必须绑定任务的当前 Attempt。
     *
     * <p>真实链路里，一个 ADS 任务被重放时会产生新的 Attempt；若旧 Attempt 的进度行仍然存在，
     * 它不得把已被取代的执行结果再次送进发布。这里直接在库里补一条指向「非当前 Attempt」的
     * 进度行来复现该状态（该 Attempt 上没有 Accepted Result，任务仍以当前 Attempt 为准）。</p>
     */
    @Test
    void progressRowBoundToSupersededAttemptIsNotCandidate() {
        String taskId = createAdsTask("SUCCEEDED");
        String currentAttempt = currentAttemptId(taskId);
        String supersededAttempt = "superseded-" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO task_ads_publication_progress
                    (dataset_id, task_id, attempt_id, status, attempts, next_attempt_at, created_at, updated_at)
                VALUES (?, ?, ?, 'OPEN', 0, NULL, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, MeituanAdsPublicationTrigger.ADS_DATASET_ID, taskId, supersededAttempt);
        trigger().seedMissingProgress();

        List<MeituanAdsPublicationTrigger.Candidate> candidates = trigger().loadCandidates().stream()
                .filter(candidate -> taskId.equals(candidate.taskId()))
                .toList();

        // 两条进度行里只有绑定当前 Attempt 的那一条成为候选，且只出现一次。
        assertThat(progressRowCount(taskId)).isEqualTo(2);
        assertThat(candidates).hasSize(1);
        assertThat(candidates.getFirst().attemptId()).isEqualTo(currentAttempt);
    }

    private MeituanAdsPublicationTrigger trigger() {
        return trigger(mock(MeituanAdsPublicationClient.class));
    }

    private MeituanAdsPublicationTrigger trigger(MeituanAdsPublicationClient client) {
        return new MeituanAdsPublicationTrigger(
                jdbc, new com.fasterxml.jackson.databind.ObjectMapper(), client, true,
                java.time.Duration.ofSeconds(10));
    }

    private String currentAttemptId(String taskId) {
        return jdbc.queryForObject(
                "SELECT current_attempt_id FROM task_instance WHERE task_id = ?", String.class, taskId);
    }

    private int progressRowCount(String taskId) {
        Integer value = jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_ads_publication_progress WHERE task_id = ?",
                Integer.class, taskId);
        return value == null ? 0 : value;
    }

    private String status(String taskId) {
        return jdbc.queryForObject(
                "SELECT status FROM task_ads_publication_progress WHERE task_id = ?",
                String.class, taskId);
    }

    private int attempts(String taskId) {
        Integer value = jdbc.queryForObject(
                "SELECT attempts FROM task_ads_publication_progress WHERE task_id = ?",
                Integer.class, taskId);
        return value == null ? 0 : value;
    }

    private static void await(CountDownLatch start) {
        try {
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("start latch timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private String createAdsTask(String outcome) {
        return createTaskWithType(MeituanAdsPublicationTrigger.ADS_TASK_TYPE, outcome);
    }

    /**
     * 构造「ADS Task + 固定窗口输入引用 + Accepted Result」的最小真实夹具。
     *
     * <p>直接调用 {@link TaskExecutionService} 而不是伪造整条 Kafka 链路：
     * ADS 任务本身仍由人工 {@code POST /internal/tasks} 创建
     * （DWS COMMITTED 尚未自动建任务），本测试关注的是触发器如何发现与推进这些任务。</p>
     */
    private String createTaskWithType(String taskType, String outcome) {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String statDate = "2026-12-23";
        String windowRef = "dws-window://" + statDate;
        TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask(
                new TaskExecutionService.TaskCreationCommand(
                        taskType, PIPELINE, "v1",
                        List.of(new TaskExecutionRequestedPayload.ImmutableReference(
                                windowRef, WINDOW_DIGEST)),
                        List.of(),
                        "meituan-ads-" + suffix));
        createdTaskIds.add(assignment.taskId());

        String attemptId = assignment.attemptId();
        long fencing = assignment.fencingToken();
        if ("SUCCEEDED".equals(outcome)) {
            taskExecutionService.acceptResult(
                    UUID.randomUUID().toString(),
                    "task.execution.succeeded",
                    new TaskExecutionResultPayload(
                            assignment.taskId(), attemptId, fencing,
                            "localmanifest://" + assignment.taskId() + "/" + attemptId + "/1/1/manifest.json",
                            WINDOW_DIGEST, null, null));
        } else {
            taskExecutionService.acceptResult(
                    UUID.randomUUID().toString(),
                    "task.execution.failed",
                    new TaskExecutionResultPayload(
                            assignment.taskId(), attemptId, fencing, null, null,
                            "TRANSFORM_VALIDATION", "MEITUAN_ADS_INPUT_INVALID"));
        }
        return assignment.taskId();
    }

    /** 失败关闭夹具：明确记录 ADS 的失败错误码，证明它不会进入发布。 */
    private String createTaskWithTypeAndFailure(
            String taskType, String failureCategory, String errorCode) {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String windowRef = "dws-window://2026-12-23";
        TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask(
                new TaskExecutionService.TaskCreationCommand(
                        taskType, PIPELINE, "v1",
                        List.of(new TaskExecutionRequestedPayload.ImmutableReference(
                                windowRef, WINDOW_DIGEST)),
                        List.of(),
                        "meituan-ads-failed-" + suffix));
        createdTaskIds.add(assignment.taskId());
        taskExecutionService.acceptResult(
                UUID.randomUUID().toString(),
                "task.execution.failed",
                new TaskExecutionResultPayload(
                        assignment.taskId(), assignment.attemptId(), assignment.fencingToken(),
                        null, null, failureCategory, errorCode));
        return assignment.taskId();
    }
}
