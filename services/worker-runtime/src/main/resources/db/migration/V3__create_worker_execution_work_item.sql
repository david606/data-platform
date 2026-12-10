CREATE TABLE worker_execution_work_item (
    work_item_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    registration_id BIGINT UNSIGNED NOT NULL,
    work_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    available_at DATETIME(6) NOT NULL,
    claim_generation BIGINT UNSIGNED NOT NULL DEFAULT 0,
    claim_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    runner_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    claimed_at DATETIME(6) NULL,
    lease_until DATETIME(6) NULL,
    execution_started_at DATETIME(6) NULL,
    result_event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    result_reported_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (work_item_id),
    UNIQUE KEY uq_worker_work_item_attempt (task_id, attempt_id),
    UNIQUE KEY uq_worker_work_item_registration (registration_id),
    UNIQUE KEY uq_worker_work_item_result_event (result_event_id),
    KEY idx_worker_work_item_ready (work_status, available_at, work_item_id),
    KEY idx_worker_work_item_lease (work_status, lease_until, work_item_id),
    CONSTRAINT chk_worker_work_item_status
        CHECK (work_status IN ('READY', 'CLAIMED', 'RUNNING', 'RESULT_REPORTED')),
    CONSTRAINT fk_worker_work_item_registration
        FOREIGN KEY (registration_id)
        REFERENCES worker_execution_registration (registration_id)
        ON DELETE RESTRICT,
    CONSTRAINT chk_worker_work_item_claim_fields
        CHECK (
            (work_status = 'READY'
                AND claim_generation = 0 AND claim_token IS NULL
                AND runner_id IS NULL AND claimed_at IS NULL AND lease_until IS NULL
                AND execution_started_at IS NULL AND result_event_id IS NULL
                AND result_reported_at IS NULL)
            OR
            (work_status = 'CLAIMED'
                AND claim_generation > 0 AND claim_token IS NOT NULL
                AND runner_id IS NOT NULL AND claimed_at IS NOT NULL
                AND lease_until IS NOT NULL AND execution_started_at IS NULL
                AND result_event_id IS NULL AND result_reported_at IS NULL)
            OR
            (work_status = 'RUNNING'
                AND claim_generation > 0 AND claim_token IS NOT NULL
                AND runner_id IS NOT NULL AND claimed_at IS NOT NULL
                AND lease_until IS NOT NULL AND execution_started_at IS NOT NULL
                AND result_event_id IS NULL AND result_reported_at IS NULL)
            OR
            (work_status = 'RESULT_REPORTED'
                AND claim_generation > 0 AND claim_token IS NULL
                AND runner_id IS NOT NULL AND claimed_at IS NOT NULL
                AND lease_until IS NULL AND execution_started_at IS NOT NULL
                AND result_event_id IS NOT NULL AND result_reported_at IS NOT NULL)
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
