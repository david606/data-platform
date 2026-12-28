package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 美团外卖代运营部分退款的 ODS 物理行契约（{@code ods_meituan_refund}）。
 *
 * <p><b>业务定位</b>：本契约保存<b>一次来源退款回调的观察事实</b>，不是退款账本、
 * 不是到账流水，也不是退款与原支付的关联记录。每一条回调写入一行：同一
 * {@code refund_id} 的 {@code part} 与 {@code agree} 是两次独立观察，不得合并或覆盖。</p>
 *
 * <p><b>首期只接受已有样本的 {@code part} / {@code agree}</b>。{@code raw_notify_type}
 * 逐字保留来源 {@code notify_type} 原文。{@code agree} 只表示来源同意该退款申请，
 * <b>不得</b>解释为退款到账成功。官方写明餐饮外卖退款推送不提供到账成功或失败。</p>
 *
 * <p><b>禁止虚构的字段（刻意不建列）</b>：</p>
 * <ul>
 *   <li>支付交易号 / 原支付交易号：样本与官方参数表均无该字段，不得用 {@code order_id}
 *       或 {@code refund_id} 顶替；</li>
 *   <li>到账状态：来源不提供，不得把 {@code agree} 或 {@code res_type} 映射为到账成功；</li>
 *   <li>退款商品明细：属后续切片，本表不拆行。</li>
 * </ul>
 *
 * <p><b>金额</b>：{@code refund_amount_yuan} 来自报文 {@code money}，单位元、固定 2 位小数。
 * 官方写明空串不是 0，因此本列允许真正 NULL。不得把订单总价或商品 {@code refund_price}
 * 当作本列。</p>
 *
 * <p><b>隔离性</b>：独立 datasetId、独立物理表、独立 Storage Profile、独立输出类型，
 * 不读写 {@code ods_meituan_order} 或任何 POC 表。</p>
 */
public record OdsMeituanRefundRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String callbackType,
        String refundId,
        String orderId,
        String sourceAppId,
        String poiCode,
        String rawNotifyType,
        String rawResType,
        String refundAmountYuan,
        String refundCreatedAt,
        String sourceEventAt,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-meituan-refund";
    public static final String STORAGE_PROFILE_ID = "doris-example-meituan-refund-v1";
    public static final String OUTPUT_TYPE = "ODS_MEITUAN_REFUND_V1";
    public static final String TABLE_NAME = "ods_meituan_refund";

    /**
     * 允许为真正 NULL 的业务列。
     *
     * <p>只包含来源明确可能不提供金额的 {@code money}。{@code refund_id} /
     * {@code raw_notify_type} 等观察身份缺失时应拒绝整条，而不是落空值。</p>
     */
    public static final Set<String> NULLABLE_COLUMNS = Set.of("refund_amount_yuan");

    /** 金额上限，与 {@code DECIMAL(18,2)} 对齐。 */
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999999999.99");
    private static final int MAX_SCALE = 2;
    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern EPOCH_OR_INSTANT = Pattern.compile("[0-9]{1,12}");
    private static final String ERROR_PREFIX = "ODS_MEITUAN_REFUND";

    /**
     * 输出类型声明：Claim 四元组为 Doris UNIQUE KEY，其余为业务 VALUE 列。
     *
     * <p>列顺序即规范化字节的字段顺序；类型必须与
     * {@code deploy/compose/doris/ods_meituan_refund.sql} 逐列一致。</p>
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_meituan_refund/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "callback_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "refund_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_app_id|VARCHAR(64)|NOT_NULL|VALUE",
                    "poi_code|VARCHAR(64)|NOT_NULL|VALUE",
                    "raw_notify_type|VARCHAR(32)|NOT_NULL|VALUE",
                    "raw_res_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "refund_amount_yuan|DECIMAL(18,2)|NULL|VALUE",
                    "refund_created_at|VARCHAR(32)|NOT_NULL|VALUE",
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
                    new ClaimOutputSchema.Column("refund_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("order_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_app_id", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("poi_code", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("raw_notify_type", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("raw_res_type", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("refund_amount_yuan", "DECIMAL(18,2)", false, true),
                    new ClaimOutputSchema.Column("refund_created_at", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_event_at", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public OdsMeituanRefundRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(callbackType, "callback_type", SCHEMA.maxCharacterLength("callback_type"));
        requireText(refundId, "refund_id", SCHEMA.maxCharacterLength("refund_id"));
        requireText(orderId, "order_id", SCHEMA.maxCharacterLength("order_id"));
        requireText(sourceAppId, "source_app_id", SCHEMA.maxCharacterLength("source_app_id"));
        requireText(poiCode, "poi_code", SCHEMA.maxCharacterLength("poi_code"));
        requireText(rawNotifyType, "raw_notify_type", SCHEMA.maxCharacterLength("raw_notify_type"));
        requireText(rawResType, "raw_res_type", SCHEMA.maxCharacterLength("raw_res_type"));
        refundAmountYuan = normalizeNullableAmount(refundAmountYuan, "refund_amount_yuan");
        refundCreatedAt = normalizeInstant(refundCreatedAt, "refund_created_at", false);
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
     * 可空金额：空白视为来源未提供（NULL），不是 0。
     *
     * <p>非空值沿用订单金额纪律：拒绝负数、拒绝超过 2 位小数、拒绝超上限，
     * 不静默四舍五入。</p>
     */
    public static String normalizeNullableAmount(String rawAmount, String column) {
        if (rawAmount == null || rawAmount.isBlank()) {
            return null;
        }
        return normalizeAmount(rawAmount, column);
    }

    public static String normalizeAmount(String rawAmount, String column) {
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
        if (value.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_TOO_LARGE:" + column);
        }
        if (value.stripTrailingZeros().scale() > MAX_SCALE) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_SCALE_EXCEEDED:" + column);
        }
        return value.setScale(MAX_SCALE, RoundingMode.UNNECESSARY).toPlainString();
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
                callbackType, refundId, orderId, sourceAppId, poiCode,
                rawNotifyType, rawResType, refundAmountYuan,
                refundCreatedAt, sourceEventAt,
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
