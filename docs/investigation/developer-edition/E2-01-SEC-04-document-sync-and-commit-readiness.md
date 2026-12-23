# E2-01-SEC-04：安全审查文档同步与提交前核验

> 文档类型：**执行记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[SEC-01](E2-01-SEC-01-service-authentication-implementation.md)、[SEC-02](E2-01-SEC-02-security-implementation-review.md)、[SEC-03](E2-01-SEC-03-head-authentication-boundary.md)
> 状态：文档已同步，**未提交、未推送**

## 0. 执行前 Git 状态

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `c9b6ff0ee8f58bfa80225cf65d9ec91cb08d22c5`（与预期一致） |
| 工作区 | SEC-01 的 10 个 `M` + 8 个 `??`（含 3 份 SEC 报告 + 3 份 VERIFY 报告）**全部保留** |

未清理、未覆盖任何已有修改。

---

## 1. 实际修改的文档及修改内容

### 1.1 `docs/investigation/developer-edition/E2-01-SEC-02-security-implementation-review.md`

| 位置 | 修改 |
|---|---|
| §2.4 方法判断 | 标题由 `PASS（含 P2-2）` 改为 `FAIL（P0-1，已由 SEC-03 修复）`；**保留 SEC-02 当时的原始代码与推断**（明确标注「已被证伪」）；追加 SEC-03 实测 7 项失败证据表；说明根因（Spring MVC 把 HEAD 分派给 `@GetMapping`）；严重性 `P2 → P0` |
| §3 问题分级 | 新增 **P0（阻止提交）** 区块，含 P0-1；P2-2 划删除线并标注「已升级为 P0-1 并由 SEC-03 修复」；补注 SEC-02 当时「无 P0」判断的错误原因 |
| §4 是否阻止提交 | 改为「SEC-02 执行时存在 1 项 P0；SEC-04 同步后已修复，当前无未修复 P0」；标注 P1-1 的处理建议 (b) 已执行 |
| §5.1 未验证事项 | U1（HEAD 是否绕过）划删除线，改为「已由 SEC-03 实测确认并修复」 |
| §6 最终结论 | 保留 SEC-02 原始判定表并标注「SEC-02 执行时」；新增 §6.1「当前状态（含 SEC-03 修复结果）」表；明确指出「核心判断第 1 点部分错误」 |

**关键原则**：未把修复后的结果伪装成 SEC-02 当时已验证通过。所有修改都以「状态更新（SEC-04 同步）」标注时间与来源。

### 1.2 `docs/investigation/developer-edition/E2-01-SEC-01-service-authentication-implementation.md`

| 位置 | 修改 |
|---|---|
| §3.2 三环境配置方式 | 标题下新增「状态修正（SEC-04 同步）」块：明确原表述「已就绪」不准确，实为**模板就绪、实值未配**；表格改为四列（配置机制 / 实际密钥状态 / 当前可用性）；逐环境标注「未配置」「不可用」；补充恢复方式（4 步，未执行） |
| §10 结论 | 新增「状态更新」说明；新增 3 行：HEAD 与其他方法 → 405（由 SEC-03 补齐）、授权 HEAD 不读取、**三环境实际密钥配置未完成**；结论标题改为「PASS（限本任务范围，HEAD 缺陷已由 SEC-03 补齐）」 |

**未做**：未生成密钥、未修改任何 `.env` 文件、未把未执行的环境验证描述为通过。

### 1.3 `docs/architecture/02-application-architecture.md`（安全通用约束）

**先检查现有规范**：`grep "^#.*安全" docs/architecture/*.md` 找到 5 处安全章节，其中 `02-application-architecture.md` §4.3 已有「业务 API 认证与调用方身份」，是最合适的补充位置。**未新建文档**。

| 变更 | 内容 |
|---|---|
| 新增 §4.4 内部服务间认证（已实现，SEC-01/SEC-03） | 凭证头、令牌来源、恒定时间比较、双条件身份判定、不复用 Gateway 令牌、失败语义（401/503/404）；明确当前仅覆盖原始报文读取接口，**其他 `/internal/**` 尚未审查** |
| 新增 §4.5 受保护接口的认证过滤约束（强制） | 核心约束原文 + 4 条具体要求 + SEC-03 反例代码 |
| 原「服务数据访问」表 | 从 §4.3 尾部移到 §4.6，避免打断新增章节 |

**核心约束原文**：

> 不得仅根据 HTTP 方法决定是否执行认证过滤。所有可能进入受保护业务处理逻辑的请求都必须经过认证与授权；不支持的方法应明确拒绝，不得触发敏感业务读取。

**未宣称**其他 `/internal/**` 接口已完成安全审查（§4.4 明确写「其他 `/internal/**` 接口尚未完成安全审查，不得据此推断它们已受保护」）。

### 1.4 `docs/README.md`（文档索引）

在「调查记录（非权威，默认不加载）」下新增 7 条索引：VERIFY-09/10/11、SEC-01/02/03/04，各附一句话说明与状态。

### 1.5 SEC-03 报告

核验内容完整性，**未做事实性修改**。检查项：

| 要求 | 结果 |
|---|---|
| 修复前 HEAD 绕过证据 | 有（7 项失败输出 + 场景表） |
| 修复策略：路径匹配即认证，非 GET 返回 405 | 有（§2.1 方案对比 + §3.1 代码） |
| 10 项测试通过 | 有（§4.2、§4.3 矩阵） |
| `loadRawPayload()` 未被未授权请求触发 | 有（§5 专门章节） |
| SEC-01 既有测试回归结果 | 有（§6.1，19 项） |
| 未解决风险 | 有（§7.2，R1–R7） |

---

## 2. SEC-01/02/03 一致性核验

| 检查项 | 结果 |
|---|---|
| SEC-02 将 HEAD 缺陷标为 P0 | 是 |
| SEC-02 记录修复前实测 200 | 是 |
| SEC-02 记录未授权身份也能读取 | 是 |
| SEC-02 标明已由 SEC-03 修复 | 是（16 处引用 SEC-03） |
| SEC-02 保留历史结论 | 是（原代码与推断保留并标注「已被证伪」） |
| SEC-01 修正「三环境已就绪」 | 是 |
| SEC-01 明确三环境未配置令牌 | 是（逐环境标注） |
| SEC-01 明确功能当前不可用、服务端 503 | 是 |
| SEC-03 与 SEC-02 结论一致 | 是（13 处引用 SEC-02） |
| 通用约束已沉淀 | 是（架构 §4.5） |
| 未夸大其他 `/internal/**` 已审查 | 是（架构 §4.4 显式声明） |

**交叉引用完整性**：SEC-01 → SEC-03（4 处）、SEC-02 → SEC-03（16 处）、SEC-03 → SEC-02（13 处）。

---

## 3. 代码和测试文件保留情况

**生产代码（SEC-01 + SEC-03）**

| 文件 | 状态 |
|---|---|
| `platform-contracts/.../auth/InternalServiceAuthentication.java` | 存在 |
| `ingestion/.../internalauth/InternalServiceTokenVerifier.java` | 存在 |
| `ingestion/.../internalauth/InternalAccessAuditor.java` | 存在（含 SEC-03 新增 `METHOD_NOT_ALLOWED`） |
| `ingestion/.../internalauth/RawPayloadAuthenticationFilter.java` | 存在（含 SEC-03 修复：`SUPPORTED_METHOD`、方法检查、`shouldNotFilter` 只看路径） |
| `ingestion/.../internalauth/InternalAuthenticationConfiguration.java` | 存在 |
| `ingestion/.../event/IngestionEventController.java` | 存在（修改） |
| `worker-runtime/.../execution/IngestionRawPayloadResolver.java` | 存在（修改） |

**测试代码**

| 文件 | 状态 |
|---|---|
| `InternalServiceTokenVerifierTest.java` | 存在 |
| `RawPayloadAuthenticationFilterIntegrationTest.java` | 存在 |
| `UnconfiguredTokenIT.java` | 存在 |
| `RawPayloadMethodBoundaryIntegrationTest.java`（SEC-03） | 存在 |
| `IngestionEventControllerIntegrationTest.java` | 存在（修改） |
| `IngestionRawPayloadResolverTest.java` | 存在（修改） |

**SEC-03 修复点确认**：

```
60:        // 只按路径决定是否认证，不按 HTTP 方法放行。
75:    private static final String SUPPORTED_METHOD = "GET";
88:        if (!SUPPORTED_METHOD.equalsIgnoreCase(request.getMethod())) {
90:                    InternalAccessAuditor.Reason.METHOD_NOT_ALLOWED, request.getMethod(), path);
```

**无临时探针文件残留**（`ls internalauth/` 只有 4 个正式测试类）。

---

## 4. 密钥及敏感信息检查结果

对 4 份 SEC 报告扫描 `synthetic-ingestion-worker-token`、`[a-f0-9]{32,}`、`password=`、`secret=`、`BEGIN.*PRIVATE`：

| 文件 | 命中 | 判定 |
|---|---|---|
| SEC-01 | 2 处：commit SHA、`INGESTION_DB_PASSWORD=<from .env.dev>` 占位符 | 安全 |
| SEC-02 | 2 处：commit SHA、`synthetic-ingestion-worker-token`（**合成测试令牌**） | 安全 |
| SEC-03 | 2 处：commit SHA、`<from .env.dev>` 占位符 | 安全 |

| 检查项 | 结果 |
|---|---|
| 真实令牌值 | **无** |
| 真实数据库密码 | **无**（仅占位符 `<from .env.dev>`） |
| 真实 PII | **无**（全部合成数据 + 随机 UUID） |
| 私钥 / 证书 | **无** |
| 合成测试令牌 | 有（`synthetic-ingestion-worker-token`），仅测试用途，不构成泄露 |

**结论：PASS**。

---

## 5. 完整工作区文件清单

### 5.1 修改（11 个，其中 1 个为本任务新增修改）

```
 M deploy/compose/compose.yaml
 M deploy/compose/create-local-secrets.sh
 M deploy/environments/.env.dev.example
 M deploy/environments/.env.local.example
 M services/ingestion/src/main/java/.../event/IngestionEventController.java
 M services/ingestion/src/main/resources/application.yml
 M services/ingestion/src/test/java/.../event/IngestionEventControllerIntegrationTest.java
 M services/worker-runtime/src/main/java/.../execution/IngestionRawPayloadResolver.java
 M services/worker-runtime/src/main/resources/application.yml
 M services/worker-runtime/src/test/java/.../execution/IngestionRawPayloadResolverTest.java
 M docs/architecture/02-application-architecture.md        ← 本任务
 M docs/README.md                                          ← 本任务
```

> 实际为 12 个 `M`（`02-application-architecture.md` 与 `README.md` 为本任务新增修改）。

### 5.2 未跟踪（10 个）

```
?? platform-contracts/src/main/java/.../auth/InternalServiceAuthentication.java
?? services/ingestion/src/main/java/.../internalauth/                    （4 个文件）
?? services/ingestion/src/test/java/.../internalauth/                   （4 个文件）
?? docs/investigation/developer-edition/E2-01-VERIFY-09-...md
?? docs/investigation/developer-edition/E2-01-VERIFY-10-...md
?? docs/investigation/developer-edition/E2-01-VERIFY-11-...md
?? docs/investigation/developer-edition/E2-01-SEC-01-...md
?? docs/investigation/developer-edition/E2-01-SEC-02-...md
?? docs/investigation/developer-edition/E2-01-SEC-03-...md
?? docs/investigation/developer-edition/E2-01-SEC-04-...md
```

### 5.3 是否有意外修改其他文件

**无。** 除 SEC-01/03 的代码与测试、以及本任务修改的 2 个文档外，工作区无其他变更。`git status` 中不存在未预期的 `M`。

---

## 6. 建议提交分组、文件清单和 commit message

> **本节仅为建议。未执行任何 `git add` / `commit` / `push`。**

### 6.1 提交分组

#### 分组 1：SEC-01 服务身份认证实现

**文件（12 个）**

```
platform-contracts/src/main/java/com/mtx/dataplatform/contracts/auth/InternalServiceAuthentication.java
services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/internalauth/InternalServiceTokenVerifier.java
services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/internalauth/InternalAccessAuditor.java
services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/internalauth/RawPayloadAuthenticationFilter.java
services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/internalauth/InternalAuthenticationConfiguration.java
services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/event/IngestionEventController.java
services/ingestion/src/main/resources/application.yml
services/ingestion/src/test/java/com/mtx/dataplatform/ingestion/internalauth/InternalServiceTokenVerifierTest.java
services/ingestion/src/test/java/com/mtx/dataplatform/ingestion/internalauth/RawPayloadAuthenticationFilterIntegrationTest.java
services/ingestion/src/test/java/com/mtx/dataplatform/ingestion/internalauth/UnconfiguredTokenIT.java
services/ingestion/src/test/java/com/mtx/dataplatform/ingestion/event/IngestionEventControllerIntegrationTest.java
services/worker-runtime/src/main/java/com/mtx/dataplatform/workerruntime/execution/IngestionRawPayloadResolver.java
services/worker-runtime/src/main/resources/application.yml
services/worker-runtime/src/test/java/com/mtx/dataplatform/workerruntime/execution/IngestionRawPayloadResolverTest.java
deploy/compose/compose.yaml
deploy/compose/create-local-secrets.sh
deploy/environments/.env.dev.example
deploy/environments/.env.local.example
```

```
feat(ingestion): authenticate Worker raw-payload reads with a dedicated service token

Add X-Service-Token based service authentication and authorization to
GET /internal/ingestion/records/{id}/raw-payload.

- Token from WORKER_INGESTION_TOKEN, never reused from IDENTITY_GATEWAY_TOKEN
- Constant-time comparison; unset token fails closed with 503
- Only worker-runtime is authorized; unauthorized services get 404
- Structured access audit without token, payload or PII
- Missing token does not block the nine services from starting independently
```

> **注意**：`RawPayloadAuthenticationFilter.java` 同时包含 SEC-03 的修复。若要求严格分离，需用 `git add -p` 拆分（见 §6.2）。

#### 分组 2：SEC-03 HEAD 认证边界修复

**文件（3 个，其中 2 个与分组 1 重叠）**

```
services/ingestion/src/main/java/.../internalauth/RawPayloadAuthenticationFilter.java   （部分 hunks）
services/ingestion/src/main/java/.../internalauth/InternalAccessAuditor.java            （部分 hunks）
services/ingestion/src/test/java/.../internalauth/RawPayloadMethodBoundaryIntegrationTest.java  （新文件）
```

```
fix(ingestion): reject non-GET methods on the raw-payload endpoint before authentication

The filter previously skipped itself for any non-GET method, so an
unauthenticated HEAD was dispatched to the @GetMapping handler and returned
200 with the raw payload digest (and for authorized-but-unpermitted services,
the payload itself).

- shouldNotFilter now matches on path only
- method check runs before token verification; non-GET returns 405
- never calls loadRawPayload for rejected requests (verified with a spy)
```

#### 分组 3：审查与执行报告

**文件（7 个）**

```
docs/investigation/developer-edition/E2-01-VERIFY-09-raw-payload-evidence-audit.md
docs/investigation/developer-edition/E2-01-VERIFY-10-pii-security-governance-audit.md
docs/investigation/developer-edition/E2-01-VERIFY-11-pii-security-architecture.md
docs/investigation/developer-edition/E2-01-SEC-01-service-authentication-implementation.md
docs/investigation/developer-edition/E2-01-SEC-02-security-implementation-review.md
docs/investigation/developer-edition/E2-01-SEC-03-head-authentication-boundary.md
docs/investigation/developer-edition/E2-01-SEC-04-document-sync-and-commit-readiness.md
docs/architecture/02-application-architecture.md
docs/README.md
```

```
docs(security): record raw-payload evidence audit and SEC-01/02/03 review trail

- VERIFY-09/10/11: raw-payload retention, PII governance and minimal security architecture
- SEC-01/02/03/04: implementation, review, HEAD boundary fix and doc sync
- architecture §4.4/§4.5: internal service auth and the "never gate auth on HTTP method" rule
```

### 6.2 关于分组 1 与分组 2 的重叠

`RawPayloadAuthenticationFilter.java` 与 `InternalAccessAuditor.java` 同时被 SEC-01 与 SEC-03 修改。两种处理方式：

| 方式 | 做法 | 评价 |
|---|---|---|
| A（推荐，务实） | 合并为一次提交，或按「SEC-01 + SEC-03」两次提交但第二个提交只含 SEC-03 的 hunk | 避免用 `git add -p` 手工拆 hunk 的风险 |
| B（严格） | 用 `git add -p` 把 SEC-03 的 hunk 拆到第二个提交 | 历史更清晰，但操作易错 |

**建议**：若追求历史清晰，可用方式 B；若追求低风险，把 SEC-01 与 SEC-03 合并为一次 `feat(ingestion)` 提交，commit message 中同时说明认证与 HEAD 修复。

### 6.3 不应混入的修改

以下文件属于**其他任务**（VERIFY-07 的 Doris COMMENT 与 VERIFY-08 的测试），当前工作区**不含**这些变更（已在 `c9b6ff0` 提交）。**无需担心混入**。

---

## 7. 尚未解决的风险

| # | 风险 | 来源 | 状态 |
|---|---|---|---|
| R1 | `.env.dev` / `.env.local` 缺 `WORKER_INGESTION_TOKEN`，三环境功能不可用 | SEC-02 P1-1 | **未解决**（本任务禁止配置密钥） |
| R2 | local `secrets/worker_ingestion_token` 文件未生成 | SEC-02 P2-5 | 未解决 |
| R3 | 审计缺 correlationId | SEC-02 P2-4 | 未解决 |
| R4 | Controller 异常路径无审计 | SEC-02 P2-3 | 未解决 |
| R5 | Filter 正则与 Controller 映射双份定义 | SEC-02 P2-1 | 未解决 |
| R6 | 2 项测试名实不符 / 空验证 | SEC-02 P2-6/7 | 未解决 |
| R7 | HTTP 明文传输 | SEC-02 R1 | 未解决 |
| R8 | 无重放防护 | SEC-02 R2 | 未解决 |
| R9 | 其他 `/internal/**` 接口仍无认证 | SEC-02 R7 | 未解决 |
| R10 | PII 三处明文重复、无生命周期、DB 权限未收敛、无静态加密 | VERIFY-10 | 未解决 |

**R9 特别说明**：架构 §4.5 已沉淀通用约束，但**未对任何其他 `/internal/**` 接口实施认证**。该约束是「未来实现时必须遵守的规则」，不是「已完成的保护」。

**真实 PII 接入仍被传输安全（R7）与重放防护（R8）门槛阻塞。**

---

## 8. 最终结论

# PASS WITH ISSUES

| 验收项 | 结果 |
|---|---|
| SEC-02 将 HEAD 绕过升级为 P0 | **PASS** |
| SEC-02 记录修复前实测 200 与真实读取 | **PASS** |
| SEC-02 记录未授权身份也能读取 | **PASS** |
| SEC-02 标明已由 SEC-03 修复 | **PASS** |
| SEC-02 保留历史审查结论 | **PASS**（原代码与推断保留，标注「已被证伪」） |
| SEC-01 修正「三环境已就绪」表述 | **PASS** |
| SEC-01 明确三环境未配置、功能不可用、服务端 503 | **PASS** |
| 通用约束已补充至现有架构文档 | **PASS**（§4.5，未新建重复规范） |
| 未宣称其他 `/internal/**` 已审查 | **PASS** |
| SEC-03 内容完整 | **PASS**（6 项检查全通过） |
| SEC-01/02/03 相互一致 | **PASS** |
| 代码与测试全部保留 | **PASS** |
| 无意外修改其他文件 | **PASS** |
| 无密钥/PII 泄露 | **PASS** |
| Markdown 链接有效 | **PASS**（8/8 索引链接解析成功） |
| 未提交、未推送 | **PASS** |
| 三环境令牌配置 | **未完成**（R1，本任务边界外） |

**PASS WITH ISSUES 的原因**：文档同步本身完整正确，但 SEC-02 发现的 **P1-1（三环境未配置令牌）** 与若干 P2 项仍未解决，SEC-01 因此尚不具备「三环境可用」的验收条件。

**未提交、未推送。HEAD 仍为 `c9b6ff0`。**
