-- MTX 数据平台 V2 ODS 美团出餐观察表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储美团外卖「推送订单出餐状态」（官方 855）与「推送订单出餐完成通知」
-- （官方 969）中的来源观察事实。它不是履约状态机，也不是出餐完成时间账本：
--   * 每一条回调写入一行。同一 order_id 的 855 与 969 是两次独立观察，不得合并。
--   * food_done_status / on_time_status 逐字保留 855 原文。官方列出 1 待出餐、2 已出餐、
--     3 未出餐，以及 0 超时、1 未超时、2 未上报出餐；本表不映射标准履约状态。
--   * not_on_time_reason_type 按样本证据可空：四份 855 样本中三份为空串、一份为 1。
--     空串落 NULL，NULL 不是原因类型 0。
--   * meal_updated_at 来自 855 的 update_time，暂按可空字段保留来源信息。
--   * raw_source / wm_order_id_view 只保存 969 已证实字段原文。source=0 的语义未经证实，
--     不得枚举映射，也不得把 969 当成 855 的完成态。
--
-- 可空列必须与 OdsMeituanMealRow.SCHEMA 保持字节级一致。
-- 下方列注释仅为元数据，不参与 schemaDigest、contentDigest 或 Manifest 校验。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_meituan_meal (
    task_id                 VARCHAR(128) NOT NULL COMMENT 'Worker 任务 ID，Claim 四元组之一。示例：dorismeituanmeal1a2b3c4d。用于隔离不同任务的物理行',
    attempt_id              VARCHAR(128) NOT NULL COMMENT '执行尝试 ID，Claim 四元组之一。示例：attempt-meituan-meal-1。同一任务重试产生不同的 attempt',
    fencing_token           BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1。用于拒绝过期 Claim 的写入',
    claim_generation        BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。与 fencing_token 共同保证写入幂等',
    callback_type           VARCHAR(16) NOT NULL COMMENT '官方回调编号。本表保存 855（出餐考核）或 969（出餐完成）。示例：855。同一订单的 855 与 969 必须是不同行',
    order_id                VARCHAR(128) NOT NULL COMMENT '来源订单号，出餐观察关联的订单标识。示例：9000000000000000007。缺失时整条拒绝',
    source_app_id           VARCHAR(64) NOT NULL COMMENT '来源应用 ID，标识接入方。示例：10001',
    poi_code                VARCHAR(64) NOT NULL COMMENT '门店编码，来源字段 app_poi_code。示例：2000007',
    food_done_status        VARCHAR(16) NULL COMMENT '855 来源 food_done_status 原文，不映射标准履约状态。官方列出 1 待出餐、2 已出餐、3 未出餐。969 行此列为 NULL。示例：1',
    on_time_status          VARCHAR(16) NULL COMMENT '855 来源 on_time_status 原文，不映射标准准时状态。官方列出 0 超时、1 未超时、2 未上报出餐。969 行此列为 NULL。示例：2',
    not_on_time_reason_type VARCHAR(32) NULL COMMENT '855 来源 not_on_time_reason_type 原文。四份样本中三份为空串、一份为 1，空串落 NULL；NULL 不是原因类型 0。969 行此列为 NULL。示例：1',
    meal_updated_at         VARCHAR(32) NULL COMMENT '855 来源 update_time（Unix 秒）规范化为 ISO-8601 UTC 文本。暂按可空字段保留来源信息，缺失不补默认时间。969 行此列为 NULL。示例：2026-12-06T06:43:31Z',
    raw_source              VARCHAR(16) NULL COMMENT '969 来源 source 原文。样本值为 0，语义未经官方页摘录证实，不得枚举映射。855 行此列为 NULL。示例：0',
    wm_order_id_view        VARCHAR(128) NULL COMMENT '969 来源 wm_order_id_view 原文，已证实存在于出餐完成样本。855 行此列为 NULL。示例：900000000000000009',
    source_event_at         VARCHAR(32) NOT NULL COMMENT '来源推送时间，来源字段 timestamp（Unix 秒）规范化为 ISO-8601 UTC 文本。示例：2026-12-06T06:43:32Z',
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
COMMENT '美团出餐 ODS 观察表。一行对应一次来源 855 或 969 回调；两类通知独立保存，不合并履约状态，不伪造出餐完成时间。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
