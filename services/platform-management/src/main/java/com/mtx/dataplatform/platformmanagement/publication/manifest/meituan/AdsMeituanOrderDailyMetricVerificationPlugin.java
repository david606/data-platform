package com.mtx.dataplatform.platformmanagement.publication.manifest.meituan;

import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.platformmanagement.publication.manifest.DorisPhysicalLocators;
import com.mtx.dataplatform.platformmanagement.publication.manifest.DorisVerificationSupport;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifest;
import com.mtx.dataplatform.platformmanagement.publication.manifest.PhysicalOutputVerifier;
import com.mtx.dataplatform.platformmanagement.publication.manifest.PhysicalOutputVerifierPlugin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;
import java.util.List;

/**
 * {@code ads_meituan_order_daily_metric} 的物理核验（美团业务专属，P1-A3）。
 *
 * <p><b>本插件没有修改任何平台代码</b>：P1-A2 已完成「按表核验白名单由插件注册表派生」，
 * 因此新增这张表只需新增本类并注册为 Bean —— 定位符白名单会自动包含它，
 * 平台分派链与 {@code DorisPhysicalLocators} 都无需改动，也<b>不需要新增任何平台白名单常量</b>。</p>
 *
 * <p>本表零可空列，因此 4 个计数列用 {@code getLong} 读回是安全的，
 * 不需要 {@code getObject(..., Long.class)}。</p>
 *
 * <p><b>数据源必须显式限定为 {@code dorisDataSource}</b>，否则注入的是 {@code @Primary}
 * 的 MySQL 元数据库，核验会因 {@code Unknown database 'data_platform_poc'} 降级为
 * {@code INDETERMINATE}。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class AdsMeituanOrderDailyMetricVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   stat_date, metric_rule_version,
                   order_count_total, order_count_business_usable, order_count_not_business_usable,
                   source_dws_row_count, source_dataset_id, source_aggregate_rule_version,
                   source_dws_evidence_digest
            FROM data_platform_poc.ads_meituan_order_daily_metric
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    public static final String DESCRIBE_SQL = "DESC data_platform_poc.ads_meituan_order_daily_metric";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public AdsMeituanOrderDailyMetricVerificationPlugin(
            @Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    /** 测试入口：直接注入已构造好的模板，便于用 mock 覆盖各核验分支。 */
    public AdsMeituanOrderDailyMetricVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return AdsMeituanOrderDailyMetricRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!AdsMeituanOrderDailyMetricRow.TABLE.equals(member.objectKey())
                || !AdsMeituanOrderDailyMetricRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !AdsMeituanOrderDailyMetricRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_MANIFEST_EVIDENCE_INVALID",
                    null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<AdsMeituanOrderDailyMetricRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound(
                    "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_RESULT_AMBIGUOUS");
        }

        AdsMeituanOrderDailyMetricRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(),
                AdsMeituanOrderDailyMetricRow.schemaDigest());
    }

    /** 13 列，全部 NOT NULL。 */
    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("stat_date", "VARCHAR(10)", false, false),
                new DorisVerificationSupport.ColumnSchema("metric_rule_version", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_total", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_business_usable", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_not_business_usable", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("source_dws_row_count", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("source_dataset_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_aggregate_rule_version", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_dws_evidence_digest", "CHAR(64)", false, false));
    }

    static RowMapper<AdsMeituanOrderDailyMetricRow> rowMapper() {
        return (rs, rowNum) -> new AdsMeituanOrderDailyMetricRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("stat_date"),
                rs.getString("metric_rule_version"),
                rs.getLong("order_count_total"),
                rs.getLong("order_count_business_usable"),
                rs.getLong("order_count_not_business_usable"),
                rs.getLong("source_dws_row_count"),
                rs.getString("source_dataset_id"),
                rs.getString("source_aggregate_rule_version"),
                rs.getString("source_dws_evidence_digest"));
    }
}
