-- Publication COMMITTED 与下游任务触发共用同一控制库事务。
-- 仅美团 441 ODS 写入本表；其它数据集不得插入。
CREATE TABLE dataset_publication_event_outbox (
    outbox_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    publication_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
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
    UNIQUE KEY uq_publication_event_outbox_event (event_id),
    UNIQUE KEY uq_publication_event_outbox_publication (publication_id),
    KEY idx_publication_event_outbox_claim (delivery_status, next_attempt_at, lease_until, outbox_id),
    CONSTRAINT fk_publication_event_outbox_publication
        FOREIGN KEY (publication_id) REFERENCES dataset_publication (publication_id) ON DELETE RESTRICT,
    CONSTRAINT chk_publication_event_outbox_status
        CHECK (delivery_status IN ('PENDING', 'IN_FLIGHT', 'PUBLISHED', 'QUARANTINED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
