package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.dwd-taobao-shangou-order-item} 的数据集声明。
 */
public final class DwdTaobaoShangouOrderItemDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return DwdTaobaoShangouOrderItemReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(DwdTaobaoShangouOrderItemReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(DwdTaobaoShangouOrderItemReadModel.queryDefinition());
    }
}
