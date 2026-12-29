package com.mtx.dataplatform.workerruntime.execution.fuiou;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushReadModel;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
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

class PublishedFuiouPaymentLookupTest {

    private static final String DIGEST = "c".repeat(64);

    @Test
    void shouldFailWhenNoPublishedVersionContainsPaySsn() {
        OdsFuiouPaymentPushRow pay002 = row("task-2", "PAY002", "2");
        PublishedDatasetVersionClient client = mock(PublishedDatasetVersionClient.class);
        when(client.listPublishedVersionIds(OdsFuiouPaymentPushReadModel.DATASET_ID))
                .thenReturn(List.of("version-pay002"));
        when(client.findPublished(OdsFuiouPaymentPushReadModel.DATASET_ID, "version-pay002"))
                .thenReturn(Optional.of(snapshot("version-pay002", member(pay002))));
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(PublishedFuiouPaymentLookup.SELECT_SQL), any(org.springframework.jdbc.core.RowMapper.class),
                eq("task-2"), eq("attempt-1"), eq(1L), eq(1L)))
                .thenReturn(List.of(pay002));
        PublishedFuiouPaymentLookup lookup = new PublishedFuiouPaymentLookup(jdbc, client);
        assertThatThrownBy(() -> lookup.requirePublishedPayment("PAY001"))
                .isInstanceOf(PublishedFuiouPaymentLookup.OriginalPaymentLookupException.class)
                .hasMessage("FUIOU_ORIGINAL_PAYMENT_NOT_PUBLISHED");
    }

    @Test
    void shouldReadHistoricalPublishedPaymentAfterPointerMoved() {
        OdsFuiouPaymentPushRow pay002 = row("task-2", "PAY002", "2");
        OdsFuiouPaymentPushRow pay001 = row("task-1", "PAY001", "1");
        PublishedDatasetVersionClient client = mock(PublishedDatasetVersionClient.class);
        when(client.listPublishedVersionIds(OdsFuiouPaymentPushReadModel.DATASET_ID))
                .thenReturn(List.of("version-pay002", "version-pay001"));
        when(client.findPublished(OdsFuiouPaymentPushReadModel.DATASET_ID, "version-pay002"))
                .thenReturn(Optional.of(snapshot("version-pay002", member(pay002))));
        when(client.findPublished(OdsFuiouPaymentPushReadModel.DATASET_ID, "version-pay001"))
                .thenReturn(Optional.of(snapshot("version-pay001", member(pay001))));
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(PublishedFuiouPaymentLookup.SELECT_SQL), any(org.springframework.jdbc.core.RowMapper.class),
                eq("task-2"), eq("attempt-1"), eq(1L), eq(1L)))
                .thenReturn(List.of(pay002));
        when(jdbc.query(eq(PublishedFuiouPaymentLookup.SELECT_SQL), any(org.springframework.jdbc.core.RowMapper.class),
                eq("task-1"), eq("attempt-1"), eq(1L), eq(1L)))
                .thenReturn(List.of(pay001));
        PublishedFuiouPaymentLookup lookup = new PublishedFuiouPaymentLookup(jdbc, client);
        PublishedFuiouPaymentLookup.OriginalPayment found = lookup.requirePublishedPayment("PAY001");
        assertThat(found.datasetVersionId()).isEqualTo("version-pay001");
        assertThat(found.row().paySsn()).isEqualTo("PAY001");
        assertThat(found.row().payState()).isEqualTo("1");
    }

    @Test
    void shouldReturnTheSameHistoricalPaymentWhenLookupRepeats() {
        OdsFuiouPaymentPushRow pay001 = row("task-1", "E2E20261229PAY001", "1");
        PublishedDatasetVersionClient client = mock(PublishedDatasetVersionClient.class);
        when(client.listPublishedVersionIds(OdsFuiouPaymentPushReadModel.DATASET_ID))
                .thenReturn(List.of("version-7691394d3d8c9c01804a3abe75d949bf"));
        when(client.findPublished(OdsFuiouPaymentPushReadModel.DATASET_ID,
                "version-7691394d3d8c9c01804a3abe75d949bf"))
                .thenReturn(Optional.of(snapshot("version-7691394d3d8c9c01804a3abe75d949bf", member(pay001))));
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(PublishedFuiouPaymentLookup.SELECT_SQL), any(org.springframework.jdbc.core.RowMapper.class),
                eq("task-1"), eq("attempt-1"), eq(1L), eq(1L)))
                .thenReturn(List.of(pay001));
        PublishedFuiouPaymentLookup lookup = new PublishedFuiouPaymentLookup(jdbc, client);
        PublishedFuiouPaymentLookup.OriginalPayment first =
                lookup.requirePublishedPayment("E2E20261229PAY001");
        PublishedFuiouPaymentLookup.OriginalPayment second =
                lookup.requirePublishedPayment("E2E20261229PAY001");
        assertThat(second.datasetVersionId()).isEqualTo(first.datasetVersionId());
        assertThat(second.row()).isEqualTo(first.row());
        assertThat(first.datasetVersionId()).isEqualTo("version-7691394d3d8c9c01804a3abe75d949bf");
    }

    private static OdsFuiouPaymentPushRow row(String taskId, String paySsn, String payState) {
        return new OdsFuiouPaymentPushRow(
                taskId, "attempt-1", 1, 1,
                paySsn, "2026-01-01 12:00:00", "REDACTED_MCHNT", payState,
                null, null, null, "true", "[]", "1500", "0", "{}",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    private static PublishedDatasetSnapshot.Member member(OdsFuiouPaymentPushRow row) {
        return new PublishedDatasetSnapshot.Member(
                "obj",
                OdsFuiouPaymentPushRow.LOGICAL_OBJECT_ID,
                "OBJECT",
                "doris://data_platform_poc/ods_fuiou_payment_push/"
                        + row.taskId() + "/attempt-1/1/1",
                "sha256:" + row.contentDigest(),
                OdsFuiouPaymentPushRow.schemaDigest(),
                row.contentDigest(),
                1L,
                (long) row.canonicalBytes().length,
                "DORIS",
                OdsFuiouPaymentPushRow.STORAGE_PROFILE_ID);
    }

    private static PublishedDatasetSnapshot snapshot(
            String versionId, PublishedDatasetSnapshot.Member member) {
        return new PublishedDatasetSnapshot(
                OdsFuiouPaymentPushReadModel.DATASET_ID,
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
                LocalDateTime.parse("2026-12-29T00:00:00"),
                List.of(member));
    }
}
