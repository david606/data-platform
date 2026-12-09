-- 将 Task Control 已接受的执行凭证及 Worker 输出事实固定保存到 Write Intent。
-- 既有 Intent 保持可读；本迁移新增字段允许为空，以兼容迁移前创建的历史记录。
ALTER TABLE dataset_write_intent
    ADD COLUMN accepted_event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER fencing_token,
    ADD COLUMN worker_output_manifest_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER accepted_event_id,
    ADD COLUMN worker_result_digest BINARY(32) NULL
        AFTER worker_output_manifest_ref,
    ADD UNIQUE KEY uq_intent_accepted_event (accepted_event_id);
