# ADR-0009：Pipeline 定义与不可变版本管理

- 状态：Accepted
- 日期：2026-12-17
- 决策范围：Pipeline Service 的定义身份、版本快照、生命周期与 Task Control 引用契约
- 上位依据：[应用架构设计 V1.0](../architecture/02-application-architecture.md)、[总体架构设计 V1.0](../architecture/01-overall-architecture.md)

## 1. 背景

Pipeline Service 当前只有 Spring Boot 启动骨架。应用架构已将 Pipeline 定义与版本管理归属 Pipeline Service，并要求 Worker 按任务固定的 `pipelineId` / `pipelineVersion` 读取处理定义。Task Control 当前任务执行契约已使用这两个字符串字段，并拒绝 `latest` 作为版本引用。

首期需要建立可持久化、可被精确引用的最小版本注册能力，而不是先建设 DAG/工作流引擎。

## 2. 决策

### 2.1 定义身份

- Pipeline Definition 使用稳定、不可变的 `pipelineId`（UUID 字符串）。
- Definition 保存可变的管理元数据（首期仅名称、描述和创建/更新时间）。
- Definition 不直接承载可执行逻辑；处理配置归属于版本快照。

### 2.2 不可变版本快照

- 每次创建版本都追加一个新版本，不提供更新既有版本正文的 API。
- `pipelineVersion` 使用 `v1`、`v2` 等单调递增标识，与 Task Control 已有字符串引用兼容。
- 每个版本保存完整 JSON snapshot、SHA-256 digest、创建时间和生命周期状态。
- Snapshot 以创建时持久化的 JSON 内容为准；摘要按持久化的 UTF-8 字节计算。读取时返回原始快照内容和摘要，不重新解释或重写正文。
- 同一 Definition 的版本分配在数据库事务中锁定 Definition 行，确保并发创建不会分配重复版本号。

### 2.3 最小生命周期

版本状态及允许转换：

`DRAFT -> PUBLISHED -> RETIRED`

- 创建版本时状态为 `DRAFT`。
- 仅 `DRAFT` 可发布为 `PUBLISHED`。
- 仅 `PUBLISHED` 可退役为 `RETIRED`。
- 版本正文、版本号和摘要在所有状态下不可修改。
- 退役只阻止新任务绑定该版本，不删除快照；已有任务仍可按精确版本读取。
- 不提供删除版本、覆盖发布版本、恢复退役版本或隐式 latest 解析。

### 2.4 Task Control / Worker 引用契约

- Task Control 创建任务时必须持有明确的 `pipelineId` 与 `pipelineVersion`，禁止 `latest`。
- 任务创建方应先通过 Pipeline Service 确认指定版本为 `PUBLISHED`，然后将精确版本写入任务执行上下文。
- Worker 只按任务携带的精确版本读取 snapshot；不得自行解析最新版本。
- Pipeline Service 不消费 Ingestion 事件、不创建任务、不调度、不执行，也不维护任务状态。

### 2.5 首期 API 边界

首期提供内部 REST 能力：

- 创建 Pipeline Definition。
- 为 Definition 创建新版本快照。
- 发布指定 DRAFT 版本。
- 退役指定 PUBLISHED 版本。
- 按 `pipelineId + pipelineVersion` 查询版本元数据和快照。

API 的具体路径、请求/响应 DTO 和错误码由实现中的稳定内部接口确定；不将其提升为跨服务 Maven DTO，直到出现实际共享契约消费者。

### 2.6 持久化与隔离

- Pipeline 使用独立 MySQL Schema 和独立数据库账号，不复用其他服务的业务表或 Repository。
- DDL 由 Pipeline 模块 Flyway 管理。
- 版本分配、快照插入与摘要保存在同一本地事务中。
- 读取和发布/退役操作必须针对精确版本；并发状态转换采用数据库条件更新/CAS，避免重复或非法转换。

## 3. 明确不做

- DAG 节点/边建模、图调度、条件分支和并行编排。
- 脚本执行、SQL 执行、算子运行和插件加载。
- Pipeline 自动触发任务、订阅 Ingestion Topic 或维护 Task 状态。
- 自动把 `latest` 解析为某个版本。
- 版本正文原地编辑、删除或覆盖。
- 复杂权限/审批/发布流水线；首期沿用内部服务访问边界。

## 4. 验收标准

1. Definition 可创建并持久化，稳定 ID 不随版本变化。
2. 同一 Definition 可追加多个版本，版本号单调递增。
3. 并发创建版本不会产生重复版本号。
4. Snapshot 创建后不可修改，digest 与实际 UTF-8 字节一致。
5. 生命周期只允许 DRAFT→PUBLISHED→RETIRED；非法转换被拒绝。
6. 退役版本仍可按精确版本读取，但不可再用于新任务绑定。
7. API 不提供 latest 解析，Task Control 现有精确字符串字段无需破坏性变更。
8. Pipeline 不依赖 Task Control、Worker 或 Ingestion 的内部代码，不承担其职责。

## 5. 后续实施

按最小闭环依次实现 MySQL/Flyway 持久化、内部 REST API、服务级测试、真实 MySQL 集成验证，再由 Task Control 在任务创建路径接入精确版本状态校验。该 ADR 不代表上述实现已完成。
