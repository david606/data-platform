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
 * 独立的美团出餐 ODS Dataset：{@code dataset.example.meituan-meal}。
 *
 * <p>查询能力刻意最小：只开放 {@code order_id} 的精确过滤。
 * 855 与 969 的类型专属字段只可投影，避免调用方按未冻结的履约状态去过滤。</p>
 */
public final class OdsMeituanMealReadModel {

    public static final String DATASET_ID = "dataset.example.meituan-meal";
    public static final String CONTRACT_ID = "example.meituan-meal";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-meituan-meal-v1";
    public static final String LOGICAL_OBJECT_ID = OdsMeituanMealRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "meituan-meals.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = OdsMeituanMealRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsMeituanMealRow.STORAGE_PROFILE_ID;

    public static final String ORDER_ID_PARAMETER = "orderId";
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";

    public static final String ORDER_ID_FIELD = "field.order-id";
    public static final String CALLBACK_TYPE_FIELD = "field.callback-type";
    public static final String SOURCE_APP_ID_FIELD = "field.source-app-id";
    public static final String POI_CODE_FIELD = "field.poi-code";
    public static final String FOOD_DONE_STATUS_FIELD = "field.food-done-status";
    public static final String ON_TIME_STATUS_FIELD = "field.on-time-status";
    public static final String NOT_ON_TIME_REASON_TYPE_FIELD = "field.not-on-time-reason-type";
    public static final String MEAL_UPDATED_AT_FIELD = "field.meal-updated-at";
    public static final String RAW_SOURCE_FIELD = "field.raw-source";
    public static final String WM_ORDER_ID_VIEW_FIELD = "field.wm-order-id-view";
    public static final String SOURCE_EVENT_AT_FIELD = "field.source-event-at";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private OdsMeituanMealReadModel() {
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
        FieldDefinition foodDoneStatus = new FieldDefinition(
                FOOD_DONE_STATUS_FIELD, "foodDoneStatus",
                FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition onTimeStatus = new FieldDefinition(
                ON_TIME_STATUS_FIELD, "onTimeStatus",
                FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition notOnTimeReasonType = new FieldDefinition(
                NOT_ON_TIME_REASON_TYPE_FIELD, "notOnTimeReasonType",
                FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition mealUpdatedAt = new FieldDefinition(
                MEAL_UPDATED_AT_FIELD, "mealUpdatedAt",
                FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition rawSource = new FieldDefinition(
                RAW_SOURCE_FIELD, "rawSource", FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition wmOrderIdView = new FieldDefinition(
                WM_ORDER_ID_VIEW_FIELD, "wmOrderIdView",
                FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition sourceEventAt = new FieldDefinition(
                SOURCE_EVENT_AT_FIELD, "sourceEventAt", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                orderId, callbackType, sourceAppId, poiCode,
                foodDoneStatus, onTimeStatus, notOnTimeReasonType, mealUpdatedAt,
                rawSource, wmOrderIdView, sourceEventAt);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsMeituanMealRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(ORDER_ID_FIELD, "order_id"),
                                Map.entry(CALLBACK_TYPE_FIELD, "callback_type"),
                                Map.entry(SOURCE_APP_ID_FIELD, "source_app_id"),
                                Map.entry(POI_CODE_FIELD, "poi_code"),
                                Map.entry(FOOD_DONE_STATUS_FIELD, "food_done_status"),
                                Map.entry(ON_TIME_STATUS_FIELD, "on_time_status"),
                                Map.entry(NOT_ON_TIME_REASON_TYPE_FIELD, "not_on_time_reason_type"),
                                Map.entry(MEAL_UPDATED_AT_FIELD, "meal_updated_at"),
                                Map.entry(RAW_SOURCE_FIELD, "raw_source"),
                                Map.entry(WM_ORDER_ID_VIEW_FIELD, "wm_order_id_view"),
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
                        Map.entry(FOOD_DONE_STATUS_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ON_TIME_STATUS_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(NOT_ON_TIME_REASON_TYPE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(MEAL_UPDATED_AT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(RAW_SOURCE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(WM_ORDER_ID_VIEW_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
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
                        "美团出餐 ODS 只读取 ods_meituan_meal 中的来源出餐观察："
                                + "855 与 969 是两次独立观察，不合并为同一履约状态；"
                                + "food_done_status / on_time_status 保留 855 原文，不映射标准出餐状态；"
                                + "not_on_time_reason_type 为空表示来源未提供原因，不是 0；"
                                + "update_time 暂按可空字段保留来源信息；"
                                + "969 的 source 与 wm_order_id_view 按原文保存，不做未经证实的枚举映射；"
                                + "不伪造支付、出餐完成时间或跨通知状态关系。")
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
                        FOOD_DONE_STATUS_FIELD, ON_TIME_STATUS_FIELD,
                        NOT_ON_TIME_REASON_TYPE_FIELD, MEAL_UPDATED_AT_FIELD,
                        RAW_SOURCE_FIELD, WM_ORDER_ID_VIEW_FIELD, SOURCE_EVENT_AT_FIELD),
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
