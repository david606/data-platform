# 应用架构设计 V1.0

> 文档类型：架构权威文档  
> 状态：V1.1 应用架构基线（服务边界已明确；首期部署组合仍需部署专项验证）  
> 适用工程：`david606/data-platform`  
> 维护责任：工程负责人  
> 上位依据：[新工程总体架构设计 V1.0](01-overall-architecture.md)  
> 用途：定义逻辑服务边界、数据所有权、服务通信、首期部署组合和端到端应用协作。  
> 边界：本文不定义具体 REST 字段、Kafka Topic/Partition、数据库 DDL、资源配额和生产 HA 参数；这些由接口契约、数据架构、Kafka 专项及部署架构继续细化。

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

### 2.2 首期建议部署单元

| 部署单元 | 包含逻辑能力 | 首期部署建议 | 拆分/扩容触发条件 |
|---|---|---|---|
| U01 Gateway | S01 Gateway | 独立部署 | 入口流量、路由策略或安全边界需要独立扩容 |
| U02 Identity | S02 Identity | 独立部署 | 身份安全边界和可用性要求独立 |
| U03 Platform Management | S03 Platform + S04 Resource + S11 Metadata 模块 | 一个部署单元，内部保持三个模块和各自数据访问边界 | 元数据读写负载、资源管理发布节奏或团队边界形成独立需求 |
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
| Worker | Resource | REST（按需） | 获取经授权的连接配置/凭证引用 |
| Worker | Doris | 数据库协议/受控写入组件 | 写入 ODS/DWD 等目标数据层 |
| Output Publisher | Platform Management Registry | REST / 受控模块 API | 提交候选版本物化证明、查询/请求发布裁决；不得访问 Registry 表 |
| Platform Management Registry | Kafka | Outbox | 发布已提交的数据集激活事实 |
| Kafka | Task Control | Kafka 事件 | 根据 Registry 权威激活事实完成任务状态收敛 |
| Kafka | Data Service | Kafka 事件 | 更新单调递增的本地活动版本投影 |
| Data Service | Doris | 数据库协议 | 按活动版本投影执行授权查询 |
| 各服务 | Observability 基础设施 | OTLP/日志/指标协议等 | 输出日志、指标和追踪 |

协议选择应保持简单：REST 负责同步请求和控制操作，Kafka 负责异步事件、任务分发和执行结果报告。不要为了“全部异步”把简单查询事件化，也不要为了“实现简单”让 Worker 与控制面形成长时间同步调用链。Topic 名称、重试参数和 Schema 仍以[事件契约与 Kafka 消息规范 V1.0](04-event-contract-and-kafka.md)的提议为准，待 ADR 批准，本文不把该提议冻结为已批准决策。

### 4.2 数据集发布协作与模块所有权

数据集发布链路在既有部署边界内增加逻辑职责，不新增首期微服务或部署单元：

| 逻辑组件 | 所属边界 | 权威职责 | 禁止事项 |
|---|---|---|---|
| Dataset Publication Registry | Platform Management 内独立逻辑模块 | 发布事务状态、publicationId 幂等、prepare/revoke/activate 裁决、expectedDatasetVersion CAS、活动版本指针及权威事件 Outbox | 不执行 Doris 写入；不归属 Metadata 目录模块；其他模块不得直接访问其表 |
| Metadata Catalog | Platform Management 内 Metadata 模块 | 数据集、字段、表结构、血缘等目录元数据 | 不拥有发布事务状态和活动版本指针 |
| Output Publisher | Worker Runtime 内部组件 | 按 taskId + attemptId 隔离输出；使用 Task Control 授权物化不可变候选版本；生成 Materialization Receipt；调用 Registry 受控 API | 不直接修改 Registry 表；不在授权前发布；不覆盖已发布版本 |
| Task Control | 独立部署单元 | 接受执行结果、持久化发布意图和 Outbox；恢复未完成发布；以 Registry 最终状态决定任务最终状态 | 不把 Worker 成功事件直接视为数据集已发布；不手工改写活动指针 |
| Data Service | 独立部署单元 | 消费 Registry 激活事件，以 Inbox + datasetVersion 单调规则维护本地只读活动版本投影 | 不读取未激活候选版本；不直接写 Registry 表 |

协作顺序固定为：Task Control 接受执行结果并持久化发布意图 → 授权 Output Publisher → Output Publisher 物化候选版本并提交 Receipt → Registry 校验并原子裁决激活 → Registry Outbox 发布 dataset.version.activated 逻辑事件 → Task Control 与 Data Service 分别消费并收敛。事件的最终 eventType、Topic、Schema 和消费组登记由事件契约专项审查，不在应用架构中预先冻结。

Registry 与 Metadata 即使首期同处 Platform Management 进程，也必须拥有独立表、Repository、迁移、内部 API、权限和运行指标。模块间只能通过明确的模块 API 协作，不得因同部署而直接共享表或 Repository。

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
- taskId、attemptId、任务类型；
- sourceId / sourceEventId 或可追溯的输入批次标识；
- pipelineId 与不可变 pipelineVersion；
- 目标数据集/层及必要的资源引用；
- correlationId、traceId、创建时间和契约版本。

消息不应携带明文凭证。配置在任务创建时解析为受控版本或引用；执行期间不得静默切换到最新配置。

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
| Dataset Publication Registry 与 Data Service 投影 | D1–D8 架构方向已确认；表结构、API、事件 Schema 和实现待专项设计 | 发布协议、事件契约与 Doris 专项 |
| REST API、错误码、鉴权传播契约 | 待定义 | API 契约专项 |
| Kafka Topic、分区、Schema、保留与 DLQ | 已有提议稿，待 ADR 批准，尚未实现 | [事件契约与 Kafka 消息规范 V1.0](04-event-contract-and-kafka.md) |
| 任务状态机、租约、重试与取消语义 | 需在实现前细化 | Task Control 设计 |
| Doris 写入方式、ODS 物理模型和幂等策略 | 待定义 | 数据架构/Doris 专项 |
| 可观测性组件与部署规格 | 待确定 | 部署架构/可观测性专项 |

## 10. 与其他权威文档的关系

- 上位约束：[新工程总体架构设计 V1.0](01-overall-architecture.md)。
- 本文是应用服务边界、数据所有权和通信模式的权威入口。
- 下位专项包括：部署架构、工程结构与 Maven 模块、数据架构、API 契约、[事件契约与 Kafka 消息规范 V1.0](04-event-contract-and-kafka.md)、Task Control 状态机。Kafka 文档当前是提议，不是已批准决策。
- 下位文档可以细化本文；如需改变已确认边界，必须先形成架构决策记录并同步更新本文和上位总体架构。

## 11. 版本记录

| 版本 | 状态 | 说明 |
|---|---|---|
| V1.0 | 历史基线 | 建立 12 个逻辑服务边界、首期部署建议、数据所有权、通信原则和首期业务链路 |
| V1.0 澄清 | 历史基线 | 明确执行结果走 Kafka、控制操作走 REST，并重申 Task Control 的状态权威和 Outbox/Inbox 事务边界。不批准 Kafka 专项中的 Topic 与重试参数 |
| V1.1 | 架构同步修订 | 明确 Registry、Metadata Catalog、Output Publisher、Task Control 与 Data Service 的发布协作边界 |
