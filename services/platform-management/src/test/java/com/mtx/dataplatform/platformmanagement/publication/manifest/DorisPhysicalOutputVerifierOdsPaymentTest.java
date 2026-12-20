package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证 Platform Management 对支付观察物理行的核验口径。
 *
 * <p>Mock JDBC，不连接 Doris。与 {@code DorisPhysicalOutputVerifierOdsOrderTest} 对称：
 * 证明支付观察链路有自己的表结构、Schema Digest 与 Manifest 证据要求，不复用 ODS Order 的判断。</p>
 */
class DorisPhysicalOutputVerifierOdsPaymentTest {

    private static final String TASK_ID = "task-pay-1";
    private static final String ATTEMPT_ID = "attempt-pay-1";
    private static final long FENCING_TOKEN = 7L;
    private static final long CLAIM_GENERATION = 3L;
    private static final String LOCATOR =
            "doris://data_platform_poc/ods_payment_poc/task-pay-1/attempt-pay-1/7/3";

    @Test
    void verifiesSchemaSingleRowAndCanonicalContentEvidence() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsPaymentPocRow row = row();
        stubSchema(jdbc, false);
        when(jdbc.query(eq(DorisPhysicalOutputVerifier.PAYMENT_SELECT_SQL), anyPaymentRowMapper(),
                eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION)))
                .thenReturn(List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                new DorisPhysicalOutputVerifier(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedSchemaDigest()).isEqualTo(OdsPaymentPocRow.schemaDigest());
        assertThat(result.observedContentDigest()).isEqualTo(row.contentDigest());
        assertThat(result.observedObjectVersion()).isEqualTo("sha256:" + row.contentDigest());
        assertThat(result.observedRowCount()).isEqualTo(1L);
        assertThat(result.observedByteSize()).isEqualTo((long) row.canonicalBytes().length);
    }

    @Test
    void rejectsAnUnexpectedPhysicalSchema() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsPaymentPocRow row = row();
        stubSchema(jdbc, true);
        when(jdbc.query(eq(DorisPhysicalOutputVerifier.PAYMENT_SELECT_SQL), anyPaymentRowMapper(),
                eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION)))
                .thenReturn(List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                new DorisPhysicalOutputVerifier(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_PAYMENT_SCHEMA_MISMATCH");
    }

    @Test
    void reportsNotFoundWhenPhysicalRowIsMissing() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsPaymentPocRow row = row();
        stubSchema(jdbc, false);
        when(jdbc.query(eq(DorisPhysicalOutputVerifier.PAYMENT_SELECT_SQL), anyPaymentRowMapper(),
                eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION)))
                .thenReturn(List.of());

        PhysicalOutputVerifier.VerificationResult result =
                new DorisPhysicalOutputVerifier(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_PAYMENT_NOT_FOUND");
    }

    @Test
    void rejectsManifestThatDeclaresAnotherOutputType() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsPaymentPocRow row = row();
        stubSchema(jdbc, false);
        PhysicalOutputVerifier.VerificationRequest valid = request(row);
        // 用 ODS Order 的 objectKey/Profile 伪装支付 Manifest：必须拒绝，防止跨数据集串读。
        OutputManifest.Member tampered = new OutputManifest.Member(
                "ods_order_poc", "ods-order-poc", OutputManifest.ObjectKind.OBJECT,
                valid.member().physicalLocator(), valid.member().physicalObjectVersion(),
                valid.member().schemaDigest(), valid.member().contentDigest(),
                valid.member().rowCount(), valid.member().byteSize(),
                "DORIS", "doris-ods-order-poc-v1");

        PhysicalOutputVerifier.VerificationResult result = new DorisPhysicalOutputVerifier(jdbc).verify(
                new PhysicalOutputVerifier.VerificationRequest(
                        valid.taskId(), valid.attemptId(), valid.fencingToken(), valid.claimGeneration(),
                        valid.manifestId(), valid.manifestDigest(), tampered));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_PAYMENT_MANIFEST_EVIDENCE_INVALID");
    }

    @Test
    void rejectsWorkerOutputV2RuleForPaymentTable() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsPaymentPocRow row = row();

        PhysicalOutputVerifier.VerificationResult result =
                new DorisPhysicalOutputVerifier(jdbc).verifyWorkerOutputV2(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED");
    }

    private static PhysicalOutputVerifier.VerificationRequest request(OdsPaymentPocRow row) {
        return new PhysicalOutputVerifier.VerificationRequest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "manifest-pay-1", "a".repeat(64),
                new OutputManifest.Member(
                        OdsPaymentPocRow.TABLE,
                        OdsPaymentPocRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        "sha256:" + row.contentDigest(),
                        OdsPaymentPocRow.schemaDigest(),
                        row.contentDigest(),
                        1L,
                        (long) row.canonicalBytes().length,
                        "DORIS",
                        OdsPaymentPocRow.STORAGE_PROFILE_ID));
    }

    private static OdsPaymentPocRow row() {
        return new OdsPaymentPocRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "ORDER-PAY-1", "ONLINE", "12.50", "CNY",
                "ingestion-record/pay-1/raw-payload", "v1", "application/json", "a".repeat(64));
    }

    private static void stubSchema(JdbcTemplate jdbc, boolean mismatched) {
        Map<String, String[]> schema = new LinkedHashMap<>();
        schema.put("task_id", new String[]{"task_id", "varchar(128)", "No", "true"});
        schema.put("attempt_id", new String[]{"attempt_id", "varchar(128)", "No", "true"});
        schema.put("fencing_token", new String[]{"fencing_token", "bigint", "No", "true"});
        schema.put("claim_generation", new String[]{"claim_generation", "bigint", "No", "true"});
        schema.put("order_id", new String[]{"order_id", "varchar(128)", "No", "false"});
        schema.put("pay_type", new String[]{"pay_type", "varchar(32)", "No", "false"});
        schema.put("amount", new String[]{"amount",
                mismatched ? "varchar(32)" : "decimal(18,2)", "No", "false"});
        schema.put("currency", new String[]{"currency", "char(3)", "No", "false"});
        schema.put("input_ref", new String[]{"input_ref", "varchar(512)", "No", "false"});
        schema.put("input_version", new String[]{"input_version", "varchar(256)", "No", "false"});
        schema.put("input_content_type", new String[]{"input_content_type", "varchar(128)", "No", "false"});
        schema.put("raw_payload_sha256", new String[]{"raw_payload_sha256", "char(64)", "No", "false"});
        List<String[]> rows = new ArrayList<>(schema.values());

        when(jdbc.query(eq(DorisPhysicalOutputVerifier.PAYMENT_DESCRIBE_SQL), any(RowMapper.class)))
                .thenAnswer(invocation -> {
                    RowMapper<?> mapper = invocation.getArgument(1);
                    List<Object> mapped = new ArrayList<>();
                    for (int index = 0; index < rows.size(); index++) {
                        ResultSet resultSet = mock(ResultSet.class);
                        String[] column = rows.get(index);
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
    private static RowMapper<OdsPaymentPocRow> anyPaymentRowMapper() {
        return any(RowMapper.class);
    }
}
