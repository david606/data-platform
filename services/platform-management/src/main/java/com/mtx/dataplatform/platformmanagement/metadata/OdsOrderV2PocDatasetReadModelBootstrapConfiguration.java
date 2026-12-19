package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.poc.OdsOrderV2PocReadModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * <pre>
 * 登记并发布 S3 的独立 ODS Order v2 Dataset Read Contract。
 *
 * 与 {@link OdsOrderPocDatasetReadModelBootstrapConfiguration} 分离：
 * 后者负责旧的 dataset.poc.ods-orders（order_id 不可过滤），本类负责新的
 * dataset.poc.ods-orders-v2（order_id 支持 EQUALS）。两者 datasetId 与 contractId 均不同，
 * 因此契约正文与 Digest 天然不同，不会互相覆盖，也不会改变旧 Dataset 的发布指针。
 * </pre>
 */
@Configuration
@ConditionalOnProperty(prefix = "platform.poc.bootstrap", name = "enabled", havingValue = "true")
public class OdsOrderV2PocDatasetReadModelBootstrapConfiguration {

    private static final Logger log =
            LoggerFactory.getLogger(OdsOrderV2PocDatasetReadModelBootstrapConfiguration.class);

    @Bean
    ApplicationRunner registerOdsOrderV2PocDatasetReadContract(DatasetReadContractRegistryService registry) {
        return arguments -> {
            var contract = OdsOrderV2PocReadModel.datasetReadContract();
            // registerDraft 对相同身份与相同 digest 幂等；重复启动不会产生新版本。
            var registration = registry.registerDraft(contract);
            var published = registry.publish(contract.identity());
            log.info(
                    "Published ODS Order v2 POC Dataset Read Contract bootstrap completed: datasetId={}, "
                            + "contractId={}, contractVersion={}, schemaVersion={}, contractDigest={}, "
                            + "registrationCreated={}, status={}",
                    contract.identity().datasetId(),
                    contract.identity().contractId(),
                    contract.identity().contractVersion(),
                    contract.identity().schemaVersion(),
                    contract.identity().contractDigest(),
                    registration.created(),
                    published.status()
            );
        };
    }
}
