package com.mtx.dataplatform.workerruntime.execution.jd;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdOrderQueryClientTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void postsOrderIdAndReturnsBody() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/order/es/query", exchange -> {
            assertThat(exchange.getRequestHeaders().getFirst("X-Jd-App-Key")).isEqualTo("app-1");
            byte[] body = "{\"data\":{\"orderId\":\"JD1\",\"orderStatus\":32000}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        JdOrderQueryClient client = new JdOrderQueryClient(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/order/es/query",
                "app-1", "secret-1", 3000, null);
        JdOrderQueryClient.QueryResponse response = client.queryOrder("JD1");
        assertThat(response.httpStatus()).isEqualTo(200);
        assertThat(response.body()).contains("JD1");
    }

    @Test
    void mapsRateLimitCode() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/order/es/query", exchange -> {
            byte[] body = "{\"code\":\"10032\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        JdOrderQueryClient client = new JdOrderQueryClient(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/order/es/query",
                "app-1", "secret-1", 3000, null);
        assertThatThrownBy(() -> client.queryOrder("JD1"))
                .isInstanceOf(JdOrderQueryClient.JdOrderQueryException.class)
                .hasMessage("JD_ORDER_QUERY_RATE_LIMITED");
    }
}
