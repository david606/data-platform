-- Isolated MTX Data Platform V2 ODS Payment Observation POC table.
-- Scope is restricted to data_platform_poc; never apply to legacy trade_warehouse.
-- One physical row belongs to one immutable Worker Claim identity.
--
-- Business semantics: this table stores PAYMENT OBSERVATIONS, not payment transactions.
-- Meituan Waimai order callbacks carry no payment transaction id; pay_type only means
-- cash-on-delivery vs online. Do not treat amount as a reconciled receipt.
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_payment_poc (
    task_id             VARCHAR(128) NOT NULL,
    attempt_id          VARCHAR(128) NOT NULL,
    fencing_token       BIGINT NOT NULL,
    claim_generation    BIGINT NOT NULL,
    order_id            VARCHAR(128) NOT NULL,
    pay_type            VARCHAR(32) NOT NULL,
    amount              DECIMAL(18, 2) NOT NULL,
    currency            CHAR(3) NOT NULL,
    input_ref           VARCHAR(512) NOT NULL,
    input_version       VARCHAR(256) NOT NULL,
    input_content_type  VARCHAR(128) NOT NULL,
    raw_payload_sha256  CHAR(64) NOT NULL
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
