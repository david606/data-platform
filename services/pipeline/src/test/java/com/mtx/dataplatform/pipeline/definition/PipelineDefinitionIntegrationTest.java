package com.mtx.dataplatform.pipeline.definition;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
@AutoConfigureMockMvc
class PipelineDefinitionIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired PipelineDefinitionRepository repository;

    @Test
    void shouldPersistExactSnapshotAndEnforceLifecycleWhileKeepingRetiredVersionReadable() throws Exception {
        String definition = mvc.perform(post("/internal/pipelines")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"orders pipeline\",\"description\":\"initial\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.pipelineId").exists())
                .andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(definition).get("pipelineId").asText();

        String snapshot = "{ \n  \"kind\" : \"orders\", \"steps\" : [1, 2] \n}";
        String request = mapper.writeValueAsString(java.util.Map.of("snapshot", snapshot));
        JsonNode created = mapper.readTree(mvc.perform(post("/internal/pipelines/" + id + "/versions")
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.pipelineVersion").value("v1"))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andReturn().getResponse().getContentAsString());

        assertThat(created.get("snapshot").asText()).isEqualTo(snapshot);
        assertThat(created.get("snapshotDigest").asText()).isEqualTo(sha256(snapshot));

        mvc.perform(post("/internal/pipelines/" + id + "/versions/v1/publish"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PUBLISHED"));
        mvc.perform(post("/internal/pipelines/" + id + "/versions/v1/retire"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RETIRED"));
        mvc.perform(get("/internal/pipelines/" + id + "/versions/v1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RETIRED"))
                .andExpect(jsonPath("$.snapshot").value(snapshot));
        mvc.perform(post("/internal/pipelines/" + id + "/versions/v1/publish"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_LIFECYCLE_TRANSITION"));
        mvc.perform(get("/internal/pipelines/" + id + "/versions/latest"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void shouldAllocateMonotonicVersionsUnderConcurrentCreation() throws Exception {
        var definition = repository.createDefinition("concurrent-" + UUID.randomUUID(), null);
        int count = 8;
        ExecutorService pool = Executors.newFixedThreadPool(count);
        try {
            CountDownLatch start = new CountDownLatch(1);
            var futures = new java.util.ArrayList<Future<PipelineDefinitionRepository.Version>>();
            for (int i = 0; i < count; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return repository.createVersion(definition.pipelineId(), "{\"n\":1}");
                }));
            }
            start.countDown();
            var versions = new java.util.TreeSet<Long>();
            for (Future<PipelineDefinitionRepository.Version> future : futures)
                versions.add(future.get(10, TimeUnit.SECONDS).versionNumber());
            assertThat(versions).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void shouldUpdateDefinitionMetadataWithoutChangingItsIdentity() throws Exception {
        String body = mvc.perform(post("/internal/pipelines")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"before\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(body).get("pipelineId").asText();
        mvc.perform(put("/internal/pipelines/" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"after\",\"description\":\"updated\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pipelineId").value(id))
                .andExpect(jsonPath("$.name").value("after"));
    }

    @Test
    void shouldRejectInvalidJsonSnapshot() throws Exception {
        String body = mvc.perform(post("/internal/pipelines")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"invalid-json\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(body).get("pipelineId").asText();
        mvc.perform(post("/internal/pipelines/" + id + "/versions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(java.util.Map.of("snapshot", "{invalid"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}