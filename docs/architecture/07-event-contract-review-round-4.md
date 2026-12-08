# 事件契约第四轮专项审查记录

> 文档类型：架构审查记录 / 修订任务基线
> 状态：第四轮审查发现已记录 / 待修订 / 未批准 ADR / 未实现
> 审查分支：`docs/task-output-publication-protocol-round-1`
> 审查基线：事件契约第三轮修订及数据集发布协议 D1–D8 已确认版本
> 审查对象：[事件契约与 Kafka 消息规范](04-event-contract-and-kafka.md)、[任务执行结果与数据集发布协议](05-task-execution-and-data-publication.md)、[发布协议决策记录](06-publication-protocol-decision-record.md)
> 本文不创建 Topic、Schema、数据库表或运行代码；不把候选命名和建议参数视为批准契约。

## 1. 审查结论

**当前事件契约尚不具备批准 ADR 或进入生产实现的条件。**

第三轮已建立事件信封、Payload Schema 不可变版本、至少一次投递、Inbox/Outbox、DLT 持久化转发台账、fencingToken，以及数据集发布逻辑事件提议。但第四轮复审仍发现以下阻断问题：

1. 普通消费处理重试没有持久化计数和恢复协议，进程重启可能重置次数。
2. DLT 原始记录身份缺少 Kafka Cluster 与 Topic generation 身份，Topic 删除重建后存在身份碰撞风险。
3. 消费组门禁对“活跃组”和“已登记但离线组”的约束不一致，消费组注册、升级、退役和历史重放窗口尚无完整生命周期。
4. 数据集发布事件仍停留在逻辑事实名称，缺少可批准的 eventType、Topic、Payload 字段、幂等键和失败语义。
5. 信封自身的演进边界不够完整；Payload 的 schemaVersion 与信封结构版本必须明确分离或明确冻结规则。
6. 普通消费重试、DLT 转发重试、Task Control 的任务执行重试没有被严格定义为三个独立计数域。

因此，本轮结论为：**不通过，要求第四轮修订后重新审查。** 本结论不否定已确认的 D1–D8，也不改变 Task Control 的任务状态权威。

## 2. 审查范围与不变约束

本轮保留以下既有约束，不在事件契约审查中重新决策：

- Kafka 提供至少一次投递；消费者通过 Inbox/幂等记录实现重复安全，不承诺 MySQL、Kafka、Doris 之间端到端 Exactly Once。
- Task Control 是任务状态和执行权的唯一权威；Worker 仅报告执行尝试结果。
- 同一 task 的执行请求、执行结果使用 taskId 作为 Key，并通过 attemptId 与 fencingToken 识别执行权。
- Dataset Publication Registry 是 Platform Management 内独立逻辑模块；激活事件只能在 Registry 活动版本指针事务提交后通过 Outbox 发布。
- `dataset.version.activated` 是数据集激活的权威事实；Data Service 以 datasetId 顺序键和单调 datasetVersion 维护本地只读投影。
- D1–D8 已确认，但发布协议尚未形成正式批准 ADR；Doris 物理发布方案仍须先通过目标版本 POC。

## 3. 阻断问题与修订要求

### R4-01 普通消费重试必须持久化

**现状**

04 文档第 6.3 节规定一条业务记录最多处理 5 次，并定义指数退避；但没有明确要求普通处理重试次数、状态和下次重试时间持久化。DLT 转发重试已有持久化台账要求，普通处理重试却没有同等恢复约束。

**风险**

- 消费者重启、容器重建或分区重新分配后，重试计数可能归零。
- 同一失败记录可能被无限次重试，违背次数上限。
- 多实例接管同一分区时，可能并发处理或重复占用重试次数。
- 若只依赖内存暂停和定时器，进程故障后无法准确恢复重试状态。

**修订要求**

1. 为普通消费处理建立持久化 Retry Ledger，至少保存原始记录身份、eventId、处理状态、已消耗次数、下次允许尝试时间、首次/最近失败时间、错误分类和最后错误码。
2. 重试身份使用 Kafka 原始记录身份，不得只用 eventId；同一 eventId 可能因重放出现在不同物理记录位置。
3. Retry Ledger 必须支持并发领取/租约或等价互斥，防止分区重平衡后旧消费者与新消费者同时推进同一重试记录。
4. 进程重启或分区重新分配后，必须从持久化次数和 nextAttemptAt 恢复，不得重置。
5. 在原始记录处理成功或 DLT 转发确认之前，不得提交源 Offset 越过该记录；同分区后续记录不得越过未完成记录。
6. 明确重试次数是否包含首次处理，并将最大次数、退避上限和参数版本作为已批准的契约参数。当前“5 次”只能在持久化语义明确后才可批准。

### R4-02 DLT 原始记录身份必须包含 Kafka 集群和 Topic generation

**现状**

04 文档第 6.3 节使用 `sourceTopic + sourcePartition + sourceOffset + eventId` 生成稳定 dltRecordId。

**风险**

Topic 删除并重建后，Topic 名称、Partition 和 Offset 可能再次出现；若 eventId 也因数据恢复、错误重放或迁移而重复，旧、新物理记录可能被误认为同一条死信记录。

**修订要求**

1. 原始 Kafka 记录身份至少包含：Kafka Cluster ID、Topic ID（或等价不可复用的 Topic generation ID）、Topic 名称、Partition、Offset、eventId。
2. `dltRecordId` 必须由上述完整身份确定性生成；同一原始记录重投时保持不变，Topic 重建后的新记录必须得到不同身份。
3. DLT Payload 和持久化失败台账必须保留完整来源身份；Topic 名称仅作为可读字段，不能单独承担唯一性。
4. 如果目标 Kafka 版本/客户端无法稳定取得 Topic ID，必须定义受控 Topic generation 登记机制，并将创建/重建 Topic 的操作纳入审计和发布门禁；不能静默退回旧身份算法。

### R4-03 消费组注册、升级、退役和重放门禁必须形成闭环

**现状**

第 4 节和第 7.2 节主要检查活跃消费组；第 9.1 节又要求覆盖已登记但暂时离线、仍保留历史 Offset 的消费组。两者尚未形成统一的门禁定义。

**风险**

- 一个已登记但暂时离线的旧消费者，可能在恢复后读到新 Schema，而它并不支持该版本。
- 一个运行中的未登记消费组可能绕过静态支持矩阵。
- 仅按 Broker 当前活跃组判断，会漏掉保留历史 Offset 的组。
- 若没有明确退役规则，已不存在的消费组可能永久阻断发布；若过早解除门禁，又可能破坏历史重放能力。

**修订要求**

建立受版本控制的 Consumer Group Registry，至少登记：

- consumerGroupId、所属服务/部署单元、Topic、消费目的和责任人；
- 当前部署版本、支持的 eventType/schemaVersion 集合、支持的 Topic major；
- 生命周期状态、登记时间、最近确认时间；
- 历史 Offset/允许重放窗口、退役审批和审计记录。

门禁采用以下统一规则：

1. **生产者发布新 Schema 或启用新事件前**，所有已登记且仍处于有效生命周期的消费组必须声明支持目标版本；所有运行中但未登记的消费组必须阻断发布并告警。
2. 已登记但暂时离线的消费组，只要仍处于允许重放窗口或仍保留有效历史消费位置，就继续纳入门禁。
3. 消费组只有完成显式退役审批、确认不再消费且其历史重放窗口已关闭（或已按批准流程清理/迁移 Offset）后，才可从门禁集合中移除。
4. 不能仅凭“当前没有活跃成员”或 Broker 暂时查不到组，就自动视为已退役。
5. Schema 发布流水线必须核对受版本控制的登记数据与运行时 Broker 状态；两者不一致时失败关闭，不得猜测。
6. 明确 Topic 数据保留期、允许人工重放窗口与消费组退役窗口之间的关系；这些窗口未定义前，不能批准自动解除门禁。

建议生命周期：REGISTERED → ACTIVE / INACTIVE → DRAINING → RETIRED。状态转换必须有责任人、证据和审计；状态名称可在第四轮修订中调整，但不得省略离线和历史重放保护。

### R4-04 三类重试计数域必须分离

**现状**

当前文档同时规定普通消费记录处理最多 5 次、DLT 转发最多 5 次；Task Control 又依据执行结果决定是否创建新 attempt。三者可能被实现人员误认为同一个重试计数。

**修订要求**

明确三个独立机制：

| 重试域 | 所属责任方 | 计数对象 | 结束条件 | 不得混淆的事项 |
|---|---|---|---|---|
| 消费处理重试 | 当前事件消费者 | 一条 Kafka 原始记录身份 | 处理成功或进入 DLT | 不创建新的业务事件，不增加 Worker attempt |
| DLT 转发重试 | 当前事件消费者的 DLT 转发器 | 同一原始记录的 DLT 转发 | Broker 确认或转人工处置 | 不重新执行业务处理 |
| 任务执行重试 | Task Control | taskId 下的 attempt | 任务状态机成功、终结或取消 | 每次新 attempt 使用新 attemptId 和更大的 fencingToken |

每个计数器、状态存储、退避参数、审计记录和恢复机制必须独立。一个域耗尽不能自动重置或消耗另一个域的次数。

### R4-05 信封结构演进规则必须补全

**现状**

当前 `schemaVersion` 明确只描述 Payload；信封又规定未知字段必须忽略，并规定删除字段或改变既有字段含义时升级 Topic major。但新增信封必填字段、可选字段和信封结构版本的规则尚未完整定义。

**风险**

Payload Schema 版本不能识别信封结构版本；消费者无法仅凭 schemaVersion 判断必填信封字段集合。未来信封演进可能在不同消费者中出现不一致解释。

**修订要求**

第四轮必须在以下两种边界中明确选择一种，并写入 ADR：

- **固定信封方案**：冻结 Topic major 对应的信封字段集合；仅允许新增可忽略的可选字段，任何新增必填字段、字段删除、类型变化或语义变化都升级 Topic major。
- **显式信封版本方案**：增加独立 envelopeVersion，明确版本协商、兼容矩阵及消费者未知版本处理方式；Payload schemaVersion 仍只描述 Payload。

不允许把 Payload schemaVersion 同时解释为信封版本。还需明确当前 Java `PlatformEventEnvelope` 从 `source` 迁移为 `producer` 的发布边界：必须在第一条生产事件发布前完成，不能让同一 Topic 的消费者对字段含义各自猜测。

## 4. 数据集发布事件专项缺口

04 文档第 9.1 节目前只有三类逻辑事实，没有批准的 eventType、Topic、Schema、字段定义和消费组登记。该部分必须作为第四轮的独立修订项。

### R4-06 三类发布事件必须形成可审查的契约表

待收敛的逻辑事实：

| 逻辑事实 | 生产者 | 消费者 | 候选顺序键 | 契约必须明确的内容 |
|---|---|---|---|---|
| Output publication requested | Task Control | Worker Runtime（由内部 Output Publisher 处理） | taskId | publicationId、taskId、attemptId、fencingToken、授权范围、输出 Manifest 引用、幂等规则 |
| Output publication failed | Worker Runtime | Task Control | taskId | 仅表示 Registry 尚未 COMMITTED 前已确定失败；失败分类、是否可重试、授权身份；不确定超时不得伪装成确定失败 |
| Dataset version activated | Platform Management 内 Dataset Publication Registry | Task Control、Data Service | datasetId | datasetId、单调 datasetVersion、publicationId、eventId、已提交版本引用；它是激活权威事实 |

候选命名仅供审查，不是批准结果：

| 逻辑事实 | 候选 eventType | 候选 Topic |
|---|---|---|
| Output publication requested | `task.output-publication.requested` | `dp.task.output-publication-requested.v1` |
| Output publication failed | `task.output-publication.failed` | `dp.task.output-publication-failed.v1` |
| Dataset version activated | `dataset.version.activated` | `dp.dataset.version-activated.v1` |

第四轮需要核对候选命名符合本文命名规则，并逐一确认：

1. 一个逻辑事件是否只对应一个稳定 eventType；Topic major 与 Payload schemaVersion 如何独立演进。
2. Key 与 subject、Payload 中的身份字段必须一致；消费者必须校验三者身份。
3. requested 的重复投递不能重复授权或创建多个 publication；必须以 publicationId 等稳定业务幂等键约束。
4. failed 只表达确定失败。Registry 状态未知、请求超时或确认丢失时，必须先查 Registry 状态；不得错误发布失败事实。
5. activated 只能由 Registry 在活动指针和发布状态本地事务提交后，通过 Outbox 发布；Task Control 与 Data Service 不能自行生成或推断该事实。
6. Data Service 的 Inbox 去重、datasetVersion 单调投影、相同版本不同 publicationId 的一致性故障处理必须写入 Payload/消费契约。
7. 明确每个 Topic 的独立消费组、支持版本矩阵、分区数/副本数/保留期的待定责任和 DLT 归属。未批准的参数不得写成生产事实。

**特别审查：** Output Publisher 虽然是 Worker Runtime 内部组件，但它的发布请求是否必须经 Kafka 消费，还是由 Worker Runtime 内部任务执行器分派，需要与 05 协议中的授权、恢复和幂等流程一致。第四轮应明确唯一入口，避免同一 publication 同时经 REST 与 Kafka 重复触发。

## 5. 需要补充的契约与自动化门禁

第四轮修订应把下列检查列为进入 ADR 前的验收条件：

| 编号 | 检查 | 通过条件 |
|---|---|---|
| G1 | 事件目录完整性 | 每个逻辑事件有唯一 eventType、Topic、生产者、消费者、Key、Payload 责任方 |
| G2 | 信封契约 | 必填字段、Header 一致性、信封演进策略无歧义 |
| G3 | Schema 不可变 | 已发布版本不可原地修改；新版本有样例和迁移说明 |
| G4 | 消费组门禁 | 登记数据与运行时组状态核对；离线历史组不会被遗漏；未知组失败关闭 |
| G5 | 普通重试恢复 | 重试台账持久化；重启和分区重平衡不重置次数、不重复并发推进 |
| G6 | DLT 身份稳定 | Cluster ID + Topic generation + Partition + Offset + eventId 组成完整来源身份 |
| G7 | DLT 故障恢复 | Broker 确认丢失、台账写入失败、Offset 提交失败均有可恢复路径 |
| G8 | 发布事件权威性 | Registry Outbox 是 activated 唯一发布者；Task Control 和 Data Service 消费规则一致 |
| G9 | 分区顺序 | 同一分区不得越过未处理/未确认死信的记录；并发消费不破坏 Offset 连续性 |
| G10 | 敏感信息 | 信封、Payload、Header、DLT、错误日志均无凭证和无界敏感原文 |
| G11 | 端到端故障场景 | 至少覆盖消费者重启、分区重平衡、Topic 重建、离线消费组恢复、Schema 未知版本、DLT 确认丢失、Registry 状态未知等场景 |

## 6. 第四轮建议修订顺序

为避免一次性改动后无法定位语义冲突，按以下顺序推进：

1. 先修订普通重试与 DLT 原始身份（R4-01、R4-02、R4-04）。
2. 再统一 Consumer Group Registry 生命周期和发布门禁（R4-03）。
3. 确定信封演进规则（R4-05）。
4. 最后收敛数据集发布事件的 eventType、Topic、Key、Payload 和消费组矩阵（R4-06）。
5. 完成 04 与 05/06 的交叉一致性复核，形成事件契约 ADR 草案；ADR 未批准前不创建生产 Topic、Schema 或运行代码。

## 7. 当前明确不做的事情

- 不创建 Kafka Topic、Schema Registry 或 JSON Schema 文件。
- 不修改 `PlatformEventEnvelope` Java record。
- 不实现 Outbox、Inbox、Retry Ledger、DLT 或消费者。
- 不确定分区数、副本数、保留时长、RPO/RTO 等尚无容量依据的数值。
- 不修改 Doris 表模型或发布实现；Doris POC 仍是独立阻断门禁。
- 不把候选 eventType/Topic 名称视为批准契约。
- 不合并到 main。

## 8. 第四轮审查状态

| 项目 | 状态 |
|---|---|
| 第三轮事件契约内容读取 | 已完成 |
| 与 D1–D8 发布协议交叉核对 | 已完成 |
| 第四轮阻断问题识别 | 已完成 |
| 第四轮规范正文修订 | 进行中：04/05 第一版草案已同步；06 已核对，D1–D8 不变；待最终交叉复核与 ADR 草案 |
| 事件契约 ADR | 未创建 / 未批准 |
| Schema、Topic、代码实现 | 未开始 |

## 9. 版本记录

| 修订进展 | 状态 | 说明 |
|---|---|---|
| R4-01/02/04/05/06 第一版正文修订 | 已写入 04 草案 / 待复审 | 新增普通消费 Retry Ledger、完整 Kafka 原始记录身份、三类重试域、固定信封推荐策略及三类数据集发布候选契约；所有推荐仍待 ADR 批准 |
| 04 修订提交 | `0c38b8ffb009404d34aaf7c9cf3c82ec2e3856dd` | 更新 `04-event-contract-and-kafka.md`；仅文档草案 |
| 05 同步提交 | `ece424a3b236db9f8a0e763e740db9a37489dba7` | 对齐三类发布事件候选契约，并明确 Output Publisher 唯一 Kafka 触发入口；仅文档草案 |
| 审查记录进展提交 | `bae2a7b078a91708ab71eb57aaa188aa2ec1f175` | 更新本轮修订状态；未修改 D1–D8 决策记录 |
| 运行实现状态 | 未开始 | 未创建 Topic、Schema、表或运行代码；未执行自动化测试 |



| 版本 | 状态 | 说明 |
|---|---|---|
| R4 Review 0.1 | 审查发现 / 待修订 | 记录普通重试持久化、DLT 来源身份、消费组生命周期、信封演进和数据集发布事件契约缺口；不代表规范已批准 |
