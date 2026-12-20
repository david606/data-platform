package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 只为 ClaimAware 选择输出 Writer。
 * Doris 显式启用时，限定名称指向「旧版兼容输出 + 已注册输出类型」的通用 Doris Adapter。
 */
@Configuration(proxyBeanMethods = false)
public class ClaimAwareWorkerOutputWriterConfiguration {

    static final String LOCAL_WRITER_BEAN_NAME = "localWorkerOutputWriter";
    static final String CLAIM_AWARE_WRITER_BEAN_NAME = "claimAwareWorkerOutputWriter";
    private static final String DORIS_ENABLED_PROPERTY = "platform.doris.enabled";

    @Bean
    static BeanDefinitionRegistryPostProcessor claimAwareLocalWriterAliasRegistrar() {
        return new ClaimAwareLocalWriterAliasRegistrar();
    }

    @Bean(name = CLAIM_AWARE_WRITER_BEAN_NAME)
    @ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
    public WorkerOutputWriter claimAwareDorisWorkerOutputWriter(
            DorisWorkerOutputWriter dorisWriter,
            WorkerOutputTypeRegistry outputTypeRegistry,
            WorkerOutputRegistrationRepository registrationRepository,
            ObjectMapper mapper,
            @Value("${worker-runtime.output.root:/var/lib/data-platform/worker-output}") String outputRoot
    ) {
        return new DorisWorkerOutputWriterAdapter(
                dorisWriter,
                outputTypeRegistry,
                registrationRepository,
                new LocalWorkerManifestWriter(realOutputRoot(outputRoot), mapper),
                mapper);
    }

    private static Path realOutputRoot(String outputRoot) {
        Objects.requireNonNull(outputRoot, "worker output root must not be null");
        try {
            Path configuredRoot = Path.of(outputRoot).toAbsolutePath().normalize();
            Files.createDirectories(configuredRoot);
            Path realRoot = configuredRoot.toRealPath();
            if (!Files.isDirectory(realRoot, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("Worker output root must be a directory");
            }
            return realRoot;
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Cannot initialize Worker output root", exception);
        }
    }

    static final class ClaimAwareLocalWriterAliasRegistrar
            implements BeanDefinitionRegistryPostProcessor, EnvironmentAware {

        private static final Logger log = LoggerFactory.getLogger(ClaimAwareLocalWriterAliasRegistrar.class);
        private Environment environment;

        @Override
        public void setEnvironment(Environment environment) {
            this.environment = environment;
        }

        @Override
        public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
            Environment current = Objects.requireNonNull(this.environment, "Environment 尚未注入");
            if (dorisEnabled(current)) {
                if (!registry.containsBeanDefinition(CLAIM_AWARE_WRITER_BEAN_NAME)
                        || registry.isAlias(CLAIM_AWARE_WRITER_BEAN_NAME)) {
                    throw new IllegalStateException(
                            "Doris 已启用时 claimAwareWorkerOutputWriter 必须是独立 Bean，不能是 Local Writer 别名");
                }
                return;
            }
            if (registry.containsBeanDefinition(CLAIM_AWARE_WRITER_BEAN_NAME)) return;
            if (!registry.containsBeanDefinition(LOCAL_WRITER_BEAN_NAME)) {
                throw new IllegalStateException("localWorkerOutputWriter 尚未注册，不能为 ClaimAware 建立别名");
            }
            registry.registerAlias(LOCAL_WRITER_BEAN_NAME, CLAIM_AWARE_WRITER_BEAN_NAME);
            log.info("ClaimAware 输出 Writer 使用 Local Writer 别名 {} -> {}",
                    CLAIM_AWARE_WRITER_BEAN_NAME, LOCAL_WRITER_BEAN_NAME);
        }

        @Override
        public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
            // 别名已在 Bean Definition 阶段注册，实例化前不再改装配。
        }

        private static boolean dorisEnabled(Environment environment) {
            String value = environment.getProperty(DORIS_ENABLED_PROPERTY);
            return value != null && "true".equalsIgnoreCase(value.trim());
        }
    }
}
