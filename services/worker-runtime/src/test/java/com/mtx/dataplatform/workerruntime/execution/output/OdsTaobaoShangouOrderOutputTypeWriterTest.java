package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * 验证淘宝 217 输出类型把缺失 shop_id 收敛成 NULL，且不改写订单号。
 */
class OdsTaobaoShangouOrderOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String DIGEST = "a".repeat(64);

    private final OdsTaobaoShangouOrderOutputTypeWriter writer =
            new OdsTaobaoShangouOrderOutputTypeWriter(mock(DorisTaobaoShangouOrderWriter.class), MAPPER);

    private static String content(String shopJson) {
        return """
                {"output_type":"ODS_TAOBAO_SHANGOU_ORDER_V1","rows":[{
                  "callback_type":"217","order_id":"8097180360010136914",
                  "source_app_id":"10001","shop_id":%s,"request_id":"third-217",
                  "source_event_at":"1970-01-01T00:16:40Z",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(shopJson, DIGEST);
    }

    @Test
    void shouldDeclareNullableShopIdAndIndependentSchema() {
        assertThat(writer.nullableColumns()).containsExactly("shop_id");
        assertThat(writer.schema()).isEqualTo(OdsTaobaoShangouOrderRow.SCHEMA);
        assertThat(writer.schema().storageProfileId())
                .isEqualTo("doris-example-taobao-shangou-order-v1");
    }

    @Test
    void shouldParseVerifiedObservationAndKeepShopId() {
        OdsTaobaoShangouOrderRow row = (OdsTaobaoShangouOrderRow) writer.parse(content("\"S2\""), IDENTITY);

        assertThat(row.callbackType()).isEqualTo("217");
        assertThat(row.orderId()).isEqualTo("8097180360010136914");
        assertThat(row.shopId()).isEqualTo("S2");
        assertThat(row.taskId()).isEqualTo("task-1");
        assertThat(row.fencingToken()).isEqualTo(7L);
    }

    @Test
    void shouldAcceptNullAndEmptyStringAsNullOnlyForShopId() {
        assertThat(((OdsTaobaoShangouOrderRow) writer.parse(content("null"), IDENTITY)).shopId())
                .isNull();
        assertThat(((OdsTaobaoShangouOrderRow) writer.parse(content("\"\""), IDENTITY)).shopId())
                .isNull();
    }

    @Test
    void shouldRejectNullForRequiredOrderIdentity() {
        String withNullOrderId = content("\"S2\"")
                .replace("\"order_id\":\"8097180360010136914\"", "\"order_id\":null");
        assertThatThrownBy(() -> writer.parse(withNullOrderId, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_TAOBAO_SHANGOU_ORDER_OUTPUT_ROW_FIELD_REQUIRED:order_id");
    }

    @Test
    void shouldRejectAnotherOutputType() {
        String otherType = content("\"S2\"")
                .replace("ODS_TAOBAO_SHANGOU_ORDER_V1", "ODS_MEITUAN_ORDER_V1");
        assertThatThrownBy(() -> writer.parse(otherType, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_TAOBAO_SHANGOU_ORDER_OUTPUT_TYPE_MISMATCH");
    }

    @Test
    void shouldBuildLocatorFromClaimIdentityOnly() {
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/ods_taobao_shangou_order/task-1/attempt-1/7/3");
    }

    @Test
    void shouldRejectRowOfAnotherOutputTypeOnInsert() {
        CanonicalRow foreign = new com.mtx.dataplatform.contracts.poc.OdsOrderPocRow(
                "task-1", "attempt-1", 7, 3, "ORDER-1", "ref", "v1", "application/json", DIGEST);
        assertThatThrownBy(() -> writer.insert(foreign))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_TAOBAO_SHANGOU_ORDER_ROW_TYPE_MISMATCH");
    }
}
