package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.dwd-taobao-shangou-order-header} 的数据集声明。
 */
public final class DwdTaobaoShangouOrderHeaderDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return DwdTaobaoShangouOrderHeaderReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(DwdTaobaoShangouOrderHeaderReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(DwdTaobaoShangouOrderHeaderReadModel.queryDefinition());
    }
}
