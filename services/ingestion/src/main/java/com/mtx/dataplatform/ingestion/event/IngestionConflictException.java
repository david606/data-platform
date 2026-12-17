package com.mtx.dataplatform.ingestion.event;

/** Raised when a provider reuses an idempotency identity for different content. */
public class IngestionConflictException extends RuntimeException {
    public IngestionConflictException() {
        super("INGESTION_IDEMPOTENCY_CONFLICT");
    }
}
