package com.mtx.dataplatform.contracts;

import java.time.Instant;

/**
 * Stable envelope for events exchanged across platform service boundaries.
 * Payload schemas are versioned independently from internal service models.
 *
 * <p>{@code createdAt} is the time the event is persisted with its producer's
 * Outbox record; it is not the Kafka broker append or publish-confirmation time.
 * {@code producer} identifies the platform service, while external source
 * systems belong in the event payload.</p>
 */
public record PlatformEventEnvelope<T>(
        String eventId,
        String eventType,
        int schemaVersion,
        Instant occurredAt,
        Instant createdAt,
        String producer,
        String subject,
        String correlationId,
        String causationId,
        T payload) {
}
