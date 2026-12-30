package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.contracts.transform.DataTransformReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.fuiou.FuiouCandidateOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouOrderLookup;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformRegistry;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DataTransformExecutorFuiouTest {

    private static final String ORDER_NO = "1000000001";
    private static final String TRANSFORM_ID = DwdFuiouCandidateOrderHeaderRow.TRANSFORM_ID;
    private static final String DIGEST = "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final PublishedFuiouOrderLookup fuiouLookup = mock(PublishedFuiouOrderLookup.class);
    private final DataTransformExecutor executor = new DataTransformExecutor(
            mapper, new DataTransformRegistry(List.of(
                    new FuiouCandidateOrderHeaderTransform(mapper, fuiouLookup))));

    @Test
    void convertsPublishedOrderType01IntoCandidateHeader() throws Exception {
        stub(ods("01"));
        WorkerExecutionResult result = execute(TRANSFORM_ID, ORDER_NO);
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = mapper.readTree(result.outputContent()).path("rows").get(0);
        assertThat(row.path("order_no").asText()).isEqualTo(ORDER_NO);
        assertThat(row.path("source_order_type").asText()).isEqualTo("01");
        assertThat(row.path("amount_unit").asText()).isEqualTo("UNCONFIRMED");
        assertThat(row.path("time_epoch").asText()).isEqualTo("UNCONFIRMED");
        assertThat(row.path("dine_in_rule").asText())
                .isEqualTo(DwdFuiouCandidateOrderHeaderRow.DINE_IN_RULE);
        assertThat(row.path("raw_order_state").asText()).isEqualTo("03");
    }

    @Test
    void excludesOrderType02And03() {
        stub(ods("02"));
        assertThat(execute(TRANSFORM_ID, "1000000002").safeErrorCode())
                .isEqualTo("FUIOU_DWD_ORDER_TYPE_EXCLUDED");
        stub(ods("03"));
        assertThat(execute(TRANSFORM_ID, "1000000003").safeErrorCode())
                .isEqualTo("FUIOU_DWD_ORDER_TYPE_EXCLUDED");
    }

    @Test
    void rejectsUnknownOrderType() {
        stub(ods("99"));
        assertThat(execute(TRANSFORM_ID, ORDER_NO).safeErrorCode())
                .isEqualTo("FUIOU_DWD_ORDER_TYPE_REJECTED");
    }

    @Test
    void failsWhenPublishedOdsMissing() {
        when(fuiouLookup.requirePublishedOrder(ORDER_NO)).thenThrow(
                new PublishedFuiouOrderLookup.LookupException("FUIOU_DWD_ORDER_NOT_PUBLISHED"));
        assertThat(execute(TRANSFORM_ID, ORDER_NO)).isEqualTo(
                WorkerExecutionResult.failed("TRANSFORM_VALIDATION", "FUIOU_DWD_ORDER_NOT_PUBLISHED"));
    }

    @Test
    void repeatedExecutionProducesIdenticalOutput() {
        stub(ods("01"));
        assertThat(execute(TRANSFORM_ID, ORDER_NO)).isEqualTo(execute(TRANSFORM_ID, ORDER_NO));
    }

    private void stub(OdsFuiouOrderPushRow row) {
        when(fuiouLookup.requirePublishedOrder(row.orderNo())).thenReturn(
                new PublishedFuiouOrderLookup.PublishedRow<>("vods", row, row.contentDigest()));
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

    private static OdsFuiouOrderPushRow ods(String orderType) {
        String orderNo = "01".equals(orderType) ? ORDER_NO
                : "02".equals(orderType) ? "1000000002" : "1000000003";
        if ("99".equals(orderType)) {
            orderNo = ORDER_NO;
        }
        return new OdsFuiouOrderPushRow(
                "ods-task", "ods-attempt", 1, 1,
                orderNo, orderType, "1", "1798443730000", "REDACTED",
                "0", "03", "2750", "2750", "1798443729000", "00", "REDACTED",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }
}
