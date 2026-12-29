package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.fuiou-payment-push}（富友支付推送观察 ODS）的数据集声明。
 */
public final class OdsFuiouPaymentPushDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return OdsFuiouPaymentPushReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(OdsFuiouPaymentPushReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(OdsFuiouPaymentPushReadModel.queryDefinition());
    }
}
