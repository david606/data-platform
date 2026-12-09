package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.TaskExecutionResultPayload;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <pre>
 * Task Execution 状态服务集成测试
 * 用途：验证 Task 创建、Attempt 分配、Fencing Token 和执行结果接受规则。
 * 1. 迟到 Attempt 不得覆盖当前 Attempt 的状态。
 * 2. 完全相同的终态重复结果幂等处理，不同结果冲突拒绝。
 * 3. Task、Attempt 和 Accepted Result 的变更在本地事务中保持一致。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest
class TaskExecutionServiceIntegrationTest {

    @Autowired
    private TaskExecutionService taskExecutionService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String taskId : taskIds) {
            jdbcTemplate.update("DELETE FROM task_execution_result_report WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_accepted_execution_result WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
    }

    /**


     * <pre>


     * 验证新 Attempt 的 Fencing Token 使旧 Attempt 失效


     * 用途：确认旧尝试迟到结果不能推进 Task，只有当前 Attempt 的结果可以被接受。


     * </pre>


     */


    @Test
    void shouldFenceOldAttemptAndAcceptOnlyCurrentAttemptResult() {
        TaskExecutionService.TaskAssignment first = createTask();
        TaskExecutionService.TaskAssignment second =
                taskExecutionService.allocateNextAttempt(first.taskId());

        assertThat(first.fencingToken()).isEqualTo(1L);
        assertThat(second.fencingToken()).isEqualTo(2L);
        assertThat(second.attemptId()).isNotEqualTo(first.attemptId());

        TaskExecutionService.ResultDecision stale = taskExecutionService.acceptResult(
                "event-stale-" + first.taskId(),
                "task.execution.succeeded",
                success(first, "a".repeat(64), "manifest-old"));
        assertThat(stale.disposition()).isEqualTo("STALE_ATTEMPT");

        TaskExecutionService.ResultDecision accepted = taskExecutionService.acceptResult(
                "event-current-" + first.taskId(),
                "task.execution.succeeded",
                success(second, "b".repeat(64), "manifest-current"));
        assertThat(accepted.disposition()).isEqualTo("ACCEPTED");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM task_instance WHERE task_id = ?",
                String.class, first.taskId())).isEqualTo("SUCCEEDED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT result_digest FROM task_accepted_execution_result WHERE task_id = ?",
                String.class, first.taskId())).isEqualTo("b".repeat(64));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT disposition FROM task_execution_result_report WHERE event_id = ?",
                String.class, "event-stale-" + first.taskId())).isEqualTo("STALE_ATTEMPT");
    }

    /**


     * <pre>


     * 验证重复事件幂等且冲突结果被拒绝


     * 用途：确认相同 Event ID 的相同结果返回重复判定，不同结果不能覆盖已接受事实。


     * </pre>


     */


    @Test
    void shouldTreatSameEventAsDuplicateAndRejectConflictingResultForAcceptedAttempt() {
        TaskExecutionService.TaskAssignment assignment = createTask();
        String eventId = "event-accepted-" + assignment.taskId();
        TaskExecutionResultPayload original = success(assignment, "c".repeat(64), "manifest-original");

        assertThat(taskExecutionService.acceptResult(
                eventId, "task.execution.succeeded", original).disposition()).isEqualTo("ACCEPTED");
        assertThat(taskExecutionService.acceptResult(
                eventId, "task.execution.succeeded", original).disposition()).isEqualTo("DUPLICATE");

        TaskExecutionService.ResultDecision conflict = taskExecutionService.acceptResult(
                "event-conflict-" + assignment.taskId(),
                "task.execution.succeeded",
                success(assignment, "d".repeat(64), "manifest-different"));
        assertThat(conflict.disposition()).isEqualTo("CONFLICT");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT result_digest FROM task_accepted_execution_result WHERE task_id = ?",
                String.class, assignment.taskId())).isEqualTo("c".repeat(64));
    }

    /**


     * <pre>


     * 验证连续分配 Attempt 时 Fencing Token 单调递增


     * 用途：确认每次分配新 Attempt 都增加 Token，并保持 Task 当前 Attempt 指向最新尝试。


     * </pre>


     */


    @Test
    void shouldAllocateMonotonicallyIncreasingFencingTokens() {
        TaskExecutionService.TaskAssignment first = createTask();
        TaskExecutionService.TaskAssignment second =
                taskExecutionService.allocateNextAttempt(first.taskId());
        TaskExecutionService.TaskAssignment third =
                taskExecutionService.allocateNextAttempt(first.taskId());

        assertThat(List.of(first.fencingToken(), second.fencingToken(), third.fencingToken()))
                .containsExactly(1L, 2L, 3L);
    }

    /**
     * <pre>
     * 创建 Task 状态测试数据
     * 用途：通过 Task Control 服务创建 Task 和首个 Attempt，供执行状态转换用例复用。
     * </pre>
     */
    private TaskExecutionService.TaskAssignment createTask() {
        TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask("PIPELINE_EXECUTION");
        taskIds.add(assignment.taskId());
        return assignment;
    }

    /**
     * <pre>
     * 构造成功执行结果 Payload
     * 用途：根据指定 Attempt 身份构造包含输出 Manifest 引用和摘要的成功结果。
     * </pre>
     */
    private static TaskExecutionResultPayload success(
            TaskExecutionService.TaskAssignment assignment,
            String digest,
            String manifestRef
    ) {
        return new TaskExecutionResultPayload(
                assignment.taskId(), assignment.attemptId(), assignment.fencingToken(),
                manifestRef, digest, null, null);
    }
}
