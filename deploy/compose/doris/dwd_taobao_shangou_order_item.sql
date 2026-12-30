-- 淘宝闪购订单商品明细 DWD。只来自已发布 getOrder 的 groups/items/foodGroup，并要求已发布订单头。
-- 同一 Claim 可写多行；UNIQUE KEY 含 item_line_key。不读取 217 观察行，不读取退款 ODS。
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
