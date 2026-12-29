-- MTX 数据平台 V2 ODS 京东 newOrder 观察表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储京东 POST /jd/djsw/newOrder 回调的观察事实。
-- 它不是订单事实层，也不是配送/售后：
--   * 每一次验签通过的 newOrder 写入一行。
--   * bill_id 保存报文 billId 原文。
--   * source_status 保存报文 statusId 原文，不映射平台订单状态。
--   * source_timestamp 保存报文 timestamp 原文（uuuu-MM-dd HH:mm:ss）。
--   * 不生成订单事实，不做主动查询。
--
-- 可空列必须与 OdsJdNewOrderRow.SCHEMA 保持字节级一致（本表无业务可空列）。
-- 下方列注释仅为元数据，不参与 schemaDigest、contentDigest 或 Manifest 校验。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_jd_new_order (
    task_id                 VARCHAR(128) NOT NULL COMMENT 'Worker 任务 ID，Claim 四元组之一。示例：dorisjdneworder1a2b。用于隔离不同任务的物理行',
    attempt_id              VARCHAR(128) NOT NULL COMMENT '执行尝试 ID，Claim 四元组之一。示例：attempt-jd-new-order-1。同一任务重试产生不同的 attempt',
    fencing_token           BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1。用于拒绝过期 Claim 的写入',
    claim_generation        BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。与 fencing_token 共同保证写入幂等',
    bill_id                 VARCHAR(128) NOT NULL COMMENT '来源订单号，取 newOrder 报文 billId。示例：JD20261229001。用于按订单号精确查询',
    source_status           VARCHAR(32) NOT NULL COMMENT '来源状态原文，取报文 statusId。旧系统 newOrder 合同码为 32000。本列不映射平台订单状态。示例：32000',
    source_timestamp        VARCHAR(32) NOT NULL COMMENT '来源时间原文，取报文 timestamp。旧系统合同格式为 uuuu-MM-dd HH:mm:ss。示例：2026-09-01 18:29:58',
    message_type            VARCHAR(64) NOT NULL COMMENT '来源消息类型。本表只保存 newOrder，其它类型不得写入。示例：newOrder',
    app_key                 VARCHAR(64) NOT NULL COMMENT '来源应用标识，取 form app_key。示例：jd-test-app-key',
    encrypted               VARCHAR(8) NOT NULL COMMENT '本次回调是否使用 encrypt_jd_param_json。true 表示 AES 解密后验签，false 表示明文 jd_param_json。示例：false',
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
COMMENT '京东 newOrder ODS 观察表。一行对应一次 POST /jd/djsw/newOrder；保留 billId/statusId/timestamp 原文，不映射订单状态，不做主动查询。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
