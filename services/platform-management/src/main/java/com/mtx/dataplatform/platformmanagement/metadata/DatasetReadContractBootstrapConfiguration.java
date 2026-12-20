package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.catalog.DatasetCatalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 按业务数据集声明统一登记并发布 Dataset Read Contract。
 *
 * <p>用途：这是平台侧唯一的契约登记入口。它消费 {@link DatasetCatalog} 中的全部声明，
 * 不包含任何具体数据集的名字或分支，因此新增业务数据集时本类无需修改。</p>
 *
 * <p>幂等与生命周期语义：</p>
 * <ol>
 *   <li>登记走 Registry 的 {@code registerDraft}：相同身份与相同摘要重复登记幂等，不会产生新版本。</li>
 *   <li>发布只允许 DRAFT → PUBLISHED；已 PUBLISHED 的版本重复发布幂等。</li>
 *   <li>DEPRECATED / RETIRED 版本不会被启动初始化器「复活」：此时仅记录告警并跳过，
 *       避免一次重启改写已下线版本的生命周期。</li>
 *   <li>正文冲突（同身份不同摘要）会由 Registry 抛异常，使启动失败而不是静默覆盖。</li>
 * </ol>
 *
 * <p>默认关闭：仅在 {@code platform.poc.bootstrap.enabled=true} 时装配。业务数据集声明本身与
 * 开关无关，开关只控制「是否在启动时自动登记并发布」。</p>
 */
@Configuration
@ConditionalOnProperty(prefix = "platform.poc.bootstrap", name = "enabled", havingValue = "true")
public class DatasetReadContractBootstrapConfiguration {

    private static final Logger log = LoggerFactory.getLogger(DatasetReadContractBootstrapConfiguration.class);

    @Bean
    ApplicationRunner registerDeclaredDatasetReadContracts(DatasetCatalog catalog,
                                                          DatasetReadContractRegistryService registry) {
        return arguments -> {
            for (DatasetReadContract contract : catalog.readContracts()) {
                registerAndPublish(registry, contract);
            }
        };
    }

    private static void registerAndPublish(DatasetReadContractRegistryService registry,
                                           DatasetReadContract contract) {
        var registration = registry.registerDraft(contract);
        var stored = registration.status();
        if (stored == DatasetReadContract.Status.DRAFT) {
            stored = registry.publish(contract.identity()).status();
        } else if (stored != DatasetReadContract.Status.PUBLISHED) {
            // 已下线版本保持原状：启动初始化器不负责回滚生命周期决策。
            log.warn("Declared Dataset Read Contract is not publishable from state {}; skipped: "
                            + "datasetId={}, contractId={}, contractVersion={}, schemaVersion={}",
                    stored, contract.identity().datasetId(), contract.identity().contractId(),
                    contract.identity().contractVersion(), contract.identity().schemaVersion());
            return;
        }
        log.info(
                "Published POC Dataset Read Contract bootstrap completed: datasetId={}, contractId={}, "
                        + "contractVersion={}, schemaVersion={}, contractDigest={}, registrationCreated={}, status={}",
                contract.identity().datasetId(),
                contract.identity().contractId(),
                contract.identity().contractVersion(),
                contract.identity().schemaVersion(),
                contract.identity().contractDigest(),
                registration.created(),
                stored
        );
    }
}
