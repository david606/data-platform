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
 * 独立的订单状态维度 Dataset：{@code dataset.example.dim-meituan-order-status}。
 *
 * <p><b>记录语义（必须准确理解）</b>：一条记录描述<b>一个状态码意味着什么、能否用于业务决策</b>。
 * 它不是订单事实，也不表示任何订单当前的状态。{@code business_usable} 只反映
 * <b>该码语义是否已确认</b>，不反映订单本身。</p>
 *
 * <p><b>为什么新建独立 Dataset</b>：字段集合、物理映射与 queryCapabilities 全部参与
 * Contract Digest 计算；已发布版本已 pin 旧 Digest，原地加字段会让已发布数据立刻不可读。
 * 同时保持与 ODS / DWD 数据集完全隔离（独立 datasetId / contractId / 物理表 / Storage Profile）。</p>
 *
 * <p><b>查询能力</b>：只开放 {@code raw_status} 的精确过滤，其余字段仅可投影。
 * 本层不承诺排序稳定性（{@code ADR-0008} 的稳定分页能力尚未实现）。</p>
 */
public final class DimMeituanOrderStatusReadModel {

    public static final String DATASET_ID = "dataset.example.dim-meituan-order-status";
    public static final String CONTRACT_ID = "example.dim-meituan-order-status";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "dim-meituan-order-status-v1";
    public static final String LOGICAL_OBJECT_ID = DimMeituanOrderStatusRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "dim-meituan-order-statuses.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = DimMeituanOrderStatusRow.TABLE;
    public static final String STORAGE_PROFILE_ID = DimMeituanOrderStatusRow.STORAGE_PROFILE_ID;

    /** 查询参数名：按状态原文精确查询。 */
    public static final String RAW_STATUS_PARAMETER = "rawStatus";
    /** 过滤模板 ID：唯一允许的过滤方式。 */
    public static final String RAW_STATUS_EQUALS_TEMPLATE = "raw-status-equals";

    public static final String RAW_STATUS_FIELD = "field.raw-status";
    public static final String ORDER_STATUS_FIELD = "field.order-status";
    public static final String STATUS_MAPPING_EVIDENCE_FIELD = "field.status-mapping-evidence";
    public static final String STATUS_DESCRIPTION_FIELD = "field.status-description";
    public static final String BUSINESS_USABLE_FIELD = "field.business-usable";
    public static final String SPEC_REFERENCE_FIELD = "field.spec-reference";
    public static final String MAPPING_RULE_VERSION_FIELD = "field.mapping-rule-version";
    public static final String SOURCE_TASK_ID_FIELD = "field.source-task-id";
    public static final String SOURCE_ATTEMPT_ID_FIELD = "field.source-attempt-id";
    public static final String SOURCE_RAW_PAYLOAD_SHA256_FIELD = "field.source-raw-payload-sha256";

    private DimMeituanOrderStatusReadModel() {
    }

    /** 订单状态维度的 Read Contract。 */
    public static DatasetReadContract datasetReadContract() {
        FieldDefinition rawStatus = new FieldDefinition(
                RAW_STATUS_FIELD, "rawStatus", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition orderStatus = new FieldDefinition(
                ORDER_STATUS_FIELD, "orderStatus", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition statusMappingEvidence = new FieldDefinition(
                STATUS_MAPPING_EVIDENCE_FIELD, "statusMappingEvidence",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition statusDescription = new FieldDefinition(
                STATUS_DESCRIPTION_FIELD, "statusDescription",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition businessUsable = new FieldDefinition(
                BUSINESS_USABLE_FIELD, "businessUsable", FieldDefinition.LogicalType.BOOLEAN, false, null, null);
        FieldDefinition specReference = new FieldDefinition(
                SPEC_REFERENCE_FIELD, "specReference", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition mappingRuleVersion = new FieldDefinition(
                MAPPING_RULE_VERSION_FIELD, "mappingRuleVersion",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceTaskId = new FieldDefinition(
                SOURCE_TASK_ID_FIELD, "sourceTaskId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceAttemptId = new FieldDefinition(
                SOURCE_ATTEMPT_ID_FIELD, "sourceAttemptId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceRawPayloadSha256 = new FieldDefinition(
                SOURCE_RAW_PAYLOAD_SHA256_FIELD, "sourceRawPayloadSha256",
                FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                rawStatus, orderStatus, statusMappingEvidence, statusDescription,
                businessUsable, specReference, mappingRuleVersion,
                sourceTaskId, sourceAttemptId, sourceRawPayloadSha256);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        DimMeituanOrderStatusRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(RAW_STATUS_FIELD, "raw_status"),
                                Map.entry(ORDER_STATUS_FIELD, "order_status"),
                                Map.entry(STATUS_MAPPING_EVIDENCE_FIELD, "status_mapping_evidence"),
                                Map.entry(STATUS_DESCRIPTION_FIELD, "status_description"),
                                Map.entry(BUSINESS_USABLE_FIELD, "business_usable"),
                                Map.entry(SPEC_REFERENCE_FIELD, "spec_reference"),
                                Map.entry(MAPPING_RULE_VERSION_FIELD, "mapping_rule_version"),
                                Map.entry(SOURCE_TASK_ID_FIELD, "source_task_id"),
                                Map.entry(SOURCE_ATTEMPT_ID_FIELD, "source_attempt_id"),
                                Map.entry(SOURCE_RAW_PAYLOAD_SHA256_FIELD, "source_raw_payload_sha256")))
        );

        // 只有 raw_status 开放精确过滤；其余字段只允许投影。
        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(RAW_STATUS_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(ORDER_STATUS_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(STATUS_MAPPING_EVIDENCE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(STATUS_DESCRIPTION_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(BUSINESS_USABLE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SPEC_REFERENCE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(MAPPING_RULE_VERSION_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_TASK_ID_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_ATTEMPT_ID_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_RAW_PAYLOAD_SHA256_FIELD,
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
                        "美团订单状态维度只描述「一个状态码意味着什么」：raw_status 是逐字保留的来源值，"
                                + "order_status 是标准化值但可能为 UNVERIFIED，"
                                + "status_mapping_evidence 给出证据等级，business_usable 仅由证据等级派生，"
                                + "表示该码语义是否已确认，不表示任何订单当前的状态；"
                                + "本数据集不含订单号、金额或时间，不能用于判断订单业务状态；"
                                + "同一 raw_status 可能出现在多条记录中（各自对应不同 Claim 观测），"
                                + "消费方应按 raw_status 去重并取最高 mapping_rule_version，平台不代为推断。")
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
     * <p>{@code rawStatus} 参数为可选：未传时退化为全量分页查询，传值时按状态原文精确过滤。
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
                        RAW_STATUS_FIELD, ORDER_STATUS_FIELD, STATUS_MAPPING_EVIDENCE_FIELD,
                        STATUS_DESCRIPTION_FIELD, BUSINESS_USABLE_FIELD, SPEC_REFERENCE_FIELD,
                        MAPPING_RULE_VERSION_FIELD, SOURCE_TASK_ID_FIELD, SOURCE_ATTEMPT_ID_FIELD,
                        SOURCE_RAW_PAYLOAD_SHA256_FIELD),
                List.of(new QueryDefinition.ParameterDefinition(
                        RAW_STATUS_PARAMETER,
                        FieldDefinition.LogicalType.STRING,
                        // 非必填：允许不带过滤的常规分页查询
                        false,
                        // 与物理列 raw_status VARCHAR(16) 对齐
                        16,
                        null)),
                List.of(new QueryDefinition.FilterTemplate(
                        RAW_STATUS_EQUALS_TEMPLATE,
                        RAW_STATUS_FIELD,
                        QueryCapability.FilterOperator.EQUALS,
                        RAW_STATUS_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
