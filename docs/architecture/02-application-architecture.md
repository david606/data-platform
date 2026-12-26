# 应用架构设计 V1.0

> 文档类型：架构权威文档  
> 状态：V1.0 应用架构基线（服务职责与边界建议已形成；部署组合为首期建议，需在部署专项验证）  
> 适用工程：`david606/data-platform`  
> 维护责任：工程负责人  
> 上位依据：[新工程总体架构设计 V1.0](01-overall-architecture.md)  
> 用途：定义逻辑服务边界、数据所有权、服务通信、首期部署组合和端到端应用协作。  
> 边界：本文不定义具体 REST 字段、Kafka Topic/Partition、数据库 DDL、资源配额和生产 HA 参数；这些由接口契约、数据架构、Kafka 专项及部署架构继续细化。数据集发布控制的逻辑接口和状态机见 [Dataset Publication Control 接口与状态机契约](06-dataset-publication-control-contract.md)（Proposed）。

## 1. 设计结论

1. 保留总体架构中的 12 个逻辑服务边界，不将其理解为首期必须运行 12 个独立进程。
2. 首期采用**多部署单元的微服务架构**，不是单体；部署单元内部允许按明确模块边界组合少量低耦合能力。
3. 首期建议形成 **9 个应用部署单元**：Gateway、Identity、Platform Management、Ingestion、Pipeline、Scheduler、Task Control、Worker Runtime、Data Service。
4. Resource 与 Metadata 首期作为 Platform Management 部署单元内的独立模块；Observability 首期优先使用基础设施组件和统一埋点规范，不先建设一个承载全部遥测数据的自研中心服务。
5. Scheduler、Task Control、Worker Runtime 必须保持职责隔离；Worker 必须可独立扩缩容。Ingestion 与 Pipeline 不合并，避免接入流量和计算负载互相影响。
6. 服务间通过 REST、Kafka 或明确的公开契约协作；禁止跨服务访问数据库表、Repository、内部类。
7. 订单、支付、退款是被接入和分析的业务数据域，不是数据平台内部替代来源系统的交易服务。

以上第 1、2、6、7 项属于已确认架构约束；第 3、4 项为首期推荐部署方案，需结合部署验证和首个闭环实施结果调整。

## 2. 逻辑服务与部署单元

### 2.1 12 个逻辑服务边界

| 编号 | 逻辑服务 | 负责 | 明确不负责 | 权威数据/状态 |
|---|---|---|---|---|
| S01 | Gateway Service | 管理 API 统一入口、路由、入口鉴权接入、限流和请求关联 ID | 业务规则、用户权限数据持久化、数据处理 | 不拥有业务权威数据；仅入口配置 |
| S02 | Identity Service | 用户、组织、角色、权限、认证主体及会话/令牌相关身份能力 | 平台资源配置、任务执行、业务数据标准化 | 身份、组织、角色、权限及认证状态 |
| S03 | Platform Service | 平台级设置、租户/空间等平台管理配置 | 数据源连接细节、任务运行状态、身份主数据 | 平台级配置 |
| S04 | Resource Service | 数据源、连接配置、资源登记、连接可用性元信息 | 保存外部业务原始消息、执行计算 | 数据源与资源定义、连接配置引用 |
| S05 | Ingestion Service | 外部回调/接口接收、来源识别、接收校验、幂等登记、原始消息留存协调和接入事件发布 | 业务交易处理、数仓指标计算、复杂下游转换 | 接入记录、原始消息接收状态、接入幂等键 |
| S06 | Pipeline Service | 数据处理流程定义、版本、解析/映射配置及处理策略 | 定时触发、任务实例最终状态、承载实际重计算负载 | Pipeline 定义及版本 |
| S07 | Scheduler Service | 基于 XXL-JOB 的定时触发、调度配置适配、触发去重 | 任务实例权威状态、数据处理执行 | 调度配置及触发记录（不作为任务状态权威） |
| S08 | Task Control Service | 任务实例创建、状态机、分发协调、重试/取消策略、执行租约和结果归并 | 定时表达式管理、具体数据转换计算 | 任务实例及其生命周期状态 |
| S09 | Worker Runtime | 消费执行命令、获取任务所需契约、执行解析/标准化/转换/写入、反馈结果 | 全局任务状态最终裁决、平台配置主数据、调度触发 | 执行尝试、局部运行结果和执行指标 |
| S10 | Data Service | 授权数据集查询、数据访问 API、查询治理和结果封装 | 原始接入、任务调度、数仓写入主流程 | 数据集/API 发布配置、访问审计 |
| S11 | Metadata Service | 数据集、字段、表、血缘等元数据管理 | 任务运行控制、业务原始数据保存 | 元数据定义与血缘记录 |
| S12 | Observability Service | 运行指标、日志、追踪、告警聚合和平台观测 | 业务任务状态权威管理、业务事实数据存储 | 观测规则/告警配置（遥测数据由观测基础设施承载） |

补充约束：
- “权威数据”表示该服务是对应数据的唯一业务写入责任方；其他服务可通过 API 或事件读取必要信息。
- Worker 可以持有执行尝试记录和本地状态，但任务实例的全局状态只能由 Task Control 决定。
- Resource 的连接凭证应使用受控密钥/配置机制保存或引用，不得明文写入普通配置表、日志或事件。
- Metadata 的首期模块归属不改变其逻辑边界；达到独立查询、写入或发布节奏后再拆分。
- Metadata 模块是 Dataset Read Contract 定义的唯一权威写入方，负责 Contract 身份、不可变版本、字段/逻辑对象定义、物理映射、查询基础能力声明及精确版本解析；该职责属于 Metadata 目录元数据边界，不归 Dataset Publication Control 或 Event Schema Registry。
- Dataset Publication Control 提议首期作为 U03 Platform Management 内的独立模块，不与 Metadata 的目录元数据模块合并；它是 Dataset Version、Publication Record 和 Published Pointer 的唯一写入权威。该模块与 Metadata 共部署不代表共享 Repository 或跨模块直接写表。
- Data Service 通过发布控制模块的公开查询契约解析 Published Pointer，并在每次查询开始时固定 Dataset Version；不得自行推断最新分区/attempt，也不得绕过发布状态查询暂存数据。

### 2.2 首期建议部署单元

| 部署单元 | 包含逻辑能力 | 首期部署建议 | 拆分/扩容触发条件 |
|---|---|---|---|
| U01 Gateway | S01 Gateway | 独立部署 | 入口流量、路由策略或安全边界需要独立扩容 |
| U02 Identity | S02 Identity | 独立部署 | 身份安全边界和可用性要求独立 |
| U03 Platform Management | S03 Platform + S04 Resource + S11 Metadata + Dataset Publication Control 模块 | 一个部署单元；四个模块保持独立职责、数据访问边界和权威数据所有权 | 元数据、资源管理或数据集发布的负载、可用性/安全边界或独立发布节奏形成明确需求后，再评估拆分 |
| U04 Ingestion | S05 Ingestion | 独立部署 | 外部回调流量、接收 SLA、来源隔离和水平扩容 |
| U05 Pipeline | S06 Pipeline | 独立部署 | 流程管理与版本发布需要独立生命周期 |
| U06 Scheduler | S07 Scheduler | 独立部署 | 调度可用性、触发规模或调度引擎替换 |
| U07 Task Control | S08 Task Control | 独立部署 | 任务状态一致性、并发控制和故障域要求 |
| U08 Worker Runtime | S09 Worker | 独立部署，可多实例横向扩容 | 按任务类型、资源规格和吞吐独立扩缩 |
| U09 Data Service | S10 Data Service | 独立部署 | 查询并发、访问 SLA 和查询资源隔离 |
| 横向基础设施 | S12 Observability 能力 | 首期使用日志、指标、追踪、告警基础组件与统一 SDK/Agent；不要求自研独立业务服务 | 统一告警治理、跨集群观测或产品化需求出现 |

这是一份**首期部署建议**，不是强制的永久服务数量。部署单元可以在同一主机或 Docker Compose 环境运行，但进程、配置、健康检查、构建产物和扩缩容边界应可区分。不能为了减少容器数量而把全部能力合并为一个应用进程。

## 3. 服务数据所有权与数据库访问规则

### 3.1 数据所有权

- 每个服务维护自己的逻辑数据模型、Repository 和迁移脚本。
- 首期可以共用一个 MySQL 实例，但应按服务划分 Schema 或至少划分独立表命名空间、账号权限和迁移责任；具体方案在数据架构/工程结构专项确定。
- 共用 MySQL 实例不等于共享数据库所有权。服务不得直接读写其他服务的表。
- Doris 中各数仓层及数据集的写入责任按数据模型和 Pipeline/Worker 的处理契约划分；Data Service 原则上只读查询，不直接修改数仓事实数据。
- 按 ADR-0005 提议，Dataset Publication Control 在 U03 内独占发布控制状态的写权限；Metadata 维护 Dataset/字段/表/血缘目录，Data Service 维护查询授权、查询治理与访问审计。三者通过公开契约协作，不共享权威表写入权。
- Dataset Read Contract 由 Metadata 维护定义及不可变版本；Dataset Publication Control 只在 Write Intent/Dataset Version 中固定 `contractId + contractVersion + schemaVersion + contractDigest` 引用，不复制 Contract 正文；Data Service 按该精确身份读取并校验定义。Query Definition 属于 Data Service 的查询治理定义，必须精确引用 Contract 版本。
- 首期受治理的数据集只通过 Data Service 对外查询；未经单独安全与架构评审，不开放 BI/报表客户端绕过 Data Service 直连 Doris 的受治理数据集访问路径。
- Redis Key 必须带服务/业务域命名空间、定义 TTL 和所有者；禁止将 Redis 当作跨服务无契约共享状态库。
- Kafka Topic 的生产者、消费者、Schema/事件版本、保留策略和敏感字段规则必须登记；Topic 设计在 Kafka 专项中冻结。

### 3.2 跨服务数据访问

允许：
1. 通过对方公开 REST API 查询或提交命令。
2. 订阅对方公开事件，建立本地只读投影或缓存。
3. 使用公开、版本化的 DTO/事件 Schema。

禁止：
1. 直接访问对方数据库表或复用对方 Repository。
2. 依赖对方内部 Java 类、内部包或未公开配置结构。
3. 通过共享数据库事务跨越多个服务边界。
4. 将 Kafka 当作同步 RPC 使用，或将 REST 轮询当作高频事件总线。
5. 在多个服务中分别维护同一权威数据的可写副本。

跨服务命令需要明确超时、幂等键、错误码和重试语义；事件需要事件 ID、发生时间、来源、版本和业务关联标识。

## 4. REST 与 Kafka 通信准则

| 场景 | 首选方式 | 原因/约束 |
|---|---|---|
| 管理端请求、配置维护、低频查询 | REST | 请求/响应清晰，便于鉴权和校验 |
| 需要立即获得校验结果的命令 | REST | 返回受理/拒绝结果；长任务只返回任务标识 |
| 任务创建后的异步执行分发 | Kafka | 解耦控制面与执行面，支持消费组和扩容 |
| 接入完成、处理完成、失败等状态通知 | Kafka 事件 | 避免调用链同步级联 |
| 外部平台回调接收 | Gateway 路由至 Ingestion REST API，或来源专用接入域名直达 Ingestion | Ingestion 是接收责任方；不得要求所有回调先经过管理 API 业务逻辑 |
| Worker 获取任务配置/契约 | REST 或任务消息携带不可变版本引用 | 任务执行必须固定配置版本；避免执行中读取漂移配置 |
| Data Service 查询 | REST | 面向消费者提供受控查询 API |
| 服务健康检查 | HTTP/Actuator 类健康端点 | 供部署平台和监控探测，不承载业务状态 |

### 4.1 主要服务协作矩阵

| 发起方 | 接收方 | 协议 | 目的 |
|---|---|---|---|
| 管理端/Gateway | Identity | REST | 认证、令牌校验或身份上下文 |
| 管理端/Gateway | Platform Management | REST | 平台、资源、元数据配置管理 |
| 管理端/Gateway | Pipeline | REST | Pipeline 定义与版本管理 |
| 管理端/Gateway | Task Control | REST | 手动任务创建、取消、查询 |
| 管理端/Gateway | Data Service | REST | 数据集/API 查询 |
| Ingestion | Kafka | Kafka | 发布接入成功事件/待处理消息 |
| Scheduler | Task Control | REST | 请求创建计划任务实例 |
| Task Control | Kafka | Kafka | 发布任务执行命令 |
| Worker | Task Control | REST | 领取、续租、心跳、取消和查询。这些控制操作不提交执行结果，也不修改任务全局状态 |
| Worker | Task Control | Kafka 事件 | 报告一次尝试的执行结果。只有 Task Control 可以据此决定全局状态 |
| Worker | Pipeline | REST（按需） | 读取指定版本处理定义；可由任务消息携带版本引用 |

### 4.2 Gateway 业务入口路由（已实现，S1）

Gateway 以**显式白名单**方式暴露业务 API，未登记路径一律由 Gateway 就地返回 404。
下游 `/internal/**` 与 `/actuator/**` 不经由 Gateway 转发；业务方不应直连下游服务端口。

| 外部路径（Gateway） | 方法 | 重写为 | 目标服务 |
|---|---|---|---|
| `/api/ingestion/events/ORDER` | POST | `/internal/ingestion/events/ORDER` | ingestion |
| `/api/ingestion/events/PAYMENT` | POST | `/internal/ingestion/events/PAYMENT` | ingestion |
| `/api/ingestion/events/REFUND` | POST | `/internal/ingestion/events/REFUND` | ingestion |
| `/api/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute` | POST | `/internal/datasets/...` | data-service |
| `/api/datasets/{datasetId}/read-resolution` | GET | `/internal/datasets/...` | data-service |
| `/api/datasets/{datasetId}/resolved-read-context` | GET | `/internal/datasets/...` | data-service |
| `/api/datasets/{datasetId}/published-version` | GET | `/internal/datasets/...` | platform-management |
| `/api/datasets/{datasetId}/read-contract` | GET | `/internal/datasets/...` | platform-management |

约束与边界：

1. 不使用 `/api/**` 之类的全路径通配转发；事件类型逐条枚举，新增事件族必须显式增加路由。
2. 每条路由同时限定 HTTP 方法与精确路径形态，方法不匹配同样返回 404。
3. Actuator 仅保留 `health`、`info`；`env`、`beans`、`configprops` 等不对业务入口开放。
4. **认证已实现（S2）**：所有 `/api/**` 路由默认要求 API Key，详见 §4.3。
5. 下游不可用时返回受控 `500 UPSTREAM_UNAVAILABLE`，不回传下游异常文本。

### 4.3 业务 API 认证与调用方身份（已实现，S2）

Gateway 在路由转发之前统一完成认证，业务服务不实现认证逻辑，也不直接暴露给业务方。

```
业务方 ──X-Api-Key──▶ Gateway ──POST /internal/auth/verify（含 X-Gateway-Token）──▶ Identity
                          │                                                          │
                          │◀────────────── callerId ─────────────────────────────────┘
                          │
                          └──X-Caller-Id: <可信 callerId>──▶ 下游业务服务
```

| 项 | 约定 |
|---|---|
| 客户端凭证头 | `X-Api-Key: <keyId>.<secret>` |
| 凭证存储 | Identity 只保存 SHA-256 哈希，不保存明文 |
| 凭证来源 | 外部配置（环境变量或受保护文件），**不含任何内置默认凭证** |
| 认证接口 | `POST /internal/auth/verify`，仅接受携带 `X-Gateway-Token` 的调用 |
| 下游身份头 | `X-Caller-Id`，由 Gateway 在认证后写入 |
| 不透传下游 | `X-Api-Key`、`X-Gateway-Token`；客户端提交的 `X-Caller-Id` 一律被覆盖 |

错误语义（严格区分）：

| 场景 | HTTP | code |
|---|---|---|
| 无凭证 / 凭证无效 / 已禁用 / 已过期 | 401 | `UNAUTHORIZED` |
| 无权限 | 403 | （保留，当前最小实现未产生此分支） |
| Identity 不可用或超时 | 503 | `AUTHENTICATION_UNAVAILABLE` |
| 路由未登记 | 404 | `ROUTE_NOT_FOUND` |

**认证服务故障绝不等于放行**：Identity 超时、连接失败或响应不可解析时，Gateway 返回 503 并拒绝转发。

凭证轮换：为同一 `callerId` 新增一个 `keyId`，旧凭证设为 `enabled: false` 或等待 `expires-at` 到期。

### 4.4 内部服务间认证（已实现，SEC-01/SEC-03）

Gateway 认证只覆盖对外 `/api/**`。服务之间读取敏感内部数据需要独立的服务身份认证，不复用 `X-Gateway-Token`。

| 项 | 约定 |
|---|---|
| 凭证头 | `X-Service-Token`（令牌）+ `X-Service-Id`（服务标识） |
| 令牌来源 | 环境变量，**不含任何内置默认值**；未配置时一律拒绝 |
| 令牌比较 | 恒定时间比较（`MessageDigest.isEqual`），不得使用 `equals` |
| 身份判定 | 令牌有效 **且** 服务标识在允许列表内，两者缺一不可 |
| 不复用 | 不得与 `X-Gateway-Token` 或任何对外凭证共用同一个值 |
| 失败语义 | 未认证 → 401；未配置令牌 → 503；已认证但未授权 → 404（不确认资源存在） |

当前已实现范围：仅 `GET /internal/ingestion/records/{id}/raw-payload`（Worker Runtime 读取原始报文）。
**其他 `/internal/**` 接口尚未完成安全审查，不得据此推断它们已受保护。**

### 4.5 受保护接口的认证过滤约束（强制）

以下约束来自 SEC-03 实测缺陷，适用于所有受保护敏感接口：

> **不得仅根据 HTTP 方法决定是否执行认证过滤。** 所有可能进入受保护业务处理逻辑的请求都必须经过认证与授权；不支持的方法应明确拒绝，不得触发敏感业务读取。

具体要求：

1. 认证过滤器的匹配条件应基于**路径**，不得基于 `method` 提前放行。
2. 方法判断（若需要）必须放在认证**之后**，或至少保证「不支持的方法」在任何情况下都不进入业务处理。
3. 必须考虑框架的方法隐式映射：Spring MVC 会把 `HEAD` 分派到 `@GetMapping` 处理方法，因此「只保护 GET」等于「HEAD 完全不设防」。
4. 测试必须验证「敏感读取方法是否被调用」，不能只断言 HTTP 状态码。

反例（SEC-03 修复前的实际缺陷）：

```java
// 错误：非 GET 直接跳过过滤器
return !"GET".equalsIgnoreCase(request.getMethod());
```

该写法导致未认证的 `HEAD` 请求返回 200，并真实读取了原始报文。

### 4.6 服务数据访问与协议约定

| Worker | Resource | REST（按需） | 获取经授权的连接配置/凭证引用 |
| Worker | Doris | 数据库协议/受控写入组件 | 写入 ODS/DWD 等目标数据层 |
| Data Service | Doris | 数据库协议 | 执行授权查询 |
| 各服务 | Observability 基础设施 | OTLP/日志/指标协议等 | 输出日志、指标和追踪 |

协议选择应保持简单：REST 负责同步请求和控制操作，Kafka 负责异步事件、任务分发和执行结果报告。不要为了“全部异步”把简单查询事件化，也不要为了“实现简单”让 Worker 与控制面形成长时间同步调用链。Topic 名称、重试参数和 Schema 仍以 [事件契约与 Kafka 消息规范 V1.0](04-event-contract-and-kafka.md) 的提议为准，待 ADR 批准，本文不把该提议冻结为已批准决策。

## 5. 首期订单、支付、退款数据链路

### 5.1 端到端流程

```mermaid
flowchart LR
  A[POS / 外卖 / 团购等来源] -->|回调或接口| B[Gateway / 专用入口]
  B --> C[Ingestion]
  C --> D[接入登记与原始消息留存]
  C --> E[Kafka: IngestionAccepted]
  E --> F[Task Control]
  F --> G[Kafka: TaskExecutionRequested]
  G --> H[Worker Runtime]
  H --> I[Pipeline 定义/版本]
  H --> J[Resource 配置/凭证引用]
  H --> K[ODS 原始层]
  H --> L[DWD 标准明细]
  L --> M[DIM / DWS]
  M --> N[ADS]
  N --> O[Data Service]
```

流程说明：
1. 来源平台推送订单、支付或退款消息；接入地址可经 Gateway 路由，也可为外部回调配置专用入口。Gateway 不应成为业务数据处理层。
2. Ingestion 校验来源身份、基本格式、来源事件标识和幂等键，登记接收记录并确保原始内容可追溯。
3. 接入记录与待发布事件应采用可靠发布机制（首期可采用 MySQL Inbox/Outbox 模式或等效实现），避免“数据库已登记但 Kafka 未发布”造成永久丢失；不能仅依赖内存后再发 Kafka。
4. Task Control 根据接入事件和处理策略创建任务实例，维护唯一权威状态，并将执行命令发布到 Kafka。
5. Worker 按任务固定的 Pipeline/契约版本和 Resource 引用执行处理，产出 ODS、DWD 等目标数据，并通过 Kafka 事件报告本次尝试的结果。
6. 后续汇总和数据集发布按数仓分层规则推进；Data Service 提供授权查询，不参与写入链路。
7. 失败消息、任务重试和人工重放必须保留原始事件关联，不能覆盖或丢失原始接收记录。

### 5.2 业务数据约束

- 订单、支付、退款均是首期数据域；不得把支付和退款推迟为“未来扩展”。
- 一个订单可对应多笔支付；一个订单可对应多次退款。
- 每笔退款必须关联原支付记录；来源缺少关联信息时应记录质量问题，不得仅凭订单号臆造关联。
- 支付流水与退款流水分别建模、分别保留来源标识和来源主键。
- 来源原始金额、币种、精度与原始字段必须保留；标准金额单独存储，并保留标准化规则/版本及转换可追溯信息。
- 平台负责数据接收、留存、标准化、分析和服务，不替代 POS、外卖、团购或支付来源系统的交易权威。

## 6. 关键契约与可靠性要求

### 6.1 任务执行契约

任务执行消息至少应引用：
- `taskId`、`attemptId`、单调递增且由 Task Control 授予的 `fencingToken`、任务类型；
- `sourceId` / `sourceEventId` 或可追溯的输入批次标识；
- `pipelineId` 与不可变 `pipelineVersion`；
- 目标数据集/层及必要的资源引用；
- `leaseExpiresAt`（执行授权租约信息）、`correlationId`、`createdAt` 和 Payload `schemaVersion`。业务链路关联使用 `correlationId`；分布式追踪上下文通过 W3C `traceparent` Header 传播。两者用途不同，不得互相替代。

消息不应携带明文凭证。配置在任务创建时解析为受控版本或引用；执行期间不得静默切换到最新配置。

输入引用必须解析到确定的接入记录/批次及不可变内容版本；多输入任务应使用不可变输入清单。Pipeline 与影响结果的 Resource/配置必须固定到不可变版本或内容摘要，不能只引用“最新”名称。Worker 执行期间不得替换输入、Pipeline 或资源版本；需要变更时由 Task Control 创建新的 attempt。

Worker 输出按 `taskId + attemptId` 隔离，并以不可变输出清单引用。成功结果事件携带的输出引用必须能校验 `taskId`、`attemptId`、`fencingToken` 和输出内容版本/摘要。Task Control 接受结果时再次校验执行身份；成功事件不代表 Doris 数据集已发布或对外可见。

原始报文、输入、Pipeline/Resource 版本和输出的引用不得指向可变“latest”对象，也不得内嵌凭证或可公开访问的签名地址。对象生命周期必须覆盖仍有效的重放、重跑、审计和合规依赖；具体 TTL、删除审批、存储权限和加密策略由数据保留/安全及数据写入专项确定。失败事件只传递受控错误类别、稳定安全错误码和经脱敏的诊断摘要/引用，不传递明文异常堆栈、原始报文或凭证。

### 6.2 幂等与重试

- Ingestion 对来源事件建立稳定幂等键；相同来源事件重复到达时可识别重复，不得重复生成业务事实。
- Kafka 消费端以事件 ID、任务/尝试 ID 和目标写入幂等策略共同保障重复投递安全。
- Task Control 对重复触发、重复创建任务和迟到结果有确定处理规则。
- Worker 执行超时或进程退出后，由 Task Control 根据租约/心跳和重试策略决定是否重新分发。
- 重试必须区分可重试错误、不可重试错误和人工处置错误；设置次数上限与退避策略。
- 事件发布使用 Outbox 或等效可靠机制；消费者使用 Inbox/去重记录或等效机制。业务状态变更与待发布事件在同一本地事务提交。消费者在本地处理提交完成前不提交 Offset；必须进入死信的消息，要等死信发布确认后才提交原 Offset。
- Task Control 接受执行结果前校验任务、尝试、当前状态和执行权。重复结果、迟到结果和旧 attempt 的结果不得直接改写全局任务状态。Worker 只报告结果。
- 重试次数、退避时间和 Schema 兼容细则属于事件契约提议，待 ADR 批准。Outbox/Inbox 的表结构仍未确定。

### 6.3 故障隔离

- Worker 故障不得导致 Task Control 丢失任务状态。
- Scheduler 故障恢复后不得无约束地重复创建任务。
- Ingestion 与 Worker 独立部署、独立扩容；下游积压不得阻塞所有外部接入请求。
- Data Service 查询资源应与 Worker 写入/计算资源隔离，避免分析查询拖垮执行链路。
- Identity 不可用时，管理入口按安全策略拒绝受保护操作；已受理的后台任务不应因每一步都同步调用 Identity 而级联失败。
- 单一来源异常或消息格式变化应能隔离在对应来源适配与处理流程中。

## 7. 服务依赖与禁止循环

建议的依赖方向：

```mermaid
flowchart TB
  G[Gateway] --> I[Identity]
  G --> PM[Platform Management]
  G --> P[Pipeline]
  G --> T[Task Control]
  G --> D[Data Service]
  S[Scheduler] --> T
  ING[Ingestion] --> K[Kafka]
  T --> K
  K --> W[Worker]
  W --> P
  W --> PM
  W --> DB[(MySQL / Doris)]
  D --> DB
```

规则：
1. Gateway 是入口，不成为所有服务的业务依赖中心；服务间内部调用不应绕回 Gateway。
2. Scheduler 可以调用 Task Control 创建任务，但 Task Control 不反向调用 Scheduler 获取任务状态。
3. Task Control 通过 Kafka 分发执行命令；Worker 通过 Kafka 事件报告执行结果，Task Control 决定全局状态。
4. Worker 只依赖公开的 Pipeline/Resource 契约，不依赖 Platform、Identity 的内部实现。
5. Pipeline 定义服务不直接调用 Worker；它发布版本化定义，Worker 按任务引用读取。
6. Data Service 只依赖已发布数据集和授权上下文，不反向依赖 Worker 或 Scheduler。
7. 事件消费者如需回调生产者 API，必须说明必要性并防止形成双向同步依赖；优先通过事件回传状态。
8. 任何循环依赖都应在架构评审中阻断，不允许用共享数据库或延迟注入掩盖。

## 8. 首期实施顺序与验收边界

按最小端到端业务闭环推进，而不是一次性实现全部 12 项逻辑能力：

| 顺序 | 实施范围 | 最小验收结果 |
|---|---|---|
| 1 | 工程骨架、Gateway、Identity 基础、Platform Management 基础、可观测性基础 | 服务可独立构建启动；基础鉴权、配置、日志/健康检查可用 |
| 2 | Ingestion + Kafka + 原始消息留存 | 一个来源的订单/支付/退款消息可接收、去重、追踪和可靠投递 |
| 3 | Task Control + Worker Runtime | 可创建任务、分发执行、回报状态、失败重试且状态可追溯 |
| 4 | Pipeline | 能通过版本化处理定义完成至少一种来源消息解析和标准化 |
| 5 | Doris ODS/DWD + Data Service | 原始与标准明细可查询，查询权限和数据关联可验证 |
| 6 | Scheduler | 定时触发能创建任务；重复触发不会产生重复业务事实 |
| 7 | Metadata 能力增强 | 数据集、字段和基础血缘可登记、可查询 |

验收必须使用真实可运行的服务进程和基础设施，不以仅有接口定义、空模块或 Mock 测试替代端到端闭环。首期先支持一个真实来源的订单、支付、退款全链路，再扩展来源数量。

## 9. 待专项确认与验证

| 项目 | 当前状态 | 后续归属 |
|---|---|---|
| 9 个首期部署单元 | 建议方案，待部署专项验证 | 部署架构 |
| Platform/Resource/Metadata 首期合并部署 | 建议方案，需验证数据边界与负载 | 部署架构、工程结构 |
| MySQL 按服务 Schema/账号隔离方式 | 待确定 | 数据架构、工程结构 |
| Ingestion 原始消息持久化容量与归档策略 | 待确定 | 数据架构、部署架构 |
| Inbox/Outbox 的具体表结构和发布实现 | 原则已确定，技术实现待确定 | 工程开发基线 |
| REST API、错误码、鉴权传播契约 | 待定义 | API 契约专项 |
| Kafka Topic、分区、Schema、保留与 DLQ | 已有提议稿，待 ADR 批准，尚未实现 | [事件契约与 Kafka 消息规范 V1.0](04-event-contract-and-kafka.md) |
| 任务状态机、租约、重试与取消语义 | 需在实现前细化 | Task Control 设计 |
| Doris 写入方式、ODS 物理模型和幂等策略 | 待定义 | 数据架构/Doris 专项 |
| 可观测性组件与部署规格 | 待确定 | 部署架构/可观测性专项 |

## 10. 与其他权威文档的关系

- 上位约束：[新工程总体架构设计 V1.0](01-overall-architecture.md)。
- 本文是应用服务边界、数据所有权和通信模式的权威入口。
- 下位专项包括：部署架构、工程结构与 Maven 模块、数据架构、API 契约、[事件契约与 Kafka 消息规范 V1.0](04-event-contract-and-kafka.md)、Task Control 状态机。Kafka 文档当前是提议，不是已批准决策。
- Worker 输出如何成为正式可见数据集，由 [数据写入与数据集发布架构专项 V1.0](05-data-write-and-publication.md) 定义；该专项当前为 Proposed，Dataset Publication Control 的服务归属和 Doris 原子可见性仍待 ADR/验证。
- 下位文档可以细化本文；如需改变已确认边界，必须先形成架构决策记录并同步更新本文和上位总体架构。

## 11. 版本记录

| 版本 | 状态 | 说明 |
|---|---|---|
| V1.0 | 当前基线 | 建立 12 个逻辑服务边界、首期部署建议、数据所有权、通信原则和首期业务链路 |
| V1.0 澄清 | 当前基线 | 明确执行结果走 Kafka、控制操作走 REST，并重申 Task Control 的状态权威和 Outbox/Inbox 事务边界。不批准 Kafka 专项中的 Topic 与重试参数 |
| V1.0 Read Contract 边界澄清 | 当前基线补充 | 明确 Metadata 对 Dataset Read Contract 的定义权威、Publication Control 的版本绑定职责，以及 Data Service 对 Query Definition 的治理职责 |
