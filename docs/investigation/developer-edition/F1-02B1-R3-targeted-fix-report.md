# F1-02B1-R3 定向修复报告

- 状态：**已完成当前环境可验证的 P1 修复，等待独立审查**
- 基线提交：`588753b8da82c42aa126440d13fc2897306b38a9`
- 分支：`feature/developer-edition`
- 报告性质：阶段执行记录（派生材料），不构成权威设计
- 关联权威文档：[F1-02B1 本地配置与密钥管理](F1-02B1-local-config-and-secrets.md)

本报告只记录 R3 对 R2 审查发现的修复。未进入 F1-02B2，未提交任何代码。

---

## 1. 修改文件清单

**共 10 个文件**（8 个修改，2 个新增）。

### 1.1 修改（8）

| # | 文件 | 行数 | 对应缺陷 |
|---|---|---|---|
| 1 | `scripts/dev/lib/dev-env.sh` | 580 | R3-01, R3-02, R3-03, R3-05 |
| 2 | `scripts/dev/secrets-gen.sh` | 835 | R3-01, R3-02 |
| 3 | `scripts/dev/secrets-gen.ps1` | 830 | R3-01, R3-02 |
| 4 | `scripts/dev/compose.sh` | 177 | R3-03, R3-06 |
| 5 | `scripts/dev/compose.ps1` | 159 | R3-03, R3-04 |
| 6 | `deploy/compose/compose.infrastructure.yaml` | 174 | R3-03 |
| 7 | `scripts/dev/tests/dev-config.test.sh` | 872 | R3-01, R3-02, R3-03, R3-05, R3-06 |
| 8 | `deploy/compose/create-local-secrets.sh` | 42 | R3-01（转发 `--confirm-fresh-env`） |

### 1.2 新增（2）

| # | 文件 | 行数 | 用途 |
|---|---|---|---|
| 9 | `scripts/dev/lib/compose-files.ps1` | 89 | R3-04：可点源的路径/分隔符处理库 |
| 10 | `scripts/dev/tests/dev-config.test.ps1` | 337 | R3-03/R3-04/R3-02：Windows 原生验证脚本 |

### 1.3 未修改（明确边界）

- `services/task-control/**` 下 6 个 Ingestion 文件（3 修改 + 3 新增）：**未触碰**
- `docs/investigation/developer-edition/F0-developer-edition-gap-assessment.md`：未触碰
- `deploy/compose/secrets/**`、`deploy/compose/.env`、真实 `.env.local`：未读写
- 无数据库结构、SQL、Flyway、Doris Schema 变更
- 无 `config-check.sh` / `config-check.ps1` / `env.sh` / `env.ps1` 的语义变更（仅被 `dev-env.sh` 的公共改动间接影响）

---

## 2. 缺陷根因与修复

### R3-01 保护已有数据库密码和 MySQL 数据卷

**根因。** `ensure_secret()` 只检查 secret 文件本身：

```bash
if [ "$FORCE" -eq 0 ] && dp_secret_file_is_valid "$name"; then ... fi
# 文件不存在 -> 直接生成新密码
existing="$("$generator")"
```

`.env.local` 在这个判断中完全缺席。因此删除（或从未生成）某个 secret 文件后，脚本会静默生成新密码，并在镜像阶段把它写回 `.env.local`（`WROTE_SECRETS` 分支），把唯一记录着旧密码的地方覆盖掉。已用旧密码初始化的 MySQL 数据卷随即无法认证，且密码不可恢复。

**修复。** 引入三级解析顺序，并新增显式门槛：

1. **secret 文件有效** → 保留（原行为）。
2. **`.env.local` 有有效值** → 用它补建缺失的 secret，`ADOPTED` 计数，且**不**加入 `WROTE_SECRETS`（避免镜像阶段把它当成"更新的真相"反向覆盖 `.env.local`）。
3. **两边都没有** → 只有通过全新环境门槛才生成。

门槛 `assert_generation_allowed()` 的三态判定：

| MySQL 卷状态 | 判定 | 行为 |
|---|---|---|
| `absent` | 可证明全新 | 允许生成 |
| `present` | 可能已有旧密码 | **失败关闭**，提示恢复旧配置或 `--confirm-fresh-env` |
| `unknown`（docker 不可用/daemon 不可达） | 无法证明 | **失败关闭**，要求 `--confirm-fresh-env` |

卷探测只使用 `docker volume ls`（只读）。全仓库已核验：`scripts/` 与 `deploy/` 中不存在 `docker volume rm|create|prune`。

生成前的 `preflight_volume_bound_credentials()` 在任何写入之前完成判定，因此不会出现"写了 5 个密钥后第 6 个失败"的半成品状态。门槛只作用于 7 个**卷绑定**凭据（root + 6 个 DB 密码）；`nacos_password`、`identity_gateway_token` 等本地令牌不作用于数据库，仍可正常再生。

`--force` 语义保持不变（明确轮换 + 保留数据卷失效警告），只是绕过采纳逻辑。

### R3-02 敏感文件写入权限与原子替换顺序

**根因。** 两处都是"先写内容、后收紧权限"：

- `dp_update_env_key()`：`awk > "$tmp"` 以 umask 派生权限创建临时文件（典型 0644），内容（含全部凭据）写入后才 `mv`，`chmod 600` 甚至发生在 `mv` **之后**——正式文件先以宽权限落地再被修补。
- `write_env_local()`：同样先 `cat > "$tmp"` 再 `mv`，`chmod 600` 在 `mv` 之后。
- `dp_write_secret_file()`：内容先写入，之后才 `chmod`。
- PowerShell `Write-SecretFile` / `Set-EnvKey` / `.env.local` 写入：`WriteAllText` → `Move-Item` → `Set-SecretAcl`，ACL 施加在**已替换**的正式文件上，且从不回读验证。

**修复。** 抽出两个 Bash 原语，把顺序固化：

- `dp_private_temp_for()`：在 `umask 077` 子 shell 中 `: > "$tmp"` 创建空文件（内核直接 0600），随后用 `dp_file_mode()` **回读验证**是否为 600；不是则 `chmod` 后再验证，仍失败就删除临时文件返回非零。
- `dp_commit_private_temp()`：在 `mv` **之前**把临时文件收紧到目标模式并回读验证；`mv` 之后只做校验、不做修补。

三个写入点（`dp_update_env_key`、`dp_write_secret_file`、`write_env_local`）全部改为「建私有临时 → 写内容 → 收紧并验证 → 替换」。任一环节失败即删除临时文件，原文件内容与权限保持不变。

PowerShell 侧新增 `Protect-PrivateFile`（`Set-SecretAcl` + `Test-SecretAcl` 回读）与 `Test-SecretAcl`（校验 `AreAccessRulesProtected` 且无其他主体的 Allow 规则），并把 `Write-SecretFile`、`Set-EnvKey`、`.env.local` 写入改为：`Create` 空文件 → `Protect-PrivateFile` 验证 → `WriteAllText/Lines` → 再验证 → `Move-Item`。

顺带修正一处计数缺陷：`nacos-server.env` 原先在写入**之后**才检查文件是否存在，导致全新环境被记为 `regenerated` 而非 `created`。

### R3-03 严格封闭 Compose 应用服务入口

**根因。** 原实现有两个真实绕过路径：

1. `DP_COMPOSE_FILE` 可替换整个基础文件集，仅靠文件名后缀 `compose.yaml` 拦截——`cp compose.yaml infra.yaml` 即可绕过（R2 测试已证实会带出 9 个应用服务）。
2. `DP_COMPOSE_EXTRA_FILES` 叠加任意文件时没有任何服务级校验。

此外 `compose.infrastructure.yaml` **根本没有 Nacos**，而 `.env.local.example` 默认 `NACOS_DISCOVERY_ENABLED=true` 指向 `127.0.0.1:8848`——文档描述的本地流程指向一个没人启动的注册中心。

**修复。** 三层强制，按服务名而非文件名判定：

1. **固定基础文件集。** `DP_COMPOSE_FILE` 降级为兼容 shim：解析后必须等于 `deploy/compose/compose.infrastructure.yaml`，否则 exit 2。
2. **服务集合 allowlist。** 用 `docker compose ... config --services` 回读**实际解析出的服务集合**，逐项比对 `DP_INFRA_SERVICES="mysql kafka kafka-topic-init nacos doris"`；出现任何应用服务立即 exit 2 并列出违规项。这一步发生在 `exec docker` 之前，`config` 子命令同样受限。
3. **改名无效。** 因为判定依据是服务名，把 `compose.yaml` 改名成任何名字都无济于事。

Nacos 从 `compose.yaml` 迁入基础设施定义（含 `MODE: standalone`、`127.0.0.1:8848` 端口、`nacos-server.env`、readiness healthcheck、`data-platform_nacos-data` 卷）。卷名沿用应用文件原本会生成的 `data-platform_nacos-data`，避免既有的 Nacos 数据目录被孤立。`doris` 也列入 allowlist，使 `compose.doris-poc.yaml` 可独立叠加而**无需**加载应用 compose——这正是 R3-03 第 7 条的要求。

### R3-04 Windows PowerShell Compose 路径处理

**根因。** `($fileSet -split ':')` 无条件按冒号拆分，`C:\repo\a.yaml` 被切成 `C` 和 `\repo\a.yaml`；且 `$env:DP_COMPOSE_FILE` 用 `:` 分隔多个文件在 Windows 上本身就不可表达。

**修复。** 新增 `scripts/dev/lib/compose-files.ps1`，提供两个纯函数：

- `Split-ComposeFileList`：逐字符扫描，仅当「当前段长度为 1、首字符是字母、下一字符是 `\` 或 `/`」时把冒号视为盘符的一部分，否则作为分隔符。
- `Resolve-ComposePath`：显式匹配 `^[A-Za-z]:[\\/]` 判定盘符绝对路径。**这一点在测试中抓到一个真实缺陷**：`[System.IO.Path]::IsPathRooted('C:\x')` 在 Linux 上返回 `$false`，原实现会让同一配置在不同平台解析出不同结果；改为显式正则后行为跨平台一致。

`compose.ps1` 用 `System.Collections.Generic.List[string]` + `$argList += @('-f', $f)` + `docker @argList` 数组 splatting，路径含空格时仍是单个参数。把逻辑放进可点源的库文件还有一个必要原因：`compose.ps1` 以 `exit` 结束，无法被测试点源；此前只能靠字符串切片 + `Invoke-Expression`，既脆弱又不可靠。

### R3-05 修复 Linux 权限测试

**根因。** 测试里 `stat -f '%Lp' ... || stat -c '%a' ...` 的写法假设「GNU/Linux 上 `stat -f` 不会失败」。实测在 Linux 上 `stat -f` 是**成功退出**的（它被解释为文件系统信息查询，只是输出到 stderr 且内容无意义），因此该写法并不能判断 BSD stat 是否可用。同时测试自己复制了一份跨平台逻辑，与库里的 `dp_file_mode()` 形成两套实现。

**修复。**

- 测试改为复用 `dp_file_mode()`（经 `file_mode()` 包装），不再自建 `stat` 分支。
- 用 `stat` 替身分别驱动两条分支：`/tmp/dp-stat-gnu/stat`（只认 `-c`）与 `/tmp/dp-stat-bsd/stat`（只认 `-f`），**在任意平台上都能实际命中对应分支**；再加一个两者都失败的替身，验证返回空串而非伪造值。
- 新增 root 检测：`id -u` 为 0 时跳过权限断言并说明原因（root 绕过普通用户写权限限制）。
- 不可写目录先做前提校验（`0500` 目录是否真的不可写），前提不成立就 skip 而不是假通过。
- 所有故障注入使用 `PATH` 替身，不依赖文件属主身份。

### R3-06 Compose 参数和路径安全

**根因。** `COMPOSE_F_ARGS="$COMPOSE_F_ARGS -f $compose_file"` 是字符串拼接，末尾 `$COMPOSE_F_ARGS` 依赖未加引号展开来分词；路径含空格即被拆开，且 `set -u` 下 `for x in $VAR` 的分词行为在不同 shell 间不一致。

**修复。** 改为 Bash 数组（Bash 3.2 支持）：

```bash
COMPOSE_FILES=(); COMPOSE_FILES+=("$DP_INFRA_COMPOSE_FILE")
COMPOSE_ARGS=(compose --project-name "$PROJECT_NAME" --env-file "$DP_ENV_FILE")
for f in "${COMPOSE_FILES[@]}"; do COMPOSE_ARGS+=(-f "$f"); done
exec docker "${COMPOSE_ARGS[@]}" "$@"
```

`DP_COMPOSE_EXTRA_FILES` 仍按 `:` 拆分（与 Compose 的 `COMPOSE_FILE` 约定一致），但只对分隔符拆分、不再对路径二次分词，用 here-string 而非 `for ... in $(...)`。`set --` 刻意不用，因为它会覆盖脚本自身的 `"$@"` 从而吞掉子命令（`config --services`）。

---

## 3. 新增测试及实际结果

### 3.1 测试增量

`scripts/dev/tests/dev-config.test.sh` 由 R2 的约 40 项断言扩展到 **131 项**，新增段落：

| 段落 | 覆盖 |
|---|---|
| 2b | R3-01 单密钥缺失补建、多密钥缺失不轮换、补建后 `config-check` 一致 |
| 2c | R3-01 卷状态未知 / 卷存在 两种失败关闭，且失败时不写 `.env.local`、不写 secret |
| 2d | R3-01 可证明全新时初始化成功、`--force` 轮换 + 警告 + `regenerated=12`、脚本无卷写操作 |
| 9a | R3-05 GNU/BSD 两条 `stat` 分支实际命中、两者皆失败时返回空 |
| 9b | R3-02 权限收紧失败注入（内容/权限不变、无残留、非零退出）、`dp_update_env_key` 单独注入、写入顺序审计 |
| 9b2 | R3-05 非 root 前提校验、`0500` 目录真实不可写 |
| 10 / 10b | R3-03 默认入口含 mysql/kafka/kafka-topic-init/nacos、排除 9 个应用服务、`DP_COMPOSE_FILE` 与改名文件绕过被拒、`DP_COMPOSE_EXTRA_FILES` 引入应用服务被拒、Doris POC 独立叠加成功、R3-06 含空格路径与子命令参数 |

新增 `scripts/dev/tests/dev-config.test.ps1`（**66 项**）：静态解析 5 个 PS 脚本、盘符路径与空格路径的纯函数测试、allowlist 静态校验、ACL 顺序静态审计、R3-01 静态审计，以及（docker 可用时）默认入口服务集合、`DP_COMPOSE_FILE`/`DP_COMPOSE_EXTRA_FILES` 绕过拒绝、含空格路径行为测试。

### 3.2 实际执行结果

| 环境 | 命令 | 结果 |
|---|---|---|
| macOS 26 (Darwin 25.6, arm64) | `bash scripts/dev/tests/dev-config.test.sh` | **130 通过 / 0 失败 / 1 跳过**，exit 0 |
| macOS `/bin/bash` 3.2.57 | 同上 | **130 通过 / 0 失败 / 1 跳过**，exit 0 |
| Linux（非 root uid 1000, GNU coreutils 8.32） | 同上 | **98 通过 / 0 失败 / 2 跳过**，exit 0 |
| PowerShell 7.4.2 (Linux amd64) | `pwsh -File scripts/dev/tests/dev-config.test.ps1` | **65 通过 / 0 失败 / 0 跳过**，exit 0 |

跳过项说明：

- macOS 的 `Linux 专用 stat 分支未在 Darwin 上执行` —— 该分支已由 9a 的 `stat` 替身在 macOS 上实际命中，此 skip 只是保留原平台的说明性标记。
- Linux 的 `docker 不可用` 与 `zsh 不可用` —— 该容器内无 docker CLI、无 zsh；Linux 上 docker 分支**未执行**。

### 3.3 各验收项对应结果

| 验收要求 | 状态 | 证据 |
|---|---|---|
| 1. Bash 3.2 语法检查 | 通过 | 7 个脚本 `/bin/bash -n` 全部 OK；无 `declare -A`/`mapfile`/`${var,,}` 等 4.x 构造 |
| 2. macOS Bash 测试 | 通过 | 130 通过 / 0 失败 |
| 3. Linux 非 root 用户测试 | **部分**（bash 已执行，docker 分支未执行） | 98 通过 / 0 失败 / 2 跳过 |
| 4. MySQL Root 旧密码保护回归 | 通过 | 段落 2b/2c/2d 共 25 项 |
| 5. 敏感文件权限失败注入 | 通过 | 段落 9b 共 14 项 |
| 6. Compose 应用服务绕过 | 通过 | 段落 10 共 28 项（macOS 实测 docker compose v5.5.1） |
| 7. Windows PowerShell 静态检查 | 通过 | 5 个脚本解析无错误；PS 测试 65 通过 |
| 8. Windows 原生验证步骤 | 已提供，**未在 Windows 上执行** | 见 §5 |

---

## 4. 未执行测试与环境限制

必须明确标注为**未执行**：

1. **Windows 原生执行。** 本机无 Windows、无 `pwsh`。所有 PowerShell 结果均来自 Linux 上的 PowerShell 7.4.2（amd64 仿真）。Windows PowerShell 5.1 **完全未执行**。
2. **Windows 上的真实 ACL 行为。** `Set-Acl` / `AreAccessRulesProtected` 在 NTFS 上的实际效果未验证；Linux 上 ACL 相关分支为 `Set-SecretAcl` 的失败路径（NTFS 语义不存在）。
3. **Windows 上的 docker 行为测试。** `dev-config.test.ps1` 的 docker 段落在 Linux amd64 + Docker Compose 2.40.3 上执行；Windows 上的 Docker Desktop 未执行。
4. **Linux 上带 docker 的 bash 测试。** 容器内无法以非 root 身份访问 root:root 的 docker socket；以 root 运行时违反 R3-05 的前提。按要求跳过。
5. **真实数据卷迁移。** 未在任何真实 MySQL 卷上验证 `--confirm-fresh-env` 的后果；该路径只以 `docker` 替身模拟。
6. **`--force` 对真实卷的破坏性。** 只验证了"生成新密码 + 打印警告 + 不动卷"，未验证真实容器随后的认证失败（需启动容器，超出边界）。

环境限制：`mcr.microsoft.com/powershell` 在 arm64 上以 QEMU 仿真 amd64 运行时，.NET 会在进程退出阶段崩溃（`PAL_SEHException` / `assertion failed`）。已通过 `DOTNET_EnableWriteXorExecute=0` + `DOTNET_TieredCompilation=0` 规避，测试结果完整可读，但该现象本身不是被测代码的问题。

---

## 5. Windows 原生验证所需命令与步骤

```powershell
# 0. 前置：Windows 10/11 + Docker Desktop（含 Compose v2）+ JDK 21
#    Git Bash / WSL 均不需要。

# 1. 解析与静态/行为测试（不需要 docker 也可跑前 46 项）
pwsh -NoProfile -File .\scripts\dev\tests\dev-config.test.ps1

# Windows PowerShell 5.1 亦可：
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\dev\tests\dev-config.test.ps1

# 仅静态检查（无 Docker Desktop 时）
pwsh -NoProfile -File .\scripts\dev\tests\dev-config.test.ps1 -SkipDocker

# 2. 逐个脚本语法解析（应全部输出 PARSE OK）
pwsh -NoProfile -Command @'
foreach ($f in @('scripts/dev/compose.ps1','scripts/dev/secrets-gen.ps1',
                 'scripts/dev/config-check.ps1','scripts/dev/env.ps1',
                 'scripts/dev/tests/dev-config.test.ps1')) {
  $t=$null;$e=$null
  [System.Management.Automation.Language.Parser]::ParseFile((Resolve-Path $f),[ref]$t,[ref]$e)|Out-Null
  if ($e.Count -eq 0) { "PARSE OK   $f" } else { $e | % { "PARSE FAIL $f line $($_.Extent.StartLineNumber): $($_.Message)" } }
}
'@

# 3. 盘符路径必须作为单个参数（关键 R3-04 回归）
pwsh -NoProfile -Command @'
. .\scripts\dev\lib\compose-files.ps1
$p = 'C:\Users\dev\data platform\deploy\compose\compose.infrastructure.yaml'
$r = @(Split-ComposeFileList $p)
"count=$($r.Count)  value=[$($r[0])]"   # 期望 count=1 且 value 完整保留盘符与空格
'@

# 4. 生成虚构凭据并验证 Compose 边界（在隔离目录中，勿指向真实仓库）
#    见 dev-config.test.ps1 第 6 段，它会在 %TEMP% 下建隔离仓库并使用假凭据。

# 5. ACL 顺序验证：确认临时文件先被收紧、再被替换
#    dev-config.test.ps1 第 4 段对 Write-SecretFile / .env.local 写入做静态顺序审计。
```

**注意。** 上述步骤 1–2、3 已在 Linux PowerShell 7.4.2 上实际通过；**在 Windows 上尚未执行**。Windows PowerShell 5.1 与 Windows ACL 语义需要独立审查者在 Windows 环境确认。

---

## 6. Git 与工作区状态

- HEAD：`588753b8da82c42aa126440d13fc2897306b38a9`（与基线一致，未变更）
- 本轮**未执行**任何 `git add` / `commit` / `push` / `reset` / `stash` / `checkout`
- 工作区改动全部为未暂存（`M`）或未跟踪（`??`），与 R2 交付时的形态一致
- `git status` 中新增条目仅限本报告与 `scripts/` 下的新文件

`git status --porcelain` 摘要：

```
 M .gitignore
 M .run/.env.local.example
 M deploy/compose/.env.example
 M deploy/compose/compose.infrastructure.yaml
 M deploy/compose/create-local-secrets.sh
 M deploy/environments/.env.local.example
 M services/task-control/.../ingestion/IngestionRecordAcceptedService.java   (R3 未触碰)
 M services/task-control/.../ingestion/IngestionSourceRouteValidator.java    (R3 未触碰)
 M services/task-control/.../ingestion/IngestionSourceRoutes.java            (R3 未触碰)
?? .env.local.example
?? docs/investigation/developer-edition/F0-developer-edition-gap-assessment.md
?? scripts/
?? services/task-control/.../ingestion/IngestionSourceRouteContract.java     (R3 未触碰)
?? services/task-control/.../ingestion/IngestionSourceRouteCiContractTest.java (R3 未触碰)
?? services/task-control/.../ingestion/IngestionSourceRouteContractTest.java  (R3 未触碰)
```

---

## 7. 是否触碰真实密钥、数据库、容器和数据卷

| 对象 | 是否触碰 | 说明 |
|---|---|---|
| 真实 `.env.local` | **否** | 仓库根目录本就不存在该文件；所有测试使用 `mktemp -d` 隔离目录 |
| `deploy/compose/secrets/**` | **否** | 测试前显式 `rm -rf` 隔离副本中的该目录；真实目录 mtime 仍为 Dec 17/19（本轮之前） |
| `deploy/compose/.env` | **否** | 隔离副本中删除；真实文件 mtime 仍为 Dec 19 10:44 |
| MySQL / 任何数据库 | **否** | 未连接、未执行 SQL、未迁移 |
| Docker 容器 | **未操作项目容器** | 仅运行临时 `pwsh` / `mysql:8.0.46` 验证容器并 `--rm`；未启停任何 `data-platform-*` 服务 |
| 数据卷 | **否** | 仅 `docker volume ls`（只读）；全仓库无 `volume rm/create/prune` |
| `docker compose down -v` | **否** | 未执行 |

> 注：验证过程中启动过若干临时容器（`mcr.microsoft.com/powershell`、`mysql:8.0.46`，均 `--rm`）。其中部分因 QEMU 仿真崩溃或 socket 权限问题挂起，已逐个 `docker stop` 清理。这些是验证工具容器，不涉及项目服务与数据卷。

---

## 8. 剩余风险

### 高

1. **Windows 全链路未验证。** PowerShell 的 ACL 顺序、盘符路径、`Set-Acl` 在 NTFS 上的真实效果，只在 Linux PowerShell 7.4.2 上验证过纯函数与静态顺序。Windows PowerShell 5.1 差异（如 `[ordered]@{}` 行为、`$IsWindows` 可用性、`Set-StrictMode` 下的属性访问）未确认。
2. **`--confirm-fresh-env` 可被误用。** 它是一个人为断言，无法在技术上防止开发者在**有数据**的卷上使用。脚本已打印明确警告，但这是设计上的信任边界，不是可强制约束。

### 中

3. **`docker compose config --services` 作为安全边界的依赖。** 每次调用 compose 入口都会多一次 `docker compose config` 解析（约 1–2 s）。若 docker daemon 不可用，脚本会直接失败而非降级——这是有意的 fail-closed，但会让"只想看 `ps`"的离线场景变慢/失败。
4. **`DP_COMPOSE_FILE` 已实质废弃。** 只接受指向固定基础设施文件的取值。若存在外部脚本依赖它切换文件集，会得到 exit 2。仓库内已无此类依赖（已 grep 确认），但仓库外（个人 alias、IDE 配置）无法确认。
5. **Nacos 卷名沿用 `data-platform_nacos-data`。** 若此前有人用 `compose.yaml` 的 project 名启动过 Nacos，卷可复用；若用过其他 project 名，会出现新的空卷，旧数据不会自动迁移。
6. **`dp_file_mode` 在极端 umask/ACL 环境下可能返回空串。** `dp_private_temp_for` 会把空串当作"不是 600"从而尝试 `chmod` 并最终失败关闭——安全但会阻止生成。已由 9a 的"两者皆失败返回空"用例覆盖语义。

### 低

7. **`nacos-server.env` 的 `NACOS_AUTH_TOKEN` 未做长度校验。** `dp_rand_hex 48` 产生 96 个 hex 字符，远超 Nacos 要求的 32 字节，但脚本未显式断言。
8. **`preflight_volume_bound_credentials` 的提示列出全部 7 个变量名。** 只输出变量名不输出值，但会暴露"哪些凭据缺失"，属可接受的信息量。
9. **测试套件运行时间约 60 s（macOS）/ 19 s（Linux）。** 主要耗时在 docker compose 解析与多次密钥生成。

---

## 9. 停止条件确认

- 所有**可在当前环境验证**的 P1 缺陷（R3-01…R3-06）已完成修复与定向测试
- 未进入 F1-02B2
- 未提交任何代码，等待独立审查

**需要独立审查者重点复核**：Windows 原生行为（§5 步骤未在 Windows 执行）、`--confirm-fresh-env` 的信任边界是否可接受、以及 `DP_COMPOSE_FILE` 降级为 shim 是否会影响仓库外用法。
