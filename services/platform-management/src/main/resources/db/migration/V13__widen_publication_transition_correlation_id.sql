-- Write Intent 创建和 Manifest 登记把 taskId 写入这条审计关联标识。
-- 只放宽 correlation_id。索引、唯一键和其他列保持不变。
ALTER TABLE dataset_publication_state_transition
    MODIFY COLUMN correlation_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL;
