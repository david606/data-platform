# 部署架构设计 V1.0

> 文档类型：架构权威文档  
> 状态：V1.2 部署基线（开发 Nacos、MySQL、Kafka Compose 组合及 U03 MySQL 接入已纳入；生产 HA、容量与网络参数待环境验证）  
> 适用工程：`david606/data-platform`  
> 维护责任：工程负责人  
> 上位依据：[新工程总体架构设计 V1.0](01-overall-architecture.md)、[应用架构设计 V1.0](02-application-architecture.md)  
> 用途：定义首期部署单元、基础设施拓扑、网络边界、持久化、配置、安全、健康检查和扩展路径。  
> 边界：本文不声称已完成部署，不定义生产环境最终 IP、域名、端口分配、CPU/内存配额、HA 拓扑或云厂商资源规格；这些必须结合实际环境核验。

## 1. 部署目标与基本结论

### 1.1 目标

部署架构需要同时满足：
- 首期可在开发机或单台 Linux 主机通过 Docker Compose 启动完整联调环境。
- 应用服务以独立进程/容器运行，具备独立配置、健康检查、日志、构建和发布边界。
- Control Plane 与 Execution Plane 在网络、资源和故障影响上具备隔离能力。
- Worker、Ingestion、Data Service 可按各自负载独立扩缩。
- MySQL、Redis、Kafka、Doris 作为独立基础设施运行，不嵌入业务服务进程。
- 从单机开发环境迁移到多节点容器平台时，不改变服务职责和核心通信契约。

### 1.2 部署基线结论

1. 首期建议采用应用架构中的 9 个应用部署单元：Gateway、Identity、Platform Management、Ingestion、Pipeline、Scheduler、Task Control、Worker Runtime、Data Service。
2. Observability 首期使用独立基础设施组件/Agent，不建设承载全部遥测数据的自研服务进程。
3. MySQL、Redis、Kafka、Doris 各自独立部署或使用独立受管实例；不得与业务应用容器共生命周期、共文件系统。
4. 开发环境采用 Docker Compose；生产环境可采用 Docker 主机编排或 Kubernetes 等平台，Kubernetes 不是首期开发前置条件。
5. 单机 Compose 只用于开发、联调和有限验证，不作为生产高可用架构。
6. 服务部署单元的容器数量不等于永久服务数量；未来可以拆分 Platform Management 内的逻辑模块，但不能破坏数据所有权和 API/事件边界。

第 1、2、3、4、5 项为部署方向基线；生产拓扑、资源规格和具体网络规则仍待环境验证。

## 2. 首期部署单元

### 2.1 应用部署单元

| 单元 | 运行进程 | 所属平面 | 实例策略 | 说明 |
|---|---|---|---|---|
| U01 Gateway | Gateway Service | 访问入口 | 开发 1 实例；生产按入口可用性扩展 | 管理 API 与外部接入路由入口；外部回调可按需专用路由至 Ingestion |
| U02 Identity | Identity Service | Control Plane | 开发 1 实例；生产按身份服务可用性扩展 | 独立安全边界 |
| U03 Platform Management | Platform、Resource、Metadata 模块 | Control Plane | 开发 1 实例；首期生产可 1 实例，模块内边界独立 | 合并部署不等于共享所有权；模块拆分应可独立进行 |
| U04 Ingestion | Ingestion Service | Execution Plane | 开发 1 实例；生产可水平扩展 | 接入流量与下游处理解耦 |
| U05 Pipeline | Pipeline Service | Control Plane（定义管理） | 开发 1 实例 | 管理处理定义和不可变版本 |
| U06 Scheduler | Scheduler Service | Control Plane | 开发 1 实例；生产按调度可用性设计 | 需有集群/主节点选举或任务锁策略，不能简单多副本重复触发 |
| U07 Task Control | Task Control Service | Control Plane | 开发 1 实例；生产按状态一致性设计 | 任务实例权威；多实例需处理并发、租约和状态竞争 |
| U08 Worker Runtime | Worker Runtime | Execution Plane | 开发 1 实例；生产多实例横向扩展 | 独立资源限制和扩缩容 |
| U09 Data Service | Data Service | 数据服务层 | 开发 1 实例；生产按查询并发扩展 | 查询负载与 Worker 计算/写入负载隔离 |

### 2.2 基础设施部署单元

| 组件 | 首期职责 | 开发环境建议 | 生产环境原则 |
|---|---|---|---|
| MySQL | 服务事务数据、配置和任务控制状态 | 独立容器与持久化卷 | 独立实例/集群、备份和恢复演练 |
| Redis | 缓存、短期协调、限流等 | 独立容器与持久化策略按用途配置 | 明确持久化需求、淘汰策略、容量与高可用 |
| Nacos | 微服务注册、发现与实例变更通知 | 独立 Nacos Server 2.5.1 测试实例 | 生产独立 Namespace、账号和权限；不得与其他业务系统共享权限边界 |
| Kafka | 接入事件、任务分发和状态事件 | 独立容器；开发可单 Broker | 根据吞吐、保留、可用性要求规划 Broker、副本和分区 |
| Doris | ODS/DWD/DIM/DWS/ADS 分析存储与查询 | 独立容器或开发集群 | 按 FE/BE 角色、数据量、查询和写入负载规划集群 |
| Observability | 日志、指标、追踪、告警 | 轻量单机组件或开发日志输出 | 集中采集、保留策略、告警路由和容量规划 |
| Container Runtime | 容器运行与网络 | Docker Engine / Docker Compose | 经批准的容器平台与发布机制 |

不要把开发环境中的单 Broker Kafka、单实例 MySQL/Redis 或简化 Doris 配置解释为生产 HA 配置。

## 3. 逻辑部署拓扑

### 3.1 首期拓扑

```mermaid
flowchart TB
  U[管理用户 / 外部来源]
  subgraph ENTRY[入口网络]
    G[Gateway]
  end
  subgraph CP[Control Plane 网络]
    ID[Identity]
    PM[Platform Management]
    PL[Pipeline]
    SC[Scheduler]
    TC[Task Control]
  end
  subgraph EP[Execution Plane 网络]
    IN[Ingestion]
    WK[Worker Runtime x N]
  end
  subgraph DATA[数据服务网络]
    DS[Data Service]
  end
  subgraph INFRA[基础设施网络]
    MQ[(Kafka)]
    MYSQL[(MySQL)]
    REDIS[(Redis)]
    DORIS[(Doris)]
    NACOS[(Nacos Registry)]
    OBS[Logs / Metrics / Traces]
  end
  U --> G
  G --> ID
  G --> PM
  G --> PL
  G --> TC
  G --> DS
  U --> IN
  SC --> TC
  IN --> MQ
  TC --> MQ
  MQ --> WK
  WK --> PL
  WK --> PM
  WK --> MYSQL
  WK --> DORIS
  DS --> DORIS
  G -. service discovery .-> NACOS
  ID -. service discovery .-> NACOS
  PM -. service discovery .-> NACOS
  IN -. service discovery .-> NACOS
  PL -. service discovery .-> NACOS
  SC -. service discovery .-> NACOS
  TC -. service discovery .-> NACOS
  WK -. service discovery .-> NACOS
  DS -. service discovery .-> NACOS
  CP --> MYSQL
  CP --> REDIS
  EP --> OBS
  CP --> OBS
  DS --> OBS
```

该图表示逻辑网络与访问方向，不规定所有服务必须部署在独立物理主机。生产环境应根据安全边界将网络策略落到实际防火墙、安全组或容器网络策略。

### 3.2 Control Plane 与 Execution Plane

**Control Plane** 包含 Gateway、Identity、Platform Management、Pipeline、Scheduler、Task Control。重点保护配置、身份、任务状态和管理 API。

**Execution Plane** 包含 Ingestion、Worker Runtime。重点保护外部接入和任务执行能力，按流量和计算资源独立扩展。

Data Service 单独作为数据访问边界；Kafka、MySQL、Redis、Doris 属于基础设施层。

边界要求：
- Worker 不得通过访问控制面数据库表读取任务状态。
- Task Control 通过 Kafka 分发执行任务，并通过公开协议接收结果。
- Ingestion 可将消息可靠投递至 Kafka；Kafka 积压不得导致接入服务无界占用内存。
- Data Service 与 Worker 的 Doris 查询/写入资源应有独立的并发、连接池和资源治理策略。
- 管理 API 不应暴露 Kafka、MySQL、Redis、Doris 的管理端口。

## 4. 网络与端口边界

### 4.1 网络分区

首期至少逻辑区分以下网络：
- `edge`：入口代理与允许暴露的 API。
- `control`：Control Plane 服务间通信。
- `execution`：Ingestion、Worker 与任务执行所需通信。
- `data`：MySQL、Redis、Kafka、Doris 等数据基础设施访问。
- `observability`：日志、指标、追踪采集和管理。

Docker Compose 开发环境可以使用一个或多个 bridge network 实现；生产环境必须按实际网络能力落实访问控制。网络分区不是安全控制的替代品，仍需身份认证、最小权限和服务端授权。

### 4.2 端口管理

具体端口号统一在工程配置基线中登记，不在架构文档中提前固化。规则：
1. 只有 Gateway/经批准的外部回调入口需要对开发机或外部网络发布端口。
2. 应用服务默认只暴露容器网络内部端口；管理和健康端点不得无保护地暴露公网。
3. MySQL、Redis、Kafka、Doris 管理端口默认不映射到公网。
4. 本机调试确需端口映射时，绑定 loopback 地址并使用开发环境凭证。Nacos 控制台/API 的 8848 端口仅在开发机 loopback 发布；客户端 gRPC 通信端口只在应用内部网络开放。
5. 服务间实例寻址通过 Nacos Discovery 获取；DNS 仅用于解析基础设施端点或 Nacos Server，不在代码中写死容器 IP。
6. 端口登记表由工程结构/配置基线维护，变更需检查冲突和防火墙规则。

## 5. 数据持久化、备份与恢复

### 5.1 持久化原则

- MySQL 数据目录、Kafka 数据目录、Doris 元数据/数据目录必须使用明确的持久化卷或受管持久化存储。
- Redis 是否启用持久化取决于其中数据的可重建性；不能把唯一业务状态只放在可随时淘汰的缓存中。
- 应用容器原则上无状态；上传文件、原始消息或批次文件必须写入明确的数据存储，不得依赖容器可写层。
- 配置、密钥和数据卷分离；销毁应用容器不得导致业务数据丢失。
- 数据目录权限、容量告警和磁盘使用率纳入运维监控。

### 5.2 备份与恢复

生产上线前必须定义并演练：
- MySQL 全量/增量或时间点恢复方案及恢复目标。
- Doris 元数据、数据副本/备份与恢复策略。
- Kafka Topic 配置、关键消息保留和必要的灾难恢复策略。
- Resource 凭证、密钥和平台配置的安全备份。
- Redis 数据的重建方式或持久化恢复策略。
- 备份加密、访问控制、保留周期和恢复演练记录。

RPO/RTO 数值、保留天数和备份频率需由业务连续性要求及实际容量评估确定，本文不编造数值。

### 5.3 Dataset Publication Control 持久化

Dataset Publication Control 首期提议使用 U03 Platform Management 所属 MySQL Schema 保存 Write Intent、Manifest 元数据、Validation、Dataset Version、Publication、Published Pointer 和状态审计。该模块必须独占这些表的写入权；Metadata 与 Task Control 仅通过公开契约交互，不建立跨服务外键或跨服务数据库事务。逻辑表和 CAS 原子事务模型见[接口与状态机契约第 10 节](06-dataset-publication-control-contract.md#10-mysql-持久化模型提议)。

当前开发 Compose 已通过独立 infrastructure overlay 提供 MySQL 8.0.46、持久化卷、健康检查和初始化脚本。Platform Management 使用独立的 platform_management_db 与 platform_management_app 账号；不得借用 Ingestion、Task Control 或 Worker Runtime 的数据库账号。全新数据卷由 init 脚本初始化；已有数据卷必须显式执行只创建/授权、不删除数据的 upgrade 脚本。U03 的 DataSource 和 Flyway 基础依赖已接入，发布控制业务表仍需后续 Flyway 迁移。

已有数据卷升级时，先在 `deploy/compose/.env` 中设置独立的 `PLATFORM_MANAGEMENT_DB_PASSWORD`，并确认 MySQL 已达到 healthy，再从仓库根目录显式执行：

```bash
docker compose --env-file deploy/compose/.env \
  -f deploy/compose/compose.infrastructure.yaml \
  -f deploy/compose/compose.yaml \
  exec -T mysql bash /opt/data-platform/mysql-upgrade/01-provision-platform-management.sh
```

该脚本只创建/授权 `platform_management_db` 与 `platform_management_app`，不会删除或重建现有数据库、表或数据卷。禁止为了触发初始化而执行 `docker compose down -v`。

## 6. 配置与密钥管理

- 镜像中不得写入环境专属地址、密码、Token 或证书私钥。
- 配置只按 `local`、`dev`、`test`、`prod` 四种 Spring Profile 注入；环境差异不得通过分叉代码实现。Alienware 上的 Doris 属于 local 基础设施，不单独建 Profile。`data_platform_poc` 是数据库名，不是运行环境。
- Nacos Discovery 的 `server-addr`、Namespace、用户名和密码通过环境变量或环境配置注入；服务实例注册到指定 Namespace。
- 开发/集成测试使用独立 Nacos 2.5.1；未来生产接入现有 Nacos Server 时，必须使用独立 Namespace、账号和最小权限，不得复用 OIS 的业务 Namespace 或凭据。
- 敏感配置通过 Secret、受控环境变量或密钥管理系统注入；不得提交真实密钥到 Git。
- 日志、Kafka 事件、任务消息和异常堆栈不得输出明文凭证。
- Resource Service 只向有授权的 Worker 提供短期凭证或凭证引用；避免把长期密钥复制到任务消息。
- 配置变更需要可审计；任务执行引用的 Pipeline/Resource 配置版本必须可追溯。
- 开发环境可使用明确标识的非生产凭证，禁止复用生产凭证。

## 7. 健康检查、启动顺序与故障恢复

### 7.1 健康检查层次

| 检查类型 | 含义 | 用途 |
|---|---|---|
| Liveness | 进程仍可运行，没有陷入不可恢复状态 | 决定是否重启进程 |
| Readiness | 服务已完成启动并可接受请求/消息 | 决定是否加入流量或消费 |
| Dependency health | 关键依赖是否可用 | 降级、告警和诊断，不应简单等同于进程存活 |
| Business health | 接入积压、任务延迟、失败率、消费滞后等业务信号 | 判断服务是否真正履行职责 |

不能把“进程端口可连接”作为唯一健康标准。短暂依赖故障不应导致所有服务无限重启。

### 7.2 启动与恢复

- 数据基础设施先启动并完成 readiness，再启动依赖它们的应用服务；Nacos Server 必须先达到 readiness，九个应用再注册。
- 服务间实例寻址使用 Nacos Discovery；Compose DNS 只用于容器连接 Nacos Server 等基础设施，不替代微服务注册发现。
- 应用服务启动时执行有界重试和清晰错误报告；不能无限阻塞。
- Worker 在 Kafka、任务配置和必要资源不可用时，不应错误确认已成功处理消息。
- Scheduler 启动或恢复时必须具备触发去重/分布式锁等保护。
- Task Control 重启后从持久化状态恢复任务，不依赖内存状态作为唯一来源。
- 服务关闭时停止接收新工作，完成有界的在途处理或释放租约，再退出。
- Kafka 消费者采用明确的消费组、重平衡和失败处理策略；死信与人工重放规则在消息契约专项确定。

## 8. 资源隔离与扩缩容

### 8.1 首期资源原则

当前没有经过压测的吞吐、数据量和并发数据，因此不冻结 CPU、内存、磁盘和副本数。首期必须做到：
- 为每个容器配置可观察的资源使用指标；生产部署配置 CPU/内存 requests/limits 或等效约束。
- 为 Worker、Ingestion、Data Service 设置独立资源边界。
- 为 Kafka、MySQL、Doris 预留独立磁盘与容量告警。
- 为 JVM 服务统一定义堆内存、容器内存和 GC 观测方式。
- 通过真实业务样本压测后确定容量，不按服务数量平均分配资源。

### 8.2 扩容维度

| 组件 | 主要扩容依据 | 扩容注意事项 |
|---|---|---|
| Gateway | 请求速率、延迟、连接数 | 多实例需共享或外置限流状态 |
| Identity | 认证请求量、延迟、可用性 | 会话/令牌状态需支持多实例 |
| Platform Management | 管理 API 并发、元数据读写量 | 后续可按模块拆分 |
| Ingestion | 回调速率、请求延迟、待投递积压 | 幂等登记与 Outbox 需支持并发 |
| Pipeline | 配置读取与管理请求量 | 版本读取应可缓存且版本不可变 |
| Scheduler | 计划数量、触发频率、触发延迟 | 必须防止多副本重复触发 |
| Task Control | 活跃任务数、状态写入速率、分发延迟 | 需验证并发控制、租约和状态一致性 |
| Worker | Kafka lag、任务耗时、CPU/内存、失败率 | 可按任务类型/资源规格拆分消费组 |
| Data Service | 查询并发、P95/P99 延迟、扫描量 | 查询治理、连接池和 Doris 资源隔离 |
| Kafka | 消息吞吐、磁盘、分区和消费滞后 | 分区数需结合消费者并行度规划 |
| Doris | 数据量、导入吞吐、查询负载 | 按 FE/BE 与冷热数据策略规划 |

扩容不能只增加副本：必须同步验证 Kafka 分区并行度、数据库连接上限、任务幂等和服务端限流。

## 9. Docker Compose 开发环境规范

首期 Compose 用于本地开发、集成测试和端到端联调。当前采用两个 Compose 文件组合：compose.infrastructure.yaml 提供 MySQL 8.0.46 与 Kafka 4.1.2；compose.yaml 提供九个应用服务与 Nacos Server 2.5.1。CI 通过 COMPOSE_FILE 合并两份配置，先校验组合配置并启动 MySQL，检查四个数据库和独立应用账号，再执行 U03 显式 upgrade 脚本验证幂等性，随后构建启动全部应用。Redis、Doris 和完整可观测性栈尚未加入开发 Compose。后续扩展按以下边界组织：
- 应用服务：每个部署单元一个独立 service 定义。
- 基础设施：Nacos、MySQL、Redis、Kafka、Doris 独立 service。
- 可观测性：按开发机资源情况选择轻量组件或先使用结构化 stdout 日志。
- 网络：至少区分入口、应用内部和数据基础设施网络；允许服务加入多个网络以实现必要通信。
- 卷：数据库和消息基础设施使用命名卷；临时缓存数据明确可丢弃。
- 配置：使用环境变量文件模板；只提交 `.env.example`，不提交真实 `.env`。
- 启动：支持基础设施与应用分组启动；readiness 使用健康检查，不只依赖启动顺序。
- 调试：仅将必要端口绑定到本机 loopback；禁止默认暴露全部基础设施端口。
- 资源：提供适合开发机的默认值，但与生产配置分开维护。

CI 工作流定义了组合 Compose 配置校验、MySQL 健康/账号检查、Maven verify、九服务健康检查、Nacos 注册/注销和清理步骤。该工作流配置是验收机制，不代表本轮分支已经实际运行 CI；当前仍需以对应提交的 Actions 运行结果确认。完整基础设施栈、生产 HA 与生产网络策略仍属于后续交付。

## 10. 从单机开发到多节点生产的演进

| 阶段 | 部署形态 | 主要目标 | 不应提前做的事 |
|---|---|---|---|
| D0 开发 | 单机 Docker Compose | 启动完整服务和基础设施，跑通端到端闭环 | 不把单节点伪装成 HA |
| D1 集成/验证 | 独立主机或有限多节点容器部署 | 验证服务发现、网络策略、数据持久化、备份和恢复 | 不在没有负载数据时盲目扩容 |
| D2 生产首期 | 按故障域部署应用与数据基础设施 | 满足已定义的可用性、备份、监控和容量目标 | 不要求所有服务一开始都多副本 |
| D3 扩展 | Kubernetes 或其他编排平台、多节点 Kafka/Doris 等 | 按实际吞吐、可用性和运维能力扩展 | 不为追求技术栈完整而引入无用组件 |

迁移要求：
- 使用服务 DNS/配置发现，不依赖容器 IP。
- 应用无状态化，状态持久化在服务拥有的存储中。
- 镜像不可变，环境配置外置。
- 数据库连接、Kafka 消费组、健康检查和优雅停机具备明确契约。
- 同一镜像可部署到不同环境，不通过环境专用代码分支。
- 数据库迁移具备版本管理和可回滚/前向修复策略。

## 11. 上线前必须验证的事项

| 验证项 | 验收要求 |
|---|---|
| 服务独立运行 | 9 个部署单元分别可启动、停止、查看日志和健康状态 |
| 网络最小权限 | 未授权服务不能访问不属于其职责的管理端口和数据 |
| 持久化 | 重建应用容器不丢失业务数据；数据基础设施重启后数据按预期恢复 |
| Kafka 积压 | Worker 停止时 Ingestion 可在容量边界内继续接收并可靠留存 |
| Worker 扩容 | 增加 Worker 实例后消费并行度提升且无重复业务事实 |
| Scheduler 防重 | 多实例/重启场景不会无约束重复创建计划任务 |
| Task Control 恢复 | 服务重启后任务状态和在途任务可恢复 |
| Data Service 隔离 | 查询高负载不会拖垮 Worker 执行 |
| 备份恢复 | 完成至少一次恢复演练并记录耗时和数据损失情况 |
| 密钥安全 | Git、镜像、日志、事件和任务消息中无真实凭证 |
| 观测能力 | 能关联请求、接入事件、任务实例、执行尝试和数据写入结果 |

## 12. 待环境验证与后续专项

| 项目 | 当前状态 | 后续归属 |
|---|---|---|
| 开发机 Docker/Compose 版本与资源 | 待核验 | 工程环境基线 |
| 9 个部署单元的实际启动依赖 | 待实现时验证 | 工程骨架 |
| 生产网络分区、域名、证书与端口 | 待环境确认 | 部署实施方案 |
| MySQL、Redis、Kafka、Doris 生产 HA | 待容量与可用性目标确定 | 基础设施专项 |
| Kafka Broker/Topic/Partition 规划 | 待定义 | Kafka 专项 |
| Doris FE/BE 节点与资源规划 | 待定义 | Doris 专项 |
| CPU、内存、磁盘与副本数 | 无压测数据，暂不冻结 | 容量规划 |
| RPO/RTO、备份频率和保留周期 | 待业务要求确定 | 运维与可靠性基线 |
| Nacos Discovery 开发环境 | Nacos Server 2.5.1；九个服务使用 Discovery Starter 注册与发现 | 工程实施验收 |
| Nacos 生产隔离 | 独立 Namespace、账号和权限，待生产接入审批与核验 | 生产部署方案 |
| Observability 组件选型 | 待开发环境验证 | 可观测性专项 |
| 九服务 + Nacos Docker Compose 与环境模板 | 已定义；CI 工作流包含组合配置、健康和注册验收步骤，当前提交结果待 Actions 核实 | 工程骨架 |
| MySQL、Kafka Compose 基础设施 | 已定义于 compose.infrastructure.yaml；MySQL 8.0.46、Kafka 4.1.2 | 基础设施落地专项 |
| Redis、Doris Compose 服务 | 尚未实现 | 基础设施落地专项 |
| Platform Management 数据库连接与独立 Schema/账号 | 本轮接入；发布控制业务表迁移尚未实现 | Dataset Publication Control 契约 V1.2 |

## 13. 与其他权威文档的关系

- 上位文档：[新工程总体架构设计 V1.0](01-overall-architecture.md)。
- 服务边界依据：[应用架构设计 V1.0](02-application-architecture.md)。
- 本文是部署拓扑、环境边界、持久化、健康检查和扩缩容原则的权威入口。
- 下位实施材料包括 Docker Compose、容器配置、环境模板、端口登记、监控告警和备份恢复操作手册。
- 具体实施可以细化本文；如需改变服务边界或 Control Plane / Execution Plane 关系，必须先更新应用/总体架构并记录决策。

## 14. 版本记录

| 版本 | 状态 | 说明 |
|---|---|---|
| V1.0 | 历史基线 | 定义首期部署单元、网络分区、持久化、安全、健康检查、扩缩容和演进路径 |
| V1.1 | 历史基线 | 纳入 Nacos 服务发现、开发测试独立实例及生产 Namespace/账号隔离原则 |
| V1.2 | 当前基线 | 明确双 Compose 文件组合、MySQL 8.0.46/Kafka 4.1.2、U03 独立 Schema/账号及已有数据卷安全升级路径 |
