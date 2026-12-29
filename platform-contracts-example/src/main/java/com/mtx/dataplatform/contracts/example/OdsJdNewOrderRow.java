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
 * 京东 newOrder 观察级 ODS 物理行契约（{@code ods_jd_new_order}）。
 *
 * <p>本契约保存一次来源 {@code POST /jd/djsw/newOrder} 回调的观察事实。
 * 它不是订单事实、不是配送状态、也不是主动查询结果。
 * {@code source_status} 只保存报文 {@code statusId} 原文，不映射平台订单状态。</p>
 */
public record OdsJdNewOrderRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String billId,
        String sourceStatus,
        String sourceTimestamp,
        String messageType,
        String appKey,
        String encrypted,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-jd-new-order";
    public static final String STORAGE_PROFILE_ID = "doris-example-jd-new-order-v1";
    public static final String OUTPUT_TYPE = "ODS_JD_NEW_ORDER_V1";
    public static final String TABLE_NAME = "ods_jd_new_order";
    public static final Set<String> NULLABLE_COLUMNS = Set.of();

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final String ERROR_PREFIX = "ODS_JD_NEW_ORDER";

    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_jd_new_order/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "bill_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_status|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_timestamp|VARCHAR(32)|NOT_NULL|VALUE",
                    "message_type|VARCHAR(64)|NOT_NULL|VALUE",
                    "app_key|VARCHAR(64)|NOT_NULL|VALUE",
                    "encrypted|VARCHAR(8)|NOT_NULL|VALUE",
                    "input_ref|VARCHAR(512)|NOT_NULL|VALUE",
                    "input_version|VARCHAR(256)|NOT_NULL|VALUE",
                    "input_content_type|VARCHAR(128)|NOT_NULL|VALUE",
                    "raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("bill_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_status", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_timestamp", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("message_type", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("app_key", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("encrypted", "VARCHAR(8)", false, false),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public OdsJdNewOrderRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(billId, "bill_id", SCHEMA.maxCharacterLength("bill_id"));
        requireText(sourceStatus, "source_status", SCHEMA.maxCharacterLength("source_status"));
        requireText(sourceTimestamp, "source_timestamp", SCHEMA.maxCharacterLength("source_timestamp"));
        requireText(messageType, "message_type", SCHEMA.maxCharacterLength("message_type"));
        requireText(appKey, "app_key", SCHEMA.maxCharacterLength("app_key"));
        requireText(encrypted, "encrypted", SCHEMA.maxCharacterLength("encrypted"));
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
                billId, sourceStatus, sourceTimestamp, messageType, appKey, encrypted,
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
