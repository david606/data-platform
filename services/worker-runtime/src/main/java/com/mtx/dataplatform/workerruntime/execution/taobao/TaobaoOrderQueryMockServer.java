package com.mtx.dataplatform.workerruntime.execution.taobao;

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
    static final String DEFAULT_ORDER_ID = "8097180360010136914";
    static final String REFUND_BODY = "{\"goodsList\":[{\"uniqueId\":\"synthetic-sku-1\",\"refundedUnit\":1}]}";
    private static final Pattern ORDER_ID = Pattern.compile("\"orderId\"\\s*:\\s*\"([A-Za-z0-9._-]{1,128})\"");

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
            write(exchange, 200, syntheticOrderBody(readOrderId(exchange.getRequestBody())));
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

    static String syntheticOrderBody(String orderId) {
        return "{\"id\":\"" + orderId + "\",\"status\":\"valid\",\"onlinePaid\":true,\"totalPrice\":12800,"
                + "\"groups\":[{\"type\":\"normal\",\"id\":\"g-syn-1\",\"items\":[{"
                + "\"id\":10001,\"skuId\":20001,\"uniqueId\":\"syn-pkg-parent-1\",\"foodType\":7,"
                + "\"quantity\":1,\"price\":12.5,\"total\":12.5,\"userPrice\":12.5,"
                + "\"foodGroup\":["
                + "[{\"id\":30001,\"skuId\":\"sku-c1\",\"quantity\":1,\"price\":1.1,\"total\":1.1}],"
                + "[{\"id\":30002,\"skuId\":\"sku-c2\",\"quantity\":1,\"price\":1.2,\"total\":1.2}],"
                + "[{\"id\":30003,\"skuId\":\"sku-c3\",\"quantity\":1,\"price\":1.3,\"total\":1.3}],"
                + "[{\"id\":30004,\"skuId\":\"sku-c4\",\"quantity\":1,\"price\":1.4,\"total\":1.4}],"
                + "[{\"id\":30005,\"skuId\":\"sku-c5\",\"quantity\":1,\"price\":1.5,\"total\":1.5}]"
                + "]}]}]}";
    }

    private static String readOrderId(InputStream input) throws IOException {
        String body = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        Matcher matcher = ORDER_ID.matcher(body);
        return matcher.find() ? matcher.group(1) : DEFAULT_ORDER_ID;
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
