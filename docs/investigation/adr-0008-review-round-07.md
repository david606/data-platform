# ADR-0008 第 7 轮审查：Schema 约束、状态竞争与迁移兼容性

- 审查日期：2026-12-13
- 审查基线：`392b0b652a1c324c26c9ee499fd419c6bcaf6f8f`
- ADR 修订：`4960763599c0c4bb13fa93c179f582ea5e2f3031`
- 审查范围：基于第 6 轮已核验的 Publication Control 持久化现状，对 Candidate / Obligation / Validation Run / Evidence 的关系约束、锁序、Lease Recovery、Preparation/最终提交和新旧数据兼容进行 Schema 与事务设计审查。
- 文档性质：阶段评审记录（非权威）；ADR-0008 是唯一决策提议文档。
- 本轮未执行：运行时代码修改、Flyway Migration、数据库连接、Build/Test、Doris 访问或物理数据操作。

## 1. 结论

**结论：逻辑身份链可以形成明确的数据库约束与事务协议，但仍有实现准入阻断项；ADR-0008 继续 Proposed。**

第 6 轮提出 Candidate、平台生成 Obligation、逐键 Evidence 三类对象。本轮明确了它们之间不能依赖单列外键或应用层“约定一致”，而应以复合候选键/复合外键保证 Run、Obligation、Evidence 属于同一个 Candidate 和同一个 attempt。

本轮同时收敛四个关键边界：

1. Completion、Lease Recovery、Preparation 使用统一锁序，消除既有 Completion 的 Run → Intent 与建议顺序冲突。
2. Recovery 必须使旧 attempt 失效；重试只能读取新 Run 的 Evidence，禁止跨 attempt 拼接。
3. Preparation 和最终 Pointer 提交分别核验相同 Candidate、Run/attempt、Obligation 集合与全部 Evidence。
4. 历史身份字段允许 NULL 并进入显式 Legacy 路径；旧通用 PASSED 不得升级为稳定分页门禁证据。

本轮没有创建 SQL 或实现状态迁移。以下约束属于实现前必须满足的设计要求，不代表现有数据库已经具备。

## 2. Schema 关系审查

### 2.1 Candidate Identity

最低约束：
- `candidate_dataset_version_id` 为主键。
- `write_intent_id` 唯一，保证一个 Intent 最多一个 Candidate。
- Candidate 必须引用同一 Write Intent 已绑定的 Manifest；应以可表达的复合关系约束，或在同一事务内核验 Intent、Manifest 的完整身份。
- Candidate 固定完整 Contract Identity、Manifest Identity、outputSchemaVersion、memberSetDigest 和 Candidate Identity Digest；创建后不可修改或删除。
- Dataset Version 必须复用 Candidate ID，并保证一个 Candidate 最多生成一个正式 Dataset Version。

风险判断：
- 只在 Candidate 表保存 `writeIntentId`、`manifestId` 两个独立字段，不能阻止应用错误地组合来自不同 Intent 的 Manifest。
- 仅依赖 Preparation 代码“记得使用 Candidate ID”，不能阻止其他写入路径重新生成 Dataset Version ID。

### 2.2 Obligation

最低约束：
- `obligation_id` 唯一。
- 对 `candidate_dataset_version_id + logical_object_id + key_id` 建立唯一约束，防止同一 Candidate 重复生成相同 obligation。
- 提供 `candidate_dataset_version_id + obligation_id` 候选键，以供 Evidence 复合外键引用。
- `fieldIds` 必须保序保存；Obligation Definition Digest 必须覆盖 key 定义、比较 profile、规则/验证器版本及完整 Contract 身份。
- Obligation 集合在 Candidate 创建时由精确 Contract 自动生成并冻结。普通 Rule Set 的 optional/required/SKIPPED 不得增删或改变该集合。

风险判断：
- 如果仅对 `candidate + keyId` 做唯一约束而不包含 `logicalObjectId`，不同逻辑对象之间可能错误冲突。
- 如果仅在 Evidence 中保存 keyId，而不引用不可变 Obligation，无法证明验证使用的是 Candidate 所绑定的精确字段顺序和比较语义。

### 2.3 Validation Run / attempt

最低约束：
- 一个 Run 只对应一个 Candidate 和一个不可复用 attemptId。
- 建议为 `attempt_id` 建立全局唯一约束，并为 `validation_run_id + candidate_dataset_version_id + attempt_id` 建立复合候选键。
- Run 固定 Candidate Identity Digest、完整 Contract Identity/Digest、Manifest Schema Version/Digest、memberSetDigest、obligationSetDigest 和 Rule Set Definition Digest。
- execution token/lease 负责 fencing 当前执行者；attemptId 负责标识不可复用的执行尝试。二者职责不同，不能相互替代。
- 重试必须创建新 Run 和新 attemptId，不得复用已终结 Run 并重置其结果。

### 2.4 Evidence

最低约束：
- Evidence 必须复合引用 Run 的 `validationRunId + candidateDatasetVersionId + attemptId`。
- Evidence 必须复合引用 Obligation 的 `obligationId + candidateDatasetVersionId`。
- 两组外键共同保证 Run 与 Obligation 属于同一 Candidate；若字段冗余保存 logicalObjectId/keyId，也必须与 Obligation 身份一致。
- 对 `validationRunId + obligationId` 建立唯一约束，一个 Run 对每个 Obligation 只能有一条最终权威证据。
- Evidence 创建后不可更新或删除。扫描进度、分片诊断和迟到 Worker 结果应写入非权威诊断数据，不得覆盖最终证据。
- Evidence 只能由平台可信执行器或受控 Recovery 流程写入。外部调用者不得提交 PASSED、扫描行数或覆盖摘要。

### 2.5 约束和索引汇总

| 对象 | 必须的唯一性/候选键 | 主要访问路径 |
|---|---|---|
| Candidate | Candidate ID；Write Intent ID 唯一 | Intent → Candidate；Candidate → Manifest |
| Obligation | Obligation ID；Candidate + Logical Object + Key 唯一；Candidate + Obligation 候选键 | Candidate → 全部 Obligations |
| Validation Run | Attempt ID 唯一；Run + Candidate + Attempt 候选键 | Intent 状态/租约到期扫描；Candidate → Runs |
| Evidence | Run + Obligation 唯一；复合 FK 所需候选键 | Run → 全部 Evidence；Candidate/Obligation 对账 |

索引必须服务于真实锁定和读取路径；Lease Recovery 需要状态、租约到期时间和稳定扫描顺序的可用索引。不能只为每个字段单独建立索引，也不能未经查询计划验证就假定某个复合索引足够。

## 3. 状态竞争与锁顺序

### 3.1 统一锁序

建议固定为：

`Pointer → Write Intent → Candidate → Validation Run → Publication → Dataset Version`

不涉及 Pointer 的事务从 Write Intent 开始，并保持后续顺序。具体规则：

- Validation Start：Intent → Candidate → Run。
- Validation Completion：Intent → Candidate → Run；原子提交 Evidence、Run 终态、selected Run 和 Intent 状态。
- Lease Recovery：Intent → Candidate → Run；确认租约过期和 token 仍匹配后终结 attempt。
- Preparation：Intent → Candidate → Run → Publication → Dataset Version。
- 最终发布：Pointer → Intent → Candidate → Run → Publication → Dataset Version。

R6 已确认 Completion 当前按 Run → Intent 加锁，与此顺序冲突。实现前必须调整，不能把“捕获死锁后重试”当作锁序设计的替代品。

### 3.2 Completion 与 Lease Recovery 竞争

- Completion 和 Recovery 必须使用相同锁序和状态前置条件。
- Recovery 只有在 Run 仍可执行、租约已过期、执行令牌仍匹配时才能终结该 attempt。
- 先提交的一方获胜；后到事务必须重新读取状态并拒绝过期状态迁移。
- Recovery 将旧 attempt 终结为 INDETERMINATE 并使旧 execution token 失效。迟到 Worker 不得写入 PASSED Evidence 或推进 Intent。
- 重试使用新 Run/attemptId，复用原 Candidate 和 Obligation。新 Run 的结果只由新 Run 自己的 Evidence 决定。
- 旧 attempt 部分扫描数据不得与新 attempt 的扫描数据拼接。缺失完整证据时必须保持 INDETERMINATE；不得伪造扫描计数或覆盖摘要。

**关键验收场景：**
1. Completion 与 Recovery 并发：只能有一个成功终结状态。
2. Recovery 后旧 Worker 迟到完成：不得写入权威 PASSED Evidence。
3. 新 Run 启动后，旧 Run Evidence 不得被 Preparation 读取或计入覆盖率。
4. Recovery 重复执行：幂等，不得重复创建最终 Evidence 或重复回退 Intent。
5. lease 延长与 Recovery 并发：必须通过 token/状态条件更新确定唯一胜者。

## 4. Preparation 与最终提交

两个边界都必须核验同一完整身份链：

- Candidate ID 与 Write Intent/Manifest/Contract 身份完全一致。
- 选定 Run 和 attempt 固定且未被 Recovery 终结。
- Candidate 的 Obligation 集合与当前精确 Contract 要求完全相同。
- 每个 Obligation 恰好存在一条属于当前 Run/attempt 的最终 Evidence。
- 所有 Evidence 均为 PASSED，且 Candidate、Contract、Manifest、memberSetDigest、obligationSetDigest、比较 profile、规则版本和验证器版本摘要完全匹配。
- 不存在缺失、重复、额外、过期或跨 Candidate/attempt 的证据。
- Dataset Version ID 等于 Candidate ID；Publication 记录选定 Run/attempt 身份。
- 最终 Pointer CAS 再次核验 Preparation 固定的身份，不得重新选取“最新 PASSED Run”。

Preparation 成功不能替代最终提交核验；最终提交失败也不能改变 Candidate 或把另一个 attempt 的证据混入原 Publication。

## 5. 历史兼容与新旧流程隔离

### 5.1 历史 NULL 策略

- 新增 Contract schemaVersion、digestProfile 等字段允许历史行保持 NULL。
- 不得根据 contractVersion、outputSchemaVersion、默认 Digest Profile 或相邻版本推测历史身份。
- 只有仍保留完整 canonical content、且能按 Registry 原始身份和原始 profile 完整验证的历史记录，才可在显式迁移任务中逐行补齐；无法唯一解析的记录保持 NULL。
- 不得把历史通用 Validation Run PASSED 转换为新模型的 PASSED Evidence。

### 5.2 Legacy 发布路径

- 已有非稳定分页消费可在明确标记的 Legacy/未声明稳定保证模式下继续运行，避免新 ADR 直接破坏旧消费。
- Legacy Dataset Version 不得被 Query Definition 误认为具备经过验证的唯一键；不得签发依赖稳定排序与固定快照保证的新分页会话。
- 新稳定分页能力仅对完整 Candidate/Obligation/当前 attempt 全量 PASSED Evidence 的新流程 Dataset Version 开放。
- 不得仅以“Evidence 查不到”推断 Legacy，因为缺证据也可能代表新流程损坏。必须存在显式流程身份/能力标记。
- 无 unique key 的 Contract 可以保留普通查询/发布语义，但不能获得稳定分页资格。

## 6. Migration 与部署兼容矩阵

### 6.1 推荐阶段

| 阶段 | Schema | 应用 | 允许行为 |
|---|---|---|---|
| M0 Expand | 仅新增可空身份列、新表、索引和约束 | 旧应用 | 旧流程照常；新流程关闭 |
| M1 Compatible Deploy | 保持向后兼容 | 新应用先以兼容模式部署；确保所有写入实例已升级 | 读取 Legacy；新 Candidate 流程仍关闭 |
| M2 Enable | 新模型完整可用 | 全部写入实例为新版本 | 显式启用 Candidate/Obligation/Evidence 新流程 |
| M3 Enforce | 对新流程执行完整门禁 | 新应用 | 新稳定分页只认新证据；历史 NULL 保留 Legacy |
| M4 Optional Tightening | 单独评估历史迁移与约束收紧 | 受控维护窗口 | 不属于首轮上线必需步骤 |

### 6.2 应用兼容矩阵

| Schema | 旧应用 | 新兼容应用 | 新强制应用 |
|---|---|---|---|
| 旧 Schema | 支持旧流程 | 不可部署（缺字段/表） | 不可部署 |
| Expand Schema，尚无新格式数据 | 可继续旧流程 | 支持 Legacy 读写 | 新流程开关关闭时可运行 |
| Expand Schema，已有 Candidate/Evidence 数据 | **禁止回滚继续写入** | 支持新旧数据 | 支持新流程 |
| Enforce 新流程 | **禁止** | 仅在新流程开关关闭且不触碰新数据时可运行 | 支持新流程 |

### 6.3 回滚边界

- 新格式 Candidate/Obligation/Evidence 数据尚未写入时，可在关闭新流程开关后回滚应用版本；新增 Schema 保留。
- 一旦新格式业务数据写入，旧应用不具备维护新不变量的能力，不得回滚到旧应用继续写入；应关闭新流程入口并前向修复。
- 不删除新表、不丢弃身份列、不重写历史 Digest、不把新格式记录降级为 Legacy。
- 历史数据长期 NULL 是兼容设计的一部分，不要求为追求全表 NOT NULL 而猜测回填。

## 7. 本轮问题清单

| 编号 | 严重度 | 主题 | 结论/准入要求 |
|---|---|---|---|
| R7-01 | BLOCKER | Evidence 跨 Candidate 错配 | 必须使用 Run + Candidate + attempt 与 Obligation + Candidate 的复合外键/等价强约束 |
| R7-02 | BLOCKER | Completion/Recovery 锁序冲突 | 必须统一 Intent → Candidate → Run；移除 Run → Intent 反向锁序 |
| R7-03 | BLOCKER | Recovery 与迟到 Worker | 必须 token fencing + 条件状态更新；旧 attempt 不能产生权威 PASSED |
| R7-04 | BLOCKER | Preparation/最终提交门禁 | 两处都必须对账全部 obligations 与当前 Run 的全部 Evidence |
| R7-05 | HIGH | 历史身份回填 | 新列允许 NULL；只允许可证明的显式迁移，禁止猜测回填 |
| R7-06 | HIGH | Legacy 与新流程混用 | 必须显式区分流程身份/稳定分页能力，旧 PASSED 不得冒充新 Evidence |
| R7-07 | HIGH | 回滚兼容 | 新格式数据写入后禁止旧应用继续写入；只允许前向修复 |
| R7-08 | MEDIUM | 索引与锁路径 | 按 Lease Recovery、Preparation、Evidence 对账查询建立复合索引并以查询计划验收 |

## 8. 实施准入条件

在创建 Flyway Migration 或运行时代码前，至少完成：

1. 将 Candidate/Obligation/Run/Evidence 的主键、唯一约束、复合候选键和复合外键转换为具体 MySQL DDL 设计，并检查 InnoDB 外键列类型、长度、字符集/排序规则完全一致。
2. 明确 Candidate 与 Manifest/Intent 的复合身份引用，以及 Dataset Version 对 Candidate 的唯一引用。
3. 明确 Evidence 对每个 Run/Obligation 的唯一最终结果模型；分片进度与最终证据分离。
4. 把 Completion 和 Recovery 的锁顺序统一为 Intent → Candidate → Run，并设计并发测试。
5. 为 Recovery、迟到 Worker、重试和重复提交设计 token fencing 与条件更新验收。
6. Preparation 和最终 Pointer 提交复用同一个 Candidate/Run/attempt，并双重核验完整 Evidence 集合。
7. 定义 Legacy 能力标记和 Query 层拒绝稳定分页的判定规则。
8. 定义 Expand/Deploy/Enable/Enforce 的应用发布顺序、功能开关和新格式数据写入后的回滚策略。

## 9. 本轮范围与下一步

ADR-0008 已增加 3.3.3，记录复合身份约束、索引访问路径、统一锁序、Recovery fencing、双重发布门禁、Legacy 隔离及 Migration 回滚边界。ADR-0008 仍为 Proposed；ADR-0005、ADR-0007 状态未变。

本轮没有修改运行时代码或 Migration，没有运行 Build/Test，没有连接 MySQL/Doris，也没有执行物理数据操作。Doris POC Gate 0 继续 BLOCKED。

**下一步建议：ADR-0008 第 8 轮——实现准入清单与最小 Migration 设计评审。** 将本轮逻辑约束转成具体 MySQL 8/InnoDB DDL 草案、复合 FK/索引定义、分阶段 Flyway 计划及并发验收用例；仍先评审设计，不直接部署或连接生产环境。
