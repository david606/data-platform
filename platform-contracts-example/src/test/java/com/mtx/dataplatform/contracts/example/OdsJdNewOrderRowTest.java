package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OdsJdNewOrderRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsJdNewOrderRow row() {
        return new OdsJdNewOrderRow(
                "task-1", "attempt-1", 7, 3,
                "JD20261229001", "32000", "2026-09-01 18:29:58", "newOrder", "jd-test-app-key", "false",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldDeclareIndependentSchema() {
        assertThat(OdsJdNewOrderRow.TABLE).isEqualTo("ods_jd_new_order");
        assertThat(OdsJdNewOrderRow.STORAGE_PROFILE_ID).isEqualTo("doris-example-jd-new-order-v1");
        assertThat(OdsJdNewOrderRow.OUTPUT_TYPE).isEqualTo("ODS_JD_NEW_ORDER_V1");
        assertThat(OdsJdNewOrderRow.NULLABLE_COLUMNS).isEmpty();
        assertThat(OdsJdNewOrderRow.SCHEMA.columnNames()).doesNotContain("order_status", "unified_status");
        assertThat(row().billId()).isEqualTo("JD20261229001");
    }

    @Test
    void shouldRejectBlankBillId() {
        assertThatThrownBy(() -> new OdsJdNewOrderRow(
                "task-1", "attempt-1", 7, 3,
                " ", "32000", "2026-09-01 18:29:58", "newOrder", "jd-test-app-key", "false",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_JD_NEW_ORDER_BILL_ID_INVALID");
    }
}
