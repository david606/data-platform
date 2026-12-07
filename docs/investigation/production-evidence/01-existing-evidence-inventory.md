# 01 已有调查资产盘点

采集时间：2026-12-06 16:42 之后的本地阅读。生产窗口内没有重复导出这些历史材料。

## 结论

V2 仓库里已经有美团脱敏样本和接入说明。2026-11-23 的结构核验在另一个仓库。2026-12-06 17:20 用只读账号重查了当前库表，11 月 23 日清单不再代表今天的对象集合。

## 证据

| 编号 | 对象 | 状态 | 来源 | 时间 | 结论 | 局限 |
|---|---|---|---|---|---|---|
| PE-01-001 | V2 文档索引 | VERIFIED | `data-platform/docs/README.md` | 2026-12-06 | 调查开始前没有 `docs/investigation/` | 只说明 V2 仓库，不说明公司其他目录 |
| PE-01-002 | 美团样本 | VERIFIED | `docs/integration/samples/meituan/manifests/sample-inventory.md` | 样本核验日 2026-12-06 | 已有非接单订单状态、配送、出餐、部分退款 form。没有接单已支付推送、全额退款、独立支付回调 | 样本是历史库抽取后的脱敏文件，不是本次新查 |
| PE-01-003 | 美团接入边界 | VERIFIED | `docs/integration/meituan-waimai-ingestion.md` | 2026-12-06 | 写明旧系统把订单 `total` 写成支付事实的做法不作为 V2 依据 | 这是 V2 约束，不是旧系统运行日志 |
| PE-01-004 | 2026-11-23 库结构 | PARTIALLY_VERIFIED | `mtx-data-platform/docs/investigation/round-01/06-DB-01-06trade-flow 生产数据库实际结构核验与 DDL 差异报告.md`；2026-12-06 17:20 的 `information_schema` | 历史 `NOW()` 2026-11-23 14:01:46；本次 MySQL `NOW()` 2026-12-06 17:20:33 | 11 月 23 日是 216 / 45 张表。当天已变成 `trade_flow` 215、`trade_analytics` 43，并出现 `trade_query` 4 张表和 Doris 对账表 | 只对照了对象名和点名的列，没有逐列重放整份 DDL |
| PE-01-005 | 数仓分层梳理 | INFERRED | `mtx-data-platform/docs/investigation/trade-flow-warehouse-layers.md` | 2026-12-02，基线 `f261de83` | 订单不走 Flink；Flink CDC 被描述为主数据复制 | 文档基线早于当前 `240f117e`，且不是本次进程清单 |
| PE-01-006 | 旧系统总览 | INFERRED | `trade-flow/docs/project-overview.md` | 随 `240f117e` | 描述 Ingress、Analytics、Query、Kafka、Doris、Storage 职责 | 总览不是运行证明 |

## 17:20 已重核

- `trade_flow`、`trade_analytics`、`trade_query`、`trade_warehouse` 的当前表名。见 12、13。
- Storage 分表仍是 100 + 100，每组内部列签名只有一个。没有和 11 月 23 日的列清单逐列比对。
- 12 月脚本点名的对象：投递两表和质量四表已不在；`wait_dependency`、两条 flush revision、`payment_fee_amount`、`merchant_income_amount`、`trade_query` 四表和 `dws_trade_shop_daily_reconciliation_v1` 已在。这证明效果在库里，不能证明执行的就是仓库里的那份文件。

## 仍未重核

- Nacos `prod` 命名空间 20 条配置的 Data ID。
- Kafka 全量 Topic、分区、消费组和 Lag。
- Flink Job 是否在未检查的主机上运行。
- `trade-query` 进程是否在 ai 主机运行。库 `trade_query` 已经在这台 MySQL 上，服务进程仍未看到。

## 过期风险

2026-11-23 的表数量只对那一天成立。下列脚本的点名对象已在 17:20 对照，状态见 12 和 13：

- `trade-flow-2026-12-01.sql`
- `trade-flow-analysis-outbox-drop-2026-12-02.sql`
- `trade-analytics-2026-12-01.sql`
- `trade-analytics-2026-12-02.sql`
- `trade-analytics-flush-revisions-2026-12-01.sql`
- `trade-analytics-quality-retirement-2026-12-03.sql`
- `trade-doris-2026-12-04.sql`
- `trade-doris-shop-reconciliation-2026-12-04.sql`
- `trade-query-2026-12-03.sql`
