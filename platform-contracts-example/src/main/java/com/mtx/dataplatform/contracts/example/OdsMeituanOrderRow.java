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
 * 美团外卖订单的 ODS 物理行契约（{@code ods_meituan_order}）。
 *
 * <p><b>业务定位</b>：本契约保存<b>来源报文中的原始订单事实</b>，不是标准订单模型，也不是支付流水。
 * 语义映射（例如把 {@code status=4} 解释为「商家已接单」）属于 DWD 层职责，本层不做推断：
 * {@code raw_status} / {@code raw_pay_type} 保存来源原文，调用方自行解释。原因见
 * {@code docs/investigation/developer-edition/DE-EXAMPLE-P1-specification.md} §7.1.1
 * （「来源事实，不做语义推断」）与 §7.3（{@code status=2} 的语义映射仍是 {@code UNVERIFIED}）。</p>
 *
 * <p><b>只接受 441 非接单订单回调</b>：美团订单族的 440（配送）/ 855（出餐考核）/ 969（出餐完成）
 * 与 441 共用同一个 {@code sourceId}，但<b>不携带</b> {@code status} / {@code payType} / {@code total} /
 * {@code ctime}。把它们的缺失值补成默认值就是伪造业务事实，因此 Executor 会显式拒绝非 441 回调，
 * 本契约也只在 441 的字段形状下成立。{@code callback_type} 列保留该判定依据。</p>
 *
 * <p><b>金额单位纪律（不可混用）</b>：</p>
 * <ul>
 *   <li>{@code *_yuan} 列是来源报文中的<b>元</b>，固定 2 位小数；</li>
 *   <li>{@code *_cent} 列是 {@code poiReceiveDetail} 内的<b>分</b>，保持来源整数；</li>
 *   <li>两者表达同一笔用户侧金额的不同表示，<b>不得相加</b>，也不得相互换算后覆盖。</li>
 * </ul>
 *
 * <p><b>支付交易号（重要，禁止伪造）</b>：美团外卖订单报文<b>没有</b>支付交易号，样本实测亦无。
 * 本表因此<b>不设</b> {@code payment_transaction_id} 列，而不是填 NULL 占位或拿 {@code order_id} 顶替。
 * 支付观察与退款关联属于独立数据集（见 {@code OdsPaymentPocRow} 的同类约束）。</p>
 *
 * <p><b>可空列与摘要口径</b>：本类型是仓库内第一个声明真正 NULL 的输出类型。可空列的 NULL
 * 用 {@link ClaimRowCanonicalizer#canonicalBytesNullable(List)} 的 {@code -1} 长度前缀编码，
 * 与既有非空输出类型的编码互不影响。声明必须三处一致：本类 {@link #NULLABLE_COLUMNS}、
 * {@link ClaimOutputSchema.Column#nullable()}、以及 Doris DDL 的 {@code NULL}。</p>
 *
 * <p><b>隔离性</b>：独立 datasetId、独立物理表、独立 Storage Profile、独立输出类型，
 * 不读写 {@code ods_order_poc} / {@code ods_payment_poc} 的任何数据或注册状态。</p>
 */
public record OdsMeituanOrderRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String callbackType,
        String orderId,
        String sourceAppId,
        String poiCode,
        String poiName,
        String rawStatus,
        String rawPayType,
        String totalAmountYuan,
        String originalAmountYuan,
        String shippingFeeYuan,
        Long onlinePaymentCent,
        Long poiReceiveCent,
        Long logisticsFeeCent,
        Long platformServiceFeeCent,
        int itemCount,
        String orderCreatedAt,
        String sourceEventAt,
        String sourceUpdatedAt,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-meituan-order";
    public static final String STORAGE_PROFILE_ID = "doris-example-meituan-order-v1";
    public static final String OUTPUT_TYPE = "ODS_MEITUAN_ORDER_V1";
    public static final String TABLE_NAME = "ods_meituan_order";

    /**
     * 允许为真正 NULL 的业务列。
     *
     * <p>只包含「来源报文确实可能不提供」的字段。{@code order_id} / {@code raw_status} /
     * {@code total_amount_yuan} 等订单必备事实<b>不在</b>此集合内：它们缺失时应拒绝整条输出，
     * 而不是落一个空值让下游误以为「订单没有金额」。</p>
     */
    public static final Set<String> NULLABLE_COLUMNS = Set.of(
            "poi_name",
            "online_payment_cent",
            "poi_receive_cent",
            "logistics_fee_cent",
            "platform_service_fee_cent",
            "source_updated_at");

    /** 金额上限，与 {@code DECIMAL(18,2)} 对齐。 */
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999999999.99");
    /** 单次金额最多 2 位小数；超过即拒绝而不是静默四舍五入。 */
    private static final int MAX_SCALE = 2;
    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern EPOCH_OR_INSTANT = Pattern.compile("[0-9]{1,12}");
    private static final String ERROR_PREFIX = "ODS_MEITUAN_ORDER";

    /**
     * 输出类型声明：Claim 四元组为 Doris UNIQUE KEY，其余为业务 VALUE 列。
     *
     * <p>列顺序即规范化字节的字段顺序；类型必须与 {@code deploy/compose/doris/ods_meituan_order.sql}
     * 的物理表定义逐列一致，否则 {@code DESC} 核验会失败。</p>
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_meituan_order/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "callback_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_app_id|VARCHAR(64)|NOT_NULL|VALUE",
                    "poi_code|VARCHAR(64)|NOT_NULL|VALUE",
                    "poi_name|VARCHAR(256)|NULL|VALUE",
                    "raw_status|VARCHAR(16)|NOT_NULL|VALUE",
                    "raw_pay_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "total_amount_yuan|DECIMAL(18,2)|NOT_NULL|VALUE",
                    "original_amount_yuan|DECIMAL(18,2)|NOT_NULL|VALUE",
                    "shipping_fee_yuan|DECIMAL(18,2)|NOT_NULL|VALUE",
                    "online_payment_cent|BIGINT|NULL|VALUE",
                    "poi_receive_cent|BIGINT|NULL|VALUE",
                    "logistics_fee_cent|BIGINT|NULL|VALUE",
                    "platform_service_fee_cent|BIGINT|NULL|VALUE",
                    "item_count|INT|NOT_NULL|VALUE",
                    "order_created_at|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_event_at|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_updated_at|VARCHAR(32)|NULL|VALUE",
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
                    new ClaimOutputSchema.Column("poi_name", "VARCHAR(256)", false, true),
                    new ClaimOutputSchema.Column("raw_status", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("raw_pay_type", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("total_amount_yuan", "DECIMAL(18,2)", false, false),
                    new ClaimOutputSchema.Column("original_amount_yuan", "DECIMAL(18,2)", false, false),
                    new ClaimOutputSchema.Column("shipping_fee_yuan", "DECIMAL(18,2)", false, false),
                    new ClaimOutputSchema.Column("online_payment_cent", "BIGINT", false, true),
                    new ClaimOutputSchema.Column("poi_receive_cent", "BIGINT", false, true),
                    new ClaimOutputSchema.Column("logistics_fee_cent", "BIGINT", false, true),
                    new ClaimOutputSchema.Column("platform_service_fee_cent", "BIGINT", false, true),
                    new ClaimOutputSchema.Column("item_count", "INT", false, false),
                    new ClaimOutputSchema.Column("order_created_at", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_event_at", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_updated_at", "VARCHAR(32)", false, true),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    /** 物理表名，派生自 {@link #SCHEMA}。 */
    public static final String TABLE = SCHEMA.table();

    public OdsMeituanOrderRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(callbackType, "callback_type", SCHEMA.maxCharacterLength("callback_type"));
        requireText(orderId, "order_id", SCHEMA.maxCharacterLength("order_id"));
        requireText(sourceAppId, "source_app_id", SCHEMA.maxCharacterLength("source_app_id"));
        requireText(poiCode, "poi_code", SCHEMA.maxCharacterLength("poi_code"));
        // 可空列：null 表示来源未提供；空串视为非法，避免「存在但为空」冒充 NULL。
        requireNullableText(poiName, "poi_name", SCHEMA.maxCharacterLength("poi_name"));
        requireText(rawStatus, "raw_status", SCHEMA.maxCharacterLength("raw_status"));
        requireText(rawPayType, "raw_pay_type", SCHEMA.maxCharacterLength("raw_pay_type"));
        totalAmountYuan = normalizeAmount(totalAmountYuan, "total_amount_yuan");
        originalAmountYuan = normalizeAmount(originalAmountYuan, "original_amount_yuan");
        shippingFeeYuan = normalizeAmount(shippingFeeYuan, "shipping_fee_yuan");
        requireCent(onlinePaymentCent, "online_payment_cent");
        requireCent(poiReceiveCent, "poi_receive_cent");
        requireCent(logisticsFeeCent, "logistics_fee_cent");
        requireCent(platformServiceFeeCent, "platform_service_fee_cent");
        if (itemCount < 0) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_ITEM_COUNT_INVALID");
        }
        orderCreatedAt = normalizeInstant(orderCreatedAt, "order_created_at", false);
        sourceEventAt = normalizeInstant(sourceEventAt, "source_event_at", false);
        sourceUpdatedAt = normalizeInstant(sourceUpdatedAt, "source_updated_at", true);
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
     * 规范化金额：解析为 {@link BigDecimal} 后固定 2 位小数。
     *
     * <p>与 {@code OdsPaymentPocRow.normalizeAmount} 采用同一纪律（拒绝负数、拒绝超过 2 位小数、
     * 拒绝超上限），但使用本类型的错误码前缀，便于从错误码直接定位是哪张表拒绝了数据。</p>
     */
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
     * 规范化来源时间。
     *
     * <p>接受两种输入：来源报文的 Unix <b>秒</b>（如 {@code 1796539403}），或已规范化过的
     * ISO-8601 UTC 文本（重试与读回时出现）。两者都收敛到 {@link Instant#toString()}，
     * 因此同一时刻只有一种字节表示，摘要可复现。</p>
     *
     * <p><b>为什么不用 Doris DATETIME</b>：JDBC 往返会按会话时区重新格式化，读回值与写入值
     * 可能不同，从而让 Content Digest 核验失败。VARCHAR 存 ISO-8601 UTC 文本是确定的。</p>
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

    /**
     * 可空编码：NULL 用 {@code -1} 长度前缀，非 NULL 仍用长度前缀 + UTF-8 字节。
     *
     * <p>必须与 {@link #NULLABLE_COLUMNS} 和 {@link #SCHEMA} 的可空声明保持一致；
     * 验证端与读取端都依赖同一口径重算摘要。</p>
     */
    @Override
    public byte[] canonicalBytes() {
        // 注意：必须用 Arrays.asList —— List.of 会拒绝 null 元素并抛 NPE，
        // 而可空列恰恰需要把 null 传进编码器。
        return ClaimRowCanonicalizer.canonicalBytesNullable(java.util.Arrays.asList(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                callbackType, orderId, sourceAppId, poiCode, poiName,
                rawStatus, rawPayType,
                totalAmountYuan, originalAmountYuan, shippingFeeYuan,
                cent(onlinePaymentCent), cent(poiReceiveCent),
                cent(logisticsFeeCent), cent(platformServiceFeeCent),
                Integer.toString(itemCount),
                orderCreatedAt, sourceEventAt, sourceUpdatedAt,
                inputRef, inputVersion, inputContentType, rawPayloadSha256));
    }

    @Override
    public String contentDigest() {
        return ClaimRowCanonicalizer.sha256Hex(canonicalBytes());
    }

    private static String cent(Long value) {
        return value == null ? null : Long.toString(value);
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

    /** 可空文本：允许 null，但拒绝空串——空串是「存在但为空」，与 NULL 语义不同。 */
    private static void requireNullableText(String value, String field, int maxLength) {
        if (value == null) {
            return;
        }
        if (value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }

    /** 分值为非负整数；null 表示来源未提供。 */
    private static void requireCent(Long value, String field) {
        if (value != null && value < 0) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }
}
