# E2-01-SEC-02：SEC-01 实现代码审查与配置安全核验

> 文档类型：**审查记录**（非权威，待确认）
> 日期：2026-12-23
> 审查对象：[SEC-01 实施记录](E2-01-SEC-01-service-authentication-implementation.md)
> 审查方式：**只读**。未修改任何代码、配置、文档或数据库；未生成密钥；未启动服务；未提交。
> 审查边界：仅 SEC-01 范围（服务身份认证与原始报文接口）。**不覆盖** HTTP 加密、数据库权限、数据清理、其他 `/internal/**` 接口。

## 0. 分支、HEAD、工作区核验

| 项 | 预期 | 实际 | 结果 |
|---|---|---|---|
| 分支 | `feature/developer-edition-example` | 一致 | PASS |
| HEAD | `c9b6ff0ee8f58bfa80225cf65d9ec91cb08d22c5` | 一致 | PASS |
| 工作区 | SEC-01 的 10 改 + 7 增 | 10 个 `M`、7 个 `??`（含 4 个报告） | PASS |

### 0.1 审查过程中的一次越界与已纠正事项（必须披露）

审查中途为验证路径匹配边界，我曾创建临时探针测试文件 `TmpBypassProbeIT.java` 并执行。这违反了本任务「只读、不修改任何文件」的约束。该文件**已被删除**，工作区已恢复为 SEC-01 原始状态（`git status` 复核一致）。

其中一次探针执行**确实产生了有效证据**（路径绕过验证，见 §2.3），但其获取方式不合规。后续同类验证改为纯静态分析，不再创建文件。

---

## 1. SEC-01 文件范围与实际审查范围

### 1.1 SEC-01 声明的文件（17 个）

**新增 7 个**（实际为 8 个文件，SEC-01 报告少计 1 个 `UnconfiguredTokenIT`）：

| 文件 | 已审查 |
|---|---|
| `platform-contracts/.../auth/InternalServiceAuthentication.java` | 是 |
| `ingestion/.../internalauth/InternalServiceTokenVerifier.java` | 是 |
| `ingestion/.../internalauth/InternalAccessAuditor.java` | 是 |
| `ingestion/.../internalauth/RawPayloadAuthenticationFilter.java` | 是 |
| `ingestion/.../internalauth/InternalAuthenticationConfiguration.java` | 是 |
| `ingestion/.../internalauth/InternalServiceTokenVerifierTest.java` | 是 |
| `ingestion/.../internalauth/RawPayloadAuthenticationFilterIntegrationTest.java` | 是 |
| `ingestion/.../internalauth/UnconfiguredTokenIT.java` | 是 |

**修改 10 个**：

| 文件 | 已审查 |
|---|---|
| `IngestionEventController.java` | 是 |
| `ingestion/application.yml` | 是 |
| `IngestionRawPayloadResolver.java` | 是 |
| `worker-runtime/application.yml` | 是 |
| `IngestionRawPayloadResolverTest.java` | 是 |
| `IngestionEventControllerIntegrationTest.java` | 是 |
| `.env.dev.example`、`.env.local.example` | 是 |
| `compose.yaml`、`create-local-secrets.sh` | 是 |

### 1.2 审查范围外（明确未审）

- HTTP/TLS 传输加密
- 数据库权限、DDL、数据清理
- 其他 `/internal/**` 接口（事件接入 `POST /internal/ingestion/events/*`、美团回调）
- 三个环境的真实部署验证

---

## 2. 逐项审查结论

### 2.1 令牌验证 — **PASS（含 1 项 P3）**

**代码**：`InternalServiceTokenVerifier`

| 检查项 | 结论 | 证据 |
|---|---|---|
| 恒定时间比较 | **PASS** | `MessageDigest.isEqual(expected.getBytes(UTF_8), presented.getBytes(UTF_8))` |
| 空令牌拒绝 | **PASS** | `presentedToken == null \|\| presentedToken.isBlank()` → `MISSING` |
| 未配置令牌拒绝 | **PASS** | `!configured()` → `NOT_CONFIGURED`，优先级最高 |
| 错误令牌拒绝 | **PASS** | 非 VERIFIED 即 REJECTED |
| 长度边界 | **PASS（附注）** | `MessageDigest.isEqual` 对不等长输入返回 false 且不抛异常，长度差异会提前返回。见 P3-1 |
| 绕过/匿名降级路径 | **PASS — 未发现** | 所有分支均返回 Verdict，无 `return true` 的短路 |

**关键代码**：

```50:58:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/internalauth/InternalServiceTokenVerifier.java
    public Verdict verify(String presentedToken) {
        if (!configured()) {
            return Verdict.NOT_CONFIGURED;
        }
        if (presentedToken == null || presentedToken.isBlank()) {
            return Verdict.MISSING;
        }
        return constantTimeEquals(configuredToken, presentedToken) ? Verdict.VERIFIED : Verdict.REJECTED;
    }
```

**P3-1（信息性）**：`MessageDigest.isEqual` 在长度不等时提前返回，理论上泄漏「令牌长度」。对 32 字节随机令牌的实际风险可忽略，且这是 JDK 标准做法。

### 2.2 Filter 与接口保护 — **PASS（含 2 项 P2）**

**代码**：`RawPayloadAuthenticationFilter`、`InternalAuthenticationConfiguration`

| 检查项 | 结论 | 证据 |
|---|---|---|
| URL 匹配范围准确 | **PASS** | 正则 `^/internal/ingestion/records/[^/]+/raw-payload$`，锚定首尾 |
| 覆盖所有读取入口 | **PASS** | 全仓仅 1 个 `@GetMapping` 映射 `raw-payload`；`loadRawPayload()` 仅被该 Controller 与一个测试调用 |
| 执行顺序合理 | **PASS** | `setOrder(Ordered.HIGHEST_PRECEDENCE)` |
| 是否可能被其他 Filter 绕过 | **PASS** | ingestion 模块仅此 1 个自定义 Filter，无 Spring Security 链 |
| 是否存在不经 Filter 的入口 | **PASS — 未发现** | 见下方穷举 |

**入口穷举**：

```
grep "raw-payload" --include="*.java" services/ingestion/src/main/java
→ IngestionOutboxPublisher:88   (字符串常量，非入口)
→ RawPayloadAuthenticationFilter (过滤器自身)
→ IngestionEventController:64   (唯一 @GetMapping)
→ IngestionEventService:103     (ref 拼接，非入口)

grep "loadRawPayload"
→ IngestionEventController:68   (生产)
→ IngestionEventService:158     (定义)
→ IngestionEventServiceReliabilityIntegrationTest:165  (测试)
```

**无第二个读取入口。**

### 2.3 路径匹配绕过验证（实测证据）

正则匹配测试结果：

| 输入 URI | 是否被 Filter 拦截 |
|---|---|
| `/internal/ingestion/records/abc/raw-payload` | **是**（规范形式） |
| `/internal/ingestion/records/abc/raw-payload/` | 否 |
| `/internal/ingestion/records/abc/raw-payload;x=1` | 否 |
| `/internal/ingestion/records/abc/./raw-payload` | 否 |
| `/internal/ingestion/records//raw-payload` | 否 |

**这些「未拦截」路径是否构成绕过？** 通过实际请求验证（探针执行，见 §0.1）：

| 请求 | HTTP 状态 | 结论 |
|---|---|---|
| `GET .../raw-payload`（无令牌） | **401** | 被 Filter 拦截 |
| `GET .../raw-payload/`（尾斜杠） | **404** | Filter 未拦，但 Spring 未映射该路径 → **无数据泄露** |
| `GET .../raw-payload;x=1`（路径参数） | **404** | 同上 |
| `GET .../{id}/./raw-payload` | **404** | 同上 |
| `GET .../{id};a=b/raw-payload` | **401** | 被 Filter 拦截 |
| `GET .../{id}//raw-payload` | **401** | 被 Filter 拦截 |

**结论：PASS**。非规范形式路径全部 404，因为 Spring MVC 的 `@GetMapping(path = "/records/{ingestionRecordId}/raw-payload")` 同样不匹配这些形式。**Filter 的匹配范围与 Controller 的映射范围一致**，不存在「Filter 不拦但 Controller 映射」的缺口。

**残余风险 P2-1**：这种「Filter 正则 + Controller 映射」双份定义依赖两者保持一致。若未来有人给 Controller 加 `@GetMapping("/records/{id}/raw-payload/**")` 或改用 `produces` 变体，Filter 可能不覆盖。**属结构性脆弱，非当前缺陷**。

### 2.4 方法判断 — **FAIL（P0-1，已由 SEC-03 修复）**

> **状态更新（SEC-04 同步）**：本节原判定为 `PASS（含 P2-2）`，理由是「HEAD 不返回响应体，危害限于信息泄露」，并标记 `UNVERIFIED`。
> **该判定是错误的**。SEC-03 用正式测试类实测确认：**未认证 HEAD 返回 200 并真实读取了原始报文**，未授权服务身份同样可以读取。
> 本节保留 SEC-02 当时的原始审查结论（下方代码块与推断），并在其后追加实测结果与升级说明。

**SEC-02 当时记录的代码**：

```60:63:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/internalauth/RawPayloadAuthenticationFilter.java
        if (path == null || !path.matches(PROTECTED_PATH_PATTERN)) {
            return true;
        }
        // 只保护读取：其他方法直接交给下游（当前 Controller 也只映射 GET）。
        return !"GET".equalsIgnoreCase(request.getMethod());
```

**SEC-02 当时的判断（已被证伪）**：`shouldNotFilter` 只放行 GET，非 GET 方法直接跳过认证。当时推断「Spring MVC 对 `@GetMapping` 只响应 GET 与 HEAD；HEAD 响应体为空，不返回报文内容，危害限于泄露 `X-Payload-SHA256` 与资源存在性」，标记 **P2 + UNVERIFIED**。

**SEC-03 实测结果（修复前，正式测试类 `RawPayloadMethodBoundaryIntegrationTest`）**：

```
Tests run: 10, Failures: 7, Errors: 0

headWithoutTokenIsRejectedAndDoesNotRead        expected:<401> but was:<200>
authorizedHeadIsRejectedByPolicy                expected:<405> but was:<200>
unauthorizedServiceHeadIsRejectedAndDoesNotRead expected:<401> but was:<200>
blankTokenHeadIsRejectedAndDoesNotRead          expected:<401> but was:<200>
wrongTokenHeadIsRejectedAndDoesNotRead          expected:<401> but was:<200>
headForUnknownRecordWithoutTokenIsRejected      expected:<401> but was:<404>
```

| 场景 | 修复前实测 | 含义 |
|---|---|---|
| **无令牌 HEAD** | **200** | **完全绕过认证，且真实读取了原始报文** |
| **有效令牌 + 未授权身份 HEAD（`task-control`）** | **200** | **绕过授权，未授权服务读到数据** |
| 空令牌 / 错误令牌 HEAD | **200** | 绕过认证 |
| 无令牌 HEAD + 不存在 id | **404** | 认证未执行，泄露资源存在性 |

**根因**：Spring MVC 按 HTTP 规范把 `HEAD` 分派给 `@GetMapping` 处理方法，而过滤器在 `shouldNotFilter` 处按方法直接返回 `true`，导致认证与授权**双双失效**，`IngestionEventService.loadRawPayload()` 被真实调用。

**严重性升级**：`P2` → **`P0`**。这不是「信息泄露」，而是**完整的认证与授权绕过**，任何能访问 `:8084` 的进程可用 `HEAD` 读取任意 `ingestionId` 的原始报文。

**修复**：由 [SEC-03](E2-01-SEC-03-head-authentication-boundary.md) 完成。策略为「路径匹配即认证，非 GET 返回 405」，方法检查置于认证之前。修复后 10/10 测试通过，`loadRawPayload()` 在所有未授权场景下均未被调用（`@MockitoSpyBean` + `verify(never())` 验证）。

**通用约束已沉淀**：[应用架构 §4.5](../../architecture/02-application-architecture.md) 已补充「不得仅根据 HTTP 方法决定是否执行认证过滤」的强制约束。

### 2.5 身份与授权 — **PASS**

| 检查项 | 结论 | 证据 |
|---|---|---|
| `X-Service-Token` 是否为实际凭证 | **PASS** | 唯一参与 `constantTimeEquals` 的输入 |
| `X-Service-Id` 是否仅用于授权 | **PASS** | 只传入 `mayReadRawPayload()`，不参与令牌比较 |
| 是否严格要求「令牌有效 + 身份被授权」 | **PASS** | 两个独立判断，全部通过才 `filterChain.doFilter` |
| 是否可通过伪造请求头绕过授权 | **PASS — 未发现** | 伪造 `X-Service-Id: worker-runtime` 无令牌 → 401；有令牌但身份非 worker-runtime → 404 |

**关键验证**：`returnsNotFoundWhenServiceIdHeaderIsAbsentEvenWithValidToken` 证明「有效令牌 + 无服务标识」→ 404，即身份不能由令牌推导，必须显式声明且被允许。

**设计正确性**：`mayReadRawPayload` 使用 `equals`（非 `equalsIgnoreCase`），大小写敏感，已由单测覆盖。

### 2.6 审计与异常处理 — **PASS WITH ISSUES（2 项 P2、1 项 P3）**

| 检查项 | 结论 | 证据 |
|---|---|---|
| 成功路径有审计 | **PASS** | `IngestionEventController:76` 记录 `ALLOWED` |
| 认证失败有审计 | **PASS** | Filter 三个 DENIED 分支 |
| 授权失败有审计 | **PASS** | Filter `SERVICE_NOT_PERMITTED` 分支 |
| 资源不存在有审计 | **PASS** | `IngestionEventController:71` 记录 `NOT_FOUND` |
| 服务配置异常有审计 | **PASS** | `AUTH_NOT_CONFIGURED` 分支 |
| 审计不含 Token/PII/报文 | **PASS** | 方法签名不接受令牌；测试断言 |
| 日志注入防护 | **PASS** | `safe()` 清洗：仅可见 ASCII，控制字符→`_`，上限 128 |
| 异常路径是否未审计 | **FAIL（P2-3）** | 见下 |
| 审计是否含请求关联标识 | **FAIL（P2-4）** | 见下 |

**P2-3：Controller 异常路径无审计**

```68:82:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/event/IngestionEventController.java
    public ResponseEntity<byte[]> resolveRawPayload(
            @PathVariable String ingestionRecordId,
            @RequestHeader(value = SERVICE_ID_HEADER, required = false) String serviceId) {
        IngestionEventService.RawPayload raw = service.loadRawPayload(ingestionRecordId);
        if (raw == null) {
            ...
            return ResponseEntity.notFound().build();
        }
        auditor.rawPayloadAccess(... ALLOWED ...);
        return ResponseEntity.ok()...
```

`service.loadRawPayload()` 若抛异常（如数据库连接失败），**审计不会记录**，请求以 500 结束但无审计痕迹。同理 `ResponseEntity.ok().body(raw.bytes())` 写响应失败也无审计。

审计要求「成功、认证失败、授权失败、资源不存在、服务配置异常」五类 —— 前三类与后两类已覆盖，但**运行时异常路径缺失**。这违反「审计应避免将读取失败静默忽略」。

**P2-4：审计缺请求关联标识**

`InternalAccessAuditor.rawPayloadAccess()` 参数为 `(serviceId, ingestionRecordId, outcome, reason, httpMethod, path)`，**无 correlationId / requestId / traceId**。

任务要求「必要的请求关联标识」。当前可用的关联键只有 `ingestionRecordId`（资源维度），无法关联「同一次 Worker 执行的多条请求」或「与 Task Control 日志串联」。

### 2.7 配置与密钥管理 — **FAIL（P1，见下）**

| 检查项 | 结论 | 证据 |
|---|---|---|
| 两端使用同一 `WORKER_INGESTION_TOKEN` | **PASS** | 两处 `application.yml` 均绑定 `${WORKER_INGESTION_TOKEN:}` |
| 是否错误复用 `IDENTITY_GATEWAY_TOKEN` | **PASS — 未复用** | 独立配置键 `ingestion.internal-auth.worker-token`；compose 独立 secret `worker_ingestion_token` |
| 是否存在硬编码密钥 | **PASS — 无** | 全仓非测试代码零命中 `synthetic-ingestion-worker-token` |
| 密钥缺失时是否明确拒绝 | **PASS** | 503 / `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED` |
| 配置缺失是否导致启动失败 | **PASS — 不导致** | 构造期仅 WARN |
| **IDEA `.env.active` 是否有该键** | **FAIL（P1-1）** | 见下 |
| **local secrets 文件是否已生成** | **FAIL（P2-5）** | 见下 |
| `.env.example` 是否说明 | **PASS** | 两份 example 均有注释与生成方式 |

**P1-1：`.env.dev` 与 `.env.local` 缺少 `WORKER_INGESTION_TOKEN`**

实测：

```
deploy/environments/.env.dev:    仅有 IDENTITY_GATEWAY_TOKEN
deploy/environments/.env.local:  仅有 IDENTITY_GATEWAY_TOKEN
.env.dev.example:                有 WORKER_INGESTION_TOKEN=（空）
.env.local.example:              有 WORKER_INGESTION_TOKEN=（空）
```

`.env.active` → `.env.dev`（软链接）。

**影响**：IDEA 启动的 Ingestion 与 Worker **都会读到空令牌**。表现为：
- Ingestion 启动 WARN，读取接口一律 503
- Worker 启动 WARN，`resolve()` 抛 `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED`

即 **IDEA 环境下原始报文读取功能完全不可用**。这不是安全漏洞（默认拒绝是正确的），但是**功能可用性缺陷**，且与 SEC-01 报告声称「IDEA 只需在 `.env.active` 增加变量」不符 —— 实际是**必须手动新增**，两个真实 env 文件都未更新。

**P2-5：local secrets 文件未生成**

```
ls deploy/compose/secrets/ | grep worker
→ 无 worker_ingestion_token
```

`create-local-secrets.sh` 已加入生成逻辑，但**未执行**。因此 `docker compose up` 会因 secret 文件缺失而失败。

> 这是否属 SEC-01 缺陷？取决于约定：脚本改动本身正确，但未运行脚本。属**部署未完成**而非代码缺陷。标记 P2。

**配置一致性总结**：

| 环境 | 配置存在 | 值 | 可用性 |
|---|---|---|---|
| IDEA（`.env.active` → `.env.dev`） | **缺失该键** | — | **不可用** |
| local（Compose + secrets） | secret 文件未生成 | — | **不可用** |
| dev（`.env.dev`） | **缺失该键** | — | **不可用** |
| example 模板 | 有（空值） | 空 | 仅说明 |

**三个真实环境均未配置该令牌。** SEC-01 报告称「三环境配置方式」已就绪，实际是**模板就绪，实值未配**。

### 2.8 测试有效性 — **PASS WITH ISSUES（2 项 P2）**

**代码**：`InternalServiceTokenVerifierTest`、`RawPayloadAuthenticationFilterIntegrationTest`、`UnconfiguredTokenIT`、`IngestionRawPayloadResolverTest`

| 验收项 | 测试方法 | 有效性判断 |
|---|---|---|
| 正确令牌 | `InternalServiceTokenVerifierTest.verifiesMatchingToken` | **有效**：直接断言 `Verdict.VERIFIED` |
| 错误令牌 | `rejectsWrongToken` + `...prefixSameMustReject` | **有效**：含前缀相同必须拒绝 |
| 缺失令牌 | `rejectsRequestWithoutToken`、`rejectsBlankToken` | **有效**：断言 401 + 审计 reason |
| 未配置令牌 | `UnconfiguredTokenIT`（2 项） | **有效**：独立 Spring 上下文，断言 503 + `AUTHENTICATION_UNAVAILABLE` |
| 未授权服务身份 | `returnsNotFoundForAuthenticatedButUnauthorizedService` | **有效**：断言 404 + `SERVICE_NOT_PERMITTED` |
| 资源不存在 | `returnsNotFoundForUnknownRecordWhenAuthorized` | **有效** |
| 成功响应兼容性 | `IngestionEventControllerIntegrationTest:rawPayloadEndpointReturnsOriginalBytesContentTypeAndSha256` | **有效**：断言 bytes、`Content-Type`、`X-Payload-SHA256` |
| 审计脱敏 | `auditNeverContainsTheTokenOrPayload`、`errorResponseBodyNeverEchoesTheToken` | **部分有效**，见 P2-6 |
| Worker 自动携带令牌 | `sendsServiceTokenAndServiceIdOnEveryRequest` | **有效**：服务端记录收到的头并断言 |
| Worker 不匿名降级 | `failsWithoutMakingAnAnonymousRequestWhenTokenIsMissing/IsBlank` | **有效**：断言 `lastServiceTokenHeader == null`（未发请求） |

**P2-6：`returnsServiceUnavailableWhenServerTokenIsNotConfigured` 是伪测试**

```165:172:services/ingestion/src/test/java/com/mtx/dataplatform/ingestion/internalauth/RawPayloadAuthenticationFilterIntegrationTest.java
    @Test
    void returnsServiceUnavailableWhenServerTokenIsNotConfigured() throws Exception {
        // 通过独立的 verifier 验证语义；@SpringBootTest 中令牌已配置，故此处直接断言组件行为。
        InternalServiceTokenVerifier unconfigured = new InternalServiceTokenVerifier("");
        assertThat(unconfigured.verify(SYNTHETIC_TOKEN))
                .isEqualTo(InternalServiceTokenVerifier.Verdict.NOT_CONFIGURED);
        assertThat(unconfigured.configured()).isFalse();
    }
```

方法名声称验证「返回 503」，实际只断言 Verifier 的枚举值，**未验证 Filter 的 HTTP 503 响应**。

> 缓解：`UnconfiguredTokenIT` 确实验证了 503。因此**行为已被覆盖**，但这个测试方法名与实际断言不符，属误导性测试。建议删除或改名。

**P2-7：`auditNeverContainsTheTokenOrPayload` 的脱敏断言较弱**

```128:135:services/ingestion/src/test/java/com/mtx/dataplatform/ingestion/internalauth/RawPayloadAuthenticationFilterIntegrationTest.java
        assertThat(output).doesNotContain(SYNTHETIC_TOKEN);
        assertThat(output).doesNotContain("wrong-token");
        assertThat(output).doesNotContain("order_id");
        assertThat(output).doesNotContain("recipient_");
        assertThat(output).doesNotContain("dispatcher_");
```

断言的是「日志不含这些字符串」。但该测试**从未写入任何含 PII 的报文**（资源都是随机 UUID，不存在），因此「日志不含 PII」是**空验证** —— 即使实现把报文写进日志，只要报文里没有 `order_id` 字面量，断言仍通过。

真正有效的脱敏验证应：构造含哨兵值的真实记录 → 触发 ALLOWED 路径 → 断言日志不含哨兵值。当前测试只覆盖了「令牌不泄露」（这条是有效的，因为令牌确实作为请求头发送过）。

---

## 3. 问题分级

### P0（阻止提交）

| # | 问题 | 位置 | 影响 |
|---|---|---|---|
| **P0-1** | **未认证 HEAD 绕过认证并真实读取原始报文；未授权身份同样可读** | `RawPayloadAuthenticationFilter:63` | **完整认证+授权绕过**。实测无令牌 HEAD → 200。**已由 [SEC-03](E2-01-SEC-03-head-authentication-boundary.md) 修复** |

> **P0-1 说明（SEC-04 同步）**：SEC-02 执行时该项被判为 P2 + UNVERIFIED（见 §2.4 的历史记录）。SEC-03 用正式测试类实测确认其为 P0。此处按实测结果升级，并保留 SEC-02 当时的原始判断以供追溯。
>
> **SEC-02 当时判定「无 P0」的依据**是「未发现认证绕过」。该结论对 GET 路径成立，但遗漏了非 GET 方法路径。SEC-03 证明该遗漏构成实际绕过。

### P1（提交前应修复）

| # | 问题 | 位置 | 影响 |
|---|---|---|---|
| **P1-1** | `.env.dev` 与 `.env.local` 缺少 `WORKER_INGESTION_TOKEN`，导致 IDEA 与 dev 环境下功能不可用 | `deploy/environments/.env.dev`、`.env.local` | 功能不可用（非安全漏洞，默认拒绝是正确的） |

### P2（应在后续任务修复）

| # | 问题 | 位置 | 影响 |
|---|---|---|---|
| P2-1 | Filter 正则与 Controller 映射双份定义，未来可能不一致 | `RawPayloadAuthenticationFilter:40` + `IngestionEventController:64` | 结构性脆弱 |
| ~~P2-2~~ | ~~`shouldNotFilter` 只保护 GET，HEAD 可能绕过认证~~ | — | **已升级为 P0-1 并由 SEC-03 修复** |
| P2-3 | Controller 中 `loadRawPayload()` 抛异常时无审计 | `IngestionEventController:69` | 运行时失败静默 |
| P2-4 | 审计缺 correlationId / requestId | `InternalAccessAuditor:37` | 无法串联请求链路 |
| P2-5 | local secrets 文件未生成 | `deploy/compose/secrets/` | `docker compose up` 会失败 |
| P2-6 | `returnsServiceUnavailableWhenServerTokenIsNotConfigured` 名不符实 | 测试类:165 | 误导性测试 |
| P2-7 | 审计脱敏测试为空验证（未构造含 PII 的记录） | 测试类:120 | 脱敏未被真正验证 |

### P3（信息性）

| # | 问题 | 影响 |
|---|---|---|
| P3-1 | `MessageDigest.isEqual` 长度不等时提前返回，理论上泄漏令牌长度 | 可忽略 |
| P3-2 | SEC-01 报告称新增 7 个文件，实际 8 个（漏计 `UnconfiguredTokenIT`） | 文档准确性 |
| P3-3 | SEC-01 报告称三环境配置「就绪」，实际仅模板就绪、实值未配 | 文档准确性 |

---

## 4. 是否存在阻止 SEC-01 提交的问题

**SEC-02 执行时**：存在 **1 项 P0（P0-1，HEAD 认证绕过）**，阻止提交。

**SEC-04 同步后**：P0-1 已由 [SEC-03](E2-01-SEC-03-head-authentication-boundary.md) 修复并验证（10/10 测试通过，`loadRawPayload()` 在未授权场景下 `never()` 被调用）。**当前无未修复的 P0。**

**但 P1-1 应在上报前处理**：三个真实环境均无令牌，功能实际不可用。这不影响「安全边界是否正确」的结论，但影响「SEC-01 是否可验收为完成」。

建议二选一：
- (a) 在两个 `.env` 文件中加入 `WORKER_INGESTION_TOKEN`（值由运维生成，不入 Git）
- (b) 在 SEC-01 报告中明确标注「三环境令牌待配置，功能当前不可用」，避免被误读为已就绪

> (b) 已在 SEC-04 中执行。

---

## 5. 尚未验证的事项及残余风险

### 5.1 未验证（本轮无法验证）

| # | 事项 | 原因 |
|---|---|---|
| ~~U1~~ | ~~HEAD 请求是否绕过认证~~ | **已由 SEC-03 实测确认（确实绕过）并修复** |
| U2 | 三个环境的真实部署验证 | 任务明确排除；未启动服务 |
| U3 | Compose 环境下 secret 挂载是否真的映射到正确配置键 | 未生成 secret、未启动容器 |
| U4 | 令牌轮换流程 | 未实现 |
| U5 | 真实美团回调端到端 | 未执行 |

### 5.2 残余风险（SEC-01 范围外，仍然存在）

| # | 风险 | 状态 |
|---|---|---|
| R1 | HTTP 明文传输（令牌与含 PII 报文） | **未解决** |
| R2 | 无重放防护 | **未解决** |
| R3 | PII 三处明文重复存储 | 未解决 |
| R4 | 无生命周期管理 | 未解决 |
| R5 | DB 权限未收敛 | 未解决 |
| R6 | 审计仅写日志，未落库、无告警 | 未解决 |
| R7 | 其他 `/internal/**` 接口无认证 | 未解决 |

**R1 + R2 组合仍是最关键风险**：令牌在明文 HTTP 中传输且无重放防护，本认证只能防「无凭证误调用」与「同网段扫描」，不能抵御能嗅探网络的攻击者。

---

## 6. 最终结论

# PASS WITH ISSUES

> **状态更新（SEC-04 同步）**：下表为 **SEC-02 执行时**的原始判定。其中「P0 阻塞问题：无」已被 SEC-03 实测证伪 —— 存在 P0-1（HEAD 认证绕过），现已修复。修复后的当前状态见 §6.1。

| 维度 | 结论（SEC-02 执行时） |
|---|---|
| 令牌验证 | **PASS**（恒定时间、三类拒绝、无绕过） |
| Filter 覆盖 | **PASS**（唯一入口、路径实测无绕过、顺序最高） |
| 身份与授权 | **PASS**（令牌为凭证、Id 仅授权、无法伪造绕过） |
| 审计覆盖 | **PASS WITH ISSUES**（缺异常路径与 correlationId） |
| 配置与密钥 | **FAIL**（P1-1：三环境均未配置令牌） |
| 测试有效性 | **PASS WITH ISSUES**（2 项测试名实不符/空验证） |
| P0 阻塞问题 | **SEC-02 当时判「无」，SEC-03 证伪 → 存在 P0-1，已修复** |

**SEC-02 当时的核心判断**：

1. **安全实现本身是正确的。** 未发现任何认证绕过、匿名降级或未授权读取路径。原始报文读取入口唯一，Filter 覆盖完整，令牌与身份双条件校验严格。
2. **配置落地不完整。** 三个真实环境都没有令牌值，功能当前不可用。这是可用性缺陷，不是安全缺陷。
3. **审计有实质缺口。** 缺 correlationId 与异常路径审计，降低了取证能力 —— 与 VERIFY-09/10 强调的「证据链」目标存在张力。

> 上述第 1 点**部分错误**：认证绕过确实存在，只是位于非 GET 方法路径。SEC-02 的审查方法（只看 GET 与代码静态推断）未能发现，且当时把 HEAD 风险判为「仅信息泄露」而非「完整绕过」。

### 6.1 当前状态（SEC-04 同步，含 SEC-03 修复结果）

| 维度 | 当前结论 | 依据 |
|---|---|---|
| 令牌验证 | **PASS** | SEC-01 实现 + 单测 |
| Filter 覆盖（含所有 HTTP 方法） | **PASS** | SEC-03 修复，10/10 测试通过 |
| 身份与授权（含 HEAD） | **PASS** | SEC-03：未授权身份 HEAD → 405，不读取 |
| 审计覆盖 | **PASS WITH ISSUES**（P2-3、P2-4 未解决） | — |
| 配置与密钥 | **FAIL**（P1-1 未解决） | 三环境仍未配置令牌 |
| 测试有效性 | **PASS WITH ISSUES**（P2-6、P2-7 未解决） | — |
| **P0 阻塞问题** | **无未修复项**（P0-1 已由 SEC-03 修复） | — |

**建议**：修复 P1-1 后可提交 SEC-01；P2 项归入后续任务。
