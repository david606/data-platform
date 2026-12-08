# 数据集发布协议架构决策收敛记录

> 状态：D1–D8 已由架构负责人确认 / 待正式 ADR 归档 / 未实现 / 未实现
> 适用工程：`david606/data-platform`
> 关联提案：[任务执行结果与数据集发布协议](05-task-execution-and-data-publication.md)
> 对照基线：应用架构、总体架构、事件契约与 Kafka 规范
> 本文目的：记录架构负责人对 D1–D8 的确认结论及其必要协议约束。该确认作为上位架构同步依据；在正式 ADR 归档前，本文仍不是正式批准 ADR，也不代表相关能力已经实现。

## 1. 决策原则

1. 不新增首期微服务；先保持现有 Platform Management、Task Control、Worker Runtime、Data Service 部署边界。
2. 事务所有权按逻辑模块划分，不因同部署而跨模块直接访问数据表。
3. Registry 是数据集发布状态和活动版本指针的唯一权威，不负责 Doris 数据计算或物化。
4. Doris 保存不可变候选数据；发布控制状态和活动版本指针由 Registry 的事务数据库管理。不得假设 Doris 与 MySQL 之间存在跨库原子事务。
5. Kafka 负责发布事实传播，不替代 Registry 的权威状态，也不承担跨服务事务。
6. 任何未经目标 Doris 版本 POC 验证的物理能力，都只能标记为待验证，不得写成平台现有能力。

## 2. 已确认的 D1–D8 架构决策

| ID | 决策主题 | 已确认结论 | 理由 / 约束 | 状态 |
|---|---|---|---|---|
| D1 | Registry 逻辑归属 | 在 Platform Management 内设独立的 Dataset Publication Registry 逻辑模块；首期与 Platform Management 同部署 | 现有 Metadata 目录管理数据集、字段、表和血缘；发布 Registry 管理发布事务状态、CAS、撤销和活动版本指针。两者可协作，但不应混成同一职责或共享表 | 已确认 |
| D2 | Doris 输出发布模型 | attempt 隔离暂存 → 不可变候选版本 → Registry 激活指针；活动指针保存在 Registry 的事务数据库，不放在 Doris 中承担跨系统原子切换 | MySQL Registry 事务与 Doris 数据写入不可能天然构成同一事务；先保证候选输出不可见，再由唯一权威指针决定可见版本 | 已确认；物理方案待 POC |
| D3 | Data Service 可见性 | Data Service 通过 Registry 权威事件维护本地只读活动版本投影；接受有界监控的最终一致延迟，不承诺任务成功瞬间所有查询节点都已刷新 | 避免查询服务同步调用 Registry 形成每次查询的控制面依赖；投影必须有延迟指标、版本水位和重建能力。若未来需要 read-after-publish 强一致，另行设计显式可见性确认协议 | 已确认 |
| D4 | 同一 dataset 并发发布 | 使用 expectedDatasetVersion + Registry CAS；一个版本竞争窗口只允许一个 publication 成功，其余进入终态 CONFLICT | fencingToken 只保护同一 task 的执行权，不能用于跨 task 的 dataset 并发仲裁 | 已确认 |
| D5 | 取消与激活竞争 | Registry 对同一 publicationId 的 revoke/activate 串行裁决；REVOKED 与 COMMITTED 互斥且终态；COMMITTED 后取消不能撤销已发布版本 | Registry 是发布裁决唯一权威。Task Control 必须根据 Registry 最终状态收敛，不能先行把任务标记为已取消 | 已确认 |
| D6 | Doris 物理实现 | 先做目标 Doris 版本 POC，验证候选数据隔离、写入提交后可读、候选版本不可提前暴露、Registry 指针切换后的查询路径和故障恢复；通过后再冻结物理模型 | 不预设 Doris 的表模型、事务或视图能力足以实现跨存储原子发布 | 阻断实施 |
| D7 | Registry 模块边界 | 独立逻辑模块、独立表与迁移、Repository、内部 API、权限和指标；其他模块只能通过受控 API/事件交互，不得直接访问 Registry 表；首期不独立部署 | 保持模块所有权和事务边界清晰，避免同部署演变成共享数据库耦合 | 已确认 |
| D8 | Data Service 投影顺序 | Kafka 事件以 datasetId 为 Key；事件携带单调 datasetVersion、publicationId、eventId；消费者 Inbox 去重，只允许投影版本单调前进 | Kafka 分区内顺序与消费端版本校验共同防止重复、延迟和乱序事件使活动指针回退 | 已确认 |

## 3. 必须同时冻结的协议约束

以下不是新的部署单元，也不是独立 ADR；它们是 D1–D8 成立的必要条件。

### 3.1 跨服务恢复

- Task Control 接受执行结果、Inbox 去重记录、发布意图和 Outbox 必须在同一本地事务提交。
- Task Control 必须扫描并恢复未完成发布意图；不能依赖 Worker 再次发送结果事件才能恢复。
- Registry 按 publicationId 提供幂等 prepare、revoke、activate 和状态查询。
- 网络超时后，调用方先查询 Registry 最终状态，再决定重试或推进；不能把超时解释为请求未执行。
- revoke 先于 prepare 到达时，Registry 必须保存 REVOKED 墓碑，迟到 prepare 不得复活该 publicationId。

### 3.2 Doris 候选版本证明

- Manifest 是预期输出描述，不是物化完成证明。
- Output Publisher 必须生成与 publicationId、taskId、attemptId、fencingToken、Manifest 摘要和候选版本标识绑定的持久化 Materialization Receipt。
- Receipt 必须证明目标写入已提交，并通过 Data Service 将使用的查询路径验证候选数据可读；校验项至少包括数据范围、Schema/模型版本、行数和摘要。
- Registry 只接受与 PREPARED 授权一致的 Receipt 摘要和候选版本标识。
- Receipt 的可信验证方式、Doris 提交语义和不可见性必须通过目标环境 POC 验证。POC 未通过不得实现生产激活路径。

### 3.3 投影与可见性语义

- Data Service 的本地投影以 datasetId 为键，持久化当前 datasetVersion 和 publicationId。
- 事件版本大于当前投影版本时才推进；较旧版本忽略；相同版本且 publicationId 相同视为重复。
- 相同 datasetVersion 却出现不同 publicationId 属于一致性故障，必须告警并停止该 dataset 投影推进。
- 投影更新与 Inbox 去重在同一本地事务提交。
- 本建议接受短暂最终一致性：任务成功意味着 Registry 已提交活动版本，不代表所有 Data Service 实例已刷新。Data Service 必须暴露投影水位/延迟；是否允许查询旧版本由后续查询 SLA 决定，不能默默宣称强一致。

### 3.4 CAS 冲突处理

- CONFLICT 是原 publicationId 的终态，不得修改其 expectedDatasetVersion。
- 新 publicationId 不是自动重试许可。
- 重试前必须重新评估当前数据集版本、写入模式、数据范围、输入快照和 Manifest 语义。
- 只有证明候选输出对新版本仍然有效时才可复用；否则必须创建新 attempt 重新执行。

### 3.5 事件契约门禁

- 当前事件契约明确将 Platform Management 与 Data Service 排除在首期事件目录之外。因此在发布链路启用前，必须先扩展事件目录，登记 Registry 生产者、Task Control 与 Data Service 消费者、事件 Key、Schema、分区顺序和支持版本。
- 消费者支持矩阵必须覆盖已登记但暂时离线、仍保留历史 offset 的消费组，而不只是当前在线消费组。
- 未完成事件契约和消费组门禁前，不得启用 Registry 的 Kafka Outbox 发布。

## 4. 与现有架构文档的同步要求

D1–D8 已确认，以下权威文档按确认结论完成同步：

| 文档 | 需要同步的内容 |
|---|---|
| `01-overall-architecture.md` | 保持总体服务边界；如需增加 Registry 逻辑职责，只补充职责，不增加部署单元 |
| `02-application-architecture.md` | 明确 Platform Management 内 Registry 与 Metadata 目录的边界、API/事件方向，以及 Data Service 的投影职责 |
| `03-deployment-architecture.md` | 补充 Registry 事务存储、Doris 候选物化路径和故障边界；不新增部署单元 |
| `04-event-contract-and-kafka.md` | 扩展事件目录、生产者/消费者、Key、Schema、顺序、Outbox/Inbox、重试、DLT 与消费组发布门禁 |
| `05-task-execution-and-data-publication.md` | 将确认的 D1–D8 和跨服务约束固化为批准协议，保留 Doris POC 阻断项 |

## 5. 实施前置门禁

以下条件全部满足之前，不进入生产发布协议编码：

1. D1–D8 已获得架构负责人确认；本项已满足。
2. 01/02/03/04/05 权威文档完成一致性同步与交叉引用检查，并通过静态一致性复核。
3. 事件 Schema、Key、Topic/分区顺序和消费组支持矩阵通过独立契约审查。
4. Doris POC 证明候选版本不可提前暴露、可验证读取、活动指针切换和故障恢复行为。
5. Task Control/Registry 的恢复、取消、CAS 冲突、重复事件和乱序投影设计级测试用例通过评审。

本记录不代表上述门禁已通过，也不批准创建 Topic、数据库表、生产者/消费者或 Doris 物理对象。

## 6. 版本记录

| 版本 | 状态 | 说明 |
|---|---|---|
| V0.1 | 决策建议 / 待确认 | 将 V0.2 提案中的 D1–D8 收敛为明确建议，并补充逻辑模块边界、Registry 指针归属、跨服务恢复、物化证明和实施门禁 |
| V0.2 | D1–D8 已确认 / 未实现 | 记录架构负责人确认结论；正式 ADR 归档、事件契约审查、Doris POC 和设计测试仍未完成 |
