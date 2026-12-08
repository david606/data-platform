-- Dataset Publication Control: initial relational schema.
-- Target: MySQL 8.0.46 / InnoDB.
-- This migration creates control-plane metadata only; it does not create Doris objects.
SET time_zone = '+00:00';

CREATE TABLE dataset_write_intent (
    write_intent_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    dataset_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fencing_token BIGINT UNSIGNED NOT NULL,
    caller_scope VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash BINARY(32) NOT NULL,
    pipeline_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pipeline_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    input_manifest_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    input_manifest_digest BINARY(32) NOT NULL,
    contract_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    output_schema_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expected_pointer_revision BIGINT UNSIGNED NOT NULL,
    expected_dataset_version_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    selected_validation_run_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    status VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state_revision BIGINT UNSIGNED NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    terminal_at DATETIME(6) NULL,
    PRIMARY KEY (write_intent_id),
    UNIQUE KEY uq_intent_dataset_task_attempt (dataset_id, task_id, attempt_id),
    UNIQUE KEY uq_intent_caller_idempotency (caller_scope, idempotency_key),
    UNIQUE KEY uq_intent_dataset_id (dataset_id, write_intent_id),
    KEY idx_intent_dataset_status_created (dataset_id, status, created_at),
    KEY idx_intent_task_attempt (task_id, attempt_id),
    KEY idx_intent_expected_pointer (dataset_id, expected_pointer_revision),
    CONSTRAINT chk_intent_fencing_positive CHECK (fencing_token > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dataset_output_manifest (
    manifest_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    write_intent_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    manifest_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    manifest_digest BINARY(32) NOT NULL,
    manifest_schema_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    member_count INT UNSIGNED NOT NULL,
    registered_at DATETIME(6) NOT NULL,
    PRIMARY KEY (manifest_id),
    UNIQUE KEY uq_manifest_intent (write_intent_id),
    UNIQUE KEY uq_manifest_intent_id (write_intent_id, manifest_id),
    KEY idx_manifest_digest (manifest_digest),
    CONSTRAINT fk_manifest_intent FOREIGN KEY (write_intent_id)
        REFERENCES dataset_write_intent (write_intent_id) ON DELETE RESTRICT,
    CONSTRAINT chk_manifest_member_count CHECK (member_count > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dataset_manifest_object (
    manifest_object_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    manifest_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    object_key VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    logical_object_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    object_kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    physical_locator VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    physical_object_version VARCHAR(256) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    schema_digest BINARY(32) NOT NULL,
    content_digest BINARY(32) NULL,
    row_count BIGINT UNSIGNED NULL,
    byte_size BIGINT UNSIGNED NULL,
    registered_at DATETIME(6) NOT NULL,
    PRIMARY KEY (manifest_object_id),
    UNIQUE KEY uq_manifest_object_key (manifest_id, object_key),
    KEY idx_manifest_object_logical (manifest_id, logical_object_id),
    CONSTRAINT fk_manifest_object_manifest FOREIGN KEY (manifest_id)
        REFERENCES dataset_output_manifest (manifest_id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dataset_validation_run (
    validation_run_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    write_intent_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    manifest_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    manifest_digest BINARY(32) NOT NULL,
    contract_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_set_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_set_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    result VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    required_rule_count INT UNSIGNED NOT NULL,
    passed_rule_count INT UNSIGNED NOT NULL,
    failed_rule_count INT UNSIGNED NOT NULL,
    indeterminate_rule_count INT UNSIGNED NOT NULL,
    started_at DATETIME(6) NOT NULL,
    completed_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (validation_run_id),
    UNIQUE KEY uq_validation_intent_run (write_intent_id, validation_run_id),
    KEY idx_validation_intent_created (write_intent_id, created_at),
    KEY idx_validation_intent_result (write_intent_id, result, completed_at),
    CONSTRAINT fk_validation_intent FOREIGN KEY (write_intent_id)
        REFERENCES dataset_write_intent (write_intent_id) ON DELETE RESTRICT,
    CONSTRAINT fk_validation_manifest FOREIGN KEY (write_intent_id, manifest_id)
        REFERENCES dataset_output_manifest (write_intent_id, manifest_id) ON DELETE RESTRICT,
    CONSTRAINT chk_validation_result CHECK (result IN ('PASSED', 'FAILED', 'INDETERMINATE')),
    CONSTRAINT chk_validation_passed_counts CHECK (
        result <> 'PASSED' OR (failed_rule_count = 0 AND indeterminate_rule_count = 0)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dataset_validation_rule_result (
    rule_result_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    validation_run_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    required BOOLEAN NOT NULL,
    result VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    diagnostic_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    diagnostic_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NULL,
    evaluated_count BIGINT UNSIGNED NULL,
    failed_count BIGINT UNSIGNED NULL,
    evaluated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (rule_result_id),
    UNIQUE KEY uq_validation_rule (validation_run_id, rule_id),
    KEY idx_rule_result_status (validation_run_id, result),
    KEY idx_rule_result_diagnostic (diagnostic_code),
    CONSTRAINT fk_rule_result_run FOREIGN KEY (validation_run_id)
        REFERENCES dataset_validation_run (validation_run_id) ON DELETE RESTRICT,
    CONSTRAINT chk_rule_result CHECK (result IN ('PASSED', 'FAILED', 'INDETERMINATE', 'SKIPPED')),
    CONSTRAINT chk_skipped_rule_optional CHECK (result <> 'SKIPPED' OR required = FALSE)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dataset_version (
    dataset_version_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    dataset_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    dataset_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    write_intent_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    manifest_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    manifest_digest BINARY(32) NOT NULL,
    schema_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    content_state VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (dataset_version_id),
    UNIQUE KEY uq_dataset_version_name (dataset_id, dataset_version),
    UNIQUE KEY uq_dataset_version_intent (write_intent_id),
    UNIQUE KEY uq_dataset_version_dataset_id (dataset_id, dataset_version_id),
    UNIQUE KEY uq_dataset_version_intent_target (dataset_id, write_intent_id, dataset_version_id),
    KEY idx_dataset_version_manifest (manifest_id),
    CONSTRAINT fk_dataset_version_intent FOREIGN KEY (dataset_id, write_intent_id)
        REFERENCES dataset_write_intent (dataset_id, write_intent_id) ON DELETE RESTRICT,
    CONSTRAINT fk_dataset_version_manifest FOREIGN KEY (write_intent_id, manifest_id)
        REFERENCES dataset_output_manifest (write_intent_id, manifest_id) ON DELETE RESTRICT,
    CONSTRAINT chk_dataset_version_content_state CHECK (
        content_state IN ('PREPARED', 'AVAILABLE', 'QUARANTINED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dataset_publication (
    publication_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    dataset_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    publication_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    write_intent_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    target_dataset_version_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    previous_dataset_version_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    expected_pointer_revision BIGINT UNSIGNED NOT NULL,
    request_hash BINARY(32) NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state_revision BIGINT UNSIGNED NOT NULL DEFAULT 0,
    actor_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    committed_at DATETIME(6) NULL,
    PRIMARY KEY (publication_id),
    UNIQUE KEY uq_publication_intent (write_intent_id),
    UNIQUE KEY uq_publication_dataset_id (dataset_id, publication_id),
    KEY idx_publication_dataset_created (dataset_id, created_at),
    KEY idx_publication_dataset_status (dataset_id, status),
    KEY idx_publication_target (dataset_id, target_dataset_version_id),
    CONSTRAINT fk_publication_intent FOREIGN KEY (dataset_id, write_intent_id)
        REFERENCES dataset_write_intent (dataset_id, write_intent_id) ON DELETE RESTRICT,
    CONSTRAINT fk_publication_target_version FOREIGN KEY (dataset_id, target_dataset_version_id)
        REFERENCES dataset_version (dataset_id, dataset_version_id) ON DELETE RESTRICT,
    CONSTRAINT fk_publication_previous_version FOREIGN KEY (dataset_id, previous_dataset_version_id)
        REFERENCES dataset_version (dataset_id, dataset_version_id) ON DELETE RESTRICT,
    CONSTRAINT chk_publication_type CHECK (publication_type IN ('PUBLISH', 'ROLLBACK')),
    CONSTRAINT chk_publication_intent_type CHECK (
        (publication_type = 'PUBLISH' AND write_intent_id IS NOT NULL)
        OR (publication_type = 'ROLLBACK' AND write_intent_id IS NULL)
    ),
    CONSTRAINT chk_publication_status CHECK (status IN ('PREPARED', 'COMMITTED', 'CONFLICTED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dataset_published_pointer (
    dataset_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    current_dataset_version_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    current_publication_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    pointer_revision BIGINT UNSIGNED NOT NULL DEFAULT 0,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (dataset_id),
    KEY idx_pointer_publication (dataset_id, current_publication_id),
    CONSTRAINT fk_pointer_version FOREIGN KEY (dataset_id, current_dataset_version_id)
        REFERENCES dataset_version (dataset_id, dataset_version_id) ON DELETE RESTRICT,
    CONSTRAINT fk_pointer_publication FOREIGN KEY (dataset_id, current_publication_id)
        REFERENCES dataset_publication (dataset_id, publication_id) ON DELETE RESTRICT,
    CONSTRAINT chk_pointer_consistency CHECK (
        (pointer_revision = 0 AND current_dataset_version_id IS NULL AND current_publication_id IS NULL)
        OR
        (pointer_revision > 0 AND current_dataset_version_id IS NOT NULL AND current_publication_id IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dataset_publication_state_transition (
    transition_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    aggregate_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    aggregate_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    transition_no BIGINT UNSIGNED NOT NULL,
    from_state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    to_state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    reason_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    actor_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    correlation_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    command_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    details_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NULL,
    occurred_at DATETIME(6) NOT NULL,
    PRIMARY KEY (transition_id),
    UNIQUE KEY uq_transition_aggregate_revision (aggregate_type, aggregate_id, transition_no),
    KEY idx_transition_aggregate_time (aggregate_type, aggregate_id, occurred_at),
    KEY idx_transition_command (command_id),
    KEY idx_transition_actor_time (actor_id, occurred_at),
    CONSTRAINT chk_transition_aggregate_type CHECK (
        aggregate_type IN ('WRITE_INTENT', 'PUBLICATION', 'POINTER')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Complete the two intentional circular references after all target tables exist.
ALTER TABLE dataset_write_intent
    ADD CONSTRAINT fk_intent_expected_dataset_version
        FOREIGN KEY (dataset_id, expected_dataset_version_id)
        REFERENCES dataset_version (dataset_id, dataset_version_id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_intent_selected_validation_run
        FOREIGN KEY (write_intent_id, selected_validation_run_id)
        REFERENCES dataset_validation_run (write_intent_id, validation_run_id) ON DELETE RESTRICT;

-- For PUBLISH, enforce that the target Dataset Version was created by the same
-- Write Intent. ROLLBACK keeps write_intent_id NULL and is covered by the
-- same-Dataset target-version foreign key above.
ALTER TABLE dataset_publication
    ADD CONSTRAINT fk_publication_intent_target_version
        FOREIGN KEY (dataset_id, write_intent_id, target_dataset_version_id)
        REFERENCES dataset_version (dataset_id, write_intent_id, dataset_version_id)
        ON DELETE RESTRICT;
