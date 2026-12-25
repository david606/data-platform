package com.mtx.dataplatform.platformmanagement.publication.manifest.meituan;

import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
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
 * {@code ods_meituan_order} 的物理核验（美团业务专属）。
 *
 * <p><b>为什么在业务包内</b>：本插件依赖美团订单契约 {@link OdsMeituanOrderRow}
 * （表名、存储档案、26 列结构与可空列声明），新增第二个渠道时无需修改它，
 * 但第二个渠道也不需要它 —— 按「新增渠道是否需要改」的判定标准，它属业务专属。
 * I-2 治理把它移出平台核心包，平台只保留 {@link PhysicalOutputVerifierPlugin} 端口与注册表。</p>
 *
 * <p><b>可空列必须用 {@code getObject}</b>：四个金额字段可为 NULL，
 * {@code getLong} 会把 NULL 读成 0，等于伪造金额。这是本表与两条 POC ODS 链路唯一的实质差异。</p>
 *
 * <p><b>数据源必须显式限定为 {@code dorisDataSource}</b>，否则注入的是 {@code @Primary}
 * 的 MySQL 元数据库，核验会因 {@code Unknown database 'data_platform_poc'} 降级为
 * {@code INDETERMINATE}。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsMeituanOrderVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   callback_type, order_id, source_app_id, poi_code, poi_name,
                   raw_status, raw_pay_type,
                   total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                   online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                   item_count, order_created_at, source_event_at, source_updated_at,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_meituan_order
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    public static final String DESCRIBE_SQL = "DESC data_platform_poc.ods_meituan_order";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public OdsMeituanOrderVerificationPlugin(@Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    /** 测试入口：直接注入已构造好的模板，便于用 mock 覆盖各核验分支。 */
    public OdsMeituanOrderVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return OdsMeituanOrderRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!OdsMeituanOrderRow.TABLE.equals(member.objectKey())
                || !OdsMeituanOrderRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !OdsMeituanOrderRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_MEITUAN_ORDER_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<OdsMeituanOrderRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(
                    SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ODS_MEITUAN_ORDER_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_ODS_MEITUAN_ORDER_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound("DORIS_ODS_MEITUAN_ORDER_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_ODS_MEITUAN_ORDER_RESULT_AMBIGUOUS");
        }

        OdsMeituanOrderRow row = rows.getFirst();
        return DorisVerificationSupport.verifySingleRowEvidence(
                member, row.canonicalBytes(), row.contentDigest(), OdsMeituanOrderRow.schemaDigest());
    }

    /**
     * 美团订单表的期望结构。
     *
     * <p>{@code nullable} 必须与 {@code OdsMeituanOrderRow.SCHEMA} 的 {@code NULL} 声明和 DDL 一致；
     * 任何一处不一致都会让 {@code DESC} 核验失败，这是刻意的失败关闭。</p>
     */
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
                new DorisVerificationSupport.ColumnSchema("poi_name", "VARCHAR(256)", true, false),
                new DorisVerificationSupport.ColumnSchema("raw_status", "VARCHAR(16)", false, false),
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
                new DorisVerificationSupport.ColumnSchema("input_ref", "VARCHAR(512)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_version", "VARCHAR(256)", false, false),
                new DorisVerificationSupport.ColumnSchema("input_content_type", "VARCHAR(128)", false, false),
                new DorisVerificationSupport.ColumnSchema("raw_payload_sha256", "CHAR(64)", false, false));
    }

    static RowMapper<OdsMeituanOrderRow> rowMapper() {
        return (rs, rowNum) -> new OdsMeituanOrderRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("callback_type"),
                rs.getString("order_id"),
                rs.getString("source_app_id"),
                rs.getString("poi_code"),
                rs.getString("poi_name"),
                rs.getString("raw_status"),
                rs.getString("raw_pay_type"),
                rs.getString("total_amount_yuan"),
                rs.getString("original_amount_yuan"),
                rs.getString("shipping_fee_yuan"),
                // 可空列必须用 getObject：getLong 会把 NULL 读成 0，等于伪造金额。
                rs.getObject("online_payment_cent", Long.class),
                rs.getObject("poi_receive_cent", Long.class),
                rs.getObject("logistics_fee_cent", Long.class),
                rs.getObject("platform_service_fee_cent", Long.class),
                rs.getInt("item_count"),
                rs.getString("order_created_at"),
                rs.getString("source_event_at"),
                rs.getString("source_updated_at"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }
}
