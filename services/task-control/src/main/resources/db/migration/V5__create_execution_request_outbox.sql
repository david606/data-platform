CREATE TABLE task_execution_context_snapshot (
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pipeline_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pipeline_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    input_refs_json JSON NOT NULL,
    resource_refs_json JSON NOT NULL,
    correlation_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (task_id),
    CONSTRAINT fk_execution_context_task FOREIGN KEY (task_id)
        REFERENCES task_instance (task_id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE task_execution_request_outbox (
    outbox_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    topic VARCHAR(249) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fencing_token BIGINT UNSIGNED NOT NULL,
    correlation_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kafka_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_payload LONGTEXT NOT NULL,
    delivery_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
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
    UNIQUE KEY uq_task_execution_request_event (event_id),
    UNIQUE KEY uq_task_execution_request_attempt (task_id, attempt_id),
    KEY idx_task_execution_request_claim (delivery_status, next_attempt_at, lease_until, outbox_id),
    CONSTRAINT fk_execution_request_outbox_task FOREIGN KEY (task_id)
        REFERENCES task_instance (task_id) ON DELETE RESTRICT,
    CONSTRAINT chk_task_execution_request_delivery CHECK (delivery_status IN ('PENDING', 'IN_FLIGHT', 'PUBLISHED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
