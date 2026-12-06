# 01 已有调查资产盘点

采集时间：2026-12-06 16:42 之后的本地阅读。生产窗口内没有重复导出这些历史材料。

## 结论

V2 仓库里已经有美团脱敏样本和接入说明。旧系统 2026-11-23 的 MySQL / Doris 结构核验在另一个仓库，日期早于其后合入的 SQL，本次没能重新 `SHOW CREATE TABLE`，所以那份结构清单是历史证据，不是当前生产结构。

## 证据

| 编号 | 对象 | 状态 | 来源 | 时间 | 结论 | 局限 |
|---|---|---|---|---|---|---|
| PE-01-001 | V2 文档索引 | VERIFIED | `data-platform/docs/README.md` | 2026-12-06 | 调查开始前没有 `docs/investigation/` | 只说明 V2 仓库，不说明公司其他目录 |
| PE-01-002 | 美团样本 | VERIFIED | `docs/integration/samples/meituan/manifests/sample-inventory.md` | 样本核验日 2026-12-06 | 已有非接单订单状态、配送、出餐、部分退款 form。没有接单已支付推送、全额退款、独立支付回调 | 样本是历史库抽取后的脱敏文件，不是本次新查 |
| PE-01-003 | 美团接入边界 | VERIFIED | `docs/integration/meituan-waimai-ingestion.md` | 2026-12-06 | 写明旧系统把订单 `total` 写成支付事实的做法不作为 V2 依据 | 这是 V2 约束，不是旧系统运行日志 |
| PE-01-004 | 2026-11-23 库结构 | PARTIALLY_VERIFIED | `mtx-data-platform/docs/investigation/round-01/06-DB-01-06trade-flow 生产数据库实际结构核验与 DDL 差异报告.md` | MySQL `NOW()` 2026-11-23 14:01:46 | 当时 MySQL 8.0.45、`172.21.0.7`；`trade_flow` 216 张表（16 逻辑 + 200 分表）；`trade_analytics` 45 张表；Doris `doris-4.0.7-rc02-35854e7e92a` | 此后仓库有 12 月 SQL。本次账号不能查表结构 |
| PE-01-005 | 数仓分层梳理 | INFERRED | `mtx-data-platform/docs/investigation/trade-flow-warehouse-layers.md` | 2026-12-02，基线 `f261de83` | 订单不走 Flink；Flink CDC 被描述为主数据复制 | 文档基线早于当前 `240f117e`，且不是本次进程清单 |
| PE-01-006 | 旧系统总览 | INFERRED | `trade-flow/docs/project-overview.md` | 随 `240f117e` | 描述 Ingress、Analytics、Query、Kafka、Doris、Storage 职责 | 总览不是运行证明 |

## 本次必须重核、但窗口结束后仍未重核的项

- `trade_flow` / `trade_analytics` / `trade_warehouse` 的当前表清单和 DDL。
- 200 张 Storage 分表是否仍与 11 月 23 日签名一致。
- 12 月 1 日至 4 日仓库 SQL 是否已经在生产执行。
- Nacos `prod` 命名空间 20 条配置的 Data ID。
- Kafka 全量 Topic、分区、消费组和 Lag。
- Flink Job 是否在未检查的主机上运行。
- `trade-query` 是否在 ai 主机运行。总览写的是规划部署在 ai 主机，本次没有登录该主机。

## 过期风险

2026-11-23 的表数量和“与 init SQL 无实质差异”只对那一天成立。当前 `trade-flow/docs/sql/` 在该日之后至少还有这些脚本，执行与否本次为 `BLOCKED`：

- `trade-flow-2026-12-01.sql`
- `trade-flow-analysis-outbox-drop-2026-12-02.sql`
- `trade-analytics-2026-12-01.sql`
- `trade-analytics-2026-12-02.sql`
- `trade-analytics-flush-revisions-2026-12-01.sql`
- `trade-analytics-quality-retirement-2026-12-03.sql`
- `trade-doris-2026-12-04.sql`
- `trade-doris-shop-reconciliation-2026-12-04.sql`
- `trade-query-2026-12-03.sql`
