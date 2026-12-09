-- Worker Execution Result：保存同一 Task/Attempt 的执行结果事实及请求摘要，防止相同身份被不同结果覆盖。
CREATE TABLE worker_execution_result (
    execution_result_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fencing_token BIGINT UNSIGNED NOT NULL,
    outcome VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (execution_result_id),
    UNIQUE KEY uq_worker_result_attempt (task_id, attempt_id),
    UNIQUE KEY uq_worker_result_event (event_id),
    CONSTRAINT chk_worker_result_outcome CHECK (outcome IN ('SUCCEEDED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Worker Event Outbox：保存待发送事件、租约 Claim、重试状态和 Kafka Broker 确认位置。
-- 本地结果与 Outbox 在同一事务提交；发送确认后崩溃可能重发，消费端必须按 Event ID 幂等。
CREATE TABLE worker_event_outbox (
    outbox_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_payload LONGTEXT NOT NULL,
    delivery_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
    attempt_count INT UNSIGNED NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    claim_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_until DATETIME(6) NULL,
    broker_partition INT NULL,
    broker_offset BIGINT NULL,
    last_error_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at DATETIME(6) NOT NULL,
    published_at DATETIME(6) NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (outbox_id),
    UNIQUE KEY uq_worker_outbox_event (event_id),
    KEY idx_worker_outbox_poll (delivery_status, next_attempt_at, lease_until, outbox_id),
    CONSTRAINT chk_worker_outbox_status CHECK (delivery_status IN ('PENDING', 'IN_FLIGHT', 'SENT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
