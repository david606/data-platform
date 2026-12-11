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
