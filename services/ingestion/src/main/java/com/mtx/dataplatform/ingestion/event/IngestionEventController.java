package com.mtx.dataplatform.ingestion.event;

import com.mtx.dataplatform.ingestion.internalauth.InternalAccessAuditor;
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
 *
 * <p>原始报文读取的身份认证与授权由 {@code RawPayloadAuthenticationFilter} 在进入本类之前完成；
 * 本类只负责资源存在性判定与审计记录。到达此处时调用方必然已通过认证与授权。</p>
 */
@RestController
@RequestMapping("/internal/ingestion")
public class IngestionEventController {

    /** 已通过认证的调用方服务标识，由过滤器链路保证存在。 */
    static final String SERVICE_ID_HEADER = "X-Service-Id";

    private final IngestionEventService service;
    private final InternalAccessAuditor auditor;

    public IngestionEventController(IngestionEventService service, InternalAccessAuditor auditor) {
        this.service = service;
        this.auditor = auditor;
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
    public ResponseEntity<byte[]> resolveRawPayload(
            @PathVariable String ingestionRecordId,
            @RequestHeader(value = SERVICE_ID_HEADER, required = false) String serviceId) {
        IngestionEventService.RawPayload raw = service.loadRawPayload(ingestionRecordId);
        if (raw == null) {
            // 已认证且已授权，但资源不存在：与「无权限」在响应上一致，但审计可区分。
            auditor.rawPayloadAccess(serviceId, ingestionRecordId, InternalAccessAuditor.Outcome.NOT_FOUND,
                    InternalAccessAuditor.Reason.RESOURCE_NOT_FOUND, "GET",
                    "/internal/ingestion/records/" + ingestionRecordId + "/raw-payload");
            return ResponseEntity.notFound().build();
        }
        auditor.rawPayloadAccess(serviceId, ingestionRecordId, InternalAccessAuditor.Outcome.ALLOWED,
                InternalAccessAuditor.Reason.VERIFIED, "GET",
                "/internal/ingestion/records/" + ingestionRecordId + "/raw-payload");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, raw.contentType())
                .header("X-Payload-SHA256", raw.sha256())
                .body(raw.bytes());
    }
}
