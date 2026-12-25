package com.mtx.dataplatform.platformmanagement.publication.manifest.meituan;

import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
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
 * {@code dwd_meituan_order} 的物理核验（美团业务专属，E3-01）。
 *
 * <p>与 {@link OdsMeituanOrderVerificationPlugin} 结构对称：Manifest 证据必须与物理行完全一致，
 * 包括 Schema Digest、Content Digest、字节数与行数。DWD 比 ODS 多三个溯源列、
 * 少了 callback_type / input_* 四列，其余列结构相同。</p>
 *
 * <p><b>数据源必须显式限定为 {@code dorisDataSource}</b>，否则注入的是 {@code @Primary}
 * 的 MySQL 元数据库，核验会因 {@code Unknown database 'data_platform_poc'} 降级为
 * {@code INDETERMINATE}。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DwdMeituanOrderVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, source_app_id, poi_code, poi_name,
                   raw_status, order_status, status_mapping_evidence, raw_pay_type,
                   total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                   online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                   item_count, order_created_at, source_event_at, source_updated_at,
                   source_task_id, source_attempt_id, source_raw_payload_sha256
            FROM data_platform_poc.dwd_meituan_order
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    public static final String DESCRIBE_SQL = "DESC data_platform_poc.dwd_meituan_order";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public DwdMeituanOrderVerificationPlugin(@Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    /** 测试入口：直接注入已构造好的模板，便于用 mock 覆盖各核验分支。 */
    public DwdMeituanOrderVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return DwdMeituanOrderRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!DwdMeituanOrderRow.TABLE.equals(member.objectKey())
                || !DwdMeituanOrderRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !DwdMeituanOrderRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_MEITUAN_ORDER_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<DwdMeituanOrderRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWD_MEITUAN_ORDER_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_MEITUAN_ORDER_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound("DORIS_DWD_MEITUAN_ORDER_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWD_MEITUAN_ORDER_RESULT_AMBIGUOUS");
        }

        DwdMeituanOrderRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(), DwdMeituanOrderRow.schemaDigest());
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return List.of(
                new DorisVerificationSupport.ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new DorisVerificationSupport.ColumnSchema("fencing_token", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("claim_generation", "BIGINT", false, true),
                new DorisVerificationSupport.ColumnSchema("order_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_app_id", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("poi_code", "VARCHAR(64)", false, false),
                new DorisVerificationSupport.ColumnSchema("poi_name", "VARCHAR(256)", true, false),
                new DorisVerificationSupport.ColumnSchema("raw_status", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("order_status", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("status_mapping_evidence", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_pay_type", "VARCHAR(16)", false, false),
                new DorisVerificationSupport.ColumnSchema("total_amount_yuan", "DECIMAL(18,2)", false, false),
                new DorisVerificationSupport.ColumnSchema("original_amount_yuan", "DECIMAL(18,2)", false, false),
                new DorisVerificationSupport.ColumnSchema("shipping_fee_yuan", "DECIMAL(18,2)", false, false),
                new DorisVerificationSupport.ColumnSchema("online_payment_cent", "BIGINT", true, false),
                new DorisVerificationSupport.ColumnSchema("poi_receive_cent", "BIGINT", true, false),
                new DorisVerificationSupport.ColumnSchema("logistics_fee_cent", "BIGINT", true, false),
                new DorisVerificationSupport.ColumnSchema("platform_service_fee_cent", "BIGINT", true, false),
                new DorisVerificationSupport.ColumnSchema("item_count", "INT", false, false),
                new DorisVerificationSupport.ColumnSchema("order_created_at", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_event_at", "VARCHAR(32)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_updated_at", "VARCHAR(32)", true, false),
                new DorisVerificationSupport.ColumnSchema("source_task_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_attempt_id", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("source_raw_payload_sha256", "CHAR(64)", false, false));
    }

    static RowMapper<DwdMeituanOrderRow> rowMapper() {
        return (rs, rowNum) -> new DwdMeituanOrderRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("source_app_id"),
                rs.getString("poi_code"),
                rs.getString("poi_name"),
                rs.getString("raw_status"),
                rs.getString("order_status"),
                rs.getString("status_mapping_evidence"),
                rs.getString("raw_pay_type"),
                rs.getString("total_amount_yuan"),
                rs.getString("original_amount_yuan"),
                rs.getString("shipping_fee_yuan"),
                // 可空列：getObject 保留 NULL，getLong 会把 NULL 读成 0。
                rs.getObject("online_payment_cent", Long.class),
                rs.getObject("poi_receive_cent", Long.class),
                rs.getObject("logistics_fee_cent", Long.class),
                rs.getObject("platform_service_fee_cent", Long.class),
                rs.getInt("item_count"),
                rs.getString("order_created_at"),
                rs.getString("source_event_at"),
                rs.getString("source_updated_at"),
                rs.getString("source_task_id"),
                rs.getString("source_attempt_id"),
                rs.getString("source_raw_payload_sha256"));
    }
}
