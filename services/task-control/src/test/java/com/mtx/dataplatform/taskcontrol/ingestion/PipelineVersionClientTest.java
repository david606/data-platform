package com.mtx.dataplatform.taskcontrol.ingestion;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PipelineVersionClientTest {

    @Test
    void appliesReadTimeoutWhenPipelineDoesNotRespond() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newSingleThreadExecutor());
        server.createContext("/internal/pipelines/pipeline-1/versions/v1", exchange -> {
            try {
                Thread.sleep(1_000);
                byte[] body = """
                        {"pipelineId":"pipeline-1","pipelineVersion":"v1","status":"PUBLISHED"}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
                // The client is expected to close the connection when its read timeout expires.
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            PipelineVersionClient client = new PipelineVersionClient(
                    baseUrl, Duration.ofSeconds(1), Duration.ofMillis(100));

            long startedAt = System.nanoTime();
            assertThatThrownBy(() -> client.requirePublished("pipeline-1", "v1"))
                    .isInstanceOf(ResourceAccessException.class);
            long elapsedMillis = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();

            assertThat(elapsedMillis).isLessThan(800);
        } finally {
            server.stop(0);
        }
    }
}
