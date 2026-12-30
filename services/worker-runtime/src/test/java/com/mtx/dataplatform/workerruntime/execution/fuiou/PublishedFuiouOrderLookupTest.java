package com.mtx.dataplatform.workerruntime.execution.fuiou;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushReadModel;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PublishedFuiouOrderLookupTest {

    private static final String DIGEST = "c".repeat(64);

    @Test
    void shouldFailWhenNoPublishedVersionContainsOrderNo() {
        OdsFuiouOrderPushRow other = row("task-2", "1000000002", "02");
        PublishedFuiouOrderLookup lookup = lookup(List.of("version-2"), other);
        assertThatThrownBy(() -> lookup.requirePublishedOrder("1000000001"))
                .isInstanceOf(PublishedFuiouOrderLookup.LookupException.class)
                .hasMessage("FUIOU_DWD_ORDER_NOT_PUBLISHED");
    }

    @Test
    void shouldReadHistoricalPublishedOrderAfterPointerMoved() {
        OdsFuiouOrderPushRow order02 = row("task-2", "1000000002", "02");
        OdsFuiouOrderPushRow order01 = row("task-1", "1000000001", "01");
        PublishedDatasetVersionClient client = mock(PublishedDatasetVersionClient.class);
        when(client.listPublishedVersionIds(OdsFuiouOrderPushReadModel.DATASET_ID))
                .thenReturn(List.of("version-02", "version-01"));
        when(client.findPublished(OdsFuiouOrderPushReadModel.DATASET_ID, "version-02"))
                .thenReturn(Optional.of(snapshot("version-02", member(order02))));
        when(client.findPublished(OdsFuiouOrderPushReadModel.DATASET_ID, "version-01"))
                .thenReturn(Optional.of(snapshot("version-01", member(order01))));
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(PublishedFuiouOrderLookup.SELECT_SQL), any(org.springframework.jdbc.core.RowMapper.class),
                eq("task-2"), eq("attempt-1"), eq(1L), eq(1L)))
                .thenReturn(List.of(order02));
        when(jdbc.query(eq(PublishedFuiouOrderLookup.SELECT_SQL), any(org.springframework.jdbc.core.RowMapper.class),
                eq("task-1"), eq("attempt-1"), eq(1L), eq(1L)))
                .thenReturn(List.of(order01));
        PublishedFuiouOrderLookup lookup = new PublishedFuiouOrderLookup(jdbc, client);
        PublishedFuiouOrderLookup.PublishedRow<OdsFuiouOrderPushRow> found =
                lookup.requirePublishedOrder("1000000001");
        assertThat(found.datasetVersionId()).isEqualTo("version-01");
        assertThat(found.row().orderType()).isEqualTo("01");
        assertThat(found.contentDigest()).isEqualTo(order01.contentDigest());
    }

    @Test
    void shouldSkipPublishedMembersWithUnreadableLegacySchema() {
        OdsFuiouOrderPushRow current = row("task-new", "202612301501", "01");
        PublishedDatasetSnapshot.Member legacy = new PublishedDatasetSnapshot.Member(
                "obj-old",
                OdsFuiouOrderPushRow.LOGICAL_OBJECT_ID,
                "OBJECT",
                "doris://data_platform_poc/ods_fuiou_order_push/task-old/attempt-1/1/1",
                "sha256:" + DIGEST,
                "0".repeat(64),
                DIGEST,
                1L,
                10L,
                "DORIS",
                OdsFuiouOrderPushRow.STORAGE_PROFILE_ID);
        PublishedDatasetVersionClient client = mock(PublishedDatasetVersionClient.class);
        when(client.listPublishedVersionIds(OdsFuiouOrderPushReadModel.DATASET_ID))
                .thenReturn(List.of("version-old", "version-new"));
        when(client.findPublished(OdsFuiouOrderPushReadModel.DATASET_ID, "version-old"))
                .thenReturn(Optional.of(snapshot("version-old", legacy)));
        when(client.findPublished(OdsFuiouOrderPushReadModel.DATASET_ID, "version-new"))
                .thenReturn(Optional.of(snapshot("version-new", member(current))));
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(PublishedFuiouOrderLookup.SELECT_SQL), any(org.springframework.jdbc.core.RowMapper.class),
                eq("task-new"), eq("attempt-1"), eq(1L), eq(1L)))
                .thenReturn(List.of(current));
        PublishedFuiouOrderLookup lookup = new PublishedFuiouOrderLookup(jdbc, client);
        PublishedFuiouOrderLookup.PublishedRow<OdsFuiouOrderPushRow> found =
                lookup.requirePublishedOrder("202612301501");
        assertThat(found.datasetVersionId()).isEqualTo("version-new");
        assertThat(found.row().orderNo()).isEqualTo("202612301501");
    }

    @Test
    void shouldNotScanUnpublishedPhysicalRows() {
        PublishedDatasetVersionClient client = mock(PublishedDatasetVersionClient.class);
        when(client.listPublishedVersionIds(OdsFuiouOrderPushReadModel.DATASET_ID))
                .thenReturn(List.of());
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PublishedFuiouOrderLookup lookup = new PublishedFuiouOrderLookup(jdbc, client);
        assertThatThrownBy(() -> lookup.requirePublishedOrder("1000000001"))
                .isInstanceOf(PublishedFuiouOrderLookup.LookupException.class)
                .hasMessage("FUIOU_DWD_ORDER_NOT_PUBLISHED");
    }

    private static PublishedFuiouOrderLookup lookup(List<String> versionIds, OdsFuiouOrderPushRow row) {
        PublishedDatasetVersionClient client = mock(PublishedDatasetVersionClient.class);
        when(client.listPublishedVersionIds(OdsFuiouOrderPushReadModel.DATASET_ID)).thenReturn(versionIds);
        when(client.findPublished(OdsFuiouOrderPushReadModel.DATASET_ID, versionIds.getFirst()))
                .thenReturn(Optional.of(snapshot(versionIds.getFirst(), member(row))));
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(PublishedFuiouOrderLookup.SELECT_SQL), any(org.springframework.jdbc.core.RowMapper.class),
                eq(row.taskId()), eq("attempt-1"), eq(1L), eq(1L)))
                .thenReturn(List.of(row));
        return new PublishedFuiouOrderLookup(jdbc, client);
    }

    private static OdsFuiouOrderPushRow row(String taskId, String orderNo, String orderType) {
        return new OdsFuiouOrderPushRow(
                taskId, "attempt-1", 1, 1,
                orderNo, orderType, "1", "1798443730000", "REDACTED",
                "0", "03", "2750", "2750", "1798443729000", "00", "REDACTED",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    private static PublishedDatasetSnapshot.Member member(OdsFuiouOrderPushRow row) {
        return new PublishedDatasetSnapshot.Member(
                "obj",
                OdsFuiouOrderPushRow.LOGICAL_OBJECT_ID,
                "OBJECT",
                "doris://data_platform_poc/ods_fuiou_order_push/"
                        + row.taskId() + "/attempt-1/1/1",
                "sha256:" + row.contentDigest(),
                OdsFuiouOrderPushRow.schemaDigest(),
                row.contentDigest(),
                1L,
                (long) row.canonicalBytes().length,
                "DORIS",
                OdsFuiouOrderPushRow.STORAGE_PROFILE_ID);
    }

    private static PublishedDatasetSnapshot snapshot(
            String versionId, PublishedDatasetSnapshot.Member member) {
        return new PublishedDatasetSnapshot(
                OdsFuiouOrderPushReadModel.DATASET_ID,
                versionId,
                "1",
                "pub-" + versionId,
                "PUBLISH",
                1L,
                "manifest-1",
                "d".repeat(64),
                "v1",
                1L,
                "schema",
                "contract",
                "v1",
                "e".repeat(64),
                1,
                LocalDateTime.parse("2026-12-30T00:00:00"),
                List.of(member));
    }
}
