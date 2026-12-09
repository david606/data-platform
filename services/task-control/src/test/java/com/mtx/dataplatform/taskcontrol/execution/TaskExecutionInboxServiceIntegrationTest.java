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

/**
 * <pre>
 * Task Execution Inbox 集成测试
 * 用途：验证事件幂等登记与 Task 状态判定在同一数据库事务中的行为。
 * 1. 相同 Event ID 和消息摘要按重复事件处理。
 * 2. 相同 Event ID 不同摘要按冲突处理。
 * 3. Kafka Claim 完成与业务判定失败时验证事务回滚边界。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest
class TaskExecutionInboxServiceIntegrationTest {

    @Autowired
    private TaskExecutionService taskExecutionService;

    @Autowired
    private TaskExecutionInboxService inboxService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TaskExecutionConsumerRetryService retryService;

    private final List<String> taskIds = new ArrayList<>();
    private final List<String> eventIds = new ArrayList<>();
    private final List<TaskExecutionConsumerRetryService.RecordIdentity> retryIdentities = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (var identity : retryIdentities) {
            jdbcTemplate.update("""
                    DELETE FROM task_execution_consumer_retry
                    WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                      AND source_partition = ? AND source_offset = ?
                    """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                    identity.sourcePartition(), identity.sourceOffset());
        }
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

    /**


     * <pre>


     * 验证 Inbox 与 Task 判定原子提交并支持重复投递


     * 用途：确认同一事件重投不会重复应用 Task 状态变更。


     * </pre>


     */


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

    /**


     * <pre>


     * 验证 Retry Claim 与 Inbox 原子完成并隔离旧消费者


     * 用途：确认业务事务内校验 Claim Token，接管后的旧消费者不能提交副作用。


     * </pre>


     */


    @Test
    void shouldCommitRetryClaimWithInboxAndFenceStaleConsumer() {
        TaskExecutionService.TaskAssignment assignment = createTask();
        String eventId = eventId("claimed");
        String suffix = java.util.UUID.randomUUID().toString();
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.task-execution-succeeded", "cluster-" + suffix, "topic-" + suffix,
                "dp.task.execution-succeeded.v1", 0, 44L, eventId);
        retryIdentities.add(identity);

        var firstClaim = retryService.claim(identity, "consumer-a", java.time.Duration.ofMinutes(1), 5);
        jdbcTemplate.update("""
                UPDATE task_execution_consumer_retry
                SET lease_expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                identity.sourcePartition(), identity.sourceOffset());
        var takeover = retryService.claim(identity, "consumer-b", java.time.Duration.ofMinutes(1), 5);

        assertThatThrownBy(() -> inboxService.processClaimed(
                eventId, "task.execution.succeeded", 1, identity.sourceTopic(), 0, 44L,
                assignment.taskId(), digest('f'), success(assignment), identity, firstClaim.claimToken()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("RETRY_CLAIM_TOKEN_STALE");

        TaskExecutionService.ResultDecision accepted = inboxService.processClaimed(
                eventId, "task.execution.succeeded", 1, identity.sourceTopic(), 0, 44L,
                assignment.taskId(), digest('f'), success(assignment), identity, takeover.claimToken());

        assertThat(accepted.disposition()).isEqualTo("ACCEPTED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT processing_status FROM task_execution_consumer_retry WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ? AND source_partition = ? AND source_offset = ?",
                String.class, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                identity.sourcePartition(), identity.sourceOffset())).isEqualTo("PROCESSED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_accepted_execution_result WHERE task_id = ?",
                Integer.class, assignment.taskId())).isEqualTo(1);
    }

    /**


     * <pre>


     * 验证相同 Event ID 不同消息内容产生冲突


     * 用途：确认消息摘要不同不能被当作正常重复事件。


     * </pre>


     */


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

    /**


     * <pre>


     * 验证 Task 结果校验失败时 Inbox 一并回滚


     * 用途：确认业务判定异常不会留下已接受的 Inbox 记录。


     * </pre>


     */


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

    /**
     * <pre>
     * 创建 Inbox 测试 Task
     * 用途：通过 Task Control 服务生成当前有效 Attempt，供 Inbox 业务处理测试使用。
     * </pre>
     */
    private TaskExecutionService.TaskAssignment createTask() {
        TaskExecutionService.TaskAssignment assignment =
                taskExecutionService.createTask("PIPELINE_EXECUTION");
        taskIds.add(assignment.taskId());
        return assignment;
    }

    /**
     * <pre>
     * 生成测试 Event ID
     * 用途：为每个 Inbox 测试事件生成可区分的 UUID 格式标识。
     * </pre>
     */
    private String eventId(String suffix) {
        String value = "inbox-" + suffix + "-" + java.util.UUID.randomUUID().toString().replace("-", "");
        eventIds.add(value);
        return value;
    }

    /**
     * <pre>
     * 构造成功执行结果 Payload
     * 用途：根据 Task Assignment 构造身份匹配且包含 Manifest 引用与摘要的成功结果。
     * </pre>
     */
    private static TaskExecutionResultPayload success(TaskExecutionService.TaskAssignment assignment) {
        return new TaskExecutionResultPayload(
                assignment.taskId(), assignment.attemptId(), assignment.fencingToken(),
                "manifest://" + assignment.taskId(), digest('e'), null, null);
    }

    /**
     * <pre>
     * 生成测试 SHA-256 格式摘要
     * 用途：生成固定长度十六进制测试值，避免测试依赖真实业务数据摘要。
     * </pre>
     */
    private static String digest(char value) {
        return String.valueOf(value).repeat(64);
    }
}
