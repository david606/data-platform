-- dev 环境 Doris POC 表结构。
-- 用途：为 Platform Management / Worker Runtime / Data Service 提供 dev 物理读写表。
-- 1. 只在 data_platform_poc 库内建表，不触碰 __internal_schema / mysql / information_schema。
-- 2. 三张表统一 tag.location.default: 1，因为 dev BE 只有 3 台且为单副本开发集群。
-- 3. 表模型与代码中固定的 SQL 完全对应；改表必须同时改对应 Writer/Reader。
-- 4. 全部使用 IF NOT EXISTS，可安全重复执行。

CREATE DATABASE IF NOT EXISTS data_platform_poc;

-- 通用 Worker 输出表：一次 Worker Attempt 的原始输出。
-- 与 DorisWorkerOutputWriter / DorisPhysicalReader 中的固定 SQL 对应。
CREATE TABLE IF NOT EXISTS data_platform_poc.poc_events (
    task_id             VARCHAR(128) NOT NULL,
    attempt_id          VARCHAR(128) NOT NULL,
    fencing_token       BIGINT NOT NULL,
    claim_generation    BIGINT NOT NULL,
    output_content      TEXT NOT NULL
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

-- ODS Order POC 表：与 deploy/compose/doris/ods_order_poc.sql 保持一致。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_order_poc (
    task_id             VARCHAR(128) NOT NULL,
    attempt_id          VARCHAR(128) NOT NULL,
    fencing_token       BIGINT NOT NULL,
    claim_generation    BIGINT NOT NULL,
    order_id            VARCHAR(128) NOT NULL,
    input_ref           VARCHAR(512) NOT NULL,
    input_version       VARCHAR(256) NOT NULL,
    input_content_type  VARCHAR(128) NOT NULL,
    raw_payload_sha256  CHAR(64) NOT NULL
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

-- ODS Payment Observation POC 表：与 deploy/compose/doris/ods_payment_poc.sql 保持一致。
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_payment_poc (
    task_id             VARCHAR(128) NOT NULL,
    attempt_id          VARCHAR(128) NOT NULL,
    fencing_token       BIGINT NOT NULL,
    claim_generation    BIGINT NOT NULL,
    order_id            VARCHAR(128) NOT NULL,
    pay_type            VARCHAR(32) NOT NULL,
    amount              DECIMAL(18, 2) NOT NULL,
    currency            CHAR(3) NOT NULL,
    input_ref           VARCHAR(512) NOT NULL,
    input_version       VARCHAR(256) NOT NULL,
    input_content_type  VARCHAR(128) NOT NULL,
    raw_payload_sha256  CHAR(64) NOT NULL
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

-- ODS 美团订单示例表：与 deploy/compose/doris/ods_meituan_order.sql 保持同步。
-- 可空列表示「来源报文未提供该字段」；这些列必须与 OdsMeituanOrderRow.SCHEMA
-- 保持字节级一致，否则校验或读取会失败关闭（fail closed）。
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

-- ============================================================================
-- DWD 层：美团订单标准化事实表（E3-01）。
-- 与 deploy/compose/doris/dwd_meituan_order.sql 逐字一致；两处必须同步修改。
-- 补齐原因：本文件此前只有 ODS 层，全新环境无法一键 provision DWD/DIM/DWS（E5-01-02 R5）。
-- ============================================================================
CREATE TABLE IF NOT EXISTS data_platform_poc.dwd_meituan_order (
    task_id                     VARCHAR(128) NOT NULL COMMENT '生成该 DWD 行的 Worker Claim 任务 ID，Claim 四元组之一。示例：b53849cefd1247759561922736400af9',
    attempt_id                  VARCHAR(128) NOT NULL COMMENT '生成该 DWD 行的执行尝试 ID，Claim 四元组之一。示例：9fb27a588d624e1892d4205d10ddebf5',
    fencing_token               BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1',
    claim_generation            BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1',
    order_id                    VARCHAR(128) NOT NULL COMMENT '美团订单号，业务自然键，也是查询层唯一可精确过滤的字段。示例：E2E02D-FC372791BD4C',
    source_app_id               VARCHAR(64) NOT NULL COMMENT '来源应用 ID，标识接入方。示例：10001',
    poi_code                    VARCHAR(64) NOT NULL COMMENT '门店编码。示例：2000001',
    poi_name                    VARCHAR(256) NULL COMMENT '门店名称，透传自 ODS。可为 NULL 表示来源未提供，NULL 不等于空字符串。示例：E2E02D合成门店',
    raw_status                  VARCHAR(16) NOT NULL COMMENT '美团订单状态原文（来源字段 status），逐字保留，不做语义推断。示例：2。下游判断状态应使用 order_status 并参考 status_mapping_evidence',
    order_status                VARCHAR(32) NOT NULL COMMENT '标准化订单状态。由 raw_status 按 DE-EXAMPLE-P1-specification.md §7.3 映射：4→ACCEPTED、8→COMPLETED、9→CANCELLED 为官方文字支持；2→UNVERIFIED（与官方文字冲突，不猜测）；其他→UNKNOWN',
    status_mapping_evidence     VARCHAR(32) NOT NULL COMMENT '状态映射的证据等级：VERIFIED_OFFICIAL（官方 441 文字明确列出）/ CONFLICT（与官方文字冲突，值不可直接用于业务决策）/ UNKNOWN（未列出的取值）。示例：CONFLICT',
    raw_pay_type                VARCHAR(16) NOT NULL COMMENT '美团支付方式原文（来源字段 payType），逐字保留，未标准化。示例：2',
    total_amount_yuan           DECIMAL(18, 2) NOT NULL COMMENT '订单总额，单位元，透传自 ODS，固定 2 位小数。示例：123.45。与 *_cent 列为同一笔金额的不同表示，不得相加',
    original_amount_yuan        DECIMAL(18, 2) NOT NULL COMMENT '订单原价，单位元，透传自 ODS。示例：150.00。为优惠前金额，非实付',
    shipping_fee_yuan           DECIMAL(18, 2) NOT NULL COMMENT '配送费，单位元，透传自 ODS。示例：5.50。与 logistics_fee_cent 是同一笔费用的两种表示，不得相加',
    online_payment_cent         BIGINT NULL COMMENT '用户在线支付金额，单位分，透传自 ODS。可为 NULL 表示来源未提供，NULL 不等于 0。示例：12345（等于 123.45 元）',
    poi_receive_cent            BIGINT NULL COMMENT '商家应收金额，单位分，透传自 ODS。可为 NULL 表示来源未提供，NULL 不等于 0。示例：9000',
    logistics_fee_cent          BIGINT NULL COMMENT '配送费，单位分，透传自 ODS。可为 NULL 表示来源未提供，NULL 不等于 0。示例：550（等于 5.50 元）',
    platform_service_fee_cent   BIGINT NULL COMMENT '平台服务费，单位分，透传自 ODS。可为 NULL 表示来源未提供，NULL 不等于 0。示例：456',
    item_count                  INT NOT NULL COMMENT '商品件数，透传自 ODS（取 wmAppOrderFoods 数组长度），非商品种类数。示例：5。数组为空时为 0',
    order_created_at            VARCHAR(32) NOT NULL COMMENT '订单创建时间，ISO-8601 UTC 文本，透传自 ODS（原始来源字段 ctime，Unix 秒）。示例：2026-12-23T03:26:21Z。DWS 按此时刻以 Asia/Shanghai 派生业务统计日',
    source_event_at             VARCHAR(32) NOT NULL COMMENT '来源事件时间，ISO-8601 UTC 文本，透传自 ODS（原始来源字段 timestamp）。示例：2026-12-23T03:28:21Z。DWS 用它判断同一订单的「最晚观测」',
    source_updated_at           VARCHAR(32) NULL COMMENT '来源更新时间，ISO-8601 UTC 文本，透传自 ODS（原始来源字段 utime）。可为 NULL 表示来源未提供。示例：2026-12-23T03:28:21Z',
    source_task_id              VARCHAR(128) NOT NULL COMMENT '该 DWD 行对应的 ODS 物理行的 task_id，用于从 DWD 反查 ODS 来源。示例：b53849cefd1247759561922736400af9',
    source_attempt_id           VARCHAR(128) NOT NULL COMMENT '该 DWD 行对应的 ODS 物理行的 attempt_id，与 source_task_id 一起定位唯一一条 ODS 记录。示例：9fb27a588d624e1892d4205d10ddebf5',
    source_raw_payload_sha256   CHAR(64) NOT NULL COMMENT '该 DWD 行对应的 ODS 行所引用的原始报文 SHA-256（64 位小写十六进制），透传自 ODS 的 raw_payload_sha256，用于追溯到 ingestion 原始证据'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '美团外卖订单 DWD 标准化事实表（示例数据集）。一条记录代表一个订单在一次来源观测下的标准化状态，由一条 ODS 物理行逐字段派生；同一 order_id 可有多条记录，各自对应不同来源观测，平台不代为判断哪条是最新状态。raw_status 保留来源原文，order_status 是标准化值但可能为 UNVERIFIED（status=2 与官方文字冲突），调用方必须结合 status_mapping_evidence 判断是否可用于业务决策；金额元字段与分字段不得相加；来源未提供的可空字段使用 NULL，NULL 不等于 0。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);

-- ============================================================================
-- DIM 层：美团订单状态维度表（E4-01）。
-- 与 deploy/compose/doris/dim_meituan_order_status.sql 逐字一致；两处必须同步修改。
-- ============================================================================
CREATE TABLE IF NOT EXISTS data_platform_poc.dim_meituan_order_status (
    task_id                     VARCHAR(128) NOT NULL COMMENT '生成该 DIM 行的 Worker Claim 任务 ID，Claim 四元组之一。示例：a1b2c3d4e5f60718293a4b5c6d7e8f90',
    attempt_id                  VARCHAR(128) NOT NULL COMMENT '生成该 DIM 行的执行尝试 ID，Claim 四元组之一。示例：0f1e2d3c4b5a69788796a5b4c3d2e1f0',
    fencing_token               BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1',
    claim_generation            BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1',
    raw_status                  VARCHAR(16) NOT NULL COMMENT '美团订单状态原文（来源字段 status），逐字保留，是本维度的业务键。示例：2。它只说明「来源给了这个值」，业务含义必须看 order_status 与 status_mapping_evidence',
    order_status                VARCHAR(32) NOT NULL COMMENT '标准化订单状态。映射规则见 DE-EXAMPLE-P1-specification.md §7.3：4→ACCEPTED、8→COMPLETED、9→CANCELLED 有官方文字支持；2→UNVERIFIED（与官方文字冲突，不猜测）；其余→UNKNOWN',
    status_mapping_evidence     VARCHAR(32) NOT NULL COMMENT '状态映射的证据等级：VERIFIED_OFFICIAL（官方 441 文字明确列出）/ CONFLICT（与官方文字冲突，不可直接用于业务决策）/ UNKNOWN（官方未列出的取值）。示例：CONFLICT',
    status_description          VARCHAR(512) NOT NULL COMMENT '该状态码的中文说明。官方 441 文字已列出时为其原文（如「商家已接单」）；status=2 明确写为「官方文字未列出且语义冲突，未确认」而不是猜一个业务含义；其他取值写为「官方文字未列出，语义未知」',
    business_usable             BOOLEAN NOT NULL COMMENT '该状态码的语义是否已确认、可直接用于业务决策。由 status_mapping_evidence 派生：VERIFIED_OFFICIAL 为 true，CONFLICT 与 UNKNOWN 为 false。它只表示「码的含义是否可信」，不表示「该订单当前处于什么状态」',
    spec_reference              VARCHAR(128) NOT NULL COMMENT '该映射结论的权威出处，用于审计追溯。示例：DE-EXAMPLE-P1-specification.md §7.3',
    mapping_rule_version        VARCHAR(64) NOT NULL COMMENT '映射规则版本。规则内容变化时必须提升版本，便于下游识别历史行使用的是哪一版规则。示例：meituan-order-status/v1',
    source_task_id              VARCHAR(128) NOT NULL COMMENT '该 DIM 行所依据的 ODS 物理行的 task_id，用于从 DIM 反查 ODS 来源。示例：b53849cefd1247759561922736400af9',
    source_attempt_id           VARCHAR(128) NOT NULL COMMENT '该 DIM 行所依据的 ODS 物理行的 attempt_id，与 source_task_id 一起定位唯一一条 ODS 记录。示例：9fb27a588d624e1892d4205d10ddebf5',
    source_raw_payload_sha256   CHAR(64) NOT NULL COMMENT '该 DIM 行所依据的 ODS 行所引用的原始报文 SHA-256（64 位小写十六进制），透传自 ODS 的 raw_payload_sha256，用于追溯到 ingestion 原始证据'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '美团订单状态维度表（示例数据集）。一条记录描述「一个状态码意味着什么、能否用于业务决策」，是订单事实表的参照维度，不是订单事实本身。raw_status 是业务键并逐字保留来源值；order_status 是标准化值；status_mapping_evidence 给出映射证据等级；business_usable 仅由证据等级派生，不表示订单当前状态。status=2 与官方 441 文字冲突，因此 order_status=UNVERIFIED 且 business_usable=false，不猜测为待接单。物理行由 Claim 四元组唯一标识，同一 raw_status 可能出现在多行，消费方应按 raw_status 去重并取最高 mapping_rule_version。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);

-- ============================================================================
-- DWS 层：美团订单按日状态汇总表（E5-01-03）。
-- 与 deploy/compose/doris/dws_meituan_order_status_daily.sql 逐字一致；两处必须同步修改。
--
-- 业务粒度：一行 = 一个业务统计日（stat_date，Asia/Shanghai 中国自然日）。
-- 物理身份：Claim 四元组。平台写路径是「一次 Claim 恰好一行」且无跨 Claim upsert，
-- 因此同一 stat_date 可因重跑存在多行。但当前不存在可靠的跨独立运行结果排序依据：
--   * claim_generation 只在同一个 work_item 内递增，不能跨 work_item 比较新旧（不同独立运行可能都是 1）；
--   * task_id 是随机 UUID，不代表执行时间顺序。
-- 因此「取最大 claim_generation，再取最大 task_id」不是有效的新旧判定规则，也不得把任意一行
-- 描述为最新有效结果。受治理查询只消费当前 Published Pointer 指向的 dataset_version 中的单个
-- Manifest 成员，不返回多行，也不做多行去重；直读物理表者须自行记录读取时刻的版本与 Pointer revision。
--
-- 去重纪律（关键）：order_count_* 按 order_id 去重后计数；dwd_row_count 是去重前的
-- DWD 物理行数，用于让重复转换可见，绝不可当作订单数；去重只改变状态归属，不改变订单数。
--
-- 零可空列：零贡献行会使任务失败而不产出行，因此 latest_source_event_at 恒有值。
-- ============================================================================
CREATE TABLE IF NOT EXISTS data_platform_poc.dws_meituan_order_status_daily (
    task_id                          VARCHAR(128) NOT NULL COMMENT '生成该 DWS 行的 Worker Claim 任务 ID，Claim 四元组之一。示例：b53849cefd1247759561922736400af9。它是随机 UUID，不含时间顺序信息，不能用于判断哪一行更新。用于隔离不同任务的物理行并支撑写后读回确认',
    attempt_id                       VARCHAR(128) NOT NULL COMMENT '生成该 DWS 行的执行尝试 ID，Claim 四元组之一。示例：9fb27a588d624e1892d4205d10ddebf5。同一任务重试会产生不同 attempt，与 fencing_token 共同保证写入幂等',
    fencing_token                    BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1。用于拒绝过期 Claim 的写入',
    claim_generation                 BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。它只在同一个 work_item 内递增，因此不能跨 work_item 比较新旧：不同独立运行可能都是 1。它不构成全局新旧排序依据',
    stat_date                        VARCHAR(10) NOT NULL COMMENT '业务统计日，时区 Asia/Shanghai（中国自然日，非 UTC 日），格式 YYYY-MM-DD，由 DWD 的 order_created_at 按该时区派生。它是本表的业务粒度。示例：2026-12-23。注意 UTC 日期与中国自然日边界不一致：2026-12-22T16:00:00Z 属于本日的起点',
    aggregate_rule_version           VARCHAR(64) NOT NULL COMMENT '汇总规则版本，含业务时区。去重键、状态分桶、日期派生方式或时区变化时必须提升，便于下游识别历史行使用的规则，且不得跨版本比较。示例：meituan-order-dws-daily/v1+Asia/Shanghai',
    dwd_row_count                    BIGINT NOT NULL COMMENT '参与本次汇总的 DWD 物理行数（去重前）。同一 ODS 行可能被多次 Claim 重复转换，因此该值通常大于 order_count_total，二者不可混用，也绝不可当作订单数。示例：5（对应 order_count_total=2，说明有 3 行是重复转换）',
    order_count_total                BIGINT NOT NULL COMMENT '去重后的订单数，等于当日 distinct order_id 数量，即每个订单只保留最晚来源事件（source_event_at）那一行后的行数。示例：2',
    order_count_accepted             BIGINT NOT NULL COMMENT '最新观测状态为 ACCEPTED（商家已接单，官方 441 文字明确列出）的订单数。示例：1',
    order_count_completed            BIGINT NOT NULL COMMENT '最新观测状态为 COMPLETED（已完成，官方 441 文字明确列出）的订单数。示例：0',
    order_count_cancelled            BIGINT NOT NULL COMMENT '最新观测状态为 CANCELLED（已取消，官方 441 文字明确列出）的订单数。示例：0',
    order_count_unverified           BIGINT NOT NULL COMMENT '最新观测状态为 UNVERIFIED 的订单数。该状态对应美团 status=2，与官方 441 文字冲突、业务语义未确认，绝不等于「待接单」，不得据此判断订单进度。示例：1',
    order_count_unknown              BIGINT NOT NULL COMMENT '最新观测状态为 UNKNOWN（官方文字未列出的取值）的订单数。示例：0',
    order_count_business_usable      BIGINT NOT NULL COMMENT '状态语义已确认（status_mapping_evidence=VERIFIED_OFFICIAL）的订单数，可直接用于业务决策。示例：1。它表示「状态码含义可信」，不表示订单处于什么状态',
    order_count_not_business_usable  BIGINT NOT NULL COMMENT '状态语义未确认（CONFLICT 或 UNKNOWN）的订单数，不得用于业务决策。与 order_count_business_usable 之和恒等于 order_count_total。示例：1',
    latest_source_event_at           VARCHAR(32) NOT NULL COMMENT '参与汇总的 DWD 行中最晚的来源事件时间，ISO-8601 UTC 文本，保留原始来源时间语义（不因统计时区转换而改写）。因零贡献行直接失败，本列恒有值。示例：2026-12-23T05:17:06Z',
    source_evidence_digest           CHAR(64) NOT NULL COMMENT '贡献行（去重前全部行，与 dwd_row_count 同口径）的 Claim 四元组按 (task_id, attempt_id, fencing_token, claim_generation) 升序、以竖线分隔并用换行拼接后的 SHA-256（64 位小写十六进制），用于审计复现本次汇总的来源集合，使同口径不同结果可解释。示例：d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '美团订单按日状态汇总表（示例数据集，DWS 层）。一行代表一个业务统计日（stat_date，时区 Asia/Shanghai）的订单汇总。订单数按 order_id 去重后统计，状态取该订单当日最晚来源事件（source_event_at）对应的标准化状态；dwd_row_count 保留去重前的 DWD 物理行数，用于观察重复规模（同一 ODS 行可能被多次 Claim 重复转换，因此 dwd_row_count 通常大于 order_count_total，二者不可混用，dwd_row_count 绝不是订单数）。状态分桶固定为 ACCEPTED/COMPLETED/CANCELLED/UNVERIFIED/UNKNOWN；UNVERIFIED 表示美团 status=2 与官方 441 文字冲突、业务语义未确认，绝不等于「待接单」，下游必须结合 order_count_business_usable 判断是否可用于业务决策。本表不含任何金额指标（金额语义未经业务确认），不含门店与商品维度。统计范围仅为 DWD 已覆盖的订单，不等于全量订单。物理行由 Claim 四元组唯一标识，同一 stat_date 可能因重跑存在多行。当前不存在可靠的跨独立运行结果排序依据：claim_generation 只在同一 work_item 内递增，不能跨 work_item 比较新旧（不同独立运行可能都是 1）；task_id 是随机 UUID，不代表执行时间顺序。因此不得按最大 claim_generation 再取最大 task_id 判定最新行，也不得把任意一行描述为最新有效结果。受治理查询只消费当前 Published Pointer 指向的 dataset_version 中的单个 Manifest 成员，不返回多行，也不做多行去重；直读本物理表的消费方须自行记录读取时刻的 dataset_version 与 Pointer revision。不同 aggregate_rule_version 之间不得比较。本表零可空列：零贡献行会使任务失败而不产出行，因此不存在无观测时间的行。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);

-- ============================================================================
-- ADS 层：美团订单日订单量指标表（P1-A3）。
-- 与 deploy/compose/doris/ads_meituan_order_daily_metric.sql 逐字一致；两处必须同步修改。
--
-- 业务粒度：一行 = 一个业务统计日（stat_date，Asia/Shanghai 中国自然日）的一个对外指标值。
-- 统计口径：完全继承已批准的 DWS 日订单统计口径，本层不重新计算、不改写业务定义。
-- 物理身份：Claim 四元组。stat_date 只是 VALUE 列，同一 stat_date 可因重跑存在多行；
-- 平台不提供跨独立运行的行级新旧仲裁（claim_generation 不能跨 work_item 比较，
-- task_id 是随机 UUID），受治理查询只消费当前 Pointer 指向版本中的 Manifest 成员。
--
-- 来源可追溯：source_dataset_id / source_aggregate_rule_version /
-- source_dws_evidence_digest 记录数值来自哪个数据集、哪套汇总规则、哪批 DWS 行；
-- source_dws_row_count 是本次消费的已发布 DWS 行数，不是订单数，也不是 dwd_row_count。
-- 同一 stat_date 的已发布 DWS 行只有业务值完全一致时才收敛为一条指标，
-- 不一致时任务失败且不写本表，绝不挑选其中一条。
--
-- 零可空列：没有可用输入会使任务失败而不产出行，因此全部 13 列恒有值。
-- ============================================================================
CREATE TABLE IF NOT EXISTS data_platform_poc.ads_meituan_order_daily_metric (
    task_id                          VARCHAR(128) NOT NULL COMMENT '生成该 ADS 行的 Worker Claim 任务 ID，Claim 四元组之一。示例：b53849cefd1247759561922736400af9。它是随机 UUID，不含时间顺序信息，不能用于判断哪一行更新。用于隔离不同任务的物理行并支撑写后读回确认',
    attempt_id                       VARCHAR(128) NOT NULL COMMENT '生成该 ADS 行的执行尝试 ID，Claim 四元组之一。示例：9fb27a588d624e1892d4205d10ddebf5。同一任务重试会产生不同 attempt，与 fencing_token 共同保证写入幂等',
    fencing_token                    BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1。用于拒绝过期 Claim 的写入',
    claim_generation                 BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1。它只在同一个 work_item 内递增，因此不能跨 work_item 比较新旧：不同独立运行可能都是 1。它不构成全局新旧排序依据',
    stat_date                        VARCHAR(10) NOT NULL COMMENT '业务统计日，时区 Asia/Shanghai（中国自然日，非 UTC 日），格式 YYYY-MM-DD，直接来自已发布 DWS 行。它是本表的业务粒度。示例：2026-12-23。注意 UTC 日期与中国自然日边界不一致：2026-12-22T16:00:00Z 属于本日的起点',
    metric_rule_version              VARCHAR(64) NOT NULL COMMENT '指标规则版本，含业务时区。指标定义、取数层（DWS）口径、日期派生方式或时区变化时必须提升，便于下游识别历史行使用的规则，且不得跨版本比较。示例：meituan-order-ads-daily-metric/v1+Asia/Shanghai',
    order_count_total                BIGINT NOT NULL COMMENT '该统计日的订单数，直接继承 DWS 的 order_count_total（按 order_id 去重后计数），本层不重新计算。它绝不是 DWS 的 dwd_row_count。示例：2',
    order_count_business_usable      BIGINT NOT NULL COMMENT '状态语义已确认（DWS 的 status_mapping_evidence=VERIFIED_OFFICIAL）的订单数，可直接用于业务决策。它表示「状态码含义可信」，不表示订单处于什么状态。示例：1',
    order_count_not_business_usable  BIGINT NOT NULL COMMENT '状态语义未确认（DWS 的 CONFLICT 或 UNKNOWN）的订单数，不得用于业务决策。与 order_count_business_usable 之和恒等于 order_count_total。示例：1',
    source_dws_row_count             BIGINT NOT NULL COMMENT '本次消费的已发布 DWS 行数（收敛前），恒为正数。它不是订单数，也不是 DWS 的 dwd_row_count。同一 stat_date 存在多条已发布 DWS 行时，只有业务值完全一致才会收敛为一条指标，本列使该收敛可见。示例：2 表示由 2 条一致的 DWS 行收敛而来',
    source_dataset_id                VARCHAR(128) NOT NULL COMMENT '来源数据集标识，当前固定为 dataset.example.dws-meituan-order-status-daily，用于追溯本指标的取数层。示例：dataset.example.dws-meituan-order-status-daily',
    source_aggregate_rule_version    VARCHAR(64) NOT NULL COMMENT '来源 DWS 行的汇总规则版本，用于判断本指标继承的是哪一版统计口径，不得跨版本比较。示例：meituan-order-dws-daily/v1+Asia/Shanghai',
    source_dws_evidence_digest       CHAR(64) NOT NULL COMMENT '来源 DWS 行的证据摘要：参与收敛的已发布 DWS 行按 (task_id, attempt_id, fencing_token, claim_generation) 升序、以竖线分隔并用换行拼接后的 SHA-256（64 位小写十六进制）。它使「本指标由哪几条 DWS 行得出」可事后复核，与 source_dws_row_count 同口径。示例：d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '美团订单日订单量 ADS 指标表（示例数据集，ADS 层）。一行代表一个业务统计日（stat_date，时区 Asia/Shanghai）的一个对外指标值。统计口径完全继承已批准的 DWS 日订单统计口径（dataset.example.dws-meituan-order-status-daily），本表不重新计算、不改写业务定义。order_count_total 是该日去重后的订单数；order_count_business_usable 是状态语义已确认的订单数；order_count_not_business_usable 是状态语义未确认的订单数；二者之和恒等于 order_count_total。DWS 的 UNVERIFIED 状态（美团 status=2 与官方 441 文字冲突）计入 not_business_usable，绝不等于「待接单」。source_dws_row_count 是本次消费的已发布 DWS 行数，不是订单数，也不是 DWS 的 dwd_row_count；同一 stat_date 的已发布 DWS 行只有在业务值完全一致时才收敛为一条指标，不一致时任务失败且不写本表，绝不挑选其中一条。source_dataset_id / source_aggregate_rule_version / source_dws_evidence_digest 用于追溯本指标来自哪几条已发布 DWS 行。本表不含任何金额、GMV、客单价指标（未经业务确认），不含门店与商品维度，不含退款与支付关联。统计范围仅为已发布 DWS 已覆盖的订单，不等于全量订单。物理行由 Claim 四元组唯一标识，同一 stat_date 可能因重跑存在多行；平台不提供跨独立运行的行级新旧仲裁（claim_generation 不能跨 work_item 比较，task_id 是随机 UUID），受治理查询只消费当前 Published Pointer 指向的 dataset_version 中的 Manifest 成员。本表零可空列：没有可用输入会使任务失败而不产出行，因此不存在无值的行。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);

-- ============================================================================
-- ods_meituan_refund：美团代运营部分退款 ODS 观察。
-- 一行对应一次来源退款回调；agree 不是到账成功；无支付交易号列。
-- ============================================================================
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

-- ============================================================================
-- ods_meituan_delivery：美团非接单配送 ODS 观察。
-- 一行对应一次来源 440 回调；logistics_status 原样保存；不保存配送员个人信息。
-- ============================================================================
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

-- ============================================================================
-- ods_meituan_meal：美团出餐 ODS 观察。
-- 一行对应一次来源 855 或 969 回调；两类通知独立保存，不合并履约状态。
-- ============================================================================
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

-- ============================================================================
-- ods_taobao_shangou_order：淘宝闪购 217 订单生效 ODS 观察。
-- 一行对应一次来源 217 回调；不推导订单状态，不补查订单详情。
-- ============================================================================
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

-- ============================================================================
-- ods_taobao_order_detail_query：淘宝闪购 getOrder 查询 ODS 观察。
-- 一行对应一次成功的 OrderService.getOrder；不覆盖 217 观察表。
-- ============================================================================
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

-- ============================================================================
-- ods_taobao_refund_food_query：淘宝闪购退款商品累计查询 ODS 观察。
-- 一行对应一次成功的 queryRefundFoodInfos；需 217 锚点；不推导逐笔退款。
-- ============================================================================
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

-- ============================================================================
-- ods_fuiou_order_push：富友订单推送 ODS 观察。
-- 一行对应一次 POST /order/store-push；保留 orderType 原始值，不映射堂食外卖收银。
-- ============================================================================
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

-- ============================================================================
-- ods_jd_new_order：京东 newOrder ODS 观察。
-- 一行对应一次 POST /jd/djsw/newOrder；保留 billId/statusId/timestamp 原文。
-- ============================================================================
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

-- ============================================================================
-- ods_fuiou_payment_push：富友支付推送 ODS 观察。
-- 一行对应一次 POST /payment/store-push；保留 payState 原始值，不生成支付事实。
-- ============================================================================
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_fuiou_payment_push (
    task_id                 VARCHAR(128) NOT NULL COMMENT 'Worker 任务 ID，Claim 四元组之一。用于隔离不同任务的物理行',
    attempt_id              VARCHAR(128) NOT NULL COMMENT '执行尝试 ID，Claim 四元组之一。同一任务重试产生不同的 attempt',
    fencing_token           BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0',
    claim_generation        BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0',
    pay_ssn                 VARCHAR(128) NOT NULL COMMENT '来源支付流水号，取报文 paySsn。事件唯一键。示例：REDACTED_PAY_SSN。用于按支付流水号精确查询',
    pay_tm                  VARCHAR(32) NOT NULL COMMENT '来源支付时间原文，取报文 payTm，格式 yyyy-MM-dd HH:mm:ss。示例：2026-01-01 12:00:00。不换算业务完成事实',
    mchnt_cd                VARCHAR(64) NOT NULL COMMENT '来源商户号，取报文 mchntCd，用于选择验签配置。示例：REDACTED_MCHNT',
    pay_state               VARCHAR(16) NOT NULL COMMENT '来源支付状态原文，取报文 payState。已见表 1（支付成功）与 2（退款），不穷尽全部历史取值，不映射到账事实',
    source_pay_ssn          VARCHAR(128) NULL COMMENT '来源原支付流水，取报文 sourcePaySsn。成功样本可为空串，退款样本为原支付流水。空串在本列可规范为 NULL',
    refund_tm               VARCHAR(32) NULL COMMENT '来源退款时间原文，取报文 refundTm。成功样本无此键',
    refund_amt              VARCHAR(32) NULL COMMENT '来源退款金额原文，取报文 refundAmt。成功样本无此键。单位未确认，不解释为退款资金事实',
    fy_settle               VARCHAR(8) NOT NULL COMMENT '来源 fySettle JSON boolean 的文本 true/false。不解释为清算完成',
    acnt_no_info_list       VARCHAR(4096) NOT NULL COMMENT '来源结算账户列表 JSON 原文，取报文 acntNoInfoList 嵌套结构',
    pay_amt                 VARCHAR(32) NOT NULL COMMENT '来源支付金额原文，取报文 payAmt。单位未确认',
    order_no                VARCHAR(128) NOT NULL COMMENT '来源订单号原文，取报文 orderNo。生产 JSON 中为 number，本列按十进制文本保存。不用于订单关联',
    raw_json                VARCHAR(8192) NOT NULL COMMENT '去掉 keySign 后的支付报文 JSON 文本，保留原始嵌套结构',
    input_ref               VARCHAR(512) NOT NULL COMMENT '原始报文引用标识，格式为 ingestion-record/{ingestionId}/raw-payload',
    input_version           VARCHAR(256) NOT NULL COMMENT '原始报文内容 SHA-256（64 位小写十六进制）',
    input_content_type      VARCHAR(128) NOT NULL COMMENT '原始报文 MIME 类型，必须为 JSON 类型',
    raw_payload_sha256      CHAR(64) NOT NULL COMMENT 'Ingestion 映射报文 SHA-256（64 位小写十六进制）'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
COMMENT '富友支付推送 ODS 观察表。一行对应一次 POST /payment/store-push；保留 payState 原始值，不生成支付事实，不关联订单推送。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
-- 富友支付来源事实。payState=1 观察，不是清算到账。order_no 仅为弱关联原文。
CREATE TABLE IF NOT EXISTS data_platform_poc.dwd_fuiou_payment_source (
    task_id                      VARCHAR(128) NOT NULL COMMENT 'Worker Claim task_id',
    attempt_id                   VARCHAR(128) NOT NULL COMMENT 'Worker Claim attempt_id',
    fencing_token                BIGINT NOT NULL COMMENT 'Worker Claim fencing_token',
    claim_generation             BIGINT NOT NULL COMMENT 'Worker Claim claim_generation',
    pay_ssn                      VARCHAR(128) NOT NULL COMMENT '来源支付流水 paySsn',
    pay_tm                       VARCHAR(32) NOT NULL COMMENT '来源支付时间原文',
    mchnt_cd                     VARCHAR(64) NOT NULL COMMENT '来源商户号',
    pay_state                    VARCHAR(16) NOT NULL COMMENT '来源支付状态，本表仅保存 1，不解释为到账',
    fy_settle                    VARCHAR(8) NOT NULL COMMENT '来源 fySettle 的 true/false 文本，不是清算完成',
    pay_amt                      VARCHAR(32) NOT NULL COMMENT '来源支付金额原文，单位未确认',
    order_no                     VARCHAR(128) NOT NULL COMMENT '来源订单号原文。弱关联，不可靠',
    order_association_kind       VARCHAR(32) NOT NULL COMMENT '固定 WEAK_ORDER_NO',
    source_input_ref             VARCHAR(512) NOT NULL COMMENT '输入引用',
    source_input_version         VARCHAR(256) NOT NULL COMMENT '输入版本',
    source_raw_payload_sha256    CHAR(64) NOT NULL COMMENT '输入摘要'
)
UNIQUE KEY (task_id, attempt_id, fencing_token, claim_generation)
COMMENT '富友支付来源事实。不是清算到账，不是统一支付模型。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);

-- 富友退款来源事实。必须引用已发布原支付 Claim。order_no 仅为弱关联原文。
CREATE TABLE IF NOT EXISTS data_platform_poc.dwd_fuiou_refund_source (
    task_id                      VARCHAR(128) NOT NULL COMMENT 'Worker Claim task_id',
    attempt_id                   VARCHAR(128) NOT NULL COMMENT 'Worker Claim attempt_id',
    fencing_token                BIGINT NOT NULL COMMENT 'Worker Claim fencing_token',
    claim_generation             BIGINT NOT NULL COMMENT 'Worker Claim claim_generation',
    pay_ssn                      VARCHAR(128) NOT NULL COMMENT '退款事件流水 paySsn',
    pay_tm                       VARCHAR(32) NOT NULL COMMENT '来源支付时间原文',
    mchnt_cd                     VARCHAR(64) NOT NULL COMMENT '来源商户号',
    pay_state                    VARCHAR(16) NOT NULL COMMENT '来源状态，本表仅保存 2',
    source_pay_ssn               VARCHAR(128) NOT NULL COMMENT '原支付流水，必须在已发布支付 ODS 中存在',
    refund_tm                    VARCHAR(32) NOT NULL COMMENT '来源退款时间原文',
    refund_amt                   VARCHAR(32) NOT NULL COMMENT '来源退款金额原文，不是到账事实',
    fy_settle                    VARCHAR(8) NOT NULL COMMENT '来源 fySettle 文本',
    pay_amt                      VARCHAR(32) NOT NULL COMMENT '来源 payAmt 原文',
    order_no                     VARCHAR(128) NOT NULL COMMENT '来源订单号原文。弱关联，不可靠',
    order_association_kind       VARCHAR(32) NOT NULL COMMENT '固定 WEAK_ORDER_NO',
    original_dataset_version_id  VARCHAR(128) NOT NULL COMMENT '原支付已发布 Dataset Version',
    original_task_id             VARCHAR(128) NOT NULL COMMENT '原支付 ODS Claim task_id',
    original_attempt_id          VARCHAR(128) NOT NULL COMMENT '原支付 ODS Claim attempt_id',
    original_fencing_token       VARCHAR(32) NOT NULL COMMENT '原支付 ODS Claim fencing_token',
    original_claim_generation    VARCHAR(32) NOT NULL COMMENT '原支付 ODS Claim claim_generation',
    original_content_digest      CHAR(64) NOT NULL COMMENT '原支付 ODS 行内容摘要',
    source_input_ref             VARCHAR(512) NOT NULL COMMENT '输入引用',
    source_input_version         VARCHAR(256) NOT NULL COMMENT '输入版本',
    source_raw_payload_sha256    CHAR(64) NOT NULL COMMENT '输入摘要'
)
UNIQUE KEY (task_id, attempt_id, fencing_token, claim_generation)
COMMENT '富友退款来源事实。必须验证已发布原支付，不是资金到账。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);

-- 与 deploy/compose/doris/dwd_taobao_shangou_order_header.sql 逐字一致。
CREATE TABLE IF NOT EXISTS data_platform_poc.dwd_taobao_shangou_order_header (
    task_id                            VARCHAR(128) NOT NULL COMMENT 'Worker Claim task_id',
    attempt_id                         VARCHAR(128) NOT NULL COMMENT 'Worker Claim attempt_id',
    fencing_token                      BIGINT NOT NULL COMMENT 'Worker Claim fencing_token',
    claim_generation                   BIGINT NOT NULL COMMENT 'Worker Claim claim_generation',
    order_id                           VARCHAR(128) NOT NULL COMMENT '订单号。217 message.id 与 getOrder 查询参数全等',
    shop_id                            VARCHAR(64) NULL COMMENT '217 message.shopId，来源未提供时为 NULL，不补默认门店',
    source_app_id                      VARCHAR(64) NOT NULL COMMENT '217 外层 appId',
    raw_order_status                   VARCHAR(64) NOT NULL COMMENT 'getOrder JSON status 原文，不标准化',
    status_mapping_rule                VARCHAR(64) NOT NULL COMMENT '固定 GETORDER_STATUS_PASSTHROUGH',
    status_mapping_evidence            VARCHAR(32) NOT NULL COMMENT '固定 UNVERIFIED，官方状态语义未核验',
    total_price_cent                   BIGINT NOT NULL COMMENT 'getOrder.totalPrice 整型。单位按惯例记为分，官方单位 UNVERIFIED。不是清算到账',
    amount_unit                        VARCHAR(16) NOT NULL COMMENT '固定 FEN',
    amount_semantics                   VARCHAR(64) NOT NULL COMMENT '固定 GETORDER_TOTAL_PRICE_NOT_SETTLEMENT',
    amount_evidence                    VARCHAR(32) NOT NULL COMMENT '固定 UNVERIFIED',
    join_rule                          VARCHAR(64) NOT NULL COMMENT '固定 ORDER_ID_EQUALS_217_AND_GETORDER',
    source_217_dataset_version_id      VARCHAR(128) NOT NULL COMMENT '已发布 217 ODS Dataset Version',
    source_217_task_id                 VARCHAR(128) NOT NULL COMMENT '217 ODS Claim task_id',
    source_217_attempt_id              VARCHAR(128) NOT NULL COMMENT '217 ODS Claim attempt_id',
    source_217_fencing_token           VARCHAR(32) NOT NULL COMMENT '217 ODS Claim fencing_token',
    source_217_claim_generation        VARCHAR(32) NOT NULL COMMENT '217 ODS Claim claim_generation',
    source_217_content_digest          CHAR(64) NOT NULL COMMENT '217 ODS 行内容摘要',
    source_detail_dataset_version_id   VARCHAR(128) NOT NULL COMMENT '已发布 getOrder ODS Dataset Version',
    source_detail_task_id              VARCHAR(128) NOT NULL COMMENT 'getOrder ODS Claim task_id',
    source_detail_attempt_id           VARCHAR(128) NOT NULL COMMENT 'getOrder ODS Claim attempt_id',
    source_detail_fencing_token        VARCHAR(32) NOT NULL COMMENT 'getOrder ODS Claim fencing_token',
    source_detail_claim_generation     VARCHAR(32) NOT NULL COMMENT 'getOrder ODS Claim claim_generation',
    source_detail_content_digest       CHAR(64) NOT NULL COMMENT 'getOrder ODS 行内容摘要'
)
UNIQUE KEY (task_id, attempt_id, fencing_token, claim_generation)
COMMENT '淘宝闪购订单头 DWD。必须关联已发布 217 与已发布 getOrder。不是统一订单事实，不含商品优惠支付退款。真实淘宝 OpenAPI UNVERIFIED。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);

-- 与 deploy/compose/doris/dwd_taobao_shangou_order_item.sql 逐字一致。
CREATE TABLE IF NOT EXISTS data_platform_poc.dwd_taobao_shangou_order_item (
    task_id                            VARCHAR(128) NOT NULL COMMENT 'Worker Claim task_id。与 attempt_id、fencing_token、claim_generation、item_line_key 组成物理唯一键，用于同 Claim 重试幂等与冲突判定',
    attempt_id                         VARCHAR(128) NOT NULL COMMENT 'Worker Claim attempt_id。标识同一次任务尝试，读取与核验必须带完整 Claim 四元组',
    fencing_token                      BIGINT NOT NULL COMMENT 'Worker Claim fencing_token。防止过期执行覆盖当前 Claim 的商品行',
    claim_generation                   BIGINT NOT NULL COMMENT 'Worker Claim claim_generation。同一 work item 内的领取世代，不能跨任务比较新旧',
    item_line_key                      VARCHAR(256) NOT NULL COMMENT '商品行业务键。主行优先 uniqueId，否则 id:skuId:itemIndex；套餐子项为父键:PACKAGE_CHILD:groupId:id:skuId。同一 Claim 内重复则整单失败',
    order_id                           VARCHAR(128) NOT NULL COMMENT '订单号。必须与转换命令、已发布订单头 DWD、已发布 getOrder ODS 以及 JSON id 全等，供按订单查询商品明细',
    item_seq                           INT NOT NULL COMMENT '本 Claim 内展开顺序，从 0 递增。只用于稳定排序和批次还原，不是业务主键',
    parent_item_line_key               VARCHAR(256) NULL COMMENT '套餐子项指向的父行 item_line_key。仅 PACKAGE_CHILD 有值，用于还原套餐父子关系；其他行类型为 NULL',
    item_type                          VARCHAR(32) NOT NULL COMMENT '行类型：PRODUCT 普通商品、PACKAGE_PARENT 套餐父行、PACKAGE_CHILD 套餐子项、PACKAGING 餐盒/附加组。用于区分是否计入订单金额',
    item_type_rule                     VARCHAR(64) NOT NULL COMMENT '固定 GROUPS_ITEMS_FOODGROUP_AND_GROUP_TYPE。声明行类型由 groups.type、foodGroup、foodType 规则判定，不是官方枚举冻结',
    item_type_evidence                 VARCHAR(32) NOT NULL COMMENT '本行类型证据等级：RAW_STORAGE_JSON 或 VERIFIED_CODE。官方 foodType 枚举仍为 UNVERIFIED',
    platform_item_id_raw               VARCHAR(128) NULL COMMENT '来源 items[].id 或子项 id 的原文文本。JSON 数字按十进制文本保存。主行缺 id 时该主行及其子项被跳过，因此落库行此列通常有值',
    platform_sku_id_raw                VARCHAR(128) NULL COMMENT '来源 skuId 原文文本。主行可能是数字，子项可能是字符串。缺失时行键使用 NO_SKU，本列可为 NULL',
    unique_id_raw                      VARCHAR(128) NULL COMMENT '来源 uniqueId 原文。主行优先用它生成 item_line_key。套餐子项样本通常无此键，允许 NULL',
    raw_food_type                      VARCHAR(32) NULL COMMENT '来源 foodType 原文。整数 7 可作为套餐父行判定依据之一，官方枚举 UNVERIFIED',
    raw_group_type                     VARCHAR(32) NULL COMMENT '来源 groups[].type 原文。忽略大小写等于 extra 时主行记为 PACKAGING',
    quantity                           DECIMAL(18,6) NULL COMMENT '来源 quantity 的 JSON number 十进制值，不乘 100。套餐子项可保留作参考数量，不参与订单金额合计。非法类型或负值整单失败',
    unit_price                         DECIMAL(18,6) NULL COMMENT '来源 price 的 JSON number 十进制值，不转换为分。套餐子项可保留作参考单价，不参与订单金额合计',
    line_amount                        DECIMAL(18,6) NULL COMMENT '来源 total 的 JSON number 十进制值。PACKAGE_CHILD 强制 NULL，避免把套餐内部分摊价计入订单金额',
    user_pay_amount                    DECIMAL(18,6) NULL COMMENT '非套餐子项：有 userPrice 且 quantity 合法时为 userPrice×quantity，否则回退 total。PACKAGE_CHILD 强制 NULL。官方金额单位 UNVERIFIED',
    owns_order_amount                  BOOLEAN NOT NULL COMMENT '本行是否计入订单金额。PACKAGE_CHILD 为 false，其余为 true。查询侧不得把子项金额加总进订单',
    amount_unit                        VARCHAR(32) NOT NULL COMMENT '固定 SOURCE_JSON_NUMBER。表示金额是源 JSON number 的十进制值，不是 FEN，也不是已确认的元',
    amount_semantics                   VARCHAR(64) NOT NULL COMMENT '固定 GETORDER_ITEM_NOT_SETTLEMENT。这是 getOrder 商品快照金额，不是清算到账，也不是退款金额',
    amount_evidence                    VARCHAR(32) NOT NULL COMMENT '固定 UNVERIFIED。官方金额单位与字段口径尚未用真实开放平台核验',
    join_rule                          VARCHAR(64) NOT NULL COMMENT '固定 ORDER_ID_EQUALS_HEADER_AND_GETORDER_GROUPS。命令 orderId、已发布订单头、已发布 getOrder 必须全等后才展开 groups',
    source_header_dataset_version_id   VARCHAR(128) NOT NULL COMMENT '已发布订单头 DWD Dataset Version。用于追溯本批商品行绑定的订单头版本',
    source_header_task_id              VARCHAR(128) NOT NULL COMMENT '已发布订单头 Claim task_id',
    source_header_attempt_id           VARCHAR(128) NOT NULL COMMENT '已发布订单头 Claim attempt_id',
    source_header_fencing_token        VARCHAR(32) NOT NULL COMMENT '已发布订单头 Claim fencing_token',
    source_header_claim_generation     VARCHAR(32) NOT NULL COMMENT '已发布订单头 Claim claim_generation',
    source_header_content_digest       CHAR(64) NOT NULL COMMENT '已发布订单头行内容摘要。摘要漂移则不得生成本批商品行',
    source_detail_dataset_version_id   VARCHAR(128) NOT NULL COMMENT '已发布 getOrder ODS Dataset Version。商品结构只从该版本的 query_response_json 展开',
    source_detail_task_id              VARCHAR(128) NOT NULL COMMENT 'getOrder ODS Claim task_id',
    source_detail_attempt_id           VARCHAR(128) NOT NULL COMMENT 'getOrder ODS Claim attempt_id',
    source_detail_fencing_token        VARCHAR(32) NOT NULL COMMENT 'getOrder ODS Claim fencing_token',
    source_detail_claim_generation     VARCHAR(32) NOT NULL COMMENT 'getOrder ODS Claim claim_generation',
    source_detail_content_digest       CHAR(64) NOT NULL COMMENT 'getOrder ODS 行内容摘要。用于证明商品行来自哪一次已发布详情查询'
)
UNIQUE KEY (task_id, attempt_id, fencing_token, claim_generation, item_line_key)
COMMENT '淘宝闪购订单商品明细 DWD。一行是一次转换 Claim 下的一条销售商品行，含套餐父子与餐盒。必须关联已发布订单头与已发布 getOrder。不保存商品名称，不含优惠支付退款。套餐子项不计入订单金额。金额单位 SOURCE_JSON_NUMBER，官方单位 UNVERIFIED。真实淘宝 OpenAPI UNVERIFIED。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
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

-- 京东外卖订单头 DWD。已发布 newOrder 锚点 + 已发布 order/es/query，按 billId=orderId 全等关联。
CREATE TABLE IF NOT EXISTS data_platform_poc.dwd_jd_waimai_order_header (
    task_id                                 VARCHAR(128) NOT NULL COMMENT 'Worker Claim task_id',
    attempt_id                              VARCHAR(128) NOT NULL COMMENT 'Worker Claim attempt_id',
    fencing_token                           BIGINT NOT NULL COMMENT 'Worker Claim fencing_token',
    claim_generation                        BIGINT NOT NULL COMMENT 'Worker Claim claim_generation',
    order_id                                VARCHAR(128) NOT NULL COMMENT '订单号。newOrder billId 与查询 orderId 字符串全等',
    source_app_key                          VARCHAR(64) NOT NULL COMMENT 'newOrder form app_key',
    raw_order_status                        VARCHAR(64) NOT NULL COMMENT 'order/es/query JSON orderStatus 原文，不是回调 statusId',
    status_mapping_rule                     VARCHAR(64) NOT NULL COMMENT '固定 ORDER_ES_QUERY_STATUS_PASSTHROUGH',
    status_mapping_evidence                 VARCHAR(32) NOT NULL COMMENT '固定 UNVERIFIED，官方状态语义未核验',
    total_price_cent                        BIGINT NOT NULL COMMENT 'order/es/query JSON orderTotalMoney。单位分，来自旧系统 JdMapperSupport.cents。不是应结金额',
    amount_unit                             VARCHAR(16) NOT NULL COMMENT '固定 FEN',
    amount_semantics                        VARCHAR(64) NOT NULL COMMENT '固定 ORDER_ES_QUERY_TOTAL_MONEY_NOT_SETTLEMENT',
    amount_evidence                         VARCHAR(32) NOT NULL COMMENT '固定 VERIFIED_CODE，分单位来自旧系统代码',
    join_rule                               VARCHAR(64) NOT NULL COMMENT '固定 BILL_ID_EQUALS_ORDER_ID',
    source_new_order_dataset_version_id     VARCHAR(128) NOT NULL COMMENT '已发布 newOrder ODS Dataset Version',
    source_new_order_task_id                VARCHAR(128) NOT NULL COMMENT 'newOrder ODS Claim task_id',
    source_new_order_attempt_id             VARCHAR(128) NOT NULL COMMENT 'newOrder ODS Claim attempt_id',
    source_new_order_fencing_token          VARCHAR(32) NOT NULL COMMENT 'newOrder ODS Claim fencing_token',
    source_new_order_claim_generation       VARCHAR(32) NOT NULL COMMENT 'newOrder ODS Claim claim_generation',
    source_new_order_content_digest         CHAR(64) NOT NULL COMMENT 'newOrder ODS 行内容摘要',
    source_detail_dataset_version_id        VARCHAR(128) NOT NULL COMMENT '已发布详情查询 ODS Dataset Version',
    source_detail_task_id                   VARCHAR(128) NOT NULL COMMENT '详情查询 ODS Claim task_id',
    source_detail_attempt_id                VARCHAR(128) NOT NULL COMMENT '详情查询 ODS Claim attempt_id',
    source_detail_fencing_token             VARCHAR(32) NOT NULL COMMENT '详情查询 ODS Claim fencing_token',
    source_detail_claim_generation          VARCHAR(32) NOT NULL COMMENT '详情查询 ODS Claim claim_generation',
    source_detail_content_digest            CHAR(64) NOT NULL COMMENT '详情查询 ODS 行内容摘要'
)
UNIQUE KEY (task_id, attempt_id, fencing_token, claim_generation)
COMMENT '京东外卖订单头 DWD。必须关联已发布 newOrder 与已发布 order/es/query。不是统一订单事实，不含商品优惠支付退款 AFS。真实京东 OpenAPI UNVERIFIED。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);

-- ============================================================================
-- dwd_fuiou_candidate_order_header：富友候选订单头。orderType=01；堂食语义 UNCONFIRMED。
-- ============================================================================
CREATE TABLE IF NOT EXISTS data_platform_poc.dwd_fuiou_candidate_order_header (
    task_id                     VARCHAR(128) NOT NULL COMMENT 'Worker 任务 ID，Claim 四元组之一。用于隔离不同 DATA_TRANSFORM 任务的物理行',
    attempt_id                  VARCHAR(128) NOT NULL COMMENT '执行尝试 ID，Claim 四元组之一。同一任务重试产生不同的 attempt',
    fencing_token               BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。用于拒绝过期 Claim 的写入',
    claim_generation            BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。与 fencing_token 共同保证写入幂等',
    order_no                    VARCHAR(128) NOT NULL COMMENT '来源订单号，取已发布 ODS order_no 原文。用于按订单号精确查询',
    shop_id                     VARCHAR(128) NOT NULL COMMENT '来源门店号原文，取已发布 ODS shop_id。不转换',
    mchnt_cd                    VARCHAR(64) NOT NULL COMMENT '来源商户号原文，取已发布 ODS mchnt_cd',
    source_order_type           VARCHAR(16) NOT NULL COMMENT '来源 orderType 原文。本表只允许 01；02/03 不进入，其它值拒绝',
    channel_type                VARCHAR(16) NOT NULL COMMENT '来源 channelType 原文，不映射堂食外卖收银',
    push_type                   VARCHAR(16) NOT NULL COMMENT '来源 pushType 原文（1 或 3）',
    raw_order_state             VARCHAR(16) NOT NULL COMMENT '来源 orderState 原文，不标准化订单状态',
    order_amt                   VARCHAR(64) NOT NULL COMMENT '来源 orderAmt 数字原文。金额单位见 amount_unit，本列不换算',
    pay_amt                     VARCHAR(64) NOT NULL COMMENT '来源 payAmt 数字原文。金额单位见 amount_unit，本列不换算',
    amount_unit                 VARCHAR(16) NOT NULL COMMENT '固定 UNCONFIRMED。PE-43 未确认金额单位，禁止写成分或元',
    crt_tm                      VARCHAR(32) NOT NULL COMMENT '来源 crtTm 数字原文。纪元见 time_epoch，本列不换算',
    time_epoch                  VARCHAR(16) NOT NULL COMMENT '固定 UNCONFIRMED。PE-43 未确认 Unix 纪元',
    dine_in_rule                VARCHAR(64) NOT NULL COMMENT '固定 FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01。表示候选规则，不是已确认堂食',
    ods_dataset_version_id      VARCHAR(128) NOT NULL COMMENT '已发布订单推送 ODS 的 Dataset Version ID。Lookup 只读已发布 Manifest 成员',
    ods_content_digest          CHAR(64) NOT NULL COMMENT '已发布 ODS 行内容摘要，用于校验 Claim 内容未漂移'
)
UNIQUE KEY (task_id, attempt_id, fencing_token, claim_generation)
COMMENT '富友候选订单头 DWD。orderType=01 进入；02/03 排除；其它拒绝。堂食语义 UNCONFIRMED，不是已确认堂食订单。不合并 03、不做支付关联。'
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
