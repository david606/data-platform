package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.Objects;

/**
 * 按 locator scheme 把物理校验交给已有实现。
 * localobject 仍走本地文件校验；doris 使用已有 dorisDataSource，不另建连接池。
 * 未知 scheme 直接拒绝，不转给本地文件校验。
 */
@Component
@Primary
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true"
)
public final class RoutingPhysicalOutputVerifier implements PhysicalOutputVerifier {

    private final LocalFilePhysicalOutputVerifier localFileVerifier;
    private final ObjectProvider<DataSource> dorisDataSource;
    private final ObjectProvider<PhysicalOutputVerifierPluginRegistry> pluginRegistry;
    private final DorisPhysicalOutputVerifier explicitDorisVerifier;

    @Autowired
    public RoutingPhysicalOutputVerifier(
            LocalFilePhysicalOutputVerifier localFileVerifier,
            @Qualifier("dorisDataSource") ObjectProvider<DataSource> dorisDataSource,
            ObjectProvider<PhysicalOutputVerifierPluginRegistry> pluginRegistry
    ) {
        this.localFileVerifier = Objects.requireNonNull(localFileVerifier, "localFileVerifier");
        this.dorisDataSource = Objects.requireNonNull(dorisDataSource, "dorisDataSource");
        this.pluginRegistry = pluginRegistry;
        this.explicitDorisVerifier = null;
    }

    RoutingPhysicalOutputVerifier(
            LocalFilePhysicalOutputVerifier localFileVerifier,
            DorisPhysicalOutputVerifier dorisVerifier
    ) {
        this.localFileVerifier = Objects.requireNonNull(localFileVerifier, "localFileVerifier");
        this.dorisDataSource = null;
        this.pluginRegistry = null;
        this.explicitDorisVerifier = dorisVerifier;
    }

    @Override
    public VerificationResult verify(VerificationRequest request) {
        return route(request, false);
    }

    @Override
    public VerificationResult verifyWorkerOutputV2(VerificationRequest request) {
        return route(request, true);
    }

    private VerificationResult route(VerificationRequest request, boolean workerOutputV2) {
        Objects.requireNonNull(request, "request must not be null");
        String scheme = scheme(request.member().physicalLocator());
        if ("localobject".equals(scheme)) {
            return workerOutputV2
                    ? localFileVerifier.verifyWorkerOutputV2(request)
                    : localFileVerifier.verify(request);
        }
        if ("doris".equals(scheme)) {
            DorisPhysicalOutputVerifier dorisVerifier = dorisVerifier();
            if (dorisVerifier == null) {
                return VerificationResult.indeterminate("DORIS_DATASOURCE_UNAVAILABLE");
            }
            return workerOutputV2
                    ? dorisVerifier.verifyWorkerOutputV2(request)
                    : dorisVerifier.verify(request);
        }
        return VerificationResult.mismatch("PHYSICAL_LOCATOR_INVALID", null, null, null, null, null);
    }

    private DorisPhysicalOutputVerifier dorisVerifier() {
        if (explicitDorisVerifier != null) {
            return explicitDorisVerifier;
        }
        DataSource dataSource = dorisDataSource.getIfAvailable();
        if (dataSource == null) {
            return null;
        }
        // 必须传入容器内的插件注册表：否则按表核验插件全部缺席，
        // 所有表都会退化为旧版 poc_events 回退核验，等于绕过按表证据校验。
        PhysicalOutputVerifierPluginRegistry registry = pluginRegistry == null
                ? null
                : pluginRegistry.getIfAvailable();
        if (registry == null) {
            return null;
        }
        return new DorisPhysicalOutputVerifier(new JdbcTemplate(dataSource), registry);
    }

    private static String scheme(String locator) {
        if (locator == null) {
            return "";
        }
        int separator = locator.indexOf("://");
        if (separator <= 0) {
            return "";
        }
        return locator.substring(0, separator);
    }
}
