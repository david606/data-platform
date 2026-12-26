package com.mtx.dataplatform.workerruntime.doris;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.FileSystemResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 读取 main resources 里的 Profile 文件，确认 dev 只指向 dev 集群，
 * test、prod 不会带上任一开发环境的 Doris 地址。不启动 Worker，也不连接 Doris。
 */
class DorisProfileConfigurationTest {

    private static final String LOCAL_DORIS_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String DEV_DORIS_URL = "jdbc:mysql://192.168.1.50:9030/data_platform_poc";
    private static final Path MAIN_RESOURCES = Path.of("src/main/resources");

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(DorisDataSourceConfiguration.class)
            .withPropertyValues(
                    "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/worker_runtime_db",
                    "spring.datasource.username=worker_runtime_app",
                    "spring.datasource.password=metadata-secret",
                    "spring.datasource.hikari.initialization-fail-timeout=-1");

    @Test
    void localProfileResolvesAlienwareUrlWithoutCreatingPool() throws IOException {
        assertThat(resolved("application-local.yml", "platform.doris.datasource.url")).isEqualTo(LOCAL_DORIS_URL);
        assertThat(resolved("application-local.yml", "platform.doris.datasource.username")).isEqualTo("root");
        assertThat(resolved("application-local.yml", "platform.doris.datasource.password")).isEmpty();
        assertThat(resolved("application-local.yml", "platform.doris.enabled")).isEqualTo("false");
        assertThat(Files.readString(MAIN_RESOURCES.resolve("application.yml"))).doesNotContain("192.168.0.198");

        runner.withPropertyValues("platform.doris.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("dorisDataSource");
                });
    }

    /**
     * dev 默认启用 Doris 且只指向 dev 集群；test / prod 不内置地址，不会退回任一开发环境。
     */
    @Test
    void devPointsToDevClusterAndTestProdHaveNoEmbeddedAddress() throws IOException {
        String devFile = "application-dev.yml";
        assertThat(Files.readString(MAIN_RESOURCES.resolve(devFile))).doesNotContain("192.168.0.198");
        assertThat(resolved(devFile, "platform.doris.enabled")).isEqualTo("true");
        assertThat(resolved(devFile, "platform.doris.datasource.url")).isEqualTo(DEV_DORIS_URL);
        assertThat(resolved(devFile, "platform.doris.datasource.username")).isEqualTo("root");
        assertThat(resolved(devFile, "platform.doris.datasource.password")).isEmpty();

        for (String profile : List.of("test", "prod")) {
            String fileName = "application-" + profile + ".yml";
            String text = Files.readString(MAIN_RESOURCES.resolve(fileName));
            assertThat(text).doesNotContain("192.168.0.198");
            assertThat(text).doesNotContain("192.168.1.50");
            assertThat(resolved(fileName, "platform.doris.enabled")).isEqualTo("false");
            assertThat(resolved(fileName, "platform.doris.datasource.url")).isEmpty();
            assertThat(resolved(fileName, "platform.doris.datasource.username")).isEmpty();
            assertThat(resolved(fileName, "platform.doris.datasource.password")).isEmpty();
        }
    }

    @Test
    void devFailsWhenDorisEnabledWithoutUrlAndDoesNotEchoPassword() {
        runner.withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=",
                        "platform.doris.datasource.username=",
                        "platform.doris.datasource.password=super-secret-value")
                .run(context -> {
                    Throwable failure = context.getStartupFailure();
                    assertThat(failure).isNotNull();
                    Throwable cause = failure;
                    while (cause.getCause() != null) {
                        cause = cause.getCause();
                    }
                    assertThat(cause.getMessage()).isEqualTo("未配置 Doris JDBC URL");
                    assertThat(cause.getMessage()).doesNotContain("super-secret-value");
                    assertThat(cause.getMessage()).doesNotContain("metadata-secret");
                });
    }

    private static String resolved(String fileName, String key) throws IOException {
        List<PropertySource<?>> loaded = new YamlPropertySourceLoader().load(
                fileName,
                new FileSystemResource(MAIN_RESOURCES.resolve(fileName)));
        MutablePropertySources sources = new MutablePropertySources();
        for (PropertySource<?> source : loaded) {
            sources.addLast(source);
        }
        String value = new PropertySourcesPropertyResolver(sources).getProperty(key);
        return value == null ? "" : value;
    }
}
