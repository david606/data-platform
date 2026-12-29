package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 独立的订单 DWS Dataset：{@code dataset.example.dws-meituan-order-status-daily}。
 *
 * <p><b>记录语义（必须准确理解）</b>：一条记录是<b>一个业务统计日（Asia/Shanghai）的订单汇总</b>。
 * 它不是订单事实，也不是「某笔订单的状态」：订单事实在 DWD，本数据集只提供按日聚合的计数。</p>
 *
 * <p><b>为什么新建独立 Dataset</b>：字段集合、物理映射与 queryCapabilities 全部参与
 * Contract Digest 计算；已发布版本已 pin 旧 Digest，原地加字段会让已发布数据立刻不可读
 * （{@code business-extension-guide.md} §3.1）。同时保持与 ODS / DWD / DIM 数据集完全隔离。</p>
 *
 * <p><b>对外字段刻意排除 Claim 四元组</b>：{@code task_id} / {@code attempt_id} /
 * {@code fencing_token} / {@code claim_generation} 是物理身份，只存在于物理层，
 * 与 DWD / DIM 的对外口径一致。消费方看到的第一个字段就是业务粒度 {@code stat_date}。</p>
 *
 * <p><b>查询能力</b>：只开放 {@code stat_date} 的精确过滤，其余字段仅可投影。
 * 本层不承诺排序稳定性（{@code ADR-0008} 的稳定分页能力尚未实现），因此不开排序。</p>
 */
public final class DwsMeituanOrderStatusDailyReadModel {

    public static final String DATASET_ID = "dataset.example.dws-meituan-order-status-daily";
    public static final String CONTRACT_ID = "example.dws-meituan-order-status-daily";
    public static final String CONTRACT_VERSION = "v2";
    public static final String SCHEMA_VERSION = "dws-meituan-order-status-daily-v1";
    public static final String LOGICAL_OBJECT_ID = DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "dws-meituan-order-status-daily.search";
    /**
     * 必须与 {@link #CONTRACT_VERSION} 同步。对已发布 Pointer（pin v2）调用 query v1
     * 会在 {@code QueryExecutionService} 抛出契约绑定冲突（HTTP 409）。
     */
    public static final String QUERY_VERSION = "v2";
    public static final String PHYSICAL_OBJECT_NAME = DwsMeituanOrderStatusDailyRow.TABLE;
    public static final String STORAGE_PROFILE_ID = DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID;

    /** 查询参数名：按业务统计日精确查询。 */
    public static final String STAT_DATE_PARAMETER = "statDate";
    /** 过滤模板 ID：唯一允许的过滤方式。 */
    public static final String STAT_DATE_EQUALS_TEMPLATE = "stat-date-equals";

    public static final String STAT_DATE_FIELD = "field.stat-date";
    public static final String AGGREGATE_RULE_VERSION_FIELD = "field.aggregate-rule-version";
    public static final String DWD_ROW_COUNT_FIELD = "field.dwd-row-count";
    public static final String ORDER_COUNT_TOTAL_FIELD = "field.order-count-total";
    public static final String ORDER_COUNT_ACCEPTED_FIELD = "field.order-count-accepted";
    public static final String ORDER_COUNT_COMPLETED_FIELD = "field.order-count-completed";
    public static final String ORDER_COUNT_CANCELLED_FIELD = "field.order-count-cancelled";
    public static final String ORDER_COUNT_UNVERIFIED_FIELD = "field.order-count-unverified";
    public static final String ORDER_COUNT_UNKNOWN_FIELD = "field.order-count-unknown";
    public static final String ORDER_COUNT_BUSINESS_USABLE_FIELD = "field.order-count-business-usable";
    public static final String ORDER_COUNT_NOT_BUSINESS_USABLE_FIELD =
            "field.order-count-not-business-usable";
    public static final String LATEST_SOURCE_EVENT_AT_FIELD = "field.latest-source-event-at";
    public static final String SOURCE_EVIDENCE_DIGEST_FIELD = "field.source-evidence-digest";

    private DwsMeituanOrderStatusDailyReadModel() {
    }

    /** 订单 DWS 的 Read Contract。 */
    public static DatasetReadContract datasetReadContract() {
        FieldDefinition statDate = new FieldDefinition(
                STAT_DATE_FIELD, "statDate", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition aggregateRuleVersion = new FieldDefinition(
                AGGREGATE_RULE_VERSION_FIELD, "aggregateRuleVersion",
                FieldDefinition.LogicalType.STRING, false, null, null);
        // 所有计数列声明为 LONG：物理列是 BIGINT，且 COUNT 结果天然是整数。
        FieldDefinition dwdRowCount = new FieldDefinition(
                DWD_ROW_COUNT_FIELD, "dwdRowCount", FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition orderCountTotal = new FieldDefinition(
                ORDER_COUNT_TOTAL_FIELD, "orderCountTotal", FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition orderCountAccepted = new FieldDefinition(
                ORDER_COUNT_ACCEPTED_FIELD, "orderCountAccepted",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition orderCountCompleted = new FieldDefinition(
                ORDER_COUNT_COMPLETED_FIELD, "orderCountCompleted",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition orderCountCancelled = new FieldDefinition(
                ORDER_COUNT_CANCELLED_FIELD, "orderCountCancelled",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition orderCountUnverified = new FieldDefinition(
                ORDER_COUNT_UNVERIFIED_FIELD, "orderCountUnverified",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition orderCountUnknown = new FieldDefinition(
                ORDER_COUNT_UNKNOWN_FIELD, "orderCountUnknown",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition orderCountBusinessUsable = new FieldDefinition(
                ORDER_COUNT_BUSINESS_USABLE_FIELD, "orderCountBusinessUsable",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition orderCountNotBusinessUsable = new FieldDefinition(
                ORDER_COUNT_NOT_BUSINESS_USABLE_FIELD, "orderCountNotBusinessUsable",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition latestSourceEventAt = new FieldDefinition(
                LATEST_SOURCE_EVENT_AT_FIELD, "latestSourceEventAt",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceEvidenceDigest = new FieldDefinition(
                SOURCE_EVIDENCE_DIGEST_FIELD, "sourceEvidenceDigest",
                FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                statDate, aggregateRuleVersion,
                dwdRowCount, orderCountTotal,
                orderCountAccepted, orderCountCompleted, orderCountCancelled,
                orderCountUnverified, orderCountUnknown,
                orderCountBusinessUsable, orderCountNotBusinessUsable,
                latestSourceEventAt, sourceEvidenceDigest);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        DwsMeituanOrderStatusDailyRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(STAT_DATE_FIELD, "stat_date"),
                                Map.entry(AGGREGATE_RULE_VERSION_FIELD, "aggregate_rule_version"),
                                Map.entry(DWD_ROW_COUNT_FIELD, "dwd_row_count"),
                                Map.entry(ORDER_COUNT_TOTAL_FIELD, "order_count_total"),
                                Map.entry(ORDER_COUNT_ACCEPTED_FIELD, "order_count_accepted"),
                                Map.entry(ORDER_COUNT_COMPLETED_FIELD, "order_count_completed"),
                                Map.entry(ORDER_COUNT_CANCELLED_FIELD, "order_count_cancelled"),
                                Map.entry(ORDER_COUNT_UNVERIFIED_FIELD, "order_count_unverified"),
                                Map.entry(ORDER_COUNT_UNKNOWN_FIELD, "order_count_unknown"),
                                Map.entry(ORDER_COUNT_BUSINESS_USABLE_FIELD, "order_count_business_usable"),
                                Map.entry(ORDER_COUNT_NOT_BUSINESS_USABLE_FIELD,
                                        "order_count_not_business_usable"),
                                Map.entry(LATEST_SOURCE_EVENT_AT_FIELD, "latest_source_event_at"),
                                Map.entry(SOURCE_EVIDENCE_DIGEST_FIELD, "source_evidence_digest")))
        );

        // 只有 stat_date 开放精确过滤；其余字段只允许投影。
        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(STAT_DATE_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(AGGREGATE_RULE_VERSION_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(DWD_ROW_COUNT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_TOTAL_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_ACCEPTED_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_COMPLETED_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_CANCELLED_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_UNVERIFIED_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_UNKNOWN_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_BUSINESS_USABLE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_NOT_BUSINESS_USABLE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(LATEST_SOURCE_EVENT_AT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_EVIDENCE_DIGEST_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())))
        );

        DatasetReadContractIdentity placeholder = new DatasetReadContractIdentity(
                DATASET_ID, CONTRACT_ID, CONTRACT_VERSION, SCHEMA_VERSION, "0".repeat(64));
        DatasetReadContract draft = new DatasetReadContract(
                placeholder,
                DatasetReadContract.Status.DRAFT,
                DatasetReadContractDigestCalculator.PROFILE,
                List.of(logicalObject),
                List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration(
                        "STRICT",
                        "美团订单按日状态汇总只描述「一个业务统计日（Asia/Shanghai）的订单计数」："
                                + "order_count_* 按 order_id 去重后统计，状态取该订单当日最晚来源事件"
                                + "（source_event_at）对应的标准化状态；"
                                + "dwd_row_count 是去重前的 DWD 物理行数，用于观察重复规模"
                                + "（同一 ODS 行可能被多次 Claim 重复转换），它绝不是订单数，"
                                + "二者不可混用；状态分桶固定为 ACCEPTED/COMPLETED/CANCELLED/UNVERIFIED/UNKNOWN，"
                                + "UNVERIFIED 表示美团 status=2 与官方 441 文字冲突、业务语义未确认，"
                                + "绝不等于「待接单」，下游必须结合 order_count_business_usable 判断；"
                                + "本数据集不含任何金额指标、不含门店与商品维度，统计范围仅为 DWD 已覆盖的订单，"
                                + "不等于全量订单；同一 stat_date 可能因重跑存在多行，但当前不存在可靠的"
                                + "跨独立运行结果排序依据：claim_generation 只在同一 work_item 内递增，"
                                + "不能跨 work_item 比较新旧（不同独立运行可能都是 1），task_id 是随机 UUID，"
                                + "不代表执行时间顺序。因此不得按最大 claim_generation 再取最大 task_id 判定最新行，"
                                + "也不得把任意一行描述为最新有效结果。受治理查询只消费当前 Published Pointer 指向的"
                                + "dataset_version 中的单个 Manifest 成员，不返回多行，也不做多行去重；"
                                + "直读物理表须自行记录读取时刻的 dataset_version 与 Pointer revision。"
                                + "不同 aggregate_rule_version 之间不得比较。")
        );
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        return new DatasetReadContract(
                new DatasetReadContractIdentity(
                        DATASET_ID, CONTRACT_ID, CONTRACT_VERSION, SCHEMA_VERSION, digest),
                DatasetReadContract.Status.DRAFT,
                draft.digestProfile(),
                draft.logicalObjects(),
                draft.queryCapabilities(),
                draft.compatibility()
        );
    }

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    /**
     * 绑定上述契约的查询定义。
     *
     * <p>{@code statDate} 参数为可选：未传时退化为全量分页查询，传值时按统计日精确过滤。
     * {@code maxFilterCount=1} 与契约只开放一个算子保持一致。</p>
     */
    public static QueryDefinition queryDefinition() {
        DatasetReadContractIdentity identity = datasetReadContract().identity();
        return new QueryDefinition(
                QUERY_ID,
                QUERY_VERSION,
                identity,
                LOGICAL_OBJECT_ID,
                List.of(
                        STAT_DATE_FIELD, AGGREGATE_RULE_VERSION_FIELD,
                        DWD_ROW_COUNT_FIELD, ORDER_COUNT_TOTAL_FIELD,
                        ORDER_COUNT_ACCEPTED_FIELD, ORDER_COUNT_COMPLETED_FIELD,
                        ORDER_COUNT_CANCELLED_FIELD, ORDER_COUNT_UNVERIFIED_FIELD,
                        ORDER_COUNT_UNKNOWN_FIELD, ORDER_COUNT_BUSINESS_USABLE_FIELD,
                        ORDER_COUNT_NOT_BUSINESS_USABLE_FIELD, LATEST_SOURCE_EVENT_AT_FIELD,
                        SOURCE_EVIDENCE_DIGEST_FIELD),
                List.of(new QueryDefinition.ParameterDefinition(
                        STAT_DATE_PARAMETER,
                        FieldDefinition.LogicalType.STRING,
                        // 非必填：允许不带过滤的常规分页查询
                        false,
                        // 与物理列 stat_date VARCHAR(10) 对齐
                        10,
                        null)),
                List.of(new QueryDefinition.FilterTemplate(
                        STAT_DATE_EQUALS_TEMPLATE,
                        STAT_DATE_FIELD,
                        QueryCapability.FilterOperator.EQUALS,
                        STAT_DATE_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
