# 事件契约与 Kafka 消息规范 V1.0

> 文档类型：架构专项设计  
> 状态：ADR-0002 已批准；本文为已批准契约的实施基线，代码能力仍按 M1-02 分阶段交付，不得将未实现项描述为已交付。
> 文档修订基线：`main` `99e68b00c6d5eb38509660fdf8e0c38f3cd0f019`；代码现状核验基线仍为 `0ec8749990650d338c6d3a53d6905ddf34a89340`
> 上位约束：[新工程总体架构设计 V1.0](01-overall-architecture.md)、[应用架构设计 V1.0](02-application-architecture.md)  
> 维护责任：架构主题。事件目录、Topic、信封字段、兼容规则或可靠性语义变化时更新本文。  
> 默认加载：否。仅在事件契约、Kafka 或跨服务异步协作任务中加载。

## 0. 文档准入与现状边界

本文长期保存平台内部事件的统一模型和 Kafka 使用规则。总体架构把 Topic、分区和消息契约留给专项设计。应用架构确定服务边界和可靠发布原则；ADR-0002 已批准事件信封、Topic 名称、Key 与 Schema 治理规则。初始分区数、副本数、保留和死信参数仍须按部署与容量评估确定。

本文只约束平台内部事件。它不定义外部来源的回调协议，不把任何单一来源平台的字段提升为全局信封，也不描述订单、支付、退款的业务状态机。

对照批准后的实施基线，M1-02A 正在将 Ingestion 生产路径迁移到统一接入事件。已实现的代码以当前分支为准；本节未列出的能力仍不得视为已交付。

| 能力 | 现状 |
|---|---|
| `PlatformEventEnvelope` | 已有 Java record；Ingestion 已开始生产 `ingestion.record.accepted`，其余事件生产者/消费者仍按各自里程碑实施 |
| `CorrelationId` 与 HTTP `X-Correlation-Id` | 已实现。只覆盖 HTTP 入口，没有传入 Kafka |
| JSON Schema、Schema Registry、契约测试 | `ingestion.record.accepted/v1` JSON Schema 与契约测试已加入；不引入外部 Schema Registry，其他事件按对应实施阶段补齐 |
| Kafka Topic | Compose 已 provision `dp.ingestion.record-accepted.v1`；旧 `dp.ingestion.business-event.v1` 保留用于排空迁移前已提交的 Outbox 记录 |
| Kafka Broker | 开发 Compose 已有单节点 `apache/kafka:4.1.2`。自动建 Topic 关闭，默认分区数为 3，副本因子相关配置为 1 |
| Ingestion 生产者与 Outbox | 已实现接入记录与 Outbox 同事务提交，并发布已批准的接入事件；旧格式仅用于排空迁移前遗留记录 |
| MySQL 按服务分库 | ingestion、task-control、worker-runtime 已有独立库和账号；Ingestion Outbox 表已建，Task Control Inbox/消费台账仍待 M1-02C 与可靠性专项实施 |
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
| `eventId` | string | 是 | 生产者生成的平台内全局唯一 UUID 文本，小写。推荐 UUID v7，UUID v4 同样有效。每个逻辑事件只生成一次；重投、重放必须复用原值 | 事件身份。幂等主键 | 不可改变含义，不可复用给另一件事实 |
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
| `producer` | `source` | 建议以后把 `source` 改为 `producer`。当前名称容易被理解成外部来源系统 |
| `createdAt`、`subject`、`causationId` | 不存在 | 目标模型需要这些字段。不增加 `publishedAt`，避免把 Outbox 创建时间当成 Kafka 发布时间。本次不修改 Java record |
| 外部来源系统 | 没有独立信封字段 | 继续放在 Ingestion Payload 或原始报文中，不占用 `source` |

在第一个事件真正发布之前，生产者和消费者应一次完成信封调整。在此之前不要向 Kafka 发布半套字段。本次不修改该类，因此仓库里的 record 仍是未接入运行路径的初始类型。

### 2.2 信封兼容边界

首期采用事件信封格式 V1。V1 不单独增加 `envelopeVersion` 字段；`schemaVersion` 只标识对应 `eventType` 的 Payload Schema，不能用来判断信封格式。

- 在同一 Topic 主版本内，只允许增加可选信封字段；旧消费者必须忽略不认识的信封字段。该规则必须通过真实反序列化配置和契约测试验证，不能只依赖文档约定。
- 新增必填信封字段、删除/重命名既有字段、改变既有字段含义或改变既有字段类型，均属于不兼容传输契约变化：必须先形成 ADR，再升级 Topic 主版本并按独立迁移流程发布。
- 新增可选信封字段不改变 Payload 的 `schemaVersion`。Payload Schema 的严格字段约束只作用于 `payload`；信封层必须允许未识别的可选字段。
- Kafka Header 中已定义的必填字段不得静默删除或改变含义；新增必填 Header 或改变既有 Header 的必填性也属于不兼容传输变化，必须先形成 ADR 并升级 Topic 主版本。新增可选 Header 必须允许旧消费者忽略；重复出现的身份 Header 仍必须与信封逐字节一致。

## 3. Kafka Headers

信封是事实的权威副本。Header 只放路由、追踪和无需反序列化即可过滤的传输元数据。两边都出现的身份字段必须按本节规定的 UTF-8/十进制规范编码后逐字节一致；不一致的消息按格式错误处理，不猜测哪一侧正确。Kafka Header 允许同名键重复，因此本规范定义的每个单值 Header（`eventId`、`eventType`、`schemaVersion`、`correlationId`、`content-type`，以及出现时的 `traceparent`、`tracestate`）每条记录最多出现一次；必填项必须恰好出现一次。缺失必填项或任一已定义单值 Header 重复出现，均按格式错误处理，不得采用“第一个”或“最后一个”值继续处理。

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
| 新增可选信封字段，且旧消费者忽略未知字段 | 不改变 Payload `schemaVersion`；通过信封兼容测试 | 不变 |
| 新增必填信封字段、删除/重命名字段、改变类型或既有字段含义 | 先形成 ADR；不复用 Payload `schemaVersion` 表示信封变化 | 必须升级主版本 |

发布顺序采用 expand/contract：

1. 先发布消费者版本：同时携带新旧 Schema，显式支持迁移窗口内的所有版本，并实现相应分支；新增可选字段必须被旧业务逻辑安全忽略。
2. 确认该 Topic 所有非 `RETIRED` 消费组均已登记支持新 `schemaVersion`，且登记与部署制品/运行态核验一致。
3. 再发布生产者版本，开始发送新 `schemaVersion`。
4. 旧版本消息排空且回放窗口结束后，才可在后续消费者版本中移除旧版本支持。旧 Schema 文件仍永久保留。

如果有任一非 `RETIRED` 消费组尚不支持目标版本，生产者不得开始发送该版本。消费者收到自己未声明支持的 `schemaVersion` 时，不得猜测或按旧 Schema 强行解析；应暂停该分区、告警并等待消费者升级或回滚生产者，不提交 Offset，也不将其误判为业务毒消息。已知版本但内容不符合 Schema 的消息，才按格式错误进入死信流程。

## 5. Topic 设计

四个首期事实分别使用独立 Topic。执行成功和执行失败不合并，因为失败重试、死信和回放的操作对象不同。分区数、副本数和保留时间都不在本文冻结；下表的生产者、消费者、Key 和顺序是提议规则。

开发环境可以显式创建较小分区数，但创建参数必须写在以后的 Topic 清单中。禁止因为 Broker 默认值是 3 就省略 Topic 级配置。生产副本数和最小同步副本遵循部署架构，不把当前单 Broker、副本因子 1 视为生产配置。

| Topic | eventType | 生产者 | 消费者 | 消息 Key | 顺序 |
|---|---|---|---|---|---|
| `dp.ingestion.record-accepted.v1` | `ingestion.record.accepted` | Ingestion | Task Control | `ingestionRecordId` | 同一接入记录的重放保持相对顺序。不同记录之间无顺序 |
| `dp.task.execution-requested.v1` | `task.execution.requested` | Task Control | Worker Runtime | `taskId` | 同一任务的多次分发保持相对顺序 |
| `dp.task.execution-succeeded.v1` | `task.execution.succeeded` | Worker Runtime | Task Control | `taskId` | 同一任务的成功报告保持相对顺序 |
| `dp.task.execution-failed.v1` | `task.execution.failed` | Worker Runtime | Task Control | `taskId` | 同一任务的失败报告保持相对顺序 |
| `dp.dataset.publication-committed.v1` | `dataset.publication.committed` | Platform Management | Task Control | `publicationId` | 同一 Publication 的重复投递不承诺顺序；幂等由 `publicationId` 与消费账本保证 |

**`dataset.publication.committed` 的多版本共存（2026-12-31 登记）**

该事件在**同一 Topic** 内并存三个 Payload 版本，消费者按消息声明的 `schemaVersion` 精确选择，
不得互相兼容解析（Topic 主版本不变，因为 Key、分区与顺序承诺均未变化）：

| `schemaVersion` | 输入形态 | 触发下游 | 必填字段 |
|---|---|---|---|
| 1 | `odsRowRef`（按 Claim 四元组读恰好一行） | ODS → DWD 任务创建 | `publicationId`、`datasetId`、`datasetVersionId`、`odsRowRef` |
| 2 | `inputManifestRef` + `inputManifestDigest`（按统计窗口） | DWS → ADS 任务创建 | `publicationId`、`datasetId`、`datasetVersionId`、`inputManifestRef`、`inputManifestDigest` |
| 3 | `odsRowRef` + `inputManifestDigest`（ODS 行引用 + 发布摘要） | DWD → DIM 任务创建 | `publicationId`、`datasetId`、`datasetVersionId`、`odsRowRef`、`inputManifestDigest` |

三版都以 `additionalProperties: false` 约束自身结构，因此任一版本载荷声明为另一版本都会被 Schema
闸门拒绝。v2 的 `inputManifestRef` 必须符合既有 `DwsWindowReference` 规则（`dws-window://{YYYY-MM-DD}`），
`inputManifestDigest` 必须等于该窗口描述的 SHA-256。

**v3 为什么既需要 `odsRowRef` 又需要摘要**：DIM 执行器（`MeituanOrderStatusDimExecutor`）只接受
`ods-row://ods_meituan_order/{taskId}/{attemptId}/{fencingToken}/{claimGeneration}` 一条 ODS 物理行，
不读任何 DWD 物理行或 DWD Manifest；而 v1 不含摘要，无法承载「上游发布登记的输入证据」。
因此 v3 = v1 的行引用 + 上游 `dataset_write_intent.input_manifest_digest` 原样下传。
该摘要的合法形态有两种（均已核验并被 Worker 的 `OdsRowInputResolver` 接受）：
ODS 行内容 SHA-256，或 `sha256(odsRowRef)` 身份钉；消费者只校验形态（64 位小写十六进制），
不擅自断言必须等于其中某一种。

**下游建任务的幂等身份按链路各自独立**，不得混用：

| 链路 | 幂等账本 | 唯一身份 | 语义 |
|---|---|---|---|
| ODS → DWD | `task_publication_committed_inbox` | `publication_id` | 一个 ODS Publication 一个 DWD 任务 |
| DWS → ADS | `task_publication_downstream_creation` | `(downstream_task_type, upstream_publication_id)` | 一个 DWS Publication 一个 ADS 任务（同一天可多次发布） |
| DWD → DIM | `task_dim_downstream_creation` | `(downstream_task_type, ods_row_ref)` | **一条 ODS 物理行一个 DIM 任务**；`upstream_publication_id` 仅审计 |

DWD → DIM 之所以不按 Publication 去重：同一条 ODS 行可以被多次 DWD 发布引用（重跑、补数、
多次来源观测），按 Publication 去重会为同一行重复创建 DIM 任务并写出重复维度行。

这四个 Key 都必须是非空 UTF-8 字符串。Key 的业务标识先按其规范字符串形式编码为 UTF-8 字节；生产者不得对同一标识进行大小写转换、去空格、数值重格式化或其他不一致的规范化。Topic 清单必须记录实际使用的分区器及其版本/配置。由于本表对每个 Topic 都承诺同一 Key 内保序，Topic 创建后分区数、Key 字节编码和分区器行为必须保持不变；增加分区数可能改变 Key 到分区的映射，不能作为透明扩容。需要改变时必须创建新 Topic 主版本并执行显式迁移、排空和顺序验证。分区数的初始值仍由部署与容量评估确定，不在本专项中预先指定。

消费组按“一个消费部署单元 + 一个 Topic”命名：

| Topic | 消费组 |
|---|---|
| `dp.ingestion.record-accepted.v1` | `task-control.ingestion-record-accepted` |
| `dp.task.execution-requested.v1` | `worker-runtime.task-execution-requested` |
| `dp.task.execution-succeeded.v1` | `task-control.task-execution-succeeded` |
| `dp.task.execution-failed.v1` | `task-control.task-execution-failed` |
| `dp.dataset.publication-committed.v1` | `task-control.publication-committed`（支持 `schemaVersion` 1、2 与 3） |

另一个服务如果也要读取同一 Topic，必须使用自己的消费组，不能加入上表中的组。

### 5.1 消费组登记与生命周期

消费组目录是发布治理的权威登记，不等同于 Kafka 当前返回的在线成员列表。首期可以由受版本控制的登记文件和部署发布信息共同承载；其物理存储方式留给工程基线，但不能省略登记与运行态核对。

每个消费组至少登记：

- 稳定的 `groupId`、唯一订阅 Topic、所属服务和责任边界。平台 `groupId` 使用小写 ASCII 格式 `[a-z0-9][a-z0-9._-]{0,127}`，生命周期内不可改名。
- 所消费的 `eventType`，以及消费者实际实现并通过测试的 `schemaVersion` 集合。
- 当前部署制品/发布版本及对应的支持版本声明。
- 生命周期状态、状态变更时间、变更原因和审计记录。

生命周期状态：

| 状态 | 含义 | 是否纳入生产者 Schema 发布门禁 |
|---|---|---|
| `PROVISIONING` | 已登记，尚未启用生产消费 | 是；启用前必须声明并证明支持版本 |
| `ACTIVE` | 已启用生产消费 | 是 |
| `PAUSED` | 暂停消费或暂时没有在线成员，但仍保留恢复/重放可能 | 是 |
| `DRAINING` | 正在退出，处理剩余积压或完成迁移 | 是 |
| `RETIRED` | 已正式退役，不再允许以该 groupId 恢复消费 | 否；退役后不可复用该 groupId |

生命周期约束：

1. 新消费组必须先登记为 `PROVISIONING`，声明 Topic、事件类型和支持的 Schema 版本，再允许部署启动。
2. 只有部署制品的实际支持能力与登记一致，且支持该 Topic 当前可能投递及允许重放的所有版本，才能转为 `ACTIVE`。
3. `ACTIVE` 可转为 `PAUSED` 或 `DRAINING`；`PAUSED` 可恢复为 `ACTIVE`；退出中的组完成排空和审计后转为 `RETIRED`。
4. 在线成员数为零、短期停机、网络隔离或 Kafka 暂时看不到该组，都不构成退役。所有非 `RETIRED` 组持续纳入 Schema 发布门禁。
5. 只有确认不再需要消费其保留 Offset、历史消息和重放窗口，并完成积压处置及责任方审批，才能退役。退役 groupId 永不复用；新部署使用新 groupId。
6. Kafka 运行态发现未登记的消费组，或登记的部署版本与实际运行制品不一致时，阻断该 Topic 的新 Schema 发布，先完成登记核对。
7. 不得通过删除 Kafka 消费组元数据、清空 Offset 或临时停机绕过兼容门禁。Offset 重置和订阅范围变更必须审计并重新核验。

生产者发布新 `schemaVersion` 前，必须覆盖该 Topic 所有非 `RETIRED` 消费组，包括暂停和排空中的组。不能只根据 Kafka 当前在线成员判断消费者是否兼容。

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

#### 普通消费重试的持久化台账

普通消费重试不能只保存在进程内计数器、内存队列或定时器中，否则进程重启、分区重新分配或实例扩缩容会重置次数并造成无限重试。每个消费组必须在其所属服务自己的数据库中维护持久化重试台账，不跨服务共享数据库。

台账的逻辑唯一身份为：

`consumerGroupId + sourceClusterId + sourceTopicId + sourcePartition + sourceOffset`

`eventId`（如果可解析）作为校验和检索字段保存，但不能作为唯一身份的必要组成，因为格式错误或毒消息可能缺失/无法解析 `eventId`。Kafka 物理记录身份的定义见第 6.3 节。

台账至少保存：已开始的处理尝试数、处理状态、下一次允许尝试时间、首次失败时间、最近失败分类/稳定错误码、当前处理租约、租约持有者、单调递增的 `claimToken` 及更新时间。处理状态至少区分 `PROCESSING`、`RETRY_WAIT`、`DLT_PENDING`、`DLT_CONFIRMED` 和 `PROCESSED`。

执行规则：

1. 每次开始业务处理前，先在独立短事务中原子领取该记录并递增尝试数与 `claimToken`；尝试数包含第一次处理。领取必须有租约/条件更新，避免分区重新分配时新旧实例并发处理同一记录。
2. 处理租约使用消费者服务数据库的权威时钟。进程崩溃后，租约过期允许新实例接管；已经持久化的尝试数不得归零。崩溃发生在领取之后、业务执行之前，也计为一次已开始的尝试。
3. 处理实例必须携带领取时获得的 `claimToken`。提交 Inbox、业务副作用和台账 `PROCESSED` 状态前，必须在同一业务事务中锁定台账行并确认 `claimToken` 仍为当前值且状态仍为 `PROCESSING`；校验失败则整个业务事务回滚，不得留下副作用。
4. 租约过期后的接管必须原子递增 `claimToken`。旧实例即使恢复运行，也不能用旧 token 提交业务事务。租约到期本身不改变 token；在新接管事务提交前，仍持有当前 token 的实例可以完成提交。
5. 可重试失败时，回滚业务事务，再以当前 `claimToken` 条件更新持久化 `RETRY_WAIT`、尝试数和 `nextAttemptAt`；不提交 Offset，并暂停该记录所在分区，直到下一次允许尝试时间。
6. 第 5 次已开始的尝试仍失败，或其处理租约过期且接管后无法证明处理成功时，转为 `DLT_PENDING`，不再启动第 6 次业务处理。
7. 台账不可用、身份元数据无法解析、领取结果不确定或 token 校验失败时，失败关闭：暂停对应分区、告警，不提交 Offset，不绕过台账继续处理。
8. DLT 转发次数是独立计数，不计入普通业务处理次数；DLT 转发的持久化规则见第 6.3 节。

`claimToken` 只用于防止同一消费组内过期处理实例提交副作用，不是 Task Control 的 `fencingToken`，两者作用域和所有者不同。对 MySQL 事务以外的外部写入，必须使用 attempt 隔离或由写入端校验对应 fencing token，不能只依赖消费台账 token。

上述尝试数是 Kafka 消费处理尝试，不是 Task Control 的 `attemptId`，两者不得混用。

### 6.3 重试、死信和分区阻塞

一条业务记录最多处理 5 次，包含第一次处理。前一次失败后才允许下一次处理。两次处理之间等待 `min(30s, 1s × 2^(n-1))`，其中 `n` 是已经失败的次数。单次等待不超过 30 秒。第 5 次仍然失败时，转入死信。

5 次上限和退避公式是首期默认策略，不是永久写死的协议常量。实现必须通过配置集中管理，不得散落硬编码；上线前应通过故障注入和真实负载验证。只要仍保持有限次数、有界退避、持久化和分区顺序约束，默认数值可由工程参数评审调整；若改变投递语义或放宽失败消息跳过规则，则必须重新形成 ADR。

| 类别 | 判定 | 处理 |
|---|---|---|
| 重复投递 | 相同 `eventId` 已成功处理 | 提交 Offset，不重复执行业务结果 |
| 可重试失败 | 依赖超时、短暂不可用、锁冲突 | 按上述次数和退避重试。期间不提交 Offset |
| 不可重试失败 | 已知 Schema 校验失败、Header 与信封冲突、Key 与 Payload 身份不一致、无法解析 | 直接转入死信 |
| 未支持的 Schema 版本 | 消费者未声明支持该版本 | 暂停该分区并告警；不提交 Offset，不进入 DLT，等待升级消费者或回滚生产者 |
| 业务失败 | 处理已完成，业务结果是失败 | 发布对应失败事件；本地事务提交后再提交原 Offset。不把正常业务失败当作死信 |

#### 死信记录身份与发布

Kafka 原始记录的物理身份固定为：

`sourceClusterId + sourceTopicId + sourcePartition + sourceOffset`

同一条 Kafka 记录由不同消费组处理时，属于不同的消费责任和处置记录。因此 DLT 处置身份还必须包含 `consumerGroupId`；不能让两个独立消费组的失败记录互相去重。

- `sourceClusterId` 是 Kafka 集群 ID；`sourceTopicId` 是该 Topic 的不可变 ID，不是 Topic 名称。
- 消费者通过 Kafka Broker 元数据解析集群 ID 和 Topic ID，并在首次建立消费重试台账时持久化。Topic 删除后以同名重建会产生新的 Topic ID，因此不会与旧 Topic 的记录身份碰撞。
- Topic 名称和可解析的 `eventId` 作为诊断字段保存；`eventId` 缺失或格式错误时，仍能唯一标识原始 Kafka 记录。

确定性死信标识定义为：

`dltRecordId = lowercaseHex(SHA-256(UTF-8(consumerGroupId + "/" + sourceClusterId + "/" + sourceTopicId + "/" + sourcePartition + "/" + sourceOffset)))`

平台 `groupId` 字符集不包含斜杠，Cluster ID/Topic ID 使用其规范 UUID 文本，Partition/Offset 使用无前导零的十进制文本，因此该身份串无字段边界歧义。同一消费组对同一 Kafka 记录必须生成相同 `dltRecordId`；不同消费组、Topic 重建或新集群中的同名 Topic 必须生成不同标识。不能仅用 Topic 名、Partition、Offset 或业务 `eventId` 作为 DLT 唯一身份。

死信记录保留原 Kafka Key、原始 Value 字节和全部原始 Header（包括重复 Header 及其顺序），并追加保留命名空间 `x-dp-dlt-*` 的转发元数据 Header。首期 Header 名称固定如下：

| DLT Header | 含义 | 必填 |
|---|---|---|
| `x-dp-dlt-record-id` | 确定性 DLT 处置身份 | 是 |
| `x-dp-dlt-source-consumer-group-id` | 原始消费组 ID | 是 |
| `x-dp-dlt-source-cluster-id` | 来源 Kafka Cluster ID | 是 |
| `x-dp-dlt-source-topic-id` | 来源 Kafka Topic ID | 是 |
| `x-dp-dlt-source-topic` | 来源 Topic 名称，供运维识别 | 是 |
| `x-dp-dlt-source-partition` | 来源分区号，十进制文本 | 是 |
| `x-dp-dlt-source-offset` | 来源 Offset，十进制文本 | 是 |
| `x-dp-dlt-event-id` | 可解析的原事件 ID | 否 |
| `x-dp-dlt-failure-class` | 稳定失败分类 | 是 |
| `x-dp-dlt-error-code` | 稳定错误码 | 是 |
| `x-dp-dlt-first-failed-at` | 首次分类失败或处理租约失效时间 | 是 |
| `x-dp-dlt-processing-attempt-count` | 普通消费处理已开始的尝试数 | 是 |

Header 值使用 UTF-8；Partition、Offset 和尝试数使用无前导零的十进制文本。正常事件生产者不得使用 `x-dp-dlt-*` 保留 Header 名称。不得写入凭证、原始密钥或无界堆栈。

死信发布与原 Offset 提交不是天然原子操作。首期采用至少一次转发，明确允许物理重复，不假设跨 Topic 发布和源 Offset 提交具备原子性：

1. 先把原始记录身份及 DLT 转发状态写入消费者自己的持久化失败台账。
2. 发布带稳定 `dltRecordId` 的死信记录。
3. 收到 Broker 对死信记录的确认后，将台账标记为已确认。
4. 只有台账确认状态持久化成功后，才提交原 Topic 的 Offset。
5. 若 Broker 已接收死信但确认丢失，重试可能产生物理重复；重复记录必须携带相同 `dltRecordId`。
6. 若死信确认成功但原 Offset 提交失败，原消息会再次消费；消费者查询持久化台账，仍可重发相同 `dltRecordId` 或确认已转发，再提交 Offset，不得生成新的逻辑死信身份。

DLT 消费者必须以 `dltRecordId` 建立 Inbox 幂等约束。物理上可能有多条相同 `dltRecordId` 的 DLT 记录，但只能产生一条逻辑死信和一次处置副作用。不得只依赖 DLT 的 Kafka Offset 去重。若 Kafka 元数据暂时无法解析来源 Cluster ID 或 Topic ID，不得退化为只按 Topic 名生成标识；应暂停该分区并人工/自动恢复元数据解析。

#### DLT 发布故障处置

单条死信转发最多自动尝试 5 次，使用有上限的退避；尝试次数和当前状态写入上述持久化台账，进程重启或分区重新分配后不得归零。 DLT 转发领取使用独立的持久化租约和单调递增 `dltClaimToken`；只有当前 token 持有者可以更新转发尝试状态或确认状态。租约接管后旧发布实例不得覆盖新状态。 5 次同样是首期默认值，必须配置化并通过故障注入验证；不得作为无依据的永久常量硬编码。

5 次仍未获得 Broker 确认时：

- 不提交原 Topic Offset，不删除失败台账，不丢弃原记录。
- 暂停该记录所在分区的消费，阻止该分区 Offset 越过该记录；其他分区继续工作。
- 发出包含 Topic、Partition、Offset、eventId、dltRecordId 和错误码的告警，不包含消息敏感内容。
- 进入人工处置：检查 Broker、权限、配额和 DLT Topic 状态；修复后由受控操作恢复该记录的 DLT 发布。
- 人工处置必须记录操作者、时间、原因和操作结果。不得通过手动提交 Offset 绕过未确认的 DLT 记录。

#### 分区阻塞与顺序

- 同一分区按记录顺序处理。当前记录未完成业务处理或未完成死信确认前，该分区后续记录不得被确认或跳过。
- 可重试期间、等待 DLT 确认期间，阻塞范围限于该记录所在分区；其他分区继续消费。
- 禁止在死信确认前把 Offset 前移到失败记录之后。
- 死信确认并提交源 Offset 后，该记录离开主 Topic 的连续处理序列；其后续记录可以继续处理。被移出的记录只能通过显式重放回到处理路径，不能声称仍保持原 Topic 的连续顺序。
- 首期不另建重试 Topic。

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

**数据写入边界：** `fencingToken` 能阻止旧 attempt 的结果事件推进任务全局状态，但它不会自动撤销 Worker 已经对 Doris 或其他外部系统产生的写入。Worker 的输出必须先按 `taskId + attemptId` 隔离为不可变/暂存结果；在 Task Control 接受该 attempt 结果之前，不得覆盖对外可见的最终数据集。若某个写入目标必须原位更新，则写入端也必须校验并拒绝旧 `fencingToken`。Task Control 接受执行结果只表示接受该 attempt 的执行结论，不等同于数据集已经发布或对外可见；最终可见性必须由数据写入专项定义的显式发布动作控制。具体 Doris 暂存、发布和回滚协议由数据写入专项定义；该专项完成前，不得把 `task.execution.succeeded` 当作数据已对外发布的证明。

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
2. 对每个消费组核对其部署版本和支持版本清单。该清单作为受版本控制的契约登记；发布门禁还必须核对运行环境中的活跃消费组，不能只检查静态文件。所有非 `RETIRED` 消费组都支持目标版本后，才允许生产者发送该版本。
3. 生产者切换到新版本；在迁移窗口内，消费者继续支持旧版本。
4. 旧版本消息和允许重放的历史记录排空后，后续消费者版本才可以移除旧版本处理代码。Schema 文件仍保留，不删除、不覆写。

若某个消费者不能同时支持两个 Payload 版本，必须先建立新 Topic 主版本并完成独立迁移，不允许在旧 Topic 上强行切换。

### 7.3 版本示例

**示例 A：新增可选字段**

- v1：`payload` 包含必填的 `taskId` 和 `attemptId`。
- v2：保留所有 v1 字段，新增可选的 `workerPool`，不改变旧字段含义。
- 创建 `v2.schema.json`；`v1.schema.json` 保持原样。
- 消费者先升级为同时校验 v1/v2，并在没有 `workerPool` 时沿用原行为；不认识或不使用 `workerPool` 的业务逻辑忽略它。
- 该 Topic 所有非 `RETIRED` 消费组就绪后，生产者才开始声明 `schemaVersion=2`。旧 v1 消息仍按 v1 Schema 校验。
- 该变化通常不改变 Topic 主版本。

**示例 B：字段类型变化或新增必填字段**

- v1：`amount` 为字符串，且 `currency` 可选。
- v2：若要把 `amount` 改为数值，或把 `currency` 改为必填，创建新的 v2 Schema；不得修改 v1 文件。
- 消费者先发布能按 v1/v2 分支处理的版本，并验证两套样例和集成测试。
- 该 Topic 所有非 `RETIRED` 消费组就绪后，生产者才切换到 v2。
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
8. 所有非 `RETIRED` 消费组（包括 `PAUSED`、`DRAINING`）的支持版本登记必须覆盖生产者准备发布的版本；运行态存在未登记消费组或制品能力不一致时阻断生产者发布流水线。
9. 信封兼容测试必须证明旧消费者忽略新增可选信封字段；新增必填信封字段、删除/重命名/改变含义必须被判定为 Topic 主版本不兼容变更。
10. 普通消费处理尝试数、租约、`claimToken` 和下一次重试时间在进程重启、分区重分配后保持；租约接管后旧 `claimToken` 不得提交 Inbox 或业务副作用；第五次失败或第五次处理租约失效不得启动第六次业务处理。
11. DLT 标识在相同 Consumer Group ID/Cluster ID/Topic ID/Partition/Offset 下稳定；不同消费组标识不同；缺失 `eventId` 不影响标识，Topic 删除重建后标识不同。
12. DLT 转发重试计数与普通消费处理尝试计数相互独立；DLT 租约接管后旧 `dltClaimToken` 不得覆盖新状态；Broker 确认丢失时允许物理重复，但 `dltRecordId` 不变。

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

### 9.1 首期事件的 Payload、subject 与幂等身份

下表定义首期四类事件的最小契约。它不是具体 JSON Schema；字段类型、格式、长度、引用结构和合法/非法样例须在创建首份 Schema 时补齐。

| eventType | Payload 最小字段 | 信封 `subject` | Kafka Key | 业务身份与幂等规则 |
|---|---|---|---|---|
| `ingestion.record.accepted` | `ingestionRecordId`、`sourceId`、`sourceInstanceId`、`payloadSha256`、`rawPayloadRef`；当前 Ingestion API 要求提供 `sourceEventId` | `ingestion-record/{ingestionRecordId}` | Payload 的 `ingestionRecordId` | Ingestion 在接收登记时按来源作用域执行去重：优先使用 `sourceId + sourceInstanceId + sourceEventId`；来源不提供稳定事件标识时，必须由该来源适配器定义并持久化确定性替代幂等键，不得仅凭通用规则臆造。识别为重复接收时不得创建新的接入事实或新的 accepted 事件。 |
| `task.execution.requested` | `taskId`、`attemptId`、`fencingToken`、`taskType`、输入引用、`pipelineId`、不可变 `pipelineVersion`、资源引用 | `task/{taskId}` | Payload 的 `taskId` | 一次执行授权由 `taskId + attemptId` 唯一标识，`fencingToken` 必须与 Task Control 当前授权一致。同一授权的 Outbox 重发复用原 `eventId`；Worker 对 `taskId + attemptId` 建立唯一执行登记，不得因重复投递再次启动同一尝试。 |
| `task.execution.succeeded` | `taskId`、`attemptId`、原样回传的 `fencingToken`、输出引用 | `task/{taskId}` | Payload 的 `taskId` | Task Control 先按 `eventId` 去重，再按 `taskId + attemptId + fencingToken` 裁决执行结果。同一尝试已有结论时，相同结论只记幂等命中；相反结论记冲突，不覆盖首次接受的结论。 |
| `task.execution.failed` | `taskId`、`attemptId`、原样回传的 `fencingToken`、`failureCategory`、`safeErrorCode` | `task/{taskId}` | Payload 的 `taskId` | 与成功事件使用同一结果身份规则；同一尝试不能因成功/失败事件分别位于不同 Topic 而获得两个终态。Task Control 是唯一裁决方。 |

一致性约束：

1. 对每条消息，Kafka Key 必须与对应 Payload 中的业务主键一致；执行事件的 `subject` 固定为 `task/{taskId}`，不把 `attemptId` 拼入 Key 或 subject。这样同一任务的不同执行尝试仍落在同一顺序边界内。
2. Ingestion 事件的 Key 与 subject 都由同一个 `ingestionRecordId` 派生。`sourceInstanceId` 是 Ingestion 配置中稳定的来源接入实例标识，用于界定来源事件 ID 的唯一性范围，不以易变的门店名称或展示名称代替。`payloadSha256` 是原始报文原始字节的 SHA-256 摘要，`rawPayloadRef` 指向不可变原始报文记录。来源去重身份、平台接入记录身份和 Kafka `eventId` 是三个不同层次，不得互相替代。
3. `eventId` 标识一条不可变事件记录，用于 Outbox 重发、Kafka 重投和 Inbox 去重；`taskId + attemptId` 标识一次执行授权；`taskId + attemptId + fencingToken` 用于 Task Control 结果裁决。
4. 消费者必须验证 Key、subject 与 Payload 主键一致。执行结果还必须验证 `attemptId` 与 `fencingToken`；任何身份不一致都不得按业务成功处理。
5. 成功与失败结果分属不同 Topic，Kafka 不提供跨 Topic 的总顺序。Task Control 必须依靠执行权令牌和任务状态机裁决，而不能把两个 Topic 的到达先后当作任务终态顺序。
6. 首期执行请求 Payload 不携带 `leaseExpiresAt`。执行租约时长、续租频率和取消语义尚未冻结；在形成独立决策并定义新的不可变 Payload Schema 版本前，不得将租约字段加入当前契约。结果是否有效仍以 Task Control 当前持久化的 `attemptId`、`fencingToken` 和状态为准。

事件目录是 ADR-0002 已批准的契约。M1-02A 已开始交付 Ingestion 生产者、接入 Schema 和 Topic；Task Control 消费者仍属于 M1-02C，不能据此宣称端到端链路已完成。


### 9.2 数据引用、版本固定与重放安全

本节定义事件引用必须满足的语义，不预设对象存储产品、URI 方案、物理表结构或保留天数。具体引用 Schema、存储实现、权限策略和生命周期参数仍须由 Ingestion、Pipeline/Resource 与数据写入专项确定。

**引用通用规则**

- `rawPayloadRef`、输入引用、资源引用和输出引用均为不透明的平台逻辑引用。消费者不得自行拼接存储地址、猜测 bucket/path，也不得把引用当作可公开访问的 URL。
- 每个引用必须能解析到确定的对象/版本，而不是“最新”别名；解析结果至少能校验对象身份、内容摘要/版本和内容类型。引用目标一经被事件或执行授权引用，不得原位覆盖。
- 引用本身不得包含凭证、签名 URL、访问令牌或长期访问密钥。访问通过服务身份和最小权限授权；访问失败与引用不存在/内容校验失败应区分记录。
- 引用解析必须受服务端授权、租户/数据域边界及审计约束。事件消费者只获得完成其职责所需的读取权限，不因持有引用而获得任意存储访问权。

**原始报文引用**

- `rawPayloadRef` 必须解析到 Ingestion 已持久化的原始报文记录；`payloadSha256` 对应接收时原始字节，不得对 JSON 重新序列化后的字节计算或替代。
- 原始报文记录及其摘要、来源身份、接收时间和格式/解码元数据必须保持关联；重复接收不得覆盖首次保存的原始字节。
- 原始报文不可变。纠正或重新采集形成新记录/新版本，并通过来源身份和因果关联追溯，不得修改已被历史事件引用的内容。
- 原始数据保留期、删除审批、法律/隐私约束、加密和备份策略由数据保留与安全专项确定。最低约束是：在任何有效事件重放、任务重跑、审计或合规保留义务仍依赖该对象期间，不得使引用失效；删除前必须证明所有依赖已结束并保留必要的删除审计。不得在本 ADR 中臆定固定 TTL。

**执行输入与配置快照**

- `task.execution.requested` 的输入引用必须固定到接入记录/批次及其不可变内容版本；需要多个输入时，应引用不可变输入清单，而不是在 Worker 执行时重新查询“当前最新”数据。
- 执行授权必须固定 `pipelineId + pipelineVersion`，以及所有影响结果的资源/配置版本。资源引用不得只指向可变名称；必须能解析到不可变版本或内容摘要。秘密值仍由受控密钥/凭证服务按执行身份动态授权，不得快照进事件。
- 对同一次 attempt，输入清单、Pipeline 版本和资源版本在执行开始后不可替换。任何变更都必须创建新的执行授权/attempt，并由 Task Control 裁决，不能由 Worker 静默切换。

**执行输出与结果事件**

- `task.execution.succeeded` 的输出引用必须指向该次执行尝试独占的不可变输出清单/暂存结果；输出清单至少能追溯 `taskId`、`attemptId`、`fencingToken`、输出对象版本及内容摘要。Worker 不得让不同 attempt 共用可覆盖的输出位置。
- Task Control 接受结果时，必须校验输出清单中的三项执行身份与事件 Payload 一致，并再次校验当前 fencingToken；旧 attempt 的输出即使已写入存储，也不得被选为当前有效结果。
- `task.execution.succeeded` 只表示执行结果被报告/接受，不表示数据集已发布。Doris 暂存、结果清单验证、原子可见性切换、回滚和发布事件由独立数据写入专项定义；在该专项明确前，任何消费者不得把成功事件解释为 ADS/Doris 数据已对外可见。
- 事件重放必须复用原 `eventId` 并引用原始不可变输入、Pipeline 和资源版本；若原依赖已按保留策略合法过期，则重放必须明确失败为依赖不可用，不能悄悄改用新数据/新配置。需要以新输入重算时，应创建新的任务/attempt 并保留与原任务的因果关系。

### 9.3 失败事件的安全诊断边界

`task.execution.failed` 的 `failureCategory` 使用受控枚举；`safeErrorCode` 使用稳定、非敏感的错误码。需要补充诊断时，只允许携带经过白名单筛选、长度限制和脱敏的安全摘要/诊断引用；默认不增加自由文本异常字段。

禁止在事件 Payload、Header、DLT 元数据或可被广泛读取的日志中写入明文凭证、令牌、连接串、个人敏感信息、原始报文正文、SQL 参数秘密、完整异常堆栈或可能包含上述内容的第三方错误响应。完整诊断若确有运维必要，应存放在受控诊断存储中，以最小权限、独立保留策略访问；事件只携带不透明诊断引用和安全错误码。诊断引用不得成为绕过授权读取原始数据的通道。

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
| C2 | ADR-0002 已批准首期 Topic 目录与事件契约；Ingestion 已发布新接入事件，但 Task Control 消费者尚未实现 | M1-02A 完成生产端与契约验证后，M1-02C 实现 Task Control 消费；在消费者验收前不得宣称端到端链路已统一 |
| C3 | 总体架构的数据流示意图把 Kafka 直接连到 Pipeline/Worker，没有画出 Task Control | 保持应用架构中的 Task Control 权威路径。以后修正示意图，不按示意图绕过 Task Control |
| C4 | 部署架构第 9 节和第 12 节仍写 MySQL、Kafka 的 Compose 尚未实现。当前 `deploy/compose/compose.infrastructure.yaml` 已包含 MySQL 8.0.46 和 Kafka 4.1.2；Redis 与 Doris 仍未进入 Compose | 以后用事实修正部署架构的现状描述。单节点 Broker 仍然不是生产 HA 方案 |
| C5 | 统一信封以 `producer` 表示平台服务，外部来源身份放入接入 Payload；旧 Outbox 记录仍可能使用旧事件格式 | 新接入记录使用 `producer=ingestion` 和批准的 `ingestion.record.accepted` Payload；旧 Topic 与旧 Schema 暂时保留，仅用于原 Outbox 记录安全排空，不再产生新的旧格式事件 |
| C6 | 工程骨架记录写 MySQL、Kafka 尚未进入 Compose | 该文件是当时的验收记录，不回溯改写。当前事实以代码和部署架构的后续修正为准 |

## 12. 后续实现任务

以下任务按批准后的实施计划交付；文档批准与代码交付状态分别管理：

1. ADR-0002 已于 2026-12-17 获批；ADR-0003、ADR-0004 仍为 Proposed，不因本次批准自动生效。
2. M1-02A：将 Ingestion 生产事件迁移到 `dp.ingestion.record-accepted.v1` / `ingestion.record.accepted`，调整原始数据引用与不可变 Schema，并补齐契约测试。
3. M1-02B：实现 Pipeline 最小不可变版本管理。
4. M1-02C：由 Task Control 消费接入事件并在本地事务内创建任务和执行 Outbox。
5. M1-02D：验证 Ingestion → Task Control → Worker Runtime 端到端链路。
6. 在实现 `PlatformEventEnvelope` 时继续遵守 `createdAt` 表示 Outbox 持久化时间，不增加表示 Broker 发布时间的信封字段。
7. 为四个首期事件添加 JSON Schema 和兼容性检查。
8. 按批准的分区与保留参数创建 Topic 和死信 Topic，不使用 Broker 默认分区数代替 Topic 配置。
9. 为三个已声明 Kafka 依赖的服务配置 Broker 地址、手动提交、生产者确认和序列化，并接入 Outbox/Inbox。
10. 实现四个事件的生产者与消费者。消费者只把结果交给 Task Control 的状态机。
11. 把 `correlationId` 从 HTTP `X-Correlation-Id` 传递到信封和 Kafka Header。
12. 在追踪方案确定后接入 `traceparent` 与 `tracestate`。
13. 修正部署架构中已经过时的 Compose 现状描述。
14. 为每个消费组建立受版本控制的生命周期登记，接入运行态消费组与部署制品核对；物理存储实现另行确定。
15. 为普通消费重试建立服务本地持久化台账，验证进程重启、分区重分配、处理租约过期、`claimToken` 接管 fencing 和 Offset 提交失败场景。
16. DLT 转发台账实现确定性 `dltRecordId`、来源 Cluster ID/Topic ID 记录、独立转发尝试计数和人工恢复审计。
13. 增加消费者故障注入测试，证明旧 `claimToken` 不能在接管后提交业务副作用。

## 13. 对应的 ADR

Kafka 专项中的提议决策拆分为三个独立 ADR，避免把传输契约、投递可靠性和任务执行权混成一个批准事项：

| ADR | 决策主题 | 决策范围 |
|---|---|---|
| [ADR-0002：平台事件契约与 Kafka 通信标准](../decisions/ADR-0002-event-contract-and-kafka-standards.md) | 事件契约与通信标准 | 信封、Header、Payload Schema、Schema Registry 取舍、首期 Topic、Key 与 Topic 主版本 |
| [ADR-0003：Kafka 消息可靠性与消费治理](../decisions/ADR-0003-kafka-delivery-reliability-and-consumer-governance.md) | 投递可靠性与消费治理 | 至少一次、Outbox/Inbox、持久化重试、DLT、重放、消费组生命周期与 Schema 发布门禁 |
| [ADR-0004：任务执行权与结果裁决](../decisions/ADR-0004-task-execution-authority-and-result-fencing.md) | 执行权与结果接受 | Task Control 唯一权威、attemptId/fencingToken、旧令牌拒绝、迟到/冲突结果与数据集发布边界 |

ADR-0002 已 Accepted；ADR-0003 与 ADR-0004 仍为 Proposed，尚未批准。只实施已批准 ADR-0002 的决策范围；不在其范围内的可靠性参数与任务执行权决策继续保持待评审/待验证状态。

Task Control 完整状态机、租约时长、续租频率和取消语义仍应单独形成设计，不放入上述 Kafka ADR。Doris 暂存、发布、回滚和数据集可见性切换由数据写入专项定义。

## 14. 尚未确定的问题

- 四个 Topic 的生产分区数、副本数、最小同步副本、保留时长和死信保留时长。
- UUID v7 是否升级为唯一允许的 `eventId` 格式。
- 原始报文进入 Payload 的大小阈值，以及存储引用的具体地址形式。
- 追踪实现选定之前，`traceparent` 的采样和跨异步边界规则。
- 普通消费重试台账、DLT 转发台账和消费组登记的物理表/配置结构、清理周期及保留期限；本文只规定逻辑身份和必须保持的状态语义。
- 消费处理租约时长、重试台账清理条件，以及人工处置权限/审批角色；具体值须在工程基线和运维设计中验证。
- Task Control 状态名、任务执行租约时长和取消迁移。本文只规定结果进入状态机前的校验和事务边界。
- Doris 暂存结果、结果清单校验、最终数据集发布/回滚及可见性切换协议；由数据写入专项定义，不能由 Kafka 成功事件隐式替代。

## 15. 版本记录

| 版本 | 状态 | 说明 |
|---|---|---|
| V1.0 | 提议 / 未实现 | 建立统一信封、Header、命名、首期 Topic 目录、可靠性和 Schema 规则 |
| V1.0 评审修订 1 | 提议 / 未实现 | 区分 `createdAt` 与 Broker 记录时间；补充基础重试、死信确认和执行结果校验 |
| V1.0 评审修订 2 | 提议 / 未实现 | 固定 Schema 不可变版本与 expand/contract 发布；增加 fencing token 执行权；补齐 DLT 持久化转发台账、重复识别、重试耗尽和人工处置规则 |
| V1.0 评审修订 3 | 已由 ADR-0002 批准；代码实施中 | 补齐普通消费重试持久化与崩溃恢复；以 Cluster ID/Topic ID 定义 DLT 物理身份；明确消费组生命周期与 Schema 发布门禁；固定信封与 Payload 版本边界；增加 claimToken 与 dltClaimToken 防止过期消费实例/死信发布器覆盖状态；将重试上限明确为可配置默认值；补充普通消费台账的 `claimToken` 接管 fencing |
