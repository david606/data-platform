package com.mtx.dataplatform.workerruntime.execution.ads;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AdsPublishedDwsOrderDailySource} 的单元测试。
 *
 * <p><b>本类锁定的核心不变量</b>：ADS 只消费<b>已发布 DWS Manifest 成员</b>，
 * 不扫描 DWS 整张物理表。因此断言分两层：</p>
 * <ol>
 *   <li>正向：只按 Manifest 成员的 Claim 四元组精确读取，且读到的内容必须与成员声明的
 *       {@code contentDigest} 一致；</li>
 *   <li>反向：成员之外的物理行<b>永远不会被查询</b>（没有 {@code WHERE stat_date = ?} 的全表扫描），
 *       且成员数量、locator 归属、存储 profile 不符时一律失败。</li>
 * </ol>
 */
class AdsPublishedDwsOrderDailySourceTest {

    private static final String STAT_DATE = "2026-12-23";
    private static final String DATASET_ID = AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID;
    private static final String DWS_EVIDENCE =
            "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PublishedDatasetVersionClient publishedClient = mock(PublishedDatasetVersionClient.class);

    @Test
    void readsExactlyThePublishedManifestMemberAndConvergesToOneMetric() {
        DwsMeituanOrderStatusDailyRow dwsRow = dwsRow("task-dws-1", "attempt-1", 1L, 1L, STAT_DATE, 2L, 1L, 1L);
        stubSnapshot(member(dwsRow));
        stubDwsRow(dwsRow);

        Optional<AdsPublishedDwsOrderDailySource.ConsistentDailyMetric> metric =
                source().readDailyMetric(STAT_DATE);

        assertThat(metric).isPresent();
        var value = metric.get();
        assertThat(value.statDate()).isEqualTo(STAT_DATE);
        // 业务值直接继承 DWS，不重新计算。
        assertThat(value.orderCountTotal()).isEqualTo(2L);
        assertThat(value.orderCountBusinessUsable()).isEqualTo(1L);
        assertThat(value.orderCountNotBusinessUsable()).isEqualTo(1L);
        assertThat(value.sourceDwsRowCount()).isEqualTo(1L);
        assertThat(value.sourceDatasetId()).isEqualTo(DATASET_ID);
        assertThat(value.sourceAggregateRuleVersion())
                .isEqualTo(DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION);
        assertThat(value.sourceDwsEvidenceDigest()).isEqualTo(DWS_EVIDENCE);
        assertThat(value.consumedClaimIdentities())
                .containsExactly("task-dws-1|attempt-1|1|1");

        // 只按 Claim 四元组精确读取：不存在按 stat_date 扫描全表的查询。
        verify(jdbc).query(eq(AdsPublishedDwsOrderDailySource.SELECT_SQL),
                any(RowMapper.class), eq("task-dws-1"), eq("attempt-1"), eq(1L), eq(1L));
    }

    @Test
    void consistentMultiplePublishedMembersConvergeAndRecordSourceRowCount() {
        // 同一日期两条已发布 DWS 行（重跑导致），业务值完全一致 → 收敛为一条，来源行数=2。
        DwsMeituanOrderStatusDailyRow first = dwsRow("task-dws-1", "attempt-1", 1L, 1L, STAT_DATE, 2L, 1L, 1L);
        DwsMeituanOrderStatusDailyRow second = dwsRow("task-dws-2", "attempt-2", 1L, 1L, STAT_DATE, 2L, 1L, 1L);
        stubSnapshot(member(first), member(second));
        stubDwsRow(first);
        stubDwsRow(second);

        var value = source().readDailyMetric(STAT_DATE).orElseThrow();

        assertThat(value.sourceDwsRowCount()).isEqualTo(2L);
        assertThat(value.orderCountTotal()).isEqualTo(2L);
        assertThat(value.consumedClaimIdentities()).containsExactlyInAnyOrder(
                "task-dws-1|attempt-1|1|1", "task-dws-2|attempt-2|1|1");
        // 两个成员都必须被精确读取；不合并成一次范围查询。
        verify(jdbc).query(eq(AdsPublishedDwsOrderDailySource.SELECT_SQL), any(RowMapper.class),
                eq("task-dws-1"), eq("attempt-1"), eq(1L), eq(1L));
        verify(jdbc).query(eq(AdsPublishedDwsOrderDailySource.SELECT_SQL), any(RowMapper.class),
                eq("task-dws-2"), eq("attempt-2"), eq(1L), eq(1L));
    }

    @Test
    void inconsistentBusinessValuesFailInsteadOfPickingOne() {
        // 同一日期两条已发布行计数不同：必须失败，不得挑选其中一条。
        DwsMeituanOrderStatusDailyRow first = dwsRow("task-dws-1", "attempt-1", 1L, 1L, STAT_DATE, 2L, 1L, 1L);
        DwsMeituanOrderStatusDailyRow second = dwsRow("task-dws-2", "attempt-2", 1L, 1L, STAT_DATE, 3L, 2L, 1L);
        stubSnapshot(member(first), member(second));
        stubDwsRow(first);
        stubDwsRow(second);

        assertThatThrownBy(() -> source().readDailyMetric(STAT_DATE))
                .isInstanceOf(AdsPublishedDwsOrderDailySource.InconsistentDwsInputException.class)
                .hasMessageContaining("ADS_DWS_SOURCE_INCONSISTENT_DAILY_VALUES")
                .satisfies(thrown -> {
                    var inconsistent = (AdsPublishedDwsOrderDailySource.InconsistentDwsInputException) thrown;
                    assertThat(inconsistent.statDate()).isEqualTo(STAT_DATE);
                    assertThat(inconsistent.observedRowCount()).isEqualTo(2);
                });
    }

    @Test
    void inconsistentAggregateRuleVersionIsAlsoRejected() {
        // 计数相同但口径版本不同：不得被静默合并成一条指标。
        DwsMeituanOrderStatusDailyRow first = dwsRow("task-dws-1", "attempt-1", 1L, 1L, STAT_DATE, 2L, 1L, 1L);
        DwsMeituanOrderStatusDailyRow second = new DwsMeituanOrderStatusDailyRow(
                "task-dws-2", "attempt-2", 1L, 1L, STAT_DATE,
                "meituan-order-dws-daily/v2+Asia/Shanghai",
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                "2026-12-23T05:17:06Z", DWS_EVIDENCE);
        stubSnapshot(member(first), member(second));
        stubDwsRow(first);
        stubDwsRow(second);

        assertThatThrownBy(() -> source().readDailyMetric(STAT_DATE))
                .isInstanceOf(AdsPublishedDwsOrderDailySource.InconsistentDwsInputException.class);
    }

    @Test
    void noPublishedMemberForTheDateReturnsEmptyInsteadOfZeroMetric() {
        // 已发布版本里只有别的统计日 → 该日无输入，返回 empty（由调用方失败关闭）。
        DwsMeituanOrderStatusDailyRow otherDay =
                dwsRow("task-dws-1", "attempt-1", 1L, 1L, "2026-12-22", 2L, 1L, 1L);
        stubSnapshot(member(otherDay));
        stubDwsRow(otherDay);

        assertThat(source().readDailyMetric(STAT_DATE)).isEmpty();
    }

    @Test
    void unpublishedDatasetFailsDistinctlyFromEmptyDay() {
        when(publishedClient.findPublished(DATASET_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> source().readDailyMetric(STAT_DATE))
                .isInstanceOf(AdsPublishedDwsOrderDailySource.DwsPublishedInputException.class)
                .hasMessageContaining("ADS_DWS_SOURCE_NOT_PUBLISHED");
        // 没有已发布版本时不得访问物理表。
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(), any(), any(), any());
    }

    @Test
    void publicationControlFailureIsReportedAsUnavailableNotAsEmptyDay() {
        when(publishedClient.findPublished(DATASET_ID))
                .thenThrow(new IllegalStateException("platform-management down"));

        assertThatThrownBy(() -> source().readDailyMetric(STAT_DATE))
                .isInstanceOf(AdsPublishedDwsOrderDailySource.DwsPublishedInputException.class)
                .hasMessageContaining("ADS_DWS_SOURCE_PUBLICATION_UNAVAILABLE");
    }

    @Test
    void missingPhysicalRowForAPublishedMemberFails() {
        // 成员已发布但物理行不存在：发布证据与物理事实不一致，必须失败。
        DwsMeituanOrderStatusDailyRow dwsRow = dwsRow("task-dws-1", "attempt-1", 1L, 1L, STAT_DATE, 2L, 1L, 1L);
        stubSnapshot(member(dwsRow));
        when(jdbc.query(eq(AdsPublishedDwsOrderDailySource.SELECT_SQL), any(RowMapper.class),
                anyString(), anyString(), anyLong(), anyLong())).thenReturn(List.of());

        assertThatThrownBy(() -> source().readDailyMetric(STAT_DATE))
                .isInstanceOf(AdsPublishedDwsOrderDailySource.DwsPublishedInputException.class)
                .hasMessageContaining("ADS_DWS_SOURCE_ROW_NOT_FOUND");
    }

    @Test
    void contentDigestMismatchFailsSoUnpublishedContentCannotBeConsumed() {
        // 物理行内容与 Manifest 声明的 contentDigest 不同 → 不是发布时那一行，必须失败。
        DwsMeituanOrderStatusDailyRow dwsRow = dwsRow("task-dws-1", "attempt-1", 1L, 1L, STAT_DATE, 2L, 1L, 1L);
        PublishedDatasetSnapshot.Member tampered = new PublishedDatasetSnapshot.Member(
                DwsMeituanOrderStatusDailyRow.TABLE, DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID,
                "OBJECT", locator(dwsRow),
                "sha256:" + dwsRow.contentDigest(), DwsMeituanOrderStatusDailyRow.schemaDigest(),
                "0".repeat(64), 1L, (long) dwsRow.canonicalBytes().length,
                "DORIS", DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID);
        stubSnapshot(tampered);
        stubDwsRow(dwsRow);

        assertThatThrownBy(() -> source().readDailyMetric(STAT_DATE))
                .isInstanceOf(AdsPublishedDwsOrderDailySource.DwsPublishedInputException.class)
                .hasMessageContaining("ADS_DWS_SOURCE_CONTENT_DIGEST_MISMATCH");
    }

    @Test
    void schemaDigestMismatchIsRejectedBeforeAnyRowIsRead() {
        DwsMeituanOrderStatusDailyRow dwsRow = dwsRow("task-dws-1", "attempt-1", 1L, 1L, STAT_DATE, 2L, 1L, 1L);
        PublishedDatasetSnapshot.Member wrongSchema = new PublishedDatasetSnapshot.Member(
                DwsMeituanOrderStatusDailyRow.TABLE, DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID,
                "OBJECT", locator(dwsRow),
                "sha256:" + dwsRow.contentDigest(), "a".repeat(64),
                dwsRow.contentDigest(), 1L, (long) dwsRow.canonicalBytes().length,
                "DORIS", DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID);
        stubSnapshot(wrongSchema);

        assertThatThrownBy(() -> source().readDailyMetric(STAT_DATE))
                .isInstanceOf(AdsPublishedDwsOrderDailySource.DwsPublishedInputException.class)
                .hasMessageContaining("ADS_DWS_SOURCE_SCHEMA_DIGEST_MISMATCH");
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(), any(), any(), any());
    }

    @Test
    void locatorForAnotherTableOrStorageProfileIsRejected() {
        DwsMeituanOrderStatusDailyRow dwsRow = dwsRow("task-dws-1", "attempt-1", 1L, 1L, STAT_DATE, 2L, 1L, 1L);
        // 指向别的表：即使 Claim 四元组正确也不能读。
        stubSnapshot(new PublishedDatasetSnapshot.Member(
                DwsMeituanOrderStatusDailyRow.TABLE, DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID,
                "OBJECT", "doris://data_platform_poc/ads_meituan_order_daily_metric/task-dws-1/attempt-1/1/1",
                "sha256:" + dwsRow.contentDigest(), DwsMeituanOrderStatusDailyRow.schemaDigest(),
                dwsRow.contentDigest(), 1L, (long) dwsRow.canonicalBytes().length,
                "DORIS", DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID));
        assertThatThrownBy(() -> source().readDailyMetric(STAT_DATE))
                .isInstanceOf(AdsPublishedDwsOrderDailySource.DwsPublishedInputException.class)
                .hasMessageContaining("ADS_DWS_SOURCE_PHYSICAL_LOCATOR_INVALID");

        // 指向别的存储 profile：必须拒绝，防止跨数据集串读。
        stubSnapshot(new PublishedDatasetSnapshot.Member(
                DwsMeituanOrderStatusDailyRow.TABLE, DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID,
                "OBJECT", locator(dwsRow),
                "sha256:" + dwsRow.contentDigest(), DwsMeituanOrderStatusDailyRow.schemaDigest(),
                dwsRow.contentDigest(), 1L, (long) dwsRow.canonicalBytes().length,
                "DORIS", "doris-example-ads-meituan-order-daily-metric-v1"));
        assertThatThrownBy(() -> source().readDailyMetric(STAT_DATE))
                .isInstanceOf(AdsPublishedDwsOrderDailySource.DwsPublishedInputException.class)
                .hasMessageContaining("ADS_DWS_SOURCE_STORAGE_PROFILE_MISMATCH");
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(), any(), any(), any());
    }

    @Test
    void inconsistentRowViolatingUsabilityInvariantFails() {
        // DWS 行本身可用性之和 ≠ total（上游契约破坏）→ 不得被当作合法输入传播到 ADS。
        DwsMeituanOrderStatusDailyRow broken = new DwsMeituanOrderStatusDailyRow(
                "task-dws-1", "attempt-1", 1L, 1L, STAT_DATE,
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 2L, 1L,
                "2026-12-23T05:17:06Z", DWS_EVIDENCE);
        stubSnapshot(member(broken));
        stubDwsRow(broken);

        assertThatThrownBy(() -> source().readDailyMetric(STAT_DATE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                        "ADS_MEITUAN_ORDER_DAILY_METRIC_BUSINESS_USABLE_INVARIANT_VIOLATED");
    }

    @Test
    void invalidStatDateIsRejectedBeforeAnyRemoteCall() {
        assertThatThrownBy(() -> source().readDailyMetric("2026-02-30"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_DWS_SOURCE_STAT_DATE_INVALID");
        verify(publishedClient, never()).findPublished(anyString());
    }

    // ---------------------------------------------------------------- fixtures

    private AdsPublishedDwsOrderDailySource source() {
        return new AdsPublishedDwsOrderDailySource(jdbc, publishedClient);
    }

    private void stubSnapshot(PublishedDatasetSnapshot.Member... members) {
        when(publishedClient.findPublished(DATASET_ID)).thenReturn(Optional.of(snapshot(members)));
    }

    private static PublishedDatasetSnapshot snapshot(PublishedDatasetSnapshot.Member... members) {
        return new PublishedDatasetSnapshot(
                DATASET_ID,
                "version-dws-1", "v1",
                "publication-dws-1", "PUBLISH",
                3L,
                "manifest-dws-1", "b".repeat(64), "2",
                1L,
                "dws-meituan-order-status-daily-v1",
                "example.dws-meituan-order-status-daily", "v1", "c".repeat(64),
                members.length,
                LocalDateTime.of(2026, 12, 23, 10, 0),
                List.of(members));
    }

    private static PublishedDatasetSnapshot.Member member(DwsMeituanOrderStatusDailyRow row) {
        return new PublishedDatasetSnapshot.Member(
                DwsMeituanOrderStatusDailyRow.TABLE,
                DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID,
                "OBJECT",
                locator(row),
                "sha256:" + row.contentDigest(),
                DwsMeituanOrderStatusDailyRow.schemaDigest(),
                row.contentDigest(),
                1L,
                (long) row.canonicalBytes().length,
                "DORIS",
                DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID);
    }

    private static String locator(DwsMeituanOrderStatusDailyRow row) {
        return "doris://data_platform_poc/" + DwsMeituanOrderStatusDailyRow.TABLE + "/"
                + row.taskId() + "/" + row.attemptId() + "/"
                + row.fencingToken() + "/" + row.claimGeneration();
    }

    private void stubDwsRow(DwsMeituanOrderStatusDailyRow row) {
        when(jdbc.query(eq(AdsPublishedDwsOrderDailySource.SELECT_SQL), any(RowMapper.class),
                eq(row.taskId()), eq(row.attemptId()),
                eq(row.fencingToken()), eq(row.claimGeneration())))
                .thenReturn(List.of(row));
    }

    private static DwsMeituanOrderStatusDailyRow dwsRow(
            String taskId, String attemptId, long fencingToken, long claimGeneration,
            String statDate, long total, long usable, long notUsable) {
        return new DwsMeituanOrderStatusDailyRow(
                taskId, attemptId, fencingToken, claimGeneration, statDate,
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, total, 1L, 0L, 0L, 1L, 0L, usable, notUsable,
                "2026-12-23T05:17:06Z", DWS_EVIDENCE);
    }
}
