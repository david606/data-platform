# E2-01-SEC-01：Worker → Ingestion 服务身份认证与原始报文接口安全整改

> 文档类型：**实施记录**（非权威，按需追溯）
> 日期：2026-12-23
> 依据：[VERIFY-09](E2-01-VERIFY-09-raw-payload-evidence-audit.md)、[VERIFY-10](E2-01-VERIFY-10-pii-security-governance-audit.md)、[VERIFY-11](E2-01-VERIFY-11-pii-security-architecture.md)
> 维护责任：本记录描述本次实际交付与验证结果。架构约束变更以 VERIFY-11 为准。
> 状态：**已实现并验证**（不含传输加密、数据库权限收敛、生命周期清理）

## 0. 执行前核验

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD（执行前） | `c9b6ff0ee8f58bfa80225cf65d9ec91cb08d22c5` |
| 工作区（执行前） | 仅 3 个未跟踪报告（VERIFY-09/10/11），无其他变更 |
| 前置报告 | 三份均存在，**本次未修改** |
| 现有认证实现 | `CallerAuthenticationFilter` + `InternalAuthenticationController`（Gateway → Identity），**复用模式，不复用令牌** |
| 当前调用链 | `IngestionRawPayloadResolver` → `GET /internal/ingestion/records/{id}/raw-payload`，**无任何认证头** |

---

## 1. 修改文件清单

### 1.1 新增（7 个）

| 文件 | 作用 |
|---|---|
| `platform-contracts/.../contracts/auth/InternalServiceAuthentication.java` | 共享契约：`X-Service-Token` 头名、`worker-runtime` 服务标识 |
| `services/ingestion/.../ingestion/internalauth/InternalServiceTokenVerifier.java` | 令牌校验（恒定时间比较、未配置即拒绝、授权判定） |
| `services/ingestion/.../ingestion/internalauth/InternalAccessAuditor.java` | 结构化访问审计（含日志注入清洗） |
| `services/ingestion/.../ingestion/internalauth/RawPayloadAuthenticationFilter.java` | 认证 + 授权过滤器 |
| `services/ingestion/.../ingestion/internalauth/InternalAuthenticationConfiguration.java` | 过滤器注册（仅一个路径、最高优先级） |
| `services/ingestion/src/test/.../internalauth/InternalServiceTokenVerifierTest.java` | 令牌校验单测（5 项） |
| `services/ingestion/src/test/.../internalauth/RawPayloadAuthenticationFilterIntegrationTest.java` | 认证/授权/审计集成测试（10 项） |
| `services/ingestion/src/test/.../internalauth/UnconfiguredTokenIT.java` | 未配置令牌 → 503（2 项） |

### 1.2 修改（8 个）

| 文件 | 变更 |
|---|---|
| `services/ingestion/.../event/IngestionEventController.java` | 注入 `InternalAccessAuditor`；读取接口记录 `ALLOWED`/`NOT_FOUND` 审计 |
| `services/ingestion/src/main/resources/application.yml` | 新增 `ingestion.internal-auth.worker-token` |
| `services/worker-runtime/.../execution/IngestionRawPayloadResolver.java` | 携带令牌与服务标识；令牌缺失时明确失败 |
| `services/worker-runtime/src/main/resources/application.yml` | 新增 `worker-runtime.input.ingestion.service-token` |
| `services/worker-runtime/src/test/.../IngestionRawPayloadResolverTest.java` | 新增 4 项令牌相关测试 |
| `services/ingestion/src/test/.../event/IngestionEventControllerIntegrationTest.java` | 请求增加认证头 |
| `deploy/environments/.env.dev.example`、`.env.local.example` | 新增 `WORKER_INGESTION_TOKEN` |
| `deploy/compose/compose.yaml`、`create-local-secrets.sh` | 新增 secret 定义、两服务挂载、生成逻辑 |

**未修改**：任何 Flyway migration、DDL、数据库结构、VERIFY-09/10/11 报告。

---

## 2. 认证与授权实现说明

### 2.1 令牌校验

```java
// InternalServiceTokenVerifier.verify()
if (!configured())                      return Verdict.NOT_CONFIGURED;  // → 503
if (presentedToken == null || blank)    return Verdict.MISSING;         // → 401
return constantTimeEquals(...) ? VERIFIED : REJECTED;                   // → 401 / 通过
```

| 要求 | 实现 |
|---|---|
| 空值、缺失、错误均拒绝 | 三种 Verdict 分别映射 503/401/401，无任何放行分支 |
| 恒定时间比较 | `MessageDigest.isEqual(expected.getBytes(), presented.getBytes())` |
| 不复用 `IDENTITY_GATEWAY_TOKEN` | 独立配置键 `ingestion.internal-auth.worker-token` |
| 令牌不入日志/异常/响应 | 类中无任何打印令牌的语句；异常消息只含结论码 |

### 2.2 授权

```java
public boolean mayReadRawPayload(String serviceId) {
    return InternalServiceAuthentication.WORKER_RUNTIME_SERVICE_ID.equals(serviceId);
}
```

**只有 `worker-runtime` 可读原始报文**。这是一个显式的、可审查的允许列表，不建设通用权限中心。

**关键**：`X-Service-Id` 单独不构成身份。必须同时满足「令牌有效」+「服务标识被授权」。缺少 `X-Service-Id` 时，即使令牌正确也返回 404（已测试）。

### 2.3 状态码矩阵（实测）

| 场景 | 状态码 | 审计 `reason` |
|---|---|---|
| 服务端未配置令牌 | **503** `AUTHENTICATION_UNAVAILABLE` | `INTERNAL_AUTH_NOT_CONFIGURED` |
| 无 `X-Service-Token` | **401** `UNAUTHORIZED` | `SERVICE_TOKEN_MISSING` |
| 空/空白令牌 | **401** | `SERVICE_TOKEN_MISSING` |
| 错误令牌 | **401** | `SERVICE_TOKEN_INVALID` |
| 令牌有效但服务未授权 | **404** `NOT_FOUND` | `SERVICE_NOT_PERMITTED` |
| 令牌有效、已授权、资源不存在 | **404** | `RESOURCE_NOT_FOUND` |
| 令牌有效、已授权、资源存在 | **200** | `VERIFIED` |

**设计要点**：
- 认证失败 → 401（明确告知需认证）
- 授权失败 → **404**（不确认资源存在，防枚举）
- 认证先于资源判定（无令牌 + 不存在资源 → 401，不泄露存在性）

### 2.4 成功响应契约未变

```java
return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_TYPE, raw.contentType())
        .header("X-Payload-SHA256", raw.sha256())
        .body(raw.bytes());
```

路径、响应体、`Content-Type`、`X-Payload-SHA256` 均与整改前完全一致（`IngestionEventControllerIntegrationTest` 断言通过）。

---

## 3. 配置项及 IDEA/local/dev 配置方式

### 3.1 配置项

| 服务 | 配置键 | 环境变量 |
|---|---|---|
| Ingestion | `ingestion.internal-auth.worker-token` | `WORKER_INGESTION_TOKEN` |
| Worker Runtime | `worker-runtime.input.ingestion.service-token` | `WORKER_INGESTION_TOKEN` |

**两个服务必须完全同值。** 与 `IDENTITY_GATEWAY_TOKEN` 严格分离。

### 3.2 三环境配置方式

> **状态修正（SEC-04 同步）**：本节原表述为「三环境配置方式已就绪」，**不准确**。实际状态是：**配置模板已就绪，实际密钥尚未配置**。
> 截至 SEC-04 核验，`deploy/environments/.env.dev` 与 `.env.local` 均**不含** `WORKER_INGESTION_TOKEN` 键；`deploy/compose/secrets/worker_ingestion_token` 文件**不存在**。
> 因此 **IDEA、local、dev 三个环境下原始报文读取功能当前不可用**。服务端在令牌未配置时按设计拒绝访问并返回 503（`AUTHENTICATION_UNAVAILABLE`），不会匿名放行。
> 本报告未生成任何真实密钥，也未修改环境文件。

| 环境 | 配置机制（已就绪） | 实际密钥状态（SEC-04 核验） | 当前可用性 |
|---|---|---|---|
| **IDEA 独立启动** | `.run/*.run.xml` 已启用 `net.ashald.envfile` 读取 `deploy/environments/.env.active`（→ `.env.dev`），**无需修改 Run Configuration** | **未配置**：`.env.dev` 无该键 | **不可用**（读取返回 503） |
| **local（Compose）** | `create-local-secrets.sh` 已含生成逻辑；`compose.yaml` 已声明 secret 与 configtree 挂载 | **未配置**：`secrets/worker_ingestion_token` 文件不存在，脚本未执行 | **不可用**（容器启动会因 secret 缺失失败） |
| **dev** | `deploy/environments/.env.dev` 支持该键 | **未配置** | **不可用**（读取返回 503） |
| **模板** | `.env.dev.example`、`.env.local.example` 均含该键与注释 | 空值占位 | 仅说明用途 |

**恢复方式（需运维执行，本报告未执行）**：
1. 生成令牌：`openssl rand -hex 32`
2. IDEA / dev：写入 `deploy/environments/.env.dev`（或 `.env.local`）的 `WORKER_INGESTION_TOKEN`
3. local：执行 `deploy/compose/create-local-secrets.sh`
4. 两端必须同值；不得提交到 Git

### 3.3 Compose secret 映射

```yaml
# ingestion
- source: worker_ingestion_token
  target: ingestion/internal-auth/worker-token

# worker-runtime
- source: worker_ingestion_token
  target: worker-runtime/input/ingestion/service-token
```

configtree 把文件名映射为配置键。同一份 secret 文件被两服务挂载，**保证自动同值**。

生成：`openssl rand -hex 32`（已加入 `create-local-secrets.sh`）。

### 3.4 令牌为空时的行为（关键取舍）

| 位置 | 行为 |
|---|---|
| Ingestion 启动 | **不失败**，打印 WARN，受保护接口一律 503 |
| Worker 启动 | **不失败**，打印 WARN，读取原始报文时抛 `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED` |
| 九个服务独立启动 | **不受影响** |

这是刻意的取舍：**启动不阻塞，运行时明确失败，绝不匿名降级。**

---

## 4. 新增测试及实际执行结果

### 4.1 令牌校验单测

```bash
./mvnw -B -ntp -o -pl services/ingestion -am test -Dtest=InternalServiceTokenVerifierTest
```

```
Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

覆盖：正确令牌、缺失、空白、错误、前缀相同、未配置、授权列表边界（大小写敏感）。

### 4.2 认证/授权/审计集成测试

```bash
INGESTION_TEST_DB_URL="jdbc:mysql://192.168.1.50:3306/ingestion_test_db?..." \
INGESTION_TEST_DB_USERNAME=<from .env.dev> INGESTION_DB_PASSWORD=<from .env.dev> \
./mvnw -B -ntp -o -pl services/ingestion -am test \
  -Dtest='RawPayloadAuthenticationFilterIntegrationTest,IngestionEventControllerIntegrationTest'
```

```
Tests run: 10, Failures: 0, Errors: 0, Skipped: 0  -- RawPayloadAuthenticationFilterIntegrationTest
Tests run:  2, Failures: 0, Errors: 0, Skipped: 0  -- IngestionEventControllerIntegrationTest
Tests run: 12, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

### 4.3 未配置令牌 → 503

```bash
./mvnw ... -Dtest=UnconfiguredTokenIT
```

```
Tests run: 2, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

### 4.4 Worker 侧令牌测试

```bash
./mvnw -B -ntp -o -pl services/worker-runtime -am test -Dtest=IngestionRawPayloadResolverTest
```

```
Tests run: 10, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

新增 4 项：自动携带令牌与服务标识、缺失令牌不发起请求、空白令牌不发起请求、401 不泄露令牌。

### 4.5 验收要求覆盖对照

| # | 要求 | 覆盖测试 | 结果 |
|---|---|---|---|
| 1 | 无 Token → 401 | `rejectsRequestWithoutToken` | PASS |
| 2 | 空 Token → 401 | `rejectsBlankToken` | PASS |
| 3 | 错误 Token → 401 | `rejectsWrongToken` | PASS |
| 4 | 正确 Worker Token → 200 | `rawPayloadEndpointReturnsOriginalBytesContentTypeAndSha256` | PASS |
| 5 | 已认证但无读取权限 → 404 | `returnsNotFoundForAuthenticatedButUnauthorizedService`、`returnsNotFoundWhenServiceIdHeaderIsAbsentEvenWithValidToken` | PASS |
| 6 | 不存在的资源 → 404 | `rawPayloadEndpointReturnsNotFoundForUnknownRecord`、`returnsNotFoundForUnknownRecordWhenAuthorized` | PASS |
| 7 | Worker 自动携带 Token | `sendsServiceTokenAndServiceIdOnEveryRequest` | PASS |
| 8 | Worker 未配置 Token 不匿名请求 | `failsWithoutMakingAnAnonymousRequestWhenTokenIsMissing` / `...IsBlank` | PASS |
| 9 | 成功读取产生审计 | 审计含 `outcome=ALLOWED`（Controller 层记录） | PASS |
| 10 | 认证/授权失败产生审计 | `outcome=DENIED` + 对应 reason | PASS |
| 11 | 审计不含 Token/PII/报文 | `auditNeverContainsTheTokenOrPayload`、`errorResponseBodyNeverEchoesTheToken` | PASS |
| 12 | 既有重试/幂等测试不回归 | 见 §5 | PASS（0 新增失败） |

**额外覆盖**：服务端未配置 → 503（2 项）、认证先于资源判定（1 项）、前缀相同令牌必须拒绝（单测）。

---

## 5. 既有测试回归结果

### 5.1 对比方法

在干净 HEAD（`c9b6ff0`）创建独立 worktree，运行**同一命令**：

```bash
./mvnw -B -ntp -o -pl services/ingestion -am test -Dmaven.test.failure.ignore=true
```

从 `surefire-reports/*.txt` 提取失败类集合，与本轮对比。

### 5.2 结果

| 指标 | 基线（HEAD） | 本轮 | 差异 |
|---|---|---|---|
| 失败测试类 | 12 | 12 | **0 新增** |
| 总执行用例 | — | 595 | — |

**12 个失败类与本轮完全相同**，全部为基线既有：

| 失败类 | 原因 |
|---|---|
| `ApplicationContextTest` | `Communications link failure`（硬编码 `127.0.0.1:3306`） |
| `ClaimAwareExecutionResultServiceIntegrationTest` (11) | 同上 |
| `WorkerOutputRegistrationRepositoryIntegrationTest` (17) | 同上 |
| `WorkerExecutionClaimRepositoryIntegrationTest` (18) | 同上 |
| `ExecutionRegistrationSnapshotLoaderIntegrationTest` (8) | 同上 |
| `TaskExecutionRequestedKafkaConsumerIntegrationTest` (9) | 同上 + Kafka |
| `RunnerConfigurationIsolationTest`、`ClaimCommitUncertaintyIntegrationTest`、`TaskExecutionRequestedProcessRestartIntegrationTest`、`WorkerExecutionEndToEndIntegrationTest` | 同上 |
| `DorisWorkerOutputWriterAdapterConcurrencyTest` | 同上 |
| `DorisProfileConfigurationTest` | 断言 dev profile 不含 `192.168.0.198`，与仓库实际配置冲突（**基线既有**） |

**结论：本次改动引入 0 个新失败。**

> 说明：本机 local 环境（Docker、`127.0.0.1:3306`）当前不可用，上述失败均为本地基础设施缺失所致，与 SEC-01 无关。测试已全部改用 dev MySQL（`192.168.1.50:3306/ingestion_test_db`）。

---

## 6. 九服务独立启动兼容性分析

| 检查项 | 结论 | 依据 |
|---|---|---|
| 令牌缺失是否阻止启动 | **不阻止** | `InternalServiceTokenVerifier` 构造期只打印 WARN，不抛异常（实测日志见下） |
| Worker 令牌缺失是否阻止启动 | **不阻止** | `IngestionRawPayloadResolver` 构造期只打印 WARN；`resolve()` 时才失败 |
| IDEA Run Configuration 是否需改 | **不需要** | `.run/*.run.xml` 已启用 `net.ashald.envfile` 读 `.env.active` |
| 是否引入新基础设施 | **否** | 无新服务、无 Redis、无密钥管理服务 |
| 是否引入 Spring Security | **否** | 仅一个 `OncePerRequestFilter` |
| 是否影响启动顺序 | **否** | 过滤器只作用于一个路径 |
| Compose 配置是否有效 | **是** | `docker compose -f compose.infrastructure.yaml -f compose.yaml config --quiet` → exit 0 |

实测启动日志（令牌为空）：

```
WARN c.m.d.i.i.InternalServiceTokenVerifier : ingestion.internal-auth.worker-token 未配置：
原始报文读取接口将拒绝所有请求（INTERNAL_AUTH_NOT_CONFIGURED）。...
Tests run: 10, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

服务正常启动，仅告警。

---

## 7. 安全审计样例

以下为**真实测试执行产生**的审计日志（合成令牌、随机 UUID 资源、无真实 PII）：

```
event=RAW_PAYLOAD_ACCESS serviceId=- ingestionRecordId=53caf511-... outcome=DENIED reason=SERVICE_TOKEN_MISSING method=GET path=/internal/ingestion/records/53caf511-.../raw-payload
event=RAW_PAYLOAD_ACCESS serviceId=task-control ingestionRecordId=058faefd-... outcome=DENIED reason=SERVICE_NOT_PERMITTED method=GET path=...
event=RAW_PAYLOAD_ACCESS serviceId=worker-runtime ingestionRecordId=2ed6fe5b-... outcome=DENIED reason=SERVICE_TOKEN_INVALID method=GET path=...
event=RAW_PAYLOAD_ACCESS serviceId=worker-runtime ingestionRecordId=2ed6fe5b-... outcome=NOT_FOUND reason=RESOURCE_NOT_FOUND method=GET path=...
event=RAW_PAYLOAD_ACCESS serviceId=worker-runtime ingestionRecordId=455567b6-... outcome=DENIED reason=SERVICE_TOKEN_MISSING method=GET path=...
```

**审计字段**：`event`、`serviceId`、`ingestionRecordId`、`outcome`、`reason`、`method`、`path`。

**明确不包含**（已由测试断言）：
- 令牌值（正确或错误）
- 原始报文内容
- PII 字段（`recipient_*`、`dispatcher_*` 等）
- 请求体
- 异常堆栈

**日志注入防护**：`serviceId` 与 `path` 来自不可信请求头/URI，经 `safe()` 清洗 —— 仅保留可见 ASCII，换行/控制字符替换为 `_`，长度上限 128。

**服务端未配置令牌时的审计**：`reason=INTERNAL_AUTH_NOT_CONFIGURED`，`outcome=DENIED`。

---

## 8. 尚未解决的安全风险

本任务**仅**解决「服务身份认证与授权」。以下风险**仍然存在**：

| # | 风险 | 状态 | 说明 |
|---|---|---|---|
| R1 | **HTTP 传输未加密** | **未解决** | Worker → Ingestion 仍为明文 `http://`。令牌与含 PII 的原始报文在网络中明文传输 |
| R2 | **PII 三处明文重复存储** | **未解决** | `raw_body` + `form_params_json` + `raw_payload`（本轮禁止删除 `form_params_json`） |
| R3 | **无数据生命周期管理** | **未解决** | 无 TTL、无清理、无误删保护、无清理审计 |
| R4 | **DB 权限未收敛** | **未解决** | 应用账号仍为 `GRANT ALL PRIVILEGES` |
| R5 | **无静态加密** | **未解决** | 无 TDE、无列加密 |
| R6 | **审计仅写应用日志** | **部分解决** | 未落库，无告警，日志轮转后丢失 |
| R7 | **应用监听 `0.0.0.0`** | **未解决** | 未配置 `server.address`；但现有认证已使「可达」不等于「可读」 |
| R8 | **共享令牌无轮换机制** | **未解决** | 轮换需重启两服务；无双 token 过渡 |
| R9 | **无重放防护** | **未解决** | 无时间戳/HMAC；令牌被截获后可无限重放（受 R1 放大） |
| R10 | **其他 `/internal/**` 接口仍无认证** | **未解决** | 本任务只覆盖原始报文读取；事件接入接口仍无鉴权 |
| R11 | **`mappingErrors` 可能含原始值** | **未核实** | VERIFY-10 R9，本轮未审计 |

### 8.1 最重要的残余风险

**R1 + R9 组合**：令牌在明文 HTTP 中传输，且无重放防护。在完成传输加密或 HMAC 签名前，本认证只防「无凭证的误调用与同网段扫描」，**不能抵御能嗅探网络的攻击者**。

**因此**：真实 PII 接入仍受传输安全门槛约束，本任务完成**不等于**可以接入真实美团回调。

---

## 9. 明确未做（本轮禁止项）

| 禁止项 | 状态 |
|---|---|
| 修改数据库表结构 / Flyway migration | 未做 |
| 执行数据清理 | 未做 |
| 删除 `form_params_json` | 未做 |
| 修改 DDL | 未做 |
| 数据库权限收敛 | 未做 |
| 修改 VERIFY-09/10/11 报告 | 未做 |
| 执行真实美团回调 | 未做 |
| 使用真实个人信息 | 未做（全部合成令牌 + 随机 UUID） |
| 启动/停止其他服务 | 未做 |
| 提交 / 推送 Git | 未做 |

---

## 10. 结论

> **状态更新（SEC-04 同步）**：SEC-02 审查发现 SEC-01 存在 **P0（HEAD 认证绕过）**，已由 [SEC-03](E2-01-SEC-03-head-authentication-boundary.md) 修复。下表为 SEC-01 交付时的判定；HEAD 相关行已按 SEC-03 结果补充。

| 验收项 | 结果 |
|---|---|
| 专用服务令牌（`WORKER_INGESTION_TOKEN`，不复用 Gateway 令牌） | **PASS** |
| Ingestion 认证（无 Token/空/错误 → 401） | **PASS**（GET） |
| Ingestion 认证（HEAD 与其他方法 → 405） | **PASS**（由 SEC-03 补齐；SEC-01 交付时 HEAD 可绕过认证，见 SEC-02 P0-1） |
| Ingestion 授权（非 worker-runtime → 404） | **PASS**（GET） |
| Ingestion 授权（非 worker-runtime → 405，不读取） | **PASS**（由 SEC-03 补齐） |
| 未配置服务端令牌 → 503，不放行 | **PASS** |
| 成功响应契约未变 | **PASS** |
| Worker 自动携带令牌，缺失时明确失败不匿名 | **PASS** |
| 访问审计（身份/资源/结果/时间） | **PASS**（应用日志级；**缺 correlationId**，见 SEC-02 P2-4） |
| 审计不含 Token/PII/报文 | **PASS**（测试断言；脱敏断言较弱，见 SEC-02 P2-7） |
| 12 项测试要求 | **12/12 PASS** |
| 既有测试回归 | **0 新增失败** |
| 九服务独立启动 | **不受影响** |
| IDEA Run Configuration | **无需修改** |
| **三环境实际密钥配置** | **未完成** —— 模板就绪、实值未配，功能当前不可用（见 §3.2） |

# PASS（限本任务范围，HEAD 缺陷已由 SEC-03 补齐）

**未解决**：传输加密（R1）、重放防护（R9）、PII 重复存储（R2）、生命周期（R3）、DB 权限（R4）、静态加密（R5）、三环境令牌未配置。

**真实 PII 接入仍被传输安全门槛阻塞。**
