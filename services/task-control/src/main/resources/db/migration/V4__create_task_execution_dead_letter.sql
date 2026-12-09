-- Dead Letter Ledger：记录源 Kafka 物理记录的 DLT 转发领取、Broker 确认位置和最终确认状态。
-- 只有 Broker 确认且本 Ledger 更新成功后，消费者才可确认源 Offset。
CREATE TABLE task_execution_dead_letter (
    consumer_group_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_cluster_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_topic_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_topic VARCHAR(249) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_partition INT NOT NULL,
    source_offset BIGINT NOT NULL,
    event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    dlt_record_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    forwarding_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    forwarding_attempt_count INT NOT NULL DEFAULT 0,
    claim_token BIGINT NOT NULL DEFAULT 0,
    lease_owner VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_expires_at DATETIME(6) NULL,
    broker_topic VARCHAR(249) CHARACTER SET ascii COLLATE ascii_bin NULL,
    broker_partition INT NULL,
    broker_offset BIGINT NULL,
    last_error_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    confirmed_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (
        consumer_group_id, source_cluster_id, source_topic_id,
        source_partition, source_offset
    ),
    UNIQUE KEY uk_task_execution_dlt_record_id (dlt_record_id),
    KEY idx_task_execution_dlt_status_lease (forwarding_status, lease_expires_at),
    CONSTRAINT chk_task_execution_dlt_partition CHECK (source_partition >= 0),
    CONSTRAINT chk_task_execution_dlt_offset CHECK (source_offset >= 0),
    CONSTRAINT chk_task_execution_dlt_attempt CHECK (forwarding_attempt_count >= 0),
    CONSTRAINT chk_task_execution_dlt_token CHECK (claim_token >= 0),
    CONSTRAINT chk_task_execution_dlt_status CHECK (
        forwarding_status IN ('PENDING', 'PROCESSING', 'CONFIRMED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
