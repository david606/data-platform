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
 * 独立的富友支付推送观察 ODS Dataset：{@code dataset.example.fuiou-payment-push}。
 *
 * <p>查询只开放 {@code paySsn} 精确过滤。不推导支付事实，不关联订单 Dataset。</p>
 */
public final class OdsFuiouPaymentPushReadModel {

    public static final String DATASET_ID = "dataset.example.fuiou-payment-push";
    public static final String CONTRACT_ID = "example.fuiou-payment-push";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-fuiou-payment-push-v1";
    public static final String LOGICAL_OBJECT_ID = OdsFuiouPaymentPushRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "fuiou-payment-pushes.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = OdsFuiouPaymentPushRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsFuiouPaymentPushRow.STORAGE_PROFILE_ID;

    public static final String PAY_SSN_PARAMETER = "paySsn";
    public static final String PAY_SSN_EQUALS_TEMPLATE = "pay-ssn-equals";

    public static final String PAY_SSN_FIELD = "field.pay-ssn";
    public static final String PAY_TM_FIELD = "field.pay-tm";
    public static final String MCHNT_CD_FIELD = "field.mchnt-cd";
    public static final String PAY_STATE_FIELD = "field.pay-state";
    public static final String SOURCE_PAY_SSN_FIELD = "field.source-pay-ssn";
    public static final String FY_SETTLE_FIELD = "field.fy-settle";
    public static final String PAY_AMT_FIELD = "field.pay-amt";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private OdsFuiouPaymentPushReadModel() {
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
        FieldDefinition sourcePaySsn = new FieldDefinition(
                SOURCE_PAY_SSN_FIELD, "sourcePaySsn", FieldDefinition.LogicalType.STRING, true, null, null);
        FieldDefinition fySettle = new FieldDefinition(
                FY_SETTLE_FIELD, "fySettle", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition payAmt = new FieldDefinition(
                PAY_AMT_FIELD, "payAmt", FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                paySsn, payTm, mchntCd, payState, sourcePaySsn, fySettle, payAmt);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsFuiouPaymentPushRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(PAY_SSN_FIELD, "pay_ssn"),
                                Map.entry(PAY_TM_FIELD, "pay_tm"),
                                Map.entry(MCHNT_CD_FIELD, "mchnt_cd"),
                                Map.entry(PAY_STATE_FIELD, "pay_state"),
                                Map.entry(SOURCE_PAY_SSN_FIELD, "source_pay_ssn"),
                                Map.entry(FY_SETTLE_FIELD, "fy_settle"),
                                Map.entry(PAY_AMT_FIELD, "pay_amt")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(PAY_SSN_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(PAY_TM_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(MCHNT_CD_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PAY_STATE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(SOURCE_PAY_SSN_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(FY_SETTLE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(PAY_AMT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())))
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
                        "富友支付推送观察 ODS 只读取 ods_fuiou_payment_push 中的来源支付推送观察："
                                + "payState 保存报文原始值，不认定到账或清算；"
                                + "sourcePaySsn 允许空串；fySettle 保留布尔语义的 true/false 文本；"
                                + "不生成支付事实，不关联订单推送 Dataset。")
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
                List.of(PAY_SSN_FIELD, PAY_TM_FIELD, MCHNT_CD_FIELD, PAY_STATE_FIELD,
                        SOURCE_PAY_SSN_FIELD, FY_SETTLE_FIELD, PAY_AMT_FIELD),
                List.of(
                        new QueryDefinition.ParameterDefinition(
                                PAY_SSN_PARAMETER, FieldDefinition.LogicalType.STRING, false, 128, null)),
                List.of(
                        new QueryDefinition.FilterTemplate(
                                PAY_SSN_EQUALS_TEMPLATE, PAY_SSN_FIELD,
                                QueryCapability.FilterOperator.EQUALS, PAY_SSN_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
