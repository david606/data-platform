package com.mtx.dataplatform.gateway.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.mtx.dataplatform.contracts.auth.CallerAuthentication;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * <pre>
 * 测试用的 Identity 认证替身。
 * 用途：让 Gateway 认证过滤器在测试中有一个可控的「Identity」，用于分别构造
 *      认证通过、凭证无效、服务不可用三类场景。
 *
 * 该替身只实现 /internal/auth/verify 的响应约定，不包含真实凭证校验逻辑；
 * 真实凭证校验由 Identity 模块的测试覆盖。
 * </pre>
 */
public final class StubIdentityServer {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpServer server;
    private final Map<String, String> callerByApiKey;
    private volatile boolean unavailable;

    private StubIdentityServer(HttpServer server, Map<String, String> callerByApiKey) {
        this.server = server;
        this.callerByApiKey = callerByApiKey;
    }

    /** 启动替身；{@code callerByApiKey} 定义「有效凭证 → callerId」的映射。 */
    public static StubIdentityServer start(Map<String, String> callerByApiKey) {
        return startOnPort(0, callerByApiKey);
    }

    /**
     * 在指定端口启动替身。
     *
     * <p>用于「Identity 不可达」用例之后恢复到同一地址：Gateway 的 verify-url 在启动时固定，
     * 若新替身换了端口，后续请求会持续得到 503。</p>
     */
    public static StubIdentityServer startOnPort(int port, Map<String, String> callerByApiKey) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
            StubIdentityServer stub = new StubIdentityServer(server, new ConcurrentHashMap<>(callerByApiKey));
            server.createContext("/internal/auth/verify", stub::handle);
            server.setExecutor(Executors.newFixedThreadPool(4));
            server.start();
            return stub;
        } catch (IOException exception) {
            throw new IllegalStateException("cannot start stub identity on port " + port, exception);
        }
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public String verifyUrl() {
        return "http://127.0.0.1:" + port() + CallerAuthentication.INTERNAL_VERIFY_PATH;
    }

    /** 让替身返回 500，模拟 Identity 内部故障。 */
    public void setUnavailable(boolean unavailable) {
        this.unavailable = unavailable;
    }

    public void stop() {
        server.stop(0);
    }

    private void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        if (unavailable) {
            respond(exchange, 500, Map.of("code", "INTERNAL", "message", "stub failure"));
            return;
        }
        String gatewayToken = exchange.getRequestHeaders().getFirst(CallerAuthentication.GATEWAY_TOKEN_HEADER);
        if (gatewayToken == null || gatewayToken.isBlank()) {
            respond(exchange, 401, Map.of("code", "UNAUTHORIZED", "message", "Authentication required"));
            return;
        }
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String apiKey = MAPPER.readTree(body).path("apiKey").asText(null);
        String callerId = apiKey == null ? null : callerByApiKey.get(apiKey);
        if (callerId == null) {
            respond(exchange, 401, Map.of("code", "UNAUTHORIZED", "message", "Authentication required"));
            return;
        }
        respond(exchange, 200, Map.of(
                "callerId", callerId,
                "keyId", "stub-key",
                "expiresAt", "2099-01-01T00:00:00Z"
        ));
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, Map<String, String> body)
            throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(body);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
