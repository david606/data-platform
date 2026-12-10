ALTER TABLE task_execution_request_outbox
    DROP CHECK chk_task_execution_request_delivery,
    ADD CONSTRAINT chk_task_execution_request_delivery
        CHECK (delivery_status IN ('PENDING', 'IN_FLIGHT', 'PUBLISHED', 'QUARANTINED'));
