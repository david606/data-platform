package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.example.OdsMeituanRefundRow;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanRefundVerificationPlugin;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证 Platform Management 对美团退款观察行的单行核验口径。
 */
class DorisPhysicalOutputVerifierOdsMeituanRefundTest {

    private static final String TASK_ID = "task-mt-refund-1";
    private static final String ATTEMPT_ID = "attempt-mt-refund-1";
    private static final long FENCING_TOKEN = 5L;
    private static final long CLAIM_GENERATION = 2L;
    private static final String LOCATOR =
            "doris://data_platform_poc/ods_meituan_refund/task-mt-refund-1/attempt-mt-refund-1/5/2";
    private static final String DIGEST = "a".repeat(64);

    private static OdsMeituanRefundRow row() {
        return new OdsMeituanRefundRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "refund", "80000000001", "9000000000000000012", "10001", "2000011",
                "agree", "2", null,
                "2026-12-06T06:35:30Z", "2026-12-06T06:35:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void verifiesSchemaSingleRowAndCanonicalContentEvidenceWithNullAmount() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanRefundRow row = row();
        stubSchema(jdbc, false);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedSchemaDigest()).isEqualTo(OdsMeituanRefundRow.schemaDigest());
        assertThat(result.observedContentDigest()).isEqualTo(row.contentDigest());
        assertThat(result.observedRowCount()).isEqualTo(1L);
        assertThat(result.observedByteSize()).isEqualTo((long) row.canonicalBytes().length);
    }

    @Test
    void rejectsWhenNullableAmountIsDeclaredNotNull() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanRefundRow row = row();
        stubSchema(jdbc, true);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_MEITUAN_REFUND_SCHEMA_MISMATCH");
    }

    @Test
    void reportsNotFoundWhenPhysicalRowIsMissing() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanRefundRow row = row();
        stubSchema(jdbc, false);
        stubRow(jdbc, List.of());

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_MEITUAN_REFUND_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanRefundRow row = row();
        stubSchema(jdbc, false);
        stubRow(jdbc, List.of(row, row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_MEITUAN_REFUND_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsManifestThatDeclaresOrderDataset() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanRefundRow row = row();
        stubSchema(jdbc, false);
        PhysicalOutputVerifier.VerificationRequest valid = request(row);
        OutputManifest.Member tampered = new OutputManifest.Member(
                "ods_meituan_order", "ods-meituan-order", OutputManifest.ObjectKind.OBJECT,
                valid.member().physicalLocator(), valid.member().physicalObjectVersion(),
                valid.member().schemaDigest(), valid.member().contentDigest(),
                valid.member().rowCount(), valid.member().byteSize(),
                "DORIS", "doris-example-meituan-order-v1");

        PhysicalOutputVerifier.VerificationResult result = DorisVerifierTestFactory.create(jdbc).verify(
                new PhysicalOutputVerifier.VerificationRequest(
                        valid.taskId(), valid.attemptId(), valid.fencingToken(), valid.claimGeneration(),
                        valid.manifestId(), valid.manifestDigest(), tampered));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_MEITUAN_REFUND_MANIFEST_EVIDENCE_INVALID");
    }

    @Test
    void allowsTheRefundLocatorInTheSharedTableAllowList() {
        Set<String> allowed = DorisVerifierTestFactory.registry(mock(JdbcTemplate.class))
                .allowedLocatorTables();
        assertThat(DorisPhysicalLocators.parse(LOCATOR, allowed).table()).isEqualTo("ods_meituan_refund");
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                LOCATOR, allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION)).isTrue();
    }

    private static PhysicalOutputVerifier.VerificationRequest request(OdsMeituanRefundRow row) {
        return new PhysicalOutputVerifier.VerificationRequest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "manifest-mt-refund-1", "b".repeat(64),
                new OutputManifest.Member(
                        OdsMeituanRefundRow.TABLE,
                        OdsMeituanRefundRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        "sha256:" + row.contentDigest(),
                        OdsMeituanRefundRow.schemaDigest(),
                        row.contentDigest(),
                        1L,
                        (long) row.canonicalBytes().length,
                        "DORIS",
                        OdsMeituanRefundRow.STORAGE_PROFILE_ID));
    }

    private static void stubRow(JdbcTemplate jdbc, List<OdsMeituanRefundRow> rows) {
        when(jdbc.query(eq(OdsMeituanRefundVerificationPlugin.SELECT_SQL),
                anyMeituanRowMapper(), eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION)))
                .thenReturn(rows);
    }

    private static void stubSchema(JdbcTemplate jdbc, boolean forceAmountNotNull) {
        List<String[]> schema = new ArrayList<>();
        schema.add(new String[]{"task_id", "varchar(128)", "No", "true"});
        schema.add(new String[]{"attempt_id", "varchar(128)", "No", "true"});
        schema.add(new String[]{"fencing_token", "bigint", "No", "true"});
        schema.add(new String[]{"claim_generation", "bigint", "No", "true"});
        schema.add(new String[]{"callback_type", "varchar(16)", "No", "false"});
        schema.add(new String[]{"refund_id", "varchar(128)", "No", "false"});
        schema.add(new String[]{"order_id", "varchar(128)", "No", "false"});
        schema.add(new String[]{"source_app_id", "varchar(64)", "No", "false"});
        schema.add(new String[]{"poi_code", "varchar(64)", "No", "false"});
        schema.add(new String[]{"raw_notify_type", "varchar(32)", "No", "false"});
        schema.add(new String[]{"raw_res_type", "varchar(16)", "No", "false"});
        schema.add(new String[]{"refund_amount_yuan", "decimal(18,2)", forceAmountNotNull ? "No" : "Yes", "false"});
        schema.add(new String[]{"refund_created_at", "varchar(32)", "No", "false"});
        schema.add(new String[]{"source_event_at", "varchar(32)", "No", "false"});
        schema.add(new String[]{"input_ref", "varchar(512)", "No", "false"});
        schema.add(new String[]{"input_version", "varchar(256)", "No", "false"});
        schema.add(new String[]{"input_content_type", "varchar(128)", "No", "false"});
        schema.add(new String[]{"raw_payload_sha256", "char(64)", "No", "false"});

        when(jdbc.query(eq(OdsMeituanRefundVerificationPlugin.DESCRIBE_SQL), any(RowMapper.class)))
                .thenAnswer(invocation -> {
                    RowMapper<?> mapper = invocation.getArgument(1);
                    List<Object> mapped = new ArrayList<>();
                    for (int index = 0; index < schema.size(); index++) {
                        ResultSet resultSet = mock(ResultSet.class);
                        String[] column = schema.get(index);
                        when(resultSet.getString("Field")).thenReturn(column[0]);
                        when(resultSet.getString("Type")).thenReturn(column[1]);
                        when(resultSet.getString("Null")).thenReturn(column[2]);
                        when(resultSet.getString("Key")).thenReturn(column[3]);
                        mapped.add(mapper.mapRow(resultSet, index));
                    }
                    return mapped;
                });
    }

    @SuppressWarnings("unchecked")
    private static RowMapper<OdsMeituanRefundRow> anyMeituanRowMapper() {
        return any(RowMapper.class);
    }
}
