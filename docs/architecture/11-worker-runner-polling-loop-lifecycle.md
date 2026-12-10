# Worker Runner Polling Loop 与生命周期实施说明

- **状态**：Implemented (bounded polling loop; opt-in)
- **日期**：2026-12-10
- **实施批次**：Batch 1D-4

## 1. 运行方式

新增 `WorkerExecutionPollingLoop`，作为 Spring `SmartLifecycle` 组件，仅在 `worker-runtime.runner.enabled=true` 时创建。默认关闭，不改变现有 Worker Runtime 启动行为。

Poller 按固定延迟扫描可用 Worker 槽位。每个槽位调用一次 `WorkerExecutionRunner.runOne`，一次最多领取并执行一个 Work Item。空队列时本次调用结束，下一轮等待 Poll Delay，不会形成忙轮询。

## 2. 并发边界

- `max-concurrency` 是本 JVM 的最大并发执行数，允许范围 1–256。
- Worker 使用固定大小线程池和 `SynchronousQueue`，没有无界任务积压队列。
- 调度器通过原子槽位计数控制提交数量；运行中任务未结束前，不会为其重复分配槽位。
- 多个 Worker Runtime 实例仍由数据库 Claim、SKIP LOCKED、租约与 Generation fencing 协调；本地并发上限不是全局并发上限。

## 3. 生命周期

- Spring 启动阶段自动启动 Poller；组件 Phase 设置为较高值，使其较晚启动、较早停止。
- 停止时先关闭 Poller，禁止新 Claim；然后停止接收 Worker 任务并等待已运行任务在配置的 Shutdown Timeout 内完成。
- 超过 Shutdown Timeout 后对剩余 Worker 线程发出 interrupt。Java 无法强制终止不响应中断的 Executor；线程使用 daemon 属性，进程退出后由 Claim 租约恢复未完成 Work Item。Executor 不得把 interrupt 视为可忽略的安全边界。
- 组件不主动把未完成 Work Item 重置为 READY，也不擅自创建新的 Attempt 或自动重试。进程被终止时，RUNNING 工作通过既有租约到期和 Claim 接管恢复。

## 4. 配置

| 配置 | 默认 | 说明 |
|---|---|---|
| `WORKER_RUNTIME_RUNNER_ENABLED` | false | 显式启用轮询 |
| `WORKER_RUNTIME_RUNNER_POLL_DELAY` | 1000ms | 空闲扫描间隔 |
| `WORKER_RUNTIME_RUNNER_MAX_CONCURRENCY` | 1 | 单 JVM 并发执行上限 |
| `WORKER_RUNTIME_RUNNER_LEASE_DURATION` | 无 | 启用时必须显式提供 |
| `WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL` | 无 | 启用时必须显式提供且小于 Lease Duration |
| `WORKER_RUNTIME_RUNNER_SHUTDOWN_TIMEOUT` | 30s | 等待在途任务完成的时间 |

Lease 与 Heartbeat 没有默认值，避免把开发测试数值误认为生产策略。配置值仅是调用 Worker Runner 的本地参数；多实例全局容量、重试、取消和执行超时仍未在本批冻结。

## 5. 验收边界

本批测试覆盖：本地并发上限、无队列积压、停止后不再派发、等待在途执行退出、非法并发/租约配置及重复停止安全。

现有真实 MySQL Claim/Heartbeat/接管/Result 集成测试继续验证底层持久化协议。本批没有声称完成真实 Kafka 入站到 Runner 的生产级端到端负载测试，也没有定义执行失败重试、取消或不响应中断的 Executor 强制终止方案。
