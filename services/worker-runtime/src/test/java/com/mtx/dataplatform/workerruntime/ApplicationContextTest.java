package com.mtx.dataplatform.workerruntime;

import com.mtx.dataplatform.workerruntime.execution.executor.MeituanOrderAdsDailyMetricExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.MeituanOrderDwsDailyAggregateExecutor;
import com.mtx.dataplatform.workerruntime.execution.ods.OdsRowInputResolver;
import com.mtx.dataplatform.workerruntime.execution.ods.OdsRowReader;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <pre>
 * Worker Runtime Spring 上下文测试
 * 用途：验证 Worker Runtime 的基础配置、Bean 装配和定时任务组件能够启动。
 * 1. 不替代 Outbox 发布及执行结果持久化测试。
 * 2. Doris 关闭时 ADS/DWS Executor 与 ODS Reader 不得装配；Resolver 始终装配。
 * </pre>
 */
@SpringBootTest
@ActiveProfiles("test")
class ApplicationContextTest implements DisableWorkerRunner {

    @Autowired
    private ApplicationContext context;

    @DynamicPropertySource
    static void pinDorisDisabled(DynamicPropertyRegistry registry) {
        registry.add("platform.doris.enabled", () -> "false");
    }

    /**
     * <pre>
     * 验证 Worker Runtime 应用上下文启动
     * 用途：确认 Worker Runtime Spring ApplicationContext 能够完成加载。
     * </pre>
     */
    @Test
    void applicationContextLoads() {
        assertThat(context.getBeansOfType(OdsRowInputResolver.class)).hasSize(1);
        assertThat(context.getBeansOfType(OdsRowReader.class)).isEmpty();
        assertThat(context.getBeansOfType(MeituanOrderAdsDailyMetricExecutor.class)).isEmpty();
        assertThat(context.getBeansOfType(MeituanOrderDwsDailyAggregateExecutor.class)).isEmpty();
    }
}

/**
 * Doris 开启时的 Worker 装配验收。与 {@link ApplicationContextTest} 共用 test profile 与
 * {@link DisableWorkerRunner}，只把 {@code platform.doris.enabled} 钉为 true。
 */
@SpringBootTest
@ActiveProfiles("test")
class ApplicationContextDorisEnabledTest implements DisableWorkerRunner {

    @Autowired
    private ApplicationContext context;

    @DynamicPropertySource
    static void pinDorisEnabled(DynamicPropertyRegistry registry) {
        registry.add("platform.doris.enabled", () -> "true");
        registry.add(
                "platform.doris.datasource.url",
                () -> System.getenv().getOrDefault(
                        "DORIS_JDBC_URL",
                        "jdbc:mysql://192.168.1.50:9030/data_platform_poc"));
        registry.add(
                "platform.doris.datasource.username",
                () -> System.getenv().getOrDefault("DORIS_USERNAME", "root"));
        registry.add(
                "platform.doris.datasource.password",
                () -> System.getenv().getOrDefault("DORIS_PASSWORD", ""));
        registry.add("platform.doris.datasource.connection-timeout", () -> "5000");
    }

    @Test
    void registersOdsResolverReaderAndMeituanAdsDwsExecutors() {
        assertThat(context.getBeansOfType(OdsRowInputResolver.class)).hasSize(1);
        assertThat(context.getBeansOfType(OdsRowReader.class)).hasSize(1);
        assertThat(context.getBeansOfType(MeituanOrderAdsDailyMetricExecutor.class)).hasSize(1);
        assertThat(context.getBeansOfType(MeituanOrderDwsDailyAggregateExecutor.class)).hasSize(1);
    }
}
