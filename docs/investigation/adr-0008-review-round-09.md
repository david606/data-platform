# ADR-0008 第 9 轮审查：MySQL 复合约束可实现性与 DDL 反向审查

- 审查日期：2026-12-13
- 基线提交：第 8 轮最终 HEAD `9deb292d2b6d4e467663a6fbfafc57386b39b790`
- ADR 本轮修订：`b6896c23e34adb2754b79feb7a1fd0cad19f2f13`
- 范围：复合 FK NULL 旁路、Contract Digest 身份绑定、CHECK 三值逻辑、索引键长度、关系环、插入顺序、Evidence 集合门禁、Flyway 失败恢复。
- 性质：只读代码核验 + 设计文档修订；不代表真实 MySQL DDL 执行验证。

## 1. 结论

**发现 5 项实现阻断问题，ADR-0008 继续 Proposed；本轮不批准创建正式 Migration。**

第 8 轮 Schema 方案需要进一步强化：复合外键本身不能保证可空历史列在新流程中一定参与引用；Candidate 引用 Contract Registry 的版本主键也不足以证明 Digest Profile 和 Digest 值一致；CHECK 约束不能证明跨表 Evidence 完整性。

## 2. 本轮核验的代码事实

### 2.1 V1 Publication Control

文件：`services/platform-management/src/main/resources/db/migration/V1__create_dataset_publication_control_tables.sql`

确认：
- Write Intent 的 attempt_id 是现有 Worker 执行身份，fencing_token 为 BIGINT UNSIGNED。
- Manifest 表为 dataset_output_manifest，成员表为 dataset_manifest_object。
- Validation Run 已有 validation_run_id 主键、(write_intent_id, validation_run_id) 唯一键，并通过 (write_intent_id, manifest_id) 复合 FK 绑定 Manifest。
- Dataset Version 已有 (dataset_id, dataset_version_id)、(dataset_id, write_intent_id, dataset_version_id) 候选键。
- V1 已在建表后通过 ALTER TABLE 添加 Write Intent → Dataset Version / Validation Run 循环引用。
- V1 CHECK 用于同一行状态和计数约束；跨表发布门禁仍依赖事务服务。

### 2.2 V9 Contract Registry

文件：`services/platform-management/src/main/resources/db/migration/V9__create_dataset_read_contract_registry.sql`

Contract Version 主键为：
(dataset_id, contract_id, contract_version, schema_version)

同一行另存：
- digest_profile
- contract_digest
- canonical_content

因此仅引用上述主键，不能由数据库证明 Candidate 快照中的 digest_profile 和 contract_digest 与 Registry 对应版本相等。应增加包含 digest_profile、contract_digest 的候选唯一键，并由 Candidate 通过六列复合 FK 引用。

### 2.3 V10 历史兼容

文件：`services/platform-management/src/main/resources/db/migration/V10__add_dataset_read_contract_identity_to_publication.sql`

V10 对历史 Write Intent / Dataset Version 新增可空 Contract Identity 列，并明确保留历史 NULL。本轮设计必须继续尊重该兼容边界，不得猜测回填。

## 3. 发现与修正

| 编号 | 严重度 | 问题 | 修正/准入要求 |
|---|---|---|---|
| R9-01 | BLOCKER | 复合 FK 引用列可空时可能绕过父表匹配 | 增加非空模型 discriminator；新模型分支显式要求所有身份列 NOT NULL；历史行标记 Legacy |
| R9-02 | BLOCKER | Candidate 仅引用 Contract Registry 主键，不能证明 digestProfile/digest 一致 | Registry 增加六列候选唯一键；Candidate 以六列复合 FK 引用 |
| R9-03 | BLOCKER | CHECK UNKNOWN 不能作为可靠失败关闭；CHECK 不能验证跨表 Evidence 集合 | 可空字段显式 IS NULL/IS NOT NULL；Evidence 集合必须事务内逐条核验 |
| R9-04 | HIGH | Candidate / Dataset Version / Intent 新关系形成 FK 环，简单顺序建表/插入不可行 | 采用 Expand → 建 Candidate/Obligation/Run/Evidence → 最后补 Dataset Version FK；运行时按 Intent/Manifest/Candidate/Run/Evidence/Version 顺序建链并在事务尾更新 Intent |
| R9-05 | HIGH | Flyway Migration 失败不能假设所有 MySQL DDL 自动整体回滚 | 每个 Migration 设计失败检查点；核对 schema history + information_schema；禁止手工改 Flyway 历史表 |

## 4. MySQL 约束与索引审查

### 4.1 复合外键 NULL 语义

复合外键子端任一引用列为 NULL 时，数据库不要求找到父端匹配行。因此保留历史 NULL 的同时，不能让新模型身份列也以 NULL 进入外键路径。

建议：
- Write Intent 增加非空 contract_identity_model：LEGACY_UNRESOLVED / CONTRACT_IDENTITY_V1。
- Validation Run 增加非空 validation_model：LEGACY_GENERIC / UNIQUE_KEY_V1。
- 新模型分支的 CHECK 显式要求所有 Contract/Candidate/Manifest/Attempt/Digest 身份列 IS NOT NULL。
- Candidate 新记录所有身份列 NOT NULL。
- CHECK 对可空值不能仅写比较表达式；必须显式处理 NULL 分支。
- 对模型 discriminator 本身设置 NOT NULL，避免 discriminator 自身变成 NULL 绕过条件。

### 4.2 Contract 快照一致性

Registry 六列候选键：
(dataset_id, contract_id, contract_version, schema_version, digest_profile, contract_digest)

Candidate 必须以相同六列引用 Registry；Candidate 与 Intent 也必须通过相同完整 Contract Identity + output_schema_version 的复合 FK 绑定。仅由应用代码分别查询并比较不够。

### 4.3 索引长度与列顺序

目前候选设计中的主要标识列采用 ASCII，摘要为 BINARY(32)，估算复合键远低于 InnoDB 常见 3072-byte 索引键上限。但该估算不是实际 DDL 验证。实现前逐个候选键核对：
- 父端必须有列序一致的 PRIMARY KEY / UNIQUE KEY；
- 子端 FK 列序与父端索引列序完全匹配；
- 字符集、collation、长度和 signedness 完全一致；
- 不把 LONGTEXT canonical payload 放入索引；
- 检查 InnoDB 隐式 FK 索引与显式索引重复；
- 检查实际查询与父记录 RESTRICT 操作的锁定扫描。

### 4.4 CHECK 与跨表完整性

CHECK 可以验证同一行枚举、非负计数、状态与字段组合；不能证明：
- 每个 Obligation 恰有一条 Evidence；
- Evidence 全部 PASSED；
- Evidence 与当前 Run/attempt/Contract/Manifest 摘要完全一致；
- Publication 的逐键门禁完整。

Preparation 与 Pointer Commit 必须在事务内读取完整 Obligation 集合和 Evidence 集合，比较 ID 集合完全相等，并逐条检查 result、Candidate、Run、attempt 和全部摘要。只比较 obligation_count 与 passed_count 不足以证明集合相同。

### 4.5 FK 环与插入顺序

建表顺序建议：
1. 扩展 Intent/Run/Version 列和父端候选唯一键。
2. 创建 Candidate 并建立其对 Intent/Manifest/Contract Registry 的 FK。
3. 创建 Obligation。
4. 增加 Run → Candidate 复合 FK。
5. 创建 Evidence 并建立对 Run / Obligation 的复合 FK。
6. 最后 ALTER Dataset Version → Candidate FK。

运行时写入顺序建议：
1. 创建 Write Intent，expected_dataset_version_id 保持 NULL。
2. 注册 Manifest 和完整成员。
3. 创建 Candidate 和全部 Obligation。
4. 创建 Validation Run 并写入 Evidence。
5. Preparation 时创建正式 Dataset Version，ID 必须等于 Candidate ID。
6. 同一事务末尾更新 Intent 的 expected_dataset_version_id / selected_validation_run_id。

该顺序仍须以隔离 MySQL 的外键和事务集成测试确认。

### 4.6 Lease Recovery / 迟到 Worker

复合 FK 不能阻止旧 Worker 在 Recovery 后插入一条身份合法但时间上过期的 PASSED Evidence。写入 Evidence 必须同时核验当前 Run 的执行 token / generation，且在锁定 Run 后通过条件更新或受控存储过程写入。Recovery 终结旧 attempt 后，旧 token 永远不能通过。

## 5. 迁移与测试准入矩阵

| 测试 | 必须证明 |
|---|---|
| 空库安装 | 所有 Migration 顺序执行成功，FK 与索引真实创建 |
| 历史库升级 | V10 前后历史身份列保持 NULL，历史记录标记 Legacy |
| FK NULL 负向测试 | 新模型任一必需身份列为 NULL 时数据库拒绝 |
| Contract Digest 错配 | Candidate 的 digestProfile/digest 与 Registry 不同必须被拒绝 |
| Intent/Candidate 快照错配 | Contract Identity 或 outputSchemaVersion 不一致必须被拒绝 |
| Evidence 跨 Candidate | 复合 FK 拒绝 |
| Evidence 跨 attempt | 复合 FK / 唯一约束拒绝 |
| CHECK UNKNOWN | NULL 输入不会通过新模型的必需字段检查 |
| Evidence 集合漏项 | Preparation 和 Pointer Commit 拒绝 |
| Recovery 迟到写入 | 旧 token 无法提交 PASSED Evidence |
| 死锁重试 | 从事务起点重新读取状态，不复用旧快照 |
| Flyway 故障注入 | 每个 DDL 中断点可识别；不修改 schema history 手工修复 |

## 6. 当前状态与下一步

- ADR-0008：Proposed。
- ADR-0005、ADR-0007：状态不变。
- Doris POC Gate 0：BLOCKED。
- 只修改 ADR 与审查文档；没有创建 Migration、修改 Java 或运行 Build/Test。
- 未连接 MySQL/Doris，未执行生产操作。
- 第 9 轮仍未完成隔离 MySQL 8.0.46 实测，因此不能声称 DDL 已验证。

下一轮建议：第 10 轮将本轮发现拆成可实施的 Migration 设计包，逐个确定真实 SQL 列定义、候选键/FK 名称、CHECK 表达式、索引及 Flyway 分阶段文件边界；同时列出必须在隔离 MySQL 容器中执行的验证脚本。仍先做实现设计评审，不直接连接生产环境。
