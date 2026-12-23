package com.mtx.dataplatform.workerruntime.execution;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.auth.InternalServiceAuthentication;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves only the platform's opaque Ingestion reference format against a configured,
 * trusted service origin. A task reference can never select an arbitrary network target.
 */
@Component
public class IngestionRawPayloadResolver {
    private static final Logger log = LoggerFactory.getLogger(IngestionRawPayloadResolver.class);
    private static final Pattern REF_PATTERN = Pattern.compile(
            "^ingestion-record/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})/raw-payload$");
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final String DIGEST_HEADER = "X-Payload-SHA256";
    private static final String SERVICE_ID_HEADER = "X-Service-Id";

    private final URI serviceOrigin;
    private final Duration timeout;
    private final int maxBytes;
    private final String serviceToken;
    private final HttpClient client;

    public IngestionRawPayloadResolver(
            @Value("${worker-runtime.input.ingestion.base-url:http://127.0.0.1:8084}") String baseUrl,
            @Value("${worker-runtime.input.ingestion.timeout-ms:5000}") long timeoutMillis,
            @Value("${worker-runtime.input.ingestion.max-bytes:10485760}") int maxBytes,
            @Value("${worker-runtime.input.ingestion.service-token:}") String serviceToken) {
        if (timeoutMillis < 1 || maxBytes < 1 || maxBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("INVALID_INGESTION_INPUT_RESOLVER_CONFIGURATION");
        }
        // 令牌为空不阻止构造：服务必须能独立启动。缺失只在 resolve() 时以明确错误码失败，
        // 绝不以匿名请求降级。
        this.serviceToken = serviceToken == null ? "" : serviceToken;
        if (this.serviceToken.isBlank()) {
            log.warn("worker-runtime.input.ingestion.service-token 未配置：读取 Ingestion 原始报文将被拒绝（401）。"
                    + "请通过环境变量 WORKER_INGESTION_TOKEN 注入与 Ingestion 相同的令牌。");
        }
        try {
            URI configured = URI.create(baseUrl);
            if (!("http".equalsIgnoreCase(configured.getScheme())
                    || "https".equalsIgnoreCase(configured.getScheme()))
                    || configured.getHost() == null || configured.getUserInfo() != null
                    || configured.getQuery() != null || configured.getFragment() != null
                    || (configured.getPath() != null && !configured.getPath().isEmpty()
                        && !"/".equals(configured.getPath()))) {
                throw new IllegalArgumentException("INVALID_INGESTION_INPUT_BASE_URL");
            }
            this.serviceOrigin = new URI(configured.getScheme(), null, configured.getHost(),
                    configured.getPort(), "", null, null);
        } catch (RuntimeException | java.net.URISyntaxException exception) {
            throw new IllegalArgumentException("INVALID_INGESTION_INPUT_BASE_URL", exception);
        }
        this.timeout = Duration.ofMillis(timeoutMillis);
        this.maxBytes = maxBytes;
        this.client = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** Initial POC contract deliberately resolves exactly one raw Ingestion payload. */
    public List<ResolvedExecutionInput> resolve(ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot) {
        if (snapshot == null || snapshot.inputRefs() == null || snapshot.inputRefs().size() != 1) {
            throw new RawPayloadResolutionException("INGESTION_INPUT_REFERENCE_COUNT_INVALID");
        }
        // 令牌缺失时明确失败，不发起匿名请求：宁可失败也不把「未认证」伪装成「已认证」。
        if (serviceToken.isBlank()) {
            throw new RawPayloadResolutionException("INGESTION_SERVICE_TOKEN_NOT_CONFIGURED");
        }
        ImmutableReference reference = snapshot.inputRefs().get(0);
        if (reference == null || reference.ref() == null || reference.version() == null
                || !SHA256_PATTERN.matcher(reference.version()).matches()) {
            throw new RawPayloadResolutionException("INGESTION_INPUT_REFERENCE_INVALID");
        }
        Matcher matcher = REF_PATTERN.matcher(reference.ref());
        if (!matcher.matches()) {
            throw new RawPayloadResolutionException("INGESTION_INPUT_REFERENCE_UNSUPPORTED");
        }

        URI endpoint = serviceOrigin.resolve("/internal/ingestion/records/" + matcher.group(1) + "/raw-payload");
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header(InternalServiceAuthentication.SERVICE_TOKEN_HEADER, serviceToken)
                .header(SERVICE_ID_HEADER, InternalServiceAuthentication.WORKER_RUNTIME_SERVICE_ID)
                .GET().build();
        try {
            HttpResponse<byte[]> response = client.send(request,
                    info -> new BoundedBodySubscriber(maxBytes));
            if (response.statusCode() != 200) {
                throw new RawPayloadResolutionException("INGESTION_RAW_PAYLOAD_HTTP_" + response.statusCode());
            }
            String declaredDigest = response.headers().firstValue(DIGEST_HEADER).orElse("");
            if (!reference.version().equals(declaredDigest)) {
                throw new RawPayloadResolutionException("INGESTION_RAW_PAYLOAD_HEADER_DIGEST_MISMATCH");
            }
            long declaredLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (declaredLength > maxBytes) {
                throw new RawPayloadResolutionException("INGESTION_RAW_PAYLOAD_SIZE_LIMIT_EXCEEDED");
            }
            byte[] content = response.body();
            String actualDigest = sha256(content);
            if (!reference.version().equals(actualDigest)) {
                throw new RawPayloadResolutionException("INGESTION_RAW_PAYLOAD_DIGEST_MISMATCH");
            }
            String contentType = response.headers().firstValue("Content-Type")
                    .orElse("application/octet-stream");
            return List.of(new ResolvedExecutionInput(
                    reference.ref(), reference.version(), contentType, content));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new RawPayloadResolutionException("INGESTION_RAW_PAYLOAD_REQUEST_INTERRUPTED", exception);
        } catch (IOException exception) {
            if (hasCause(exception, PayloadTooLargeException.class)) {
                throw new RawPayloadResolutionException("INGESTION_RAW_PAYLOAD_SIZE_LIMIT_EXCEEDED", exception);
            }
            throw new RawPayloadResolutionException("INGESTION_RAW_PAYLOAD_READ_FAILED", exception);
        }
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (type.isInstance(current)) return true;
        }
        return false;
    }

    /**
     * Buffers only up to the configured ceiling. Because the HTTP client's body stage
     * completes after this subscriber finishes, the request timeout also bounds body reads.
     */
    private static final class BoundedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private Flow.Subscription subscription;

        private BoundedBodySubscriber(int limit) {
            this.limit = limit;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> chunks) {
            for (ByteBuffer chunk : chunks) {
                int size = chunk.remaining();
                if ((long) buffer.size() + size > limit) {
                    subscription.cancel();
                    body.completeExceptionally(new PayloadTooLargeException());
                    return;
                }
                byte[] bytes = new byte[size];
                chunk.get(bytes);
                buffer.write(bytes, 0, bytes.length);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable error) {
            body.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            body.complete(buffer.toByteArray());
        }
    }

    private static class PayloadTooLargeException extends IOException {}

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA_256_UNAVAILABLE", exception);
        }
    }

    public static class RawPayloadResolutionException extends RuntimeException {
        public RawPayloadResolutionException(String message) {
            super(message);
        }

        public RawPayloadResolutionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
