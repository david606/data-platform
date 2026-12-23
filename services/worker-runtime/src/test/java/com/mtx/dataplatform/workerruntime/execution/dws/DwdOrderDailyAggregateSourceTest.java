package com.mtx.dataplatform.workerruntime.execution.dws;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DwdOrderDailyAggregateSource} 的单元测试（E5-01-02 §8.1）。
 *
 * <p>覆盖：时区边界绑定参数（四个边界）、去重五级排序键、时间格式断言失败关闭、
 * 摘要算法对固定输入产生固定值、以及「去重改变状态归属但不改变订单数」。</p>
 */
class DwdOrderDailyAggregateSourceTest {

    /** 真实 DWD 数据中的 5 行（E5-01-02 §5.2）。 */
    private static final List<DwdOrderDailyAggregateSource.DwdRow> REAL_ROWS = List.of(
            row("1fa16401467a43c487ef05e91441fce6", "0573172846714cf483f6df6f3416fa94", 1, 1,
                    "E2E02D-FC372791BD4C", "UNVERIFIED", "CONFLICT",
                    "2026-12-23T03:26:21Z", "2026-12-23T03:28:21Z"),
            row("7520c21f323f4a1198a1b98a17f3cd70", "e59d0873eb084ce88172451a9360c7f3", 1, 1,
                    "E2E02D-FC372791BD4C", "UNVERIFIED", "CONFLICT",
                    "2026-12-23T03:26:21Z", "2026-12-23T03:28:21Z"),
            row("a0a568d81df244b2b0985350388abb67", "f1769104a5554d4ea15004b795b04e13", 1, 1,
                    "E2E02D-FC372791BD4C", "UNVERIFIED", "CONFLICT",
                    "2026-12-23T03:26:21Z", "2026-12-23T03:28:21Z"),
            row("ddfa568ac83f4646bd6231698064903e", "049a1bb55f9e45d392d16f71bbe0aa27", 1, 1,
                    "E3C-3D8B3C6852ED", "ACCEPTED", "VERIFIED_OFFICIAL",
                    "2026-12-23T05:14:06Z", "2026-12-23T05:17:06Z"),
            row("fff80a13fef745d2ab6cf0b49ae8ae79", "27d627ccac1a4fcf86ae1a9e9fa68f04", 1, 4,
                    "E2E02D-FC372791BD4C", "UNVERIFIED", "CONFLICT",
                    "2026-12-23T03:26:21Z", "2026-12-23T03:28:21Z"));

    /**
     * E5-01-02 §4.2③ 的独立期望值（用 Python 按算法手算，非 Java 产出）。
     *
     * <p>禁止为了让实现通过而修改此常量；若不一致，须先确认是规则文字歧义还是实现偏差。</p>
     */
    private static final String EXPECTED_DIGEST =
            "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd";

    @Test
    void sourceEvidenceDigestReproducesIndependentlyComputedExpectation() {
        assertThat(DwdOrderDailyAggregateSource.evidenceDigest(REAL_ROWS))
                .isEqualTo(EXPECTED_DIGEST);
    }

    @Test
    void evidenceDigestIsOrderIndependentAndHasNoTrailingNewline() {
        List<DwdOrderDailyAggregateSource.DwdRow> reversed = REAL_ROWS.reversed();
        // 摘要按 Claim 四元组升序排序，因此输入顺序不影响结果。
        assertThat(DwdOrderDailyAggregateSource.evidenceDigest(reversed))
                .isEqualTo(EXPECTED_DIGEST);

        // 手算校验「竖线分隔 + 换行拼接 + 无尾随换行」这一精确算法。
        String expectedText = String.join("\n",
                "1fa16401467a43c487ef05e91441fce6|0573172846714cf483f6df6f3416fa94|1|1",
                "7520c21f323f4a1198a1b98a17f3cd70|e59d0873eb084ce88172451a9360c7f3|1|1",
                "a0a568d81df244b2b0985350388abb67|f1769104a5554d4ea15004b795b04e13|1|1",
                "ddfa568ac83f4646bd6231698064903e|049a1bb55f9e45d392d16f71bbe0aa27|1|1",
                "fff80a13fef745d2ab6cf0b49ae8ae79|27d627ccac1a4fcf86ae1a9e9fa68f04|1|4");
        assertThat(expectedText).doesNotEndWith("\n");
        assertThat(sha256(expectedText)).isEqualTo(EXPECTED_DIGEST);
    }

    @Test
    void aggregationMatchesBaselineExpectationsFromReviewReport() {
        DwdOrderDailyAggregateSource.DailyAggregate aggregate =
                DwdOrderDailyAggregateSource.aggregateRows("2026-12-23", REAL_ROWS);

        // §8.5 表一：dwd_row_count=5，order_count_total=2（去重后）。
        assertThat(aggregate.dwdRowCount()).isEqualTo(5);
        assertThat(aggregate.orderCountTotal()).isEqualTo(2);
        assertThat(aggregate.orderCountAccepted()).isEqualTo(1);
        assertThat(aggregate.orderCountCompleted()).isZero();
        assertThat(aggregate.orderCountCancelled()).isZero();
        assertThat(aggregate.orderCountUnverified()).isEqualTo(1);
        assertThat(aggregate.orderCountUnknown()).isZero();
        assertThat(aggregate.orderCountBusinessUsable()).isEqualTo(1);
        assertThat(aggregate.orderCountNotBusinessUsable()).isEqualTo(1);
        assertThat(aggregate.latestSourceEventAt()).isEqualTo("2026-12-23T05:17:06Z");
        assertThat(aggregate.sourceEvidenceDigest()).isEqualTo(EXPECTED_DIGEST);

        // 恒等式：1+0+0+1+0 = 2；1+1 = 2。
        assertThat(aggregate.orderCountAccepted() + aggregate.orderCountCompleted()
                + aggregate.orderCountCancelled() + aggregate.orderCountUnverified()
                + aggregate.orderCountUnknown()).isEqualTo(aggregate.orderCountTotal());
        assertThat(aggregate.orderCountBusinessUsable()
                + aggregate.orderCountNotBusinessUsable()).isEqualTo(aggregate.orderCountTotal());
    }

    @Test
    void deduplicationChangesStatusAttributionButNotOrderCount() {
        // 跨状态样本：同一订单 E2E02D 追加一条更晚的 status=8 回调（COMPLETED）。
        List<DwdOrderDailyAggregateSource.DwdRow> withNewCallback = new java.util.ArrayList<>(REAL_ROWS);
        withNewCallback.add(row("aaaa0000000000000000000000000001",
                "bbbb0000000000000000000000000001", 1, 1,
                "E2E02D-FC372791BD4C", "COMPLETED", "VERIFIED_OFFICIAL",
                "2026-12-23T03:26:21Z", "2026-12-23T06:30:00Z"));

        DwdOrderDailyAggregateSource.DailyAggregate aggregate =
                DwdOrderDailyAggregateSource.aggregateRows("2026-12-23", withNewCallback);

        // §8.5 表二：dwd_row_count 5→6，order_count_total 仍为 2（若为 3 则去重失效）。
        assertThat(aggregate.dwdRowCount()).isEqualTo(6);
        assertThat(aggregate.orderCountTotal()).isEqualTo(2);
        // 该订单最新观测已不是 UNVERIFIED，而归入 COMPLETED。
        assertThat(aggregate.orderCountUnverified()).isZero();
        assertThat(aggregate.orderCountCompleted()).isEqualTo(1);
        assertThat(aggregate.orderCountAccepted()).isEqualTo(1);
        // 两单均为 VERIFIED_OFFICIAL。
        assertThat(aggregate.orderCountBusinessUsable()).isEqualTo(2);
        assertThat(aggregate.orderCountNotBusinessUsable()).isZero();
        assertThat(aggregate.latestSourceEventAt()).isEqualTo("2026-12-23T06:30:00Z");
        // 贡献行集合改变，摘要必须变化。
        assertThat(aggregate.sourceEvidenceDigest()).isNotEqualTo(EXPECTED_DIGEST);
    }

    @Test
    void deduplicationIsDeterministicWhenSourceEventAtTies() {
        // 4 条重复行的 source_event_at 完全相同（真实数据已证实），
        // 因此必须靠 task_id/attempt_id/fencing_token/claim_generation 四级后缀收敛。
        List<DwdOrderDailyAggregateSource.DwdRow> sameInstant = List.of(
                row("task-a", "attempt-a", 1, 1, "ORDER-1", "UNVERIFIED", "CONFLICT",
                        "2026-12-23T01:00:00Z", "2026-12-23T02:00:00Z"),
                row("task-b", "attempt-b", 1, 1, "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL",
                        "2026-12-23T01:00:00Z", "2026-12-23T02:00:00Z"));

        DwdOrderDailyAggregateSource.DailyAggregate aggregate =
                DwdOrderDailyAggregateSource.aggregateRows("2026-12-23", sameInstant);

        // 五级排序键降序 → task_id 最大的 "task-b" 胜出，结果与输入顺序无关且可复现。
        assertThat(aggregate.orderCountTotal()).isEqualTo(1);
        assertThat(aggregate.orderCountAccepted()).isEqualTo(1);
        assertThat(aggregate.orderCountUnverified()).isZero();

        // 输入顺序反转必须给出同一结论。
        DwdOrderDailyAggregateSource.DailyAggregate reversedAggregate =
                DwdOrderDailyAggregateSource.aggregateRows(
                        "2026-12-23", sameInstant.reversed());
        assertThat(reversedAggregate.orderCountAccepted()).isEqualTo(1);
        assertThat(reversedAggregate.sourceEvidenceDigest())
                .isEqualTo(aggregate.sourceEvidenceDigest());
    }

    @Test
    void windowConvertsBusinessDayToUtcHalfOpenInterval() {
        // stat_date=2026-12-23 的 Asia/Shanghai 自然日 = [2026-12-22T16:00:00Z, 2026-12-23T16:00:00Z)
        DwdOrderDailyAggregateSource.Window window = DwdOrderDailyAggregateSource.windowOf("2026-12-23");
        assertThat(window.startUtc()).isEqualTo("2026-12-22T16:00:00Z");
        assertThat(window.endUtc()).isEqualTo("2026-12-23T16:00:00Z");
    }

    @Test
    void windowBoundariesClassifyUtcEdgesIntoChinaBusinessDays() {
        // 四个边界：UTC 日期与中国自然日边界不一致时，必须按中国自然日归属。
        assertThat(DwdOrderDailyAggregateSource.windowOf("2026-12-22").startUtc())
                .isEqualTo("2026-12-21T16:00:00Z");
        assertThat(DwdOrderDailyAggregateSource.windowOf("2026-12-22").endUtc())
                .isEqualTo("2026-12-22T16:00:00Z");

        // 2026-12-22T15:59:59Z（= 北京 23:59:59）归入 2026-12-22。
        assertThat(isInside("2026-12-22T15:59:59Z", "2026-12-22")).isTrue();
        assertThat(isInside("2026-12-22T15:59:59Z", "2026-12-23")).isFalse();
        // 2026-12-22T16:00:00Z（= 北京次日 00:00:00）归入 2026-12-23。
        assertThat(isInside("2026-12-22T16:00:00Z", "2026-12-23")).isTrue();
        assertThat(isInside("2026-12-22T16:00:00Z", "2026-12-22")).isFalse();
        // 2026-12-23T15:59:59Z（= 北京 23:59:59）归入 2026-12-23。
        assertThat(isInside("2026-12-23T15:59:59Z", "2026-12-23")).isTrue();
        // 2026-12-23T16:00:00Z（= 北京次日 00:00:00）归入 2026-12-24。
        assertThat(isInside("2026-12-23T16:00:00Z", "2026-12-24")).isTrue();
        assertThat(isInside("2026-12-23T16:00:00Z", "2026-12-23")).isFalse();
    }

    @Test
    void windowRejectsIllegalStatDate() {
        assertThatThrownBy(() -> DwdOrderDailyAggregateSource.windowOf("2026-02-30"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MEITUAN_DWS_STAT_DATE_INVALID");
        assertThatThrownBy(() -> DwdOrderDailyAggregateSource.windowOf("2026-1-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MEITUAN_DWS_STAT_DATE_INVALID");
    }

    @Test
    void aggregateBindsUtcWindowAsQueryParameters() {
        @SuppressWarnings("unchecked")
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(), any())).thenReturn(List.of());

        DwdOrderDailyAggregateSource source = new DwdOrderDailyAggregateSource(jdbc);
        assertThat(source.aggregate("2026-12-23")).isEmpty();

        // 断言绑定参数恰为 UTC 左闭右开边界，而不是拼接进 SQL。
        verify(jdbc).query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                org.mockito.ArgumentMatchers.eq("2026-12-22T16:00:00Z"),
                org.mockito.ArgumentMatchers.eq("2026-12-23T16:00:00Z"));
    }

    @Test
    void emptyDayReturnsEmptyRatherThanZeroRow() {
        @SuppressWarnings("unchecked")
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(), any())).thenReturn(List.of());

        // 本类不静默产出 0：无法区分「确实没有订单」与「上游未就绪」。
        assertThat(new DwdOrderDailyAggregateSource(jdbc).aggregate("2026-12-23")).isEmpty();
    }

    @Test
    void queryFailureIsReportedAsDedicatedError() {
        @SuppressWarnings("unchecked")
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(), any())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));

        assertThatThrownBy(() -> new DwdOrderDailyAggregateSource(jdbc).aggregate("2026-12-23"))
                .isInstanceOf(DwdOrderDailyAggregateSource.DwdAggregateQueryException.class)
                .hasMessageContaining("MEITUAN_DWS_DWD_QUERY_FAILED");
    }

    /** 判断某个 UTC 时刻是否落在某个业务统计日的左闭右开区间内。 */
    private static boolean isInside(String utcInstant, String statDate) {
        DwdOrderDailyAggregateSource.Window window = DwdOrderDailyAggregateSource.windowOf(statDate);
        // ISO-8601 UTC 定长文本，字典序等价时间序（本测试的时间均无小数秒）。
        return utcInstant.compareTo(window.startUtc()) >= 0
                && utcInstant.compareTo(window.endUtc()) < 0;
    }

    private static String sha256(String text) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static DwdOrderDailyAggregateSource.DwdRow row(
            String taskId, String attemptId, long fencingToken, long claimGeneration,
            String orderId, String orderStatus, String evidence,
            String orderCreatedAt, String sourceEventAt) {
        return new DwdOrderDailyAggregateSource.DwdRow(
                taskId, attemptId, fencingToken, claimGeneration,
                orderId, orderStatus, evidence, orderCreatedAt, sourceEventAt);
    }
}
