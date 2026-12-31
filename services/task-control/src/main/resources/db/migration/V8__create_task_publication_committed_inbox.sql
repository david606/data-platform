CREATE TABLE task_publication_committed_inbox (
    event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    message_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    publication_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    dataset_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ods_row_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    disposition VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    received_at DATETIME(6) NOT NULL,
    processed_at DATETIME(6) NULL,
    PRIMARY KEY (event_id),
    UNIQUE KEY uq_task_publication_committed (publication_id),
    KEY idx_task_publication_committed_task (task_id),
    CONSTRAINT chk_task_publication_committed_disposition
        CHECK (disposition IN ('PROCESSING', 'TASK_CREATED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
