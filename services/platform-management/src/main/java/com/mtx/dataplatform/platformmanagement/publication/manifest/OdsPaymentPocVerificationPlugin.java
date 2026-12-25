package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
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
 * {@code ods_payment_poc} 的物理核验（平台通用 POC 表）。
 *
 * <p>裁决序列与 {@link OdsOrderPocVerificationPlugin} 完全一致，差异只在表、列集合与契约类型；
 * 两者的共同部分（结构比对、五连证据校验）已收敛到 {@link DorisVerificationSupport}，
 * 避免两条 ODS 链路出现不同口径。</p>
 *
 * <p><b>数据源必须显式限定为 {@code dorisDataSource}</b>，否则注入的是 {@code @Primary}
 * 的 MySQL 元数据库，核验会因 {@code Unknown database 'data_platform_poc'} 降级为
 * {@code INDETERMINATE}。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
final class OdsPaymentPocVerificationPlugin implements PhysicalOutputVerifierPlugin {

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, pay_type, amount, currency,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_payment_poc
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    static final String DESCRIBE_SQL = "DESC data_platform_poc.ods_payment_poc";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    OdsPaymentPocVerificationPlugin(@Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    /** 测试入口：直接注入已构造好的模板，便于用 mock 覆盖各核验分支。 */
    OdsPaymentPocVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return OdsPaymentPocRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!OdsPaymentPocRow.TABLE.equals(member.objectKey())
                || !OdsPaymentPocRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !OdsPaymentPocRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_PAYMENT_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<OdsPaymentPocRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate("DORIS_ODS_PAYMENT_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_PAYMENT_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound("DORIS_ODS_PAYMENT_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate("DORIS_ODS_PAYMENT_RESULT_AMBIGUOUS");
        }

        OdsPaymentPocRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(), OdsPaymentPocRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("order_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("pay_type", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("amount", "DECIMAL(18,2)", false, false),
                new DorisVerificationSupport.ColumnSchema("currency", "CHAR(3)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_ref", "VARCHAR(512)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_version", "VARCHAR(256)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_content_type", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_payload_sha256", "CHAR(64)", false, false));
    }

    static RowMapper<OdsPaymentPocRow> rowMapper() {
        return (rs, rowNum) -> new OdsPaymentPocRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("pay_type"),
                rs.getString("amount"),
                rs.getString("currency"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }
}
