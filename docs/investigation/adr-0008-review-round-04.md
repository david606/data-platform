# ADR-0008 第 4 轮核心语义可执行性审查

- **审查基线**：`225656cd789003169485d7c1a650d7401c634cb3`
- **日期**：2026-12-13
- **目标 ADR**：[ADR-0008：Dataset Read Contract 唯一键与稳定分页排序语义](../decisions/ADR-0008-dataset-unique-key-and-stable-pagination-ordering.md)
- **状态**：第 4 轮核心语义审查报告；ADR-0008 仍为 Proposed
- **范围**：唯一键声明、逻辑值比较、排序全序、分页语义、验证证据可审计性
- **限制**：只读检查远程仓库并更新设计文档；未修改运行时代码或测试，未运行 Build/Test，未连接 Doris。

## 1. 总结

第 3 轮澄清了跨 ADR 和当前实现边界。本轮进一步检查规则能否直接转化为确定性实现与一致性测试。

结论：ADR-0008 的方向可行，但仍有五类语义必须在进入实现前明确。本轮已将其中可直接形成平台契约的规则补入 ADR-0008；涉及 Doris 实际类型映射、性能和资源配额的事项仍保留为隔离 POC/实现设计，不作未经验证的承诺。

## 2. 真实代码基线

### 2.1 契约模型尚无唯一键和排序语义字段

- `LogicalObjectDefinition` 当前只有 logicalObjectId、fields、physicalMapping，没有 uniqueKeys。
- `FieldDefinition` 当前具有 logicalType、nullable、DECIMAL precision/scale；没有比较规则或 timestamp 精度字段。
- `QueryDefinition.SortTemplate` 当前只有 templateId、fieldId、direction，没有 nullOrder。
- `QueryDefinition` 当前没有默认稳定排序或 uniqueKey 引用。
- `QueryDefinitionContractValidator` 当前检查字段存在和 sortable capability，不检查 unique key、比较 profile 或 NULL 顺序。

### 2.2 Planner 没有生成 ADR-0008 的最终排序序列

- `QueryPlanner.plan` 当前仅把请求选择的 SortTemplate 转为 SortBinding。
- `SortBinding` 当前只有 templateId、fieldId、physicalColumn、direction。
- Planner 没有追加 unique key tie-breaker，也没有默认排序、nullOrder 或 comparisonProfile 绑定。
- 因此当前 LogicalQueryPlan 不能证明排序形成全序；这与 Proposed ADR 的目标缺口一致，不能把当前计划描述为已具备稳定分页能力。

### 2.3 Mock Reader 的当前比较实现不符合未来契约

- 当前 `MockPhysicalReader.compareNullable` 固定将 NULL 排在非 NULL 前面。
- Comparator 随后对整个比较结果应用 ASC/DESC 反向，因此 DESC 会同时反转 NULL 顺序。NULL 顺序并未独立于方向。
- 当前数值比较使用 `new BigDecimal(number.toString())`。这不是足够明确的逻辑类型边界：浮点值可能已在进入比较器前丢失十进制精度，且 INTEGER/LONG/DECIMAL 的类型合法性、范围和字段 precision/scale 未在比较器处核验。
- 当前时间比较接受 LocalDateTime、Instant、OffsetDateTime 并调用各自的 Comparable。LocalDateTime 不包含时区/offset，无法单独表达 ADR 要求的 UTC instant；OffsetDateTime.compareTo 还会在 instant 相同时继续比较本地日期时间表示，不能作为“同一 instant 必须比较为 0”的平台等价关系。
- 现有测试主要覆盖普通 ASC/DESC、过滤分页和错误输入；未覆盖 NULLS FIRST/LAST 在 ASC/DESC 下独立保持、同一 instant 不同 offset、无 offset 时间拒绝、浮点输入拒绝、DECIMAL scale 等价、整数越界和字段精度边界。

## 3. 必须明确的语义

### 3.1 比较输入必须先按逻辑类型解码

比较器不能接收任意 Java Number/Comparable 后直接比较。实现必须先根据精确 Contract 的 FieldDefinition 将 Reader 值解码为该逻辑类型的规范值；类型不匹配、溢出、精度丢失、无法无歧义解释时拒绝执行，不得做有损强制转换。

- INTEGER/LONG：只接受精确整数值；拒绝小数、溢出和浮点中间表示。
- DECIMAL：使用精确十进制表示；满足字段 precision/scale 约束，不得舍入修复非法值；比较按数值等价，尾随零不改变相等关系，正负零视为相等。
- BOOLEAN：只接受布尔值。
- DATE：只接受无时区的日历日期值。
- TIMESTAMP：必须是带明确 offset/zone 或已规范化的 UTC instant；无时区 LocalDateTime 不得猜测时区。先规范化到 UTC instant，再按字段声明精度精确比较；超出精度拒绝，不得截断或舍入。
- Reader 对同一逻辑字段必须使用一致的规范值解码路径；禁止一条路径按字符串、一条路径按浮点或本地时区解释。

### 3.2 复合键比较和唯一性编码

- 复合键比较采用按 key.fieldIds 声明顺序逐字段的字典序比较；第一个非零字段比较结果决定元组顺序，全部字段比较为零才表示键相等。
- 唯一性验证的键元组编码必须无歧义，至少包含逻辑类型标识、字段边界和规范化值；不得通过简单字符串拼接形成键，也不得让 `[1, 23]` 与 `[12, 3]` 产生相同编码。
- 唯一性验证与 Reader 排序必须调用同一逻辑比较/规范化规范。键元组编码用于检测/摘要，不得另行定义与比较器不同的等价关系。

### 3.3 普通排序字段的比较语义与 NULL

- comparisonProfile 当前只出现在 unique key 概念中，但用户排序字段可以是非键字段。ADR 必须明确所有排序项都按精确 Contract 的 FieldDefinition.logicalType 使用平台定义的逻辑比较语义，而不是仅为 tie-breaker 键字段定义比较规则。
- 每个普通排序项必须有显式 nullOrder；NULL 顺序必须在 ASC/DESC 方向应用前决定，方向只反转两个非 NULL 值的比较结果。
- 键字段因 nullable=false 不允许出现 NULL；若实际读取到 NULL，不能由 Reader 排序器继续排序，应视为数据/验证完整性失败。
- 用户排序字段的类型不受唯一键首批类型集合自动限制，但 Reader 必须明确声明支持该字段逻辑类型的比较语义；不支持即拒绝执行。
- 复合键的每个字段均按逻辑类型规范值比较；不能只对最终拼接后的字符串排序。

### 3.4 默认排序和全序

- 无用户排序时，默认排序必须由 Query Definition 显式引用的有效 uniqueKey 展开为完整 fieldIds 序列 ASC。
- 用户排序重复 fieldId 应在 Definition/Request 校验阶段拒绝，不能等 Reader 执行时才处理。
- 用户排序中出现部分键字段时保留其方向，缺失键字段按声明顺序追加 ASC；最终序列必须完整包含全部键字段。
- 全序的证明依赖：精确 Contract Identity、有效 uniqueKey、匹配候选 Dataset Version 的 PASSED 唯一性证据、所有排序项的确定比较器和显式 NULL 规则。缺少任一项都不能宣称稳定排序。

### 3.5 唯一性证据范围

- 证据至少需要可验证的成员集合摘要；该摘要必须基于规范化、排序后的完整成员身份生成，并包含足以固定成员物理版本和逻辑对象归属的信息。
- 扫描行数应与可验证的输入范围/成员统计证据交叉核对；统计信息缺失或无法证明完整扫描时必须 INDETERMINATE。
- 每个 attempt 的扫描结果应独立完整；不能将 attempt A 的部分成员和 attempt B 的部分成员拼成 PASSED，除非未来专门设计出可证明完整的分片证明协议。
- 对同一逻辑对象多个成员进行唯一性检查时，必须检测跨成员重复，而不仅是成员内部重复。

## 4. 本轮对 ADR-0008 的修订

本轮将补充：
1. 逻辑值必须先按 FieldDefinition 解码；拒绝浮点中间转换、越界、时间戳无时区输入及精度修复。
2. DECIMAL 尾随零和正负零的等价规则。
3. TIMESTAMP 必须先规范化 UTC instant，禁止把 LocalDateTime 当作 instant。
4. 复合键采用按 fieldIds 顺序的字典序比较，并规定无歧义键元组编码。
5. 普通排序字段同样必须有明确逻辑类型比较规则。
6. NULL 顺序先于 ASC/DESC 应用，DESC 不得反转 nullOrder。
7. 唯一性证据需要可验证成员集合摘要和完整 attempt 范围证明。

## 5. 暂不决策/仍需隔离验证

- Doris 目标版本与 JDBC 驱动如何映射 INTEGER/LONG/DECIMAL/DATE/TIMESTAMP，是否能无损保留声明精度。
- Doris SQL 排序与平台逻辑比较语义如何对齐；无法证明等价时是否通过 Reader 规范化表达式实现，或拒绝该查询。
- 大规模全局唯一性扫描的内存/外部排序/分布式去重实现、资源配额、并发隔离与成本模型。
- 成员集合摘要、扫描证明和验证器版本的持久化结构、签名/防篡改机制。
- token/session 的编码、密钥轮换、存储方式及快照保留协调，仍由后续 API 安全/会话设计负责。

## 6. 本轮结论

**ADR-0008 可以继续推进设计评审，但不能据当前代码声称稳定排序、唯一性验证或 Doris 比较语义已实现。** 当前 Mock Reader 比较器有明确的 NULL 顺序与时间等价差距，必须在未来实现阶段以共享逻辑比较规范替换，而不是只加一层测试包装。

本轮不修改运行时代码和测试；不执行 Build/Test。ADR-0008 继续 Proposed。ADR-0005/0007 状态不变。Doris POC Gate 0 继续 BLOCKED。
