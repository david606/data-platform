CREATE TABLE ingestion_record (
    ingestion_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    business_event_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_event_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    received_at DATETIME(6) NOT NULL,
    content_type VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    raw_payload LONGBLOB NOT NULL,
    payload_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    correlation_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    record_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (ingestion_id),
    UNIQUE KEY uq_ingestion_record_event (event_id),
    UNIQUE KEY uq_ingestion_record_idempotency (source_id, business_event_type, source_event_id),
    KEY idx_ingestion_record_received (received_at, ingestion_id),
    CONSTRAINT chk_ingestion_business_event_type
        CHECK (business_event_type IN ('ORDER', 'PAYMENT', 'REFUND')),
    CONSTRAINT chk_ingestion_record_status CHECK (record_status IN ('ACCEPTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE ingestion_event_outbox (
    outbox_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    topic VARCHAR(249) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kafka_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    correlation_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_payload LONGTEXT NOT NULL,
    delivery_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    claim_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_until DATETIME(6) NULL,
    attempt_count INT UNSIGNED NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    published_at DATETIME(6) NULL,
    broker_partition INT NULL,
    broker_offset BIGINT NULL,
    last_error_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (outbox_id),
    UNIQUE KEY uq_ingestion_outbox_event (event_id),
    KEY idx_ingestion_outbox_claim (delivery_status, next_attempt_at, lease_until, outbox_id),
    CONSTRAINT fk_ingestion_outbox_record FOREIGN KEY (event_id)
        REFERENCES ingestion_record (event_id) ON DELETE RESTRICT,
    CONSTRAINT chk_ingestion_outbox_status
        CHECK (delivery_status IN ('PENDING', 'IN_FLIGHT', 'PUBLISHED', 'QUARANTINED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
