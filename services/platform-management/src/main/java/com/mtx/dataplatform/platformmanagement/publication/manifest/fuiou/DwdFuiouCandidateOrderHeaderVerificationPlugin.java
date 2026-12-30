package com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou;

import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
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
public final class DwdFuiouCandidateOrderHeaderVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_no, shop_id, mchnt_cd, source_order_type, channel_type, push_type,
                   raw_order_state, order_amt, pay_amt, amount_unit, crt_tm, time_epoch, dine_in_rule,
                   ods_dataset_version_id, ods_content_digest
            FROM data_platform_poc.dwd_fuiou_candidate_order_header
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;
    public static final String DESCRIBE_SQL = "DESC data_platform_poc.dwd_fuiou_candidate_order_header";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public DwdFuiouCandidateOrderHeaderVerificationPlugin(
            @Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    public DwdFuiouCandidateOrderHeaderVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return DwdFuiouCandidateOrderHeaderRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!DwdFuiouCandidateOrderHeaderRow.TABLE.equals(member.objectKey())
                || !DwdFuiouCandidateOrderHeaderRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !DwdFuiouCandidateOrderHeaderRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_FUIOU_CANDIDATE_ORDER_HEADER_MANIFEST_EVIDENCE_INVALID",
                    null, null, null, null, null);
        }
        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<DwdFuiouCandidateOrderHeaderRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWD_FUIOU_CANDIDATE_ORDER_HEADER_QUERY_FAILED");
        }
        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_FUIOU_CANDIDATE_ORDER_HEADER_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound(
                    "DORIS_DWD_FUIOU_CANDIDATE_ORDER_HEADER_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWD_FUIOU_CANDIDATE_ORDER_HEADER_RESULT_AMBIGUOUS");
        }
        DwdFuiouCandidateOrderHeaderRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(),
                DwdFuiouCandidateOrderHeaderRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("order_no", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("shop_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("mchnt_cd", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_order_type", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("channel_type", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("push_type", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_order_state", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_amt", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("pay_amt", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("amount_unit", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("crt_tm", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("time_epoch", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("dine_in_rule", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("ods_dataset_version_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("ods_content_digest", "CHAR(64)", false, false));
    }

    static RowMapper<DwdFuiouCandidateOrderHeaderRow> rowMapper() {
        return (rs, rowNum) -> new DwdFuiouCandidateOrderHeaderRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("order_no"), rs.getString("shop_id"), rs.getString("mchnt_cd"),
                rs.getString("source_order_type"), rs.getString("channel_type"),
                rs.getString("push_type"), rs.getString("raw_order_state"),
                rs.getString("order_amt"), rs.getString("pay_amt"), rs.getString("amount_unit"),
                rs.getString("crt_tm"), rs.getString("time_epoch"), rs.getString("dine_in_rule"),
                rs.getString("ods_dataset_version_id"), rs.getString("ods_content_digest"));
    }
}
