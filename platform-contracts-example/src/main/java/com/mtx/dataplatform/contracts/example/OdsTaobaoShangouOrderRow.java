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
 * 淘宝闪购 217 订单生效通知的 ODS 物理行契约（{@code ods_taobao_shangou_order}）。
 *
 * <p><b>业务定位</b>：本契约保存<b>一次来源 217 回调的观察事实</b>。旧系统
 * {@code TaobaoEventType.TYPE_217} 的中文说明是「订单生效，店铺可以看到新订单」，
 * 且 217 是旧系统唯一的订单生效锚点。本层只记录该通知本身，不推导订单状态、
 * 不补查订单详情、不生成支付或商品事实。</p>
 *
 * <p><b>已核实字段</b>：订单号取 {@code message.id}（不是 {@code message.orderId}）；
 * {@code appId}、{@code requestId}、外层 {@code timestamp} 为接入必填。
 * {@code message.shopId} 在旧接入层并非必填，因此按可空列保存。</p>
 *
 * <p><b>隔离性</b>：独立 datasetId、独立物理表、独立 Storage Profile、独立输出类型，
 * 不读写任何美团 ODS 表。</p>
 */
public record OdsTaobaoShangouOrderRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String callbackType,
        String orderId,
        String sourceAppId,
        String shopId,
        String requestId,
        String sourceEventAt,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-taobao-shangou-order";
    public static final String STORAGE_PROFILE_ID = "doris-example-taobao-shangou-order-v1";
    public static final String OUTPUT_TYPE = "ODS_TAOBAO_SHANGOU_ORDER_V1";
    public static final String TABLE_NAME = "ods_taobao_shangou_order";

    /**
     * 允许为真正 NULL 的业务列。
     *
     * <p>{@code shop_id} 来自 {@code message.shopId}。旧接入测试的 217 报文可以只有
     * {@code message.id}，因此缺失时落 NULL，不补默认门店。</p>
     */
    public static final Set<String> NULLABLE_COLUMNS = Set.of("shop_id");

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern EPOCH_TEXT = Pattern.compile("[0-9]{1,13}");
    private static final long MILLISECOND_TIMESTAMP_LOWER_BOUND = 10_000_000_000L;
    private static final String ERROR_PREFIX = "ODS_TAOBAO_SHANGOU_ORDER";

    /**
     * 输出类型声明：Claim 四元组为 Doris UNIQUE KEY，其余为业务 VALUE 列。
     *
     * <p>列顺序即规范化字节的字段顺序；类型必须与
     * {@code deploy/compose/doris/ods_taobao_shangou_order.sql} 逐列一致。</p>
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_taobao_shangou_order/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "callback_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_app_id|VARCHAR(64)|NOT_NULL|VALUE",
                    "shop_id|VARCHAR(64)|NULL|VALUE",
                    "request_id|VARCHAR(128)|NOT_NULL|VALUE",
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
                    new ClaimOutputSchema.Column("shop_id", "VARCHAR(64)", false, true),
                    new ClaimOutputSchema.Column("request_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_event_at", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public OdsTaobaoShangouOrderRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(callbackType, "callback_type", SCHEMA.maxCharacterLength("callback_type"));
        if (!"217".equals(callbackType)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CALLBACK_TYPE_INVALID");
        }
        requireText(orderId, "order_id", SCHEMA.maxCharacterLength("order_id"));
        requireText(sourceAppId, "source_app_id", SCHEMA.maxCharacterLength("source_app_id"));
        shopId = normalizeNullableText(shopId, "shop_id", SCHEMA.maxCharacterLength("shop_id"));
        requireText(requestId, "request_id", SCHEMA.maxCharacterLength("request_id"));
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
     * 可空原文：空白视为来源未提供（NULL），不是空串。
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
     * 规范化来源时间。
     *
     * <p>旧系统 {@code ComparableMessageVersionCodec} 把小于 {@code 10_000_000_000}
     * 的时间戳按秒处理，否则按毫秒处理。本方法沿用同一分界，收敛到
     * {@link Instant#toString()}。</p>
     */
    public static String normalizeInstant(String rawValue, String column, boolean nullable) {
        if (rawValue == null || rawValue.isBlank()) {
            if (nullable) {
                return null;
            }
            throw new IllegalArgumentException(ERROR_PREFIX + "_TIMESTAMP_REQUIRED:" + column);
        }
        String trimmed = rawValue.trim();
        if (EPOCH_TEXT.matcher(trimmed).matches()) {
            try {
                long raw = Long.parseLong(trimmed);
                Instant instant = raw < MILLISECOND_TIMESTAMP_LOWER_BOUND
                        ? Instant.ofEpochSecond(raw)
                        : Instant.ofEpochMilli(raw);
                return instant.toString();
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
                callbackType, orderId, sourceAppId, shopId, requestId, sourceEventAt,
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
