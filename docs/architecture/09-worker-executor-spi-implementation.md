# Worker Executor SPI 最小实施说明

- **状态**：Implemented (SPI and mock implementation only)
- **日期**：2026-12-10
- **适用 ADR**：[ADR-0006：Worker Runtime 执行领取与 Runner 生命周期](../decisions/ADR-0006-worker-runtime-execution-claim-and-runner-lifecycle.md)
- **实施基线**：Batch 1D-2

## 1. 目标与边界

本批建立 Worker Runtime 内部 Executor 扩展点，证明执行能力可按任务类型注册和解析。它不实现 Runner 调度，也不把执行器接入自动执行链路。

当前状态：

`RUNNING Claim → Registration Snapshot Loader →（本批新增）Executor SPI`

尚未连接：

`Executor Result → Generation-aware Output Writer → Claim-aware Result Commit`

这些步骤仍须由后续 Runner Orchestrator 在正确的 Claim 生命周期内协调。

## 2. SPI 契约

- `WorkerExecutor` 声明精确的 `taskType`，并接收只读的 `ExecutionSnapshot`。
- `WorkerExecutionResult` 只表达 `SUCCEEDED` 或 `FAILED` 及对应输出/安全错误字段。
- 成功输出限制为 10 MiB；失败结果不携带输出，必须有符合格式约束的 failure category 和 safe error code。
- `WorkerExecutorRegistry` 按 taskType 精确解析；缺失执行器明确失败，重复 taskType 在应用组合阶段失败，不以 Bean 顺序做隐式选择。
- 第一版使用 Spring Bean 组合，不做动态类加载、脚本执行、远程插件下载或热更新。新增实现只需提供一个 WorkerExecutor Bean，不需要修改 Registry。

## 3. Mock Executor

`MockWorkerExecutor` 默认启用，仅处理现有契约中的 `PIPELINE_EXECUTION` 类型。通过配置切换：

- `SUCCEEDED`：返回配置的模拟输出文本；
- `FAILED`：返回配置的安全失败分类和错误码。

它不写文件、不访问数据库、不生成 Manifest、不发送 Kafka、不修改 Task/Attempt 状态，也不触碰 Published Pointer。输出由未来 Runner 交给既有 Generation-aware Output Writer 和 Claim-aware Result Service。

可控阻塞由测试中的专用 WorkerExecutor 实现，通过 CountDownLatch 控制进入与释放；SPI 本身不创建线程、不决定超时、不提供尚未批准的取消协议。

## 4. 安全与恢复语义

- Executor 只收到不可变 Registration Snapshot，不接收 Claim Token、Claim Generation、Runner ID 或 Repository。
- Worker Claim 的有效性必须由 Runner/Claim Repository/Claim-aware Result Commit 负责；不能把一次 Snapshot Load 当作整个执行期间的 Claim 保证。
- 执行器调用按至少一次语义看待。进程崩溃和租约接管可能导致同一 Attempt 再次调用；本 SPI 不承诺 exactly-once，也不提供业务副作用幂等保证。
- Executor 返回结果不是持久化结果，更不表示 Task Control 接受结果或 Dataset 发布成功。
- 本批没有冻结执行重试、取消、超时、并发上限、租约参数或插件隔离策略。

## 5. 验收

- 按 taskType 解析执行器；未知 taskType 失败关闭。
- 重复 taskType 不能启动成一个不确定的 Registry。
- Mock Executor 的成功和失败结果均满足结构化结果契约。
- 测试专用阻塞 Executor 可被外部测试线程确定性释放，Registry 不自行创建执行线程。
- Executor SPI 和 Mock Executor 目前仅供后续 Runner 编排调用，尚未形成执行闭环。
