package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 美团订单按日状态汇总的 DWS 物理行契约（{@code dws_meituan_order_status_daily}）。
 *
 * <p><b>一条 DWS 记录代表什么</b>：<b>一个业务统计日（{@code stat_date}）的订单汇总</b>，
 * 即「这一天有多少个订单，其中各状态分别多少，其中多少个状态语义已确认」。
 * 它不是订单事实，也不代表任何单笔订单：订单事实在 {@code dwd_meituan_order}，
 * 本表只保留按日聚合后的计数。</p>
 *
 * <p><b>业务粒度与物理身份必须分开理解（最易误解的一处）</b>：</p>
 * <ul>
 *   <li><b>业务粒度</b>：一行 = 一个统计日（{@code stat_date}，Asia/Shanghai 业务日）。</li>
 *   <li><b>物理身份</b>：Claim 四元组 {@code (task_id, attempt_id, fencing_token, claim_generation)}。</li>
 * </ul>
 * <p>{@code stat_date} 只是 VALUE 列而非物理键。这不是设计疏忽，而是平台约束的直接后果：
 * {@code ClaimOutputTypeWriter} 明确「{@code insert()} 只做精确插入，不实现存在则更新」，
 * 幂等判定按 Claim 四元组。因此<b>同一 {@code stat_date} 可因重跑存在多行</b>。</p>
 *
 * <p><b>当前不存在可靠的跨独立运行结果排序依据（必须显式说明）</b>：
 * {@code claim_generation} 只在同一个 work_item 内递增，<b>不能跨 work_item 比较新旧</b>
 * （两次独立运行可能都是 1）；{@code task_id} 是随机 UUID，<b>不代表执行时间顺序</b>。
 * 因此「最大 {@code claim_generation}，再取最大 {@code task_id}」<b>不是有效的新旧判定规则</b>，
 * 也不得把任意一行描述为「最新有效结果」。受治理查询只消费当前 Published Pointer 指向的
 * {@code dataset_version} 中的单个 Manifest 成员，<b>不返回多行，也不做多行去重</b>。
 * 直读物理表的消费方须自行记录读取时刻的 {@code dataset_version} 与 Pointer revision；
 * 不同 {@code aggregate_rule_version} 之间不得比较。</p>
 *
 * <p><b>为什么是宽表（状态透视成列）而不是长表（一状态一行）</b>：
 * {@code ClaimOutputContentParser} 强制「一次 Claim 恰好一行」。宽表把「一天的完整汇总」
 * 压成一次原子 Claim，避免 5 个状态各一个任务导致部分成功、口径残缺。
 * 代价是状态枚举固化为列：新增状态值需新建 {@code datasetId}（Contract Digest 不可原地升级）。
 * 该代价可控，因为状态枚举由 {@link MeituanOrderStatusMapping} 代码封闭定义。</p>
 *
 * <p><b>{@code dwd_row_count} 绝不是订单数（必须写在每个消费方看得见的地方）</b>：
 * 同一 ODS 行可能被多次 Claim 重复转换，因此 {@code dwd_row_count} 通常大于
 * {@code order_count_total}。保留它是为了让「重复」<b>可见而非被掩盖</b>，
 * 二者差值即重复规模。</p>
 *
 * <p><b>{@code UNVERIFIED} 的准确含义</b>：美团 {@code status=2} 与官方 441 文字冲突、
 * 业务语义未确认。<b>绝不等于「待接单」</b>。下游必须结合
 * {@code order_count_business_usable} 判断能否用于业务决策。</p>
 *
 * <p><b>无空值列（关键设计决定）</b>：零贡献行直接失败、不产出 DWS 行，
 * 因此不存在「无观测时间」的行，{@code latest_source_event_at} 恒有值。
 * 这<b>消除了唯一的可空列</b>，使写入端可走严格的 {@code parseSingleRow}（而非可空入口）、
 * Row 可用 {@code canonicalBytes}（而非 {@code canonicalBytesNullable}）、
 * Reader/Verifier 无需 {@code getObject(..., String.class)}。
 * 代码量与失败面同时减少。</p>
 *
 * <p><b>刻意不设的字段</b>：无任何金额列（金额语义未经业务确认）、无门店维度
 * （{@code poi_code → poi_name} 不成立）、无商品维度、无支付/退款关联。
 * 统计范围仅为 DWD 已覆盖的订单，<b>不等于全量订单</b>。</p>
 */
public record DwsMeituanOrderStatusDailyRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String statDate,
        String aggregateRuleVersion,
        long dwdRowCount,
        long orderCountTotal,
        long orderCountAccepted,
        long orderCountCompleted,
        long orderCountCancelled,
        long orderCountUnverified,
        long orderCountUnknown,
        long orderCountBusinessUsable,
        long orderCountNotBusinessUsable,
        String latestSourceEventAt,
        String sourceEvidenceDigest
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "dws-meituan-order-status-daily";
    public static final String STORAGE_PROFILE_ID = "doris-example-dws-meituan-order-status-daily-v1";
    public static final String OUTPUT_TYPE = "DWS_MEITUAN_ORDER_STATUS_DAILY_V1";
    public static final String TABLE_NAME = "dws_meituan_order_status_daily";

    /**
     * 汇总规则版本，含业务时区。
     *
     * <p>时区是「随规则版本恒定的元数据」，因此编码进版本号而不是新增一个永不独立变化的列。
     * 去重键、状态分桶、日期派生方式或<b>时区</b>变化时必须提升本常量。</p>
     */
    public static final String AGGREGATE_RULE_VERSION = "meituan-order-dws-daily/v1+Asia/Shanghai";

    /** 业务统计日时区。中国外卖业务按中国自然日切日，不按 UTC。 */
    public static final java.time.ZoneId BUSINESS_ZONE = java.time.ZoneId.of("Asia/Shanghai");

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern STAT_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern ISO_INSTANT_UTC = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z");
    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");
    private static final String ERROR_PREFIX = "DWS_MEITUAN_ORDER_STATUS_DAILY";

    /**
     * 输出类型声明。列顺序即规范化字节的字段顺序，必须与
     * {@code deploy/compose/doris/dws_meituan_order_status_daily.sql} 的物理表定义逐列一致。
     *
     * <p>17 列全部 {@code NOT_NULL}：见类注释「无空值列」。</p>
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "dws_meituan_order_status_daily/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "stat_date|VARCHAR(10)|NOT_NULL|VALUE",
                    "aggregate_rule_version|VARCHAR(64)|NOT_NULL|VALUE",
                    "dwd_row_count|BIGINT|NOT_NULL|VALUE",
                    "order_count_total|BIGINT|NOT_NULL|VALUE",
                    "order_count_accepted|BIGINT|NOT_NULL|VALUE",
                    "order_count_completed|BIGINT|NOT_NULL|VALUE",
                    "order_count_cancelled|BIGINT|NOT_NULL|VALUE",
                    "order_count_unverified|BIGINT|NOT_NULL|VALUE",
                    "order_count_unknown|BIGINT|NOT_NULL|VALUE",
                    "order_count_business_usable|BIGINT|NOT_NULL|VALUE",
                    "order_count_not_business_usable|BIGINT|NOT_NULL|VALUE",
                    "latest_source_event_at|VARCHAR(32)|NOT_NULL|VALUE",
                    "source_evidence_digest|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("stat_date", "VARCHAR(10)", false, false),
                    new ClaimOutputSchema.Column("aggregate_rule_version", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("dwd_row_count", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("order_count_total", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("order_count_accepted", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("order_count_completed", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("order_count_cancelled", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("order_count_unverified", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("order_count_unknown", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("order_count_business_usable", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("order_count_not_business_usable", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("latest_source_event_at", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("source_evidence_digest", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public DwsMeituanOrderStatusDailyRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireStatDate(statDate);
        requireText(aggregateRuleVersion, "aggregate_rule_version",
                SCHEMA.maxCharacterLength("aggregate_rule_version"));
        requireNonNegative(dwdRowCount, "dwd_row_count");
        requireNonNegative(orderCountTotal, "order_count_total");
        requireNonNegative(orderCountAccepted, "order_count_accepted");
        requireNonNegative(orderCountCompleted, "order_count_completed");
        requireNonNegative(orderCountCancelled, "order_count_cancelled");
        requireNonNegative(orderCountUnverified, "order_count_unverified");
        requireNonNegative(orderCountUnknown, "order_count_unknown");
        requireNonNegative(orderCountBusinessUsable, "order_count_business_usable");
        requireNonNegative(orderCountNotBusinessUsable, "order_count_not_business_usable");
        // latest_source_event_at 不允许为空：零贡献行直接失败，因此不存在无观测时间的行。
        if (latestSourceEventAt == null || !ISO_INSTANT_UTC.matcher(latestSourceEventAt).matches()) {
            // 格式断言同时保护「文本字典序等价时间序」这一前置条件（出现小数秒即失效）。
            throw new IllegalArgumentException(ERROR_PREFIX + "_LATEST_SOURCE_EVENT_AT_INVALID");
        }
        if (sourceEvidenceDigest == null || !SHA256_HEX.matcher(sourceEvidenceDigest).matches()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_SOURCE_EVIDENCE_DIGEST_INVALID");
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
                statDate, aggregateRuleVersion,
                Long.toString(dwdRowCount),
                Long.toString(orderCountTotal),
                Long.toString(orderCountAccepted),
                Long.toString(orderCountCompleted),
                Long.toString(orderCountCancelled),
                Long.toString(orderCountUnverified),
                Long.toString(orderCountUnknown),
                Long.toString(orderCountBusinessUsable),
                Long.toString(orderCountNotBusinessUsable),
                latestSourceEventAt, sourceEvidenceDigest));
    }

    public String contentDigest() {
        return ClaimRowCanonicalizer.sha256Hex(canonicalBytes());
    }

    /**
     * 恒等式校验（R8-a / R8-b）。
     *
     * <p>保留冗余列（状态桶 vs 业务可用性）的目的正是让这两条不变量<b>可断言</b>：
     * 若未来某状态变为 {@code VERIFIED_OFFICIAL} 但不在三桶内，R8-b 会立刻失败并暴露映射漂移；
     * 若删掉冗余列让消费方自己加总，同一漂移会静默算错。</p>
     *
     * @throws IllegalStateException 任一恒等式不成立
     */
    public void requireInvariants() {
        requireInvariants(orderCountTotal, orderCountAccepted, orderCountCompleted,
                orderCountCancelled, orderCountUnverified, orderCountUnknown,
                orderCountBusinessUsable, orderCountNotBusinessUsable);
    }

    /**
     * 不依赖行身份的恒等式校验。
     *
     * <p>供 Executor 在<b>构造行之前</b>校验聚合结果：此时 Claim 四元组尚未确定
     * （身份由 OutputTypeWriter 从 ClaimIdentity 注入），因此不能先造一行来校验。
     * 校验规则与 {@link #requireInvariants()} 完全同源，不存在两份口径。</p>
     *
     * @throws IllegalStateException 任一恒等式不成立
     */
    public static void requireInvariants(
            long orderCountTotal,
            long orderCountAccepted,
            long orderCountCompleted,
            long orderCountCancelled,
            long orderCountUnverified,
            long orderCountUnknown,
            long orderCountBusinessUsable,
            long orderCountNotBusinessUsable) {
        long bucketSum = orderCountAccepted + orderCountCompleted + orderCountCancelled
                + orderCountUnverified + orderCountUnknown;
        if (bucketSum != orderCountTotal) {
            throw new IllegalStateException(ERROR_PREFIX + "_STATUS_BUCKET_INVARIANT_VIOLATED");
        }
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
        return other instanceof DwsMeituanOrderStatusDailyRow row
                && java.util.Arrays.equals(canonicalBytes(), row.canonicalBytes());
    }

    @Override
    public int hashCode() {
        return java.util.Arrays.hashCode(canonicalBytes());
    }

    @Override
    public String toString() {
        return "DwsMeituanOrderStatusDailyRow[statDate=" + statDate
                + ", dwdRowCount=" + dwdRowCount
                + ", orderCountTotal=" + orderCountTotal
                + ", orderCountBusinessUsable=" + orderCountBusinessUsable + "]";
    }
}
