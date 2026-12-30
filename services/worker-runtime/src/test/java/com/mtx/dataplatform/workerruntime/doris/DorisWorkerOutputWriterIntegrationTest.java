package com.mtx.dataplatform.workerruntime.doris;

import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 真实 Doris 写入验证。未设置 DORIS_IT_ENABLED=true 时整个测试跳过，不创建连接。
 * 只写入 data_platform_poc.poc_events 的一条专用身份。本任务未重新确认 UNIQUE KEY DELETE 语义，所以不清理该行。
 *
 * <p>切片只导入 {@link DorisWorkerOutputConfiguration}，不扫描 ads 包，因此用 mock
 * 补齐 {@link PublishedDatasetVersionClient}。本测试不调用该客户端。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisWorkerOutputWriterIntegrationTest {

    @Test
    void writesOneRowAndReadsItBackByIdentity() {
        String url = requiredEnv("DORIS_JDBC_URL");
        DorisJdbcUrls.requirePocDatabase(url);
        String username = requiredEnv("DORIS_USERNAME");
        String password = envOrEmpty("DORIS_PASSWORD");
        String taskId = "doriswit" + UUID.randomUUID().toString().replace("-", "");
        String attemptId = "attempt-1";
        long fencingToken = 7;
        long claimGeneration = 1;
        String content = "{\"b\": 2, \"a\": 1, \"note\": \"中文\"}";

        new ApplicationContextRunner()
                .withUserConfiguration(DorisDataSourceConfiguration.class, DorisWorkerOutputConfiguration.class)
                .withBean(
                        "publishedDatasetVersionClient",
                        PublishedDatasetVersionClient.class,
                        () -> mock(PublishedDatasetVersionClient.class))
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
                    DorisWorkerOutputWriter writer = context.getBean(DorisWorkerOutputWriter.class);
                    assertThat(context.getBean(DataSource.class)).isNotSameAs(doris);

                    DorisWorkerOutputWriter.PhysicalOutput written = writer.write(
                            taskId, attemptId, fencingToken, claimGeneration, content);
                    assertThat(written.physicalLocator()).isEqualTo(
                            "doris://data_platform_poc/poc_events/" + taskId + "/" + attemptId + "/7/1");
                    assertThat(written.contentSizeBytes()).isEqualTo(content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);

                    try (Connection connection = doris.getConnection();
                         PreparedStatement statement = connection.prepareStatement("""
                                 SELECT task_id, attempt_id, fencing_token, claim_generation, output_content
                                 FROM data_platform_poc.poc_events
                                 WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                                 """)) {
                        statement.setString(1, taskId);
                        statement.setString(2, attemptId);
                        statement.setLong(3, fencingToken);
                        statement.setLong(4, claimGeneration);
                        try (ResultSet rows = statement.executeQuery()) {
                            assertThat(rows.next()).isTrue();
                            assertThat(rows.getString("task_id")).isEqualTo(taskId);
                            assertThat(rows.getString("attempt_id")).isEqualTo(attemptId);
                            assertThat(rows.getLong("fencing_token")).isEqualTo(fencingToken);
                            assertThat(rows.getLong("claim_generation")).isEqualTo(claimGeneration);
                            assertThat(rows.getString("output_content")).isEqualTo(content);
                            assertThat(rows.next()).isFalse();
                        }
                    }
                });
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
