package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link DwsMeituanOrderStatusDailyRow} 的契约测试。
 *
 * <p>覆盖点来自 E5-01-02 §8.1：17 列构造校验、计数为负拒绝、{@code stat_date} 格式/长度校验、
 * {@code source_evidence_digest} 必须 64 位小写十六进制、{@code canonicalBytes()} 稳定性、
 * {@code contentDigest()} 可复现、以及 R8-a / R8-b 恒等式。</p>
 */
class DwsMeituanOrderStatusDailyRowTest {

    /** E5-01-02 §8.5 表一的真实期望值（补跨状态样本前）。 */
    private static DwsMeituanOrderStatusDailyRow baseline() {
        return new DwsMeituanOrderStatusDailyRow(
                "task-1", "attempt-1", 1L, 1L,
                "2026-12-23",
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L,
                2L,
                1L, 0L, 0L, 1L, 0L,
                1L, 1L,
                "2026-12-23T05:17:06Z",
                "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd");
    }

    @Test
    void schemaDeclaresSeventeenColumnsWithNoNullableColumn() {
        assertThat(DwsMeituanOrderStatusDailyRow.SCHEMA.columns()).hasSize(17);
        assertThat(DwsMeituanOrderStatusDailyRow.SCHEMA.columnNames()).containsExactly(
                "task_id", "attempt_id", "fencing_token", "claim_generation",
                "stat_date", "aggregate_rule_version",
                "dwd_row_count", "order_count_total",
                "order_count_accepted", "order_count_completed", "order_count_cancelled",
                "order_count_unverified", "order_count_unknown",
                "order_count_business_usable", "order_count_not_business_usable",
                "latest_source_event_at", "source_evidence_digest");
        // 全表零可空列是本次设计的关键决定：它让写入走严格 parseSingleRow。
        assertThat(DwsMeituanOrderStatusDailyRow.SCHEMA.columns())
                .allMatch(column -> !column.nullable());
        // Claim 四元组必须是 KEY 且顺序在最前，与 DWD/DIM 一致。
        assertThat(DwsMeituanOrderStatusDailyRow.SCHEMA.columns().stream()
                .filter(com.mtx.dataplatform.contracts.ClaimOutputSchema.Column::key)
                .map(com.mtx.dataplatform.contracts.ClaimOutputSchema.Column::name))
                .containsExactly("task_id", "attempt_id", "fencing_token", "claim_generation");
    }

    @Test
    void canonicalBytesAreStableAndDigestIsReproducible() {
        DwsMeituanOrderStatusDailyRow first = baseline();
        DwsMeituanOrderStatusDailyRow second = baseline();
        assertThat(first.canonicalBytes()).isEqualTo(second.canonicalBytes());
        assertThat(first.contentDigest()).isEqualTo(second.contentDigest());
        assertThat(first.contentDigest()).matches("[0-9a-f]{64}");
        // 严格编码入口：字段顺序即 SCHEMA 列顺序，长度前缀编码可手算复现。
        assertThat(first.canonicalBytes()).isEqualTo(ClaimRowCanonicalizer.canonicalBytes(List.of(
                "task-1", "attempt-1", "1", "1",
                "2026-12-23", "meituan-order-dws-daily/v1+Asia/Shanghai",
                "5", "2", "1", "0", "0", "1", "0", "1", "1",
                "2026-12-23T05:17:06Z",
                "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd")));
    }

    @Test
    void aggregateRuleVersionEncodesTimezone() {
        // 时区编码进版本号，不新增独立时区列：这是 E5-01-02 Q2 的落地方式。
        assertThat(DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION)
                .isEqualTo("meituan-order-dws-daily/v1+Asia/Shanghai");
        assertThat(DwsMeituanOrderStatusDailyRow.BUSINESS_ZONE)
                .isEqualTo(java.time.ZoneId.of("Asia/Shanghai"));
    }

    @Test
    void rejectsNegativeCounts() {
        assertThatThrownBy(() -> new DwsMeituanOrderStatusDailyRow(
                "task-1", "attempt-1", 1L, 1L, "2026-12-23",
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                -1L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                "2026-12-23T05:17:06Z",
                "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_COUNT_NEGATIVE");
    }

    @Test
    void rejectsInvalidStatDate() {
        assertThatThrownBy(() -> rowWithStatDate("2026-1-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_STAT_DATE_INVALID");
        // 格式合法但日历上不存在：必须拒绝，不能只做正则校验。
        assertThatThrownBy(() -> rowWithStatDate("2026-02-30"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_STAT_DATE_INVALID");
        assertThatThrownBy(() -> rowWithStatDate("2026-12-23T00:00:00Z"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_STAT_DATE_INVALID");
    }

    @Test
    void latestSourceEventAtIsNeverNullable() {
        // 零贡献行直接失败、不产出行，因此不存在「无观测时间」的行。
        assertThatThrownBy(() -> new DwsMeituanOrderStatusDailyRow(
                "task-1", "attempt-1", 1L, 1L, "2026-12-23",
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                null,
                "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_LATEST_SOURCE_EVENT_AT_INVALID");
    }

    @Test
    void latestSourceEventAtMustBeFixedFormatUtcInstant() {
        // 格式断言保护「文本字典序等价时间序」这一前置条件：出现小数秒即失效。
        assertThatThrownBy(() -> new DwsMeituanOrderStatusDailyRow(
                "task-1", "attempt-1", 1L, 1L, "2026-12-23",
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                "2026-12-23T05:17:06.500Z",
                "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_LATEST_SOURCE_EVENT_AT_INVALID");
    }

    @Test
    void sourceEvidenceDigestMustBeLowercaseSha256Hex() {
        assertThatThrownBy(() -> new DwsMeituanOrderStatusDailyRow(
                "task-1", "attempt-1", 1L, 1L, "2026-12-23",
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                "2026-12-23T05:17:06Z",
                "D6DAC498B367B21F421BFC5DF979CDBFF2CBEEF1B7A500AF690CDA0014214FDD"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_SOURCE_EVIDENCE_DIGEST_INVALID");
        assertThatThrownBy(() -> new DwsMeituanOrderStatusDailyRow(
                "task-1", "attempt-1", 1L, 1L, "2026-12-23",
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                "2026-12-23T05:17:06Z", "abc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_SOURCE_EVIDENCE_DIGEST_INVALID");
    }

    @Test
    void claimIdentityMustBePositive() {
        assertThatThrownBy(() -> new DwsMeituanOrderStatusDailyRow(
                "task-1", "attempt-1", 0L, 1L, "2026-12-23",
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                "2026-12-23T05:17:06Z",
                "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_CLAIM_IDENTITY_INVALID");
    }

    @Test
    void invariantsHoldForBaselineAndRejectInconsistentRows() {
        // 表一：1+0+0+1+0 = 2；1+1 = 2。
        baseline().requireInvariants();

        // 故意让状态桶之和与 total 不符。
        DwsMeituanOrderStatusDailyRow bucketBroken = new DwsMeituanOrderStatusDailyRow(
                "task-1", "attempt-1", 1L, 1L, "2026-12-23",
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, 2L, 2L, 0L, 0L, 1L, 0L, 1L, 1L,
                "2026-12-23T05:17:06Z",
                "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd");
        assertThatThrownBy(bucketBroken::requireInvariants)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_STATUS_BUCKET_INVARIANT_VIOLATED");

        // 故意让可用性之和与 total 不符。
        DwsMeituanOrderStatusDailyRow usableBroken = new DwsMeituanOrderStatusDailyRow(
                "task-1", "attempt-1", 1L, 1L, "2026-12-23",
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 2L, 1L,
                "2026-12-23T05:17:06Z",
                "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd");
        assertThatThrownBy(usableBroken::requireInvariants)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DWS_MEITUAN_ORDER_STATUS_DAILY_BUSINESS_USABLE_INVARIANT_VIOLATED");
    }

    private static DwsMeituanOrderStatusDailyRow rowWithStatDate(String statDate) {
        return new DwsMeituanOrderStatusDailyRow(
                "task-1", "attempt-1", 1L, 1L, statDate,
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                "2026-12-23T05:17:06Z",
                "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd");
    }
}
