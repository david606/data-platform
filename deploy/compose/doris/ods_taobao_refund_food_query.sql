-- MTX 数据平台 V2 ODS 淘宝闪购退款商品累计查询观察表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储由退款通知 33/35/39 触发、且已核对同订单 217 锚点后的
-- queryRefundFoodInfos 累计快照观察。
--   * 不是逐笔退款事实，不推导退款与支付关联。
--   * order_id 来自退款通知 message.orderId，不是 217 的 message.id 规则。
--   * order_anchor_source_event_id 关联同订单已持久化的 217 入站事件。
--   * goods_list_json 保存响应中的 goodsList 原文节点，不拆业务列。
--
-- 可空列必须与 OdsTaobaoRefundFoodQueryRow.SCHEMA 保持字节级一致。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_taobao_refund_food_query (
    task_id                        VARCHAR(128) NOT NULL COMMENT '查询任务 Worker 任务 ID，Claim 四元组之一，也是查询任务标识。示例：doristaobaorefund1a2b',
    attempt_id                     VARCHAR(128) NOT NULL COMMENT '查询任务执行尝试 ID，Claim 四元组之一。示例：attempt-taobao-refund-1。同一任务重试产生不同的 attempt',
    fencing_token                  BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1。用于拒绝过期 Claim 的写入',
    claim_generation               BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。与 fencing_token 共同保证写入幂等',
    order_id                       VARCHAR(128) NOT NULL COMMENT '来源订单号，取退款通知 message.orderId。示例：8097180360010136914。不得使用 217 的 message.id 规则',
    trigger_notify_type            VARCHAR(16) NOT NULL COMMENT '触发本次查询的淘宝通知类型。第一阶段仅 33/35/39。示例：33',
    trigger_source_event_id        VARCHAR(128) NOT NULL COMMENT '触发本次查询的退款通知 sourceEventId，格式为 {orderId}:{type}:{timestamp}。用于幂等与追溯，禁止推断为淘宝官方字段',
    order_anchor_source_event_id   VARCHAR(128) NOT NULL COMMENT '同订单已持久化 217 观察的 sourceEventId，格式为 {orderId}:217:{timestamp}。无此锚点时不得写入本表',
    trigger_request_id             VARCHAR(128) NOT NULL COMMENT '触发退款回调外层 requestId。示例：third-33。用于追溯同一次来源通知',
    source_app_id                  VARCHAR(64) NOT NULL COMMENT '来源应用 ID，取退款通知外层 appId。示例：10001',
    query_action                   VARCHAR(64) NOT NULL COMMENT '出站查询动作。本表只保存 queryRefundFoodInfos，对应旧系统退款商品累计查询',
    query_result_seq               BIGINT NOT NULL COMMENT '同一 Claim 内的查询结果序号。当前每次成功查询写入 1 行，固定为 1。不是逐笔退款序号',
    queried_at                     VARCHAR(32) NOT NULL COMMENT 'Worker 实际发起 queryRefundFoodInfos 的时间，ISO-8601 UTC 文本。示例：2026-12-29T08:00:00Z',
    query_http_status              VARCHAR(16) NOT NULL COMMENT 'queryRefundFoodInfos HTTP 状态码文本。成功路径为 200。示例：200',
    goods_list_json                VARCHAR(65533) NOT NULL COMMENT '查询响应中 goodsList 节点的原文 JSON。节点缺失时为 []。不拆 uniqueId/金额等业务列，不推导逐笔退款事实',
    query_response_json            VARCHAR(65533) NOT NULL COMMENT 'queryRefundFoodInfos 响应原文 JSON。整包保留，不覆盖 goods_list_json',
    result_summary                 VARCHAR(256) NOT NULL COMMENT '结果摘要，仅描述 HTTP 状态与 goodsList 节点形态/元素个数。示例：httpStatus=200;goodsListPresent=true;goodsListSize=1。不含金额口径',
    query_response_sha256          CHAR(64) NOT NULL COMMENT 'query_response_json UTF-8 字节的 SHA-256（64 位小写十六进制），用于内容完整性校验',
    input_ref                      VARCHAR(512) NOT NULL COMMENT '查询任务输入引用，格式为 ingestion-record/{ingestionId}/raw-payload，指向独立退款查询入站记录',
    input_version                  VARCHAR(256) NOT NULL COMMENT '查询任务输入内容 SHA-256（64 位小写十六进制），读取时用于校验内容未漂移',
    input_content_type             VARCHAR(128) NOT NULL COMMENT '查询任务输入 MIME 类型，必须为 JSON。示例：application/json',
    raw_payload_sha256             CHAR(64) NOT NULL COMMENT '查询任务输入报文 SHA-256（64 位小写十六进制），基于未重新序列化的原始字节计算'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '淘宝闪购退款商品累计查询 ODS。一行对应一次成功的 queryRefundFoodInfos；需 217 锚点；不推导逐笔退款。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
