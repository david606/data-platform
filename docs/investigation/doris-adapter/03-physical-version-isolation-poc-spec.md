# Doris 物理版本隔离 POC 规格

> 文档类型：V2 工程实施前 POC 规格
> 状态：Proposed；不是 ADR。第 3、4 节的候选模型仍未冻结。第 15 节是 2026-12-16 对既有 `data_platform_poc.poc_events` 的实测记录。
> 日期：2026-12-11
> 前置调查：`01-stream-load-and-publication-boundary.md`、`02-physical-version-isolation-options.md`

## 1. POC 目标

本 POC 只验证物理模型是否能满足 Dataset Version 的隔离与不可变发布契约，不测生产容量，不连接生产集群，不使用旧系统业务表。

验证两个互补的数据语义：

- **订单事件明细（append-only）**：每条订单事件必须保留，不允许 Doris 去重或聚合。
- **订单当前状态（mutable-by-business-key）**：同一订单在候选版本构建期间允许按业务主键更新，但已发布版本必须冻结。

POC 最重要的判定不是单条 SQL 是否能运行，而是：一个 Dataset Version 在发布后能否代表一份不可变、可重复读取、不会被后续版本写入改变的完整逻辑内容。

## 2. 首要待验证问题：Dataset Version 是完整快照还是增量片段

当前 Publication 契约把 Dataset Version 定义为不可变内容版本，Data Service 按一个 Published Pointer 解析一个 Dataset Version；但当前 Manifest 契约尚未明确一个版本是否必须物理包含完整 Dataset，还是允许引用多个历史不可变成员形成逻辑快照。

这对两类数据尤其关键：

1. 对追加型订单事件，如果每个新版本只写新增事件，那么新版本本身并不是完整数据集。若 Reader 只读取当前版本行，历史事件将不可见。
2. 对订单当前状态，如果同一共享 Unique Key 表直接更新已发布版本中的行，旧 Dataset Version 的内容会被改变，违反不可变版本要求。

POC 必须分别验证以下两种语义，不得混为一谈：

- **完整快照模式**：每个 Dataset Version 对应完整可读的数据集；新版本可能复制/重建全部逻辑数据。模型直观，但写放大和存储成本可能较高。
- **不可变片段组合模式**：每个 Dataset Version 的 Manifest 引用一个确定的不可变成员集合（可含此前版本已产生且仍保留的片段），Reader 根据固定 Manifest 读取该集合。该模式需要明确成员复用授权、快照成员集合、删除/更正语义、查询合并规则和引用保留机制；当前代码/契约尚不能视为已支持。

**POC 初始测试以完整快照模式为基准。** 片段组合只做设计评估，不擅自扩展现有 Manifest 语义。若完整快照成本不可接受，必须另立 ADR/契约变更后再实现增量片段模式。

## 3. POC 数据模型 A：订单事件明细（Duplicate Key）

### 3.1 业务语义

每一行表示一条不可变订单事件，例如订单创建、支付确认、配送状态变化或退款事件。相同 `order_id` 可以出现多行；事件唯一性由上游稳定的 `event_id` 及来源身份表达，不依赖 Doris Duplicate Key 去重。

建议逻辑列：

| 列 | 类型建议 | 约束/用途 |
|---|---|---|
| `dataset_version_id` | VARCHAR | 平台注入的版本隔离列，非 Worker 可覆盖字段 |
| `event_date` | DATE | 事件业务日期；用于时间过滤/候选分区键 |
| `event_id` | VARCHAR | 上游事件稳定身份 |
| `order_id` | VARCHAR | 订单业务标识 |
| `store_id` | VARCHAR | 门店维度 |
| `source_system` | VARCHAR | 来源系统 |
| `event_type` | VARCHAR | 事件类型 |
| `event_time` | DATETIME | 事件发生时间 |
| `payload_digest` | CHAR/VARCHAR | 规范化事件内容摘要/审计辅助 |

### 3.2 表模型与布局候选

- 表模型：Duplicate Key；保留重复记录，不承担业务去重。
- 排序 Key 候选：`(dataset_version_id, event_date, order_id, event_id)`。这是排序选择，不是唯一性约束。
- 分区候选：按 `event_date` 做 RANGE 月分区；是否启用 Auto Partition 由目标版本兼容性及分区生命周期测试决定。
- 分桶候选：按高基数且查询常用的 `order_id` 或 `event_id` HASH；通过 EXPLAIN 和负载样本比较，不在本规格预设桶数。
- 版本列必须出现在每次写入记录中，Writer 对输入数据做列映射时注入固定版本值；拒绝输入数据携带同名冲突列。

### 3.3 关键验证

1. 同一 Dataset 的 V1、V2 有相同 `order_id`，但不同 `dataset_version_id`，两者均可独立查询。
2. 同一事件重复输入是否按业务规则保留；Duplicate Key 不得被误认为幂等账本。
3. V2 写入期间读取 V1，结果行数与摘要不变。
4. Reader 缺少版本谓词时，查询构造层拒绝生成/执行 SQL。
5. 事件日期跨月、迟到事件及分区不存在时，写入行为符合显式分区策略。
6. 如果采用完整快照，V2 必须包含 V1 的历史事件加新增事件；只写增量后不能宣称 V2 是完整快照。

## 4. POC 数据模型 B：订单当前状态（Unique Key）

### 4.1 业务语义

每一行表示一个订单在 Dataset Version 构建完成时的当前状态。构建候选版本时，同一订单可以出现多次更新，最终读取每个订单在该候选版本中的最后状态；但发布后该版本禁止继续写入。

建议逻辑列：

| 列 | 类型建议 | 约束/用途 |
|---|---|---|
| `dataset_version_id` | VARCHAR | 版本隔离列，必须属于 Unique Key |
| `order_date` | DATE | 订单创建日期；若用作分区键，也必须属于 Unique Key |
| `order_id` | VARCHAR | 订单业务主键 |
| `store_id` | VARCHAR | 门店维度 |
| `order_status` | VARCHAR | 当前订单状态 |
| `paid_amount` | DECIMAL | 标准化金额 |
| `source_updated_at` | DATETIME | 来源更新时间 |
| `record_revision` | BIGINT | 来源或平台定义的单调修订序号，用于避免乱序覆盖 |

### 4.2 表模型与布局候选

- 表模型：Unique Key + Merge-on-Write，适合按业务主键更新的当前状态语义。
- Unique Key 候选：`(dataset_version_id, order_id)`。
- 如果按 `order_date` 分区，候选 Key 必须包含 `order_date`，例如 `(dataset_version_id, order_date, order_id)`；前提是订单日期不可变且它确实属于业务唯一身份。若该前提不成立，不得为分区而扭曲业务主键，应先评估不分区或其他布局。
- 分桶候选：按 `order_id` 或 `(store_id, order_id)` HASH；以实际过滤与 JOIN 方式评估，桶数由 POC 数据量/BE 拓扑测算。
- `dataset_version_id` 必须进入 Unique Key，否则不同版本相同 `order_id` 的写入会互相覆盖。
- `record_revision` 的乱序防护语义必须通过目标 Doris 版本支持的写入机制验证；不能假设简单的 Stream Load 会自动按该列选择最大修订值。若无法证明乱序安全，Writer 必须在写入前按固定输入快照排序/归并，或拒绝不确定输入。

### 4.3 发布冻结规则

- 候选版本写入期间允许对该版本进行 UPSERT。
- 在物理验证和 Publication 准备前，Writer 必须关闭该版本的写入窗口，并记录最终 Load/写入账本。
- Dataset Version 进入 READY_TO_PUBLISH 之前，验证器要证明该版本已停止写入，且所有必需 Load 均达到可查询状态。
- Dataset Version 发布后，不允许再对该版本执行 UPSERT、DELETE、覆盖式 Stream Load 或改变其 Schema/物理成员。
- 新版本必须使用新的 `dataset_version_id`。如果 V2 是完整快照，则需要把仍有效订单状态完整物化到 V2，而不是只写本轮变更。
- 若未来需要“发布后持续更新的当前状态表”，它不符合本期不可变 Dataset Version 语义，必须另设在线状态服务或版本化快照/片段协议，不能复用已发布版本表。

### 4.4 关键验证

1. 同一版本内相同业务主键的连续 UPSERT 产生预期最终状态。
2. 相同订单在 V1、V2 同时存在且互不覆盖。
3. V1 发布后尝试写入 V1 必须被控制面/Writer 拒绝；不能只依赖调用方约定。
4. 同一版本写入乱序时，较旧 revision 不得覆盖较新 revision；若目标引擎/写入协议不能提供证明，必须在 Adapter 侧预处理或拒绝。
5. 分区键属于 Unique Key 的约束得到目标 Doris 版本验证。
6. 对 V2 完整快照进行读取时，不得遗漏 V1 中仍有效但本轮没有变化的订单。

## 5. SQL/查询契约（逻辑示例，不是可执行 DDL）

以下仅展示必须成立的逻辑条件，不冻结字段长度、索引、分区语法、Bucket 数或 Doris Properties。

### 5.1 写入目标解析

Writer 不接受外部传入的 Database/Table/Partition/列清单。它接收 Dataset/Version/Intent/Attempt 身份，向受信任的目标解析器请求已登记的目标描述。目标解析器返回：

- Doris Cluster Identity；
- Catalog/Database/Table；
- Schema Generation/Digest；
- Dataset Version ID；
- 允许写入的列映射和版本列注入规则；
- 写入状态/关闭状态；
- 固定的 Load Label 命名空间与幂等请求身份。

同一个物理写入请求的所有重试必须先查 V2 持久化写入账本，不得仅依赖 Doris Label 的短期去重窗口。

### 5.2 Reader 查询约束

事件明细：

```sql
SELECT event_date, event_id, order_id, store_id, event_type, event_time
FROM <server-resolved-table>
WHERE dataset_version_id = ?
  AND event_date >= ?
  AND event_date < ?;
```

订单状态：

```sql
SELECT order_date, order_id, store_id, order_status, paid_amount
FROM <server-resolved-table>
WHERE dataset_version_id = ?
  AND order_date >= ?
  AND order_date < ?;
```

- 版本参数来自 Published Dataset Snapshot，不来自客户端输入。
- 表标识符来自服务端登记的 Manifest/Schema 映射；SQL 参数只能绑定值，不能将客户端字符串拼接为表名。
- JOIN、子查询、CTE 和多成员读取中的每个物理输入都必须绑定同一 Snapshot 中对应的版本成员。
- 单次查询启动后固定 Snapshot；Pointer 后续变化不改变当前查询版本。
- 查询构造器必须拒绝缺失/冲突的版本约束，不能通过默认值补齐。

## 6. 物理成员和 Manifest 证据

每个成员至少应能证明：

- 逻辑 Dataset/对象 ID 与 Dataset Version 的映射；
- Doris Cluster/Database/Table/Partition 身份；
- Schema Generation 和 Schema Digest；
- Dataset Version ID 与物理行版本隔离方式；
- 每个 Load 的 Label、TxnId、请求摘要、响应状态及总/加载/过滤行数；
- 最终可查询状态证据；
- Row Count、Byte Size 以及内容摘要的计算口径；
- Task/Attempt/Fencing Token/Claim Generation/Write Intent 身份绑定；
- 候选版本写入已封闭的证据。

源文件 SHA-256 不等于 Doris 表逻辑行内容摘要。POC 必须选定可重复的行规范化规则（列顺序、NULL、Decimal、时间时区、字符编码、排序和重复行处理），否则不能宣称已验证内容摘要。

## 7. POC 测试用例与通过标准

| ID | 场景 | 通过标准 |
|---|---|---|
| POC-01 | 事件明细 V1/V2 相同订单 ID | 两个版本均可独立完整读取 |
| POC-02 | 事件明细重复 event_id | 结果符合明确的上游去重策略，不误用 Duplicate Key 去重 |
| POC-03 | 事件明细 V2 仅写增量 | 若被标为完整快照必须失败；不能漏掉历史事件 |
| POC-04 | 订单状态同版本多次 UPSERT | 候选版本返回预期最终状态 |
| POC-05 | 订单状态 V1/V2 相同 order_id | 两版本值互不覆盖 |
| POC-06 | 发布后继续写 V1 | Adapter/控制面拒绝写入，V1 查询结果保持不变 |
| POC-07 | UPSERT 乱序 | 旧 revision 不得覆盖新 revision，或系统明确拒绝不确定批次 |
| POC-08 | Unique Key + 分区键 | 目标 Doris 构建验证 Key/Partition 约束 |
| POC-09 | Reader 缺少版本谓词 | 查询构造器在发送 SQL 前拒绝 |
| POC-10 | JOIN/CTE/子查询 | 每个物理输入绑定同一 Snapshot 的正确版本 |
| POC-11 | V2 写入期间读取 V1 | V1 行数和规范化摘要保持不变 |
| POC-12 | 多成员部分 Load 成功 | 整个 Dataset Version 不可进入 READY_TO_PUBLISH |
| POC-13 | Pointer CAS 冲突 | 候选版本仍不可见，前一 Pointer 保持有效 |
| POC-14 | 长查询跨 Pointer 切换 | 当前查询继续读取启动时固定的版本 |
| POC-15 | Schema 兼容/不兼容演进 | 兼容版本按 Generation 规则读取，不兼容版本使用新 Generation |
| POC-16 | 多版本保留/清理 | 不删除当前 Pointer、回滚保留版本或运行查询引用的物理成员 |

所有用例至少记录：Doris 精确版本/build、部署形态、DDL、样本数据规模、请求参数、响应证据、查询结果、EXPLAIN、执行时间和结论。只在开发者本机 Mock 或 H2 上通过，不算 Doris POC 通过。

## 8. 测试环境与样本规模

- 使用隔离的 Doris 测试集群/命名空间和 V2 专用账号。
- 不连接生产集群，不使用旧系统数据库、账号或表。
- 样本数据先使用可复现的小数据集验证正确性，再按容量计划逐步扩大；不在缺少集群拓扑时预设固定桶数。
- 至少构造两个 Dataset Version、两个 Attempt、一个 Pointer 冲突、一个部分成员失败和一个跨 Pointer 切换长查询。
- 测试结束保留 DDL、数据生成种子、Manifest 样例、Load 账本、EXPLAIN、查询输出和清理审计。

## 9. 决策门槛

POC 结束后按以下规则形成决策建议：

1. 如果共享表 + 版本列无法证明所有查询路径强制过滤，或发布后版本仍可被后续写入修改，则该方案不通过；该 Dataset 采用独立物理表，或先补足查询治理/写入封闭能力。
2. 如果完整快照模式在目标数据量下的写放大/存储成本不可接受，暂停 Doris Writer 实施，先设计不可变片段组合协议并更新 Manifest、Snapshot 和 Reader 契约。
3. 如果 Unique Key 需要把不稳定字段加入 Key 才能满足分区约束，不得牺牲业务唯一性；评估不分区或改用独立物理表。
4. 如果多成员写入无法在 Publication 前证明全部可查询，则不得进入 READY_TO_PUBLISH。
5. 只有 POC 证据完整、设计决策获批准后，才能将 Doris Writer/Verifier/Reader 的实现拆分为代码任务。

## 10. 官方依据

- Apache Doris 4.x [Duplicate Key Model](https://doris.apache.org/docs/4.x/table-design/data-model/duplicate/)：追加保留语义。
- Apache Doris 4.x [Unique Key Model](https://doris.apache.org/docs/4.x/table-design/data-model/unique/)：主键更新语义、Merge-on-Write 和分区键必须属于 Key 列的约束。
- Apache Doris 4.x [Partitioning and Bucketing](https://doris.apache.org/docs/4.x/key-features/partitioning-and-bucketing/)：分区裁剪、Bucket/Tablet 与布局选择。
- Apache Doris 4.x [Table Design POC Guide](https://doris.apache.org/docs/4.x/getting-started/before-you-start-the-poc/)：模型、排序、分区、分桶与数据导入验证。
- V2 物理版本隔离方案比较：[`02-physical-version-isolation-options.md`](02-physical-version-isolation-options.md)
- V2 发布契约：[`06-dataset-publication-control-contract.md`](../../architecture/06-dataset-publication-control-contract.md)

## 11. 本轮状态

- 已形成两个数据语义的 POC 规格。
- 已明确 Dataset Version 完整快照与增量片段组合之间的关键契约缺口。
- 未执行 Doris SQL、DDL、Stream Load 或生产连接。
- 未冻结表名、列类型长度、分区周期、Bucket 数、Key 模型最终定义或版本隔离 ADR。
- 下一步应先评审“完整快照 vs 不可变片段组合”的产品/数据契约，再在隔离 Doris 测试环境执行 POC。


## 12. POC 环境准入核验（实施前 Gate 0）

本节是 POC 的环境准入记录与必需检查项。维护责任：数据平台工程负责人；当隔离 Doris 环境、部署版本或网络/账号发生变化时更新。它不构成 Doris 部署完成或连通性验证报告。

### 12.1 当前仓库可确认的环境事实

核验分支：`architecture/data-write-publication-v1`；核验提交：`756d16462e08882d3e88ab686e8085f3cfd8509b`。

| 项目 | 当前可确认事实 | Gate 0 结论 |
|---|---|---|
| 开发 Compose | `deploy/compose/compose.yaml` 包含平台应用和开发依赖，但没有 Doris FE/BE 服务定义 | 不具备一键启动 Doris POC 的环境 |
| V2 Doris 配置 | 当前 Platform Management 配置未定义 Doris 连接、Catalog、数据库或账号参数 | 尚无可供 V2 Adapter 使用的目标连接配置 |
| 生产 Doris 证据 | 归档只读证据记录 Doris 4.0.7-rc02、FE/BE 地址及端口 | 仅是旧系统生产环境事实，不是隔离 POC 环境 |
| 生产权限与拓扑 | 既有调查没有完整证明 V2 专用库/账号、FE/BE 完整拓扑、目标部署形态及写入权限 | 不满足 POC 环境准入 |
| Doris POC 执行 | 当前没有目标隔离集群的可复核连通性、版本、DDL 或查询证据 | NOT EXECUTED |

**Gate 0 当前状态：BLOCKED。** 当前仓库本身没有提供 Doris POC 服务；生产 Doris 不能作为替代测试环境。不得把生产只读账号、旧系统写入账号或旧业务表用于本 POC，也不得因为生产环境存在 Doris 就推断 V2 已有 Doris 连接能力。

### 12.2 环境准入必需输入

开始任何 Doris SQL/DDL/Stream Load 前，必须先由环境所有者提供并核验以下信息：

| 输入 | 必需证据 | 失败处理 |
|---|---|---|
| 隔离环境归属 | 明确的测试集群/命名空间、负责人、用途和销毁审批边界 | 未确认不得连接 |
| 精确版本 | FE 与 BE 的完整版本/build/hash；不能只写 Doris 4.x | FE/BE 版本不一致或无法确认则阻断 |
| 部署形态 | FE/BE 节点清单、共享存算或存算分离、网络/代理路径 | 无法判断 2PC/MOW 等兼容边界则不测试相关能力 |
| 网络路径 | POC 执行机到 FE HTTP、MySQL 协议端口及 Stream Load 所需 BE 路径的连通性证据 | 仅 FE 可达但 BE 重定向不可达时不得判定 Stream Load 可用 |
| 专用身份 | V2 POC 专用账号、独立数据库、最小权限范围和凭据安全注入方式 | 不使用生产账号或旧系统账号；权限过大则先收敛 |
| 资源与隔离 | 可用 CPU/内存/磁盘、并发限制、资源组/配额及其他租户影响 | 资源边界不明时只允许静态设计，不运行负载测试 |
| 数据与清理 | 合成数据生成种子、数据规模、对象命名空间、清理审批和回收方式 | 无法证明只会清理 POC 对象时不得执行清理 |
| 观测证据 | FE/BE 日志访问方式、查询审计、Load 结果留存及时间同步 | 无法追踪 Load 状态时不开展可靠性测试 |

凭据不得提交到 Git、Markdown、Compose 默认值或 CI 日志。实际执行时通过本地受控 Secret 注入；文档只记录变量名、权限摘要和凭据所有者，不记录密钥值。

### 12.3 Gate 0 核验顺序

1. 先取得隔离环境所有者确认及专用账号，不先尝试扫描或探测未知主机。
2. 使用只读身份核验 FE/BE 版本、节点状态、部署形态、数据库列表及账号授权范围；不得执行 DDL、写入或修改集群配置。
3. 核验 FE HTTP 与 MySQL 协议连接；再以经批准的无写入方式确认 Stream Load 所需的 FE→BE 重定向路径。不得用生产集群完成这一步。
4. 确认专用数据库和对象命名空间仅属于 POC；明确清理只针对带 POC 标识的对象。
5. 记录核验日期、执行主体、目标环境标识、脱敏后的版本/拓扑、命令结果和证据位置。
6. 所有必需项通过后，Gate 0 才可标记 READY；随后按 POC-01 至 POC-16 分阶段执行。

### 12.4 不允许的捷径

- 不把旧系统生产 Doris 当作开发/POC 集群。
- 不向生产环境执行 CREATE、ALTER、DROP、INSERT、UPDATE、DELETE、Stream Load 或压力测试。
- 不把“端口可连接”当成“FE/BE 完整可用”或“Stream Load 可用”。
- 不在缺少隔离证明时使用共享数据库或复用旧表。
- 不先写入再补做账号授权、数据隔离和清理方案。
- 不为追求快速验证而关闭过滤检查、跳过物理可见性检查或绕过版本隔离。

### 12.5 Gate 0 通过后的下一批工作

Gate 0 通过后，先执行最小只读兼容性核验，再创建 POC 专属数据库/表。POC-01/02/04/05 的小样本正确性验证通过后，再扩展到并发、失败恢复、Pointer 切换和长查询场景。DDL、Stream Load 和清理脚本必须全部限定在 POC 专属命名空间，并经人工复核后执行。

**本次核验结论：Gate 0 = BLOCKED；没有连接 Doris，没有执行 SQL/DDL/Stream Load，也没有触碰生产环境。**


## 13. Gate 0 独立复核记录（2026-12-13）

复核分支：`architecture/data-write-publication-v1`  
复核基线提交：`1145ea9c804d535e691a5ebec8ecd43e794336c4`  
复核范围：POC 准入规格、Doris Adapter 调查记录、Data Service 配置、开发 Compose 与部署架构。  
复核方式：Git 仓库静态检查；未连接任何 Doris 集群，未执行网络探测、SQL、DDL、Stream Load、写入、压测或清理。

### 13.1 当前仓库证据

| 检查项 | 当前观察 | 结论 |
|---|---|---|
| 开发 Compose 基础设施 | 平台默认 `compose.infrastructure.yaml` 仍只定义 MySQL 与 Kafka；新增独立 `compose.doris-poc.yaml`，不改变默认平台栈 | PASS（配置存在）；尚未启动验证 |
| Doris POC Compose | `deploy/compose/compose.doris-poc.yaml` 使用官方 `apache/doris:all-in-one-4.1.5`，固定 ARM64，单容器 FE+BE，独立网络/命名卷，端口仅绑定 `127.0.0.1` | PASS（静态配置）；运行态未验证 |
| Data Service 连接配置 | `services/data-service/src/main/resources/application.yml` 只有 Data Service MySQL DataSource、Nacos 和 Platform Management HTTP 地址；`storage-profiles: []` 默认关闭物理存储适配器 | PASS（安全默认值）：当前部署不会因默认配置启用 Doris Reader；但没有 Doris 目标连接能力 |
| Doris Reader/Writer | 当前调查记录确认尚无真实 Doris Reader、Writer 或 Verifier | BLOCKED：没有可执行适配器或真实读写验证 |
| 专用目标身份 | 仓库没有已核验的 V2 POC 专用 Doris Database、账号及最小权限授权证据 | BLOCKED：不得借用旧系统 `doris_rw`、`doris_read_only` 或旧业务表 |
| 本地环境资源 | 用户确认 Mac ARM64；物理内存 16 GiB；Docker Desktop 8 CPU、约 7.75 GiB 内存；根卷可用约 45 GiB | PASS（资源信息已提供）；容器尚未启动 |
| Secret 注入 | 开发环境示例明确要求本地非生产凭据，不允许提交生产端点/凭据；当前尚无已批准的 Doris POC 凭据注入与权限证明 | BLOCKED：不能通过 Git、Compose 默认值或 CI 日志传递真实凭据 |
| POC 数据与清理 | POC 规格已定义专属命名空间、合成数据、清理审批和审计要求；没有目标环境专属对象范围及清理授权证据 | BLOCKED：不得创建或清理任何 Doris 对象 |

### 13.2 复核结论

**Gate 0 = BLOCKED，维持原状态，不批准任何 Doris 连接或物理 POC 操作。**

当前代码的安全默认值是正确方向：Data Service 没有 Doris 连接配置，物理存储 Profile 默认空集合；开发 Compose 也没有 Doris 服务。不能为了推进 POC 而把旧生产 Doris 地址临时写入配置、把生产只读账号当成测试账号，或直接复用旧系统业务表。

本次复核没有发现可以把 Gate 0 改为 READY 的新证据。此前归档的生产 Doris 版本和拓扑只能作为旧系统环境事实，不能证明 V2 POC 隔离条件成立。

### 13.3 Gate 0 解除前必须取得的外部证据

以下证据必须来自环境所有者或经批准的基础设施交付，不得由开发者对未知主机自行扫描来替代：

1. **环境归属与隔离证明**：书面确认该 Doris 集群/命名空间专供 V2 POC，负责人、用途、生命周期和销毁审批边界明确；明确排除旧生产集群。
2. **版本与拓扑证明**：FE/BE 精确版本、build/hash、节点清单、部署形态、网络/代理路径及目标能力兼容性。
3. **专用身份与授权证明**：V2 POC 专用账号和独立 Database；授权范围限定在 POC 命名空间，分别说明只读核验和后续写入阶段所需权限。禁止复用旧系统账号。
4. **网络路径证明**：由环境所有者确认执行机到 FE 的批准路径，以及后续 Stream Load 所需 FE→BE 重定向路径；未获批准前不做连通性探测。
5. **凭据注入证明**：凭据仅通过本地受控 Secret/环境注入，不进入 Git、Markdown、Compose 示例、镜像或 CI 日志；当前 Secret 完整治理仍可后置，但 POC 凭据的最小安全注入不能省略。
6. **资源与数据边界**：资源配额/并发限制明确；样本为可复现合成数据；目标对象使用独立 POC 标识；清理脚本只接受明确的 POC 命名空间并经人工复核。
7. **证据留存与审计**：能够保存脱敏后的版本/拓扑、账号权限摘要、只读核验结果、Load/查询证据、执行主体和时间信息。

### 13.4 允许的下一步与禁止事项

Gate 0 仍为 BLOCKED 时，只允许继续静态设计、审查 POC 脚本和准备证据模板；不允许连接生产 Doris，也不允许连接尚未完成隔离证明的其他 Doris 环境。

Gate 0 全部证据经复核通过后，先进行批准范围内的只读兼容性核验；只有该核验通过并获得独立操作批准，才可创建 POC 专属 Database/Table、执行小样本 DDL/Stream Load 和 POC-01/02/04/05。并发、失败恢复、Pointer 切换、长查询、清理和资源测试仍按 POC 规格分阶段授权，不因 Gate 0 通过而自动获批。

**本轮未改变 Gate 状态，未触碰任何 Doris 环境。**


## 14. Mac 本地 Docker Doris POC 环境（2026-12-14）

### 14.1 本机资源核验

用户提供的本机只读信息：

| 项目 | 实测值 | 判断 |
|---|---:|---|
| CPU 架构 | `arm64` | 与 Doris ARM64 镜像匹配 |
| 物理内存 | 16 GiB | 可用于轻量本地 POC；不等同生产资源 |
| Docker CPU | 8 | 足以运行单 FE + 单 BE 测试实例 |
| Docker 内存 | 8,319,776,624 bytes（约 7.75 GiB） | 需要限制 Doris 容器资源，并避免同时启动过多其他容器 |
| 根卷可用空间 | 约 45 GiB | 足以开始小规模 POC；需观察镜像与数据卷增长 |

### 14.2 固定的本地部署方案

新增独立配置：`deploy/compose/compose.doris-poc.yaml`。

- 镜像：`apache/doris:all-in-one-4.1.5`；官方 Docker Hub 提供 `linux/arm64` 镜像。
- 拓扑：单容器内运行 1 FE + 1 BE；仅用于功能与集成 POC。
- 资源上限：4 CPU、4 GiB 容器内存；FE Heap 默认 1 GiB、BE Heap 默认 512 MiB，可通过本地环境变量覆盖。
- 网络：独立 Docker bridge network，不加入平台默认网络。
- 端口：9030（MySQL 协议）、8030（FE HTTP）、8040（BE HTTP），均只绑定宿主机回环地址。
- 持久化：FE 元数据与 BE 数据分别使用独立命名卷；普通 `docker compose down` 不删除数据，明确执行 `down -v` 才会删除卷。
- 镜像默认单副本、单节点，不具备生产高可用或副本容错能力。

官方 all-in-one 镜像是 Doris 官方提供的 CI/开发测试夹具，支持 ARM64，并内置健康检查；其默认单副本与本地资源调优不代表生产部署。Docker Desktop 上 Stream Load 的 FE→BE 重定向不应从宿主机直接发起，后续写入验证应从同一 Docker 网络内的客户端执行。

### 14.3 启动前提与命令

在仓库根目录执行：

```bash
docker compose -f deploy/compose/compose.doris-poc.yaml config
docker compose -f deploy/compose/compose.doris-poc.yaml up -d --wait
docker compose -f deploy/compose/compose.doris-poc.yaml ps
```

首次启动会拉取 ARM64 镜像。启动后先检查容器健康状态和 Doris FE/BE 存活状态；未通过前不得创建 POC 数据库/表或执行 Stream Load。宿主机可通过 `127.0.0.1:9030` 进行只读连接核验；Stream Load 后续从容器网络内执行。

停止但保留数据：

```bash
docker compose -f deploy/compose/compose.doris-poc.yaml down
```

仅在确认需要销毁本地 POC 数据时，才显式执行：

```bash
docker compose -f deploy/compose/compose.doris-poc.yaml down -v
```

### 14.4 当前状态

- 本机 ARM64 与 Docker 资源信息已核验。
- 独立 Doris Compose 配置已加入仓库；平台默认 Compose 与既有最小 POC 不受影响。
- 尚未在用户 Mac 上拉取镜像、启动容器或核验 FE/BE 健康状态。
- 尚未执行 Doris SQL、DDL、账号创建、Stream Load 或数据清理。
- **Gate 0 仍为 BLOCKED（等待本机启动与健康核验）；不得把配置存在视为 Doris 已部署。**
- 该本地单节点环境只用于 POC 功能正确性；不用于生产容量、HA、性能或容错结论。
- 第 14 节只描述本机 Docker Compose。既有 Alienware `data_platform_poc.poc_events` 的实测见第 15 节，不改变本节的 Compose 状态。

## 15. 既有 poc_events 重复写入实测（2026-12-16）

> 记录类型：调查证据。不修改第 3、4 节的候选模型，也不表示这些候选已经批准。
> 基线：`a3dde60`。只新增四字段身份，不删除已有行，不执行 DDL。

### 15.1 环境

客户端连接 `192.168.0.198:9030`，JDBC 用户为 `'root'@'192.168.0.199'`，`SELECT DATABASE()` 为 `data_platform_poc`。`SHOW DATABASES` 只有 `__internal_schema`、`data_platform_poc`、`doris_poc`、`information_schema`、`mysql`，没有生产库 `trade_warehouse`。`SHOW FRONTENDS` 的 FE 地址是 `172.30.80.2`，版本 `doris-4.0.7-rc02-35854e7e92a`。这与生产证据中的 `172.21.0.2` 不是同一 FE。本机 `127.0.0.1:9030` 未监听，因此本次不是 `compose.doris-poc.yaml` 的容器。

写入目标只有 `data_platform_poc.poc_events`。`doris_poc.events` 未写入。实验前该表 1 行，身份是既有 `doriswitd189c51a0fcb44a59295e4bdf6749eaf / attempt-1 / 7 / 1`。实验后这行计数仍是 1。

### 15.2 SHOW CREATE TABLE

```sql
CREATE TABLE `poc_events` (
  `task_id` varchar(128) NOT NULL,
  `attempt_id` varchar(128) NOT NULL,
  `fencing_token` bigint NOT NULL,
  `claim_generation` bigint NOT NULL,
  `output_content` text NOT NULL
) ENGINE=OLAP
UNIQUE KEY(`task_id`, `attempt_id`, `fencing_token`, `claim_generation`)
DISTRIBUTED BY HASH(`task_id`) BUCKETS 1
PROPERTIES (
"replication_allocation" = "tag.location.default: 1",
"min_load_replica_num" = "-1",
"is_being_synced" = "false",
"storage_medium" = "hdd",
"storage_format" = "V2",
"inverted_index_storage_format" = "V3",
"enable_unique_key_merge_on_write" = "true",
"light_schema_change" = "true",
"disable_auto_compaction" = "false",
"enable_single_replica_compaction" = "false",
"group_commit_interval_ms" = "10000",
"group_commit_data_bytes" = "134217728",
"enable_mow_light_delete" = "false"
);
```

表模型是 Unique Key，Key 顺序为 `task_id, attempt_id, fencing_token, claim_generation`。四个身份字段类型分别是 `varchar(128)`、`varchar(128)`、`bigint`、`bigint`。分布是 `HASH(task_id)` 1 个桶，副本 1。`SHOW PARTITIONS` 只有默认分区 `poc_events`，`PartitionKey` 为空，没有动态分区属性，建表语句中没有 Sequence Column。`enable_unique_key_merge_on_write=true`。

### 15.3 实验

JDBC 驱动是 `mysql-connector-j-9.5.0`。写入和读取使用 `DorisWorkerOutputWriter` 的同一条参数化 SQL。下列结果是驱动返回值；随后的 SQL `COUNT(*)` 与内容一致。

实验 A，身份 `dorisdupAab344b15c0a44d01b6f60e48be2af0c5 / attempt-dup-a / 21 / 1`：

1. `INSERT` 内容 `same-content-A`：成功，`updateCount=1`。读取 1 行，原文 `same-content-A`。
2. 同一身份再次 `INSERT` 相同内容：成功，`updateCount=1`，没有异常。读取仍是 1 行，原文仍是 `same-content-A`。

实验 B，身份 `dorisdupBab344b15c0a44d01b6f60e48be2af0c5 / attempt-dup-b / 22 / 1`：

1. `INSERT` 内容 `original-content-B`：成功，`updateCount=1`。读取 1 行，原文 `original-content-B`。
2. 同一身份 `INSERT` 内容 `different-content-B`：成功，`updateCount=1`，没有异常。读取 1 行，原文变为 `different-content-B`。`original-content-B` 不再出现。

实验 C：

1. 身份 `dorisdupCab344b15c0a44d01b6f60e48be2af0c5 / attempt-dup-c / 23 / 1` 插入 `output_content` 为 SQL NULL。客户端收到 `java.sql.SQLException`，`SQLState=HY000`，`errorCode=1105`，消息包含 `null value for not null column`。随后四字段读取为 0 行。这是异常且物理行不存在。
2. 身份 `dorisdupTab344b15c0a44d01b6f60e48be2af0c5 / attempt-dup-t / 25 / 1` 将网络超时设为 1 毫秒后插入 `timeout-content-C`。客户端收到 `com.mysql.cj.jdbc.exceptions.CommunicationsException`，`SQLState=08S01`。另一条连接按四字段读取到 1 行，原文是 `timeout-content-C`。这是客户端异常且物理写入已经存在。

未使用过的身份 `dorisdupZ... / attempt-zero / 24 / 1` 读取为 0 行，对应 `readOutputContent` 的 `present=false`。以上所有命中查询都是 1 行，`AmbiguousOutputException` 没有被这次实测触发。

实验后全表 4 行：原测试行 1 行，A、B、超时身份各 1 行。NULL 身份没有留下行。这些新行保留，未删除。

### 15.4 结论

这张表现有模型是 Unique Key Merge-on-Write，不是 Duplicate Key，也不是 Aggregate Key。相同内容的第二次 JDBC `INSERT` 不会留下第二行可见记录。不同内容的第二次 JDBC `INSERT` 会静默覆盖，不会稳定拒绝。`INSERT` 返回成功或抛出通信异常，都不能单独证明物理结果；实验 C 的超时已经证明异常之后仍能读到预期原文。

因此物理写入在写 Manifest 前必须按四字段重新读取：恰好一行且原文与本次调用完全一致才继续。`INSERT` 抛异常时也要读取。0 行、多行、内容不一致或读取失败，都不得写 Manifest。这个确认不能阻止 Unique Key 覆盖旧原文，所以不同内容仍然必须由 Registration 挡住第二次写入。

当前适配器还没有这次读取确认，不能接入 ClaimAware。最小改动只在 `DorisWorkerOutputWriterAdapter`：`INSERT` 返回后以及 `INSERT` 异常后都执行现有 `readOutputContent`，通过后才写本地 Manifest。不改 Registration、Manifest 字节、Write Intent、Publication，也不改这张表。

未验证：两个客户端同时写同一身份；`AmbiguousOutputException` 的多行触发；进程或 BE 崩溃；Duplicate Key 与 Aggregate Key；Stream Load。这些没有安全复现，不能从本次 JDBC `INSERT` 推断。

