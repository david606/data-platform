package com.mtx.dataplatform.workerruntime.execution.transform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.executor.DataTransformExecutor;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * {@code DATA_TRANSFORM} 分派装配。
 *
 * <p>Handler 以 {@link DataTransformHandler} 类型由容器收集，本配置不点名渠道实现。
 * Lookup 仍由既有配置按渠道声明；缺少对应 Lookup 时，
 * {@link DataTransformHandlerLookupFilter} 在全部 Registry 后处理器完成注册后、
 * 实例化前移除该 Handler，不使用 {@code @ConditionalOnBean}。</p>
 *
 * <p>某个渠道缺少自己的 Lookup，不影响其他渠道 Handler，也不阻止
 * {@link DataTransformExecutor} 装配。未注册的 {@code transformId} 仍由
 * Executor 失败关闭。</p>
 */
@Configuration(proxyBeanMethods = false)
public class DataTransformConfiguration {

    @Bean
    static BeanDefinitionRegistryPostProcessor dataTransformHandlerLookupFilter() {
        return new DataTransformHandlerLookupFilter();
    }

    @Bean
    public DataTransformRegistry dataTransformRegistry(List<DataTransformHandler> handlers) {
        return new DataTransformRegistry(handlers);
    }

    @Bean
    @ConditionalOnProperty(
            prefix = "worker-runtime.executor.data-transform",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    public DataTransformExecutor dataTransformExecutor(
            ObjectMapper objectMapper, DataTransformRegistry registry) {
        return new DataTransformExecutor(objectMapper, registry);
    }
}
