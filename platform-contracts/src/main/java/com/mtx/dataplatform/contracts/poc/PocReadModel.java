package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 最小端到端 POC 共用的固定读取模型。
 *
 * <p>Platform Management 与 Data Service 必须基于同一份不可变身份登记数据，
 * 因此把 POC Dataset Read Contract 和 Query Definition 的构造集中在 contracts 模块。
 * 该模型只描述 Worker 当前模拟输出中的 order_id，不代表正式订单业务模型。</p>
 */
public final class PocReadModel {

    public static final String DATASET_ID = "dataset.poc.orders";
    public static final String CONTRACT_ID = "poc.worker-output";
    public static final String CONTRACT_VERSION = "v1";
    public static final String SCHEMA_VERSION = "worker-output-v1";
    public static final String LOGICAL_OBJECT_ID = "worker-output";
    public static final String QUERY_ID = "orders.search";
    public static final String QUERY_VERSION = "v1";
    /** 与 v1 并存的不可变查询版本；不得覆盖或改写已发布的 v1。 */
    public static final String QUERY_VERSION_V2 = "v2";

    private static final String ORDER_ID_FIELD = "field.order-id";
    private static final int QUERY_TIMEOUT_MILLIS_V2 = 10_000;

    private PocReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                List.of(orderId),
                new PhysicalMapping(
                        "worker-output.json",
                        workerOutputSchemaDigest(),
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
                        "STRICT", "POC V1 只读取 Worker 模拟输出中的 order_id，不执行隐式类型转换。")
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
     * Worker Output POC Query 的不可变 v2 定义。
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

    private static String workerOutputSchemaDigest() {
        try {
            byte[] content = "worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available in this Java runtime", exception);
        }
    }
}
