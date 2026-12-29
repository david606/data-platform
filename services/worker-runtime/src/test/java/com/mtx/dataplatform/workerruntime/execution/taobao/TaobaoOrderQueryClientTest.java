package com.mtx.dataplatform.workerruntime.execution.taobao;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaobaoOrderQueryClientTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void fetchesTokenCachesAndCallsGetOrder() throws Exception {
        AtomicInteger tokenCalls = new AtomicInteger();
        AtomicInteger orderCalls = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            tokenCalls.incrementAndGet();
            write(exchange, 200, "{\"access_token\":\"tok-1\",\"expires_in\":3600}");
        });
        server.createContext("/order", exchange -> {
            orderCalls.incrementAndGet();
            assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer tok-1");
            write(exchange, 200, "{\"id\":\"8097180360010136914\"}");
        });
        server.start();
        int port = server.getAddress().getPort();
        TaobaoOrderQueryClient client = client(port, Clock.fixed(Instant.parse("2026-12-29T00:00:00Z"), ZoneOffset.UTC));

        TaobaoOrderQueryClient.QueryResponse first = client.getOrder("8097180360010136914");
        TaobaoOrderQueryClient.QueryResponse second = client.getOrder("8097180360010136914");

        assertThat(first.body()).contains("8097180360010136914");
        assertThat(second.httpStatus()).isEqualTo(200);
        assertThat(tokenCalls.get()).isEqualTo(1);
        assertThat(orderCalls.get()).isEqualTo(2);
    }

    @Test
    void refreshesExpiredToken() throws Exception {
        AtomicInteger tokenCalls = new AtomicInteger();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-29T00:00:00Z"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            int n = tokenCalls.incrementAndGet();
            write(exchange, 200, "{\"access_token\":\"tok-" + n + "\",\"expires_in\":70}");
        });
        server.createContext("/order", exchange -> write(exchange, 200, "{\"id\":\"1\"}"));
        server.start();
        TaobaoOrderQueryClient client = client(server.getAddress().getPort(), clock);

        client.getOrder("1");
        clock.set(Instant.parse("2026-12-29T00:00:15Z"));
        client.getOrder("1");

        assertThat(tokenCalls.get()).isEqualTo(2);
    }

    @Test
    void retriesOnceAfter401() throws Exception {
        AtomicInteger tokenCalls = new AtomicInteger();
        AtomicInteger orderCalls = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            int n = tokenCalls.incrementAndGet();
            write(exchange, 200, "{\"access_token\":\"tok-" + n + "\",\"expires_in\":3600}");
        });
        server.createContext("/order", exchange -> {
            int n = orderCalls.incrementAndGet();
            if (n == 1) {
                write(exchange, 401, "{\"error\":\"expired\"}");
                return;
            }
            write(exchange, 200, "{\"id\":\"ok\"}");
        });
        server.start();
        TaobaoOrderQueryClient client = client(server.getAddress().getPort(), Clock.systemUTC());

        assertThat(client.getOrder("1").body()).contains("ok");
        assertThat(tokenCalls.get()).isEqualTo(2);
        assertThat(orderCalls.get()).isEqualTo(2);
    }

    @Test
    void failsOnNonSuccessStatus() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange ->
                write(exchange, 200, "{\"access_token\":\"tok-1\",\"expires_in\":3600}"));
        server.createContext("/order", exchange -> write(exchange, 500, "{\"error\":\"upstream\"}"));
        server.start();
        TaobaoOrderQueryClient client = client(server.getAddress().getPort(), Clock.systemUTC());
        assertThatThrownBy(() -> client.getOrder("1"))
                .isInstanceOf(TaobaoOrderQueryClient.TaobaoOrderQueryException.class)
                .hasMessage("TAOBAO_ORDER_QUERY_HTTP_STATUS_500");
    }

    @Test
    void queryRefundFoodInfosReusesTokenAndRetriesAfter401() throws Exception {
        AtomicInteger tokenCalls = new AtomicInteger();
        AtomicInteger refundCalls = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            tokenCalls.incrementAndGet();
            write(exchange, 200, "{\"access_token\":\"tok-" + tokenCalls.get() + "\",\"expires_in\":3600}");
        });
        server.createContext("/refund", exchange -> {
            int n = refundCalls.incrementAndGet();
            if (n == 1) {
                write(exchange, 401, "{\"error\":\"expired\"}");
                return;
            }
            write(exchange, 200, "{\"goodsList\":[]}");
        });
        server.start();
        int port = server.getAddress().getPort();
        TaobaoOrderQueryClient client = new TaobaoOrderQueryClient(
                "http://127.0.0.1:" + port + "/token",
                "http://127.0.0.1:" + port + "/order",
                "http://127.0.0.1:" + port + "/refund",
                "synthetic-key", "synthetic-secret", 3000,
                new ObjectMapper(), Clock.systemUTC(), null);
        assertThat(client.queryRefundFoodInfos("8097180360010136914").body()).contains("goodsList");
        assertThat(tokenCalls.get()).isEqualTo(2);
        assertThat(refundCalls.get()).isEqualTo(2);
    }

    private static TaobaoOrderQueryClient client(int port, Clock clock) {
        return new TaobaoOrderQueryClient(
                "http://127.0.0.1:" + port + "/token",
                "http://127.0.0.1:" + port + "/order",
                "synthetic-key", "synthetic-secret", 3000,
                new ObjectMapper(), clock, null);
    }

    private static void write(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
