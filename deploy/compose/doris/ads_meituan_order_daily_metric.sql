-- MTX 数据平台 ADS 美团订单日订单量指标表（Developer Edition 示例，P1-A3）。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
--
-- 业务粒度：一行 = 一个业务统计日（stat_date，Asia/Shanghai）的一个对外指标值。
-- 统计口径：完全继承已批准的 DWS 日订单统计口径
--   （dataset.example.dws-meituan-order-status-daily / dws_meituan_order_status_daily）。
--   本表不重新计算、不改写业务定义，只做「已发布 DWS 值 → 对外指标」的发布副本。
--
-- 物理身份：Claim 四元组 (task_id, attempt_id, fencing_token, claim_generation)。
-- stat_date 只是 VALUE 列，因此同一 stat_date 可因重跑存在多行。本表不引入任何
-- 跨独立运行的行级新旧仲裁：
--   * claim_generation 只在同一个 work_item 内递增，不能跨 work_item 比较；
--   * task_id 是随机 UUID，不携带执行时间顺序。
-- 受治理查询只消费当前 Published Pointer 指向的 dataset_version 中的 Manifest 成员。
--
-- 来源可追溯（关键）：
--   * source_dataset_id / source_aggregate_rule_version / source_dws_evidence_digest
--     记录本行的数值来自哪个数据集、哪套汇总规则、哪一批 DWS 行。
--   * source_dws_row_count 是本次消费的已发布 DWS 行数，不是订单数，也不是
--     DWS 的 dwd_row_count。同一 stat_date 的已发布 DWS 行只有在业务值完全一致时
--     才收敛为一条指标；不一致时任务失败且不写本表，绝不挑选其中一条。
--
-- 有意缺失：没有金额、GMV、客单价指标（未经业务确认），没有门店与商品维度，
-- 没有退款与支付关联。统计范围仅为已发布 DWS 已覆盖的订单，不等于全量订单。
--
-- NULL 纪律：本表没有可空列。没有可用输入时任务失败而不是写出一行，
-- 因此全部 13 列恒有值，写入方使用严格的 parseSingleRow 入口。
--
-- 列注释仅为元数据，不参与 schemaDigest、contentDigest 或
-- Manifest 校验，因此修改列注释不会破坏已发布的证据。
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
