package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter.ClaimIdentity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * {@link DwsMeituanOrderStatusDailyOutputTypeWriter} 的单元测试（E5-01-02 §8.1）。
 *
 * <p>覆盖：Claim 身份注入、严格列集（多一列/少一列均拒绝）、{@code output_type} 不匹配拒绝、
 * 非文本值拒绝、计数为负拒绝、恒等式不成立拒绝、Locator 形态。</p>
 */
class DwsMeituanOrderStatusDailyOutputTypeWriterTest {

    private static final String DIGEST =
            "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd";

    private static final ClaimIdentity IDENTITY =
            new ClaimIdentity("task-1", "attempt-1", 1L, 1L);

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void injectsClaimIdentityAndParsesAllColumns() {
        DwsMeituanOrderStatusDailyRow row = (DwsMeituanOrderStatusDailyRow)
                writer(null).parse(validContent(), IDENTITY);

        assertThat(row.taskId()).isEqualTo("task-1");
        assertThat(row.attemptId()).isEqualTo("attempt-1");
        assertThat(row.fencingToken()).isEqualTo(1L);
        assertThat(row.claimGeneration()).isEqualTo(1L);
        assertThat(row.statDate()).isEqualTo("2026-12-23");
        assertThat(row.aggregateRuleVersion()).isEqualTo("meituan-order-dws-daily/v1+Asia/Shanghai");
        assertThat(row.dwdRowCount()).isEqualTo(5L);
        assertThat(row.orderCountTotal()).isEqualTo(2L);
        assertThat(row.orderCountAccepted()).isEqualTo(1L);
        assertThat(row.orderCountUnverified()).isEqualTo(1L);
        assertThat(row.orderCountBusinessUsable()).isEqualTo(1L);
        assertThat(row.orderCountNotBusinessUsable()).isEqualTo(1L);
        assertThat(row.latestSourceEventAt()).isEqualTo("2026-12-23T05:17:06Z");
        assertThat(row.sourceEvidenceDigest()).isEqualTo(DIGEST);
    }

    @Test
    void declaresNoNullableColumns() {
        // 零可空列：与 Schema 的 NOT_NULL 声明、DDL 的 NOT NULL 三处必须一致。
        assertThat(writer(null).nullableColumns()).isEmpty();
        assertThat(DwsMeituanOrderStatusDailyRow.SCHEMA.columns())
                .allMatch(column -> !column.nullable());
    }

    @Test
    void rejectsWrongOutputType() {
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace(DwsMeituanOrderStatusDailyRow.OUTPUT_TYPE,
                        "DWD_MEITUAN_ORDER_V1"), IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_OUTPUT_TYPE_MISMATCH");
    }

    @Test
    void rejectsExtraOrMissingColumn() {
        // 多一列
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"stat_date\"", "\"unexpected\":\"x\",\"stat_date\""),
                IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_OUTPUT_ROW_SCHEMA_INVALID");
        // 少一列
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"stat_date\":\"2026-12-23\",", ""), IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_OUTPUT_ROW_SCHEMA_INVALID");
    }

    @Test
    void rejectsNonTextualCountBecauseParserOnlyAcceptsStrings() {
        // 这是 E2-02-03 与 E3-01 已两次踩过的缺陷：数值列必须序列化为 JSON 字符串。
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"order_count_total\":\"2\"", "\"order_count_total\":2"),
                IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_OUTPUT_ROW_FIELD_REQUIRED");
    }

    @Test
    void rejectsNegativeOrNonNumericCount() {
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"order_count_total\":\"2\"", "\"order_count_total\":\"-2\""),
                IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_COUNT_NEGATIVE");
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"order_count_total\":\"2\"", "\"order_count_total\":\"two\""),
                IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_COUNT_INVALID");
    }

    @Test
    void rejectsRowThatViolatesInvariants() {
        // 状态桶之和与 total 不符：解析即校验，不进入写入路径。
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"order_count_accepted\":\"1\"", "\"order_count_accepted\":\"2\""),
                IDENTITY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_STATUS_BUCKET_INVARIANT_VIOLATED");
    }

    @Test
    void rejectsRowThatIsNotExactlyOne() {
        assertThatThrownBy(() -> writer(null).parse(
                validContent().replace("\"rows\":[", "\"rows\":[{}, "), IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_OUTPUT_MUST_CONTAIN_EXACTLY_ONE_ROW");
    }

    @Test
    void physicalLocatorIdentifiesExactlyOneRow() {
        String locator = writer(null).physicalLocator(IDENTITY);
        assertThat(locator).isEqualTo(
                "doris://data_platform_poc/dws_meituan_order_status_daily/task-1/attempt-1/1/1");
    }

    @Test
    void readReturnsNotFoundAndInsertWritesRow() {
        DorisDwsMeituanOrderStatusDailyWriter dorisWriter = org.mockito.Mockito.mock(
                DorisDwsMeituanOrderStatusDailyWriter.class);
        when(dorisWriter.read("task-1", "attempt-1", 1L, 1L))
                .thenReturn(DorisDwsMeituanOrderStatusDailyWriter.ReadResult.notFound());
        DwsMeituanOrderStatusDailyOutputTypeWriter writer = writer(dorisWriter);

        DwsMeituanOrderStatusDailyRow row = (DwsMeituanOrderStatusDailyRow)
                writer.parse(validContent(), IDENTITY);
        // 读回结果由 Doris Writer 决定；本测试只断言「未命中」路径的类型正确。
        assertThat(writer.read(IDENTITY).present()).isFalse();
        // insert 必须接受本类型并拒绝其他类型。
        writer.insert(row);
        assertThatThrownBy(() -> writer.insert(
                new com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow(
                        "task-1", "attempt-1", 1L, 1L, "2", "UNVERIFIED", "CONFLICT",
                        "desc", false, "spec", "rule", "s1", "s2", "a".repeat(64))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_ROW_TYPE_MISMATCH");
    }

    @Test
    void insertDelegatesToDorisWriterWithSameRow() {
        DorisDwsMeituanOrderStatusDailyWriter dorisWriter = org.mockito.Mockito.mock(
                DorisDwsMeituanOrderStatusDailyWriter.class);
        DwsMeituanOrderStatusDailyRow row = (DwsMeituanOrderStatusDailyRow)
                writer(dorisWriter).parse(validContent(), IDENTITY);

        writer(dorisWriter).insert(row);

        // 写入端口收到的是同一个规范化行，没有任何字段被重新解释。
        org.mockito.Mockito.verify(dorisWriter).write(row);
    }

    private DwsMeituanOrderStatusDailyOutputTypeWriter writer(
            DorisDwsMeituanOrderStatusDailyWriter dorisWriter) {
        return new DwsMeituanOrderStatusDailyOutputTypeWriter(
                dorisWriter == null ? org.mockito.Mockito.mock(
                        DorisDwsMeituanOrderStatusDailyWriter.class) : dorisWriter,
                mapper);
    }

    private static String validContent() {
        return "{\"output_type\":\"" + DwsMeituanOrderStatusDailyRow.OUTPUT_TYPE + "\",\"rows\":[{"
                + "\"stat_date\":\"2026-12-23\","
                + "\"aggregate_rule_version\":\"meituan-order-dws-daily/v1+Asia/Shanghai\","
                + "\"dwd_row_count\":\"5\","
                + "\"order_count_total\":\"2\","
                + "\"order_count_accepted\":\"1\","
                + "\"order_count_completed\":\"0\","
                + "\"order_count_cancelled\":\"0\","
                + "\"order_count_unverified\":\"1\","
                + "\"order_count_unknown\":\"0\","
                + "\"order_count_business_usable\":\"1\","
                + "\"order_count_not_business_usable\":\"1\","
                + "\"latest_source_event_at\":\"2026-12-23T05:17:06Z\","
                + "\"source_evidence_digest\":\"" + DIGEST + "\""
                + "}]}";
    }
}