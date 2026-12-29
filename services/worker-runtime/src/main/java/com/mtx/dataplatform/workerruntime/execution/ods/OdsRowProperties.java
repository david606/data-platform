package com.mtx.dataplatform.workerruntime.execution.ods;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * {@code ods-row://} 读取通道的运行时策略。
 *
 * <p>允许表集合必须由配置显式声明。Java 默认是空集合：未声明则全部拒绝，
 * 不会在本类写入任何业务表名。</p>
 */
@ConfigurationProperties(prefix = "worker-runtime.ods-row")
public class OdsRowProperties {

    /**
     * 允许被 {@code ods-row://} 读取的 ODS 表名。
     * 缺省为空集合，解析时失败关闭。
     */
    private Set<String> allowedTables = Set.of();

    public Set<String> getAllowedTables() {
        if (allowedTables == null || allowedTables.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(allowedTables);
    }

    public void setAllowedTables(Set<String> allowedTables) {
        if (allowedTables == null || allowedTables.isEmpty()) {
            this.allowedTables = Set.of();
            return;
        }
        this.allowedTables = Set.copyOf(new LinkedHashSet<>(allowedTables));
    }
}
