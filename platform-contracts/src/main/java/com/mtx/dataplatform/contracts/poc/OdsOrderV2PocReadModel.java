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
 * <pre>
 * 支持 order_id 精确过滤的独立 ODS Order Dataset（S3）。
 *
 * 为什么新建独立 Dataset 而不是升级 {@link OdsOrderPocReadModel}：
 * 契约的 queryCapabilities.filterOperators 参与 Contract Digest 计算
 * （见 DatasetReadContractDigestCalculator）。给 order_id 增加 EQUALS 会改变 digest，
 * 而 dataset_version 已 pin 了旧 digest，QueryExecutionService 要求快照身份与 Query 绑定
 * 严格相等。若原地升级，dataset.poc.ods-orders 的已发布数据将无法再被旧 Query 读取。
 * 因此这里使用独立 datasetId + 独立 contractId，与旧 Dataset 完全隔离：
 * 旧契约、旧 Query、旧 Published Pointer 均不受影响。
 *
 * 物理来源相同：仍读取 data_platform_poc.ods_order_poc，Schema Digest 与旧 Dataset 一致
 * （由 {@link OdsOrderPocRow#schemaDigest()} 统一提供），差异只在「允许哪些过滤算子」。
 * </pre>
 */
public final class OdsOrderV2PocReadModel {

    /** 新 Dataset 标识；与旧的 dataset.poc.ods-orders 并存，互不覆盖。 */
    public static final String DATASET_ID = "dataset.poc.ods-orders-v2";
    /** 新契约标识；与旧的 poc.ods-order 并存，避免身份混淆。 */
    public static final String CONTRACT_ID = "poc.ods-order-v2";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-order-poc-v2";
    public static final String LOGICAL_OBJECT_ID = OdsOrderPocRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "ods-orders-v2.search";
    public static final String QUERY_VERSION = "v1";
    public static final String PHYSICAL_OBJECT_NAME = OdsOrderPocRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsOrderPocRow.STORAGE_PROFILE_ID;

    /** 查询参数名：调用方按订单 ID 精确查询时使用。 */
    public static final String ORDER_ID_PARAMETER = "orderId";
    /** 过滤模板 ID：唯一允许的过滤方式。 */
    public static final String ORDER_ID_EQUALS_TEMPLATE = "order-id-equals";

    private static final String ORDER_ID_FIELD = "field.order-id";
    private static final int QUERY_TIMEOUT_MILLIS = 10_000;
    private static final int MAX_FILTER_COUNT = 1;

    private OdsOrderV2PocReadModel() {
    }

    /**
     * 新 Dataset 的不可变 Read Contract。
     *
     * <p>与旧 ODS 契约的唯一语义差异：{@code order_id} 的 filterOperators 由空集变为
     * {@code {EQUALS}}。字段定义、物理映射与 Schema Digest 保持一致，因此两边读的是同一份
     * 物理数据，只是过滤能力不同。</p>
     */
    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                List.of(orderId),
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        OdsOrderPocRow.schemaDigest(),
                        Map.of(ORDER_ID_FIELD, "order_id")
                )
        );
        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.of(ORDER_ID_FIELD, new QueryCapability.FieldCapability(
                        // projectable=true：仍可投影 order_id
                        // sortable=false：不开放排序，保持最小能力面
                        // filterOperators={EQUALS}：仅允许精确匹配，不开放 IN/PREFIX/范围等
                        true, false, Set.of(QueryCapability.FilterOperator.EQUALS)))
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
                        "STRICT", "POC ODS Order v2 支持按 order_id 精确过滤，不执行隐式类型转换。")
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
     * 绑定新契约的查询定义。
     *
     * <p>参数与过滤模板必须成对出现：{@code orderId} 参数 → {@code order-id-equals} 模板。
     * {@code maxFilterCount=1} 限定调用方最多使用一个过滤条件，与契约只开放一个算子一致。
     * 参数为可选（required=false），未传时退化为全量分页查询，语义与旧 Query 一致。</p>
     */
    public static QueryDefinition queryDefinition() {
        DatasetReadContractIdentity identity = datasetReadContract().identity();
        return new QueryDefinition(
                QUERY_ID,
                QUERY_VERSION,
                identity,
                LOGICAL_OBJECT_ID,
                List.of(ORDER_ID_FIELD),
                List.of(new QueryDefinition.ParameterDefinition(
                        ORDER_ID_PARAMETER,
                        FieldDefinition.LogicalType.STRING,
                        // 非必填：允许不带过滤的常规分页查询
                        false,
                        // maxLength 与物理列 order_id VARCHAR(128) 对齐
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
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, QUERY_TIMEOUT_MILLIS, MAX_FILTER_COUNT, 0)
        );
    }
}
