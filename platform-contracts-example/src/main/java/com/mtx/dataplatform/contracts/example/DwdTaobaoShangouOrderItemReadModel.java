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
 * 淘宝闪购订单商品明细 DWD Dataset：{@code dataset.example.dwd-taobao-shangou-order-item}。
 */
public final class DwdTaobaoShangouOrderItemReadModel {

    public static final String DATASET_ID = "dataset.example.dwd-taobao-shangou-order-item";
    public static final String CONTRACT_ID = "example.dwd-taobao-shangou-order-item";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "dwd-taobao-shangou-order-item-v1";
    public static final String LOGICAL_OBJECT_ID = DwdTaobaoShangouOrderItemRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "dwd-taobao-shangou-order-items.search";
    public static final String QUERY_VERSION = "v1";
    public static final String ORDER_ID_PARAMETER = "orderId";
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";
    public static final String ORDER_ID_FIELD = "field.order-id";
    public static final String ITEM_SEQ_FIELD = "field.item-seq";
    public static final String ITEM_LINE_KEY_FIELD = "field.item-line-key";
    public static final String PARENT_ITEM_LINE_KEY_FIELD = "field.parent-item-line-key";
    public static final String ITEM_TYPE_FIELD = "field.item-type";
    public static final String ITEM_TYPE_RULE_FIELD = "field.item-type-rule";
    public static final String ITEM_TYPE_EVIDENCE_FIELD = "field.item-type-evidence";
    public static final String QUANTITY_FIELD = "field.quantity";
    public static final String UNIT_PRICE_FIELD = "field.unit-price";
    public static final String LINE_AMOUNT_FIELD = "field.line-amount";
    public static final String USER_PAY_AMOUNT_FIELD = "field.user-pay-amount";
    public static final String OWNS_ORDER_AMOUNT_FIELD = "field.owns-order-amount";
    public static final String AMOUNT_UNIT_FIELD = "field.amount-unit";
    public static final String AMOUNT_SEMANTICS_FIELD = "field.amount-semantics";
    public static final String AMOUNT_EVIDENCE_FIELD = "field.amount-evidence";
    public static final String JOIN_RULE_FIELD = "field.join-rule";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    private DwdTaobaoShangouOrderItemReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderId = stringField(ORDER_ID_FIELD, "orderId", false);
        FieldDefinition itemSeq = new FieldDefinition(
                ITEM_SEQ_FIELD, "itemSeq", FieldDefinition.LogicalType.INTEGER, false, null, null);
        FieldDefinition itemLineKey = stringField(ITEM_LINE_KEY_FIELD, "itemLineKey", false);
        FieldDefinition parentItemLineKey = stringField(PARENT_ITEM_LINE_KEY_FIELD, "parentItemLineKey", true);
        FieldDefinition itemType = stringField(ITEM_TYPE_FIELD, "itemType", false);
        FieldDefinition itemTypeRule = stringField(ITEM_TYPE_RULE_FIELD, "itemTypeRule", false);
        FieldDefinition itemTypeEvidence = stringField(ITEM_TYPE_EVIDENCE_FIELD, "itemTypeEvidence", false);
        FieldDefinition quantity = decimalField(QUANTITY_FIELD, "quantity");
        FieldDefinition unitPrice = decimalField(UNIT_PRICE_FIELD, "unitPrice");
        FieldDefinition lineAmount = decimalField(LINE_AMOUNT_FIELD, "lineAmount");
        FieldDefinition userPayAmount = decimalField(USER_PAY_AMOUNT_FIELD, "userPayAmount");
        FieldDefinition ownsOrderAmount = new FieldDefinition(
                OWNS_ORDER_AMOUNT_FIELD, "ownsOrderAmount", FieldDefinition.LogicalType.BOOLEAN, false, null, null);
        FieldDefinition amountUnit = stringField(AMOUNT_UNIT_FIELD, "amountUnit", false);
        FieldDefinition amountSemantics = stringField(AMOUNT_SEMANTICS_FIELD, "amountSemantics", false);
        FieldDefinition amountEvidence = stringField(AMOUNT_EVIDENCE_FIELD, "amountEvidence", false);
        FieldDefinition joinRule = stringField(JOIN_RULE_FIELD, "joinRule", false);

        List<FieldDefinition> fields = List.of(
                orderId, itemSeq, itemLineKey, parentItemLineKey, itemType, itemTypeRule, itemTypeEvidence,
                quantity, unitPrice, lineAmount, userPayAmount, ownsOrderAmount,
                amountUnit, amountSemantics, amountEvidence, joinRule);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        DwdTaobaoShangouOrderItemRow.TABLE,
                        DwdTaobaoShangouOrderItemRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(ORDER_ID_FIELD, "order_id"),
                                Map.entry(ITEM_SEQ_FIELD, "item_seq"),
                                Map.entry(ITEM_LINE_KEY_FIELD, "item_line_key"),
                                Map.entry(PARENT_ITEM_LINE_KEY_FIELD, "parent_item_line_key"),
                                Map.entry(ITEM_TYPE_FIELD, "item_type"),
                                Map.entry(ITEM_TYPE_RULE_FIELD, "item_type_rule"),
                                Map.entry(ITEM_TYPE_EVIDENCE_FIELD, "item_type_evidence"),
                                Map.entry(QUANTITY_FIELD, "quantity"),
                                Map.entry(UNIT_PRICE_FIELD, "unit_price"),
                                Map.entry(LINE_AMOUNT_FIELD, "line_amount"),
                                Map.entry(USER_PAY_AMOUNT_FIELD, "user_pay_amount"),
                                Map.entry(OWNS_ORDER_AMOUNT_FIELD, "owns_order_amount"),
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
                        Map.entry(ITEM_SEQ_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ITEM_LINE_KEY_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PARENT_ITEM_LINE_KEY_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ITEM_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ITEM_TYPE_RULE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ITEM_TYPE_EVIDENCE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(QUANTITY_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(UNIT_PRICE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(LINE_AMOUNT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(USER_PAY_AMOUNT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(OWNS_ORDER_AMOUNT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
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
                        "淘宝闪购订单商品明细 DWD 只读取已发布 getOrder ODS 的 groups/items/foodGroup，"
                                + "并要求同 order_id 的已发布订单头。不读取 217 观察行，不读取退款 ODS。"
                                + "金额保存源 JSON number 十进制值，单位 SOURCE_JSON_NUMBER，官方单位 UNVERIFIED。"
                                + "PACKAGE_CHILD 不计入订单金额，line_amount 与 user_pay_amount 为 NULL。"
                                + "同一 Claim 可对应多行，查询按 orderId 返回该发布版本下全部展开行。")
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
                        ORDER_ID_FIELD, ITEM_SEQ_FIELD, ITEM_LINE_KEY_FIELD, PARENT_ITEM_LINE_KEY_FIELD,
                        ITEM_TYPE_FIELD, ITEM_TYPE_RULE_FIELD, ITEM_TYPE_EVIDENCE_FIELD,
                        QUANTITY_FIELD, UNIT_PRICE_FIELD, LINE_AMOUNT_FIELD, USER_PAY_AMOUNT_FIELD,
                        OWNS_ORDER_AMOUNT_FIELD, AMOUNT_UNIT_FIELD, AMOUNT_SEMANTICS_FIELD,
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

    private static FieldDefinition stringField(String fieldId, String name, boolean nullable) {
        return new FieldDefinition(fieldId, name, FieldDefinition.LogicalType.STRING, nullable, null, null);
    }

    private static FieldDefinition decimalField(String fieldId, String name) {
        return new FieldDefinition(
                fieldId, name, FieldDefinition.LogicalType.DECIMAL, true,
                DwdTaobaoShangouOrderItemRow.DECIMAL_PRECISION,
                DwdTaobaoShangouOrderItemRow.DECIMAL_SCALE);
    }
}
