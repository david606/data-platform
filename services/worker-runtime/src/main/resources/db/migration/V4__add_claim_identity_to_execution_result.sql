ALTER TABLE worker_execution_result
    ADD COLUMN claim_generation BIGINT UNSIGNED NULL AFTER fencing_token,
    ADD COLUMN runner_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER claim_generation;
