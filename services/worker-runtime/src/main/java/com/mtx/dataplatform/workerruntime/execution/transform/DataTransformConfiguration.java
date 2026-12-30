package com.mtx.dataplatform.workerruntime.execution.transform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.executor.DataTransformExecutor;
import com.mtx.dataplatform.workerruntime.execution.fuiou.FuiouCandidateOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouOrderLookup;
import com.mtx.dataplatform.workerruntime.execution.jd.JdWaimaiOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.jd.PublishedJdWaimaiOdsLookup;
import com.mtx.dataplatform.workerruntime.execution.taobao.PublishedTaobaoShangouOdsLookup;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderItemTransform;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code DATA_TRANSFORM} 分派与渠道 Handler 的显式装配。
 *
 * <p>Lookup 由 {@code DorisWorkerOutputConfiguration} 显式 {@code @Bean} 注册。
 * Handler 不能做成带 {@code @ConditionalOnBean} 的 {@code @Component} 或同级配置
 * {@code @Bean}：该条件在配置类解析阶段求值，可能早于 Lookup 的 Bean 定义登记，
 * 从而漏装。因此在 Registry 创建时按类型查询已存在的 Lookup，只为已出现的渠道
 * 创建 Handler 并登记为单例。</p>
 *
 * <p>某个渠道缺少自己的 Lookup，不影响其他渠道 Handler，也不阻止
 * {@link DataTransformExecutor} 装配。</p>
 */
@Configuration(proxyBeanMethods = false)
public class DataTransformConfiguration {

    @Bean
    public DataTransformRegistry dataTransformRegistry(
            ObjectMapper objectMapper, ConfigurableListableBeanFactory beanFactory) {
        List<DataTransformHandler> handlers = new ArrayList<>();
        PublishedTaobaoShangouOdsLookup taobao =
                uniqueIfPresent(beanFactory, PublishedTaobaoShangouOdsLookup.class);
        if (taobao != null) {
            register(beanFactory, handlers, "taobaoShangouOrderHeaderTransform",
                    new TaobaoShangouOrderHeaderTransform(objectMapper, taobao));
            register(beanFactory, handlers, "taobaoShangouOrderItemTransform",
                    new TaobaoShangouOrderItemTransform(objectMapper, taobao));
        }
        PublishedJdWaimaiOdsLookup jd =
                uniqueIfPresent(beanFactory, PublishedJdWaimaiOdsLookup.class);
        if (jd != null) {
            register(beanFactory, handlers, "jdWaimaiOrderHeaderTransform",
                    new JdWaimaiOrderHeaderTransform(objectMapper, jd));
        }
        PublishedFuiouOrderLookup fuiou =
                uniqueIfPresent(beanFactory, PublishedFuiouOrderLookup.class);
        if (fuiou != null) {
            register(beanFactory, handlers, "fuiouCandidateOrderHeaderTransform",
                    new FuiouCandidateOrderHeaderTransform(objectMapper, fuiou));
        }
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

    private static <T> T uniqueIfPresent(ConfigurableListableBeanFactory beanFactory, Class<T> type) {
        String[] names = beanFactory.getBeanNamesForType(type, false, false);
        if (names.length == 0) {
            return null;
        }
        if (names.length > 1) {
            throw new IllegalStateException("DUPLICATE_LOOKUP_BEAN:" + type.getName());
        }
        return beanFactory.getBean(names[0], type);
    }

    private static void register(
            ConfigurableListableBeanFactory beanFactory,
            List<DataTransformHandler> handlers,
            String beanName,
            DataTransformHandler handler) {
        beanFactory.registerSingleton(beanName, handler);
        handlers.add(handler);
    }
}
