-- MTX 数据平台 V2 ODS 富友支付推送观察表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储富友 POST /payment/store-push 支付推送的观察事实。
-- 它不是支付事实账本，也不是订单推送：
--   * 每一次验签通过的支付推送写入一行。
--   * pay_ssn 保存报文 paySsn，作为事件唯一键。
--   * pay_state 保存报文 payState 原文，不认定到账或清算。
--   * source_pay_ssn 允许空串（成功样本）或原支付流水（退款样本）。
--   * fy_settle 保存 JSON boolean 的 true/false 文本。
--   * 不生成支付事实、退款事实或订单关联。
--
-- 可空列必须与 OdsFuiouPaymentPushRow.SCHEMA 保持字节级一致。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_fuiou_payment_push (
    task_id                 VARCHAR(128) NOT NULL COMMENT 'Worker 任务 ID，Claim 四元组之一。用于隔离不同任务的物理行',
    attempt_id              VARCHAR(128) NOT NULL COMMENT '执行尝试 ID，Claim 四元组之一。同一任务重试产生不同的 attempt',
    fencing_token           BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0',
    claim_generation        BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0',
    pay_ssn                 VARCHAR(128) NOT NULL COMMENT '来源支付流水号，取报文 paySsn。事件唯一键。示例：REDACTED_PAY_SSN。用于按支付流水号精确查询',
    pay_tm                  VARCHAR(32) NOT NULL COMMENT '来源支付时间原文，取报文 payTm，格式 yyyy-MM-dd HH:mm:ss。示例：2026-01-01 12:00:00。不换算业务完成事实',
    mchnt_cd                VARCHAR(64) NOT NULL COMMENT '来源商户号，取报文 mchntCd，用于选择验签配置。示例：REDACTED_MCHNT',
    pay_state               VARCHAR(16) NOT NULL COMMENT '来源支付状态原文，取报文 payState。已见表 1（支付成功）与 2（退款），不穷尽全部历史取值，不映射到账事实',
    source_pay_ssn          VARCHAR(128) NULL COMMENT '来源原支付流水，取报文 sourcePaySsn。成功样本可为空串，退款样本为原支付流水。空串在本列可规范为 NULL',
    refund_tm               VARCHAR(32) NULL COMMENT '来源退款时间原文，取报文 refundTm。成功样本无此键',
    refund_amt              VARCHAR(32) NULL COMMENT '来源退款金额原文，取报文 refundAmt。成功样本无此键。单位未确认，不解释为退款资金事实',
    fy_settle               VARCHAR(8) NOT NULL COMMENT '来源 fySettle JSON boolean 的文本 true/false。不解释为清算完成',
    acnt_no_info_list       VARCHAR(4096) NOT NULL COMMENT '来源结算账户列表 JSON 原文，取报文 acntNoInfoList 嵌套结构',
    pay_amt                 VARCHAR(32) NOT NULL COMMENT '来源支付金额原文，取报文 payAmt。单位未确认',
    order_no                VARCHAR(128) NOT NULL COMMENT '来源订单号原文，取报文 orderNo。生产 JSON 中为 number，本列按十进制文本保存。不用于订单关联',
    raw_json                VARCHAR(8192) NOT NULL COMMENT '去掉 keySign 后的支付报文 JSON 文本，保留原始嵌套结构',
    input_ref               VARCHAR(512) NOT NULL COMMENT '原始报文引用标识，格式为 ingestion-record/{ingestionId}/raw-payload',
    input_version           VARCHAR(256) NOT NULL COMMENT '原始报文内容 SHA-256（64 位小写十六进制）',
    input_content_type      VARCHAR(128) NOT NULL COMMENT '原始报文 MIME 类型，必须为 JSON 类型',
    raw_payload_sha256      CHAR(64) NOT NULL COMMENT 'Ingestion 映射报文 SHA-256（64 位小写十六进制）'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '富友支付推送 ODS 观察表。一行对应一次 POST /payment/store-push；保留 payState 原始值，不生成支付事实，不关联订单推送。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
