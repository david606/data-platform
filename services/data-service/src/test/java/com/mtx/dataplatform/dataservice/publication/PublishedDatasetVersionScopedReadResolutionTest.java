package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 显式 Dataset Version 读取解析测试。
 *
 * <p>验证三条边界：未指定版本时请求形态与语义不变；指定版本时只接受该版本；
 * 版本不存在、未发布或缺 Manifest 时明确失败，绝不回退到当前 Published Pointer 版本。</p>
 */
class PublishedDatasetVersionScopedReadResolutionTest {

    private static final String SCHEMA_DIGEST = "b".repeat(64);
    private static final String CONTRACT_DIGEST = "c".repeat(64);

    // ------------------------------------------------------------ client level

    @Test
    void shouldKeepDefaultRequestShapeWhenNoVersionIsRequested() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new PlatformManagementPublishedDatasetClient(builder.build());
        server.expect(requestTo("http://platform-management/internal/datasets/orders/published-version"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(snapshotJson("orders", "version-2", "publication-2"), APPLICATION_JSON));

        Optional<PublishedDatasetSnapshot> snapshot = client.findPublished("orders");

        server.verify();
        assertThat(snapshot).isPresent();
        assertThat(snapshot.orElseThrow().datasetVersionId()).isEqualTo("version-2");
    }

    @Test
    void shouldSendExplicitVersionAsQueryParameter() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new PlatformManagementPublishedDatasetClient(builder.build());
        server.expect(requestTo(
                        "http://platform-management/internal/datasets/orders/published-version"
                                + "?datasetVersionId=version-1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(snapshotJson("orders", "version-1", "publication-1"), APPLICATION_JSON));

        Optional<PublishedDatasetSnapshot> snapshot = client.findPublished("orders", "version-1", null);

        server.verify();
        assertThat(snapshot.orElseThrow().datasetVersionId()).isEqualTo("version-1");
    }

    @Test
    void shouldTreatMissingExplicitVersionAsAbsentSnapshot() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new PlatformManagementPublishedDatasetClient(builder.build());
        server.expect(requestTo(
                        "http://platform-management/internal/datasets/orders/published-version"
                                + "?datasetVersionId=version-missing"))
                .andRespond(withResourceNotFound());

        assertThat(client.findPublished("orders", "version-missing", null)).isEmpty();
        server.verify();
    }

    @Test
    void shouldPropagateConflictForUnpublishedExplicitVersion() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new PlatformManagementPublishedDatasetClient(builder.build());
        server.expect(requestTo(
                        "http://platform-management/internal/datasets/orders/published-version"
                                + "?datasetVersionId=version-unpublished"))
                .andRespond(withStatus(HttpStatus.CONFLICT)
                        .contentType(APPLICATION_JSON)
                        .body("""
                                {"code":"DATASET_VERSION_NOT_PUBLISHED","message":"not published"}
                                """));

        assertThatThrownBy(() -> client.findPublished("orders", "version-unpublished", null))
                .isInstanceOf(PlatformManagementPublishedDatasetClient.DatasetVersionRejectedException.class)
                .hasMessageContaining("DATASET_VERSION_NOT_PUBLISHED");
        server.verify();
    }

    @Test
    void shouldRejectResponseCarryingADifferentVersionThanRequested() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new PlatformManagementPublishedDatasetClient(builder.build());
        server.expect(requestTo(
                        "http://platform-management/internal/datasets/orders/published-version"
                                + "?datasetVersionId=version-1"))
                .andRespond(withSuccess(snapshotJson("orders", "version-2", "publication-2"), APPLICATION_JSON));

        assertThatThrownBy(() -> client.findPublished("orders", "version-1", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("different Dataset Version");
        server.verify();
    }

    // ----------------------------------------------------------- service level

    @Test
    void shouldResolveHistoricalVersionThroughItsOwnContractIdentity() {
        var contract = contract("orders", "v1", "schema-v1");
        var snapshot = snapshot("orders", "version-1", "publication-1", "manifest-1", "object-1",
                contract.identity());
        var deadline = QueryExecutionDeadline.start(Duration.ofSeconds(5), () -> 0L);
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders", "version-1", deadline)).thenReturn(Optional.of(snapshot));
        when(contractClient.resolveExact(contract.identity(), deadline)).thenReturn(contract);
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        ResolvedDatasetReadContext context = service.resolveContext("orders", "version-1", deadline);

        assertThat(context.snapshot().datasetVersionId()).isEqualTo("version-1");
        assertThat(context.contractIdentity()).isEqualTo(contract.identity());
        verify(publishedClient, never()).findPublished("orders");
        verify(publishedClient, never()).findPublished("orders", deadline);
    }

    @Test
    void shouldKeepDefaultPointerPathWhenVersionIsNotSpecified() {
        var contract = contract("orders", "v1", "schema-v1");
        var snapshot = snapshot("orders", "version-2", "publication-2", "manifest-2", "object-2",
                contract.identity());
        var deadline = QueryExecutionDeadline.start(Duration.ofSeconds(5), () -> 0L);
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders", deadline)).thenReturn(Optional.of(snapshot));
        when(contractClient.resolveExact(contract.identity(), deadline)).thenReturn(contract);
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        assertThat(service.resolveContext("orders", deadline).snapshot().datasetVersionId())
                .isEqualTo("version-2");
        verify(publishedClient, never()).findPublished(any(), any(), any());
    }

    @Test
    void shouldRejectUnknownHistoricalVersionWithoutFallingBackToCurrentVersion() {
        var deadline = QueryExecutionDeadline.start(Duration.ofSeconds(5), () -> 0L);
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders", "version-missing", deadline))
                .thenReturn(Optional.empty());
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        assertThatThrownBy(() -> service.resolveContext("orders", "version-missing", deadline))
                .isInstanceOfSatisfying(
                        PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException.class,
                        exception -> assertThat(exception.reason())
                                .isEqualTo(PublishedDatasetReadResolutionService
                                        .DatasetVersionRejectionReason.NOT_FOUND));
        verify(contractClient, never()).resolveExact(any());
        verify(contractClient, never()).resolveExact(any(), any());
    }

    @Test
    void shouldRejectUnpublishedHistoricalVersionWithoutFallingBackToCurrentVersion() {
        var deadline = QueryExecutionDeadline.start(Duration.ofSeconds(5), () -> 0L);
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders", "version-prepared", deadline))
                .thenThrow(new PlatformManagementPublishedDatasetClient.DatasetVersionRejectedException(
                        "orders", "version-prepared", "DATASET_VERSION_NOT_PUBLISHED", null));
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        assertThatThrownBy(() -> service.resolveContext("orders", "version-prepared", deadline))
                .isInstanceOfSatisfying(
                        PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException.class,
                        exception -> assertThat(exception.reason())
                                .isEqualTo(PublishedDatasetReadResolutionService
                                        .DatasetVersionRejectionReason.NOT_PUBLISHED));
        verify(contractClient, never()).resolveExact(any());
        verify(contractClient, never()).resolveExact(any(), any());
    }

    @Test
    void shouldReportManifestUnavailabilityDistinctly() {
        var deadline = QueryExecutionDeadline.start(Duration.ofSeconds(5), () -> 0L);
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders", "version-1", deadline))
                .thenThrow(new PlatformManagementPublishedDatasetClient.DatasetVersionRejectedException(
                        "orders", "version-1", "DATASET_VERSION_MANIFEST_INCONSISTENT", null));
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        assertThatThrownBy(() -> service.resolveContext("orders", "version-1", deadline))
                .isInstanceOfSatisfying(
                        PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException.class,
                        exception -> assertThat(exception.reason())
                                .isEqualTo(PublishedDatasetReadResolutionService
                                        .DatasetVersionRejectionReason.MANIFEST_UNAVAILABLE));
    }

    @Test
    void shouldRejectBlankExplicitVersionBeforeCallingPlatformManagement() {
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        assertThatThrownBy(() -> service.resolveVersion("orders", " "))
                .isInstanceOf(IllegalArgumentException.class);
        verify(publishedClient, never()).findPublished(any(), any(), any());
    }

    // ---------------------------------------------------------------- fixtures

    private static DatasetReadContract contract(String datasetId, String contractVersion, String schemaVersion) {
        var identity = new DatasetReadContractIdentity(
                datasetId, datasetId + "-read", contractVersion, schemaVersion, CONTRACT_DIGEST);
        List<FieldDefinition> fields = List.of(new FieldDefinition(
                "field.order-id", "orderId", FieldDefinition.LogicalType.STRING, false, null, null));
        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition("orders", fields,
                new PhysicalMapping("ods_order", SCHEMA_DIGEST, Map.of("field.order-id", "order_id")));
        QueryCapability capability = new QueryCapability("orders", Map.of(
                "field.order-id", new QueryCapability.FieldCapability(true, false, Set.of())));
        return new DatasetReadContract(identity, DatasetReadContract.Status.PUBLISHED,
                "JCS-SHA256/1", List.of(logicalObject), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion"));
    }

    private static PublishedDatasetSnapshot snapshot(
            String datasetId,
            String datasetVersionId,
            String publicationId,
            String manifestId,
            String objectKey,
            DatasetReadContractIdentity identity
    ) {
        return new PublishedDatasetSnapshot(
                datasetId, datasetVersionId, "v-" + datasetVersionId, publicationId, "PUBLISH", 1L,
                manifestId, "a".repeat(64), "manifest-v1", 1L,
                identity.schemaVersion(), identity.contractId(), identity.contractVersion(),
                identity.contractDigest(), 1,
                LocalDateTime.of(2026, 12, 23, 10, 0),
                List.of(new PublishedDatasetSnapshot.Member(
                        objectKey, "orders", "OBJECT", "doris://warehouse/orders", "sha256:object",
                        SCHEMA_DIGEST, null, 1L, 100L, "DORIS", "doris-profile")));
    }

    private static String snapshotJson(String datasetId, String datasetVersionId, String publicationId) {
        return """
                {
                  "datasetId":"%s",
                  "datasetVersionId":"%s",
                  "datasetVersion":"v1",
                  "publicationId":"%s",
                  "publicationType":"PUBLISH",
                  "pointerRevision":1,
                  "manifestId":"manifest-1",
                  "manifestDigest":"%s",
                  "manifestSchemaVersion":"1",
                  "claimGeneration":1,
                  "schemaVersion":"schema-v1",
                  "contractId":"orders-read",
                  "contractVersion":"v1",
                  "contractDigest":"%s",
                  "memberCount":1,
                  "publishedAt":"2026-12-23T10:00:00",
                  "members":[{
                    "objectKey":"object-1",
                    "logicalObjectId":"orders",
                    "objectKind":"OBJECT",
                    "physicalLocator":"doris://warehouse/orders",
                    "physicalObjectVersion":"sha256:object",
                    "schemaDigest":"%s",
                    "contentDigest":null,
                    "rowCount":1,
                    "byteSize":100
                  }]
                }
                """.formatted(
                datasetId, datasetVersionId, publicationId,
                "a".repeat(64), CONTRACT_DIGEST, SCHEMA_DIGEST);
    }
}
