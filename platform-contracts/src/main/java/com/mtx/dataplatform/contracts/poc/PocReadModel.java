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

    /** Worker Output v2 内容契约身份；与已发布的 v1 并存，不得改写 v1。 */
    public static final String CONTRACT_VERSION_V2 = "v2";
    public static final String SCHEMA_VERSION_V2 = "worker-output-v2";
    /** 绑定 v2 Contract 的 Query 版本；v1/v2 Query 仍绑定 v1 Contract。 */
    public static final String QUERY_VERSION_V3 = "v3";

    private static final String ORDER_ID_FIELD = "field.order-id";
    private static final String PHYSICAL_OBJECT_NAME = "worker-output.json";
    private static final String V1_SCHEMA_FINGERPRINT_SOURCE = "worker-runtime-simulation-output/v1";
    private static final int QUERY_TIMEOUT_MILLIS_V2 = 10_000;
    private static final int QUERY_TIMEOUT_MILLIS_V3 = 10_000;
    private static final String PLACEHOLDER_DIGEST = "0".repeat(64);

    private PocReadModel() {
    }

    public static DatasetReadContract datasetReadContract() {
        return datasetReadContract(
                CONTRACT_VERSION, SCHEMA_VERSION, workerOutputSchemaDigest(),
                "POC V1 只读取 Worker 模拟输出中的 order_id，不执行隐式类型转换。");
    }

    /**
     * Worker Output v2 的不可变 Dataset Read Contract。
     *
     * <p>Schema Digest 由 {@link #workerOutputV2SchemaDescriptor()} 的 UTF-8 字节计算，写入
     * {@code physicalMapping.schemaDigest} 后，再交给既有 {@link DatasetReadContractDigestCalculator}
     * 计算 Contract Digest。v1 Contract 不受影响。</p>
     */
    public static DatasetReadContract datasetReadContractV2() {
        return datasetReadContract(
                CONTRACT_VERSION_V2, SCHEMA_VERSION_V2, workerOutputSchemaDigestV2(),
                "POC V2 要求 Worker 输出为 JSON object，rows 为 object 数组且每行 order_id 为非空白 string；"
                        + "允许空 rows 和未知字段，不执行隐式类型转换。");
    }

    private static DatasetReadContract datasetReadContract(
            String contractVersion, String schemaVersion, String schemaDigest, String compatibilityStatement) {
        LogicalObjectDefinition logicalObject = workerOutputLogicalObject(schemaDigest);
        QueryCapability capability = new QueryCapability(
                LOGICAL_OBJECT_ID,
                Map.of(ORDER_ID_FIELD, new QueryCapability.FieldCapability(true, false, Set.of()))
        );
        DatasetReadContractIdentity placeholder = new DatasetReadContractIdentity(
                DATASET_ID, CONTRACT_ID, contractVersion, schemaVersion, PLACEHOLDER_DIGEST);
        DatasetReadContract draft = new DatasetReadContract(
                placeholder,
                DatasetReadContract.Status.DRAFT,
                DatasetReadContractDigestCalculator.PROFILE,
                List.of(logicalObject),
                List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", compatibilityStatement)
        );
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        return new DatasetReadContract(
                new DatasetReadContractIdentity(
                        DATASET_ID, CONTRACT_ID, contractVersion, schemaVersion, digest),
                DatasetReadContract.Status.DRAFT,
                draft.digestProfile(),
                draft.logicalObjects(),
                draft.queryCapabilities(),
                draft.compatibility()
        );
    }

    /** v1 与 v2 共用同一份字段与物理映射定义，仅 Schema Digest 不同。 */
    private static LogicalObjectDefinition workerOutputLogicalObject(String schemaDigest) {
        FieldDefinition orderId = new FieldDefinition(
                ORDER_ID_FIELD, "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        return new LogicalObjectDefinition(
                LOGICAL_OBJECT_ID,
                List.of(orderId),
                new PhysicalMapping(
                        PHYSICAL_OBJECT_NAME,
                        schemaDigest,
                        Map.of(ORDER_ID_FIELD, "order_id")
                )
        );
    }

    /** Worker Output 业务行中 order_id 字段的物理列名，来自 Contract 的 fieldColumns。 */
    public static String workerOutputOrderIdColumn() {
        return workerOutputLogicalObject(PLACEHOLDER_DIGEST).physicalMapping().fieldColumns().get(ORDER_ID_FIELD);
    }

    /**
     * v2 Schema 的 canonical descriptor：UTF-8、LF 分隔、{@code |} 分隔 token、最后一行无 LF。
     *
     * <p>逻辑对象、物理对象名、字段定义和物理列都来自本类的 Contract 定义：物理列只通过 fieldId
     * 查询 {@code fieldColumns}，字段按 fieldId 字典序输出，不遍历 Map。
     * {@code NOT_BLANK} 是 STRING 且 nullable=false 字段的内容约束，不产生第二份字段定义。</p>
     */
    public static String workerOutputV2SchemaDescriptor() {
        LogicalObjectDefinition logicalObject = workerOutputLogicalObject(PLACEHOLDER_DIGEST);
        PhysicalMapping mapping = logicalObject.physicalMapping();
        List<String> lines = new java.util.ArrayList<>(List.of(
                SCHEMA_VERSION_V2,
                "logicalObjectId|" + logicalObject.logicalObjectId(),
                "physicalObjectName|" + mapping.physicalObjectName(),
                "root|OBJECT",
                "rows|ARRAY|REQUIRED",
                "emptyRows|ALLOW",
                "row|OBJECT",
                "unknownFields|ALLOW",
                "encoding|UTF-8",
                "maxBytes|" + WorkerOutputContentContract.MAX_BYTES
        ));
        logicalObject.fields().stream()
                .sorted(java.util.Comparator.comparing(FieldDefinition::fieldId))
                .forEach(field -> lines.add(String.join("|",
                        "field",
                        field.fieldId(),
                        field.name(),
                        mapping.fieldColumns().get(field.fieldId()),
                        field.logicalType().name(),
                        field.nullable() ? "NULLABLE" : "NOT_NULL",
                        field.logicalType() == FieldDefinition.LogicalType.STRING && !field.nullable()
                                ? "NOT_BLANK" : "ANY")));
        return String.join("\n", lines);
    }

    /** v2 Schema Digest：descriptor UTF-8 字节的 SHA-256 小写十六进制。 */
    public static String workerOutputSchemaDigestV2() {
        return sha256Hex(workerOutputV2SchemaDescriptor().getBytes(StandardCharsets.UTF_8));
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

    /**
     * Worker Output v2 Contract 的 Query v3：投影与 v1/v2 相同，绑定 v2 Contract，timeout 10000ms。
     */
    public static QueryDefinition queryDefinitionV3() {
        DatasetReadContractIdentity identity = datasetReadContractV2().identity();
        return new QueryDefinition(
                QUERY_ID,
                QUERY_VERSION_V3,
                identity,
                LOGICAL_OBJECT_ID,
                List.of(ORDER_ID_FIELD),
                List.of(),
                List.of(),
                List.of(),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, QUERY_TIMEOUT_MILLIS_V3, 0, 0)
        );
    }

    private static String workerOutputSchemaDigest() {
        return sha256Hex(V1_SCHEMA_FINGERPRINT_SOURCE.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available in this Java runtime", exception);
        }
    }
}
