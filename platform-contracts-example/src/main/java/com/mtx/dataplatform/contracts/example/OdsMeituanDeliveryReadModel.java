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
 * 独立的美团非接单配送 ODS Dataset：{@code dataset.example.meituan-delivery}。
 *
 * <p>查询能力刻意最小：只开放 {@code order_id} 的精确过滤。
 * {@code raw_logistics_status} 只可投影，避免调用方按未冻结的枚举去过滤。</p>
 */
public final class OdsMeituanDeliveryReadModel {

    public static final String DATASET_ID = "dataset.example.meituan-delivery";
    public static final String CONTRACT_ID = "example.meituan-delivery";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-meituan-delivery-v1";
    public static final String LOGICAL_OBJECT_ID = OdsMeituanDeliveryRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "meituan-deliveries.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = OdsMeituanDeliveryRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsMeituanDeliveryRow.STORAGE_PROFILE_ID;

    public static final String ORDER_ID_PARAMETER = "orderId";
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";

    public static final String ORDER_ID_FIELD = "field.order-id";
    public static final String CALLBACK_TYPE_FIELD = "field.callback-type";
    public static final String SOURCE_APP_ID_FIELD = "field.source-app-id";
    public static final String POI_CODE_FIELD = "field.poi-code";
    public static final String RAW_LOGISTICS_STATUS_FIELD = "field.raw-logistics-status";
    public static final String LOGISTICS_CODE_FIELD = "field.logistics-code";
    public static final String LOGISTICS_STATUS_AT_FIELD = "field.logistics-status-at";
    public static final String SOURCE_EVENT_AT_FIELD = "field.source-event-at";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private OdsMeituanDeliveryReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition callbackType = new FieldDefinition(
                CALLBACK_TYPE_FIELD, "callbackType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceAppId = new FieldDefinition(
                SOURCE_APP_ID_FIELD, "sourceAppId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition poiCode = new FieldDefinition(
                POI_CODE_FIELD, "poiCode", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition rawLogisticsStatus = new FieldDefinition(
                RAW_LOGISTICS_STATUS_FIELD, "rawLogisticsStatus",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition logisticsCode = new FieldDefinition(
                LOGISTICS_CODE_FIELD, "logisticsCode", FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition logisticsStatusAt = new FieldDefinition(
                LOGISTICS_STATUS_AT_FIELD, "logisticsStatusAt",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceEventAt = new FieldDefinition(
                SOURCE_EVENT_AT_FIELD, "sourceEventAt", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                orderId, callbackType, sourceAppId, poiCode,
                rawLogisticsStatus, logisticsCode, logisticsStatusAt, sourceEventAt);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsMeituanDeliveryRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(ORDER_ID_FIELD, "order_id"),
                                Map.entry(CALLBACK_TYPE_FIELD, "callback_type"),
                                Map.entry(SOURCE_APP_ID_FIELD, "source_app_id"),
                                Map.entry(POI_CODE_FIELD, "poi_code"),
                                Map.entry(RAW_LOGISTICS_STATUS_FIELD, "raw_logistics_status"),
                                Map.entry(LOGISTICS_CODE_FIELD, "logistics_code"),
                                Map.entry(LOGISTICS_STATUS_AT_FIELD, "logistics_status_at"),
                                Map.entry(SOURCE_EVENT_AT_FIELD, "source_event_at")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(ORDER_ID_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(CALLBACK_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_APP_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(POI_CODE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(RAW_LOGISTICS_STATUS_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(LOGISTICS_CODE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(LOGISTICS_STATUS_AT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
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
                        "美团配送 ODS 只读取 ods_meituan_delivery 中的来源配送观察："
                                + "raw_logistics_status 保留来源 logistics_status 原文，不映射标准履约状态；"
                                + "logistics_code 为空表示来源未提供配送方式，不是默认编码；"
                                + "不保存配送员姓名、手机号或骑手 userid。")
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
                        ORDER_ID_FIELD, CALLBACK_TYPE_FIELD,
                        SOURCE_APP_ID_FIELD, POI_CODE_FIELD,
                        RAW_LOGISTICS_STATUS_FIELD, LOGISTICS_CODE_FIELD,
                        LOGISTICS_STATUS_AT_FIELD, SOURCE_EVENT_AT_FIELD),
                List.of(
                        new QueryDefinition.ParameterDefinition(
                                ORDER_ID_PARAMETER, FieldDefinition.LogicalType.STRING, false, 128, null)),
                List.of(
                        new QueryDefinition.FilterTemplate(
                                ORDER_ID_EQUALS_TEMPLATE, ORDER_ID_FIELD,
                                QueryCapability.FilterOperator.EQUALS, ORDER_ID_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
