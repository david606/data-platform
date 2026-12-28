package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证淘宝 217 Executor 只接受 217，拒绝美团通知，且不推导订单状态。
 */
class TaobaoShangouOrderExecutorTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final TaobaoShangouOrderExecutor executor = new TaobaoShangouOrderExecutor(mapper);

    private static String payload217(boolean withShop) {
        String shopField = withShop ? ", \"shopId\": \"S2\"" : "";
        String messageJson = withShop
                ? "{\\\"id\\\":\\\"8097180360010136914\\\",\\\"shopId\\\":\\\"S2\\\"}"
                : "{\\\"id\\\":\\\"8097180360010136914\\\"}";
        return """
                {
                  "notifyType": "217",
                  "order_id": "8097180360010136914",
                  "fields": {
                    "type": "217",
                    "appId": "10001",
                    "timestamp": "1000",
                    "requestId": "third-217",
                    "message": "%s"
                  },
                  "structured": {
                    "message": {"id": "8097180360010136914"%s}
                  }
                }
                """.formatted(messageJson, shopField);
    }

    @Test
    void shouldUseDedicatedTaskType() {
        assertThat(executor.taskType()).isEqualTo("TAOBAO_SHANGOU_ORDER_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("MEITUAN_ORDER_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("MEITUAN_MEAL_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("MEITUAN_REFUND_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("MEITUAN_DELIVERY_OBSERVATION");
    }

    @Test
    void shouldEmitObservationWithVerifiedFieldsOnly() throws Exception {
        String payload = payload217(true);
        WorkerExecutionResult result = execute("application/json; charset=utf-8", payload);

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = mapper.readTree(result.outputContent());
        JsonNode row = output.path("rows").get(0);

        assertThat(output.path("output_type").asText()).isEqualTo(OdsTaobaoShangouOrderRow.OUTPUT_TYPE);
        assertThat(output.path("rows")).hasSize(1);
        assertThat(row.path("callback_type").asText()).isEqualTo("217");
        assertThat(row.path("order_id").asText()).isEqualTo("8097180360010136914");
        assertThat(row.path("source_app_id").asText()).isEqualTo("10001");
        assertThat(row.path("shop_id").asText()).isEqualTo("S2");
        assertThat(row.path("request_id").asText()).isEqualTo("third-217");
        assertThat(row.path("source_event_at").asText()).isEqualTo("1970-01-01T00:16:40Z");
        assertThat(row.has("order_status")).isFalse();
        assertThat(row.path("raw_payload_sha256").asText())
                .isEqualTo(sha256(payload.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void shouldKeepMissingShopIdAsNull() throws Exception {
        JsonNode row = mapper.readTree(execute("application/json", payload217(false))
                .outputContent()).path("rows").get(0);
        assertThat(row.path("shop_id").isNull()).isTrue();
    }

    @Test
    void shouldRejectMeituanCallbackTypes() {
        assertFailure("""
                {"notifyType":"441","order_id":"9000000000000000001",
                 "fields":{"appId":"10001","requestId":"x","timestamp":"1"},
                 "structured":{"message":{"id":"9000000000000000001"}}}
                """, "TAOBAO_SHANGOU_ORDER_CALLBACK_TYPE_UNSUPPORTED_441");
        assertFailure("""
                {"notifyType":"12","order_id":"8097180360010136914",
                 "fields":{"appId":"10001","requestId":"x","timestamp":"1"},
                 "structured":{"message":{"id":"8097180360010136914"}}}
                """, "TAOBAO_SHANGOU_ORDER_CALLBACK_TYPE_UNSUPPORTED_12");
    }

    @Test
    void shouldRejectMissingOrderId() {
        assertFailure("""
                {"notifyType":"217",
                 "fields":{"appId":"10001","requestId":"third-217","timestamp":"1000"},
                 "structured":{"message":{"id":"8097180360010136914"}}}
                """, "TAOBAO_SHANGOU_ORDER_ORDER_ID_INVALID");
    }

    @Test
    void shouldRejectOrderIdMismatchAgainstMessageId() {
        assertFailure("""
                {"notifyType":"217","order_id":"other-order",
                 "fields":{"appId":"10001","requestId":"third-217","timestamp":"1000"},
                 "structured":{"message":{"id":"8097180360010136914"}}}
                """, "TAOBAO_SHANGOU_ORDER_ORDER_ID_MISMATCH");
    }

    @Test
    void shouldRejectAnotherTaskTypeAndMissingContextAsProgrammingErrors() {
        ExecutionSnapshot wrongType = new ExecutionSnapshot(1, "event-1",
                Instant.parse("2026-12-28T00:00:00Z"), "task-1", "attempt-1", 1,
                "MEITUAN_ORDER_OBSERVATION", "pipeline-1", "v1", List.of(), List.of());

        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("TAOBAO_SHANGOU_ORDER_EXECUTOR_TASK_TYPE_MISMATCH");
        assertThatThrownBy(() -> executor.execute(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("EXECUTION_SNAPSHOT_REQUIRED");
    }

    private void assertFailure(String json, String code) {
        assertThat(execute("application/json", json))
                .isEqualTo(WorkerExecutionResult.failed("INPUT_VALIDATION", code));
    }

    private WorkerExecutionResult execute(String contentType, String json) {
        return executor.execute(new WorkerExecutionContext(
                snapshot(), List.of(input(contentType, json))));
    }

    private static ResolvedExecutionInput input(String contentType, String json) {
        return new ResolvedExecutionInput(
                INPUT_REF, INPUT_VERSION, contentType, json.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static ExecutionSnapshot snapshot() {
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-28T00:00:00Z"),
                "task-1", "attempt-1", 1, TaobaoShangouOrderExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        INPUT_REF, INPUT_VERSION)), List.of());
    }
}
