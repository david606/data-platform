-- 登记身份长度与 LocalWorkerOutputWriter 的 1～128 字符命名空间对齐。
-- 只放宽 task_id、attempt_id。唯一键顺序、其他列和已有登记行保持不变。
ALTER TABLE worker_output_registration
    MODIFY COLUMN task_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    MODIFY COLUMN attempt_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL;
