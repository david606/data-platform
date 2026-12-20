package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.poc.ods-orders}（ODS Order POC V1）的数据集声明。
 *
 * <p>本类只把既有的 {@link OdsOrderPocReadModel} 静态定义暴露为平台可发现的声明，
 * 不产生任何新的契约正文或摘要，因此已发布版本与 Pointer 完全不受影响。</p>
 */
public final class OdsOrderPocDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return OdsOrderPocReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(OdsOrderPocReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(
                OdsOrderPocReadModel.queryDefinition(),
                OdsOrderPocReadModel.queryDefinitionV2());
    }
}
