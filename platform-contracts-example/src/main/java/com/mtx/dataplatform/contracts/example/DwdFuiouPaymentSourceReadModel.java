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
 * 富友支付来源事实 Dataset。查询开放 paySsn 精确过滤，以及 orderNo 弱关联精确过滤。
 */
public final class DwdFuiouPaymentSourceReadModel {

    public static final String DATASET_ID = "dataset.example.dwd-fuiou-payment-source";
    public static final String CONTRACT_ID = "example.dwd-fuiou-payment-source";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "dwd-fuiou-payment-source-v1";
    public static final String LOGICAL_OBJECT_ID = DwdFuiouPaymentSourceRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "dwd-fuiou-payment-sources.search";
    public static final String WEAK_ORDER_QUERY_ID = "dwd-fuiou-payment-sources.weak-order.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PAY_SSN_PARAMETER = "paySsn";
    public static final String ORDER_NO_PARAMETER = "orderNo";
    public static final String PAY_SSN_EQUALS_TEMPLATE = "pay-ssn-equals";
    public static final String ORDER_NO_EQUALS_TEMPLATE = "order-no-equals-weak";
    public static final String PAY_SSN_FIELD = "field.pay-ssn";
    public static final String PAY_TM_FIELD = "field.pay-tm";
    public static final String MCHNT_CD_FIELD = "field.mchnt-cd";
    public static final String PAY_STATE_FIELD = "field.pay-state";
    public static final String FY_SETTLE_FIELD = "field.fy-settle";
    public static final String PAY_AMT_FIELD = "field.pay-amt";
    public static final String ORDER_NO_FIELD = "field.order-no";
    public static final String ORDER_ASSOCIATION_KIND_FIELD = "field.order-association-kind";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private DwdFuiouPaymentSourceReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition paySsn = new FieldDefinition(
                PAY_SSN_FIELD, "paySsn", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition payTm = new FieldDefinition(
                PAY_TM_FIELD, "payTm", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition mchntCd = new FieldDefinition(
                MCHNT_CD_FIELD, "mchntCd", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition payState = new FieldDefinition(
                PAY_STATE_FIELD, "payState", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition fySettle = new FieldDefinition(
                FY_SETTLE_FIELD, "fySettle", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition payAmt = new FieldDefinition(
                PAY_AMT_FIELD, "payAmt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition orderNo = new FieldDefinition(
                ORDER_NO_FIELD, "orderNo", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition associationKind = new FieldDefinition(
                ORDER_ASSOCIATION_KIND_FIELD, "orderAssociationKind",
                FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                paySsn, payTm, mchntCd, payState, fySettle, payAmt, orderNo, associationKind);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        DwdFuiouPaymentSourceRow.TABLE,
                        DwdFuiouPaymentSourceRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(PAY_SSN_FIELD, "pay_ssn"),
                                Map.entry(PAY_TM_FIELD, "pay_tm"),
                                Map.entry(MCHNT_CD_FIELD, "mchnt_cd"),
                                Map.entry(PAY_STATE_FIELD, "pay_state"),
                                Map.entry(FY_SETTLE_FIELD, "fy_settle"),
                                Map.entry(PAY_AMT_FIELD, "pay_amt"),
                                Map.entry(ORDER_NO_FIELD, "order_no"),
                                Map.entry(ORDER_ASSOCIATION_KIND_FIELD, "order_association_kind")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(PAY_SSN_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(PAY_TM_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(MCHNT_CD_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PAY_STATE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(FY_SETTLE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PAY_AMT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_NO_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(ORDER_ASSOCIATION_KIND_FIELD,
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
                        "富友支付来源事实只读取 dwd_fuiou_payment_source："
                                + "payState=1 是来源支付成功观察，不是清算到账；"
                                + "orderNo 精确过滤是弱关联，不是可靠订单关联；"
                                + "不修改支付 ODS Pointer。")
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
        return query(QUERY_ID, PAY_SSN_PARAMETER, PAY_SSN_FIELD, PAY_SSN_EQUALS_TEMPLATE);
    }

    public static QueryDefinition weakOrderQueryDefinition() {
        return query(WEAK_ORDER_QUERY_ID, ORDER_NO_PARAMETER, ORDER_NO_FIELD, ORDER_NO_EQUALS_TEMPLATE);
    }

    private static QueryDefinition query(
            String queryId, String parameter, String field, String template) {
        DatasetReadContractIdentity identity = datasetReadContract().identity();
        return new QueryDefinition(
                queryId,
                QUERY_VERSION,
                identity,
                LOGICAL_OBJECT_ID,
                List.of(PAY_SSN_FIELD, PAY_TM_FIELD, MCHNT_CD_FIELD, PAY_STATE_FIELD,
                        FY_SETTLE_FIELD, PAY_AMT_FIELD, ORDER_NO_FIELD, ORDER_ASSOCIATION_KIND_FIELD),
                List.of(new QueryDefinition.ParameterDefinition(
                        parameter, FieldDefinition.LogicalType.STRING, false, 128, null)),
                List.of(new QueryDefinition.FilterTemplate(
                        template, field, QueryCapability.FilterOperator.EQUALS, parameter)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
