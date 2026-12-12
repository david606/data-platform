package com.mtx.dataplatform.dataservice.queryexecution;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Objects;

/**
 * Data Service 查询执行的服务级前置保护时长配置。
 *
 * <p>该上限用于 Query Definition 尚未解析、无法取得其 timeoutMillis 时保护前置解析阶段；
 * 它不是底层 HTTP、JDBC 或物理 Reader 的原生超时配置。</p>
 */
@ConfigurationProperties(prefix = "platform.data-service.query-execution")
public class QueryExecutionTimeoutProperties {

    public static final Duration DEFAULT_MAX_REQUEST_DURATION = Duration.ofSeconds(30);
    public static final Duration MIN_MAX_REQUEST_DURATION = Duration.ofSeconds(1);
    public static final Duration MAX_MAX_REQUEST_DURATION = Duration.ofSeconds(120);

    private Duration maxRequestDuration = DEFAULT_MAX_REQUEST_DURATION;

    public Duration getMaxRequestDuration() {
        return maxRequestDuration;
    }

    public void setMaxRequestDuration(Duration maxRequestDuration) {
        Objects.requireNonNull(maxRequestDuration, "maxRequestDuration");
        if (maxRequestDuration.compareTo(MIN_MAX_REQUEST_DURATION) < 0
                || maxRequestDuration.compareTo(MAX_MAX_REQUEST_DURATION) > 0) {
            throw new IllegalArgumentException(
                    "max-request-duration must be between PT1S and PT2M");
        }
        this.maxRequestDuration = maxRequestDuration;
    }
}
