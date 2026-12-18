package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderWorkerExecutorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final OrderWorkerExecutor executor = new OrderWorkerExecutor(mapper);

    @Test
    void emitsVersionedOdsContractWithVerifiedInputEvidence() throws Exception {
        String raw = "{\"order_id\":\"ORDER-REAL-001\",\"amount\":12.50,\"currency\":\"USD\"}";
        WorkerExecutionResult result = execute("application/json; charset=utf-8", raw);

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = mapper.readTree(result.outputContent());
        JsonNode row = output.path("rows").get(0);
        assertThat(output.path("output_type").asText()).isEqualTo("ODS_ORDER_POC_V1");
        assertThat(output.path("rows")).hasSize(1);
        assertThat(row.path("order_id").asText()).isEqualTo("ORDER-REAL-001");
        assertThat(row.path("input_ref").asText()).isEqualTo(
                "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload");
        assertThat(row.path("input_version").asText()).isEqualTo("a".repeat(64));
        assertThat(row.path("input_content_type").asText()).isEqualTo("application/json; charset=utf-8");
        assertThat(row.path("raw_payload_sha256").asText()).isEqualTo(sha256(raw.getBytes(StandardCharsets.UTF_8)));
        assertThat(row.has("amount")).isFalse();
    }

    @Test
    void rejectsMalformedJsonAsStructuredFailure() {
        assertFailure("application/json", "{not-json", "ORDER_INPUT_INVALID_JSON");
    }

    @Test
    void rejectsNonObjectJsonAndTrailingTokensAsStructuredFailures() {
        assertFailure("application/json", "[]", "ORDER_INPUT_INVALID");
        assertFailure("application/json", "{\"order_id\":\"ORDER-1\"} {\"extra\":true}",
                "ORDER_INPUT_INVALID_JSON");
    }

    @Test
    void requiresNonBlankBoundedStringOrderId() {
        assertFailure("application/json", "{\"amount\":12.50}", "ORDER_ID_INVALID");
        assertFailure("application/json", "{\"order_id\":123}", "ORDER_ID_INVALID");
        assertFailure("application/json", "{\"order_id\":\"  \"}", "ORDER_ID_INVALID");
        assertFailure("application/json", "{\"order_id\":\"" + "x".repeat(129) + "\"}", "ORDER_ID_INVALID");
    }

    @Test
    void rejectsNonJsonContentType() {
        assertThat(execute("text/plain", "{\"order_id\":\"ORDER-1\"}"))
                .isEqualTo(WorkerExecutionResult.failed(
                        "INPUT_VALIDATION", "ORDER_INPUT_UNSUPPORTED_CONTENT_TYPE"));
    }

    @Test
    void requiresExactlyOneResolvedInput() {
        WorkerExecutionContext empty = new WorkerExecutionContext(snapshot(), List.of());
        assertThat(executor.execute(empty)).isEqualTo(WorkerExecutionResult.failed(
                "INPUT_VALIDATION", "ORDER_INPUT_REFERENCE_COUNT_INVALID"));

        ResolvedExecutionInput input = input("application/json", "{\"order_id\":\"ORDER-1\"}");
        WorkerExecutionContext multiple = new WorkerExecutionContext(snapshot(), List.of(input, input));
        assertThat(executor.execute(multiple)).isEqualTo(WorkerExecutionResult.failed(
                "INPUT_VALIDATION", "ORDER_INPUT_REFERENCE_COUNT_INVALID"));
    }

    @Test
    void rejectsAnotherTaskTypeAndMissingContextAsProgrammingErrors() {
        ExecutionSnapshot wrongType = new ExecutionSnapshot(1, "event-1",
                Instant.parse("2026-12-10T00:00:00Z"), "task-1", "attempt-1", 1,
                "OTHER_TASK", "pipeline-1", "v1", List.of(), List.of());
        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ORDER_EXECUTOR_TASK_TYPE_MISMATCH");
        assertThatThrownBy(() -> executor.execute(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("EXECUTION_SNAPSHOT_REQUIRED");
    }

    @Test
    void rejectsMissingResolvedInputIdentity() {
        ResolvedExecutionInput invalid = new ResolvedExecutionInput(
                "", "a".repeat(64), "application/json",
                "{\"order_id\":\"ORDER-1\"}".getBytes(StandardCharsets.UTF_8));
        assertThat(executor.execute(new WorkerExecutionContext(snapshot(), List.of(invalid))))
                .isEqualTo(WorkerExecutionResult.failed("INPUT_VALIDATION", "ORDER_INPUT_REFERENCE_INVALID"));
    }

    private void assertFailure(String contentType, String json, String code) {
        assertThat(execute(contentType, json)).isEqualTo(
                WorkerExecutionResult.failed("INPUT_VALIDATION", code));
    }

    private WorkerExecutionResult execute(String contentType, String json) {
        return executor.execute(new WorkerExecutionContext(
                snapshot(), List.of(input(contentType, json))));
    }

    private static ResolvedExecutionInput input(String contentType, String json) {
        return new ResolvedExecutionInput(
                "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload",
                "a".repeat(64), contentType, json.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static ExecutionSnapshot snapshot() {
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-10T00:00:00Z"),
                "task-1", "attempt-1", 1, "PIPELINE_EXECUTION", "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload",
                        "a".repeat(64))), List.of());
    }
}
