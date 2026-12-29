package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.TaobaoShangouRefundFoodQueryExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoOrderQueryClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TaobaoRefundFoodQueryExecutorContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-00000000000c/raw-payload";
    private static final String INPUT_VERSION = "e".repeat(64);

    @Test
    @DisplayName("SYNTHETIC_TEST: 退款查询载荷可被独立 Executor 消费，不进入 getOrder")
    void mappedRefundPayloadIsAccepted() throws Exception {
        var parsed = new TaobaoCallbackParser(JSON).parse(
                TaobaoCallbackParserTest.unsignedRefund(35).getBytes(StandardCharsets.UTF_8));
        byte[] payload = JSON.writeValueAsBytes(
                new TaobaoEventMapper(JSON).mapRefundFoodQueryTask(
                        parsed, parsed.sourceEventId(), "8097180360010136914:217:1000"));
        TaobaoOrderQueryClient client = mock(TaobaoOrderQueryClient.class);
        when(client.queryRefundFoodInfos("8097180360010136914"))
                .thenReturn(new TaobaoOrderQueryClient.QueryResponse(
                        200, "{\"goodsList\":[{\"uniqueId\":\"g1\"}]}"));
        TaobaoShangouRefundFoodQueryExecutor executor = new TaobaoShangouRefundFoodQueryExecutor(
                JSON, client, Clock.fixed(Instant.parse("2026-12-29T08:00:00Z"), ZoneOffset.UTC));
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-29T00:00:00Z"),
                "task-1", "attempt-1", 1, TaobaoShangouRefundFoodQueryExecutor.TASK_TYPE,
                "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        WorkerExecutionResult result = executor.execute(new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, "application/json", payload))));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = JSON.readTree(result.outputContent()).path("rows").get(0);
        assertThat(row.path("order_id").asText()).isEqualTo("8097180360010136914");
        assertThat(row.path("query_action").asText()).isEqualTo("queryRefundFoodInfos");
        assertThat(row.path("trigger_notify_type").asText()).isEqualTo("35");
    }
}
