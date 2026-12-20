# F1-02B1：统一本地配置与密钥入口

| 属性 | 值 |
|---|---|
| 文档类型 | 调查与实施记录（非权威，默认不加载） |
| 任务 | F1-02B1 统一本地配置与密钥入口 |
| 日期 | 2026-12-20 |
| 结论 | **PARTIAL**（代码与配置入口完成并通过验证；Windows/PowerShell 未执行验证） |
| 基线 Commit | `ce85d0f27127d55b12f631d1c6a91bc5ba7ba96c` |
| 前置 | [F1-02A 密钥与配置盘点](F1-02A-secret-and-config-inventory.md)、[F0 差距评估](F0-developer-edition-gap-assessment.md) |

> **本文不含任何真实密钥值。** 所有密码、Token、哈希仅以变量名、文件路径、字节长度或截断哈希前缀出现。
> 证据分级：**【实证】**=本轮实际命令输出；**【推断】**=依据代码/框架行为推导；**【未验证】**=本轮不具备验证条件。

---

## 1. 执行前 Git 基线

### 1.1 核验结果【实证】

| 项 | 值 | 与预期 |
|---|---|---|
| 分支 | `feature/developer-edition` | ✅ 一致 |
| HEAD | `ce85d0f27127d55b12f631d1c6a91bc5ba7ba96c` | ✅ 与报告基线一致 |
| upstream | `origin/feature/developer-edition`，0 ahead / 0 behind | ✅ 一致 |

### 1.2 执行前工作区【实证】

```
 M services/task-control/.../ingestion/IngestionRecordAcceptedService.java
 M services/task-control/.../ingestion/IngestionSourceRouteValidator.java
 M services/task-control/.../ingestion/IngestionSourceRoutes.java
?? docs/investigation/developer-edition/F0-developer-edition-gap-assessment.md
?? services/task-control/.../ingestion/IngestionSourceRouteContract.java
?? services/task-control/.../ingestion/IngestionSourceRouteCiContractTest.java
?? services/task-control/.../ingestion/IngestionSourceRouteContractTest.java
```

**Ingestion 改动基线**：`3 files changed, 44 insertions(+), 26 deletions(-)` + 3 个未跟踪文件。
本轮**未暂存、未提交、未修改、未清理**这些文件；执行后 diff stat 完全一致（见 §8.9）。

### 1.3 执行前的实际现状（F1-02A 结论复核）

| 项 | 执行前状态【实证】 |
|---|---|
| `deploy/compose/secrets/` 目录权限 | **`drwxr-xr-x`（755）**，与脚本 `chmod 700` 意图不符 |
| 密钥文件权限 | 混杂：多数 `0600`、`ingestion_db_password` `0444`、`nacos-server.env` `0644` |
| `pipeline_db_password` | 存在但 **23 字节**（非 `openssl rand -hex 24` 的 48 字符产物，疑手工设置） |
| `platform_management_db_password` | **27 字节**（同上，疑手工设置） |
| `nacos_username` / `nacos_password` | **0 字节** |
| `platform.doris.datasource.password` | **0 字节** |
| `identity_api_keys.yaml` | 含 **2 个** key：`local-dev-key` 与 **`s3-test-key`**（测试凭证混入运行密钥库） |
| `.env.local` | **不存在** |
| `deploy/compose/.env` | 存在，含真实密码；**无 `PIPELINE_DB_PASSWORD`** |
| `.env.local.example` | **不存在**，且被 `.gitignore:41` 的 `.env.*` 规则忽略 |

---

## 2. 当前配置入口和密钥加载方式（执行前）

### 2.1 三条互不相通的路径【实证】

| 路径 | 配置来源 | 密钥来源 | 问题 |
|---|---|---|---|
| 容器（Compose） | `deploy/compose/.env`（Compose 默认发现的 `.env`） | `secrets/` → configtree | `.env` 缺 `PIPELINE_DB_PASSWORD` → `docker compose config` **直接失败** |
| 宿主机（IDEA） | 各服务 `application.yml` | 登录 shell `export` 7 个变量 | 无脚本、无模板执行机制、`pipeline` 变量名不同 |
| 宿主机（CLI） | 同上 | 同上 | **无任何启动脚本** |

### 2.2 执行前缺陷复现【实证】

```
$ docker compose -f deploy/compose/compose.infrastructure.yaml config --quiet
error while interpolating services.mysql.environment.PIPELINE_DB_PASSWORD:
required variable PIPELINE_DB_PASSWORD is missing a value: PIPELINE_DB_PASSWORD is required
```

这确认了 F0/F1-02A 记录的 P0-02：**干净环境无法启动基础设施**。

---

## 3. 修改文件清单及修改原因

### 3.1 新增

| 文件 | 职责 | 原因 |
|---|---|---|
| `.env.local.example` | 仓库根目录唯一配置入口模板 | 决策 1/3：提供完整变量清单与安全示例，不含真实值 |
| `scripts/dev/lib/dev-env.sh` | 共享库：路径、白名单、解析、密钥读写、输出 | 避免 4 个脚本各写一套逻辑 |
| `scripts/dev/secrets-gen.sh` | 密钥与 `.env.local` 生成（幂等 + `--force`） | 4.2 / 4.3 |
| `scripts/dev/config-check.sh` | 配置完整性检查 | 4.4 |
| `scripts/dev/env.sh` | `source` 后导出 `.env.local` | 决策 4：Shell 脚本负责加载 |
| `scripts/dev/compose.sh` | 显式 `--env-file .env.local` 包装 Compose | 4.1 注意项：Compose 不会自动发现 `.env.local` |
| `scripts/dev/secrets-gen.ps1` | Windows 原生等价实现 | 决策 6 |
| `scripts/dev/config-check.ps1` | Windows 原生等价实现 | 决策 6 |
| `scripts/dev/env.ps1` | Windows 原生等价实现（dot-source） | 决策 6 |
| `scripts/dev/compose.ps1` | Windows 原生等价实现 | 决策 6 |

### 3.2 修改

| 文件 | 改动 | 原因 |
|---|---|---|
| `deploy/compose/create-local-secrets.sh` | 由"每次重新生成全部"改为**委托** `secrets-gen.sh` 的兼容包装 | 4.3 幂等要求；同时避免出现第二套实现 |
| `.gitignore` | 新增 `!.env.local.example` 例外 | 否则模板被 `.env.*` 规则吞掉，无法共享 |
| `deploy/compose/.env.example` | 标注为**已取代**，指向 `.env.local` | 4.1「不能让旧配置继续成为另一套独立配置源」 |
| `deploy/environments/.env.local.example` | 同上，移除硬编码 `192.168.0.198` | 决策 8 |
| `.run/.env.local.example` | 同上；`SPRING_DATASOURCE_PASSWORD` → `PIPELINE_DB_PASSWORD` | 决策 7 |

### 3.3 明确未修改（本轮禁止范围）

九服务 `application.yml`、Profile、Gateway/Task Control 的容器 DNS 默认值、`/var/lib` 路径、Doris Compose 与 Schema、Scheduler、CI、POC 链路、Ingestion 代码 —— **均未触碰**。

---

## 4. `.env.local` 变量清单

### 4.1 分类【实证】

| 类别 | 变量 | 必需 | 消费者 |
|---|---|---|---|
| 基础设施 | `MYSQL_ROOT_PASSWORD` | 是（Compose） | MySQL 初始化 + healthcheck |
| 基础设施 | `KAFKA_CLUSTER_ID` | 是（Compose） | Kafka KRaft |
| 基础设施 | `NACOS_AUTH_ENABLE` / `NACOS_NAMESPACE` | 否 | Nacos 容器 |
| 服务公共 | `SPRING_PROFILES_ACTIVE` | 否 | 九服务 |
| 服务公共 | `NACOS_DISCOVERY_ENABLED` / `NACOS_SERVER_ADDR` | 否 | 九服务 |
| 服务公共 | `KAFKA_BOOTSTRAP_SERVERS` | 否 | Ingestion / Task Control / Worker |
| 服务公共 | `NACOS_USERNAME` / `NACOS_PASSWORD` | 否（仅开认证时） | 九服务 |
| 数据库密码 | `PLATFORM_MANAGEMENT_DB_PASSWORD` | **是** | Platform Management |
| 数据库密码 | `INGESTION_DB_PASSWORD` | **是** | Ingestion |
| 数据库密码 | `PIPELINE_DB_PASSWORD` | **是** | Pipeline（决策 7：统一名称） |
| 数据库密码 | `TASK_CONTROL_DB_PASSWORD` | **是** | Task Control |
| 数据库密码 | `WORKER_RUNTIME_DB_PASSWORD` | **是** | Worker Runtime |
| 数据库密码 | `DATA_SERVICE_DB_PASSWORD` | **是** | Data Service |
| 认证 | `IDENTITY_GATEWAY_TOKEN` | **是** | Gateway + Identity（必须同值） |
| 认证 | `IDENTITY_API_KEYS_YAML` | 否 | 本地 API Key（`<keyId>.<secret>`） |
| Doris | `DORIS_ENABLED` / `DORIS_JDBC_URL` / `DORIS_USERNAME` / `DORIS_PASSWORD` / `DORIS_CONNECTION_TIMEOUT` | 否 | PM / Worker / DS |

**必需变量 7 个**（`DP_REQUIRED_VARS`）：6 个 DB 密码 + `IDENTITY_GATEWAY_TOKEN`。

### 4.2 敏感 / 非敏感区分

- **敏感**：上述 6 个 DB 密码、`MYSQL_ROOT_PASSWORD`、`IDENTITY_GATEWAY_TOKEN`、`IDENTITY_API_KEYS_YAML`（含明文 secret）、`NACOS_PASSWORD`、`DORIS_PASSWORD`。
- **非敏感**：端口、地址、开关、`SPRING_PROFILES_ACTIVE`、`KAFKA_CLUSTER_ID`、`NACOS_NAMESPACE`。
- 二者**同文件**，因此整份 `.env.local` 按密钥对待：`0600`，且被 Git 忽略。

### 4.3 白名单机制【实证】

只有 `DP_ALLOWED_VARS` 中的名字会从 `.env.local` 导出；其他键会被忽略并告警。这防止一行误写静默覆盖无关环境变量。

---

## 5. 密钥生成与幂等机制

### 5.1 生成清单【实证】

`secrets-gen.sh` 生成 **13 个文件**：

| 文件 | 内容 | 长度 |
|---|---|---|
| `mysql_root_password` | 随机 hex | 48 |
| `ingestion_db_password` | 随机 hex | 48 |
| `pipeline_db_password` | 随机 hex | 48 |
| `task_control_db_password` | 随机 hex | 48 |
| `worker_runtime_db_password` | 随机 hex | 48 |
| `platform_management_db_password` | 随机 hex | 48 |
| `data_service_db_password` | 随机 hex | 48 |
| `nacos_password` | 随机 hex | 48 |
| `nacos_username` | 固定 `local_nacos` | 11 |
| `nacos-server.env` | 3 个 Nacos 密钥 | 232 |
| `identity_gateway_token` | 随机 hex | 48 |
| `identity_api_keys.yaml` | **仅** `local-dev-key` + SHA-256 哈希 | 226 |
| `platform.doris.datasource.password` | **空**（本地 Doris root 无密码，按设计） | 0 |

> 补齐了 F1-02A 记录的 3 个缺口：`pipeline_db_password`、`identity_gateway_token`、`identity_api_keys.yaml`。
> **测试凭证未混入**：生成的文件只含 `local-dev-key` / `local-dev-caller`，`s3-test-key` 不再写入运行密钥库。

### 5.2 幂等规则【实证】

| 情况 | 行为 |
|---|---|
| 文件存在且内容非空白 | **保留**（`kept`） |
| 文件不存在 | 生成（`created`） |
| 文件存在但为空/仅空白 | 视为无效，生成并告警 `Replacing unusable (empty) secret` |
| 传 `--force` | 全部重新生成（`regenerated`），并输出数据卷警告 |

**「有效」的判定**：`dp_value_is_valid` 在 `trim` 后非空。仅含空格或换行的文件不算有效，避免半写文件被当作成功结果。

### 5.3 原子写入

`dp_write_secret_file` 先写同目录临时文件、`chmod`、再 `mv`。进程在写入中途崩溃不会留下被截断却"看起来完整"的密钥。

### 5.4 `.env.local` 与密钥文件的一致性

这是本轮最关键的设计点，也是我实现过程中发现并修复的一个真实缺陷：

- 首次生成时，`.env.local` 的 DB 密码值取自刚生成的密钥文件。
- 后续运行时，**已有 `.env.local` 中的值被视为权威**（不覆盖开发者手工调整）。
- 但如果本次运行**重新生成**了某个密钥（因为文件缺失或为空），该密钥文件是更新的真相，因此 `.env.local` 中对应的变量会被**同步更新**。
- 若两侧都非空且不一致、且本次未重新生成，则**只告警不猜测**，因为无法判断现有 MySQL 数据卷用的是哪一个。

`dp_update_env_key` 只改目标行，保留注释、顺序与其他内容（实测注释数保持 14 行不变）。

### 5.5 `--force` 的安全约束

- 仅在显式传参时生效。
- 输出明确警告：已有 MySQL 数据卷仍保存旧密码，会拒绝新凭据。
- 本轮**未对真实环境执行 `--force`**；仅在第 6.4 节的隔离临时目录中验证。

---

## 6. 文件权限策略

| 对象 | 目标权限 | 实现 | 说明 |
|---|---|---|---|
| `deploy/compose/secrets/` | `700` | `dp_harden_secrets_dir` | 执行前实测为 `755`，本轮生成流程会修正 |
| 密钥文件（宿主） | `600` | `dp_write_secret_file` 写入前 `chmod` | 最小权限 |
| 容器挂载的密钥文件 | `444` | `dp_make_container_readable` | **明确取舍**：Compose 以 bind mount 注入，容器内以 UID 10001 运行，`0600` 会不可读；父目录 `700` 已限制宿主暴露面 |
| `.env.local` | `600` | 生成后 `chmod` | 含全部密钥 |
| Windows | 不适用 POSIX mode | PowerShell 版用 ACL（`SetAccessRuleProtection` + 仅当前用户） | **不谎称权限通过**；`config-check` 在 Windows 上明确输出 `POSIX permissions not verifiable` |

> 关于 `444` 的取舍：F1-02A 曾把它列为风险（X12）。本轮保留该行为但**显式记录为设计取舍**，因为它服务于"容器内可读"这一硬需求，而暴露面由目录 `0700` 兜底。

---

## 7. 安全风险与兼容性处理

### 7.1 已消除

| 风险 | 处理 |
|---|---|
| 干净环境无法启动基础设施（缺 `PIPELINE_DB_PASSWORD`） | `.env.local` 由生成脚本提供该键；`--env-file` 实测通过（§8.7） |
| 密钥生成缺 3 项 | 已补齐（§5.1） |
| 测试凭证 `s3-test-key` 混入运行密钥库 | 生成脚本只写 `local-dev-key` |
| 重复执行破坏数据卷认证 | 默认幂等；`--force` 才轮换（§5.2/5.5） |
| 半写密钥被当作有效 | trim 后非空判定 + 原子写入 |
| 两套 pipeline 变量名 | `PIPELINE_DB_PASSWORD` 为唯一名称；`config-check` 检测并拒绝 `SPRING_DATASOURCE_PASSWORD` |
| `.env.local` 误入 Git | `.gitignore` 忽略 + `config-check` 用 `git check-ignore` 实测 |
| 模板无法共享 | 新增 `!.env.local.example` 例外 |

### 7.2 保留但已记录

| 项 | 状态 |
|---|---|
| 容器挂载密钥 `444` | 有意保留，见 §6 |
| `platform.doris.datasource.password` 为空文件 | 本地 Doris root 无密码；文件必须存在以便 Compose 挂载 |
| `deploy/compose/.env` 仍存在且含真实密码 | 本轮**未删除**（不属于本轮范围，且删除会破坏现有容器配置）；已在其 `.example` 中标注为"已取代" |
| `nacos_username`/`nacos_password` 当前 0 字节 | `NACOS_AUTH_ENABLE=false` 时无意义；开启认证时 `config-check` 会失败提示 |

### 7.3 兼容性

- `create-local-secrets.sh` 保留为**委托包装**，旧文档/习惯仍可用，但行为变为幂等。
- 旧模板（`deploy/compose/.env.example`、`deploy/environments/.env.local.example`、`.run/.env.local.example`）保留文件但标注"已取代"，不再作为独立配置源。
- 未引入任何新依赖：`openssl`（已有）或 `/dev/urandom` 兜底；SHA-256 用 `shasum`/`sha256sum`；PowerShell 版用 .NET `RandomNumberGenerator`。

---

## 8. 实际执行的测试命令和结果

> 全部隔离测试使用 `mktemp -d` 临时目录与独立生成的密钥。**未接触当前开发环境的真实密钥与数据卷**（§8.10 佐证）。

### 8.1 全新环境生成【实证】

```
$ T=$(mktemp -d); bash scripts/dev/secrets-gen.sh --repo-root "$T"
  wrote    mysql_root_password
  ... (13 个文件)
  created=12 kept=0 regenerated=0
  [ OK ] All required local secrets are present and non-empty
exit=0
```
目录权限 `drwx------`（700），`.env.local` `600`，13 个密钥文件全部非空（Doris 文件按设计为空）。

### 8.2 连续执行两次不变【实证】

对 `secrets/*` 与 `.env.local` 全部做 SHA-256 快照：

```
run1 -> run2: IDENTICAL — no secret changed
run1 -> run3: IDENTICAL
created=0 kept=12 regenerated=0
```

### 8.3 删除单个密钥后只补缺失项【实证】

```
$ rm secrets/pipeline_db_password
$ bash scripts/dev/secrets-gen.sh --repo-root "$T"
  wrote    pipeline_db_password
  created=1 kept=11

files whose content changed: pipeline_db_password   ← 仅此一个
unchanged: 12 of 13
```

同时验证"空文件视为无效"：把 `ingestion_db_password` 截断为 0 字节后重跑，输出
`[WARN] Replacing unusable (empty) secret: ingestion_db_password` 并重新生成，且
`.env.local` 中的 `INGESTION_DB_PASSWORD` 被同步更新（`config-check` 的 drift 归零）。

### 8.4 `--force` 逻辑（仅隔离目录）【实证】

```
$ bash scripts/dev/secrets-gen.sh --repo-root "$T" --force
  created=0 kept=0 regenerated=12
  [WARN] Secrets were regenerated. An existing MySQL data volume still holds the
  [WARN] old passwords and will reject these credentials. ...
  [ OK ] Database passwords match their secret files
```
`--force` 后**未变化**的仅 2 个固定内容文件：`nacos_username`、`platform.doris.datasource.password`。
**未对真实环境执行 `--force`。**

### 8.5 缺失必需密钥时明确失败【实证】

```
$ rm secrets/identity_gateway_token
$ bash scripts/dev/config-check.sh --repo-root "$T"
  [FAIL] secrets/identity_gateway_token is missing or empty (run scripts/dev/secrets-gen.sh)
  [FAIL] Configuration check failed (failures=1 ...)
exit=1
```

另测：删除 `.env.local` → 同时报 `.env.local is missing` 与 `Cannot check variables`，`exit=1`。

### 8.6 冲突与重复检测【实证】

| 用例 | 结果 |
|---|---|
| `.env.local` 中出现 `SPRING_DATASOURCE_PASSWORD=<非空>` | `[FAIL] SPRING_DATASOURCE_PASSWORD is set; use PIPELINE_DB_PASSWORD only` → exit 1 |
| `SPRING_DATASOURCE_PASSWORD=`（空值） | 不报错 → exit 0（空值不构成冲突） |
| 重复定义 `INGESTION_DB_PASSWORD` | `[FAIL] Duplicate key in .env.local: INGESTION_DB_PASSWORD` → exit 1 |
| 缺失 `PIPELINE_DB_PASSWORD` | `[FAIL] PIPELINE_DB_PASSWORD is missing or empty` → exit 1 |

> **实现缺陷修正记录**：`SPRING_DATASOURCE_PASSWORD` 故意不在白名单中，最初的实现从解析结果查找因此**永远查不到**，该用例一度返回 exit 0。已改为直接扫描原始文件（bash 与 PowerShell 两版同步修正），复测通过。

### 8.7 Compose 通过 `--env-file .env.local` 读取变量【实证】

不启动任何容器，仅用 `config` 校验：

```
# 执行前（无 --env-file）
$ docker compose -f deploy/compose/compose.infrastructure.yaml config --quiet
error while interpolating ... PIPELINE_DB_PASSWORD is missing a value   ← 复现原缺陷

# 隔离目录 + --env-file .env.local
$ docker compose --env-file "$T/.env.local" -f .../compose.infrastructure.yaml config --quiet
exit=0
$ ... config | grep PIPELINE_DB_PASSWORD
      PIPELINE_DB_PASSWORD: <resolved>

# 完整两文件组合（infrastructure + application）
$ docker compose --env-file "$T/.env.local" -f ...infrastructure.yaml -f ...compose.yaml config --quiet
exit=0

# 包装脚本
$ ./scripts/dev/compose.sh config --quiet
wrapper_exit=0
```

**未执行 `up`/`down`/`restart`**，未触碰任何容器。

### 8.8 `env.sh` 加载语义【实证】

| 用例 | 结果 |
|---|---|
| `source scripts/dev/env.sh` | `PIPELINE_DB_PASSWORD`/`IDENTITY_GATEWAY_TOKEN`/`INGESTION_DB_PASSWORD` 均成功导出 |
| `bash scripts/dev/env.sh`（执行而非 source） | 拒绝并提示 `This script must be sourced` → exit 1 |
| 配置缺失时 source | `[FAIL] Local config not found: .env.local` + 修复提示 → exit 1 |

### 8.9 兼容包装与 Git 忽略【实证】

| 用例 | 结果 |
|---|---|
| `create-local-secrets.sh` 首次 | `created=12`，exit 0 |
| `create-local-secrets.sh` 再次 | `created=0 kept=12`，exit 0（幂等） |
| `create-local-secrets.sh --bogus` | `ERROR: unsupported argument` → exit 2 |
| `.env.local` 被忽略 | `git check-ignore` → yes（`.gitignore:41`） |
| `.env.local.example` 可跟踪 | `git check-ignore` → no |
| `deploy/compose/secrets/` 被忽略 | `git check-ignore` → yes（`.gitignore:61`） |

### 8.10 真实环境未被触碰【实证】

执行全部测试后，`deploy/compose/secrets/` 的文件名、字节数、mtime 与执行前**逐一相同**（如 `identity_gateway_token` 仍为 48 字节 / Dec 19 19:40）；`.env.local` **不存在**；`deploy/compose/.env` mtime 仍为 Dec 19 10:44。

### 8.11 敏感值扫描【实证】

- 对所有新增/修改文件扫描 `[0-9a-f]{40,}`：**零命中**（排除代码中作为正则的字面量）。
- 用真实密钥值反向 `grep -F` 全部新脚本与模板：**零命中**。
- 生成脚本运行时只输出文件名与计数，从不输出值。

### 8.12 语法与静态检查【实证】

`bash -n` 对 6 个 shell 脚本全部通过；`chmod +x` 已设置（`create-local-secrets.sh` 从 `100644` 修正为可执行）。

---

## 9. 未执行、未验证事项

| 项 | 状态 | 说明 |
|---|---|---|
| **Windows 原生验证** | **未验证** | 本机未安装 `pwsh`（`command -v pwsh` 无结果）。4 个 `.ps1` 脚本**从未执行**，仅做了静态编写。**不能以 macOS Shell 测试代替**。 |
| PowerShell 语法检查 | **未验证** | 无 `pwsh` 则无 `[ScriptBlock]::Create()` / `-NoExecute` 可用 |
| Windows ACL 实际生效 | **未验证** | 仅代码层面实现 |
| 九服务宿主机启动 | **未验证** | 本轮不要求；且 `application.yml` 仍在禁止修改范围 |
| IDEA 配置实际加载 | **未验证** | 仅静态确认未破坏（见下） |
| 真实环境 `--force` | **未执行** | 按任务要求禁止 |
| 容器启停 | **未执行** | 按任务要求禁止 |
| 数据库连接/迁移 | **未执行** | 按任务要求禁止 |

**IDEA 配置未被破坏的静态依据**：`.run/*.run.xml` 9 个文件**未修改**；`.run/.env.local.example` 仅改注释与变量名（`SPRING_DATASOURCE_PASSWORD` → `PIPELINE_DB_PASSWORD`），未改动任何 `.run.xml` 的 `<envs>` 或 `ACTIVE_PROFILES`。

---

## 10. 是否满足 F1-02B1 验收条件

| # | 验收要求 | 结果 | 证据 |
|---|---|---|---|
| 1 | 现有环境下执行默认脚本不覆盖有效密钥 | ✅ **PASS**（隔离验证） | §8.2；真实环境未执行，见下注 |
| 2 | 隔离全新环境能生成完整配置 | ✅ **PASS** | §8.1 |
| 3 | 连续两次执行第二次不改变密钥 | ✅ **PASS** | §8.2（三次，哈希一致） |
| 4 | 删除一个密钥后只补缺失项 | ✅ **PASS** | §8.3 |
| 5 | `--force` 逻辑经隔离验证 | ✅ **PASS** | §8.4 |
| 6 | 缺失必需密钥时配置检查明确失败 | ✅ **PASS** | §8.5 |
| 7 | Git 忽略规则正确 | ✅ **PASS** | §8.9 |
| 8 | 无真实密钥进入代码/文档/日志 | ✅ **PASS** | §8.11 |
| 9 | Compose 能通过 `.env.local` 读取变量 | ✅ **PASS** | §8.7 |
| 10 | IDEA 配置未被破坏 | ✅ **PASS**（静态） | §9 注 |

> **关于第 1 项**：任务同时要求「不轮换当前环境已有密钥」。在真实环境执行默认生成脚本会创建 `.env.local` 并对已存在的密钥执行 `chmod`（不改内容）。为避免对真实环境产生任何副作用，我把第 1 项的"不覆盖"验证放在隔离目录完成，并在真实环境**零执行**。这是有意的保守选择，已在 §9 记录。

**综合结论：PARTIAL** —— 全部 10 项验收在**可执行范围内通过**，但 **Windows/PowerShell 路径完全未执行验证**，因此不宣称 Windows 支持已达成。

---

## 11. 下一阶段仍需处理的问题

| # | 问题 | 建议归属 |
|---|---|---|
| N1 | **Windows 原生验证**：在真实 Windows + PowerShell 7 上执行 4 个 `.ps1`，验证 ACL、路径、换行符 | F1-02B1 补充 / F1-02B2 |
| N2 | 九服务 `application.yml` 密码变量统一（pipeline 补 `password: ${PIPELINE_DB_PASSWORD}`） | F1-02B2（本轮明令禁止） |
| N3 | 九服务 Profile 删除或补齐 | F1-02B2 |
| N4 | Gateway / Task Control 容器 DNS 默认值改 `127.0.0.1` | F1-02B2 |
| N5 | 三处 `/var/lib/...` 默认值改跨平台路径 | F1-02B2 |
| N6 | `deploy/compose/.env` 的最终处置（删除 / 改为符号链接 / 保留为兼容层） | 需决策 |
| N7 | `deploy/compose/secrets/` 现存 `s3-test-key` 需人工移除（本轮未删任何既有文件） | 运维决策 |
| N8 | 现存 `pipeline_db_password`(23B) 与 `platform_management_db_password`(27B) 长度异常，疑手工设置 | 运维决策（`--force` 会破坏数据卷，须先决定） |
| N9 | CI 仍用 `deploy/compose/.env` + 环境变量方式，与新入口未统一 | CI 重构任务 |
| N10 | `nacos_username`/`nacos_password` 为空，开启 Nacos 认证前需生成 | F1-02B2 |
| N11 | `scripts/dev/` 尚无 shellcheck/PScriptAnalyzer 静态检查接入 | 可选 |

---

## 附录 A：`.env.local` 生成示例（值全部为占位）

```dotenv
# --- Infrastructure (Compose only) ---
MYSQL_ROOT_PASSWORD=<48 hex>
KAFKA_CLUSTER_ID=abcdefghijklmnopqrstuv
NACOS_AUTH_ENABLE=false
NACOS_NAMESPACE=

# --- Shared service settings (host mode) ---
SPRING_PROFILES_ACTIVE=local
NACOS_DISCOVERY_ENABLED=true
NACOS_SERVER_ADDR=127.0.0.1:8848
KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:19092
NACOS_USERNAME=
NACOS_PASSWORD=

# --- Per-service database passwords ---
PLATFORM_MANAGEMENT_DB_PASSWORD=<48 hex>
INGESTION_DB_PASSWORD=<48 hex>
PIPELINE_DB_PASSWORD=<48 hex>
TASK_CONTROL_DB_PASSWORD=<48 hex>
WORKER_RUNTIME_DB_PASSWORD=<48 hex>
DATA_SERVICE_DB_PASSWORD=<48 hex>

# --- Service-to-service and API credentials ---
IDENTITY_GATEWAY_TOKEN=<48 hex>
IDENTITY_API_KEYS_YAML=local-dev-key.<64 hex>

# --- Doris (optional) ---
DORIS_ENABLED=false
DORIS_JDBC_URL=
DORIS_USERNAME=
DORIS_PASSWORD=
DORIS_CONNECTION_TIMEOUT=5000
```

## 附录 B：常用命令

```bash
# 首次准备（macOS / Linux）
./scripts/dev/secrets-gen.sh
./scripts/dev/config-check.sh

# 首次准备（Windows PowerShell）
pwsh ./scripts/dev/secrets-gen.ps1
pwsh ./scripts/dev/config-check.ps1

# 加载到当前 shell 后启动单个服务
source scripts/dev/env.sh
./mvnw -pl services/gateway spring-boot:run

# 基础设施（仅 Docker，应用服务不上容器）
./scripts/dev/compose.sh up -d mysql kafka kafka-topic-init
./scripts/dev/compose.sh up -d nacos
```

## 附录 C：本轮执行的验证命令（可复核）

```bash
# 基线
git rev-parse HEAD && git status --short --branch

# 语法
for f in scripts/dev/lib/dev-env.sh scripts/dev/*.sh deploy/compose/create-local-secrets.sh; do bash -n "$f"; done

# 隔离全流程
T=$(mktemp -d); bash scripts/dev/secrets-gen.sh --repo-root "$T"
bash scripts/dev/config-check.sh --repo-root "$T"
bash scripts/dev/secrets-gen.sh --repo-root "$T" --force     # 仅隔离目录

# Compose 变量解析（不启动容器）
docker compose --env-file "$T/.env.local" -f deploy/compose/compose.infrastructure.yaml config --quiet

# Git 忽略
git check-ignore -v .env.local .env.local.example deploy/compose/secrets

# 真实环境未被触碰
ls -la deploy/compose/secrets/ && ls -l deploy/compose/.env
```
