# DE-P0-01-RESUME-01：恢复 dev 验证前置链路

> **文档类型**：运行执行记录（非权威，默认不加载）。不构成 ADR，不覆盖权威设计。  
> **主题归属**：Developer Edition 现有实现的 dev 环境真实链路验证。  
> **权威性**：记录。结论仅对本轮运行窗口有效。  
> **维护责任**：一次性执行产物；下一阶段必须等待单独确认后再启动定向 Worker。  
> **准入说明**：长期价值为本轮真实 `taskId` 与重启证据，供 DE-P0-01 后续定向 Worker 验证使用。按任务要求只新增本文件，未改 `docs/README.md`。  
> **本轮明确未做**：未修改 Java / SQL / YAML / Compose / CI / Git；未启动 Worker Runner；未执行 Doris INSERT；未创建 Write Intent；未登记 Manifest；未 Validation / Prepare Publication / Publish；未修改 Published Pointer；未重放 DLT；未开始 P0-02。

关联上一轮：[DE-P0-01-VERIFY](DE-P0-01-VERIFY.md)。本轮只打开 B1 / B3 / B4 的运行环境开关，并发送全新隔离事件。

状态口径：PASS = 有可复核运行证据。

---

## 1. 结论

**本阶段通过。** 新事件已进入 Task Control，Task 创建成功。

下一阶段必须等待单独确认：只启动一个配置了本次真实 `TARGET_TASK_ID` 的 Worker Runtime 实例，执行 Doris 写入验证。

| 项 | 值 |
|---|---|
| 分支 | `feature/idea-developer-edition` |
| HEAD | `cd7f4a63096eb844e575a1e2d9a4b0ca85d370f2` |
| 工作区 | 干净；无代码、配置文件改动（本文件为新增未跟踪记录） |
| `sourceEventId` | `dep0resume-evt-20261222T033219Z` |
| `correlationId` | `dep0resume-20261222T033219Z` |
| `ingestionId` | `74c03aac-b07b-4159-931f-f69e5c7434b0` |
| `eventId` | `cedc3d93-ebe2-465b-bc10-d99458f96fd1` |
| Kafka | `dp.ingestion.record-accepted.v1` partition **1** offset **2** |
| **taskId** | **`3476549eb5eb4b4798077dbbc37b310c`** |
| Pipeline | `203cdb3f-0a84-430a-9973-c227736524e2` / `v1` / `PIPELINE_EXECUTION` |
| Inbox | 1 行，`disposition=TASK_CREATED`，`task_id` 非空 |
| 本事件 DLT | 0 行 |
| 本事件消费账本 | `PROCESSED`，`attempt_count=1`，`last_error_code=NULL`（成功消费，不是失败重试） |
| Worker Runner | 始终关闭；PID `25852` 未重启；`TARGET_TASK_ID` 未设置 |
| Published Pointer | 0 行，未改动 |

---

## 2. 执行前保护检查

九个服务均为 IDEA 子进程（PPID `1178` = IntelliJ IDEA），`SPRING_PROFILES_ACTIVE=dev`，EnvFile → `deploy/environments/.env.active` → `.env.dev`。本地 Compose 只跑 MySQL / Kafka / Nacos 基础设施容器，**没有**九个应用容器。服务实际连接 `192.168.1.50` MySQL/Nacos、`192.168.1.51:9092` Kafka。

| 服务 | 重启前 PID | 端口 | readiness | Nacos 实例 |
|---|---|---|---|---|
| gateway | 25856 | 8081 | UP | `192.168.1.85#8081` × 1 |
| identity | 25884 | 8082 | UP | `192.168.1.85#8082` × 1 |
| platform-management | 25863 | 8083 | UP | `192.168.1.85#8083` × 1 |
| ingestion | 25859 | 8084 | UP | `192.168.1.85#8084` × 1 |
| pipeline | 25850 | 8085 | UP | `192.168.1.85#8085` × 1 |
| scheduler | 25888 | 8086 | UP | `192.168.1.85#8086` × 1 |
| task-control | 25891 | 8087 | UP | `192.168.1.85#8087` × 1 |
| worker-runtime | 25852 | 8088 | UP | `192.168.1.85#8088` × 1 |
| data-service | 25854 | 8089 | UP | `192.168.1.85#8089` × 1 |

| 检查项 | 实测 |
|---|---|
| Task Control / PM / Data Service 实例身份 | 各 1 个 healthy 实例，IP `192.168.1.85`，端口 8087 / 8083 / 8089 |
| Worker Runner | 进程未设置 `WORKER_RUNTIME_RUNNER_ENABLED` → 默认 false |
| Mock Executor | 未设置 → 默认 false |
| `TARGET_TASK_ID` / `WORKER_RUNTIME_RUNNER_TARGET_TASK_ID` | 未设置；无第二个 Worker 进程 |
| Dataset Read Contract | `dataset_read_contract_version` **0 行**（无同身份不同摘要冲突） |
| Query Definition | `query_definition_version` **0 行** |
| Published Pointer | 0 行 |
| 未完成运维 | 九进程自 10:46 起稳定运行，全部 UP；无进行中的重启 |
| 目标 Pipeline | `203cdb3f-...` `v1` **PUBLISHED**（上一轮已发布，本轮未改） |
| 原 DLT | 两行 CONFIRMED（`dev-smoke` offset 0、`VERIFY` offset 1）；**本轮未重放** |

判定：可以只重启三个服务。未改仓库文件；环境变量只注入被重启进程。

---

## 3. 最小重启

启动方式：对 IDEA 子进程 `SIGTERM`，用同一 Java 21 命令行 / classpath / cwd / 原进程环境，叠加本轮开关后由 CLI 拉起。未使用 Docker Compose 重启应用服务。未重启另外六个服务。

| 服务 | 重启前 PID | 重启后 PID | 叠加环境变量（无秘密） |
|---|---|---|---|
| task-control | 25891 | **36038** | `TASKCONTROL_INGESTION_ROUTES_DEP0VERIFY_PIPELINEID=203cdb3f-0a84-430a-9973-c227736524e2`；`..._PIPELINEVERSION=v1`；`..._TASKTYPE=PIPELINE_EXECUTION` |
| platform-management | 25863 | **36039** | `PLATFORM_POC_BOOTSTRAP_ENABLED=true`；`PLATFORM_MANIFEST_REGISTRATION_ENABLED=true` |
| data-service | 25854 | **36040** | `PLATFORM_POC_BOOTSTRAP_ENABLED=true` |

重启后三个进程 PPID=1（脱离 IDEA 会话）。IDEA Run 窗口会显示原进程已结束；不要在 IDEA 里再点一次 Run，否则会端口冲突并丢掉本轮开关。

其余六服务 PID 不变：gateway 25856、identity 25884、ingestion 25859、pipeline 25850、scheduler 25888、worker-runtime **25852**。

重启后九服务 readiness 均为 UP；Nacos 仍各 1 个 healthy 实例。

---

## 4. 重启后核验

### 4.1 Task Control — PASS

- 启动日志：`Ingestion source routes configured: [dep0verify]`
- 进程环境已绑定上述三条 `TASKCONTROL_INGESTION_ROUTES_DEP0VERIFY_*`
- 无 `INGESTION_SOURCE_ROUTE_INVALID` / `INGESTION_SOURCE_ROUTE_KEY_MISBOUND`

### 4.2 Platform Management Bootstrap — PASS（不是“启动成功即过”）

四个 POC 数据集共 **5** 条契约版本（`dataset.poc.orders` 有 v1 与 v2，与代码声明一致）。日志均为 `registrationCreated=true, status=PUBLISHED`，无冲突异常。

| datasetId | contractId | version | schemaVersion | status | digest |
|---|---|---|---|---|---|
| dataset.poc.orders | poc.worker-output | v1 | worker-output-v1 | PUBLISHED | `6be4120aa4efc5f43d5a52ec6e875532da7190735d61c468749e8d5fc595dc88` |
| dataset.poc.orders | poc.worker-output | v2 | worker-output-v2 | PUBLISHED | `8f99d8ef2e6f1ced6476f3085cc1bfd7a145c53a8ca93759d1dba8eb1e492006` |
| dataset.poc.ods-orders | poc.ods-order | v1 | ods-order-poc-v1 | PUBLISHED | `80208bd6d597361b59c766e734ca33974d62e7284673b76cd45e6fc2e3b3c112` |
| dataset.poc.ods-orders-v2 | poc.ods-order-v2 | v1 | ods-order-poc-v2 | PUBLISHED | `53b918decf1cc697b49caaec789b59efd99e1ae52cd0d02192a6866337353c48` |
| dataset.poc.ods-payments | poc.ods-payment | v1 | ods-payment-poc-v1 | PUBLISHED | `81f6946bb759d6d0b97eed3c42b4b5103f0d7f9e5d916903768b574093fb6847` |

`dataset_published_pointer` / `dataset_write_intent` / `dataset_output_manifest` / `dataset_publication` 均为 0。

### 4.3 Manifest Registration 装配 — PASS（未登记 Manifest）

`PLATFORM_MANIFEST_REGISTRATION_ENABLED=true` 已进入 PM 进程环境。空 POST `/internal/write-intents/00000000-0000-0000-0000-000000000000/manifest` 返回 **400** `INVALID_MANIFEST_REGISTRATION`（`manifestRef must not be blank`）。若 Bean 未装配会是 404。探测后 Write Intent / Manifest / Pointer 仍为 0。

### 4.4 Data Service Bootstrap — PASS

| datasetId | queryId | version | status |
|---|---|---|---|
| dataset.poc.orders | orders.search | v1 / v2 / v3 | PUBLISHED |
| dataset.poc.ods-orders | ods-orders.search | v1 / v2 | PUBLISHED |
| dataset.poc.ods-orders-v2 | ods-orders-v2.search | v1 | PUBLISHED |
| dataset.poc.ods-payments | ods-payments.search | v1 | PUBLISHED |

查询服务 readiness UP。未发布数据集，本轮未执行业务查询。

---

## 5. 全新隔离事件与 Task 创建

入口：`POST http://127.0.0.1:8084/internal/ingestion/events/ORDER`（已验证内部入口）。未走 Gateway，未使用明文 API Key。未重放 DLT。

| 字段 | 值 |
|---|---|
| HTTP | **202**，`duplicate=false` |
| sourceId | `dep0verify` |
| sourceInstanceId | `dep0resume1-20261222T033219Z` |
| sourceEventId | `dep0resume-evt-20261222T033219Z` |
| correlationId | `dep0resume-20261222T033219Z` |
| payload | `{"order_id":"DE-P0-01-RESUME-01-20261222T033219Z"}` |
| payload SHA-256 | `1356b3acf936b0a782ece9dcd1488e54fa88e7a67505d7910b75db2128fa26a1` |
| Outbox | `PUBLISHED`，topic `dp.ingestion.record-accepted.v1`，p1 offset **2**（上一轮 VERIFY 为 offset 1） |

只读核验：

```sql
SELECT event_id, disposition, task_id
FROM task_ingestion_event_inbox
WHERE event_id = 'cedc3d93-ebe2-465b-bc10-d99458f96fd1';
```

结果：`TASK_CREATED` / `3476549eb5eb4b4798077dbbc37b310c`。

交叉核验：`task_instance.task_type=PIPELINE_EXECUTION`，`status=RUNNING`；`task_execution_context_snapshot.pipeline_id=203cdb3f-0a84-430a-9973-c227736524e2`，`pipeline_version=v1`。全表 `task_instance` 仅 1 行；该 `source_event_id` 仅 1 条 inbox。Worker `worker_execution_work_item` / `worker_execution_request_inbox` 仍为 0。

---

## 6. 停止点

本阶段到此停止。Worker Runtime 仍关闭。Doris 无本轮写入。未触碰共享 Published Pointer。

**下一阶段（需单独确认）：** 只启动一个 Worker Runtime 实例，设置：

`WORKER_RUNTIME_RUNNER_TARGET_TASK_ID=3476549eb5eb4b4798077dbbc37b310c`

并显式打开 Runner / lease / heartbeat；**不要**启动未设置 `TARGET_TASK_ID` 的共享 Runner。
