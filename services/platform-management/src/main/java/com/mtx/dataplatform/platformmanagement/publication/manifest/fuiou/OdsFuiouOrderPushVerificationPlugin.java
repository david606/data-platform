package com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou;

import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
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
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.List;

/**
 * {@code ods_fuiou_order_push} 的物理核验。新增插件即可进入定位符白名单。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsFuiouOrderPushVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = DorisFuiouOrderPushSelectSql.SELECT_SQL;
    public static final String DESCRIBE_SQL = "DESC data_platform_poc.ods_fuiou_order_push";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public OdsFuiouOrderPushVerificationPlugin(@Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    public OdsFuiouOrderPushVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return OdsFuiouOrderPushRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!OdsFuiouOrderPushRow.TABLE.equals(member.objectKey())
                || !OdsFuiouOrderPushRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !OdsFuiouOrderPushRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_FUIOU_ORDER_PUSH_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<OdsFuiouOrderPushRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ODS_FUIOU_ORDER_PUSH_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_FUIOU_ORDER_PUSH_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound(
                    "DORIS_ODS_FUIOU_ORDER_PUSH_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ODS_FUIOU_ORDER_PUSH_RESULT_AMBIGUOUS");
        }

        OdsFuiouOrderPushRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(), OdsFuiouOrderPushRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("order_no", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_type", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("push_type", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("rec_upd_tm", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("mchnt_cd", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("shop_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_state", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_amt", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("pay_amt", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("crt_tm", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("channel_type", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("pay_ssn", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_ref", "VARCHAR(512)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_version", "VARCHAR(256)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_content_type", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_payload_sha256", "CHAR(64)", false, false));
    }

    static RowMapper<OdsFuiouOrderPushRow> rowMapper() {
        return (rs, rowNum) -> new OdsFuiouOrderPushRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_no"),
                rs.getString("order_type"),
                rs.getString("push_type"),
                rs.getString("rec_upd_tm"),
                rs.getString("mchnt_cd"),
                rs.getString("shop_id"),
                rs.getString("order_state"),
                rs.getString("order_amt"),
                rs.getString("pay_amt"),
                rs.getString("crt_tm"),
                rs.getString("channel_type"),
                rs.getString("pay_ssn"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    private static final class DorisFuiouOrderPushSelectSql {
        private static final String SELECT_SQL = """
                SELECT task_id, attempt_id, fencing_token, claim_generation,
                       order_no, order_type, push_type, rec_upd_tm, mchnt_cd,
                       shop_id, order_state, order_amt, pay_amt, crt_tm, channel_type, pay_ssn,
                       input_ref, input_version, input_content_type, raw_payload_sha256
                FROM data_platform_poc.ods_fuiou_order_push
                WHERE task_id = ?
                  AND attempt_id = ?
                  AND fencing_token = ?
                  AND claim_generation = ?
                """;
    }
}
