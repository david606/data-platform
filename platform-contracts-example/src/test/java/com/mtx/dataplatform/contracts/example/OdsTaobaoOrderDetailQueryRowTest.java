package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OdsTaobaoOrderDetailQueryRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsTaobaoOrderDetailQueryRow row() {
        return new OdsTaobaoOrderDetailQueryRow(
                "task-query-1", "attempt-1", 7, 3,
                "8097180360010136914", "8097180360010136914:217:1000", "third-217", "10001",
                "getOrder", "2026-12-29T06:00:00Z", "200",
                "{\"id\":\"8097180360010136914\"}", DIGEST,
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldKeepQueryObservationWithoutInferredOrderFields() {
        OdsTaobaoOrderDetailQueryRow observation = row();
        assertThat(observation.orderId()).isEqualTo("8097180360010136914");
        assertThat(observation.triggerSourceEventId()).isEqualTo("8097180360010136914:217:1000");
        assertThat(observation.queryAction()).isEqualTo("getOrder");
        assertThat(observation.queryResponseJson()).contains("8097180360010136914");
        assertThat(OdsTaobaoOrderDetailQueryRow.SCHEMA.columnNames())
                .doesNotContain("order_status", "total_price", "goods_list");
        assertThat(OdsTaobaoOrderDetailQueryRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsTaobaoShangouOrderRow.STORAGE_PROFILE_ID);
        assertThat(OdsTaobaoOrderDetailQueryRow.TABLE)
                .isNotEqualTo(OdsTaobaoShangouOrderRow.TABLE);
    }

    @Test
    void shouldRejectNonGetOrderAction() {
        assertThatThrownBy(() -> new OdsTaobaoOrderDetailQueryRow(
                "task-query-1", "attempt-1", 7, 3,
                "8097180360010136914", "8097180360010136914:217:1000", "third-217", "10001",
                "queryRefundFoodInfos", "2026-12-29T06:00:00Z", "200",
                "{}", DIGEST, "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_TAOBAO_ORDER_DETAIL_QUERY_QUERY_ACTION_INVALID");
    }
}
