package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.dataservice.publication.PublishedDatasetReadResolutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

/**
 * 查询执行入口的显式 Dataset Version 请求绑定与错误映射测试。
 *
 * <p>验证 {@code datasetVersionId} 作为请求对象字段被接受并透传，以及三种拒绝原因
 * 各自映射为可区分的错误码，都不静默回退到当前版本。</p>
 */
class QueryExecutionControllerVersionSelectionTest {

    private QueryExecutionService queryExecutionService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        queryExecutionService = mock(QueryExecutionService.class);
        mockMvc = standaloneSetup(new QueryExecutionController(queryExecutionService)).build();
    }

    @Test
    void shouldPassExplicitDatasetVersionIdFromRequestBody() throws Exception {
        when(queryExecutionService.execute(eq("orders"), eq("orders.search"), eq("v1"), any()))
                .thenReturn(new QueryExecutionService.QueryExecutionResult(
                        "orders.search", "v1", "orders", "dataset-version-3", "publication-3",
                        3L, 1, 20, java.util.List.of(java.util.Map.of("field.order-id", "A-100")), 1L));

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": [],
                                  "pageNumber": 1,
                                  "pageSize": 20,
                                  "datasetVersionId": "dataset-version-3"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetVersionId").value("dataset-version-3"))
                .andExpect(jsonPath("$.publicationId").value("publication-3"))
                .andExpect(jsonPath("$.pointerRevision").value(3));

        verify(queryExecutionService).execute(eq("orders"), eq("orders.search"), eq("v1"), any());
    }

    @Test
    void shouldKeepDefaultBehaviorWhenDatasetVersionIdIsAbsent() throws Exception {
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
                                  "sortTemplateIds": []
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetVersionId").value("dataset-version-7"))
                .andExpect(jsonPath("$.pointerRevision").value(7));
    }

    @Test
    void shouldReportUnknownDatasetVersionDistinctly() throws Exception {
        when(queryExecutionService.execute(eq("orders"), eq("orders.search"), eq("v1"), any()))
                .thenThrow(new PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException(
                        "orders", "dataset-version-missing",
                        PublishedDatasetReadResolutionService.DatasetVersionRejectionReason.NOT_FOUND));

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parameterValues":{},"filterTemplateIds":[],"sortTemplateIds":[],
                                 "datasetVersionId":"dataset-version-missing"}
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DATASET_VERSION_NOT_FOUND"));
    }

    @Test
    void shouldReportUnpublishedDatasetVersionDistinctly() throws Exception {
        when(queryExecutionService.execute(eq("orders"), eq("orders.search"), eq("v1"), any()))
                .thenThrow(new PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException(
                        "orders", "dataset-version-prepared",
                        PublishedDatasetReadResolutionService.DatasetVersionRejectionReason.NOT_PUBLISHED));

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parameterValues":{},"filterTemplateIds":[],"sortTemplateIds":[],
                                 "datasetVersionId":"dataset-version-prepared"}
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DATASET_VERSION_NOT_PUBLISHED"));
    }

    @Test
    void shouldReportMissingManifestDistinctly() throws Exception {
        when(queryExecutionService.execute(eq("orders"), eq("orders.search"), eq("v1"), any()))
                .thenThrow(new PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException(
                        "orders", "dataset-version-1",
                        PublishedDatasetReadResolutionService.DatasetVersionRejectionReason.MANIFEST_UNAVAILABLE));

        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parameterValues":{},"filterTemplateIds":[],"sortTemplateIds":[],
                                 "datasetVersionId":"dataset-version-1"}
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DATASET_VERSION_MANIFEST_UNAVAILABLE"));
    }

    @Test
    void shouldRejectBlankDatasetVersionIdAsInvalidRequest() throws Exception {
        mockMvc.perform(post("/internal/datasets/orders/queries/orders.search/versions/v1/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"parameterValues":{},"filterTemplateIds":[],"sortTemplateIds":[],
                                 "datasetVersionId":"  "}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATASET_VERSION_ID"));
    }
}
