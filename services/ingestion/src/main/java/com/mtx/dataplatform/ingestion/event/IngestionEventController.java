package com.mtx.dataplatform.ingestion.event;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * Internal intake and raw-evidence resolution API. Provider-facing authentication and Gateway
 * exposure are separate security boundaries and are not implied by these internal endpoints.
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
            @RequestHeader("X-Source-Instance-Id") String sourceInstanceId,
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
        IngestionReceipt receipt = service.ingest(sourceId, sourceInstanceId, sourceEventId, type,
                timestamp, contentType, correlationId, rawPayload);
        return ResponseEntity.status(receipt.duplicate() ? HttpStatus.OK : HttpStatus.ACCEPTED).body(receipt);
    }

    @GetMapping(path = "/records/{ingestionRecordId}/raw-payload")
    public ResponseEntity<byte[]> resolveRawPayload(@PathVariable String ingestionRecordId) {
        IngestionEventService.RawPayload raw = service.loadRawPayload(ingestionRecordId);
        if (raw == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, raw.contentType())
                .header("X-Payload-SHA256", raw.sha256())
                .body(raw.bytes());
    }
}
