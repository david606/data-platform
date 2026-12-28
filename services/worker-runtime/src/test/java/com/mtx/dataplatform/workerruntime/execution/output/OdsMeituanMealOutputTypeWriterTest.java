package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * 验证出餐输出类型把 855 空原因 / 969 缺席列收敛成 NULL，且不改写原文状态。
 */
class OdsMeituanMealOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String DIGEST = "a".repeat(64);

    private final OdsMeituanMealOutputTypeWriter writer =
            new OdsMeituanMealOutputTypeWriter(mock(DorisMeituanMealWriter.class), MAPPER);

    private static String assessmentContent(String reasonJson) {
        return """
                {"output_type":"ODS_MEITUAN_MEAL_V1","rows":[{
                  "callback_type":"855","order_id":"9000000000000000007",
                  "source_app_id":"10001","poi_code":"2000007",
                  "food_done_status":"1","on_time_status":"2",
                  "not_on_time_reason_type":%s,
                  "meal_updated_at":"2026-12-06T06:43:31Z",
                  "raw_source":null,"wm_order_id_view":null,
                  "source_event_at":"2026-12-06T06:43:32Z",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(reasonJson, DIGEST);
    }

    @Test
    void shouldDeclareNullableTypeSpecificColumnsAndIndependentSchema() {
        assertThat(writer.nullableColumns()).containsExactlyInAnyOrder(
                "food_done_status", "on_time_status", "not_on_time_reason_type", "meal_updated_at",
                "raw_source", "wm_order_id_view");
        assertThat(writer.schema()).isEqualTo(OdsMeituanMealRow.SCHEMA);
        assertThat(writer.schema().storageProfileId()).isEqualTo("doris-example-meituan-meal-v1");
    }

    @Test
    void shouldParseOriginalAssessmentStatusAndMapNullReason() {
        OdsMeituanMealRow row = (OdsMeituanMealRow) writer.parse(assessmentContent("null"), IDENTITY);

        assertThat(row.callbackType()).isEqualTo("855");
        assertThat(row.foodDoneStatus()).isEqualTo("1");
        assertThat(row.notOnTimeReasonType()).isNull();
        assertThat(row.rawSource()).isNull();
        assertThat(row.taskId()).isEqualTo("task-1");
        assertThat(row.fencingToken()).isEqualTo(7L);
    }

    @Test
    void shouldAcceptEmptyStringAsNullOnlyForNullableColumns() {
        OdsMeituanMealRow row = (OdsMeituanMealRow) writer.parse(assessmentContent("\"\""), IDENTITY);
        assertThat(row.notOnTimeReasonType()).isNull();
        assertThat(row.foodDoneStatus()).isEqualTo("1");
    }

    @Test
    void shouldParseDoneRowWithoutInventingAssessmentFields() {
        String content = """
                {"output_type":"ODS_MEITUAN_MEAL_V1","rows":[{
                  "callback_type":"969","order_id":"9000000000000011",
                  "source_app_id":"10001","poi_code":"2000009",
                  "food_done_status":null,"on_time_status":null,
                  "not_on_time_reason_type":null,"meal_updated_at":null,
                  "raw_source":"0","wm_order_id_view":"900000000000000009",
                  "source_event_at":"2026-12-06T06:43:28Z",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(DIGEST);
        OdsMeituanMealRow row = (OdsMeituanMealRow) writer.parse(content, IDENTITY);

        assertThat(row.callbackType()).isEqualTo("969");
        assertThat(row.rawSource()).isEqualTo("0");
        assertThat(row.foodDoneStatus()).isNull();
        assertThat(row.mealUpdatedAt()).isNull();
    }

    @Test
    void shouldRejectNullForRequiredOrderIdentity() {
        String withNullOrderId = assessmentContent("null")
                .replace("\"order_id\":\"9000000000000000007\"", "\"order_id\":null");
        assertThatThrownBy(() -> writer.parse(withNullOrderId, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_MEAL_OUTPUT_ROW_FIELD_REQUIRED:order_id");
    }

    @Test
    void shouldRejectAnotherOutputType() {
        String otherType = assessmentContent("null").replace("ODS_MEITUAN_MEAL_V1", "ODS_MEITUAN_ORDER_V1");
        assertThatThrownBy(() -> writer.parse(otherType, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_MEITUAN_MEAL_OUTPUT_TYPE_MISMATCH");
    }

    @Test
    void shouldBuildLocatorFromClaimIdentityOnly() {
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/ods_meituan_meal/task-1/attempt-1/7/3");
    }

    @Test
    void shouldRejectRowOfAnotherOutputTypeOnInsert() {
        CanonicalRow foreign = new com.mtx.dataplatform.contracts.poc.OdsOrderPocRow(
                "task-1", "attempt-1", 7, 3, "ORDER-1", "ref", "v1", "application/json", DIGEST);
        assertThatThrownBy(() -> writer.insert(foreign))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_MEITUAN_MEAL_ROW_TYPE_MISMATCH");
    }
}
