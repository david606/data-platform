# trade-flow 生产证据 V1

- 文档类型：调查记录。不是 V2 架构权威文档，不能覆盖 `docs/architecture/` 或 `docs/integration/`。
- 调查对象：旧系统 `trade-flow`，仓库 `main`，HEAD `240f117ee32e092d94129f1a22a91e3429866341`（2026-12-05 18:22:42 +0800），工作区干净。
- 归档仓库：MTX Data Platform V2，分支 `feat/meituan-waimai-ingestion`。成果只写在本目录。
- 采集窗口：2026-12-06 16:42:34 至 16:45:55 +0800 的主机只读检查。17:20:33 至 17:22:40 +0800 经本机 SSH 隧道补做了 MySQL 与 Doris 的只读元数据查询，账号分别是 `flink_cdc` 和 `doris_read_only`。没有执行写入、DDL 或 `COUNT(*)`。
- 维护：下次获得生产只读窗口时复核标成 `BLOCKED` 或 `PARTIALLY_VERIFIED` 的项。本目录不进入日常开发上下文。

## 准入

本目录有长期迁移价值，现有架构文档不能承载“旧系统此刻实际在跑什么”。权威性是记录。原始命令输出不进入正文。

## 状态词

| 状态 | 含义 |
|---|---|
| VERIFIED | 本次生产只读检查直接看到 |
| PARTIALLY_VERIFIED | 看到了一部分，关键缺口还在 |
| INFERRED | 只来自当前仓库代码、配置或设计文档，没有在本次运行实例上核对 |
| NOT_FOUND | 本次范围内没找到 |
| BLOCKED | 权限、认证或调查窗口中断，不能查 |
| NOT_APPLICABLE | 旧系统没有这项 |

配置文件、类、调度注解和历史调查都不能单独标成 VERIFIED。

## 阅读顺序

从 [22-final-investigation-report.md](22-final-investigation-report.md) 看结论，再按 [manifest.md](manifest.md) 回溯证据。渠道报文证据链见 [38](38-meituan-protocol-and-payload-audit.md)、[39](39-jd-waimai-protocol-and-payload-audit.md)、[40](40-taobao-shangou-protocol-and-payload-audit.md)、[41](41-pos-dine-in-protocol-and-payload-audit.md)、[42](42-channel-integration-evidence-comparison.md) 和 [43](43-fuiou-production-order-payload-probe.md)。41 只把富友/富智云代码接入和生产尾部来源事件分开记录；43 是 2026-12-28 对生产订单 JSON 的轻量探测，不把全部富友事件当成堂食。它们不替代 `docs/integration/` 里的接入契约。
