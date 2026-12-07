# 10 优惠与金额规则

本次没有读取生产金额列，也没有重放舍入。金额规则以旧系统 CDM 设计和 V2 已核验样本边界为准，状态是 `INFERRED`，样本部分另标。

权威细节仍在 `trade-flow/docs/design/doris/多平台CDM基础事实表设计.md` 和 `多平台Fact字段映射.md`。本文件只记录会影响 V2 闭环、且不能从同名字段猜测的规则。

## 不能混用的字段

| 观察 | 含义 | 状态 |
|---|---|---|
| 美团非接单回调使用 `originalPrice`、`total`、`poiReceiveDetail` | 不是接单必接文档里的另一套字段名。`total` 不是支付流水 | VERIFIED 对 2026-12-06 样本和 V2 说明 |
| 美团订单详情查询响应使用 `original_price`、`poi_receive_detail` | 查询响应不能当回调原文。旧仓库示例含未脱敏信息，V2 没有复制 | VERIFIED 作为排除项 |
| 商品行金额和订单金额 | 分层笔记写明直接对商品行 `SUM` 会把订单金额放大。每个指标只从一个归属事实聚合 | INFERRED |
| 缺失金额 | CDM 用 DIRECT、DERIVED、NULL_NA、NULL_UNAVAILABLE、PENDING_MAPPING、PENDING_PAYLOAD、DROP。未知不用 0 填充 | INFERRED |
| 京东优惠承担 | 缺少某项 SKU 拆分时，承担金额留空。只有订单、运费、包装或餐盒费和全部 SKU 共同证明没有优惠时，才接受空优惠集合 | INFERRED |
| 富智云实收 | 按可信同单收退款修正，不直接用订单原价 | INFERRED |
| 配送费、打包费、服务费、平台承担、商家承担 | 四套平台的列映射都在 CDM 字段映射文档。同名列不自动同义 | INFERRED。本次没有抽四平台各一行对照 |

## 精度

历史库结构报告记录过金额列，但那是 2026-11-23 的 DDL。当前精度、舍入和中间计算用的小数位，本次 `BLOCKED`。V2 在重新核对生产列类型之前，不要从旧 init SQL 假定标度仍然有效。

## 结算和日对账

总览写：外卖日账单自动拉取默认关闭，保留单门店、单账期的签名触发。门店日对账每天北京时间 10:00 汇总前一日。会员支付只统计本金。京东账单未写齐时取订单收入。这些是设计中的金额口径，不是本次任务成功记录。

Doris 审计尾部出现 `dwd_trade_order_discount_fact_v1`、`dwd_trade_settlement_entry_fact_v1` 和优惠 current 视图。表被访问是 `PARTIALLY_VERIFIED`。优惠分摊公式没有从 SQL 文本还原，因为审计摘录时去掉了字面量，也不能把 SQL 正文带出。
