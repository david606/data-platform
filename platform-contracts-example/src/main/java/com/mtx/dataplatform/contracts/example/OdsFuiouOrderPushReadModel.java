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
 * 独立的富友订单推送观察 ODS Dataset：{@code dataset.example.fuiou-order-push}。
 *
 * <p>查询能力刻意最小：只开放 {@code order_no} 的精确过滤。
 * 本层不把 {@code orderType} 映射为堂食、外卖或收银，也不合并支付推送。
 * 金额与时间保存原文，单位与纪元未确认。</p>
 */
public final class OdsFuiouOrderPushReadModel {

    public static final String DATASET_ID = "dataset.example.fuiou-order-push";
    public static final String CONTRACT_ID = "example.fuiou-order-push";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-fuiou-order-push-v2";
    public static final String LOGICAL_OBJECT_ID = OdsFuiouOrderPushRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "fuiou-order-pushes.search";
    public static final String QUERY_VERSION = "v2";
    public static final String PHYSICAL_OBJECT_NAME = OdsFuiouOrderPushRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsFuiouOrderPushRow.STORAGE_PROFILE_ID;

    public static final String ORDER_NO_PARAMETER = "orderNo";
    public static final String ORDER_NO_EQUALS_TEMPLATE = "order-no-equals";

    public static final String ORDER_NO_FIELD = "field.order-no";
    public static final String ORDER_TYPE_FIELD = "field.order-type";
    public static final String PUSH_TYPE_FIELD = "field.push-type";
    public static final String REC_UPD_TM_FIELD = "field.rec-upd-tm";
    public static final String MCHNT_CD_FIELD = "field.mchnt-cd";
    public static final String SHOP_ID_FIELD = "field.shop-id";
    public static final String ORDER_STATE_FIELD = "field.order-state";
    public static final String ORDER_AMT_FIELD = "field.order-amt";
    public static final String PAY_AMT_FIELD = "field.pay-amt";
    public static final String CRT_TM_FIELD = "field.crt-tm";
    public static final String CHANNEL_TYPE_FIELD = "field.channel-type";
    public static final String PAY_SSN_FIELD = "field.pay-ssn";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private OdsFuiouOrderPushReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderNo = new FieldDefinition(
                ORDER_NO_FIELD, "orderNo", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition orderType = new FieldDefinition(
                ORDER_TYPE_FIELD, "orderType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition pushType = new FieldDefinition(
                PUSH_TYPE_FIELD, "pushType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition recUpdTm = new FieldDefinition(
                REC_UPD_TM_FIELD, "recUpdTm", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition mchntCd = new FieldDefinition(
                MCHNT_CD_FIELD, "mchntCd", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition shopId = new FieldDefinition(
                SHOP_ID_FIELD, "shopId", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition orderState = new FieldDefinition(
                ORDER_STATE_FIELD, "orderState", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition orderAmt = new FieldDefinition(
                ORDER_AMT_FIELD, "orderAmt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition payAmt = new FieldDefinition(
                PAY_AMT_FIELD, "payAmt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition crtTm = new FieldDefinition(
                CRT_TM_FIELD, "crtTm", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition channelType = new FieldDefinition(
                CHANNEL_TYPE_FIELD, "channelType", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition paySsn = new FieldDefinition(
                PAY_SSN_FIELD, "paySsn", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                orderNo, orderType, pushType, recUpdTm, mchntCd,
                shopId, orderState, orderAmt, payAmt, crtTm, channelType, paySsn);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsFuiouOrderPushRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(ORDER_NO_FIELD, "order_no"),
                                Map.entry(ORDER_TYPE_FIELD, "order_type"),
                                Map.entry(PUSH_TYPE_FIELD, "push_type"),
                                Map.entry(REC_UPD_TM_FIELD, "rec_upd_tm"),
                                Map.entry(MCHNT_CD_FIELD, "mchnt_cd"),
                                Map.entry(SHOP_ID_FIELD, "shop_id"),
                                Map.entry(ORDER_STATE_FIELD, "order_state"),
                                Map.entry(ORDER_AMT_FIELD, "order_amt"),
                                Map.entry(PAY_AMT_FIELD, "pay_amt"),
                                Map.entry(CRT_TM_FIELD, "crt_tm"),
                                Map.entry(CHANNEL_TYPE_FIELD, "channel_type"),
                                Map.entry(PAY_SSN_FIELD, "pay_ssn")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(ORDER_NO_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(ORDER_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PUSH_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(REC_UPD_TM_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(MCHNT_CD_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SHOP_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_STATE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_AMT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PAY_AMT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(CRT_TM_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(CHANNEL_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PAY_SSN_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())))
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
                        "富友订单推送观察 ODS 只读取 ods_fuiou_order_push 中的来源订单推送观察："
                                + "orderType 保存 01/02/03 等报文原始值，不映射堂食、外卖或收银；"
                                + "pushType 保存 1/3 等报文原始值；金额与时间保存数字原文，单位与纪元 UNCONFIRMED；"
                                + "不复制完整 structured.order；不合并支付推送，不推导统一订单状态。")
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
                        ORDER_NO_FIELD, ORDER_TYPE_FIELD, PUSH_TYPE_FIELD, REC_UPD_TM_FIELD, MCHNT_CD_FIELD,
                        SHOP_ID_FIELD, ORDER_STATE_FIELD, ORDER_AMT_FIELD, PAY_AMT_FIELD,
                        CRT_TM_FIELD, CHANNEL_TYPE_FIELD, PAY_SSN_FIELD),
                List.of(
                        new QueryDefinition.ParameterDefinition(
                                ORDER_NO_PARAMETER, FieldDefinition.LogicalType.STRING, false, 128, null)),
                List.of(
                        new QueryDefinition.FilterTemplate(
                                ORDER_NO_EQUALS_TEMPLATE, ORDER_NO_FIELD,
                                QueryCapability.FilterOperator.EQUALS, ORDER_NO_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
