package com.mtx.dataplatform.ingestion.source.jd;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.JdNewOrderExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.output.DorisJdNewOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsJdNewOrderOutputTypeWriter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 合成 Form → Parser → Mapper → Executor → Writer.parse：锁住观察契约。
 */
class JdNewOrderExecutorContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JdNewOrderParser PARSER = new JdNewOrderParser(JSON);
    private static final JdEventMapper MAPPER = new JdEventMapper(JSON);
    private static final JdNewOrderExecutor EXECUTOR = new JdNewOrderExecutor(JSON);
    private static final OdsJdNewOrderOutputTypeWriter WRITER =
            new OdsJdNewOrderOutputTypeWriter(mock(DorisJdNewOrderWriter.class), JSON);
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000007/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);
    private static final String CONTENT_TYPE = "application/json";

    private static byte[] mappedPayload() throws Exception {
        var parsed = PARSER.parse("newOrder", JdNewOrderSamples.APP_KEY, "A".repeat(32),
                JdNewOrderSamples.PARAM_JSON, false);
        JsonNode original = JSON.readTree(JdNewOrderSamples.PARAM_JSON);
        return JSON.writeValueAsBytes(MAPPER.map(
                parsed, original, parsed.occurredAt(), JdSignatureVerifier.Outcome.VERIFIED));
    }

    private static WorkerExecutionContext context(byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-29T00:00:00Z"),
                "task-1", "attempt-1", 1, JdNewOrderExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        return new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, CONTENT_TYPE, payload)));
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 映射结果可被 Executor 消费，不产出订单状态映射")
    void mappedNewOrderIsAcceptedByExecutor() throws Exception {
        byte[] payload = mappedPayload();
        WorkerExecutionResult result = EXECUTOR.execute(context(payload));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);

        JsonNode output = JSON.readTree(result.outputContent());
        assertThat(output.path("output_type").asText()).isEqualTo(OdsJdNewOrderRow.OUTPUT_TYPE);
        assertThat(output.path("rows").get(0).has("unified_status")).isFalse();

        OdsJdNewOrderRow row = (OdsJdNewOrderRow) WRITER.parse(result.outputContent(), IDENTITY);
        assertThat(row.billId()).isEqualTo(JdNewOrderSamples.BILL_ID);
        assertThat(row.sourceStatus()).isEqualTo("32000");
        assertThat(row.sourceTimestamp()).isEqualTo(JdNewOrderSamples.TIMESTAMP);
        assertThat(row.messageType()).isEqualTo("newOrder");
        assertThat(row.appKey()).isEqualTo(JdNewOrderSamples.APP_KEY);
        assertThat(row.encrypted()).isEqualTo("false");
        assertThat(row.inputRef()).isEqualTo(INPUT_REF);
        assertThat(row.inputVersion()).isEqualTo(INPUT_VERSION);
        assertThat(row.inputContentType()).isEqualTo(CONTENT_TYPE);
        assertThat(row.rawPayloadSha256()).isEqualTo(sha256(payload));
        assertThat(row.taskId()).isEqualTo("task-1");
        assertThat(row.attemptId()).isEqualTo("attempt-1");
        assertThat(row.fencingToken()).isEqualTo(7L);
        assertThat(row.claimGeneration()).isEqualTo(3L);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 非 newOrder 映射不得被本 Executor 写成 ODS")
    void nonNewOrderMessageTypeIsRejectedByExecutor() throws Exception {
        byte[] payload = mappedPayload();
        String tampered = new String(payload, StandardCharsets.UTF_8)
                .replace("\"message_type\":\"newOrder\"", "\"message_type\":\"pushDeliveryStatus\"");
        WorkerExecutionResult result = EXECUTOR.execute(context(tampered.getBytes(StandardCharsets.UTF_8)));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("JD_NEW_ORDER_MESSAGE_TYPE_UNSUPPORTED_PUSHDELIVERYSTATUS");
    }
}
