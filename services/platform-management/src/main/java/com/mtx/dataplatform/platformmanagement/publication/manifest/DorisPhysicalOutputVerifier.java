package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.Objects;

/**
 * 使用 Platform Management 自己的 Doris 连接核验受控物理对象。
 *
 * <p><b>本类现在只做四件事</b>：解析物理定位符、比对执行身份、拒绝 worker-output-v2 的不适用表、
 * 按表名把核验交给 {@link PhysicalOutputVerifierPlugin}。按表的核验实现已全部移出本类
 * （I-2 治理），因此新增一张表不再需要修改本文件，也不需要在此出现任何业务表名。</p>
 *
 * <p><b>未注册表仍走旧版回退</b>：不在注册表中的表名不会被拒绝，而是交给
 * {@link LegacyPocEventVerificationPlugin} 的旧版 {@code poc_events} 核验，
 * 与抽取前「若干 if 之后无条件回退」的行为完全一致。</p>
 *
 * <p><b>SQL 常量已迁至插件</b>：抽取前本类公开的 {@code SELECT_SQL} 等常量随各表核验实现
 * 一并迁入对应插件（见 {@code XxxVerificationPlugin.SELECT_SQL}），本类不再持有任何 SQL。</p>
 */
public final class DorisPhysicalOutputVerifier implements PhysicalOutputVerifier {

    private final JdbcTemplate jdbcTemplate;
    private final PhysicalOutputVerifierPluginRegistry pluginRegistry;
    private final LegacyPocEventVerificationPlugin legacyPlugin;

    public DorisPhysicalOutputVerifier(DataSource dorisDataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dorisDataSource, "dorisDataSource")));
    }

    DorisPhysicalOutputVerifier(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new PhysicalOutputVerifierPluginRegistry(List.of()));
    }

    /**
     * 显式注入插件集合（测试路径，用于验证注册表行为与旧版回退）。
     */
    public DorisPhysicalOutputVerifier(
            JdbcTemplate jdbcTemplate,
            List<PhysicalOutputVerifierPlugin> plugins
    ) {
        this(jdbcTemplate, new PhysicalOutputVerifierPluginRegistry(plugins));
    }

    /**
     * 容器装配路径：插件由 {@link DorisVerificationPluginConfiguration} 从容器收集。
     *
     * <p>该构造器是测试与容器装配的首选入口；其余构造器保留给无注册表场景。</p>
     */
    public DorisPhysicalOutputVerifier(
            JdbcTemplate jdbcTemplate,
            PhysicalOutputVerifierPluginRegistry pluginRegistry
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
        this.pluginRegistry = Objects.requireNonNull(pluginRegistry, "pluginRegistry");
        this.legacyPlugin = new LegacyPocEventVerificationPlugin(this.jdbcTemplate);
    }

    @Override
    public VerificationResult verify(VerificationRequest request) {
        return verify(request, false);
    }

    @Override
    public VerificationResult verifyWorkerOutputV2(VerificationRequest request) {
        return verify(request, true);
    }

    private VerificationResult verify(VerificationRequest request, boolean workerOutputV2) {
        Objects.requireNonNull(request, "request must not be null");
        final DorisPhysicalLocators.ParsedLocator location;
        try {
            // 白名单取自本次装配的注册表：已注册插件的表 + 旧版回退表。
            // 这样「能解析的定位符」与「能核验的表」由同一份事实决定。
            location = DorisPhysicalLocators.parse(
                    request.member().physicalLocator(), pluginRegistry.allowedLocatorTables());
        } catch (RuntimeException exception) {
            return VerificationResult.mismatch("PHYSICAL_LOCATOR_INVALID", null, null, null, null, null);
        }
        if (!request.taskId().equals(location.taskId())
                || !request.attemptId().equals(location.attemptId())
                || request.fencingToken() != location.fencingToken()
                || !Objects.equals(request.claimGeneration(), location.claimGeneration())) {
            return VerificationResult.mismatch("EXECUTION_IDENTITY_MISMATCH", null, null, null, null, null);
        }

        PhysicalOutputVerifierPlugin plugin = pluginRegistry.resolve(location.table());
        if (plugin == null) {
            // 未注册表：保持抽取前「无条件回退到旧版 poc_events 核验」的行为。
            return legacyPlugin.verify(request, location, workerOutputV2);
        }
        if (workerOutputV2) {
            // Worker Output v2 规则只适用于 poc_events 的 worker-output；按表链路使用各自的规则集。
            return VerificationResult.mismatch(
                    "WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED", null, null, null, null, null);
        }
        return plugin.verify(request, location);
    }

    /** 已注册的按表核验插件表名，用于启动日志与诊断。 */
    public List<String> registeredTables() {
        return pluginRegistry.tables();
    }
}
