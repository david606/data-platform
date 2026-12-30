package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FuiouOrderPushExecutorTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final FuiouOrderPushExecutor executor = new FuiouOrderPushExecutor(mapper);

    private static String payload(String orderNo, String orderType) {
        return payload(orderNo, orderType, "1");
    }

    private static String payload(String orderNo, String orderType, String pushType) {
        return """
                {
                  "order_no": "%s",
                  "order_type": "%s",
                  "push_type": "%s",
                  "rec_upd_tm": "1798443730000",
                  "mchnt_cd": "REDACTED",
                  "shop_id": "0",
                  "order_state": "03",
                  "order_amt": "2750",
                  "pay_amt": "2750",
                  "crt_tm": "1798443729000",
                  "channel_type": "00",
                  "pay_ssn": "REDACTED"
                }
                """.formatted(orderNo, orderType, pushType);
    }

    @Test
    void shouldUseDedicatedTaskType() {
        assertThat(executor.taskType()).isEqualTo("FUIOU_ORDER_PUSH_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("TAOBAO_SHANGOU_ORDER_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("MEITUAN_ORDER_OBSERVATION");
    }

    @Test
    void shouldKeepThreeOrderTypesAsIndependentRawValues() throws Exception {
        for (String type : List.of("01", "02", "03")) {
            JsonNode row = mapper.readTree(execute(payload("100000000" + type, type)).outputContent())
                    .path("rows").get(0);
            assertThat(row.path("order_type").asText()).isEqualTo(type);
            assertThat(row.has("dine_in")).isFalse();
            assertThat(row.has("order_status")).isFalse();
        }
    }

    @Test
    void shouldEmitObservationFieldsOnly() throws Exception {
        WorkerExecutionResult result = execute(payload("1000000001", "01"));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = mapper.readTree(result.outputContent());
        JsonNode row = output.path("rows").get(0);
        assertThat(output.path("output_type").asText()).isEqualTo(OdsFuiouOrderPushRow.OUTPUT_TYPE);
        assertThat(row.path("order_no").asText()).isEqualTo("1000000001");
        assertThat(row.path("push_type").asText()).isEqualTo("1");
        assertThat(row.path("rec_upd_tm").asText()).isEqualTo("1798443730000");
        assertThat(row.path("mchnt_cd").asText()).isEqualTo("REDACTED");
        String json = payload("1000000001", "01");
        assertThat(row.path("input_ref").asText()).isEqualTo(INPUT_REF);
        assertThat(row.path("input_version").asText()).isEqualTo(INPUT_VERSION);
        assertThat(row.path("input_content_type").asText()).isEqualTo("application/json");
        assertThat(row.path("raw_payload_sha256").asText())
                .isEqualTo(sha256(json.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void shouldKeepPushType3AsRawValue() throws Exception {
        JsonNode row = mapper.readTree(execute(payload("1000000001", "01", "3")).outputContent())
                .path("rows").get(0);
        assertThat(row.path("push_type").asText()).isEqualTo("3");
        assertThat(row.path("order_type").asText()).isEqualTo("01");
        assertThat(row.path("push_type").asText()).isNotEqualTo("03");
    }

    @Test
    void shouldRejectMissingOrderNo() {
        String json = """
                {
                  "order_type": "01",
                  "push_type": "1",
                  "rec_upd_tm": "1798443730000",
                  "mchnt_cd": "REDACTED"
                }
                """;
        assertThat(execute(json)).isEqualTo(
                WorkerExecutionResult.failed("INPUT_VALIDATION", "FUIOU_ORDER_PUSH_ORDER_NO_INVALID"));
    }

    @Test
    void shouldRejectInvalidJson() {
        assertThat(execute("{not-json")).isEqualTo(
                WorkerExecutionResult.failed("INPUT_VALIDATION", "FUIOU_ORDER_PUSH_INPUT_INVALID_JSON"));
    }

    @Test
    void shouldRejectUnsupportedPushType() {
        String json = payload("1000000001", "01").replace("\"1\"", "\"2\"");
        assertThat(execute(json)).isEqualTo(
                WorkerExecutionResult.failed("INPUT_VALIDATION", "FUIOU_ORDER_PUSH_PUSH_TYPE_UNSUPPORTED_2"));
    }

    @Test
    void shouldRejectAnotherTaskType() {
        ExecutionSnapshot wrongType = new ExecutionSnapshot(1, "event-1",
                Instant.parse("2026-12-28T00:00:00Z"), "task-1", "attempt-1", 1,
                "TAOBAO_SHANGOU_ORDER_OBSERVATION", "pipeline-1", "v1", List.of(), List.of());
        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("FUIOU_ORDER_PUSH_EXECUTOR_TASK_TYPE_MISMATCH");
    }

    private WorkerExecutionResult execute(String json) {
        return executor.execute(new WorkerExecutionContext(
                snapshot(), List.of(new ResolvedExecutionInput(
                INPUT_REF, INPUT_VERSION, "application/json", json.getBytes(StandardCharsets.UTF_8)))));
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static ExecutionSnapshot snapshot() {
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-28T00:00:00Z"),
                "task-1", "attempt-1", 1, FuiouOrderPushExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        INPUT_REF, INPUT_VERSION)), List.of());
    }
}
