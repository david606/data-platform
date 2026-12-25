package com.mtx.dataplatform.ingestion.event;

/** 当同一提供方用同一幂等身份提交了不同内容时抛出。 */
public class IngestionConflictException extends RuntimeException {
    public IngestionConflictException() {
        super("INGESTION_IDEMPOTENCY_CONFLICT");
    }
}
