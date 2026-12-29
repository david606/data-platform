package com.mtx.dataplatform.platformmanagement.publication.manifest.taobao;

import com.mtx.dataplatform.contracts.example.OdsTaobaoRefundFoodQueryRow;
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
 * {@code ods_taobao_refund_food_query} 的物理核验。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsTaobaoRefundFoodQueryVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, trigger_notify_type, trigger_source_event_id, order_anchor_source_event_id,
                   trigger_request_id, source_app_id, query_action, query_result_seq,
                   queried_at, query_http_status, goods_list_json, query_response_json, result_summary,
                   query_response_sha256, input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_taobao_refund_food_query
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;
    public static final String DESCRIBE_SQL = "DESC data_platform_poc.ods_taobao_refund_food_query";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public OdsTaobaoRefundFoodQueryVerificationPlugin(@Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    public OdsTaobaoRefundFoodQueryVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return OdsTaobaoRefundFoodQueryRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!OdsTaobaoRefundFoodQueryRow.TABLE.equals(member.objectKey())
                || !OdsTaobaoRefundFoodQueryRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !OdsTaobaoRefundFoodQueryRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_TAOBAO_REFUND_FOOD_QUERY_MANIFEST_EVIDENCE_INVALID",
                    null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<OdsTaobaoRefundFoodQueryRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ODS_TAOBAO_REFUND_FOOD_QUERY_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_TAOBAO_REFUND_FOOD_QUERY_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound(
                    "DORIS_ODS_TAOBAO_REFUND_FOOD_QUERY_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ODS_TAOBAO_REFUND_FOOD_QUERY_RESULT_AMBIGUOUS");
        }

        OdsTaobaoRefundFoodQueryRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(), OdsTaobaoRefundFoodQueryRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("order_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("trigger_notify_type", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("trigger_source_event_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_anchor_source_event_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("trigger_request_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_app_id", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("query_action", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("query_result_seq", "BIGINT", false, false),
                new DorisVerificationSupport.ColumnSchema("queried_at", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("query_http_status", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("goods_list_json", "VARCHAR(65533)", false, false),
                new DorisVerificationSupport.ColumnSchema("query_response_json", "VARCHAR(65533)", false, false),
                new DorisVerificationSupport.ColumnSchema("result_summary", "VARCHAR(256)", false, false),
                new DorisVerificationSupport.ColumnSchema("query_response_sha256", "CHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_ref", "VARCHAR(512)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_version", "VARCHAR(256)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_content_type", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_payload_sha256", "CHAR(64)", false, false));
    }

    static RowMapper<OdsTaobaoRefundFoodQueryRow> rowMapper() {
        return (rs, rowNum) -> new OdsTaobaoRefundFoodQueryRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("trigger_notify_type"),
                rs.getString("trigger_source_event_id"),
                rs.getString("order_anchor_source_event_id"),
                rs.getString("trigger_request_id"),
                rs.getString("source_app_id"),
                rs.getString("query_action"),
                rs.getLong("query_result_seq"),
                rs.getString("queried_at"),
                rs.getString("query_http_status"),
                rs.getString("goods_list_json"),
                rs.getString("query_response_json"),
                rs.getString("result_summary"),
                rs.getString("query_response_sha256"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }
}
