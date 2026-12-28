package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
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
 * 验证美团出餐 Executor 分别接受 855 / 969，拒绝订单、配送和退款通知。
 */
class MeituanMealExecutorTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final MeituanMealExecutor executor = new MeituanMealExecutor(mapper);

    private static String assessmentPayload(String foodDone, String onTime, String reasonJson, String updateTime) {
        return """
                {
                  "notifyType": "855",
                  "order_id": "9000000000000000007",
                  "fields": {
                    "order_id": "9000000000000000007",
                    "app_id": "10001",
                    "app_poi_code": "2000007",
                    "food_done_status": "%s",
                    "on_time_status": "%s",
                    "not_on_time_reason_type": %s,
                    "update_time": "%s",
                    "timestamp": "1796539412"
                  },
                  "structured": {}
                }
                """.formatted(foodDone, onTime, reasonJson, updateTime);
    }

    private static String donePayload() {
        return """
                {
                  "notifyType": "969",
                  "order_id": "9000000000000011",
                  "fields": {
                    "order_id": "9000000000000011",
                    "app_id": "10001",
                    "app_poi_code": "2000009",
                    "source": "0",
                    "wm_order_id_view": "900000000000000009",
                    "timestamp": "1796539408"
                  },
                  "structured": {}
                }
                """;
    }

    @Test
    void shouldUseDedicatedTaskType() {
        assertThat(executor.taskType()).isEqualTo("MEITUAN_MEAL_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("MEITUAN_ORDER_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("MEITUAN_DELIVERY_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("MEITUAN_REFUND_OBSERVATION");
    }

    @Test
    void shouldEmitAssessmentObservationWithOriginalStatuses() throws Exception {
        String payload = assessmentPayload("1", "2", "\"\"", "1796539411");
        WorkerExecutionResult result = execute("application/json; charset=utf-8", payload);

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = mapper.readTree(result.outputContent());
        JsonNode row = output.path("rows").get(0);

        assertThat(output.path("output_type").asText()).isEqualTo(OdsMeituanMealRow.OUTPUT_TYPE);
        assertThat(output.path("rows")).hasSize(1);
        assertThat(row.path("callback_type").asText()).isEqualTo("855");
        assertThat(row.path("order_id").asText()).isEqualTo("9000000000000000007");
        assertThat(row.path("food_done_status").asText()).isEqualTo("1");
        assertThat(row.path("on_time_status").asText()).isEqualTo("2");
        assertThat(row.path("not_on_time_reason_type").isNull()).isTrue();
        assertThat(row.path("meal_updated_at").asText()).isEqualTo("2026-12-06T06:43:31Z");
        assertThat(row.path("source_event_at").asText()).isEqualTo("2026-12-06T06:43:32Z");
        assertThat(row.path("raw_source").isNull()).isTrue();
        assertThat(row.path("wm_order_id_view").isNull()).isTrue();
        assertThat(row.has("fulfillment_status")).isFalse();
        assertThat(row.path("raw_payload_sha256").asText())
                .isEqualTo(sha256(payload.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void shouldKeepLateAssessmentReasonWithoutMappingToReady() throws Exception {
        JsonNode row = mapper.readTree(execute("application/json",
                assessmentPayload("3", "2", "\"1\"", "1796539343")).outputContent()).path("rows").get(0);

        assertThat(row.path("callback_type").asText()).isEqualTo("855");
        assertThat(row.path("food_done_status").asText()).isEqualTo("3");
        assertThat(row.path("on_time_status").asText()).isEqualTo("2");
        assertThat(row.path("not_on_time_reason_type").asText()).isEqualTo("1");
        assertThat(row.path("food_done_status").asText()).isNotEqualTo("READY");
    }

    @Test
    void shouldEmitDoneObservationWithConfirmedSourceFieldsOnly() throws Exception {
        JsonNode row = mapper.readTree(execute("application/json", donePayload())
                .outputContent()).path("rows").get(0);

        assertThat(row.path("callback_type").asText()).isEqualTo("969");
        assertThat(row.path("order_id").asText()).isEqualTo("9000000000000011");
        assertThat(row.path("raw_source").asText()).isEqualTo("0");
        assertThat(row.path("raw_source").asText()).isNotEqualTo("MERCHANT");
        assertThat(row.path("wm_order_id_view").asText()).isEqualTo("900000000000000009");
        assertThat(row.path("food_done_status").isNull()).isTrue();
        assertThat(row.path("on_time_status").isNull()).isTrue();
        assertThat(row.path("meal_updated_at").isNull()).isTrue();
        assertThat(row.path("source_event_at").asText()).isEqualTo("2026-12-06T06:43:28Z");
        assertThat(row.has("meal_done_at")).isFalse();
    }

    @Test
    void shouldRejectOrderDeliveryAndRefundCallbackTypes() {
        assertFailure("""
                {"notifyType":"441","order_id":"9000000000000000001",
                 "fields":{"app_id":"10001","app_poi_code":"2000001","status":"2","payType":"2",
                           "total":"1.00","originalPrice":"1.00","shippingFee":"0.00",
                           "ctime":"1","timestamp":"1"},"structured":{}}
                """, "MEITUAN_MEAL_CALLBACK_TYPE_UNSUPPORTED_441");
        assertFailure("""
                {"notifyType":"440","order_id":"9000000000000000006",
                 "fields":{"app_id":"10001","app_poi_code":"2000005","logistics_status":"20",
                           "time":"1","timestamp":"1"},"structured":{}}
                """, "MEITUAN_MEAL_CALLBACK_TYPE_UNSUPPORTED_440");
        assertFailure("""
                {"notifyType":"refund","refund_id":"80000000001",
                 "fields":{"order_id":"9000000000000000012","app_id":"10001","app_poi_code":"2000011",
                           "notify_type":"part","res_type":"2","money":"7.17","ctime":"1","timestamp":"1"}}
                """, "MEITUAN_MEAL_CALLBACK_TYPE_UNSUPPORTED_REFUND");
    }

    @Test
    void shouldRejectMissingAssessmentStatus() {
        assertFailure("""
                {"notifyType":"855","order_id":"9000000000000000007",
                 "fields":{"app_id":"10001","app_poi_code":"2000007","on_time_status":"2",
                           "timestamp":"1"}}
                """, "MEITUAN_MEAL_FOOD_DONE_STATUS_INVALID");
    }

    @Test
    void shouldRejectMissingDoneSource() {
        assertFailure("""
                {"notifyType":"969","order_id":"9000000000000011",
                 "fields":{"app_id":"10001","app_poi_code":"2000009",
                           "wm_order_id_view":"900000000000000009","timestamp":"1"}}
                """, "MEITUAN_MEAL_SOURCE_INVALID");
    }

    @Test
    void shouldRejectAnotherTaskTypeAndMissingContextAsProgrammingErrors() {
        ExecutionSnapshot wrongType = new ExecutionSnapshot(1, "event-1",
                Instant.parse("2026-12-22T00:00:00Z"), "task-1", "attempt-1", 1,
                "MEITUAN_ORDER_OBSERVATION", "pipeline-1", "v1", List.of(), List.of());

        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("MEITUAN_MEAL_EXECUTOR_TASK_TYPE_MISMATCH");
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
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-22T00:00:00Z"),
                "task-1", "attempt-1", 1, MeituanMealExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        INPUT_REF, INPUT_VERSION)), List.of());
    }
}
