package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OdsTaobaoRefundFoodQueryRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsTaobaoRefundFoodQueryRow row() {
        return new OdsTaobaoRefundFoodQueryRow(
                "task-refund-1", "attempt-1", 7, 3,
                "8097180360010136914", "33", "8097180360010136914:33:2000",
                "8097180360010136914:217:1000", "third-33", "10001",
                "queryRefundFoodInfos", 1L, "2026-12-29T08:00:00Z", "200",
                "[{\"uniqueId\":\"synthetic-sku-1\"}]",
                "{\"goodsList\":[{\"uniqueId\":\"synthetic-sku-1\"}]}",
                "httpStatus=200;goodsListPresent=true;goodsListSize=1", DIGEST,
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldKeepCumulativeSnapshotWithoutRefundFacts() {
        OdsTaobaoRefundFoodQueryRow observation = row();
        assertThat(observation.orderId()).isEqualTo("8097180360010136914");
        assertThat(observation.triggerNotifyType()).isEqualTo("33");
        assertThat(observation.queryAction()).isEqualTo("queryRefundFoodInfos");
        assertThat(observation.queryResultSeq()).isEqualTo(1L);
        assertThat(observation.goodsListJson()).contains("uniqueId");
        assertThat(OdsTaobaoRefundFoodQueryRow.SCHEMA.columnNames())
                .doesNotContain("refund_order_id", "refunded_money");
        assertThat(OdsTaobaoRefundFoodQueryRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsTaobaoOrderDetailQueryRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsTaobaoShangouOrderRow.STORAGE_PROFILE_ID);
        assertThat(OdsTaobaoRefundFoodQueryRow.TABLE)
                .isNotEqualTo(OdsTaobaoOrderDetailQueryRow.TABLE);
        assertThat(new OdsTaobaoRefundFoodQueryRow(
                "task-refund-1", "attempt-1", 7, 3,
                "8097180360010136914", "23", "8097180360010136914:23:2000",
                "8097180360010136914:217:1000", "third-23", "10001",
                "queryRefundFoodInfos", 1L, "2026-12-29T08:00:00Z", "200",
                "[{\"uniqueId\":\"synthetic-sku-1\"}]",
                "{\"goodsList\":[{\"uniqueId\":\"synthetic-sku-1\"}]}",
                "httpStatus=200;goodsListPresent=true;goodsListSize=1", DIGEST,
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST)
                .triggerNotifyType()).isEqualTo("23");
    }

    @Test
    void shouldRejectGetOrderAction() {
        assertThatThrownBy(() -> new OdsTaobaoRefundFoodQueryRow(
                "task-refund-1", "attempt-1", 7, 3,
                "8097180360010136914", "33", "8097180360010136914:33:2000",
                "8097180360010136914:217:1000", "third-33", "10001",
                "getOrder", 1L, "2026-12-29T08:00:00Z", "200",
                "[]", "{}", "httpStatus=200;goodsListPresent=false;goodsListSize=0", DIGEST,
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_TAOBAO_REFUND_FOOD_QUERY_QUERY_ACTION_INVALID");
    }
}
