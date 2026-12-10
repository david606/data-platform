# ADR-0005：数据集写入与发布协议

- **状态**：Proposed（待评审批准）
- **日期**：2026-12-08
- **决策范围**：Worker 输出隔离、Output Manifest、数据集发布权威、Dataset Version、Published Pointer、查询可见性与回滚
- **上位依据**：[总体架构](../architecture/01-overall-architecture.md)、[应用架构](../architecture/02-application-architecture.md)
- **专项依据**：[数据写入与数据集发布架构专项 V1.0](../architecture/05-data-write-and-publication.md)、[Dataset Publication Control 接口与状态机契约 V1.4](../architecture/06-dataset-publication-control-contract.md)
- **相关决策**：[ADR-0002](ADR-0002-event-contract-and-kafka-standards.md)、[ADR-0003](ADR-0003-kafka-delivery-reliability-and-consumer-governance.md)、[ADR-0004](ADR-0004-task-execution-authority-and-result-fencing.md)

## 1. 背景

ADR-0004 将 Task Control 确立为任务执行权和执行结果接受的唯一权威，同时明确 Worker 输出与数据集发布必须分离。Kafka 事件规范也明确指出，`task.execution.succeeded` 不代表 Doris 数据集已经发布或对外可见。

目前仍缺少统一协议回答：Worker 输出如何隔离、如何证明输出完整、谁有权发布数据集、查询端如何只看到已验证版本，以及发布失败后如何回滚。若由 Worker 直接写正式表或由查询端自行选择“最新数据”，部分写入、旧 attempt 覆盖和并发发布可能污染正式数据。

## 2. 决策问题

1. 谁拥有 Dataset Published Pointer 的唯一写权限？
2. 如何将物理写入与 `taskId + attemptId + fencingToken` 绑定？
3. 如何证明一次写入完整且可发布？
4. 如何保证发布切换前后查询端不会看到部分结果？
5. 如何处理重复发布、并发发布、旧 attempt、回滚和清理？

## 3. 提议决策

### 3.1 执行与发布分离

- Task Control 继续作为任务状态、attempt 和 fencingToken 的唯一权威。
- Worker 只写隔离的暂存目标，生成不可变 Output Manifest，并报告执行结果；Worker 不得写 Dataset Published Pointer。
- 引入逻辑能力 **Dataset Publication Control**，作为数据集发布状态、Dataset Version、Published Pointer 和回滚记录的唯一权威。首期可作为现有服务中的独立模块，不要求立即拆成独立微服务。
- Doris Adapter 负责封装物理写入与验证能力，不拥有发布权威。
- Data Service 只查询已发布 Dataset Version，不直接读取暂存目标或自行选择“最新分区”。
- Dataset Publication Control 的具体服务归属及 Published Pointer 的物理持久化位置，须在实现设计中明确唯一写入者，不允许 Task Control、Worker、Metadata 和 Data Service 多方写同一发布状态。

### 3.2 写入身份与隔离

每次写入必须绑定 `datasetId + taskId + attemptId + fencingToken`，并固定 Pipeline 版本、输入清单版本和输出 Schema 版本。不同 attempt 必须使用独立的暂存命名空间；旧 attempt 的输出可以保留审计或清理，但不得成为当前可见版本。

Worker 不能仅依赖本地检查 fencingToken。Task Control 按 ADR-0004 在自身事务中串行化结果接受与执行权撤销；一旦成功结果被接受，即形成不可变接受事实。Publication Control 在登记候选输出、验证和创建 PREPARED Publication 时核对该事实，最终本地事务使用已登记的凭证，不跨服务调用或引入分布式事务。

### 3.3 Output Manifest 与发布门禁

Worker 成功结果必须引用不可变 Output Manifest。Manifest 至少描述 Dataset、任务执行身份、Pipeline/输入版本、Schema 版本、写入模式、完整输出对象集合、对象版本/摘要和行数统计。

发布前必须校验：
- 执行身份与 Task Control 接受的结果一致；
- 所有 Manifest 对象存在且版本/摘要一致；
- 实际结构、行数和必要质量规则通过；
- 多表输出的必需成员完整；
- 当前 Published Pointer 未发生未处理的并发变化；
- 发布身份具备目标 Dataset 的授权。

任一必需校验失败，不得更新 Published Pointer。

### 3.4 不可变版本与原子可见性

每次发布生成不可变 Dataset Version 和 Publication Record。Published Pointer 指向 Dataset 当前对读者可见的版本。

发布指针更新必须采用 CAS 或等价并发控制：校验预期前一版本，成功后原子提交新指针和发布记录。指针更新前不得清理旧版本；发布失败不得将候选版本标记为已发布。

Data Service 在查询开始时固定 Dataset Version。多 Dataset 查询只有在声明并实现共同发布快照边界时，才可承诺跨 Dataset 一致性。

如果目标 Doris 部署形态不能提供所需原子切换语义，应通过发布控制层的版本指针和查询解析实现；不得假设 Doris 多表写入天然原子，也不得以先删后写替代原子发布。

### 3.5 回滚与重复请求

回滚通过将 Published Pointer 指向仍然有效且通过校验的历史 Dataset Version 完成，不覆盖历史数据。发布请求必须有稳定 Publication ID，响应丢失后通过该 ID 查询原状态，避免创建重复逻辑版本。

### 3.6 首期模块归属与查询可见性

- Dataset Publication Control 首期归属应用架构定义的 U03 Platform Management 部署单元，作为独立模块实现，不新增微服务。
- Dataset Publication Control 独占 Write Intent、Validation Result、Publication Record、Dataset Version 和 Published Pointer 等发布控制状态的写入权威。它与 U03 内的 Platform、Resource、Metadata 模块保持独立的数据访问边界，不因共部署而共享 Repository 或直接写对方数据表。
- Metadata 模块只维护 Dataset、字段、表、层级、所有者和血缘等目录元数据，不拥有 Published Pointer 写权限。
- Data Service 通过 Dataset Publication Control 的公开契约解析 Published Pointer，并在查询开始时固定 Dataset Version；不得根据 Doris 中的最大分区、最大时间或最新 attempt 推断可见版本。
- 首期受治理数据集只通过 Data Service 对外查询。BI/报表工具绕过 Data Service 直连 Doris 不在首期支持范围内，若确有需要必须单独评估授权、版本固定、审计和数据隔离后再决策。

### 3.7 发布原子单位

- 首期发布原子单位为一个逻辑 Dataset Version。一个 Dataset 的 Output Manifest 可以包含多个物理表、分区或对象；这些成员必须作为同一个候选 Dataset Version 完整验证，并在一次发布决策中统一切换该 Dataset 的 Published Pointer。
- 首期不承诺多个独立 Dataset 之间的原子发布或全局一致性快照。多个 Dataset 的发布可先后完成，消费者必须能识别各自 Dataset Version。
- 如果某组物理对象必须共同可见，应将其建模为同一个逻辑 Dataset 的成员；如果业务语义要求多个独立 Dataset 同步切换，则留待后续 Dataset Group/Publication Batch 专项设计，不得以首期协议暗中承诺。

### 3.8 Write Intent 状态机

本项目确认采用“OPEN 作为唯一初始状态”的方案。Write Intent 的权威状态顺序为：

`OPEN → OUTPUT_REGISTERED → VALIDATING → READY_TO_PUBLISH → PUBLISHING → PUBLISHED`

状态语义必须保持以下边界：

- `OPEN`：Write Intent 已创建，执行身份及 Task Control 已接受的成功执行结果快照已固定，等待输出 Manifest；不代表 Manifest 已登记或数据已验证。
- `OUTPUT_REGISTERED`：Manifest 已登记且不可变；不代表数据已通过 Validation。
- `VALIDATING`：正在执行发布前验证。必需规则失败进入 `REJECTED`；依赖不可用或结果不确定时保留 INDETERMINATE Validation Run，并返回 `OUTPUT_REGISTERED` 以便使用新的 Validation Run 重试。
- `READY_TO_PUBLISH`：仅当全部必需规则通过，且已显式固定与当前 Manifest、Contract 和 Rule Set 匹配的 PASSED Validation Run 时才能进入；禁止在创建 Intent 或登记 Manifest 时使用该状态。
- `PUBLISHING` 与 `PUBLISHED`：分别表示发布准备/提交中与 Published Pointer 已原子提交。

完整状态集合、迁移条件及 reason code 只在[接口与状态机契约第 3.1、3.1.1 节](../architecture/06-dataset-publication-control-contract.md#3-状态机)维护。本 ADR 不复制第二套迁移表；MySQL 持久化模型只描述其存储实现。ADR-0005 整体仍为 Proposed，本文记录的是本次已确认的状态机决策方向，不代表 Doris 物理能力或完整发布协议已验收。

## 4. 不在本 ADR 冻结的事项

- Dataset Publication Control 的具体 DDL、字段类型/长度、索引、部署资源和 Published Pointer 的物理持久化位置；首个 Flyway V1 已生成九张控制表及关系约束，但尚未在本地 MySQL 8.0.46 执行验证。逻辑表模型及事务边界提议见接口契约第 10 节。模块归属已提议为 U03 Platform Management。
- Doris 版本、物理表/分区布局、分桶、写入 API 和具体原子操作；候选方案和 DORIS-01 至 DORIS-12 验证矩阵见接口契约第 11 节，尚无目标环境验证结果。
- Dataset Version、Publication ID 和 Manifest 的最终字段格式；逻辑状态机与内部接口提议见[接口与状态机契约](../architecture/06-dataset-publication-control-contract.md)，不代表具体 JSON Schema 已冻结。
- 各数据集业务主键、写入模式和质量规则。
- 暂存对象、历史版本、Manifest 和审计记录的具体保留期限。
- 发布、回滚和人工处置的具体审批角色。
- 跨多个 Dataset 的全局一致性快照及 Dataset Group/Publication Batch；首期明确不承诺。

上述事项必须通过目标 Doris 版本验证和后续数据模型/运维专项确定，不得把待验证能力写成已支持。

## 5. 影响与约束

- Worker 不拥有正式数据集的可见性控制权。
- Doris 中存在数据不等于数据已发布。
- Task Control 接受执行结果不等于 Dataset Publication Control 发布数据。
- 任何未被 Task Control 接受的 attempt 都不得发布。
- Data Service 不得绕过 Published Pointer 查询暂存数据。
- 首期发布权威必须唯一；逻辑模块可以先与现有服务同部署。
- 本 ADR 获批不代表 Doris 原子发布能力已经通过验证或已经实现。

## 6. 验收条件

1. Worker 无法直接修改 Published Pointer。
2. 不同 attempt 的物理写入相互隔离。
3. 旧 fencingToken 对应的输出不能发布或覆盖当前可见版本。
4. Manifest 对象集合、身份、版本、摘要和统计可以验证。
5. 必需校验失败时，查询端仍看到前一已发布版本。
6. 发布切换具备可重复验证的原子可见性语义。
7. 重复 Publication ID 不创建重复逻辑发布版本。
8. 查询固定 Dataset Version，不在单次查询内混用发布前后版本。
9. 回滚只切换指针，不覆盖历史版本，并留下审计。
10. 对目标 Doris 版本和部署形态完成暂存隔离、并发发布、查询可见性、失败恢复和回滚验证。

## 7. 评审记录

- 当前状态：Proposed，尚未批准。\n- 实施规则补充：成功执行结果接受事实不可被静默追溯撤销；Publication 历史 COMMITTED 不受后续 Pointer 推进影响；PREPARED 与 Pointer 的恢复裁决按接口契约 4.6–4.8 执行。
- 批准人、批准日期和评审结论：待项目负责人确认。
- Doris 物理实现须经目标版本验证；Write Intent 状态机以[Dataset Publication Control 接口与状态机契约 V1.4](../architecture/06-dataset-publication-control-contract.md)为唯一迁移定义来源；ADR-0005 整体仍为 Proposed。
- 首期模块归属和发布原子单位已有提议方案，仍须项目负责人评审批准。
