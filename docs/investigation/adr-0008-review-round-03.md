# ADR-0008 第 3 轮架构决策一致性审查

- **审查基线**：`fa25e9765667275cb5b35d3f77a683b9eb183023`
- **日期**：2026-12-13
- **目标 ADR**：[ADR-0008：Dataset Read Contract 唯一键与稳定分页排序语义](../decisions/ADR-0008-dataset-unique-key-and-stable-pagination-ordering.md)
- **状态**：第 3 轮交叉审查报告；ADR-0008 仍为 Proposed
- **范围**：ADR-0005、ADR-0007、Published Snapshot/Pointer、Query Execution、Query Definition Codec/Digest、Publication Validation
- **限制**：只读检查远程仓库；未修改运行时代码、测试、数据库结构或配置；未连接 Doris。

## 1. 结论摘要

本轮没有发现 ADR-0008 与 ADR-0005/ADR-0007 的根本性语义冲突；两项相关 ADR 本身也仍为 Proposed，因此只能作为当前设计提议和实现现状的参照，不能当作已批准的上位决策。

但发现四项必须在 ADR-0008 冻结前明确的架构边界：

1. **Query Definition schema version 与 Dataset Read Contract schemaVersion 是两个不同维度。** 当前 Registry 行中的 `schema_version` 保存的是 Contract Identity 的 schemaVersion，并不是 Query Definition 自身的结构版本；当前 Codec 也没有 Query Definition schemaVersion 分派。ADR-0008 第 3.8 节需要明确独立字段名，避免复用或误读 Contract 的 schemaVersion。
2. **当前 Publication Validation 的证据模型不足以直接承载 ADR-0008 所要求的唯一性证明。** 当前 Validation Run 固定 Write Intent、Manifest、Contract Version 和 Rule Set；Context Loader 暴露 Manifest 成员及 datasetId 等属性，但没有完整 Contract Identity/Digest、Dataset Version 身份、logicalObjectId/keyId/fieldIds/comparisonProfile/validatorVersion 等结构化证据字段。ADR-0008 应明确这是新增专用验证证据/规则上下文，不是现有 Validation Run 已经具备的能力。
3. **候选 Dataset Version 与验证时序需明确。** 当前验证围绕 Write Intent 与 Manifest 进行，Dataset Version/Publication 是后续发布控制对象；ADR-0008 的唯一性证据要求绑定 datasetVersionId。设计必须明确在验证前分配不可变候选 Dataset Version 身份，或定义等价的候选版本身份及其与最终 Dataset Version 的不可变映射，不能要求验证时绑定一个尚未产生的 ID。
4. **分页会话与 ADR-0007 的执行 Deadline 是不同生命周期。** ADR-0007 的 Deadline 是单次 execute 请求预算；ADR-0008 的分页会话跨多个 HTTP 请求。每次页面请求仍应有独立 Deadline/取消上下文，而会话过期和 Snapshot 保留期限另行管理。不能把分页 token 有效期当成单次查询 timeout，也不能让会话延长单次 Reader 的执行预算。

## 2. 与 ADR-0005 的一致性

### 2.1 一致部分

- ADR-0005 规定 Data Service 在查询开始时固定 Dataset Version，不得自行选择最新数据；ADR-0008 将此扩展为跨页面会话固定同一 Published Snapshot，方向一致。
- 当前 `PublishedDatasetSnapshot` 已包含 datasetId、datasetVersionId、publicationId、pointerRevision、manifestId、manifestDigest、manifestSchemaVersion、Contract Identity 字段、memberCount 和完整 members 列表。
- Snapshot Member 包含 objectKey、logicalObjectId、physicalObjectVersion、schemaDigest、contentDigest（可空）、rowCount/byteSize 等；因此 ADR-0008 要求绑定版本、Manifest 和成员集合有现有快照模型作为基础。
- 当前 Published Snapshot 注释明确成员列表来自同一 Publication Control MySQL 一致性快照；Published Pointer 使用单调递增 pointerRevision。ADR-0008 将 pointerRevision 定位为首次解析审计证据，而不作为内容身份，语义合理。
- 当前 Data Service 的解析顺序是先取 Published Snapshot，再按 Snapshot 的完整 Contract Identity 精确解析 Contract，并校验 Manifest 逻辑对象集合与 Contract 对象集合一致；这与 ADR-0008 禁止后续页面重新解析 latest 的目标兼容。

### 2.2 需要明确的边界

- 当前 `QueryExecutionService.execute` 每次请求都会调用 Published Snapshot Resolver；当前 API 是 pageNumber/pageSize，没有 token/cursor。ADR-0008 对当前能力的描述准确。
- 当前一次执行的 `LogicalQueryPlan` 已固定 datasetVersionId、publicationId、pointerRevision、manifestId、manifestDigest、manifestSchemaVersion、Contract Identity、Query Digest 和物理成员。它只能证明单次请求内固定快照，不能证明下一次 HTTP 请求会复用该快照。
- ADR-0005 明确首期发布原子单位是单个逻辑 Dataset Version，不承诺多个 Dataset 的全局快照。ADR-0008 应继续限定为单个 dataset/query 的分页会话，不应扩展为多 Dataset 联合快照。
- ADR-0005 仍为 Proposed；ADR-0008 应写成“与 ADR-0005 当前提议一致”，不能表述为 ADR-0005 已批准或发布协议已验收。

## 3. 与 ADR-0007 的一致性

- ADR-0007 将 Deadline 从单次 `QueryExecutionService.execute` 入口启动，覆盖 Snapshot/Contract 解析、Query Definition 解析、校验、规划和 Reader；当前 Service 已按此顺序传递同一个 Deadline。
- ADR-0007 明确区分 Deadline 耗尽、取消请求、底层取消确认、服务端停止执行和资源回收；ADR-0008 不应将分页会话失效等同于查询执行超时或 Reader 取消确认。
- 分页会话应只绑定查询语义、分页位置和不可变数据快照；每个页面请求仍按 ADR-0007 建立新的单次执行 Deadline 和取消上下文。页面请求超时不应自动销毁可继续使用的会话，除非后续 API 生命周期设计明确规定。
- ADR-0007 仍为 Proposed；当前没有 Doris PhysicalReader，不能据此声称 Doris 排序、超时或取消行为已经验证。

## 4. Query Definition、Codec 与 Digest 的实际差距

### 4.1 当前模型

- `QueryDefinition` 当前包含 queryId/queryVersion、精确 Contract Identity、logicalObjectId、投影、参数、过滤模板、排序模板、PagePolicy 和 ExecutionLimits。
- 当前 SortTemplate 只有 templateId、fieldId、direction；没有 nullOrder。
- 当前模型没有默认稳定排序策略，也没有 uniqueKey 引用。
- 当前 `QueryDefinitionDigestCalculator` 仅写入 `digestProfile=RFC8785_JCS_SHA256_V1` 和现有语义字段；没有 Query Definition schema version。
- 当前 `QueryDefinitionCodec` 只验证 digestProfile，按当前模型解析 canonical content 并重新计算摘要；没有按 Query Definition schema version 分派历史模型/Canonicalizer。
- Registry 表中的 `schema_version` 与 `contract_id/contract_version/contract_digest` 一起保存，是被绑定 Dataset Read Contract 的 schemaVersion，不是 Query Definition 自身 schema version。ADR-0008 第 3.8 节应明确命名为例如 `queryDefinitionSchemaVersion`，并与 `contractIdentity.schemaVersion` 区分。
- 当前 Contract 模型与 Digest Calculator 同样没有 uniqueKeys 字段/投影；加入 uniqueKeys 必须进入新 Contract schemaVersion 的 canonical semantic content，不能只修改运行时模型而沿用旧摘要语义。

### 4.2 对 ADR-0008 的修订建议

- 保留 `digestProfile` 与语义 `schemaVersion` 分离的原则。
- 明确 Query Definition 的持久化 envelope 需要独立 `queryDefinitionSchemaVersion`；不得复用 Registry 当前的 Contract `schema_version`。
- 明确当前 Codec 不具备历史 Query Definition 多版本分派；在分派实现前，不能把 ADR-0008 的历史兼容规则写成现有能力。
- 新旧 Query Definition 应按明确版本选择解析器和 canonical semantic projection；历史定义不得补默认排序/uniqueKey/nullOrder 后重算原摘要。

## 5. Publication Validation 证据边界

### 5.1 当前实现实际提供的内容

- Validation Run 的数据库快照绑定 writeIntentId、manifestId/digest、contractVersion、ruleSetId/version。
- Context Snapshot Loader 在 REPEATABLE_READ 只读事务中读取 Run、Write Intent、Manifest、完整 Manifest Member 集合和 Rule Set；规则在事务外执行。
- Context 中包含 manifest member 的物理定位、物理版本、schema/content digest 和统计信息；attributes 中包含 datasetId、taskId、attemptId、fencingToken、manifestRef、manifestSchemaVersion 等信息。
- Completion Service 校验 Rule Set 覆盖、规则版本和必需规则结果；FAILED 将 Intent 置为 REJECTED，INDETERMINATE 将 Intent 退回 OUTPUT_REGISTERED，PASSED 才进入 READY_TO_PUBLISH。
- 这些能力可作为 ADR-0008 唯一性验证的调度与门禁基础，但当前规则结果是通用 rule outcome，不等于已实现全逻辑对象唯一性扫描。

### 5.2 当前模型尚未提供的内容

- Context 目前只有 contractVersion 字段，没有完整 DatasetReadContractIdentity/Digest。
- Validation Run/Context 当前没有结构化的 datasetVersionId、logicalObjectId、keyId、有序 fieldIds、comparisonProfile、唯一性规则版本、验证器实现版本、扫描范围摘要等字段。
- 当前 Validation Rule SPI 可以表达 PASSED/FAILED/INDETERMINATE/SKIPPED 和 evaluatedCount/failedCount，但这些通用计数不能单独证明覆盖了逻辑对象完整成员及完整行集合。
- 当前 Snapshot Loader 固定 Manifest 成员，但不加载 Dataset Read Contract 内容或唯一键定义；唯一性规则不能仅凭现有 Context 自行推断。
- 因此 ADR-0008 第 3.3 节的证据结构属于新增专用能力，必须与现有通用 Validation Run/Rule Set 之间建立明确的扩展契约；不得描述成当前发布门禁已经检查 unique key。

### 5.3 候选版本身份时序

当前 Validation Run 在 Write Intent 的 VALIDATING 阶段执行；ADR-0008 要求证据绑定 datasetVersionId。需在实现设计中明确以下二选一：
1. 在验证开始前分配不可变候选 Dataset Version ID，并确保 Manifest、Contract、成员集合和候选版本身份不可变绑定；验证 PASSED 后才允许该候选版本进入 READY_TO_PUBLISH/PUBLISHING。
2. 若 Dataset Version ID 必须在验证后创建，则验证证据绑定稳定的候选发布身份，并由事务性发布流程证明该身份与最终 Dataset Version 一一对应、不可替换。

不能在验证完成后把证据任意复用到另一个 Dataset Version。

## 6. 与现有分页 API / Planner 的一致性

- Controller 当前只有 `POST /internal/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute`。
- 请求与响应使用 pageNumber/pageSize；没有 page token、cursor 或 session ID。
- Query Planner 当前把用户选中的 SortTemplate 映射为排序绑定；没有 unique key tie-breaker 展开，也没有 nullOrder。
- 当前 Query Definition 没有默认排序；无排序时不能把 Mock Reader 的输入顺序视为稳定排序。
- ADR-0008 对当前能力缺口的判断与实现一致。未来新增 token/session 时应明确新旧 API 的兼容边界；不应在不改变 API 合同的情况下暗中把 pageNumber 解释为会话分页。

## 7. 决策一致性矩阵

| 主题 | 当前实现/相关 ADR | ADR-0008 提议 | 审查判断 |
|---|---|---|---|
| 单次查询固定 Snapshot | Published Snapshot + Query Plan 固定版本身份 | 跨页面固定同一 Snapshot | 一致，属于能力扩展 |
| 多 Dataset 原子快照 | ADR-0005 不承诺 | 单 Dataset 会话 | 无冲突，需保持范围限制 |
| Deadline | ADR-0007 单次 execute 预算 | 跨请求分页会话 | 生命周期不同，需明确分离 |
| Contract schema | 当前无 uniqueKeys | 新 Contract schema 语义 | 需版本化，不能复用旧 Digest |
| Query schema | 当前无 Query Definition schema 分派 | 增加 Query Definition schema version | 需明确独立字段，避免与 Contract schemaVersion 混淆 |
| Validation | Write Intent/Manifest/Rule Set 通用验证 | 全逻辑对象唯一性证据 | 需要新增专用证据与规则 |
| 候选版本身份 | 当前 Run 主要绑定 Write Intent/Manifest | 证据绑定 Dataset Version | 需明确候选版本 ID 分配时序 |
| 排序 | SortTemplate 无 nullOrder/uniqueKey | 完整全序与显式 NULL 顺序 | 一致，属于新能力 |
| Reader | 当前 Mock Reader，无 Doris Reader | 必须执行逻辑比较 profile | 需隔离 POC 验证，不能推定 Doris 能力 |

## 8. 本轮必须落实到 ADR-0008 的文字澄清

1. 在第 3.8 节把 Query Definition 结构版本明确命名为 `queryDefinitionSchemaVersion`，并说明它与 `contractIdentity.schemaVersion` 完全独立。
2. 在第 3.3 节明确唯一性证据是新增的专用验证证据/规则上下文；当前通用 Validation Run 尚不具备这些字段或全量唯一性验证能力。
3. 在第 3.3 节明确候选 Dataset Version 身份必须在验证前固定，或定义等价的不可变候选发布身份及其与最终 Dataset Version 的一一映射。
4. 在第 3.7 节明确分页会话生命周期与 ADR-0007 单次 execute Deadline/取消上下文独立；每页请求各自执行超时控制。
5. 保留 ADR-0005、ADR-0007 均为 Proposed 的状态，不对其状态或正文作越权修改。

## 9. 最终审查结论

**结论：ADR-0008 的核心方向与 ADR-0005/0007 及当前查询快照模型兼容，但第 3.8、3.3、3.7 节需要补充上述四项边界后，才适合进入下一轮评审。**

本轮没有理由开始运行时代码实现。ADR-0008 继续保持 Proposed；ADR-0005/0007 状态不变。Doris POC Gate 0 继续 BLOCKED，不连接旧生产 Doris，不执行生产 DDL、写入、Stream Load、压测或清理。
