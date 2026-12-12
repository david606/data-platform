package com.mtx.dataplatform.dataservice.publication;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;

/** Verifies exact Contract identity transport and independent semantic digest verification in Data Service. */
class PlatformManagementDatasetReadContractClientTest {

    private static final String DIGEST = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    @Test
    void shouldResolveExactContractAndVerifyItsSemanticDigest() throws Exception {
        DatasetReadContract contract = contract("orders", "orders-read", "v1", "schema-v1");
        DatasetReadContractIdentity identity = contract.identity();
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PlatformManagementDatasetReadContractClient client =
                new PlatformManagementDatasetReadContractClient(builder.build());

        server.expect(requestTo("http://platform-management/internal/datasets/orders/read-contract"
                        + "?contractId=orders-read&contractVersion=v1&schemaVersion=schema-v1"
                        + "&contractDigest=" + identity.contractDigest()))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(new ObjectMapper().writeValueAsString(contract), APPLICATION_JSON));

        DatasetReadContract resolved = client.resolveExact(identity);
        server.verify();
        assertThat(resolved).isEqualTo(contract);
    }

    @Test
    void shouldRejectResponseForAnotherExactIdentity() throws Exception {
        DatasetReadContract requested = contract("orders", "orders-read", "v1", "schema-v1");
        DatasetReadContract other = contract("orders", "orders-read", "v2", "schema-v2");
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PlatformManagementDatasetReadContractClient client =
                new PlatformManagementDatasetReadContractClient(builder.build());

        server.expect(requestTo("http://platform-management/internal/datasets/orders/read-contract"
                        + "?contractId=orders-read&contractVersion=v1&schemaVersion=schema-v1"
                        + "&contractDigest=" + requested.identity().contractDigest()))
                .andRespond(withSuccess(new ObjectMapper().writeValueAsString(other), APPLICATION_JSON));

        assertThatThrownBy(() -> client.resolveExact(requested.identity()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("different Dataset Read Contract identity");
        server.verify();
    }


    @Test
    void shouldKeepExactContractNotFoundDistinctFromDatasetNotPublished() {
        DatasetReadContract contract = contract("orders", "orders-read", "v1", "schema-v1");
        DatasetReadContractIdentity identity = contract.identity();
        RestClient.Builder builder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        PlatformManagementDatasetReadContractClient client =
                new PlatformManagementDatasetReadContractClient(builder.build());

        server.expect(requestTo("http://platform-management/internal/datasets/orders/read-contract"
                        + "?contractId=orders-read&contractVersion=v1&schemaVersion=schema-v1"
                        + "&contractDigest=" + identity.contractDigest()))
                .andRespond(withResourceNotFound());

        assertThatThrownBy(() -> client.resolveExact(identity))
                .isInstanceOf(PlatformManagementDatasetReadContractClient.DatasetReadContractNotFoundException.class);
        server.verify();
    }

    private DatasetReadContract contract(
            String datasetId, String contractId, String contractVersion, String schemaVersion
    ) {
        var field = new FieldDefinition("field.order-id", "orderId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        var object = new LogicalObjectDefinition("orders", List.of(field),
                new PhysicalMapping("ods_order", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                        Map.of("field.order-id", "order_id")));
        var capability = new QueryCapability("orders", Map.of("field.order-id",
                new QueryCapability.FieldCapability(true, false, Set.of(QueryCapability.FilterOperator.EQUALS))));
        var compatibility = new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion in V1");
        var placeholder = new DatasetReadContractIdentity(datasetId, contractId, contractVersion, schemaVersion, DIGEST);
        DatasetReadContract draft = new DatasetReadContract(placeholder, DatasetReadContract.Status.PUBLISHED,
                DatasetReadContractDigestCalculator.PROFILE, List.of(object), List.of(capability), compatibility);
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        return new DatasetReadContract(
                new DatasetReadContractIdentity(datasetId, contractId, contractVersion, schemaVersion, digest),
                DatasetReadContract.Status.PUBLISHED, draft.digestProfile(), draft.logicalObjects(),
                draft.queryCapabilities(), draft.compatibility()
        );
    }
}
