package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 美团外卖出餐观察（官方 855 出餐考核 / 969 出餐完成）的 ODS 物理行契约（{@code ods_meituan_meal}）。
 *
 * <p><b>业务定位</b>：本契约保存<b>一次来源出餐回调的观察事实</b>，不是履约状态机，
 * 也不是出餐完成时间账本。每一条回调写入一行；855 与 969 即使指向同一 {@code order_id}
 * 也是两次独立观察，不得合并、覆盖或互相推导状态。</p>
 *
 * <p><b>855</b>：保存 {@code food_done_status}、{@code on_time_status} 原文。
 * 官方说明 1 待出餐 / 2 已出餐 / 3 未出餐，以及 0 超时 / 1 未超时 / 2 未上报出餐，
 * 本层不据此映射标准履约状态。四份样本中 {@code not_on_time_reason_type} 三份为空串、
 * 一份为 {@code 1}，因此空串落真正 NULL。{@code update_time} 暂按可空字段处理，
 * 有值时规范化为来源更新时间，缺失不补默认。</p>
 *
 * <p><b>969</b>：保存已证实的 {@code source}、{@code wm_order_id_view} 原文。
 * {@code source=0} 的业务含义未经本仓库官方页摘录证实，不得枚举映射。
 * 不得把 969 当成 855 的「已出餐」完成态，也不得伪造出餐完成时间。</p>
 *
 * <p><b>隔离性</b>：独立 datasetId、独立物理表、独立 Storage Profile、独立输出类型，
 * 不读写 {@code ods_meituan_order}、{@code ods_meituan_delivery} 或任何 POC 表。</p>
 */
public record OdsMeituanMealRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String callbackType,
        String orderId,
        String sourceAppId,
        String poiCode,
        String foodDoneStatus,
        String onTimeStatus,
        String notOnTimeReasonType,
        String mealUpdatedAt,
        String rawSource,
        String wmOrderIdView,
        String sourceEventAt,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-meituan-meal";
    public static final String STORAGE_PROFILE_ID = "doris-example-meituan-meal-v1";
    public static final String OUTPUT_TYPE = "ODS_MEITUAN_MEAL_V1";
    public static final String TABLE_NAME = "ods_meituan_meal";

    /**
     * 允许为真正 NULL 的业务列。
     *
     * <p>855 与 969 字段集合不同，对方专属列在本行必须为 NULL。
     * {@code not_on_time_reason_type} 与 {@code update_time} 按样本证据可空，
     * 空串不是 0，也不是「准时」。</p>
     */
    public static final Set<String> NULLABLE_COLUMNS = Set.of(
            "food_done_status",
            "on_time_status",
            "not_on_time_reason_type",
            "meal_updated_at",
            "raw_source",
            "wm_order_id_view");

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern EPOCH_OR_INSTANT = Pattern.compile("[0-9]{1,12}");
    private static final String ERROR_PREFIX = "ODS_MEITUAN_MEAL";

    /**
     * 输出类型声明：Claim 四元组为 Doris UNIQUE KEY，其余为业务 VALUE 列。
     *
     * <p>列顺序即规范化字节的字段顺序；类型必须与
     * {@code deploy/compose/doris/ods_meituan_meal.sql} 逐列一致。</p>
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_meituan_meal/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "callback_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_app_id|VARCHAR(64)|NOT_NULL|VALUE",
                    "poi_code|VARCHAR(64)|NOT_NULL|VALUE",
                    "food_done_status|VARCHAR(16)|NULL|VALUE",
                    "on_time_status|VARCHAR(16)|NULL|VALUE",
                    "not_on_time_reason_type|VARCHAR(32)|NULL|VALUE",
                    "meal_updated_at|VARCHAR(32)|NULL|VALUE",
                    "raw_source|VARCHAR(16)|NULL|VALUE",
                    "wm_order_id_view|VARCHAR(128)|NULL|VALUE",
                    "source_event_at|VARCHAR(32)|NOT_NULL|VALUE",
                    "input_ref|VARCHAR(512)|NOT_NULL|VALUE",
                    "input_version|VARCHAR(256)|NOT_NULL|VALUE",
                    "input_content_type|VARCHAR(128)|NOT_NULL|VALUE",
                    "raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("callback_type", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("order_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_app_id", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("poi_code", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("food_done_status", "VARCHAR(16)", false, true),
                    new ClaimOutputSchema.Column("on_time_status", "VARCHAR(16)", false, true),
                    new ClaimOutputSchema.Column("not_on_time_reason_type", "VARCHAR(32)", false, true),
                    new ClaimOutputSchema.Column("meal_updated_at", "VARCHAR(32)", false, true),
                    new ClaimOutputSchema.Column("raw_source", "VARCHAR(16)", false, true),
                    new ClaimOutputSchema.Column("wm_order_id_view", "VARCHAR(128)", false, true),
                    new ClaimOutputSchema.Column("source_event_at", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public OdsMeituanMealRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(callbackType, "callback_type", SCHEMA.maxCharacterLength("callback_type"));
        requireText(orderId, "order_id", SCHEMA.maxCharacterLength("order_id"));
        requireText(sourceAppId, "source_app_id", SCHEMA.maxCharacterLength("source_app_id"));
        requireText(poiCode, "poi_code", SCHEMA.maxCharacterLength("poi_code"));
        foodDoneStatus = normalizeNullableText(
                foodDoneStatus, "food_done_status", SCHEMA.maxCharacterLength("food_done_status"));
        onTimeStatus = normalizeNullableText(
                onTimeStatus, "on_time_status", SCHEMA.maxCharacterLength("on_time_status"));
        notOnTimeReasonType = normalizeNullableText(
                notOnTimeReasonType, "not_on_time_reason_type",
                SCHEMA.maxCharacterLength("not_on_time_reason_type"));
        mealUpdatedAt = normalizeInstant(mealUpdatedAt, "meal_updated_at", true);
        rawSource = normalizeNullableText(
                rawSource, "raw_source", SCHEMA.maxCharacterLength("raw_source"));
        wmOrderIdView = normalizeNullableText(
                wmOrderIdView, "wm_order_id_view", SCHEMA.maxCharacterLength("wm_order_id_view"));
        sourceEventAt = normalizeInstant(sourceEventAt, "source_event_at", false);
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

    /**
     * 可空原文：空白视为来源未提供（NULL），不是空串，也不是默认枚举值。
     *
     * <p>非空值按字符串原样保留，超长拒绝，不截断。</p>
     */
    public static String normalizeNullableText(String rawValue, String column, int maxLength) {
        if (rawValue == null || rawValue.isBlank()) {
            return null;
        }
        String trimmed = rawValue.trim();
        if (trimmed.length() > maxLength) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + column.toUpperCase(Locale.ROOT) + "_INVALID");
        }
        return trimmed;
    }

    /**
     * 规范化来源时间。接受 Unix 秒或已规范化的 ISO-8601 UTC 文本，收敛到
     * {@link Instant#toString()}，避免 Doris DATETIME 经 JDBC 按会话时区改写。
     */
    public static String normalizeInstant(String rawValue, String column, boolean nullable) {
        if (rawValue == null || rawValue.isBlank()) {
            if (nullable) {
                return null;
            }
            throw new IllegalArgumentException(ERROR_PREFIX + "_TIMESTAMP_REQUIRED:" + column);
        }
        String trimmed = rawValue.trim();
        if (EPOCH_OR_INSTANT.matcher(trimmed).matches()) {
            try {
                return Instant.ofEpochSecond(Long.parseLong(trimmed)).toString();
            } catch (NumberFormatException | DateTimeParseException exception) {
                throw new IllegalArgumentException(ERROR_PREFIX + "_TIMESTAMP_INVALID:" + column, exception);
            }
        }
        try {
            return Instant.parse(trimmed).toString();
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TIMESTAMP_INVALID:" + column, exception);
        }
    }

    @Override
    public byte[] canonicalBytes() {
        return ClaimRowCanonicalizer.canonicalBytesNullable(java.util.Arrays.asList(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                callbackType, orderId, sourceAppId, poiCode,
                foodDoneStatus, onTimeStatus, notOnTimeReasonType, mealUpdatedAt,
                rawSource, wmOrderIdView, sourceEventAt,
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
