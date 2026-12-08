# ADR-0003：Kafka 消息可靠性与消费治理

- **状态**：Proposed（待评审批准）
- **日期**：2026-12-08
- **决策范围**：消息投递语义、Outbox/Inbox、消费重试、死信、重放、消费组生命周期与 Schema 发布门禁
- **上位依据**：[应用架构](../architecture/02-application-architecture.md)、[部署架构](../architecture/03-deployment-architecture.md)
- **专项依据**：[事件契约与 Kafka 消息规范 V1.0](../architecture/04-event-contract-and-kafka.md)
- **相关决策**：[ADR-0002：平台事件契约与 Kafka 通信标准](ADR-0002-event-contract-and-kafka-standards.md)

## 1. 背景

Kafka 与服务自有 MySQL、Doris 是不同的持久化边界。生产者可能在数据库提交后、Kafka 确认前崩溃；消费者可能在业务事务提交后、Offset 提交前崩溃；死信转发也可能遇到 Broker 已接收但确认丢失的情况。

仅依赖进程内计数器、Kafka 当前在线成员或 Broker 幂等生产者，不能解决这些跨故障边界的问题。需要明确至少一次投递、持久化重试、死信身份、消费组生命周期和发布门禁。

## 2. 决策问题

1. 平台承诺何种投递语义？
2. 如何保证业务事务与事件发布/消费去重之间可恢复？
3. 普通消费重试和 DLT 转发如何分别计数与恢复？
4. 如何保证死信身份在缺失 eventId、Topic 重建和多消费组场景下仍然正确？
5. 如何避免暂停、离线或待退役消费组绕过 Schema 兼容门禁？

## 3. 提议决策

### 3.1 至少一次，不承诺跨存储 Exactly Once

- 平台采用至少一次投递、消费幂等和可追溯重放。
- MySQL 业务事务、Kafka 日志追加和 Doris 数据写入是独立持久化动作。
- 不承诺 MySQL、Kafka、Doris 之间的端到端 Exactly Once。
- Kafka Producer 幂等/事务能力只覆盖其 Broker 写入边界，不能替代业务 Outbox/Inbox 或 Doris 写入幂等。

### 3.2 Outbox

生产者在自己的本地数据库事务中同时提交业务状态和待发布事件。发布器在事务提交后发送 Kafka；收到 Broker 确认后才能把 Outbox 标为已发布。确认丢失允许重发同一 `eventId`，不得重新生成事件身份或改变原始事件时间。

Outbox 由事件生产者服务独立拥有，不跨服务共享表或事务。

### 3.3 Inbox 与 Offset

消费者关闭自动提交。消费者在自己的本地事务中完成 Inbox 去重记录和对应业务副作用，事务提交成功后才提交 Kafka Offset。Offset 提交失败导致重投时，Inbox 必须吸收重复。

需要进入 DLT 的记录，在 DLT Broker 确认和转发台账持久化完成前不得提交源 Offset。

### 3.4 普通消费重试台账

每个消费组在其所属服务自己的数据库中维护持久化重试台账。逻辑唯一身份：

`consumerGroupId + sourceClusterId + sourceTopicId + sourcePartition + sourceOffset`

台账至少记录已开始尝试数、处理状态、下一次允许尝试时间、首次失败时间、最近失败分类/稳定错误码、处理租约、租约持有者、单调递增的 `claimToken` 及更新时间。进程重启和分区重新分配不得清零已持久化次数。

每次领取或租约过期后的接管都必须原子递增 `claimToken`。处理实例携带领取时的 token；提交 Inbox、业务副作用和 `PROCESSED` 状态前，必须在同一业务事务中锁定台账行并校验 token 仍为当前值且状态为 `PROCESSING`。校验失败则整个业务事务回滚。接管事务递增 token 后，旧实例即使恢复也不能提交副作用。租约到期本身不改变 token；在新接管事务提交前，当前 token 持有者仍可完成提交。

首期提议：最多 5 次普通业务处理尝试（包含第一次）；第 5 次仍失败或租约失效、接管后仍无法证明处理成功时，转入 DLT，不启动第 6 次业务处理。两次尝试之间采用有上限退避，专项当前提议为 `min(30s, 1s × 2^(n-1))`。 5 次上限和退避公式是首期默认策略，必须集中配置并经故障注入/负载验证，不作为永久硬编码常量；保持有限次数、有界退避和分区顺序语义时，数值可通过工程参数评审调整。

处理租约使用消费组所属服务数据库的权威时钟。台账不可用、身份元数据无法解析、领取状态不确定或 token 校验失败时失败关闭：暂停对应分区、告警、不提交 Offset。此处的 `claimToken` 只用于消费处理实例接管，不是 Task Control 的 `fencingToken`。

### 3.5 DLT 身份与转发

Kafka 原始记录物理身份由 Cluster ID、Topic ID、Partition、Offset 组成；Topic ID 用于区分同名 Topic 删除重建前后的记录。

DLT 处置身份还必须包含消费组 ID，避免不同消费组对同一原始记录的独立失败处置互相去重。确定性标识提议为：

`dltRecordId = lowercaseHex(SHA-256(UTF-8(consumerGroupId + "/" + sourceClusterId + "/" + sourceTopicId + "/" + sourcePartition + "/" + sourceOffset)))`

平台 groupId 使用专项约定的受限小写 ASCII 字符集；Cluster ID/Topic ID 使用规范 UUID 文本；Partition/Offset 使用无前导零十进制文本，保证身份串无字段边界歧义。

DLT 记录保留原 Kafka Key、原始 Value 字节和全部原始 Header（包括重复 Header 与顺序），并增加专项定义的 `x-dp-dlt-*` 元数据 Header。不得将凭证、原始密钥或无界堆栈写入 DLT。

DLT 转发次数独立于普通业务处理尝试数。首期默认最多自动转发 5 次，次数和退避必须配置化并经故障注入验证，不得永久硬编码；超过上限时不提交源 Offset、不丢弃原记录，暂停对应分区并进入可审计人工处置。 DLT 转发领取使用独立持久化租约和单调递增 `dltClaimToken`；只有当前 token 持有者可以更新转发尝试状态或确认状态，租约接管后旧发布实例不得覆盖新状态。Broker 确认丢失允许物理重复，但相同逻辑处置必须使用相同 `dltRecordId`。DLT 消费者以该 ID 建立 Inbox 幂等约束。

### 3.6 消费组生命周期与发布门禁

消费组目录是发布治理权威登记，不等同于 Kafka 当前在线成员列表。每个消费组至少登记 groupId、Topic、所属服务、事件类型、已实现并测试通过的 Schema 版本、部署制品版本、生命周期状态和审计信息。

生命周期状态：

- `PROVISIONING`：已登记，尚未启用生产消费。
- `ACTIVE`：已启用生产消费。
- `PAUSED`：暂停消费或暂时没有在线成员，但仍可能恢复/重放。
- `DRAINING`：正在排空或迁移。
- `RETIRED`：已正式退役，groupId 永不复用。

所有非 `RETIRED` 消费组（包括 PAUSED、DRAINING）均纳入 Schema 发布门禁。Kafka 运行态出现未登记消费组，或登记与实际部署制品不一致时，阻断该 Topic 的新 Schema 发布。在线成员数为零、短期停机或删除 Offset 不构成退役。

### 3.7 重放与分区顺序

人工重放必须先记录操作者、时间、原因、原事件身份和来源位置，再重新发布。重放保持原事件身份与业务发生时间；纠正后的新事实使用新的 eventId 和 causationId。

同一分区的记录按顺序处理。业务处理未完成或 DLT 未确认时不得越过失败 Offset；阻塞限制在该记录所在分区。跨 Topic、跨 Key 和人工重放不承诺全局顺序。

## 4. 不在本 ADR 冻结的事项

- Outbox、Inbox、重试台账和 DLT 台账的具体 DDL、索引、分区、清理与保留期限。
- 消费租约的最终时长、监控阈值、告警路由和人工审批角色。
- Kafka 分区数、副本数、保留时长和生产 HA 参数。
- Doris 暂存、发布、回滚与数据集可见性协议。
- 实际生产者/消费者实现、压测和故障注入结果。

这些内容必须在工程基线、部署设计和专项验收中完成，不能由本 ADR 的 Proposed 状态推断已经交付。

## 5. 影响与约束

- 各服务只维护自己的 Outbox、Inbox 和消费重试台账，不跨服务共享数据库表。
- 消费者必须具备可恢复的持久化重试状态，禁止以内存计数器作为唯一重试依据。
- Schema 发布门禁必须读取登记与部署能力，不能只看 Kafka 当前在线成员。
- 不能通过手动提交 Offset、删除消费组或清空台账绕过可靠性规则。
- 普通业务处理重试、DLT 转发重试和 Task Control 的 attemptId 是三个不同概念，不得混用。

## 6. 验收条件

1. 生产者在 DB 提交后、Kafka 发送前崩溃，可由 Outbox 恢复发布且 eventId 不变。
2. Broker 已接收但确认丢失时，允许物理重复，消费者仍只产生一次逻辑副作用。
3. 消费者业务事务提交后、Offset 提交前崩溃，重投由 Inbox 吸收。
4. 普通重试次数、租约、`claimToken` 和下一次尝试时间在进程重启/分区重分配后保持；租约接管后旧 token 无法提交 Inbox 或业务副作用。
5. 第五次普通处理失败不启动第六次处理；DLT 转发次数独立计算。
6. DLT ID 在相同消费组和 Kafka 物理记录身份下稳定；不同消费组或 Topic 实例不同；缺失 eventId 不影响生成。
7. DLT 确认丢失导致物理重复时，逻辑处置幂等。
8. PAUSED/DRAINING 消费组仍阻断不兼容 Schema 发布；RETIRED groupId 不可复用。
9. 未登记消费组或制品能力不一致能够阻断发布。
10. DLT 无法确认时不提交源 Offset、不丢失原记录，且人工处置可审计。
11. DLT 租约接管后旧 `dltClaimToken` 无法覆盖当前转发状态；确认丢失造成的物理重复仍由 `dltRecordId` 幂等吸收。

## 7. 评审记录

- 当前状态：Proposed，尚未批准。
- 批准人、批准日期和评审结论：待项目负责人确认。
- 批准后再拆解 DDL、实现和故障注入测试；本 ADR 不代表代码已实现。
