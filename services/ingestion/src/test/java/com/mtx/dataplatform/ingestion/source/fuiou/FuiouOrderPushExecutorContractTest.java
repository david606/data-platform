package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.FuiouOrderPushExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.output.DorisFuiouOrderPushWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsFuiouOrderPushOutputTypeWriter;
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
 * 脱敏样本 → 真实 Parser → 真实 Mapper → 真实 Executor → Writer.parse：锁住观察契约。
 *
 * <p>不把 {@code orderType=03} 当成 {@code pushType=3}。</p>
 */
class FuiouOrderPushExecutorContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final FuiouOrderPushParser PARSER = new FuiouOrderPushParser(JSON);
    private static final FuiouEventMapper MAPPER = new FuiouEventMapper(JSON);
    private static final FuiouOrderPushExecutor EXECUTOR = new FuiouOrderPushExecutor(JSON);
    private static final OdsFuiouOrderPushOutputTypeWriter WRITER =
            new OdsFuiouOrderPushOutputTypeWriter(mock(DorisFuiouOrderPushWriter.class), JSON);
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000006/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);
    private static final String CONTENT_TYPE = "application/json";

    private static byte[] mappedPayload(String unsignedJson) throws Exception {
        byte[] raw = unsignedJson.getBytes(StandardCharsets.UTF_8);
        var parsed = PARSER.parse(raw);
        return JSON.writeValueAsBytes(MAPPER.map(
                parsed, parsed.occurredAt(),
                FuiouSignatureVerifier.Outcome.VERIFIED));
    }

    private static WorkerExecutionContext context(byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-28T00:00:00Z"),
                "task-1", "attempt-1", 1, FuiouOrderPushExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        return new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, CONTENT_TYPE, payload)));
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: PE-43 orderType=01 映射结果可被 Executor 消费，pushType 仍为 1")
    void mappedOrderType01SampleIsAcceptedByExecutor() throws Exception {
        byte[] payload = mappedPayload(FuiouOrderPushSamples.unsigned("order-push-01.json"));
        WorkerExecutionResult result = EXECUTOR.execute(context(payload));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);

        OdsFuiouOrderPushRow row = (OdsFuiouOrderPushRow) WRITER.parse(result.outputContent(), IDENTITY);
        assertThat(row.orderNo()).isEqualTo(FuiouOrderPushSamples.ORDER_NO_01);
        assertThat(row.orderType()).isEqualTo("01");
        assertThat(row.pushType()).isEqualTo("1");
        assertThat(row.recUpdTm()).isEqualTo("1798443730000");
        assertThat(row.mchntCd()).isEqualTo(FuiouOrderPushSamples.MCHNT_CD);
        assertThat(row.shopId()).isEqualTo("0");
        assertThat(row.orderState()).isEqualTo("03");
        assertThat(row.orderAmt()).isEqualTo("2750");
        assertThat(row.payAmt()).isEqualTo("2750");
        assertThat(row.crtTm()).isEqualTo("1798443729000");
        assertThat(row.channelType()).isEqualTo("00");
        assertThat(row.paySsn()).isEqualTo("REDACTED");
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
    @DisplayName("SYNTHETIC_TEST: 不得把 orderType=03 当成 pushType=3")
    void orderType03SampleKeepsPushType1() throws Exception {
        byte[] payload = mappedPayload(FuiouOrderPushSamples.unsigned("order-push-03.json"));
        OdsFuiouOrderPushRow row = (OdsFuiouOrderPushRow) WRITER.parse(
                EXECUTOR.execute(context(payload)).outputContent(), IDENTITY);
        assertThat(row.orderNo()).isEqualTo(FuiouOrderPushSamples.ORDER_NO_03);
        assertThat(row.orderType()).isEqualTo("03");
        assertThat(row.pushType()).isEqualTo("1");
        assertThat(row.pushType()).isNotEqualTo("3");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 复用 PE-43 样本结构，pushType=3 原值进入 Executor 与 Writer")
    void pushType3FromReusedSampleIsKeptAsRawValue() throws Exception {
        String unsigned = FuiouOrderPushSamples.unsigned("order-push-01.json")
                .replace("\"pushType\":\"1\"", "\"pushType\":\"3\"");
        assertThat(unsigned).contains("\"orderType\":\"01\"");
        assertThat(unsigned).contains("\"pushType\":\"3\"");

        byte[] payload = mappedPayload(unsigned);
        WorkerExecutionResult result = EXECUTOR.execute(context(payload));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);

        JsonNode output = JSON.readTree(result.outputContent());
        JsonNode jsonRow = output.path("rows").get(0);
        assertThat(output.path("output_type").asText()).isEqualTo(OdsFuiouOrderPushRow.OUTPUT_TYPE);
        assertThat(jsonRow.path("push_type").asText()).isEqualTo("3");
        assertThat(jsonRow.path("order_type").asText()).isEqualTo("01");

        OdsFuiouOrderPushRow row = (OdsFuiouOrderPushRow) WRITER.parse(result.outputContent(), IDENTITY);
        assertThat(row.pushType()).isEqualTo("3");
        assertThat(row.orderType()).isEqualTo("01");
        assertThat(row.orderNo()).isEqualTo(FuiouOrderPushSamples.ORDER_NO_01);
        assertThat(row.recUpdTm()).isEqualTo("1798443730000");
        assertThat(row.mchntCd()).isEqualTo(FuiouOrderPushSamples.MCHNT_CD);
        assertThat(row.inputRef()).isEqualTo(INPUT_REF);
        assertThat(row.inputVersion()).isEqualTo(INPUT_VERSION);
        assertThat(row.inputContentType()).isEqualTo(CONTENT_TYPE);
        assertThat(row.rawPayloadSha256()).isEqualTo(sha256(payload));
        assertThat(row.taskId()).isEqualTo(IDENTITY.taskId());
        assertThat(row.attemptId()).isEqualTo(IDENTITY.attemptId());
        assertThat(row.fencingToken()).isEqualTo(IDENTITY.fencingToken());
        assertThat(row.claimGeneration()).isEqualTo(IDENTITY.claimGeneration());
    }
}
