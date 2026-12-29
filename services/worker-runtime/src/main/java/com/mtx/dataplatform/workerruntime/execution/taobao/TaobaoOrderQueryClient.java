package com.mtx.dataplatform.workerruntime.execution.taobao;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 淘宝闪购出站查询客户端：OAuth {@code client_credentials} 取 Token，再调用 getOrder
 * 或 queryRefundFoodInfos。
 *
 * <p>appKey/appSecret 只从配置读取，不写入日志。Token 缓存在进程内，到期前刷新；
 * 业务查询收到 401 时刷新 Token 并重试一次。自动化测试注入 {@link HttpClient}，不访问真实淘宝。</p>
 */
@Component
public class TaobaoOrderQueryClient {

    private static final Logger log = LoggerFactory.getLogger(TaobaoOrderQueryClient.class);
    private static final Duration TOKEN_REFRESH_SKEW = Duration.ofSeconds(60);

    private final URI tokenUrl;
    private final URI orderUrl;
    private final URI refundUrl;
    private final String appKey;
    private final String appSecret;
    private final Duration timeout;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final AtomicReference<CachedToken> cachedToken = new AtomicReference<>();

    @Autowired
    public TaobaoOrderQueryClient(
            @Value("${worker-runtime.taobao.order-query.token-url:}") String tokenUrl,
            @Value("${worker-runtime.taobao.order-query.order-url:}") String orderUrl,
            @Value("${worker-runtime.taobao.order-query.refund-url:}") String refundUrl,
            @Value("${worker-runtime.taobao.order-query.app-key:}") String appKey,
            @Value("${worker-runtime.taobao.order-query.app-secret:}") String appSecret,
            @Value("${worker-runtime.taobao.order-query.timeout-ms:5000}") long timeoutMillis,
            ObjectMapper objectMapper) {
        this(tokenUrl, orderUrl, refundUrl, appKey, appSecret, timeoutMillis, objectMapper, Clock.systemUTC(), null);
    }

    TaobaoOrderQueryClient(String tokenUrl, String orderUrl, String appKey, String appSecret,
            long timeoutMillis, ObjectMapper objectMapper, Clock clock, HttpClient httpClient) {
        this(tokenUrl, orderUrl, "", appKey, appSecret, timeoutMillis, objectMapper, clock, httpClient);
    }

    TaobaoOrderQueryClient(String tokenUrl, String orderUrl, String refundUrl, String appKey, String appSecret,
            long timeoutMillis, ObjectMapper objectMapper, Clock clock, HttpClient httpClient) {
        this.tokenUrl = parseOptionalHttpUrl(tokenUrl);
        this.orderUrl = parseOptionalHttpUrl(orderUrl);
        this.refundUrl = parseOptionalHttpUrl(refundUrl);
        this.appKey = appKey == null ? "" : appKey;
        this.appSecret = appSecret == null ? "" : appSecret;
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("TAOBAO_ORDER_QUERY_TIMEOUT_INVALID");
        }
        this.timeout = Duration.ofMillis(timeoutMillis);
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.httpClient = httpClient == null
                ? HttpClient.newBuilder().connectTimeout(this.timeout).followRedirects(HttpClient.Redirect.NEVER).build()
                : httpClient;
        if (this.appKey.isBlank() || this.appSecret.isBlank()) {
            log.warn("worker-runtime.taobao.order-query.app-key/app-secret 未配置：getOrder 将被拒绝。"
                    + "请通过环境变量 WORKER_TAOBAO_APP_KEY / WORKER_TAOBAO_APP_SECRET 注入。密钥不得写入日志。");
        }
    }

    public QueryResponse getOrder(String orderId) {
        if (orderId == null || orderId.isBlank() || orderId.length() > 128) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_ORDER_ID_INVALID");
        }
        if (tokenUrl == null) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_TOKEN_URL_INVALID");
        }
        if (orderUrl == null) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_ORDER_URL_INVALID");
        }
        if (appKey.isBlank() || appSecret.isBlank()) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_CREDENTIALS_NOT_CONFIGURED");
        }
        String token = accessToken(false);
        QueryResponse first = callJsonAction(orderUrl, "eleme.order.getOrder", orderId, token);
        if (first.httpStatus() != 401) {
            return requireSuccess(first);
        }
        log.warn("淘宝 getOrder 返回 401，刷新 Token 后重试一次 orderIdLength={}", orderId.length());
        cachedToken.set(null);
        QueryResponse retry = callJsonAction(orderUrl, "eleme.order.getOrder", orderId, accessToken(true));
        if (retry.httpStatus() == 401) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_UNAUTHORIZED");
        }
        return requireSuccess(retry);
    }

    public QueryResponse queryRefundFoodInfos(String orderId) {
        if (orderId == null || orderId.isBlank() || orderId.length() > 128) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_ORDER_ID_INVALID");
        }
        if (tokenUrl == null) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_TOKEN_URL_INVALID");
        }
        if (refundUrl == null) {
            throw new TaobaoOrderQueryException("TAOBAO_REFUND_QUERY_URL_INVALID");
        }
        if (appKey.isBlank() || appSecret.isBlank()) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_CREDENTIALS_NOT_CONFIGURED");
        }
        String token = accessToken(false);
        QueryResponse first = callJsonAction(refundUrl, "eleme.order.queryRefundFoodInfos", orderId, token);
        if (first.httpStatus() != 401) {
            return requireSuccess(first);
        }
        log.warn("淘宝 queryRefundFoodInfos 返回 401，刷新 Token 后重试一次 orderIdLength={}", orderId.length());
        cachedToken.set(null);
        QueryResponse retry = callJsonAction(
                refundUrl, "eleme.order.queryRefundFoodInfos", orderId, accessToken(true));
        if (retry.httpStatus() == 401) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_UNAUTHORIZED");
        }
        return requireSuccess(retry);
    }

    String accessToken(boolean forceRefresh) {
        Instant now = clock.instant();
        CachedToken current = cachedToken.get();
        if (!forceRefresh && current != null && now.isBefore(current.expiresAt().minus(TOKEN_REFRESH_SKEW))) {
            return current.accessToken();
        }
        CachedToken refreshed = fetchToken();
        cachedToken.set(refreshed);
        return refreshed.accessToken();
    }

    private CachedToken fetchToken() {
        String body = "grant_type=client_credentials"
                + "&client_id=" + urlEncode(appKey)
                + "&client_secret=" + urlEncode(appSecret);
        HttpRequest request = HttpRequest.newBuilder(tokenUrl)
                .timeout(timeout)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_TOKEN_INTERRUPTED", exception);
        } catch (IOException exception) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_TOKEN_HTTP_FAILED", exception);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_TOKEN_HTTP_STATUS_" + response.statusCode());
        }
        final JsonNode json;
        try {
            json = objectMapper.readTree(response.body());
        } catch (IOException exception) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_TOKEN_BODY_INVALID", exception);
        }
        JsonNode tokenNode = json == null ? null : json.get("access_token");
        if (tokenNode == null || !tokenNode.isTextual() || tokenNode.asText().isBlank()) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_TOKEN_MISSING");
        }
        long expiresIn = json.path("expires_in").asLong(3600L);
        if (expiresIn < 1L) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_TOKEN_EXPIRES_INVALID");
        }
        return new CachedToken(tokenNode.asText(), clock.instant().plusSeconds(expiresIn));
    }

    private QueryResponse callJsonAction(URI target, String action, String orderId, String token) {
        String payload = "{\"action\":\"" + action + "\",\"params\":{\"orderId\":\""
                + jsonEscape(orderId) + "\"}}";
        HttpRequest request = HttpRequest.newBuilder(target)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String body = response.body() == null ? "" : response.body();
            return new QueryResponse(response.statusCode(), body);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_INTERRUPTED", exception);
        } catch (IOException exception) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_HTTP_FAILED", exception);
        }
    }

    private static QueryResponse requireSuccess(QueryResponse response) {
        if (response.httpStatus() < 200 || response.httpStatus() >= 300) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_HTTP_STATUS_" + response.httpStatus());
        }
        if (response.body() == null || response.body().isBlank()) {
            throw new TaobaoOrderQueryException("TAOBAO_ORDER_QUERY_RESPONSE_EMPTY");
        }
        return response;
    }

    private static URI parseOptionalHttpUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(raw.trim());
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null) {
                throw new IllegalArgumentException("TAOBAO_ORDER_QUERY_URL_INVALID");
            }
            return uri;
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("TAOBAO_ORDER_QUERY_URL_INVALID", exception);
        }
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String jsonEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public record QueryResponse(int httpStatus, String body) {
    }

    private record CachedToken(String accessToken, Instant expiresAt) {
    }

    public static final class TaobaoOrderQueryException extends RuntimeException {
        public TaobaoOrderQueryException(String message) {
            super(message);
        }

        public TaobaoOrderQueryException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
