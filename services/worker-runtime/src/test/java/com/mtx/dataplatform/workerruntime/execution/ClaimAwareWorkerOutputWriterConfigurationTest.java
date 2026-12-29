package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.workerruntime.doris.DorisWorkerOutputConfiguration;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.Arrays;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.logging.Logger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 不连接 Doris。确认 ClaimAware 的限定 Writer 随 platform.doris.enabled 切换，
 * 并且 ExecutionResultService 始终拿到 Local Writer。
 */
class ClaimAwareWorkerOutputWriterConfigurationTest {

    private static final String FICTIONAL_DORIS_URL =
            "jdbc:mysql://doris-wiring-test.invalid:9030/data_platform_poc";
    private static final String FICTIONAL_DORIS_USERNAME = "doris-wiring-test";
    private static final String FICTIONAL_METADATA_URL =
            "jdbc:mysql://metadata-wiring-test.invalid:3306/worker_runtime_marker";
    private static final String METADATA_USERNAME = "worker_runtime_app";
    private static final String METADATA_PASSWORD = "metadata-secret";

    @TempDir
    private Path outputRoot;

    @Test
    void disabledPropertyReusesLocalWriterAndDoesNotCreateDorisBeans() {
        assertLocalWriterWithoutDoris(runner().withPropertyValues("platform.doris.enabled=false"));
    }

    @Test
    void missingPropertyReusesLocalWriterAndDoesNotCreateDorisBeans() {
        assertLocalWriterWithoutDoris(runner());
    }

    @Test
    void enabledClaimAwareReceivesAdapterWhileExecutionResultKeepsLocalWriter() {
        runner().withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + FICTIONAL_DORIS_URL,
                        "platform.doris.datasource.username=" + FICTIONAL_DORIS_USERNAME,
                        "platform.doris.datasource.password=not-a-real-password",
                        "platform.doris.datasource.connection-timeout=250ms")
                .run(context -> {
                    assertThat(context).hasNotFailed();

                    LocalWorkerOutputWriter local = context.getBean(
                            "localWorkerOutputWriter", LocalWorkerOutputWriter.class);
                    Object claimAwareWriter = context.getBean(
                            ClaimAwareWorkerOutputWriterConfiguration.CLAIM_AWARE_WRITER_BEAN_NAME);
                    assertThat(claimAwareWriter).isInstanceOf(DorisWorkerOutputWriterAdapter.class);
                    assertThat(claimAwareWriter).isNotSameAs(local);

                    ClaimAwareExecutionResultService claimAware =
                            context.getBean(ClaimAwareExecutionResultService.class);
                    ExecutionResultService executionResult = context.getBean(ExecutionResultService.class);
                    assertThat(ReflectionTestUtils.getField(claimAware, "outputWriter"))
                            .isSameAs(claimAwareWriter);
                    assertThat(ReflectionTestUtils.getField(executionResult, "outputWriter"))
                            .isSameAs(local);

                    BeanDefinitionRegistry registry = (BeanDefinitionRegistry) context.getBeanFactory();
                    assertThat(registry.containsBeanDefinition(
                            ClaimAwareWorkerOutputWriterConfiguration.LOCAL_WRITER_BEAN_NAME)).isTrue();
                    assertThat(registry.containsBeanDefinition(
                            ClaimAwareWorkerOutputWriterConfiguration.CLAIM_AWARE_WRITER_BEAN_NAME)).isTrue();
                    assertThat(registry.isAlias(
                            ClaimAwareWorkerOutputWriterConfiguration.CLAIM_AWARE_WRITER_BEAN_NAME)).isFalse();
                    assertThat(registry.getAliases(
                            ClaimAwareWorkerOutputWriterConfiguration.LOCAL_WRITER_BEAN_NAME)).isEmpty();
                    assertThat(localDefinitionNames(registry)).containsExactly(
                            ClaimAwareWorkerOutputWriterConfiguration.LOCAL_WRITER_BEAN_NAME);
                    assertThat(context).doesNotHaveBean("guardedDataSource");

                    HikariDataSource metadata = context.getBean("dataSource", HikariDataSource.class);
                    HikariDataSource doris = context.getBean("dorisDataSource", HikariDataSource.class);
                    assertThat(metadata.getHikariPoolMXBean()).isNull();
                    assertThat(doris.getHikariPoolMXBean()).isNull();
                    assertThat(metadata.isRunning()).isFalse();
                    assertThat(doris.isRunning()).isFalse();
                    context.close();
                });
    }

    private void assertLocalWriterWithoutDoris(ApplicationContextRunner current) {
        current.run(context -> {
            assertThat(context).hasNotFailed();
            LocalWorkerOutputWriter local = context.getBean(
                    "localWorkerOutputWriter", LocalWorkerOutputWriter.class);
            Object claimAwareWriter = context.getBean(
                    ClaimAwareWorkerOutputWriterConfiguration.CLAIM_AWARE_WRITER_BEAN_NAME);
            assertThat(claimAwareWriter).isSameAs(local);
            assertThat(claimAwareWriter).isNotInstanceOf(DorisWorkerOutputWriterAdapter.class);

            ClaimAwareExecutionResultService claimAware =
                    context.getBean(ClaimAwareExecutionResultService.class);
            ExecutionResultService executionResult = context.getBean(ExecutionResultService.class);
            assertThat(ReflectionTestUtils.getField(claimAware, "outputWriter")).isSameAs(local);
            assertThat(ReflectionTestUtils.getField(executionResult, "outputWriter")).isSameAs(local);

            BeanDefinitionRegistry registry = (BeanDefinitionRegistry) context.getBeanFactory();
            assertThat(registry.containsBeanDefinition(
                    ClaimAwareWorkerOutputWriterConfiguration.LOCAL_WRITER_BEAN_NAME)).isTrue();
            assertThat(registry.containsBeanDefinition(
                    ClaimAwareWorkerOutputWriterConfiguration.CLAIM_AWARE_WRITER_BEAN_NAME)).isFalse();
            assertThat(registry.isAlias(
                    ClaimAwareWorkerOutputWriterConfiguration.CLAIM_AWARE_WRITER_BEAN_NAME)).isTrue();
            assertThat(registry.getAliases(ClaimAwareWorkerOutputWriterConfiguration.LOCAL_WRITER_BEAN_NAME))
                    .containsExactly(ClaimAwareWorkerOutputWriterConfiguration.CLAIM_AWARE_WRITER_BEAN_NAME);
            assertThat(localDefinitionNames(registry)).containsExactly(
                    ClaimAwareWorkerOutputWriterConfiguration.LOCAL_WRITER_BEAN_NAME);

            assertThat(context).doesNotHaveBean(DorisWorkerOutputWriter.class);
            assertThat(context).doesNotHaveBean(DorisWorkerOutputWriterAdapter.class);
            assertThat(context).doesNotHaveBean("dorisDataSource");
            assertThat(context).doesNotHaveBean(HikariDataSource.class);
            assertThat(context.getBean("guardedDataSource")).isInstanceOf(GuardedDataSource.class);
        });
    }

    private static String[] localDefinitionNames(BeanDefinitionRegistry registry) {
        return Arrays.stream(registry.getBeanDefinitionNames())
                .filter(name -> LocalWorkerOutputWriter.class.getName().equals(
                        registry.getBeanDefinition(name).getBeanClassName()))
                .toArray(String[]::new);
    }

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withUserConfiguration(
                        ContextFixtures.class,
                        LocalWorkerOutputWriter.class,
                        ClaimAwareWorkerOutputWriterConfiguration.class,
                        DorisDataSourceConfiguration.class,
                        DorisWorkerOutputConfiguration.class,
                        WorkerOutputRegistrationRepository.class,
                        ClaimAwareExecutionResultService.class,
                        ExecutionResultService.class)
                .withBean(PublishedDatasetVersionClient.class, () -> mock(PublishedDatasetVersionClient.class))
                .withPropertyValues(
                        "worker-runtime.output.root=" + outputRoot.toAbsolutePath(),
                        "spring.datasource.url=" + FICTIONAL_METADATA_URL,
                        "spring.datasource.username=" + METADATA_USERNAME,
                        "spring.datasource.password=" + METADATA_PASSWORD,
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "spring.datasource.hikari.minimum-idle=0");
    }

    @Configuration(proxyBeanMethods = false)
    static class ContextFixtures {

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        /**
         * Doris 未启用时提供唯一数据源。任何取连接都会失败，用来证明上下文启动没有访问数据库。
         */
        @Bean(name = "guardedDataSource")
        @ConditionalOnProperty(
                prefix = "platform.doris", name = "enabled", havingValue = "false", matchIfMissing = true)
        DataSource guardedDataSource() {
            return new GuardedDataSource();
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        TransactionTemplate transactionTemplate(PlatformTransactionManager transactionManager) {
            return new TransactionTemplate(transactionManager);
        }
    }

    /**
     * 不建立物理连接。getConnection 被调用时直接失败。
     */
    private static final class GuardedDataSource implements DataSource {
        @Override
        public Connection getConnection() {
            throw new IllegalStateException("JDBC connection requested");
        }

        @Override
        public Connection getConnection(String username, String password) {
            throw new IllegalStateException("JDBC connection requested");
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            throw new SQLFeatureNotSupportedException("unwrap");
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }

        @Override
        public java.io.PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(java.io.PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() {
            return Logger.getLogger(GuardedDataSource.class.getName());
        }
    }
}
