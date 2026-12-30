package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 京东外卖订单头 DWD（{@code dwd_jd_waimai_order_header}）。
 *
 * <p>一行对应「一笔已发布 newOrder 观察 + 同一订单号的已发布 order/es/query 详情」。
 * 不是统一四渠道订单事实，不含商品、金额拆分、支付、退款、AFS。</p>
 *
 * <p><b>关联规则</b>：命令 {@code orderId}、newOrder ODS {@code bill_id} 与详情 ODS
 * {@code order_id} 三者字符串全等；详情 JSON {@code orderId} 必须与命令全等。</p>
 *
 * <p><b>订单状态</b>：{@code raw_order_status} 保存详情 JSON {@code orderStatus} 原文，
 * 不把回调 {@code statusId} 当作订单状态。</p>
 *
 * <p><b>金额口径</b>：{@code total_price_cent} 取详情 JSON {@code orderTotalMoney}，
 * 按旧系统 {@code JdMapperSupport.cents} 的分单位语义读取；不是应结金额。</p>
 */
public record DwdJdWaimaiOrderHeaderRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String orderId,
        String sourceAppKey,
        String rawOrderStatus,
        String statusMappingRule,
        String statusMappingEvidence,
        Long totalPriceCent,
        String amountUnit,
        String amountSemantics,
        String amountEvidence,
        String joinRule,
        String sourceNewOrderDatasetVersionId,
        String sourceNewOrderTaskId,
        String sourceNewOrderAttemptId,
        String sourceNewOrderFencingToken,
        String sourceNewOrderClaimGeneration,
        String sourceNewOrderContentDigest,
        String sourceDetailDatasetVersionId,
        String sourceDetailTaskId,
        String sourceDetailAttemptId,
        String sourceDetailFencingToken,
        String sourceDetailClaimGeneration,
        String sourceDetailContentDigest
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "dwd-jd-waimai-order-header";
    public static final String STORAGE_PROFILE_ID = "doris-example-dwd-jd-waimai-order-header-v1";
    public static final String OUTPUT_TYPE = "DWD_JD_WAIMAI_ORDER_HEADER_V1";
    public static final String TABLE_NAME = "dwd_jd_waimai_order_header";
    public static final String TRANSFORM_ID = "jd-waimai-order-header";
    public static final String STATUS_MAPPING_RULE = "ORDER_ES_QUERY_STATUS_PASSTHROUGH";
    public static final String STATUS_MAPPING_EVIDENCE = "UNVERIFIED";
    public static final String AMOUNT_UNIT = "FEN";
    public static final String AMOUNT_SEMANTICS = "ORDER_ES_QUERY_TOTAL_MONEY_NOT_SETTLEMENT";
    public static final String AMOUNT_EVIDENCE = "VERIFIED_CODE";
    public static final String JOIN_RULE = "BILL_ID_EQUALS_ORDER_ID";
    public static final Set<String> NULLABLE_COLUMNS = Set.of();

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final String ERROR_PREFIX = "DWD_JD_WAIMAI_ORDER_HEADER";

    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "dwd_jd_waimai_order_header/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_app_key|VARCHAR(64)|NOT_NULL|VALUE",
                    "raw_order_status|VARCHAR(64)|NOT_NULL|VALUE",
                    "status_mapping_rule|VARCHAR(64)|NOT_NULL|VALUE",
                    "status_mapping_evidence|VARCHAR(32)|NOT_NULL|VALUE",
                    "total_price_cent|BIGINT|NOT_NULL|VALUE",
                    "amount_unit|VARCHAR(16)|NOT_NULL|VALUE",
                    "amount_semantics|VARCHAR(64)|NOT_NULL|VALUE",
                    "amount_evidence|VARCHAR(32)|NOT_NULL|VALUE",
                    "join_rule|VARCHAR(64)|NOT_NULL|VALUE",
                    "source_new_order_dataset_version_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_new_order_task_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_new_order_attempt_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_new_order_fencing_token|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_new_order_claim_generation|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_new_order_content_digest|CHAR(64)|NOT_NULL|VALUE",
                    "source_detail_dataset_version_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_detail_task_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_detail_attempt_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_detail_fencing_token|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_detail_claim_generation|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_detail_content_digest|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("order_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_app_key", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("raw_order_status", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("status_mapping_rule", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("status_mapping_evidence", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("total_price_cent", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("amount_unit", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("amount_semantics", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("amount_evidence", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("join_rule", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("source_new_order_dataset_version_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_new_order_task_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_new_order_attempt_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_new_order_fencing_token", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_new_order_claim_generation", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_new_order_content_digest", "CHAR(64)", false, false),
                    new ClaimOutputSchema.Column("source_detail_dataset_version_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_detail_task_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_detail_attempt_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_detail_fencing_token", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_detail_claim_generation", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_detail_content_digest", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public DwdJdWaimaiOrderHeaderRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(orderId, "order_id", SCHEMA.maxCharacterLength("order_id"));
        requireText(sourceAppKey, "source_app_key", SCHEMA.maxCharacterLength("source_app_key"));
        requireText(rawOrderStatus, "raw_order_status", SCHEMA.maxCharacterLength("raw_order_status"));
        requireText(statusMappingRule, "status_mapping_rule", SCHEMA.maxCharacterLength("status_mapping_rule"));
        if (!STATUS_MAPPING_RULE.equals(statusMappingRule)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_STATUS_MAPPING_RULE_INVALID");
        }
        requireText(statusMappingEvidence, "status_mapping_evidence",
                SCHEMA.maxCharacterLength("status_mapping_evidence"));
        if (!STATUS_MAPPING_EVIDENCE.equals(statusMappingEvidence)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_STATUS_MAPPING_EVIDENCE_INVALID");
        }
        if (totalPriceCent == null) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TOTAL_PRICE_CENT_REQUIRED");
        }
        requireText(amountUnit, "amount_unit", SCHEMA.maxCharacterLength("amount_unit"));
        if (!AMOUNT_UNIT.equals(amountUnit)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_UNIT_INVALID");
        }
        requireText(amountSemantics, "amount_semantics", SCHEMA.maxCharacterLength("amount_semantics"));
        if (!AMOUNT_SEMANTICS.equals(amountSemantics)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_SEMANTICS_INVALID");
        }
        requireText(amountEvidence, "amount_evidence", SCHEMA.maxCharacterLength("amount_evidence"));
        if (!AMOUNT_EVIDENCE.equals(amountEvidence)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_EVIDENCE_INVALID");
        }
        requireText(joinRule, "join_rule", SCHEMA.maxCharacterLength("join_rule"));
        if (!JOIN_RULE.equals(joinRule)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_JOIN_RULE_INVALID");
        }
        requireText(sourceNewOrderDatasetVersionId, "source_new_order_dataset_version_id",
                SCHEMA.maxCharacterLength("source_new_order_dataset_version_id"));
        requireIdentity(sourceNewOrderTaskId, "sourceNewOrderTaskId");
        requireIdentity(sourceNewOrderAttemptId, "sourceNewOrderAttemptId");
        requireText(sourceNewOrderFencingToken, "source_new_order_fencing_token",
                SCHEMA.maxCharacterLength("source_new_order_fencing_token"));
        requireText(sourceNewOrderClaimGeneration, "source_new_order_claim_generation",
                SCHEMA.maxCharacterLength("source_new_order_claim_generation"));
        requireDigest(sourceNewOrderContentDigest, "source_new_order_content_digest");
        requireText(sourceDetailDatasetVersionId, "source_detail_dataset_version_id",
                SCHEMA.maxCharacterLength("source_detail_dataset_version_id"));
        requireIdentity(sourceDetailTaskId, "sourceDetailTaskId");
        requireIdentity(sourceDetailAttemptId, "sourceDetailAttemptId");
        requireText(sourceDetailFencingToken, "source_detail_fencing_token",
                SCHEMA.maxCharacterLength("source_detail_fencing_token"));
        requireText(sourceDetailClaimGeneration, "source_detail_claim_generation",
                SCHEMA.maxCharacterLength("source_detail_claim_generation"));
        requireDigest(sourceDetailContentDigest, "source_detail_content_digest");
    }

    public static String schemaDigest() {
        return SCHEMA.schemaDigest();
    }

    @Override
    public byte[] canonicalBytes() {
        return ClaimRowCanonicalizer.canonicalBytes(List.of(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                orderId, sourceAppKey, rawOrderStatus, statusMappingRule, statusMappingEvidence,
                Long.toString(totalPriceCent), amountUnit, amountSemantics, amountEvidence, joinRule,
                sourceNewOrderDatasetVersionId, sourceNewOrderTaskId, sourceNewOrderAttemptId,
                sourceNewOrderFencingToken, sourceNewOrderClaimGeneration, sourceNewOrderContentDigest,
                sourceDetailDatasetVersionId, sourceDetailTaskId, sourceDetailAttemptId,
                sourceDetailFencingToken, sourceDetailClaimGeneration, sourceDetailContentDigest));
    }

    @Override
    public String contentDigest() {
        return ClaimRowCanonicalizer.sha256Hex(canonicalBytes());
    }

    private static void requireIdentity(String value, String field) {
        if (value == null || !SAFE_IDENTITY.matcher(value).matches()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }

    private static void requireText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field);
        if (value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }

    private static void requireDigest(String value, String field) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }
}
