-- MTX 数据平台 V2 ODS 淘宝闪购 217 订单生效观察表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储淘宝闪购 type=217「订单生效，店铺可以看到新订单」通知的观察事实。
-- 它不是订单状态机，也不是订单详情账本：
--   * 每一条有效 217 回调写入一行。
--   * 订单号取 message.id，不取 message.orderId。
--   * shop_id 来自 message.shopId；旧接入层不把它列为 217 必填，缺失落 NULL。
--   * 不推导订单状态，不补查订单详情，不生成支付或商品事实。
--
-- 可空列必须与 OdsTaobaoShangouOrderRow.SCHEMA 保持字节级一致。
-- 下方列注释仅为元数据，不参与 schemaDigest、contentDigest 或 Manifest 校验。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_taobao_shangou_order (
    task_id                 VARCHAR(128) NOT NULL COMMENT 'Worker 任务 ID，Claim 四元组之一。示例：doristaobaoshangou1a2b3c4d。用于隔离不同任务的物理行',
    attempt_id              VARCHAR(128) NOT NULL COMMENT '执行尝试 ID，Claim 四元组之一。示例：attempt-taobao-shangou-1。同一任务重试产生不同的 attempt',
    fencing_token           BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1。用于拒绝过期 Claim 的写入',
    claim_generation        BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。与 fencing_token 共同保证写入幂等',
    callback_type           VARCHAR(16) NOT NULL COMMENT '淘宝回调类型码。本表只保存 217（订单生效）。示例：217',
    order_id                VARCHAR(128) NOT NULL COMMENT '来源订单号，取 217 报文 message.id。示例：8097180360010136914。缺失时整条拒绝',
    source_app_id           VARCHAR(64) NOT NULL COMMENT '来源应用 ID，外层字段 appId。示例：10001',
    shop_id                 VARCHAR(64) NULL COMMENT '来源门店 ID，取 message.shopId。旧接入层不把它列为 217 必填，缺失落 NULL，NULL 不是默认门店。示例：S2',
    request_id              VARCHAR(128) NOT NULL COMMENT '淘宝请求 ID，外层字段 requestId。示例：third-217',
    source_event_at         VARCHAR(32) NOT NULL COMMENT '来源推送时间，外层字段 timestamp。小于 10000000000 按 Unix 秒，否则按毫秒，规范化为 ISO-8601 UTC 文本。示例：1970-01-01T00:16:40Z',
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
COMMENT '淘宝闪购 217 订单生效 ODS 观察表。一行对应一次来源 217 回调；不推导订单状态，不补查订单详情。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
