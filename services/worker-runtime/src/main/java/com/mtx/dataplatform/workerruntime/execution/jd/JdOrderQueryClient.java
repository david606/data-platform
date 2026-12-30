package com.mtx.dataplatform.workerruntime.execution.jd;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;

/**
 * 京东外卖订单详情出站客户端：调用 {@code order/es/query}。
 *
 * <p>appKey/appSecret 只从配置读取，不写入日志。自动化测试注入 {@link HttpClient}，
 * 不访问真实京东 OpenAPI。不应结金额接口、金额拆分、AFS 均不在本客户端。</p>
 */
@Component
public class JdOrderQueryClient {

    private static final Logger log = LoggerFactory.getLogger(JdOrderQueryClient.class);

    private final URI orderUrl;
    private final String appKey;
    private final String appSecret;
    private final Duration timeout;
    private final HttpClient httpClient;

    @Autowired
    public JdOrderQueryClient(
            @Value("${worker-runtime.jd.order-query.order-url:}") String orderUrl,
            @Value("${worker-runtime.jd.order-query.app-key:}") String appKey,
            @Value("${worker-runtime.jd.order-query.app-secret:}") String appSecret,
            @Value("${worker-runtime.jd.order-query.timeout-ms:5000}") long timeoutMillis) {
        this(orderUrl, appKey, appSecret, timeoutMillis, null);
    }

    JdOrderQueryClient(String orderUrl, String appKey, String appSecret, long timeoutMillis,
            HttpClient httpClient) {
        this.orderUrl = parseOptionalHttpUrl(orderUrl);
        this.appKey = appKey == null ? "" : appKey;
        this.appSecret = appSecret == null ? "" : appSecret;
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("JD_ORDER_QUERY_TIMEOUT_INVALID");
        }
        this.timeout = Duration.ofMillis(timeoutMillis);
        this.httpClient = httpClient == null
                ? HttpClient.newBuilder().connectTimeout(this.timeout)
                        .followRedirects(HttpClient.Redirect.NEVER).build()
                : httpClient;
        if (this.appKey.isBlank() || this.appSecret.isBlank()) {
            log.warn("worker-runtime.jd.order-query.app-key/app-secret 未配置：order/es/query 将被拒绝。"
                    + "请通过环境变量 WORKER_JD_APP_KEY / WORKER_JD_APP_SECRET 注入。密钥不得写入日志。");
        }
    }

    public QueryResponse queryOrder(String orderId) {
        if (orderId == null || orderId.isBlank() || orderId.length() > 128) {
            throw new JdOrderQueryException("JD_ORDER_QUERY_ORDER_ID_INVALID");
        }
        if (orderUrl == null) {
            throw new JdOrderQueryException("JD_ORDER_QUERY_ORDER_URL_INVALID");
        }
        if (appKey.isBlank() || appSecret.isBlank()) {
            throw new JdOrderQueryException("JD_ORDER_QUERY_CREDENTIALS_NOT_CONFIGURED");
        }
        String payload = "{\"orderId\":\"" + jsonEscape(orderId) + "\"}";
        HttpRequest request = HttpRequest.newBuilder(orderUrl)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("X-Jd-App-Key", appKey)
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String body = response.body() == null ? "" : response.body();
            if (body.contains("\"code\":\"10032\"") || body.contains("\"code\":10032")) {
                throw new JdOrderQueryException("JD_ORDER_QUERY_RATE_LIMITED");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new JdOrderQueryException("JD_ORDER_QUERY_HTTP_STATUS_" + response.statusCode());
            }
            if (body.isBlank()) {
                throw new JdOrderQueryException("JD_ORDER_QUERY_RESPONSE_EMPTY");
            }
            return new QueryResponse(response.statusCode(), body);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new JdOrderQueryException("JD_ORDER_QUERY_INTERRUPTED", exception);
        } catch (IOException exception) {
            throw new JdOrderQueryException("JD_ORDER_QUERY_HTTP_FAILED", exception);
        }
    }

    private static URI parseOptionalHttpUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(raw.trim());
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null) {
                throw new IllegalArgumentException("JD_ORDER_QUERY_URL_INVALID");
            }
            return uri;
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("JD_ORDER_QUERY_URL_INVALID", exception);
        }
    }

    private static String jsonEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public record QueryResponse(int httpStatus, String body) {
        public QueryResponse {
            Objects.requireNonNull(body, "body");
        }
    }

    public static final class JdOrderQueryException extends RuntimeException {
        public JdOrderQueryException(String message) {
            super(message);
        }

        public JdOrderQueryException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
