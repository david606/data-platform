-- Write Intent 创建把完整 idempotency_key 写入 command_id。
-- 只放宽 command_id。索引、唯一键和其他列保持不变。
ALTER TABLE dataset_publication_state_transition
    MODIFY COLUMN command_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL;
