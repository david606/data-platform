package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.DwdJdWaimaiOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
import com.mtx.dataplatform.contracts.example.OdsJdOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.transform.DataTransformReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.jd.JdWaimaiOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.jd.PublishedJdWaimaiOdsLookup;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformRegistry;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DataTransformExecutorJdTest {

    private static final String ORDER_ID = "JD20261230001";
    private static final String TRANSFORM_ID = DwdJdWaimaiOrderHeaderRow.TRANSFORM_ID;
    private static final String DIGEST = "a".repeat(64);
    private static final String DETAIL_DIGEST = "b".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final PublishedJdWaimaiOdsLookup jdLookup = mock(PublishedJdWaimaiOdsLookup.class);
    private final DataTransformExecutor executor = new DataTransformExecutor(
            mapper, new DataTransformRegistry(List.of(
                    new JdWaimaiOrderHeaderTransform(mapper, jdLookup))));

    @Test
    void convertsPublishedNewOrderAndDetailIntoHeader() throws Exception {
        stubPublished(anchor(), detail(200, "{\"data\":{\"orderId\":\"" + ORDER_ID
                + "\",\"orderStatus\":32000,\"orderTotalMoney\":12800}}"));
        WorkerExecutionResult result = execute(TRANSFORM_ID, ORDER_ID);
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = mapper.readTree(result.outputContent()).path("rows").get(0);
        assertThat(row.path("order_id").asText()).isEqualTo(ORDER_ID);
        assertThat(row.path("raw_order_status").asText()).isEqualTo("32000");
        assertThat(row.path("status_mapping_rule").asText())
                .isEqualTo(DwdJdWaimaiOrderHeaderRow.STATUS_MAPPING_RULE);
        assertThat(row.path("total_price_cent").asText()).isEqualTo("12800");
        assertThat(row.path("amount_unit").asText()).isEqualTo("FEN");
        assertThat(row.path("amount_semantics").asText())
                .isEqualTo(DwdJdWaimaiOrderHeaderRow.AMOUNT_SEMANTICS);
        assertThat(row.path("join_rule").asText()).isEqualTo(DwdJdWaimaiOrderHeaderRow.JOIN_RULE);
    }

    @Test
    void failsWhenBillIdAndOrderIdDiffer() {
        stubPublished(anchor(), detail(200,
                "{\"data\":{\"orderId\":\"OTHER\",\"orderStatus\":32000,\"orderTotalMoney\":12800}}"));
        assertThat(execute(TRANSFORM_ID, ORDER_ID).safeErrorCode())
                .isEqualTo("JD_DWD_BILL_ID_ORDER_ID_MISMATCH");
    }

    @Test
    void failsWhenNewOrderMissing() {
        when(jdLookup.requirePublishedNewOrder(ORDER_ID)).thenThrow(
                new PublishedJdWaimaiOdsLookup.LookupException("JD_DWD_NEW_ORDER_NOT_PUBLISHED"));
        assertThat(execute(TRANSFORM_ID, ORDER_ID)).isEqualTo(
                WorkerExecutionResult.failed("TRANSFORM_VALIDATION", "JD_DWD_NEW_ORDER_NOT_PUBLISHED"));
    }

    @Test
    void repeatedExecutionProducesIdenticalOutput() {
        stubPublished(anchor(), detail(200, "{\"data\":{\"orderId\":\"" + ORDER_ID
                + "\",\"orderStatus\":32000,\"orderTotalMoney\":12800}}"));
        assertThat(execute(TRANSFORM_ID, ORDER_ID)).isEqualTo(execute(TRANSFORM_ID, ORDER_ID));
    }

    private void stubPublished(OdsJdNewOrderRow anchor, OdsJdOrderDetailQueryRow detail) {
        when(jdLookup.requirePublishedNewOrder(ORDER_ID)).thenReturn(
                new PublishedJdWaimaiOdsLookup.PublishedRow<>("vnew", anchor, anchor.contentDigest()));
        when(jdLookup.requirePublishedDetail(ORDER_ID)).thenReturn(
                new PublishedJdWaimaiOdsLookup.PublishedRow<>("vdetail", detail, detail.contentDigest()));
    }

    private WorkerExecutionResult execute(String transformId, String orderId) {
        String ref = DataTransformReference.format(transformId, orderId);
        String version = DataTransformReference.version(transformId, orderId);
        String content = DataTransformReference.canonicalCommandJson(transformId, orderId);
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-30T00:00:00Z"),
                "dwd-task-1", "dwd-attempt-1", 1L, DataTransformExecutor.TASK_TYPE,
                "pipeline-1", "v1",
                List.of(new ImmutableReference(ref, version)),
                List.of());
        return executor.execute(new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(ref, version, "application/json",
                        content.getBytes(StandardCharsets.UTF_8)))));
    }

    private static OdsJdNewOrderRow anchor() {
        return new OdsJdNewOrderRow(
                "ods-new-task", "ods-new-attempt", 1, 1,
                ORDER_ID, "32000", "2026-09-01 18:29:58", "newOrder",
                "jd-test-app-key", "false",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    private static OdsJdOrderDetailQueryRow detail(int httpStatus, String body) {
        return new OdsJdOrderDetailQueryRow(
                "ods-detail-task", "ods-detail-attempt", 1, 1,
                ORDER_ID, "SIGN1", "2026-09-01 18:29:58", "jd-test-app-key",
                "orderEsQuery", "2026-12-30T00:00:01Z", Integer.toString(httpStatus),
                body, DETAIL_DIGEST,
                "ingestion-record/2/raw-payload", "v1", "application/json", DIGEST);
    }
}
