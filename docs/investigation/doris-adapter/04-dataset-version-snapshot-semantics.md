# Dataset Version 完整快照语义评估与首期约束

> 文档类型：架构调查结论 / ADR 输入材料
> 状态：Proposed；不是已批准 ADR，不代表 Doris 物理 POC 已执行
> 日期：2026-12-11
> 适用范围：MTX Data Platform V2 Dataset Publication、Manifest、Published Dataset Read Resolution 与 Doris Adapter

## 1. 本轮结论

**首期采用完整逻辑快照（FULL_LOGICAL_SNAPSHOT）语义；不支持跨 Dataset Version 复用历史物理成员组成新版本。**

这里的“完整”指：给定一个已发布 Dataset Version，Data Service 仅凭该版本绑定的一个 Manifest 及其成员，就能解析出该版本完整、确定、可重复读取的逻辑数据集。它不要求每个物理对象都必须是独立文件，也不禁止 Worker 在生成最终输出前使用增量计算、缓存或临时数据；但最终登记的 Manifest 必须独立描述完整结果。

这是一项首期安全约束建议，需由 ADR-0005 或后续专门 ADR 正式批准后，才成为冻结架构决策。当前不能把本文件描述为已经批准的产品契约。

## 2. 现状核验

### 2.1 当前契约和代码表达了什么

核验对象：

- `docs/architecture/06-dataset-publication-control-contract.md`
- `docs/architecture/07-dataset-publication-control-mysql-data-model.md`
- `platform-contracts/.../PublishedDatasetSnapshot.java`
- `OutputManifest.java`、`OutputManifestParser.java`
- `ManifestRegistrationService.java`
- `PublishedDatasetVersionResolver.java`

当前可确认的事实：

1. Publication 契约把 Dataset Version 定义为不可变内容版本；一个 Dataset Version 关联一个 Manifest。
2. 一个 Write Intent 只能登记一个 Manifest；Manifest 与成员登记后不可修改。
3. Manifest V1 包含当前 taskId、attemptId、fencingToken、可选 claimGeneration，以及成员列表。
4. Manifest V1 的成员包含 objectKey、logicalObjectId、objectKind、physicalLocator、physicalObjectVersion、schemaDigest、contentDigest、rowCount、byteSize；没有 parentManifest、sourceDatasetVersion、memberReference 或版本继承字段。
5. Parser 对每个 physicalLocator 执行当前 Attempt 命名空间校验。它不是一个允许任意引用历史版本物理对象的通用引用解析器。
6. Published Dataset Snapshot 返回当前 Dataset Version 绑定的 Manifest 成员。Resolver 在一个只读 REPEATABLE READ 快照内核对 Pointer、Publication、Version、Manifest 和成员数量，但没有递归解析父版本、计算继承链或合并多个版本的成员集合。
7. 当前 Data Service 只完成已发布版本元数据解析，尚未实现 Doris Reader。因此也不存在已验证的跨版本合并查询能力。

据此，当前工程**没有实现**不可变片段组合。不得将“Manifest 有多个成员”误解为“Manifest 可以引用多个历史 Dataset Version”：前者是一个 Manifest 内的多个物理输出成员，后者是跨版本成员继承，两者语义不同。

### 2.2 当前能力边界

| 能力 | 当前状态 |
|---|---|
| 一个 Dataset Version 绑定一个 Manifest | 已在控制模型中表达 |
| Manifest 内多个 TABLE/PARTITION/OBJECT 成员 | V1 已表达 |
| Manifest 成员属于当前 Attempt 隔离命名空间 | Parser/定位策略已校验 |
| Published Snapshot 固定一个版本及其成员 | 已实现 |
| Manifest 引用历史 Dataset Version 的成员 | 未实现 |
| 父版本/增量片段依赖图 | 未实现 |
| 跨版本删除、覆盖、更正和 tombstone 语义 | 未定义 |
| Reader 对多个版本成员做确定性合并 | 未实现 |
| 历史成员引用计数、查询租约和安全回收 | 未实现 |

## 3. 两种版本语义比较

### 3.1 完整逻辑快照

每个 Dataset Version 都代表一份完整逻辑数据集。新版本的物理数据可由完整重算、全量复制、增量计算后物化等方式产生，但发布边界上必须是自包含的。

优点：

- Published Snapshot 只需固定一个 Dataset Version 和一个 Manifest。
- Reader 不需要解析父版本链或跨版本合并。
- 回滚只需切换到仍可用的历史版本。
- 物理成员生命周期与单个版本关联，清理与审计边界较清晰。
- 更容易证明发布后不可变、读取可重复及版本隔离。

代价：

- 对大体量数据集，全量物化可能产生写放大、存储放大和更长发布准备时间。
- 追加型数据如果每次发布都包含全部历史记录，构建成本会随数据量增长。
- 需要在 Worker/Pipeline 侧规划全量物化、快照生成及资源预算。

### 3.2 不可变片段组合

每个 Dataset Version 固定引用一组不可变物理片段，其中可以包含此前版本创建的成员；Reader 根据该固定集合读取并合并出逻辑数据集。

潜在收益：

- 追加型数据只需写入新片段，减少重复物化。
- 大型数据集可以降低版本构建写放大。
- 对天然 append-only 的事件数据较有吸引力。

但它不是简单地给 Manifest 增加一个 parentVersionId。至少还需要定义：

1. **成员引用授权**：哪个 Dataset Version 可以引用哪个历史成员；引用时必须验证原始发布身份、成员摘要和保留状态。
2. **成员集合快照**：每个版本必须固化完整、排序确定、不可变的有效成员集合；不能在读取时动态追随“最新父版本”。
3. **删除与更正**：事件撤销、迟到修正、订单删除、状态回补如何表达；需要 tombstone、覆盖优先级或重建规则。
4. **合并语义**：同一业务键多片段冲突时如何选择；事件重复如何处理；多成员 JOIN 是否保持同一版本视图。
5. **Schema 演进**：历史片段 Schema 不同，是否允许投影/转换；兼容矩阵和转换版本如何固定。
6. **引用生命周期**：历史成员即使不再是当前 Pointer，也可能仍被多个后续版本引用，不能按“非当前版本”直接清理。
7. **查询固定与清理竞争**：长查询必须固定其完整成员集合；清理流程必须尊重查询租约、版本引用和回滚保留。
8. **失败恢复**：部分片段已写入、引用图未完整登记或版本提交冲突时，如何恢复且不暴露半成品。

这些是新协议和新运行时能力，不是当前 Manifest/Published Snapshot 的自然延伸。

## 4. 首期建议规则

### 4.1 版本完整性规则

1. 一个 Dataset Version 是一个完整逻辑快照，而不是本轮变化集合。
2. 一个 Dataset Version 的读取范围仅由它绑定的 Manifest 成员决定；首期不得隐式继承父版本成员。
3. 一个 Manifest 可以有多个成员，但这些成员必须共同构成当前版本的完整逻辑输出。
4. 不得将增量结果直接标记为完整 Dataset Version。
5. 不得修改已发布 Dataset Version 对应的物理数据；新内容必须使用新 Dataset Version 的物理隔离身份。
6. 如果某个 Dataset 的数据量使完整逻辑快照成本不可接受，应暂停该 Dataset 的 Doris Writer 上线评审，提交片段组合 ADR；不得由某个 Pipeline 私自绕过规则。

### 4.2 对不同数据语义的约束

| 数据语义 | 首期发布要求 | 可采用的构建方式 | 不允许的发布方式 |
|---|---|---|---|
| 订单事件明细（append-only） | 新版本包含截至快照边界的全部有效事件 | 从原始层/中间层增量计算，再物化完整结果 | 只包含本轮新增事件，却把它当作完整版本 |
| 订单当前状态（mutable by business key） | 新版本包含快照边界时全部仍有效订单的最终状态 | 候选版本内按业务键归并后全量物化 | 只包含本轮变化订单；或更新已发布版本 |
| 维度/门店等当前视图 | 新版本包含该版本声明范围内的完整有效维度视图 | 全量快照或可重建物化 | 依赖未声明的历史版本成员 |

“完整”必须相对于 Dataset Contract 声明的业务范围、时间边界和过滤口径判断。若 Dataset 本身定义为“某个时间窗口内的数据”，则完整快照是该窗口内完整，而不是无限历史。

### 4.3 失败关闭

若 Worker 不能证明输出覆盖了 Dataset Contract 所要求的完整范围，Validation 必须返回 FAILED 或 INDETERMINATE，不能默认通过。现有通用 Manifest 的 rowCount/contentDigest 只提供成员级证据，不能自动证明业务范围完整；必须由 Dataset Contract 对应的规则提供完整性证据。

首期不得仅凭“Manifest 成员数大于零”“所有 Stream Load 成功”或“物理对象存在”推断 Dataset Version 完整。

## 5. 对当前架构和代码的影响

### 5.1 当前不需要改动的部分

- Published Dataset Snapshot 继续固定单个 Dataset Version、单个 Manifest 及其成员。
- Manifest V1 暂不增加父版本、历史成员引用或继承关系字段。
- Published Dataset Version Resolver 不增加递归解析。
- Doris POC 先以完整逻辑快照作为基线，验证版本隔离、写入封闭、可见性和读取一致性。
- 不新增跨版本引用计数、成员图或合并查询实现。

### 5.2 Doris Adapter 必须补足的验证

当前物理 POC 需要把“完整逻辑快照”变成可验证证据：

- 对订单事件明细：构造 V1 历史事件与 V2 新增事件，证明 V2 发布结果包含完整预期事件集，而不是只包含新增部分。
- 对订单当前状态：构造 V1 全量订单状态与 V2 部分更新输入，证明最终 V2 物理输出包含全部仍有效订单，且每个业务键只有符合规则的最终状态。
- 发布后尝试写入旧版本，必须由 Adapter/控制面拒绝，并验证旧版本行数与规范化内容摘要不变。
- 对 Manifest 中所有必需成员验证写入完成、可查询和完整性；任一必需成员未就绪，整个 Dataset Version 不得 READY_TO_PUBLISH。
- Reader 读取必须由 Published Snapshot 解析精确物理成员和版本身份；不接受调用方任意传入物理表名或 Dataset Version 过滤值。

### 5.3 对数据规模的成本评估

完整快照成本必须用实际样本与目标 Doris 部署形态测量，至少记录：

- Dataset 逻辑总行数、每次变化行数、成员数及平均/最大成员大小；
- V1→V2 全量物化的写入字节数、耗时、资源消耗；
- 与仅写增量的理论/实测差异；
- Doris 存储占用增长、Compaction/Tablet 影响和查询延迟；
- 版本保留数量、回滚窗口和清理成本。

本文件不预设成本阈值；阈值应由数据规模、SLO、成本预算和 Doris POC 结果共同确定。

## 6. 未来片段组合协议的准入门槛

若完整快照成本不可接受，另立 ADR，至少完成以下设计后才允许实现：

- Manifest 新版本支持显式、不可变的成员引用类型，并区分本版本新建成员与历史成员引用。
- 引用必须绑定原始 Dataset Version、Manifest Digest、Member Key、物理对象版本和 Schema Digest。
- 发布前固化完整成员闭包及其摘要；Reader 不得在查询时动态遍历可变父链。
- 明确 append-only、upsert、delete、correction 的逻辑合并规则和确定性冲突处理。
- 明确 Schema 兼容/转换策略及转换器版本固定方式。
- Published Snapshot 扩展为固定成员集合快照，或由可信服务解析为完整物理读取计划。
- 版本引用图、查询租约、回滚保留与清理审计形成闭环。
- 对 Pointer 切换、并发查询、部分成员失败、历史版本回收和进程崩溃进行真实 MySQL + Doris 集成验证。
- 定义从完整快照到片段组合的兼容迁移方式；不得让旧 Reader 静默读取不完整数据。

## 7. 本轮决策状态

- **首期实施建议：完整逻辑快照。**
- **跨版本不可变片段组合：明确延期，不属于当前已支持能力。**
- **ADR 状态：未批准。** 本文件是 ADR 输入材料，不替代用户/架构评审批准。
- **Doris POC：未执行。** 本文件没有连接 Doris、执行 SQL/DDL、Stream Load 或访问生产环境。
- **代码状态：未修改。** 本轮只新增架构调查文档，不改变 Manifest V1、数据库迁移、Published Snapshot 或服务行为。

## 8. 关联材料

- [Dataset Publication Control 契约](../../architecture/06-dataset-publication-control-contract.md)
- [Dataset Publication Control MySQL 数据模型](../../architecture/07-dataset-publication-control-mysql-data-model.md)
- [Doris 物理版本隔离方案比较](02-physical-version-isolation-options.md)
- [Doris 物理版本隔离 POC 规格](03-physical-version-isolation-poc-spec.md)
