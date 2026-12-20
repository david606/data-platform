package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.catalog.DatasetCatalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 按业务数据集声明统一登记并发布 Query Definition。
 *
 * <p>用途：这是 Data Service 侧唯一的查询定义登记入口。它消费 {@link DatasetCatalog} 中的全部声明，
 * 不包含任何具体数据集的名字或分支，因此新增业务查询时本类无需修改。</p>
 *
 * <p>幂等与生命周期语义：</p>
 * <ol>
 *   <li>登记按精确版本身份幂等；相同内容重复登记不会产生新版本。</li>
 *   <li>只允许 DRAFT → PUBLISHED；已 PUBLISHED 重复发布幂等。</li>
 *   <li>DEPRECATED / RETIRED 版本保持原状并记录告警，启动初始化器不会复活已下线版本。</li>
 *   <li>同身份不同正文由 Registry 抛冲突异常，使启动失败而不是静默覆盖已发布查询。</li>
 * </ol>
 *
 * <p>默认关闭：仅在 {@code platform.poc.bootstrap.enabled=true} 时装配。</p>
 */
@Configuration
@ConditionalOnProperty(prefix = "platform.poc.bootstrap", name = "enabled", havingValue = "true")
public class QueryDefinitionBootstrapConfiguration {

    private static final Logger log = LoggerFactory.getLogger(QueryDefinitionBootstrapConfiguration.class);

    @Bean
    ApplicationRunner registerDeclaredQueryDefinitions(DatasetCatalog catalog,
                                                      QueryDefinitionRegistryRepository registry) {
        return arguments -> {
            for (QueryDefinition definition : catalog.queryDefinitions()) {
                registerAndPublish(registry, definition);
            }
        };
    }

    private static void registerAndPublish(QueryDefinitionRegistryRepository registry,
                                           QueryDefinition definition) {
        var registration = registry.register(definition);
        var stored = registration.definition();
        if (stored.status() == QueryDefinitionRegistryRepository.LifecycleStatus.DRAFT) {
            stored = registry.transitionLifecycle(
                    stored.datasetId(),
                    stored.queryId(),
                    stored.queryVersion(),
                    QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED,
                    stored.stateRevision()
            );
        } else if (stored.status() != QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED) {
            log.warn("Declared Query Definition is not publishable from state {}; skipped: "
                            + "datasetId={}, queryId={}, queryVersion={}",
                    stored.status(), stored.datasetId(), stored.queryId(), stored.queryVersion());
            return;
        }
        log.info(
                "Published Query Definition bootstrap completed: datasetId={}, queryId={}, "
                        + "queryVersion={}, registrationCreated={}, status={}",
                stored.datasetId(),
                stored.queryId(),
                stored.queryVersion(),
                registration.created(),
                stored.status()
        );
    }
}
