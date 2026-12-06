# 15 调度与恢复

## 结论

已检查的主机上没有 XXL-JOB、DolphinScheduler 或类似调度平台进程。trade-flow 的定时工作在 Ingress 和 Analytics 进程内，用 Spring `@Scheduled`。进程在跑，只说明这些 Bean 有机会被触发，不说明每一次 Cron 都成功执行过。

证据 PE-15-001：2026-12-06 16:45，Analytics 与 Ingress 为 running。调度平台进程 `NOT_FOUND`。

`dws_trade_shop_daily_reconciliation_v1` 在 2026-12-06 10:00:37 有元数据更新。这只说明该表在接近 10:00 被写过，不说明 Cron 每次都成功。

## 代码中的任务

状态 `INFERRED`。清单来自 `ClusterScheduledAdoptionContractTest` 和总览，对应 HEAD `240f117e`。

带集群 Redis 租约的任务：

| 任务名 | 租约 |
|---|---|
| `canonical-flush` | 500 秒 |
| `fact-write` | 100 秒 |
| `fuiou-group-buy-verification-sync` | 600 秒 |
| `fuiou-group-buy-verification-yesterday-sync` | 600 秒 |
| `fuiou-store-member-sync` | 1800 秒 |

总览中的时钟：

| 任务 | 时间 | 备注 |
|---|---|---|
| 门店日对账、外卖账单登记 | 每天 10:00 `Asia/Shanghai` | 账单自动拉取总览写默认关闭 |
| 富智云门店会员 | 每 30 分钟，最近 6 小时涉及的自然日 | |
| 富友失败回调 | 07:00–23:00 整点，历史扫描 02:00 | 每轮最多 4000 条 |
| Storage 归档 | 代码中有 Cron 常量，本次没有把 Cron 从运行配置再读一遍 | |
| 美团 / 京东 / 淘宝 pickup | `fixedDelay` 5 秒或配置常量 | 另有 Kafka 延迟档唤醒 |

恢复手段在总览里包括：MySQL 任务重扫、Kafka 延迟重试、死信隔离、DW Ops 上的历史回灌和按订单重算。DW Ops 进程健康是 `VERIFIED`。这些恢复动作在采集窗口有没有执行，`NOT_FOUND`。

人工补拉、回灌和重放需要写操作或内部签名调用。本次没有触发，状态 `NOT_APPLICABLE` 对于“调查本身”，对“生产是否具备该能力”仍是 `INFERRED`。

没有任务执行表的查询，所以失败记录、超时和告警投递都是 `BLOCKED`。
