package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.fuiou-order-push}（富友订单推送观察 ODS）的数据集声明。
 *
 * <p>独立 datasetId，不并入美团、淘宝或支付数据集。</p>
 */
public final class OdsFuiouOrderPushDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return OdsFuiouOrderPushReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(OdsFuiouOrderPushReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(OdsFuiouOrderPushReadModel.queryDefinition());
    }
}
