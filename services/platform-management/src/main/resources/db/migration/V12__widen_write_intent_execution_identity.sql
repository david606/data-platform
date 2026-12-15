-- Manifest 登记读取的执行身份存放在 Write Intent。
-- 只放宽 task_id、attempt_id。ascii 单字节字符集下，现有唯一索引仍远低于 InnoDB 键长度上限。
ALTER TABLE dataset_write_intent
    MODIFY COLUMN task_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    MODIFY COLUMN attempt_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL;
