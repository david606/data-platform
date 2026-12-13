# ADR-0008 第 1 轮架构审查报告

- **审查基线**：`bf5767fc0939a13881b8eca0517e3ae543edb9ad`
- **审查日期**：2026-12-13
- **被审查决策**：[ADR-0008：Dataset Read Contract 唯一键与稳定分页排序语义](../decisions/ADR-0008-dataset-unique-key-and-stable-pagination-ordering.md)
- **审查状态**：需要修订后再评审（ADR 继续保持 Proposed）
- **范围**：唯一键比较语义、复合键全序、分页会话快照绑定、发布前唯一性验证、Digest Profile 与历史兼容

## 1. 总体结论

ADR-0008 的方向合理：唯一键应归属逻辑对象契约；稳定排序需要唯一 tie-breaker；分页会话必须固定不可变 Dataset Version；唯一性必须在发布前验证；比较语义和 Digest 必须版本化。

但当前提案尚不足以直接进入实现。主要原因不是总体方向错误，而是关键不变量仍停留在原则层面，缺少可以直接转化为契约字段、校验算法、执行绑定和失败语义的定义。

本轮确认五项必须修订的问题：

1. comparisonProfile 仍是概念占位，未定义相等关系、排序关系、规范化规则及支持矩阵。
2. 复合键追加规则尚未充分定义字段重叠、排序比较等价关系和稳定全序的成立条件。
3. 当前 API 每次请求重新解析 Published Snapshot，尚无分页会话 token/cursor；提案需要明确这是新增协议，而不是对现状的描述。
4. 全逻辑对象唯一性验证可能是高成本全量工作，提案尚未定义运行资源、验证证据生命周期和不确定结果的处置。
5. 当前 Digest 实现只有固定的 `RFC8785_JCS_SHA256_V1` 路径，没有可见的旧版 schema/profile 分流；“保留旧版解释方式”尚无可执行兼容方案。

**本轮不批准 ADR-0008，不修改其 Proposed 状态，不实现代码，不连接 Doris。**

## 2. 仓库事实核验

### 2.1 当前契约没有唯一键字段

- `LogicalObjectDefinition` 当前只有 `logicalObjectId`、`fields`、`physicalMapping`，没有 `uniqueKeys`。
- `DatasetReadContract` 负责逻辑对象与 Query Capability 的完整性校验，但没有唯一键语义。
- `FieldDefinition` 的可空性和逻辑类型不能单独表达复合键、唯一性作用域和比较规则。

因此，ADR-0008 所述唯一键属于未来契约扩展，当前并不存在可供 Query Planner 引用的键定义。

### 2.2 当前 Query Definition 没有默认排序和唯一键引用

- `QueryDefinition` 当前包含 `sortTemplates`，每个模板只有 `templateId`、`fieldId`、`direction`。
- 当前模型没有默认排序标识、unique key 引用、NULL 排序规则或 comparisonProfile。
- `QueryDefinitionContractValidator` 只验证排序字段存在且具备 sortable capability。
- `QueryPlanner` 只把请求选中的 SortTemplate 转成 SortBinding，没有追加唯一键字段。
- `MockPhysicalReader` 在排序列表为空时不执行排序；排序比较相等时不提供跨请求稳定顺序保证。

因此，稳定全序、默认排序和 tie-breaker 都是待实现能力。

### 2.3 当前分页 API 没有会话 token/cursor

当前入口为：

`POST /internal/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute`

请求携带页码和页大小，执行结果返回页码、页大小和 totalRows。当前请求模型没有 page token/cursor 或服务端分页会话 ID。

`QueryExecutionService.execute` 每次调用都会执行 Published Dataset Snapshot 解析，然后解析精确 Query Definition 并生成本次计划。当前没有从前一页请求恢复同一分页会话快照的协议。

因此，ADR-0008 第 3.7 节提出的跨请求固定快照是必要的新能力。仅在单次 LogicalQueryPlan 中记录 Dataset Version、Publication、Pointer Revision 和 Manifest，不能自动使后续 HTTP 请求复用相同快照。

### 2.4 已有 Snapshot 身份可作为绑定基础，但需要定义规范化身份元组

`PublishedDatasetSnapshot` 已包含：

- `datasetId`
- `datasetVersionId` 与展示版本 `datasetVersion`
- `publicationId`
- `pointerRevision`
- `manifestId`、`manifestDigest`、`manifestSchemaVersion`
- `schemaVersion`
- `contractId`、`contractVersion`、`contractDigest`
- 成员列表及物理对象版本信息

`DatasetReadContractIdentity` 包含 dataset、contract、contractVersion、schemaVersion 和 contractDigest。

`QueryPlanner.LogicalQueryPlan` 已绑定 Dataset Version、Publication、Pointer Revision、Manifest 身份、Contract Identity 和 Query Digest。

这些字段为分页会话绑定提供了现成基础，但 ADR 仍需明确哪些字段构成稳定身份、哪些只是诊断元数据。尤其应避免把可变化的当前 Pointer Revision 误当成 Dataset Version 内容身份：同一 Dataset Version 在回滚或再次发布语义下可能出现不同 Publication/Pointer 事实，必须明确分页会话固定的是哪个发布事实。

### 2.5 Digest 实现现状

- Contract Digest Calculator 与 Query Definition Digest Calculator 当前均使用固定 profile：`RFC8785_JCS_SHA256_V1`。
- Contract Digest 的 canonical semantic content 显式构建字段、逻辑对象、物理映射、Query Capability 和 compatibility 内容；当前没有 uniqueKeys。
- Query Definition Digest 的 canonical semantic content 显式构建当前模型字段；当前没有默认排序、unique key 引用或比较语义字段。
- Query Definition Codec 对 profile 做精确匹配，随后要求 canonical 内容与当前模型重新生成的 canonical 内容完全相同。
- 当前实现没有按历史 schema/profile 分支解码或重算的通用兼容路由。

所以新增字段会改变 canonical semantic content。不能只依赖 Jackson 默认值或给旧内容补字段；必须先定义历史内容如何被识别、验证和保留。

## 3. 五项重点风险审查

### R1 — comparisonProfile 尚未定义为可执行比较契约

**级别：BLOCKER**

ADR 已要求唯一性判断与排序比较使用一致逻辑语义，但仍未定义比较语义的完整结构。

必须明确：

1. 比较 profile 定义的是值规范化、相等关系、排序关系，还是三者的统一版本。
2. 对每个支持的逻辑类型，给出输入值类型、规范化步骤、等价判断和排序比较规则。
3. DECIMAL 是否先按逻辑数值比较；不同 scale 表达是否视为同一键值。
4. TIMESTAMP 使用 UTC instant 还是带时区本地时间；精度截断/舍入发生在何处。
5. STRING 的 Unicode 规范化形式、大小写折叠、locale/collation 和排序规则；如果暂不支持 STRING，应明确拒绝，而非留下未定义 profile。
6. 唯一性校验与 Reader 排序必须使用同一等价关系。若比较器可能对不同值返回 0，则必须说明它们是否属于同一个唯一键值。
7. profile 的标识必须绑定到实现版本；升级比较规则应视为语义变更，而非透明实现优化。

**建议修订**：首期先限定明确可实现的逻辑类型集合；对未定义或 Reader 不支持的类型 fail closed。不要在 ADR 中宣称“跨 Reader 一致”而不列出可验证规则。

**证据边界**：当前没有 Doris Reader，本轮没有连接 Doris，也没有实测 Doris collation/JDBC 类型映射。真实 Doris 行为必须留待隔离 POC；Mock Reader 只能验证平台逻辑。

### R2 — 复合键 tie-breaker 需要明确全序成立条件

**级别：BLOCKER**

“用户排序字段后追加唯一键字段”是正确方向，但需补足：

1. 唯一键字段必须完整追加，按契约声明的 `fieldIds` 顺序；固定 ASC 仅在比较语义已确定时有意义。
2. 若用户排序字段已包含键字段，不能简单按 fieldId 去重后忽略方向差异。必须明确保留用户排序方向，还是对唯一键字段强制 ASC；两者冲突时如何形成最终序列。
3. 用户排序字段与唯一键字段重叠时，排序字段相同但方向不同的语义需要确定。
4. 全序要求唯一键在比较等价关系下唯一，而不只是原始值组合不相同。
5. 所有排序字段的 NULL 顺序必须确定；键字段实际 NULL 必须在发布验证阶段拒绝。
6. Reader 必须对最终排序序列实施相同的比较语义，不能只保证排序算法稳定。

**建议修订**：定义排序展开算法及冲突规则。一个可审查的方向是：保留用户排序模板顺序与方向；从左到右识别已经完整表达的键字段；对未出现的键字段按声明顺序追加 ASC；但必须证明最终比较器在比较等价关系下仍由唯一键区分所有不同逻辑行。若无法证明则拒绝该排序计划。

### R3 — 分页会话 token 与 Published Snapshot 绑定不足

**级别：BLOCKER**

当前 API 使用 pageNumber/pageSize，每次执行重新解析 Published Snapshot，没有跨请求会话标识。ADR 目前只要求 token 至少绑定 query identity/version、Query Digest、Dataset Version、Contract Identity/Digest、排序语义和分页位置，仍缺少若干关键决策：

1. 会话首次请求如何确定并保存 Published Snapshot。
2. 后续请求如何证明 token 属于当前 dataset/query 路径。
3. token 绑定 `datasetVersionId` 是否足够，还是必须同时绑定 `publicationId`、`manifestId` 和 `manifestDigest`。建议绑定完整不可变发布事实，避免相同 Dataset Version ID 被错误复用。
4. `pointerRevision` 是必须绑定字段还是诊断字段，需要根据“固定发布事实”定义明确区分。
5. Contract Identity/Digest 与 Query Identity/Digest 必须绑定；排序展开后的完整序列、比较 profile、NULL 规则和分页位置必须绑定。
6. token 是否自包含、服务端存储或混合方案；过期后如何处理；历史 Dataset Version 的物理数据保留期如何覆盖 token 有效期。
7. token 签名/认证、密钥轮换、重放、跨 dataset/query 使用和大小上限需进入安全设计。
8. offset/pageNumber 与 keyset/cursor 的选择尚未确定。仅把 pageNumber 放进 token，并不能解决深分页成本或并发数据变更问题；但固定不可变 Dataset Version 可先解决跨版本位移问题。

**建议修订**：把分页会话协议拆成独立的后续 API 设计任务。ADR-0008 只冻结必须保持的绑定不变量，并明确当前 pageNumber API 在新协议实现前不能宣称跨请求稳定分页。

### R4 — 全逻辑对象唯一性验证的成本和失败语义不足

**级别：BLOCKER**

V1 要求跨整个逻辑对象检查唯一性，若一个逻辑对象包含多个物理成员，必须跨成员合并验证。该工作可能需要扫描全部数据，并执行全局去重/排序。

ADR 目前只写明验证失败或不确定时禁止发布，没有明确：

1. 验证工作是否必须在每次候选 Dataset Version 发布时完整执行。
2. 是否允许基于可信的分区级/成员级验证结果组合；若允许，必须证明分区键和唯一键范围的关系，否则不能推导全局唯一。
3. 超时、内存不足、资源队列拒绝、存储暂时不可用和验证器崩溃分别如何表示。
4. 验证结果如何绑定验证器实现版本、comparisonProfile、Contract Digest、Dataset Version、成员清单/Manifest Digest 和规则版本。
5. 数据或 Manifest 改变后如何使旧验证证据失效。
6. 重试如何避免将旧运行的部分结果误认成完整通过。
7. 大数据集全量验证对发布时延和资源隔离的影响，以及是否需要异步验证状态。
8. 是否允许跳过唯一性验证；如果唯一键是稳定分页的前提，任何跳过都不能让该 Query Definition 对外可执行。

**建议修订**：
- 将验证结果定义为不可变、可追溯的验证证据，状态至少区分 PASSED、FAILED、INDETERMINATE。
- 只有与当前候选 Dataset Version、Manifest、Contract Digest、key 定义、comparisonProfile 和验证器版本完全匹配的 PASSED 证据才能满足发布门禁。
- 资源不足、超时、依赖不可用、取消和内部错误都不得转换为 PASSED。
- 在实现设计中评估全量扫描成本与可证明的增量/分区验证；未完成证明前，不能以成员内部唯一推导逻辑对象全局唯一。

### R5 — Digest Profile 与历史兼容没有可执行路径

**级别：BLOCKER**

ADR 已指出当前 profile 为 `RFC8785_JCS_SHA256_V1`，并要求历史定义保留原始 Identity、Digest 和解释方式。但当前代码中：

- 两个 Digest Calculator 都只支持固定 profile 常量。
- Contract canonical semantic content 是显式字段构建；Query Definition Codec 对当前 profile 和当前 canonical 内容做严格匹配。
- 当前没有按 schemaVersion 或 digestProfile 选择旧版 canonicalizer/decoder 的分派机制。

因此，以下问题必须在实现前明确：

1. `schemaVersion` 表示契约结构版本，`digestProfile` 表示 canonicalization/hash 算法版本；二者不能混为一谈。
2. 新增 uniqueKeys 或 Query Definition 默认排序字段时，不能对历史 canonical JSON 静默补默认值后重算旧 Digest。
3. 历史数据应按写入时的 profile/schema 解释；新版本必须有明确的新 schema/profile 组合。
4. 如果 canonical 内容语义变化但仍沿用同一个 Digest Profile，必须证明其 profile 定义允许该 schema 版本扩展，且历史验证仍能正确选择旧 canonical schema。
5. 需要明确 Registry 如何保存原始 canonical content、profile、schemaVersion，以及如何验证历史记录。
6. 历史定义若不支持稳定分页语义，应继续按旧行为解释，不能自动获得新保证；若不允许旧定义继续执行，则需要显式迁移/停用策略。

**建议修订**：在实现 ADR 中定义版本矩阵和兼容分派规则。旧内容按旧 schema/profile 验证，新内容按新 schema/profile 生成；禁止静默重写历史 canonical content。不要仅通过给现有 Java record 增加字段并使用默认值来兼容。

## 4. ADR 文本需要的直接修订

1. 修订第 3.4、3.6 节：给出 comparisonProfile 的首期类型支持矩阵及规范化/比较规则，或明确将其作为实现前置阻断项。
2. 修订第 3.5 节：定义用户排序与 tie-breaker 重叠、方向冲突、NULL 规则和最终全序验证。
3. 修订第 3.7 节：明确当前 API 无 token/cursor，跨请求固定快照是新增 API 协议；定义完整发布身份绑定要求。
4. 修订第 3.3 节：定义唯一性验证证据模型和 INDETERMINATE 失败关闭语义；成本/可扩展方案留待实现设计，但不得把未知当通过。
5. 修订第 3.8 节：明确 schemaVersion 与 digestProfile 的职责分离，以及历史 canonical content 的版本分派要求。
6. 修订第 6 节验收条件：增加比较等价关系测试、排序字段重叠/方向冲突测试、跨请求新版本发布不影响既有会话测试、token 篡改/错配/过期测试、验证证据失效测试、旧 profile 历史内容回归测试。

## 5. 风险优先级与处理意见

| 风险 | 级别 | 处理意见 |
|---|---|---|
| comparisonProfile 未定义可执行语义 | BLOCKER | ADR 修订并建立类型比较矩阵 |
| 复合键排序展开规则不完整 | BLOCKER | ADR 明确冲突规则和全序条件 |
| 分页会话无 token/cursor 且快照绑定不完整 | BLOCKER | ADR 明确新增协议和身份不变量 |
| 唯一性验证成本/证据边界不足 | BLOCKER | ADR 明确验证证据与失败关闭规则 |
| Digest 历史兼容无版本分派 | BLOCKER | 实现前定义 schema/profile 兼容矩阵 |
| Doris 实际比较行为未验证 | POC BLOCKED | 仅在独立 Gate 获批后隔离验证 |

## 6. 本轮修订记录

- 修复 ADR-0008 第 3.4 节代码示例中的中文括号笔误：`nullable=false)` 改为 `nullable=false`。
- 未改变任何决策含义。
- ADR-0008 仍为 Proposed。
- 未修改运行时代码、测试、数据库结构或配置。
- 未连接 Doris，未执行任何物理存储操作。

## 7. 下一轮建议

**ADR-0008 第 2 轮：针对五项 BLOCKER 修订提案文本并做交叉一致性审查。**

在第 2 轮完成前，不开始 unique key 模型、Query Definition 默认排序、分页 token 或唯一性发布门禁的代码实现。
