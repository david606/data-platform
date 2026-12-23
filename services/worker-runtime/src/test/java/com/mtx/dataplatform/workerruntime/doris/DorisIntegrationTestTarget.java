package com.mtx.dataplatform.workerruntime.doris;

import java.util.Map;

/**
 * 真实 Doris 集成测试的目标解析与安全校验。
 *
 * <p>本类把「测试连到哪个 Doris」从硬编码常量改为环境变量，同时保留既有安全约束：
 * 目标库必须恰好是 {@link DorisJdbcUrls#POC_DATABASE}，且 URL 不得内嵌用户名或密码。</p>
 *
 * <p><b>不做任何连接</b>：本类只解析字符串并校验，不创建 {@code DataSource}、
 * 不执行 SQL、不建表、不执行 DDL。所有失败都发生在连接建立之前。</p>
 *
 * <p>校验顺序刻意固定为「门控 → 必填项 → 库名」：未开启门控时，即使其它变量缺失或非法，
 * 也必须静默返回「未启用」，避免默认的 {@code mvn test} 因本机环境变量而失败。</p>
 */
public final class DorisIntegrationTestTarget {

    /** 门控开关名。与既有 16 个 Doris 集成测试保持一致。 */
    public static final String ENABLED_VARIABLE = "DORIS_IT_ENABLED";

    /** 目标 JDBC URL。取代原先硬编码的 192.168.0.198 常量。 */
    public static final String URL_VARIABLE = "DORIS_JDBC_URL";

    public static final String USERNAME_VARIABLE = "DORIS_USERNAME";

    /** 密码允许为空（dev Doris 的 root 为空密码），因此默认空串而不是必填。 */
    public static final String PASSWORD_VARIABLE = "DORIS_PASSWORD";

    private final String jdbcUrl;
    private final String username;
    private final String password;
    private final String database;

    private DorisIntegrationTestTarget(String jdbcUrl, String username, String password, String database) {
        this.jdbcUrl = jdbcUrl;
        this.username = username;
        this.password = password;
        this.database = database;
    }

    /**
     * 门控是否开启。只认精确的 {@code true}，与 {@code @EnabledIfEnvironmentVariable} 语义一致。
     */
    public static boolean gateEnabled(Map<String, String> environment) {
        return "true".equals(environment.get(ENABLED_VARIABLE));
    }

    /**
     * 解析并校验目标。仅在门控开启时调用。
     *
     * @throws DorisIntegrationTestConfigurationException 配置缺失或目标库不合规，调用方必须中止且不得连接
     */
    public static DorisIntegrationTestTarget fromEnvironment(Map<String, String> environment) {
        if (!gateEnabled(environment)) {
            throw new DorisIntegrationTestConfigurationException(
                    "未设置 " + ENABLED_VARIABLE + "=true，真实 Doris 集成测试不得连接");
        }

        String url = required(environment, URL_VARIABLE);
        String username = required(environment, USERNAME_VARIABLE);
        String password = environment.getOrDefault(PASSWORD_VARIABLE, "");
        if (password == null) {
            password = "";
        }

        String database;
        try {
            // 复用生产校验器：只接受 MySQL 协议、必须含库名、库名必须是 data_platform_poc、
            // 且 URL 不得内嵌凭据。任何一条不满足都在此中止。
            database = DorisJdbcUrls.requirePocDatabase(url);
        } catch (IllegalArgumentException ex) {
            throw new DorisIntegrationTestConfigurationException(
                    "Doris 集成测试目标不合法，已停止且未连接：" + ex.getMessage(), ex);
        }

        return new DorisIntegrationTestTarget(url, username, password, database);
    }

    private static String required(Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null || value.isBlank()) {
            throw new DorisIntegrationTestConfigurationException(
                    "Doris 集成测试缺少必要环境变量 " + name + "，已停止且未连接");
        }
        return value;
    }

    public String jdbcUrl() {
        return jdbcUrl;
    }

    public String username() {
        return username;
    }

    public String password() {
        return password;
    }

    public String database() {
        return database;
    }
}
