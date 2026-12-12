-- Query Definition Registry belongs to Data Service, not Platform Management Metadata.
-- Version content is immutable; lifecycle fields are advanced under transactional row locking.
CREATE TABLE query_definition (
    dataset_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    query_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (dataset_id, query_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE query_definition_version (
    dataset_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    query_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    query_version VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    digest_profile VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    query_digest BINARY(32) NOT NULL,
    canonical_content LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    contract_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    contract_version VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    schema_version VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    contract_digest BINARY(32) NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state_revision BIGINT UNSIGNED NOT NULL DEFAULT 0,
    registered_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    published_at DATETIME(6) NULL,
    deprecated_at DATETIME(6) NULL,
    retired_at DATETIME(6) NULL,
    PRIMARY KEY (dataset_id, query_id, query_version),
    KEY idx_query_definition_lifecycle (dataset_id, query_id, status),
    KEY idx_query_definition_digest (query_digest),
    CONSTRAINT fk_query_definition_version_identity
        FOREIGN KEY (dataset_id, query_id)
        REFERENCES query_definition (dataset_id, query_id)
        ON DELETE RESTRICT,
    CONSTRAINT chk_query_definition_version_status
        CHECK (status IN ('DRAFT', 'PUBLISHED', 'DEPRECATED', 'RETIRED')),
    CONSTRAINT chk_query_definition_content
        CHECK (CHAR_LENGTH(canonical_content) > 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
