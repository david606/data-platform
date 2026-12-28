package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证淘宝闪购 217 观察行的字段校验、可空门店与时间规范化。
 *
 * <p>本契约刻意没有订单状态、金额或商品列。</p>
 */
class OdsTaobaoShangouOrderRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsTaobaoShangouOrderRow row() {
        return new OdsTaobaoShangouOrderRow(
                "task-1", "attempt-1", 7, 3,
                "217", "8097180360010136914", "10001", "S2", "third-217",
                "1000",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldKeepVerifiedObservationFieldsAndNormalizeSecondTimestamp() {
        OdsTaobaoShangouOrderRow observation = row();

        assertThat(observation.callbackType()).isEqualTo("217");
        assertThat(observation.orderId()).isEqualTo("8097180360010136914");
        assertThat(observation.sourceAppId()).isEqualTo("10001");
        assertThat(observation.shopId()).isEqualTo("S2");
        assertThat(observation.requestId()).isEqualTo("third-217");
        assertThat(observation.sourceEventAt()).isEqualTo("1970-01-01T00:16:40Z");
        assertThat(OdsTaobaoShangouOrderRow.SCHEMA.columnNames())
                .doesNotContain("order_status", "total_price", "goods_list");
    }

    @Test
    void shouldTreatMissingShopIdAsNullInsteadOfDefaultShop() {
        OdsTaobaoShangouOrderRow missingShop = new OdsTaobaoShangouOrderRow(
                "task-1", "attempt-1", 7, 3,
                "217", "8097180360010136914", "10001", null, "third-217",
                "1000",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);

        assertThat(missingShop.shopId()).isNull();
        assertThat(OdsTaobaoShangouOrderRow.normalizeNullableText("  ", "shop_id", 64)).isNull();
        assertThat(missingShop.contentDigest()).isNotEqualTo(row().contentDigest());
    }

    @Test
    void shouldNormalizeMillisecondTimestampWithTheSameBoundAsLegacyCodec() {
        assertThat(OdsTaobaoShangouOrderRow.normalizeInstant("10000000000", "source_event_at", false))
                .isEqualTo("1970-04-26T17:46:40Z");
        assertThat(OdsTaobaoShangouOrderRow.normalizeInstant("9999999999", "source_event_at", false))
                .isEqualTo("2286-11-20T17:46:39Z");
    }

    @Test
    void shouldRejectNon217CallbackType() {
        assertThatThrownBy(() -> new OdsTaobaoShangouOrderRow(
                "task-1", "attempt-1", 7, 3,
                "12", "8097180360010136914", "10001", "S2", "third-217",
                "1000",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_TAOBAO_SHANGOU_ORDER_CALLBACK_TYPE_INVALID");
    }

    @Test
    void shouldRejectNullForRequiredOrderIdentity() {
        assertThatThrownBy(() -> new OdsTaobaoShangouOrderRow(
                "task-1", "attempt-1", 7, 3,
                "217", null, "10001", "S2", "third-217",
                "1000",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldDeclareSchemaConsistentlyWithPhysicalTable() {
        assertThat(OdsTaobaoShangouOrderRow.TABLE).isEqualTo("ods_taobao_shangou_order");
        assertThat(OdsTaobaoShangouOrderRow.STORAGE_PROFILE_ID)
                .isEqualTo("doris-example-taobao-shangou-order-v1");
        assertThat(OdsTaobaoShangouOrderRow.OUTPUT_TYPE).isEqualTo("ODS_TAOBAO_SHANGOU_ORDER_V1");
        assertThat(OdsTaobaoShangouOrderRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsMeituanOrderRow.STORAGE_PROFILE_ID);
        assertThat(OdsTaobaoShangouOrderRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsMeituanMealRow.STORAGE_PROFILE_ID);
        assertThat(OdsTaobaoShangouOrderRow.SCHEMA.columnNames()).containsExactly(
                "task_id", "attempt_id", "fencing_token", "claim_generation",
                "callback_type", "order_id", "source_app_id", "shop_id", "request_id",
                "source_event_at", "input_ref", "input_version", "input_content_type",
                "raw_payload_sha256");
    }

    @Test
    void shouldMarkOnlyShopIdNullable() {
        List<String> nullableColumns = OdsTaobaoShangouOrderRow.SCHEMA.columns().stream()
                .filter(column -> column.nullable())
                .map(column -> column.name())
                .toList();
        assertThat(nullableColumns).containsExactly("shop_id");
        assertThat(OdsTaobaoShangouOrderRow.NULLABLE_COLUMNS)
                .containsExactlyInAnyOrderElementsOf(nullableColumns);
        assertThat(OdsTaobaoShangouOrderRow.SCHEMA.columns().stream()
                .filter(column -> column.key())
                .map(column -> column.name()))
                .containsExactly("task_id", "attempt_id", "fencing_token", "claim_generation");
    }

    @Test
    void shouldProduceStableDigest() {
        assertThat(row().contentDigest()).isEqualTo(row().contentDigest());
        assertThat(row().contentDigest()).matches("[0-9a-f]{64}");
    }
}
