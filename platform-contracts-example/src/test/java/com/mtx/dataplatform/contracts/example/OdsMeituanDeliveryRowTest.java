package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证美团配送观察行的字段校验、可空 logistics_code 与来源原值保留。
 *
 * <p>本契约刻意没有配送员姓名、手机号、骑手 userid 或标准履约状态列。</p>
 */
class OdsMeituanDeliveryRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsMeituanDeliveryRow row() {
        return new OdsMeituanDeliveryRow(
                "task-1", "attempt-1", 7, 3,
                "440", "9000000000000000006", "10001", "2000005",
                "20", "2002",
                "2026-12-06T06:43:30Z", "2026-12-06T06:43:30Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldTreatBlankLogisticsCodeAsNullNotDefault() {
        assertThat(OdsMeituanDeliveryRow.normalizeNullableText("2002", "logistics_code", 32))
                .isEqualTo("2002");
        assertThat(OdsMeituanDeliveryRow.normalizeNullableText("02002", "logistics_code", 32))
                .isEqualTo("02002");
        assertThat(OdsMeituanDeliveryRow.normalizeNullableText("  ", "logistics_code", 32)).isNull();
        assertThat(OdsMeituanDeliveryRow.normalizeNullableText(null, "logistics_code", 32)).isNull();
    }

    @Test
    void shouldDistinguishNullLogisticsCodeFromPresentValue() {
        OdsMeituanDeliveryRow present = row();
        OdsMeituanDeliveryRow missing = new OdsMeituanDeliveryRow(
                "task-1", "attempt-1", 7, 3,
                "440", "9000000000000000006", "10001", "2000005",
                "20", null,
                "2026-12-06T06:43:30Z", "2026-12-06T06:43:30Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);

        assertThat(missing.logisticsCode()).isNull();
        assertThat(present.logisticsCode()).isEqualTo("2002");
        assertThat(missing.contentDigest()).isNotEqualTo(present.contentDigest());
    }

    @Test
    void shouldKeepRawLogisticsStatusWithoutMappingToFulfillmentState() {
        OdsMeituanDeliveryRow observed = row();

        assertThat(observed.rawLogisticsStatus()).isEqualTo("20");
        assertThat(observed.rawLogisticsStatus()).isNotEqualTo("DELIVERING");
        assertThat(OdsMeituanDeliveryRow.SCHEMA.columnNames())
                .doesNotContain("dispatcher_name", "dispatcher_mobile", "dispatcher_mobile_end",
                        "dispatcher_id", "fulfillment_status", "standard_delivery_status");
    }

    @Test
    void shouldRejectNullForRequiredOrderIdentity() {
        assertThatThrownBy(() -> new OdsMeituanDeliveryRow(
                "task-1", "attempt-1", 7, 3,
                "440", null, "10001", "2000005",
                "20", "2002",
                "2026-12-06T06:43:30Z", "2026-12-06T06:43:30Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldDeclareSchemaConsistentlyWithPhysicalTable() {
        assertThat(OdsMeituanDeliveryRow.TABLE).isEqualTo("ods_meituan_delivery");
        assertThat(OdsMeituanDeliveryRow.STORAGE_PROFILE_ID).isEqualTo("doris-example-meituan-delivery-v1");
        assertThat(OdsMeituanDeliveryRow.OUTPUT_TYPE).isEqualTo("ODS_MEITUAN_DELIVERY_V1");
        assertThat(OdsMeituanDeliveryRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsMeituanOrderRow.STORAGE_PROFILE_ID);
        assertThat(OdsMeituanDeliveryRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsMeituanRefundRow.STORAGE_PROFILE_ID);
        assertThat(OdsMeituanDeliveryRow.SCHEMA.columnNames()).containsExactly(
                "task_id", "attempt_id", "fencing_token", "claim_generation",
                "callback_type", "order_id", "source_app_id", "poi_code",
                "raw_logistics_status", "logistics_code",
                "logistics_status_at", "source_event_at",
                "input_ref", "input_version", "input_content_type", "raw_payload_sha256");
    }

    @Test
    void shouldMarkExactlyLogisticsCodeNullable() {
        List<String> nullableColumns = OdsMeituanDeliveryRow.SCHEMA.columns().stream()
                .filter(column -> column.nullable())
                .map(column -> column.name())
                .toList();
        assertThat(nullableColumns).containsExactly("logistics_code");
        assertThat(OdsMeituanDeliveryRow.NULLABLE_COLUMNS).containsExactly("logistics_code");
        assertThat(OdsMeituanDeliveryRow.SCHEMA.columns().stream()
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
