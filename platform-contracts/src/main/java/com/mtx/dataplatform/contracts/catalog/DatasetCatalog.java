package com.mtx.dataplatform.contracts.catalog;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 全部业务数据集声明的启动期索引与唯一性校验。
 *
 * <p>用途：Platform Management 与 Data Service 各自注入 Spring 收集到的全部
 * {@link BusinessDatasetDefinition} Bean，由本类统一完成去重与一致性校验。平台代码只依赖本类，
 * 不感知任何具体数据集。</p>
 *
 * <p>失败关闭语义（易误解行为）：以下情况直接抛 {@link IllegalStateException}，使应用启动失败，
 * 而不是任选一个定义或静默跳过：</p>
 * <ol>
 *   <li>两个定义声明了相同 datasetId；</li>
 *   <li>同一 datasetId 下出现完全相同的 Read Contract 版本身份；</li>
 *   <li>同一 datasetId 下出现完全相同的 Query 版本身份；</li>
 *   <li>定义的 {@code datasetId()} 与其契约、查询中携带的 datasetId 不一致；</li>
 *   <li>契约不是 DRAFT，或其 digest 与自身内容不符；</li>
 *   <li>Query 未绑定到本定义声明的某个契约身份，或超出契约的字段能力。</li>
 * </ol>
 *
 * <p>重复启动是安全的：本类只做内存校验，登记幂等性由平台 Registry 保证。</p>
 */
public final class DatasetCatalog {

    private final Map<String, BusinessDatasetDefinition> definitions;
    private final List<DatasetReadContract> readContracts;
    private final List<QueryDefinition> queryDefinitions;

    public DatasetCatalog(List<BusinessDatasetDefinition> definitions) {
        Objects.requireNonNull(definitions, "definitions");

        Map<String, BusinessDatasetDefinition> indexed = new LinkedHashMap<>();
        for (BusinessDatasetDefinition definition : definitions) {
            Objects.requireNonNull(definition, "dataset definition");
            String datasetId = definition.datasetId();
            if (datasetId == null || datasetId.isBlank()) {
                throw new IllegalStateException("DATASET_DEFINITION_ID_REQUIRED:" + definition.getClass().getName());
            }
            BusinessDatasetDefinition previous = indexed.putIfAbsent(datasetId, definition);
            if (previous != null) {
                throw new IllegalStateException("DUPLICATE_DATASET_DEFINITION:" + datasetId
                        + " declared by " + previous.getClass().getName()
                        + " and " + definition.getClass().getName());
            }
        }

        DatasetReadContractDigestCalculator contractDigestCalculator = new DatasetReadContractDigestCalculator();
        QueryDefinitionDigestCalculator queryDigestCalculator = new QueryDefinitionDigestCalculator();
        QueryDefinitionContractValidator contractValidator = new QueryDefinitionContractValidator();

        Map<String, DatasetReadContract> contractsByKey = new LinkedHashMap<>();
        Map<String, QueryDefinition> queriesByKey = new LinkedHashMap<>();
        List<DatasetReadContract> allContracts = new ArrayList<>();
        List<QueryDefinition> allQueries = new ArrayList<>();

        for (BusinessDatasetDefinition definition : indexed.values()) {
            String datasetId = definition.datasetId();
            List<DatasetReadContract> contracts = requireList(definition.readContracts(), "readContracts", datasetId);
            List<QueryDefinition> queries = requireList(definition.queryDefinitions(), "queryDefinitions", datasetId);

            List<DatasetReadContract> datasetContracts = new ArrayList<>();
            for (DatasetReadContract contract : contracts) {
                Objects.requireNonNull(contract, "read contract");
                DatasetReadContractIdentity identity = contract.identity();
                if (!datasetId.equals(identity.datasetId())) {
                    throw new IllegalStateException("DATASET_DEFINITION_CONTRACT_DATASET_MISMATCH:" + datasetId
                            + " -> " + identity.datasetId());
                }
                if (contract.status() != DatasetReadContract.Status.DRAFT) {
                    // 声明必须是 DRAFT：发布是平台登记器的职责，业务定义不能自行宣布已发布。
                    throw new IllegalStateException("DATASET_DEFINITION_CONTRACT_MUST_BE_DRAFT:"
                            + contractKey(identity) + " status=" + contract.status());
                }
                String calculated = contractDigestCalculator.calculate(contract);
                if (!calculated.equals(identity.contractDigest())) {
                    throw new IllegalStateException("DATASET_DEFINITION_CONTRACT_DIGEST_MISMATCH:"
                            + contractKey(identity));
                }
                String key = contractKey(identity);
                if (contractsByKey.putIfAbsent(key, contract) != null) {
                    throw new IllegalStateException("DUPLICATE_DATASET_READ_CONTRACT:" + key);
                }
                datasetContracts.add(contract);
            }
            if (datasetContracts.isEmpty()) {
                throw new IllegalStateException("DATASET_DEFINITION_HAS_NO_CONTRACT:" + datasetId);
            }

            for (QueryDefinition query : queries) {
                Objects.requireNonNull(query, "query definition");
                DatasetReadContractIdentity bound = query.contractIdentity();
                DatasetReadContract contract = contractsByKey.get(contractKey(bound));
                if (contract == null) {
                    throw new IllegalStateException("QUERY_DEFINITION_BOUND_TO_UNKNOWN_CONTRACT:"
                            + queryKey(query) + " -> " + contractKey(bound));
                }
                if (!datasetId.equals(bound.datasetId())) {
                    throw new IllegalStateException("DATASET_DEFINITION_QUERY_DATASET_MISMATCH:" + datasetId
                            + " -> " + queryKey(query));
                }
                // 复用平台既有校验：投影/过滤/排序能力必须被绑定契约允许。
                contractValidator.validate(query, contract);
                String key = queryKey(query);
                if (queriesByKey.putIfAbsent(key, query) != null) {
                    throw new IllegalStateException("DUPLICATE_QUERY_DEFINITION:" + key);
                }
                allQueries.add(query);
                // 计算一次 Query Digest，确保定义可被 Registry 接受；异常在启动期暴露而不是首次请求时。
                queryDigestCalculator.calculate(query);
            }
            allContracts.addAll(datasetContracts);
        }

        this.definitions = Map.copyOf(indexed);
        this.readContracts = List.copyOf(allContracts);
        this.queryDefinitions = List.copyOf(allQueries);
    }

    /** 按 datasetId 查找声明；不存在返回 {@code null}。 */
    public BusinessDatasetDefinition find(String datasetId) {
        return datasetId == null ? null : definitions.get(datasetId);
    }

    /** 全部已声明数据集标识，按声明顺序。 */
    public List<String> datasetIds() {
        return List.copyOf(definitions.keySet());
    }

    /** 全部已声明 Read Contract（DRAFT），按数据集声明顺序展开。 */
    public List<DatasetReadContract> readContracts() {
        return readContracts;
    }

    /** 全部已声明 Query Definition，按数据集声明顺序展开。 */
    public List<QueryDefinition> queryDefinitions() {
        return queryDefinitions;
    }

    private static <T> List<T> requireList(List<T> value, String name, String datasetId) {
        if (value == null) {
            throw new IllegalStateException("DATASET_DEFINITION_" + name.toUpperCase() + "_REQUIRED:" + datasetId);
        }
        return value;
    }

    private static String contractKey(DatasetReadContractIdentity identity) {
        return identity.datasetId() + "/" + identity.contractId() + "/"
                + identity.contractVersion() + "/" + identity.schemaVersion();
    }

    private static String queryKey(QueryDefinition query) {
        return query.contractIdentity().datasetId() + "/" + query.queryId() + "/" + query.queryVersion();
    }
}
