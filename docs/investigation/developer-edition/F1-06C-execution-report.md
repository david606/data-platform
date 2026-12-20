# F1-06C 执行报告：Gateway 认证成功后的只读转发验证

> **文档类型**：阶段执行记录（**派生材料**，非权威设计）。
> **最终结论**：**BLOCKED — EXISTING_API_KEY_SECRET_UNAVAILABLE**。在第三节密钥安全检查处按任务要求停止，未执行任何认证后转发请求。
> **后续进展（同日）**：已获授权采用「钥匙串注入」方案（方案 A），但截至本报告定稿，`dp-identity-api-key` 条目仍未创建，阻塞未解除。详见 §7.2。
> **依据**：[F1-06B 执行报告](F1-06B-execution-report.md)、[F1-04 宿主机启动计划](F1-04-host-start-plan.md)。
> **关联权威文档**：`services/gateway/src/main/resources/application.yml`（路由与认证契约）、`services/identity/src/main/resources/application.yml`（API Key 配置）、`deploy/compose/secrets/`（密钥载体）。本报告不重新定义任何契约。

---

## 0. 结论摘要

| 项 | 结果 |
|---|---|
| **最终判定** | **BLOCKED** |
| 停止位置 | **第三节（密钥安全检查）**，按任务指令未进入第四节 |
| 基线核验 | 通过（分支、HEAD、九服务、三容器、Nacos 全部与 F1-06B 一致） |
| 已有明文 secret 是否可取得 | **否** |
| 是否生成/修改密钥 | **否** |
| 是否发送认证后请求 | **否**（NOT RUN） |
| 仓库变更 | **仅新增本报告**，未提交、未推送 |

**一句话结论**：现有安全来源中只有 `local-dev-key` 的 SHA-256 哈希，明文从未被持久化，且原生成随机数为 256 位 CSPRNG（不可逆）。按任务第三节要求，立即停止并报告 `BLOCKED — EXISTING_API_KEY_SECRET_UNAVAILABLE`，未生成新密钥、未修改 `secrets/`。

---

## 1. 执行前基线核验

### 1.1 Git 状态

| 项 | 执行前 | 执行后 | 变化 |
|---|---|---|---|
| 分支 | `feature/data-service-doris-reader` | 同 | **无** |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` | 同 | **无** |
| 暂存区 | 空 | 空 | **无** |
| `M` | 10 | 10 | **无** |
| `??`（`-uall`） | 26 | **27** | **+1（本报告）** |

分支要求满足：当前为 `feature/data-service-doris-reader`，**未切换**到已废弃的 `feature/developer-edition`。

**Git 写操作：零。** 未执行 `add` / `commit` / `push` / `reset` / `stash` / `checkout` / `clean`。原有 10 个 `M` 与 26 个 `??` 完整保留。

### 1.2 九个服务运行状态（实测，非假设）

| 服务 | 端口 | PID（实测） | Health | 与 F1-06B 基线 |
|---|---|---|---|---|
| Identity | 8082 | 38523 | 200 | **SAME** |
| Scheduler | 8086 | 38924 | 200 | **SAME** |
| Pipeline | 8085 | 39209 | 200 | **SAME** |
| Platform Management | 8083 | 39697 | 200 | **SAME** |
| Ingestion | 8084 | 40014 | 200 | **SAME** |
| Task Control | 8087 | 40319 | 200 | **SAME** |
| Worker Runtime | 8088 | 40648 | 200 | **SAME** |
| Data Service | 8089 | 41014 | 200 | **SAME** |
| Gateway | 8081 | 41831 | 200 | **SAME** |

九个 `/actuator/health` 全部 HTTP 200。**九个 PID 与 F1-06B 完全一致，无重启、无替换。**

### 1.3 基础设施状态

| 项 | 结果 | 与 F1-06B 基线 |
|---|---|---|
| MySQL 容器 | `476c1caaf75b…` running | **ID 未变** |
| Kafka 容器 | `2c47d21f48c1…` running | **ID 未变** |
| Nacos 容器 | `e333a5dbaaa8…` running | **ID 未变** |
| Docker Volume 总数 | 24 | **未变（24 → 24）** |

### 1.4 Nacos 注册状态

`count=9`；九个服务实例均为 `192.168.0.190:80xx` 且 `healthy=true`，**`172.18.x` 零匹配**。与 F1-06B 基线一致。

---

## 2. 密钥来源检查结论

> 本节**不含任何明文 secret**。所有检查均只读取文件名、路径、权限、字段结构与长度特征。

### 2.1 逐项检查结果

| # | 检查项 | 方法 | 结果 |
|---|---|---|---|
| 1 | 当前 Shell 是否已有明文 secret | `env` 过滤 `api_key/apikey/identity/secret`（仅名称） | **无匹配变量** |
| 2 | Shell 启动文件是否导出 | grep `~/.zshrc` `~/.zprofile` `~/.zshenv` `~/.bash_profile` `~/.bashrc` | **零引用** `local-dev-key` |
| 3 | 项目权威注入入口 | `scripts/dev/env.sh` + `scripts/dev/lib/dev-env.sh` | 入口为 `<repo>/.env.local`（`DP_ENV_FILE`），**该文件不存在** |
| 4 | 是否存在已配置本地密钥来源 | 检查 `deploy/environments/.env.local` | **存在但无 API Key 变量**（仅 Doris 五项 + `SPRING_PROFILES_ACTIVE`） |
| 5 | Compose 环境文件 | `deploy/compose/.env`（600，1494 B） | **无 `IDENTITY_API_KEYS_YAML`**，仅有 DB 口令与 Nacos/Kafka 参数 |
| 6 | 密钥文件本体 | `deploy/compose/secrets/identity_api_keys.yaml` | **仅 SHA-256 哈希**（见 2.2） |
| 7 | macOS Keychain | `security dump-keychain` 按服务名过滤 | **无 data-platform / identity / api-key 条目** |
| 8 | 仓库内密钥管理器集成 | grep `security find-generic-password` / `op read` / `pass show` | **无任何集成** |
| 9 | Git 历史是否曾跟踪 `.env.local` | `git log --all --full-history -- .env.local` | **从未跟踪** |
| 10 | 备份文件 | `.env.local.bak` / `~` / `.save` / `.env.bak` | **均不存在** |

### 2.2 `identity_api_keys.yaml` 结构（非敏感字段）

文件权限 `-rw------- waynegao:staff`，423 字节，修改时间 `2026-12-19 21:30:04`。

| 字段 | 值 |
|---|---|
| `key-id`（第 1 组） | `local-dev-key` |
| `caller-id` | `local-dev-caller` |
| `secret-hash` | `<已脱敏>` — 64 位小写十六进制（SHA-256 形态） |
| `enabled` | `true` |
| `expires-at` | `2027-12-31T00:00:00Z` |
| `key-id`（第 2 组） | `s3-test-key` |
| `caller-id` | `s3-tester` |
| `secret-hash` | `<已脱敏>` — 64 位小写十六进制（SHA-256 形态） |
| `enabled` | `true` |
| `expires-at` | `2027-12-31T00:00:00Z` |

**文件中不存在任何明文 secret 字段**，也无注释形式残留。

### 2.3 明文不可恢复的技术依据（为什么不能"想办法取回来"）

| 依据 | 证据 |
|---|---|
| 存储设计只存哈希 | `ApiKeyCredential` 注释：存储的只有 `secretHash`（SHA-256 十六进制），**不保存明文**；`ApiKeyCredentialRepository` 注释：明文仅由平台在发放时保存 |
| 校验方式为单向摘要比对 | `InternalAuthenticationController` 使用 `MessageDigest.isEqual`；`ApiKeyCredential.nSecret()` 对提交明文做 `SHA-256` 摘要后比较 |
| 原文为 256 位 CSPRNG | `scripts/dev/secrets-gen.sh` 以 `dp_rand_hex 32` 生成；`dev-env.sh` 实现为 `openssl rand -hex 32`（回退 `/dev/urandom`） |
| 生成脚本自身承认明文已丢失 | `secrets-gen.sh` 注释：*"No `.env.local`, so the plaintext behind the stored hash is gone."*，此时只能 **re-issue**（重新签发）而非恢复 |

**结论**：明文为 32 字节密码学安全随机数，仅以 SHA-256 单轮摘要形式留存。**该摘要不可逆**，符合任务"不得尝试反推、不得猜测/破解/枚举"的约束前提——即便尝试也不可行。

### 2.4 Identity 运行实例实际加载的配置

F1-06B 的 launcher（`/tmp/f106b-launch.sh`）通过：

```
SPRING_CONFIG_ADDITIONAL_LOCATION=file:<repo>/deploy/compose/secrets/identity_api_keys.yaml
```

把**仅含哈希**的 YAML 挂载进 Identity。因此运行中的 Identity 只持有哈希，**进程环境变量中不存在明文 API Key**（`ps eww -p 38523` 无可导出的 `IDENTITY_*` / `API_*` 变量）。

### 2.5 旁证：从未有过一次认证成功

| 指标 | 值 |
|---|---|
| `/tmp/f106b-identity.log` 中 `API key verification` 行数 | 3 |
| 其中 `API key verification succeeded` 行数 | **0** |

自九服务启动至今，Identity **从未记录过一次认证成功**。这与"明文从未在宿主机可用"的判断完全吻合，也说明 F1-06B 报告的 NOT RUN 结论是准确的。

### 2.6 泄漏面自查（确认本轮未产生新的泄漏）

| 位置 | 是否含明文凭证（`<keyId>.<secret>` 完整形态） |
|---|---|
| `~/.zsh_history` | **0 匹配** |
| `~/.bash_history` | **0 匹配** |
| Agent 终端记录文件 | **0 匹配** |
| 本报告 | **0**（仅出现 key-id，不含 secret） |

**本轮未向命令行参数、Shell 历史、日志、报告或 Git 文件写入任何明文。**

---

## 3. 停止判定

按任务第三节最后一段：

> 如果无法从现有安全来源取得明文 secret，立即停止，报告：BLOCKED — EXISTING_API_KEY_SECRET_UNAVAILABLE。不得因此生成新密钥或修改 secrets/。

判定成立，理由：

1. 权威注入入口 `<repo>/.env.local` **不存在**；
2. 现存 `.env.local`（`deploy/environments/`）**不含** `IDENTITY_API_KEYS_YAML`；
3. `secrets/identity_api_keys.yaml` **只存哈希**；
4. 明文由 256 位 CSPRNG 生成，SHA-256 摘要**不可逆**；
5. Shell 环境、Shell 启动文件、macOS Keychain、Git 历史、备份文件**均无明文**；
6. 生成新密钥属明令禁止事项，`secrets/` 亦不得修改。

**因此未执行第四节任何操作。**

---

## 4. 第四节完成情况：NOT RUN

> 以下内容为**只读静态核实**（为后续授权解除后可直接执行而做的准备），**不代表已执行验证**。

### 4.1 已静态确认的请求契约（未发起请求）

| 项 | 结论 | 证据位置 |
|---|---|---|
| 请求头名称 | `X-Api-Key` | `CallerAuthentication.API_KEY_HEADER`，见 `CallerAuthenticationFilter` |
| 凭证格式 | `<keyId>.<secret>` | `ApiKeyAuthenticationService` 按分隔符拆分 keyId 与 secret |
| Gateway 认证入口 | `GATEWAY_IDENTITY_VERIFY_URL` → `http://127.0.0.1:8082/internal/auth/verify` | launcher 显式导出；Gateway `application.yml` `gateway.auth.identity-verify-url` |
| 认证失败语义 | 缺 key → 401；Identity 不可达 → 503 `AUTHENTICATION_UNAVAILABLE` | `CallerAuthenticationFilter` |

### 4.2 候选只读 GET 接口（已确认无写入副作用，但未调用）

Gateway 路由已登记两条 Platform Management 只读路由：

| 路由 | 谓词 | 重写目标 |
|---|---|---|
| `dataset-published-version` | `Path=/api/datasets/*/published-version`，`Method=GET` | `/internal/datasets/{datasetId}/published-version` |
| `dataset-read-contract` | `Path=/api/datasets/*/read-contract`，`Method=GET` | `/internal/datasets/{datasetId}/read-contract` |

**首选验证目标：`GET /api/datasets/{datasetId}/published-version`**

只读性质依据（代码级）：

| 依据 | 证据 |
|---|---|
| Controller 仅声明 `@GetMapping` | `PublishedDatasetVersionController` 无任何 `@PostMapping` / `@PutMapping` / `@DeleteMapping` |
| 事务显式只读 | `PublishedDatasetVersionResolver`：`readTransaction.setReadOnly(true)`，隔离级别 `REPEATABLE_READ` |
| 仅执行 `SELECT` | 两条语句均为 `SELECT`（`dataset_published_pointer` / `dataset_manifest_object`），无 `INSERT`/`UPDATE`/`DELETE` |
| 不触碰 Doris | 类注释明确"不读取 Doris、不返回任意 SQL" |
| 不自动修复状态 | 类注释明确"不因缺失/异常状态自动修复 Pointer"；异常路径只抛 404 / 409 |
| 无任务/配置副作用 | 不调用 Task Control、不写配置、不创建任务 |

> 备选 `read-contract` 需额外四个必填查询参数（`contractId`、`contractVersion`、`schemaVersion`、`contractDigest`），取数成本高于 `published-version`，故列为备选。

### 4.3 NOT RUN 清单

| 项 | 状态 | 原因 |
|---|---|---|
| 安全注入 API Key 并发起 Gateway 请求 | **NOT RUN** | 明文不可取得 |
| Identity 认证成功日志取证 | **NOT RUN** | 无凭证，无法触发成功路径 |
| Gateway 实际后端路由证据 | **NOT RUN** | 同上 |
| Platform Management 收到请求证据 | **NOT RUN** | 同上 |
| HTTP 状态码与响应摘要 | **NOT RUN** | 同上 |
| 数据库无写入证明（运行时侧） | **NOT RUN** | 同上；已由代码只读事务静态确认 |

---

## 5. 验收标准对照

| 验收项 | 通过条件 | 本轮结果 |
|---|---|---|
| API Key 来源 | 来自已有安全来源 | **FAIL** — 现有来源只有哈希，无明文 |
| Identity | 认证成功 | **NOT RUN** |
| Gateway | 实际完成后端路由 | **NOT RUN** |
| Platform Management | 实际收到请求 | **NOT RUN** |
| HTTP 响应 | 返回符合接口契约的响应 | **NOT RUN** |
| 数据安全 | 无数据库写入及业务副作用 | **NOT VERIFIED（运行时）**；接口只读性质已由代码静态确认 |
| 密钥安全 | 明文未进入日志/报告/命令历史/Git | **PASS** — 本轮全程未产生明文 |

**整体判定：BLOCKED**（首项即不满足，后续项无执行前提）。

---

## 6. 变更声明

| 类别 | 是否变更 | 证据 |
|---|---|---|
| Java 代码 | **否** | `M`=10 未变 |
| 配置 / `application*.yml` | **否** | 同上 |
| 启动脚本 | **否** | 未创建、未修改 launcher |
| `.env` / `.env.local` | **否** | 未创建、未修改任何 env 文件 |
| `secrets/` | **否** | 未生成、未轮换、未修改 |
| 数据库 | **否** | 本轮未发起任何业务请求，未连接写入 |
| Docker 容器 / 卷 | **否** | 三容器 ID 未变；卷 24 → 24；未操作 |
| 服务进程 | **否** | 九 PID 全程 `SAME`，未停止、未重启 |
| Git 提交 / 推送 | **否** | HEAD 未变；零写操作 |
| 工作区既有修改 | **否** | 10 `M` + 26 `??` 原样保留，未清理 |

**唯一写入的仓库文件**：

```
docs/investigation/developer-edition/F1-06C-execution-report.md   （新增）
```

**未新增任何临时文件。**

---

## 7. 解除阻塞的两种授权路径

> 二者均需明确授权，本任务**未执行**其中任何一种。

| 方案 | 操作 | 影响 | 风险 |
|---|---|---|---|
| **A（推荐）** | 由密钥持有人把现有 `local-dev-key` 明文以环境变量注入当前会话（不落盘、不入历史） | 零文件变更，可立即完成第四节全部验证 | 需持有人在场；明文仅在进程内存中短暂存在 |
| **B** | 授权重新签发一组本地开发 API Key 并写入 `secrets/identity_api_keys.yaml` | 修改密钥文件，会使既有客户端凭证失效 | 属"生成/修改密钥"，与本次禁令冲突，须单独批准 |

> 说明：`secrets-gen.sh` 的既有行为在"无 `.env.local`"时会 **re-issue**（重新签发）并打印新明文。该路径会修改 `secrets/`，**本次明确未触发**。

### 7.1 方案 A 的会话继承限制（实测）

执行中发现一个必须记录的事实：**Agent 的 Shell 是独立会话**（PID 47127），并非用户终端 shell 的子进程。因此用户在自己终端 `export` 的变量**不会**传播到 Agent 会话。

实测证据：

| 检查 | 结果 |
|---|---|
| 全环境变量名扫描（`api`/`key`/`identity`/`secret`/`token`） | 仅 5 个无关变量（`CURSOR_API_ENDPOINT`、`GIT_CONFIG_KEY_0` 等） |
| 对候选变量做 SHA-256 比对（不打印值） | **0 命中** |
| macOS Keychain 条目扫描 | **无** `dp-*` / `data-platform` / `identity` / `api-key` 条目 |

因此方案 A 需要改用一个 Agent 会话可读取、且不经过命令行参数 / Shell 历史 / 仓库的载体。

### 7.2 实际采用的注入载体与当前状态

经确认采用 **钥匙串** 作为载体（`curl --config -` 已实测支持，凭证可走 stdin 不进命令行）：

```bash
# 由密钥持有人在本人终端执行；-w 不带值会交互式提示，明文不进命令行与历史
security add-generic-password -s dp-identity-api-key -a local-dev-key -U -w
```

| 项 | 状态 |
|---|---|
| `curl --config -` 从 stdin 读取配置 | **已验证可用**（curl 8.7.1） |
| `dp-identity-api-key` / `local-dev-key` 条目 | **截至定稿仍为 ABSENT**（累计轮询约 3 分钟） |
| 明文是否进入命令行/历史/仓库 | **否**（本方案设计上即不经过这些面） |

**阻塞未解除，第四节仍未执行。**

### 7.3 第四节一旦解锁的执行与取证方案（已就绪，未执行）

| 侧 | 可用证据 | 强度 |
|---|---|---|
| Identity | `API key verification succeeded: keyId=local-dev-key, callerId=local-dev-caller` 计数 0 → 1 | **直接**（当前计数为 0，可精确对照） |
| Gateway | 无请求级日志（仅拒绝路径记录）。以「不再返回 401」+ 逐跳对照 + 响应体归属 PM 为证 | **间接** |
| Platform Management | **无任何请求级 `log.*`**；actuator 仅暴露 `health,info`，`/actuator/metrics` 返回 **404**。只能以 MySQL 只读连接数增量 + 响应体与库内快照逐字段一致为证 | **间接** |

**必须诚实标注的限制**：PM 侧**无法取得直接请求日志**。要让 PM 产生请求日志需修改代码，属本轮禁止事项。因此"PM 实际收到请求"只能以间接证据呈现，不会仅凭 HTTP 200 判定完整转发成功。

已确认可用的只读测试数据（MySQL 只读查询所得）：

| datasetId | pointer_revision | 预期响应 |
|---|---|---|
| `dataset.poc.ods-orders` | 1 | 200 + 快照 |
| `dataset.poc.ods-orders-v2` | 1 | 200 + 快照 |
| `dataset.poc.orders` | 1 | 200 + 快照 |
| `manifest-registration-smoke-test` | 0 | 404 `DATASET_NOT_PUBLISHED`（负例） |


---

## 8. 可复核命令清单（全部只读）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# --- Git 基线 ---
git branch --show-current                     # feature/data-service-doris-reader
git rev-parse HEAD                            # 67ba644c...
git status --porcelain -uall | grep -c '^??'  # 26（执行前）

# --- 九服务健康与 PID ---
for p in 8081 8082 8083 8084 8085 8086 8087 8088 8089; do
  printf '%-6s ' $p
  curl -s -o /dev/null -w 'health=%{http_code}\n' "http://127.0.0.1:$p/actuator/health"
done
lsof -nP -iTCP:8081-8089 -sTCP:LISTEN

# --- 基础设施 ---
docker inspect data-platform-mysql-1 data-platform-kafka-1 data-platform-nacos-1 \
  --format '{{.Name}} {{.Id}} {{.State.Status}}'
docker volume ls -q | wc -l                   # 24

# --- Nacos ---
curl -s "http://127.0.0.1:8848/nacos/v1/ns/service/list?pageNo=1&pageSize=50"   # count=9

# --- 密钥来源检查（不含明文） ---
ls -la .env.local                             # 不存在
ls -la deploy/environments/.env.local         # 存在，但无 API Key 变量
env | grep -iE 'api_key|apikey|identity'      # 无输出
security dump-keychain | grep -iE 'data-?platform|identity|api-?key'   # 无匹配
git log --all --full-history -- .env.local    # 无历史

# --- 密钥文件结构（只输出长度/类型，不输出值） ---
stat -f '%Sp %Su:%Sg %z' deploy/compose/secrets/identity_api_keys.yaml
# 字段仅为 key-id / caller-id / secret-hash(64hex) / enabled / expires-at

# --- 明文不可逆的技术依据 ---
grep -n 'dp_rand_hex 32' scripts/dev/secrets-gen.sh          # 256 位随机
grep -n 'openssl rand -hex' scripts/dev/lib/dev-env.sh       # CSPRNG 实现
grep -n 'plaintext behind the stored hash is gone' scripts/dev/secrets-gen.sh

# --- 从未认证成功的旁证 ---
grep -c 'API key verification' /tmp/f106b-identity.log           # 3
grep -c 'API key verification succeeded' /tmp/f106b-identity.log # 0

# --- 接口只读性质（代码级） ---
grep -n 'setReadOnly(true)' services/platform-management/src/main/java/com/mtx/dataplatform/platformmanagement/publication/pointer/PublishedDatasetVersionResolver.java
grep -n '@GetMapping' services/platform-management/src/main/java/com/mtx/dataplatform/platformmanagement/publication/pointer/PublishedDatasetVersionController.java
```

---

## 9. 最终结论

### **BLOCKED — EXISTING_API_KEY_SECRET_UNAVAILABLE**

**依据**：

1. **基线全部成立**：分支 `feature/data-service-doris-reader`、HEAD `67ba644c`、九服务 200 且 PID 与 F1-06B 完全一致、三容器 ID 未变、卷 24、Nacos `count=9` 全 `healthy`。
2. **权威注入入口缺失**：`DP_ENV_FILE` 指向 `<repo>/.env.local`，该文件不存在；现存 `deploy/environments/.env.local` 只含 Doris 配置。
3. **密钥文件只存哈希**：`identity_api_keys.yaml` 两组凭证均仅有 `secret-hash`（64 位十六进制），无明文字段。
4. **明文不可逆**：原文为 `dp_rand_hex 32`（256 位 CSPRNG），仅保留 SHA-256 单轮摘要；生成脚本自身注释即声明"the plaintext behind the stored hash is gone"。
5. **无其他安全来源**：Shell 环境、Shell 启动文件、macOS Keychain、Compose `.env`、Git 历史、备份文件均无明文。
6. **旁证吻合**：Identity 日志中认证成功计数为 **0**，自启动至今从未有过成功认证。
7. **按令停止**：未生成新密钥、未修改 `secrets/`、未发起任何认证后请求，第四节全部为 NOT RUN。

**本轮零副作用**：九服务未重启、容器与卷未操作、数据库未写入、Git 零写操作、工作区既有 10 `M` + 26 `??` 完整保留，唯一新增为本报告。

---

**九个服务保持运行，未执行任何业务写入或 POC。未修改代码、配置、密钥或数据库。未提交或推送。等待密钥授权后再继续 F1-06C 第四节，不自动进入 F1-07。**
