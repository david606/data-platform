# Doris Dataset Version 物理隔离方案比较

> 文档类型：V2 工程实施前设计调查
> 状态：Investigation / Proposed；不是 ADR，不冻结 Doris DDL
> 调查日期：2026-12-11
> 适用分支：`architecture/data-write-publication-v1`

## 1. 目标与结论摘要

本报告比较 Dataset Version 在 Doris 中的物理隔离方式，目标是在不破坏现有 Publication Control 契约的前提下，确保：

1. 候选版本写入期间，已发布版本持续可读。
2. 一个 Dataset Version 的多个输出成员作为一个逻辑发布单元。
3. 旧 Attempt、重试和并发写入不能覆盖其他版本的数据。
4. Data Service 只能读取 Published Pointer 固定的版本。
5. Schema 演进、历史版本保留和孤儿对象清理具备明确边界。

**当前建议进入下一轮 POC 的默认候选：按 Dataset + 兼容 Schema Generation 组织物理表，在表内保留强制的 `dataset_version_id` 版本隔离列；版本列必须由受信任的写入目标解析器注入，并由 Reader 查询构造器强制约束。**

这不是“每个版本物理独立”的等价替代：同一物理表中多个版本共存，隔离依赖强制版本谓词、不可变版本写入约束和 Data Service 的唯一查询入口。若无法证明查询路径始终带有精确版本谓词，必须退回更强的独立物理表方案。

本报告只推荐 POC 优先级，不批准生产 DDL，不代表 Doris Writer/Reader 已实现，也不改变 ADR-0005 的 Proposed 状态。

## 2. 已确认的上位约束

- ADR-0005 提议：发布原子单位是一个逻辑 Dataset Version；一个 Manifest 可以包含多个物理表、分区或对象，必须作为一个版本完整验证后统一切换 Published Pointer。
- Dataset Publication Control 独占 Dataset Version 与 Published Pointer 的逻辑权威。
- Doris Adapter 负责物理写入、验证、读取和清理，不拥有发布权。
- Data Service 在查询开始时固定 Published Dataset Snapshot，不得自行选择最新 Attempt、分区或版本。
- 已有 Manifest 成员类型为 `TABLE`、`PARTITION`、`OBJECT`，并记录 `logicalObjectId`、`physicalLocator`、`physicalObjectVersion`、`schemaDigest`、`contentDigest`、`rowCount`、`byteSize`。
- 当前本地文件 Manifest/Verifier 是模拟适配器；它不能作为 Doris 表、分区或数据内容的证明。

## 3. 候选方案

### 方案 A：每个 Dataset Version 独立物理表

示意：

```text
dataset_orders_v000101
dataset_orders_v000102
dataset_orders_v000103
```

**优点**
- 表级隔离强，Reader 可按 Snapshot 中的目标表读取，不依赖共享表中的版本过滤条件。
- 新版本写入不会对旧版本表执行覆盖型写入。
- 单版本验证、故障定位和版本级保留边界直观。
- 回滚只需由 Pointer 重新指向历史表对应的 Dataset Version。

**代价与风险**
- 每次发布都可能创建表、索引、分区和 Tablet；版本数量增长会放大 FE Catalog、DDL、运维和监控负担。
- 多成员 Dataset Version 会进一步放大表数量。
- Schema 相同也会重复维护表级元数据；Schema 变化还需要明确新表模板与兼容策略。
- 建表、写入、校验和失败清理成为一个更复杂的 Saga；孤儿表不能在发布失败后立即删除。
- Doris 表模型、分桶和部分布局决策在建表时确定，版本表的 DDL 管理必须有严格模板和版本化记录。

**适用条件**
- Dataset 数量和版本发布频率较低。
- 单个 Dataset Version 的隔离优先级高于 Catalog/DDL 成本。
- 需要支持任意 Schema 变化，或无法在共享表中可靠地维护多版本兼容。
- POC 证明表数量和 Tablet 数量在目标集群容量内可控。

### 方案 B：Dataset + Schema Generation 共享表，使用 dataset_version_id 隔离

示意：

```text
dataset_orders_g003
  dataset_version_id = dv-101  -> rows for version 101
  dataset_version_id = dv-102  -> rows for version 102
  dataset_version_id = dv-103  -> rows for version 103
```

同一 Dataset 的兼容 Schema Generation 共用物理表；每个 Dataset Version 的行由不可变版本标识隔离。Schema 不兼容时创建新的 Generation 物理表，而不是强行改变既有 Generation 的语义。

**优点**
- 避免每个 Dataset Version 创建新表，显著降低版本发布导致的表数量增长。
- 物理表可按实际查询模式规划时间分区和 Hash Bucketing，不把每个版本都变成一个独立 Doris 表。
- 版本切换仍由 MySQL Published Pointer 完成；旧版本数据不需要在发布时覆盖或删除。
- 同一 Schema Generation 内可以复用列定义、索引、分桶策略和运维模板。

**代价与风险**
- 版本隔离是逻辑行级隔离，不是表级隔离。任何漏掉 `dataset_version_id` 的查询都可能读到多个版本。
- 所有写入必须带正确版本列；版本列不能由 Worker 自由填写或从非可信输入推断。
- 若使用 Unique Key，版本列必须参与唯一键设计，避免不同版本相同业务主键互相覆盖；还必须遵守 Doris 对分区键与 Unique Key 的约束。
- 历史版本与候选版本共存会增加存储占用；版本清理必须考虑 Publication 历史、回滚窗口、查询保留和正在运行的长查询。
- 同一 Generation 内的 Schema 必须兼容；不兼容 Schema 不能通过“只在 Reader 中解释”来掩盖。

**强制安全条件**
1. `dataset_version_id` 是保留列，由 Doris Adapter 的目标解析/序列化层写入；Worker 业务数据不能覆盖它。
2. Reader 只能接受服务端生成的结构化查询计划，版本谓词由 Snapshot 注入；调用方不能传表名、版本谓词或任意 SQL。
3. 查询执行前验证物理表、Generation、Schema Digest 与 Snapshot/Manifest 完全一致。
4. 所有扫描分支、子查询、JOIN 输入和多成员读取都必须携带同一 Snapshot 绑定的版本约束。
5. 版本谓词缺失、版本列缺失、Generation 不匹配或成员不完整时，整次查询失败关闭，不得回退到“当前最大版本”。
6. 写入目标、Manifest 和验证请求都绑定 Dataset Version、Write Intent、Task/Attempt/Fencing Token/Claim Generation。
7. 版本行一旦被验证并发布，不得通过后续 Load 对相同版本执行覆盖式更新；修正必须创建新的 Dataset Version。

**适用条件**
- Dataset 有持续版本发布需求。
- 同一 Dataset 的多数版本可共享稳定 Schema。
- Data Service 是受治理数据集的唯一读取入口，能强制执行版本谓词。
- POC 能证明谓词注入覆盖所有查询路径，且查询计划有可检查证据。

### 方案 C：每个 Dataset Version 独立分区

示意：

```text
dataset_orders
  PARTITION p_dv_101
  PARTITION p_dv_102
  PARTITION p_dv_103
```

**优点**
- 表数量低于方案 A。
- Doris 分区可用于数据裁剪、归档和生命周期管理。
- 可以在单表中保留版本边界，理论上按分区管理版本。

**代价与风险**
- 每个版本创建一个分区仍会造成分区和 Tablet 数量随版本增长；并非消除了元数据成本，只是将成本从 Table 转移到 Partition/Tablet。
- 分区键必须来自真实且稳定的业务/物理布局维度；将技术版本 ID 强行当作分区键未必符合数据查询模式。
- Unique Key 表的分区键必须属于 Key 列集合，影响业务主键、分区键和唯一性模型的设计。
- 多个 Manifest 成员仍可能分布在不同表/分区，不能据此推导跨成员原子发布。
- 分区生命周期操作不能代替 Publication Control 的版本保留和回滚决策。

**结论**：不作为默认版本隔离方案。只有当 POC 证明版本分区数量、Tablet 数量、分区裁剪收益和清理成本均可接受，且分区键自然符合业务查询维度时，才作为方案 B 的物理布局优化；不应仅为实现版本隔离而建立“每个版本一个分区”。

## 4. 比较矩阵

| 维度 | A：每版本独立表 | B：共享表 + 版本列 | C：每版本独立分区 |
|---|---|---|---|
| 隔离强度 | 表级，强 | 行级，依赖强制谓词 | 分区级，依赖目标路由 |
| 表/分区元数据增长 | 表随版本增长 | 表按 Schema Generation 增长 | 分区随版本增长 |
| 查询版本约束 | 选择精确表 | 必须带精确版本谓词 | 必须选择精确分区 |
| Schema 演进 | 新表即可隔离 | 兼容版本共表，不兼容新 Generation | 同表分区仍共享 Schema |
| 版本回滚 | Pointer 指向历史表 | Pointer 指向历史版本列值 | Pointer 指向历史分区 |
| 清理粒度 | 表级 | 版本行级或经验证的分区级 | 分区级 |
| 适合高频版本发布 | 成本可能较高 | 较适合，需验证谓词安全 | 分区/Tablet 数量可能膨胀 |
| 实施复杂度 | DDL 生命周期复杂 | Reader/Writer 强制版本隔离复杂 | 分区规划和生命周期复杂 |

## 5. 推荐的分层物理模型（待 POC）

推荐把“版本隔离”和“数据布局”分成两个独立决策：

### 5.1 版本隔离层

- 默认候选：`Dataset + Schema Generation` 对应 Doris 物理表。
- 每一行必须携带 `dataset_version_id`。
- 同一 Dataset Version 的多个逻辑输出成员可以映射到一个或多个物理表/分区；Manifest 必须逐成员描述，不能把一个版本简化为单表假设。
- 不兼容 Schema 使用新的 Schema Generation；不得在旧 Generation 中对历史版本做破坏性 Schema 变更。
- 若某个 Dataset 无法满足强制版本过滤、共享 Schema 或历史保留要求，则该 Dataset 可以选择独立表策略；不能把一种布局强制套用到全部 Dataset。

### 5.2 Doris 表模型层

表模型必须根据数据语义选择，不由版本隔离策略代替：

- 追加型明细/事件数据通常评估 Duplicate Key，保留重复事件。
- 需要按业务主键更新的表评估 Unique Key；`dataset_version_id` 必须参与 Key 设计，避免跨版本覆盖。
- 预聚合数据评估 Aggregate Key；版本隔离字段必须参与聚合粒度设计，避免不同版本被合并。
- 对 Unique Key 表，Doris 要求分区键属于 Key 列；具体 Key、分区列和排序列必须根据业务主键及查询模式验证。
- Doris 的表模型在建表时确定，不能将其视为后续可随意切换的配置。

### 5.3 分区与分桶层

- 分区首先服务于常用过滤维度、数据生命周期和可控分区数量；优先评估业务日期/事件日期，而不是默认按 Dataset Version 分区。
- 分桶根据数据规模、集群 BE 数量、热点分布和主要等值过滤条件确定；不在缺少容量数据时预设固定桶数。
- 不以“600+ 门店”推导每门店一张表，也不以“日订单量”直接推导桶数；需要真实数据规模、保留期、宽度、并发查询和集群拓扑测算。
- 物理表名、分区名和 Bucket 策略由服务端模板生成；任何外部请求不得提供自由 DDL 标识符。

## 6. Manifest 与物理定位要求

当前 Manifest 的 `TABLE/PARTITION/OBJECT` 分类足以表达候选对象类型，但 Doris Adapter 需要定义稳定且可解析的 Locator Contract。建议后续扩展/约束如下：

| 信息 | 要求 |
|---|---|
| Cluster Identity | 绑定受管 Doris 集群标识，不接受 Worker 任意输入 |
| Catalog / Database / Table | 绑定服务端登记的逻辑目标与物理 Generation |
| Dataset Version | 显式绑定版本 ID；共享表模式下必须对应强制版本列值 |
| Schema Generation / Digest | 绑定不可变 Schema 版本和摘要 |
| Partition | 仅在成员确实以分区作为验证/清理单位时提供 |
| Load Evidence | Label、TxnId、状态、总行数/加载行数/过滤行数、字节数等作为写入证据 |
| Content Evidence | 明确逻辑行内容摘要算法、规范化规则和采样/全量证明范围；不能将源文件字节 SHA-256 冒充 Doris 表内容摘要 |
| Readiness Evidence | 证明 Load 已达到查询可见状态；不能只记录 HTTP 请求成功 |
| Attempt Binding | Task、Attempt、Fencing Token、Claim Generation、Write Intent 与 Dataset Version 必须一致 |

`physicalObjectVersion` 不能简单等同于 Stream Load Label。Label 是一次 Load 的去重标识，不能替代持久化写入账本，也不能单独证明表内容不可变。

在 Manifest Locator Contract 定义完成前，不应把 Doris 表名拼接规则写入 Worker，也不应允许业务任务生成 Doris SQL。

## 7. 失败、重试和清理语义

### 7.1 部分写入

- 一个 Dataset Version 含多个成员时，Writer 必须逐成员记录 Load 请求与最终状态。
- 任一必需成员未确认可查询，整个 Dataset Version 不得进入 Validation 完成/READY_TO_PUBLISH。
- 部分成功的成员保留为候选物理数据；重试只能按持久化写入账本判断继续、核验或创建新目标，不能盲目重放。
- Doris Load 成功不等于逻辑发布成功；MySQL Pointer CAS 仍是唯一逻辑可见性切换。

### 7.2 Pointer CAS 冲突

- Doris 已写入、但 MySQL Pointer CAS 冲突时，物理数据保持未发布状态。
- 不覆盖前一已发布版本，不把冲突自动改写为新 expected Pointer。
- 候选对象标记为可审计的未引用数据，进入保留期；由清理器在确认无 Pointer/Publication/运行中查询引用后处理。

### 7.3 历史版本清理

- 只有控制面确认版本超出保留策略、没有当前 Pointer/回滚/审计/查询引用，且物理对象身份可精确验证时，才允许清理。
- 共享表模式下不能按表删除版本；需按受控版本谓词删除或通过经过验证的分区生命周期机制清理。
- 删除操作必须具备幂等记录、影响行数/分区证据、重试与审计；清理失败不能改变已发布 Pointer。
- Doris 删除的物理回收可能与逻辑删除不同步；不能将 SQL 返回成功直接解释为磁盘空间已回收。
- 首期在没有查询租约/版本引用跟踪和清理审计前，宁可保留孤儿候选数据，不做自动清理。

## 8. POC 验收矩阵

在目标 Doris 精确版本与目标部署形态上，使用专用 V2 测试库和账号执行。禁止使用生产业务表做试验。

| 编号 | 场景 | 必须证明的结果 |
|---|---|---|
| PVI-01 | 同一 Dataset 连续写入两个版本 | 两版本均保留，Reader 精确读取指定版本 |
| PVI-02 | 两版本具有相同业务主键 | 新版本写入不覆盖旧版本；Unique/Aggregate Key 模型下 Key 设计正确 |
| PVI-03 | 新版本写入期间读取旧版本 | 旧版本结果稳定，不出现候选数据 |
| PVI-04 | Reader 故意遗漏版本谓词 | 查询构造层拒绝执行，而不是返回多版本数据 |
| PVI-05 | JOIN、子查询、多成员读取 | 每个输入均绑定同一 Snapshot 版本；不能跨版本混读 |
| PVI-06 | Schema 兼容变更 | Generation 策略和历史版本读取符合契约 |
| PVI-07 | Schema 不兼容变更 | 新 Generation 隔离，旧版本仍可读 |
| PVI-08 | 多成员部分 Load 成功 | Dataset Version 不可发布，已成功成员可识别、可恢复 |
| PVI-09 | 同版本重复/迟到写入 | 持久化幂等账本阻止覆盖或重复导入 |
| PVI-10 | Pointer CAS 冲突 | 候选数据不对 Reader 可见，旧 Pointer 不受影响 |
| PVI-11 | 长查询跨越 Pointer 切换 | 单次查询仍固定旧 Snapshot，不混用新版本 |
| PVI-12 | 历史版本清理 | 不能删除当前 Pointer、保留窗口或运行查询引用的版本 |
| PVI-13 | 大量版本与分区增长 | FE Catalog、分区/Tablet 数量、查询规划和维护成本可接受 |
| PVI-14 | Doris FE/BE 重启或响应丢失 | 通过 V2 写入账本核对 Load 最终事实，不盲目重放 |

## 9. 尚待确认的关键输入

1. 目标 Doris 4.0.7-rc02 的完整构建信息、FE/BE 拓扑及共享存算/存算分离形态。
2. V2 真实 Dataset 数量、每个 Dataset 的日增量、数据宽度、保留期、版本发布频率和主要查询谓词。
3. 各类 Dataset 的数据语义：追加明细、主键更新还是预聚合。
4. 同一 Dataset Schema 兼容演进的规则，以及是否允许不同版本在同一物理 Generation 共存。
5. Data Service 是否确定为所有受治理查询的唯一入口，以及未来 BI 直连需求。
6. 长查询如何固定 Snapshot、版本引用如何跟踪，以及保留/清理策略。
7. 目标 Doris 的版本列过滤、Delete、分区管理、查询可见性与并发写入行为的真实测试结果。

## 10. 当前结论与下一步

- **POC 首选：方案 B（Dataset + Schema Generation 共享表，强制 dataset_version_id）。**
- **强隔离备选：方案 A（每 Dataset Version 独立表）**，用于无法证明版本谓词安全、Schema 差异大或版本发布频率较低的 Dataset。
- **方案 C 不作为默认版本隔离方式**；只有分区维度本身符合业务查询与生命周期需求时再评估。
- 任何方案都必须维持“物理数据先完整可读，随后 Validation，最后 MySQL Pointer CAS”的发布顺序。
- 在 POC 完成前，不冻结表模型、DDL、Key、分区、桶数、Locator 格式或自动清理策略。

建议下一批工作不是马上开发 Writer，而是补齐一个**目标 Doris 版本的隔离 POC 规格与测试数据模型**：选定一个追加型明细 Dataset 和一个有主键更新语义的 Dataset，验证版本列、Key/Partition 约束、查询谓词强制注入和多版本保留成本。POC 必须在隔离测试环境完成。

## 11. 官方参考

- Apache Doris 4.x Unique Key Model：<https://doris.apache.org/docs/4.x/table-design/data-model/unique/>
- Apache Doris 4.x Table Model Overview：<https://doris.apache.org/docs/4.x/table-design/data-model/intro/>
- Apache Doris 4.x Partitioning and Bucketing：<https://doris.apache.org/docs/4.x/key-features/partitioning-and-bucketing/>
- Apache Doris 4.x Table Design Guide：<https://doris.apache.org/docs/4.x/table-design/overview/>
- V2 Stream Load 与发布边界调查：[`01-stream-load-and-publication-boundary.md`](01-stream-load-and-publication-boundary.md)
- ADR-0005：[`ADR-0005-dataset-write-and-publication-protocol.md`](../../decisions/ADR-0005-dataset-write-and-publication-protocol.md)
