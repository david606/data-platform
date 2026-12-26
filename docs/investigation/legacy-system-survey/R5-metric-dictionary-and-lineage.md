# R5：业务指标字典及计算血缘

- 文档类型：调查记录（非权威）。证据时间 2026-12-25。
- 指标定义**不在代码里**，在 MySQL `trade_analytics.trade_analysis_query_template`（120 行 / 101 启用 / 9 已删）。本文所有公式均取自该表的 `sql_template` 字段，标注 `template_code`。
- 消费链：`ruoyi-ois` → `POST /trade-query/internal/query/execute` → `MyBatisQueryTemplateEngine` 渲染 → Doris。

---

## 0. 结论先行

1. 指标是**动态 SQL**，不是预聚合。每次看板刷新都是一次 Doris 查询。没有 ADS 层，没有物化视图（除 `dws_*` 两张）。
2. 指标口径**不一致是普遍现象，不是个别缺陷**：同一个中文名在不同屏用不同模板、不同时间列、不同状态过滤、不同去重方式。
3. OIS 承担了大量 Java 侧二次计算（28 项），其中「比率/单均」类把精度降到整数元。
4. 存在**硬编码**：`DASH_BOARD_SHOP` 写死品牌 `346835386368528384` 与门店 `2068084`；`DASH_BOARD_MEMBER`/`_TREND`/`HOME_ORDER_PAYMENT` 写死 `platform_code='FZY'`。
5. 模板治理状态混乱：多个 `_CODEX_FIX` 版本 `enabled=1` 但 OIS 完全未引用；10 个处于 `enabled=0 AND del_flag=0` 的悬空状态（既未删除也未启用）。

---

## 1. 调用链与公共约定

```text
Controller
  → OrderStatisticsService.query() / queryPaged()
  → FeignCExecute.execute(QueryRequest{systemCode="ruoyi-ois", templateCode, version, brandId, params})
  → trade-query QueryExecuteController  (POST /internal/query/execute)
  → MyBatisQueryTemplateEngine.prepare()   ← XMLLanguageDriver，动态 <if>/<choose>/<foreach>
  → DorisQueryExecutor → Doris trade_warehouse
```

| 约定 | 实现 | 事实 |
|---|---|---|
| 金额单位 | 模板一律返回**分**；OIS `MoneyUtils.fromFen` 转元 | 未登记转换分支的 VO 只做 null→0，**不转元** |
| 分页 | 前端 `pageNum`(1 起) → 对端 `offset`(0 起) | — |
| 门店参数 | `internalShopIds` 优先，改名 `shopIds` 原样下发；否则 `shopIds` 经 master-data 由平台店号换内部 ID | 门店档案类模板用 `usesRawShopIdsParams` 跳过换算 |
| 时间分区裁剪 | 订单表 `startDate = start-5d`、`endDate = end+1d` | 只影响分区裁剪，不改变业务窗口 |
| 今日分流 | 起点落在今天 → 走 `*_TODAY` 模板 | 模板名带 `_TODAY` 的改用 `paid_time` |
| 行数上限 | 模板 `max_rows` 多为 500 | 超限对端返 13232；商品排行因此改为拉 9999 行再 Java 切片（会撞上限） |
| 空值 | `zeroOutNullNumbers`：BigDecimal null → 0；比率 null → `"-"` | 与「缺值不补 0」的模型原则**相反** |

---

## 2. 指标字典（按屏组织）

> 「时间口径」列中的 `paid` = `paid_time`，`comp` = `completed_time`，`appt` = `appointment_time`。
> 「状态过滤」列 `4S` 表示 `order_status IN ('ACCEPTED','PAID','CREATED','COMPLETED')`，`NF` 表示 `payment_status != 'FULLY_REFUNDED'`，`RF` 表示 `refund_type != 'FULL'`。

### 2.1 首页订单统计汇总 — `HOME_ORDER_SUMMARY`

| 指标 | 公式 | 来源 | 时间 | 过滤 |
|---|---|---|---|---|
| 营业额 `turnoverAmount` | `SUM(CASE WHEN RF AND NF THEN turnover_amount ELSE 0 END)` | `dwd_trade_order_fact_current.turnover_amount` | `paid` 闭区间 | `4S` |
| 订单营业额 `revenueAmount`（**实为预计收入**） | `SUM(CASE WHEN RF AND NF THEN merchant_estimated_income_amount ELSE 0 END)` | 同上 `.merchant_estimated_income_amount` | 同上 | `4S` |
| 有效订单数 `validOrderCount` | `COUNT(DISTINCT CASE WHEN RF AND NF THEN platform_order_id END)` | `.platform_order_id` | 同上 | `4S` |
| 退款订单数 `refundOrderCount` | `SUM(CASE WHEN COALESCE(order_refund_success_amount,0)>0 THEN 1 ELSE 0 END)` | `.order_refund_success_amount` | 同上 | `4S`；**不排除全退** |
| 储值卡赠金额 `storedValueGift` | `SUM(d.gift_amount)`，`gift_amount = SUM(CASE WHEN discount_line_key='STORED_VALUE_GIFT' THEN benefit_amount ELSE 0 END)` | `dwd_trade_order_discount_fact_current` | 同订单 | 同上 |
| 会员余额支付 `memberBalanceAmount` | `SUM(p.member_balance_amount)`，`p` 为 `payment_method='MEMBER_BALANCE' AND payment_status='SUCCESS'` | `dwd_trade_payment_fact_current` | `payment_date = order_created_date` | — |
| 商家支出 `merchantBearAmount` | `SUM(d.merchant_bear_amount)` | 优惠表 | 同订单 | — |
| 其他支出 `otherBearAmount` | `SUM(d.other_bear_amount)` | 优惠表 | 同订单 | — |

### 2.2 营收详情 / 指标网格 — `HOME_ORDER_INCOME`、`HOME_ORDER_METRICS`

| 指标 | 公式（`HOME_ORDER_METRICS`） | 与 `_TODAY` 的差异 |
|---|---|---|
| 预计收入 `estimatedIncome` | `SUM(merchant_estimated_income_amount - order_refund_success_amount)` | `_TODAY` **不减退款** |
| 营业额 `turnoverAmount` | `SUM(turnover_amount - order_refund_success_amount)` | `_TODAY` **不减退款** |
| 有效订单数 `validOrderCount` | `COUNT(DISTINCT platform_order_id)` | 同 |
| 用户支付 `userPayAmount`（内部） | `SUM(user_pay_amount - order_refund_success_amount - gift_amount)` | 同 |
| 就餐人数 `guestCount` | `SUM(CASE WHEN guest_count IS NULL OR guest_count<1 THEN 1 ELSE guest_count END)` | 同 |
| 打包费 `packingFee` | `SUM(packing_fee_amount)` | 同 |
| 自配送费 `selfDeliveryFee` | `SUM(CASE WHEN delivery_mode='MERCHANT_DELIVERY' THEN user_delivery_fee_amount ELSE 0 END)` | 同 |
| 优惠金额 `discountAmount` | `SUM(total_discount_amount)` | 同 |
| 部分退款 `partialRefundAmt` | `SUM(CASE WHEN refund_type='PARTIAL' THEN order_refund_success_amount ELSE 0 END)` | 同 |
| 赠送金额 `freeConsumeAmt` | `SUM(d.gift_amount)` | 同 |
| 商家支出 `merchantBearAmount` | `SUM(d.merchant_bear_amount)` | 同 |
| 平台服务费 `platformBearAmount` | `SUM(d.platform_bear_amount)` | 同 |

`HOME_ORDER_INCOME` 是单值模板，按 `statMetric` 分支：`revenue → SUM(merchant_estimated_income_amount)`、`turnover → SUM(turnover_amount)`、`order_cnt → COUNT(DISTINCT platform_order_id)`、其他 → 预计收入。

### 2.3 渠道构成 — `HOME_ORDER_CHANNEL_v2`

| 指标 | 公式 |
|---|---|
| `estimatedIncome` | `SUM(merchant_estimated_income_amount)` |
| `turnover` | `SUM(turnover_amount)` |
| `orderCount` | `COUNT(DISTINCT platform_order_id)` |
| `discountAmount` | `SUM(total_discount_amount)` |

`GROUP BY COALESCE(NULLIF(channel_code,''),'UNKNOWN')`，`ORDER BY metricValue DESC LIMIT 1000`。时间用 `comp` OR `appt`。

### 2.4 支付构成 — `HOME_ORDER_PAYMENT`

三段 UNION：

| 段 | 源 | 公式 | 过滤 |
|---|---|---|---|
| 1 富智云净支付 | `dwd_trade_payment_fact_v1` + `dwd_trade_refund_fact_v1` | `SUM(paid_amount - COALESCE(refund_amount,0)) AS net_amount`，再 `SUM(net_amount)`，`WHERE net_amount > 0` | **硬编码 `platform_code='FZY'`**；`paid_time >= start AND < end`（右开） |
| 2 外卖三渠道 | 订单表 | `SUM(merchant_estimated_income_amount)` | `order_status='COMPLETED' AND platform_code IN ('MEITUAN','TAOBAO','JD')` |
| 3 支付笔数 | 段 1 | `COUNT(DISTINCT platform_order_id)` | — |

> **同一张图里富智云是「净支付额」，外卖三渠道是「预计收入」**。这两列不可相加，但 UI 上并列显示。

### 2.5 商品类

| 指标 | 模板 | 公式 |
|---|---|---|
| 商品排行（销售额） | `HOME_ORDER_GOODS_RANK` | `SUM(user_pay_amount)`，`GROUP BY internal_product_id` |
| 商品排行（营业额） | 同上 `revenue_amount` | `SUM(original_amount)` |
| 商品排行（商家收入） | 同上 `merchant_income_amount` | `SUM(merchant_income_amount)` |
| 商品排行（订单数） | 同上 `order_cnt` | `COUNT(DISTINCT platform_order_id)` |
| 商品退款排行 | `HOME_ORDER_GOODS_REFUND_RANK` | 同上三种金额 + 订单数，但**额外过滤 `item_status='CANCELLED'`** |
| 商品分析收入 | `HOME_ORDER_GOODS_ANAL` | `SUM(user_pay_amount)`，JOIN 只按 `platform_order_id + brand + platform`（**不含 `order_created_date`**） |
| 商品销售额 | `HOME_ORDER_PRODUCT_REVENUE` sortNo=1 | `SUM(user_pay_amount)` |
| 餐盒收入 | 同上 sortNo=2 | `SUM(packing_fee_amount)` |
| 商品预计收入（不含餐盒） | 同上 sortNo=3 | `SUM(user_pay_amount - packing_fee_amount)` |
| 餐盒预计收入 | 同上 sortNo=4 | `SUM(packing_fee_amount)` —— **与 sortNo=2 完全相同** |

`HOME_ORDER_GOODS_RANK` 只过滤 `NF`，**没有 `RF`、没有 `4S`**。
`HOME_ORDER_GOODS_REFUND_RANK` 统计的是「已取消商品行」，**不是退款事实表**。

### 2.6 团购券核销（仅富智云）

| 指标 | 模板 | 公式 |
|---|---|---|
| 核销券数 | `HOME_ORDER_GROUP_DATA` | `COUNT(group_buy_code)` —— **非 DISTINCT** |
| 核销券数（新） | `HOME_GROUP_SALE` | `COUNT(DISTINCT group_buy_code)` |
| 核销张数 | `HOME_GROUP_SALE` | `COUNT(coupon_info_id)` |
| 实际抵扣金额 | `HOME_ORDER_GROUP_DATA` | `SUM(face_value)` |
| 商家总收入 | 同上 | `SUM(mchnt_income)` |
| 商家应得 | 同上 | `SUM(third_mchnt_income)` |
| 服务费 | 同上 | `SUM(third_service_fee)` |
| 商家优惠 | 同上 | `SUM(coupon_amt)` |
| 平台优惠 | 同上 | `SUM(plat_hong_bao)` |
| 带动消费 | `HOME_GROUP_SALE` | `SUM(mchnt_income + coupon_amt)` |
| 团购收入（大屏） | `HOME_ORDER_GROUP_BR` | `ROUND(SUM(merchant_estimated_income_amount))` —— **来自订单预计收入，不是核销表** |

核销类模板**没有 `result` 状态过滤**，撤销券（`result=-1`）会被计入。

### 2.7 会员类（仅富智云门店会员）

| 指标 | 模板 | 公式 |
|---|---|---|
| 顾客总数 | `HOME_MEMBER_ON` | `COUNT(1)`，按 `COALESCE(NULLIF(customer_phone_masked,''), NULLIF(customer_name_masked,''))` 去重；**固定 30 天窗口，忽略 `startTime`** |
| 新顾客 | 同上 | `SUM(CASE WHEN order_cnt=1 THEN 1 ELSE 0 END)` |
| 老顾客 | 同上 | `SUM(CASE WHEN order_cnt>=2 THEN 1 ELSE 0 END)` |
| 复购率 | 同上 | `ROUND(old*100.0/COUNT(1), 2)` |
| 新增会员（门店） | `HOME_MEMBER_SHOP_RANK` | `COUNT(DISTINCT open_id)`，`subscribe_date` 区间，`LIMIT 10` |
| 充值人数 | `HOME_ORDER_MEMBER_RECHANGE_RANK` | `COUNT(DISTINCT member_phone_masked)`，`LIMIT 10` |
| 充值总金额 | 同上 | `SUM(recharge_amount)` |
| 本金消耗 | `HOME_MEMBER_RIE` | `SUM(SUCCESS 本金) - SUM(REFUNDED 本金)`，单位**分** |
| 赠送消耗 | 同上 | `SUM(SUCCESS 赠送) - SUM(REFUNDED 赠送)` |
| 会员总数（大屏） | `DASH_BOARD_MEMBER` | `COUNT(DISTINCT open_id)`，`tenant_id` 固定 `769609` |
| 会员消费（大屏） | 同上 | `CAST(SUM(merchant_estimated_income_amount) AS BIGINT)`，**硬编码 `platform_code='FZY'`**，会员判定 `is_membership=1 OR customer_name_masked 非空` |

### 2.8 门店 / 区域 / 时段

| 指标 | 模板 | 公式 |
|---|---|---|
| 门店排行（预计收入） | `HOME_ORDER_SHOP_RANK` | `SUM(merchant_estimated_income_amount)`，`GROUP BY COALESCE(sg.parent_id, o.internal_shop_id)` |
| 门店排行（营业额） | 同上 `turnover` | `SUM(turnover_amount)` |
| 门店排行（订单数） | 同上 `order_cnt` | **`COUNT(*)`**（非 DISTINCT） |
| 区域排行（预计收入） | `HOME_ORDER_REGIONAL_RANKINGS` | `SUM(merchant_estimated_income_amount)`，按 `root_prov_cd`（省）或 `root_region_cd`（市）分组 |
| 区域排行（营业额） | 同上 | `SUM(turnover_amount)` |
| 区域排行（订单数） | 同上 | `COUNT(DISTINCT platform_order_id)` |
| 餐段销售额 | `HOME_ORDER_MEAL_PERIOD_SALES` | `SUM(turnover_amount)`，仅按 `completed_time` |
| 餐段订单量 | 同上 | `COUNT(DISTINCT platform_order_id)` |
| 时段销售额 | `HOME_TIME_SALE` | 同餐段 + 一行 TOTAL（`sortNo=999`，金额恒 0） |
| 全局有效订单 | 同上 TOTAL 行 | `COUNT(DISTINCT platform_order_id)` |
| 星期×餐段订单量 | `HOME_TIME_WEEK` | `SUM(CASE WHEN period_name='X' THEN 1 ELSE 0 END)`，**时间硬编码本周** |
| 小时收入 | `HOME_ORDER_OH_HOURLY` | `SUM(merchant_estimated_income_amount)`，24 或 48 槽 |
| 小时订单量 | 同上 | `COUNT(DISTINCT platform_order_id)` |

### 2.9 大屏 — `DASH_BOARD_METRICS`

| 指标 | 公式 |
|---|---|
| 营业额 | `SUM(turnover_amount)` |
| 有效订单数 | `COUNT(DISTINCT platform_order_id)` |
| 预计收入（别名 `IncomeAmount`） | `SUM(merchant_estimated_income_amount)` |
| 客单价 `avgOrderValue` | `CASE WHEN cnt=0 THEN 0 ELSE ROUND(SUM(merchant_estimated_income_amount)/COUNT(DISTINCT platform_order_id), 2) END` —— **分子是预计收入** |

时间 `paid`，过滤 `NF + RF + 4S`，**不过滤 `platformCode`/`businessScenes`/渠道**。

### 2.10 结算 / 对账

| 指标 | 模板 | 公式 |
|---|---|---|
| 结算净额（按平台） | `HOME_SETTLEMENT` | `SUM(CASE WHEN direction='CREDIT' THEN amount ELSE -amount END)`，`platform_code IN ('MEITUAN','TAOBAO','JD')` |
| 对账-外卖渠道 | `HOME_ORDER_RECONCILIATION` 段 1 | `SUM(merchant_estimated_income_amount)`，`channel_category='DELIVERY' AND channel_code IN ('TAOBAO','MEITUAN','JD')` |
| 对账-支付/核销 | 段 2 | `SUM(paid_amount)`，5 种支付方式 + 3 种核销方式 |
| 对账-手续费 | 段 3 | `SUM(payment_fee_amount)`，订单数常量 0 |
| 分账金额 | **非 Doris** | 富智云 `queryLedgerList.totalAmount`（元） |

`HOME_SETTLEMENT` 系列模板（12 个）在 OIS 侧**无任何 Java 引用**（全仓 grep 为空），当前无调用方。

---

## 3. 纯 Java 计算的指标（28 项）

| 指标 | 位置 | 公式 | 精度 |
|---|---|---|---|
| 到手率 `arrivalRate` | `OrderStatisticsService#fillRatios` | `estimatedIncome / userPayAmount * 100` | 2 位 HALF_UP |
| 折前单均 `avgPreDiscount` | 同上 | `turnoverAmount / validOrderCount` | **0 位（整数元）** |
| 折后单均 `avgPostDiscount` | 同上 | `userPayAmount / validOrderCount` | 0 位 |
| 折前人均 `avgPreDiscountPerGuest` | 同上 | `turnoverAmount / guestCount` | 0 位 |
| 客单价（网格） `avgCustomerSpending` | 同上 | `userPayAmount / guestCount` | 0 位 |
| 商品分析占比 `ratio` | `fillHomeOrderGoodsAnalRatios` | `income / SUM(topN income) * 100` | 2 位 |
| 小时占比 `ratio` | `fillHourlyTrendRatios` | `income / SUM(24h income) * 100` | 2 位 |
| 环比/同比（收入卡片） | `mergeIncome` + `calcChangeRate` | `(cur-prev)/prev*100` | 2 位；null/0 → `"-"` |
| 环比/同比（指标网格） | `mergeMetrics` + `mergeItem` | 同上，逐 MetricItem | 2 位 |
| 近 7 日 / 近 30 日收入 | `getHomeIncomeWindow` | 两次 `HOME_ORDER_INCOME` | — |
| 营收汇总环比 | `getHomeMetricsBrand` | 本期 vs 上一等长周期 | 2 位 |
| 商品收入环比 | `mergeProductRevenue` | 本日 vs 前一日 | 2 位 |
| 门店销售汇总行 | `buildHomeMetricsSaleSummary` | 各门店行逐列相加 | — |
| 核销金额 `verificationAmount` | `convertMoney` | `merchantIncome + merchantCoupon` | 分→元 |
| 支付方式合并 | `mergePaymentByName` | 按中文名合并，笔数/金额相加 | — |
| 对账渠道补齐 | `fillChannelRows` | 按枚举补 0 行 | — |
| 对账汇总行 | `buildSummaryRows` | 4 类汇总 + `TOTAL_INCOME` 走 `HOME_ORDER_INCOME` | — |
| 对账订单量合计 | `sumOrderCount` | 各渠道 `orderCount` 相加 | **存在重复计数** |
| 对账环比 | `calcChangeRate` | `(today-prev)/prev*100` | 分母 0 → `0.00` |
| 大屏会员消费占比 | `queryMemberBusiness` | `memberConsumeAmount / incomeAmount * 100` | — |
| 大屏外卖客单价 | `queryTakeoutBusiness` | `takeoutIncome / orders` | — |
| 大屏团购客单价 | `queryGroupBuyBusiness` | `groupIncome / verifyCount` | — |
| 大屏堂食占比 | `queryTodaySummary` | `dineIn / income * 100` | — |
| 大屏外卖+团购占比 | 同上 | `(takeoutIncome + groupIncome) / income * 100` | — |
| 大屏在营门店数 | `nationwideStoreCount` | 富友门店接口 + **硬编码补偿 `153`** | — |
| 大屏省份/城市门店分布 | `getProvinceStatistics` / `getStoreCityInfo` | 富友分页拉全量后按省汇总 | — |
| 大屏分钟趋势（全国） | `queryRevenueTrendFromTable` | 读本地表 `scs_revenue_trend` | — |
| 订单商品明细补全 | `populateOrderItems` 等 | 按 `(platformCode, orderCreatedDate)` 分批调 `HOME_ORDER_GOODS_DETAILS_v2` | — |

---

## 4. 口径不一致清单（逐条，均可复核）

### 4.1 字段名与语义错位

| # | 问题 | 证据 |
|---|---|---|
| 1 | `OrderSummaryVO.revenueAmount` 注释写「订单营业额」，SQL 实为 `SUM(merchant_estimated_income_amount)`；同模板 `turnoverAmount` 才是 `turnover_amount`。**两个中文名与列名正好互换** | `HOME_ORDER_SUMMARY` |
| 2 | `HomeOrderGoodsAnalVO.income` = `SUM(user_pay_amount)`；`HourlyTrendVO.income` = `SUM(merchant_estimated_income_amount)`。同名 `income` 两种含义 | `HOME_ORDER_GOODS_ANAL` / `HOME_ORDER_OH_HOURLY` |
| 3 | `HOME_ORDER_PRODUCT_REVENUE` 的「商品预计收入（不含餐盒）」= `SUM(user_pay_amount - packing_fee_amount)`，与「预计收入」无关 | 同模板 sortNo=3 |
| 4 | 餐盒收入（sortNo=2）与餐盒预计收入（sortNo=4）**表达式完全相同** | 同模板 |
| 5 | `DASH_BOARD_METRICS.IncomeAmount` 别名首字母大写，VO 需 `@JsonAlias` | SQL + `DashboardMetricsVO` |
| 6 | `HOME_SHOP_LIST` 的 `shopTypeName`/`openStateName` 列名带 Name，SQL 已返回中文，但 Java 又翻一次 | SQL `CASE` + `AdminOrderStatisticsService#toShopRows` |

### 4.2 时间口径不一致

| 口径 | 使用它的模板 |
|---|---|
| `paid_time`（支付时间） | `HOME_ORDER_SUMMARY`、`DASH_BOARD_METRICS`、`*_TODAY` 系列、`HOME_ORDER_METRICS_TREND`、订单/退款/异常/预订单列表、`HOME_PAYMENT_LIST`、`HOME_PAYMENT_TREND(_SOME)` |
| `completed_time` OR `appointment_time` | `HOME_ORDER_INCOME`、`HOME_ORDER_CHANNEL_v2`、`HOME_ORDER_METRICS`、`HOME_ORDER_HOURLY`、`HOME_ORDER_TURNOVER_7D_TREND`、`HOME_ORDER_SHOP_RANK`、`HOME_ORDER_REGIONAL_RANKINGS`、`HOME_ORDER_PAYMENT`、`HOME_PAYMENT_DIS`、`HOME_PAYMENT_YH`、`HOME_ORDER_RECONCILIATION`、`HOME_ORDER_GROUP_BR`、`HOME_ORDER_GOODS_ANAL` |
| **仅 `completed_time`** | `HOME_ORDER_MEAL_PERIOD_SALES`、`HOME_TIME_SALE`、`HOME_ORDER_OH_HOURLY`、`HOME_TIME_WEEK` |
| `paid_time` 右开区间 `>= AND <` | `HOME_ORDER_GOODS_RANK`、`HOME_ORDER_GOODS_REFUND_RANK`、`HOME_ORDER_PRODUCT_REVENUE` |
| 忽略入参（固定窗口） | `HOME_MEMBER_ON`（固定 30 天）、`HOME_TIME_WEEK`（硬编码本周） |

**量化影响**（VERIFIED，2026-12-15~21 单周）：

| 口径 | 订单数 | 营业额（分） |
|---|---|---|
| `paid_time` 窗口 | 975,571 | 2,006,641,707 |
| `completed_time`/`appointment_time` 窗口 | 973,683 | 2,000,204,469 |
| 差异 | -1,888 | **-6,437,238（约 6.4 万元）** |

即：同一周、同一品牌，「首页汇总」和「营收详情」的营业额相差约 0.32%。这是**同一天数据在两张屏上不一致**的直接证据。

### 4.3 状态 / 退款口径不一致

| 模板 | `NF` | `RF` | `4S` | 后果 |
|---|---|---|---|---|
| `HOME_ORDER_SUMMARY` | 聚合内 | 聚合内 | ✅ | `refundOrderCount` 反向统计全退单 |
| `HOME_ORDER_INCOME` / `_TODAY` / `HOME_ORDER_METRICS` / `HOME_ORDER_CHANNEL_v2` / `DASH_BOARD_METRICS` | ✅ | ✅ | ✅ | 基准 |
| `HOME_ORDER_GOODS_RANK` / `HOME_ORDER_GOODS_REFUND_RANK` / `HOME_ORDER_PRODUCT_REVENUE` | ✅ | ❌ | ❌ | 含全退、含取消单 |
| `HOME_ORDER_GOODS_ANAL` | ✅ | ✅ | ❌ | 含 CANCELLED/INVALID 单 |
| **`HOME_PAYMENT_TREND` / `_SOME`** | ❌ | ❌ | ❌ | **完全无状态过滤** |
| **`ORDER_LIST_V2`** | ✅ | ❌ | ❌ | 列表含全退 |
| **`ORDER_REFUND_LIST`** | ❌ | ❌ | ❌ | 仅 `refund_status != 'NONE'` |
| 核销类 | n/a | n/a | n/a | 无 `result` 过滤，撤销券计入 |

### 4.4 去重方式不一致（同一中文指标）

| 指标 | 模板 A | 模板 B | 差异 |
|---|---|---|---|
| 订单数 | `HOME_ORDER_SHOP_RANK.order_cnt` = `COUNT(*)` | `HOME_ORDER_REGIONAL_RANKINGS.order_cnt` = `COUNT(DISTINCT platform_order_id)` | 门店排行按行数 |
| 核销券数 | `HOME_ORDER_GROUP_DATA` = `COUNT(group_buy_code)` | `HOME_GROUP_SALE` = `COUNT(DISTINCT group_buy_code)` | 非 DISTINCT vs DISTINCT |
| 星期×餐段 | `HOME_TIME_WEEK` = `SUM(CASE...THEN 1)` | 其他 = `COUNT(DISTINCT platform_order_id)` | 多支付行会重复计数 |

### 4.5 硬编码与跨品牌污染

| 位置 | 硬编码内容 | 风险 |
|---|---|---|
| `DASH_BOARD_SHOP` | `brand_id = 346835386368528384`、`root_group_key = '2068084'`、美团店号重映射 `353289495258869761 ↔ 371227474107314176` | 该模板与入参 `brandId` 无关 |
| `DASH_BOARD_MEMBER` / `DASH_BOARD_MEMBER_TREND` | `platform_code = 'FZY'` | 大屏会员消费只含堂食 |
| `HOME_ORDER_PAYMENT` 段 1 | `platform_code = 'FZY'` | 支付构成第一段只含富智云 |
| `HOME_GROUP_TOP` | `LIMIT 10` | — |
| `HOME_SHOP_TREE` / `HOME_SHOP_TU` | `LIMIT 1000` / `LIMIT 5000` | 超限静默截断 |
| `DashboardV2ServiceImpl` | 在营门店数 `+153` | 无法从数据复现 |
| `HOME_ORDER_GROUP_BR` | JOIN 缺 `platform_code` | 跨平台同号订单串行 |

### 4.6 精度损失

| 位置 | 问题 |
|---|---|
| `fillRatios` 的 `safeDiv(..., 0)` | 4 个单均/人均指标全部四舍五入到**整数元** |
| `DASH_BOARD_MEMBER.memberConsumeAmount` | `CAST(SUM(...) AS BIGINT)` 截断小数分 |
| `HOME_MEMBER_LIST` | SQL 已 `ROUND(x/100.0,2)` 转元，与 `HOME_MEMBER_RIE`（返回分）单位不同，靠 VO 类型区分 |

### 4.7 参数层不一致

| 问题 | 影响 |
|---|---|
| 渠道参数三套名（`channelCodeList` / `channelTypeList` / `channelCategoryList+srcPaymentMethodList`） | 前端需按屏区分 |
| `HOME_ORDER_GROUP_DATA.platformOrderId` 是 LIKE，`HOME_ORDER_GROUP_LIST.search` 是 `=` | 同一搜索框两种行为 |
| `HOME_ORDER_GROUP_LIST` 的 `infoId` 参数在 DTO 中不存在 | 游标分页不可达 |
| `DASH_BOARD_METRICS` DTO 声明 `platformCode`/`businessScenes`/`channelCategoryList` 但模板不公开 | 非空下发会对端报 13222 |
| `HOME_ORDER_MEMBER_TREND_SOME.brandId.maxLength=253`（其余 255） | 疑似笔误 |

### 4.8 模板治理状态

| 状态 | 数量 | 举例 |
|---|---|---|
| 总模板 | 120 | — |
| 启用且未删 | 101 | — |
| 已删（`del_flag=1`） | 9 | `HOME_ORDER_DETAIL`、`ORDER_LIST`、`SHOP_CHANGE` 等 |
| **启用但 OIS 未引用** | 37 | 多个 `_CODEX_FIX` + 11 个 `HOME_SETTLEMENT*` + `LIST_TEST`、`HOME_GOODS_LIST`、`HOME_TURNOVER_LIST` 等 |
| **悬空**（`enabled=0 AND del_flag=0`） | 10 | 由 `120 − 101 − 9` 推得；已确认包含 `HOME_ORDER_SUMMARY_CODEX_FIX`、`ORDER_LIST_V2_CODEX_FIX`、`PRE_ORDER_LIST_V2_CODEX_FIX`、`HOME_ORDER_TURNOVER_7D_TREND_CODEX_FIX` 四个，其余六个本次未逐条列出（见 UNKNOWN U-7） |
| 枚举引用但库中禁用 | **0**（已逐条核验 64 个枚举码） |

> 口径说明：`TradeAnalyticsTemplate` 枚举共 **64** 项（实测 `grep` 计数），与库中启用的 101 个模板不是一一对应——OIS 只消费其中 64 个，另有 37 个启用模板无人调用。三个数字（120 / 101 / 64）互相独立，不可互相推导。

`_CODEX_FIX` 系列与 OIS 引用版的语义差异（抽样）：

| 模板 | OIS 引用版 | `_CODEX_FIX` 版 |
|---|---|---|
| 渠道构成 | `SUM(merchant_estimated_income_amount)` / `SUM(turnover_amount)` / `COUNT(DISTINCT ...)` | `SUM(user_pay_amount - order_refund_success_amount - gift_amount)` / `SUM(order_discount_base_amount)` / `COUNT(*)` |
| 支付构成 | 富智云净额 + 外卖预计收入两段 | 只查 payment 表按 `payment_method` 分组，`COUNT(DISTINCT brand,platform,payment_id)` |
| 门店排行 | `dim_unified_shop_wide` | `dim_trade_shop_id_mapping` + `dim_trade_shop_group` |

> 即：`_CODEX_FIX` 是一次未完成的口径重写，多个处于启用态但无人调用。它们不是「备份」，因为 `enabled=1` 意味着可以被任意 `templateCode` 调用。

---

## 5. 数据血缘图

```mermaid
flowchart LR
  subgraph SRC["来源报文"]
    MTC["美团回调 + 详情查询"]
    JDC["京东回调 + 详情/拆分/售后原包"]
    TBC["淘宝回调 + 217/退款快照"]
    FZC["富智云订单/支付推送 + 券核销查询"]
  end

  subgraph STG["Storage 原文（MySQL 100 分片）"]
    RAW[("storageId + payloadSha256")]
  end

  subgraph FACT["Doris 事实层"]
    OF[("dwd_trade_order_fact_v1<br/>turnover / user_pay<br/>merchant_estimated_income<br/>merchant_income / refund_success")]
    OIF[("dwd_trade_order_item_fact_v1")]
    ODF[("dwd_trade_order_discount_fact_v1<br/>benefit / merchant_bear / platform_bear")]
    PF[("dwd_trade_payment_fact_v1<br/>paid_amount / payment_fee<br/>stored_value_principal/gift")]
    RF[("dwd_trade_refund_fact_v1<br/>refund_amount / turnover_refund_amount")]
    RIF[("dwd_trade_refund_item_fact_v1")]
    RFD[("dwd_trade_recharge_fact_v1")]
    SEF[("dwd_trade_settlement_entry_fact_v1")]
    GBV[("dwd_trade_group_buy_verification_fact_v1")]
    SMF[("dwd_store_member_info_fact")]
    BMF[("dwd_member_info_fact_v1")]
  end

  subgraph AGG["Doris 汇总层"]
    DWS1[("dws_trade_order_settlement_v1")]
    DWS2[("dws_trade_shop_daily_reconciliation_v1")]
  end

  subgraph DIM["维度"]
    UW[("dim_unified_shop_wide")]
    SG[("dim_trade_shop_group")]
    SIM[("dim_trade_shop_id_mapping")]
    GP[("dim_goods_product_v1 / _source_v1")]
    RG[("dim_region")]
  end

  subgraph MET["指标（SQL 模板）"]
    M1["营业额 / 预计收入 / 订单数"]
    M2["渠道构成 / 支付构成"]
    M3["商品排行 / 商品分析"]
    M4["团购核销"]
    M5["会员指标"]
    M6["门店 / 区域 / 时段排行"]
    M7["大屏指标"]
    M8["结算 / 对账"]
  end

  SRC --> RAW --> OF & OIF & ODF & PF & RF & RIF & RFD & GBV
  SRC --> SMF
  SEF --> DWS1
  OF & SEF --> DWS2
  UW & SG & SIM & RG --> M6
  GP --> M3
  OF --> M1 & M2 & M3 & M6 & M7 & M8
  ODF --> M1 & M2 & M5
  PF --> M1 & M2 & M5 & M8
  RF --> M2 & M8
  RIF --> M3
  RFD --> M5
  GBV --> M4
  SMF & BMF --> M5
  SEF & DWS1 & DWS2 --> M8
  DWS1 -.->|"回写 merchant_income_amount"| OF
```

### 5.1 关键血缘：`merchant_income_amount` 是回写的

```text
账单页（京东/美团/淘宝）
  → dwd_trade_settlement_entry_fact_v1（按 bill_date 明细）
  → dws_trade_order_settlement_v1（按 bill_date + platform + brand + order 汇总净额）
  → 回写 dwd_trade_order_fact_v1.merchant_income_amount
```

这条链意味着：**订单事实表的一个字段由账单反向填充**，不是纯事件驱动的。因此「订单表 + 账单表」之间存在写依赖顺序，重算时不能只重算订单。

### 5.2 关键血缘：`turnover_amount` 是 Reducer 计算列

```text
订单/商品/优惠事实（Reducer 内合并后）
  → OrderTurnoverCalculator（按渠道公式）
  → turnover_amount（含 NULL 语义：未知而非 0）
  → 独立写入通道（按订单身份 + 单调写仓序号，不依赖本次事件是否有 CORE/DETAIL 写权）
```

这条链的关键约束：**优惠单独变化也会更新订单营业额**，所以营业额不属于 CORE 内容指纹，也不推进 CORE 版本。

---

## 6. 指标可用性评估

### 6.1 可直接使用的指标（口径清晰、覆盖率 >99%）

| 指标 | 原因 |
|---|---|
| 营业额（`turnover_amount`） | 公式在数据上验证通过（淘宝 100%、富智云 100%、美团 98.2%） |
| 用户支付（`user_pay_amount`） | 四渠道 100% 覆盖 |
| 有效订单数（`COUNT(DISTINCT platform_order_id)`） | 语义明确 |
| 渠道构成 | `channel_code` 有值率 100% |
| 门店排行 / 区域排行 | `internal_shop_id` 覆盖率 100%（近 12 月） |

### 6.2 需谨慎使用的指标

| 指标 | 风险 |
|---|---|
| 预计收入（`merchant_estimated_income_amount`） | 美团 99.2%、京东 97.5% 有值；且「是否扣退款」在不同模板不同 |
| 商家净收入（`merchant_income_amount`） | 仅 88% 有值（账单未齐即 NULL），且外卖三渠道依赖账单链 |
| 商品维度指标 | 美团/淘宝内部商品 ID 几乎全空，`GROUP BY internal_product_id` 会把绝大多数行归到 NULL |
| 退款指标 | `turnover_refund_amount` 在四渠道历史行上几乎全 NULL |
| 支付构成 | 外卖三渠道标准支付方式全为 `OTHER` |
| 会员指标 | 仅富智云；且 `HOME_MEMBER_ON` 固定 30 天窗口 |

### 6.3 不可直接使用的指标

| 指标 | 原因 |
|---|---|
| 投诉类 | 事实表 0 行，`complaint_status` 恒 NONE |
| 结算科目细分（佣金/服务费/配送费/索赔/补偿） | 五类枚举生产 0 行 |
| 团购核销「核销券数」 | 两个模板两种算法（非 DISTINCT vs DISTINCT） |
| 大屏客单价 | 分子是预计收入，与「折后单均」口径不同 |
| 大屏门店分布 | 模板硬编码另一品牌 |

---

## 7. 本次未能确认（UNKNOWN）

| # | 项 | 原因 |
|---|---|---|
| U-1 | 112 次质检运行的结果分布 | 只确认表存在与行数，未展开 `quality_run` 明细 |
| U-2 | `HOME_SETTLEMENT*` 12 个模板的实际调用方 | OIS 内 grep 为空，但可能存在其他调用系统 |
| U-3 | `_CODEX_FIX` 启用模板是否有外部调用 | 只能确认 OIS 未引用；具体启用个数本次未能重新查询（隧道中断） |
| U-4 | `scs_revenue_trend` 本地表的写入延迟与准确性 | 需运行时观察定时任务 |
| U-5 | 富友直连（非 Doris）指标的稳定性 | 需实际调用富友接口，超出只读边界 |
| U-6 | 各指标在业务侧的实际使用频次 | 需访问日志，未提供 |
| U-7 | 10 个悬空模板的完整名单 | 由 `120−101−9` 推得总数，仅确认其中 4 个；其余 6 个需重新查询（MySQL 隧道在本次末尾中断，连接被重置） |
