# ADR-0008 第 6 轮审查：候选版本身份与逐键证据 Schema

- 审查日期：2026-12-13
- 审查基线：`215852dc5b2a54f78b48cb730541359e985b1d0d`
- ADR 修订：`2b8b05cf93059276eae59a011e2df03373f9b15f`
- 审查范围：Publication Control 现有 Migration、Contract Registry、Write Intent、Manifest Registration、Validation Run/Rule Set/Context Loader/Completion、Publication Preparation 和最终提交。
- 审查方式：只读检查当前 GitHub 分支代码、数据库 Migration 和 ADR；本轮只新增设计文档和修订 ADR。
- 未执行：运行时代码修改、Flyway Migration、测试、Build、数据库连接、Doris 访问或物理数据操作。

## 1. 结论

**结论：设计方向已收敛，可进入 Schema/事务设计评审；尚未达到运行时实现准入。**

本轮把 ADR-0008 所需的身份链拆分为三个独立控制面对象：

1. Candidate Dataset Version Identity：在 Validation 前固定最终 Dataset Version ID 和全部输入身份。
2. Platform-generated Unique Key Validation Obligation：由精确 Contract 自动生成，不属于调用方可裁剪的通用 Rule Set。
3. Unique Key Validation Evidence：每个 attempt 对每个 obligation 产生一条不可变最终证据。

同时发现一个额外的持久化缺口：Contract Registry 的版本主键包含 Contract schemaVersion，但 Write Intent 只保存 contractId、contractVersion、contractDigest，未保存独立 Contract schemaVersion 和 digestProfile。当前 output_schema_version 是输出 Schema 版本，不能替代 Contract schemaVersion。

ADR-0008 已新增 3.3.2，记录建议模型、字段、关联、摘要、事务和锁顺序。ADR 状态仍为 Proposed。

## 2. 当前持久化模型核验

### 2.1 Contract Registry

`V9__create_dataset_read_contract_registry.sql` 创建：
- `dataset_read_contract`：datasetId + contractId 稳定身份。
- `dataset_read_contract_version`：以 datasetId、contractId、contractVersion、schemaVersion 组成版本主键；另存 digestProfile、contractDigest、canonicalContent 和生命周期状态。

`DatasetReadContractRegistryService.resolveExact` 按完整 Contract Identity 精确查找，验证 canonical JCS、摘要、Registry Key 与正文身份；不提供 latest/版本回退。此机制可作为 Candidate Identity 创建时解析精确 Contract 的权威来源。

### 2.2 Write Intent / Dataset Version

`V1__create_dataset_publication_control_tables.sql` 中 Write Intent 有：
- contract_id、contract_version；
- output_schema_version；
- 没有 contract_schema_version、digest_profile。

`V10__add_dataset_read_contract_identity_to_publication.sql` 为 Write Intent 增加 contract_digest；为 Dataset Version 增加 contract_id 和 contract_digest，但没有增加 Contract schemaVersion/digestProfile。

因此：
- Contract schemaVersion 与 outputSchemaVersion 必须明确区分。
- 仅保存 contractVersion + contractDigest 不足以在数据模型层完整复现 Registry 版本主键身份。
- Candidate Identity、Validation Run 和最终 Dataset Version 需要绑定 datasetId、contractId、contractVersion、Contract schemaVersion、digestProfile、contractDigest。
- 历史行的缺失值不可猜测回填。新列应允许历史记录保持 NULL；新流程要求完整身份，历史记录按兼容策略隔离或显式迁移。

### 2.3 Manifest / 成员身份

当前 Manifest 主表保存 manifestId、writeIntentId、manifestRef、manifestDigest、manifestSchemaVersion、claimGeneration、memberCount 和可选 storageObjectVersion。

Manifest Member 保存 objectKey、logicalObjectId、objectKind、physicalLocator、physicalObjectVersion、schemaDigest、contentDigest、rowCount、byteSize、storageEngine、storageProfileId。

登记服务在一个本地事务内登记 Manifest 主记录与成员；成员按 Manifest 固定，且成员数有一致性校验。V11 将 storageEngine/storageProfileId 作为成对路由字段，历史行允许两者均 NULL。

这提供了生成 memberSetDigest 的基础，但当前没有独立持久化 memberSetDigest，也没有候选身份记录。

### 2.4 Validation Run / Rule Set / Evidence

当前 Migration：
- V1 的 `dataset_validation_run` 绑定 Write Intent、Manifest ID/Digest、contractVersion、Rule Set ID/Version。
- V6 增加 run_status、execution_token、lease_expires_at。
- V7 持久化 Rule Set Definition Digest 和不可变成员规则版本。
- `dataset_validation_rule_result` 按 Run + Rule ID 保存结果，支持 PASSED/FAILED/INDETERMINATE/SKIPPED；SKIPPED 只允许 optional 规则。

当前尚无：
- Candidate Dataset Version ID；
- attemptId 独立字段；
- Contract schemaVersion/digestProfile；
- memberSetDigest；
- platform obligation 集合身份/摘要；
- 专用逐键 Evidence 表；
- Evidence 与 Run/Obligation Candidate ID 一致性的复合约束。

`ValidationRuleContext` 当前只暴露 Run、Write Intent、contractVersion、Manifest、Rule Set、Manifest Member 和扩展属性。Snapshot Loader 使用 Repeatable Read 快照加载 Run、Intent、Manifest 成员和 Rule Set，但没有加载 Candidate、完整 Contract Registry 身份或平台唯一性 obligations。

## 3. 建议 Schema 逻辑模型

以下是逻辑模型，不是已批准 SQL。列名/类型和索引须在实现设计中结合 MySQL 8/InnoDB 与历史数据兼容进一步确认。

### 3.1 Candidate Identity

建议逻辑表：`dataset_version_candidate`

主身份：
- candidate_dataset_version_id（最终 Dataset Version ID）
- dataset_id
- write_intent_id（每个 Intent 唯一）

固定输入：
- manifest_id
- manifest_schema_version
- manifest_digest
- claim_generation（可空，按 Manifest 实际是否有值）
- contract_id
- contract_version
- contract_schema_version
- contract_digest_profile
- contract_digest
- output_schema_version
- member_set_digest
- member_set_digest_profile
- candidate_identity_digest
- candidate_identity_digest_profile
- created_at

约束建议：
- Candidate ID 主键；writeIntentId 唯一；候选与 Intent/Manifest 使用复合 FK 或等价事务校验。
- Candidate 创建后不可更新或删除；同一 Intent 重试只复用该记录。
- 不单独复制 Write Intent 状态机。Intent 是流程状态权威；Candidate 只固定身份。
- Preparation 插入正式 Dataset Version 时使用 Candidate ID，禁止重新生成 ID；Dataset Version 与 Candidate 之间必须有 FK 或等价强约束。
- Candidate ID 应在第一次 Validation Run 启动前生成并持久化，而不是仅在验证后根据 Intent 确定性计算。

### 3.2 Member Set Digest

建议摘要 profile：`MANIFEST_MEMBER_SET_SHA256_V1`。

生成规则：
- 从精确 Manifest 的完整成员集合构造规范投影。
- 以 logicalObjectId + objectKey 的稳定顺序排序；不得依赖 SQL 返回顺序或 Map 遍历顺序。
- 投影覆盖 logicalObjectId、objectKey、objectKind、storageEngine、storageProfileId、physicalObjectVersion、schemaDigest、可用 contentDigest、rowCount、byteSize，以及 physicalLocator 的摘要。
- 物理定位符可能包含敏感信息，不将原始值复制到新审计字段；若定位符参与身份，则在规范化后以摘要形式参与 memberSetDigest。
- 必须定义 NULL 与缺失字段的区分、历史成员无 storage route 时的兼容行为、数字/字符串规范化、排序和 canonicalization 版本。
- Manifest Digest 证明 Manifest 正文身份；memberSetDigest 是 Publication Control 解析后完整成员集合的独立证据，二者不能互相冒充。

### 3.3 Unique Key Obligation

建议逻辑表：`dataset_unique_key_validation_obligation`

至少包含：
- obligation_id
- candidate_dataset_version_id
- logical_object_id
- key_id
- field_ids（保序结构化存储或 canonical JSON）
- scope
- null_policy
- comparison_profile
- contract_schema_version
- contract_digest_profile
- contract_digest
- rule_version
- validator_version
- obligation_definition_digest
- created_at

生成规则：
- 从 Candidate 绑定的精确 Contract canonical content 自动枚举所有 enforcement=PUBLISH_VALIDATION_REQUIRED 的 unique key。
- 以 candidate + logicalObjectId + keyId 建立唯一约束。
- fieldIds 顺序是语义；摘要不得对 fieldIds 排序重排。
- obligationSetDigest 按 logicalObjectId + keyId 稳定排序后生成，记录到 Candidate 和 Validation Run。
- obligation 是平台强制验证义务，不属于普通 Rule Set 的 optional/required 开关。没有必需 key 时 obligation 集合可为空，但不能因此授予稳定分页能力。

### 3.4 Validation Run / attempt 绑定

Validation Run 至少需新增/固化：
- candidateDatasetVersionId
- candidateIdentityDigest
- contractSchemaVersion
- contractDigestProfile
- contractDigest
- manifestSchemaVersion
- memberSetDigest
- obligationSetDigest
- ruleSetDefinitionDigest
- attemptId

每次 Run 对应一个不可复用 attemptId；重试创建新 Run + 新 attemptId，复用同一 Candidate 和 obligations。当前 lease/execution_token 继续承担执行 fencing，不可被 Candidate ID 或 attemptId 替代。

### 3.5 Unique Key Evidence

建议逻辑表：`dataset_unique_key_validation_evidence`

至少包含：
- evidence_id
- validation_run_id
- attempt_id
- candidate_dataset_version_id
- obligation_id
- result（PASSED/FAILED/INDETERMINATE）
- candidate_identity_digest
- contract_digest
- manifest_digest
- member_set_digest
- obligation_set_digest
- key_id / logical_object_id / comparison_profile
- rule_version / validator_version
- expected_member_count / scanned_member_count
- scanned_row_count
- duplicate_key_count / null_key_count / type_error_count
- coverage_digest / result_digest
- started_at / completed_at / created_at

约束建议：
- 每个 validationRunId + attemptId + obligationId 最多一条最终证据。
- Evidence 与 Run、Obligation 之间使用复合外键或等价事务校验，确保三者 Candidate ID 一致。
- Evidence 一经写入不可更新/删除。
- 扫描进度/诊断日志若需持久化，使用独立非权威记录，不能参与 PASSED 裁决。
- 不接受调用方直接提交 PASSED、扫描行数或覆盖摘要；必须由平台内部可信执行器生成证据。
- 扫描中断没有完整最终证据时，Run 为 INDETERMINATE；不得将部分扫描进度合并为 PASSED。

## 4. 状态与事务时序建议

```text
OUTPUT_REGISTERED
  |
  | 单一控制库事务：
  | 锁定 Intent -> 解析/核对精确 Contract
  | 创建或核验 Candidate Identity
  | 生成并固化 Unique Key Obligations
  | 创建 Validation Run + attemptId
  v
VALIDATING
  |
  | Repeatable Read 快照装载 Candidate / Contract / Manifest / Members
  | 事务结束后执行普通规则和逐键完整扫描
  | 每个 obligation 独立形成最终 Evidence
  |
  | 原子完成裁决：Run + Rule Outcomes + Evidence + Intent
  v
READY_TO_PUBLISH
  |
  | Preparation 复核 Candidate / selected Run / 所有 obligations 与 evidence
  | 创建 Dataset Version，dataset_version_id = candidate_dataset_version_id
  | 创建 PREPARED Publication
  v
PUBLISHING
  |
  | 最终提交再次复核相同证据
  | Pointer CAS + Publication + Dataset Version + Intent 原子提交
  v
PUBLISHED
```

关键边界：
- Candidate/Obligation 创建必须与 Validation Run 创建、Intent → VALIDATING 状态迁移处于同一事务。
- Snapshot Loader 的 Repeatable Read 事务只负责加载固定输入，不覆盖整个物理扫描时间。
- 扫描在事务外执行；物理成员必须通过 Manifest 中的物理版本/存储身份读取。物理版本不可读取或无法证明不可变时，返回 INDETERMINATE。
- Validation Complete 原子提交 Run、普通 Rule Outcomes、全部逐键 Evidence、selected Run 和 Intent 状态。所有必需 obligations 必须恰好有一条当前 attempt 的 PASSED Evidence。
- Preparation 与最终 Pointer 提交分别再次验证完整 Candidate/Evidence 链；不能只检查通用 PASSED Run。
- 建议统一锁顺序：Pointer → Write Intent → Candidate → Validation Run → Publication → Dataset Version。Validation Start/Complete 不锁 Pointer 时从 Write Intent 开始，并保持后续顺序。
- 当前 Completion Service 的既有实现按 Run → Intent 顺序加锁；这与建议统一顺序不同。实现前必须调整为统一顺序，或提供可证明无反向竞争的事务设计。不能仅依赖死锁重试解决锁顺序不一致。
- ADR-0007 的单次 Validation 执行 Deadline/取消上下文只作用于当前 attempt；Candidate Identity 和 obligations 不因超时/取消而改变。分页会话生命周期独立于验证 attempt。

## 5. 本轮设计发现与待确认事项

| 编号 | 主题 | 结论 |
|---|---|---|
| R6-01 | Contract schemaVersion/digestProfile 持久化 | BLOCKER：Write Intent 当前缺字段；output_schema_version 不能替代 |
| R6-02 | Candidate Identity | 建议在 Validation Start 前创建不可变记录，最终 Dataset Version 复用 Candidate ID |
| R6-03 | Obligation | 必须由精确 Contract 自动生成，独立于通用 Rule Set |
| R6-04 | Evidence | 每个 attempt + obligation 一条不可变最终证据，必须复合绑定 Candidate |
| R6-05 | Member Set Digest | 当前没有独立摘要；需要定义成员规范投影、排序与敏感定位符摘要策略 |
| R6-06 | 事务锁顺序 | 当前 Completion 的 Run → Intent 顺序与建议统一顺序冲突，需要实施前解决 |
| R6-07 | 物理输入不可变性 | Manifest/成员身份可固定，但仍需存储适配器证明指定物理版本可读取且不会被原位替换 |

需在实现设计阶段确认：
1. Candidate ID 是否直接采用未来 Dataset Version ID（本轮建议是），版本展示名称何时分配。
2. Candidate Identity/Obligation/Evidence 三张表的最终命名、主键长度、复合 FK 和索引。
3. Contract schemaVersion/digestProfile 在 Write Intent、Dataset Version、Validation Run 中的兼容 Migration 策略；历史 NULL 行如何隔离。
4. memberSetDigest 对物理定位符的规范化与敏感信息处理。
5. 唯一性验证器版本与规则版本如何登记、升级和审计。
6. 扫描器如何证明完整逻辑对象的成员覆盖和全部行扫描；当前 row_count 为 NULL 或物理对象版本不可读取时如何失败关闭。
7. 是否需要独立 Candidate 状态列。本轮建议不增加重复状态机，以 Write Intent/Validation/Publication 作为流程状态权威。
8. Completion 锁顺序调整如何与 Validation Lease Recovery、Preparation、最终提交和并发重试保持一致。

## 6. 本轮 ADR 修订与范围

ADR-0008 新增 3.3.2，明确 Candidate Identity、平台 Obligation、Validation Run/attempt、Evidence、摘要规则、逻辑关系、事务时序和锁顺序；更新影响范围和验收条件。

本轮未修改 ADR-0005/ADR-0007 状态；ADR-0008 继续 Proposed。没有实现 Migration、Java 模型、服务接口或扫描器，没有运行 Build/Test。

Doris POC Gate 0 继续 BLOCKED：不连接生产 Doris，不执行生产 DDL、写入、Stream Load、压测或清理。

## 7. 下一步建议

进入 ADR-0008 第 7 轮：**Schema 约束、状态机集成与迁移兼容性审查**。重点核对候选/义务/证据复合外键和唯一约束、历史 NULL 行兼容、Completion 锁顺序、Lease Recovery 与 Preparation/最终提交的竞争关系，再决定是否形成实现任务拆分。仍不开始物理 Doris 唯一性扫描。
