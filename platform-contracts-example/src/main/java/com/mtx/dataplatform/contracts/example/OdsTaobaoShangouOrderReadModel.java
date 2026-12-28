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
 * 独立的淘宝闪购 217 ODS Dataset：{@code dataset.example.taobao-shangou-order}。
 *
 * <p>查询能力刻意最小：只开放 {@code order_id} 的精确过滤。
 * 本层不把 217 观察映射为标准订单状态。</p>
 */
public final class OdsTaobaoShangouOrderReadModel {

    public static final String DATASET_ID = "dataset.example.taobao-shangou-order";
    public static final String CONTRACT_ID = "example.taobao-shangou-order";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-taobao-shangou-order-v1";
    public static final String LOGICAL_OBJECT_ID = OdsTaobaoShangouOrderRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "taobao-shangou-orders.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = OdsTaobaoShangouOrderRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsTaobaoShangouOrderRow.STORAGE_PROFILE_ID;

    public static final String ORDER_ID_PARAMETER = "orderId";
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";

    public static final String ORDER_ID_FIELD = "field.order-id";
    public static final String CALLBACK_TYPE_FIELD = "field.callback-type";
    public static final String SOURCE_APP_ID_FIELD = "field.source-app-id";
    public static final String SHOP_ID_FIELD = "field.shop-id";
    public static final String REQUEST_ID_FIELD = "field.request-id";
    public static final String SOURCE_EVENT_AT_FIELD = "field.source-event-at";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private OdsTaobaoShangouOrderReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition callbackType = new FieldDefinition(
                CALLBACK_TYPE_FIELD, "callbackType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceAppId = new FieldDefinition(
                SOURCE_APP_ID_FIELD, "sourceAppId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition shopId = new FieldDefinition(
                SHOP_ID_FIELD, "shopId", FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition requestId = new FieldDefinition(
                REQUEST_ID_FIELD, "requestId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceEventAt = new FieldDefinition(
                SOURCE_EVENT_AT_FIELD, "sourceEventAt", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                orderId, callbackType, sourceAppId, shopId, requestId, sourceEventAt);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsTaobaoShangouOrderRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(ORDER_ID_FIELD, "order_id"),
                                Map.entry(CALLBACK_TYPE_FIELD, "callback_type"),
                                Map.entry(SOURCE_APP_ID_FIELD, "source_app_id"),
                                Map.entry(SHOP_ID_FIELD, "shop_id"),
                                Map.entry(REQUEST_ID_FIELD, "request_id"),
                                Map.entry(SOURCE_EVENT_AT_FIELD, "source_event_at")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(ORDER_ID_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(CALLBACK_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_APP_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SHOP_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(REQUEST_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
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
                        "淘宝闪购 217 ODS 只读取 ods_taobao_shangou_order 中的来源订单生效观察："
                                + "订单号取 message.id，不取 message.orderId；"
                                + "shop_id 缺失表示来源未提供门店，不是默认门店；"
                                + "不推导订单状态、不补查订单详情、不生成支付或商品事实。")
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
                        ORDER_ID_FIELD, CALLBACK_TYPE_FIELD, SOURCE_APP_ID_FIELD,
                        SHOP_ID_FIELD, REQUEST_ID_FIELD, SOURCE_EVENT_AT_FIELD),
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
