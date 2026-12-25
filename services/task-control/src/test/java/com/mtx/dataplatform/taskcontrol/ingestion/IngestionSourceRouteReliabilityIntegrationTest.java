package com.mtx.dataplatform.taskcontrol.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import static org.mockito.Mockito.when;

/**
 * 来源路由（{@code sourceId → pipelineId / taskType}）的可靠性核验。
 *
 * <p><b>本类验证什么</b>：Task Control 消费 {@code ingestion.record.accepted} 后，按
 * {@code sourceId} 精确查路由配置。本类用<b>真实 MySQL</b>（隔离测试库
 * {@code task_control_test_db}）确认两类平台通用语义：</p>
 * <ol>
 *   <li><b>未配置路由</b>：事件确定性失败（{@code INGESTION_SOURCE_ROUTE_NOT_CONFIGURED}），
 *       不创建任务、不校验 Pipeline 版本、不留下任何 Inbox 半成功痕迹；</li>
 *   <li><b>已配置路由</b>：同一份消息只要补上路由就能走到任务创建，证明缺口在「路由配置」
 *       而不在 Ingestion 传输、Kafka 投递或消费机制。</li>
 * </ol>
 *
 * <p><b>为什么必须验证这一点</b>：Ingestion 的 ACK 发生在自己的事务提交之后，与 Task Control
 * 的路由无关。因此「Ingestion 已 ACK」不等于「事件已被处理」。如果 Task Control 在没有路由时
 * 悄悄确认 Offset 并丢弃事件，就构成静默丢失；本类正是要证明它没有这样做。</p>
 *
 * <p><b>与具体业务无关</b>：本类使用每次运行自建的通用 {@code sourceId}，不引用任何真实来源、
 * 不发送真实回调、不写共享 dev 业务库，只向隔离测试库写自建 Inbox 痕迹并在结束时清理。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "task-control.outbox.publisher.enabled=false")
class IngestionSourceRouteReliabilityIntegrationTest {

    /** 通用来源标识前缀：与任何真实来源无关，每次运行追加随机后缀避免相互干扰。 */
    private static final String GENERIC_SOURCE_PREFIX = "it-route-probe-";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transaction;

    @Test
    void eventWithoutRouteFailsDeterministicallyAndLeavesNoTask() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String sourceId = GENERIC_SOURCE_PREFIX + suffix.substring(0, 12);
        String eventId = UUID.randomUUID().toString();
        String recordId = UUID.randomUUID().toString();
        String sourceEventId = "route-absent-" + suffix;

        // 只配置另一条无关路由，刻意不配置本用例的 sourceId。
        IngestionSourceRoutes routes = new IngestionSourceRoutes();
        routes.setRoutes(Map.of(GENERIC_SOURCE_PREFIX + "other-" + suffix.substring(0, 8),
                new IngestionSourceRoutes.Route(UUID.randomUUID().toString(), "v1", "ROUTE_PROBE_OTHER")));

        PipelineVersionClient pipeline = mock(PipelineVersionClient.class);
        TaskExecutionService taskExecution = mock(TaskExecutionService.class);
        IngestionRecordAcceptedService service = new IngestionRecordAcceptedService(
                new ObjectMapper(), jdbc, transaction, taskExecution, pipeline, routes);

        String message = message(eventId, recordId, sourceId, sourceEventId,
                "corr-route-absent-" + suffix, "b".repeat(64));

        try {
            // ① 处置结果是确定性失败，错误码稳定可识别。
            assertThatThrownBy(() -> service.process(message.getBytes(StandardCharsets.UTF_8)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("INGESTION_SOURCE_ROUTE_NOT_CONFIGURED");

            // ② 失败发生在创建任务之前：不得伪造「事件已处理」。
            verify(taskExecution, never()).createTask(any());
            // ③ 也不应触发 Pipeline 版本校验：路由缺失是第一道拦截。
            verify(pipeline, never()).requirePublished(any(), any());

            // ④ 没有任何 Inbox 行被提交：说明整笔事务回滚，不存在「半成功」痕迹。
            assertThat(count("SELECT COUNT(*) FROM task_ingestion_event_inbox WHERE event_id = ?",
                    eventId)).isZero();
            assertThat(count("SELECT COUNT(*) FROM task_ingestion_event_inbox WHERE source_id = ?",
                    sourceId)).isZero();
        } finally {
            cleanup(eventId, recordId, sourceEventId);
        }
    }

    @Test
    void eventWithRouteStillReachesTaskCreationSoTheGapIsRouteNotTransport() {
        // 关键对照实验：同一形态的消息，只要补上路由就能创建任务。
        // 这证明缺口位于「路由配置」，而不是 Ingestion 传输、Kafka 投递或消费机制。
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String sourceId = GENERIC_SOURCE_PREFIX + suffix.substring(0, 12);
        String eventId = UUID.randomUUID().toString();
        String recordId = UUID.randomUUID().toString();
        String pipelineId = UUID.randomUUID().toString();
        String taskType = "ROUTE_PROBE_" + suffix.substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        String sourceEventId = "route-present-" + suffix;
        String expectedTaskId = "task-route-probe-" + suffix.substring(0, 8);

        IngestionSourceRoutes routes = new IngestionSourceRoutes();
        routes.setRoutes(Map.of(sourceId, new IngestionSourceRoutes.Route(pipelineId, "v1", taskType)));

        PipelineVersionClient pipeline = mock(PipelineVersionClient.class);
        TaskExecutionService taskExecution = mock(TaskExecutionService.class);
        when(taskExecution.createTask(any())).thenReturn(
                new TaskExecutionService.TaskAssignment(expectedTaskId, "attempt-1", 1L, "RUNNING", "req-1"));
        IngestionRecordAcceptedService service = new IngestionRecordAcceptedService(
                new ObjectMapper(), jdbc, transaction, taskExecution, pipeline, routes);

        String message = message(eventId, recordId, sourceId, sourceEventId,
                "corr-route-present-" + suffix, "c".repeat(64));

        try {
            IngestionRecordAcceptedService.ProcessResult result =
                    service.process(message.getBytes(StandardCharsets.UTF_8));

            assertThat(result.disposition()).isEqualTo("TASK_CREATED");
            assertThat(result.taskId()).isEqualTo(expectedTaskId);
            verify(pipeline).requirePublished(pipelineId, "v1");
            // Inbox 记录 disposition 已推进，证明「配置了路由就能走通」。
            assertThat(jdbc.queryForObject(
                    "SELECT disposition FROM task_ingestion_event_inbox WHERE event_id = ?",
                    String.class, eventId)).isEqualTo("TASK_CREATED");
        } finally {
            cleanup(eventId, recordId, sourceEventId);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** 构造一条最小合法的 {@code ingestion.record.accepted} 信封。 */
    private static String message(String eventId, String recordId, String sourceId,
            String sourceEventId, String correlationId, String payloadSha256) {
        return """
                {"eventId":"%s","eventType":"ingestion.record.accepted","schemaVersion":1,
                 "correlationId":"%s","payload":{
                 "ingestionRecordId":"%s","sourceId":"%s","sourceInstanceId":"poi-2000001",
                 "sourceEventId":"%s",
                 "payloadSha256":"%s",
                 "rawPayloadRef":"ingestion-record/%s/raw-payload"}}
                """.formatted(eventId, correlationId, recordId, sourceId, sourceEventId,
                payloadSha256, recordId);
    }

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
