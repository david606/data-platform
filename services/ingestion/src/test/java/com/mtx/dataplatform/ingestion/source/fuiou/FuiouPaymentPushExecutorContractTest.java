package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.FuiouPaymentPushExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.output.DorisFuiouPaymentPushWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsFuiouPaymentPushOutputTypeWriter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class FuiouPaymentPushExecutorContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final FuiouPaymentPushParser PARSER = new FuiouPaymentPushParser(JSON);
    private static final FuiouPaymentEventMapper MAPPER = new FuiouPaymentEventMapper(JSON);
    private static final FuiouPaymentPushExecutor EXECUTOR = new FuiouPaymentPushExecutor(JSON);
    private static final OdsFuiouPaymentPushOutputTypeWriter WRITER =
            new OdsFuiouPaymentPushOutputTypeWriter(mock(DorisFuiouPaymentPushWriter.class), JSON);
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000007/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);
    private static final String CONTENT_TYPE = "application/json";

    private static byte[] mappedPayload(String unsignedJson) throws Exception {
        byte[] raw = unsignedJson.getBytes(StandardCharsets.UTF_8);
        var parsed = PARSER.parse(raw);
        JsonNode original = JSON.readTree(raw);
        return JSON.writeValueAsBytes(MAPPER.map(
                parsed, original, parsed.occurredAt(),
                FuiouSignatureVerifier.Outcome.VERIFIED));
    }

    private static WorkerExecutionContext context(byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-29T00:00:00Z"),
                "task-1", "attempt-1", 1, FuiouPaymentPushExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        return new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, CONTENT_TYPE, payload)));
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 支付成功样本进入 Executor 与 Writer")
    void mappedPayState1IsAccepted() throws Exception {
        byte[] payload = mappedPayload(FuiouPaymentPushSamples.unsigned("payment-push-paystate-1.json"));
        WorkerExecutionResult result = EXECUTOR.execute(context(payload));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        OdsFuiouPaymentPushRow row = (OdsFuiouPaymentPushRow) WRITER.parse(result.outputContent(), IDENTITY);
        assertThat(row.paySsn()).isEqualTo(FuiouPaymentPushSamples.PAY_SSN_SUCCESS);
        assertThat(row.payState()).isEqualTo("1");
        assertThat(row.sourcePaySsn()).isNull();
        assertThat(row.fySettle()).isEqualTo("true");
        assertThat(row.refundTm()).isNull();
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 退款样本进入 Executor 与 Writer")
    void mappedPayState2IsAccepted() throws Exception {
        byte[] payload = mappedPayload(FuiouPaymentPushSamples.unsigned("payment-push-paystate-2.json"));
        OdsFuiouPaymentPushRow row = (OdsFuiouPaymentPushRow) WRITER.parse(
                EXECUTOR.execute(context(payload)).outputContent(), IDENTITY);
        assertThat(row.paySsn()).isEqualTo(FuiouPaymentPushSamples.PAY_SSN_REFUND);
        assertThat(row.payState()).isEqualTo("2");
        assertThat(row.sourcePaySsn()).isEqualTo("REDACTED_SOURCE_PAY_SSN");
        assertThat(row.refundTm()).isEqualTo("2026-01-01 12:05:00");
        assertThat(row.refundAmt()).isEqualTo("1150");
        assertThat(row.fySettle()).isEqualTo("false");
    }
}
