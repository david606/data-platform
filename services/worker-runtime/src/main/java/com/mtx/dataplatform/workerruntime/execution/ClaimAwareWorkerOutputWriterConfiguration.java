package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 只为 ClaimAware 选择输出 Writer。
 * platform.doris.enabled 缺省或为 false 时，返回容器里已有的 LocalWorkerOutputWriter，不创建 Doris 连接。
 * 显式为 true 时，仅为限定名称 claimAwareWorkerOutputWriter 创建 Doris Adapter。
 * 该 Bean 不是 Primary，ExecutionResultService 仍按具体类型注入 Local Writer。
 */
@Configuration(proxyBeanMethods = false)
public class ClaimAwareWorkerOutputWriterConfiguration {

    static final String CLAIM_AWARE_WRITER_BEAN_NAME = "claimAwareWorkerOutputWriter";

    /**
     * Doris 关闭或未配置时，ClaimAware 继续使用已经创建的 Local Writer。
     * 直接返回原实例，不另建一套本地输出目录。
     */
    @Bean(name = CLAIM_AWARE_WRITER_BEAN_NAME)
    @ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "false", matchIfMissing = true)
    public WorkerOutputWriter claimAwareLocalWorkerOutputWriter(LocalWorkerOutputWriter localWriter) {
        return localWriter;
    }

    /**
     * Doris 显式启用时，只向限定名称提供 Adapter。
     * Adapter 不注册为组件，也不标记为 Primary，因此不会成为其他入口的默认 Writer。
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
}
