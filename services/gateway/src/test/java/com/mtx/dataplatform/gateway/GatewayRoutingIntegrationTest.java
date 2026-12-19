package com.mtx.dataplatform.gateway;

import com.mtx.dataplatform.contracts.auth.CallerAuthentication;
import com.mtx.dataplatform.gateway.auth.StubIdentityServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <pre>
 * Gateway 业务入口的真实 HTTP 路由验证。
 * 用途：启动真实 Gateway（随机端口），用真实 HttpClient 发请求，验证路由转发、
 *      方法限定、路径重写、请求体与查询参数透传、以及未开放路径的受控拒绝。
 *
 * 为什么不用 Mock：Gateway 的核心行为是「哪条路径被转发到哪个下游、原样透传了什么」，
 * 只有真实经过 Gateway 的 Servlet 路由与过滤器链才能证明这一点。
 *
 * 下游替身：使用 JDK 内置 HttpServer 在本地随机端口扮演 ingestion / data-service /
 * platform-management，并把 Gateway 的 lb:// 目标通过 SimpleDiscoveryClient 静态指向它们。
 * 这些替身只回显收到的请求，不模拟业务逻辑，也不访问真实下游服务。
 *
 * 说明：本测试不覆盖 Nacos 服务发现本身；Nacos 解析属于 Compose 环境验证（见验收记录）。
 * </pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.cloud.nacos.discovery.enabled=false")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GatewayRoutingIntegrationTest {

    private static final Map<String, StubServer> STUBS = new ConcurrentHashMap<>();

    /** 认证替身与测试凭证：仅用于让路由用例通过认证，不是生产默认值。 */
    private static StubIdentityServer IDENTITY;
    private static final String TEST_API_KEY = "route-test-key.secret";
    private static final String TEST_CALLER_ID = "route-test-caller";
    private static final String TEST_GATEWAY_TOKEN = "route-test-gateway-token";

    @LocalServerPort
    private int gatewayPort;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @AfterAll
    void stopStubs() {
        STUBS.values().forEach(StubServer::stop);
        STUBS.clear();
        if (IDENTITY != null) {
            IDENTITY.stop();
        }
    }

    /**
     * 把替身端口注入 Spring 环境。SimpleDiscoveryClient 的实例 URI 必须指向真实端口，
     * 因此在容器启动前通过动态属性注册。
     *
     * <p>说明：本测试用 {@code spring.cloud.discovery.client.simple} 静态实例替代 Nacos，
     * 只验证「Gateway 是否按登记路由把请求重写并转发到目标服务」。
     * Nacos 服务名解析由 Compose 环境验证覆盖，不在本测试范围内。</p>
     */
    @DynamicPropertySource
    static void stubPorts(DynamicPropertyRegistry registry) {
        STUBS.computeIfAbsent("ingestion", key -> StubServer.startUnchecked());
        STUBS.computeIfAbsent("data-service", key -> StubServer.startUnchecked());
        STUBS.computeIfAbsent("platform-management", key -> StubServer.startUnchecked());

        registry.add("spring.cloud.discovery.client.simple.instances.ingestion[0].uri",
                () -> "http://127.0.0.1:" + STUBS.get("ingestion").port());
        registry.add("spring.cloud.discovery.client.simple.instances.data-service[0].uri",
                () -> "http://127.0.0.1:" + STUBS.get("data-service").port());
        registry.add("spring.cloud.discovery.client.simple.instances.platform-management[0].uri",
                () -> "http://127.0.0.1:" + STUBS.get("platform-management").port());

        // 认证已启用：本类只验证「路由转发是否正确」，因此提供一个恒为通过的 Identity 替身
        // 与一个有效凭证，让请求能进入路由逻辑。认证本身的用例在 GatewayAuthenticationIntegrationTest。
        IDENTITY = StubIdentityServer.start(java.util.Map.of(TEST_API_KEY, TEST_CALLER_ID));
        registry.add("gateway.auth.identity-verify-url", () -> IDENTITY.verifyUrl());
        registry.add("gateway.auth.gateway-token", () -> TEST_GATEWAY_TOKEN);
    }

    // ---------------------------------------------------------------- Ingestion 路由

    @Test
    void forwardsOrderIntakeToIngestionInternalPath() throws Exception {
        assertIntakeForwarded("ORDER");
    }

    @Test
    void forwardsPaymentIntakeToIngestionInternalPath() throws Exception {
        assertIntakeForwarded("PAYMENT");
    }

    @Test
    void forwardsRefundIntakeToIngestionInternalPath() throws Exception {
        assertIntakeForwarded("REFUND");
    }

    /**
     * 三个事件族共用同一断言：外部 /api/ingestion/events/{type} 必须被重写到
     * 下游 /internal/ingestion/events/{type}，且请求体与业务请求头原样到达。
     */
    private void assertIntakeForwarded(String eventType) throws Exception {
        StubServer ingestion = STUBS.get("ingestion");
        ingestion.reset();

        String body = "{\"order_id\":\"ORDER-" + eventType + "-1\"}";
        HttpResponse<String> response = client.send(
                authenticated(base() + "/api/ingestion/events/" + eventType)
                        .timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json")
                        .header("X-Source-Id", "src-1")
                        .header("X-Source-Instance-Id", "inst-1")
                        .header("X-Source-Event-Id", "evt-" + eventType)
                        .header("X-Occurred-At", "2026-12-19T00:00:00Z")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).as("gateway should forward %s intake, body=%s",
                eventType, response.body()).isEqualTo(200);

        Recorded recorded = ingestion.awaitSingle();
        assertThat(recorded.method()).isEqualTo("POST");
        // 关键断言：外部 /api 前缀被重写为下游 /internal 前缀。
        assertThat(recorded.path()).isEqualTo("/internal/ingestion/events/" + eventType);
        assertThat(recorded.body()).isEqualTo(body);
        // 业务请求头必须透传，否则下游无法完成幂等与来源校验。
        assertThat(recorded.header("X-Source-Id")).isEqualTo("src-1");
        assertThat(recorded.header("X-Source-Instance-Id")).isEqualTo("inst-1");
        assertThat(recorded.header("X-Source-Event-Id")).isEqualTo("evt-" + eventType);
        assertThat(recorded.header("X-Occurred-At")).isEqualTo("2026-12-19T00:00:00Z");
        assertThat(recorded.header("Content-Type")).contains("application/json");
    }

    @Test
    void rejectsUnsupportedEventTypeInsteadOfForwardingAnything() throws Exception {
        StubServer ingestion = STUBS.get("ingestion");
        ingestion.reset();

        HttpResponse<String> response = client.send(
                authenticated(base() + "/api/ingestion/events/UNKNOWN")
                        .timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).contains("ROUTE_NOT_FOUND");
        assertThat(ingestion.received()).as("unknown event type must not reach ingestion").isEmpty();
    }

    @Test
    void rejectsGetOnIngestionIntakeBecauseRouteIsPostOnly() throws Exception {
        StubServer ingestion = STUBS.get("ingestion");
        ingestion.reset();

        HttpResponse<String> response = client.send(
                authenticated(base() + "/api/ingestion/events/ORDER")
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(ingestion.received()).isEmpty();
    }

    // ---------------------------------------------------------------- Dataset 查询路由

    @Test
    void forwardsDatasetQueryExecutionToDataServiceWithBodyAndQueryParams() throws Exception {
        StubServer dataService = STUBS.get("data-service");
        dataService.reset();

        String body = "{\"parameterValues\":{},\"filterTemplateIds\":[],\"sortTemplateIds\":[],"
                + "\"pageNumber\":2,\"pageSize\":25}";
        HttpResponse<String> response = client.send(
                authenticated(base()
                        + "/api/datasets/dataset.poc.ods-orders/queries/ods-orders.search/versions/v2/execute"
                        + "?trace=true&tenant=acme")
                        .timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);

        Recorded recorded = dataService.awaitSingle();
        assertThat(recorded.method()).isEqualTo("POST");
        assertThat(recorded.path()).isEqualTo(
                "/internal/datasets/dataset.poc.ods-orders/queries/ods-orders.search/versions/v2/execute");
        // 请求体必须原样透传，网关不得重新序列化或截断。
        assertThat(recorded.body()).isEqualTo(body);
        // 查询参数必须保留。
        assertThat(recorded.query()).contains("trace=true").contains("tenant=acme");
    }

    @Test
    void forwardsPublishedVersionToPlatformManagement() throws Exception {
        StubServer platformManagement = STUBS.get("platform-management");
        platformManagement.reset();

        HttpResponse<String> response = client.send(
                authenticated(base() + "/api/datasets/dataset.poc.orders/published-version")
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        Recorded recorded = platformManagement.awaitSingle();
        assertThat(recorded.method()).isEqualTo("GET");
        // published-version 的真实归属是 platform-management，不是 data-service。
        assertThat(recorded.path()).isEqualTo("/internal/datasets/dataset.poc.orders/published-version");
    }

    @Test
    void forwardsReadResolutionToDataService() throws Exception {
        StubServer dataService = STUBS.get("data-service");
        dataService.reset();

        HttpResponse<String> response = client.send(
                authenticated(base() + "/api/datasets/dataset.poc.orders/read-resolution")
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(dataService.awaitSingle().path())
                .isEqualTo("/internal/datasets/dataset.poc.orders/read-resolution");
    }

    // ---------------------------------------------------------------- 安全边界

    @Test
    void rejectsInternalPathsAtTheGateway() throws Exception {
        for (String path : List.of(
                "/internal/ingestion/events/ORDER",
                "/internal/datasets/dataset.poc.orders/published-version",
                "/internal/datasets/dataset.poc.orders/queries/orders.search/versions/v3/execute",
                "/internal/write-intents",
                "/internal/publications/pub-1/publish")) {
            HttpResponse<String> response = client.send(
                    authenticated(base() + path)
                            .timeout(Duration.ofSeconds(10))
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).as("internal path must not be routed: %s", path).isEqualTo(404);
            assertThat(response.body()).contains("ROUTE_NOT_FOUND");
        }

        // 任何内部路径都不应触达下游。
        assertThat(STUBS.get("ingestion").received()).isEmpty();
        assertThat(STUBS.get("data-service").received()).isEmpty();
        assertThat(STUBS.get("platform-management").received()).isEmpty();
    }

    @Test
    void rejectsUnmatchedPathsWithControlled404() throws Exception {
        for (String path : List.of("/api", "/api/", "/api/unknown", "/api/datasets", "/api/datasets/",
                "/api/datasets/x/unknown-op", "/actuator/env", "/actuator/beans", "/actuator/configprops")) {
            HttpResponse<String> response = client.send(
                    authenticated(base() + path)
                            .timeout(Duration.ofSeconds(10))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).as("path must be rejected: %s", path).isEqualTo(404);
            assertThat(response.body()).contains("ROUTE_NOT_FOUND");
        }

        assertThat(STUBS.get("ingestion").received()).isEmpty();
        assertThat(STUBS.get("data-service").received()).isEmpty();
        assertThat(STUBS.get("platform-management").received()).isEmpty();
    }

    @Test
    void keepsOnlyHealthAndInfoActuatorEndpointsExposed() throws Exception {
        // 存活/就绪端点必须保留：Compose 与 CI 依赖它们。
        for (String path : List.of("/actuator/health", "/actuator/health/readiness", "/actuator/health/liveness")) {
            HttpResponse<String> response = client.send(
                    authenticated(base() + path).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as("probe endpoint must stay available: %s", path).isEqualTo(200);
        }

        // 其他管理端点不得对业务入口开放。
        for (String path : List.of("/actuator/env", "/actuator/beans", "/actuator/configprops",
                "/actuator/threaddump", "/actuator/heapdump", "/actuator/loggers")) {
            HttpResponse<String> response = client.send(
                    authenticated(base() + path).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as("management endpoint must be closed: %s", path)
                    .isIn(404, 401, 403);
        }
    }

    @Test
    void returnsControlledErrorWhenDownstreamIsUnavailable() throws Exception {
        // 停掉 data-service 替身，模拟下游不可用。
        STUBS.get("data-service").stop();

        HttpResponse<String> response = client.send(
                authenticated(base()
                        + "/api/datasets/dataset.poc.orders/queries/orders.search/versions/v2/execute")
                        .timeout(Duration.ofSeconds(20))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"parameterValues\":{}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        // 必须是受控的 5xx，而不是 200、不是连接泄漏、也不是把下游堆栈暴露出去。
        assertThat(response.statusCode()).isBetween(500, 599);
        assertThat(response.body()).doesNotContain("java.net").doesNotContain("Exception");

        // 重新拉起替身，避免影响后续用例（JUnit 方法顺序不保证）。
        STUBS.put("data-service", StubServer.start());
    }

    // ---------------------------------------------------------------- 辅助

    private String base() {
        return "http://127.0.0.1:" + gatewayPort;
    }

    /**
     * 构造一个携带有效凭证的请求。
     *
     * <p>认证已在 S2 启用，所有 /api/** 路由默认要求凭证；本类只验证路由转发，
     * 因此统一注入测试凭证。认证语义本身由 {@code GatewayAuthenticationIntegrationTest} 覆盖。</p>
     */
    private HttpRequest.Builder authenticated(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .header(CallerAuthentication.API_KEY_HEADER, TEST_API_KEY);
    }

    private record Recorded(String method, String path, String query, String body, Map<String, List<String>> headers) {
        String header(String name) {
            return headers.entrySet().stream()
                    .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                    .map(entry -> entry.getValue().isEmpty() ? null : entry.getValue().getFirst())
                    .findFirst()
                    .orElse(null);
        }
    }

    /** 只回显请求的最小 HTTP 替身，不代表任何业务行为。 */
    private static final class StubServer {

        private final HttpServer server;
        private final List<Recorded> recorded = new java.util.concurrent.CopyOnWriteArrayList<>();

        private StubServer(HttpServer server) {
            this.server = server;
        }

        static StubServer start() throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            StubServer stub = new StubServer(server);
            server.createContext("/", stub::handle);
            server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
            server.start();
            return stub;
        }

        static StubServer startUnchecked() {
            try {
                return start();
            } catch (IOException exception) {
                throw new IllegalStateException("cannot start stub server", exception);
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
            throw new AssertionError("stub received no request");
        }

        private void handle(HttpExchange exchange) throws IOException {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            recorded.add(new Recorded(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestURI().getRawQuery(),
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
