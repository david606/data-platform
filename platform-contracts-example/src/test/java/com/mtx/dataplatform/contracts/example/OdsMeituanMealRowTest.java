package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证美团出餐观察行的字段校验、855/969 独立保存与可空列语义。
 *
 * <p>本契约刻意没有履约状态、出餐完成时间账本或跨通知排序列。</p>
 */
class OdsMeituanMealRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static OdsMeituanMealRow assessmentRow() {
        return new OdsMeituanMealRow(
                "task-1", "attempt-1", 7, 3,
                "855", "9000000000000000007", "10001", "2000007",
                "1", "2", null, "2026-12-06T06:43:31Z",
                null, null, "2026-12-06T06:43:32Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    private static OdsMeituanMealRow doneRow() {
        return new OdsMeituanMealRow(
                "task-2", "attempt-1", 7, 3,
                "969", "9000000000000011", "10001", "2000009",
                null, null, null, null,
                "0", "900000000000000009", "2026-12-06T06:43:28Z",
                "ingestion-record/2/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void shouldTreatBlankNotOnTimeReasonAsNullNotZero() {
        assertThat(OdsMeituanMealRow.normalizeNullableText("1", "not_on_time_reason_type", 32))
                .isEqualTo("1");
        assertThat(OdsMeituanMealRow.normalizeNullableText("  ", "not_on_time_reason_type", 32)).isNull();
        assertThat(OdsMeituanMealRow.normalizeNullableText(null, "not_on_time_reason_type", 32)).isNull();
    }

    @Test
    void shouldKeepAssessmentAndDoneAsIndependentObservations() {
        OdsMeituanMealRow assessment = assessmentRow();
        OdsMeituanMealRow done = doneRow();

        assertThat(assessment.callbackType()).isEqualTo("855");
        assertThat(assessment.foodDoneStatus()).isEqualTo("1");
        assertThat(assessment.onTimeStatus()).isEqualTo("2");
        assertThat(assessment.notOnTimeReasonType()).isNull();
        assertThat(assessment.rawSource()).isNull();
        assertThat(assessment.wmOrderIdView()).isNull();

        assertThat(done.callbackType()).isEqualTo("969");
        assertThat(done.rawSource()).isEqualTo("0");
        assertThat(done.rawSource()).isNotEqualTo("PLATFORM");
        assertThat(done.wmOrderIdView()).isEqualTo("900000000000000009");
        assertThat(done.foodDoneStatus()).isNull();
        assertThat(done.onTimeStatus()).isNull();
        assertThat(assessment.contentDigest()).isNotEqualTo(done.contentDigest());
        assertThat(OdsMeituanMealRow.SCHEMA.columnNames())
                .doesNotContain("fulfillment_status", "meal_done_at", "standard_meal_status");
    }

    @Test
    void shouldTreatMissingUpdateTimeAsNullInsteadOfInventedCompletionTime() {
        OdsMeituanMealRow missingUpdateTime = new OdsMeituanMealRow(
                "task-1", "attempt-1", 7, 3,
                "855", "9000000000000000007", "10001", "2000007",
                "1", "2", null, null,
                null, null, "2026-12-06T06:43:32Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);

        assertThat(missingUpdateTime.mealUpdatedAt()).isNull();
        assertThat(assessmentRow().mealUpdatedAt()).isEqualTo("2026-12-06T06:43:31Z");
        assertThat(missingUpdateTime.contentDigest()).isNotEqualTo(assessmentRow().contentDigest());
    }

    @Test
    void shouldRejectNullForRequiredOrderIdentity() {
        assertThatThrownBy(() -> new OdsMeituanMealRow(
                "task-1", "attempt-1", 7, 3,
                "855", null, "10001", "2000007",
                "1", "2", null, "2026-12-06T06:43:31Z",
                null, null, "2026-12-06T06:43:32Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldDeclareSchemaConsistentlyWithPhysicalTable() {
        assertThat(OdsMeituanMealRow.TABLE).isEqualTo("ods_meituan_meal");
        assertThat(OdsMeituanMealRow.STORAGE_PROFILE_ID).isEqualTo("doris-example-meituan-meal-v1");
        assertThat(OdsMeituanMealRow.OUTPUT_TYPE).isEqualTo("ODS_MEITUAN_MEAL_V1");
        assertThat(OdsMeituanMealRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsMeituanOrderRow.STORAGE_PROFILE_ID);
        assertThat(OdsMeituanMealRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsMeituanDeliveryRow.STORAGE_PROFILE_ID);
        assertThat(OdsMeituanMealRow.SCHEMA.columnNames()).containsExactly(
                "task_id", "attempt_id", "fencing_token", "claim_generation",
                "callback_type", "order_id", "source_app_id", "poi_code",
                "food_done_status", "on_time_status", "not_on_time_reason_type", "meal_updated_at",
                "raw_source", "wm_order_id_view", "source_event_at",
                "input_ref", "input_version", "input_content_type", "raw_payload_sha256");
    }

    @Test
    void shouldMarkExactlyTypeSpecificColumnsNullable() {
        List<String> nullableColumns = OdsMeituanMealRow.SCHEMA.columns().stream()
                .filter(column -> column.nullable())
                .map(column -> column.name())
                .toList();
        assertThat(nullableColumns).containsExactly(
                "food_done_status", "on_time_status", "not_on_time_reason_type", "meal_updated_at",
                "raw_source", "wm_order_id_view");
        assertThat(OdsMeituanMealRow.NULLABLE_COLUMNS).containsExactlyInAnyOrderElementsOf(nullableColumns);
        assertThat(OdsMeituanMealRow.SCHEMA.columns().stream()
                .filter(column -> column.key())
                .map(column -> column.name()))
                .containsExactly("task_id", "attempt_id", "fencing_token", "claim_generation");
    }

    @Test
    void shouldProduceStableDigest() {
        assertThat(assessmentRow().contentDigest()).isEqualTo(assessmentRow().contentDigest());
        assertThat(assessmentRow().contentDigest()).matches("[0-9a-f]{64}");
        assertThat(doneRow().contentDigest()).isEqualTo(doneRow().contentDigest());
    }
}
