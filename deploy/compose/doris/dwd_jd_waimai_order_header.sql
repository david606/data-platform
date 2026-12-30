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
