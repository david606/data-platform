package com.mtx.dataplatform.contracts.poc;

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
 * 独立 ODS 支付观察 Dataset：{@code dataset.poc.ods-payments}。
 *
 * <p>为什么新建独立 Dataset，而不是给 {@link OdsOrderV2PocReadModel} 加字段：
 * 契约的字段集合、物理映射与 {@code queryCapabilities} 全部参与 Contract Digest 计算
 * （见 {@link DatasetReadContractDigestCalculator}）。{@code dataset_version} 已 pin 了旧 Digest，
 * {@code QueryExecutionService} 要求快照身份与 Query 绑定严格相等。原地升级会让已发布数据不可读。
 * 因此这里使用独立 datasetId、独立 contractId、独立物理表与独立 Storage Profile。</p>
 *
 * <p>查询能力（与 ODS Order v2 保持同一最小面，便于业务方复用同一套调用方式）：</p>
 * <ul>
 *   <li>{@code order_id}：可投影 + 支持 {@code EQUALS} 精确过滤（按订单查支付观察）。</li>
 *   <li>{@code pay_type}、{@code amount}、{@code currency}：可投影，不开放过滤/排序。</li>
 * </ul>
 *
 * <p>本类只是「声明」，不包含注册、发布或写库逻辑；登记由平台 bootstrap 统一完成。</p>
 */
public final class OdsPaymentPocReadModel {

    /** 新 Dataset 标识；与 ODS Order 数据集并存，互不覆盖。 */
    public static final String DATASET_ID = "dataset.poc.ods-payments";
    public static final String CONTRACT_ID = "poc.ods-payment";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-payment-poc-v1";
    public static final String LOGICAL_OBJECT_ID = OdsPaymentPocRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "ods-payments.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = OdsPaymentPocRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsPaymentPocRow.STORAGE_PROFILE_ID;

    /** 查询参数名：调用方按订单 ID 精确查询支付观察。 */
    public static final String ORDER_ID_PARAMETER = "orderId";
    /** 过滤模板 ID：唯一允许的过滤方式。 */
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";

    public static final String ORDER_ID_FIELD = "field.order-id";
    public static final String PAY_TYPE_FIELD = "field.pay-type";
    public static final String AMOUNT_FIELD = "field.amount";
    public static final String CURRENCY_FIELD = "field.currency";

    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;
    private static final int MAX_RESULT_ROWS = 100;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;

    private OdsPaymentPocReadModel() {
    }

    /** 支付观察的不可变 Read Contract（DRAFT；发布由平台登记器负责）。 */
    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false,
                null, null);
        FieldDefinition payType = new FieldDefinition(
                PAY_TYPE_FIELD, "payType", FieldDefinition.LogicalType.STRING, false,
                null, null);
        // 金额在契约层声明为 DECIMAL(18,2)，与物理列一致；不声明为 STRING，
        // 避免调用方误以为可以传入任意文本。
        FieldDefinition amount = new FieldDefinition(
                AMOUNT_FIELD, "amount", FieldDefinition.LogicalType.DECIMAL, false,
                18, 2);
        FieldDefinition currency = new FieldDefinition(
                CURRENCY_FIELD, "currency", FieldDefinition.LogicalType.STRING, false,
                null, null);

        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                List.of(orderId, payType, amount, currency),
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsPaymentPocRow.schemaDigest(),
                        Map.of(
                                ORDER_ID_FIELD, "order_id",
                                PAY_TYPE_FIELD, "pay_type",
                                AMOUNT_FIELD, "amount",
                                CURRENCY_FIELD, "currency"))
        );

        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.of(
                        // 只有 order_id 开放精确过滤；其余字段只允许投影。
                        ORDER_ID_FIELD, new QueryCapability.FieldCapability(
                                true, false, Set.of(QueryCapability.FilterOperator.EQUALS)),
                        PAY_TYPE_FIELD, new QueryCapability.FieldCapability(true, false, Set.of()),
                        AMOUNT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of()),
                        CURRENCY_FIELD, new QueryCapability.FieldCapability(true, false, Set.of()))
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
                        "POC 支付观察只读取 ods_payment_poc 投影中的订单关联支付观察字段，"
                                + "不推断支付成功、不生成支付流水、不执行隐式类型转换。")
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

    /**
     * 绑定上述契约的查询定义。
     *
     * <p>{@code orderId} 参数为可选：未传时退化为全量分页查询，传值时按订单精确过滤。
     * {@code maxFilterCount=1} 与契约只开放一个算子保持一致。</p>
     */
    public static QueryDefinition queryDefinition() {
        DatasetReadContractIdentity identity = datasetReadContract().identity();
        return new QueryDefinition(
                QUERY_ID,
                QUERY_VERSION,
                identity,
                LOGICAL_OBJECT_ID,
                List.of(ORDER_ID_FIELD, PAY_TYPE_FIELD, AMOUNT_FIELD, CURRENCY_FIELD),
                List.of(new QueryDefinition.ParameterDefinition(
                        ORDER_ID_PARAMETER,
                        FieldDefinition.LogicalType.STRING,
                        // 非必填：允许不带过滤的常规分页查询
                        false,
                        // 与物理列 order_id VARCHAR(128) 对齐
                        128,
                        null
                )),
                List.of(new QueryDefinition.FilterTemplate(
                        ORDER_ID_EQUALS_TEMPLATE,
                        ORDER_ID_FIELD,
                        QueryCapability.FilterOperator.EQUALS,
                        ORDER_ID_PARAMETER
                )),
                List.of(),
                new QueryDefinition.PagePolicy(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE),
                new QueryDefinition.ExecutionLimits(MAX_RESULT_ROWS, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
