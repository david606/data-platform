package com.mtx.dataplatform.taskcontrol.execution;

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
class TaskExecutionInboxServiceIntegrationTest {

    @Autowired
    private TaskExecutionService taskExecutionService;

    @Autowired
    private TaskExecutionInboxService inboxService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> taskIds = new ArrayList<>();
    private final List<String> eventIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String eventId : eventIds) {
            jdbcTemplate.update("DELETE FROM task_execution_inbox WHERE event_id = ?", eventId);
        }
        for (String taskId : taskIds) {
            jdbcTemplate.update("DELETE FROM task_execution_result_report WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_accepted_execution_result WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
    }

    @Test
    void shouldCommitInboxAndTaskDecisionTogetherAndDeduplicateRedelivery() {
        TaskExecutionService.TaskAssignment assignment = createTask();
        String eventId = eventId("accepted");
        TaskExecutionResultPayload payload = success(assignment);

        TaskExecutionService.ResultDecision first = inboxService.process(
                eventId, "task.execution.succeeded", 1,
                "dp.task.execution-succeeded.v1", 0, 12,
                assignment.taskId(), digest('a'), payload);

        TaskExecutionService.ResultDecision duplicate = inboxService.process(
                eventId, "task.execution.succeeded", 1,
                "dp.task.execution-succeeded.v1", 0, 12,
                assignment.taskId(), digest('a'), payload);

        assertThat(first.disposition()).isEqualTo("ACCEPTED");
        assertThat(duplicate.disposition()).isEqualTo("DUPLICATE");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_execution_inbox WHERE event_id = ?",
                Integer.class, eventId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_accepted_execution_result WHERE task_id = ?",
                Integer.class, assignment.taskId())).isEqualTo(1);
    }

    @Test
    void shouldRejectSameEventIdWithDifferentMessageBytes() {
        TaskExecutionService.TaskAssignment assignment = createTask();
        String eventId = eventId("conflict");
        TaskExecutionResultPayload payload = success(assignment);

        inboxService.process(eventId, "task.execution.succeeded", 1,
                "dp.task.execution-succeeded.v1", 0, 20,
                assignment.taskId(), digest('b'), payload);

        assertThatThrownBy(() -> inboxService.process(
                eventId, "task.execution.succeeded", 1,
                "dp.task.execution-succeeded.v1", 0, 21,
                assignment.taskId(), digest('c'), payload))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EVENT_ID_PAYLOAD_CONFLICT");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT source_offset FROM task_execution_inbox WHERE event_id = ?",
                Long.class, eventId)).isEqualTo(20L);
    }

    @Test
    void shouldRollbackInboxWhenTaskResultValidationFails() {
        TaskExecutionService.TaskAssignment assignment = createTask();
        String eventId = eventId("rollback");
        TaskExecutionResultPayload invalidFailure = new TaskExecutionResultPayload(
                assignment.taskId(), assignment.attemptId(), assignment.fencingToken(),
                null, null, null, null);

        assertThatThrownBy(() -> inboxService.process(
                eventId, "task.execution.failed", 1,
                "dp.task.execution-failed.v1", 0, 30,
                assignment.taskId(), digest('d'), invalidFailure))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_execution_inbox WHERE event_id = ?",
                Integer.class, eventId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM task_instance WHERE task_id = ?",
                String.class, assignment.taskId())).isEqualTo("RUNNING");
    }

    private TaskExecutionService.TaskAssignment createTask() {
        TaskExecutionService.TaskAssignment assignment =
                taskExecutionService.createTask("PIPELINE_EXECUTION");
        taskIds.add(assignment.taskId());
        return assignment;
    }

    private String eventId(String suffix) {
        String value = "inbox-" + suffix + "-" + java.util.UUID.randomUUID().toString().replace("-", "");
        eventIds.add(value);
        return value;
    }

    private static TaskExecutionResultPayload success(TaskExecutionService.TaskAssignment assignment) {
        return new TaskExecutionResultPayload(
                assignment.taskId(), assignment.attemptId(), assignment.fencingToken(),
                "manifest://" + assignment.taskId(), digest('e'), null, null);
    }

    private static String digest(char value) {
        return String.valueOf(value).repeat(64);
    }
}
