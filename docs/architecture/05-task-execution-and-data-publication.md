# 任务执行结果与数据集发布协议 V0.4

> 文档类型：架构专项提议稿
> 状态：D1–D8 架构方向已由架构负责人确认；本文为已确认决策的协议细化稿，尚未实现、尚未形成正式批准 ADR。Doris 物理方案仍受 POC 阻断。
> 适用工程：`david606/data-platform`
> 修订基线：`docs/event-contract-review-round-3`，commit `d014e8ee1d578e013cf9aea694e1ffd40430c5d4`
> 上位依据：[总体架构](01-overall-architecture.md)、[应用架构](02-application-architecture.md)、[事件契约与 Kafka 消息规范](04-event-contract-and-kafka.md)
> 维护责任：架构主题
> 目标：明确 Worker 执行完成、Task Control 接受结果、Doris 数据集发布和任务最终成功之间的边界。

## 1. 问题与设计结论

现有事件契约已经定义执行结果的 fencing 校验，并要求 Worker 输出先按 `taskId + attemptId` 隔离。但“Task Control 接受执行结果之后，谁有权把暂存数据变成对外可见数据”尚未定义。

本提议采用以下职责划分：

1. **Worker Runtime** 执行计算，将结果写入按 attempt 隔离的不可变暂存输出；不直接修改对外可见的数据集版本。
2. **Task Control** 是任务状态和执行权的唯一权威。它接受执行结果，签发一次性数据发布授权，并决定任务最终状态。
3. **Platform Management 内独立的 Dataset Publication Registry 逻辑模块**：维护数据集发布状态及活动版本指针；不执行 Doris 数据写入。该模块首期与 Platform Management 同部署，但不预设归属 Metadata 元数据目录模块；独立数据表、Repository、内部 API、迁移和运行指标。
4. **Worker Runtime 内的 Output Publisher** 使用 Task Control 授权，将已完成的暂存输出发布为一个不可变数据集版本，并请求 Registry 原子激活该版本。它是 Worker Runtime 的内部组件，不新增微服务。
5. **Data Service** 只查询 Registry 已激活的数据集版本，不读取未发布的 attempt 暂存输出。

该方案不新增独立部署单元。Dataset Publication Registry 明确归属 Platform Management 内独立逻辑模块，与 Metadata Catalog 分责；首期同部署但独立表、Repository、迁移、API、权限和指标。

## 2. 必须区分的四个事实

| 事实 | 含义 | 权威方 | 是否代表任务最终成功 |
|---|---|---|---|
| Execution completed | Worker 已完成本次计算，并形成完整暂存输出 | Worker（报告方） | 否 |
| Execution accepted | Task Control 校验并接受该 attempt 的执行结果 | Task Control | 否 |
| Dataset version activated | Registry 已原子切换数据集活动版本，Data Service 可按该版本查询 | Dataset Publication Registry | 否，仍需回报 Task Control |
| Task succeeded | Task Control 已确认数据发布完成，并完成任务状态迁移 | Task Control | 是 |

禁止把 Worker 的 `task.execution.succeeded` 直接解释为数据集已经对外可见，也禁止在数据集发布确认前将任务标记为最终成功。

## 3. 输出隔离与 Manifest

### 3.1 暂存输出约束

Worker 对每次执行尝试写入独立、不可变的暂存输出，逻辑身份至少包含：

`taskId + attemptId + outputId`

约束：

- 不同 attempt 不得写入同一个可见目标分区或覆盖同一暂存对象。
- 暂存数据写入完成后不得原位修改；修正数据必须生成新的输出身份。
- 暂存输出默认不可被 Data Service 查询，也不得被当作已发布数据集。
- Worker 不得自行更新活动数据集版本、发布指针或数据集可见状态。
- 任务失败、旧 attempt 或未被接受的输出只能留在隔离区，按保留和审计策略清理。

### 3.2 输出 Manifest

Worker 报告执行成功时，必须引用一个已完成且不可变的输出 Manifest。Manifest 至少描述：

- `taskId`、`attemptId`、`fencingToken`、`outputId`；
- 目标 dataset 标识及目标数据层（ODS/DWD/DIM/DWS/ADS）；
- Pipeline 标识和不可变版本；
- 暂存输出的 Doris 对象/表/分区或受控存储引用；
- 输出 Schema/模型版本；
- 数据范围或分区范围；
- 记录数、内容摘要或可验证校验信息；
- 写入完成标识、写入协议版本；
- 输入记录/批次的可追溯引用。

Manifest 是输出描述，不是发布授权。Task Control 必须校验 Manifest 的任务、attempt 和 fencing token 与执行结果完全一致；不能只信任 Worker 传入的目标表名或状态字段。

具体 Manifest 序列化格式、Doris 物理表和校验算法留待数据架构/Doris 专项定义。

### 3.3 候选版本物化证明

Manifest 描述预期输出；它本身不能证明 Doris 中的数据已经完整提交、可读或与声明的摘要一致。Output Publisher 在请求激活前，必须形成持久化的物化证明（Materialization Receipt），至少绑定：

- `publicationId`、`taskId`、`attemptId`、`fencingToken` 和 Manifest 摘要；
- 唯一且不可变的候选版本标识，以及对应 Doris 对象/表/分区引用；
- 实际物化完成标识、Schema/模型版本、数据范围、行数和校验摘要；
- Doris 写入提交确认及按目标查询路径验证候选数据可读的结果；
- 物化证明生成时间、协议版本和 Output Publisher 身份。

Registry 必须将该证明与 PREPARED 记录绑定，拒绝缺失证明、身份不匹配或候选版本标识不一致的激活请求。Registry 不因此承担 Doris 数据写入职责，也不假设它能独立验证 Doris 内部事务；证明的可信边界、可读性检查方式和 Doris 提交语义必须由真实 Doris POC 验证。POC 未通过前，不得把“候选版本已物化且可读”当作已具备的系统能力。

候选版本标识必须在物理层面隔离于活动版本；活动指针只能引用已验证的候选版本。不能以修改查询过滤条件或依赖 Worker 约定来代替物理隔离。

## 4. 发布授权与职责流程

### 4.1 逻辑流程

```mermaid
sequenceDiagram
    participant W as Worker Runtime
    participant K as Kafka
    participant T as Task Control
    participant M as Dataset Publication Registry
    participant D as Doris
    participant Q as Data Service

    W->>D: 写入 attempt 隔离的暂存输出
    W->>K: task.execution.succeeded + Manifest
    K->>T: 投递执行结果
    T->>T: Inbox 去重、锁定任务、校验 attempt/token
    T->>T: 接受执行结果，进入发布处理中
    T->>M: 准备 publicationId / 预期数据集版本
    M-->>T: 幂等准备确认
    T->>K: 发布数据集发布授权请求
    K->>W: 投递授权请求
    W->>D: 验证暂存输出并完成目标版本物化
    W->>W: 持久化候选版本物化证明
    W->>M: 请求激活数据集版本（携带授权、候选版本标识和证明摘要）
    M->>M: CAS 检查授权、fencingToken、预期版本
    M->>M: 同一事务更新活动版本指针并写入 Outbox
    M-->>W: 返回已激活 / 已激活过 / 冲突 / 已撤销
    M-->>K: 发布 dataset.version.activated
    K->>T: Task Control 消费权威激活事件
    T->>T: 校验 publicationId 并最终完成任务
    K->>Q: Data Service 更新活动版本投影
    Q->>D: 只查询已投影的活动版本
```

此图是目标协作流程，不是当前实现图。Topic 名称和具体 API 尚未批准。

### 4.2 分阶段规则

**阶段 A：Worker 暂存**

1. Worker 只写入当前 `taskId + attemptId` 对应的暂存命名空间。
2. 所有输出写入完成并通过本地完整性检查后，生成不可变 Manifest。
3. Worker 通过执行结果事件报告 Manifest 引用。
4. 该事件只表示执行侧完成，不表示 Task Control 已接受，更不表示数据已发布。

**阶段 B：Task Control 接受结果**

1. 按事件契约第 6.5 节校验 eventId、taskId、attemptId、fencingToken 和任务状态。
2. 在一个 Task Control 本地事务中记录 Inbox、接受的执行结果、Manifest 摘要和发布意图。
3. 状态进入“执行结果已接受/等待发布”这一逻辑阶段；具体状态名由 Task Control 状态机专项确定。
4. 创建稳定的 `publicationId`。同一个已接受结果的重投不得创建新的 publicationId。
5. Task Control 不因 Worker 报告成功就把任务标为最终成功。

**阶段 C：准备发布**

1. Task Control 向 Dataset Publication Registry 请求准备发布，携带 publicationId、taskId、attemptId、fencingToken、Manifest 摘要、目标 dataset 和预期活动版本。
2. Registry 持久化发布意图并返回幂等确认；相同 publicationId 和相同内容重复请求返回同一结果。
3. 相同 publicationId 若出现不同 Manifest 摘要、目标 dataset 或 token，必须拒绝并审计，不能覆盖原记录。
4. Registry 准备完成后，Task Control 才能通过 Outbox 发布授权请求。
5. Task Control 与 Registry 不共享数据库事务。Task Control 必须在本地事务中持久化发布意图及待推进阶段，并由恢复协调器扫描未完成意图；对 Registry 的 prepare、revoke 和状态查询均以 publicationId 为幂等键。超时后先查询 Registry 状态，再按持久化意图重试，不能依赖内存回调或仅靠 Worker 再次投递触发恢复。
6. Registry 必须支持按 publicationId 查询状态。相同 prepare 请求重试返回原记录；如果 Registry 已收到 revoke 墓碑，则迟到的 prepare 必须被拒绝。这样可以覆盖“取消请求先到、prepare 请求后到”的跨服务乱序。
7. Task Control 的恢复协调器不得仅凭本地“请求超时”推断 Registry 未执行；必须先查询，再决定重试或推进状态。

**阶段 D：物化并激活数据集版本**

1. Worker Runtime 的 Output Publisher **只通过 Kafka 消费 `task.output-publication.requested` 授权事件**启动发布，验证其引用的暂存 Manifest 与授权字段一致。REST 可用于状态查询/诊断，不得作为同一 publication 的第二个触发入口；该唯一入口与 04 第 9.1 节的候选契约一致，仍待事件契约 ADR 批准。
2. Output Publisher 将暂存输出物化为目标数据集的不可变候选版本；不得原位覆盖当前活动版本。
3. 完整性校验通过并持久化物化证明后，Output Publisher 向 Registry 请求激活该候选版本；激活请求必须携带候选版本标识和物化证明摘要。
4. Registry 在自己的事务中校验 publicationId 状态、taskId/attemptId/fencingToken、Manifest 摘要和预期活动版本，并通过 compare-and-swap（CAS）更新活动版本指针；同一事务写入发布确认 Outbox。
5. 只有 Registry 成功提交活动版本切换及 Outbox 记录，才表示数据集版本正式激活。
6. 已激活的 publicationId 重复请求必须返回原激活结果，不得再次产生版本切换副作用；Outbox 继续保证激活事件最终可投递。

**阶段 E：Task Control 最终完成**

1. Registry 在同一个本地事务中更新活动版本指针，并写入 `dataset.version.activated` Outbox 事件；不能先改指针、再靠内存异步发事件。
2. Task Control 订阅 Registry 发布的权威激活事件。事件必须包含 publicationId、taskId、attemptId、fencingToken、Manifest 摘要、datasetId 和已激活版本。
3. Task Control 校验事件与本地持久化发布意图完全一致后，在自己的本地事务中记录 Inbox、发布确认并完成任务最终状态迁移。Worker 的成功回报只能作为诊断通知，不能单独作为任务成功依据。
4. 若 Registry 已提交但 Outbox 尚未发布，Registry 发布器重启后继续发送同一 eventId；若 Task Control 消费后事务失败，Inbox 吸收重投。不能重新执行计算或创建新 publicationId。
5. Data Service 订阅同一权威激活事件并更新本地活动版本投影。事件以 datasetId 为逻辑顺序键，并携带单调递增的 datasetVersion、publicationId 和 eventId。Data Service 在本地事务中以 Inbox 去重，并仅在事件版本大于当前投影版本时推进指针；相同版本且 publicationId 相同视为重复，版本较旧的迟到事件不得回退指针；相同版本却对应不同 publicationId 属于一致性冲突，必须告警并停止该 dataset 的投影推进，不能自行择一。投影刷新延迟必须被观测。如果要求“任务成功即所有查询节点已可见”，还需要 Data Service 可见性确认协议，当前提议不作此承诺。

### 4.3 Registry 状态与调用身份

Registry 对每个 publicationId 至少维护以下单向状态：

- `PREPARED`：Task Control 已准备发布；候选版本尚未激活。
- `COMMITTED`：活动版本指针与激活 Outbox 已在同一事务提交；终态，不可回退。
- `REVOKED`：Task Control 撤销先于激活提交；终态，不可再激活。若 revoke 先于 prepare 到达，Registry 必须为该 publicationId 写入 REVOKED 墓碑，阻止迟到的 prepare 创建 PREPARED 记录。
- `CONFLICT`：预期数据集版本 CAS 失败；该发布意图终止，不能自动改写 expectedDatasetVersion。

`COMMITTED` 与 `REVOKED` 互斥。对同一 publicationId 的重复请求只能返回既有状态，不能让终态重新变成 PREPARED。

服务身份要求：

- 只有经认证的 Task Control 服务身份可以创建 PREPARED 记录或请求撤销。
- 只有经认证的 Worker Runtime 服务身份可以提交候选版本激活请求；请求中的 publicationId、taskId、attemptId、fencingToken、Manifest 摘要、datasetId 和 expectedDatasetVersion 必须与 Registry 已保存的 PREPARED 记录完全一致。
- Worker 不能仅凭 Kafka 消息自称拥有发布权；Registry 必须核对服务身份和持久化授权记录。
- Data Service 只能读取活动版本，不得创建、撤销或激活 publicationId。
- 服务间认证方式和凭证轮换由安全专项定义；未完成服务身份校验前，不得开放 Registry 写接口。

CAS 冲突后，原 publicationId 进入终态 CONFLICT，不能在原记录上改写 expectedDatasetVersion。若业务决定重新发布，Task Control 必须先重新评估数据集当前版本、写入模式、数据范围、输入快照和 Manifest 的适用性，再创建新的 publicationId 并重新 prepare。只有能够证明原候选输出对新版本仍然语义有效时才允许复用；无法证明、输入快照已变化或发布语义要求基于最新版本重算时，必须创建新 attempt 重新执行。禁止把“换 publicationId”当成自动重试策略。

## 5. 两层并发保护：Task Fencing 与 Dataset CAS

`fencingToken` 和数据集版本 CAS 保护不同的竞争面，不能相互替代。

| 机制 | 保护对象 | 解决的问题 |
|---|---|---|
| `fencingToken` | 同一个 task 的执行权 | 阻止旧 attempt 的结果或发布授权生效 |
| `publicationId` | 一次发布操作 | 防止同一发布操作重试时产生重复副作用 |
| `expectedDatasetVersion` + CAS | 同一 dataset 的活动版本 | 防止不同 task 并发发布时互相覆盖或丢失更新 |

注意：fencingToken 按 task 递增，不同 task 之间不能比较大小。因此不能用两个 task 的 fencingToken 决定哪个数据集版本更新。不同任务并发更新同一 dataset 时，必须通过 dataset 自己的版本号/代次做 CAS。

若 CAS 失败，发布操作不得覆盖当前版本。Task Control 应把它记录为明确的发布冲突，按数据集并发策略重新规划或人工处置；不得静默改用最新版本重试。

## 6. 取消、撤销与发布竞争

发布期间的取消必须与 Registry 激活操作串行化，不能只修改 Task Control 的任务状态。

建议规则：

1. Task Control 收到取消请求后，先停止签发新的发布授权，并向 Registry 请求撤销尚未提交的 publicationId。
2. Registry 在本地事务中对“撤销”和“激活”执行互斥状态迁移。
3. 若撤销先提交，后续激活必须拒绝；Task Control 可按取消状态收敛。
4. 若激活先提交，数据集版本已经可见；取消不能声称撤销了已发布数据。Task Control 必须以 Registry 的 COMMITTED 裁决为准，不能把任务迁移为已取消；应返回“发布已提交，取消太晚”或进入明确的补偿流程。
5. 已发布数据的回滚采用发布一个新的数据集版本/指针切换，不原位篡改历史版本。
6. Task Control 与 Registry 之间的请求必须使用稳定 publicationId 和幂等操作标识，以便故障恢复后查询最终裁决。

Task Control 在收到取消请求后，应先进入非终态的“取消处理中”逻辑阶段；只有确认 Registry 为 REVOKED，且不存在已提交激活，才可最终标记取消成功。若查询结果为 COMMITTED，必须按发布成功收敛；若状态暂不可确认，保持处理中并重试查询。具体状态名由 Task Control 状态机专项定义。

## 7. 故障恢复矩阵

| 故障窗口 | 持久化事实 | 恢复规则 | 对外可见性 |
|---|---|---|---|
| 暂存写入中 Worker 崩溃 | 部分 attempt 暂存对象 | attempt 失败/超时后隔离；新 attempt 使用新命名空间 | 不可见 |
| 暂存完成，结果事件未发布 | 完整 Manifest 可由 Worker 本地执行记录恢复 | Worker 重启后复用原 eventId/Manifest 重发；不能生成新事实覆盖旧输出 | 不可见 |
| Task Control 接受结果后崩溃 | 接受结果、Inbox、发布意图和 Outbox 同事务提交 | Outbox 重发同一 publicationId | 不可见 |
| Registry 准备成功，授权事件未发出 | Registry 有 PREPARED 记录，Task Control 有 Outbox | Task Control 重发 Outbox；Registry 幂等返回 | 不可见 |
| Doris 候选版本物化完成，Registry 激活前崩溃 | 候选版本与 Manifest 存在，Registry 未激活 | 重试校验后继续激活，或按受控清理策略回收候选版本 | 不可见 |
| Registry 激活成功，Worker 未收到响应 | Registry 已记录 COMMITTED 与活动版本 | Worker/Task Control 按 publicationId 查询；重复激活返回原结果 | 已可见 |
| Worker 在激活请求超时后报告失败 | Registry 可能已 COMMITTED，也可能仍为 PREPARED/REVOKED/CONFLICT | Task Control 必须先查询 Registry；COMMITTED 时等待/恢复激活事件并按成功收敛，只有确认未提交后才按失败策略处理 | 以 Registry 最终状态为准 |
| Registry 激活成功，但激活事件尚未送达 Task Control | Registry 已提交活动版本和 Outbox，Task Control 仍处于发布处理中 | Registry Outbox 重发同一 eventId；Task Control 不依赖 Worker 成功通知 | 已可见；任务状态暂时滞后 |
| Task Control 收到 Registry 激活事件但本地事务失败 | Registry 已提交，Task Control 未最终完成 | Registry Outbox 重投；Task Control Inbox 幂等收敛 | 已可见；任务状态暂时滞后 |
| 两个任务并发发布同一 dataset | 各自 publicationId 与 expectedDatasetVersion | 仅一个 CAS 成功；另一个显式冲突 | 只显示胜出的版本 |
| 旧 attempt 发布请求迟到 | Registry 保存的授权与 token 状态 | token 已撤销或 publication 已撤销时拒绝 | 不可见 |

任何恢复流程都不得通过“直接把任务状态改成成功”“手工更新活动指针”或“跳过 Manifest 校验”绕过协议。

## 8. 数据保留、清理与审计

- 活动数据集版本和历史版本必须可区分；已发布版本不可原位覆盖。
- 暂存输出、候选版本和失败 attempt 输出需要有保留期限、清理状态和审计记录。
- 只有确认不再被活动版本、回放任务、审计记录或其他数据集版本引用时，才允许清理底层数据。
- Registry 至少记录 publicationId、taskId、attemptId、fencingToken、Manifest 摘要、目标 dataset、预期版本、提交版本、状态、创建/提交时间和失败码。
- 清理失败不能影响活动版本；清理操作不得删除当前活动版本。
- 不在事件、日志或 Manifest 中保存明文凭证。

具体保留时长、Doris 表/分区布局和垃圾回收机制留待数据架构专项确定。

## 9. 与现有事件契约的关系

事件契约第四轮修订草案见 [04-event-contract-and-kafka.md 第 9.1 节](04-event-contract-and-kafka.md)。以下是与本协议对应的候选契约，名称、Topic、Schema 版本和运行参数仍待独立事件契约 ADR 批准；本节不将其视为已发布接口。

| 逻辑事实 | 候选 eventType | 候选 Topic | 方向 / Key | 本协议中的用途 |
|---|---|---|---|---|
| Output publication requested | `task.output-publication.requested` | `dp.task.output-publication-requested.v1` | Task Control → Worker Runtime；Key=`taskId` | 携带 publicationId、taskId、attemptId、fencingToken、授权范围、Manifest 引用和目标 dataset/CAS 基线，唯一触发 Output Publisher |
| Output publication failed | `task.output-publication.failed` | `dp.task.output-publication-failed.v1` | Worker Runtime → Task Control；Key=`taskId` | 只报告 Registry 尚未 COMMITTED 前已确定的失败；状态未知/超时必须先查询 Registry |
| Dataset version activated | `dataset.version.activated` | `dp.dataset.version-activated.v1` | Registry → Task Control、Data Service；Key=`datasetId` | Registry 活动指针与 COMMITTED 状态事务提交后的权威事实；Task Control 完成状态收敛，Data Service 推进只读投影 |

契约一致性约束：

1. `task.output-publication.requested` 的重复投递以 `publicationId` 幂等；相同 publicationId 必须绑定相同 taskId、attemptId、fencingToken、授权范围和 Manifest，不得重复授权或创建第二个 publication。
2. Output Publisher 的发布触发入口唯一为上述 Kafka 授权事件。Registry prepare/revoke/status query/activate 仍按本协议的内部服务 API 协作；这些 API 不得成为第二条“直接触发物化”的入口。
3. `task.output-publication.failed` 只能表示已确定失败。Worker/Output Publisher 遇到超时、响应丢失或 Registry 状态未知时，先按 publicationId 查询 Registry；若为 COMMITTED，不得发布 failed 事件。
4. `dataset.version.activated` 只能由 Registry 在活动指针和 COMMITTED 状态本地事务提交后经 Outbox 发布。Worker 成功响应不能替代该事实。
5. Task Control 与 Data Service 各自独立消费 activated 事件并在本地事务中完成 Inbox 去重；Data Service 以 datasetId 为 Key，按单调 datasetVersion 推进，旧版本不得回退，相同版本不同 publicationId 必须告警并停止该 dataset 投影推进。
6. 三个候选 Topic 各自使用独立消费组，并登记在 Consumer Group Registry。门禁覆盖活跃组、离线但仍有历史重放权的组和 DRAINING 组；未知运行组或登记与 Broker 状态不一致时失败关闭。
7. 分区数、副本数、保留期、DLT 保留期和 Payload schemaVersion 不在本稿冻结，须与 04 的事件契约 ADR 一并批准。

事件契约、Schema、Key、Topic/分区、消费组支持矩阵和 ADR 审查完成前，不得启用 Registry 对应 Outbox 发布。Task Control 接受执行结果与发布授权的关系、发布成功后的最终状态迁移，仍由 Task Control 状态机专项定义；本稿不代替该状态机。

## 10. 已确认的架构决策（D1–D8）

以下决策已由架构负责人确认，作为 01/02/03/04/05 文档同步依据。确认的是逻辑架构与协议边界，不代表物理 Doris 方案、事件契约细节或实现门禁已经通过。

| 编号 | 决策主题 | 已确认结论 | 后续约束 |
|---|---|---|---|
| D1 | Registry 逻辑归属 | Platform Management 内独立逻辑模块；与 Metadata Catalog 分责，首期同部署 | Registry 独占发布事务状态与活动版本指针；不新增微服务 |
| D2 | Doris 输出发布模型 | attempt 隔离暂存 → 不可变候选版本 → Registry 活动指针 CAS | 物理实现必须通过目标 Doris 版本 POC；禁止 Worker 直接覆盖可见数据 |
| D3 | Data Service 可见性 | 消费 Registry 权威激活事件，维护本地只读活动版本投影；接受可观测的短暂最终一致性 | 任务成功表示 Registry 已提交，不代表所有查询实例已刷新 |
| D4 | 同一 dataset 并发发布 | expectedDatasetVersion + Registry CAS；失败方进入 CONFLICT | fencingToken 不承担跨 task dataset 仲裁 |
| D5 | 发布授权撤销 | Registry 对 revoke/activate 串行裁决；REVOKED 与 COMMITTED 互斥终态 | COMMITTED 后取消不能撤销已发布版本 |
| D6 | Doris 物理实现 | 目标 Doris 版本 POC 验证候选隔离、提交后可读、未激活不可见、激活查询路径与故障恢复 | POC 是生产发布实现的阻断门禁，未通过不得冻结物理模型 |
| D7 | Registry 模块边界 | 独立表、Repository、内部 API、迁移、权限和运行指标；其他模块只能通过 API/事件交互 | 首期同部署，不独立部署；不得跨模块直访表 |
| D8 | Data Service 投影顺序 | Kafka Key=datasetId；事件携带单调 datasetVersion、publicationId、eventId；Inbox 去重并只允许版本前进 | 相同版本不同 publicationId 告警并停止该 dataset 投影推进 |

## 11. 实施前验收场景

进入代码实现前，至少需要通过设计级测试用例和 Doris POC：

1. 同一 Worker 执行成功事件重复投递，不产生第二个 publicationId。
2. 旧 attempt 的结果或发布请求在 token 撤销后到达，不能激活数据集版本。
3. Task Control 接受结果后重启，仍能恢复同一发布意图。
4. Registry 激活成功但响应丢失，重试能识别同一 publicationId 已提交。
5. 两个 task 基于同一 expectedDatasetVersion 并发发布，只能有一个 CAS 成功。
6. 取消与激活并发时，只有 Registry 串行化后的一个结果生效。
7. Worker 在 Doris 候选版本物化完成后崩溃，恢复不能让未激活版本暴露。
8. 活动版本切换后，Data Service 不返回未激活候选版本。
9. 已发布版本不可原位修改；回滚通过新版本完成。
10. Doris 或 Registry 不可用时，任务保持发布处理中/明确失败状态，不能误报最终成功。
11. prepare/revoke 跨服务乱序时，Registry 的 REVOKED 墓碑阻止迟到 prepare 复活 publicationId。
12. Data Service 收到重复、乱序和旧 datasetVersion 事件时，活动版本投影保持单调，不回退；同版本冲突必须告警并停止推进。
13. 激活请求响应丢失后 Worker 报告失败，Task Control 先查询 Registry 并按 COMMITTED 最终状态收敛。

本提议不声称上述场景已通过测试。Doris POC 必须针对仓库实际选定的 Doris 版本与目标表模型执行。

## 12. 与其他文档的同步要求

D1–D8 已确认，01/02/03/04/05 已按决策方向完成同步；后续仍需维护以下专项细化：

- [总体架构](01-overall-architecture.md)：数据流图应区分执行完成、Task Control 接受结果和数据集发布。
- [应用架构](02-application-architecture.md)：明确 Dataset Publication Registry、Metadata 目录、Worker Output Publisher、Data Service 的职责和通信方向。
- [发布协议决策收敛记录](06-publication-protocol-decision-record.md)：D1–D8 决策建议与实施前置门禁。
- [部署架构](03-deployment-architecture.md)：补充 Metadata 与 Doris 的发布路径和故障边界，不增加未批准的部署单元。
- [事件契约](04-event-contract-and-kafka.md)：补充发布授权/结果事件、Schema、重试和 DLT 规则。
- Task Control 状态机专项：定义执行结果接受、发布中、最终成功、取消和冲突迁移。
- 后续数据架构/Doris 专项：定义 Manifest、物理暂存、候选版本、活动指针、清理和恢复实现。

文档同步不等于实现授权。正式 ADR、事件契约审查、Doris POC 和设计级测试用例评审全部完成前，不得开始生产发布协议编码。

## 13. 版本记录

| 版本 | 状态 | 说明 |
|---|---|---|
| V0.1 | 提议 / 未实现 / 待评审 | 首次明确 Worker 暂存、Task Control 授权、Metadata 发布登记、Doris 候选版本和最终任务成功之间的协作边界 |
| V0.2 | 提议 / 未实现 / 待评审 | 补充跨服务恢复与 revoke 墓碑、Doris 物化证明、Data Service 单调投影、CAS 冲突重评估和取消/激活最终裁决 |
| V0.3 | 历史提议 / 未实现 | 将 Registry 调整为 Platform Management 内独立逻辑模块，不再预设归属 Metadata 目录；关联 D1–D8 决策收敛记录 |
| V0.4 | D1–D8 已确认 / 未实现 | 固化架构负责人确认的逻辑决策；同步总体、应用、部署和事件契约文档；Doris POC 仍阻断物理实现 |
| V0.5 | D1–D8 已确认；事件契约第四轮草案待复审 / 未实现 | 对齐 04 第四轮三类发布事件候选契约，明确 Output Publisher 仅由 Kafka 授权事件触发；不批准 Topic、Schema 或实现 |
