# 工程结构与 Maven 模块设计 V1.0

> 文档类型：工程开发权威文档  
> 状态：V1.0 工程结构基线（模块边界已形成；初始 Maven 骨架已提交，构建与运行验收见 [工程骨架初始化记录](02-engineering-skeleton.md)）  
> 适用工程：`david606/data-platform`  
> 上位依据：[总体架构](../architecture/01-overall-architecture.md)、[应用架构](../architecture/02-application-architecture.md)、[部署架构](../architecture/03-deployment-architecture.md)  
> 用途：规定 Monorepo 目录、Maven 聚合结构、模块职责、依赖方向和首期构建交付方式。  
> 边界：本文定义目标工程结构；实际创建范围与验证状态以 [工程骨架初始化记录](02-engineering-skeleton.md) 为准。

## 1. 设计目标与约束

1. 一个 Git 仓库管理平台工程，使用 Maven 多模块构建。
2. 逻辑服务、Maven 模块、部署单元是三个不同概念，不要求数量相等。
3. 首期按应用架构的 9 个部署单元形成 9 个可独立启动和打包的应用入口。
4. Platform、Resource、Metadata 首期同属 Platform Management 部署单元，但代码包、配置和数据访问职责保持隔离。
5. 服务内部采用简单分层和清晰包边界，不强制 DDD，不为形式而拆分大量微模块。
6. 服务间只依赖公开 REST/Kafka 契约，不引用其他服务内部实现。
7. 公共模块保持小而稳定；不得形成包含业务 DTO、Repository、工具类和业务规则的万能 common。
8. 首期以可构建、可启动、可联调为目标；插件化、复杂多环境发布和多集群部署按实际需求演进。

## 2. 三种边界必须区分

| 概念 | 本工程含义 | 首期基线 |
|---|---|---|
| 逻辑服务 | 业务与技术职责边界，决定数据所有权和服务通信规则 | 12 个候选逻辑服务 |
| Maven 模块 | 源码、依赖、测试和构建边界 | 共享基础模块 + 9 个应用模块 |
| 部署单元 | 独立进程/容器、配置、健康检查和扩缩容边界 | 9 个应用部署单元 |

Maven 模块不自动等于微服务进程。首期 Platform Management 可以由一个启动模块组装 Platform、Resource、Metadata 三个逻辑能力；未来拆分时，将对应能力迁移为独立应用模块，而不是重写其业务边界。

## 3. 推荐 Monorepo 目录结构

```text
data-platform/
├── pom.xml
├── README.md
├── AGENTS.md
├── .gitignore
├── .mvn/
│   └── wrapper/                       # Maven Wrapper
├── platform-bom/
│   └── pom.xml                        # 统一依赖版本管理
├── platform-contracts/
│   ├── pom.xml
│   └── src/main/
│       ├── java/                      # 对外 API DTO、事件契约、错误码
│       └── resources/
│           └── schemas/               # JSON Schema 等公开消息 Schema
├── platform-common-core/
│   ├── pom.xml
│   └── src/main/java/                 # 极少量通用技术类型
├── platform-observability-starter/
│   ├── pom.xml
│   └── src/main/java/                 # 日志、指标、追踪统一接入
├── services/
│   ├── gateway/
│   │   ├── pom.xml
│   │   └── src/
│   ├── identity/
│   │   ├── pom.xml
│   │   └── src/
│   ├── platform-management/
│   │   ├── pom.xml
│   │   └── src/                       # platform/resource/metadata 包边界
│   ├── ingestion/
│   │   ├── pom.xml
│   │   └── src/
│   ├── pipeline/
│   │   ├── pom.xml
│   │   └── src/
│   ├── scheduler/
│   │   ├── pom.xml
│   │   └── src/
│   ├── task-control/
│   │   ├── pom.xml
│   │   └── src/
│   ├── worker-runtime/
│   │   ├── pom.xml
│   │   └── src/
│   └── data-service/
│       ├── pom.xml
│       └── src/
├── integration-tests/
│   ├── pom.xml                        # 跨服务/基础设施集成测试
│   └── src/
├── deploy/
│   ├── docker/
│   │   └── Dockerfile.*               # 按部署单元构建镜像
│   └── compose/
│       ├── compose.yaml               # 开发联调环境
│       └── .env.example               # 仅非敏感配置样例
├── scripts/                           # 本地构建、检查和开发辅助脚本
└── docs/
    ├── architecture/
    ├── decisions/
    ├── development/
    ├── governance/
    └── records/
```

说明：

- 上述为目标目录结构，后续骨架初始化按此创建；不要求本轮先建立所有空目录。
- 每个服务模块使用标准 Maven 源码结构：`src/main/java`、`src/main/resources`、`src/test/java`、`src/test/resources`。
- 服务专属数据库迁移脚本、配置和测试放在所属服务模块，不建立跨服务共享 Repository。
- Dockerfile 可以按服务分别构建；Compose 只编排开发联调依赖，不把它当作生产部署定义。
- 不建立没有首期使用场景的 `plugins/`、`engines/`、`connectors/` 空目录体系。

## 4. Maven 模块清单

### 4.1 根聚合与共享模块

| 模块 | 类型 | 职责 | 依赖约束 |
|---|---|---|---|
| 根工程 | `pom` 聚合 | 聚合模块、统一构建插件和 Java/Maven 基线 | 不承载业务代码 |
| `platform-bom` | `pom` | 集中管理依赖版本和内部模块版本 | 不依赖业务模块 |
| `platform-contracts` | `jar` | 对外 REST DTO、Kafka 事件契约、Schema、公开错误模型 | 不依赖任何服务实现 |
| `platform-common-core` | `jar` | 少量无业务含义的通用类型和基础抽象 | 不依赖服务模块和具体基础设施实现 |
| `platform-observability-starter` | `jar` | 统一请求关联与观测基础能力 | 不承载业务逻辑；不得反向依赖应用模块 |\n| `platform-http-client-starter` | `jar` | Spring HTTP Service Clients + RestClient + Spring Cloud LoadBalancer 集成及 Correlation ID 传播 | 可被需要内部同步 HTTP 调用的应用按需依赖；不承载业务客户端接口 |

### 4.2 九个应用模块

| Maven 模块 | 部署单元 | 主要职责 |
|---|---|---|
| `gateway-service` | U01 Gateway | API 入口、路由、入口治理 |
| `identity-service` | U02 Identity | 身份认证、用户与权限 |
| `platform-management-service` | U03 Platform Management | Platform、Resource、Metadata 三个逻辑能力的首期组装入口 |
| `ingestion-service` | U04 Ingestion | 外部接入、原始消息接收和 Kafka 投递 |
| `pipeline-service` | U05 Pipeline | Pipeline 定义、版本与处理配置管理 |
| `scheduler-service` | U06 Scheduler | XXL-JOB 触发适配和调度配置 |
| `task-control-service` | U07 Task Control | 任务实例、状态机、分发协调和重试控制 |
| `worker-runtime-service` | U08 Worker Runtime | 消费任务、执行处理、写入目标存储 |
| `data-service` | U09 Data Service | 授权数据集访问和查询 API |

Observability 首期不单独建立业务应用模块，以基础设施、Agent 和统一 Starter 提供横向能力。

### 4.3 模块内部组织

每个服务模块优先采用一个可执行 Maven 模块，在包内按职责分区：

```text
com.example.dataplatform.<service>/
├── api/             # 本服务对外 REST 接口与请求响应适配
├── application/     # 用例编排、事务边界
├── domain/          # 必要的业务规则和核心模型；简单服务可保持精简
├── infrastructure/  # MySQL、Redis、Kafka、Doris 等技术适配
└── bootstrap/       # 启动配置、依赖装配（也可由 Spring Boot 主类承担）
```

以上是包职责建议，不要求每个服务机械创建所有目录。简单服务可合并内部包；复杂度上升后再拆分内部模块。

Platform Management 内部至少保持以下包边界：

- `platform`：平台设置与空间管理。
- `resource`：数据源、连接配置和资源登记。
- `metadata`：数据集、字段和血缘元数据。

三个逻辑能力不得因同进程部署而共享无边界的 Repository、数据模型或写入责任。

## 5. 模块依赖方向

### 5.1 允许的依赖

- 各应用模块可以依赖 `platform-contracts`、`platform-common-core` 和 `platform-observability-starter`。\n- 需要发起内部同步 HTTP 调用的应用可以按需依赖 `platform-http-client-starter`；不要求所有应用无差别引入。
- 各应用模块依赖自己的服务内部代码和适配实现。
- 集成测试模块可以通过公开 API、Kafka 契约和测试环境访问多个应用。
- `platform-observability-starter` 只向应用提供观测能力，不得引用应用代码。
- `platform-contracts` 保持独立，不引用任何服务模块。

### 5.2 禁止的依赖

1. 服务 A 不得依赖服务 B 的 Maven 模块或内部 Java 包。
2. 服务不得依赖根聚合工程中的业务实现。
3. `platform-common-core` 不得逐步演化为业务模型、业务 DTO 或跨服务 Repository 集合。
4. 不允许循环依赖；不得通过 Maven 排除依赖或反射调用掩盖循环。
5. 不允许共享 MySQL Entity/Repository 来实现跨服务读写。
6. 不允许把内部实现类放进 `platform-contracts` 以绕过服务边界。

### 5.3 依赖关系示意

```mermaid
flowchart TB
  BOM[platform-bom]
  CONTRACTS[platform-contracts]
  COMMON[platform-common-core]
  OBS[platform-observability-starter]
  subgraph APPS[9 个独立应用模块]
    A1[Gateway]
    A2[Identity]
    A3[Platform Management]
    A4[Ingestion]
    A5[Pipeline]
    A6[Scheduler]
    A7[Task Control]
    A8[Worker Runtime]
    A9[Data Service]
  end
  BOM -.版本管理.-> CONTRACTS
  BOM -.版本管理.-> COMMON
  BOM -.版本管理.-> OBS
  BOM -.版本管理.-> APPS
  CONTRACTS --> APPS
  COMMON --> APPS
  OBS --> APPS
```

图中的 BOM 连线表示版本管理关系，不是运行时依赖。应用之间的业务协作通过 REST 或 Kafka，不通过 Maven 模块依赖。

## 6. 公开契约与技术适配边界

### 6.1 platform-contracts 只放公开契约

允许内容：

- 面向调用方公开的 REST 请求/响应 DTO。
- 跨服务 Kafka 事件结构和事件版本标识。
- 公开错误码、分页等稳定协议类型。
- 机器可校验的 JSON Schema 等契约文件。

禁止内容：

- JPA/MyBatis Entity、Repository、Mapper。
- 内部 Service、Controller 实现。
- 仅供某一个服务内部使用的 DTO。
- 数据库表结构生成类和基础设施客户端对象。
- 频繁变化的业务内部模型。

契约变更应遵循向后兼容优先原则；破坏性变更必须明确版本策略和消费者迁移安排。

### 6.2 Adapter / SPI 使用原则

- 首期直接使用已选技术的实现，不为每个组件预建一层接口。
- 当同一职责确实存在两种实现、替换成本已成为现实风险，或需要隔离外部 SDK 时，再建立 Adapter/SPI。
- 数据库访问、Kafka 客户端、Doris 写入等可以先在所属服务的 infrastructure 包内封装。
- 未来引入 Flink/Spark、DolphinScheduler 或 HDFS/Hive 时，按实际替换范围提取适配边界，不预先创建空壳模块。

## 7. 测试结构与质量门槛

| 测试类型 | 位置 | 目标 |
|---|---|---|
| 单元测试 | 各服务模块 `src/test/java` | 校验本模块规则、状态转换和边界条件 |
| 契约测试 | 契约消费者/生产者测试，可放在服务模块或集成测试模块 | 检查 REST/Kafka 契约兼容 |
| 集成测试 | `integration-tests/` | 验证服务与 MySQL、Redis、Kafka、Doris 的真实协作 |
| 端到端测试 | 集成测试或专用验证脚本 | 验证订单、支付、退款首期链路 |
| 构建检查 | 根 Maven 聚合 | 编译、测试、依赖收敛和打包 |

首期最低验收要求：

1. 根工程可执行完整 Maven 构建。
2. 每个应用模块可以独立执行编译、测试和打包。
3. 每个部署单元可以独立启动，并提供存活/就绪健康端点。
4. 服务不依赖其他服务的内部类或数据库表。
5. Kafka 消息与 REST 契约具备明确版本和兼容策略。
6. 核心链路至少覆盖订单、支付、退款，并验证多笔支付、多次退款及退款关联原支付。
7. 测试报告必须区分通过、失败、跳过和未执行，不得把编译成功描述为业务验收通过。

## 8. 构建与开发命令约定

骨架初始化后应提供 Maven Wrapper，团队统一使用 `./mvnw`，避免依赖开发机全局 Maven 版本。

预期命令约定如下（以骨架初始化时实际插件和模块 ID 为准）：

| 目标 | 命令模式 |
|---|---|
| 全仓编译与测试 | `./mvnw clean verify` |
| 全仓快速编译 | `./mvnw -DskipTests package`（仅用于明确跳过测试的场景） |
| 单模块构建 | `./mvnw -pl services/<module> -am clean verify` |
| 单模块打包 | `./mvnw -pl services/<module> -am package` |
| 指定模块测试 | `./mvnw -pl services/<module> -am test` |
| 查看依赖树 | `./mvnw -pl services/<module> dependency:tree` |

不得把 `-DskipTests` 作为默认 CI 验收命令。单模块构建中的 `-am` 用于同时构建其所需的上游模块。

## 9. 容器构建与部署文件

- 每个应用部署单元必须能够生成独立镜像，镜像只包含该服务运行所需产物。
- Dockerfile 放在 `deploy/docker/`，命名应能明确对应服务。
- Compose 放在 `deploy/compose/`，统一编排九个应用和开发基础设施。
- 配置通过环境变量或外部配置注入；仓库只提交 `.env.example`，不提交真实凭证。
- 服务镜像构建不得依赖开发机绝对路径或本地未提交文件。
- 首期 Compose 用于本地完整联调；生产发布拓扑和高可用参数遵循部署架构专项，不从 Compose 直接推导。

## 10. 实施顺序与状态

| 顺序 | 交付项 | 状态 |
|---|---|---|
| 1 | 根 Maven 聚合、Wrapper、Java 编译基线 | 下一阶段实施 |
| 2 | BOM、contracts、common-core、observability starter | 下一阶段实施最小版本 |
| 3 | 九个应用模块的启动骨架和健康端点 | 下一阶段实施 |
| 4 | MySQL/Redis/Kafka/Doris 配置接入与本地 Compose | 骨架可启动后实施 |
| 5 | 订单、支付、退款首期端到端闭环 | 作为首期业务交付主线 |
| 6 | CI、镜像发布、环境部署自动化 | 随可运行闭环逐步完善 |

V1.0 已确定的是目录职责、模块边界、九个应用入口、禁止跨服务代码依赖和按需抽象原则。Java 版本、Spring Boot 版本、Maven 插件版本、数据库迁移工具、镜像基础镜像和 CI 平台版本应在骨架初始化时核对当前兼容性后落定，不在本文件虚构版本号。

## 11. 验收标准

工程骨架阶段完成时，应同时满足：

- [ ] 根工程和 Maven Wrapper 可用。
- [ ] 九个应用模块可分别构建和启动。
- [ ] Platform Management 内三个逻辑能力保持代码包和数据访问边界。
- [ ] 共享模块没有业务规则或跨服务 Repository。
- [ ] 应用模块之间不存在 Maven 直接依赖和循环依赖。
- [ ] 各服务具有独立配置、日志标识和健康检查。
- [ ] 本地 Compose 可启动首期所需应用及基础设施。
- [ ] 至少一条订单、支付、退款数据链路完成端到端验证。
- [ ] 文档、实际模块清单和构建命令保持一致。

未完成的项目应明确列为待办，不得仅凭目录创建就标记为通过。
