package com.mtx.dataplatform.ingestion.source.meituan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.MeituanRefundExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实样本 form → 映射 → 退款 Executor：锁住根层 refund_id 与 agree 原文契约。
 */
class MeituanRefundExecutorContractTest {

    private static final Path SAMPLES = Path.of("../../docs/integration/samples/meituan");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MeituanEventMapper MAPPER = new MeituanEventMapper(JSON);
    private static final MeituanRefundExecutor EXECUTOR = new MeituanRefundExecutor(JSON);
    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000002/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private static byte[] mappedPayload(String relative) throws IOException {
        var form = MeituanFormDecoder.decode(Files.readAllBytes(SAMPLES.resolve(relative)));
        return JSON.writeValueAsBytes(MAPPER.map(
                MeituanNotifyType.PARTIAL_REFUND, form,
                MeituanEventMapper.sourceEventId(MeituanNotifyType.PARTIAL_REFUND, form),
                MeituanEventMapper.occurredAt(MeituanNotifyType.PARTIAL_REFUND, form),
                MeituanSignatureVerifier.Outcome.VERIFIED));
    }

    private static WorkerExecutionContext context(byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-22T00:00:00Z"),
                "task-1", "attempt-1", 1, MeituanRefundExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        return new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, "application/json", payload)));
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: part 样本映射后可被退款 Executor 消费为一行观察")
    void partSampleMapsToSingleRefundObservation() throws IOException {
        byte[] payload = mappedPayload("refund/partial-refund-notify-part.form");
        WorkerExecutionResult result = EXECUTOR.execute(context(payload));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = JSON.readTree(result.outputContent()).path("rows").get(0);
        assertThat(JSON.readTree(result.outputContent()).path("output_type").asText())
                .isEqualTo("ODS_MEITUAN_REFUND_V1");
        assertThat(row.path("refund_id").asText()).isEqualTo("80000000001");
        assertThat(row.path("order_id").asText()).isEqualTo("9000000000000000012");
        assertThat(row.path("raw_notify_type").asText()).isEqualTo("part");
        assertThat(row.path("refund_amount_yuan").asText()).isEqualTo("7.17");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: agree 样本原样落入 raw_notify_type，不是到账成功")
    void agreeSampleKeepsOriginalNotifyType() throws IOException {
        byte[] payload = mappedPayload("refund/partial-refund-notify-agree.form");
        JsonNode row = JSON.readTree(EXECUTOR.execute(context(payload)).outputContent()).path("rows").get(0);

        assertThat(row.path("raw_notify_type").asText()).isEqualTo("agree");
        assertThat(row.has("arrival_status")).isFalse();
        assertThat(row.has("payment_transaction_id")).isFalse();
        assertThat(row.toString()).doesNotContain("ARRIVED");
    }
}
