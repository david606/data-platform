package com.mtx.dataplatform.ingestion.event;

import java.time.Instant;

/** Stable acknowledgement returned after the raw record and its publication intent commit together. */
public record IngestionReceipt(
        String ingestionId,
        String eventId,
        String sourceId,
        String sourceInstanceId,
        String sourceEventId,
        String businessEventType,
        Instant receivedAt,
        boolean duplicate) {
}
