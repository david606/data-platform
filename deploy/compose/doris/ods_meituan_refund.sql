-- MTX 数据平台 V2 ODS 美团代运营部分退款观察表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储美团外卖「代运营部分退款回调」中的来源观察事实。
-- 它不是退款账本，不是到账流水，也不是退款与原支付的关联：
--   * 每一条回调写入一行。同一 refund_id 的 part 与 agree 是两次独立观察。
--   * raw_notify_type 逐字保留来源 notify_type。agree 只表示来源同意，不是到账成功。
--   * raw_res_type 逐字保留来源 res_type，那是申请处理结果，不是到账状态。
--   * 来源报文没有支付交易号，因此本表根本没有该列。不得用 order_id / refund_id 回填。
--   * refund_amount_yuan 单位是元。来源 money 为空串时为 NULL，NULL 不等于 0。
--
-- 可空列必须与 OdsMeituanRefundRow.SCHEMA 保持字节级一致。
-- 下方列注释仅为元数据，不参与 schemaDigest、contentDigest 或 Manifest 校验。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_meituan_refund (
    task_id                 VARCHAR(128) NOT NULL COMMENT 'Worker 任务 ID，Claim 四元组之一。示例：dorismeituanrefund1a2b3c4d。用于隔离不同任务的物理行',
    attempt_id              VARCHAR(128) NOT NULL COMMENT '执行尝试 ID，Claim 四元组之一。示例：attempt-meituan-refund-1。同一任务重试产生不同的 attempt',
    fencing_token           BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1。用于拒绝过期 Claim 的写入',
    claim_generation        BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。与 fencing_token 共同保证写入幂等',
    callback_type           VARCHAR(16) NOT NULL COMMENT '回调路径类型。本表仅保存 refund（代运营部分退款回调路径）。它标识入口，不是 notify_type，也不是到账状态。示例：refund',
    refund_id               VARCHAR(128) NOT NULL COMMENT '来源退款申请单号，退款观察的业务键，不是支付交易号。示例：80000000001。缺失时整条拒绝。同一 refund_id 可因多次回调产生多行',
    order_id                VARCHAR(128) NOT NULL COMMENT '来源订单号，仅表示该退款观察关联的订单标识，不构成与原支付交易的关联。示例：9000000000000000012',
    source_app_id           VARCHAR(64) NOT NULL COMMENT '来源应用 ID，标识接入方。示例：10001',
    poi_code                VARCHAR(64) NOT NULL COMMENT '门店编码。示例：2000011',
    raw_notify_type         VARCHAR(32) NOT NULL COMMENT '来源 notify_type 原文。首期仅接入 part（部分退款发起）与 agree（来源同意）。agree 不是到账成功，不得映射为到账状态。示例：part',
    raw_res_type            VARCHAR(16) NOT NULL COMMENT '来源 res_type 原文，申请处理结果编码，不是到账状态。示例：2。不得据此判定退款已到账',
    refund_amount_yuan      DECIMAL(18, 2) NULL COMMENT '来源退款金额观察，单位元，来源字段 money，固定 2 位小数。官方写明优先商家应收，取不到时可能是用户侧金额或空串。空串落 NULL，NULL 不等于 0。示例：7.17。不能直接当用户实退',
    refund_created_at       VARCHAR(32) NOT NULL COMMENT '来源退款创建时间，来源字段 ctime（Unix 秒）规范化为 ISO-8601 UTC 文本。用 VARCHAR 存储以避免 DATETIME 经 JDBC 往返时按会话时区重新格式化。示例：2026-12-06T06:35:30Z',
    source_event_at         VARCHAR(32) NOT NULL COMMENT '来源事件时间，来源字段 timestamp（Unix 秒）规范化为 ISO-8601 UTC 文本。示例：2026-12-06T06:35:31Z',
    input_ref               VARCHAR(512) NOT NULL COMMENT '原始报文引用标识，格式为 ingestion-record/{ingestionId}/raw-payload，用于追溯到 ingestion 留存的原始回调报文',
    input_version           VARCHAR(256) NOT NULL COMMENT '原始报文的版本标识，实际保存原始内容 SHA-256（64 位小写十六进制），读取时用于校验内容未漂移，不是业务版本号',
    input_content_type      VARCHAR(128) NOT NULL COMMENT '原始报文 MIME 类型，必须为 JSON 类型。示例：application/json',
    raw_payload_sha256      CHAR(64) NOT NULL COMMENT '原始报文 SHA-256（64 位小写十六进制），基于未重新序列化的原始字节计算，用于内容完整性校验'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '美团代运营部分退款 ODS 观察表。一行对应一次来源退款回调，保存 refund_id、order_id、notify_type 原文、金额与时间等观察事实。agree 只表示来源同意，不是到账成功；本表不保存支付交易号、到账状态或退款与原支付的关联。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
