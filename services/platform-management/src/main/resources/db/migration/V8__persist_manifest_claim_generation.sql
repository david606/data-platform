-- Persist the Claim Generation fixed by the resolver/body identity check.
-- Validation rules must consume this value from the same MySQL snapshot as Manifest members.
ALTER TABLE dataset_output_manifest
    ADD COLUMN claim_generation BIGINT UNSIGNED NULL
    AFTER manifest_schema_version,
    ADD CONSTRAINT chk_manifest_claim_generation
        CHECK (claim_generation IS NULL OR claim_generation > 0);
