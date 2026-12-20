package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.poc.orders}（Worker Output POC）的数据集声明。
 *
 * <p>本类只把既有的 {@link PocReadModel} 静态定义暴露为平台可发现的声明，
 * 不产生任何新的契约正文或摘要，因此已发布版本与 Pointer 完全不受影响。</p>
 */
public final class WorkerOutputPocDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return PocReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(
                PocReadModel.datasetReadContract(),
                PocReadModel.datasetReadContractV2());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(
                PocReadModel.queryDefinition(),
                PocReadModel.queryDefinitionV2(),
                PocReadModel.queryDefinitionV3());
    }
}
