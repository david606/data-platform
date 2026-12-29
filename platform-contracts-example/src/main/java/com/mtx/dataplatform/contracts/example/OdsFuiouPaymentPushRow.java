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
 * 富友支付推送观察级 ODS 物理行契约（{@code ods_fuiou_payment_push}）。
 *
 * <p>本契约保存一次来源 {@code POST /payment/store-push} 回调的观察事实。
 * 它不是支付事实、不是退款资金事实、不是订单关联，也不是订单推送。
 * {@code pay_state} 只保存报文 {@code payState} 原文，不推导到账或清算。</p>
 */
public record OdsFuiouPaymentPushRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String paySsn,
        String payTm,
        String mchntCd,
        String payState,
        String sourcePaySsn,
        String refundTm,
        String refundAmt,
        String fySettle,
        String acntNoInfoList,
        String payAmt,
        String orderNo,
        String rawJson,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-fuiou-payment-push";
    public static final String STORAGE_PROFILE_ID = "doris-example-fuiou-payment-push-v1";
    public static final String OUTPUT_TYPE = "ODS_FUIOU_PAYMENT_PUSH_V1";
    public static final String TABLE_NAME = "ods_fuiou_payment_push";
    public static final Set<String> NULLABLE_COLUMNS = Set.of(
            "source_pay_ssn", "refund_tm", "refund_amt");

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final String ERROR_PREFIX = "ODS_FUIOU_PAYMENT_PUSH";

    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_fuiou_payment_push/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "pay_ssn|VARCHAR(128)|NOT_NULL|VALUE",
                    "pay_tm|VARCHAR(32)|NOT_NULL|VALUE",
                    "mchnt_cd|VARCHAR(64)|NOT_NULL|VALUE",
                    "pay_state|VARCHAR(16)|NOT_NULL|VALUE",
                    "source_pay_ssn|VARCHAR(128)|NULL|VALUE",
                    "refund_tm|VARCHAR(32)|NULL|VALUE",
                    "refund_amt|VARCHAR(32)|NULL|VALUE",
                    "fy_settle|VARCHAR(8)|NOT_NULL|VALUE",
                    "acnt_no_info_list|VARCHAR(4096)|NOT_NULL|VALUE",
                    "pay_amt|VARCHAR(32)|NOT_NULL|VALUE",
                    "order_no|VARCHAR(128)|NOT_NULL|VALUE",
                    "raw_json|VARCHAR(8192)|NOT_NULL|VALUE",
                    "input_ref|VARCHAR(512)|NOT_NULL|VALUE",
                    "input_version|VARCHAR(256)|NOT_NULL|VALUE",
                    "input_content_type|VARCHAR(128)|NOT_NULL|VALUE",
                    "raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("pay_ssn", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("pay_tm", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("mchnt_cd", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("pay_state", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("source_pay_ssn", "VARCHAR(128)", false, true),
                    new ClaimOutputSchema.Column("refund_tm", "VARCHAR(32)", false, true),
                    new ClaimOutputSchema.Column("refund_amt", "VARCHAR(32)", false, true),
                    new ClaimOutputSchema.Column("fy_settle", "VARCHAR(8)", false, false),
                    new ClaimOutputSchema.Column("acnt_no_info_list", "VARCHAR(4096)", false, false),
                    new ClaimOutputSchema.Column("pay_amt", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("order_no", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_json", "VARCHAR(8192)", false, false),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public OdsFuiouPaymentPushRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(paySsn, "pay_ssn", SCHEMA.maxCharacterLength("pay_ssn"));
        requireText(payTm, "pay_tm", SCHEMA.maxCharacterLength("pay_tm"));
        requireText(mchntCd, "mchnt_cd", SCHEMA.maxCharacterLength("mchnt_cd"));
        requireText(payState, "pay_state", SCHEMA.maxCharacterLength("pay_state"));
        sourcePaySsn = optionalText(sourcePaySsn, "source_pay_ssn", SCHEMA.maxCharacterLength("source_pay_ssn"));
        refundTm = optionalText(refundTm, "refund_tm", SCHEMA.maxCharacterLength("refund_tm"));
        refundAmt = optionalText(refundAmt, "refund_amt", SCHEMA.maxCharacterLength("refund_amt"));
        requireText(fySettle, "fy_settle", SCHEMA.maxCharacterLength("fy_settle"));
        if (!"true".equals(fySettle) && !"false".equals(fySettle)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_FY_SETTLE_INVALID");
        }
        requireText(acntNoInfoList, "acnt_no_info_list", SCHEMA.maxCharacterLength("acnt_no_info_list"));
        requireText(payAmt, "pay_amt", SCHEMA.maxCharacterLength("pay_amt"));
        requireText(orderNo, "order_no", SCHEMA.maxCharacterLength("order_no"));
        requireText(rawJson, "raw_json", SCHEMA.maxCharacterLength("raw_json"));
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
        return ClaimRowCanonicalizer.canonicalBytesNullable(java.util.Arrays.asList(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                paySsn, payTm, mchntCd, payState, sourcePaySsn, refundTm, refundAmt,
                fySettle, acntNoInfoList, payAmt, orderNo, rawJson,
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

    private static String optionalText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (value.length() > maxLength) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
        return value;
    }
}
