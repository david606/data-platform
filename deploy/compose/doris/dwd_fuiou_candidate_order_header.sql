-- 富友候选订单头 DWD。仅由已发布订单推送 ODS 且 orderType=01 生成。
-- 堂食语义 UNCONFIRMED，不是已确认堂食订单。金额单位与时间纪元固定 UNCONFIRMED。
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
