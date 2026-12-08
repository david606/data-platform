# Dataset Publication Control 接口与状态机契约 V1.0

> 文档类型：架构接口契约提议  
> 状态：Proposed（待评审；未实现）  
> 适用工程：`david606/data-platform`  
> 上位依据：[应用架构](02-application-architecture.md)、[数据写入与数据集发布架构专项](05-data-write-and-publication.md)  
> 相关决策：[ADR-0004：任务执行权与结果裁决](../decisions/ADR-0004-task-execution-authority-and-result-fencing.md)、[ADR-0005：数据集写入与发布协议](../decisions/ADR-0005-dataset-write-and-publication-protocol.md)

本文把 Dataset Publication Control 的逻辑状态、状态迁移、内部接口和并发语义收敛为可实现契约。它不代表接口、数据库表、事件或 Doris Adapter 已经实现，也不替代 ADR-0005 的批准。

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
| `OPEN` | 已创建，等待输出 Manifest | `OUTPUT_REGISTERED`、`ABORTED` |
| `OUTPUT_REGISTERED` | Manifest 已登记且不可变 | `VALIDATING`、`ABORTED` |
| `VALIDATING` | 执行发布前验证 | `READY_TO_PUBLISH`、`REJECTED` |
| `READY_TO_PUBLISH` | 必需验证通过，等待发布提交 | `PUBLISHING`、`CONFLICTED`、`ABORTED` |
| `PUBLISHING` | 正在执行 CAS 发布提交 | `PUBLISHED`、`CONFLICTED`、`FAILED_RETRYABLE`、`FAILED_FINAL` |
| `FAILED_RETRYABLE` | 可恢复的发布控制/适配器故障 | `PUBLISHING`、`ABORTED` |
| `PUBLISHED` | 已发布，终态 | 无 |
| `REJECTED` | 身份、结构、完整性或质量门禁失败，终态 | 无 |
| `CONFLICTED` | 预期前置版本不匹配或并发冲突，终态 | 无 |
| `FAILED_FINAL` | 不可恢复失败，终态 | 无 |
| `ABORTED` | 经授权主动终止，终态 | 无 |

状态迁移必须通过 Publication Control 的状态机命令执行，不能由 Worker 或调用方直接设置状态。终态不允许原地重开；需要重新处理时创建新的 Write Intent。

`FAILED_RETRYABLE` 只用于可证明没有完成 Published Pointer 原子提交的故障。如果调用方在提交响应前断连，必须先按 `publicationId` 查询最终事实，不能盲目发起新的发布。

### 3.2 Validation Result

Validation Result 是不可变记录，不复用同一记录覆盖新结果：

- `PASSED`：该次 Validation Run 的全部必需规则通过。
- `FAILED`：至少一条必需规则失败。
- `INDETERMINATE`：依赖服务不可用、超时或无法确认对象状态；不等价于通过，也不应直接判定数据内容错误。

`INDETERMINATE` 可以通过新的 Validation Run 重试；每次重试生成新的 `validationRunId`，并固定同一 Manifest Digest、Dataset Contract Version 和规则集版本。只有最新且与当前 Intent 绑定的必需验证结果为 `PASSED`，Intent 才能进入 `READY_TO_PUBLISH`。

### 3.3 Publication 状态

| 状态 | 含义 |
|---|---|
| `PREPARED` | 已建立发布请求及候选 Dataset Version，尚未切换可见指针 |
| `COMMITTED` | Pointer 与 Publication Record 已在同一控制存储原子提交 |
| `CONFLICTED` | CAS 前置条件失败，未改变当前 Pointer |
| `FAILED` | 发布未提交且不能自动恢复，保留失败原因 |

`PREPARED` 不是可见状态。Data Service 不得返回 PREPARED 的 Dataset Version。`COMMITTED` 与 Published Pointer 更新必须同一事务提交，不允许先写指针后补发布记录，或相反。

回滚也创建新的 Publication，记录 `publicationType=ROLLBACK`，指向一个仍保留且验证有效的历史 Dataset Version；不得删除或改写历史 Publication。

## 4. 状态迁移规则

### 4.1 创建 Intent

创建时必须校验 Dataset 存在且可写、调用身份具有权限、任务执行身份字段完整、Pipeline/输入/Schema 版本固定。创建时由 Publication Control 读取当前 Published Pointer，保存为 `expectedPointerRevision` 与 `expectedDatasetVersion`。调用方可以可选提交预期 Pointer Revision 作为前置条件；未提交时以服务端创建事务读取到的当前值为准，避免调用方先读后写产生竞态。

创建操作必须携带 `Idempotency-Key`。相同调用方作用域、相同幂等键和相同请求摘要返回原 `writeIntentId`；相同键但请求摘要不同，返回 `IDEMPOTENCY_KEY_REUSED`。

### 4.2 登记 Manifest

登记前必须确认 Task Control 已接受该 `taskId + attemptId + fencingToken` 的成功结果，并核对 Manifest 中的执行身份。Manifest 的所有物理对象引用必须属于该 attempt 的隔离命名空间。

同一 Intent 重复提交相同 `manifestId + manifestDigest` 是幂等成功；提交不同摘要视为身份冲突，返回 `MANIFEST_IMMUTABLE_CONFLICT`，不得覆盖原 Manifest。

### 4.3 执行验证

验证至少包含：执行身份、目标 Dataset/Schema、Manifest 成员完整性、对象存在性与摘要、计数/结构、Dataset Contract 规则、发布权限、当前 attempt 接受状态和预期 Pointer。

外部依赖超时或不可用时结果为 `INDETERMINATE`；禁止 fail-open。必需规则失败则 Intent 进入 `REJECTED`。只有全部必需规则通过才能进入 `READY_TO_PUBLISH`。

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

## 10. 版本记录

| 版本 | 状态 | 说明 |
|---|---|---|
| V1.0 | Proposed / 未实现 | 定义首期逻辑状态机、内部接口、幂等、CAS、查询版本固定与验收场景 |
