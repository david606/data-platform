package com.mtx.dataplatform.workerruntime.execution.ods;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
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
 * {@link OdsRowProperties} 的配置绑定与 Profile YAML 声明。不启动 Worker，不连接 Doris。
 */
class OdsRowPropertiesConfigurationTest {

    private static final Path MAIN_RESOURCES = Path.of("src/main/resources");

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class);

    @Test
    void bindsAllowedTablesFromPropertyValues() {
        contextRunner
                .withPropertyValues(
                        "worker-runtime.ods-row.allowed-tables[0]=ods_meituan_order")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(OdsRowProperties.class).getAllowedTables())
                            .containsExactly("ods_meituan_order");
                });
    }

    @Test
    void defaultsToEmptyAllowListWhenUnconfigured() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(OdsRowProperties.class).getAllowedTables()).isEmpty();
        });
    }

    @Test
    void bindsAllowListLoadedFromDevProfileYaml() throws IOException {
        contextRunner
                .withInitializer(context -> {
                    try {
                        loadYaml(context.getEnvironment().getPropertySources(), "application-dev.yml");
                    } catch (IOException failure) {
                        throw new IllegalStateException(failure);
                    }
                })
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(OdsRowProperties.class).getAllowedTables())
                            .containsExactlyInAnyOrder("ods_meituan_order", "ods_fuiou_payment_push");
                });
    }

    @Test
    void localAndDevProfilesDeclareMeituanOrderInYaml() throws IOException {
        for (String profile : List.of("local", "dev")) {
            String fileName = "application-" + profile + ".yml";
            assertThat(resolved(fileName, "worker-runtime.ods-row.allowed-tables[0]"))
                    .isEqualTo("ods_meituan_order");
            assertThat(resolved(fileName, "worker-runtime.ods-row.allowed-tables[1]"))
                    .isEqualTo("ods_fuiou_payment_push");
        }
    }

    @Test
    void prodProfileDoesNotEmbedOdsRowAllowList() throws IOException {
        String text = Files.readString(MAIN_RESOURCES.resolve("application-prod.yml"));
        assertThat(text).doesNotContain("ods-row");
        assertThat(resolved("application-prod.yml", "worker-runtime.ods-row.allowed-tables[0]"))
                .isEmpty();
    }

    private static void loadYaml(MutablePropertySources target, String fileName) throws IOException {
        List<PropertySource<?>> loaded = new YamlPropertySourceLoader().load(
                fileName,
                new FileSystemResource(MAIN_RESOURCES.resolve(fileName)));
        for (PropertySource<?> source : loaded) {
            target.addLast(source);
        }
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

    @Configuration
    @EnableConfigurationProperties(OdsRowProperties.class)
    static class PropertiesConfiguration {
    }
}