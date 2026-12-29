package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.taobao-refund-food-query} 的数据集声明。
 */
public final class OdsTaobaoRefundFoodQueryDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return OdsTaobaoRefundFoodQueryReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(OdsTaobaoRefundFoodQueryReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(OdsTaobaoRefundFoodQueryReadModel.queryDefinition());
    }
}
