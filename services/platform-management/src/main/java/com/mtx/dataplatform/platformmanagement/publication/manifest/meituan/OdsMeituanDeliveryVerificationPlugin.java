package com.mtx.dataplatform.platformmanagement.publication.manifest.meituan;

import com.mtx.dataplatform.contracts.example.OdsMeituanDeliveryRow;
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
 * {@code ods_meituan_delivery} 的物理核验（美团配送观察专属）。
 *
 * <p>新增插件即可进入定位符白名单，不改 {@code DorisPhysicalOutputVerifier} 分派链。
 * 可空 {@code logistics_code} 必须用 {@code getString} 读回：空值保持 null，不得变成空串。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsMeituanDeliveryVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = DorisMeituanDeliverySelectSql.SELECT_SQL;
    public static final String DESCRIBE_SQL = "DESC data_platform_poc.ods_meituan_delivery";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public OdsMeituanDeliveryVerificationPlugin(@Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    public OdsMeituanDeliveryVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return OdsMeituanDeliveryRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!OdsMeituanDeliveryRow.TABLE.equals(member.objectKey())
                || !OdsMeituanDeliveryRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !OdsMeituanDeliveryRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_MEITUAN_DELIVERY_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<OdsMeituanDeliveryRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ODS_MEITUAN_DELIVERY_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_MEITUAN_DELIVERY_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound("DORIS_ODS_MEITUAN_DELIVERY_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ODS_MEITUAN_DELIVERY_RESULT_AMBIGUOUS");
        }

        OdsMeituanDeliveryRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(), OdsMeituanDeliveryRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("callback_type", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_app_id", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("poi_code", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_logistics_status", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("logistics_code", "VARCHAR(32)", true, false),
                new DorisVerificationSupport.ColumnSchema("logistics_status_at", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_event_at", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_ref", "VARCHAR(512)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_version", "VARCHAR(256)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_content_type", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_payload_sha256", "CHAR(64)", false, false));
    }

    static RowMapper<OdsMeituanDeliveryRow> rowMapper() {
        return (rs, rowNum) -> new OdsMeituanDeliveryRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("callback_type"),
                rs.getString("order_id"),
                rs.getString("source_app_id"),
                rs.getString("poi_code"),
                rs.getString("raw_logistics_status"),
                rs.getString("logistics_code"),
                rs.getString("logistics_status_at"),
                rs.getString("source_event_at"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    /**
     * 与 Writer 共用同一条 SELECT，避免核验 SQL 与物理读取漂移。
     */
    private static final class DorisMeituanDeliverySelectSql {
        private static final String SELECT_SQL = """
                SELECT task_id, attempt_id, fencing_token, claim_generation,
                       callback_type, order_id, source_app_id, poi_code,
                       raw_logistics_status, logistics_code,
                       logistics_status_at, source_event_at,
                       input_ref, input_version, input_content_type, raw_payload_sha256
                FROM data_platform_poc.ods_meituan_delivery
                WHERE task_id = ?
                  AND attempt_id = ?
                  AND fencing_token = ?
                  AND claim_generation = ?
                """;
    }
}
