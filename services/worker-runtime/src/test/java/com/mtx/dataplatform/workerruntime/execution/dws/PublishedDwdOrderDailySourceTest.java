package com.mtx.dataplatform.workerruntime.execution.dws;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderReadModel;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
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
 * {@link PublishedDwdOrderDailySource} 的单元测试（E5-04 输入边界）。
 *
 * <p><b>本类锁定的核心不变量</b>：DWS 只消费<b>已发布 DWD Manifest 成员</b>，
 * 不扫描 {@code dwd_meituan_order} 整张物理表。因此断言分三层：</p>
 * <ol>
 *   <li>正向：只按 Manifest 成员的 Claim 四元组精确读取，且读到的内容必须与成员声明的
 *       {@code schemaDigest} / {@code contentDigest} 一致；</li>
 *   <li>反向：成员之外的物理行<b>永远不会被查询</b>（不存在按时间区间扫描全表的语句）；</li>
 *   <li>失败关闭：无已发布输入、摘要不符、成员缺失、locator 非法、多观测矛盾时一律失败，
 *       且不产出任何零值汇总。</li>
 * </ol>
 */
class PublishedDwdOrderDailySourceTest {

    private static final String STAT_DATE = "2026-12-23";
    private static final String DATASET_ID = DwdMeituanOrderReadModel.DATASET_ID;
    private static final String VERSION_ID = "version-dwd-1";
    private static final String PAYLOAD_DIGEST = "a".repeat(64);

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PublishedDatasetVersionClient publishedClient = mock(PublishedDatasetVersionClient.class);

    @Test
    void readsExactlyThePublishedManifestMemberByClaimQuadruple() {
        DwdMeituanOrderRow row = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        stubPublished(List.of(VERSION_ID), member(row));
        stubRow(row);

        var aggregate = source().aggregate(STAT_DATE).orElseThrow();

        assertThat(aggregate.statDate()).isEqualTo(STAT_DATE);
        assertThat(aggregate.dwdRowCount()).isEqualTo(1);
        assertThat(aggregate.orderCountTotal()).isEqualTo(1);
        assertThat(aggregate.orderCountAccepted()).isEqualTo(1);
        assertThat(aggregate.orderCountBusinessUsable()).isEqualTo(1);

        // 只按 Claim 四元组精确读取：不存在按 order_created_at 区间扫描全表的查询。
        verify(jdbc).query(eq(PublishedDwdOrderDailySource.SELECT_SQL),
                any(RowMapper.class), eq("task-dwd-1"), eq("attempt-1"), eq(1L), eq(1L));
    }

    @Test
    void unpublishedPhysicalRowIsNeverRead() {
        // 已发布成员只有 task-dwd-1；物理表里另有一行 task-dwd-unpublished 从未发布。
        DwdMeituanOrderRow published = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        DwdMeituanOrderRow unpublished = dwdRow("task-dwd-unpublished", "attempt-x", 1L, 1L,
                "ORDER-2", "CANCELLED", "VERIFIED_OFFICIAL", STAT_DATE);
        stubPublished(List.of(VERSION_ID), member(published));
        stubRow(published);
        stubRow(unpublished);

        var aggregate = source().aggregate(STAT_DATE).orElseThrow();

        // 未发布行的订单不得进入汇总：只有 1 单且状态为 ACCEPTED。
        assertThat(aggregate.orderCountTotal()).isEqualTo(1);
        assertThat(aggregate.orderCountCancelled()).isZero();
        // 未发布行的 Claim 四元组从未被查询过。
        verify(jdbc, never()).query(eq(PublishedDwdOrderDailySource.SELECT_SQL), any(RowMapper.class),
                eq("task-dwd-unpublished"), anyString(), anyLong(), anyLong());
    }

    @Test
    void multiplePublishedVersionsAreUnionedByClaimIdentityWithoutDoubleCounting() {
        // DWD 是「一次发布一个成员」的模型：两个版本各发布一行。
        // 同一物理行被两个版本同时引用时，只计入一次。
        DwdMeituanOrderRow first = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        DwdMeituanOrderRow second = dwdRow("task-dwd-2", "attempt-2", 1L, 1L,
                "ORDER-2", "COMPLETED", "VERIFIED_OFFICIAL", STAT_DATE);
        when(publishedClient.listPublishedVersionIds(DATASET_ID))
                .thenReturn(List.of("version-dwd-1", "version-dwd-2", "version-dwd-3"));
        when(publishedClient.findPublished(DATASET_ID, "version-dwd-1"))
                .thenReturn(Optional.of(snapshot(member(first))));
        when(publishedClient.findPublished(DATASET_ID, "version-dwd-2"))
                .thenReturn(Optional.of(snapshot(member(second))));
        // 第三个版本重复引用了第一行（同一 Claim 四元组）。
        when(publishedClient.findPublished(DATASET_ID, "version-dwd-3"))
                .thenReturn(Optional.of(snapshot(member(first))));
        stubRow(first);
        stubRow(second);

        var aggregate = source().aggregate(STAT_DATE).orElseThrow();

        // 两个不同订单各一行；重复发布的那一行不虚增物理行数。
        assertThat(aggregate.dwdRowCount()).isEqualTo(2);
        assertThat(aggregate.orderCountTotal()).isEqualTo(2);
        assertThat(aggregate.orderCountAccepted()).isEqualTo(1);
        assertThat(aggregate.orderCountCompleted()).isEqualTo(1);
    }

    @Test
    void noPublishedVersionFailsClosedInsteadOfProducingZeroSummary() {
        when(publishedClient.listPublishedVersionIds(DATASET_ID)).thenReturn(List.of());

        assertThatThrownBy(() -> source().aggregate(STAT_DATE))
                .isInstanceOf(PublishedDwdOrderDailySource.DwdPublishedInputException.class)
                .hasMessageContaining("MEITUAN_DWS_DWD_INPUT_NOT_PUBLISHED");
        // 没有已发布版本时不得访问物理表。
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(), any(), any(), any());
    }

    @Test
    void publicationControlFailureIsReportedAsUnavailableNotAsEmptyDay() {
        when(publishedClient.listPublishedVersionIds(DATASET_ID))
                .thenThrow(new IllegalStateException("platform-management down"));

        assertThatThrownBy(() -> source().aggregate(STAT_DATE))
                .isInstanceOf(PublishedDwdOrderDailySource.DwdPublishedInputException.class)
                .hasMessageContaining("MEITUAN_DWS_DWD_PUBLICATION_UNAVAILABLE");
    }

    @Test
    void schemaDigestMismatchIsRejectedBeforeAnyRowIsRead() {
        DwdMeituanOrderRow row = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        PublishedDatasetSnapshot.Member wrongSchema = new PublishedDatasetSnapshot.Member(
                DwdMeituanOrderRow.TABLE, DwdMeituanOrderRow.LOGICAL_OBJECT_ID,
                "OBJECT", locator(row), "sha256:" + row.contentDigest(),
                "b".repeat(64), row.contentDigest(), 1L, (long) row.canonicalBytes().length,
                "DORIS", DwdMeituanOrderRow.STORAGE_PROFILE_ID);
        stubPublished(List.of(VERSION_ID), wrongSchema);

        assertThatThrownBy(() -> source().aggregate(STAT_DATE))
                .isInstanceOf(PublishedDwdOrderDailySource.DwdPublishedInputException.class)
                .hasMessageContaining("MEITUAN_DWS_DWD_SCHEMA_DIGEST_MISMATCH");
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(), any(), any(), any());
    }

    @Test
    void contentDigestMismatchFailsSoUnpublishedContentCannotBeConsumed() {
        // 物理行内容与 Manifest 声明的 contentDigest 不同 → 不是发布时那一行，必须失败。
        DwdMeituanOrderRow row = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        PublishedDatasetSnapshot.Member tampered = new PublishedDatasetSnapshot.Member(
                DwdMeituanOrderRow.TABLE, DwdMeituanOrderRow.LOGICAL_OBJECT_ID,
                "OBJECT", locator(row), "sha256:" + row.contentDigest(),
                DwdMeituanOrderRow.schemaDigest(), "0".repeat(64), 1L,
                (long) row.canonicalBytes().length, "DORIS", DwdMeituanOrderRow.STORAGE_PROFILE_ID);
        stubPublished(List.of(VERSION_ID), tampered);
        stubRow(row);

        assertThatThrownBy(() -> source().aggregate(STAT_DATE))
                .isInstanceOf(PublishedDwdOrderDailySource.DwdPublishedInputException.class)
                .hasMessageContaining("MEITUAN_DWS_DWD_CONTENT_DIGEST_MISMATCH");
    }

    @Test
    void missingPhysicalRowForAPublishedMemberFails() {
        DwdMeituanOrderRow row = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        stubPublished(List.of(VERSION_ID), member(row));
        when(jdbc.query(eq(PublishedDwdOrderDailySource.SELECT_SQL), any(RowMapper.class),
                anyString(), anyString(), anyLong(), anyLong())).thenReturn(List.of());

        assertThatThrownBy(() -> source().aggregate(STAT_DATE))
                .isInstanceOf(PublishedDwdOrderDailySource.DwdPublishedInputException.class)
                .hasMessageContaining("MEITUAN_DWS_DWD_ROW_NOT_FOUND");
    }

    @Test
    void locatorForAnotherTableOrStorageProfileIsRejected() {
        DwdMeituanOrderRow row = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        // 指向别的表：即使 Claim 四元组正确也不能读。
        stubPublished(List.of(VERSION_ID), new PublishedDatasetSnapshot.Member(
                DwdMeituanOrderRow.TABLE, DwdMeituanOrderRow.LOGICAL_OBJECT_ID,
                "OBJECT", "doris://data_platform_poc/dws_meituan_order_status_daily/task-dwd-1/attempt-1/1/1",
                "sha256:" + row.contentDigest(), DwdMeituanOrderRow.schemaDigest(),
                row.contentDigest(), 1L, (long) row.canonicalBytes().length,
                "DORIS", DwdMeituanOrderRow.STORAGE_PROFILE_ID));
        assertThatThrownBy(() -> source().aggregate(STAT_DATE))
                .isInstanceOf(PublishedDwdOrderDailySource.DwdPublishedInputException.class)
                .hasMessageContaining("MEITUAN_DWS_DWD_PHYSICAL_LOCATOR_INVALID");

        // 指向别的存储 profile：必须拒绝，防止跨数据集串读。
        stubPublished(List.of(VERSION_ID), new PublishedDatasetSnapshot.Member(
                DwdMeituanOrderRow.TABLE, DwdMeituanOrderRow.LOGICAL_OBJECT_ID,
                "OBJECT", locator(row), "sha256:" + row.contentDigest(),
                DwdMeituanOrderRow.schemaDigest(), row.contentDigest(), 1L,
                (long) row.canonicalBytes().length,
                "DORIS", "doris-example-dws-meituan-order-status-daily-v1"));
        assertThatThrownBy(() -> source().aggregate(STAT_DATE))
                .isInstanceOf(PublishedDwdOrderDailySource.DwdPublishedInputException.class)
                .hasMessageContaining("MEITUAN_DWS_DWD_STORAGE_PROFILE_MISMATCH");
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(), any(), any(), any());
    }

    @Test
    void contradictoryPublishedObservationsForTheSameInstantFailClosed() {
        // 同一订单、同一 source_event_at，两条已发布观测的状态不同：
        // 聚合口径无法判断哪个正确（task_id 是随机 UUID），必须失败而不是挑选一条。
        DwdMeituanOrderRow accepted = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        DwdMeituanOrderRow cancelled = dwdRow("task-dwd-2", "attempt-2", 1L, 1L,
                "ORDER-1", "CANCELLED", "VERIFIED_OFFICIAL", STAT_DATE);
        when(publishedClient.listPublishedVersionIds(DATASET_ID))
                .thenReturn(List.of("version-dwd-1", "version-dwd-2"));
        when(publishedClient.findPublished(DATASET_ID, "version-dwd-1"))
                .thenReturn(Optional.of(snapshot(member(accepted))));
        when(publishedClient.findPublished(DATASET_ID, "version-dwd-2"))
                .thenReturn(Optional.of(snapshot(member(cancelled))));
        stubRow(accepted);
        stubRow(cancelled);

        assertThatThrownBy(() -> source().aggregate(STAT_DATE))
                .isInstanceOf(PublishedDwdOrderDailySource.InconsistentDwdInputException.class)
                .hasMessageContaining("MEITUAN_DWS_DWD_INPUT_INCONSISTENT")
                .satisfies(thrown -> {
                    var inconsistent = (PublishedDwdOrderDailySource.InconsistentDwdInputException) thrown;
                    assertThat(inconsistent.statDate()).isEqualTo(STAT_DATE);
                    assertThat(inconsistent.orderId()).isEqualTo("ORDER-1");
                    assertThat(inconsistent.sourceEventAt()).isEqualTo("2026-12-23T05:17:06Z");
                });
    }

    @Test
    void duplicateObservationsWithIdenticalBusinessValuesAreAccepted() {
        // 同一订单同一时刻的重复发布（业务值相同）是允许的：重复规模由 dwd_row_count 暴露。
        DwdMeituanOrderRow first = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        DwdMeituanOrderRow second = dwdRow("task-dwd-2", "attempt-2", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        when(publishedClient.listPublishedVersionIds(DATASET_ID))
                .thenReturn(List.of("version-dwd-1", "version-dwd-2"));
        when(publishedClient.findPublished(DATASET_ID, "version-dwd-1"))
                .thenReturn(Optional.of(snapshot(member(first))));
        when(publishedClient.findPublished(DATASET_ID, "version-dwd-2"))
                .thenReturn(Optional.of(snapshot(member(second))));
        stubRow(first);
        stubRow(second);

        var aggregate = source().aggregate(STAT_DATE).orElseThrow();

        assertThat(aggregate.dwdRowCount()).isEqualTo(2);
        assertThat(aggregate.orderCountTotal()).isEqualTo(1);
        assertThat(aggregate.orderCountAccepted()).isEqualTo(1);
    }

    @Test
    void dayWithoutPublishedRowsReturnsEmptyInsteadOfZeroSummary() {
        // 已发布版本里的行不属于该统计日 → 该日无输入，返回 empty（由调用方失败关闭）。
        DwdMeituanOrderRow otherDay = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", "2026-12-22");
        stubPublished(List.of(VERSION_ID), member(otherDay));
        stubRow(otherDay);

        assertThat(source().aggregate(STAT_DATE)).isEmpty();
    }

    @Test
    void invalidStatDateIsRejectedBeforeAnyRemoteCall() {
        assertThatThrownBy(() -> source().aggregate("2026-02-30"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MEITUAN_DWS_STAT_DATE_INVALID");
        verify(publishedClient, never()).listPublishedVersionIds(anyString());
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(), any(), any(), any());
    }

    @Test
    void timestampFormatViolationFailsClosed() {
        // 小数秒会让「字典序等价时间序」失效：区间筛选与去重排序都会静默出错。
        DwdMeituanOrderRow row = dwdRow("task-dwd-1", "attempt-1", 1L, 1L,
                "ORDER-1", "ACCEPTED", "VERIFIED_OFFICIAL", STAT_DATE);
        DwdMeituanOrderRow millis = new DwdMeituanOrderRow(
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.orderId(), row.sourceAppId(), row.poiCode(), row.poiName(),
                row.rawStatus(), row.orderStatus(), row.statusMappingEvidence(), row.rawPayType(),
                row.totalAmountYuan(), row.originalAmountYuan(), row.shippingFeeYuan(),
                row.onlinePaymentCent(), row.poiReceiveCent(), row.logisticsFeeCent(),
                row.platformServiceFeeCent(), row.itemCount(),
                "2026-12-23T05:17:06.500Z", "2026-12-23T05:17:06Z",
                row.sourceUpdatedAt(), row.sourceTaskId(), row.sourceAttemptId(),
                row.sourceRawPayloadSha256());
        stubPublished(List.of(VERSION_ID), member(millis));
        stubRow(millis);

        assertThatThrownBy(() -> source().aggregate(STAT_DATE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MEITUAN_DWS_TIMESTAMP_FORMAT_UNSUPPORTED");
    }

    // ---------------------------------------------------------------- fixtures

    private PublishedDwdOrderDailySource source() {
        return new PublishedDwdOrderDailySource(jdbc, publishedClient);
    }

    private void stubPublished(List<String> versionIds, PublishedDatasetSnapshot.Member... members) {
        when(publishedClient.listPublishedVersionIds(DATASET_ID)).thenReturn(versionIds);
        for (String versionId : versionIds) {
            when(publishedClient.findPublished(DATASET_ID, versionId))
                    .thenReturn(Optional.of(snapshot(members)));
        }
    }

    private static PublishedDatasetSnapshot snapshot(PublishedDatasetSnapshot.Member... members) {
        return new PublishedDatasetSnapshot(
                DATASET_ID,
                VERSION_ID, "v1",
                "publication-dwd-1", "PUBLISH",
                1L,
                "manifest-dwd-1", "b".repeat(64), "2",
                1L,
                "dwd-meituan-order-v1",
                DwdMeituanOrderReadModel.CONTRACT_ID, DwdMeituanOrderReadModel.CONTRACT_VERSION,
                "c".repeat(64),
                members.length,
                LocalDateTime.of(2026, 12, 23, 10, 0),
                List.of(members));
    }

    private static PublishedDatasetSnapshot.Member member(DwdMeituanOrderRow row) {
        return new PublishedDatasetSnapshot.Member(
                DwdMeituanOrderRow.TABLE,
                DwdMeituanOrderRow.LOGICAL_OBJECT_ID,
                "OBJECT",
                locator(row),
                "sha256:" + row.contentDigest(),
                DwdMeituanOrderRow.schemaDigest(),
                row.contentDigest(),
                1L,
                (long) row.canonicalBytes().length,
                "DORIS",
                DwdMeituanOrderRow.STORAGE_PROFILE_ID);
    }

    private static String locator(DwdMeituanOrderRow row) {
        return "doris://data_platform_poc/" + DwdMeituanOrderRow.TABLE + "/"
                + row.taskId() + "/" + row.attemptId() + "/"
                + row.fencingToken() + "/" + row.claimGeneration();
    }

    private void stubRow(DwdMeituanOrderRow row) {
        when(jdbc.query(eq(PublishedDwdOrderDailySource.SELECT_SQL), any(RowMapper.class),
                eq(row.taskId()), eq(row.attemptId()),
                eq(row.fencingToken()), eq(row.claimGeneration())))
                .thenReturn(List.of(row));
    }

    private static DwdMeituanOrderRow dwdRow(
            String taskId, String attemptId, long fencingToken, long claimGeneration,
            String orderId, String orderStatus, String evidence, String statDate) {
        // 该统计日的北京 13:17:06 = 05:17:06Z，落在 [前一日16:00Z, 当日16:00Z) 区间内。
        return new DwdMeituanOrderRow(
                taskId, attemptId, fencingToken, claimGeneration,
                orderId, "10001", "2000001", "合成门店",
                "8", orderStatus, evidence, "2",
                "123.45", "150.00", "5.50",
                12345L, 9000L, 550L, 456L,
                5, statDate + "T03:26:21Z", "2026-12-23T05:17:06Z", "2026-12-23T05:17:06Z",
                "ods-task-1", "ods-attempt-1", PAYLOAD_DIGEST);
    }
}
