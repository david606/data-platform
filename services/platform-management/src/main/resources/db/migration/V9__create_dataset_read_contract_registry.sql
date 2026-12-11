-- Dataset Read Contract Registry: stable identities and immutable, versioned definitions.
-- Contract payload is stored as canonical JSON text; MySQL JSON columns may normalize its lexical form.
CREATE TABLE dataset_read_contract (
    dataset_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (dataset_id, contract_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dataset_read_contract_version (
    dataset_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    schema_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    digest_profile VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_digest BINARY(32) NOT NULL,
    canonical_content LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state_revision BIGINT UNSIGNED NOT NULL DEFAULT 0,
    registered_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    published_at DATETIME(6) NULL,
    deprecated_at DATETIME(6) NULL,
    retired_at DATETIME(6) NULL,
    PRIMARY KEY (dataset_id, contract_id, contract_version, schema_version),
    KEY idx_read_contract_status (dataset_id, contract_id, status),
    KEY idx_read_contract_digest (contract_digest),
    CONSTRAINT fk_read_contract_version_identity
        FOREIGN KEY (dataset_id, contract_id)
        REFERENCES dataset_read_contract (dataset_id, contract_id)
        ON DELETE RESTRICT,
    CONSTRAINT chk_read_contract_version_status
        CHECK (status IN ('DRAFT', 'PUBLISHED', 'DEPRECATED', 'RETIRED')),
    CONSTRAINT chk_read_contract_digest_profile
        CHECK (CHAR_LENGTH(digest_profile) > 0),
    CONSTRAINT chk_read_contract_content
        CHECK (CHAR_LENGTH(canonical_content) > 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
