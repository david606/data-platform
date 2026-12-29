package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.OdsTaobaoRefundFoodQueryRow;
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

class TaobaoShangouRefundFoodQueryExecutorTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-00000000000b/raw-payload";
    private static final String INPUT_VERSION = "d".repeat(64);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-12-29T08:00:00Z");
    private static final String RESPONSE =
            "{\"goodsList\":[{\"uniqueId\":\"synthetic-sku-1\",\"refundedUnit\":1}]}";

    @Test
    void shouldCallQueryRefundFoodInfosAndPersistSnapshot() throws Exception {
        TaobaoOrderQueryClient client = mock(TaobaoOrderQueryClient.class);
        when(client.queryRefundFoodInfos("8097180360010136914"))
                .thenReturn(new TaobaoOrderQueryClient.QueryResponse(200, RESPONSE));
        TaobaoShangouRefundFoodQueryExecutor executor = new TaobaoShangouRefundFoodQueryExecutor(
                MAPPER, client, Clock.fixed(NOW, ZoneOffset.UTC));

        for (String type : new String[] {"23", "25", "33", "35", "37", "39"}) {
            WorkerExecutionResult result = executor.execute(context(payload(type)));
            assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
            JsonNode row = MAPPER.readTree(result.outputContent()).path("rows").get(0);
            assertThat(MAPPER.readTree(result.outputContent()).path("output_type").asText())
                    .isEqualTo(OdsTaobaoRefundFoodQueryRow.OUTPUT_TYPE);
            assertThat(row.path("order_id").asText()).isEqualTo("8097180360010136914");
            assertThat(row.path("trigger_notify_type").asText()).isEqualTo(type);
            assertThat(row.path("query_action").asText()).isEqualTo("queryRefundFoodInfos");
            assertThat(row.path("query_result_seq").asText()).isEqualTo("1");
            assertThat(row.path("goods_list_json").asText()).contains("synthetic-sku-1");
            assertThat(row.path("result_summary").asText())
                    .isEqualTo("httpStatus=200;goodsListPresent=true;goodsListSize=1");
            assertThat(row.path("query_response_sha256").asText()).isEqualTo(sha256(RESPONSE));
            assertThat(row.has("refundedMoney")).isFalse();
        }
    }

    @Test
    void shouldRejectUnsupportedTriggerType() {
        TaobaoOrderQueryClient client = mock(TaobaoOrderQueryClient.class);
        TaobaoShangouRefundFoodQueryExecutor executor = new TaobaoShangouRefundFoodQueryExecutor(
                MAPPER, client, Clock.fixed(NOW, ZoneOffset.UTC));
        WorkerExecutionResult result = executor.execute(context(payload("12")));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("TAOBAO_REFUND_FOOD_QUERY_TRIGGER_TYPE_UNSUPPORTED");
    }

    @Test
    void shouldFailWithoutChangingTaskTypeSoRetryCanProceed() {
        TaobaoOrderQueryClient client = mock(TaobaoOrderQueryClient.class);
        when(client.queryRefundFoodInfos("8097180360010136914"))
                .thenThrow(new TaobaoOrderQueryClient.TaobaoOrderQueryException(
                        "TAOBAO_ORDER_QUERY_HTTP_STATUS_500"));
        TaobaoShangouRefundFoodQueryExecutor executor = new TaobaoShangouRefundFoodQueryExecutor(
                MAPPER, client, Clock.systemUTC());
        WorkerExecutionResult result = executor.execute(context(payload("39")));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("TAOBAO_ORDER_QUERY_HTTP_STATUS_500");
        assertThat(executor.taskType()).isEqualTo("TAOBAO_SHANGOU_REFUND_FOOD_QUERY");
        assertThat(executor.taskType()).isNotEqualTo(TaobaoShangouOrderDetailQueryExecutor.TASK_TYPE);
    }

    private static byte[] payload(String notifyType) {
        return """
                {
                  "queryAction":"queryRefundFoodInfos",
                  "notifyType":"%s",
                  "sourceEventId":"8097180360010136914:%s:2000",
                  "order_id":"8097180360010136914",
                  "orderAnchorSourceEventId":"8097180360010136914:217:1000",
                  "fields":{"appId":"10001","requestId":"third-%s","timestamp":"2000"}
                }
                """.formatted(notifyType, notifyType, notifyType).getBytes(StandardCharsets.UTF_8);
    }

    private static WorkerExecutionContext context(byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-29T00:00:00Z"),
                "task-refund-1", "attempt-1", 1, TaobaoShangouRefundFoodQueryExecutor.TASK_TYPE,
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
