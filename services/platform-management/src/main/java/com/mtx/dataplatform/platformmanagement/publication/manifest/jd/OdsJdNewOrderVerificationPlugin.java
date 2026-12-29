package com.mtx.dataplatform.platformmanagement.publication.manifest.jd;

import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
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
 * {@code ods_jd_new_order} 的物理核验。京东独立插件，不混入美团/淘宝/富友包。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsJdNewOrderVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = DorisJdNewOrderSelectSql.SELECT_SQL;
    public static final String DESCRIBE_SQL = "DESC data_platform_poc.ods_jd_new_order";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public OdsJdNewOrderVerificationPlugin(@Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    public OdsJdNewOrderVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return OdsJdNewOrderRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!OdsJdNewOrderRow.TABLE.equals(member.objectKey())
                || !OdsJdNewOrderRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !OdsJdNewOrderRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_JD_NEW_ORDER_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<OdsJdNewOrderRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ODS_JD_NEW_ORDER_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_JD_NEW_ORDER_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound(
                    "DORIS_ODS_JD_NEW_ORDER_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ODS_JD_NEW_ORDER_RESULT_AMBIGUOUS");
        }

        OdsJdNewOrderRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(), OdsJdNewOrderRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("bill_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_status", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_timestamp", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("message_type", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("app_key", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("encrypted", "VARCHAR(8)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_ref", "VARCHAR(512)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_version", "VARCHAR(256)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_content_type", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_payload_sha256", "CHAR(64)", false, false));
    }

    static RowMapper<OdsJdNewOrderRow> rowMapper() {
        return (rs, rowNum) -> new OdsJdNewOrderRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("bill_id"),
                rs.getString("source_status"),
                rs.getString("source_timestamp"),
                rs.getString("message_type"),
                rs.getString("app_key"),
                rs.getString("encrypted"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    private static final class DorisJdNewOrderSelectSql {
        private static final String SELECT_SQL = """
                SELECT task_id, attempt_id, fencing_token, claim_generation,
                       bill_id, source_status, source_timestamp, message_type, app_key, encrypted,
                       input_ref, input_version, input_content_type, raw_payload_sha256
                FROM data_platform_poc.ods_jd_new_order
                WHERE task_id = ?
                  AND attempt_id = ?
                  AND fencing_token = ?
                  AND claim_generation = ?
                """;
    }
}
