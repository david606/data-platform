-- MTX 数据平台 V2 ODS 美团订单表（Developer Edition 示例），独立隔离。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
-- 一条物理行只属于一个不可变的 Worker Claim 身份。
--
-- 业务语义：本表存储美团外卖「非接单订单状态回调」（441）中的来源订单事实。
-- 它既不是标准订单模型，也不是支付交易：
--   * raw_status / raw_pay_type 逐字保留来源取值，不做状态推断。
--   * *_yuan 列的单位是元（DECIMAL 18,2）；*_cent 列的单位是分（BIGINT）。
--     两种表示绝不可相加。
--   * 来源报文中没有支付交易号，因此本表根本没有该列。不得用 order_id 回填。
--
-- 可空列表示「来源报文未提供该字段」。
-- 这些列必须与 OdsMeituanOrderRow.SCHEMA 保持字节级一致：一旦发生漂移，
-- DorisPhysicalOutputVerifier 与 DorisMeituanOrderPhysicalReader 都会拒绝该行。
--
-- 下方列注释仅为元数据，不参与 schemaDigest、contentDigest 或 Manifest 校验，
-- 因此新增或修改列注释不会破坏已发布的证据。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_meituan_order (
    task_id                     VARCHAR(128) NOT NULL COMMENT 'Worker 任务 ID，Claim 四元组之一。示例：dorismeituan1a2b3c4d5e6f7890。用于隔离不同任务的物理行',
    attempt_id                  VARCHAR(128) NOT NULL COMMENT '执行尝试 ID，Claim 四元组之一。示例：attempt-meituan-1。同一任务重试产生不同的 attempt',
    fencing_token               BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：73。用于拒绝过期 Claim 的写入',
    claim_generation            BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。与 fencing_token 共同保证写入幂等',
    callback_type               VARCHAR(16) NOT NULL COMMENT '美团回调类型。本表仅保存 441（非接单订单状态回调）；440 配送 / 855 出餐考核 / 969 出餐完成不携带订单事实，被 Executor 显式拒绝。示例：441',
    order_id                    VARCHAR(128) NOT NULL COMMENT '美团订单号，查询层唯一可精确过滤的字段。示例：ORDER-MEITUAN-IT-001。同一订单的多次状态回调会产生多行',
    source_app_id               VARCHAR(64) NOT NULL COMMENT '来源应用 ID，标识接入方。示例：10001',
    poi_code                    VARCHAR(64) NOT NULL COMMENT '门店编码。示例：2000001',
    poi_name                    VARCHAR(256) NULL COMMENT '门店名称，来源字段 wm_poi_name。可为 NULL 表示来源未提供该字段，NULL 不等于空字符串。示例：示例门店',
    raw_status                  VARCHAR(16) NOT NULL COMMENT '来源订单状态原文（来源字段 status），保留原值，未经 DWD 标准化，语义映射属 DWD 层职责。示例：2。不要据此直接判定订单状态',
    raw_pay_type                VARCHAR(16) NOT NULL COMMENT '来源支付方式原文（来源字段 payType），保留原值，未经 DWD 标准化，语义映射属 DWD 层职责。示例：2',
    total_amount_yuan           DECIMAL(18, 2) NOT NULL COMMENT '订单总额，单位元，来源字段 total，固定 2 位小数。示例：17.25。与 *_cent 列为同一笔金额的不同表示，不得相加',
    original_amount_yuan        DECIMAL(18, 2) NOT NULL COMMENT '订单原价，单位元，来源字段 originalPrice。示例：33.45。为优惠前金额，非实付金额',
    shipping_fee_yuan           DECIMAL(18, 2) NOT NULL COMMENT '配送费，单位元，来源字段 shippingFee。示例：3.70。与 logistics_fee_cent 是同一笔费用的两种表示，不得相加',
    online_payment_cent         BIGINT NULL COMMENT '用户在线支付金额，单位分，来源 poiReceiveDetail.onlinePayment。可为 NULL 表示来源未提供，NULL 不等于 0。示例：1725（等于 17.25 元）',
    poi_receive_cent            BIGINT NULL COMMENT '商家应收金额，单位分，来源 poiReceiveDetail.wmPoiReceiveCent。可为 NULL 表示来源未提供，NULL 不等于 0。示例：1299',
    logistics_fee_cent          BIGINT NULL COMMENT '配送费，单位分，来源 poiReceiveDetail.logisticsFee。可为 NULL 表示来源未提供，NULL 不等于 0。示例：370（等于 3.70 元）',
    platform_service_fee_cent   BIGINT NULL COMMENT '平台服务费，单位分，来源 poiReceiveDetail.foodShareFeeChargeByPoi。可为 NULL 表示来源未提供，NULL 不等于 0。示例：456',
    item_count                  INT NOT NULL COMMENT '商品件数，取 wmAppOrderFoods 数组长度，非商品种类数。示例：4。数组为空时为 0',
    order_created_at            VARCHAR(32) NOT NULL COMMENT '订单创建时间，来源字段 ctime（Unix 秒）规范化为 ISO-8601 UTC 文本。用 VARCHAR 存储以避免 DATETIME 经 JDBC 往返时按会话时区重新格式化。示例：2026-12-06T06:43:23Z',
    source_event_at             VARCHAR(32) NOT NULL COMMENT '来源事件时间，来源字段 timestamp（Unix 秒）规范化为 ISO-8601 UTC 文本。示例：2026-12-06T06:43:35Z',
    source_updated_at           VARCHAR(32) NULL COMMENT '来源更新时间，来源字段 utime（Unix 秒）规范化为 ISO-8601 UTC 文本。可为 NULL 表示来源未提供该字段。示例：2026-12-06T06:43:35Z',
    input_ref                   VARCHAR(512) NOT NULL COMMENT '原始报文引用标识，格式为 ingestion-record/{ingestionId}/raw-payload，用于追溯到 ingestion 留存的原始回调报文',
    input_version               VARCHAR(256) NOT NULL COMMENT '原始报文的版本标识，实际保存原始内容 SHA-256（64 位小写十六进制），读取时用于校验内容未漂移，不是业务版本号',
    input_content_type          VARCHAR(128) NOT NULL COMMENT '原始报文 MIME 类型，必须为 JSON 类型。示例：application/json',
    raw_payload_sha256          CHAR(64) NOT NULL COMMENT '原始报文 SHA-256（64 位小写十六进制），基于未重新序列化的原始字节计算，用于内容完整性校验'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
