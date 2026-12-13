package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.poc.PocReadModel;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 仅为本地 Compose/CI 最小 POC 登记固定 Dataset Read Contract。
 *
 * <p>默认不启用；启用后仍通过 Registry 的幂等登记和受控生命周期迁移完成初始化，
 * 不直接写数据库，也不创建通用元数据管理入口。</p>
 */
@Configuration
@ConditionalOnProperty(prefix = "platform.poc.bootstrap", name = "enabled", havingValue = "true")
public class PocDatasetReadModelBootstrapConfiguration {

    @Bean
    ApplicationRunner registerPocDatasetReadContract(DatasetReadContractRegistryService registry) {
        return arguments -> {
            var contract = PocReadModel.datasetReadContract();
            registry.registerDraft(contract);
            registry.publish(contract.identity());
        };
    }
}
