package com.mtx.dataplatform.workerruntime.execution.transform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.transform.DataTransformReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.DataTransformExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.fuiou.FuiouCandidateOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouOrderLookup;
import com.mtx.dataplatform.workerruntime.execution.jd.JdWaimaiOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderItemTransform;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 验证「只有富友 Lookup」时的真实 Spring 装配，不连 Doris / MySQL。
 *
 * <p>Handler 以 {@code @Component} 按接口收集。本测试只提供富友 Lookup，
 * 证明淘宝/京东 Handler 不会因此被拉起，且 {@code DATA_TRANSFORM} Executor 仍可装配。</p>
 */
class DataTransformFuiouOnlyAssemblyTest {

    @Test
    void registersOnlyFuiouHandlerWhenOnlyFuiouLookupIsPresent() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        DataTransformConfiguration.class,
                        HandlerScanConfiguration.class,
                        FuiouOnlyConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(DataTransformExecutor.class);
                    assertThat(context).hasSingleBean(FuiouCandidateOrderHeaderTransform.class);
                    assertThat(context).doesNotHaveBean(TaobaoShangouOrderHeaderTransform.class);
                    assertThat(context).doesNotHaveBean(TaobaoShangouOrderItemTransform.class);
                    assertThat(context).doesNotHaveBean(JdWaimaiOrderHeaderTransform.class);

                    DataTransformRegistry registry = context.getBean(DataTransformRegistry.class);
                    assertThat(registry.transformIds()).containsExactly(
                            DwdFuiouCandidateOrderHeaderRow.TRANSFORM_ID);

                    DataTransformExecutor executor = context.getBean(DataTransformExecutor.class);
                    WorkerExecutionResult unknown = execute(
                            executor, DwdTaobaoShangouOrderHeaderRow.TRANSFORM_ID, "ORDER-1");
                    assertThat(unknown).isEqualTo(WorkerExecutionResult.failed(
                            "TRANSFORM_VALIDATION", "DATA_TRANSFORM_UNKNOWN"));
                });
    }

    private static WorkerExecutionResult execute(
            DataTransformExecutor executor, String transformId, String orderId) {
        String ref = DataTransformReference.format(transformId, orderId);
        String version = DataTransformReference.version(transformId, orderId);
        String content = DataTransformReference.canonicalCommandJson(transformId, orderId);
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-30T00:00:00Z"),
                "dwd-task-1", "dwd-attempt-1", 1L, DataTransformExecutor.TASK_TYPE,
                "pipeline-1", "v1",
                List.of(new ImmutableReference(ref, version)),
                List.of());
        return executor.execute(new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(ref, version, "application/json",
                        content.getBytes(StandardCharsets.UTF_8)))));
    }

    @TestConfiguration(proxyBeanMethods = false)
    @ComponentScan(
            basePackages = {
                    "com.mtx.dataplatform.workerruntime.execution.taobao",
                    "com.mtx.dataplatform.workerruntime.execution.jd",
                    "com.mtx.dataplatform.workerruntime.execution.fuiou"
            },
            useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(
                    type = FilterType.ASSIGNABLE_TYPE,
                    classes = DataTransformHandler.class))
    static class HandlerScanConfiguration {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FuiouOnlyConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        PublishedFuiouOrderLookup publishedFuiouOrderLookup() {
            return mock(PublishedFuiouOrderLookup.class);
        }
    }
}
