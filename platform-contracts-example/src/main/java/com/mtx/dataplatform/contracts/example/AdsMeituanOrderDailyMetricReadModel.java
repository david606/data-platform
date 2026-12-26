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
 * 独立的 ADS Dataset：{@code dataset.example.ads-meituan-order-daily-metric}。
 *
 * <p><b>记录语义（必须准确理解）</b>：一条记录是<b>一个业务统计日（Asia/Shanghai）的一个对外指标值</b>。
 * 它不是新的统计口径：数值完全继承已批准的 DWS 日订单统计口径，本层不重新计算、不改写业务定义。
 * 因此本数据集的正确用法是「按日读取已发布指标」，而不是「在这里做二次聚合」。</p>
 *
 * <p><b>为什么新建独立 Dataset</b>：字段集合、物理映射与 queryCapabilities 全部参与
 * Contract Digest 计算；已发布版本已 pin 旧 Digest，原地加字段会让已发布数据立刻不可读
 * （{@code business-extension-guide.md} §3.1）。同时保持与 ODS / DWD / DIM / DWS 数据集完全隔离。</p>
 *
 * <p><b>对外字段刻意排除 Claim 四元组</b>：{@code task_id} / {@code attempt_id} /
 * {@code fencing_token} / {@code claim_generation} 是物理身份，只存在于物理层，
 * 与 DWD / DIM / DWS 的对外口径一致。消费方看到的第一个字段就是业务粒度 {@code statDate}。</p>
 *
 * <p><b>来源证据对消费方可见</b>：{@code sourceDatasetId} / {@code sourceAggregateRuleVersion} /
 * {@code sourceDwsEvidenceDigest} / {@code sourceDwsRowCount} 全部对外暴露，
 * 因为 ADS 数字不是本层算出来的，消费方必须能自行追溯它来自哪几条已发布 DWS 行。</p>
 *
 * <p><b>查询能力</b>：只开放 {@code statDate} 的精确过滤，其余字段仅可投影。
 * 本层不承诺排序稳定性（{@code ADR-0008} 的稳定分页能力尚未实现），因此不开排序，
 * 也不引入任何查询层聚合能力。</p>
 */
public final class AdsMeituanOrderDailyMetricReadModel {

    public static final String DATASET_ID = "dataset.example.ads-meituan-order-daily-metric";
    public static final String CONTRACT_ID = "example.ads-meituan-order-daily-metric";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ads-meituan-order-daily-metric-v1";
    public static final String LOGICAL_OBJECT_ID = AdsMeituanOrderDailyMetricRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "ads-meituan-order-daily-metric.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = AdsMeituanOrderDailyMetricRow.TABLE;
    public static final String STORAGE_PROFILE_ID = AdsMeituanOrderDailyMetricRow.STORAGE_PROFILE_ID;

    /** 查询参数名：按业务统计日精确查询。 */
    public static final String STAT_DATE_PARAMETER = "statDate";
    /** 过滤模板 ID：唯一允许的过滤方式。 */
    public static final String STAT_DATE_EQUALS_TEMPLATE = "stat-date-equals";

    public static final String STAT_DATE_FIELD = "field.stat-date";
    public static final String METRIC_RULE_VERSION_FIELD = "field.metric-rule-version";
    public static final String ORDER_COUNT_TOTAL_FIELD = "field.order-count-total";
    public static final String ORDER_COUNT_BUSINESS_USABLE_FIELD = "field.order-count-business-usable";
    public static final String ORDER_COUNT_NOT_BUSINESS_USABLE_FIELD =
            "field.order-count-not-business-usable";
    public static final String SOURCE_DWS_ROW_COUNT_FIELD = "field.source-dws-row-count";
    public static final String SOURCE_DATASET_ID_FIELD = "field.source-dataset-id";
    public static final String SOURCE_AGGREGATE_RULE_VERSION_FIELD =
            "field.source-aggregate-rule-version";
    public static final String SOURCE_DWS_EVIDENCE_DIGEST_FIELD =
            "field.source-dws-evidence-digest";

    private AdsMeituanOrderDailyMetricReadModel() {
    }

    /** 美团订单日订单量 ADS 指标的 Read Contract。 */
    public static DatasetReadContract datasetReadContract() {
        FieldDefinition statDate = new FieldDefinition(
                STAT_DATE_FIELD, "statDate", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition metricRuleVersion = new FieldDefinition(
                METRIC_RULE_VERSION_FIELD, "metricRuleVersion",
                FieldDefinition.LogicalType.STRING, false, null, null);
        // 所有计数列声明为 LONG：物理列是 BIGINT，且来源是已聚合的整数计数。
        FieldDefinition orderCountTotal = new FieldDefinition(
                ORDER_COUNT_TOTAL_FIELD, "orderCountTotal",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition orderCountBusinessUsable = new FieldDefinition(
                ORDER_COUNT_BUSINESS_USABLE_FIELD, "orderCountBusinessUsable",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition orderCountNotBusinessUsable = new FieldDefinition(
                ORDER_COUNT_NOT_BUSINESS_USABLE_FIELD, "orderCountNotBusinessUsable",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition sourceDwsRowCount = new FieldDefinition(
                SOURCE_DWS_ROW_COUNT_FIELD, "sourceDwsRowCount",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition sourceDatasetId = new FieldDefinition(
                SOURCE_DATASET_ID_FIELD, "sourceDatasetId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceAggregateRuleVersion = new FieldDefinition(
                SOURCE_AGGREGATE_RULE_VERSION_FIELD, "sourceAggregateRuleVersion",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceDwsEvidenceDigest = new FieldDefinition(
                SOURCE_DWS_EVIDENCE_DIGEST_FIELD, "sourceDwsEvidenceDigest",
                FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                statDate, metricRuleVersion,
                orderCountTotal, orderCountBusinessUsable, orderCountNotBusinessUsable,
                sourceDwsRowCount, sourceDatasetId, sourceAggregateRuleVersion,
                sourceDwsEvidenceDigest);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        AdsMeituanOrderDailyMetricRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(STAT_DATE_FIELD, "stat_date"),
                                Map.entry(METRIC_RULE_VERSION_FIELD, "metric_rule_version"),
                                Map.entry(ORDER_COUNT_TOTAL_FIELD, "order_count_total"),
                                Map.entry(ORDER_COUNT_BUSINESS_USABLE_FIELD,
                                        "order_count_business_usable"),
                                Map.entry(ORDER_COUNT_NOT_BUSINESS_USABLE_FIELD,
                                        "order_count_not_business_usable"),
                                Map.entry(SOURCE_DWS_ROW_COUNT_FIELD, "source_dws_row_count"),
                                Map.entry(SOURCE_DATASET_ID_FIELD, "source_dataset_id"),
                                Map.entry(SOURCE_AGGREGATE_RULE_VERSION_FIELD,
                                        "source_aggregate_rule_version"),
                                Map.entry(SOURCE_DWS_EVIDENCE_DIGEST_FIELD,
                                        "source_dws_evidence_digest")))
        );

        // 只有 stat_date 开放精确过滤；其余字段只允许投影，不开放排序。
        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(STAT_DATE_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(METRIC_RULE_VERSION_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_TOTAL_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_BUSINESS_USABLE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_COUNT_NOT_BUSINESS_USABLE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_DWS_ROW_COUNT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_DATASET_ID_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_AGGREGATE_RULE_VERSION_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_DWS_EVIDENCE_DIGEST_FIELD,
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
                        "美团订单日订单量指标只描述「一个业务统计日（Asia/Shanghai）的订单计数」，"
                                + "数值完全继承已批准的 DWS 日订单统计口径（dataset.example.dws-meituan-order-status-daily），"
                                + "本层不重新计算、不改写业务定义；"
                                + "order_count_total 是该日去重后的订单数，"
                                + "order_count_business_usable 是状态语义已确认的订单数，"
                                + "order_count_not_business_usable 是状态语义未确认的订单数，"
                                + "二者之和恒等于 order_count_total；"
                                + "UNVERIFIED 状态（美团 status=2 与官方 441 文字冲突）计入 not_business_usable，"
                                + "绝不等于「待接单」；"
                                + "source_dws_row_count 是本次消费的已发布 DWS 行数，不是订单数，"
                                + "也不是 DWS 的 dwd_row_count；同一 stat_date 的已发布 DWS 行只有在业务值"
                                + "完全一致时才收敛为一条指标，不一致时任务失败且不写 ADS 行，绝不挑选其中一条；"
                                + "source_dataset_id / source_aggregate_rule_version / source_dws_evidence_digest "
                                + "用于追溯本指标来自哪几条已发布 DWS 行；"
                                + "本数据集不含任何金额、GMV、客单价指标，不含门店与商品维度，不含退款与支付关联，"
                                + "统计范围仅为已发布 DWS 已覆盖的订单，不等于全量订单；"
                                + "同一 stat_date 可能因重跑存在多行，平台不提供跨独立运行的行级新旧仲裁；"
                                + "受治理查询只消费当前 Published Pointer 指向的 dataset_version 中的 Manifest 成员。")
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
     * {@code maxFilterCount=1} 与契约只开放一个算子保持一致；{@code maxSortCount=0}
     * 表示不开放排序，也不引入查询层聚合。</p>
     */
    public static QueryDefinition queryDefinition() {
        DatasetReadContractIdentity identity = datasetReadContract().identity();
        return new QueryDefinition(
                QUERY_ID,
                QUERY_VERSION,
                identity,
                LOGICAL_OBJECT_ID,
                List.of(
                        STAT_DATE_FIELD, METRIC_RULE_VERSION_FIELD,
                        ORDER_COUNT_TOTAL_FIELD, ORDER_COUNT_BUSINESS_USABLE_FIELD,
                        ORDER_COUNT_NOT_BUSINESS_USABLE_FIELD, SOURCE_DWS_ROW_COUNT_FIELD,
                        SOURCE_DATASET_ID_FIELD, SOURCE_AGGREGATE_RULE_VERSION_FIELD,
                        SOURCE_DWS_EVIDENCE_DIGEST_FIELD),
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
