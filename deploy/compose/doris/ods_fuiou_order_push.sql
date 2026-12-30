-- MTX 数据平台 V2 ODS 富友订单推送观察表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储富友 POST /order/store-push 订单推送的观察事实。
-- 它不是堂食 ODS，也不是支付推送账本：
--   * 每一次验签通过且 pushType 为 1 或 3 的订单推送写入一行。
--   * order_type 保存报文原始值（生产可见 01/02/03），不映射堂食、外卖或收银。
--   * 金额与时间保存来源数字原文，不换算单位或纪元。
--   * 不复制完整 structured.order，不保存联系人/会员/商品明细。
--
-- 可空列必须与 OdsFuiouOrderPushRow.SCHEMA 保持字节级一致（本表无业务可空列）。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_fuiou_order_push (
    task_id                 VARCHAR(128) NOT NULL COMMENT 'Worker 任务 ID，Claim 四元组之一。示例：dorisfuiouorderpush1a2b。用于隔离不同任务的物理行',
    attempt_id              VARCHAR(128) NOT NULL COMMENT '执行尝试 ID，Claim 四元组之一。示例：attempt-fuiou-order-push-1。同一任务重试产生不同的 attempt',
    fencing_token           BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1。用于拒绝过期 Claim 的写入',
    claim_generation        BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。与 fencing_token 共同保证写入幂等',
    order_no                VARCHAR(128) NOT NULL COMMENT '来源订单号，取订单推送报文 orderNo。生产 JSON 中为 number，本列按十进制文本保存。示例：1000000001。用于按订单号精确查询',
    order_type              VARCHAR(16) NOT NULL COMMENT '来源订单类型原始值，取报文 orderType。生产可见 01/02/03。本列不映射堂食、外卖或收银。示例：01',
    push_type               VARCHAR(16) NOT NULL COMMENT '来源推送类型原始值，取报文 pushType。旧系统只接受 1（支付成功类）和 3（退款类）。示例：1',
    rec_upd_tm              VARCHAR(32) NOT NULL COMMENT '来源更新时间原文，取报文 recUpdTm 的数字文本。PE-43 未见已核对的 Unix 纪元，因此不换算。示例：1798443730000',
    mchnt_cd                VARCHAR(64) NOT NULL COMMENT '来源商户号，取报文 mchntCd。示例：REDACTEDMCHNT',
    shop_id                 VARCHAR(128) NOT NULL COMMENT '来源门店号原文，取报文 shopId。生产 JSON 中为 number，本列按十进制文本保存，不转换。示例：0',
    order_state             VARCHAR(16) NOT NULL COMMENT '来源订单状态原文，取报文 orderState。不标准化为统一订单状态。示例：03',
    order_amt               VARCHAR(64) NOT NULL COMMENT '来源订单金额原文，取报文 orderAmt 的数字文本。金额单位 UNCONFIRMED，不换算。示例：2750',
    pay_amt                 VARCHAR(64) NOT NULL COMMENT '来源支付金额原文，取报文 payAmt 的数字文本。金额单位 UNCONFIRMED，不换算。示例：2750',
    crt_tm                  VARCHAR(32) NOT NULL COMMENT '来源创建时间原文，取报文 crtTm 的数字文本。时间纪元 UNCONFIRMED，不换算。示例：1798443729000',
    channel_type            VARCHAR(16) NOT NULL COMMENT '来源渠道类型原文，取报文 channelType。不映射堂食外卖收银。示例：00',
    pay_ssn                 VARCHAR(128) NOT NULL COMMENT '来源支付流水号原文，取报文 paySsn。本阶段只保存候选订单头所需字段，不关联支付推送。示例：REDACTED',
    input_ref               VARCHAR(512) NOT NULL COMMENT '原始报文引用标识，格式为 ingestion-record/{ingestionId}/raw-payload，用于追溯到 ingestion 留存的映射后报文',
    input_version           VARCHAR(256) NOT NULL COMMENT '原始报文的版本标识，实际保存原始内容 SHA-256（64 位小写十六进制），读取时用于校验内容未漂移，不是业务版本号',
    input_content_type      VARCHAR(128) NOT NULL COMMENT '原始报文 MIME 类型，必须为 JSON 类型。示例：application/json',
    raw_payload_sha256      CHAR(64) NOT NULL COMMENT 'Ingestion 映射报文 SHA-256（64 位小写十六进制），基于未重新序列化的字节计算，用于内容完整性校验'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '富友订单推送 ODS 观察表。一行对应一次 POST /order/store-push；保留 orderType=01/02/03 原始值，不映射堂食外卖收银，不合并支付推送。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
