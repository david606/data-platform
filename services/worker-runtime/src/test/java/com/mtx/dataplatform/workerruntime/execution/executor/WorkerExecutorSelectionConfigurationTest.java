package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

class WorkerExecutorSelectionConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ExecutorConfiguration.class)
            .withBean(ObjectMapper.class, ObjectMapper::new);

    @Test
    void mockModeRegistersOnlyMockExecutor() {
        contextRunner.withPropertyValues("worker-runtime.executor.mock.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(MockWorkerExecutor.class);
                    assertThat(context).doesNotHaveBean(OrderWorkerExecutor.class);
                    assertThat(context.getBean(WorkerExecutorRegistry.class)
                            .resolve("PIPELINE_EXECUTION"))
                            .isSameAs(context.getBean(MockWorkerExecutor.class));
                });
    }

    @Test
    void realModeRegistersOnlyOrderExecutor() {
        contextRunner.withPropertyValues("worker-runtime.executor.mock.enabled=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(OrderWorkerExecutor.class);
                    assertThat(context).doesNotHaveBean(MockWorkerExecutor.class);
                    assertThat(context.getBean(WorkerExecutorRegistry.class)
                            .resolve("PIPELINE_EXECUTION"))
                            .isSameAs(context.getBean(OrderWorkerExecutor.class));
                });
    }

    @Test
    void missingMockModeDefaultsToRealOrderExecutor() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(OrderWorkerExecutor.class);
            assertThat(context).doesNotHaveBean(MockWorkerExecutor.class);
            assertThat(context.getBean(WorkerExecutorRegistry.class)
                    .resolve("PIPELINE_EXECUTION"))
                    .isSameAs(context.getBean(OrderWorkerExecutor.class));
        });
    }

    @Configuration(proxyBeanMethods = false)
    @Import({MockWorkerExecutor.class, OrderWorkerExecutor.class, WorkerExecutorRegistry.class})
    static class ExecutorConfiguration {
    }
}
