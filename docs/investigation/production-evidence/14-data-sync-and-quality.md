# 14 数据同步与数据质量

## 两条路径，不要合成一条

| 路径 | 本次证据 | 状态 |
|---|---|---|
| 交易报文：Ingress → MySQL 账本 → Kafka 唤醒 → Analytics → Doris | 两端进程 UP，Doris 池 UP，`doris_rw` 在写 `dwd_trade_*_fact_v1` | PARTIALLY_VERIFIED |
| 主数据 CDC：Flink 从 MySQL 复制 shop、商品、会员 | 作业代码和属性存在；已查主机没有 Flink 进程 | NOT_FOUND on checked hosts |

交易同步不是“MySQL 表原样 CDC 到 Doris”。订单事件在 MySQL 里保存储指针，金额列在 Analytics 映射后写入 Doris。这是总览和 11 月结构报告的共同说法，本次没有对照一行数据。

## 代码中的同步机制

状态 `INFERRED`：

- 物理版本 `v1`。current 视图是稳定查询名。
- 写前用 Redis 做 Doris 版本额度。Redis 在 Analytics 健康检查中为 UP，额度键是否有效没有读。
- 实时与回灌共用 1–6 个物理写槽。Stream Load 调度上限 15，来源保底富智云 6、淘宝 3、美团 3、京东 3。
- 普通 Flush 尝试上限 5 次。同单后继版本等待前序确认。
- 删除：完整重算是先写新版本、核实后移除低号旧成员。实时增量仍可能走原规则。没有生产删除事件样本。
- 延迟：没有采集 Doris 事务时间和来源接收时间的差值。FE 日志里能看到事务提交，但没有把它和业务时间对齐。

## 质量

`trade_analytics` 里四张 `trade_analysis_quality_*` 已经不在。质量检查因此不能再说还落在这四张表上。`trade_query` 另有四张 `quality_*` 表，`quality_run` 的 `UPDATE_TIME` 是 2026-12-06 12:00:08。

`dws_trade_shop_daily_reconciliation_v1` 的 `UPDATE_TIME` 是 2026-12-06 10:00:37，和设计中的每天 10:00 对上了时间，不能代替对账结果正确的证明。没有做 MySQL 与 Doris 的逐行对账。
