package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocReadModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 在 POC bootstrap 启用时登记并发布 ODS Order Query Definition。
 *
 * <p>与 {@link PocQueryDefinitionBootstrapConfiguration} 分离，不修改 orders.search。</p>
 */
@Configuration
@ConditionalOnProperty(prefix = "platform.poc.bootstrap", name = "enabled", havingValue = "true")
public class OdsOrderPocQueryDefinitionBootstrapConfiguration {

    private static final Logger log = LoggerFactory.getLogger(OdsOrderPocQueryDefinitionBootstrapConfiguration.class);

    @Bean
    ApplicationRunner registerOdsOrderPocQueryDefinition(QueryDefinitionRegistryRepository registry) {
        return arguments -> {
            var definition = OdsOrderPocReadModel.queryDefinition();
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
                        "ODS Order POC Query Definition is not publishable from lifecycle state " + stored.status());
            }
            log.info(
                    "Published ODS Order POC Query Definition bootstrap completed: datasetId={}, queryId={}, "
                            + "queryVersion={}, registrationCreated={}",
                    stored.datasetId(),
                    stored.queryId(),
                    stored.queryVersion(),
                    registration.created()
            );
        };
    }
}