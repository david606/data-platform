package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanOrderVerificationPlugin;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证 Platform Management 对美团订单物理行的核验口径。
 *
 * <p>Mock JDBC，不连接 Doris。与 {@code DorisPhysicalOutputVerifierOdsPaymentTest} 对称，
 * 但额外覆盖本表独有的<b>可空列</b>：{@code DESC} 的 {@code Null=Yes} 必须被接受，
 * 而任何一处可空声明漂移都必须被拒绝。</p>
 */
class DorisPhysicalOutputVerifierOdsMeituanOrderTest {

    private static final String TASK_ID = "task-mt-1";
    private static final String ATTEMPT_ID = "attempt-mt-1";
    private static final long FENCING_TOKEN = 5L;
    private static final long CLAIM_GENERATION = 2L;
    private static final String LOCATOR =
            "doris://data_platform_poc/ods_meituan_order/task-mt-1/attempt-mt-1/5/2";
    private static final String DIGEST = "a".repeat(64);

    private static OdsMeituanOrderRow row() {
        return new OdsMeituanOrderRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "441", "9000000000000000001", "10001", "2000001", null,
                "2", "2", "17.25", "33.45", "3.70",
                null, null, null, null, 4,
                "2026-12-06T06:43:23Z", "2026-12-06T06:43:35Z", null,
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void verifiesSchemaSingleRowAndCanonicalContentEvidenceWithNulls() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanOrderRow row = row();
        stubSchema(jdbc, "poi_name", false);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedSchemaDigest()).isEqualTo(OdsMeituanOrderRow.schemaDigest());
        assertThat(result.observedContentDigest()).isEqualTo(row.contentDigest());
        assertThat(result.observedObjectVersion()).isEqualTo("sha256:" + row.contentDigest());
        assertThat(result.observedRowCount()).isEqualTo(1L);
        assertThat(result.observedByteSize()).isEqualTo((long) row.canonicalBytes().length);
    }

    @Test
    void rejectsWhenANullableColumnIsDeclaredNotNullInThePhysicalTable() {
        // 模拟 DDL 漏写 NULL：Schema 与契约漂移必须被拒绝，而不是静默接受。
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanOrderRow row = row();
        stubSchema(jdbc, "poi_name", true);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_MEITUAN_ORDER_SCHEMA_MISMATCH");
    }

    @Test
    void reportsNotFoundWhenPhysicalRowIsMissing() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanOrderRow row = row();
        stubSchema(jdbc, "poi_name", false);
        stubRow(jdbc, List.of());

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_MEITUAN_ORDER_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanOrderRow row = row();
        stubSchema(jdbc, "poi_name", false);
        stubRow(jdbc, List.of(row, row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_MEITUAN_ORDER_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsManifestThatDeclaresAnotherDataset() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanOrderRow row = row();
        stubSchema(jdbc, "poi_name", false);
        PhysicalOutputVerifier.VerificationRequest valid = request(row);
        // 用 ODS Payment 的 objectKey/Profile 伪装：必须拒绝，防止跨数据集串读。
        OutputManifest.Member tampered = new OutputManifest.Member(
                "ods_payment_poc", "ods-payment-poc", OutputManifest.ObjectKind.OBJECT,
                valid.member().physicalLocator(), valid.member().physicalObjectVersion(),
                valid.member().schemaDigest(), valid.member().contentDigest(),
                valid.member().rowCount(), valid.member().byteSize(),
                "DORIS", "doris-ods-payment-poc-v1");

        PhysicalOutputVerifier.VerificationResult result = DorisVerifierTestFactory.create(jdbc).verify(
                new PhysicalOutputVerifier.VerificationRequest(
                        valid.taskId(), valid.attemptId(), valid.fencingToken(), valid.claimGeneration(),
                        valid.manifestId(), valid.manifestDigest(), tampered));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_MEITUAN_ORDER_MANIFEST_EVIDENCE_INVALID");
    }

    @Test
    void rejectsWorkerOutputV2RuleForTheMeituanTable() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsMeituanOrderRow row = row();

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verifyWorkerOutputV2(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED");
    }

    @Test
    void allowsTheMeituanLocatorInTheSharedTableAllowList() {
        // M1：新表必须进入 locator 白名单，否则核验会以 PHYSICAL_LOCATOR_INVALID 失败。
        // 白名单现在由插件注册表派生：注册了美团 ODS 插件，其表名即自动可解析。
        Set<String> allowed = DorisVerifierTestFactory.registry(mock(JdbcTemplate.class))
                .allowedLocatorTables();
        assertThat(DorisPhysicalLocators.parse(LOCATOR, allowed).table()).isEqualTo("ods_meituan_order");
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                LOCATOR, allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION)).isTrue();
    }

    // ---------------------------------------------------------------- fixtures

    private static PhysicalOutputVerifier.VerificationRequest request(OdsMeituanOrderRow row) {
        return new PhysicalOutputVerifier.VerificationRequest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "manifest-mt-1", "b".repeat(64),
                new OutputManifest.Member(
                        OdsMeituanOrderRow.TABLE,
                        OdsMeituanOrderRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        "sha256:" + row.contentDigest(),
                        OdsMeituanOrderRow.schemaDigest(),
                        row.contentDigest(),
                        1L,
                        (long) row.canonicalBytes().length,
                        "DORIS",
                        OdsMeituanOrderRow.STORAGE_PROFILE_ID));
    }

    private static void stubRow(JdbcTemplate jdbc, List<OdsMeituanOrderRow> rows) {
        when(jdbc.query(eq(OdsMeituanOrderVerificationPlugin.SELECT_SQL),
                anyMeituanRowMapper(), eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION)))
                .thenReturn(rows);
    }

    /**
     * 用 DESCRIBE 期望结构生成 mock，可把某一列的空值标记改成 {@code No} 以模拟 DDL 漂移。
     */
    private static void stubSchema(JdbcTemplate jdbc, String columnToForceNotNull, boolean forceNotNull) {
        List<String[]> schema = new ArrayList<>();
        schema.add(new String[]{"task_id", "varchar(128)", "No", "true"});
        schema.add(new String[]{"attempt_id", "varchar(128)", "No", "true"});
        schema.add(new String[]{"fencing_token", "bigint", "No", "true"});
        schema.add(new String[]{"claim_generation", "bigint", "No", "true"});
        schema.add(new String[]{"callback_type", "varchar(16)", "No", "false"});
        schema.add(new String[]{"order_id", "varchar(128)", "No", "false"});
        schema.add(new String[]{"source_app_id", "varchar(64)", "No", "false"});
        schema.add(new String[]{"poi_code", "varchar(64)", "No", "false"});
        schema.add(new String[]{"poi_name", "varchar(256)", "Yes", "false"});
        schema.add(new String[]{"raw_status", "varchar(16)", "No", "false"});
        schema.add(new String[]{"raw_pay_type", "varchar(16)", "No", "false"});
        schema.add(new String[]{"total_amount_yuan", "decimal(18,2)", "No", "false"});
        schema.add(new String[]{"original_amount_yuan", "decimal(18,2)", "No", "false"});
        schema.add(new String[]{"shipping_fee_yuan", "decimal(18,2)", "No", "false"});
        schema.add(new String[]{"online_payment_cent", "bigint", "Yes", "false"});
        schema.add(new String[]{"poi_receive_cent", "bigint", "Yes", "false"});
        schema.add(new String[]{"logistics_fee_cent", "bigint", "Yes", "false"});
        schema.add(new String[]{"platform_service_fee_cent", "bigint", "Yes", "false"});
        schema.add(new String[]{"item_count", "int", "No", "false"});
        schema.add(new String[]{"order_created_at", "varchar(32)", "No", "false"});
        schema.add(new String[]{"source_event_at", "varchar(32)", "No", "false"});
        schema.add(new String[]{"source_updated_at", "varchar(32)", "Yes", "false"});
        schema.add(new String[]{"input_ref", "varchar(512)", "No", "false"});
        schema.add(new String[]{"input_version", "varchar(256)", "No", "false"});
        schema.add(new String[]{"input_content_type", "varchar(128)", "No", "false"});
        schema.add(new String[]{"raw_payload_sha256", "char(64)", "No", "false"});

        if (forceNotNull) {
            schema.replaceAll(column -> column[0].equals(columnToForceNotNull)
                    ? new String[]{column[0], column[1], "No", column[3]} : column);
        }

        when(jdbc.query(eq(OdsMeituanOrderVerificationPlugin.DESCRIBE_SQL), any(RowMapper.class)))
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
    private static RowMapper<OdsMeituanOrderRow> anyMeituanRowMapper() {
        return any(RowMapper.class);
    }
}
