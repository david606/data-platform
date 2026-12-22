# DE-P0-01-WORKER-01：单 Task 定向 Worker 执行验证

> **文档类型**：运行执行记录（非权威，默认不加载）。不构成 ADR。  
> **主题归属**：Developer Edition 现有实现的 dev 环境真实链路验证。  
> **权威性**：记录。结论仅对本轮运行窗口有效。  
> **维护责任**：一次性执行产物。  
> **准入说明**：长期价值为本轮定向 Claim、执行与结果持久化证据。只新增本文件，未改 `docs/README.md`，未改正式代码或配置，未提交 Git。  
> **本轮明确未做**：未改 Java / SQL / YAML / Compose / CI；未启动第二个 Worker；未启动未设置 Target Task ID 的 Runner；未修改另外八个服务；未 Dataset 发布；未 PM Manifest 登记；未改 Published Pointer；未手工 Doris INSERT；未开始 P0-02。

关联：[DE-P0-01-RESUME-01](DE-P0-01-RESUME-01.md)。

状态口径：PASS = 有可复核运行证据。

---

## 1. 结论

**PASS。** 一个定向 Worker Runtime 实例领取并执行了指定 Task；Task Control 接受结果为 `SUCCEEDED`。没有其他 Task 被领取。

Worker 输出 Writer 在 `DORIS_ENABLED=true` 的现有 dev 路径上，把本轮 ODS 行写入 `ods_order_poc`（Claim 四元组隔离）。这是 Worker 结果持久化路径，不是 Dataset 发布。Platform Management 的 Write Intent / Manifest / Pointer 仍为 0。

验证结束后已 SIGTERM 本轮 Worker PID `38095`。另外八个服务 PID 未变，仍 UP。当前 **worker-runtime 未在运行**。

---

## 2. Git 基线

| 项 | 实测 |
|---|---|
| 分支 | `feature/idea-developer-edition` |
| HEAD | `bcd1210c039f58da64660604fb48a2730902effb` |
| 说明 | `docs(investigation): add DE-P0-01-RESUME-01 task creation evidence` |
| 工作区（执行前） | 干净，与 `origin/feature/idea-developer-edition` 同步 |
| 本轮是否提交 / 推送 | 否 |

---

## 3. 配置真实绑定

| 配置项 | 绑定 | 证据 |
|---|---|---|
| `WORKER_RUNTIME_RUNNER_ENABLED` | `worker-runtime.runner.enabled`，默认 false | `application.yml`；`WorkerExecutionPollingLoop` `@ConditionalOnProperty(..., havingValue="true")` |
| `WORKER_RUNTIME_RUNNER_TARGET_TASK_ID` | `worker-runtime.runner.target-task-id` | `application.yml` 第 103 行；`WorkerExecutionPollingLoop` `@Value("${worker-runtime.runner.target-task-id:}")` |
| `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED` | `worker-runtime.executor.mock.enabled` | Mock Bean `havingValue="true"`；`OrderWorkerExecutor` `havingValue="false"` 且 `matchIfMissing=true` |
| `WORKER_RUNTIME_RUNNER_LEASE_DURATION` | `worker-runtime.runner.lease-duration`，**无默认值** | 启用 Runner 时构造期 `requirePositive`，否则 `RUNNER_LEASE_DURATION_INVALID` |
| `WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL` | `worker-runtime.runner.heartbeat-interval`，**无默认值** | 必须为正且 **严格小于** lease，否则 `RUNNER_CONFIGURATION_INVALID` |

Lease / Heartbeat 取值来自 CI 与 [IDEA 本地启动指南](../../development/idea-local-startup-guide.md) 已写明的 `30s` / `5s`，不是杜撰配置名。

---

## 4. Claim 隔离实现

链路：

`WORKER_RUNTIME_RUNNER_TARGET_TASK_ID`
→ `WorkerExecutionPollingLoop.targetTaskId`
→ `WorkerExecutionRunner.claimOne(..., targetTaskId)`
→ `WorkerExecutionClaimRepository.claimNext(runnerId, lease, targetTaskId)`

当 targetTaskId 非空时，**候选查询、FOR UPDATE 锁定、UPDATE 领取** 三条 SQL 都带 `AND task_id = ?`。空 target 才走全局 READY 扫描。不是领到后再过滤。

类注释原文：`非空时，候选查询、锁定复查和更新条件都在 SQL 中限定 task_id，不会先领到其他任务再放弃。`

---

## 5. 启动安全门禁（启动前）

| 条件 | 实测 |
|---|---|
| Target Task ID 配置真实存在 | PASS |
| Claim SQL 限定 taskId | PASS |
| 其他未设 Target 的 Runner | 当时唯一 Worker PID `25852`，`WORKER_RUNTIME_RUNNER_ENABLED` **未设置** → 默认 false；无第二实例 |
| 目标 Task 可领取 | Task Control `RUNNING`；Worker `work_item_id=1` **READY**，`available_at` 已到期；quarantine 0 |
| Pipeline v1 可引用 | `203cdb3f-...` `v1` **PUBLISHED** |
| Mock 关闭 | 未设置 → `OrderWorkerExecutor` 生效 |
| 启动方式 | 只停 PID 25852，用原 IDEA 命令行 + 叠加环境变量 CLI 拉起；未 Compose 重启应用 |

判定：允许启动。

---

## 6. 启动 PID / 方式 / 环境变量

当前 Worker 原为 IDEA 子进程（PPID 1178）。不能改仓库 `.run.xml`，因此沿用 RESUME-01 的可控方式：`SIGTERM` 原进程，同一 Java 21 classpath，只叠加本轮变量。

| 项 | 值 |
|---|---|
| 重启前 PID | 25852（Runner 关闭） |
| 本轮 PID | **38095**（PPID=1） |
| 启动类 | `com.mtx.dataplatform.workerruntime.Application` |
| runnerId | `worker-runtime-8ede1dac-52e7-4a8b-9604-f40596a2f6df` |
| 叠加环境 | `WORKER_RUNTIME_RUNNER_ENABLED=true`；`WORKER_RUNTIME_RUNNER_TARGET_TASK_ID=3476549eb5eb4b4798077dbbc37b310c`；`WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED=false`；`WORKER_RUNTIME_RUNNER_LEASE_DURATION=30s`；`WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL=5s` |
| 未设置 | `TARGET_TASK_ID`（错误名）；未设 `WORKER_RUNTIME_RUNNER_TARGET_ATTEMPT_ID` |
| 日志 | `Worker Runner polling started: runnerId=..., maxConcurrency=1, pollDelay=PT1S, maxClaims=unlimited` |
| 8088 监听 | 仅 PID 38095 |
| 另外八服务 | PID 未变，readiness UP |

验证结束后 **SIGTERM 38095**。8088 已无监听。无残留 Worker Java 进程。

---

## 7. Task / Attempt 执行前后

目标：`taskId=3476549eb5eb4b4798077dbbc37b310c`，`attemptId=744d531999a04e2f97387709bc1260cf`。

| 阶段 | Task Control | Worker work_item |
|---|---|---|
| 启动前 | `RUNNING`，fencing=1 | `READY`，generation=0，无 lease |
| 启动后 | `SUCCEEDED` | `RESULT_REPORTED`，generation=**1** |

时间（UTC）：

- claimed_at `2026-12-22 03:36:01.674201`
- execution_started_at `03:36:01.707693`
- worker result `03:36:02.009990`
- result_reported_at `03:36:02.036699`
- Task attempt completed_at `03:36:03.631968`

Attempt 仍是创建 Task 时的同一条，fencing_token **1**，未另开 Attempt。

---

## 8. Lease / Heartbeat / Fencing

| 项 | 证据 |
|---|---|
| Claim 建立 | `claim_generation=1`，`runner_id=worker-runtime-8ede1dac-...`，`claimed_at` 非空 |
| Lease | RESULT_REPORTED 后 schema 要求 `lease_until=NULL`；执行窗口约 **362ms**，未能采到 CLAIMED/RUNNING 行上的 `lease_until` |
| Heartbeat | 配置 5s < lease 30s，Bean 已装配。执行短于 interval，**没有续租采样**。不能把“未见 heartbeat 行更新”写成 Heartbeat 失败 |
| Fencing | Registration / Doris 行 / Worker result / Task Control report / accepted result 均为 **1** |

---

## 9. Pipeline 执行结果（与 DAG 引擎区分）

Pipeline 服务本轮 **没有** 被当作执行引擎调用。`pipeline_definition_version.snapshot` 仅为：

`{"name": "dep0verify", "purpose": "isolated-verify"}`

Worker 使用 registration.execution_context（含 `pipelineId`/`pipelineVersion=v1`/`taskType=PIPELINE_EXECUTION` 与 Ingestion raw-payload 引用）。实际计算是 **`OrderWorkerExecutor`**（Mock 未装配）：读取 Ingestion 原始 JSON `{"order_id":"DE-P0-01-RESUME-01-20261222T033219Z"}`，产出 ODS Order 输出。

这证明的是 **PIPELINE_EXECUTION 任务类型被真实 Executor 执行**，不是 Pipeline 服务跑 DAG。

---

## 10. 持久化结果

| 存储 | 结果 |
|---|---|
| `worker_execution_result` | 1 行，`outcome=SUCCEEDED`，`event_id=90ca53a6-fedb-49ac-827d-91c500bc0551` |
| `worker_output_registration` | 1 行，fencing=1，generation=1 |
| `worker_event_outbox` | `task.execution.succeeded`，`SENT`，p2 offset 0 |
| Task Control `task_execution_result_report` | `SUCCEEDED` / `ACCEPTED` |
| Task Control `task_accepted_execution_result` | `SUCCEEDED`；`output_manifest_ref=localmanifest://3476549.../744d5319.../1/1/manifest.json` |
| 本地 Manifest | 存在；`storageEngine=DORIS`，locator `doris://data_platform_poc/ods_order_poc/<task>/<attempt>/1/1`，`rowCount=1` |
| Doris `ods_order_poc` | **1 行**，task/attempt/fencing/generation 与本轮一致，`order_id=DE-P0-01-RESUME-01-20261222T033219Z` |
| Doris `poc_events` / `ods_payment_poc` | 0 |
| PM `dataset_write_intent` / `dataset_output_manifest` / `dataset_published_pointer` | 仍为 **0** |

未把 LocalFile 查询成功当作 Doris 通过：Manifest 成员与 Doris `SELECT` 均为本轮四元组。

---

## 11. 非目标 Task

`task_instance` 全表 1 行；`worker_execution_work_item` 全表 1 行且 taskId 即目标。没有其他 READY 被领取。

---

## 12. Worker 最终状态

本轮实例 PID **38095** 已 SIGTERM。8088 无监听。另外八个服务仍 UP：

| 服务 | PID |
|---|---|
| gateway | 25856 |
| identity | 25884 |
| platform-management | 36039 |
| ingestion | 25859 |
| pipeline | 25850 |
| scheduler | 25888 |
| task-control | 36038 |
| data-service | 36040 |

IDEA 中原 `7-worker-runtime` 显示已结束。不要在未设置 Target Task ID 的情况下从 IDEA 再启动 Runner。

---

## 13. 分项判定

| 项 | 状态 |
|---|---|
| Runner 启动并进入 polling | PASS |
| 只 Claim 目标 Task | PASS |
| Task / Attempt 状态变化 | PASS（RUNNING → SUCCEEDED） |
| Pipeline 定义被引用 + OrderWorkerExecutor 执行 | PASS（非 DAG 引擎） |
| 执行结果持久化（MySQL + Outbox + Task Control 接受） | PASS |
| Worker 输出写入 Doris ODS（Claim 隔离行） | 发生；属 Writer 路径，非发布 |
| Dataset 发布 / PM Manifest / Pointer | 未做（仍为 0） |
| Heartbeat 续租采样 | **未验证**（执行 < 5s） |
| 非目标 Task 领取 | 无 |

整体：**PASS**。

---

## 14. 未验证事项

- Heartbeat 在租约窗口内的多次续租。
- 过期 Claim 接管。
- Dataset Validation / Prepare Publication / Publish / Published Pointer。
- Data Service 查询与 Gateway API Key。
- 生产环境。
- 第二个 Worker 实例互斥（本轮禁止启动第二个）。
