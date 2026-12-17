CREATE TABLE pipeline_definition (
    pipeline_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    description VARCHAR(1024) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    next_version_number BIGINT UNSIGNED NOT NULL DEFAULT 1,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (pipeline_id),
    CONSTRAINT chk_pipeline_definition_name CHECK (CHAR_LENGTH(TRIM(name)) > 0),
    CONSTRAINT chk_pipeline_definition_next_version CHECK (next_version_number > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE pipeline_definition_version (
    pipeline_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    pipeline_version VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_number BIGINT UNSIGNED NOT NULL,
    snapshot LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    snapshot_digest BINARY(32) NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    published_at DATETIME(6) NULL,
    retired_at DATETIME(6) NULL,
    PRIMARY KEY (pipeline_id, pipeline_version),
    UNIQUE KEY uq_pipeline_version_number (pipeline_id, version_number),
    KEY idx_pipeline_version_status (pipeline_id, status),
    CONSTRAINT fk_pipeline_version_definition FOREIGN KEY (pipeline_id)
        REFERENCES pipeline_definition (pipeline_id) ON DELETE RESTRICT,
    CONSTRAINT chk_pipeline_version_number CHECK (version_number > 0),
    CONSTRAINT chk_pipeline_version_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED')),
    CONSTRAINT chk_pipeline_version_snapshot CHECK (CHAR_LENGTH(snapshot) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;