# 分页稳定排序键契约方案比较

- **状态**：Investigation / Proposed（调查与方案建议，未形成 Accepted 决策）
- **基线分支**：`architecture/data-write-publication-v1`
- **基线提交**：`f7a69b1762ae6b6bc23a19f1f0b7ad5640d6abe3`
- **范围**：Dataset Read Contract 的逻辑唯一键、Query Definition 的稳定排序引用、摘要与兼容性
- **前置审查**：[分页稳定性审查](query-pagination-stability-review.md)

## 1. 结论摘要

当前模型没有声明逻辑对象的数据行唯一性，也没有在查询定义中表达稳定排序键。仅有可排序字段和 Reader 分页完整性检查，不能保证跨请求分页形成确定全序。

本记录建议采用以下方向，供后续 ADR 评审：

1. **唯一键定义归属 Dataset Read Contract 的 LogicalObjectDefinition**，而不是将 `isUnique` 或 `isPrimaryKey` 作为 FieldDefinition 的单字段属性。
2. 唯一键支持一个或多个字段组成的复合键；V1 只承诺 **LOGICAL_OBJECT 全范围唯一**，不把 member 内唯一误认为逻辑对象唯一。
3. 契约声明是结构与语义要求，不等于数据已经满足唯一性。每个候选 Dataset Version 必须经过发布前唯一性验证；验证失败不得发布。
4. Query Definition 通过稳定的 `keyId` 引用契约中的唯一键，并将它作为用户排序之后的确定性 tie-breaker；无用户排序时，使用 Query Definition 明确声明的默认排序策略。
5. 唯一键字段必须非空且具备可比较、可排序的确定语义。NULL、字符串比较、时间精度和跨 Reader 比较一致性需要在 ADR 中明确。
6. Contract Digest、Query Definition Digest、canonical content、Codec、注册表兼容策略必须作为一个完整变更评审，不能只增加模型字段。

以上均为建议，不是已批准的架构决策。本记录不修改运行时代码。

## 2. 当前仓库事实

基线代码审查确认：

| 位置 | 当前事实 | 对本议题的影响 |
|---|---|---|
| `FieldDefinition` | 只有 fieldId、name、logicalType、nullable、precision、scale | 没有行唯一性或键角色 |
| `LogicalObjectDefinition` | 包含 logicalObjectId、fields、physicalMapping | 是逻辑对象元数据的自然归属点 |
| `PhysicalMapping` | 将逻辑 fieldId 映射到物理列名 | 不表达物理主键或唯一性 |
| `QueryCapability.FieldCapability` | projectable、sortable、filterOperators | sortable 不代表唯一或形成全序 |
| `QueryDefinition.SortTemplate` | templateId、fieldId、direction | 没有稳定键引用、NULL 顺序或默认排序声明 |
| `QueryDefinitionContractValidator` | 校验精确 Contract Identity、投影/过滤/排序字段能力 | 已有查询定义契约验证入口，可扩展校验键引用 |
| `DatasetReadContractDigestCalculator` | 对逻辑对象、字段、物理映射、查询能力和兼容声明计算 JCS SHA-256 | 新增键语义必须进入 Contract Digest |
| `QueryDefinitionDigestCalculator` | 将排序模板、分页策略和执行限制纳入 canonical content | 新增默认排序、tie-breaker 等语义必须进入 Query Digest |
| `QueryDefinitionCodec` | 从 canonical content 重建定义并复核摘要 | 新语义需要同步编解码与历史内容兼容 |

当前两个 Digest Calculator 使用固定的 `RFC8785_JCS_SHA256_V1` profile。当前模型没有明确的可选字段迁移协议，因此不能假定给 canonical JSON 新增字段后，所有已登记历史内容都能无条件兼容。

## 3. 唯一键契约归属方案比较

### 方案 A：在 FieldDefinition 增加 isUnique / isPrimaryKey

**做法**

给字段增加布尔属性，例如 `unique`、`primaryKey`。

**优点**

- 单字段标记简单；
- 对单列主键的展示容易理解。

**问题**

- 无法正确表达复合唯一键；
- 无法区分候选键、主键、业务唯一键等不同语义；
- 无法表达唯一性作用域；
- 容易将字段自身属性和多个字段之间的组合约束混为一谈；
- 无法说明数据是否经过实际唯一性验证。

**结论：不推荐。** 单字段标记无法支撑多列唯一键和逻辑对象整体唯一性。

### 方案 B：在 LogicalObjectDefinition 增加 uniqueKeys

**做法**

在逻辑对象上声明一个或多个唯一键，每个键由稳定的 keyId 和有序 fieldIds 组成，并显式声明唯一性作用域及验证要求。

建议概念结构（仅用于讨论，不是已冻结 JSON Schema）：

```text
LogicalObjectDefinition
  logicalObjectId
  fields
  physicalMapping
  uniqueKeys[]
    keyId
    fieldIds[]                 # 有序字段 ID，支持复合键
    scope                      # V1 建议仅 LOGICAL_OBJECT
    nullPolicy                 # V1 建议 REJECT_NULL
    comparisonProfile          # 明确等值与排序比较语义
    enforcement                # PUBLISH_VALIDATION_REQUIRED
```

**优点**

- 唯一性属于逻辑对象的业务语义，而不是物理列名；
- 可以表达复合键；
- Query Definition 可以稳定引用 keyId；
- 物理映射或底层存储更换时，逻辑键身份不必随物理列名改变；
- 可将声明与发布前数据验证分开。

**问题**

- 必须定义多个 PhysicalMember 合并后的全局唯一性；
- 必须定义 NULL、类型比较和跨 Reader 的排序一致性；
- 需要发布门禁证明每个 Dataset Version 满足声明；
- 需要扩展 Contract Digest 和历史 canonical content 兼容策略。

**结论：推荐作为 ADR 主方案。**

### 方案 C：只在 QueryDefinition 中声明唯一排序字段

**做法**

由每个 Query Definition 自行声明某个字段或字段组合为 tie-breaker。

**优点**

- 对查询模型改动局部；
- 可以快速表达特定查询的排序需求。

**问题**

- Query Definition 无权证明数据唯一；
- 多个 Query Definition 可能对同一逻辑对象声明互相矛盾的唯一键；
- 无法将唯一性验证与 Dataset Version 发布门禁关联；
- 容易将“排序字段”误当成“唯一字段”。

**结论：不推荐作为唯一性权威。** Query Definition 可以引用唯一键，但不应自行发明唯一性事实。

## 4. 唯一性作用域与发布验证

### 4.1 作用域

候选作用域：

- `PHYSICAL_MEMBER`：只保证单个物理成员内部唯一；
- `LOGICAL_OBJECT`：所有组成同一逻辑对象的物理成员合并后唯一；
- `DATASET_VERSION`：整个 Dataset Version 的对象范围内唯一。

建议 V1 只提供 `LOGICAL_OBJECT`。如果一个逻辑对象由多个 PhysicalMember 组成，验证必须覆盖所有成员的合并集合，不能只分别验证各成员后就推断全局唯一。

如果业务只需要 member 内唯一，应将其视为另一种局部约束，不得用来满足稳定分页键的要求。

### 4.2 声明与事实分离

Dataset Read Contract 声明某个字段组合必须唯一；这只是发布契约，不是数据质量证明。

每个候选 Dataset Version 发布前应执行：

1. 校验键字段存在且类型受支持；
2. 校验键字段值非 NULL；
3. 在逻辑对象完整成员集合上检查重复键；
4. 将验证结果绑定到精确的 Dataset Version、Contract Identity/Digest 和键定义；
5. 只有必需验证通过，Publication Control 才允许该 Dataset Version 发布。

失败或无法完成验证时，不得把候选版本作为满足该契约的已发布版本。不能让 Reader 在查询时临时猜测或补救唯一性。

### 4.3 NULL 策略

候选规则是稳定键字段必须声明为 `nullable=false`，并在发布验证中拒绝 NULL。

理由：SQL 对 NULL 的唯一性语义可能随数据库和索引策略不同；若允许 NULL，排序和唯一性判断也可能出现不同 Reader 解释。

普通排序字段仍可能为 nullable。其 NULLS FIRST/LAST 行为应由查询排序契约单独定义，不能从唯一键的 NULL 策略推导。

## 5. Query Definition 稳定排序方案

### 5.1 用户排序与 tie-breaker

建议保留现有用户可选排序模板，同时新增对契约唯一键的引用。最终执行排序由两部分组成：

1. 用户选择的排序字段及方向；
2. 如果用户排序未能唯一确定行顺序，则追加被引用唯一键的字段序列作为 tie-breaker。

tie-breaker 的字段顺序必须与契约中 key.fieldIds 的顺序一致。不得依赖 Map 遍历顺序、物理输入顺序、member 到达顺序、hashCode 或未声明的物理主键。

### 5.2 默认排序与无排序行为

候选策略：

- **策略 1（推荐）**：Query Definition 必须声明默认排序；默认排序至少包含唯一键引用。用户没有选择排序模板时，执行默认排序。
- **策略 2**：允许无排序查询，但仅允许读取第一页；翻页请求拒绝。
- **策略 3**：允许无排序并按 Reader 输入顺序分页。

建议采用策略 1。策略 2 可作为不需要分页的特殊查询能力；策略 3 不应作为稳定分页语义。

当前 `PagePolicy` 只有 defaultPageSize/maxPageSize，不能将 defaultPageSize 解释为默认排序。

### 5.3 排序方向

需要决定 tie-breaker 是否固定 ASC，还是允许 Query Definition 声明方向。建议 V1 固定 tie-breaker 为 ASC，避免同一个唯一键在不同查询请求中出现隐式方向变化；如需反向遍历，应作为显式排序语义进入 Query Digest。

### 5.4 全序与固定快照的前提

唯一 tie-breaker 解决的是同一数据快照内的行顺序歧义。稳定 offset 分页还依赖：

- 一次分页会话读取同一个不可变 Dataset Version；
- 单次查询开始时解析并固定 Published Dataset Snapshot；
- Reader 对同一逻辑排序语义实现一致比较；
- 不在分页期间把新 Dataset Version 混入旧查询。

如果数据在分页期间发生变化，唯一键本身不能阻止 offset 位移。当前已存在的 Published Snapshot 固定边界是必要前提，但仍需在查询会话/API 层明确分页请求是否携带或绑定相同快照身份。

## 6. 跨 Reader 比较语义

“唯一”与“可排序”并不自动等价。ADR 必须定义逻辑值的相等比较和排序比较一致性，至少覆盖：

- STRING：大小写、Unicode 规范化、排序规则/二进制比较；
- DECIMAL：精度、scale 与数值比较；
- DATE/TIMESTAMP：时区、时间精度、截断规则；
- INTEGER/LONG：数值比较与溢出边界；
- BOOLEAN：固定 false/true 顺序；
- JSON：不建议作为 V1 唯一排序键字段。

若目标 Reader 无法实现 Contract 声明的 comparisonProfile，必须拒绝该查询或拒绝该 Reader 能力绑定，不得静默回退到引擎默认 collation。

具体 comparisonProfile 名称和支持类型矩阵留待 ADR 与 Doris Adapter 专项验证确定。

## 7. Digest、Schema 与历史兼容

这项变更同时影响两种不可变语义摘要：

### 7.1 Dataset Read Contract

- 新增 uniqueKeys 后，必须将 keyId、fieldIds 顺序、scope、nullPolicy、comparisonProfile 和 enforcement 纳入 Contract Digest canonical content。
- 唯一键语义变化必须导致 Contract Digest 变化。
- 不能在不改变摘要语义的情况下静默给旧 Contract 添加键。
- 必须决定是否升级 digest profile，或定义旧 profile 的显式兼容迁移；不得覆盖已登记历史版本。

### 7.2 Query Definition

- 新增 uniqueKeyId/defaultSort/排序 NULL 策略等字段后，必须纳入 Query Definition canonical content 与 Digest。
- Query Definition 对唯一键的引用必须与其绑定的精确 Contract Identity 一起验证。
- 解码时必须验证 keyId 在对应逻辑对象内存在，且键字段满足排序能力。
- 不允许从当前“最新”Contract 自动补齐旧 Query Definition 缺失的排序语义。

### 7.3 Codec 与注册表

- `QueryDefinitionCodec` 必须识别新 canonical schema，并继续拒绝字段缺失、未知枚举、摘要不匹配或引用不存在的 keyId。
- 对历史 canonical content 必须有明确策略：保留旧版本解码器、显式版本化迁移，或要求重新登记新 Query Definition；不能靠 Jackson 默认值掩盖语义缺失。
- Dataset Read Contract 注册与解码同样需要验证旧正文的 profile 和语义，不可只改 digest calculator。

### 7.4 兼容性建议

优先采用显式版本化：

- Contract schemaVersion 与 digestProfile 各自承担清晰职责；
- Digest Profile 变化必须有明确的旧版验证路径；
- 新排序语义通过新的 Query Definition version 发布；
- 历史 Dataset Version 和历史查询审计仍绑定原始 Contract Identity/Digest；
- 不允许运行时把旧定义静默解释成新稳定分页语义。

最终采用“新 profile”还是“profile 内向后兼容的可选语义扩展”，需要 ADR 明确批准；当前不能预设旧摘要会保持不变。

## 8. 方案比较与建议

| 议题 | 候选方案 | 建议 |
|---|---|---|
| 唯一键归属 | FieldDefinition 标记 / LogicalObjectDefinition.uniqueKeys / QueryDefinition 自声明 | LogicalObjectDefinition.uniqueKeys |
| 复合键 | 不支持 / 有序 fieldIds | 支持有序复合键 |
| 唯一性范围 | member 内 / 逻辑对象整体 | V1 逻辑对象整体 |
| 唯一性证明 | 仅声明 / 发布前验证 / 查询时临时检查 | 发布前验证 |
| NULL | 允许并定义数据库语义 / 键字段禁止 NULL | V1 禁止 NULL |
| tie-breaker | 用户自选 / Query Definition 引用 keyId | 引用 keyId |
| 默认排序 | 可空 / 必须声明 / 无排序只能第一页 | 必须声明 |
| tie-breaker 方向 | 可配置 / 固定 ASC | V1 固定 ASC |
| 排序一致性 | Reader 默认语义 / 显式 comparisonProfile | 显式 comparisonProfile |
| 历史摘要 | 静默兼容 / 显式 profile 与版本策略 | 显式版本化 |

## 9. ADR 验收场景建议

1. 单字段唯一键声明有效，复合键字段顺序被保留。
2. 键引用未知字段、重复字段或空字段列表时 Contract 校验失败。
3. nullable 字段被声明为稳定键时校验失败。
4. 两个不同 PhysicalMember 分别没有重复，但合并后重复时，Dataset Version 发布验证失败。
5. 键字段出现 NULL 时，发布验证失败。
6. 唯一键验证结果绑定到精确 Dataset Version 和 Contract Digest，不能跨版本复用。
7. Query Definition 引用不存在或属于其他逻辑对象的 keyId 时验证失败。
8. 用户排序值相同的行按唯一键追加顺序，跨页无重复、无遗漏。
9. 用户未选择排序时使用明确的默认排序。
10. 无法实现指定 comparisonProfile 的 Reader 被拒绝，不静默降级。
11. Contract 唯一键语义变化导致 Contract Digest 变化。
12. Query Definition 的默认排序或唯一键引用变化导致 Query Digest 变化。
13. 历史 canonical content 按明确的旧版策略解码，不被静默改写。
14. 分页期间固定 Published Dataset Version；新发布版本不会混入当前分页会话。

## 10. 本轮不做与后续步骤

本轮不修改以下内容：

- `FieldDefinition`、`LogicalObjectDefinition`、`DatasetReadContract`、`QueryDefinition`；
- 两个 Digest Calculator、Codec、注册表持久化格式；
- Query Planner、Reader SPI、MockPhysicalReader；
- Publication Control 发布门禁；
- Doris Adapter 或任何数据库。

建议后续顺序：

1. 以本记录为输入起草独立 ADR（建议主题：Dataset Read Contract 唯一键与稳定分页排序语义）。
2. 评审并明确唯一性范围、NULL、comparisonProfile、默认排序、历史 Digest 兼容策略。
3. ADR 获批后，先实现 Contract 模型/校验/Digest/Codec 和测试。
4. 再实现 Query Definition 引用、规划器排序展开和 Reader 一致性测试。
5. 最后把唯一性验证接入 Dataset Version 发布门禁，并在隔离 POC 中验证具体存储引擎能力。

在 ADR 正式 Accepted、对应实现和验收完成之前，当前分页稳定性仍属于已识别 GAP，不得对外宣称已保证跨请求稳定分页。
