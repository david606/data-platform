# Doris Adapter 写入协议与发布边界调查

> 文档类型：V2 工程实施前调查记录  
> 状态：Investigation / Proposed，不是 ADR，不冻结 Doris 物理布局  
> 调查日期：2026-12-11  
> 适用仓库：`david606/data-platform`，分支 `architecture/data-write-publication-v1`

## 1. 调查目标与边界

本记录用于决定真实 Doris Writer/Verifier/Reader 开始实施前必须具备的接口和验证证据。只检查 V2 当前代码、已归档的生产只读证据和 Apache Doris 官方 4.x 文档。

本轮没有连接生产 Doris，没有执行 SQL、Stream Load、DDL 或任何写入操作。旧系统 `trade-flow` 的 Analytics 配置、表模型和 Stream Load 使用情况只作为生产环境证据，不视为 V2 已有能力或可直接复用的实现。

## 2. 当前 V2 代码事实

| 组件 | 当前事实 | 缺口 |
|---|---|---|
| Worker 输出边界 | 已有 `WorkerOutputWriter` Port；Runner 依赖接口，不直接依赖本地文件实现 | 尚无 Doris Writer |
| 当前 Writer | `LocalWorkerOutputWriter` 将模拟输出写入共享本地目录，生成 `localmanifest://` 和 `localobject://` 引用 | 不写 Doris，不生成真实 Doris 对象身份 |
| Manifest | 已记录 objectKind、physicalLocator、physicalObjectVersion、schemaDigest、contentDigest、rowCount、byteSize | 当前本地模拟 Schema 指纹不是 Doris Schema 证明 |
| 物理验证 | `PhysicalOutputVerifier` SPI + 本地文件实现 + required Rule `PHYSICAL_OUTPUT_INTEGRITY/1` 已接入 Validation 固定 Rule Set | 无 Doris Verifier |
| Publication | Validation → Preparation → Publish 与 Published Pointer CAS 控制面已通过真实 MySQL CI | MySQL 与 Doris 之间尚无真实物理对象写入/可见性证明 |
| Data Service | 已有 Published Dataset Snapshot 契约；Platform Management 以只读 REPEATABLE READ 快照解析 Pointer、Publication、Version、Manifest 和成员；Data Service 通过 HTTP 获取固定快照 | 尚无 Doris Reader/Query Adapter，不返回 Doris 业务行数据 |

**重要边界：** Data Service 只能消费已提交 Pointer 所解析出的 Dataset Version 和 Manifest 成员。它不能自行选择最新 Task、Attempt、Manifest 或 Doris 表，也不能直连 Platform Management 数据库。

## 3. 生产环境已知证据（不是 V2 能力）

归档证据 `docs/investigation/production-evidence/13-doris-production-data-inventory.md` 记录：

- 生产 Doris 产品版本指标为 `doris-4.0.7-rc02`，安装目录对应 Doris 4.0.7 二进制。
- 已观察到 FE/BE 进程、FE HTTP 端口 8030、BE HTTP 端口 8040，以及 Doris MySQL 协议端口 9030。
- 已观察到 `trade_warehouse` 中部分 DWD/DWS 表；抽查事实表使用 Unique Key + Merge-on-Write。
- 当时旧系统 Analytics 配置中出现 Stream Load 模式，但不能据此认定 V2 已接入，也不能推断当前 V2 的物理布局。
- 当前证据未完整确认所有 FE/BE、Broker/Storage 拓扑、目标账号权限、目标库表 DDL、Stream Load 历史记录配置或生产写入可用性。

生产证据只用于环境约束参考。V2 必须定义独立数据库/表、账号、对象版本策略和验证流程，不能把旧表当作 V2 输出目标。

## 4. Doris 官方 Stream Load 语义

以下为 Apache Doris 官方 4.x 文档的协议事实；目标生产版本为 4.0.7-rc02，实施前仍须在精确目标版本和实际部署拓扑上做兼容验证。

### 4.1 普通 Stream Load

- Stream Load 是同步 HTTP PUT，FE 可将请求重定向到负责本次导入的 BE。
- 请求包含 Label、格式、列映射、过滤比例等参数；官方文档指出需使用 `Expect: 100-continue`。
- 成功响应包含 Status、Label、TxnId、加载/过滤行数和阶段耗时。
- 成功的普通 Stream Load 完成提交和版本发布后，数据可查询；同 Label 的成功重试会被拒绝为重复，不再重复写入。
- `max_filter_ratio` 默认值为 0；V2 首期应显式设置为 0，并把过滤行数非零视为不满足完整输出契约，除非未来某个明确版本化 Contract 允许过滤。

### 4.2 Label 幂等边界

- Label 在 Doris 数据库范围内唯一，用于标识一次 Load/Transaction。
- 官方事务文档说明，默认 Label 清理受数量和时间限制：超过 2000 个时可能触发清理，默认保留时间为 3 天。
- 清理后相同 Label 可再次执行，原先的去重语义不再成立。
- 官方文档也说明，默认不记录 Stream Load 历史；若需通过 `SHOW STREAM LOAD` 查询，需要在 BE 配置中启用 `enable_stream_load_record`。

**工程结论：** Doris Label 只能作为 Doris 单次 Load 的重试去重机制，不能替代 V2 的持久化幂等账本、Task/Attempt fencing、Manifest 和 Publication 状态。V2 必须持久化 Label、TxnId、目标物理对象身份、请求摘要、响应摘要和最终确认状态；超过 Doris Label 保留窗口的迟到重试必须先查 V2 持久化事实并核对目标对象，不能盲目重新导入。

### 4.3 Stream Load 2PC

- 官方将 Stream Load 2PC 的主要用途描述为 Flink 到 Doris 的 EOS 协调。
- 2PC 首阶段返回预提交事务信息，后续通过 `_stream_load_2pc` 的 commit/abort 操作结束事务。
- 官方 4.x Stream Load 文档明确指出：在云/存算分离部署中，Stream Load 2PC 与 Merge-on-Write Unique Key 表的组合不受支持；本地共享存算部署与该限制不同。

**工程结论：** 不能仅因 V2 有 MySQL Publication Control 就默认使用 Doris 2PC。MySQL Pointer CAS 与 Doris 事务并不是一个跨库原子事务；将 Doris 2PC commit 和 MySQL Pointer commit 先后调用，不会自动产生跨系统原子性。是否使用 2PC 必须由真实执行模型、目标表模型和部署形态共同决定，并经过目标版本验证。

## 5. 建议的 V2 发布顺序（待 ADR/目标环境验证）

建议先采用版本隔离的物理写入，再切换 MySQL Pointer：

```text
Worker Attempt + Claim Generation
    ↓
Doris Writer 写入独立、不可被其他 Attempt 覆盖的物理目标
    ↓
Doris Load 完成并达到可查询状态（VISIBLE）
    ↓
Doris Verifier 核验目标身份、Schema、行数/字节数及可证明的内容证据
    ↓
Manifest Registration + required Validation
    ↓
Publication Preparation
    ↓
MySQL Published Pointer CAS（唯一逻辑可见性切换）
    ↓
Data Service 读取固定 Pointer Snapshot
    ↓
Doris Reader 只查询该 Snapshot 对应的物理成员
```

这个顺序的目的：

1. Doris 物理数据必须在 Pointer 切换前完整可读；不能先发布 Pointer 再等待 Doris 数据可见。
2. Pointer 切换前，Data Service 仍解析旧版本；新版本物理对象即使已在 Doris 中可查询，也不能绕过 Data Service 权限直接对普通消费者开放。
3. Pointer CAS 冲突或发布失败时，未被 Pointer 引用的 Doris 对象是候选/孤儿对象，进入受控保留与清理流程；不能通过修改旧对象覆盖已发布版本。
4. 不把 Doris Load 成功等同于 Dataset 已发布；只有 MySQL Publication 和 Pointer 原子提交后才对 Data Service 可见。

上述顺序是 V2 建议，不是已实现能力；还需确认 Doris 目标表布局能提供严格的版本隔离和可验证对象身份。

## 6. Writer / Verifier / Reader 实施前必须冻结的接口信息

### 6.1 Writer 输入

- Dataset ID、Dataset Version ID、Write Intent ID。
- Task ID、Attempt ID、Fencing Token、Claim Generation。
- 固定 Contract/Schema 版本及其摘要。
- 由受信任目标解析器生成的 Doris Catalog/Database/Table/Partition 目标；不能接受 Worker 或业务调用方自由指定正式表名。
- 序列化格式、列映射、压缩、分批策略、Load Label 和幂等请求摘要。
- 每个物理成员的版本隔离策略和保留/清理策略。

### 6.2 Writer 结果与 Manifest

至少需要持久化：

- Doris FE/目标集群身份、Catalog/Database/Table 身份，以及适用时的 Partition/Tablet 范围。
- Label、TxnId、Load Status、NumberTotalRows、NumberLoadedRows、NumberFilteredRows、LoadBytes。
- 目标对象的版本化身份；不能把本地文件 SHA-256 或 Doris 的 Label 直接当成物理对象版本。
- Schema Digest 的计算/获取来源。
- 内容完整性证明的定义。源文件字节 SHA-256 与 Doris 存储后的逻辑行内容摘要不是同一概念，必须明确转换与规范化规则。
- Doris 数据达到可查询状态的证据；仅收到 HTTP 连接成功或事务已提交，不足以证明所有查询路径均可读。
- Manifest 必须记录以上证据，并绑定 Task/Attempt/Fencing/Claim Generation。

### 6.3 Verifier

Verifier 必须按 Manifest 固定的目标对象验证，不得根据“最新表”“最新分区”或 Label 前缀猜目标。至少要核验：

- 目标 Catalog/Database/Table/Partition 的身份和存在性；
- 物理对象版本/隔离范围与 Manifest 一致；
- Schema 与 Contract 版本、列类型和必要约束；
- Load 事务最终状态及过滤行数；
- 可证明的行数、字节数和内容摘要；
- 读取超时、FE/BE 不可用、权限问题、事务状态不确定时返回 INDETERMINATE；
- 确定性缺失或证据不一致返回 NOT_FOUND/MISMATCH；
- 不访问 Publication Control 数据库，不改变 Intent/Publication 状态。

### 6.4 Reader

Reader 只能接受 Data Service 获取的 `PublishedDatasetSnapshot`：

- 查询必须固定 `datasetVersionId + pointerRevision + manifestId/digest`。
- 只使用 Snapshot 中的物理成员和已登记 Schema/Contract 版本。
- 查询执行期间不得重新解析 Pointer。
- SQL 标识符只能来自经过验证的 Manifest/Contract 映射，参数值使用绑定参数；不接受客户端传入任意表名或 SQL。
- 任一成员缺失或版本不匹配时，整次读取失败关闭，不能静默回退到旧表或最新分区。

### 6.5 查询计划与 SQL 编译边界（Reader 实施约束）

Reader 不应直接暴露“传入 SQL 后执行”的通用接口。首期应由 Data Service 接收受控的逻辑查询请求，再由服务端根据已固定的 Published Snapshot、Dataset Contract/Schema 和已登记的查询定义生成物理查询计划。

必须满足以下约束：

1. **请求不携带物理身份。** 业务请求只能引用 Dataset ID、受治理的逻辑对象/字段标识和允许的查询参数；不得携带 Doris Catalog、Database、Table、Partition、Tablet、物理 Locator、Dataset Version、Manifest ID 或 Pointer Revision 来选择数据。
2. **Snapshot 只解析一次。** 每次查询开始时由 Data Service 获取一次 Published Dataset Snapshot，并将其作为不可变执行上下文传给 Reader。查询执行、分页和 JOIN 的所有扫描必须使用同一 Snapshot；不得在执行中途重新解析 Pointer。
3. **逻辑标识由服务端解析。** 逻辑对象与字段必须通过明确版本的 Dataset Contract/Schema 映射到 Manifest 成员及物理列。物理标识符只能来自已验证的服务端映射，不能通过字符串拼接接受调用方输入。
4. **查询结构受限。** 首期 Reader 只接受显式定义的结构化查询模型；投影、过滤、排序、分页、JOIN 等能力必须逐项定义允许的操作符、字段类型、参数类型、复杂度上限和空值语义。尚未定义的操作符一律拒绝，不得退化为原生 SQL。
5. **绑定参数。** 所有数据值使用驱动绑定参数；只有经过 Contract/Schema 映射验证的标识符可以进入 SQL 结构。禁止把用户参数拼接进 SQL 文本。
6. **完整快照约束。** 当前 Proposed 的首期语义是 FULL_LOGICAL_SNAPSHOT。一次查询的所有 Manifest 成员必须属于同一个 Snapshot；不得从旧 Dataset Version 补齐缺失成员，也不得把多个版本的成员拼成一个逻辑结果。
7. **失败关闭。** Snapshot 缺失、成员重复/缺失、逻辑对象无法唯一映射、Schema/Contract 版本不支持、物理定位符不受支持、查询计划含未授权字段或操作符时，整次查询失败；不得回退到最新表、旧版本、默认表或调用方提供的 SQL。
8. **分页与续查固定身份。** 若提供跨请求分页/游标，游标必须绑定 datasetId、datasetVersionId、pointerRevision、manifestId/digest、查询定义版本和规范化参数摘要；游标过期或绑定不一致时拒绝续查，不能静默切换到新 Pointer。
9. **查询权限与资源边界。** Data Service 在计划编译前完成 Dataset/字段/行级授权和查询复杂度检查；Adapter 使用专用只读身份，并设置查询超时、扫描/返回行数上限及并发配额。物理对象的可见性不能代替业务授权。
10. **执行证据可追踪。** 审计记录至少关联请求 ID、调用主体、Dataset ID、固定 Snapshot 身份、查询定义/Contract 版本、规范化计划摘要、执行耗时和结果状态；不得记录明文敏感参数。

当前 `PublishedDatasetSnapshot` 只提供已发布版本、Manifest 和成员的固定身份，不包含足以安全编译任意业务查询的完整字段 Schema、逻辑查询定义或授权策略。因此，**不能仅凭现有 Snapshot 契约就实现通用 SQL Reader**。在实现 Reader 前，必须先确认 Dataset Contract/Schema 的权威来源、查询定义注册/版本机制和授权检查入口；若这些尚不存在，先补齐对应契约与测试，再实现 Doris 方言编译器。

建议的内部处理顺序：

```text
Business Query Request
    ↓
Authentication + Dataset/Field Authorization
    ↓
Resolve PublishedDatasetSnapshot exactly once
    ↓
Load fixed Dataset Contract/Schema + Query Definition
    ↓
Validate typed logical query
    ↓
Compile immutable physical query plan
    ↓
Doris Reader executes with bound values
    ↓
Map rows using fixed schema + emit audit
```

该流程是 Reader 实施约束，不代表当前代码已实现授权、查询定义注册、SQL 编译、分页游标或 Doris 查询。

## 7. 当前阻塞项与下一批验收

开始真实 Doris Writer 之前，必须取得并验证：

1. 目标 Doris 的完整 FE/BE 列表、部署形态（共享存算或存算分离）、精确版本/构建号和网络可达性。
2. V2 专用 Doris Database 与专用最小权限账号；不使用旧系统的 `doris_rw` 账号。
3. 首期 Dataset 物理版本隔离方案：每版本独立表，或共享表中的强制版本列/过滤策略。需要用并发发布和长查询测试证明不串版本。
4. 真实目标 Schema、数据类型、分区/分桶、Key Model、Bucket 数、动态分区和副本策略。
5. 单个 Worker Attempt 如何生成一个或多个 Doris 物理成员，以及跨成员部分成功后的恢复/清理规则。
6. Stream Load Label 清理窗口内外的重试行为和 V2 持久化幂等账本。
7. 目标 Doris 版本下的 Stream Load、查询可见性、失败/超时、FE/BE 重启、Label 冲突、部分成员失败和对象清理集成测试。

在这些输入确认前，不实现面向生产的 Doris Writer，不连接生产集群，不执行生产 DDL 或写入。

## 8. 官方参考

- Apache Doris 4.x Stream Load：<https://doris.apache.org/docs/4.x/key-features/stream-load/>
- Apache Doris 4.x Transactions（Label 保留、事务隔离、Stream Load 2PC）：<https://doris.apache.org/docs/4.x/data-operate/transaction/>
- 生产环境只读证据：`docs/investigation/production-evidence/13-doris-production-data-inventory.md`
- V2 Publication 契约：`docs/architecture/06-dataset-publication-control-contract.md`

### 6.6 Dataset Read Contract V1（提议，待权威来源确认）

当前代码只有 Published Snapshot 中的 `contractVersion`、`schemaVersion` 和 Manifest Member 的 `logicalObjectId/schemaDigest`。它们能够标识已发布输出所声明的版本与成员摘要，但不能反推出字段清单、字段类型、逻辑主键、可过滤/排序能力或物理列映射。因此不得把 `schemaDigest` 当成可查询 Schema，也不得从 Doris 元数据动态猜测业务字段。

首期 Read Contract 建议作为独立于 Published Snapshot 的、不可变且可按版本寻址的契约。它不是新的发布状态，也不改变现有 Manifest V1。每个可读 Dataset 必须能以 Snapshot 中固定的 `contractVersion + schemaVersion` 唯一解析到一份契约；解析不到、出现多份或摘要不匹配时拒绝查询。

建议契约最小结构：

| 部分 | 必需内容 | 约束 |
|---|---|---|
| Contract Identity | datasetId、contractVersion、schemaVersion、contractDigest、状态 | 已发布版本引用的契约不可原地修改；修订必须产生新版本和新摘要 |
| Logical Object | logicalObjectId、对象类型、逻辑对象版本 | 必须与 Manifest Member.logicalObjectId 精确匹配；一个逻辑对象不能模糊映射到多个成员 |
| Field Definition | fieldId、逻辑名称、类型、nullable、精度/长度、语义标签 | fieldId 是稳定标识；名称仅用于展示/请求解析，不作为物理列身份 |
| Physical Mapping | logicalObjectId、schemaDigest、物理列映射版本及列标识 | 必须与选中的 Manifest Member.schemaDigest 相符；标识符仅由受信任服务端映射产生 |
| Query Capability | 可投影、可过滤、可排序的字段及允许操作符 | 默认拒绝；只有显式列入能力集的字段/操作符才可使用 |
| Compatibility | 兼容级别、转换器标识/版本（如有） | 首期不做隐式转换；未明确声明兼容的版本不允许读取 |

**权威来源选择尚未批准。** 实施前需要在 Dataset Contract Registry 与现有 Contract 管理能力之间确定唯一权威存储/解析服务。不能把 Data Service 本地 YAML、Doris `information_schema`、Manifest 的摘要字段或调用方请求作为权威来源。无论最终采用何种存储，解析结果必须按 Dataset ID、Contract Version、Schema Version 返回不可变定义和 Digest，并支持按精确版本读取；禁止 latest/fallback 解析。

### 6.7 Query Definition 与查询能力边界

Read Contract 描述“数据是什么、有哪些字段以及允许哪些基本操作”；Query Definition 描述“业务可调用哪些受治理查询”。两者不能混为一谈。

首期建议 Query Definition 独立版本化，至少包含 queryId、queryVersion、datasetId、依赖的 contractVersion/schemaVersion、允许的逻辑对象、输出字段、参数定义、过滤表达式模板、排序规则和分页策略。查询定义发布后不可变；执行时必须按精确 queryVersion 解析，不得自动升级到最新版本。未经登记的自由组合查询首期不开放。

结构化请求只携带 queryId/queryVersion 和有类型的参数值，不接收 SQL、表名、列名、物理 Locator、Dataset Version 或 Pointer Revision。逻辑投影/过滤/排序能力由 Query Definition 与 Read Contract 的交集决定，不能由客户端扩大。

首期能力建议：
- 投影：仅允许 Query Definition 声明的输出字段。
- 过滤：仅允许字段能力集中声明的比较/集合/范围操作符；类型检查和 NULL 语义必须明确。
- 排序：仅允许声明的排序字段，并为稳定分页追加契约定义的唯一稳定排序键；无法证明稳定顺序时不开放游标分页。
- 分页：限制最大 page size；跨请求游标绑定 Dataset ID、Snapshot 身份、queryId/queryVersion、Contract/Schema 版本和规范化参数摘要。
- JOIN、聚合、子查询、CTE、窗口函数：首期默认不开放。后续按明确查询模型、授权传播和资源成本规则逐项启用，不以任意 SQL 作为扩展方式。

### 6.8 授权边界与执行上下文

当前 Data Service 尚未形成可供 Read API 使用的 Dataset/Field/Row Policy 授权入口。不得用“内部接口”或 Doris 只读账号代替业务授权，也不得临时把所有请求视为可信。

建议在查询计划生成前调用独立 Authorization Port，输入调用主体的可信身份上下文、Dataset ID、queryId/queryVersion、请求字段和过滤范围，输出明确的 ALLOW/DENY 决策及可审计的策略版本。调用主体身份必须来自已认证的服务端安全上下文，不接受请求体自报 userId/role。授权服务不可用、策略版本无法固定或决策不确定时失败关闭。

行级策略若未来参与查询，必须由可信服务端转成结构化谓词并绑定参数；不得允许调用方覆盖或删除。字段级拒绝应在物理计划生成前发生，不能仅在返回结果时隐藏字段。审计只记录主体标识、策略版本、固定 Snapshot、查询定义版本、计划摘要和结果状态，不记录明文敏感参数。

### 6.9 逻辑查询计划的不可变绑定

通过解析与授权后，Data Service 才能生成内部不可变计划。计划至少绑定：
- datasetId、datasetVersionId、pointerRevision、publicationId；
- manifestId、manifestDigest、完整成员身份；
- contractVersion、schemaVersion、contractDigest；
- queryId、queryVersion；
- 已解析逻辑字段到物理成员/列的映射；
- 已授权的结构化谓词及类型化参数；
- 排序/分页定义、资源限制和计划摘要。

计划不接受调用方直接构造；Reader Adapter 只消费该计划和受控参数，不再访问 Pointer、Contract Registry 或授权服务，也不自行推断物理身份。执行前再次检查计划中的 Snapshot/Manifest 成员绑定完整性；任一绑定缺失或摘要不一致即拒绝执行。

### 6.10 首期实施顺序与验收

1. **先确定权威来源**：盘点现有 Contract/Schema 管理代码和数据模型；如确实不存在，再提出最小 Registry 设计，不先建平行注册中心。
2. **定义只读契约解析 Port**：精确版本输入、不可变定义输出、Digest 校验；不实现 Doris 连接。
3. **定义 Query Definition 契约**：精确版本解析、参数类型检查、能力集交集验证。
4. **定义 Authorization Port**：先建立明确的 ALLOW/DENY/INDETERMINATE 语义；未接入可信身份/策略服务前，业务查询 API 保持关闭。
5. **定义 Immutable Logical Query Plan**：所有 Snapshot、Manifest、Contract、Query Definition、授权决策版本固定在同一计划。
6. **纯单元/契约测试**：覆盖版本缺失/歧义、Digest 不匹配、未知字段、未允许操作符、类型不匹配、越权字段、策略服务不可用、计划篡改、Snapshot 切换和游标跨版本复用。
7. **之后再实现 SQL 方言编译器**：编译器只接受已验证计划，所有值参数化；真实 Doris 集成测试继续受 Gate 0 控制。

验收必须证明：同一请求在固定 Snapshot/Contract/Query Definition/授权版本下生成确定性计划；任何缺失或不确定依赖均拒绝；请求无法指定物理身份或绕过版本谓词。以上均为 Proposed 设计输入，不代表现有代码已具备这些能力。

### 6.11 工程现状核验结果（2026-12-11，只读调查）

本节基于分支 `architecture/data-write-publication-v1` 的当前 HEAD 进行仓库代码、模块依赖、配置和目录结构核验。调查未修改应用代码、数据库或 Doris 环境。

#### 6.11.1 能力矩阵

| 核验项 | 工程现状 | 结论 |
|---|---|---|
| 事件 Contract / Schema | `platform-contracts` 有 `EventPayloadSchemaRegistry`，从 classpath 的 `schemas/events/{eventType}/v{schemaVersion}.schema.json` 按精确事件类型和版本加载 JSON Schema；当前资源是 Task Execution 事件 | **已存在，但不可复用为 Dataset Read Contract Registry**。它解决事件 Payload 校验，不承载 Dataset、Logical Object、字段语义和物理列映射 |
| Published Dataset Snapshot | `PublishedDatasetSnapshot` 包含 `contractVersion`、`schemaVersion`、Manifest Member 的 `logicalObjectId` 与 `schemaDigest`；Publication Resolver 在只读 REPEATABLE READ 事务中解析 Pointer/Publication/Version/Manifest | **已存在**。它固定已发布物理输出身份，但不包含字段定义、列映射或查询能力 |
| Dataset Contract Registry / Schema Definition | 在当前仓库模块、资源和服务目录中未发现 Dataset Contract 的持久化模型、精确版本解析服务或字段 Schema Registry | **缺失**。不能从 Snapshot 的版本字符串或 Digest 反推出完整 Schema |
| Query Definition Registry | 未发现 queryId/queryVersion、参数定义、输出字段和查询模板的权威模型或解析服务 | **缺失**。不能开放自由组合查询或通用 SQL |
| Identity / IAM | `services/identity` 目前只有 Spring Boot 启动类、基础配置和测试骨架；模块依赖没有 Spring Security/OAuth2 资源服务器等认证授权组件，也未发现用户、角色、策略或会话模型 | **仅有服务骨架**，不代表身份认证或授权已实现 |
| Gateway | `services/gateway` 目前只有启动类、基础配置和测试骨架；未发现路由、安全过滤器或认证上下文建立配置 | **仅有服务骨架**，不能作为已接通的认证入口 |
| Data Service 认证与授权 | Data Service 当前依赖 Web MVC/Actuator，没有安全依赖或可见的 Security Filter Chain；Read Resolution Controller 是普通内部 Controller，未见授权注解或主体解析 | **缺失**。当前内部路径不能据此视为已认证或已授权 |
| 服务间身份传播 | Data Service 的 Platform Management 客户端使用普通 `RestClient` 调用内部只读接口；当前配置未见服务凭证、令牌传播或 mTLS 身份绑定 | **缺失/未证实**。网络内部可达不等于调用方身份可信 |
| Doris Reader / Query Adapter | 当前只有 Published Snapshot 解析，没有真实 Doris Reader、结构化查询编译器或授权后的查询计划 | **缺失**，且仍受 Doris POC Gate 0 阻塞 |

#### 6.11.2 关键边界判断

1. `EventPayloadSchemaRegistry` 是当前唯一明确存在的 Schema Registry 类，但它按事件类型和事件 Schema Version 读取静态资源。把它扩展成 Dataset Registry 会混淆事件契约与数据集语义契约，不建议复用其职责或资源目录。
2. `PublishedDatasetSnapshot.contractVersion/schemaVersion` 是已发布版本对契约版本的引用；`Member.schemaDigest` 是物理成员 Schema 摘要。它们都不是可供查询编译器使用的字段定义文档。
3. Publication Control 已有权威的发布快照解析，但没有证据表明它拥有 Dataset Contract 的定义生命周期。不能把 Publication 数据表当成 Contract Registry。
4. Identity 与 Gateway 当前只是启动骨架；Data Service 也没有可见的认证授权链。不得接受请求体自报 userId、role 或 tenant 来替代可信主体。
5. 当前 `/internal/datasets/{datasetId}/read-resolution` 只返回快照元数据，不返回业务数据。它不应被误判为已经安全开放的业务 Read API。

#### 6.11.3 最小后续实施建议

由于本轮没有发现可作为 Dataset Read Contract 权威来源的现有能力，下一步不应直接实现 Doris Reader，也不应把事件 Schema Registry 改造成多用途注册中心。建议按以下顺序推进：

1. **先冻结权威边界决策**：确定 Dataset Contract 的定义/审核/发布责任归属，以及 Contract Definition 与已发布 Dataset Version 的绑定规则。可由 Platform Management 管理发布引用，但不应默认把 Publication Control 表兼作定义仓库。
2. **先做纯契约层**：在 `platform-contracts` 定义不可变 Dataset Read Contract、Logical Object、Field Definition、Physical Mapping、Query Capability 的类型约束和 Digest 规范；不引入数据库、Doris 依赖或 Spring 组件。
3. **再实现最小 Registry Port 与解析适配器**：精确输入 Dataset ID + Contract Version + Schema Version，输出唯一不可变定义；缺失、歧义、状态不允许或 Digest 不匹配均失败关闭。持久化实现应在权威边界决策后单独确定。
4. **Query Definition 暂缓落地**：先完成 Contract 语义和测试，再定义独立的 Query Definition 契约，避免把数据 Schema 与业务查询模板耦合。
5. **Authorization Port 可先定义接口语义，但业务查询继续关闭**：认证主体必须由后续真实 Identity/Gateway 安全链提供；在可信身份和策略来源接通前，不得以默认 ALLOW 或内部网络身份放行。
6. **Doris Reader 继续后置**：只有 Contract、Query Definition、授权和不可变查询计划具备可验证测试后，才进入 SQL 编译器；真实 Doris 集成仍须先解除 Gate 0。

本轮结论是：**事件契约基础设施可复用其“精确版本、不可变资源、失败关闭”的设计原则，但不能复用其业务模型；Dataset Read Contract Registry、Query Definition Registry、可信认证授权链均尚未在当前工程中落地。** 本节为仓库静态调查结论，不代表运行态安全测试或生产环境验证。

### 6.12 Dataset Read Contract 权威归属与版本绑定决策（2026-12-11）

本节将现有应用架构中 Metadata 的目录元数据所有权细化到 Dataset Read Contract，并明确它与 Dataset Publication Control、Data Service 的职责分界。该边界与 `docs/architecture/02-application-architecture.md` 已定义的 Metadata / Publication / Data Service 分工一致；不新增逻辑服务或部署单元。

#### 6.12.1 唯一权威归属

| 能力 | 唯一权威方 | 职责 | 明确不负责 |
|---|---|---|---|
| Dataset Read Contract Registry | U03 Platform Management 内的 Metadata 模块 | Contract 身份、不可变版本、生命周期、Logical Object、Field Definition、Physical Mapping、字段级基础 Query Capability；精确版本解析 | Published Pointer、Dataset Version 发布状态、查询执行、用户访问授权 |
| Dataset Publication Control | U03 Platform Management 内独立模块 | Write Intent、Validation、Publication、Dataset Version、Published Pointer；固定某次发布所引用的 Contract 身份 | 创建/编辑 Contract 定义、维护字段目录、查询模板 |
| Query Definition | Data Service | 受治理查询 ID/版本、参数、输出字段、过滤/排序/分页模板与资源限制 | 重新定义字段语义、物理列映射或修改 Contract |
| Event Payload Schema Registry | `platform-contracts` 事件契约基础设施 | 按 eventType + schemaVersion 精确加载和校验事件 Payload | Dataset Schema、字段语义、Doris 物理映射 |

Metadata 首期与 Platform Management 共部署，但必须保持独立模块、Repository、迁移责任和公开接口；不得因共部署让 Publication Control 直接读写 Metadata 表。若未来拆分 Metadata 服务，调用契约不变。

#### 6.12.2 Contract 身份与不可变版本

Dataset Read Contract 使用以下精确身份：

- `datasetId`：平台 Dataset 稳定身份。
- `contractId`：该 Dataset 的 Contract 稳定身份；同一 Dataset 不允许出现多个未声明关系的并行权威 Contract。
- `contractVersion`：不可变 Contract 定义版本。
- `schemaVersion`：该 Contract 版本引用的逻辑/物理 Schema 版本。
- `contractDigest`：Contract 语义正文的 SHA-256 摘要。

精确解析键为 `datasetId + contractId + contractVersion + schemaVersion`。Registry 不提供 latest/fallback 作为执行解析方式；缺失、歧义、状态不允许或摘要不一致必须失败关闭。

Contract 正文至少包含 Logical Object、Field Definition、Physical Mapping、基础 Query Capability 和兼容性声明。字段以稳定 `fieldId` 标识；显示名称不作为物理列身份。每个 Logical Object 必须与 Manifest Member.logicalObjectId 唯一匹配；其物理映射声明的 `schemaDigest` 必须与该成员的 `schemaDigest` 精确相等。首期不做隐式字段重命名、类型转换或兼容推断。

Contract 内容一经发布不可原地修改。修订必须产生新 `contractVersion` 和新 Digest。建议生命周期为 DRAFT、PUBLISHED、DEPRECATED、RETIRED：只有 PUBLISHED 版本可供新执行上下文绑定；DEPRECATED/RETIRED 禁止新绑定，但已被任务或已发布 Dataset Version 引用的历史版本必须继续支持精确只读解析，直至相关数据保留期限和引用关系允许回收。不得因状态变化删除已发布版本定义。

#### 6.12.3 Digest 规范

`contractDigest` 必须覆盖影响语义解释和查询计划的全部 Contract 正文，包括身份版本、Logical Object、字段类型/可空性/精度、物理列映射、成员 Schema Digest、Query Capability 与兼容性声明；排除创建时间、更新时间、操作者、审批记录等非语义审计元数据。

建议以 RFC 8785 JSON Canonicalization Scheme 对 Contract 语义文档规范化，按 UTF-8 编码后计算 SHA-256。实现前必须建立跨实现黄金测试向量，覆盖属性顺序、Unicode、数字表示、空值/缺省、数组顺序和非法输入。若最终采用其他规范化方式，必须先版本化 Digest Profile，不得静默改变既有摘要算法。

#### 6.12.4 发布绑定与现有模型差距

Contract 正文只由 Metadata 保存；Publication Control 在 Write Intent 创建时核验任务固定的精确 Contract 身份，并将不可变绑定写入自己的权威记录。Dataset Version 必须复制并固定同一组身份，确保后续查询不依赖“当前生效版本”。

绑定至少包括：

`contractId + contractVersion + schemaVersion + contractDigest`

现有模型已在 `dataset_write_intent` 保存 `contract_id`、`contract_version`、`output_schema_version`，Dataset Version 保存 `contract_version` 和 `schema_version`；但当前缺少持久化的 `contract_digest`，Dataset Version 也没有显式保存 `contract_id`。当前 `PublishedDatasetSnapshot` 仅返回 `contractVersion`、`schemaVersion`，没有返回 `contractId`、`contractDigest`。

因此，后续数据库演进应通过**新增 Flyway migration**补齐 Write Intent/Dataset Version 的完整绑定，并让 Published Snapshot 返回完整身份。不得修改既有 V1 migration。新增列、索引和外键需在具体实现批次另行设计，不能在本轮文档决策中假设已落库。

Worker 的不可变 Execution Context 必须固定同一 Contract 身份；Publication Control 登记 Manifest 时验证 Intent、Accepted Result 与执行上下文的 Contract 身份一致。Manifest V1 不因本决策被追溯修改；Manifest Member 的 `schemaDigest` 继续作为物理成员 Schema 证据，不替代 `contractDigest`。

#### 6.12.5 读取路径与一致性

1. Data Service 从 Publication Control 取得一次 Published Snapshot，固定 Dataset Version、Pointer Revision、Manifest 与完整 Contract 身份。
2. Data Service 通过 Metadata 的公开只读接口，按精确身份读取不可变 Contract Definition。
3. Data Service 校验返回的身份和 `contractDigest`，并将 Contract 内容与 Snapshot 中 Manifest Members 逐一匹配；任何成员缺失、重复、逻辑对象不匹配或 `schemaDigest` 不匹配均拒绝查询。
4. Query Definition 由 Data Service 自己按精确 queryId/queryVersion 解析，并验证其引用的 Contract/Schema 版本与 Snapshot 一致。
5. 完成可信身份授权后才生成 Immutable Logical Query Plan；Reader 不再自行解析 Contract 或 Published Pointer。

Contract 发布后不可变，因此 Metadata 的精确读取可在 Publication Snapshot 事务之外完成，不需要跨服务分布式事务。Data Service 缓存只能以完整精确身份和 Digest 为键，不得以 datasetId 或 latest 作为缓存键；缓存命中仍需确保摘要与 Snapshot 匹配。

#### 6.12.6 本决策不代表已实现

当前仓库尚无 Metadata Contract Registry、Query Definition Registry、完整 Contract Digest 持久化或可信授权链。本节冻结的是建议的职责边界和数据绑定要求，不表示相应代码、API、数据库迁移或运行态能力已完成。后续实现顺序：

1. 在 `platform-contracts` 实现纯 Java 不可变 Contract 模型及 Digest 规范/黄金测试。
2. 定义 Metadata 的精确版本只读解析 Port 和唯一写入生命周期命令。
3. 为 Publication Control 设计新的增量 migration，补齐 Contract Digest 与 Dataset Version Contract ID 绑定。
4. 扩展 Published Snapshot 契约并增加跨模块契约测试。
5. 再实现 Query Definition 与 Authorization Port；可信身份/授权链未就绪前，业务查询 API 保持关闭。
6. 最后才实现 Doris SQL 编译与 Reader；Doris POC Gate 0 仍是独立前置条件。

