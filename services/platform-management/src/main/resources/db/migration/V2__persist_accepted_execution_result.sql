-- 将 Task Control 已接受的事件身份和 Worker 输出信息固定保存到 Write Intent。
-- 既有历史记录保持可读；新增 Intent 必须写入这三个凭证字段。
ALTER TABLE dataset_write_intent
    ADD COLUMN accepted_event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER fencing_token,
    ADD COLUMN worker_output_manifest_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER accepted_event_id,
    ADD COLUMN worker_result_digest BINARY(32) NULL
        AFTER worker_output_manifest_ref,
    ADD UNIQUE KEY uq_intent_accepted_event (accepted_event_id);
