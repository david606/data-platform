package com.mtx.dataplatform.platformmanagement.publication.poc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

public final class JdkOdsPublicationApi implements OdsPublicationApi {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public JdkOdsPublicationApi() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(), createPublicationObjectMapper());
    }

    /**
     * Publication CLI 经 JDK HttpClient 直连内部 API，不经过 Spring Boot Jackson 自动配置；
     * 契约中的 {@code LocalDateTime} 字段依赖 JSR-310 模块才能解码服务端 ISO-8601 时间字符串。
     */
    private static ObjectMapper createPublicationObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        return mapper;
    }

    JdkOdsPublicationApi(HttpClient httpClient, ObjectMapper objectMapper) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public PublishedDatasetSnapshot getPublishedPointer(String platformManagementBaseUrl, String datasetId) {
        return exchangeJson(
                "GET",
                platformManagementBaseUrl + "/internal/datasets/"
                        + encode(datasetId) + "/published-version",
                null,
                PublishedDatasetSnapshot.class
        );
    }

    @Override
    public AcceptedExecutionResult fetchAcceptedExecutionResult(
            String taskControlBaseUrl,
            String taskId,
            String attemptId,
            long fencingToken,
            String acceptedEventId
    ) {
        String url = taskControlBaseUrl + "/internal/tasks/" + encode(taskId)
                + "/attempts/" + encode(attemptId) + "/accepted-result"
                + "?fencingToken=" + fencingToken
                + "&eventId=" + encode(acceptedEventId);
        return exchangeJson("GET", url, null, AcceptedExecutionResult.class);
    }

    @Override
    public WriteIntentResponse createWriteIntent(String platformManagementBaseUrl, CreateWriteIntentBody body) {
        JsonNode node = exchangeJsonNode("POST", platformManagementBaseUrl + "/internal/write-intents", body);
        return new WriteIntentResponse(
                text(node, "writeIntentId"),
                text(node, "datasetId"),
                text(node, "status")
        );
    }

    @Override
    public ManifestRegistrationResponse registerManifest(
            String platformManagementBaseUrl,
            String writeIntentId,
            RegisterManifestBody body
    ) {
        JsonNode node = exchangeJsonNode(
                "POST",
                platformManagementBaseUrl + "/internal/write-intents/" + encode(writeIntentId) + "/manifest",
                body
        );
        return new ManifestRegistrationResponse(
                text(node, "manifestId"),
                text(node, "manifestRef"),
                text(node, "status")
        );
    }

    @Override
    public ValidationResponse runValidation(
            String platformManagementBaseUrl,
            String writeIntentId,
            ValidationBody body
    ) {
        JsonNode node = exchangeJsonNode(
                "POST",
                platformManagementBaseUrl + "/internal/write-intents/" + encode(writeIntentId) + "/validation",
                body
        );
        return new ValidationResponse(
                text(node, "validationRunId"),
                text(node, "result"),
                text(node, "intentState")
        );
    }

    @Override
    public PreparationResponse preparePublication(
            String platformManagementBaseUrl,
            String writeIntentId,
            PreparePublicationBody body
    ) {
        JsonNode node = exchangeJsonNode(
                "POST",
                platformManagementBaseUrl + "/internal/write-intents/" + encode(writeIntentId)
                        + "/prepare-publication",
                body
        );
        return new PreparationResponse(
                text(node, "publicationId"),
                text(node, "datasetVersionId"),
                text(node, "status")
        );
    }

    @Override
    public PublishResponse publish(String platformManagementBaseUrl, String publicationId) {
        JsonNode node = exchangeJsonNode(
                "POST",
                platformManagementBaseUrl + "/internal/publications/" + encode(publicationId) + "/publish",
                null
        );
        return new PublishResponse(
                text(node, "publicationId"),
                text(node, "datasetId"),
                text(node, "datasetVersionId"),
                node.get("pointerRevision").asLong()
        );
    }

    private <T> T exchangeJson(String method, String url, Object body, Class<T> type) {
        JsonNode node = exchangeJsonNode(method, url, body);
        try {
            return objectMapper.treeToValue(node, type);
        } catch (IOException exception) {
            throw new ApiCallException(0, false, "Unable to decode response from " + url, exception);
        }
    }

    private JsonNode exchangeJsonNode(String method, String url, Object body) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(60));
            if ("GET".equals(method)) {
                builder.GET();
            } else {
                byte[] payload = body == null
                        ? new byte[0]
                        : objectMapper.writeValueAsBytes(body);
                builder.header("Content-Type", "application/json");
                builder.method(method, HttpRequest.BodyPublishers.ofByteArray(payload));
            }
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return objectMapper.readTree(response.body());
            }
            throw new ApiCallException(
                    response.statusCode(),
                    isTransientHttpStatus(response.statusCode()),
                    method + " " + url + " failed with HTTP " + response.statusCode()
            );
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ApiCallException(0, true, "HTTP call interrupted");
        } catch (IOException exception) {
            throw new ApiCallException(0, true, "HTTP call failed: " + exception.getMessage());
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            throw new ApiCallException(0, false, "Missing field in response: " + field);
        }
        return value.asText();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static boolean isTransientHttpStatus(int statusCode) {
        return statusCode == 429
                || statusCode == 500
                || statusCode == 502
                || statusCode == 503
                || statusCode == 504;
    }
}