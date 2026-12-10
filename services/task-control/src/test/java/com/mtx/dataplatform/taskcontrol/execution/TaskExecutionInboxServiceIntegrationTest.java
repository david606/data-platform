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
            // Remove Task-owned execution records before deleting the parent Task.
            jdbcTemplate.update("DELETE FROM task_execution_request_outbox WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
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

    /**
     * <pre>
     * 创建 Inbox 测试 Task
     * 用途：提供固定 Pipeline 和输入版本，满足 Task 创建契约并生成执行请求 Outbox。
     * </pre>
     */
    private TaskExecutionService.TaskAssignment createTask() {
        var command = new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION",
                "task-inbox-test",
                "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference(
                        "input://task-inbox-test", "v1")),
                List.of(),
                "task-inbox-test");
        TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask(command);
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
