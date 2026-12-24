# 美团订单 Dev 环境配置恢复清单（E5-10）

> **文档类型**：派生操作清单（Configuration Recovery Checklist）
> **适用范围**：`dev` 环境，本机单机部署（IDEA 启动九服务）
> **编制日期**：2026-12-24
> **编制基线**：分支 `feature/developer-edition-example`，HEAD `b85761f019d7ae010dd2b2b61a84fcaeebfb3bab`
> **上游文档**：[美团订单端到端人工验收操作手册](meituan-order-e2e-manual.md)（本清单解决该手册 §3.7 列出的五项阻塞）
> **维护责任**：工程负责人。配置键名、默认值、门控注解变化后必须同步本文。
> **本任务边界**：**只编制清单，不执行任何恢复操作**。不重启服务、不注入密钥、不写数据库、不发回调。

---

## 0. 结论摘要（先看这里）

### 0.1 五项阻塞的真实性质

| 阻塞 | 配置键 | 性质 | 需要重启 | 需服务所有者授权 |
|---|---|---|---|---|
| B1 | `ingestion.meituan.consumer-secret` | 运行期必需（验签密钥） | **是**（ingestion） | **是**（涉及密钥） |
| B2 | `ingestion.internal-auth.worker-token` / `worker-runtime.input.ingestion.service-token` | 运行期必需（双向同值） | **是**（ingestion + worker-runtime） | **是**（涉及密钥） |
| B3 | `worker-runtime.runner.enabled` + `lease-duration` + `heartbeat-interval` | 运行期能力开关（**fail-closed**） | **是**（worker-runtime） | **是**（改变执行行为） |
| B4 | `platform.publication.manifest-registration.enabled` | 运行期能力开关 | **是**（platform-management） | **是**（改变发布能力） |
| B5 | `identity.api-keys[*]` | 运行期凭证表（**配置属性，非数据库表**） | **是**（identity） | **是**（涉及密钥） |

### 0.2 一个必须先纠正的常见误解

**B5 不是"数据库里有一条 API Key 记录，无法反推明文"。**

真实实现是：API Key 的**全部**数据都来自 Spring 配置属性 `identity.api-keys`（`ApiKeyCredentialRepository` 标注 `@ConfigurationProperties(prefix = "identity")`），**identity 服务没有任何数据库、没有 Flyway 迁移、没有 API Key 表**。

当前配置通过 `SPRING_CONFIG_ADDITIONAL_LOCATION=optional:file:./deploy/compose/secrets/identity_api_keys.yaml` 加载，该 YAML 只存 `secret-hash`（SHA-256），因此**明文确实不可反推**——但正确做法不是"从数据库找明文"，而是**新增一个 keyId 并同时写入明文**。

### 0.3 一个必须先纠正的第二个误解

**Nacos 在本工程中只做服务发现，不是配置中心。**

| 检查项 | 结果 |
|---|---|
| `spring-cloud-starter-alibaba-nacos-config` 依赖 | **不存在**（九个服务全部只有 `nacos-discovery`） |
| `spring.config.import` / `bootstrap.yml` / `@RefreshScope` | **全部不存在** |

**因此五项配置都无法通过 Nacos 下发。** 唯一受支持的注入通道是**进程环境变量**（IDEA EnvFile 或 shell export）+ `SPRING_CONFIG_ADDITIONAL_LOCATION` 指向的本地 YAML。

---

## 1. 执行前核验结果

### 1.1 Git 状态

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `b85761f019d7ae010dd2b2b61a84fcaeebfb3bab` |
| 上游 | `origin/feature/developer-edition-example` |
| ahead / behind | `0 / 0`（完全同步） |

**工作区（本任务开始前，原样保留）**：

```
 M services/platform-management/.../publication/DatasetPublicationController.java   ← 既有，仅删除一段 Javadoc
?? deploy/dev/e5-01-03-inject.py
?? deploy/dev/e5-01-03-ods-digest.py
?? deploy/dev/e5-01-03-run-services.sh
?? deploy/dev/e5-01-03-start-services.sh
?? deploy/dev/e5-05-acceptance.py
?? deploy/dev/e5-05-start-services.sh
?? docs/acceptance/meituan-order-e2e-manual.md                                      ← 上一任务新增，本任务一并提交
```

> 本任务**未修改**上述任何文件。唯一新增为本文档。

### 1.2 配置注入通道（唯一受支持路径）

| 通道 | 是否支持 | 依据 |
|---|---|---|
| **进程环境变量** | ✅ **唯一受支持** | 所有配置项均为 `${ENV_VAR:default}` 形式 |
| IDEA EnvFile → `.env.active` | ✅ 推荐（九个 Run Configuration 已配置） | `.run/*.run.xml` 的 `net.ashald.envfile` 扩展，`PATH="deploy/environments/.env.active"` |
| `SPRING_CONFIG_ADDITIONAL_LOCATION` 指向的本地 YAML | ✅ 已用于 `identity_api_keys.yaml` | `.env.dev:78` |
| Nacos 配置中心 | ❌ **不支持** | 无 `nacos-config` 依赖、无 `spring.config.import` |
| 数据库 | ❌ 不适用 | 五项配置均非数据库配置项 |
| JVM `-D` 参数 | ⚠️ 技术可行但不推荐 | 会出现在 `ps` 输出中，泄露风险高于环境变量 |

### 1.3 `.env.dev` 与 `.env.dev.example` 的键差异（实测）

`.env.dev.example` 有 **45** 个键，`.env.dev` 只有 **40** 个。**模板里有、实际文件里缺**的 5 个键正是本次要补的：

```
PLATFORM_MANIFEST_REGISTRATION_ENABLED     ← B4
PLATFORM_POC_BOOTSTRAP_ENABLED             ← 非阻塞，但建议一并显式化
WORKER_INGESTION_TOKEN                     ← B2
WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED       ← 非阻塞，但建议一并显式化
WORKER_RUNTIME_RUNNER_ENABLED              ← B3
```

**B1 的两个键在 `.env.dev.example` 里也不存在**（模板缺项），需要新增。
**B3 的 `lease-duration` / `heartbeat-interval` 在两个文件里都不存在**（模板缺项），必须新增。

> 这说明：**不能只靠"从 example 复制"完成恢复**。B1 与 B3 的两个时长参数必须手工补充。

### 1.4 服务与配置的对应关系

| 服务 | 端口 | 承载的阻塞 |
|---|---|---|
| ingestion | 8084 | B1（验签密钥）、B2（服务端令牌） |
| worker-runtime | 8088 | B2（客户端令牌）、B3（runner） |
| platform-management | 8083 | B4（Manifest 登记） |
| identity | 8082 | B5（API Key 凭证表） |
| gateway | 8081 | B5（消费方，需与 identity 同值 `IDENTITY_GATEWAY_TOKEN`，**已配置**） |

---

## 2. B1：Ingestion consumer-secret

| 字段 | 内容 |
|---|---|
| **阻塞编号** | B1 |
| **配置名称** | `ingestion.meituan.consumer-secret`<br>（环境变量：`INGESTION_MEITUAN_CONSUMER_SECRET`）<br>**配套必填**：`ingestion.meituan.request-url`（`INGESTION_MEITUAN_REQUEST_URL`） |
| **所属服务** | `ingestion`（8084） |
| **当前状态** | **未配置**。证据：`.env.dev` 中 `INGESTION_MEITUAN_*` 键数量为 **0**；`.env.dev.example` 中亦为 **0**（模板缺项）；`/actuator/env` 返回 404 无法直读，但代码路径 `MeituanCallbackService` 在 `require-signature=true` 且密钥为空时会记录 `WARN` 并拒绝所有回调 |
| **配置用途** | 计算/校验美团回调的 MD5 签名。缺失时所有回调返回 `{"data":"fail"}`，`failure_code=MEITUAN_SIGNATURE_NOT_CONFIGURED`，原始证据仍留存 |
| **推荐值** | **`consumer-secret`**：48 字符随机十六进制（`openssl rand -hex 24`），仅用于 dev 合成测试<br>**`request-url`**：`http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status`（必须与服务端实际地址**逐字一致**）<br>**`require-signature`**：保持 `true`（**不得**为验收关闭） |
| **生成方式** | 见 §2.1 |
| **注入方式** | 见 §2.2 |
| **生效方式** | **必须重启 ingestion**。密钥在 `MeituanCallbackService` 构造器中被读取并构造 `MeituanSignatureVerifier` 实例，**无热更新机制**（无 `@RefreshScope`、无 Nacos 配置） |
| **验证方法** | 见 §2.3 |
| **注意事项** | ① `request-url` 必须与客户端签名时使用的 URL **逐字相同**（含 scheme、host、端口、路径），否则验签必失败；② 服务端**不信任客户端 `Host` 头**，签名内容完全由配置决定；③ 合成密钥验签成功**不等于**真实美团平台验签成功（证据等级 `SYNTHETIC_TEST`，真实为 `UNVERIFIED`）；④ 代码只对 **form 参数**签名，**不合并 query 参数**；⑤ `consumer_secret` 是否需 URL 编码**未确定**，当前实现按原文拼接不编码 |

### 2.1 生成方式

```bash
# 生成 48 字符十六进制（与 create-local-secrets.sh 的 rand_hex 24 一致）
openssl rand -hex 24

# 或 64 字符 base64（.env.dev.example 对 WORKER_INGESTION_TOKEN 推荐的写法）
openssl rand -base64 48 | tr -d '\n'
```

**不要**使用任何历史脚本中的字面量（如 `deploy/dev/e5-01-03-run-services.sh` 内联的合成密钥）——那是上一批验收的一次性值，且已进入仓库历史，不应继续复用。

### 2.2 注入方式

**推荐：写入 `.env.dev`（已被 `.gitignore` 排除）**

`.gitignore` 第 44 行已排除 `deploy/environments/.env.dev`，因此可直接写入真实值。

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 1) 追加 B1 配置（值从命令替换获得，不落入手工编辑，避免误粘贴到聊天/日志）
{
  echo ""
  echo "# ---------------- 美团回调验签（E5-10 B1） ----------------"
  echo "INGESTION_MEITUAN_CONSUMER_SECRET=$(openssl rand -hex 24)"
  echo "INGESTION_MEITUAN_REQUEST_URL=http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status"
  echo "INGESTION_MEITUAN_REQUIRE_SIGNATURE=true"
} >> deploy/environments/.env.dev

chmod 600 deploy/environments/.env.dev

# 2) 确认写入（只显示键名与长度，不显示值）
grep -oE '^INGESTION_MEITUAN_[A-Z_]+' deploy/environments/.env.dev
awk -F= '/^INGESTION_MEITUAN_CONSUMER_SECRET=/{print "secret length =", length($2)}' deploy/environments/.env.dev
awk -F= '/^INGESTION_MEITUAN_REQUEST_URL=/{print "request-url  =", $2}' deploy/environments/.env.dev
```

**备选：只对当前 shell 生效（不改文件）**

```bash
export INGESTION_MEITUAN_CONSUMER_SECRET="$(openssl rand -hex 24)"
export INGESTION_MEITUAN_REQUEST_URL="http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status"
export INGESTION_MEITUAN_REQUIRE_SIGNATURE=true
```

> 此方式只在 IDEA 从该 shell 启动时有效。IDEA 通常独立于 shell，因此**推荐写入 `.env.dev`**。

### 2.3 验证方法

**重启后**，用一次**故意缺少必填字段**的探针请求（不产生业务数据，只写 1 行原始证据）：

```bash
PROBE="E2E-PROBE-$(date +%s)"

curl -sS --noproxy '*' -m 10 \
  -X POST "http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status" \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  --data-urlencode "order_id=$PROBE"

# 预期响应体：{"data":"fail"}（因为缺 app_id 等必填字段，且本请求无 sig）
```

查询证据表判定结论（需先按手册 §1.4 载入 `q_ing` 等辅助函数）：

```bash
q_ing "SELECT request_uri, signature_status, failure_code
       FROM ingestion_source_raw_callback
       WHERE business_key = '$PROBE'
       ORDER BY received_at DESC LIMIT 1"
```

| `signature_status` | `failure_code` | 结论 |
|---|---|---|
| `REJECTED` | `MEITUAN_SIGNATURE_NOT_CONFIGURED` | **未生效**：密钥仍为空，回查 `.env.dev` 与 EnvFile 加载路径 |
| `REJECTED` | `MEITUAN_SIGNATURE_MISSING` | ✅ **已生效**：密钥已配置（本探针故意不带 `sig`） |
| `REJECTED` | `MEITUAN_FIELD_MISSING:app_id` | 说明 `require-signature=false`，**不符合本清单要求** |

**同时确认 `request-url` 已正确落库**：上一步返回的 `request_uri` 必须**逐字等于** `http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status`。

> **注意**：本探针会新增 1 行 `ingestion_source_raw_callback`，**不会**新增 `ingestion_record`、不会产生 Kafka 消息、不会写 Doris。这是可接受的诊断副作用。

---

## 3. B2：WORKER_INGESTION_TOKEN

| 字段 | 内容 |
|---|---|
| **阻塞编号** | B2 |
| **配置名称** | **两端必须同值**：<br>• 服务端：`ingestion.internal-auth.worker-token`（`WORKER_INGESTION_TOKEN`）<br>• 客户端：`worker-runtime.input.ingestion.service-token`（**同一个** `WORKER_INGESTION_TOKEN`） |
| **所属服务** | `ingestion`（8084，校验方）+ `worker-runtime`（8088，提交方） |
| **当前状态** | **未配置**。证据：`.env.dev` 中 `WORKER_INGESTION_TOKEN` 键数量 **0**；`deploy/compose/secrets/worker_ingestion_token` 文件**不存在**；实测探测返回 `503 AUTHENTICATION_UNAVAILABLE` |
| **配置用途** | Worker 通过 `GET /internal/ingestion/records/{id}/raw-payload` 读取原始报文时的服务身份认证。缺失时 Worker 无法获取原始报文，ODS 任务必然失败（`INGESTION_SERVICE_TOKEN_NOT_CONFIGURED`） |
| **推荐值** | 64 字符随机十六进制（`openssl rand -hex 32`），**两端完全同值** |
| **生成方式** | 见 §3.1 |
| **注入方式** | 见 §3.2 |
| **生效方式** | **必须同时重启 ingestion 与 worker-runtime**。两端令牌均在构造器中读取（`InternalServiceTokenVerifier`、`IngestionRawPayloadResolver`），无热更新 |
| **验证方法** | 见 §3.3 |
| **注意事项** | ① **必须同值**：任一为空或不等都失败；② 与 `IDENTITY_GATEWAY_TOKEN` **严格分离**，不得复用（两者语义与暴露面不同）；③ 服务端只授权服务标识 `worker-runtime`（`InternalServiceAuthentication.WORKER_RUNTIME_SERVICE_ID`），其他标识即使令牌正确也返回 **404**（不是 403，避免资源枚举）；④ 令牌缺失时**不阻止服务启动**，只在受保护请求上拒绝（fail-closed）；⑤ 服务端未配置时返回 **503**，配置了但令牌错返回 **401**，两者不可混淆 |

### 3.1 生成方式

```bash
# 64 字符十六进制（与 create-local-secrets.sh 的 rand_hex 32 一致）
openssl rand -hex 32
```

### 3.2 注入方式

**关键：一次生成，写入一处，两端共用。**

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 生成一次，写入 .env.dev（两端服务都从同一份 EnvFile 读取）
{
  echo ""
  echo "# ---------------- Worker → Ingestion 服务令牌（E5-10 B2） ----------------"
  echo "# ingestion.internal-auth.worker-token 与 worker-runtime.input.ingestion.service-token"
  echo "# 必须完全同值；与 IDENTITY_GATEWAY_TOKEN 严格分离。"
  echo "WORKER_INGESTION_TOKEN=$(openssl rand -hex 32)"
} >> deploy/environments/.env.dev

chmod 600 deploy/environments/.env.dev

# 确认（只显示长度）
awk -F= '/^WORKER_INGESTION_TOKEN=/{print "token length =", length($2)}' deploy/environments/.env.dev
```

**同时建议同步到 secrets 文件**（供 Compose 场景复用，保持两套通道一致）：

```bash
# create-local-secrets.sh 会用 openssl rand -hex 32 生成；此处手工补一份同值文件
umask 077
printf '%s' "$(awk -F= '/^WORKER_INGESTION_TOKEN=/{print $2}' deploy/environments/.env.dev)" \
  > deploy/compose/secrets/worker_ingestion_token
chmod 600 deploy/compose/secrets/worker_ingestion_token
test -s deploy/compose/secrets/worker_ingestion_token && echo "secrets file OK"
```

> `deploy/compose/secrets/` 已被 `.gitignore` 第 56 行排除，不会进入 Git。

### 3.3 验证方法

**重启 ingestion 与 worker-runtime 后**，用只读探测区分三种状态：

```bash
# ① 服务端是否已配置令牌？（不带令牌 → 已配置应返回 401，未配置返回 503）
printf 'server configured? no-token -> %s\n' "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' \
  'http://127.0.0.1:8084/internal/ingestion/records/00000000-0000-0000-0000-000000000000/raw-payload')"

# ② 服务端是否接受正确令牌？（带正确令牌 + 正确服务标识 → 应为 404「资源不存在」，证明已通过认证）
TOKEN="$(awk -F= '/^WORKER_INGESTION_TOKEN=/{print $2}' deploy/environments/.env.dev)"
printf 'correct token     -> %s\n' "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' \
  -H 'X-Service-Id: worker-runtime' -H "X-Service-Token: $TOKEN" \
  'http://127.0.0.1:8084/internal/ingestion/records/00000000-0000-0000-0000-000000000000/raw-payload')"

# ③ 错误令牌应被拒（401）
printf 'wrong token       -> %s\n' "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' \
  -H 'X-Service-Id: worker-runtime' -H 'X-Service-Token: definitely-not-the-token' \
  'http://127.0.0.1:8084/internal/ingestion/records/00000000-0000-0000-0000-000000000000/raw-payload')"

# ④ 正确令牌但错误服务标识应返回 404（授权边界）
printf 'wrong service-id  -> %s\n' "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' \
  -H 'X-Service-Id: not-worker' -H "X-Service-Token: $TOKEN" \
  'http://127.0.0.1:8084/internal/ingestion/records/00000000-0000-0000-0000-000000000000/raw-payload')"

unset TOKEN
```

**预期矩阵**：

| 探测 | 预期 | 含义 |
|---|---|---|
| ① 不带令牌 | **401** | 服务端已配置令牌（若为 503 则**未生效**） |
| ② 正确令牌 + 正确标识 | **404** | 认证通过，仅因记录不存在而 404 ✅ |
| ③ 错误令牌 | **401** | 令牌校验生效 ✅ |
| ④ 正确令牌 + 错误标识 | **404** | 授权边界生效（不泄露资源存在性）✅ |

**端到端确认**（更强，但需要真实执行一次任务）：检查 Worker 侧解析器是否报错：

```bash
# 任务执行后查失败码：出现 INGESTION_SERVICE_TOKEN_NOT_CONFIGURED 说明 Worker 侧令牌仍未生效
q_tc "SELECT task_id, task_type, status,
             (SELECT safe_error_code FROM task_accepted_execution_result r WHERE r.task_id = t.task_id) AS err
      FROM task_instance t
      WHERE task_type = 'MEITUAN_ORDER_OBSERVATION'
      ORDER BY created_at DESC LIMIT 3"
```

| `err` | 含义 |
|---|---|
| `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED` | **Worker 侧未生效** → 检查 worker-runtime 是否重启、是否加载了同一 EnvFile |
| `INGESTION_RAW_PAYLOAD_HTTP_401` | 两端令牌**不同值** |
| `INGESTION_RAW_PAYLOAD_HTTP_503` | 服务端仍认为未配置 → ingestion 未重启 |
| 其它/无错误 | 已通过 ✅ |

---

## 4. B3：Worker Runner

| 字段 | 内容 |
|---|---|
| **阻塞编号** | B3 |
| **配置名称** | `worker-runtime.runner.enabled`（`WORKER_RUNTIME_RUNNER_ENABLED`）<br>**同时必填**：`worker-runtime.runner.lease-duration`（`WORKER_RUNTIME_RUNNER_LEASE_DURATION`）<br>**同时必填**：`worker-runtime.runner.heartbeat-interval`（`WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL`） |
| **所属服务** | `worker-runtime`（8088） |
| **当前状态** | **未启用**。证据：`.env.dev` 中 `WORKER_RUNTIME_RUNNER_ENABLED` 键数量 **0**（默认 `false`）；`WORKER_RUNTIME_RUNNER_LEASE_DURATION` / `HEARTBEAT_INTERVAL` 在两个 env 文件中**均不存在**（模板缺项） |
| **配置用途** | 启动 `WorkerExecutionPollingLoop`，使 Worker 周期性领取 `READY` 状态的 Work Item 并执行。未启用时任务会一直停在 `READY`，永不执行 |
| **推荐值** | `enabled=true`<br>`lease-duration=2m`<br>`heartbeat-interval=20s`<br>其余保持默认：`poll-delay=1000ms`、`max-concurrency=1`、`shutdown-timeout=30s`、`max-claims`（空=不限） |
| **生成方式** | 不涉及密钥 |
| **注入方式** | 见 §4.2 |
| **生效方式** | **必须重启 worker-runtime**。`@ConditionalOnProperty` 是 Bean 装配期条件，运行期无法切换 |
| **验证方法** | 见 §4.3 |
| **注意事项** | ① **fail-closed 设计**：`enabled=true` 时若 `lease-duration` 或 `heartbeat-interval` 为空，应用**启动失败**（`RUNNER_LEASE_DURATION_INVALID`），不是静默降级；② **约束**：`heartbeat-interval` 必须严格小于 `lease-duration`，否则启动失败（`RUNNER_CONFIGURATION_INVALID`）；③ **不要为提高并发随意调整** `max-concurrency`：当前每服务单实例，`1` 已足够；调高会同时增加 Doris 写入并发与 Claim 竞争；④ `max-claims` 为空表示进程生命周期内不限次领取；设为正整数会在达到上限后**停止轮询**（需重启恢复），不适合常规验收 |

### 4.1 参数约束（来自代码，不可违反）

| 约束 | 代码位置 | 后果 |
|---|---|---|
| `lease-duration` 必须非空且 > 0 | `WorkerExecutionPollingLoop` 构造器 `requirePositive` | 空 → `RUNNER_LEASE_DURATION_INVALID`，启动失败 |
| `heartbeat-interval` 必须非空且 > 0 | 同上 | 空 → `RUNNER_HEARTBEAT_INTERVAL_INVALID`，启动失败 |
| `heartbeat-interval < lease-duration` | 同上 `compareTo(...) >= 0` 检查 | 违反 → `RUNNER_CONFIGURATION_INVALID`，启动失败 |
| `max-concurrency` ∈ [1, 256] | 同上 | 越界 → 启动失败 |
| `target-attempt-id` 非空时必须同时给 `target-task-id` | 同上 | 违反 → `RUNNER_TARGET_ATTEMPT_REQUIRES_TASK` |

**2m / 20s 的合理性**：`heartbeat` 每 20s 续租一次，租约 2m 意味着允许 5 次续租失败（约 100s 容忍窗口）。这是 E5-01-03 真实验收使用的组合，已在实际运行中验证。

### 4.2 注入方式

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

{
  echo ""
  echo "# ---------------- Worker Runner（E5-10 B3） ----------------"
  echo "# enabled=true 时 lease-duration 与 heartbeat-interval 为必填（fail-closed）。"
  echo "# 约束：heartbeat-interval 必须严格小于 lease-duration。"
  echo "WORKER_RUNTIME_RUNNER_ENABLED=true"
  echo "WORKER_RUNTIME_RUNNER_LEASE_DURATION=2m"
  echo "WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL=20s"
} >> deploy/environments/.env.dev

chmod 600 deploy/environments/.env.dev

# 确认
grep -E '^WORKER_RUNTIME_RUNNER_' deploy/environments/.env.dev
```

**可选：只领取指定任务**（用于精准验收，避免被历史僵尸 work item 抢占）

```bash
# 注意：设了 target-task-id 后，Worker 只处理该任务；验收完成后必须移除，否则新任务永远不被领取。
# export WORKER_RUNTIME_RUNNER_TARGET_TASK_ID=<具体的 taskId>
```

> **谨慎**：dev 环境存在历史 `RUNNING` 状态的 work item（编制本手册时观察到 1 条，`claim_generation=31`，`lease_until` 已过期）。启用 runner 后，它会先接管这类过期 Claim。这是**预期行为**（租约过期接管），但会让首批执行看起来"在跑旧任务"。若需避免，用 `target-task-id` 限定范围。

### 4.3 验证方法

**重启 worker-runtime 后**：

```bash
# ① 启动日志应包含 polling started（含 runnerId、maxConcurrency、pollDelay）
#    通过 IDEA 控制台或日志文件查看，关键字： "Worker Runner polling started"

# ② 若 enabled=true 但缺少时长参数，服务不会启动 → health 探测失败
curl -s --noproxy '*' -m 3 -o /dev/null -w 'worker-runtime health = %{http_code}\n' \
  http://127.0.0.1:8088/actuator/health
# 预期 200；若 000 说明启动失败，检查日志中的 RUNNER_*_INVALID
```

```bash
# ③ 观察是否有新的 claim 活动（关键判据：claimed_at 应晚于服务启动时间）
q_wr "SELECT work_status, COUNT(*) AS c,
             MAX(claimed_at) AS last_claimed,
             MAX(result_reported_at) AS last_reported
      FROM worker_execution_work_item
      GROUP BY work_status"
```

```bash
# ④ 启用 runner 前后对比：执行一个真实任务后，Work Item 应从 READY 变为 RESULT_REPORTED
q_wr "SELECT work_item_id, task_id, attempt_id, work_status,
             claim_generation, runner_id, claimed_at, lease_until,
             execution_started_at, result_reported_at
      FROM worker_execution_work_item
      WHERE task_id = '<你的 taskId>'"
```

**判定矩阵**：

| 观察 | 结论 |
|---|---|
| `work_status = READY` 且 `claimed_at IS NULL` 超过 2 分钟 | **未生效**：runner 未启用或未重启 |
| `work_status = CLAIMED/RUNNING` 且 `runner_id` 非空 | ✅ 已领取 |
| `work_status = RESULT_REPORTED` 且 `result_reported_at` 非空 | ✅ 已执行并提交结果 |
| `claimed_at` 早于服务启动时间 | 是历史记录，不是本次活动 |

---

## 5. B4：Manifest 登记

| 字段 | 内容 |
|---|---|
| **阻塞编号** | B4 |
| **配置名称** | `platform.publication.manifest-registration.enabled`（`PLATFORM_MANIFEST_REGISTRATION_ENABLED`）<br>**配套**：`platform.publication.manifest-registration.local.root`（`PLATFORM_MANIFEST_ROOT`，**已配置**） |
| **所属服务** | `platform-management`（8083） |
| **当前状态** | **未启用**。证据：`.env.dev` 中该键数量 **0**（默认 `false`）；实测 `GET /internal/write-intents/x/manifest` 与 `/validation` 返回 **404**（已注册路径应返回 405） |
| **配置用途** | 装配 11 个 Bean：`ManifestRegistrationController`、`ManifestRegistrationService`、`OutputManifestParser`、`LocalFileOutputManifestStore`、`LocalFilePhysicalOutputVerifier`、`RoutingPhysicalOutputVerifier`、`RoutingAttemptPhysicalLocatorValidator`、`PhysicalOutputIntegrityValidationRule`、`PhysicalOutputIntegrityV2ValidationRule`、`ValidationRunExecutionController`、`PocValidationRuleSetConfiguration`。未启用时 Manifest 登记与 Validation 接口**根本不存在** |
| **推荐值** | `enabled=true`<br>`local.root=/Users/waynegao/.data-platform/dev`（与 `WORKER_OUTPUT_ROOT` 同值，已配置） |
| **生成方式** | 不涉及密钥 |
| **注入方式** | 见 §5.2 |
| **生效方式** | **必须重启 platform-management**。`@ConditionalOnProperty` 是装配期条件 |
| **验证方法** | 见 §5.3 |
| **注意事项** | ① **不能仅凭接口存在认定已启用**——必须用 §5.3 的 405/404 判别；② **前置依赖**：`platform.doris.enabled=true`（否则 `dorisDataSource` 不存在，Doris locator 校验返回 `DORIS_DATASOURCE_UNAVAILABLE`）；③ **前置依赖**：Task Control 可达（`platform.integrations.task-control.base-url`，默认 `http://127.0.0.1:8087`）；④ **前置依赖**：`PLATFORM_MANIFEST_ROOT` 必须与 `WORKER_OUTPUT_ROOT` 指向**同一目录**，否则 `ManifestNotFoundException`；⑤ 该开关**不产生数据副作用**，重复启停幂等；⑥ 与 `PLATFORM_POC_BOOTSTRAP_ENABLED` **不同**：后者是初始化型（契约已注册完毕，保持 `false` 即可） |

### 5.1 依赖关系（必须同时满足）

| 依赖 | 配置 | 当前状态 | 缺失后果 |
|---|---|---|---|
| Doris 数据源 | `platform.doris.enabled=true`（`DORIS_ENABLED`） | ✅ 已为 `true` | Doris locator 校验 `INDETERMINATE` |
| Doris 连接 | `DORIS_JDBC_URL` / `DORIS_USERNAME` / `DORIS_PASSWORD` | ✅ 已配置 | 同上 |
| Manifest 根目录 | `PLATFORM_MANIFEST_ROOT` | ✅ 已配置为 `~/.data-platform/dev` | 启动失败或 `ManifestNotFoundException` |
| Task Control 可达 | `TASK_CONTROL_BASE_URL` | ✅ 已配置为 `http://127.0.0.1:8087` | `503 TASK_CONTROL_UNAVAILABLE` |
| 契约已发布 | `dataset_read_contract_version.status='PUBLISHED'` | ✅ 四个美团数据集均 PUBLISHED | Write Intent 创建失败 |

> **结论**：B4 的其余前置条件**全部已满足**，只需打开这一个开关。

### 5.2 注入方式

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

{
  echo ""
  echo "# ---------------- Manifest 登记 / Validation（E5-10 B4） ----------------"
  echo "# 运行期能力开关；前置依赖 DORIS_ENABLED=true 与 PLATFORM_MANIFEST_ROOT。"
  echo "PLATFORM_MANIFEST_REGISTRATION_ENABLED=true"
  echo ""
  echo "# 初始化型开关：契约已注册完毕，保持 false 即可（新增数据集时临时开启一次）。"
  echo "PLATFORM_POC_BOOTSTRAP_ENABLED=false"
} >> deploy/environments/.env.dev

chmod 600 deploy/environments/.env.dev

grep -E '^PLATFORM_(MANIFEST_REGISTRATION|POC_BOOTSTRAP)_ENABLED' deploy/environments/.env.dev
```

### 5.3 验证方法

**重启 platform-management 后**，用 GET 请求打"只接受 POST"的路径（**零写入**）：

```bash
for u in \
  "/internal/write-intents" \
  "/internal/write-intents/x/manifest" \
  "/internal/write-intents/x/validation" \
  "/internal/write-intents/x/prepare-publication" \
  "/internal/publications/x/publish"
do
  printf '%-48s %s\n' "$u" "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' "http://127.0.0.1:8083$u")"
done
```

**判定矩阵**：

| 路径 | 启用前（实测） | 启用后（预期） | 含义 |
|---|---|---|---|
| `/internal/write-intents` | 405 | 405 | 始终注册 |
| `/internal/write-intents/x/manifest` | **404** | **405** | ✅ B4 已生效 |
| `/internal/write-intents/x/validation` | **404** | **405** | ✅ B4 已生效 |
| `/internal/write-intents/x/prepare-publication` | 405 | 405 | 始终注册 |
| `/internal/publications/x/publish` | 405 | 405 | 始终注册 |

**只读接口补充验证**（确认契约仍可解析）：

```bash
curl -s --noproxy '*' -m 5 \
  "http://127.0.0.1:8083/internal/datasets/dataset.example.dwd-meituan-order/published-version" \
  | python3 -m json.tool | head -20
```

预期返回当前 Pointer 快照（`pointerRevision=2`，`memberCount=1`）。

> **不要**用"接口存在"作为启用证据：405 才证明 Controller 已装配；404 证明未装配。

---

## 6. B5：Gateway API Key

| 字段 | 内容 |
|---|---|
| **阻塞编号** | B5 |
| **配置名称** | `identity.api-keys[*]`（配置属性列表，**非数据库表**）<br>字段：`key-id` / `caller-id` / `secret-hash` / `enabled` / `expires-at`<br>**配套（已配置）**：`identity.internal-auth.gateway-token` 与 `gateway.auth.gateway-token`（同值 `IDENTITY_GATEWAY_TOKEN`） |
| **所属服务** | `identity`（8082，凭证校验方）+ `gateway`（8081，转发方，**无需改动**） |
| **当前状态** | **两个 keyId 已存在，但明文不可得**。证据：`deploy/compose/secrets/identity_api_keys.yaml` 含 `local-dev-key`（`local-dev-caller`）与 `s3-test-key`（`s3-tester`），均 `enabled: true`、`expires-at: 2027-12-31`；**`secret-hash` 为 SHA-256，不可反推**；生成明文的 `deploy/compose/secrets/identity_api_key.caller` **不存在**（`create-local-secrets.sh` 在 yaml 已存在时会跳过明文写入并打印 "plaintext is not recoverable"） |
| **配置用途** | 业务方经 Gateway 访问 `/api/**` 时的凭证。`X-Api-Key: <keyId>.<secret>` 由 Gateway 转发给 Identity 校验，换取可信 `callerId` |
| **推荐值** | **新增**一个 dev 专用 keyId（不覆盖既有两个）：<br>`key-id: dev-e5-acceptance`<br>`caller-id: e5-acceptance-caller`<br>`secret-hash: <新生成 secret 的 SHA-256>`<br>`enabled: true`<br>`expires-at: 2027-12-31T00:00:00Z` |
| **生成方式** | 见 §6.1 |
| **注入方式** | 见 §6.2 |
| **生效方式** | **必须重启 identity**。凭证在 `ApiKeyCredentialRepositoryInitializer.@PostConstruct` 中一次性建索引，**无 `@RefreshScope`、无定时重载**。**Gateway 无需重启**（它不持有凭证，每次请求实时调用 Identity） |
| **验证方法** | 见 §6.3 |
| **注意事项** | ① **明文只在生成时存在一次**，必须立即保存到受保护文件；② `secret-hash` 是**单轮 SHA-256**（非 bcrypt），因为凭证是高熵随机串而非用户口令；③ `secret` **不得包含 `.`**（`parse` 逻辑以第一个 `.` 分隔，且 secret 内再出现 `.` 会被判为格式非法）；④ `key-id` 与 `caller-id` 必须匹配 `[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}`；⑤ `expires-at` 必须为 ISO-8601 instant；⑥ 该 YAML 通过 `SPRING_CONFIG_ADDITIONAL_LOCATION` 加载，**路径相对仓库根**（IDEA Run Configuration 的 Working Directory）；⑦ **不要**从既有 hash 推测明文（不可行，且属越界） |

### 6.1 生成方式

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 1) 生成 64 字符十六进制 secret（避免 '.'，符合 parse 规则）
SECRET="$(openssl rand -hex 32)"

# 2) 计算 SHA-256（与 ApiKeyCredential.parseSecretHash 要求一致：64 位小写十六进制）
HASH="$(printf '%s' "$SECRET" | openssl dgst -sha256 | awk '{print $NF}')"

# 3) 立即把明文写入受保护文件（deploy/compose/secrets/ 已被 .gitignore 排除）
umask 077
printf '%s' "dev-e5-acceptance.${SECRET}" > deploy/compose/secrets/identity_api_key_e5.caller
chmod 600 deploy/compose/secrets/identity_api_key_e5.caller

# 4) 只打印哈希与明文长度，不打印明文
echo "hash  = $HASH"
echo "plain length = $(wc -c < deploy/compose/secrets/identity_api_key_e5.caller) bytes (含 keyId 前缀)"
unset SECRET
```

> **为什么用 `openssl rand -hex 32`**：十六进制字符集不含 `.`，天然满足"secret 内不得有 `.`"的约束，避免格式解析失败。

### 6.2 注入方式

**方式 A（推荐）：追加到既有 YAML，保留原有两个 keyId**

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 从受保护文件反推哈希，不把明文写进 YAML
CALLER_FILE="deploy/compose/secrets/identity_api_key_e5.caller"
FULL="$(cat "$CALLER_FILE")"          # 形如 dev-e5-acceptance.<secret>
HASH="$(printf '%s' "${FULL#*.}" | openssl dgst -sha256 | awk '{print $NF}')"
unset FULL

# 追加一条（缩进与既有条目一致：2 空格 identity / 2 空格 api-keys / 4 空格 - key-id）
cat >> deploy/compose/secrets/identity_api_keys.yaml <<EOF
    - key-id: dev-e5-acceptance
      caller-id: e5-acceptance-caller
      secret-hash: ${HASH}
      enabled: true
      expires-at: 2027-12-31T00:00:00Z
EOF

unset HASH

# 校验 YAML 结构与条目数（不显示 hash 值）
# 不依赖 PyYAML（本机未安装）：用 grep/awk 做结构化断言
YAML="deploy/compose/secrets/identity_api_keys.yaml"
echo "api-keys count = $(grep -c '^    - key-id:' "$YAML")"
grep -E '^    - key-id:|^      caller-id:|^      enabled:|^      expires-at:' "$YAML"
echo "--- hash 格式校验（每条必须是 64 位小写十六进制）---"
awk '/^      secret-hash:/{h=$2; ok=(length(h)==64 && h ~ /^[0-9a-f]+$/); printf "  hash_len=%d lower_hex=%s\n", length(h), (ok?"true":"FALSE")}' "$YAML"
echo "--- 断言：必须存在 3 条、且保留原有两个 keyId ---"
grep -q '^    - key-id: local-dev-key' "$YAML" && echo "  local-dev-key     present"
grep -q '^    - key-id: s3-test-key'   "$YAML" && echo "  s3-test-key       present"
grep -q '^    - key-id: dev-e5-acceptance' "$YAML" && echo "  dev-e5-acceptance present"
```

**预期输出**：

```
api-keys count = 3
    - key-id: local-dev-key
      caller-id: local-dev-caller
      enabled: true
      expires-at: 2027-12-31T00:00:00Z
    - key-id: s3-test-key
      caller-id: s3-tester
      enabled: true
      expires-at: 2027-12-31T00:00:00Z
    - key-id: dev-e5-acceptance
      caller-id: e5-acceptance-caller
      enabled: true
      expires-at: 2027-12-31T00:00:00Z
--- hash 格式校验（每条必须是 64 位小写十六进制）---
  hash_len=64 lower_hex=true
  hash_len=64 lower_hex=true
  hash_len=64 lower_hex=true
--- 断言：必须存在 3 条、且保留原有两个 keyId ---
  local-dev-key     present
  s3-test-key       present
  dev-e5-acceptance present
```

> **若需要更严格的 YAML 语法校验**，可用仓库已有的 Java 依赖（Jackson YAML 在 classpath 中），但本清单不引入额外工具，避免超出开发测试需要。缩进错误会在 identity 启动时以明确的绑定失败暴露（`ApiKeyCredentialRepositoryInitializer` 在 `@PostConstruct` 中 `rebuild()`，格式错误直接抛异常）。

**方式 B（隔离）：改用独立 YAML，避免改动既有文件**

```bash
# 新建独立文件，仅含新 keyId
CALLER_FILE="deploy/compose/secrets/identity_api_key_e5.caller"
FULL="$(cat "$CALLER_FILE")"
HASH="$(printf '%s' "${FULL#*.}" | openssl dgst -sha256 | awk '{print $NF}')"
unset FULL

umask 077
cat > deploy/compose/secrets/identity_api_keys_e5.yaml <<EOF
identity:
  api-keys:
    - key-id: dev-e5-acceptance
      caller-id: e5-acceptance-caller
      secret-hash: ${HASH}
      enabled: true
      expires-at: 2027-12-31T00:00:00Z
EOF
chmod 600 deploy/compose/secrets/identity_api_keys_e5.yaml
unset HASH

# 然后在 .env.dev 中把 SPRING_CONFIG_ADDITIONAL_LOCATION 指向它（或用逗号追加多个）
# 注意：Spring 的 SPRING_CONFIG_ADDITIONAL_LOCATION 支持逗号分隔多文件
```

> **注意（方式 B 的陷阱）**：`SPRING_CONFIG_ADDITIONAL_LOCATION` 若同时加载两个 YAML，`identity.api-keys` 列表**可能被后者整体覆盖而非合并**（Spring 对 list 属性的绑定语义）。若不希望覆盖既有 keyId，请用**方式 A**。

### 6.3 验证方法

**重启 identity 后**，用生成的明文验证（**不回显、不写日志**）：

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# ① Identity 内部认证接口直连验证（绕过 Gateway）
FULL="$(cat deploy/compose/secrets/identity_api_key_e5.caller)"
GW_TOKEN="$(grep '^IDENTITY_GATEWAY_TOKEN=' deploy/environments/.env.dev | cut -d= -f2-)"

curl -sS --noproxy '*' -m 5 \
  -X POST "http://127.0.0.1:8082/internal/auth/verify" \
  -H 'Content-Type: application/json' \
  -H "X-Gateway-Token: $GW_TOKEN" \
  -d "$(python3 -c 'import json,sys; print(json.dumps({"apiKey": sys.argv[1]}))' "$FULL")" \
  -w '\nHTTP %{http_code}\n'

unset FULL GW_TOKEN
```

**预期**：`HTTP 200`，响应体含 `callerId=e5-acceptance-caller` 与 `keyId=dev-e5-acceptance`。

| 结果 | 含义 |
|---|---|
| `200` + 正确 callerId | ✅ 已生效 |
| `401` | secret 与 hash 不匹配，或 keyId 未加载（identity 未重启） |
| `503` / 连接失败 | identity 未运行 |

```bash
# ② 经 Gateway 的端到端验证（未带 Key 应 401，带 Key 应转发成功）
printf 'no key  -> %s\n' "$(curl -s --noproxy '*' -m 6 -o /dev/null -w '%{http_code}' \
  "http://127.0.0.1:8081/api/datasets/dataset.example.dwd-meituan-order/published-version")"

FULL="$(cat deploy/compose/secrets/identity_api_key_e5.caller)"
printf 'with key-> %s\n' "$(curl -s --noproxy '*' -m 10 -o /dev/null -w '%{http_code}' \
  -H "X-Api-Key: $FULL" \
  "http://127.0.0.1:8081/api/datasets/dataset.example.dwd-meituan-order/published-version")"
unset FULL
```

**预期**：`no key -> 401`，`with key -> 200`。

```bash
# ③ 确认 identity 已加载的 keyId 列表（只读日志，不含 secret）
#    关键字： "Loaded N API key credential(s): [...]"
#    IDEA 控制台查看 identity 日志即可；日志只打印 keyId，不打印 hash 或明文。
```

> **安全提示**：验证完成后可执行 `unset FULL` 清除变量。明文文件 `identity_api_key_e5.caller` 建议保留（供后续验收复用），或验收结束后删除。该文件在 `.gitignore` 覆盖范围内（`deploy/compose/secrets/`）。

---

## 7. 五项配置之间的依赖关系

```
                    ┌─────────────────────────────────────────┐
                    │ B5 identity.api-keys                    │
                    │   （独立；仅影响 Gateway 对外查询）      │
                    └─────────────────────────────────────────┘
                                    │ 无依赖，可独立恢复
                                    ▼
┌──────────────────┐   同值    ┌──────────────────┐
│ B2 ingestion     │◄─────────►│ B2 worker-runtime│
│  worker-token    │  必须相等  │  service-token   │
└──────────────────┘           └──────────────────┘
         │                              │
         │ 验签后才能进入 Ingestion      │ Worker 读原始报文的前提
         ▼                              ▼
┌──────────────────┐           ┌──────────────────┐
│ B1 consumer-     │           │ B3 runner.enabled│
│    secret        │           │  + lease + hb    │
└──────────────────┘           └──────────────────┘
         │                              │
         └──────────┬───────────────────┘
                    ▼
        数据能写入 Doris（ODS/DWD/DIM/DWS）
                    │
                    ▼
┌──────────────────────────────────────────────────┐
│ B4 manifest-registration.enabled                  │
│   前置：platform.doris.enabled=true（已满足）      │
│   前置：PLATFORM_MANIFEST_ROOT（已满足）           │
│   前置：Task Control 可达（已满足）                │
└──────────────────────────────────────────────────┘
                    │
                    ▼
        数据可发布（Manifest → Validation → Publication → Pointer）
                    │
                    ▼
        数据可通过 Data Service 查询
                    │
                    ▼
        （可选）通过 Gateway 查询 ← 需要 B5
```

### 7.1 依赖矩阵

| 配置 | 硬依赖 | 说明 |
|---|---|---|
| B1 | 无 | 独立；但缺失会让链路在第 2 层终止 |
| B2 | **B1**（间接） | 没有 B1 就不会有 `ingestion_record`，也就无从读取原始报文 |
| B3 | **B2** | runner 启用后若令牌缺失，任务会以 `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED` 失败 |
| B4 | **B3**（间接）+ Doris | 没有成功执行结果就没有 Accepted Result，无法创建 Write Intent |
| B5 | 无（但需要已发布数据） | 可独立恢复；缺数据时 Gateway 返回 200 但 `totalRows=0` |

**关键推论**：
- B1 → B2 → B3 → B4 是**串行依赖链**，顺序不能颠倒（颠倒不会报错，但会白跑）。
- B5 **完全独立**，可最先或最后恢复。

---

## 8. 推荐恢复顺序

### 8.1 推荐顺序（按依赖链 + 最小化重启次数）

| 步骤 | 动作 | 重启范围 | 可并行 |
|---|---|---|---|
| **1** | 写入 B1 + B2 到 `.env.dev`（一次编辑，含两个密钥） | — | — |
| **2** | 写入 B3 到 `.env.dev` | — | — |
| **3** | 写入 B4 + `PLATFORM_POC_BOOTSTRAP_ENABLED=false` 到 `.env.dev` | — | — |
| **4** | 生成 B5 secret，追加到 `identity_api_keys.yaml`，保存明文文件 | — | — |
| **5** | **一次性重启全部九个服务** | 全部 | — |
| **6** | 验证 B2（§3.3 四项探测矩阵） | — | 与 7 并行 |
| **7** | 验证 B4（§5.3 五项 405/404 矩阵） | — | 与 6 并行 |
| **8** | 验证 B5（§6.3 三步） | — | 与 6、7 并行 |
| **9** | 验证 B1（§2.3 探针） | — | 需在 6 之后 |
| **10** | 验证 B3（§4.3，需真实任务） | — | 最后 |

**为什么合并重启**：五项配置分布在 4 个服务，且 IDEA 用 Compound Run Configuration（`ALL-services`）统一管理。一次重启比四次更省时，也避免"部分服务已加载新配置、部分未加载"造成的排查混乱。

### 8.2 若必须分步重启（保守做法）

```
identity（B5）→ ingestion（B1+B2 服务端）→ worker-runtime（B2 客户端+B3）→ platform-management（B4）
```

每步重启后立即执行对应验证，确认通过再进入下一步。适合需要精确定位问题的场景。

### 8.3 不要做的事

| 禁止 | 原因 |
|---|---|
| 先启 runner（B3）再配令牌（B2） | 会让任务立即以 `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED` 失败，污染 `task_accepted_execution_result` |
| 关闭 `require-signature` 来"绕过"B1 | 会把"未验证"伪装成"已验证"，违反工程纪律 |
| 调高 `max-concurrency` 以求快 | 单实例无收益，反而增加 Doris 写并发与 Claim 竞争 |
| 设 `max-claims` 为正整数 | 达到上限后**停止轮询**，需再次重启才能继续 |
| 设 `target-task-id` 后忘记移除 | 之后所有新任务都不会被领取 |

---

## 9. 恢复前需要服务所有者确认的事项

| # | 确认项 | 为什么必须确认 | 建议答复形式 |
|---|---|---|---|
| **C1** | 是否授权**重启全部九个服务** | 五项配置全部是装配期/构造期读取，**无法热更新**。重启会中断正在执行的 Claim | "授权在 <时间> 重启 ALL-services" |
| **C2** | 是否授权**生成并写入新的 dev 密钥**（B1 secret、B2 token、B5 API Key） | 涉及密钥生成与本地受保护文件写入 | "授权生成 dev 专用密钥，仅用于本地验收" |
| **C3** | 是否接受 **B5 新增 keyId**（而非复用既有 `local-dev-key`） | 既有明文不可得；复用只能重新生成 hash 并覆盖，会**使原明文失效**（若有其他调用方在用） | "新增 `dev-e5-acceptance`，保留既有两条" |
| **C4** | 是否接受 **B3 启用后接管历史过期 Claim** | dev 存在历史 `RUNNING` work item（`claim_generation=31`，租约已过期）。启用后 Worker 会先接管它 | "接受接管" 或 "用 target-task-id 限定" |
| **C5** | 是否确认 **`request-url` 取值** | 必须与客户端签名 URL 逐字一致；若未来改为经 Gateway/反向代理暴露，需同步变更 | 确认 `http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status` |
| **C6** | 是否确认 **`PLATFORM_POC_BOOTSTRAP_ENABLED` 保持 `false`** | 契约已全部 `PUBLISHED`，无需再跑初始化 | "保持 false" |
| **C7** | 是否确认 **dev Doris 仍为空密码** | `DORIS_PASSWORD` 为空是当前 dev 的既定事实；若已改密码需同步 | 确认或提供新配置方式 |
| **C8** | 是否接受 **`.env.dev` 中保存真实 dev 密钥** | 该文件已被 `.gitignore` 排除（第 44 行），但仍是明文落盘 | "接受（dev 环境，已 gitignore）" |

> **未获得 C1 与 C2 的明确授权前，不得执行本清单的任何注入动作。**

---

## 10. 恢复完成后如何重新执行人工验收手册

恢复并验证五项配置后，按 [美团订单端到端人工验收操作手册](meituan-order-e2e-manual.md) 执行，但**跳过其中已完成的诊断步骤**：

| 手册章节 | 恢复后的处理 |
|---|---|
| §1 环境基线 | **必须重跑**（进程启动时间已变） |
| §3.2 方法 A（零写入探测） | 可跳过（已由本清单 §1.3 覆盖） |
| §3.3 方法 B（探针） | **建议重跑一次**，作为 B1 的最终确认 |
| §3.4 判定矩阵 | 预期结果应变为 `REJECTED / MEITUAN_SIGNATURE_MISSING` |
| §3.6.1 runner 探测 | 预期 `WORKER_RUNTIME_RUNNER_ENABLED` 存在且为 `true` |
| §3.6.2 Manifest 探测 | 预期 `manifest` / `validation` 均返回 **405** |
| §3.7 放行结论 | 五项 ❌ 应全部变为 ✅（B5 见下） |
| §4–§12 | **按原顺序执行** |
| §13 Gateway | 用本清单 §6 生成的新 keyId 执行 |

### 10.1 恢复后的预期放行矩阵

| 前置条件 | 恢复前 | 恢复后预期 |
|---|---|---|
| Ingestion `consumer-secret` | ❌ 未配置 | ✅ 已配置 |
| Ingestion `request-url` | ⚠️ 待确认 | ✅ 与回调 URL 一致 |
| `require-signature` | ✅ `true` | ✅ `true`（不变） |
| `WORKER_INGESTION_TOKEN` | ❌ 未配置 | ✅ 两端同值 |
| Worker Runner | ❌ `false` | ✅ `true` + 2m/20s |
| Manifest 登记 | ❌ `false` | ✅ `true`（405 验证） |
| Gateway API Key | ❌ 明文不可得 | ✅ 新 keyId 明文可用 |

---

## 11. 哪些验证需要真实美团回调，哪些可用本地合成数据

| 验证目标 | 可用本地合成数据 | 需要真实美团回调 | 说明 |
|---|---|---|---|
| B1 验签**机制**是否工作 | ✅ | ❌ | 合成密钥 + 合成报文即可验证"签名计算/校验/拒绝"三条路径 |
| B1 验签**与美团平台一致** | ❌ | ✅ **且仍需真实密钥** | 仓库无真实 `consumer_secret`，等级 `UNVERIFIED`。即使有真实回调也无法验证 |
| B2 服务令牌认证 | ✅ | ❌ | 只涉及平台内部两个服务 |
| B3 Runner 领取与执行 | ✅ | ❌ | 任何来源的任务都可验证 |
| B4 Manifest/Validation/Publication | ✅ | ❌ | 只依赖 Worker 输出与 Doris |
| B5 Gateway 认证 | ✅ | ❌ | 只涉及 Identity/Gateway |
| ODS/DWD/DIM/DWS 数据处理 | ✅ | ❌ | 合成报文覆盖了所有必填字段 |
| **真实报文字段完整性** | ❌ | ✅ | 例如 172 变体、真实 `poiReceiveDetail` 结构 |
| **真实报文编码细节** | ❌ | ✅ | 真实报文对 JSON 字段做两次编码，合成报文只做一次 |
| **真实签名算法一致性** | ❌ | ✅ **且需真实密钥** | 同上，双重不可得 |

### 11.1 本清单所有验证的合成性声明

本清单 §2.3、§3.3、§4.3、§5.3、§6.3 的**全部验证**都只使用：

- 合成订单号（`E2E-PROBE-*`）
- 合成 `app_id` / `app_poi_code`
- 合成密钥（本清单生成）
- 不存在的 UUID（用于探测认证边界）

**因此：全部验证通过 ≠ 真实美团接入已验证。** 真实接入仍需真实 `consumer_secret` 与真实回调样本，当前为 `NOT_AVAILABLE` / `UNVERIFIED`。

---

## 12. 恢复操作风险与回滚

| 操作 | 风险 | 回滚方式 |
|---|---|---|
| 追加 B1/B2/B3/B4 到 `.env.dev` | 值写错导致启动失败 | 编辑 `.env.dev` 删除对应行（`chmod 600` 保持） |
| 启用 B3 runner | 接管历史过期 Claim；`lease-duration` 缺失导致启动失败 | 改回 `WORKER_RUNTIME_RUNNER_ENABLED=false` 并重启 |
| 启用 B4 | 无数据副作用；但若 `PLATFORM_MANIFEST_ROOT` 与 `WORKER_OUTPUT_ROOT` 不一致会报 `ManifestNotFoundException` | 改回 `false` 并重启 |
| 追加 B5 keyId 到 YAML | 若缩进错误导致 YAML 解析失败，**identity 启动失败** | 用 §12.1 ① 的 grep/awk 断言预校验；失败则删除追加的 5 行 |
| 写入 `identity_api_key_e5.caller` | 明文落盘（已 gitignore） | 删除文件；但**该 secret 从此不可恢复**，需重新生成 |
| 覆盖既有 `local-dev-key` 的 hash | 若有其他调用方在用，会立即失效 | **不要覆盖**；用新增 keyId |

### 12.1 强制前置校验（避免启动失败）

在重启前，务必执行：

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# ① YAML 结构与条目校验（不依赖 PyYAML）
YAML="deploy/compose/secrets/identity_api_keys.yaml"
COUNT="$(grep -c '^    - key-id:' "$YAML")"
echo "api-keys count = $COUNT"
[ "$COUNT" -ge 2 ] || { echo "ERROR: lost existing keys (count=$COUNT)"; }
awk '/^      secret-hash:/{h=$2; if(length(h)!=64 || h !~ /^[0-9a-f]+$/) {print "ERROR: bad hash format"; bad=1}} END{if(!bad) print "all hashes 64-char lowercase hex"}' "$YAML"
grep -q '^    - key-id: local-dev-key' "$YAML" && echo "local-dev-key preserved"
grep -q '^    - key-id: s3-test-key'   "$YAML" && echo "s3-test-key preserved"

# ② .env.dev 键重复检查（重复键会让后者覆盖前者，隐蔽）
grep -oE '^[A-Z_]+=' deploy/environments/.env.dev | sort | uniq -d | sed 's/^/DUPLICATE KEY: /' || true
# 预期：无输出

# ③ B3 参数约束预检
LEASE="$(grep '^WORKER_RUNTIME_RUNNER_LEASE_DURATION=' deploy/environments/.env.dev | cut -d= -f2-)"
HB="$(grep '^WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL=' deploy/environments/.env.dev | cut -d= -f2-)"
echo "lease=$LEASE heartbeat=$HB"
case "$LEASE$HB" in
  "") echo "ERROR: both must be non-empty when runner enabled" ;;
  *)  echo "OK (heartbeat must be < lease; verify manually: 20s < 2m)" ;;
esac
unset LEASE HB

# ④ 目录一致性
echo "WORKER_OUTPUT_ROOT        = $(grep '^WORKER_OUTPUT_ROOT=' deploy/environments/.env.dev | cut -d= -f2-)"
echo "PLATFORM_MANIFEST_ROOT    = $(grep '^PLATFORM_MANIFEST_ROOT=' deploy/environments/.env.dev | cut -d= -f2-)"
# 两者必须相同，否则 Manifest 登记会 ManifestNotFoundException
```

---

## 13. 配置项速查表

| 阻塞 | 环境变量 | 服务 | 默认值 | 推荐值 | 读取位置 |
|---|---|---|---|---|---|
| B1 | `INGESTION_MEITUAN_CONSUMER_SECRET` | ingestion | `""`（空） | `openssl rand -hex 24` | `MeituanCallbackService` 构造器 |
| B1 | `INGESTION_MEITUAN_REQUEST_URL` | ingestion | `""`（空） | `http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status` | 同上 |
| B1 | `INGESTION_MEITUAN_REQUIRE_SIGNATURE` | ingestion | `true` | `true`（不变） | 同上 |
| B2 | `WORKER_INGESTION_TOKEN` | ingestion + worker-runtime | `""`（空） | `openssl rand -hex 32`（**两端同值**） | `InternalServiceTokenVerifier` / `IngestionRawPayloadResolver` |
| B3 | `WORKER_RUNTIME_RUNNER_ENABLED` | worker-runtime | `false` | `true` | `WorkerExecutionPollingLoop`（`@ConditionalOnProperty`） |
| B3 | `WORKER_RUNTIME_RUNNER_LEASE_DURATION` | worker-runtime | **无默认（必填）** | `2m` | 同上 |
| B3 | `WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL` | worker-runtime | **无默认（必填）** | `20s` | 同上 |
| B3 | `WORKER_RUNTIME_RUNNER_POLL_DELAY` | worker-runtime | `1000ms` | 保持默认 | 同上 |
| B3 | `WORKER_RUNTIME_RUNNER_MAX_CONCURRENCY` | worker-runtime | `1` | 保持默认 | 同上 |
| B4 | `PLATFORM_MANIFEST_REGISTRATION_ENABLED` | platform-management | `false` | `true` | 11 个 Bean 的 `@ConditionalOnProperty` |
| B4 | `PLATFORM_MANIFEST_ROOT` | platform-management | `/var/lib/data-platform/worker-output` | `~/.data-platform/dev`（**已配置**） | `LocalFileOutputManifestStore` |
| B5 | `identity.api-keys[*]` | identity | `[]`（空列表） | 新增 `dev-e5-acceptance` 条目 | `ApiKeyCredentialRepository`（`@ConfigurationProperties`） |
| B5 | `IDENTITY_GATEWAY_TOKEN` | identity + gateway | `""`（空） | 保持现有值（**已配置**，48 字符） | `InternalAuthenticationController` / `CallerAuthenticationClient` |

---

## 14. 未确认事项

| # | 事项 | 状态 | 说明 |
|---|---|---|---|
| U1 | `consumer_secret` 是否需 URL 编码 | **待确认** | 官方条文未明确；当前实现按原文拼接不编码。若真实平台要求编码，验签会失败 |
| U2 | query 参数是否参与签名 | **待确认** | 官方条文提到 query + form；当前实现只用 form |
| U3 | 真实美团 `consumer_secret` | **NOT_AVAILABLE** | 仓库无合法真实密钥 |
| U4 | dev Doris 密码策略 | **待确认** | 当前为空密码（`root` + 空）；若已变更需同步 |
| U5 | 既有 `local-dev-key` / `s3-test-key` 是否有其他调用方在用 | **待确认** | 决定能否安全覆盖 hash（本清单建议不覆盖，改为新增） |
| U6 | `.env.dev` 中 `SPRING_CONFIG_ADDITIONAL_LOCATION` 是否支持多文件逗号分隔 | **待确认（方式 B 相关）** | Spring Boot 支持逗号分隔，但 `identity.api-keys` 列表的合并/覆盖语义未在本工程验证 |
| U7 | dev 是否存在其他历史 `RUNNING` work item | **待确认** | 编制时观察到 1 条；启用 runner 前建议再查一次（§4.3 ③） |

---

## 15. 变更记录

| 日期 | 变更 | 依据 |
|---|---|---|
| 2026-12-24 | 首版。基于 `b85761f` 的代码与 dev 配置实测编制 | 本文件 §1–§14 |

### 15.1 维护触发条件

| 变化 | 需更新章节 |
|---|---|
| 配置键名或默认值变化 | §13 全表 + 对应 B 小节 |
| `@ConditionalOnProperty` 门控条件变化 | B3、B4 |
| 新增 Nacos 配置中心支持 | §1.2（当前明确"不支持"） |
| `identity.api-keys` 改为数据库存储 | §0.2、§6 |
| 新增/删除服务 | §1.4、§7 |
| Doris 认证方式变化 | §5.1、§14 U4 |
