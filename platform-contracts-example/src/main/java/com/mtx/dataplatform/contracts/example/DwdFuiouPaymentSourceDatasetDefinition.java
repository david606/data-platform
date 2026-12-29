package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

public final class DwdFuiouPaymentSourceDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return DwdFuiouPaymentSourceReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(DwdFuiouPaymentSourceReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(
                DwdFuiouPaymentSourceReadModel.queryDefinition(),
                DwdFuiouPaymentSourceReadModel.weakOrderQueryDefinition());
    }
}
