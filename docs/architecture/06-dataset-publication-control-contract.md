# Dataset Publication Control 接口与状态机契约 V1.4

> 文档类型：架构接口契约提议  
> 状态：Proposed（ADR-0005 尚未批准）；工程实现：控制面主链路已部分实现并通过 CI，Doris 物理链路与恢复能力未完成  
> 适用工程：`david606/data-platform`  
> 上位依据：[应用架构](02-application-architecture.md)、[数据写入与数据集发布架构专项](05-data-write-and-publication.md)  
> 相关决策：[ADR-0004：任务执行权与结果裁决](../decisions/ADR-0004-task-execution-authority-and-result-fencing.md)、[ADR-0005：数据集写入与发布协议](../decisions/ADR-0005-dataset-write-and-publication-protocol.md)

本文定义 Dataset Publication Control 的逻辑状态、状态迁移、内部接口和并发语义。当前分支已实现部分控制面代码与 MySQL 集成测试；文中仍有未实现的能力，不得据此认定 ADR-0005 已获批准或 Doris 物理发布链路已验收。

## 1. 设计边界

### 1.1 权威分工

| 参与方 | 权威职责 | 不得执行 |
|---|---|---|
| Task Control | 任务状态、当前/已接受 attempt、fencingToken、执行结果接受 | 不写 Dataset Published Pointer |
| Worker Runtime | 按授权写隔离暂存区、生成不可变 Output Manifest | 不自行宣告数据发布，不修改 Published Pointer |
| Dataset Publication Control | Write Intent、Manifest 接收登记、验证结论、Dataset Version、Publication Record、Published Pointer | 不授予/撤销 task attempt，不执行具体数据转换 |
| Doris Adapter | 物理写入、对象定位、数据读取/校验、清理及经验证的引擎操作 | 不决定逻辑发布状态，不持有 Published Pointer 写权 |
| Metadata 模块 | Dataset/字段/表/层级/所有者/血缘目录 | 不写发布状态与 Published Pointer |
| Data Service | 授权查询、解析并固定 Dataset Version、查询审计 | 不猜测最新分区/attempt，不读取暂存对象 |

Dataset Publication Control 首期提议作为 U03 Platform Management 内的独立模块；逻辑模块之间仍须通过公开接口/应用端口交互，不得共享 Repository 或直接修改对方表。

### 1.2 核心不变量

1. 一个 `datasetId` 在任一时刻最多有一个当前 Published Pointer。
2. 一个 Write Intent 绑定一个 Dataset、一个 task 执行身份和一个预期前置版本；不得在同一 Intent 中替换 task/attempt/fencingToken。
3. Manifest 一经登记即不可变；修正输出必须创建新的 Manifest/Write Intent。
4. 一个 `taskId + attemptId` 对同一 Dataset 只能被一个有效 Write Intent 认领；同一请求重试返回原 Intent。
5. 只有 Task Control 已接受的执行结果可以进入发布验证；Publication Control 必须在校验和发布前再次确认身份。
6. 校验通过不等于发布成功；只有 Published Pointer 和对应 Publication Record 在发布控制存储的同一原子提交中完成，才算发布成功。
7. 读请求只能使用已提交的 Dataset Version；不得读取候选版本或暂存对象。
8. 不承诺多个独立 Dataset 的跨数据集原子发布。

## 2. 领域对象与身份

| 对象 | 稳定身份 | 可变性 | 说明 |
|---|---|---|---|
| Write Intent | `writeIntentId` | 状态可迁移，绑定字段不可变 | 一次 Dataset 写入/发布工作流 |
| Write Attempt | `datasetId + taskId + attemptId + fencingToken` | 不可替换 | 任务执行授权身份 |
| Output Manifest | `manifestId` + `manifestDigest` | 不可变 | 描述完整物理输出成员 |
| Validation Run | `validationRunId` | 每次运行追加新记录 | 记录规则版本、结果和诊断引用 |
| Dataset Version | `datasetId + datasetVersion` | 不可变 | 已发布后永久代表同一内容 |
| Publication | `publicationId` | 状态单向推进 | 一次发布或回滚操作 |
| Published Pointer | `datasetId` | 当前指向可变，历史记录追加 | 当前可见 Dataset Version |
| Pointer Revision | `datasetId + pointerRevision` | 单调递增 | CAS 并发控制版本 |

标识符使用平台统一 ID 规范；本契约不冻结 UUID 版本、编码长度或数据库主键形式。所有时间字段使用 UTC RFC 3339 时间戳，服务端生成并校验，不信任调用方时钟。

## 3. 状态机

### 3.1 Write Intent 状态

| 状态 | 含义 | 允许的后继状态 |
|---|---|---|
| `OPEN` | Write Intent 已创建，执行身份及已接受执行结果快照已固定，等待输出 Manifest；不表示 Manifest 已登记或数据已验证 | `OUTPUT_REGISTERED`、`ABORTED` |
| `OUTPUT_REGISTERED` | Manifest 已登记且不可变，等待发布前验证 | `VALIDATING`、`ABORTED` |
| `VALIDATING` | 正在执行发布前验证 | `READY_TO_PUBLISH`、`REJECTED`、`OUTPUT_REGISTERED`、`ABORTED` |
| `READY_TO_PUBLISH` | 全部必需验证通过，且已固定明确的 PASSED Validation Run，等待发布准备 | `PUBLISHING`、`CONFLICTED`、`ABORTED` |
| `PUBLISHING` | 正在执行 CAS 发布提交 | `PUBLISHED`、`CONFLICTED`、`FAILED_RETRYABLE`、`FAILED_FINAL` |
| `FAILED_RETRYABLE` | 可恢复的发布控制/适配器故障，且已证明 Published Pointer 原子提交未完成 | `PUBLISHING`、`ABORTED` |
| `PUBLISHED` | 已发布，终态 | 无 |
| `REJECTED` | 必需身份、结构、完整性或质量门禁失败，终态 | 无 |
| `CONFLICTED` | 预期前置版本不匹配或并发冲突，终态 | 无 |
| `FAILED_FINAL` | 不可恢复失败，终态 | 无 |
| `ABORTED` | 经授权主动终止，终态 | 无 |

Write Intent 创建后的唯一初始状态是 `OPEN`。禁止在创建时写入 `READY_TO_PUBLISH`；该状态只能由必需验证全部通过的状态迁移产生。Task Control 接受执行结果、Manifest 登记和 Validation 通过是三个不同事实，不得合并为同一个状态。

### 3.1.1 Write Intent 状态迁移与原因码

以下是唯一权威迁移表。实现、数据库审计和测试必须使用相同的 from_state、to_state 与 reason_code；不得在其他文档维护相互独立的迁移定义。

| From | To | Reason Code | 触发条件与约束 |
|---|---|---|---|
| `NULL` | `OPEN` | `WRITE_INTENT_CREATED` | Write Intent 创建事务成功；初始 `state_revision=0` |
| `OPEN` | `OUTPUT_REGISTERED` | `OUTPUT_MANIFEST_REGISTERED` | Accepted Result、Manifest 引用、摘要、身份和正文校验通过，Manifest 与全部成员原子登记 |
| `OPEN` | `ABORTED` | `WRITE_INTENT_ABORTED` | 授权主动终止 |
| `OUTPUT_REGISTERED` | `VALIDATING` | `VALIDATION_STARTED` | 创建并启动针对固定 Manifest/Contract/Rule Set 的验证运行 |
| `OUTPUT_REGISTERED` | `ABORTED` | `WRITE_INTENT_ABORTED` | 授权主动终止 |
| `VALIDATING` | `READY_TO_PUBLISH` | `REQUIRED_VALIDATION_PASSED` | 全部必需规则通过，并在同一状态提交中固定匹配的 `selected_validation_run_id` |
| `VALIDATING` | `REJECTED` | `REQUIRED_VALIDATION_FAILED` | 至少一项必需规则明确失败 |
| `VALIDATING` | `OUTPUT_REGISTERED` | `VALIDATION_INDETERMINATE` | 外部依赖不可用、超时或无法确认结果；不得视为通过，保留 Manifest 并允许以新 Validation Run 重试 |
| `VALIDATING` | `ABORTED` | `WRITE_INTENT_ABORTED` | 授权终止成功，且旧验证执行不能再提交状态结果 |
| `READY_TO_PUBLISH` | `PUBLISHING` | `PUBLISH_PREPARED` | 已固定 PASSED Validation Run，候选 Dataset Version 与 PREPARED Publication 创建成功 |
| `READY_TO_PUBLISH` | `CONFLICTED` | `POINTER_REVISION_CONFLICT` | 发布准备阶段发现预期 Pointer Revision/Version 冲突 |
| `READY_TO_PUBLISH` | `ABORTED` | `WRITE_INTENT_ABORTED` | 授权主动终止 |
| `PUBLISHING` | `PUBLISHED` | `PUBLISH_COMMITTED` | Publication、Published Pointer、Intent 状态和审计在同一控制库事务中原子提交 |
| `PUBLISHING` | `CONFLICTED` | `POINTER_REVISION_CONFLICT` | 最终 CAS 失败，事务不得部分提交 |
| `PUBLISHING` | `FAILED_RETRYABLE` | `PUBLISH_RETRYABLE_FAILURE` | 已证明发布原子提交未完成，且故障可恢复 |
| `PUBLISHING` | `FAILED_FINAL` | `PUBLISH_FAILED_FINAL` | 不可恢复发布失败 |
| `FAILED_RETRYABLE` | `PUBLISHING` | `PUBLISH_RETRY` | 按原 Publication 身份恢复；先核实最终提交事实，不创建第二个逻辑发布 |
| `FAILED_RETRYABLE` | `ABORTED` | `WRITE_INTENT_ABORTED` | 授权主动终止 |

状态迁移必须通过 Publication Control 的状态机命令执行，不能由 Worker 或调用方直接设置状态。终态不允许原地重开；需要重新处理时创建新的 Write Intent。

`FAILED_RETRYABLE` 只用于可证明没有完成 Published Pointer 原子提交的故障。如果调用方在提交响应前断连，必须先按 `publicationId` 查询最终事实，不能盲目发起新的发布。

### 3.2 Validation Result

Validation Run 的执行生命周期与验证结果分离。执行状态为 `RUNNING` 或 `COMPLETED`；只有 `COMPLETED` Run 才具有最终结果。最终结果是不可变事实，不复用同一记录覆盖新结果：

- `PASSED`：该次 Validation Run 的全部必需规则通过。
- `FAILED`：至少一条必需规则失败。
- `INDETERMINATE`：依赖服务不可用、超时、执行租约过期或无法确认对象状态；不等价于通过，也不应直接判定数据内容错误。

开始验证时，Publication Control 在一个短事务中创建带执行令牌和到期时间的 `RUNNING` Run，并将 Intent 从 `OUTPUT_REGISTERED` 推进到 `VALIDATING`；规则执行在事务外进行。完成时，必须在一个本地事务中校验执行令牌仍有效，写入全部逐规则结果、固定最终结果和完成时间，并裁决 Intent 状态。过期执行不得提交结果；恢复流程将其完成为 `INDETERMINATE`，并使 Intent 回到 `OUTPUT_REGISTERED`。执行租约时长由运行配置提供，不在此冻结具体数值。

`INDETERMINATE` 可以通过新的 Validation Run 重试；每次重试生成新的 `validationRunId`，并固定同一 Manifest Digest、Dataset Contract Version 和规则集版本。进入 `READY_TO_PUBLISH` 前，Publication Control 必须在 Intent 上显式固定一个 `selected_validation_run_id`；该 Run 必须属于当前 Intent、执行状态为 `COMPLETED`、结果为 `PASSED`，且 Manifest Digest、Contract Version、Rule Set ID/Version 与 Intent 固定值完全一致。不得以“最新一条”查询结果隐式决定发布资格；后续验证重试若要替换选定结果，必须通过明确状态机命令重新选择并留下审计。

### 3.3 Publication 状态

| 状态 | 含义 |
|---|---|
| `PREPARED` | 已建立发布请求及候选 Dataset Version，尚未切换可见指针 |
| `COMMITTED` | Pointer 与 Publication Record 已在同一控制存储原子提交 |
| `CONFLICTED` | CAS 前置条件失败，未改变当前 Pointer |
| `FAILED` | 发布未提交且不能自动恢复，保留失败原因 |

`PREPARED` 不是可见状态。Data Service 不得返回 PREPARED 的 Dataset Version。`COMMITTED` 与 Published Pointer 更新必须同一事务提交，不允许先写指针后补发布记录，或相反。

回滚也创建新的 Publication，记录 `publicationType=ROLLBACK`，指向一个仍保留、`content_state=AVAILABLE` 且满足当前恢复策略的历史 Dataset Version；不得删除或改写历史 Publication，也不得将历史版本改写成新版本。

## 4. 状态迁移规则

### 4.1 创建 Intent

创建时必须校验 Dataset 存在且可写、调用身份具有权限、任务执行身份字段完整、Pipeline/输入/Schema 版本固定，并确认 Task Control 已接受对应成功执行结果。创建事务由 Publication Control 读取当前 Published Pointer，保存为 `expectedPointerRevision` 与 `expectedDatasetVersion`；成功后 Intent 必须处于 `OPEN`，初始 `state_revision=0`，并追加 `NULL → OPEN / WRITE_INTENT_CREATED`。调用方可以可选提交预期 Pointer Revision 作为前置条件；未提交时以服务端创建事务读取到的当前值为准，避免调用方先读后写产生竞态。

创建操作必须携带 `Idempotency-Key`。相同调用方作用域、相同幂等键和相同请求摘要返回原 `writeIntentId`；相同键但请求摘要不同，返回 `IDEMPOTENCY_KEY_REUSED`。

### 4.2 登记 Manifest

登记前 Intent 必须处于 `OPEN`；同时必须确认 Task Control 已接受该 `taskId + attemptId + fencingToken` 的成功结果，并核对 Manifest 中的执行身份。Manifest 的所有物理对象引用必须属于该 attempt 的隔离命名空间。`OUTPUT_REGISTERED` 仅表示 Manifest 已登记，不表示数据已通过 Validation。

同一 Intent 重复提交相同 `manifestId + manifestDigest` 是幂等成功；提交不同摘要视为身份冲突，返回 `MANIFEST_IMMUTABLE_CONFLICT`，不得覆盖原 Manifest。

### 4.3 执行验证

验证至少包含：执行身份、目标 Dataset/Schema、Manifest 成员完整性、对象存在性与摘要、计数/结构、Dataset Contract 规则、发布权限、当前 attempt 接受状态和预期 Pointer。

外部依赖超时或不可用时结果为 `INDETERMINATE`；禁止 fail-open。该次 Validation Run 以不可变记录保留，Intent 从 `VALIDATING` 返回 `OUTPUT_REGISTERED`（`VALIDATION_INDETERMINATE`），后续重试必须创建新的 Validation Run。必需规则明确失败则 Intent 进入 `REJECTED`。只有全部必需规则通过，且同一状态提交中固定与当前 Manifest Digest、Contract Version、Rule Set ID/Version 匹配的 PASSED Run，才能进入 `READY_TO_PUBLISH`。

Rule Set 的规则成员、规则版本和 required 标志必须先登记为不可变版本快照。完成提交必须精确覆盖该版本中的全部规则，拒绝重复规则、遗漏规则及规则版本不匹配；required 规则不得返回 `SKIPPED`。聚合结果只由 required 规则裁决：任一 required 规则 `FAILED` 则 Run=`FAILED`、Intent=`REJECTED`；无失败但存在 required `INDETERMINATE` 则 Run=`INDETERMINATE`、Intent 回到 `OUTPUT_REGISTERED`；全部 required 规则 `PASSED` 才允许 Run=`PASSED`、Intent=`READY_TO_PUBLISH` 并固定 `selected_validation_run_id`。optional 规则仍逐条持久化，但不参与上述聚合计数或发布门禁；optional 规则允许 `SKIPPED`。Run 结果、逐规则结果、Intent 状态和状态迁移审计必须在同一 MySQL 事务提交。

### 4.4 发布提交

发布请求必须指定稳定 `publicationId`、`writeIntentId`、候选 Dataset Version、预期 Pointer Revision 和预期前一 Dataset Version。

提交前重新校验：
- Intent 状态仍为 `READY_TO_PUBLISH`；
- Validation Run 仍与 Manifest Digest、Contract Version 和规则版本一致；
- Task Control 仍确认该执行身份已被接受且未被撤销；
- 当前 Pointer Revision 与请求预期一致；
- 候选 Dataset Version 尚未被其他 Publication 使用。

然后在 Publication Control 的权威事务中完成：
1. 锁定 Dataset Pointer/版本行或执行等价 CAS；
2. 比较当前 Pointer Revision 与预期值；
3. 创建 COMMITTED Publication Record；
4. 将 Published Pointer 指向候选 Dataset Version 并递增 Pointer Revision；
5. 将 Write Intent 迁移为 PUBLISHED；
6. 提交同一个本地事务。

若 CAS 不匹配，事务整体不提交，Intent 进入 `CONFLICTED`（记录当前 Pointer 供诊断），必须重新创建 Intent/重新验证，不允许静默覆盖。

该事务只保证发布控制元数据的一致性。物理对象必须在发布前全部准备好且不可变；如果 Data Service 无法严格按 Pointer 指定的 Dataset Version 解析物理对象，则该物理实现不满足本契约，不能上线。

### 4.5 回滚

回滚是一次新的受控 Publication：
- 请求携带目标历史 Dataset Version、当前 Pointer Revision、原因和操作者；
- 校验目标版本仍存在、完整且允许恢复；
- 使用 CAS 防止覆盖并发发布；
- 成功后 Pointer Revision 递增，当前 Pointer 指向历史版本；
- 保留原 Publication 与 Dataset Version，不执行物理覆盖。

回滚权限、审批策略和保留期限由安全/运维专项确定；未配置审批策略时不得默认开放给普通调用者。

### 4.6 跨服务执行结果裁决与恢复边界（V1 首期规则）

Task Control 与 Publication Control 不共享本地事务，因此禁止把远程 Task Control 调用放入 MySQL 发布事务。跨服务一致性以 Task Control 已提交的执行结果接受事实为边界：

1. Task Control 必须按 ADR-0004，在同一任务权威事务中串行化“接受执行结果”与“撤销/授予新 fencingToken”。先提交接受的成功结果，则该 `taskId + attemptId + fencingToken + resultDigest` 成为不可变接受事实；先提交撤销/新令牌，则旧结果被拒绝。
2. Publication Control 在登记 Manifest、验证开始及创建 PREPARED Publication 前，读取并核对 Task Control 的接受结果凭证。凭证至少绑定 taskId、attemptId、fencingToken、resultDigest、acceptedAt；不得仅凭 Worker 自报字段放行。
3. 一旦成功结果已被 Task Control 接受，后续流程引用该不可变接受事实，不得因租约到期或后续查询暂时不可用而将其追溯作废。Task Control 不得在接受成功结果后静默撤销该接受事实；若业务确需撤销，必须定义新的显式补偿协议，本期不支持。
4. 最终发布事务只校验本地已登记的接受凭证与 Intent/Manifest 的身份、摘要一致性，不在事务内调用 Task Control。Task Control 不可用时不得创建新的 PREPARED Publication；对已 PREPARED 的恢复则先重新读取同一接受事实，无法确认时保持 PREPARED 并等待重试，不得 fail-open。
5. 上述规则避免跨服务 TOCTOU：执行结果接受与 fencingToken 撤销由 Task Control 自己的任务行锁串行化；Publication Control 消费已提交且不可变的接受事实，不尝试跨两个数据库制造分布式事务。

### 4.7 Publication 恢复和历史提交查询

- `Publication=COMMITTED` 是该 Publication 已提交的权威历史事实。即使当前 Pointer 后来被另一 Publication 推进，也必须返回该历史 Publication 的 COMMITTED 结果；响应可同时返回当前 Pointer，但不得把历史提交改判为失败。
- `Publication=PREPARED` 且 Pointer 仍等于该 Publication 固定的 expected revision/previous version：可在重新确认接受凭证、Manifest/物理对象完整性及 Validation 结果后继续尝试提交。
- `Publication=PREPARED` 且 Pointer 已由另一 Publication 推进：这是正常并发冲突，必须将本 Publication/Intent 裁决为 CONFLICTED，不得当作系统不变量损坏，也不得自动改写 expected revision。
- `Publication=PREPARED` 但 Pointer 已指向该 Publication 自身的 publicationId/targetVersion：违反“Pointer 与 COMMITTED 同一 MySQL 事务提交”的不变量，进入隔离告警和人工处置；不得猜测或自动补写 COMMITTED。
- CAS 冲突的裁决必须在 Pointer 更新事务回滚后，通过独立短事务锁定对应 Intent/Publication，写入 CONFLICTED 与审计；不得在一个已发生 CAS 失败的事务中保留任何 Pointer 部分更新。

### 4.8 PUBLISH 与 ROLLBACK 的事务分支

两种操作共享 Pointer 行锁、Revision CAS、Publication 状态更新和审计原子提交，但数据对象更新不同：

- PUBLISH：Publication 必须绑定非空 writeIntentId；目标 Dataset Version 必须由该 Intent 创建且处于 PREPARED；同一事务将目标版本改为 AVAILABLE，并将 Intent 从 PUBLISHING 改为 PUBLISHED。
- ROLLBACK：writeIntentId 必须为空；目标必须是同 Dataset 的既有 AVAILABLE 历史版本；不创建/更新 Dataset Version，不读写 Write Intent。只更新 Pointer、ROLLBACK Publication 和对应审计。
- 两条路径均要求所有预期更新影响行数符合预期，否则整体回滚。ROLLBACK 的目标资格检查必须在锁定/稳定的事务语义下完成，且与 Pointer CAS 同事务提交。

## 5. 内部接口契约

以下为逻辑 REST 接口提议，路径前缀统一为 `/internal/v1`。它们是服务间接口，不是面向浏览器或外部客户的公开 API。请求/响应 JSON Schema、分页、字段长度和错误响应标准需在实现前补齐。

### 5.1 创建 Write Intent

`POST /internal/v1/datasets/{datasetId}/write-intents`

请求核心字段：

- `taskId`
- `attemptId`
- `fencingToken`
- `pipelineId`、`pipelineVersion`
- `inputManifestRef`、`inputManifestDigest`
- `schemaVersion`
- `writeMode`
- 可选的 `expectedDatasetVersion` 与 `expectedPointerRevision` 条件字段（允许明确表示尚无已发布版本；未提供时由服务端读取并固定当前值）
- `contractVersion`

响应核心字段：`writeIntentId`、`datasetId`、`status`、`expectedPointerRevision`、`createdAt`。

授权调用方：受控的任务编排/发布流程；Worker 不具有创建发布权或推进发布状态的权限。具体由谁发起创建仍须在服务集成设计中确认。

### 5.2 登记 Output Manifest

`PUT /internal/v1/write-intents/{writeIntentId}/manifest`

请求核心字段：`manifestId`、`manifestVersion`、`manifestDigest`、`manifestRef`、`taskId`、`attemptId`、`fencingToken`。

Manifest 正文通过受控不可变引用读取，避免大对象直接进入 REST 请求。Publication Control 必须验证引用解析权限、版本和摘要。登记成功返回 `OUTPUT_REGISTERED`；完全相同的重复请求返回原结果。

授权调用方：Worker Runtime 的受控输出登记身份，或经批准的执行结果协调模块；不得开放为任意用户写接口。

### 5.3 查询 Task Control 已接受结果

`GET /internal/v1/tasks/{taskId}/accepted-executions/{attemptId}`

由 Task Control 提供只读权威查询，返回 `attemptId`、`fencingToken`、`accepted`、`resultDigest`、`acceptedAt`。Publication Control 在登记 Manifest、开始验证及最终提交前检查；如 Task Control 不可用，失败关闭，禁止发布。

该接口是建议新增的内部查询契约，不表示当前代码已经存在。若 Task Control 已有等价接口，优先复用并在实现文档登记。

### 5.4 触发验证

`POST /internal/v1/write-intents/{writeIntentId}/validation-runs`

请求核心字段：`validationProfileVersion`、`datasetContractVersion`。调用方不得提交 `PASSED` 等结论；结果由 Publication Control 根据 Doris Adapter 和规则执行结果生成。响应返回 `validationRunId`、`status`、`startedAt`，最终结果通过查询接口读取。

### 5.5 提交发布

`POST /internal/v1/write-intents/{writeIntentId}/publications`

请求核心字段：`publicationId`、`expectedPointerRevision`、`expectedDatasetVersion`、`validationRunId`。候选 Dataset Version 由 Publication Control 生成并绑定 Manifest/Validation Run；调用方不得指定或复用版本号。

响应返回 `publicationId`、`status`、`datasetVersion`、`pointerRevision`、`committedAt`。相同 `publicationId` 和相同请求摘要必须返回同一逻辑发布结果；相同 ID 不同请求摘要返回 `IDEMPOTENCY_KEY_REUSED`。

### 5.6 查询发布与可见版本

- `GET /internal/v1/publications/{publicationId}`：查询发布事实及终态。
- `GET /internal/v1/datasets/{datasetId}/published-pointer`：返回当前 `datasetVersion`、`pointerRevision`、`publicationId`、`committedAt`。
- `GET /internal/v1/datasets/{datasetId}/versions/{datasetVersion}`：只返回已提交版本元数据；PREPARED/失败候选不得被当作可见版本。

Data Service 在一次查询开始时读取 Pointer 一次并固定 Dataset Version。查询执行期间不得重新解析 Pointer；查询计划/物理表解析必须携带该固定版本。

### 5.7 回滚

`POST /internal/v1/datasets/{datasetId}/rollbacks`

请求核心字段：`publicationId`、`targetDatasetVersion`、`expectedPointerRevision`、`reasonCode`、`reasonRef`。执行身份、审批记录和操作者由认证上下文提供，不能信任客户端自报。

## 6. 幂等、并发与错误语义

### 6.1 幂等约束

| 操作 | 幂等身份 | 冲突行为 |
|---|---|---|
| 创建 Intent | 调用方作用域 + `Idempotency-Key` | 同键不同请求摘要拒绝 |
| Manifest 登记 | `writeIntentId + manifestId + manifestDigest` | 不同摘要拒绝覆盖 |
| Validation Run | `validationRunId` | 同 ID 不同输入摘要拒绝 |
| 发布 | `publicationId` | 同 ID 不同请求摘要拒绝 |
| 回滚 | `publicationId` | 同 ID 不同目标/原因摘要拒绝 |

请求幂等记录必须与对应状态变更在同一事务提交。网络超时后调用方先查询原幂等身份，不得生成新 ID 盲目重试。

### 6.2 并发控制

- 每个 Dataset 独立维护 Pointer Revision，单调递增，不复用。
- 发布和回滚都必须使用 CAS/等价控制。
- 不同 Dataset 的 Pointer 不构成跨 Dataset 事务。
- 同一 Dataset 的并发发布按 Pointer Revision 串行裁决；失败者不得自动改写预期版本后继续发布。
- 物理对象不可变且按 Dataset Version 定位，防止 Pointer 指向的内容被后续写入覆盖。
- Task Control 接受结果与 attempt 撤销必须由 Task Control 自己的权威事务串行化；Publication Control 只消费其权威结果，不复制任务状态机。

### 6.3 错误码提议

| 错误码 | 含义 | 调用方行为 |
|---|---|---|
| `DATASET_NOT_FOUND` | Dataset 不存在 | 终止请求 |
| `DATASET_NOT_WRITABLE` | Dataset 当前禁止写入 | 终止并排查配置 |
| `EXECUTION_NOT_ACCEPTED` | Task Control 尚未接受该 attempt | 不发布；等待权威结果或终止 |
| `FENCING_TOKEN_STALE` | attempt/token 已失效 | 永久拒绝该输出 |
| `MANIFEST_NOT_FOUND` | Manifest 引用不可解析 | 检查输出持久化 |
| `MANIFEST_DIGEST_MISMATCH` | Manifest 摘要不一致 | 隔离并调查 |
| `MANIFEST_IMMUTABLE_CONFLICT` | 同一 Intent 提交不同 Manifest | 拒绝覆盖 |
| `VALIDATION_FAILED` | 必需验证失败 | 修正后创建新 Intent |
| `VALIDATION_INDETERMINATE` | 依赖不可用或结果无法确认 | 可重试验证，不得发布 |
| `POINTER_REVISION_CONFLICT` | CAS 前置版本不匹配 | 查询当前 Pointer，重新评估 |
| `IDEMPOTENCY_KEY_REUSED` | 相同幂等 ID 对应不同请求 | 调用方缺陷，拒绝 |
| `PUBLICATION_NOT_COMMITTED` | 发布尚未提交或最终失败 | 查询 Publication 状态 |
| `ROLLBACK_TARGET_INVALID` | 回滚目标不可用或不合规 | 拒绝回滚 |
| `PUBLICATION_CONTROL_UNAVAILABLE` | 发布权威不可用 | 失败关闭，不允许绕过 |

错误响应还应包含稳定 `requestId`、安全诊断码和可重试标记；不得包含凭证、原始报文或未经筛选的堆栈。

## 7. 安全、审计与可观测性

- 所有内部接口使用服务身份认证和最小权限；Worker 仅有其输出登记所需权限，不能提交发布、回滚或修改 Pointer。
- 每次状态迁移记录主体、来源服务、前后状态、关联 ID、发生时间、原因码和审计引用。
- Manifest、Dataset Contract、验证规则和物理对象引用均按不可变版本读取。
- Task Control 不可用、Pointer 存储不可用、Doris 对象状态不确定时均失败关闭。
- 指标至少包括各状态 Intent 数量、状态停留时间、验证耗时/失败分类、CAS 冲突数、发布提交延迟、回滚次数、悬挂 PREPARED Publication 数量和清理积压。
- 日志不记录敏感 Payload、凭证、完整 SQL 参数或未经脱敏的第三方响应。

## 8. 首期验收场景

1. 同一创建 Intent 请求重复提交，返回同一个 Intent，不创建重复记录。
2. 同一 Manifest 重复登记，幂等成功；不同摘要不能覆盖。
3. Task Control 未接受、已撤销或 fencingToken 过期时，不能进入 READY_TO_PUBLISH 或提交。
4. Doris/对象读取暂时不可用时产生 INDETERMINATE，不能误判 PASSED。
5. 任一必需质量规则失败时 Pointer 保持原值。
6. 两个并发发布使用同一 Pointer Revision，只能一个成功；另一个收到 POINTER_REVISION_CONFLICT。
7. 发布事务提交前发生故障，Pointer 和 Publication Record 均不变化；提交后响应丢失，按 publicationId 查询到 COMMITTED。
8. Data Service 查询开始时固定版本；并发发布后该查询仍只读取固定版本。
9. 回滚创建新的 Publication 并递增 Pointer Revision，历史版本内容不变。
10. Publication Control 不可用时 Data Service 不得退回“最新分区”或暂存表查询。
11. 多 Dataset 同时发布时允许各自独立成功/失败，不得宣称具备全局原子性。

## 9. 尚待实现设计明确的事项

- 创建 Write Intent 的首期发起方：Task Control、Pipeline 编排模块，还是专用协调器。Worker 不得获得发布权。
- Task Control 已接受执行结果的现有/新增只读 API 形态及其认证方式。
- Manifest 逻辑引用的具体存储实现、签名/授权机制和 Schema。
- Dataset Contract、Validation Profile 的版本管理及规则执行扩展点。
- Published Pointer 权威存储的 Schema、唯一约束、事务隔离级别和故障恢复设计。
- 候选 Dataset Version 的编号/生成策略及 PREPARED Publication 恢复策略。
- Doris 物理对象如何按 Dataset Version 不可变定位，及 Data Service 如何把版本解析为安全查询计划。
- 回滚审批、数据保留、查询快照保留和物理清理策略。

以上事项不得通过默认值或代码临时约定悄悄冻结，需在工程详细设计/ADR 中确认。


## 10. MySQL 持久化模型提议

### 10.1 存储归属

Dataset Publication Control 的权威状态必须持久化在 MySQL 事务库，不得只放 Redis、Kafka 或 Doris。首期在现有 MySQL 实例中为 U03 Platform Management 建立独立 Schema platform_management_db，由专用账号 platform_management_app 访问；密码通过 PLATFORM_MANAGEMENT_DB_PASSWORD 注入。Platform Management 使用 Spring JDBC、MySQL Connector/J 与 Flyway 管理版本化 DDL。生产实例参数、凭证管理和备份恢复策略仍由部署基线确认。

当前分支已有独立 infrastructure overlay 提供 MySQL 8.0.46、持久化卷、健康检查和三个应用 Schema/账号；CI 组合两份 Compose 文件并执行 MySQL 健康与账号检查。本轮已补齐 Platform Management 独立 Schema/账号、DataSource 和 Flyway 基础依赖。该连接接入不等于发布控制业务表已落地，业务表仍需后续版本化迁移。

### 10.2 逻辑表清单

以下为建议的逻辑表；使用 Flyway 版本化迁移管理 DDL，但本节不冻结具体 SQL 类型、字段长度、字符集或索引名称：

| 表 | 主要职责 | 核心唯一性/索引建议 |
|---|---|---|
| dataset_write_intent | Intent 绑定 Dataset、task/attempt/fencingToken、输入和契约版本、状态、预期 Pointer Revision | PK write_intent_id；唯一 caller_scope + idempotency_key；索引 dataset_id + status + created_at；唯一 dataset_id + task_id + attempt_id |
| dataset_output_manifest | Manifest 不可变登记、Schema Version、Digest、Ref 与执行身份 | PK manifest_id；唯一 write_intent_id |
| dataset_manifest_object | Manifest 中每个物理对象/表/分区/文件成员及其不可变定位、版本、摘要、计数 | PK manifest_object_id；唯一 manifest_id + object_key |
| dataset_validation_run | 每次验证运行的输入摘要、规则集/Contract 版本和总结果 | PK validation_run_id；索引 write_intent_id + created_at |
| dataset_validation_rule_result | 每条规则的结果、诊断码和安全诊断引用 | PK rule_result_id；唯一 validation_run_id + rule_id |
| dataset_version | 不可变 Dataset Version 元数据，关联 Manifest、Intent、Schema 和输入版本 | PK dataset_version_id；唯一 dataset_id + dataset_version；唯一 write_intent_id |
| dataset_publication | 发布/回滚请求、PREPARED/COMMITTED 等状态、前后版本、请求摘要和操作者 | PK publication_id；索引 dataset_id + created_at |
| dataset_published_pointer | 每个 Dataset 的当前可见版本及单调 Pointer Revision | PK dataset_id；唯一 current_publication_id |
| dataset_publication_state_transition | Intent/Publication 状态迁移的追加式审计记录 | PK transition_id；索引 aggregate_type + aggregate_id + occurred_at |

Manifest 正文可以保存在受控不可变对象存储中；MySQL 保存其逻辑引用、版本和摘要。不要把大体积 Manifest 或数据内容直接写进控制表。对象存储在首期是否已具备能力仍待确认，不能擅自假定。

### 10.3 数据所有权和外键边界

- 上述表归 Dataset Publication Control 模块所有；Metadata 模块的 Dataset 目录记录仍由 Metadata 所有。
- dataset_id 对 Metadata Dataset 的引用通过公开契约校验，不建立跨模块/跨 Schema 外键，也不允许 Publication Control 直接写 Metadata 表。
- task_id、attempt_id、fencing_token 是 Task Control 权威身份的快照引用；不建立跨服务外键，不复制 Task Control 状态机。
- 表内关系可以使用同一 Schema 内的外键，也可以由应用层约束；选型需考虑迁移顺序和批量写入。无论是否建立外键，唯一约束和状态机校验都必须在数据库/事务层得到可靠保护。
- 状态迁移记录只追加，不允许普通业务流程更新/删除历史记录；敏感诊断内容仅保存受控引用。

### 10.4 发布事务边界

Pointer 初始化应在 Dataset 发布能力启用时建立一行：current_dataset_version 为空、pointer_revision 为 0。这样“从未发布”也是明确状态，不需要以缺行猜测。

候选物理数据准备和验证在 MySQL 事务之外完成。真正提交时，在一个 MySQL 本地事务中：
1. 读取并锁定该 Dataset 的 Pointer 行，或使用带 Revision 前置条件的条件更新实现 CAS；
2. 确认当前 Revision/前一版本仍等于 Intent 固定的预期值；
3. 将对应 Publication 从 PREPARED 更新为 COMMITTED；
4. 将目标 Dataset Version 从 PREPARED 更新为 AVAILABLE（必须影响一行；回滚目标历史版本已为 AVAILABLE，不做原位状态改写）；
5. 更新 Pointer 的 Dataset Version、Publication ID，并将 Revision 加一；
6. 将 Write Intent 更新为 PUBLISHED；
7. 写入状态迁移/审计记录；
8. 一次提交事务。

若条件更新影响行数不是 1，必须回滚事务并裁决为 Pointer 冲突。Pointer、Publication Record、Intent 终态和同事务审计不得出现部分提交。禁止把 Doris 物理写入放进 MySQL 事务中，也不声称存在跨 MySQL/Doris 分布式事务。

PREPARED 记录必须可恢复：进程重启后按 publicationId 查询其状态；只有确认 Pointer 未切换且物理对象仍满足校验时才允许继续提交，否则进入明确失败/人工处置路径。不能根据超时直接假定事务未提交。

### 10.5 版本与时间字段

- pointer_revision 使用可安全单调递增的整数类型；溢出保护和并发更新策略需在 DDL 评审确认。
- ID、Digest、状态枚举、UTC 时间戳和版本字段应有明确长度/精度及规范化规则，具体 SQL 类型在目标 MySQL 版本验证后冻结。
- created_at、updated_at、committed_at 由服务端生成；数据库连接统一 UTC。
- Manifest、Validation Profile、Dataset Contract 和 Schema 均存储不可变版本引用，不使用 mutable latest。

## 11. Doris 物理版本隔离方案与验证矩阵

### 11.1 必须满足的物理契约

无论最终采用哪种 Doris 物理布局，每个已发布 Dataset Version 都必须解析到一组明确、不可变且完整的物理对象。物理对象在发布后不得被后续 attempt 原位覆盖；Data Service 必须根据已固定的 Dataset Version 得到完整对象清单/版本过滤条件。MySQL Pointer 是发布权威，Doris 中对象存在或导入成功都不代表已发布。

### 11.2 候选物理布局

| 方案 | 机制 | 优点 | 风险/验证重点 |
|---|---|---|---|
| A. 每版本独立物理对象 | 每个 Dataset Version 使用独立 Doris 表或隔离对象集合，Manifest 记录精确对象身份 | 物理隔离清晰；查询可直接定位版本；不依赖全局表内版本过滤 | 表/对象数量增长、Schema 演进、FE 元数据压力、创建/删除成本 |
| B. 共享物理表 + Dataset Version 列 | 同一逻辑表保存多个版本行，所有查询强制注入精确 dataset_version 过滤；Upsert 唯一键必须包含版本身份 | 减少表数量，便于统一 Schema | 漏过滤导致版本泄漏；唯一键/模型语义、分区、Compaction、删除和查询性能必须验证 |
| C. Doris 原生表/分区切换优化 | 在目标 Doris 版本验证后，利用原生表/分区操作缩短切换窗口 | 可能降低查询解析成本 | 不作为发布权威；必须验证多对象原子性、失败恢复、并发查询可见性和回滚 |

首期共同要求是“版本隔离的不可变物理对象”，不是预先选定表/分区技术。方案 A/B 可作为首期候选；方案 C 只能作为经验证的 Adapter 优化，不能替代 MySQL Pointer 和 Data Service 版本契约。若目标 Doris 无法满足所需隔离和快照语义，不得通过绕过 Pointer 降级上线。

### 11.3 Doris Adapter 与 Data Service 解析要求

- Adapter 在写入前生成并登记唯一物理对象身份；禁止 Worker 任意指定正式表名。
- Manifest 为每个成员记录逻辑对象 ID、物理 locator、Doris Catalog/Database/Table（或经验证的等价定位）、对象版本、Schema 摘要、内容摘要、行数和写入完成证明。
- Data Service 先读取并固定 Published Pointer，再取得该 Dataset Version 对应的已验证物理成员清单；生成查询计划时只使用该清单。
- 多表 Dataset 的成员清单必须整体属于同一 Dataset Version；任一成员缺失、版本不符或校验不通过，整个 Dataset Version 不得发布。
- Data Service 的 Doris 账号只授予受治理查询所需权限；Worker 写入身份仅能写暂存/版本隔离目标；普通业务消费者不得获得可绕过 Data Service 读取暂存数据的权限。
- 对共享表版本列方案，必须证明所有查询入口都强制添加版本过滤，且版本列参与正确的唯一键/分区设计；只靠开发约定或 SQL 模板不构成安全隔离证明。

### 11.4 必须执行的验证矩阵

| 编号 | 验证主题 | 场景 | 通过标准 |
|---|---|---|---|
| DORIS-01 | 环境基线 | 记录 Doris 精确版本、FE/BE 角色/数量、存储介质、部署方式、连接驱动和配置 | 证据可复现；不使用兼容协议版本号代替产品版本 |
| DORIS-02 | 暂存隔离 | 未发布版本写入期间，Data Service 只能查询旧 Pointer 指向的数据 | 未发布数据不可见 |
| DORIS-03 | 部分写入 | 多对象 Dataset 只完成部分成员、导入失败或校验失败 | Pointer 不变，整个候选版本不可见 |
| DORIS-04 | 完整发布 | 所有对象完成后提交 Pointer，分别从新查询验证 | 新查询只看到完整新版本，不出现混合成员 |
| DORIS-05 | 并发查询 | 长查询读取固定版本时切换 Pointer | 已开始查询不混用新旧物理对象；新查询读取新版本 |
| DORIS-06 | 并发发布 | 两个候选版本基于同一 Pointer Revision 发布 | MySQL CAS 只允许一个提交；失败者不能覆盖胜者 |
| DORIS-07 | 重试与重复 | 相同 attempt/相同 Manifest 重复写入，及新 attempt 重跑 | 不产生重复事实；旧 attempt 不能覆盖新版本 |
| DORIS-08 | 回滚 | Pointer 从新版本切回历史版本 | 新查询读取历史版本；历史对象内容未被修改 |
| DORIS-09 | 清理 | 清理未发布候选和过期历史版本，期间存在查询/重试引用 | 仍被引用对象不被删除；删除结果可审计 |
| DORIS-10 | 权限隔离 | Worker、Data Service、普通用户分别尝试访问正式/暂存对象 | 仅授权角色可访问对应范围，不能绕过版本可见性 |
| DORIS-11 | 容量性能 | 使用接近首期真实规模的多表/多分区数据执行写入、校验和查询 | 记录导入吞吐、校验耗时、查询延迟、FE 元数据和磁盘开销 |
| DORIS-12 | 故障恢复 | 导入期间、验证期间、Pointer 提交前后分别重启/断连 | 依据 MySQL Publication/Pointer 事实恢复，不出现双重发布或误可见 |

每次验证必须保存测试日期、Doris 精确版本、部署拓扑、配置摘要、数据规模、操作步骤、结果、日志/查询证据和遗留问题。未执行的场景标记 NOT RUN，不得写 PASS。

## 12. 当前工程证据与实施前置项

截至 2026-12-11，本分支的工程证据如下：

1. Platform Management 已接入独立 MySQL Schema、DataSource 和 Flyway；`V1__create_dataset_publication_control_tables.sql` 建立九张 Publication Control 核心表。CI 使用真实 MySQL 启动服务并执行相关集成测试，不再将这些表描述为“尚未创建/未验证”。
2. Write Intent 创建链路已实现：事务外向 Task Control 查询精确 Accepted Execution Result，校验成功结果后，在本地事务中锁定/初始化 Published Pointer、固定预期 Revision 与前一版本、创建 OPEN Intent 并写初始审计；相同幂等请求返回原 Intent。
3. Output Manifest Parser、Resolver/Store 端口和 Manifest Registration 服务/内部接口已有实现及测试。生产存储 Resolver、Attempt 物理定位适配仍未形成真实 Doris/对象存储闭环；Manifest Registration 仍受显式配置和适配 Bean 条件约束。
4. Validation 控制面已实现：Run 生命周期、执行租约、Spring 管理的 Heartbeat、过期恢复、固定 Context Snapshot、版本精确的 Rule SPI/Registry、规则执行协调与完成裁决。真实 MySQL 集成测试覆盖正常完成、租约续期、过期恢复、并发恢复和续租/恢复竞态。当前只有规则执行框架，尚不能据此声称业务质量规则集合已经齐备。
5. Publication 控制面已实现 Preparation 与最终 Publish：Preparation 在同一事务创建 PREPARED Dataset Version/Publication 并将 Intent 推进 PUBLISHING；最终 Publish 通过 Pointer CAS，在同一事务更新 Pointer、Dataset Version、Publication、Intent 和审计。已覆盖幂等重试、事务回滚、同一 Publication 并发请求、不同 Publication 争抢同一 Pointer 的并发胜者/冲突者裁决。
6. CI Run [48740713741](https://github.com/david606/data-platform/actions/runs/48740713741) 为 SUCCESS；`DatasetPublicationPreparationServiceIntegrationTest` 实际执行 11 项，0 failures、0 errors、0 skipped。该 Run 同时验证 Maven Reactor、Compose 构建、MySQL/Kafka、服务启动、Nacos 注册/注销及 Task Control → Worker Runtime 跨服务 Smoke。此证据不等同于 Doris 物理写入或查询可见性验收。
7. 物理输出验证已形成首个可执行闭环：Manifest Resolver 返回的 Claim Generation 与正文身份一致性校验已实现；V8 将 Claim Generation 持久化到 `dataset_output_manifest`，Validation Snapshot Loader 在同一 MySQL 一致性快照中读取并提供给规则上下文。
8. `PhysicalOutputVerifier` SPI、`LocalFilePhysicalOutputVerifier` 本地适配器及必需规则 `PHYSICAL_OUTPUT_INTEGRITY/1` 已实现。规则由固定 Rule Set 精确选择，经 Rule Registry、Execution Service、Coordinator 和 Completion Service 执行；真实 MySQL 集成测试覆盖物理对象存在且证据匹配时 PASSED、对象缺失时 FAILED、Row Count 无法证明时 INDETERMINATE。CI Run [48777497829](https://github.com/david606/data-platform/actions/runs/48777497829) SUCCESS，新增集成测试 3 项均通过。
9. 本地验证器目前只支持 Worker Runtime 模拟输出使用的 `localobject://` 文件对象和固定 Schema 指纹；对于不透明文件声明 Row Count 时明确返回 INDETERMINATE。该实现不是 Doris Adapter，也不证明 Doris 物理对象完整性。
10. Data Service 的 Published Pointer 解析边界已实现：Platform Management 通过 `GET /internal/datasets/{datasetId}/published-version` 在只读 REPEATABLE READ 快照内核对 Pointer、COMMITTED Publication、AVAILABLE Dataset Version、Manifest Digest 和成员数量；Data Service 通过独立 HTTP Client 获取共享契约快照，并提供内部 `GET /internal/datasets/{datasetId}/read-resolution`。真实 MySQL Publication 集成测试和 Data Service HTTP Client 测试通过 CI Run [48779898200](https://github.com/david606/data-platform/actions/runs/48779898200)。
11. 当前仍未完成：真实 Doris Adapter/Writer/Verifier/Reader、Data Service 基于固定快照执行 Doris 查询并返回业务数据、Publication PREPARED 崩溃恢复/自动恢复、回滚 Publication、生产级权限/运维告警与 Doris 故障矩阵验证。当前 Read Resolution 只返回不可变版本和 Manifest 成员，不执行 Doris SQL。PREPARED 自动恢复仍必须保持关闭。

下一阶段建议顺序：
1. 明确 Doris Writer/Verifier 的输出契约、物理版本隔离、完成证明和 Manifest 生成边界，再实现真实 Doris Adapter；不以 Mock 或 MySQL 测试替代 Doris 验证。
2. 实现 Data Service Doris Reader/Query Adapter，消费 Read Resolution 固定的 Dataset Version 和 Manifest 成员；查询期间不得重新解析 Pointer，也不得接受调用方任意表名/SQL。
3. 补齐 PREPARED 崩溃恢复与历史 Publication 诊断路径；恢复前必须重新核验 Accepted Result 和物理对象，不得自动放行。
4. 最后执行目标 Doris 版本/拓扑下的并发、可见性、故障恢复、回滚与清理验证，并据此评审 ADR-0005。

以上状态依据本分支代码与 CI Run 48779898200 核验；未连接用户本地环境或生产数据库。

## 13. 版本记录
| V1.1 | Proposed / 未实现 | 增加 MySQL 逻辑持久化模型、事务边界、Doris 物理版本隔离候选与验证矩阵 |
| V1.2 | Partially implemented | 接入 U03 独立 MySQL Schema/账号、DataSource、Flyway 与新旧数据卷初始化/升级路径 |
| V1.3 | Implementation submitted / pending verification | Output Manifest V1 Parser、Manifest Registration 内部接口、事务内原子登记、不可变幂等和存储对象版本持久化 |
| V1.4 | Proposed / state-machine alignment; control-plane implementation partially verified | 明确 OPEN 为唯一初始状态；当前分支已实现 Validation、Preparation、Publish 的主要控制面路径，真实 Doris Writer、查询解析与 PREPARED 恢复仍未完成 |


| 版本 | 状态 | 说明 |
|---|---|---|
| V1.0 | Proposed / 未实现 | 定义首期逻辑状态机、内部接口、幂等、CAS、查询版本固定与验收场景 |

## 14. Output Manifest 正文读取与摘要语义（工程实现约束）

### 14.1 两类摘要不得混用

- `dataset_write_intent.worker_result_digest` 保存 Task Control 已接受的 Worker 执行结果摘要，来源是 Accepted Execution Result 的 `resultDigest`。
- `dataset_output_manifest.manifest_digest` 保存 Manifest 正文自身的 SHA-256 摘要，用于验证受控引用读取到的 Manifest 字节内容。
- 两者属于不同对象、不同语义；除非未来某个明确版本的 Worker 输出契约显式定义二者相等，否则禁止直接比较、复制或互相替代。
- 登记请求中的 `manifestRef` 必须与 Write Intent 固定的 `worker_output_manifest_ref` 完全一致。登记请求不能借由另一个引用替换已接受的 Worker 输出。
- Manifest 摘要按存储读取返回的原始字节计算 SHA-256；首期不对 JSON 重新序列化后计算摘要，避免字段顺序、空白和转义差异改变摘要语义。

### 14.2 Manifest Resolver 边界

Publication Control 通过内部 `OutputManifestResolver` 端口读取正文，不直接依赖对象存储 SDK、文件系统或 Doris SDK。

Resolver 的输入是已固定的 `manifestRef`；输出至少包含：
- 原始正文 bytes；
- 存储端返回的不可变对象版本/代次（若底层存储提供）；
- 受控读取结果，不允许把任意外部 URL 当作可直接访问的地址。

Resolver 不负责决定发布状态，不写 Publication Control 数据库，也不解释 Task/Attempt 是否有发布资格。摘要计算、正文 Schema 解析、执行身份核对和关系表持久化由 Publication Control 完成。

首期若尚无真实存储实现，只允许在测试中注入确定性的 Fake Resolver；生产启动必须因缺少 Resolver 实现而失败，禁止使用空实现、客户端传入对象明细回退或跳过摘要验证。

### 14.3 最小正文语义

Manifest 正文至少描述：
- `manifestId`、`manifestVersion`；
- `taskId`、`attemptId`、`fencingToken`；
- 非空 `members` 数组；
- 每个成员的 `objectKey`、`logicalObjectId`、`objectKind`、`physicalLocator`、`physicalObjectVersion`、`schemaDigest`；
- 可选的 `contentDigest`、`rowCount`、`byteSize`。

成员 `objectKey` 在同一 Manifest 内唯一；物理定位必须属于该 Attempt 的隔离命名空间。正文解析时拒绝缺失必填字段、重复 objectKey、非法摘要格式、负数计数/大小和不支持的 Schema Version。对象类型的允许值由版本化 Manifest Schema 定义，不得由 Controller 临时猜测。

Manifest 的 `manifestVersion` 对应持久化字段 `manifest_schema_version`。正文中的执行身份必须与 Write Intent 固定的 taskId、attemptId、fencingToken 完全一致。

### 14.4 登记预检与本地事务

1. 在 Publication Control 本地事务外读取 Write Intent，并确认状态为 `OPEN`；其他状态不得开始首次 Manifest 登记。
2. 使用 Intent 固定的执行身份向 Task Control 查询 Accepted Result；只接受身份完全匹配且 outcome 为 `SUCCEEDED` 的结果，并核对返回的输出引用/执行摘要与 Intent 快照一致。Task Control 不可用时失败关闭。
3. 要求请求 `manifestRef` 与 Intent 的 `worker_output_manifest_ref` 完全相等；通过 Resolver 读取原始正文，计算 SHA-256 并与请求 `manifestDigest` 比较。
4. 解析并校验正文 Schema、Manifest 身份和成员；不在数据库事务内进行远程存储读取。
5. 在单个 Publication Control MySQL 本地事务中锁定 Intent，重新检查其状态和绑定字段；插入 Manifest 主记录、全部成员明细、状态迁移审计，并推进到 `OUTPUT_REGISTERED`。任何一步失败都回滚全部本地写入。
6. 相同 Intent、Manifest ID、Manifest 摘要且正文身份/成员一致的重试返回既有记录；同一 Intent 已有不同 Manifest 或摘要/成员不一致时返回 `MANIFEST_IMMUTABLE_CONFLICT`，不更新或删除既有记录。
7. Resolver 读取到的正文版本与首次登记不同、或同一引用内容发生变化时，不覆盖既有登记；按摘要冲突处理并保留诊断证据。

本操作不运行 Validation、不创建 Dataset Version 或 Publication、不修改 Published Pointer，也不触碰 Doris。

### 14.5 失败与重试语义

- 引用不存在：`MANIFEST_NOT_FOUND`。
- 引用读取超时、权限服务不可用或存储状态不确定：返回可重试的依赖不可用错误；不得伪装成 `MANIFEST_NOT_FOUND`。
- 原始正文摘要不匹配：`MANIFEST_DIGEST_MISMATCH`，拒绝登记。
- 正文 Schema、执行身份或成员约束不满足：返回稳定的 Manifest 格式/身份错误，拒绝登记。
- 同一 Intent 已登记不同内容：`MANIFEST_IMMUTABLE_CONFLICT`。
- 数据库事务失败：不留下 Manifest 主记录、部分成员或状态审计；调用方使用原登记身份重试。

### 14.6 Manifest Schema V1 对象类型与物理定位策略

- 首期 `manifestVersion` 固定为字符串 `1`，对应数据库 `manifest_schema_version = '1'`；解析器拒绝未支持的版本，不对未知版本降级解析。
- V1 的 `objectKind` 只允许 `TABLE`、`PARTITION`、`OBJECT`。该枚举描述通用逻辑对象，不绑定 Doris 的表类型、分区实现或对象存储产品。
- `physicalLocator` 是受控物理定位符，不是任意 URL。解析器必须调用显式注入的 `AttemptPhysicalLocatorValidator`，由对应存储策略同时验证受支持的定位符协议/格式及 `taskId + attemptId + fencingToken` 命名空间归属。
- 未配置物理定位校验策略、定位符协议不受支持、属于其他 Attempt 或无法确定归属时，一律拒绝解析；不得提供默认放行策略。具体定位符语法由后续物理存储适配设计定义，不在通用 Manifest Schema 中写死。
- Parser 只执行原始正文的 UTF-8/JSON、必填字段、长度/ASCII、摘要格式、非负计数、成员唯一性、Schema 版本、执行身份和策略委托校验；不计算正文摘要、不访问数据库、不读取物理对象。


### 14.7 Manifest Registration 工程落地边界

- 内部接口：`POST /internal/write-intents/{writeIntentId}/manifest`。请求只包含 `manifestRef`、`manifestDigest` 和 `actorId`；禁止由客户端直接提交 Manifest 成员明细。
- 能力开关：`platform.publication.manifest-registration.enabled`，默认关闭。启用时必须同时装配真实 `OutputManifestResolver` 和 `AttemptPhysicalLocatorValidator`；缺少任一依赖时应用启动失败。不得将测试 Fake 注册为生产实现。
- 登记服务在事务外读取 Intent、查询 Task Control Accepted Result、读取 Resolver 原始正文、计算摘要并调用 Parser；进入事务后锁定 Intent，复核执行绑定和状态。
- 本地事务写入 `dataset_output_manifest`、`dataset_manifest_object`、`dataset_publication_state_transition`，并将 Intent 从 `OPEN` 推进到 `OUTPUT_REGISTERED`，reason code 为 `OUTPUT_MANIFEST_REGISTERED`。状态更新、成员插入或审计任一步失败，全部回滚。
- Resolver 提供的可选存储对象版本通过 Flyway V5 列 `dataset_output_manifest.storage_object_version` 保存；Resolver 解析得到的 Claim Generation 必须与 Manifest 正文及物理 Locator 一致。
- Flyway V8 新增可空正整数列 `dataset_output_manifest.claim_generation`，用于持久化 Resolver 绑定的执行代次；旧版无代次 Manifest 保留 NULL 兼容。Validation Context Snapshot Loader 从同一 REPEATABLE READ 快照读取该列，规则不得重新解析可变 Manifest。
- 相同 Intent、Manifest ID、原始正文摘要、引用、Schema 版本、存储对象版本、Claim Generation 和成员数量重试时返回既有登记；任何差异均拒绝覆盖并返回 `MANIFEST_IMMUTABLE_CONFLICT`。


### 14.8 物理输出验证 SPI 与首期本地实现

- `PhysicalOutputVerifier` 是 Manifest 登记之后、Validation 期间调用的物理验证端口。输入必须绑定 Task、Attempt、Fencing Token、Claim Generation、Manifest ID/Digest 和单个 Manifest Member；不允许只按路径验证后跨执行复用。
- 结果只有 `VERIFIED`、`NOT_FOUND`、`MISMATCH`、`INDETERMINATE` 四类。确定性缺失/证据冲突映射为规则 FAILED；存储依赖或证据不足映射为 INDETERMINATE；只有所有成员均 VERIFIED 才能返回 PASSED。
- `PHYSICAL_OUTPUT_INTEGRITY/1` 是必需规则实现，但是否参与某次验证由创建 Validation Run 时固定的 Rule Set 决定。Rule Set 未包含该规则时，不得声称该 Run 执行了物理完整性验证；Rule Set 包含但进程未装配精确版本实现时必须失败关闭。
- `PHYSICAL_OUTPUT_INTEGRITY/2` 与固定 Rule Set `DATA_PLATFORM_POC/2` 对应 Worker Output v2 内容契约（Contract `poc.worker-output/v2`、Schema `worker-output-v2`、Query `orders.search/v3`；Schema Digest `fbedd0a546d42914c3aba5c046c2b4e24c33a7e04d1b9df5a8f486df45dc991c`）。除 v1 的版本、Content Digest、Byte Size 校验外，还通过 `platform-contracts` 中与 Worker Writer、Data Service Reader 共用的 `WorkerOutputContentContract` 严格校验 UTF-8、JSON object、`rows` 数组与每行非空白字符串 `order_id`，并要求 Manifest `rowCount` 等于 `rows` 长度。确定性内容/证据错误映射为 FAILED，存储暂时不可读保持 INDETERMINATE。`DATA_PLATFORM_POC/1` 与 v1 规则、v1 已发布历史不变；验证接口通过可选 `ruleSetVersion`（仅允许 `1`、`2`，缺省 `1`）选择规则集。以上为代码与单元测试范围，真实 MySQL/Doris 集成与 CI 端到端验证以对应执行记录为准。
- `LocalFilePhysicalOutputVerifier` 仅在 `platform.publication.manifest-registration.enabled=true` 时装配，与本地 Manifest Store 使用同一受控根目录配置。它读取本地对象并复算 SHA-256，核验对象版本、Schema Digest、Content Digest、Byte Size 和执行代次；无法证明的 Row Count 返回 INDETERMINATE。
- 当前本地模拟 Schema 指纹仅用于工程联调，不可作为 Doris Schema 校验依据。Doris Writer/Verifier 必须单独实现引擎侧对象身份、Schema/内容/计数证据，并通过 Doris 目标版本真实集成测试。
- 该验证规则不执行发布、不更新 Pointer、不恢复 PREPARED Publication。物理验证通过只是 READY_TO_PUBLISH 的必要条件之一，不等于 Dataset Version 已发布或可查询。
