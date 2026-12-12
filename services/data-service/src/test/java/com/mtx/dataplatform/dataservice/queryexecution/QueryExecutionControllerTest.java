package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.dataservice.publication.PublishedDatasetReadResolutionService;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class QueryExecutionControllerTest {

    private QueryExecutionService queryExecutionService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        queryExecutionService = mock(QueryExecutionService.class);
        mockMvc = standaloneSetup(new QueryExecutionController(queryExecutionService)).build();
    }

    @Test
    void shouldExposeGovernedQueryExecutionResult() throws Exception {
        when(queryExecutionService.execute(eq("orders"), eq("orders.search"), eq("v1"), any()))
                .thenReturn(new QueryExecutionService.QueryExecutionResult(
                        "orders.search", "v1", "orders", "dataset-version-7", "publication-7",
                        7L, 1, 20, java.util.List.of(java.util.Map.of("field.order-id", "A-100")), 1L));

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": [],
                                  "pageNumber": 1,
                                  "pageSize": 20
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetVersionId").value("dataset-version-7"))
                .andExpect(jsonPath("$.pointerRevision").value(7))
                .andExpect(jsonPath("$.rows[0]['field.order-id']").value("A-100"))
                .andExpect(jsonPath("$.totalRows").value(1));

        verify(queryExecutionService).execute(eq("orders"), eq("orders.search"), eq("v1"), any());
    }

    @Test
    void shouldReturnTypedClientErrorForInvalidQueryParameters() throws Exception {
        when(queryExecutionService.execute(eq("orders"), eq("orders.search"), eq("v1"), any()))
                .thenThrow(new QueryRequestValidator.QueryRequestValidationException(
                        "UNKNOWN_PARAMETER", "Unknown query parameter: injected"));

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {"injected": "value"},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": []
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_PARAMETER"));
    }

    @Test
    void shouldReturnConflictWhenQueryDefinitionUsesAnotherPublishedContract() throws Exception {
        when(queryExecutionService.execute(eq("orders"), eq("orders.search"), eq("v1"), any()))
                .thenThrow(new QueryExecutionService.QueryDefinitionBindingException(
                        "Query Definition is not bound to the exact published read contract"));

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": []
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PUBLISHED_CONTRACT_BINDING_CONFLICT"));
    }

    @Test
    void shouldReturnGatewayTimeoutWhenQueryExecutionBudgetExpires() throws Exception {
        when(queryExecutionService.execute(eq("orders"), eq("orders.search"), eq("v1"), any()))
                .thenThrow(new QueryExecutionService.QueryExecutionTimeoutException());

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": []
                                }
                                """))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("QUERY_EXECUTION_TIMEOUT"));
    }

    @Test
    void shouldReturnServiceUnavailableWhenNoReaderIsConfigured() throws Exception {
        when(queryExecutionService.execute(eq("orders"), eq("orders.search"), eq("v1"), any()))
                .thenThrow(new QueryExecutionService.PhysicalReaderUnavailableException());

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": []
                                }
                                """))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PHYSICAL_READER_UNAVAILABLE"));
    }
}
