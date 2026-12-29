package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.workerruntime.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.workerruntime.doris.DorisWorkerOutputConfiguration;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.FileSystemResource;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 不连接 Doris。确认 Writer 只在显式启用后出现，并且使用已有的 dorisDataSource。
 */
class DorisWorkerOutputWriterConfigurationTest {

    private static final Path MAIN_RESOURCES = Path.of("src/main/resources");
    private static final Path TEST_RESOURCES = Path.of("src/test/resources");

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(DorisDataSourceConfiguration.class, DorisWorkerOutputConfiguration.class)
            .withBean(
                    "publishedDatasetVersionClient",
                    PublishedDatasetVersionClient.class,
                    PublishedDatasetVersionClientStub::create)
            .withPropertyValues(
                    "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/worker_runtime_marker",
                    "spring.datasource.username=worker_runtime_app",
                    "spring.datasource.password=metadata-secret",
                    "spring.datasource.hikari.initialization-fail-timeout=-1");

    @Test
    void defaultLocalDoesNotCreateDorisDataSourceOrWriter() throws IOException {
        assertThat(resolved(MAIN_RESOURCES, "application-local.yml", "platform.doris.enabled")).isEqualTo("false");
        runner.withPropertyValues("platform.doris.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("dorisDataSource");
                    assertThat(context).doesNotHaveBean(DorisWorkerOutputWriter.class);
                });
    }

    @Test
    void testProfileDoesNotCreateDorisDataSourceOrWriter() throws IOException {
        assertThat(resolved(MAIN_RESOURCES, "application-test.yml", "platform.doris.enabled")).isEqualTo("false");
        assertThat(Files.readString(TEST_RESOURCES.resolve("application-test.yml"))).contains("enabled: false");
        runner.withPropertyValues("platform.doris.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("dorisDataSource");
                    assertThat(context).doesNotHaveBean(DorisWorkerOutputWriter.class);
                });
    }

    @Test
    void explicitLocalEnableUsesExistingDorisDataSource() throws IOException {
        String url = resolved(MAIN_RESOURCES, "application-local.yml", "platform.doris.datasource.url");
        String username = resolved(MAIN_RESOURCES, "application-local.yml", "platform.doris.datasource.username");
        assertThat(url).isEqualTo("jdbc:mysql://192.168.0.198:9030/data_platform_poc");
        assertThat(username).isEqualTo("root");
        assertThat(resolved(MAIN_RESOURCES, "application-local.yml", "platform.doris.datasource.password")).isEmpty();

        runner.withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + url,
                        "platform.doris.datasource.username=" + username,
                        "platform.doris.datasource.password=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(PublishedDatasetVersionClient.class);
                    assertThat(context).getBeans(DataSource.class).hasSize(2);
                    HikariDataSource doris = context.getBean("dorisDataSource", HikariDataSource.class);
                    DorisWorkerOutputWriter writer = context.getBean(DorisWorkerOutputWriter.class);
                    assertThat(writer.dataSource()).isSameAs(doris);
                    assertThat(context.getBean(DataSource.class)).isNotSameAs(doris);
                    context.close();
                    assertThat(doris.isClosed()).isTrue();
                });
    }

    private static String resolved(Path directory, String fileName, String key) throws IOException {
        List<PropertySource<?>> loaded = new YamlPropertySourceLoader().load(
                fileName,
                new FileSystemResource(directory.resolve(fileName)));
        MutablePropertySources sources = new MutablePropertySources();
        for (PropertySource<?> source : loaded) {
            sources.addLast(source);
        }
        String value = new PropertySourcesPropertyResolver(sources).getProperty(key);
        return value == null ? "" : value;
    }

    /**
     * 切片不扫描 ads 包，由本测试显式提供控制面客户端 mock。
     * 不能使用同包 {@code @TestConfiguration}：会被 {@code DorisWorkerOutputConfiguration}
     * 的 {@code @ComponentScan} 扫进其他切片测试。
     * 必须使用带 Bean 名的 {@code withBean(String, Class, Supplier)}，避免与
     * {@code withBean(Class, Object...)} 重载冲突导致 mock 未注册。
     */
    static final class PublishedDatasetVersionClientStub {

        static PublishedDatasetVersionClient create() {
            return mock(PublishedDatasetVersionClient.class);
        }
    }
}
