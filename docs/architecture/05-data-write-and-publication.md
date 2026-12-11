# 数据写入与数据集发布架构专项 V1.0

> 文档类型：架构专项提议  
> 状态：Proposed（待评审；未实现）  
> 适用工程：`david606/data-platform`  
> 上位依据：[总体架构](01-overall-architecture.md)、[应用架构](02-application-architecture.md)、[部署架构](03-deployment-architecture.md)  
> 相关契约：[事件契约与 Kafka 消息规范](04-event-contract-and-kafka.md)  
> 相关决策：[ADR-0004：任务执行权与结果裁决](../decisions/ADR-0004-task-execution-authority-and-result-fencing.md)、[ADR-0005：数据集写入与发布协议](../decisions/ADR-0005-dataset-write-and-publication-protocol.md)

本文定义 Worker 结果如何成为可查询的数据集版本，以及如何阻止部分写入、重复写入和过期 attempt 污染正式数据。它是逻辑协议提议，不代表 Doris 的具体事务、DDL、分区替换或原子切换能力已经验证。

## 1. 目标与非目标

### 1.1 目标

1. 让 ODS、DWD、DIM、DWS、ADS 的写入具有统一的任务身份、数据版本和发布边界。
2. 将执行完成、结果接受、数据集发布和数据可见明确拆分。
3. 支持幂等重试、失败恢复、迟到 attempt 隔离、审计和受控回滚。
4. 让读者只能看到已发布且通过校验的数据集版本，不看到临时或部分结果。
5. 为 Doris 首期实现建立稳定契约，同时不把 Doris 专有操作泄漏到 Worker 的业务处理逻辑。

### 1.2 非目标

- 本文不定义各业务域订单、支付、退款的最终物理表 DDL。
- 本文不冻结 Doris 版本、表模型、分桶、分区、排序键、副本数或资源组。
- 本文不宣称 Doris 的事务或元数据操作天然提供跨多表原子提交。
- 本文不替代 Task Control 状态机、Kafka Outbox/Inbox、Pipeline 版本治理和数据质量规则专项。
- 本文不在首期引入 HDFS/Hive、Flink/Spark 或通用多引擎执行框架。

## 2. 核心概念与身份

| 概念 | 含义 | 约束 |
|---|---|---|
| Dataset | 稳定的数据集逻辑身份，例如某层某主题的数据集 | 不等同于 Doris 表名 |
| Dataset Version | 某次成功发布的不可变数据集版本 | 发布后内容不可原位修改 |
| Write Intent | 对目标 Dataset 的一次写入意图 | 绑定任务和输入/代码版本 |
| Write Attempt | 某个 Task attempt 对应的物理写入尝试 | 与 `taskId + attemptId + fencingToken` 绑定 |
| Output Manifest | 描述本次写入产生的对象、范围、摘要和统计的不可变清单 | 是发布校验的依据，不是发布凭证 |
| Validation Result | 对 Manifest 和数据内容执行校验的不可变结论 | 必须记录规则版本与结果 |
| Publication Record | Dataset Version 被正式设为可见的持久化记录 | 只有发布权威可以创建 |
| Published Pointer | 某 Dataset 当前对读者可见的版本指针 | 更新必须具备原子可见语义 |

业务主键、Task 执行身份、物理写入身份和数据集版本是不同层次，不得互相替代。

## 3. 架构职责与权威边界

### 3.1 职责分工提议

- **Task Control**：唯一管理 task/attempt 执行权；决定当前有效 attempt；接受 Worker 执行结论。它不直接把 Doris 数据标记为已发布。
- **Worker Runtime**：按执行授权写入隔离的暂存目标，生成 Output Manifest 和必要统计；不得自行修改正式数据集的可见版本。
- **Dataset Publication Control**：负责写入意图登记、Manifest 校验、发布状态、Dataset Version、Published Pointer 和回滚记录。提议首期归属 U03 Platform Management 部署单元，作为独立模块实现，不新增微服务；它拥有发布控制状态的唯一写入权威，与同部署单元中的 Metadata 模块保持独立数据访问边界。
- **Metadata Service 模块**：只维护 Dataset、字段、层级、所有者和血缘等目录元数据；不持有 Published Pointer 写权限。
- **Data Service**：只读取发布控制模块公开契约确认的 Dataset Version；查询开始时固定版本并据此访问 Doris，不查询暂存目标，也不自行推断最新成功 attempt。
- **Doris Adapter**：封装 Doris 暂存写入、数据读取校验、物理清理及经过验证的发布操作；不持有任务执行权。


### 3.2 唯一权威规则

1. Task Control 是执行权和任务状态唯一权威。
2. Dataset Publication Control 是数据集发布状态和可见版本唯一权威。
3. Doris 中存在数据，不等于数据已发布。
4. Worker 报告成功，不等于 Task Control 已接受结果。
5. Task Control 接受执行结果，不等于 Dataset Publication Control 已发布数据。
6. Data Service 不得根据 Doris 中“最新时间”“最大分区”或“最大版本号”自行选择可见版本。

本专项提议首期发布权威归属 U03 Platform Management 内的 Dataset Publication Control；其具体数据库表结构、Schema、部署资源及 Published Pointer 的物理持久化位置仍待实现设计确定。无论物理存储如何安排，必须只有该模块拥有发布状态的写权限。

## 4. 端到端写入与发布流程

```mermaid
flowchart TD
  A[Task Control 授予 attempt 与 fencingToken] --> B[Worker 创建隔离写入目标]
  B --> C[Worker 写入 Doris 暂存数据]
  C --> D[生成不可变 Output Manifest]
  D --> E[Worker 报告 task.execution.succeeded]
  E --> F[Task Control 校验并接受执行结果]
  F --> G[发布控制能力登记待验证结果]
  G --> H[Manifest 与数据质量校验]
  H --> I{校验通过且 attempt 仍有效?}
  I -- 否 --> J[拒绝发布并记录原因]
  I -- 是 --> K[生成候选 Dataset Version]
  K --> L[原子更新 Published Pointer]
  L --> M[Data Service 读取新版本]
```

流程约束：

1. 写入目标必须在执行前或首次写入时与 `taskId + attemptId + fencingToken` 绑定。
2. Worker 写入过程中不得让读者访问暂存目标。
3. Manifest 完成后不可原位修改；补充或纠正必须生成新版本并保留关联。
4. Task Control 接受结果后，发布控制能力仍需重新校验当前 attempt 身份和发布前置条件。
5. 发布指针更新是可见性切换点；切换前读者看到旧版本，切换后新查询看到新版本。
6. 如果底层 Doris 操作无法提供满足要求的原子可见性语义，则由发布控制层的版本指针/查询解析协议实现；不能用“先删旧数据、再写新数据”冒充原子发布。

## 5. 写入隔离与幂等

### 5.1 写入命名空间

暂存写入的隔离身份至少包含：

- `datasetId`
- `taskId`
- `attemptId`
- `fencingToken`
- `pipelineId` 与不可变 `pipelineVersion`
- 输入清单版本/摘要
- 目标层与目标逻辑数据集

物理表名、分区名或临时对象路径由 Doris Adapter 根据平台生成规则映射，不由外部 Payload 任意指定。不得把可变的共享正式表当作不同 attempt 的写入隔离区。

### 5.2 重复执行与重试

- 同一 `taskId + attemptId` 的消息重复投递不得启动第二份逻辑执行。
- 同一 attempt 的物理写入重试必须使用稳定的写入身份，并能识别已完成的写入单元；不能简单追加造成重复事实。
- 新 attempt 必须使用独立写入命名空间，即使它处理相同输入。
- 旧 attempt 的写入可以保留用于审计或清理，但永远不能成为当前可发布版本。
- 若 Doris 端无法原子验证 fencingToken，则 Worker 只能写隔离区；最终发布必须经过发布控制能力二次校验，旧 attempt 不得直接触碰正式可见目标。

### 5.3 数据写入幂等策略

具体幂等键必须由数据域模型定义，不能一律假设订单号唯一。建议按数据集声明：
- 业务自然键/来源主键；
- 数据粒度与唯一性范围；
- 同一业务事实的修订/冲正语义；
- 写入模式（全量快照、分区替换、增量追加、Upsert 等）；
- 重复记录处理规则；
- 删除/撤销事实的表达方式。

这些规则属于 Dataset Contract，必须随 Dataset Version 和 Pipeline 版本可追溯。

## 6. Output Manifest 契约

Output Manifest 是 Worker 对输出结果的可验证描述。首期建议采用平台自有版本化 JSON 契约，具体 Schema 在实施前单独落地。

Manifest 至少包含：

| 字段 | 含义 |
|---|---|
| `manifestId` | 全局唯一且不可变的清单标识 |
| `manifestVersion` | Manifest Schema 版本 |
| `datasetId` | 目标逻辑数据集 |
| `taskId`、`attemptId`、`fencingToken` | 执行身份 |
| `pipelineId`、`pipelineVersion` | 处理定义版本 |
| `inputManifestRef` | 不可变输入清单引用 |
| `schemaVersion` | 输出数据契约版本 |
| `writeMode` | 写入语义 |
| `objects[]` | 暂存对象/表分区/数据片段引用及其版本 |
| `rowCount` | 记录数及统计口径 |
| `contentDigest` | 对确定性内容清单计算的摘要 |
| `createdAt` | Manifest 持久化时间 |
| `producerVersion` | Worker/写入器构建版本 |

Manifest 中的物理引用必须是受控逻辑引用，不包含凭证、签名 URL 或任意可执行 SQL。对象必须可定位、可校验且不可原位覆盖。

如果输出涉及多个目标表或多个数据集，Manifest 必须描述完整成员集合和依赖关系；不能只报告其中一个表成功就宣称整批成功。

## 7. 发布前验证门禁

发布控制能力至少执行以下校验：

1. **身份校验**：Manifest 的 task/attempt/fencingToken 与 Task Control 当前已接受结果一致。
2. **目标校验**：Dataset、目标层、Schema 和写入模式与任务授权一致。
3. **完整性校验**：Manifest 引用的所有对象均存在，版本和摘要匹配。
4. **计数校验**：实际行数与 Manifest 声明一致；统计口径明确。
5. **结构校验**：列、类型、空值约束和 Schema 版本满足 Dataset Contract。
6. **质量校验**：执行已配置的必需质量规则；规则及阈值版本可追溯。
7. **重复/冲突校验**：业务键重复、来源身份冲突和跨批次覆盖满足数据集策略。
8. **依赖校验**：多表/多层输出所需的全部成员均准备完成。
9. **并发校验**：候选版本基于的当前 Published Pointer 未发生未经处理的变化。
10. **权限校验**：写入身份仅能写授权目标，发布身份仅能发布已授权 Dataset。

任何必需校验失败都不得更新 Published Pointer。校验失败应形成持久化结果，包含规则版本、失败类别和安全诊断引用；不把敏感原始内容写入事件或普通日志。

## 8. 数据集版本与原子可见性

### 8.1 版本模型

每次发布创建新的不可变 Dataset Version。版本记录至少关联：
- Dataset 身份；
- Publication ID / Dataset Version；
- Output Manifest；
- task/attempt/fencingToken；
- Pipeline 与 Schema 版本；
- 输入清单版本；
- 验证结果；
- 发布操作者/发布来源及时间；
- 前一已发布版本。

版本号的具体生成方式（单调序号、UUID 或其他）由发布控制实现决定，但必须唯一、可排序或可比较，并可审计。

### 8.2 发布指针

Published Pointer 表示某个 Dataset 当前可见的 Dataset Version。其更新必须具备比较并交换（CAS）或等价并发控制：

- 发布请求声明预期的前一版本；
- 发布事务验证当前指针仍等于预期版本；
- 验证成功后一次性提交新版本指针与 Publication Record；
- 并发候选发布只能按明确策略串行化；冲突者重新验证或终止，不能静默覆盖；
- 指针更新前不得清理旧版本；
- 指针更新失败不得把候选版本标记为已发布。

### 8.3 查询快照

Data Service 开始一次查询时，应解析并固定本次查询使用的 Dataset Version，避免查询过程中指针变化导致跨版本读取。多 Dataset 查询如要求一致性，必须声明共享发布批次/快照边界；否则只能承诺每个 Dataset 独立版本一致，不得暗示跨数据集全局原子性。

首期禁止业务消费者直接读取暂存表或通过“最新分区”绕过 Published Pointer。若确需 BI 工具直连 Doris，必须另行设计可见性隔离和权限边界，保证直连无法读取未发布对象。

## 9. 回滚、重跑与清理

- 回滚是将 Published Pointer 指向一个仍然有效且通过校验的历史 Dataset Version，不是覆盖历史数据。
- 回滚必须记录原因、操作者、前后版本、审批/授权信息和时间。
- 回滚后新查询使用回滚后的指针；已经开始且固定旧版本的查询可按查询快照策略完成。
- 重跑产生新的 attempt 和新的暂存写入身份；不得复用旧 attempt 的输出目录。
- 历史 Manifest、Publication Record 和审计记录按保留策略保存。
- 未发布暂存数据只有在确认不再被运行中 attempt、重试、审计或调查引用后才可清理。
- 清理任务必须具备 dry-run、批次上限、可观测指标和审计记录；不能根据简单时间阈值删除仍被引用的数据。

## 10. 失败场景与预期行为

| 场景 | 必须行为 |
|---|---|
| Worker 写入中断 | 该 attempt 保持未完成/失败，不产生可见版本 |
| Manifest 已生成但结果事件未送达 | 通过可靠事件机制重投；不得重复生成不同逻辑结果 |
| Task Control 拒绝旧 fencingToken | 输出隔离保留或待清理，禁止发布 |
| 校验期间出现新 attempt | 发布前重新校验执行身份；旧 attempt 终止发布 |
| Doris 部分写入 | 只留在暂存区；校验不通过不得切换指针 |
| 发布请求响应丢失 | 通过 Publication ID 幂等查询最终状态，不能盲目创建第二个版本 |
| 指针更新并发冲突 | CAS/等价控制拒绝其中一个候选，重新评估 |
| 指针已切换但后续通知失败 | 以持久化 Publication Record/Pointer 为事实源，可靠重试通知 |
| 回滚 | 指针切回已验证历史版本，保留原发布记录 |
| 清理任务误遇仍被引用对象 | 依赖引用检查阻止删除并产生审计 |

## 11. 首期实施边界

首期只实现足以闭环的最小能力：

1. Dataset 和 Dataset Contract 的最小登记。
2. Write Intent 与 task/attempt/fencingToken 绑定。
3. Doris 暂存目标隔离及稳定写入身份。
4. 版本化 Output Manifest。
5. 发布前身份、完整性、结构和必要质量校验。
6. Dataset Version 与唯一 Published Pointer。
7. Data Service 只查询已发布版本。
8. 基于 Publication ID 的幂等发布、状态查询和历史版本回滚。
9. 暂存数据清理与发布审计。

首期暂不建设复杂多租户数据共享、跨集群复制、通用多引擎提交协议或自动化多层 DAG 发布平台。

## 12. 必须验证的 Doris 能力

在冻结物理方案前，通过目标 Doris 版本和实际部署形态进行验证，不从产品名称或其他版本行为推断：

- 暂存表/分区写入与查询隔离；
- 写入完成信号、可见性及并发查询行为；
- 目标写入模式的重复执行和失败恢复语义；
- 多表/多分区发布是否能满足所需原子性；若不能，确认由查询层版本指针实现；
- 版本切换时读者是否可能观察到混合状态；
- 旧版本保留、回滚和并发发布冲突；
- 大批量写入时校验成本、发布延迟和资源隔离；
- 清理过程对查询、写入和历史版本的影响。

验证必须形成可重复的测试方案、结果和环境版本记录。验证未通过的能力不得写成已支持。

## 13. 与其他文档的关系

| 文档 | 边界 |
|---|---|
| 总体架构 | 确定 Doris 是首期 OLAP，定义 ODS/DWD/DIM/DWS/ADS 分层方向 |
| 应用架构 | 确定 Task Control 与 Worker 的服务职责和消息协作 |
| Kafka 专项 | 定义事件信封、消息可靠性、输出引用与执行成功事件 |
| ADR-0004 | 唯一决定 task/attempt/fencingToken 执行权及结果接受 |
| 本专项 | 定义执行结果如何经过验证成为可见 Dataset Version |
| 数据模型专项 | 定义各业务数据集的粒度、主键、字段、质量规则与物理模型 |
| 部署架构 | 定义 Doris 部署、网络、资源、备份与运维环境 |

## 14. 已收敛的首期方案与待验证事项

### 14.1 首期方案（仍待 ADR 正式批准）

1. Dataset Publication Control 首期归属 U03 Platform Management 部署单元，作为独立模块，不新增微服务；它是发布状态、Dataset Version、Publication Record 和 Published Pointer 的唯一写入权威。
2. Metadata 模块只维护目录元数据；Data Service 通过公开契约解析 Published Pointer，并在查询开始时固定 Dataset Version。
3. 首期受治理数据集通过 Data Service 对外查询；BI/报表客户端不得默认绕过 Data Service 直连 Doris。
4. 发布原子单位为一个逻辑 Dataset Version。一个 Dataset 可在其 Manifest 中包含多个物理表/分区/对象，这些成员必须整体通过校验后才能发布该 Dataset Version。
5. 首期不提供多个独立 Dataset 的跨数据集原子发布或全局一致性快照。若业务要求多个主题必须同一时点可见，应将其重新评估为一个具有明确契约边界的逻辑 Dataset，或在后续版本单独设计 Dataset Group/Publication Batch 协议；不得暗示首期已具备该能力。

### 14.2 仍待验证或细化

1. MySQL 逻辑表、唯一约束、Pointer CAS 事务与恢复模型，详见[接口与状态机契约第 10 节](06-dataset-publication-control-contract.md#10-mysql-持久化模型提议)。
2. Doris 暂存对象的物理组织方式及清理策略；候选布局和 DORIS-01 至 DORIS-12 验证矩阵见[接口与状态机契约第 11 节](06-dataset-publication-control-contract.md#11-doris-物理版本隔离方案与验证矩阵)。
3. Doris 目标版本中多表/多分区数据准备、查询隔离、发布切换和失败恢复的实际能力；Doris 内部机制只能作为经过验证的 Adapter 实现，不能替代 Data Service 的版本可见性契约。
4. Dataset Version 编号、Publication ID 和 Manifest Schema 的具体格式。
5. 各数据集的写入模式、业务键和质量规则。
6. 历史版本、原始输入、Manifest 和审计记录的保留期。
7. 发布失败、回滚和人工处置的权限与审批要求。

## 15. 验收条件

- Worker 无法直接改变 Dataset Published Pointer。
- 任何未被 Task Control 接受的 attempt 都无法发布。
- 旧 fencingToken 对应的输出无法覆盖或发布为当前版本。
- Manifest 与实际数据对象的身份、版本、摘要和计数可校验。
- 发布前必需验证失败时，查询端仍只看到前一有效版本。
- 发布切换对查询端具备明确且可测试的原子可见性语义。
- 重复发布请求不会产生重复逻辑版本。
- 查询固定 Dataset Version，不会在一次查询中混用切换前后版本。
- 回滚不覆盖历史数据，并留下完整审计。
- Doris 能力未经目标版本验证前，不在文档或代码中宣称已支持。

## 16. 接口与状态机契约

本专项的逻辑状态机、内部 REST 接口、幂等身份、CAS 语义、错误码和首期验收场景，进一步见[Dataset Publication Control 接口与状态机契约 V1.4](06-dataset-publication-control-contract.md)。该契约仍为 Proposed；其接口发起方、Task Control 权威查询 API、Manifest 存储、Pointer 物理持久化及 Doris 版本解析方式尚待实现设计确认。

## 17. 持久化与 Doris 实施依据

MySQL 控制状态逻辑模型、发布事务边界、Doris 物理版本隔离候选和验证矩阵统一维护在[Dataset Publication Control 接口与状态机契约 V1.4](06-dataset-publication-control-contract.md)。本专项不复制其表清单或验证步骤；U03 MySQL 接入已建立，后续须完成发布控制业务 DDL，并确认 Doris 目标版本/拓扑。

## 18. 版本记录

| 版本 | 状态 | 说明 |
|---|---|---|
| V1.0 | Proposed / 未实现 | 建立写入隔离、Manifest、发布门禁、版本指针、回滚和 Doris 验证边界 |
| V1.1 | Proposed / 未实现 | 补充与持久化模型、Doris 物理版本隔离候选及验证矩阵的关联 |


## 19. 当前工程实现状态（2026-12-11）

本节用于同步本文逻辑方案与代码实现的差距，不改变本文及 ADR-0005 的 Proposed 状态，也不将未验证的 Doris 能力写成已支持。

### 19.1 已实现并有 CI 证据的控制面能力

- Task Control → Worker Runtime 的执行请求、Worker Inbox/Work Item、Claim/Lease/Fencing、结果 Outbox 与 Task Control Accepted Result 已形成跨服务 Smoke 闭环；当前 Worker Executor 仍是显式启用的 Mock Executor。
- Dataset Publication Control 已实现 Manifest 登记、Validation Run 生命周期与完成裁决、规则 SPI/Registry/执行协调、Preparation、Publication 提交、Published Pointer CAS、状态查询及只读 Reconciliation。
- Publication Preparation/Publish 的真实 MySQL 集成测试覆盖幂等、并发竞争、Pointer 冲突及事务回滚。
- Reconciliation 目前是只读诊断，不修改状态、不调用远程 Task Control、不自动发布。已覆盖 ALREADY_COMMITTED、RECOVERY_BLOCKED、CONFLICT_CANDIDATE、CONTROL_FACTS_MISMATCH、INVARIANT_VIOLATION 等分类的真实 MySQL 测试。
- Worker Runner 输出按 Task、Attempt、Fencing Token、Claim Generation 隔离；本地 Manifest Resolver 已兼容带 Claim Generation 的 Runner Manifest 引用。修复提交：[b0d7fe3](https://github.com/david606/data-platform/commit/b0d7fe32c0ef6a68fa6d4d57aa33271b63ac98fc)，CI：[Run 48750174715](https://github.com/david606/data-platform/actions/runs/48750174715)。

### 19.2 尚未实现或验证的物理数据能力

- 当前 Worker Writer 仍是本地文件模拟输出，不是 Doris Writer；Manifest 中的模拟物理版本不能当作 Doris 导入完成证明。
- 当前 Manifest Resolver 只读取 Manifest 原文；Attempt Locator Validator 只校验受控命名空间，不验证 Doris 对象存在性、内容完整性、Schema 或行数。
- Validation Rule SPI/Registry 已有，但 Doris Physical Output Verifier 和真实数据质量规则尚未实现。
- Data Service 尚未实现 Published Pointer 解析、Dataset Version 固定、Manifest 成员解析和 Doris 查询。
- 当前 Compose/CI 未启动 Doris，也没有真实 Doris 导入、并发可见性、回滚、清理或故障恢复验收。
- PREPARED Publication 自动恢复仍禁止启用；必须先具备 Accepted Result 重新核验和物理对象完整性验证能力。

### 19.3 下一阶段实施边界

下一阶段先固定三个独立契约：Worker Dataset Output Writer、Platform Management Physical Output Verifier、Data Service Published Dataset Reader。随后建立隔离 Doris 测试环境，完成 DORIS-01 基线核验，再实现单 Dataset、单成员的最小 Doris 写入/验证/查询闭环。物理版本布局、写入协议和权限模型必须以目标 Doris 版本的可重复测试结果为依据，不从历史生产环境推断。

本节维护触发条件：Writer、Verifier、Reader 任一端口或 Doris 验收能力发生实质变化时更新；只读调查细节和原始日志不进入本文。
