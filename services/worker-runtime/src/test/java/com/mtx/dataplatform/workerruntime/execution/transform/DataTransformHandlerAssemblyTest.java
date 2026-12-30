package com.mtx.dataplatform.workerruntime.execution.transform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdJdWaimaiOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.workerruntime.execution.executor.DataTransformExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.fuiou.FuiouCandidateOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouOrderLookup;
import com.mtx.dataplatform.workerruntime.execution.jd.JdWaimaiOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.jd.PublishedJdWaimaiOdsLookup;
import com.mtx.dataplatform.workerruntime.execution.taobao.PublishedTaobaoShangouOdsLookup;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderHeaderTransform;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderItemTransform;
import com.mtx.dataplatform.workerruntime.execution.transform.scanfixtures.duplicate.DuplicateScanTransformHandlerA;
import com.mtx.dataplatform.workerruntime.execution.transform.scanfixtures.duplicate.DuplicateScanTransformHandlerB;
import com.mtx.dataplatform.workerruntime.execution.transform.scanfixtures.service.ServiceStereotypeTransformHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 验证 DATA_TRANSFORM Handler 按接口收集，以及缺 Lookup、重复 ID 的装配边界。
 */
class DataTransformHandlerAssemblyTest {

    @Test
    void registersAllChannelHandlersWhenAllLookupsArePresent() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        DataTransformConfiguration.class,
                        HandlerScanConfiguration.class,
                        AllLookupsConfiguration.class,
                        FuiouLookupConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(TaobaoShangouOrderHeaderTransform.class);
                    assertThat(context).hasSingleBean(TaobaoShangouOrderItemTransform.class);
                    assertThat(context).hasSingleBean(JdWaimaiOrderHeaderTransform.class);
                    assertThat(context).hasSingleBean(FuiouCandidateOrderHeaderTransform.class);
                    assertThat(context.getBean(DataTransformRegistry.class).transformIds())
                            .containsExactlyInAnyOrder(
                                    DwdTaobaoShangouOrderHeaderRow.TRANSFORM_ID,
                                    DwdTaobaoShangouOrderItemRow.TRANSFORM_ID,
                                    DwdJdWaimaiOrderHeaderRow.TRANSFORM_ID,
                                    DwdFuiouCandidateOrderHeaderRow.TRANSFORM_ID);
                });
    }

    @Test
    void registersNoHandlerWhenLookupsAreMissing() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        DataTransformConfiguration.class,
                        HandlerScanConfiguration.class,
                        MapperOnlyConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(DataTransformExecutor.class);
                    assertThat(context).doesNotHaveBean(TaobaoShangouOrderHeaderTransform.class);
                    assertThat(context).doesNotHaveBean(TaobaoShangouOrderItemTransform.class);
                    assertThat(context).doesNotHaveBean(JdWaimaiOrderHeaderTransform.class);
                    assertThat(context).doesNotHaveBean(FuiouCandidateOrderHeaderTransform.class);
                    assertThat(context.getBean(DataTransformRegistry.class).transformIds()).isEmpty();
                });
    }

    @Test
    void duplicateTransformIdFailsStartup() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        DataTransformConfiguration.class,
                        DuplicateHandlerConfiguration.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("DUPLICATE_DATA_TRANSFORM_ID:duplicate-transform");
                });
    }

    @Test
    void duplicateLookupBeanFailsStartup() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        DataTransformConfiguration.class,
                        HandlerScanConfiguration.class,
                        DuplicateLookupConfiguration.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("DUPLICATE_LOOKUP_BEAN:"
                                    + PublishedFuiouOrderLookup.class.getName());
                });
    }

    @Test
    void duplicateTransformIdFromComponentScanFailsStartup() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        DataTransformConfiguration.class,
                        DuplicateScanConfiguration.class,
                        FuiouLookupConfiguration.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("DUPLICATE_DATA_TRANSFORM_ID:duplicate-scan-transform");
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining(DuplicateScanTransformHandlerA.class.getName());
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining(DuplicateScanTransformHandlerB.class.getName());
                });
    }

    @Test
    void keepsHandlerWhenLookupRegisteredByLaterRegistryPostProcessor() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        DataTransformConfiguration.class,
                        HandlerScanConfiguration.class,
                        LateLookupRegistrarConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(FuiouCandidateOrderHeaderTransform.class);
                    assertThat(context).doesNotHaveBean(TaobaoShangouOrderHeaderTransform.class);
                    assertThat(context).doesNotHaveBean(TaobaoShangouOrderItemTransform.class);
                    assertThat(context).doesNotHaveBean(JdWaimaiOrderHeaderTransform.class);
                    assertThat(context.getBean(DataTransformRegistry.class).transformIds())
                            .containsExactly(DwdFuiouCandidateOrderHeaderRow.TRANSFORM_ID);
                });
    }

    @Test
    void serviceStereotypeHandlerIsFilteredWhenLookupMissing() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        DataTransformConfiguration.class,
                        ServiceScanConfiguration.class,
                        MapperOnlyConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(ServiceStereotypeTransformHandler.class);
                    assertThat(context.getBean(DataTransformRegistry.class).transformIds()).isEmpty();
                });
    }

    @Test
    void serviceStereotypeHandlerIsKeptWhenLookupPresent() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        DataTransformConfiguration.class,
                        ServiceScanConfiguration.class,
                        FuiouLookupConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ServiceStereotypeTransformHandler.class);
                    assertThat(context.getBean(DataTransformRegistry.class).transformIds())
                            .containsExactly("service-stereotype-transform");
                });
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
    static class AllLookupsConfiguration {
        @Bean
        PublishedTaobaoShangouOdsLookup publishedTaobaoShangouOdsLookup() {
            return mock(PublishedTaobaoShangouOdsLookup.class);
        }

        @Bean
        PublishedJdWaimaiOdsLookup publishedJdWaimaiOdsLookup() {
            return mock(PublishedJdWaimaiOdsLookup.class);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class MapperOnlyConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class DuplicateHandlerConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        DataTransformHandler firstDuplicateHandler() {
            return new StubHandler("duplicate-transform");
        }

        @Bean
        DataTransformHandler secondDuplicateHandler() {
            return new StubHandler("duplicate-transform");
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class DuplicateLookupConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        static BeanDefinitionRegistryPostProcessor duplicateFuiouLookupRegistrar() {
            return new DuplicateFuiouLookupRegistrar();
        }
    }

    static final class DuplicateFuiouLookupRegistrar implements BeanDefinitionRegistryPostProcessor {
        @Override
        public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
            registerLookup(registry, "firstFuiouLookup");
            registerLookup(registry, "secondFuiouLookup");
        }

        @Override
        public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory)
                throws BeansException {
            // 重复 Lookup 已在 registry 阶段登记，供过滤器在 factory 阶段发现。
        }

        private static void registerLookup(BeanDefinitionRegistry registry, String beanName) {
            RootBeanDefinition definition = new RootBeanDefinition(PublishedFuiouOrderLookup.class);
            definition.setInstanceSupplier(() -> mock(PublishedFuiouOrderLookup.class));
            registry.registerBeanDefinition(beanName, definition);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @ComponentScan(
            basePackages = "com.mtx.dataplatform.workerruntime.execution.transform.scanfixtures.duplicate",
            useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(
                    type = FilterType.ASSIGNABLE_TYPE,
                    classes = DataTransformHandler.class))
    static class DuplicateScanConfiguration {
    }

    @TestConfiguration(proxyBeanMethods = false)
    @ComponentScan(
            basePackages = "com.mtx.dataplatform.workerruntime.execution.transform.scanfixtures.service",
            useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(
                    type = FilterType.ASSIGNABLE_TYPE,
                    classes = DataTransformHandler.class))
    static class ServiceScanConfiguration {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FuiouLookupConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        PublishedFuiouOrderLookup publishedFuiouOrderLookup() {
            return mock(PublishedFuiouOrderLookup.class);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class LateLookupRegistrarConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        static BeanDefinitionRegistryPostProcessor lateFuiouLookupRegistrar() {
            return new LateFuiouLookupRegistrar();
        }
    }

    /**
     * 不实现 Ordered：登记顺序排在过滤器之后，用于证明过滤发生在全部 Registry 后处理器完成之后。
     */
    static final class LateFuiouLookupRegistrar implements BeanDefinitionRegistryPostProcessor {
        @Override
        public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
            RootBeanDefinition definition = new RootBeanDefinition(PublishedFuiouOrderLookup.class);
            definition.setInstanceSupplier(() -> mock(PublishedFuiouOrderLookup.class));
            registry.registerBeanDefinition("publishedFuiouOrderLookup", definition);
        }

        @Override
        public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory)
                throws BeansException {
            // Lookup 已在 registry 阶段登记。
        }
    }

    private record StubHandler(String transformId) implements DataTransformHandler {
        @Override
        public WorkerExecutionResult transform(String orderId) {
            throw new UnsupportedOperationException("not used");
        }
    }
}
