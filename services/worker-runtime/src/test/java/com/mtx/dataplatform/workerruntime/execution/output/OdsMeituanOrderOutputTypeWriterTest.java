package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * 验证 {@code ODS_MEITUAN_ORDER_V1} 输出类型写入实现的解析与可空声明。
 *
 * <p>不接触 Doris：物理端口用 Mock。重点验证可空列在「正文 → 业务行」这一段被正确解析成
 * {@code null}，并且非可空列仍然严格。</p>
 */
class OdsMeituanOrderOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);

    private static final String DIGEST = "a".repeat(64);

    private final OdsMeituanOrderOutputTypeWriter writer =
            new OdsMeituanOrderOutputTypeWriter(mock(DorisMeituanOrderWriter.class), MAPPER);

    private static String content(String onlinePaymentCentJson, String sourceUpdatedAtJson) {
        return """
                {"output_type":"ODS_MEITUAN_ORDER_V1","rows":[{
                  "callback_type":"441","order_id":"9000000000000000001",
                  "source_app_id":"10001","poi_code":"2000001","poi_name":"示例门店",
                  "raw_status":"2","raw_pay_type":"2",
                  "total_amount_yuan":"17.25","original_amount_yuan":"33.45","shipping_fee_yuan":"3.70",
                  "online_payment_cent":%s,"poi_receive_cent":"1299",
                  "logistics_fee_cent":"370","platform_service_fee_cent":"456",
                  "item_count":"4",
                  "order_created_at":"2026-12-06T06:43:23Z",
                  "source_event_at":"2026-12-06T06:43:35Z",
                  "source_updated_at":%s,
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(onlinePaymentCentJson, sourceUpdatedAtJson, DIGEST);
    }

    @Test
    void shouldDeclareNullableColumnsMatchingTheContract() {
        assertThat(writer.nullableColumns())
                .isEqualTo(OdsMeituanOrderRow.NULLABLE_COLUMNS)
                .containsExactlyInAnyOrder(
                        "poi_name", "online_payment_cent", "poi_receive_cent",
                        "logistics_fee_cent", "platform_service_fee_cent", "source_updated_at");
    }

    @Test
    void shouldExposeTheOrderSchema() {
        assertThat(writer.schema()).isEqualTo(OdsMeituanOrderRow.SCHEMA);
        assertThat(writer.schema().outputType()).isEqualTo("ODS_MEITUAN_ORDER_V1");
        assertThat(writer.schema().storageProfileId()).isEqualTo("doris-example-meituan-order-v1");
    }

    @Test
    void shouldParseRowAndMapNullsToNull() {
        CanonicalRow parsed = writer.parse(content("null", "null"), IDENTITY);

        assertThat(parsed).isInstanceOf(OdsMeituanOrderRow.class);
        OdsMeituanOrderRow row = (OdsMeituanOrderRow) parsed;
        assertThat(row.onlinePaymentCent()).isNull();
        assertThat(row.sourceUpdatedAt()).isNull();
        assertThat(row.poiReceiveCent()).isEqualTo(1299L);
        assertThat(row.totalAmountYuan()).isEqualTo("17.25");
        assertThat(row.itemCount()).isEqualTo(4);
        // Claim 四元组来自 Claim 身份，不来自正文。
        assertThat(row.taskId()).isEqualTo("task-1");
        assertThat(row.attemptId()).isEqualTo("attempt-1");
        assertThat(row.fencingToken()).isEqualTo(7L);
        assertThat(row.claimGeneration()).isEqualTo(3L);
    }

    @Test
    void shouldAcceptEmptyStringAsNullOnlyForNullableColumns() {
        // 官方写明部分金额字段可能为空串；空串必须收敛成 NULL，而不是 0。
        OdsMeituanOrderRow row = (OdsMeituanOrderRow) writer.parse(content("\"\"", "\"\""), IDENTITY);
        assertThat(row.onlinePaymentCent()).isNull();
        assertThat(row.sourceUpdatedAt()).isNull();
    }

    @Test
    void shouldRejectNullForRequiredOrderFacts() {
        // raw_status 不在可空集合内：null 必须被拒绝。
        String withNullStatus = content("null", "null")
                .replace("\"raw_status\":\"2\"", "\"raw_status\":null");
        assertThatThrownBy(() -> writer.parse(withNullStatus, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_OUTPUT_ROW_FIELD_REQUIRED:raw_status");
    }

    @Test
    void shouldRejectNonIntegerCent() {
        assertThatThrownBy(() -> writer.parse(content("\"12.5\"", "null"), IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_CENT_INVALID");
    }

    @Test
    void shouldRejectAnotherOutputType() {
        String otherType = content("null", "null").replace("ODS_MEITUAN_ORDER_V1", "ODS_ORDER_POC_V1");
        assertThatThrownBy(() -> writer.parse(otherType, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_MEITUAN_ORDER_OUTPUT_TYPE_MISMATCH");
    }

    @Test
    void shouldBuildLocatorFromClaimIdentityOnly() {
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/ods_meituan_order/task-1/attempt-1/7/3");
    }

    @Test
    void shouldRejectRowOfAnotherOutputTypeOnInsert() {
        CanonicalRow foreign = new com.mtx.dataplatform.contracts.poc.OdsOrderPocRow(
                "task-1", "attempt-1", 7, 3, "ORDER-1", "ref", "v1", "application/json", DIGEST);
        assertThatThrownBy(() -> writer.insert(foreign))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_MEITUAN_ORDER_ROW_TYPE_MISMATCH");
    }

    @Test
    void shouldExposeExactlyTheNullableColumnsAsSchemaNullable() {
        Set<String> schemaNullable = OdsMeituanOrderRow.SCHEMA.columns().stream()
                .filter(column -> column.nullable())
                .map(column -> column.name())
                .collect(java.util.stream.Collectors.toSet());
        assertThat(writer.nullableColumns()).isEqualTo(schemaNullable);
    }
}
