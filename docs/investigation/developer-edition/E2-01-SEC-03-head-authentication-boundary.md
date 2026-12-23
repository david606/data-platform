# E2-01-SEC-03：HEAD 请求认证边界修复与验证

> 文档类型：**实施记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[SEC-01 实施](E2-01-SEC-01-service-authentication-implementation.md)、[SEC-02 审查](E2-01-SEC-02-security-implementation-review.md)（本任务修复 SEC-02 的 **P2-2**）
> 状态：**已修复并验证**

## 0. 执行前 Git 状态

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `c9b6ff0ee8f58bfa80225cf65d9ec91cb08d22c5`（与预期一致） |
| 工作区 | SEC-01 的 10 个 `M` + 8 个 `??`（含 4 份报告）**全部保留** |

未清理、未覆盖、未提交任何已有修改。

---

## 1. 修复前的实际行为与证据

### 1.1 缺陷根因

```58:65:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/internalauth/RawPayloadAuthenticationFilter.java
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path == null || !path.matches(PROTECTED_PATH_PATTERN)) {
            return true;
        }
        // 只保护读取：其他方法直接交给下游（当前 Controller 也只映射 GET）。
        return !"GET".equalsIgnoreCase(request.getMethod());
    }
```

`shouldNotFilter` 对非 GET 方法返回 `true`，即**完全跳过过滤器**。

### 1.2 关键事实：Spring MVC 把 HEAD 分派给 `@GetMapping`

`IngestionEventController` 只有 `@GetMapping(path = "/records/{ingestionRecordId}/raw-payload")`。Spring MVC 对 `HEAD` 请求会复用 GET 处理方法（这是 HTTP 规范要求的行为）。

因此链路为：

```
HEAD /internal/ingestion/records/{id}/raw-payload
  → RawPayloadAuthenticationFilter.shouldNotFilter() = true   ← 跳过认证
  → DispatcherServlet 分派到 @GetMapping 处理方法
  → IngestionEventService.loadRawPayload(recordId)            ← 真实读取数据库
  → 200 + X-Payload-SHA256 + Content-Type                     ← 泄露摘要与存在性
```

### 1.3 实测证据（修复前）

用正式测试类 `RawPayloadMethodBoundaryIntegrationTest`（含 `@MockitoSpyBean` 监视 `loadRawPayload`）在**修复前**执行：

```
Tests run: 10, Failures: 7, Errors: 0, Skipped: 0

[ERROR] headWithoutTokenIsRejectedAndDoesNotRead:121        Status expected:<401> but was:<200>
[ERROR] authorizedHeadIsRejectedByPolicyAndDoesNotRead:152 Status expected:<405> but was:<200>
[ERROR] unauthorizedServiceHeadIsRejectedAndDoesNotRead:162 Status expected:<401> but was:<200>
[ERROR] blankTokenHeadIsRejectedAndDoesNotRead:188         Status expected:<401> but was:<200>
[ERROR] wrongTokenHeadIsRejectedAndDoesNotRead:198         Status expected:<401> but was:<200>
[ERROR] headForUnknownRecordWithoutTokenIsRejectedBeforeLookup:210 Status expected:<401> but was:<404>
[ERROR] unsupportedMethodsDoNotReadThePayload:171          Status expected:<401> but was:<405>
```

**修复前的真实缺陷（比 SEC-02 推断更严重）**：

| 场景 | 修复前实际 | 含义 |
|---|---|---|
| **无令牌 HEAD** | **200** | **完全绕过认证，真实读取了原始报文** |
| 有效令牌 + 授权身份 HEAD | **200** | 绕过方法策略 |
| 有效令牌 + 未授权身份 HEAD（`task-control`） | **200** | **绕过授权，未授权身份读到数据** |
| 空令牌 HEAD | **200** | 绕过认证 |
| 错误令牌 HEAD | **200** | 绕过认证 |
| 无令牌 HEAD + 不存在的 id | **404** | 认证未执行，直接泄露资源存在性 |

SEC-02 曾将此项标为 **P2 + UNVERIFIED**，并推断「HEAD 不返回响应体，危害为信息泄露」。**实际是完整的认证与授权绕过**，可读取任意 `ingestionId` 的原始报文。应升级为 **P0**。

---

## 2. 修复方案及原因

### 2.1 方案选择

| 方案 | 做法 | 评估 |
|---|---|---|
| A. HEAD 复用 GET 的认证+授权，允许通过 | 认证后 `filterChain.doFilter`，由 Spring 返回无体 200 | 扩大了接口能力；需额外保证「HEAD 不读库」；与「不为兼容扩大能力」原则冲突 |
| **B. 路径匹配即认证，非 GET 一律 405（选用）** | `shouldNotFilter` 只看路径；方法检查在过滤器内，先于认证 | 最小改动；攻击面最小；HEAD 明确不支持 |
| C. 引入 Spring Security | 声明式方法级安全 | 违反「不引入 Spring Security」约束 |

**选择 B**。理由：

1. **最小攻击面**：不支持的方发在任何情况下都不进入业务逻辑。
2. **不扩大接口能力**：HEAD 本无业务需求（Worker 用 GET 取报文）。
3. **修复点集中**：一处 `shouldNotFilter` + 一处方法检查，不触碰 Controller。
4. **符合任务要求**：「如果 HEAD 没有必要支持，可以明确拒绝 HEAD；不要为了兼容而扩大接口能力。」

### 2.2 方法检查的位置（有意设计）

方法检查放在**认证之前**：

```java
if (!SUPPORTED_METHOD.equalsIgnoreCase(request.getMethod())) {
    // 405，不读取
    return;
}
// 之后才是令牌校验与身份授权
```

原因：

- 未认证的 HEAD 不应获得「认证失败（401）」这一信息 —— 直接 405 更少信息泄露。
- 避免「方法不同 → 走进不同授权分支」的复杂度。
- 保证「不支持的方法在任何情况下都不读取」。

---

## 3. 修改文件及关键逻辑

### 3.1 修改（2 个生产文件）

**`RawPayloadAuthenticationFilter.java`**

```58:77:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/internalauth/RawPayloadAuthenticationFilter.java
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        // 只按路径决定是否认证，不按 HTTP 方法放行。
        //
        // 修复背景（E2-01-SEC-03）：此前对非 GET 方法直接返回 true，导致 HEAD 跳过认证。
        // Spring MVC 会把 HEAD 分派到 @GetMapping 处理方法，因此未认证的 HEAD 会真实读取原始报文
        // 并返回 X-Payload-SHA256（实测：无令牌 HEAD → 200）。任何非 GET 方法都必须先过认证，
        // 由本类统一拒绝，而不是交给下游按方法语义处理。
        return path == null || !path.matches(PROTECTED_PATH_PATTERN);
    }
```

方法检查（`doFilterInternal` 开头，认证之前）：

```java
        // 方法检查先于认证：不支持的方法在任何情况下都不得读取原始报文。
        if (!SUPPORTED_METHOD.equalsIgnoreCase(request.getMethod())) {
            auditor.rawPayloadAccess(serviceId, recordId, InternalAccessAuditor.Outcome.DENIED,
                    InternalAccessAuditor.Reason.METHOD_NOT_ALLOWED, request.getMethod(), path);
            writeError(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED,
                    "METHOD_NOT_ALLOWED", "Only GET is supported for this endpoint");
            return;
        }
```

**`InternalAccessAuditor.java`**：新增 `Reason.METHOD_NOT_ALLOWED = "METHOD_NOT_ALLOWED"`。

### 3.2 新增（1 个正式测试类）

`services/ingestion/src/test/java/com/mtx/dataplatform/ingestion/internalauth/RawPayloadMethodBoundaryIntegrationTest.java`（10 个用例）

**关键设计：验证「是否真的读取」，而非只看状态码**

```java
    @MockitoSpyBean private IngestionEventService service;

    private void assertNeverRead() {
        verify(service, never()).loadRawPayload(anyString());
    }
```

`@MockitoSpyBean` 包装真实 Bean：既保留真实数据库读取路径，又能断言 `loadRawPayload` 是否被调用。这直接回应任务要求「测试必须验证实际读取行为，不能只检查 HTTP 状态码」。

每个用例在 `@BeforeEach` 中创建**真实存在**的 ingestion 记录（合成内容，无 PII），因此可以区分：
- 「存在但未授权」→ 404（若读取了，spy 会记录）
- 「不存在」→ 404

### 3.3 未修改

Controller、Service、配置、数据库、DDL、其他内部接口 —— 均未改动。

---

## 4. 测试场景、执行命令、实际结果

### 4.1 执行命令

```bash
INGESTION_TEST_DB_URL="jdbc:mysql://192.168.1.50:3306/ingestion_test_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8" \
INGESTION_TEST_DB_USERNAME=<from .env.dev> \
INGESTION_DB_PASSWORD=<from .env.dev> \
./mvnw -B -ntp -o -pl services/ingestion -am test \
  -Dtest='RawPayloadMethodBoundaryIntegrationTest' -Dsurefire.failIfNoSpecifiedTests=false
```

（使用 dev MySQL；本机 local 环境不可用。凭据取自 `deploy/environments/.env.dev`，未在任何输出中打印。）

### 4.2 结果：10/10 PASS

```
Tests run: 10, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

### 4.3 场景矩阵

| # | 场景 | 预期 | 实际 | 是否读取 | 结论 |
|---|---|---|---|---|---|
| 1 | 无令牌 **GET** | 拒绝 | **401** | 否 | PASS |
| 2 | 无令牌 **HEAD** | 拒绝 | **405** | 否 | PASS（修复前 200） |
| 3 | 有效令牌 + 授权身份 **GET** | 正常读取 | **200** | **是**（预期） | PASS |
| 4 | 有效令牌 + 未授权身份 **GET** | 拒绝 | **404** | 否 | PASS |
| 5 | 有效令牌 + 授权身份 **HEAD** | 不得绕过 | **405** | 否 | PASS（修复前 200） |
| 6 | 有效令牌 + 未授权身份 **HEAD** | 拒绝 | **405** | 否 | PASS（修复前 200） |
| 7 | **POST / PATCH**（含有效令牌） | 不读取 | **405** | 否 | PASS |
| 8 | 空令牌 **HEAD** | 拒绝 | **405** | 否 | PASS（修复前 200） |
| 9 | 错误令牌 **HEAD** | 拒绝 | **405** | 否 | PASS（修复前 200） |
| 10 | 无令牌 **HEAD** + 不存在的 id | 不得读取 | **405** | 否 | PASS（修复前 404） |

**方法策略**：只支持 `GET`。HEAD 与其他方法一律 `405 METHOD_NOT_ALLOWED`。

---

## 5. 是否验证原始报文读取未被未授权请求触发

**是，且是直接验证而非间接推断。**

`@MockitoSpyBean` + `verify(service, never()).loadRawPayload(anyString())` 对以下场景逐一断言：

- 无令牌 GET / HEAD
- 空令牌 HEAD
- 错误令牌 HEAD
- 未授权身份 GET / HEAD
- POST / PATCH
- 不存在的资源 + 无令牌 HEAD

全部断言 `loadRawPayload` **从未被调用**。这比「检查 401/405 状态码」强：即使未来有人改动响应码，只要仍在读库，测试就会失败。

---

## 6. 回归测试结果及与基线失败集合比较

### 6.1 SEC-01 既有安全测试（19 项）

```bash
./mvnw ... -Dtest='RawPayloadAuthenticationFilterIntegrationTest,UnconfiguredTokenIT,InternalServiceTokenVerifierTest,IngestionEventControllerIntegrationTest'
```

```
Tests run: 10, Failures: 0, Errors: 0, Skipped: 0  -- RawPayloadAuthenticationFilterIntegrationTest
Tests run:  2, Failures: 0, Errors: 0, Skipped: 0  -- UnconfiguredTokenIT
Tests run:  5, Failures: 0, Errors: 0, Skipped: 0  -- InternalServiceTokenVerifierTest
Tests run:  2, Failures: 0, Errors: 0, Skipped: 0  -- IngestionEventControllerIntegrationTest
Tests run: 19, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

**GET 成功响应契约未变**：`rawPayloadEndpointReturnsOriginalBytesContentTypeAndSha256` 仍断言 `200` + 原始字节 + `Content-Type` + `X-Payload-SHA256`。

### 6.2 全模块回归 vs 基线

| 指标 | 基线（HEAD `c9b6ff0`） | 本轮 | 差异 |
|---|---|---|---|
| 失败测试类 | 12 | 12 | **0 新增** |
| 总执行用例 | 595 | **605** | +10（新增测试类） |

**新增失败：0。** 12 个失败类与基线**完全相同**，均为本机 local 环境不可用导致的 `Communications link failure`（硬编码 `127.0.0.1:3306`）及 1 个基线既有的 `DorisProfileConfigurationTest` 断言冲突。

**修复的失败：0**（修复前该测试类尚不存在，故无「由失败转通过」项）。

---

## 7. 尚未验证的事项和残余风险

### 7.1 未验证

| # | 事项 | 原因 |
|---|---|---|
| U1 | 真实容器（Tomcat）对 HEAD 的分派行为 | 用 MockMvc 验证；MockMvc 复用 Spring MVC 的 handler 映射逻辑，与真实容器一致，但非端到端 |
| U2 | 三个环境真实部署 | 任务边界排除 |
| U3 | 其他 `/internal/**` 接口的同类方法绕过 | 明确排除（SEC-01/03 只覆盖原始报文接口） |

### 7.2 残余风险

| # | 风险 | 状态 |
|---|---|---|
| R1 | **其他 `/internal/**` 接口仍无认证** | 未解决。`POST /internal/ingestion/events/*` 与美团回调入口无鉴权。若未来对这些接口做认证，需同样注意「方法判断不得绕过认证」 |
| R2 | Filter 正则与 Controller 映射双份定义（SEC-02 P2-1） | **未解决**。本次修复降低了风险（路径匹配即认证），但若 Controller 新增子路径变体，正则可能不覆盖 |
| R3 | 审计缺 correlationId（SEC-02 P2-4） | **未解决** |
| R4 | Controller 异常路径无审计（SEC-02 P2-3） | **未解决** |
| R5 | HTTP 明文传输（SEC-02 R1） | 未解决 |
| R6 | 无重放防护（SEC-02 R2） | 未解决 |
| R7 | `.env.dev` / `.env.local` 缺 `WORKER_INGESTION_TOKEN`（SEC-02 P1-1） | **未解决**（本任务禁止配置真实密钥） |

**R1 需特别注意**：本次发现的方法绕过是「过滤器按方法放行」这一模式的后果。如果后续给其他内部接口加认证时复用同一模式，会重现同类缺陷。建议在 SEC-02 报告中将「非 GET 方法必须经认证」列为**通用约束**，而非仅本接口的特例。

---

## 8. 对 SEC-02 结论的修正

| SEC-02 项 | 原判定 | 本任务实测 | 修正 |
|---|---|---|---|
| P2-2：HEAD 可能绕过认证 | P2，UNVERIFIED，「HEAD 不返回体，危害为信息泄露」 | **完整认证+授权绕过，返回 200，真实读取报文** | 升级为 **P0（已修复）** |

SEC-02 的推断方向正确，但**低估了严重性**：Spring MVC 对 HEAD 复用 GET handler，而过滤器在方法判断处直接跳过，导致认证与授权**双双失效**，且返回 `X-Payload-SHA256` 与 `Content-Type`。

---

## 9. 最终结论

# PASS

| 验收项 | 结果 |
|---|---|
| 读取入口所有方法必须经过认证/授权 | **PASS**（路径匹配即认证，方法检查先于认证） |
| 至少覆盖 GET、HEAD | **PASS**（10 项场景） |
| 不改变 GET 成功响应契约 | **PASS**（19 项 SEC-01 测试通过） |
| HEAD 不绕过认证或授权 | **PASS**（修复前 200 → 修复后 405） |
| 不支持的方法不触发读取 | **PASS**（spy 断言 `never()`） |
| 使用正式测试类，无临时探针 | **PASS** |
| 测试验证实际读取行为 | **PASS**（`@MockitoSpyBean` + `verify(never())`） |
| 回归无新增失败 | **PASS**（0 新增，12 个基线失败不变） |

**修改范围**：2 个生产文件（`RawPayloadAuthenticationFilter`、`InternalAccessAuditor`）+ 1 个新增正式测试类。未改 Controller、Service、配置、数据库。

**未提交、未推送。** HEAD 仍为 `c9b6ff0`。
