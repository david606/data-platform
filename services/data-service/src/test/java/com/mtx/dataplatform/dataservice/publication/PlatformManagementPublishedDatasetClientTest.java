package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import org.springframework.http.HttpMethod;

/** Data Service 只通过 Platform Management 内部接口解析 Published Pointer 的 HTTP 客户端测试。 */
class PlatformManagementPublishedDatasetClientTest {

    @Test
    void shouldResolveFixedPublishedDatasetSnapshot() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PlatformManagementPublishedDatasetClient client =
                new PlatformManagementPublishedDatasetClient(builder.build());
        server.expect(requestTo("http://platform-management/internal/datasets/orders/published-version"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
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
                          "contractDigest":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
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
                        """, APPLICATION_JSON));
        Optional<PublishedDatasetSnapshot> snapshot = client.findPublished("orders");
        server.verify();

        assertThat(snapshot).isPresent();
        assertThat(snapshot.orElseThrow().datasetVersionId()).isEqualTo("version-1");
        assertThat(snapshot.orElseThrow().pointerRevision()).isEqualTo(1L);
        assertThat(snapshot.orElseThrow().contractId()).isEqualTo("orders-read");
        assertThat(snapshot.orElseThrow().contractDigest()).isEqualTo("cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc");
        assertThat(snapshot.orElseThrow().members()).hasSize(1);
    }

    @Test
    void shouldTreatOnlyNotFoundAsDatasetNotPublished() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PlatformManagementPublishedDatasetClient client =
                new PlatformManagementPublishedDatasetClient(builder.build());
        server.expect(requestTo("http://platform-management/internal/datasets/orders/published-version"))
                .andRespond(withResourceNotFound());
        assertThat(client.findPublished("orders")).isEmpty();
        server.verify();
    }

    @Test
    void shouldRejectMismatchedDatasetIdentityInResponse() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PlatformManagementPublishedDatasetClient client =
                new PlatformManagementPublishedDatasetClient(builder.build());
        server.expect(requestTo("http://platform-management/internal/datasets/orders/published-version"))
                .andRespond(withSuccess("""
                        {
                          "datasetId":"other",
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
                          "contractDigest":"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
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
                        """, APPLICATION_JSON));
        assertThatThrownBy(() -> client.findPublished("orders"))
                .isInstanceOf(IllegalStateException.class);
        server.verify();
    }
}
