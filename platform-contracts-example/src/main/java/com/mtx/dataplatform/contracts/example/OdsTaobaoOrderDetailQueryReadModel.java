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
 * 独立的淘宝闪购订单详情查询 ODS Dataset：{@code dataset.example.taobao-order-detail-query}。
 *
 * <p>查询能力最小：只开放 {@code order_id} 精确过滤。不把 getOrder 原文拆成未核验业务字段。</p>
 */
public final class OdsTaobaoOrderDetailQueryReadModel {

    public static final String DATASET_ID = "dataset.example.taobao-order-detail-query";
    public static final String CONTRACT_ID = "example.taobao-order-detail-query";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-taobao-order-detail-query-v1";
    public static final String LOGICAL_OBJECT_ID = OdsTaobaoOrderDetailQueryRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "taobao-order-detail-queries.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = OdsTaobaoOrderDetailQueryRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsTaobaoOrderDetailQueryRow.STORAGE_PROFILE_ID;

    public static final String ORDER_ID_PARAMETER = "orderId";
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";

    public static final String ORDER_ID_FIELD = "field.order-id";
    public static final String TRIGGER_SOURCE_EVENT_ID_FIELD = "field.trigger-source-event-id";
    public static final String TRIGGER_REQUEST_ID_FIELD = "field.trigger-request-id";
    public static final String SOURCE_APP_ID_FIELD = "field.source-app-id";
    public static final String QUERY_ACTION_FIELD = "field.query-action";
    public static final String QUERIED_AT_FIELD = "field.queried-at";
    public static final String QUERY_HTTP_STATUS_FIELD = "field.query-http-status";
    public static final String QUERY_RESPONSE_JSON_FIELD = "field.query-response-json";
    public static final String QUERY_TASK_ID_FIELD = "field.query-task-id";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private OdsTaobaoOrderDetailQueryReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition triggerSourceEventId = new FieldDefinition(
                TRIGGER_SOURCE_EVENT_ID_FIELD, "triggerSourceEventId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition triggerRequestId = new FieldDefinition(
                TRIGGER_REQUEST_ID_FIELD, "triggerRequestId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceAppId = new FieldDefinition(
                SOURCE_APP_ID_FIELD, "sourceAppId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition queryAction = new FieldDefinition(
                QUERY_ACTION_FIELD, "queryAction", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition queriedAt = new FieldDefinition(
                QUERIED_AT_FIELD, "queriedAt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition queryHttpStatus = new FieldDefinition(
                QUERY_HTTP_STATUS_FIELD, "queryHttpStatus",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition queryResponseJson = new FieldDefinition(
                QUERY_RESPONSE_JSON_FIELD, "queryResponseJson",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition queryTaskId = new FieldDefinition(
                QUERY_TASK_ID_FIELD, "queryTaskId", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                orderId, triggerSourceEventId, triggerRequestId, sourceAppId, queryAction,
                queriedAt, queryHttpStatus, queryResponseJson, queryTaskId);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsTaobaoOrderDetailQueryRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(ORDER_ID_FIELD, "order_id"),
                                Map.entry(TRIGGER_SOURCE_EVENT_ID_FIELD, "trigger_source_event_id"),
                                Map.entry(TRIGGER_REQUEST_ID_FIELD, "trigger_request_id"),
                                Map.entry(SOURCE_APP_ID_FIELD, "source_app_id"),
                                Map.entry(QUERY_ACTION_FIELD, "query_action"),
                                Map.entry(QUERIED_AT_FIELD, "queried_at"),
                                Map.entry(QUERY_HTTP_STATUS_FIELD, "query_http_status"),
                                Map.entry(QUERY_RESPONSE_JSON_FIELD, "query_response_json"),
                                Map.entry(QUERY_TASK_ID_FIELD, "task_id")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(ORDER_ID_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(TRIGGER_SOURCE_EVENT_ID_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(TRIGGER_REQUEST_ID_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_APP_ID_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(QUERY_ACTION_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(QUERIED_AT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(QUERY_HTTP_STATUS_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(QUERY_RESPONSE_JSON_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(QUERY_TASK_ID_FIELD,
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
                        "淘宝闪购订单详情查询 ODS 只读取 ods_taobao_order_detail_query 中的 getOrder 原文观察："
                                + "order_id 来自触发 217 事件的 message.id；"
                                + "trigger_source_event_id 关联该次 217 入站；"
                                + "task_id 是查询任务标识；"
                                + "query_response_json 保存查询响应原文，不拆未核验的淘宝业务字段；"
                                + "不覆盖 217 观察表，不推导订单状态、支付或商品事实。")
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
                        ORDER_ID_FIELD, TRIGGER_SOURCE_EVENT_ID_FIELD, TRIGGER_REQUEST_ID_FIELD,
                        SOURCE_APP_ID_FIELD, QUERY_ACTION_FIELD, QUERIED_AT_FIELD,
                        QUERY_HTTP_STATUS_FIELD, QUERY_RESPONSE_JSON_FIELD, QUERY_TASK_ID_FIELD),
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
