package com.mtx.dataplatform.platformmanagement.publication.manifest.taobao;

import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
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
public final class DwdTaobaoShangouOrderHeaderVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, shop_id, source_app_id, raw_order_status,
                   status_mapping_rule, status_mapping_evidence, total_price_cent,
                   amount_unit, amount_semantics, amount_evidence, join_rule,
                   source_217_dataset_version_id, source_217_task_id, source_217_attempt_id,
                   source_217_fencing_token, source_217_claim_generation, source_217_content_digest,
                   source_detail_dataset_version_id, source_detail_task_id, source_detail_attempt_id,
                   source_detail_fencing_token, source_detail_claim_generation, source_detail_content_digest
            FROM data_platform_poc.dwd_taobao_shangou_order_header
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;
    public static final String DESCRIBE_SQL = "DESC data_platform_poc.dwd_taobao_shangou_order_header";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public DwdTaobaoShangouOrderHeaderVerificationPlugin(
            @Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    public DwdTaobaoShangouOrderHeaderVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return DwdTaobaoShangouOrderHeaderRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!DwdTaobaoShangouOrderHeaderRow.TABLE.equals(member.objectKey())
                || !DwdTaobaoShangouOrderHeaderRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !DwdTaobaoShangouOrderHeaderRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_MANIFEST_EVIDENCE_INVALID",
                    null, null, null, null, null);
        }
        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<DwdTaobaoShangouOrderHeaderRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_QUERY_FAILED");
        }
        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound(
                    "DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_RESULT_AMBIGUOUS");
        }
        DwdTaobaoShangouOrderHeaderRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(),
                DwdTaobaoShangouOrderHeaderRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("order_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("shop_id", "VARCHAR(64)", true, false),
                new DorisVerificationSupport.ColumnSchema("source_app_id", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_order_status", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("status_mapping_rule", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("status_mapping_evidence", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("total_price_cent", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("amount_unit", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("amount_semantics", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("amount_evidence", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("join_rule", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_217_dataset_version_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_217_task_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_217_attempt_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_217_fencing_token", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_217_claim_generation", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_217_content_digest", "CHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_detail_dataset_version_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_detail_task_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_detail_attempt_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_detail_fencing_token", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_detail_claim_generation", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_detail_content_digest", "CHAR(64)", false, false));
    }

    static RowMapper<DwdTaobaoShangouOrderHeaderRow> rowMapper() {
        return (rs, rowNum) -> new DwdTaobaoShangouOrderHeaderRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("order_id"), rs.getString("shop_id"), rs.getString("source_app_id"),
                rs.getString("raw_order_status"), rs.getString("status_mapping_rule"),
                rs.getString("status_mapping_evidence"), rs.getObject("total_price_cent", Long.class),
                rs.getString("amount_unit"), rs.getString("amount_semantics"),
                rs.getString("amount_evidence"), rs.getString("join_rule"),
                rs.getString("source_217_dataset_version_id"), rs.getString("source_217_task_id"),
                rs.getString("source_217_attempt_id"), rs.getString("source_217_fencing_token"),
                rs.getString("source_217_claim_generation"), rs.getString("source_217_content_digest"),
                rs.getString("source_detail_dataset_version_id"), rs.getString("source_detail_task_id"),
                rs.getString("source_detail_attempt_id"), rs.getString("source_detail_fencing_token"),
                rs.getString("source_detail_claim_generation"), rs.getString("source_detail_content_digest"));
    }
}
