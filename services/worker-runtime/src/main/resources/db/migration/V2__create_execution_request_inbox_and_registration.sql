CREATE TABLE worker_execution_request_inbox (
    inbox_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    schema_version INT UNSIGNED NOT NULL,
    correlation_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    raw_message MEDIUMBLOB NOT NULL,
    source_topic VARCHAR(249) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_partition INT NOT NULL,
    source_offset BIGINT NOT NULL,
    received_at DATETIME(6) NOT NULL,
    processing_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (inbox_id),
    UNIQUE KEY uq_worker_request_inbox_event (event_id),
    UNIQUE KEY uq_worker_request_inbox_position (source_topic, source_partition, source_offset),
    CONSTRAINT chk_worker_request_inbox_status CHECK (processing_status IN ('REGISTERED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE worker_execution_registration (
    registration_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fencing_token BIGINT UNSIGNED NOT NULL,
    pipeline_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pipeline_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    execution_context JSON NOT NULL,
    registration_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    registered_at DATETIME(6) NOT NULL,
    PRIMARY KEY (registration_id),
    UNIQUE KEY uq_worker_execution_attempt (task_id, attempt_id),
    UNIQUE KEY uq_worker_execution_event (event_id),
    CONSTRAINT chk_worker_execution_registration_status CHECK (registration_status IN ('REGISTERED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE worker_execution_request_quarantine (
    quarantine_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    source_topic VARCHAR(249) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_partition INT NOT NULL,
    source_offset BIGINT NOT NULL,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    error_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    raw_message MEDIUMBLOB NOT NULL,
    quarantined_at DATETIME(6) NOT NULL,
    PRIMARY KEY (quarantine_id),
    UNIQUE KEY uq_worker_request_quarantine_position (source_topic, source_partition, source_offset)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
