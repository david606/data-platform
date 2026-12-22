-- Isolated MTX Data Platform V2 ODS Meituan Order table (Developer Edition example).
-- Scope is restricted to data_platform_poc; never apply to legacy trade_warehouse.
-- One physical row belongs to one immutable Worker Claim identity.
--
-- Business semantics: this table stores SOURCE ORDER FACTS from the Meituan Waimai
-- non-accepting-order callback (441). It is not a standard order model and not a
-- payment transaction:
--   * raw_status / raw_pay_type keep the source values verbatim; no status inference.
--   * *_yuan columns are yuan (DECIMAL 18,2); *_cent columns are cents (BIGINT).
--     The two representations must never be added together.
--   * There is no payment transaction id in the source payload, so this table has no
--     such column at all. Do not backfill it with order_id.
--
-- Nullable columns express "the source payload did not provide this field".
-- They must stay byte-identical with OdsMeituanOrderRow.SCHEMA: any drift makes both
-- DorisPhysicalOutputVerifier and DorisMeituanOrderPhysicalReader reject the row.
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_meituan_order (
    task_id                     VARCHAR(128) NOT NULL,
    attempt_id                  VARCHAR(128) NOT NULL,
    fencing_token               BIGINT NOT NULL,
    claim_generation            BIGINT NOT NULL,
    callback_type               VARCHAR(16) NOT NULL,
    order_id                    VARCHAR(128) NOT NULL,
    source_app_id               VARCHAR(64) NOT NULL,
    poi_code                    VARCHAR(64) NOT NULL,
    poi_name                    VARCHAR(256) NULL,
    raw_status                  VARCHAR(16) NOT NULL,
    raw_pay_type                VARCHAR(16) NOT NULL,
    total_amount_yuan           DECIMAL(18, 2) NOT NULL,
    original_amount_yuan        DECIMAL(18, 2) NOT NULL,
    shipping_fee_yuan           DECIMAL(18, 2) NOT NULL,
    online_payment_cent         BIGINT NULL,
    poi_receive_cent            BIGINT NULL,
    logistics_fee_cent          BIGINT NULL,
    platform_service_fee_cent   BIGINT NULL,
    item_count                  INT NOT NULL,
    order_created_at            VARCHAR(32) NOT NULL,
    source_event_at             VARCHAR(32) NOT NULL,
    source_updated_at           VARCHAR(32) NULL,
    input_ref                   VARCHAR(512) NOT NULL,
    input_version               VARCHAR(256) NOT NULL,
    input_content_type          VARCHAR(128) NOT NULL,
    raw_payload_sha256          CHAR(64) NOT NULL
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
