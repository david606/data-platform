package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanRefundRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * 验证退款输出类型把 JSON null / 空串收敛成金额 NULL，且不把 agree 改写成到账。
 */
class OdsMeituanRefundOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String DIGEST = "a".repeat(64);

    private final OdsMeituanRefundOutputTypeWriter writer =
            new OdsMeituanRefundOutputTypeWriter(mock(DorisMeituanRefundWriter.class), MAPPER);

    private static String content(String amountJson, String notifyType) {
        return """
                {"output_type":"ODS_MEITUAN_REFUND_V1","rows":[{
                  "callback_type":"refund","refund_id":"80000000001",
                  "order_id":"9000000000000000012","source_app_id":"10001","poi_code":"2000011",
                  "raw_notify_type":"%s","raw_res_type":"2",
                  "refund_amount_yuan":%s,
                  "refund_created_at":"2026-12-06T06:35:30Z",
                  "source_event_at":"2026-12-06T06:35:31Z",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(notifyType, amountJson, DIGEST);
    }

    @Test
    void shouldDeclareNullableAmountAndIndependentSchema() {
        assertThat(writer.nullableColumns()).containsExactly("refund_amount_yuan");
        assertThat(writer.schema()).isEqualTo(OdsMeituanRefundRow.SCHEMA);
        assertThat(writer.schema().storageProfileId()).isEqualTo("doris-example-meituan-refund-v1");
    }

    @Test
    void shouldParseAgreeAsOriginalNotifyTypeAndMapNullAmount() {
        OdsMeituanRefundRow row = (OdsMeituanRefundRow) writer.parse(content("null", "agree"), IDENTITY);

        assertThat(row.rawNotifyType()).isEqualTo("agree");
        assertThat(row.refundAmountYuan()).isNull();
        assertThat(row.refundId()).isEqualTo("80000000001");
        assertThat(row.taskId()).isEqualTo("task-1");
        assertThat(row.fencingToken()).isEqualTo(7L);
    }

    @Test
    void shouldAcceptEmptyStringAsNullOnlyForAmount() {
        OdsMeituanRefundRow row = (OdsMeituanRefundRow) writer.parse(content("\"\"", "part"), IDENTITY);
        assertThat(row.refundAmountYuan()).isNull();
    }

    @Test
    void shouldRejectNullForRequiredRefundIdentity() {
        String withNullRefundId = content("\"7.17\"", "part")
                .replace("\"refund_id\":\"80000000001\"", "\"refund_id\":null");
        assertThatThrownBy(() -> writer.parse(withNullRefundId, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_REFUND_OUTPUT_ROW_FIELD_REQUIRED:refund_id");
    }

    @Test
    void shouldRejectAnotherOutputType() {
        String otherType = content("null", "part").replace("ODS_MEITUAN_REFUND_V1", "ODS_MEITUAN_ORDER_V1");
        assertThatThrownBy(() -> writer.parse(otherType, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_MEITUAN_REFUND_OUTPUT_TYPE_MISMATCH");
    }

    @Test
    void shouldBuildLocatorFromClaimIdentityOnly() {
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/ods_meituan_refund/task-1/attempt-1/7/3");
    }

    @Test
    void shouldRejectRowOfAnotherOutputTypeOnInsert() {
        CanonicalRow foreign = new com.mtx.dataplatform.contracts.poc.OdsOrderPocRow(
                "task-1", "attempt-1", 7, 3, "ORDER-1", "ref", "v1", "application/json", DIGEST);
        assertThatThrownBy(() -> writer.insert(foreign))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_MEITUAN_REFUND_ROW_TYPE_MISMATCH");
    }
}
