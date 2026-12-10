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

/**
 * <pre>
 * Accepted Execution Result 查询集成测试
 * 用途：验证 Task Control 仅向调用方返回身份和终态完全匹配的已接受结果。
 * 1. 覆盖成功、失败和身份字段不匹配场景。
 * 2. FAILED 是已接受事实，不代表下游具备发布资格。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest
class TaskAcceptedExecutionResultQueryServiceIntegrationTest {

    @Autowired
    private TaskExecutionService taskExecutionService;

    @Autowired
    private TaskAcceptedExecutionResultQueryService queryService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String taskId : taskIds) {
            jdbcTemplate.update("DELETE FROM task_execution_result_report WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_accepted_execution_result WHERE task_id = ?", taskId);
            // Task-owned rows must be removed before the referenced Task row.
            jdbcTemplate.update("DELETE FROM task_execution_request_outbox WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
    }

    /**
     * <pre>
     * 只返回身份完全匹配的成功凭证
     * 用途：验证通过正式结果接收流程写入的成功结果，必须按完整执行身份匹配后查询。
     * </pre>
     */
    @Test
    void shouldReturnOnlyAcceptedResultWithExactExecutionIdentity() {
        TaskExecutionService.TaskAssignment assignment = createTask();
        String eventId = "accepted-event-" + assignment.taskId();
        String digest = "a".repeat(64);
        String manifestRef = "manifest://accepted/" + assignment.taskId();

        TaskExecutionService.ResultDecision decision = taskExecutionService.acceptResult(
                eventId,
                "task.execution.succeeded",
                new TaskExecutionResultPayload(
                        assignment.taskId(), assignment.attemptId(), assignment.fencingToken(),
                        manifestRef, digest, null, null));

        assertThat(decision.disposition()).isEqualTo("ACCEPTED");

        var result = queryService.findAccepted(
                assignment.taskId(), assignment.attemptId(), assignment.fencingToken(), eventId);

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().outcome()).isEqualTo("SUCCEEDED");
        assertThat(result.orElseThrow().outputManifestRef()).isEqualTo(manifestRef);
        assertThat(result.orElseThrow().resultDigest()).isEqualTo(digest);

        assertThat(queryService.findAccepted(
                assignment.taskId(), assignment.attemptId(), assignment.fencingToken(), "different-event"))
                .isEmpty();
        assertThat(queryService.findAccepted(
                assignment.taskId(), assignment.attemptId(), assignment.fencingToken() + 1, eventId))
                .isEmpty();
    }

    /**
     * <pre>
     * 失败结果仍保持其真实结果语义
     * 用途：验证已接受的 FAILED 结果保留失败分类和安全错误码。
     * </pre>
     */
    @Test
    void shouldReturnAcceptedFailureWithoutChangingItsOutcome() {
        TaskExecutionService.TaskAssignment assignment = createTask();
        String eventId = "failed-event-" + assignment.taskId();

        TaskExecutionService.ResultDecision decision = taskExecutionService.acceptResult(
                eventId,
                "task.execution.failed",
                new TaskExecutionResultPayload(
                        assignment.taskId(), assignment.attemptId(), assignment.fencingToken(),
                        null, null, "EXECUTION_ERROR", "SMOKE_TEST_FAILURE"));

        assertThat(decision.disposition()).isEqualTo("ACCEPTED");

        var result = queryService.findAccepted(
                assignment.taskId(), assignment.attemptId(), assignment.fencingToken(), eventId);

        assertThat(result).isPresent();
        assertThat(result.orElseThrow().outcome()).isEqualTo("FAILED");
        assertThat(result.orElseThrow().failureCategory()).isEqualTo("EXECUTION_ERROR");
        assertThat(result.orElseThrow().safeErrorCode()).isEqualTo("SMOKE_TEST_FAILURE");
    }

    /**
     * <pre>
     * 创建查询测试用 Task 与 Attempt
     * 用途：提供固定 Pipeline 和输入版本，满足 Task 创建契约并生成执行请求 Outbox。
     * </pre>
     */
    private TaskExecutionService.TaskAssignment createTask() {
        var command = new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION",
                "accepted-result-query-test",
                "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference(
                        "input://accepted-result-query-test", "v1")),
                List.of(),
                "accepted-result-query-test");
        TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask(command);
        taskIds.add(assignment.taskId());
        return assignment;
    }
}
