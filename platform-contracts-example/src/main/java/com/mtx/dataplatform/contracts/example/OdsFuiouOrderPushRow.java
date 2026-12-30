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
 * 富友订单推送观察级 ODS 物理行契约（{@code ods_fuiou_order_push}）。
 *
 * <p><b>业务定位</b>：本契约保存<b>一次来源 {@code POST /order/store-push} 回调的观察事实</b>。
 * 它不是堂食订单、不是外卖订单、不是收银标准化，也不是支付推送。
 * {@code orderType} 只保存报文原始值（生产可见 {@code 01}/{@code 02}/{@code 03}），
 * 不映射为堂食、外卖、收银等业务枚举，不推导统一订单状态。</p>
 *
 * <p><b>已核实字段</b>：依据 PE-43 生产 JSON。数值字段按十进制文本保存原文，
 * 不换算金额单位或时间纪元。不把完整 {@code structured.order} 写入本行。</p>
 *
 * <p><b>隔离性</b>：独立 datasetId、独立物理表、独立 Storage Profile、独立输出类型，
 * 不读写美团或淘宝 ODS 表，也不并入支付推送。</p>
 */
public record OdsFuiouOrderPushRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String orderNo,
        String orderType,
        String pushType,
        String recUpdTm,
        String mchntCd,
        String shopId,
        String orderState,
        String orderAmt,
        String payAmt,
        String crtTm,
        String channelType,
        String paySsn,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-fuiou-order-push";
    public static final String STORAGE_PROFILE_ID = "doris-example-fuiou-order-push-v1";
    public static final String OUTPUT_TYPE = "ODS_FUIOU_ORDER_PUSH_V1";
    public static final String TABLE_NAME = "ods_fuiou_order_push";
    public static final Set<String> NULLABLE_COLUMNS = Set.of();

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final String ERROR_PREFIX = "ODS_FUIOU_ORDER_PUSH";

    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_fuiou_order_push/v2",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "order_no|VARCHAR(128)|NOT_NULL|VALUE",
                    "order_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "push_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "rec_upd_tm|VARCHAR(32)|NOT_NULL|VALUE",
                    "mchnt_cd|VARCHAR(64)|NOT_NULL|VALUE",
                    "shop_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "order_state|VARCHAR(16)|NOT_NULL|VALUE",
                    "order_amt|VARCHAR(64)|NOT_NULL|VALUE",
                    "pay_amt|VARCHAR(64)|NOT_NULL|VALUE",
                    "crt_tm|VARCHAR(32)|NOT_NULL|VALUE",
                    "channel_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "pay_ssn|VARCHAR(128)|NOT_NULL|VALUE",
                    "input_ref|VARCHAR(512)|NOT_NULL|VALUE",
                    "input_version|VARCHAR(256)|NOT_NULL|VALUE",
                    "input_content_type|VARCHAR(128)|NOT_NULL|VALUE",
                    "raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("order_no", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("order_type", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("push_type", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("rec_upd_tm", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("mchnt_cd", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("shop_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("order_state", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("order_amt", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("pay_amt", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("crt_tm", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("channel_type", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("pay_ssn", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public OdsFuiouOrderPushRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(orderNo, "order_no", SCHEMA.maxCharacterLength("order_no"));
        requireText(orderType, "order_type", SCHEMA.maxCharacterLength("order_type"));
        requireText(pushType, "push_type", SCHEMA.maxCharacterLength("push_type"));
        requireText(recUpdTm, "rec_upd_tm", SCHEMA.maxCharacterLength("rec_upd_tm"));
        requireText(mchntCd, "mchnt_cd", SCHEMA.maxCharacterLength("mchnt_cd"));
        requireText(shopId, "shop_id", SCHEMA.maxCharacterLength("shop_id"));
        requireText(orderState, "order_state", SCHEMA.maxCharacterLength("order_state"));
        requireText(orderAmt, "order_amt", SCHEMA.maxCharacterLength("order_amt"));
        requireText(payAmt, "pay_amt", SCHEMA.maxCharacterLength("pay_amt"));
        requireText(crtTm, "crt_tm", SCHEMA.maxCharacterLength("crt_tm"));
        requireText(channelType, "channel_type", SCHEMA.maxCharacterLength("channel_type"));
        requireText(paySsn, "pay_ssn", SCHEMA.maxCharacterLength("pay_ssn"));
        requireText(inputRef, "input_ref", SCHEMA.maxCharacterLength("input_ref"));
        requireText(inputVersion, "input_version", SCHEMA.maxCharacterLength("input_version"));
        requireText(inputContentType, "input_content_type", SCHEMA.maxCharacterLength("input_content_type"));
        if (rawPayloadSha256 == null || !rawPayloadSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_RAW_PAYLOAD_DIGEST_INVALID");
        }
    }

    public static String schemaDigest() {
        return SCHEMA.schemaDigest();
    }

    @Override
    public byte[] canonicalBytes() {
        return ClaimRowCanonicalizer.canonicalBytes(List.of(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                orderNo, orderType, pushType, recUpdTm, mchntCd,
                shopId, orderState, orderAmt, payAmt, crtTm, channelType, paySsn,
                inputRef, inputVersion, inputContentType, rawPayloadSha256));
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
