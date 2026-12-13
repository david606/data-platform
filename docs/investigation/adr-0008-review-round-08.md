# ADR-0008 第 8 轮审查：MySQL Schema 与 Migration 准入设计

- 审查日期：2026-12-13
- 审查基线：`959746031219320802b512b6288c3e3ca59c8636`
- ADR Schema 设计修订：`e357d9b2daaacf6901ed0a585e924a2767d69835`
- 范围：将 Candidate / Obligation / Evidence 身份链映射到现有 MySQL 8 / InnoDB 控制面 Schema，形成字段、复合键、外键、索引、Migration 阶段及并发验收草案。
- 文档性质：阶段审查记录（非权威）；ADR-0008 是该主题决策提议文档。
- 未执行：Flyway Migration、Java 运行时代码修改、本地 Build/Test、数据库连接或 Doris 操作。

## 1. 结论

**结论：可以形成可评审的最小 Schema 设计，但不满足创建 Migration 的准入条件。ADR-0008 继续 Proposed。**

本轮实际核验了当前分支中的 V1、V9、V10 Migration，以及权威文档 06/07。确认 ADR-0008 的目标对象不是从零设计一套 Publication Control 数据库，而是在既有九张控制表和 Contract Registry 上增量扩展。

本轮还纠正了一个容易产生实现错误的身份命名：Write Intent 已有的 `attempt_id` 表示 Worker 执行 Attempt；ADR-0008 的验证执行尝试必须使用独立字段 `validation_attempt_id`，不得复用或覆盖前者。

## 2. 当前基线核验

### 2.1 已核验的 Migration

| Migration | 当前代码事实 | 与 ADR-0008 的关系 |
|---|---|---|
| `services/platform-management/src/main/resources/db/migration/V1__create_dataset_publication_control_tables.sql` | 创建九张控制表；ID 为 VARCHAR(64) ASCII/ASCII_BIN，摘要 BINARY(32)，时间 DATETIME(6)；Validation Run 当前含 result 与规则计数 | Candidate/Obligation/Evidence 需增量加入；Run 需要增加新身份列 |
| `.../V9__create_dataset_read_contract_registry.sql` | Contract Version 主键包含 dataset_id、contract_id、contract_version、schema_version；保存 digest_profile、contract_digest、canonical_content | Candidate 可引用精确 Contract Version 主键 |
| `.../V10__add_dataset_read_contract_identity_to_publication.sql` | Write Intent 新增可空 contract_digest；Dataset Version 新增可空 contract_id、contract_digest；历史值保留 NULL | 仍缺 Contract schema_version 和 digest_profile，不能拿 output_schema_version/schema_version 代替 |

V1 中的表关系已包含 Write Intent → Manifest → Validation Run → Dataset Version / Publication / Pointer。V1 已有的复合候选键包括：
- Write Intent：(dataset_id, write_intent_id)
- Manifest：(write_intent_id, manifest_id)
- Dataset Version：(dataset_id, dataset_version_id)、(dataset_id, write_intent_id, dataset_version_id)
- Validation Run：(write_intent_id, validation_run_id)

因此新表应沿用现有列类型、长度、字符集和排序规则，不能另行创造不兼容的 ID 类型。

### 2.2 权威文档交叉核对

- `docs/architecture/06-dataset-publication-control-contract.md` 是状态机与接口契约权威文档；它说明控制面已有部分实现，Doris 物理链路与恢复能力仍未完成。
- `docs/architecture/07-dataset-publication-control-mysql-data-model.md` 是 MySQL 数据模型提议；其九表模型和字段细节仍以实际 Migration 为准。
- ADR-0005 仍 Proposed；不能将其逻辑发布协议视为整体批准或生产就绪。

ADR-0008 新增设计必须与 06/07 协调，不另行复制 Write Intent 状态机，也不修改 ADR-0005/ADR-0007 状态。

## 3. 最小关系模型

### 3.1 Candidate

建议新增 `dataset_version_candidate`，在首次 Validation Run 前创建。

主键为 `candidate_dataset_version_id VARCHAR(64) ASCII`，该值就是未来正式 Dataset Version 的 ID。关键列包括：
- dataset_id、write_intent_id、manifest_id；
- contract_id、contract_version、contract_schema_version、contract_digest_profile、contract_digest；
- output_schema_version；
- manifest_schema_version、manifest_digest、member_set_digest、member_set_digest_profile；
- obligation_set_digest、obligation_set_digest_profile；
- candidate_identity_digest、candidate_identity_digest_profile；
- 可空 claim_generation、created_at。

约束建议：
- PK(candidate_dataset_version_id)；
- UQ(write_intent_id)，一个 Intent 只能有一个 Candidate；
- UQ(dataset_id, candidate_dataset_version_id)；
- UQ(write_intent_id, candidate_dataset_version_id, manifest_id)，供后续 Run / Dataset Version 复合引用；
- FK(dataset_id, write_intent_id) → Write Intent；
- FK(write_intent_id, manifest_id) → Manifest；
- FK(dataset_id, contract_id, contract_version, contract_schema_version) → Contract Registry Version 主键。

为确保 Candidate 的 Contract 身份与 Intent 快照一致，不能只依赖服务层口头约定。建议在 Write Intent 上增加覆盖 dataset_id、write_intent_id、contract_id、contract_version、contract_schema_version、contract_digest_profile、contract_digest、output_schema_version 的唯一候选键，再由 Candidate 通过相同列建立复合 FK。此复合键列在新流程必须全部非 NULL；历史行仍可为 NULL。

### 3.2 Obligation

建议新增 `dataset_unique_key_validation_obligation`：
- obligation_id VARCHAR(64) ASCII；
- candidate_dataset_version_id VARCHAR(64) ASCII；
- logical_object_id VARCHAR(128) ASCII；
- key_id VARCHAR(128) ASCII；
- field_ids_canonical LONGTEXT utf8mb4_bin；
- scope、null_policy、comparison_profile；
- contract_digest、obligation_definition_digest；
- rule_version、validator_version、created_at。

约束：
- PK(obligation_id)；
- UQ(candidate_dataset_version_id, logical_object_id, key_id)；
- UQ(candidate_dataset_version_id, obligation_id)；
- FK(candidate_dataset_version_id) → Candidate。

field_ids_canonical 必须保留 Contract 声明顺序；其摘要覆盖字段顺序及比较语义。Obligation 不作为普通 Rule Set 成员，创建后不可修改/删除。

### 3.3 Validation Run 与 Evidence

Validation Run 增加可空历史兼容列：
- candidate_dataset_version_id；
- validation_attempt_id；
- candidate_identity_digest；
- contract_schema_version、contract_digest_profile、contract_digest；
- manifest_schema_version、member_set_digest、obligation_set_digest；
- rule_set_definition_digest。

新流程创建 Run 时这些字段必须完整。建议 UQ(validation_run_id, candidate_dataset_version_id, validation_attempt_id)，并以 (write_intent_id, candidate_dataset_version_id, manifest_id) 复合 FK 指向 Candidate。

特别注意：现有 Write Intent 的 attempt_id 是业务执行 Attempt；验证重试需要新 validation_attempt_id。二者不应混用。建议 validation_attempt_id 全局唯一，以防止跨 Run 复用验证尝试身份。

建议新增 `dataset_unique_key_validation_evidence`：
- evidence_id、validation_run_id、candidate_dataset_version_id、validation_attempt_id、obligation_id、result；
- candidate_identity_digest、contract_digest、manifest_digest、member_set_digest、obligation_set_digest；
- expected_member_count、scanned_member_count、scanned_row_count；
- duplicate_key_count、null_key_count、type_error_count；
- coverage_digest、result_digest、started_at、completed_at、created_at。

约束：
- PK(evidence_id)；
- UQ(validation_run_id, obligation_id)，每个 Run 对每个 obligation 只能有一条最终权威证据；
- FK(validation_run_id, candidate_dataset_version_id, validation_attempt_id) → Run 对应复合候选键；
- FK(candidate_dataset_version_id, obligation_id) → Obligation 对应复合候选键。

Evidence 同时引用 Run 和 Obligation，且两处均包含 Candidate ID，因此数据库可以拒绝跨 Candidate 错配。扫描进度和分片诊断不得写入最终 Evidence。

### 3.4 Dataset Version 显式能力标记

正式 Dataset Version 的 ID 必须等于 Candidate ID。建议增加复合 FK：
(dataset_id, write_intent_id, manifest_id, dataset_version_id) → Candidate 对应候选键。

新增 `stable_pagination_status`：
- LEGACY_UNVERIFIED：历史记录默认值；
- NOT_ELIGIBLE：新流程但没有可用于稳定分页的必需唯一键；
- VERIFIED：Candidate 所有必需 Obligation 均由选定 Run/validation_attempt 的 PASSED Evidence 完整证明。

查询层只允许 VERIFIED 进入稳定分页路径。不能用 Evidence 缺失推断 Legacy，也不能将普通 Validation Run PASSED 映射成 VERIFIED。

## 4. 索引与锁路径

必须索引：
- Candidate：write_intent_id 唯一索引；(dataset_id, candidate_dataset_version_id) 唯一键。
- Obligation：(candidate_dataset_version_id, logical_object_id, key_id) 唯一键；(candidate_dataset_version_id, obligation_id) 唯一键。
- Run：validation_attempt_id 唯一键；(validation_run_id, candidate_dataset_version_id, validation_attempt_id) 唯一键；沿用现有 Intent/Lease 索引。
- Evidence：(validation_run_id, obligation_id) 唯一键；复合 FK 自动依赖的 Candidate/Obligation 索引。

不建议为每个单列机械建索引。最终以真实 SQL、EXPLAIN、行数基数和锁定查询验证。外键所有列必须逐列匹配类型、长度、字符集和 collation。

锁序保持第 7 轮结论：
- Validation Start/Completion/Recovery：Intent → Candidate → Run。
- Preparation：Intent → Candidate → Run → Publication → Dataset Version。
- 最终 Pointer 提交：Pointer → Intent → Candidate → Run → Publication → Dataset Version。
- Completion 与 Recovery 必须在事务内先锁 Intent，之后再锁 Candidate/Run；旧 Worker 通过 execution token 条件更新被 fencing。

## 5. Migration 与部署顺序

| 阶段 | Schema / 应用 | 允许行为 |
|---|---|---|
| Expand | 新增可空 Contract Identity 列；创建 Candidate/Obligation/Evidence；Run 增加可空身份列；Dataset Version 增加显式 Legacy 标记与 Candidate 关系 | 旧流程继续，新能力关闭 |
| Compatible Deploy | 所有写入实例升级为能识别新旧 Schema 的兼容版本 | 只读 Legacy；新模型仍关闭 |
| Enable | 全部写入实例升级完成后启用 Candidate / Obligation / Evidence | 新 Intent 创建完整 Candidate；每次重试创建新 Run/validation_attempt |
| Enforce | Preparation、最终 Pointer 提交双重核验；Query 仅接受 VERIFIED | 新稳定分页门禁生效 |
| 回滚 | 新格式数据写入前可关闭开关回退应用，保留扩展 Schema | 新格式数据写入后禁止旧应用继续写；只允许前向修复 |

不得猜测回填历史 Contract schemaVersion/digestProfile，不把旧 PASSED Run 转换为 Evidence，不删除新表或执行破坏性 down migration。

## 6. 并发与迁移验收矩阵

| 场景 | 验收要求 |
|---|---|
| 空库完整 Flyway | 所有历史 Migration 按顺序执行，约束创建成功 |
| 历史库升级 | V1/V9/V10 历史记录保留；新增身份列保持 NULL；历史 Dataset Version 标为 LEGACY_UNVERIFIED |
| Candidate 幂等创建 | 同一 Intent 并发创建只产生一个 Candidate；重复请求返回同一 ID |
| Candidate 输入不一致 | 不同 Manifest/Contract/Output Schema 不得复用原 Candidate |
| Evidence 跨 Candidate | 数据库复合 FK 必须拒绝 |
| Evidence 跨 attempt | 数据库复合 FK / 唯一约束必须拒绝 |
| Completion vs Recovery | 只允许一个事务终结 Run；另一方重新读取状态并失败关闭 |
| Recovery 后迟到 Worker | 旧 execution token 无法写入 PASSED Evidence 或推进 Intent |
| Retry | 新 Run + 新 validation_attempt；复用 Candidate/Obligations；不拼接旧 Evidence |
| Preparation | 对账全部 Obligations 与当前 Run/attempt 的 Evidence，缺失/额外/重复/不匹配均拒绝 |
| 最终 Pointer 提交 | 复核相同 Candidate/Run/attempt/全部 Evidence；不得重新选择 latest PASSED |
| Legacy Query | LEGACY_UNVERIFIED 与 NOT_ELIGIBLE 均不得进入稳定分页 |
| 稳定分页 Query | 仅 VERIFIED 且固定同一 Dataset Version 才能签发会话 |

## 7. 本轮问题与准入状态

| 编号 | 严重度 | 问题 | 处理要求 |
|---|---|---|---|
| R8-01 | BLOCKER | Worker attempt_id 与 Validation attempt 身份命名冲突 | 新列必须使用 validation_attempt_id |
| R8-02 | BLOCKER | Candidate 与 Intent 的 Contract 快照可能不一致 | 建立包含完整 Contract Identity 的复合候选键/FK |
| R8-03 | BLOCKER | Dataset Version 可能不复用 Candidate ID | 通过复合 FK 约束同 Dataset/Intent/Manifest/Candidate 身份 |
| R8-04 | BLOCKER | Evidence 可能跨 Candidate/attempt 错配 | 两条复合 FK 分别绑定 Run 与 Obligation |
| R8-05 | HIGH | 历史行不可推测回填 | 新身份列允许 NULL，Legacy 显式标记 |
| R8-06 | HIGH | 稳定分页能力不能从 Evidence 缺失推断 | 增加显式 stable_pagination_status |
| R8-07 | HIGH | DDL 与索引缺少隔离 MySQL 执行证据 | 先完成空库/升级/EXPLAIN/并发验证，再创建正式 Migration |

### 7.1 当前结论

- ADR-0008：Proposed。
- ADR-0005：Proposed；ADR-0007：Proposed，状态未变。
- Doris POC Gate 0：BLOCKED。
- 本轮仅修改 ADR 文档；没有创建 Flyway Migration 或修改 Java 代码。
- 未运行 Build/Test；未连接任何数据库或 Doris。
- 第 7 轮 CI Build #676（Run `49092389757`）已查询为 success；它只验证第 7 轮文档提交，不构成本轮 DDL 或实现测试证据。

## 8. 下一步

第 9 轮应针对本轮设计做反向约束审查：检查 MySQL 对复合外键/候选键的可表达性、外键索引前缀和长度、Candidate/Run/Obligation/Evidence 的循环依赖、CHECK 与 NULL 三值逻辑、历史版本默认标记、MySQL DDL 元数据锁风险，以及 Flyway 失败恢复策略。通过该轮后，再决定是否拆分正式 Migration 实施任务；本轮不直接实施 Migration。


## 9. DDL 草案一致性复核补充

在提交 ADR 设计后，对 Candidate 的复合候选键与外键列集合做了再次对照，补充了两个必须成对定义的约束：

1. Candidate → Validation Run 的候选键为 (write_intent_id, candidate_dataset_version_id, manifest_id)。
2. Candidate → Dataset Version 的候选键必须单独包含 Dataset 归属，即 (dataset_id, write_intent_id, manifest_id, candidate_dataset_version_id)，以匹配 Dataset Version 侧的复合 FK。不得把第 1 组较短候选键当作第 2 组外键的目标。

同时，Candidate 的 Contract 快照不能只分别引用 Intent 与 Contract Registry；Write Intent 需要新增覆盖完整 Contract Identity 和 output_schema_version 的唯一候选键，Candidate 再以相同列建立复合 FK，确保两处快照相等。ADR-0008 第 3.3.4.B 已同步修正。

本补充属于设计文本自检，不是 MySQL 实际建表或外键执行验证。
