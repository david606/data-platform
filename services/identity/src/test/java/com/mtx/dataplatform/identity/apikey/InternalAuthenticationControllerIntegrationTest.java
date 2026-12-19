package com.mtx.dataplatform.identity.apikey;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <pre>
 * Identity 内部认证接口的真实 HTTP 测试。
 * 用途：启动真实 Identity（随机端口），用真实 HttpClient 验证服务间令牌校验、
 *      有效/无效/禁用/过期凭证的响应语义，以及响应体不泄漏凭证信息。
 *
 * 凭证通过测试属性注入（明文只在测试进程内出现，配置里存的是哈希），
 * 不使用任何生产默认密钥。
 * </pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.cloud.nacos.discovery.enabled=false")
class InternalAuthenticationControllerIntegrationTest {

    private static final String GATEWAY_TOKEN = "test-gateway-token-value";
    private static final String VALID_KEY_ID = "test-key-valid";
    private static final String VALID_SECRET = "valid-secret-for-tests";
    private static final String DISABLED_KEY_ID = "test-key-disabled";
    private static final String EXPIRED_KEY_ID = "test-key-expired";
    private static final String EXPIRING_KEY_ID = "test-key-expiring";

    @LocalServerPort
    private int port;

    // 不依赖容器中的 ObjectMapper：本测试只需要构造请求体与解析响应，
    // 自行创建实例可避免与应用的 Jackson 配置耦合。
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @DynamicPropertySource
    static void credentials(DynamicPropertyRegistry registry) {
        registry.add("identity.internal-auth.gateway-token", () -> GATEWAY_TOKEN);

        registry.add("identity.api-keys[0].key-id", () -> VALID_KEY_ID);
        registry.add("identity.api-keys[0].caller-id", () -> "caller-valid");
        registry.add("identity.api-keys[0].secret-hash", () -> hash(VALID_SECRET));
        registry.add("identity.api-keys[0].enabled", () -> "true");

        registry.add("identity.api-keys[1].key-id", () -> DISABLED_KEY_ID);
        registry.add("identity.api-keys[1].caller-id", () -> "caller-disabled");
        registry.add("identity.api-keys[1].secret-hash", () -> hash("disabled-secret"));
        registry.add("identity.api-keys[1].enabled", () -> "false");

        // 已过期：过期时间在过去。
        registry.add("identity.api-keys[2].key-id", () -> EXPIRED_KEY_ID);
        registry.add("identity.api-keys[2].caller-id", () -> "caller-expired");
        registry.add("identity.api-keys[2].secret-hash", () -> hash("expired-secret"));
        registry.add("identity.api-keys[2].enabled", () -> "true");
        registry.add("identity.api-keys[2].expires-at", () -> "2020-01-01T00:00:00Z");

        // 未过期：用于确认过期检查不是一刀切拒绝。
        registry.add("identity.api-keys[3].key-id", () -> EXPIRING_KEY_ID);
        registry.add("identity.api-keys[3].caller-id", () -> "caller-expiring");
        registry.add("identity.api-keys[3].secret-hash", () -> hash("expiring-secret"));
        registry.add("identity.api-keys[3].enabled", () -> "true");
        registry.add("identity.api-keys[3].expires-at",
                () -> Instant.now().plusSeconds(3600).toString());
    }

    @Test
    void returnsCallerIdentityForAValidCredential() throws Exception {
        HttpResponse<String> response = verify(GATEWAY_TOKEN, VALID_KEY_ID + "." + VALID_SECRET);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("callerId").asText()).isEqualTo("caller-valid");
        assertThat(body.path("keyId").asText()).isEqualTo(VALID_KEY_ID);
        // 响应不得回显任何凭证材料。
        assertThat(response.body()).doesNotContain(VALID_SECRET);
        assertThat(response.body()).doesNotContain(hash(VALID_SECRET));
    }

    @Test
    void rejectsARequestWithoutTheGatewayToken() throws Exception {
        HttpResponse<String> response = verify(null, VALID_KEY_ID + "." + VALID_SECRET);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).contains("UNAUTHORIZED");
    }

    @Test
    void rejectsARequestWithAWrongGatewayToken() throws Exception {
        HttpResponse<String> response = verify("wrong-token", VALID_KEY_ID + "." + VALID_SECRET);

        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void rejectsAnUnknownKeyId() throws Exception {
        HttpResponse<String> response = verify(GATEWAY_TOKEN, "unknown-key.some-secret");

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).contains("UNAUTHORIZED");
        assertThat(response.body()).doesNotContain("unknown-key");
    }

    @Test
    void rejectsAWrongSecret() throws Exception {
        HttpResponse<String> response = verify(GATEWAY_TOKEN, VALID_KEY_ID + ".wrong-secret");

        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void rejectsADisabledCredential() throws Exception {
        HttpResponse<String> response = verify(GATEWAY_TOKEN, DISABLED_KEY_ID + ".disabled-secret");

        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void rejectsAnExpiredCredential() throws Exception {
        HttpResponse<String> response = verify(GATEWAY_TOKEN, EXPIRED_KEY_ID + ".expired-secret");

        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void acceptsACredentialThatHasNotYetExpired() throws Exception {
        HttpResponse<String> response = verify(GATEWAY_TOKEN, EXPIRING_KEY_ID + ".expiring-secret");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(response.body()).path("callerId").asText()).isEqualTo("caller-expiring");
    }

    @Test
    void rejectsMalformedCredentialFormat() throws Exception {
        HttpResponse<String> response = verify(GATEWAY_TOKEN, "no-separator-here");

        assertThat(response.statusCode()).isEqualTo(401);
    }

    // ---------------------------------------------------------------- helpers

    private HttpResponse<String> verify(String gatewayToken, String apiKey) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("apiKey", apiKey));
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/internal/auth/verify"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (gatewayToken != null) {
            builder.header("X-Gateway-Token", gatewayToken);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String hash(String secret) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
