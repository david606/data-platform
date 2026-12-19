package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    private static final Logger log = LoggerFactory.getLogger(PocDatasetReadModelBootstrapConfiguration.class);

    @Bean
    ApplicationRunner registerPocDatasetReadContract(DatasetReadContractRegistryService registry) {
        return arguments -> {
            // v1 为已发布历史契约，保持原样登记；v2 为 Worker Output v2 内容契约，两者并存。
            registerAndPublish(registry, PocReadModel.datasetReadContract());
            registerAndPublish(registry, PocReadModel.datasetReadContractV2());
        };
    }

    private static void registerAndPublish(DatasetReadContractRegistryService registry, DatasetReadContract contract) {
        var registration = registry.registerDraft(contract);
        var published = registry.publish(contract.identity());
        log.info(
                "Published POC Dataset Read Contract bootstrap completed: datasetId={}, contractId={}, "
                        + "contractVersion={}, schemaVersion={}, registrationCreated={}, status={}",
                contract.identity().datasetId(),
                contract.identity().contractId(),
                contract.identity().contractVersion(),
                contract.identity().schemaVersion(),
                registration.created(),
                published.status()
        );
    }
}
