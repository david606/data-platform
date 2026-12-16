package com.mtx.dataplatform.platformmanagement.doris;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PM-01 Round 6：通过 DorisDataSourceConfiguration 装配的 dorisDataSource 做只读物理连通性核验。
 * 未设置 PM_ROUND6_DORIS_PROBE=true 时跳过，不访问 Doris。
 */
@EnabledIfEnvironmentVariable(named = "PM_ROUND6_DORIS_PROBE", matches = "true")
class Round6DorisPhysicalConnectivityTest {

    private static final String EXPECTED_DATABASE = "data_platform_poc";

    @Test
    void connectsThroughDorisDataSourceAndRunsReadOnlyMetadataQueries() throws Exception {
        String jdbcUrl = env("DORIS_JDBC_URL");
        assertThat(jdbcUrl).startsWith("jdbc:mysql://").endsWith("/" + EXPECTED_DATABASE);

        new ApplicationContextRunner()
                .withUserConfiguration(DorisDataSourceConfiguration.class)
                .withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + jdbcUrl,
                        "platform.doris.datasource.username=" + env("DORIS_USERNAME"),
                        "platform.doris.datasource.password=" + envOr("DORIS_PASSWORD", ""),
                        "platform.doris.datasource.connection-timeout=" + envOr("DORIS_CONNECTION_TIMEOUT", "5000"),
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/platform_management_marker",
                        "spring.datasource.username=platform_management_app",
                        "spring.datasource.password=unused",
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "spring.datasource.hikari.connection-timeout=500")
                .run(context -> {
                    if (context.getStartupFailure() != null) {
                        throw new IllegalStateException(
                                "Doris 上下文启动失败", context.getStartupFailure());
                    }
                    assertThat(context).hasSingleBean(DorisDataSourceConfiguration.class);
                    HikariDataSource doris = context.getBean("dorisDataSource", HikariDataSource.class);
                    assertThat(doris.getPoolName()).isEqualTo("doris");
                    assertThat(doris.getJdbcUrl()).isEqualTo(jdbcUrl);

                    try (Connection connection = context.getBean("dorisDataSource", DataSource.class).getConnection();
                         Statement statement = connection.createStatement()) {

                        try (ResultSet version = statement.executeQuery("SELECT VERSION()")) {
                            assertThat(version.next()).isTrue();
                            String value = version.getString(1);
                            assertThat(value).isNotBlank();
                            System.out.println("doris_version_prefix="
                                    + value.substring(0, Math.min(80, value.length())));
                        }

                        try (ResultSet database = statement.executeQuery("SELECT DATABASE()")) {
                            assertThat(database.next()).isTrue();
                            assertThat(database.getString(1)).isEqualTo(EXPECTED_DATABASE);
                            System.out.println("doris_database=" + database.getString(1));
                        }

                        try (ResultSet tableCount = statement.executeQuery("""
                                SELECT COUNT(*)
                                FROM information_schema.tables
                                WHERE table_schema = 'data_platform_poc'
                                  AND table_name = 'poc_events'
                                """)) {
                            assertThat(tableCount.next()).isTrue();
                            assertThat(tableCount.getInt(1)).isEqualTo(1);
                            System.out.println("poc_events_table_count=1");
                        }
                    } finally {
                        context.close();
                        assertThat(doris.isClosed()).isTrue();
                    }
                });
    }

    private static String env(String name) {
        String value = System.getenv(name);
        assertThat(value).as("环境变量 %s 必须设置", name).isNotBlank();
        return value;
    }

    private static String envOr(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}