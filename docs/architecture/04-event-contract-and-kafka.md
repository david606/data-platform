# 事件契约与 Kafka 消息规范 V1.0

> 文档类型：架构专项设计  
> 状态：提议 / 未实现。本文不是已批准 ADR，也不是已交付能力说明。  
> 代码基线：`main` `b04927f`  
> 上位约束：[新工程总体架构设计 V1.0](01-overall-architecture.md)、[应用架构设计 V1.0](02-application-architecture.md)  
> 维护责任：架构主题。事件目录、Topic、信封字段、兼容规则或可靠性语义变化时更新本文。  
> 默认加载：否。仅在事件契约、Kafka 或跨服务异步协作任务中加载。

## 0. 文档准入与现状边界

本文长期保存平台内部事件的统一模型和 Kafka 使用规则。总体架构把 Topic、分区和消息契约留给专项设计，应用架构把 Kafka Topic、Schema、保留和 DLQ 标为待定义。现有文档没有这一主题的权威正文，因此单独成文，不把规则散落到多份架构文档。

本文只约束平台内部事件。它不定义外部来源的回调协议，不把任何单一来源平台的字段提升为全局信封，也不描述订单、支付、退款的业务状态机。

对照 `b04927f` 的代码与 Compose，能力边界如下。

| 能力 | 现状 |
|---|---|
| `PlatformEventEnvelope` | 已有 Java record，字段少于本文目标模型。尚无生产者或消费者使用它 |
| `CorrelationId` 与 HTTP `X-Correlation-Id` | 已实现。只覆盖 HTTP 入口，没有传入 Kafka |
| JSON Schema、Schema Registry、契约测试 | 未实现。首期不引入 Schema Registry |
| `spring.kafka` 与应用 Compose 中的 Kafka 地址 | 未配置。ingestion、task-control、worker-runtime 仅声明了 `spring-boot-starter-kafka` |
| Kafka Broker | 开发 Compose 已有单节点 `apache/kafka:4.1.2`。自动建 Topic 关闭，默认分区数为 3，副本因子相关配置为 1 |
| Topic、生产者、消费者、Outbox、Inbox、死信 | 未实现 |
| MySQL 按服务分库 | ingestion、task-control、worker-runtime 已有独立库和账号。Outbox/Inbox 表未建 |
| Redis、Doris、追踪后端 | 未接入当前 Compose。本文不假定它们已经可用 |

开发 Broker 的 `KAFKA_NUM_PARTITIONS=3` 只是自动建 Topic 时的 Broker 默认值。自动建 Topic 已经关闭。该数字不是任何业务 Topic 的生产分区数。

## 1. 设计目标和适用范围

目标：

1. 平台服务之间用同一套事件信封、命名、可靠性和兼容规则交换事实。
2. 异步事实走 Kafka；需要立即受理结果的命令继续走 REST。
3. 消费端能识别重复、保留因果并按同一业务主键保持有限顺序。
4. Payload 与各服务内部实体分离，Schema 可以独立演进。

适用范围：

- 部署单元之间发布的业务事实和任务执行事实，首期包括 Ingestion、Task Control、Worker Runtime，以及被这些事实引用的 Pipeline、Scheduler。
- Gateway、Identity、Platform Management、Data Service 首期不进入事件目录。以后新增事件必须先登记到第 9 节，不能另起一套信封。

非目标：

- 不把 Kafka 当作同步 RPC 或跨服务事务协调器。
- 不承诺 MySQL、Kafka、Doris 组合的端到端 Exactly Once。
- 不在本文件中创建 Topic、表、生产者或消费者。

已确认约束在本文中继续有效：Task Control 是任务全局状态的唯一权威；Worker 只执行并报告结果；服务之间不共享数据库表；凭证不得进入消息。这些条款来自总体架构和应用架构，不是本文新发明的运行能力。

## 2. 统一事件模型

事件正文是一个 JSON 对象，UTF-8 编码。信封字段承载传输和追溯语义，`payload` 承载该事件类型自己的业务事实。未知的信封字段必须被消费者忽略，以便以后增加可选字段。

时间一律使用 UTC，序列化为带 `Z` 的 ISO-8601 字符串。标识字段使用字符串，不使用来源平台的私有主键类型作为信封类型。

| 字段 | 类型 | 必填 | 生成规则 | 语义 | 兼容性 |
|---|---|---|---|---|---|
| `eventId` | string | 是 | 生产者生成的 UUID 文本，小写。推荐 UUID v7，UUID v4 同样有效。重投、重放必须复用原值 | 事件身份。幂等主键 | 不可改变含义，不可复用给另一件事实 |
| `eventType` | string | 是 | 见第 4 节。由生产者按目录填写 | 事实名称，不是 Topic 名，也不是 Java 类名 | 已发布类型的含义不可更改；新事实使用新类型 |
| `schemaVersion` | integer | 是 | 该 `eventType` 的 Payload Schema 版本，从 1 开始 | 只描述 `payload`，不描述信封结构 | 只在 Payload 不兼容变更时加 1 |
| `occurredAt` | string | 是 | 业务事实成立的时间，由生产者写入 | 业务时间。不是 Broker 追加时间 | 精度保持毫秒或更高；不得改成本地时区 |
| `publishedAt` | string | 是 | 生产者把事件写入 Outbox 的时间 | 可靠发布意图成立的时间。不是 Kafka 日志时间 | 新增字段；见第 2.1 节 |
| `producer` | string | 是 | `spring.application.name`，与部署单元一致，如 `ingestion`、`task-control`、`worker-runtime` | 发布该事实的平台服务 | 稳定服务名。来源业务系统不是 producer |
| `subject` | string | 是 | `{entityType}/{entityId}`，必要时 `{entityType}/{entityId}/{childType}/{childId}` | 事件描述的主体 | 同一事件类型的主体格式保持稳定 |
| `correlationId` | string | 是 | 沿用 `CorrelationId`：`[A-Za-z0-9._:-]{1,128}`。入口已有 HTTP `X-Correlation-Id` 时原样传递，否则由入口服务生成 | 一条业务处理链的关联标识，可跨多次事件和 HTTP 调用 | 与现有 HTTP 关联标识是同一个值 |
| `causationId` | string | 否 | 直接导致本事件的 `eventId`。链路起点省略 | 直接因果，不是整条链路的关联 ID | 省略与 JSON `null` 等价；消费者都要接受 |
| `payload` | object | 是 | 由该事件类型的 JSON Schema 约束。不得为 `null`、数组或字符串 | 业务事实。不得放入内部实体或持久化对象 | 按第 7 节演进 |

补充规则：

- 重投不产生新的 `eventId`、`occurredAt` 或 `payload`。新的业务事实，包括同一次任务的新执行尝试，使用新的 `eventId`，并把前一事件写入 `causationId`。
- `correlationId` 在整条链路中保持不变。`causationId` 只指向直接前驱。
- 分区 Key 可以和 `subject` 不同。Key 决定顺序边界，`subject` 标明业务主体。
- 信封不包含来源平台名称、店铺、订单号、金额或原始报文字段。这些只属于具体 Payload，或属于 Ingestion 自己的原始报文存储。

### 2.1 现有 PlatformEventEnvelope

当前类型位于 `platform-contracts`：

```java
PlatformEventEnvelope(eventId, eventType, schemaVersion, occurredAt, source, correlationId, payload)
```

| 目标字段 | 当前字段 | 评估 |
|---|---|---|
| `eventId`、`eventType`、`schemaVersion`、`occurredAt`、`correlationId`、`payload` | 同名存在 | 保留。`schemaVersion` 继续使用整数，语义限定为 Payload 版本 |
| `producer` | `source` | 建议以后把 `source` 改为 `producer`。当前名称容易被理解成外部来源系统 |
| `publishedAt`、`subject`、`causationId` | 不存在 | 目标模型需要这些字段。本次不修改 Java record |
| 外部来源系统 | 没有独立信封字段 | 继续放在 Ingestion Payload 或原始报文中，不占用 `source` |

在第一个事件真正发布之前，生产者和消费者应一次完成信封调整。在此之前不要向 Kafka 发布半套字段。本次不修改该类，因此仓库里的 record 仍是未接入运行路径的初始类型。

## 3. Kafka Headers

信封是事实的权威副本。Header 只放路由、追踪和无需反序列化即可过滤的传输元数据。两边都出现的身份字段必须字节级一致；不一致的消息按毒消息处理，不猜测哪一侧正确。

| Header | 必填 | 与信封的关系 |
|---|---|---|
| `eventId` | 是 | 等于信封 `eventId` |
| `eventType` | 是 | 等于信封 `eventType` |
| `schemaVersion` | 是 | 信封整数的十进制文本 |
| `correlationId` | 是 | 等于信封 `correlationId`，也等于同一链路的 HTTP `X-Correlation-Id` |
| `content-type` | 是 | 固定 `application/json; charset=utf-8` |
| `traceparent` | 追踪启用后必填 | 只存在于 Header。W3C Trace Context。信封不复制该值 |
| `tracestate` | 否 | 只存在于 Header。有 `traceparent` 时按 W3C 规则传递 |

`causationId`、`publishedAt`、`occurredAt`、`producer`、`subject` 和 `payload` 不以 Header 重复保存。追踪后端尚未选型，也没有接入运行环境；在追踪启用前，缺少 `traceparent` 不构成拒绝消息的理由。启用之后，生产者从当前追踪上下文写入，消费者恢复到处理上下文，但不把追踪标识当作业务幂等键。

禁止放入 Header 或消息体：`Authorization`、Cookie、数据库密码、云凭证、连接串、访问令牌和刷新令牌。

## 4. 事件命名规范

### 4.1 eventType

格式：`{domain}.{noun}.{verb}`，全小写，点分三段。动词使用过去式或已完成态，因为事件记录已经发生的事实。

允许的字符是小写字母和数字，段首必须是字母。示例：`ingestion.record.accepted`、`task.execution.requested`。

禁止：

- 使用来源平台、渠道或客户名称作为类型前缀或中间段。
- 使用 Java 类名、Topic 名或数据库表名充当 `eventType`。
- 在已发布类型上改变动词含义。含义变化时新建类型。

### 4.2 Topic

格式：`dp.{domain}.{name}.v{major}`。`name` 使用小写字母、数字和连字符。主版本从 1 开始。

示例：`dp.ingestion.record-accepted.v1`。

死信 Topic 是原 Topic 名加 `.dlt`，例如 `dp.task.execution-requested.v1.dlt`。死信不另起一套业务命名。

Topic 主版本只在分区 Key、顺序承诺或消费者无法并行处理的不兼容传输契约变化时增加。只增加 Payload 可选字段时不升级 Topic 主版本。

### 4.3 Schema 文件

首期 Schema 放在 Git，路径约定为：

`platform-contracts/src/main/resources/schemas/events/{eventType}/v{schemaVersion}.schema.json`

`eventType` 中的点保留，作为目录名的字面量。例如 `ingestion.record.accepted/v1.schema.json`。在第一个真实事件实现之前不创建空 Schema 目录。

### 4.4 版本升级

| 变更 | 处理 |
|---|---|
| Payload 增加可选字段，旧消费者可忽略 | 保持 `schemaVersion` 和 Topic 主版本 |
| 收紧字段、改类型、改含义、删除或把可选改为必填 | `schemaVersion` 加 1，并保留旧 Schema 文件 |
| 分区 Key 或顺序承诺变化 | 新 Topic 主版本；旧 Topic 在消费者迁移完成前继续保留 |
| 信封增加可选且可忽略的字段 | 不增加 `schemaVersion` |
| 信封删除或改变已有字段含义 | 新 Topic 主版本，并先完成 ADR |

## 5. Topic 设计

四个首期事实分别使用独立 Topic。执行成功和执行失败不合并，因为失败重试、死信和回放的操作对象不同。分区数、副本数和保留时间都不在本文冻结；下表的生产者、消费者、Key 和顺序是提议规则。

开发环境可以显式创建较小分区数，但创建参数必须写在以后的 Topic 清单中。禁止因为 Broker 默认值是 3 就省略 Topic 级配置。生产副本数和最小同步副本遵循部署架构，不把当前单 Broker、副本因子 1 视为生产配置。

| Topic | eventType | 生产者 | 消费者 | 消息 Key | 顺序 |
|---|---|---|---|---|---|
| `dp.ingestion.record-accepted.v1` | `ingestion.record.accepted` | Ingestion | Task Control | `ingestionRecordId` | 同一接入记录的重放保持相对顺序。不同记录之间无顺序 |
| `dp.task.execution-requested.v1` | `task.execution.requested` | Task Control | Worker Runtime | `taskId` | 同一任务的多次分发保持相对顺序 |
| `dp.task.execution-succeeded.v1` | `task.execution.succeeded` | Worker Runtime | Task Control | `taskId` | 同一任务的成功报告保持相对顺序 |
| `dp.task.execution-failed.v1` | `task.execution.failed` | Worker Runtime | Task Control | `taskId` | 同一任务的失败报告保持相对顺序 |

这四个 Key 都必须是非空 UTF-8 字符串。

消费组按“一个消费部署单元 + 一个 Topic”命名：

| Topic | 消费组 |
|---|---|
| `dp.ingestion.record-accepted.v1` | `task-control.ingestion-record-accepted` |
| `dp.task.execution-requested.v1` | `worker-runtime.task-execution-requested` |
| `dp.task.execution-succeeded.v1` | `task-control.task-execution-succeeded` |
| `dp.task.execution-failed.v1` | `task-control.task-execution-failed` |

另一个服务如果也要读取同一 Topic，必须使用自己的消费组，不能加入上表中的组。

保留策略的已定部分只有：事件 Topic 使用 `cleanup.policy=delete`，不使用日志压缩。压缩会删除重放所需的历史记录。保留时长、单分区大小和生产分区数等待容量、重放窗口和合规要求，本文不编造数值。

Scheduler 通过 REST 请求 Task Control 创建任务，不直接发布执行 Topic。Pipeline 不发布这四个事件；它的不可变版本由执行请求 Payload 引用。

跨 Topic 没有顺序承诺。任务的全局状态顺序以 Task Control 的持久化状态机为准，不以成功 Topic 和失败 Topic 的到达先后为准。

## 6. 消息可靠性

平台承诺至少一次投递、消费幂等和可追溯重放。MySQL 中的业务提交、Kafka 的日志追加、Doris 的分析写入是三次独立持久化。三者之间不提供端到端 Exactly Once。Kafka 生产者的幂等或事务能力只覆盖 Broker 写入，不能延伸为跨存储的一次成功。

### 6.1 Outbox

生产者在自己的数据库事务中同时提交业务状态和待发布事件。事务提交后，发布器才向 Kafka 发送。收到 Broker 确认后，才能把 Outbox 记录标为已发布。

发布器崩溃或确认丢失时允许再次发送同一 `eventId`。禁止只把事件放在内存或请求线程里，待数据库提交后再碰运气发送。Outbox 表结构不在本文定义。

### 6.2 Inbox 与 Offset

消费者关闭自动提交。处理顺序是：

1. 校验信封、Header 一致性和 Payload Schema。
2. 在本服务自己的事务中记录 `eventId`，并完成该事实对应的本地写入。
3. 事务提交成功后，再提交该记录的 Offset。

`eventId` 已存在时，本次投递视为已经处理，提交 Offset 并返回，不重复产生业务结果。Offset 提交失败会导致再投递，Inbox 必须吸收这次重复。

消费者不得在业务事务提交前提交 Offset。也不得在确认已经成功处理之前向 Kafka 发送处理完成的应答。

### 6.3 重复、失败、重试和死信

| 类别 | 判定 | 处理 |
|---|---|---|
| 重复投递 | 相同 `eventId` 已成功处理 | 提交 Offset，不重复执行业务结果 |
| 可重试失败 | 依赖超时、短暂不可用、锁冲突 | 进程内有限次退避重试 |
| 不可重试失败 | Schema 不合法、Header 与信封冲突、无法解析 | 写入原 Topic 的 `.dlt`，再提交原 Offset |
| 业务失败 | 处理已完成，业务结果是失败 | 发布对应失败事件；提交原 Offset。不把正常业务失败当作死信 |

重试必须有次数上限。毒消息进入死信后，分区可以继续处理后续消息；因此死信会打断该 Key 的临时顺序。死信保留原 Key、原信封和原 Header，并增加失败分类与安全的错误码。错误文本不得包含凭证、原始密钥或无界堆栈。

### 6.4 重放与顺序边界

重放保持原 `eventId`。纠正后的新事实使用新 `eventId` 和新的 `causationId`，不能覆盖旧事实。

顺序只存在于同一 Topic、同一 Key 的连续成功消费。以下情况都没有全局顺序：

- 不同 Key。
- 不同 Topic，包括请求、成功、失败和死信。
- 消费者并行处理不同分区。
- 死信之后的人工重放。

Worker 不能根据消息到达顺序宣布任务的全局状态。只有 Task Control 能根据已接受的事实推进任务状态。

## 7. Schema 兼容

首期 Schema 使用 JSON Schema，由 Git 管理，放在 `platform-contracts`。不引入 Schema Registry，也不把 Schema 放进某个服务的私有源码。

Payload 与服务内部 Java 实体分离。内部实体可以变化，只要已发布 Schema 仍满足兼容规则。消费者按 `eventType` 加 `schemaVersion` 选择 Schema，不按生产者的类名反序列化。

兼容测试在第一份 Schema 进入仓库时成为构建门槛：

- 同一版本的样例必须通过 Schema。
- 相邻版本的兼容方向必须可自动判定。
- 只增加可选字段的变更不得被误判为新的 `schemaVersion`。
- 不兼容变更没有提升 `schemaVersion` 时，检查失败。

该测试目前不存在，本文不把它写成已经启用的 CI 步骤。

## 8. 安全和数据保护

消息体、Header、Key 和死信都不得携带明文密码、令牌、私钥、Cookie 或数据库连接串。资源只引用资源标识和不可变版本。Worker 需要连接信息时，按应用架构通过受控接口取得短期凭证或凭证引用，不从事件中读取长期密钥。

原始报文由 Ingestion 按自己的数据所有权留存。接入事件 Payload 携带接入记录标识、幂等键、来源系统代码、来源事件标识、内容摘要和存储引用。来源系统代码是配置数据，不是事件类型的一部分。原始报文中的来源专用字段留在原始存储或该来源自己的后续 Payload 中，不进入平台信封。

单条消息还要遵守 Broker 的消息大小限制。可能超过限制或包含敏感原文的内容使用存储引用，不把原文直接塞进事件。

日志可以记录 `eventId`、`eventType`、`schemaVersion`、`correlationId`、`subject` 和内容摘要。日志不整段打印 Payload、原始报文、Header 中的凭证或异常里的连接参数。追踪标识只按追踪系统的规则记录。

## 9. 首期事件目录

| eventType | 含义 | 生产者 | 消费者 | Key | Payload 责任方 |
|---|---|---|---|---|---|
| `ingestion.record.accepted` | 一条外部输入已被接收、完成幂等登记并可追溯 | Ingestion | Task Control | `ingestionRecordId` | Ingestion。内容是接入标识、来源代码、摘要和存储引用 |
| `task.execution.requested` | Task Control 已决定分发一次执行尝试 | Task Control | Worker Runtime | `taskId` | Task Control。内容至少包含 `taskId`、`attemptId`、任务类型、输入引用、Pipeline 标识和不可变版本、资源引用 |
| `task.execution.succeeded` | 某次尝试已执行完成，执行侧认为结果成功 | Worker Runtime | Task Control | `taskId` | Worker Runtime。内容包含 `taskId`、`attemptId` 和输出引用。全局任务状态仍由 Task Control 决定 |
| `task.execution.failed` | 某次尝试已执行完成，执行侧认为结果失败 | Worker Runtime | Task Control | `taskId` | Worker Runtime。内容包含 `taskId`、`attemptId`、失败类别和安全错误码 |

执行请求中的 Pipeline 版本在该次尝试期间固定。Payload 引用版本，不在执行中改读“最新定义”。Scheduler 的触发标识通过 `correlationId` 或输入引用进入 Task Control，不单独占用首期 Topic。

这四项是提议目录。仓库中还没有对应的 Schema、Topic 或运行代码。

## 10. 与其他架构文档的关系

| 文档 | 关系 |
|---|---|
| [总体架构 V1.0](01-overall-architecture.md) | 上位文档。Kafka 是消息骨干而不是事务库；本文落实这一约束，不改变控制面与执行面的分离 |
| [应用架构 V1.0](02-application-architecture.md) | 服务所有权、REST/Kafka 分工、Outbox/Inbox 原则和任务权威的来源。本文细化事件和 Topic，不改写服务边界 |
| [部署架构 V1.0](03-deployment-architecture.md) | 部署、保留、容量和 HA 的上位约束。本文不冻结分区数、副本数、保留天数或 RPO/RTO |
| [工程结构 V1.0](../development/01-engineering-structure.md) | `platform-contracts` 存放公开事件和 JSON Schema；服务内部实体不进入该模块 |
| [工程骨架初始化记录](../development/02-engineering-skeleton.md) | 历史实施记录。它描述当时尚未接入的基础设施，不用来否定此后已经进入仓库的代码 |
| [ADR-0001](../decisions/ADR-0001-http-client-selection.md) | 只决定同步 HTTP 客户端。本文不改变该决定，也不把 HTTP 客户端用于替代 Kafka |

应用架构把本文列为下位专项。本文可以细化通信方式；如果以后要改变 Task Control 的权威地位、服务数据所有权或“REST 同步、Kafka 异步”的分工，必须先有 ADR，再更新总体架构和应用架构。

## 11. 与现有权威文档的冲突和建议

下列条目只记录差异。本文不覆盖已经确认的决策。

| 编号 | 冲突 | 建议 |
|---|---|---|
| C1 | 应用架构的协作矩阵允许 Worker 用 REST 和 Kafka 提交执行结果。若两条通道都能改变任务状态，权威写入点会分裂 | 提议执行结果只走第 9 节的两个结果事件；REST 保留给租约、心跳、取消和查询。批准前不删除 REST 通道的既有设计 |
| C2 | 应用架构要求 Kafka 专项冻结 Topic。本文仍是提议，不能提前视为冻结 | 先评审并形成 ADR，再把已批准的目录回写应用架构 |
| C3 | 总体架构的数据流示意图把 Kafka 直接连到 Pipeline/Worker，没有画出 Task Control | 保持应用架构中的 Task Control 权威路径。以后修正示意图，不按示意图绕过 Task Control |
| C4 | 部署架构第 9 节和第 12 节仍写 MySQL、Kafka 的 Compose 尚未实现。当前 `deploy/compose/compose.infrastructure.yaml` 已包含 MySQL 8.0.46 和 Kafka 4.1.2；Redis 与 Doris 仍未进入 Compose | 以后用事实修正部署架构的现状描述。单节点 Broker 仍然不是生产 HA 方案 |
| C5 | 当前信封使用 `source`，应用架构要求事件带“来源”。来源可能指平台服务，也可能指外部业务系统 | 提议用 `producer` 表示平台服务，外部来源放入 Payload。批准前保留现有 Java 字段 |
| C6 | 工程骨架记录写 MySQL、Kafka 尚未进入 Compose | 该文件是当时的验收记录，不回溯改写。当前事实以代码和部署架构的后续修正为准 |

## 12. 后续实现任务

以下任务不属于本文交付：

1. 评审本文并决定是否形成第 13 节的 ADR。
2. 在批准后调整 `PlatformEventEnvelope`，并定义 JSON 序列化约定。
3. 为四个首期事件添加 JSON Schema 和兼容性检查。
4. 按批准的分区与保留参数创建 Topic 和死信 Topic，不使用 Broker 默认分区数代替 Topic 配置。
5. 为三个已声明 Kafka 依赖的服务配置 Broker 地址、手动提交、生产者确认和序列化，并接入 Outbox/Inbox。
6. 实现四个事件的生产者与消费者。消费者只把结果交给 Task Control 的状态机。
7. 把 `correlationId` 从 HTTP `X-Correlation-Id` 传递到信封和 Kafka Header。
8. 在追踪方案确定后接入 `traceparent` 与 `tracestate`。
9. 修正部署架构中已经过时的 Compose 现状描述。

## 13. 建议的 ADR

| 建议 ADR | 要决定的内容 |
|---|---|
| 平台事件信封与 Header 规则 | 是否批准目标字段、`source` 到 `producer` 的调整，以及 Header 与信封的一致性规则 |
| 首期不引入 Schema Registry | 是否确认 JSON Schema 由 Git 和 `platform-contracts` 管理 |
| 投递语义 | 是否确认至少一次、消费幂等、可重放，并明确拒绝跨 MySQL、Kafka、Doris 的端到端 Exactly Once |
| 首期 Topic 目录与结果通道 | 是否批准四个 Topic、Key、消费组，以及执行结果只通过 Kafka 回传 |

Task Control 状态机、租约和取消语义仍应单独形成设计，不放进上述 Kafka ADR。

## 14. 尚未确定的问题

- 四个 Topic 的生产分区数、副本数、最小同步副本、保留时长和死信保留时长。
- UUID v7 是否升级为唯一允许的 `eventId` 格式。
- 原始报文进入 Payload 的大小阈值，以及存储引用的具体地址形式。
- 进程内可重试次数、退避间隔，以及死信是否还需要单独的重试 Topic。
- 追踪实现选定之前，`traceparent` 的采样和跨异步边界规则。
- 执行结果在 ADR 批准前是否暂时保留 REST 提交通道。

## 15. 版本记录

| 版本 | 状态 | 说明 |
|---|---|---|
| V1.0 | 提议 / 未实现 | 建立统一信封、Header、命名、首期 Topic 目录、可靠性和 Schema 规则 |
