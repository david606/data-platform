package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FuiouPaymentPushExecutorTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final FuiouPaymentPushExecutor executor = new FuiouPaymentPushExecutor(mapper);

    private static String payload() {
        return """
                {
                  "pay_ssn": "REDACTED_PAY_SSN",
                  "pay_tm": "2026-01-01 12:00:00",
                  "mchnt_cd": "REDACTED_MCHNT",
                  "pay_state": "1",
                  "source_pay_ssn": "",
                  "refund_tm": null,
                  "refund_amt": null,
                  "fy_settle": "true",
                  "acnt_no_info_list": "[{\\"custAcntTp\\":\\"G\\"}]",
                  "pay_amt": "1500",
                  "order_no": "0",
                  "raw_json": "{\\"paySsn\\":\\"REDACTED_PAY_SSN\\"}"
                }
                """;
    }

    @Test
    void shouldUseDedicatedTaskType() {
        assertThat(executor.taskType()).isEqualTo("FUIOU_PAYMENT_PUSH_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("FUIOU_ORDER_PUSH_OBSERVATION");
    }

    @Test
    void shouldEmitObservationFields() throws Exception {
        WorkerExecutionResult result = execute(payload());
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = mapper.readTree(result.outputContent());
        JsonNode row = output.path("rows").get(0);
        assertThat(output.path("output_type").asText()).isEqualTo(OdsFuiouPaymentPushRow.OUTPUT_TYPE);
        assertThat(row.path("pay_ssn").asText()).isEqualTo("REDACTED_PAY_SSN");
        assertThat(row.path("pay_state").asText()).isEqualTo("1");
        assertThat(row.path("fy_settle").asText()).isEqualTo("true");
        assertThat(row.has("settled")).isFalse();
    }

    @Test
    void shouldRejectMissingPaySsn() {
        String json = payload().replace("\"pay_ssn\": \"REDACTED_PAY_SSN\",", "");
        assertThat(execute(json)).isEqualTo(
                WorkerExecutionResult.failed("INPUT_VALIDATION", "FUIOU_PAYMENT_PUSH_PAY_SSN_INVALID"));
    }

    @Test
    void shouldRejectAnotherTaskType() {
        ExecutionSnapshot wrongType = new ExecutionSnapshot(1, "event-1",
                Instant.parse("2026-12-29T00:00:00Z"), "task-1", "attempt-1", 1,
                "FUIOU_ORDER_PUSH_OBSERVATION", "pipeline-1", "v1", List.of(), List.of());
        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("FUIOU_PAYMENT_PUSH_EXECUTOR_TASK_TYPE_MISMATCH");
    }

    private WorkerExecutionResult execute(String json) {
        return executor.execute(new WorkerExecutionContext(
                snapshot(), List.of(new ResolvedExecutionInput(
                INPUT_REF, INPUT_VERSION, "application/json", json.getBytes(StandardCharsets.UTF_8)))));
    }

    private static ExecutionSnapshot snapshot() {
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-29T00:00:00Z"),
                "task-1", "attempt-1", 1, FuiouPaymentPushExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(), List.of());
    }
}
