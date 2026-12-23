-- MTX Data Platform DIM Meituan Order Status table (Developer Edition example, E4-01).
-- Scope is restricted to data_platform_poc; never apply to legacy trade_warehouse.
--
-- Business meaning: this is a CONFORMED REFERENCE DIMENSION for Meituan order status.
-- It answers "what does this status code mean, and may a business decision rely on it?".
-- It is deliberately NOT a per-order fact table: the order facts live in dwd_meituan_order.
--
-- Why this dimension (and not a POI dimension) — evidence, not preference:
--   * dev data shows poi_code = 2000001 carrying THREE different poi_name values plus one NULL
--     (E2E02合成门店 / E3C合成门店 / E2E02D合成门店 / NULL). A single order snapshot therefore
--     does NOT determine poi_code -> poi_name. Building dim_meituan_poi from order snapshots
--     would mean inventing master data, which E4-01 explicitly forbids.
--   * raw_status -> order_status IS a pure function of one ODS row, and its semantics are
--     already documented with an evidence level in DE-EXAMPLE-P1-specification.md §7.3.
--   * payType has no verified mapping (tracked as leftover L3/L4), so a pay-type dimension
--     would also be fabrication.
--
-- Status discipline (same contract as DWD, deliberately kept identical):
--   * raw_status is the Meituan `status` value verbatim; it is the business key of this dimension.
--   * order_status is the normalized value; Meituan `status=2` contradicts the official 441 text
--     and maps to 'UNVERIFIED' rather than being guessed as 'PENDING_ACCEPTANCE'.
--   * status_mapping_evidence records the confidence of that mapping.
--   * business_usable is DERIVED from the evidence level only (VERIFIED_OFFICIAL -> true).
--     It is not an independent business judgement: it says "the code semantics are confirmed",
--     nothing about the order itself.
--
-- Physical identity: one physical row belongs to one immutable Worker Claim identity
-- (task_id, attempt_id, fencing_token, claim_generation). The same raw_status may therefore
-- appear in several rows produced by different Claims; consumers must deduplicate on raw_status
-- and prefer the highest mapping_rule_version. This mirrors the DWD layer's documented
-- "one observation, one row" constraint rather than inventing a cross-Claim upsert.
--
-- Null discipline: no column is nullable here. Every attribute is either taken verbatim from
-- the source row or produced by an explicit documented rule; nothing is "unknown by omission".
--
-- Column comments are metadata only. They do NOT participate in schemaDigest, contentDigest or
-- Manifest verification, so editing them cannot break already published evidence.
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
