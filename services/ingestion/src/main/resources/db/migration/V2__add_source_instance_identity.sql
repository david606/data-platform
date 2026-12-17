ALTER TABLE ingestion_record
    ADD COLUMN source_instance_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'legacy' AFTER source_id;

DROP INDEX uq_ingestion_record_idempotency ON ingestion_record;

CREATE UNIQUE INDEX uq_ingestion_record_idempotency
    ON ingestion_record (source_id, source_instance_id, business_event_type, source_event_id);
