package com.mtx.dataplatform.workerruntime.execution.ods;

import com.mtx.dataplatform.workerruntime.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.workerruntime.doris.DorisWorkerOutputConfiguration;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 轻量装配：Doris 开启时两个 ODS Source 与 {@link OdsRowReader} 一并注册。
 *
 * <p>不连接真实 Doris；数据源 URL 指向无效主机，仅验证 Bean 图。</p>
 */
class OdsRowReaderSpringConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(DorisDataSourceConfiguration.class, DorisWorkerOutputConfiguration.class)
            .withBean(
                    "publishedDatasetVersionClient",
                    PublishedDatasetVersionClient.class,
                    ClientStub::create)
            .withPropertyValues(
                    "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/worker_runtime_marker",
                    "spring.datasource.username=worker_runtime_app",
                    "spring.datasource.password=metadata-secret",
                    "spring.datasource.hikari.initialization-fail-timeout=-1",
                    "platform.doris.enabled=true",
                    "platform.doris.datasource.url=jdbc:mysql://doris.invalid:9030/data_platform_poc",
                    "platform.doris.datasource.username=root",
                    "platform.doris.datasource.password=");

    @Test
    void registersBothSourcesAndOdsRowReaderWhenDorisEnabled() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(MeituanOrderOdsRowSource.class);
            assertThat(context).hasSingleBean(FuiouPaymentOdsRowSource.class);
            assertThat(context).hasSingleBean(OdsRowReader.class);
            assertThat(context.getBeansOfType(OdsRowTableSource.class)).hasSize(2);
            context.close();
        });
    }

    @Test
    void doesNotRegisterReaderOrSourcesWhenDorisDisabled() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        DorisDataSourceConfiguration.class, DorisWorkerOutputConfiguration.class)
                .withPropertyValues("platform.doris.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(OdsRowReader.class);
                    assertThat(context).doesNotHaveBean(MeituanOrderOdsRowSource.class);
                    assertThat(context).doesNotHaveBean(FuiouPaymentOdsRowSource.class);
                });
    }

    static final class ClientStub {
        static PublishedDatasetVersionClient create() {
            return mock(PublishedDatasetVersionClient.class);
        }
    }
}
