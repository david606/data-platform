-- MTX 数据平台 DIM 美团订单状态表（Developer Edition 示例，E4-01）。
-- 作用范围仅限 data_platform_poc；禁止应用到历史库 trade_warehouse。
--
-- 业务含义：这是美团订单状态的「一致性参照维度」。
-- 它回答的问题是「这个状态码是什么意思，业务决策能否依赖它」。
-- 它刻意不是按订单的事实表：订单事实存放在 dwd_meituan_order。
--
-- 为什么选这个维度而不是门店维度 —— 依据是证据，不是偏好：
--   * dev 数据显示 poi_code = 2000001 对应了三个不同的 poi_name 值加一个 NULL
--     （E2E02合成门店 / E3C合成门店 / E2E02D合成门店 / NULL）。因此单条订单快照
--     无法确定 poi_code -> poi_name 的映射。用订单快照构造 dim_meituan_poi
--     等于凭空发明主数据，而 E4-01 明确禁止这样做。
--   * raw_status -> order_status 是单条 ODS 行的纯函数，其语义
--     已在 DE-EXAMPLE-P1-specification.md §7.3 中按证据等级记录。
--   * payType 没有经过验证的映射（记为遗留项 L3/L4），因此支付方式维度
--     同样属于凭空编造。
--
-- 状态纪律（与 DWD 使用同一套约定，刻意保持一致）：
--   * raw_status 是美团 `status` 的原始取值；它是本维度的业务键。
--   * order_status 是标准化取值；美团 `status=2` 与官方 441 文字矛盾，
--     映射为 'UNVERIFIED'，而不是猜测成 'PENDING_ACCEPTANCE'。
--   * status_mapping_evidence 记录该映射的可信程度。
--   * business_usable 仅由证据等级派生（VERIFIED_OFFICIAL -> true）。
--     它不是独立的业务判断：它只说「码的语义已确认」，
--     不涉及订单本身的状态。
--
-- 物理身份：一条物理行属于一个不可变的 Worker Claim 身份
-- （task_id, attempt_id, fencing_token, claim_generation）。因此同一 raw_status 可能
-- 出现在由不同 Claim 产生的多行中；消费方必须按 raw_status 去重，
-- 并优先采用 mapping_rule_version 最高的那一行。这与 DWD 层已记录的
-- 「一次观测一行」约束一致，而不是发明跨 Claim 的 upsert。
--
-- NULL 纪律：本表没有可空列。每个属性要么逐字取自
-- 来源行，要么由一条显式且有文档记录的规则产生；不存在「因缺失而未知」的情况。
--
-- 列注释仅为元数据，不参与 schemaDigest、contentDigest 或
-- Manifest 校验，因此修改列注释不会破坏已发布的证据。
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
