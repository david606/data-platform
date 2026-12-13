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
- 每个候选 Dataset Version 在发布前必须验证其所有被契约声明为必需的唯一键。
- 验证必须覆盖逻辑对象完整数据范围，并绑定精确的 Dataset Version、Contract Identity/Digest、keyId 和验证规则版本。
- 验证至少检查：键字段存在、字段值符合类型、键字段无 NULL、组合键无重复。
- 验证结果不得跨 Dataset Version、Contract Digest 或 key 定义复用。
- 必需唯一性验证失败时，候选 Dataset Version 不得进入可发布状态；验证依赖不可用或结果不确定时也不得视为通过。
- 唯一性验证应作为 Dataset Publication Control 的发布门禁能力设计；在 ADR-0005 仍为 Proposed 且物理写入链路未验收的阶段，本 ADR 不声称该门禁已经实现。
- Reader 查询时不得临时扫描并推断唯一键，也不得在发现重复时静默选择其中一行。

### 3.4 NULL 与键字段类型

- V1 稳定分页键的所有组成字段必须在 FieldDefinition 中声明 `nullable=false)，发布验证仍必须检查实际数据不存在 NULL。
- V1 不支持 NULL 参与唯一键。不同数据库对 NULL 唯一性约束的实现差异，不得进入平台逻辑唯一性语义。
- 普通用户排序字段仍可 nullable；其 NULLS FIRST/LAST 行为必须由 Query Definition 显式定义或由本 ADR 后续批准的统一规则定义，不能从唯一键的 NULL 规则推导。
- V1 唯一键字段只允许具有明确、可跨 Reader 实现的比较语义的逻辑类型。建议初始支持 INTEGER、LONG、DECIMAL、BOOLEAN、DATE、TIMESTAMP；STRING 只有在明确指定并验证 comparisonProfile 后才可使用；JSON 不作为 V1 唯一键字段。
- DECIMAL 必须按逻辑数值比较，且遵守字段声明的 precision/scale；DATE/TIMESTAMP 必须明确时区和精度语义。具体边界、规范化和支持矩阵必须在实现设计中固化并测试。
- 不得把 Doris、MySQL 或 JVM 的默认 collation、隐式类型转换、时区或 NULL 排序行为直接当作平台契约。

### 3.5 Query Definition 稳定排序

- Query Definition 必须声明默认稳定排序策略。该策略引用当前精确 Dataset Read Contract 中一个有效的 `keyId`。
- 用户请求选择的排序模板仍按既有规则校验字段可排序；执行排序时，在用户排序字段之后追加唯一键的全部字段，作为 tie-breaker。
- 若用户排序字段已经包含唯一键的部分或全部字段，规划器必须避免重复追加，并保证最终排序字段序列仍能形成确定全序。
- 用户没有选择排序模板时，使用 Query Definition 声明的默认排序；不得使用 Reader 输入顺序、物理表自然顺序、分区顺序或 Map 遍历顺序作为默认排序。
- V1 tie-breaker 的方向固定为 ASC，按 unique key 的 fieldIds 声明顺序追加。若未来需要可配置方向，必须作为显式 Query Definition 语义版本化。
- 用户排序字段的方向来自已选 SortTemplate。NULL 排序规则和比较语义必须明确，不得交给各 Reader 默认值。
- Query Definition 引用的 keyId 必须存在于它绑定的精确 Dataset Read Contract 的对应 LogicalObjectDefinition 中；不能根据当前最新 Contract 自动补齐或替换。
- Query Definition 的默认排序和唯一键引用都属于不可变查询语义，必须进入 Query Definition canonical content 和 Query Digest。

### 3.6 比较语义与 Reader 一致性

- 唯一性判断与排序比较必须使用一致的逻辑比较语义。不得出现两个值在唯一性验证中被视为相同、在排序中却被视为不同，或相反的情况。
- Contract 必须引用明确的 comparisonProfile。该 profile 应有稳定标识和版本，不得只写“使用数据库默认排序”。
- Reader 必须声明支持所需的 comparisonProfile；无法实现时，Query Planner 或 Reader capability 校验必须拒绝执行，不得静默降级。
- 对 STRING，comparisonProfile 必须明确大小写、Unicode 规范化和排序规则；对 DECIMAL、DATE/TIMESTAMP、整数和布尔值，必须定义一致的规范化及比较行为。
- 本 ADR 不在未验证前指定 Doris 的具体 collation、JDBC 类型转换或执行计划行为。目标 Doris 版本和驱动上的实现证据留待隔离 POC。
- MockPhysicalReader 测试只能验证平台排序展开和比较器实现，不构成 Doris Reader 比较语义已通过验收的证据。

### 3.7 分页会话固定 Dataset Version

- 稳定 tie-breaker 只保证同一数据快照内的确定排序；它不能单独防止分页期间数据集版本变化造成 offset 位移。
- 一个分页会话的所有页面必须读取同一个不可变 Dataset Version 和同一 Contract Identity/Digest。
- 首次分页请求解析 Published Dataset Snapshot 后，后续页面必须携带或引用该快照身份；不得在每一页重新解析“当前最新 Published Pointer”并混入新版本。
- 如果现有分页 API 尚无快照会话标识，后续实现必须新增受服务端校验的 page token/cursor 或等价机制，绑定至少 query identity/version、Query Digest、Dataset Version、Contract Identity/Digest、排序语义和分页位置。
- page token/cursor 必须防篡改，且不得包含凭据、原始敏感查询参数或可直接访问存储的秘密信息。
- token 失效、快照不可用或绑定身份不匹配时必须明确失败，不得自动切换到新 Dataset Version。
- 本 ADR 不指定 token 的最终编码、签名算法、有效期或存储方式；这些属于 API 与安全实现设计，但必须保持上述绑定不变量。

### 3.8 Digest 与历史版本兼容

- uniqueKeys 的 keyId、fieldIds 顺序、scope、nullPolicy、comparisonProfile 和 enforcement 必须进入 Dataset Read Contract 的 canonical semantic content。
- 唯一键定义或比较语义变化必须改变 Contract Digest；不得通过修改已登记正文或沿用旧摘要掩盖语义变化。
- Query Definition 的默认排序、unique key 引用、排序 NULL 语义和相关比较配置必须进入 Query Definition canonical content 和 Query Digest。
- `QueryDefinitionContractValidator` 必须校验唯一键引用、键字段类型/可空性、排序能力和精确 Contract Identity。
- `QueryDefinitionCodec` 必须解码并验证新语义；缺失、未知或不匹配的排序字段不能通过 Jackson 默认值静默补齐。
- 当前 Contract 与 Query Definition Digest Calculator 使用 `RFC8785_JCS_SHA256_V1`。新增字段后是否升级 Digest Profile，必须在实现 ADR/兼容方案中明确；不能假设旧 canonical content 可直接按新语义重算。
- 历史 Contract 和 Query Definition 必须保留原始 Identity、Digest 和原始解释方式。建议通过显式 schema/profile 版本化及旧版解码路径兼容；历史定义不能被静默升级成具有稳定分页保证的新定义。
- 新语义应通过新的 Contract Version/Schema Version 和 Query Definition Version 发布。是否需要新的 Digest Profile，以及旧版本读取支持期限，留待实现前兼容性专项确认。

### 3.9 失败语义

以下情况必须失败关闭，不得回退到不稳定分页：

- Query Definition 引用不存在或不属于目标逻辑对象的 unique key；
- 唯一键字段 nullable、字段类型不支持或 comparisonProfile 不受 Reader 支持；
- Dataset Version 的唯一性验证未通过、未完成或验证证据与版本身份不匹配；
- Query Definition 没有有效默认稳定排序；
- 后续页面请求的快照绑定与首页面不一致或快照已不可用；
- Reader 无法执行契约要求的排序比较语义。

具体 API 错误码与 HTTP 状态由后续 API 兼容性设计确定；本 ADR 不擅自新增 HTTP 状态码。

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
- Dataset Publication Control 的唯一性验证门禁；
- 分页 API 的 page token/cursor 和快照固定机制。

实施必须分阶段，先完成纯契约与规划逻辑，再接入发布门禁，最后在隔离存储环境验证真实 Reader。不得把 Mock Reader 测试结果表述为 Doris 物理查询能力已验收。

本 ADR 不授权连接生产 Doris，不授权执行生产 DDL、写入、Stream Load、压测或清理。Doris POC Gate 0 仍保持 BLOCKED，须独立满足其准入证据和审批要求。

## 6. 验收条件

1. LogicalObjectDefinition 可声明单字段和复合 unique key，且 keyId 在对象内唯一。
2. 唯一键引用未知、重复或空 fieldId 时，Contract 构造/校验失败。
3. nullable 字段或 V1 不支持的逻辑类型不能成为稳定分页键。
4. 多个物理成员合并后的重复键可被发布前验证发现。
5. NULL 或重复键导致候选 Dataset Version 无法通过必需发布门禁。
6. 唯一性验证证据绑定 Dataset Version、Contract Digest、keyId 和规则版本。
7. Query Definition 引用无效 keyId 或不支持的 comparisonProfile 时校验失败。
8. 用户排序字段值相同时，唯一键 tie-breaker 产生确定顺序；tie-breaker 不重复添加。
9. 无用户排序时执行 Query Definition 默认排序，不依赖 Reader 输入顺序。
10. NULL、字符串、DECIMAL、DATE/TIMESTAMP 和数值比较在支持的 Reader 中有一致且可测试的语义。
11. 不支持所需 comparisonProfile 的 Reader 被拒绝执行。
12. Contract 唯一键语义变化导致 Contract Digest 变化。
13. Query Definition 默认排序或 unique key 引用变化导致 Query Digest 变化。
14. 历史 canonical content 按显式旧版兼容策略解码，不被静默重写。
15. 同一分页会话跨请求固定 Dataset Version、Contract Identity/Digest 和排序语义。
16. 新 Published Dataset Version 不会被自动混入既有分页会话。
17. Mock 测试与真实 Reader/存储验证证据分开记录，不能相互替代。

## 7. 待评审事项

以下事项在批准前必须得到明确结论：

1. 是否接受 V1 仅支持 `LOGICAL_OBJECT` 唯一性作用域。
2. 是否接受 V1 稳定键字段必须 `nullable=false` 且拒绝实际 NULL。
3. V1 comparisonProfile 的首批支持类型、STRING 比较语义、TIMESTAMP 时区/精度规则。
4. 是否接受默认排序必须存在，以及 tie-breaker 固定 ASC。
5. 分页 page token/cursor 的绑定字段、签名方式、有效期和快照保留策略。
6. Contract/Query Digest Profile 升级策略及历史 canonical content 的兼容期限。
7. 唯一性验证门禁在 Dataset Publication Control 中的接口、运行成本和失败处置。

## 8. 评审记录

- 当前状态：Proposed，尚未批准。
- 本 ADR 是基于仓库调查形成的提议，不代表运行时代码已实现上述语义。
- 批准人：待确认。
- 批准日期：待确认。
- 评审结论：待确认。
- 任何 Accepted 状态变更必须记录批准人、日期、评审证据和对应实现/验收范围。
