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
 * 富友候选订单头 DWD（{@code dwd_fuiou_candidate_order_header}）。
 *
 * <p>一行对应一笔<b>已发布</b>订单推送 ODS，且来源 {@code orderType=01}。
 * 规则 ID {@code FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01}。堂食语义为 {@code UNCONFIRMED}，
 * <b>不是</b>已确认堂食订单。{@code orderType=02/03} 排除；其它值拒绝进入。
 * 不合并 03、不做支付关联、状态标准化或金额换算。</p>
 */
public record DwdFuiouCandidateOrderHeaderRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String orderNo,
        String shopId,
        String mchntCd,
        String sourceOrderType,
        String channelType,
        String pushType,
        String rawOrderState,
        String orderAmt,
        String payAmt,
        String amountUnit,
        String crtTm,
        String timeEpoch,
        String dineInRule,
        String odsDatasetVersionId,
        String odsContentDigest
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "dwd-fuiou-candidate-order-header";
    public static final String STORAGE_PROFILE_ID = "doris-example-dwd-fuiou-candidate-order-header-v1";
    public static final String OUTPUT_TYPE = "DWD_FUIOU_CANDIDATE_ORDER_HEADER_V1";
    public static final String TABLE_NAME = "dwd_fuiou_candidate_order_header";
    public static final String TRANSFORM_ID = "fuiou-dine-in-candidate-order-type-01";
    public static final String DINE_IN_RULE = "FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01";
    public static final String AMOUNT_UNIT = "UNCONFIRMED";
    public static final String TIME_EPOCH = "UNCONFIRMED";
    public static final String ORDER_TYPE_CANDIDATE = "01";
    public static final String ORDER_TYPE_EXCLUDED_02 = "02";
    public static final String ORDER_TYPE_EXCLUDED_03 = "03";
    public static final Set<String> NULLABLE_COLUMNS = Set.of();

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final String ERROR_PREFIX = "DWD_FUIOU_CANDIDATE_ORDER_HEADER";

    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "dwd_fuiou_candidate_order_header/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "order_no|VARCHAR(128)|NOT_NULL|VALUE",
                    "shop_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "mchnt_cd|VARCHAR(64)|NOT_NULL|VALUE",
                    "source_order_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "channel_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "push_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "raw_order_state|VARCHAR(16)|NOT_NULL|VALUE",
                    "order_amt|VARCHAR(64)|NOT_NULL|VALUE",
                    "pay_amt|VARCHAR(64)|NOT_NULL|VALUE",
                    "amount_unit|VARCHAR(16)|NOT_NULL|VALUE",
                    "crt_tm|VARCHAR(32)|NOT_NULL|VALUE",
                    "time_epoch|VARCHAR(16)|NOT_NULL|VALUE",
                    "dine_in_rule|VARCHAR(64)|NOT_NULL|VALUE",
                    "ods_dataset_version_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "ods_content_digest|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("order_no", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("shop_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("mchnt_cd", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("source_order_type", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("channel_type", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("push_type", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("raw_order_state", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("order_amt", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("pay_amt", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("amount_unit", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("crt_tm", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("time_epoch", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("dine_in_rule", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("ods_dataset_version_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("ods_content_digest", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public DwdFuiouCandidateOrderHeaderRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(orderNo, "order_no", SCHEMA.maxCharacterLength("order_no"));
        requireText(shopId, "shop_id", SCHEMA.maxCharacterLength("shop_id"));
        requireText(mchntCd, "mchnt_cd", SCHEMA.maxCharacterLength("mchnt_cd"));
        requireText(sourceOrderType, "source_order_type", SCHEMA.maxCharacterLength("source_order_type"));
        if (!ORDER_TYPE_CANDIDATE.equals(sourceOrderType)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_SOURCE_ORDER_TYPE_INVALID");
        }
        requireText(channelType, "channel_type", SCHEMA.maxCharacterLength("channel_type"));
        requireText(pushType, "push_type", SCHEMA.maxCharacterLength("push_type"));
        requireText(rawOrderState, "raw_order_state", SCHEMA.maxCharacterLength("raw_order_state"));
        requireText(orderAmt, "order_amt", SCHEMA.maxCharacterLength("order_amt"));
        requireText(payAmt, "pay_amt", SCHEMA.maxCharacterLength("pay_amt"));
        requireText(amountUnit, "amount_unit", SCHEMA.maxCharacterLength("amount_unit"));
        if (!AMOUNT_UNIT.equals(amountUnit)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_UNIT_INVALID");
        }
        requireText(crtTm, "crt_tm", SCHEMA.maxCharacterLength("crt_tm"));
        requireText(timeEpoch, "time_epoch", SCHEMA.maxCharacterLength("time_epoch"));
        if (!TIME_EPOCH.equals(timeEpoch)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TIME_EPOCH_INVALID");
        }
        requireText(dineInRule, "dine_in_rule", SCHEMA.maxCharacterLength("dine_in_rule"));
        if (!DINE_IN_RULE.equals(dineInRule)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_DINE_IN_RULE_INVALID");
        }
        requireText(odsDatasetVersionId, "ods_dataset_version_id",
                SCHEMA.maxCharacterLength("ods_dataset_version_id"));
        if (odsContentDigest == null || !odsContentDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_ODS_CONTENT_DIGEST_INVALID");
        }
    }

    public static String schemaDigest() {
        return SCHEMA.schemaDigest();
    }

    @Override
    public byte[] canonicalBytes() {
        return ClaimRowCanonicalizer.canonicalBytes(List.of(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                orderNo, shopId, mchntCd, sourceOrderType, channelType, pushType, rawOrderState,
                orderAmt, payAmt, amountUnit, crtTm, timeEpoch, dineInRule,
                odsDatasetVersionId, odsContentDigest));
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
}
