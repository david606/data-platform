package com.mtx.dataplatform.workerruntime.execution.transform;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanDefinitionStoreException;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.stereotype.Component;

import java.lang.reflect.Constructor;

/**
 * 在 Handler 实例化之前，按 Lookup Bean 定义是否存在决定是否保留该 Handler。
 *
 * <p>不使用 {@code @ConditionalOnBean}：该条件在配置类解析阶段求值，可能早于
 * Lookup 的 {@code @Bean} 定义登记。过滤放在 {@link #postProcessBeanFactory}，
 * 等全部 {@link BeanDefinitionRegistryPostProcessor} 完成注册后再判断，
 * 只检查定义是否存在，不提前初始化 Lookup。</p>
 *
 * <p>处理带 {@code @Component} 及其派生注解（如 {@code @Service}）的 Handler，
 * 使用 Spring 合并注解识别，避免仅检查声明式 {@code @Component} 时被绕过。
 * 构造约定：恰好一个构造器，参数为 {@link ObjectMapper} 与一个 Lookup 类型。
 * 缺少对应 Lookup 时移除该 Handler 定义并打日志，不阻止其他渠道或
 * {@code DATA_TRANSFORM} Executor 装配。同一 Lookup 类型出现多个 Bean 定义时
 * 启动失败。显式 {@code @Bean} 声明的 Handler 仍交给 Registry 做 ID 校验。</p>
 */
final class DataTransformHandlerLookupFilter implements BeanDefinitionRegistryPostProcessor {

    private static final Logger log = LoggerFactory.getLogger(DataTransformHandlerLookupFilter.class);

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        // 过滤必须等到其他 Registry 后处理器完成 Lookup 注册。
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        BeanDefinitionRegistry registry = asRegistry(beanFactory);
        ClassLoader classLoader = beanFactory.getBeanClassLoader();
        for (String beanName : registry.getBeanDefinitionNames()) {
            String className = registry.getBeanDefinition(beanName).getBeanClassName();
            if (className == null || className.isBlank()) {
                continue;
            }
            Class<?> beanClass = loadClass(className, classLoader);
            if (beanClass == null
                    || beanClass.isInterface()
                    || !DataTransformHandler.class.isAssignableFrom(beanClass)
                    || !isComponentStereotype(beanClass)) {
                continue;
            }
            Class<?> lookupType = lookupTypeOf(beanClass);
            String[] lookupBeans = beanFactory.getBeanNamesForType(lookupType, false, false);
            if (lookupBeans.length == 0) {
                registry.removeBeanDefinition(beanName);
                log.info("Removed DATA_TRANSFORM handler because lookup is absent: beanName={} "
                                + "handlerClass={} lookupType={}",
                        beanName, beanClass.getName(), lookupType.getName());
                continue;
            }
            if (lookupBeans.length > 1) {
                throw new IllegalStateException("DUPLICATE_LOOKUP_BEAN:" + lookupType.getName());
            }
        }
    }

    static Class<?> lookupTypeOf(Class<?> handlerClass) {
        Constructor<?>[] constructors = handlerClass.getDeclaredConstructors();
        if (constructors.length != 1) {
            throw new IllegalStateException("INVALID_DATA_TRANSFORM_HANDLER_CONSTRUCTOR:"
                    + handlerClass.getName() + "; expected exactly one constructor");
        }
        Class<?>[] parameterTypes = constructors[0].getParameterTypes();
        if (parameterTypes.length != 2) {
            throw new IllegalStateException("INVALID_DATA_TRANSFORM_HANDLER_CONSTRUCTOR:"
                    + handlerClass.getName()
                    + "; expected (ObjectMapper, Lookup)");
        }
        boolean firstIsMapper = ObjectMapper.class.equals(parameterTypes[0]);
        boolean secondIsMapper = ObjectMapper.class.equals(parameterTypes[1]);
        if (firstIsMapper == secondIsMapper) {
            throw new IllegalStateException("INVALID_DATA_TRANSFORM_HANDLER_CONSTRUCTOR:"
                    + handlerClass.getName()
                    + "; expected exactly one ObjectMapper parameter");
        }
        return firstIsMapper ? parameterTypes[1] : parameterTypes[0];
    }

    private static boolean isComponentStereotype(Class<?> beanClass) {
        return MergedAnnotations.from(beanClass).isPresent(Component.class);
    }

    private static BeanDefinitionRegistry asRegistry(ConfigurableListableBeanFactory beanFactory) {
        if (beanFactory instanceof BeanDefinitionRegistry registry) {
            return registry;
        }
        throw new BeanDefinitionStoreException(
                "DATA_TRANSFORM_HANDLER_FILTER_REQUIRES_BEAN_FACTORY");
    }

    private static Class<?> loadClass(String className, ClassLoader classLoader) {
        try {
            return Class.forName(className, false,
                    classLoader == null ? DataTransformHandlerLookupFilter.class.getClassLoader()
                            : classLoader);
        } catch (ClassNotFoundException exception) {
            throw new IllegalStateException("DATA_TRANSFORM_HANDLER_CLASS_NOT_FOUND:" + className,
                    exception);
        }
    }
}
