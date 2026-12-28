package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证美团退款观察行的字段校验、可空金额与摘要稳定性。
 *
 * <p>本契约刻意没有支付交易号、到账状态列：缺列比空列更能防止误用。</p>
 */
class OdsMeituanRefundRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsMeituanRefundRow row() {
        return new OdsMeituanRefundRow(
                "task-1", "attempt-1", 7, 3,
                "refund", "80000000001", "9000000000000000012", "10001", "2000011",
                "part", "2", "7.17",
                "2026-12-06T06:35:30Z", "2026-12-06T06:35:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldNormalizeNullableAmountAndTreatBlankAsNullNotZero() {
        assertThat(OdsMeituanRefundRow.normalizeNullableAmount("7.1", "refund_amount_yuan"))
                .isEqualTo("7.10");
        assertThat(OdsMeituanRefundRow.normalizeNullableAmount("7.17", "refund_amount_yuan"))
                .isEqualTo("7.17");
        assertThat(OdsMeituanRefundRow.normalizeNullableAmount("  ", "refund_amount_yuan")).isNull();
        assertThat(OdsMeituanRefundRow.normalizeNullableAmount(null, "refund_amount_yuan")).isNull();
    }

    @Test
    void shouldRejectNegativeOverPreciseOrOversizedAmount() {
        assertThatThrownBy(() -> OdsMeituanRefundRow.normalizeAmount("-1.00", "refund_amount_yuan"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_REFUND_AMOUNT_NEGATIVE");
        assertThatThrownBy(() -> OdsMeituanRefundRow.normalizeAmount("1.005", "refund_amount_yuan"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_REFUND_AMOUNT_SCALE_EXCEEDED");
    }

    @Test
    void shouldDistinguishNullAmountFromZeroAmount() {
        OdsMeituanRefundRow zero = new OdsMeituanRefundRow(
                "task-1", "attempt-1", 7, 3,
                "refund", "80000000001", "9000000000000000012", "10001", "2000011",
                "part", "2", "0.00",
                "2026-12-06T06:35:30Z", "2026-12-06T06:35:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
        OdsMeituanRefundRow missing = new OdsMeituanRefundRow(
                "task-1", "attempt-1", 7, 3,
                "refund", "80000000001", "9000000000000000012", "10001", "2000011",
                "part", "2", null,
                "2026-12-06T06:35:30Z", "2026-12-06T06:35:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);

        assertThat(missing.refundAmountYuan()).isNull();
        assertThat(zero.refundAmountYuan()).isEqualTo("0.00");
        assertThat(missing.contentDigest()).isNotEqualTo(zero.contentDigest());
    }

    @Test
    void shouldKeepAgreeAsOriginalNotifyTypeNotArrival() {
        OdsMeituanRefundRow agree = new OdsMeituanRefundRow(
                "task-1", "attempt-1", 7, 3,
                "refund", "80000000001", "9000000000000000012", "10001", "2000011",
                "agree", "2", "7.17",
                "2026-12-06T06:35:30Z", "2026-12-06T06:35:30Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);

        assertThat(agree.rawNotifyType()).isEqualTo("agree");
        assertThat(agree.rawNotifyType()).isNotEqualTo("arrived");
        assertThat(OdsMeituanRefundRow.SCHEMA.columnNames())
                .doesNotContain("payment_transaction_id", "original_payment_transaction_id",
                        "arrival_status", "refund_status");
    }

    @Test
    void shouldRejectNullForRequiredRefundIdentity() {
        assertThatThrownBy(() -> new OdsMeituanRefundRow(
                "task-1", "attempt-1", 7, 3,
                "refund", null, "9000000000000000012", "10001", "2000011",
                "part", "2", "7.17",
                "2026-12-06T06:35:30Z", "2026-12-06T06:35:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldDeclareSchemaConsistentlyWithPhysicalTable() {
        assertThat(OdsMeituanRefundRow.TABLE).isEqualTo("ods_meituan_refund");
        assertThat(OdsMeituanRefundRow.STORAGE_PROFILE_ID).isEqualTo("doris-example-meituan-refund-v1");
        assertThat(OdsMeituanRefundRow.OUTPUT_TYPE).isEqualTo("ODS_MEITUAN_REFUND_V1");
        assertThat(OdsMeituanRefundRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsMeituanOrderRow.STORAGE_PROFILE_ID);
        assertThat(OdsMeituanRefundRow.SCHEMA.columnNames()).containsExactly(
                "task_id", "attempt_id", "fencing_token", "claim_generation",
                "callback_type", "refund_id", "order_id", "source_app_id", "poi_code",
                "raw_notify_type", "raw_res_type", "refund_amount_yuan",
                "refund_created_at", "source_event_at",
                "input_ref", "input_version", "input_content_type", "raw_payload_sha256");
    }

    @Test
    void shouldMarkExactlyRefundAmountNullable() {
        List<String> nullableColumns = OdsMeituanRefundRow.SCHEMA.columns().stream()
                .filter(column -> column.nullable())
                .map(column -> column.name())
                .toList();
        assertThat(nullableColumns).containsExactly("refund_amount_yuan");
        assertThat(OdsMeituanRefundRow.NULLABLE_COLUMNS).containsExactly("refund_amount_yuan");
        assertThat(OdsMeituanRefundRow.SCHEMA.columns().stream()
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
