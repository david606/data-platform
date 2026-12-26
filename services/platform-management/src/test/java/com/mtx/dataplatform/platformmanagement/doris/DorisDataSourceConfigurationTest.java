package com.mtx.dataplatform.platformmanagement.doris;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 不连接 Doris，也不连接 MySQL。
 * 迁移策略是空操作，只核对 DataSource 和 Flyway 的 Bean 身份。
 */
class DorisDataSourceConfigurationTest {

    private static final String POC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    /** dev 集群的 Doris 地址；dev Profile 默认指向它，而不是 local 的开发机。 */
    private static final String DEV_DORIS_URL = "jdbc:mysql://192.168.1.50:9030/data_platform_poc";
    private static final Path MAIN_RESOURCES = Path.of("src/main/resources");
    private static final Path TEST_RESOURCES = Path.of("src/test/resources");

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    DataSourceAutoConfiguration.class,
                    JdbcTemplateAutoConfiguration.class,
                    DataSourceTransactionManagerAutoConfiguration.class,
                    FlywayAutoConfiguration.class))
            .withUserConfiguration(DorisDataSourceConfiguration.class)
            .withBean(FlywayMigrationStrategy.class, () -> flyway -> {
            })
            .withPropertyValues(
                    "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/platform_management_marker",
                    "spring.datasource.username=platform_management_app",
                    "spring.datasource.password=metadata-secret",
                    "spring.datasource.hikari.initialization-fail-timeout=-1",
                    "spring.datasource.hikari.connection-timeout=500");

    @Test
    void disabledDorisLeavesOnlyTheMysqlDataSource() {
        runner.withPropertyValues("platform.doris.enabled=false").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean("dorisDataSource");
            assertThat(context).getBeans(DataSource.class).hasSize(1);
            HikariDataSource mysql = context.getBean("dataSource", HikariDataSource.class);
            assertThat(context.getBean(DataSource.class)).isSameAs(mysql);
            assertThat(mysql.getJdbcUrl()).contains("platform_management_marker");
            assertThat(context.getBean(JdbcTemplate.class).getDataSource()).isSameAs(mysql);
            assertThat(context.getBean(DataSourceTransactionManager.class).getDataSource()).isSameAs(mysql);
            assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource()).isSameAs(mysql);
            context.close();
            assertThat(mysql.isClosed()).isTrue();
        });
    }

    @Test
    void enabledDorisCreatesASeparatePoolAndKeepsMysqlPrimaryForFlyway() {
        runner.withPropertyValues(
                "platform.doris.enabled=true",
                "platform.doris.datasource.url=" + POC_URL,
                "platform.doris.datasource.username=root",
                "platform.doris.datasource.password=").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).getBeans(DataSource.class).hasSize(2);
            HikariDataSource mysql = context.getBean("dataSource", HikariDataSource.class);
            HikariDataSource doris = context.getBean("dorisDataSource", HikariDataSource.class);
            assertThat(context.getBean(DataSource.class)).isSameAs(mysql);
            assertThat(context.getBean(DataSource.class)).isNotSameAs(doris);
            assertThat(mysql.getJdbcUrl()).contains("platform_management_marker");
            assertThat(doris.getJdbcUrl()).isEqualTo(POC_URL);
            assertThat(doris.getUsername()).isEqualTo("root");
            assertThat(doris.getPoolName()).isEqualTo("doris");
            assertThat(context.getBean(JdbcTemplate.class).getDataSource()).isSameAs(mysql);
            DataSourceTransactionManager transactions = context.getBean(DataSourceTransactionManager.class);
            assertThat(transactions.getDataSource()).isSameAs(mysql);
            assertThat(transactions.getDataSource()).isNotSameAs(doris);
            assertThat(context).getBeans(DataSourceTransactionManager.class).hasSize(1);
            assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource()).isSameAs(mysql);
            assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource()).isNotSameAs(doris);
            context.close();
            assertThat(mysql.isClosed()).isTrue();
            assertThat(doris.isClosed()).isTrue();
        });
    }

    @Test
    void enabledWithoutUrlFailsAndDoesNotEchoPassword() {
        runner.withPropertyValues(
                "platform.doris.enabled=true",
                "platform.doris.datasource.password=super-secret-value").run(context -> {
            Throwable cause = rootCause(context.getStartupFailure());
            assertThat(cause).isInstanceOf(IllegalStateException.class);
            assertThat(cause.getMessage()).isEqualTo("未配置 Doris JDBC URL");
            assertThat(cause.getMessage()).doesNotContain("super-secret-value");
            assertThat(cause.getMessage()).doesNotContain("metadata-secret");
        });
    }

    @Test
    void enabledWithoutUsernameFailsInsteadOfFallingBack() {
        runner.withPropertyValues(
                "platform.doris.enabled=true",
                "platform.doris.datasource.url=" + POC_URL,
                "platform.doris.datasource.username=",
                "platform.doris.datasource.password=super-secret-value").run(context -> {
            Throwable cause = rootCause(context.getStartupFailure());
            assertThat(cause.getMessage()).isEqualTo("未配置 Doris 用户名");
            assertThat(cause.getMessage()).doesNotContain("super-secret-value");
        });
    }

    @Test
    void rejectsUrlThatIsNotThePocDatabaseOrCarriesCredentials() {
        assertThat(DorisJdbcUrls.requirePocDatabase(POC_URL)).isEqualTo("data_platform_poc");
        assertThatThrownBy(() -> DorisJdbcUrls.requirePocDatabase(
                "jdbc:mysql://example:9030/other_database"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("data_platform_poc");
        assertThatThrownBy(() -> DorisJdbcUrls.requirePocDatabase(
                "jdbc:mysql://user:secret@example:9030/data_platform_poc"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * local 与 dev 的 Doris 边界必须不同，且两个环境都不得回退到对方的地址。
     *
     * <p>local 默认关闭 Doris，地址指向开发机（{@code 192.168.0.198}）；
     * dev 默认启用 Doris，地址指向共享 dev 集群（{@code 192.168.1.50}）。
     * test / prod 不内置任何地址，启用后缺少 URL 或用户名即失败。</p>
     */
    @Test
    void profilesKeepDorisScopedToTheirOwnEnvironment() throws IOException {
        assertThat(resolved("application-local.yml", "platform.doris.enabled")).isEqualTo("false");
        assertThat(resolved("application-local.yml", "platform.doris.datasource.url")).isEqualTo(POC_URL);
        assertThat(resolved("application-local.yml", "platform.doris.datasource.username")).isEqualTo("root");
        assertThat(resolved("application-local.yml", "platform.doris.datasource.password")).isEmpty();
        assertThat(Files.readString(MAIN_RESOURCES.resolve("application.yml"))).doesNotContain("192.168.0.198");
        assertThat(Files.readString(TEST_RESOURCES.resolve("application-test.yml"))).contains("enabled: false");

        // dev：显式启用，且只能指向 dev 集群。
        String devFile = "application-dev.yml";
        assertThat(resolved(devFile, "platform.doris.enabled")).isEqualTo("true");
        assertThat(resolved(devFile, "platform.doris.datasource.url")).isEqualTo(DEV_DORIS_URL);
        assertThat(resolved(devFile, "platform.doris.datasource.username")).isEqualTo("root");
        assertThat(resolved(devFile, "platform.doris.datasource.password")).isEmpty();
        assertThat(Files.readString(MAIN_RESOURCES.resolve(devFile))).doesNotContain("192.168.0.198");

        // test / prod：不内置任何地址，启用即失败，不会退回任一开发环境。
        for (String profile : List.of("test", "prod")) {
            String fileName = "application-" + profile + ".yml";
            assertThat(Files.readString(MAIN_RESOURCES.resolve(fileName))).doesNotContain("192.168.0.198");
            assertThat(resolved(fileName, "platform.doris.enabled")).isEqualTo("false");
            assertThat(resolved(fileName, "platform.doris.datasource.url")).isEmpty();
            assertThat(resolved(fileName, "platform.doris.datasource.username")).isEmpty();
            assertThat(resolved(fileName, "platform.doris.datasource.password")).isEmpty();
        }
    }

    private static String resolved(String fileName, String key) throws IOException {
        List<PropertySource<?>> loaded = new YamlPropertySourceLoader().load(
                fileName, new FileSystemResource(MAIN_RESOURCES.resolve(fileName)));
        MutablePropertySources sources = new MutablePropertySources();
        for (PropertySource<?> source : loaded) {
            sources.addLast(source);
        }
        String value = new PropertySourcesPropertyResolver(sources).getProperty(key);
        return value == null ? "" : value;
    }

    private static Throwable rootCause(Throwable failure) {
        assertThat(failure).isNotNull();
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
