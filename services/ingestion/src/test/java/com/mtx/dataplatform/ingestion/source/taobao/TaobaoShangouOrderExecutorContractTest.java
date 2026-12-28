package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.TaobaoShangouOrderExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 合成 217 JSON → 映射 → 淘宝 Executor：锁住观察契约。
 */
class TaobaoShangouOrderExecutorContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TaobaoCallbackParser PARSER = new TaobaoCallbackParser(JSON);
    private static final TaobaoEventMapper MAPPER = new TaobaoEventMapper(JSON);
    private static final TaobaoShangouOrderExecutor EXECUTOR = new TaobaoShangouOrderExecutor(JSON);
    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000005/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private static byte[] mappedPayload(String unsignedJson) throws Exception {
        var parsed = PARSER.parse(unsignedJson.getBytes(StandardCharsets.UTF_8));
        return JSON.writeValueAsBytes(MAPPER.map(
                parsed, parsed.sourceEventId(), parsed.occurredAt(),
                TaobaoSignatureVerifier.Outcome.VERIFIED));
    }

    private static WorkerExecutionContext context(byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-28T00:00:00Z"),
                "task-1", "attempt-1", 1, TaobaoShangouOrderExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        return new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, "application/json", payload)));
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 217 映射结果可被专属 Executor 消费，订单号取 message.id")
    void mapped217PayloadIsAcceptedByDedicatedExecutor() throws Exception {
        byte[] payload = mappedPayload(TaobaoCallbackParserTest.unsigned217());
        WorkerExecutionResult result = EXECUTOR.execute(context(payload));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = JSON.readTree(result.outputContent());
        JsonNode row = output.path("rows").get(0);
        assertThat(output.path("output_type").asText()).isEqualTo("ODS_TAOBAO_SHANGOU_ORDER_V1");
        assertThat(row.path("callback_type").asText()).isEqualTo("217");
        assertThat(row.path("order_id").asText()).isEqualTo("8097180360010136914");
        assertThat(row.path("source_app_id").asText()).isEqualTo("10001");
        assertThat(row.path("shop_id").asText()).isEqualTo("S2");
        assertThat(row.path("request_id").asText()).isEqualTo("third-217");
        assertThat(row.path("source_event_at").asText()).isEqualTo("1970-01-01T00:16:40Z");
        assertThat(row.has("order_status")).isFalse();
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 缺少 shopId 时 Executor 写出 NULL，不补默认门店")
    void missingShopIdBecomesNull() throws Exception {
        byte[] payload = mappedPayload(TaobaoCallbackParserTest.unsigned217WithoutShop());
        JsonNode row = JSON.readTree(EXECUTOR.execute(context(payload)).outputContent())
                .path("rows").get(0);
        assertThat(row.path("shop_id").isNull()).isTrue();
    }
}
