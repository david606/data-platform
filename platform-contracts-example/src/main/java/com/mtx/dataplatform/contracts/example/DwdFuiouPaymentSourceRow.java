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
 * 富友支付来源事实（{@code dwd_fuiou_payment_source}）。
 *
 * <p>一行对应一次已发布的 {@code payState=1} 支付推送观察。不是清算到账，不是统一支付模型。
 * {@code order_no} 只作为弱关联原文，{@code order_association_kind} 固定为 {@code WEAK_ORDER_NO}。</p>
 */
public record DwdFuiouPaymentSourceRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String paySsn,
        String payTm,
        String mchntCd,
        String payState,
        String fySettle,
        String payAmt,
        String orderNo,
        String orderAssociationKind,
        String sourceInputRef,
        String sourceInputVersion,
        String sourceRawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "dwd-fuiou-payment-source";
    public static final String STORAGE_PROFILE_ID = "doris-example-dwd-fuiou-payment-source-v1";
    public static final String OUTPUT_TYPE = "DWD_FUIOU_PAYMENT_SOURCE_V1";
    public static final String TABLE_NAME = "dwd_fuiou_payment_source";
    public static final String ORDER_ASSOCIATION_KIND = "WEAK_ORDER_NO";
    public static final Set<String> NULLABLE_COLUMNS = Set.of();

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final String ERROR_PREFIX = "DWD_FUIOU_PAYMENT_SOURCE";

    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "dwd_fuiou_payment_source/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "pay_ssn|VARCHAR(128)|NOT_NULL|VALUE",
                    "pay_tm|VARCHAR(32)|NOT_NULL|VALUE",
                    "mchnt_cd|VARCHAR(64)|NOT_NULL|VALUE",
                    "pay_state|VARCHAR(16)|NOT_NULL|VALUE",
                    "fy_settle|VARCHAR(8)|NOT_NULL|VALUE",
                    "pay_amt|VARCHAR(32)|NOT_NULL|VALUE",
                    "order_no|VARCHAR(128)|NOT_NULL|VALUE",
                    "order_association_kind|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_input_ref|VARCHAR(512)|NOT_NULL|VALUE",
                    "source_input_version|VARCHAR(256)|NOT_NULL|VALUE",
                    "source_raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("pay_ssn", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("pay_tm", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("mchnt_cd", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("pay_state", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("fy_settle", "VARCHAR(8)", false, false),
                    new ClaimOutputSchema.Column("pay_amt", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("order_no", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("order_association_kind", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("source_input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("source_raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public DwdFuiouPaymentSourceRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(paySsn, "pay_ssn", SCHEMA.maxCharacterLength("pay_ssn"));
        requireText(payTm, "pay_tm", SCHEMA.maxCharacterLength("pay_tm"));
        requireText(mchntCd, "mchnt_cd", SCHEMA.maxCharacterLength("mchnt_cd"));
        requireText(payState, "pay_state", SCHEMA.maxCharacterLength("pay_state"));
        if (!"1".equals(payState)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_PAY_STATE_NOT_PAYMENT");
        }
        requireText(fySettle, "fy_settle", SCHEMA.maxCharacterLength("fy_settle"));
        if (!"true".equals(fySettle) && !"false".equals(fySettle)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_FY_SETTLE_INVALID");
        }
        requireText(payAmt, "pay_amt", SCHEMA.maxCharacterLength("pay_amt"));
        requireText(orderNo, "order_no", SCHEMA.maxCharacterLength("order_no"));
        requireText(orderAssociationKind, "order_association_kind",
                SCHEMA.maxCharacterLength("order_association_kind"));
        if (!ORDER_ASSOCIATION_KIND.equals(orderAssociationKind)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_ORDER_ASSOCIATION_KIND_INVALID");
        }
        requireText(sourceInputRef, "source_input_ref", SCHEMA.maxCharacterLength("source_input_ref"));
        requireText(sourceInputVersion, "source_input_version",
                SCHEMA.maxCharacterLength("source_input_version"));
        if (sourceRawPayloadSha256 == null || !sourceRawPayloadSha256.matches("[0-9a-f]{64}")) {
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
                paySsn, payTm, mchntCd, payState, fySettle, payAmt, orderNo, orderAssociationKind,
                sourceInputRef, sourceInputVersion, sourceRawPayloadSha256));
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
