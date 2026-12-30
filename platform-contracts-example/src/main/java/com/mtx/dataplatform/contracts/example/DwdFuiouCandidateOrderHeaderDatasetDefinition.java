package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.dwd-fuiou-candidate-order-header} 的数据集声明。
 */
public final class DwdFuiouCandidateOrderHeaderDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return DwdFuiouCandidateOrderHeaderReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(DwdFuiouCandidateOrderHeaderReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(DwdFuiouCandidateOrderHeaderReadModel.queryDefinition());
    }
}
