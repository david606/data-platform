-- MTX 数据平台 V2 ODS 京东外卖订单详情主动查询观察表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储由 newOrder 触发的 order/es/query 查询观察。
-- 它不是 newOrder 回调原文，也不覆盖 ods_jd_new_order。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_jd_order_detail_query (
    task_id                   VARCHAR(128) NOT NULL COMMENT '查询任务 Worker 任务 ID，Claim 四元组之一，也是查询任务标识',
    attempt_id                VARCHAR(128) NOT NULL COMMENT '查询任务执行尝试 ID，Claim 四元组之一。同一任务重试产生不同的 attempt',
    fencing_token             BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0',
    claim_generation          BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0',
    order_id                  VARCHAR(128) NOT NULL COMMENT '查询订单号，取触发 newOrder 的 billId。按订单号精确查询',
    trigger_source_event_id   VARCHAR(128) NOT NULL COMMENT '触发本次查询的 newOrder 入站 sourceEventId，等于 form sign',
    trigger_request_id        VARCHAR(128) NOT NULL COMMENT '触发 newOrder 的报文 timestamp 原文，用于追溯同一次来源通知',
    source_app_key            VARCHAR(64) NOT NULL COMMENT '来源应用标识，取 newOrder form app_key',
    query_action              VARCHAR(64) NOT NULL COMMENT '出站查询动作。本表只保存 orderEsQuery，对应旧系统 order/es/query',
    queried_at                VARCHAR(32) NOT NULL COMMENT 'Worker 实际发起查询的时间，ISO-8601 UTC 文本',
    query_http_status         VARCHAR(16) NOT NULL COMMENT 'order/es/query HTTP 状态码文本。成功路径为 200',
    query_response_json       VARCHAR(65533) NOT NULL COMMENT 'order/es/query 响应原文 JSON。不解析为订单状态、金额或商品列',
    query_response_sha256     CHAR(64) NOT NULL COMMENT 'query_response_json UTF-8 字节的 SHA-256（64 位小写十六进制）',
    input_ref                 VARCHAR(512) NOT NULL COMMENT '查询任务输入引用，格式为 ingestion-record/{ingestionId}/raw-payload',
    input_version             VARCHAR(256) NOT NULL COMMENT '查询任务输入内容 SHA-256（64 位小写十六进制）',
    input_content_type        VARCHAR(128) NOT NULL COMMENT '查询任务输入 MIME 类型，必须为 JSON',
    raw_payload_sha256        CHAR(64) NOT NULL COMMENT '查询任务输入报文 SHA-256（64 位小写十六进制）'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '京东外卖订单详情主动查询 ODS。一行对应一次成功的 order/es/query；不覆盖 newOrder 观察表，不推导订单状态。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
