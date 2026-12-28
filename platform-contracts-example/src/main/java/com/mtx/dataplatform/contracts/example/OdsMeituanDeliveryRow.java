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
 * 美团外卖非接单配送状态（官方 440）的 ODS 物理行契约（{@code ods_meituan_delivery}）。
 *
 * <p><b>业务定位</b>：本契约保存<b>一次来源配送回调的观察事实</b>，不是履约状态机，
 * 也不是配送员档案。每一条回调写入一行；同一 {@code order_id} 的多次配送状态
 * 是多次独立观察，不得合并或覆盖。</p>
 *
 * <p><b>{@code raw_logistics_status} 原样保存</b>。官方 440 页列出 5 / 10 / 15 / 20 / 40 / 100；
 * 已发布样本还出现过 0 / 200。未知取值仍按来源原文落库，<b>不得</b>映射为标准履约状态。</p>
 *
 * <p><b>{@code logistics_code}</b>：官方非必填、按字符串读取并保留前导零；样本有值
 * {@code 2002}。缺失或空串落真正 NULL，不得补默认编码。</p>
 *
 * <p><b>刻意不建列</b>：骑手姓名、手机号、手机号后四位、骑手 userid 等配送员个人信息；
 * 标准履约状态；主动补查得到的订单详情。</p>
 *
 * <p><b>隔离性</b>：独立 datasetId、独立物理表、独立 Storage Profile、独立输出类型，
 * 不读写 {@code ods_meituan_order}、{@code ods_meituan_refund} 或任何 POC 表。</p>
 */
public record OdsMeituanDeliveryRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String callbackType,
        String orderId,
        String sourceAppId,
        String poiCode,
        String rawLogisticsStatus,
        String logisticsCode,
        String logisticsStatusAt,
        String sourceEventAt,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-meituan-delivery";
    public static final String STORAGE_PROFILE_ID = "doris-example-meituan-delivery-v1";
    public static final String OUTPUT_TYPE = "ODS_MEITUAN_DELIVERY_V1";
    public static final String TABLE_NAME = "ods_meituan_delivery";

    /**
     * 允许为真正 NULL 的业务列。
     *
     * <p>只包含官方非必填的 {@code logistics_code}。{@code order_id} /
     * {@code raw_logistics_status} 等观察身份缺失时应拒绝整条，而不是落空值。</p>
     */
    public static final Set<String> NULLABLE_COLUMNS = Set.of("logistics_code");

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern EPOCH_OR_INSTANT = Pattern.compile("[0-9]{1,12}");
    private static final String ERROR_PREFIX = "ODS_MEITUAN_DELIVERY";

    /**
     * 输出类型声明：Claim 四元组为 Doris UNIQUE KEY，其余为业务 VALUE 列。
     *
     * <p>列顺序即规范化字节的字段顺序；类型必须与
     * {@code deploy/compose/doris/ods_meituan_delivery.sql} 逐列一致。</p>
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_meituan_delivery/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "callback_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_app_id|VARCHAR(64)|NOT_NULL|VALUE",
                    "poi_code|VARCHAR(64)|NOT_NULL|VALUE",
                    "raw_logistics_status|VARCHAR(16)|NOT_NULL|VALUE",
                    "logistics_code|VARCHAR(32)|NULL|VALUE",
                    "logistics_status_at|VARCHAR(32)|NOT_NULL|VALUE",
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
                    new ClaimOutputSchema.Column("raw_logistics_status", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("logistics_code", "VARCHAR(32)", false, true),
                    new ClaimOutputSchema.Column("logistics_status_at", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_event_at", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public OdsMeituanDeliveryRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(callbackType, "callback_type", SCHEMA.maxCharacterLength("callback_type"));
        requireText(orderId, "order_id", SCHEMA.maxCharacterLength("order_id"));
        requireText(sourceAppId, "source_app_id", SCHEMA.maxCharacterLength("source_app_id"));
        requireText(poiCode, "poi_code", SCHEMA.maxCharacterLength("poi_code"));
        requireText(rawLogisticsStatus, "raw_logistics_status",
                SCHEMA.maxCharacterLength("raw_logistics_status"));
        logisticsCode = normalizeNullableText(
                logisticsCode, "logistics_code", SCHEMA.maxCharacterLength("logistics_code"));
        logisticsStatusAt = normalizeInstant(logisticsStatusAt, "logistics_status_at", false);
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
     * 可空原文：空白视为来源未提供（NULL），不是空串，也不是默认配送方式。
     *
     * <p>非空值按字符串原样保留（含前导零），超长拒绝，不截断。</p>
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
                rawLogisticsStatus, logisticsCode,
                logisticsStatusAt, sourceEventAt,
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
