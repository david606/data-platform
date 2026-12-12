package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证 JDK HttpClient 连接超时和 JdkClientHttpRequestFactory 读取超时来自当次剩余预算。
 *
 * <p>预算数值测试读取工厂上的配置，不等待真实时间。原生超时分类会等待一次短暂的真实读取超时，
 * 用来确认 Spring 7.0.1 工厂抛出的 HttpTimeoutException 被归类为执行超时。
 * 客户端关闭只释放本次 HttpClient，本测试不把它当作 HTTP 请求已取消的证据。</p>
 */
class JdkPublicationHttpTransportTest {

    @Test
    void shouldInitiateClientShutdownWithoutWaitingAfterRequestCompletion() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        when(httpClient.isTerminated()).thenReturn(false);

        JdkPublicationHttpTransport.release(httpClient);

        verify(httpClient).shutdown();
        verify(httpClient).shutdownNow();
        verify(httpClient, never()).awaitTermination(org.mockito.ArgumentMatchers.any(Duration.class));
    }

    @Test
    void shouldApplyEachSuppliedBudgetToConnectAndReadTimeouts() throws Exception {
        JdkPublicationHttpTransport transport = new JdkPublicationHttpTransport();
        Duration first = Duration.ofNanos(1_500_000_000L);
        Duration second = Duration.ofNanos(999_900L);

        try (JdkPublicationHttpTransport.ConfiguredDeadlineRequest firstRequest = transport.open(first)) {
            assertThat(firstRequest.httpClient().connectTimeout()).contains(first);
            assertThat(readTimeout(firstRequest.requestFactory())).isEqualTo(first);
        }
        try (JdkPublicationHttpTransport.ConfiguredDeadlineRequest secondRequest = transport.open(second)) {
            assertThat(secondRequest.httpClient().connectTimeout()).contains(second);
            assertThat(readTimeout(secondRequest.requestFactory())).isEqualTo(second);
        }
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void shouldClassifyNativeHttpTimeoutAsQueryExecutionTimeout() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread acceptor = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    Thread.sleep(30_000L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (IOException ignored) {
                    // 读取超时后连接可能被关闭；服务端不返回 HTTP 响应。
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();
            PlatformManagementPublishedDatasetClient client = new PlatformManagementPublishedDatasetClient(
                    "http://127.0.0.1:" + server.getLocalPort(), new JdkPublicationHttpTransport());
            QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofMillis(300));
            long started = System.nanoTime();

            assertThatThrownBy(() -> client.findPublished("orders", deadline))
                    .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class)
                    .cause()
                    .isInstanceOf(ResourceAccessException.class)
                    .cause()
                    .isInstanceOf(HttpTimeoutException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
        }
    }

    @Test
    void shouldKeepConnectionRefusedDistinctFromExecutionTimeout() throws Exception {
        int port;
        try (ServerSocket server = new ServerSocket(0)) {
            port = server.getLocalPort();
        }
        PlatformManagementPublishedDatasetClient client = new PlatformManagementPublishedDatasetClient(
                "http://127.0.0.1:" + port, new JdkPublicationHttpTransport());
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofSeconds(2));

        assertThatThrownBy(() -> client.findPublished("orders", deadline))
                .isInstanceOf(ResourceAccessException.class)
                .hasCauseInstanceOf(ConnectException.class);
    }

    @Test
    void shouldKeepHttpServerErrorDistinctFromExecutionTimeout() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/datasets/orders/published-version", exchange -> {
            byte[] body = "unavailable".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        try {
            PlatformManagementPublishedDatasetClient client = new PlatformManagementPublishedDatasetClient(
                    "http://127.0.0.1:" + server.getAddress().getPort(), new JdkPublicationHttpTransport());
            QueryExecutionDeadline deadline = QueryExecutionDeadline.start(
                    Duration.ofSeconds(2), new AtomicLong()::get);

            assertThatThrownBy(() -> client.findPublished("orders", deadline))
                    .isInstanceOf(HttpServerErrorException.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void shouldKeepHttpNotFoundDistinctFromExecutionTimeout() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/datasets/orders/published-version", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            PlatformManagementPublishedDatasetClient client = new PlatformManagementPublishedDatasetClient(
                    "http://127.0.0.1:" + server.getAddress().getPort(), new JdkPublicationHttpTransport());
            QueryExecutionDeadline deadline = QueryExecutionDeadline.start(
                    Duration.ofSeconds(2), new AtomicLong()::get);

            assertThat(client.findPublished("orders", deadline)).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    /** 读取 Spring Framework 7.0.1 JdkClientHttpRequestFactory 实际保存的读取超时。 */
    private static Duration readTimeout(JdkClientHttpRequestFactory factory) throws Exception {
        Field field = JdkClientHttpRequestFactory.class.getDeclaredField("readTimeout");
        field.setAccessible(true);
        return (Duration) field.get(factory);
    }
}
