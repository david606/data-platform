-- Consumer Retry Ledger：按 Kafka 集群/Topic/Partition/Offset 记录重试、租约和 Claim Token。
-- Claim Token 用于接管 fencing；与 Task Attempt 的 Fencing Token 属于不同层级。
CREATE TABLE task_execution_consumer_retry (
    consumer_group_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_cluster_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_topic_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_topic VARCHAR(249) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_partition INT NOT NULL,
    source_offset BIGINT NOT NULL,
    event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    attempt_count INT NOT NULL,
    processing_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    next_attempt_at DATETIME(6) NULL,
    first_failed_at DATETIME(6) NULL,
    last_failure_category VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    last_error_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_owner VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_expires_at DATETIME(6) NULL,
    claim_token BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (
        consumer_group_id, source_cluster_id, source_topic_id,
        source_partition, source_offset
    ),
    KEY idx_task_consumer_retry_due (processing_status, next_attempt_at),
    KEY idx_task_consumer_retry_lease (processing_status, lease_expires_at),
    CONSTRAINT chk_task_consumer_retry_partition CHECK (source_partition >= 0),
    CONSTRAINT chk_task_consumer_retry_offset CHECK (source_offset >= 0),
    CONSTRAINT chk_task_consumer_retry_attempt CHECK (attempt_count >= 0),
    CONSTRAINT chk_task_consumer_retry_claim CHECK (claim_token >= 0),
    CONSTRAINT chk_task_consumer_retry_status CHECK (
        processing_status IN ('PROCESSING', 'RETRY_WAIT', 'DLT_PENDING', 'DLT_CONFIRMED', 'PROCESSED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
