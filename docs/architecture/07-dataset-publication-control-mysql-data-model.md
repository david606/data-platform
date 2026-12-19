# Dataset Publication Control MySQL 数据模型详细设计 V1.3

> 文档类型：架构数据模型设计提议  
> 状态：Proposed（数据模型与 ADR-0005 尚未冻结）；工程实现：九张核心表及部分事务服务已实现并经 CI 真实 MySQL 测试  
> 适用工程：david606/data-platform  
> 目标数据库：MySQL 8.0.46 / InnoDB  
> 上位依据：[Dataset Publication Control 接口与状态机契约](06-dataset-publication-control-contract.md)、[数据写入与数据集发布架构专项](05-data-write-and-publication.md)  
> 相关决策：[ADR-0004](../decisions/ADR-0004-task-execution-authority-and-result-fencing.md)、[ADR-0005](../decisions/ADR-0005-dataset-write-and-publication-protocol.md)

本文定义九张核心表的 MySQL 关系模型。字段、索引、约束和事务仍须以实际 Flyway Migration 与集成测试为准；当前分支已提交 `V1__create_dataset_publication_control_tables.sql`，并通过 CI 中真实 MySQL 的 Publication/Validation 集成测试验证相关路径，但这不代表数据模型已正式冻结、ADR-0005 已批准或 Doris 物理发布已验收。Write Intent 状态集合、迁移顺序与 reason code 以接口契约第 3.1、3.1.1 节为唯一权威；本文只说明状态字段持久化、事务和审计写入，不另行定义第二套状态机。

## 1. 设计目标与边界

### 1.1 目标

1. 以 MySQL 作为 Dataset Publication Control 的唯一发布控制权威。
2. 用数据库唯一约束、外键、行锁和条件更新保护幂等、身份绑定及 Pointer CAS。
3. 将候选物理数据准备/验证与控制面发布事务分离。
4. 保留不可变 Manifest、Dataset Version、Publication 和追加式状态审计。
5. 支持发布、回滚、重复请求、并发发布和进程崩溃后的事实恢复。
6. 维持 U03 Platform Management 内独立模块边界，不与 Metadata、Task Control 或 Data Service 共享 Repository/直接写表。

### 1.2 核心不变量

- 一个 Dataset 只有一行 Published Pointer；未发布时 current_dataset_version_id、current_publication_id 为空且 pointer_revision=0。
- 一个 Dataset + Task + Attempt 只允许一个 Write Intent。该唯一性永久保留；终态 Intent 不释放执行身份。重新执行必须使用新的 Attempt。
- 一个调用方作用域 + Idempotency Key 只绑定一个 Intent 和一个 Request Hash。
- 一个 Intent 只能登记一个 Manifest；Manifest 及其对象清单登记后不可修改。
- 一个 Dataset Version 只能由一个 Write Intent 创建；版本身份和 Manifest 关联不可替换。
- 同一 Publication ID 只能绑定一个请求摘要。
- Pointer、Publication COMMITTED、Intent PUBLISHED 和对应审计记录必须在同一 MySQL 本地事务提交。
- MySQL 与 Doris 不构成分布式事务；Doris 对象必须先准备完成并满足不可变/版本隔离条件。

### 1.3 不在本文范围

不定义 Doris 表/分区布局、Doris 原子操作、数据质量规则内容、Task Control 状态机、跨 Dataset 原子快照、对象存储产品、保留期限的具体数值，也不批准 ADR-0005。

## 2. 数据库技术基线

| 项目 | 提议基线 | 说明 |
|---|---|---|
| MySQL | 8.0.46 | 与当前 Compose 工程配置一致；部署升级需重新验证 |
| Engine | InnoDB | 事务、行锁、外键 |
| 字符集 | utf8mb4 | 人类可读文本字段 |
| ID/枚举字符集 | ascii / ascii_bin | 标识符与状态区分大小写，避免默认 collation 造成等值语义漂移 |
| 时间 | DATETIME(6)，UTC | DATETIME 不携带时区；连接会话必须设为 UTC，服务端生成时间 |
| ID 格式 | VARCHAR(64) ASCII | 作为平台不透明 ID；不擅自冻结 UUID 版本或编码。若平台统一 ID 规范最终确认 UUID，可在 DDL 冻结前评估 BINARY(16) |
| SHA-256 摘要 | BINARY(32) | 存原始 32 字节摘要，不存 64 字符十六进制文本 |
| Revision / fencing token | BIGINT UNSIGNED | 单调递增；应用检测上限，禁止溢出回绕 |
| JSON | 非默认 | 可查询的身份、状态、版本、摘要必须独立列；首期不以 JSON 承载关键约束字段 |
| 删除策略 | 控制记录默认不物理删除 | 使用状态与保留策略治理；审计与版本关系采用 RESTRICT |

### 2.1 通用列约定

- 主键和外部稳定 ID 使用 VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin。
- 版本、规则 ID、对象 Key、调用方作用域使用明确长度的 ASCII 列，并采用 ascii_bin；面向用户的诊断文本使用 utf8mb4。
- 摘要列使用 BINARY(32)，算法首期固定 SHA-256；若未来更换算法，应新增算法标识/版本，不能静默改变同一列语义。
- 时间列统一 DATETIME(6)，由服务端写入；连接会话执行 SET time_zone = '+00:00'。禁止依赖数据库主机本地时区。
- 状态列使用 VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin，由应用状态机校验；MySQL CHECK 作为第二道防线，不能替代迁移兼容策略。
- 所有业务表显式指定 InnoDB、utf8mb4；索引列长度应在目标字符集下核算。

## 3. ER 关系

~~~mermaid
erDiagram
    DATASET_WRITE_INTENT ||--o| DATASET_OUTPUT_MANIFEST : registers
    DATASET_OUTPUT_MANIFEST ||--|{ DATASET_MANIFEST_OBJECT : contains
    DATASET_WRITE_INTENT ||--o{ DATASET_VALIDATION_RUN : validates
    DATASET_VALIDATION_RUN ||--o{ DATASET_VALIDATION_RULE_RESULT : has
    DATASET_WRITE_INTENT ||--o| DATASET_VERSION : creates
    DATASET_VERSION ||--o{ DATASET_PUBLICATION : targeted_by
    DATASET_WRITE_INTENT ||--o| DATASET_PUBLICATION : publishes
    DATASET_PUBLISHED_POINTER }o--o| DATASET_VERSION : points_to
    DATASET_PUBLISHED_POINTER }o--o| DATASET_PUBLICATION : via
    DATASET_WRITE_INTENT ||--o{ DATASET_PUBLICATION_STATE_TRANSITION : audited
    DATASET_PUBLICATION ||--o{ DATASET_PUBLICATION_STATE_TRANSITION : audited
~~~

说明：
- ER 图表达逻辑关系；实际 DDL 使用同一 Schema 内复合外键确保 Dataset 归属一致。
- Pointer 每个 Dataset 一行，初始行在 Dataset 发布能力启用时创建；当前版本/Publication 可空。
- 状态审计采用 aggregate_type + aggregate_id 多态关联，不对 Intent/Publication 建立多态外键；由同事务写入及业务校验维护。
- Dataset 目录由 Metadata 所有，Task/Attempt 由 Task Control 所有，二者均不建立跨 Schema 外键。

## 4. 九张表详细定义

以下列名和长度是 V1.0 设计建议。正式 DDL 前须与平台 ID 规范、接口 JSON Schema 和现有命名规范交叉核对。

### 4.1 dataset_write_intent

用途：登记一次 Dataset 写入工作流，固定执行身份、幂等请求、预期 Pointer 和状态。

| 字段 | 类型 | NULL / 默认 | 约束/索引 | 说明 |
|---|---|---|---|---|
| write_intent_id | VARCHAR(64) ASCII | NOT NULL | PK | 平台生成 ID |
| dataset_id | VARCHAR(64) ASCII | NOT NULL | UQ/IDX | Metadata Dataset 外部引用 |
| task_id | VARCHAR(64) ASCII | NOT NULL | UQ | Task Control 身份快照 |
| attempt_id | VARCHAR(64) ASCII | NOT NULL | UQ | Attempt 身份快照 |
| fencing_token | BIGINT UNSIGNED | NOT NULL | CHECK > 0 | Task Control 授予的执行栅栏令牌 |
| caller_scope | VARCHAR(128) ASCII | NOT NULL | UQ | 调用方/租户/客户端作用域，必须规范化且非空 |
| idempotency_key | VARCHAR(128) ASCII | NOT NULL | UQ | 调用方稳定幂等键 |
| request_hash | BINARY(32) | NOT NULL | — | 规范化创建请求 SHA-256 |
| pipeline_id | VARCHAR(64) ASCII | NOT NULL | — | 固定 Pipeline 身份 |
| pipeline_version | VARCHAR(128) ASCII | NOT NULL | — | 不可变 Pipeline 版本 |
| input_manifest_ref | VARCHAR(512) ASCII | NOT NULL | — | 不可变输入清单受控引用 |
| input_manifest_digest | BINARY(32) | NOT NULL | — | 输入清单摘要 |
| contract_id | VARCHAR(64) ASCII | NOT NULL | — | Dataset Contract 身份 |
| contract_version | VARCHAR(128) ASCII | NOT NULL | — | 固定 Contract 版本 |
| output_schema_version | VARCHAR(128) ASCII | NOT NULL | — | 输出 Schema 版本 |
| expected_pointer_revision | BIGINT UNSIGNED | NOT NULL | IDX | 创建时固定 Pointer Revision |
| expected_dataset_version_id | VARCHAR(64) ASCII | NULL | FK复合 | 创建时 Pointer 指向版本；初始发布为 NULL |
| selected_validation_run_id | VARCHAR(64) ASCII | NULL | FK复合 | READY_TO_PUBLISH 后固定的通过验证 Run |
| status | VARCHAR(32) ASCII | NOT NULL | IDX | 初始 OPEN |
| state_revision | BIGINT UNSIGNED | NOT NULL DEFAULT 0 | — | Intent 状态迁移序号 |
| created_at | DATETIME(6) | NOT NULL | IDX | 服务端创建时间 |
| updated_at | DATETIME(6) | NOT NULL | — | 服务端更新时间 |
| terminal_at | DATETIME(6) | NULL | — | 终态时间 |

约束与索引：
- PK：pk_dataset_write_intent(write_intent_id)。
- UQ：uq_intent_dataset_task_attempt(dataset_id, task_id, attempt_id)。永久唯一，不采用“有效 Intent”部分唯一索引；MySQL 无通用部分唯一索引，且复用同一 Attempt 会破坏执行身份隔离。
- UQ：uq_intent_caller_idempotency(caller_scope, idempotency_key)。两列 NOT NULL，避免 NULL 绕过唯一约束。
- IDX：idx_intent_dataset_status_created(dataset_id, status, created_at)。
- IDX：idx_intent_task_attempt(task_id, attempt_id)。
- UQ：uq_intent_dataset_id(dataset_id, write_intent_id)，供同 Dataset 复合外键引用。
- FK（建表后补齐）：(dataset_id, expected_dataset_version_id) -> dataset_version(dataset_id, dataset_version_id)；(write_intent_id, selected_validation_run_id) -> dataset_validation_run(write_intent_id, validation_run_id)。初始 Pointer 版本为空时复合 FK 不检查该行。
- 不可变列：dataset_id、task_id、attempt_id、fencing_token、caller_scope、idempotency_key、request_hash、Pipeline/Input/Contract/Schema 固定版本及预期 Pointer 字段创建后不可更新。仅 status、state_revision、updated_at、terminal_at 可按状态机变更。

### 4.2 dataset_output_manifest

用途：为一个 Intent 登记唯一、不可变的输出清单引用及摘要。

| 字段 | 类型 | NULL / 默认 | 约束/索引 | 说明 |
|---|---|---|---|---|
| manifest_id | VARCHAR(64) ASCII | NOT NULL | PK | Manifest 身份 |
| write_intent_id | VARCHAR(64) ASCII | NOT NULL | UQ, FK | 一个 Intent 一个正式 Manifest |
| manifest_ref | VARCHAR(512) ASCII | NOT NULL | — | 外部不可变 Manifest 对象引用 |
| manifest_digest | BINARY(32) | NOT NULL | IDX | Manifest 正文 SHA-256 |
| manifest_schema_version | VARCHAR(128) ASCII | NOT NULL | — | Manifest 格式版本 |
| storage_object_version | VARCHAR(256) ASCII | NULL | — | Resolver 返回的不可变 Manifest 存储对象版本（V5） |
| claim_generation | BIGINT UNSIGNED | NULL | CHECK > 0 | Resolver 绑定并经正文身份核验的 Worker Claim Generation；旧版 Manifest 可空（V8） |
| member_count | INT UNSIGNED | NOT NULL | CHECK > 0 | 对象成员数 |
| registered_at | DATETIME(6) | NOT NULL | IDX | 服务端登记时间 |

约束与索引：
- PK：manifest_id。
- UQ：write_intent_id，保证一个 Intent 仅有一个正式 Manifest。
- UQ：uq_manifest_intent_id(write_intent_id, manifest_id)，供下游复合外键确保 Manifest 确实属于该 Intent。
- IDX：idx_manifest_digest(manifest_digest)，用于摘要定位/审计，不是跨 Intent 去重约束。
- FK：write_intent_id -> dataset_write_intent，ON DELETE RESTRICT。

不可变性：Manifest 正文对象必须使用不可变对象版本/内容寻址引用。登记后禁止 UPDATE/DELETE；建议通过数据库触发器拒绝修改/删除，并由运行账号权限禁止 DDL/触发器管理。若触发器方案与权限模型冲突，必须给出等效数据库级保护，不能只依赖应用约定。

### 4.3 dataset_manifest_object

用途：记录 Manifest 中每个物理输出成员的稳定定位和完整性信息。

| 字段 | 类型 | NULL / 默认 | 约束/索引 | 说明 |
|---|---|---|---|---|
| manifest_object_id | VARCHAR(64) ASCII | NOT NULL | PK | 成员记录 ID |
| manifest_id | VARCHAR(64) ASCII | NOT NULL | FK/UQ | 所属 Manifest |
| object_key | VARCHAR(256) ASCII | NOT NULL | UQ | Manifest 内稳定成员键 |
| logical_object_id | VARCHAR(128) ASCII | NOT NULL | IDX | 逻辑表/对象身份 |
| object_kind | VARCHAR(32) ASCII | NOT NULL | — | TABLE/PARTITION/FILE 等受控枚举 |
| physical_locator | VARCHAR(768) ASCII | NOT NULL | — | 物理对象定位，不得含凭证或短期签名 URL |
| physical_object_version | VARCHAR(256) ASCII | NOT NULL | — | 引擎侧不可变版本/对象身份 |
| schema_digest | BINARY(32) | NOT NULL | — | 对象结构摘要 |
| content_digest | BINARY(32) | NULL | — | 可计算时保存内容摘要；否则须有等效证明 |
| row_count | BIGINT UNSIGNED | NULL | — | 行数；非行式对象可空 |
| byte_size | BIGINT UNSIGNED | NULL | — | 对象字节数 |
| registered_at | DATETIME(6) | NOT NULL | — | 登记时间 |

约束与索引：
- PK：manifest_object_id。
- UQ：uq_manifest_object_key(manifest_id, object_key)。
- IDX：idx_manifest_object_logical(manifest_id, logical_object_id)。
- FK：manifest_id -> dataset_output_manifest，ON DELETE RESTRICT。
- 必须校验 Manifest 声明成员数与实际成员记录数一致。

不可变性：插入后禁止 UPDATE/DELETE。Manifest 主记录与所有成员行建议在同一 MySQL 事务中登记；成员数量必须受请求大小上限约束。

### 4.4 dataset_validation_run

用途：保存一次不可变验证运行的输入快照、规则集版本和总结果。

| 字段 | 类型 | NULL / 默认 | 约束/索引 | 说明 |
|---|---|---|---|---|
| validation_run_id | VARCHAR(64) ASCII | NOT NULL | PK | 验证运行 ID |
| write_intent_id | VARCHAR(64) ASCII | NOT NULL | FK/IDX | 所属 Intent |
| manifest_id | VARCHAR(64) ASCII | NOT NULL | FK | 固定 Manifest |
| manifest_digest | BINARY(32) | NOT NULL | — | 本次验证 Manifest 摘要快照 |
| contract_version | VARCHAR(128) ASCII | NOT NULL | — | 固定 Dataset Contract 版本 |
| rule_set_id | VARCHAR(64) ASCII | NOT NULL | — | 规则集身份 |
| rule_set_version | VARCHAR(128) ASCII | NOT NULL | — | 不可变规则集版本 |
| run_status | VARCHAR(16) ASCII | NOT NULL | IDX | RUNNING/COMPLETED；执行生命周期，与最终结果分离 |
| result | VARCHAR(24) ASCII | NULL | IDX | RUNNING 时为 NULL；COMPLETED 时为 PASSED/FAILED/INDETERMINATE |
| execution_token | VARCHAR(64) ASCII | NULL | — | RUNNING 执行令牌；最终完成时清空，用于拒绝过期执行者提交 |
| lease_expires_at | DATETIME(6) | NULL | IDX | RUNNING 执行租约到期时间；最终完成时清空 |
| required_rule_count | INT UNSIGNED | NOT NULL | — | 必需规则数 |
| passed_rule_count | INT UNSIGNED | NOT NULL | — | 通过数 |
| failed_rule_count | INT UNSIGNED | NOT NULL | — | 失败数 |
| indeterminate_rule_count | INT UNSIGNED | NOT NULL | — | 不确定数 |
| started_at | DATETIME(6) | NOT NULL | — | 验证开始时间 |
| completed_at | DATETIME(6) | NULL | IDX | 完成时间；仅 RUNNING 时为空 |
| created_at | DATETIME(6) | NOT NULL | — | 登记时间 |

约束与索引：
- PK：validation_run_id。
- UQ：uq_validation_intent_run(write_intent_id, validation_run_id)，供 Intent 固定选定 Run。
- IDX：idx_validation_intent_created(write_intent_id, created_at)。
- IDX：idx_validation_intent_result(write_intent_id, result, completed_at)。
- IDX：idx_validation_run_lease(run_status, lease_expires_at)，供过期执行恢复扫描。
- FK：write_intent_id -> dataset_write_intent，RESTRICT。
- FK（建表后补齐）：(write_intent_id, manifest_id) -> dataset_output_manifest(write_intent_id, manifest_id)，确保 Run 引用的 Manifest 属于同一 Intent。
- RUNNING 必须 result/completed_at 为空且 execution_token/lease_expires_at 非空；COMPLETED 必须有最终 result/completed_at 且执行令牌/租约为空。
- 计数必须非负；PASSED 必须无失败/不确定的必需规则。

Validation Run 的执行状态可以从 RUNNING 单向转为 COMPLETED；完成后的结果和规则明细不可覆盖。执行令牌用于 fencing 迟到的规则执行者；过期 RUNNING Run 必须由恢复流程以 INDETERMINATE 完成，不能被同一 Run 重新执行。验证重试必须新建 Validation Run。进入 READY_TO_PUBLISH 时，Intent.selected_validation_run_id 必须指向一个明确的 COMPLETED/PASSED Run，且其 Manifest Digest、Contract Version 和 Rule Set Version 与 Intent 固定值一致。该列在本设计中作为 Intent 的正式字段；因 Intent 与 Validation Run 互相引用，FK 在两张表创建后通过 ALTER TABLE 补齐，禁止以查询“最新一条”代替显式选择。

### 4.5 dataset_validation_rule_result

用途：保存每条规则在一次验证运行中的不可变结果和安全诊断引用。

| 字段 | 类型 | NULL / 默认 | 约束/索引 | 说明 |
|---|---|---|---|---|
| rule_result_id | VARCHAR(64) ASCII | NOT NULL | PK | 规则结果 ID |
| validation_run_id | VARCHAR(64) ASCII | NOT NULL | FK/UQ | 所属 Run |
| rule_id | VARCHAR(128) ASCII | NOT NULL | UQ | 规则身份 |
| rule_version | VARCHAR(128) ASCII | NOT NULL | — | 规则版本 |
| required | BOOLEAN | NOT NULL | — | 是否为发布必需规则 |
| result | VARCHAR(24) ASCII | NOT NULL | IDX | PASSED/FAILED/INDETERMINATE/SKIPPED |
| diagnostic_code | VARCHAR(128) ASCII | NULL | IDX | 稳定安全错误码 |
| diagnostic_ref | VARCHAR(512) ASCII | NULL | — | 受控诊断引用，不保存敏感明文 |
| evaluated_count | BIGINT UNSIGNED | NULL | — | 评估记录数 |
| failed_count | BIGINT UNSIGNED | NULL | — | 失败记录数 |
| evaluated_at | DATETIME(6) | NOT NULL | — | 规则执行时间 |

约束与索引：
- PK：rule_result_id。
- UQ：uq_validation_rule(validation_run_id, rule_id)；若同一规则允许分片执行，应将 shard_key 纳入唯一键。
- IDX：idx_rule_result_status(validation_run_id, result)。
- IDX：idx_rule_result_diagnostic(diagnostic_code)。
- FK：validation_run_id -> dataset_validation_run，RESTRICT。
- INDETERMINATE 不得折算为 PASSED；SKIPPED 仅允许用于明确非必需规则。

### 4.6 dataset_version

用途：登记由已验证 Manifest 创建的不可变逻辑 Dataset Version。候选版本在 COMMITTED Publication 前不可对消费者可见。

| 字段 | 类型 | NULL / 默认 | 约束/索引 | 说明 |
|---|---|---|---|---|
| dataset_version_id | VARCHAR(64) ASCII | NOT NULL | PK | 版本记录 ID |
| dataset_id | VARCHAR(64) ASCII | NOT NULL | UQ/FK复合 | Dataset 身份 |
| dataset_version | VARCHAR(128) ASCII | NOT NULL | UQ | 面向契约的版本标识 |
| write_intent_id | VARCHAR(64) ASCII | NOT NULL | UQ/FK | 创建该版本的唯一 Intent |
| manifest_id | VARCHAR(64) ASCII | NOT NULL | FK | 固定 Manifest |
| manifest_digest | BINARY(32) | NOT NULL | — | 固定摘要 |
| schema_version | VARCHAR(128) ASCII | NOT NULL | — | 输出 Schema 版本 |
| contract_version | VARCHAR(128) ASCII | NOT NULL | — | Dataset Contract 版本 |
| created_at | DATETIME(6) | NOT NULL | IDX | 版本创建时间 |
| content_state | VARCHAR(24) ASCII | NOT NULL | IDX | PREPARED/AVAILABLE/QUARANTINED 等内部治理状态提议 |

约束与索引：
- PK：dataset_version_id。
- UQ：uq_dataset_version_name(dataset_id, dataset_version)。
- UQ：uq_dataset_version_intent(write_intent_id)。
- UQ：uq_dataset_version_dataset_id(dataset_id, dataset_version_id)，供复合外键保证 Dataset 归属。
- IDX：idx_dataset_version_manifest(manifest_id)。
- FK：write_intent_id -> dataset_write_intent，RESTRICT。
- FK（建表后补齐）：(dataset_id, write_intent_id) -> dataset_write_intent(dataset_id, write_intent_id)，确保创建该版本的 Intent 属于同一 Dataset。
- FK（建表后补齐）：(write_intent_id, manifest_id) -> dataset_output_manifest(write_intent_id, manifest_id)，确保 Dataset Version 使用该 Intent 登记的 Manifest。
- dataset_version、Manifest、Schema、Contract 关联一经创建不可更新。

候选版本创建和 Publication PREPARED 可在一个事务内登记。COMMITTED 之前 Data Service 不得查询候选版本。历史版本不能原地覆盖。

### 4.7 dataset_publication

用途：记录一次 PUBLISH 或 ROLLBACK 请求及其状态。Publication ID 同时承担该命令的幂等身份。

| 字段 | 类型 | NULL / 默认 | 约束/索引 | 说明 |
|---|---|---|---|---|
| publication_id | VARCHAR(64) ASCII | NOT NULL | PK | 全局稳定请求 ID |
| dataset_id | VARCHAR(64) ASCII | NOT NULL | IDX/FK复合 | Dataset 身份 |
| publication_type | VARCHAR(16) ASCII | NOT NULL | IDX | PUBLISH/ROLLBACK |
| write_intent_id | VARCHAR(64) ASCII | NULL | UQ/FK | PUBLISH 必填；ROLLBACK 为空 |
| target_dataset_version_id | VARCHAR(64) ASCII | NOT NULL | FK复合 | 本次提交后 Pointer 目标版本 |
| previous_dataset_version_id | VARCHAR(64) ASCII | NULL | — | 请求预期前一版本快照 |
| expected_pointer_revision | BIGINT UNSIGNED | NOT NULL | IDX | CAS 预期 Revision |
| request_hash | BINARY(32) | NOT NULL | — | 规范化发布请求摘要 |
| status | VARCHAR(24) ASCII | NOT NULL | IDX | PREPARED/COMMITTED/CONFLICTED/FAILED |
| state_revision | BIGINT UNSIGNED | NOT NULL DEFAULT 0 | — | Publication 状态迁移序号 |
| actor_id | VARCHAR(64) ASCII | NOT NULL | — | 发起操作者/服务身份 |
| reason_code | VARCHAR(128) ASCII | NULL | — | 回滚/发布原因码 |
| created_at | DATETIME(6) | NOT NULL | IDX | 创建时间 |
| updated_at | DATETIME(6) | NOT NULL | — | 更新时间 |
| committed_at | DATETIME(6) | NULL | — | 提交时间 |

约束与索引：
- PK：publication_id。
- UQ：write_intent_id。MySQL 允许多个 NULL，因此多个 ROLLBACK 可不绑定 Intent；PUBLISH 必须由 CHECK/服务端校验确保非空。
- UQ：uq_publication_dataset_id(dataset_id, publication_id)，供 Pointer 复合外键确保当前 Publication 属于同一 Dataset。
- IDX：idx_publication_dataset_created(dataset_id, created_at)。
- IDX：idx_publication_dataset_status(dataset_id, status)。
- IDX：idx_publication_target(dataset_id, target_dataset_version_id)。
- FK：(dataset_id, target_dataset_version_id) -> dataset_version(dataset_id, dataset_version_id)，RESTRICT。
- FK：write_intent_id -> dataset_write_intent，RESTRICT。
- FK（建表后补齐）：(dataset_id, write_intent_id) -> dataset_write_intent(dataset_id, write_intent_id)，确保 PUBLISH 的 Intent 属于同一 Dataset；(dataset_id, previous_dataset_version_id) -> dataset_version(dataset_id, dataset_version_id)，确保前一版本归属正确。
- PUBLISH/ROLLBACK 字段组合由 CHECK + 服务端校验；目标历史版本必须存在且通过恢复资格检查。
- 同一 publication_id 重试：request_hash 相同返回原记录；不同则拒绝。由于 publication_id 是 PK，不需额外幂等表。

### 4.8 dataset_published_pointer

用途：每个 Dataset 一行，保存当前唯一可见 Dataset Version 和单调递增 Revision。

| 字段 | 类型 | NULL / 默认 | 约束/索引 | 说明 |
|---|---|---|---|---|
| dataset_id | VARCHAR(64) ASCII | NOT NULL | PK | 每个 Dataset 唯一 Pointer |
| current_dataset_version_id | VARCHAR(64) ASCII | NULL | FK复合 | 当前可见版本；未发布为空 |
| current_publication_id | VARCHAR(64) ASCII | NULL | FK | 产生当前 Pointer 的 Publication |
| pointer_revision | BIGINT UNSIGNED | NOT NULL DEFAULT 0 | — | 初始 0，每次成功发布/回滚加 1 |
| updated_at | DATETIME(6) | NOT NULL | — | 最近切换时间 |

约束与索引：
- PK：dataset_id。
- FK：(dataset_id, current_dataset_version_id) -> dataset_version(dataset_id, dataset_version_id)，RESTRICT；NULL 表示尚未发布。
- FK：(dataset_id, current_publication_id) -> dataset_publication(dataset_id, publication_id)，RESTRICT，确保当前 Publication 属于同一 Dataset。
- CHECK：revision=0 时当前版本和 Publication 均为 NULL；revision>0 时二者均非 NULL。CHECK 仅作辅助，事务仍须保证一致。
- 不提供“按 Dataset 取最大版本/最新记录”的替代权威。

初始化：Dataset 发布能力启用时，以幂等 INSERT 创建 Pointer 初始行。若 Metadata Dataset 不存在或调用方无权发布，初始化命令必须拒绝；不建立跨 Schema 外键。

### 4.9 dataset_publication_state_transition

用途：追加记录 Intent、Publication（以及必要时 Pointer）状态变化，作为控制面审计事实。

| 字段 | 类型 | NULL / 默认 | 约束/索引 | 说明 |
|---|---|---|---|---|
| transition_id | VARCHAR(64) ASCII | NOT NULL | PK | 审计记录 ID |
| aggregate_type | VARCHAR(24) ASCII | NOT NULL | IDX/UQ | WRITE_INTENT/PUBLICATION/POINTER |
| aggregate_id | VARCHAR(64) ASCII | NOT NULL | IDX/UQ | 聚合身份 |
| transition_no | BIGINT UNSIGNED | NOT NULL | UQ | 聚合内单调状态/指针变更序号 |
| from_state | VARCHAR(32) ASCII | NULL | — | 初始创建时为空 |
| to_state | VARCHAR(32) ASCII | NOT NULL | — | 新状态/指针变化类型 |
| reason_code | VARCHAR(128) ASCII | NULL | — | 稳定原因码 |
| actor_id | VARCHAR(64) ASCII | NOT NULL | IDX | 操作者/服务身份 |
| correlation_id | VARCHAR(128) ASCII | NULL | — | 跨服务关联 ID |
| command_id | VARCHAR(128) ASCII | NULL | IDX | 完整幂等命令标识或 Publication ID；可承载最长 128 字符的 idempotency_key |
| details_ref | VARCHAR(512) ASCII | NULL | — | 受控诊断/审计详情引用 |
| occurred_at | DATETIME(6) | NOT NULL | IDX | 服务端发生时间 |

约束与索引：
- PK：transition_id。
- UQ：uq_transition_aggregate_revision(aggregate_type, aggregate_id, transition_no)。
- IDX：idx_transition_aggregate_time(aggregate_type, aggregate_id, occurred_at)。
- IDX：idx_transition_command(command_id)。该索引非唯一，command_id 不是幂等判定依据。
- IDX：idx_transition_actor_time(actor_id, occurred_at)。
- 多态 aggregate 不建外键；每次状态变更与审计行必须在同一事务提交。
- Write Intent 创建把完整 idempotency_key 写入 command_id，便于审计还原原命令；幂等权威仍是 dataset_write_intent 上的 UNIQUE(caller_scope, idempotency_key)。
- V14 将 command_id 从 VARCHAR(64) 放宽到 VARCHAR(128)，与 idempotency_key 上限对齐；不回填历史短值和 NULL。
- 运行账号不得拥有 UPDATE/DELETE 审计行权限；同时建议触发器拒绝 UPDATE/DELETE，迁移账号单独管理。

## 5. 关系约束与索引总览

| 关系/约束 | 数据库保护 | 业务补充校验 |
|---|---|---|
| Dataset + Task + Attempt 唯一 | Intent 三列唯一索引 | Task Control 再确认 fencingToken 与 accepted attempt |
| 调用方幂等键唯一 | caller_scope + idempotency_key 唯一索引，均 NOT NULL | request_hash 相同返回原 Intent，不同拒绝 |
| 一个 Intent 一个 Manifest | Manifest.write_intent_id 唯一 | 比对 manifest_id/digest |
| Manifest 成员唯一 | manifest_id + object_key 唯一 | 校验成员数量、物理对象摘要 |
| Run 内规则唯一 | validation_run_id + rule_id 唯一 | 规则版本和 required 语义校验 |
| Dataset Version 唯一 | dataset_id + dataset_version 唯一 | 不可变版本生成规则 |
| Intent 只创建一个 Version | dataset_version.write_intent_id 唯一 | 新 Attempt 创建新 Intent |
| 一个 Intent 最多一个 Publish | publication.write_intent_id 唯一 | ROLLBACK 的 write_intent_id 为空 |
| Pointer 每 Dataset 一行 | Pointer.dataset_id PK | 初始化流程保证行存在 |
| Pointer 目标属于同一 Dataset | 复合 FK | 版本存在、可发布资格校验 |
| Publication ID 幂等 | publication_id PK + request_hash | 相同摘要返回，不同摘要拒绝 |
| 状态审计序号唯一 | aggregate_type + aggregate_id + transition_no 唯一 | 同事务递增 revision |

### 5.1 索引设计原则

- 索引以查询/锁定路径为依据，不为每个字段机械建索引。
- 唯一键字段长度需在 MySQL 8.0.46 + 字符集组合下核算。
- 复合索引列顺序按等值过滤在前、范围/排序列在后。
- 避免在高写入表上建立低选择性单列索引。
- DDL 验证时使用 EXPLAIN 检查 Intent 幂等查询、Manifest 查询、Pointer 查询和审计分页路径。
- 外键会隐式要求索引，需检查是否与查询索引重复。

## 6. 幂等机制与独立幂等表评估

### 6.1 首期推荐：聚合表内幂等

- Create Intent：UNIQUE(caller_scope, idempotency_key) + request_hash。
- Register Manifest：UNIQUE(write_intent_id) + manifest_digest。
- Prepare/Commit Publication：publication_id 主键 + request_hash。
- Dataset Version：UNIQUE(dataset_id, dataset_version) 与 UNIQUE(write_intent_id)。

唯一键冲突后必须读取已存在行并比较摘要；禁止将所有 Duplicate Key 都当作成功。

### 6.2 独立 idempotency_record 表方案

优点：可统一管理多种命令的 key、请求摘要、响应引用和过期策略；可处理不一定创建 Intent/Publication 的命令；可将幂等记录生命周期与业务聚合记录分离。

缺点：新增事务参与者和清理复杂度；需要处理幂等记录与 Intent/Publication 双写一致性；若最终结果本就在聚合表中，容易形成重复权威。

### 6.3 结论

首期不增加第十张表。幂等身份与最终业务事实一一对应，直接放在 Intent 和 Publication 聚合表中更简单、可原子提交。只有出现跨多种命令共享幂等生命周期、响应缓存、幂等记录过期但业务事实永久保留等明确需求时，再设计独立表。幂等键在 Intent 存续期内不得复用；本模型默认控制记录不物理删除，因此不会因清理而意外释放键。

## 7. 事务与并发设计

### 7.1 通用锁顺序

涉及 Pointer 的事务统一遵守：先锁 Pointer 行，再锁 Intent，再锁 Publication，再读取/锁定 Dataset Version；按固定顺序处理多行，避免不同调用路径反向加锁。只操作 Intent/Manifest/Validation 的事务不锁 Pointer。所有事务保持短小，不在事务内调用 Task Control、对象存储或 Doris。

### 7.2 创建 Write Intent

前置：调用方授权；Dataset 可写；Task Control 确认 task/attempt/fencingToken 身份有效；请求具有幂等键。

事务：
1. 读取/锁定 Dataset Pointer 行（必须已初始化）；读取当前 Revision 和 Version。
2. 计算规范化 Request Hash。
3. 插入 Intent，固定 expected_pointer_revision、expected_dataset_version_id 及 Pipeline/Input/Contract/Schema 版本。
4. 写入初始状态审计（NULL -> OPEN，transition_no=0）。
5. COMMIT。

冲突处理：caller_scope + idempotency_key 唯一冲突后读取既有 Intent；Hash 相同返回既有 Intent，Hash 不同拒绝。Dataset/Task/Attempt 唯一冲突说明该执行身份已被认领，不能创建第二个 Intent。Task Control 校验不放在 MySQL 事务内；提交前/发布前都要校验，避免长事务跨服务。

### 7.3 登记 Manifest

前置：Intent 为 OPEN；Task Control 已接受对应执行结果；Manifest 正文已在不可变存储就绪，摘要可验证。

事务：
1. 锁定 Intent 行。
2. 校验身份快照及状态仍为 OPEN。
3. 插入 Manifest 主行。
4. 批量插入全部 Manifest Object 行。
5. 更新 Intent 为 OUTPUT_REGISTERED，state_revision + 1。
6. 写入状态迁移审计。
7. COMMIT。

重复提交：若 Intent 已有关联 Manifest，manifest_id/digest 相同返回幂等成功；任一不同拒绝。不得先删除旧对象行再替换。对象存储与 MySQL 无分布式事务；若 DB 回滚而对象已上传，孤儿对象进入受控清理，不得使其可见。

### 7.4 保存 Validation Run 与 Rule Result

前置：Intent 已登记 Manifest，待验证状态允许开始。

规则执行在事务外完成；最后用短事务保存不可变结果：
1. 锁定 Intent。
2. 插入 Validation Run，固定 Manifest ID/Digest、Contract Version、Rule Set ID/Version。
3. 插入该 Run 的全部 Rule Result。
4. 汇总必需规则结果；INDETERMINATE 不得判为 PASSED。
5. 仅在状态机允许时更新 Intent 状态及 state_revision，并写状态审计。
6. COMMIT。

重试必须使用新的 validation_run_id，不覆盖旧结果。进入 READY_TO_PUBLISH 必须固定明确的 selected_validation_run_id；禁止查询“最新一条”推断。

### 7.5 创建 PREPARED Publication

前置：Intent READY_TO_PUBLISH；存在明确选定的 PASSED Validation Run；候选物理对象已完整准备并校验；Task Control 再次确认 Attempt 仍被接受。

事务：
1. 锁定 Intent。
2. 校验候选 Dataset Version 尚不存在且版本标识符合规则。
3. 插入 Dataset Version（PREPARED）。
4. 插入 Publication（PREPARED），保存 publication_id、request_hash、expected_pointer_revision、previous version、target version。
5. Intent 进入 PUBLISHING，state_revision + 1。
6. 写 Intent / Publication 状态审计。
7. COMMIT。

此事务不改变 Pointer。PREPARED 不可被 Data Service 查询。相同 publication_id + 相同 request_hash 返回原 Publication；同 ID 不同摘要拒绝。

### 7.6 最终发布：Pointer CAS 与本地原子提交

前置：Publication PREPARED；物理对象完整且不可变；Task Control 再次确认执行身份；选定 Validation Run 与 Manifest/Contract/规则版本匹配。

事务伪代码：

~~~sql
START TRANSACTION;

SELECT dataset_id, current_dataset_version_id,
       current_publication_id, pointer_revision
FROM dataset_published_pointer
WHERE dataset_id = :dataset_id
FOR UPDATE;

-- 校验 pointer_revision = :expected_revision
-- 且 current_dataset_version_id 与 previous version 一致。

SELECT status, state_revision, expected_pointer_revision
FROM dataset_write_intent
WHERE write_intent_id = :write_intent_id
FOR UPDATE;

SELECT status, state_revision, write_intent_id,
       target_dataset_version_id, request_hash
FROM dataset_publication
WHERE publication_id = :publication_id
FOR UPDATE;

-- 校验 PREPARED、Intent=PUBLISHING、摘要/版本/身份全部匹配。

UPDATE dataset_published_pointer
SET current_dataset_version_id = :target_version_id,
    current_publication_id = :publication_id,
    pointer_revision = pointer_revision + 1,
    updated_at = UTC_TIMESTAMP(6)
WHERE dataset_id = :dataset_id
  AND pointer_revision = :expected_revision
  AND current_dataset_version_id <=> :previous_version_id;

-- 必须 ROW_COUNT() = 1；否则不允许提交发布。

UPDATE dataset_publication
SET status = 'COMMITTED',
    state_revision = state_revision + 1,
    committed_at = UTC_TIMESTAMP(6),
    updated_at = UTC_TIMESTAMP(6)
WHERE publication_id = :publication_id
  AND status = 'PREPARED';

-- 必须 ROW_COUNT() = 1。

-- 仅 publication_type='PUBLISH' 执行以下版本状态切换：
UPDATE dataset_version
SET content_state = 'AVAILABLE'
WHERE dataset_version_id = :target_version_id
  AND content_state = 'PREPARED';

-- PUBLISH 必须 ROW_COUNT() = 1；ROLLBACK 不执行此 UPDATE，须确认目标历史版本 content_state='AVAILABLE'。
-- 历史版本保持 AVAILABLE，不做原位改写。

UPDATE dataset_write_intent
SET status = 'PUBLISHED',
    state_revision = state_revision + 1,
    terminal_at = UTC_TIMESTAMP(6),
    updated_at = UTC_TIMESTAMP(6)
WHERE write_intent_id = :write_intent_id
  AND status = 'PUBLISHING';

-- 必须 ROW_COUNT() = 1。

INSERT INTO dataset_publication_state_transition (...);
INSERT INTO dataset_publication_state_transition (...);
INSERT INTO dataset_publication_state_transition (...);

COMMIT;
~~~

要点：
- Pointer 行必须事先存在；禁止发布路径临时“无行即插入”绕过 CAS。
- <=> 是 MySQL NULL-safe equality，用于首次发布 previous version 为 NULL。
- 任一更新行数不为 1，除 CAS 冲突裁决分支外，必须 ROLLBACK。
- 成功事务中 Pointer、Publication、Intent、审计一起提交；任何一项失败全部回滚。
- CAS 不匹配时不更新 Pointer/COMMITTED。可以在事务中只将 Intent/Publication 标为 CONFLICTED 并写审计后提交该失败裁决；或者回滚 CAS 事务后用单独短事务锁 Intent/Publication 记录 CONFLICTED。不得提交部分 Pointer 更新。
- InnoDB 行锁提供同一 Dataset 发布串行化；Revision 条件更新作为显式 CAS 防线。
- Revision 达到 BIGINT UNSIGNED 上限时拒绝发布并报警，绝不回绕。

### 7.7 提交响应丢失与恢复

- 客户端超时后必须按 publication_id 查询权威记录与 Pointer；禁止生成新 ID 盲目重试。
- 若 Publication=COMMITTED，始终返回已提交的历史结果；即使当前 Pointer 已被后续 Publication 推进，也不得改判失败，并可附带当前 Pointer。
- 若 Publication=PREPARED 且 Pointer 仍处于预期前置 Revision，才可重新校验已接受执行结果凭证、物理对象和 Validation 后继续提交。
- 若 Pointer 已被另一 Publication 推进而本 Publication 仍 PREPARED，属于正常并发冲突，应裁决为 CONFLICTED；不得改写 expected revision。
- 若 Pointer 已指向本 Publication/目标 Version 而 Publication 仍 PREPARED，才属于违反同事务原子提交不变量，进入隔离与人工处置。
- 若 Publication=CONFLICTED/FAILED，按明确失败路径处理；不允许复用旧 Intent 悄悄改变预期 Revision。

### 7.8 回滚

回滚是新的 Publication，publication_type=ROLLBACK，write_intent_id=NULL，target_dataset_version_id 指向已存在且 content_state=AVAILABLE 的历史版本，request_hash 固定目标版本、当前 Revision、原因和操作者。回滚不创建新的 Dataset Version，也不改变目标历史版本的 content_state。

事务流程与 7.6 相同：锁 Pointer -> 锁 Publication -> 校验历史版本可恢复 -> CAS Revision -> 更新 Pointer -> 将 ROLLBACK Publication 标记 COMMITTED -> 写 Pointer/Publication 审计 -> COMMIT。回滚不修改历史 Dataset Version，不覆盖旧 Publication。审批策略必须先确定；未授权调用不能创建回滚记录。

### 7.9 死锁与超时

- 统一锁顺序；同一事务按主键顺序锁多行。
- 事务内不进行网络调用、不执行长时间 Doris 校验。
- 对 deadlock/lock wait timeout 只对完整事务做有界退避重试；重试前按 publication_id/intent_id 读取事实，避免重复副作用。
- 唯一键冲突必须区分幂等重复与身份冲突。
- CAS 失败不自动换新 expected revision；必须重新创建 Intent/验证流程或由明确业务命令发起新发布。

### 7.9 恢复裁决、历史 Publication 与跨服务边界

- Task Control 的结果接受与撤销由其任务行锁/本地事务串行化。成功结果一旦接受，即成为绑定 taskId、attemptId、fencingToken、resultDigest、acceptedAt 的不可变事实；Publication Control 消费该事实，不在 MySQL 事务内远程调用 Task Control，也不因租约后来到期而追溯否定它。
- 创建 PREPARED Publication 前必须取得并核对该接受事实；恢复 PREPARED 时重新读取同一接受事实。Task Control 暂时不可用时保持 PREPARED、等待重试，不得 fail-open。
- Publication=COMMITTED 是永久历史事实。当前 Pointer 后来指向其他 Publication，不改变该 Publication 的提交结果；按 publicationId 查询必须返回其 COMMITTED，并可附带当前 Pointer 信息。
- PREPARED + Pointer 仍为预期前置值：重新验证后可继续；PREPARED + Pointer 被其他 Publication 推进：正常并发冲突，转 CONFLICTED；PREPARED + Pointer 已指向自身 publicationId/targetVersion：违反同事务原子提交不变量，隔离告警并人工处置。
- CAS 冲突时先回滚原事务，再用独立短事务记录 Intent/Publication=CONFLICTED 和审计。不得保留部分 Pointer 更新，也不得自动改写 expected revision。

### 7.10 PUBLISH / ROLLBACK 事务分支

- PUBLISH 必须有非空 write_intent_id，目标 Dataset Version 必须属于该 Intent、处于 PREPARED；同一事务完成目标版本 PREPARED -> AVAILABLE、Intent PUBLISHING -> PUBLISHED、Publication PREPARED -> COMMITTED、Pointer CAS 和审计。
- ROLLBACK 的 write_intent_id 必须为空，目标必须是同 Dataset 的 AVAILABLE 历史版本；不创建/修改 Dataset Version，不读取或更新 Write Intent。只执行 Pointer CAS、ROLLBACK Publication PREPARED -> COMMITTED 和审计。
- 两种路径共用锁顺序：Pointer -> Intent（仅 PUBLISH）-> Publication -> Dataset Version；所有路径均须检查每个预期更新的影响行数。ROLLBACK 不能执行普通 PUBLISH 伪代码中的 Intent UPDATE。

## 8. 外键与模块边界策略

### 8.1 建议建立的同 Schema 外键

除以下关系外，V1 还必须建立 Publication 目标版本与 Write Intent 的复合归属约束：`(dataset_id, write_intent_id, target_dataset_version_id) -> dataset_version(dataset_id, write_intent_id, dataset_version_id)`。该外键仅在 PUBLISH 的 write_intent_id 非 NULL 时生效；ROLLBACK 的 write_intent_id 必须为 NULL，并继续由同 Dataset 的目标版本外键约束目标归属。


- Manifest -> Intent。
- Manifest Object -> Manifest。
- Validation Run -> Intent，以及 (write_intent_id, manifest_id) -> Manifest 复合外键。
- Rule Result -> Validation Run。
- Dataset Version -> Intent，以及 (write_intent_id, manifest_id) -> Manifest 复合外键。
- Publication -> Intent（可空，复合键校验 Dataset）、目标/前一 Dataset Version（复合键）。
- Pointer -> 当前 Dataset Version 和当前 Publication（均以 dataset_id 组成复合外键）。
- Intent -> expected Dataset Version（复合键）及 selected Validation Run（复合键，包含 write_intent_id）；这些循环引用在相关表创建后补齐。

统一使用 ON DELETE RESTRICT，不使用 CASCADE，避免清理父记录时级联删除审计/版本事实。

### 8.2 不建立的外键

- dataset_id -> Metadata Dataset：跨模块/Schema 外键禁止。
- task_id/attempt_id -> Task Control：跨服务外键禁止。
- aggregate_type/aggregate_id -> 多态审计主体：无法用单一 FK 表达；靠事务写入和审计校验。
- physical_locator -> Doris/对象存储：外部物理对象由 Adapter 验证。

### 8.3 账号与不可变性保护

当前 U03 接入验证证明了应用账号可连接及现有授权配置范围；不等于已具备生产级最小权限。首个开发迁移已生成，但尚未在本地 MySQL 执行。当前 U03 应用账号仍拥有 Schema 级全权限，因此本轮先不引入触发器；开发闭环阶段先由模块边界和 Repository 控制写入，进入生产部署前必须拆分 Migration/Runtime 账号并收紧追加表权限。正式生产部署前必须完成账号分离：
- Flyway Migration 身份：只在部署/迁移阶段使用，具备所需 DDL 权限。
- Platform Management Runtime 身份：运行时只获得必要 SELECT/INSERT/UPDATE 权限；Manifest/Object/审计等追加表不授予 UPDATE/DELETE。
- 禁止运行账号拥有 DROP/ALTER/TRIGGER/GRANT 等管理权限。

若首期暂时不能拆分账号，必须记录为临时风险，不得将“同一账号拥有 Schema 全权限”描述为已实现最小权限。对不可变表建议结合运行账号权限和拒绝 UPDATE/DELETE 触发器；触发器由迁移身份管理。

## 9. Flyway 迁移

### 9.1 命名与版本

首个业务迁移已生成：`services/platform-management/src/main/resources/db/migration/V1__create_dataset_publication_control_tables.sql`。文件创建了九张逻辑表及对应外键、索引和 CHECK 约束；尚未在用户本地 MySQL 执行，不能视为迁移验收通过。

后续放宽迁移包括 `V13__widen_publication_transition_correlation_id.sql` 与 `V14__widen_publication_transition_command_id.sql`。V14 只把 `dataset_publication_state_transition.command_id` 调整为 `VARCHAR(128) ascii_bin NULL`，保留 `idx_transition_command`，不新增唯一约束，不改写历史记录。

如项目已有 Flyway 版本命名约定，应遵循仓库统一规则，不与其他模块迁移版本冲突。Flyway 的 flyway_schema_history 只记录迁移执行元数据，不是业务审计表。

### 9.2 建表顺序

1. dataset_write_intent（先不创建指向尚不存在表的循环外键）
2. dataset_output_manifest
3. dataset_manifest_object
4. dataset_validation_run
5. dataset_validation_rule_result
6. dataset_version
7. dataset_publication
8. dataset_published_pointer
9. dataset_publication_state_transition
10. 使用 ALTER TABLE 补齐 Intent ↔ Validation Run、Intent/Version ↔ Manifest、Publication/Pointer ↔ Dataset/Version 的循环或复合外键
11. 创建不可变性触发器（若最终采用）

实际顺序按 FK 依赖拓扑调整；Pointer 依赖 Publication 和 Dataset Version，因此必须晚于两者。

### 9.3 迁移原则

- 只通过 Flyway 版本化迁移修改结构；生产环境禁止手工漂移后再标记成功。
- 不使用 clean；不在启动时自动执行破坏性重建。
- DDL 在 MySQL 8.0.46 临时数据库/CI 中验证，包括字符集、CHECK、复合 FK、索引长度、触发器和回滚失败路径。
- MySQL DDL 多数语句会隐式提交；迁移必须可重复部署并以 Flyway checksum 管理，失败后按明确恢复流程处理。
- 建表后执行结构断言、索引/外键检查和事务集成测试。
- UTC 连接参数在 DataSource 层配置，并通过运行时查询验证 @@session.time_zone。
- Migration 账号与运行账号分离是生产化前置审查项。

## 10. 数据保留与清理原则

具体 TTL/期限尚未确定，首期先确定不可违反的规则：

- 已发布 Dataset Version、Publication 和审计记录不得因普通清理任务删除。
- 当前 Pointer 引用的版本不得清理。
- 被有效查询快照、保留策略、回滚窗口、合规保留或运行任务引用的物理对象不得清理。
- 未发布候选物理对象只能在确认没有 PREPARED Publication、有效 Attempt、重试或审计依赖后清理。
- Manifest 和对象行在版本/审计仍依赖时保留；外部 Manifest 对象与 MySQL 记录清理必须有可恢复的两阶段流程。
- 删除物理对象前先登记清理意图/状态并再次确认引用；清理失败可重试，不能先删元数据制造“对象不存在”的假象。
- 控制记录优先逻辑归档/分区归档；任何物理删除须由单独保留策略和审计决策批准。

## 11. 验收测试矩阵

所有测试必须在 MySQL 8.0.46 临时实例/CI 上执行。当前文档不代表这些测试已经执行。

| ID | 测试主题 | 场景 | 通过标准 |
|---|---|---|---|
| DB-01 | 空库迁移 | Flyway 首次执行 | 九张表、约束、索引全部存在 |
| DB-02 | 迁移重复 | 同一版本再次启动 | Flyway 不重复执行、不改变结构 |
| DB-03 | Intent 幂等 | 同 key 同 hash 并发请求 | 只创建一个 Intent，调用返回同 ID |
| DB-04 | 幂等冲突 | 同 key 不同 hash | 拒绝，不覆盖原 Intent |
| DB-05 | Attempt 唯一 | 同 Dataset/Task/Attempt 并发创建 | 仅一个 Intent 成功 |
| DB-06 | NULL 防绕过 | caller_scope/key 为空 | NOT NULL 拒绝 |
| DB-07 | Manifest 不可变 | 相同/不同摘要重试、尝试更新删除 | 相同幂等；不同摘要拒绝；运行账号不能修改/删除 |
| DB-08 | 成员完整性 | 重复 object_key 或成员数不符 | 唯一约束/校验拒绝 |
| DB-09 | Validation 历史 | 同 Intent 多次验证 | 多个 Run 保留，旧结果不被覆盖 |
| DB-10 | INDETERMINATE | 必需规则结果不确定 | 不能进入 READY_TO_PUBLISH |
| DB-11 | Dataset Version 唯一 | 重复 dataset/version 或同 Intent 创建两版 | 唯一约束拒绝 |
| DB-12 | Publication 幂等 | 同 publication_id 同/不同 hash | 同 hash 返回原记录，不同 hash 拒绝 |
| DB-13 | Pointer 初始化 | 首次创建 Dataset Pointer | revision=0 且版本/Publication 为空 |
| DB-14 | CAS 单并发胜者 | 两发布基于同 Revision 并发 | 仅一个 Pointer 更新成功 |
| DB-15 | 原子提交 | Pointer/Publication/Intent/审计任一步注入失败 | 全部回滚，无部分提交 |
| DB-16 | 响应丢失恢复 | COMMIT 后模拟客户端断连 | 按 publication_id 查询可确认唯一结果 |
| DB-17 | PREPARED 恢复 | 重启后恢复 PREPARED | 仅前置 Pointer 未变化且物理对象复验通过才继续 |
| DB-18 | 回滚 | 回滚到历史版本 | 新 Publication + Revision 加一；历史版本不变 |
| DB-19 | 审计追加 | 运行账号尝试 UPDATE/DELETE | 拒绝 |
| DB-20 | 外键隔离 | 删除被引用 Manifest/Version/Publication | RESTRICT 阻止删除 |
| DB-21 | 死锁/超时 | 并发发布和重试 | 有界重试，不重复发布 |
| DB-22 | 时区 | 连接会话时区非 UTC | 启动/健康检查发现配置错误或强制 UTC |

## 12. 当前实施状态与剩余顺序

已实现并经 CI 真实 MySQL 集成测试覆盖的部分：
1. 九张核心表的 Flyway Migration、U03 独立 MySQL DataSource 与服务启动迁移。
2. Write Intent 创建、Task Control Accepted Result 核验、Pointer 快照固定、幂等和初始审计。
3. Manifest Parser/Registration 控制面及本地受控 Resolver/Locator Validator；Claim Generation 已与 Resolver 引用、Manifest 正文和物理 Locator 绑定，并通过 V8 持久化到 Manifest 主表。真实 Doris Writer 生成 Manifest 尚未闭环。
4. Validation Run 生命周期、租约/Heartbeat、固定 Context Snapshot、Rule SPI/Registry、Execution Coordinator 与 Completion 裁决；`PHYSICAL_OUTPUT_INTEGRITY/1` 已接入固定 Rule Set 执行链路。
5. 本地物理验证器已实现对象存在性、执行身份、对象版本、Schema Digest、Content Digest 和 Byte Size 核验；不透明文件 Row Count 无法证明时返回 INDETERMINATE。真实 MySQL 端到端测试覆盖 PASSED/FAILED/INDETERMINATE 三种结果。
6. Publication Preparation 与 Publish 的原子事务、Pointer CAS、幂等、冲突裁决、并发和事务回滚测试。

7. Data Service 的版本解析边界已实现：Platform Management 在只读 REPEATABLE READ 快照中验证 Published Pointer → COMMITTED Publication → AVAILABLE Dataset Version → Manifest，并返回完整成员快照；Data Service 通过 HTTP 客户端调用，不直连 Publication Control 数据库。真实 MySQL Publication 集成测试和 Data Service HTTP Client 测试由 CI Run [48779898200](https://github.com/david606/data-platform/actions/runs/48779898200) 验证。该接口尚不执行 Doris 查询，也不代表业务数据读取闭环完成。

剩余实施顺序：
1. 定义 Doris Writer/Verifier 的输出契约、物理版本隔离与 Manifest 生成边界，接入目标 Doris 版本并验证；本地 Verifier 不能替代 Doris 验收。
2. 实现 Data Service Doris Reader/Query Adapter，消费固定 Dataset Version 与 Manifest 成员并返回业务数据。
3. 补齐 PREPARED Publication 崩溃恢复、状态对账和按 publicationId 查询历史事实；恢复必须重新核验 Accepted Result 与物理对象，不得自动放行未经验证的 PREPARED。
4. 完成回滚 Publication、清理/保留策略、权限隔离和目标 Doris 部署拓扑验证。
5. ADR-0005 在完整端到端链路和 Doris 验收前保持 Proposed。

## 13. 尚未冻结的问题

| 问题 | 当前建议 | 冻结前需要的证据/决定 |
|---|---|---|
| 平台统一 ID 格式 | 暂用 VARCHAR(64) ASCII | 对照全工程 ID 契约；若统一 UUID 再评估 BINARY(16) |
| 选定 Validation Run | Intent.selected_validation_run_id + 复合 FK（本设计已纳入） | DDL 通过 ALTER TABLE 补齐循环 FK；实现需验证所选 Run 属于该 Intent、结果为 PASSED，且与固定 Manifest/Contract/Rule Set 一致 |
| Publication 前一版本 FK | 由 Pointer 锁定读取并校验，必要时增加复合 FK | 确定初始 NULL 和同 Dataset 约束实现 |
| Manifest/审计不可变性 | 运行账号权限 + 拒绝 UPDATE/DELETE 触发器 | 确认迁移账号/运行账号分离和触发器管理策略 |
| Migration/Runtime 账号 | 建议分离 | 现有 U03 仅验证独立 Schema 连接，尚未验证最小运行权限 |
| 对象存储 Manifest | 只保存不可变引用与摘要 | 首期对象存储产品、版本语义、访问控制与生命周期待确认 |
| 物理对象版本语义 | 由 Doris Adapter 契约定义 | 目标 Doris 精确版本/拓扑及 DORIS-01 至 DORIS-12 |
| 规则分片 | 当前每 Run + Rule 唯一 | 若规则按分片执行，增加 shard identity |
| 版本命名 | dataset_version VARCHAR(128) | 版本生成算法、可读性和排序语义 |
| 审计保留 | 不物理删除为默认 | 法规/运维保留期限与归档成本评估 |
| Pointer 行初始化 | Dataset 发布启用时显式初始化 | 与 Metadata Dataset 创建/启用流程的可靠协作方式 |
| CHECK/触发器兼容 | 以 MySQL 8.0.46 为准 | 临时实例真实 DDL 测试，不仅依赖静态语法审查 |

## 14. 当前状态与版本记录

- 本文仍是待冻结的数据模型设计；ADR-0005 保持 Proposed。
- `V1__create_dataset_publication_control_tables.sql` 已在当前工程中用于创建九张核心表。Publication Preparation/Publish、Validation 生命周期与完成裁决等集成测试使用真实 MySQL，CI Run 48740713741 为 SUCCESS。
- 上述测试证明被覆盖的表结构、约束和事务路径可在 CI MySQL 环境运行；不代表生产账号最小权限、触发器保护、备份恢复或目标生产 MySQL 配置已完成验收。
- 本地物理验证器与必需 Validation Rule 已通过真实 MySQL 集成测试；CI Run [48777497829](https://github.com/david606/data-platform/actions/runs/48777497829) SUCCESS，新增物理验证集成测试 3 项均通过。该测试只证明本地模拟对象路径与规则裁决，不代表 Doris 验收。
- Doris 目标版本、物理布局、真实 Writer/Verifier/Adapter、查询版本解析和物理隔离能力仍未验证。
- PREPARED 崩溃恢复、历史状态对账、回滚与清理流程尚未实现完整闭环。

| 版本 | 状态 | 说明 |
|---|---|---|
| V1.0 | Proposed / 待评审 | 首次细化九张逻辑表、唯一约束、事务/CAS、幂等、Flyway 方案和验收矩阵 |
| V1.1 | Proposed / 待评审 | 评审修正：选定 Validation Run 的复合归属外键、提交时 Dataset Version 可见状态切换、回滚目标资格约束 |
| V1.2 | Proposed / 未验证 | 生成九张表的首个 Flyway Migration；待本地 MySQL 8.0.46 执行验证 |
| V1.3 | Proposed / 契约对齐；MySQL 集成验证部分完成 | 明确状态迁移定义唯一引用接口契约 V1.4；当前代码已覆盖 Validation/Publication 主事务路径，恢复、Doris 物理链路和查询可见性仍待实现 |
| V1.4 | Proposed / 未在服务库执行 | command_id 放宽到 VARCHAR(128)，继续保存完整幂等命令标识；幂等权威仍是 (caller_scope, idempotency_key) |
