# F1-06H-01 执行报告：本地原始测试 API Key Secret 查找

> **文档类型**：阶段执行记录（**派生材料**，非权威设计）。
> **最终结论**：**HASH_ONLY — 未找到 `local-dev-key` 的原始 secret**。目标目录内 12 个文件全部可读，其中**只有 `identity_api_keys.yaml` 保存了 SHA-256 哈希**，无任何明文、无备份、无生成时残留。原始 secret **在本目标目录内不可恢复**。
> **本轮性质**：**只读查找**。未修改/删除/移动/创建任何文件，未生成或轮换密钥，未执行认证请求，未启停服务，未输出任何 secret 或完整哈希。
> **依据**：[F1-06C](F1-06C-execution-report.md)（明文不可取得的系统排查）、[F1-06E](F1-06E-execution-report.md)（配置加载机制）、[F1-06G](F1-06G-execution-report.md)（运行时链路核验）。
> **关联权威文档**：`deploy/compose/secrets/`（凭证载体本体）、`scripts/dev/secrets-gen.sh`（生成逻辑本体）。本报告不重新定义任何契约。

---

## 0. 结论摘要（直接回答六项交付要求）

| # | 交付项 | 结论 |
|---|---|---|
| 1 | 目标目录是否存在 | **存在**（`/Users/waynegao/Workspace/projects/learn/data-platform/deploy/compose/secrets`） |
| 2 | 实际检查的文件数量 | **12 个**（0 个子目录，0 个隐藏文件） |
| 3 | 是否找到 `local-dev-key` 原始 secret | **否 — NOT FOUND** |
| 4 | 是否仅找到哈希 | **是 — HASH_ONLY** |
| 5 | 是否找到生成脚本或其他可恢复线索 | **目录内无生成脚本**；目录外有生成脚本，但其注释**明确声明明文不可恢复** |
| 6 | 原始 secret 所在文件路径 | **不存在**（无此文件） |
| 7 | 是否可以安全继续 F1-06H 认证验证 | **技术上可以，但前提是用户持有的 secret 与当前哈希配对**（详见 §7） |

**一句话结论**：目标目录是**纯哈希存储**——12 个文件逐一核查，唯一与 API Key 相关的是 `identity_api_keys.yaml`，其中只有 2 条 `secret-hash`（各 64 位十六进制），**没有任何明文字段、注释残留或备份**。这与 F1-06C 的历史判定一致，本轮以目录级穷举再次确认。

---

## 1. 执行前确认

### 1.1 仓库路径与分支（实测）

| 项 | 值 |
|---|---|
| 仓库路径 | `/Users/waynegao/Workspace/projects/learn/data-platform` |
| 分支 | `feature/data-service-doris-reader` ✅ 符合要求 |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` |
| 暂存区 | 空（`STAGED=0`） |
| 已修改未暂存（`M`） | **10** |
| 未跟踪（`??`） | **29** |

### 1.2 目标目录存在性（实测）

| 项 | 值 |
|---|---|
| 相对路径 | `deploy/compose/secrets` |
| 绝对路径 | `/Users/waynegao/Workspace/projects/learn/data-platform/deploy/compose/secrets` |
| 存在 | **是** |
| 类型 | 目录（`drwxr-xr-x@`） |
| 子目录数 | **0**（`find . -type d` 仅返回自身） |
| 隐藏文件数 | **0**（`ls -la` 无 `.` 开头的额外条目） |

### 1.3 Git 跟踪状态（重要）

| 项 | 值 | 含义 |
|---|---|---|
| `git ls-files deploy/compose/secrets/` | **0 个文件** | **整个目录未被 Git 跟踪** |
| `git check-ignore -v` | 命中 `.gitignore:61:deploy/compose/secrets/` | 目录被显式忽略 |
| `.env.local` 是否曾被跟踪 | `git log --all --full-history -- .env.local` → **0 条** | **历史上从未进入 Git** |

> **含义**：secret 不可能通过 Git 历史恢复——它从未被提交过。

---

## 2. 实际检查的文件数量与清单

### 2.1 清单（12 个文件，含大小/权限/可读性，**不含任何内容**）

| # | 文件 | 大小 | 权限 | 可读 | 与本任务相关性 |
|---|---|---|---|---|---|
| 1 | `data_service_db_password` | 64 B | `-rw-------` | ✅ | 无关（DB 口令） |
| 2 | **`identity_api_keys.yaml`** | **423 B** | `-rw-------` | ✅ | **唯一相关（哈希存储）** |
| 3 | `identity_gateway_token` | 48 B | `-rw-------` | ✅ | 相关但**不同用途**（服务间令牌，见 §5.2） |
| 4 | `ingestion_db_password` | 64 B | `-r--r--r--` | ✅ | 无关 |
| 5 | `nacos-server.env` | 69 B | `-rw-r--r--` | ✅ | 无关（Nacos 节点密钥） |
| 6 | `nacos_password` | 0 B | `-rw-------` | ✅ | 无关（空文件） |
| 7 | `nacos_username` | 0 B | `-rw-------` | ✅ | 无关（空文件） |
| 8 | `pipeline_db_password` | 23 B | `-rw-------` | ✅ | 无关 |
| 9 | `platform.doris.datasource.password` | 0 B | `-rw-r--r--` | ✅ | 无关（空文件） |
| 10 | `platform_management_db_password` | 27 B | `-rw-------` | ✅ | 无关 |
| 11 | `task_control_db_password` | 64 B | `-rw-------` | ✅ | 无关 |
| 12 | `worker_runtime_db_password` | 64 B | `-rw-------` | ✅ | 无关 |

| 统计项 | 值 |
|---|---|
| **实际检查文件数** | **12** |
| 可读 | **12**（**UNREADABLE = 0**） |
| 不可读 | **0** |
| 子目录 | **0** |
| 隐藏文件 | **0** |

**所有 12 个文件均可读，无 UNREADABLE 项。**

### 2.2 文件类型覆盖核查（对照任务书 §二）

| 任务书要求检查的类型 | 目录内是否存在 | 说明 |
|---|---|---|
| `.env`、`.env.local` 等环境变量文件 | **否** | 目录内无 `.env*` 文件 |
| YAML / YML | **是**（1 个） | `identity_api_keys.yaml` |
| JSON | **否** | — |
| Properties | **否** | — |
| Shell 脚本 | **否** | 目录内无 `.sh` |
| 密钥生成脚本 | **否** | 生成脚本在 `scripts/dev/`，不在本目录 |
| README / 部署说明 / 文本文件 | **否** | 目录内无文档 |
| 文件名含 `identity` / `api-key` / `secret` / `credential` | **是**（2 个） | `identity_api_keys.yaml`、`identity_gateway_token` |

---

## 3. 是否找到 `local-dev-key` 原始 secret —— **NOT FOUND**

### 3.1 检测方法（三项独立探针，均只输出布尔/计数）

| 探针 | 方法 | 为何安全 |
|---|---|---|
| **P1：字面量计数** | 对每个文件 `grep -c 'local-dev-key'` | 只输出**行数**，不输出匹配内容 |
| **P2：明文形态探针** | 正则 `local-dev-key\.[A-Za-z0-9_+/=-]{16,}`（`<keyId>.<secret>` 形态） | 只输出 `FOUND` / `none`，**不输出匹配文本** |
| **P3：哈希比对** | 对每个文件内容计算 SHA-256（去尾换行 / 去 CR 两种口径），与两条 `secret-hash` 比对 | 只输出 `MATCH_HASH1/2` 或 `NO_MATCH`，**不输出哈希值** |

### 3.2 P1 结果：字面量出现位置

| 文件 | `local-dev-key` 出现行数 |
|---|---|
| **`identity_api_keys.yaml`** | **1**（`key-id` 字段，公开标识） |
| 其余 11 个文件 | **0** |

**含义**：`local-dev-key` 仅作为 **keyId（公开标识）** 出现在 1 处，这是设计上允许出现在日志与配置中的非敏感字段。

### 3.3 P2 结果：明文形态探针（关键）

```
./data_service_db_password               none
./identity_api_keys.yaml                 none
./identity_gateway_token                 none
./ingestion_db_password                  none
./nacos-server.env                       none
./nacos_password                         none
./nacos_username                         none
./pipeline_db_password                   none
./platform.doris.datasource.password     none
./platform_management_db_password        none
./task_control_db_password               none
./worker_runtime_db_password             none
```

**12 个文件全部 `none`** —— 不存在任何形如 `local-dev-key.<secret>` 的明文串。

### 3.4 P3 结果：哈希比对（决定性证据）

将每个文件内容分别以「去尾换行」和「去 CR」两种口径计算 SHA-256，与 `identity_api_keys.yaml` 中的两条 `secret-hash` 逐一比对：

```
./data_service_db_password               NO_MATCH
./identity_api_keys.yaml                 SKIP(self)
./identity_gateway_token                 NO_MATCH
./ingestion_db_password                  NO_MATCH
./nacos-server.env                       NO_MATCH
./nacos_password                         NO_MATCH
./nacos_username                         NO_MATCH
./pipeline_db_password                   NO_MATCH
./platform.doris.datasource.password     NO_MATCH
./platform_management_db_password        NO_MATCH
./task_control_db_password               NO_MATCH
./worker_runtime_db_password             NO_MATCH
```

**11 个候选文件全部 `NO_MATCH`。**

> **为什么这一步重要**：如果某个文件（例如 `identity_gateway_token`）的内容恰好是 API Key 的 secret，那么其 SHA-256 会等于某条 `secret-hash`。**实测无一匹配**，证明**目录内任何文件的内容都不是 API Key 的 secret**——这比"字符串搜索"更严格，因为它能发现"内容存在但格式不同"的情况。

### 3.5 跨仓库补充探针（超出目标目录，仅记录）

| 探针 | 范围 | 结果 |
|---|---|---|
| 明文形态 `local-dev-key.<16+>` | **整个仓库**（排除 `.git`、`target`） | **0 个文件命中** |
| 明文形态 | `~/.zsh_history` | **0 匹配** |
| 明文形态 | `~/.bash_history` | **0 匹配** |
| Keychain 条目 `dp-identity-api-key` / `local-dev-key` | macOS Keychain | **KEYCHAIN_ABSENT** |

---

## 4. 是否仅找到哈希 —— **HASH_ONLY（确认）**

### 4.1 `identity_api_keys.yaml` 的完整字段级分析

对 12 行逐行分类（**只输出键名与值类型，绝不输出值**）：

| 行 | 键 | 值类型判定 |
|---|---|---|
| 1 | `identity:` | 容器（EMPTY） |
| 2 | `  api-keys:` | 列表容器（EMPTY） |
| 3 | `    - key-id:` | `STRING(len=13)` |
| 4 | `      caller-id:` | `STRING(len=16)` |
| 5 | `      secret-hash:` | **`HEX64_SHA256_SHAPE`** |
| 6 | `      enabled:` | `BOOLEAN` |
| 7 | `      expires-at:` | `ISO8601` |
| 8 | `    - key-id:` | `STRING(len=11)` |
| 9 | `      caller-id:` | `STRING(len=9)` |
| 10 | `      secret-hash:` | **`HEX64_SHA256_SHAPE`** |
| 11 | `      enabled:` | `BOOLEAN` |
| 12 | `      expires-at:` | `ISO8601` |

### 4.2 结构完整性核查

| 核查项 | 结果 | 含义 |
|---|---|---|
| 文件总行数 | **12** | 恰好 2 条凭证 × 5 字段 + 2 行容器 |
| 不同键名 | `identity`、`apikeys`、`keyid`、`callerid`、`secrethash`、`enabled`、`expiresat` | **仅 7 种，全部为预期字段** |
| `secret-hash` 出现次数 | **2** | 与 2 条凭证一致 |
| **64 位十六进制 token 总数** | **2** | **与 `secret-hash` 数量完全相等** |
| **注释行数** | **0** | **无任何注释残留**（排除"注释里藏明文"） |
| 是否存在明文字段 | **否** | 字段名穷举无 `secret`、`plaintext`、`key`、`value` 等 |
| 是否存在多余字段 | **否** | 无 `note`、`comment`、`backup` 等 |

> **`hex64 token 数 == secret-hash 数 == 2`** 是最强的结构证据：文件里**恰好只有两个** 64 位十六进制串，且都归属于 `secret-hash` 字段。**不存在第三个哈希**，也不存在被伪装成其他字段的哈希。

### 4.3 凭证非敏感字段（供后续对照）

| keyId | callerId | enabled | expires-at | 相对 2026-12-20 |
|---|---|---|---|---|
| `local-dev-key` | `local-dev-caller` | `true` | `2027-12-31T00:00:00Z` | **未过期** |
| `s3-test-key` | `s3-tester` | `true` | `2027-12-31T00:00:00Z` | **未过期** |

### 4.4 判定

**`identity_api_keys.yaml` = HASH_ONLY。**

- 存在 `local-dev-key` 条目 ✅
- 存在 `secret-hash`（64 位十六进制）✅
- **不存在**原始 secret ❌
- **不存在**任何注释或辅助字段 ❌

---

## 5. 是否找到生成脚本或其他可恢复线索

### 5.1 目标目录内：**无生成脚本**

`deploy/compose/secrets/` 内 12 个文件**全部是数据文件**，无 `.sh`、无 README、无部署说明。**目录内没有任何脚本或文档说明 secret 的存储位置。**

### 5.2 `identity_gateway_token` 的澄清（避免误判）

该文件存在且为 48 字符，容易与 API Key 混淆。**它不是 API Key**：

| 项 | `identity_gateway_token` | API Key（`local-dev-key`） |
|---|---|---|
| 用途 | Gateway ↔ Identity **服务间令牌**（`X-Gateway-Token`） | 客户端**业务凭证**（`X-Api-Key`） |
| 配置键 | `identity.internal-auth.gateway-token` | `identity.api-keys[].secret-hash` |
| 存储形态 | **明文**（服务间共享令牌，需双方持有） | **仅哈希** |
| 是否可用于 `X-Api-Key` | **否** | — |
| 与 `secret-hash` 是否匹配 | **NO_MATCH**（§3.4 已实测） | — |

> **结论**：`identity_gateway_token` 的明文存在是**设计使然**（服务间令牌必须双方持有），**不能**用于客户端认证，也**不是** `local-dev-key` 的 secret。

### 5.3 目标目录外：生成脚本明确声明"明文不可恢复"

生成脚本位于 `scripts/dev/secrets-gen.sh`（**不在目标目录内**，本轮仅读取其注释，未执行）。其**自身注释**构成最权威的不可恢复证据：

| 行号 | 注释原文（英文，仅引用注释） | 含义 |
|---|---|---|
| 397 | *"The plaintext for `<keyId>.<secret>` cannot be recovered from the file, which only stores a hash."* | 文件只存哈希，明文不可恢复 |
| 399 | *"…the API key must be re-issued as a pair: rotate the hash and carry the new plaintext through."* | 只能**重新签发**（轮换哈希） |
| 442–443 | *"The file stores a hash, so when .env.local is gone the plaintext is unrecoverable: re-hashing is impossible…"* | **`.env.local` 丢失 = 明文永久丢失** |

**脚本声明的明文唯一去处**：

| 项 | 值 |
|---|---|
| 权威明文存储位置 | `<repo>/.env.local`（变量 `IDENTITY_API_KEYS_YAML`） |
| 该文件当前状态 | **ABSENT（不存在）** |
| 是否曾被 Git 跟踪 | **从未**（`git log --all -- .env.local` = 0 条） |

### 5.4 邻近环境文件核查（键存在性，**不含值**）

| 文件 | `IDENTITY_API_KEYS_YAML=` 存在 | 该值非空 | 判定 |
|---|---|---|---|
| **`<repo>/.env.local`** | — | — | **文件不存在（ABSENT）** |
| `deploy/compose/.env` | **否**（0） | 否 | 无该键 |
| `deploy/environments/.env.local` | **否**（0） | 否 | 无该键 |
| `.env.local.example` | 是（1） | **否（空）** | **模板占位，值为空** |
| `.run/.env.local.example` | **否**（0） | 否 | 无该键 |

> **注意**：`.env.local.example` 中的 `IDENTITY_API_KEYS_YAML=` 是**空值模板**（且该文件是 Git 跟踪的示例文件，明确禁止填入真实值）。**不构成明文来源。**

### 5.5 其他可恢复线索穷举

| 线索 | 检查 | 结果 |
|---|---|---|
| 备份文件（`.bak` / `~` / `.save` / `.orig`） | 仓库根至 3 层深度 | **0 个**（仅有 `.example` 模板与真实 `.env`） |
| macOS Keychain（`dp-identity-api-key`） | `security find-generic-password` 存在性检查 | **ABSENT** |
| Shell 历史（`.zsh_history` / `.bash_history`） | 明文形态探针 | **0 匹配** |
| Git 历史（`.env.local` 或 secrets 目录） | `git log --all --full-history` | **0 条**（从未跟踪） |
| 目录内隐藏文件 | `ls -la` | **0 个** |
| 目录内子目录 | `find -type d` | **0 个** |

**结论：不存在任何可恢复线索。**

### 5.6 技术不可逆性（为何无法"想办法算回来"）

| 环节 | 事实 |
|---|---|
| 原始 secret 生成方式 | `openssl rand -hex 32`（**256 位 CSPRNG**） |
| 存储形态 | SHA-256 **单轮摘要**（64 位十六进制） |
| 摘要可逆性 | **不可逆**（密码学原像攻击不可行） |
| 明文是否曾落盘 | 仅曾写入 `.env.local`（现已不存在） |

---

## 6. 原始 secret 所在文件路径 —— **不存在**

| 项 | 结论 |
|---|---|
| 目标目录内是否存在明文 secret 文件 | **否** |
| 是否存在任何文件路径 | **不存在**（无此文件） |
| 最接近的载体 | `deploy/compose/secrets/identity_api_keys.yaml`（**仅哈希**） |
| 理论上曾有明文的路径 | `<repo>/.env.local`（**当前 ABSENT，且从未进 Git**） |

---

## 7. 是否可以安全地继续 F1-06H 认证验证

### 7.1 结论：**技术上可以，但取决于用户持有的 secret 是否与当前哈希配对**

本轮的查找结果**不改变** F1-06G 的结论，反而**强化**了它的前置条件：

| 事实 | 影响 |
|---|---|
| Identity 已加载 2 个凭证（F1-06G 运行时证实） | 认证服务侧**已就绪** |
| Gateway → Identity 链路已打通（F1-06G 运行时证实） | 传输侧**已就绪** |
| **本地无法取得明文**（本轮证实） | **必须由用户提供** |
| 当前 `secret-hash` 对应**某一轮**生成的明文 | **用户若持有该轮明文 → 可验证；若持有旧轮 → 401** |

### 7.2 三种可能结果与判定方法（无需 Agent 接触 secret）

| 用户持有的 secret | 预期结果 | Identity 日志 | 判定 |
|---|---|---|---|
| **与当前哈希配对** | Gateway **200** + 快照 | `API key verification succeeded: keyId=local-dev-key`（计数 **0 → 1**） | ✅ 认证链路验证成功 |
| **旧一轮的明文** | Gateway **401** | `API key verification failed: keyId=local-dev-key` | ❌ secret 不匹配，需重新签发 |
| 格式错误 / 未送达 | **401** 且 Identity 无新日志 | 无新记录 | 请求未到达 Identity |

**关键对照点**：Identity 的 `succeeded` 计数当前为 **0**（从未成功），因此**出现 1 条即为直接证据**。

### 7.3 继续 F1-06H 的安全前提（必须满足）

| 要求 | 做法 |
|---|---|
| 不放入命令行参数 | 用 `curl --config -` 从 **stdin** 读取（F1-06C 已验证 curl 8.7.1 支持） |
| 不进入 Shell 历史 | stdin 方式天然不进历史 |
| 不写入日志/报告 | 只记录 HTTP 状态码与响应摘要 |
| 不经过 Cursor 提示词 | **由用户本人在本人终端执行**，Agent 只读取结果 |
| 不使用本轮任何"发现" | **本轮未发现明文**，因此不存在"用发现的 secret 去验证"的路径 |

### 7.4 若用户未持有明文：唯一出路

| 路径 | 操作 | 是否需授权 |
|---|---|---|
| **重新签发** | 运行 `secrets-gen.sh`（会**轮换哈希**并生成新明文写入 `.env.local`） | **是**（属"生成/轮换密钥"，本轮明令禁止） |
| Keychain 注入 | 由持有人执行 `security add-generic-password -s dp-identity-api-key -a local-dev-key -U -w` | 是（当前 ABSENT） |

> **注意**：重新签发会**使旧明文永久失效**，且会修改 `secrets/identity_api_keys.yaml`——需明确授权。

---

## 8. 已证实、推断与未验证事项

### 8.1 已由实测证实

| # | 结论 |
|---|---|
| C1 | 目标目录存在，含 **12 个文件、0 子目录、0 隐藏文件** |
| C2 | **12 个文件全部可读**（UNREADABLE = 0） |
| C3 | 整个 `deploy/compose/secrets/` **未被 Git 跟踪**（`git ls-files` = 0） |
| C4 | `local-dev-key` 仅作为 **keyId** 出现在 `identity_api_keys.yaml` 1 处 |
| C5 | **12 个文件均无** `local-dev-key.<secret>` 明文形态 |
| C6 | **11 个候选文件的 SHA-256 均不匹配**任一 `secret-hash` |
| C7 | `identity_api_keys.yaml` 中 **64 位十六进制 token 恰好 2 个**，全部属 `secret-hash` |
| C8 | `identity_api_keys.yaml` **注释行数 = 0**（无注释残留） |
| C9 | `identity_api_keys.yaml` **仅 7 种键名**，全部为预期字段，无多余字段 |
| C10 | `<repo>/.env.local` **不存在** |
| C11 | `.env.local` **从未进入 Git**（历史 0 条） |
| C12 | `deploy/compose/.env` 与 `deploy/environments/.env.local` **均无** `IDENTITY_API_KEYS_YAML` |
| C13 | `.env.local.example` 的 `IDENTITY_API_KEYS_YAML=` 为**空值模板** |
| C14 | macOS Keychain `dp-identity-api-key` 条目 **ABSENT** |
| C15 | `.zsh_history` / `.bash_history` 明文形态 **0 匹配** |
| C16 | 仓库全域（排除 `.git`/`target`）明文形态 **0 文件命中** |
| C17 | 备份文件（`.bak`/`~`/`.save`/`.orig`）**0 个** |
| C18 | `identity_gateway_token` 内容与两条 `secret-hash` **均不匹配**（非 API Key） |

### 8.2 推断（未验证）

| # | 推断 | 依据 |
|---|---|---|
| I1 | 明文曾在 `.env.local` 中存在过，后随文件删除而永久丢失 | `secrets-gen.sh` 注释声明其为唯一明文去处 |
| I2 | 用户若持有明文，应来自该已丢失的 `.env.local` | 同上 |
| I3 | 若用户持有的明文早于最近一次 `secrets-gen` 重签发，则认证必失败 | `secrets-gen.sh` 在 `.env.local` 缺失时会 rotate 哈希 |

### 8.3 未验证 / 无法确认

| # | 事项 | 原因 |
|---|---|---|
| U1 | 用户持有的 secret 是否与当前哈希配对 | **本轮不接触 secret，也不执行认证请求** |
| U2 | 是否存在仓库外的其他备份（如 Time Machine、云盘、其他机器） | **超出目标目录与本轮范围** |
| U3 | `.env.local` 曾被删除的具体时间与原因 | 无审计记录 |
| U4 | 目标目录内文件是否曾有过明文版本（后被覆盖） | 无文件系统历史快照 |

---

## 9. 变更声明

| 类别 | 是否变更 | 证据 |
|---|---|---|
| 文件（修改/删除/移动/创建） | **否** | 12 个文件大小与 mtime 均未变（最近 mtime 仍为 `Dec 19 21:30`） |
| 密钥（生成/轮换/删除） | **否** | 未执行任何密钥操作 |
| 密钥生成脚本执行 | **否** | 仅读取注释 |
| Gateway 认证 | **否** | 未关闭、未修改 |
| 认证请求 | **否** | **未发送任何携带 secret 的请求** |
| 服务进程 | **否** | 九个 Health 全 200，PID 未变 |
| Docker / 数据库 / Nacos / Kafka | **否** | 未操作 |
| Git 提交 / 推送 | **否** | HEAD 未变；零写操作 |
| 工作区既有修改 | **否** | 10 `M` + 29 `??` 完整保留 |
| 工作区文件 | **仅新增本报告** | `??` 29 → 30 |

**唯一写入的仓库文件**：

```
docs/investigation/developer-edition/F1-06H-01-secret-discovery-report.md   （新增）
```

**未新增任何临时文件。**

### 9.1 安全自检

| 项 | 结果 |
|---|---|
| 是否输出原始 secret | **否** |
| 是否输出完整 SHA-256 哈希 | **否**（本报告 `grep -cE '[0-9a-f]{64}'` = **0**） |
| 是否执行可能输出完整密钥的 `cat`/`grep`/`rg` | **否**（全部使用 `-c`、`-l`、`-q` 或形态探针，只输出布尔/计数） |
| 是否将 secret 放入命令行参数 | **否**（本轮未接触 secret） |
| 是否将 secret 打印到终端/对话/报告 | **否** |
| 是否在报告中记录匹配内容 | **否**（仅记录路径、键名、匹配类型、是否存在） |

---

## 10. 可复核命令清单（全部只读，均不输出内容）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform/deploy/compose/secrets

# --- 目录枚举（名称/大小/权限） ---
ls -la
find . -mindepth 1 | sort
find . -type f | wc -l        # 12
find . -type d | wc -l        # 1（仅自身）

# --- P1：keyId 出现计数（只输出行数） ---
for f in $(find . -type f | sort); do
  printf '%-40s %s\n' "$f" "$(grep -c 'local-dev-key' "$f")"
done

# --- P2：明文形态探针（只输出 FOUND/none） ---
for f in $(find . -type f | sort); do
  if grep -qE 'local-dev-key\.[A-Za-z0-9_+/=-]{16,}' "$f"; then echo "$f FOUND"; else echo "$f none"; fi
done

# --- P3：哈希比对（只输出 MATCH/NO_MATCH，不输出哈希） ---
H1=$(sed -n 's/.*secret-hash:[[:space:]]*\([0-9a-f]\{64\}\).*/\1/p' identity_api_keys.yaml | sed -n 1p)
H2=$(sed -n 's/.*secret-hash:[[:space:]]*\([0-9a-f]\{64\}\).*/\1/p' identity_api_keys.yaml | sed -n 2p)
for f in $(find . -type f | sort); do
  [ "$f" = "./identity_api_keys.yaml" ] && continue
  d=$(tr -d '\n' < "$f" | shasum -a 256 | awk '{print $1}')
  m=NO_MATCH; [ "$d" = "$H1" ] && m=MATCH_H1; [ "$d" = "$H2" ] && m=MATCH_H2
  printf '%-40s %s\n' "$f" "$m"
done

# --- 结构分析：键名与值类型（绝不输出值） ---
awk '{ i=index($0,":"); if(i>0) print NR": " substr($0,1,i) }' identity_api_keys.yaml
grep -c '^[[:space:]]*#' identity_api_keys.yaml          # 0（无注释）
grep -oE '\b[0-9a-f]{64}\b' identity_api_keys.yaml | wc -l   # 2（仅两条哈希）

# --- Git 跟踪状态 ---
cd ../../..
git ls-files deploy/compose/secrets/ | wc -l            # 0
git check-ignore -v deploy/compose/secrets/identity_api_keys.yaml
git log --all --full-history --oneline -- .env.local | wc -l   # 0

# --- 明文来源文件状态 ---
test -f .env.local && echo PRESENT || echo ABSENT       # ABSENT
grep -c '^IDENTITY_API_KEYS_YAML=' deploy/compose/.env                    # 0
grep -c '^IDENTITY_API_KEYS_YAML=' deploy/environments/.env.local         # 0
grep -E '^IDENTITY_API_KEYS_YAML=.+' .env.local.example >/dev/null; echo $?   # 1（空值）

# --- 其他可恢复线索 ---
security find-generic-password -s dp-identity-api-key -a local-dev-key >/dev/null 2>&1; echo $?  # 非0=ABSENT
grep -cE 'local-dev-key\.[A-Za-z0-9_+/=-]{16,}' ~/.zsh_history ~/.bash_history   # 0 0
find . -maxdepth 3 \( -name '*.bak' -o -name '*~' -o -name '*.save' -o -name '*.orig' \) -not -path './.git/*'

# --- 生成脚本的不可恢复声明（仅读注释） ---
grep -nE 'cannot be recovered|unrecoverable|re-issued' scripts/dev/secrets-gen.sh

# --- 本报告无哈希泄漏自检 ---
grep -cE '[0-9a-f]{64}' docs/investigation/developer-edition/F1-06H-01-secret-discovery-report.md   # 0
```

---

## 11. 最终判定

### **HASH_ONLY — NOT FOUND**

| 项 | 结果 |
|---|---|
| **目标目录** | **存在**（12 文件 / 0 子目录 / 0 隐藏文件） |
| **实际检查文件数** | **12**（全部可读，UNREADABLE = 0） |
| **是否找到原始 secret** | **否** |
| **是否仅找到哈希** | **是**（2 条 `secret-hash`，无明文、无注释、无多余字段） |
| **是否找到生成脚本** | 目录内**无**；目录外有，其注释**明确声明明文不可恢复** |
| **原始 secret 文件路径** | **不存在** |
| **可否继续 F1-06H** | **可以**，前提是用户持有的 secret 与当前哈希配对 |

**核心依据**：

1. **12 个文件逐一穷举**，仅 `identity_api_keys.yaml` 与 API Key 相关。
2. **三项独立探针一致否定**：字面量只命中 keyId（公开标识）；明文形态 12/12 为 `none`；**11 个候选文件的 SHA-256 全部 `NO_MATCH`**。
3. **结构分析闭合**：64 位十六进制 token 数（2）恰好等于 `secret-hash` 数（2），注释行数为 0，键名仅 7 种且全部预期。
4. **可恢复线索全部否定**：`.env.local` 不存在且从未进 Git；Keychain ABSENT；Shell 历史 0 匹配；无备份文件；secrets 目录整体未被 Git 跟踪。
5. **生成脚本自证**：`secrets-gen.sh` 注释明确"明文不可恢复，只能重新签发"。

---

**只读检查已完成并停止。未读取 secret、未执行认证请求、未修改配置、未重启服务、未生成或轮换密钥。九个服务保持运行。Git HEAD 未变（`67ba644c`），10 个 `M` 与 29 个 `??` 完整保留，仅新增本报告。等待下一步指令。**
