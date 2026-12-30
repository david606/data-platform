package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

public final class OdsJdOrderDetailQueryDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return OdsJdOrderDetailQueryReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(OdsJdOrderDetailQueryReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(OdsJdOrderDetailQueryReadModel.queryDefinition());
    }
}
