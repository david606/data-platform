# F1-06I — 重新签发本地测试 API Key 并完成认证链路验收

> **文档性质**：阶段执行记录（派生材料，非权威设计）
> **范围**：仅本地开发环境的 Identity 测试凭证 `local-dev-key` 重新签发与认证链路验收
> **关联权威文档**：[`docs/development/idea-local-startup-guide.md`](../../development/idea-local-startup-guide.md)、[`deploy/compose/.env.example`](../../../deploy/compose/.env.example)
> **前序记录**：[F1-06G-execution-report.md](F1-06G-execution-report.md)、[F1-06H-01-secret-discovery-report.md](F1-06H-01-secret-discovery-report.md)
> **执行时间**：2026-12-20 21:34–21:38 (UTC+8)
> **维护责任**：本记录为一次性验收证据，不再更新；后续轮次应新建记录并链接本文。

## 摘要

F1-06H-01 已确认 `local-dev-key` 的明文 secret 在本地不可恢复（仅存 SHA-256 哈希）。本轮在用户明确授权下重新签发该凭证，并完成 **Gateway → Identity → Gateway → Platform Management** 的真实认证转发验收。

**一句话结论**：认证链路**完整打通**。Identity 认证成功计数从 **0 → 2**（直接证据），Gateway 返回的 `published-version` 响应与直连 PM 的响应**逐字节完全一致**，且用一个「有效凭证 + PM 独有错误码」的对照请求证明响应**确实由 Platform Management 产生**。

---

## 1. Git 基线及工作区保护

### 1.1 基线（执行前）

| 项目 | 值 |
|---|---|
| 分支 | `feature/data-service-doris-reader` ✅ 符合要求 |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` |
| 工作区变更 | 10 个已跟踪文件修改 + 6 项未跟踪 |

### 1.2 基线（执行后）

| 项目 | 执行前 | 执行后 | 结论 |
|---|---|---|---|
| 分支 | `feature/data-service-doris-reader` | `feature/data-service-doris-reader` | **未改变** |
| HEAD | `67ba644c...` | `67ba644c...` | **未改变** |
| `git status` 条目数 | 16 | 16 | **完全一致** |

**未跟踪/已修改内容全部保留**：`.gitignore`、`.run/.env.local.example`、`deploy/compose/.env.example`、`deploy/compose/compose.infrastructure.yaml`、`deploy/compose/create-local-secrets.sh`、`deploy/environments/.env.local.example`、`services/pipeline/.../application.yml`、`services/task-control/...` 三处、`.env.local.example`、`docs/investigation/developer-edition/`、`scripts/`、`IngestionSourceRouteContract.java` 及两个测试文件。

**未执行任何 `git reset` / `clean` / `stash` / `checkout`**；未提交、未推送。

---

## 2. `.env` 保存位置、权限与 Git 忽略验证

| 核验项 | 方法 | 结果 |
|---|---|---|
| 文件路径 | — | `deploy/compose/.env` |
| 是否被 Git 忽略 | `git check-ignore -v deploy/compose/.env` | ✅ `.gitignore:40:.env` 命中 |
| 是否已被 Git 跟踪 | `git ls-files --error-unmatch` | ✅ 未跟踪（`did not match any file(s)`） |
| 文件权限（执行前） | `stat -f %OLp` | `600` |
| 文件权限（执行后） | `stat -f %OLp` | ✅ `600` |
| 大小变化 | — | 1494 B → 1672 B（+178 B，即新增的注释与变量行） |

### 2.1 项目 `.env` 约定核验

- `deploy/compose/.env` 是**已存在的本地覆盖文件**，含 Nacos、MySQL、Kafka、各库密码等 18 个变量。
- `deploy/compose/.env.example` 明确标注该文件为「Local non-secret overrides only」，且已被 `.env.local` 方案取代，但**仍被现有脚本引用**，因此保留原位置。
- 采用 `KEY=VALUE` 单行、无引号、无空格的既有格式，**与文件内其余变量完全一致**，未引入新格式。

---

## 3. 凭证更新结果

> 本节仅记录 key ID 与结构性结论，**不含明文 secret，也不含完整或部分 SHA-256**。

| 项目 | 值 |
|---|---|
| 目标 key ID | `local-dev-key` |
| caller-id | `local-dev-caller`（**未改动**） |
| enabled | `true`（**未改动**） |
| expires-at | `2027-12-31T00:00:00Z`（**未改动**） |
| secret 长度 | 64 位小写十六进制 = 256 bit |
| 随机源 | 操作系统 CSPRNG（Python `secrets.token_hex(32)` → `/dev/urandom`） |
| 保存位置 | `deploy/compose/.env` 变量 `LOCAL_DEV_API_KEY_SECRET` |
| 变量定义次数 | **恰好 1 次**（追加在文件末尾） |

### 3.1 生成与写入方式

生成过程由本地脚本 `/tmp/f106i-issue-key.py` 在**内存中**完成，脚本执行后已删除。安全措施：

- secret **从未**作为命令行参数出现（`argv` 中无明文）；
- secret **从未**写入临时文件；
- 脚本**只输出**布尔/计数类确认（`secret_generated_bits=256`、`env_mode=600` 等），不输出值；
- `.env` 与 YAML 均以**原子替换**方式写入（`mkstemp` + `chmod 600` + `os.replace`），避免中间态残留；
- 写入前后各保留一份 0600 备份，核验通过后**已删除**。

### 3.2 `.env` 变更内容（脱敏）

唯一变更是文件末尾追加 3 行：

```text
<空行>
# F1-06I: local test credential for keyId=local-dev-key (secret only, never the hash).
LOCAL_DEV_API_KEY_SECRET=<64 位十六进制，不记录>
```

**原有 1494 字节内容为逐字节前缀**（`PREFIX_BYTE_IDENTICAL=YES`），18 个既有变量顺序、取值完全未变。

### 3.3 `s3-test-key` 保持不变

| 核验项 | 结果 |
|---|---|
| `s3-test-key` 块逐字节一致 | ✅ `byte-identical block` |
| 该块整体摘要（执行前/后） | ✅ 一致 `ca001d56...cca8`（此为**块摘要**，非 secret 哈希） |
| `s3-test-key` 的 `secret-hash` 是否被读取/输出 | ❌ 从未输出 |

---

## 4. Identity 重启及健康状态

### 4.1 启动方式（沿用原方式，未改变）

九个服务均由 `/tmp/f106b-launch.sh <service>` 在**独立 Terminal.app 窗口**中前台运行（`./mvnw -pl services/<svc> spring-boot:run`），该方式为 F1-06B 建立，本轮**未改变**。

Identity 的凭证加载机制（沿用，未改动）：

- `SPRING_CONFIG_ADDITIONAL_LOCATION=file:<repo>/deploy/compose/secrets/identity_api_keys.yaml`
- 绑定到 `@ConfigurationProperties(prefix="identity")` 的 `List<KeyDefinition> apiKeys`
- 启动时由 `ApiKeyCredentialRepository.rebuild()` 建索引并打印 keyId 列表（**不打印哈希**）

### 4.2 重启前后对照

| 项目 | 重启前 | 重启后 |
|---|---|---|
| PID | `38523` | `62521` |
| 健康检查 | `200` `{"status":"UP"}` | `200` `{"status":"UP"}`（重启后 1 秒恢复） |
| 启动耗时 | — | `Started Application in 1.428 seconds` |

**重启操作**：`kill -TERM 38523` → 等待 14 秒优雅退出 → 通过 `osascript` 在 Terminal.app 新窗口执行同一 launcher。

### 4.3 重启日志（脱敏）

```text
2026-12-20T21:37:05.923  INFO 62521 --- [identity] [main] Application : The following 1 profile is active: "local"
2026-12-20T21:37:06.511  INFO 62521 --- [identity] [main] ApiKeyCredentialRepository : Loaded 2 API key credential(s): [local-dev-key, s3-test-key]
2026-12-20T21:37:06.713  INFO 62521 --- [identity] [main] TomcatWebServer : Tomcat started on port 8082 (http)
2026-12-20T21:37:07.119  INFO 62521 --- [identity] [main] Application : Started Application in 1.428 seconds
```

**关键证据**：`Loaded 2 API key credential(s): [local-dev-key, s3-test-key]` — 证明重启后确实加载了新的凭证表，且 key 数量与预期一致（未新增第二把测试密钥）。

### 4.4 未受影响的服务

其余八个服务 PID **全部未变**（见 §7），未重启、未重建、未清理容器。

---

## 5. 认证成功计数变化

计数取自 Identity 进程日志中 `InternalAuthenticationController` 的两类记录。

### 5.1 重启前（旧进程 38523）

| 计数 | 值 |
|---|---|
| `API key verification succeeded` | **0** |
| `API key verification failed` | 4 |

> 旧进程**从未成功认证过**，这与 F1-06G 记录一致，因此任何一条 succeeded 都是明确的新增证据。

### 5.2 重启后（新进程 62521）

| 时间 | 事件 | 触发请求 |
|---|---|---|
| 基线（重启完成） | succeeded=0, failed=0 | — |
| `21:37:35.294` | **succeeded=1** | Gateway → `/api/datasets/dataset.poc.orders/published-version`（真实凭证） |
| `21:37:51.808` | **succeeded=2** | Gateway → `/api/datasets/dataset.f106i.control/published-version`（对照请求） |
| `21:37:56.212` | failed=1 | Gateway → 无 Key / 伪造 Key 回归验证 |

**计数变化**：`succeeded 0 → 2`，`failed 0 → 1`。

### 5.3 成功日志原文（仅 keyId / callerId）

```text
2026-12-20T21:37:35.294  INFO 62521 --- [identity] [nio-8082-exec-5] InternalAuthenticationController : API key verification succeeded: keyId=local-dev-key, callerId=local-dev-caller
```

**直接证据**：Identity 确认 `local-dev-key` 通过校验，并解析出 `callerId=local-dev-caller`。日志中**不含** secret 或哈希（已扫描确认）。

---

## 6. Gateway → PM 转发证据及证据等级

### 6.1 验收请求

| 项目 | 值 |
|---|---|
| 外部路径 | `GET http://127.0.0.1:8081/api/datasets/dataset.poc.orders/published-version` |
| 凭证传递 | `X-Api-Key: local-dev-key.<secret>`，由本地脚本从 `.env` 读入内存 |
| curl 调用方式 | `curl --config -`（配置经 **stdin** 传入，secret 不进 argv、不进 shell history、不落临时文件） |
| 是否使用 `-v` | ❌ 未使用 |
| 是否输出请求头 | ❌ 未输出 |
| HTTP 状态 | **200** |

### 6.2 证据链（分四级）

| # | 证据 | 类型 | 说明 |
|---|---|---|---|
| E1 | Gateway 返回 **200**（而非 401/503） | 间接 | 证明认证过滤器放行；单独不足以证明转发 |
| E2 | Identity `succeeded` 计数 **0 → 1**，且日志含 `keyId=local-dev-key` | **直接** | 证明凭证被 Identity 真实校验通过 |
| E3 | Gateway 响应与**直连 PM** 响应 `payload_identical=True`（17 个字段全等） | **直接** | 证明响应体与 PM 权威读取结果完全一致 |
| E4 | 对照请求：有效凭证 + 不存在的数据集 → **404 `{"code":"DATASET_NOT_PUBLISHED", ...}`** | **直接** | 见 §6.3，证明响应由 PM 产生 |

### 6.3 关键判别性证据（E4）

PM 的 `PublishedDatasetVersionController` 对未发布数据集返回 `DATASET_NOT_PUBLISHED`。该错误码在 Gateway 源码中**完全不存在**：

```text
grep -rn "DATASET_NOT_PUBLISHED" services/gateway/src/  →  NONE_IN_GATEWAY
```

对照实验：

| 请求 | 状态 | 响应体 |
|---|---|---|
| 经 Gateway（有效凭证）`dataset.f106i.control` | **404** | `{"code":"DATASET_NOT_PUBLISHED","message":"Dataset has no committed Published Version: dataset.f106i.control"}` |
| 直连 PM（无凭证）`dataset.f106i.control` | **404** | **完全相同** |

**结论**：该响应体只能由 Platform Management 的 `PublishedDatasetVersionResolver` 产生。由于它经由 `:8081`（Gateway）发出且需要认证，可确定请求**确实被 Gateway 认证后转发至 PM**。同时 Identity 计数在此时刻再次 +1（1 → 2），证明这是**第二次独立的认证成功**。

### 6.4 业务响应摘要（200 响应）

| 字段 | 值 |
|---|---|
| `datasetId` | `dataset.poc.orders` |
| `datasetVersion` | `intent-df2055113edbadde33370e27efb5e449` |
| `pointerRevision` | `1` |
| `publicationId` | `publication-df2055113edbadde33370e27efb5e449` |
| `manifestId` | `67874b7f0e3f0de40d154c6894c98190` |
| `manifestSchemaVersion` | `2` |
| `contractId` / `contractVersion` | `poc.worker-output` / `v1` |
| `schemaVersion` | `worker-output-v1` |
| `memberCount` | `1` |
| `members[].objectKey` | `["output.json"]` |
| 响应字段总数 | 17 |

与 F1-06C 记录的 `pointer_revision=1` **一致**，数据未被本轮操作改变。

### 6.5 PM 请求级日志的局限（如实说明）

Platform Management **没有请求级日志**：

- `platform-management` 日志在三次请求前后**行数不变**（基线 69 行，请求后仍 69 行）；
- `publication/pointer/*.java` 中**无任何 `log.info`/`log.debug`**。

因此 **E4 是本轮唯一能证明「响应来源是 PM」的强证据**，其强度来自「PM 独有错误码 + Gateway 无此码 + 直连 PM 响应逐字节相同」三者交叉，而非 PM 的日志。**不将 Gateway 返回 200 单独视为转发成功证据**（E1 已明确降级为间接证据）。

### 6.6 认证机制回归验证（证明未关闭认证）

| 请求 | 状态 | 预期 |
|---|---|---|
| 无 `X-Api-Key` | **401** | ✅ 拒绝 |
| `X-Api-Key: bogus-key.bogus-secret` | **401** | ✅ 拒绝，Identity `failed` +1 |
| 真实凭证 | **200** | ✅ 放行 |

认证**未被削弱**：缺失与伪造凭证均被拒，且失败计数同步增长。

---

## 7. 九个服务最终状态

### 7.1 健康检查

| 端口 | 服务 | 状态 |
|---|---|---|
| 8081 | gateway | `200` |
| 8082 | identity | `200` |
| 8083 | platform-management | `200` |
| 8084 | worker-runtime | `200` |
| 8085 | pipeline | `200` |
| 8086 | scheduler | `200` |
| 8087 | task-control | `200` |
| 8088 | ingestion | `200` |
| 8089 | data-service | `200` |

**九个服务全部 200**。

### 7.2 PID 对照

| 服务 | 执行前 PID | 执行后 PID | 是否重启 |
|---|---|---|---|
| gateway | 41831 | 41831 | 否 |
| **identity** | **38523** | **62521** | **是（本轮唯一）** |
| platform-management | 39697 | 39697 | 否 |
| ingestion | 40014 | 40014 | 否 |
| worker-runtime | 40648 | 40648 | 否 |
| task-control | 40319 | 40319 | 否 |
| data-service | 41014 | 41014 | 否 |
| pipeline | 39209 | 39209 | 否 |
| scheduler | 38924 | 38924 | 否 |

**仅 Identity 被重启**，其余八个 PID 未变。

---

## 8. 修改文件清单

| 文件 | 变更 | Git 可见 |
|---|---|---|
| `deploy/compose/.env` | 末尾追加 `LOCAL_DEV_API_KEY_SECRET`（+注释），权限 600 | ❌ 被 `.gitignore:40` 忽略 |
| `deploy/compose/secrets/identity_api_keys.yaml` | 仅更新 `local-dev-key` 的 `secret-hash`，其余字段与 `s3-test-key` 未动 | ❌ 被 `.gitignore:61` 忽略 |
| `docs/investigation/developer-edition/F1-06I-execution-report.md` | 本报告（新增） | ✅ 未跟踪（位于已未跟踪目录） |

### 8.1 临时产物（不在仓库内，已清理敏感项）

| 路径 | 用途 | 状态 |
|---|---|---|
| `/tmp/f106i-issue-key.py` | 生成并写入凭证 | **已删除**（含生成逻辑） |
| `/tmp/f106i-backup/`（.env 与 YAML 副本） | 变更前备份 | **已删除** |
| `/tmp/f106i-verify-config.py` | 配置核验 | 保留（不含凭证） |
| `/tmp/f106i-call-gateway.py` | 认证请求脚本（运行时读 `.env`） | 保留（不含凭证） |
| `/tmp/f106i-control.py` | 对照请求脚本 | 保留（不含凭证） |
| `/tmp/f106i-identity-before.log` | 旧进程日志副本 | 保留（已扫描无凭证） |

### 8.2 泄漏扫描结果

| 扫描对象 | 明文 secret | 完整 SHA-256 |
|---|---|---|
| `f106b-identity.log` | False | False |
| `f106b-gateway.log` | False | False |
| `f106b-platform-management.log` | False | False |
| `f106i-identity-before.log` | False | False |
| `f106i-gateway-response.json` / `f106i-pm-direct.json` | False | False |
| **635 个 Git 已跟踪文件** | **NONE** | — |
| `~/.zsh_history` / `~/.bash_history` | False | False |

**secret 在全仓库已跟踪文件中出现次数：0**。

---

## 9. 未完成项及阻塞原因

**无阻塞项。** 六项最终结论全部 PASS。

需要如实标注的**局限**（不影响结论，但不应被忽略）：

| # | 局限 | 影响 |
|---|---|---|
| L1 | Platform Management **无请求级日志**，无法从 PM 侧直接观测到该请求 | 转发证据依赖「PM 独有错误码 + 直连响应逐字节一致」的交叉推断，而非 PM 日志；已在 §6.5 明确降级说明 |
| L2 | 本轮仅验证 `published-version`（GET 只读）一条路由 | `ingestion`、`data-service` 等其它路由的认证转发**本轮未验证** |
| L3 | 未在 Compose 容器环境验证 | 本轮为宿主机 `spring-boot:run` 环境；容器路径下 `SPRING_CONFIG_ADDITIONAL_LOCATION` 指向 `/run/secrets/identity/api-keys.yaml`，**未验证** |
| L4 | `s3-test-key` 的明文仍不可恢复 | 按边界要求**未触碰**；该 key 未来若需使用需另行授权签发 |
| L5 | `.env` 中 `LOCAL_DEV_API_KEY_SECRET` 为明文 | 这是用户明确要求的保存方式（0600 + Git 忽略）；若日后轮换，旧值会失效但不会被自动清理 |

---

## 10. 最终结论

| 结论项 | 判定 | 证据 |
|---|---|---|
| **SECRET_GENERATED** | **PASS** | 由 OS CSPRNG 生成 256 bit（`secrets.token_hex(32)`），脚本确认 `secret_generated_bits=256` 且匹配 `[0-9a-f]{64}`；全程内存操作，未进 argv/临时文件 |
| **SECRET_STORED_SECURELY** | **PASS** | 存于 `deploy/compose/.env`，`git check-ignore` 命中 `.gitignore:40`，权限 `600`，变量恰好定义 1 次，原 1494 字节为逐字节前缀；635 个已跟踪文件与 shell history 扫描均为 0 命中 |
| **IDENTITY_CREDENTIAL_UPDATED** | **PASS** | `identity_api_keys.yaml` 中 `local-dev-key` 的 `secret-hash` 已更新且与 `.env` secret 的 SHA-256 相等（`yaml_hash_matches_env_secret` PASS）；`caller-id`/`enabled`/`expires-at` 与 `s3-test-key` 逐字节未变 |
| **IDENTITY_RELOADED** | **PASS** | PID `38523` → `62521`；重启后日志 `Loaded 2 API key credential(s): [local-dev-key, s3-test-key]`；健康检查 `200 UP`；其余八个服务 PID 未变 |
| **GATEWAY_AUTHENTICATION_VERIFIED** | **PASS** | Identity `succeeded` **0 → 2**，日志 `keyId=local-dev-key, callerId=local-dev-caller`（直接证据）；同时无 Key / 伪造 Key 仍返回 401 且 `failed` +1，证明认证未被关闭 |
| **GATEWAY_TO_PM_FORWARDING_VERIFIED** | **PASS** | Gateway 200 响应与直连 PM 响应 `payload_identical=True`（17 字段全等）；对照请求返回 **PM 独有** `DATASET_NOT_PUBLISHED`（Gateway 源码中不存在该码，直连 PM 响应逐字节相同） |

---

## 附录：可复核命令（不含任何凭证）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# --- Git 基线 ---
git branch --show-current                    # feature/data-service-doris-reader
git rev-parse HEAD                           # 67ba644c1c37fa968dec22472f14dd37a7ba46bf
git status --porcelain=v1 | wc -l            # 16

# --- .env 保护 ---
git check-ignore -v deploy/compose/.env      # .gitignore:40:.env
stat -f "%OLp" deploy/compose/.env           # 600
grep -c '^LOCAL_DEV_API_KEY_SECRET=' deploy/compose/.env   # 1

# --- YAML 结构 ---
ruby -ryaml -e 'd=YAML.load_file("deploy/compose/secrets/identity_api_keys.yaml"); puts d["identity"]["api-keys"].map{|k| k["key-id"]}.inspect'
# ["local-dev-key", "s3-test-key"]

# --- 配置一致性（不输出值） ---
python3 /tmp/f106i-verify-config.py          # SUMMARY: ALL CHECKS PASSED

# --- Identity 健康与凭证加载 ---
curl -s http://127.0.0.1:8082/actuator/health          # {"status":"UP"}
grep 'Loaded .* API key credential' /tmp/f106b-identity.log

# --- 认证计数 ---
grep -c 'API key verification succeeded' /tmp/f106b-identity.log   # 2
grep -c 'API key verification failed'    /tmp/f106b-identity.log   # 1

# --- 真实认证（secret 经 stdin 传入，不进 argv） ---
python3 /tmp/f106i-call-gateway.py           # http_status=200
python3 /tmp/f106i-control.py                # control_http_status=404 (PM 独有错误码)

# --- 认证未被削弱 ---
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8081/api/datasets/dataset.poc.orders/published-version   # 401
curl -s -o /dev/null -w '%{http_code}\n' -H 'X-Api-Key: bogus-key.bogus-secret' \
     http://127.0.0.1:8081/api/datasets/dataset.poc.orders/published-version                                        # 401

# --- 九服务健康 ---
for p in 8081 8082 8083 8084 8085 8086 8087 8088 8089; do
  printf "%s:" "$p"; curl -s -o /dev/null -w '%{http_code} ' "http://127.0.0.1:$p/actuator/health"; done; echo
```

> 说明：`curl` 请求中出现的 `bogus-key.bogus-secret` 是**故意构造的无效值**，不是真实凭证。
