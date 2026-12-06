# data-platform

全新建设的数据平台工程，采用微服务与分布式架构。工程遵循“先交付可运行闭环，再持续演进”的原则。

## 当前阶段

工程已进入骨架初始化阶段：Maven 多模块、九个应用启动入口、基础健康检查配置和开发 Compose 已提交。本地构建、九个服务进程健康检查、Docker/Compose 运行，以及 Wrapper CI 已完成。文档中的规划能力不代表生产能力已交付。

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


## 本地构建与 Compose 启动

Compose 镜像直接打包 Maven 已生成的服务 JAR，不会在每个镜像构建过程中重复执行 Maven。首次启动或代码变更后，先在仓库根目录构建：

```bash
./mvnw -B -ntp clean verify
docker compose -f deploy/compose/compose.yaml up -d --build
```

HTTP Client 集成测试拓扑需要两个 Provider 实例时，使用：

```bash
docker compose -f deploy/compose/compose.yaml up -d --build --scale http-client-test-provider=2
```

## 文档状态

架构、服务边界、部署、工程模块等设计将逐步形成权威文档。设计状态必须明确区分已批准、提议和待验证内容。
