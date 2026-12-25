package com.mtx.dataplatform.platformmanagement.publication.manifest.meituan;

import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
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
 * {@code dws_meituan_order_status_daily} 的物理核验（美团业务专属，E5-01-03）。
 *
 * <p><b>本插件是「按表复制」被终止的证据</b>：抽取前它是第 7 份按表复制，
 * 而 E5-09 §7.1 的硬门禁要求「再新增第 8 张按表核验的表之前必须先抽取」。
 * I-2 治理完成抽取后，新增一张表只需新增一个实现类并注册，不再改动平台分派链。</p>
 *
 * <p>本表零可空列，因此 9 个计数列用 {@code getLong} 读回是安全的，
 * 不需要 {@code getObject(..., Long.class)}。</p>
 *
 * <p><b>数据源必须显式限定为 {@code dorisDataSource}</b>，否则注入的是 {@code @Primary}
 * 的 MySQL 元数据库，核验会因 {@code Unknown database 'data_platform_poc'} 降级为
 * {@code INDETERMINATE}。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DwsMeituanOrderStatusDailyVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   stat_date, aggregate_rule_version,
                   dwd_row_count, order_count_total,
                   order_count_accepted, order_count_completed, order_count_cancelled,
                   order_count_unverified, order_count_unknown,
                   order_count_business_usable, order_count_not_business_usable,
                   latest_source_event_at, source_evidence_digest
            FROM data_platform_poc.dws_meituan_order_status_daily
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    public static final String DESCRIBE_SQL = "DESC data_platform_poc.dws_meituan_order_status_daily";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public DwsMeituanOrderStatusDailyVerificationPlugin(
            @Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    /** 测试入口：直接注入已构造好的模板，便于用 mock 覆盖各核验分支。 */
    public DwsMeituanOrderStatusDailyVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return DwsMeituanOrderStatusDailyRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!DwsMeituanOrderStatusDailyRow.TABLE.equals(member.objectKey())
                || !DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_MANIFEST_EVIDENCE_INVALID",
                    null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<DwsMeituanOrderStatusDailyRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound(
                    "DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_RESULT_AMBIGUOUS");
        }

        DwsMeituanOrderStatusDailyRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(),
                DwsMeituanOrderStatusDailyRow.schemaDigest());
    }

    /** 17 列，全部 NOT NULL。 */
    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("stat_date", "VARCHAR(10)", false, false),
                new DorisVerificationSupport.ColumnSchema("aggregate_rule_version", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("dwd_row_count", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_total", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_accepted", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_completed", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_cancelled", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_unverified", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_unknown", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_business_usable", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_count_not_business_usable", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("latest_source_event_at", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_evidence_digest", "CHAR(64)", false, false));
    }

    static RowMapper<DwsMeituanOrderStatusDailyRow> rowMapper() {
        return (rs, rowNum) -> new DwsMeituanOrderStatusDailyRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("stat_date"),
                rs.getString("aggregate_rule_version"),
                rs.getLong("dwd_row_count"),
                rs.getLong("order_count_total"),
                rs.getLong("order_count_accepted"),
                rs.getLong("order_count_completed"),
                rs.getLong("order_count_cancelled"),
                rs.getLong("order_count_unverified"),
                rs.getLong("order_count_unknown"),
                rs.getLong("order_count_business_usable"),
                rs.getLong("order_count_not_business_usable"),
                rs.getString("latest_source_event_at"),
                rs.getString("source_evidence_digest"));
    }
}
