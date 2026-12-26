# E2-02-01：美团 ODS 真实链路验证前置核验

> 文档类型：**只读核验记录**（非权威，按需追溯）
> 日期：2026-12-23
> 核验方式：**严格只读**。未修改代码、配置、数据库、环境变量；未生成密钥；未启动或停止服务。
> 范围：仅核验 E2-02 的前置条件与最短执行路径，**不做新设计、不实现 E2-02**。

## 1. 当前环境和 Git 基线

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `c612e30e44d14fdf211817ba857cc43b50053223` |
| 工作区 | 干净（`git status --porcelain` 为空） |
| 远端同步 | `origin/feature/developer-edition-example` = `c612e30e…`（一致） |

### 1.1 SEC-01/SEC-03 代码已在当前分支

`git ls-tree -r --name-only HEAD` 确认 9 个文件均在 HEAD 中：

| 文件 | 来源 |
|---|---|
| `platform-contracts/.../auth/InternalServiceAuthentication.java` | SEC-01 |
| `ingestion/.../internalauth/InternalServiceTokenVerifier.java` | SEC-01 |
| `ingestion/.../internalauth/InternalAccessAuditor.java` | SEC-01 + SEC-03 |
| `ingestion/.../internalauth/RawPayloadAuthenticationFilter.java` | SEC-01 + SEC-03 |
| `ingestion/.../internalauth/InternalAuthenticationConfiguration.java` | SEC-01 |
| `ingestion/.../internalauth/InternalServiceTokenVerifierTest.java` | SEC-01 |
| `ingestion/.../internalauth/RawPayloadAuthenticationFilterIntegrationTest.java` | SEC-01 |
| `ingestion/.../internalauth/RawPayloadMethodBoundaryIntegrationTest.java` | SEC-03 |
| `ingestion/.../internalauth/UnconfiguredTokenIT.java` | SEC-01 |

提交历史：

```
c612e30 docs(security): document raw-payload authentication and verification
ff1e243 feat(ingestion): secure Worker raw-payload reads with service authentication
c9b6ff0 docs(doris): add Meituan ODS table and column comments
```

**结论：PASS** — 分支、HEAD、工作区与 SEC-06 推送结果一致。

---

## 2. 令牌配置核验

### 2.1 读取位置与配置优先级

| 服务 | 配置键 | 绑定表达式 | 文件 |
|---|---|---|---|
| Ingestion | `ingestion.internal-auth.worker-token` | `${WORKER_INGESTION_TOKEN:}` | `services/ingestion/src/main/resources/application.yml` |
| Worker Runtime | `worker-runtime.input.ingestion.service-token` | `${WORKER_INGESTION_TOKEN:}` | `services/worker-runtime/src/main/resources/application.yml` |

**两个服务读取同一个环境变量** `WORKER_INGESTION_TOKEN`，绑定表达式完全相同（`: ` 表示无默认值，缺失时为空串）。

配置优先级（Spring Boot 标准）：

```
命令行参数 > 环境变量 > configtree（Compose secrets）> application.yml
```

本项目三环境的具体注入方式：

| 环境 | 注入路径 | 优先级位置 |
|---|---|---|
| IDEA | `.run/*.run.xml` 的 `net.ashald.envfile` 插件 → `deploy/environments/.env.active` | 环境变量 |
| local | `compose.yaml` secrets → configtree 挂载 `/run/secrets/` | configtree（`SPRING_CONFIG_IMPORT`） |
| dev | 直接导出环境变量（`.env.dev` 由启动脚本/IDEA 加载） | 环境变量 |

### 2.2 实际配置状态（不含任何密钥值）

| 文件 / 位置 | `WORKER_INGESTION_TOKEN` 键 | 是否有值 |
|---|---|---|
| `deploy/environments/.env.dev` | **不存在** | — |
| `deploy/environments/.env.local` | **不存在** | — |
| `deploy/environments/.env.dev.example` | 存在 | 空值占位 |
| `deploy/environments/.env.local.example` | 存在 | 空值占位 |
| `deploy/compose/secrets/worker_ingestion_token` | **文件不存在** | — |
| `.env.active` | → `.env.dev`（软链接） | 同上 |

**结论：三个真实环境均未配置令牌。**

### 2.3 Worker 与 Ingestion 是否读取同一令牌

**是**。两处 `application.yml` 均绑定 `${WORKER_INGESTION_TOKEN:}`，无独立默认值、无硬编码回退。全仓非测试代码中不存在该令牌的任何字面量。

### 2.4 local Compose 的 secrets 文件是否为必需

| 检查 | 结果 |
|---|---|
| `compose.yaml` 声明 | `secrets.worker_ingestion_token.file = ./secrets/worker_ingestion_token` |
| 两服务引用 | ingestion → `ingestion/internal-auth/worker-token`；worker-runtime → `worker-runtime/input/ingestion/service-token` |
| `docker compose config --quiet` | **exit 0**（`config` 子命令不校验 secret 文件是否存在） |
| 实际 `docker compose up` | **会失败** —— Docker 在挂载 secret 时要求文件存在 |

**判定：是必需文件**（对 `up` 而言）。当前文件不存在，因此 **local Compose 无法启动含这两个服务的栈**。

### 2.5 缺失令牌时的 503 代码路径

完整链路（已确认）：

```
1. InternalServiceTokenVerifier.configured()
     → configuredToken.isBlank()  （WORKER_INGESTION_TOKEN 缺失 → 空串）
     → return false

2. InternalServiceTokenVerifier.verify(presentedToken)
     → if (!configured()) return Verdict.NOT_CONFIGURED;   ← 优先于任何令牌比较

3. RawPayloadAuthenticationFilter.doFilterInternal()
     → if (verdict == NOT_CONFIGURED)
         auditor.rawPayloadAccess(..., DENIED, AUTH_NOT_CONFIGURED, ...)
         writeError(response, 503, "AUTHENTICATION_UNAVAILABLE", ...)
         return;                                            ← 不放行
```

关键代码：

```java
// InternalServiceTokenVerifier.verify()
if (!configured()) {
    return Verdict.NOT_CONFIGURED;
}
```

```java
// RawPayloadAuthenticationFilter
if (verdict == InternalServiceTokenVerifier.Verdict.NOT_CONFIGURED) {
    writeError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
            "AUTHENTICATION_UNAVAILABLE", "Authentication service is temporarily unavailable");
    return;
}
```

**Worker 侧对应行为**：`IngestionRawPayloadResolver.resolve()` 在令牌为空时抛 `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED`，**不发起任何 HTTP 请求**（不匿名降级）。

**结论：PASS** — 503 路径存在且优先于其他判断，不会匿名放行。

### 2.6 是否存在不改正式配置即可完成合成数据验证的方式

**存在，且是当前唯一可行路径** —— 通过测试作用域注入合成令牌，不触碰任何环境文件：

| 方式 | 机制 | 是否需改环境配置 |
|---|---|---|
| **`@SpringBootTest(properties=...)` 注入** | `"ingestion.internal-auth.worker-token=" + SYNTHETIC_TOKEN` | **否** |
| **Worker 侧进程内 HttpServer** | `HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)` 伪造 Ingestion 端点 | **否** |
| **Maven 命令行 `-D` / 环境变量前缀** | `WORKER_INGESTION_TOKEN=... ./mvnw ...` | 否（仅进程级，不写入文件） |

已有测试证据：

```
services/ingestion/src/test/.../RawPayloadAuthenticationFilterIntegrationTest.java:32
    "ingestion.internal-auth.worker-token=" + SYNTHETIC_TOKEN

services/worker-runtime/src/test/.../IngestionRawPayloadResolverTest.java:36
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
```

**限制**：这些是**测试作用域**的验证，证明「代码在令牌存在时工作、缺失时拒绝」。它们**不等于**三环境端到端可用。

---

## 3. E2-02 最短执行路径（仅列实际存在的入口）

### 3.1 美团合成回调入口

| 项 | 值 |
|---|---|
| 类 | `MeituanCallbackController` |
| 路径 | `POST /internal/ingestion/meituan/callbacks/{notifyType}` |
| Content-Type | `application/x-www-form-urlencoded` |
| 响应 | 恒为 HTTP 200，body `{"data":"ok"}` 或 `{"data":"fail"}` |
| 验签门控 | `ingestion.meituan.require-signature`（默认 `true`）；`consumer-secret` 未配置时拒绝所有回调 |
| **注意** | 该接口**不受** `RawPayloadAuthenticationFilter` 保护（过滤器只匹配 `raw-payload` 路径） |

### 3.2 Kafka 消息流转入口

| 项 | 值 |
|---|---|
| Ingestion 产出 | `IngestionEventService.ingest()` → `ingestion_event_outbox` → `IngestionOutboxPublisher` |
| Topic | `dp.ingestion.record-accepted.v1` |
| Task Control 消费 | `IngestionRecordAcceptedService.process()` → 创建 Task |
| 路由配置 | `task-control.ingestion.routes`（`IngestionSourceRoutes`，**精确匹配 sourceId**） |
| **当前状态** | **`meituan-waimai-order` 路由未配置**（`grep` 在 `application.yml` 与 `.env.dev` 中均无命中） |

### 3.3 Worker 任务执行入口

| 项 | 值 |
|---|---|
| 类 | `TaskExecutionRequestedKafkaConsumer` |
| 监听 | `@KafkaListener(id = "worker-runtime-task-execution-requested-listener", ...)` |
| Topic（默认） | `dp.task.execution-requested.v1` |
| Executor | `MeituanOrderExecutor`（`taskType = MEITUAN_ORDER_OBSERVATION`） |
| Runner 门控 | `worker-runtime.runner.enabled`（默认 `false`）→ `${WORKER_RUNTIME_RUNNER_ENABLED:false}` |
| **当前状态** | `.env.dev` **未设置** `WORKER_RUNTIME_RUNNER_ENABLED`，即默认关闭 |

### 3.4 ods_meituan_order 写入入口

| 项 | 值 |
|---|---|
| 类 | `DorisMeituanOrderWriter` |
| SQL | `INSERT INTO data_platform_poc.ods_meituan_order (...)` |
| 装配 | `OdsMeituanOrderOutputTypeWriter` → `WorkerOutputTypeRegistry` → `DorisWorkerOutputWriterAdapter` |
| 表状态 | 已在 dev Doris 创建（VERIFY-04），26 列，含 COMMENT（VERIFY-07） |

### 3.5 Publication / Pointer / Data Service 查询入口

| 环节 | 类 | 路径 |
|---|---|---|
| Write Intent | `WriteIntentController` | `POST /internal/write-intents` |
| Manifest | `ManifestRegistrationController` | `POST /internal/write-intents/{id}/manifest` |
| Validation | `ValidationController` | `POST /internal/write-intents/{id}/validation` |
| Prepare | `DatasetPublicationPreparationController` | `POST /internal/write-intents/{writeIntentId}/prepare-publication` |
| Publish | `DatasetPublicationController` | `POST /{publicationId}/publish` |
| Data Service 查询 | `QueryExecutionController` | `POST /internal/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute` |

**重要**：据 [VERIFY-09](E2-01-VERIFY-09-raw-payload-evidence-audit.md) 与 VERIFY-05（原文链接指向的 `E2-01-VERIFY-05.md` **从未存在**，编号待原作者确认，见 [E5-08 核验 N-2](E5-08-developer-guide-consistency-review.md)）结论，**美团数据集在 Validation / Publication / Pointer / Data Service 上零真实集成测试覆盖**。这些入口存在，但从未在美团数据集上端到端跑通。

### 3.6 必要执行步骤（按依赖顺序）

```
1. 配置 WORKER_INGESTION_TOKEN（两端同值）           ← 当前缺失
2. 配置 ingestion.meituan.consumer-secret 或
   ingestion.meituan.require-signature=false         ← 当前 dev 状态未核实
3. 配置 task-control.ingestion.routes["meituan-waimai-order"]  ← 当前缺失
4. 确认 pipelineId / pipelineVersion 已发布           ← 未核实
5. 启用 worker-runtime.runner.enabled=true           ← 当前默认 false
6. 启动 ingestion / task-control / worker-runtime
7. 发送合成回调（带有效签名或关闭验签）
8. 观察 Kafka → Task → Worker → ODS 写入
9. 手工调用 Publication 链路
10. Data Service 查询
```

---

## 4. 是否存在无需修改环境配置的验证方式

### 4.1 可以（测试作用域）

| 能力 | 方式 | 已存在的证据 |
|---|---|---|
| Worker → Ingestion 认证与授权 | `@SpringBootTest` 注入合成令牌 | SEC-01/03 共 19 项测试 |
| 原始报文读取的 401/405/404/200 矩阵 | 同上 | `RawPayloadAuthenticationFilterIntegrationTest`、`RawPayloadMethodBoundaryIntegrationTest` |
| Worker 携带令牌、缺失时不匿名 | 进程内 HttpServer | `IngestionRawPayloadResolverTest`（10 项） |
| Doris 写入 / 读回 / NULL 往返 / Manifest | `DORIS_IT_ENABLED=true` + dev Doris | `DorisMeituanOrderWriterAdapterIntegrationTest`（VERIFY-08，3/3 通过） |

### 4.2 不可以

**E2-02 的端到端链路（合成回调 → ODS → 发布 → 查询）无法在「不修改环境配置」的前提下完成**，原因：

| # | 阻塞项 | 证据 |
|---|---|---|
| B1 | 三环境均无 `WORKER_INGESTION_TOKEN` | §2.2 |
| B2 | `meituan-waimai-order` 路由未配置 | §3.2，`grep` 零命中 |
| B3 | `worker-runtime.runner.enabled` 默认 `false`，`.env.dev` 未覆盖 | §3.3 |
| B4 | local Compose 因 secrets 文件缺失无法启动 | §2.4 |

**但有一处重要缓解**：B1 可以通过**进程级环境变量**（`WORKER_INGESTION_TOKEN=xxx ./mvnw ...` 或 IDEA 的临时环境变量）满足，**不需要修改任何 `.env` 文件**。这在形式上满足「不修改正式配置」，但仍是运行时配置动作。

### 4.3 分场景判断

| 场景 | 是否需改配置 | 说明 |
|---|---|---|
| 仅验证 SEC-01/03 认证行为 | **不需要** | 已有测试可直接跑 |
| 仅验证 Doris Writer 写入/读回 | **不需要**（除 `DORIS_IT_ENABLED=true`） | VERIFY-08 已验证 |
| **验证 E2-02 端到端链路** | **需要** | B1–B4 至少 B1、B2、B3 必须解决 |

---

## 5. 若必须配置令牌：最小变更方案及影响范围（未执行）

### 5.1 方案对比

| 方案 | 做法 | 影响范围 | 是否写入文件 |
|---|---|---|---|
| **A（最小，推荐用于验证）** | 进程级环境变量注入：`WORKER_INGESTION_TOKEN=<合成值>` 同时传给 ingestion 与 worker-runtime | 仅运行进程；无文件变更；重启即失效 | **否** |
| B（IDEA 持久化） | 写入 `deploy/environments/.env.dev` | 该文件是本地开发配置，已 gitignore | 是（本地） |
| C（local Compose） | 执行 `deploy/compose/create-local-secrets.sh` 生成 secrets 文件 | 生成 `deploy/compose/secrets/worker_ingestion_token`（已 gitignore） | 是（本地） |

### 5.2 方案 A 的最小变更

**需要设置的环境变量（两个进程都必须有）**：

| 进程 | 变量 | 值 |
|---|---|---|
| ingestion | `WORKER_INGESTION_TOKEN` | `<同一合成值>` |
| worker-runtime | `WORKER_INGESTION_TOKEN` | `<同一合成值>` |

**不变更**：任何 `.env` 文件、`compose.yaml`、`secrets/` 目录、代码。

**影响范围**：

| 维度 | 影响 |
|---|---|
| 代码 | 无 |
| 数据库 | 无 |
| 其他服务 | 无（仅这两个进程读取该变量） |
| Git | 无（环境变量不进入版本库） |
| 可逆性 | 进程重启即恢复原状 |

### 5.3 仍需解决的其他阻塞（方案 A 不覆盖）

| # | 阻塞 | 最小变更 |
|---|---|---|
| B2 | `meituan-waimai-order` 路由未配置 | 需在 `task-control` 的 `application-dev.yml` 或环境变量中新增路由（含已发布 pipelineId/pipelineVersion） |
| B3 | Runner 默认关闭 | 设 `WORKER_RUNTIME_RUNNER_ENABLED=true` |
| B4 | local Compose secrets 缺失 | 执行 `create-local-secrets.sh`（若走 Compose 而非 IDEA） |

**注意 B2 的配置约束**（来自 `IngestionSourceRoutes` 类注释）：

> 通过环境变量配置时，Spring 的 relaxed binding 会把 `.`、`-`、`:` 当作分隔符或直接吞掉，因此含这些字符的 sourceId 无法可靠地用环境变量表达。这类 sourceId 必须写在 YAML 中。

`meituan-waimai-order` **含 `-`**，因此路由**不能可靠地用环境变量配置**，必须写进 YAML。这是配置方案上的实质限制。

---

## 6. 核验结论汇总

| 核验项 | 结论 |
|---|---|
| 分支 / HEAD / 工作区 | **PASS** |
| SEC-01/03 代码在分支中 | **PASS**（9 个文件） |
| Worker 与 Ingestion 读取同一令牌 | **PASS**（同一环境变量、同一绑定表达式） |
| 缺失令牌 → 503 且不匿名 | **PASS**（代码路径已确认） |
| 三环境实际令牌配置 | **FAIL**（均未配置） |
| local secrets 文件 | **缺失**（`up` 会失败） |
| 测试作用域可绕开环境配置 | **PASS**（合成令牌 + 进程内 HttpServer） |
| E2-02 端到端可在不改配置下完成 | **不能**（B1–B4） |
| E2-02 入口是否都存在 | **是**（回调、Kafka、Executor、Writer、Publication、Query 全部存在） |
| 美团数据集在发布/查询链路的真实覆盖 | **零**（VERIFY-09 结论，未变） |

### 6.1 最关键的三个事实

1. **认证代码已就绪且正确，但三环境未配置令牌** —— 端到端链路在当前 dev 环境下会以 503 失败（若走到原始报文读取）。
2. **`meituan-waimai-order` 路由未配置，且因含 `-` 无法用环境变量配置** —— 这是 E2-02 的实质阻塞，必须改 YAML。
3. **Publication / Pointer / Data Service 在美团数据集上零真实覆盖** —— 即使前两项解决，E2-02 的最后一段仍需新增测试或手工编排，不能靠「重跑现有测试」得到验证。

---

## 7. 未核验事项

| # | 事项 | 原因 |
|---|---|---|
| U1 | dev 环境 `ingestion.meituan.consumer-secret` 与 `require-signature` 的实际值 | 属敏感配置，未读取 |
| U2 | 是否存在已发布的 Pipeline（pipelineId / pipelineVersion） | 需查 platform-management 数据库，未查询 |
| U3 | dev 环境三服务当前是否在运行 | 任务禁止启动/停止服务，未探测 |
| U4 | `task-control.ingestion.routes` 是否通过未提交的本地覆盖配置 | 仅检查了仓库内文件与 `.env.dev` |

---

## 8. 结论

# PASS WITH ISSUES

**核验目标达成**：前置条件、令牌配置来源与优先级、503 路径、E2-02 入口均已明确。

**但 E2-02 尚不具备执行条件**，存在 4 个阻塞项（B1–B4），其中 B2（路由配置，且不能用环境变量表达）与 B3（Runner 关闭）是必须解决的前置。

**未修改任何文件、配置、数据库或环境变量；未生成密钥；未启动或停止服务。** 等待确认后再决定下一步。
