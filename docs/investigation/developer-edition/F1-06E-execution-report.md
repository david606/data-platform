# F1-06E 执行报告：本地开发环境 API Key 认证绕过可行性检查

> **文档类型**：阶段执行记录（**派生材料**，非权威设计）。
> **最终结论**：**A 方案不可行（不存在现成开关）**；推荐 **B 方案**（新增严格限定 `local` Profile 的认证开关），预计改动 **2 个文件**、影响 **仅 Gateway 一个服务**。
> **本轮性质**：**只调查、只报告，未实施关闭**。未修改任何 Java / YAML / SQL / 脚本，未启停服务，未操作 Docker / 数据库 / Nacos / Kafka，未生成或读取任何明文密钥。
> **依据**：[F1-06 执行报告](F1-06-execution-report.md)、[F1-06A 执行报告](F1-06A-execution-report.md)、[F1-06B 执行报告](F1-06B-execution-report.md)、[F1-06C 执行报告](F1-06C-execution-report.md)。
> **关联权威文档**：`services/gateway/src/main/resources/application.yml`（路由与认证配置本体）、`services/identity/src/main/resources/application.yml`（API Key 配置本体）、[应用架构设计 V1.0](../../architecture/02-application-architecture.md) §4.3（认证契约）。本报告不重新定义任何契约。

---

## 0. 结论摘要

| 项 | 结果 | 证据等级 |
|---|---|---|
| 是否存在现成的认证启停开关 | **不存在** | **已由代码证实** |
| 是否支持按 Spring Profile 区分认证 | **不支持**（Gateway 无任何 `application-*.yml`） | **已由配置证实** |
| 关闭 Gateway 认证是否影响九个服务运行 | **不影响** | **已由代码 + 运行时证实** |
| 下游服务是否自行实现认证 | **否**（全仓库仅一个认证过滤器） | **已由代码证实** |
| 是否存在服务间 API Key 认证 | **不存在** | **已由代码证实** |
| `X-Caller-Id` 是否被下游消费 | **否**（仅 Gateway 写入，无人读取） | **已由代码证实** |
| 能否直接绕过 Gateway 访问业务端口 | **能**，已实测 | **已由运行时证实** |
| 推荐方案 | **B**：新增 `local` Profile 限定的认证开关 | — |
| 实施改动量 | **2 个文件**（1 新增 + 1 修改） | **根据实现推断** |
| 默认配置是否仍开启认证 | **是**（`matchIfMissing=true`） | **根据实现推断** |

**一句话结论**：Gateway 的 API Key 认证目前是**硬编码注册、无条件生效**的，没有任何开关；但它是**唯一**的认证实现，且下游九个服务完全不依赖它——因此可以安全地只在本地关闭，代价是需要新增一个开关（方案 B），而不是找到一个现成开关（方案 A）。

---

## 1. Git 分支、HEAD、工作区状态

### 1.1 执行前（实测）

| 项 | 值 |
|---|---|
| 分支 | `feature/data-service-doris-reader` ✅ 符合要求 |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` |
| 暂存区 | 空（`STAGED=0`） |
| 已修改未暂存（`M`） | **10** |
| 未跟踪（`??`，`-uall` 展开） | **27** |
| stash | 0 |

**与 F1-06C 报告结尾的一致性**：F1-06C 结束时 `M`=10、`??`=27（26 + 自身报告）。**完全一致，未触发「前置状态不一致」停止条件。**

### 1.2 执行后（实测）

| 项 | 执行前 | 执行后 | 变化 |
|---|---|---|---|
| 分支 | `feature/data-service-doris-reader` | 同 | **无** |
| HEAD | `67ba644c…` | `67ba644c…` | **无** |
| 暂存区 | 空 | 空 | **无** |
| `M` | 10 | **10** | **无** |
| `??` | 27 | **28** | **+1（本报告）** |

**Git 写操作：零。** 未执行 `add` / `commit` / `push` / `reset` / `stash` / `checkout` / `clean`。原有 10 个 `M` 与 27 个 `??` 完整保留。

### 1.3 九个服务运行状态（实测，非假设）

| 服务 | 端口 | PID | Health | 激活 Profile |
|---|---|---|---|---|
| Gateway | 8081 | 41831 | 200 | `local` |
| Identity | 8082 | 38523 | 200 | `local` |
| Platform Management | 8083 | 39697 | 200 | `local` |
| Ingestion | 8084 | 40014 | 200 | `local` |
| Pipeline | 8085 | 39209 | 200 | `local` |
| Scheduler | 8086 | 38924 | 200 | `local` |
| Task Control | 8087 | 40319 | 200 | `local` |
| Worker Runtime | 8088 | 40648 | 200 | `local` |
| Data Service | 8089 | 41014 | 200 | `local` |

九个 PID 与 F1-06B 完全一致，**无重启、无替换**。Gateway 与 Identity 的激活 Profile 已从日志确认（`The following 1 profile is active: "local"`）。

---

## 2. Gateway 认证的实际代码调用链

### 2.1 组件构成（全部代码，非配置推断）

Gateway 模块只有 **4 个** main 类，其中 3 个属于认证：

| 类 | 职责 |
|---|---|
| `GatewayAuthenticationConfiguration` | 注册过滤器（`FilterRegistrationBean`） |
| `CallerAuthenticationFilter` | 拦截 `/api/**`，校验凭证，改写身份头 |
| `CallerAuthenticationClient` | 调用 Identity 内部认证接口 |
| `GatewayErrorController` | 统一错误响应（**与认证无关**，是错误处理兜底） |

### 2.2 完整调用链（已由代码证实）

```
客户端请求
  │
  ▼
[Servlet Filter Chain]
  │  CorrelationIdFilter        order = 10            (platform-observability-starter)
  ▼
  │  CallerAuthenticationFilter order = HIGHEST_PRECEDENCE + 100
  │    ├─ shouldNotFilter() → path 不以 "/api/" 开头 → 直接放行（不认证）
  │    └─ 否则进入 doFilterInternal()
  ▼
  ├─ 读取 X-Api-Key
  │    └─ null 或 blank ──────────────────────▶ 401 UNAUTHORIZED "Authentication required"
  ▼
  ├─ authenticationClient.verify(apiKey)
  │    ├─ gateway.auth.gateway-token 为空 ─────▶ IdentityUnavailableException
  │    ├─ POST {identity-verify-url} + X-Gateway-Token
  │    ├─ Identity 返回 401 ───────────────────▶ InvalidCredentialException
  │    ├─ Identity 返回其他状态/超时/不可解析 ──▶ IdentityUnavailableException
  │    └─ Identity 返回 200 ──────────────────▶ AuthenticatedCaller(callerId, keyId, expiresAt)
  ▼
  ├─ IdentityUnavailableException ─────────────▶ 503 AUTHENTICATION_UNAVAILABLE（拒绝，不放行）
  ├─ InvalidCredentialException ───────────────▶ 401 UNAUTHORIZED
  ▼
  └─ filterChain.doFilter(new AuthenticatedRequest(request, caller), response)
       ├─ 剥离 X-Api-Key / X-Caller-Id / X-Gateway-Token
       ├─ 注入单一可信 X-Caller-Id = caller.callerId()
       ▼
     [Gateway 路由匹配 RouterFunction] → RewritePath → lb://<service> → 下游
```

**关键代码位置**：

```66:100:services/gateway/src/main/java/com/mtx/dataplatform/gateway/auth/CallerAuthenticationFilter.java
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        // 只有 /api/** 需要认证。注意用 "/api/" 前缀，避免 /api 本身被误判。
        return path == null || !path.startsWith(BUSINESS_API_PREFIX);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String apiKey = request.getHeader(CallerAuthentication.API_KEY_HEADER);
        if (apiKey == null || apiKey.isBlank()) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
            return;
        }

        final AuthenticatedCaller caller;
        try {
            caller = authenticationClient.verify(apiKey);
        } catch (CallerAuthenticationClient.IdentityUnavailableException exception) {
            // 认证服务故障必须拒绝，不能因为无法判断而默认放行。
            log.warn("Identity unavailable while authenticating request: method={}, path={}",
                    request.getMethod(), request.getRequestURI());
            writeError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "AUTHENTICATION_UNAVAILABLE", "Authentication service is temporarily unavailable");
            return;
        } catch (CallerAuthenticationClient.InvalidCredentialException exception) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
            return;
        }

        // 用包装请求替换身份相关头，确保下游只能看到 Gateway 认证过的值。
        filterChain.doFilter(new AuthenticatedRequest(request, caller), response);
    }
```

### 2.3 认证执行顺序与路由转发的关系

| 问题 | 答案 | 证据 |
|---|---|---|
| 认证是否在路由转发之前？ | **是** | Servlet Filter 在 `DispatcherServlet` 之前；Gateway WebMVC 的路由是 `RouterFunction`，在 DispatcherServlet 之后匹配 |
| 过滤器顺序值 | `Ordered.HIGHEST_PRECEDENCE + 100` | `GatewayAuthenticationConfiguration` 第 34 行 |
| 是否覆盖全部业务路由？ | **是**，URL 模式为 `/api/*` | 第 32 行 `registration.addUrlPatterns("/api/*")` |
| `/internal/**` 是否被拦截？ | **否** | `shouldNotFilter` 只放行 `/api/` 前缀；且 Gateway 未登记任何 `/internal/**` 路由，因此这些路径直接 404 |
| `/actuator/**` 是否被拦截？ | **否** | 同上，不以 `/api/` 开头 |

```25:36:services/gateway/src/main/java/com/mtx/dataplatform/gateway/auth/GatewayAuthenticationConfiguration.java
    @Bean
    public FilterRegistrationBean<CallerAuthenticationFilter> callerAuthenticationFilter(
            CallerAuthenticationClient authenticationClient
    ) {
        FilterRegistrationBean<CallerAuthenticationFilter> registration =
                new FilterRegistrationBean<>(new CallerAuthenticationFilter(
                        authenticationClient, new ObjectMapper()));
        registration.addUrlPatterns("/api/*");
        // 在 Gateway 路由转发之前执行；同时早于业务控制器。
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        registration.setName("callerAuthenticationFilter");
        return registration;
    }
```

### 2.4 是否存在已有的认证启停配置 —— **不存在**（已由代码证实）

| 检查 | 方法 | 结果 |
|---|---|---|
| 是否有 `@ConditionalOnProperty` | `grep -rn "ConditionalOn" services/gateway/src/main` | **NONE** |
| 是否有 `gateway.auth.enabled` 类配置项 | `grep -rn "gateway\.auth\." services/gateway/src/main` | **仅 3 项**：`identity-verify-url`、`gateway-token`、`request-timeout`。**无 enabled** |
| 是否曾存在该开关 | `git log --all -S'gateway.auth.enabled'` | **零提交**（历史上从未有过） |
| 是否有 Spring Security | `grep -rn "spring-boot-starter-security" --include=pom.xml` | **全仓库 NONE** |
| 认证过滤器是否可被配置移除 | `GatewayAuthenticationConfiguration` 是 `@Configuration` + `@Bean`，**无条件注册** | **不可** |

**唯一"近似开关"的机制是 `gateway.auth.gateway-token` 留空**：`CallerAuthenticationClient` 在 token 为空时直接抛 `IdentityUnavailableException`，导致所有 `/api/**` 返回 **503**。这不是"关闭认证"，而是"认证服务视为不可用"——**方向相反**（把 401 变成 503，仍然全部拒绝）。

```78:81:services/gateway/src/main/java/com/mtx/dataplatform/gateway/auth/CallerAuthenticationClient.java
    public AuthenticatedCaller verify(String apiKey) {
        if (gatewayToken.isBlank()) {
            // 未配置服务间令牌时不得发起调用，否则会得到一个必然失败的请求。
            throw new IdentityUnavailableException("gateway token is not configured");
```

### 2.5 是否支持按 Spring Profile 区分 —— **不支持**（已由配置证实）

| 检查 | 结果 |
|---|---|
| Gateway `src/main/resources/` 下的文件 | **仅 `application.yml`**（无 `application-local.yml`、无 `application-dev.yml`、无 `application-test.yml`、无 `application-prod.yml`） |
| Gateway `src/test/resources/` | **目录不存在** |
| 运行时激活 Profile | `local`（由 launcher 的 `SPRING_PROFILES_ACTIVE=local` 注入） |
| Profile 是否影响认证行为 | **否**——当前没有任何 `profile` 条件注解 |

> **注意**：`local` Profile 在 Gateway 上**目前完全无作用**，只是被设置但没有任何 `application-local.yml` 消费它。

### 2.6 认证失败时的 HTTP 状态码及处理逻辑（已由代码证实）

| 场景 | HTTP | `code` | 处理位置 |
|---|---|---|---|
| 无 `X-Api-Key` / 空白 | **401** | `UNAUTHORIZED` | `CallerAuthenticationFilter.writeError` |
| 凭证格式非法（非 `<keyId>.<secret>`） | **401** | `UNAUTHORIZED` | Identity 返回 401 → Gateway 映射 |
| 凭证不存在 / secret 不匹配 | **401** | `UNAUTHORIZED` | Identity 返回 401 → Gateway 映射 |
| 凭证被禁用或已过期 | **401** | `UNAUTHORIZED` | Identity 返回 401 → Gateway 映射 |
| Identity 不可达 / 超时 / 非预期状态 | **503** | `AUTHENTICATION_UNAVAILABLE` | `CallerAuthenticationClient` 抛异常 |
| `gateway.auth.gateway-token` 未配置 | **503** | `AUTHENTICATION_UNAVAILABLE` | 同上 |
| 路径未登记路由 | **404** | `ROUTE_NOT_FOUND` | `GatewayErrorController` |
| 下游不可用 | **5xx** | `UPSTREAM_UNAVAILABLE` | `GatewayErrorController` |

**401 与 503 严格区分**：401 是客户端问题，503 是服务故障。**两者都不放行**。

### 2.7 认证关闭后，路由、请求处理与错误处理是否保留 —— **保留**（已由代码证实）

| 能力 | 是否依赖认证过滤器 | 依据 |
|---|---|---|
| 路由匹配与转发 | **否** | 路由由 `spring.cloud.gateway.server.webmvc.routes` 声明式配置驱动，与 Servlet Filter 无关 |
| `RewritePath` 路径重写 | **否** | 属于 Gateway 路由 Filter，独立于认证 Filter |
| 请求体/查询参数透传 | **否** | 由 Gateway 路由层负责 |
| 错误处理（404 / 5xx） | **否** | `GatewayErrorController` 实现 `ErrorController`，不依赖认证过滤器 |
| Actuator 探针 | **否** | `/actuator/**` 不在认证 URL 模式内 |
| `X-Caller-Id` 注入 | **是** | 仅认证通过后由 `AuthenticatedRequest` 写入 |

**结论**：认证过滤器是路由链路上的**一个可移除环节**，移除后路由、转发、错误处理全部正常；唯一失去的能力是"向上下游传递可信 `callerId`"。

---

## 3. Identity API Key 的实际用途

### 3.1 加载配置与格式（已由代码证实）

| 项 | 值 |
|---|---|
| 配置前缀 | `identity`（`@ConfigurationProperties(prefix = "identity")`） |
| 配置键 | `identity.api-keys[]` |
| 单条字段 | `key-id`、`caller-id`、`secret-hash`、`enabled`、`expires-at` |
| 默认值 | **空数组**（`api-keys: []`）——**无任何内置凭证** |
| 索引方式 | `ApiKeyCredentialRepositoryInitializer` 在 `@PostConstruct` 调用 `rebuild()`，按 `keyId` 建索引；重复 `keyId` 启动即失败 |

```26:31:services/identity/src/main/resources/application.yml
  # 这里不提供任何默认凭证：未配置时所有业务请求都会被拒绝，
  # 避免出现「内置测试密钥」被误当成生产默认值。
  api-keys: []
```

### 3.2 SHA-256 哈希验证实现（已由代码证实）

```
明文 "<keyId>.<secret>"
  │
  ├─ parse()：按第一个 '.' 拆分为 keyId + secret
  │    要求：分隔符位置 > 0、不在末尾、secret 中不得再含 '.'
  │    不合法 → null → 按认证失败处理
  ▼
  ├─ repository.findByKeyId(keyId)  精确匹配，无模糊/回退
  │    不存在 → Optional.empty()（与 secret 错误不可区分，防探测 keyId）
  ▼
  ├─ credential.matches(secret)     对提交明文做 SHA-256 摘要后与 secretHash 比较
  │    不匹配 → empty
  ▼
  ├─ credential.isUsableAt(now)     enabled == true 且 (expiresAt == null 或 now < expiresAt)
  │    不满足 → empty
  ▼
  └─ AuthenticatedCaller(callerId, keyId, expiresAt)
```

```45:64:services/identity/src/main/java/com/mtx/dataplatform/identity/apikey/ApiKeyAuthenticationService.java
    public Optional<AuthenticatedCaller> authenticate(String keyId, String presentedSecret) {
        Optional<ApiKeyCredential> candidate = repository.findByKeyId(keyId);
        if (candidate.isEmpty()) {
            // 不区分「keyId 不存在」与「secret 错误」，避免探测有效 keyId。
            return Optional.empty();
        }
        ApiKeyCredential credential = candidate.get();
        if (!credential.matches(presentedSecret)) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (!credential.isUsableAt(now)) {
            // 凭证本身正确，但被禁用或已过期：仍然拒绝，且不返回 callerId。
            return Optional.empty();
        }
        return Optional.of(new AuthenticatedCaller(
                credential.callerId(),
                credential.keyId(),
                credential.expiresAt() == null ? null : credential.expiresAt().toString()
        ));
    }
```

**服务间令牌校验**（Gateway → Identity 的第二道门）：

```60:66:services/identity/src/main/java/com/mtx/dataplatform/identity/apikey/InternalAuthenticationController.java
        // 服务间令牌必须先校验：未配置或为空时一律拒绝，不能退化成匿名接口。
        if (gatewayToken.isBlank() || !constantTimeEquals(gatewayToken, presentedToken)) {
            log.warn("Rejected internal auth call with missing or invalid gateway token");
            return unauthorized();
        }
```

使用 `MessageDigest.isEqual` 做恒定时间比较，避免时序侧信道。

### 3.3 `local-dev-key` 与 `s3-test-key` 的实际用途和引用位置（已由代码证实）

**引用位置全仓库穷举**（`grep -rn "local-dev-key\|s3-test-key"`，排除 `docs/`）：

| 文件 | 出现位置 | 性质 |
|---|---|---|
| `deploy/compose/secrets/identity_api_keys.yaml` | 第 3 行 `local-dev-key`、第 8 行 `s3-test-key` | **唯一权威凭证载体**（仅存哈希） |
| `scripts/dev/secrets-gen.sh` | 第 376、383 行 | 生成逻辑：`LOCAL_KEY_ID="local-dev-key"` |
| `scripts/dev/secrets-gen.ps1` | 第 538 行 | 同上（PowerShell 版） |
| `scripts/dev/tests/dev-config.test.sh` | 第 173 行 | 测试断言：API Key 必须以 `local-dev-key.` 为前缀 |
| `deploy/compose/.env.example` | 第 43 行 | 注释：**不得**把 `s3-test-key` 这类测试夹具放进开发者运行时 |
| `docs/development/idea-local-startup-guide.md` | 第 249 行 | 说明明文不在仓库中、无法反推 |

**用途判定**：

| keyId | callerId | enabled | expires-at | 实际用途 |
|---|---|---|---|---|
| `local-dev-key` | `local-dev-caller` | `true` | `2027-12-31T00:00:00Z` | **本地开发凭证**。由 `secrets-gen.sh` 在开发者机器上生成，明文写入 `.env.local`（git-ignored），哈希写入 `secrets/` |
| `s3-test-key` | `s3-tester` | `true` | `2027-12-31T00:00:00Z` | **测试夹具**。`secrets-gen.sh` 第 376 行注释明确：*"Test fixtures (for example s3-test-key) belong to test resources and must not appear in a developer's runtime credential store."* |

> **本轮严格遵守约束**：仅读取了 `key-id` / `caller-id` / `enabled` / `expires-at` 四个字段，**未读取、未输出、未尝试恢复任何 `secret-hash` 值或明文**。上表不含任何哈希片段。

### 3.4 ⚠️ 一处配置契约缺口（新发现，已由代码证实）

`IDENTITY_API_KEYS_YAML` 这个环境变量**被声明和校验，但没有任何应用配置消费它**：

| 环节 | 状态 | 证据 |
|---|---|---|
| 列入 `.env.local` 白名单 | **是** | `scripts/dev/lib/dev-env.sh` 第 96 行 `DP_AUTH_VARS="IDENTITY_GATEWAY_TOKEN IDENTITY_API_KEYS_YAML"` |
| 被 `config-check.sh` 校验（含哈希比对） | **是** | `scripts/dev/config-check.sh` 第 213–240 行 |
| 被 `secrets-gen.sh` 生成并写入 `.env.local` | **是** | 第 634、669、681 行 |
| **被 `services/identity/application.yml` 引用** | **否** | 该文件只有 `api-keys: []`，**无任何 `${IDENTITY_API_KEYS_YAML}` 占位符** |

**结论**：`IDENTITY_API_KEYS_YAML` 目前是一个**仅用于本地脚本自检的变量**，不影响 Identity 运行时。Identity 实际加载凭证的路径是 `SPRING_CONFIG_ADDITIONAL_LOCATION` 指向 `identity_api_keys.yaml` 文件（F1-06 报告 §4.1 与 F1-06B §2.4 已实测确认该方式有效）。

> 这与 F1-04 报告 §3.3 D2 记录的陷阱一致（`IDENTITY_API_KEYS_YAML` 无效）。**本报告不修改该缺口**，仅记录事实。若后续要"用现成明文打通认证"，需要注意：即使把 `IDENTITY_API_KEYS_YAML` 填对并通过 `config-check`，Identity **也不会**因此加载到该凭证。

### 3.5 Identity 是否承担 Gateway 认证之外的其他必要职责 —— **否**（已由代码证实）

| 检查 | 结果 |
|---|---|
| Identity main 下的 `@RestController` | **仅 1 个**：`InternalAuthenticationController` |
| 该 Controller 的路径 | `/internal/auth/verify`（`CallerAuthentication.INTERNAL_VERIFY_PATH`） |
| 是否有其他 REST 端点 | **无**（`grep -rn "@RestController\|@Controller"` 仅命中上述 1 个） |
| 是否有数据库 / Kafka / 定时任务 | **无**（F1-06B §6 已实测：Identity 无 JDBC、无 Kafka） |
| 是否有 Nacos 注册之外的职责 | **无** |

**因此：关闭 Gateway 入口认证后，Identity 的全部功能不受影响。** 它仍然正常启动、注册 Nacos、通过健康检查，只是不再被 Gateway 调用。

### 3.6 关闭 Gateway 认证是否影响 Identity 的其他功能 —— **不影响**（已由代码证实 + 推断）

- Identity 唯一的业务能力就是"为 Gateway 校验 API Key"。
- 不关闭 Identity 本身，其 `/internal/auth/verify` 端点仍存在、仍要求 `X-Gateway-Token`、仍能正常校验——只是**不再有调用方**。
- 无状态、无数据库、无消息，**不存在"被跳过导致状态不一致"的风险**。

---

## 4. 九个服务的认证依赖情况

### 4.1 认证机制全仓库穷举（已由代码证实）

**搜索方法**：在 `services/` 全目录检索 `X-Api-Key`、`X-Gateway-Token`、`X-Caller-Id`、`FilterRegistrationBean`、`OncePerRequestFilter`、`HandlerInterceptor`、`WebMvcConfigurer`、`SecurityFilterChain`、`spring-boot-starter-security`。

**结果**：认证相关类**只存在于 Gateway 与 Identity 两个服务**。其余七个服务的 `OncePerRequestFilter` 命中项**仅有一个** `CorrelationIdFilter`（技术链路追踪，不承载身份）。

| # | 服务 | 是否有认证过滤器 | 是否有拦截器 | 是否有 Spring Security | 是否有服务间 Token | 判定 |
|---|---|---|---|---|---|---|
| 1 | **Gateway** | ✅ `CallerAuthenticationFilter` | 无 | 无 | ✅ `X-Gateway-Token`（→Identity） | **唯一认证实现** |
| 2 | **Identity** | 无（用 Controller 内校验） | 无 | 无 | ✅ 校验 `X-Gateway-Token` | **认证提供方** |
| 3 | Platform Management | **无** | 无 | 无 | 无 | **无认证** |
| 4 | Ingestion | **无** | 无 | 无 | 无 | **无认证** |
| 5 | Pipeline | **无** | 无 | 无 | 无 | **无认证** |
| 6 | Scheduler | **无**（main 下仅 `Application.java` 一个类） | 无 | 无 | 无 | **无认证** |
| 7 | Task Control | **无** | 无 | 无 | 无 | **无认证** |
| 8 | Worker Runtime | **无** | 无 | 无 | 无 | **无认证** |
| 9 | Data Service | **无** | 无 | 无 | 无 | **无认证** |

> **`spring-boot-starter-security` 在全部 `pom.xml` 中零命中**——本工程未引入 Spring Security，不存在 Basic Auth、表单登录或任何默认安全链。

### 4.2 哪些接口明确要求认证（已由代码 + 运行时证实）

| 接口范围 | 是否要求认证 | 依据 |
|---|---|---|
| `Gateway:/api/**` | **是**（API Key） | `CallerAuthenticationFilter` URL 模式 `/api/*` |
| `Gateway:/actuator/health*` | 否 | 探针必须开放 |
| `Gateway:/internal/**` | 否，但**无路由** → 404 | 路由白名单未登记 |
| `Identity:/internal/auth/verify` | **是**（服务间 Token，非 API Key） | `InternalAuthenticationController` |
| 其余七个服务的 `/internal/**` | **否** | 无任何过滤器 |

### 4.3 `X-Caller-Id` 是否被下游消费 —— **否**（已由代码证实，重要发现）

| 检查 | 结果 |
|---|---|
| 写入方 | Gateway `AuthenticatedRequest`（唯一） |
| **读取方** | **零** —— `grep -rn "CALLER_ID_HEADER\|X-Caller-Id" services/*/src/main` 仅命中 Gateway |
| 下游是否用它做鉴权/审计/限流 | **否** |
| 下游 Controller 是否声明该 Header 参数 | **否** |

**结论**：`X-Caller-Id` 目前是**装饰性**的——Gateway 精心构造并注入，但**没有任何下游服务读取它**。这意味着"关闭认证后下游丢失调用方身份"这一常见顾虑，在当前代码状态下**不成立**（因为本来就没人在用）。

> 这是本轮最重要的发现之一：它大幅降低了关闭认证的回归风险。

### 4.4 是否存在服务间 API Key 认证 —— **不存在**（已由代码证实）

穷举全部 main 代码中的 HTTP 客户端调用：

| 调用方 → 被调方 | 客户端 | 携带认证头 | 证据 |
|---|---|---|---|
| Gateway → Identity | JDK `HttpClient` | ✅ `X-Gateway-Token` | 唯一带认证的调用 |
| Task Control → Pipeline | Spring `RestClient` | **无** | `PipelineVersionClient` 只设 `baseUrl` 与超时 |
| Data Service → Platform Management | Spring `RestClient` | **无** | `PlatformManagementPublishedDatasetClient` 只设 URI |
| Data Service → Platform Management（契约） | Spring `RestClient` | **无** | `PlatformManagementDatasetReadContractClient` |
| Worker Runtime → Ingestion（原始载荷） | JDK `HttpClient` | **无** | `IngestionRawPayloadResolver` |
| Platform Management → ODS 发布 | JDK `HttpClient` | **无** | `JdkOdsPublicationApi` |

```19:27:services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/PipelineVersionClient.java
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        this.client = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
```

**结论**：服务间调用**全部无认证**。因此关闭 Gateway 入口认证**不会影响任何服务间调用**——因为它们本来就不经过 Gateway，也从不携带任何凭证。

### 4.5 关闭 Gateway 认证是否影响服务间调用 —— **不影响**（已由代码证实）

理由：

1. 服务间调用直接走 `http://<service>:<port>/internal/**` 或 Nacos `lb://`，**不经过 Gateway 的 `/api/**`**。
2. 服务间调用**不携带** `X-Api-Key`，因此认证过滤器对它们从来就不适用。
3. Gateway 的认证过滤器 URL 模式是 `/api/*`，即使服务间调用穿过 Gateway，也不会命中。

### 4.6 是否存在直接访问业务服务端口绕过 Gateway —— **存在，且已实测**（已由运行时证实）

#### 4.6.1 端口绑定：全部监听所有网卡

```
$ lsof -nP -iTCP:8081-8089 -sTCP:LISTEN
java 41831 *:8081     ← Gateway
java 38523 *:8082     ← Identity
java 39697 *:8083     ← Platform Management
java 40014 *:8084     ← Ingestion
java 39209 *:8085     ← Pipeline
java 38924 *:8086     ← Scheduler
java 40319 *:8087     ← Task Control
java 40648 *:8088     ← Worker Runtime
java 41014 *:8089     ← Data Service
```

`*:` 表示绑定 `0.0.0.0` / `::`（**所有网卡**），而非仅 `127.0.0.1`。

> **对比**：`deploy/compose/compose.yaml` 中九个服务均声明 `127.0.0.1:80xx:80xx`（仅回环）。**宿主机模式下没有这个限制**——这是 host 启动方式与 Compose 方式的实质性差异。

#### 4.6.2 实测绕过（只读，无写入）

| 探测 | 结果 | 含义 |
|---|---|---|
| `GET 127.0.0.1:8081/api/datasets/.../published-version`（无 key） | **401** | Gateway 认证生效 |
| `GET 127.0.0.1:8083/internal/datasets/.../published-version`（无任何凭证） | **200** + 完整 JSON 快照 | **完全绕过 Gateway，直接拿到业务数据** |
| `GET 127.0.0.1:8089/internal/datasets/.../read-resolution`（无凭证） | **200** | **同上** |
| `POST 127.0.0.1:8084/internal/ingestion/events/ORDER`（无凭证，空 body） | **400**（缺 `X-Source-Id` 等必需头） | 请求**进入了业务校验层**，未被认证拦截 |
| `POST 127.0.0.1:8082/internal/auth/verify`（无 `X-Gateway-Token`） | **401** | Identity 的服务间 Token 校验**有效** |

**实际返回的业务数据样例**（证明绕过有效）：

```json
{"datasetId":"dataset.poc.orders","datasetVersionId":"version-df2055113edbadde33370e27efb5e449",
 "datasetVersion":"intent-df2055113edbadde33370e27efb5e449","publicationId":"publication-...",
 "publicationType":"PUBLISH","pointerRevision":1,"manifestId":"67874b7f0e3f0de40d15...
```

#### 4.6.3 结论（必须如实陈述）

**Gateway 的 API Key 认证当前只保护"经由 Gateway 的 `/api/**`"这一条路径。** 下游 `/internal/**` 在所有网卡上**完全无认证**。

因此：

- **关闭 Gateway 认证不会"打开一个新的攻击面"**——这个面在 `0.0.0.0` 上**本来就是敞开的**。
- 但关闭后，**文档中唯一声明的业务入口**（`/api/**`）也失去保护。
- 这是一处**已存在的架构缺口**，不属于本任务范围，但必须在报告中标注，因为它直接影响"关闭认证的安全风险"评估。

---

## 5. 本地开发 Profile 与配置隔离能力

### 5.1 当前 Profile 与配置文件加载顺序（已由配置证实）

| 项 | 实测 |
|---|---|
| Spring Boot 配置加载顺序（标准） | `application.yml` → `application-{profile}.yml` → `SPRING_CONFIG_ADDITIONAL_LOCATION` → 环境变量 → 命令行 |
| Gateway 现有文件 | **仅 `application.yml`** |
| Gateway 生效的 Profile | `local`（由 launcher 注入） |
| `application-local.yml` 是否存在 | **不存在** → `local` Profile 对 Gateway **无任何效果** |

### 5.2 各服务 Profile 文件分布（已由配置证实）

| 服务 | `application-local.yml` | `application-dev.yml` | `application-prod.yml` | `application-test.yml` |
|---|---|---|---|---|
| Gateway | ❌ | ❌ | ❌ | ❌ |
| Identity | ❌ | ❌ | ❌ | ❌ |
| Platform Management | ✅ | ✅ | ✅ | ✅（main + test） |
| Ingestion | ❌ | ❌ | ❌ | ✅（test） |
| Pipeline | ❌ | ❌ | ❌ | ✅（test） |
| Scheduler | ❌ | ❌ | ❌ | ❌ |
| Task Control | ❌ | ❌ | ❌ | ✅（test） |
| Worker Runtime | ✅ | ✅ | ✅ | ✅（main + test） |
| Data Service | ✅ | ❌ | ❌ | ✅（test） |

**即：Profile 机制在工程中已被使用（三个服务有 `local`），但 Gateway 尚未接入。**

### 5.3 是否存在认证启停配置项 —— **不存在**（已由代码证实）

已覆盖全部可能命名：

| 搜索模式 | 结果 |
|---|---|
| `auth.enabled` / `authentication.enabled` / `auth-enabled` | **No matches** |
| `security.enabled` / `AUTH_ENABLED` | **No matches** |
| `skip-auth` / `disable-auth` / `auth.mode` / `anonymous` | **No matches** |

### 5.4 是否能确保关闭认证只对本地开发生效（方案 B 的隔离设计）

**关键约束：不能让默认配置、测试环境或生产环境被意外关闭。**

各环境的 Gateway Profile 现状（已由配置证实）：

| 环境 | Gateway 的 `SPRING_PROFILES_ACTIVE` | 来源 | 若开关放在 `application-local.yml` |
|---|---|---|---|
| **宿主机本地开发** | `local` | launcher 注入 / `scripts/dev/env.sh` 从 `.env.local` 导出（模板第 44 行 `SPRING_PROFILES_ACTIVE=local`） | ✅ **认证关闭**（符合预期） |
| **CI（`docker compose up`）** | **未设置** | `.github/workflows/ci.yml` 只给 `data-service` 设了 `DATA_SERVICE_SPRING_PROFILES_ACTIVE: local`（第 43 行），**Gateway 无 Profile** | ✅ **认证开启**（`application-local.yml` 不激活） |
| **Compose 本地应用容器** | **未设置** | `deploy/compose/compose.yaml` 中 Gateway 块（第 55–71 行）无 `SPRING_PROFILES_ACTIVE`；全文件仅第 267 行给 `data-service` 设置 | ✅ **认证开启** |
| **生产 / 测试** | 不适用（当前未定义） | `deploy/environments/.env.prod.example` 有 `SPRING_PROFILES_ACTIVE=prod` | ✅ **认证开启**（无 `application-prod.yml`） |

**结论**：把开关放在 `application-local.yml` + `matchIfMissing=true`，可以做到"**只有显式激活 `local` 的 Gateway 才关闭认证**"，且 CI 与 Compose 均不受影响（已逐一核对 Profile 来源）。

**剩余风险（必须标注为推断，未验证）**：

| 风险 | 说明 |
|---|---|
| `local` Profile 语义偏宽 | 本工程将 `local` 定义为"开发机 + Docker 基础设施 + 局域网 Doris"（见 `services/platform-management/src/main/resources/application-local.yml` 首行注释）。若有人在**共享局域网机器**上以 `local` 启动 Gateway，认证会被关闭 |
| 宿主机绑定 `0.0.0.0` | 关闭认证 + 监听所有网卡 = 同网段任何人可写业务数据（见 §4.6） |
| 环境变量优先级 | `SPRING_PROFILES_ACTIVE` 由 `.env.local` 全局导出给九个服务；只要 Gateway 也读该变量，就必然激活 `local`。这是"本地开发"与"局域网共享"无法靠 Profile 区分所导致 |

---

## 6. A / B / C 三种方案比较

### 方案 A：使用现有本地认证关闭配置

**前提**：存在现成的认证关闭配置项。

**核查结果**：**不存在**（见 §2.4、§5.3）。

| 检查 | 结果 |
|---|---|
| `gateway.auth.enabled` 类配置 | 无 |
| `@ConditionalOnProperty` | 无 |
| `git log -S'gateway.auth.enabled'` | 零提交（历史从未有过） |
| Profile 条件 | 无 |

**判定：A 不可行。** 不存在"改一个配置值就能关闭"的路径。

> 唯一近似的 `gateway.auth.gateway-token` 留空会把所有 `/api/**` 变成 **503**，**不是关闭认证**，方向相反。

### 方案 B：新增严格限定于本地开发 Profile 的认证开关

**实现方式（最小改动）**：

1. 新增 `services/gateway/src/main/resources/application-local.yml`：
   ```yaml
   gateway:
     auth:
       enabled: false
   ```
2. 在 `GatewayAuthenticationConfiguration` 的 `@Bean` 方法上增加一个条件注解：
   ```java
   @ConditionalOnProperty(prefix = "gateway.auth", name = "enabled",
                          havingValue = "true", matchIfMissing = true)
   ```

**为什么这样最小**：

| 设计选择 | 理由 |
|---|---|
| 用 `@ConditionalOnProperty` 而非改 `shouldNotFilter` | 不注册 Bean = 认证代码完全不执行，语义最干净，不需要在 Filter 内部引入分支 |
| `matchIfMissing = true` | **默认开启**。未显式配置 `enabled` 时行为与现在**完全一致**，默认配置、CI、Compose、生产全部不受影响 |
| 开关值放在 `application-local.yml` | 只有激活 `local` Profile 才生效；不改 `application.yml`，避免影响默认配置 |
| 不改 `CallerAuthenticationFilter` | 保留其原有语义，认证开启时行为零变化，回归面最小 |
| 不引入新抽象 | 不新增 Secret Provider、认证框架、策略接口 |

**成本与影响**：

| 维度 | 评估 |
|---|---|
| 改动文件 | **2 个**（1 新增 YAML + 1 修改注解） |
| 改动行数 | 约 **5 行**（含 import） |
| 影响服务 | **仅 Gateway**（其余八个服务零改动） |
| 影响路由/转发/错误处理 | **无**（见 §2.7） |
| 影响服务间调用 | **无**（见 §4.5） |
| 默认配置 | **不变**（`matchIfMissing=true`） |
| 回归验证成本 | **低**：Gateway 现有 2 个集成测试类在无 `local` Profile 下运行，断言 401 的行为不受影响 |

**风险**：

| 风险 | 等级 | 缓解 |
|---|---|---|
| `local` Profile 在共享机器上激活 → 认证被关 | 中 | 启动时打印显式 WARN 日志；文档标注"`local` 仅用于单机开发" |
| 新增 YAML 被误认为"生产可关" | 低 | 文件内注释明确"仅 local，勿复制到其他 Profile" |
| 关闭后下游拿不到 `X-Caller-Id` | **极低** | 当前**无人消费**该头（§4.3） |

### 方案 C：保持认证开启，继续使用 API Key

**前提**：能取得 `local-dev-key` 的明文 secret。

**核查结果**：**明文不可取得**（F1-06C 已系统排查并判定 `BLOCKED — EXISTING_API_KEY_SECRET_UNAVAILABLE`）。

| 来源 | 结果 |
|---|---|
| `secrets/identity_api_keys.yaml` | 只有 SHA-256 哈希（本轮再次确认，未读取哈希值） |
| 仓库根 `.env.local` | **不存在** |
| `deploy/environments/.env.local` | 存在，但**仅含 Doris 与 Profile**，无 API Key 变量 |
| Shell 环境 / 启动文件 / Keychain / Git 历史 / 备份 | 均无明文（F1-06C 已逐项排查） |
| 明文可恢复性 | **不可逆**（256 位 CSPRNG + SHA-256 单轮摘要） |

**走通 C 的两条路径均超出本轮授权**：

| 路径 | 操作 | 违反的约束 |
|---|---|---|
| C1 | 授权 `secrets-gen.sh` 重新签发（会改写 `secrets/`） | "不生成、轮换、删除 API Key"、"不修改 Identity 的密钥配置" |
| C2 | 由持有人经 Keychain 注入明文 | 不违反代码约束，但 F1-06C 已尝试，`dp-identity-api-key` 条目截至定稿仍 **ABSENT** |

### 6.1 三方案对比表

| 维度 | A（现成开关） | **B（新增 local 开关）** | C（保持开启） |
|---|---|---|---|
| 可行性 | ❌ **不存在** | ✅ **可行** | ⚠️ 受阻（明文不可得） |
| 改动文件数 | 0（若存在） | **2** | **0** |
| 改动代码行数 | 0 | **~5** | 0 |
| 影响服务数 | — | **1**（Gateway） | 0 |
| 是否触碰密钥 | 否 | **否** | 否 |
| 是否触碰 `secrets/` | 否 | **否** | 否 |
| 默认配置安全性 | — | **保持开启**（`matchIfMissing=true`） | 保持开启 |
| 能否立即解除业务链路阻塞 | — | ✅ **能** | ❌ **不能**（需先解决明文） |
| 回归验证成本 | — | **低**（Gateway 2 个测试类） | 无（但阻塞持续） |
| 安全边界 | — | 仅 `local` Profile；需配合 WARN 日志 | 最严格 |
| 是否引入新框架/抽象 | — | **否** | 否 |

---

## 7. 推荐方案及推荐理由

### **推荐：方案 B**

**理由（按权重排序）**：

1. **A 客观不存在，C 客观受阻。** A 已由代码与 Git 历史双重证实不存在；C 的明文不可取得（F1-06C 已判定 BLOCKED）。B 是**唯一可行**且**改动最小**的路径。

2. **风险面极小，且有代码级证据支撑。** 关闭认证只影响 Gateway 一个环节：
   - 下游七个服务**完全无认证**，不依赖 Gateway 的认证结果（§4.1）
   - `X-Caller-Id` **无人消费**（§4.3）——这是最关键的一点，消除了"下游丢失身份"的顾虑
   - 服务间调用**不经 Gateway、不带凭证**（§4.5）
   - 路由、转发、错误处理**不依赖**认证过滤器（§2.7）

3. **默认安全性有保障。** `matchIfMissing=true` 使"未配置 = 开启"，默认配置、CI、Compose、生产行为**零变化**。只有显式激活 `local` 才关闭。

4. **不改密钥、不改 `secrets/`、不引入新抽象。** 完全符合本轮的架构克制要求。

5. **可逆。** 删除 `application-local.yml` 或改 `enabled: true` 即恢复，无需回滚代码逻辑。

**推荐的附加项（同一轮实施，成本极低）**：

- 在 `GatewayAuthenticationConfiguration` 或启动类中，当认证被关闭时打印一条 **WARN** 日志（例如 `Gateway API key authentication is DISABLED (profile=local, gateway.auth.enabled=false)`），避免"以为开着其实关了"。
- 在 `application-local.yml` 内写明注释：仅用于单机本地开发，不得复制到 `dev`/`test`/`prod`。

**不推荐的做法（明确排除）**：

| 做法 | 排除理由 |
|---|---|
| 修改 `CallerAuthenticationFilter.shouldNotFilter` 加入 profile 判断 | 把环境判断塞进安全组件，语义混乱，且 Filter 仍被注册 |
| 通过 `gateway.auth.gateway-token` 留空"关闭" | 实际返回 503，**不是关闭** |
| 移除 `GatewayAuthenticationConfiguration` 整个 `@Configuration` | 影响面过大，且无法按 Profile 区分 |
| 在 `application.yml` 里直接写 `enabled: false` | 会关闭**所有**环境的认证，严重违规 |
| 引入 Spring Security 或新的认证框架 | 违反"不引入新认证框架"约束 |

---

## 8. 关闭认证可能影响的功能和安全风险

### 8.1 功能影响（逐项，已由代码证实）

| 功能 | 关闭认证后 | 依据 |
|---|---|---|
| Gateway 路由匹配与转发 | ✅ **正常** | 路由为声明式配置，与 Filter 无关 |
| `RewritePath` 路径重写 | ✅ **正常** | Gateway 路由 Filter，独立于认证 |
| 请求体 / 查询参数透传 | ✅ **正常** | Gateway 路由层负责 |
| 404 / 5xx 错误响应 | ✅ **正常** | `GatewayErrorController` 独立 |
| Actuator 探针 | ✅ **正常** | 不在认证 URL 模式内 |
| Nacos 服务发现与 `lb://` | ✅ **正常** | 与认证无关 |
| Ingestion 写入链路 | ✅ **正常**（且更易验证） | 下游无认证 |
| Kafka 事件流 | ✅ **正常** | 与 HTTP 认证无关 |
| Task Control / Worker Runtime 执行 | ✅ **正常** | 服务间调用无认证 |
| Data Service 查询 | ✅ **正常** | 下游无认证 |
| `X-Caller-Id` 注入 | ⚠️ **丢失** | 仅认证通过后写入；但**无消费者**，实际影响为零 |
| Identity 的 `/internal/auth/verify` | ✅ **仍可用** | 不关闭 Identity，端点与 Token 校验均保留 |
| Identity 的 Nacos 注册与健康检查 | ✅ **正常** | 与 Gateway 无关 |
| 九个服务的启动与运行 | ✅ **不受影响** | 无任何服务依赖 Gateway 的认证结果 |

**结论：功能影响为零**（`X-Caller-Id` 的"丢失"在无消费者的情况下不构成影响）。

### 8.2 安全风险（必须如实标注）

| # | 风险 | 严重度 | 说明 | 证据等级 |
|---|---|---|---|---|
| R1 | 本地 `/api/**` 无凭证即可调用 | **中** | 关闭后，本机任何进程可写 Ingestion 事件、执行查询 | **已由代码证实** |
| R2 | **宿主机绑定 `0.0.0.0`，同网段可访问** | **高** | 九个服务全部监听 `*:80xx`（§4.6.1）。关闭认证 + 监听所有网卡 = 同网段任何人可调用 `/api/**` | **已由运行时证实** |
| R3 | **`/internal/**` 本来就无认证且对外开放** | **高（已存在，非本次引入）** | 实测 `8083/internal/**`、`8089/internal/**` 无凭证返回 200（§4.6.2）。这是**当前已存在的缺口**，与是否关闭 Gateway 认证无关 | **已由运行时证实** |
| R4 | `X-Caller-Id` 语义失效 | **低** | 关闭后下游收不到可信 callerId。当前无人消费，但若未来引入审计/限流会受影响 | **已由代码证实** |
| R5 | 若误将 `enabled: false` 写入 `application.yml` 或 `dev`/`prod` Profile | **高** | 会导致非本地环境也关闭认证。缓解：开关只放 `application-local.yml` + `matchIfMissing=true` | **根据实现推断** |
| R6 | 忘记恢复认证就切到共享环境 | **中** | 缓解：启动 WARN 日志 + 文档标注 | **根据实现推断** |

### 8.3 关于 R3 的重要澄清

必须明确区分两件事：

- **本次方案 B 引入的新风险**：仅 R1、R2（本地 `/api/**` 失去凭证保护）。
- **已存在的架构缺口**：R3（`/internal/**` 在所有网卡无认证）。**这与本方案无关**，即使认证保持开启，R3 依然存在。

> **诚实结论**：在当前代码状态下，"Gateway 认证"实际保护的是**文档声明的入口**，而非**实际的数据通路**。关闭它会让"名义边界"与"实际边界"一致地敞开，但不会制造一个新的、此前不存在的攻击面。**这不构成"可以放心关闭"的理由**，而是说明"认证边界本身需要单独治理"（超出本任务范围）。

### 8.4 建议的最小配套措施（同轮可选，非必须）

| 措施 | 成本 | 价值 |
|---|---|---|
| 启动时打印认证状态 WARN 日志 | 极低 | 防止"以为开着" |
| 本地开发时将 Gateway 绑定 `127.0.0.1`（如 `SERVER_ADDRESS=127.0.0.1`） | 低 | 缓解 R2 |
| 在报告中标注 R3 为独立待办 | 零 | 避免缺口被遗忘 |

---

## 9. 后续实施需要修改的文件及预计影响范围

### 9.1 方案 B 的最小改动清单

| # | 文件 | 操作 | 预计改动 | 影响 |
|---|---|---|---|---|
| 1 | `services/gateway/src/main/resources/application-local.yml` | **新增** | ~4 行（含注释） | 仅在 `local` Profile 下被加载 |
| 2 | `services/gateway/src/main/java/com/mtx/dataplatform/gateway/auth/GatewayAuthenticationConfiguration.java` | **修改** | +1 import，+1 注解（可选 +1 WARN 日志） | 认证 Bean 变为条件注册；`matchIfMissing=true` 保证默认行为不变 |

**预计总改动：约 5–8 行，涉及 2 个文件，1 个服务。**

### 9.2 明确**不需要**改动的文件

| 类别 | 文件 | 理由 |
|---|---|---|
| Gateway 认证逻辑 | `CallerAuthenticationFilter.java` | 保持原语义，认证开启时行为零变化 |
| Gateway 认证客户端 | `CallerAuthenticationClient.java` | 不参与开关判断 |
| Gateway 路由配置 | `application.yml` | 不改默认配置，避免影响其他环境 |
| Gateway 错误处理 | `GatewayErrorController.java` | 与认证无关 |
| Identity 全部代码与配置 | `services/identity/**` | 不关闭 Identity，其端点保留 |
| Identity 密钥 | `deploy/compose/secrets/identity_api_keys.yaml` | **禁止修改** |
| 其余七个服务 | 全部 | 无认证，无依赖 |
| 脚本 | `scripts/dev/**` | 无需新增变量 |
| Compose | `deploy/compose/**` | Gateway 未设 Profile，天然不受影响 |
| CI | `.github/workflows/ci.yml` | Gateway 无 `local` Profile，401 断言不受影响 |
| 权威文档 | `docs/architecture/02-application-architecture.md` §4.3 | 需**评估**是否补充"local 可关闭"说明（见 §9.3） |

### 9.3 文档同步建议（下一轮，非本轮）

`docs/architecture/02-application-architecture.md` §4.3 当前声明"所有 `/api/**` 路由默认要求 API Key"。若实施 B，该声明在 `local` Profile 下不再成立，**建议补充一行限定**：

> "`local` Profile 下可通过 `gateway.auth.enabled=false` 关闭入口认证，用于本地开发；默认与其他 Profile 保持开启。"

按 `docs/README.md` 的准入规则，这属于**更新现有权威文档**，不新建文档。

### 9.4 回归验证范围（下一轮）

| 验证项 | 方法 | 预期 |
|---|---|---|
| 默认（无 Profile）认证仍开启 | `./mvnw -pl services/gateway test` | `GatewayAuthenticationIntegrationTest` 全绿（401 断言不变） |
| `local` Profile 下认证关闭 | 以 `SPRING_PROFILES_ACTIVE=local` 启动 Gateway，无 key 请求 `/api/**` | 200（而非 401） |
| 关闭后路由仍正常 | `GET /api/datasets/dataset.poc.orders/published-version` | 200 + 快照 |
| 关闭后错误处理仍正常 | `GET /api/unknown-path` | 404 `ROUTE_NOT_FOUND` |
| 关闭后 `/internal/**` 仍不经 Gateway | `GET /api/../internal/...` 或直接 `GET /internal/...` | 404 |
| Actuator 探针不受影响 | `GET /actuator/health` | 200 |
| CI 不受影响 | 无需本地验证（CI 无 `local` Profile） | — |

---

## 10. 未执行的测试与无法确认的事项

### 10.1 本轮 NOT RUN 清单

| 项 | 状态 | 原因 |
|---|---|---|
| 修改任何 Java / YAML / Properties / SQL / 脚本 | **NOT RUN** | 任务禁止（本轮只调查） |
| 实施认证关闭 | **NOT RUN** | 任务明确"不实施关闭" |
| 启动 / 停止 / 重启任何服务 | **NOT RUN** | 任务禁止 |
| Docker / 数据库 / Nacos / Kafka 操作 | **NOT RUN** | 任务禁止 |
| 生成 / 轮换 / 删除 API Key | **NOT RUN** | 任务禁止 |
| 修改 Identity 密钥配置 | **NOT RUN** | 任务禁止 |
| 运行 Maven 测试（`./mvnw test`） | **NOT RUN** | 会编译并可能触发测试资源；本轮只做静态核验 |
| `git add` / `commit` / `push` / reset / checkout / clean | **NOT RUN** | 任务禁止 |
| 读取或恢复任何 API Key 明文 | **NOT RUN** | 任务禁止，且技术上不可行 |
| 认证后的端到端业务链路验证 | **NOT RUN** | 依赖认证关闭（本轮不实施） |

### 10.2 本轮实际执行的只读探测（含副作用声明）

| 探测 | 方法 | 副作用 |
|---|---|---|
| `GET 8081/api/.../published-version` | curl | 无。返回 401，未进入业务逻辑 |
| `GET 8083/internal/.../published-version` | curl | **无写入**。该端点使用 `readTransaction.setReadOnly(true)`（F1-06C §4.2 已代码级确认） |
| `GET 8089/internal/.../read-resolution` | curl | **无写入**。只读解析端点 |
| `POST 8084/internal/ingestion/events/ORDER`（空 body） | curl | **无写入**。返回 400，日志证实 `MissingRequestHeaderException: Required request header 'X-Source-Id'`——**Controller 方法从未进入**，未触达 Service |
| `POST 8082/internal/auth/verify`（无 Token） | curl | 无。返回 401，日志 `Rejected internal auth call with missing or invalid gateway token` |

**日志证据**：

```
/tmp/f106b-ingestion.log:
2026-12-20T21:09:13.903 WARN ... Resolved [MissingRequestHeaderException: Required request header 'X-Source-Id' ...]

/tmp/f106b-identity.log:
2026-12-20T21:09:06.909 WARN ... Rejected internal auth call with missing or invalid gateway token
```

**两次日志均无 ERROR，无数据库写入，无 Kafka 事件产生。**

### 10.3 无法确认的事项（明确标注）

| # | 事项 | 为何无法确认 | 需何种条件 |
|---|---|---|---|
| U1 | 方案 B 实施后 Gateway 集成测试是否全部通过 | 本轮禁止修改代码、禁止运行测试 | 下一轮实施后运行 `./mvnw -pl services/gateway test` |
| U2 | `@ConditionalOnProperty` 移除 Bean 后，`CallerAuthenticationClient` 是否仍被构造 | 静态分析显示它是 `@Component`，会继续构造（无害，构造期不发起网络）；**未运行时验证** | 下一轮启动验证 |
| U3 | 关闭认证后 Ingestion 写入链路的端到端行为 | 本轮不实施关闭 | 下一轮实施后验证 |
| U4 | 生产环境是否会使用 `local` Profile | 生产部署未定义，`deploy/environments/.env.prod.example` 用 `prod` | 需部署方案确认 |
| U5 | 关闭认证对业务 POC 全链路（含 Kafka → Worker → Doris）的实际影响 | 本轮只核验认证依赖，未执行链路 | 下一轮 E2E |
| U6 | 宿主机绑定 `0.0.0.0` 是否为有意设计 | 无文档说明；Compose 用 `127.0.0.1`，宿主机用 `*` | 需架构决策确认 |
| U7 | `/internal/**` 无认证是否为已知且接受的设计 | 代码注释（`IngestionEventController` 类注释）称"Provider-facing authentication and Gateway exposure are separate security boundaries"，暗示是有意分层，但无权威文档确认 | 需架构确认 |

### 10.4 一项重要的方法论提醒

F1-06C 的阻塞（`EXISTING_API_KEY_SECRET_UNAVAILABLE`）**在本轮依然存在**。方案 B 是**绕开该阻塞**（不需要明文），而非**解决该阻塞**。

> 若后续需要真正验证"认证开启时的完整链路"，仍需解决明文问题（重新签发或 Keychain 注入）。方案 B 只是让**业务链路验证**这一目标不再被认证阻塞。

---

## 11. 最终结论（对应验收问题）

### 问题 1：是否可以安全地只关闭本地 Gateway API Key 认证？

**可以，但需限定条件。**

- **功能上安全**：下游七个服务无认证、不依赖 Gateway 认证结果；`X-Caller-Id` 无消费者；服务间调用不经 Gateway。**功能影响为零**（已由代码 + 运行时证实）。
- **安全上有前提**：宿主机九个服务均绑定 `0.0.0.0`，关闭认证后同网段可调用 `/api/**`。**必须限定在单机开发场景**，并建议配合 WARN 日志。
- **必须澄清**：`/internal/**` 当前在所有网卡**已无认证**（实测 200），这是既有缺口，与本次关闭无关。

### 问题 2：是否有现成开关？

**没有。**（已由代码 + Git 历史双重证实）

- 无 `gateway.auth.enabled` 类配置
- 无 `@ConditionalOnProperty`
- 无 Spring Security
- 历史提交中从未存在（`git log -S` 零结果）
- 唯一近似的 `gateway.auth.gateway-token` 留空会导致 **503**（拒绝），**不是关闭**

### 问题 3：如果没有，最小需要修改哪些文件？

**2 个文件，约 5–8 行**：

| # | 文件 | 操作 |
|---|---|---|
| 1 | `services/gateway/src/main/resources/application-local.yml` | 新增，写入 `gateway.auth.enabled: false` |
| 2 | `services/gateway/src/main/java/com/mtx/dataplatform/gateway/auth/GatewayAuthenticationConfiguration.java` | 给 `callerAuthenticationFilter` Bean 加 `@ConditionalOnProperty(prefix="gateway.auth", name="enabled", havingValue="true", matchIfMissing=true)` |

**不改**：`CallerAuthenticationFilter`、`CallerAuthenticationClient`、`application.yml`、Identity 全部、其余七个服务、`secrets/`、Compose、CI、脚本。

### 问题 4：是否会影响九个服务的正常运行？

**不影响。**（已由代码 + 运行时证实）

| 服务 | 影响 | 依据 |
|---|---|---|
| Gateway | 认证关闭，路由/转发/错误处理正常 | §2.7 |
| Identity | 完全不受影响（端点保留，只是无调用方） | §3.5 |
| Platform Management | 无影响（本就无认证） | §4.1 |
| Ingestion | 无影响（本就无认证） | §4.1 |
| Pipeline | 无影响（本就无认证） | §4.1 |
| Scheduler | 无影响（本就无认证） | §4.1 |
| Task Control | 无影响（本就无认证，服务间调用不带凭证） | §4.1、§4.5 |
| Worker Runtime | 无影响（本就无认证） | §4.1 |
| Data Service | 无影响（本就无认证） | §4.1 |

### 问题 5：如何确保默认配置仍然开启认证？

**三重保障**：

1. **`matchIfMissing = true`**：未显式配置 `gateway.auth.enabled` 时，Bean 照常注册，认证照常生效。默认行为与当前**完全一致**。
2. **开关只写入 `application-local.yml`**：不修改 `application.yml`。只有激活 `local` Profile 才加载该文件。
3. **已逐一核对各环境 Profile 来源**（§5.4）：
   - 宿主机本地开发 → `local`（关闭，符合预期）
   - **CI → 未设置**（开启）✅
   - **Compose 应用容器 → 未设置**（开启）✅
   - 生产/测试 → `prod`/`test`（开启）✅

**可选加固**：启动时打印认证状态 WARN 日志，便于事后确认。

### 问题 6：下一轮最小实施与验收步骤

**实施（2 个文件）**：

1. 新增 `services/gateway/src/main/resources/application-local.yml`：
   ```yaml
   # 仅用于单机本地开发。禁止复制到 dev / test / prod。
   # 关闭后 Gateway 不再校验 X-Api-Key；下游服务本身无认证，行为不变。
   gateway:
     auth:
       enabled: false
   ```
2. 修改 `GatewayAuthenticationConfiguration`，为 Bean 增加 `@ConditionalOnProperty(prefix="gateway.auth", name="enabled", havingValue="true", matchIfMissing=true)`，并在关闭时打印 WARN。

**验收（按顺序，逐项取证）**：

| # | 步骤 | 预期结果 |
|---|---|---|
| 1 | `./mvnw -pl services/gateway test` | **全绿**。`GatewayAuthenticationIntegrationTest` 的 401/503 断言不变（测试无 `local` Profile） |
| 2 | 重启 Gateway（`SPRING_PROFILES_ACTIVE=local`） | 日志出现认证关闭 WARN；`/actuator/health` = 200 |
| 3 | `GET /api/datasets/dataset.poc.orders/published-version`（**不带** `X-Api-Key`） | **200** + 快照（对比当前 401） |
| 4 | `GET /api/unknown-path` | 404 `ROUTE_NOT_FOUND`（错误处理未受影响） |
| 5 | `GET /internal/datasets/.../published-version`（经 Gateway） | 404（`/internal/**` 仍不经 Gateway 转发） |
| 6 | `GET /api/datasets/.../read-resolution` | 200（Data Service 路由打通） |
| 7 | 不带 Profile 启动 Gateway（模拟 CI） | 无 key 请求 `/api/**` 仍返回 **401**（默认开启得到证明） |
| 8 | 确认其余八个服务 PID 未变、Health 仍 200 | 无副作用 |

**步骤 3 与步骤 7 是关键对照**：一个证明"`local` 下能通"，一个证明"默认仍拒绝"。

---

## 12. 变更声明

| 类别 | 是否变更 | 证据 |
|---|---|---|
| Java 代码 | **否** | `M`=10 未变 |
| 业务配置 / `application*.yml` | **否** | 同上 |
| Maven 配置（`pom.xml`） | **否** | 同上 |
| Compose 文件 | **否** | 同上 |
| 脚本（`scripts/**`） | **否** | 同上 |
| `.env` / `.env.local` / `secrets/` | **否** | 未创建、未修改；`secrets/` 仅按字段名读取，未读哈希值 |
| 密钥（生成/轮换/修改/读取明文） | **否** | 未执行任何密钥操作 |
| 数据库 | **否** | 仅只读 GET；Ingestion POST 在 Controller 前即 400，未触达 Service |
| Kafka | **否** | 无事件产生 |
| Docker 容器 / 卷 | **否** | 未操作 |
| 服务进程 | **否** | 九个 PID 全程未变，未停止、未重启 |
| Nacos | **否** | 未操作 |
| Git 提交 / 推送 | **否** | HEAD 未变；零写操作 |
| 工作区既有修改 | **否** | 10 `M` + 27 `??` 原样保留 |
| 工作区文件 | **仅新增本报告** | `??` 27 → 28 |

**唯一写入的仓库文件**：

```
docs/investigation/developer-edition/F1-06E-execution-report.md   （新增）
```

**未新增任何临时文件。未向日志、终端输出或本报告写入任何明文密钥或哈希值。**

---

## 13. 可复核命令清单（全部只读）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# --- Git 基线 ---
git branch --show-current                     # feature/data-service-doris-reader
git rev-parse HEAD                            # 67ba644c...
git status --porcelain -uall | grep -c '^ M'  # 10
git status --porcelain -uall | grep -c '^??'  # 27（执行前）

# --- 认证实现穷举 ---
grep -rn "ConditionalOn" services/gateway/src/main                      # 无输出
grep -rn 'gateway\.auth\.' services/gateway/src/main                    # 仅 3 项，无 enabled
git log --all -S'gateway.auth.enabled' --oneline                        # 无输出
grep -rn "spring-boot-starter-security" --include=pom.xml .             # 无输出
find services/gateway/src/main/resources -type f                        # 仅 application.yml

# --- 唯一的认证过滤器 ---
grep -rn "OncePerRequestFilter" --include=*.java services/*/src/main
#   → CallerAuthenticationFilter（Gateway）
#   → CorrelationIdFilter（observability，技术链路，非认证）

# --- X-Caller-Id 是否有消费者 ---
grep -rn "CALLER_ID_HEADER\|X-Caller-Id" --include=*.java services/*/src/main
#   → 仅 gateway

# --- 服务间调用是否带认证 ---
grep -rn "RestClient\|HttpClient.newBuilder" --include=*.java services/*/src/main

# --- Profile 文件分布 ---
find services -name 'application-local.yml' -not -path '*/target/*'

# --- 各环境 Gateway Profile 来源 ---
grep -n "SPRING_PROFILES_ACTIVE" .env.local.example                     # 44: =local
grep -n "SPRING_PROFILES_ACTIVE" .github/workflows/ci.yml               # 仅 data-service（43 行）
grep -n "SPRING_PROFILES_ACTIVE" deploy/compose/compose.yaml            # 仅 data-service（267 行）

# --- 运行时：端口绑定 ---
lsof -nP -iTCP:8081-8089 -sTCP:LISTEN       # 全部 *:80xx（所有网卡）

# --- 运行时：认证边界（只读） ---
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8081/api/datasets/dataset.poc.orders/published-version   # 401
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8083/internal/datasets/dataset.poc.orders/published-version # 200 ← 绕过
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8089/internal/datasets/dataset.poc.orders/read-resolution   # 200 ← 绕过
curl -s -o /dev/null -w '%{http_code}\n' -X POST -H 'Content-Type: application/json' \
     -d '{}' http://127.0.0.1:8084/internal/ingestion/events/ORDER                                                   # 400 ← 进入业务校验
curl -s -o /dev/null -w '%{http_code}\n' -X POST -H 'Content-Type: application/json' \
     -d '{"apiKey":"x.y"}' http://127.0.0.1:8082/internal/auth/verify                                                # 401 ← Token 校验有效

# --- 密钥检查（只输出字段名，不输出值） ---
grep -n "key-id\|caller-id\|enabled\|expires-at" deploy/compose/secrets/identity_api_keys.yaml
ls -la .env.local 2>/dev/null || echo ABSENT                     # ABSENT
grep -o '^[A-Z_]*' deploy/environments/.env.local                # 仅 Doris + Profile，无 API Key

# --- 九服务健康 ---
for p in 8081 8082 8083 8084 8085 8086 8087 8088 8089; do
  printf '%s=' $p; curl -s -o /dev/null -w '%{http_code} ' "http://127.0.0.1:$p/actuator/health"
done; echo
```

---

## 14. 最终判定

### **PASS（调查完成，未实施关闭）**

**依据**：

1. **基线全部成立**：分支 `feature/data-service-doris-reader`、HEAD `67ba644c`、`M`=10、`??`=27、九服务 200 且 PID 未变。
2. **A 方案被证伪**：Gateway 认证无任何开关——无 `@ConditionalOnProperty`、无 `enabled` 配置、无 Spring Security、Git 历史零记录。
3. **C 方案受阻**：`local-dev-key` 明文不可取得（F1-06C 已判定，本轮复核一致）。
4. **B 方案可行且最小**：2 个文件、约 5–8 行、仅影响 Gateway。
5. **风险已被量化**：功能影响为零（下游无认证、`X-Caller-Id` 无消费者、服务间调用不经 Gateway）；安全风险集中在"宿主机绑定 `0.0.0.0`"，可通过限定单机开发 + WARN 日志缓解。
6. **发现两项重要事实**（超出原任务预期）：
   - `X-Caller-Id` **无任何下游消费者**，大幅降低关闭风险；
   - **`/internal/**` 在所有网卡本来就无认证**（实测 200），这是既有缺口，与本次关闭无关，但必须记录。
7. **零副作用**：未改代码/配置/密钥，未启停服务，未操作容器/数据库，Git 零写操作，唯一新增为本报告。

### 遗留事项

| # | 事项 | 归属 |
|---|---|---|
| 1 | 实施方案 B（2 个文件）并按 §11 问题 6 的 8 步验收 | 下一轮 |
| 2 | 评估是否在 `docs/architecture/02-application-architecture.md` §4.3 补充 `local` 限定说明 | 下一轮 |
| 3 | **`/internal/**` 全无认证 + 绑定 `0.0.0.0`** 属独立安全缺口，需单独治理（不在本任务范围） | 待立项 |
| 4 | `IDENTITY_API_KEYS_YAML` 被脚本校验但无应用配置消费，属配置契约缺口（F1-04 D2 已知） | 待评估 |
| 5 | `local-dev-key` 明文缺失问题仍未解决（方案 B 只是绕开，未解决） | 待授权 |

---

**九个服务保持运行，未重启。未执行任何业务写入或 POC。未修改代码、配置、密钥或数据库。未提交或推送。未实施认证关闭。等待下一步指令。**
