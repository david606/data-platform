package com.mtx.dataplatform.dataservice.doris;

import com.mtx.dataplatform.dataservice.queryexecution.reader.DorisPhysicalReader;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 不连接 Doris，也不连接 MySQL。
 * 迁移策略是空操作，只核对 DataSource、Flyway 和 Doris PhysicalReader 的装配边界。
 */
class DorisDataSourceConfigurationTest {

    private static final String FICTIONAL_POC_URL =
            "jdbc:mysql://doris-assembly.invalid:9030/data_platform_poc";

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
                    "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/data_service_assembly_marker",
                    "spring.datasource.username=data_service_app",
                    "spring.datasource.password=metadata-secret",
                    "spring.datasource.hikari.initialization-fail-timeout=-1",
                    "spring.datasource.hikari.connection-timeout=500");

    @Test
    void disabledDorisLeavesOnlyMysqlDataSourceAndNoDorisReader() {
        runner.withUserConfiguration(DorisPhysicalReader.class)
                .withPropertyValues("platform.doris.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("dorisDataSource");
                    assertThat(context).doesNotHaveBean(DorisPhysicalReader.class);
                    assertThat(context).getBeans(DataSource.class).hasSize(1);
                    HikariDataSource mysql = context.getBean("dataSource", HikariDataSource.class);
                    assertThat(context.getBean(DataSource.class)).isSameAs(mysql);
                    assertThat(mysql.getJdbcUrl()).contains("data_service_assembly_marker");
                    assertThat(context.getBean(JdbcTemplate.class).getDataSource()).isSameAs(mysql);
                    assertThat(context.getBean(DataSourceTransactionManager.class).getDataSource()).isSameAs(mysql);
                    assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource()).isSameAs(mysql);
                    context.close();
                    assertThat(mysql.isClosed()).isTrue();
                });
    }

    @Test
    void missingDorisFlagBehavesLikeDisabled() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean("dorisDataSource");
            assertThat(context).getBeans(DataSource.class).hasSize(1);
        });
    }

    @Test
    void enabledDorisCreatesSeparatePoolAndKeepsMysqlPrimaryForFlyway() {
        runner.withPropertyValues(
                "platform.doris.enabled=true",
                "platform.doris.datasource.url=" + FICTIONAL_POC_URL,
                "platform.doris.datasource.username=doris-assembly",
                "platform.doris.datasource.password=").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).getBeans(DataSource.class).hasSize(2);
            HikariDataSource mysql = context.getBean("dataSource", HikariDataSource.class);
            HikariDataSource doris = context.getBean("dorisDataSource", HikariDataSource.class);
            assertThat(context.getBean(DataSource.class)).isSameAs(mysql);
            assertThat(context.getBean(DataSource.class)).isNotSameAs(doris);
            assertThat(mysql.getJdbcUrl()).contains("data_service_assembly_marker");
            assertThat(doris.getJdbcUrl()).isEqualTo(FICTIONAL_POC_URL);
            assertThat(doris.getUsername()).isEqualTo("doris-assembly");
            assertThat(doris.getPoolName()).isEqualTo("data-service-doris");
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
    void canonicalEnvironmentVariableBindsTheEffectiveDorisConnectionTimeout() {
        runner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                        new SystemEnvironmentPropertySource(
                                "test-environment",
                                Map.of("PLATFORM_DORIS_DATASOURCE_CONNECTION_TIMEOUT", "250ms"))))
                .withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + FICTIONAL_POC_URL,
                        "platform.doris.datasource.username=doris-assembly",
                        "platform.doris.datasource.password=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    HikariDataSource doris = context.getBean("dorisDataSource", HikariDataSource.class);
                    assertThat(doris.getConnectionTimeout()).isEqualTo(250L);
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
    void enabledWithNonPocDatabaseUrlFailsBeforeConnecting() {
        runner.withPropertyValues(
                "platform.doris.enabled=true",
                "platform.doris.datasource.url=jdbc:mysql://doris-assembly.invalid:9030/other_database",
                "platform.doris.datasource.username=doris-assembly",
                "platform.doris.datasource.password=").run(context -> {
            Throwable cause = rootCause(context.getStartupFailure());
            assertThat(cause).isInstanceOf(IllegalArgumentException.class);
            assertThat(cause.getMessage()).contains("data_platform_poc");
        });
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