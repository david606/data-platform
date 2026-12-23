-- MTX Data Platform DWS Meituan order daily status summary (Developer Edition example, E5-01-03).
-- Scope is restricted to data_platform_poc; never apply to legacy trade_warehouse.
--
-- Business grain: one row = one business statistical day (stat_date, Asia/Shanghai).
-- Physical identity: one row belongs to one immutable Worker Claim identity, because the platform
-- write path is "exactly one row per Claim" and performs no cross-Claim upsert.
-- There is NO reliable recency order across independent runs. Do not rank rows.
--   * claim_generation only increments inside one work_item, so it is NOT comparable across
--     work_items; two independent runs can both be 1.
--   * task_id is a random UUID, so it carries no execution-time order.
--   * Consequently "max claim_generation, then max task_id" is NOT a valid recency rule and no
--     single row may be described as "the latest valid result".
-- The governed query path consumes the single Manifest member of the dataset_version currently
-- referenced by the Published Pointer: it never returns multiple rows and performs no multi-row
-- deduplication. A consumer reading this physical table directly must record the dataset_version
-- and Pointer revision observed at read time; the platform offers no row-level recency arbitration.
--
-- Deduplication discipline (critical):
--   * order_count_* count DISTINCT order_id after keeping the latest observation per order.
--   * dwd_row_count is the PRE-deduplication DWD row count, exposed so duplicate transformation of
--     the same ODS row stays visible instead of hidden. It is never the order count.
--   * Deduplication changes status attribution, NOT the order count.
--
-- Status discipline: UNVERIFIED means Meituan status=2 contradicts the official 441 text and its
-- business meaning is unconfirmed. It must never be read as "pending acceptance".
--
-- Deliberately absent: no amount columns, no poi dimension (poi_code -> poi_name does not hold),
-- no product dimension, no payment/refund linkage.
--
-- Coverage: only orders already covered by DWD. ODS-only orders are not counted.
--
-- Null discipline: no column is nullable. A statistical day with zero contributing DWD rows FAILS
-- the task instead of writing a row, so latest_source_event_at always has a value. This removes the
-- only nullable column and lets the writer use the strict parseSingleRow entry.
--
-- Column comments are metadata only. They do NOT participate in schemaDigest, contentDigest or
-- Manifest verification, so editing them cannot break already published evidence.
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
