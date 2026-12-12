-- Nullable route columns preserve historical V1 manifests without inventing storage identity.
-- New V2 registrations require both fields and persist them as one immutable route.
ALTER TABLE dataset_manifest_object
    ADD COLUMN storage_engine VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER byte_size,
    ADD COLUMN storage_profile_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER storage_engine,
    ADD CONSTRAINT chk_manifest_member_storage_route CHECK (
        (storage_engine IS NULL AND storage_profile_id IS NULL)
        OR (storage_engine IS NOT NULL AND storage_profile_id IS NOT NULL)
    );
