package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.OdsJdOrderDetailQueryRow;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.jd.JdOrderQueryClient;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JdWaimaiOrderDetailQueryExecutorTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000009/raw-payload";
    private static final String INPUT_VERSION = "b".repeat(64);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-12-30T06:00:00Z");

    @Test
    void shouldCallOrderEsQueryAndPersistRawResponse() throws Exception {
        JdOrderQueryClient client = mock(JdOrderQueryClient.class);
        when(client.queryOrder("JD20261230001"))
                .thenReturn(new JdOrderQueryClient.QueryResponse(200,
                        "{\"data\":{\"orderId\":\"JD20261230001\",\"orderStatus\":32000}}"));
        JdWaimaiOrderDetailQueryExecutor executor = new JdWaimaiOrderDetailQueryExecutor(
                MAPPER, client, Clock.fixed(NOW, ZoneOffset.UTC));
        WorkerExecutionResult result = executor.execute(context(payload()));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = MAPPER.readTree(result.outputContent()).path("rows").get(0);
        assertThat(MAPPER.readTree(result.outputContent()).path("output_type").asText())
                .isEqualTo(OdsJdOrderDetailQueryRow.OUTPUT_TYPE);
        assertThat(row.path("order_id").asText()).isEqualTo("JD20261230001");
        assertThat(row.path("query_action").asText()).isEqualTo("orderEsQuery");
        assertThat(row.path("queried_at").asText()).isEqualTo("2026-12-30T06:00:00Z");
        assertThat(row.has("orderTotalMoney")).isFalse();
    }

    @Test
    void shouldFailWithoutAffectingObservationTaskType() {
        JdOrderQueryClient client = mock(JdOrderQueryClient.class);
        when(client.queryOrder("JD20261230001"))
                .thenThrow(new JdOrderQueryClient.JdOrderQueryException("JD_ORDER_QUERY_HTTP_STATUS_500"));
        JdWaimaiOrderDetailQueryExecutor executor = new JdWaimaiOrderDetailQueryExecutor(
                MAPPER, client, Clock.systemUTC());
        WorkerExecutionResult result = executor.execute(context(payload()));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("JD_ORDER_QUERY_HTTP_STATUS_500");
        assertThat(executor.taskType()).isEqualTo("JD_WAIMAI_ORDER_DETAIL_QUERY");
        assertThat(executor.taskType()).isNotEqualTo(JdNewOrderExecutor.TASK_TYPE);
    }

    private static byte[] payload() {
        return """
                {
                  "queryAction":"orderEsQuery",
                  "notifyType":"newOrder",
                  "sourceEventId":"SIGN1",
                  "order_id":"JD20261230001",
                  "fields":{"appKey":"jd-test-app-key","requestId":"2026-09-01 18:29:58","timestamp":"2026-09-01 18:29:58"}
                }
                """.getBytes(StandardCharsets.UTF_8);
    }

    private static WorkerExecutionContext context(byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-30T00:00:00Z"),
                "task-query-1", "attempt-1", 1, JdWaimaiOrderDetailQueryExecutor.TASK_TYPE,
                "pipeline-1", "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        return new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, "application/json", payload)));
    }
}
