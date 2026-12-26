# R3：Doris 数据模型及表关系

- 文档类型：调查记录（非权威）。证据时间 2026-12-25。
- 证据来源：Doris `trade_warehouse` 的 `information_schema`、`SHOW CREATE TABLE`、`information_schema.views`，以及 MySQL 侧状态表的 `information_schema.columns`。
- 行数为 `information_schema.tables.TABLE_ROWS` 或 `COUNT(*)` 实测值，标注了取样时点。

---

## 0. 结论先行

1. Doris `trade_warehouse` 共 **31 张物理表 + 14 张 `*_current` 视图**。物理表全部是 `UNIQUE KEY` + Merge-on-Write，事实表统一按日期 RANGE 分区（75 个日分区，`p202110` 至 `p202712`）。
2. **命名不是纯五层**：`dwd_` 前缀里同时装「统一交易事实」和「主数据副本 / 原始接口快照」（如 `dwd_trade_group_buy_verification_fact_v1`、`dwd_store_member_info_fact`、`dwd_member_info_fact_v1`、`dwd_fuiou_brand_deposit_v1`）。真正的分层语义要靠表注释判断。
3. **`dws_` 只有 2 张**（订单结算汇总、门店日对账），没有 ADS。所有面向应用的聚合在 SQL 模板里现算。
4. 事实表主键都以「日期 + 平台 + 业务单号」开头，视图只是列投影（14 个视图中 12 个无 WHERE，2 个过滤 `meta_is_active=1`）。
5. 存在 **2 张 `_swapbak_20261208` 备份表**留在生产（会员 CDC 切换遗留），仍占用空间。

---

## 1. 表清单（VERIFIED）

### 1.1 交易事实（DWD）

| 表 | 行数 | 主键（UNIQUE KEY） | 分区 | 分桶 |
|---|---|---|---|---|
| `dwd_trade_order_fact_v1` | 17,493,033 | `order_created_date, platform_code, platform_order_id` | RANGE(`order_created_date`) 75 个日分区 | HASH(`platform_code, platform_order_id`) 16 |
| `dwd_trade_order_item_fact_v1` | 48,584,161 | `order_created_date, platform_code, platform_order_id, item_line_key` | 同上 | 同上 16 |
| `dwd_trade_order_discount_fact_v1` | 12,362,033 | `order_created_date, platform_code, platform_order_id, discount_line_key` | 同上 | 同上 8 |
| `dwd_trade_payment_fact_v1` | 15,251,095 | `payment_date, platform_code, payment_id, payment_line_key` | RANGE(`payment_date`) | HASH(`platform_code, payment_id`) 8 |
| `dwd_trade_recharge_fact_v1` | 77,558 | `recharge_date, platform_code, recharge_id` | RANGE(`recharge_date`) | HASH(`platform_code, recharge_id`) 8 |
| `dwd_trade_refund_fact_v1` | 192,986 | `refund_date, platform_code, refund_id` | RANGE(`refund_date`) | HASH(`platform_code, refund_id`) 8 |
| `dwd_trade_refund_item_fact_v1` | 152,539 | `refund_date, platform_code, refund_id, refund_item_line_key` | RANGE(`refund_date`) | 同上 8 |
| `dwd_trade_complaint_fact_v1` | **0** | `complaint_created_date, platform_code, complaint_id` | RANGE(`complaint_created_date`) | HASH(`platform_code, complaint_id`) 8 |
| `dwd_trade_settlement_entry_fact_v1` | 1,816,278 | `bill_date, platform_code, finance_order_id, entry_line_key` | RANGE(`bill_date`) | HASH(`platform_code, finance_order_id`) 8 |
| `dwd_trade_group_buy_verification_fact_v1` | 547,499 | `brand_id, coupon_info_id, check_month` | RANGE(date_trunc(`check_month`,'month')) | HASH(`brand_id, coupon_info_id`) 8 |

### 1.2 汇总（DWS）

| 表 | 行数 | 主键 | 分区 |
|---|---|---|---|
| `dws_trade_order_settlement_v1` | 1,386,332 | `bill_date, platform_code, brand_id, platform_order_id` | RANGE(date_trunc(`bill_date`,'day')) |
| `dws_trade_shop_daily_reconciliation_v1` | 13,909 | `business_date, brand_id, internal_shop_id` | RANGE(date_trunc(`business_date`,'day')) |

### 1.3 维度与主数据副本（DIM / 挂在 dwd_ 前缀下）

| 表 | 行数 | 主键 | 来源 |
|---|---|---|---|
| `dim_unified_shop_wide` | 5,414（`COUNT(*)` 实测 2,343） | `brand_id, member_id` | Doris 内由 `dim_trade_shop_group` + 门店资料生成 |
| `dim_trade_shop_group` | 10,500（实测 3,764） | `brand_id, id` | MySQL 维护 → shop-cdc |
| `dim_trade_shop_id_mapping` | 4,133 | `internal_shop_id` | MySQL 维护 → shop-cdc |
| `dim_meituan_shop_info` | 1,068 | `brand_id, app_poi_code` | MySQL 维护 → shop-cdc |
| `dim_jd_shop_info` | 1,156 | `brand_id, platform_shop_id` | MySQL 维护 → shop-cdc |
| `dim_taobao_shop_info` | 1,115 | `brand_id, shop_id` | MySQL 维护 → shop-cdc |
| `dim_fuiou_shop_info` | 1,399 | `shop_id` | MySQL 维护 → shop-cdc |
| `dim_trade_goods_group` | 2,109 | `tenant_id, id` | MySQL 维护 → goods-cdc |
| `dim_goods_product_v1` | 760 | `internal_product_id` | MySQL 维护 → goods-cdc |
| `dim_goods_product_source_v1` | 198,715 | `source_system, source_merchant_code, source_shop_id, source_product_id` | 同上 |
| `dim_goods_category_v1` | 19 | `internal_category_id` | 同上 |
| `dim_goods_platform_catalog_v1` | 559,519 | `brand_id, source_system, source_merchant_code, source_shop_id, id_namespace, source_id` | 同上 |
| `dim_goods_product_package_rel_v1` | 197,109 | `source_system, source_merchant_code, source_shop_id, source_package_product_id, option_index, goods_index, source_component_product_id` | 同上 |
| `dim_region` | 3,399 | `code` | 静态区划 |
| `dwd_member_info_fact_v1` | 11,007 | `id` | 品牌小程序会员 → member-cdc |
| `dwd_store_member_info_fact` | 257,365 | `brand_id, mchnt_cd, open_id` | MySQL `trade_analytics` → member-cdc |
| `dwd_fuiou_brand_deposit_v1` | **0** | `brand_id, mchnt_cd, deposit_id` | Analytics 入金同步（生产默认关闭） |
| `dwd_member_info_fact_v1_swapbak_20261208` | 4,809 | `id` | **备份表遗留** |
| `dwd_store_member_info_fact_swapbak_20261208` | 241,938 | `brand_id, mchnt_cd, open_id` | **备份表遗留** |

### 1.4 视图（14）

`dwd_trade_order_fact_current`、`dwd_trade_order_item_fact_current`、`dwd_trade_order_discount_fact_current`、`dwd_trade_payment_fact_current`、`dwd_trade_recharge_fact_current`、`dwd_trade_refund_fact_current`、`dwd_trade_refund_item_fact_current`、`dwd_trade_complaint_fact_current`、`dwd_trade_settlement_entry_fact_current`、`dwd_trade_group_buy_verification_fact_current`、`dwd_member_info_fact_current`、`dwd_fuiou_brand_deposit_current`、`dws_trade_order_settlement_current`、`dws_trade_shop_daily_reconciliation_current`。

视图特性（`information_schema.views` 实测）：

- 12 个视图是**纯列投影**，无 WHERE。
- 2 个带过滤：`dwd_trade_order_item_fact_current` 与 `dwd_trade_order_discount_fact_current` 都加了 `meta_is_active = 1`。
- 订单视图做了 4 处 `COALESCE` 归一：`refund_type → COALESCE(...,'NONE')`、`is_membership → COALESCE(...,0)`，并把 `src_refund_type`、`revenue_date`、`meta_detail_pickup_status`、`src_delivery_mode` 追加到末尾。
- 视图不隐藏 `src_*` 列，查询层可以直接用来源原码。

---

## 2. 表关系图

```mermaid
erDiagram
  dwd_trade_order_fact_v1 ||--o{ dwd_trade_order_item_fact_v1 : "order_created_date+platform_code+platform_order_id"
  dwd_trade_order_fact_v1 ||--o{ dwd_trade_order_discount_fact_v1 : "同上"
  dwd_trade_order_fact_v1 ||--o{ dwd_trade_payment_fact_v1 : "platform_code+platform_order_id（日期不同源）"
  dwd_trade_order_fact_v1 ||--o{ dwd_trade_refund_fact_v1 : "platform_code+platform_order_id"
  dwd_trade_refund_fact_v1 ||--o{ dwd_trade_refund_item_fact_v1 : "refund_date+platform_code+refund_id"
  dwd_trade_payment_fact_v1 ||--o{ dwd_trade_refund_fact_v1 : "payment_id = original_payment_id（仅富智云）"
  dwd_trade_order_fact_v1 ||--o{ dwd_trade_complaint_fact_v1 : "platform_code+platform_order_id"
  dwd_trade_order_fact_v1 ||--o{ dwd_trade_settlement_entry_fact_v1 : "platform_code+platform_order_id"
  dwd_trade_settlement_entry_fact_v1 ||--o{ dws_trade_order_settlement_v1 : "bill_date+platform_code+brand_id+platform_order_id"
  dws_trade_order_settlement_v1 ||--o| dwd_trade_order_fact_v1 : "回写 merchant_income_amount"

  dim_trade_shop_id_mapping ||--o{ dwd_trade_order_fact_v1 : "internal_shop_id"
  dim_trade_shop_group ||--o{ dim_unified_shop_wide : "root/member 归组"
  dim_unified_shop_wide ||--o{ dwd_trade_order_fact_v1 : "member_internal_shop_id"
  dim_meituan_shop_info ||--o{ dim_trade_shop_id_mapping : "brand+app_poi_code"
  dim_jd_shop_info ||--o{ dim_trade_shop_id_mapping : "brand+platform_shop_id"
  dim_taobao_shop_info ||--o{ dim_trade_shop_id_mapping : "brand+shop_id"
  dim_fuiou_shop_info ||--o{ dim_trade_shop_id_mapping : "shop_id"

  dim_goods_product_v1 ||--o{ dwd_trade_order_item_fact_v1 : "internal_product_id"
  dim_goods_product_source_v1 ||--o{ dim_goods_product_v1 : "internal_product_id"
  dim_goods_category_v1 ||--o{ dim_goods_product_v1 : "internal_category_id"
  dim_goods_platform_catalog_v1 ||--o{ dim_goods_product_source_v1 : "source 商品身份"
  dim_goods_product_package_rel_v1 ||--o{ dim_goods_platform_catalog_v1 : "套餐组成"

  dwd_store_member_info_fact ||--o{ dwd_trade_order_fact_v1 : "open_id / customer 维度（弱关联）"
  dwd_member_info_fact_v1 ||--o{ dwd_trade_order_fact_v1 : "appOpenId 会员判定（弱关联）"
  dwd_trade_group_buy_verification_fact_v1 ||--o{ dwd_trade_order_fact_v1 : "brand+platform_order_id（富智云）"
  dwd_fuiou_brand_deposit_v1 }o--|| dim_fuiou_shop_info : "mchnt_cd（弱关联，无门店列）"
```

### 2.1 关联键的实际形态（重要）

| 关系 | 关联键 | 证据/注意 |
|---|---|---|
| 订单 ↔ 商品 | `order_created_date + platform_code + platform_order_id` | 商品事实自带 `order_created_date`，必须带日期才能命中分区 |
| 订单 ↔ 优惠 | 同上 | 同上 |
| 订单 ↔ 支付 | `brand_id + platform_code + platform_order_id`，**外加 `payment_date = order_created_date`** | 现存模板普遍这么写；跨日支付会漏配（见 R5 §4） |
| 订单 ↔ 退款 | `brand_id + platform_code + platform_order_id` | 退款事实的 `refund_date` 是退款业务日，不用于关联订单 |
| 支付 ↔ 退款 | `payment_id = original_payment_id` | **仅富智云有值**（见下） |
| 订单 ↔ 结算 | `brand_id + platform_code + platform_order_id` | 结算按账期 `bill_date` |
| 订单 ↔ 门店宽表 | `internal_shop_id = member_internal_shop_id` | 门店排行/区域排行/门店销售均如此 |
| 商品 ↔ 内部商品 | `internal_product_id` | 生产覆盖率极不均（见 §4.2） |

**`original_payment_id` 只有富智云有值**（VERIFIED）：

| 渠道 | 退款行数 | `refund_amount` 非空 | `turnover_refund_amount` 非空 | `revenue_date` 非空 |
|---|---|---|---|---|
| FZY | 126,076 | 126,076 | **0** | 7,179 |
| MEITUAN | 30,468 | 22,381 | 3,336 | 5,167 |
| TAOBAO | 34,360 | 34,360 | 3,293 | 5,016 |
| JD | 1,970 | 1,499 | 415 | 380 |

即：`turnover_refund_amount`（优惠前营业额冲减额）在**四个渠道的绝大多数历史行上都是 NULL**。这是新增列未回填的结果，不是「该渠道没有退款」。

---

## 3. 键模型与写入协议

### 3.1 Doris 侧

| 属性 | 事实表 | 说明 |
|---|---|---|
| 模型 | `UNIQUE KEY` + `enable_unique_key_merge_on_write=true` | 全部事实表 |
| Sequence 列 | `function_column.sequence_col = meta_sink_sequence` | 订单/商品/支付已配；`dws_*` 未配 |
| 灵活列更新 | `enable_unique_key_skip_bitmap_column=true` | 订单、商品、退款商品三表已开 |
| 复制 | `replication_allocation = tag.location.default: 1` | **单副本**（单机 Doris） |
| 存储介质 | `storage_medium = hdd` | 全部 |
| 压缩/合并 | `disable_auto_compaction=false`、`enable_single_replica_compaction=false` | — |
| Group Commit | `group_commit_interval_ms=200`（事实表）/ `10000`（DWS、维表） | 实时小批走 200ms 窗口 |
| 倒排索引 | 订单表 `idx_order_internal_shop_id`；商品表 `idx_item_platform_order_id`；支付表 `idx_platform_order_id` | 支撑按门店/订单号过滤 |

### 3.2 业务版本 vs 写入序号（关键区分）

| 列 | 语义 | 谁生成 | 是否用于判新旧 |
|---|---|---|---|
| `src_core_version` / `src_status_version` / `src_fulfillment_version` / `src_payment_version` / `src_refund_version` / `src_detail_version` | 各 Domain 的**第三方业务版本** | 来源 Adapter，按渠道编码规则 | **是**（Reducer 逐 Domain 比较） |
| `meta_sink_sequence` | Doris 输出顺序号 | Analytics 冻结任务时分配（`8*10^18` 起） | 只保证「已通过版本校验的写入」按序覆盖；**不参与业务新旧判断** |
| `src_last_event_id` / `src_last_storage_id` / `src_last_payload_sha256` | 溯源三元组 | Adapter | 否（用于核验来源） |

Doris 的 `sequence_col` 只做最后一层「同 key 多版本取最大 seq」，业务正确性完全依赖 `src_*_version` + 内容指纹。

---

## 4. 生产数据分布（VERIFIED，按渠道）

### 4.1 事实覆盖矩阵（`COUNT(*)` 实测）

| 事实 | FZY | TAOBAO | MEITUAN | JD |
|---|---|---|---|---|
| 订单 | 12,172,077 | 1,868,999 | 3,024,865 | 399,852 |
| 订单商品 | 29,062,689 | 10,081,942 | 8,111,488 | 1,324,520 |
| 优惠 | 692,165 | 5,330,212 | 5,363,734 | 971,612 |
| 支付 | 11,556,209 | 1,214,209 | 2,144,534 | 335,146 |
| 充值 | 77,559 | **0** | **0** | **0** |
| 退款 | 126,074 | 34,360 | 30,462 | 1,970 |
| 退款商品 | 114,006 | 9,716 | 26,175 | 2,423 |
| 结算科目 | **0** | 388,510 | 1,256,876 | 152,680 |
| 投诉 | **0** | **0** | **0** | **0** |
| 团购核销 | 547,499（表级，无 platform_code） | — | — | — |

关键观察：

1. **投诉事实表存在但零行**。`CdmEnums.ComplaintStatus` 定义完整，`CanonicalComplaintMutation` 有 builder 但**零调用点**，订单事实的 `complaint_status` 恒为 `NONE`。
2. **充值只有富智云**。其他三家没有充值业务模型（`RECHARGE` 只在富智云 PAYMENT 内容里分流）。
3. **结算科目没有富智云**。富智云的「结算」是 `dwd_fuiou_brand_deposit_v1`（品牌入金），且该表**当前 0 行**（生产默认关闭每日采集）。
4. **支付笔数与订单笔数接近 1:1**：美团 214 万支付 / 302 万订单、京东 33.5 万 / 40 万、淘宝 121 万 / 187 万 —— 印证「订单级收款一条 PRIMARY 行」；富智云 1156 万支付 / 1217 万订单，同样是接近 1:1，但富智云是**真实逐笔支付流水**（含多次支付）。

### 4.2 金额与身份字段的覆盖率（近 2026-12-01 起）

| 渠道 | 订单数 | `turnover_amount` | `user_pay_amount` | `merchant_estimated_income_amount` | `merchant_income_amount` | `payment_fee_amount` | `revenue_date` |
|---|---|---|---|---|---|---|---|
| FZY | 2,071,341 | 100% | 100% | 100% | 99.6% | 99.97% | 100% |
| MEITUAN | 785,005 | 99.996% | 100% | 99.2% | 87.8% | **0%** | 48.1% |
| TAOBAO | 437,777 | 99.97% | 100% | 99.97% | 87.8% | **0%** | 84.7% |
| JD | 123,625 | 99.93% | 100% | 97.5% | 88.2% | **0%** | 47.2% |

- **`payment_fee_amount` 只有富智云有值**：外卖三渠道没有可信的订单级支付手续费来源。
- **`merchant_income_amount`（财务净收入）约 88% 有值**，其余为 NULL（账单未齐或未出账）。
- **`revenue_date` 覆盖率差异大**：美团 48%（因只有完成单才有归属日）、淘宝 85%（下单日口径，未完成单也有）、京东 47%（需完成时间）、富智云 100%（取 `finshDate`）。

### 4.3 商品身份映射覆盖率（近 2026-12-01 起，`item_type='PRODUCT'`）

| 渠道 | 商品行数 | `internal_product_id` 非空 | `internal_category_id` 非空 |
|---|---|---|---|
| FZY | 5,275,308 | 5,497,551（含套餐）→ 约 100% | 同 |
| TAOBAO | 1,478,283 | 575 | 575 |
| MEITUAN | 2,774,144 | **0** | **0** |
| JD | 422,067 | 216 | 216 |

**这是全库最严重的身份缺口**：美团商品行 277 万条、淘宝 148 万条，内部商品 ID 几乎全空。原因是 SSM 商品绑定只对富智云与少量京东/淘宝生效；美团商品身份依赖 `mtSpuId/mtSkuId` 而目录映射未建立。

### 4.4 业务语义列分布（近 2026-12-01 起）

| 渠道 | `business_scene` | `channel_category` |
|---|---|---|
| FZY | `DINE_IN` 1,988,621 | `DINE_IN` 1,988,621 / `GROUP_BUY` 79,818 / `DINE_IN_GROUP_BUY` 2,902 |
| MEITUAN | `DELIVERY` 785,005 | `DELIVERY` |
| TAOBAO | `DELIVERY` 437,777 | `DELIVERY` |
| JD | `DELIVERY` 123,616 / `PICKUP` 9 | `DELIVERY` |

| 渠道 | `order_status` 分布 | `meta_data_quality_status` |
|---|---|---|
| FZY | COMPLETED 2,010,316 / ACCEPTED 56,329 / PAID 4,588 / CREATED 73 / CANCELLED 61 | **`PENDING_MAPPING` 100%** |
| MEITUAN | COMPLETED 767,629 / CANCELLED 16,208 / ACCEPTED 766 / CREATED 407 | COMPLETE 779,060 / PARTIAL 5,950 |
| TAOBAO | COMPLETED 430,094 / **INVALID 7,241** / ACCEPTED 293 / CANCELLED 142 / CREATED 10 | COMPLETE 437,663 / PARTIAL 117 |
| JD | COMPLETED 120,561 / CANCELLED 3,034 / ACCEPTED 30 | **PARTIAL 100%** |

两个值得注意的点：

- **富智云全部是 `PENDING_MAPPING`**：因为 `orderOriginalAmount`、`orderAfterDiscountAmount` 被明确设计为 NULL（`orderAmt`/`orderDisAmt` 无跨平台语义），质量标记一直停在待映射。
- **京东全部是 `PARTIAL`**：商品与优惠集合无法完整核实（详情+拆分双查询结构导致）。

### 4.5 支付方式分布（近 2026-12-01 起）

| 渠道 | `payment_method` | `src_payment_method` | 笔数 |
|---|---|---|---|
| FZY | WECHAT / ALIPAY / MEMBER_BALANCE / CASH / OTHER / UNIONPAY | `WECHAT` 1,399,810、`ALIPAY` 378,471、`YFK` 130,016、`CASH` 88,083、`DYCP` 53,537、`MTCP` 32,935、`JSAPI` 8,728、`LETPAY` 6,952、`UNIONPAY` 1,441、`FWC` 598、`ALICP` 378 | 210 万 |
| MEITUAN | 全部 `OTHER` | `2`（在线支付） | 785,009 |
| TAOBAO | 全部 `OTHER` | **NULL** | 437,663 |
| JD | 全部 `OTHER` | `4` | 120,071 |

**外卖三渠道的标准支付方式全部退化到 `OTHER`**：平台报文只给「是否在线支付」而不给支付渠道。任何「按支付方式」的跨渠道指标，实际上只有富智云有信息量（见 R5 §4.3）。

### 4.6 结算科目分布

| 渠道 | `entry_type` / `direction` | 行数 |
|---|---|---|
| MEITUAN | `ORDER_INCOME/CREDIT` 684,725、`OTHER/DEBIT` 291,429、`ADJUSTMENT/DEBIT` 270,850、`REFUND/DEBIT` 5,065、`OTHER/CREDIT` 4,765、`REFUND/CREDIT` 42 | 1,256,876 |
| TAOBAO | `OTHER/CREDIT` 385,065、`OTHER/DEBIT` 3,445 | 388,510 |
| JD | `ORDER_INCOME/CREDIT` 108,168、`OTHER/DEBIT` 42,158、`OTHER/CREDIT` 1,429、`REFUND/DEBIT` 885、`ADJUSTMENT/DEBIT` 40 | 152,680 |

- 淘宝的结算明细**全部归为 `OTHER`**：分店财务明细的科目分类尚未映射（设计文档标注「需结合官方授权后的业务样本验收」）。
- `COMMISSION` / `SERVICE_FEE` / `DELIVERY_FEE` / `CLAIM` / `COMPENSATION` 五类**在生产零行**：枚举已定义，映射未落地。

---

## 5. MySQL 侧：事实的「第二数据源」

Doris 不是唯一状态。以下 MySQL 表决定了「什么能进 Doris、以什么顺序进」，属于数据模型的一部分：

### 5.1 `trade_flow`（Ingress/Storage）

| 表 | 行数 | 作用 |
|---|---|---|
| `trade_storage_00..99` | 各约 117 万，合计约 1.17 亿 | 原文元数据（永久） |
| `trade_storage_blob_00..99` | 各约 15 万，合计约 1520 万 | 原文 BLOB（热 14 天，之后归档删 BLOB） |
| `trade_thirdparty_event` | 64,160,002 | 美团/淘宝/京东来源事件 |
| `trade_order_event` | 20,921,645 | 富智云订单事件 |
| `trade_payment_event` | 21,092,774 | 富智云支付事件 |
| `trade_source_query_event` | 12,745,021 | 主动查询结果（四渠道共用） |
| `mtx_message_outbox` / `mtx_message_delivery` | 898,614 / 1,043,174 | Core fallback 运输 |
| `trade_event_ingest_failure_log` | 3,655 | 接入失败审计 |
| `trade_thirdparty_config` | 4 | 平台凭据 |
| `trade_jd_authorization_token` | **0** | 京东 Token（当前为空，Token 可能只走内存/其他路径） |

> `trade_storage` 与 `trade_storage_blob`（无分片后缀的两张）都是 0 行——它们是分片路由的「模板/父表」，实际数据在 `_00.._99`。

### 5.2 `trade_analytics`（处理状态与主数据）

| 表 | 行数 | 作用 |
|---|---|---|
| `trade_analysis_order_state` | 1,023,097 | 订单聚合状态 + 各 Domain 水位 + `state_token` CAS |
| `trade_analysis_event_process` | 8,418,940 | 处理账本（含 `wait_dependency`、ACK 状态） |
| `trade_analysis_event_attempt_log` | 7,382,119 | 每次尝试的审计 |
| `trade_analysis_flush_task_index` / `_payload` | 5,817,233 / 6,691,847 | 订单写仓任务（索引 + 不可变正文） |
| `trade_analysis_fact_write_task_index` / `_payload` | 615,282 / 497,084 | 独立事实写仓任务 |
| `trade_analysis_pickup_task` | 15,132,896 | 补拉任务（8 种类型） |
| `trade_analysis_order_fact_index` / `_anchor` | 4,010,862 / 11,079,329 | 订单事实分区目录（正文 30 天、首次定位永久） |
| `trade_analysis_stream_dead_letter` | 46,157 | 隔离审计 |
| `trade_mapping_compensation` | 158,933 | 商品/门店映射补偿队列 |
| `trade_analysis_backfill_task` / `_shard` / `_event_failure` | 46 / 3,168 / 36 | 历史回灌 |
| `trade_analysis_query_template` | 120（101 启用） | **指标定义存放处**（见 R5） |
| `dim_*` 主数据 16 张 | — | MySQL 为唯一维护源，CDC 到 Doris |

### 5.3 `trade_query`

| 表 | 行数 |
|---|---|
| `quality_template` / `quality_plan` / `quality_run` | 1 / 1 / 112 |

---

## 6. 分区与保留

| 对象 | 分区策略 | 保留 |
|---|---|---|
| 交易事实（10 张） | RANGE 按业务日，75 个日分区（2021-10 至 2027-12） | **未配置自动删除**；`dwd_trade_order_fact_v1` 已扩到 2027-12 |
| `dwd_trade_group_buy_verification_fact_v1` | RANGE 按月（`date_trunc(check_month,'month')`） | 文档标注「不自动删除数据」 |
| `dws_*` | RANGE 按日 | 未配置自动删除 |
| `dim_*` | 无分区，全量 UNIQUE | 全量覆盖 |
| Storage BLOB | MySQL 分表 | 热 14 天 → 文件归档 → 总保留 60 天 → 删 BLOB；**元数据永久** |
| 来源事件（MySQL） | 无分区 | 180 天（订单/支付/查询按 `received_time`，回调按创建时间） |
| 处理账本 / 任务 | 无分区 | 7 天（终态且已 ACK）；Pickup 终态 180 天；DEAD 审计 180 天 |

> 事实表本身**没有 TTL**。保留靠 MySQL 侧原文到期 + 事实表分区手工 DROP 实现，属于运维动作而非自动化。

---

## 7. 本次未能确认（UNKNOWN）

| # | 项 | 原因 |
|---|---|---|
| U-1 | 事实表各日分区的实际行数分布（是否有历史空分区） | 需逐分区 `COUNT(*)`，成本过高 |
| U-2 | `dwd_trade_order_fact_v1` 的 109 列中哪些列在生产完全未使用 | 只抽查了 `internal_order_id`、`platform_parent_order_id`、`cancel_reason_code` 三列（均 0 非空），未做全列扫描 |
| U-3 | `_swapbak_20261208` 两张表是否为活跃备份、能否删除 | 只能看到存在与行数，无法判断业务意图 |
| U-4 | `trade_jd_authorization_token` 为空的实际影响 | 未追京东 Token 的运行时来源 |
| U-5 | `dim_unified_shop_wide` 的 `TABLE_ROWS`(5414) 与 `COUNT(*)`(2343) 差异原因 | Doris 统计值近似，未做 ANALYZE |
