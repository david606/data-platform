package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.Set;

/**
 * 在保留本地文件定位规则的同时，接受身份完整的 doris:// 定位符。
 * 未知 scheme 仍交给本地规则拒绝，不会把 doris:// 交给本地文件校验。
 *
 * <p><b>Doris 表白名单来自插件注册表</b>：{@code doris://} 的表名必须落在
 * {@link PhysicalOutputVerifierPluginRegistry#allowedLocatorTables()} 内，
 * 即「已注册插件的表 + 旧版回退表」。本类不持有任何表名，新增表时无需修改这里。</p>
 *
 * <p><b>注册表缺席时失败关闭</b>：Manifest 注册能力启用后若容器里没有插件注册表，
 * 所有 {@code doris://} 定位符都会被拒绝（而不是放行），与
 * {@code DorisPhysicalOutputVerifier} 的装配纪律一致。</p>
 */
@Component
@Primary
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true"
)
public final class RoutingAttemptPhysicalLocatorValidator implements AttemptPhysicalLocatorValidator {

    private final LocalFileOutputManifestStore localFileStore;
    private final ObjectProvider<PhysicalOutputVerifierPluginRegistry> pluginRegistry;

    @Autowired
    public RoutingAttemptPhysicalLocatorValidator(
            LocalFileOutputManifestStore localFileStore,
            ObjectProvider<PhysicalOutputVerifierPluginRegistry> pluginRegistry
    ) {
        this.localFileStore = Objects.requireNonNull(localFileStore, "localFileStore");
        this.pluginRegistry = Objects.requireNonNull(pluginRegistry, "pluginRegistry");
    }

    /** 测试路径：直接给定插件注册表，不依赖容器。 */
    RoutingAttemptPhysicalLocatorValidator(
            LocalFileOutputManifestStore localFileStore,
            PhysicalOutputVerifierPluginRegistry pluginRegistry
    ) {
        this(localFileStore, new FixedProvider<>(Objects.requireNonNull(pluginRegistry, "pluginRegistry")));
    }

    @Override
    public boolean isAllowedForAttempt(
            String physicalLocator,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration
    ) {
        if (physicalLocator != null && physicalLocator.startsWith("doris://")) {
            return DorisPhysicalLocators.allowedForAttempt(
                    physicalLocator, allowedDorisTables(),
                    taskId, attemptId, fencingToken, claimGeneration
            );
        }
        return localFileStore.isAllowedForAttempt(
                physicalLocator, taskId, attemptId, fencingToken, claimGeneration
        );
    }

    /**
     * 当前容器允许的 Doris 表名。
     *
     * <p>注册表不存在时返回空集合：{@code DorisPhysicalLocators} 对空白名单一律拒绝，
     * 因此这里是「失败关闭」而不是「无限制放行」。</p>
     */
    private Set<String> allowedDorisTables() {
        PhysicalOutputVerifierPluginRegistry registry = pluginRegistry.getIfAvailable();
        return registry == null ? Set.of() : registry.allowedLocatorTables();
    }

    /** 最小 {@link ObjectProvider} 实现，供不启动容器的测试构造路径使用。 */
    private static final class FixedProvider<T> implements ObjectProvider<T> {

        private final T value;

        private FixedProvider(T value) {
            this.value = value;
        }

        @Override
        public T getObject(Object... args) {
            return value;
        }

        @Override
        public T getIfAvailable() {
            return value;
        }

        @Override
        public T getIfUnique() {
            return value;
        }

        @Override
        public T getObject() {
            return value;
        }
    }
}
