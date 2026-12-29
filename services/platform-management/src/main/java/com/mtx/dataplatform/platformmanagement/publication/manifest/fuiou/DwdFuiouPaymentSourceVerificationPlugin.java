package com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou;

import com.mtx.dataplatform.contracts.example.DwdFuiouPaymentSourceRow;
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

@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DwdFuiouPaymentSourceVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   pay_ssn, pay_tm, mchnt_cd, pay_state, fy_settle, pay_amt, order_no,
                   order_association_kind, source_input_ref, source_input_version, source_raw_payload_sha256
            FROM data_platform_poc.dwd_fuiou_payment_source
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;
    public static final String DESCRIBE_SQL = "DESC data_platform_poc.dwd_fuiou_payment_source";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public DwdFuiouPaymentSourceVerificationPlugin(@Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    public DwdFuiouPaymentSourceVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return DwdFuiouPaymentSourceRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!DwdFuiouPaymentSourceRow.TABLE.equals(member.objectKey())
                || !DwdFuiouPaymentSourceRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !DwdFuiouPaymentSourceRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_FUIOU_PAYMENT_SOURCE_MANIFEST_EVIDENCE_INVALID",
                    null, null, null, null, null);
        }
        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<DwdFuiouPaymentSourceRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWD_FUIOU_PAYMENT_SOURCE_QUERY_FAILED");
        }
        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_FUIOU_PAYMENT_SOURCE_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound(
                    "DORIS_DWD_FUIOU_PAYMENT_SOURCE_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWD_FUIOU_PAYMENT_SOURCE_RESULT_AMBIGUOUS");
        }
        DwdFuiouPaymentSourceRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(), DwdFuiouPaymentSourceRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("pay_ssn", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("pay_tm", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("mchnt_cd", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("pay_state", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("fy_settle", "VARCHAR(8)", false, false),
                new DorisVerificationSupport.ColumnSchema("pay_amt", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_no", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_association_kind", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_input_ref", "VARCHAR(512)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_input_version", "VARCHAR(256)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_raw_payload_sha256", "CHAR(64)", false, false));
    }

    static RowMapper<DwdFuiouPaymentSourceRow> rowMapper() {
        return (rs, rowNum) -> new DwdFuiouPaymentSourceRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("pay_ssn"), rs.getString("pay_tm"), rs.getString("mchnt_cd"),
                rs.getString("pay_state"), rs.getString("fy_settle"), rs.getString("pay_amt"),
                rs.getString("order_no"), rs.getString("order_association_kind"),
                rs.getString("source_input_ref"), rs.getString("source_input_version"),
                rs.getString("source_raw_payload_sha256"));
    }
}
