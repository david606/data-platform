-- MTX Data Platform DWD Meituan Order table (Developer Edition example, E3-01).
-- Scope is restricted to data_platform_poc; never apply to legacy trade_warehouse.
--
-- Business meaning: one row is the DWD projection of exactly one ODS row identified by
-- the same Claim quadruple (task_id, attempt_id, fencing_token, claim_generation).
-- It carries no fact that is not already present in ods_meituan_order; every value is
-- either passed through verbatim or derived by an explicit, documented rule.
--
-- Status discipline (important):
--   * raw_status keeps the Meituan `status` value verbatim.
--   * order_status is the normalized value. Meituan `status=2` is marked CONFLICT in
--     DE-EXAMPLE-P1-specification.md §7.3 (it contradicts the official 441 text), so it
--     maps to 'UNVERIFIED' instead of being guessed as 'PENDING_ACCEPTANCE'.
--   * status_mapping_evidence records how confident that mapping is
--     (VERIFIED_OFFICIAL / CONFLICT / UNKNOWN) so consumers can gate on it.
--
-- Amount discipline: *_yuan is yuan (DECIMAL 18,2); *_cent is cents (BIGINT).
-- They are two representations of the same money and must never be added together.
--
-- NULL discipline: a NULL means "the source did not provide this field".
-- It never means zero. Do not backfill with 0 or ''.
--
-- Deliberately absent: no payment transaction id (the Meituan order payload has none,
-- and backfilling it with order_id would fabricate a payment fact); no refund linkage
-- (refunds belong to a separate dataset).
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
    order_created_at            VARCHAR(32) NOT NULL COMMENT '订单创建时间，ISO-8601 UTC 文本，透传自 ODS（原始来源字段 ctime，Unix 秒）。示例：2026-12-23T03:26:21Z',
    source_event_at             VARCHAR(32) NOT NULL COMMENT '来源事件时间，ISO-8601 UTC 文本，透传自 ODS（原始来源字段 timestamp）。示例：2026-12-23T03:28:21Z',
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
