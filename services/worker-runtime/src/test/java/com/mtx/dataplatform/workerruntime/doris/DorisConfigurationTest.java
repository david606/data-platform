package com.mtx.dataplatform.workerruntime.doris;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 不连接 Doris。
 * 确认默认关闭时不会创建连接池，缺地址时失败且异常文本不包含密码。
 */
class DorisConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(DorisDataSourceConfiguration.class);

    @Test
    void doesNotCreateDorisBeanWhenDisabled() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean("dorisDataSource");
        });
    }

    @Test
    void rejectsEnabledConfigurationWithoutUrlAndDoesNotEchoPassword() {
        runner.withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.password=super-secret-value",
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/worker_runtime_db",
                        "spring.datasource.username=worker_runtime_app",
                        "spring.datasource.password=metadata-secret",
                        "spring.datasource.hikari.initialization-fail-timeout=-1")
                .run(context -> {
                    Throwable failure = context.getStartupFailure();
                    assertThat(failure).isNotNull();
                    Throwable cause = rootCause(failure);
                    assertThat(cause.getMessage()).isEqualTo("未配置 Doris JDBC URL");
                    assertThat(cause.getMessage()).doesNotContain("super-secret-value");
                    assertThat(cause.getMessage()).doesNotContain("metadata-secret");
                });
    }

    /**
     * 把 Spring Boot 的 DataSource、JdbcTemplate、事务管理器和 Flyway 自动配置一起启动。
     * 迁移策略是空操作，所以这里只核对 Bean 身份，不会连接 MySQL 或 Doris。
     */
    @Test
    void disabledDorisLeavesMysqlToBootAutoConfiguration() {
        wiredRunner(false).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean("dorisDataSource");
            assertThat(context).getBeans(DataSource.class).hasSize(1);
            HikariDataSource mysql = context.getBean("dataSource", HikariDataSource.class);
            assertThat(context.getBean(DataSource.class)).isSameAs(mysql);
            assertThat(mysql.getJdbcUrl()).contains("worker_runtime_marker");
            assertThat(context.getBean(JdbcTemplate.class).getDataSource()).isSameAs(mysql);
            assertThat(context.getBean(DataSourceTransactionManager.class).getDataSource()).isSameAs(mysql);
            assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource()).isSameAs(mysql);
            context.close();
            assertThat(mysql.isClosed()).isTrue();
        });
    }

    @Test
    void enabledDorisKeepsMysqlPrimaryAndSeparateFromDoris() {
        wiredRunner(true).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).getBeans(DataSource.class).hasSize(2);
            HikariDataSource mysql = context.getBean("dataSource", HikariDataSource.class);
            HikariDataSource doris = context.getBean("dorisDataSource", HikariDataSource.class);
            assertThat(context.getBean(DataSource.class)).isSameAs(mysql);
            assertThat(mysql.getJdbcUrl()).contains("worker_runtime_marker");
            assertThat(doris.getJdbcUrl()).isEqualTo("jdbc:mysql://192.168.0.198:9030/data_platform_poc");
            assertThat(doris.getUsername()).isEqualTo("root");
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            DataSourceTransactionManager transactions = context.getBean(DataSourceTransactionManager.class);
            assertThat(jdbc.getDataSource()).isSameAs(mysql);
            assertThat(transactions.getDataSource()).isSameAs(mysql);
            assertThat(transactions.getDataSource()).isNotSameAs(doris);
            assertThat(context.getBean(Flyway.class).getConfiguration().getDataSource()).isSameAs(mysql);
            assertThat(context).getBeans(DataSourceTransactionManager.class).hasSize(1);
            context.close();
            assertThat(mysql.isClosed()).isTrue();
            assertThat(doris.isClosed()).isTrue();
        });
    }

    private ApplicationContextRunner wiredRunner(boolean dorisEnabled) {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class,
                        JdbcTemplateAutoConfiguration.class,
                        DataSourceTransactionManagerAutoConfiguration.class,
                        FlywayAutoConfiguration.class))
                .withUserConfiguration(DorisDataSourceConfiguration.class)
                .withBean(FlywayMigrationStrategy.class, () -> flyway -> {
                })
                .withPropertyValues(
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/worker_runtime_marker",
                        "spring.datasource.username=worker_runtime_app",
                        "spring.datasource.password=metadata-secret",
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "spring.datasource.hikari.connection-timeout=500");
        if (!dorisEnabled) {
            return runner.withPropertyValues("platform.doris.enabled=false");
        }
        return runner.withPropertyValues(
                "platform.doris.enabled=true",
                "platform.doris.datasource.url=jdbc:mysql://192.168.0.198:9030/data_platform_poc",
                "platform.doris.datasource.username=root",
                "platform.doris.datasource.password=");
    }

    @Test
    void acceptsOnlyPocDatabase() {
        assertThat(DorisJdbcUrls.requirePocDatabase(
                "jdbc:mysql://example:9030/data_platform_poc"))
                .isEqualTo("data_platform_poc");
        assertThatThrownBy(() -> DorisJdbcUrls.requirePocDatabase(
                "jdbc:mysql://example:9030/doris_poc"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DorisJdbcUrls.requirePocDatabase(
                "jdbc:mysql://example:9030/trade_warehouse"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DorisJdbcUrls.requirePocDatabase(
                "jdbc:mysql://user:secret@example:9030/data_platform_poc"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
