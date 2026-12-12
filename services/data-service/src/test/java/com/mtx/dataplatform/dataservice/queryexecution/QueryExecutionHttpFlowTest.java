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
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionRegistryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

/**
 * Exercises the HTTP boundary through the real execution coordinator and synthetic reader.
 * Publication and Query Definition resolution remain isolated test doubles; no database is opened.
 */
class QueryExecutionHttpFlowTest {

    private static final String CONTRACT_DIGEST = "a".repeat(64);
    private static final String SCHEMA_DIGEST = "b".repeat(64);

    @Test
    void shouldExecuteGovernedHttpQueryThroughPlannerAndMockReader() throws Exception {
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                "orders", "orders-read", "v1", "schema-v1", CONTRACT_DIGEST);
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
                "object-v1", SCHEMA_DIGEST, null, 3L, 128L);
        PublishedDatasetSnapshot snapshot = new PublishedDatasetSnapshot(
                "orders", "dataset-version-7", "v7", "publication-7", "PUBLISH",
                7L, "manifest-7", CONTRACT_DIGEST, "1", 1L, "schema-v1",
                "orders-read", "v1", CONTRACT_DIGEST, 1,
                LocalDateTime.parse("2026-12-12T08:00:00"), List.of(member));
        ResolvedDatasetReadContext readContext = new ResolvedDatasetReadContext(snapshot, contract, identity);
        QueryDefinition definition = new QueryDefinition(
                "orders.search", "v1", identity, "orders", List.of("field.order-id"),
                List.of(), List.of(), List.of(), new QueryDefinition.PagePolicy(2, 10),
                new QueryDefinition.ExecutionLimits(10, 3000, 0, 0));

        PublishedDatasetReadResolutionService publicationResolver =
                mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class)))
                .thenReturn(readContext);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"),
                any(QueryExecutionDeadline.class))).thenReturn(definition);

        Map<String, Object> first = new LinkedHashMap<>();
        first.put("order_id", "A-100");
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("order_id", "A-101");
        Map<String, Object> third = new LinkedHashMap<>();
        third.put("order_id", "A-102");
        MockPhysicalReader reader = new MockPhysicalReader(Map.of(
                "mock://orders/part-1", List.of(first, second, third)));
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, () -> reader);
        MockMvc mockMvc = standaloneSetup(new QueryExecutionController(service)).build();

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": [],
                                  "pageNumber": 2,
                                  "pageSize": 2
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queryId").value("orders.search"))
                .andExpect(jsonPath("$.datasetVersionId").value("dataset-version-7"))
                .andExpect(jsonPath("$.pointerRevision").value(7))
                .andExpect(jsonPath("$.pageNumber").value(2))
                .andExpect(jsonPath("$.pageSize").value(2))
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0]['field.order-id']").value("A-102"))
                .andExpect(jsonPath("$.totalRows").value(3));

        // 通过真实 Service 的 Definition JDBC 超时归一化路径，验证 HTTP 边界返回 504。
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"),
                any(QueryExecutionDeadline.class)))
                .thenThrow(new QueryDefinitionRegistryRepository.QueryDefinitionLookupTimeoutException());

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": [],
                                  "pageNumber": 2,
                                  "pageSize": 2
                                }
                                """))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("QUERY_EXECUTION_TIMEOUT"));
    }
}
