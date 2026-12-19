package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.poc.OdsOrderV2PocReadModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * <pre>
 * 登记并发布 S3 的独立 ODS Order v2 Query Definition。
 *
 * 与 {@link OdsOrderPocQueryDefinitionBootstrapConfiguration} 分离：
 * 后者负责旧的 ods-orders.search（无过滤能力），本类负责 ods-orders-v2.search
 * （绑定新契约，支持 order_id EQUALS 精确过滤）。queryId 不同，因此不会与旧 Query
 * 发生版本冲突，也不会改变旧 Query 的定义或行为。
 * </pre>
 */
@Configuration
@ConditionalOnProperty(prefix = "platform.poc.bootstrap", name = "enabled", havingValue = "true")
public class OdsOrderV2PocQueryDefinitionBootstrapConfiguration {

    private static final Logger log =
            LoggerFactory.getLogger(OdsOrderV2PocQueryDefinitionBootstrapConfiguration.class);

    @Bean
    ApplicationRunner registerOdsOrderV2PocQueryDefinition(QueryDefinitionRegistryRepository registry) {
        return arguments -> registerAndPublish(registry, OdsOrderV2PocReadModel.queryDefinition());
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
                    "ODS Order v2 POC Query Definition is not publishable from lifecycle state "
                            + stored.status());
        }
        log.info(
                "Published ODS Order v2 POC Query Definition bootstrap completed: datasetId={}, queryId={}, "
                        + "queryVersion={}, registrationCreated={}",
                stored.datasetId(),
                stored.queryId(),
                stored.queryVersion(),
                registration.created()
        );
    }
}
