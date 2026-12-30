package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OdsJdOrderDetailQueryRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsJdOrderDetailQueryRow row() {
        return new OdsJdOrderDetailQueryRow(
                "task-query-1", "attempt-1", 7, 3,
                "JD20261230001", "SIGN1", "2026-09-01 18:29:58", "jd-test-app-key",
                "orderEsQuery", "2026-12-30T06:00:00Z", "200",
                "{\"data\":{\"orderId\":\"JD20261230001\"}}", DIGEST,
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldKeepQueryObservationWithoutInferredOrderFields() {
        OdsJdOrderDetailQueryRow observation = row();
        assertThat(observation.orderId()).isEqualTo("JD20261230001");
        assertThat(observation.queryAction()).isEqualTo("orderEsQuery");
        assertThat(OdsJdOrderDetailQueryRow.SCHEMA.columnNames())
                .doesNotContain("order_status", "order_total_money");
        assertThat(OdsJdOrderDetailQueryRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsJdNewOrderRow.STORAGE_PROFILE_ID);
        assertThat(OdsJdOrderDetailQueryRow.TABLE).isNotEqualTo(OdsJdNewOrderRow.TABLE);
    }

    @Test
    void shouldRejectNonOrderEsQueryAction() {
        assertThatThrownBy(() -> new OdsJdOrderDetailQueryRow(
                "task-query-1", "attempt-1", 7, 3,
                "JD20261230001", "SIGN1", "2026-09-01 18:29:58", "jd-test-app-key",
                "settlement", "2026-12-30T06:00:00Z", "200",
                "{}", DIGEST, "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_JD_ORDER_DETAIL_QUERY_QUERY_ACTION_INVALID");
    }
}
