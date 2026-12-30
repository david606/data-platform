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
 * 独立的淘宝闪购退款商品累计查询 ODS Dataset：{@code dataset.example.taobao-refund-food-query}。
 *
 * <p>查询能力最小：只开放 {@code order_id} 精确过滤。不把累计快照拆成逐笔退款事实。</p>
 */
public final class OdsTaobaoRefundFoodQueryReadModel {

    public static final String DATASET_ID = "dataset.example.taobao-refund-food-query";
    public static final String CONTRACT_ID = "example.taobao-refund-food-query";
    /**
     * dbb5a6b 把 Compatibility 文本从 33/35/39 扩到 23/25/33/35/37/39 后 Digest 变化，
     * 同一 {@code v1} 无法幂等登记。物理列未变，{@link #SCHEMA_VERSION} 保持 v1。
     */
    public static final String CONTRACT_VERSION = "v2";
    public static final String SCHEMA_VERSION = "ods-taobao-refund-food-query-v1";
    public static final String LOGICAL_OBJECT_ID = OdsTaobaoRefundFoodQueryRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "taobao-refund-food-queries.search";
    /**
     * 必须与 {@link #CONTRACT_VERSION} 同步。Query Definition 内嵌契约身份，
     * 契约升 v2 后同一 {@code queryVersion=v1} 会在 Data Service bootstrap 冲突。
     */
    public static final String QUERY_VERSION = "v2";
    public static final String PHYSICAL_OBJECT_NAME = OdsTaobaoRefundFoodQueryRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsTaobaoRefundFoodQueryRow.STORAGE_PROFILE_ID;

    public static final String ORDER_ID_PARAMETER = "orderId";
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";

    public static final String ORDER_ID_FIELD = "field.order-id";
    public static final String TRIGGER_NOTIFY_TYPE_FIELD = "field.trigger-notify-type";
    public static final String TRIGGER_SOURCE_EVENT_ID_FIELD = "field.trigger-source-event-id";
    public static final String ORDER_ANCHOR_SOURCE_EVENT_ID_FIELD = "field.order-anchor-source-event-id";
    public static final String QUERY_ACTION_FIELD = "field.query-action";
    public static final String QUERY_RESULT_SEQ_FIELD = "field.query-result-seq";
    public static final String QUERIED_AT_FIELD = "field.queried-at";
    public static final String GOODS_LIST_JSON_FIELD = "field.goods-list-json";
    public static final String QUERY_RESPONSE_JSON_FIELD = "field.query-response-json";
    public static final String RESULT_SUMMARY_FIELD = "field.result-summary";
    public static final String QUERY_TASK_ID_FIELD = "field.query-task-id";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private OdsTaobaoRefundFoodQueryReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition triggerNotifyType = new FieldDefinition(
                TRIGGER_NOTIFY_TYPE_FIELD, "triggerNotifyType",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition triggerSourceEventId = new FieldDefinition(
                TRIGGER_SOURCE_EVENT_ID_FIELD, "triggerSourceEventId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition orderAnchorSourceEventId = new FieldDefinition(
                ORDER_ANCHOR_SOURCE_EVENT_ID_FIELD, "orderAnchorSourceEventId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition queryAction = new FieldDefinition(
                QUERY_ACTION_FIELD, "queryAction", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition queryResultSeq = new FieldDefinition(
                QUERY_RESULT_SEQ_FIELD, "queryResultSeq",
                FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition queriedAt = new FieldDefinition(
                QUERIED_AT_FIELD, "queriedAt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition goodsListJson = new FieldDefinition(
                GOODS_LIST_JSON_FIELD, "goodsListJson",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition queryResponseJson = new FieldDefinition(
                QUERY_RESPONSE_JSON_FIELD, "queryResponseJson",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition resultSummary = new FieldDefinition(
                RESULT_SUMMARY_FIELD, "resultSummary",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition queryTaskId = new FieldDefinition(
                QUERY_TASK_ID_FIELD, "queryTaskId", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                orderId, triggerNotifyType, triggerSourceEventId, orderAnchorSourceEventId,
                queryAction, queryResultSeq, queriedAt, goodsListJson, queryResponseJson,
                resultSummary, queryTaskId);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsTaobaoRefundFoodQueryRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(ORDER_ID_FIELD, "order_id"),
                                Map.entry(TRIGGER_NOTIFY_TYPE_FIELD, "trigger_notify_type"),
                                Map.entry(TRIGGER_SOURCE_EVENT_ID_FIELD, "trigger_source_event_id"),
                                Map.entry(ORDER_ANCHOR_SOURCE_EVENT_ID_FIELD, "order_anchor_source_event_id"),
                                Map.entry(QUERY_ACTION_FIELD, "query_action"),
                                Map.entry(QUERY_RESULT_SEQ_FIELD, "query_result_seq"),
                                Map.entry(QUERIED_AT_FIELD, "queried_at"),
                                Map.entry(GOODS_LIST_JSON_FIELD, "goods_list_json"),
                                Map.entry(QUERY_RESPONSE_JSON_FIELD, "query_response_json"),
                                Map.entry(RESULT_SUMMARY_FIELD, "result_summary"),
                                Map.entry(QUERY_TASK_ID_FIELD, "task_id")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(ORDER_ID_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(TRIGGER_NOTIFY_TYPE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(TRIGGER_SOURCE_EVENT_ID_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_ANCHOR_SOURCE_EVENT_ID_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(QUERY_ACTION_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(QUERY_RESULT_SEQ_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(QUERIED_AT_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(GOODS_LIST_JSON_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(QUERY_RESPONSE_JSON_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(RESULT_SUMMARY_FIELD,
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
                        "淘宝闪购退款商品累计查询 ODS 只读取 ods_taobao_refund_food_query："
                                + "order_id 来自退款通知 message.orderId；"
                                + "trigger_notify_type 为 23/25/33/35/37/39；"
                                + "order_anchor_source_event_id 关联同订单已持久化的 217；"
                                + "goods_list_json 保存响应中的 goodsList 原文节点；"
                                + "不推导逐笔退款事实，不覆盖 217 或 getOrder ODS。")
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
                        ORDER_ID_FIELD, TRIGGER_NOTIFY_TYPE_FIELD, TRIGGER_SOURCE_EVENT_ID_FIELD,
                        ORDER_ANCHOR_SOURCE_EVENT_ID_FIELD, QUERY_ACTION_FIELD, QUERY_RESULT_SEQ_FIELD,
                        QUERIED_AT_FIELD, GOODS_LIST_JSON_FIELD, QUERY_RESPONSE_JSON_FIELD,
                        RESULT_SUMMARY_FIELD, QUERY_TASK_ID_FIELD),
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
