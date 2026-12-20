package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasets;
import com.mtx.dataplatform.contracts.catalog.DatasetCatalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * 业务数据集声明目录的装配入口（Platform Management）。
 *
 * <p>用途：在容器内只创建一个 {@link DatasetCatalog}，供契约登记等下游组件共享。
 * 目录本身与 {@code platform.poc.bootstrap.enabled} 无关：声明是静态事实，
 * 开关只控制「是否在启动时自动登记并发布」。</p>
 *
 * <p>启动期会校验全部声明的唯一性与一致性；任何冲突都会让应用启动失败，
 * 而不是任选一个定义或静默跳过某个数据集。</p>
 */
@Configuration(proxyBeanMethods = false)
public class DatasetCatalogConfiguration {

    private static final Logger log = LoggerFactory.getLogger(DatasetCatalogConfiguration.class);

    @Bean
    public DatasetCatalog datasetCatalog() {
        List<BusinessDatasetDefinition> definitions = BusinessDatasets.load();
        DatasetCatalog catalog = new DatasetCatalog(definitions);
        log.info("Business dataset definitions discovered: datasets={}, contracts={}, queries={}",
                catalog.datasetIds(), catalog.readContracts().size(), catalog.queryDefinitions().size());
        return catalog;
    }
}
