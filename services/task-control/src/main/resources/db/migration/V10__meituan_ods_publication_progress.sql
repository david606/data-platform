-- 美团 441 ODS 自动发布进度落在 Task Control 的 Ingestion Inbox，
-- 与 V9 的 DWD 进度列保持同一语义：Task Control 只记录「是否已确认发布完成」，不跨库 JOIN Platform Management。
-- OPEN 表示该 ODS Task 已成功但尚未确认发布完成；COMPLETED 表示已确认完成（含幂等命中已发布意图）。
ALTER TABLE task_ingestion_event_inbox
    COMMENT = 'Task Control 已消费的 Ingestion 事件 Inbox；承载 ODS 自动发布进度，避免跨库 JOIN';

ALTER TABLE task_ingestion_event_inbox
    ADD COLUMN ods_publication_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'OPEN'
        COMMENT 'ODS 自动发布进度：OPEN=待自动发布，COMPLETED=已确认发布完成',
    ADD COLUMN ods_publication_attempts INT UNSIGNED NOT NULL DEFAULT 0
        COMMENT 'ODS 自动发布失败次数；用于扫描排序，避免单条失败长期占满批次',
    ADD COLUMN ods_publication_next_attempt_at DATETIME(6) NULL
        COMMENT 'ODS 自动发布下次可尝试时间（UTC）；NULL 表示立即可尝试，用于失败退避',
    ADD KEY idx_task_ingestion_ods_publication_scan (
        ods_publication_status, ods_publication_attempts, ods_publication_next_attempt_at
    ),
    ADD CONSTRAINT chk_task_ingestion_ods_publication_status
        CHECK (ods_publication_status IN ('OPEN', 'COMPLETED'));
