package com.mtx.dataplatform.ingestion.source.meituan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.MeituanMealExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实样本 form → 映射 → 出餐 Executor：锁住 855 四份样本与 969 一份样本的观察契约。
 */
class MeituanMealExecutorContractTest {

    private static final Path SAMPLES = Path.of("../../docs/integration/samples/meituan");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MeituanEventMapper MAPPER = new MeituanEventMapper(JSON);
    private static final MeituanMealExecutor EXECUTOR = new MeituanMealExecutor(JSON);
    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000004/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private static byte[] mappedPayload(MeituanNotifyType type, String relative) throws IOException {
        var form = MeituanFormDecoder.decode(Files.readAllBytes(SAMPLES.resolve(relative)));
        return JSON.writeValueAsBytes(MAPPER.map(
                type, form,
                MeituanEventMapper.sourceEventId(type, form),
                MeituanEventMapper.occurredAt(type, form),
                MeituanSignatureVerifier.Outcome.VERIFIED));
    }

    private static WorkerExecutionContext context(byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-22T00:00:00Z"),
                "task-1", "attempt-1", 1, MeituanMealExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        return new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, "application/json", payload)));
    }

    @ParameterizedTest
    @CsvSource({
            "order/meal-assessment-food-done-1-on-time-2.form,9000000000000000007,1,2,",
            "order/meal-assessment-food-done-2-on-time-0.form,9000000000000000008,2,0,",
            "order/meal-assessment-food-done-2-on-time-1.form,900000000000000009,2,1,",
            "order/meal-assessment-food-done-3-on-time-2.form,9000000000000000010,3,2,1"
    })
    @DisplayName("VERIFIED_SAMPLE: 855 四份样本各自保存为独立观察，状态原文不映射")
    void assessmentSamplesMapToIndependentObservations(
            String relative, String orderId, String foodDone, String onTime, String reason
    ) throws IOException {
        byte[] payload = mappedPayload(MeituanNotifyType.MEAL_ASSESSMENT, relative);
        WorkerExecutionResult result = EXECUTOR.execute(context(payload));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = JSON.readTree(result.outputContent()).path("rows").get(0);
        assertThat(JSON.readTree(result.outputContent()).path("output_type").asText())
                .isEqualTo("ODS_MEITUAN_MEAL_V1");
        assertThat(row.path("callback_type").asText()).isEqualTo("855");
        assertThat(row.path("order_id").asText()).isEqualTo(orderId);
        assertThat(row.path("food_done_status").asText()).isEqualTo(foodDone);
        assertThat(row.path("on_time_status").asText()).isEqualTo(onTime);
        if (reason == null || reason.isBlank()) {
            assertThat(row.path("not_on_time_reason_type").isNull()).isTrue();
        } else {
            assertThat(row.path("not_on_time_reason_type").asText()).isEqualTo(reason);
        }
        assertThat(row.path("raw_source").isNull()).isTrue();
        assertThat(row.toString()).doesNotContain("PREPARING");
        assertThat(row.toString()).doesNotContain("READY");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 969 样本保存已证实 source / wm_order_id_view，不做枚举映射")
    void doneSampleMapsToIndependentObservation() throws IOException {
        byte[] payload = mappedPayload(MeituanNotifyType.MEAL_DONE, "order/meal-done.form");
        WorkerExecutionResult result = EXECUTOR.execute(context(payload));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = JSON.readTree(result.outputContent()).path("rows").get(0);
        assertThat(row.path("callback_type").asText()).isEqualTo("969");
        assertThat(row.path("order_id").asText()).isEqualTo("9000000000000011");
        assertThat(row.path("raw_source").asText()).isEqualTo("0");
        assertThat(row.path("wm_order_id_view").asText()).isEqualTo("900000000000000009");
        assertThat(row.path("food_done_status").isNull()).isTrue();
        assertThat(row.path("meal_updated_at").isNull()).isTrue();
        assertThat(row.has("meal_done_at")).isFalse();
    }

    @Test
    @DisplayName("855 与 969 即使同一链路也必须是两行独立观察")
    void assessmentAndDoneRemainDistinctCallbackTypes() throws IOException {
        JsonNode assessment = JSON.readTree(EXECUTOR.execute(context(
                mappedPayload(MeituanNotifyType.MEAL_ASSESSMENT,
                        "order/meal-assessment-food-done-1-on-time-2.form"))).outputContent())
                .path("rows").get(0);
        JsonNode done = JSON.readTree(EXECUTOR.execute(context(
                mappedPayload(MeituanNotifyType.MEAL_DONE, "order/meal-done.form"))).outputContent())
                .path("rows").get(0);

        assertThat(assessment.path("callback_type").asText()).isNotEqualTo(done.path("callback_type").asText());
        assertThat(assessment.path("callback_type").asText()).isEqualTo("855");
        assertThat(done.path("callback_type").asText()).isEqualTo("969");
    }
}
