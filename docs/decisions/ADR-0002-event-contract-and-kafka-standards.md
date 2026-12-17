# ADR-0002：平台事件契约与 Kafka 通信标准

- **状态**：Accepted（项目负责人已批准）
- **日期**：2026-12-08
- **决策范围**：平台内部事件信封、Kafka Header、Payload Schema 治理、首期 Topic 目录与消息 Key
- **上位依据**：[新工程总体架构](../architecture/01-overall-architecture.md)、[应用架构](../architecture/02-application-architecture.md)
- **专项依据**：[事件契约与 Kafka 消息规范 V1.0](../architecture/04-event-contract-and-kafka.md)
- **前置决策**：[ADR-0001：首期服务间 HTTP 客户端选型](ADR-0001-http-client-selection.md)

## 1. 背景

平台已确定 Kafka 是首期异步消息骨干，REST 负责同步请求和控制操作。应用架构要求服务边界、数据所有权和异步协作契约保持稳定，但尚未批准统一事件信封、Header、Schema 版本、Topic 命名和首期事件目录。

事件契约专项已经形成第三轮提议，明确区分信封版本与 Payload Schema 版本，并提出首期四类事件。该专项尚未实现，不能把文档提议当作运行能力。

## 2. 决策问题

需要统一回答：

1. 平台事件采用什么信封与 Header 规则？
2. 信封兼容变化与 Payload Schema 变化如何分别管理？
3. 是否使用 Schema Registry，Schema 的权威来源在哪里？
4. 首期采用哪些 Topic、Key 和生产/消费责任？
5. 如何防止 Topic 主版本与 Payload Schema 版本混用？

## 3. 提议决策

### 3.1 统一事件信封

批准平台内部事件采用专项文档第 2 节定义的统一 JSON 信封，首期信封格式为 V1，包含：

- `eventId`、`eventType`、`schemaVersion`
- `occurredAt`、`createdAt`
- `producer`、`subject`
- `correlationId`、可选 `causationId`
- `payload`

`eventId` 是事件幂等身份；`occurredAt` 表示业务事实发生时间；`createdAt` 表示事件与 Outbox 记录一起持久化的时间。Kafka Broker 记录时间只使用 Broker 元数据，不复制进信封。

平台服务名称使用 `producer`。外部来源系统标识属于接入 Payload 或原始报文元数据，不占用平台生产者字段。

### 3.2 Header 规则

批准专项第 3 节定义的 Header 清单。Header 只承载路由、追踪和传输元数据；与信封重复的身份字段必须按专项规定的 UTF-8/十进制规范编码后逐字节一致。不一致时按格式错误处理，不猜测哪一侧正确。每个已定义的单值 Header（包括必填身份 Header，以及出现时的 `traceparent`、`tracestate`）每条记录最多出现一次；必填 Header 必须恰好出现一次，重复或缺失均按格式错误处理。未知扩展 Header 不得覆盖已定义 Header 的语义。

首期保留 `eventId`、`eventType`、`schemaVersion`、`correlationId`、`content-type`；追踪启用后使用 W3C `traceparent` 和可选 `tracestate`。

### 3.3 信封兼容与 Payload Schema 分离

- 首期信封格式 V1 不单独增加 `envelopeVersion`。
- `schemaVersion` 只表示特定 `eventType` 的 Payload Schema 版本，不表示信封版本或 Topic 主版本。
- 同一 Topic 主版本内，信封只允许增加可选字段；旧消费者必须忽略未知可选信封字段。
- 新增必填信封字段、删除/重命名字段、改变类型或既有字段含义，属于不兼容传输变化，必须先形成 ADR，再升级 Topic 主版本并执行迁移。
- Payload 的任何结构变化（包括新增可选字段）都创建新的不可变 `schemaVersion` 文件；已发布 Schema 不得原地修改。

### 3.4 Schema 管理

首期不引入 Schema Registry。JSON Schema 由 Git 管理，放在 `platform-contracts`：

`platform-contracts/src/main/resources/schemas/events/{eventType}/v{schemaVersion}.schema.json`

每个已发布版本必须有合法样例、非法样例、兼容性说明和消费者支持矩阵。生产者发布前校验 Payload；消费者按消息声明的版本选择精确 Schema 校验，不得用最新 Schema 解析历史消息，也不得把未知版本静默降级为旧版本。

### 3.5 首期 Topic 目录

批准以下四个逻辑 Topic 和 Key 作为首期目标目录：

| Topic | eventType | 生产者 | 消费者 | Key |
|---|---|---|---|---|
| `dp.ingestion.record-accepted.v1` | `ingestion.record.accepted` | Ingestion | Task Control | `ingestionRecordId` |
| `dp.task.execution-requested.v1` | `task.execution.requested` | Task Control | Worker Runtime | `taskId` |
| `dp.task.execution-succeeded.v1` | `task.execution.succeeded` | Worker Runtime | Task Control | `taskId` |
| `dp.task.execution-failed.v1` | `task.execution.failed` | Worker Runtime | Task Control | `taskId` |

同一 Topic 的其他独立消费者必须使用独立消费组。Scheduler 通过 REST 请求 Task Control 创建任务，不直接发布执行 Topic。Worker 通过 Kafka 报告执行结果，不通过 REST 提交结果。四类事件的最小 Payload、subject、Key 和业务幂等身份按专项第 9.1 节执行；Key/subject 必须与 Payload 主键一致。执行请求与结果必须携带 `taskId`、`attemptId` 和 Task Control 授予的 `fencingToken`。

### 3.6 Topic 主版本

Topic 主版本表示传输契约、Key/分区路由和顺序承诺的兼容边界。Key、分区路由语义、顺序承诺或不兼容信封变化必须升级 Topic 主版本。仅 Payload Schema 变化且消费者能够在同一 Topic 中按版本安全并存时，不必升级 Topic 主版本。

首期四个 Topic 均声明同一 Key 内保序，因此路由身份不仅是 Key 的业务值，还包括其 UTF-8 字节编码、分区器行为和 Topic 分区数。Topic 创建后，这三项必须保持稳定；增加分区数会改变部分 Key 的分区映射，不能作为原 Topic 上的透明扩容。确需调整时必须创建新 Topic 主版本，制定双写/切换/排空方案，并验证迁移期间同一 Key 不会因跨 Topic 消费而被错误地假定具有全局顺序。

### 3.7 引用完整性与敏感信息边界

事件中的原始报文、任务输入、Pipeline/Resource 和执行输出均使用不透明逻辑引用。引用必须解析到确定且不可变的对象版本，并可校验对象身份及内容摘要/版本；禁止依赖可变的“latest”别名，禁止把凭证或签名访问 URL 放入事件。引用授权由服务身份和最小权限控制，引用本身不授予访问权。

`ingestion.record.accepted` 的 `rawPayloadRef` 必须对应接收时保存的原始字节，`payloadSha256` 对该原始字节计算。原始记录不可原位覆盖；其保留期限和删除策略由数据保留/安全专项决定，但不得在仍有有效重放、审计或合规依赖时删除。

任务执行请求固定输入清单、Pipeline 版本和影响结果的 Resource/配置版本。Worker 输出必须按 `taskId + attemptId` 隔离，成功事件的输出引用须能校验 `taskId`、`attemptId`、`fencingToken` 及输出版本/摘要。Task Control 接受结果时校验该身份；成功事件不代表 Doris 数据集已发布。

失败事件仅携带受控 `failureCategory`、稳定 `safeErrorCode` 和可选的脱敏诊断摘要/受控诊断引用。不得携带凭证、原始报文正文、敏感个人信息、完整异常堆栈或未经筛选的第三方错误响应。具体引用格式、对象存储产品、TTL、加密与删除审批流程不由本 ADR 臆定，须由相应专项定义。

## 4. 不在本 ADR 冻结的事项

以下事项继续由部署、容量和运行验证决定，不得从示例或 Broker 默认值推断：

- Topic 首次创建时的生产分区数、副本数、最小同步副本等具体部署值。
- 消息保留时长、单分区容量及死信保留时长。
- Topic 创建后的分区数变更计划；由于首期四类 Topic 均承诺按 Key 保序，分区数、Key 字节编码或分区器不得在原 Topic 生命周期内直接改变。需要改变时，按新 Topic 主版本执行并行迁移/排空；不得把增加分区当作无影响的普通扩容。
- 生产环境 Kafka 集群拓扑、HA、RPO/RTO。
- 具体 Schema 文件、生产者/消费者代码和部署配置。
- 追踪后端选型及采样策略。

## 5. 影响与约束

- `platform-contracts` 成为平台公开事件 Schema 的版本化来源，不得放入服务私有实体。
- Topic 与事件目录必须登记生产者、消费者、Key、Schema 支持范围和变更记录。
- 任何改变服务所有权、Task Control 权威地位或 REST/Kafka 分工的方案，不由本 ADR 默许，必须另行评审。
- 本 ADR 获批不代表 Kafka 生产者、消费者、Topic 或 Schema 已经实现。

## 6. 验收条件

批准并进入实施前，至少满足：

1. 信封字段、Header 清单和时间语义在专项文档中一致；已定义单值 Header 的编码和出现次数规则明确。
2. 信封兼容规则与 Payload Schema 版本规则没有混淆。
3. 四个 Topic 的名称、生产者、消费者、Key、subject、Payload 最小字段与幂等身份在专项第 9.1 节定义，并与应用架构及 ADR-0004 一致。
4. 旧消费者忽略新增可选信封字段的测试方案明确。
5. 未支持 Schema 版本必须失败关闭，不提交 Offset、不静默降级。
6. Topic 的 Key UTF-8 编码、分区器和创建后的分区数保持稳定；任何改变都按新 Topic 主版本迁移，并验证同 Key 顺序边界。
7. 不将初始分区数、副本数、保留时长或 HA 参数伪装成已批准值。

## 7. 评审记录

- 当前状态：Accepted。
- 批准日期：2026-12-17。
- 评审结论：项目负责人明确批准按本 ADR 的事件契约目标实施 M1-02；实现按 M1-02A 至 M1-02D 分阶段交付，批准不代表代码能力已完成。
- 批准后更新专项文档、应用架构和文档索引；实现工作另行安排。
