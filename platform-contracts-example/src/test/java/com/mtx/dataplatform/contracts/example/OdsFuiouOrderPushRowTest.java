package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OdsFuiouOrderPushRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsFuiouOrderPushRow row(String orderType) {
        return new OdsFuiouOrderPushRow(
                "task-1", "attempt-1", 7, 3,
                "1000000001", orderType, "1", "1798443730000", "REDACTED",
                "0", "03", "2750", "2750", "1798443729000", "00", "REDACTED",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldKeepRawOrderTypeWithoutBusinessMapping() {
        assertThat(row("01").orderType()).isEqualTo("01");
        assertThat(row("02").orderType()).isEqualTo("02");
        assertThat(row("03").orderType()).isEqualTo("03");
        assertThat(OdsFuiouOrderPushRow.SCHEMA.columnNames())
                .doesNotContain("dine_in_type", "order_status", "unified_status");
        assertThat(row("01").contentDigest()).isNotEqualTo(row("02").contentDigest());
        assertThat(row("02").contentDigest()).isNotEqualTo(row("03").contentDigest());
    }

    @Test
    void shouldDeclareIndependentSchemaNamedOrderPush() {
        assertThat(OdsFuiouOrderPushRow.TABLE).isEqualTo("ods_fuiou_order_push");
        assertThat(OdsFuiouOrderPushRow.TABLE).doesNotContain("dine");
        assertThat(OdsFuiouOrderPushRow.STORAGE_PROFILE_ID)
                .isEqualTo("doris-example-fuiou-order-push-v1");
        assertThat(OdsFuiouOrderPushRow.OUTPUT_TYPE).isEqualTo("ODS_FUIOU_ORDER_PUSH_V1");
        assertThat(OdsFuiouOrderPushRow.NULLABLE_COLUMNS).isEmpty();
        assertThat(OdsFuiouOrderPushRow.SCHEMA.columnNames()).containsExactly(
                "task_id", "attempt_id", "fencing_token", "claim_generation",
                "order_no", "order_type", "push_type", "rec_upd_tm", "mchnt_cd",
                "shop_id", "order_state", "order_amt", "pay_amt", "crt_tm", "channel_type", "pay_ssn",
                "input_ref", "input_version", "input_content_type", "raw_payload_sha256");
    }

    @Test
    void shouldRejectBlankOrderNo() {
        assertThatThrownBy(() -> new OdsFuiouOrderPushRow(
                "task-1", "attempt-1", 7, 3,
                " ", "01", "1", "1798443730000", "REDACTED",
                "0", "03", "2750", "2750", "1798443729000", "00", "REDACTED",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_FUIOU_ORDER_PUSH_ORDER_NO_INVALID");
    }
}
