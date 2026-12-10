# Worker Runner Orchestrator 第一版实施说明

- **状态**：Implemented (one-item orchestration; no queue poller)
- **日期**：2026-12-10
- **适用决策**：[ADR-0006：Worker Runtime 执行领取与 Runner 生命周期](../decisions/ADR-0006-worker-runtime-execution-claim-and-runner-lifecycle.md)
- **实施批次**：Batch 1D-3

## 1. 执行链路

本批新增 `WorkerExecutionRunner.runOne(...)`，每次最多处理一个已登记 Work Item：

1. 调用 Claim Repository 领取 READY 或已过期 Work Item。
2. 通过当前 Claim 条件更新进入 RUNNING。
3. 启动独立 Heartbeat，按调用方提供的续租间隔续租。
4. 加载并校验 Registration Snapshot。
5. 按 Snapshot.taskType 解析 Executor。
6. 调用 Executor，Executor 仅获得不可变 Snapshot。
7. 停止 Heartbeat，等待正在执行的续租操作完成。
8. 如果续租期间丢失 Claim，拒绝继续提交；否则将 Executor 结果转换为现有 `ExecutionResultRequest`。
9. 调用 Claim-aware Result Service，由其完成 Generation-aware 输出写入和 Result + Outbox + Work Item 原子提交。

`runOne` 返回 null 表示当前没有可领取工作。它不是轮询器；调用方如何调度、并发调用和服务关闭排空，留待后续执行循环设计。

## 2. Heartbeat 与失权处理

- Lease Duration 和 Heartbeat Interval 必须由调用方显式提供；Heartbeat Interval 必须小于 Lease Duration。
- 每个正在执行的 Work Item 使用独立的守护 Heartbeat 线程，避免多个执行任务共用一个续租线程造成相互阻塞。
- 续租成功后，Runner 持有更新后的 Claim 快照；结果提交使用该快照。
- 任何续租异常均按保守策略视为当前 Runner 已失去 Claim。Executor 可能无法安全中断，因此 Runner 等它返回，但不再提交结果。
- 停止 Heartbeat 时先取消后续调度，再等待正在执行的续租临界区结束，避免用旧 Claim 快照提交。
- 若执行器抛出异常，本批不擅自将其转换为 FAILED 业务结果，也不执行自动重试；Work Item 保持 RUNNING，等待租约到期后由既有接管机制恢复。执行器可能被再次调用，因此仍是至少一次调用语义。

## 3. 事务与副作用边界

- Claim、Start、Heartbeat、Result Commit 均由现有 Repository/Service 管理各自短事务。
- Executor 执行期间不持有数据库事务或行锁。
- Executor 不接触 Claim Token、Claim Generation、Runner ID、数据库、Repository、输出目录或发布指针。
- 成功输出仅作为结果数据返回，由 Claim-aware Result Service 在最终 Claim 校验之后交给 Generation-aware Output Writer。
- 结果服务再次校验 Claim 并原子提交 Worker Result、Outbox、Work Item 状态；Runner 不绕过此边界。
- 若租约在 Executor 返回后、结果事务开始前到期，结果服务会拒绝过期 Claim。若已接管，Generation/Token fencing 同样拒绝旧 Runner。

## 4. 明确未实现

- 定时队列轮询、Runner 池和最大并发配置；
- 生产 Lease/Heartbeat 参数默认值；
- Executor 超时、强制终止和取消协议；
- 执行失败自动重试、backoff、DLT 和最大次数；
- 进程关闭时的执行排空/中断策略；
- 真实业务 Pipeline、Doris 写入与 Dataset Publication。

ADR-0006 仍为 Proposed。本批不改变 ADR 状态，也不把当前 one-item orchestration 宣称为生产级调度器。

## 5. 验收

单元测试覆盖：空队列、成功结果、失败结果、Claim 丢失后禁止提交、Executor 抛异常时不伪造失败结果、非法租约参数。现有真实 MySQL Claim/Result 集成测试继续覆盖底层并发领取、续租、接管和原子结果提交；本批不声称已完成真实 MySQL + Kafka 的端到端 Runner 崩溃恢复测试。
