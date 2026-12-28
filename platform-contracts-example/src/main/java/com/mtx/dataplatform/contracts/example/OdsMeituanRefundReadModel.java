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
 * 独立的美团代运营部分退款 ODS Dataset：{@code dataset.example.meituan-refund}。
 *
 * <p>查询能力刻意最小：只开放 {@code refund_id} 与 {@code order_id} 的精确过滤。
 * {@code raw_notify_type} 只可投影，避免调用方把 {@code agree} 当成到账成功去过滤。</p>
 */
public final class OdsMeituanRefundReadModel {

    public static final String DATASET_ID = "dataset.example.meituan-refund";
    public static final String CONTRACT_ID = "example.meituan-refund";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-meituan-refund-v1";
    public static final String LOGICAL_OBJECT_ID = OdsMeituanRefundRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "meituan-refunds.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = OdsMeituanRefundRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsMeituanRefundRow.STORAGE_PROFILE_ID;

    public static final String REFUND_ID_PARAMETER = "refundId";
    public static final String ORDER_ID_PARAMETER = "orderId";
    public static final String REFUND_ID_EQUALS_TEMPLATE = "refund-id-equals";
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";

    public static final String REFUND_ID_FIELD = "field.refund-id";
    public static final String ORDER_ID_FIELD = "field.order-id";
    public static final String CALLBACK_TYPE_FIELD = "field.callback-type";
    public static final String SOURCE_APP_ID_FIELD = "field.source-app-id";
    public static final String POI_CODE_FIELD = "field.poi-code";
    public static final String RAW_NOTIFY_TYPE_FIELD = "field.raw-notify-type";
    public static final String RAW_RES_TYPE_FIELD = "field.raw-res-type";
    public static final String REFUND_AMOUNT_FIELD = "field.refund-amount-yuan";
    public static final String REFUND_CREATED_AT_FIELD = "field.refund-created-at";
    public static final String SOURCE_EVENT_AT_FIELD = "field.source-event-at";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 2;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private OdsMeituanRefundReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition refundId = new FieldDefinition(
                REFUND_ID_FIELD, "refundId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition callbackType = new FieldDefinition(
                CALLBACK_TYPE_FIELD, "callbackType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceAppId = new FieldDefinition(
                SOURCE_APP_ID_FIELD, "sourceAppId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition poiCode = new FieldDefinition(
                POI_CODE_FIELD, "poiCode", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition rawNotifyType = new FieldDefinition(
                RAW_NOTIFY_TYPE_FIELD, "rawNotifyType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition rawResType = new FieldDefinition(
                RAW_RES_TYPE_FIELD, "rawResType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition refundAmount = new FieldDefinition(
                REFUND_AMOUNT_FIELD, "refundAmountYuan", FieldDefinition.LogicalType.DECIMAL, true, 18, 2);
        FieldDefinition refundCreatedAt = new FieldDefinition(
                REFUND_CREATED_AT_FIELD, "refundCreatedAt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceEventAt = new FieldDefinition(
                SOURCE_EVENT_AT_FIELD, "sourceEventAt", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                refundId, orderId, callbackType, sourceAppId, poiCode,
                rawNotifyType, rawResType, refundAmount, refundCreatedAt, sourceEventAt);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsMeituanRefundRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(REFUND_ID_FIELD, "refund_id"),
                                Map.entry(ORDER_ID_FIELD, "order_id"),
                                Map.entry(CALLBACK_TYPE_FIELD, "callback_type"),
                                Map.entry(SOURCE_APP_ID_FIELD, "source_app_id"),
                                Map.entry(POI_CODE_FIELD, "poi_code"),
                                Map.entry(RAW_NOTIFY_TYPE_FIELD, "raw_notify_type"),
                                Map.entry(RAW_RES_TYPE_FIELD, "raw_res_type"),
                                Map.entry(REFUND_AMOUNT_FIELD, "refund_amount_yuan"),
                                Map.entry(REFUND_CREATED_AT_FIELD, "refund_created_at"),
                                Map.entry(SOURCE_EVENT_AT_FIELD, "source_event_at")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(REFUND_ID_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(ORDER_ID_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(CALLBACK_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_APP_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(POI_CODE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(RAW_NOTIFY_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(RAW_RES_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(REFUND_AMOUNT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(REFUND_CREATED_AT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_EVENT_AT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())))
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
                        "美团退款 ODS 只读取 ods_meituan_refund 中的来源退款观察："
                                + "raw_notify_type 保留 part/agree 原文，agree 不是到账成功；"
                                + "raw_res_type 不是到账状态；不提供支付交易号或退款与原支付的关联；"
                                + "refund_amount_yuan 为空表示来源未提供金额，不是 0。")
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

    public static QueryDefinition queryDefinition() {
        DatasetReadContractIdentity identity = datasetReadContract().identity();
        return new QueryDefinition(
                QUERY_ID,
                QUERY_VERSION,
                identity,
                LOGICAL_OBJECT_ID,
                List.of(
                        REFUND_ID_FIELD, ORDER_ID_FIELD, CALLBACK_TYPE_FIELD,
                        SOURCE_APP_ID_FIELD, POI_CODE_FIELD,
                        RAW_NOTIFY_TYPE_FIELD, RAW_RES_TYPE_FIELD,
                        REFUND_AMOUNT_FIELD, REFUND_CREATED_AT_FIELD, SOURCE_EVENT_AT_FIELD),
                List.of(
                        new QueryDefinition.ParameterDefinition(
                                REFUND_ID_PARAMETER, FieldDefinition.LogicalType.STRING, false, 128, null),
                        new QueryDefinition.ParameterDefinition(
                                ORDER_ID_PARAMETER, FieldDefinition.LogicalType.STRING, false, 128, null)),
                List.of(
                        new QueryDefinition.FilterTemplate(
                                REFUND_ID_EQUALS_TEMPLATE, REFUND_ID_FIELD,
                                QueryCapability.FilterOperator.EQUALS, REFUND_ID_PARAMETER),
                        new QueryDefinition.FilterTemplate(
                                ORDER_ID_EQUALS_TEMPLATE, ORDER_ID_FIELD,
                                QueryCapability.FilterOperator.EQUALS, ORDER_ID_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
