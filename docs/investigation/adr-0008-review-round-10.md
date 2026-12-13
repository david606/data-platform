# ADR-0008 第 10 轮审查：Migration 实施设计包

- 审查日期：2026-12-13
- 基线分支：`architecture/data-write-publication-v1`
- 范围：将第 8/9 轮 Candidate、Obligation、Validation Run、Evidence 身份链转化为可评审的 MySQL 8.0.46 / InnoDB Migration 设计包。
- 文档性质：阶段评审记录（非权威）；ADR-0008 是该主题决策提议文档。
- 本轮方式：只读核验现有 Migration 与权威设计，补充拟议 DDL、Migration 分层、兼容/回滚和隔离数据库验收矩阵。
- 明确未执行：未创建正式 Flyway Migration；未修改 Java；未运行 Build/Test；未连接任何 MySQL/Doris；未执行生产 DDL、写入、清理或压测。

## 1. 结论

**结论：形成了可进入实现评审的 Migration 设计包，但仍不满足创建正式 Migration 的准入条件。ADR-0008 继续 Proposed。**

第 10 轮把第 9 轮发现的约束要求具体化为：
1. Contract Identity 扩展与 Legacy discriminator；
2. Candidate Identity 与 Contract Registry、Write Intent、Manifest 的完整复合引用；
3. 平台生成的 Obligation；
4. Validation Run 独立 attempt 身份与模型 discriminator；
5. Evidence 对 Run/attempt 和 Obligation 的双重复合引用；
6. Dataset Version 显式稳定分页能力状态及 Candidate 身份复用；
7. 分阶段 Flyway 顺序、双版本应用切换和回滚边界；
8. 必须在隔离 MySQL 8.0.46 执行的正向、负向、并发和故障注入验收。

当前仍有两项不能凭静态文档解决的前置工作：
- 必须核对当前分支全部 V2–V10 Migration 的真实内容、版本占用、已有列/索引/外键及 Flyway checksum。本轮逐字核验了 V1、V9、V10，但没有完整展开 V2–V8，因此下文 V11–V15 只是拟议版本号，不能直接据此落文件。
- 必须在隔离 MySQL 8.0.46 上执行完整 DDL 与故障恢复测试。静态语法审查、CI 文档构建或其他历史 Migration 的成功都不能替代本轮新增约束的真实验证。

## 2. 当前 Schema 事实基线

### 2.1 已核验 Migration

| Migration | 本轮核验到的事实 | 对新设计的影响 |
|---|---|---|
| V1 | Write Intent 使用 `write_intent_id`、`dataset_id`、`attempt_id`、`fencing_token`；Manifest 主表为 `dataset_output_manifest`，成员表为 `dataset_manifest_object`；Validation Run 有 `validation_run_id`、`write_intent_id`、`manifest_id`；Dataset Version 有 dataset / intent / manifest 身份及复合候选键 | 不得复用 Write Intent 的 `attempt_id` 作为验证 attempt；Candidate/Run/Version 外键必须与现有列顺序、类型匹配 |
| V9 | Contract Registry 主表为 `dataset_read_contract`；版本表为 `dataset_read_contract_version`；版本 PK 为 (dataset_id, contract_id, contract_version, schema_version)，另有 digest_profile、contract_digest、canonical_content | Candidate 必须增加六列复合引用，不能只引用四列 PK |
| V10 | Write Intent 新增可空 `contract_digest`；Dataset Version 新增可空 `contract_id`、`contract_digest`；历史值明确保持 NULL | 新流程要增加 Contract schemaVersion/digestProfile 和模型 discriminator；不得推测回填历史值 |

### 2.2 不得混淆的身份

- `dataset_write_intent.attempt_id`：现有 Worker 执行 Attempt。
- `validation_attempt_id`：本 ADR 新增的 Validation Run 执行尝试身份。
- Contract `schema_version)：Contract Registry 的契约 Schema 版本。
- `output_schema_version)：Write Intent 输出数据 Schema 版本。
- `manifest_schema_version)：Manifest 正文格式版本。
- `dataset_version_id)：正式 Dataset Version 身份；新流程必须复用预先持久化的 Candidate ID。

任何字段复用都将使历史兼容和摘要身份无法可靠判别。

## 3. 拟议 Migration 拆分

以下文件名以当前已知 V10 为前提，**仅为候选命名**。正式创建前必须从仓库完整迁移目录确认最大版本号、命名约定和是否存在尚未检查的版本。

| 候选版本 | 候选文件名 | 主要变更 | 失败恢复检查点 |
|---|---|---|---|
| V11 | `V11__expand_contract_identity_for_unique_key_validation.sql` | Write Intent 增加 Contract schemaVersion/digestProfile/model；Contract Registry 增加六列唯一键；Write Intent 增加完整快照候选键 | 检查新增列、CHECK、UK 是否部分存在；核对 Flyway history 与 information_schema |
| V12 | `V12__create_dataset_version_candidate_and_obligations.sql` | 创建 Candidate Identity 与平台生成 Obligation 表；添加 Candidate → Intent/Manifest/Contract Registry 复合 FK | 分别检查表、索引、FK 是否已创建；不得直接删除有业务行的表 |
| V13 | `V13__bind_validation_runs_and_create_unique_key_evidence.sql` | Validation Run 增加 validation_model、candidate/attempt/摘要字段；创建 Evidence 表及双重复合 FK | 检查 Run 新列/索引/CHECK 与 Evidence 表/UK/FK 的实际状态 |
| V14 | `V14__bind_dataset_versions_to_candidate_identity.sql` | Dataset Version 增加 stable_pagination_status；添加 Dataset Version → Candidate 复合 FK | 检查历史默认值、状态分布、FK 和索引；确认无误后才部署新应用 |
| V15（条件项） | `V15__protect_unique_key_evidence_immutability.sql` | 仅当权限模型评审确定需要触发器时，增加 Evidence/Obligation/Candidate 的不可变保护 | 触发器逐个核对；不得假设运行账号权限已经最小化 |

V15 不应为了“表面完整”而预先创建。优先确认 Migration 身份与 Runtime 身份分离、运行账号仅有必要 SELECT/INSERT 权限且无 UPDATE/DELETE；若权限模型已足以保护不可变数据，应避免额外触发器。若当前开发账号仍有 Schema 级全权限，则不能声称数据库已具备不可变保护。

## 4. 逐表拟议字段与约束

本节是 DDL 设计规格，不是可直接执行的最终 SQL。所有 FK 两端必须逐列相同：SQL 类型、长度、字符集、collation、signedness 和列顺序。所有标识列延续现有 VARCHAR + ASCII/ASCII_BIN 约定，摘要使用 BINARY(32)，时间使用 DATETIME(6)。

### 4.1 Write Intent 扩展

拟增加：

| 列 | 类型 | NULL / 默认 | 说明 |
|---|---|---|---|
| contract_schema_version | VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin | NULL | Contract Registry schema_version；不可用 output_schema_version 替代 |
| contract_digest_profile | VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin | NULL | Contract Digest 规范化 Profile |
| contract_identity_model | VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin | NOT NULL DEFAULT 'LEGACY_UNRESOLVED' | 区分历史身份与新身份 |

保留 V10 的 `contract_digest BINARY(32) NULL`，不重复创建。

CHECK 必须采用确定的 NULL 谓词，建议逻辑表达式：

```sql
CHECK (
  (
    contract_identity_model = 'LEGACY_UNRESOLVED'
    AND contract_schema_version IS NULL
    AND contract_digest_profile IS NULL
    AND contract_digest IS NULL
  )
  OR
  (
    contract_identity_model = 'CONTRACT_IDENTITY_V1'
    AND contract_schema_version IS NOT NULL
    AND contract_digest_profile IS NOT NULL
    AND CHAR_LENGTH(contract_digest_profile) > 0
    AND contract_digest IS NOT NULL
  )
)
```

该表达式仅用于说明 discriminator 分支的同一行约束；实际 Migration 必须确认 MySQL 8.0.46 的 CHECK 行为与现有列默认值。discriminator 本身 NOT NULL。禁止只写 `contract_digest_profile <> ''` 之类在 NULL 时会产生 UNKNOWN 的表达式。

增加候选唯一键，列顺序固定为：

`(dataset_id, write_intent_id, contract_id, contract_version, contract_schema_version, contract_digest_profile, contract_digest, output_schema_version)`

Candidate 以相同列顺序引用该键，确保 Candidate 和 Intent 快照一致。该键包含既有非空字段和新模型必需字段；历史记录中的新列为 NULL，不会被新 Candidate 引用。真实 DDL 前仍需核验 MySQL 对唯一索引中 NULL 的行为及候选键是否被其他索引覆盖。

### 4.2 Contract Registry 扩展

在 `dataset_read_contract_version` 增加唯一候选键：

`(dataset_id, contract_id, contract_version, schema_version, digest_profile, contract_digest)`

列均沿用现有定义：
- dataset_id / contract_id：VARCHAR(64) ASCII/ASCII_BIN；
- contract_version / schema_version：VARCHAR(128) ASCII/ASCII_BIN；
- digest_profile：VARCHAR(64) ASCII/ASCII_BIN；
- contract_digest：BINARY(32)。

Candidate 必须以六列复合 FK 引用该唯一键。不能把 canonical_content LONGTEXT 放进索引，也不能只靠应用层先读 Registry 再比较 digest。

### 4.3 Candidate Identity 表

候选表名：`dataset_version_candidate`。

| 列 | 类型 | NULL | 说明 |
|---|---|---|---|
| candidate_dataset_version_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | 最终 Dataset Version ID，主键 |
| dataset_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | Dataset 身份 |
| write_intent_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | 唯一 Intent |
| manifest_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | 固定 Manifest |
| contract_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | Contract ID |
| contract_version | VARCHAR(128) ASCII/ASCII_BIN | NOT NULL | Contract 版本 |
| contract_schema_version | VARCHAR(128) ASCII/ASCII_BIN | NOT NULL | Contract schemaVersion |
| contract_digest_profile | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | Digest Profile |
| contract_digest | BINARY(32) | NOT NULL | Contract Digest |
| output_schema_version | VARCHAR(128) ASCII/ASCII_BIN | NOT NULL | 输出 Schema 版本 |
| manifest_schema_version | VARCHAR(128) ASCII/ASCII_BIN | NOT NULL | Manifest 格式版本 |
| manifest_digest | BINARY(32) | NOT NULL | Manifest Digest |
| member_set_digest_profile | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | 成员集合摘要规范 |
| member_set_digest | BINARY(32) | NOT NULL | 完整成员集合摘要 |
| candidate_identity_digest_profile | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | Candidate 身份摘要规范 |
| candidate_identity_digest | BINARY(32) | NOT NULL | Candidate 身份摘要 |
| obligation_set_digest_profile | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | Obligation 集合摘要规范 |
| obligation_set_digest | BINARY(32) | NOT NULL | Obligation 集合摘要 |
| created_at | DATETIME(6) | NOT NULL | 创建时间 |

约束建议：
- PK `(candidate_dataset_version_id)`；
- UQ `(write_intent_id)`：一个 Intent 只有一个 Candidate；
- UQ `(write_intent_id, candidate_dataset_version_id, manifest_id)`：供 Validation Run 引用；
- UQ `(dataset_id, write_intent_id, manifest_id, candidate_dataset_version_id)`：供 Dataset Version 引用；
- FK `(dataset_id, write_intent_id, contract_id, contract_version, contract_schema_version, contract_digest_profile, contract_digest, output_schema_version)` → Write Intent 同序候选键；
- FK `(write_intent_id, manifest_id)` → Manifest；
- FK `(dataset_id, contract_id, contract_version, contract_schema_version, contract_digest_profile, contract_digest)` → Contract Registry 六列候选键。

Candidate 创建后身份字段不可更新/删除。候选记录不新增独立状态机；阶段状态仍由 Intent、Validation Run 和 Publication 表达。

### 4.4 Obligation 表

表名：`dataset_unique_key_validation_obligation`。

| 列 | 类型 | NULL | 说明 |
|---|---|---|---|
| obligation_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | 主键 |
| candidate_dataset_version_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | Candidate |
| logical_object_id | VARCHAR(128) ASCII/ASCII_BIN | NOT NULL | 逻辑对象 |
| key_id | VARCHAR(128) ASCII/ASCII_BIN | NOT NULL | 契约内唯一键 ID |
| field_ids_canonical | LONGTEXT utf8mb4/utf8mb4_bin | NOT NULL | 保留 Contract 声明顺序的规范化字段 ID 列表 |
| scope | VARCHAR(32) ASCII/ASCII_BIN | NOT NULL | V1 固定 LOGICAL_OBJECT |
| null_policy | VARCHAR(32) ASCII/ASCII_BIN | NOT NULL | V1 固定 REJECT_NULL |
| comparison_profile | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | 比较语义版本 |
| contract_digest | BINARY(32) | NOT NULL | 来源 Contract |
| obligation_definition_digest | BINARY(32) | NOT NULL | 本义务定义摘要 |
| rule_version | VARCHAR(128) ASCII/ASCII_BIN | NOT NULL | 唯一性规则版本 |
| validator_version | VARCHAR(128) ASCII/ASCII_BIN | NOT NULL | 验证器版本 |
| created_at | DATETIME(6) | NOT NULL | 创建时间 |

约束：
- PK `(obligation_id)`；
- UQ `(candidate_dataset_version_id, logical_object_id, key_id)`；
- UQ `(candidate_dataset_version_id, obligation_id)`；
- FK `candidate_dataset_version_id` → Candidate。
- field_ids_canonical 不建立前缀唯一索引；声明顺序由规范化摘要保护。
- Obligation 创建后不可修改/删除。无必需 unique key 时允许零行，但必须产生确定的空集合摘要；空集合绝不表示稳定分页 VERIFIED。

### 4.5 Validation Run 扩展

现有 Run 的 `attempt_id` 不得重用。拟新增：

| 列 | 类型 | NULL / 默认 | 说明 |
|---|---|---|---|
| validation_model | VARCHAR(32) ASCII/ASCII_BIN | NOT NULL DEFAULT 'LEGACY_GENERIC' | Legacy / 新唯一键模型 discriminator |
| candidate_dataset_version_id | VARCHAR(64) ASCII/ASCII_BIN | NULL | 新模型 Candidate |
| validation_attempt_id | VARCHAR(64) ASCII/ASCII_BIN | NULL | 独立验证 attempt |
| candidate_identity_digest | BINARY(32) | NULL | Candidate 摘要 |
| contract_schema_version | VARCHAR(128) ASCII/ASCII_BIN | NULL | Contract schemaVersion |
| contract_digest_profile | VARCHAR(64) ASCII/ASCII_BIN | NULL | Contract Digest Profile |
| contract_digest | BINARY(32) | NULL | Contract Digest |
| manifest_schema_version | VARCHAR(128) ASCII/ASCII_BIN | NULL | Manifest 格式版本 |
| member_set_digest | BINARY(32) | NULL | 成员集合摘要 |
| obligation_set_digest | BINARY(32) | NULL | Obligation 集合摘要 |
| rule_set_definition_digest | BINARY(32) | NULL | 固定 Rule Set 定义摘要 |

新模型 CHECK 的逻辑必须显式分支：
- LEGACY_GENERIC：所有新增身份字段 IS NULL；
- UNIQUE_KEY_V1：所有新增身份字段 IS NOT NULL，且 digest/profile 等必需值非空。

拟增加：
- UQ `(validation_attempt_id)`，允许历史 NULL；
- UQ `(validation_run_id, candidate_dataset_version_id, validation_attempt_id)`；
- FK `(write_intent_id, candidate_dataset_version_id, manifest_id)` → Candidate 的对应三列候选键。

**执行 fencing 字段必须复用当前 Validation Run 实际存在的租约/执行令牌机制。** 本轮没有完整核对 V2–V8，因此不虚构其现有列名；若当前 Run 没有可用于阻止迟到 Worker 的单调 generation/token，则必须在正式 DDL 前补充独立的 `validation_execution_generation BIGINT UNSIGNED NOT NULL` 设计，并让 Evidence 写入事务校验该值。不能把 Write Intent 的 Worker `attempt_id` 当作验证 fencing token。

### 4.6 Evidence 表

表名：`dataset_unique_key_validation_evidence`。

| 列 | 类型 | NULL | 说明 |
|---|---|---|---|
| evidence_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | 主键 |
| validation_run_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | Run |
| candidate_dataset_version_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | Candidate |
| validation_attempt_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | 独立 attempt |
| obligation_id | VARCHAR(64) ASCII/ASCII_BIN | NOT NULL | 平台生成义务 |
| result | VARCHAR(24) ASCII/ASCII_BIN | NOT NULL | PASSED / FAILED / INDETERMINATE |
| candidate_identity_digest | BINARY(32) | NOT NULL | Candidate 摘要 |
| contract_digest | BINARY(32) | NOT NULL | Contract 摘要 |
| manifest_digest | BINARY(32) | NOT NULL | Manifest 摘要 |
| member_set_digest | BINARY(32) | NOT NULL | 成员集合摘要 |
| obligation_set_digest | BINARY(32) | NOT NULL | 义务集合摘要 |
| expected_member_count | INT UNSIGNED | NOT NULL | 预期成员数 |
| scanned_member_count | INT UNSIGNED | NOT NULL | 实际完整扫描成员数 |
| scanned_row_count | BIGINT UNSIGNED | NOT NULL | 扫描行数 |
| duplicate_key_count | BIGINT UNSIGNED | NOT NULL | 重复键计数 |
| null_key_count | BIGINT UNSIGNED | NOT NULL | NULL 键计数 |
| type_error_count | BIGINT UNSIGNED | NOT NULL | 类型/精度错误计数 |
| coverage_digest | BINARY(32) | NOT NULL | 扫描覆盖摘要 |
| result_digest | BINARY(32) | NOT NULL | 最终结果摘要 |
| started_at | DATETIME(6) | NOT NULL | 开始时间 |
| completed_at | DATETIME(6) | NOT NULL | 完成时间 |
| created_at | DATETIME(6) | NOT NULL | 持久化时间 |

约束：
- PK `(evidence_id)`；
- UQ `(validation_run_id, obligation_id)`：同一 Run/义务最多一条最终权威证据；
- FK `(validation_run_id, candidate_dataset_version_id, validation_attempt_id)` → Run 三列候选键；
- FK `(candidate_dataset_version_id, obligation_id)` → Obligation 两列候选键；
- CHECK 限制 result 枚举；PASSED 分支显式要求 `scanned_member_count = expected_member_count` 且 duplicate/null/type error 计数为 0。
- 证据只追加，不更新覆盖。INDETERMINATE 的扫描不完整情况必须按确定规则记录，不能伪造扫描数量或 coverage digest。

数据库约束只保证身份关联和重复约束，不能证明 obligation 集合完整。Preparation 与 Pointer Commit 必须在事务内比较 obligation ID 集合和当前 Run/attempt 的 evidence obligation ID 集合完全相等，并逐行核验所有身份摘要和 PASSED 状态。

### 4.7 Dataset Version 扩展

拟新增：
- `stable_pagination_status VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'LEGACY_UNVERIFIED'`；
- 允许值：LEGACY_UNVERIFIED、NOT_ELIGIBLE、VERIFIED；
- 历史行保留 LEGACY_UNVERIFIED；新模型无必需 unique key 的版本为 NOT_ELIGIBLE；只有全部必需 Obligation 在选定 Run/attempt 中拥有匹配 PASSED Evidence 才能标记 VERIFIED。
- FK `(dataset_id, write_intent_id, manifest_id, dataset_version_id)` → Candidate 对应四列候选键，确保 Dataset Version 复用 Candidate ID。
- CHECK 对枚举做限制；若 VERIFIED 还要求本行 selected candidate/validation identity，则相关列必须显式 IS NOT NULL。跨表 Evidence 完整性仍由事务裁决，不能放进 CHECK。

Query 只能对 VERIFIED 的 Dataset Version 启用稳定分页。LEGACY_UNVERIFIED 和 NOT_ELIGIBLE 均不能签发稳定分页会话。

## 5. Migration 执行顺序与关系环

### 5.1 DDL 顺序

1. 扩展 Write Intent 与 Contract Registry，先创建完整身份候选唯一键。
2. 创建 Candidate，并建立 Candidate → Intent、Manifest、Contract Registry 复合 FK。
3. 创建 Obligation，并建立 Candidate FK。
4. 扩展 Validation Run，建立 Run → Candidate 复合 FK。
5. 创建 Evidence，建立 Evidence → Run 和 Evidence → Obligation 两条复合 FK。
6. 最后扩展 Dataset Version 并建立 Dataset Version → Candidate 复合 FK。
7. 若最终选择触发器，再独立迁移创建触发器；否则以 Runtime 最小权限保护不可变数据。

Candidate / Intent / Dataset Version 的引用环不要求关闭 FK。插入顺序必须是：
1. 创建 Intent，expected_dataset_version_id 保持 NULL；
2. 登记 Manifest 主记录和全部成员；
3. 创建 Candidate 与全部 Obligation；
4. 创建 Validation Run 并写入本 attempt 的最终 Evidence；
5. Preparation 创建 Dataset Version，ID 必须等于 Candidate ID；
6. 同一事务末尾更新 Intent 的 expected_dataset_version_id / selected_validation_run_id。

所有 FK 均为立即约束时，上述顺序必须通过真实 MySQL 集成测试证明；不得依赖数据库默认延迟约束。

### 5.2 DDL 非事务性与 Flyway 恢复

MySQL DDL 可能隐式提交。不得假设一个 Migration 文件中多条 ALTER/CREATE 会整体回滚。每个阶段至少记录：
- Flyway schema history 中该版本是否成功记录；
- information_schema.tables 中目标表是否存在；
- information_schema.columns 中列定义是否完整；
- information_schema.statistics 中索引列顺序是否正确；
- information_schema.referential_constraints / key_column_usage 中 FK 是否完整；
- information_schema.check_constraints 中 CHECK 表达式是否存在；
- information_schema.triggers 中触发器是否完整（仅当采用触发器）。

若失败后出现部分 DDL，禁止手工修改 Flyway history 或直接删除生产对象。先冻结后续迁移，保留现场，按已提交 DDL 清单判断是修复后前向重试还是创建新的修复 Migration。正式恢复手册必须与真实故障注入结果一致。

## 6. 新旧应用兼容、开关与回滚

| 阶段 | Schema | 应用与开关 | 写入约束 |
|---|---|---|---|
| Expand | 仅新增列/表/索引/FK；历史值保留 NULL | 旧应用继续运行；新代码部署但功能关闭 | 旧流程不得写入 UNIQUE_KEY_V1 |
| Compatible Deploy | 新旧数据模型并存 | 所有实例均能识别 discriminator；读取 Legacy 和新模型；功能关闭 | 滚动升级期间禁止新模型写入，直到确认没有旧写入实例 |
| Enable | 新模型结构完整 | 显式 feature flag 开启 | 新 Intent 必须固定完整 Contract Identity、Candidate、Obligation |
| Enforce | Preparation/Pointer Commit 双重门禁上线 | 查询只接受 VERIFIED | 不允许旧写入实例继续运行 |
| Rollback before new writes | 扩展 Schema 保留 | 可关闭开关并回退兼容应用 | 不删除扩展表/列 |
| Rollback after new writes | 扩展 Schema 和新数据保留 | 禁止回退到不理解新模型的旧写入应用；关闭入口并前向修复 | 不得把新模型降级成 Legacy，不得重算历史 Digest |

功能开关不能作为数据完整性唯一保障。数据库约束和事务门禁必须对所有新模型写入持续生效；开关只控制入口启用时机。

## 7. 隔离 MySQL 8.0.46 验收矩阵

以下均为必须执行、尚未执行的测试。

| ID | 场景 | 必须证明 |
|---|---|---|
| M10-01 | 空库完整安装 | V1 至新增版本全部顺序成功；表、列、索引、FK、CHECK 与预期一致 |
| M10-02 | 从 V10 历史库升级 | 历史 Intent/Run/Version 保留；新身份字段按 Legacy 规则为 NULL/默认值；历史业务数据不变 |
| M10-03 | 历史 Contract 不可解析 | 不猜测 schemaVersion/digestProfile；保持 Legacy，不能进入新 Candidate |
| M10-04 | Contract 六列 FK | digestProfile 或 digest 任一不匹配时 Candidate 插入失败 |
| M10-05 | Intent 快照 FK | Contract Identity 或 outputSchemaVersion 不匹配时 Candidate 插入失败 |
| M10-06 | FK NULL 旁路 | 新 discriminator 下任一必需身份列 NULL 时 CHECK 拒绝；不能借复合 FK 的 NULL 语义绕过 |
| M10-07 | CHECK UNKNOWN | 对所有 nullable 列分别注入 NULL；新模型 CHECK 结果必须明确拒绝，不依赖 UNKNOWN |
| M10-08 | Candidate 幂等 | 同一 Intent 并发创建只产生一个 Candidate；不同输入不能复用 |
| M10-09 | Obligation 身份 | 同 Candidate 重复 logicalObjectId/keyId 被唯一键拒绝；字段顺序变化导致定义摘要变化 |
| M10-10 | Evidence 跨 Candidate | Run FK 与 Obligation FK 共同拒绝跨 Candidate Evidence |
| M10-11 | Evidence 跨 attempt | 不能把旧 attempt Evidence 写入新 Run；同 Run/obligation 重复最终证据被拒绝 |
| M10-12 | Evidence 集合漏项/多项 | Preparation 和 Pointer Commit 比较 ID 集合，缺失、额外、重复、错序身份均拒绝 |
| M10-13 | PASSED 计数不一致 | 任意重复/NULL/类型错误计数非零或成员扫描不完整时不能 PASSED |
| M10-14 | Lease Recovery 迟到 Worker | Recovery 终结旧 generation 后，旧 Worker 无法写入权威 PASSED Evidence |
| M10-15 | Completion vs Recovery | 同一 Run 并发终结只有一个事务胜出；失败方重读状态并失败关闭 |
| M10-16 | Preparation vs Pointer Commit | 锁顺序一致；并发事务无部分提交；死锁重试从事务起点重新读取 |
| M10-17 | Candidate → Dataset Version | Dataset Version ID 不等于 Candidate ID 时 FK 拒绝 |
| M10-18 | 历史稳定分页状态 | 历史行均为 LEGACY_UNVERIFIED，不得意外成为 VERIFIED |
| M10-19 | Flyway 中断点 | 在每个 DDL 语句后注入失败，恢复手册能根据 history/information_schema 判别状态 |
| M10-20 | 索引长度/执行计划 | 全部复合键小于目标 MySQL 索引限制；FK 查询、Preparation 对账和父行 RESTRICT 使用预期索引 |
| M10-21 | 元数据锁 | 在代表性并发读写下测量 ALTER TABLE 等待；明确部署窗口与锁等待阈值 |
| M10-22 | 双版本滚动升级 | 新旧应用共存期间功能关闭；新模型开启前确认旧写入实例已退出 |
| M10-23 | 新模型回滚边界 | 写入新格式数据后旧应用不能作为回滚目标；只允许关闭入口并前向修复 |

必须同时保存 Migration 日志、information_schema 结构快照、测试结果和隔离实例版本信息，形成可复核证据。仅有 SQL 文件或 CI 编译成功不算 DDL 验收。

## 8. 第 10 轮问题清单

| 编号 | 严重度 | 问题 | 准入要求 |
|---|---|---|---|
| R10-01 | BLOCKER | 未完整核验 V2–V8 与当前最高 Migration 版本 | 枚举全部迁移文件并逐个检查列/索引/FK/触发器/版本占用 |
| R10-02 | BLOCKER | Validation Run 当前执行租约/fencing 列尚未在本轮完整核验 | 从现有 Migration 和 Java 实现确认可复用令牌；缺失则单独设计 generation |
| R10-03 | BLOCKER | 候选 DDL 尚未在 MySQL 8.0.46 执行 | 完成 M10-01 至 M10-23 的适用测试 |
| R10-04 | HIGH | 不可变性依赖 Runtime 权限或触发器，但当前实际账号授权边界未核验 | 明确 Migration/Runtime 账号与触发器策略 |
| R10-05 | HIGH | Candidate 身份摘要与 member/obligation 摘要的 canonical profile 仍需精确规范化 | 为字段顺序、NULL、空集合、字符串编码和摘要版本提供固定测试向量 |
| R10-06 | HIGH | 新旧应用混跑和 feature flag 的部署操作尚无自动化保护 | 增加启动兼容检查、开关前置条件和滚动升级演练 |

## 9. 状态与边界

- ADR-0008：Proposed，未批准。
- ADR-0005、ADR-0007：保持 Proposed。
- Doris POC Gate 0：BLOCKED。
- 本轮仅形成设计评审材料；没有创建 Migration、修改 Java 或修改数据库。
- 未运行 Build/Test；没有可报告的本地或 CI 测试通过结果。
- 未连接 MySQL/Doris；不构成真实 DDL、锁行为、执行计划或生产能力证据。

## 10. 下一步

第 11 轮先完成 R10-01 / R10-02 的真实仓库核验：枚举 V1–V10 全部 Migration，确认 Validation Run 当前租约/执行令牌与 Completion/Recovery 实现，修正本设计包中的字段和约束映射。之后才可冻结候选 DDL，并安排隔离 MySQL 8.0.46 验证；在该验证通过及用户明确要求前，不创建正式 Flyway Migration。
