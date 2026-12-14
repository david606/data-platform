package com.mtx.dataplatform.workerruntime.doris;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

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
