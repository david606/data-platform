package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 用可注入单调时钟验证 Publication 与 Contract 请求各自使用当时的剩余预算。
 *
 * <p>记录型传输只捕获传给 HTTP 层的 Duration，不替换 MockRestServiceServer 的请求工厂，
 * 也不等待真实时间。JDK 连接超时和读取超时是否写入工厂，由 JdkPublicationHttpTransportTest 验证。</p>
 */
class PublicationHttpDeadlineTest {

    private static final String CONTRACT_DIGEST = "c".repeat(64);
    private static final Duration ONE_SECOND = Duration.ofSeconds(1);

    @Test
    void shouldUseRemainingBudgetForContractRequestAfterPublicationConsumesBudget() {
        AtomicLong clock = new AtomicLong();
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(ONE_SECOND, clock::get);
        List<Duration> publicationTimeouts = new ArrayList<>();
        List<Duration> contractTimeouts = new ArrayList<>();

        RestClient.Builder publicationBuilder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer publicationServer = MockRestServiceServer.bindTo(publicationBuilder).build();
        RestClient.Builder contractBuilder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer contractServer = MockRestServiceServer.bindTo(contractBuilder).build();

        publicationServer.expect(requestTo("http://platform-management/internal/datasets/orders/published-version"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(snapshotJson(), APPLICATION_JSON));
        contractServer.expect(requestTo(contractUrl()))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withResourceNotFound());

        PublishedDatasetReadResolutionService service = new PublishedDatasetReadResolutionService(
                new PlatformManagementPublishedDatasetClient("http://platform-management",
                        recording(publicationBuilder.build(), publicationTimeouts,
                                () -> clock.addAndGet(400_000_000L))),
                new PlatformManagementDatasetReadContractClient("http://platform-management",
                        recording(contractBuilder.build(), contractTimeouts, () -> { })));

        assertThatThrownBy(() -> service.resolveContext("orders", deadline))
                .isInstanceOf(PlatformManagementDatasetReadContractClient.DatasetReadContractNotFoundException.class);
        publicationServer.verify();
        contractServer.verify();
        assertThat(publicationTimeouts).containsExactly(Duration.ofNanos(1_000_000_000L));
        assertThat(contractTimeouts).containsExactly(Duration.ofNanos(600_000_000L));
    }

    @Test
    void shouldNotStartContractRequestWhenPublicationExhaustsBudget() {
        AtomicLong clock = new AtomicLong();
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(ONE_SECOND, clock::get);
        List<Duration> publicationTimeouts = new ArrayList<>();
        List<Duration> contractTimeouts = new ArrayList<>();

        RestClient.Builder publicationBuilder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer publicationServer = MockRestServiceServer.bindTo(publicationBuilder).build();
        publicationServer.expect(requestTo("http://platform-management/internal/datasets/orders/published-version"))
                .andRespond(withSuccess(snapshotJson(), APPLICATION_JSON));
        RestClient contractClient = RestClient.builder()
                .baseUrl("http://platform-management")
                .requestFactory((uri, method) -> {
                    throw new AssertionError("contract HTTP request must not start");
                })
                .build();

        PublishedDatasetReadResolutionService service = new PublishedDatasetReadResolutionService(
                new PlatformManagementPublishedDatasetClient("http://platform-management",
                        recording(publicationBuilder.build(), publicationTimeouts,
                                () -> clock.set(ONE_SECOND.toNanos()))),
                new PlatformManagementDatasetReadContractClient("http://platform-management",
                        recording(contractClient, contractTimeouts, () -> { })));

        assertThatThrownBy(() -> service.resolveContext("orders", deadline))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class);
        publicationServer.verify();
        assertThat(publicationTimeouts).containsExactly(ONE_SECOND);
        assertThat(contractTimeouts).isEmpty();
    }

    @Test
    void shouldPassSubMillisecondRemainderWithoutRoundingUp() {
        AtomicLong clock = new AtomicLong();
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofMillis(2), clock::get);
        clock.set(1_000_100L);
        List<Duration> applied = new ArrayList<>();
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://platform-management/internal/datasets/orders/published-version"))
                .andRespond(withResourceNotFound());
        PlatformManagementPublishedDatasetClient client = new PlatformManagementPublishedDatasetClient(
                "http://platform-management", recording(builder.build(), applied, () -> { }));

        assertThat(client.findPublished("orders", deadline)).isEmpty();
        server.verify();
        assertThat(applied).containsExactly(Duration.ofNanos(999_900L));
    }

    @Test
    void shouldKeepPublicationNotFoundWhenDeadlineStillHasBudget() {
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofSeconds(2), () -> 0L);
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PlatformManagementPublishedDatasetClient client =
                new PlatformManagementPublishedDatasetClient(builder.build());
        server.expect(requestTo("http://platform-management/internal/datasets/orders/published-version"))
                .andRespond(withResourceNotFound());

        assertThat(client.findPublished("orders", deadline)).isEmpty();
        server.verify();
    }

    @Test
    void shouldKeepExactContractNotFoundWhenDeadlineStillHasBudget() {
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofSeconds(2), () -> 0L);
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                "orders", "orders-read", "contract-v1", "schema-v1", CONTRACT_DIGEST);
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PlatformManagementDatasetReadContractClient client =
                new PlatformManagementDatasetReadContractClient(builder.build());
        server.expect(requestTo(contractUrl())).andRespond(withResourceNotFound());

        assertThatThrownBy(() -> client.resolveExact(identity, deadline))
                .isInstanceOf(PlatformManagementDatasetReadContractClient.DatasetReadContractNotFoundException.class);
        server.verify();
    }

    @Test
    void shouldNotCallInjectedClientWhenBudgetIsAlreadyExhausted() {
        AtomicLong clock = new AtomicLong();
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(ONE_SECOND, clock::get);
        clock.set(ONE_SECOND.toNanos());
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PlatformManagementPublishedDatasetClient client =
                new PlatformManagementPublishedDatasetClient(builder.build());

        assertThatThrownBy(() -> client.findPublished("orders", deadline))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class);
        server.verify();
    }

    @Test
    void shouldNotOpenTransportWhenBudgetIsAlreadyExhausted() {
        AtomicLong clock = new AtomicLong();
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(ONE_SECOND, clock::get);
        clock.set(ONE_SECOND.toNanos());
        AtomicInteger calls = new AtomicInteger();
        PlatformManagementPublishedDatasetClient client = new PlatformManagementPublishedDatasetClient(
                "http://platform-management", new PublicationHttpTransport() {
                    @Override
                    public <T> T execute(String baseUrl, Duration remaining, Function<RestClient, T> request) {
                        calls.incrementAndGet();
                        throw new AssertionError("HTTP transport must not start");
                    }
                });

        assertThatThrownBy(() -> client.findPublished("orders", deadline))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void shouldClassifyOnlyHttpTimeoutAndKeepOrdinaryTransportErrors() {
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofSeconds(2), () -> 0L);
        assertThatThrownBy(() -> clientThrowing(new HttpTimeoutException("request timed out"))
                .findPublished("orders", deadline))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class)
                .cause()
                .isInstanceOf(ResourceAccessException.class)
                .cause()
                .isInstanceOf(HttpTimeoutException.class);

        assertThatThrownBy(() -> clientThrowing(new ConnectException("Connect timed out"))
                .findPublished("orders", deadline))
                .isInstanceOf(ResourceAccessException.class)
                .hasCauseInstanceOf(ConnectException.class);
        assertThatThrownBy(() -> clientThrowing(new UnknownHostException("dns.example.invalid"))
                .findPublished("orders", deadline))
                .isInstanceOf(ResourceAccessException.class)
                .hasCauseInstanceOf(UnknownHostException.class);
    }

    private static PlatformManagementPublishedDatasetClient clientThrowing(IOException failure) {
        return new PlatformManagementPublishedDatasetClient("http://platform-management",
                new PublicationHttpTransport() {
                    @Override
                    public <T> T execute(String baseUrl, Duration remaining, Function<RestClient, T> request) {
                        RestClient restClient = RestClient.builder()
                                .baseUrl(baseUrl)
                                .requestFactory((uri, method) -> {
                                    throw failure;
                                })
                                .build();
                        return request.apply(restClient);
                    }
                });
    }

    private static PublicationHttpTransport recording(
            RestClient restClient,
            List<Duration> appliedTimeouts,
            Runnable afterRequest
    ) {
        return new PublicationHttpTransport() {
            @Override
            public <T> T execute(String baseUrl, Duration remaining, Function<RestClient, T> request) {
                appliedTimeouts.add(remaining);
                try {
                    return request.apply(restClient);
                } finally {
                    afterRequest.run();
                }
            }
        };
    }

    private static String contractUrl() {
        return "http://platform-management/internal/datasets/orders/read-contract"
                + "?contractId=orders-read&contractVersion=contract-v1&schemaVersion=schema-v1"
                + "&contractDigest=" + CONTRACT_DIGEST;
    }

    private static String snapshotJson() {
        return """
                {
                  "datasetId":"orders",
                  "datasetVersionId":"version-1",
                  "datasetVersion":"v1",
                  "publicationId":"publication-1",
                  "publicationType":"PUBLISH",
                  "pointerRevision":1,
                  "manifestId":"manifest-1",
                  "manifestDigest":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                  "manifestSchemaVersion":"1",
                  "claimGeneration":3,
                  "schemaVersion":"schema-v1",
                  "contractId":"orders-read",
                  "contractVersion":"contract-v1",
                  "contractDigest":"%s",
                  "memberCount":1,
                  "publishedAt":"2026-12-11T10:00:00",
                  "members":[{
                    "objectKey":"part-1",
                    "logicalObjectId":"orders",
                    "objectKind":"TABLE",
                    "physicalLocator":"doris://warehouse/orders_v1",
                    "physicalObjectVersion":"object-v1",
                    "schemaDigest":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                    "contentDigest":null,
                    "rowCount":10,
                    "byteSize":100
                  }]
                }
                """.formatted(CONTRACT_DIGEST);
    }
}
