-- MTX 数据平台 V2 ODS 美团非接单配送观察表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储美团外卖「订单配送状态推送【非接单场景】」（官方 440）中的来源观察事实。
-- 它不是履约状态机，也不是配送员档案：
--   * 每一条回调写入一行。同一 order_id 的多次配送状态是多次独立观察。
--   * raw_logistics_status 逐字保留来源 logistics_status。不得映射为标准履约状态。
--   * 官方 440 页列出 5/10/15/20/40/100；已发布样本还出现过 0/200。未知取值仍原样保留。
--   * logistics_code 按字符串保存并保留前导零。官方非必填，缺失或空串落 NULL。
--   * 不保存骑手姓名、手机号、手机号后四位或骑手 userid。
--
-- 可空列必须与 OdsMeituanDeliveryRow.SCHEMA 保持字节级一致。
-- 下方列注释仅为元数据，不参与 schemaDigest、contentDigest 或 Manifest 校验。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_meituan_delivery (
    task_id                 VARCHAR(128) NOT NULL COMMENT 'Worker 任务 ID，Claim 四元组之一。示例：dorismeituandelivery1a2b3c4d。用于隔离不同任务的物理行',
    attempt_id              VARCHAR(128) NOT NULL COMMENT '执行尝试 ID，Claim 四元组之一。示例：attempt-meituan-delivery-1。同一任务重试产生不同的 attempt',
    fencing_token           BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1。用于拒绝过期 Claim 的写入',
    claim_generation        BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。与 fencing_token 共同保证写入幂等',
    callback_type           VARCHAR(16) NOT NULL COMMENT '官方回调编号。本表仅保存 440（非接单配送状态推送）。示例：440',
    order_id                VARCHAR(128) NOT NULL COMMENT '来源订单号，配送观察关联的订单标识。示例：9000000000000000006。缺失时整条拒绝',
    source_app_id           VARCHAR(64) NOT NULL COMMENT '来源应用 ID，标识接入方。示例：10001',
    poi_code                VARCHAR(64) NOT NULL COMMENT '门店编码，来源字段 app_poi_code。示例：2000005',
    raw_logistics_status    VARCHAR(16) NOT NULL COMMENT '来源 logistics_status 原文，不映射标准履约状态。官方列出 5 已分配骑手、10 骑手已接单、15 骑手已到店、20 骑手已取餐、40 订单已送达、100 商家取消配送；样本还出现过 0 与 200。未知取值仍原样保留。示例：20',
    logistics_code          VARCHAR(32) NULL COMMENT '来源 logistics_code 原文，订单配送方式编码，按字符串保留前导零。官方非必填，缺失或空串落 NULL，NULL 不是默认配送方式。样本示例：2002',
    logistics_status_at     VARCHAR(32) NOT NULL COMMENT '该配送状态对应的时间，来源字段 time（Unix 秒）规范化为 ISO-8601 UTC 文本。用 VARCHAR 存储以避免 DATETIME 经 JDBC 往返时按会话时区重新格式化。示例：2026-12-06T06:43:30Z',
    source_event_at         VARCHAR(32) NOT NULL COMMENT '来源推送时间，来源字段 timestamp（Unix 秒）规范化为 ISO-8601 UTC 文本。示例：2026-12-06T06:43:30Z',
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
COMMENT '美团非接单配送 ODS 观察表。一行对应一次来源 440 回调，保存 order_id、来源标识、logistics_status 原文与事件时间。不映射标准履约状态，不保存配送员个人信息。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
