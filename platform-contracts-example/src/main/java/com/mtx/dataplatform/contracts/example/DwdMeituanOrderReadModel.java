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
 * 独立的 DWD 美团订单 Dataset：{@code dataset.example.dwd-meituan-order}。
 *
 * <p><b>记录语义（必须准确理解）</b>：一条 DWD 记录代表<b>一个订单在一次来源观测下的标准化状态</b>。
 * 它不是「订单的当前最新状态」——同一 {@code order_id} 可以有多条记录，每条对应不同的
 * ODS 来源观测（不同 Claim 身份）。要判断哪条最新，调用方需比较 {@code source_event_at}，
 * 平台不代为推断。</p>
 *
 * <p><b>为什么新建独立 Dataset 而不是复用 ODS 数据集</b>：DWD 的字段集合、物理映射与
 * queryCapabilities 全部参与 Contract Digest 计算；已发布版本已 pin 旧 Digest，
 * 原地加字段会让已发布数据立刻不可读（{@code business-extension-guide.md} §3.1）。</p>
 *
 * <p><b>与 ODS 数据集的隔离</b>：独立 datasetId / contractId / 物理表 / Storage Profile，
 * 与 ODS 数据集互不覆盖，也不占用 {@code dataset.poc.*}。</p>
 *
 * <p><b>查询能力</b>：只开放 {@code order_id} 的精确过滤，其余字段仅可投影。
 * 原因是本层不承诺排序稳定性（{@code ADR-0008} 的稳定分页能力尚未实现）。</p>
 */
public final class DwdMeituanOrderReadModel {

    /** 新 Dataset 标识；与 ODS 数据集并存，互不覆盖。 */
    public static final String DATASET_ID = "dataset.example.dwd-meituan-order";
    public static final String CONTRACT_ID = "example.dwd-meituan-order";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "dwd-meituan-order-v1";
    public static final String LOGICAL_OBJECT_ID = DwdMeituanOrderRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "dwd-meituan-orders.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = DwdMeituanOrderRow.TABLE;
    public static final String STORAGE_PROFILE_ID = DwdMeituanOrderRow.STORAGE_PROFILE_ID;

    /** 查询参数名：按订单 ID 精确查询。 */
    public static final String ORDER_ID_PARAMETER = "orderId";
    /** 过滤模板 ID：唯一允许的过滤方式。 */
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";

    public static final String ORDER_ID_FIELD = "field.order-id";
    public static final String SOURCE_APP_ID_FIELD = "field.source-app-id";
    public static final String POI_CODE_FIELD = "field.poi-code";
    public static final String POI_NAME_FIELD = "field.poi-name";
    public static final String RAW_STATUS_FIELD = "field.raw-status";
    public static final String ORDER_STATUS_FIELD = "field.order-status";
    public static final String STATUS_MAPPING_EVIDENCE_FIELD = "field.status-mapping-evidence";
    public static final String RAW_PAY_TYPE_FIELD = "field.raw-pay-type";
    public static final String TOTAL_AMOUNT_FIELD = "field.total-amount-yuan";
    public static final String ORIGINAL_AMOUNT_FIELD = "field.original-amount-yuan";
    public static final String SHIPPING_FEE_FIELD = "field.shipping-fee-yuan";
    public static final String ONLINE_PAYMENT_CENT_FIELD = "field.online-payment-cent";
    public static final String POI_RECEIVE_CENT_FIELD = "field.poi-receive-cent";
    public static final String LOGISTICS_FEE_CENT_FIELD = "field.logistics-fee-cent";
    public static final String PLATFORM_SERVICE_FEE_CENT_FIELD = "field.platform-service-fee-cent";
    public static final String ITEM_COUNT_FIELD = "field.item-count";
    public static final String ORDER_CREATED_AT_FIELD = "field.order-created-at";
    public static final String SOURCE_EVENT_AT_FIELD = "field.source-event-at";
    public static final String SOURCE_UPDATED_AT_FIELD = "field.source-updated-at";
    public static final String SOURCE_TASK_ID_FIELD = "field.source-task-id";
    public static final String SOURCE_ATTEMPT_ID_FIELD = "field.source-attempt-id";
    public static final String SOURCE_RAW_PAYLOAD_SHA256_FIELD = "field.source-raw-payload-sha256";

    private DwdMeituanOrderReadModel() {
    }

    /** DWD 美团订单的 Read Contract。 */
    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceAppId = new FieldDefinition(
                SOURCE_APP_ID_FIELD, "sourceAppId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition poiCode = new FieldDefinition(
                POI_CODE_FIELD, "poiCode", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition poiName = new FieldDefinition(
                POI_NAME_FIELD, "poiName", FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition rawStatus = new FieldDefinition(
                RAW_STATUS_FIELD, "rawStatus", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition orderStatus = new FieldDefinition(
                ORDER_STATUS_FIELD, "orderStatus", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition statusMappingEvidence = new FieldDefinition(
                STATUS_MAPPING_EVIDENCE_FIELD, "statusMappingEvidence",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition rawPayType = new FieldDefinition(
                RAW_PAY_TYPE_FIELD, "rawPayType", FieldDefinition.LogicalType.STRING, false, null, null);
        // 金额在契约层声明为 DECIMAL(18,2)，与物理列一致；不声明为 STRING，
        // 避免调用方误以为可以传入任意文本，也保证投影值是 BigDecimal。
        FieldDefinition totalAmount = new FieldDefinition(
                TOTAL_AMOUNT_FIELD, "totalAmountYuan", FieldDefinition.LogicalType.DECIMAL, false, 18, 2);
        FieldDefinition originalAmount = new FieldDefinition(
                ORIGINAL_AMOUNT_FIELD, "originalAmountYuan", FieldDefinition.LogicalType.DECIMAL, false, 18, 2);
        FieldDefinition shippingFee = new FieldDefinition(
                SHIPPING_FEE_FIELD, "shippingFeeYuan", FieldDefinition.LogicalType.DECIMAL, false, 18, 2);
        FieldDefinition onlinePaymentCent = new FieldDefinition(
                ONLINE_PAYMENT_CENT_FIELD, "onlinePaymentCent", FieldDefinition.LogicalType.LONG, true, null, null);
        FieldDefinition poiReceiveCent = new FieldDefinition(
                POI_RECEIVE_CENT_FIELD, "poiReceiveCent", FieldDefinition.LogicalType.LONG, true, null, null);
        FieldDefinition logisticsFeeCent = new FieldDefinition(
                LOGISTICS_FEE_CENT_FIELD, "logisticsFeeCent", FieldDefinition.LogicalType.LONG, true, null, null);
        FieldDefinition platformServiceFeeCent = new FieldDefinition(
                PLATFORM_SERVICE_FEE_CENT_FIELD, "platformServiceFeeCent",
                FieldDefinition.LogicalType.LONG, true, null, null);
        FieldDefinition itemCount = new FieldDefinition(
                ITEM_COUNT_FIELD, "itemCount", FieldDefinition.LogicalType.INTEGER, false, null, null);
        FieldDefinition orderCreatedAt = new FieldDefinition(
                ORDER_CREATED_AT_FIELD, "orderCreatedAt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceEventAt = new FieldDefinition(
                SOURCE_EVENT_AT_FIELD, "sourceEventAt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceUpdatedAt = new FieldDefinition(
                SOURCE_UPDATED_AT_FIELD, "sourceUpdatedAt", FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition sourceTaskId = new FieldDefinition(
                SOURCE_TASK_ID_FIELD, "sourceTaskId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceAttemptId = new FieldDefinition(
                SOURCE_ATTEMPT_ID_FIELD, "sourceAttemptId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceRawPayloadSha256 = new FieldDefinition(
                SOURCE_RAW_PAYLOAD_SHA256_FIELD, "sourceRawPayloadSha256",
                FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                orderId, sourceAppId, poiCode, poiName,
                rawStatus, orderStatus, statusMappingEvidence, rawPayType,
                totalAmount, originalAmount, shippingFee,
                onlinePaymentCent, poiReceiveCent, logisticsFeeCent, platformServiceFeeCent,
                itemCount, orderCreatedAt, sourceEventAt, sourceUpdatedAt,
                sourceTaskId, sourceAttemptId, sourceRawPayloadSha256);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        DwdMeituanOrderRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(ORDER_ID_FIELD, "order_id"),
                                Map.entry(SOURCE_APP_ID_FIELD, "source_app_id"),
                                Map.entry(POI_CODE_FIELD, "poi_code"),
                                Map.entry(POI_NAME_FIELD, "poi_name"),
                                Map.entry(RAW_STATUS_FIELD, "raw_status"),
                                Map.entry(ORDER_STATUS_FIELD, "order_status"),
                                Map.entry(STATUS_MAPPING_EVIDENCE_FIELD, "status_mapping_evidence"),
                                Map.entry(RAW_PAY_TYPE_FIELD, "raw_pay_type"),
                                Map.entry(TOTAL_AMOUNT_FIELD, "total_amount_yuan"),
                                Map.entry(ORIGINAL_AMOUNT_FIELD, "original_amount_yuan"),
                                Map.entry(SHIPPING_FEE_FIELD, "shipping_fee_yuan"),
                                Map.entry(ONLINE_PAYMENT_CENT_FIELD, "online_payment_cent"),
                                Map.entry(POI_RECEIVE_CENT_FIELD, "poi_receive_cent"),
                                Map.entry(LOGISTICS_FEE_CENT_FIELD, "logistics_fee_cent"),
                                Map.entry(PLATFORM_SERVICE_FEE_CENT_FIELD, "platform_service_fee_cent"),
                                Map.entry(ITEM_COUNT_FIELD, "item_count"),
                                Map.entry(ORDER_CREATED_AT_FIELD, "order_created_at"),
                                Map.entry(SOURCE_EVENT_AT_FIELD, "source_event_at"),
                                Map.entry(SOURCE_UPDATED_AT_FIELD, "source_updated_at"),
                                Map.entry(SOURCE_TASK_ID_FIELD, "source_task_id"),
                                Map.entry(SOURCE_ATTEMPT_ID_FIELD, "source_attempt_id"),
                                Map.entry(SOURCE_RAW_PAYLOAD_SHA256_FIELD, "source_raw_payload_sha256")))
        );

        // 只有 order_id 开放精确过滤；其余字段只允许投影。
        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(ORDER_ID_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(SOURCE_APP_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(POI_CODE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(POI_NAME_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(RAW_STATUS_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_STATUS_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(STATUS_MAPPING_EVIDENCE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(RAW_PAY_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(TOTAL_AMOUNT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORIGINAL_AMOUNT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SHIPPING_FEE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ONLINE_PAYMENT_CENT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(POI_RECEIVE_CENT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(LOGISTICS_FEE_CENT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PLATFORM_SERVICE_FEE_CENT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ITEM_COUNT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_CREATED_AT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_EVENT_AT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_UPDATED_AT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_TASK_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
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
                        "美团订单 DWD 只读取 dwd_meituan_order 中的标准化订单事实："
                                + "raw_status 保留来源原文，order_status 是标准化值但可能为 UNVERIFIED，"
                                + "调用方必须结合 status_mapping_evidence 判断是否可用于业务决策；"
                                + "*_yuan 与 *_cent 不相互换算；不执行隐式类型转换；"
                                + "同一 order_id 可能有多条记录，各自对应不同的来源观测，"
                                + "平台不代为判断哪条是订单当前最新状态。")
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
     * <p>{@code orderId} 参数为可选：未传时退化为全量分页查询，传值时按订单精确过滤。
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
                        ORDER_ID_FIELD, SOURCE_APP_ID_FIELD, POI_CODE_FIELD,
                        POI_NAME_FIELD, RAW_STATUS_FIELD, ORDER_STATUS_FIELD,
                        STATUS_MAPPING_EVIDENCE_FIELD, RAW_PAY_TYPE_FIELD,
                        TOTAL_AMOUNT_FIELD, ORIGINAL_AMOUNT_FIELD, SHIPPING_FEE_FIELD,
                        ONLINE_PAYMENT_CENT_FIELD, POI_RECEIVE_CENT_FIELD,
                        LOGISTICS_FEE_CENT_FIELD, PLATFORM_SERVICE_FEE_CENT_FIELD,
                        ITEM_COUNT_FIELD, ORDER_CREATED_AT_FIELD, SOURCE_EVENT_AT_FIELD,
                        SOURCE_UPDATED_AT_FIELD, SOURCE_TASK_ID_FIELD, SOURCE_ATTEMPT_ID_FIELD,
                        SOURCE_RAW_PAYLOAD_SHA256_FIELD),
                List.of(new QueryDefinition.ParameterDefinition(
                        ORDER_ID_PARAMETER,
                        FieldDefinition.LogicalType.STRING,
                        // 非必填：允许不带过滤的常规分页查询
                        false,
                        // 与物理列 order_id VARCHAR(128) 对齐
                        128,
                        null)),
                List.of(new QueryDefinition.FilterTemplate(
                        ORDER_ID_EQUALS_TEMPLATE,
                        ORDER_ID_FIELD,
                        QueryCapability.FilterOperator.EQUALS,
                        ORDER_ID_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
