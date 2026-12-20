package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.poc.ods-payments}（支付观察 POC）的数据集声明。
 *
 * <p>这是「新增一个业务数据集」的完整业务侧改动示例：本类加上
 * {@code META-INF/services} 中的一行注册，即可让 Platform Management 与 Data Service
 * 在启动时自动登记并发布契约与查询，无需修改任何平台代码。</p>
 */
public final class OdsPaymentPocDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return OdsPaymentPocReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(OdsPaymentPocReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(OdsPaymentPocReadModel.queryDefinition());
    }
}
