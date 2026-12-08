# ADR-0005：数据集写入与发布协议

- **状态**：Proposed（待评审批准）
- **日期**：2026-12-08
- **决策范围**：Worker 输出隔离、Output Manifest、数据集发布权威、Dataset Version、Published Pointer、查询可见性与回滚
- **上位依据**：[总体架构](../architecture/01-overall-architecture.md)、[应用架构](../architecture/02-application-architecture.md)
- **专项依据**：[数据写入与数据集发布架构专项 V1.0](../architecture/05-data-write-and-publication.md)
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

Worker 不能仅依赖本地检查 fencingToken。发布控制能力在接受候选输出和切换 Published Pointer 前必须再次校验 Task Control 已接受的 attempt 身份及当前有效性。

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

## 4. 不在本 ADR 冻结的事项

- Dataset Publication Control 的具体服务归属和数据库表结构。
- Doris 版本、物理表/分区布局、分桶、写入 API 和具体原子操作。
- Dataset Version、Publication ID 和 Manifest 的最终字段格式。
- 各数据集业务主键、写入模式和质量规则。
- 暂存对象、历史版本、Manifest 和审计记录的具体保留期限。
- 发布、回滚和人工处置的具体审批角色。
- 跨多个 Dataset 的全局一致性快照；首期默认不承诺。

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

- 当前状态：Proposed，尚未批准。
- 批准人、批准日期和评审结论：待项目负责人确认。
- Doris 具体实现和服务归属须在实现设计前进一步评审。
