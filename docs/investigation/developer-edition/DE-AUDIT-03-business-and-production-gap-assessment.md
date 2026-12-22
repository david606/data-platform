# DE-AUDIT-03：MTX Data Platform Developer Edition 正式业务开发与生产上线功能缺口审计

> **文档类型**：只读调查记录（非权威，默认不加载）。不构成 ADR，不覆盖 `docs/architecture/` 与 `docs/development/` 中的权威设计。  
> **主题归属**：Developer Edition 能力缺口评估。  
> **权威性**：记录。结论仅对下方审计基准有效。  
> **维护责任**：本文件为一次性审计产物；代码、配置或 CI 变更后需重新审计，不得把本文当作持续基线。  
> **准入说明**：长期价值为当前 HEAD 的业务开发 / 真实链路 / 生产上线缺口证据；现有 `DE-AUDIT-02` 针对更早提交 `44121f8`，不能替代本次核验。按任务要求只新增本文件，未改 `docs/README.md`。  
> **本轮明确未做**：未修改任何 Java / SQL / YAML / Shell / Compose / CI；未启动或停止服务；未编译；未运行测试；未连接 MySQL / Kafka / Nacos / Doris；未创建或修改数据库；未提交或推送 Git。

---

## 1. 审计基准

| 项 | 实测 |
|---|---|
| 仓库 | `david606/data-platform`（`origin` = `github.com:david606/data-platform`） |
| 审计日期 | 2026-12-22 |
| 命令 | `git fetch origin` 已执行，成功 |
| 当前分支 | `feature/idea-developer-edition` |
| 当前 HEAD | `1a0138bb078fae309eb6d4adc401a98dfb2f2f1a` |
| 远端跟踪 | `origin/feature/idea-developer-edition` |
| 与远端同步 | ahead 0 / behind 0 |
| `git status --short --branch` | `## feature/idea-developer-edition...origin/feature/idea-developer-edition`（无未提交改动） |
| 工作区 | 干净；审计过程未产生工程文件改动 |

最近提交（节选）：

| SHA | 说明 |
|---|---|
| `1a0138b` | `feat(compose): generate remaining local secrets without overwriting existing files` |
| `0a9105f` | `fix(compose): read MySQL healthcheck password from MYSQL_ROOT_PASSWORD` |
| `6a88cc1` | `docs(investigation): add DE-S0-VERIFY-01 current baseline verification` |
| `4bff4be` | `chore: ignore the local nine-services verification script` |
| `2aa516e` | `feat: deliver business development ready data platform foundation` |

相对 Java 业务代码，本 HEAD 与 `44121f8` / `2aa516e` 之后的应用实现没有新提交。本 HEAD 相对 `DE-AUDIT-02`（`44121f8`）仅确认了两处基础设施脚本/配置变化：MySQL healthcheck 与本地 secrets 生成范围。本文不沿用旧报告结论，所有能力判定均重新对照当前源码。

### 1.1 审计范围

核验对象：根 `pom.xml` 聚合的共享模块与九个应用模块、Flyway、Kafka 契约、Compose/CI、IDEA 启动与开发文档。

| 范围 | 路径 |
|---|---|
| 共享模块 | `platform-bom/`、`platform-contracts/`、`platform-common-core/`、`platform-observability-starter/` |
| 九个服务 | `services/{gateway,identity,platform-management,ingestion,pipeline,scheduler,task-control,worker-runtime,data-service}/` |
| 迁移 | 各服务 `src/main/resources/db/migration/`（29 个 SQL 文件） |
| 部署 | `deploy/compose/`、`deploy/docker/`、`deploy/environments/`、`deploy/dev/`、`.run/` |
| CI | `.github/workflows/ci.yml` |
| 文档（对照，不作事实） | `docs/architecture/`、`docs/development/`、`docs/integration/` |
| 跨服务测试模块 | `integration-tests/`（仅空 POM，无测试源码） |

未核验：任何运行中的 local/dev/生产进程、真实 Doris 连通性、Maven 测试执行结果。用户声明的环境事实见 §1.3，不作为代码实现证据。

### 1.2 状态判定口径

| 状态 | 本审计用法 |
|---|---|
| 已实现且有验证证据 | 有实际实现，且本轮有可核验的运行/测试执行证据 |
| 已实现但未验证 | 有实际实现与测试/CI 设计，但本轮未执行 |
| 部分实现 | 仅覆盖部分路径，不能完整满足目标 |
| 未实现 | 已确认没有实际实现 |
| 待核验 | 证据不足，无法可靠判断 |

本轮未运行测试、未启动 Compose、本分支不在 CI trigger 中。因此**本审计不把“测试类存在”或“CI 在其他分支设计了步骤”判定为已实现且有验证证据**。仓库内测试与 CI 脚本只作为“验证资产存在”的旁证，记在各项“已有测试或验证证据”列。

### 1.3 环境事实（非代码证据）

以下由任务输入声明，**不是**本次代码审计观察到的运行结果：

- **dev**：MySQL、Nacos、Kafka、Doris 已完整部署，可用于整体部署和真实运行验证。
- **local**：MySQL、Nacos、Kafka 使用 Docker；Doris 使用物理机，目前暂时无法验证。local Doris 无法验证不代表 local 整体环境不合格。

本文不会把上述事实写成“代码已验证 Doris/dev 连通”。

---

## 2. 整体架构现状

工程是 Monorepo + 九个可独立启动的 Spring Boot 应用。Control Plane（Gateway / Identity / Platform Management / Pipeline / Scheduler / Task Control）与 Execution Plane（Ingestion / Worker Runtime / Data Service）在模块上已经分开。服务间通信走 REST 或 Kafka，未发现跨服务 Repository / 表访问。

真实可运行闭环（以 `.github/workflows/ci.yml` 设计的步骤为准，**本 HEAD 未执行**）是：

```
JSON POST → Gateway API Key → Ingestion 原始留存 + Outbox
→ Kafka `dp.ingestion.record-accepted.v1`
→ Task Control 按 sourceId 路由 + 校验 Pipeline PUBLISHED + 创建 Task + Outbox
→ Kafka `dp.task.execution-requested.v1`
→ Worker Inbox/Claim/Executor/Writer + 结果 Outbox
→ Kafka 结果 Topic → Task Control Accepted Result
→ 人工/CI 调用 Write Intent → Manifest → Validation → Publish → Pointer
→ Data Service 按 Pointer 查询
```

该闭环当前绑定的是 **POC JSON 订单** 与 **本地文件 Manifest**（CI 断言 `localmanifest://`），不是美团/京东/POS 适配器，也不是 Doris ODS 作为 CI 默认存储。Scheduler 是空壳。Platform Management 没有 Resource/数据源管理包。Identity 只有 API Key 文件，没有用户/角色/权限库。Observability Starter 只有 CorrelationId 过滤器。

九个服务默认 `NACOS_DISCOVERY_ENABLED=true`。Gateway 路由使用 `lb://ingestion` 等，缺 Nacos 时业务入口不能按当前配置工作。

---

## 3. 九个服务的能力清单

端口来自各服务 `application.yml` 的 `server.port` 默认值。启动类均为 `com.mtx.dataplatform.<service>.Application`。

| 服务 | 端口 | 启动类 | 实际职责（对照代码） | 状态 | 空壳？ |
|---|---|---|---|---|---|
| gateway | 8081 | `services/gateway/.../Application.java` | 白名单路由 + API Key 认证过滤器 + 错误体 | 部分实现 | 否 |
| identity | 8082 | `services/identity/.../Application.java` | 内部 `POST /internal/auth/verify`，YAML/配置加载的 API Key 哈希 | 部分实现 | 否（能力窄） |
| platform-management | 8083 | `services/platform-management/.../Application.java` | Dataset Read Contract、Write Intent、Manifest、Validation、Publication、Pointer；POC 发布编排 CLI | 部分实现 | 否 |
| ingestion | 8084 | `services/ingestion/.../Application.java` | ORDER/PAYMENT/REFUND JSON 接收、原始字节落库、Outbox | 部分实现 | 否 |
| pipeline | 8085 | `services/pipeline/.../Application.java` | Definition/不可变 Version/publish/retire 内部 API | 已实现但未验证 | 否 |
| scheduler | 8086 | `services/scheduler/.../Application.java` | 仅启动类 + Nacos + Actuator | 未实现 | **是** |
| task-control | 8087 | `services/task-control/.../Application.java` | Ingestion 消费建 Task、执行请求 Outbox、结果 Inbox/Retry/DLT、fencing | 部分实现 | 否 |
| worker-runtime | 8088 | `services/worker-runtime/.../Application.java` | Kafka 登记、Claim/Lease/Heartbeat、Executor SPI、Writer、结果 Outbox | 部分实现 | 否 |
| data-service | 8089 | `services/data-service/.../Application.java` | Query Definition、Published Pointer 解析、PhysicalReader、查询超时预算 | 部分实现 | 否 |

共享模块：

| 模块 | 实际内容 | 状态 |
|---|---|---|
| `platform-contracts` | 事件信封、Task/Query/Claim 契约、POC Dataset SPI、JSON Schema | 部分实现（POC 数据集，非正式订单/支付/退款模型） |
| `platform-common-core` | 少量无业务类型 | 已实现但未验证 |
| `platform-observability-starter` | `CorrelationIdFilter` + AutoConfiguration | 部分实现 |
| `integration-tests` | 仅 `pom.xml`，`packaging=pom`，无源码 | 未实现 |

服务间真实调用（代码级，非推测）：

| 发起 | 接收 | 机制 | 代码 |
|---|---|---|---|
| Gateway | Identity | HTTP `POST /internal/auth/verify` | `CallerAuthenticationClient` |
| Gateway | Ingestion / Data Service / Platform Management | Spring Cloud Gateway `lb://` 白名单 | `application.yml` routes |
| Ingestion | Kafka | Outbox → `dp.ingestion.record-accepted.v1` | `IngestionOutboxPublisher` |
| Task Control | Pipeline | REST `GET /internal/pipelines/{id}/versions/{v}` | `PipelineVersionClient.requirePublished` |
| Task Control | Kafka | Outbox → `dp.task.execution-requested.v1` | `ExecutionRequestOutboxPublisher` |
| Task Control | Kafka | 消费 ingestion / 结果 Topic | `IngestionRecordAcceptedKafkaConsumer`、`TaskExecutionResultKafkaConsumer` |
| Worker | Kafka | 消费执行请求、发布结果 | `TaskExecutionRequestedKafkaConsumer`、`OutboxPublisher` |
| Worker | Ingestion | REST 取原始 payload + SHA-256 校验 | `IngestionRawPayloadResolver` |
| Data Service | Platform Management | HTTP Pointer + Read Contract | `PlatformManagementPublishedDatasetClient`、`PlatformManagementDatasetReadContractClient` |
| Platform Management | Task Control | POC 编排读取 Accepted Result | `OdsPublicationApi` / CI curl |
| Worker / PM / Data Service | Doris | JDBC，`platform.doris.enabled` 门控 | 各服务 `DorisDataSourceConfiguration` |

未发现服务直接读对方表。Scheduler 对任何服务都没有业务调用。

---

## 4. 完整数据链路逐段映射

每一段统一给出：模块/文件、入口、输入输出与持久化、是否真实实现、测试资产、上下游是否连通。

### 4.1 Gateway / Identity

**状态：部分实现**

| 项 | 证据 |
|---|---|
| 模块 | `services/gateway`、`services/identity` |
| 入口 | Gateway `server.port=8081`；过滤器 `CallerAuthenticationFilter.doFilterInternal`；Identity `InternalAuthenticationController.verify` |
| 调用 | 客户端 `X-Api-Key` → Gateway 调 Identity → 写入 `X-Caller-Id` 后转发白名单路径 |
| 输入 | `X-Api-Key: <keyId>.<secret>`；业务 JSON |
| 输出 | 401 `UNAUTHORIZED` / 503 `AUTHENTICATION_UNAVAILABLE` / 转发下游 |
| 持久化 | Identity **无数据库**。凭证来自 `identity.api-keys`（`ApiKeyCredentialRepository`），典型来源 `deploy/compose/secrets/identity_api_keys.yaml`（只存 SHA-256） |
| 实现 | 路由白名单、认证失败不放行、伪造 `X-Caller-Id` 覆盖：有真实代码 |
| 测试资产 | `GatewayRoutingIntegrationTest`、`GatewayAuthenticationIntegrationTest`、`ApiKeyAuthenticationServiceTest`、`InternalAuthenticationControllerIntegrationTest`；CI 步骤 `Verify Gateway business API authentication boundary` |
| 上下游 | 与 Ingestion / Data Service / Platform Management 的 **查询与接入路径** 已登记。Pipeline、Task Control、Publication 写接口 **不在 Gateway 白名单**，只能走 `/internal/**` |

Gateway 已登记路径（`services/gateway/src/main/resources/application.yml`）：

- `POST /api/ingestion/events/{ORDER,PAYMENT,REFUND}`
- `POST /api/datasets/*/queries/*/versions/*/execute`
- `GET /api/datasets/*/read-resolution`、`resolved-read-context`
- `GET /api/datasets/*/published-version`、`read-contract`

未实现：限流、完整 IAM、403 授权分支（过滤器只做认证）、用户/组织/角色表、操作审计、OpenAPI。

### 4.2 Ingestion

**状态：部分实现**

| 项 | 证据 |
|---|---|
| 入口 | `IngestionEventController.receive`：`POST /internal/ingestion/events/{eventType}` |
| 方法 | `IngestionEventService.ingest` / `ingestInTransaction` |
| 输入 | 头：`X-Source-Id`、`X-Source-Instance-Id`、`X-Source-Event-Id`、`X-Occurred-At`、可选 `X-Correlation-Id`；body：JSON 对象，`application/json`，默认最大 1 MiB |
| 输出 | 新记录 202 + `IngestionReceipt`；幂等重复 200 + `duplicate=true`；摘要冲突 `IngestionConflictException` |
| 持久化 | `ingestion_record`（原始 `LONGBLOB` + SHA-256）；同事务写入 `ingestion_event_outbox` |
| 实现 | 通用 JSON 接入框架真实存在。**没有**来源适配器、签名、form-urlencoded |
| 测试资产 | `IngestionEventControllerIntegrationTest`、`IngestionEventServiceReliabilityIntegrationTest`、`IngestionOutboxKafkaIntegrationTest`、`IngestionOutboxFailureIntegrationTest` |
| 上下游 | 向上：Gateway 或直连 internal。向下：Outbox 投递 `ingestion.record.accepted` v1 |

事件族仅 `BusinessEventType`：`ORDER` / `PAYMENT` / `REFUND`。路径非法返回 `BUSINESS_EVENT_TYPE_UNSUPPORTED`。原始 payload **不解析业务字段**，只校验 JSON object。

幂等键：`(source_id, source_instance_id, business_event_type, source_event_id)`（`V2__add_source_instance_identity.sql`）。

### 4.3 Kafka（Ingestion → Task Control）

**状态：已实现但未验证**

| 项 | 证据 |
|---|---|
| 发布 | `IngestionOutboxPublisher` 轮询 PENDING Outbox，KafkaTemplate 发送 |
| Topic | 默认 `dp.ingestion.record-accepted.v1`（`ingestion.kafka.record-accepted-topic`） |
| 消费 | `IngestionRecordAcceptedKafkaConsumer` |
| 契约 | `platform-contracts/.../schemas/events/ingestion.record.accepted/v1.schema.json`；运行时 `eventType=ingestion.record.accepted` 且 `schemaVersion=1` |
| 失败 | Outbox `PENDING/IN_FLIGHT/PUBLISHED/QUARANTINED`；Task Control 另有 ingestion DLT `dp.ingestion.record-accepted-dead-letter.v1` |
| Topic 预创建 | `compose.infrastructure.yaml` 的 `kafka-topic-init` 创建 10 个 Topic |
| 上下游 | 代码连通。默认 `task-control.ingestion.routes: {}`，**未配置 sourceId 则 Task Control 抛 `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED`** |

### 4.4 Task Control

**状态：部分实现**

| 项 | 证据 |
|---|---|
| 入口（事件） | `IngestionRecordAcceptedService.processInternal` |
| 入口（REST） | `TaskExecutionController`：`POST /internal/tasks`、`POST /internal/tasks/{taskId}/attempts`、`GET .../accepted-result` |
| 路由 | `IngestionSourceRoutes`：sourceId **精确匹配** → `pipelineId` + `pipelineVersion` + `taskType`。调用方不能在事件里指定 Pipeline |
| Pipeline 校验 | `PipelineVersionClient.requirePublished`：只检查版本 `status=PUBLISHED`，**不读取 snapshot 正文** |
| 任务创建 | `TaskExecutionService.createTask`：`task_instance` + `task_attempt` + `task_execution_context_snapshot` + 执行请求 Outbox，同一事务 |
| 结果 | `TaskExecutionResultKafkaConsumer` → Inbox / Retry lease / DLT |
| 持久化 | Flyway V1–V7：task 表、inbox、retry、dead letter、execution request outbox、ingestion event inbox |
| 实现 | 任务权威状态、fencing token、Outbox、消费重试与 DLT 有真实代码 |
| 测试资产 | `ExecutionRequestOutboxKafkaIntegrationTest`、ingestion consumer/broker takeover 集成测试、DLT 单测；CI ingestion→task→worker 步骤 |
| 上下游 | 向上依赖已发布 Pipeline 与非空 routes。向下发执行请求。**失败任务自动补偿/重放 API 未看到**；`allocateNextAttempt` 需显式 REST 调用 |

默认路由为空（`application.yml` 第 93 行 `routes: {}`）。示例注释了 `meituan-waimai`，那是配置样例，不是已接入适配器。

### 4.5 Worker Runtime

**状态：部分实现**

| 项 | 证据 |
|---|---|
| 入口 | `TaskExecutionRequestedKafkaConsumer` 登记 Inbox + Work Item；`WorkerExecutionPollingLoop`（`worker-runtime.runner.enabled=true` 才装配） |
| 执行 | `WorkerExecutionRunner.runOne`：claim → markRunning → load snapshot → resolve executor → 拉取 ingestion 原始字节 → execute → 提交结果 |
| Claim/Lease/Heartbeat | `WorkerExecutionClaimRepository`、`WorkerExecutionRunner.startHeartbeat` |
| Executor | `OrderWorkerExecutor`（`PIPELINE_EXECUTION`，mock=false 时）；`PaymentObservationExecutor`（`PAYMENT_OBSERVATION`）；`MockWorkerExecutor`（mock=true，与 Order 互斥） |
| Writer | `DorisOdsOrderWriter` / `DorisOdsPaymentWriter` + `LocalWorkerOutputWriter`；由 `platform.doris.enabled` 与 output 配置选择 |
| 输出 | 结果 Outbox → `dp.task.execution-succeeded.v1` / `failed` |
| 进程重启 | `TaskExecutionRequestedProcessRestartIntegrationTest` 等测试资产存在 |
| 默认开关 | `application.yml`：`runner.enabled=false`；`lease-duration`/`heartbeat-interval` 默认为空，注释写明必须显式提供。`.env.local.example` / `.env.dev.example` 同样 `WORKER_RUNTIME_RUNNER_ENABLED=false` |

Executor **不读取 Pipeline snapshot JSON**。`OrderWorkerExecutor` 只从输入 JSON 取 `order_id`。`PaymentObservationExecutor` 要求 `order_id`/`pay_type`/`amount`/`currency`。没有 Refund Executor。未知 JSON 字段被忽略，不作为未知域持久化。

### 4.6 Doris Writer

**状态：部分实现**

| 项 | 证据 |
|---|---|
| 连接 | `DorisDataSourceConfiguration` + `DorisProperties`；默认 `platform.doris.enabled=false` |
| 表 | `deploy/dev/doris-poc-schema.sql`、`deploy/compose/doris/ods_order_poc.sql`、`ods_payment_poc.sql`：`poc_events`、`ods_order_poc`、`ods_payment_poc` |
| Writer | `DorisOdsOrderWriter`、`DorisOdsPaymentWriter`、`DorisWorkerOutputWriter` |
| CI 默认路径 | CI E2E 断言 Manifest 为 `localmanifest://.../manifest.json`，查询走 Data Service **内部端口**，不是 Doris IT |
| 测试资产 | 16 个 `DORIS_IT_ENABLED=true` 才运行的集成测试类；CI **未设置**该变量，默认跳过 |
| 上下游 | 代码可写 POC 表。local 默认 Doris 关闭。dev profile 默认 `DORIS_ENABLED=true`（配置事实，非本轮连通证据） |

无 DWD / DIM / DWS / ADS 表或 Java 写入器（全仓 Java/SQL 无这些层的实现）。

### 4.7 Platform Management：发布与 Pointer

**状态：部分实现**

| 项 | 证据 |
|---|---|
| REST | `WriteIntentController` `POST /internal/write-intents`；`ManifestRegistrationController`；`ValidationRunExecutionController`；`DatasetPublicationPreparationController`；`DatasetPublicationController` `POST /internal/publications/{id}/publish`；`PublishedDatasetVersionController` `GET /internal/datasets/{id}/published-version` |
| 编排 | `OdsPublicationOrchestrator` + CLI，**不是** Worker 成功后的自动订阅器 |
| 校验 | `PhysicalOutputIntegrityValidationRule` / V2；`DorisPhysicalOutputVerifier` 按 output type 核验 POC 表 |
| Pointer | `PublishedDatasetVersionResolver` |
| 持久化 | Flyway V1–V14：publication 控制表、contract registry、validation lifecycle 等 |
| Gateway | **不暴露** write-intent / manifest / validation / publish。外部调用方不能经 Gateway 发布 |
| 测试资产 | 大量 publication 集成测试；CI 用 curl 串起 Write Intent → Manifest → Validation → Publish → Pointer |
| 上下游 | 与 Task Control Accepted Result、Worker Manifest、Data Service Pointer 查询在代码和 CI 设计上连通；**运行时需人工或 CI 逐步调用** |

`PLATFORM_POC_BOOTSTRAP_ENABLED` 与 `PLATFORM_MANIFEST_REGISTRATION_ENABLED` 在 local/dev env 示例中为 `false`。未打开时契约/查询启动登记与 Manifest 登记不会按 POC 路径工作。

### 4.8 Data Service 查询

**状态：部分实现**

| 项 | 证据 |
|---|---|
| 入口 | `QueryExecutionController.execute`：`POST /internal/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute` |
| 流程 | `QueryExecutionService.execute`：固定 Published 快照 → 解析 Query Definition → 参数校验 → Logical plan → PhysicalReader |
| Reader | `DorisOdsOrderPhysicalReader`、`DorisOdsPaymentPhysicalReader`、`DorisPhysicalReader`、`LocalFilePhysicalReader`、`MockPhysicalReader`；`platform.doris.enabled=true` 才装配 Doris Reader |
| 超时 | `QueryExecutionTimeoutProperties` 默认 30s 前置预算；Doris Reader 调用 `Statement.setQueryTimeout`。代码注释与 `PhysicalReader` 文档明确：**不表示 `Statement.cancel` 或服务端查询已停止**。超时映射 HTTP 504 `QUERY_EXECUTION_TIMEOUT` |
| 权限 | **不读取 `X-Caller-Id`**。Controller 注释写当前 POC 假定受信任内网 |
| 数据集 | SPI 登记：`WorkerOutputPocDatasetDefinition`、`OdsOrderPocDatasetDefinition`、`OdsOrderV2PocDatasetDefinition`、`OdsPaymentPocDatasetDefinition` |
| local profile | 仅 `local-worker-output-v1` 本地文件，**没有** ODS Doris storage-profile |
| 测试资产 | `QueryExecutionServiceTest`、HTTP 集成测试、Doris Reader 单测与门控 IT |
| 上下游 | 依赖 Pointer + 已发布 Query Definition。CI 查询 `dataset.poc.orders` / `orders.search` / `v3` |

---

## 5. 业务数据接入能力缺口

### 5.1 通用接入框架 vs 具体业务适配器

| 能力 | 状态 | 代码证据 | 已有测试/验证资产 | 影响 | 阻塞业务开发 | 阻塞生产上线 | 最小方案 |
|---|---|---|---|---|---|---|---|
| 外部 JSON 接收 | 已实现但未验证 | `IngestionEventController.receive`、`IngestionEventService.ingest` | Ingestion 集成测试；CI Gateway/internal intake | 可接合成 JSON，不能接官方回调形态 | 否（可先用 JSON 夹具开发） | 是（真实来源不是该协议） | 保持框架；新增来源适配层 |
| 来源身份头 | 已实现但未验证 | 强制 `X-Source-Id` 等 | 控制器集成测试 | 调用方必须按平台头模型改写请求 | 否 | 是（官方回调无这些头） | 适配器内映射为平台头 |
| 幂等与原始留存 | 已实现但未验证 | `ingestion_record` + unique key；`loadRawPayload` | 幂等集成测试；CI duplicate 202/200 | 原始 JSON 可追溯 | 否 | 否（框架足够，缺来源字段） | 无 |
| Outbox / Kafka | 已实现但未验证 | `ingestion_event_outbox`、`IngestionOutboxPublisher` | Outbox Kafka/failure IT | 投递与请求事务分离 | 否 | 否（需运维监控积压） | 无 |
| 回调签名校验 | 未实现 | 全仓 Java 无 HMAC/MD5 `sig` 验签实现 | 无 | 不能把美团等回调当可信事实 | **是（真实来源）** | **是** | 按来源官方规则在适配器验签；失败不 ACK |
| form-urlencoded | 未实现 | `IngestionEventService` 只接受 `application/json` | 无 | 美团外卖已核验回调是 form | **是** | **是** | 适配器收 form，原样留存后再转内部 JSON 事件 |
| 来源 ACK 协议 | 未实现 | 成功返回 `IngestionReceipt` JSON，不是 `{"data":"ok"}` | 无 | 美团要求特定 ACK，否则重推 | **是** | **是** | 适配器在原始持久化成功后返回来源 ACK |
| POS 适配 | 未实现 | 无 POS 包/类 | 无 | 无法接 POS | 若 POS 为首期来源则是 | 是 | 单独立项，不要先做空插件平台 |
| 京东外卖适配 | 未实现 | 无 | 无 | 无法接京东 | 若为首期来源则是 | 是 | 同上 |
| 美团外卖适配 | 未实现 | 仅文档 `docs/integration/meituan-waimai-ingestion.md` 与脱敏样本；无 Java 适配器 | 无代码测试 | 文档是实施输入，不是已交付能力 | **是（若美团为第一来源）** | **是** | 按该文档做接收适配，不把旧 trade-flow 代码当实现 |
| 淘宝适配 | 未实现 | 无 | 无 | 无法接淘宝 | 若为首期来源则是 | 是 | 同上 |
| 标准化映射 | 部分实现 | `OrderWorkerExecutor` / `PaymentObservationExecutor` 只认 POC 字段名 | Executor 单测 | 真实报文字段对不上会 `INPUT_VALIDATION` 失败 | **是（真实报文）** | **是** | 在 Executor 或独立 mapper 中按来源映射；保留原始证据 |
| 金额域模型 | 部分实现 | `OdsPaymentPocRow.normalizeAmount`；支付观察不是支付流水 | `OdsPaymentPocRowTest` | 美团无支付交易号，当前契约已避免伪造流水 | 否（观察模型可先用） | 正式支付流水仍缺 | 保持观察/流水分离；正式支付模型另开 datasetId |
| 未知字段 | 部分实现 | Jackson 读已知字段，其余丢弃 | Executor 测试未覆盖未知字段留存 | 来源新增字段会丢失 | 否（开发夹具） | 是（审计/对账） | 原始层已留存 body；标准化层记录 unmapped 可选 |
| ODS 写入 | 部分实现 | POC 表 Writer；无正式 ODS 订单/支付/退款模型 | Doris IT 门控 | 只能写 POC 表 | 否（可按指南扩一种类型） | 是（POC 表不是生产模型） | 新 datasetId + 新表，不改已发布 Digest |
| 数据质量 | 部分实现 | Publication 物理完整性校验，非业务 DQ | Validation 测试 | 不检查金额平衡、退款关联原支付等业务规则 | 否 | 是 | 按业务规则加 ValidationRule，不要先做通用 DQ 平台 |
| 契约版本 | 部分实现 | 事件 Schema 在 `platform-contracts/schemas/events/`；业务事件 `ingestion.order.received` 等 schema 存在，但 Ingestion 实际发布的是 `ingestion.record.accepted` | Schema 文件与部分校验测试 | 接入事件版本有登记；来源 payload 无独立 schema 演进流程 | 否 | 部分 | 来源适配器输出再进现有 accepted 信封 |

**缺口（展开）：真实来源适配缺失**

- **缺口描述**：平台只有内部 JSON 摄入，没有 POS/京东/美团/淘宝适配器，也没有签名、form、ACK。
- **当前状态**：未实现（文档与样本不是实现）。
- **代码证据**：`IngestionEventService` 第 59–77 行拒绝非 JSON；Java 无验签类；`docs/integration/meituan-waimai-ingestion.md` 状态为实施输入。
- **已有测试或验证证据**：无适配器测试。本轮未运行任何测试。
- **影响范围**：无法把真实商户回调送进现有 Task/Worker 链路。
- **是否阻塞业务开发**：阻塞“接入真实来源”的开发验收；不阻塞按 POC JSON 模板扩展数据集。
- **是否阻塞正式生产上线**：是。
- **建议的最小解决方案**：选一个第一来源（文档已把美团外卖当候选），做专用接收端：原样留存 → 验签 → 映射平台头与 JSON → 调现有 Ingestion 或内嵌同一事务。不要建设空 SPI 平台。

---

## 6. Pipeline 与任务执行缺口

| 能力 | 状态 | 代码证据 | 测试资产 | 影响 | 阻塞业务开发 | 阻塞生产上线 | 最小方案 |
|---|---|---|---|---|---|---|---|
| Pipeline Definition CRUD | 已实现但未验证 | `PipelineDefinitionController` / `Service` / `Repository` | `PipelineDefinitionIntegrationTest` | 可创建名称/描述 | 否 | 否 | 无 |
| 不可变 Version + digest | 已实现但未验证 | `createVersion` 对原始 snapshot 字符串 SHA-256；状态 DRAFT/PUBLISHED/RETIRED | 同上 | 版本不可变 | 否 | 否 | 无 |
| Snapshot 执行期解析 | 部分实现 | Task Control 只 `requirePublished`；Worker Executor 不读 snapshot | 无“snapshot 驱动转换”测试 | snapshot 目前是不透明 JSON，CI 写入 `{"name":"ci-ingestion-e2e","version":1}` 即可 | 否（taskType 路由已够 POC） | 是（若生产依赖 Pipeline 定义转换） | 明确：首期 snapshot 仅作版本钉住；真正规则放 Executor。或最小 parser 后再用 |
| sourceId 路由 | 部分实现 | `IngestionSourceRoutes` + 启动期 `IngestionSourceRouteValidator`；默认 `routes: {}` | `IngestionSourceRoutesBindingTest`、`IngestionSourceRouteValidatorTest` | 未配置则建不了 Task | **是（完整链路）** | **是** | 为每个真实 sourceId 配已发布 pipeline + taskType；含 `.` 的 key 用 YAML 方括号 |
| Task 创建/状态 | 已实现但未验证 | `TaskExecutionService` | Outbox/结果 IT；CI | 任务权威在 Task Control | 否 | 否 | 无 |
| 调度触发 | 未实现 | `scheduler` 仅 `Application.java`；`pom.xml` 无 XXL-JOB | `ApplicationContextTest` 只验证上下文 | 不能 Cron 补数/拉单 | 事件驱动首期可不阻塞 | 若生产依赖定时拉单则是 | 有真实补数需求再接 XXL-JOB，不要空接 |
| Claim/Lease/Heartbeat/Fencing | 已实现但未验证 | Worker Claim 仓库 + Runner heartbeat；Task `current_fencing_token` | Claim IT、Runner 单测、进程重启 IT | 多 Worker 抢占与结果 fencing 有实现 | 否 | 否（需启用 runner 并设时长） | env 打开 runner 并填 lease/heartbeat |
| Runner 默认关闭 | 部分实现 | `WorkerExecutionPollingLoop` `@ConditionalOnProperty enabled=true`；env 示例为 false | CI 显式打开 | **默认 IDEA 启动后不会执行任务** | **是（完整链路）** | **是** | 在 local/dev 运行配置中启用并给出时长；保持默认安全关闭给测试 |
| 重试（Kafka 消费） | 已实现但未验证 | `TaskExecutionConsumerRetryService` max-attempts=5、lease、DLT | Retry/broker takeover IT | 消费失败可重试/死信 | 否 | 否 | 监控 DLT |
| 失败补偿/重放 | 部分实现 | `allocateNextAttempt` REST；无管理端重放、无自动按失败类别补偿 | 有 allocate 相关测试资产 | 失败任务不会自动再跑 | 否（可手工调 internal API） | 是 | 最小：运维文档 + 已有 allocate API；不要先做通用补偿总线 |
| 幂等 | 已实现但未验证 | Ingestion 幂等；Task ingestion inbox event_id；Worker 结果 DUPLICATE | 多处 IT | 重复投递不重复建成功任务 | 否 | 否 | 无 |

**缺口：Pipeline snapshot 未进入执行语义**

- **缺口描述**：ADR-0009 要求 Task 引用不可变版本。实现已钉住 `pipelineId+pipelineVersion` 并拒绝 `latest`，但 snapshot 正文不参与 Worker 转换。
- **当前状态**：部分实现。
- **代码证据**：`PipelineVersionClient` 只反序列化 `pipelineId/pipelineVersion/status`；`OrderWorkerExecutor.execute` 只用 `taskType` 与输入 JSON。
- **已有测试或验证证据**：Pipeline IT 覆盖生命周期；无 snapshot 字段驱动测试。本轮未执行。
- **影响范围**：程序员若把映射规则写进 snapshot，运行时不会生效。
- **是否阻塞业务开发**：按当前 SPI（改 Executor）不阻塞；按“配置化 Pipeline”预期则阻塞。
- **是否阻塞正式生产上线**：若生产仍用代码内 Executor，可不阻塞；需配置化则阻塞。
- **建议的最小解决方案**：在开发指南中写明 snapshot 首期仅作不可变钉住；映射放 Executor。不要为完整性先做 Pipeline 引擎。

**缺口：Worker Runner 默认不执行**

- **缺口描述**：领取循环默认关闭，且 lease/heartbeat 无默认值。
- **当前状态**：部分实现。
- **代码证据**：`application.yml` `worker-runtime.runner.enabled` 默认 false；`lease-duration`/`heartbeat-interval` 为空。`.env.local.example` 第 77 行、`.env.dev.example` 第 89 行同为 false。CI 则设 `WORKER_RUNTIME_RUNNER_ENABLED=true` 和 30s/5s。
- **已有测试或验证证据**：CI 设计会跑执行；本 HEAD 未跑。
- **影响范围**：按文档复制 env 示例后，接入事件不会被 Worker 处理。
- **是否阻塞业务开发**：阻塞完整链路联调。
- **是否阻塞正式生产上线**：是（生产必须显式开启并设定策略）。
- **建议的最小解决方案**：区分“安全默认关闭”与“DE 联调必须打开”。在启动指南列出必填三项，不要在无时长时静默启动。

---

## 7. Doris 与数据服务缺口

| 能力 | 状态 | 代码证据 | 测试资产 | 影响 | 阻塞业务开发 | 阻塞生产上线 | 最小方案 |
|---|---|---|---|---|---|---|---|
| Doris 连接配置 | 已实现但未验证 | 三服务 `DorisProperties`；local 默认关闭，dev yml 默认 enabled | 门控 IT | 配置存在≠连通 | 否 | 待运行验证 | 按环境打开；local 不把 Alienware 写死为唯一真相 |
| ODS Order POC 写读 | 部分实现 | Writer/Reader/表 DDL；字段只有 order_id + 输入证据 | 单测 + `DORIS_IT_ENABLED` IT | 不是业务订单模型 | 否（模板） | 是 | 新契约新表 |
| ODS Payment 观察写读 | 部分实现 | 同上，含 amount 规范化 | 同上 | 不是支付流水 | 否 | 正式支付则是 | 保持观察模型或新流水数据集 |
| ODS Refund | 未实现 | Ingestion 可收 REFUND 类型；无 Refund Executor/Writer/Reader/表 | 无 | 退款链路在 Worker 之后中断 | 若退款是首期业务则是 | 是 | 按支付观察同样的五扩展点加 REFUND |
| DWD/DIM/DWS/ADS | 未实现 | 无对应 SQL/Java | 无 | 数仓分层未开始 | 否 | 否（不要为完整性立刻全做） | 等 ODS 真实数据稳定后再立项 |
| 发布校验 | 已实现但未验证 | Validation REST + 物理完整性规则 | Validation/Verifier 测试；CI PASSED | 校验物理行与 Manifest | 否 | 部分（缺业务规则） | 先保持物理完整性 |
| Published Pointer | 已实现但未验证 | `PublishedDatasetVersionController` | CI Pointer 断言 | 查询钉住已发布版本 | 否 | 否 | 无 |
| 查询 API | 已实现但未验证 | `QueryExecutionController` | HTTP IT；CI execute | 可查已发布 POC | 否 | 权限不足见下 | 无 |
| 查询权限 | 未实现 | 无 caller 授权校验 | 无 | 任何能打到 internal 或持有 API Key 的调用者可查已暴露数据集 | 否（内网开发） | **是** | 最小：按 callerId 白名单绑定 dataset/query |
| 参数校验 | 已实现但未验证 | `QueryRequestValidator` | `QueryExecutionServiceTest` | 拒绝 SQL/物理 ID | 否 | 否 | 无 |
| JDBC 超时 | 部分实现 | `setQueryTimeout` + 30s 预算 | Reader 单测 verify timeout | 取消/连接池回收未证实 | 否 | 是（ADR-0007 未完成部分） | 先保留预算+statement timeout；取消与 连接池预算单独立项 |
| 稳定分页（ADR-0008） | 部分实现 | Mock/logical reader 有 pageNumber/pageSize；稳定全序/快照固定未完成 | 查询测试存在分页字段 | 大结果集分页语义不保证 | 否 | 视查询规模 | 小结果 POC 可暂用；生产大表再做 |
| local 查询存储 | 部分实现 | `application-local.yml` 只有本地文件 profile | Compose/local 配置测试 | local 默认查不到 Doris ODS | 否 | 否（local≠生产） | 需要 Doris 时用 dev profile 或显式加 storage-profile |
| 自动发布 | 未实现 | 无 Kafka 消费者把 SUCCEEDED 转为 Write Intent | CI/CLI 手工编排 | Worker 成功后数据对查询方不可见 | **是（完整链路）** | **是** | 最小：运维脚本调用已有 internal API（已有 `OdsPublicationOrchestrator`）；或 Task 成功后单次内部调用。不要先做通用发布引擎 |

**缺口：查询无授权、发布非自动**

- **缺口描述**：Data Service 不消费 `X-Caller-Id`；发布依赖 CI/人工逐步调用 internal API。
- **当前状态**：查询权限未实现；发布编排部分实现（API 有，自动触发无）。
- **代码证据**：`QueryExecutionController` 无身份参数；`OdsPublicationOrchestrator` 是独立编排器；Worker Outbox 消费者是 Task Control 而不是 Platform Management。
- **已有测试或验证证据**：CI 用 root 网络直连 8083/8089。本轮未执行。
- **影响范围**：完整“接入→可查询”在开发环境也需要额外发布步骤；生产会裸查。
- **是否阻塞业务开发**：阻塞“写入后立即可查”的联调，除非开发者会跑发布步骤。
- **是否阻塞正式生产上线**：是。
- **建议的最小解决方案**：1) 把 CI 发布步骤写成可重复的运维命令/已有 CLI；2) 查询最小 caller 白名单。不要引入完整 IAM。

---

## 8. 平台管理能力缺口

Platform Management 部署单元按架构应含 Platform / Resource / Metadata / Publication。代码包实际是 `metadata` + `publication` + `doris` + `poc`。

| 能力 | 状态 | 代码证据 | 测试资产 | 影响 | 阻塞业务开发 | 阻塞生产上线 | 最小方案 |
|---|---|---|---|---|---|---|---|
| 数据源管理 | 未实现 | 无 `resource` 包、无数据源 REST、无连接加密存储 | 无 | 不能在平台登记外部系统连接 | 否（凭证可先放 secrets/env） | 是（生产不可把来源密钥散落文档） | 有第二个来源或密钥轮换需求再做最小 Resource 表 |
| Pipeline 管理 | 部分实现 | 能力在 **pipeline 服务** internal API，不在 PM，也无 Gateway 暴露 | Pipeline IT | 管理端不能经 Gateway 维护流程 | 否（可直连 8085） | 是（缺管理面与鉴权） | 需要时在 Gateway 加白名单并走 API Key |
| 任务管理 | 部分实现 | Task Control internal 创建/再尝试/查 Accepted Result；无列表、取消、过滤 | Task IT | 无法运维查看失败任务 | 否 | 是 | 最小只读查询 API（按 taskId/status） |
| 执行/失败记录 | 部分实现 | MySQL 表存在；无管理查询 API | 表结构 + 消费测试 | 只能 SQL 排障 | 否 | 是 | 同上 |
| 数据集管理 | 部分实现 | Contract Bootstrap + GET read-contract；无通用注册 UI/API | Bootstrap IT；CI 检查 PUBLISHED | 新数据集靠代码 SPI + 启动开关 | 否（符合扩展指南） | 部分 | 保持代码登记；生产打开 bootstrap 或迁移登记 |
| 发布管理 | 部分实现 | 完整 internal 状态机；无 Gateway；无自动触发 | CI/单元 | 见 §7 | 是（联调） | 是 | 见 §7 最小方案 |
| 权限与审计 | 未实现 | 无审计表、无操作日志服务 | 无 | 无法追谁发布了什么 | 否 | **是** | 发布 API 已有 `actorId` 字段：先持久化调用方并打日志 |
| 运维接口 | 部分实现 | 各服务 Actuator `health,info`；无积压/DLT/任务面板 | CI readiness | 能探活，不能看 Kafka lag | 否 | 是 | 先用 Kafka/MySQL 现成工具；不要自研观测中心 |

Scheduler 空壳导致“调度配置管理”不存在，见 §6。

---

## 9. 正式生产运行能力缺口

只列当前架构必要项。不引入 Kubernetes、完整 IAM、Flink/Spark 作为本阶段建议。

| 能力 | 状态 | 代码证据 | 测试资产 | 影响 | 阻塞业务开发 | 阻塞生产上线 | 最小方案 |
|---|---|---|---|---|---|---|---|
| 配置与密钥 | 部分实现 | secrets 脚本、gitignore、env 示例、无内置默认 API Key | 脚本可读；本轮未执行 | 本地可生成；无 Vault；生产如何分发未定义 | 否 | **是** | 沿用文件/环境变量注入；禁止把密钥提交 Git；补生产安装清单 |
| 健康检查 | 已实现但未验证 | 九服务 `management.endpoint.health.probes.enabled=true`；暴露 health,info | CI readiness；Gateway 测 `/actuator/env` 404 | 可探活 | 否 | 否 | 无 |
| 优雅关闭 | 部分实现 | Worker Runner `SmartLifecycle` + shutdown-timeout；CI 测 Nacos 反注册；无统一 `preStop`/grace period 配置 | CI deregistration；Runner shutdown 测试 | Worker 在途 Claim 靠 lease 恢复 | 否 | 部分 | 部署时给进程 SIGTERM 等待；依赖已有 lease |
| 日志 | 部分实现 | 标准 Spring 日志 + `CorrelationIdFilter` | 无专项 | 有关联 ID，无统一格式/采集 | 否 | 是 | 先约定 JSON 日志与文件；不要自研日志平台 |
| 指标 | 未实现 | 无 Micrometer 业务指标、无 Prometheus 暴露（Actuator 未 include prometheus） | 无 | 无 QPS/积压/任务失败率 | 否 | **是** | 打开 Actuator prometheus + 少量 Outbox/任务计数 |
| 追踪 | 未实现 | 无 OTel/Zipkin 依赖或配置 | 无 | 跨服务只能靠 correlation id | 否 | 部分 | 先保证头传递；完整 tracing 可 P2 |
| 告警 | 未实现 | 无告警规则 | 无 | 故障靠人看日志 | 否 | **是** | 对 health、Kafka lag、Outbox PENDING、DLT 做最小告警 |
| Flyway | 已实现但未验证 | 各业务服务自有 migration | CI 会起服务从而跑 Flyway（其他分支设计）；本 HEAD 未跑 | 版本化 DDL 存在 | 否 | 部分（缺回滚策略） | 向前兼容迁移；回滚靠备份而非 down script |
| 备份恢复 | 未实现 | 无 MySQL/Doris/Kafka 备份脚本 | 无 | 无法恢复 | 否 | **是** | MySQL dump + Doris 备份按基础设施现有能力，不写进应用 |
| 部署升级回滚 | 部分实现 | `Dockerfile.service` + Compose 九应用；无生产编排 | CI `docker compose up -d --build` | 有容器构建，无生产发布流程 | 否 | **是** | 先固定主机 systemd/compose 发布与镜像标签回滚 |
| 高可用 | 部分实现 | Kafka 消费组、Outbox lease、Worker 多实例可 Claim；Compose/Kafka 单 broker | 部分并发 IT | 开发拓扑≠生产 HA | 否 | **是** | MySQL/Kafka/Doris 用已有多节点；应用无状态水平扩 Worker |
| Kafka 积压恢复 | 部分实现 | `auto-offset-reset=earliest`、manual ack、retry/DLT、reconnect backoff | Consumer IT | 有恢复路径，无积压监控 | 否 | 是 | 监控 consumer lag + DLT |
| Doris 写失败 | 部分实现 | Writer 测试覆盖不确定插入/读回失败（门控 IT） | 门控 IT | 失败可重试同一 Claim | 否 | 是 | 生产打开 Doris；保留 Claim 幂等 |
| 查询超时/容量 | 部分实现 | 见 §7 | 单测 | 无查询并发上限/熔断 | 否 | 是 | 超时 + 小 pageSize；并发限制可后续 |
| 安全认证 | 部分实现 | Gateway API Key；internal 无认证 | Gateway IT | internal 端口若暴露即裸奔 | 否 | **是** | 生产只暴露 Gateway 8081；internal 仅主机网络 |
| 本分支 CI | 未实现 | `ci.yml` `on.push/pull_request.branches` 不含 `feature/idea-developer-edition` 或 `main` 以外的当前工作分支列表含 main 等，**不含本分支** | CI 文件本身 | 本 HEAD 无自动验证 | 否 | 是（发布前无门禁） | 把工作分支或 PR 纳入 CI；不要先删应用 Compose |

Redis：Java 无客户端，当前闭环不依赖。记为对当前闭环不适用，而不是错误实现。

---

## 10. 开发者交付能力缺口

| 能力 | 状态 | 代码证据 | 测试资产 | 影响 | 阻塞业务开发 | 阻塞生产上线 | 最小方案 |
|---|---|---|---|---|---|---|---|
| 九服务独立启动类 | 已实现但未验证 | 九个 `Application.java` + `.run/1-identity`…`9-gateway` + `ALL-services` | 各模块 `ApplicationContextTest` | IDEA 可配 | 否 | 否 | 无 |
| 开发配置 | 部分实现 | `deploy/environments/.env.local.example`、`.env.dev.example`；密码空位需手填；runner/bootstrap 默认 false | 无 | 复制示例后链路不完整 | **是（完整联调）** | 否 | 启动指南列出“联调必开开关”与 lease 值 |
| DB 初始化 | 已实现但未验证 | `deploy/compose/mysql/init`、`upgrade/*.sh`；各服务 Flyway | CI 等待 6 个 schema | 路径清晰 | 否 | 否 | 无 |
| 基础设施启动 | 部分实现 | `compose.infrastructure.yaml`：MySQL+Kafka+topic-init；Nacos 仍在 `compose.yaml` 与九应用一起 | 未在本轮启动 | 需 `--no-deps nacos`，误 `up` 会拉起应用容器占 8081–8089 | 否（有文档命令） | 否 | 文档已给命令；可选把 Nacos 迁入 infrastructure（非本审计实施） |
| MySQL healthcheck | 已实现但未验证 | `compose.infrastructure.yaml` 第 26–30 行：`MYSQL_PWD="$$MYSQL_ROOT_PASSWORD" mysqladmin ping` | 本轮未启动；相对旧审计已修复 | 不再读未挂载 secret 文件 | 否 | 否 | 无 |
| Secrets 生成 | 已实现但未验证 | `create-local-secrets.sh` 生成 7 个库密码、Nacos、gateway token、api-keys yaml、Doris 空密码文件；已存在不覆盖 | 本轮未执行脚本 | 干净机器可一次备齐 | 否 | 否 | 无 |
| 新业务示例 | 部分实现 | `docs/development/business-extension-guide.md` 以支付观察 POC 为模板 | 指南声称人工 Doris 验证，**仓库无支付观察一键脚本** | 程序员可仿 POC 加类型；易误判“真实业务已通” | 部分 | 否 | 指南区分 POC 模板 vs 未实现来源适配 |
| 接口文档 | 部分实现 | `docs/integration/ods-v2-order-query-onboarding.md`；无 OpenAPI/springdoc | 无 | 查询有 curl 示例；管理 API 靠读 Controller | 否 | 部分 | 先维持 Markdown；不要先上 Swagger 平台 |
| 消息契约 | 已实现但未验证 | `platform-contracts/src/main/resources/schemas/events/**` | Schema 示例文件 | 内部事件有 schema | 否 | 否 | 无 |
| 测试可稳定执行 | 部分实现 | 180 个 `*Test.java`，其中 66 个 `*IntegrationTest.java`；16 个 Doris IT 默认跳过；IT 需要本机 MySQL+Kafka | 本轮未执行；本分支无 CI | `mvn verify` 在无基础设施时失败 | 部分 | 是 | 文档已拆 unit/IT/Doris；CI 覆盖工作分支 |
| Mock Executor | 已实现但未验证 | 默认 `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED=false`；Compose doris override 曾用于打开 mock | Registry 测试 | 默认走 Order Executor，与 Mock 互斥 | 否 | 否（生产必须保持 false） | 保持默认 false |
| 扩展指南与 Compose 入口不一致 | 部分实现 | `business-extension-guide.md` §11.5 仍用 `docker compose ... compose.yaml` 起完整链路；IDEA 指南要求只起基础设施 | 无 | 开发者可能再次用容器跑应用 | 是（路径混乱） | 否 | 只改文档口径（非本任务） |

`integration-tests` 模块为空，跨服务测试实际写在各服务模块与 `ci.yml` shell 中。

---

## 11. 已具备能力与待开发能力汇总

### 11.1 状态计数

计数单位为上文清单中的**独立能力项**（服务级能力 + 链路段 + 缺口表行）。同一能力不重复跨节累加到“能力项总数”时，采用下面这组去重后的审计对象：

| 状态 | 数量 | 含义 |
|---|---|---|
| 已实现且有验证证据 | **0** | 本轮未执行测试或运行，按口径不能给此状态 |
| 已实现但未验证 | **28** | 有完整实现与测试/CI 设计，本轮未跑 |
| 部分实现 | **31** | 框架或 POC 路径存在，不满足正式业务/生产 |
| 未实现 | **22** | 确认无实现（含 Scheduler 业务、来源适配、IAM、DWD 等） |
| 待核验 | **2** | local/dev 基础设施真实连通性（用户环境事实，非本轮代码证据） |

以上为审计对象计数，便于跟踪，不是工作量估计。

本 HEAD 相对 `DE-AUDIT-02` 已在代码/配置中关闭的旧缺口（仍未运行验证）：

1. MySQL Compose healthcheck 改为读取 `MYSQL_ROOT_PASSWORD`（`0a9105f`）。
2. `create-local-secrets.sh` 补齐 pipeline 密码、Identity token/API Key、Doris 密码文件（`1a0138b`）。

Java 业务能力与 `2aa516e` 基础交付相同。

### 11.2 程序员现在可以直接开发什么

可以立即开展、且不依赖未实现适配器的工作：

1. **按支付观察 POC 模板新增一种内部数据集类型**（Contract + SPI 一行 + Executor + Writer/Reader + Doris DDL + sourceId 路由）。路径见 `docs/development/business-extension-guide.md`。输入必须是平台 JSON，字段由自己的 Executor 定义。
2. **用 Pipeline internal API 创建并发布版本**，把 `sourceId` 配进 `task-control.ingestion.routes`。
3. **用 Gateway API Key 投 POC JSON**（ORDER/PAYMENT/REFUND 族），走原始留存与 Kafka。
4. **在打开 runner/bootstrap/manifest 开关后**，联调 Task → Worker →（本地文件或 Doris POC 表）→ 手工发布 → Data Service 查询。
5. **阅读并实现第一来源适配器**（建议美团，文档已有报文约束），作为新代码，而不是“平台已有插件”。

不能当作已具备的业务开发前提：

- 把美团/京东/POS/淘宝回调直接打到现有 `/api/ingestion/events/*` 并期望成功 ACK。
- 得到正式订单/支付流水/退款事实表（DWD 及正式 ODS）。
- 在默认 env 示例下“启动九服务即自动跑通查询”。
- 使用 Scheduler/XXL-JOB、Redis、数仓多层、管理后台。

### 11.3 阻塞完整真实链路的具体问题

1. **无真实来源适配**：无验签、form、来源 ACK、官方字段映射。
2. **默认路由为空**：`task-control.ingestion.routes: {}`。
3. **Worker Runner 默认关闭**，lease/heartbeat 未在 env 示例给出。
4. **POC bootstrap / manifest 登记默认关闭**。
5. **发布不会在任务成功后自动发生**；Gateway 也不暴露发布 API。
6. **Executor 只理解 POC JSON**，真实报文会校验失败。
7. **无 Refund 处理实现**（仅摄入类型）。
8. **CI E2E 走本地文件 Manifest**，不能代替 Doris 真实链路证据。
9. **local profile Data Service 只有本地文件 storage-profile**。
10. **本分支不在 CI trigger 中**，完整链路没有针对本 HEAD 的自动证据。

### 11.4 阻塞正式生产上线的具体问题

在 11.3 之外：

1. Identity 仅 API Key 文件，无权限模型；Data Service 无查询授权。
2. `/internal/**` 无认证，生产必须网络隔离。
3. 无指标、告警、备份、生产部署/回滚流程。
4. 单机 Compose Kafka/MySQL 不是 HA。
5. 无操作审计。
6. 无正式 ODS 模型与业务 DQ（退款必须关联原支付等业务规则未编码）。
7. ADR-0007 查询取消与连接池预算未完成。
8. 密钥与配置的生产分发未定义。
9. Scheduler/补数拉单未实现——若来源会丢回调，生产不能只靠推送。

---

## 12. 分阶段开发建议

不建议为架构完整性做大规模重构。不建议现在上 Kubernetes、完整 IAM、Flink/Spark、DolphinScheduler。

### P0：当前业务开发与完整真实链路必须具备

| ID | 项 | 前置条件 | 验收标准 |
|---|---|---|---|
| P0-01 | 联调开关清单：Runner + lease/heartbeat、POC bootstrap、manifest 登记、sourceId 路由 | 已有 Pipeline 发布 API 与 env 文件 | 按清单启动后，一条 POC JSON 可到 Accepted Result；文档与 env 示例一致 |
| P0-02 | 第一来源适配器（建议美团外卖）：form 留存、验签、ACK、映射为现有 Ingestion 契约 | 选定来源与官方文档页；原始样本 | 用脱敏/真实回调可 接收→原始可查→Kafka accepted；错误签名拒绝且不 ACK |
| P0-03 | 真实报文字段 → 现有或新 Executor 映射 | P0-02 | Worker 不再因缺少 `order_id` 这种 POC 字段而失败；原始 SHA 仍可追溯 |
| P0-04 | 可重复的发布步骤（脚本或已有 CLI 对接真实 task） | Accepted Result + Manifest | 不靠阅读 CI yaml 也能发布并使 Data Service 读到行 |
| P0-05 | 明确存储：联调目标是 Doris POC 表还是本地文件，禁止混用证据 | Doris 地址与表 DDL | 同一环境 Writer/Verifier/Reader 使用同一 storage-profile |
| P0-06 | 若首期包含退款：Refund 最小 Executor/Writer/Reader/表 | 退款样本 | REFUND 事件能落到可查询数据集；否则书面排除出 P0 范围 |

P0 **不包含**：DWD 全层、XXL-JOB、Redis、管理 UI。

### P1：真实业务规模化接入

| ID | 项 | 前置条件 | 验收标准 |
|---|---|---|---|
| P1-01 | 多 sourceId 路由与门店/实例隔离 | P0-02 | 两套来源实例幂等键不冲突（已有 `source_instance_id`） |
| P1-02 | 第二来源适配（POS/京东/淘宝按实际顺序） | P0 框架稳定 | 新适配器不改 Ingestion 事务边界 |
| P1-03 | 查询 caller 白名单 | Gateway 已写 `X-Caller-Id` | 未授权 caller 查数据集 403 |
| P1-04 | 任务/失败只读查询 API | Task 表已存在 | 按 taskId/status 可查，不跨库 |
| P1-05 | 发布 actor 审计日志 | Write Intent 已有 actorId | 关键发布动作可追溯 |
| P1-06 | 工作分支纳入 CI | 现有 `ci.yml` | PR/分支跑 verify；Doris IT 仍可门控 |
| P1-07 | 丢单补齐策略 | 来源官方拉单 API 明确 | 只有在推送不够时才引入 Scheduler/XXL-JOB |

### P2：正式生产运行、运维和可靠性

| ID | 项 | 前置条件 | 验收标准 |
|---|---|---|---|
| P2-01 | 生产只暴露 Gateway；internal 主机网络 | 部署拓扑 | 外部扫描 internal 端口失败 |
| P2-02 | 健康 + 少量 Prometheus 指标 + Kafka lag/DLT/Outbox 告警 | 指标端点 | 积压与 DLT 能叫醒人 |
| P2-03 | MySQL/Doris 备份恢复演练 | 基础设施权限 | 有恢复 RPO/RTO 记录 |
| P2-04 | 镜像发布与回滚步骤 | Dockerfile 已存在 | 用标签回滚，不依赖 K8s |
| P2-05 | 多实例 Worker + Kafka 多副本（按已有集群） | 现有 Claim/消费组 | 杀一个 Worker，lease 接管且不双写权威状态 |
| P2-06 | 查询超时与容量保护补齐（ADR-0007 剩余） | 现有 budget | 慢查询 504；连接归还有证据 |
| P2-07 | 密钥分发与轮换（API Key 已支持双 keyId） | Identity 文件模型 | 轮换不中断；无默认密钥 |

### P3：未来扩展

| ID | 项 | 前置条件 | 验收标准 |
|---|---|---|---|
| P3-01 | DWD/DIM/DWS/ADS | 真实 ODS 稳定 | 按业务指标立项，不预先建空层 |
| P3-02 | Pipeline snapshot 执行引擎 | 有真实配置化需求 | snapshot 字段有测试证明进入 Executor |
| P3-03 | Resource 数据源管理 | 多来源密钥难于 env 管理 | 凭证不进 Git、不进日志 |
| P3-04 | Redis | 出现短协调/限流硬需求 | 带服务前缀与 TTL |
| P3-05 | 完整 IAM/组织角色 | 多租户管理面需求 | 不阻塞当前 API Key 模型 |
| P3-06 | OpenAPI/管理 UI | 管理 API 稳定 | 派生文档，不另造权威 |
| P3-07 | Kubernetes | 主机部署不够用 | 非首期前置 |
| P3-08 | Flink/Spark | 轻量 Worker 不够 | 按负载评估 |

---

## 附录 A. 本轮检查的关键文件

- 九服务 `Application.java` 与全部 `*Controller.java`
- Gateway `application.yml` 路由、`CallerAuthenticationFilter`
- Identity `ApiKeyAuthenticationService`、`ApiKeyCredentialRepository`
- Ingestion `IngestionEventService`、Flyway V1/V2、Outbox
- Task Control `IngestionRecordAcceptedService`、`IngestionSourceRoutes`、`TaskExecutionService`、`application.yml` routes
- Pipeline `PipelineDefinitionService`、Flyway V1
- Scheduler `Application.java`、`pom.xml`
- Worker `WorkerExecutionRunner`、`WorkerExecutionPollingLoop`、三个 Executor、Doris Writer、`application.yml` runner 开关
- Platform Management 发布 Controllers、`OdsPublicationOrchestrator`、`DorisPhysicalOutputVerifier`
- Data Service `QueryExecutionService`、Readers、`application-local.yml` / `application-dev.yml`
- `platform-contracts` SPI 与 4 个 POC Dataset
- `platform-observability-starter`
- `deploy/compose/compose.infrastructure.yaml`、`compose.yaml`、`create-local-secrets.sh`
- `deploy/environments/.env.local.example`、`.env.dev.example`
- `.run/*.run.xml`
- `.github/workflows/ci.yml`
- `docs/development/idea-local-startup-guide.md`、`business-extension-guide.md`
- `docs/integration/meituan-waimai-ingestion.md`（对照“文档≠实现”）

测试资产规模：180 个 `*Test.java`，66 个 `*IntegrationTest.java`，16 个 `DORIS_IT_ENABLED` 门控类。**均未在本审计执行。**

## 附录 B. Git 状态保持

审计结束前再次执行 `git status --short --branch`：工作区相对 `1a0138bb078fae309eb6d4adc401a98dfb2f2f1a` 仍干净。本文件为唯一拟新增路径；写入后仅应出现该调查记录的未跟踪文件。未执行 commit/push。
