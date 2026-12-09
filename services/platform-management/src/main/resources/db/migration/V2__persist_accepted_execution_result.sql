-- Persist the exact Task Control acceptance and Worker output used to open a Write Intent.
-- Existing rows remain readable; new intents populate all three fields.
ALTER TABLE dataset_write_intent
    ADD COLUMN accepted_event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER fencing_token,
    ADD COLUMN worker_output_manifest_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NULL
        AFTER accepted_event_id,
    ADD COLUMN worker_result_digest BINARY(32) NULL
        AFTER worker_output_manifest_ref,
    ADD UNIQUE KEY uq_intent_accepted_event (accepted_event_id);
