-- 美团 DWD 自动发布进度落在 Task Control Inbox，避免跨库 JOIN Platform Management。
ALTER TABLE task_publication_committed_inbox
    ADD COLUMN dwd_publication_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'OPEN',
    ADD COLUMN dwd_publication_attempts INT UNSIGNED NOT NULL DEFAULT 0,
    ADD COLUMN dwd_publication_next_attempt_at DATETIME(6) NULL,
    ADD KEY idx_task_publication_dwd_scan (
        dwd_publication_status, dwd_publication_attempts, dwd_publication_next_attempt_at
    ),
    ADD CONSTRAINT chk_task_publication_dwd_status
        CHECK (dwd_publication_status IN ('OPEN', 'COMPLETED'));
