package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoOrderQueryClient;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TaobaoShangouOrderDetailQueryExecutorTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000009/raw-payload";
    private static final String INPUT_VERSION = "b".repeat(64);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-12-29T06:00:00Z");

    @Test
    void shouldCallGetOrderAndPersistRawResponse() throws Exception {
        TaobaoOrderQueryClient client = mock(TaobaoOrderQueryClient.class);
        when(client.getOrder("8097180360010136914"))
                .thenReturn(new TaobaoOrderQueryClient.QueryResponse(200, "{\"id\":\"8097180360010136914\"}"));
        TaobaoShangouOrderDetailQueryExecutor executor = new TaobaoShangouOrderDetailQueryExecutor(
                MAPPER, client, Clock.fixed(NOW, ZoneOffset.UTC));

        WorkerExecutionResult result = executor.execute(context(payload()));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = MAPPER.readTree(result.outputContent()).path("rows").get(0);
        assertThat(MAPPER.readTree(result.outputContent()).path("output_type").asText())
                .isEqualTo(OdsTaobaoOrderDetailQueryRow.OUTPUT_TYPE);
        assertThat(row.path("order_id").asText()).isEqualTo("8097180360010136914");
        assertThat(row.path("trigger_source_event_id").asText()).isEqualTo("8097180360010136914:217:1000");
        assertThat(row.path("query_action").asText()).isEqualTo("getOrder");
        assertThat(row.path("queried_at").asText()).isEqualTo("2026-12-29T06:00:00Z");
        assertThat(row.path("query_response_json").asText()).contains("8097180360010136914");
        assertThat(row.path("query_response_sha256").asText())
                .isEqualTo(sha256("{\"id\":\"8097180360010136914\"}"));
        assertThat(row.has("totalPrice")).isFalse();
    }

    @Test
    void shouldFailWithoutAffectingObservationTaskType() {
        TaobaoOrderQueryClient client = mock(TaobaoOrderQueryClient.class);
        when(client.getOrder("8097180360010136914"))
                .thenThrow(new TaobaoOrderQueryClient.TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_HTTP_STATUS_500"));
        TaobaoShangouOrderDetailQueryExecutor executor = new TaobaoShangouOrderDetailQueryExecutor(
                MAPPER, client, Clock.systemUTC());
        WorkerExecutionResult result = executor.execute(context(payload()));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("TAOBAO_ORDER_QUERY_HTTP_STATUS_500");
        assertThat(executor.taskType()).isEqualTo("TAOBAO_SHANGOU_ORDER_DETAIL_QUERY");
        assertThat(executor.taskType()).isNotEqualTo(TaobaoShangouOrderExecutor.TASK_TYPE);
    }

    private static byte[] payload() {
        return """
                {
                  "queryAction":"getOrder",
                  "notifyType":"217",
                  "sourceEventId":"8097180360010136914:217:1000",
                  "order_id":"8097180360010136914",
                  "fields":{"appId":"10001","requestId":"third-217","timestamp":"1000"}
                }
                """.getBytes(StandardCharsets.UTF_8);
    }

    private static WorkerExecutionContext context(byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-29T00:00:00Z"),
                "task-query-1", "attempt-1", 1, TaobaoShangouOrderDetailQueryExecutor.TASK_TYPE,
                "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        return new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, "application/json", payload)));
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
