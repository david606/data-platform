package com.mtx.dataplatform.platformmanagement.publication;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DatasetPublicationControllerTest {

    private DatasetPublicationService publicationService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        publicationService = mock(DatasetPublicationService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new DatasetPublicationController(publicationService)
        ).build();
    }

    @Test
    void shouldPublishAndReturnCommittedVersionAndPointerRevision() throws Exception {
        when(publicationService.publish("publication-1")).thenReturn(
                new DatasetPublicationService.PublishResult(
                        "publication-1", "dataset-1", "version-2", 7,
                        LocalDateTime.parse("2026-12-09T10:00:00")
                )
        );

        mockMvc.perform(post("/internal/publications/publication-1/publish"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.publicationId").value("publication-1"))
                .andExpect(jsonPath("$.datasetId").value("dataset-1"))
                .andExpect(jsonPath("$.datasetVersionId").value("version-2"))
                .andExpect(jsonPath("$.pointerRevision").value(7));

        verify(publicationService).publish("publication-1");
    }

    @Test
    void shouldReturnNotFoundForUnknownPublication() throws Exception {
        when(publicationService.publish("missing"))
                .thenThrow(new IllegalArgumentException("Publication not found"));

        mockMvc.perform(post("/internal/publications/missing/publish"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVALID_PUBLICATION"));
    }

    @Test
    void shouldReturnConflictWhenPointerRevisionChanged() throws Exception {
        when(publicationService.publish("publication-2"))
                .thenThrow(new DatasetPublicationService.PointerRevisionConflictException("publication-2"));

        mockMvc.perform(post("/internal/publications/publication-2/publish"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POINTER_REVISION_CONFLICT"));
    }
}
