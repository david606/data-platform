package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocReadModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 在 POC bootstrap 启用时登记并发布 ODS Order Dataset Read Contract。
 *
 * <p>与 {@link PocDatasetReadModelBootstrapConfiguration} 分离，不修改 worker-output 契约。</p>
 */
@Configuration
@ConditionalOnProperty(prefix = "platform.poc.bootstrap", name = "enabled", havingValue = "true")
public class OdsOrderPocDatasetReadModelBootstrapConfiguration {

    private static final Logger log = LoggerFactory.getLogger(OdsOrderPocDatasetReadModelBootstrapConfiguration.class);

    @Bean
    ApplicationRunner registerOdsOrderPocDatasetReadContract(DatasetReadContractRegistryService registry) {
        return arguments -> {
            var contract = OdsOrderPocReadModel.datasetReadContract();
            var registration = registry.registerDraft(contract);
            var published = registry.publish(contract.identity());
            log.info(
                    "Published ODS Order POC Dataset Read Contract bootstrap completed: datasetId={}, contractId={}, "
                            + "contractVersion={}, schemaVersion={}, registrationCreated={}, status={}",
                    contract.identity().datasetId(),
                    contract.identity().contractId(),
                    contract.identity().contractVersion(),
                    contract.identity().schemaVersion(),
                    registration.created(),
                    published.status()
            );
        };
    }
}