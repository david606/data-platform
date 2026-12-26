# DE-AUDIT-02 Developer Edition 最新基线完整功能差距审计

> **文档类型**：只读调查记录（非权威，默认不加载）。不构成 ADR，不冻结任何架构决策。  
> **状态**：Draft / 待评审。本文件只做只读审计。  
> **审计日期**：2026-12-22  
> **审计基线**：分支 `feature/idea-developer-edition`，HEAD `44121f859f701f2559b4c45ec9d42103e98583f9`  
> **审计方式**：Git 仓库静态阅读 + 配置/脚本/测试/文档对照 + 历史验收资料复核。  
> **本轮明确未做**：未修改 Java / 配置 / Compose / 脚本；未启动或停止任何服务；未编译；未运行测试；未连接数据库或 Doris；未创建或切换分支；未提交 Git。  
> **关联材料**：[B0-01 业务开发就绪度审查](../b0-01-business-development-readiness.md)、[S5-01 Doris E2E CI 可行性评估](../s5-01-doris-e2e-ci-feasibility.md)、[IDEA 本地启动指南](../../development/idea-local-startup-guide.md)、[业务扩展开发指南](../../development/business-extension-guide.md)。历史 F0 / F1 / P1 记录目前不在本基线工作树中，只作为跨提交对照，不作为本基线通过证据。

---

## 1. Git 基线与工作区状态

| 项 | 实测值 |
|---|---|
| 分支 | `feature/idea-developer-edition` |
| HEAD | `44121f859f701f2559b4c45ec9d42103e98583f9` |
| HEAD 提交说明 | `docs(dev): align IDEA startup guide with deploy env files and scripts` |
| 提交时间 | 2026-12-22 09:23:45 +0800 |
| 上游 | **无**。`git rev-parse @{u}` 失败；远端不存在 `origin/feature/idea-developer-edition` |
| 已跟踪文件改动 | 无 |
| 未跟踪文件 | `deploy/dev/verify-nine-services.sh`（文件头写明“本机临时验证用，不提交”） |
| stash | 0 |
| 本机 JDK | Temurin 21.0.13.1（与 `maven.compiler.release=21` 一致） |
| IDEA Project SDK | `.idea/misc.xml` 为 `temurin-21` / `JDK_21`（该目录被 gitignore，只代表本机） |

相对指定基线，工作区只有上述未跟踪脚本。该脚本**不属于** `44121f8`，不得当作已交付能力。

本分支相对共同祖先 `67ba644` 之后的提交只有：

1. `c9e941c` `feat(dev): unify IDEA local/dev env files and host startup wiring`
2. `44121f8` `docs(dev): align IDEA startup guide with deploy env files and scripts`

这两次提交主要改 IDEA 环境文件、`.run/`、dev 初始化脚本和启动文档。Java 业务代码相对 `67ba644` 的变化集中在 Kafka backoff、dev Profile 和少量 `application.yml` 绑定，**没有**新增 Scheduler、DWD 或真实来源接入。

---

## 2. Developer Edition 当前整体完成度判断

**一句话结论：当前工程已经具备可复用的控制面、执行面和查询面代码，也具备 IDEA 九服务启动配置；但它还不是正式、纯净、已在本基线验证通过、可供程序员直接开发真实业务的 Developer Edition。**

分层判断：

| 维度 | 判断 | 依据 |
|---|---|---|
| Maven 九服务骨架 | 已实现 | 根 `pom.xml` 聚合 9 个应用模块 + 4 个共享模块 + 空的 `integration-tests` |
| IDEA 独立启动配置 | 已实现，本基线未复验 | `.run/1-identity.run.xml` … `9-gateway.run.xml` + `ALL-services.run.xml`，EnvFile 指向 `deploy/environments/.env.active` |
| 基础设施 Docker | 已实现 MySQL / Kafka / Nacos / 可选 Doris | `compose.infrastructure.yaml`、`compose.yaml` 中的 `nacos`、`compose.doris-poc.yaml` |
| 应用服务 Docker | 仍然存在 | `compose.yaml` 仍定义九个应用容器；`Dockerfile.service` 仍在仓库中 |
| 控制面发布链路 | 代码完整 | Write Intent / Manifest / Validation / Publication / Pointer |
| 执行面可靠性 | 代码完整 | Outbox / Inbox / Retry / DLT / Claim / Lease / Heartbeat |
| 完整数据链路 | 代码可串，本基线未跑通 | 默认开关关闭；发布仍靠内部 API 或 POC 编排脚本 |
| 真实业务开发 | 不能直接开始 | 只有 JSON 接入、POC 数据集、硬编码核验；Scheduler 空壳；无 DWD/DIM/DWS/ADS |
| 纯净度 | 未达到正式纯净版 | 生产代码仍含 `poc` 包、`MockWorkerExecutor`、POC bootstrap、`deploy/poc/` |
| 本基线验证 | 缺失 | CI 不监听本分支；本轮按约束未启动服务、未跑测试 |

完成度口径：

- **平台底座代码**：大约七成能力已有实现，且不应推倒重来。
- **Developer Edition 交付条件**：未满足。缺的是纯净度、本基线验证、真实来源接入、调度、数仓分层，以及“默认配置即可开发”的闭环。
- **程序员直接开发业务**：目前只能按 POC 模板扩展订单/支付观察数据集，不能接入美团外卖这类真实来源，也不能得到正式订单/支付/退款模型。

---

## 3. 九个应用服务逐项审计

九个服务均存在独立 `Application` 启动类、独立端口和 `.run/` 配置。跨服务 Maven 依赖只指向共享模块。以下状态均以本基线代码为准；**本轮没有启动任何服务**，因此没有一项运行态能力可标为 `IMPLEMENTED_AND_VERIFIED`。

### 3.1 Gateway

| 字段 | 内容 |
|---|---|
| 功能名称 | 业务 API 入口、白名单路由、API Key 入口认证 |
| 所属模块 | `services/gateway` / `gateway-service` |
| 当前状态 | `IMPLEMENTED_NOT_VERIFIED` |
| 代码位置 | `services/gateway/src/main/java/com/mtx/dataplatform/gateway/Application.java`；`.../auth/CallerAuthenticationFilter.java`；`services/gateway/src/main/resources/application.yml` |
| 测试位置 | `GatewayAuthenticationIntegrationTest`、`GatewayRoutingIntegrationTest`、`ApplicationContextTest` |
| 验证证据 | 代码与路由表存在。历史 CI 曾验证 401 / 内部路径隔离，但不是本 SHA。本轮未启动。 |
| 缺失内容 | 默认 `GATEWAY_IDENTITY_VERIFY_URL` 仍是 `http://identity:8082/...`，宿主机必须覆盖。无用户级授权，只有入口 API Key。 |
| 依赖条件 | Nacos、Identity、`IDENTITY_GATEWAY_TOKEN`、API Key 配置 |
| 优先级 | P1 |
| 建议处理 | 保留现有路由与认证；把宿主机默认识别地址改成可本地解析值，或确保 IDEA EnvFile 始终覆盖。本基线补一次 Gateway 启动与 401/202 验证。 |

已实现路由：`ORDER` / `PAYMENT` / `REFUND` 接入，以及数据集查询、read-resolution、published-version、read-contract。`/internal/**` 不经 Gateway 暴露。

### 3.2 Identity

| 字段 | 内容 |
|---|---|
| 功能名称 | API Key 校验与内部认证接口 |
| 所属模块 | `services/identity` / `identity-service` |
| 当前状态 | `PARTIALLY_IMPLEMENTED` |
| 代码位置 | `.../identity/apikey/ApiKeyAuthenticationService.java`；`InternalAuthenticationController.java`；`application.yml` 中 `identity.api-keys: []` |
| 测试位置 | `ApiKeyAuthenticationServiceTest`、`InternalAuthenticationControllerIntegrationTest`、`ApplicationContextTest` |
| 验证证据 | 最小 API Key 认证代码存在。无用户、组织、角色、权限实现。 |
| 缺失内容 | 架构文档中的用户/组织/角色/权限；凭证只来自配置文件，无数据库。 |
| 依赖条件 | `IDENTITY_GATEWAY_TOKEN`；`SPRING_CONFIG_ADDITIONAL_LOCATION` 指向 API Key 哈希表 |
| 优先级 | P1（对“直接开发业务”而言，最小认证可用；完整 Identity 属后续） |
| 建议处理 | 保留现有 API Key 边界，不要重做。完整 IAM 单独立项，不阻塞当前 JSON 接入验证。 |

### 3.3 Platform Management

| 字段 | 内容 |
|---|---|
| 功能名称 | Dataset 发布控制、Read Contract、Doris 物理核验 |
| 所属模块 | `services/platform-management` |
| 当前状态 | `IMPLEMENTED_NOT_VERIFIED` |
| 代码位置 | `WriteIntentController`、`ManifestRegistrationController`、`ValidationRunExecutionController`、`DatasetPublicationController`、`PublishedDatasetVersionController`、`DatasetReadContractController`、`DorisPhysicalOutputVerifier` |
| 测试位置 | 约 41 个测试类，含 `DorisPhysicalOutputVerifierOdsPaymentTest`、`DorisPhysicalOutputVerifierV2IntegrationTest` |
| 验证证据 | Flyway V1–V14 存在（缺 V3/V4 编号，属历史编号空洞）。Manifest 登记默认关闭：`PLATFORM_MANIFEST_REGISTRATION_ENABLED:false`。 |
| 缺失内容 | 物理核验按 `poc_events` / `ods_order_poc` / `ods_payment_poc` 硬编码。无 Platform / Resource 包。契约登记依赖 POC bootstrap。 |
| 依赖条件 | MySQL、可选 Doris、Task Control、可写 `PLATFORM_MANIFEST_ROOT` |
| 优先级 | P1 |
| 建议处理 | 控制面不要重写。新增数据集时先接受“核验分支要改平台代码”这一已知限制，再单独做通用核验。 |

### 3.4 Ingestion

| 字段 | 内容 |
|---|---|
| 功能名称 | JSON 事件接入、原文留存、Outbox 投递 |
| 所属模块 | `services/ingestion` |
| 当前状态 | `PARTIALLY_IMPLEMENTED` |
| 代码位置 | `IngestionEventController`、`IngestionEventService`、`IngestionOutboxPublisher`；Flyway V1/V2 |
| 测试位置 | 6 个测试类，含接入可靠性与 Outbox Kafka 集成测试 |
| 验证证据 | `ORDER` / `PAYMENT` / `REFUND` 枚举存在。服务层强制 `application/json`。 |
| 缺失内容 | form 接入、验签 SPI、来源适配器、字段标准化。REFUND 只能入库，没有后续 Executor。 |
| 依赖条件 | MySQL、Kafka |
| 优先级 | P1 |
| 建议处理 | 保留幂等接入和 Outbox。真实来源接入作为独立增量，不要改已验收的 JSON 原文留存语义。 |

### 3.5 Pipeline

| 字段 | 内容 |
|---|---|
| 功能名称 | Pipeline 定义、不可变版本、发布/退役 |
| 所属模块 | `services/pipeline` |
| 当前状态 | `IMPLEMENTED_NOT_VERIFIED` |
| 代码位置 | `PipelineDefinitionController`、`PipelineDefinitionService`、`PipelineDefinitionRepository`；`V1__create_pipeline_definition_registry.sql` |
| 测试位置 | `PipelineDefinitionIntegrationTest`、`ApplicationContextTest` |
| 验证证据 | REST 已覆盖创建、查询、更新、建版本、发布、退役。Task Control 通过 `PipelineVersionClient.requirePublished()` 校验已发布版本。 |
| 缺失内容 | Pipeline snapshot 只校验 JSON，不驱动 Worker 映射或 Executor 选择。无 Gateway 暴露的管理 API。 |
| 依赖条件 | MySQL；`PIPELINE_DB_PASSWORD` 无默认值 |
| 优先级 | P1 |
| 建议处理 | 不要把 Pipeline 再当空壳重做。下一步只需把“已发布版本”真正接到处理配置，而不是重写注册表。 |

历史 F1-07 曾写 Pipeline 是空骨架。该结论对应 `67ba644` 当时的误判或过时观察，**不适用于当前代码**。当前基线 Pipeline 已有完整内部 API。

### 3.6 Scheduler

| 字段 | 内容 |
|---|---|
| 功能名称 | 定时触发与调度适配 |
| 所属模块 | `services/scheduler` |
| 当前状态 | `NOT_IMPLEMENTED` |
| 代码位置 | 仅 `services/scheduler/src/main/java/com/mtx/dataplatform/scheduler/Application.java` |
| 测试位置 | `ApplicationContextTest`（只验证上下文加载） |
| 验证证据 | 启动类注释写明“当前工程骨架只建立应用入口，不代表调度执行闭环已实现”。全仓无 XXL-JOB 依赖。 |
| 缺失内容 | 调度配置、触发、去重、与 Task Control 的触发契约 |
| 依赖条件 | 若接入 XXL-JOB，还需对应基础设施；当前 Compose 没有 XXL-JOB |
| 优先级 | P1 |
| 建议处理 | 事件驱动链路可不依赖 Scheduler。若 Developer Edition 要求“九服务都有业务职责”，需单独补最小触发闭环，禁止假装已交付。 |

### 3.7 Task Control

| 字段 | 内容 |
|---|---|
| 功能名称 | 任务创建、状态机、Ingestion 消费、执行请求 Outbox、结果接受、Retry / DLT |
| 所属模块 | `services/task-control` |
| 当前状态 | `IMPLEMENTED_NOT_VERIFIED` |
| 代码位置 | `TaskExecutionService`、`IngestionRecordAcceptedService`、`ExecutionRequestOutboxPublisher`、`TaskExecutionInboxService`、`TaskExecutionDeadLetterService`；Flyway V1–V7 |
| 测试位置 | 19 个测试类，含 `ExecutionRequestOutboxKafkaIntegrationTest`、`IngestionSourceRouteValidatorTest` |
| 验证证据 | 代码完整。默认 `task-control.ingestion.routes: {}`。启动期空路由只告警，服务仍可起来；运行期遇到未配置 `sourceId` 会抛 `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED`，事件不会变成任务。默认 Pipeline 地址是 `http://pipeline:8085`。 |
| 缺失内容 | 仓库不附带任何真实 sourceId 路由。发布后的任务不会自动进入 Write Intent。 |
| 依赖条件 | MySQL、Kafka、Pipeline、已配置路由 |
| 优先级 | P0（默认空路由使接入事件无法变成任务） |
| 建议处理 | 保留状态机与可靠性实现。为本地开发提供一条可复制的示例路由，不要改已验收的 fencing / inbox 语义。 |

### 3.8 Worker Runtime

| 字段 | 内容 |
|---|---|
| 功能名称 | 执行请求登记、Claim / Lease / Heartbeat、Executor、本地/Doris 写出、结果 Outbox |
| 所属模块 | `services/worker-runtime` |
| 当前状态 | `IMPLEMENTED_NOT_VERIFIED` |
| 代码位置 | `WorkerExecutionClaimRepository`、`WorkerExecutionRunner`、`WorkerExecutionPollingLoop`、`OrderWorkerExecutor`、`PaymentObservationExecutor`、`MockWorkerExecutor`、`DorisOdsOrderWriter`、`DorisOdsPaymentWriter`、`OutboxPublisher` |
| 测试位置 | 46 个测试类，含 Claim、Outbox、Doris Writer 集成测试 |
| 验证证据 | Runner 默认关闭。Lease / Heartbeat 无默认值。Mock 默认关闭。`OrderWorkerExecutor` 只抽取 `order_id` 生成 ODS Order POC 行。 |
| 缺失内容 | 通用字段映射、退款 Executor、Pipeline snapshot 驱动的处理逻辑。`LocalWorkerOutputWriter` 无条件装配，默认目录 `/var/lib/data-platform/worker-output`。 |
| 依赖条件 | MySQL、Kafka、Ingestion、可写输出目录；启用 Runner 时必须提供 lease/heartbeat |
| 优先级 | P0（默认目录在 macOS 不可写；启用 Runner 但缺 lease 会启动失败） |
| 建议处理 | 保留 Claim / fencing / Outbox。把本机可写目录和 lease 写入 env 模板，再在本基线做一次真实领取验证。 |

### 3.9 Data Service

| 字段 | 内容 |
|---|---|
| 功能名称 | 已发布数据集解析与受控查询 |
| 所属模块 | `services/data-service` |
| 当前状态 | `IMPLEMENTED_NOT_VERIFIED` |
| 代码位置 | `QueryExecutionController`、`PublishedDatasetReadResolutionController`、`LocalFilePhysicalReader`、`DorisPhysicalReader`、`DorisOdsOrderPhysicalReader`、`DorisOdsPaymentPhysicalReader` |
| 测试位置 | 41 个测试类，含 Doris Reader 集成测试（`DORIS_IT_ENABLED` 门控） |
| 验证证据 | 默认 `storage-profiles: []`。`local` 只开 LOCAL_FILE；`dev` 同时声明 LOCAL_FILE 与三条 Doris Profile。 |
| 缺失内容 | 无 Profile 时服务能启动但不能查。稳定分页（ADR-0008）未完成。查询授权仍停在 Gateway API Key。 |
| 依赖条件 | MySQL、Platform Management、对应 Reader 与 Storage Profile |
| 优先级 | P1 |
| 建议处理 | 保留 Pointer → Contract → Reader 失败关闭。IDEA 启动必须带 `local` 或 `dev` Profile，并在本基线复验一次查询。 |

### 3.10 九服务共性

| 检查项 | 结果 |
|---|---|
| 独立启动入口 | 9/9 存在 |
| IDEA Run Configuration | 9/9 存在，主类与模块名已静态核对 |
| EnvFile | 均指向 `deploy/environments/.env.active` |
| 数据库 | 6 个服务有独立库；gateway / identity / scheduler 无 JDBC |
| Flyway | 6 个服务启用 |
| 本基线 IDEA 启动验证 | **未做** |
| Mock / POC | Worker Mock、Data Service 查询复用 `MockPhysicalReader`、多处 POC 命名 |

---

## 4. 基础设施部署与应用服务启动方式核验

### 4.1 基础设施

| 组件 | 状态 | 代码/配置位置 | 说明 |
|---|---|---|---|
| MySQL 8.0.46 | `PARTIALLY_IMPLEMENTED` | `deploy/compose/compose.infrastructure.yaml`；`deploy/compose/mysql/init/01-create-databases.sh` | 首次初始化建 6 个业务库 + test 库。healthcheck 读取 `/run/secrets/mysql_root_password`，但 `mysql` 服务没有 `secrets:` 挂载。另一分支 `4e1d7c7` 已改成读取 `MYSQL_ROOT_PASSWORD` 环境变量，并注明原写法会因文件不存在而失败；该修复未进入本基线。CI 会等待该 healthcheck 变为 healthy。本轮未启动 Compose，因此未实测 unhealthy，但静态配置足以判定健康检查不可依赖。 |
| Kafka 4.1.2 KRaft | `IMPLEMENTED_NOT_VERIFIED` | 同上；`kafka-topic-init` | 预建 10 个 Topic，含 DLT。宿主机 EXTERNAL 端口 `19092`。 |
| Nacos 2.5.1 | `IMPLEMENTED_NOT_VERIFIED` | `deploy/compose/compose.yaml` 的 `nacos` 服务 | 映射 8848/9848/9849。与九个应用写在同一 Compose 文件中。默认 `NACOS_DISCOVERY_ENABLED=true`；Gateway 路由使用 `lb://ingestion` 等，默认拓扑依赖 Nacos。 |
| Doris | `PARTIALLY_IMPLEMENTED` | `compose.doris-poc.yaml`；`deploy/dev/provision-doris.sh`；`deploy/dev/doris-poc-schema.sql` | 本地 Compose 锁 `linux/arm64`，无 healthcheck。dev 脚本建 `data_platform_poc` 三张 POC 表。IDEA 使用 `DORIS_*`，Compose override 使用 `PLATFORM_DORIS_*`。 |
| Redis | `NOT_IMPLEMENTED` | 仅文档提及 | Java 代码无 Redis 客户端。对当前闭环不是硬依赖。 |
| XXL-JOB | `NOT_IMPLEMENTED` | 仅架构文档 | 无 Compose、无依赖。 |

`compose.infrastructure.yaml` 只包含 MySQL、Kafka、`kafka-topic-init`，符合“Docker 只部署基础设施”的方向。单独执行 `docker compose -f deploy/compose/compose.yaml` 会因 `ingestion` 等服务 `depends_on` 未定义的 `mysql` 而无法通过配置校验。Nacos 仍放在同时定义九个应用的 `compose.yaml` 里；IDEA 指南要求合并两个 Compose 文件后 `up -d --no-deps nacos`。若执行不带服务过滤的合并 `up`，会把应用容器一起拉起。九个应用容器本身没有 Compose healthcheck。

### 4.2 应用服务启动方式

| 路径 | 状态 | 说明 |
|---|---|---|
| IDEA `.run/` 九服务 | `IMPLEMENTED_NOT_VERIFIED` | 配置齐全，依赖 EnvFile 插件和 `.env.active` |
| 命令行 `java -jar` | `IMPLEMENTED_NOT_VERIFIED` | 各模块可独立打包；本机 `target/` 下已有 9 个 JAR，但是否对应当前源码未在本轮重编译确认 |
| Compose 启动九应用 | 仍然可用 | 与 Developer Edition“应用不进 Docker”目标冲突 |
| 宿主机生命周期脚本 | `NOT_IMPLEMENTED`（本基线） | 当前工作树没有 `scripts/dev/services.sh`。该脚本曾出现在另一分支的 `4e1d7c7`，未进入本基线 |

### 4.3 环境与密钥

| 项 | 状态 | 说明 |
|---|---|---|
| env 模板 | 已实现 | `.env.local.example`、`.env.dev.example`、`deploy/compose/.env.example` |
| 个人 env | 本机存在，不入库 | `.env.active` 当前指向 `.env.dev` |
| 密钥目录 | 本机存在，gitignore | `deploy/compose/secrets/`。当前本机目录有 Pipeline / Identity / Doris 密钥，但没有 `mysql_root_password` 文件；Compose 插值走 `deploy/compose/.env` 的 `MYSQL_ROOT_PASSWORD`，该缺失主要影响依赖该文件的其他路径。 |
| `create-local-secrets.sh` | `PARTIALLY_IMPLEMENTED` | 仍不生成 `pipeline_db_password`、`identity_gateway_token`、`identity_api_keys.yaml`、`platform.doris.datasource.password` |
| `.env.example` | 已补密码键名 | 相对 F0，`PIPELINE_DB_PASSWORD` 已出现在模板中 |
| env 模板缺 lease | 缺口 | `.env.local.example` / `.env.dev.example` 没有 `WORKER_RUNTIME_RUNNER_LEASE_DURATION` 与 `HEARTBEAT_INTERVAL` |
| `.env.local` 权限 | 本机问题 | 当前 `.env.local` 权限 `0644`，且已填数据库密码；`.env.dev` 为 `0600` |
| local Doris 默认地址 | 仍在 | `application-local.yml` 与 `.env.local.example` 仍指向 `192.168.0.198` |

### 4.4 基础设施与应用边界结论

Developer Edition 要求“Docker 只部署基础设施、九服务用 IDEA 启动”。当前仓库**同时保留**这两条路径：IDEA 路径已经铺好，Compose 应用路径也还在，并且 CI 仍用 Compose 拉起九个应用。文档已说明 IDEA 启动前不要让容器占用 8081–8089，但工程默认交付物仍把应用容器当作一等启动方式。

---

## 5. 完整数据链路逐环节审计

目标链路：

```text
外部 JSON
  → Gateway 认证/路由
  → Ingestion 落库 + Outbox
  → Kafka record-accepted
  → Task Control 路由 + 建任务 + Outbox
  → Kafka execution-requested
  → Worker Inbox / Claim / Executor / Writer
  → Worker Outbox 结果
  → Task Control Accepted Result
  → Platform Management Write Intent / Manifest / Validation / Publication / Pointer
  → Data Service 查询
```

| 环节 | 状态 | 代码位置 | 连接关系 | 本基线验证 |
|---|---|---|---|---|
| 外部接入 | `PARTIALLY_IMPLEMENTED` | Gateway + `IngestionEventController` | Gateway 转到 Ingestion | 未验证 |
| Contract | `PARTIALLY_IMPLEMENTED` | `platform-contracts/.../poc/*`、`DatasetReadContract`；`schemas/events/ingestion.record.accepted/v1.schema.json`；遗留 `ingestion.{order,payment,refund}.received/v1.schema.json` | 发布时 pin Digest。当前接入写出的是 `ingestion.record.accepted`，Outbox 只校验该信封和 `rawPayloadRef`，不校验原始订单/支付/退款字段。`ingestion.*.received` Schema 仍在仓库中，但当前 `IngestionEventService` 不调用它们。 | 未验证 |
| Pipeline | `IMPLEMENTED_NOT_VERIFIED` | `PipelineDefinitionController` | Task Control 校验 PUBLISHED | 未验证 |
| Kafka | `IMPLEMENTED_NOT_VERIFIED` | 各服务 producer/consumer 配置 | Topic 名写在 yml / Compose init | 未验证 |
| Outbox | `IMPLEMENTED_NOT_VERIFIED` | Ingestion / Task Control / Worker `OutboxPublisher` | 与业务写同事务 | 未验证 |
| Inbox | `IMPLEMENTED_NOT_VERIFIED` | `task_ingestion_event_inbox`、`task_execution_inbox`、`worker_execution_request_inbox` | 消费后落库再处理 | 未验证 |
| Retry / DLT | `IMPLEMENTED_NOT_VERIFIED` | Task Control retry/DLT 表与服务；Worker Kafka 无限重试 handler | DLT Topic 已在 init 脚本中 | 未验证 |
| Claim / Lease / Heartbeat | `IMPLEMENTED_NOT_VERIFIED` | `WorkerExecutionClaimRepository`、`WorkerExecutionRunner`；Task Control 消费 lease；Platform Management `ValidationHeartbeatConfiguration` | Worker Runner 默认关闭。消费、Outbox 和 Validation Run 也有各自的 lease | 未验证 |
| ODS | `PARTIALLY_IMPLEMENTED` | `ods_order_poc`、`ods_payment_poc`、`poc_events` | 仅 POC 表 | 未验证 |
| DWD / DIM / DWS / ADS | `NOT_IMPLEMENTED` | 无对应表、Writer、Reader | 无 | 不适用 |
| Doris Writer | `IMPLEMENTED_NOT_VERIFIED` | `DorisOdsOrderWriter`、`DorisOdsPaymentWriter`、`DorisWorkerOutputWriter` | 受 `platform.doris.enabled` 控制 | 未验证 |
| Doris Reader | `IMPLEMENTED_NOT_VERIFIED` | 三个 Doris Reader | 与 Storage Profile 双向校验 | 未验证 |
| 发布控制 | `IMPLEMENTED_NOT_VERIFIED` | Platform Management 内部 API | **不会**在 Accepted Result 后自动触发 | 未验证 |
| Data Service | `IMPLEMENTED_NOT_VERIFIED` | Query Execution | 依赖已发布 Pointer | 未验证 |
| Scheduler 触发 | `NOT_IMPLEMENTED` | Scheduler 空壳 | 当前链路靠事件或手工 `POST /internal/tasks` | 不适用 |
| 任务状态权威 | `IMPLEMENTED_NOT_VERIFIED` | Task Control | Worker 不裁决全局状态 | 未验证 |

关键事实：

1. 各环节都有真实代码，不是空接口。
2. 默认配置下链路是断开的：路由为空、Runner 关闭、Manifest 登记关闭、POC bootstrap 关闭。
3. 发布不是自动编排。CI 和 `deploy/poc/ods-publication-orchestrate.sh` 都是在 Accepted Result 之后手工/脚本调用内部 API。
4. CI 历史闭环读取的是 **LOCAL_FILE** 上的 `dataset.poc.orders`，查询断言 `field.order-id`。这能证明控制面闭环，**不能**证明 Doris 已成为默认落库。
5. 本基线没有任何“数据进入 Doris 并被 Data Service 读出”的运行证据。Doris 集成测试默认跳过，且多份测试把地址写死为 `192.168.0.198`。
6. `OrderWorkerExecutor` 的业务投影只有 `order_id` 加输入引用摘要，不是正式订单模型。
7. `PAYMENT` 可走到 `PaymentObservationExecutor`，但是支付观察 POC。`REFUND` 可接入，没有对应 Executor / 表 / Reader。
8. 工程约束要求“退款必须关联原支付”。当前契约、表和 Executor 都没有支付-退款关联模型。
9. 工程约束允许一笔订单多笔支付。当前可以把多条支付事件分别落成观察行，但没有订单-支付关系模型。
10. 查询契约里有 `PhysicalMapping`，用于逻辑字段到物理列；这不是接入侧字段标准化，也不读取 Pipeline snapshot。
11. 仓库没有一条测试覆盖 Gateway 接入 → Worker → 发布 → Data Service 查询的完整闭环。

因此：完整数据链路属于 **代码已连接、默认未打开、本基线未验证**。不得描述为已经跑通。

---

## 6. 业务数据源接入能力审计

场景：程序员新增一个外部业务数据源。

| 能力 | 状态 | 证据 | 结论 |
|---|---|---|---|
| 接入开发入口 | `PARTIALLY_IMPLEMENTED` | `docs/development/business-extension-guide.md` | 有文档，但是 POC 模板 |
| 标准化接入接口 | `PARTIALLY_IMPLEMENTED` | `POST /api/ingestion/events/{ORDER\|PAYMENT\|REFUND}` | 只有 JSON + 固定三类事件 |
| 数据契约定义 | `IMPLEMENTED_NOT_VERIFIED` | `BusinessDatasetDefinition` SPI + `META-INF/services` | 可新增契约，但是代码级扩展 |
| 字段映射和标准化 | `PARTIALLY_IMPLEMENTED` | 查询侧有 `PhysicalMapping`；接入/执行侧无通用 mapping，Executor 直接读 JSON 字段 | 程序员必须自己写 Executor；Pipeline snapshot 不驱动映射 |
| 任务配置与执行 | `IMPLEMENTED_NOT_VERIFIED` | YAML 路由 + Pipeline 发布 + Executor SPI | 路由默认空；snapshot 不驱动执行 |
| 消息可靠性 | `IMPLEMENTED_NOT_VERIFIED` | Outbox / Inbox / Retry / DLT / Claim | 平台能力可复用 |
| 数据落库 | `PARTIALLY_IMPLEMENTED` | LOCAL_FILE 或 POC Doris 表 | 无正式仓表 |
| 数据查询服务 | `IMPLEMENTED_NOT_VERIFIED` | Data Service + Gateway 查询路由 | 只能查已发布 POC 数据集 |
| 开发文档和示例 | `PARTIALLY_IMPLEMENTED` | 扩展指南、ODS v2 查询指南 | 查询文档基线停在 `dfc20b4`；扩展指南仍引导 Compose 拉起应用 |

对照真实来源：`docs/integration/meituan-waimai-ingestion.md` 要求 form 接收、MD5 验签、`{"data":"ok"}` ACK。当前 `IngestionEventService` 在非 JSON 时直接 `CONTENT_TYPE_UNSUPPORTED`，全仓无验签实现。接入层只要求 payload 是 JSON 对象且不超过大小限制。当前 Outbox 发布并校验的是 `ingestion.record.accepted`，其 Schema 只约束接入记录元数据和 `rawPayloadRef`。仓库里虽仍保留 `ingestion.order.received` / `payment.received` / `refund.received` Schema，但它们只要求 `rawPayload` 为任意 JSON 对象，且当前接入主路径不调用这些 Schema。

**判断：程序员不能基于当前工程直接完成一个真实业务数据源接入。** 在接受 POC 约束时，可以按 13 步模板新增一个 JSON 数据集，但仍需：

1. 改 `DorisPhysicalOutputVerifier` / `DorisPhysicalLocators`
2. 在 Worker 注册 Writer Bean
3. 自备 Doris DDL
4. 手工调用发布 API
5. 自己完成字段映射

这还不是“只开发业务、不重做平台”。

---

## 7. 纯净度与测试质量审计

### 7.1 生产代码中的 Mock / POC / 临时实现

| 对象 | 位置 | 默认 | 性质 |
|---|---|---|---|
| `MockWorkerExecutor` | `worker-runtime/.../MockWorkerExecutor.java` | 关闭 | 生产代码中的 Mock Executor。默认输出仍是 `ORDER-POC-001` |
| `MockPhysicalReader` | `data-service/.../MockPhysicalReader.java` | 非 Spring Bean | 被 LOCAL_FILE / Doris Reader 复用为过滤排序分页实现 |
| `platform-contracts/.../poc/*` | 11 个 POC 契约类 | 正式依赖 | 当前唯一业务数据集 |
| `PaymentObservationExecutor` | worker-runtime | 默认启用 | 类注释自称支付观察 POC |
| `OrderWorkerExecutor` | worker-runtime | mock=false 时启用 | 只产出 ODS Order POC 行 |
| POC bootstrap | PM / Data Service | 默认关闭 | `PLATFORM_POC_BOOTSTRAP_ENABLED` |
| `OdsPublicationOrchestrator` | `platform-management/.../publication/poc/` | CLI | 硬编码 ODS v1 |
| `deploy/poc/*` | 编排脚本 | dry-run 默认 | POC 发布工具 |
| `compose.worker-target.override.yaml` | Compose | 文件头写 `Do not commit`，但文件已被 Git 跟踪 | 临时钉任务 — **已于 2026-12-26 删除（见下方处置说明）** |
| `compose.doris-poc.override.yaml` | Compose | 默认把 `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED` 设为 `true` | 与“真实 ODS 需关闭 Mock”的 POC 文档不一致 |

`MockPhysicalReader` 留在 `src/main` 是查询语义复用，不是测试类泄漏；但它把 POC 查询实现留在了正式 Reader 路径上。

### 7.2 测试规模（静态盘点，本轮未执行）

| 模块 | main Java | 测试类 |
|---|---|---|
| platform-contracts | 37 | 18 |
| gateway | 5 | 3 |
| identity | 6 | 3 |
| platform-management | 64 | 41 |
| ingestion | 10 | 6 |
| pipeline | 5 | 2 |
| scheduler | 1 | 1 |
| task-control | 19 | 19 |
| worker-runtime | 43 | 46 |
| data-service | 36 | 41 |
| integration-tests | 0 | 0 |

测试类存在不等于测试通过。本轮未运行 `./mvnw test` 或 `verify`。

### 7.3 测试质量问题

1. 16 个测试类受 `DORIS_IT_ENABLED` 门控，默认跳过。
2. 多份 Doris 测试把 JDBC URL 写死为 `192.168.0.198`，并在目标不符时中止。
3. 集成测试依赖真实 MySQL / Kafka，干净机器上 `./mvnw verify` 会失败。
4. Scheduler 测试只验证上下文启动。
5. `integration-tests` 模块是空 POM。
6. CI 工作流不包含 `feature/idea-developer-edition`。
7. 当前 HEAD 没有任何 GitHub Actions 运行记录。
8. 最近一次相关成功 CI 是另一分支 `feature/data-service-doris-reader` 的 `4e1d7c7`（2026-12-20，Run `50636991749`）。该提交不是本基线祖先。
9. 启动指南把历史 Build #734 写成“上述链路在 CI 中跑通”，该记录对应更早的容器 POC，不是本基线 IDEA 模式。
10. 仓库没有 Testcontainers。测试源码中未发现 `@Disabled` / `assumeTrue`；跳过主要靠 `DORIS_IT_ENABLED` 环境门控。
11. `platform-common-core` 与 `platform-observability-starter` 没有测试类。

### 7.4 纯净度结论

当前工程仍是 **POC 业务链路 + 正式控制面代码** 的混合体。Mock 默认关闭，这一点符合“不要默认走假执行器”；但正式业务模型、正式库表和正式来源适配都还没有替换 POC。Developer Edition 要求“不包含 Mock、POC 等临时生产实现”，这一条尚未满足。

---

## 8. 文档交付审计

| 文档 | 与代码一致性 | 问题 |
|---|---|---|
| 根 `README.md` | 明显过时 | 仍写“工程骨架和首个端到端最小 POC 已通过 GitHub Actions 验证”，并写 POC 使用 Mock Executor。当前 CI 将 `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED` 设为 `false`，走 `OrderWorkerExecutor`。README 还继续把 Compose 当作开发应用编排入口 |
| `docs/README.md` | 部分过时 | 架构文档 04–07 仍标“未实现”，但 Kafka / 发布控制代码已存在；ADR-0009 仍写“实现待完成”，Pipeline 内部 API 已在 |
| `docs/development/02-engineering-skeleton.md` | 过时 | 仍停留在骨架阶段表述；§7 仍写 Compose 未引入 MySQL/Kafka |
| `docs/architecture/03-deployment-architecture.md` | 部分过时 | 仍写 Redis、Doris Compose 尚未实现，以及发布控制业务表迁移尚未实现。Doris 已有独立 `compose.doris-poc.yaml`，发布控制 Flyway 已存在 |
| `docs/architecture/04-event-contract-and-kafka.md` | 部分过时 | 仍写 Task Control Inbox/消费者待实施、仓库没有 Schema 文件。当前已有 Inbox、消费代码和 `platform-contracts` Schema 资源 |
| `docs/architecture/05-data-write-and-publication.md` | 部分过时 | §19.1 仍写 Worker Executor 是显式启用的 Mock；§19.2 仍写只有本地文件 Writer、Data Service 尚未实现 Pointer 解析和查询。当前已有 Doris Writer/Reader 与查询执行代码 |
| `docs/architecture/09-worker-executor-spi-implementation.md` | 过时 | 仍写 `MockWorkerExecutor` 默认启用，且 Runner 尚未接入；当前默认 mock=false，Runner 代码已存在 |
| `docs/development/idea-local-startup-guide.md` | 与当前 IDEA/env 大体一致 | 明确写了 IDEA 九进程全链路 NOT VERIFIED；同时又引用历史 CI 记录 |
| `docs/development/business-extension-guide.md` | 扩展步骤与代码基本一致 | §11.5 仍用 `docker compose ... compose.yaml` 启动完整链路；§13 写“你可以开始开发了吗？可以”，与真实来源缺口冲突 |
| `docs/integration/ods-v2-order-query-onboarding.md` | 查询契约可用 | 基线停在 `dfc20b4`，且数据集仍是 `dataset.poc.*` |
| `docs/integration/meituan-waimai-ingestion.md` | 与代码不一致 | 文档描述的接入能力尚未实现 |
| `deploy/environments/README.md` | 一致 | 只覆盖 env 切换 |
| `.run/README.md` | 一致 | 依赖 EnvFile 插件 |
| 基础设施部署文档 | 分散 | 启动指南第 3 节可用，但没有一份“只起基础设施”的权威短文档 |
| 业务开发手册 | 部分具备 | 缺真实来源、正式模型、自动发布、调度 |

文档总体判断：启动类派生文档比根 README 和架构索引更新；但多份权威/派生文档仍把未验证或未实现能力写得很满，或把已经实现的能力继续标成未实现。程序员若只读 README，会低估现有控制面，也会误以为 POC 已经等于正式业务平台。

---

## 9. 全部功能差距清单及优先级

### 9.1 P0

| ID | 功能名称 | 模块 | 状态 | 缺失内容 | 建议处理 |
|---|---|---|---|---|---|
| P0-01 | 本基线九服务启动与完整链路验证 | 全工程 | `IMPLEMENTED_NOT_VERIFIED` | 本 SHA 无启动、无 E2E、无 CI | 只做验证，不先改业务代码 |
| P0-02 | 默认配置无法跑通接入到任务 | task-control / worker-runtime / platform-management | `PARTIALLY_IMPLEMENTED` | 路由空、Runner 关、lease 未进模板、Manifest/bootstrap 默认关 | 给出一套可复制的本地联调 env，不改可靠性语义 |
| P0-03 | 干净环境密钥生成不完整 | `deploy/compose/create-local-secrets.sh` | `PARTIALLY_IMPLEMENTED` | 不生成 pipeline 密码、Identity 两个密钥文件和 Doris 密码文件 | 补齐生成项，保持 gitignore |
| P0-04 | Worker / Manifest / Data Service 默认输出目录 | 三个服务 | `IMPLEMENTED_NOT_VERIFIED` | 默认 `/var/lib/data-platform/worker-output`，macOS 不可写 | 默认改为用户目录，或强制 env 模板给出绝对路径 |
| P0-05 | MySQL Compose healthcheck 引用未挂载密钥文件 | `deploy/compose/compose.infrastructure.yaml` | `PARTIALLY_IMPLEMENTED` | healthcheck 读取 `/run/secrets/mysql_root_password`，`mysql` 未声明 secrets。`4e1d7c7` 已改为读环境变量，本基线未包含该修复。CI 会等待 MySQL `healthy`；`compose.yaml` 中依赖 MySQL 的应用也使用 `service_healthy` | 把 healthcheck 改为使用容器内 `MYSQL_ROOT_PASSWORD`，再实测 healthy |

P0-01 按本任务口径属于“完整链路运行”的前置：在未验证前，不能把工程判为可运行交付。它本身不一定是代码缺陷。P0-05 会让 Compose / CI 无法把 MySQL 判为 healthy。IDEA 启动指南当前按 `3306` 端口和账号连通检查，因此 IDEA 路径不一定被该 healthcheck 直接拦住，但基础设施健康检查本身不可依赖。

### 9.2 P1

| ID | 功能名称 | 模块 | 状态 | 缺失内容 | 建议处理 |
|---|---|---|---|---|---|
| P1-01 | 应用服务仍由 Compose 部署 | `deploy/compose/compose.yaml`、`Dockerfile.service` | `PARTIALLY_IMPLEMENTED` | 九应用容器定义仍在 | CI 可暂留；Developer Edition 默认文档和入口改为只起基础设施 + IDEA |
| P1-02 | Nacos 与应用混部 | `compose.yaml` | `PARTIALLY_IMPLEMENTED` | 只起 Nacos 必须叠加两个 Compose 文件 | 把 Nacos 移入 infrastructure 文件 |
| P1-03 | Scheduler 业务能力 | scheduler | `NOT_IMPLEMENTED` | 无 XXL-JOB、无触发 | 单独立项；事件链路可先不依赖它 |
| P1-04 | 真实来源接入 | ingestion / gateway | `NOT_IMPLEMENTED` | form、验签、ACK | 在 JSON 闭环验证后再做 |
| P1-05 | 正式订单/支付/退款模型 | contracts / worker / doris | `NOT_IMPLEMENTED` | 仅 POC 投影；退款无处理 | 不要改已发布 POC Digest，新建正式 dataset |
| P1-06 | 字段映射与标准化 | pipeline / worker | `NOT_IMPLEMENTED` | snapshot 不驱动处理 | 先定义最小映射契约 |
| P1-07 | DWD/DIM/DWS/ADS | 数仓 | `NOT_IMPLEMENTED` | 无表无任务 | 不阻塞 ODS 开发验证 |
| P1-08 | 发布自动化 | platform-management | `PARTIALLY_IMPLEMENTED` | Accepted Result 后需手工调 API | 先提供 IDEA 模式编排脚本，再考虑自动发布 |
| P1-09 | Doris 本基线读写验证 | worker / PM / data-service | `IMPLEMENTED_NOT_VERIFIED` | 无本 SHA 证据；测试绑死 Alienware IP | 参数化地址后做一次隔离库验证 |
| P1-10 | Identity 完整能力 | identity | `PARTIALLY_IMPLEMENTED` | 无用户权限 | 不重做 API Key |
| P1-11 | 宿主机服务名默认值 | gateway / task-control | `IMPLEMENTED_NOT_VERIFIED` | 默认 `identity` / `pipeline` | 改为 `127.0.0.1` 或保证 env 必填 |
| P1-12 | 文档与交付口径 | README / 架构索引 / 扩展指南 | 文档漂移 | POC 与正式版表述混乱 | 先改入口文档，避免误导 |
| P1-13 | 当前分支无 CI | `.github/workflows/ci.yml` | `NOT_IMPLEMENTED` | 分支未纳入 trigger，且无远端跟踪 | 纳入 CI 或至少做一次本地 verify 记录 |

### 9.3 P2

| ID | 功能名称 | 状态 | 说明 |
|---|---|---|---|
| P2-01 | Redis | `NOT_APPLICABLE`（当前闭环） | 基线技术清单有 Redis，代码未接 |
| P2-02 | Platform / Resource 包边界 | `DESIGN_ONLY` | 文档有，代码无 |
| P2-03 | 物理核验通用化 | `PARTIALLY_IMPLEMENTED` | 新表必须改 PM 代码 |
| P2-04 | 稳定分页 ADR-0008 | `DESIGN_ONLY` / 部分实现 | 文档已说明未完成 |
| P2-05 | 查询超时取消 ADR-0007 | `PARTIALLY_IMPLEMENTED` | Reader 取消与 504 未完成 |
| P2-06 | metrics / tracing | `NOT_IMPLEMENTED` | 仅 Correlation ID |
| P2-07 | Windows 支持 | `NOT_IMPLEMENTED` | 无文档、Doris 镜像锁 arm64 |
| P2-08 | `.env.local` 权限 | 本机问题 | 当前 `0644` |
| P2-09 | data-service / pipeline Hikari 超时 1s | 配置不一致 | 其他服务 5s |
| P2-10 | 空 `integration-tests` 模块 | 骨架残留 | 无测试 |
| P2-11 | local Doris 默认 Alienware IP | 仍存在 | `DORIS_ENABLED=false` 时不连，但模板仍误导 |
| P2-12 | 个人 `.env.dev` 与 example 不完全同构 | 本机问题 | 当前 `.env.dev` 未列出链路开关，回落到应用默认 false |
| P2-13 | 原始业务报文无字段级契约校验 | `PARTIALLY_IMPLEMENTED` | 接入只校验 JSON 对象和大小；当前生效 Schema 是 `ingestion.record.accepted`，不约束订单/支付/退款字段 |
| P2-14 | 退款关联原支付 | `NOT_IMPLEMENTED` | 工程约束已写明，契约和表均无关联 |
| P2-15 | 临时 Worker 钉任务 override 已入库 | 纯净度 | `compose.worker-target.override.yaml` 文件头要求不提交 — **已处置：2026-12-26 删除，见文末处置说明** |
| P2-16 | Doris POC override 默认打开 Mock Executor | 纯净度 | 与真实 ODS 执行文档冲突 |
| P2-17 | `compose.yaml` 不能单独启动 | 部署边界 | 必须与 `compose.infrastructure.yaml` 合并；单独 `config` 会因未定义 `mysql` 失败 |
| P2-18 | Doris Compose 无 healthcheck | 基础设施 | `compose.doris-poc.yaml` 只暴露端口，就绪只能靠人工探测 |
| P2-19 | Doris 环境变量两套命名 | 配置一致性 | IDEA 用 `DORIS_*`，Compose override 用 `PLATFORM_DORIS_*`；启动指南已提示不要混用 |

### 9.4 P3

| ID | 功能名称 | 说明 |
|---|---|---|
| P3-01 | 管理 API 经 Gateway 暴露 | 当前 Pipeline / 发布 / 任务接口仅内部 |
| P3-02 | 多租户与审计日志 | 非当前交付必需 |
| P3-03 | Kubernetes | 明确非首期强制 |
| P3-04 | Flink / Spark / DolphinScheduler | 未来评估项 |

---

## 10. 已实现且有证据的能力清单

这里的“有证据”指**本轮静态审计确认代码/配置存在**。除特别声明外，都还没有本基线运行证据。

1. Maven Monorepo 与九个可独立打包的应用模块。
2. 四个共享模块：BOM、contracts、common-core、observability starter。
3. 九个 Spring Boot 启动类与 8081–8089 端口约定。
4. IDEA `.run/` 九服务与 Compound 配置。
5. local / dev 环境文件模板与 `select-environment.sh`。
6. MySQL 分库分账号初始化脚本。
7. Kafka Topic 预创建脚本。
8. Gateway 白名单路由与 API Key 入口认证。
9. Identity 最小 API Key 校验。
10. Ingestion JSON 接入、幂等、原文留存、Outbox。
11. Pipeline 定义与不可变版本内部 API。
12. Task Control 任务状态、Inbox、Retry、DLT、结果接受、fencing。
13. Worker Claim / Lease / Heartbeat、Executor SPI、本地与 Doris Writer、结果 Outbox。
14. Platform Management 发布状态机与 Published Pointer。
15. Data Service 按 Pointer 查询，LOCAL_FILE 与 Doris Reader。
16. 订单 / 支付观察 POC 契约、表、Writer、Reader。
17. 业务扩展指南中的 SPI / 注册表路径。
18. Flyway 分服务迁移。
19. 大量单元测试和受门控的集成测试源码。

这些能力已经实现，**禁止重复开发**。后续只允许验证、补配置、补真实业务扩展，不允许重写控制面或可靠性机制。

---

## 11. 尚未验证的能力清单

本轮按只读且不启动服务的约束，下列能力全部缺少当前基线运行证据：

1. `./mvnw` 在本 SHA 的编译与测试结果。
2. IDEA 逐个启动九服务。
3. IDEA `ALL-services` 并行启动。
4. 九服务 `/actuator/health` 与 Nacos 注册。
5. Gateway 无 Key 返回 401、有 Key 接入 202。
6. Ingestion → Kafka → Task Control 建任务。
7. Worker Runner 真实领取、心跳、写出。
8. Accepted Result 查询。
9. Manifest 登记、Validation、Publication、Pointer。
10. Data Service / Gateway 查询读到真实写出行。
11. Doris 物理写入与回读。
12. Retry 在进程重启后的恢复。
13. local Docker 基础设施一键就绪。
14. 共享 dev 基础设施上的九服务启动。启动指南记录了 2026-12-21 冒烟，但当时 HEAD 不是 `44121f8`，且当时未验证 Runner / Doris 写入 / 发布。
15. 历史 CI 全链路。最近成功记录属于其他分支其他提交。
16. C2 Doris Reader 历史本地验证。代码仍在，本基线未复跑，且测试仍绑定旧地址。
17. P1-02 Identity / Scheduler 的 IDEA 启动。历史记录基于更早的 `.run/` 与 env 布局，当前 EnvFile 已改为 `.env.active`，不能直接沿用。

历史 F0–F7、F1-07、P1-03 等记录目前不在本基线工作树中。它们对 `67ba644` 前后的判断可作对照，但其中“Pipeline 是空壳”“无 `.run/`”“无 env 模板”等结论已被后续提交改变；“Scheduler 空壳”“POC 仍是唯一业务链路”“Compose 仍包含九应用”“Doris 无 CI”等结论在本基线仍然成立。

---

## 12. 下一阶段最小必要任务顺序

只列最短、风险最低的顺序。先验证，再补阻塞配置，最后才做真实业务扩展。

1. **冻结本报告基线，不改业务代码。** 确认未跟踪脚本不纳入交付。
2. **本基线构建验证。** 在具备 MySQL / Kafka 的环境执行 `./mvnw -B -ntp clean verify`，记录真实结果。Doris IT 继续默认跳过。
3. **补齐干净环境启动前置。** 先修 MySQL healthcheck，再补 `create-local-secrets.sh` 缺失密钥、env 模板中的 lease/heartbeat 与可写目录。这是配置修补，不是重做平台。
4. **IDEA 九服务启动验证。** 只起基础设施，不起应用容器；确认 MySQL/Kafka/Nacos 真实 healthy 后，按 `.run/` 启动九服务，记录 health 与 Nacos。
5. **打开最小联调开关后跑通一条 LOCAL_FILE 闭环。** 配置一条 source 路由，启用 Runner / Manifest / bootstrap，手工或用现有 POC 脚本完成发布和查询。先证明现有链路在 IDEA 模式下可复现。
6. **再验证 Doris 读写。** 使用隔离库，不碰共享指针；通过后再谈 ODS 查询交付。
7. **修正文档入口。** README、扩展指南、架构索引与当前代码对齐，明确哪些是 POC，哪些已实现。
8. **然后才做真实业务接入。** JSON 正式模型 → 来源适配（form/验签）→ 映射 → 正式 ODS 表。Scheduler 与 DWD 放在这条闭环之后。

不要在第 5 步之前重写发布控制、Outbox、Claim 或 Reader 注册表。

---

## 13. 最终结论

### 13.1 当前工程是否已经具备正式 Developer Edition 的基本条件？

**还没有。**

已经具备的部分：九服务代码边界、IDEA 启动配置、基础设施 Compose、控制面与可靠性机制。  
尚未具备的部分：本基线运行验证、MySQL Compose 健康检查、纯净业务实现、默认配置可跑通的完整链路、真实来源接入、Scheduler、正式数仓分层，以及“Docker 不再承担应用部署”的工程收口。

### 13.2 程序员是否可以直接基于当前工程开发业务？

**不能直接开发真实业务。**

程序员可以在理解 POC 约束后，按扩展指南新增一个 JSON 数据集，但这仍要改平台核验代码、自备 DDL、手工发布，并且拿不到正式订单/支付/退款模型。美团外卖这类真实来源目前接不进来。

### 13.3 哪些 P0 / P1 必须先解决？

必须先解决：

1. P0-01 本基线构建、九服务启动、完整链路验证  
2. P0-05 MySQL Compose healthcheck  
3. P0-02 默认可运行联调配置  
4. P0-03 干净环境密钥生成  
5. P0-04 本机可写输出目录  
6. P1-01 / P1-02 应用与基础设施部署边界  
7. P1-09 Doris 在本基线的真实读写验证  
8. P1-12 文档口径  
9. P1-13 当前分支验证入口  

P1-03 Scheduler、P1-04 真实来源、P1-05 正式模型，是业务开发前的能力缺口，但应排在“现有链路先被本基线证实可运行”之后。

### 13.4 哪些能力已经完成，绝对不应重复开发？

- 九服务划分与独立启动入口  
- Gateway 认证与白名单路由  
- Identity 最小 API Key  
- Ingestion 幂等接入与 Outbox  
- Pipeline 定义与版本发布  
- Task Control 状态机、Inbox、Retry、DLT、fencing  
- Worker Claim / Lease / Heartbeat / Executor SPI / Outbox  
- Platform Management 发布状态机与 Pointer  
- Data Service 失败关闭的 Reader 注册与查询执行  
- Kafka 幂等生产与 `read_committed` 消费配置  
- Flyway 分库迁移  

### 13.5 下一步最短、风险最低的实施顺序

**先验证现有工程，再补启动配置，再跑通 IDEA 模式下的现有闭环，最后才扩展真实业务。**

具体就是第 12 节的 1→8。当前最缺的是本基线证据，不是新的架构设计。

---

## 附录 A. 本轮审计命令与结果摘要

| 命令/动作 | 结果 |
|---|---|
| `git rev-parse HEAD` | `44121f859f701f2559b4c45ec9d42103e98583f9` |
| `git status --porcelain=v1`（审计开始时） | 仅 `?? deploy/dev/verify-nine-services.sh` |
| `git status --porcelain=v1`（写入本报告后） | 另增未跟踪目录 `docs/investigation/developer-edition/` |
| `java -version` | 21.0.13.1 |
| 阅读九服务启动类、yml、`.run/`、Compose、Flyway、关键 Executor/Reader/Controller | 完成 |
| 对照 `4e1d7c7` 的 MySQL healthcheck | 该提交已改为读取 `MYSQL_ROOT_PASSWORD`；本基线仍读取未挂载的 `/run/secrets/mysql_root_password`。CI 步骤 `Wait for MySQL healthcheck` 依赖该检查 |
| 核对接入 Schema 主路径 | 当前写出并校验 `ingestion.record.accepted`；`ingestion.*.received` Schema 仍在仓库，但接入主路径不调用 |
| `gh run list --commit 44121f8...` | 无运行记录 |
| `gh run list --branch feature/idea-developer-edition` | 无运行记录 |
| 启动服务 / 跑测试 / 连库 | **未执行** |

## 附录 B. 状态使用说明

- `IMPLEMENTED_AND_VERIFIED`：本报告几乎不使用。本基线没有运行验证。
- `IMPLEMENTED_NOT_VERIFIED`：代码和配置已在，本基线未跑。
- `PARTIALLY_IMPLEMENTED`：主路径有代码，但缺关键业务能力或默认无法形成闭环。
- `DESIGN_ONLY`：文档或 ADR 有，代码无对应实现。
- `NOT_IMPLEMENTED`：代码与配置均无。
- `NOT_APPLICABLE`：当前闭环不依赖，例如 Redis。

## 附录 C. 后续处置说明（2026-12-26 追加，不改写上文结论）

本报告结论仅对审计基线 HEAD `44121f8` 有效。以下处置在本报告之后发生，**原文结论保留不动**，仅在此追加事实：

| 本报告条目 | 后续处置 | 处置依据 |
|---|---|---|
| P2-15 / §临时脚本表 中的 `compose.worker-target.override.yaml` | **文件已删除**（2026-12-26 批次 1 清理） | 脚本 / 配置 / CI 引用均为 0；硬编码的 `TASK_ID=1e15f9e8…` / `ATTEMPT_ID=dd09a536…` 在全仓无其他出现，对应 POC 早已结束；其 6 个环境变量中，runner/mock 开关已由 `compose.local.override.yaml` 承载，定向执行已由 `worker-runtime.runner.target-*` 正式配置项承载。`idea-local-startup-guide.md` 已同步移除该表格行并给出替代方案 |
| P2-16 `compose.doris-poc.override.yaml` 默认打开 Mock Executor | **未处置**，本报告结论仍成立 | 该文件保留，`WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED: "true"` 仍在 |
| 本报告"未执行启动/测试/连库"的边界 | 仍成立 | 本报告未补跑任何验证 |

> 本附录不改变本报告作为「历史调查记录（非权威，默认不加载）」的性质。
