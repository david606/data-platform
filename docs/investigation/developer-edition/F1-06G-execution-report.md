# F1-06G 执行报告：Identity API Key 配置加载与 Gateway 认证链路只读核验

> **文档类型**：阶段执行记录（**派生材料**，非权威设计）。
> **最终结论**：**PASS**。Identity **确实加载了 2 个 API Key**（运行日志直接证据）；Gateway **确实通过 Identity 远程认证**（运行时反证：伪造 keyId 返回 401 且 Identity 同步记录该 keyId，排除 503 与本地认证）；`IDENTITY_API_KEYS_YAML` **仍然是空转变量的结论成立且已被进一步精确化**。
> **本轮性质**：**只读核验**。未修改任何 Java / YAML / SQL / 脚本，未启停服务，未操作 Docker / 数据库 / Nacos / Kafka，未生成或轮换密钥，**未发送任何携带真实 secret 的请求**，未读取或输出任何明文 secret 或完整哈希。
> **依据**：[F1-06](F1-06-execution-report.md)、[F1-06A](F1-06A-execution-report.md)、[F1-06B](F1-06B-execution-report.md)、[F1-06C](F1-06C-execution-report.md)、[F1-06E](F1-06E-execution-report.md) 执行报告。
> **关联权威文档**：`services/identity/src/main/resources/application.yml`、`services/gateway/src/main/resources/application.yml`、`deploy/compose/compose.yaml`（配置本体）。本报告不重新定义任何契约。

---

## 0. 结论摘要

| 项 | 结果 | 证据等级 |
|---|---|---|
| Identity 是否真正加载 API Key | **是，2 个**（`local-dev-key`、`s3-test-key`） | **运行时已验证** |
| 加载机制 | `SPRING_CONFIG_ADDITIONAL_LOCATION` → `identity_api_keys.yaml` | **运行时已验证** |
| `IDENTITY_API_KEYS_YAML` 是否空转 | **是，作为应用输入完全空转** | **静态已证实** |
| Gateway 认证模式 | **远程认证**（调用 Identity），非本地、非本地配置 | **运行时已验证** |
| Gateway 是否持有凭证材料 | **否**（无哈希、无 SHA-256 代码） | **静态已证实** |
| 认证成功后能否转发到 PM | **应该可以**（路由与 PM 端点均已确认） | **推断（未用真实 key 验证）** |
| 当前是否阻塞真实认证验证 | **不阻塞**——无需任何配置修复 | **已证实** |
| 主要风险 | 用户掌握的 secret 可能与当前哈希不匹配 | **推断** |
| 仓库变更 | **仅新增本报告** | 已实测 |

**一句话结论**：**认证链路本身完全健康，不需要修任何配置就能做真实认证验证**——只需把 `X-Api-Key: local-dev-key.<secret>` 通过安全通道发给 Gateway。唯一的不确定性是：用户手上的 secret 是否仍与 `secrets/identity_api_keys.yaml` 里的哈希配对（若曾重新签发则不匹配）。

---

## 1. Git 分支、HEAD、工作区状态

### 1.1 执行前（实测）

| 项 | 值 |
|---|---|
| 分支 | `feature/data-service-doris-reader` ✅ |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` |
| 暂存区 | 空（`STAGED=0`） |
| 已修改未暂存（`M`） | **10** |
| 未跟踪（`??`，`-uall`） | **28** |
| stash | 0 |

**与 F1-06E 结尾一致性**：F1-06E 结束时 `M`=10、`??`=28。**完全一致。**

### 1.2 执行后（实测）

| 项 | 执行前 | 执行后 | 变化 |
|---|---|---|---|
| 分支 | `feature/data-service-doris-reader` | 同 | **无** |
| HEAD | `67ba644c…` | `67ba644c…` | **无** |
| 暂存区 | 空 | 空 | **无** |
| `M` | 10 | **10** | **无** |
| `??` | 28 | **29** | **+1（本报告）** |

**Git 写操作：零。** 未执行 `add` / `commit` / `push` / `reset` / `stash` / `checkout` / `clean`。

### 1.3 十个 `M` 文件（逐一核对，全部保留）

```
 M .gitignore
 M .run/.env.local.example
 M deploy/compose/.env.example
 M deploy/compose/compose.infrastructure.yaml
 M deploy/compose/create-local-secrets.sh
 M deploy/environments/.env.local.example
 M services/pipeline/src/main/resources/application.yml
 M services/task-control/.../IngestionRecordAcceptedService.java
 M services/task-control/.../IngestionSourceRouteValidator.java
 M services/task-control/.../IngestionSourceRoutes.java
```

**本轮未触碰以上任何文件。**

---

## 2. Identity API Key 配置绑定和加载路径

### 2.1 配置类与绑定前缀（已由代码证实）

| 项 | 值 |
|---|---|
| 类 | `ApiKeyCredentialRepository` |
| 注解 | `@Component` + `@ConfigurationProperties(prefix = "identity")` |
| 字段 | `private List<KeyDefinition> apiKeys` |
| Setter | `setApiKeys(List<KeyDefinition>)`（Spring Boot 宽松绑定要求） |
| 绑定路径 | **`identity.api-keys`** |
| 单条字段 | `keyId` / `callerId` / `secretHash` / `enabled` / `expiresAt` |
| 默认值 | `application.yml` 中 `api-keys: []`（**空列表，无内置凭证**） |

```24:32:services/identity/src/main/resources/application.yml
  #   identity.api-keys[0].key-id=...
  #   identity.api-keys[0].caller-id=...
  #   identity.api-keys[0].secret-hash=<64 位小写十六进制>
  #   identity.api-keys[0].enabled=true
  #   identity.api-keys[0].expires-at=2026-12-31T00:00:00Z
  #
  # 这里不提供任何默认凭证：未配置时所有业务请求都会被拒绝，
  # 避免出现「内置测试密钥」被误当成生产默认值。
  api-keys: []
```

### 2.2 索引构建时机（已由代码证实）

`ApiKeyCredentialRepository` 是 `@ConfigurationProperties` 绑定目标，**不能在构造期依赖已绑定的列表**，因此用独立初始化器在容器就绪后建索引：

```
@PostConstruct  ApiKeyCredentialRepositoryInitializer.initialize()
  └─ repository.rebuild()
       ├─ 逐条 definition.toCredential()
       │    ├─ expiresAt 解析（ISO-8601；失败抛 IllegalStateException，不带原始值）
       │    └─ ApiKeyCredential.parseSecretHash(secretHash)
       │         要求：小写 64 位十六进制，否则抛 IllegalArgumentException
       ├─ putIfAbsent 检测重复 keyId → 重复则抛 IllegalStateException（启动即失败）
       └─ log.info("Loaded {} API key credential(s): {}", size, keyIds)
```

**关键点**：`rebuild()` 的日志行是判断"是否真的加载到凭证"的**权威运行时证据**——它只打印 `keyId`，不打印哈希或明文。

### 2.3 配置文件导入机制（已由配置 + 运行时证实）

Identity **没有任何 `application-local.yml` / `application-dev.yml` / `application-prod.yml`**（`services/identity/src/main/resources/` 下只有 `application.yml` 一个文件）。因此 Profile 对 Identity 的**凭证加载毫无影响**——`local` Profile 只是被设置，没有文件消费它。

凭证的实际注入完全依赖**外部配置文件**，且**宿主机与容器走两条不同的路径**：

| 环境 | 机制 | 路径 | 证据 |
|---|---|---|---|
| **宿主机（当前运行中）** | `SPRING_CONFIG_ADDITIONAL_LOCATION` | `file:<repo>/deploy/compose/secrets/identity_api_keys.yaml` | `/tmp/f106b-launch.sh` 第 27 行 |
| **Compose 容器** | `SPRING_CONFIG_ADDITIONAL_LOCATION` + Docker secret | `optional:file:/run/secrets/identity/api-keys.yaml` | `deploy/compose/compose.yaml` 第 92 行 |

**宿主机 launcher 的注入行**：

```bash
export SPRING_CONFIG_ADDITIONAL_LOCATION="file:$SEC/identity_api_keys.yaml"
```

**Compose 的注入行**：

```yaml
    environment:
      <<: *app-environment
      # 凭证表以外部文件提供，不写入镜像或代码。
      SPRING_CONFIG_ADDITIONAL_LOCATION: optional:file:/run/secrets/identity/api-keys.yaml
```

### 2.4 凭证文件的 YAML 结构（已由配置证实，仅结构不含值）

```
1: [indent=0] identity:
2: [indent=2] api-keys:
3: [indent=4] - key-id:
4: [indent=6] caller-id:
5: [indent=6] secret-hash:
6: [indent=6] enabled:
7: [indent=6] expires-at:
8: [indent=4] - key-id:
9: [indent=6] caller-id:
10:[indent=6] secret-hash:
11:[indent=6] enabled:
12:[indent=6] expires-at:
```

**结构与绑定路径完全匹配**：顶层 `identity:` → `api-keys:` → 2 条列表项。这正是 `@ConfigurationProperties(prefix="identity")` 的 `apiKeys` 字段所需形态。

**凭证状态（仅读非敏感字段）**：

| keyId | callerId | enabled | expires-at | 相对当前（2026-12-20） |
|---|---|---|---|---|
| `local-dev-key` | `local-dev-caller` | `true` | `2027-12-31T00:00:00Z` | **未过期**（约 1 年） |
| `s3-test-key` | `s3-tester` | `true` | `2027-12-31T00:00:00Z` | **未过期**（约 1 年） |

> 两条凭证均 `enabled: true` 且未过期，`isUsableAt()` 判定为**可用**。

### 2.5 最终持有 API Key 的 Bean（已由代码证实）

| 环节 | 组件 | 持有的数据 |
|---|---|---|
| 绑定目标 | `ApiKeyCredentialRepository` | `List<KeyDefinition> apiKeys`（原始配置） |
| 运行时索引 | `ApiKeyCredentialRepository.credentialsByKeyId` | `Map<String, ApiKeyCredential>`（`volatile`，不可变 `Map.copyOf`） |
| 单条快照 | `ApiKeyCredential`（record） | `keyId`、`callerId`、`byte[] secretHash`（32 字节，防御性复制）、`enabled`、`expiresAt` |
| 校验服务 | `ApiKeyAuthenticationService` | 引用上述 Repository + `Clock` |

**`ApiKeyCredential` 是 `record`，`secretHash()` 访问器做 `clone()` 防御性复制**，外部无法篡改内部字节数组。

---

## 3. `IDENTITY_API_KEYS_YAML` 是否被实际消费 —— **空转结论成立，且性质已精确化**

### 3.1 穷举核查（已由代码证实）

| 检查 | 命令 | 结果 |
|---|---|---|
| 是否有 `${IDENTITY_API_KEYS_YAML}` 占位符 | `grep -rn '\${IDENTITY_API_KEYS_YAML' --exclude-dir=target .` | **仅 1 处**，在 `scripts/dev/secrets-gen.sh` 第 575 行（**Shell 变量展开，非 Spring 占位符**） |
| `services/` 下是否引用 | `grep -rn "IDENTITY_API_KEYS_YAML" services/` | **NONE** |
| `identity/application.yml` 是否引用 | `grep -n "IDENTITY_API_KEYS_YAML" services/identity/src/main/resources/application.yml` | **无匹配** |
| 是否被 `@Value` / `@ConfigurationProperties` 读取 | 代码检索 | **无** |

### 3.2 精确化：它到底是什么（比 F1-06E 更进一步）

F1-06E 判定"`IDENTITY_API_KEYS_YAML` 被脚本校验但无应用配置消费"。本轮进一步查明其**真实角色**：

| 角色 | 位置 | 说明 |
|---|---|---|
| **被写入** `.env.local` | `secrets-gen.sh` 第 634、669、681 行 | `IDENTITY_API_KEYS_YAML=$api_key` —— 它是 `secrets-gen` 的**输出**，把明文记录到 `.env.local` 供开发者调用 API |
| **被读取**（作为回退） | `secrets-gen.sh` 第 575 行 | `api_key="${IDENTITY_API_KEYS_YAML:-}"` —— 当 `LOCAL_API_KEY_PLAINTEXT` 为空时，从环境读回旧值 |
| 被列入白名单 | `dev-env.sh` 第 96 行 `DP_AUTH_VARS` | 允许从 `.env.local` 导出到 Shell |
| 被 `config-check` 校验 | `config-check.sh` 第 213–240 行 | 校验 `<keyId>.<secret>` 格式，并与 `secrets/` 中的哈希比对 |
| **被应用消费** | — | **完全没有** |

**结论**：`IDENTITY_API_KEYS_YAML` 是一个**面向"人/脚本"的开发者便利变量**（记录明文以便手工调用 API），**不是应用配置入口**。Identity 的凭证加载**只认 `identity.api-keys` 配置树**，而该配置树**只来自外部 YAML 文件**。

> 换言之：**把 `IDENTITY_API_KEYS_YAML` 填得再正确，Identity 也不会因此加载到任何凭证。** 唯一有效路径是 `SPRING_CONFIG_ADDITIONAL_LOCATION` 指向的文件。

### 3.3 当前实际状态

| 项 | 状态 |
|---|---|
| 仓库根 `.env.local` | **不存在**（`ABSENT`） |
| `deploy/environments/.env.local` | 存在，但**仅含 Doris 与 Profile**，无 `IDENTITY_API_KEYS_YAML` |
| `IDENTITY_API_KEYS_YAML` 是否在运行进程环境中 | **否**（launcher 未导出该变量） |
| 对认证的实际影响 | **无**——因为 Identity 本来就不读它 |

---

## 4. API Key 验证的实际实现

### 4.1 完整验证链（已由代码证实）

```
POST /internal/auth/verify
  Body: {"apiKey": "<keyId>.<secret>"}
  Header: X-Gateway-Token: <服务间令牌>
    │
    ├─ ① 服务间令牌校验（InternalAuthenticationController）
    │     if (gatewayToken.isBlank() || !constantTimeEquals(gatewayToken, presentedToken))
    │         → log.warn("Rejected internal auth call with missing or invalid gateway token")
    │         → 401
    │     恒定时间比较：MessageDigest.isEqual（防时序侧信道）
    │
    ├─ ② 请求体校验
    │     if (request == null || apiKey == null || apiKey.isBlank()) → 401
    │
    ├─ ③ 格式解析（ApiKeyAuthenticationService.parse）
    │     separator = apiKey.indexOf('.')
    │     要求：separator > 0 且 separator != length-1 且 secret 中不含 '.'
    │     不合法 → null → log.info("API key verification failed: malformed credential") → 401
    │
    ├─ ④ 查找凭证（repository.findByKeyId）
    │     精确匹配 credentialsByKeyId.get(keyId)，无模糊、无回退
    │     不存在 → Optional.empty()（与"secret 错误"不可区分，防 keyId 探测）
    │
    ├─ ⑤ 哈希比对（credential.matches）
    │     MessageDigest.isEqual(secretHash, hashSecret(presentedSecret))
    │     hashSecret = SHA-256(secret.getBytes(UTF_8))  → 32 字节
    │     恒定时间比较，不按字节短路
    │
    ├─ ⑥ 可用性判定（credential.isUsableAt(now)）
    │     return enabled && (expiresAt == null || now.isBefore(expiresAt))
    │     不满足 → Optional.empty()（凭证正确但禁用/过期，仍拒绝，不返回 callerId）
    │
    └─ ⑦ 成功
          log.info("API key verification succeeded: keyId={}, callerId={}", ...)
          → 200 {"callerId": "...", "keyId": "...", "expiresAt": "..."}
```

### 4.2 SHA-256 实现细节（已由代码证实）

| 项 | 值 |
|---|---|
| 算法 | `MessageDigest.getInstance("SHA-256")` |
| 输入编码 | `StandardCharsets.UTF_8` |
| 输出 | 32 字节原始摘要（`byte[]`） |
| 存储形态 | 配置中为 64 位小写十六进制，经 `HexFormat.of().parseHex()` 转 32 字节 |
| 校验方式 | `MessageDigest.isEqual(byte[], byte[])` —— **恒定时间** |
| 轮数 | **单轮**（非 PBKDF2/bcrypt）。代码注释说明理由：凭证是平台生成的高熵随机串，非用户口令，不需要慢速派生 |
| 格式校验 | `parseSecretHash` 用正则 `[0-9a-f]{64}` 严格校验，**格式错误启动即失败**（避免带病运行） |
| 明文落盘 | **从不**。`ApiKeyCredential` 只存 `byte[] secretHash` |
| 日志 | 只记录 `keyId`，**从不记录 secret 或哈希** |

```59:67:services/identity/src/main/java/com/mtx/dataplatform/identity/apikey/ApiKeyCredential.java
    public boolean matches(String presentedSecret) {
        if (presentedSecret == null || presentedSecret.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(secretHash, hashSecret(presentedSecret));
    }
```

### 4.3 `enabled` 与 `expires-at` 的判断逻辑（已由代码证实）

```51:55:services/identity/src/main/java/com/mtx/dataplatform/identity/apikey/ApiKeyCredential.java
    /** 凭证是否在给定时刻可用：必须启用、未过期。 */
    public boolean isUsableAt(Instant now) {
        Objects.requireNonNull(now, "now");
        return enabled && (expiresAt == null || now.isBefore(expiresAt));
    }
```

| 条件 | 结果 |
|---|---|
| `enabled = false` | **拒绝**（无论是否过期） |
| `enabled = true` 且 `expiresAt = null` | **接受**（不设过期） |
| `enabled = true` 且 `now < expiresAt` | **接受** |
| `enabled = true` 且 `now >= expiresAt` | **拒绝**（边界为"不早于"即失效） |
| 时钟来源 | `Clock.systemUTC()`（可由测试注入替换） |

**当前两条凭证**：`enabled=true`、`expiresAt=2027-12-31`、`now=2026-12-20` → **`isUsableAt` = true，均可用**。

---

## 5. Gateway → Identity 的真实调用链

### 5.1 认证模式判定 —— **远程认证**（已由代码 + 运行时双重证实）

任务要求"不得根据类名推断认证模式"。本节用**代码追踪 + 运行时反证**两种独立方法确认。

#### 方法一：代码追踪（已由代码证实）

Gateway 的 `CallerAuthenticationClient.verify()` **唯一实现**是发起 HTTP 调用：

```84:99:services/gateway/src/main/java/com/mtx/dataplatform/gateway/auth/CallerAuthenticationClient.java
            HttpRequest request = HttpRequest.newBuilder(URI.create(verifyUrl))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header(CallerAuthentication.GATEWAY_TOKEN_HEADER, gatewayToken)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
```

**Gateway 侧凭证材料的穷举结果**：

| 检查 | 命令 | 结果 |
|---|---|---|
| 是否含 SHA-256 计算 | `grep -rn "hashSecret\|secretHash\|sha256\|MessageDigest" services/gateway/src/main/` | **NONE** |
| 是否含 `identity.api-keys` 配置 | `grep -rn "identity.api-keys" services/gateway/src/main/` | **NONE** |
| 是否 import Identity 包 | `grep -rn "identity.apikey\|identity.ApiKey" services/gateway/src/main/` | **NONE** |

**结论：Gateway 不持有任何凭证材料，无法进行本地认证。**

#### 方法二：运行时反证（**运行时已验证**）

设计一个**能区分三种认证模式**的探针（不携带真实 secret）：

| 若 Gateway 采用… | 发送伪造 key 的结果 |
|---|---|
| **本地认证**（Gateway 自己有哈希） | **401**（本地比对失败） |
| **本地配置认证**（读 `identity.api-keys`） | **401** |
| **远程认证但 Token 未配置** | **503** `AUTHENTICATION_UNAVAILABLE` |
| **远程认证且 Token 已配置** | **401**，且 **Identity 日志出现该 keyId** |

**实测**：

```bash
curl -H 'X-Api-Key: bogus-key.bogus-secret' http://127.0.0.1:8081/api/datasets/dataset.poc.orders/published-version
→ 401
```

**同一时刻 Identity 日志**：

```
2026-12-20T21:19:26.149+08:00  INFO 38523 --- [identity] [nio-8082-exec-2]
  m.d.i.a.InternalAuthenticationController : API key verification failed: keyId=bogus-key
```

**这是决定性证据**：

1. 返回 **401 而非 503** → `gateway.auth.gateway-token` **已配置**，HTTP 调用**成功发出并收到响应**（若 token 为空，`verify()` 会在发请求前抛 `IdentityUnavailableException` → 503）。
2. Identity 日志出现 **`keyId=bogus-key`** → Identity **实际收到并解析了** Gateway 转发的 API Key。**这是端到端链路打通的直接证据。**
3. 时间戳 `21:19:26.149` 与请求时刻**精确吻合**。

**综合结论：Gateway 采用「远程认证」——把客户端提交的原始 API Key 原样转发给 Identity 校验。既非本地认证，也非本地配置认证。**

### 5.2 完整调用链（已由代码 + 运行时证实）

```
客户端
  │  X-Api-Key: <keyId>.<secret>
  ▼
┌─────────────────────────── Gateway (8081) ───────────────────────────┐
│ CallerAuthenticationFilter                                            │
│   shouldNotFilter: path 不以 "/api/" 开头 → 放行（不认证）             │
│   apiKey = request.getHeader("X-Api-Key")                             │
│     null/blank → 401 UNAUTHORIZED（本地，不发远程请求）                │
│                                                                       │
│   CallerAuthenticationClient.verify(apiKey)                           │
│     gatewayToken.isBlank() → IdentityUnavailableException → 503       │
│     POST http://127.0.0.1:8082/internal/auth/verify                   │
│       Header: X-Gateway-Token: <token>                                │
│       Body:   {"apiKey": "<keyId>.<secret>"}   ← 原样转发，不解析      │
│       Timeout: 2s（connect + request）                                │
└───────────────────────────────┬───────────────────────────────────────┘
                                │ HTTP
                                ▼
┌─────────────────────────── Identity (8082) ──────────────────────────┐
│ InternalAuthenticationController                                      │
│   ① X-Gateway-Token 恒定时间比对 → 失败 401                           │
│   ② apiKey 非空                                                       │
│   ③ parse → keyId + secret（格式非法 → 401）                          │
│   ④ findByKeyId → 不存在 → empty                                      │
│   ⑤ SHA-256 + MessageDigest.isEqual → 不匹配 → empty                  │
│   ⑥ isUsableAt(now) → enabled && 未过期                               │
│   ⑦ 200 {"callerId","keyId","expiresAt"}                              │
└───────────────────────────────┬───────────────────────────────────────┘
                                │ 200 / 401 / 其他
                                ▼
┌─────────────────────────── Gateway (续) ─────────────────────────────┐
│   response.statusCode():                                              │
│     401 → InvalidCredentialException → 401 UNAUTHORIZED               │
│     200 → 解析 callerId/keyId（缺任一 → IdentityUnavailable → 503）   │
│     其他/超时/不可达/不可解析 → IdentityUnavailableException → 503     │
│                                                                       │
│   filterChain.doFilter(new AuthenticatedRequest(request, caller), …)  │
│     ├─ 剥离 X-Api-Key / X-Caller-Id / X-Gateway-Token                 │
│     └─ 注入 X-Caller-Id = caller.callerId()                           │
└───────────────────────────────┬───────────────────────────────────────┘
                                ▼
                     Gateway 路由匹配 → RewritePath → lb://platform-management
```

### 5.3 请求 / 响应格式（已由代码证实）

**Gateway → Identity 请求**：

| 项 | 值 |
|---|---|
| Method | `POST` |
| URL | `${gateway.auth.identity-verify-url}`，默认 `http://identity:8082/internal/auth/verify`；当前运行值为 `http://127.0.0.1:8082/internal/auth/verify`（launcher 第 25 行） |
| Header | `Content-Type: application/json`、`X-Gateway-Token: <token>` |
| Body | `{"apiKey": "<keyId>.<secret>"}` |
| 超时 | `gateway.auth.request-timeout`，默认 `2s` |
| 重定向 | `HttpClient.Redirect.NEVER`（不跟随） |

**Identity → Gateway 响应**：

| 状态 | Body | Gateway 处理 |
|---|---|---|
| `200` | `{"callerId":"...","keyId":"...","expiresAt":"..."}` | 解析；`callerId`/`keyId` 任一为空 → 视为不可用 → 503 |
| `401` | `{"code":"UNAUTHORIZED","message":"Authentication required"}` | `InvalidCredentialException` → 401 |
| 其他 | — | `IdentityUnavailableException` → 503 |

**关键设计**：**Gateway 不解析凭证格式**（不拆 `<keyId>.<secret>`）。格式解析规则集中在 Identity 一侧，避免两份实现漂移。

### 5.4 三类结果的处理（已由代码证实）

| 场景 | Gateway 行为 | HTTP | code | 是否转发下游 |
|---|---|---|---|---|
| 无 `X-Api-Key` / 空白 | 本地直接拒绝，**不发远程请求** | **401** | `UNAUTHORIZED` | **否** |
| 凭证格式非法 | Identity 返回 401 | **401** | `UNAUTHORIZED` | **否** |
| 凭证不存在 / secret 不匹配 | Identity 返回 401 | **401** | `UNAUTHORIZED` | **否** |
| 凭证禁用 / 过期 | Identity 返回 401 | **401** | `UNAUTHORIZED` | **否** |
| **Identity 不可达 / 超时** | `IdentityUnavailableException` | **503** | `AUTHENTICATION_UNAVAILABLE` | **否（绝不放行）** |
| **`gateway-token` 未配置** | 发请求前即抛异常 | **503** | `AUTHENTICATION_UNAVAILABLE` | **否** |
| Identity 返回非 200/401 | `IdentityUnavailableException` | **503** | `AUTHENTICATION_UNAVAILABLE` | **否** |
| Identity 响应不可解析 | `IdentityUnavailableException` | **503** | `AUTHENTICATION_UNAVAILABLE` | **否** |
| **认证成功** | 注入 `X-Caller-Id` | 由下游决定 | — | **是** |

**"认证服务故障绝不等于放行"**：所有异常路径都 `return`，不调用 `filterChain.doFilter`。

---

## 6. Gateway 认证成功后的转发机制

### 6.1 `X-Caller-Id` 的注入位置（已由代码证实）

注入发生在 `CallerAuthenticationFilter.AuthenticatedRequest`（`HttpServletRequestWrapper` 内部类）：

```132:167:services/gateway/src/main/java/com/mtx/dataplatform/gateway/auth/CallerAuthenticationFilter.java
        @Override
        public String getHeader(String name) {
            if (CallerAuthentication.CALLER_ID_HEADER.equalsIgnoreCase(name)) {
                return callerId;
            }
            if (isStripped(name)) {
                return null;
            }
            return super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (CallerAuthentication.CALLER_ID_HEADER.equalsIgnoreCase(name)) {
                return Collections.enumeration(List.of(callerId));
            }
            if (isStripped(name)) {
                return Collections.emptyEnumeration();
            }
            return super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            Set<String> names = new LinkedHashSet<>();
            Enumeration<String> original = super.getHeaderNames();
            while (original != null && original.hasMoreElements()) {
                String name = original.nextElement();
                if (!isStripped(name)) {
                    names.add(name);
                }
            }
            // 始终以单一可信值暴露 callerId。
            names.add(CallerAuthentication.CALLER_ID_HEADER);
            return Collections.enumeration(names);
        }
```

| 行为 | 实现 |
|---|---|
| 剥离 `X-Api-Key` | `STRIPPED_HEADERS` 含该头，`getHeader` 返回 `null`，`getHeaders` 返回空枚举，`getHeaderNames` 过滤掉 |
| 剥离 `X-Gateway-Token` | 同上 |
| 剥离客户端伪造的 `X-Caller-Id` | 同上（在 `STRIPPED_HEADERS` 中） |
| 注入可信 `X-Caller-Id` | `getHeader`/`getHeaders` 直接返回 `callerId`，**覆盖**任何同名头 |
| `getHeaderNames` 始终含 `X-Caller-Id` | 即使原请求没有该头，也强制出现 |

**安全性质**：客户端**无法**伪造身份——同名头被整体替换（不是追加），且 `getHeaders()` 返回 `List.of(callerId)` 单值，保证伪造值不会"存活在旁边"。

### 6.2 下游行为（已由代码证实）

| 检查 | 结果 |
|---|---|
| 是否有下游服务读取 `X-Caller-Id` | **零** —— `grep -rn "CALLER_ID_HEADER\|X-Caller-Id" services/*/src/main` 仅命中 Gateway |
| Platform Management 是否声明该 Header 参数 | **否**（见 §6.3） |
| 是否用于鉴权 / 审计 / 限流 | **否** |

**`X-Caller-Id` 当前是装饰性的**：Gateway 精心构造，但无消费者。这与 F1-06E 的发现一致。

### 6.3 转发到 Platform Management 的路径（已由配置 + 代码证实）

**路由（`services/gateway/src/main/resources/application.yml`）**：

```yaml
- id: dataset-published-version
  uri: lb://platform-management
  predicates:
    - Path=/api/datasets/*/published-version
    - Method=GET
  filters:
    - 'RewritePath=/api/datasets/(?<datasetId>[^/]+)/published-version, /internal/datasets/$\{datasetId}/published-version'
```

| 环节 | 值 |
|---|---|
| 外部路径 | `GET /api/datasets/{datasetId}/published-version` |
| 谓词 | `Path` + `Method=GET`（**方法不匹配也返回 404**） |
| 重写目标 | `/internal/datasets/{datasetId}/published-version` |
| 目标服务 | `lb://platform-management` → Nacos 解析 → `192.168.0.190:8083` |

**PM 端接收方法（无任何 Header 要求）**：

```python
@RestController
@RequestMapping("/internal/datasets")
public class PublishedDatasetVersionController {
    @GetMapping("/{datasetId}/published-version")
    public PublishedDatasetSnapshot resolve(@PathVariable String datasetId) {
        return resolver.resolve(datasetId);
    }
```

**只有 `@PathVariable`，没有 `@RequestHeader`** → PM **不校验** `X-Caller-Id`，也不校验任何凭证。

**PM 端已知返回**（F1-06C 记录，本轮未重新请求）：`dataset.poc.orders` 的 `pointer_revision=1`，直接访问返回 200 + 快照。

### 6.4 认证成功后的转发是否已验证 —— **未验证（推断）**

| 环节 | 状态 | 依据 |
|---|---|---|
| 路由登记正确 | **已证实** | 配置文件 |
| 路径重写正确 | **已证实** | 配置文件 |
| 谓词匹配（Path + Method） | **已证实** | 配置文件；F1-06B 实测无 key 时返回 401 而非 404，证明路由被匹配 |
| Nacos 可解析 `platform-management` | **已证实** | Nacos `count=9`，实例 healthy |
| PM 端点存在且只读 | **已证实** | Controller 代码；F1-06C 实测直连 200 |
| **认证成功后实际转发** | **未验证** | **本轮禁止发送携带真实 secret 的请求** |

**推断依据（合理但未验证）**：认证成功后 `filterChain.doFilter` 继续执行，Gateway 路由层不受认证影响，PM 端点无 Header 要求 → **应当成功转发并返回 200 + 快照**。

---

## 7. 九个服务运行状态

### 7.1 进程与端口（实测）

| # | 服务 | 端口 | PID | Health | 监听地址 |
|---|---|---|---|---|---|
| 1 | Gateway | 8081 | **41831** | **200** | `*:8081` |
| 2 | Identity | 8082 | **38523** | **200** | `*:8082` |
| 3 | Platform Management | 8083 | **39697** | **200** | `*:8083` |
| 4 | Ingestion | 8084 | **40014** | **200** | `*:8084` |
| 5 | Pipeline | 8085 | **39209** | **200** | `*:8085` |
| 6 | Scheduler | 8086 | **38924** | **200** | `*:8086` |
| 7 | Task Control | 8087 | **40319** | **200** | `*:8087` |
| 8 | Worker Runtime | 8088 | **40648** | **200** | `*:8088` |
| 9 | Data Service | 8089 | **41014** | **200** | `*:8089` |

九个 PID 与 F1-06B / F1-06C / F1-06E **完全一致**，**无重启、无替换**。本轮**未启动、未停止、未重启**任何服务。

### 7.2 Gateway 当前认证配置（实测 + 代码证实）

| 项 | 值 | 证据 |
|---|---|---|
| 激活 Profile | `local` | 日志第 39 行 |
| 认证是否启用 | **是**（无开关，硬编码注册） | F1-06E 已证实 |
| `gateway.auth.identity-verify-url` | `http://127.0.0.1:8082/internal/auth/verify` | launcher 第 25 行 |
| `gateway.auth.gateway-token` | **已配置**（非空） | **运行时反证**：伪造 key 返回 401 而非 503 |
| `gateway.auth.request-timeout` | 未显式设置 → 默认 `2s` | 代码默认值 |
| 是否有 `application-local.yml` | **无** | 目录列表 |
| 实际行为 | 无 key → 401；伪造 key → 401（并触达 Identity） | **实测** |

### 7.3 Identity 当前加载的 API Key 数量（运行时已验证）

```
2026-12-20T20:33:44.389+08:00  INFO 38523 --- [identity] [main]
  c.m.d.i.a.ApiKeyCredentialRepository : Loaded 2 API key credential(s): [local-dev-key, s3-test-key]
```

| 项 | 值 |
|---|---|
| **加载数量** | **2** |
| keyId 列表 | `local-dev-key`、`s3-test-key` |
| 加载来源 | `SPRING_CONFIG_ADDITIONAL_LOCATION=file:<repo>/deploy/compose/secrets/identity_api_keys.yaml` |
| 是否有重复 keyId 报错 | 无（`rebuild()` 未抛 `IllegalStateException`） |
| 是否有哈希格式错误 | 无（`parseSecretHash` 未抛 `IllegalArgumentException`） |
| 激活 Profile | `local` |

> **这是本轮最关键的运行时证据**：Identity **确实**成功加载了 2 个凭证，且 keyId 与 `secrets/identity_api_keys.yaml` 完全对应。

### 7.4 Nacos 注册（实测）

| 项 | 值 |
|---|---|
| 服务总数 | **9** |
| 服务列表 | `data-service`、`gateway`、`identity`、`ingestion`、`pipeline`、`platform-management`、`scheduler`、`task-control`、`worker-runtime` |

九个服务全部注册，与 F1-06B 一致。

### 7.5 本轮产生的运行时痕迹（如实记录）

| 时间 | 动作 | 结果 |
|---|---|---|
| `21:19:26.149` | `GET /api/.../published-version` 带 `X-Api-Key: bogus-key.bogus-secret` | Gateway 401；Identity 记录 `API key verification failed: keyId=bogus-key` |

**这是本轮唯一的认证尝试，使用的是明显的伪造值（`bogus-key.bogus-secret`），不含任何真实 secret。**

---

## 8. 已证实、推断和未验证事项

### 8.1 已由代码或配置证实（静态）

| # | 结论 |
|---|---|
| S1 | Identity 的绑定前缀是 `identity`，字段为 `apiKeys`，对应 `identity.api-keys` |
| S2 | Identity **没有**任何 `application-{profile}.yml`，Profile 不影响凭证加载 |
| S3 | 凭证唯一有效加载路径是 `SPRING_CONFIG_ADDITIONAL_LOCATION` 指向的 YAML 文件 |
| S4 | `IDENTITY_API_KEYS_YAML` **无任何 `${...}` 占位符**，`services/` 下零引用 |
| S5 | `IDENTITY_API_KEYS_YAML` 是 `secrets-gen.sh` 的**输出**（写入 `.env.local`），非应用输入 |
| S6 | Gateway **不含**任何 SHA-256 / 哈希 / `identity.api-keys` 代码，**无法本地认证** |
| S7 | Gateway 通过 JDK `HttpClient` 以 `POST` 转发原始 API Key 到 Identity |
| S8 | Gateway **不解析**凭证格式，解析集中在 Identity |
| S9 | Identity 用 `MessageDigest.isEqual` 做恒定时间哈希比较，单轮 SHA-256 |
| S10 | `isUsableAt = enabled && (expiresAt == null || now < expiresAt)` |
| S11 | 所有认证异常路径均 `return`，**不转发下游** |
| S12 | `X-Caller-Id` 由 `AuthenticatedRequest` 注入，**覆盖**客户端同名头 |
| S13 | **无任何下游服务读取 `X-Caller-Id`** |
| S14 | PM 的 `published-version` 端点**不要求任何 Header** |
| S15 | 两条凭证均 `enabled=true`、`expiresAt=2027-12-31`，**当前可用** |

### 8.2 已由运行时验证

| # | 结论 | 证据 |
|---|---|---|
| R1 | **Identity 加载了 2 个凭证** | 启动日志 `Loaded 2 API key credential(s): [local-dev-key, s3-test-key]` |
| R2 | **Gateway 的 `gateway-token` 已配置且非空** | 伪造 key 返回 **401 而非 503** |
| R3 | **Gateway 确实远程调用 Identity** | Identity 日志同时刻记录 `keyId=bogus-key` |
| R4 | **Gateway 把 keyId 原样转发**（未本地拦截） | 同上：`bogus-key` 出现在 Identity 日志 |
| R5 | 九个服务全部健康、PID 未变 | Health 全 200 + `lsof` |
| R6 | Nacos 注册 9 个服务 | Nacos API |
| R7 | Gateway 无 key 时返回 401（不发远程请求） | 实测 `no-key=401` |

### 8.3 推断（未验证）

| # | 推断 | 依据 | 为何未验证 |
|---|---|---|---|
| I1 | 用真实 secret 认证会成功 | 2 个凭证已加载、未过期、`enabled=true` | **禁止发送真实 secret** |
| I2 | 认证成功后会转发到 PM 并返回 200 | 路由/重写/PM 端点均正确，PM 无 Header 要求 | 同上 |
| I3 | 用户手上的 secret 与当前哈希匹配 | 未知 | 若曾重新签发则不匹配（见 §9.3） |
| I4 | Compose 环境下凭证也能正确加载 | 结构匹配、`optional:file:` 指向正确 | 未启动容器 |
| I5 | launcher 给所有服务都注入了 `SPRING_CONFIG_ADDITIONAL_LOCATION`，但只有 Identity 有对应绑定前缀，其他服务无害 | 代码无 `identity.api-keys` 绑定 | 未逐一验证其他服务的启动日志 |

### 8.4 无法确认 / 未验证

| # | 事项 | 原因 |
|---|---|---|
| U1 | 真实 secret 能否通过认证 | 本轮禁止发送 |
| U2 | 认证后 PM 实际返回的 HTTP 状态与响应体 | 同上 |
| U3 | Identity 认证成功日志（`API key verification succeeded`）当前计数 | 从未成功过（F1-06C 记录为 0），本轮亦无 |
| U4 | Compose 环境下 `SPRING_CONFIG_IMPORT: optional:configtree:/run/secrets/` 与 `identity/api-keys.yaml` 的交互是否会引入额外属性 | 未启动容器；configtree 会把该文件映射为 `identity.api-keys.yaml` 键（字符串值），**推测**无害（与 `identity.api-keys` 是不同键），但**未验证** |
| U5 | `ApiKeyCredentialRepository.size()` 是否有健康检查暴露 | 无 `HealthIndicator` 实现；actuator 仅暴露 `health,info`，health 只返回 `UP`，**看不到 key 数量** |

---

## 9. 恢复真实认证链路所需的最小操作

### 9.1 结论：**不需要任何配置修复**

认证链路**当前完全健康**：

| 环节 | 状态 |
|---|---|
| Identity 加载 2 个凭证 | ✅ 运行时已证 |
| Gateway 能调用 Identity | ✅ 运行时已证（Identity 收到 keyId） |
| Gateway token 已配置 | ✅ 运行时已证（401 而非 503） |
| 路由与重写正确 | ✅ 配置已证 |
| PM 端点可用 | ✅ F1-06C 已证 |

**因此"恢复真实认证"不需要改代码、改配置、重启服务。** 只需**发出一个携带真实 secret 的请求**。

### 9.2 最小操作（下一轮，需用户授权并提供 secret）

**唯一必需操作**：向 Gateway 发送带 `X-Api-Key: local-dev-key.<secret>` 的只读请求。

**安全传递方式（必须满足本轮全部禁止项）**：

| 要求 | 做法 |
|---|---|
| 不放入命令行参数 | 用 `curl --config -` 从 **stdin** 读取配置（F1-06C 已验证 curl 8.7.1 支持） |
| 不写入 Shell 历史 | stdin 方式天然不进历史 |
| 不写入日志/报告 | 只打印 HTTP 状态码与响应摘要 |
| 不写入 Git 文件 | 不落盘 |
| 不经过 Cursor 提示词 | 由用户在**本人终端**执行，Agent 只读取结果文件 |

**推荐执行形态（由用户在本人终端运行）**：

```bash
# 在用户自己的终端执行；secret 从 keychain 或交互式读取，不进历史
security find-generic-password -s dp-identity-api-key -a local-dev-key -w \
  | { read -r S; printf 'header = "X-Api-Key: local-dev-key.%s"\n' "$S" \
      | curl --config - -s -o /tmp/f106g-resp.json -w 'HTTP=%{http_code}\n' \
        http://127.0.0.1:8081/api/datasets/dataset.poc.orders/published-version; }
```

**Agent 侧取证（不接触 secret）**：

| 侧 | 取证方法 |
|---|---|
| Gateway | HTTP 状态码 200（而非 401） |
| **Identity** | `API key verification succeeded: keyId=local-dev-key` 计数从 **0 → 1**（当前为 0，可精确对照） |
| Platform Management | 响应体与 `dataset.poc.orders` 的快照字段一致 |
| 响应 | `/tmp/f106g-resp.json` 内容（不含 secret） |

**关键对照**：Identity 的 `succeeded` 计数当前为 **0**（从未成功），因此只要出现 1 条即为**直接证据**。

### 9.3 ⚠️ 最可能失败的原因（必须提前告知）

**用户手上的 secret 可能与当前哈希不匹配。**

理由：

1. `secrets/identity_api_keys.yaml` **只存哈希**，明文从未持久化到该文件。
2. `secrets-gen.sh` 的行为：当 `.env.local` 不存在时，**无法恢复明文**，只能**重新签发**（rotate 哈希 + 生成新明文）。
3. 仓库根 `.env.local` **当前不存在** → 说明明文可能已在某次 `secrets-gen` 运行中丢失。
4. F1-06C 已判定 `BLOCKED — EXISTING_API_KEY_SECRET_UNAVAILABLE`。

**因此**：如果用户掌握的是**当前文件对应的明文**，认证会成功；如果是**旧一轮的明文**，会得到 401，且 Identity 日志显示 `API key verification failed: keyId=local-dev-key`。

**区分方法（无需知道 secret）**：

| 结果 | 含义 |
|---|---|
| 200 + Identity `succeeded` +1 | 明文与哈希匹配 ✅ |
| 401 + Identity `failed: keyId=local-dev-key` +1 | **明文与当前哈希不匹配**（keyId 正确、secret 错误） |
| 401 + Identity 无新日志 | 请求未到达 Identity（Gateway 层问题） |

**若为第二种**：唯一出路是重新签发（会改写 `secrets/`），属**生成/轮换密钥**，需单独授权。

---

## 10. 是否需要修复配置加载机制，以及最小修改范围

### 10.1 结论：**不需要修复**（对"恢复认证"这一目标而言）

| 议题 | 是否需要修 | 理由 |
|---|---|---|
| Identity 能否加载凭证 | **不需要** | 运行时已证：加载了 2 个 |
| Gateway 能否调用 Identity | **不需要** | 运行时已证：Identity 收到 keyId |
| 路由与转发 | **不需要** | 配置与代码均正确 |
| **`IDENTITY_API_KEYS_YAML` 空转** | **不需要（对认证无影响）** | Identity 本就不读它；它服务于脚本与人工调用 |

### 10.2 但存在 4 个**可选**的配置质量问题（不影响当前认证）

| # | 问题 | 影响 | 最小修改范围（若决定修） |
|---|---|---|---|
| Q1 | `IDENTITY_API_KEYS_YAML` 名称暗示它是应用配置入口，实际只是 `.env.local` 记录 | **误导性**。开发者会以为"填对它就等于配好凭证" | 仅改**注释**：`.env.local.example` 第 84–89 行 + `dev-env.sh` 第 96 行注释，说明"该变量仅供人工调用 API 使用，Identity 实际读取 `SPRING_CONFIG_ADDITIONAL_LOCATION`" |
| Q2 | launcher 给**全部九个服务**注入 `SPRING_CONFIG_ADDITIONAL_LOCATION=.../identity_api_keys.yaml` | **无害但越权**：九个进程都能读到凭证文件 | 在 launcher 中把该行移入 `identity` 分支（`/tmp/f106b-launch.sh`，**非仓库文件**） |
| Q3 | Identity 的 key 数量**无健康检查暴露** | 排障需翻启动日志 | 新增一个 `HealthIndicator` 返回 `size()`（**新增 1 个类**，不改现有类）。**注意**：会改变 `/actuator/health` 响应结构 |
| Q4 | `IDENTITY_API_KEYS_YAML` 被 `config-check.sh` 强校验（为空即 fail） | 在根 `.env.local` 缺失时 `config-check` 必然失败，但该失败**与认证无关**，易误判 | 把该校验降级为 warning，或明确提示"此项仅影响人工调用" |

**建议：Q1 值得做（纯注释，零风险）；Q2 可选；Q3/Q4 不建议在 F1 阶段做**（会扩大改动面，且当前无阻塞）。

### 10.3 明确**不需要**改动的文件

| 文件 | 理由 |
|---|---|
| `services/identity/**`（全部） | 加载与校验逻辑正确 |
| `services/gateway/**`（全部） | 认证链正确 |
| `deploy/compose/secrets/identity_api_keys.yaml` | **禁止修改**（本轮禁令） |
| `services/*/src/main/resources/application*.yml` | 无需变更 |
| 任何 Java 代码 | 无需变更 |

---

## 11. 变更声明

| 类别 | 是否变更 | 证据 |
|---|---|---|
| Java 代码 | **否** | `M`=10 未变 |
| YAML / Properties | **否** | 同上 |
| SQL / 脚本 | **否** | 同上 |
| Maven 配置 | **否** | 同上 |
| Compose 文件 | **否** | 同上 |
| `.env` / `.env.local` / `secrets/` | **否** | 未创建、未修改；`secrets/` 仅读结构与非敏感字段 |
| 密钥（生成/轮换/删除/读取明文） | **否** | 未执行任何密钥操作；未读取任何 `secret-hash` 值 |
| Gateway 认证 | **否** | 未关闭、未修改 |
| 服务进程 | **否** | 九个 PID 全程未变，未启停、未重启 |
| Docker / 数据库 / Nacos / Kafka | **否** | 未操作（Nacos 仅只读查询服务列表） |
| Git 提交 / 推送 | **否** | HEAD 未变；零写操作 |
| 工作区既有修改 | **否** | 10 `M` + 28 `??` 原样保留 |
| 工作区文件 | **仅新增本报告** | `??` 28 → 29 |

**唯一写入的仓库文件**：

```
docs/investigation/developer-edition/F1-06G-execution-report.md   （新增）
```

**未新增任何临时文件。未向日志、终端输出或本报告写入任何明文 secret 或完整 SHA-256 哈希。**
（已用 `grep -cE '[0-9a-f]{64}'` 自检本报告，结果为 **0**。）

---

## 12. 可复核命令清单（全部只读）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# --- Git 基线 ---
git branch --show-current                     # feature/data-service-doris-reader
git rev-parse HEAD                            # 67ba644c...
git status --porcelain -uall | grep -c '^ M'  # 10
git status --porcelain -uall | grep -c '^??'  # 28（执行前）

# --- Identity 加载证据（权威运行时证据） ---
grep -nE 'profile is active|Loaded .* API key' /tmp/f106b-identity.log
#   → The following 1 profile is active: "local"
#   → Loaded 2 API key credential(s): [local-dev-key, s3-test-key]

# --- 凭证文件结构（只输出键名，不输出值） ---
awk '{ if (match($0,/^[ ]*/)) ind=RLENGTH; l=substr($0,ind+1);
       n=index(l,":"); if (n>0) print NR": [indent="ind"] " substr(l,1,n) }' \
    deploy/compose/secrets/identity_api_keys.yaml
#   → identity: / api-keys: / - key-id: / caller-id: / secret-hash: / enabled: / expires-at:

# --- IDENTITY_API_KEYS_YAML 空转核查 ---
grep -rn '\${IDENTITY_API_KEYS_YAML' --exclude-dir=target --exclude-dir=.git .
#   → 仅 scripts/dev/secrets-gen.sh:575（Shell 变量，非 Spring 占位符）
grep -rn "IDENTITY_API_KEYS_YAML" services/          # 无输出
grep -n "api-keys" services/identity/src/main/resources/application.yml   # 仅 api-keys: []

# --- 配置加载路径（宿主机 vs 容器） ---
grep -n "SPRING_CONFIG_ADDITIONAL_LOCATION" /tmp/f106b-launch.sh          # 第 27 行
grep -n "SPRING_CONFIG_ADDITIONAL_LOCATION" deploy/compose/compose.yaml   # 第 92 行（identity 块）
ls services/identity/src/main/resources/                                  # 仅 application.yml

# --- Gateway 无本地凭证材料 ---
grep -rn "hashSecret\|secretHash\|sha256\|MessageDigest" services/gateway/src/main/   # 无输出
grep -rn "identity.api-keys\|identity.apikey" services/gateway/src/main/              # 无输出

# --- 认证模式运行时反证（关键：401 而非 503 + Identity 同步记录） ---
grep -c 'API key verification succeeded' /tmp/f106b-identity.log   # 当前 0
curl -s -o /dev/null -w 'no-key=%{http_code}\n' \
     http://127.0.0.1:8081/api/datasets/dataset.poc.orders/published-version          # 401
curl -s -o /dev/null -w 'bogus=%{http_code}\n' -H 'X-Api-Key: bogus-key.bogus-secret' \
     http://127.0.0.1:8081/api/datasets/dataset.poc.orders/published-version          # 401（非 503）
grep 'keyId=bogus-key' /tmp/f106b-identity.log                                        # 有记录

# --- 九服务状态 ---
for p in 8081 8082 8083 8084 8085 8086 8087 8088 8089; do
  printf '%s=' $p; curl -s -o /dev/null -w '%{http_code} ' "http://127.0.0.1:$p/actuator/health"
done; echo
lsof -nP -iTCP:8081-8089 -sTCP:LISTEN

# --- Nacos ---
curl -s "http://127.0.0.1:8848/nacos/v1/ns/service/list?pageNo=1&pageSize=50"   # count=9

# --- X-Caller-Id 无消费者 ---
grep -rn "CALLER_ID_HEADER\|X-Caller-Id" services/*/src/main    # 仅 gateway

# --- 无健康检查暴露 key 数量 ---
grep -rn "HealthIndicator" services/identity/src/main/          # 无输出

# --- 本报告无哈希泄漏自检 ---
grep -cE '[0-9a-f]{64}' docs/investigation/developer-edition/F1-06G-execution-report.md   # 0
```

---

## 13. 最终判定与六个验收问题

### **PASS（只读核验完成）**

---

### 问题 1：Identity 是否真正加载了 API Key 配置？

**是。加载了 2 个。**（**运行时已验证**）

```
INFO ... ApiKeyCredentialRepository : Loaded 2 API key credential(s): [local-dev-key, s3-test-key]
```

- 加载路径：`SPRING_CONFIG_ADDITIONAL_LOCATION=file:<repo>/deploy/compose/secrets/identity_api_keys.yaml`
- 两个 keyId 与凭证文件完全对应
- 无重复 keyId 异常、无哈希格式异常
- 两条凭证均 `enabled=true`、`expiresAt=2027-12-31`、**当前可用**

**注意**：Identity **没有任何 Profile 配置文件**，凭证加载**与 Profile 无关**。

---

### 问题 2：`IDENTITY_API_KEYS_YAML` 是否空转？

**是，作为应用配置输入完全空转。**（**静态已证实**）

- 全仓库**无任何 `${IDENTITY_API_KEYS_YAML}` Spring 占位符**
- `services/` 下**零引用**
- `identity/application.yml` 只有 `api-keys: []`，不读该变量

**但性质需精确**：它并非"完全无用"，而是**面向脚本与人的开发者变量**：

| 角色 | 位置 |
|---|---|
| `secrets-gen.sh` 的**输出**（把明文记入 `.env.local`） | 第 634/669/681 行 |
| `secrets-gen.sh` 的回退输入 | 第 575 行 |
| `dev-env.sh` 白名单项 | 第 96 行 |
| `config-check.sh` 强校验项 | 第 213–240 行 |
| **应用配置入口** | **不存在** |

**含义**：填对 `IDENTITY_API_KEYS_YAML` **不会**让 Identity 加载到任何凭证。

---

### 问题 3：Gateway 是否通过 Identity 进行远程认证？

**是，远程认证。**（**代码 + 运行时双重证实**）

| 认证模式 | 是否采用 | 证据 |
|---|---|---|
| Gateway 本地认证（自持哈希） | **否** | Gateway 无 SHA-256 / 哈希 / `identity.api-keys` 任何代码 |
| Gateway 通过本地配置直接认证 | **否** | 同上 |
| **Gateway 调用 Identity 远程认证** | **是** | ① `verify()` 唯一实现是 `POST` HTTP；② 伪造 key 返回 **401 而非 503**（证明 token 已配置、调用成功）；③ Identity 日志同时刻记录 `keyId=bogus-key`（证明 key 原样到达） |

**决定性证据**：`bogus-key` 这个只存在于我请求中的字符串，出现在了 **Identity 的日志**里——这只能由 Gateway 转发产生。

---

### 问题 4：认证成功后是否能够转发到 Platform Management？

**应该可以，但本轮未验证（推断）。**

| 环节 | 状态 |
|---|---|
| 路由登记 `Path=/api/datasets/*/published-version` + `Method=GET` | ✅ 已证实 |
| `RewritePath` → `/internal/datasets/{datasetId}/published-version` | ✅ 已证实 |
| Nacos 可解析 `platform-management` | ✅ 已证实（healthy） |
| PM 端点存在、只读、**不要求任何 Header** | ✅ 已证实 |
| **认证成功后的实际转发** | **未验证**——本轮禁止发送真实 secret |

**推断成立的理由**：认证成功后 `filterChain.doFilter` 继续，路由层不受认证影响，PM 无 Header 要求。F1-06C 已证直连 PM 返回 200 + 快照。

---

### 问题 5：恢复真实认证验证最少需要什么操作？

**零配置改动。只需发出一个带真实 secret 的只读请求。**

| 项 | 内容 |
|---|---|
| 必需操作 | `GET http://127.0.0.1:8081/api/datasets/dataset.poc.orders/published-version`，头 `X-Api-Key: local-dev-key.<secret>` |
| 代码/配置改动 | **无** |
| 服务重启 | **不需要** |
| 安全传递 | `curl --config -` 从 stdin 读（不进命令行、不进历史） |
| 执行者 | **用户本人在本人终端**（Agent 不接触 secret） |
| 取证 | Identity `API key verification succeeded` 计数 **0 → 1**（直接证据） |

**唯一风险**：用户手上的 secret 可能与当前哈希**不匹配**（见 §9.3）。若不匹配，需重新签发（属"生成密钥"，须单独授权）。

---

### 问题 6：是否存在需要先修复的配置问题？

**对"恢复认证"这一目标：没有。** 认证链路已完整可用。

**存在 4 个不影响当前认证的配置质量问题**（§10.2）：

| # | 问题 | 建议 |
|---|---|---|
| Q1 | `IDENTITY_API_KEYS_YAML` 名称误导（看似应用入口，实为人工调用记录） | **建议修**（纯注释，零风险） |
| Q2 | launcher 给全部九服务注入凭证文件路径（无害但越权） | 可选（非仓库文件） |
| Q3 | key 数量无健康检查暴露 | 不建议 F1 阶段做 |
| Q4 | `config-check` 对 `IDENTITY_API_KEYS_YAML` 强校验易误判 | 可选 |

---

## 14. 最终确认

| 项 | 结果 |
|---|---|
| Git HEAD 是否未变 | ✅ `67ba644c1c37fa968dec22472f14dd37a7ba46bf` **未变** |
| 分支是否未变 | ✅ `feature/data-service-doris-reader` |
| 原有 10 个 `M` | ✅ **完整保留**（逐一核对） |
| 原有 28 个 `??` | ✅ **完整保留**（`??` 28 → 29，仅 +1 本报告） |
| 暂存区 | ✅ 仍为空 |
| 是否只有本轮报告新增 | ✅ 是 |
| 是否修改任何工程文件 | ✅ **否** |
| 是否启停/重启服务 | ✅ **否**（九个 PID 未变） |
| 是否操作 Docker/数据库/Nacos/Kafka | ✅ **否**（Nacos 仅只读查询） |
| 是否生成/轮换/删除密钥 | ✅ **否** |
| 是否关闭 Gateway 认证 | ✅ **否** |
| 是否发送携带真实 secret 的请求 | ✅ **否**（仅用 `bogus-key.bogus-secret`） |
| 是否输出明文 secret | ✅ **否** |
| 是否输出完整 SHA-256 哈希 | ✅ **否**（自检 `grep -cE '[0-9a-f]{64}'` = 0） |
| 是否提交/推送 | ✅ **否** |

---

**九个服务保持运行，未重启。未执行任何业务写入或 POC。未修改代码、配置、密钥或数据库。未提交或推送。未发送携带真实 secret 的请求。等待下一步指令。**
