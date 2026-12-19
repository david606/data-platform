package com.mtx.dataplatform.gateway.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.auth.CallerAuthentication;
import com.mtx.dataplatform.contracts.auth.CallerAuthentication.AuthenticatedCaller;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * <pre>
 * Gateway 调用 Identity 内部认证接口的客户端。
 * 用途：把凭证校验集中到 Identity，Gateway 不持有任何凭证数据。
 *
 * 1. 使用 JDK HttpClient，显式设置连接与请求超时，避免 Identity 缓慢时长时间占用 Gateway 线程。
 * 2. 明确区分三类结果：
 *    - 200 → 认证通过
 *    - 401 → 凭证无效（客户端问题）
 *    - 其他状态、超时、连接失败、响应不可解析 → Identity 不可用（服务故障）
 * 3. 不记录 API Key 与服务间令牌。
 * </pre>
 */
@Component
public class CallerAuthenticationClient {

    private static final Logger log = LoggerFactory.getLogger(CallerAuthenticationClient.class);

    private final ObjectMapper objectMapper;
    private final String verifyUrl;
    private final String gatewayToken;
    private final Duration requestTimeout;
    private final HttpClient httpClient;

    @org.springframework.beans.factory.annotation.Autowired
    public CallerAuthenticationClient(
            @Value("${gateway.auth.identity-verify-url:http://identity:8082"
                    + CallerAuthentication.INTERNAL_VERIFY_PATH + "}") String verifyUrl,
            @Value("${gateway.auth.gateway-token:}") String gatewayToken,
            @Value("${gateway.auth.request-timeout:2s}") Duration requestTimeout
    ) {
        this(new ObjectMapper(), verifyUrl, gatewayToken, requestTimeout);
    }

    CallerAuthenticationClient(
            ObjectMapper objectMapper,
            String verifyUrl,
            String gatewayToken,
            Duration requestTimeout
    ) {
        this.objectMapper = objectMapper;
        this.verifyUrl = verifyUrl;
        this.gatewayToken = gatewayToken == null ? "" : gatewayToken;
        this.requestTimeout = requestTimeout;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(requestTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * 校验凭证。
     *
     * @throws InvalidCredentialException    凭证无效（401）
     * @throws IdentityUnavailableException  Identity 不可用或返回非预期结果
     */
    public AuthenticatedCaller verify(String apiKey) {
        if (gatewayToken.isBlank()) {
            // 未配置服务间令牌时不得发起调用，否则会得到一个必然失败的请求。
            throw new IdentityUnavailableException("gateway token is not configured");
        }

        final HttpResponse<String> response;
        try {
            String body = objectMapper.writeValueAsString(Map.of("apiKey", apiKey));
            HttpRequest request = HttpRequest.newBuilder(URI.create(verifyUrl))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header(CallerAuthentication.GATEWAY_TOKEN_HEADER, gatewayToken)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IdentityUnavailableException("interrupted while calling identity", exception);
        } catch (Exception exception) {
            // 连接失败、超时、序列化失败都归为「无法完成认证」，必须拒绝而不是放行。
            throw new IdentityUnavailableException("cannot reach identity", exception);
        }

        if (response.statusCode() == 401) {
            throw new InvalidCredentialException();
        }
        if (response.statusCode() != 200) {
            log.warn("Identity returned unexpected status: {}", response.statusCode());
            throw new IdentityUnavailableException("identity returned status " + response.statusCode());
        }

        try {
            JsonNode node = objectMapper.readTree(response.body());
            String callerId = node.path("callerId").asText(null);
            String keyId = node.path("keyId").asText(null);
            if (callerId == null || callerId.isBlank() || keyId == null || keyId.isBlank()) {
                throw new IdentityUnavailableException("identity response is missing caller identity");
            }
            return new AuthenticatedCaller(callerId, keyId, node.path("expiresAt").asText(null));
        } catch (IdentityUnavailableException exception) {
            throw exception;
        } catch (Exception exception) {
            // 响应不可解析同样属于服务故障，不能当成认证失败或通过。
            throw new IdentityUnavailableException("identity response is not readable", exception);
        }
    }

    /** 凭证无效：客户端问题，映射为 401。 */
    public static class InvalidCredentialException extends RuntimeException {
        public InvalidCredentialException() {
            super("API key is not valid");
        }
    }

    /** 认证服务不可用：服务故障，映射为 503，绝不放行。 */
    public static class IdentityUnavailableException extends RuntimeException {
        public IdentityUnavailableException(String message) {
            super(message);
        }

        public IdentityUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
