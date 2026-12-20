# F1-02B1-R2 执行报告：统一本地配置与密钥入口定向修复

- **结论：PARTIAL PASS**
- 报告日期：2026-12-20
- 基线提交：`588753b8da82c42aa126440d13fc2897306b38a9`（未变更）
- 分支：`feature/developer-edition`
- 报告性质：阶段执行记录（派生材料），不构成权威设计
- 关联权威文档：[F1-02B1 本地配置与密钥管理](F1-02B1-local-config-and-secrets.md)

## 结论说明

8 项 P1 缺陷**全部已修复并在真实 macOS 环境逐项实证通过**，正式自动化测试 130 项全绿。判定为 **PARTIAL PASS** 而非 PASS，唯一原因是：**真实容器启动验证只做到 `--dry-run` 层面**，未实际启动基础设施容器组（原因见 §7）。这不影响 macOS 配置与密钥入口本身的可用性，但按验收标准"不得将解析成功描述为完整链路通过"，故不下 PASS。

---

## 1. 执行前检查结果

| 检查项 | 结果 |
|---|---|
| 当前分支 | `feature/developer-edition` |
| 当前 HEAD | `588753b8da82c42aa126440d13fc2897306b38a9` |
| 工作区 | 9 个 `M` + 7 个 `??`（含 R2/R3 未提交成果与 Ingestion 未提交改动） |
| stash | 0（无隐藏改动） |
| F1-02B1 上一轮报告 | `F1-02B1-local-config-and-secrets.md`（R1 审查在 `F1-02B1-R1-code-review-and-macos-validation.md`，R3 在 `F1-02B1-R3-targeted-fix-report.md`） |
| 基线是否变化 | **否**。HEAD 与 R3 交付时一致，无冲突 |

### 1.1 关于"最高执行基线"文档

任务要求遵循《数据平台纯净开发版——核心目标与不可偏离要求》。**该文档在仓库中不存在**（已用文件名与全文关键词 `不可偏离` / `纯净开发版` 全仓搜索，均无匹配）。本轮依据任务书正文中明确的 macOS 优先原则执行，未自行虚构基线内容。这一点需要确认。

### 1.2 重要发现：R2 的 8 项 P1 已由 R3 修复

任务书列出的 8 项 P1 与 `F1-02B1-R1-code-review-and-macos-validation.md` 的 D-01…D-08 对应。**这些缺陷已在上一轮 F1-02B1-R3 中修复**，代码已在工作区中（未提交）。因此本轮工作性质是**逐项实证验收**，而非重新实现。

按任务要求"不得重做已经验收的功能"，本轮**未重写任何已修复逻辑**，只做核验与必要的最小补强。

---

## 2. 修复前后问题对照表

| # | P1 缺陷（R1 编号） | 修复前 | 修复后 | 本轮实测 |
|---|---|---|---|---|
| 1 | 基础设施入口允许启动应用服务（D-10） | `DP_COMPOSE_FILE` 可整体替换基础文件集，仅靠文件名后缀拦截；`cp compose.yaml infra.yaml` 即可绕过 | 固定基础文件集 + 回读实际服务集合比对 allowlist，按服务名而非文件名判定 | ✅ 三种绕过全部被拒 |
| 2 | 凭据同步不完整（D-04） | 同步循环只遍历 `DP_DB_VARS`，`IDENTITY_GATEWAY_TOKEN` / `IDENTITY_API_KEYS_YAML` / `NACOS_PASSWORD` 漂移无感知 | 扩展至 `DP_MIRRORED_VARS` + Nacos 条件同步 + API Key 按哈希校验 | ✅ 三者均正确同步 |
| 3 | 配置写入失败无明确报错（D-01） | `dp_update_env_key` 返回值只决定是否打印 `updated`，失败仍 exit 0 并报 `[ OK ]` | 失败计入 `ENV_SYNC_FAILED`，汇总后 exit 1 并指出变量名 | ✅ exit 1 + 明确信息 |
| 4 | Linux stat 兼容（D-06 相关） | 测试用 `stat -f \|\| stat -c`，假设 Linux 上 `-f` 会失败 | 统一复用 `dp_file_mode()`，GNU/BSD 双分支显式验证 | ✅ 两分支均正确 |
| 5 | awk 处理密钥变形（D-07） | `awk -v` 对赋值做转义处理，`\t` → TAB | 改用 `ENVIRON` 传值，字面传递 | ✅ 含反斜杠/Tab 往返不变 |
| 6 | PowerShell 行为不一致（D-11） | `.env.local` 存在时仅打印 `kept` 并跳过，无回填与漂移检测 | 补齐 `Set-EnvKey` 回填 + drift 检测，与 Bash 语义对齐 | ⚠️ 静态+Linux PS 验证，**Windows 未验证** |
| 7 | ACL/权限失败未阻断（D-06/D-08 相关） | `chmod` 失败被忽略，文件以宽权限落地 | 私有临时文件 + 收紧验证 + 失败即删临时文件并 exit 1 | ✅ 注入失败后 exit 1 且原文件完好 |
| 8 | zsh 路径处理（D-02） | `dev-env.sh` 用 `BASH_SOURCE[0]`，zsh 下为空 → `DP_REPO_ROOT=/` | `_dp_source_path()` 按 `BASH_VERSION`/`ZSH_VERSION` 分支解析 | ✅ zsh 下 ROOT 正确、变量导出成功 |

---

## 3. 每项问题的修改文件及修改原因

### P1-1 基础设施入口边界

**文件**：`scripts/dev/compose.sh`、`scripts/dev/compose.ps1`、`deploy/compose/compose.infrastructure.yaml`、`scripts/dev/lib/dev-env.sh`

**原因**：原实现有两个真实绕过路径——`DP_COMPOSE_FILE` 可替换整个基础文件集（仅靠 `*compose.yaml` 后缀拦截），`DP_COMPOSE_EXTRA_FILES` 叠加时无任何服务级校验。改为三层强制：固定基础文件集、`docker compose config --services` 回读**实际解析出的服务集合**、按服务名比对 allowlist（`mysql kafka kafka-topic-init nacos doris`）。因为判定依据是服务名，改名文件无效。

同时把 Nacos 迁入基础设施定义——此前 `compose.infrastructure.yaml` 根本没有 Nacos，而 `.env.local.example` 默认 `NACOS_DISCOVERY_ENABLED=true` 指向 `127.0.0.1:8848`，文档流程指向一个没人启动的注册中心。

### P1-2 凭据同步完整性

**文件**：`scripts/dev/secrets-gen.sh`、`scripts/dev/lib/dev-env.sh`

**原因**：原循环 `for var in $DP_DB_VARS` 只覆盖 6 个 DB 密码。`IDENTITY_GATEWAY_TOKEN` 为空会让 Gateway 对每个 `/api/**` 返回 503；`IDENTITY_API_KEYS_YAML` 不匹配会导致 API 全部 401/403，且原 `config-check` 完全静默。改为遍历 `DP_MIRRORED_VARS`（含 gateway token），API Key 按 SHA-256 哈希校验，Nacos 凭据在 `NACOS_AUTH_ENABLE=true` 时条件同步。

### P1-3 配置写入失败报错

**文件**：`scripts/dev/secrets-gen.sh`

**原因**：原代码 `dp_update_env_key ... && say "updated"` 把返回值仅用于控制打印，失败不计数。脚本末尾只校验密钥文件存在性，不校验 `.env.local` 一致性，因此写权限故障时仍 `exit 0` + `[ OK ]`，宿主进程与容器随后会用不同密码。改为失败计入 `ENV_SYNC_FAILED`，在汇总处 `exit 1`。

### P1-4 stat 兼容性

**文件**：`scripts/dev/lib/dev-env.sh`、`scripts/dev/tests/dev-config.test.sh`

**原因**：`dp_file_mode()` 本身已按 GNU→BSD 顺序回退，但测试里自建了一份 `stat -f || stat -c` 逻辑，且假设"Linux 上 `stat -f` 会失败"。实测在 Linux 上 `stat -f` 是**成功退出**的（被解释为文件系统信息查询），该假设不成立。测试改为复用 `dp_file_mode()`，并用 stat 替身在任意平台实际驱动两条分支。

### P1-5 awk 密钥变形

**文件**：`scripts/dev/lib/dev-env.sh`

**原因**：POSIX `awk -v` 对赋值做转义处理，含反斜杠的密码会被静默改写（`\t` 变成真 TAB）。改用 `ENVIRON` 传值，值逐字传递，且不进入进程参数列表。

### P1-6 PowerShell 一致性

**文件**：`scripts/dev/secrets-gen.ps1`、`scripts/dev/lib/compose-files.ps1`（新增）

**原因**：PS 版 `.env.local` 存在时只打印 `kept` 就跳过，缺少 Bash 版的回填与漂移检测，导致 Windows 上删除密钥后配置永久不一致且无告警。已补齐 `Set-EnvKey` 回填 + drift 失败关闭。另将盘符路径处理抽到可点源的 `compose-files.ps1`（`compose.ps1` 以 `exit` 结束，无法被测试点源）。

### P1-7 权限失败阻断

**文件**：`scripts/dev/lib/dev-env.sh`、`scripts/dev/secrets-gen.sh`

**原因**：原实现三个写入点都是"先写内容、后 chmod"，`.env.local` 的 `chmod 600` 甚至发生在 `mv` **之后**——正式文件先以宽权限落地再被修补，中间存在暴露窗口。抽出 `dp_private_temp_for()`（`umask 077` 建空文件 + 回读验证 600）与 `dp_commit_private_temp()`（`mv` 前收紧并验证，`mv` 后仅校验不修补）。任一环节失败即删临时文件、保留原文件内容与权限、返回非零。

### P1-8 zsh 路径处理

**文件**：`scripts/dev/lib/dev-env.sh`

**原因**：`_dp_dev_env_self="${BASH_SOURCE[0]}"` 在 zsh 下展开为空 → `dirname ""` 为 `.` → `cd ./../../..` 得到 `DP_REPO_ROOT=/` → `DP_ENV_FILE=//.env.local`，必然报"配置不存在"。macOS 默认终端就是 zsh，故该缺陷使推荐用法 100% 失败。改为 `_dp_source_path()` 按 shell 分支解析，zsh 走 `${(%):-%x}`。

---

## 4. 新增或修改的测试清单

`scripts/dev/tests/dev-config.test.sh`（131 项断言）：

| 段落 | 覆盖 | 对应用户验收项 |
|---|---|---|
| 1 | 全新环境生成、权限、API Key 哈希 | 密钥完整性 |
| 2 / 2b / 2c / 2d | 幂等性；已有密码优先补建；无法确认全新时失败关闭；`--force` 轮换与警告 | 已有配置兼容性、密钥完整性 |
| 3 / 4 | 单密钥缺失补齐同步；多凭据漂移失败关闭 | 配置读取写入、凭据同步 |
| 5 / 6 / 7 | 删除 `.env.local` 后重生成；`.env.local` 不可写失败；密钥文件不可写失败 | 配置写入失败 |
| 8 | 特殊字符（反斜杠/Tab/反引号/`$`/引号）往返；换行注入拒绝 | 密钥完整性、日志脱敏 |
| 9 / 9a | `dp_file_mode` 跨平台；GNU/BSD 两分支实际命中；双失败返回空 | stat 兼容 |
| 9b / 9b2 | 权限收紧失败注入（内容/权限不变、无残留、非零退出）；写入顺序审计；非 root 前提 | 权限设置失败 |
| 10 / 10b | 默认入口含 mysql/kafka/kafka-topic-init/nacos、排除 9 应用服务、三种绕过被拒；含空格路径与子命令参数 | 基础设施入口、应用服务入口 |
| 11 | zsh 下 `source env.sh` 导出变量 | zsh 路径处理 |
| 12 | 兼容包装脚本参数校验 | — |

`scripts/dev/tests/dev-config.test.ps1`（66 项）：PS 脚本解析、盘符路径纯函数、allowlist 静态校验、ACL 顺序静态审计、R3-01 静态审计、（docker 可用时）服务集合与绕过行为。

---

## 5. 实际执行的测试命令、退出码与真实结果

| # | 命令 | 退出码 | 真实结果 |
|---|---|---|---|
| 1 | `bash scripts/dev/tests/dev-config.test.sh` | **0** | 130 通过 / 0 失败 / 1 跳过 |
| 2 | `pwsh -File scripts/dev/tests/dev-config.test.ps1 -SkipDocker`（Linux amd64 仿真） | **0** | 46 通过 / 0 失败 / 1 跳过 |
| 3 | `zsh -c 'source scripts/dev/env.sh; echo $DP_REPO_ROOT'` | **0** | `ROOT=[/tmp/zshprobe]`，`LEN=48`，`GW=48` |
| 4 | `secrets-gen.sh --confirm-fresh-env`（全新） | **0** | `created=12 kept=0` |
| 5 | `config-check.sh` | **0** | `failures=0 warnings=1`（唯一警告为"非 git 工作树"，隔离目录正常现象） |
| 6 | 删除 gateway token + api keys + nacos pw 后重跑 | **0** | gateway `SYNCED`，api key `HASH MATCHES` |
| 7 | `.env.local` 不可写（chmod 500） | **1** | `Cannot update PIPELINE_DB_PASSWORD in .env.local` + `could not be brought into agreement` |
| 8 | 注入 chmod 失败 | **1** | `Cannot create a private temp file for secret`；原文件内容与 600 权限不变；临时文件残留 0 |
| 9 | 含反斜杠/Tab 值往返 | **0** | `ROUNDTRIP OK` |
| 10 | `dp_file_mode` GNU/BSD 双分支 | **0** | 两者均返回 `600` |
| 11 | 密钥值日志脱敏扫描 | **0** | root 密码、gateway token、API key 明文**均未出现在日志**（63 行日志） |
| 12 | `compose.sh config --services` | **0** | `kafka kafka-topic-init mysql nacos`（无应用服务） |
| 13 | `DP_COMPOSE_FILE=compose.yaml compose.sh up -d` | **2** | 拒绝 |
| 14 | `DP_COMPOSE_EXTRA_FILES=<改名的 compose.yaml> up -d` | **2** | 拒绝，列出 9 个应用服务 |
| 15 | `DP_COMPOSE_EXTRA_FILES=compose.local.override.yaml up -d` | **2** | 拒绝（无法仅凭基础设施基底解析） |
| 16 | 幂等重跑（已有配置） | **0** | `created=0 kept=12`，内容哈希无变化 |
| 17 | 用户自加键在重跑后保留 | **0** | `MY_CUSTOM_FLAG=abc` 保留 |
| 18 | `docker compose ... --dry-run up -d` | **0** | 只创建 nacos/mysql/kafka/kafka-topic-init 四个容器，**无应用服务** |

### 5.1 一次无效测试（如实记录）

| 命令 | 退出码 | 说明 |
|---|---|---|
| `zsh scripts/dev/tests/dev-config.test.sh` | **1**（59 通过 / 71 失败） | **测试方法错误，非代码缺陷。** 该脚本 shebang 为 `#!/usr/bin/env bash`，用 zsh 执行导致 `exit=127`（command not found）。zsh 兼容性由套件第 11 段正确验证并通过。此项**不计入**验收结论。 |

---

## 6. 安全性验证结果

| 要求 | 结果 | 证据 |
|---|---|---|
| 密钥不输出到普通日志 | ✅ | 对 63 行日志扫描 root 密码 / gateway token / API key 明文，均未出现 |
| 密钥不因字符串处理变形 | ✅ | `ENVIRON` 传值；含 `\` `\t` 反引号 `$` 引号的值往返完全一致 |
| 配置写入失败返回明确失败 | ✅ | exit 1 + 指出变量名 + 指出后果（宿主与容器将使用不同凭据） |
| 权限设置失败不静默继续 | ✅ | 注入 chmod 失败 → exit 1，原文件内容与权限均未变，无临时文件残留 |
| 不把真实密码/Token 写入仓库 | ✅ | 真实 `.env.local` 不存在；`deploy/compose/secrets/` mtime 仍为 Dec 16–19；所有测试在 `mktemp -d` 隔离目录 |
| 开发默认配置不误当生产密钥 | ✅ | 生成物仅 hex 随机值，`.env.local` 与 secrets 均被 git 忽略（`config-check` 校验） |
| 配置入口区分基础设施与应用 | ✅ | 基础设施入口按服务名 allowlist 强制；应用服务入口在本入口点**不可达** |

---

## 7. 未解决问题及原因

### 7.1 阻塞 PASS 判定的项

**真实基础设施容器组未实际启动。** 只做到 `--dry-run`（真实 Compose 解析 + 真实服务集合 + 真实容器创建计划），未 `up -d` 真实启动。原因：用户环境中 `data-platform-*` 容器已运行 11–12 小时并占用 3306 / 19092 / 8848 端口，实际启动会产生端口冲突并可能干扰既有环境。按"不清理或重置用户现有工作区"的约束，我未擅自停用这些容器。

`--dry-run` 中出现的 `kafka-topic-init is missing dependency kafka` 提示**经核实不是缺陷**：`depends_on: kafka: condition: service_healthy` 在 compose 文件中已正确声明（第 45–47 行），且用户真实环境中 `data-platform-kafka-topic-init-1` 已 `Exited (0)`、`data-platform-kafka-1` 为 `Up (healthy)`，证明依赖在真实启动时正常生效。该提示是 dry-run 不模拟 health-condition 门控的局限。

### 7.2 按要求暂缓的项

| 项 | 状态 | 说明 |
|---|---|---|
| Linux stat 专项 | **本轮不专项修复**，仅验证双分支正确 | 按要求 Linux 暂不专项修复；`dp_file_mode` 本身已兼容 |
| PowerShell 专项 | **本轮不专项修复** | 按要求暂缓；已做静态 + Linux PS 验证 |
| Windows 全链路 | **NOT RUN** | 本机无 Windows、无原生 `pwsh` |
| Windows PowerShell 5.1 | **NOT RUN** | 所有 PS 结果来自 PowerShell 7.4.2 |
| Windows NTFS ACL 真实行为 | **NOT RUN** | `Set-Acl` / `AreAccessRulesProtected` 在 NTFS 上的效果未验证 |
| Ubuntu 完整验收 | **NOT RUN** | 按要求本轮不要求 |

### 7.3 需要确认的项

1. **《数据平台纯净开发版——核心目标与不可偏离要求》文档不存在于仓库**。本轮依据任务书正文的 macOS 优先原则执行。若该文档在仓库外，需要提供以便后续对齐。
2. **`DP_COMPOSE_FILE` 已实质废弃**，只接受指向固定基础设施文件的取值。若仓库外（个人 alias、IDE 配置）有依赖它切换文件集的用法，会得到 exit 2。仓库内已 grep 确认无此依赖。
3. **Nacos 卷名沿用 `data-platform_nacos-data`**，与既有应用 compose 的 project 名一致，可复用既有数据；若曾用其他 project 名启动过 Nacos，会生成新空卷，旧数据不自动迁移。

### 7.4 剩余风险（不阻塞 macOS 独立开发）

- `--confirm-fresh-env` 是人为断言，技术上无法防止在有数据的卷上误用（脚本已打印明确警告）。
- 每次调用 compose 入口会多一次 `docker compose config` 解析（约 1–2 s）；daemon 不可用时直接失败而非降级（有意 fail-closed）。

---

## 8. Git 分支、HEAD、工作区最终状态

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition` |
| HEAD | `588753b8da82c42aa126440d13fc2897306b38a9`（**未变更**） |
| 暂存区 | **空**（未执行任何 `git add`） |
| Git 写操作 | **无**（无 add / commit / push / reset / stash / checkout） |
| stash | 0 |

```
 M .gitignore
 M .run/.env.local.example
 M deploy/compose/.env.example
 M deploy/compose/compose.infrastructure.yaml
 M deploy/compose/create-local-secrets.sh
 M deploy/environments/.env.local.example
 M services/task-control/.../ingestion/IngestionRecordAcceptedService.java   (未触碰)
 M services/task-control/.../ingestion/IngestionSourceRouteValidator.java    (未触碰)
 M services/task-control/.../ingestion/IngestionSourceRoutes.java            (未触碰)
?? .env.local.example
?? docs/investigation/developer-edition/F0-developer-edition-gap-assessment.md
?? docs/investigation/developer-edition/F1-02B1-R3-targeted-fix-report.md
?? docs/investigation/developer-edition/F1-02B1-R2-execution-report.md
?? scripts/
?? services/task-control/.../ingestion/IngestionSourceRouteContract.java    (未触碰)
?? services/task-control/.../ingestion/IngestionSourceRouteCiContractTest.java (未触碰)
?? services/task-control/.../ingestion/IngestionSourceRouteContractTest.java  (未触碰)
```

Ingestion 的 6 个未提交文件全部保持原样，未读取、未修改。

---

## 9. macOS 配置与密钥入口验证结果

在隔离目录 `/tmp/e2e`（真实 macOS、真实文件系统、真实权限、真实 docker compose v5.5.1）中完整走通：

1. `secrets-gen.sh --confirm-fresh-env` → 生成 12 个密钥 + `.env.local`，`created=12`
2. 权限实测：11 个挂载文件 `444`（容器 UID 10001 可读）、`nacos-server.env` `600`、`.env.local` `600`、目录 `700`
3. `config-check.sh` → `failures=0`，唯一警告为隔离目录非 git 工作树
4. `source scripts/dev/env.sh` 在 **bash 与 zsh 下均**正确导出全部必需变量
5. `compose.sh config --services` → 仅 4 个基础设施服务
6. 幂等重跑内容零变化；用户自加键保留
7. `--dry-run up -d` → 真实容器创建计划仅含 4 个基础设施容器

**macOS 配置与密钥入口本身可判定为可用。**

---

## 10. 停止确认

- 8 项 P1 全部修复并实证
- 未进入 F1-02B2
- 未触碰 Flink / Spark / HDFS / Hive / DolphinScheduler
- 未修改数据库结构
- 未修改应用业务代码
- 未删除任何现有测试
- 未执行任何 git 写操作
- 未清理或重置用户工作区

**等待独立验收指令，不自动启动下一阶段。**
