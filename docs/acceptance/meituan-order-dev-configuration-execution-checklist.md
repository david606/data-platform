# 美团订单 Dev 环境配置恢复与验收执行 Checklist（E5-11）

> **文档类型**：派生操作 Checklist（Execution Checklist），供 Dev 环境服务所有者逐项执行
> **适用范围**：`dev` 环境，本机单机部署（IDEA 启动九服务）
> **编制日期**：2026-12-24
> **编制基线**：分支 `feature/developer-edition-example`，HEAD `2bf6ced30ef79c1eb70f47a35975fb2f636ccec0`
> **上游文档**：
> - [美团订单 Dev 环境配置恢复清单（E5-10）](meituan-order-dev-configuration-recovery.md) —— 本文的配置依据来源，解决「配什么、为什么」；
> - [美团订单端到端人工验收操作手册](meituan-order-e2e-manual.md) —— 本文 §10 完整链路的业务步骤来源，本文不重复发明业务流程。
> **维护责任**：工程负责人。配置键名、默认值、门控注解、服务端口变化后必须同步本文。
> **本任务边界**：**只编制 Checklist，不执行任何恢复操作**。未重启服务、未注入密钥、未写入数据库、未发送回调、未修改任何代码或配置。

---

## 0. 使用说明与本文的诚实边界

### 0.1 怎么用这份文档

按 §1 → §12 顺序执行。每一步都有：**命令 → 预期结果 → 通过标准 → 失败时检查方向 → 记录位置**。

执行前必须准备两个外部条件（见 §1.1）：**服务所有者对 C1～C8 的书面确认**，以及**一份可写的证据目录**。

### 0.2 本文的状态词汇（统一使用，不得混用）

| 状态 | 含义 | 使用纪律 |
|---|---|---|
| `NOT_STARTED` | 尚未执行 | 默认初始值 |
| `BLOCKED` | 因前置条件未满足而无法执行 | 必须写明阻塞原因与解除条件 |
| `PASS` | 已执行且证据支持通过标准 | 必须附证据位置 |
| `FAIL` | 已执行但不符合通过标准 | 必须附证据与失败码 |
| `NOT_VERIFIED` | 未执行、或执行了但证据不足以判定 | **不得写成 `PASS`** |

> `NOT_VERIFIED` 是本 Checklist 的核心纪律。工程规则 `AGENTS.md` 第 7 条明确禁止把未验证能力描述为已交付。**任何"命令跑了但没看到预期证据"的情况一律记 `NOT_VERIFIED`，不得记 `PASS`。**

### 0.3 本次编制**未能实测**的部分（必须先声明）

本文所有**代码依据**均来自当前仓库源码与配置文件的逐行核验（见 §13）。但下列内容**本次未能实测**，执行者必须自行实测并如实记录：

| 项目 | 原因 | 执行者应如何处理 |
|---|---|---|
| 九个服务当前是否在运行、端口是否 200 | 本任务不允许探测运行中的 Dev 环境 | 按 §2.6 实测，结果记入 §12 |
| MySQL / Kafka / Doris 当前连通性 | 同上 | 按 §2.8 实测 |
| 当前 Manifest / Pointer / Dataset Version 基线 | 同上（不得把 E5-10 的历史观测当作实时状态） | 按 §2.9 实测并**重新记录** |
| 历史过期 Claim 的实时数量 | 同上（E5-10 记录的 `claim_generation=31` 是 2026-12-24 编制时观测值） | 按 §2.10 实测 |
| `.env.dev` 中密钥类变量的实际值 | 本任务不读取密钥值 | 只核对键名与长度，不打印值 |

**因此：本文的 §2 是"待执行的检查"，不是"已完成的检查结论"。**

---

## 1. 操作前授权确认（C1～C8）

### 1.1 授权门禁总则

> **未获得 C1 与 C2 的明确书面确认前，不得执行 §3 及之后的任何注入动作。**
> **未获得 C4 明确确认前，不得启动 Worker Runner（B3）。**
> 未确认的事项**不得默认授权**；执行者不得以"看起来没问题"替代书面确认。

**记录位置**：`$ACCEPT_DIR/00-authorization.md`（见 §2.1 创建）。每项必须有：确认人、确认时间、确认结论原文。

```bash
# 初始化证据目录（后续所有记录都写到这里）
export ACCEPT_HOME="$HOME/.data-platform/acceptance"
export RUN_ID="e5-11-$(date +%Y%m%d-%H%M%S)"
export ACCEPT_DIR="$ACCEPT_HOME/$RUN_ID"
mkdir -p "$ACCEPT_DIR"
echo "证据目录: $ACCEPT_DIR"

cat > "$ACCEPT_DIR/00-authorization.md" <<'EOF'
# E5-11 操作授权确认记录

| 编号 | 确认项 | 结论（YES/NO/条件） | 确认人 | 确认时间 | 备注 |
|---|---|---|---|---|---|
| C1 | 服务重启授权及实际重启范围 | | | | |
| C2 | 生成并使用 Dev 测试密钥的授权 | | | | |
| C3 | B5 是否新增 keyId（禁止覆盖既有凭证） | | | | |
| C4 | 是否允许 Runner 接管历史过期 Claim | | | | |
| C5 | 美团 request-url 的实际取值 | | | | |
| C6 | PLATFORM_POC_BOOTSTRAP_ENABLED 保持 false | | | | |
| C7 | Doris 当前密码策略和连接状态 | | | | |
| C8 | .env.dev 明文配置文件的使用与访问权限 | | | | |
EOF
echo "授权记录模板已写入 $ACCEPT_DIR/00-authorization.md"
```

### 1.2 逐项确认要求

#### C1：服务重启授权及实际重启范围

| 项 | 内容 |
|---|---|
| **必须确认什么** | ① 是否授权重启服务；② **具体授权哪几个服务**（不是"九个服务"这种笼统表述）；③ 授权的时间窗口 |
| **为什么必须确认** | 五项配置全部是**装配期或构造期**读取，无法热更新（§8.1 有逐项代码依据）。重启会中断正在执行的 Claim |
| **本次核验出的最小重启范围** | **4 个服务**：`identity`、`ingestion`、`worker-runtime`、`platform-management`（依据见 §8.1） |
| **不得做的事** | 不得因为"提到九个服务"就默认全部重启；不得因为"配置不能热更新"就推断九个服务都要重启 |
| **记录要求** | 写清"授权在 `<时间>` 重启 `<服务列表>`"，服务列表必须逐字列出 |

#### C2：生成并使用 Dev 测试密钥的授权

| 项 | 内容 |
|---|---|
| **涉及哪些密钥** | B1 `INGESTION_MEITUAN_CONSUMER_SECRET`；B2 `WORKER_INGESTION_TOKEN`；B5 API Key 明文 |
| **为什么必须确认** | 涉及密钥生成与本地受保护文件写入 |
| **授权边界** | 仅限本地 Dev 验收使用；不得用于任何共享或生产环境 |
| **记录要求** | 写清"授权生成 dev 专用密钥，仅用于本地验收" |

#### C3：B5 是否新增 keyId（禁止覆盖既有调用方凭证）

| 项 | 内容 |
|---|---|
| **现状（本次实测）** | `deploy/compose/secrets/identity_api_keys.yaml` 含 **2 条**：`local-dev-key` / `local-dev-caller`、`s3-test-key` / `s3-tester`，均 `enabled: true`、`expires-at: 2027-12-31T00:00:00Z`，`secret-hash` 为 64 位小写十六进制 |
| **明文可得性（本次实测）** | `deploy/compose/secrets/` 下**不存在任何 `*.caller` 文件**（`ls deploy/compose/secrets/*.caller` → no matches）。既有明文**不可得** |
| **强制要求** | **新增独立 keyId，禁止覆盖 `local-dev-key` 与 `s3-test-key` 的 `secret-hash`**。覆盖会使原明文立即失效，可能打断其他调用方 |
| **记录要求** | 写清"新增 `dev-e5-acceptance`，保留既有两条" |

#### C4：是否允许 Runner 接管历史过期 Claim

| 项 | 内容 |
|---|---|
| **代码依据** | `WorkerExecutionClaimRepository` 的候选查询把 `work_status IN ('CLAIMED','RUNNING') AND lease_until <= UTC_TIMESTAMP(6)` 与 `READY` 一并视为可领取。**这是设计行为，不是缺陷** |
| **后果** | 启用 Runner 后，Worker 会先接管 dev 中已过期的历史 Claim，首批执行看起来"在跑旧任务" |
| **必须先测** | §2.10 实测当前过期 Claim 数量。**不得沿用 E5-10 的历史观测值** |
| **可选缓解** | `WORKER_RUNTIME_RUNNER_TARGET_TASK_ID` 限定只领取指定任务。**但设了之后必须移除，否则新任务永不被领取** |
| **门禁** | **C4 未确认前，不得启动 Runner** |

#### C5：美团 request-url 的实际取值

| 项 | 内容 |
|---|---|
| **候选值** | `http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status` |
| **代码约束** | 该值**不信任客户端 `Host` 头**，签名内容完全由服务端配置决定；必须与客户端签名使用的 URL **逐字一致**（含 scheme、host、端口、路径） |
| **为什么必须确认** | 若未来改为经 Gateway 或反向代理暴露，该值必须同步变更，否则验签必然失败 |
| **记录要求** | 逐字记录确认的 URL |

#### C6：`PLATFORM_POC_BOOTSTRAP_ENABLED` 保持 `false`

| 项 | 内容 |
|---|---|
| **现状（本次实测）** | `.env.dev` 中**不存在**该键（40 个键中无此项） |
| **代码默认值** | `platform-management` 与 `data-service` 的 `application.yml` 均为 `${PLATFORM_POC_BOOTSTRAP_ENABLED:false}` |
| **为什么必须保持 false** | 该开关是**初始化型**：为 `true` 时会在启动期登记并发布 Dataset Read Contract（platform-management）与 Query Definition（data-service）。契约与查询定义已全部 `PUBLISHED`，无需重跑 |
| **与 B4 的区别（关键）** | B4 的 `platform.publication.manifest-registration.enabled` 是**运行期能力开关**（装配 Manifest/Validation 接口）；`platform.poc.bootstrap.enabled` 是**初始化开关**（登记契约与查询定义）。**两者职责不同，不可混为一谈** |
| **⚠️ 强制警告（本次核验发现）** | 工作区中未跟踪的历史脚本 `deploy/dev/e5-01-03-run-services.sh` 第 24 行**硬编码 `export PLATFORM_POC_BOOTSTRAP_ENABLED=true`**，第 26/30 行还硬编码了合成密钥。**禁止使用该脚本启动服务**，否则会违反 C6 并把已进入仓库历史的合成密钥重新注入进程 |
| **记录要求** | 写清"保持 false"，并确认启动方式不是上述脚本 |

#### C7：Doris 当前密码策略和连接状态

| 项 | 内容 |
|---|---|
| **现状（本次实测）** | `.env.dev` 中 `DORIS_ENABLED=true`；`DORIS_PASSWORD` 长度 **0**（空）；`DORIS_JDBC_URL` / `DORIS_USERNAME` 已配置 |
| **代码依据** | `platform-management/src/main/resources/application-dev.yml` 的 `platform.doris.datasource.password` 为 `${DORIS_PASSWORD:}` |
| **为什么必须确认** | B4 的物理核验依赖 Doris 数据源。若密码已变更而配置未同步，Validation 会返回 `DORIS_DATASOURCE_UNAVAILABLE` 或连接失败 |
| **记录要求** | 确认"dev Doris 仍为空密码"或提供新的配置方式 |

#### C8：`.env.dev` 明文配置文件的使用与访问权限

| 项 | 内容 |
|---|---|
| **Git 排除（本次实测）** | `git check-ignore -v deploy/environments/.env.dev` → `.gitignore:44:deploy/environments/.env.dev` ✅ |
| **当前权限（本次实测）** | `-rw-------`（`600`），属主 `waynegao` |
| **仍存在的风险** | 明文落盘。任何能读该文件的本地进程都能读取全部 Dev 密钥 |
| **记录要求** | 写清"接受（dev 环境，已 gitignore，权限 600）" |

### 1.3 授权门禁判定

| 条件 | 允许执行的范围 |
|---|---|
| C1 未确认 | 只能执行 §2（只读检查），**不得重启任何服务** |
| C2 未确认 | **不得生成或注入任何密钥**（B1/B2/B5 全部阻塞） |
| C1 + C2 已确认，C3 未确认 | 可执行 B1、B2、B3、B4；**B5 阻塞** |
| C4 未确认 | B3 的**配置注入可以执行**，但**不得启动 Runner**（即 `enabled` 必须保持 `false`，或注入后不重启 worker-runtime） |
| C5 未确认 | B1 的 `request-url` 不得写入；可先只写 `consumer-secret`，但 B1 验证会停在"request-url 未定" |
| C6 未确认 | **不得重启 platform-management**（因为无法保证 bootstrap 保持 false） |
| C7 未确认 | B4 可以注入配置，但 Validation 步骤会 `BLOCKED` |

---

## 2. 恢复前检查（只读）

> **本节全部命令只读，不修改任何内容。** 不清理、不覆盖、不 `git checkout/stash/clean`。

### 2.1 Git 分支、HEAD 与工作区状态

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

git rev-parse --abbrev-ref HEAD
git rev-parse HEAD
git status --porcelain=v1 --untracked-files=all
git rev-list --left-right --count HEAD...@{u}
```

**预期结果**（2026-12-24 编制基线）：

```
feature/developer-edition-example
2bf6ced30ef79c1eb70f47a35975fb2f636ccec0
 M services/platform-management/src/main/java/com/mtx/dataplatform/platformmanagement/publication/DatasetPublicationController.java
?? deploy/dev/e5-01-03-inject.py
?? deploy/dev/e5-01-03-ods-digest.py
?? deploy/dev/e5-01-03-run-services.sh
?? deploy/dev/e5-01-03-start-services.sh
?? deploy/dev/e5-05-acceptance.py
?? deploy/dev/e5-05-start-services.sh
0	0
```

**通过标准**：
1. 分支为 `feature/developer-edition-example`；
2. `git status` 输出为 **1 个修改 + 6 个未跟踪文件**，且与上面逐行一致（本任务新增的本文档位于 `docs/acceptance/`，是唯一允许的新增）；
3. `HEAD...@{u}` 为 `0 0`（完全同步）。

**失败时检查方向**：分支不对 → 停止，不得切换分支；工作区多出文件 → 记录后继续，不得删除（可能是他人的在途工作）；ahead/behind 非 0 → 记录，不得 `git pull` 覆盖。

**记录位置**：`$ACCEPT_DIR/02-01-git.txt`

```bash
{
  echo "branch = $(git rev-parse --abbrev-ref HEAD)"
  echo "head   = $(git rev-parse HEAD)"
  echo "sync   = $(git rev-list --left-right --count HEAD...@{u})"
  git status --porcelain=v1 --untracked-files=all
} > "$ACCEPT_DIR/02-01-git.txt"
```

### 2.2 `.env.dev` 是否存在及是否被 Git 忽略

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

ls -l deploy/environments/.env.dev
ls -l deploy/environments/.env.active
git check-ignore -v deploy/environments/.env.dev
git ls-files --error-unmatch deploy/environments/.env.dev 2>&1 | head -1
```

**通过标准**：
1. `.env.dev` 存在，权限为 `-rw-------`（600）；
2. `.env.active` 是指向 `.env.dev` 的符号链接（九服务 Run Configuration 都读 `.env.active`）；
3. `git check-ignore` 输出指向 `.gitignore:44`；
4. `git ls-files` 报错"did not match any file(s) known to git"（即未被跟踪）。

**失败时检查方向**：权限宽于 600 → `chmod 600`（属配置加固，需在 C8 范围内）；`.env.active` 未指向 `.env.dev` → 执行 `./deploy/scripts/select-environment.sh status` 查看当前环境，**不要**在未确认时切换；`git ls-files` 能匹配 → **立即停止**，密钥文件已进入版本控制，属安全事故。

**记录位置**：`$ACCEPT_DIR/02-02-env-file.txt`（只记录路径、权限、忽略规则，**不记录内容**）

### 2.3 五项配置当前是否存在、是否有重复键

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

echo "=== 键总数 ==="
grep -cE '^[A-Z_]+=' deploy/environments/.env.dev

echo "=== 重复键（预期无输出）==="
grep -oE '^[A-Z_]+=' deploy/environments/.env.dev | sort | uniq -d

echo "=== 五项配置相关键的当前存在性（0=不存在）==="
for k in INGESTION_MEITUAN_CONSUMER_SECRET INGESTION_MEITUAN_REQUEST_URL \
         WORKER_INGESTION_TOKEN \
         WORKER_RUNTIME_RUNNER_ENABLED WORKER_RUNTIME_RUNNER_LEASE_DURATION \
         WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL \
         PLATFORM_MANIFEST_REGISTRATION_ENABLED PLATFORM_POC_BOOTSTRAP_ENABLED; do
  printf '%-44s %s\n' "$k" "$(grep -cE "^${k}=" deploy/environments/.env.dev)"
done
```

**预期结果**（2026-12-24 编制基线）：

```
=== 键总数 ===
40
=== 重复键（预期无输出）===
=== 五项配置相关键的当前存在性（0=不存在）===
INGESTION_MEITUAN_CONSUMER_SECRET            0
INGESTION_MEITUAN_REQUEST_URL                0
WORKER_INGESTION_TOKEN                       0
WORKER_RUNTIME_RUNNER_ENABLED                0
WORKER_RUNTIME_RUNNER_LEASE_DURATION         0
WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL     0
PLATFORM_MANIFEST_REGISTRATION_ENABLED       0
PLATFORM_POC_BOOTSTRAP_ENABLED               0
```

**通过标准**：键总数 40；**重复键无输出**（重复键会让后者静默覆盖前者，是隐蔽故障源）；8 个键全部为 `0`。

**失败时检查方向**：有重复键 → 先定位并删除多余行（**这属于修改 `.env.dev`，需在 C2/C8 授权范围内**）；某键已存在且值非空 → 说明有人已注入过，**不要覆盖**，先记录现值（只记长度，不记值）并询问所有者。

**记录位置**：`$ACCEPT_DIR/02-03-env-keys.txt`

### 2.4 模板与实际文件的键差异（说明"不能只从 example 复制"）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

echo "=== example 键数 / dev 键数 ==="
grep -cE '^[A-Z_]+=' deploy/environments/.env.dev.example
grep -cE '^[A-Z_]+=' deploy/environments/.env.dev

echo "=== 模板有、实际缺的键 ==="
comm -23 \
  <(grep -oE '^[A-Z_]+=' deploy/environments/.env.dev.example | sed 's/=$//' | sort) \
  <(grep -oE '^[A-Z_]+=' deploy/environments/.env.dev         | sed 's/=$//' | sort)

echo "=== 模板中是否存在 B1 两键 / B3 两个时长（0=不存在）==="
grep -cE '^INGESTION_MEITUAN_' deploy/environments/.env.dev.example
grep -cE '^WORKER_RUNTIME_RUNNER_(LEASE_DURATION|HEARTBEAT_INTERVAL)=' deploy/environments/.env.dev.example
```

**预期结果**：

```
=== example 键数 / dev 键数 ===
45
40
=== 模板有、实际缺的键 ===
PLATFORM_MANIFEST_REGISTRATION_ENABLED
PLATFORM_POC_BOOTSTRAP_ENABLED
WORKER_INGESTION_TOKEN
WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED
WORKER_RUNTIME_RUNNER_ENABLED
=== 模板中是否存在 B1 两键 / B3 两个时长（0=不存在）===
0
0
```

**通过标准**：45 / 40；缺失键为上述 5 个；B1 两键与 B3 两个时长在模板中**也不存在**。

> **说明**：本节的 `grep -c` 在计数为 0 时退出码为 `1`，这是 `grep` 的正常行为，不是命令失败。若在 `set -e` 的脚本中执行，请改用 `|| true`。

**结论（必须写进记录）**：**不能只靠"从 example 复制"完成恢复。** B1 的 `consumer-secret` / `request-url` 与 B3 的 `lease-duration` / `heartbeat-interval` 在模板中缺失，必须手工补充。

**记录位置**：`$ACCEPT_DIR/02-04-env-diff.txt`

### 2.5 `identity_api_keys.yaml` 当前内容及结构

> **只校验结构与格式，不打印 hash 值。**

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

YAML="deploy/compose/secrets/identity_api_keys.yaml"

echo "=== 文件与权限 ==="
ls -l "$YAML"

echo "=== Git 忽略 ==="
git check-ignore -v "$YAML"

echo "=== 条目数 ==="
grep -c '^    - key-id:' "$YAML"

echo "=== 结构（key-id / caller-id / enabled / expires-at）==="
grep -E '^    - key-id:|^      caller-id:|^      enabled:|^      expires-at:' "$YAML"

echo "=== hash 格式断言（每条必须 64 位小写十六进制）==="
awk '/^      secret-hash:/{h=$2; ok=(length(h)==64 && h ~ /^[0-9a-f]+$/); printf "  hash_len=%d lower_hex=%s\n", length(h), (ok?"true":"FALSE")}' "$YAML"

echo "=== 明文文件是否存在（预期无匹配）==="
ls deploy/compose/secrets/*.caller 2>&1 | head -1
```

**预期结果**（2026-12-24 编制基线）：

```
=== 文件与权限 ===
-rw-------  1 waynegao  staff  423 ... deploy/compose/secrets/identity_api_keys.yaml
=== Git 忽略 ===
.gitignore:56:deploy/compose/secrets/	deploy/compose/secrets/identity_api_keys.yaml
=== 条目数 ===
2
=== 结构 ===
    - key-id: local-dev-key
      caller-id: local-dev-caller
      enabled: true
      expires-at: 2027-12-31T00:00:00Z
    - key-id: s3-test-key
      caller-id: s3-tester
      enabled: true
      expires-at: 2027-12-31T00:00:00Z
=== hash 格式断言 ===
  hash_len=64 lower_hex=true
  hash_len=64 lower_hex=true
=== 明文文件是否存在 ===
ls: deploy/compose/secrets/*.caller: No such file or directory
```

**通过标准**：权限 600；被 `.gitignore:56` 排除；**条目数 ≥ 2**；所有 hash 为 64 位小写十六进制；**无 `*.caller` 明文文件**（即既有明文不可得）。

**失败时检查方向**：条目数为 0 或 1 → 既有配置可能被破坏，**停止**并请所有者确认；hash 格式 `FALSE` → identity 会启动失败（`parseSecretHash` 要求严格 64 位小写十六进制），必须修复；存在 `.caller` 文件 → 说明明文可得，可优先复用而非新增 keyId（但需 C3 重新确认）。

**记录位置**：`$ACCEPT_DIR/02-05-identity-keys.txt`

### 2.6 九个服务当前运行状态

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

echo "=== 进程 ==="
pgrep -fl 'com\.mtx\.dataplatform' || echo "NO_PROCESS"

echo "=== 各进程启动时间（用于判断"是否重启过"）==="
for pid in $(pgrep -f 'com\.mtx\.dataplatform'); do
  printf '%s  %s  %s\n' "$pid" "$(ps -p "$pid" -o lstart=)" \
    "$(ps -p "$pid" -o command= | grep -oE 'com\.mtx\.dataplatform\.[a-z]+\.Application' | head -1)"
done
```

**通过标准**：能列出九个服务的 PID 与启动时间。**记录启动时间**——这是后续判断"是否真的重启了"的唯一依据。

**失败时检查方向**：进程数少于 9 → 记录哪些缺失；`pgrep` 本身不可用 → 改用 `ps aux | grep com.mtx.dataplatform`。

**记录位置**：`$ACCEPT_DIR/02-06-processes.txt`

### 2.7 服务端口及健康检查状态

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

for p in 8081 8082 8083 8084 8085 8086 8087 8088 8089; do
  printf '%-6s %s\n' "$p" \
    "$(curl -s --noproxy '*' -o /dev/null -m 3 -w '%{http_code}' "http://127.0.0.1:$p/actuator/health")"
done
```

**端口与服务对应**（取自各服务 `application.yml` 的 `server.port` 默认值）：

| 端口 | 服务 | 承载的阻塞 | 是否需要重启 |
|---|---|---|---|
| 8081 | gateway | — | **否**（无状态，见 §8.3） |
| 8082 | identity | **B5** | **是** |
| 8083 | platform-management | **B4** | **是** |
| 8084 | ingestion | **B1**、B2（服务端） | **是** |
| 8085 | pipeline | — | 否 |
| 8086 | scheduler | — | 否 |
| 8087 | task-control | — | 否 |
| 8088 | worker-runtime | B2（客户端）、**B3** | **是** |
| 8089 | data-service | — | 否（见 §8.3 的 C6 例外说明） |

**通过标准**：九行全部 `200`。

**失败时检查方向**：`000` = 连接失败/未启动；非 200 = 服务在但健康检查异常。**任一非 200 时不得继续后续写操作**（会得到无意义的失败）。注意：`/actuator/env` 与 `/actuator/configprops` 在所有九个服务上都是 **404**（`management.endpoints.web.exposure.include` 仅 `health,info`，本次已逐服务核验），因此**无法**通过 Actuator 直读配置值——这是本文 §9.1 采用"证据表探针"、§9.4 采用"405/404 判别"的原因。

**记录位置**：`$ACCEPT_DIR/02-07-health.txt`

### 2.8 MySQL / Kafka / Doris 当前连接状态

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 从 .env.dev 提取地址（不打印密码）
load_env() {
  local f="${1:-deploy/environments/.env.active}"
  [ -f "$f" ] || { echo "ENV FILE NOT FOUND: $f" >&2; return 1; }
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in ''|\#*) continue ;; esac
    local key=${line%%=*} val=${line#*=}
    case "$key" in *[!A-Za-z0-9_]*) continue ;; esac
    export "$key=$val"
  done < "$f"
}
load_env

db_host() { printf '%s' "$1" | sed -E 's#^jdbc:mysql://([^:/]+):([0-9]+)/.*#\1#'; }
db_port() { printf '%s' "$1" | sed -E 's#^jdbc:mysql://[^:/]+:([0-9]+)/.*#\1#'; }
db_name() { printf '%s' "$1" | sed -E 's#^jdbc:mysql://[^:/]+:[0-9]+/([^?]+).*#\1#'; }

for hp in \
  "$(db_host "$INGESTION_DB_URL"):$(db_port "$INGESTION_DB_URL")" \
  "$(db_host "$DORIS_JDBC_URL"):$(db_port "$DORIS_JDBC_URL")" \
  "${NACOS_SERVER_ADDR}" \
  "${KAFKA_BOOTSTRAP_SERVERS%%,*}"; do
  h=${hp%%:*}; p=${hp##*:}
  printf '%-22s ' "$hp"
  nc -z -G 3 "$h" "$p" >/dev/null 2>&1 && echo OPEN || echo CLOSED
done
```

**通过标准**：四行全部 `OPEN`。

**失败时检查方向**：任一 `CLOSED` → 停止后续步骤（中间件不可用会制造大量无意义失败）。Doris 空密码是否仍可用，用 §5.3 的只读查询验证（比端口探测更强）。

**记录位置**：`$ACCEPT_DIR/02-08-middleware.txt`

### 2.9 当前 Manifest / Pointer / Dataset Version 基线

> **必须重新采集，不得沿用 E5-10 的历史观测值。**

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

q() {
  local url="$1" u="$2" p="$3" sql="$4"
  MYSQL_PWD="$p" mysql --protocol=TCP \
    -h "$(db_host "$url")" -P "$(db_port "$url")" -D "$(db_name "$url")" -u "$u" \
    --connect-timeout=5 -t -e "$sql"
}
q_pm() { q "$PLATFORM_MANAGEMENT_DB_URL" "$PLATFORM_MANAGEMENT_DB_USERNAME" "$PLATFORM_MANAGEMENT_DB_PASSWORD" "$1"; }
s_pm() {
  local url="$PLATFORM_MANAGEMENT_DB_URL" u="$PLATFORM_MANAGEMENT_DB_USERNAME" p="$PLATFORM_MANAGEMENT_DB_PASSWORD"
  MYSQL_PWD="$p" mysql --protocol=TCP \
    -h "$(db_host "$url")" -P "$(db_port "$url")" -D "$(db_name "$url")" -u "$u" \
    --connect-timeout=5 -N -B -e "$1" 2>/dev/null | head -1
}

# ① Pointer 基线（发布后应 +1）
q_pm "SELECT dataset_id, current_dataset_version_id, current_publication_id, pointer_revision, updated_at
      FROM dataset_published_pointer
      WHERE dataset_id IN ('dataset.example.meituan-order','dataset.example.dwd-meituan-order',
                           'dataset.example.dim-meituan-order-status','dataset.example.dws-meituan-order-status-daily')
      ORDER BY dataset_id"

# ② Manifest / Version / Publication 计数
q_pm "SELECT
        (SELECT COUNT(*) FROM dataset_output_manifest)      AS manifests,
        (SELECT COUNT(*) FROM dataset_version)              AS versions,
        (SELECT COUNT(*) FROM dataset_publication)          AS publications,
        (SELECT COUNT(*) FROM dataset_write_intent)         AS write_intents"

# ③ 契约必须已 PUBLISHED（B4 的前置）
q_pm "SELECT dataset_id, contract_version, status
      FROM dataset_read_contract_version
      WHERE dataset_id LIKE 'dataset.example%'
      ORDER BY dataset_id"

# ④ Validation Rule Set 是否已登记（B4 首次启用会写入，见 §6.5 警告）
q_pm "SELECT rule_set_id, rule_set_version, rule_count, registered_at
      FROM dataset_validation_rule_set ORDER BY rule_set_id, rule_set_version"
```

**通过标准**：
1. 四条 Pointer 均返回，**逐条记录 `pointer_revision`**（这是 §9.4 判定"是否前进"的基线）；
2. 四个计数全部记录；
3. 四个美团数据集契约状态均为 `PUBLISHED`；
4. ④ 的返回**两种都正常**：
   - 返回 2 行（`DATA_PLATFORM_POC/1`、`/2`）→ 说明历史上启用过 B4；
   - 返回 0 行 → 说明从未启用过 B4，**首次启用时会写入 2 条**（见 §6.5）。

**失败时检查方向**：契约非 `PUBLISHED` → B4 的 Write Intent 会被拒绝，且修复需要 `PLATFORM_POC_BOOTSTRAP_ENABLED=true`（**与 C6 冲突**），必须停下来请所有者决策；④ 返回 2 行但 `rule_count` 与代码不符 → platform-management 在 B4 启用后会**启动失败**（`RuleSetVersionConflictException`），必须在注入前确认（见 §6.5）。

**记录位置**：`$ACCEPT_DIR/02-09-baseline.txt`

### 2.10 历史 RUNNING Claim 与过期 Claim 数量

> **这是 C4 的量化依据，必须实测。**

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

q_wr() { q "$WORKER_RUNTIME_DB_URL" "$WORKER_RUNTIME_DB_USERNAME" "$WORKER_RUNTIME_DB_PASSWORD" "$1"; }

# ① 按状态分布
q_wr "SELECT work_status, COUNT(*) AS c,
             MAX(claimed_at)        AS last_claimed,
             MAX(lease_until)       AS max_lease_until,
             MAX(result_reported_at) AS last_reported
      FROM worker_execution_work_item
      GROUP BY work_status"

# ② 当前已过期、会被 Runner 接管的 Claim（C4 的核心数字）
q_wr "SELECT COUNT(*) AS expired_takeover_candidates
      FROM worker_execution_work_item
      WHERE work_status IN ('CLAIMED','RUNNING')
        AND lease_until <= UTC_TIMESTAMP(6)"

# ③ 逐条列出（便于记录 task_id）
q_wr "SELECT work_item_id, task_id, attempt_id, work_status,
             claim_generation, runner_id, claimed_at, lease_until,
             execution_started_at, result_reported_at
      FROM worker_execution_work_item
      WHERE work_status IN ('CLAIMED','RUNNING')
        AND lease_until <= UTC_TIMESTAMP(6)
      ORDER BY lease_until
      LIMIT 50"

# ④ READY 积压（无人领取的任务）
q_wr "SELECT COUNT(*) AS ready_backlog
      FROM worker_execution_work_item
      WHERE work_status = 'READY' AND available_at <= UTC_TIMESTAMP(6)"
```

**通过标准**：
1. 记录状态分布；
2. **记录 `expired_takeover_candidates` 的确切数字**——这就是启用 Runner 后会被立刻接管的数量；
3. 记录每条的 `task_id` 与 `claim_generation`。

**代码依据**：`WorkerExecutionClaimRepository` 的候选查询为
`(work_status='READY' AND available_at <= UTC_TIMESTAMP(6)) OR (work_status IN ('CLAIMED','RUNNING') AND lease_until <= UTC_TIMESTAMP(6))`，
因此 ② 的数字就是"启用后会被接管的数量"。

> **注意**：`lease_until` 等时间列由 `UTC_TIMESTAMP(6)` 写入，因此**都是 UTC**。不要用本地时间心算比较。

**失败时检查方向**：查询报错"table doesn't exist" → worker-runtime 的 Flyway 迁移未执行，先确认 `V3__create_worker_execution_work_item.sql` 已应用；`expired_takeover_candidates` 远大于 E5-10 记录的 1 条 → 说明期间积累更多，**必须重新走 C4 确认**，不得沿用旧授权。

**记录位置**：`$ACCEPT_DIR/02-10-claims.txt`

---

## 3. B1：Ingestion 验签配置恢复

### 3.1 代码依据（本次核验）

| 项 | 依据 |
|---|---|
| 配置键 | `services/ingestion/src/main/resources/application.yml` 第 61、64、67 行：`consumer-secret: ${INGESTION_MEITUAN_CONSUMER_SECRET:}`、`request-url: ${INGESTION_MEITUAN_REQUEST_URL:}`、`require-signature: ${INGESTION_MEITUAN_REQUIRE_SIGNATURE:true}` |
| 读取位置 | `MeituanCallbackService` 构造器（第 55～57 行 `@Value`），并在构造器内 `new MeituanSignatureVerifier(consumerSecret)`（第 62 行） |
| 生效方式 | **构造期读取，无热更新**。全仓库无 `@RefreshScope`（本次在 `services/*/src/main` 全量搜索无匹配），无 `nacos-config` 依赖，无 `spring.config.import` |
| 默认值 | `consumer-secret` 与 `request-url` 默认**空串**；`require-signature` 默认 `true` |
| 缺失行为 | `require-signature=true` 且密钥为空时：构造器记录 `WARN`，**所有回调被拒绝**，`failure_code=MEITUAN_SIGNATURE_NOT_CONFIGURED`，原始证据仍留存 |
| 签名算法 | `MeituanSignatureVerifier.sign`：只用 **form 参数**（不含 query）；跳过 `sig`；每值 `decodeTwiceForSignature`；按**原始参数名**字母序；`k=v` 以 `&` 连接，空值写 `k=`；最终明文 `requestUrl + "?" + joined + consumerSecret`；UTF-8 MD5 小写十六进制 |

### 3.2 生成随机密钥（需 C2 授权）

```bash
# 48 字符十六进制（与 create-local-secrets.sh 的 rand_hex 24 一致）
openssl rand -hex 24
```

> **不要复用**任何历史脚本中的字面量（例如 `deploy/dev/e5-01-03-run-services.sh` 第 26 行内联的 `e5-01-03-synthetic-consumer-secret`）——那是历史一次性值，且已进入工作区文件，不应继续使用。

**通过标准**：输出 48 个十六进制字符。**不把输出粘贴到聊天、文档或日志。**

### 3.3 注入 `.env.dev`（需 C1、C2、C5、C8 授权）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 备份原文件（回滚依据，见 §11）
cp -p deploy/environments/.env.dev "deploy/environments/.env.dev.bak.$(date +%Y%m%d-%H%M%S)"

# 追加 B1 配置（值由命令替换产生，不手工编辑，避免误粘贴）
{
  echo ""
  echo "# ---------------- 美团回调验签（E5-11 B1） ----------------"
  echo "INGESTION_MEITUAN_CONSUMER_SECRET=$(openssl rand -hex 24)"
  echo "INGESTION_MEITUAN_REQUEST_URL=${MTX_REQUEST_URL:?先 export MTX_REQUEST_URL=<C5 确认的 URL>}"
  echo "INGESTION_MEITUAN_REQUIRE_SIGNATURE=true"
} >> deploy/environments/.env.dev

chmod 600 deploy/environments/.env.dev
```

其中 `MTX_REQUEST_URL` 必须由 C5 的确认值提供：

```bash
export MTX_REQUEST_URL='http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status'
```

> 上面的 `${MTX_REQUEST_URL:?...}` 会在变量未设置时**直接失败**，避免写入空的 `request-url`。

### 3.4 检查重复配置与写入结果

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

echo "=== 重复键（预期无输出）==="
grep -oE '^[A-Z_]+=' deploy/environments/.env.dev | sort | uniq -d

echo "=== B1 键名与数量（每个必须为 1）==="
for k in INGESTION_MEITUAN_CONSUMER_SECRET INGESTION_MEITUAN_REQUEST_URL INGESTION_MEITUAN_REQUIRE_SIGNATURE; do
  printf '%-40s %s\n' "$k" "$(grep -cE "^${k}=" deploy/environments/.env.dev)"
done

echo "=== 长度与取值（不打印密钥）==="
awk -F= '/^INGESTION_MEITUAN_CONSUMER_SECRET=/{print "secret length =", length($2)}' deploy/environments/.env.dev
awk -F= '/^INGESTION_MEITUAN_REQUEST_URL=/{print "request-url   =", $2}' deploy/environments/.env.dev
awk -F= '/^INGESTION_MEITUAN_REQUIRE_SIGNATURE=/{print "require-sig   =", $2}' deploy/environments/.env.dev
```

**通过标准**：
1. 重复键无输出；
2. 三个键各 1 条；
3. `secret length = 48`；
4. `request-url` 与 C5 确认值**逐字相同**；
5. `require-sig = true`。

**失败时检查方向**：出现重复键 → 删除旧的那一行（保留新增）；`secret length` 不是 48 → 生成命令被污染，重做 §3.2；`request-url` 有尾随空格或 `~` 未展开 → 修正（`~` 不会被 EnvFile 展开）。

**记录位置**：`$ACCEPT_DIR/03-01-b1-inject.txt`

### 3.5 验证配置实际生效（**必须重启 ingestion 之后**）

见 §8 完成 ingestion 重启，然后执行 §9.1。

**通过标准（B1）**：Ingestion 能使用配置的密钥完成预期验签逻辑，缺失配置不再阻塞测试。具体判定：
- 探针返回 `REJECTED / MEITUAN_SIGNATURE_MISSING`（证明密钥已配置，且 `require-signature=true`）；
- `ingestion_source_raw_callback.request_uri` **逐字等于**配置的 `request-url`。

> ⚠️ **合成测试通过不代表真实美团验签通过。** 证据等级为 `SYNTHETIC_TEST`；真实美团平台验签为 `UNVERIFIED`（仓库无真实 `consumer_secret`，样本 `sig` 均为 `REDACTED`）。

---

## 4. B2：Worker 原始报文读取配置恢复

### 4.1 代码依据（本次核验）

| 端 | 配置键 | 依据 |
|---|---|---|
| 服务端（校验方） | `ingestion.internal-auth.worker-token` ← `WORKER_INGESTION_TOKEN` | `services/ingestion/src/main/resources/application.yml` 第 55 行；读取于 `InternalServiceTokenVerifier` 构造器 `@Value("${ingestion.internal-auth.worker-token:}")` |
| 客户端（提交方） | `worker-runtime.input.ingestion.service-token` ← **同一个** `WORKER_INGESTION_TOKEN` | `services/worker-runtime/src/main/resources/application.yml` 第 68 行；读取于 `IngestionRawPayloadResolver` 构造器 `@Value("${worker-runtime.input.ingestion.service-token:}")`（第 52 行） |

**受保护接口**：`GET /internal/ingestion/records/{id}/raw-payload`
（`RawPayloadAuthenticationFilter.PROTECTED_PATH_PATTERN = "^/internal/ingestion/records/[^/]+/raw-payload$"`）

**响应矩阵（本次逐行核验 `RawPayloadAuthenticationFilter`）**：

| 条件 | 状态码 | 错误码 | 代码位置 |
|---|---|---|---|
| 非 `GET` 方法 | **405** | `METHOD_NOT_ALLOWED` | 方法检查先于认证（第 88～94 行） |
| 服务端未配置令牌 | **503** | `AUTHENTICATION_UNAVAILABLE` | 第 96～103 行 |
| 缺失/空白 `X-Service-Token` | **401** | `UNAUTHORIZED` | 第 105～110 行 |
| 令牌错误 | **401** | `UNAUTHORIZED` | 第 112～120 行 |
| 令牌正确但服务标识未授权 | **404** | `NOT_FOUND` | 第 123～129 行（用 404 而非 403，避免确认资源存在） |
| 令牌正确 + `X-Service-Id: worker-runtime` | 进入业务逻辑 | — | `mayReadRawPayload` 仅允许 `worker-runtime` |

**关键常量**：`X-Service-Id`、`X-Service-Token`、服务标识 `worker-runtime`（`platform-contracts` 的 `InternalServiceAuthentication`）。

**Worker 侧失败码**（`IngestionRawPayloadResolver`）：
- 令牌为空 → `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED`（第 89～91 行，**不发起匿名请求**）
- 非 200 → `INGESTION_RAW_PAYLOAD_HTTP_<code>`（第 111 行）

**生效方式**：**两端都是构造期读取**，必须**同时重启** ingestion 与 worker-runtime。

### 4.2 生成并注入（需 C1、C2、C8 授权）

**关键：一次生成，一处写入，两端共用。**

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

{
  echo ""
  echo "# ---------------- Worker → Ingestion 服务令牌（E5-11 B2） ----------------"
  echo "# ingestion.internal-auth.worker-token 与 worker-runtime.input.ingestion.service-token 必须完全同值。"
  echo "# 与 IDENTITY_GATEWAY_TOKEN 严格分离，不得复用。"
  echo "WORKER_INGESTION_TOKEN=$(openssl rand -hex 32)"
} >> deploy/environments/.env.dev

chmod 600 deploy/environments/.env.dev

# 确认（只显示长度）
awk -F= '/^WORKER_INGESTION_TOKEN=/{print "token length =", length($2)}' deploy/environments/.env.dev
```

**同步到 Compose Secret 文件**（保持两套通道一致）：

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

umask 077
printf '%s' "$(awk -F= '/^WORKER_INGESTION_TOKEN=/{print $2}' deploy/environments/.env.dev)" \
  > deploy/compose/secrets/worker_ingestion_token
chmod 600 deploy/compose/secrets/worker_ingestion_token
test -s deploy/compose/secrets/worker_ingestion_token && echo "secrets file OK"
```

### 4.3 检查文件权限与两端一致性

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

echo "=== 权限（必须 600）==="
ls -l deploy/environments/.env.dev deploy/compose/secrets/worker_ingestion_token

echo "=== 两端同值断言（只比较，不打印）==="
A="$(awk -F= '/^WORKER_INGESTION_TOKEN=/{print $2}' deploy/environments/.env.dev)"
B="$(cat deploy/compose/secrets/worker_ingestion_token)"
[ -n "$A" ] && [ "$A" = "$B" ] && echo "env == secrets file: MATCH" || echo "MISMATCH"
printf 'token length = %s\n' "${#A}"
unset A B

echo "=== 与 IDENTITY_GATEWAY_TOKEN 必须不同 ==="
X="$(awk -F= '/^WORKER_INGESTION_TOKEN=/{print $2}' deploy/environments/.env.dev)"
Y="$(awk -F= '/^IDENTITY_GATEWAY_TOKEN=/{print $2}' deploy/environments/.env.dev)"
[ "$X" != "$Y" ] && echo "separated from IDENTITY_GATEWAY_TOKEN: OK" || echo "REUSED (violation)"
unset X Y

echo "=== 重复键（预期无输出）==="
grep -oE '^[A-Z_]+=' deploy/environments/.env.dev | sort | uniq -d
```

**通过标准**：两个文件权限 `600`；`MATCH`；长度 64；`separated ... OK`；无重复键。

**失败时检查方向**：`MISMATCH` → 重新同步 secrets 文件；`REUSED (violation)` → **停止**，必须重新生成（两者语义与暴露面不同）；权限宽于 600 → `chmod 600`。

**记录位置**：`$ACCEPT_DIR/04-01-b2-inject.txt`（只记 MATCH/长度/权限，不记值）

### 4.4 验证（**必须重启 ingestion 与 worker-runtime 之后**）

见 §9.2。

**通过标准（B2）**：认证成功，原始报文读取接口不再返回 503。即：
- 不带令牌 → **401**（若为 503 则**未生效**）；
- 正确令牌 + 正确标识 → **404**（认证通过，仅因记录不存在）；
- 错误令牌 → **401**；
- 正确令牌 + 错误标识 → **404**。

---

## 5. B3：Worker Runner 启用

### 5.1 代码依据（本次核验）

| 项 | 依据 |
|---|---|
| 开关 | `worker-runtime.runner.enabled` ← `WORKER_RUNTIME_RUNNER_ENABLED`，`services/worker-runtime/src/main/resources/application.yml` 第 100 行，**默认 `false`** |
| 门控 | `WorkerExecutionPollingLoop` 标注 `@ConditionalOnProperty(prefix = "worker-runtime.runner", name = "enabled", havingValue = "true")`（第 31 行）——**装配期条件，运行期无法切换** |
| `lease-duration` | 第 103 行 `${WORKER_RUNTIME_RUNNER_LEASE_DURATION:}` → **无默认值** |
| `heartbeat-interval` | 第 104 行 `${WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL:}` → **无默认值** |
| 其余默认 | `poll-delay=1000ms`（101）、`max-concurrency=1`（102）、`shutdown-timeout=30s`（105）、`target-task-id=`（107）、`max-claims=`（111，空=不限） |

**fail-closed 约束（构造器，第 87～101 行）**：

| 约束 | 违反后果 |
|---|---|
| `poll-delay` 非空且 > 0 | `RUNNER_POLL_DELAY_INVALID` → **启动失败** |
| `lease-duration` 非空且 > 0 | `RUNNER_LEASE_DURATION_INVALID` → **启动失败** |
| `heartbeat-interval` 非空且 > 0 | `RUNNER_HEARTBEAT_INTERVAL_INVALID` → **启动失败** |
| `heartbeat-interval < lease-duration` | `RUNNER_CONFIGURATION_INVALID` → **启动失败** |
| `max-concurrency` ∈ [1, 256] | `RUNNER_CONFIGURATION_INVALID` → **启动失败** |
| `target-attempt-id` 非空时必须同时给 `target-task-id` | `RUNNER_TARGET_ATTEMPT_REQUIRES_TASK` → **启动失败** |

> 这不是"静默降级"：`enabled=true` 但时长缺失时，**服务根本起不来**。这是刻意的失败关闭设计。

### 5.2 启用前必须确认的两件事

**① C4 已书面确认**（见 §1.2），且 §2.10 的 `expired_takeover_candidates` 数字已记录。

**② 说明启用后会发生什么（必须写进记录）**：

- Runner 每 `poll-delay` 扫描一次，候选为 `READY`（`available_at` 已到）**以及** `CLAIMED`/`RUNNING` 且 `lease_until` 已过期的 Work Item；
- 因此**历史过期 Claim 会先被接管**：`claim_generation` 会 +1，`runner_id` 变为新进程的 ID，`claimed_at` 更新为接管时刻；
- 这是**预期行为**（租约过期接管），不是缺陷；
- 副作用：首批执行看起来"在跑旧任务"，且这些历史任务若失败会新增 `worker_execution_result` 与 `task_accepted_execution_result` 记录；
- 若不希望接管，用 `WORKER_RUNTIME_RUNNER_TARGET_TASK_ID` 限定；**但验收结束后必须移除，否则新任务永不被领取**。

> **C4 未确认前，不得启动 Runner。** 具体到操作：可以注入配置，但 `WORKER_RUNTIME_RUNNER_ENABLED` 必须保持 `false`（或不重启 worker-runtime）。

### 5.3 注入（需 C1、C4 授权）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

{
  echo ""
  echo "# ---------------- Worker Runner（E5-11 B3） ----------------"
  echo "# enabled=true 时 lease-duration 与 heartbeat-interval 为必填（fail-closed，缺失则启动失败）。"
  echo "# 约束：heartbeat-interval 必须严格小于 lease-duration。"
  echo "WORKER_RUNTIME_RUNNER_ENABLED=true"
  echo "WORKER_RUNTIME_RUNNER_LEASE_DURATION=2m"
  echo "WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL=20s"
} >> deploy/environments/.env.dev

chmod 600 deploy/environments/.env.dev
```

### 5.4 参数约束预检（**重启前必做**）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

echo "=== 重复键（预期无输出）==="
grep -oE '^[A-Z_]+=' deploy/environments/.env.dev | sort | uniq -d

echo "=== 三个键各 1 条 ==="
for k in WORKER_RUNTIME_RUNNER_ENABLED WORKER_RUNTIME_RUNNER_LEASE_DURATION WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL; do
  printf '%-44s %s\n' "$k" "$(grep -cE "^${k}=" deploy/environments/.env.dev)"
done

echo "=== 取值 ==="
grep -E '^WORKER_RUNTIME_RUNNER_(ENABLED|LEASE_DURATION|HEARTBEAT_INTERVAL)=' deploy/environments/.env.dev

echo "=== 非空断言 ==="
LEASE="$(awk -F= '/^WORKER_RUNTIME_RUNNER_LEASE_DURATION=/{print $2}' deploy/environments/.env.dev)"
HB="$(awk -F= '/^WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL=/{print $2}' deploy/environments/.env.dev)"
if [ -n "$LEASE" ] && [ -n "$HB" ]; then
  echo "both non-empty: OK (lease=$LEASE heartbeat=$HB)"
  echo "手动确认: heartbeat(20s) 必须严格小于 lease(2m)"
else
  echo "ERROR: enabled=true 时两者都不得为空，否则 worker-runtime 启动失败"
fi
unset LEASE HB
```

**通过标准**：无重复键；三键各 1 条；`enabled=true`、`lease=2m`、`heartbeat=20s`；两者非空。

**失败时检查方向**：任一为空 → **不要重启**，先补齐（否则 worker-runtime 启动失败，会连带影响 §9.2 的 B2 验证）；`heartbeat >= lease` → 修正（20s < 2m 是安全的）。

**记录位置**：`$ACCEPT_DIR/05-01-b3-inject.txt`

### 5.5 验证（**重启 worker-runtime 之后**）

见 §9.3。

**通过标准（B3）**：新测试任务能够被 Worker 正常领取和执行，Claim 状态符合预期。

---

## 6. B4：Manifest 登记启用

### 6.1 两个开关的职责区分（必须理解，不得混用）

| 开关 | 配置键 | 性质 | 何时读取 | 作用 |
|---|---|---|---|---|
| **B4** | `platform.publication.manifest-registration.enabled` | **运行期能力开关** | 装配期（`@ConditionalOnProperty`） | 装配 Manifest 登记与 Validation 相关 Bean 与 HTTP 接口 |
| **C6** | `platform.poc.bootstrap.enabled` | **初始化开关** | 启动期（`ApplicationRunner`） | 登记并发布 Dataset Read Contract / Query Definition |

> **两者职责不同**：B4 打开"能力"，C6 执行"初始化"。契约与查询定义已 `PUBLISHED`，**C6 保持 `false`**。

### 6.2 代码依据（本次核验）

| 项 | 依据 |
|---|---|
| B4 配置 | `services/platform-management/src/main/resources/application.yml` 第 27 行：`enabled: ${PLATFORM_MANIFEST_REGISTRATION_ENABLED:false}`（**默认 false**） |
| Manifest 根目录 | 同文件第 29 行：`local.root: ${PLATFORM_MANIFEST_ROOT:/var/lib/data-platform/worker-output}` |
| C6 配置 | 同文件第 21 行：`platform.poc.bootstrap.enabled: ${PLATFORM_POC_BOOTSTRAP_ENABLED:false}`；data-service 第 23 行同键 |
| 受门控的 Bean / 类 | **11 个文件**（本次全量枚举）：`ManifestRegistrationController`、`ManifestRegistrationService`、`OutputManifestRegistrationConfiguration`、`LocalFileOutputManifestStore`、`LocalFilePhysicalOutputVerifier`、`RoutingPhysicalOutputVerifier`、`RoutingAttemptPhysicalLocatorValidator`、`PhysicalOutputIntegrityValidationRule`、`PhysicalOutputIntegrityV2ValidationRule`、`ValidationRunExecutionController`、`PocValidationRuleSetConfiguration` |
| 生效方式 | **装配期条件，必须重启 platform-management** |

**前置依赖（本次核验）**：

| 依赖 | 配置 | 本次实测状态 | 缺失后果 |
|---|---|---|---|
| Doris 数据源 | `platform.doris.enabled=true` ← `DORIS_ENABLED` | `.env.dev` 中 `DORIS_ENABLED=true` ✅ | `RoutingPhysicalOutputVerifier` 返回 `DORIS_DATASOURCE_UNAVAILABLE`（第 71 行） |
| Doris 连接 | `DORIS_JDBC_URL` / `DORIS_USERNAME` / `DORIS_PASSWORD` | 已配置，密码长度 0（空） | 同上 |
| Manifest 根目录 | `PLATFORM_MANIFEST_ROOT` | `/Users/waynegao/.data-platform/dev` ✅ | `ManifestNotFoundException` |
| Worker 输出根目录 | `WORKER_OUTPUT_ROOT` | `/Users/waynegao/.data-platform/dev` ✅ | 两者必须**同一目录** |
| Task Control 可达 | `TASK_CONTROL_BASE_URL` | 已配置为 `http://127.0.0.1:8087` | `503 TASK_CONTROL_UNAVAILABLE` |
| 契约已发布 | `dataset_read_contract_version.status='PUBLISHED'` | 由 §2.9 ③ 实测 | Write Intent 创建失败 |

> 注意：`RoutingPhysicalOutputVerifier` 使用 `@Qualifier("dorisDataSource") ObjectProvider<DataSource>`，**Doris 关闭时不会导致启动失败**，而是校验时返回 `INDETERMINATE`。这是"软依赖"，但 Validation 会失败。

### 6.3 目录一致性预检（**重启前必做**）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

W="$(awk -F= '/^WORKER_OUTPUT_ROOT=/{print $2}' deploy/environments/.env.dev)"
M="$(awk -F= '/^PLATFORM_MANIFEST_ROOT=/{print $2}' deploy/environments/.env.dev)"
echo "WORKER_OUTPUT_ROOT     = $W"
echo "PLATFORM_MANIFEST_ROOT = $M"
[ "$W" = "$M" ] && echo "MATCH: OK" || echo "MISMATCH: B4 会报 ManifestNotFoundException"
[ -d "$W" ] && echo "directory exists: OK" || echo "directory MISSING (Worker 尚未产出或路径错)"
unset W M
```

**通过标准**：`MATCH: OK`；目录存在。

### 6.4 注入（需 C1、C6 授权）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

{
  echo ""
  echo "# ---------------- Manifest 登记 / Validation（E5-11 B4） ----------------"
  echo "# 运行期能力开关；前置依赖 DORIS_ENABLED=true 与 PLATFORM_MANIFEST_ROOT。"
  echo "PLATFORM_MANIFEST_REGISTRATION_ENABLED=true"
  echo ""
  echo "# 初始化型开关：契约已注册完毕，保持 false（见 C6）。"
  echo "PLATFORM_POC_BOOTSTRAP_ENABLED=false"
} >> deploy/environments/.env.dev

chmod 600 deploy/environments/.env.dev

echo "=== 确认 ==="
grep -E '^PLATFORM_(MANIFEST_REGISTRATION|POC_BOOTSTRAP)_ENABLED=' deploy/environments/.env.dev
echo "=== 重复键（预期无输出）==="
grep -oE '^[A-Z_]+=' deploy/environments/.env.dev | sort | uniq -d
```

**通过标准**：`PLATFORM_MANIFEST_REGISTRATION_ENABLED=true`、`PLATFORM_POC_BOOTSTRAP_ENABLED=false`，各 1 条，无重复键。

**⚠️ 强制警告**：`deploy/dev/e5-01-03-run-services.sh` 第 24 行硬编码 `export PLATFORM_POC_BOOTSTRAP_ENABLED=true`。**禁止用该脚本启动**。用 IDEA 的 `2-platform-management` / `ALL-services`（EnvFile 指向 `deploy/environments/.env.active`）。

### 6.5 ⚠️ 启用 B4 的启动期写副作用（本次核验新发现，E5-10 未记载）

`PocValidationRuleSetConfiguration` 同时被 B4 门控，且包含一个 `ApplicationRunner`（第 26～27 行）。因此 **B4 从 `false` 变为 `true` 后，platform-management 首次启动会写数据库**：

```12:28:services/platform-management/src/main/java/com/mtx/dataplatform/platformmanagement/publication/validation/PocValidationRuleSetConfiguration.java
@Configuration
@ConditionalOnProperty(prefix = "platform.publication.manifest-registration", name = "enabled", havingValue = "true")
public class PocValidationRuleSetConfiguration {
    public static final String RULE_SET_ID = "DATA_PLATFORM_POC";
    public static final String RULE_SET_VERSION = "1";
    /** Worker Output v2 内容契约规则集；v1 规则集与其已发布历史保持不变。 */
    public static final String RULE_SET_VERSION_V2 = "2";

    @Bean
    ApplicationRunner registerPocValidationRuleSet(ValidationRuleSetRegistryService registry) {
```

**写入内容**：`dataset_validation_rule_set` 2 行（`DATA_PLATFORM_POC/1` 与 `/2`）+ `dataset_validation_rule_set_rule` 每规则 1 行。

**幂等性**：`ValidationRuleSetRegistryService.register` 先 `SELECT ... FOR UPDATE`，若已存在且 `definition_digest` 与 `rule_count` 一致则直接返回（不重复写）；**若已存在但 digest 不同，抛 `RuleSetVersionConflictException`，platform-management 启动失败**。

**执行者必须做的**：
1. 按 §2.9 ④ 先确认当前 `dataset_validation_rule_set` 内容；
2. 若返回 0 行 → 预期首次启用写 2 条，属正常；
3. 若返回 2 行且 `rule_count` 与代码期望不符 → **停止注入**，先请所有者判断，否则 platform-management 会启动失败；
4. 这不是"业务数据污染"，而是平台自身规则集登记，**允许发生**，但必须记录。

**记录位置**：`$ACCEPT_DIR/06-01-b4-inject.txt`

### 6.6 验证（**重启 platform-management 之后**）

见 §9.4。

**通过标准（B4）**：Manifest 登记及后续发布链路可以正常执行。

> **不得将 HTTP 接口可访问等同于 Manifest 登记成功。** 405 只证明 Controller 已装配；真正的"登记成功"必须是 §9.4 的 `status=OUTPUT_REGISTERED` + `memberCount=1`。

---

## 7. B5：Gateway API Key 配置恢复

### 7.1 代码依据（本次核验）

| 项 | 依据 |
|---|---|
| 配置形态 | `identity.api-keys` 是**配置属性列表**，**不是数据库表**。`ApiKeyCredentialRepository` 标注 `@ConfigurationProperties(prefix = "identity")`，字段 `private List<KeyDefinition> apiKeys` |
| identity 无数据库 | 本次核验：`services/identity/src/main/resources/db` **不存在**；`services/identity/pom.xml` **无** jdbc / flyway / mysql 依赖；`application.yml` **无** datasource |
| 默认值 | `api-keys: []`（`services/identity/src/main/resources/application.yml`）——未配置时任何 `X-Api-Key` 都被拒 |
| 字段 | `key-id` / `caller-id` / `secret-hash` / `enabled` / `expires-at` |
| hash 算法 | `ApiKeyCredential.hashSecret`：**单轮 SHA-256**（`MessageDigest.getInstance("SHA-256")`），存储为十六进制 |
| hash 格式校验 | `parseSecretHash`：必须匹配 `[0-9a-f]{64}`（**小写** 64 位十六进制），否则 `IllegalArgumentException` → 启动失败 |
| 凭证格式 | `ApiKeyAuthenticationService.parse`：`<keyId>.<secret>`，用 `indexOf('.')`；`separator <= 0` 或 `separator == length-1` → null；**`secret` 内再出现 `.` → null**（格式非法） |
| 标识符约束 | `SAFE_IDENTIFIER = [A-Za-z0-9_-][A-Za-z0-9._-]{0,63}`（keyId 与 callerId 都要满足） |
| 过期 | `expires-at` 必须能被 `Instant.parse` 解析（ISO-8601 instant）；空值表示不设过期 |
| 生效方式 | **必须重启 identity**。`ApiKeyCredentialRepositoryInitializer` 在 `@PostConstruct` 一次性 `rebuild()` 建索引，**无 `@RefreshScope`、无定时重载** |
| 加载日志 | `Loaded {} API key credential(s): {}` —— **只打印 keyId，不打印 hash 或明文** |
| 配置来源 | `SPRING_CONFIG_ADDITIONAL_LOCATION=optional:file:./deploy/compose/secrets/identity_api_keys.yaml`（`.env.dev` 第 78 行；路径相对仓库根） |

**Gateway 侧（关键：是否需要重启）**：

| 项 | 依据 |
|---|---|
| Gateway 是否持有凭证 | **否**。`CallerAuthenticationFilter` 取出 `X-Api-Key` 后调用 `CallerAuthenticationClient.verify(apiKey)`，**每次请求实时** POST 到 Identity 的 `/internal/auth/verify` |
| 是否有缓存 | **无**。本次核验 `CallerAuthenticationFilter` 中无任何 cache / Map 缓存 |
| 结论 | **Gateway 无需重启**。新增 keyId 只影响 Identity 的凭证索引 |

> **但不得直接套用历史结论**：上述结论基于当前代码。若未来 Gateway 引入凭证缓存，必须重新评估。

### 7.2 生成新 keyId 与明文（需 C2、C3 授权）

**强制前提**：C3 已确认"新增 keyId，不覆盖既有"。

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 1) 生成 64 字符十六进制 secret（十六进制不含 '.'，天然满足 parse 规则）
SECRET="$(openssl rand -hex 32)"

# 2) 计算 SHA-256（必须 64 位小写十六进制）
HASH="$(printf '%s' "$SECRET" | openssl dgst -sha256 | awk '{print $NF}')"

# 3) 立即把明文写入受保护文件（deploy/compose/secrets/ 已被 .gitignore:56 排除）
umask 077
printf '%s' "dev-e5-acceptance.${SECRET}" > deploy/compose/secrets/identity_api_key_e5.caller
chmod 600 deploy/compose/secrets/identity_api_key_e5.caller

# 4) 只打印 hash 与长度，不打印明文
echo "hash         = $HASH"
echo "plain length = $(wc -c < deploy/compose/secrets/identity_api_key_e5.caller) bytes（含 keyId 前缀与点号）"
echo "hash length  = ${#HASH}（必须 64）"
unset SECRET
```

**通过标准**：
1. `hash length = 64`；
2. hash 只含 `[0-9a-f]`（`openssl dgst` 输出为小写，满足 `parseSecretHash` 要求）；
3. `plain length = 82`（`dev-e5-acceptance` 17 字符 + `.` 1 字符 + secret 64 字符）；**以实际 `wc -c` 输出记录**；
4. 明文文件权限 `600`；
5. **明文不出现在终端历史以外的任何地方**（本命令不回显明文）。

> **为什么用 `openssl rand -hex 32`**：十六进制字符集不含 `.`，天然满足"secret 内不得有 `.`"的约束，避免格式解析失败。

### 7.3 追加到 YAML（保留原有两个 keyId）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

YAML="deploy/compose/secrets/identity_api_keys.yaml"
cp -p "$YAML" "$YAML.bak.$(date +%Y%m%d-%H%M%S)"

# 从受保护文件反推哈希（不把明文写进 YAML）
CALLER_FILE="deploy/compose/secrets/identity_api_key_e5.caller"
FULL="$(cat "$CALLER_FILE")"
HASH="$(printf '%s' "${FULL#*.}" | openssl dgst -sha256 | awk '{print $NF}')"
unset FULL

# 追加一条（缩进与既有条目一致）
cat >> "$YAML" <<EOF
    - key-id: dev-e5-acceptance
      caller-id: e5-acceptance-caller
      secret-hash: ${HASH}
      enabled: true
      expires-at: 2027-12-31T00:00:00Z
EOF

unset HASH
chmod 600 "$YAML"
```

### 7.4 结构与断言校验（**重启 identity 前必做**）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform
YAML="deploy/compose/secrets/identity_api_keys.yaml"

echo "=== 条目数（应为 3）==="
COUNT="$(grep -c '^    - key-id:' "$YAML")"
echo "api-keys count = $COUNT"
[ "$COUNT" -eq 3 ] || echo "ERROR: 期望 3 条（2 既有 + 1 新增）"

echo "=== 结构 ==="
grep -E '^    - key-id:|^      caller-id:|^      enabled:|^      expires-at:' "$YAML"

echo "=== hash 格式（每条必须 64 位小写十六进制）==="
awk '/^      secret-hash:/{h=$2; ok=(length(h)==64 && h ~ /^[0-9a-f]+$/); printf "  hash_len=%d lower_hex=%s\n", length(h), (ok?"true":"FALSE")}' "$YAML"

echo "=== 保留断言 ==="
grep -q '^    - key-id: local-dev-key'      "$YAML" && echo "  local-dev-key      preserved"
grep -q '^    - key-id: s3-test-key'        "$YAML" && echo "  s3-test-key        preserved"
grep -q '^    - key-id: dev-e5-acceptance'  "$YAML" && echo "  dev-e5-acceptance  added"

echo "=== 缩进一致性（每行必须 4 空格 + '- key-id:' 或 6 空格 + 字段）==="
grep -nE '^\s+-( key-id)?|^\s{6}[a-z-]+:' "$YAML" | head -20

echo "=== keyId / callerId 合规（[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}）==="
awk -F': ' '/^    - key-id:|^      caller-id:/{v=$2; gsub(/[ \r]/,"",v); ok=(v ~ /^[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}$/); printf "  %-20s %s\n", v, (ok?"ok":"INVALID")}' "$YAML"
```

**通过标准**：
1. `api-keys count = 3`；
2. 三条 `hash_len=64 lower_hex=true`；
3. 三个断言全部输出（`preserved` / `preserved` / `added`）；
4. 缩进与既有条目一致（`- key-id:` 前 4 空格，字段前 6 空格）；
5. 所有 keyId / callerId 为 `ok`。

**失败时检查方向**：
- 条目数不是 3 → **立即停止**，用备份恢复（§11.1）；
- 任一 hash 非 64 位小写十六进制 → identity 启动会失败，修正后再继续；
- 缩进错误 → YAML 绑定失败，identity 启动失败（`ApiKeyCredentialRepositoryInitializer.rebuild()` 在 `@PostConstruct` 抛异常）；
- 某标识符 `INVALID` → 违反 `SAFE_IDENTIFIER`，会抛 `IllegalArgumentException`。

**记录位置**：`$ACCEPT_DIR/07-01-b5-inject.txt`（**不记录 hash 值，只记录长度与断言结果**）

### 7.5 验证（**重启 identity 之后**）

见 §9.5。

**通过标准（B5）**：新增 Dev 测试调用方能够通过 Gateway 正常访问预期接口。

### 7.6 B5 的强制注意事项（逐条，不得违反）

| # | 约束 |
|---|---|
| 1 | B5 使用**配置属性**，**不得假设存在 API Key 数据库表**（本次已核验 identity 无数据库） |
| 2 | **不得通过已有 hash 反推原始密钥**（SHA-256 不可逆，且属越界） |
| 3 | **不得覆盖** `local-dev-key` 与 `s3-test-key` 的 `secret-hash` |
| 4 | 明文只保存在 `deploy/compose/secrets/identity_api_key_e5.caller`（权限 600，已被 gitignore） |
| 5 | **不得在日志或验收报告中打印明文 API Key**；所有命令只输出长度/断言结果 |
| 6 | 按当前实现 **Gateway 无需重启**（无缓存，每次请求实时调 Identity）；但若代码变更需重新评估 |
| 7 | 验证完成后执行 `unset` 清除 shell 变量 |

---

## 8. 服务重启 Checklist

### 8.1 重启范围的实际核验（逐项代码依据）

> **结论：最小重启范围是 4 个服务**（identity、ingestion、worker-runtime、platform-management），**不是九个**。

| 阻塞 | 配置键 | 消费服务 | 读取时机（代码依据） | 需重启 |
|---|---|---|---|---|
| B1 | `INGESTION_MEITUAN_CONSUMER_SECRET` | ingestion | `MeituanCallbackService` 构造器 `@Value`（第 55 行）+ 构造器内 `new MeituanSignatureVerifier`（第 62 行） | **是** |
| B1 | `INGESTION_MEITUAN_REQUEST_URL` | ingestion | 同上（第 56 行），`this.requestUrl = requestUrl.trim()`（第 63 行） | **是** |
| B2 | `WORKER_INGESTION_TOKEN`（服务端） | ingestion | `InternalServiceTokenVerifier` 构造器 `@Value`（第 31 行） | **是** |
| B2 | `WORKER_INGESTION_TOKEN`（客户端） | worker-runtime | `IngestionRawPayloadResolver` 构造器 `@Value`（第 52 行） | **是** |
| B3 | `WORKER_RUNTIME_RUNNER_ENABLED` 等 | worker-runtime | `@ConditionalOnProperty`（装配期）+ 构造器 `@Value`（第 80～81 行） | **是** |
| B4 | `PLATFORM_MANIFEST_REGISTRATION_ENABLED` | platform-management | `@ConditionalOnProperty`（11 个类，装配期） | **是** |
| B5 | `identity.api-keys[*]` | identity | `@ConfigurationProperties` + `@PostConstruct rebuild()`（一次性建索引） | **是** |

**并集 = `identity`、`ingestion`、`worker-runtime`、`platform-management`（4 个）。**

**为什么其余 5 个不需要重启**：

| 服务 | 不重启的理由 |
|---|---|
| **gateway** | 不持有凭证；`CallerAuthenticationClient.verify` 每次请求实时调用 Identity（无缓存，本次核验）。B5 只改 Identity 侧索引 |
| **pipeline** | 不消费五项配置中的任何一个（本次核验：`services/pipeline/src/main/resources/` 无相关键） |
| **scheduler** | 仅健康检查，无业务能力；不消费五项配置 |
| **task-control** | 不消费五项配置；其 `meituan-waimai-order` 路由在 `application-dev.yml`，与本次五项配置无关 |
| **data-service** | 不消费 B1～B5。**唯一相关的是 `PLATFORM_POC_BOOTSTRAP_ENABLED`，但它保持 `false`（C6），值未变，无需重启** |

> ⚠️ **C6 的例外说明**：如果 C6 被违反（`PLATFORM_POC_BOOTSTRAP_ENABLED` 从 `false` 改为 `true`），则 **data-service 也必须重启**（`QueryDefinitionBootstrapConfiguration` 受该键门控，会在启动期登记并发布 Query Definition）。因此"data-service 不用重启"的前提是 **C6 严格保持 false**。

### 8.2 重启顺序与依赖

**推荐顺序**（按依赖链，每步可独立验证）：

```
identity（B5，完全独立）
   ↓
ingestion（B1 + B2 服务端）
   ↓
worker-runtime（B2 客户端 + B3）
   ↓
platform-management（B4）
```

**为什么这个顺序**：
1. `identity` 与其余四项无依赖，最先做，可独立验证；
2. `ingestion` 必须在 `worker-runtime` 之前——因为 B3 启用 Runner 后，Worker 会立刻尝试读原始报文；若 ingestion 的令牌还没生效，任务会以 `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED` 失败，**污染 `task_accepted_execution_result`**；
3. `worker-runtime` 的 B2（客户端令牌）与 B3（Runner）在同一次重启内完成，避免"令牌生效但 Runner 未启用"或反之的中间态；
4. `platform-management` 最后——它的 B4 依赖 Worker 已能产出 Manifest（§9.4 需要真实执行结果）。

**每步纪律**：**每个服务重启后先检查健康状态（200），再继续下一项。** 不得"全部重启完再一起看"。

### 8.3 逐服务重启 Checklist

> **重启方式**：本工程九服务由 IDEA Run Configuration 启动，EnvFile 固定为 `deploy/environments/.env.active`（指向 `.env.dev`）。**正确做法是在 IDEA 中 Stop 后 Start 对应配置**，不要用 `kill` 后手工 `java -jar`（后者会丢失 EnvFile 注入，导致配置不生效）。

#### 8.3.1 identity（B5）

| 字段 | 内容 |
|---|---|
| **服务名称** | identity |
| **端口** | 8082 |
| **是否需要重启** | **是** |
| **重启原因** | `ApiKeyCredentialRepositoryInitializer` 在 `@PostConstruct` 一次性 `rebuild()` 建索引；无 `@RefreshScope`、无定时重载。新增 keyId 必须重启才能加载 |
| **重启命令** | IDEA：`Run → Stop '1-identity'` → `Run '1-identity'`（或 `ALL-services` 全停全起，但**不推荐**，见 §8.5） |
| **健康检查** | `curl -s --noproxy '*' -o /dev/null -m 3 -w '%{http_code}\n' http://127.0.0.1:8082/actuator/health` |
| **通过标准** | ① HTTP `200`；② 启动日志含 `Loaded 3 API key credential(s): [...]`（**应为 3**，且包含 `dev-e5-acceptance`） |
| **失败处理** | 见 §11.2。启动失败常见原因：YAML 缩进错误、hash 非 64 位小写十六进制、keyId 重复、`expires-at` 非 ISO-8601 instant |

**重启前预检**：§7.4 全部通过。**重启后立即验证**：§9.5 ①。

#### 8.3.2 ingestion（B1 + B2 服务端）

| 字段 | 内容 |
|---|---|
| **服务名称** | ingestion |
| **端口** | 8084 |
| **是否需要重启** | **是** |
| **重启原因** | B1 的 `consumer-secret`/`request-url` 与 B2 的服务端令牌均在**构造器**读取（`MeituanCallbackService`、`InternalServiceTokenVerifier`），无热更新 |
| **重启命令** | IDEA：`Stop '3-ingestion'` → `Run '3-ingestion'` |
| **健康检查** | `curl -s --noproxy '*' -o /dev/null -m 3 -w '%{http_code}\n' http://127.0.0.1:8084/actuator/health` |
| **通过标准** | ① HTTP `200`；② 启动日志**不含** `ingestion.meituan.consumer-secret 未配置` 的 WARN；③ 启动日志**不含** `ingestion.internal-auth.worker-token 未配置` 的 WARN |
| **失败处理** | 见 §11.2。若仍有 WARN，说明 EnvFile 未生效（检查 `.env.active` 是否指向 `.env.dev`，以及 IDEA EnvFile 插件是否启用） |

**重启前预检**：§3.4、§4.3 全部通过。**重启后立即验证**：§9.2。

#### 8.3.3 worker-runtime（B2 客户端 + B3）

| 字段 | 内容 |
|---|---|
| **服务名称** | worker-runtime |
| **端口** | 8088 |
| **是否需要重启** | **是** |
| **重启原因** | ① B2 客户端令牌在 `IngestionRawPayloadResolver` 构造器读取；② B3 的 `@ConditionalOnProperty` 是**装配期**条件，运行期无法切换 |
| **重启命令** | IDEA：`Stop '7-worker-runtime'` → `Run '7-worker-runtime'` |
| **健康检查** | `curl -s --noproxy '*' -o /dev/null -m 3 -w '%{http_code}\n' http://127.0.0.1:8088/actuator/health` |
| **通过标准** | ① HTTP `200`；② 启动日志含 `Worker Runner polling started: runnerId=..., maxConcurrency=1, pollDelay=PT1S, maxClaims=unlimited`；③ 启动日志**不含** `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED` 相关的启动期告警（该码只在执行期出现） |
| **失败处理** | 见 §11.2。**若 HTTP 为 `000`**：服务启动失败，日志中查 `RUNNER_LEASE_DURATION_INVALID` / `RUNNER_HEARTBEAT_INTERVAL_INVALID` / `RUNNER_CONFIGURATION_INVALID` |

**重启前预检**：§5.4 通过 + **C4 已确认**。**重启后立即验证**：§9.3。

> ⚠️ **若 C4 未确认**：不要重启 worker-runtime。此时 B2 的客户端令牌也无法生效（同一服务），因此 B2 验证会 `BLOCKED`。这是正确的失败关闭行为，不得通过"只重启 worker 但关掉 runner"来绕过——因为 `enabled` 与令牌在同一个进程内，二者无法分离。

#### 8.3.4 platform-management（B4）

| 字段 | 内容 |
|---|---|
| **服务名称** | platform-management |
| **端口** | 8083 |
| **是否需要重启** | **是** |
| **重启原因** | `@ConditionalOnProperty` 装配 11 个 Bean / Controller，属装配期条件 |
| **重启命令** | IDEA：`Stop '2-platform-management'` → `Run '2-platform-management'` |
| **健康检查** | `curl -s --noproxy '*' -o /dev/null -m 3 -w '%{http_code}\n' http://127.0.0.1:8083/actuator/health` |
| **通过标准** | ① HTTP `200`；② 启动**不失败**（若 `dataset_validation_rule_set` 已有不同 digest 的记录，会抛 `RuleSetVersionConflictException`） |
| **失败处理** | 见 §11.2 与 §6.5。若因 rule set 冲突启动失败，**不要**删表数据，先请所有者决策 |

**重启前预检**：§6.3、§6.4、§6.5 全部通过。**重启后立即验证**：§9.4 的 405/404 矩阵。

#### 8.3.5 不需要重启的五个服务（记录用）

| 服务 | 端口 | 是否重启 | 理由 |
|---|---|---|---|
| gateway | 8081 | **否** | 无凭证缓存，每次请求实时调 Identity |
| pipeline | 8085 | **否** | 不消费五项配置 |
| scheduler | 8086 | **否** | 无业务能力 |
| task-control | 8087 | **否** | 不消费五项配置 |
| data-service | 8089 | **否** | 仅在 `PLATFORM_POC_BOOTSTRAP_ENABLED=true` 时才相关；C6 保持 false |

### 8.4 关于"一次性重启九个服务"

E5-10 §8.1 推荐"一次性重启全部九个服务"以省时。**本 Checklist 不采用该做法**，理由：

1. 九个服务中只有 4 个消费本次五项配置，其余 5 个重启**没有任何配置收益**；
2. 一次性重启会让"哪个服务加载了新配置"难以归因，故障排查成本更高；
3. 重启会中断正在执行的 Claim，无谓地扩大影响面；
4. `ALL-services` 是 Compound 配置，九个并行启动，日志交错，难以定位单个服务的启动失败。

**若服务所有者坚持一次性重启**：必须在记录中**逐服务写明原因**，且仍要遵守 §8.2 的顺序（先 identity → ingestion → worker-runtime → platform-management）与 §8.3 的逐服务健康检查。

### 8.5 重启后必须确认"确实重启了"

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

echo "=== 当前进程启动时间（应与 §2.6 记录不同）==="
for pid in $(pgrep -f 'com\.mtx\.dataplatform'); do
  printf '%s  %s  %s\n' "$pid" "$(ps -p "$pid" -o lstart=)" \
    "$(ps -p "$pid" -o command= | grep -oE 'com\.mtx\.dataplatform\.[a-z]+\.Application' | head -1)"
done

echo "=== 九端口健康 ==="
for p in 8081 8082 8083 8084 8085 8086 8087 8088 8089; do
  printf '%-6s %s\n' "$p" "$(curl -s --noproxy '*' -o /dev/null -m 3 -w '%{http_code}' "http://127.0.0.1:$p/actuator/health")"
done
```

**通过标准**：4 个目标服务的启动时间**晚于** §2.6 记录的时间；其余 5 个启动时间**不变**（证明只重启了必要范围）；九端口全部 `200`。

**记录位置**：`$ACCEPT_DIR/08-01-restart.txt`

---

## 9. 分项验收 Checklist

> 每项包含：**执行命令 → 预期结果 → 通过标准 → 失败时检查方向 → 实际结果记录位置**。

### 9.1 B1：验签配置与回调入口检查

**前置**：§8.3.2 完成，ingestion 健康 200。

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform
load_env   # 见 §2.8

PROBE="E2E-PROBE-$(date +%s)"

curl -sS --noproxy '*' -m 10 \
  -o "$ACCEPT_DIR/09-01-b1-probe.json" -w 'HTTP %{http_code}\n' \
  -X POST "http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status" \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  --data-urlencode "order_id=$PROBE"

echo "--- response ---"
cat "$ACCEPT_DIR/09-01-b1-probe.json"; echo
echo "PROBE=$PROBE"
```

```bash
q_ing "SELECT raw_callback_id, notify_type, request_uri,
              signature_status, parse_status, failure_code, received_at
       FROM ingestion_source_raw_callback
       WHERE business_key = '$PROBE'
       ORDER BY received_at DESC LIMIT 1"
```

**预期结果**：
- HTTP `200`（该接口对任何失败都返回 200，只在响应体区分成败）；
- 响应体 `{"data":"fail"}`；
- 证据行 `signature_status=REJECTED`、`failure_code=MEITUAN_SIGNATURE_MISSING`；
- `request_uri` **逐字等于**配置的 `request-url`。

**判定矩阵**：

| `signature_status` | `failure_code` | 结论 |
|---|---|---|
| `REJECTED` | `MEITUAN_SIGNATURE_MISSING` | ✅ **已生效**（密钥已配置，本探针故意不带 `sig`） |
| `REJECTED` | `MEITUAN_SIGNATURE_NOT_CONFIGURED` | ❌ **未生效**：密钥仍为空 |
| `REJECTED` | `MEITUAN_FIELD_MISSING:app_id` | ⚠️ 说明 `require-signature=false`，**不符合要求** |
| `SKIPPED` | 任意 | ❌ 验签被跳过，**不得作为通过证据** |

**通过标准**：
1. `failure_code = MEITUAN_SIGNATURE_MISSING`；
2. `request_uri` 与 C5 确认值**逐字相同**；
3. `require-signature` 保持 `true`（未为验收而关闭）。

**失败时检查方向**：
- `NOT_CONFIGURED` → 回查 `.env.dev` 是否有 `INGESTION_MEITUAN_CONSUMER_SECRET`（§3.4），以及 `.env.active` 是否指向它；
- `request_uri` 不一致 → 修正 `INGESTION_MEITUAN_REQUEST_URL` 并重启；
- `SKIPPED` → `require-signature` 被改成 `false`，**立即停止并纠正**（这是把"未验证"伪装成"已验证"）。

**副作用说明（必须记录）**：本探针新增 **1 行** `ingestion_source_raw_callback`，**不新增** `ingestion_record`、不产生 Kafka 消息、不写 Doris。这是可接受的诊断副作用。

**记录位置**：`$ACCEPT_DIR/09-01-b1-result.md`

> ⚠️ **真实美团验签另计**：本项只证明"验签机制工作"，证据等级 `SYNTHETIC_TEST`。真实美团平台验签为 `UNVERIFIED`（仓库无真实 `consumer_secret`）。

### 9.2 B2：原始报文读取认证检查

**前置**：§8.3.2 + §8.3.3 完成，ingestion 与 worker-runtime 健康 200。

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

TOKEN="$(awk -F= '/^WORKER_INGESTION_TOKEN=/{print $2}' deploy/environments/.env.dev)"
UUID0="00000000-0000-0000-0000-000000000000"

printf '① no token                 -> %s\n' "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' \
  "http://127.0.0.1:8084/internal/ingestion/records/$UUID0/raw-payload")"

printf '② correct token + correct id -> %s\n' "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' \
  -H 'X-Service-Id: worker-runtime' -H "X-Service-Token: $TOKEN" \
  "http://127.0.0.1:8084/internal/ingestion/records/$UUID0/raw-payload")"

printf '③ wrong token               -> %s\n' "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' \
  -H 'X-Service-Id: worker-runtime' -H 'X-Service-Token: definitely-not-the-token' \
  "http://127.0.0.1:8084/internal/ingestion/records/$UUID0/raw-payload")"

printf '④ correct token + wrong id  -> %s\n' "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' \
  -H 'X-Service-Id: not-worker' -H "X-Service-Token: $TOKEN" \
  "http://127.0.0.1:8084/internal/ingestion/records/$UUID0/raw-payload")"

unset TOKEN
```

**预期矩阵**：

| 探测 | 预期 | 含义 |
|---|---|---|
| ① 不带令牌 | **401** | 服务端已配置令牌（**503 则未生效**） |
| ② 正确令牌 + 正确标识 | **404** | 认证通过，仅因记录不存在 |
| ③ 错误令牌 | **401** | 令牌校验生效 |
| ④ 正确令牌 + 错误标识 | **404** | 授权边界生效（不泄露资源存在性） |

**通过标准**：四项全部匹配预期，**且 ① 不是 503**。

**失败时检查方向**：
- ① 返回 503 → ingestion 未重启，或令牌未注入；
- ② 返回 401 → 两端令牌不同值（回 §4.3 检查 MATCH）；
- ② 返回 200 → **异常**：认证被绕过，**立即停止并上报**；
- ④ 返回 403 → 与代码不符（代码用 404），记录为异常。

**端到端确认（更强，需真实执行一次任务）**：

```bash
q_tc "SELECT t.task_id, t.task_type, t.status,
             (SELECT safe_error_code FROM task_accepted_execution_result r WHERE r.task_id = t.task_id) AS err
      FROM task_instance t
      WHERE t.task_type = 'MEITUAN_ORDER_OBSERVATION'
      ORDER BY t.created_at DESC LIMIT 3"
```

| `err` | 含义 |
|---|---|
| `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED` | Worker 侧未生效 → 检查 worker-runtime 是否重启、是否加载同一 EnvFile |
| `INGESTION_RAW_PAYLOAD_HTTP_401` | 两端令牌不同值 |
| `INGESTION_RAW_PAYLOAD_HTTP_503` | 服务端仍认为未配置 → ingestion 未重启 |
| 其它 / 无错误 | ✅ 已通过 |

**记录位置**：`$ACCEPT_DIR/09-02-b2-result.md`

### 9.3 B3：Worker 领取、心跳与执行检查

**前置**：§8.3.3 完成；**C4 已确认**。

**① 启动日志确认**

```bash
# 在 IDEA 控制台或日志文件中查关键字：
#   Worker Runner polling started: runnerId=..., maxConcurrency=1, pollDelay=PT1S, maxClaims=unlimited
grep -n 'Worker Runner polling started' /path/to/worker-runtime.log 2>/dev/null | tail -1
```

**② 健康检查（缺失时长参数会导致启动失败）**

```bash
curl -s --noproxy '*' -m 3 -o /dev/null -w 'worker-runtime health = %{http_code}\n' \
  http://127.0.0.1:8088/actuator/health
```

**预期**：`200`。若 `000` → 启动失败，日志中查 `RUNNER_*_INVALID`。

**③ 观察 claim 活动**

```bash
q_wr "SELECT work_status, COUNT(*) AS c,
             MAX(claimed_at)         AS last_claimed,
             MAX(result_reported_at) AS last_reported
      FROM worker_execution_work_item
      GROUP BY work_status"
```

**④ 单任务跟踪**

```bash
q_wr "SELECT work_item_id, task_id, attempt_id, work_status,
             claim_generation, runner_id, claimed_at, lease_until,
             execution_started_at, result_reported_at
      FROM worker_execution_work_item
      WHERE task_id = '<你的 taskId>'"
```

**判定矩阵**：

| 观察 | 结论 |
|---|---|
| `work_status=READY` 且 `claimed_at IS NULL` 超过 2 分钟 | ❌ **未生效**：runner 未启用或未重启 |
| `work_status=CLAIMED` 且 `runner_id` 非空 | ✅ 已领取 |
| `work_status=RUNNING` 且 `execution_started_at` 非空 | ✅ 执行中 |
| `work_status=RESULT_REPORTED` 且 `result_reported_at` 非空 | ✅ 已执行并提交结果 |
| `claimed_at` 早于服务启动时间 | 是历史记录，不是本次活动的证据 |

**通过标准**：新测试任务能从 `READY` 推进到 `RESULT_REPORTED`，且 `claim_generation >= 1`、`runner_id` 非空。

**失败时检查方向**：
- 一直 `READY` → runner 未启用（查 §5.4 与启动日志）；
- `CLAIMED` 卡住 → 查 runner 日志，租约过期后应被接管；
- `RUNNING` 且 `lease_until` 已过期 → 执行中断，等租约过期由 runner 接管（**不要手工改库**）；
- `claim_generation` 持续增长 → 反复失败重试，查 `worker_execution_result` 与 `safe_error_code`。

**历史接管记录（必须填写）**：§2.10 记录的 `expired_takeover_candidates` 是否真的被接管？逐条核对 `claim_generation` 是否 +1、`runner_id` 是否变化。

**记录位置**：`$ACCEPT_DIR/09-03-b3-result.md`

### 9.4 B4：Manifest 登记、Validation、Publication、Pointer 检查

**前置**：§8.3.4 完成。

**① 接口装配判别（405 vs 404，零写入）**

```bash
for u in \
  "/internal/write-intents" \
  "/internal/write-intents/x/manifest" \
  "/internal/write-intents/x/validation" \
  "/internal/write-intents/x/prepare-publication" \
  "/internal/publications/x/publish"
do
  printf '%-48s %s\n' "$u" \
    "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' "http://127.0.0.1:8083$u")"
done
```

**判定矩阵**：

| 路径 | 启用前（E5-10 实测） | 启用后（预期） | 含义 |
|---|---|---|---|
| `/internal/write-intents` | 405 | 405 | 始终注册 |
| `/internal/write-intents/x/manifest` | **404** | **405** | ✅ B4 已生效 |
| `/internal/write-intents/x/validation` | **404** | **405** | ✅ B4 已生效 |
| `/internal/write-intents/x/prepare-publication` | 405 | 405 | 始终注册 |
| `/internal/publications/x/publish` | 405 | 405 | 始终注册 |

**通过标准**：`manifest` 与 `validation` 两条从 `404` 变为 **`405`**。

> **不得用"接口存在"作为启用证据**：405 才证明 Controller 已装配；404 证明未装配。

**② 契约仍可解析（只读）**

```bash
curl -s --noproxy '*' -m 5 \
  "http://127.0.0.1:8083/internal/datasets/dataset.example.dwd-meituan-order/published-version" \
  | python3 -m json.tool | head -20
```

**预期**：返回 Pointer 快照，`memberCount=1`，`pointerRevision` 与 §2.9 ① 记录值一致。

**③ Manifest 实际登记（真实写入，需已成功的执行结果）**

> 这一步必须用**真实成功的** Accepted Result。步骤严格按 [人工验收手册](meituan-order-e2e-manual.md) §11.3～§11.8 执行，本文不重复。

```bash
# 1) 取执行身份（必须 SUCCEEDED）
q_tc "SELECT task_id, attempt_id, fencing_token, event_id, outcome, output_manifest_ref, result_digest
      FROM task_accepted_execution_result WHERE task_id='<TASK_ID>'"

# 2) manifestDigest 必须是对 Manifest 原始字节的 SHA-256
export MANIFEST_REF="$(s_tc "SELECT output_manifest_ref FROM task_accepted_execution_result WHERE task_id='<TASK_ID>'")"
export MANIFEST_PATH="$WORKER_OUTPUT_ROOT/${MANIFEST_REF#localmanifest://}"
export MANIFEST_DIGEST="$(shasum -a 256 "$MANIFEST_PATH" | cut -d' ' -f1)"

# 3) 登记（POST）
curl -sS --noproxy '*' -m 20 -X POST \
  "http://127.0.0.1:8083/internal/write-intents/$E2E_INTENT_ID/manifest" \
  -H 'Content-Type: application/json' \
  -d "{\"manifestRef\":\"$MANIFEST_REF\",\"manifestDigest\":\"$MANIFEST_DIGEST\",\"actorId\":\"e5-11-acceptance\"}" \
  | tee "$ACCEPT_DIR/09-04-manifest.json" | python3 -m json.tool
```

**预期**：`status=OUTPUT_REGISTERED`、`memberCount=1`、`manifestSchemaVersion="2"`。

**④ Validation**

```bash
curl -sS --noproxy '*' -m 60 -X POST \
  "http://127.0.0.1:8083/internal/write-intents/$E2E_INTENT_ID/validation" \
  -H 'Content-Type: application/json' \
  -d "{\"actorId\":\"e5-11-acceptance\",\"correlationId\":\"e5-11-validation\",\"ruleSetVersion\":\"1\"}" \
  | tee "$ACCEPT_DIR/09-04-validation.json" | python3 -m json.tool
```

**预期**：`result=PASSED`、`intentState=READY_TO_PUBLISH`。

> **美团四层必须用 `ruleSetVersion=1`**。本次核验：`DorisPhysicalOutputVerifier` 对 `ods_meituan_order` / `dwd_meituan_order` / `dim_meituan_order_status` / `dws_meituan_order_status_daily` 在 v2 路径一律返回 `WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED`。v2 规则集只对 `poc_events` 有效。

**⑤ Publication 与 Pointer**

```bash
# 准备发布
curl -sS --noproxy '*' -m 20 -X POST \
  "http://127.0.0.1:8083/internal/write-intents/$E2E_INTENT_ID/prepare-publication" \
  -H 'Content-Type: application/json' -d '{"actorId":"e5-11-acceptance"}' \
  | tee "$ACCEPT_DIR/09-04-prepare.json" | python3 -m json.tool

# 提交发布（唯一改变对外可见版本的操作）
curl -sS --noproxy '*' -m 20 -X POST \
  "http://127.0.0.1:8083/internal/publications/$E2E_PUBLICATION_ID/publish" \
  | tee "$ACCEPT_DIR/09-04-publish.json" | python3 -m json.tool
```

**通过标准**：
1. `dataset_publication.status = COMMITTED`；
2. `dataset_version.content_state = AVAILABLE`；
3. `pointer_revision` 比 §2.9 ① 基线 **+1**；
4. 状态迁移链完整：`OPEN → OUTPUT_REGISTERED → READY_TO_PUBLISH → PUBLISHING → COMMITTED`。

```bash
q_pm "SELECT publication_id, dataset_id, status, expected_pointer_revision,
             target_dataset_version_id, committed_at
      FROM dataset_publication WHERE publication_id='$E2E_PUBLICATION_ID'"

q_pm "SELECT dataset_id, current_dataset_version_id, pointer_revision, updated_at
      FROM dataset_published_pointer WHERE dataset_id='$E2E_DATASET_ID'"

q_pm "SELECT aggregate_id, transition_no, from_state, to_state, reason_code, occurred_at
      FROM dataset_publication_state_transition
      WHERE aggregate_id IN ('$E2E_INTENT_ID','$E2E_PUBLICATION_ID')
      ORDER BY occurred_at"
```

**失败时检查方向**：

| 现象 | 含义 | 处理 |
|---|---|---|
| `manifest` 仍 404 | B4 未生效 | 检查 `PLATFORM_MANIFEST_REGISTRATION_ENABLED=true`、platform-management 是否重启 |
| `409 MANIFEST_DIGEST_MISMATCH` | 摘要不匹配 | 必须对 Manifest **原始字节**取 SHA-256；注意路径中的 `claim_generation` 段 |
| `409 MANIFEST_REFERENCE_MISMATCH` | ref 与 Accepted Result 不一致 | 直接用 Accepted Result 的 `outputManifestRef` |
| `FAILED` + `WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED` | 用了 v2 | 改 `ruleSetVersion=1` 重试（同一 Intent 可重入） |
| `INDETERMINATE` + `DORIS_DATASOURCE_UNAVAILABLE` | Doris 不可用 | 查 §2.8 / C7 |
| `409 POINTER_REVISION_CONFLICT` | 期间有别的发布推进了 Pointer | **不要自动重试覆盖**；重新取基线评估 |
| `COMMITTED` 但 `pointer_revision` 未变 | **缺陷** | 记录并停止 |
| platform-management 启动失败 | rule set digest 冲突 | 见 §6.5，不要删表数据 |

**记录位置**：`$ACCEPT_DIR/09-04-b4-result.md`

### 9.5 B5：Gateway 有效与无效 API Key 检查

**前置**：§8.3.1 完成，identity 健康 200；§7.4 断言全部通过。

**① Identity 内部认证接口直连（绕过 Gateway）**

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

FULL="$(cat deploy/compose/secrets/identity_api_key_e5.caller)"
GW_TOKEN="$(awk -F= '/^IDENTITY_GATEWAY_TOKEN=/{print $2}' deploy/environments/.env.dev)"

curl -sS --noproxy '*' -m 5 \
  -X POST "http://127.0.0.1:8082/internal/auth/verify" \
  -H 'Content-Type: application/json' \
  -H "X-Gateway-Token: $GW_TOKEN" \
  -d "$(python3 -c 'import json,sys; print(json.dumps({"apiKey": sys.argv[1]}))' "$FULL")" \
  -w '\nHTTP %{http_code}\n' | tee "$ACCEPT_DIR/09-05-identity-verify.json"

unset FULL GW_TOKEN
```

**预期**：`HTTP 200`，响应体含 `callerId=e5-acceptance-caller` 与 `keyId=dev-e5-acceptance`。

| 结果 | 含义 |
|---|---|
| `200` + 正确 callerId | ✅ 已生效 |
| `401` | secret 与 hash 不匹配，或 keyId 未加载（identity 未重启） |
| `503` / 连接失败 | identity 未运行，或 `IDENTITY_GATEWAY_TOKEN` 未配置 |

**② 经 Gateway 的有效 Key 验证**

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

printf 'no key   -> %s\n' "$(curl -s --noproxy '*' -m 6 -o /dev/null -w '%{http_code}' \
  "http://127.0.0.1:8081/api/datasets/dataset.example.dwd-meituan-order/published-version")"

FULL="$(cat deploy/compose/secrets/identity_api_key_e5.caller)"
printf 'with key -> %s\n' "$(curl -s --noproxy '*' -m 10 -o /dev/null -w '%{http_code}' \
  -H "X-Api-Key: $FULL" \
  "http://127.0.0.1:8081/api/datasets/dataset.example.dwd-meituan-order/published-version")"
unset FULL
```

**预期**：`no key -> 401`，`with key -> 200`。

**③ 无效 Key 必须被拒绝**

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

printf 'wrong secret  -> %s\n' "$(curl -s --noproxy '*' -m 6 -o /dev/null -w '%{http_code}' \
  -H "X-Api-Key: dev-e5-acceptance.0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef" \
  "http://127.0.0.1:8081/api/datasets/dataset.example.dwd-meituan-order/published-version")"

printf 'unknown keyId -> %s\n' "$(curl -s --noproxy '*' -m 6 -o /dev/null -w '%{http_code}' \
  -H "X-Api-Key: no-such-key.0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef" \
  "http://127.0.0.1:8081/api/datasets/dataset.example.dwd-meituan-order/published-version")"

printf 'no dot        -> %s\n' "$(curl -s --noproxy '*' -m 6 -o /dev/null -w '%{http_code}' \
  -H "X-Api-Key: malformed-no-dot" \
  "http://127.0.0.1:8081/api/datasets/dataset.example.dwd-meituan-order/published-version")"

printf 'two dots      -> %s\n' "$(curl -s --noproxy '*' -m 6 -o /dev/null -w '%{http_code}' \
  -H "X-Api-Key: dev-e5-acceptance.abc.def" \
  "http://127.0.0.1:8081/api/datasets/dataset.example.dwd-meituan-order/published-version")"
```

**预期**：四项全部 **401**。

**通过标准**：
1. ① 返回 200 且 callerId 正确；
2. ② `no key -> 401`、`with key -> 200`；
3. ③ 四种无效凭证全部 401。

**失败时检查方向**：
- `with key -> 401` → hash 与明文不匹配（重新计算 hash 并核对），或 identity 未重启；
- `with key -> 503` → Identity 不可用，或 Gateway 与 Identity 的 `IDENTITY_GATEWAY_TOKEN` 不同值；
- 任一无效凭证返回 200 → **异常，立即停止并上报**（认证被绕过）；
- `no key -> 200` → **异常，立即停止并上报**。

**④ 确认 identity 已加载的 keyId 列表（只读日志）**

```bash
# IDEA 控制台查关键字（日志只打印 keyId，不打印 hash 或明文）：
#   Loaded 3 API key credential(s): [local-dev-key, s3-test-key, dev-e5-acceptance]
```

**记录位置**：`$ACCEPT_DIR/09-05-b5-result.md`（**不得记录明文 API Key 或 hash**）

---

## 10. 完整订单链路验收

> **本文不发明新的业务流程。** 严格按 [美团订单端到端人工验收操作手册](meituan-order-e2e-manual.md) 执行，本节只给出**检查位置与通过标准**的对应关系。

### 10.1 独立测试订单与安全边界

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

export E2E_ORDER_ID="E5-11-$(date +%Y%m%d%H%M%S)-$RANDOM"
export E2E_APP_ID="10001"
export E2E_POI_CODE="2000001"
export E2E_POI_NAME="E5-11合成门店"
export E2E_STATUS="4"
export E2E_PAY_TYPE="2"
export E2E_TOTAL="88.88"
export E2E_ORIGINAL="100.00"
export E2E_SHIPPING="3.00"
export E2E_CTIME="$(date -u +%s)"
export E2E_TS="$((E2E_CTIME + 120))"

echo "E2E_ORDER_ID = $E2E_ORDER_ID"
```

**纪律**：
1. **必须使用独立测试订单**（`E5-11-` 前缀 + 时间戳 + 随机数），不得复用历史订单号；
2. **不得破坏现有 Dev 业务数据**——不 `UPDATE`、不 `DELETE`、不 `TRUNCATE`；
3. 合成值**不得含 `%`**（否则两次解码会触发 `MEITUAN_FORM_ESCAPE_INVALID`）；
4. **不得以单个接口返回成功代替完整链路验收**。

### 10.2 逐环节检查位置与通过标准

| # | 环节 | 检查位置（表 / 接口） | 通过标准 | 手册章节（e2e-manual） |
|---|---|---|---|---|
| 1 | 回调接收 | `POST /internal/ingestion/meituan/callbacks/order-status` 响应体 | HTTP 200 + `{"data":"ok"}` | 手册 §5 |
| 2 | Ingestion 原始留存 | `ingestion_source_raw_callback` | `signature_status=VERIFIED`、`parse_status=INGESTED`、`failure_code IS NULL`、`body_sha256 = SHA2(raw_body,256)` | 手册 §6.1 |
| 3 | 业务记录 | `ingestion_record` | `business_event_type=ORDER`、`record_status=ACCEPTED`、同 `source_event_id` 计数为 1 | 手册 §6.2 |
| 4 | Outbox | `ingestion_event_outbox` | `delivery_status=PUBLISHED`、`broker_partition`/`broker_offset` 非空、`last_error_code IS NULL` | 手册 §6.3 |
| 5 | Kafka → Task Control | `task_ingestion_event_inbox` | `disposition=TASK_CREATED`、`task_id` 非空 | 手册 §7.1 |
| 6 | 任务与上下文 | `task_instance` / `task_execution_context_snapshot` | `task_type=MEITUAN_ORDER_OBSERVATION`、`pipeline_version=v1` | 手册 §7.2 |
| 7 | 执行请求 Outbox | `task_execution_request_outbox` → `worker_execution_request_inbox` | 前者 `PUBLISHED` + offset 非空；后者 `processing_status=REGISTERED` | 手册 §7.4 |
| 8 | Worker 领取 | `worker_execution_work_item` | `work_status=RESULT_REPORTED`、`claim_generation>=1`、`result_reported_at` 非空 | 手册 §8.2 |
| 9 | 执行结果 | `worker_execution_result` / `task_accepted_execution_result` | `outcome=SUCCEEDED`、`output_manifest_ref` 非空、`result_digest` 64 位十六进制 | 手册 §8.3 |
| 10 | ODS | `data_platform_poc.ods_meituan_order` | 新增 1 行；`callback_type=441`；金额 `*_yuan` 2 位小数；未提供的 `*_cent` 为 **NULL 而非 0** | 手册 §9 |
| 11 | DWD | `data_platform_poc.dwd_meituan_order` | `raw_status=4` → `order_status=ACCEPTED`、`status_mapping_evidence=VERIFIED_OFFICIAL` | 手册 §10.3 / §10.6 |
| 12 | DIM | `data_platform_poc.dim_meituan_order_status` | `business_usable=true`、`mapping_rule_version=meituan-order-status/v1` | 手册 §10.4 / §10.6 |
| 13 | DWS | `data_platform_poc.dws_meituan_order_status_daily` | `aggregate_rule_version=meituan-order-dws-daily/v1+Asia/Shanghai`；`status_sum = order_count_total` 且 `usability_sum = order_count_total` | 手册 §10.5 / §10.6 |
| 14 | Manifest | `dataset_output_manifest` / Intent 状态 | `status=OUTPUT_REGISTERED`、`memberCount=1`、`manifestSchemaVersion="2"` | 手册 §11.4 |
| 15 | Validation | `dataset_validation_run` | `result=PASSED`、`failed_rule_count=0`、`indeterminate_rule_count=0` | 手册 §11.5 |
| 16 | Publication | `dataset_publication` | `status=COMMITTED`、`committed_at` 非空 | 手册 §11.7 / §11.8 |
| 17 | Pointer | `dataset_published_pointer` | `pointer_revision` 比基线 **+1**；`dataset_version.content_state=AVAILABLE` | 手册 §11.8 |
| 18 | Data Service | `POST /internal/datasets/.../queries/.../execute` | `totalRows>=1`、字段值正确、`pointerRevision` 与 17 一致 | 手册 §12.3 |
| 19 | Gateway | `POST http://127.0.0.1:8081/api/datasets/.../execute`（带新 keyId） | 与 18 响应一致 | 手册 §13.3 |

### 10.3 必须理解的两个限制（否则会误判为缺陷）

**① "单成员"限制**：一个已发布的 `dataset_version` 只绑定一个 Manifest，该 Manifest 只含 **1 个成员**，由 Claim 四元组定位到 Doris 的**恰好一行**。因此受控查询返回的是"被发布的那一行"，**不是**"该表所有匹配行"。

**② 三个状态必须分开记录**：

| 状态 | 判定依据 |
|---|---|
| 数据已写入 Doris | §10.2 第 10～13 行能查到行 |
| 数据已发布 | §10.2 第 14～17 行全部满足 |
| 数据可通过服务查询 | §10.2 第 18～19 行 `totalRows >= 1` |

**只有第 3 个状态成立，才算"业务可用"。**

### 10.4 真实美团验签必须单独标记

> **本 Checklist 的全部回调都是合成报文 + 合成密钥。**
> 证据等级：`SYNTHETIC_TEST`。
> **真实美团平台验签：`UNVERIFIED`**（仓库无真实 `consumer_secret`，12 份样本的 `sig` 均为 `REDACTED`）。
>
> **不得用合成密钥的测试结果替代真实验签结论。** 验收报告中必须将"真实美团验签"单列一行，状态为 `NOT_VERIFIED`。

**同样未覆盖的真实性维度**（不得当作已验证）：

| 维度 | 状态 | 原因 |
|---|---|---|
| 真实报文字段完整性（如 172 变体、真实 `poiReceiveDetail` 结构） | `NOT_VERIFIED` | 无真实回调 |
| 真实报文编码细节（真实报文对 JSON 字段做两次编码） | `NOT_VERIFIED` | 合成报文只编码一次 |
| `consumer_secret` 是否需要 URL 编码 | `NOT_VERIFIED` | 官方条文未明确，当前实现按原文拼接不编码 |
| query 参数是否参与签名 | `NOT_VERIFIED` | 官方条文提到 query + form；当前实现只用 form |

**记录位置**：`$ACCEPT_DIR/10-01-full-chain.md`

---

## 11. 失败处理与回滚

> **总原则：不自动清理历史数据、不擅自修改业务状态、不通过"关闭验签"或"跳过校验"来绕过失败。**

### 11.1 配置注入失败时的恢复

**`.env.dev` 恢复**：

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 列出备份（§3.3 起每步都做了备份）
ls -lt deploy/environments/.env.dev.bak.* 2>/dev/null | head -5

# 恢复到指定备份（替换为实际文件名）
# cp -p deploy/environments/.env.dev.bak.YYYYMMDD-HHMMSS deploy/environments/.env.dev
# chmod 600 deploy/environments/.env.dev

# 或者只删除本次追加的行（更精细，不丢失他人改动）
# 定位本次追加的段落的起始行号，然后手工删除该段
grep -n 'E5-11' deploy/environments/.env.dev
```

**恢复后必须复核**：

```bash
grep -oE '^[A-Z_]+=' deploy/environments/.env.dev | sort | uniq -d   # 预期无输出
grep -cE '^[A-Z_]+=' deploy/environments/.env.dev                     # 记录新的键总数
```

**`identity_api_keys.yaml` 恢复**：

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform
ls -lt deploy/compose/secrets/identity_api_keys.yaml.bak.* 2>/dev/null | head -3

# 恢复（替换为实际备份名）
# cp -p deploy/compose/secrets/identity_api_keys.yaml.bak.YYYYMMDD-HHMMSS \
#       deploy/compose/secrets/identity_api_keys.yaml
# chmod 600 deploy/compose/secrets/identity_api_keys.yaml

# 复核：必须回到 2 条，且既有两个 keyId 都在
grep -c '^    - key-id:' deploy/compose/secrets/identity_api_keys.yaml
grep -q '^    - key-id: local-dev-key' deploy/compose/secrets/identity_api_keys.yaml && echo "local-dev-key OK"
grep -q '^    - key-id: s3-test-key'   deploy/compose/secrets/identity_api_keys.yaml && echo "s3-test-key OK"
```

> **注意**：删除 `identity_api_key_e5.caller` 后，该 secret **从此不可恢复**（hash 不可逆），需重新生成。这属于**不可逆操作**，执行前必须确认。

### 11.2 服务启动失败时的处理

**① 先看日志，定位错误码**

| 错误码 | 服务 | 含义 | 处理 |
|---|---|---|---|
| `RUNNER_LEASE_DURATION_INVALID` | worker-runtime | `lease-duration` 空或 ≤ 0 | 补 `WORKER_RUNTIME_RUNNER_LEASE_DURATION=2m` |
| `RUNNER_HEARTBEAT_INTERVAL_INVALID` | worker-runtime | `heartbeat-interval` 空或 ≤ 0 | 补 `WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL=20s` |
| `RUNNER_CONFIGURATION_INVALID` | worker-runtime | `heartbeat >= lease`，或 `max-concurrency` 越界 [1,256] | 修正为 `20s < 2m`、`max-concurrency=1` |
| `RUNNER_TARGET_ATTEMPT_REQUIRES_TASK` | worker-runtime | 给了 `target-attempt-id` 但没给 `target-task-id` | 补齐或都清空 |
| `RuleSetVersionConflictException` | platform-management | `dataset_validation_rule_set` 已有同名但 digest 不同的记录 | **不要删表数据**；请所有者决策（见 §6.5） |
| `secret hash must be a lowercase 64-character SHA-256 hex` | identity | YAML 中 hash 格式非法 | 重新生成 hash（§7.2） |
| `Duplicate API key id in configuration` | identity | keyId 重复 | 删除重复条目 |
| `API key expiresAt must be ISO-8601 instant` | identity | `expires-at` 格式错 | 改为 `2027-12-31T00:00:00Z` |
| `keyId is invalid` / `callerId is invalid` | identity | 违反 `[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}` | 修正标识符 |

**② 日志查看位置**

- IDEA：对应 Run Configuration 的 Console 标签；
- 若用历史脚本启动（**不推荐**）：`$LOG_DIR/<service>.log`。

**③ 恢复原配置的步骤**

```bash
# 1) 用备份恢复 .env.dev 或 identity_api_keys.yaml（§11.1）
# 2) 重新启动该服务，确认回到健康 200
# 3) 在记录中写明：失败服务、错误码、恢复动作、恢复后健康状态
```

### 11.3 API Key 验证失败时的撤销

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 1) 从 YAML 删除新增的 5 行（dev-e5-acceptance 那一条）
#    用备份恢复最安全：
# cp -p deploy/compose/secrets/identity_api_keys.yaml.bak.YYYYMMDD-HHMMSS \
#       deploy/compose/secrets/identity_api_keys.yaml

# 2) 删除明文文件（不可逆：secret 从此不可恢复）
# rm -f deploy/compose/secrets/identity_api_key_e5.caller

# 3) 重启 identity，确认回到 2 条
#    （日志应为：Loaded 2 API key credential(s): [local-dev-key, s3-test-key]）
```

**撤销后必须验证**：`local-dev-key` 与 `s3-test-key` 仍存在且 `enabled: true`，否则说明撤销动作误伤了既有凭证。

### 11.4 Runner 引起历史任务重新领取时的停止

**判定**：§2.10 记录的过期 Claim 被接管（`claim_generation` +1、`runner_id` 变化），且产生了**非预期的**执行结果或失败记录。

**立即停止后续验收**：

```bash
# 1) 停止 worker-runtime（在 IDEA 中 Stop '7-worker-runtime'）
# 2) 或：把开关改回 false 并重启
#    编辑 .env.dev：WORKER_RUNTIME_RUNNER_ENABLED=false
# 3) 确认 polling 已停止（日志）：Worker Runner polling stopped: runnerId=..., inFlight=...
```

**纪律**：
- **不得手工修改 `worker_execution_work_item`**（不改 `work_status`、不改 `lease_until`、不重置 `claim_generation`）；
- **不得删除**已产生的执行结果；
- 保留现场，先出报告再决定后续。

### 11.5 Manifest 或 Pointer 异常时的停止

**必须立即停止的情况**：

| 现象 | 严重性 | 动作 |
|---|---|---|
| `COMMITTED` 但 `pointer_revision` 未变 | **缺陷** | 停止，保留现场 |
| `COMMITTED` 但 `content_state != AVAILABLE` | **缺陷** | 停止，保留现场 |
| `409 POINTER_REVISION_CONFLICT` | 并发冲突 | **不要自动重试覆盖**；重新取基线评估 |
| Validation `FAILED` + schema 不一致 | 代码/表结构漂移 | 停止，`DESC` 目标表与 `DorisPhysicalOutputVerifier` 期望比对 |
| Validation `INDETERMINATE` | 存储暂不可读 | 查 Doris 连通性后**可重试**（幂等） |
| 物理行有但查询查不到 | 单成员限制（正常）或 Locator 不匹配 | 按手册 §12.3.1 比对 Locator，**不是缺陷** |

### 11.6 必须立即停止、不允许继续重试的情况

> 以下任一项出现，**立即停止全部后续操作**，保留现场（不清理、不回滚、不重启），先出报告。

| # | 情况 | 为什么必须停 |
|---|---|---|
| 1 | 无凭证的请求返回 **200**（Gateway 或 raw-payload 接口） | 认证被绕过，属 P0 安全缺陷 |
| 2 | 错误凭证返回 **200** | 同上 |
| 3 | `signature_status=SKIPPED` 被当作验签通过 | 把"未验证"伪装成"已验证" |
| 4 | 同一 `source_event_id` 在 `ingestion_record` 出现 **2 行** | 幂等键失效，属缺陷 |
| 5 | `*_cent` 列把 NULL 写成 **0** | 破坏"NULL 与 0 可区分"的契约 |
| 6 | `COMMITTED` 但 Pointer 未前进 / `content_state != AVAILABLE` | 发布事务异常 |
| 7 | 连续 **3 次** 相同 `failure_code` 的验签失败 | 继续重试只会放大流量，须先定位 |
| 8 | `dataset_validation_rule_set` digest 冲突导致 platform-management 启动失败 | 需要所有者决策，不得删表数据 |
| 9 | 发现密钥明文出现在日志、报告或 Git | 安全事故 |
| 10 | 发现 `.env.dev` 被 Git 跟踪（`git ls-files` 能匹配） | 安全事故 |

### 11.7 回滚总表

| 操作 | 风险 | 回滚方式 | 可逆性 |
|---|---|---|---|
| 追加 B1/B2/B3/B4 到 `.env.dev` | 值写错 → 启动失败 | 用 `.env.dev.bak.*` 恢复，或删除追加段落 | 可逆 |
| 启用 B3 runner | 接管历史过期 Claim | `WORKER_RUNTIME_RUNNER_ENABLED=false` + 重启 | 可逆（但已接管的 Claim 不回到原状态） |
| 启用 B4 | 首次启动写 2 条 rule set；Doris 不可用时 Validation 失败 | `PLATFORM_MANIFEST_REGISTRATION_ENABLED=false` + 重启 | 配置可逆；**已写入的 rule set 不自动删除**（且不应删除） |
| 追加 B5 keyId 到 YAML | 缩进错 → identity 启动失败 | 用备份恢复，或删除追加的 5 行 | 可逆 |
| 写入 `identity_api_key_e5.caller` | 明文落盘 | 删除文件 | **不可逆**（secret 需重新生成） |
| 覆盖既有 `local-dev-key` 的 hash | 原明文立即失效 | **不要覆盖** | 不可逆 |
| 发布（改 Pointer） | 对外可见版本变化 | **不支持自动回滚**；只能发布一个回退版本 | 需显式操作 |

---

## 12. 最终验收记录

### 12.1 结果表（逐项填写）

> 状态只能取：`NOT_STARTED` / `BLOCKED` / `PASS` / `FAIL` / `NOT_VERIFIED`。
> **不得将 `NOT_VERIFIED` 写成 `PASS`。**

| 项目 | 结果 | 证据 | 备注 |
|---|---|---|---|
| 操作授权（C1～C8） | `NOT_STARTED` | `$ACCEPT_DIR/00-authorization.md` | 每项必须有确认人/时间/结论 |
| 恢复前检查（§2.1～§2.10） | `NOT_STARTED` | `$ACCEPT_DIR/02-*.txt` | 含实时 Claim 数量 |
| B1（验签配置） | `NOT_STARTED` | `$ACCEPT_DIR/09-01-b1-result.md` | 合成密钥；真实验签另计 |
| B2（原始报文读取认证） | `NOT_STARTED` | `$ACCEPT_DIR/09-02-b2-result.md` | 四项探测矩阵 |
| B3（Runner 领取/心跳/执行） | `NOT_STARTED` | `$ACCEPT_DIR/09-03-b3-result.md` | 含历史接管核对 |
| B4（Manifest/Validation/Publication/Pointer） | `NOT_STARTED` | `$ACCEPT_DIR/09-04-b4-result.md` | 405 判别 + 实际登记 |
| B5（Gateway API Key） | `NOT_STARTED` | `$ACCEPT_DIR/09-05-b5-result.md` | 有效 + 4 种无效 |
| 服务健康检查（九端口） | `NOT_STARTED` | `$ACCEPT_DIR/08-01-restart.txt` | 含启动时间对比 |
| 完整订单链路 | `NOT_STARTED` | `$ACCEPT_DIR/10-01-full-chain.md` | 19 个环节逐项 |
| Gateway 查询 | `NOT_STARTED` | `$ACCEPT_DIR/09-05-b5-result.md` | 与 Data Service 响应比对 |
| 真实美团验签 | `NOT_VERIFIED` | — | **仓库无真实密钥，无法验证** |

### 12.2 必须随记录提交的补充信息

```bash
cat > "$ACCEPT_DIR/12-01-summary.md" <<EOF
# E5-11 执行摘要

- 执行人：
- 执行开始 / 结束时间：
- Git 分支 / HEAD：
- 证据目录：$ACCEPT_DIR

## 授权
- C1 重启范围（逐服务列出）：
- C2 密钥生成：
- C3 新增 keyId（不覆盖既有）：
- C4 接管历史过期 Claim：
- C5 request-url：
- C6 PLATFORM_POC_BOOTSTRAP_ENABLED=false：
- C7 Doris 密码策略：
- C8 .env.dev 权限：

## 实际重启范围
- 已重启（逐服务 + 原因 + 启动时间）：
- 未重启（逐服务 + 理由）：

## 历史过期 Claim
- §2.10 实测数量：
- 是否被接管：
- 接管后 claim_generation 变化：

## 测试订单
- E2E_ORDER_ID：
- task_id / attempt_id：
- write_intent_id / publication_id：
- pointer_revision（前 → 后）：

## 未验证 / 阻塞项
（逐项列出，不得省略）

## 遗留风险
（逐项列出）
EOF
echo "摘要模板已写入 $ACCEPT_DIR/12-01-summary.md"
```

### 12.3 收尾检查（不得跳过）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

echo "=== 工作区应仍为 1 个修改 + 6 个未跟踪（+ 本次新增文档）==="
git status --porcelain=v1 --untracked-files=all

echo "=== 未意外修改受版本控制的文件 ==="
git diff --stat

echo "=== 服务启动时间（确认只重启了预期范围）==="
for pid in $(pgrep -f 'com\.mtx\.dataplatform'); do
  printf '%s  %s\n' "$pid" "$(ps -p "$pid" -o lstart=)"
done

echo "=== 明文未进入 Git ==="
git check-ignore -v deploy/environments/.env.dev deploy/compose/secrets/identity_api_key_e5.caller
```

**通过标准**：
1. `git status` 中的修改/未跟踪文件与 §2.1 一致（本任务新增的 Checklist 文档除外）；
2. `git diff --stat` **无**受版本控制文件的意外改动；
3. 只有预期的 4 个服务启动时间变化；
4. 两个敏感路径都被 gitignore。

---

## 13. 配置项速查表（含代码依据）

| 阻塞 | 环境变量 | 服务 | 默认值 | 推荐值 | 读取位置（代码） | 重启 |
|---|---|---|---|---|---|---|
| B1 | `INGESTION_MEITUAN_CONSUMER_SECRET` | ingestion | `""` | `openssl rand -hex 24` | `MeituanCallbackService` 构造器 `@Value`（第 55 行） | 是 |
| B1 | `INGESTION_MEITUAN_REQUEST_URL` | ingestion | `""` | C5 确认的 URL | 同上（第 56 行） | 是 |
| B1 | `INGESTION_MEITUAN_REQUIRE_SIGNATURE` | ingestion | `true` | `true`（不变） | 同上（第 57 行） | 是 |
| B2 | `WORKER_INGESTION_TOKEN` | ingestion + worker-runtime | `""` | `openssl rand -hex 32`（**两端同值**） | `InternalServiceTokenVerifier` 构造器 / `IngestionRawPayloadResolver` 构造器（第 52 行） | 是（两端） |
| B3 | `WORKER_RUNTIME_RUNNER_ENABLED` | worker-runtime | `false` | `true` | `WorkerExecutionPollingLoop` `@ConditionalOnProperty`（第 31 行） | 是 |
| B3 | `WORKER_RUNTIME_RUNNER_LEASE_DURATION` | worker-runtime | **无默认（必填）** | `2m` | 同上构造器（第 80 行） | 是 |
| B3 | `WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL` | worker-runtime | **无默认（必填）** | `20s` | 同上构造器（第 81 行） | 是 |
| B3 | `WORKER_RUNTIME_RUNNER_POLL_DELAY` | worker-runtime | `1000ms` | 保持默认 | 同上（第 78 行） | 是 |
| B3 | `WORKER_RUNTIME_RUNNER_MAX_CONCURRENCY` | worker-runtime | `1` | 保持默认 | 同上（第 79 行） | 是 |
| B3 | `WORKER_RUNTIME_RUNNER_TARGET_TASK_ID` | worker-runtime | `""` | 默认空（**用完必须清空**） | 同上（第 83 行） | 是 |
| B3 | `WORKER_RUNTIME_RUNNER_MAX_CLAIMS` | worker-runtime | `""`（不限） | 保持默认 | 同上（第 85 行） | 是 |
| B4 | `PLATFORM_MANIFEST_REGISTRATION_ENABLED` | platform-management | `false` | `true` | 11 个类的 `@ConditionalOnProperty` | 是 |
| B4 | `PLATFORM_MANIFEST_ROOT` | platform-management | `/var/lib/data-platform/worker-output` | `~/.data-platform/dev`（**已配置**） | `LocalFileOutputManifestStore` | 是 |
| C6 | `PLATFORM_POC_BOOTSTRAP_ENABLED` | platform-management + data-service | `false` | **保持 `false`** | `DatasetReadContractBootstrapConfiguration` / `QueryDefinitionBootstrapConfiguration` | 是（若改变） |
| B5 | `identity.api-keys[*]` | identity | `[]` | 新增 `dev-e5-acceptance` | `ApiKeyCredentialRepository`（`@ConfigurationProperties(prefix="identity")`） | 是 |
| B5 | `IDENTITY_GATEWAY_TOKEN` | identity + gateway | `""` | 保持现有值（**已配置**，48 字符） | `InternalAuthenticationController` / `CallerAuthenticationClient` | 否 |

---

## 14. 待服务所有者确认的事项（汇总）

| # | 事项 | 状态 | 说明 |
|---|---|---|---|
| C1 | 重启授权及**具体服务列表** | **待确认** | 本文核验出的最小范围是 4 个服务；若所有者要求重启九个，需逐服务说明原因 |
| C2 | 生成/使用 Dev 测试密钥 | **待确认** | 涉及 B1/B2/B5 三个密钥 |
| C3 | B5 新增 keyId（不覆盖既有） | **待确认** | 既有明文不可得（无 `.caller` 文件） |
| C4 | 允许 Runner 接管历史过期 Claim | **待确认** | 数量须由 §2.10 实测，**不得沿用 E5-10 的 `claim_generation=31` 观测值** |
| C5 | `request-url` 实际取值 | **待确认** | 必须与客户端签名 URL 逐字一致 |
| C6 | `PLATFORM_POC_BOOTSTRAP_ENABLED` 保持 `false` | **待确认** | ⚠️ 历史脚本 `deploy/dev/e5-01-03-run-services.sh` 硬编码为 `true`，禁止使用 |
| C7 | Doris 密码策略与连接状态 | **待确认** | 当前 `.env.dev` 中密码为空（长度 0） |
| C8 | `.env.dev` 明文配置的访问权限 | **待确认** | 已被 gitignore（第 44 行），权限 600 |
| U1 | `consumer_secret` 是否需 URL 编码 | **未确定** | 当前按原文拼接不编码 |
| U2 | query 参数是否参与签名 | **未确定** | 当前只用 form |
| U3 | 真实美团 `consumer_secret` | **NOT_AVAILABLE** | 仓库无合法真实密钥 |
| U4 | 既有 `local-dev-key` / `s3-test-key` 是否有其他调用方 | **待确认** | 决定能否安全覆盖（本文建议**不覆盖**） |
| U5 | 五项配置是否需经 Gateway/反向代理暴露 | **待确认** | 若改变，C5 的 `request-url` 必须同步 |

---

## 15. 本次核验结果汇总（E5-11 编制依据）

### 15.1 已核验为真（附依据）

| # | 核验项 | 结论 | 依据 |
|---|---|---|---|
| 1 | Git 基线 | 分支 `feature/developer-edition-example`、HEAD `2bf6ced`、ahead/behind `0/0` | `git rev-parse` / `git rev-list` |
| 2 | 工作区 | 1 个修改 + 6 个未跟踪文件，原样保留 | `git status --porcelain -uall` |
| 3 | 既有修改内容 | `DatasetPublicationController.java` 仅删除 8 行 Javadoc，无逻辑变化 | `git diff` |
| 4 | `.env.dev` | 40 个键，**无重复键**，权限 600，被 `.gitignore:44` 排除 | `grep` / `ls -l` / `git check-ignore` |
| 5 | `.env.dev.example` | 45 个键；模板有而实际缺 5 个键 | `comm -23` |
| 6 | B1 两键在模板中缺失 | `grep -c` = 0 | 实测 |
| 7 | B3 两个时长在模板中缺失 | `grep -c` = 0 | 实测 |
| 8 | 五项配置键名与默认值 | 与 E5-10 一致 | 逐服务 `application.yml` |
| 9 | 无 Nacos 配置中心 | 全仓库 `services/*/src/main` 无 `nacos-config`、无 `spring.config.import`、无 `@RefreshScope` | 全量 `Grep` |
| 10 | Actuator 暴露 | 九服务均仅 `health,info`，`/actuator/env` 为 404 | 逐服务 `application.yml` |
| 11 | B2 响应矩阵 | 503/401/404/405 四态，方法与路径判定顺序 | `RawPayloadAuthenticationFilter` 逐行 |
| 12 | B2 受保护路径 | `^/internal/ingestion/records/[^/]+/raw-payload$` | 常量定义 |
| 13 | B3 fail-closed | 6 条构造期约束，违反即启动失败 | `WorkerExecutionPollingLoop` 第 87～101 行 |
| 14 | B3 过期 Claim 接管 | `CLAIMED`/`RUNNING` 且 `lease_until <= UTC_TIMESTAMP(6)` 可被领取 | `WorkerExecutionClaimRepository` SQL |
| 15 | B4 受门控类数量 | **11 个**文件 | 全量枚举 |
| 16 | **B4 启动期写副作用（新发现）** | `PocValidationRuleSetConfiguration` 的 `ApplicationRunner` 首次启用会写 2 条 rule set；digest 冲突则启动失败 | 源码 + `ValidationRuleSetRegistryService` |
| 17 | B4 Doris 软依赖 | `RoutingPhysicalOutputVerifier` 用 `ObjectProvider<DataSource>`，Doris 关闭不阻止启动，校验返回 `DORIS_DATASOURCE_UNAVAILABLE` | 第 34、71 行 |
| 18 | B4 v2 规则集限制 | 美团四层表在 v2 路径一律 `WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED` | `DorisPhysicalOutputVerifier` 第 174～195 行 |
| 19 | B5 是配置属性非数据库 | identity 无 `db/` 目录、pom 无 jdbc/flyway/mysql、yml 无 datasource | 实测 |
| 20 | B5 hash 算法 | 单轮 SHA-256，`parseSecretHash` 要求 `[0-9a-f]{64}` | `ApiKeyCredential` |
| 21 | B5 凭证格式 | `<keyId>.<secret>`，恰一个点，secret 内不得含点 | `ApiKeyAuthenticationService.parse` |
| 22 | B5 标识符约束 | `[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}` | `SAFE_IDENTIFIER` |
| 23 | **B5 Gateway 无需重启（新核验）** | Gateway 无凭证缓存，每次请求实时调 Identity | `CallerAuthenticationFilter` + `CallerAuthenticationClient` |
| 24 | `identity_api_keys.yaml` | 2 条，权限 600，hash 64 位小写十六进制，**无 `.caller` 明文文件** | 实测 |
| 25 | **历史脚本冲突（新发现）** | `deploy/dev/e5-01-03-run-services.sh` 硬编码 `PLATFORM_POC_BOOTSTRAP_ENABLED=true` + 合成密钥 | 第 24、26、30 行 |
| 26 | `create-local-secrets.sh` 位置 | 在 `deploy/compose/`，非 `deploy/scripts/` | `find` |
| 27 | `PLATFORM_POC_BOOTSTRAP_ENABLED` 消费方 | platform-management **与 data-service** 两处 | 逐服务 `application.yml` |
| 28 | 九服务端口 | 8081～8089 与手册一致 | 逐服务 `application.yml` |
| 29 | 九服务 jar | 全部存在 | `ls target/*.jar` |
| 30 | 命令工具可用性 | `mysql` / `openssl` / `shasum` / `python3` 均存在 | `which` |
| 31 | hash 命令口径 | `openssl dgst -sha256` 与 `shasum -a 256` 输出一致 | 用非密钥的测试值实测 |
| 32 | YAML 断言命令 | 在真实文件上实测通过（2 条、64 位小写十六进制） | 实测 |

### 15.2 未能实测（必须由执行者完成）

| # | 项目 | 原因 | 执行者动作 |
|---|---|---|---|
| 1 | 九服务当前运行状态与端口 | 本任务禁止探测运行中的 Dev 环境 | §2.6、§2.7 |
| 2 | 中间件连通性 | 同上 | §2.8 |
| 3 | Manifest / Pointer / Version 实时基线 | 同上 | §2.9 |
| 4 | 过期 Claim 实时数量 | 同上 | §2.10 |
| 5 | `.env.dev` 中密钥的实际值 | 本任务不读取密钥 | 只核对长度 |
| 6 | 真实美团验签 | 仓库无真实密钥 | 记为 `NOT_VERIFIED` |

### 15.3 本次实际重启范围及依据

**结论：4 个服务**——`identity`、`ingestion`、`worker-runtime`、`platform-management`。

**依据**：五项配置的**实际消费者**（§8.1 逐项代码依据）。gateway 因无凭证缓存而无需重启；pipeline / scheduler / task-control 不消费五项配置；data-service 仅在 `PLATFORM_POC_BOOTSTRAP_ENABLED=true` 时才相关，而 C6 要求保持 `false`。

**不采用的方案**：E5-10 §8.1 推荐的"一次性重启九个服务"。理由见 §8.4（无配置收益、归因困难、扩大影响面、日志交错）。

### 15.4 历史过期 Claim 的独立授权门禁

**已建立**：
1. C4 是**独立**的授权项，不与 C1（重启）捆绑；
2. §2.10 提供量化手段（`expired_takeover_candidates`），且明确**不得沿用 E5-10 的历史观测值**；
3. §5.2 说明"不确认则不得启动 Runner"的具体操作（注入配置但保持 `enabled=false`）；
4. §11.4 给出停止后续验收的步骤，且禁止手工改库。

### 15.5 B5 不依赖不存在的数据库表

**已核验**：identity **没有数据库**（无 `db/` 目录、pom 无 jdbc/flyway/mysql、yml 无 datasource）。B5 全部通过 `identity.api-keys` **配置属性**完成，本文所有 B5 命令都基于配置文件与 HTTP 接口，**无任何 SQL**。

### 15.6 密钥不进入 Git / 普通文档 / 日志

**已保障**：
1. `.env.dev` 被 `.gitignore:44` 排除（实测）；
2. `deploy/compose/secrets/` 被 `.gitignore:56` 排除（实测）；
3. 本文**不含任何真实密钥或 hash 值**；
4. 所有命令只输出**长度与断言结果**，不输出值；
5. 服务端日志只打印 keyId，不打印 hash 或明文（`ApiKeyCredentialRepository` 第 60～61 行）；
6. 验收报告模板明确要求"不得记录明文 API Key 或 hash"（§9.5）。

---

## 16. 变更记录

| 日期 | 变更 | 依据 |
|---|---|---|
| 2026-12-24 | 首版。基于 `2bf6ced` 的代码与配置文件逐行核验编制 | 本文 §15.1 |

### 16.1 维护触发条件

| 变化 | 需更新章节 |
|---|---|
| 配置键名或默认值变化 | §13 全表 + 对应 B 小节 |
| `@ConditionalOnProperty` 门控条件变化 | §3.1、§5.1、§6.2 |
| `identity.api-keys` 改为数据库存储 | §7.1、§7.6 |
| Gateway 引入凭证缓存 | §7.1、§8.1、§8.3.5（Gateway 将需要重启） |
| `PLATFORM_POC_BOOTSTRAP_ENABLED` 的消费方变化 | §6.1、§8.1、§8.3.5 |
| 服务端口或启动方式变化 | §2.7、§8.3 |
| `RawPayloadAuthenticationFilter` 的响应码变化 | §4.1、§9.2 |
| `WorkerExecutionPollingLoop` 的构造约束变化 | §5.1、§5.4、§11.2 |
| `PocValidationRuleSetConfiguration` 的登记行为变化 | §6.5、§11.2 |
| Doris 认证方式变化 | §6.2、C7 |
| 新增/删除服务 | §2.7、§8.1 |

### 16.2 待办：索引登记

本文按 `docs/README.md` 的治理规则应登记到「业务接入文档」之后（新增「验收操作手册」分组）。

**本次编制未修改 `docs/README.md`**，因为任务边界限定"只提交本任务新增文档"。建议由文档负责人后续单独提交：

```text
docs/README.md → ### 业务接入文档 之后新增：

### 验收操作手册

- [美团订单端到端人工验收操作手册](acceptance/meituan-order-e2e-manual.md)：派生操作手册。按执行顺序给出
  「回调 → Ingestion → Kafka → Task Control → Worker → Doris ODS/DWD/DIM/DWS →
  Manifest/Validation/Publication/Pointer → Data Service/Gateway」每一步的可复制命令、预期结果、
  失败处理与安全停止条件；含运行时配置核验方法（证据表探针）、合成回调签名脚本、分层 SQL、
  ADS 未实现声明与实测环境阻塞清单。不覆盖 ADS（未实现）与真实美团验签（UNVERIFIED）。
- [美团订单 Dev 环境配置恢复清单（E5-10）](acceptance/meituan-order-dev-configuration-recovery.md)：派生操作清单。
  逐项给出 B1～B5 五项阻塞的配置键、所属服务、当前状态证据、推荐值、生成/注入命令、生效方式、
  验证方法与判定矩阵；含依赖关系图、推荐恢复顺序、C1～C8 确认清单、回滚与强制前置校验。
- [美团订单 Dev 环境配置恢复与验收执行 Checklist（E5-11）](acceptance/meituan-order-dev-configuration-execution-checklist.md)：派生操作 Checklist。
  把 E5-10 的配置依据转成可由服务所有者逐项执行的操作步骤：C1～C8 授权门禁、恢复前只读检查、
  B1～B5 注入与验证、**按实际消费者核验出的 4 服务最小重启范围**（非九个）、分项验收矩阵、
  完整链路 19 环节检查点、失败处理与回滚、结果记录表（含 NOT_VERIFIED 纪律）。
```
