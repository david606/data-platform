-- 富友退款来源事实。必须引用已发布原支付 Claim。order_no 仅为弱关联原文。
CREATE TABLE IF NOT EXISTS data_platform_poc.dwd_fuiou_refund_source (
    task_id                      VARCHAR(128) NOT NULL COMMENT 'Worker Claim task_id',
    attempt_id                   VARCHAR(128) NOT NULL COMMENT 'Worker Claim attempt_id',
    fencing_token                BIGINT NOT NULL COMMENT 'Worker Claim fencing_token',
    claim_generation             BIGINT NOT NULL COMMENT 'Worker Claim claim_generation',
    pay_ssn                      VARCHAR(128) NOT NULL COMMENT '退款事件流水 paySsn',
    pay_tm                       VARCHAR(32) NOT NULL COMMENT '来源支付时间原文',
    mchnt_cd                     VARCHAR(64) NOT NULL COMMENT '来源商户号',
    pay_state                    VARCHAR(16) NOT NULL COMMENT '来源状态，本表仅保存 2',
    source_pay_ssn               VARCHAR(128) NOT NULL COMMENT '原支付流水，必须在已发布支付 ODS 中存在',
    refund_tm                    VARCHAR(32) NOT NULL COMMENT '来源退款时间原文',
    refund_amt                   VARCHAR(32) NOT NULL COMMENT '来源退款金额原文，不是到账事实',
    fy_settle                    VARCHAR(8) NOT NULL COMMENT '来源 fySettle 文本',
    pay_amt                      VARCHAR(32) NOT NULL COMMENT '来源 payAmt 原文',
    order_no                     VARCHAR(128) NOT NULL COMMENT '来源订单号原文。弱关联，不可靠',
    order_association_kind       VARCHAR(32) NOT NULL COMMENT '固定 WEAK_ORDER_NO',
    original_dataset_version_id  VARCHAR(128) NOT NULL COMMENT '原支付已发布 Dataset Version',
    original_task_id             VARCHAR(128) NOT NULL COMMENT '原支付 ODS Claim task_id',
    original_attempt_id          VARCHAR(128) NOT NULL COMMENT '原支付 ODS Claim attempt_id',
    original_fencing_token       VARCHAR(32) NOT NULL COMMENT '原支付 ODS Claim fencing_token',
    original_claim_generation    VARCHAR(32) NOT NULL COMMENT '原支付 ODS Claim claim_generation',
    original_content_digest      CHAR(64) NOT NULL COMMENT '原支付 ODS 行内容摘要',
    source_input_ref             VARCHAR(512) NOT NULL COMMENT '输入引用',
    source_input_version         VARCHAR(256) NOT NULL COMMENT '输入版本',
    source_raw_payload_sha256    CHAR(64) NOT NULL COMMENT '输入摘要'
)
UNIQUE KEY (task_id, attempt_id, fencing_token, claim_generation)
COMMENT '富友退款来源事实。必须验证已发布原支付，不是资金到账。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
