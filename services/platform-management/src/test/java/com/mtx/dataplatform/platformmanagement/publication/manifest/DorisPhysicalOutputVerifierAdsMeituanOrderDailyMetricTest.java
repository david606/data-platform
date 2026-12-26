package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.AdsMeituanOrderDailyMetricVerificationPlugin;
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
 * 验证 Platform Management 对 ADS 美团订单日订单量指标物理行的核验口径（P1-A3）。
 *
 * <p><b>本测试同时锁定「不新增平台白名单常量」这一要求</b>：ADS 表只通过新增插件就进入
 * {@link PhysicalOutputVerifierPluginRegistry#allowedLocatorTables()}，平台代码与
 * {@link DorisPhysicalLocators} 均未修改。</p>
 *
 * <p>Mock JDBC，不连接 Doris。本表零可空列，因此额外覆盖「可空声明漂移必须被拒绝」。</p>
 */
class DorisPhysicalOutputVerifierAdsMeituanOrderDailyMetricTest {

    private static final String TASK_ID = "task-ads-1";
    private static final String ATTEMPT_ID = "attempt-ads-1";
    private static final long FENCING_TOKEN = 1L;
    private static final long CLAIM_GENERATION = 1L;
    private static final String LOCATOR =
            "doris://data_platform_poc/ads_meituan_order_daily_metric/task-ads-1/attempt-ads-1/1/1";
    private static final String EVIDENCE_DIGEST =
            "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd";

    private static AdsMeituanOrderDailyMetricRow row() {
        return new AdsMeituanOrderDailyMetricRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "2026-12-23",
                AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
                2L, 1L, 1L, 2L,
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                EVIDENCE_DIGEST);
    }

    @Test
    void verifiesSchemaSingleRowAndCanonicalContentEvidence() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdsMeituanOrderDailyMetricRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedSchemaDigest())
                .isEqualTo(AdsMeituanOrderDailyMetricRow.schemaDigest());
        assertThat(result.observedContentDigest()).isEqualTo(row.contentDigest());
        assertThat(result.observedObjectVersion()).isEqualTo("sha256:" + row.contentDigest());
        assertThat(result.observedRowCount()).isEqualTo(1L);
        assertThat(result.observedByteSize()).isEqualTo((long) row.canonicalBytes().length);
    }

    @Test
    void rejectsWhenAPhysicalColumnIsWronglyDeclaredNullable() {
        // 本类型契约声明全部 NOT NULL（无可用输入时任务失败、不产出行），DDL 漂移必须被拒绝。
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdsMeituanOrderDailyMetricRow row = row();
        stubSchema(jdbc, "source_dws_evidence_digest", true);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_SCHEMA_MISMATCH");
    }

    @Test
    void rejectsWhenAPhysicalColumnIsMissing() {
        // 少一列同样必须以 SCHEMA_MISMATCH 失败，而不是静默通过。
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdsMeituanOrderDailyMetricRow row = row();
        stubSchema(jdbc, "source_dws_row_count", false, true);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_SCHEMA_MISMATCH");
    }

    @Test
    void reportsNotFoundWhenPhysicalRowIsMissing() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdsMeituanOrderDailyMetricRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of());

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdsMeituanOrderDailyMetricRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of(row, row));

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsTamperedContentDigestAndByteSize() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdsMeituanOrderDailyMetricRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationRequest valid = request(row);
        PhysicalOutputVerifier.VerificationResult tamperedDigest = DorisVerifierTestFactory.create(jdbc)
                .verify(withMember(valid, new OutputManifest.Member(
                        AdsMeituanOrderDailyMetricRow.TABLE,
                        AdsMeituanOrderDailyMetricRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        valid.member().physicalObjectVersion(),
                        valid.member().schemaDigest(),
                        "c".repeat(64),
                        valid.member().rowCount(),
                        valid.member().byteSize(),
                        "DORIS",
                        AdsMeituanOrderDailyMetricRow.STORAGE_PROFILE_ID)));
        assertThat(tamperedDigest.diagnosticCode()).isEqualTo("CONTENT_DIGEST_MISMATCH");

        PhysicalOutputVerifier.VerificationResult tamperedSize = DorisVerifierTestFactory.create(jdbc)
                .verify(withMember(valid, new OutputManifest.Member(
                        AdsMeituanOrderDailyMetricRow.TABLE,
                        AdsMeituanOrderDailyMetricRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        valid.member().physicalObjectVersion(),
                        valid.member().schemaDigest(),
                        valid.member().contentDigest(),
                        valid.member().rowCount(),
                        valid.member().byteSize() + 1,
                        "DORIS",
                        AdsMeituanOrderDailyMetricRow.STORAGE_PROFILE_ID)));
        assertThat(tamperedSize.diagnosticCode()).isEqualTo("BYTE_SIZE_MISMATCH");
    }

    @Test
    void rejectsRowCountOtherThanOne() {
        // 一次 Claim 恰好一行；rowCount != 1 必须失败。
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdsMeituanOrderDailyMetricRow row = row();
        stubSchema(jdbc, null, false);
        stubRow(jdbc, List.of(row));

        PhysicalOutputVerifier.VerificationRequest valid = request(row);
        PhysicalOutputVerifier.VerificationResult result = DorisVerifierTestFactory.create(jdbc)
                .verify(withMember(valid, new OutputManifest.Member(
                        AdsMeituanOrderDailyMetricRow.TABLE,
                        AdsMeituanOrderDailyMetricRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        valid.member().physicalObjectVersion(),
                        valid.member().schemaDigest(),
                        valid.member().contentDigest(),
                        2L,
                        valid.member().byteSize(),
                        "DORIS",
                        AdsMeituanOrderDailyMetricRow.STORAGE_PROFILE_ID)));

        assertThat(result.diagnosticCode()).isEqualTo("ROW_COUNT_MISMATCH");
    }

    @Test
    void rejectsManifestThatDeclaresAnotherDataset() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AdsMeituanOrderDailyMetricRow row = row();
        stubSchema(jdbc, null, false);
        PhysicalOutputVerifier.VerificationRequest valid = request(row);
        // 用 DWS 的 objectKey/Profile 伪装：必须拒绝，防止 ADS 与 DWS 跨数据集串读。
        OutputManifest.Member tampered = new OutputManifest.Member(
                DwsMeituanOrderStatusDailyRow.TABLE,
                DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID,
                OutputManifest.ObjectKind.OBJECT,
                valid.member().physicalLocator(), valid.member().physicalObjectVersion(),
                valid.member().schemaDigest(), valid.member().contentDigest(),
                valid.member().rowCount(), valid.member().byteSize(),
                "DORIS", DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID);

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verify(withMember(valid, tampered));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode())
                .isEqualTo("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_MANIFEST_EVIDENCE_INVALID");
    }

    @Test
    void rejectsWorkerOutputV2RuleForTheAdsTable() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        PhysicalOutputVerifier.VerificationResult result =
                DorisVerifierTestFactory.create(jdbc).verifyWorkerOutputV2(request(row()));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED");
    }

    /**
     * 白名单由插件注册表派生：注册 ADS 插件即自动可解析，<b>未新增任何平台白名单常量</b>。
     */
    @Test
    void adsLocatorBecomesResolvableByRegisteringThePluginOnly() {
        Set<String> allowed = DorisVerifierTestFactory.registry(mock(JdbcTemplate.class))
                .allowedLocatorTables();
        assertThat(allowed).contains(AdsMeituanOrderDailyMetricRow.TABLE);
        assertThat(DorisPhysicalLocators.parse(LOCATOR, allowed).table())
                .isEqualTo("ads_meituan_order_daily_metric");
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                LOCATOR, allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION)).isTrue();
        // 未注册的表名仍被拒绝：白名单扩展不等于放开任意表名。
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                "doris://data_platform_poc/ads_not_registered/task-ads-1/attempt-ads-1/1/1",
                allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION)).isFalse();
    }

    @Test
    void rejectsLocatorThatDoesNotMatchTheClaimIdentity() {
        Set<String> allowed = DorisVerifierTestFactory.registry(mock(JdbcTemplate.class))
                .allowedLocatorTables();
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                LOCATOR, allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN + 1, CLAIM_GENERATION)).isFalse();
        // ADS 定位符不能被当成 DWS 表解析：两张表各自独立。
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                "doris://data_platform_poc/dws_meituan_order_status_daily/task-ads-1/attempt-ads-1/1/1",
                allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION)).isTrue();
        assertThat(DorisPhysicalLocators.parse(LOCATOR, allowed).table())
                .isNotEqualTo(DwsMeituanOrderStatusDailyRow.TABLE);
    }

    @Test
    void pluginTableMatchesItsRowContract() {
        assertThat(new AdsMeituanOrderDailyMetricVerificationPlugin(mock(JdbcTemplate.class)).table())
                .isEqualTo(AdsMeituanOrderDailyMetricRow.TABLE);
        // 业务插件必须位于 manifest.meituan 子包，平台包不感知业务表。
        assertThat(AdsMeituanOrderDailyMetricVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.meituan");
    }

    // ---------------------------------------------------------------- fixtures

    private static PhysicalOutputVerifier.VerificationRequest request(
            AdsMeituanOrderDailyMetricRow row) {
        return new PhysicalOutputVerifier.VerificationRequest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "manifest-ads-1", "b".repeat(64),
                new OutputManifest.Member(
                        AdsMeituanOrderDailyMetricRow.TABLE,
                        AdsMeituanOrderDailyMetricRow.LOGICAL_OBJECT_ID,
                        OutputManifest.ObjectKind.OBJECT,
                        LOCATOR,
                        "sha256:" + row.contentDigest(),
                        AdsMeituanOrderDailyMetricRow.schemaDigest(),
                        row.contentDigest(),
                        1L,
                        (long) row.canonicalBytes().length,
                        "DORIS",
                        AdsMeituanOrderDailyMetricRow.STORAGE_PROFILE_ID));
    }

    private static PhysicalOutputVerifier.VerificationRequest withMember(
            PhysicalOutputVerifier.VerificationRequest valid, OutputManifest.Member member) {
        return new PhysicalOutputVerifier.VerificationRequest(
                valid.taskId(), valid.attemptId(), valid.fencingToken(), valid.claimGeneration(),
                valid.manifestId(), valid.manifestDigest(), member);
    }

    private static void stubRow(JdbcTemplate jdbc, List<AdsMeituanOrderDailyMetricRow> rows) {
        when(jdbc.query(eq(AdsMeituanOrderDailyMetricVerificationPlugin.SELECT_SQL),
                anyAdsRowMapper(), eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION)))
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
        schema.add(new String[]{"metric_rule_version", "varchar(64)", "No", "false"});
        schema.add(new String[]{"order_count_total", "bigint", "No", "false"});
        schema.add(new String[]{"order_count_business_usable", "bigint", "No", "false"});
        schema.add(new String[]{"order_count_not_business_usable", "bigint", "No", "false"});
        schema.add(new String[]{"source_dws_row_count", "bigint", "No", "false"});
        schema.add(new String[]{"source_dataset_id", "varchar(128)", "No", "false"});
        schema.add(new String[]{"source_aggregate_rule_version", "varchar(64)", "No", "false"});
        schema.add(new String[]{"source_dws_evidence_digest", "char(64)", "No", "false"});

        if (dropColumn) {
            schema.removeIf(candidate -> candidate[0].equals(column));
        } else if (forceNullable) {
            schema.replaceAll(candidate -> candidate[0].equals(column)
                    ? new String[]{candidate[0], candidate[1], "Yes", candidate[3]} : candidate);
        }

        when(jdbc.query(eq(AdsMeituanOrderDailyMetricVerificationPlugin.DESCRIBE_SQL),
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
    private static RowMapper<AdsMeituanOrderDailyMetricRow> anyAdsRowMapper() {
        return any(RowMapper.class);
    }
}
