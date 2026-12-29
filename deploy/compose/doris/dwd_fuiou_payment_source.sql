-- 富友支付来源事实。payState=1 观察，不是清算到账。order_no 仅为弱关联原文。
CREATE TABLE IF NOT EXISTS data_platform_poc.dwd_fuiou_payment_source (
    task_id                      VARCHAR(128) NOT NULL COMMENT 'Worker Claim task_id',
    attempt_id                   VARCHAR(128) NOT NULL COMMENT 'Worker Claim attempt_id',
    fencing_token                BIGINT NOT NULL COMMENT 'Worker Claim fencing_token',
    claim_generation             BIGINT NOT NULL COMMENT 'Worker Claim claim_generation',
    pay_ssn                      VARCHAR(128) NOT NULL COMMENT '来源支付流水 paySsn',
    pay_tm                       VARCHAR(32) NOT NULL COMMENT '来源支付时间原文',
    mchnt_cd                     VARCHAR(64) NOT NULL COMMENT '来源商户号',
    pay_state                    VARCHAR(16) NOT NULL COMMENT '来源支付状态，本表仅保存 1，不解释为到账',
    fy_settle                    VARCHAR(8) NOT NULL COMMENT '来源 fySettle 的 true/false 文本，不是清算完成',
    pay_amt                      VARCHAR(32) NOT NULL COMMENT '来源支付金额原文，单位未确认',
    order_no                     VARCHAR(128) NOT NULL COMMENT '来源订单号原文。弱关联，不可靠',
    order_association_kind       VARCHAR(32) NOT NULL COMMENT '固定 WEAK_ORDER_NO',
    source_input_ref             VARCHAR(512) NOT NULL COMMENT '输入引用',
    source_input_version         VARCHAR(256) NOT NULL COMMENT '输入版本',
    source_raw_payload_sha256    CHAR(64) NOT NULL COMMENT '输入摘要'
)
UNIQUE KEY (task_id, attempt_id, fencing_token, claim_generation)
COMMENT '富友支付来源事实。不是清算到账，不是统一支付模型。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
