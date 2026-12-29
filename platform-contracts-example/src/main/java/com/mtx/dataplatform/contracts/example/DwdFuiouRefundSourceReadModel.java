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
 * 富友退款来源事实 Dataset。查询只开放 paySsn 精确过滤。
 */
public final class DwdFuiouRefundSourceReadModel {

    public static final String DATASET_ID = "dataset.example.dwd-fuiou-refund-source";
    public static final String CONTRACT_ID = "example.dwd-fuiou-refund-source";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "dwd-fuiou-refund-source-v1";
    public static final String LOGICAL_OBJECT_ID = DwdFuiouRefundSourceRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "dwd-fuiou-refund-sources.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PAY_SSN_PARAMETER = "paySsn";
    public static final String PAY_SSN_EQUALS_TEMPLATE = "pay-ssn-equals";
    public static final String PAY_SSN_FIELD = "field.pay-ssn";
    public static final String SOURCE_PAY_SSN_FIELD = "field.source-pay-ssn";
    public static final String ORIGINAL_DATASET_VERSION_ID_FIELD = "field.original-dataset-version-id";
    public static final String REFUND_TM_FIELD = "field.refund-tm";
    public static final String REFUND_AMT_FIELD = "field.refund-amt";
    public static final String ORDER_NO_FIELD = "field.order-no";
    public static final String ORDER_ASSOCIATION_KIND_FIELD = "field.order-association-kind";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private DwdFuiouRefundSourceReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition paySsn = new FieldDefinition(
                PAY_SSN_FIELD, "paySsn", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition sourcePaySsn = new FieldDefinition(
                SOURCE_PAY_SSN_FIELD, "sourcePaySsn", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition originalVersion = new FieldDefinition(
                ORIGINAL_DATASET_VERSION_ID_FIELD, "originalDatasetVersionId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition refundTm = new FieldDefinition(
                REFUND_TM_FIELD, "refundTm", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition refundAmt = new FieldDefinition(
                REFUND_AMT_FIELD, "refundAmt", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition orderNo = new FieldDefinition(
                ORDER_NO_FIELD, "orderNo", FieldDefinition.LogicalType.STRING, false, null, null);
        FieldDefinition associationKind = new FieldDefinition(
                ORDER_ASSOCIATION_KIND_FIELD, "orderAssociationKind",
                FieldDefinition.LogicalType.STRING, false, null, null);

        List<FieldDefinition> fields = List.of(
                paySsn, sourcePaySsn, originalVersion, refundTm, refundAmt, orderNo, associationKind);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                fields,
                new PhysicalMapping(
                        DwdFuiouRefundSourceRow.TABLE,
                        DwdFuiouRefundSourceRow.schemaDigest(),
                        Map.ofEntries(
                                Map.entry(PAY_SSN_FIELD, "pay_ssn"),
                                Map.entry(SOURCE_PAY_SSN_FIELD, "source_pay_ssn"),
                                Map.entry(ORIGINAL_DATASET_VERSION_ID_FIELD, "original_dataset_version_id"),
                                Map.entry(REFUND_TM_FIELD, "refund_tm"),
                                Map.entry(REFUND_AMT_FIELD, "refund_amt"),
                                Map.entry(ORDER_NO_FIELD, "order_no"),
                                Map.entry(ORDER_ASSOCIATION_KIND_FIELD, "order_association_kind")))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.ofEntries(
                        Map.entry(PAY_SSN_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS))),
                        Map.entry(SOURCE_PAY_SSN_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORIGINAL_DATASET_VERSION_ID_FIELD,
                                new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(REFUND_TM_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(REFUND_AMT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
                        Map.entry(ORDER_NO_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())),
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
                        "富友退款来源事实只读取 dwd_fuiou_refund_source："
                                + "必须携带已发布原支付的 datasetVersionId 与 Claim 身份；"
                                + "orderNo 不是可靠订单关联；不是退款资金到账。")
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
                List.of(PAY_SSN_FIELD, SOURCE_PAY_SSN_FIELD, ORIGINAL_DATASET_VERSION_ID_FIELD,
                        REFUND_TM_FIELD, REFUND_AMT_FIELD, ORDER_NO_FIELD, ORDER_ASSOCIATION_KIND_FIELD),
                List.of(new QueryDefinition.ParameterDefinition(
                        PAY_SSN_PARAMETER, FieldDefinition.LogicalType.STRING, false, 128, null)),
                List.of(new QueryDefinition.FilterTemplate(
                        PAY_SSN_EQUALS_TEMPLATE, PAY_SSN_FIELD,
                        QueryCapability.FilterOperator.EQUALS, PAY_SSN_PARAMETER)),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
