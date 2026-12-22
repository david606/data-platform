-- dev 环境 Doris POC 表结构。
-- 用途：为 Platform Management / Worker Runtime / Data Service 提供 dev 物理读写表。
-- 1. 只在 data_platform_poc 库内建表，不触碰 __internal_schema / mysql / information_schema。
-- 2. 三张表统一 tag.location.default: 1，因为 dev BE 只有 3 台且为单副本开发集群。
-- 3. 表模型与代码中固定的 SQL 完全对应；改表必须同时改对应 Writer/Reader。
-- 4. 全部使用 IF NOT EXISTS，可安全重复执行。

CREATE DATABASE IF NOT EXISTS data_platform_poc;

-- 通用 Worker 输出表：一次 Worker Attempt 的原始输出。
-- 与 DorisWorkerOutputWriter / DorisPhysicalReader 中的固定 SQL 对应。
CREATE TABLE IF NOT EXISTS data_platform_poc.poc_events (
    task_id             VARCHAR(128) NOT NULL,
    attempt_id          VARCHAR(128) NOT NULL,
    fencing_token       BIGINT NOT NULL,
    claim_generation    BIGINT NOT NULL,
    output_content      TEXT NOT NULL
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

-- ODS Order POC 表：与 deploy/compose/doris/ods_order_poc.sql 保持一致。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_order_poc (
    task_id             VARCHAR(128) NOT NULL,
    attempt_id          VARCHAR(128) NOT NULL,
    fencing_token       BIGINT NOT NULL,
    claim_generation    BIGINT NOT NULL,
    order_id            VARCHAR(128) NOT NULL,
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

-- ODS Payment Observation POC 表：与 deploy/compose/doris/ods_payment_poc.sql 保持一致。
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

-- ODS Meituan Order example table: kept in sync with deploy/compose/doris/ods_meituan_order.sql.
-- Nullable columns express "source payload did not provide this field"; they must stay
-- byte-identical with OdsMeituanOrderRow.SCHEMA or verification/read will fail closed.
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
