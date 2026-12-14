package com.mtx.dataplatform.workerruntime.doris;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 当前 Spring Profile 下的 Doris 连接配置。
 * 与 spring.datasource 分开绑定，避免 Doris 的地址和账号覆盖 Worker 元数据库。
 * local 允许空密码；URL 或用户名为空时不能启用，以免退回另一套环境。
 */
@ConfigurationProperties(prefix = "platform.doris")
public class DorisProperties {

    private static final Duration MIN_TIMEOUT = Duration.ofMillis(250);
    private static final Duration MAX_TIMEOUT = Duration.ofSeconds(60);

    private boolean enabled;
    private Datasource datasource = new Datasource();

    /**
     * 启用 Doris 前检查连接身份。
     * 密码允许为空，因为当前 local 的 root 没有密码；地址和用户名缺失则失败。
     */
    public void requireReady() {
        if (!enabled) {
            throw new IllegalStateException("Doris 未启用");
        }
        datasource.requireReady();
        DorisJdbcUrls.requirePocDatabase(datasource.getUrl());
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Datasource getDatasource() {
        return datasource;
    }

    public void setDatasource(Datasource datasource) {
        this.datasource = datasource == null ? new Datasource() : datasource;
    }

    public static class Datasource {
        private String url = "";
        private String username = "";
        private String password = "";
        private Duration connectionTimeout = Duration.ofMillis(5000);

        public void requireReady() {
            if (url == null || url.isBlank()) {
                throw new IllegalStateException("未配置 Doris JDBC URL");
            }
            if (username == null || username.isBlank()) {
                throw new IllegalStateException("未配置 Doris 用户名");
            }
            if (connectionTimeout == null
                    || connectionTimeout.compareTo(MIN_TIMEOUT) < 0
                    || connectionTimeout.compareTo(MAX_TIMEOUT) > 0) {
                throw new IllegalArgumentException("Doris 连接超时必须在 250ms 到 60s 之间");
            }
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public Duration getConnectionTimeout() {
            return connectionTimeout;
        }

        public void setConnectionTimeout(Duration connectionTimeout) {
            this.connectionTimeout = connectionTimeout;
        }
    }
}
