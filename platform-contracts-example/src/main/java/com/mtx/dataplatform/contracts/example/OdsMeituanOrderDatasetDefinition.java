package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;

import java.util.List;

/**
 * {@code dataset.example.meituan-order}（美团外卖订单 ODS 示例）的数据集声明。
 *
 * <p>本类加上 {@code META-INF/services} 中的一行注册，即可让 Platform Management 与
 * Data Service 在启动时自动登记并发布契约与查询，不需要修改任何平台代码。</p>
 *
 * <p>退款族<b>不在</b>本声明内：仓库当前没有退款 Executor，退款事件不得伪装成订单事件。
 * 退款数据集将在退款 Executor 就绪后以独立 datasetId 新增。</p>
 */
public final class OdsMeituanOrderDatasetDefinition implements BusinessDatasetDefinition {

    @Override
    public String datasetId() {
        return OdsMeituanOrderReadModel.DATASET_ID;
    }

    @Override
    public List<DatasetReadContract> readContracts() {
        return List.of(OdsMeituanOrderReadModel.datasetReadContract());
    }

    @Override
    public List<QueryDefinition> queryDefinitions() {
        return List.of(OdsMeituanOrderReadModel.queryDefinition());
    }
}
