package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.transform.DataTransformReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.taobao.PublishedTaobaoShangouOdsLookup;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderItemTransform;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderItemTransformerTest;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformRegistry;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 商品明细 DATA_TRANSFORM。夹具为 {@code SYNTHETIC_TEST}。
 */
class DataTransformExecutorOrderItemsTest {

    private static final String ORDER_ID = "8097180360010136914";
    private static final String TRANSFORM_ID = DwdTaobaoShangouOrderItemRow.TRANSFORM_ID;
    private static final String DIGEST = "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final PublishedTaobaoShangouOdsLookup lookup = mock(PublishedTaobaoShangouOdsLookup.class);
    private final DataTransformExecutor executor = new DataTransformExecutor(
            mapper, new DataTransformRegistry(List.of(
                    new TaobaoShangouOrderItemTransform(mapper, lookup))));

    @Test
    void convertsPublishedHeaderAndGetOrderIntoItemBatch() throws Exception {
        stubPublished(header(), detail(TaobaoShangouOrderItemTransformerTest.packageFixture()));
        WorkerExecutionResult result = execute();
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode root = mapper.readTree(result.outputContent());
        assertThat(root.path("output_type").asText()).isEqualTo(DwdTaobaoShangouOrderItemRow.OUTPUT_TYPE);
        assertThat(root.path("rows")).hasSize(6);
        assertThat(root.path("rows").get(0).path("item_type").asText()).isEqualTo("PACKAGE_PARENT");
        assertThat(root.path("rows").get(1).path("item_type").asText()).isEqualTo("PACKAGE_CHILD");
        assertThat(root.path("rows").get(1).get("line_amount").isNull()).isTrue();
        assertThat(root.path("rows").get(1).get("user_pay_amount").isNull()).isTrue();
        ClaimOutputContentParser.parseRowsWithNullables(
                mapper, result.outputContent(), DwdTaobaoShangouOrderItemRow.OUTPUT_TYPE,
                DwdTaobaoShangouOrderItemRow.BUSINESS_COLUMNS,
                DwdTaobaoShangouOrderItemRow.NULLABLE_COLUMNS,
                "DWD_TAOBAO_SHANGOU_ORDER_ITEM");
        verify(lookup, never()).requirePublished217(ORDER_ID);
    }

    @Test
    void failsWhenPublishedHeaderMissing() {
        when(lookup.requirePublishedHeader(ORDER_ID)).thenThrow(
                new PublishedTaobaoShangouOdsLookup.LookupException("TAOBAO_DWD_ORDER_HEADER_NOT_PUBLISHED"));
        assertThat(execute()).isEqualTo(
                WorkerExecutionResult.failed("TRANSFORM_VALIDATION", "TAOBAO_DWD_ORDER_HEADER_NOT_PUBLISHED"));
        verify(lookup, never()).requirePublishedGetOrder(ORDER_ID);
        verify(lookup, never()).requirePublished217(ORDER_ID);
    }

    @Test
    void failsWhenGetOrderMissing() {
        when(lookup.requirePublishedHeader(ORDER_ID)).thenReturn(
                new PublishedTaobaoShangouOdsLookup.PublishedRow<>("vheader", header(), header().contentDigest()));
        when(lookup.requirePublishedGetOrder(ORDER_ID)).thenThrow(
                new PublishedTaobaoShangouOdsLookup.LookupException("TAOBAO_DWD_ORDER_DETAIL_NOT_PUBLISHED"));
        assertThat(execute().safeErrorCode()).isEqualTo("TAOBAO_DWD_ORDER_DETAIL_NOT_PUBLISHED");
    }

    @Test
    void repeatedExecutionProducesIdenticalOutput() {
        stubPublished(header(), detail(TaobaoShangouOrderItemTransformerTest.packageFixture()));
        WorkerExecutionResult first = execute();
        WorkerExecutionResult second = execute();
        assertThat(first.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        assertThat(second).isEqualTo(first);
    }

    private void stubPublished(DwdTaobaoShangouOrderHeaderRow header, OdsTaobaoOrderDetailQueryRow detail) {
        when(lookup.requirePublishedHeader(ORDER_ID)).thenReturn(
                new PublishedTaobaoShangouOdsLookup.PublishedRow<>("vheader", header, header.contentDigest()));
        when(lookup.requirePublishedGetOrder(ORDER_ID)).thenReturn(
                new PublishedTaobaoShangouOdsLookup.PublishedRow<>("vdetail", detail, detail.contentDigest()));
    }

    private WorkerExecutionResult execute() {
        String ref = DataTransformReference.format(TRANSFORM_ID, ORDER_ID);
        String version = DataTransformReference.version(TRANSFORM_ID, ORDER_ID);
        String content = DataTransformReference.canonicalCommandJson(TRANSFORM_ID, ORDER_ID);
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

    private static DwdTaobaoShangouOrderHeaderRow header() {
        return TaobaoShangouOrderItemTransformerTest.header();
    }

    private static OdsTaobaoOrderDetailQueryRow detail(String body) {
        return new OdsTaobaoOrderDetailQueryRow(
                "ods-detail-task", "ods-detail-attempt", 1, 1,
                ORDER_ID, ORDER_ID + ":217:1", "req-217", "10001",
                "getOrder", "2026-12-29T00:00:01Z", "200",
                body, DIGEST,
                "ingestion-record/2/raw-payload", "v1", "application/json", DIGEST);
    }
}
