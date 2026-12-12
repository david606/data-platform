package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionController;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionTimeoutProperties;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReaderRegistry;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

/**
 * 验证 Publication 两段解析的传输超时能经过真实客户端和执行服务映射为 HTTP 504。
 * 传输端口使用确定性替身注入超时原因，不启动外部服务，也不把替身测试当作真实网络取消证据。
 */
class PublicationTimeoutHttpFlowTest {

    private static final String BASE_URL = "http://platform-management.test";

    @Test
    void shouldMapPublishedSnapshotHttpTimeoutToGatewayTimeout() throws Exception {
        TimeoutAtCallTransport transport = new TimeoutAtCallTransport(snapshot(), 1);
        MockMvc mockMvc = createMockMvc(transport);

        mockMvc.perform(executeRequest())
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("QUERY_EXECUTION_TIMEOUT"));

        assertEquals(1, transport.calls());
    }

    @Test
    void shouldMapReadContractHttpTimeoutToGatewayTimeoutAfterSnapshotResolution() throws Exception {
        TimeoutAtCallTransport transport = new TimeoutAtCallTransport(snapshot(), 2);
        MockMvc mockMvc = createMockMvc(transport);

        mockMvc.perform(executeRequest())
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("QUERY_EXECUTION_TIMEOUT"));

        assertEquals(2, transport.calls());
    }

    @Test
    void shouldPreserveNonTimeoutTransportFailure() {
        ResourceAccessException connectionFailure =
                new ResourceAccessException("connection refused", new ConnectException("refused"));
        DeadlineBoundPublicationCaller caller = DeadlineBoundPublicationCaller.forBaseUrl(
                BASE_URL, new PublicationHttpTransport() {
                    @Override
                    public <T> T execute(
                            String baseUrl,
                            Duration remaining,
                            Function<RestClient, T> request
                    ) {
                        throw connectionFailure;
                    }
                });

        ResourceAccessException actual = org.junit.jupiter.api.Assertions.assertThrows(
                ResourceAccessException.class,
                () -> caller.invoke(QueryExecutionDeadline.start(Duration.ofSeconds(5)), client -> null));

        assertSame(connectionFailure, actual);
    }

    private static MockMvc createMockMvc(TimeoutAtCallTransport transport) {
        PlatformManagementPublishedDatasetClient publishedClient =
                new PlatformManagementPublishedDatasetClient(BASE_URL, transport);
        PlatformManagementDatasetReadContractClient contractClient =
                new PlatformManagementDatasetReadContractClient(BASE_URL, transport);
        PublishedDatasetReadResolutionService publicationResolver =
                new PublishedDatasetReadResolutionService(publishedClient, contractClient);
        QueryExecutionService executionService = new QueryExecutionService(
                publicationResolver,
                mock(QueryDefinitionResolver.class),
                mock(PhysicalReaderRegistry.class),
                new QueryExecutionTimeoutProperties());
        return standaloneSetup(new QueryExecutionController(executionService)).build();
    }

    private static RequestBuilder executeRequest() {
        return post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                          "parameterValues": {},
                          "filterTemplateIds": [],
                          "sortTemplateIds": [],
                          "pageNumber": 1,
                          "pageSize": 10
                        }
                        """);
    }

    private static PublishedDatasetSnapshot snapshot() {
        String digest = "a".repeat(64);
        String schemaDigest = "b".repeat(64);
        PublishedDatasetSnapshot.Member member = new PublishedDatasetSnapshot.Member(
                "part-1", "orders", "TABLE", "mock://orders/part-1",
                "object-v1", schemaDigest, null, 3L, 128L);
        return new PublishedDatasetSnapshot(
                "orders", "dataset-version-7", "v7", "publication-7", "PUBLISH",
                7L, "manifest-7", digest, "1", 1L, "schema-v1",
                "orders-read", "v1", digest, 1,
                LocalDateTime.parse("2026-12-12T08:00:00"), List.of(member));
    }

    private static final class TimeoutAtCallTransport implements PublicationHttpTransport {

        private final PublishedDatasetSnapshot snapshot;
        private final int timeoutCall;
        private final AtomicInteger calls = new AtomicInteger();

        private TimeoutAtCallTransport(PublishedDatasetSnapshot snapshot, int timeoutCall) {
            this.snapshot = snapshot;
            this.timeoutCall = timeoutCall;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T execute(
                String baseUrl,
                Duration remaining,
                Function<RestClient, T> request
        ) {
            if (calls.incrementAndGet() == timeoutCall) {
                throw new ResourceAccessException(
                        "budget-bound HTTP request timed out",
                        new HttpTimeoutException("request timed out"));
            }
            // 首次调用模拟已固定的 Published Snapshot；指定的后续调用再注入传输超时。
            return (T) snapshot;
        }

        private int calls() {
            return calls.get();
        }
    }
}
