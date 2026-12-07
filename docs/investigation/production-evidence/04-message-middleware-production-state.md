# 04 消息中间件

没有预设旧系统一定使用 Kafka。结论来自运行中的健康检查、仓库生产和一次只读 Metadata 请求。

## 实际在用的中间件

证据 PE-04-001。2026-12-06 16:45 左右，从 `172.21.0.7` 连接 `172.21.0.8:9092`。

| 项 | 结果 | 状态 |
|---|---|---|
| 协议 | Kafka ApiVersions 成功，`error=0`，返回 73 个 API。Metadata API 版本范围 0–13，ListGroups 0–5 | VERIFIED |
| Broker | Metadata v1 解出 1 个 broker：`node=1`，`host=172.21.0.8`，`port=9092`，rack 为空，controller id `1` | VERIFIED |
| 应用健康 | Ingress 与 Analytics 的 `kafkaDelay` 都是 UP | VERIFIED |
| 仓库地址 | 两个应用的 `nacos/*-infra-prod.yaml` 都写 `spring.kafka.bootstrap-servers: 172.21.0.8:9092` | INFERRED，未和进程环境逐项比对 |
| `172.21.0.12:9092` | 本机连接被拒绝。防火墙上有针对该地址 9092 的 VPC 限制规则，但当前没有进程在听 | VERIFIED 端口关闭 |
| ZooKeeper `2181` | 从 `172.21.0.12` 连 `172.21.0.8:2181` 被拒绝 | VERIFIED 该端口当时不通。不能据此判断 Kafka 内部是否还依赖 KRaft 或 ZooKeeper |

`VM-0-12-ubuntu` 上的 `ois-kafka-vpc-firewall.service` 在运行，规则文件是 `/home/ubuntu/middleware/kafka-vpc.nft`。Nginx 把 `https://octopus.maitianxiong.com/kafka_redpanda/` 转到 `172.21.0.8:18082`。`18082` 从 `172.21.0.12` 可以连通。没有打开 Console，也没有看消息内容。

Kafka 软件版本号没有从 ApiVersions 换成产品版本。状态 `NOT_FOUND`。Broker 部署方式（裸机或容器）因为没有登录 `172.21.0.8`，状态 `BLOCKED`。

## Topic 与消费组

自写的 Metadata v1 解析器在打印第一个 Topic 名之后，对后续字段解码失败。可靠的只有这一段字节被解码成：

`tradeAnalytics_tradePickupDue_delay300s_dlt`

这个名字和仓库 `TradeMessagingConstants.Analytics` 的 `tradePickupDue` 延迟通道、应用名前缀、死信后缀的拼法一致。因此“生产 Broker 上至少存在与这套命名相符的 Topic 名”是 `PARTIALLY_VERIFIED`。

不可当作事实的解析结果：Topic 总数 30、该 Topic 分区数 0、副本数、ISR、消费组清单、Lag。解析器在这里中断，后续数字没有复核。

仓库定义、状态均为 `INFERRED`：

| 逻辑名 | 代码中的物理名前缀 | 代码中的分区 | 保留 |
|---|---|---|---|
| `thirdPartyCallbacks` | 发布系统 `trade-ingress`，测试期望名 `tradeIngress_thirdPartyCallbacks` | 5。分区 1–4 对应来源编码，0 号保留 | 24 小时 |
| `flushTaskToDoris` | `tradeAnalytics_flushTaskToDoris` | 5 | 代码未在该常量上另写保留时间 |
| `tradeFactWriteDue` | `tradeAnalytics_tradeFactWriteDue` | 5 | 同上 |
| `analysisProcessRetry` | `tradeAnalytics_analysisProcessRetry`，另有 60 秒和 300 秒延迟通道 | 5 | 同上 |
| `tradePickupDue` | `tradeAnalytics_tradePickupDue`，延迟档 1、5、30、60、120、180、240、300、1800、14400 秒 | 2 | 同上 |

消费组名在代码和测试里出现过 `tradeAnalytics_callback`、`ruoyiSsm_ssmCallback`。生产是否仍有这两个组，本次 `BLOCKED`。

代码还写了 Core 的 MySQL fallback：Kafka 不可用时回调可以走数据库补拉。运行中的进程有没有打开 fallback，本次没有读环境，状态 `INFERRED`。

## 一致性

仓库总览写的模型是：回调由 Kafka 运输，MySQL 保存来源事件、处理账本和任务，Doris 保存分析事实。本次 Analytics 的 MySQL 池和 Doris 池同时 UP，Kafka 健康检查也 UP。这支持“消息不是唯一账本”。没有抽消息，也没有对账，所以不能写成已经证明端到端一致。

失败、重试和死信的代码机制见 [16-idempotency-and-exception-handling.md](16-idempotency-and-exception-handling.md)。生产 Lag 和死信堆积没有取到。
