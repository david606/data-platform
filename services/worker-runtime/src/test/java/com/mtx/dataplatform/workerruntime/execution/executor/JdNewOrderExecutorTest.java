package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdNewOrderExecutorTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final JdNewOrderExecutor executor = new JdNewOrderExecutor(mapper);

    private static String payload() {
        return """
                {
                  "bill_id": "JD20261229001",
                  "source_status": "32000",
                  "source_timestamp": "2026-09-01 18:29:58",
                  "message_type": "newOrder",
                  "app_key": "jd-test-app-key",
                  "encrypted": "false"
                }
                """;
    }

    @Test
    void shouldUseDedicatedTaskType() {
        assertThat(executor.taskType()).isEqualTo("JD_NEWORDER_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("FUIOU_ORDER_PUSH_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("MEITUAN_ORDER_OBSERVATION");
    }

    @Test
    void shouldEmitObservationFieldsOnly() throws Exception {
        WorkerExecutionResult result = execute(payload());
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = mapper.readTree(result.outputContent());
        JsonNode row = output.path("rows").get(0);
        assertThat(output.path("output_type").asText()).isEqualTo(OdsJdNewOrderRow.OUTPUT_TYPE);
        assertThat(row.path("bill_id").asText()).isEqualTo("JD20261229001");
        assertThat(row.path("source_status").asText()).isEqualTo("32000");
        assertThat(row.has("order_status")).isFalse();
    }

    @Test
    void shouldRejectMissingBillId() {
        String json = payload().replace("\"bill_id\": \"JD20261229001\",", "");
        assertThat(execute(json)).isEqualTo(
                WorkerExecutionResult.failed("INPUT_VALIDATION", "JD_NEW_ORDER_BILL_ID_INVALID"));
    }

    @Test
    void shouldRejectAnotherTaskType() {
        ExecutionSnapshot wrongType = new ExecutionSnapshot(1, "event-1",
                Instant.parse("2026-12-29T00:00:00Z"), "task-1", "attempt-1", 1,
                "FUIOU_ORDER_PUSH_OBSERVATION", "pipeline-1", "v1", List.of(), List.of());
        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("JD_NEW_ORDER_EXECUTOR_TASK_TYPE_MISMATCH");
    }

    private WorkerExecutionResult execute(String json) {
        return executor.execute(new WorkerExecutionContext(
                snapshot(), List.of(new ResolvedExecutionInput(
                INPUT_REF, INPUT_VERSION, "application/json", json.getBytes(StandardCharsets.UTF_8)))));
    }

    private static ExecutionSnapshot snapshot() {
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-29T00:00:00Z"),
                "task-1", "attempt-1", 1, JdNewOrderExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        INPUT_REF, INPUT_VERSION)), List.of());
    }
}
