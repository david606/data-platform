# 证据清单

采集窗口：2026-12-06 16:42:34–16:45:55 +0800 的主机检查，以及 17:20:33–17:22:40 +0800 的 MySQL / Doris 只读元数据查询。

| 编号 | 文件 | 范围 | 最高状态 |
|---|---|---|---|
| PE-01 | [01-existing-evidence-inventory.md](01-existing-evidence-inventory.md) | 已有调查资产 | PARTIALLY_VERIFIED |
| PE-02 | [02-production-deployment-topology.md](02-production-deployment-topology.md) | 已检查主机上的进程和端口 | VERIFIED |
| PE-03 | [03-nacos-production-state.md](03-nacos-production-state.md) | Nacos 进程、版本、命名空间 | PARTIALLY_VERIFIED |
| PE-04 | [04-message-middleware-production-state.md](04-message-middleware-production-state.md) | Kafka 存活与一处 Topic 名 | PARTIALLY_VERIFIED |
| PE-05 | [05-flink-cdc-production-state.md](05-flink-cdc-production-state.md) | 两台已查主机上的 Flink 进程 | NOT_FOUND |
| PE-06 | [06-end-to-end-data-lineage.md](06-end-to-end-data-lineage.md) | 端到端链路 | PARTIALLY_VERIFIED |
| PE-06M | [06-end-to-end-data-lineage.mmd](06-end-to-end-data-lineage.mmd) | 链路图 | PARTIALLY_VERIFIED |
| PE-07 | [07-order-business-rules.md](07-order-business-rules.md) | 订单规则 | INFERRED |
| PE-08 | [08-payment-business-rules.md](08-payment-business-rules.md) | 支付规则 | INFERRED |
| PE-09 | [09-refund-business-rules.md](09-refund-business-rules.md) | 退款规则 | INFERRED |
| PE-10 | [10-promotion-and-amount-rules.md](10-promotion-and-amount-rules.md) | 优惠与金额 | INFERRED |
| PE-11 | [11-real-business-lifecycle-cases.md](11-real-business-lifecycle-cases.md) | 主键尾部的实时事件 | PARTIALLY_VERIFIED |
| PE-12 | [12-mysql-production-data-inventory.md](12-mysql-production-data-inventory.md) | MySQL 当前库表 | PARTIALLY_VERIFIED |
| PE-13 | [13-doris-production-data-inventory.md](13-doris-production-data-inventory.md) | Doris 当前库表与键模型 | PARTIALLY_VERIFIED |
| PE-14 | [14-data-sync-and-quality.md](14-data-sync-and-quality.md) | 同步与质量 | PARTIALLY_VERIFIED |
| PE-15 | [15-scheduler-and-recovery.md](15-scheduler-and-recovery.md) | 调度 | INFERRED |
| PE-16 | [16-idempotency-and-exception-handling.md](16-idempotency-and-exception-handling.md) | 幂等与异常 | INFERRED |
| PE-17 | [17-monitoring-and-performance.md](17-monitoring-and-performance.md) | 监控 | PARTIALLY_VERIFIED |
| PE-18 | [18-downstream-dependencies.md](18-downstream-dependencies.md) | 下游 | PARTIALLY_VERIFIED |
| PE-19 | [19-production-operations-and-security.md](19-production-operations-and-security.md) | 运维边界 | PARTIALLY_VERIFIED |
| PE-20 | [20-v2-capability-gap-analysis.md](20-v2-capability-gap-analysis.md) | 与 V2 对照 | PARTIALLY_VERIFIED |
| PE-21 | [21-v2-development-priorities.md](21-v2-development-priorities.md) | 开发优先级 | INFERRED |
| PE-22 | [22-final-investigation-report.md](22-final-investigation-report.md) | 总结 | PARTIALLY_VERIFIED |
| PE-38 | [38-meituan-protocol-and-payload-audit.md](38-meituan-protocol-and-payload-audit.md) | 美团协议与原始报文证据链 | PARTIALLY_VERIFIED |
| PE-39 | [39-jd-waimai-protocol-and-payload-audit.md](39-jd-waimai-protocol-and-payload-audit.md) | 京东外卖协议与报文 | PARTIALLY_VERIFIED |
| PE-40 | [40-taobao-shangou-protocol-and-payload-audit.md](40-taobao-shangou-protocol-and-payload-audit.md) | 淘宝闪购协议与报文 | PARTIALLY_VERIFIED |
| PE-41 | [41-pos-dine-in-protocol-and-payload-audit.md](41-pos-dine-in-protocol-and-payload-audit.md) | POS 接入证据。代码为富友/富智云，`orderType=03` 不是堂食订单 | PARTIALLY_VERIFIED |
| PE-42 | [42-channel-integration-evidence-comparison.md](42-channel-integration-evidence-comparison.md) | 三渠道证据对比 | PARTIALLY_VERIFIED |
| PE-43 | [43-fuiou-production-order-payload-probe.md](43-fuiou-production-order-payload-probe.md) | 2026-12-28 富友订单生产 JSON 轻量探测；堂食语义未冻结 | PARTIALLY_VERIFIED |

没有把密码、Token、顾客身份信息写入这些文件。
