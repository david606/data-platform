package com.mtx.dataplatform.ingestion.event;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Verifies the internal raw-evidence HTTP contract, including exact bytes and digest metadata. */
@ActiveProfiles("test")
@SpringBootTest(properties = "ingestion.outbox.publisher.enabled=false")
@AutoConfigureMockMvc
class IngestionEventControllerIntegrationTest {
    @Autowired private MockMvc mockMvc;
    @Autowired private IngestionEventService service;
    @Autowired private JdbcTemplate jdbc;

    private String sourceId;

    @AfterEach
    void cleanFixtures() {
        if (sourceId == null) return;
        List<String> eventIds = jdbc.query(
                "SELECT event_id FROM ingestion_record WHERE source_id = ?",
                (rs, rowNum) -> rs.getString(1), sourceId);
        for (String eventId : eventIds) {
            jdbc.update("DELETE FROM ingestion_event_outbox WHERE event_id = ?", eventId);
            jdbc.update("DELETE FROM ingestion_record WHERE event_id = ?", eventId);
        }
    }

    @Test
    void rawPayloadEndpointReturnsOriginalBytesContentTypeAndSha256() throws Exception {
        sourceId = "http-it-" + UUID.randomUUID().toString().replace("-", "");
        byte[] original = "{\"orderId\":\"http-raw-1\",\"amount\":12.50}".getBytes(StandardCharsets.UTF_8);
        IngestionReceipt receipt = service.ingest(sourceId, "http-store-001", "http-event-1",
                BusinessEventType.ORDER, Instant.parse("2026-12-17T00:00:00Z"),
                "application/json; charset=utf-8", "corr-" + sourceId, original);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original));

        mockMvc.perform(get("/internal/ingestion/records/{id}/raw-payload", receipt.ingestionId()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/json"))
                .andExpect(header().string("X-Payload-SHA256", digest))
                .andExpect(content().bytes(original));
    }

    @Test
    void rawPayloadEndpointReturnsNotFoundForUnknownRecord() throws Exception {
        mockMvc.perform(get("/internal/ingestion/records/{id}/raw-payload", UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }
}
