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
 * 富友候选订单头 DWD Dataset：{@code dataset.example.dwd-fuiou-candidate-order-header}。
 *
 * <p>只开放按 {@code orderNo} 精确过滤。Pointer 默认只暴露当前发布版本。
 * 堂食语义 UNCONFIRMED，不是已确认堂食订单。</p>
 */
public final class DwdFuiouCandidateOrderHeaderReadModel {

    public static final String DATASET_ID = "dataset.example.dwd-fuiou-candidate-order-header";
    public static final String CONTRACT_ID = "example.dwd-fuiou-candidate-order-header";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "dwd-fuiou-candidate-order-header-v1";
    public static final String LOGICAL_OBJECT_ID = DwdFuiouCandidateOrderHeaderRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "dwd-fuiou-candidate-order-headers.search";
    public static final String QUERY_VERSION = "v1";
    public static final String ORDER_NO_PARAMETER = "orderNo";
    public static final String ORDER_NO_EQUALS_TEMPLATE = "order-no-equals";
    public static final String ORDER_NO_FIELD = "field.order-no";
    public static final String SHOP_ID_FIELD = "field.shop-id";
    public static final String MCHNT_CD_FIELD = "field.mchnt-cd";
    public static final String SOURCE_ORDER_TYPE_FIELD = "field.source-order-type";
    public static final String CHANNEL_TYPE_FIELD = "field.channel-type";
    public static final String PUSH_TYPE_FIELD = "field.push-type";
    public static final String RAW_ORDER_STATE_FIELD = "field.raw-order-state";
    public static final String ORDER_AMT_FIELD = "field.order-amt";
    public static final String PAY_AMT_FIELD = "field.pay-amt";
    public static final String AMOUNT_UNIT_FIELD = "field.amount-unit";
    public static final String CRT_TM_FIELD = "field.crt-tm";
    public static final String TIME_EPOCH_FIELD = "field.time-epoch";
    public static final String DINE_IN_RULE_FIELD = "field.dine-in-rule";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private DwdFuiouCandidateOrderHeaderReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderNo = new FieldDefinition(
                ORDER_NO_FIELD, "orderNo", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition shopId = new FieldDefinition(
                SHOP_ID_FIELD, "shopId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition mchntCd = new FieldDefinition(
                MCHNT_CD_FIELD, "mchntCd", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourceOrderType = new FieldDefinition(
                SOURCE_ORDER_TYPE_FIELD, "sourceOrderType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition channelType = new FieldDefinition(
                CHANNEL_TYPE_FIELD, "channelType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition pushType = new FieldDefinition(
                PUSH_TYPE_FIELD, "pushType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition rawOrderState = new FieldDefinition(
                RAW_ORDER_STATE_FIELD, "rawOrderState", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition orderAmt = new FieldDefinition(
                ORDER_AMT_FIELD, "orderAmt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition payAmt = new FieldDefinition(
                PAY_AMT_FIELD, "payAmt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition amountUnit = new FieldDefinition(
                AMOUNT_UNIT_FIELD, "amountUnit", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition crtTm = new FieldDefinition(
                CRT_TM_FIELD, "crtTm", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition timeEpoch = new FieldDefinition(
                TIME_EPOCH_FIELD, "timeEpoch", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition dineInRule = new FieldDefinition(
                DINE_IN_RULE_FIELD, "dineInRule", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                orderNo, shopId, mchntCd, sourceOrderType, channelType, pushType, rawOrderState,
                orderAmt, payAmt, amountUnit, crtTm, timeEpoch, dineInRule);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        DwdFuiouCandidateOrderHeaderRow.TABLE,
                        DwdFuiouCandidateOrderHeaderRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(ORDER_NO_FIELD, "order_no"),
                                Map.entry(SHOP_ID_FIELD, "shop_id"),
                                Map.entry(MCHNT_CD_FIELD, "mchnt_cd"),
                                Map.entry(SOURCE_ORDER_TYPE_FIELD, "source_order_type"),
                                Map.entry(CHANNEL_TYPE_FIELD, "channel_type"),
                                Map.entry(PUSH_TYPE_FIELD, "push_type"),
                                Map.entry(RAW_ORDER_STATE_FIELD, "raw_order_state"),
                                Map.entry(ORDER_AMT_FIELD, "order_amt"),
                                Map.entry(PAY_AMT_FIELD, "pay_amt"),
                                Map.entry(AMOUNT_UNIT_FIELD, "amount_unit"),
                                Map.entry(CRT_TM_FIELD, "crt_tm"),
                                Map.entry(TIME_EPOCH_FIELD, "time_epoch"),
                                Map.entry(DINE_IN_RULE_FIELD, "dine_in_rule")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(ORDER_NO_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(SHOP_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(MCHNT_CD_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_ORDER_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(CHANNEL_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PUSH_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(RAW_ORDER_STATE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_AMT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PAY_AMT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(AMOUNT_UNIT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(CRT_TM_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(TIME_EPOCH_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(DINE_IN_RULE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())))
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
                        "富友候选订单头 DWD 只读取已发布订单推送 ODS 且 orderType=01 的观察："
                                + "规则 FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01；orderType=02/03 排除，其它值拒绝；"
                                + "amount_unit 与 time_epoch 固定 UNCONFIRMED；堂食语义 UNCONFIRMED，"
                                + "不得描述为已确认堂食订单；不合并 03、不做支付关联或金额换算。")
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
                        ORDER_NO_FIELD, SHOP_ID_FIELD, MCHNT_CD_FIELD, SOURCE_ORDER_TYPE_FIELD,
                        CHANNEL_TYPE_FIELD, PUSH_TYPE_FIELD, RAW_ORDER_STATE_FIELD,
                        ORDER_AMT_FIELD, PAY_AMT_FIELD, AMOUNT_UNIT_FIELD,
                        CRT_TM_FIELD, TIME_EPOCH_FIELD, DINE_IN_RULE_FIELD),
                List.of(new QueryDefinition.ParameterDefinition(
                        ORDER_NO_PARAMETER, FieldDefinition.LogicalType.STRING, false, 128, null)),
                List.of(new QueryDefinition.FilterTemplate(
                        ORDER_NO_EQUALS_TEMPLATE, ORDER_NO_FIELD,
                        QueryCapability.FilterOperator.EQUALS, ORDER_NO_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
