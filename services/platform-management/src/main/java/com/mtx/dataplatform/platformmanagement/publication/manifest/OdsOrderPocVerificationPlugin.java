package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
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
 * {@code ods_order_poc} 的物理核验（平台通用 POC 表）。
 *
 * <p><b>为什么算平台通用而非业务专属</b>：该表是平台的订单接入 POC 示例，
 * 不含任何渠道名、平台私有状态码或平台字段名；核验只依赖 {@link OdsOrderPocRow} 契约声明的
 * 表名、逻辑对象、存储档案与列结构。</p>
 *
 * <p><b>裁决顺序与抽取前完全一致</b>：Manifest 证据完整性 → {@code DESC} 结构比对 →
 * 恰好一行 → 五连证据校验。结构不符返回 {@code SCHEMA_MISMATCH} 并附带实测结构摘要，
 * 这是排查「契约与 DDL 漂移」的唯一线索，不可省略。</p>
 *
 * <p><b>数据源必须显式限定为 {@code dorisDataSource}</b>：Platform Management 同时存在 MySQL
 * 元数据库（{@code @Primary}）与 Doris 核验库两个 {@code DataSource}。不加 {@code @Qualifier}
 * 时注入的是 MySQL 元数据库，{@code DESC}/{@code SELECT} 会因 {@code Unknown database
 * 'data_platform_poc'} 失败，核验被降级为 {@code INDETERMINATE}。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
final class OdsOrderPocVerificationPlugin implements PhysicalOutputVerifierPlugin {

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_order_poc
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    static final String DESCRIBE_SQL = "DESC data_platform_poc.ods_order_poc";

    private final JdbcTemplate jdbcTemplate;

    /**
     * 容器装配入口：显式取 {@code dorisDataSource}，由它构造 Doris 专用的 {@code JdbcTemplate}。
     *
     * <p>不能直接注入 {@code JdbcTemplate}：多数据源下容器里唯一的 {@code jdbcTemplate} Bean
     * 绑定的是 {@code @Primary} 的 MySQL 元数据库。</p>
     */
    @Autowired
    OdsOrderPocVerificationPlugin(@Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    /** 测试入口：直接注入已构造好的模板，便于用 mock 覆盖各核验分支。 */
    OdsOrderPocVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return OdsOrderPocRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!OdsOrderPocRow.TABLE.equals(member.objectKey())
                || !OdsOrderPocRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !OdsOrderPocRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_ORDER_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<OdsOrderPocRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate("DORIS_ODS_ORDER_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_ORDER_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound("DORIS_ODS_ORDER_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate("DORIS_ODS_ORDER_RESULT_AMBIGUOUS");
        }

        OdsOrderPocRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(), OdsOrderPocRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("order_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_ref", "VARCHAR(512)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_version", "VARCHAR(256)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_content_type", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_payload_sha256", "CHAR(64)", false, false));
    }

    static RowMapper<OdsOrderPocRow> rowMapper() {
        return (rs, rowNum) -> new OdsOrderPocRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }
}
