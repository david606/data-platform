package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DimMeituanOrderStatusVerificationPlugin;
import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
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
 * 验证 Platform Management 对 DIM 美团订单状态维度物理行的核验口径。
 *
 * <p>Mock JDBC，不连接 Doris。与 {@code DorisPhysicalOutputVerifierOdsMeituanOrderTest} 对称，
 * 但本表<b>无空值列</b>，因此额外覆盖「可空声明漂移必须被拒绝」的失败关闭行为。</p>
 */
class DorisPhysicalOutputVerifierDimMeituanOrderStatusTest {

    private static final String TASK_ID = "task-dim-1";
    private static final String ATTEMPT_ID = "attempt-dim-1";
    private static final long FENCING_TOKEN = 3L;
    private static final long CLAIM_GENERATION = 1L;
    private static final String LOCATOR =
            "doris://data_platform_poc/dim_meituan_order_status/task-dim-1/attempt-dim-1/3/1";
    private static final String SOURCE_DIGEST = "a".repeat(64);

    private static DimMeituanOrderStatusRow row() {
        return new DimMeituanOrderStatusRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "2", "UNVERIFIED", "CONFLICT",
                "官方 441 文字未列出该取值，且与官方文字冲突；业务语义未确认",
                false, "DE-EXAMPLE-P1-specification.md §7.3",
                "meituan-order-status/v1",
                "source-task-1", "source-attempt-1", SOURCE_DIGEST);
    }

    @Test
    void verifiesSchemaSingleRowAndCanonicalContentEvidence() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DimMeituanOrderStatusRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedSchemaDigest()).isEqualTo(DimMeituanOrderStatusRow.schemaDigest());
        assertThat(result.observedContentDigest()).isEqualTo(row.contentDigest());
        assertThat(result.observedObjectVersion()).isEqualTo("sha256:" + row.contentDigest());
        assertThat(result.observedRowCount()).isEqualTo(1L);
        assertThat(result.observedByteSize()).isEqualTo((long) row.canonicalBytes().length);
    }

    @Test
    void rejectsWhenAPhysicalColumnIsWronglyDeclaredNullable() {
        // 模拟 DDL 把某列写成 NULL：本类型契约声明全部 NOT NULL，漂移必须被拒绝。
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DimMeituanOrderStatusRow row = row();
        stubSchema(jdbc, "business_usable", true);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_DIM_MEITUAN_ORDER_STATUS_SCHEMA_MISMATCH");
    }

    @Test
    void reportsNotFoundWhenPhysicalRowIsMissing() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DimMeituanOrderStatusRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of());

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_DIM_MEITUAN_ORDER_STATUS_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DimMeituanOrderStatusRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of(row, row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_DIM_MEITUAN_ORDER_STATUS_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsManifestThatDeclaresAnotherDataset() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DimMeituanOrderStatusRow row = row();
        stubSchema(jdbc, null, false);
        PhysicalOutputVerifier.VerificationRequest valid = request(row);
        // 用 DWD 的 objectKey/Profile 伪装：必须拒绝，防止跨数据集串读。
        OutputManifest.Member tampered = new OutputManifest.Member(
                "dwd_meituan_order", "dwd-meituan-order", OutputManifest.ObjectKind.OBJECT,
                valid.member().physicalLocator(), valid.member().physicalObjectVersion(),
                valid.member().schemaDigest(), valid.member().contentDigest(),
                valid.member().rowCount(), valid.member().byteSize(),
                "DORIS", "doris-example-dwd-meituan-order-v1");

        PhysicalOutputVerifier.VerificationResult result = DorisVerifierTestFactory.create(jdbc).verify(
                new PhysicalOutputVerifier.VerificationRequest(
                        valid.taskId(), valid.attemptId(), valid.fencingToken(), valid.claimGeneration(),
                        valid.manifestId(), valid.manifestDigest(), tampered));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_DIM_MEITUAN_ORDER_STATUS_MANIFEST_EVIDENCE_INVALID");
    }

    @Test
    void rejectsWorkerOutputV2RuleForTheDimTable() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DimMeituanOrderStatusRow row = row();

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verifyWorkerOutputV2(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED");
    }

    @Test
    void allowsTheDimLocatorInTheSharedTableAllowList() {
        // 新表必须进入 locator 白名单，否则核验会以 PHYSICAL_LOCATOR_INVALID 失败。
        // 白名单现在由插件注册表派生：注册了 Dim 插件，其表名即自动可解析。
        Set<String> allowed = DorisVerifierTestFactory.registry(mock(JdbcTemplate.class))
                .allowedLocatorTables();
        assertThat(DorisPhysicalLocators.parse(LOCATOR, allowed).table()).isEqualTo("dim_meituan_order_status");
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                LOCATOR, allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION)).isTrue();
    }

    @Test
    void rejectsLocatorThatDoesNotMatchTheClaimIdentity() {
        Set<String> allowed = DorisVerifierTestFactory.registry(mock(JdbcTemplate.class))
                .allowedLocatorTables();
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                LOCATOR, allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN + 1, CLAIM_GENERATION)).isFalse();
    }

    // ---------------------------------------------------------------- fixtures

    private static PhysicalOutputVerifier.VerificationRequest request(DimMeituanOrderStatusRow row) {
        return new PhysicalOutputVerifier.VerificationRequest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "manifest-dim-1", "b".repeat(64),
                new OutputManifest.Member(
                        DimMeituanOrderStatusRow.TABLE,
                        DimMeituanOrderStatusRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        "sha256:" + row.contentDigest(),
                        DimMeituanOrderStatusRow.schemaDigest(),
                        row.contentDigest(),
                        1L,
                        (long) row.canonicalBytes().length,
                        "DORIS",
                        DimMeituanOrderStatusRow.STORAGE_PROFILE_ID));
    }

    private static void stubRow(JdbcTemplate jdbc, List<DimMeituanOrderStatusRow> rows) {
        when(jdbc.query(eq(DimMeituanOrderStatusVerificationPlugin.SELECT_SQL),
                anyDimRowMapper(), eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION)))
                .thenReturn(rows);
    }

    /**
     * 用 DESCRIBE 期望结构生成 mock，可把某一列的空值标记改成 {@code Yes} 以模拟 DDL 漂移。
     */
    private static void stubSchema(JdbcTemplate jdbc, String columnToForceNullable, boolean forceNullable) {
        List<String[]> schema = new ArrayList<>();
        schema.add(new String[]{"task_id", "varchar(128)", "No", "true"});
        schema.add(new String[]{"attempt_id", "varchar(128)", "No", "true"});
        schema.add(new String[]{"fencing_token", "bigint", "No", "true"});
        schema.add(new String[]{"claim_generation", "bigint", "No", "true"});
        schema.add(new String[]{"raw_status", "varchar(16)", "No", "false"});
        schema.add(new String[]{"order_status", "varchar(32)", "No", "false"});
        schema.add(new String[]{"status_mapping_evidence", "varchar(32)", "No", "false"});
        schema.add(new String[]{"status_description", "varchar(512)", "No", "false"});
        schema.add(new String[]{"business_usable", "boolean", "No", "false"});
        schema.add(new String[]{"spec_reference", "varchar(128)", "No", "false"});
        schema.add(new String[]{"mapping_rule_version", "varchar(64)", "No", "false"});
        schema.add(new String[]{"source_task_id", "varchar(128)", "No", "false"});
        schema.add(new String[]{"source_attempt_id", "varchar(128)", "No", "false"});
        schema.add(new String[]{"source_raw_payload_sha256", "char(64)", "No", "false"});

        if (forceNullable) {
            schema.replaceAll(column -> column[0].equals(columnToForceNullable)
                    ? new String[]{column[0], column[1], "Yes", column[3]} : column);
        }

        when(jdbc.query(eq(DimMeituanOrderStatusVerificationPlugin.DESCRIBE_SQL),
                any(RowMapper.class)))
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
    private static RowMapper<DimMeituanOrderStatusRow> anyDimRowMapper() {
        return any(RowMapper.class);
    }
}
