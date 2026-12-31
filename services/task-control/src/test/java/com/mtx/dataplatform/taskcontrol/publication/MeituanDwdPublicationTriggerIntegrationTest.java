package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpServerErrorException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;

@ActiveProfiles("test")
@SpringBootTest(properties = {
        "task-control.outbox.publisher.enabled=false",
        "task-control.meituan-order-dwd.pipeline-id=203cdb3f-0a84-430a-9973-c227736524e2",
        "task-control.meituan-order-dwd.pipeline-version=v1",
        "task-control.meituan-order-dwd.publication-trigger.enabled=false"
})
class MeituanDwdPublicationTriggerIntegrationTest {

    private static final String PIPELINE = "203cdb3f-0a84-430a-9973-c227736524e2";
    private static final String DIGEST = "a".repeat(64);

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transaction;
    @Autowired private TaskExecutionService taskExecutionService;
    @Autowired private ObjectMapper objectMapper;

    private final java.util.List<String> createdTaskIds = new java.util.ArrayList<>();

    /**
     * 清理本测试创建的 Task 全链路数据。
     *
     * <p>测试库由多个 IT 共用。遗留的 PENDING/IN_FLIGHT 执行请求 Outbox 行会被其它用例的
     * {@code claimNext} 抢到，导致与本用例无关的断言失败，因此必须按外键顺序删干净。</p>
     */
    @AfterEach
    void cleanFixtures() {
        for (String taskId : createdTaskIds) {
            jdbc.update("DELETE FROM task_publication_committed_inbox WHERE task_id = ?", taskId);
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
    void auto441SucceededTaskIsCandidateAndManualOrCompletedAreNot() {
        String autoTaskId = createAutoSucceeded();
        String manualTaskId = createManualSucceeded();
        String completedTaskId = createAutoSucceeded();
        trigger().markCompleted(completedTaskId);

        List<String> candidateIds = trigger().loadCandidates().stream()
                .map(MeituanDwdPublicationTrigger.Candidate::taskId)
                .toList();

        assertThat(candidateIds).contains(autoTaskId);
        assertThat(candidateIds).doesNotContain(manualTaskId, completedTaskId);
    }

    @Test
    void highAttemptBackoffDoesNotBlockNewTask() {
        String oldFailed = createAutoSucceeded();
        String fresh = createAutoSucceeded();
        jdbc.update("""
                UPDATE task_publication_committed_inbox
                SET dwd_publication_attempts = 9,
                    dwd_publication_next_attempt_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 1 HOUR)
                WHERE dwd_publication_status = 'OPEN' AND task_id <> ?
                """, fresh);

        List<String> candidateIds = trigger().loadCandidates().stream()
                .map(MeituanDwdPublicationTrigger.Candidate::taskId)
                .toList();

        assertThat(candidateIds).contains(fresh);
        assertThat(candidateIds).doesNotContain(oldFailed);
        assertThat(candidateIds.size()).isLessThanOrEqualTo(5);
    }

    @Test
    void successfulPublishWritesCompletedAndLeavesRound() {
        String taskId = createAutoSucceeded();
        MeituanDwdPublicationClient client = mock(MeituanDwdPublicationClient.class);
        trigger(client).publishSucceeded();

        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(trigger(client).loadCandidates().stream().map(MeituanDwdPublicationTrigger.Candidate::taskId))
                .doesNotContain(taskId);
    }

    @Test
    void http5xxIncrementsAttemptsAndKeepsOpenForRetry() {
        String failed = createAutoSucceeded();
        String later = createAutoSucceeded();
        MeituanDwdPublicationClient client = mock(MeituanDwdPublicationClient.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            MeituanDwdPublicationTrigger.Candidate candidate = invocation.getArgument(0);
            if (failed.equals(candidate.taskId())) {
                throw HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "err", null, null, null);
            }
            return null;
        }).when(client).publish(any());

        jdbc.update("""
                UPDATE task_publication_committed_inbox
                SET dwd_publication_next_attempt_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 1 HOUR)
                WHERE dwd_publication_status = 'OPEN' AND task_id NOT IN (?, ?)
                """, failed, later);

        trigger(client).publishSucceeded();

        assertThat(status(failed)).isEqualTo("OPEN");
        assertThat(attempts(failed)).isGreaterThanOrEqualTo(1);
        Boolean retryInFuture = jdbc.queryForObject("""
                SELECT dwd_publication_next_attempt_at > UTC_TIMESTAMP(6)
                FROM task_publication_committed_inbox WHERE task_id = ?
                """, Boolean.class, failed);
        assertThat(retryInFuture).isTrue();
        assertThat(status(later)).isEqualTo("COMPLETED");
    }

    @Test
    void concurrentCompleteThenRetryCannotRevertCompleted() throws Exception {
        String taskId = createAutoSucceeded();
        MeituanDwdPublicationTrigger trigger = trigger();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> first = executor.submit(() -> {
                await(start);
                trigger.markCompleted(taskId);
            });
            Future<?> second = executor.submit(() -> {
                await(start);
                trigger.markCompleted(taskId);
                trigger.markRetry(taskId);
            });
            start.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(attempts(taskId)).isZero();
        assertThat(trigger.loadCandidates().stream().map(MeituanDwdPublicationTrigger.Candidate::taskId))
                .doesNotContain(taskId);
    }

    private MeituanDwdPublicationTrigger trigger() {
        return trigger(mock(MeituanDwdPublicationClient.class));
    }

    private MeituanDwdPublicationTrigger trigger(MeituanDwdPublicationClient client) {
        return new MeituanDwdPublicationTrigger(
                jdbc, objectMapper, client, true, Duration.ofSeconds(10));
    }

    private String status(String taskId) {
        return jdbc.queryForObject(
                "SELECT dwd_publication_status FROM task_publication_committed_inbox WHERE task_id = ?",
                String.class, taskId);
    }

    private int attempts(String taskId) {
        Integer value = jdbc.queryForObject(
                "SELECT dwd_publication_attempts FROM task_publication_committed_inbox WHERE task_id = ?",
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

    private String createAutoSucceeded() {
        String eventId = UUID.randomUUID().toString();
        String publicationId = "mt-it-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String odsTask = "ods" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String message = """
                {"eventId":"%s","eventType":"dataset.publication.committed","schemaVersion":1,
                 "correlationId":"%s","payload":{
                 "publicationId":"%s","datasetId":"dataset.example.meituan-order",
                 "datasetVersionId":"version-%s",
                 "odsRowRef":"ods-row://ods_meituan_order/%s/%s-attempt/1/1"}}
                """.formatted(eventId, publicationId, publicationId, publicationId, odsTask, odsTask);
        PublicationCommittedService service = new PublicationCommittedService(
                objectMapper, jdbc, transaction, taskExecutionService, null, PIPELINE, "v1");
        String taskId = service.process(message.getBytes(StandardCharsets.UTF_8)).taskId();
        createdTaskIds.add(taskId);
        acceptSuccess(taskId);
        return taskId;
    }

    private String createManualSucceeded() {
        TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask(
                new TaskExecutionService.TaskCreationCommand(
                        PublicationCommittedService.DWD_TASK_TYPE,
                        PIPELINE,
                        "v1",
                        List.of(new TaskExecutionRequestedPayload.ImmutableReference(
                                "ods-row://ods_meituan_order/manual/manual-attempt/1/1", DIGEST)),
                        List.of(),
                        UUID.randomUUID().toString()));
        createdTaskIds.add(assignment.taskId());
        acceptSuccess(assignment.taskId());
        return assignment.taskId();
    }

    private void acceptSuccess(String taskId) {
        String attemptId = jdbc.queryForObject(
                "SELECT current_attempt_id FROM task_instance WHERE task_id = ?", String.class, taskId);
        long fencing = jdbc.queryForObject(
                "SELECT current_fencing_token FROM task_instance WHERE task_id = ?", Long.class, taskId);
        taskExecutionService.acceptResult(
                UUID.randomUUID().toString(),
                "task.execution.succeeded",
                new TaskExecutionResultPayload(
                        taskId, attemptId, fencing,
                        "localmanifest://" + taskId + "/manifest.json",
                        DIGEST, null, null));
    }
}
