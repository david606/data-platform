package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 淘宝闪购订单商品明细 DWD 物理行（{@code dwd_taobao_shangou_order_item}）。
 *
 * <p>一行对应一次 {@code DATA_TRANSFORM} Claim 下展开后的一条销售商品行，
 * 含套餐父行、套餐子项和餐盒行。不是统一四渠道商品事实，不含优惠、支付、退款。</p>
 *
 * <p><b>输入边界</b>：只来自已发布 getOrder ODS 的 {@code groups[].items[]} 与套餐
 * {@code foodGroup[][]}，并要求同 {@code order_id} 的已发布订单头 DWD。
 * 不读取 217 原始观察行，不读取退款 ODS。</p>
 *
 * <p><b>金额口径</b>：数量与金额保存源 JSON number 的十进制值，单位
 * {@link #AMOUNT_UNIT}，不转换为分。官方单位 {@code UNVERIFIED}。
 * {@code PACKAGE_CHILD} 的 {@code line_amount}/{@code user_pay_amount} 强制 NULL，
 * {@code owns_order_amount=false}，不计入订单金额。</p>
 *
 * <p><b>物理身份</b>：Claim 四元组 + {@code item_line_key}。同一 Claim 可对应多行。</p>
 */
public record DwdTaobaoShangouOrderItemRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String itemLineKey,
        String orderId,
        int itemSeq,
        String parentItemLineKey,
        String itemType,
        String itemTypeRule,
        String itemTypeEvidence,
        String platformItemIdRaw,
        String platformSkuIdRaw,
        String uniqueIdRaw,
        String rawFoodType,
        String rawGroupType,
        String quantity,
        String unitPrice,
        String lineAmount,
        String userPayAmount,
        boolean ownsOrderAmount,
        String amountUnit,
        String amountSemantics,
        String amountEvidence,
        String joinRule,
        String sourceHeaderDatasetVersionId,
        String sourceHeaderTaskId,
        String sourceHeaderAttemptId,
        String sourceHeaderFencingToken,
        String sourceHeaderClaimGeneration,
        String sourceHeaderContentDigest,
        String sourceDetailDatasetVersionId,
        String sourceDetailTaskId,
        String sourceDetailAttemptId,
        String sourceDetailFencingToken,
        String sourceDetailClaimGeneration,
        String sourceDetailContentDigest
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "dwd-taobao-shangou-order-item";
    public static final String STORAGE_PROFILE_ID = "doris-example-dwd-taobao-shangou-order-item-v1";
    public static final String OUTPUT_TYPE = "DWD_TAOBAO_SHANGOU_ORDER_ITEM_V1";
    public static final String TABLE_NAME = "dwd_taobao_shangou_order_item";
    public static final String TRANSFORM_ID = "taobao-shangou-order-items";
    public static final String ITEM_TYPE_PRODUCT = "PRODUCT";
    public static final String ITEM_TYPE_PACKAGE_PARENT = "PACKAGE_PARENT";
    public static final String ITEM_TYPE_PACKAGE_CHILD = "PACKAGE_CHILD";
    public static final String ITEM_TYPE_PACKAGING = "PACKAGING";
    public static final String ITEM_TYPE_RULE = "GROUPS_ITEMS_FOODGROUP_AND_GROUP_TYPE";
    public static final String EVIDENCE_RAW_STORAGE_JSON = "RAW_STORAGE_JSON";
    public static final String EVIDENCE_VERIFIED_CODE = "VERIFIED_CODE";
    public static final String AMOUNT_UNIT = "SOURCE_JSON_NUMBER";
    public static final String AMOUNT_SEMANTICS = "GETORDER_ITEM_NOT_SETTLEMENT";
    public static final String AMOUNT_EVIDENCE = "UNVERIFIED";
    public static final String JOIN_RULE = "ORDER_ID_EQUALS_HEADER_AND_GETORDER_GROUPS";
    public static final int DECIMAL_PRECISION = 18;
    public static final int DECIMAL_SCALE = 6;
    public static final Set<String> NULLABLE_COLUMNS = Set.of(
            "parent_item_line_key",
            "platform_item_id_raw",
            "platform_sku_id_raw",
            "unique_id_raw",
            "raw_food_type",
            "raw_group_type",
            "quantity",
            "unit_price",
            "line_amount",
            "user_pay_amount");
    public static final List<String> BUSINESS_COLUMNS = List.of(
            "item_line_key", "order_id", "item_seq", "parent_item_line_key", "item_type",
            "item_type_rule", "item_type_evidence", "platform_item_id_raw", "platform_sku_id_raw",
            "unique_id_raw", "raw_food_type", "raw_group_type", "quantity", "unit_price",
            "line_amount", "user_pay_amount", "owns_order_amount", "amount_unit",
            "amount_semantics", "amount_evidence", "join_rule",
            "source_header_dataset_version_id", "source_header_task_id", "source_header_attempt_id",
            "source_header_fencing_token", "source_header_claim_generation", "source_header_content_digest",
            "source_detail_dataset_version_id", "source_detail_task_id", "source_detail_attempt_id",
            "source_detail_fencing_token", "source_detail_claim_generation", "source_detail_content_digest");

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern ITEM_LINE_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,256}");
    private static final String ERROR_PREFIX = "DWD_TAOBAO_SHANGOU_ORDER_ITEM";
    private static final BigDecimal MAX_DECIMAL = new BigDecimal("999999999999.999999");

    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "dwd_taobao_shangou_order_item/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "item_line_key|VARCHAR(256)|NOT_NULL|KEY",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "item_seq|INT|NOT_NULL|VALUE",
                    "parent_item_line_key|VARCHAR(256)|NULL|VALUE",
                    "item_type|VARCHAR(32)|NOT_NULL|VALUE",
                    "item_type_rule|VARCHAR(64)|NOT_NULL|VALUE",
                    "item_type_evidence|VARCHAR(32)|NOT_NULL|VALUE",
                    "platform_item_id_raw|VARCHAR(128)|NULL|VALUE",
                    "platform_sku_id_raw|VARCHAR(128)|NULL|VALUE",
                    "unique_id_raw|VARCHAR(128)|NULL|VALUE",
                    "raw_food_type|VARCHAR(32)|NULL|VALUE",
                    "raw_group_type|VARCHAR(32)|NULL|VALUE",
                    "quantity|DECIMAL(18,6)|NULL|VALUE",
                    "unit_price|DECIMAL(18,6)|NULL|VALUE",
                    "line_amount|DECIMAL(18,6)|NULL|VALUE",
                    "user_pay_amount|DECIMAL(18,6)|NULL|VALUE",
                    "owns_order_amount|BOOLEAN|NOT_NULL|VALUE",
                    "amount_unit|VARCHAR(32)|NOT_NULL|VALUE",
                    "amount_semantics|VARCHAR(64)|NOT_NULL|VALUE",
                    "amount_evidence|VARCHAR(32)|NOT_NULL|VALUE",
                    "join_rule|VARCHAR(64)|NOT_NULL|VALUE",
                    "source_header_dataset_version_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_header_task_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_header_attempt_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_header_fencing_token|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_header_claim_generation|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_header_content_digest|CHAR(64)|NOT_NULL|VALUE",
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
                    new ClaimOutputSchema.Column("item_line_key", "VARCHAR(256)", true, false),
                    new ClaimOutputSchema.Column("order_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("item_seq", "INT", false, false),
                    new ClaimOutputSchema.Column("parent_item_line_key", "VARCHAR(256)", false, true),
                    new ClaimOutputSchema.Column("item_type", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("item_type_rule", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("item_type_evidence", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("platform_item_id_raw", "VARCHAR(128)", false, true),
                    new ClaimOutputSchema.Column("platform_sku_id_raw", "VARCHAR(128)", false, true),
                    new ClaimOutputSchema.Column("unique_id_raw", "VARCHAR(128)", false, true),
                    new ClaimOutputSchema.Column("raw_food_type", "VARCHAR(32)", false, true),
                    new ClaimOutputSchema.Column("raw_group_type", "VARCHAR(32)", false, true),
                    new ClaimOutputSchema.Column("quantity", "DECIMAL(18,6)", false, true),
                    new ClaimOutputSchema.Column("unit_price", "DECIMAL(18,6)", false, true),
                    new ClaimOutputSchema.Column("line_amount", "DECIMAL(18,6)", false, true),
                    new ClaimOutputSchema.Column("user_pay_amount", "DECIMAL(18,6)", false, true),
                    new ClaimOutputSchema.Column("owns_order_amount", "BOOLEAN", false, false),
                    new ClaimOutputSchema.Column("amount_unit", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("amount_semantics", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("amount_evidence", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("join_rule", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("source_header_dataset_version_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_header_task_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_header_attempt_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_header_fencing_token", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_header_claim_generation", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_header_content_digest", "CHAR(64)", false, false),
                    new ClaimOutputSchema.Column("source_detail_dataset_version_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_detail_task_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_detail_attempt_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_detail_fencing_token", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_detail_claim_generation", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_detail_content_digest", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public DwdTaobaoShangouOrderItemRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireItemLineKey(itemLineKey, "item_line_key");
        requireText(orderId, "order_id", SCHEMA.maxCharacterLength("order_id"));
        if (itemSeq < 0) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_ITEM_SEQ_INVALID");
        }
        parentItemLineKey = normalizeNullableItemLineKey(parentItemLineKey);
        requireText(itemType, "item_type", SCHEMA.maxCharacterLength("item_type"));
        if (!ITEM_TYPE_PRODUCT.equals(itemType)
                && !ITEM_TYPE_PACKAGE_PARENT.equals(itemType)
                && !ITEM_TYPE_PACKAGE_CHILD.equals(itemType)
                && !ITEM_TYPE_PACKAGING.equals(itemType)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_ITEM_TYPE_INVALID");
        }
        requireText(itemTypeRule, "item_type_rule", SCHEMA.maxCharacterLength("item_type_rule"));
        if (!ITEM_TYPE_RULE.equals(itemTypeRule)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_ITEM_TYPE_RULE_INVALID");
        }
        requireText(itemTypeEvidence, "item_type_evidence", SCHEMA.maxCharacterLength("item_type_evidence"));
        if (!EVIDENCE_RAW_STORAGE_JSON.equals(itemTypeEvidence)
                && !EVIDENCE_VERIFIED_CODE.equals(itemTypeEvidence)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_ITEM_TYPE_EVIDENCE_INVALID");
        }
        platformItemIdRaw = normalizeNullableText(platformItemIdRaw, "platform_item_id_raw");
        platformSkuIdRaw = normalizeNullableText(platformSkuIdRaw, "platform_sku_id_raw");
        uniqueIdRaw = normalizeNullableText(uniqueIdRaw, "unique_id_raw");
        rawFoodType = normalizeNullableText(rawFoodType, "raw_food_type");
        rawGroupType = normalizeNullableText(rawGroupType, "raw_group_type");
        quantity = normalizeNullableDecimal(quantity, "quantity");
        unitPrice = normalizeNullableDecimal(unitPrice, "unit_price");
        lineAmount = normalizeNullableDecimal(lineAmount, "line_amount");
        userPayAmount = normalizeNullableDecimal(userPayAmount, "user_pay_amount");
        if (ITEM_TYPE_PACKAGE_CHILD.equals(itemType)) {
            if (parentItemLineKey == null) {
                throw new IllegalArgumentException(ERROR_PREFIX + "_PARENT_ITEM_LINE_KEY_REQUIRED");
            }
            if (ownsOrderAmount || lineAmount != null || userPayAmount != null) {
                throw new IllegalArgumentException(ERROR_PREFIX + "_PACKAGE_CHILD_AMOUNT_MUST_BE_NULL");
            }
        } else if (parentItemLineKey != null) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_PARENT_ITEM_LINE_KEY_FORBIDDEN");
        } else if (!ownsOrderAmount) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_OWNS_ORDER_AMOUNT_INVALID");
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
        requireText(sourceHeaderDatasetVersionId, "source_header_dataset_version_id",
                SCHEMA.maxCharacterLength("source_header_dataset_version_id"));
        requireIdentity(sourceHeaderTaskId, "sourceHeaderTaskId");
        requireIdentity(sourceHeaderAttemptId, "sourceHeaderAttemptId");
        requireText(sourceHeaderFencingToken, "source_header_fencing_token",
                SCHEMA.maxCharacterLength("source_header_fencing_token"));
        requireText(sourceHeaderClaimGeneration, "source_header_claim_generation",
                SCHEMA.maxCharacterLength("source_header_claim_generation"));
        requireDigest(sourceHeaderContentDigest, "source_header_content_digest");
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

    /**
     * 将 JSON number 十进制文本规范为 DECIMAL(18,6) 文本。
     * 超过 6 位小数或超出精度时失败，不四舍五入。
     */
    public static String normalizeDecimal(String rawAmount, String column) {
        if (rawAmount == null || rawAmount.isBlank()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_REQUIRED:" + column);
        }
        final BigDecimal value;
        try {
            value = new BigDecimal(rawAmount.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_INVALID:" + column, exception);
        }
        if (value.signum() < 0) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_NEGATIVE:" + column);
        }
        if (value.compareTo(MAX_DECIMAL) > 0) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_TOO_LARGE:" + column);
        }
        if (value.stripTrailingZeros().scale() > DECIMAL_SCALE) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_SCALE_EXCEEDED:" + column);
        }
        try {
            return value.setScale(DECIMAL_SCALE, RoundingMode.UNNECESSARY).toPlainString();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_SCALE_EXCEEDED:" + column, exception);
        }
    }

    public static String normalizeNullableDecimal(String rawAmount, String column) {
        if (rawAmount == null || rawAmount.isBlank()) {
            return null;
        }
        return normalizeDecimal(rawAmount, column);
    }

    @Override
    public byte[] canonicalBytes() {
        return ClaimRowCanonicalizer.canonicalBytesNullable(java.util.Arrays.asList(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                itemLineKey, orderId, Integer.toString(itemSeq), parentItemLineKey, itemType,
                itemTypeRule, itemTypeEvidence, platformItemIdRaw, platformSkuIdRaw, uniqueIdRaw,
                rawFoodType, rawGroupType, quantity, unitPrice, lineAmount, userPayAmount,
                Boolean.toString(ownsOrderAmount), amountUnit, amountSemantics, amountEvidence, joinRule,
                sourceHeaderDatasetVersionId, sourceHeaderTaskId, sourceHeaderAttemptId,
                sourceHeaderFencingToken, sourceHeaderClaimGeneration, sourceHeaderContentDigest,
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

    private static void requireItemLineKey(String value, String field) {
        if (value == null || !ITEM_LINE_KEY.matcher(value).matches()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }

    private static String normalizeNullableItemLineKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        requireItemLineKey(value, "parent_item_line_key");
        return value;
    }

    private static void requireText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field);
        if (value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }

    private static String normalizeNullableText(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > SCHEMA.maxCharacterLength(field)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
        return trimmed;
    }

    private static void requireDigest(String value, String field) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }
}
