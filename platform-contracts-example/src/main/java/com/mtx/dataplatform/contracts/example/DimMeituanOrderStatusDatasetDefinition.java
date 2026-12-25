package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.dim-meituan-order-status}（美团订单状态维度示例）的数据集声明。
 *
 * <p>本类加上 {@code META-INF/services} 中的一行注册，即可让 Platform Management 与
 * Data Service 在启动时自动登记并发布契约与查询，不需要修改任何平台代码。</p>
 *
 * <p>与 ODS {@code dataset.example.meituan-order}、DWD {@code dataset.example.dwd-meituan-order}
 * 并列存在，互不覆盖。</p>
 */
public final class DimMeituanOrderStatusDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return DimMeituanOrderStatusReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(DimMeituanOrderStatusReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(DimMeituanOrderStatusReadModel.queryDefinition());
    }
}
