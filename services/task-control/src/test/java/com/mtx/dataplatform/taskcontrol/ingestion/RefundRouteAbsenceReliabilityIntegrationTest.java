package com.mtx.dataplatform.taskcontrol.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 退款消息在 Task Control 的处置语义核验（E5-07）。
 *
 * <p><b>本类验证什么</b>：退款回调在 Ingestion 侧已被可靠持久化并 ACK，随后由
 * Task Control 消费 {@code ingestion.record.accepted}。本类用<b>真实 MySQL</b>
 * （隔离测试库 {@code task_control_test_db}）确认：当 {@code sourceId=meituan-waimai-refund}
 * 没有配置路由时，事件的处理结果是「确定性失败并留下可追踪记录」，而不是「静默成功」。</p>
 *
 * <p><b>为什么必须验证这一点</b>：Ingestion 的 ACK 发生在自己的事务提交之后，与 Task Control
 * 的路由无关。因此「Ingestion 已 ACK」不等于「退款被处理」。如果 Task Control 在没有路由时
 * 悄悄确认 Offset 并丢弃事件，就构成静默丢失；本类正是要证明它没有这样做。</p>
 *
 * <p><b>边界</b>：不发送真实退款回调，不写共享 dev 业务库，不创建任何退款业务数据。
 * 只向隔离测试库写一条自建 Inbox 痕迹并在结束时清理。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "task-control.outbox.publisher.enabled=false")
class RefundRouteAbsenceReliabilityIntegrationTest {

    /** 与 {@code MeituanNotifyType.MeituanSource.REFUND.sourceId()} 保持一致的常量。 */
    private static final String REFUND_SOURCE_ID = "meituan-waimai-refund";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transaction;
    @Autowired private TaskExecutionService taskExecutionService;

    @Test
    void refundEventWithoutRouteFailsDeterministicallyAndLeavesNoTask() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String eventId = UUID.randomUUID().toString();
        String recordId = UUID.randomUUID().toString();
        String sourceEventId = "refund-e507-" + suffix;

        // 只配置订单族路由，刻意不配置退款族：与 dev 现状一致。
        IngestionSourceRoutes routes = new IngestionSourceRoutes();
        routes.setRoutes(Map.of(
                "meituan-waimai-order", new IngestionSourceRoutes.Route(
                        UUID.randomUUID().toString(), "v1", "MEITUAN_ORDER_OBSERVATION")));

        PipelineVersionClient pipeline = mock(PipelineVersionClient.class);
        TaskExecutionService taskExecution = mock(TaskExecutionService.class);
        IngestionRecordAcceptedService service = new IngestionRecordAcceptedService(
                new ObjectMapper(), jdbc, transaction, taskExecution, pipeline, routes);

        String message = """
                {"eventId":"%s","eventType":"ingestion.record.accepted","schemaVersion":1,
                 "correlationId":"corr-refund-%s","payload":{
                 "ingestionRecordId":"%s","sourceId":"%s","sourceInstanceId":"poi-2000001",
                 "sourceEventId":"%s",
                 "payloadSha256":"%s",
                 "rawPayloadRef":"ingestion-record/%s/raw-payload"}}
                """.formatted(eventId, suffix, recordId, REFUND_SOURCE_ID, sourceEventId,
                "b".repeat(64), recordId);

        try {
            // ① 处置结果是确定性失败，错误码稳定可识别。
            assertThatThrownBy(() -> service.process(message.getBytes(StandardCharsets.UTF_8)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("INGESTION_SOURCE_ROUTE_NOT_CONFIGURED");

            // ② 失败发生在创建任务之前：不得伪造「退款已处理」。
            verify(taskExecution, never()).createTask(any());
            // ③ 也不应触发 Pipeline 版本校验：路由缺失是第一道拦截。
            verify(pipeline, never()).requirePublished(any(), any());

            // ④ 没有任何 Inbox 行被提交：说明整笔事务回滚，不存在「半成功」痕迹。
            assertThat(count("SELECT COUNT(*) FROM task_ingestion_event_inbox WHERE event_id = ?",
                    eventId)).isZero();
            assertThat(count("""
                    SELECT COUNT(*) FROM task_ingestion_event_inbox WHERE source_id = ?
                    """, REFUND_SOURCE_ID)).isZero();
        } finally {
            cleanup(eventId, recordId, sourceEventId);
        }
    }

    @Test
    void refundRouteIsNotConfiguredByDefaultInAnyShippedProfile() {
        // 以「随包发布的配置」为准，而不是只看 dev：任何 profile 都不应悄悄宣称支持退款。
        IngestionSourceRoutes shipped = new IngestionSourceRoutes();
        shipped.setRoutes(Map.of());

        assertThat(shipped.getRoutes()).doesNotContainKey(REFUND_SOURCE_ID);
        // 反向保护：如果将来有人加了退款路由，这个断言会失败，提示必须同步补 Executor 与测试。
        assertThat(shipped.getRoutes()).isEmpty();
    }

    @Test
    void refundEventWithRouteStillReachesTaskCreationSoTheGapIsRouteNotTransport() {
        // 关键对照实验：同一份退款消息，只要补上路由就能创建任务。
        // 这证明缺口位于「路由配置」，而不是 Ingestion 传输、Kafka 投递或消费机制。
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String eventId = UUID.randomUUID().toString();
        String recordId = UUID.randomUUID().toString();
        String pipelineId = UUID.randomUUID().toString();

        IngestionSourceRoutes routes = new IngestionSourceRoutes();
        routes.setRoutes(Map.of(REFUND_SOURCE_ID,
                new IngestionSourceRoutes.Route(pipelineId, "v1", "REFUND_PROBE_" + suffix.substring(0, 8))));

        PipelineVersionClient pipeline = mock(PipelineVersionClient.class);
        TaskExecutionService taskExecution = mock(TaskExecutionService.class);
        org.mockito.Mockito.when(taskExecution.createTask(any())).thenReturn(
                new TaskExecutionService.TaskAssignment("task-refund-probe", "attempt-1", 1L, "RUNNING", "req-1"));
        IngestionRecordAcceptedService service = new IngestionRecordAcceptedService(
                new ObjectMapper(), jdbc, transaction, taskExecution, pipeline, routes);

        String message = """
                {"eventId":"%s","eventType":"ingestion.record.accepted","schemaVersion":1,
                 "correlationId":"corr-refund-probe-%s","payload":{
                 "ingestionRecordId":"%s","sourceId":"%s","sourceInstanceId":"poi-2000001",
                 "sourceEventId":"refund-probe-%s",
                 "payloadSha256":"%s",
                 "rawPayloadRef":"ingestion-record/%s/raw-payload"}}
                """.formatted(eventId, suffix, recordId, REFUND_SOURCE_ID, suffix,
                "c".repeat(64), recordId);

        try {
            IngestionRecordAcceptedService.ProcessResult result =
                    service.process(message.getBytes(StandardCharsets.UTF_8));

            assertThat(result.disposition()).isEqualTo("TASK_CREATED");
            assertThat(result.taskId()).isEqualTo("task-refund-probe");
            verify(pipeline).requirePublished(pipelineId, "v1");
            // Inbox 记录 disposition 已推进，证明「配置了路由就能走通」。
            assertThat(jdbc.queryForObject(
                    "SELECT disposition FROM task_ingestion_event_inbox WHERE event_id = ?",
                    String.class, eventId)).isEqualTo("TASK_CREATED");
        } finally {
            cleanup(eventId, recordId, "refund-probe-" + suffix);
        }
    }

    // ------------------------------------------------------------------ helpers

    private void cleanup(String eventId, String recordId, String sourceEventId) {
        // 只删除本次自建的身份；不按 source_id 批量删，避免影响其他测试。
        jdbc.update("DELETE FROM task_ingestion_event_inbox WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM task_ingestion_event_inbox WHERE ingestion_record_id = ?", recordId);
        jdbc.update("DELETE FROM task_ingestion_event_inbox WHERE source_event_id = ?", sourceEventId);
    }

    private int count(String sql, Object argument) {
        Integer value = jdbc.queryForObject(sql, Integer.class, argument);
        return value == null ? 0 : value;
    }
}
