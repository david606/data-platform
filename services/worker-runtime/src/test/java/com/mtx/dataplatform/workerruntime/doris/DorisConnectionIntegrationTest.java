package com.mtx.dataplatform.workerruntime.doris;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * local Doris 连通性检查。
 * 默认关闭：未设置 DORIS_IT_ENABLED=true 时不创建连接，普通 Maven 测试不会访问 Alienware。
 * 只执行 VERSION 和当前库查询，不写入，也不访问 doris_poc.events。
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisConnectionIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(DorisConnectionIntegrationTest.class);

    @Test
    void connectsToConfiguredDorisDatabase() {
        String url = requiredEnv("DORIS_JDBC_URL");
        String username = requiredEnv("DORIS_USERNAME");
        String password = envOrEmpty("DORIS_PASSWORD");
        new ApplicationContextRunner()
                .withUserConfiguration(DorisDataSourceConfiguration.class)
                .withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + url,
                        "platform.doris.datasource.username=" + username,
                        "platform.doris.datasource.password=" + password,
                        "platform.doris.datasource.connection-timeout=" + envOr("DORIS_CONNECTION_TIMEOUT", "5000"),
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/worker_runtime_db",
                        "spring.datasource.username=worker_runtime_app",
                        "spring.datasource.password=unused",
                        "spring.datasource.hikari.initialization-fail-timeout=-1")
                .run(context -> {
                    if (context.getStartupFailure() != null) {
                        throw new IllegalStateException("Doris 上下文启动失败", context.getStartupFailure());
                    }
                    DataSource doris = context.getBean("dorisDataSource", DataSource.class);
                    DataSource primary = context.getBean(DataSource.class);
                    assertThat(primary).isNotSameAs(doris);
                    try (Connection connection = doris.getConnection();
                         Statement statement = connection.createStatement()) {
                        String version = singleString(statement, "SELECT VERSION()");
                        String database = singleString(statement, "SELECT DATABASE()");
                        log.info("Doris connected, version={}, database={}", version, database);
                        assertThat(version).isNotBlank();
                        assertThat(database).isEqualTo("data_platform_poc");
                    }
                });
    }

    private static String singleString(Statement statement, String sql) throws Exception {
        try (ResultSet rows = statement.executeQuery(sql)) {
            assertThat(rows.next()).isTrue();
            return rows.getString(1);
        }
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("缺少环境变量 " + name);
        }
        return value;
    }

    private static String envOrEmpty(String name) {
        String value = System.getenv(name);
        return value == null ? "" : value;
    }

    private static String envOr(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
