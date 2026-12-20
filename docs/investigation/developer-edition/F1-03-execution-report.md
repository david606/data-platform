# F1-03 执行报告：macOS 宿主机启动所需的两处 P0 配置修复

> **文档类型**：阶段执行记录（**派生材料**，非权威设计）。
> **状态**：两处配置修复已完成并通过静态与构建验证。**未启动任何服务，未启停任何容器，未写入数据库，未生成密钥，未提交。**
> **依据**：[macOS 宿主机手动启动可行性核验](macOS-manual-start-readiness.md)（P0-01、P0-02）。
> **关联权威文档**：`services/pipeline/src/main/resources/application.yml`（配置契约本体）、`deploy/compose/compose.infrastructure.yaml`（基础设施定义本体）。本报告不重新定义任何契约。

---

## 1. Git 状态

### 1.1 执行前（实测，非假设）

| 项 | 值 |
|---|---|
| 分支 | `feature/data-service-doris-reader` |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` |
| 上游同步 | ahead 0 / behind 0 |
| 暂存区 | 空 |
| 已修改未暂存（`M`） | **9** |
| 未跟踪（`??`） | **20** |
| stash | 0 |

> **与任务书基线的差异（需说明）**：任务书写“19 个未跟踪文件”。实测为 **20** 个，差异是我在上一轮核验任务中新增的 `docs/investigation/developer-edition/macOS-manual-start-readiness.md`。除该项外，9 个 `M` 与其余 19 个 `??` 与任务书完全一致，说明基线未被他人改动。

**执行前的 9 个 `M`**

```
 .gitignore
 .run/.env.local.example
 deploy/compose/.env.example
 deploy/compose/compose.infrastructure.yaml
 deploy/compose/create-local-secrets.sh
 deploy/environments/.env.local.example
 services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionRecordAcceptedService.java
 services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionSourceRouteValidator.java
 services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionSourceRoutes.java
```

**执行前的 20 个 `??`**

```
 .env.local.example
 docs/investigation/developer-edition/F0-developer-edition-gap-assessment.md
 docs/investigation/developer-edition/F1-02B1-R2-execution-report.md
 docs/investigation/developer-edition/F1-02B1-R3-targeted-fix-report.md
 docs/investigation/developer-edition/macOS-manual-start-readiness.md
 scripts/dev/compose.ps1
 scripts/dev/compose.sh
 scripts/dev/config-check.ps1
 scripts/dev/config-check.sh
 scripts/dev/env.ps1
 scripts/dev/env.sh
 scripts/dev/lib/compose-files.ps1
 scripts/dev/lib/dev-env.sh
 scripts/dev/secrets-gen.ps1
 scripts/dev/secrets-gen.sh
 scripts/dev/tests/dev-config.test.ps1
 scripts/dev/tests/dev-config.test.sh
 services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionSourceRouteContract.java
 services/task-control/src/test/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionSourceRouteCiContractTest.java
 services/task-control/src/test/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionSourceRouteContractTest.java
```

### 1.2 执行后（实测）

| 项 | 执行前 | 执行后 | 变化 |
|---|---|---|---|
| 分支 | `feature/data-service-doris-reader` | 同 | 无 |
| HEAD | `67ba644c` | `67ba644c` | **无** |
| 暂存区 | 空 | 空 | **无** |
| `M` 文件数 | 9 | **10** | **+1（预期：pipeline application.yml）** |
| `??` 文件数 | 20 | 20 | 无 |
| stash | 0 | 0 | 无 |

**执行后的 10 个 `M`（新增项加粗）**

```
 .gitignore
 .run/.env.local.example
 deploy/compose/.env.example
 deploy/compose/compose.infrastructure.yaml          ← 修改（P0-01），原本已是 M
 deploy/compose/create-local-secrets.sh
 deploy/environments/.env.local.example
 services/pipeline/src/main/resources/application.yml  ← 新增为 M（P0-02）
 services/task-control/.../IngestionRecordAcceptedService.java
 services/task-control/.../IngestionSourceRouteValidator.java
 services/task-control/.../IngestionSourceRoutes.java
```

**结论：`M` 从 9 → 10，唯一新增的是 P0-02 的 pipeline 配置文件；P0-01 修改的是原本就处于 `M` 状态的 Compose 文件，不改变文件计数。20 个未跟踪文件全部原样保留。无文件丢失、无文件被清理。**

> Git 写操作：**零**。未执行 `add` / `commit` / `push` / `reset` / `stash` / `checkout` / `clean`。

---

## 2. 修改文件及具体行数

| # | 文件 | 定位方式 | 改动 | 净增行数 |
|---|---|---|---|---|
| **P0-01** | `deploy/compose/compose.infrastructure.yaml` | 按 `^  nacos:` 定位服务块，读取其 `ports:` | 在 `ports` 列表内、`8848` 之后新增 1 条端口映射 + 4 行说明注释 | **+5 行**（1 条映射 + 4 行注释） |
| **P0-02** | `services/pipeline/src/main/resources/application.yml` | `ls services/pipeline/src/main/resources/` 实测存在，未猜测路径 | 在 `spring.datasource` 下、`username` 之后新增 `password` 属性 | **+1 行** |
| 合计 | 2 个文件 | — | — | **+6 行** |

### 2.1 精确行号

**P0-01** — `deploy/compose/compose.infrastructure.yaml`

| 行号 | 内容 | 说明 |
|---|---|---|
| 139 | `    ports:` | 原有 |
| 140 | `      - "127.0.0.1:8848:8848"` | **原有，未改动** |
| 141–144 | `      # Nacos 2.x/3.x 客户端（nacos-client）的命名与配置服务强制走 gRPC，` … | **新增注释（4 行）** |
| 145 | `      - "127.0.0.1:9848:9848"` | **新增映射** |
| 146 | `    env_file:` | 原有 |

**P0-02** — `services/pipeline/src/main/resources/application.yml`

| 行号 | 内容 | 说明 |
|---|---|---|
| 3 | `    url: ${PIPELINE_DB_URL:jdbc:mysql://...}` | 原有，未改动 |
| 4 | `    username: ${PIPELINE_DB_USERNAME:pipeline_app}` | 原有，未改动 |
| **5** | `    password: ${PIPELINE_DB_PASSWORD}` | **新增** |
| 6–7 | `    hikari:` / `      connection-timeout: 1000` | 原有，未改动 |

### 2.2 未改动项（逐项核对）

**P0-01 未改动**

- ✅ Nacos 镜像与版本：`nacos/nacos-server:v2.5.1` 未变
- ✅ `restart`、`environment`（`MODE`、`NACOS_AUTH_ENABLE`）未变
- ✅ `env_file`（`./secrets/nacos-server.env`）未变
- ✅ `volumes`（`data-platform-nacos-data:/home/nacos/data`）未变
- ✅ `healthcheck`（仍只探 `8848` readiness）未变
- ✅ `networks` 未变
- ✅ `volumes:` 段的 `data-platform-nacos-data` 未变
- ✅ **`8848` 映射未变**（全文件 `127.0.0.1:8848:8848` 出现次数 = 1）
- ✅ **未新增 `9849`**（全文件 `9849` 出现次数 = 0）

**P0-02 未改动**

- ✅ 未改用 `SPRING_DATASOURCE_PASSWORD`
- ✅ 未写入真实密码、未写默认明文值（占位符**无默认值**，缺失即失败）
- ✅ 数据库账号 `pipeline_app` 未变
- ✅ 数据库名 `pipeline_db` 未变
- ✅ 连接池参数 `hikari.connection-timeout: 1000` 未变
- ✅ Flyway 配置 `spring.flyway.enabled: true` 未变
- ✅ `server.port: ${SERVER_PORT:8085}` 未变
- ✅ Nacos / management / info 各段未变

---

## 3. 两项修复的实际 diff

### 3.1 P0-01：Nacos gRPC 9848 端口映射

```diff
     ports:
       - "127.0.0.1:8848:8848"
+      # Nacos 2.x/3.x 客户端（nacos-client）的命名与配置服务强制走 gRPC，
+      # 端口为 serverAddr + 1000。宿主进程通过 127.0.0.1:8848 连接时，
+      # 客户端会尝试 127.0.0.1:9848；该端口未发布时注册会抛
+      # NacosException: Client not connected，并被 failFast 升级为启动失败。
+      - "127.0.0.1:9848:9848"
     env_file:
       # Nacos 2.5.1 reads the JWT and node-identity keys from environment
```

> 说明：该文件在本轮之前已是 `M` 状态（含上一轮的 Nacos 服务迁入、MySQL healthcheck 修正等未提交改动）。上面的 diff 片段**只截取本轮涉及的 `ports` 区域**。完整的 `git diff` 会同时显示那些既有改动——那些**不是本轮产生的**，本轮未触碰。

**Compose 解析后的实际端口（`docker compose config` 输出，已实测）**

```
host_ip: 127.0.0.1   target: 8848   published: "8848"   protocol: tcp
host_ip: 127.0.0.1   target: 9848   published: "9848"   protocol: tcp
```

### 3.2 P0-02：Pipeline 数据库密码绑定

```diff
--- a/services/pipeline/src/main/resources/application.yml
+++ b/services/pipeline/src/main/resources/application.yml
@@ -1,10 +1,11 @@
 spring:
   datasource:
     url: ${PIPELINE_DB_URL:jdbc:mysql://127.0.0.1:3306/pipeline_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8}
     username: ${PIPELINE_DB_USERNAME:pipeline_app}
+    password: ${PIPELINE_DB_PASSWORD}
     hikari:
       connection-timeout: 1000
   flyway:
     enabled: true
   application:
     name: pipeline
```

> 该文件在本轮之前**不是** `M`（是干净的已提交状态），因此上面是完整 diff，不含任何历史改动。

**改动前后的语义对比**

| 项 | 改动前 | 改动后 |
|---|---|---|
| `spring.datasource.password` 键 | **不存在** | 存在，值为 `${PIPELINE_DB_PASSWORD}` |
| 注入 `PIPELINE_DB_PASSWORD` 后 | `spring.datasource.password = null` → 空密码连接 → `ERROR 1045` → Flyway 失败 → 启动失败 | `spring.datasource.password = <值>` → 正常认证 |
| 注入 `SPRING_DATASOURCE_PASSWORD` 后 | 能生效（但被 `config-check` 判为 legacy 并 fail） | 仍能生效（标准属性），但显式占位符优先级更高 |
| 两个都不注入 | `null`（静默，直到连库才报 1045） | `PlaceholderResolutionException: Could not resolve placeholder 'PIPELINE_DB_PASSWORD'`（**启动期立即失败，语义更明确**） |

---

## 4. 验证命令、退出码及结果

### 4.1 V1 — 检查两个文件的实际 diff

| 命令 | 退出码 | 结果 |
|---|---|---|
| `git diff --stat -- deploy/compose/compose.infrastructure.yaml services/pipeline/src/main/resources/application.yml` | 0 | `compose.infrastructure.yaml` 49 行变更（含既有未提交改动）、`application.yml` **+1** 行 |
| `git diff -- services/pipeline/src/main/resources/application.yml` | 0 | 仅 `+    password: ${PIPELINE_DB_PASSWORD}` 一行 |
| `grep -c '127.0.0.1:8848:8848'` | 0 | `1`（原有映射唯一，未重复） |
| `grep -c '9848:9848'` | 0 | `1`（新增唯一） |
| `grep -c '9849'` | 1（未匹配） | `0` → **未新增 9849**，符合“不增加不必要的其他端口” |

**判定：PASS**

### 4.2 V2 — Docker Compose config 语法验证

**方法**：使用临时文件 `/tmp/f1-03-compose-dummy.env` 提供**纯占位值**（`dummy-root`、`dummy-ing` 等），验证后已删除。未使用、未输出任何真实密钥。

| 命令 | 退出码 | 结果 |
|---|---|---|
| `docker compose -f deploy/compose/compose.infrastructure.yaml --env-file /tmp/f1-03-compose-dummy.env config --services` | **0** | `kafka` / `kafka-topic-init` / `mysql` / `nacos`（4 个基础设施服务，**无应用服务**，边界未被破坏） |
| `docker compose ... config`（提取 nacos 段） | **0** | `8848 → published 8848`、`9848 → published 9848`，均 `host_ip: 127.0.0.1`、`protocol: tcp` |

**判定：PASS**（YAML 语法有效，`9848` 映射被 Compose 正确解析，服务集合仍仅含基础设施）

### 4.3 V3 — Pipeline 配置中 `PIPELINE_DB_PASSWORD` 的 Spring 属性绑定

**方法**：用 Spring Boot 自身的 `YamlPropertySourceLoader` 加载**真实**的 `services/pipeline/src/main/resources/application.yml`，配合 `StandardEnvironment` + `SystemEnvironmentPropertySource` 解析。非手工推断。

```
yaml loaded sources = 1
spring.datasource.password                 = DUMMY_FROM_ENV      ← env PIPELINE_DB_PASSWORD 生效
spring.datasource.username                 = pipeline_app
spring.datasource.hikari.connection-timeout = 1000
spring.flyway.enabled                      = true
server.port                                = 8085
[std-only env] spring.datasource.password  = DUMMY_STD_ONLY      ← 标准属性仍可覆盖（未被破坏）
```

**缺失变量时的失败语义（实测）**

```
raw yaml value = ${PIPELINE_DB_PASSWORD}
ABSENT ENV -> PlaceholderResolutionException:
  Could not resolve placeholder 'PIPELINE_DB_PASSWORD' in value "${PIPELINE_DB_PASSWORD}"
```

**判定：PASS**
- `PIPELINE_DB_PASSWORD` → `spring.datasource.password` 绑定成立。
- 占位符**无默认值**，缺失时启动期立即失败，不会静默用空密码连库。
- `SPRING_DATASOURCE_PASSWORD` 未被“改用”，只是作为 Spring 标准属性仍然存在（这是框架行为，不是本轮引入）。

### 4.4 V4 — 与本次改动直接相关的配置测试

| 命令 | 退出码 | 结果 |
|---|---|---|
| `bash scripts/dev/config-check.sh` | 1（与改动前**完全一致**） | `failures=3 warnings=1`，三项均为**既有**问题：`.env.local` 缺失、变量无法检查、`secrets/mysql_root_password` 缺失。**未新增任何失败项** |
| `bash scripts/dev/tests/dev-config.test.sh` | **0** | `dev-config tests passed: 130 passed, 1 skipped`（与改动前基线一致：130/0/1） |

测试套件中与本轮相关的关键断言（全部 PASS）：

```
PASS: 默认入口不包含应用服务 data-service
PASS: 默认入口可正常解析（Nacos 未被当作应用服务拒绝，R3-03）
PASS: DP_COMPOSE_FILE 指向 compose.yaml 被拒绝（R3-03）
PASS: zsh source env.sh 成功导出 PIPELINE_DB_PASSWORD (len=48)
PASS: zsh 下 env.sh 报告全部必需变量就绪
```

> **`config-check.sh` 的 3 项 FAIL 是改动前就存在的**（上一轮核验已记录同样的 `failures=3 warnings=1`），与本轮两项修改无关。**统一密钥入口规则（`PIPELINE_DB_PASSWORD`）未被破坏，且因 P0-02 的修复而首次真正闭环。**

**判定：PASS**

### 4.5 V5 — Pipeline 模块编译

| 命令 | 退出码 | 结果 |
|---|---|---|
| `./mvnw -o -B -ntp -pl services/pipeline -am compile` | **0** | `BUILD SUCCESS`；`Pipeline Service ... SUCCESS`；`Copying 1 resource from src/main/resources to target/classes`（新配置已进入 `target/classes`） |

**判定：PASS**

### 4.6 V6 — 检查没有意外修改其他文件

| 检查 | 结果 |
|---|---|
| `git rev-parse HEAD` | `67ba644c1c37fa968dec22472f14dd37a7ba46bf`（**未变**） |
| `git status` 的 `M` 数量 | 9 → **10**（仅新增 `services/pipeline/src/main/resources/application.yml`） |
| `git status` 的 `??` 数量 | 20 → **20**（**零变化**） |
| `deploy/compose/secrets/` 全部 12 个文件 mtime | **全部未变**（最早 Dec 16 14:12，最新 Dec 19 21:30，与本轮无关） |
| `docker ps` 12 个容器 | **全部仍为 `Up 12 hours`**（无重启、无重建） |
| `docker compose ls` | 仍为同一 project `data-platform`，同样五个 config files |
| 临时文件 `/tmp/f1-03-compose-dummy.env` | 已删除 |

**判定：PASS** — 本轮只产生预期的两处配置修改。

---

## 5. 未执行事项及原因

| 项 | 状态 | 原因 |
|---|---|---|
| 九服务实际启动验证 | **NOT RUN** | 任务明确禁止进入服务启动阶段；且 8081–8089 仍被容器占用 |
| `docker compose up / down / restart` | **NOT RUN** | 任务明确禁止 |
| 停止 / 删除 / 重建任何容器 | **NOT RUN** | 任务明确禁止。12 个容器保持 `Up 12 hours` 原状 |
| **Nacos 9848 实际连通性验证** | **NOT RUN** | **需要重建 nacos 容器才能让新端口映射生效**（`docker compose` 的 ports 变更不作用于已运行容器）。这属于“启停/重建容器”，本轮禁止。因此“9848 映射配置正确”已由 `docker compose config` 静态验证，但“宿主机 9848 实际可连”**尚未验证** |
| 数据库连接 / 写入 | **NOT RUN** | 任务禁止。未执行任何 SQL |
| Kafka 操作 | **NOT RUN** | 任务禁止 |
| 生成 / 修改密钥 | **NOT RUN** | 任务禁止。`secrets-gen.sh` 未执行 |
| `git add / commit / push` | **NOT RUN** | 任务禁止 |
| Doris 相关验证 | **NOT RUN** | 与本次两处修复无关；Doris 默认关闭 |
| Windows / PowerShell 侧验证 | **NOT RUN** | 本机无 Windows；本轮改动为 YAML 配置，与 PowerShell 无关 |

### 5.1 关于 9848 生效的必要后续动作（不在本轮）

端口映射变更需要 nacos 容器**重建**（`up -d` 会因配置变化重建该容器），而非 `restart`。执行前需注意：

- `data-platform_nacos-data` 卷会被复用（卷名未变），Nacos 持久数据不丢。
- 服务注册是**临时实例**，容器重建后九个应用容器会自动重新注册，无需人工干预。
- 重建会短暂中断 Nacos（standalone 启动约 1 分钟，healthcheck `start_period: 60s`），期间九个应用容器的注册会重试。

---

## 6. 是否存在新增风险

### 6.1 低风险（可接受）

| # | 风险 | 评估 | 缓解 |
|---|---|---|---|
| R1 | `9848` 绑定在 `127.0.0.1`，仅回环可达 | **无新增暴露面**。与既有 `8848`、`3306`、`19092`、`8081–8089` 策略一致，均只发布到回环 | 无需处理 |
| R2 | 新增端口映射使 nacos 容器需要重建才能生效 | 属预期行为，非缺陷。重建会短暂中断注册中心 | 已在 §5.1 记录前置注意事项 |
| R3 | pipeline 的 `password` 占位符**无默认值** | **这是有意的安全设计**，与其余五个 DB 服务写法一致（`platform-management`、`ingestion`、`task-control`、`worker-runtime`、`data-service` 全部如此）。缺失时启动期立即失败，优于静默用空密码 | 无需处理；`config-check.sh` 已把该变量列为必需项 |
| R4 | pipeline 在**未注入** `PIPELINE_DB_PASSWORD` 时，行为从“连库时才报 1045”变为“启动期直接报占位符无法解析” | **语义更明确、更早失败**，是改进而非退化。但若有外部脚本依赖“能启动但连不上库”的旧行为，会观察到差异 | 仓库内已 grep 确认无此类依赖（CI 与 Compose 均通过 `PIPELINE_DB_PASSWORD` 或 configtree 提供该值） |
| R5 | `SPRING_DATASOURCE_PASSWORD` 仍能覆盖 `spring.datasource.password` | 属 Spring 标准属性优先级，**非本轮引入**。`config-check.sh` 已显式拒绝 `.env.local` 中出现该变量，治理手段已存在 | 无需处理 |

### 6.2 需关注（非本轮引入，但会影响后续启动阶段）

| # | 事项 | 说明 |
|---|---|---|
| A1 | `8081–8089` 仍被 9 个应用容器占用 | 上一轮已记录。启动宿主机进程前必须停这 9 个容器（保留 mysql/kafka/nacos）。属容器操作，本轮未执行 |
| A2 | Nacos 中仍有 9 个 `172.18.0.x` 容器实例 | 宿主机服务注册后会同名并存，gateway 的 `lb://` 会轮询到不可达的容器 IP。建议用独立 `NACOS_NAMESPACE` 隔离，或停掉应用容器 |
| A3 | `/var/lib/data-platform/**` 在 macOS 不可写 | 上一轮已记录。需 `WORKER_OUTPUT_ROOT` 与 `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` 覆盖，无需改代码 |
| A4 | `identity.api-keys` 无可用明文凭证 | 上一轮已记录。需 `SPRING_CONFIG_ADDITIONAL_LOCATION` 指向 `secrets/identity_api_keys.yaml`；`IDENTITY_API_KEYS_YAML` 环境变量无效 |
| A5 | `.env.local` 仍不存在，`config-check.sh` 仍有 3 项 FAIL | 上一轮已记录。属本机配置准备，非仓库缺陷 |

### 6.3 结论

**本轮修改未引入新的功能性风险。** 两项改动都是“使配置自洽”：
- P0-01 补齐了 Nacos 服务端已经在监听、但未发布到宿主机的端口，**不新增任何暴露面**（仍限回环）。
- P0-02 补齐了 pipeline 唯一缺失的密码键，使其与其余五个 DB 服务的写法一致，并使仓库自带的密钥入口规则（`PIPELINE_DB_PASSWORD`）首次真正生效。

**唯一的行为变化**是 pipeline 在缺少该变量时从“延迟失败”变为“启动期立即失败”，这是更安全的方向（R4）。

---

## 7. 停止确认

- ✅ 只修改了 2 个文件，净增 6 行（1 条端口映射 + 4 行注释 + 1 条配置属性）
- ✅ 未修改任何 Java 代码（`git status` 中 `services/task-control/**` 的 3 个 `M` 与本轮无关，为上一轮遗留）
- ✅ 未修改 Worker Runtime / Data Service 的任何类或配置
- ✅ 未修改其他服务配置、未改 Maven、未改 CI、未改脚本
- ✅ 未修改数据库或 Kafka
- ✅ 未执行 `docker compose up/down/restart`，未启停任何容器（12 个容器仍 `Up 12 hours`）
- ✅ 未生成或修改密钥（`secrets/` 全部 mtime 未变）
- ✅ 未 `add` / `commit` / `push`
- ✅ 未清理或覆盖已有工作区修改（9 个 `M` + 20 个 `??` 完整保留）
- ✅ 本轮唯一新增文件：本报告 `docs/investigation/developer-edition/F1-03-execution-report.md`

**不自动进入服务启动阶段。等待下一步指令。**
