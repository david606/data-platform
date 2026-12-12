package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.dataservice.publication.PublishedDatasetReadResolutionService;
import com.mtx.dataplatform.dataservice.publication.ResolvedDatasetReadContext;
import com.mtx.dataplatform.dataservice.queryexecution.reader.MockPhysicalReader;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionRegistryRepository;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

/**
 * Verifies the HTTP execution path against the persisted Query Definition registry.
 *
 * <p>The registry repository, lifecycle transition and exact-version resolver are real Spring
 * components backed by the isolated test MySQL database. Publication resolution and physical
 * storage remain explicit test doubles, so this test does not claim a Doris or cross-service
 * publication integration.</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class QueryExecutionRegistryHttpIntegrationTest {

    private static final String CONTRACT_DIGEST = "a".repeat(64);
    private static final String SCHEMA_DIGEST = "b".repeat(64);

    @Autowired
    private QueryDefinitionRegistryRepository registryRepository;

    @Autowired
    private QueryDefinitionResolver queryDefinitionResolver;

    @Test
    void shouldExecuteHttpQueryUsingTheExactPersistedPublishedDefinition() throws Exception {
        String datasetId = "dataset." + UUID.randomUUID();
        QueryDefinition definition = definition(datasetId);
        registryRepository.register(definition);
        registryRepository.transitionLifecycle(datasetId, definition.queryId(), definition.queryVersion(),
                QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED, 0);

        DatasetReadContractIdentity identity = definition.contractIdentity();
        List<FieldDefinition> fields = List.of(new FieldDefinition(
                "field.order-id", "orderId", FieldDefinition.LogicalType.STRING, false, null, null));
        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition("orders", fields,
                new PhysicalMapping("ods_order", SCHEMA_DIGEST, Map.of("field.order-id", "order_id")));
        QueryCapability capability = new QueryCapability("orders", Map.of(
                "field.order-id", new QueryCapability.FieldCapability(true, false, Set.of())));
        DatasetReadContract contract = new DatasetReadContract(identity, DatasetReadContract.Status.PUBLISHED,
                "JCS-SHA256/1", List.of(logicalObject), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion"));
        PublishedDatasetSnapshot.Member member = new PublishedDatasetSnapshot.Member(
                "part-1", "orders", "TABLE", "mock://orders/part-1",
                "object-v1", SCHEMA_DIGEST, null, 1L, 64L);
        PublishedDatasetSnapshot snapshot = new PublishedDatasetSnapshot(
                datasetId, "dataset-version-1", "v1", "publication-1", "PUBLISH",
                1L, "manifest-1", CONTRACT_DIGEST, "1", 1L, "schema-v1",
                "orders-read", "contract-v1", CONTRACT_DIGEST, 1,
                LocalDateTime.parse("2026-12-12T08:00:00"), List.of(member));
        ResolvedDatasetReadContext readContext = new ResolvedDatasetReadContext(snapshot, contract, identity);

        PublishedDatasetReadResolutionService publicationResolver =
                mock(PublishedDatasetReadResolutionService.class);
        when(publicationResolver.resolveContext(eq(datasetId), any(QueryExecutionDeadline.class)))
                .thenReturn(readContext);

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("order_id", "ORDER-DB-001");
        MockPhysicalReader reader = new MockPhysicalReader(Map.of(
                "mock://orders/part-1", List.of(row)));
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, queryDefinitionResolver, () -> reader);
        MockMvc mockMvc = standaloneSetup(new QueryExecutionController(service)).build();

        mockMvc.perform(post("/internal/datasets/{datasetId}/queries/orders.search/versions/v1/execute", datasetId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": [],
                                  "pageNumber": 1,
                                  "pageSize": 10
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queryId").value("orders.search"))
                .andExpect(jsonPath("$.queryVersion").value("v1"))
                .andExpect(jsonPath("$.datasetId").value(datasetId))
                .andExpect(jsonPath("$.datasetVersionId").value("dataset-version-1"))
                .andExpect(jsonPath("$.pointerRevision").value(1))
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0]['field.order-id']").value("ORDER-DB-001"))
                .andExpect(jsonPath("$.totalRows").value(1));
    }

    private static QueryDefinition definition(String datasetId) {
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                datasetId, "orders-read", "contract-v1", "schema-v1", CONTRACT_DIGEST);
        return new QueryDefinition(
                "orders.search", "v1", identity, "orders",
                List.of("field.order-id"), List.of(), List.of(), List.of(),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 0, 0));
    }
}
