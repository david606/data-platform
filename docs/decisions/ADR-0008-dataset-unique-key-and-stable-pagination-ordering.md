# ADR-0008：Dataset Read Contract 唯一键与稳定分页排序语义

- **状态**：Proposed（待评审批准）
- **日期**：2026-12-13
- **决策范围**：逻辑对象唯一键声明、Dataset Version 唯一性验证、Query Definition 稳定排序、分页快照固定、摘要与历史兼容
- **前置调查**：[分页稳定排序键契约方案比较](../investigation/query-pagination-key-contract-options.md)、[分页稳定性审查](../investigation/query-pagination-stability-review.md)
- **相关契约**：Dataset Read Contract、Query Definition、Dataset Publication Control、PhysicalReader SPI
- **相关决策**：ADR-0005（数据集写入与发布协议，当前仍为 Proposed）、ADR-0007（查询执行超时与取消边界，当前仍为 Proposed）

## 1. 背景

当前 Dataset Read Contract 的 `FieldDefinition` 只描述字段身份、逻辑类型、可空性及 DECIMAL 精度；`LogicalObjectDefinition` 只包含逻辑对象、字段和物理映射。契约没有声明数据行的唯一键。

当前 Query Definition 通过 `SortTemplate` 声明可选排序字段和方向，但没有引用唯一键，也没有默认排序、NULL 排序规则或稳定分页承诺。Query Capability 的 `sortable` 只表示字段可排序，不表示该字段唯一。

MockPhysicalReader 在显式排序字段比较相等时保留本次输入顺序。稳定排序算法只能保留本次输入顺序，不能保证不同请求的 Reader 输入顺序相同。现有 Reader 分页完整性检查能发现单页返回行数不符合契约，但不能阻止排序不稳定造成跨页重复或遗漏。

因此，分页稳定性必须建立在三个独立条件之上：

1. Dataset Read Contract 声明逻辑对象的唯一行身份；
2. Query Definition 规定能形成确定全序的排序语义；
3. 分页会话读取同一个不可变 Dataset Version，且 Reader 实现相同的比较语义。

## 2. 决策问题

1. 唯一键由哪个契约对象声明，如何表达复合键？
2. 唯一性保证的范围是单个物理成员还是整个逻辑对象？
3. 契约声明如何转化为候选 Dataset Version 的可验证事实？
4. NULL、字段类型和比较规则如何影响唯一性及排序？
5. Query Definition 如何保证用户排序相同的行仍具有确定顺序？
6. 无用户排序时如何分页？
7. 多次分页请求如何固定同一 Dataset Version？
8. 新增语义如何进入 Contract Digest、Query Digest 和历史定义兼容路径？

## 3. 提议决策

### 3.1 唯一键归属与表达

- 唯一键由 Dataset Read Contract 中的 `LogicalObjectDefinition` 声明。它属于逻辑对象语义，不属于单个 FieldDefinition，也不由 Query Definition 自行发明。
- 建议为 LogicalObjectDefinition 增加 `uniqueKeys` 概念集合。每个键至少包含稳定的 `keyId`、有序且非空的 `fieldIds`、唯一性作用域、NULL 策略和比较语义标识。
- 一个键可以由一个或多个字段组成；字段顺序是契约语义的一部分，必须保留在 canonical content 和摘要中。
- 同一个 LogicalObjectDefinition 内的 `keyId` 必须唯一。键不得引用不存在的字段、重复字段或空字段集合。
- 不在 FieldDefinition 上增加 `isPrimaryKey`/`isUnique` 布尔标记；单字段属性无法正确表达复合键，也无法表达作用域和验证责任。
- 唯一键是逻辑行身份约束，不等价于物理数据库主键、索引或分桶键。物理存储实现可以不同，但必须满足相同的逻辑契约。

建议概念结构（字段名和 JSON Schema 尚待实现设计确认）：

```text
LogicalObjectDefinition
  logicalObjectId
  fields
  physicalMapping
  uniqueKeys[]
    keyId
    fieldIds[]             # 有序字段 ID，可表达复合键
    scope                  # V1: LOGICAL_OBJECT
    nullPolicy             # V1: REJECT_NULL
    comparisonProfile      # 显式、版本化的比较语义
    enforcement            # V1: PUBLISH_VALIDATION_REQUIRED
```

### 3.2 唯一性作用域

- V1 唯一键作用域固定为 `LOGICAL_OBJECT`：对一个逻辑对象完整可见的数据行集合，键值组合必须唯一。
- 如果逻辑对象由多个物理成员共同组成，唯一性检查必须覆盖合并后的逻辑对象集合。分别验证各物理成员内部唯一，不能推导出跨成员全局唯一。
- 不提供 `PHYSICAL_MEMBER` 作为稳定分页键的合格作用域。仅在单个物理成员内唯一的键，不能作为整个逻辑对象的 tie-breaker。
- 当前实现模型的具体物理成员表达方式由后续存储映射设计确定；本 ADR 不假设当前已有跨物理成员合并实现，也不改变 PhysicalMapping 现有结构。

### 3.3 唯一性声明与数据验证分离

- Dataset Read Contract 中的 unique key 表示数据必须满足的逻辑约束，不是数据已经满足约束的证明。
- 每个候选 Dataset Version 在发布前必须对其所有被声明为稳定分页键的唯一键执行完整逻辑对象范围验证。验证必须覆盖该逻辑对象的全部成员及合并后的完整行集合。
- 验证证据必须包含可独立校验的完整成员集合摘要。该摘要应基于规范化排序后的成员身份生成，并覆盖逻辑对象归属、成员标识及其物理版本等足以固定扫描输入范围的信息。
- 每个验证 attempt 必须独立证明其扫描范围完整；若无法核对成员集合、完整扫描行数或必要的输入范围证据，结果必须为 `INDETERMINATE`。不得将不同 attempt 的部分成员扫描结果拼接成 `PASSED`，除非未来另行定义可证明完整的分片证明协议。
- V1 不允许仅凭成员内部唯一性推导逻辑对象全局唯一。分区级或成员级验证结果只有在未来能够提供可证明的键值域互斥证据时，才可作为全局验证的组合输入；本 ADR 不预先授权此类优化。
- 验证结果采用不可变验证证据，至少包含：
  - `validationId`、`attemptId`、最终状态和完成时间；
  - `datasetId`、`datasetVersionId`、`manifestId`、`manifestDigest`、`manifestSchemaVersion`；
  - 完整 Contract Identity/Digest、`logicalObjectId`、`keyId`、有序 `fieldIds`；
  - `comparisonProfile`、唯一性规则版本、验证器实现版本；
  - 被检查的成员集合身份、扫描行数和验证结果摘要。
- 验证状态至少区分 `PASSED`、`FAILED`、`INDETERMINATE`。只有所有身份字段与当前候选版本完全匹配的 `PASSED` 证据，才可满足发布门禁。
- 重复键、NULL、类型不匹配属于 `FAILED`。超时、取消、资源不足、依赖不可用、验证器崩溃、结果不完整或无法证明覆盖完整数据范围，属于 `INDETERMINATE`；二者均不得通过发布门禁。
- 新的 Dataset Version、Manifest、Contract Digest、key 定义、comparisonProfile 或验证器规则版本，均使不匹配的旧证据失效。重试必须产生新的 attempt 身份，不能将前一次部分扫描结果合并成通过结论，除非验证器能够证明该组合完整且属于同一不可变输入身份。
- V1 的发布门禁要求完整验证；不得因成本、超时或资源压力跳过验证，也不得把未知状态转换为通过。异步执行可以作为实现方式，但候选版本在证据达到 PASSED 前不可发布。
- 验证成本、并发配额、资源隔离、扫描策略和可证明的增量验证方式由后续实现设计量化；这些优化不得改变全逻辑对象唯一性语义。
- 唯一性验证应作为 Dataset Publication Control 的发布门禁能力设计；在 ADR-0005 仍为 Proposed 且物理写入链路未验收的阶段，本 ADR 不声称该门禁已经实现。
- 本 ADR 所要求的唯一性验证证据是**新增的专用证据模型/规则上下文**，不能视为当前通用 Validation Run 已具备的能力。当前实现的 Validation Run 固定 Write Intent、Manifest、Contract Version 和 Rule Set；现有 Context Loader 虽加载 Manifest 成员及 datasetId 等属性，但尚未结构化提供完整 Contract Identity/Digest、logicalObjectId、keyId、有序 fieldIds、comparisonProfile、唯一性规则版本和验证器实现版本，也没有实现全逻辑对象唯一性扫描。
- 候选 Dataset Version 身份必须在唯一性验证开始前固定，并与 Manifest、Contract、成员集合不可变绑定；若现有发布时序不能在验证前分配最终 datasetVersionId，则必须定义稳定的候选发布身份，并证明其与最终 Dataset Version 一一对应且不可替换。验证通过后不得将证据复用到另一候选版本。
- 当前 Validation Run 在 Write Intent 的 VALIDATING 阶段执行，通用 Rule Outcome 的 PASSED/FAILED/INDETERMINATE 只提供门禁状态，不单独证明扫描覆盖了逻辑对象的完整成员和完整行集合。新增唯一性规则必须提交可审计的扫描范围、成员集合身份、扫描行数和结果摘要。
- Reader 查询时不得临时扫描并推断唯一键，也不得在发现重复时静默选择其中一行。
 
### 3.3.1 与 Dataset Publication Control 的强制门禁衔接

- 唯一性验证必须成为平台强制发布义务，不能仅依赖调用方选择的通用 Validation Rule Set。对候选 Dataset Version 所绑定的精确 Contract，Publication Control 必须枚举其中所有 `enforcement=PUBLISH_VALIDATION_REQUIRED` 的 unique key，并为每个 `logicalObjectId + keyId` 生成不可省略的必需验证义务。
- 通用 Rule Set 可以承载物理完整性、结构和其他质量规则，但不得通过省略唯一性规则、将唯一性规则标记为 optional、使用 `SKIPPED` 或选择不含唯一性规则的 Rule Set 绕过本 ADR。Rule Set 登记、Validation Run 启动和完成裁决必须核对平台生成的必需义务集合；规则集合不完整、规则版本不匹配或证据缺失时不得进入 `READY_TO_PUBLISH`。
- 唯一性验证必须产生专用、不可变、可独立校验的逐键证据。每条证据至少绑定：`validationRunId`、独立 `attemptId`、`datasetId`、候选 `datasetVersionId`、`manifestId`/`manifestDigest`/`manifestSchemaVersion`、完整 Contract Identity/Digest、`logicalObjectId`、`keyId`、有序 `fieldIds`、`comparisonProfile`、唯一性规则版本、验证器版本、完整成员集合摘要、扫描行数和结果摘要。通用 Rule Outcome 的 `PASSED` 只能表达规则状态，不能替代上述范围证明。
- 候选 Dataset Version 身份必须在 Validation Run 启动前分配并持久化，且与 Write Intent、Manifest、Contract 和成员集合建立不可变的一一绑定。可以在物理 Dataset Version 行创建前使用独立候选身份记录；验证完成后创建 Dataset Version 时必须复用该记录中的同一个 ID。仅在验证后根据 Write Intent 确定性计算一个 ID，不构成验证前已固定的持久化身份。
- Validation Run 必须绑定候选 Dataset Version ID、完整 Contract Identity/Digest、Manifest Schema Version/Digest、成员集合摘要、平台生成的唯一性义务集合摘要，以及不可变 Rule Set 身份/定义摘要。只绑定 `contractVersion`、Manifest ID/Digest 和调用方提供的 Rule Set ID/Version 不足以证明验证输入与候选版本一致。
- 唯一性验证读取输入时，必须在单一一致性快照中读取候选身份、Write Intent、精确 Contract、Manifest 主记录及全部成员，并在事务结束后执行扫描。Manifest、候选身份和 Contract 在验证期间不可替换；完成提交时必须再次核对同一身份。每个 attempt 独立覆盖完整逻辑对象范围；旧 attempt 的局部扫描结果不得合并到新 attempt。
- `VALIDATING → READY_TO_PUBLISH` 只允许在同一事务内完成以下裁决后发生：通用必需规则全部通过；每个平台生成的 unique-key 验证义务均有完整、匹配的 `PASSED` 专用证据；证据绑定的候选版本、Contract、Manifest 和成员集合摘要与当前 Write Intent 完全一致；Run 执行令牌及租约仍有效。任一键重复、键值 NULL 或类型/精度不符合规则时为 `FAILED`；扫描不完整、超时、取消、资源不足或依赖不可用时为 `INDETERMINATE`。
- Dataset Publication Preparation 和最终 Published Pointer 提交必须重新锁定并核验选定 Run、候选身份及全部逐键证据；不能只检查通用 Run 的 `result=PASSED`、Manifest 成员数量或摘要。任何证据缺失、重复、过期、身份不匹配或候选 ID 不一致均必须拒绝准备/提交。发布准备和最终提交不得存在绕过唯一性门禁的备用入口，包括回滚以外的直接创建 Dataset Version/Publication 路径。
- 候选身份登记、Validation Run 创建/完成、Intent 状态迁移、选定 Run 固定、Publication Preparation 和最终提交必须定义一致的行锁顺序与事务边界。状态迁移采用条件更新和状态修订号；执行租约/令牌用于隔离旧 attempt；事务冲突、死锁重试或服务重启均不得把旧 attempt 的部分结果解释为新 attempt 的完整通过。
- 当前通用 Validation Rule Set 可由调用方登记任意规则成员；当前完成服务只按该 Rule Set 的 required 标志聚合结果。现有 Publication Preparation/最终提交只核对选定 Run 为 `COMPLETED/PASSED` 及 Manifest/Contract Version 等字段，没有核验逐键唯一性证据或强制唯一性规则覆盖。因此，当前通用 Validation 通过尚不能满足本 ADR 的稳定分页发布门禁；在上述强制衔接实现并验收前，不得启用稳定分页唯一键能力。



### 3.3.2 候选版本身份、验证义务与逐键证据模型

以下为本 ADR 的建议控制面模型。表名为逻辑设计名称，最终物理表名、列类型和 Migration 顺序在实现设计评审中确认；本节不表示模型或运行时代码已经实现。

**A. Candidate Dataset Version Identity**

- 在首次 Validation Run 启动前，Publication Control 必须为当前 Write Intent 创建一条不可变 Candidate Identity 记录，并分配最终将用于 `dataset_version.dataset_version_id` 的 `candidateDatasetVersionId`。
- 一个 Write Intent 最多对应一个 Candidate Identity。验证重试复用同一候选 ID；如果 Manifest、Contract、成员集合或输出 Schema 发生变化，必须创建新的 Write Intent 和候选身份，不得修改旧候选记录。
- Candidate Identity 至少固定：
  - `candidateDatasetVersionId`、`datasetId`、`writeIntentId`；
  - Manifest 的 `manifestId`、`manifestSchemaVersion`、`manifestDigest`、`claimGeneration`（若存在）；
  - 完整 Contract Identity：`datasetId`、`contractId`、`contractVersion`、Contract `schemaVersion`、`digestProfile`、`contractDigest`；
  - 独立的输出 `outputSchemaVersion`；
  - `memberSetDigest` 及其规范化算法版本；
  - Candidate Identity 自身的规范化摘要及算法版本。
- Contract `schemaVersion` 与输出 `outputSchemaVersion` 是不同概念，必须使用不同字段持久化。不得复用当前 Write Intent/Dataset Version 中表示输出 Schema 的 `schema_version` 来冒充 Contract schemaVersion。
- `memberSetDigest` 从 Manifest 完整成员集合生成。成员先按稳定的逻辑对象与成员身份排序，再对规范化成员投影计算摘要；投影至少覆盖 `logicalObjectId`、`objectKey`、`objectKind`、存储引擎/Profile、物理对象版本、Schema Digest、可用的 Content Digest、行数/字节数及物理定位符的摘要。摘要必须能检测成员增删、替换、路由或物理版本变化；不得把含凭据的原始定位符复制进新的审计字段。
- Candidate Identity 记录是验证输入的固定锚点，不另行复制一套 Write Intent 状态机。Candidate 的验证/发布阶段由关联 Write Intent、Validation Run、Publication 的权威状态表达。
- Publication Preparation 创建正式 Dataset Version 时，必须使用 Candidate Identity 已分配的 `candidateDatasetVersionId`；不得重新生成 ID。Dataset Version 必须通过数据库约束或事务内强校验引用同一 Candidate Identity，并核对其 Manifest/Contract/成员摘要。
- Candidate Identity 一经创建不可更新或删除。验证失败、超时或取消后，重试仍使用同一候选身份；若输入身份发生变化则新建 Write Intent，不得在旧候选上覆盖身份字段。

**B. Platform-generated Unique Key Validation Obligation**

- Candidate Identity 创建时，Publication Control 使用该候选绑定的精确 Contract canonical content，按 `logicalObjectId + keyId` 枚举所有 `enforcement=PUBLISH_VALIDATION_REQUIRED` 的 unique key，并生成不可变 obligation 集合。
- 每条 obligation 至少固定 `obligationId`、`candidateDatasetVersionId`、`logicalObjectId`、`keyId`、有序 `fieldIds`、`scope`、`nullPolicy`、`comparisonProfile`、Contract Identity/Digest、唯一性规则版本和验证器版本。键定义摘要必须覆盖这些语义字段。
- obligation 集合摘要按 `logicalObjectId + keyId` 的稳定顺序计算，并写入 Candidate Identity 和 Validation Run。集合生成后不可增删改；契约中必需键集合发生变化必须产生新 Contract 身份和新候选。
- 没有任何必需 unique key 的 Contract 可以正常发布，但不能据此宣称该逻辑对象具备 ADR-0008 稳定分页键保证；查询绑定仍须检查是否存在可用且已验证的键。
- Unique Key Obligation 不作为调用方可裁剪的普通 Rule Set 成员。通用 Rule Set 继续负责其自身的物理完整性/质量规则；唯一性义务由平台独立生成、执行和裁决，Rule Set 的 optional/SKIPPED 语义不能作用于这些义务。

**C. Validation Run 与 attempt 绑定**

- 每次 Validation Run 创建时固定 `candidateDatasetVersionId`、Candidate Identity Digest、完整 Contract Identity/Digest、Manifest Schema Version/Digest、`memberSetDigest`、`obligationSetDigest`、Rule Set ID/Version/Definition Digest，并分配新的不可复用 `attemptId`。
- 一个 Run 对应一个 attempt。重试创建新的 Run ID 和 attemptId，但继续引用同一 Candidate Identity 和同一不可变 obligation 集合；旧 attempt 的结果不得计入新 attempt 的覆盖率或通过结论。
- Snapshot Loader 必须在单一一致性快照中加载 Candidate、Contract Registry 的精确版本、Manifest 主记录和完整成员、obligations、Rule Set 定义及其摘要，并核对所有摘要与候选身份一致。不得使用 latest、版本回退或调用方传入的身份字段覆盖数据库事实。
- Contract Registry 已保存 canonical content、schemaVersion、digestProfile 和 contractDigest；Publication Control 必须持久化并传递完整身份。当前 Write Intent 缺少独立 Contract schemaVersion/digestProfile 字段，不能把 outputSchemaVersion 当作替代字段。该缺口须在实现前通过向后兼容 Migration 补齐。
- 每次 Validation Run 有独立单次执行 Deadline/取消上下文；Deadline 和取消只作用于该 attempt，不改变 Candidate Identity 或 obligation 身份。会话分页生命周期不属于该验证 attempt 的执行预算。

**D. Unique Key Validation Evidence**

- 每个 `attemptId + obligationId` 最多生成一条最终不可变证据。证据至少包含 `evidenceId`、`validationRunId`、`attemptId`、`candidateDatasetVersionId`、`obligationId`、候选/Contract/Manifest/member-set/obligation-set 摘要、keyId 与字段定义、comparisonProfile、规则/验证器版本、成员覆盖摘要、预期与实际成员数、扫描行数、重复键/NULL/类型错误计数、开始/结束时间、结果状态和结果摘要。
- 证据状态为 `PASSED`、`FAILED` 或 `INDETERMINATE`。只有完整扫描所有逻辑对象成员及其全部行、输入摘要一致且无重复/NULL/类型错误时才允许 PASSED。重复键、NULL 或确定性类型违规为 FAILED；超时、取消、资源不足、依赖故障、崩溃或覆盖不完整为 INDETERMINATE。
- Evidence 只允许由平台内部已注册的唯一性验证执行器写入；不得接受调用方直接提交的 PASSED 结果、扫描行数或覆盖摘要作为可信证据。若执行中断且没有完整最终证据，Run 必须为 INDETERMINATE，不能从部分扫描进度推导 PASSED。
- 数据库唯一约束应保证同一 `validationRunId + attemptId + obligationId` 只能有一条最终证据；复合外键或等价事务约束必须保证 Evidence 的 Candidate ID 与 Run、Obligation 的 Candidate ID 相同。
- 完成裁决必须确认每个平台生成的 obligation 恰好有一条本 attempt 的最终证据，且全部 PASSED、证据摘要与 Candidate/Contract/Manifest/member set/obligation set 完全匹配。任何缺失、重复、身份不匹配或 INDETERMINATE 均不能进入 READY_TO_PUBLISH。
- Evidence 一经提交不可更新或删除。诊断日志/扫描进度如需保存，应作为独立非权威记录，绝不能参与 PASSED 裁决或跨 attempt 合并。

**E. 逻辑关系与事务顺序**

```text
Write Intent
  └── Candidate Identity (one, immutable)
        ├── Unique Key Obligations (zero or more, immutable)
        └── Validation Runs (one per attempt)
              └── Unique Key Evidence (one final result per obligation)

Candidate Identity
  └── Dataset Version (created at Preparation using the same candidate ID)
        └── Publication
              └── Published Pointer
```

- 首次 Validation Start 的本地事务必须先锁定 Write Intent，确认 OUTPUT_REGISTERED、Manifest 已固定且 Contract 完整；随后创建/核验 Candidate Identity 和 obligations，再创建 Run/attempt 并推进 Intent 至 VALIDATING。候选身份与 obligations 的生成必须原子提交。
- Validation 扫描在事务外执行；快照读取只固定不可变输入，不得在长时间物理扫描期间持有控制库行锁。
- Validation Complete 必须原子持久化普通 Rule Outcomes、全部唯一性 Evidence、Run 最终状态、selected Run 和 Intent 状态迁移。只有全部必需义务证据通过才允许 VALIDATING → READY_TO_PUBLISH。
- Preparation 与最终 Pointer 提交必须分别重新核验 Candidate、selected Run/attempt、完整 obligation 集合及 Evidence。最终 Dataset Version ID 必须等于 Candidate ID。
- 全链路锁顺序必须统一。建议涉及发布的事务按 Pointer → Write Intent → Candidate → Validation Run → Publication → Dataset Version 的顺序获取锁；不涉及 Pointer 的 Validation Start/Complete 从 Write Intent 开始并保持后续相同顺序。当前完成服务若先锁 Run 再锁 Intent，必须在实现阶段调整或证明不存在反向锁竞争，不能把死锁重试当作身份一致性的替代。
- Candidate/Obligation/Evidence 是控制面证据，不等同于物理对象锁。物理输入不可变性仍由 Manifest 固定的物理对象版本、存储端不可变读取能力及扫描器校验共同保证；如果物理版本不可读取或无法验证，结果必须 INDETERMINATE。

### 3.4 NULL 与键字段类型

- V1 稳定分页键的所有组成字段必须在 FieldDefinition 中声明 `nullable=false`；发布验证仍必须检查实际数据不存在 NULL。
- V1 不支持 NULL 参与唯一键。不同数据库对 NULL 唯一性约束的实现差异，不得进入平台逻辑唯一性语义。
- 普通用户排序字段允许 nullable，但每个排序项必须显式携带 `nullOrder`，取值为 `FIRST` 或 `LAST`；不得依赖 Reader、数据库或 JVM 的默认 NULL 顺序。
- V1 唯一键字段首批支持 INTEGER、LONG、DECIMAL、BOOLEAN、DATE、TIMESTAMP。STRING 和 JSON 暂不允许作为 V1 稳定唯一键字段；不支持类型必须在契约校验阶段拒绝，不能通过 Reader 默认 collation 或隐式转换绕过。
- V1 比较语义标识固定为 `LOGICAL_VALUE_ORDER_V1`，其语义如下：
  - 所有排序/唯一性比较必须先依据精确 Contract 的 FieldDefinition.logicalType 将 Reader 返回值解码为该逻辑类型的规范值；不得直接对任意 Java Number/Comparable 或未经类型校验的字符串调用通用比较器。类型不匹配、溢出、精度丢失或无法无歧义解释时必须拒绝执行，不得有损强制转换。
  - INTEGER/LONG：只接受精确的有符号整数逻辑值，按数学数值比较；拒绝小数、超出类型范围的值和经过 binary floating point 中间表示的值。
  - DECIMAL：使用精确十进制逻辑值，并满足字段声明的 precision/scale 约束；非法值必须拒绝，不得舍入修复。按精确数值比较，尾随零不改变相等关系（例如 1.0 与 1.00 相等），正零与负零视为相等；不得先转为 binary floating point。
  - BOOLEAN：只接受布尔逻辑值，`false < true`。
  - DATE：只接受无时区的 ISO 日历日期值，按日期比较。
  - TIMESTAMP：输入必须带有明确 offset/zone，或已是无歧义 UTC instant；无时区 LocalDateTime 不得猜测时区。先规范化为 UTC instant，再按字段声明精度精确比较；超出声明精度必须拒绝，不得由 Reader 各自截断或舍入。
- 对以上类型，唯一性判断中的相等关系必须与排序比较器返回 0 的条件完全一致。实现必须通过跨类型边界、精度边界和等价值测试证明这一点。
- 复合键按 unique key 的 `fieldIds` 声明顺序进行字典序比较：从第一个字段开始比较，第一个非零结果决定整体顺序；所有字段比较均为 0 才表示键元组相等。唯一性验证使用的键元组编码必须无歧义地区分逻辑类型、字段边界和规范化值，不得简单拼接字符串；编码只用于检测/摘要，不能另行定义与逻辑比较器不同的相等规则。
- 普通排序字段也必须按精确 Contract 中 FieldDefinition.logicalType 的平台逻辑比较规则进行比较，不因其不是 unique key 字段而退回 Reader 默认排序规则。每个普通排序项必须显式指定 NULL 顺序；NULL 顺序先于 ASC/DESC 方向处理，方向只反转两个非 NULL 值的比较结果，因此 DESC 不得反转 NULLS FIRST/LAST。键字段声明为非 NULL，实际读取到 NULL 时必须失败，不能由排序器继续处理。Reader 不支持请求所需逻辑类型比较语义时必须拒绝执行。
- 不得把 Doris、MySQL 或 JVM 的默认 collation、隐式类型转换、时区或 NULL 排序行为直接当作平台契约。

### 3.5 Query Definition 稳定排序

- Query Definition 必须声明默认稳定排序策略。该策略引用当前精确 Dataset Read Contract 中一个有效的 `keyId`。
- 用户请求选择的排序模板仍按既有规则校验字段可排序；每个排序模板必须具有明确方向和 `nullOrder`。普通排序字段的比较规则由其精确 Contract 字段逻辑类型决定；Reader 必须对最终排序序列中的每个字段声明支持该逻辑类型比较语义。
- 形成最终排序序列时，先按请求中 SortTemplate 的顺序保留所有用户排序项及其方向、NULL 规则；随后按 unique key 的 `fieldIds` 声明顺序逐项检查：若该字段已经作为用户排序项出现，则保留其用户指定方向；若尚未出现，则追加该字段并固定为 ASC。键字段自身不可为 NULL，因此追加项的 NULL 规则不适用。
- 最终排序序列中同一 fieldId 不得出现多次。请求或 Query Definition 产生重复排序字段时必须在规划阶段拒绝，不得静默选择其中一个方向。
- 用户排序字段与唯一键字段重叠时，用户方向优先，不因其与 tie-breaker 默认 ASC 不同而报冲突；因为唯一键字段仍完整参与最终排序，方向反转不影响键组合的唯一性。唯一键字段只追加一次。
- 只有在最终序列包含该 unique key 的全部字段、每个排序项均具有确定且一致的比较语义，且唯一键验证证据有效时，才可认为最终排序形成全序。若 Reader 的比较器可能对不同键值返回 0，必须拒绝该执行。
- 用户没有选择排序模板时，使用 Query Definition 声明的默认排序；该默认排序必须引用有效 uniqueKey，并按其完整 `fieldIds` 声明顺序展开为 ASC；不得使用 Reader 输入顺序、物理表自然顺序、分区顺序或 Map 遍历顺序作为默认排序。
- 用户排序模板/请求中的重复 `fieldId` 必须在 Definition 或请求校验阶段拒绝，不得依赖 Reader 在执行时消歧。
- V1 tie-breaker 对未出现在用户排序项中的键字段固定 ASC，按 unique key 的 fieldIds 声明顺序追加。已由用户排序项覆盖的键字段保留用户方向。
- Query Definition 引用的 keyId 必须存在于它绑定的精确 Dataset Read Contract 的对应 LogicalObjectDefinition 中；不能根据当前最新 Contract 自动补齐或替换。
- Query Definition 的默认排序、唯一键引用、排序项 NULL 规则和排序展开语义都属于不可变查询语义，必须进入 Query Definition canonical content 和 Query Digest。

### 3.6 比较语义与 Reader 一致性

- V1 稳定唯一键统一使用 `LOGICAL_VALUE_ORDER_V1`。该标识绑定本 ADR 定义的逻辑类型比较规则，不代表任意数据库排序规则。
- 唯一性判断与排序比较必须使用同一等价关系。若两个键字段值在唯一性验证中视为相等，则 Reader 排序比较必须返回 0；反之亦然。
- V1 稳定键首批仅支持 INTEGER、LONG、DECIMAL、BOOLEAN、DATE、TIMESTAMP。STRING 和 JSON 不属于 V1 稳定键支持范围。未来支持 STRING 必须另行定义 Unicode 规范化、大小写、locale/collation 与排序规则，并以新的比较语义版本验证。
- DECIMAL、DATE、TIMESTAMP 等值必须遵循第 3.4 节的规范化和精度规则。不得依赖数据库隐式类型转换。
- Reader 必须声明并实现所需的逻辑比较语义。无法实现 `LOGICAL_VALUE_ORDER_V1` 或用户排序字段所需的比较规则时，Query Planner 或 Reader capability 校验必须拒绝执行，不得静默降级。
- 同一 comparisonProfile 的实现升级若改变规范化、相等关系或排序顺序，必须使用新的 profile 标识；不得将语义变化作为透明性能优化发布。
- 本 ADR 不指定 Doris 的具体 JDBC 类型映射、执行计划或存储比较行为。目标 Doris 版本和驱动上的实现证据留待隔离 POC。
- MockPhysicalReader 测试只能验证平台排序展开和比较器实现，不构成 Doris Reader 比较语义已通过验收的证据。

### 3.7 分页会话固定 Dataset Version

- 稳定 tie-breaker 只保证同一数据快照内的确定排序；它不能单独防止分页期间数据集版本变化造成 offset 位移。
- 一个分页会话必须固定到首次请求解析出的同一个 Published Dataset Snapshot、同一个 Query Definition 版本和同一套最终排序语义。
- 当前执行 API 使用 pageNumber/pageSize，每次调用都会重新解析 Published Dataset Snapshot；当前没有 page token/cursor 或服务端分页会话标识。因此当前 API 尚不具备跨请求固定快照能力，在新协议实现前不得宣称跨请求稳定分页。
- 后续实现必须新增受服务端校验的 page token/cursor 或等价会话机制。会话首次请求解析快照并建立会话；后续请求必须从会话绑定身份恢复同一快照，不得重新解析“当前最新 Published Pointer”来替换快照。
- token/会话必须绑定至少以下字段：
  - 请求范围：datasetId、queryId、queryVersion；
  - 查询语义：Query Digest 及其 schema/profile 身份、参数值的安全摘要或服务端会话引用、完整最终排序项序列（fieldId、direction、nullOrder）、comparisonProfile、pageSize；
  - 数据发布事实：datasetVersionId、publicationId、manifestId、manifestDigest、manifestSchemaVersion；
  - 契约身份：完整 DatasetReadContractIdentity（datasetId、contractId、contractVersion、schemaVersion、contractDigest）；
  - 分页位置：下一页位置或 cursor；若 V1 使用 pageNumber，则必须绑定 pageSize 和当前页位置；
  - 会话控制：会话创建时间、过期时间及 token/session 版本。
- `pointerRevision` 必须作为首次解析时的发布解析证据绑定进会话，供审计和诊断使用；逻辑内容身份仍由不可变 Dataset Version、Manifest 身份和 Contract Identity 表达。后续请求不得因当前 Pointer Revision 改变而重绑定或替换会话快照。
- manifestDigest 必须覆盖该 Published Snapshot 的完整成员清单语义；如果当前 Manifest Digest 不能证明成员集合和物理版本完整固定，则在实现前必须扩展其身份定义，不能只依赖 datasetVersionId。
- token 必须防篡改并校验调用方对该 dataset/query 的访问权限；不得包含凭据、原始敏感参数或可直接访问存储的秘密信息。签名/加密算法、密钥轮换、服务端存储方式和 token 编码由独立 API 安全设计确定。
- token/session 有效期不得超过对应 Dataset Version 及其物理成员可保证读取的保留期限。快照过期、物理数据不可用、token 过期或绑定身份不匹配时必须明确失败，不得自动切换到新 Dataset Version。
- V1 可先使用绑定快照的 pageNumber/pageSize 会话协议；是否采用 keyset pagination、服务端 session store 或自包含 token，属于后续实现设计。无论选择哪种方式，都必须满足上述身份绑定和固定快照不变量。
- 分页会话与 ADR-0007 定义的单次 `QueryExecutionService.execute` Deadline/取消上下文属于不同生命周期。每个页面 HTTP 请求仍须创建并遵守自己的执行 Deadline，并由该次 Reader 负责其物理调用超时/取消；分页会话有效期不得延长单次执行预算。单页执行超时本身不应被解释为分页会话已过期或底层 Reader 已确认停止。

### 3.8 Digest 与历史版本兼容

- 必须区分三种不同身份，不得复用同名字段：
  - Contract 的 `contractIdentity.schemaVersion` 选择 Dataset Read Contract 语义结构版本及其 canonical semantic content 字段集合；
  - Query Definition 必须有独立的 `queryDefinitionSchemaVersion`，选择 Query Definition 自身的结构版本、模型和 canonical semantic content 字段集合；它不等于 Contract 的 `schemaVersion`，也不得复用当前 Registry 行中保存 Contract Identity 的 `schema_version`；
  - `digestProfile` 只标识 canonicalization 与摘要算法，例如 RFC 8785 JCS + SHA-256。
- 对 Contract，新增 uniqueKeys 语义必须进入新 Contract schemaVersion 对应的 canonical semantic content。对 Query Definition，必须在持久化 envelope 中引入独立的 `queryDefinitionSchemaVersion`，并由 Codec 按该版本选择模型和 canonicalizer；不得依赖当前 Java record 的默认字段值推断历史版本。当前 Query Definition Codec 尚无该版本分派能力，当前 Registry 的 `schema_version` 表示 Contract schemaVersion，不能被当作 Query Definition schemaVersion。
- 若 canonicalization/hash 算法未改变，新增 schema 语义本身不要求升级 Digest Profile；可继续使用 `RFC8785_JCS_SHA256_V1`，但新 schemaVersion 必须选择包含新字段的 canonical semantic projection。只有 canonicalization 或 hash 算法本身改变时才引入新的 Digest Profile。
- 历史 Contract 必须按原始 Contract schemaVersion 和 digestProfile 选择对应 canonicalizer；历史 Query Definition 必须按原始 queryDefinitionSchemaVersion 和 digestProfile 选择对应 canonicalizer，分别使用原始语义字段集合验证原始 Digest。旧版 canonical content 不得被静默补入 uniqueKeys、默认排序、nullOrder 或 comparisonProfile 后再重算。
- 新版内容必须显式携带新 schemaVersion 和必需的新字段；缺失字段、未知字段、profile/schema 组合不支持或 canonical 内容与摘要不匹配时必须拒绝。
- Registry/Codec 必须保留可验证的原始 Contract schemaVersion 或 queryDefinitionSchemaVersion（按对应对象类型）、digestProfile、canonical content 或等价的不可变内容表示，以及原始 Digest。历史定义迁移必须生成新的版本身份和摘要，不得覆盖旧身份。
- 历史 Query Definition 若不具备稳定分页语义，不得因读取新版本代码而自动获得稳定分页保证。是否继续执行历史查询、是否要求迁移或停用，由显式兼容策略决定；在新稳定分页 API 中，不符合新契约的定义必须拒绝。
- Contract 的 uniqueKeys 中，keyId、fieldIds 顺序、scope、nullPolicy、comparisonProfile 和 enforcement 均进入对应新 schemaVersion 的 canonical semantic content。Query Definition 的默认排序、unique key 引用、排序项 nullOrder 和排序语义版本进入对应新 schemaVersion 的 canonical semantic content。
- QueryDefinitionContractValidator 必须校验唯一键引用、键字段类型/可空性、排序能力和精确 Contract Identity。

### 3.9 失败语义

以下情况必须失败关闭，不得回退到不稳定分页：

- Query Definition 引用不存在或不属于目标逻辑对象的 unique key；
- 唯一键字段 nullable、字段类型不支持或 comparisonProfile 不受 Reader 支持；
- Dataset Version 的唯一性验证未通过、未完成或验证证据与版本身份不匹配；
- Query Definition 没有有效默认稳定排序；
- 后续页面请求的快照绑定与首页面不一致或快照已不可用；
- Reader 无法执行契约要求的排序比较语义。

具体 API 错误码与 HTTP 状态由后续 API 兼容性设计确定；本 ADR 不擅自新增 HTTP 状态码。


### 3.3.4 MySQL 8 / InnoDB 最小 Schema 设计提议

本节把 3.3.2–3.3.3 的逻辑身份链映射到当前 Publication Control 已有的 MySQL 模型。它是 DDL 评审基线，不是已执行 Migration，也不表示稳定分页能力已实现。

**现有 Schema 基线（代码证据）**

- V1__create_dataset_publication_control_tables.sql 已创建九张控制表。ID 使用 VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin，摘要使用 BINARY(32)，时间使用 DATETIME(6)。
- V9__create_dataset_read_contract_registry.sql 的 Contract Version 主键为 (dataset_id, contract_id, contract_version, schema_version)，并保存 digest_profile、contract_digest 和 canonical_content。
- V10__add_dataset_read_contract_identity_to_publication.sql 只为 Write Intent 增加可空 contract_digest，为 Dataset Version 增加可空 contract_id / contract_digest。两处仍缺独立 Contract schema_version 与 digest_profile；不得用输出 output_schema_version/schema_version 替代。
- 现有 DDL 位于 services/platform-management/src/main/resources/db/migration/。以下所有新增字段和表均为建议。

**A. Expand 阶段需要补齐的现有表字段**

| 表 | 新增字段（均先允许 NULL） | 原因 |
|---|---|---|
| dataset_write_intent | contract_schema_version VARCHAR(128) ASCII、contract_digest_profile VARCHAR(64) ASCII | 保存 Registry 的完整 Contract Version 身份 |
| dataset_version | 同上；另加 stable_pagination_status VARCHAR(32) ASCII | 固定 Contract 身份并显式标记分页保证 |
| dataset_validation_run | candidate_dataset_version_id VARCHAR(64) ASCII、validation_attempt_id VARCHAR(64) ASCII、candidate_identity_digest BINARY(32)、contract_schema_version、contract_digest_profile、contract_digest BINARY(32)、manifest_schema_version、member_set_digest BINARY(32)、obligation_set_digest BINARY(32)、rule_set_definition_digest BINARY(32) | 将每个新 Run 绑定到唯一 Candidate、独立验证 attempt 和完整输入摘要 |

这些列在 Expand 阶段必须允许历史行保持 NULL。新流程完整性由应用门禁、候选外键和新流程约束共同保证；不得批量推测历史值。

**B. Candidate Identity 表**

建议表：dataset_version_candidate。

关键列：
- candidate_dataset_version_id VARCHAR(64) ASCII：主键，值即未来正式 dataset_version.dataset_version_id，验证前分配。
- dataset_id VARCHAR(64) ASCII、write_intent_id VARCHAR(64) ASCII、manifest_id VARCHAR(64) ASCII：固定所属 Dataset、Intent 和 Manifest。
- Contract 快照：contract_id VARCHAR(64)、contract_version VARCHAR(128)、contract_schema_version VARCHAR(128)、contract_digest_profile VARCHAR(64)、contract_digest BINARY(32)。
- 输出 Schema：output_schema_version VARCHAR(128)，与 Contract Schema Version 分列。
- 摘要：manifest_schema_version VARCHAR(128)、manifest_digest BINARY(32)、member_set_digest BINARY(32)、member_set_digest_profile VARCHAR(64)、obligation_set_digest BINARY(32)、obligation_set_digest_profile VARCHAR(64)、candidate_identity_digest BINARY(32)、candidate_identity_digest_profile VARCHAR(64)。
- 可选快照：claim_generation BIGINT UNSIGNED NULL；审计时间 created_at DATETIME(6)。

约束：
- PK (candidate_dataset_version_id)；UQ (write_intent_id)；UQ (dataset_id, candidate_dataset_version_id)。
- 为 Run 复合引用增加 UQ (write_intent_id, candidate_dataset_version_id, manifest_id)；为 Dataset Version 复合引用另增加 UQ (dataset_id, write_intent_id, manifest_id, candidate_dataset_version_id)。两组候选键分别匹配各自 FK 的列序与列集合。
- FK (dataset_id, write_intent_id) → dataset_write_intent(dataset_id, write_intent_id)；FK (write_intent_id, manifest_id) → dataset_output_manifest(write_intent_id, manifest_id)。另建议在 Write Intent 上建立覆盖 dataset_id、write_intent_id、contract_id、contract_version、contract_schema_version、contract_digest_profile、contract_digest、output_schema_version 的唯一候选键，由 Candidate 通过相同列建立复合 FK，防止 Candidate 与 Intent 的 Contract 快照不一致。
- FK (dataset_id, contract_id, contract_version, contract_schema_version) → Contract Registry 完整版本主键。
- Candidate 不复制状态机；创建后身份列不可 UPDATE/DELETE。验证重试复用 Candidate；输入变化必须新建 Intent/Candidate。

**C. Obligation 表**

建议表：dataset_unique_key_validation_obligation。

关键列：obligation_id VARCHAR(64) ASCII、candidate_dataset_version_id VARCHAR(64) ASCII、logical_object_id VARCHAR(128) ASCII、key_id VARCHAR(128) ASCII、field_ids_canonical LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin、scope VARCHAR(32) ASCII、null_policy VARCHAR(32) ASCII、comparison_profile VARCHAR(64) ASCII、contract_digest BINARY(32)、obligation_definition_digest BINARY(32)、rule_version VARCHAR(128) ASCII、validator_version VARCHAR(128) ASCII、created_at DATETIME(6)。

约束：
- PK (obligation_id)；UQ (candidate_dataset_version_id, logical_object_id, key_id)；UQ (candidate_dataset_version_id, obligation_id)。
- FK candidate_dataset_version_id → Candidate。
- field_ids_canonical 必须保留声明顺序；不使用无序集合或按字段 ID 排序后的 JSON。Obligation 创建后不可修改/删除。
- obligation 集合允许为空，但空集合摘要必须有确定的 canonical 规则；空集合不授予稳定分页能力。

**D. Validation Run 与 Evidence 的复合身份约束**

- Validation Run 新增的 validation_attempt_id 专指验证执行尝试，不能复用 Write Intent 上表示 Worker 执行身份的 attempt_id。二者语义不同，列名必须区分。
- 新 Run 要求 candidate_dataset_version_id、validation_attempt_id 和所有输入摘要非 NULL；历史 Run 保持 NULL。建立 UQ (validation_run_id, candidate_dataset_version_id, validation_attempt_id)，并以 (write_intent_id, candidate_dataset_version_id, manifest_id) 复合 FK 绑定 Candidate。
- 建议 Evidence 表：dataset_unique_key_validation_evidence。至少包含 evidence_id、validation_run_id、candidate_dataset_version_id、validation_attempt_id、obligation_id、result、Candidate/Contract/Manifest/member-set/obligation-set 摘要、expected_member_count、scanned_member_count、scanned_row_count、重复键/NULL/类型错误计数、coverage_digest、result_digest 及开始/完成时间。
- Evidence PK (evidence_id)；UQ (validation_run_id, obligation_id)；FK (validation_run_id, candidate_dataset_version_id, validation_attempt_id) → Run 对应复合候选键；FK (candidate_dataset_version_id, obligation_id) → Obligation 对应复合候选键。两条复合 FK 共同阻止跨 Candidate 证据错配。
- 进度/分片诊断若需持久化，另建非权威记录；不进入 Evidence 唯一结果。Evidence 由可信执行器写入且不可 UPDATE/DELETE。

**E. Dataset Version 与显式能力标记**

- Dataset Version 的 dataset_version_id 必须等于 Candidate ID。建议增加复合 FK (dataset_id, write_intent_id, manifest_id, dataset_version_id) → Candidate 对应候选键，避免正式版本重新生成身份或混用其他 Intent/Manifest。
- stable_pagination_status 采用显式值：LEGACY_UNVERIFIED、NOT_ELIGIBLE、VERIFIED。历史行通过 Expand 默认进入 LEGACY_UNVERIFIED；新流程无必需 unique key 时为 NOT_ELIGIBLE；只有全部 Obligations 在选定 Run/attempt 中具有匹配的 PASSED Evidence 时才可写为 VERIFIED。Query 只允许 VERIFIED 进入稳定分页路径，不得用“Evidence 不存在”推断 Legacy 或通过。

**F. Migration 与部署阶段**

1. Expand：新增可空 Contract Identity 列；创建 Candidate、Obligation、Evidence 表；为 Run 增加可空新身份列；为 Dataset Version 增加显式 Legacy 默认标记及 Candidate 关系约束。旧流程仍运行，新能力关闭。
2. Compatible Deploy：先部署能读 Legacy、识别新表/列但不创建新数据的兼容应用；确保所有写入实例升级。不得让旧实例与新实例同时写入新模型。
3. Enable：开启 Candidate/Obligation/Run/Evidence 新流程。每个新 Intent 必须完整解析精确 Contract Registry 版本并在 Validation 前创建 Candidate；每次验证创建新 Run/attempt。
4. Enforce：Preparation 与最终 Pointer 提交双重核验全部 Evidence；Query 只接受 VERIFIED。
5. 回滚：新格式数据尚未写入时，可关闭开关并回退应用，保留 Expand Schema；一旦写入新格式数据，不得回滚到不理解新不变量的旧写入应用，只能关闭新入口并前向修复。Flyway 不执行破坏性 down migration。

**G. 本节 DDL 准入边界**

以上是列、候选键、外键和唯一索引的最小设计，不是可直接运行的完整 SQL。实现前还必须：核对所有外键列的类型/长度/字符集/排序规则逐字一致；检查 Migration 当前最高版本与历史 checksum；在隔离 MySQL 8.0.46 上执行空库建库和历史库升级；验证 EXPLAIN/索引访问路径、锁等待与 DDL 元数据锁影响；补充并发集成测试。不得连接生产数据库或 Doris。


### 3.3.5 MySQL 复合约束可实现性与 DDL 反向审查（第 9 轮提议）

本节是基于现有 V1/V9/V10 Migration 的静态反向审查结论，不代表已在 MySQL 8.0.46 执行 DDL。它修正 3.3.4 中尚未充分约束的 NULL、Contract Digest 一致性和跨行门禁问题。

**A. 复合外键的 NULL 旁路必须显式关闭**

- MySQL/InnoDB 对复合外键采用子表任一引用列为 NULL 时不要求匹配父表的语义。因此，仅增加复合 FK，而让新流程引用列保持可空，不能形成强制身份约束。
- 历史兼容列可继续 NULL，但必须引入非空、带明确版本语义的 discriminator，例如 Write Intent 的 contract_identity_model（LEGACY_UNRESOLVED / CONTRACT_IDENTITY_V1）和 Validation Run 的 validation_model（LEGACY_GENERIC / UNIQUE_KEY_V1）。其 CHECK 必须明确写出新模型分支下每个必需身份列 IS NOT NULL；不能依赖 UNKNOWN 被 CHECK 拒绝。
- 新模型分支中的 Candidate 所有身份列必须 NOT NULL。Candidate 到 Intent、Manifest、Contract Registry 的 FK 才能真正强制匹配。历史 Intent/Run 继续保留 NULL，并明确标记 Legacy，不得伪装成新模型。
- stable_pagination_status 也必须 NOT NULL，并使用受限枚举值；VERIFIED 分支必须明确要求选定 Candidate/Run/attempt 身份非 NULL。CHECK 只能检查同一行，不能证明所有 Obligation 都有 Evidence。

**B. Candidate 的 Contract Digest 必须与 Registry 和 Intent 同时相等**

- V9 的 Contract Registry 主键只覆盖 (dataset_id, contract_id, contract_version, schema_version)；它没有把 digest_profile 和 contract_digest 纳入候选键。
- 因此 Candidate 仅引用 Registry 主键，仍可能保存同一版本但错误的 digestProfile/digest 快照。Registry 应增加唯一候选键 (dataset_id, contract_id, contract_version, schema_version, digest_profile, contract_digest)；Candidate 以完整六列复合 FK 引用该键。
- Write Intent 应增加完整 Contract Identity 字段及非空 discriminator，并增加覆盖 Dataset、Intent、Contract ID/version/schemaVersion/digestProfile/digest、outputSchemaVersion 的候选键。Candidate 使用相同快照列建立复合 FK，确保 Intent 快照与 Candidate 一致。
- 所有 ASCII 标识列的长度、字符集和 collation 必须逐列一致；摘要均为 BINARY(32)。不要依赖隐式字符集转换。

**C. 复合键长度和索引前缀**

- 3.3.4 提议的主要复合键均使用 ASCII 标识和 BINARY(32) 摘要，按声明长度估算远低于 InnoDB 3072-byte 索引键上限；但最终必须从真实 DDL 逐列计算，不得对 LONGTEXT/JSON 全文建立唯一键。
- Candidate → Validation Run 候选键 (write_intent_id, candidate_dataset_version_id, manifest_id) 与 Candidate → Dataset Version 候选键 (dataset_id, write_intent_id, manifest_id, candidate_dataset_version_id) 是不同键，必须分别声明，外键列顺序与父端唯一索引顺序一致。
- Obligation 的唯一键只索引 candidate ID、logicalObjectId、keyId；fieldIds canonical payload 不参与索引。Evidence 通过 (candidate_dataset_version_id, obligation_id) 引用 Obligation，不得把大字段放入索引。
- 必须检查 InnoDB 生成的隐式外键索引是否已被合适的显式索引覆盖，避免重复索引；也必须检查删除/更新父记录时的 RESTRICT 路径和实际锁定扫描。

**D. CHECK 三值逻辑与跨行约束边界**

- MySQL CHECK 约束不能替代跨行/跨表验证。CHECK 表达式结果为 UNKNOWN 时不能当作可靠的失败关闭机制；涉及可空列的条件必须显式加入 IS NULL / IS NOT NULL 分支。
- 可以用 CHECK 约束同一行的枚举、计数非负、状态与必需字段组合；不能用 CHECK 证明 Evidence 数量等于 Obligation 数量、全部结果 PASSED、Run 与 Candidate 快照相等或 Publication 门禁完整。
- “每个 Obligation 恰有一条 Evidence 且均 PASSED”必须由事务内集合核验实现，并在 Preparation 与 Pointer 提交时重新核验。Evidence 唯一键和复合 FK 只保证身份/重复约束，不证明覆盖完整。
- 不允许通过把 obligation_count、passed_count 写入 Candidate 并仅比较两个计数来代替逐条身份集合核对；相同数量的错误 Evidence 仍可能漏掉某个 Obligation。

**E. 循环依赖与 Migration 顺序**

- 现有 V1 已通过建表后 ALTER TABLE 处理 Write Intent ↔ Dataset Version / Validation Run 的循环引用。新增 Candidate 后会形成 Candidate → Intent/Manifest、Dataset Version → Candidate、Intent → Dataset Version 的关系环。
- 关系环不意味着必须关闭外键。按以下顺序创建即可：先扩展 Intent/Run/Version 列和候选唯一键；创建 Candidate；创建 Obligation；补齐 Run → Candidate FK；创建 Evidence；最后 ALTER Dataset Version → Candidate FK。现有 Intent → Dataset Version FK 保留。
- 插入顺序必须避免立即约束环：先创建 Intent（expected_dataset_version_id 为空）、Manifest、Candidate、Obligations、Validation Run/Evidence；Preparation 时创建 Dataset Version；同一事务内最后更新 Intent 的 expected_dataset_version_id 和 selected_validation_run_id。所有引用字段先满足 NOT NULL/外键条件后再提交。
- Flyway 迁移失败后不得假设 DDL 事务整体回滚。MySQL DDL 可能隐式提交；每个 Migration 必须能在失败后通过 Flyway schema history 和实际 information_schema 状态判定是否可安全重跑。禁止手工删除部分生产对象或直接修改 Flyway 历史表。

**F. 跨行并发门禁与锁定**

- Completion、Lease Recovery、Preparation、Pointer Commit 的事务必须按 ADR-0007/本 ADR 约定锁定 Intent → Candidate → Run；Pointer Commit 之前先锁 Pointer，再进入 Intent → Candidate → Run → Publication → Dataset Version。
- Preparation/Commit 核验 Evidence 时，先锁定 Candidate/Run/Obligation 集合身份，再读取该 Run 的全部 Evidence，并检查 obligation ID 集合完全相等、每条 result=PASSED、attempt 与全部 digest 一致。Obligation/Evidence 不可变约束必须由数据库权限/写入路径和事务边界共同保证。
- Lease Recovery 终结旧 Run 时必须推进 fencing token 或等价 attempt generation。旧 Worker 即使持有旧连接，也必须因条件更新 token 不匹配而不能插入/改写最终 Evidence；唯一键和 FK 本身不能阻止迟到 Worker 提交一条看似合法的 PASSED 证据。
- 事务发生死锁/锁等待超时后，只能从事务起点重新读取状态和锁定，不能继续使用旧内存快照做最终裁决。

**G. 第 9 轮准入结论**

本轮静态审查发现并补充了：复合 FK 的 NULL 旁路、Contract Registry digestProfile/digest 未纳入 FK 候选键、CHECK 三值逻辑、跨行 Evidence 完整性不能由 CHECK 保证、关系环插入顺序及 MySQL DDL 失败恢复边界。以上全部需要进入正式 Migration 和并发测试设计。

在隔离 MySQL 8.0.46 完成空库安装、从现有 Migration 升级、外键负向测试、NULL 旁路测试、CHECK UNKNOWN 测试、锁竞争和 Flyway 故障恢复前，不批准创建正式 Migration。ADR-0008 继续 Proposed。
## 4. 明确不采用的方案

1. **不在 FieldDefinition 上仅增加 isUnique/isPrimaryKey**：无法表达复合键和作用域。
2. **不由 Query Definition 自行声明某字段唯一**：查询定义不是数据唯一性的权威来源。
3. **不把 member 内唯一视为逻辑对象唯一**：跨成员合并后可能出现重复。
4. **不依赖 Reader 输入顺序或物理自然顺序**：不同请求和不同引擎之间不稳定。
5. **不允许稳定键字段 NULL**：避免数据库 NULL 唯一性语义差异。
6. **不在分页会话中自动切换 Published Dataset Version**：唯一排序键无法消除数据集变化引起的 offset 位移。
7. **不通过静默默认值兼容旧 Query Definition**：会改变历史查询语义而不改变其身份。

## 5. 影响与实施边界

若本 ADR 获批，后续实现预计涉及：

- `LogicalObjectDefinition` 及其构造校验；
- Dataset Read Contract Digest Calculator、canonical content、注册表序列化/反序列化及旧版兼容；
- Query Definition 模型、Codec、Digest Calculator、Contract Validator；
- Query Planner 的默认排序和 tie-breaker 展开；
- Reader SPI 对比较语义的能力声明；
- MockPhysicalReader 的确定性排序与分页测试；
- Dataset Publication Control 的候选 Dataset Version 预分配、平台强制逐键验证义务、专用证据持久化，以及 Preparation/最终提交双重门禁；
- Publication Control 新增 Candidate Identity、平台生成 Unique Key Obligation 和逐 attempt Evidence 的不可变身份模型，并补齐 Contract schemaVersion/digestProfile 的持久化绑定；
- 分页 API 的 page token/cursor 和快照固定机制。

实施必须分阶段，先完成纯契约与规划逻辑，再接入发布门禁，最后在隔离存储环境验证真实 Reader。不得把 Mock Reader 测试结果表述为 Doris 物理查询能力已验收。

本 ADR 不授权连接生产 Doris，不授权执行生产 DDL、写入、Stream Load、压测或清理。Doris POC Gate 0 仍保持 BLOCKED，须独立满足其准入证据和审批要求。

## 6. 验收条件

1. LogicalObjectDefinition 可声明单字段和复合 unique key，且 keyId 在对象内唯一。
2. 唯一键引用未知、重复或空 fieldId 时，Contract 构造/校验失败。
3. nullable 字段或 V1 不支持的逻辑类型不能成为稳定分页键。
4. 多个物理成员合并后的重复键可被发布前验证发现。
5. NULL 或重复键导致候选 Dataset Version 无法通过必需发布门禁。\n6. Rule Set 不能省略、降级或跳过任一 Contract 声明的必需 unique-key 验证义务；Preparation 和最终 Pointer 提交均拒绝缺失或不匹配的逐键证据。\n7. 候选 Dataset Version ID 在验证开始前已持久化固定，Validation Run 和专用证据均绑定同一候选 ID、完整 Contract Identity/Digest、Manifest 身份及成员集合摘要；最终 Dataset Version 必须复用该 ID。
8. Candidate Identity、Unique Key Obligation、Validation Run/attempt 与 Evidence 之间存在不可歧义的数据库关联；不同 attempt 的 Evidence 不可混用，且每个 obligation 在单次 attempt 中恰有一条最终证据。
9. Candidate Identity 和 Validation Run 持久化 Contract 的独立 schemaVersion、digestProfile、contractDigest；不得将输出 outputSchemaVersion 作为 Contract schemaVersion。
10. Snapshot Loader 在单一一致性快照中核验 Candidate、Contract、Manifest、成员集合、obligation 集合和 Rule Set 摘要；物理扫描期间不持有长事务或控制库行锁。
11. 没有必需 unique key 的 Contract 不得被误判为已具备稳定分页键保证；对应 Query Definition 必须在稳定分页绑定时拒绝无有效 key 的定义。
6. 验证证据包含 Dataset Version、Manifest 身份、Contract Digest、keyId、comparisonProfile、验证规则和验证器版本；任何身份不匹配的证据均不能通过门禁。
7. 验证超时、取消、资源不足、依赖不可用、扫描不完整或验证器崩溃产生 INDETERMINATE，且不能被解释为 PASSED。
8. 同一验证输入的重试不会将旧 attempt 的部分扫描结果误认成完整通过。
9. Query Definition 引用无效 keyId 或不支持的 comparisonProfile 时校验失败。
10. LOGICAL_VALUE_ORDER_V1 对 INTEGER、LONG、DECIMAL、BOOLEAN、DATE、TIMESTAMP 的相等和排序比较有一致测试；DECIMAL 不同 scale 的数值等价、TIMESTAMP 时区换算和精度边界均有测试。
11. V1 STRING/JSON 稳定键在契约校验阶段被拒绝。
12. 用户排序字段值相同时，完整唯一键 tie-breaker 产生确定顺序；已出现的键字段保留用户方向且不重复追加。
13. 重复排序 fieldId、无法形成确定比较关系或 Reader 不支持比较语义时，执行计划被拒绝。
14. 普通 nullable 排序字段的 NULLS FIRST/LAST 由请求语义显式决定，Reader 结果一致。
15. 无用户排序时执行 Query Definition 默认排序，不依赖 Reader 输入顺序。
16. Contract 唯一键语义变化导致新 schemaVersion 的 Contract Digest 按对应 canonical projection 变化。
17. Query Definition 默认排序或 unique key 引用变化导致新 schemaVersion 的 Query Digest 按对应 canonical projection 变化。
18. 历史 canonical content 按原始 schemaVersion/profile 解码验证，不被静默补字段或重写。
19. 同一分页会话跨请求固定 Dataset Version、Publication、Manifest、Contract Identity/Digest、Query Digest 和排序语义。
20. 新 Published Dataset Version 发布或 Pointer Revision 变化不会被自动混入既有分页会话。
21. token/session 被篡改、跨 dataset/query 复用、过期或绑定身份不匹配时明确失败，不自动切换快照。
22. 分页会话有效期不超过快照物理数据的保证保留期。
23. Mock 测试与真实 Reader/存储验证证据分开记录，不能相互替代。

## 7. 待评审事项

以下事项仍需评审确认；本轮将原则性不变量收敛为提议规则，但不代表已经获批：

1. 是否接受 V1 仅支持 `LOGICAL_OBJECT` 唯一性作用域，且发布前必须完整验证。
2. 是否接受 V1 稳定键类型集合为 INTEGER、LONG、DECIMAL、BOOLEAN、DATE、TIMESTAMP，并暂不支持 STRING/JSON。
3. 是否接受 `LOGICAL_VALUE_ORDER_V1` 的类型比较规则，特别是 DECIMAL 数值等价和 TIMESTAMP UTC instant/精度要求。
4. 是否接受用户排序字段方向优先、缺失唯一键字段按声明顺序 ASC 追加的规则。
5. 是否接受分页会话绑定 datasetVersionId、publicationId、manifestId/digest、Contract Identity/Digest、Query Digest 及 pointerRevision 审计证据。
6. 是否接受验证证据 PASSED/FAILED/INDETERMINATE 三态和只有完全匹配 PASSED 可通过门禁。
7. 是否接受 schemaVersion 选择语义结构、digestProfile 选择 canonicalization/hash 算法的分层兼容策略。
8. 分页 token/session 的具体编码、签名/加密、服务端存储、有效期和 API 形态由哪个后续 ADR/设计任务负责。
9. 唯一性验证全量扫描的资源配额、并发隔离、异步执行和可证明增量优化的实现方案。
10. Doris 目标版本、驱动和比较语义的隔离验证仍须等待 Doris POC Gate 0 获准。

## 8. 评审记录

- 当前状态：Proposed，尚未批准。
- 本 ADR 是基于仓库调查形成的提议，不代表运行时代码已实现上述语义。
- 批准人：待确认。
- 批准日期：待确认。
- 评审结论：待确认。
- 任何 Accepted 状态变更必须记录批准人、日期、评审证据和对应实现/验收范围。


### 3.3.3 Schema 约束、状态竞争与历史兼容边界（第 7 轮提议）

本节进一步明确 3.3.2 三类逻辑对象之间必须由数据库约束和事务共同保证的身份关系。以下为提议级逻辑约束，不是已批准的物理 DDL。

**A. 复合身份与引用约束**

- Candidate Identity 以 `candidateDatasetVersionId` 为主键，并对 `writeIntentId` 建立唯一约束；同一 Write Intent 不得产生两个 Candidate。Candidate 必须同时引用同一 Write Intent 与其已登记 Manifest，不能只凭应用层传入的两个独立 ID 建立关联。
- Obligation 至少具有唯一的 `obligationId`，并对 `candidateDatasetVersionId + logicalObjectId + keyId` 建立唯一约束。另提供 `obligationId + candidateDatasetVersionId` 的复合候选键，以供 Evidence 复合外键引用。
- Validation Run 必须固定 `validationRunId + candidateDatasetVersionId + attemptId` 复合身份；`attemptId` 全局不可复用。一个 Run 只代表一个 attempt，不允许同一 Run 内重置 execution token 后覆盖旧 attempt 的最终结论。
- Evidence 必须同时引用 Run 的 `validationRunId + candidateDatasetVersionId + attemptId`，以及 Obligation 的 `obligationId + candidateDatasetVersionId`。这两组复合外键共同保证 Run 与 Obligation 属于同一 Candidate；不能只以单列 `validationRunId` 和 `obligationId` 外键连接后再相信应用层校验。
- Evidence 对 `validationRunId + obligationId` 建立唯一约束，确保一个 attempt 对每个 obligation 只有一条最终权威证据。若未来需要分片扫描明细或诊断事件，应使用独立非权威明细表，不能放宽最终证据唯一约束。
- Dataset Version 必须以 Candidate ID 作为其最终版本身份，或通过唯一约束与复合外键保证一个 Candidate 最多对应一个正式 Dataset Version。Preparation 不得重新生成 ID，也不得把其他 Candidate 的 Evidence 绑定到该版本。
- 若 MySQL 复合外键要求被引用列具有唯一索引，应显式建立对应候选键；不要用只在 Java 层校验的“等价关系”替代可表达的数据库约束。对于跨服务/跨库无法建立 FK 的关系，必须标注为事务内强校验，并明确其一致性边界。

**B. 索引与访问路径最低要求**

- Candidate：唯一索引 `writeIntentId`；主键索引 `candidateDatasetVersionId`；为按 Intent/Manifest 核验建立必要的复合索引。
- Obligation：唯一索引 `candidateDatasetVersionId + logicalObjectId + keyId`；另有 `candidateDatasetVersionId + obligationId` 候选键，供 Evidence 复合 FK 使用。
- Validation Run：唯一索引 `attemptId` 和 `validationRunId + candidateDatasetVersionId + attemptId`；Lease Recovery 需要覆盖状态、租约到期时间和稳定扫描顺序的索引；索引列顺序应结合实际查询计划验证，不能仅按字段数量堆叠。
- Evidence：唯一索引 `validationRunId + obligationId`；复合 FK 所需索引必须存在；Preparation/最终提交应能按 Run 一次性读取该 Run 的全部最终 Evidence，并按 Candidate/Obligation 对账。
- Evidence 的 `result`、扫描计数和摘要只能由平台可信执行器/受控恢复流程写入。普通业务 API 不得提供可直接写入 PASSED 或覆盖计数的入口。

**C. 状态迁移与锁顺序**

- 所有会同时修改 Write Intent 与 Validation Run 的事务统一按 `Write Intent → Candidate → Validation Run` 加锁；涉及 Publication、Dataset Version 时继续按 `Publication → Dataset Version` 追加。最终发布事务若需比较并更新 Published Pointer，则从 Pointer 开始，形成 `Pointer → Write Intent → Candidate → Validation Run → Publication → Dataset Version`。
- Validation Start、Completion 和 Lease Recovery 不需要锁 Pointer 时，从 Write Intent 开始，之后不得反向先锁 Run 再锁 Intent。Preparation 若不修改 Pointer，也按 Intent → Candidate → Run → Publication → Dataset Version。统一顺序用于消除已识别的 Completion `Run → Intent` 反向锁序；死锁重试不能替代锁序设计。
- 所有状态推进均使用状态前置条件、执行令牌/租约和必要的状态修订号进行条件更新。读取到状态后再无条件更新的模式，不足以隔离并发 Completion、Recovery 或重复 Preparation。
- 物理扫描期间不得持有控制库长事务或上述行锁。扫描前固定 Candidate/Contract/Manifest/成员/Obligation 快照；扫描完成后按统一顺序重新锁定并核对身份、执行令牌及租约，再原子写入最终 Evidence、Run 结果和 Intent 状态。

**D. Lease Recovery 与完成竞争**

- Lease Recovery 必须先锁定 Write Intent，再锁 Candidate 和 Run；确认 Run 仍处于可恢复的执行状态、租约确已过期且执行令牌未被更新后，才可将该 attempt 终结为 `INDETERMINATE` 并将 Intent 恢复到可重试状态。
- Completion 与 Recovery 竞争时，二者使用相同锁顺序和条件更新。先成功提交者获胜；后到者必须重新读取状态并拒绝过期提交，不能通过再次写入 PASSED 覆盖 Recovery 结果。
- Recovery 必须使旧 execution token 失效。迟到 Worker 即使完成了物理扫描，也不能再写入该 Run 的权威 PASSED Evidence 或推进 Intent。若需要记录迟到诊断，只能写入非权威诊断记录。
- 重试创建新的 Run 和 attemptId，但复用同一 Candidate 与不可变 Obligation 集合。旧 attempt 的 Evidence 只属于旧 Run；新 Run 的通过裁决只读取新 Run 的 Evidence，禁止跨 Run 汇总成员数、扫描行数或覆盖摘要。
- 对 Recovery 终结时尚无完整 Evidence 的 obligation，允许记录明确的 INDETERMINATE 终结证据，或以 Run 级 INDETERMINATE 作为缺证据原因；不得伪造扫描计数、覆盖摘要或把未完成扫描标为 FAILED。采用哪种持久化形式必须在实现设计中统一，且 Preparation 一律拒绝。

**E. Preparation 与最终 Pointer 提交的双重核验**

- Preparation 和最终提交必须指向同一个 Candidate ID、同一个选定 Validation Run/attempt、同一个 Contract 完整身份、Manifest 身份、memberSetDigest 和 obligationSetDigest。
- 两个边界都必须核验：平台生成的 obligation 集合与 Candidate 固定集合完全相同；每个 obligation 恰有一条属于当前 Run/attempt 的最终 Evidence；所有 Evidence 均为 PASSED；Evidence 中的 Candidate、Obligation、Contract、Manifest、成员集合及规则/验证器版本摘要与 Candidate 完全一致；不存在多余、缺失或重复证据。
- Preparation 创建 Dataset Version 时复用 Candidate ID，并把选定 Run/attempt 身份固定到 Publication/版本审计链。最终 Pointer CAS 提交时再次读取并核验该固定身份，不得在最终提交时重新选择“最新 PASSED Run”。
- Pointer CAS 失败、事务回滚或 Preparation 重试，不得改变 Candidate/Obligation 身份，也不得把另一个 attempt 的 Evidence 拼入当前 Publication。若需重新验证，必须创建新 Run/attempt 并重新完成完整门禁，再显式更新选定 Run。

**F. 历史数据与新旧发布路径兼容**

- 新增 Contract `schemaVersion`、`digestProfile` 等列时，历史行允许保持 NULL；不得仅根据 `contractVersion`、当前默认 digest profile、`outputSchemaVersion` 或相邻记录推测并回填。
- 历史 Contract Registry 若仍保留完整、可验证的 canonical content，可在显式迁移任务中按 Registry 原始主键和原始 profile 解析；只有逐行验证身份、canonical content 和 Digest 全部一致时，才能写入对应新身份字段。无法唯一解析的记录保持 NULL 并进入 Legacy 路径，不得猜测。
- 旧 Validation Run/通用 Rule Set 的 PASSED 只证明旧规则集合的结果，不能转换成 Candidate/Obligation/Evidence 的 PASSED，也不能成为稳定分页能力的发布门禁。
- 为保持已有业务兼容，旧发布路径可在明确标记为 Legacy/未声明稳定分页保证的模式下继续服务既有非稳定分页消费；但必须禁止其被新 Query Definition 解释为具备已验证唯一键，亦不得签发依赖稳定排序与固定快照保证的新分页会话。
- 新稳定分页能力仅对新流程创建、具有完整 Contract Identity、Candidate、Obligation 和当前 attempt 全量 PASSED Evidence 的 Dataset Version 开放。无 unique key 的 Contract 可以按既有非稳定语义发布，但不能获得稳定分页资格。
- Legacy 与新流程必须有显式版本/能力判别字段或不可混淆的流程身份；不能仅靠 Evidence 表“查不到记录”来推断应走哪条路径，因为缺证据既可能代表 Legacy，也可能代表新流程错误或数据损坏。

**G. Migration 与部署/回滚边界**

- 采用 Expand → Deploy → Enforce 的向后兼容顺序：先只增不删地新增可空身份列、候选/义务/证据表及必要索引；再部署能识别新旧记录的新应用；确认所有写入实例均支持新模型后，通过显式能力开关启用新 Candidate 流程；最后才对新流程强制完整身份和证据门禁。
- 旧应用只能在尚未产生新格式 Candidate/Obligation/Evidence 数据且新流程开关关闭时作为安全回滚目标。新格式数据写入后，旧应用不具备理解和保护这些不变量的能力，不得回滚到旧应用继续写入；应关闭新流程入口并以前向修复方式恢复。
- 回滚不得删除新表、丢弃新身份列、重写历史 Digest 或把新流程记录降级为 Legacy。Migration 回滚边界以“是否已写入新格式业务数据”为准，而不是仅以 DDL 是否可逆为准。
- 新增列长期允许历史 NULL，不要求对全表立即施加 NOT NULL。新流程完整性由新应用校验、数据库约束和发布门禁共同保证；只有历史记录完成可证明迁移且生命周期允许后，才可另行评审收紧约束。

本节全部为 ADR-0008 Proposed 阶段的提议规则；在完成实现设计、Migration 评审和验收前，不代表代码或数据库已经具备这些约束。


### 3.3.6 Migration 实施设计包（第 10 轮提议）

本节将 3.3.4–3.3.5 的逻辑模型转换为 Migration 实施规格，仍属于 Proposed 设计，不是正式 DDL 或已验证实现。

**A. Migration 分层**

- 拟按 Contract Identity 扩展、Candidate/Obligation、Validation Run/Evidence、Dataset Version 绑定四个 Expand 阶段拆分 Migration；触发器保护只有在 Runtime 最小权限不足且确有必要时才单独评审。
- 候选版本号与文件名以当前 V10 为前提，正式实施前必须核验全部 V2–V8 Migration、最高版本号和 Flyway checksum，不能仅凭 V1/V9/V10 推断迁移序列完整。
- MySQL DDL 可能隐式提交；每个 Migration 都必须定义失败后通过 Flyway schema history 与 information_schema 检查部分对象的恢复步骤。禁止手工修改 Flyway history。

**B. Contract Identity 与 Candidate**

- Write Intent 新增独立的 `contract_schema_version`、`contract_digest_profile` 和非空 `contract_identity_model`；复用 V10 已有可空 `contract_digest`。新模型分支必须显式要求所有 Contract Identity 字段 IS NOT NULL；Legacy 分支保留历史 NULL。
- Contract Registry Version 增加六列候选唯一键：(dataset_id, contract_id, contract_version, schema_version, digest_profile, contract_digest)。Candidate 必须以同序六列 FK 引用。
- Write Intent 增加覆盖 Dataset、Intent、Contract ID/version/schemaVersion/digestProfile/digest 和 outputSchemaVersion 的候选唯一键；Candidate 以相同列建立复合 FK，防止快照错配。
- Candidate Identity 至少固定 Candidate ID、Dataset/Intent/Manifest、完整 Contract Identity、outputSchemaVersion、Manifest Schema/Digest、memberSetDigest、obligationSetDigest 和 Candidate Identity Digest。Candidate ID 是最终 Dataset Version ID。
- Candidate 通过独立候选键分别服务 Validation Run 与 Dataset Version 外键；两组键的列顺序不可混用。

**C. Obligation、Run 与 Evidence**

- Obligation 由平台从精确 Contract 自动生成，保存有序 fieldIds、scope、nullPolicy、comparisonProfile、Contract Digest、定义摘要、规则版本和验证器版本；调用方不得裁剪。
- Validation Run 使用独立 `validation_attempt_id`，不得复用 Write Intent 的 Worker `attempt_id`。新模型由非空 `validation_model` discriminator 区分；Legacy Run 的新增身份字段保持 NULL。
- Evidence 同时复合引用 Run/attempt 和 Obligation/Candidate；每 Run + Obligation 最多一条最终证据。Evidence 的身份 FK 和唯一键不证明覆盖完整，Preparation/Pointer Commit 必须事务内逐条比较 Obligation ID 集合与 Evidence ID 集合。
- Completion/Recovery 的 fencing 必须复用已核验的 Validation Run 执行令牌；若现有模型不存在适用令牌，则在正式 DDL 前单独增加 validation execution generation。不得假设或复用 Write Intent Worker attempt。

**D. Dataset Version 与 Legacy**

- Dataset Version 增加非空 `stable_pagination_status`，历史默认 LEGACY_UNVERIFIED；新流程无必需键为 NOT_ELIGIBLE；全部逐键 Evidence 通过才可为 VERIFIED。
- Dataset Version 通过 (dataset_id, write_intent_id, manifest_id, dataset_version_id) 复合 FK 绑定 Candidate，确保正式版本复用 Candidate ID。
- Legacy 历史 Contract/Run/Version 不猜测回填；旧通用 Validation PASSED 不转换成唯一性 Evidence。

**E. Migration 与部署边界**

- DDL 顺序：Intent/Registry 扩展 → Candidate → Obligation → Run 绑定 → Evidence → Dataset Version 绑定。
- 写入顺序：Intent（预期版本为空）→ Manifest/成员 → Candidate/Obligations → Run/Evidence → Dataset Version（复用 Candidate ID）→ 同事务末尾更新 Intent 引用。
- 按 Expand → Compatible Deploy → Enable → Enforce 部署。只有全部写入实例理解新 discriminator 和新约束后才启用新模型。
- 新格式业务数据写入后，不得回滚到不理解新模型的旧写入应用；只能关闭入口并前向修复。不得删除扩展 Schema 或把新数据降级为 Legacy。
- 完整字段表、候选约束、拟议 Migration 阶段、MySQL 8.0.46 验收矩阵及未决问题见[第 10 轮评审记录](../investigation/adr-0008-review-round-10.md)。

**F. 第 10 轮准入结论**

第 10 轮形成了可评审的 Migration 设计包，但未完整核验 V2–V8、Validation Run 当前 fencing 实现，也未在隔离 MySQL 8.0.46 执行 DDL。因此不批准创建正式 Migration，ADR-0008 继续 Proposed。
