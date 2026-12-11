-- Add an explicit execution lifecycle to Validation Run without changing immutable final outcomes.
-- Existing rows are historical completed runs; preserve their result and safely backfill completion time.
ALTER TABLE dataset_validation_run
    ADD COLUMN run_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'COMPLETED'
        AFTER rule_set_version,
    ADD COLUMN execution_token VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER run_status,
    ADD COLUMN lease_expires_at DATETIME(6) NULL
        AFTER execution_token;

UPDATE dataset_validation_run
SET completed_at = COALESCE(completed_at, started_at)
WHERE completed_at IS NULL;

ALTER TABLE dataset_validation_run
    MODIFY COLUMN result VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL,
    DROP CHECK chk_validation_result,
    DROP CHECK chk_validation_passed_counts,
    ADD KEY idx_validation_run_lease (run_status, lease_expires_at),
    ADD CONSTRAINT chk_validation_run_lifecycle CHECK (
        (
            run_status = 'RUNNING'
            AND result IS NULL
            AND completed_at IS NULL
            AND execution_token IS NOT NULL
            AND lease_expires_at IS NOT NULL
        )
        OR
        (
            run_status = 'COMPLETED'
            AND result IN ('PASSED', 'FAILED', 'INDETERMINATE')
            AND completed_at IS NOT NULL
            AND execution_token IS NULL
            AND lease_expires_at IS NULL
        )
    ),
    ADD CONSTRAINT chk_validation_passed_counts CHECK (
        result IS NULL
        OR result <> 'PASSED'
        OR (failed_rule_count = 0 AND indeterminate_rule_count = 0)
    );
