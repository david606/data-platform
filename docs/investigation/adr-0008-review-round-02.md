# ADR-0008 第 2 轮修订与交叉一致性审查

- **审查基线**：`ea9e97fceb929000e45efb67e220369881a63bfb`
- **日期**：2026-12-13
- **目标 ADR**：[ADR-0008：Dataset Read Contract 唯一键与稳定分页排序语义](../decisions/ADR-0008-dataset-unique-key-and-stable-pagination-ordering.md)
- **状态**：修订稿，仍为 Proposed；待架构评审批准
- **关联报告**：[第 1 轮架构审查](./adr-0008-review-round-01.md)

## 1. 本轮处理结果

本轮将第 1 轮识别的五项 BLOCKER 转换为具体提议规则，并对各节之间的前置条件进行交叉检查。未修改运行时代码、测试、数据库结构或配置；未连接 Doris。

| 风险 | 本轮收敛结果 | 状态 |
|---|---|---|
| comparisonProfile 无可执行语义 | 定义 LOGICAL_VALUE_ORDER_V1；首批支持 INTEGER/LONG/DECIMAL/BOOLEAN/DATE/TIMESTAMP；STRING/JSON 暂不支持 | 提议已明确，待评审 |
| 复合键排序规则不完整 | 用户排序顺序/方向优先；未出现的键字段按声明顺序 ASC 追加；重复 fieldId 拒绝 | 提议已明确，待评审 |
| 分页会话缺少快照固定协议 | 明确当前 API 无 token/cursor；定义会话需绑定的 Snapshot、Manifest、Contract、Query 和排序身份 | 不变量已明确，API 细节留后续设计 |
| 唯一性验证失败语义不足 | 定义 PASSED/FAILED/INDETERMINATE 证据及完整身份绑定；只允许匹配 PASSED 通过门禁 | 提议已明确，成本参数待实现设计 |
| Digest 历史兼容路径不足 | schemaVersion 选择语义结构；digestProfile 选择 canonicalization/hash；旧内容按原始版本验证 | 兼容原则已明确，需实现版本路由 |

## 2. 五项规则的交叉一致性

### 2.1 唯一性与比较语义

- unique key 的逻辑唯一性由比较等价关系定义，而不是原始字节或数据库索引偶然行为。
- V1 比较器对唯一性判断和排序比较必须使用同一相等关系。
- DECIMAL 不同 scale 的相同数值视为相同键值；禁止 binary floating point 中间转换。
- TIMESTAMP 按 UTC instant 和字段声明精度比较；超出精度拒绝，不允许 Reader 自行截断/舍入。
- STRING/JSON 暂不作为 V1 稳定键，避免尚未冻结 Unicode/collation 语义时产生假唯一性。
- Doris 实际比较语义没有被本轮验证；Gate 0 仍 BLOCKED。

### 2.2 复合键与排序全序

- 最终排序先保留用户选择的排序项，再确保 unique key 的每个 fieldId 均出现。
- 已出现的键字段保留用户方向；缺失键字段按契约 fieldIds 顺序追加 ASC。
- 同一 fieldId 重复出现直接拒绝，避免不同方向或 NULL 策略产生歧义。
- 键字段非 NULL；普通排序字段显式指定 FIRST/LAST。
- 全序依赖：键在比较等价关系下全局唯一、完整键字段进入最终排序、Reader 使用同一比较关系、验证证据有效。任一条件不成立都拒绝执行。

### 2.3 分页会话与发布事实

会话绑定以下身份：

- datasetId/queryId/queryVersion；
- Query Digest、参数安全摘要或服务端引用、pageSize、完整排序序列和 comparisonProfile；
- datasetVersionId、publicationId、manifestId、manifestDigest、manifestSchemaVersion；
- 完整 DatasetReadContractIdentity；
- pointerRevision（作为首次发布解析证据与审计字段）；
- 分页位置、会话创建时间和过期时间。

pointerRevision 变化不能导致既有会话重新绑定当前 Pointer。物理数据保留期限必须覆盖 token/session 有效期；快照过期必须失败，不能切换到新版本。

### 2.4 唯一性验证证据与发布门禁

- 验证必须覆盖逻辑对象全部成员和完整行集合。
- 证据绑定 Manifest、Contract、key 定义、comparisonProfile、规则版本和验证器版本。
- FAILED 和 INDETERMINATE 都阻止发布；超时、资源不足、依赖不可用、取消、崩溃不能解释为通过。
- 只有完整匹配的 PASSED 证据可用于当前候选 Dataset Version。
- 成本和执行调度留待实现设计，但不得通过跳过验证改变唯一性保证。

### 2.5 Digest 与历史兼容

- schemaVersion 负责选择语义字段集合及解释规则。
- digestProfile 负责选择 canonicalization/hash 算法。
- 若仍使用 RFC 8785 JCS + SHA-256，增加语义 schema 不必自动更换算法 profile；但必须用新 schemaVersion 对应的新 canonical projection。
- 历史内容必须由旧 schema/profile 路径验证，不能补默认字段后重算旧 Digest。
- Query Definition 需要持久化 envelope 显式携带 schema version；不能只依赖当前 Java 类型默认值。

## 3. 尚未解决但已正确隔离的实现问题

以下问题不阻止本 ADR 冻结原则性不变量，但必须在对应实现任务启动前完成设计：

1. token 是自包含、服务端 session store 或混合形态；签名/加密、密钥轮换和权限校验。
2. token 过期策略、物理 Snapshot 保留策略及资源回收协调。
3. 全量唯一性验证的扫描成本、资源配额、异步状态、并发隔离与可证明增量优化。
4. 实际 Reader 的类型映射和比较器实现；特别是 Doris 版本、JDBC 驱动和精度行为。
5. 历史 Query Definition 的执行期限、迁移和停用策略。
6. 新 Contract/Query schema version 的具体版本号和 Codec 分派实现。

## 4. 本轮审查发现的文档一致性修正

- 将第 3.4 节 nullable 约束示例修正为合法 Markdown 代码标记。
- 明确第 3.7 节 pointerRevision 是发布解析证据/审计字段，不替代 Dataset Version、Manifest 和 Contract 的不可变身份。
- 将“比较规则由实现设计确定”的模糊表述收敛为 V1 明确支持类型和比较规则。
- 将唯一性验证失败/不确定语义统一为 FAILED/INDETERMINATE，且二者均 fail closed。
- 将历史兼容从“建议版本化”收敛为 schemaVersion 与 digestProfile 分离。

## 5. 评审结论

本轮五项 BLOCKER 已有明确的提议级设计规则，未发现章节间直接矛盾；但仍有若干实现参数留待后续 ADR/实现设计，且尚未获得架构批准。

**结论：ADR-0008 可进入正式架构评审，不可直接视为 Accepted，也不可据此开始运行时代码实现。**

进入实现前还需要：
- 架构评审明确批准第 7 节待评审事项；
- 为分页 token/session 安全与生命周期建立后续 API 设计；
- 为唯一性验证建立可执行资源和故障模型；
- 保持 Doris POC Gate 0 BLOCKED，直到独立准入条件满足。
