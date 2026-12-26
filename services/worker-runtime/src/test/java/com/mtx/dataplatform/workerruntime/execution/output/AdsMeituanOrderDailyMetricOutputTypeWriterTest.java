package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter.ClaimIdentity;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AdsMeituanOrderDailyMetricOutputTypeWriter} 的单元测试。
 *
 * <p>覆盖：Claim 身份注入、严格列集（多一列/少一列均拒绝）、{@code output_type} 不匹配拒绝、
 * 非文本值拒绝、计数为负拒绝、恒等式不成立拒绝、Locator 形态、以及「不覆盖历史记录」所依赖的
 * 「insert 只做精确插入」语义。</p>
 */
class AdsMeituanOrderDailyMetricOutputTypeWriterTest {

    private static final String DIGEST =
            "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd";
    private static final String DWS_RULE = "meituan-order-dws-daily/v1+Asia/Shanghai";

    private static final ClaimIdentity IDENTITY =
            new ClaimIdentity("task-ads-1", "attempt-ads-1", 1L, 1L);

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void injectsClaimIdentityAndParsesAllColumns() {
        AdsMeituanOrderDailyMetricRow row = (AdsMeituanOrderDailyMetricRow)
                writer(null).parse(validContent(), IDENTITY);

        assertThat(row.taskId()).isEqualTo("task-ads-1");
        assertThat(row.attemptId()).isEqualTo("attempt-ads-1");
        assertThat(row.fencingToken()).isEqualTo(1L);
        assertThat(row.claimGeneration()).isEqualTo(1L);
        assertThat(row.statDate()).isEqualTo("2026-12-23");
        assertThat(row.metricRuleVersion())
                .isEqualTo("meituan-order-ads-daily-metric/v1+Asia/Shanghai");
        assertThat(row.orderCountTotal()).isEqualTo(2L);
        assertThat(row.orderCountBusinessUsable()).isEqualTo(1L);
        assertThat(row.orderCountNotBusinessUsable()).isEqualTo(1L);
        assertThat(row.sourceDwsRowCount()).isEqualTo(2L);
        assertThat(row.sourceDatasetId())
                .isEqualTo("dataset.example.dws-meituan-order-status-daily");
        assertThat(row.sourceAggregateRuleVersion()).isEqualTo(DWS_RULE);
        assertThat(row.sourceDwsEvidenceDigest()).isEqualTo(DIGEST);
    }

    @Test
    void declaresNoNullableColumns() {
        // 零可空列：与 Schema 的 NOT_NULL 声明、DDL 的 NOT NULL 三处必须一致。
        assertThat(writer(null).nullableColumns()).isEmpty();
        assertThat(AdsMeituanOrderDailyMetricRow.SCHEMA.columns())
                .allMatch(column -> !column.nullable());
    }

    @Test
    void rejectsWrongOutputType() {
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace(AdsMeituanOrderDailyMetricRow.OUTPUT_TYPE,
                        "DWS_MEITUAN_ORDER_STATUS_DAILY_V1"), IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_OUTPUT_TYPE_MISMATCH");
    }

    @Test
    void rejectsExtraOrMissingColumn() {
        // 多一列
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"stat_date\"", "\"unexpected\":\"x\",\"stat_date\""),
                IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_OUTPUT_ROW_SCHEMA_INVALID");
        // 少一列
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"stat_date\":\"2026-12-23\",", ""), IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_OUTPUT_ROW_SCHEMA_INVALID");
    }

    @Test
    void rejectsNonTextualCountBecauseParserOnlyAcceptsStrings() {
        // 这是 E2-02-03 与 E3-01 已两次踩过的缺陷：数值列必须序列化为 JSON 字符串。
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"order_count_total\":\"2\"", "\"order_count_total\":2"),
                IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_OUTPUT_ROW_FIELD_REQUIRED");
    }

    @Test
    void rejectsNegativeOrNonNumericCount() {
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"order_count_total\":\"2\"", "\"order_count_total\":\"-2\""),
                IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_COUNT_NEGATIVE");
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"order_count_total\":\"2\"", "\"order_count_total\":\"two\""),
                IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_COUNT_INVALID");
    }

    @Test
    void rejectsZeroSourceRowCountBecauseNoInputMustFail() {
        // 来源行数 0 意味着「没有可用输入」，这种情况任务应失败而不是写出行。
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"source_dws_row_count\":\"2\"",
                        "\"source_dws_row_count\":\"0\""), IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(
                        "ADS_MEITUAN_ORDER_DAILY_METRIC_SOURCE_DWS_ROW_COUNT_INVALID");
    }

    @Test
    void rejectsRowThatViolatesInvariants() {
        // 可用性之和与 total 不符：解析即校验，不进入写入路径。
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"order_count_business_usable\":\"1\"",
                        "\"order_count_business_usable\":\"2\""), IDENTITY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                        "ADS_MEITUAN_ORDER_DAILY_METRIC_BUSINESS_USABLE_INVARIANT_VIOLATED");
    }

    @Test
    void rejectsRowThatIsNotExactlyOne() {
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"rows\":[", "\"rows\":[{}, "), IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(
                        "ADS_MEITUAN_ORDER_DAILY_METRIC_OUTPUT_MUST_CONTAIN_EXACTLY_ONE_ROW");
    }

    @Test
    void physicalLocatorIdentifiesExactlyOneRow() {
        String locator = writer(null).physicalLocator(IDENTITY);
        assertThat(locator).isEqualTo(
                "doris://data_platform_poc/ads_meituan_order_daily_metric/task-ads-1/attempt-ads-1/1/1");
    }

    @Test
    void readReturnsNotFoundWhenTheClaimHasNoRow() {
        DorisAdsMeituanOrderDailyMetricWriter dorisWriter =
                mock(DorisAdsMeituanOrderDailyMetricWriter.class);
        when(dorisWriter.read("task-ads-1", "attempt-ads-1", 1L, 1L))
                .thenReturn(DorisAdsMeituanOrderDailyMetricWriter.ReadResult.notFound());

        assertThat(writer(dorisWriter).read(IDENTITY).present()).isFalse();
    }

    @Test
    void insertDelegatesToDorisWriterWithSameRowAndRejectsForeignTypes() {
        DorisAdsMeituanOrderDailyMetricWriter dorisWriter =
                mock(DorisAdsMeituanOrderDailyMetricWriter.class);
        AdsMeituanOrderDailyMetricRow row = (AdsMeituanOrderDailyMetricRow)
                writer(dorisWriter).parse(validContent(), IDENTITY);

        writer(dorisWriter).insert(row);

        // 写入端口收到的是同一个规范化行，没有任何字段被重新解释。
        verify(dorisWriter).write(row);

        // insert 只接受本类型：错类型必须立刻失败，而不是写进另一张表。
        assertThatThrownBy(() -> writer(dorisWriter).insert(
                new com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow(
                        "task-1", "attempt-1", 1L, 1L, "2026-12-23",
                        com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow
                                .AGGREGATE_RULE_VERSION,
                        5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                        "2026-12-23T05:17:06Z", DIGEST)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_ROW_TYPE_MISMATCH");
    }

    private AdsMeituanOrderDailyMetricOutputTypeWriter writer(
            DorisAdsMeituanOrderDailyMetricWriter dorisWriter) {
        return new AdsMeituanOrderDailyMetricOutputTypeWriter(
                dorisWriter == null
                        ? mock(DorisAdsMeituanOrderDailyMetricWriter.class) : dorisWriter,
                mapper);
    }

    private static String validContent() {
        return "{\"output_type\":\"" + AdsMeituanOrderDailyMetricRow.OUTPUT_TYPE + "\",\"rows\":[{"
                + "\"stat_date\":\"2026-12-23\","
                + "\"metric_rule_version\":\"meituan-order-ads-daily-metric/v1+Asia/Shanghai\","
                + "\"order_count_total\":\"2\","
                + "\"order_count_business_usable\":\"1\","
                + "\"order_count_not_business_usable\":\"1\","
                + "\"source_dws_row_count\":\"2\","
                + "\"source_dataset_id\":\"dataset.example.dws-meituan-order-status-daily\","
                + "\"source_aggregate_rule_version\":\"" + DWS_RULE + "\","
                + "\"source_dws_evidence_digest\":\"" + DIGEST + "\""
                + "}]}";
    }
}
