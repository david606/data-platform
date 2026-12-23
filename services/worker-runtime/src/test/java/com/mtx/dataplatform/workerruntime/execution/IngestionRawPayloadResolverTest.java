package com.mtx.dataplatform.workerruntime.execution;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.auth.InternalServiceAuthentication;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IngestionRawPayloadResolverTest {
    private static final String RECORD_ID = "00000000-0000-0000-0000-000000000041";
    /** 合成令牌：仅用于测试，与任何真实环境值无关。 */
    private static final String TOKEN = "synthetic-worker-ingestion-token";
    private HttpServer server;
    private byte[] payload;
    private String digest;
    private String responseDigest;
    private volatile String lastServiceTokenHeader;
    private volatile String lastServiceIdHeader;

    @BeforeEach
    void startServer() throws Exception {
        payload = "{\"order_id\":\"ORDER-41\"}".getBytes(StandardCharsets.UTF_8);
        digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        responseDigest = digest;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/ingestion/records/" + RECORD_ID + "/raw-payload", exchange -> {
            lastServiceTokenHeader = exchange.getRequestHeaders().getFirst("X-Service-Token");
            lastServiceIdHeader = exchange.getRequestHeaders().getFirst("X-Service-Id");
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("X-Payload-SHA256", responseDigest);
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void resolvesOnlyTheConfiguredIngestionEndpointAndVerifiesBothDigests() {
        IngestionRawPayloadResolver resolver = resolver(1024);
        var snapshot = snapshot("ingestion-record/" + RECORD_ID + "/raw-payload", digest);

        List<ResolvedExecutionInput> inputs = resolver.resolve(snapshot);

        assertThat(inputs).hasSize(1);
        assertThat(inputs.get(0).contentType()).startsWith("application/json");
        assertThat(inputs.get(0).content()).containsExactly(payload);
        byte[] returned = inputs.get(0).content();
        returned[0] = 0;
        assertThat(inputs.get(0).content()).containsExactly(payload);
    }

    @Test
    void rejectsHeaderDigestMismatchBeforeReturningInput() {
        responseDigest = "b".repeat(64);
        assertThatThrownBy(() -> resolver(1024).resolve(
                snapshot("ingestion-record/" + RECORD_ID + "/raw-payload", digest)))
                .isInstanceOf(IngestionRawPayloadResolver.RawPayloadResolutionException.class)
                .hasMessage("INGESTION_RAW_PAYLOAD_HEADER_DIGEST_MISMATCH");
    }

    @Test
    void rejectsBodyWhoseComputedDigestDiffersFromTheImmutableReference() {
        payload[0] = (byte) 'X';
        assertThatThrownBy(() -> resolver(1024).resolve(
                snapshot("ingestion-record/" + RECORD_ID + "/raw-payload", digest)))
                .isInstanceOf(IngestionRawPayloadResolver.RawPayloadResolutionException.class)
                .hasMessage("INGESTION_RAW_PAYLOAD_DIGEST_MISMATCH");
    }

    @Test
    void rejectsInputReferenceCountOutsideTheInitialSinglePayloadContract() {
        var original = snapshot("ingestion-record/" + RECORD_ID + "/raw-payload", digest);
        var invalid = new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                original.registrationId(), original.eventId(), original.registeredAt(),
                original.taskId(), original.attemptId(), original.fencingToken(), original.taskType(),
                original.pipelineId(), original.pipelineVersion(),
                List.of(original.inputRefs().get(0), original.inputRefs().get(0)), List.of());

        assertThatThrownBy(() -> resolver(1024).resolve(invalid))
                .isInstanceOf(IngestionRawPayloadResolver.RawPayloadResolutionException.class)
                .hasMessage("INGESTION_INPUT_REFERENCE_COUNT_INVALID");
    }

    @Test
    void rejectsUnsupportedReferenceWithoutMakingAnHttpRequest() {
        assertThatThrownBy(() -> resolver(1024).resolve(snapshot(
                "https://attacker.invalid/payload", digest)))
                .isInstanceOf(IngestionRawPayloadResolver.RawPayloadResolutionException.class)
                .hasMessage("INGESTION_INPUT_REFERENCE_UNSUPPORTED");
    }

    @Test
    void rejectsPayloadLargerThanConfiguredLimit() {
        assertThatThrownBy(() -> resolver(4).resolve(
                snapshot("ingestion-record/" + RECORD_ID + "/raw-payload", digest)))
                .isInstanceOf(IngestionRawPayloadResolver.RawPayloadResolutionException.class)
                .hasMessage("INGESTION_RAW_PAYLOAD_SIZE_LIMIT_EXCEEDED");
    }

    private IngestionRawPayloadResolver resolver(int maxBytes) {
        return new IngestionRawPayloadResolver(
                "http://127.0.0.1:" + server.getAddress().getPort(), 2000, maxBytes, TOKEN);
    }

    @Test
    void sendsServiceTokenAndServiceIdOnEveryRequest() {
        resolver(1024).resolve(snapshot("ingestion-record/" + RECORD_ID + "/raw-payload", digest));

        assertThat(lastServiceTokenHeader).isEqualTo(TOKEN);
        assertThat(lastServiceIdHeader).isEqualTo(InternalServiceAuthentication.WORKER_RUNTIME_SERVICE_ID);
    }

    @Test
    void failsWithoutMakingAnAnonymousRequestWhenTokenIsMissing() {
        IngestionRawPayloadResolver anonymous = new IngestionRawPayloadResolver(
                "http://127.0.0.1:" + server.getAddress().getPort(), 2000, 1024, "");

        assertThatThrownBy(() -> anonymous.resolve(
                snapshot("ingestion-record/" + RECORD_ID + "/raw-payload", digest)))
                .isInstanceOf(IngestionRawPayloadResolver.RawPayloadResolutionException.class)
                .hasMessage("INGESTION_SERVICE_TOKEN_NOT_CONFIGURED");

        // 关键：未发起任何 HTTP 请求，不存在匿名降级。
        assertThat(lastServiceTokenHeader).isNull();
    }

    @Test
    void failsWithoutMakingAnAnonymousRequestWhenTokenIsBlank() {
        IngestionRawPayloadResolver anonymous = new IngestionRawPayloadResolver(
                "http://127.0.0.1:" + server.getAddress().getPort(), 2000, 1024, "   ");

        assertThatThrownBy(() -> anonymous.resolve(
                snapshot("ingestion-record/" + RECORD_ID + "/raw-payload", digest)))
                .isInstanceOf(IngestionRawPayloadResolver.RawPayloadResolutionException.class)
                .hasMessage("INGESTION_SERVICE_TOKEN_NOT_CONFIGURED");

        assertThat(lastServiceTokenHeader).isNull();
    }

    @Test
    void surfacesUnauthorizedAsHttp401WithoutLeakingTheToken() {
        server.removeContext("/internal/ingestion/records/" + RECORD_ID + "/raw-payload");
        server.createContext("/internal/ingestion/records/" + RECORD_ID + "/raw-payload", exchange -> {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });

        assertThatThrownBy(() -> resolver(1024).resolve(
                snapshot("ingestion-record/" + RECORD_ID + "/raw-payload", digest)))
                .isInstanceOf(IngestionRawPayloadResolver.RawPayloadResolutionException.class)
                .hasMessage("INGESTION_RAW_PAYLOAD_HTTP_401")
                .hasMessageNotContaining(TOKEN);
    }

    private static ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot(String ref, String version) {
        return new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                1, "event-1", java.time.Instant.parse("2026-12-10T00:00:00Z"),
                "task-1", "attempt-1", 1, "PIPELINE_EXECUTION", "pipeline-1", "v1",
                List.of(new ImmutableReference(ref, version)), List.of());
    }
}
