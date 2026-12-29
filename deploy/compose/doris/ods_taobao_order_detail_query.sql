-- MTX 数据平台 V2 ODS 淘宝闪购订单详情主动查询观察表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储由 217 订单生效事件触发的 OrderService.getOrder 查询观察。
-- 它不是 217 回调原文，也不覆盖 ods_taobao_shangou_order：
--   * 每一条有效查询任务成功写入一行。
--   * order_id 来自触发 217 的 message.id。
--   * trigger_source_event_id 关联该次 217 入站事件。
--   * task_id 是查询任务标识。
--   * query_response_json 保存 getOrder 响应原文，不拆未核验的淘宝业务字段。
--
-- 可空列必须与 OdsTaobaoOrderDetailQueryRow.SCHEMA 保持字节级一致。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_taobao_order_detail_query (
    task_id                   VARCHAR(128) NOT NULL COMMENT '查询任务 Worker 任务 ID，Claim 四元组之一，也是查询任务标识。示例：doristaobaoquery1a2b3c4d',
    attempt_id                VARCHAR(128) NOT NULL COMMENT '查询任务执行尝试 ID，Claim 四元组之一。示例：attempt-taobao-query-1。同一任务重试产生不同的 attempt',
    fencing_token             BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1。用于拒绝过期 Claim 的写入',
    claim_generation          BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。与 fencing_token 共同保证写入幂等',
    order_id                  VARCHAR(128) NOT NULL COMMENT '来源订单号，取触发 217 事件的 message.id。示例：8097180360010136914',
    trigger_source_event_id   VARCHAR(128) NOT NULL COMMENT '触发本次查询的 217 入站 sourceEventId，格式为 {orderId}:217:{timestamp}。用于关联原始观察事件，禁止推断为淘宝官方字段',
    trigger_request_id        VARCHAR(128) NOT NULL COMMENT '触发 217 回调外层 requestId。示例：third-217。用于追溯同一次来源通知',
    source_app_id             VARCHAR(64) NOT NULL COMMENT '来源应用 ID，取 217 外层 appId。示例：10001',
    query_action              VARCHAR(64) NOT NULL COMMENT '出站查询动作。本表只保存 getOrder，对应旧系统 OrderService.getOrder',
    queried_at                VARCHAR(32) NOT NULL COMMENT 'Worker 实际发起 getOrder 的时间，ISO-8601 UTC 文本。示例：2026-12-29T06:00:00Z',
    query_http_status         VARCHAR(16) NOT NULL COMMENT 'getOrder HTTP 状态码文本。成功路径为 200。示例：200',
    query_response_json       VARCHAR(65533) NOT NULL COMMENT 'getOrder 响应原文 JSON。不解析为订单状态、金额或商品列，依据旧系统查询快照与接口原文保存',
    query_response_sha256     CHAR(64) NOT NULL COMMENT 'query_response_json UTF-8 字节的 SHA-256（64 位小写十六进制），用于内容完整性校验',
    input_ref                 VARCHAR(512) NOT NULL COMMENT '查询任务输入引用，格式为 ingestion-record/{ingestionId}/raw-payload，指向独立查询入站记录',
    input_version             VARCHAR(256) NOT NULL COMMENT '查询任务输入内容 SHA-256（64 位小写十六进制），读取时用于校验内容未漂移',
    input_content_type        VARCHAR(128) NOT NULL COMMENT '查询任务输入 MIME 类型，必须为 JSON。示例：application/json',
    raw_payload_sha256        CHAR(64) NOT NULL COMMENT '查询任务输入报文 SHA-256（64 位小写十六进制），基于未重新序列化的原始字节计算'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '淘宝闪购订单详情主动查询 ODS。一行对应一次成功的 getOrder；不覆盖 217 观察表，不推导订单状态。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
