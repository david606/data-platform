# data-platform

全新建设的数据平台工程，采用微服务与分布式架构。工程遵循“先交付可运行闭环，再持续演进”的原则。

## 当前阶段

工程骨架和首个端到端最小 POC 已通过 GitHub Actions 验证。当前 POC 覆盖：

- MySQL 事务持久化、Kafka 跨服务消息、Nacos 2.5.1 服务发现。
- Task Control → Worker Runtime 的任务请求与结果接受。
- Worker 输出 → Manifest Registration → Validation → Publication → Published Pointer → Data Service 实际读取。
- CI 启用 Nacos 认证，并验证未认证请求被拒绝、有效 Token 请求成功。

POC 使用 CI 临时基础设施和 Mock Executor 生成的两条测试数据；不代表已接入真实业务数据源、Doris 或生产环境，也不代表完整数据平台能力已经交付。

## 架构方向

- Control Plane 与 Execution Plane 分离。
- 以 Apache Kafka 作为消息骨干，以 MySQL 承载事务数据，以 Redis 提供缓存与短期协调，以 Apache Doris 承载 OLAP。
- 数仓分层：ODS、DWD、DIM、DWS、ADS。
- 首期调度采用 XXL-JOB；未来按 DAG 需求评估 DolphinScheduler。
- 首期采用 Java 轻量计算；未来按实际负载评估 Flink/Spark。
- 首期容器化部署；Kubernetes 不作为首期强制前置条件。
- 首期业务范围覆盖订单、支付与退款。

以上为当前架构方向，不等同于所有组件和服务均已实现。

## 开发入口

开始工作前请阅读：
1. [AGENTS.md](AGENTS.md)：全局工程约束与协作规则。
2. [docs/README.md](docs/README.md)：文档索引、权威文档规则和上下文加载方式。

## 当前工程代码

- 根 Maven 聚合工程：`pom.xml`
- 九个应用模块：`services/`
- 公共模块：`platform-bom`、`platform-contracts`、`platform-common-core`、`platform-observability-starter`
- 开发应用编排：`deploy/compose/compose.yaml`
- 工程骨架实施与验收状态：[工程骨架初始化记录](docs/development/02-engineering-skeleton.md)

## 文档状态

架构、服务边界、部署、工程模块等设计将逐步形成权威文档。设计状态必须明确区分已批准、提议和待验证内容。
