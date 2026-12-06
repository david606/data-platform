# 17 监控与性能

只记录已经读到的状态。没有改抓取配置，也没有打开历史告警页面。

| 项 | 证据 | 状态 |
|---|---|---|
| 应用健康 | Ingress、Analytics Actuator 根状态 UP；DW Ops `/healthz` UP | VERIFIED，2026-12-06 16:45:55 |
| MySQL exporter | `172.21.0.7:9104`，`mysql_up 1`，版本 8.0.45 | VERIFIED |
| 其他 exporter 端口 | `9100`、`9121` 在听 | VERIFIED 端口。没有读指标正文 |
| Doris BE | `:8040/api/health` 为 OK | VERIFIED |
| Doris FE 指标 | `:8030/metrics` 含版本 gauge | VERIFIED |
| JVM | 只看到启动参数里的堆大小。没有 GC 日志分析 | NOT_FOUND |
| Kafka 监控 | Console 端口 `18082` 可连通。没有登录，没有 Lag | BLOCKED |
| Flink 监控 | 已查主机没有进程 | NOT_FOUND |
| 磁盘与写压力 | 仓库写 Analytics 采样本机 Node Exporter `9100`，带宽基准 350 MB/s。没有读当时的磁盘计数 | INFERRED 机制，NOT_FOUND 当时数值 |
| 历史故障 | `trade-goods-cdc-acceptance.service` 自 2026-10-20 起 failed | VERIFIED 单元状态。没有读它的业务输出 |
| 告警规则 | 仓库有 `ops/grafana/alerting/flink-node-mysql-alert-rules.yaml` | INFERRED。没有证明 Grafana 正在加载它 |

性能瓶颈和容量上限没有新的测量。11 月 23 日的表空间估算已经过期，不能当当前容量。

MySQL 从 2026-08-20 持续运行，Doris FE/BE 从 2026-12-02 持续运行，Ingress / Analytics / DW Ops 从 2026-12-05 下午的发布后持续运行到采集时。这是 uptime，不是容量结论。
