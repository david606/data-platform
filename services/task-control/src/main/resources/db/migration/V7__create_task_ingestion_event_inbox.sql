CREATE TABLE task_ingestion_event_inbox (
    event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    message_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ingestion_record_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_instance_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_event_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    raw_payload_ref VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    disposition VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    received_at DATETIME(6) NOT NULL,
    processed_at DATETIME(6) NULL,
    PRIMARY KEY (event_id),
    UNIQUE KEY uq_task_ingestion_event_record (ingestion_record_id),
    KEY idx_task_ingestion_event_source (source_id, source_instance_id, source_event_id),
    KEY idx_task_ingestion_event_task (task_id),
    CONSTRAINT chk_task_ingestion_event_disposition CHECK (disposition IN ('PROCESSING', 'TASK_CREATED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
