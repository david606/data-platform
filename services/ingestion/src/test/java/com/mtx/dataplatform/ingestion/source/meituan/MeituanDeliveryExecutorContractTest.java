package com.mtx.dataplatform.ingestion.source.meituan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.MeituanDeliveryExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实样本 form → 映射 → 配送 Executor：锁住根层 order_id 与 logistics_status 原文契约。
 */
class MeituanDeliveryExecutorContractTest {

    private static final Path SAMPLES = Path.of("../../docs/integration/samples/meituan");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MeituanEventMapper MAPPER = new MeituanEventMapper(JSON);
    private static final MeituanDeliveryExecutor EXECUTOR = new MeituanDeliveryExecutor(JSON);
    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000003/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private static byte[] mappedPayload(String relative) throws IOException {
        var form = MeituanFormDecoder.decode(Files.readAllBytes(SAMPLES.resolve(relative)));
        return JSON.writeValueAsBytes(MAPPER.map(
                MeituanNotifyType.DELIVERY_STATUS, form,
                MeituanEventMapper.sourceEventId(MeituanNotifyType.DELIVERY_STATUS, form),
                MeituanEventMapper.occurredAt(MeituanNotifyType.DELIVERY_STATUS, form),
                MeituanSignatureVerifier.Outcome.VERIFIED));
    }

    private static WorkerExecutionContext context(byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-22T00:00:00Z"),
                "task-1", "attempt-1", 1, MeituanDeliveryExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        return new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, "application/json", payload)));
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 440 样本映射后可被配送 Executor 消费为一行观察")
    void deliverySampleMapsToSingleObservation() throws IOException {
        byte[] payload = mappedPayload("order/non-accepting-delivery-status.form");
        WorkerExecutionResult result = EXECUTOR.execute(context(payload));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = JSON.readTree(result.outputContent()).path("rows").get(0);
        assertThat(JSON.readTree(result.outputContent()).path("output_type").asText())
                .isEqualTo("ODS_MEITUAN_DELIVERY_V1");
        assertThat(row.path("callback_type").asText()).isEqualTo("440");
        assertThat(row.path("order_id").asText()).isEqualTo("9000000000000000006");
        assertThat(row.path("raw_logistics_status").asText()).isEqualTo("20");
        assertThat(row.path("logistics_code").asText()).isEqualTo("2002");
        assertThat(row.has("dispatcher_name")).isFalse();
        assertThat(row.has("dispatcher_mobile")).isFalse();
        assertThat(row.toString()).doesNotContain("DELIVERING");
    }
}
