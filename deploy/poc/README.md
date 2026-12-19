# Doris ODS Order POC 编排

## 脚本

- [`ods-publication-orchestrate.sh`](ods-publication-orchestrate.sh)：`dataset.poc.ods-orders` 发布闭环编排。默认 **dry-run**（只读 Accepted Result / Pointer）；`--execute` 才会创建 Write Intent 并继续后续写步骤。

## 前置（在编排之外完成）

1. `POST /internal/tasks`（Task Control）创建并等待任务 `SUCCEEDED`。
2. 从 Task Control 查询 `GET /internal/tasks/{taskId}/attempts/{attemptId}/accepted-result?fencingToken=&eventId=` 取得 **AcceptedExecutionResult**（含 `outputManifestRef`）。
3. 对 Manifest 原始文件计算 SHA-256，作为登记参数（与 CI 相同，不由客户端伪造 ref）。

## 运行配置核对（真实 ODS 执行）

使用 `deploy/compose/compose.doris-poc.override.yaml` 时确认：

| 项 | 说明 |
|----|------|
| `PLATFORM_DORIS_ENABLED=true` | PM / Worker / DS |
| `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED=false` | 真实 Worker 执行（默认 override 为 mock，执行前需改） |
| `WORKER_RUNTIME_RUNNER_ENABLED=true` | 需要 Runner 领取任务时 |
| Worker 与 PM 共享 worker-output volume | Manifest Registration 读取 `localmanifest://` |
| `platform.poc.bootstrap.enabled=true` | PM / DS 登记 ODS Contract 与 Query |
| Doris 库 | `data_platform_poc`（隔离 POC，非 `trade_warehouse`） |
| ODS storage profile | `doris-ods-order-poc-v1` |

默认 `compose.yaml` 不依赖 Alienware Doris；POC Doris 仅通过 override 与环境变量启用。

## 环境变量

- `TASK_CONTROL_BASE_URL`（默认 `http://127.0.0.1:8087`）
- `PLATFORM_MANAGEMENT_BASE_URL`（默认 `http://127.0.0.1:8083`）
- `ODS_PUBLICATION_ACTOR_ID` / `ODS_PUBLICATION_CALLER_SCOPE`

不在脚本或仓库中保存密码；Doris 密码走 Compose secrets。