package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DwsMeituanOrderStatusDailyVerificationPlugin;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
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
 * 验证 Platform Management 对 DWS 订单按日状态汇总物理行的核验口径（E5-01-02 §2.5.3）。
 *
 * <p>Mock JDBC，不连接 Doris。与 {@code DorisPhysicalOutputVerifierDimMeituanOrderStatusTest} 对称：
 * 本表<b>零可空列</b>，因此额外覆盖「可空声明漂移必须被拒绝」的失败关闭行为。
 * 本类是第 6 处按表复制的验证入口，其存在本身即 Q5 决策的落地证据。</p>
 */
class DorisPhysicalOutputVerifierDwsMeituanOrderStatusDailyTest {

    private static final String TASK_ID = "task-dws-1";
    private static final String ATTEMPT_ID = "attempt-dws-1";
    private static final long FENCING_TOKEN = 1L;
    private static final long CLAIM_GENERATION = 1L;
    private static final String LOCATOR =
            "doris://data_platform_poc/dws_meituan_order_status_daily/task-dws-1/attempt-dws-1/1/1";
    private static final String EVIDENCE_DIGEST =
            "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd";

    private static DwsMeituanOrderStatusDailyRow row() {
        return new DwsMeituanOrderStatusDailyRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "2026-12-23",
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                "2026-12-23T05:17:06Z", EVIDENCE_DIGEST);
    }

    @Test
    void verifiesSchemaSingleRowAndCanonicalContentEvidence() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DwsMeituanOrderStatusDailyRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedSchemaDigest())
                .isEqualTo(DwsMeituanOrderStatusDailyRow.schemaDigest());
        assertThat(result.observedContentDigest()).isEqualTo(row.contentDigest());
        assertThat(result.observedObjectVersion()).isEqualTo("sha256:" + row.contentDigest());
        assertThat(result.observedRowCount()).isEqualTo(1L);
        assertThat(result.observedByteSize()).isEqualTo((long) row.canonicalBytes().length);
    }

    @Test
    void rejectsWhenAPhysicalColumnIsWronglyDeclaredNullable() {
        // 本类型契约声明全部 NOT NULL（零贡献行直接失败，不产出行），DDL 漂移必须被拒绝。
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DwsMeituanOrderStatusDailyRow row = row();
        stubSchema(jdbc, "latest_source_event_at", true);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_SCHEMA_MISMATCH");
    }

    @Test
    void rejectsWhenAPhysicalColumnIsMissing() {
        // 少一列同样必须以 SCHEMA_MISMATCH 失败，而不是静默通过。
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DwsMeituanOrderStatusDailyRow row = row();
        stubSchema(jdbc, "source_evidence_digest", false, true);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_SCHEMA_MISMATCH");
    }

    @Test
    void reportsNotFoundWhenPhysicalRowIsMissing() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DwsMeituanOrderStatusDailyRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of());

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DwsMeituanOrderStatusDailyRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of(row, row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsTamperedContentDigestAndByteSize() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DwsMeituanOrderStatusDailyRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationRequest valid = request(row);
        PhysicalOutputVerifier.VerificationResult tamperedDigest = DorisVerifierTestFactory.create(jdbc)
                .verify(withMember(valid, new OutputManifest.Member(
                        DwsMeituanOrderStatusDailyRow.TABLE,
                        DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        valid.member().physicalObjectVersion(),
                        valid.member().schemaDigest(),
                        "c".repeat(64),
                        valid.member().rowCount(),
                        valid.member().byteSize(),
                        "DORIS",
                        DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID)));
        assertThat(tamperedDigest.diagnosticCode()).isEqualTo("CONTENT_DIGEST_MISMATCH");

        PhysicalOutputVerifier.VerificationResult tamperedSize = DorisVerifierTestFactory.create(jdbc)
                .verify(withMember(valid, new OutputManifest.Member(
                        DwsMeituanOrderStatusDailyRow.TABLE,
                        DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        valid.member().physicalObjectVersion(),
                        valid.member().schemaDigest(),
                        valid.member().contentDigest(),
                        valid.member().rowCount(),
                        valid.member().byteSize() + 1,
                        "DORIS",
                        DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID)));
        assertThat(tamperedSize.diagnosticCode()).isEqualTo("BYTE_SIZE_MISMATCH");
    }

    @Test
    void rejectsRowCountOtherThanOne() {
        // 一次 Claim 恰好一行；rowCount != 1 必须失败。
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DwsMeituanOrderStatusDailyRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationRequest valid = request(row);
        PhysicalOutputVerifier.VerificationResult result = DorisVerifierTestFactory.create(jdbc)
                .verify(withMember(valid, new OutputManifest.Member(
                        DwsMeituanOrderStatusDailyRow.TABLE,
                        DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        valid.member().physicalObjectVersion(),
                        valid.member().schemaDigest(),
                        valid.member().contentDigest(),
                        2L,
                        valid.member().byteSize(),
                        "DORIS",
                        DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID)));

        assertThat(result.diagnosticCode()).isEqualTo("ROW_COUNT_MISMATCH");
    }

    @Test
    void rejectsManifestThatDeclaresAnotherDataset() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DwsMeituanOrderStatusDailyRow row = row();
        stubSchema(jdbc, null, false);
        PhysicalOutputVerifier.VerificationRequest valid = request(row);
        // 用 DIM 的 objectKey/Profile 伪装：必须拒绝，防止跨数据集串读。
        OutputManifest.Member tampered = new OutputManifest.Member(
                "dim_meituan_order_status", "dim-meituan-order-status", OutputManifest.ObjectKind.OBJECT,
                valid.member().physicalLocator(), valid.member().physicalObjectVersion(),
                valid.member().schemaDigest(), valid.member().contentDigest(),
                valid.member().rowCount(), valid.member().byteSize(),
                "DORIS", "doris-example-dim-meituan-order-status-v1");

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(withMember(valid, tampered));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_MANIFEST_EVIDENCE_INVALID");
    }

    @Test
    void rejectsWorkerOutputV2RuleForTheDwsTable() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verifyWorkerOutputV2(request(row()));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED");
    }

    @Test
    void allowsTheDwsLocatorInTheSharedTableAllowList() {
        // 新表必须进入 locator 白名单，否则核验会以 PHYSICAL_LOCATOR_INVALID 失败。
        // 白名单现在由插件注册表派生：注册了 DWS 插件，其表名即自动可解析。
        Set<String> allowed = DorisVerifierTestFactory.registry(mock(JdbcTemplate.class))
                .allowedLocatorTables();
        assertThat(DorisPhysicalLocators.parse(LOCATOR, allowed).table())
                .isEqualTo("dws_meituan_order_status_daily");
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

    @Test
    void rejectsLocatorForAnotherTableOnTheSameClaimIdentity() {
        Set<String> allowed = DorisVerifierTestFactory.registry(mock(JdbcTemplate.class))
                .allowedLocatorTables();
        String otherTable = "doris://data_platform_poc/dwd_meituan_order/task-dws-1/attempt-dws-1/1/1";
        // 表名不在 DWS 分支的判定内，但必须仍属白名单；用非白名单表验证拒绝路径。
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                "doris://data_platform_poc/not_a_table/task-dws-1/attempt-dws-1/1/1",
                allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION)).isFalse();
        assertThat(DorisPhysicalLocators.parse(otherTable, allowed).table()).isEqualTo("dwd_meituan_order");
    }

    // ---------------------------------------------------------------- fixtures

    private static PhysicalOutputVerifier.VerificationRequest request(
            DwsMeituanOrderStatusDailyRow row) {
        return new PhysicalOutputVerifier.VerificationRequest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "manifest-dws-1", "b".repeat(64),
                new OutputManifest.Member(
                        DwsMeituanOrderStatusDailyRow.TABLE,
                        DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        "sha256:" + row.contentDigest(),
                        DwsMeituanOrderStatusDailyRow.schemaDigest(),
                        row.contentDigest(),
                        1L,
                        (long) row.canonicalBytes().length,
                        "DORIS",
                        DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID));
    }

    private static PhysicalOutputVerifier.VerificationRequest withMember(
            PhysicalOutputVerifier.VerificationRequest valid, OutputManifest.Member member) {
        return new PhysicalOutputVerifier.VerificationRequest(
                valid.taskId(), valid.attemptId(), valid.fencingToken(), valid.claimGeneration(),
                valid.manifestId(), valid.manifestDigest(), member);
    }

    private static void stubRow(JdbcTemplate jdbc, List<DwsMeituanOrderStatusDailyRow> rows) {
        when(jdbc.query(eq(DwsMeituanOrderStatusDailyVerificationPlugin.SELECT_SQL),
                anyDwsRowMapper(), eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION)))
                .thenReturn(rows);
    }

    private static void stubSchema(JdbcTemplate jdbc, String columnToForceNullable, boolean forceNullable) {
        stubSchema(jdbc, columnToForceNullable, forceNullable, false);
    }

    /**
     * 用 DESC 期望结构生成 mock：可把某一列的空值标记改成 {@code Yes}（模拟 DDL 漂移），
     * 或直接删除该列（模拟缺列）。
     */
    private static void stubSchema(
            JdbcTemplate jdbc, String column, boolean forceNullable, boolean dropColumn) {
        List<String[]> schema = new ArrayList<>();
        schema.add(new String[]{"task_id", "varchar(128)", "No", "true"});
        schema.add(new String[]{"attempt_id", "varchar(128)", "No", "true"});
        schema.add(new String[]{"fencing_token", "bigint", "No", "true"});
        schema.add(new String[]{"claim_generation", "bigint", "No", "true"});
        schema.add(new String[]{"stat_date", "varchar(10)", "No", "false"});
        schema.add(new String[]{"aggregate_rule_version", "varchar(64)", "No", "false"});
        schema.add(new String[]{"dwd_row_count", "bigint", "No", "false"});
        schema.add(new String[]{"order_count_total", "bigint", "No", "false"});
        schema.add(new String[]{"order_count_accepted", "bigint", "No", "false"});
        schema.add(new String[]{"order_count_completed", "bigint", "No", "false"});
        schema.add(new String[]{"order_count_cancelled", "bigint", "No", "false"});
        schema.add(new String[]{"order_count_unverified", "bigint", "No", "false"});
        schema.add(new String[]{"order_count_unknown", "bigint", "No", "false"});
        schema.add(new String[]{"order_count_business_usable", "bigint", "No", "false"});
        schema.add(new String[]{"order_count_not_business_usable", "bigint", "No", "false"});
        schema.add(new String[]{"latest_source_event_at", "varchar(32)", "No", "false"});
        schema.add(new String[]{"source_evidence_digest", "char(64)", "No", "false"});

        if (dropColumn) {
            schema.removeIf(candidate -> candidate[0].equals(column));
        } else if (forceNullable) {
            schema.replaceAll(candidate -> candidate[0].equals(column)
                    ? new String[]{candidate[0], candidate[1], "Yes", candidate[3]} : candidate);
        }

        when(jdbc.query(eq(DwsMeituanOrderStatusDailyVerificationPlugin.DESCRIBE_SQL),
                any(RowMapper.class)))
                .thenAnswer(invocation -> {
                    RowMapper<?> mapper = invocation.getArgument(1);
                    List<Object> mapped = new ArrayList<>();
                    for (int index = 0; index < schema.size(); index++) {
                        ResultSet resultSet = mock(ResultSet.class);
                        String[] current = schema.get(index);
                        when(resultSet.getString("Field")).thenReturn(current[0]);
                        when(resultSet.getString("Type")).thenReturn(current[1]);
                        when(resultSet.getString("Null")).thenReturn(current[2]);
                        when(resultSet.getString("Key")).thenReturn(current[3]);
                        mapped.add(mapper.mapRow(resultSet, index));
                    }
                    return mapped;
                });
    }

    @SuppressWarnings("unchecked")
    private static RowMapper<DwsMeituanOrderStatusDailyRow> anyDwsRowMapper() {
        return any(RowMapper.class);
    }
}
