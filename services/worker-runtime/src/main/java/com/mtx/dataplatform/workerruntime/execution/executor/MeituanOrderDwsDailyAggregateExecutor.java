package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.workerruntime.execution.dws.DwdOrderDailyAggregateSource;
import com.mtx.dataplatform.workerruntime.execution.dws.PublishedDwdOrderDailySource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * 订单每日汇总 Executor：已发布 DWD → DWS。
 *
 * <p><b>输入</b>：{@code dws-window://{statDate}} 物化出的窗口描述 JSON
 * （由 {@code DwsWindowInputResolver} 校验摘要后提供），恰好一条。</p>
 *
 * <p><b>输出</b>：{@code DWS_MEITUAN_ORDER_STATUS_DAILY_V1}，<b>恰好一行</b>（宽表：一行 = 一个统计日）。</p>
 *
 * <p><b>职责边界（严格遵守）</b>：</p>
 * <p>✅ 允许：校验 {@code statDate} 格式与合法性、解析窗口 JSON（恰好 2 字段）、
 * 调用 {@link PublishedDwdOrderDailySource}、校验 R8-a / R8-b 恒等式、序列化输出、
 * 输入非法时返回 {@code failed}。</p>
 * <p>❌ 禁止：注入 {@code DataSource} / {@code Connection} / {@code JdbcTemplate}、拼接 SQL、
 * 写物理表、推进发布状态、接触 Claim 凭证、感知 {@code task_id} 等身份字段。
 * 身份由 {@code DwsMeituanOrderStatusDailyOutputTypeWriter.parse} 从 {@code ClaimIdentity} 注入，
 * 与 DWD 完全一致。</p>
 *
 * <p><b>输入只能是「已发布」DWD（本次改造的边界）</b>：本类<b>只</b>依赖
 * {@link PublishedDwdOrderDailySource}。它不再持有任何可直接扫描 {@code dwd_meituan_order}
 * 整表的组件 —— 曾用过的裸表扫描读法已从代码中移除，因此不存在「可被正常执行路径绕过的
 * 未发布输入通道」。读取边界（Manifest 成员、摘要核验、一致性收敛）全部在被依赖的领域服务内。</p>
 *
 * <p><b>业务规则放在这里而不是平台解析器里</b>：{@code aggregate_rule_version}（含时区）、
 * 状态分桶、去重口径全部由本类与领域服务承担；通用 Worker 只按 scheme 选解析器。
 * 这是「DWS 业务逻辑不侵入平台代码」的落地方式。</p>
 *
 * <p>聚合读数服务只在 {@code platform.doris.enabled=true} 时注册。本 Executor 使用与
 * {@code DorisWorkerOutputConfiguration} 相同的开关，Doris 关闭时不装配。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.meituan-dws-daily",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class MeituanOrderDwsDailyAggregateExecutor implements WorkerExecutor {

    /** 任务类型：与路由配置中的 {@code task-type} 必须逐字相等。 */
    public static final String TASK_TYPE = "MEITUAN_ORDER_DWS_DAILY_AGGREGATE";

    private static final String FAILURE_CATEGORY = "TRANSFORM_VALIDATION";

    /** 窗口描述 JSON 必须恰好这两个字段，顺序由解析器固定。 */
    private static final String FIELD_WINDOW_TYPE = "windowType";
    private static final String FIELD_STAT_DATE = "statDate";

    private final ObjectMapper mapper;
    private final PublishedDwdOrderDailySource aggregateSource;

    public MeituanOrderDwsDailyAggregateExecutor(
            ObjectMapper mapper, PublishedDwdOrderDailySource aggregateSource) {
        this.mapper = mapper;
        this.aggregateSource = aggregateSource;
    }

    @Override
    public String taskType() {
        return TASK_TYPE;
    }

    @Override
    public WorkerExecutionResult execute(WorkerExecutionContext context) {
        if (!TASK_TYPE.equals(context.snapshot().taskType())) {
            throw new IllegalArgumentException("MEITUAN_DWS_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("MEITUAN_DWS_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (input.contentType() == null || !input.contentType().toLowerCase(Locale.ROOT)
                .startsWith("application/json")) {
            return invalid("MEITUAN_DWS_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }

        final JsonNode document;
        try {
            document = mapper.readTree(input.content());
        } catch (IOException exception) {
            return invalid("MEITUAN_DWS_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("MEITUAN_DWS_INPUT_INVALID");
        }
        // 恰好 2 个字段：多字段说明窗口描述被扩展而解析器未同步，宁可失败也不猜测。
        if (document.size() != 2) {
            return invalid("MEITUAN_DWS_WINDOW_SCHEMA_INVALID");
        }
        JsonNode windowType = document.get(FIELD_WINDOW_TYPE);
        if (windowType == null || !windowType.isTextual()
                || !com.mtx.dataplatform.contracts.window.DwsWindowReference.WINDOW_TYPE_STAT_DATE
                        .equals(windowType.textValue())) {
            return invalid("MEITUAN_DWS_WINDOW_TYPE_UNSUPPORTED");
        }
        JsonNode statDateNode = document.get(FIELD_STAT_DATE);
        if (statDateNode == null || !statDateNode.isTextual()) {
            return invalid("MEITUAN_DWS_STAT_DATE_REQUIRED");
        }
        final String statDate = statDateNode.textValue();

        // 统计日必须合法：非法输入返回 failed 而不是抛异常（Executor 契约要求）。
        final DwdOrderDailyAggregateSource.Window window;
        try {
            window = DwdOrderDailyAggregateSource.windowOf(statDate);
        } catch (IllegalArgumentException exception) {
            return invalid("MEITUAN_DWS_STAT_DATE_INVALID");
        }

        final java.util.Optional<DwdOrderDailyAggregateSource.DailyAggregate> aggregated;
        try {
            aggregated = aggregateSource.aggregate(statDate);
        } catch (PublishedDwdOrderDailySource.DwdPublishedInputException exception) {
            // 已发布输入不可用（控制面、成员缺失、摘要不符、locator 非法）：
            // 与「该日无数据」必须用不同错误码区分，且一律失败关闭。
            return invalid(safeCode(exception.getMessage()));
        } catch (PublishedDwdOrderDailySource.InconsistentDwdInputException exception) {
            // 同一订单同一来源时刻的已发布观测互相矛盾：不挑选其中一条。
            return invalid(safeCode(exception.getMessage()));
        } catch (IllegalArgumentException exception) {
            // 时间格式断言失败：字典序前提不成立，必须失败关闭而不是静默参与排序。
            return invalid(safeCode(exception.getMessage()));
        }

        if (aggregated.isEmpty()) {
            // 零贡献行 → 任务失败，不产出 DWS 行。
            // 平台无法区分「该日确实没有订单」与「DWD 尚未发布 / 日期传错」，
            // 产出一行 order_count_total=0 等于凭空断言一个业务事实。
            return invalid("MEITUAN_DWS_NO_PUBLISHED_DWD_ROWS_FOR_DATE");
        }
        DwdOrderDailyAggregateSource.DailyAggregate aggregate = aggregated.get();

        // 输出行只包含业务列（不含 Claim 四元组）：task_id / attempt_id / fencing_token /
        // claim_generation 由 DwsMeituanOrderStatusDailyOutputTypeWriter.parse() 从本次 Claim 的
        // ClaimIdentity 注入，Executor 不参与身份构造，避免写出与 Claim 不一致的物理身份。
        final DwsOutputRow row;
        try {
            row = new DwsOutputRow(
                    aggregate.statDate(),
                    DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                    // 所有数值必须是字符串：解析器只接受 textual 值。
                    Long.toString(aggregate.dwdRowCount()),
                    Long.toString(aggregate.orderCountTotal()),
                    Long.toString(aggregate.orderCountAccepted()),
                    Long.toString(aggregate.orderCountCompleted()),
                    Long.toString(aggregate.orderCountCancelled()),
                    Long.toString(aggregate.orderCountUnverified()),
                    Long.toString(aggregate.orderCountUnknown()),
                    Long.toString(aggregate.orderCountBusinessUsable()),
                    Long.toString(aggregate.orderCountNotBusinessUsable()),
                    aggregate.latestSourceEventAt(),
                    aggregate.sourceEvidenceDigest());
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        // 恒等式在序列化前校验：不成立即任务失败，不写行。
        try {
            DwsMeituanOrderStatusDailyRow.requireInvariants(
                    aggregate.orderCountTotal(),
                    aggregate.orderCountAccepted(),
                    aggregate.orderCountCompleted(),
                    aggregate.orderCountCancelled(),
                    aggregate.orderCountUnverified(),
                    aggregate.orderCountUnknown(),
                    aggregate.orderCountBusinessUsable(),
                    aggregate.orderCountNotBusinessUsable());
        } catch (IllegalStateException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        try {
            String output = mapper.writeValueAsString(new DwsOutput(
                    DwsMeituanOrderStatusDailyRow.OUTPUT_TYPE, List.of(row)));
            return WorkerExecutionResult.succeeded(output);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException("MEITUAN_DWS_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "MEITUAN_DWS_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private static WorkerExecutionResult invalid(String errorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, errorCode);
    }

    /** 输出正文：{@code {"output_type":"...","rows":[...]}}。 */
    private record DwsOutput(String output_type, List<DwsOutputRow> rows) {
    }

    /**
     * 输出正文中的业务行（不含 Claim 四元组）。
     *
     * <p><b>全部列都必须是 JSON 字符串</b>（含 9 个计数列）：{@code ClaimOutputContentParser}
     * 只接受 {@code isTextual()} 的值，非文本值会被判为字段缺失并抛
     * {@code _OUTPUT_ROW_FIELD_REQUIRED}。这是 E2-02-03 与 E3-01 已两次踩过的同类缺陷。</p>
     */
    private record DwsOutputRow(
            String stat_date,
            String aggregate_rule_version,
            String dwd_row_count,
            String order_count_total,
            String order_count_accepted,
            String order_count_completed,
            String order_count_cancelled,
            String order_count_unverified,
            String order_count_unknown,
            String order_count_business_usable,
            String order_count_not_business_usable,
            String latest_source_event_at,
            String source_evidence_digest
    ) {
    }
}
