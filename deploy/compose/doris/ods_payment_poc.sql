-- MTX 数据平台 V2 ODS 支付观测 POC 表，独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储的是「支付观测」，不是支付交易。
-- 美团外卖订单回调不携带支付交易号；pay_type 只表示货到付款还是在线支付。
-- 不得把 amount 当作已对账的收款金额。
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
