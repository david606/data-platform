package com.mtx.dataplatform.workerruntime.execution.taobao;

import com.sun.net.httpserver.HttpServer;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * Dev E2E 用的进程内 Mock 淘宝 Token / getOrder 接口。默认关闭。
 *
 * <p>响应是合成 JSON，证据等级 {@code SYNTHETIC_TEST}，不是真实淘宝接口。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.taobao.order-query.mock-server",
        name = "enabled",
        havingValue = "true")
public class TaobaoOrderQueryMockServer {

    private static final Logger log = LoggerFactory.getLogger(TaobaoOrderQueryMockServer.class);

    static final String TOKEN_BODY = "{\"access_token\":\"synthetic-taobao-token\",\"expires_in\":3600,\"token_type\":\"Bearer\"}";
    static final String ORDER_BODY = "{\"id\":\"8097180360010136914\",\"status\":\"valid\",\"onlinePaid\":true,\"totalPrice\":12800}";
    static final String REFUND_BODY = "{\"goodsList\":[{\"uniqueId\":\"synthetic-sku-1\",\"refundedUnit\":1}]}";

    private final int port;
    private HttpServer server;

    public TaobaoOrderQueryMockServer(
            @org.springframework.beans.factory.annotation.Value(
                    "${worker-runtime.taobao.order-query.mock-server.port:18081}") int port) {
        this.port = port;
    }

    @PostConstruct
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/token", exchange -> write(exchange, 200, TOKEN_BODY));
        server.createContext("/order/getOrder", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth == null || !auth.startsWith("Bearer ")) {
                write(exchange, 401, "{\"error\":\"unauthorized\"}");
                return;
            }
            write(exchange, 200, ORDER_BODY);
        });
        server.createContext("/order/queryRefundFoodInfos", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth == null || !auth.startsWith("Bearer ")) {
                write(exchange, 401, "{\"error\":\"unauthorized\"}");
                return;
            }
            write(exchange, 200, REFUND_BODY);
        });
        server.start();
        log.info("淘宝 getOrder Mock 已监听 127.0.0.1:{}，证据等级 SYNTHETIC_TEST", port);
    }

    @PreDestroy
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void write(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
