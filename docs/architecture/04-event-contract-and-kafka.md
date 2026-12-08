# 事件契约与 Kafka 消息规范 V1.0

> 文档类型：架构专项设计  
> 状态：第四轮修订草案 / 待复审 / 未批准 ADR / 未实现。本文记录推荐方案和待 ADR 批准项，不代表 Topic、Schema、表或运行能力已交付。
> 文档修订基线：`main` `99e68b00c6d5eb38509660fdf8e0c38f3cd0f019`；代码现状核验基线仍为 `0ec8749990650d338c6d3a53d6905ddf34a89340`
> 上位约束：[新工程总体架构设计 V1.0](01-overall-architecture.md)、[应用架构设计 V1.0](02-application-architecture.md)  
> 维护责任：架构主题。事件目录、Topic、信封字段、兼容规则或可靠性语义变化时更新本文。  
> 默认加载：否。仅在事件契约、Kafka 或跨服务异步协作任务中加载。

## 0. 文档准入与现状边界

本文长期保存平台内部事件的统一模型和 Kafka 使用规则。总体架构把 Topic、分区和消息契约留给专项设计。应用架构确定服务边界和可靠发布原则；Topic、分区、保留和死信参数仍待 ADR 批准后才可冻结。本文是该专项的提议稿。

本文只约束平台内部事件。它不定义外部来源的回调协议，不把任何单一来源平台的字段提升为全局信封，也不描述订单、支付、退款的业务状态机。

对照 `0ec8749990650d338c6d3a53d6905ddf34a89340` 的代码与 Compose，能力边界如下。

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
- 本次架构同步增加一组数据集发布逻辑事件提议：Platform Management 内 Registry 作为生产者，Task Control 与 Data Service 作为消费者，Worker Runtime 参与发布授权/失败协作。
- Gateway、Identity 首期不进入事件目录；Platform Management 和 Data Service 仅因数据集发布事件进入该扩展目录，不代表它们所有内部活动都改用 Kafka。所有新增事件仍需独立 Schema、Topic/Key、消费组支持矩阵和 ADR 审查。

非目标：

- 不把 Kafka 当作同步 RPC 或跨服务事务协调器。
- 不承诺 MySQL、Kafka、Doris 组合的端到端 Exactly Once。
- 不在本文件中创建 Topic、表、生产者或消费者。

已确认约束在本文中继续有效：Task Control 是任务全局状态的唯一权威；Worker 只执行并报告结果；服务之间不共享数据库表；凭证不得进入消息。这些条款来自总体架构和应用架构，不是本文新发明的运行能力。

## 2. 统一事件模型

事件正文是一个 JSON 对象，UTF-8 编码。信封字段承载传输和追溯语义，`payload` 承载该事件类型自己的业务事实。第四轮推荐采用**固定信封方案**：每个 Topic major 对应冻结的信封字段集合；消费者忽略该 major 明确允许的未知可选字段，但不得忽略缺失的必填字段或把未知 Topic major 当作已知版本解析。新增信封必填字段、删除字段、类型变化或既有语义变化必须升级 Topic major。该方案待事件契约 ADR 批准。

时间一律使用 UTC，序列化为带 `Z` 的 ISO-8601 字符串。标识字段使用字符串，不使用来源平台的私有主键类型作为信封类型。

| 字段 | 类型 | 必填 | 生成规则 | 语义 | 兼容性 |
|---|---|---|---|---|---|
| `eventId` | string | 是 | 生产者生成的 UUID 文本，小写。推荐 UUID v7，UUID v4 同样有效。重投、重放必须复用原值 | 事件身份。幂等主键 | 不可改变含义，不可复用给另一件事实 |
| `eventType` | string | 是 | 见第 4 节。由生产者按目录填写 | 事实名称，不是 Topic 名，也不是 Java 类名 | 已发布类型的含义不可更改；新事实使用新类型 |
| `schemaVersion` | integer | 是 | 该 `eventType` 的不可变 Payload Schema 版本，从 1 开始 | 只描述 `payload`，不描述信封结构 | 任何已发布 Payload 结构变化（包括新增可选字段）都创建新版本；旧版本文件不变 |
| `occurredAt` | string | 是 | 业务事实成立的时间，由生产者写入 | 业务发生时间。不是 Outbox 写入时间，也不是 Broker 追加时间 | 精度保持毫秒或更高；不得改成本地时区 |
| `createdAt` | string | 是 | 事件记录写入 Outbox 的时间，与对应业务事务同时提交 | 事件被创建并持久化的时间。不是 Kafka 实际发布时间 | 新增字段；见第 2.1 节 |
| `producer` | string | 是 | `spring.application.name`，与部署单元一致，如 `ingestion`、`task-control`、`worker-runtime` | 发布该事实的平台服务 | 稳定服务名。来源业务系统不是 producer |
| `subject` | string | 是 | `{entityType}/{entityId}`，必要时 `{entityType}/{entityId}/{childType}/{childId}` | 事件描述的主体 | 同一事件类型的主体格式保持稳定 |
| `correlationId` | string | 是 | 沿用 `CorrelationId`：`[A-Za-z0-9._:-]{1,128}`。入口已有 HTTP `X-Correlation-Id` 时原样传递，否则由入口服务生成 | 一条业务处理链的关联标识，可跨多次事件和 HTTP 调用 | 与现有 HTTP 关联标识是同一个值 |
| `causationId` | string | 否 | 直接导致本事件的 `eventId`。链路起点省略 | 直接因果，不是整条链路的关联 ID | 省略与 JSON `null` 等价；消费者都要接受 |
| `payload` | object | 是 | 由该事件类型的 JSON Schema 约束。不得为 `null`、数组或字符串 | 业务事实。不得放入内部实体或持久化对象 | 按第 7 节演进 |

三个时间彼此独立：

| 时间 | 记录位置 | 含义 |
|---|---|---|
| `occurredAt` | 信封 | 业务事实发生的时间 |
| `createdAt` | 信封 | 生产者创建事件，并把它持久化到 Outbox 的时间 |
| Broker 记录时间 | Kafka 记录元数据 | Broker 实际追加该记录的时间。以消费端读到的记录时间戳为准，不写入信封 |

`createdAt` 不表示消息已经到达 Kafka。发布器只有在收到 Broker 确认之后，才能把 Outbox 标为已发布；这个确认时间不进入信封。重投必须保留原来的 `occurredAt` 和 `createdAt`。

补充规则：

- 重投不产生新的 `eventId`、`occurredAt`、`createdAt` 或 `payload`。新的业务事实，包括同一次任务的新执行尝试，使用新的 `eventId`，并把前一事件写入 `causationId`。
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
| `producer` | `source` | 首个生产事件发布前完成迁移；不得在同一 Topic major 混用两种含义。迁移方案见第 2.1 节 |
| `createdAt`、`subject`、`causationId` | 不存在 | 目标模型需要这些字段。不增加 `publishedAt`，避免把 Outbox 创建时间当成 Kafka 发布时间。本次不修改 Java record |
| 外部来源系统 | 没有独立信封字段 | 继续放在 Ingestion Payload 或原始报文中，不占用 `source` |

推荐在首个生产事件发布前，将 `source` 统一迁移为 `producer`，并补齐 `createdAt`、`subject`、`causationId`；这属于信封首次启用前的一次性契约调整，不通过兼容别名长期双写。发布边界前不得向生产 Topic 写入旧形态消息。若迁移无法在首发前完成，必须先通过新 Topic major 隔离，不能让同一 Topic major 内的消费者猜测字段含义。本轮只修订文档，不修改 Java record。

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

`causationId`、`createdAt`、`occurredAt`、`producer`、`subject` 和 `payload` 不以 Header 重复保存。Broker 记录时间只存在于 Kafka 记录元数据，不复制到 Header 或信封。追踪后端尚未选型，也没有接入运行环境；在追踪启用前，缺少 `traceparent` 不构成拒绝消息的理由。启用之后，生产者从当前追踪上下文写入，消费者恢复到处理上下文，但不把追踪标识当作业务幂等键。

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

### 4.4 Schema 版本与 Topic 主版本

```text
schemaVersion = 某一 eventType 的不可变 Payload Schema 修订号
Topic major   = Kafka 传输契约、分区 Key 或顺序承诺的主版本
```

两者解决不同问题，不得混为一谈：

- `schemaVersion` 标识一份确定且不可变的 Payload Schema。任何已发布 Payload 结构变化，包括新增可选字段，都必须创建新的 `schemaVersion` 文件；已发布文件永不原地修改。
- Topic 主版本标识传输层兼容边界。只改变 Payload Schema、且消费者能够在同一 Topic 中按 `schemaVersion` 分支处理时，不必升级 Topic 主版本。
- 分区 Key、分区路由语义、顺序承诺或消息传输语义发生不兼容变化时，必须升级 Topic 主版本。
- 若消费者无法在同一 Topic 中安全并存处理新旧 Payload 版本，则必须采用新 Topic 主版本，而不是让消费者猜测。

| 变更 | Schema 处理 | Topic 处理 |
|---|---|---|
| 增加可选字段 | 新建 `schemaVersion + 1`，旧文件不变 | 通常不变 |
| 增加必填字段 | 新建 `schemaVersion + 1`，旧文件不变 | 消费者能显式兼容双版本时可不变；否则升级主版本 |
| 删除字段、重命名、改变类型或既有字段含义 | 新建 `schemaVersion + 1`，旧文件不变 | 消费者能显式兼容双版本时可不变；否则升级主版本 |
| 改变 Key、分区策略或顺序承诺 | Schema 按需变化 | 必须升级主版本 |
| 信封新增可选字段 | 同一 Topic major 的固定信封允许增加可忽略 optional 字段；仍须记录字段定义 | 不变 |
| 信封新增必填字段、删除字段、改变类型或既有语义 | 不适用旧 major | 必须升级 Topic major |
| 信封字段迁移（如 `source` → `producer`） | 首个生产事件前完成；不得在同一 major 混用 | 若首发前不能统一完成，使用新 Topic major 隔离 |

发布顺序采用 expand/contract：

1. 先发布消费者版本：同时携带新旧 Schema，显式支持迁移窗口内的所有版本，并实现相应分支；新增可选字段必须被旧业务逻辑安全忽略。
2. 确认 Consumer Group Registry 中所有仍有效的消费组（包括离线但仍有历史重放权的组）均已声明并部署支持新 `schemaVersion`，同时核对 Broker 运行时状态；未知组或登记与运行态不一致时失败关闭。
3. 再发布生产者版本，开始发送新 `schemaVersion`。
4. 旧版本消息排空且回放窗口结束后，才可在后续消费者版本中移除旧版本支持。旧 Schema 文件仍永久保留。

如果有任一仍有效的登记消费组尚不支持目标版本，或 Broker 存在未登记运行组，生产者不得开始发送该版本。消费者收到自己未声明支持的 `schemaVersion` 时，不得猜测或按旧 Schema 强行解析；应暂停该分区、告警并等待消费者升级或回滚生产者，不提交 Offset，也不将其误判为业务毒消息。已知版本但内容不符合 Schema 的消息，才按格式错误进入死信流程。

## 4.5 Consumer Group Registry 与生命周期

第四轮推荐建立**受版本控制的 Consumer Group Registry**，作为 Schema/事件发布门禁的声明性事实源；它不是 Kafka Broker 的替代品。登记文件纳入 Git，发布流水线同时读取登记数据并查询 Broker 运行态。首期不预设独立微服务或数据库；登记存储与审批工作流由后续工程设计确定。

每个消费组至少登记：

- `consumerGroupId`、所属服务/部署单元、Topic、消费目的、责任团队/责任人；
- 部署版本、支持的 `eventType + schemaVersion` 集合、支持的 Topic major；
- 生命周期状态、登记时间、最近一次兼容性确认时间；
- 历史 Offset/可重放范围、Topic retention 与人工重放窗口；
- 退役审批编号、审批人、时间、证据，以及 Offset 清理/迁移记录（如适用）。

生命周期采用以下状态语义：

| 状态 | 含义 | 门禁 |
|---|---|---|
| `REGISTERED` | 已登记，尚未确认投入运行 | 纳入目标版本支持声明检查 |
| `ACTIVE` | Broker 检测到运行成员且登记有效 | 纳入 |
| `INACTIVE` | 暂无运行成员，但仍保留历史 Offset 或重放权 | 继续纳入 |
| `DRAINING` | 正在停止消费、排空或关闭重放窗口 | 继续纳入，直到退役条件全部满足 |
| `RETIRED` | 已完成显式退役审批且不再具有消费/重放权 | 从未来发布门禁移除，保留审计历史 |

门禁规则：

1. 新事件或新 Payload Schema 启用前，所有非 `RETIRED` 消费组必须声明支持目标版本；运行中但未登记的组阻断发布并告警。
2. `INACTIVE`、`DRAINING` 组只要仍处于 Topic retention 范围、允许人工重放窗口或保留有效历史 Offset，就继续纳入门禁。
3. 只有责任人发起、授权人审批，且确认不再消费、历史重放窗口关闭，并已按批准流程清理/迁移 Offset（若存在）后，才能转为 `RETIRED`。
4. 不能仅凭 Broker 当前无活跃成员、查询不到组或组暂时离线自动退役。
5. 登记数据与 Broker 运行态不一致、Broker 查询失败或发现未知组时，发布门禁失败关闭；不得把“无法确认”解释为“没有消费者”。
6. Topic retention、人工重放窗口和消费组退役窗口必须在 Topic 上线前共同确定。任一窗口仍开放，相关消费组就不能退役。

以上是第四轮推荐治理方案，登记格式、审批系统和自动化实现留待 ADR/工程设计批准；本轮不创建登记文件或运行代码。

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

生产者在自己的数据库事务中同时提交业务状态和待发布事件。`createdAt` 取该事务写入 Outbox 的时间。事务提交后，发布器才向 Kafka 发送。收到 Broker 确认后，才能把 Outbox 记录标为已发布。Broker 确认时间不是 `createdAt`。

发布器崩溃或确认丢失时允许再次发送同一 `eventId`，并保留原来的 `createdAt`。禁止只把事件放在内存或请求线程里，待数据库提交后再发送。Outbox 表结构不在本文定义。

Task Control 改变任务全局状态时，状态更新和因此产生的 Outbox 事件属于同一个本地事务。事务提交前，任务状态不得对外呈现为已变更。Worker 的本地执行记录和结果事件也在 Worker 自己的事务中一起提交。Worker 的事务不写入 Task Control 的任务状态。

### 6.2 Inbox 与 Offset

消费者关闭自动提交。处理顺序是：

1. 校验信封、Header 一致性和 Payload Schema。
2. 在本服务自己的事务中记录 `eventId`，并完成该事实对应的本地写入。
3. 事务提交成功后，再提交该记录的 Offset。

`eventId` 已存在时，本次投递视为已经处理，提交 Offset 并返回，不重复产生业务结果。Offset 提交失败会导致再投递，Inbox 必须吸收这次重复。

消费者不得在本地事务提交前提交 Offset。需要进入死信的消息，在死信发布获得 Broker 确认之前，也不得提交原 Offset。

### 6.3 重试、死信和分区阻塞

本节区分三个完全独立的计数域：**消费处理重试、DLT 转发重试、任务执行重试**。三者由不同责任方管理，不共享计数器、状态存储、退避状态或恢复流程。

#### 消费处理重试（普通 Retry Ledger）

推荐普通消费处理最多自动尝试 **5 次（包含首次处理）**。每次失败后才消耗一次已执行尝试；下一次允许时间采用有上限的指数退避：

`delay = min(30s, 1s × 2^(failedAttemptCount - 1))`

该数值是第四轮推荐参数，仍待 ADR 批准。退避算法、最大次数、上限和参数版本必须作为可审计策略版本保存，不得只写在进程配置或内存计数器中。

每个消费者在**自己的服务数据库**中维护持久化 Retry Ledger，不跨服务共享表。至少保存：

- 完整原始 Kafka 记录身份（见下文 DLT 身份定义）、`eventId`；
- 状态：`PENDING`、`RETRY_WAIT`、`PROCESSING`、`SUCCEEDED`、`DLT_PENDING`、`DLT_CONFIRMED`、`MANUAL_HOLD`；
- 已消耗处理尝试次数、`nextAttemptAt`、首次/最近失败时间；
- 错误分类、稳定错误码、策略版本；
- 领取者/租约标识、租约到期时间、最后更新时间及必要审计字段。

领取与推进必须通过数据库条件更新、行锁或等价机制实现互斥/租约。分区重平衡或进程重启后，接管者从持久化状态恢复；不得把次数归零，也不得允许旧租约持有者继续推进。Ledger 的物理表结构、索引和租约时长留待实现设计，不在本文件虚构。

处理顺序和 Offset 规则：

1. 每条 Kafka 原始记录先按完整物理身份登记；同一物理记录重投命中同一 Ledger 项。
2. 只有获得该记录的有效处理租约后才能处理；同一记录不得被两个实例同时推进。
3. 本地业务事务成功且 Inbox/结果已持久化后，将 Ledger 标记为 `SUCCEEDED`；随后才允许推进该分区 Offset。
4. 可重试失败时持久化次数、错误和 `nextAttemptAt`，暂停该分区并等待；同分区后续记录不得越过未完成记录。不得依赖内存 sleep/timer 作为唯一恢复依据。
5. 达到最大处理尝试仍失败时，将状态持久化为 `DLT_PENDING`，进入独立 DLT 转发流程；在 DLT Broker 确认和台账确认完成前不得提交源 Offset。
6. 成功、DLT 确认或人工处置完成前，不得提交 Offset 越过该记录。其他分区可继续处理。

#### Kafka 原始记录身份与 DLT 身份

DLT 及普通 Retry Ledger 的原始记录身份必须包含：

`kafkaClusterId + topicId/topicGenerationId + topicName + partition + offset + eventId`

其中：

- `kafkaClusterId` 是 Kafka 集群稳定 ID；
- `topicId` 是 Broker 提供且在 Topic 删除重建后不同的 Topic ID；若目标 Kafka 客户端/API 无法稳定取得 Topic ID，则必须使用受控、不可复用的 `topicGenerationId`；
- `topicName` 仅用于可读性和运维定位，不能单独承担唯一性；
- `partition`、`offset` 标识该 Topic generation 内的物理记录；
- `eventId` 用于与事件信封关联，不替代物理记录身份。

`dltRecordId` 必须由以上完整身份采用确定性算法生成。相同物理记录重投、重试时保持不变；Topic 删除重建后，即使名称、分区和 Offset 重用，也必须得到不同身份。具体哈希算法和规范化编码由 ADR/实现设计确定。

如果无法取得 Topic ID，Topic 创建/删除/重建必须经过受控登记，分配新的 generation ID，并记录集群 ID、Topic 名称、generation、操作人、审批、时间和结果。没有可验证 Topic ID 或 generation ID 时，消费者必须失败关闭，不得退回 `topic + partition + offset + eventId` 旧算法。

DLT Payload 与持久化失败台账必须保留完整来源身份、原 Key、原信封、原 Header、失败分类、稳定错误码和首次失败时间。不得写入凭证、原始密钥或无界堆栈。

#### DLT 转发重试

DLT 转发是独立于普通消费处理的第二个计数域。推荐最多自动尝试 5 次，具体退避参数待 ADR 批准；其计数只表示同一原始记录向 DLT Broker 转发的尝试次数，不重新执行业务处理，也不增加 Worker attempt。

至少一次转发流程：

1. 先持久化原始记录身份及 DLT 转发状态。
2. 发布携带稳定 `dltRecordId` 和完整来源身份的 DLT 记录。
3. 收到 Broker 确认后，将 DLT 台账标记为已确认并持久化。
4. 只有台账确认状态持久化成功后，才提交原 Topic Offset。
5. Broker 已接收但确认丢失时，重试可能产生物理重复；重复记录必须携带相同 `dltRecordId`。
6. DLT 确认成功但源 Offset 提交失败时，重新消费后查询台账，确认逻辑死信已转发，再提交 Offset；不得创建新的逻辑身份。

DLT 消费者必须以 `dltRecordId` 建立 Inbox 幂等约束。物理上可能出现多条相同 ID 的 DLT 记录，但只能产生一次逻辑处置副作用。

DLT 自动转发次数耗尽后进入 `MANUAL_HOLD`：不提交源 Offset、不删除台账、不丢弃原记录；暂停该记录所在分区并告警。人工修复后由受控操作恢复转发。人工处置记录操作者、时间、原因、证据和结果；不得通过手动提交 Offset 绕过未确认记录。

#### 任务执行重试

任务执行重试只由 Task Control 管理，计数对象是 `taskId` 下的执行 `attempt`。每次创建新 attempt，必须分配新的 `attemptId` 和更大的 `fencingToken`。任务执行重试不增加消费处理次数或 DLT 转发次数；普通消费重试和 DLT 转发也不创建新的 Worker attempt。

| 重试域 | 责任方 | 计数对象 | 终止条件 | 独立性约束 |
|---|---|---|---|---|
| 消费处理重试 | 当前事件消费者 | Kafka 原始物理记录身份 | 处理成功或转入 DLT | 不创建新业务事件，不增加 Worker attempt |
| DLT 转发重试 | 当前事件消费者的 DLT 转发器 | 同一原始物理记录的 DLT 转发 | Broker 确认或转人工处置 | 不重新执行业务处理 |
| 任务执行重试 | Task Control | `taskId` 下的 attempt | 状态机成功、终结或取消 | 新 attempt 使用新 attemptId 和更大 fencingToken |

#### 分区阻塞与顺序

- 同一分区按记录顺序处理；当前记录未完成处理或未完成 DLT 确认前，后续记录不得被确认、跳过或使 Offset 越过。
- 等待重试、DLT Broker 确认或人工处置时，阻塞范围限于该记录所在分区；其他分区可继续工作。
- 分区重平衡后，新消费者必须先恢复 Ledger 与租约状态，再继续处理；不得以新消费者身份重新开始计数。
- 首期不另建重试 Topic；持久化 Retry Ledger 是普通重试恢复依据。

### 6.4 重放、审计与顺序边界

重放保持原 `eventId`、`occurredAt`、`createdAt` 和 `payload`。纠正后的新事实使用新的 `eventId` 和新的 `causationId`，不能覆盖旧事实。

人工重放必须先留下审计记录，再重新发布。审计记录至少包含操作者、操作时间、原因、`eventId`、来源 Topic 和来源 Offset。审计记录不属于事件 Payload，也不能代替幂等判断。

重放后的消息仍以 `eventId` 进入 Inbox。已经成功应用的事件再次重放时不产生第二次业务结果。执行结果的重放仍须经过第 6.5 节的校验，不能因为是人工重放就绕过重复、迟到或旧 attempt 规则。

顺序只存在于同一 Topic、同一 Key 的连续成功消费。以下情况都没有全局顺序：

- 不同 Key。
- 不同 Topic，包括请求、成功、失败和死信。
- 消费者并行处理不同分区。
- 死信之后的人工重放。

Worker 不能根据消息到达顺序宣布任务的全局状态。只有 Task Control 能根据已接受的事实推进任务状态。

### 6.5 执行结果与任务状态

Worker 只通过 `task.execution.succeeded` 或 `task.execution.failed` 报告一次尝试的执行结果。领取、续租、心跳、取消和查询走 REST。REST 不提交执行结果，也不修改任务全局状态。

每次执行权由 Task Control 授予，并在执行请求和执行结果中携带：

- `taskId`：任务标识。
- `attemptId`：本次执行尝试标识。
- `fencingToken`：Task Control 为该 task 单调递增分配的执行权令牌。每次授予新 attempt 或撤销旧执行权时递增；同一 task 的令牌不得复用、回退或由 Worker 生成。
- `leaseExpiresAt` 仅用于诊断和执行端主动停止工作的参考，不作为 Task Control 接受结果的唯一依据。

Task Control 是执行权和任务状态的唯一权威。租约时间使用 Task Control 所在数据库/服务端的权威时钟计算；Worker 本地时钟只用于日志和诊断，不作为授权依据。

**数据写入边界：** `fencingToken` 能阻止旧 attempt 的结果事件推进任务全局状态，但它不会自动撤销 Worker 已经对 Doris 或其他外部系统产生的写入。Worker 的输出必须先按 `taskId + attemptId` 隔离为不可变/暂存结果；在 Task Control 接受该 attempt 结果之前，不得覆盖对外可见的最终数据集。若某个写入目标必须原位更新，则写入端也必须校验并拒绝旧 `fencingToken`。具体 Doris 暂存、发布和回滚协议由数据写入专项定义。

#### 执行权与重新分发规则

1. Task Control 在自己的事务中授予 attempt，写入当前 `attemptId`、新的 `fencingToken`、租约截止时间及执行请求 Outbox 事件。
2. Worker 只能使用执行请求中收到的 `attemptId` 和 `fencingToken` 工作，并在结果事件中原样回传。Worker 不得自行续造或递增令牌。
3. 租约到期表示 Task Control 可以启动回收/重新分发，不代表 Worker 提交的本地时间戳自动使结果有效或无效。
4. Task Control 回收过期执行权时，必须在一个本地事务中锁定任务、确认租约已到期、撤销旧令牌、递增 fencing token、创建新 attempt 并写入新执行请求 Outbox。新执行权生效后，旧令牌永久失效。
5. 若旧结果先于回收事务被 Task Control 接受，则任务状态按状态机推进，回收事务必须重新检查状态并不得再分发；若回收事务先完成，旧结果因令牌已失效而被拒绝。
6. 结果事件的 `occurredAt`、`createdAt` 和 Kafka Broker 时间都不能替代 fencing token，也不能单独证明 Worker 在租约到期前完成工作。

#### Task Control 结果校验

Task Control 收到结果事件后，在单个本地事务中锁定任务和当前执行权记录，按以下顺序校验：

| 顺序 | 校验 | 不满足时 |
|---|---|---|
| 1 | `eventId` 是否已经处理 | 已处理则按重复投递提交 Offset，不再次改变状态 |
| 2 | 消息 Key、`subject` 和 Payload 中的 `taskId` 是否一致且任务存在 | 格式/身份错误，写入拒绝记录并转入 DLT |
| 3 | `attemptId` 是否属于该 `taskId` | 身份错误，写入拒绝记录并转入 DLT |
| 4 | `attemptId` 与 `fencingToken` 是否同时等于 Task Control 当前授予的执行尝试和令牌，且令牌未被撤销 | 旧 attempt/旧令牌，持久化拒绝记录，不改变全局状态，然后提交 Offset |
| 5 | 当前任务状态是否仍接受该 attempt 的结果 | 不接受则持久化迟到/冲突记录，不改变全局状态，然后提交 Offset |

通过全部校验后：

- 成功结果由 Task Control 按自己的状态机接受，并在同一事务中写入状态变化和后续 Outbox 事件。
- 失败结果同样只由 Task Control 决定重试、新 attempt 或终结。失败事件本身不直接写成全局状态。
- 同一 `attemptId + fencingToken` 已有被接受的结果时，后来的另一 `eventId` 是重复结果。结论一致则不再迁移；结论冲突则只记录冲突，不覆盖第一次已接受的结果。
- 任务行锁/版本检查必须使“接受结果”和“撤销令牌并重新分发”串行化，不能让两个事务同时获胜。
- 消费延迟不改变执行权判断：如果该 token 仍是 Task Control 当前未撤销的令牌，且状态机仍接受该结果，即使租约时间已过但尚未完成撤销，也可以接受；一旦撤销/新令牌事务先提交，旧结果必须拒绝。
- Worker 与 Task Control 时钟偏差不影响授权结论，因为授权依据是 Task Control 持久化的当前令牌和状态，不是 Worker 上报时间。

拒绝记录、冲突记录和 Inbox 写入处于同一事务，保证再投递不会重复产生副作用。任务状态机的具体状态名、租约时长、续租频率和取消流程仍由 Task Control 专项定义；本文只固定执行权令牌、并发裁决和结果进入状态机之前的边界。

## 7. Schema 兼容

首期 Schema 使用 JSON Schema，由 Git 管理，放在 `platform-contracts`。不引入 Schema Registry，也不把 Schema 放进某个服务的私有源码。

### 7.1 不可变版本规则

- 每个 `eventType + schemaVersion` 唯一对应一份确定的 Payload Schema。该版本一旦进入已发布/可生产消费状态，文件内容永久不可变；修正描述性文字以外的任何约束都必须创建新版本。
- 任何 Payload 结构变化都创建新的 `schemaVersion`，包括新增可选字段。这样消费者始终按消息声明的版本选择精确 Schema，不会出现“旧 Schema 禁止新字段、但又要求旧消费者忽略新字段”的矛盾。
- `schemaVersion` 只描述 Payload，不描述信封。信封的兼容演进另按第 2、4 节和 ADR 管理。
- 每个版本的 Schema 对该版本自身的对象结构采用明确约束；建议设置 `additionalProperties: false`。生产者必须严格通过自己声明版本的 Schema 校验后才能发布。
- 消费者先按消息中的 `schemaVersion` 选择该版本 Schema 并校验完整 Payload，再由业务处理器读取自己理解的字段。消费者业务代码必须忽略该版本 Schema 中它不使用的可选字段，但不得跳过 Schema 校验或把未知版本按旧版本解析。
- 未声明支持的 `schemaVersion` 属于部署/契约协商失败：暂停分区、告警、不提交 Offset，等待消费者升级或生产者回滚；不得静默丢弃，也不得直接当成坏消息进入 DLT。

### 7.2 兼容发布流程

生产者发布新 Schema 版本前，必须先完成消费者扩展，再切换生产者：

1. 将新 Schema 文件、样例和消费者兼容代码合并发布；消费者同时支持迁移窗口内的旧、新版本。
2. 对每个消费组核对其部署版本和支持版本清单。该清单作为受版本控制的契约登记；发布门禁还必须核对运行环境中的活跃消费组，不能只检查静态文件。所有活跃消费组都支持目标版本后，才允许生产者发送该版本。
3. 生产者切换到新版本；在迁移窗口内，消费者继续支持旧版本。
4. 旧版本消息和允许重放的历史记录排空后，后续消费者版本才可以移除旧版本处理代码。Schema 文件仍保留，不删除、不覆写。

若某个消费者不能同时支持两个 Payload 版本，必须先建立新 Topic 主版本并完成独立迁移，不允许在旧 Topic 上强行切换。

### 7.3 版本示例

**示例 A：新增可选字段**

- v1：`payload` 包含必填的 `taskId` 和 `attemptId`。
- v2：保留所有 v1 字段，新增可选的 `workerPool`，不改变旧字段含义。
- 创建 `v2.schema.json`；`v1.schema.json` 保持原样。
- 消费者先升级为同时校验 v1/v2，并在没有 `workerPool` 时沿用原行为；不认识或不使用 `workerPool` 的业务逻辑忽略它。
- 全部活跃消费者就绪后，生产者才开始声明 `schemaVersion=2`。旧 v1 消息仍按 v1 Schema 校验。
- 该变化通常不改变 Topic 主版本。

**示例 B：字段类型变化或新增必填字段**

- v1：`amount` 为字符串，且 `currency` 可选。
- v2：若要把 `amount` 改为数值，或把 `currency` 改为必填，创建新的 v2 Schema；不得修改 v1 文件。
- 消费者先发布能按 v1/v2 分支处理的版本，并验证两套样例和集成测试。
- 所有活跃消费者就绪后，生产者才切换到 v2。
- 若业务语义变化导致旧、新版本无法在同一消费者/Topic 中安全并存，则新建 Topic 主版本，按独立迁移窗口切换。

### 7.4 自动化契约检查

第一份 Schema 进入仓库时，下列检查成为构建门槛。当前仓库没有 Schema 文件，因此该检查尚未启用：

1. 每个 Schema 文件必须有对应合法样例；合法样例通过对应版本，缺少必填字段、类型错误和违反约束的样例失败。
2. 每个版本的样例只能按其声明的 `schemaVersion` 校验；不得拿最新 Schema 校验历史消息。
3. 已发布 Schema 文件与其发布基线做内容哈希比较；任何内容变化都失败，新增版本文件除外。
4. 新增版本必须有明确的兼容性变更说明、迁移样例和消费者支持矩阵。
5. 新增可选字段的兼容测试必须证明旧业务处理器对该字段缺失和存在两种情况行为一致，且消费者升级后能校验 v1/v2。
6. 不兼容变更必须增加新版本文件；消费者未实现对应版本处理分支时，契约检查失败。
7. Topic 主版本变更必须有 Key、顺序或消费者并存能力的理由和迁移计划；不得仅因 Payload 可选字段变化而机械升级 Topic。
8. 所有活跃消费组的支持版本登记必须覆盖生产者准备发布的版本；未覆盖时阻断生产者发布流水线。

## 8. 安全和数据保护

消息体、Header、Key 和死信都不得携带明文密码、令牌、私钥、Cookie 或数据库连接串。资源只引用资源标识和不可变版本。Worker 需要连接信息时，按应用架构通过受控接口取得短期凭证或凭证引用，不从事件中读取长期密钥。

原始报文由 Ingestion 按自己的数据所有权留存。接入事件 Payload 携带接入记录标识、幂等键、来源系统代码、来源事件标识、内容摘要和存储引用。来源系统代码是配置数据，不是事件类型的一部分。原始报文中的来源专用字段留在原始存储或该来源自己的后续 Payload 中，不进入平台信封。

单条消息还要遵守 Broker 的消息大小限制。可能超过限制或包含敏感原文的内容使用存储引用，不把原文直接塞进事件。

日志可以记录 `eventId`、`eventType`、`schemaVersion`、`correlationId`、`subject` 和内容摘要。日志不整段打印 Payload、原始报文、Header 中的凭证或异常里的连接参数。追踪标识只按追踪系统的规则记录。

## 9. 首期事件目录

| eventType | 含义 | 生产者 | 消费者 | Key | Payload 责任方 |
|---|---|---|---|---|---|
| `ingestion.record.accepted` | 一条外部输入已被接收、完成幂等登记并可追溯 | Ingestion | Task Control | `ingestionRecordId` | Ingestion。内容是接入标识、来源代码、摘要和存储引用 |
| `task.execution.requested` | Task Control 已决定分发一次执行尝试 | Task Control | Worker Runtime | `taskId` | Task Control。内容至少包含 `taskId`、`attemptId`、单调递增的 `fencingToken`、任务类型、输入引用、Pipeline 标识和不可变版本、资源引用 |
| `task.execution.succeeded` | 某次尝试已执行完成，执行侧认为结果成功 | Worker Runtime | Task Control | `taskId` | Worker Runtime。内容包含 `taskId`、`attemptId`、原样回传的 `fencingToken` 和输出引用。全局任务状态仍由 Task Control 决定 |
| `task.execution.failed` | 某次尝试已执行完成，执行侧认为结果失败 | Worker Runtime | Task Control | `taskId` | Worker Runtime。内容包含 `taskId`、`attemptId`、原样回传的 `fencingToken`、失败类别和安全错误码 |

执行请求中的 Pipeline 版本在该次尝试期间固定。Payload 引用版本，不在执行中改读“最新定义”。Scheduler 的触发标识通过 `correlationId` 或输入引用进入 Task Control，不单独占用首期 Topic。

这四项是提议目录。仓库中还没有对应的 Schema、Topic 或运行代码。

### 9.1 数据集发布事件扩展提议（第四轮契约草案）

本节把三类逻辑事实收敛为可审查的候选契约。以下 eventType、Topic、Key 和字段清单均为**推荐草案，待 ADR 批准**；不代表 Schema 文件、Topic 或代码已创建。Topic major 与 Payload `schemaVersion` 独立管理。

| 逻辑事实 | 候选 eventType | 候选 Topic | 生产者 → 消费者 | Key |
|---|---|---|---|---|
| Output publication requested | `task.output-publication.requested` | `dp.task.output-publication-requested.v1` | Task Control → Worker Runtime Output Publisher | `taskId` |
| Output publication failed | `task.output-publication.failed` | `dp.task.output-publication-failed.v1` | Worker Runtime Output Publisher → Task Control | `taskId` |
| Dataset version activated | `dataset.version.activated` | `dp.dataset.version-activated.v1` | Platform Management 内 Registry → Task Control、Data Service | `datasetId` |

#### 9.1.1 Output publication requested

- **事实含义：** Task Control 已在自己的本地事务中接受执行结果、持久化 publication 意图，并创建一次性发布授权；该事件不是“Worker 可以任意发布”的通用命令。
- **信封：** `subject=task/{taskId}`；Kafka Key 必须等于 Payload 的 `taskId`。
- **Payload 最低字段：** `publicationId`、`taskId`、`attemptId`、`fencingToken`、授权范围/授权版本、输出 Manifest 不可变引用、目标 `datasetId`、预期 `datasetVersion`（CAS 基线）、写入模式/物化约束版本。
- **幂等：** `publicationId` 是发布流程稳定业务身份。相同 publicationId 的重复事件必须复用同一授权和相同不可变输入，不得创建第二个 publication 或扩大授权范围；同一 publicationId 对应不同 Manifest/attempt/token 属于契约冲突，失败关闭并告警。
- **唯一入口推荐：** Output Publisher 只通过该 Kafka 事件接收发布请求。禁止同时开放可触发同一发布流程的 REST 入口；REST 可用于查询状态/诊断，但不能重复触发物化。该唯一入口选择待 ADR 批准。

#### 9.1.2 Output publication failed

- **事实含义：** Output Publisher 已确定本次授权发布在 Registry 尚未进入 `COMMITTED` 前失败，且已将失败事实持久化到 Worker Runtime Outbox。
- **信封：** `subject=task/{taskId}`；Key 必须等于 Payload 的 `taskId`。
- **Payload 最低字段：** `publicationId`、`taskId`、`attemptId`、`fencingToken`、稳定失败分类、稳定错误码、是否建议 Task Control 重新评估/重试、失败发生时间及必要的安全诊断引用。
- **禁止语义：** 网络超时、响应丢失、Registry 查询暂时不可用或状态未知，不是确定失败。遇到不确定结果必须先调用 Registry status query 按 publicationId 查询；只有确认未 COMMITTED 且符合确定失败条件时才可发布 failed 事实。
- 若 Registry 已为 `COMMITTED`，不得发布 failed 事件；若已 `REVOKED`，应按撤销结果收敛，不伪装成物化失败。

#### 9.1.3 Dataset version activated

- **事实含义：** Registry 已在单个本地事务中提交活动版本指针和 publication 的 `COMMITTED` 状态。这是唯一权威激活事实。
- **信封：** `subject=dataset/{datasetId}`；Kafka Key 必须等于 Payload 的 `datasetId`。
- **Payload 最低字段：** `datasetId`、单调递增的 `datasetVersion`、`publicationId`、被激活的不可变版本引用/Manifest 摘要、对应 CAS/前序版本信息及必要的契约版本标识。
- `eventId` 由信封提供，必须与 Outbox 记录稳定关联；重投复用原 eventId。
- 只能由 Registry 在活动指针事务提交后经 Outbox 发布。Task Control、Worker Runtime、Data Service 均不得自行生成、推断或替代该事实。

#### 9.1.4 消费与投影规则

1. 每个 Topic 使用独立消费组；首期候选组分别为 `worker-runtime.output-publication-requested`、`task-control.output-publication-failed`、`task-control.dataset-version-activated`、`data-service.dataset-version-activated`。每组均须登记到第 4.5 节 Consumer Group Registry。
2. Task Control 与 Data Service 消费 activated 事件时，在各自本地事务中完成 Inbox 去重和状态/投影更新，成功后再提交 Offset。
3. Data Service 以 datasetId 分区；只允许 `datasetVersion` 单调前进。旧版本忽略；相同版本、相同 publicationId 视为重复；相同版本不同 publicationId 是一致性故障，告警并停止该 dataset 投影推进。
4. Task Control 以 publicationId 收敛任务状态；Worker 的物化成功、HTTP 响应或本地状态不能替代 Registry 激活事实。
5. requested 重复投递由 publicationId 幂等；failed 仅表达确定失败；activated 仅表达 Registry 已提交。三类事实不得互相替代。
6. 每个 Topic 的分区数、副本数、保留期、DLT 保留期和 Schema 版本仍需容量/恢复分析后由 ADR 确定；不得把开发 Broker 默认值当作生产参数。
7. Topic/Schema 发布门禁必须检查所有有效登记组，包括离线但仍有历史重放权的组；运行中未登记组或登记与 Broker 状态不一致时失败关闭。
8. Registry prepare/revoke/activate/status query 仍按 publicationId 幂等；状态未知先查询。REVOKED 墓碑、COMMITTED 互斥终态和 D1–D8 规则保持不变。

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
| C1 | 应用架构原先把 Worker 到 Task Control 写成 REST 与 Kafka 都能提交执行结果 | 已在应用架构中澄清：执行结果只通过 Kafka 报告，REST 只保留控制操作。Topic 名称、校验细则和重试参数仍以本文提议为准，待 ADR 批准 |
| C2 | 应用架构要求 Kafka 专项冻结 Topic。本文仍是提议，不能提前视为冻结 | 先评审并形成 ADR，再把已批准的目录回写应用架构 |
| C3 | 总体架构的数据流示意图把 Kafka 直接连到 Pipeline/Worker，没有画出 Task Control | 保持应用架构中的 Task Control 权威路径。以后修正示意图，不按示意图绕过 Task Control |
| C4 | 部署架构第 9 节和第 12 节仍写 MySQL、Kafka 的 Compose 尚未实现。当前 `deploy/compose/compose.infrastructure.yaml` 已包含 MySQL 8.0.46 和 Kafka 4.1.2；Redis 与 Doris 仍未进入 Compose | 以后用事实修正部署架构的现状描述。单节点 Broker 仍然不是生产 HA 方案 |
| C5 | 当前信封使用 `source`，应用架构要求事件带“来源”。来源可能指平台服务，也可能指外部业务系统 | 第四轮推荐首个生产事件发布前统一迁移为 `producer`，外部来源放入 Payload；不得在同一 Topic major 混用 |
| C6 | 工程骨架记录写 MySQL、Kafka 尚未进入 Compose | 该文件是当时的验收记录，不回溯改写。当前事实以代码和部署架构的后续修正为准 |

## 12. 后续实现任务

以下任务不属于本文交付：

1. 评审本文第四轮推荐方案，批准固定信封策略、Retry Ledger、DLT 物理身份、Consumer Group Registry 生命周期及发布事件契约，再形成正式 ADR。
2. 在批准后调整 `PlatformEventEnvelope`：使用 `createdAt` 表示 Outbox 持久化时间，不增加表示 Broker 发布时间的信封字段。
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
| 平台事件信封与 Header 规则 | 是否批准目标字段、`createdAt` 与 Broker 记录时间的区分、`source` 到 `producer` 的调整，以及 Header 与信封的一致性规则 |
| 首期不引入 Schema Registry | 是否确认 JSON Schema 由 Git 和 `platform-contracts` 管理 |
| 投递语义 | 是否确认至少一次、消费幂等、可重放，并明确拒绝跨 MySQL、Kafka、Doris 的端到端 Exactly Once |
| 首期 Topic 目录与结果通道 | 是否批准四个 Topic、Key、消费组，以及执行结果只通过 Kafka 回传 |

Task Control 状态机、租约和取消语义仍应单独形成设计，不放进上述 Kafka ADR。

## 14. 尚未确定的问题

- 四个 Topic 的生产分区数、副本数、最小同步副本、保留时长和死信保留时长。
- UUID v7 是否升级为唯一允许的 `eventId` 格式。
- 原始报文进入 Payload 的大小阈值，以及存储引用的具体地址形式。
- 追踪实现选定之前，`traceparent` 的采样和跨异步边界规则。
- Task Control 状态名、租约时长和取消迁移。本文只规定结果进入状态机前的校验和事务边界。

## 15. 版本记录

| 版本 | 状态 | 说明 |
|---|---|---|
| V1.0 | 提议 / 未实现 | 建立统一信封、Header、命名、首期 Topic 目录、可靠性和 Schema 规则 |
| V1.0 评审修订 1 | 提议 / 未实现 | 区分 `createdAt` 与 Broker 记录时间；补充基础重试、死信确认和执行结果校验 |
| V1.0 评审修订 2 | 提议 / 未实现，待第三轮评审 | 固定 Schema 不可变版本与 expand/contract 发布；增加 fencing token 执行权；补齐 DLT 持久化转发台账、重复识别、重试耗尽和人工处置规则 |
| V1.0 评审修订 3 | 提议 / 未实现，待事件契约 ADR | 增加数据集发布逻辑事件、Registry Outbox、Task Control/Data Service 消费者、datasetId 顺序键与离线登记消费组门禁；不冻结最终 eventType/Topic/Schema |
| V1.0 第四轮修订草案 | 待复审 / 未批准 / 未实现 | 补充普通消费 Retry Ledger、Cluster ID + Topic ID/generation DLT 身份、消费组生命周期门禁、三类重试计数域、固定信封推荐方案及三类数据集发布事件候选契约；所有新推荐仍待 ADR 批准 |
