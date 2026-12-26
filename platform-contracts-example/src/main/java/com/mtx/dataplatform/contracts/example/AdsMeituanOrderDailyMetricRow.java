package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 美团订单日订单量 ADS 指标行契约（{@code ads_meituan_order_daily_metric}）。
 *
 * <p><b>一条 ADS 记录代表什么</b>：<b>一个业务统计日（{@code stat_date}）的一个对外可发布指标值</b>，
 * 即「这一天有多少订单，其中多少个状态语义已确认」。它<b>不是</b>新的统计口径，而是已批准
 * DWS 日订单统计口径的<b>对外发布副本</b>：数值全部来自
 * {@code dws_meituan_order_status_daily}，本层<b>不重新计算、不改写业务定义</b>。</p>
 *
 * <p><b>为什么必须显式携带来源证据（{@code source_*} 四列）</b>：ADS 行的数值不是本层算出来的，
 * 若只存数值，一旦上游 DWS 被重跑或口径提升，本行就变成<b>无法追溯的孤立断言</b>。
 * 因此本行固定记录来源数据集、来源汇总规则版本、来源证据摘要与来源行数，
 * 使「这个 ADS 数字来自哪几条 DWS 行」可在事后完整复核，而无需猜测。</p>
 *
 * <p><b>{@code source_dws_row_count} 的语义（易误解）</b>：它是<b>本次消费的已发布 DWS 行数</b>，
 * 而不是订单数，也不是 DWS 的 {@code dwd_row_count}。同一 {@code stat_date} 可能因重跑在已发布
 * Manifest 中存在多条 DWS 成员：只有它们的<b>业务值元组完全一致</b>时才会收敛为本行的
 * {@code 1} 个指标值，此时 {@code source_dws_row_count} 记录收敛前的行数（≥1），
 * 使「一致性收敛」这件事可见。业务值不一致时任务失败、不写行，<b>绝不挑选其中一条</b>。</p>
 *
 * <p><b>物理身份与业务粒度必须分开理解</b>：业务粒度是一行一个统计日；物理身份仍是 Claim 四元组
 * {@code (task_id, attempt_id, fencing_token, claim_generation)}。{@code stat_date} 只是 VALUE 列，
 * 因此同一 {@code stat_date} 可因重跑存在多行 —— 与 DWS 的既有约束完全一致，
 * 本层不引入新的跨运行排序机制，也不把任一行描述为「最新有效结果」。</p>
 *
 * <p><b>刻意不设的字段</b>：无任何金额、GMV、客单价等未确认业务指标（本任务明确禁止自行增加），
 * 无门店与商品维度，无退款与支付关联。指标范围仅为已发布 DWS 已覆盖的订单，<b>不等于全量订单</b>。</p>
 *
 * <p><b>无空值列</b>：没有可用输入时任务直接失败、不产出 ADS 行，因此全部 13 列恒有值。
 * 这使写入端可走严格解析入口，Reader/Verifier 也不需要可空读回。</p>
 */
public record AdsMeituanOrderDailyMetricRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String statDate,
        String metricRuleVersion,
        long orderCountTotal,
        long orderCountBusinessUsable,
        long orderCountNotBusinessUsable,
        long sourceDwsRowCount,
        String sourceDatasetId,
        String sourceAggregateRuleVersion,
        String sourceDwsEvidenceDigest
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ads-meituan-order-daily-metric";
    public static final String STORAGE_PROFILE_ID = "doris-example-ads-meituan-order-daily-metric-v1";
    public static final String OUTPUT_TYPE = "ADS_MEITUAN_ORDER_DAILY_METRIC_V1";
    public static final String TABLE_NAME = "ads_meituan_order_daily_metric";

    /**
     * 指标规则版本，含业务时区。
     *
     * <p>时区与指标口径一样是「随规则版本恒定的元数据」，因此编码进版本号而不是新增列。
     * 指标定义、取数层（DWS）口径、日期派生方式或<b>时区</b>变化时必须提升本常量。</p>
     */
    public static final String METRIC_RULE_VERSION = "meituan-order-ads-daily-metric/v1+Asia/Shanghai";

    /** 唯一允许的来源数据集：已批准的 DWS 日订单汇总。 */
    public static final String SOURCE_DATASET_ID = "dataset.example.dws-meituan-order-status-daily";

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern STAT_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");
    private static final String ERROR_PREFIX = "ADS_MEITUAN_ORDER_DAILY_METRIC";

    /**
     * 输出类型声明。列顺序即规范化字节的字段顺序，必须与
     * {@code deploy/compose/doris/ads_meituan_order_daily_metric.sql} 的物理表定义逐列一致。
     *
     * <p>13 列全部 {@code NOT_NULL}：见类注释「无空值列」。</p>
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ads_meituan_order_daily_metric/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "stat_date|VARCHAR(10)|NOT_NULL|VALUE",
                    "metric_rule_version|VARCHAR(64)|NOT_NULL|VALUE",
                    "order_count_total|BIGINT|NOT_NULL|VALUE",
                    "order_count_business_usable|BIGINT|NOT_NULL|VALUE",
                    "order_count_not_business_usable|BIGINT|NOT_NULL|VALUE",
                    "source_dws_row_count|BIGINT|NOT_NULL|VALUE",
                    "source_dataset_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_aggregate_rule_version|VARCHAR(64)|NOT_NULL|VALUE",
                    "source_dws_evidence_digest|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("stat_date", "VARCHAR(10)", false, false),
                    new ClaimOutputSchema.Column("metric_rule_version", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("order_count_total", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("order_count_business_usable", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("order_count_not_business_usable", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("source_dws_row_count", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("source_dataset_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_aggregate_rule_version", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("source_dws_evidence_digest", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public AdsMeituanOrderDailyMetricRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireStatDate(statDate);
        requireText(metricRuleVersion, "metric_rule_version",
                SCHEMA.maxCharacterLength("metric_rule_version"));
        requireNonNegative(orderCountTotal, "order_count_total");
        requireNonNegative(orderCountBusinessUsable, "order_count_business_usable");
        requireNonNegative(orderCountNotBusinessUsable, "order_count_not_business_usable");
        // 没有可用输入时任务直接失败、不产出行，因此来源行数恒为正数。
        if (sourceDwsRowCount < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_SOURCE_DWS_ROW_COUNT_INVALID");
        }
        requireText(sourceDatasetId, "source_dataset_id",
                SCHEMA.maxCharacterLength("source_dataset_id"));
        requireText(sourceAggregateRuleVersion, "source_aggregate_rule_version",
                SCHEMA.maxCharacterLength("source_aggregate_rule_version"));
        if (sourceDwsEvidenceDigest == null || !SHA256_HEX.matcher(sourceDwsEvidenceDigest).matches()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_SOURCE_DWS_EVIDENCE_DIGEST_INVALID");
        }
    }

    public static String schemaDigest() {
        return SCHEMA.schemaDigest();
    }

    @Override
    public byte[] canonicalBytes() {
        // 本类型零可空列，因此使用严格编码入口：任何 null 都会立刻失败，而不是被编码成 NULL。
        return ClaimRowCanonicalizer.canonicalBytes(List.of(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                statDate, metricRuleVersion,
                Long.toString(orderCountTotal),
                Long.toString(orderCountBusinessUsable),
                Long.toString(orderCountNotBusinessUsable),
                Long.toString(sourceDwsRowCount),
                sourceDatasetId, sourceAggregateRuleVersion, sourceDwsEvidenceDigest));
    }

    public String contentDigest() {
        return ClaimRowCanonicalizer.sha256Hex(canonicalBytes());
    }

    /**
     * 恒等式校验：继承 DWS 已批准的可用性口径，<b>不重新定义</b>。
     *
     * <p>保留两个冗余计数列的目的正是让这条不变量可断言：若未来某个状态桶的可用性判定发生漂移，
     * 这里会立刻失败并暴露漂移；若删掉冗余列让消费方自己加总，同一漂移会静默算错。</p>
     *
     * @throws IllegalStateException 恒等式不成立
     */
    public void requireInvariants() {
        requireInvariants(orderCountTotal, orderCountBusinessUsable, orderCountNotBusinessUsable);
    }

    /**
     * 不依赖行身份的恒等式校验。
     *
     * <p>供 Executor 在<b>构造行之前</b>校验：此时 Claim 四元组尚未确定（身份由
     * OutputTypeWriter 从 ClaimIdentity 注入），因此不能先造一行来校验。
     * 校验规则与 {@link #requireInvariants()} 完全同源，不存在两份口径。</p>
     *
     * @throws IllegalStateException 恒等式不成立
     */
    public static void requireInvariants(
            long orderCountTotal,
            long orderCountBusinessUsable,
            long orderCountNotBusinessUsable) {
        if (orderCountBusinessUsable + orderCountNotBusinessUsable != orderCountTotal) {
            throw new IllegalStateException(ERROR_PREFIX + "_BUSINESS_USABLE_INVARIANT_VIOLATED");
        }
    }

    private static void requireStatDate(String value) {
        if (value == null || !STAT_DATE.matcher(value).matches()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_STAT_DATE_INVALID");
        }
        // 严格日历校验：2026-02-30 这类「格式合法但不存在」的日期必须拒绝。
        try {
            java.time.LocalDate.parse(value);
        } catch (java.time.format.DateTimeParseException exception) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_STAT_DATE_INVALID", exception);
        }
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

    private static void requireNonNegative(long value, String column) {
        if (value < 0) {
            // 负计数无业务含义，且会让恒等式失去意义。
            throw new IllegalArgumentException(ERROR_PREFIX + "_COUNT_NEGATIVE:" + column);
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof AdsMeituanOrderDailyMetricRow row
                && java.util.Arrays.equals(canonicalBytes(), row.canonicalBytes());
    }

    @Override
    public int hashCode() {
        return java.util.Arrays.hashCode(canonicalBytes());
    }

    @Override
    public String toString() {
        return "AdsMeituanOrderDailyMetricRow[statDate=" + statDate
                + ", orderCountTotal=" + orderCountTotal
                + ", orderCountBusinessUsable=" + orderCountBusinessUsable
                + ", sourceDwsRowCount=" + sourceDwsRowCount + "]";
    }
}
