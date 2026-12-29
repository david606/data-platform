package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdFuiouPaymentSourceRow;
import com.mtx.dataplatform.contracts.example.DwdFuiouRefundSourceRow;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouPaymentLookup;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FuiouPaymentSourceFactExecutorTest {

    private static final String INPUT_REF = "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);
    private static final String DIGEST = "b".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final PublishedFuiouPaymentLookup lookup = mock(PublishedFuiouPaymentLookup.class);
    private final FuiouPaymentSourceFactExecutor executor =
            new FuiouPaymentSourceFactExecutor(mapper, lookup);

    @Test
    void shouldEmitPaymentSourceFactWithoutLookup() throws Exception {
        WorkerExecutionResult result = execute(paymentPayload());
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = mapper.readTree(result.outputContent());
        assertThat(output.path("output_type").asText()).isEqualTo(DwdFuiouPaymentSourceRow.OUTPUT_TYPE);
        assertThat(output.path("rows").get(0).path("pay_state").asText()).isEqualTo("1");
        assertThat(output.path("rows").get(0).path("order_association_kind").asText())
                .isEqualTo("WEAK_ORDER_NO");
        verify(lookup, never()).requirePublishedPayment(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void shouldFailRefundWhenOriginalPaymentMissing() {
        when(lookup.requirePublishedPayment("PAY001"))
                .thenThrow(new PublishedFuiouPaymentLookup.OriginalPaymentLookupException(
                        "FUIOU_ORIGINAL_PAYMENT_NOT_PUBLISHED"));
        WorkerExecutionResult result = execute(refundPayload("PAY001"));
        assertThat(result).isEqualTo(WorkerExecutionResult.failed(
                "TRANSFORM_VALIDATION", "FUIOU_ORIGINAL_PAYMENT_NOT_PUBLISHED"));
    }

    @Test
    void shouldEmitRefundFactWithOriginalClaim() throws Exception {
        OdsFuiouPaymentPushRow original = new OdsFuiouPaymentPushRow(
                "ods-task", "ods-attempt", 7, 3,
                "PAY001", "2026-01-01 12:00:00", "REDACTED_MCHNT", "1",
                null, null, null, "true", "[]", "1500", "0", "{}",
                INPUT_REF, "v1", "application/json", DIGEST);
        when(lookup.requirePublishedPayment("PAY001"))
                .thenReturn(new PublishedFuiouPaymentLookup.OriginalPayment("version-pay001", original));
        WorkerExecutionResult result = execute(refundPayload("PAY001"));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode row = mapper.readTree(result.outputContent()).path("rows").get(0);
        assertThat(mapper.readTree(result.outputContent()).path("output_type").asText())
                .isEqualTo(DwdFuiouRefundSourceRow.OUTPUT_TYPE);
        assertThat(row.path("source_pay_ssn").asText()).isEqualTo("PAY001");
        assertThat(row.path("original_dataset_version_id").asText()).isEqualTo("version-pay001");
        assertThat(row.path("original_task_id").asText()).isEqualTo("ods-task");
    }

    @Test
    void shouldEmitIdenticalPaymentFactWhenExecutedTwiceWithTheSamePublishedOdsInput() throws Exception {
        WorkerExecutionResult first = execute(paymentPayload());
        WorkerExecutionResult second = execute(paymentPayload());
        assertThat(first.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        assertThat(second).isEqualTo(first);
        JsonNode rows = mapper.readTree(first.outputContent()).path("rows");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).path("pay_ssn").asText()).isEqualTo("E2E20261229PAY001");
        assertThat(rows.get(0).path("source_input_version").asText()).isEqualTo(INPUT_VERSION);
        verify(lookup, never()).requirePublishedPayment(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void shouldKeepOriginalPaymentReferenceStableAcrossRepeatedRefundExecution() throws Exception {
        OdsFuiouPaymentPushRow original = new OdsFuiouPaymentPushRow(
                "ods-task", "ods-attempt", 7, 3,
                "E2E20261229PAY001", "2026-01-01 12:00:00", "REDACTED_MCHNT", "1",
                null, null, null, "true", "[]", "1500", "0", "{}",
                INPUT_REF, "v1", "application/json", DIGEST);
        when(lookup.requirePublishedPayment("E2E20261229PAY001"))
                .thenReturn(new PublishedFuiouPaymentLookup.OriginalPayment(
                        "version-7691394d3d8c9c01804a3abe75d949bf", original));
        WorkerExecutionResult first = execute(refundPayload("E2E20261229PAY001"));
        WorkerExecutionResult second = execute(refundPayload("E2E20261229PAY001"));
        assertThat(second.outputContent()).isEqualTo(first.outputContent());
        JsonNode row = mapper.readTree(first.outputContent()).path("rows").get(0);
        assertThat(row.path("original_dataset_version_id").asText())
                .isEqualTo("version-7691394d3d8c9c01804a3abe75d949bf");
        assertThat(row.path("original_task_id").asText()).isEqualTo("ods-task");
        verify(lookup, org.mockito.Mockito.times(2)).requirePublishedPayment("E2E20261229PAY001");
    }

    @Test
    void shouldRejectRefundWithoutSourcePaySsn() {
        String json = refundPayload("PAY001").replace("\"source_pay_ssn\": \"PAY001\",", "");
        assertThat(execute(json)).isEqualTo(WorkerExecutionResult.failed(
                "TRANSFORM_VALIDATION", "FUIOU_ORIGINAL_PAYMENT_SSN_MISSING"));
        verify(lookup, never()).requirePublishedPayment(org.mockito.ArgumentMatchers.any());
    }

    private WorkerExecutionResult execute(String json) {
        return executor.execute(new WorkerExecutionContext(
                snapshot(), List.of(new ResolvedExecutionInput(
                INPUT_REF, INPUT_VERSION, "application/json", json.getBytes(StandardCharsets.UTF_8)))));
    }

    private static ExecutionSnapshot snapshot() {
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-29T00:00:00Z"),
                "task-1", "attempt-1", 1, FuiouPaymentSourceFactExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(), List.of());
    }

    private static String paymentPayload() {
        return """
                {
                  "pay_ssn": "E2E20261229PAY001",
                  "pay_tm": "2026-01-01 12:00:00",
                  "mchnt_cd": "REDACTED_MCHNT",
                  "pay_state": "1",
                  "fy_settle": "true",
                  "pay_amt": "1500",
                  "order_no": "0"
                }
                """;
    }

    private static String refundPayload(String sourcePaySsn) {
        return """
                {
                  "pay_ssn": "PAY002",
                  "pay_tm": "2026-01-01 12:05:00",
                  "mchnt_cd": "REDACTED_MCHNT",
                  "pay_state": "2",
                  "source_pay_ssn": "%s",
                  "refund_tm": "2026-01-01 12:05:00",
                  "refund_amt": "1500",
                  "fy_settle": "false",
                  "pay_amt": "1500",
                  "order_no": "0"
                }
                """.formatted(sourcePaySsn);
    }
}
