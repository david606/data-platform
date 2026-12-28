package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanDeliveryRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * 验证配送输出类型把 JSON null / 空串收敛成 logistics_code NULL，且不改写 logistics_status。
 */
class OdsMeituanDeliveryOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String DIGEST = "a".repeat(64);

    private final OdsMeituanDeliveryOutputTypeWriter writer =
            new OdsMeituanDeliveryOutputTypeWriter(mock(DorisMeituanDeliveryWriter.class), MAPPER);

    private static String content(String logisticsCodeJson, String status) {
        return """
                {"output_type":"ODS_MEITUAN_DELIVERY_V1","rows":[{
                  "callback_type":"440","order_id":"9000000000000000006",
                  "source_app_id":"10001","poi_code":"2000005",
                  "raw_logistics_status":"%s","logistics_code":%s,
                  "logistics_status_at":"2026-12-06T06:43:30Z",
                  "source_event_at":"2026-12-06T06:43:30Z",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(status, logisticsCodeJson, DIGEST);
    }

    @Test
    void shouldDeclareNullableLogisticsCodeAndIndependentSchema() {
        assertThat(writer.nullableColumns()).containsExactly("logistics_code");
        assertThat(writer.schema()).isEqualTo(OdsMeituanDeliveryRow.SCHEMA);
        assertThat(writer.schema().storageProfileId()).isEqualTo("doris-example-meituan-delivery-v1");
    }

    @Test
    void shouldParseOriginalStatusAndMapNullLogisticsCode() {
        OdsMeituanDeliveryRow row = (OdsMeituanDeliveryRow) writer.parse(content("null", "20"), IDENTITY);

        assertThat(row.rawLogisticsStatus()).isEqualTo("20");
        assertThat(row.logisticsCode()).isNull();
        assertThat(row.orderId()).isEqualTo("9000000000000000006");
        assertThat(row.taskId()).isEqualTo("task-1");
        assertThat(row.fencingToken()).isEqualTo(7L);
    }

    @Test
    void shouldAcceptEmptyStringAsNullOnlyForLogisticsCode() {
        OdsMeituanDeliveryRow row = (OdsMeituanDeliveryRow) writer.parse(content("\"\"", "20"), IDENTITY);
        assertThat(row.logisticsCode()).isNull();
        assertThat(row.rawLogisticsStatus()).isEqualTo("20");
    }

    @Test
    void shouldRejectNullForRequiredOrderIdentity() {
        String withNullOrderId = content("\"2002\"", "20")
                .replace("\"order_id\":\"9000000000000000006\"", "\"order_id\":null");
        assertThatThrownBy(() -> writer.parse(withNullOrderId, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_DELIVERY_OUTPUT_ROW_FIELD_REQUIRED:order_id");
    }

    @Test
    void shouldRejectAnotherOutputType() {
        String otherType = content("null", "20").replace("ODS_MEITUAN_DELIVERY_V1", "ODS_MEITUAN_ORDER_V1");
        assertThatThrownBy(() -> writer.parse(otherType, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_MEITUAN_DELIVERY_OUTPUT_TYPE_MISMATCH");
    }

    @Test
    void shouldBuildLocatorFromClaimIdentityOnly() {
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/ods_meituan_delivery/task-1/attempt-1/7/3");
    }

    @Test
    void shouldRejectRowOfAnotherOutputTypeOnInsert() {
        CanonicalRow foreign = new com.mtx.dataplatform.contracts.poc.OdsOrderPocRow(
                "task-1", "attempt-1", 7, 3, "ORDER-1", "ref", "v1", "application/json", DIGEST);
        assertThatThrownBy(() -> writer.insert(foreign))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_MEITUAN_DELIVERY_ROW_TYPE_MISMATCH");
    }
}
