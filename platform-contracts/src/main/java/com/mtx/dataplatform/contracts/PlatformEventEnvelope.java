package com.mtx.dataplatform.contracts;

import java.time.Instant;

/**
 * Stable envelope for events exchanged across platform service boundaries.
 * Payload schemas are versioned independently from internal service models.
 */
public record PlatformEventEnvelope<T>(
        String eventId,
        String eventType,
        int schemaVersion,
        Instant occurredAt,
        String source,
        String correlationId,
        T payload) {
}
