package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanRefundRow;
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
 * 验证美团退款 Executor 只产出观察行：agree 原文保留，空金额为 JSON null，不发明到账或支付交易号。
 */
class MeituanRefundExecutorTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final MeituanRefundExecutor executor = new MeituanRefundExecutor(mapper);

    private static String refundPayload(String notifyType, String moneyJson) {
        return """
                {
                  "notifyType": "refund",
                  "refund_id": "80000000001",
                  "fields": {
                    "refund_id": "80000000001",
                    "order_id": "9000000000000000012",
                    "app_id": "10001",
                    "app_poi_code": "2000011",
                    "notify_type": "%s",
                    "res_type": "2",
                    "money": %s,
                    "ctime": "1796538930",
                    "timestamp": "1796538931"
                  },
                  "structured": { "food": [{}, {}, {}] }
                }
                """.formatted(notifyType, moneyJson);
    }

    @Test
    void shouldUseDedicatedTaskType() {
        assertThat(executor.taskType()).isEqualTo("MEITUAN_REFUND_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("MEITUAN_ORDER_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("PIPELINE_EXECUTION");
    }

    @Test
    void shouldEmitPartObservationWithOriginalNotifyTypeAndNormalizedAmount() throws Exception {
        String payload = refundPayload("part", "\"7.17\"");
        WorkerExecutionResult result = execute("application/json; charset=utf-8", payload);

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = mapper.readTree(result.outputContent());
        JsonNode row = output.path("rows").get(0);

        assertThat(output.path("output_type").asText()).isEqualTo(OdsMeituanRefundRow.OUTPUT_TYPE);
        assertThat(output.path("rows")).hasSize(1);
        assertThat(row.path("callback_type").asText()).isEqualTo("refund");
        assertThat(row.path("refund_id").asText()).isEqualTo("80000000001");
        assertThat(row.path("order_id").asText()).isEqualTo("9000000000000000012");
        assertThat(row.path("raw_notify_type").asText()).isEqualTo("part");
        assertThat(row.path("raw_res_type").asText()).isEqualTo("2");
        assertThat(row.path("refund_amount_yuan").asText()).isEqualTo("7.17");
        assertThat(row.path("refund_created_at").asText()).isEqualTo("2026-12-06T06:35:30Z");
        assertThat(row.path("source_event_at").asText()).isEqualTo("2026-12-06T06:35:31Z");
        assertThat(row.has("payment_transaction_id")).isFalse();
        assertThat(row.has("arrival_status")).isFalse();
        assertThat(row.path("raw_payload_sha256").asText())
                .isEqualTo(sha256(payload.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void shouldKeepAgreeAsSourceAgreementNotArrival() throws Exception {
        JsonNode row = mapper.readTree(execute("application/json", refundPayload("agree", "\"7.17\""))
                .outputContent()).path("rows").get(0);

        assertThat(row.path("raw_notify_type").asText()).isEqualTo("agree");
        assertThat(row.path("raw_notify_type").asText()).isNotEqualTo("arrived");
        assertThat(row.has("refund_status")).isFalse();
        assertThat(row.toString()).doesNotContain("ARRIVED");
    }

    @Test
    void shouldEmitJsonNullWhenMoneyIsMissingInsteadOfZero() throws Exception {
        JsonNode row = mapper.readTree(execute("application/json", refundPayload("part", "null"))
                .outputContent()).path("rows").get(0);
        assertThat(row.path("refund_amount_yuan").isNull()).isTrue();
    }

    @Test
    void shouldRejectUnknownRefundNotifyType() {
        assertFailure(refundPayload("reject", "\"7.17\""), "MEITUAN_REFUND_NOTIFY_TYPE_UNSUPPORTED");
        assertFailure(refundPayload("cancelRefund", "\"7.17\""), "MEITUAN_REFUND_NOTIFY_TYPE_UNSUPPORTED");
    }

    @Test
    void shouldRejectOrderCallbackInsteadOfDisguisingItAsRefund() {
        assertFailure("""
                {"notifyType":"441","order_id":"9000000000000000001",
                 "fields":{"app_id":"10001","app_poi_code":"2000001","status":"2","payType":"2",
                           "total":"1.00","originalPrice":"1.00","shippingFee":"0.00",
                           "ctime":"1","timestamp":"1"},"structured":{}}
                """, "MEITUAN_REFUND_CALLBACK_TYPE_UNSUPPORTED_441");
    }

    @Test
    void shouldRejectMissingRefundId() {
        assertFailure("""
                {"notifyType":"refund","fields":{"order_id":"9000000000000000012","app_id":"10001",
                 "app_poi_code":"2000011","notify_type":"part","res_type":"2","money":"7.17",
                 "ctime":"1","timestamp":"1"}}
                """, "MEITUAN_REFUND_REFUND_ID_INVALID");
    }

    @Test
    void shouldRejectAnotherTaskTypeAndMissingContextAsProgrammingErrors() {
        ExecutionSnapshot wrongType = new ExecutionSnapshot(1, "event-1",
                Instant.parse("2026-12-22T00:00:00Z"), "task-1", "attempt-1", 1,
                "MEITUAN_ORDER_OBSERVATION", "pipeline-1", "v1", List.of(), List.of());

        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("MEITUAN_REFUND_EXECUTOR_TASK_TYPE_MISMATCH");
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
                "task-1", "attempt-1", 1, MeituanRefundExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        INPUT_REF, INPUT_VERSION)), List.of());
    }
}
