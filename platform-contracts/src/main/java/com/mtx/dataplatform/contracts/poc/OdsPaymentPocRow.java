package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * ODS 支付观察（Payment Observation）POC 的物理行契约。
 *
 * <p><b>业务定位（重要）：本契约记录「支付观察」，不是「支付流水」。</b>
 * 依据 {@code docs/integration/meituan-waimai-ingestion.md} 与
 * {@code docs/investigation/production-evidence/08-payment-business-rules.md}：美团外卖订单报文
 * 没有支付交易号，{@code payType} 只表示「货到付款 / 在线支付」，不是支付渠道也不是交易流水号。
 * 因此平台只记录来源报文中的支付观察事实，不得据此制造独立支付流水，也不得把订单总价
 * 当作已核实的支付金额。</p>
 *
 * <p>字段设计说明：</p>
 * <ul>
 *   <li>{@code order_id}：来源订单标识，用于把支付观察关联回订单。</li>
 *   <li>{@code pay_type}：来源支付方式标记（例如 {@code CASH_ON_DELIVERY} / {@code ONLINE}），
 *       只表达来源语义，不推断支付成功。</li>
 *   <li>{@code amount} / {@code currency}：<b>来源报文中的支付观察金额</b>，不是已对账的实收金额。
 *       金额以字符串规范化保存（固定 2 位小数、去掉多余零），避免浮点误差改变摘要。</li>
 *   <li>{@code input_ref} / {@code input_version} / {@code input_content_type} /
 *       {@code raw_payload_sha256}：输入证据链，允许从原始报文回溯。</li>
 * </ul>
 *
 * <p>隔离性：本契约使用独立 datasetId、独立物理表 {@code ods_payment_poc} 与独立 Storage Profile，
 * 不修改 ODS Order 的契约、Digest、Publication 或 Pointer。</p>
 */
public record OdsPaymentPocRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String orderId,
        String payType,
        String amount,
        String currency,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-payment-poc";
    public static final String STORAGE_PROFILE_ID = "doris-ods-payment-poc-v1";
    public static final String OUTPUT_TYPE = "ODS_PAYMENT_OBSERVATION_POC_V1";

    /** 金额上限（含 2 位小数），用于拒绝明显异常或溢出的输入。 */
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999999999.99");
    /** 允许的货币代码：ISO-4217 三位大写字母；首期只实际使用 CNY。 */
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    /** 支付方式标记：大写字母/数字/下划线，最长 32；来源映射由 Executor 负责。 */
    private static final Pattern PAY_TYPE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    /**
     * 输出类型声明。
     *
     * <p>Claim 四元组为 Doris UNIQUE KEY，业务列为 VALUE；列顺序即规范化字节的字段顺序。
     * 类型必须与 {@code deploy/compose/doris/ods_payment_poc.sql} 的物理表定义一致。</p>
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            "ods_payment_poc",
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_payment_poc/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "pay_type|VARCHAR(32)|NOT_NULL|VALUE",
                    "amount|DECIMAL(18,2)|NOT_NULL|VALUE",
                    "currency|CHAR(3)|NOT_NULL|VALUE",
                    "input_ref|VARCHAR(512)|NOT_NULL|VALUE",
                    "input_version|VARCHAR(256)|NOT_NULL|VALUE",
                    "input_content_type|VARCHAR(128)|NOT_NULL|VALUE",
                    "raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("order_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("pay_type", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("amount", "DECIMAL(18,2)", false, false),
                    new ClaimOutputSchema.Column("currency", "CHAR(3)", false, false),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public OdsPaymentPocRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException("ODS_PAYMENT_CLAIM_IDENTITY_INVALID");
        }
        requireText(orderId, "orderId", SCHEMA.maxCharacterLength("order_id"));
        if (payType == null || !PAY_TYPE.matcher(payType).matches()) {
            throw new IllegalArgumentException("ODS_PAYMENT_PAY_TYPE_INVALID");
        }
        amount = normalizeAmount(amount);
        if (currency == null || !CURRENCY.matcher(currency).matches()) {
            throw new IllegalArgumentException("ODS_PAYMENT_CURRENCY_INVALID");
        }
        requireText(inputRef, "inputRef", SCHEMA.maxCharacterLength("input_ref"));
        requireText(inputVersion, "inputVersion", SCHEMA.maxCharacterLength("input_version"));
        requireText(inputContentType, "inputContentType", SCHEMA.maxCharacterLength("input_content_type"));
        if (rawPayloadSha256 == null || !rawPayloadSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("ODS_PAYMENT_RAW_PAYLOAD_DIGEST_INVALID");
        }
    }

    public static String schemaDigest() {
        return SCHEMA.schemaDigest();
    }

    /**
     * 规范化金额：解析为 {@link BigDecimal} 后固定 2 位小数。
     *
     * <p>这样 {@code "12.5"}、{@code "12.50"} 与 {@code "12.500"} 会得到同一摘要，
     * 避免同一笔观察因报文格式差异被判定为「内容冲突」。</p>
     */
    public static String normalizeAmount(String rawAmount) {
        if (rawAmount == null || rawAmount.isBlank()) {
            throw new IllegalArgumentException("ODS_PAYMENT_AMOUNT_REQUIRED");
        }
        final BigDecimal value;
        try {
            value = new BigDecimal(rawAmount.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("ODS_PAYMENT_AMOUNT_INVALID", exception);
        }
        if (value.signum() < 0) {
            throw new IllegalArgumentException("ODS_PAYMENT_AMOUNT_NEGATIVE");
        }
        if (value.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("ODS_PAYMENT_AMOUNT_TOO_LARGE");
        }
        if (value.stripTrailingZeros().scale() > 2) {
            // 拒绝超过 2 位小数，而不是静默四舍五入：金额精度变化会改变业务事实。
            throw new IllegalArgumentException("ODS_PAYMENT_AMOUNT_SCALE_EXCEEDED");
        }
        return value.setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString();
    }

    @Override
    public byte[] canonicalBytes() {
        return ClaimRowCanonicalizer.canonicalBytes(List.of(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                orderId, payType, amount, currency,
                inputRef, inputVersion, inputContentType, rawPayloadSha256));
    }

    @Override
    public String contentDigest() {
        return ClaimRowCanonicalizer.sha256Hex(canonicalBytes());
    }

    private static void requireIdentity(String value, String field) {
        if (value == null || !SAFE_IDENTITY.matcher(value).matches()) {
            throw new IllegalArgumentException("ODS_PAYMENT_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }

    private static void requireText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field);
        if (value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException("ODS_PAYMENT_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }
}
