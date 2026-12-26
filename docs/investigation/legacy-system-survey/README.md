# 现存业务数据系统全景调研（R1–R6）

- 文档类型：**调查记录**（非权威）。不替代 `docs/architecture/`、`docs/integration/` 中的任何权威条目，也不构成业务架构分离方案。
- 调研对象：
  - 数据处理系统 `trade-flow`，分支 `main`，HEAD `2d56d39ce999b6b880dcfc35e43d6b96380e9699`（2026-12-24）。
  - 指标展示系统 `ruoyi-ois`（`sample_repository/ruoyi-modules/ruoyi-ois`），分支 `master`，HEAD `8d2ac0dec256131e1cc701de20d5aaf93ddb8f2a`（2026-12-22）。
  - 对照目标 MTX Data Platform Developer Edition，分支 `feature/developer-edition-example`，HEAD `ca138e75112744a0a4cde5ce7e8f208d07a99468`（2026-12-25）。
- 采集时间：2026-12-25，只读窗口。
- 只读账号：Doris `doris_read_only`（`trade_warehouse`）、MySQL `flink_cdc`（`trade_flow` / `trade_analytics` / `trade_query`）。
- 边界：本次未修改任何代码、配置、DDL、数据或运行环境；未执行写入、删除或业务操作；未记录任何密钥、Token、密码或可识别个人的字段值。

## 状态词

| 状态 | 含义 |
|---|---|
| VERIFIED | 本次在生产只读库或当前代码中直接看到 |
| PARTIALLY_VERIFIED | 看到一部分，关键缺口仍在 |
| INFERRED | 只来自代码、配置或设计文档，本次未在运行实例上核对 |
| NOT_FOUND | 本次范围内没找到 |
| UNKNOWN | 证据不足，明确不推断 |

代码与设计文档都不能单独支撑 VERIFIED；设计文档描述的规则只有在代码或数据中能对上时才记为已实现。

## 交付清单

| 编号 | 文件 | 内容 |
|---|---|---|
| R1 | [R1-existing-system-architecture.md](R1-existing-system-architecture.md) | 现存系统全景架构、部署单元、模块职责、运行时组件与存储足迹 |
| R2 | [R2-four-channel-ingestion-inventory.md](R2-four-channel-ingestion-inventory.md) | 四渠道接入方式、接口、报文、业务对象、出站查询与限流清单 |
| R3 | [R3-doris-data-model.md](R3-doris-data-model.md) | Doris 数据模型、表关系、键模型、分区、视图与 MySQL 侧状态表 |
| R4 | [R4-business-rules-and-unified-model.md](R4-business-rules-and-unified-model.md) | 解析、清洗、标准化、关联、去重、状态处理与统一业务模型分析 |
| R5 | [R5-metric-dictionary-and-lineage.md](R5-metric-dictionary-and-lineage.md) | 业务指标字典、计算公式、数据来源、统计口径与血缘 |
| R6 | [R6-capability-gap-vs-developer-edition.md](R6-capability-gap-vs-developer-edition.md) | 现存系统与 Developer Edition 的能力差距 |

## 结论摘要

1. 现存系统是一套**已上线的单品牌多平台交易数据平台**：四渠道（美团、京东、淘宝闪购、富智云/富友）实时回调接入 + 原文留存 + 统一事实建模 + Doris 查询 + 自建报表查询服务。截至 2026-12-25，Doris `trade_warehouse` 有 31 张物理表、14 张 `*_current` 视图，订单事实 1,749 万行、订单商品事实 4,858 万行。
2. **不存在 ODS 层**。原文落在 MySQL 的 `trade_storage_*`（100 分片，元数据 + BLOB），Doris 第一层就是 `dwd_*` 统一事实。分层实际是「Storage 原文 + DWD/DWS/DIM + 视图」，`ads_*` 表数量为 0。
3. 四渠道的接入**不同构**：美团/京东/淘宝走同一 `ThirdpartyCallbackIngressTemplate`，富智云是两份手写内联流水线；事件表也不同（`trade_thirdparty_event` vs `trade_order_event`/`trade_payment_event`）。
4. 指标层是**动态 SQL 模板**（MySQL `trade_analysis_query_template`，120 行 / 101 启用），由 `trade-query` 用 MyBatis 动态 SQL 渲染后打到 Doris，OIS 通过 Feign 调用。指标口径在模板里，不在代码里。
5. 口径不一致是**事实而非猜测**：同一「有效订单数」有 `COUNT(DISTINCT ...)`、`COUNT(*)`、`COUNT(group_buy_code)` 三种写法；同一「预计收入」有扣退款与不扣退款两种；同一「客单价」有三种分子。R5 逐条给出模板码。
6. Developer Edition 当前是**单业务域（美团订单）的最小闭环**：7 张 POC 表、8 个数据集契约、6 个 Executor、调度为空壳、无 DWS 自动产出、无 ADS、无退款链路。它与现存系统不是「同一系统的两个版本」，能力面差异极大，见 R6。
