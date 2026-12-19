package com.mtx.dataplatform.platformmanagement.publication.poc;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdkOdsPublicationApiJsonDecodingTest {

    private static final String PUBLISHED_AT = "2026-12-16T15:02:25.036049";
    private static final String SCHEMA_DIGEST = "e".repeat(64);
    private static final String MANIFEST_DIGEST = "d".repeat(64);
    private static final String CONTRACT_DIGEST = OdsPublicationOrchestrationIds.ODS_CONTRACT_DIGEST;
    private static final String RESULT_DIGEST = "c".repeat(64);

    @Test
    void shouldDecodePublishedDatasetSnapshotIncludingPublishedAt() throws Exception {
        String body = """
                {
                  "datasetId": "dataset.poc.orders",
                  "datasetVersionId": "version-df2055113edbadde33370e27efb5e449",
                  "datasetVersion": "v1",
                  "publicationId": "publication-ods-1",
                  "publicationType": "STANDARD",
                  "pointerRevision": 1,
                  "manifestId": "manifest-1",
                  "manifestDigest": "%s",
                  "manifestSchemaVersion": "1",
                  "claimGeneration": 1,
                  "schemaVersion": "%s",
                  "contractId": "%s",
                  "contractVersion": "%s",
                  "contractDigest": "%s",
                  "memberCount": 1,
                  "publishedAt": "%s",
                  "members": [
                    {
                      "objectKey": "part-1",
                      "logicalObjectId": "orders",
                      "objectKind": "TABLE",
                      "physicalLocator": "doris://poc/ods_orders",
                      "physicalObjectVersion": "object-v1",
                      "schemaDigest": "%s",
                      "contentDigest": null,
                      "rowCount": 1,
                      "byteSize": 64,
                      "storageEngine": "DORIS",
                      "storageProfileId": "doris-poc-default"
                    }
                  ]
                }
                """.formatted(
                MANIFEST_DIGEST,
                OdsPublicationOrchestrationIds.ODS_SCHEMA_VERSION,
                OdsPublicationOrchestrationIds.ODS_CONTRACT_ID,
                OdsPublicationOrchestrationIds.ODS_CONTRACT_VERSION,
                CONTRACT_DIGEST,
                PUBLISHED_AT,
                SCHEMA_DIGEST
        );
        HttpServer server = jsonServer("/internal/datasets/dataset.poc.orders/published-version", 200, body);
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            JdkOdsPublicationApi api = new JdkOdsPublicationApi();

            PublishedDatasetSnapshot snapshot = api.getPublishedPointer(baseUrl, "dataset.poc.orders");

            assertThat(snapshot.datasetId()).isEqualTo("dataset.poc.orders");
            assertThat(snapshot.datasetVersionId()).isEqualTo("version-df2055113edbadde33370e27efb5e449");
            assertThat(snapshot.pointerRevision()).isEqualTo(1L);
            assertThat(snapshot.publishedAt()).isEqualTo(LocalDateTime.parse(PUBLISHED_AT));
            assertThat(snapshot.members()).hasSize(1);
            PublishedDatasetSnapshot.Member member = snapshot.members().getFirst();
            assertThat(member.storageEngine()).isEqualTo("DORIS");
            assertThat(member.storageProfileId()).isEqualTo("doris-poc-default");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void shouldDecodeAcceptedExecutionResultIncludingAcceptedAt() throws Exception {
        String body = """
                {
                  "taskId": "task-1",
                  "attemptId": "attempt-1",
                  "fencingToken": 7,
                  "eventId": "event-result-1",
                  "outcome": "SUCCEEDED",
                  "outputManifestRef": "manifest-ref-1",
                  "resultDigest": "%s",
                  "failureCategory": null,
                  "safeErrorCode": null,
                  "acceptedAt": "%s"
                }
                """.formatted(RESULT_DIGEST, PUBLISHED_AT);
        HttpServer server = jsonServer(
                "/internal/tasks/task-1/attempts/attempt-1/accepted-result",
                200,
                body
        );
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            JdkOdsPublicationApi api = new JdkOdsPublicationApi();

            AcceptedExecutionResult result = api.fetchAcceptedExecutionResult(
                    baseUrl, "task-1", "attempt-1", 7L, "event-result-1");

            assertThat(result.taskId()).isEqualTo("task-1");
            assertThat(result.outcome()).isEqualTo("SUCCEEDED");
            assertThat(result.resultDigest()).isEqualTo(RESULT_DIGEST);
            assertThat(result.acceptedAt()).isEqualTo(LocalDateTime.parse(PUBLISHED_AT));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void shouldClassifyHttpErrorsWithoutRegression() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/datasets/missing/published-version", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.createContext("/internal/publications/pub-1/publish", exchange -> {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            JdkOdsPublicationApi api = new JdkOdsPublicationApi();

            assertThatThrownBy(() -> api.getPublishedPointer(baseUrl, "missing"))
                    .isInstanceOf(OdsPublicationApi.ApiCallException.class)
                    .satisfies(thrown -> {
                        OdsPublicationApi.ApiCallException error = (OdsPublicationApi.ApiCallException) thrown;
                        assertThat(error.statusCode()).isEqualTo(404);
                        assertThat(error.transientFailure()).isFalse();
                    });

            assertThatThrownBy(() -> api.publish(baseUrl, "pub-1"))
                    .isInstanceOf(OdsPublicationApi.ApiCallException.class)
                    .satisfies(thrown -> {
                        OdsPublicationApi.ApiCallException error = (OdsPublicationApi.ApiCallException) thrown;
                        assertThat(error.statusCode()).isEqualTo(503);
                        assertThat(error.transientFailure()).isTrue();
                    });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void shouldKeepDecodeFailureCauseWithoutEchoingResponseBody() throws Exception {
        String body = """
                {
                  "datasetId": "dataset.poc.orders",
                  "publishedAt": "not-a-timestamp"
                }
                """;
        HttpServer server = jsonServer("/internal/datasets/dataset.poc.orders/published-version", 200, body);
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            JdkOdsPublicationApi api = new JdkOdsPublicationApi();

            assertThatThrownBy(() -> api.getPublishedPointer(baseUrl, "dataset.poc.orders"))
                    .isInstanceOf(OdsPublicationApi.ApiCallException.class)
                    .satisfies(thrown -> {
                        OdsPublicationApi.ApiCallException error = (OdsPublicationApi.ApiCallException) thrown;
                        assertThat(error.getMessage()).contains("/published-version");
                        assertThat(error.getMessage()).doesNotContain("not-a-timestamp");
                        assertThat(error.getCause()).isNotNull();
                    });
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer jsonServer(String path, int status, String jsonBody) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            byte[] body = jsonBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        return server;
    }
}