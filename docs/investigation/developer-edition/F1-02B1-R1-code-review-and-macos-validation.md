# F1-02B1-R1：代码定向审查与 macOS 验证

| 属性 | 值 |
|---|---|
| 文档类型 | 调查与审查记录（非权威，默认不加载） |
| 任务 | F1-02B1-R1 代码定向审查与 macOS 验证 |
| 日期 | 2026-12-20 |
| 审查对象 | [F1-02B1 统一本地配置与密钥入口](F1-02B1-local-config-and-secrets.md) 的未提交改动 |
| 基线 Commit | `16a7940d72d6ea97f6d1495d79f8a77ab42572df` |
| 最终判定 | **PARTIAL** |

> **本文不含任何真实密钥值。** 所有密码、Token、哈希仅以变量名、文件路径、字节长度或截断哈希前缀出现。
> 证据分级：**【实证】**=本轮实际命令输出；**【推断】**=依据代码/框架行为推导；**【未验证】**=本轮不具备验证条件。

---

## 0. 结论摘要

| 项 | 结果 |
|---|---|
| 本轮是否修改代码 | **否**（仅新增本报告） |
| 是否发现阻断问题 | **否**（无数据损坏、无真实密钥泄露、无真实环境副作用） |
| 是否发现需修复的确定缺陷 | **是，11 项**（见 §5，其中 2 项为高优先级） |
| macOS 可执行测试 | 全部通过，除 2 项**按设计失败**（见 §4.3、§5.1） |
| PowerShell 执行验证 | **未执行**（本机无 `pwsh`） |
| 最终判定 | **PARTIAL** |

**判定理由**：Bash 实现的核心契约（幂等、最小补齐、原子写入、缺失检测、Compose 变量解析）在 macOS 上**实证通过**；但存在 2 项高优先级缺陷（macOS 默认 shell zsh 下 `env.sh` 完全失效；`mysql_root_password` 无 Compose 挂载导致生成物无法生效），以及 9 项中低优先级缺陷。**PowerShell 4 个脚本从未被执行**，Windows 原生兼容性仍为未验证状态。

---

## 1. Git 基线及工作区状态

### 1.1 基线核验【实证】

| 项 | 值 | 与任务预期 |
|---|---|---|
| 分支 | `feature/developer-edition` | ✅ 一致 |
| HEAD | `16a7940d72d6ea97f6d1495d79f8a77ab42572df` | ✅ 与 F1-02B1 报告提交一致 |
| stash | 空 | ✅ |
| F1-02B1 改动状态 | **仍未提交**（全部为 `M` / `??`） | ✅ 符合任务要求 |

### 1.2 执行前工作区【实证】

```
 M .gitignore
 M .run/.env.local.example
 M deploy/compose/.env.example
 M deploy/compose/create-local-secrets.sh
 M deploy/environments/.env.local.example
 M services/task-control/.../ingestion/IngestionRecordAcceptedService.java
 M services/task-control/.../ingestion/IngestionSourceRouteValidator.java
 M services/task-control/.../ingestion/IngestionSourceRoutes.java
?? .env.local.example
?? docs/investigation/developer-edition/F0-developer-edition-gap-assessment.md
?? scripts/dev/compose.ps1
?? scripts/dev/compose.sh
?? scripts/dev/config-check.ps1
?? scripts/dev/config-check.sh
?? scripts/dev/env.ps1
?? scripts/dev/env.sh
?? scripts/dev/lib/dev-env.sh
?? scripts/dev/secrets-gen.ps1
?? scripts/dev/secrets-gen.sh
?? services/task-control/.../ingestion/IngestionSourceRouteContract.java
?? services/task-control/.../ingestion/IngestionSourceRouteCiContractTest.java
?? services/task-control/.../ingestion/IngestionSourceRouteContractTest.java
```

### 1.3 Ingestion 既有改动的保护【实证】

**Ingestion 基线**：`3 files changed, 44 insertions(+), 26 deletions(-)` + 3 个未跟踪文件（`IngestionSourceRouteContract.java` 及 2 个测试类）。

本轮**全程未暂存、未提交、未修改、未清理、未格式化**这些文件。执行后复核 diffstat 仍为 `3 files changed, 44 insertions(+), 26 deletions(-)`，与执行前逐字一致。

### 1.4 范围切分【实证】

| 归属 | 文件 |
|---|---|
| **F1-02B1（本轮审查对象）** | `.env.local.example`（新）、`scripts/dev/*.sh`（4 新）、`scripts/dev/lib/dev-env.sh`（新）、`scripts/dev/*.ps1`（4 新）、`deploy/compose/create-local-secrets.sh`（改）、`.gitignore`（改）、`deploy/compose/.env.example`（改）、`deploy/environments/.env.local.example`（改）、`.run/.env.local.example`（改） |
| **非本轮（保持不动）** | `services/task-control/**/ingestion/*`（Ingestion 未提交改动）、`docs/.../F0-developer-edition-gap-assessment.md`（前序文档） |

### 1.5 真实环境执行前状态【实证】

| 项 | 状态 |
|---|---|
| `deploy/compose/secrets/` | 12 个文件，目录权限 `drwxr-xr-x`（**755**） |
| `mysql_root_password` | **不存在** |
| `pipeline_db_password` | 23 字节（非 48 位 hex 产物） |
| `platform_management_db_password` | 27 字节（同上） |
| `nacos_username` / `nacos_password` | **0 字节** |
| `identity_api_keys.yaml` | 423 字节，含 `local-dev-key` 与 `s3-test-key` |
| `.env.local` | **不存在** |
| `deploy/compose/.env` | 存在，含真实密码，mtime `Dec 19 10:44` |

---

## 2. 审查文件清单

### 2.1 新增（10）

| 文件 | 行数 | 审查重点 |
|---|---|---|
| `.env.local.example` | 100 | 模板完整性、是否含真实值、变量名与实现一致性 |
| `scripts/dev/lib/dev-env.sh` | 341 | 路径解析、白名单、原子写入、权限、跨 shell 兼容 |
| `scripts/dev/secrets-gen.sh` | 418 | 幂等、`--force`、`.env.local` 同步、原子性 |
| `scripts/dev/config-check.sh` | 254 | 检测覆盖度、退出码、漏检 |
| `scripts/dev/env.sh` | 59 | source 语义、shell 兼容 |
| `scripts/dev/compose.sh` | 48 | `--env-file` 传递、覆盖能力 |
| `scripts/dev/secrets-gen.ps1` | 340 | 与 Bash 语义等价性 |
| `scripts/dev/config-check.ps1` | 196 | 与 Bash 语义等价性 |
| `scripts/dev/env.ps1` | 92 | dot-source 语义 |
| `scripts/dev/compose.ps1` | 47 | 与 Bash 等价性 |

### 2.2 修改（5）

| 文件 | 改动 |
|---|---|
| `.gitignore` | 新增 `!.env.local.example` 例外 |
| `deploy/compose/create-local-secrets.sh` | 改为委托 `secrets-gen.sh` 的兼容包装（73 行改动） |
| `deploy/compose/.env.example` | 标注"已取代" |
| `deploy/environments/.env.local.example` | 标注"已取代"，移除硬编码 `192.168.0.198` |
| `.run/.env.local.example` | 标注"已取代"，`SPRING_DATASOURCE_PASSWORD` → `PIPELINE_DB_PASSWORD` |

---

## 3. 代码审查结论（按任务指定 11 个检查点）

### 3.1 Bash 与 PowerShell 功能/安全语义一致性

**结论：主体一致，存在 3 处实质偏差。**

| 能力 | Bash | PowerShell | 一致性 |
|---|---|---|---|
| 幂等保留已有密钥 | ✅ | ✅ | 一致 |
| 空/空白文件重建 | ✅ | ✅ | 一致 |
| `--force` 必须显式传入 | ✅ | ✅（`-Force`） | 一致 |
| 原子写入 | ✅ 同目录 tmp + `mv` | ✅ 同目录 tmp + `Move-Item` | 一致 |
| 密钥不落日志 | ✅ | ✅ | 一致 |
| 随机源 | `openssl` / `/dev/urandom` | .NET `RandomNumberGenerator` | 等价 |
| SHA-256 | `shasum` / `sha256sum` | .NET `SHA256` | 等价 |
| 权限 | POSIX `chmod` | ACL（`SetAccessRuleProtection`） | 平台差异，已声明 |
| **`.env.local` 同步补齐** | ✅ 有 drift 检测与回填 | ❌ **完全缺失** | **不一致（见 D-04）** |
| **`--force` 计数** | `regenerated` 只对已存在文件 | 首次运行即计入 `regenerated` | **不一致（见 D-08）** |
| **`nacos_username` 计数** | 区分 `created`/`regenerated` | 一律计 `created` | **不一致（见 D-08）** |
| 换行符 | LF | `WriteAllLines` → **CRLF** | 平台差异，已实测兼容 |
| 编码 | UTF-8 | `UTF8Encoding($false)`（无 BOM） | 一致 |

**PowerShell 缺失 `.env.local` 同步补齐是最重要的语义偏差**：Bash 版在 `.env.local` 已存在时会检测并回填新生成的密钥（`secrets-gen.sh:355`），PowerShell 版（`secrets-gen.ps1:257`）只输出 `kept .env.local` 后**直接跳过**，无任何回填逻辑。这意味着 Windows 上删除单个密钥后，`.env.local` 会与密钥文件永久不一致。

### 3.2 `.env.local` 与密钥文件是否保持正确同步

**结论：数据库密码变量同步正确；`IDENTITY_GATEWAY_TOKEN`、`IDENTITY_API_KEYS_YAML`、`NACOS_PASSWORD` 同步缺失。**

`secrets-gen.sh:355` 的同步循环只遍历 `DP_DB_VARS`（6 个 DB 密码），不包含 `DP_AUTH_VARS`。实测证据：

- 删除 `identity_gateway_token` 后重跑：密钥文件重新生成，`.env.local` 中 `IDENTITY_GATEWAY_TOKEN` **保持旧值**（§4.6）。
- 删除 `identity_api_keys.yaml` 后重跑：YAML 哈希更新，`.env.local` 中 `IDENTITY_API_KEYS_YAML` **保持旧值**，明文与哈希不再匹配（§4.6）。
- 删除 `nacos_password` 后重跑：文件生成 48 字节，`.env.local` 中 `NACOS_PASSWORD` **仍为空**（§4.7）。

详见 **D-04 / D-05**。

### 3.3 默认运行是否保留已有有效密钥

**结论：PASS【实证】**。三次连续执行，`secrets/*` 与 `.env.local` 合并 SHA-256 完全一致（§4.2）；在真实环境副本上模拟默认运行，`pipeline_db_password`（23B）与 `platform_management_db_password`（27B）字节长度与内容均未变化（§4.12）。

### 3.4 缺失或空白密钥是否只重建对应文件

**结论：PASS【实证】**。删除 `pipeline_db_password` 后重跑，`created=1 kept=11`，13 个文件中**仅该文件内容变化**（§4.3）；空文件与纯空白文件同样触发重建并同步 `.env.local`（§4.4）。

### 3.5 `--force` 是否必须显式传入

**结论：PASS【实证】**。未传 `--force` 时从不重新生成有效密钥；`--force` 仅在隔离目录验证（§4.5），真实环境**零执行**。兼容包装 `create-local-secrets.sh` 有独立参数白名单，未知参数 exit 2（§4.9）。

### 3.6 原子写入失败是否可能留下不完整配置

**结论：设计正确，路径安全【实证+推断】**。`dp_write_secret_file`（`dev-env.sh:287-305`）先写同目录 `$path.tmp.$$`，`chmod` 后再 `mv -f`；失败分支删除 tmp 并返回非零。`write_env_local`（`secrets-gen.sh:293-346`）与 `dp_update_env_key`（`dev-env.sh:117-135`）同样使用 tmp + `mv`。

**残留风险**：tmp 文件名为 `$path.tmp.$$`，仅含 PID。并发执行同一脚本的两个实例（PID 不同）不会互撞，但**崩溃残留的 tmp 文件不会被清理**，且会被 `config-check.sh` 的权限扫描（`config-check.sh:222`）当作普通文件检查。属低风险，未构成配置损坏。

### 3.7 `.env.local` 更新失败是否可能造成配置不一致

**结论：可能，且失败被静默吞掉【实证】—— 见 D-01。**

`secrets-gen.sh:371` 与 `:377` 调用 `dp_update_env_key ... && say "updated"`，**未检查返回码**。在仓库根目录不可写时实测：密钥文件成功重建、`.env.local` 未更新、**`secrets-gen.sh` 仍返回 exit 0 并输出 `[ OK ] All required local secrets are present and non-empty`**。

此时 `config-check.sh` 会以 `[WARN] PIPELINE_DB_PASSWORD differs from secrets/pipeline_db_password` 报出 drift，但**默认非 strict 模式下 exit 0**（§4.11）。即：主机进程与容器将使用不同密码，而两个脚本都报"成功"。

### 3.8 路径穿越、命令注入、特殊字符解析、变量覆盖

**结论：路径穿越与命令注入未发现；特殊字符解析正确；变量覆盖有两处需注意。**

| 检查项 | 结论 | 证据 |
|---|---|---|
| 路径穿越 | **无**。密钥文件名全部来自脚本内硬编码常量，不接受外部输入 | 代码审查 |
| 命令注入（密钥值） | **无**。`awk -v` 传值而非拼接；`printf` 输出 | §4.8 |
| 命令注入（`IDENTITY_API_KEYS_YAML` 环境变量） | **无命令执行**，但**值被字面写入**，可注入额外变量 | §5.2 已实测 |
| 含空格/引号/`$`/反引号/`#` 的值 | **正确**。`has space value`、`"quoted value"`、`abc#def$HOME\`id\`` 均原样保留 | §4.8 |
| 重复键 | **检出**。`config-check.sh` 报 `Duplicate key`，exit 1 | §4.10 |
| 变量覆盖（白名单） | **有效**。`EVIL_VAR`、`SPRING_DATASOURCE_PASSWORD` 均被拒绝导出 | §4.8 |
| 值内反斜杠 | **被 `awk -v` 转义破坏** | 见 D-07 |

### 3.9 `local-dev-key` 是否严格限定于本地开发环境

**结论：基本满足，但存在两个缺口【实证】。**

- 生成脚本只写 `local-dev-key` / `local-dev-caller`（`secrets-gen.sh:216-217`），**不再写入 `s3-test-key`** —— 符合设计意图。
- **缺口 1**：脚本对**已存在**的 `identity_api_keys.yaml` 只做"含 `key-id:` 且有 64 位 hex 哈希"的结构校验（`secrets-gen.sh:222-224`），因此真实环境中已存在的 `s3-test-key` **不会被移除**。在真实环境副本上模拟运行，`s3-test-key` 与 `local-dev-key` 均保持 `enabled: true`（§4.12）。
- **缺口 2**：`.env.local` 中 `IDENTITY_API_KEYS_YAML` 为**明文 secret**，与其余密码同文件同权限（0600）。若 `.env.local` 被误提交，明文 API Key 直接泄露；YAML 中仅存哈希，反而更安全。此为设计取舍，但模板未显式警示"该变量为明文凭证"。

### 3.10 容器 UID 10001 是否能读取实际挂载的密钥文件

**结论：8/9 个挂载点满足，1 个不满足【实证+推断】。**

| 挂载文件 | 目标容器 | 生成后 mode | 10001 可读 |
|---|---|---|---|
| 6 个 `*_db_password` | 各业务服务 | `444` | ✅ |
| `identity_gateway_token` | gateway / identity | `444` | ✅ |
| `identity_api_keys.yaml` | identity | `444` | ✅ |
| `nacos_username` / `nacos_password` | 九服务 + nacos | `444` | ✅ |
| `platform.doris.datasource.password` | PM / Worker / DS（Doris POC override） | **`600`** | ❌ **不可读** |

`secrets-gen.sh:259-263` 创建 Doris 文件时使用 mode `600`，且**未**调用 `dp_make_container_readable`。对比 `deploy/compose/compose.doris-poc.override.yaml:11-13,29-31,43-45`，该文件被挂载进三个以 UID 10001 运行的服务。当前真实环境该文件恰好是 `0644`，因此现在**偶然可用**；一旦执行生成脚本，会被收紧为 `600` 而破坏 Doris POC 启动。见 **D-06**。

`nacos-server.env` 为 `600`，但通过 `env_file` 由 Compose 读取（`compose.yaml:37-39`），不进入容器文件系统，**不受影响**。

### 3.11 旧配置入口是否可能绕过新入口或造成配置冲突

**结论：存在 3 条残留路径【实证】。**

| 旧入口 | 状态 | 风险 |
|---|---|---|
| `deploy/compose/.env` | 存在，含真实密码；**Compose 在 `deploy/compose/` 目录下仍会自动发现它** | **D-03**：与 `.env.local` 是两套独立来源 |
| `create-local-secrets.sh` | 已委托 `secrets-gen.sh`，有参数白名单 | ✅ 无第二套实现 |
| `.run/.env.local.example`、`deploy/environments/.env.local.example` | 标注"已取代"，仅模板 | ✅ 低风险 |

**关键实证**：`scripts/dev/compose.sh` 使用 `--env-file "$DP_ENV_FILE"`，实测**优先级高于**同目录 `deploy/compose/.env`（注入 `WRONG_VALUE_FROM_LEGACY_DOT_ENV` 后，`config` 解析出的仍是 `.env.local` 的值，§4.14）。因此**通过包装脚本**时不会冲突。

但若开发者直接用 `docker compose -f deploy/compose/...`（不带 `--env-file`），Compose 仍会读取 `deploy/compose/.env`，形成第二条生效路径。任务要求的"单一配置入口"在**工具层面成立、在约定层面不成立**。

---

## 4. macOS 实际测试命令与结果

> 全部测试使用 `mktemp -d` 隔离目录与**虚构密钥**。真实环境仅做**只读**检查（`ls`、`stat`、`git`、`docker compose config`）。
> **未执行任何容器 `up`/`down`/`restart`**；**未对真实环境执行 `--force`**；**未修改数据库、数据卷、真实密钥**。

### 4.0 环境

| 项 | 值 |
|---|---|
| OS | macOS (darwin 25.6.0) |
| Bash | `3.2.57(1)-release`（macOS 默认） |
| zsh | `/bin/zsh`（macOS 默认登录 shell） |
| Docker | `29.8.0`（`config` 可用；`docker ps` 因沙箱权限不可用） |
| `pwsh` | **不存在**（`command -v pwsh` 无输出） |
| `shellcheck` | **未安装** |

### 4.1 Shell 脚本语法【实证】

```
$ for f in scripts/dev/lib/dev-env.sh scripts/dev/secrets-gen.sh scripts/dev/config-check.sh \
           scripts/dev/env.sh scripts/dev/compose.sh deploy/compose/create-local-secrets.sh; do
    bash -n "$f" && echo "syntax OK"; done
```

6 个脚本全部 `syntax OK`。

> **注意**：`bash -n` **无法**检出 D-02（zsh 兼容性），因为它只校验 bash 语法。

### 4.2 全新环境生成 + 连续执行幂等性【实证】

```
$ T=$(mktemp -d); bash scripts/dev/secrets-gen.sh --repo-root "$T"
  created=12 kept=0 regenerated=0
  [ OK ] All required local secrets are present and non-empty
exit=0

# 目录与文件权限
drwx------  secrets/            (700)
-rw-------  .env.local          (600, 1739 bytes)
```

三次连续执行，`secrets/*` + `.env.local` 合并 SHA-256：

```
run1 = 401d10a52c9e4b613a02b53ec7787cf97f27141fbb7405d75ea4b20c40084416
run2 = 401d10a52c9e4b613a02b53ec7787cf97f27141fbb7405d75ea4b20c40084416
run3 = 401d10a52c9e4b613a02b53ec7787cf97f27141fbb7405d75ea4b20c40084416
→ IDEMPOTENT
```

生成后 mode 分布：8 个容器挂载文件 `444`、`nacos-server.env` `600`、**`platform.doris.datasource.password` `600`**（见 D-06）。

### 4.3 删除单个密钥后的补齐行为【实证】

```
$ rm secrets/pipeline_db_password
$ bash scripts/dev/secrets-gen.sh --repo-root "$T"
  wrote    pipeline_db_password
  updated  .env.local (PIPELINE_DB_PASSWORD <- secrets/pipeline_db_password)
  created=1 kept=11 regenerated=0

# 13 个文件逐一 SHA-256 对比，仅此一个变化
9c9
< a518ae31...  pipeline_db_password
> f3b9ad52...  pipeline_db_password
```

`.env.local` 中 `PIPELINE_DB_PASSWORD` 与文件内容一致；注释行数保持 **14** 行不变。

### 4.4 空文件 / 纯空白文件重建【实证】

```
$ chmod 600 secrets/ingestion_db_password && : > secrets/ingestion_db_password
$ bash scripts/dev/secrets-gen.sh --repo-root "$T"
  [WARN] Replacing unusable (empty) secret: ingestion_db_password
  wrote    ingestion_db_password
  updated  .env.local (INGESTION_DB_PASSWORD <- secrets/ingestion_db_password)
→ env==file: YES

$ printf '   \n\n  ' > secrets/task_control_db_password
$ bash scripts/dev/secrets-gen.sh --repo-root "$T"
  [WARN] Replacing unusable (empty) secret: task_control_db_password
→ env==file: YES
```

> **附带发现**：生成后的密钥文件为 `444`，**普通用户无法直接截断**（实测 `: > file` 报 `permission denied`）。这使"空文件"场景在正常使用中不易自然出现，是 `444` 取舍的意外收益。

### 4.5 `--force`（仅隔离目录）【实证】

```
$ bash scripts/dev/secrets-gen.sh --repo-root "$T" --force
  created=0 kept=0 regenerated=12
  [WARN] Secrets were regenerated. An existing MySQL data volume still holds the
  [WARN] old passwords and will reject these credentials. ...
  [ OK ] All required local secrets are present and non-empty
```

内容变化的文件：12 个（11 个随机密钥 + `identity_api_keys.yaml`）。**未变化**：`nacos_username`（固定值）、`platform.doris.datasource.password`（空文件）。

**未对真实环境执行 `--force`。**

另测：在**完全空白目录**执行 `--force`，输出 `created=1 kept=0 regenerated=11` —— 计数语义错误，见 **D-08**。

### 4.6 `.env.local` 同步覆盖范围【实证】— 缺陷复现

**A. `identity_gateway_token` 重新生成后不同步**

```
$ rm secrets/identity_gateway_token
$ bash scripts/dev/secrets-gen.sh --repo-root "$T"
  wrote    identity_gateway_token
  kept     .env.local (existing file is authoritative)

env.local before : 933ab2a0... (len 48)
secret  now      : 05191912... (len 48)
env.local now    : 933ab2a0... (len 48)
*** STALE: .env.local was NOT updated ***

$ bash scripts/dev/config-check.sh --repo-root "$T"
  [ OK ] Database passwords match their secret files
  [ OK ] Configuration is usable (failures=0 warnings=1)
exit=0
```

**B. `identity_api_keys.yaml` 重新生成后不同步（后果更严重）**

```
$ rm secrets/identity_api_keys.yaml
$ bash scripts/dev/secrets-gen.sh --repo-root "$T"
  wrote    identity_api_keys.yaml
  created=1 kept=11 regenerated=0

hash(env.local 中的明文 secret) : 8ed28f67e9d4...
yaml 中的 secret-hash           : 95433f96357b...
*** MISMATCH: env.local 中的 API Key 已无法通过认证 ***
```

`config-check.sh` 对此**完全静默**（只校验 DB 密码一致性），exit 0。

### 4.7 `NACOS_PASSWORD` 同步缺失【实证】

```
$ rm secrets/nacos_password
$ bash scripts/dev/secrets-gen.sh --repo-root "$T"
  wrote    nacos_password
  secrets/nacos_password len = 48
  .env.local NACOS_PASSWORD = []

# 即使把 NACOS_AUTH_ENABLE 改为 true
$ sed -i '' 's/^NACOS_AUTH_ENABLE=false/NACOS_AUTH_ENABLE=true/' .env.local
$ bash scripts/dev/config-check.sh --repo-root "$T"
  [ OK ] secrets/nacos_username is present (Nacos auth enabled)
  [ OK ] secrets/nacos_password is present (Nacos auth enabled)
  [ OK ] Configuration is usable (failures=0 warnings=1)
exit=0
```

`config-check` 只检查**密钥文件非空**，不检查 `.env.local` 中 `NACOS_PASSWORD` 是否与文件一致，因此开启 Nacos 认证后宿主机进程会用空密码连接。见 **D-05**。

### 4.8 `.env.local` 解析与白名单【实证】

| 注入内容 | 结果 |
|---|---|
| `INGESTION_DB_PASSWORD=has space value` | 加载为 `has space value`（完整保留） |
| `TASK_CONTROL_DB_PASSWORD="quoted value"` | 加载为 `quoted value`（去引号） |
| `DATA_SERVICE_DB_PASSWORD='single quoted'` | 加载为 `single quoted` |
| `WORKER_RUNTIME_DB_PASSWORD=abc#def$HOME\`id\`` | 加载为 `abc#def$HOME\`id\``（**未执行、未展开**） |
| `EVIL_VAR=pwned` | `[WARN] Ignoring unrecognised key` → **未导出** |
| `SPRING_DATASOURCE_PASSWORD=legacy` | `[WARN] Ignoring unrecognised key` → **未导出** |

CRLF 行尾（PowerShell `WriteAllLines` 产物）实测：bash 加载值 `len=48`（无残留 `\r`），Compose 解析值 `od -c` 确认无 `\r`。**CRLF 兼容性 PASS。**

### 4.9 缺失密钥检测 / 重复变量 / 冲突检测【实证】

| 用例 | 输出 | 真实 exit |
|---|---|---|
| 删除 `identity_gateway_token` | `[FAIL] secrets/identity_gateway_token is missing or empty` | **1** |
| 重复 `INGESTION_DB_PASSWORD` | `[FAIL] Duplicate key in .env.local: INGESTION_DB_PASSWORD` | **1** |
| `SPRING_DATASOURCE_PASSWORD=legacypw` | `[FAIL] SPRING_DATASOURCE_PASSWORD is set; use PIPELINE_DB_PASSWORD only` | **1** |
| `SPRING_DATASOURCE_PASSWORD=`（空值） | 无报错 | **0** |
| 删除 `.env.local` | `[FAIL] .env.local is missing` + `[FAIL] Cannot check variables` | **1** |
| 干净状态 | `[ OK ] Configuration is usable (failures=0 warnings=1)` | **0** |

### 4.10 `.env.local` 更新失败时的退出码【实证】— 缺陷复现

```
# 场景 A：仓库根目录不可写（chmod 500），密钥需重建
$ bash scripts/dev/secrets-gen.sh --repo-root "$T"
  wrote    pipeline_db_password
  created=1 kept=11 regenerated=0
  [ OK ] All required local secrets are present and non-empty
secrets-gen exit=0          ← 未更新 .env.local，却报成功
  env==file: NO (diverged)

$ bash scripts/dev/config-check.sh --repo-root "$T"
  [WARN] PIPELINE_DB_PASSWORD differs from secrets/pipeline_db_password
  [ OK ] Configuration is usable (failures=0 warnings=2)
config-check exit=0          ← drift 仅为 warning

$ bash scripts/dev/config-check.sh --repo-root "$T" --strict
strict exit=1                ← 仅 --strict 才失败
```

### 4.11 含空格路径【实证】

```
PATH=[/tmp/dp r1 space 12992]
$ bash scripts/dev/secrets-gen.sh --repo-root "$PATH"
  created=12 kept=0 regenerated=0
$ bash scripts/dev/config-check.sh --repo-root "$PATH"
  config-check exit=0   (23 项 [ OK ])
$ bash -c 'source scripts/dev/env.sh; echo ${#PIPELINE_DB_PASSWORD}'
  48
```

**含空格路径 PASS。**

### 4.12 真实环境副本模拟（不触碰真实环境）【实证】

将真实 `deploy/compose/secrets/` **复制**到隔离目录后执行默认运行：

```
wrote    mysql_root_password
[WARN] Replacing unusable (empty) secret: nacos_password
wrote    nacos_password
wrote    nacos_username
wrote    .env.local
created=3 kept=9 regenerated=0
```

内容变化：`mysql_root_password`（新增）、`nacos_password`（0B→48B）、`nacos_username`（0B→11B）。
**未变化**：`pipeline_db_password`（仍 23B）、`platform_management_db_password`（仍 27B）、`identity_api_keys.yaml`（`s3-test-key` 保留）。

`.env.local` 对应长度：`PIPELINE_DB_PASSWORD` = 23，`PLATFORM_MANAGEMENT_DB_PASSWORD` = 27。
`IDENTITY_API_KEYS_YAML=` **为空**（因 `identity_api_keys.yaml` 被 kept，`LOCAL_API_KEY_PLAINTEXT=""`）。
`config-check` 结果：`[ OK ] Configuration is usable (failures=0 warnings=1)`，exit 0。

### 4.13 Git 忽略规则【实证】

| 路径 | 结果 |
|---|---|
| `.env.local` | IGNORED（`.gitignore:41`） |
| `.env.local.example` | **trackable** |
| `deploy/compose/secrets` | IGNORED（`.gitignore:61`） |
| `deploy/compose/.env` | IGNORED（`.gitignore:40`） |
| `.run/.env.local.example` | trackable |
| `deploy/environments/.env.local.example` | trackable |

### 4.14 Compose 配置解析（仅 `config`，未启动容器）【实证】

```
# 1. 无 --env-file（复现原缺陷）
$ docker compose -f deploy/compose/compose.infrastructure.yaml config --quiet
error while interpolating services.mysql.environment.PIPELINE_DB_PASSWORD:
required variable PIPELINE_DB_PASSWORD is missing a value

# 2. 隔离 .env.local + --env-file
$ docker compose --env-file "$T/.env.local" -f .../compose.infrastructure.yaml config --quiet
exit=0
$ ... config | grep PIPELINE_DB_PASSWORD
      PIPELINE_DB_PASSWORD: <resolved>

# 3. infrastructure + application 组合
$ docker compose --env-file "$T/.env.local" -f ...infrastructure.yaml -f ...compose.yaml config --quiet
exit=0

# 4. 加 Doris POC override
$ docker compose --env-file "$T/.env.local" -f ... -f compose.doris-poc.override.yaml config --quiet
exit=0

# 5. 包装脚本
$ ./scripts/dev/compose.sh config --quiet
wrapper_exit=0

# 6. 旧 .env 优先级验证：注入错误值后仍取 .env.local
$ printf 'PIPELINE_DB_PASSWORD=WRONG_VALUE_FROM_LEGACY_DOT_ENV\n' > deploy/compose/.env
$ ./scripts/dev/compose.sh config | grep PIPELINE_DB_PASSWORD
      PIPELINE_DB_PASSWORD: c62f2520...   ← 与 .env.local 一致，旧 .env 未生效
```

**未执行 `up`/`down`/`restart`**，未触碰任何容器。

### 4.15 兼容包装脚本【实证】

| 用例 | 结果 |
|---|---|
| 首次执行 | `created=12`，exit 0 |
| 再次执行 | `created=0 kept=12`，exit 0（幂等） |
| `--bogus` | `ERROR: unsupported argument: --bogus`，exit **2** |
| `--help` | 输出 `secrets-gen.sh` 用法，exit 0 |

### 4.16 真实环境未被触碰【实证】

执行全部测试后：

```
$ diff <(执行前 ls -la deploy/compose/secrets/) <(执行后 ls -la deploy/compose/secrets/)
IDENTICAL — 12 个文件的名称、字节数、mtime、mode 逐一相同
$ ls .env.local
No such file or directory
$ stat -f '%Sm' deploy/compose/.env
Dec 19 10:44:55 2026        ← mtime 未变
```

### 4.17 敏感值扫描【实证】

- 对全部新增/修改文件扫描 `[0-9a-f]{40,}`：**零命中**（排除代码中作为正则的字面量）。
- 用真实密钥值反向 `grep -F`：唯一"命中"来自 `identity_api_keys.yaml` 中的 `identity:`、`api-keys:`、`enabled: true` 等**结构关键字**，属**误报**，非密钥泄露。
- 生成脚本运行时只输出文件名与计数，从不输出值。

---

## 5. 发现的缺陷（按优先级）

> **本轮未修改任何代码。** 以下为待确认的最小修复建议。

### D-01【高】`.env.local` 更新失败被静默忽略，脚本仍报成功

| 项 | 内容 |
|---|---|
| 位置 | `scripts/dev/secrets-gen.sh:371`、`:377` |
| 代码 | `dp_update_env_key "$DP_ENV_FILE" "$var" "$file_val" \ && say "  updated  ..."` |
| 原因 | 返回值仅用于决定是否打印 `updated`，**未计入失败**；脚本末尾只校验密钥文件，不校验 `.env.local` 一致性 |
| 复现 | §4.10 场景 A：根目录 `chmod 500` → 密钥重建成功、`.env.local` 未更新、**exit 0**、输出 `[ OK ]` |
| 影响 | 宿主机进程与容器使用不同数据库密码；`config-check` 默认模式仅 `WARN`（exit 0），只有 `--strict` 才失败。**生产性故障，但需先制造写权限故障才能触发** |
| 最小修复建议 | 在 `&&` 分支加 `else` 分支 `dp_warn`/计数失败，并在 §"Summary" 前若 `env_sync_failed>0` 则 `exit 1`；或让 `dp_update_env_key` 失败直接 `exit 1` |

### D-02【高】`env.sh` 在 macOS 默认 shell（zsh）下完全失效

| 项 | 内容 |
|---|---|
| 位置 | `scripts/dev/env.sh:29`、`:44`；根因在 `scripts/dev/lib/dev-env.sh:28` |
| 代码 | `env.sh:29` `_dp_env_self="${BASH_SOURCE[0]:-${(%):-%x}}"`；`dev-env.sh:28` `_dp_dev_env_self="${BASH_SOURCE[0]}"` |
| 原因 | zsh 中 `BASH_SOURCE` 未设置，`${BASH_SOURCE[0]}` 展开为空 → `dirname ""` = `.` → `cd ./../../..` → `DP_REPO_ROOT=/` → `DP_ENV_FILE=//.env.local`。`env.sh:29` 虽有 zsh 兜底，但**库文件 `dev-env.sh:28` 没有**，因此兜底无效 |
| 复现 | §4.6 前的 zsh 测试：`zsh -c 'source scripts/dev/env.sh'` → `DP_REPO_ROOT=[/]`、`[FAIL] Local config not found: .env.local`、`pipeline_len=0`。同一目录下 bash 正常（`pipeline_len=48`） |
| 影响 | **macOS 默认终端就是 zsh**。README/模板推荐的 `source scripts/dev/env.sh` 在默认环境下 100% 失败，且失败信息误导（说 `.env.local` 不存在） |
| 最小修复建议 | 2 处改动：①`dev-env.sh:28` 改为 `_dp_dev_env_self="${BASH_SOURCE[0]:-${(%):-%x}}"`；②`env.sh:44` 的 `for _dp_var in $DP_REQUIRED_VARS` 在 zsh 下**不做分词**（会把整串当一个变量名），需改为 `for _dp_var in $(printf '%s\n' "$DP_REQUIRED_VARS" | tr ' ' '\n')`。**两处均已在本轮隔离副本中验证通过**（§5 末"修复验证"） |
| 备注 | `bash -n` 无法检出此类问题；`shellcheck` 未安装 |

### D-03【高】`mysql_root_password` 无 Compose 挂载，生成物无法生效

| 项 | 内容 |
|---|---|
| 位置 | `deploy/compose/compose.infrastructure.yaml:29`（引用 `/run/secrets/mysql_root_password`）；`.env.local.example:23-26`（声称"init script 与 healthcheck 消费"）；`scripts/dev/secrets-gen.sh:145`（生成该文件） |
| 原因 | `compose.infrastructure.yaml` **没有 `secrets:` 顶层声明**，mysql 服务也**没有 `secrets:` 挂载**（实测 `docker compose config` 输出中 mysql 块 `secrets:` 为 `False`）。因此 `/run/secrets/mysql_root_password` 在容器内不存在 |
| 复现 | `docker compose --env-file ... config \| python3`（§3.10 命令）→ `mysql block contains "secrets:": False`。另：真实环境该文件**根本不存在**，`config-check` 却报 `[ OK ] secrets/mysql_root_password is present` |
| 影响 | ①MySQL healthcheck 依赖 `$(cat /run/secrets/mysql_root_password)`，文件缺失时 `mysqladmin` 以空密码连接 → **healthcheck 失败**（当前环境实际状态）；②F1-02B1 新增的 `mysql_root_password` 生成与校验是**空转**，给人"已配置"的错觉 |
| 归属说明 | 该 healthcheck 行由 `b04af4a`（2026-12-14）引入，`compose.infrastructure.yaml` **不在 F1-02B1 改动范围内**，属**既有缺陷被 F1-02B1 放大** |
| 最小修复建议 | 在 `compose.infrastructure.yaml` 增加顶层 `secrets: { mysql_root_password: { file: ./secrets/mysql_root_password } }` 并在 mysql 服务 `secrets:` 挂载；或改回用 `MYSQL_ROOT_PASSWORD` 环境变量做 healthcheck。**需确认后再动，涉及 Compose 变更** |

### D-04【中】`.env.local` 同步循环未覆盖认证类变量

| 项 | 内容 |
|---|---|
| 位置 | `scripts/dev/secrets-gen.sh:355` |
| 代码 | `for var in $(echo "$DP_DB_VARS" \| tr ' ' '\n'); do` |
| 原因 | 只遍历 `DP_DB_VARS`（6 个 DB 密码），未含 `DP_AUTH_VARS`（`IDENTITY_GATEWAY_TOKEN`、`IDENTITY_API_KEYS_YAML`）与 `NACOS_PASSWORD` |
| 复现 | §4.6 A/B、§4.7：删除 `identity_gateway_token` / `identity_api_keys.yaml` / `nacos_password` 后重跑，密钥文件更新而 `.env.local` 保持旧值；API Key 明文与 YAML 哈希不再匹配，`config-check` 仍 exit 0 |
| 影响 | 宿主进程与容器认证凭据不一致；API Key 场景下表现为 **401/403**，且现有检查工具完全静默 |
| 最小修复建议 | 将循环改为遍历 `$DP_DB_VARS $DP_AUTH_VARS`（并补 `NACOS_PASSWORD` → `nacos_password` 映射），或抽一张"变量↔文件"完整映射表复用 |

### D-05【中】`config-check` 不校验认证类变量与密钥文件的一致性

| 项 | 内容 |
|---|---|
| 位置 | `scripts/dev/config-check.sh:185`（第 5 节只遍历 `DP_DB_VARS`） |
| 原因 | 一致性检查范围与 D-04 相同，均限于 DB 密码 |
| 复现 | §4.7：`NACOS_AUTH_ENABLE=true` + `.env.local` 中 `NACOS_PASSWORD` 为空 → `[ OK ] Configuration is usable`，exit 0 |
| 影响 | D-04 造成的漂移无法被检测；开启 Nacos 认证后宿主机进程用空密码，故障在运行时才暴露 |
| 最小修复建议 | 第 5 节扩展到 `IDENTITY_GATEWAY_TOKEN`；Nacos 认证开启时校验 `NACOS_USERNAME`/`NACOS_PASSWORD` 与对应文件一致 |

### D-06【中】Doris 密码文件 mode `600`，UID 10001 容器不可读

| 项 | 内容 |
|---|---|
| 位置 | `scripts/dev/secrets-gen.sh:259-263` |
| 代码 | `dp_write_secret_file "platform.doris.datasource.password" "" 600` |
| 原因 | 未调用 `dp_make_container_readable`，而该文件被 `compose.doris-poc.override.yaml` 挂载进 3 个 UID 10001 服务 |
| 复现 | §4.2 生成后 mode 实测 `600`；对照其他 8 个挂载文件均为 `444`。真实环境当前为 `0644`（**偶然可用**） |
| 影响 | 执行生成脚本后 Doris POC 三服务读不到密码文件 → 启动失败或认证异常。当前真实环境因权限未收紧而**尚未暴露** |
| 最小修复建议 | 在 `:263` 后补 `dp_make_container_readable "platform.doris.datasource.password"` |

### D-07【低】`dp_update_env_key` 用 `awk -v` 传值会解释反斜杠转义

| 项 | 内容 |
|---|---|
| 位置 | `scripts/dev/lib/dev-env.sh:123-127` |
| 原因 | POSIX `awk -v` 对赋值做转义处理（`\t`→TAB、`\\`→`\`） |
| 复现 | 隔离副本：intended `back\slash\ttab\\double` → written `backslash<TAB>tab\double`（不一致） |
| 影响 | 仅当密钥值含反斜杠时触发。当前生成器只产生 hex，`--force` 与自动补齐路径不受影响；手工设置含反斜杠的密码会在此路径被破坏 |
| 最小修复建议 | 改用 `ENVIRON` 传值（`k="$key" v="$value" awk '...'`），避免 `-v` 转义 |

### D-08【低】`--force` 与 `nacos_username` 的计数语义不准确

| 项 | 内容 |
|---|---|
| 位置 | `secrets-gen.sh:124-130`、`:157-169`；`secrets-gen.ps1:153-155`、`:186-193` |
| 原因 | `ensure_secret` 在写入**之后**才用 `[ -f ... ]` 判断是否"已存在"，此时文件必然存在，故 `--force` 下永远走 `regenerated`；`nacos_username` 分支在 PowerShell 版不区分 `created`/`regenerated` |
| 复现 | 空白目录 `--force`：`created=1 kept=0 regenerated=11`（实际 12 个文件全为新建） |
| 影响 | 仅影响输出可读性，不影响正确性 |
| 最小修复建议 | 在调用生成器**之前**记录 `existed=$([ -f "$path" ] && echo 1 \|\| echo 0)`，据此分类 |

### D-09【低】`IDENTITY_API_KEYS_YAML` 环境变量值被原样写入 `.env.local`（无换行校验）

| 项 | 内容 |
|---|---|
| 位置 | `scripts/dev/secrets-gen.sh:289` |
| 代码 | `api_key="${IDENTITY_API_KEYS_YAML:-}"` → 参与 `cat > "$tmp" <<EOF` 展开 |
| 原因 | 未校验值中是否含换行/`=`，也未加引号 |
| 复现 | 设 `IDENTITY_API_KEYS_YAML=$'legit\nMYSQL_ROOT_PASSWORD=injected_root'`，重新生成 `.env.local` 后出现两行：`IDENTITY_API_KEYS_YAML=legit` 与 `MYSQL_ROOT_PASSWORD=injected_root`（后者覆盖前面的同名键） |
| 影响 | **未发现命令执行**（`$(...)` 被字面写入，未求值）。实际影响限于：能修改自身 shell 环境变量的人可污染 `.env.local`，需同时满足"`.env.local` 不存在"与"调用方已能设置该环境变量"，属**低危** |
| 最小修复建议 | 写入前拒绝含 `\n`/`\r` 的值并 `dp_warn`；或该分支仅接受 `^[A-Za-z0-9._-]+$` 形态 |

### D-10【低】`COMPOSE_FILE_SET` 为死变量，`DP_COMPOSE_FILE` 覆盖无效

| 项 | 内容 |
|---|---|
| 位置 | `scripts/dev/compose.sh:38`（赋值）vs `:46-47`（硬编码两个 `-f`） |
| 原因 | 变量计算后从未使用；注释声称"Compose 文件集可通过 `DP_COMPOSE_FILE` 覆盖，以便叠加 Doris POC" |
| 复现 | `DP_COMPOSE_FILE=/tmp/nonexistent.yaml ./scripts/dev/compose.sh config --quiet` → exit 0（覆盖被忽略） |
| 影响 | 注释误导；Doris POC / `compose.local.override.yaml` 无法通过该变量叠加，只能用裸 `docker compose`（从而绕过 `--env-file`，与 3.11 的单一入口目标冲突） |
| 最小修复建议 | 用 `IFS=':'` 拆 `COMPOSE_FILE_SET` 动态拼 `-f` 参数，或删除该变量并修正注释 |

### D-11【低】PowerShell 版缺少 `.env.local` 同步补齐逻辑

| 项 | 内容 |
|---|---|
| 位置 | `scripts/dev/secrets-gen.ps1:257-258` |
| 原因 | `.env.local` 存在时仅打印 `kept` 并跳过，无 D-04 对应的回填逻辑 |
| 影响 | Windows 上删除单个密钥后，`.env.local` 与密钥文件**永久不一致**，且无任何告警（比 Bash 版更差，Bash 至少对 DB 变量回填） |
| 最小修复建议 | 与 D-04 修复同步：抽出变量↔文件映射，在 `kept` 分支执行同样的 drift 检测与回填 |

### D-12【低】PowerShell 文件无 BOM 但含非 ASCII 字符

| 项 | 内容 |
|---|---|
| 位置 | `scripts/dev/secrets-gen.ps1:260` |
| 内容 | `'# Developer Edition — single local config entry.',`（U+2014 EM DASH） |
| 原因 | 文件为 UTF-8 **无 BOM**；Windows PowerShell 5.1 对无 BOM 文件按 ANSI 解码，该字符会变成乱码 |
| 影响 | 仅影响生成到 `.env.local` 的注释文本，**不影响变量解析**（`config-check` 与 Compose 均忽略注释）。`pwsh` 7 默认 UTF-8，无此问题 |
| 最小修复建议 | 改为 ASCII `--`，或为 `.ps1` 增加 UTF-8 BOM。**需在真实 Windows 上确认目标 PowerShell 版本后再决定** |

---

## 6. PowerShell 静态检查结果

> **本机无 `pwsh` / `powershell`**（`command -v` 均无输出）。**4 个 `.ps1` 从未被执行。**
> 以下仅为**静态**检查，**不得**据此声称 PowerShell 脚本已通过验证。

| 检查项 | 方法 | 结果 |
|---|---|---|
| 花括号平衡 | 去除注释/字符串后逐行统计 | 4 个文件 `final_depth=0`，从未出现负深度 ✅ |
| `param()` 块 | 人工审读 | 4 个文件语法形态正确（`[switch]`/`[string]`/`ValueFromRemainingArguments`）✅ |
| 编码 | `od -An -tx1` 前三字节 | 4 个文件均**无 BOM**，首字节 `3c 23 0a`（`<#\n`） |
| 非 ASCII | `grep -c '[^ -~]'` | `secrets-gen.ps1` **1 行**（见 D-12）；其余 3 个 **0 行** |
| 行尾 | `grep -c $'\r'` | 4 个文件均 **LF**（无 CRLF） |
| 与 Bash 语义对照 | 逐函数人工比对 | 主体一致，3 处偏差（见 §3.1、D-08、D-11） |

**明确声明**：以上**不构成** PowerShell 语法或运行时验证。`[ScriptBlock]::Create()`、`-NoExecute`、`PSScriptAnalyzer` 均无法在无 PowerShell 环境时使用。

---

## 7. 未验证事项

| 项 | 状态 | 说明 |
|---|---|---|
| **Windows 原生验证** | **未执行** | 本机无 Windows 环境、无 `pwsh`。4 个 `.ps1` **从未运行**。**保留为 Developer Edition 最终交付验收项，不阻塞当前开发，但不得宣称已通过。** |
| PowerShell 语法解析 | **未执行** | 无解释器，无法做 AST/parse 校验 |
| Windows ACL 实际生效 | **未验证** | `SetAccessRuleProtection` 仅代码层面 |
| Windows CRLF 下的实际运行 | **部分** | 仅验证了"CRLF 的 `.env.local` 被 bash/Compose 正确读取"（§4.8），未验证 PowerShell 生成路径 |
| `env.sh` 在真实交互式 zsh 中的行为 | **已证失败** | 非交互 `zsh -c` 已复现；交互式 shell 预期一致但未单独测 |
| 九服务宿主机启动 | **未执行** | 超出本轮范围 |
| 容器启停 | **未执行** | 按任务禁止 |
| 数据库连接/迁移 | **未执行** | 按任务禁止 |
| 真实环境 `--force` | **未执行** | 按任务禁止 |
| `docker ps` / 容器状态 | **不可用** | 沙箱内 docker socket 权限被拒；`docker compose config` 可用 |
| Doris POC 实际启动 | **未执行** | 需真实 Doris 实例 |
| `shellcheck` 静态分析 | **未执行** | 未安装 |

---

## 8. 是否发现阻断问题

**否。**

- 未发现真实密钥泄露（§4.17）。
- 未发现数据损坏或数据卷风险（§4.16 真实环境逐一字节未变）。
- 未发现命令注入导致的代码执行（D-09 仅字面写入）。
- 未发现路径穿越。

**但存在 2 项高优先级功能缺陷（D-02、D-03）**：前者使 macOS 默认 shell 下推荐命令 100% 失败；后者使 MySQL healthcheck 在当前真实环境即处于失败状态。二者均**不阻塞继续开发**，但**阻塞"本地开发开箱可用"这一目标**。

---

## 9. 最终判定

### **PARTIAL**

| 维度 | 评价 |
|---|---|
| Bash 核心契约 | ✅ 幂等、最小补齐、原子写入、缺失检测、Compose 解析均**实证通过** |
| Bash 边界正确性 | ⚠️ `.env.local` 同步范围不足（D-04/D-05）、写失败静默（D-01） |
| macOS 实际可用性 | ❌ 默认 shell（zsh）下 `env.sh` 失效（D-02） |
| 与 Compose 的实际对接 | ⚠️ `mysql_root_password` 未挂载（D-03）；`DP_COMPOSE_FILE` 覆盖无效（D-10） |
| PowerShell | ❌ **完全未执行验证**；且缺少 Bash 已有的同步逻辑（D-11） |
| 安全性 | ✅ 未发现注入/穿越/泄露；D-09 为低危 |
| 真实环境副作用 | ✅ **零**（§4.16） |

**判定说明**：若仅以"Bash 在 macOS 上可运行"为标尺，结论接近 PASS；但任务明确要求"验证 Bash 实现及 PowerShell 脚本的静态正确性"，而 PowerShell 仅完成静态检查、且静态检查已发现 3 处语义偏差，加之 D-02 使默认 macOS 使用路径失效，故综合判定 **PARTIAL**。

---

## 10. 修复验证（仅在隔离副本中进行，未改动仓库）

D-02 的两处修复已在 `/tmp` 隔离副本中验证：

```
# 修复 1：dev-env.sh:28
_dp_dev_env_self="${BASH_SOURCE[0]:-${(%):-%x}}"

# 修复 2：env.sh:44
for _dp_var in $(printf '%s\n' "$DP_REQUIRED_VARS" | tr ' ' '\n'); do
```

结果：

```
$ zsh -c 'source scripts/dev/env.sh; echo "pipeline_len=${#PIPELINE_DB_PASSWORD}"'
  [ OK ] Loaded .env.local: 1 file(s), all required variables present
  pipeline_len=48

$ bash -c 'source scripts/dev/env.sh; echo "pipeline_len=${#PIPELINE_DB_PASSWORD}"'
  [ OK ] Loaded .env.local: 1 file(s), all required variables present
  pipeline_len=48
```

**结论**：两行改动可同时修复 zsh 与保持 bash 兼容。**仓库内代码未修改**，等待确认后实施。

---

## 11. 建议的后续处置顺序

| 序 | 项 | 理由 |
|---|---|---|
| 1 | **D-02**（zsh） | 2 行改动，修复 macOS 默认路径，已验证 |
| 2 | **D-04 + D-05 + D-11**（同步范围 + 检查范围，Bash/PS 同步改） | 同一根因，一次改完避免两侧再次分叉 |
| 3 | **D-03**（mysql_root_password 挂载） | 涉及 Compose 变更，需先确认意图 |
| 4 | **D-06**（Doris mode） | 1 行改动 |
| 5 | **D-01**（写失败静默） | 需决定是 fail-fast 还是 warning |
| 6 | D-07 / D-08 / D-09 / D-10 / D-12 | 低危，可批量处理 |

**Windows 原生验证**：保留为 Developer Edition 最终交付验收项。**本轮不宣称 PowerShell 已通过。**

---

## 附录 A：本轮执行的验证命令（可复核）

```bash
# 基线
git rev-parse HEAD && git status --porcelain=v1 -uall

# 语法
for f in scripts/dev/lib/dev-env.sh scripts/dev/secrets-gen.sh scripts/dev/config-check.sh \
         scripts/dev/env.sh scripts/dev/compose.sh deploy/compose/create-local-secrets.sh; do
  bash -n "$f"; done

# 隔离全流程
T=$(mktemp -d)
bash scripts/dev/secrets-gen.sh --repo-root "$T"
bash scripts/dev/secrets-gen.sh --repo-root "$T"            # 幂等
bash scripts/dev/config-check.sh --repo-root "$T"

# 单密钥补齐 + 同步
rm "$T/deploy/compose/secrets/pipeline_db_password"
bash scripts/dev/secrets-gen.sh --repo-root "$T"

# 认证类变量同步（复现 D-04）
rm "$T/deploy/compose/secrets/identity_gateway_token"
bash scripts/dev/secrets-gen.sh --repo-root "$T"

# --force（仅隔离）
bash scripts/dev/secrets-gen.sh --repo-root "$T" --force

# zsh 兼容（复现 D-02）
zsh -c 'source scripts/dev/env.sh; echo "${#PIPELINE_DB_PASSWORD}"'
bash -c 'source scripts/dev/env.sh; echo "${#PIPELINE_DB_PASSWORD}"'

# Compose 变量解析（不启动容器）
docker compose --env-file "$T/.env.local" \
  -f deploy/compose/compose.infrastructure.yaml config --quiet

# Git 忽略
git check-ignore -v .env.local .env.local.example deploy/compose/secrets

# 真实环境未被触碰
ls -la deploy/compose/secrets/ && ls -l deploy/compose/.env && ls .env.local
```

## 附录 B：真实环境执行后状态（佐证零副作用）

```
$ ls -la deploy/compose/secrets/
drwxr-xr-x@ 14 waynegao staff  448 Dec 19 19:40 .          ← mode 仍 755，未被执行修正
-rw-------  64 Dec 17 09:20 data_service_db_password
-rw------- 423 Dec 19 21:30 identity_api_keys.yaml
-rw-------  48 Dec 19 19:40 identity_gateway_token
-r--r--r--  64 Dec 17 19:06 ingestion_db_password
-rw-r--r--  69 Dec 16 14:12 nacos-server.env
-rw-------   0 Dec 16 14:12 nacos_password
-rw-------   0 Dec 16 14:12 nacos_username
-rw-------  23 Dec 17 14:17 pipeline_db_password
-rw-r--r--   0 Dec 16 16:52 platform.doris.datasource.password
-rw-------  27 Dec 16 21:04 platform_management_db_password
-rw-------  64 Dec 16 14:17 task_control_db_password
-rw-------  64 Dec 16 14:12 worker_runtime_db_password
```

与执行前 `diff` **完全一致**；`.env.local` 仍不存在；`deploy/compose/.env` mtime 仍为 `Dec 19 10:44:55 2026`。
