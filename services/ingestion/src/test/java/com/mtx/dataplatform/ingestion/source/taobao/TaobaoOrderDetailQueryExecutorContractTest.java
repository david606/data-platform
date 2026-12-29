package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.TaobaoShangouOrderDetailQueryExecutor;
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

class TaobaoOrderDetailQueryExecutorContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-00000000000a/raw-payload";
    private static final String INPUT_VERSION = "c".repeat(64);

    @Test
    @DisplayName("SYNTHETIC_TEST: 217 派生查询载荷可被查询 Executor 消费")
    void mappedQueryPayloadIsAccepted() throws Exception {
        var parsed = new TaobaoCallbackParser(JSON).parse(
                TaobaoCallbackParserTest.unsigned217().getBytes(StandardCharsets.UTF_8));
        byte[] payload = JSON.writeValueAsBytes(
                new TaobaoEventMapper(JSON).mapQueryTask(parsed, parsed.sourceEventId()));
        TaobaoOrderQueryClient client = mock(TaobaoOrderQueryClient.class);
        when(client.getOrder("8097180360010136914"))
                .thenReturn(new TaobaoOrderQueryClient.QueryResponse(200, "{\"id\":\"8097180360010136914\"}"));
        TaobaoShangouOrderDetailQueryExecutor executor = new TaobaoShangouOrderDetailQueryExecutor(
                JSON, client, Clock.fixed(Instant.parse("2026-12-29T06:00:00Z"), ZoneOffset.UTC));
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-29T00:00:00Z"),
                "task-1", "attempt-1", 1, TaobaoShangouOrderDetailQueryExecutor.TASK_TYPE,
                "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        WorkerExecutionResult result = executor.execute(new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, "application/json", payload))));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = JSON.readTree(result.outputContent()).path("rows").get(0);
        assertThat(row.path("order_id").asText()).isEqualTo("8097180360010136914");
        assertThat(row.path("query_action").asText()).isEqualTo("getOrder");
    }
}
