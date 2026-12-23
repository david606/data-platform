package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 美团外卖订单的 DWD 物理行契约（{@code dwd_meituan_order}）。
 *
 * <p><b>一条 DWD 记录代表什么</b>：<b>一个美团订单号（{@code order_id}）在当前观测点的最新已知状态</b>。
 * 美团同一订单会因多次状态回调产生多条 ODS 记录；DWD 按 {@code order_id} 收敛为一行，
 * 保留「最近一次来源事件」的时间与摘要，而不是把每次回调都当成一笔新订单。</p>
 *
 * <p><b>与 ODS 的关系</b>：DWD 由 ODS 派生，不引入 ODS 之外的任何字段。
 * 每个 DWD 行通过 {@link #sourceTaskId()} / {@link #sourceAttemptId()} 指向生成它的
 * 那一条 ODS 物理行（Claim 四元组中的两个字段），因此可双向追溯。</p>
 *
 * <p><b>状态字段的纪律（重要）</b>：</p>
 * <ul>
 *   <li>{@code raw_status} 保存美团 {@code status} 原文，逐字保留；</li>
 *   <li>{@code order_status} 是<b>标准化状态</b>，但美团 {@code status=2} 的语义在
 *       {@code DE-EXAMPLE-P1-specification.md} §7.3 中被标记为 <b>{@code CONFLICT}</b>
 *       （与官方 441 文字冲突），因此该值被映射为 <b>{@code UNVERIFIED}</b> 而不是猜测；
 *   </li>
 *   <li>{@code status_mapping_evidence} 记录该标准化结论的证据等级，
 *       取值 {@code CONFLICT} / {@code VERIFIED_OFFICIAL} / {@code UNKNOWN}。</li>
 * </ul>
 *
 * <p><b>金额单位</b>：{@code *_yuan} 是元（DECIMAL 18,2），{@code *_cent} 是分（BIGINT）。
 * 两者是同一笔金额的不同表示，<b>不得相加、不得相互换算后覆盖</b>。</p>
 *
 * <p><b>NULL 纪律</b>：来源未提供的字段保持 {@code null}，不填 0、不填空串。
 * 特别是 {@code online_payment_cent} 等 4 个分值字段：NULL 表示「来源未提供」，
 * 与「来源给了 0」在业务上完全不同。</p>
 *
 * <p><b>刻意不设的字段</b>：不设 {@code payment_transaction_id}（美团订单报文无此字段，
 * 伪造或拿 {@code order_id} 顶替都是错的）；不设任何退款关联列（退款属独立数据集）。</p>
 */
public record DwdMeituanOrderRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String orderId,
        String sourceAppId,
        String poiCode,
        String poiName,
        String rawStatus,
        String orderStatus,
        String statusMappingEvidence,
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
        String sourceTaskId,
        String sourceAttemptId,
        String sourceRawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "dwd-meituan-order";
    public static final String STORAGE_PROFILE_ID = "doris-example-dwd-meituan-order-v1";
    public static final String OUTPUT_TYPE = "DWD_MEITUAN_ORDER_V1";
    public static final String TABLE_NAME = "dwd_meituan_order";

    /** 允许为真正 NULL 的业务列。与 ODS 保持同一集合。 */
    public static final Set<String> NULLABLE_COLUMNS = Set.of(
            "poi_name",
            "online_payment_cent",
            "poi_receive_cent",
            "logistics_fee_cent",
            "platform_service_fee_cent",
            "source_updated_at");

    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999999999.99");
    private static final int MAX_SCALE = 2;
    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern EPOCH_OR_INSTANT = Pattern.compile("[0-9]{1,12}");
    private static final String ERROR_PREFIX = "DWD_MEITUAN_ORDER";

    /**
     * 输出类型声明。列顺序即规范化字节的字段顺序，必须与
     * {@code deploy/compose/doris/dwd_meituan_order.sql} 的物理表定义逐列一致。
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "dwd_meituan_order/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_app_id|VARCHAR(64)|NOT_NULL|VALUE",
                    "poi_code|VARCHAR(64)|NOT_NULL|VALUE",
                    "poi_name|VARCHAR(256)|NULL|VALUE",
                    "raw_status|VARCHAR(16)|NOT_NULL|VALUE",
                    "order_status|VARCHAR(32)|NOT_NULL|VALUE",
                    "status_mapping_evidence|VARCHAR(32)|NOT_NULL|VALUE",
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
                    "source_task_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_attempt_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("order_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_app_id", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("poi_code", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("poi_name", "VARCHAR(256)", false, true),
                    new ClaimOutputSchema.Column("raw_status", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("order_status", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("status_mapping_evidence", "VARCHAR(32)", false, false),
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
                    new ClaimOutputSchema.Column("source_task_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_attempt_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public DwdMeituanOrderRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(orderId, "order_id", SCHEMA.maxCharacterLength("order_id"));
        requireText(sourceAppId, "source_app_id", SCHEMA.maxCharacterLength("source_app_id"));
        requireText(poiCode, "poi_code", SCHEMA.maxCharacterLength("poi_code"));
        requireNullableText(poiName, "poi_name", SCHEMA.maxCharacterLength("poi_name"));
        requireText(rawStatus, "raw_status", SCHEMA.maxCharacterLength("raw_status"));
        requireText(orderStatus, "order_status", SCHEMA.maxCharacterLength("order_status"));
        requireText(statusMappingEvidence, "status_mapping_evidence",
                SCHEMA.maxCharacterLength("status_mapping_evidence"));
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
        requireText(sourceTaskId, "source_task_id", SCHEMA.maxCharacterLength("source_task_id"));
        requireText(sourceAttemptId, "source_attempt_id", SCHEMA.maxCharacterLength("source_attempt_id"));
        if (sourceRawPayloadSha256 == null || !sourceRawPayloadSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_SOURCE_DIGEST_INVALID");
        }
    }

    public static String schemaDigest() {
        return SCHEMA.schemaDigest();
    }

    /** 规范化金额：拒绝负数、超过 2 位小数、超上限；固定 2 位小数输出。 */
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
            // 拒绝超过 2 位小数，而不是静默四舍五入：金额精度变化会改变业务事实。
            throw new IllegalArgumentException(ERROR_PREFIX + "_AMOUNT_SCALE_EXCEEDED:" + column);
        }
        return value.setScale(MAX_SCALE, RoundingMode.UNNECESSARY).toPlainString();
    }

    /** 时间规范化：Unix 秒或 ISO-8601 → ISO-8601 UTC 文本。 */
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
        // 可空列必须用 Arrays.asList：List.of 会拒绝 null 元素。
        return ClaimRowCanonicalizer.canonicalBytesNullable(Arrays.asList(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                orderId, sourceAppId, poiCode, poiName,
                rawStatus, orderStatus, statusMappingEvidence, rawPayType,
                totalAmountYuan, originalAmountYuan, shippingFeeYuan,
                cent(onlinePaymentCent), cent(poiReceiveCent),
                cent(logisticsFeeCent), cent(platformServiceFeeCent),
                Integer.toString(itemCount),
                orderCreatedAt, sourceEventAt, sourceUpdatedAt,
                sourceTaskId, sourceAttemptId, sourceRawPayloadSha256));
    }

    public String contentDigest() {
        return ClaimRowCanonicalizer.sha256Hex(canonicalBytes());
    }

    private static String cent(Long value) {
        return value == null ? null : Long.toString(value);
    }

    private static void requireIdentity(String value, String field) {
        if (value == null || !SAFE_IDENTITY.matcher(value).matches()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_IDENTITY_INVALID:" + field);
        }
    }

    private static void requireText(String value, String column, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TEXT_REQUIRED:" + column);
        }
        if (value.length() > maxLength) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TEXT_TOO_LONG:" + column);
        }
    }

    private static void requireNullableText(String value, String column, int maxLength) {
        if (value == null) {
            return;
        }
        if (value.isBlank()) {
            // 空串不冒充 NULL：来源给了空值说明数据有问题，拒绝而不是静默当作缺失。
            throw new IllegalArgumentException(ERROR_PREFIX + "_TEXT_BLANK:" + column);
        }
        if (value.length() > maxLength) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TEXT_TOO_LONG:" + column);
        }
    }

    private static void requireCent(Long value, String column) {
        if (value != null && value < 0) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CENT_NEGATIVE:" + column);
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DwdMeituanOrderRow row
                && Arrays.equals(canonicalBytes(), row.canonicalBytes());
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(canonicalBytes());
    }

    @Override
    public String toString() {
        return "DwdMeituanOrderRow[orderId=" + orderId + ", rawStatus=" + rawStatus
                + ", orderStatus=" + orderStatus + "]";
    }
}
