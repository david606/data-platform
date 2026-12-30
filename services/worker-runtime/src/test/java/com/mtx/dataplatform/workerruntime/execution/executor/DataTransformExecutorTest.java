package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
import com.mtx.dataplatform.contracts.transform.DataTransformReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.taobao.PublishedTaobaoShangouOdsLookup;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformRegistry;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DataTransformExecutorTest {

    private static final String ORDER_ID = "8097180360010136914";
    private static final String TRANSFORM_ID = DwdTaobaoShangouOrderHeaderRow.TRANSFORM_ID;
    private static final String DIGEST = "a".repeat(64);
    private static final String DETAIL_DIGEST = "b".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final PublishedTaobaoShangouOdsLookup lookup = mock(PublishedTaobaoShangouOdsLookup.class);
    private final DataTransformExecutor executor = new DataTransformExecutor(
            mapper, new DataTransformRegistry(List.of(
                    new TaobaoShangouOrderHeaderTransform(mapper, lookup))));

    @Test
    void convertsPublished217AndGetOrderIntoOrderHeader() throws Exception {
        stubPublished(anchor("S2"), detail(200, "{\"id\":\"" + ORDER_ID + "\",\"status\":\"valid\",\"totalPrice\":12800}"));

        WorkerExecutionResult result = execute(TRANSFORM_ID, ORDER_ID);
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = mapper.readTree(result.outputContent()).path("rows").get(0);
        assertThat(mapper.readTree(result.outputContent()).path("output_type").asText())
                .isEqualTo(DwdTaobaoShangouOrderHeaderRow.OUTPUT_TYPE);
        assertThat(row.path("order_id").asText()).isEqualTo(ORDER_ID);
        assertThat(row.path("shop_id").asText()).isEqualTo("S2");
        assertThat(row.path("raw_order_status").asText()).isEqualTo("valid");
        assertThat(row.path("status_mapping_rule").asText())
                .isEqualTo(DwdTaobaoShangouOrderHeaderRow.STATUS_MAPPING_RULE);
        assertThat(row.path("total_price_cent").asText()).isEqualTo("12800");
        assertThat(row.path("amount_unit").asText()).isEqualTo("FEN");
        assertThat(row.path("amount_semantics").asText())
                .isEqualTo(DwdTaobaoShangouOrderHeaderRow.AMOUNT_SEMANTICS);
        assertThat(row.path("join_rule").asText()).isEqualTo(DwdTaobaoShangouOrderHeaderRow.JOIN_RULE);
        ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, result.outputContent(), DwdTaobaoShangouOrderHeaderRow.OUTPUT_TYPE,
                DwdTaobaoShangouOrderHeaderRow.SCHEMA.columns().stream()
                        .map(com.mtx.dataplatform.contracts.ClaimOutputSchema.Column::name)
                        .filter(name -> !name.startsWith("task") && !name.startsWith("attempt")
                                && !name.equals("fencing_token") && !name.equals("claim_generation"))
                        .toList(),
                DwdTaobaoShangouOrderHeaderRow.NULLABLE_COLUMNS,
                "DWD_TAOBAO_SHANGOU_ORDER_HEADER");
    }

    @Test
    void keepsNullShopId() throws Exception {
        stubPublished(anchor(null), detail(200, "{\"id\":\"" + ORDER_ID + "\",\"status\":\"valid\",\"totalPrice\":12800}"));
        JsonNode row = mapper.readTree(execute(TRANSFORM_ID, ORDER_ID).outputContent()).path("rows").get(0);
        assertThat(row.get("shop_id").isNull()).isTrue();
    }

    @Test
    void failsWhen217AnchorMissing() {
        when(lookup.requirePublished217(ORDER_ID)).thenThrow(
                new PublishedTaobaoShangouOdsLookup.LookupException("TAOBAO_DWD_ORDER_ANCHOR_NOT_PUBLISHED"));
        assertThat(execute(TRANSFORM_ID, ORDER_ID)).isEqualTo(
                WorkerExecutionResult.failed("TRANSFORM_VALIDATION", "TAOBAO_DWD_ORDER_ANCHOR_NOT_PUBLISHED"));
    }

    @Test
    void failsWhenGetOrderMissing() {
        when(lookup.requirePublished217(ORDER_ID)).thenReturn(
                new PublishedTaobaoShangouOdsLookup.PublishedRow<>("v217", anchor("S2"), DIGEST));
        when(lookup.requirePublishedGetOrder(ORDER_ID)).thenThrow(
                new PublishedTaobaoShangouOdsLookup.LookupException("TAOBAO_DWD_ORDER_DETAIL_NOT_PUBLISHED"));
        assertThat(execute(TRANSFORM_ID, ORDER_ID)).isEqualTo(
                WorkerExecutionResult.failed("TRANSFORM_VALIDATION", "TAOBAO_DWD_ORDER_DETAIL_NOT_PUBLISHED"));
    }

    @Test
    void failsWhenStatusOrAmountMissing() {
        stubPublished(anchor("S2"), detail(200, "{\"id\":\"" + ORDER_ID + "\",\"totalPrice\":12800}"));
        assertThat(execute(TRANSFORM_ID, ORDER_ID).safeErrorCode()).isEqualTo("TAOBAO_DWD_ORDER_STATUS_MISSING");
        stubPublished(anchor("S2"), detail(200, "{\"id\":\"" + ORDER_ID + "\",\"status\":\"valid\"}"));
        assertThat(execute(TRANSFORM_ID, ORDER_ID).safeErrorCode()).isEqualTo("TAOBAO_DWD_TOTAL_PRICE_MISSING");
    }

    @Test
    void repeatedExecutionProducesIdenticalOutput() {
        stubPublished(anchor("S2"), detail(200, "{\"id\":\"" + ORDER_ID + "\",\"status\":\"valid\",\"totalPrice\":12800}"));
        WorkerExecutionResult first = execute(TRANSFORM_ID, ORDER_ID);
        WorkerExecutionResult second = execute(TRANSFORM_ID, ORDER_ID);
        assertThat(first.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        assertThat(second).isEqualTo(first);
    }

    @Test
    void unknownTransformIdFailsWithoutWritingFacts() {
        assertThat(execute("unknown-transform", ORDER_ID)).isEqualTo(
                WorkerExecutionResult.failed("TRANSFORM_VALIDATION", "DATA_TRANSFORM_UNKNOWN"));
    }

    private void stubPublished(OdsTaobaoShangouOrderRow anchor, OdsTaobaoOrderDetailQueryRow detail) {
        when(lookup.requirePublished217(ORDER_ID)).thenReturn(
                new PublishedTaobaoShangouOdsLookup.PublishedRow<>("v217", anchor, anchor.contentDigest()));
        when(lookup.requirePublishedGetOrder(ORDER_ID)).thenReturn(
                new PublishedTaobaoShangouOdsLookup.PublishedRow<>("vdetail", detail, detail.contentDigest()));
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

    private static OdsTaobaoShangouOrderRow anchor(String shopId) {
        return new OdsTaobaoShangouOrderRow(
                "ods-217-task", "ods-217-attempt", 1, 1,
                "217", ORDER_ID, "10001", shopId, "req-217",
                "2026-12-29T00:00:00Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    private static OdsTaobaoOrderDetailQueryRow detail(int httpStatus, String body) {
        return new OdsTaobaoOrderDetailQueryRow(
                "ods-detail-task", "ods-detail-attempt", 1, 1,
                ORDER_ID, ORDER_ID + ":217:1", "req-217", "10001",
                "getOrder", "2026-12-29T00:00:01Z", Integer.toString(httpStatus),
                body, DETAIL_DIGEST,
                "ingestion-record/2/raw-payload", "v1", "application/json", DIGEST);
    }
}
