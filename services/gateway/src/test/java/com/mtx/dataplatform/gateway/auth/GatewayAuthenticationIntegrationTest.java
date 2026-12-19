package com.mtx.dataplatform.gateway.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.auth.CallerAuthentication;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <pre>
 * Gateway 业务 API 认证的真实 HTTP 集成测试。
 *
 * 用途：启动真实 Gateway（随机端口），用真实 HttpClient 验证：
 * 1. 无凭证 / 错误凭证返回 401。
 * 2. 有效凭证可以正常转发。
 * 3. 客户端伪造的 X-Caller-Id 会被覆盖为认证后的可信值。
 * 4. API Key 不会透传给下游。
 * 5. Identity 不可用时返回 503（默认拒绝，不放行）。
 * 6. /internal/** 与 Actuator 管理端点仍然不可经业务入口访问。
 *
 * 下游与 Identity 都用本地 HTTP 替身：本测试关注「Gateway 的认证与转发边界」，
 * 不验证下游业务逻辑，也不访问真实 Identity 服务。
 * </pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.cloud.nacos.discovery.enabled=false")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GatewayAuthenticationIntegrationTest {

    private static final String VALID_API_KEY = "key-valid.valid-secret";
    private static final String VALID_CALLER = "caller-valid";
    private static final String GATEWAY_TOKEN = "test-gateway-token";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Map<String, DownstreamStub> DOWNSTREAM = new ConcurrentHashMap<>();
    private static StubIdentityServer identity;
    /** 记录 Identity 替身的初始端口，用于在「不可达」用例后恢复到同一地址。 */
    private static int originalIdentityPort;

    @LocalServerPort
    private int gatewayPort;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @DynamicPropertySource
    static void wiring(DynamicPropertyRegistry registry) {
        DOWNSTREAM.computeIfAbsent("ingestion", key -> DownstreamStub.startUnchecked());
        DOWNSTREAM.computeIfAbsent("data-service", key -> DownstreamStub.startUnchecked());
        DOWNSTREAM.computeIfAbsent("platform-management", key -> DownstreamStub.startUnchecked());

        registry.add("spring.cloud.discovery.client.simple.instances.ingestion[0].uri",
                () -> "http://127.0.0.1:" + DOWNSTREAM.get("ingestion").port());
        registry.add("spring.cloud.discovery.client.simple.instances.data-service[0].uri",
                () -> "http://127.0.0.1:" + DOWNSTREAM.get("data-service").port());
        registry.add("spring.cloud.discovery.client.simple.instances.platform-management[0].uri",
                () -> "http://127.0.0.1:" + DOWNSTREAM.get("platform-management").port());

        identity = StubIdentityServer.start(Map.of(VALID_API_KEY, VALID_CALLER));
        originalIdentityPort = identity.port();
        registry.add("gateway.auth.identity-verify-url", identity::verifyUrl);
        registry.add("gateway.auth.gateway-token", () -> GATEWAY_TOKEN);
    }

    @AfterAll
    void stopStubs() {
        DOWNSTREAM.values().forEach(DownstreamStub::stop);
        DOWNSTREAM.clear();
        if (identity != null) {
            identity.stop();
        }
    }

    // ---------------------------------------------------------------- 1. 无凭证

    @Test
    void rejectsARequestWithoutAnyApiKey() throws Exception {
        resetDownstreams();
        HttpResponse<String> response = postIntake(null, "{\"order_id\":\"A-1\"}");

        assertThat(response.statusCode()).isEqualTo(401);
        JsonNode body = MAPPER.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(body.path("message").asText()).isEqualTo("Authentication required");
        assertThat(DOWNSTREAM.get("ingestion").received()).isEmpty();
    }

    // ---------------------------------------------------------------- 2. 错误凭证

    @Test
    void rejectsAnUnknownApiKey() throws Exception {
        resetDownstreams();
        HttpResponse<String> response = postIntake("unknown-key.secret", "{\"order_id\":\"A-1\"}");

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(MAPPER.readTree(response.body()).path("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(DOWNSTREAM.get("ingestion").received()).isEmpty();
    }

    @Test
    void rejectsABlankApiKeyHeader() throws Exception {
        resetDownstreams();
        HttpResponse<String> response = postIntake("", "{\"order_id\":\"A-1\"}");

        assertThat(response.statusCode()).isEqualTo(401);
    }

    // ---------------------------------------------------------------- 3. 有效凭证

    @Test
    void forwardsARequestWithAValidApiKey() throws Exception {
        resetDownstreams();
        HttpResponse<String> response = postIntake(VALID_API_KEY, "{\"order_id\":\"A-1\"}");

        assertThat(response.statusCode()).isEqualTo(200);
        Recorded recorded = DOWNSTREAM.get("ingestion").awaitSingle();
        assertThat(recorded.path()).isEqualTo("/internal/ingestion/events/ORDER");
    }

    // ---------------------------------------------------------------- 4/5. 禁用与过期由 Identity 判定

    /*
     * 禁用与过期凭证的判定发生在 Identity 侧（见 InternalAuthenticationControllerIntegrationTest）。
     * 对 Gateway 而言，Identity 返回 401 即视为认证失败，与「凭证不存在」不可区分——
     * 这是刻意的：Gateway 不复制凭证状态机，避免两处规则漂移。
     * 此处用替身模拟 Identity 返回 401，确认 Gateway 的映射正确。
     */

    @Test
    void rejectsWhenIdentityRejectsTheCredential() throws Exception {
        resetDownstreams();
        // 替身只认识 VALID_API_KEY；其他值一律 401，等价于「凭证被禁用/过期/不存在」。
        HttpResponse<String> response = postIntake("disabled-or-expired.secret", "{\"order_id\":\"A-1\"}");

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(DOWNSTREAM.get("ingestion").received()).isEmpty();
    }

    // ---------------------------------------------------------------- 6. 伪造身份头

    @Test
    void overridesAClientSuppliedCallerIdWithTheAuthenticatedOne() throws Exception {
        resetDownstreams();
        HttpResponse<String> response = client.send(
                base("/api/ingestion/events/ORDER")
                        .header(CallerAuthentication.API_KEY_HEADER, VALID_API_KEY)
                        // 客户端伪造身份头，必须被 Gateway 覆盖。
                        .header(CallerAuthentication.CALLER_ID_HEADER, "forged-caller")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"order_id\":\"A-1\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        Recorded recorded = DOWNSTREAM.get("ingestion").awaitSingle();
        assertThat(recorded.header(CallerAuthentication.CALLER_ID_HEADER))
                .as("downstream must only see the authenticated caller id")
                .isEqualTo(VALID_CALLER);
        assertThat(recorded.headerValues(CallerAuthentication.CALLER_ID_HEADER))
                .as("forged value must not survive alongside the trusted one")
                .containsExactly(VALID_CALLER);
    }

    // ---------------------------------------------------------------- 7/8. 下游收到的头

    @Test
    void deliversTheTrustedCallerIdAndNeverTheApiKey() throws Exception {
        resetDownstreams();
        HttpResponse<String> response = postIntake(VALID_API_KEY, "{\"order_id\":\"A-1\"}");
        assertThat(response.statusCode()).as("body=%s", response.body()).isEqualTo(200);

        Recorded recorded = DOWNSTREAM.get("ingestion").awaitSingle();
        assertThat(recorded.header(CallerAuthentication.CALLER_ID_HEADER)).isEqualTo(VALID_CALLER);
        // API Key 绝不能出现在下游请求头里。
        assertThat(recorded.header(CallerAuthentication.API_KEY_HEADER)).isNull();
        assertThat(recorded.headerValues(CallerAuthentication.API_KEY_HEADER)).isEmpty();
        // 服务间令牌同样不得泄漏给下游。
        assertThat(recorded.header(CallerAuthentication.GATEWAY_TOKEN_HEADER)).isNull();
        assertThat(recorded.headerValues(CallerAuthentication.GATEWAY_TOKEN_HEADER)).isEmpty();
        // 整个请求头集合中都不应出现凭证原文。
        assertThat(recorded.allHeaderValues()).doesNotContain(VALID_API_KEY);
        assertThat(recorded.allHeaderValues()).doesNotContain(GATEWAY_TOKEN);
    }

    @Test
    void doesNotLeakTheApiKeyIntoTheDownstreamBody() throws Exception {
        resetDownstreams();
        String body = "{\"order_id\":\"A-1\"}";
        assertThat(postIntake(VALID_API_KEY, body).statusCode()).isEqualTo(200);

        Recorded recorded = DOWNSTREAM.get("ingestion").awaitSingle();
        // 请求体必须原样透传，不被注入任何凭证信息。
        assertThat(recorded.body()).isEqualTo(body);
    }

    // ---------------------------------------------------------------- 9. Identity 不可用

    @Test
    void rejectsWith503WhenIdentityIsUnavailable() throws Exception {
        resetDownstreams();
        identity.setUnavailable(true);
        try {
            HttpResponse<String> response = postIntake(VALID_API_KEY, "{\"order_id\":\"A-1\"}");

            // 认证服务故障必须拒绝，且与 401 明确区分。
            assertThat(response.statusCode()).isEqualTo(503);
            JsonNode body = MAPPER.readTree(response.body());
            assertThat(body.path("code").asText()).isEqualTo("AUTHENTICATION_UNAVAILABLE");
            assertThat(DOWNSTREAM.get("ingestion").received())
                    .as("must not forward when authentication cannot be completed")
                    .isEmpty();
        } finally {
            identity.setUnavailable(false);
        }
    }

    @Test
    void rejectsWith503WhenIdentityIsUnreachable() throws Exception {
        resetDownstreams();
        // 停掉 Identity 替身，模拟连接失败。
        identity.stop();
        try {
            HttpResponse<String> response = postIntake(VALID_API_KEY, "{\"order_id\":\"A-1\"}");

            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(MAPPER.readTree(response.body()).path("code").asText())
                    .isEqualTo("AUTHENTICATION_UNAVAILABLE");
            assertThat(DOWNSTREAM.get("ingestion").received()).isEmpty();
        } finally {
            // 恢复替身。注意：新替身端口与旧端口不同，而 Gateway 的 verify-url 在启动时已固定，
            // 因此这里必须回到原端口，否则后续用例会持续得到 503。
            identity = StubIdentityServer.startOnPort(
                    originalIdentityPort, Map.of(VALID_API_KEY, VALID_CALLER));
        }
    }

    // ---------------------------------------------------------------- 10/11. 边界

    @Test
    void keepsInternalPathsUnreachableEvenWithAValidApiKey() throws Exception {
        resetDownstreams();
        for (String path : List.of(
                "/internal/ingestion/events/ORDER",
                "/internal/datasets/dataset.poc.orders/published-version",
                "/internal/auth/verify")) {
            HttpResponse<String> response = client.send(
                    base(path)
                            .header(CallerAuthentication.API_KEY_HEADER, VALID_API_KEY)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).as("internal path must stay closed: %s", path).isEqualTo(404);
        }
        assertThat(DOWNSTREAM.get("ingestion").received()).isEmpty();
        assertThat(DOWNSTREAM.get("data-service").received()).isEmpty();
        assertThat(DOWNSTREAM.get("platform-management").received()).isEmpty();
    }

    @Test
    void keepsActuatorManagementEndpointsClosedToBusinessEntry() throws Exception {
        for (String path : List.of("/actuator/env", "/actuator/beans", "/actuator/configprops")) {
            HttpResponse<String> response = client.send(
                    base(path).header(CallerAuthentication.API_KEY_HEADER, VALID_API_KEY).GET().build(),
                    HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).as("management endpoint must stay closed: %s", path)
                    .isIn(404, 401, 403);
        }
        // 探针端点必须保留：Compose 与 CI 依赖它们。
        for (String path : List.of("/actuator/health", "/actuator/health/readiness")) {
            HttpResponse<String> response = client.send(
                    base(path).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as("probe must stay open: %s", path).isEqualTo(200);
        }
    }

    @Test
    void doesNotRequireAuthenticationForUnmatchedPathsButStillRejectsThem() throws Exception {
        resetDownstreams();
        // 未匹配路径不走认证，但仍必须 404：认证不是"放行"的理由。
        // 注意 /api/unknown-path 以 /api/ 开头，会先经过认证；无凭证时返回 401 同样属于拒绝。
        HttpResponse<String> response = client.send(
                base("/api/unknown-path").GET().build(), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isIn(401, 404);
        assertThat(DOWNSTREAM.get("ingestion").received()).isEmpty();
        assertThat(DOWNSTREAM.get("data-service").received()).isEmpty();
        assertThat(DOWNSTREAM.get("platform-management").received()).isEmpty();
    }

    // ---------------------------------------------------------------- helpers

    private HttpRequest.Builder base(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + gatewayPort + path))
                .timeout(Duration.ofSeconds(10));
    }

    private HttpResponse<String> postIntake(String apiKey, String body) throws Exception {
        HttpRequest.Builder builder = base("/api/ingestion/events/ORDER")
                .header("Content-Type", "application/json")
                .header("X-Source-Id", "auth-test-source")
                .header("X-Source-Instance-Id", "auth-test-instance")
                .header("X-Source-Event-Id", "auth-test-event")
                .header("X-Occurred-At", "2026-12-19T00:00:00Z");
        if (apiKey != null) {
            builder.header(CallerAuthentication.API_KEY_HEADER, apiKey);
        }
        return client.send(
                builder.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void resetDownstreams() {
        DOWNSTREAM.values().forEach(DownstreamStub::reset);
    }

    private record Recorded(String method, String path, String body, Map<String, List<String>> headers) {

        String header(String name) {
            List<String> values = headerValues(name);
            return values.isEmpty() ? null : values.getFirst();
        }

        List<String> headerValues(String name) {
            return headers.entrySet().stream()
                    .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                    .flatMap(entry -> entry.getValue().stream())
                    .toList();
        }

        List<String> allHeaderValues() {
            return headers.values().stream().flatMap(List::stream).toList();
        }
    }

    /** 只回显请求的下游替身。 */
    private static final class DownstreamStub {

        private final HttpServer server;
        private final List<Recorded> recorded = new CopyOnWriteArrayList<>();

        private DownstreamStub(HttpServer server) {
            this.server = server;
        }

        static DownstreamStub startUnchecked() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                DownstreamStub stub = new DownstreamStub(server);
                server.createContext("/", stub::handle);
                server.setExecutor(Executors.newFixedThreadPool(4));
                server.start();
                return stub;
            } catch (IOException exception) {
                throw new IllegalStateException("cannot start downstream stub", exception);
            }
        }

        int port() {
            return server.getAddress().getPort();
        }

        void stop() {
            server.stop(0);
        }

        void reset() {
            recorded.clear();
        }

        List<Recorded> received() {
            return List.copyOf(recorded);
        }

        Recorded awaitSingle() throws InterruptedException {
            for (int attempt = 0; attempt < 200; attempt++) {
                if (!recorded.isEmpty()) {
                    return recorded.getFirst();
                }
                Thread.sleep(25);
            }
            throw new AssertionError("downstream received no request");
        }

        private void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            recorded.add(new Recorded(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    body,
                    Map.copyOf(exchange.getRequestHeaders())));

            byte[] response = "{\"stub\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response);
            }
        }
    }
}
