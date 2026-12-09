-- Kafka 执行结果事件 Inbox 幂等账本。
-- 以 event_id 唯一约束事件身份，并保存消息摘要与 Kafka 来源位置用于重复/冲突判定。
CREATE TABLE task_execution_inbox (
    event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    schema_version INT NOT NULL,
    source_topic VARCHAR(249) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_partition INT NOT NULL,
    source_offset BIGINT NOT NULL,
    message_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    disposition VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    received_at DATETIME(6) NOT NULL,
    processed_at DATETIME(6) NOT NULL,
    PRIMARY KEY (event_id),
    KEY idx_task_execution_inbox_task_time (task_id, received_at),
    KEY idx_task_execution_inbox_source (source_topic, source_partition, source_offset),
    CONSTRAINT chk_task_execution_inbox_schema_version CHECK (schema_version > 0),
    CONSTRAINT chk_task_execution_inbox_disposition CHECK (
        disposition IN ('ACCEPTED', 'DUPLICATE', 'STALE_ATTEMPT', 'CONFLICT', 'TASK_TERMINAL')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
