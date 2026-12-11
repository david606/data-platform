-- Persist immutable, versioned Validation Rule Set definitions.
-- A Validation Run references a Rule Set identity; its rule membership must not be caller-invented at completion time.
CREATE TABLE dataset_validation_rule_set (
    rule_set_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_set_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    definition_digest BINARY(32) NOT NULL,
    rule_count INT UNSIGNED NOT NULL,
    registered_at DATETIME(6) NOT NULL,
    PRIMARY KEY (rule_set_id, rule_set_version),
    CONSTRAINT chk_validation_rule_set_count CHECK (rule_count > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dataset_validation_rule_set_rule (
    rule_set_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_set_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_version VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    required BOOLEAN NOT NULL,
    PRIMARY KEY (rule_set_id, rule_set_version, rule_id),
    KEY idx_validation_rule_set_membership (rule_set_id, rule_set_version, required),
    CONSTRAINT fk_validation_rule_set_member
        FOREIGN KEY (rule_set_id, rule_set_version)
        REFERENCES dataset_validation_rule_set (rule_set_id, rule_set_version)
        ON DELETE RESTRICT,
    CONSTRAINT chk_validation_rule_set_rule_version CHECK (CHAR_LENGTH(rule_version) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
