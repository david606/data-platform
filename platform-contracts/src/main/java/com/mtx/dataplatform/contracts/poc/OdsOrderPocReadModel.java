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
 * Doris ODS Order POC 的固定读取模型，与 {@link PocReadModel} 的 worker-output 路径分离。
 *
 * <p>Platform Management 与 Data Service 通过同一份契约身份登记 ODS 物理行读取能力；
 * 不代表正式订单域模型。</p>
 */
public final class OdsOrderPocReadModel {

    public static final String DATASET_ID = "dataset.poc.ods-orders";
    public static final String CONTRACT_ID = "poc.ods-order";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "ods-order-poc-v1";
    public static final String LOGICAL_OBJECT_ID = OdsOrderPocRow.LOGICAL_OBJECT_ID;
    public static final String QUERY_ID = "ods-orders.search";
    public static final String QUERY_VERSION = "v1";
    /** 与 v1 并存的不可变查询版本；不得覆盖或改写已发布的 v1。 */
    public static final String QUERY_VERSION_V2 = "v2";
    public static final String PHYSICAL_OBJECT_NAME = OdsOrderPocRow.TABLE;
    public static final String STORAGE_PROFILE_ID = OdsOrderPocRow.STORAGE_PROFILE_ID;

    private static final String ORDER_ID_FIELD = "field.order-id";
    private static final int QUERY_TIMEOUT_MILLIS_V2 = 10_000;

    private OdsOrderPocReadModel() {
    }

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
                Map.of(ORDER_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of()))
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
                        "STRICT", "POC ODS Order 只读取 ods_order_poc 投影中的 order_id，不执行隐式类型转换。")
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
                List.of(ORDER_ID_FIELD),
                List.of(),
                List.of(),
                List.of(),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 0, 0)
        );
    }

    /**
     * ODS Order POC Query 的不可变 v2 定义。
     *
     * <p>查询语义、字段、过滤、排序、分页和契约绑定与 {@link #queryDefinition()} 相同，
     * 仅版本为 v2、{@code timeoutMillis} 为 10000。</p>
     */
    public static QueryDefinition queryDefinitionV2() {
        DatasetReadContractIdentity identity = datasetReadContract().identity();
        return new QueryDefinition(
                QUERY_ID,
                QUERY_VERSION_V2,
                identity,
                LOGICAL_OBJECT_ID,
                List.of(ORDER_ID_FIELD),
                List.of(),
                List.of(),
                List.of(),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, QUERY_TIMEOUT_MILLIS_V2, 0, 0)
        );
    }
}
