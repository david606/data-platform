package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.mtx.dataplatform.contracts.TaskExecutionResultPayload;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("test")
@SpringBootTest
class TaskExecutionServiceIntegrationTest {
    @Autowired private TaskExecutionService taskExecutionService;
    @Autowired private JdbcTemplate jdbcTemplate;
    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String taskId : taskIds) {
            jdbcTemplate.update("DELETE FROM task_execution_request_outbox WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_execution_result_report WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_accepted_execution_result WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
    }

    @Test
    void shouldCreateTaskAttemptContextAndOutboxInOneTransaction() {
        var assignment = createTask();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM task_execution_context_snapshot WHERE task_id = ?",
                Integer.class, assignment.taskId())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM task_execution_request_outbox
                WHERE task_id = ? AND attempt_id = ? AND event_id = ?
                """, Integer.class, assignment.taskId(), assignment.attemptId(), assignment.eventId())).isEqualTo(1);
        String payload = jdbcTemplate.queryForObject(
                "SELECT event_payload FROM task_execution_request_outbox WHERE event_id = ?",
                String.class, assignment.eventId());
        assertThat(payload).contains("\"pipelineId\":\"orders-hourly\"")
                .contains("\"pipelineVersion\":\"v1\"")
                .contains("\"attemptId\":\"" + assignment.attemptId() + "\"");
    }

    @Test
    void shouldReusePinnedContextAndCreateNewRequestWhenAttemptIsReallocated() {
        var first = createTask();
        var second = taskExecutionService.allocateNextAttempt(first.taskId());
        assertThat(second.fencingToken()).isEqualTo(2L);
        assertThat(second.attemptId()).isNotEqualTo(first.attemptId());
        assertThat(second.eventId()).isNotEqualTo(first.eventId());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM task_execution_request_outbox WHERE task_id = ?",
                Integer.class, first.taskId())).isEqualTo(2);
        String payload = jdbcTemplate.queryForObject(
                "SELECT event_payload FROM task_execution_request_outbox WHERE event_id = ?",
                String.class, second.eventId());
        assertThat(payload).contains("\"pipelineVersion\":\"v1\"").contains("ingestion-record/record-001");
    }

    @Test
    void shouldRejectMissingOrLatestVersionsBeforeWritingTask() {
        assertThatThrownBy(() -> taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", "orders-hourly", "latest",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference("input/1", "v1")), List.of(), null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", "orders-hourly", "v1", List.of(), List.of(), null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldFenceOldAttemptAndAcceptOnlyCurrentAttemptResult() {
        var first = createTask();
        var second = taskExecutionService.allocateNextAttempt(first.taskId());
        assertThat(first.fencingToken()).isEqualTo(1L);
        assertThat(second.fencingToken()).isEqualTo(2L);
        assertThat(taskExecutionService.acceptResult("event-stale-" + first.taskId(),
                "task.execution.succeeded", success(first, "a".repeat(64), "manifest-old")).disposition())
                .isEqualTo("STALE_ATTEMPT");
        assertThat(taskExecutionService.acceptResult("event-current-" + first.taskId(),
                "task.execution.succeeded", success(second, "b".repeat(64), "manifest-current")).disposition())
                .isEqualTo("ACCEPTED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM task_instance WHERE task_id = ?",
                String.class, first.taskId())).isEqualTo("SUCCEEDED");
    }

    @Test
    void shouldTreatSameEventAsDuplicateAndRejectConflictingResult() {
        var assignment = createTask();
        String eventId = "event-accepted-" + assignment.taskId();
        var original = success(assignment, "c".repeat(64), "manifest-original");
        assertThat(taskExecutionService.acceptResult(eventId, "task.execution.succeeded", original).disposition())
                .isEqualTo("ACCEPTED");
        assertThat(taskExecutionService.acceptResult(eventId, "task.execution.succeeded", original).disposition())
                .isEqualTo("DUPLICATE");
        assertThat(taskExecutionService.acceptResult("event-conflict-" + assignment.taskId(),
                "task.execution.succeeded", success(assignment, "d".repeat(64), "manifest-different")).disposition())
                .isEqualTo("CONFLICT");
    }

    @Test
    void shouldTreatRepeatedSameAttemptResultAsDuplicateForPaymentSourceFact() {
        var assignment = taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "FUIOU_PAYMENT_SOURCE_FACT_TRANSFORM", "fuiou-payment-source-fact", "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference(
                        "ods-row://ods_fuiou_payment_push/975586a1d0254528ba6599fc8f9a873d",
                        "version-7691394d3d8c9c01804a3abe75d949bf")),
                List.of(), null));
        taskIds.add(assignment.taskId());
        var accepted = success(assignment, "c".repeat(64), "manifest-payment-fact");
        assertThat(taskExecutionService.acceptResult(
                "event-first-" + assignment.taskId(), "task.execution.succeeded", accepted).disposition())
                .isEqualTo("ACCEPTED");
        assertThat(taskExecutionService.acceptResult(
                "event-retry-" + assignment.taskId(), "task.execution.succeeded", accepted).disposition())
                .isEqualTo("DUPLICATE");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM task_instance WHERE task_id = ?",
                String.class, assignment.taskId())).isEqualTo("SUCCEEDED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_accepted_execution_result WHERE task_id = ?",
                Integer.class, assignment.taskId())).isEqualTo(1);
    }

    private TaskExecutionService.TaskAssignment createTask() {
        var assignment = taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", "orders-hourly", "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference("ingestion-record/record-001",
                        "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")),
                List.of(), null));
        taskIds.add(assignment.taskId());
        return assignment;
    }

    private static TaskExecutionResultPayload success(TaskExecutionService.TaskAssignment assignment,
                                                       String digest, String manifestRef) {
        return new TaskExecutionResultPayload(assignment.taskId(), assignment.attemptId(),
                assignment.fencingToken(), manifestRef, digest, null, null);
    }
}
