package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.taobao-shangou-order}（淘宝闪购 217 ODS 观察）的数据集声明。
 *
 * <p>独立 datasetId，不并入任何美团数据集。本声明加上 {@code META-INF/services} 中的一行注册，
 * 即可让 Platform Management 与 Data Service 在启动时自动登记并发布契约与查询。</p>
 */
public final class OdsTaobaoShangouOrderDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return OdsTaobaoShangouOrderReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(OdsTaobaoShangouOrderReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(OdsTaobaoShangouOrderReadModel.queryDefinition());
    }
}
