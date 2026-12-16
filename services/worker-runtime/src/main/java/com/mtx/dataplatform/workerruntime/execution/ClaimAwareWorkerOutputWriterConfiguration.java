package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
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
 * platform.doris.enabled 缺省或不是 true 时，claimAwareWorkerOutputWriter 是 localWorkerOutputWriter 的别名，
 * 不增加第二个 Local Bean Definition，也不创建 Doris 连接。
 * 显式为 true 时，限定名称单独指向 Doris Adapter。该 Bean 不是 Primary。
 * ExecutionResultService 仍按具体类型注入 Local Writer。
 */
@Configuration(proxyBeanMethods = false)
public class ClaimAwareWorkerOutputWriterConfiguration {

    static final String LOCAL_WRITER_BEAN_NAME = "localWorkerOutputWriter";
    static final String CLAIM_AWARE_WRITER_BEAN_NAME = "claimAwareWorkerOutputWriter";

    private static final String DORIS_ENABLED_PROPERTY = "platform.doris.enabled";

    /**
     * 在依赖注入和 Bean 实例化前注册别名。
     * 方法保持 static，避免配置类为了创建后处理器而提前实例化。
     */
    @Bean
    static BeanDefinitionRegistryPostProcessor claimAwareLocalWriterAliasRegistrar() {
        return new ClaimAwareLocalWriterAliasRegistrar();
    }

    /**
     * Doris 显式启用时，只向限定名称提供 Adapter。
     * Adapter 不注册为组件，也不标记为 Primary，因此不会成为其他入口的默认 Writer。
     * 此 Bean 存在时，别名后处理器不会再把同一名称指向 Local Writer。
     */
    @Bean(name = CLAIM_AWARE_WRITER_BEAN_NAME)
    @ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
    public WorkerOutputWriter claimAwareDorisWorkerOutputWriter(
            DorisWorkerOutputWriter dorisWriter,
            WorkerOutputRegistrationRepository registrationRepository,
            ObjectMapper mapper,
            @Value("${worker-runtime.output.root:/var/lib/data-platform/worker-output}") String outputRoot
    ) {
        return new DorisWorkerOutputWriterAdapter(
                dorisWriter,
                registrationRepository,
                new LocalWorkerManifestWriter(realOutputRoot(outputRoot), mapper));
    }

    /**
     * 与 LocalWorkerOutputWriter 使用同一套根目录规范化。
     * 先转为绝对路径并创建目录，再解析真实路径，避免 Manifest 写到符号链接外侧。
     */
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

    /**
     * Doris 关闭时把限定名称登记为 Local Writer 的别名。
     * 注册发生在 {@link BeanFactoryPostProcessor} 阶段，早于依赖注入。
     */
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
            if (registry.containsBeanDefinition(CLAIM_AWARE_WRITER_BEAN_NAME)) {
                return;
            }
            if (!registry.containsBeanDefinition(LOCAL_WRITER_BEAN_NAME)) {
                throw new IllegalStateException("localWorkerOutputWriter 尚未注册，不能为 ClaimAware 建立别名");
            }
            registry.registerAlias(LOCAL_WRITER_BEAN_NAME, CLAIM_AWARE_WRITER_BEAN_NAME);
            log.info(
                    "ClaimAware 输出 Writer 使用 Local Writer 别名 {} -> {}",
                    CLAIM_AWARE_WRITER_BEAN_NAME,
                    LOCAL_WRITER_BEAN_NAME);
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
