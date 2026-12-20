package com.mtx.dataplatform.contracts.poc;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证支付观察行的校验、金额规范化与摘要稳定性。
 *
 * <p>重点保护两条易错规则：金额必须先规范化再计算摘要；支付观察不得接受负金额或
 * 超过 2 位小数的值（精度变化会改变业务事实）。</p>
 */
class OdsPaymentPocRowTest {

    private static OdsPaymentPocRow row(String amount) {
        return new OdsPaymentPocRow(
                "task-1", "attempt-1", 7, 3,
                "ORDER-1", "ONLINE", amount, "CNY",
                "ingestion-record/1/raw-payload", "sha256:abc", "application/json", "a".repeat(64));
    }

    @Test
    void shouldNormalizeAmountToTwoDecimals() {
        assertThat(OdsPaymentPocRow.normalizeAmount("12.5")).isEqualTo("12.50");
        assertThat(OdsPaymentPocRow.normalizeAmount("12.50")).isEqualTo("12.50");
        assertThat(OdsPaymentPocRow.normalizeAmount("12.500")).isEqualTo("12.50");
        assertThat(OdsPaymentPocRow.normalizeAmount(" 0 ")).isEqualTo("0.00");
        assertThat(OdsPaymentPocRow.normalizeAmount("100")).isEqualTo("100.00");
    }

    @Test
    void shouldProduceSameDigestForEquivalentAmountFormats() {
        assertThat(row("12.5").contentDigest()).isEqualTo(row("12.50").contentDigest());
        assertThat(row("12.500").contentDigest()).isEqualTo(row("12.50").contentDigest());
    }

    @Test
    void shouldProduceDifferentDigestForDifferentBusinessContent() {
        assertThat(row("12.50").contentDigest()).isNotEqualTo(row("12.51").contentDigest());
        assertThat(row("12.50").contentDigest()).isNotEqualTo(
                new OdsPaymentPocRow("task-1", "attempt-1", 7, 3, "ORDER-2", "ONLINE", "12.50", "CNY",
                        "ingestion-record/1/raw-payload", "sha256:abc", "application/json",
                        "a".repeat(64)).contentDigest());
    }

    @Test
    void shouldRejectNegativeOrOverPreciseAmount() {
        assertThatThrownBy(() -> row("-1.00"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_PAYMENT_AMOUNT_NEGATIVE");
        assertThatThrownBy(() -> row("1.005"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_PAYMENT_AMOUNT_SCALE_EXCEEDED");
        assertThatThrownBy(() -> row("not-a-number"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_PAYMENT_AMOUNT_INVALID");
        assertThatThrownBy(() -> row(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_PAYMENT_AMOUNT_REQUIRED");
    }

    @Test
    void shouldRejectAmountBeyondDeclaredColumnPrecision() {
        assertThatThrownBy(() -> row("10000000000000000.00"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_PAYMENT_AMOUNT_TOO_LARGE");
    }

    @Test
    void shouldRejectInvalidPayTypeAndCurrency() {
        assertThatThrownBy(() -> new OdsPaymentPocRow(
                "task-1", "attempt-1", 7, 3, "ORDER-1", "online", "1.00", "CNY",
                "ref", "v1", "application/json", "a".repeat(64)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_PAYMENT_PAY_TYPE_INVALID");
        assertThatThrownBy(() -> new OdsPaymentPocRow(
                "task-1", "attempt-1", 7, 3, "ORDER-1", "ONLINE", "1.00", "cny",
                "ref", "v1", "application/json", "a".repeat(64)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_PAYMENT_CURRENCY_INVALID");
    }

    @Test
    void shouldRejectClaimIdentityThatIsNotPositive() {
        assertThatThrownBy(() -> new OdsPaymentPocRow(
                "task-1", "attempt-1", 0, 3, "ORDER-1", "ONLINE", "1.00", "CNY",
                "ref", "v1", "application/json", "a".repeat(64)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_PAYMENT_CLAIM_IDENTITY_INVALID");
    }

    @Test
    void shouldDeclareSchemaDigestConsistentlyWithPhysicalTable() {
        assertThat(OdsPaymentPocRow.TABLE).isEqualTo("ods_payment_poc");
        assertThat(OdsPaymentPocRow.STORAGE_PROFILE_ID).isEqualTo("doris-ods-payment-poc-v1");
        assertThat(OdsPaymentPocRow.schemaDigest()).isEqualTo(OdsPaymentPocRow.SCHEMA.schemaDigest());
        assertThat(OdsPaymentPocRow.SCHEMA.columnNames()).containsExactly(
                "task_id", "attempt_id", "fencing_token", "claim_generation",
                "order_id", "pay_type", "amount", "currency",
                "input_ref", "input_version", "input_content_type", "raw_payload_sha256");
    }

    @Test
    void shouldNotCollideWithOdsOrderSchemaDigest() {
        // 支付观察使用独立物理表与独立 Schema Digest；若两者相同，说明列声明复制出错。
        assertThat(OdsPaymentPocRow.schemaDigest()).isNotEqualTo(OdsOrderPocRow.schemaDigest());
        assertThat(OdsPaymentPocRow.OUTPUT_TYPE).isNotEqualTo(OdsOrderPocRow.OUTPUT_TYPE);
        assertThat(OdsPaymentPocRow.STORAGE_PROFILE_ID).isNotEqualTo(OdsOrderPocRow.STORAGE_PROFILE_ID);
    }
}
