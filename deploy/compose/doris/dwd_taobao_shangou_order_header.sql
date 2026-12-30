-- 淘宝闪购订单头 DWD。217 锚点 + 已发布 getOrder，按 order_id 全等关联。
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
