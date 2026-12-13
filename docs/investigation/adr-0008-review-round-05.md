# ADR-0008 第 5 轮审查：发布门禁与唯一性验证协议

- 审查日期：2026-12-13
- 审查基线：`2c7efb9abd4ade2d2a819dffc8ea490332e07556`
- 本轮 ADR 修订提交：见后续提交记录
- 审查范围：ADR-0008 第 3.3 节；ADR-0005；ADR-0007；Dataset Publication Control 状态机契约；Write Intent、Manifest、Validation Run、Publication Preparation、最终 Pointer 提交及其持久化模型。
- 审查方式：只读检查当前 GitHub 分支源代码、ADR、架构契约和 Flyway Migration。
- 未执行：运行时代码修改、测试、Build、数据库连接、Doris 访问或任何物理数据操作。

## 1. 结论

<badge>BLOCKED：唯一性发布门禁尚未实现</badge>

现有 Publication Control 已具备可复用的通用验证生命周期：Manifest 登记不可变、Validation Rule Set 版本化、Run 执行令牌/租约、Repeatable Read 上下文快照、规则结果完整覆盖、PASSED/FAILED/INDETERMINATE 裁决，以及发布准备和最终 Pointer 原子提交。

但这些能力目前只证明“调用方指定的通用 Rule Set 已按其自身 required 规则通过”，不能证明 ADR-0008 所要求的“Contract 中每个稳定分页 unique key 均已对候选 Dataset Version 的完整逻辑对象范围完成唯一性验证”。

本轮识别出四项阻断问题：

1. **BLOCKER：唯一性规则不是平台强制门禁。** Rule Set 可登记任意规则集合；完成服务只根据该集合自身的 required 标志聚合结果。未发现强制覆盖所有 Contract unique key 的规则生成或校验。
2. **BLOCKER：候选 Dataset Version 身份在验证之后才创建。** 当前 Preparation 在 Intent 已 READY_TO_PUBLISH 后才插入 Dataset Version；Validation Run 和其上下文没有候选 Dataset Version ID。
3. **BLOCKER：Validation Run 未固定完整 Contract Identity/Digest。** Run 表和上下文主要绑定 `contractVersion`，没有将 `contractId`、`schemaVersion`、`contractDigest` 作为验证快照字段传入专用规则上下文。
4. **BLOCKER：Preparation 和最终提交只核验通用 PASSED Run。** 两个门禁都没有检查逐键唯一性证据、完整成员集合摘要、扫描范围/行数或平台生成的唯一性义务覆盖。

因此，不能把当前 `READY_TO_PUBLISH` 或 `ValidationRun.result=PASSED` 解释为稳定分页键已验证。ADR-0008 仍保持 Proposed；在专用门禁实现和验收前，不得启用稳定分页唯一键能力。

## 2. 当前真实流程

### 2.1 Write Intent 创建与 Manifest 固定

- `WriteIntentService.create` 在创建 Intent 前解析精确 Contract 绑定并查询 Task Control 已接受的成功执行结果。
- Intent 在本地事务中记录 task/attempt/fencingToken、Contract ID/version/schema/digest、预期 Pointer Revision/Version，并只创建为 `OPEN`。
- `ManifestRegistrationService.register` 在事务外校验 Accepted Result、解析 Manifest 原始正文并验证摘要；随后在单个本地事务中锁定 Intent，登记 Manifest 主记录、全部成员和状态审计，并将 Intent 推进到 `OUTPUT_REGISTERED`。
- Manifest 主记录与成员登记具有不可变/幂等冲突保护，成员数量也会在验证上下文和发布准备时核对。

### 2.2 Validation Run 启动、读取与完成

- `ValidationRunLifecycleService.startInTransaction` 锁定 Intent，要求其为 `OUTPUT_REGISTERED`，检查指定 Rule Set 已登记，读取当前 Manifest，并在同一事务创建 `RUNNING` Run、执行令牌和租约，再将 Intent 推进为 `VALIDATING`。
- 当前 Run 持久化 `manifestId`、`manifestDigest`、`contractVersion`、`ruleSetId`、`ruleSetVersion`；未持久化候选 Dataset Version ID 或完整 Contract Identity/Digest。
- `ValidationRuleContextSnapshotLoader` 使用只读 `REPEATABLE_READ` 事务装载 Run、Intent、Manifest、全部 Manifest Member 和 Rule Set 定义。它校验 Run 执行令牌/租约、Intent 状态、Contract Version、Manifest ID/Digest 和成员数量。规则执行在快照事务结束后进行。
- Loader 上下文提供 datasetId、taskId、attemptId、fencingToken、Manifest 引用/版本等属性；没有结构化提供完整 Contract Identity/Digest、logicalObjectId 对应的 unique key 定义、keyId、fieldIds、comparisonProfile、候选 Dataset Version ID 或逐键扫描义务。
- `ValidationRunCompletionService` 锁定 Run，再锁定 Intent；核对 Run 执行令牌、租约、Intent 状态、Contract Version、Manifest ID/Digest，并要求提交结果精确覆盖该 Rule Set 的所有规则、规则版本一致、required 规则不得 SKIPPED。
- 完成服务按 Rule Set 自身的 required 规则聚合：required FAILED -> Intent REJECTED；required INDETERMINATE -> Intent OUTPUT_REGISTERED；其余 required 全 PASSED -> Intent READY_TO_PUBLISH，并在同一事务固定 selected_validation_run_id。
- `ValidationRunLifecycleService.recoverExpiredRuns` 与完成流程均通过 Run 执行令牌和租约隔离过期执行；过期 Run 被完成为 INDETERMINATE，Intent 返回 OUTPUT_REGISTERED，重试创建新的 Run ID。该机制能隔离旧执行提交，但本身不证明某个 Run 扫描了完整逻辑对象数据。

### 2.3 Publication Preparation 与最终提交

- `DatasetPublicationPreparationService.prepareInTransaction` 按 Pointer -> Intent 的顺序加锁，要求 Intent 为 READY_TO_PUBLISH，并要求 Contract Identity 完整。
- Preparation 锁定 selected Validation Run，检查 Run 为 COMPLETED/PASSED、Manifest ID/Digest 与登记 Manifest 匹配、Contract Version 与 Intent 匹配、Manifest 成员数量大于零且与实际成员数一致。
- 随后 Preparation 才插入 `dataset_version`（content_state=PREPARED）和 PREPARED Publication，并将 Intent 推进为 PUBLISHING。候选 Dataset Version ID 是在这一阶段派生/使用的；Validation Run 没有提前绑定该 ID。
- `DatasetPublicationService` 最终提交前再次锁定并核验 selected Validation Run、Manifest 摘要、Contract Version 和成员数量，然后在控制库事务中完成 Publication、Dataset Version AVAILABLE、Published Pointer CAS、Intent PUBLISHED 和状态审计的原子提交。
- 最终提交的再次核验是有价值的二次防线，但它仍只检查通用 Run 结果及 Manifest/Contract Version 关联，没有核验平台强制逐键义务或专用唯一性证据。

## 3. 发现与风险

### R5-01：Rule Set 可省略唯一性规则

**级别：BLOCKER**

证据：
- `ValidationRuleSetRegistryService.register` 接受调用方提供的任意非空规则列表，只做 ID/版本/重复项校验并固化定义摘要。
- `ValidationRunLifecycleService.startInTransaction` 只确认 Rule Set 存在且 rule_count 大于零。
- `ValidationRunCompletionService` 根据 Rule Set 中各规则的 required 标志聚合结果；没有按 Contract uniqueKeys 生成或校验必需规则义务。
- 当前进程内 `ValidationRuleRegistry` 只按 Rule ID + Version 精确查找已装配的规则实现，不会自动补入唯一性规则。
- 已看到的 `PhysicalOutputIntegrityValidationRule` 负责逐 Manifest Member 的物理存在性/完整性核验，不执行跨成员合并后的键唯一性扫描。

风险：
- 一个不含 unique-key 验证规则的 Rule Set，只要其中 required 规则通过，就可能使 Intent 进入 READY_TO_PUBLISH。
- 将唯一性规则标为 optional 或返回 SKIPPED，也没有平台级约束阻止它满足其他规则的 PASSED 聚合结果。
- 这构成稳定分页能力的发布门禁绕过路径。

要求：
- 唯一性验证义务必须由 Publication Control 根据精确 Contract 自动生成，而不是由调用方选择是否加入 Rule Set。
- 对每个 `logicalObjectId + keyId` 形成不可省略的 required obligation；缺失、重复、optional、SKIPPED 或版本不匹配均不得通过。
- Rule Set 可以继续承载通用物理完整性和质量规则，但不得覆盖/替代平台生成的 unique-key obligations。

### R5-02：候选 Dataset Version 身份分配晚于验证

**级别：BLOCKER**

证据：
- 当前 Validation Run 和 `ValidationRuleContext` 没有 candidate/datasetVersion ID。
- `DatasetPublicationPreparationService` 仅在 Intent 已 READY_TO_PUBLISH 后创建 PREPARED Dataset Version。
- 因此，验证完成时只能证明某个 Write Intent/Manifest/Contract Version 的通用规则通过，不能证明该证据只属于后来创建的那个不可替换候选版本。

风险：
- ADR-0008 要求证据必须绑定候选 Dataset Version。仅在验证后确定性派生一个版本 ID，不等于验证前已持久化固定该 ID。
- 未来若候选版本身份派生规则、候选绑定或准备流程变化，当前 Run 缺少可核对的直接关联字段。

要求：
- 在 Validation Run 启动前持久化候选身份（例如独立 Candidate Dataset Version Identity 记录），并将 candidateDatasetVersionId 与 Write Intent、Manifest、完整 Contract Identity/Digest、成员集合摘要不可变绑定。
- Validation Run 与专用逐键证据绑定该 candidateDatasetVersionId。
- Preparation 创建正式 Dataset Version 时必须复用该 ID；禁止生成新 ID 或将验证证据转用到另一候选版本。

### R5-03：Validation Run 只固定 Contract Version，不固定完整 Contract Identity/Digest

**级别：BLOCKER**

证据：
- 数据库 `dataset_validation_run` 的现有模型记录 contract_version。
- `ValidationRuleContextSnapshotLoader` 读取并校验 Intent/Run 的 contract_version，但没有加载 contract_id、schemaVersion 和 contract_digest，也没有把 Contract 的 uniqueKeys 语义装载为规则上下文。
- `ValidationRunCompletionService` 再次只核对 contract_version。
- Intent 本身已保存 Contract ID/version/schema/digest，说明完整身份信息在控制面存在，但没有进入验证 Run 的证据绑定。

风险：
- 单独的 contractVersion 字符串不能完整识别契约身份及其 canonical 内容；无法证明唯一性证据针对哪个精确 unique key 定义和 comparisonProfile。
- 即使 Manifest Digest 一致，也不能替代 Contract Digest。

要求：
- Run、候选身份及逐键证据都绑定完整 DatasetReadContractIdentity：datasetId、contractId、contractVersion、schemaVersion、contractDigest。
- 验证上下文必须从权威 Registry 按该完整身份解析不可变 Contract，并核验其原始 Digest；不得使用 latest 或版本回退。
- 逐键证据应固化 keyId、fieldIds 顺序、scope、nullPolicy、comparisonProfile 和 enforcement。

### R5-04：Preparation/最终提交没有检查专用逐键证据

**级别：BLOCKER**

证据：
- Preparation 的 `lockSelectedValidation` 查询 Run 的 run_status/result/manifest_id/manifest_digest/contract_version，并检查 Manifest 成员数量。
- 最终 `DatasetPublicationService.lockSelectedValidation` 同样核验 selected Run 为 PASSED、Manifest 身份/摘要和成员数量。
- 两处均未查询逐键唯一性证据、扫描范围、成员集合摘要、行数覆盖或验证器版本；也未核对每个 Contract unique key 的 required obligation 是否全部通过。

风险：
- 即使未来增加了一个独立唯一性规则，如果 Preparation 和最终提交不核验证据身份与完整覆盖，数据库中缺失或不匹配的证据仍可能被通用 PASSED Run 掩盖。
- 只在 Validation 执行阶段检查一次不足以保护最终发布边界。

要求：
- Preparation 与最终 Pointer 提交都必须核验同一个 candidate ID、Contract Digest、Manifest Digest、成员集合摘要和平台生成的逐键 obligation 集合。
- 必须确认每个 obligation 恰有一条完整 PASSED 证据，且验证 Run/attempt 仍是选定有效事实。
- 任一证据缺失、重复、身份不匹配、扫描范围不完整或结果不确定均失败关闭。

### R5-05：当前 attempt fencing 有基础，但专用扫描完整性证据缺失

**级别：HIGH**

已具备的保护：
- 每个 Validation Run 有独立 Run ID、execution_token 和 lease。
- Loader 只允许有效 RUNNING token/lease 读取上下文。
- Completion 在事务内再次校验 token、lease、Run 固定的 Manifest/Contract Version 和 Intent 状态。
- 过期恢复将旧 Run 变为 COMPLETED/INDETERMINATE，并将 Intent 退回 OUTPUT_REGISTERED；重试创建新 Run。
- Manifest 主记录和成员登记不可变，登记事务原子提交；Loader 使用 Repeatable Read 读取成员集合并核对 member_count。

尚缺少：
- 专用唯一性规则必须对每个 attempt 独立扫描完整逻辑对象全部成员和全部行。
- 每个 attempt 必须保存完整成员集合摘要、扫描行数/覆盖证明、结果摘要和验证器版本。
- 不得将旧 attempt 的部分扫描结果拼接到新 attempt；如果未来支持分片并行扫描，必须另行证明同一 attempt 的分片覆盖完整、互斥且无遗漏。
- Run 的 lease 过期只能阻止旧执行提交，不能单独证明物理扫描已经停止；扫描器还需定义取消与资源回收行为。此处应与 ADR-0007 的单次执行 Deadline/取消边界保持一致，但分页会话生命周期不应与单次扫描 Deadline 混为一谈。

### R5-06：Rule Set 定义摘要与 Contract/候选义务摘要应成为证据链的一部分

**级别：MEDIUM**

Rule Set Registry 已为不可变 Rule Set 计算并持久化 definition_digest，但 Run 当前只记录 Rule Set ID/Version。建议 Run 和证据记录规则集摘要及平台生成的 unique-key obligation 摘要，供独立核验和审计；这不能替代 R5-01 的强制规则生成，也不能替代完整 Contract Digest。

## 4. 事务、锁与并发边界

当前已观察到的主要事务边界：

| 阶段 | 当前事务/锁边界 | 审查判断 |
|---|---|---|
| Intent 创建 | 外部 Contract/Task Control 预检后，本地事务初始化并锁 Pointer，创建 OPEN Intent | 跨服务调用未放入本地发布事务，边界合理 |
| Manifest 登记 | 外部 Task Control/Resolver/Parser 预检后，本地事务锁 Intent，原子写 Manifest 主记录、成员和状态 | 固定 Manifest 输入的基础较好 |
| Validation Start | 本地事务锁 Intent，读取 Rule Set/Manifest，创建 RUNNING Run 和执行租约并推进 VALIDATING | 需在此阶段前固定 Candidate Identity 和强制 obligations |
| Validation Load | 只读 Repeatable Read 快照读取 Run/Intent/Manifest/成员/Rule Set；随后事务外执行规则 | 适合避免长事务扫描，但必须让 Contract/Candidate/obligations 也进入同一快照 |
| Validation Complete | 本地事务锁 Run -> Intent，核验执行 token/lease 和快照，写逐规则结果、Run 终态、Intent 状态和审计 | 当前 fencing 与原子裁决基础较好；必须扩展逐键证据和完整身份校验 |
| Validation Lease Recovery | 本地事务锁过期 Run（SKIP LOCKED）-> Intent，写 INDETERMINATE 并退回 OUTPUT_REGISTERED | 有利于多实例恢复；旧 attempt 不得复用 |
| Publication Preparation | 本地事务锁 Pointer -> Intent -> selected Validation，创建 PREPARED Dataset Version/Publication 并推进 PUBLISHING | 当前创建候选版本过晚；需在此之前已有不可变 Candidate Identity |
| Final Publication | 本地事务锁 Pointer、Intent、Publication、Dataset Version 和 selected Validation，执行 CAS 并原子提交 Pointer/Publication/Intent/Version/审计 | 原子提交边界明确，但最终事务必须增加逐键证据复核 |

实施时需要将 Candidate Identity 与逐键 Evidence 纳入同一控制库权威模型，并明确它们在 start/load/complete/prepare/final commit 各阶段的读取和锁定规则。锁顺序应在服务之间统一记录；不能为了增加证据校验而在一个服务中引入反向加锁。规则扫描本身不得持有长时间 MySQL 行锁或事务。

## 5. ADR-0008 本轮修订

本轮已在 ADR-0008 新增 **3.3.1 与 Dataset Publication Control 的强制门禁衔接**，明确：

1. unique-key obligation 必须由平台从精确 Contract 自动生成；
2. Rule Set 不得省略、降级或跳过唯一性验证；
3. 每个逻辑对象/唯一键需要专用不可变证据；
4. Candidate Dataset Version ID 必须在 Validation 前持久化；
5. Run 和证据绑定完整 Contract Identity/Digest、Manifest 和成员集合身份；
6. READY_TO_PUBLISH 需要同时满足通用规则和全部逐键证据；
7. Preparation 与最终 Pointer 提交必须再次核验逐键证据；
8. attempt、租约、事务和锁顺序必须避免旧结果污染新验证。

ADR-0008 状态仍为 Proposed；没有修改 ADR-0005 或 ADR-0007 的状态。

## 6. 本轮范围外与未验证事项

- 未实现唯一性扫描器、专用证据表、Candidate Identity 模型或数据库 Migration。
- 未验证真实 Doris 的扫描覆盖、比较语义、取消行为或资源成本。
- 未运行 Build/Test；本轮结论来自只读代码和文档审查。
- 不连接生产 Doris，不执行生产 DDL、写入、Stream Load、压测或清理。
- Doris POC Gate 0 继续 BLOCKED。

## 7. 下一步建议

进入 ADR-0008 第 6 轮：**候选版本身份模型与逐键证据 Schema 设计审查**。先冻结 Candidate Identity、Unique Key Validation Evidence、平台义务生成和 Rule Set 组合模型，再决定 Flyway/服务接口实施顺序；仍不开始 Doris 物理扫描实现。
