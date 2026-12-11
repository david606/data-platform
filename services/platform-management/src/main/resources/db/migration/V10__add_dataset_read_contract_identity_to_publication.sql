-- Extend Publication Control records with the immutable Dataset Read Contract identity.
-- Existing rows remain NULL: their historical contract digest cannot be reconstructed safely.
-- New Write Intents and Dataset Versions are required by application logic to populate these fields.
ALTER TABLE dataset_write_intent
    ADD COLUMN contract_digest BINARY(32) NULL
        COMMENT 'RFC 8785 JCS SHA-256 digest of the exact Dataset Read Contract version';

ALTER TABLE dataset_version
    ADD COLUMN contract_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT 'Stable Dataset Read Contract identifier fixed by the originating Write Intent',
    ADD COLUMN contract_digest BINARY(32) NULL
        COMMENT 'RFC 8785 JCS SHA-256 digest of the exact Dataset Read Contract version';
