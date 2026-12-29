package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import com.mtx.dataplatform.workerruntime.execution.ads.AdsPublishedDwsOrderDailySource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * 美团订单日订单量 ADS 指标 Executor：已发布 DWS → ADS。
 *
 * <p><b>输入</b>：复用既有 {@code dws-window://{statDate}} 机制物化出的窗口描述 JSON
 * （由 {@code DwsWindowInputResolver} 校验摘要后提供），恰好一条。这里刻意<b>不新增</b>
 * input scheme，也不修改通用 Worker Runner：ADS 与 DWS 使用同一种「一个统计日」输入形态。</p>
 *
 * <p><b>输出</b>：{@code ADS_MEITUAN_ORDER_DAILY_METRIC_V1}，<b>恰好一行</b>（一行 = 一个统计日的一个指标值）。</p>
 *
 * <p><b>职责边界（严格遵守）</b>：</p>
 * <p>✅ 允许：校验 {@code statDate} 格式与合法性、解析窗口 JSON（恰好 2 字段）、
 * 调用 {@link AdsPublishedDwsOrderDailySource} 读取<b>已发布</b> DWS 成员、
 * 校验继承自 DWS 的可用性恒等式、序列化输出、输入非法时返回 {@code failed}。</p>
 * <p>❌ 禁止：注入 {@code DataSource} / {@code Connection} / {@code JdbcTemplate}、拼接 SQL、
 * 直扫 DWS 整张物理表、重新计算订单数、写物理表、推进发布状态、感知 {@code task_id} 等身份字段。
 * 身份由 {@code AdsMeituanOrderDailyMetricOutputTypeWriter.parse} 从 {@code ClaimIdentity} 注入。</p>
 *
 * <p><b>失败关闭（关键语义）</b>：没有可用输入、输入不一致、或已发布证据不符时一律返回
 * {@code failed}，<b>不写 ADS 行</b>。绝不把「该日无数据」写成 {@code order_count_total=0} ——
 * 那是凭空断言一个业务事实。</p>
 *
 * <p>读数服务只在 {@code platform.doris.enabled=true} 时注册。本 Executor 使用与
 * {@code DorisWorkerOutputConfiguration} 相同的开关，Doris 关闭时不装配。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.meituan-ads-daily-metric",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class MeituanOrderAdsDailyMetricExecutor implements WorkerExecutor {

    /** 任务类型：与路由配置中的 {@code task-type} 必须逐字相等。 */
    public static final String TASK_TYPE = "MEITUAN_ORDER_ADS_DAILY_METRIC";

    private static final String FAILURE_CATEGORY = "TRANSFORM_VALIDATION";

    /** 窗口描述 JSON 必须恰好这两个字段，顺序由解析器固定。 */
    private static final String FIELD_WINDOW_TYPE = "windowType";
    private static final String FIELD_STAT_DATE = "statDate";

    private final ObjectMapper mapper;
    private final AdsPublishedDwsOrderDailySource source;

    public MeituanOrderAdsDailyMetricExecutor(
            ObjectMapper mapper, AdsPublishedDwsOrderDailySource source) {
        this.mapper = mapper;
        this.source = source;
    }

    @Override
    public String taskType() {
        return TASK_TYPE;
    }

    @Override
    public WorkerExecutionResult execute(WorkerExecutionContext context) {
        if (!TASK_TYPE.equals(context.snapshot().taskType())) {
            throw new IllegalArgumentException("MEITUAN_ADS_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("MEITUAN_ADS_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (input.contentType() == null || !input.contentType().toLowerCase(Locale.ROOT)
                .startsWith("application/json")) {
            return invalid("MEITUAN_ADS_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }

        final JsonNode document;
        try {
            document = mapper.readTree(input.content());
        } catch (IOException exception) {
            return invalid("MEITUAN_ADS_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("MEITUAN_ADS_INPUT_INVALID");
        }
        // 恰好 2 个字段：多字段说明窗口描述被扩展而解析器未同步，宁可失败也不猜测。
        if (document.size() != 2) {
            return invalid("MEITUAN_ADS_WINDOW_SCHEMA_INVALID");
        }
        JsonNode windowType = document.get(FIELD_WINDOW_TYPE);
        if (windowType == null || !windowType.isTextual()
                || !DwsWindowReference.WINDOW_TYPE_STAT_DATE.equals(windowType.textValue())) {
            return invalid("MEITUAN_ADS_WINDOW_TYPE_UNSUPPORTED");
        }
        JsonNode statDateNode = document.get(FIELD_STAT_DATE);
        if (statDateNode == null || !statDateNode.isTextual()) {
            return invalid("MEITUAN_ADS_STAT_DATE_REQUIRED");
        }
        final String statDate = statDateNode.textValue();

        // 统计日必须合法：非法输入返回 failed 而不是抛异常（Executor 契约要求）。
        try {
            DwsWindowReference.parse(DwsWindowReference.format(statDate));
        } catch (IllegalArgumentException exception) {
            return invalid("MEITUAN_ADS_STAT_DATE_INVALID");
        }

        final java.util.Optional<AdsPublishedDwsOrderDailySource.ConsistentDailyMetric> metric;
        try {
            metric = source.readDailyMetric(statDate);
        } catch (AdsPublishedDwsOrderDailySource.InconsistentDwsInputException exception) {
            // 业务值不一致：任务失败、不写 ADS 行、不猜测哪一条更新。
            return invalid("MEITUAN_ADS_DWS_INPUT_INCONSISTENT");
        } catch (AdsPublishedDwsOrderDailySource.DwsPublishedInputException exception) {
            // 已发布输入不可用（未发布、物理行缺失、摘要不符）：与「该日无数据」区分。
            return invalid(safeCode(exception.getMessage()));
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        if (metric.isEmpty()) {
            // 该统计日没有已发布的 DWS 行 → 任务失败，不产出 ADS 行。
            // 平台无法区分「该日确实没有订单」与「DWS 尚未发布 / 日期传错」，
            // 产出一行 order_count_total=0 等于凭空断言一个业务事实。
            return invalid("MEITUAN_ADS_NO_PUBLISHED_DWS_INPUT");
        }
        AdsPublishedDwsOrderDailySource.ConsistentDailyMetric value = metric.get();

        // 输出行只包含业务列（不含 Claim 四元组）：身份由 OutputTypeWriter 从本次 Claim 的
        // ClaimIdentity 注入，Executor 不参与身份构造。
        final AdsOutputRow row;
        try {
            row = new AdsOutputRow(
                    value.statDate(),
                    AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
                    // 所有数值必须是字符串：解析器只接受 textual 值。
                    Long.toString(value.orderCountTotal()),
                    Long.toString(value.orderCountBusinessUsable()),
                    Long.toString(value.orderCountNotBusinessUsable()),
                    Long.toString(value.sourceDwsRowCount()),
                    value.sourceDatasetId(),
                    value.sourceAggregateRuleVersion(),
                    value.sourceDwsEvidenceDigest());
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        // 恒等式在序列化前校验：不成立即任务失败，不写行。
        try {
            AdsMeituanOrderDailyMetricRow.requireInvariants(
                    value.orderCountTotal(),
                    value.orderCountBusinessUsable(),
                    value.orderCountNotBusinessUsable());
        } catch (IllegalStateException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        try {
            String output = mapper.writeValueAsString(new AdsOutput(
                    AdsMeituanOrderDailyMetricRow.OUTPUT_TYPE, List.of(row)));
            return WorkerExecutionResult.succeeded(output);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException("MEITUAN_ADS_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "MEITUAN_ADS_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private static WorkerExecutionResult invalid(String errorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, errorCode);
    }

    /** 输出正文：{@code {"output_type":"...","rows":[...]}}。 */
    private record AdsOutput(String output_type, List<AdsOutputRow> rows) {
    }

    /**
     * 输出正文中的业务行（不含 Claim 四元组）。
     *
     * <p><b>全部列都必须是 JSON 字符串</b>（含 4 个计数列）：{@code ClaimOutputContentParser}
     * 只接受 {@code isTextual()} 的值，非文本值会被判为字段缺失并抛
     * {@code _OUTPUT_ROW_FIELD_REQUIRED}。这是 E2-02-03 与 E3-01 已两次踩过的同类缺陷。</p>
     */
    private record AdsOutputRow(
            String stat_date,
            String metric_rule_version,
            String order_count_total,
            String order_count_business_usable,
            String order_count_not_business_usable,
            String source_dws_row_count,
            String source_dataset_id,
            String source_aggregate_rule_version,
            String source_dws_evidence_digest
    ) {
    }
}
