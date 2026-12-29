package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

public final class DwdFuiouRefundSourceDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return DwdFuiouRefundSourceReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(DwdFuiouRefundSourceReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(DwdFuiouRefundSourceReadModel.queryDefinition());
    }
}
