package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 仅为本地 Compose/CI 最小 POC 登记固定 Query Definition。
 *
 * <p>重复启动时，完全相同的定义保持幂等；只允许 DRAFT 前进到 PUBLISHED。
 * 已废弃或退役的版本不会被启动初始化器擅自复活。
 * v1、v2 与 v3 按精确版本分别登记，较早版本已存在时仍继续登记后续版本，不得覆盖已发布版本；
 * v3 绑定 Worker Output v2 内容契约。</p>
 */
@Configuration
@ConditionalOnProperty(prefix = "platform.poc.bootstrap", name = "enabled", havingValue = "true")
public class PocQueryDefinitionBootstrapConfiguration {

    @Bean
    ApplicationRunner registerPocQueryDefinition(QueryDefinitionRegistryRepository registry) {
        return arguments -> {
            registerAndPublish(registry, PocReadModel.queryDefinition());
            registerAndPublish(registry, PocReadModel.queryDefinitionV2());
            registerAndPublish(registry, PocReadModel.queryDefinitionV3());
        };
    }

    private static void registerAndPublish(
            QueryDefinitionRegistryRepository registry,
            QueryDefinition definition
    ) {
        var registration = registry.register(definition);
        var stored = registration.definition();
        if (stored.status() == QueryDefinitionRegistryRepository.LifecycleStatus.DRAFT) {
            registry.transitionLifecycle(
                    stored.datasetId(),
                    stored.queryId(),
                    stored.queryVersion(),
                    QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED,
                    stored.stateRevision()
            );
        } else if (stored.status() != QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED) {
            throw new IllegalStateException(
                    "POC Query Definition is not publishable from lifecycle state " + stored.status());
        }
    }
}
