package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.taobao-order-detail-query} 的数据集声明。
 */
public final class OdsTaobaoOrderDetailQueryDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return OdsTaobaoOrderDetailQueryReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(OdsTaobaoOrderDetailQueryReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(OdsTaobaoOrderDetailQueryReadModel.queryDefinition());
    }
}
