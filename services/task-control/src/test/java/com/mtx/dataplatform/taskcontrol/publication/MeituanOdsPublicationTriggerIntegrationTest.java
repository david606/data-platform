package com.mtx.dataplatform.taskcontrol.publication;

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
 * ODS 自动发布触发器的真实 MySQL 集成测试。
 *
 * <p>覆盖四类只能在数据库层证明的语义：候选筛选（只看已成功的 ODS 任务）、
 * 完成后移出批次、失败保持 OPEN 并退避、并发 markCompleted 不会把 COMPLETED 回退。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "task-control.outbox.publisher.enabled=false",
        "task-control.meituan-order-ods.publication-trigger.enabled=false"
})
class MeituanOdsPublicationTriggerIntegrationTest {

    private static final String PIPELINE = "203cdb3f-0a84-430a-9973-c227736524e2";
    private static final String PAYLOAD_DIGEST = "a".repeat(64);

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TaskExecutionService taskExecutionService;

    private final List<String> createdTaskIds = new java.util.ArrayList<>();

    /**
     * 清理本测试创建的 Task 全链路数据。
     *
     * <p>测试库由多个 IT 共用；遗留的 PENDING Outbox 行会让其它用例的
     * {@code claimNext} 抢到不属于自己的行，因此必须按外键顺序删干净。</p>
     */
    @AfterEach
    void cleanFixtures() {
        for (String taskId : createdTaskIds) {
            jdbc.update("DELETE FROM task_execution_request_outbox WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_execution_result_report WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_accepted_execution_result WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_ingestion_event_inbox WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
        createdTaskIds.clear();
    }

    @Test
    void succeededOdsTaskIsCandidateAndCompletedTaskIsNot() {
        String candidateTask = createOdsTask("SUCCEEDED");
        String completedTask = createOdsTask("SUCCEEDED");
        trigger().markCompleted(completedTask);

        List<String> candidateIds = trigger().loadCandidates().stream()
                .map(MeituanOdsPublicationTrigger.Candidate::taskId)
                .toList();

        assertThat(candidateIds).contains(candidateTask);
        assertThat(candidateIds).doesNotContain(completedTask);
    }

    @Test
    void failedOdsTaskAndOtherTaskTypesAreNeverCandidates() {
        String failed = createOdsTask("FAILED");
        String otherType = createTaskWithType("MEITUAN_REFUND_OBSERVATION", "SUCCEEDED");

        List<String> candidateIds = trigger().loadCandidates().stream()
                .map(MeituanOdsPublicationTrigger.Candidate::taskId)
                .toList();

        assertThat(candidateIds).doesNotContain(failed, otherType);
    }

    @Test
    void successfulPublishWritesCompletedAndLeavesRound() {
        String taskId = createOdsTask("SUCCEEDED");

        trigger().publishSucceeded();

        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(trigger().loadCandidates().stream().map(MeituanOdsPublicationTrigger.Candidate::taskId))
                .doesNotContain(taskId);
    }

    @Test
    void http5xxKeepsOpenWithBackoffAndDoesNotBlockLaterTask() {
        String failing = createOdsTask("SUCCEEDED");
        String later = createOdsTask("SUCCEEDED");
        MeituanOdsPublicationClient client = mock(MeituanOdsPublicationClient.class);
        doAnswer(invocation -> {
            MeituanOdsPublicationTrigger.Candidate candidate = invocation.getArgument(0);
            if (failing.equals(candidate.taskId())) {
                throw HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "err", null, null, null);
            }
            return null;
        }).when(client).publish(any());

        // 让其它历史候选不参与本轮，只观察本次两个任务。
        jdbc.update("""
                UPDATE task_ingestion_event_inbox
                SET ods_publication_next_attempt_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 1 HOUR)
                WHERE ods_publication_status = 'OPEN' AND task_id NOT IN (?, ?)
                """, failing, later);

        trigger(client).publishSucceeded();

        assertThat(status(failing)).isEqualTo("OPEN");
        assertThat(attempts(failing)).isGreaterThanOrEqualTo(1);
        Boolean retryInFuture = jdbc.queryForObject("""
                SELECT ods_publication_next_attempt_at > UTC_TIMESTAMP(6)
                FROM task_ingestion_event_inbox WHERE task_id = ?
                """, Boolean.class, failing);
        assertThat(retryInFuture).isTrue();
        assertThat(status(later)).isEqualTo("COMPLETED");
    }

    @Test
    void concurrentCompleteThenRetryCannotRevertCompleted() throws Exception {
        String taskId = createOdsTask("SUCCEEDED");
        MeituanOdsPublicationTrigger trigger = trigger();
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
        assertThat(trigger.loadCandidates().stream().map(MeituanOdsPublicationTrigger.Candidate::taskId))
                .doesNotContain(taskId);
    }

    private MeituanOdsPublicationTrigger trigger() {
        return trigger(mock(MeituanOdsPublicationClient.class));
    }

    private MeituanOdsPublicationTrigger trigger(MeituanOdsPublicationClient client) {
        return new MeituanOdsPublicationTrigger(jdbc, client, true, java.time.Duration.ofSeconds(10));
    }

    private String status(String taskId) {
        return jdbc.queryForObject(
                "SELECT ods_publication_status FROM task_ingestion_event_inbox WHERE task_id = ?",
                String.class, taskId);
    }

    private int attempts(String taskId) {
        Integer value = jdbc.queryForObject(
                "SELECT ods_publication_attempts FROM task_ingestion_event_inbox WHERE task_id = ?",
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

    private String createOdsTask(String outcome) {
        return createTaskWithType(MeituanOdsPublicationTrigger.ODS_TASK_TYPE, outcome);
    }

    /**
     * 构造「已消费的 Ingestion 事件 + ODS Task + Accepted Result」的最小真实夹具。
     *
     * <p>直接调用 {@link TaskExecutionService} 而不是伪造整条 Kafka 链路：
     * 本测试关注的是触发器读取哪些行，Task 创建本身已由 Ingestion 集成测试覆盖。</p>
     */
    private String createTaskWithType(String taskType, String outcome) {
        String eventId = UUID.randomUUID().toString();
        String recordId = UUID.randomUUID().toString();
        String rawPayloadRef = "ingestion-record/" + recordId + "/raw-payload";
        TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask(
                new TaskExecutionService.TaskCreationCommand(
                        taskType, PIPELINE, "v1",
                        List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload
                                .ImmutableReference(rawPayloadRef, PAYLOAD_DIGEST)),
                        List.of(),
                        "meituan-ods-" + recordId));
        createdTaskIds.add(assignment.taskId());
        jdbc.update("""
                INSERT INTO task_ingestion_event_inbox
                (event_id, message_sha256, ingestion_record_id, source_id, source_instance_id,
                 source_event_id, payload_sha256, raw_payload_ref, task_id, disposition,
                 received_at, processed_at)
                VALUES (?, ?, ?, 'meituan-waimai-order', '10001-2000002', ?, ?, ?, ?,
                        'TASK_CREATED', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, eventId, PAYLOAD_DIGEST, recordId, "9000000-" + recordId,
                PAYLOAD_DIGEST, rawPayloadRef, assignment.taskId());

        String attemptId = jdbc.queryForObject(
                "SELECT current_attempt_id FROM task_instance WHERE task_id = ?",
                String.class, assignment.taskId());
        long fencing = jdbc.queryForObject(
                "SELECT current_fencing_token FROM task_instance WHERE task_id = ?",
                Long.class, assignment.taskId());
        if ("SUCCEEDED".equals(outcome)) {
            taskExecutionService.acceptResult(
                    UUID.randomUUID().toString(),
                    "task.execution.succeeded",
                    new TaskExecutionResultPayload(
                            assignment.taskId(), attemptId, fencing,
                            "localmanifest://" + assignment.taskId() + "/manifest.json",
                            PAYLOAD_DIGEST, null, null));
        } else {
            taskExecutionService.acceptResult(
                    UUID.randomUUID().toString(),
                    "task.execution.failed",
                    new TaskExecutionResultPayload(
                            assignment.taskId(), attemptId, fencing, null, null,
                            "WORKER_FAILED", "MEITUAN_ORDER_WRITE_FAILED"));
        }
        return assignment.taskId();
    }
}
