package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OdsFuiouPaymentPushRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsFuiouPaymentPushRow success() {
        return new OdsFuiouPaymentPushRow(
                "task-1", "attempt-1", 7, 3,
                "REDACTED_PAY_SSN", "2026-01-01 12:00:00", "REDACTED_MCHNT", "1",
                null, null, null, "true", "[{\"custAcntTp\":\"G\"}]", "1500", "0",
                "{\"paySsn\":\"REDACTED_PAY_SSN\"}",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldDeclareIndependentSchema() {
        assertThat(OdsFuiouPaymentPushRow.TABLE).isEqualTo("ods_fuiou_payment_push");
        assertThat(OdsFuiouPaymentPushRow.TABLE).isNotEqualTo(OdsFuiouOrderPushRow.TABLE);
        assertThat(OdsFuiouPaymentPushRow.STORAGE_PROFILE_ID)
                .isEqualTo("doris-example-fuiou-payment-push-v1");
        assertThat(OdsFuiouPaymentPushRow.OUTPUT_TYPE).isEqualTo("ODS_FUIOU_PAYMENT_PUSH_V1");
        assertThat(OdsFuiouPaymentPushRow.NULLABLE_COLUMNS)
                .containsExactlyInAnyOrder("source_pay_ssn", "refund_tm", "refund_amt");
        assertThat(success().payState()).isEqualTo("1");
        assertThat(success().fySettle()).isEqualTo("true");
    }

    @Test
    void shouldRejectBlankPaySsn() {
        assertThatThrownBy(() -> new OdsFuiouPaymentPushRow(
                "task-1", "attempt-1", 7, 3,
                " ", "2026-01-01 12:00:00", "REDACTED_MCHNT", "1",
                null, null, null, "true", "[]", "1500", "0", "{}",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_FUIOU_PAYMENT_PUSH_PAY_SSN_INVALID");
    }
}
