package com.mtx.dataplatform.ingestion.event;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * Internal-only intake API. Provider-facing authentication and gateway exposure are intentionally
 * not implied by this endpoint; external callbacks must be routed through an authenticated edge.
 */
@RestController
@RequestMapping("/internal/ingestion")
public class IngestionEventController {
    private final IngestionEventService service;

    public IngestionEventController(IngestionEventService service) {
        this.service = service;
    }

    @PostMapping(path = "/events/{eventType}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<IngestionReceipt> receive(
            @PathVariable String eventType,
            @RequestHeader("X-Source-Id") String sourceId,
            @RequestHeader("X-Source-Event-Id") String sourceEventId,
            @RequestHeader("X-Occurred-At") String occurredAt,
            @RequestHeader(value = "X-Correlation-Id", required = false) String correlationId,
            @RequestHeader("Content-Type") String contentType,
            @RequestBody byte[] rawPayload) {
        final Instant timestamp;
        try {
            timestamp = Instant.parse(occurredAt);
        } catch (DateTimeParseException | NullPointerException exception) {
            throw new IllegalArgumentException("OCCURRED_AT_INVALID");
        }
        BusinessEventType type = BusinessEventType.fromPath(eventType);
        IngestionReceipt receipt = service.ingest(sourceId, sourceEventId, type,
                timestamp, contentType, correlationId, rawPayload);
        return ResponseEntity.status(receipt.duplicate() ? HttpStatus.OK : HttpStatus.ACCEPTED).body(receipt);
    }
}
