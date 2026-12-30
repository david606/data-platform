package com.mtx.dataplatform.workerruntime.execution.jd;

import com.sun.net.httpserver.HttpServer;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dev E2E 用的进程内 Mock 京东 {@code order/es/query}。默认关闭。
 *
 * <p>响应是合成 JSON，证据等级 {@code SYNTHETIC_TEST}，不是真实京东接口。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.jd.order-query.mock-server",
        name = "enabled",
        havingValue = "true")
public class JdOrderQueryMockServer {

    private static final Logger log = LoggerFactory.getLogger(JdOrderQueryMockServer.class);
    private static final Pattern ORDER_ID = Pattern.compile("\"orderId\"\\s*:\\s*\"([A-Za-z0-9._-]{1,128})\"");

    private final int port;
    private HttpServer server;

    public JdOrderQueryMockServer(
            @org.springframework.beans.factory.annotation.Value(
                    "${worker-runtime.jd.order-query.mock-server.port:18082}") int port) {
        this.port = port;
    }

    @PostConstruct
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/order/es/query", exchange -> {
            String appKey = exchange.getRequestHeaders().getFirst("X-Jd-App-Key");
            if (appKey == null || appKey.isBlank()) {
                write(exchange, 401, "{\"code\":\"-1\",\"msg\":\"unauthorized\"}");
                return;
            }
            write(exchange, 200, syntheticOrderBody(readOrderId(exchange.getRequestBody())));
        });
        server.start();
        log.info("京东 order/es/query Mock 已监听 127.0.0.1:{}，证据等级 SYNTHETIC_TEST", port);
    }

    @PreDestroy
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    static String syntheticOrderBody(String orderId) {
        return "{\"code\":\"0\",\"msg\":\"success\",\"data\":{"
                + "\"orderId\":\"" + orderId + "\","
                + "\"orderStatus\":32000,"
                + "\"orderTotalMoney\":12800"
                + "}}";
    }

    private static String readOrderId(InputStream body) throws IOException {
        String text = new String(body.readAllBytes(), StandardCharsets.UTF_8);
        Matcher matcher = ORDER_ID.matcher(text);
        return matcher.find() ? matcher.group(1) : "JD-SYNTHETIC-UNKNOWN";
    }

    private static void write(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
