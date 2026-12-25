package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证美团订单行的字段校验、金额/时间规范化、可空语义与摘要稳定性。
 *
 * <p>重点保护四条易错规则：</p>
 * <ol>
 *   <li>金额必须规范化后再算摘要，且拒绝负数与超过 2 位小数；</li>
 *   <li>可空列 {@code null} 与空串必须区分，空串不被接受；</li>
 *   <li>时间统一收敛到 ISO-8601 UTC，同一时刻只有一种字节表示；</li>
 *   <li>非空列传 {@code null} 仍被拒绝，可空声明没有扩大到订单必备事实。</li>
 * </ol>
 */
class OdsMeituanOrderRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsMeituanOrderRow row() {
        return new OdsMeituanOrderRow(
                "task-1", "attempt-1", 7, 3,
                "441", "9000000000000000001", "10001", "2000001", "示例门店",
                "2", "2",
                "17.25", "33.45", "3.70",
                1725L, 1299L, 370L, 456L,
                4,
                "2026-12-22T00:03:23Z", "2026-12-22T00:03:35Z", "2026-12-22T00:03:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldNormalizeAmountToTwoDecimals() {
        assertThat(OdsMeituanOrderRow.normalizeAmount("17.2", "total_amount_yuan")).isEqualTo("17.20");
        assertThat(OdsMeituanOrderRow.normalizeAmount("17.25", "total_amount_yuan")).isEqualTo("17.25");
        assertThat(OdsMeituanOrderRow.normalizeAmount("17.250", "total_amount_yuan")).isEqualTo("17.25");
        assertThat(OdsMeituanOrderRow.normalizeAmount(" 0 ", "total_amount_yuan")).isEqualTo("0.00");
    }

    @Test
    void shouldRejectNegativeOverPreciseOrOversizedAmount() {
        assertThatThrownBy(() -> OdsMeituanOrderRow.normalizeAmount("-1.00", "total_amount_yuan"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_AMOUNT_NEGATIVE");
        assertThatThrownBy(() -> OdsMeituanOrderRow.normalizeAmount("1.005", "total_amount_yuan"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_AMOUNT_SCALE_EXCEEDED");
        assertThatThrownBy(() -> OdsMeituanOrderRow.normalizeAmount("not-a-number", "total_amount_yuan"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_AMOUNT_INVALID");
        assertThatThrownBy(() -> OdsMeituanOrderRow.normalizeAmount("10000000000000000.00", "total_amount_yuan"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_AMOUNT_TOO_LARGE");
    }

    @Test
    void shouldNormalizeEpochSecondsAndIsoTextToTheSameInstant() {
        String fromEpoch = OdsMeituanOrderRow.normalizeInstant("1796539403", "order_created_at", false);
        String fromIso = OdsMeituanOrderRow.normalizeInstant(fromEpoch, "order_created_at", false);

        // 幂等：重试与读回时传入已规范化文本，必须得到同一表示。
        assertThat(fromIso).isEqualTo(fromEpoch);
        assertThat(fromEpoch).isEqualTo("2026-12-06T06:43:23Z");
    }

    @Test
    void shouldAllowNullOnlyForNullableTimestamp() {
        assertThat(OdsMeituanOrderRow.normalizeInstant(null, "source_updated_at", true)).isNull();
        assertThatThrownBy(() -> OdsMeituanOrderRow.normalizeInstant(null, "order_created_at", false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_TIMESTAMP_REQUIRED");
        assertThatThrownBy(() -> OdsMeituanOrderRow.normalizeInstant("not-a-time", "order_created_at", false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_TIMESTAMP_INVALID");
    }

    @Test
    void shouldProduceStableDigestAndDistinguishNullFromEmptyString() {
        assertThat(row().contentDigest()).isEqualTo(row().contentDigest());
        assertThat(row().contentDigest()).matches("[0-9a-f]{64}");

        OdsMeituanOrderRow withNullPoi = new OdsMeituanOrderRow(
                "task-1", "attempt-1", 7, 3,
                "441", "9000000000000000001", "10001", "2000001", null,
                "2", "2", "17.25", "33.45", "3.70",
                1725L, 1299L, 370L, 456L, 4,
                "2026-12-22T00:03:23Z", "2026-12-22T00:03:35Z", "2026-12-22T00:03:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);

        // 可空列为 NULL 的行必须可构造且摘要稳定。
        assertThat(withNullPoi.contentDigest()).isEqualTo(withNullPoi.contentDigest());
        // 与有值的行摘要不同（NULL 参与编码，不被忽略）。
        assertThat(withNullPoi.contentDigest()).isNotEqualTo(row().contentDigest());
    }

    @Test
    void shouldDistinguishNullCentFromZeroCent() {
        OdsMeituanOrderRow zeroCent = new OdsMeituanOrderRow(
                "task-1", "attempt-1", 7, 3,
                "441", "9000000000000000001", "10001", "2000001", "示例门店",
                "2", "2", "17.25", "33.45", "3.70",
                0L, 1299L, 370L, 456L, 4,
                "2026-12-22T00:03:23Z", "2026-12-22T00:03:35Z", "2026-12-22T00:03:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
        OdsMeituanOrderRow nullCent = new OdsMeituanOrderRow(
                "task-1", "attempt-1", 7, 3,
                "441", "9000000000000000001", "10001", "2000001", "示例门店",
                "2", "2", "17.25", "33.45", "3.70",
                null, 1299L, 370L, 456L, 4,
                "2026-12-22T00:03:23Z", "2026-12-22T00:03:35Z", "2026-12-22T00:03:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);

        // 「来源未提供」(NULL) 与「来源给了 0」必须是不同事实。
        assertThat(nullCent.contentDigest()).isNotEqualTo(zeroCent.contentDigest());
    }

    @Test
    void shouldRejectBlankOptionalTextInsteadOfTreatingItAsNull() {
        // 空串是「存在但为空」，与 NULL 语义不同，必须拒绝而不是静默当 NULL。
        assertThatThrownBy(() -> new OdsMeituanOrderRow(
                "task-1", "attempt-1", 7, 3,
                "441", "9000000000000000001", "10001", "2000001", "  ",
                "2", "2", "17.25", "33.45", "3.70",
                1725L, 1299L, 370L, 456L, 4,
                "2026-12-22T00:03:23Z", "2026-12-22T00:03:35Z", "2026-12-22T00:03:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_POI_NAME_INVALID");
    }

    @Test
    void shouldRejectNullForRequiredOrderFacts() {
        assertThatThrownBy(() -> new OdsMeituanOrderRow(
                "task-1", "attempt-1", 7, 3,
                "441", "9000000000000000001", "10001", "2000001", "示例门店",
                null, "2", "17.25", "33.45", "3.70",
                1725L, 1299L, 370L, 456L, 4,
                "2026-12-22T00:03:23Z", "2026-12-22T00:03:35Z", "2026-12-22T00:03:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldRejectNegativeCentsAndClaimIdentity() {
        assertThatThrownBy(() -> new OdsMeituanOrderRow(
                "task-1", "attempt-1", 7, 3,
                "441", "9000000000000000001", "10001", "2000001", "示例门店",
                "2", "2", "17.25", "33.45", "3.70",
                -1L, 1299L, 370L, 456L, 4,
                "2026-12-22T00:03:23Z", "2026-12-22T00:03:35Z", "2026-12-22T00:03:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_ONLINE_PAYMENT_CENT_INVALID");

        assertThatThrownBy(() -> new OdsMeituanOrderRow(
                "task-1", "attempt-1", 0, 3,
                "441", "9000000000000000001", "10001", "2000001", "示例门店",
                "2", "2", "17.25", "33.45", "3.70",
                1725L, 1299L, 370L, 456L, 4,
                "2026-12-22T00:03:23Z", "2026-12-22T00:03:35Z", "2026-12-22T00:03:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_CLAIM_IDENTITY_INVALID");
    }

    @Test
    void shouldDeclareSchemaConsistentlyWithPhysicalTable() {
        assertThat(OdsMeituanOrderRow.TABLE).isEqualTo("ods_meituan_order");
        assertThat(OdsMeituanOrderRow.STORAGE_PROFILE_ID).isEqualTo("doris-example-meituan-order-v1");
        assertThat(OdsMeituanOrderRow.schemaDigest()).isEqualTo(OdsMeituanOrderRow.SCHEMA.schemaDigest());
        assertThat(OdsMeituanOrderRow.SCHEMA.columnNames()).containsExactly(
                "task_id", "attempt_id", "fencing_token", "claim_generation",
                "callback_type", "order_id", "source_app_id", "poi_code", "poi_name",
                "raw_status", "raw_pay_type",
                "total_amount_yuan", "original_amount_yuan", "shipping_fee_yuan",
                "online_payment_cent", "poi_receive_cent",
                "logistics_fee_cent", "platform_service_fee_cent",
                "item_count", "order_created_at", "source_event_at", "source_updated_at",
                "input_ref", "input_version", "input_content_type", "raw_payload_sha256");
    }

    @Test
    void shouldMarkExactlyTheDeclaredColumnsNullableInSchema() {
        List<String> nullableColumns = OdsMeituanOrderRow.SCHEMA.columns().stream()
                .filter(column -> column.nullable())
                .map(column -> column.name())
                .sorted()
                .toList();

        // Schema 可空声明必须与 NULLABLE_COLUMNS 完全一致，否则 DESC 核验会失败。
        assertThat(nullableColumns).containsExactlyElementsOf(
                OdsMeituanOrderRow.NULLABLE_COLUMNS.stream().sorted().toList());
        // Claim 四元组永远是 KEY 且不可空。
        assertThat(OdsMeituanOrderRow.SCHEMA.columns().stream()
                .filter(column -> column.key())
                .map(column -> column.name()))
                .containsExactly("task_id", "attempt_id", "fencing_token", "claim_generation");
        assertThat(OdsMeituanOrderRow.SCHEMA.columns().stream()
                .filter(column -> column.key() && column.nullable()))
                .isEmpty();
    }
}
