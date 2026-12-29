package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.jd-new-order}（京东 newOrder 观察 ODS）的数据集声明。
 *
 * <p>独立 datasetId，不并入美团、淘宝或富友数据集。</p>
 */
public final class OdsJdNewOrderDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return OdsJdNewOrderReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(OdsJdNewOrderReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(OdsJdNewOrderReadModel.queryDefinition());
    }
}
