package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PublishedDatasetReadResolutionServiceTest {

    private static final String MANIFEST_DIGEST = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String SCHEMA_DIGEST = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String PLACEHOLDER_DIGEST = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";

    @Test
    void shouldBindPublishedSnapshotToItsExactContractAndManifestSchema() {
        var contract = contract("orders", "orders-read", "v1", "schema-v1", SCHEMA_DIGEST);
        var snapshot = snapshot("orders", "orders-read", "v1", "schema-v1",
                contract.identity().contractDigest(), "orders");
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders")).thenReturn(Optional.of(snapshot));
        when(contractClient.resolveExact(contract.identity())).thenReturn(contract);

        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);
        ResolvedDatasetReadContext context = service.resolveContext("orders");

        assertThat(context.snapshot()).isSameAs(snapshot);
        assertThat(context.contract()).isSameAs(contract);
        assertThat(context.contractIdentity()).isEqualTo(contract.identity());
        verify(contractClient).resolveExact(contract.identity());
    }

    @Test
    void shouldValidateEveryManifestMemberWhenLogicalObjectHasMultiplePhysicalMembers() {
        var contract = contract("orders", "orders-read", "v1", "schema-v1", SCHEMA_DIGEST);
        var snapshot = snapshotWithMembers(contract.identity().contractDigest(), List.of(
                member("part-1", SCHEMA_DIGEST),
                member("part-2", SCHEMA_DIGEST)
        ));
        var service = service(snapshot, contract);

        assertThat(service.resolveContext("orders").snapshot().members()).hasSize(2);
    }

    @Test
    void shouldFailClosedWhenAnyManifestMemberHasDifferentSchemaDigest() {
        var contract = contract("orders", "orders-read", "v1", "schema-v1", SCHEMA_DIGEST);
        var snapshot = snapshotWithMembers(contract.identity().contractDigest(), List.of(
                member("part-1", SCHEMA_DIGEST),
                member("part-2", "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd")
        ));
        var service = service(snapshot, contract);

        assertThatThrownBy(() -> service.resolveContext("orders"))
                .isInstanceOf(PublishedDatasetReadResolutionService.ContractBindingException.class)
                .hasMessageContaining("schema digest");
    }

    @Test
    void shouldNotResolveContractWhenDatasetIsNotPublished() {
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders")).thenReturn(Optional.empty());

        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);
        assertThatThrownBy(() -> service.resolveContext("orders"))
                .isInstanceOf(PublishedDatasetReadResolutionService.DatasetNotPublishedException.class);
        verify(contractClient, never()).resolveExact(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void shouldFailClosedWhenResolvedContractIdentityDiffersFromSnapshot() {
        var requestedContract = contract("orders", "orders-read", "v1", "schema-v1", SCHEMA_DIGEST);
        var differentContract = contract("orders", "orders-read", "v2", "schema-v2", SCHEMA_DIGEST);
        var snapshot = snapshot("orders", "orders-read", "v1", "schema-v1",
                requestedContract.identity().contractDigest(), "orders");
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders")).thenReturn(Optional.of(snapshot));
        when(contractClient.resolveExact(requestedContract.identity())).thenReturn(differentContract);
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        assertThatThrownBy(() -> service.resolveContext("orders"))
                .isInstanceOf(PublishedDatasetReadResolutionService.ContractBindingException.class)
                .hasMessageContaining("identity");
    }

    @Test
    void shouldFailClosedWhenManifestLogicalObjectsDoNotExactlyMatchContract() {
        var contract = contract("orders", "orders-read", "v1", "schema-v1", SCHEMA_DIGEST);
        var snapshot = snapshot("orders", "orders-read", "v1", "schema-v1",
                contract.identity().contractDigest(), "unexpected");
        var service = service(snapshot, contract);

        assertThatThrownBy(() -> service.resolveContext("orders"))
                .isInstanceOf(PublishedDatasetReadResolutionService.ContractBindingException.class)
                .hasMessageContaining("logical objects");
    }

    @Test
    void shouldFailClosedWhenManifestSchemaDigestDiffersFromContractMapping() {
        var contract = contract("orders", "orders-read", "v1", "schema-v1",
                "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd");
        var snapshot = snapshot("orders", "orders-read", "v1", "schema-v1",
                contract.identity().contractDigest(), "orders");
        var service = service(snapshot, contract);

        assertThatThrownBy(() -> service.resolveContext("orders"))
                .isInstanceOf(PublishedDatasetReadResolutionService.ContractBindingException.class)
                .hasMessageContaining("schema digest");
    }

    @Test
    void shouldPreserveTransientMetadataClientFailure() {
        var contract = contract("orders", "orders-read", "v1", "schema-v1", SCHEMA_DIGEST);
        var snapshot = snapshot("orders", "orders-read", "v1", "schema-v1",
                contract.identity().contractDigest(), "orders");
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders")).thenReturn(Optional.of(snapshot));
        when(contractClient.resolveExact(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new ResourceAccessException("metadata unavailable"));
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        assertThatThrownBy(() -> service.resolveContext("orders"))
                .isInstanceOf(ResourceAccessException.class)
                .hasMessageContaining("metadata unavailable");
    }

    /** 两次 HTTP 必须收到调用方传入的同一个 Deadline，不能在 Contract 请求前另起预算。 */
    @Test
    void shouldPassTheSameDeadlineFromSnapshotRequestToContractRequest() {
        var contract = contract("orders", "orders-read", "v1", "schema-v1", SCHEMA_DIGEST);
        var snapshot = snapshot("orders", "orders-read", "v1", "schema-v1",
                contract.identity().contractDigest(), "orders");
        var deadline = QueryExecutionDeadline.start(Duration.ofSeconds(2), () -> 0L);
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders", deadline)).thenReturn(Optional.of(snapshot));
        when(contractClient.resolveExact(contract.identity(), deadline)).thenReturn(contract);
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        assertThat(service.resolveContext("orders", deadline).contract()).isSameAs(contract);

        var order = inOrder(publishedClient, contractClient);
        order.verify(publishedClient).findPublished("orders", deadline);
        order.verify(contractClient).resolveExact(contract.identity(), deadline);
        verify(publishedClient, never()).findPublished("orders");
        verify(contractClient, never()).resolveExact(contract.identity());
    }

    @Test
    void shouldNotResolveContractWhenDeadlineFindsDatasetUnpublished() {
        var deadline = QueryExecutionDeadline.start(Duration.ofSeconds(2), () -> 0L);
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders", deadline)).thenReturn(Optional.empty());
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        assertThatThrownBy(() -> service.resolveContext("orders", deadline))
                .isInstanceOf(PublishedDatasetReadResolutionService.DatasetNotPublishedException.class);
        verify(contractClient, never()).resolveExact(org.mockito.ArgumentMatchers.any());
        verify(contractClient, never()).resolveExact(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void shouldNotResolveContractWhenSnapshotRequestExceedsDeadline() {
        var deadline = QueryExecutionDeadline.start(Duration.ofSeconds(2), () -> 0L);
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders", deadline))
                .thenThrow(new QueryExecutionService.QueryExecutionTimeoutException());
        var service = new PublishedDatasetReadResolutionService(publishedClient, contractClient);

        assertThatThrownBy(() -> service.resolveContext("orders", deadline))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class);
        verify(contractClient, never()).resolveExact(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    private PublishedDatasetReadResolutionService service(
            PublishedDatasetSnapshot snapshot, DatasetReadContract contract
    ) {
        var publishedClient = mock(PlatformManagementPublishedDatasetClient.class);
        var contractClient = mock(PlatformManagementDatasetReadContractClient.class);
        when(publishedClient.findPublished("orders")).thenReturn(Optional.of(snapshot));
        when(contractClient.resolveExact(contract.identity())).thenReturn(contract);
        return new PublishedDatasetReadResolutionService(publishedClient, contractClient);
    }

    private PublishedDatasetSnapshot snapshotWithMembers(String digest, List<PublishedDatasetSnapshot.Member> members) {
        return new PublishedDatasetSnapshot("orders", "version-1", "v1", "publication-1", "PUBLISH",
                1L, "manifest-1", MANIFEST_DIGEST, "1", 1L, "schema-v1", "orders-read", "v1",
                digest, members.size(), LocalDateTime.parse("2026-12-11T10:00:00"), members);
    }

    private PublishedDatasetSnapshot.Member member(String objectKey, String schemaDigest) {
        return new PublishedDatasetSnapshot.Member(objectKey, "orders", "TABLE",
                "doris://warehouse/orders_" + objectKey, "object-v1", schemaDigest, null, 10L, 100L);
    }

    private PublishedDatasetSnapshot snapshot(
            String datasetId, String contractId, String contractVersion, String schemaVersion,
            String digest, String logicalObjectId
    ) {
        return new PublishedDatasetSnapshot(datasetId, "version-1", "v1", "publication-1", "PUBLISH",
                1L, "manifest-1", MANIFEST_DIGEST, "1", 1L, schemaVersion, contractId, contractVersion,
                digest, 1, LocalDateTime.parse("2026-12-11T10:00:00"),
                List.of(new PublishedDatasetSnapshot.Member("part-1", logicalObjectId, "TABLE",
                        "doris://warehouse/orders_v1", "object-v1", SCHEMA_DIGEST, null, 10L, 100L)));
    }

    private DatasetReadContract contract(
            String datasetId, String contractId, String contractVersion, String schemaVersion, String schemaDigest
    ) {
        var field = new FieldDefinition("field.order-id", "orderId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        var object = new LogicalObjectDefinition("orders", List.of(field),
                new PhysicalMapping("ods_order", schemaDigest, Map.of("field.order-id", "order_id")));
        var capability = new QueryCapability("orders", Map.of("field.order-id",
                new QueryCapability.FieldCapability(true, false, Set.of(QueryCapability.FilterOperator.EQUALS))));
        var compatibility = new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion in V1");
        var placeholder = new DatasetReadContractIdentity(datasetId, contractId, contractVersion,
                schemaVersion, PLACEHOLDER_DIGEST);
        DatasetReadContract draft = new DatasetReadContract(placeholder, DatasetReadContract.Status.PUBLISHED,
                DatasetReadContractDigestCalculator.PROFILE, List.of(object), List.of(capability), compatibility);
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        return new DatasetReadContract(new DatasetReadContractIdentity(datasetId, contractId, contractVersion,
                schemaVersion, digest), DatasetReadContract.Status.PUBLISHED, draft.digestProfile(),
                draft.logicalObjects(), draft.queryCapabilities(), draft.compatibility());
    }
}
