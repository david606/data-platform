package com.mtx.dataplatform.platformmanagement.publication.manifest.meituan;

import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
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
 * {@code dim_meituan_order_status} 的物理核验（美团业务专属，E4-01）。
 *
 * <p>与 DWD 插件结构对称。本表无空值列，因此 {@code business_usable} 用 {@code getBoolean} 读回，
 * 与规范化字节的 {@code "true"}/{@code "false"} 一致。</p>
 *
 * <p><b>数据源必须显式限定为 {@code dorisDataSource}</b>：Platform Management 同时存在 MySQL
 * 元数据库（{@code @Primary}）与 Doris 核验库两个 {@code DataSource}。不加 {@code @Qualifier}
 * 时注入的是 MySQL 元数据库，{@code DESC}/{@code SELECT} 会因 {@code Unknown database
 * 'data_platform_poc'} 失败，核验被降级为 {@code INDETERMINATE}。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DimMeituanOrderStatusVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   raw_status, order_status, status_mapping_evidence, status_description,
                   business_usable, spec_reference, mapping_rule_version,
                   source_task_id, source_attempt_id, source_raw_payload_sha256
            FROM data_platform_poc.dim_meituan_order_status
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    public static final String DESCRIBE_SQL = "DESC data_platform_poc.dim_meituan_order_status";

    private final JdbcTemplate jdbcTemplate;

    /**
     * 容器装配入口：显式取 {@code dorisDataSource}，由它构造 Doris 专用的 {@code JdbcTemplate}。
     *
     * <p>不能直接注入 {@code JdbcTemplate}：多数据源下容器里唯一的 {@code jdbcTemplate} Bean
     * 绑定的是 {@code @Primary} 的 MySQL 元数据库。</p>
     */
    @Autowired
    public DimMeituanOrderStatusVerificationPlugin(
            @Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    /** 测试入口：直接注入已构造好的模板，便于用 mock 覆盖各核验分支。 */
    public DimMeituanOrderStatusVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return DimMeituanOrderStatusRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!DimMeituanOrderStatusRow.TABLE.equals(member.objectKey())
                || !DimMeituanOrderStatusRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !DimMeituanOrderStatusRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DIM_MEITUAN_ORDER_STATUS_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<DimMeituanOrderStatusRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DIM_MEITUAN_ORDER_STATUS_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DIM_MEITUAN_ORDER_STATUS_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound(
                    "DORIS_DIM_MEITUAN_ORDER_STATUS_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DIM_MEITUAN_ORDER_STATUS_RESULT_AMBIGUOUS");
        }

        DimMeituanOrderStatusRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(), DimMeituanOrderStatusRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("raw_status", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_status", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("status_mapping_evidence", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("status_description", "VARCHAR(512)", false, false),
                new DorisVerificationSupport.ColumnSchema("business_usable", "BOOLEAN", false, false),
                new DorisVerificationSupport.ColumnSchema("spec_reference", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("mapping_rule_version", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_task_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_attempt_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_raw_payload_sha256", "CHAR(64)", false, false));
    }

    static RowMapper<DimMeituanOrderStatusRow> rowMapper() {
        return (rs, rowNum) -> new DimMeituanOrderStatusRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("raw_status"),
                rs.getString("order_status"),
                rs.getString("status_mapping_evidence"),
                rs.getString("status_description"),
                rs.getBoolean("business_usable"),
                rs.getString("spec_reference"),
                rs.getString("mapping_rule_version"),
                rs.getString("source_task_id"),
                rs.getString("source_attempt_id"),
                rs.getString("source_raw_payload_sha256"));
    }
}
