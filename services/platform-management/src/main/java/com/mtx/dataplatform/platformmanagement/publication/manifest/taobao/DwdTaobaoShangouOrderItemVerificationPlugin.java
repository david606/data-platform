package com.mtx.dataplatform.platformmanagement.publication.manifest.taobao;

import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemBatch;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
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
import java.math.BigDecimal;
import java.util.List;

/**
 * {@code dwd_taobao_shangou_order_item} 的物理核验。同一 Claim 允许多行，Manifest rowCount 必须等于实际行数。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DwdTaobaoShangouOrderItemVerificationPlugin implements PhysicalOutputVerifierPlugin {

    public static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation, item_line_key,
                   order_id, item_seq, parent_item_line_key, item_type, item_type_rule, item_type_evidence,
                   platform_item_id_raw, platform_sku_id_raw, unique_id_raw, raw_food_type, raw_group_type,
                   quantity, unit_price, line_amount, user_pay_amount, owns_order_amount,
                   amount_unit, amount_semantics, amount_evidence, join_rule,
                   source_header_dataset_version_id, source_header_task_id, source_header_attempt_id,
                   source_header_fencing_token, source_header_claim_generation, source_header_content_digest,
                   source_detail_dataset_version_id, source_detail_task_id, source_detail_attempt_id,
                   source_detail_fencing_token, source_detail_claim_generation, source_detail_content_digest
            FROM data_platform_poc.dwd_taobao_shangou_order_item
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            ORDER BY item_seq ASC, item_line_key ASC
            """;
    public static final String DESCRIBE_SQL = "DESC data_platform_poc.dwd_taobao_shangou_order_item";

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public DwdTaobaoShangouOrderItemVerificationPlugin(
            @Qualifier("dorisDataSource") DataSource dorisDataSource) {
        this(new JdbcTemplate(dorisDataSource));
    }

    public DwdTaobaoShangouOrderItemVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return DwdTaobaoShangouOrderItemRow.TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        OutputManifest.Member member = request.member();
        if (!DwdTaobaoShangouOrderItemRow.TABLE.equals(member.objectKey())
                || !DwdTaobaoShangouOrderItemRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !DwdTaobaoShangouOrderItemRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || !DorisVerificationSupport.hasCompleteRowEvidence(member)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_TAOBAO_SHANGOU_ORDER_ITEM_MANIFEST_EVIDENCE_INVALID",
                    null, null, null, null, null);
        }
        final List<DorisVerificationSupport.ColumnSchema> actualSchema;
        final List<DwdTaobaoShangouOrderItemRow> rows;
        try {
            actualSchema = DorisVerificationSupport.describe(jdbcTemplate, DESCRIBE_SQL);
            rows = jdbcTemplate.query(SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "DORIS_DWD_TAOBAO_SHANGOU_ORDER_ITEM_QUERY_FAILED");
        }
        if (!expectedSchema().equals(actualSchema)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_TAOBAO_SHANGOU_ORDER_ITEM_SCHEMA_MISMATCH", null,
                    DorisVerificationSupport.schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound(
                    "DORIS_DWD_TAOBAO_SHANGOU_ORDER_ITEM_NOT_FOUND");
        }
        final DwdTaobaoShangouOrderItemBatch batch;
        try {
            batch = new DwdTaobaoShangouOrderItemBatch(rows);
        } catch (IllegalArgumentException exception) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "DORIS_DWD_TAOBAO_SHANGOU_ORDER_ITEM_BATCH_INVALID",
                    null, null, null, null, null);
        }
        return verifyBatchEvidence(member, batch);
    }

    static PhysicalOutputVerifier.VerificationResult verifyBatchEvidence(
            OutputManifest.Member member, DwdTaobaoShangouOrderItemBatch batch) {
        byte[] canonicalBytes = batch.canonicalBytes();
        String contentDigest = batch.contentDigest();
        String objectVersion = "sha256:" + contentDigest;
        long byteSize = canonicalBytes.length;
        long rowCount = batch.rowCount();
        String schemaDigest = DwdTaobaoShangouOrderItemRow.schemaDigest();
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, schemaDigest,
                    contentDigest, rowCount, byteSize);
        }
        if (member.contentDigest() == null || !member.contentDigest().equalsIgnoreCase(contentDigest)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "CONTENT_DIGEST_MISMATCH", objectVersion, schemaDigest,
                    contentDigest, rowCount, byteSize);
        }
        if (!schemaDigest.equalsIgnoreCase(member.schemaDigest())) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "SCHEMA_DIGEST_MISMATCH", objectVersion, schemaDigest,
                    contentDigest, rowCount, byteSize);
        }
        if (member.rowCount() == null || member.rowCount() != rowCount) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "ROW_COUNT_MISMATCH", objectVersion, schemaDigest,
                    contentDigest, rowCount, byteSize);
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "BYTE_SIZE_MISMATCH", objectVersion, schemaDigest,
                    contentDigest, rowCount, byteSize);
        }
        return PhysicalOutputVerifier.VerificationResult.verified(
                objectVersion, schemaDigest, contentDigest, rowCount, byteSize);
    }

    static List<DorisVerificationSupport.ColumnSchema> expectedSchema() {
        return DwdTaobaoShangouOrderItemRow.SCHEMA.columns().stream()
                .map(column -> new DorisVerificationSupport.ColumnSchema(
                        column.name(),
                        DorisVerificationSupport.normalizeType(column.dorisType()),
                        column.nullable(),
                        column.key()))
                .toList();
    }

    static RowMapper<DwdTaobaoShangouOrderItemRow> rowMapper() {
        return (rs, rowNum) -> new DwdTaobaoShangouOrderItemRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("item_line_key"), rs.getString("order_id"), rs.getInt("item_seq"),
                rs.getString("parent_item_line_key"), rs.getString("item_type"),
                rs.getString("item_type_rule"), rs.getString("item_type_evidence"),
                rs.getString("platform_item_id_raw"), rs.getString("platform_sku_id_raw"),
                rs.getString("unique_id_raw"), rs.getString("raw_food_type"), rs.getString("raw_group_type"),
                decimalText(rs.getBigDecimal("quantity")), decimalText(rs.getBigDecimal("unit_price")),
                decimalText(rs.getBigDecimal("line_amount")), decimalText(rs.getBigDecimal("user_pay_amount")),
                rs.getBoolean("owns_order_amount"),
                rs.getString("amount_unit"), rs.getString("amount_semantics"),
                rs.getString("amount_evidence"), rs.getString("join_rule"),
                rs.getString("source_header_dataset_version_id"), rs.getString("source_header_task_id"),
                rs.getString("source_header_attempt_id"), rs.getString("source_header_fencing_token"),
                rs.getString("source_header_claim_generation"), rs.getString("source_header_content_digest"),
                rs.getString("source_detail_dataset_version_id"), rs.getString("source_detail_task_id"),
                rs.getString("source_detail_attempt_id"), rs.getString("source_detail_fencing_token"),
                rs.getString("source_detail_claim_generation"), rs.getString("source_detail_content_digest"));
    }

    private static String decimalText(BigDecimal value) {
        return value == null ? null : value.toPlainString();
    }
}
