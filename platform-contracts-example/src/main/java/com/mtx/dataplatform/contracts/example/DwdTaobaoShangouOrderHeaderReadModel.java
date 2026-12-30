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
 * 淘宝闪购订单头 DWD Dataset：{@code dataset.example.dwd-taobao-shangou-order-header}。
 */
public final class DwdTaobaoShangouOrderHeaderReadModel {

    public static final String DATASET_ID = "dataset.example.dwd-taobao-shangou-order-header";
    public static final String CONTRACT_ID = "example.dwd-taobao-shangou-order-header";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "dwd-taobao-shangou-order-header-v1";
    public static final String LOGICAL_OBJECT_ID = DwdTaobaoShangouOrderHeaderRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "dwd-taobao-shangou-order-headers.search";
    public static final String QUERY_VERSION = "v1";
    public static final String ORDER_ID_PARAMETER = "orderId";
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";
    public static final String ORDER_ID_FIELD = "field.order-id";
    public static final String SHOP_ID_FIELD = "field.shop-id";
    public static final String SOURCE_APP_ID_FIELD = "field.source-app-id";
    public static final String RAW_ORDER_STATUS_FIELD = "field.raw-order-status";
    public static final String STATUS_MAPPING_RULE_FIELD = "field.status-mapping-rule";
    public static final String STATUS_MAPPING_EVIDENCE_FIELD = "field.status-mapping-evidence";
    public static final String TOTAL_PRICE_CENT_FIELD = "field.total-price-cent";
    public static final String AMOUNT_UNIT_FIELD = "field.amount-unit";
    public static final String AMOUNT_SEMANTICS_FIELD = "field.amount-semantics";
    public static final String AMOUNT_EVIDENCE_FIELD = "field.amount-evidence";
    public static final String JOIN_RULE_FIELD = "field.join-rule";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private DwdTaobaoShangouOrderHeaderReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition shopId = new FieldDefinition(
                SHOP_ID_FIELD, "shopId", FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition sourceAppId = new FieldDefinition(
                SOURCE_APP_ID_FIELD, "sourceAppId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition rawOrderStatus = new FieldDefinition(
                RAW_ORDER_STATUS_FIELD, "rawOrderStatus", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition statusMappingRule = new FieldDefinition(
                STATUS_MAPPING_RULE_FIELD, "statusMappingRule", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition statusMappingEvidence = new FieldDefinition(
                STATUS_MAPPING_EVIDENCE_FIELD, "statusMappingEvidence",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition totalPriceCent = new FieldDefinition(
                TOTAL_PRICE_CENT_FIELD, "totalPriceCent", FieldDefinition.LogicalType.LONG, false, null, null);
        FieldDefinition amountUnit = new FieldDefinition(
                AMOUNT_UNIT_FIELD, "amountUnit", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition amountSemantics = new FieldDefinition(
                AMOUNT_SEMANTICS_FIELD, "amountSemantics", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition amountEvidence = new FieldDefinition(
                AMOUNT_EVIDENCE_FIELD, "amountEvidence", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition joinRule = new FieldDefinition(
                JOIN_RULE_FIELD, "joinRule", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                orderId, shopId, sourceAppId, rawOrderStatus, statusMappingRule, statusMappingEvidence,
                totalPriceCent, amountUnit, amountSemantics, amountEvidence, joinRule);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        DwdTaobaoShangouOrderHeaderRow.TABLE,
                        DwdTaobaoShangouOrderHeaderRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(ORDER_ID_FIELD, "order_id"),
                                Map.entry(SHOP_ID_FIELD, "shop_id"),
                                Map.entry(SOURCE_APP_ID_FIELD, "source_app_id"),
                                Map.entry(RAW_ORDER_STATUS_FIELD, "raw_order_status"),
                                Map.entry(STATUS_MAPPING_RULE_FIELD, "status_mapping_rule"),
                                Map.entry(STATUS_MAPPING_EVIDENCE_FIELD, "status_mapping_evidence"),
                                Map.entry(TOTAL_PRICE_CENT_FIELD, "total_price_cent"),
                                Map.entry(AMOUNT_UNIT_FIELD, "amount_unit"),
                                Map.entry(AMOUNT_SEMANTICS_FIELD, "amount_semantics"),
                                Map.entry(AMOUNT_EVIDENCE_FIELD, "amount_evidence"),
                                Map.entry(JOIN_RULE_FIELD, "join_rule")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(ORDER_ID_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(SHOP_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_APP_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(RAW_ORDER_STATUS_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(STATUS_MAPPING_RULE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(STATUS_MAPPING_EVIDENCE_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(TOTAL_PRICE_CENT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(AMOUNT_UNIT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(AMOUNT_SEMANTICS_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(AMOUNT_EVIDENCE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(JOIN_RULE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())))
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
                        "淘宝闪购订单头 DWD 只读取已发布 217 锚点与已发布 getOrder 按 order_id 全等关联后的订单头："
                                + "raw_order_status 是 getOrder.status 原文，映射规则 GETORDER_STATUS_PASSTHROUGH，"
                                + "官方状态语义 UNVERIFIED；total_price_cent 是 getOrder.totalPrice 整数，单位记为分但官方单位 UNVERIFIED，"
                                + "不是清算到账；shop_id 允许为空；缺少 217 或有效详情不得生成行。")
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
                        ORDER_ID_FIELD, SHOP_ID_FIELD, SOURCE_APP_ID_FIELD,
                        RAW_ORDER_STATUS_FIELD, STATUS_MAPPING_RULE_FIELD, STATUS_MAPPING_EVIDENCE_FIELD,
                        TOTAL_PRICE_CENT_FIELD, AMOUNT_UNIT_FIELD, AMOUNT_SEMANTICS_FIELD,
                        AMOUNT_EVIDENCE_FIELD, JOIN_RULE_FIELD),
                List.of(new QueryDefinition.ParameterDefinition(
                        ORDER_ID_PARAMETER, FieldDefinition.LogicalType.STRING, false, 128, null)),
                List.of(new QueryDefinition.FilterTemplate(
                        ORDER_ID_EQUALS_TEMPLATE, ORDER_ID_FIELD,
                        QueryCapability.FilterOperator.EQUALS, ORDER_ID_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
