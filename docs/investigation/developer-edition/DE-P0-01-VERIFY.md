# DE-P0-01-VERIFY：Developer Edition 现有真实数据链路验证

> **文档类型**：只读调查 / 运行验证记录（非权威，默认不加载）。不构成 ADR，不覆盖 `docs/architecture/` 与 `docs/development/` 中的权威设计。  
> **主题归属**：Developer Edition 现有实现的 dev 环境真实链路验证。  
> **权威性**：记录。结论仅对下方核验基准与本轮运行窗口有效。  
> **维护责任**：本文件为一次性验证产物；代码、配置、CI 或 dev 基础设施变更后需重跑，不得把本文当作持续基线。  
> **准入说明**：长期价值为本 HEAD 在已部署 dev 基础设施上的真实链路证据（含通过项、失败项与阻塞项）。现有 `DE-AUDIT-03` 只做源码审计、未连接运行环境，不能替代本次核验。按任务要求只新增本文件，未改 `docs/README.md`。  
> **本轮明确未做**：未修改任何 Java / SQL / YAML / Shell / Compose / CI；未新建业务功能；未启动或停止九个服务进程；未启用 Runner / Manifest / Bootstrap / sourceId 路由；未删除或清理已有数据；未做全库清空或破坏性 DDL；未提交或推送 Git；未开始 P0-02 来源适配器开发。

状态口径：

| 状态 | 用法 |
|---|---|
| PASS | 本轮有可复核的运行证据，结论成立 |
| FAIL | 已执行，结果与验收不符 |
| BLOCKED | 因配置缺失、安全边界或前置未满足而停止该段，未继续扩大范围 |
| NOT RUN | 未执行；通常被上游 BLOCKED 挡住 |

---

## 1. 分支与代码基准

| 项 | 实测 |
|---|---|
| 仓库 | `david606/data-platform`（`origin` = `git@github.com:david606/data-platform.git`） |
| 核验日期 | 2026-12-22 |
| 当前分支 | `feature/idea-developer-edition` |
| 当前 HEAD | `e8b7b6bb4ed7ba542714785d6324bcad154644f8` |
| HEAD 说明 | `docs(investigation): add DE-AUDIT-03 business and production gap assessment` |
| 远端跟踪 | `origin/feature/idea-developer-edition` |
| 与远端同步 | ahead 0 / behind 0（已 `git fetch origin`） |
| 工作区（核验前） | 干净；无已跟踪改动、无未跟踪可见文件 |
| 本轮是否提交 / 推送 | 否 |

### 1.1 与 DE-AUDIT-03 的关系

| 项 | 事实 |
|---|---|
| DE-AUDIT-03 审计 HEAD | `1a0138bb078fae309eb6d4adc401a98dfb2f2f1a` |
| `1a0138bb..e8b7b6bb` | 仅新增本目录下的 DE-AUDIT-03 文档（+619 行） |
| Java / SQL / YAML / Compose / CI | 与 DE-AUDIT-03 审计基准 **完全一致** |
| DE-AUDIT-03 未做 | 未连接 MySQL / Kafka / Nacos / Doris，未启动服务，未跑链路 |
| 本轮补上 | 对已部署 dev 基础设施 + 本机已运行九服务做运行核验 |

因此：DE-AUDIT-03 仍是源码缺口的权威对照；本文是同一代码基准上的 **首次 dev 运行证据**，不推翻审计中的代码结论。

CI 不监听本分支（`.github/workflows/ci.yml` 的 `on.push.branches` 为 `main`、`feat/08-04c-http-client-adr`、`architecture/data-write-publication-v1`、`feature/data-service-doris-reader`）。本 HEAD 没有 GitHub Actions 闭环证据。

---

## 2. 总评

**现有平台未能在当前运行配置下完整跑通：**

Gateway → Ingestion → MySQL → Kafka → Task Control → Worker Runtime → Doris Writer → Platform Management 发布 → Data Service 查询。

已证实的最远真实节点：

```text
内部 Ingestion 202 → ingestion_record + Outbox PUBLISHED
→ Kafka dp.ingestion.record-accepted.v1（partition=1, offset=1）
→ Task Control 消费后因 sourceId 路由为空，5 次重试后进入 DLT
→ 未创建 Task / Attempt
→ Worker 未领取
→ Doris 无本轮行
→ 无 Manifest / Validation / Publication / Pointer
```

整体判定：**FAIL（被配置开关阻塞，不是 Doris 端口误判，也不是 LocalFile/Mock 冒充通过）。**

---

## 3. 九个服务启动情况

本轮 **未重启、未停止** 已有进程。九个服务在核验开始时已经以独立 Java 进程监听，全部 `SPRING_PROFILES_ACTIVE=dev`，EnvFile 指向 `deploy/environments/.env.active` → `.env.dev`。

| 服务 | PID | 启动类 | 端口 | `/actuator/health` | `/actuator/health/readiness` | 判定 |
|---|---|---|---|---|---|---|
| gateway | 25856 | `com.mtx.dataplatform.gateway.Application` | 8081 | UP | UP | PASS |
| identity | 25884 | `com.mtx.dataplatform.identity.Application` | 8082 | UP | UP | PASS |
| platform-management | 25863 | `com.mtx.dataplatform.platformmanagement.Application` | 8083 | UP | UP | PASS |
| ingestion | 25859 | `com.mtx.dataplatform.ingestion.Application` | 8084 | UP | UP | PASS |
| pipeline | 25850 | `com.mtx.dataplatform.pipeline.Application` | 8085 | UP | UP | PASS |
| scheduler | 25888 | `com.mtx.dataplatform.scheduler.Application` | 8086 | UP | UP | PASS |
| task-control | 25891 | `com.mtx.dataplatform.taskcontrol.Application` | 8087 | UP | UP | PASS |
| worker-runtime | 25852 | `com.mtx.dataplatform.workerruntime.Application` | 8088 | UP | UP | PASS |
| data-service | 25854 | `com.mtx.dataplatform.dataservice.Application` | 8089 | UP | UP | PASS |

Scheduler 进程健康 **PASS**，业务职责仍为空壳（与 DE-AUDIT-03 一致）；本轮不把它当作链路节点失败。

---

## 4. 服务发现与基础设施连接

### 4.1 Nacos

| 项 | 实测 | 判定 |
|---|---|---|
| 地址 | `192.168.1.50:8848`（进程环境 `NACOS_SERVER_ADDR`） | — |
| 就绪 | `GET /nacos/v1/console/health/readiness` → `200 OK` | PASS |
| 鉴权 | `POST /nacos/v1/auth/login` → `200`，返回 accessToken | PASS |
| 未认证查询 | `GET /nacos/v1/ns/instance/list?serviceName=gateway` → `403`，`user not found!` | PASS |
| 九服务注册 | 认证后每服务 1 个 healthy 实例，IP `192.168.1.85`，端口 8081–8089 | PASS |

### 4.2 同一套 dev 基础设施

进程环境与 TCP/应用账号探测一致。九个服务指向 **同一套** 主机，不是本机 Docker 的 `127.0.0.1:3306 / 19092`。

| 组件 | 进程配置（无秘密） | 探测 | 判定 |
|---|---|---|---|
| MySQL | `jdbc:mysql://192.168.1.50:3306/{ingestion,task_control,worker_runtime,platform_management,data_service,pipeline}_db` | 六个应用账号均可 `SELECT DATABASE()`；主机名 `dp`，版本 `8.0.46` | PASS |
| Kafka | `KAFKA_BOOTSTRAP_SERVERS=192.168.1.51:9092` | `192.168.1.51:9092` TCP OPEN；Outbox 写出 broker partition/offset 且 Task Control 消费同一 offset | PASS |
| Nacos | 见上 | 见上 | PASS |
| Doris | `DORIS_ENABLED=true`，`jdbc:mysql://192.168.1.50:9030/data_platform_poc`，用户 `root`，密码空 | TCP OPEN；JDBC 连上库 `data_platform_poc`；三张 POC 表存在 | PASS（连通与表存在，**不是**写入功能验收） |

本机 `127.0.0.1:3306 / 8848 / 19092` 也处于 OPEN，但 **当前九服务进程未使用它们**。

---

## 5. 实际使用的关键配置项（不含秘密）

来源：运行中进程环境 + `deploy/environments/.env.dev` 键名（不输出值）+ 各服务 `application*.yml` 默认值。

| 配置项 | 运行值 | 说明 | 判定 |
|---|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `dev` | 九服务相同 | PASS |
| `NACOS_DISCOVERY_ENABLED` | `true` | Gateway `lb://ingestion` / `lb://data-service` 依赖发现 | PASS |
| `DORIS_ENABLED` | `true` | PM / Worker / Data Service 的 `application-dev.yml` 默认亦为 true | PASS |
| `DORIS_JDBC_URL` | `jdbc:mysql://192.168.1.50:9030/data_platform_poc` | Writer / Verifier / Reader 共用 | PASS |
| `WORKER_OUTPUT_ROOT` / `PLATFORM_MANIFEST_ROOT` / `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` | `/Users/waynegao/.data-platform/dev` | 三目录合一；目录存在且为空 | PASS（路径一致） |
| `WORKER_RUNTIME_RUNNER_ENABLED` | **未设置** → 默认 `false` | `.env.dev` 也缺该键（example 为 false） | **BLOCKED** |
| `WORKER_RUNTIME_RUNNER_LEASE_DURATION` | **未设置** | example 也没有该键；Runner Bean 要求正数 Duration | **BLOCKED** |
| `WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL` | **未设置** | 同上；且必须 `< lease` | **BLOCKED** |
| `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED` | **未设置** → 默认 `false` | OrderWorkerExecutor 在 mock=false 时生效 | PASS（默认正确） |
| `PLATFORM_POC_BOOTSTRAP_ENABLED` | **未设置** → 默认 `false` | PM 契约 0 行；Data Service 查询定义 0 行 | **BLOCKED** |
| `PLATFORM_MANIFEST_REGISTRATION_ENABLED` | **未设置** → 默认 `false` | Manifest / Validation Controller 不装配 | **BLOCKED** |
| `task-control.ingestion.routes` | `{}`；进程无 `TASKCONTROL_INGESTION_ROUTES_*` | 已发布 Pipeline 也不会被消费路径使用 | **BLOCKED** |
| `platform.data-service.local-file-reader-enabled` | dev profile 默认 `true` | Data Service **同时**登记 LOCAL_FILE 与三条 DORIS storage-profile | 记录；本轮查询未走到 Reader |

`.env.dev` 相对 `.env.dev.example` 缺少的键：`WORKER_RUNTIME_RUNNER_ENABLED`、`WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED`、`PLATFORM_POC_BOOTSTRAP_ENABLED`、`PLATFORM_MANIFEST_REGISTRATION_ENABLED`。二者都 **没有** lease / heartbeat 键。

不允许通过改 Java 绕过上述开关。本轮也不改 YAML / env 文件、不重启服务，因此相关下游停止。

---

## 6. CI E2E 真实调用顺序（对照，不是本轮执行）

摘自 `.github/workflows/ci.yml`（本 HEAD）。CI **默认走 LocalFile Manifest**，断言 `localmanifest://`，**不能**当作 Doris 验证。

调用顺序：

1. 一次性 CI 密钥 + `WORKER_RUNTIME_RUNNER_ENABLED=true`、`LEASE=30s`、`HEARTBEAT=5s`、`MOCK=false`
2. Compose 起 MySQL / Kafka Topic / Nacos（鉴权）/ 九个 **应用容器**
3. `PLATFORM_POC_BOOTSTRAP_ENABLED=true`、`PLATFORM_MANIFEST_REGISTRATION_ENABLED=true`
4. 健康检查 + Nacos 注册
5. Gateway：无密钥 401 → 错密钥 401 → `/internal/**` 经 Gateway 404 → 有效 `X-Api-Key` POST `/api/ingestion/events/ORDER`
6. Pipeline：`POST /internal/pipelines` → 创建 version → `.../publish`
7. **重建 Task Control 容器**，注入 `TASKCONTROL_INGESTION_ROUTES_CIE2E_PIPELINEID/VERSION/TASKTYPE=PIPELINE_EXECUTION`
8. 直连 `POST /internal/ingestion/events/ORDER`，`X-Source-Id: cie2e`；重复提交期望 200 + `duplicate=true`
9. MySQL 断言：Ingestion 记录 / Outbox PUBLISHED → Inbox TASK_CREATED → Task SUCCEEDED → Worker RESULT_REPORTED
10. Worker 产物断言 `localmanifest://` + `localobject://`（**非 Doris**）
11. 另一次跨服务任务：Accepted Result → Write Intent → Manifest → Validation → prepare-publication → publish → Pointer → Data Service `dataset.poc.orders` / `orders.search` / `v3`

本轮 **没有** 执行该 CI job，也没有启用上述开关。

---

## 7. Doris Writer / Verifier / Reader 实际存储路径

代码与运行配置一致，**同一 Doris 实例、同一库**。本轮只验证到表存在与 JDBC 可查询，没有本轮写入。

| 角色 | 类 | 物理路径 | JDBC |
|---|---|---|---|
| Worker ODS Order Writer | `DorisOdsOrderWriter` | `INSERT/SELECT data_platform_poc.ods_order_poc`；profile `doris-ods-order-poc-v1` | `192.168.1.50:9030/data_platform_poc` |
| Worker 旧版输出 | `DorisWorkerOutputWriter` | `data_platform_poc.poc_events`；profile `doris-poc-events-v1` | 同上 |
| Worker 支付观察 | `DorisOdsPaymentWriter` | `data_platform_poc.ods_payment_poc` | 同上 |
| PM Verifier | `DorisPhysicalOutputVerifier` | 同上三张表的 `SELECT` / `DESC` | 同上（`platform.doris.enabled=true`） |
| Data Service ODS Order Reader | `DorisOdsOrderPhysicalReader` | `SELECT ... FROM data_platform_poc.ods_order_poc` | 同上 |
| Data Service 旧版 Reader | `DorisPhysicalReader` | `data_platform_poc.poc_events` | 同上 |
| Data Service 支付 Reader | `DorisOdsPaymentPhysicalReader` | `data_platform_poc.ods_payment_poc` | 同上 |

实测表结构（`DESC`，Key=true 为 UNIQUE KEY）：

| 表 | 行数（本轮开始与结束均为） | 判定 |
|---|---|---|
| `poc_events` | 0 | 表存在 PASS；写入 NOT RUN |
| `ods_order_poc` | 0 | 表存在 PASS；写入 NOT RUN |
| `ods_payment_poc` | 0 | 表存在 PASS；写入 NOT RUN |

`SELECT COUNT(*) FROM ods_order_poc WHERE order_id='DE-P0-01-VERIFY-20261222T031746Z'` → 0。

**未把 TCP 9030 OPEN 写成 Doris 功能验证。** 也 **未** 把 LocalFile / MockPhysicalReader 的任何查询成功当作 Doris 通过——本轮查询根本没有返回业务行。

注意：`DorisPhysicalReader` / `LocalFilePhysicalReader` 在读到物理对象后，会把行交给 `MockPhysicalReader` 做过滤分页。这是查询语义复用，不是存储引擎。即便将来查询成功，仍必须用 Manifest 的 `storageEngine=DORIS` + Doris `SELECT` 行来证明来源。

dev profile 下 Data Service 同时启用 `LOCAL_FILE`（`local-worker-output-v1`）与三条 DORIS profile。若将来 Pointer 成员是 `localmanifest://`，查询会走 LocalFile。本轮 Pointer 为空，没有发生这种混淆。

---

## 8. 完整链路逐节点证据

隔离标识见第 12 节。Gateway 认证入口因无可用明文 API Key 改为内部 Ingestion；认证边界单独验证。

### 8.1 Gateway API Key 发送测试 JSON — BLOCKED（认证边界 PASS）

| 步骤 | HTTP | 证据 |
|---|---|---|
| 无 `X-Api-Key` POST `/api/ingestion/events/ORDER` | 401 `UNAUTHORIZED` | PASS |
| 错误 `X-Api-Key` | 401 | PASS |
| 经 Gateway 打 `/internal/ingestion/events/ORDER` | 404 `ROUTE_NOT_FOUND` | PASS |
| Gateway `/actuator/env` | 404 | PASS |
| Gateway readiness | 200 | PASS |
| 无密钥 POST `/api/datasets/.../execute` | 401 | PASS |
| 有效 API Key 经 Gateway 接入本轮 JSON | 未执行 | **BLOCKED** |

阻塞原因：Identity 无内置凭证；明文 secret 不在仓库。本轮不读取 `deploy/compose/secrets/` 中的哈希文件来还原或猜测密钥。`SPRING_CONFIG_ADDITIONAL_LOCATION` 已指向该文件，但没有可安全使用的明文 `X-Api-Key`。

替代路径：直连 Ingestion 内部 API（与 CI E2E 主链路相同，CI 也在 Gateway 鉴权步骤之后改走内部接口）。

### 8.2 Ingestion 原始记录与 Outbox — PASS

| 项 | 值 |
|---|---|
| 首次 POST | `http://127.0.0.1:8084/internal/ingestion/events/ORDER` → **202** |
| `ingestionId` | `3455a827-2b0a-4d7d-976a-0ed954767894` |
| `eventId` | `54a14623-8f6a-4344-8111-bf0d2cbcf9d3` |
| `duplicate` | `false` |
| MySQL `ingestion_record` | 1 行；`payload_sha256=dcfcbf763fdb431c628a1fb6e467cf6906c2011225fe0de9dda1323969bcd325` |
| Outbox | `delivery_status=PUBLISHED`，`broker_partition=1`，`broker_offset=1`，`last_error_code=NULL` |
| 原始字节 | `GET /internal/ingestion/records/{id}/raw-payload` → 200；正文 `{"order_id":"DE-P0-01-VERIFY-20261222T031746Z"}`；头 `X-Payload-SHA256` 与正文 SHA-256 一致 |

### 8.3 Kafka accepted 消息 — PASS

未使用 kafka-console-consumer（本机无 Kafka CLI）。用 Outbox 与 Task Control 消费位点交叉证明：

| 证据 | 值 |
|---|---|
| Outbox | topic 契约默认 `dp.ingestion.record-accepted.v1`；partition 1 / offset 1 / PUBLISHED |
| DLT | `source_topic=dp.ingestion.record-accepted.v1`，`source_partition=1`，`source_offset=1`，`event_id=54a14623-...`，`forwarding_status=CONFIRMED` |
| 与既有 smoke | 旧事件 `1aa232ea-...` 为同一 topic partition **offset 0**；本轮为 **offset 1**，位点连续 |

### 8.4 Task Control 任务及 Attempt — BLOCKED

| 证据 | 值 |
|---|---|
| Inbox | `task_ingestion_event_inbox` 对本 `eventId` 为 0 行 |
| `task_instance` | 全表 0 行 |
| Retry | `attempt_count=5`，`processing_status=DLT_PENDING`，`last_error_code=INGESTION_SOURCE_ROUTE_NOT_CONFIGURED` |
| DLT | 已写入并 CONFIRMED（见上） |

Pipeline 已用现有内部 API **单独发布**（见 8.4.1），但 Task Control 进程 **没有** 把 `dep0verify` 配进 `ingestion.routes`。按照代码，未配置 sourceId 不会建 Task。本轮不重启 Task Control、不写 YAML。

#### 8.4.1 Pipeline 已发布版本 — PASS（元数据，未接入路由）

| 项 | 值 |
|---|---|
| `pipelineId` | `203cdb3f-0a84-430a-9973-c227736524e2` |
| `pipelineVersion` | `v1` |
| HTTP | create 201 → version 201 DRAFT → publish 200 **PUBLISHED** |
| MySQL | `pipeline_definition_version.status=PUBLISHED`，`published_at=2026-12-22 03:17:46.647238` |

这只证明 Pipeline 服务可用。它 **没有** 被 Task Control 引用。

### 8.5 Worker 领取 / 执行 / 结果 — BLOCKED

| 证据 | 值 |
|---|---|
| `worker_execution_work_item` | 0 |
| `worker_execution_request_inbox` | 0 |
| Runner | 进程未设 `WORKER_RUNTIME_RUNNER_ENABLED`；PollingLoop 仅在 `enabled=true` 时装配 |
| 输出目录 | `/Users/waynegao/.data-platform/dev` 存在且为空 |

无 Task 就不会有执行请求。即使有 Task，当前 Runner 关闭也不会领取。

### 8.6 Doris 实际写入 — BLOCKED / NOT RUN

本轮 `order_id` 在 `ods_order_poc` 中 0 行。三张 POC 表总数仍为 0。没有 Worker 输出，就没有 Doris INSERT。

### 8.7 Write Intent / Manifest / Validation / Publication — BLOCKED

| 前置 | 实测 |
|---|---|
| POC Dataset Read Contract | `dataset_read_contract_version` **0 行**（bootstrap 关闭） |
| Query Definition | `query_definition_version` **0 行** |
| Manifest 登记 Bean | `platform.publication.manifest-registration.enabled` 默认 false |
| Write Intent | 全表 0 行 |
| Publication / dataset_version | 0 行 |

用虚构 task/event 探测 `POST /internal/write-intents` 返回 **500**，且 **未插入** write_intent 行。真实发布路径未跑。500 说明失败映射不友好，但本轮不把它升级成发布能力结论。

### 8.8 Published Pointer — PASS（当前为空；发布后指向未验证）

`GET /internal/datasets/dataset.poc.ods-orders/published-version` → 404 `DATASET_NOT_PUBLISHED`。  
`dataset_published_pointer` 0 行。四个 POC 数据集均无已提交 Pointer。

“发布后 Pointer 指向本轮版本”：**NOT RUN**（未发布）。未强行对共享数据集做第一次 publish。

### 8.9 Data Service / Gateway 查询 — BLOCKED（未发布拒绝 PASS）

| 调用 | HTTP | 判定 |
|---|---|---|
| 内部 `ods-orders.search` v1 | 404 `DATASET_NOT_PUBLISHED` | PASS（不可查未发布版本） |
| 内部 `orders.search` v3 | 404 同上 | PASS |
| Gateway 查询无 API Key | 401 | PASS |
| 返回行与本轮 `order_id` 一致 | 无业务行 | **NOT RUN** |
| 证明行来自 Doris 而非 LocalFile/Mock | 无业务行 | **NOT RUN** |

### 8.10 端到端一致性 — FAIL

最终查询没有本轮数据。链路在 Task Control 路由处断开。

---

## 9. 失败与幂等

| 场景 | 结果 | 判定 |
|---|---|---|
| 相同事件重复提交 | 第二次 POST **200**，`duplicate=true`，同一 `ingestionId` / `eventId`；该三元组在 `ingestion_record` 仍为 1 行 | PASS |
| Kafka 消费与任务执行 | Kafka **已被消费**（retry + DLT CONFIRMED，offset 与 Outbox 一致）；**没有** Task | 消费 PASS；任务执行 **BLOCKED** |
| Worker 结果被 Task Control 接收 | 无 Worker 结果 | **NOT RUN** |
| 发布后 Pointer 指向正确版本 | 未发布 | **NOT RUN** |
| Data Service 无法查询未发布版本 | 404 `DATASET_NOT_PUBLISHED` | PASS |
| 未配置 sourceId 的失败路径 | `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED` → 5 次重试 → DLT | PASS（失败语义符合代码） |

未安全执行、因而跳过：

| 项 | 原因 |
|---|---|
| 打开共享 Worker Runner | 可能领取他人 READY 任务；当前虽无 work item，仍需显式授权重启 |
| 向 `dataset.poc.*` 做第一次 publish | 会把共享 Pointer 从“未发布”变成指向本轮版本；本轮没有独立 datasetId 可走现有 API 创建 |
| 用明文 API Key 打 Gateway | 密钥不在可公开上下文中 |
| 停 Pipeline 制造重试恢复 | 会打断正在跑的共享服务，超出“不扩大修改/破坏范围” |

历史数据（未改、未删）：`source_id=dev-smoke` 的 ingestion `ba4bd282-...` / event `1aa232ea-...` 同样因未配置路由进入 DLT。这与本轮失败模式一致，说明缺口在本验证之前已存在。

---

## 10. 未通过项目、阻塞原因与最小修复建议

**等待确认后再改。本轮不实施。**

| ID | 阻塞 | 程度 | 建议（最小，且仍不改可靠性代码） |
|---|---|---|---|
| B1 | Task Control `ingestion.routes` 为空 | **P0 硬阻塞** | 进程环境增加 `TASKCONTROL_INGESTION_ROUTES_DEP0VERIFY_PIPELINEID=203cdb3f-0a84-430a-9973-c227736524e2`、`..._PIPELINEVERSION=v1`、`..._TASKTYPE=PIPELINE_EXECUTION`，**仅重启 task-control**。sourceId 必须是 `dep0verify`（无 `.`/`-`）。不要改 `application.yml` 默认空路由。 |
| B2 | Worker Runner 关闭，且无 lease/heartbeat | **P0 硬阻塞** | 仅对 worker-runtime 设置 `WORKER_RUNTIME_RUNNER_ENABLED=true`、`WORKER_RUNTIME_RUNNER_LEASE_DURATION=30s`、`WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL=5s`、`WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED=false` 后重启。共享 dev 上建议同时设 `WORKER_RUNTIME_RUNNER_TARGET_TASK_ID`（需先有 taskId）或 `MAX_CLAIMS=1`，避免扫到别人的任务。example/env 模板补 lease 键属于后续文档/模板变更，需另批。 |
| B3 | POC bootstrap 关闭，契约与查询定义均为空 | **P0 硬阻塞（发布/查询）** | 重启 platform-management 与 data-service 时设 `PLATFORM_POC_BOOTSTRAP_ENABLED=true`。这会登记 `dataset.poc.*` 契约，不删已有行。 |
| B4 | Manifest 登记关闭 | **P0 硬阻塞（发布）** | `PLATFORM_MANIFEST_REGISTRATION_ENABLED=true` 后重启 platform-management。 |
| B5 | 无明文 Gateway API Key | **P0（Gateway 入口）** | 由持有密钥的人提供已登记 keyId 的明文，或在 gitignore 的 secrets 流程中单独发放。不要把明文写进报告或仓库。内部 Ingestion 已证明接入实现本身可用。 |
| B6 | 发布会占用共享 POC 数据集 Pointer | **P1 隔离** | 当前 Pointer 为空，第一次 publish 会成为全局可见版本。若确认该 dev 库专用于联调，可在 B1–B4 之后对 `dataset.poc.ods-orders` 发布；否则先做隔离 dataset/库。现有 API **不能**在无新 `BusinessDatasetDefinition` 的情况下另起 datasetId。 |
| B7 | Data Service dev profile 同时开 LOCAL_FILE | **P1 证据纯度** | 发布后必须断言 Manifest `storageEngine=DORIS`、locator `doris://data_platform_poc/ods_order_poc/...`，并用 Doris SQL 按 Claim 四元组读回。禁止只凭查询 JSON 判过。 |
| B8 | Write Intent 对无效身份返回 500 | **P2** | 真实路径通了再修错误映射；不阻塞本链路。 |
| B9 | 本分支不在 CI trigger 中 | **P1 回归** | 另批把 `feature/idea-developer-edition` 加入 CI，或保留手动 dev 验证。CI 仍是 LocalFile，不能替代 Doris。 |

不建议：改 Java 写死路由、把默认 Runner 打开进仓库、在共享 `data_platform_poc` 上 DROP/TRUNCATE、把 LocalFile CI 绿当作本轮 Doris 通过。

---

## 11. 判定汇总

| 验收项 | 状态 |
|---|---|
| 分支 / 完整 HEAD SHA / 远端同步 | PASS |
| 与 DE-AUDIT-03 代码基准关系 | PASS（文档提交差 1，代码相同） |
| 提取 CI E2E 顺序与参数 | PASS |
| 九服务独立进程健康 | PASS |
| Nacos 注册与鉴权边界 | PASS |
| 九服务连接同一套 dev MySQL/Kafka/Nacos/Doris | PASS |
| Writer/Verifier/Reader 同一 Doris 实例与表 | PASS（配置与代码）；写入功能 NOT RUN |
| 独立测试标识 | PASS |
| Worker Runner / lease / heartbeat 已准备 | BLOCKED |
| POC bootstrap / Manifest 开关已准备 | BLOCKED |
| sourceId 路由已准备 | BLOCKED |
| Pipeline 可发布 | PASS |
| Gateway API Key 发送本轮 JSON | BLOCKED |
| Ingestion 记录 + Outbox | PASS |
| Kafka accepted | PASS |
| Task Control 创建任务/Attempt | BLOCKED |
| Worker 领取执行 | BLOCKED |
| Doris 写入本轮记录 | BLOCKED |
| Write Intent → Manifest → Validation → Publication | BLOCKED |
| Published Pointer 指向本轮版本 | NOT RUN |
| Data Service 查询且来自 Doris | NOT RUN |
| 重复提交幂等 | PASS |
| 未发布不可查询 | PASS |
| 未修改业务代码 / 未提交 Git | PASS |

---

## 12. 测试数据清单

本轮 **只新增** 下列隔离数据，**未删除** 既有 `dev-smoke` 行。

| 种类 | 标识 |
|---|---|
| sourceId | `dep0verify` |
| sourceInstanceId | `dep0verify1` |
| sourceEventId | `dep0verify-evt-20261222T031746Z` |
| correlationId | `dep0verify-20261222T031746Z` |
| order_id | `DE-P0-01-VERIFY-20261222T031746Z` |
| payload SHA-256 | `dcfcbf763fdb431c628a1fb6e467cf6906c2011225fe0de9dda1323969bcd325` |
| ingestionId | `3455a827-2b0a-4d7d-976a-0ed954767894` |
| ingestion eventId | `54a14623-8f6a-4344-8111-bf0d2cbcf9d3` |
| Kafka | `dp.ingestion.record-accepted.v1` p1 offset 1 |
| pipelineId | `203cdb3f-0a84-430a-9973-c227736524e2` |
| pipelineVersion | `v1` PUBLISHED |
| datasetId | 未新建；未发布 |
| taskId / attemptId | 无 |
| Doris 行 | 无 |

既有未清理数据（保留）：`source_id=dev-smoke`，`ingestion_id=ba4bd282-f240-423e-a389-1de8d89cdce5`，`event_id=1aa232ea-dd63-4315-b4ef-3677c8a65e3e`，Kafka offset 0，DLT CONFIRMED。

---

## 13. Git 是否保持干净

核验过程 **没有** 修改任何已跟踪文件，也 **没有** commit / push。

交付本报告后，工作区预期仅新增未跟踪文件：

`docs/investigation/developer-edition/DE-P0-01-VERIFY.md`

---

## 14. 结论与停止点

当前 HEAD 在已部署 dev 基础设施上可以：

- 独立运行九服务并注册到 Nacos；
- 把隔离 JSON 持久化到 MySQL 并由 Outbox 投递到 Kafka；
- 让 Task Control 消费该消息并以明确错误进入 DLT；
- 拒绝未发布数据集查询；
- 对同一 source 三元组幂等。

当前 HEAD **不能** 在不打开联调开关、不重启 Task Control / Worker / PM / Data Service 的情况下，把该事件变成 Task、Doris 行、已发布 Pointer 和 Data Service 可读结果。

**最小下一步（需确认）：** 仅用环境变量打开 B1–B4，重启相关服务，用同一 `dep0verify` 标识重跑 Worker → Doris → 人工发布 API → 查询，并强制 Doris SQL 对照。  
**不得自行开始 P0-02。**
