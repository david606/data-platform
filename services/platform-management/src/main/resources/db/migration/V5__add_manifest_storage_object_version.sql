-- Preserve the immutable storage generation returned by the controlled Manifest Resolver.
-- This value is optional because some storage adapters expose immutable references without a separate version.
ALTER TABLE dataset_output_manifest
    ADD COLUMN storage_object_version VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NULL
    AFTER manifest_ref;
