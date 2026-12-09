-- Task Instance：保存任务当前终态、当前 Attempt 和当前 Fencing Token，是任务状态的权威记录。
CREATE TABLE task_instance (
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    current_attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    current_fencing_token BIGINT UNSIGNED NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (task_id),
    CONSTRAINT chk_task_instance_status CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Task Attempt：保存每次执行尝试及其递增 Fencing Token；旧尝试可标记为 SUPERSEDED。
CREATE TABLE task_attempt (
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fencing_token BIGINT UNSIGNED NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    completed_at DATETIME(6) NULL,
    PRIMARY KEY (attempt_id),
    UNIQUE KEY uq_task_attempt_token (task_id, fencing_token),
    UNIQUE KEY uq_task_attempt_identity (task_id, attempt_id),
    CONSTRAINT fk_task_attempt_task FOREIGN KEY (task_id)
        REFERENCES task_instance (task_id) ON DELETE RESTRICT,
    CONSTRAINT chk_task_attempt_status CHECK (status IN ('RUNNING', 'SUPERSEDED', 'SUCCEEDED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Accepted Execution Result：每个 Task 只保存一条最终被接受的执行结果事实。
CREATE TABLE task_accepted_execution_result (
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fencing_token BIGINT UNSIGNED NOT NULL,
    event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    outcome VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    output_manifest_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NULL,
    result_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    failure_category VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    safe_error_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    accepted_at DATETIME(6) NOT NULL,
    PRIMARY KEY (task_id),
    UNIQUE KEY uq_accepted_result_attempt (task_id, attempt_id),
    UNIQUE KEY uq_accepted_result_event (event_id),
    CONSTRAINT fk_accepted_result_attempt FOREIGN KEY (task_id, attempt_id)
        REFERENCES task_attempt (task_id, attempt_id) ON DELETE RESTRICT,
    CONSTRAINT chk_accepted_result_outcome CHECK (outcome IN ('SUCCEEDED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Execution Result Report：记录所有结果事件的处理判定，包括过期、冲突和重复报告。
CREATE TABLE task_execution_result_report (
    event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fencing_token BIGINT UNSIGNED NOT NULL,
    reported_outcome VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    disposition VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    received_at DATETIME(6) NOT NULL,
    PRIMARY KEY (event_id),
    KEY idx_result_report_task_time (task_id, received_at),
    CONSTRAINT chk_result_report_outcome CHECK (reported_outcome IN ('SUCCEEDED', 'FAILED')),
    CONSTRAINT chk_result_report_disposition CHECK (
        disposition IN ('ACCEPTED', 'DUPLICATE', 'STALE_ATTEMPT', 'CONFLICT', 'TASK_TERMINAL')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
