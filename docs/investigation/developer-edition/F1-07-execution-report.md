# F1-07 执行报告：Developer Edition 全链路运行状态与剩余交付缺口核验

> **文档类型**：阶段执行记录（**派生材料**，非权威设计）。
> **状态**：**只读调查**。未修改任何代码、配置、文档、数据库；未启动/停止/重启任何服务或容器；未执行 Maven 构建/测试/依赖下载；未生成密钥；未读取或输出任何凭证明文；未执行 `docker compose up/down/restart`；未清理孤儿容器或 Maven 缓存；未提交、未推送。
> **执行时间**：2026-12-20 21:40–22:10 (UTC+8)
> **关联权威文档**：各服务 `services/*/src/main/resources/application*.yml`、`deploy/compose/compose.infrastructure.yaml`、`scripts/dev/lib/dev-env.sh`。本报告不重新定义任何契约。
> **前序记录**：[F1-06I](F1-06I-execution-report.md)、[F1-06B](F1-06B-execution-report.md)、[F1-04](F1-04-host-start-plan.md)、[F0](F0-developer-edition-gap-assessment.md)
> **维护责任**：本记录为一次性核验证据，不再更新；后续轮次应新建记录并链接本文。

---

## 0. 结论摘要（先读这一节）

| 核验项 | 结论 |
|---|---|
| 分支 | `feature/data-service-doris-reader` ✅ 符合要求 |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` ✅ 未变化 |
| 九个服务 | **9 / 9 RUNNING_HEALTHY** |
| 基础设施 | MySQL / Kafka / Nacos **全部健康**；**Doris 无本地容器，但外部 `192.168.0.198:9030` 可达** |
| 统一启动入口 | ❌ **仓库内不存在**（实际启动脚本在 `/tmp`，重启即丢失） |
| 统一停止入口 | ❌ **不存在** |
| 九服务健康检查入口 | ❌ **不存在** |
| 启动顺序编排 | ❌ **不存在**（`ALL-services` 为并行 Compound，非编排器） |
| 仓库自带配置校验 | ❌ **失败**（`config-check.sh` 退出码 1，4 FAIL / 1 WARN） |
| 九条链路 | **2 条已验证、2 条实现未验证、1 条部分实现、4 条未实现** |
| **是否可交付业务开发** | **否 — 存在 P1 级交付阻塞** |

**一句话结论**：九个服务和三项基础设施**当前确实在运行且健康**，认证链路**已真实打通**；但**仓库本身不具备可复现的启动能力**（启动器在 `/tmp`、`config-check.sh` 自身失败），且**Pipeline 与 Scheduler 仍是空骨架**、**Task Control 来源路由为空导致 Ingestion 链路断头**。**当前状态是"某台机器上恰好跑起来了"，而非"程序员拿仓库能跑起来"。**

---

## 1. Git 基线

### 1.1 执行前（实测）

| 项 | 值 |
|---|---|
| 分支 | `feature/data-service-doris-reader` ✅ |
| HEAD（完整 SHA） | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` |
| 上游同步 | ahead 0 / behind 0 |
| 暂存区 | 空 |
| 已修改（`M`） | **10** |
| 未跟踪（`??`，`-uall` 展开） | **31** |
| stash | 0 |

**命令**：

```bash
git rev-parse --abbrev-ref HEAD    # feature/data-service-doris-reader
git rev-parse HEAD                 # 67ba644c1c37fa968dec22472f14dd37a7ba46bf
git status --porcelain -uall | rg -c '^ M'   # 10
git status --porcelain -uall | rg -c '^\?\?' # 31
git stash list | wc -l                        # 0
git rev-list --left-right --count origin/feature/data-service-doris-reader...HEAD  # 0 0
```

### 1.2 十个已修改文件（全部保留，未触碰）

```
 .gitignore
 .run/.env.local.example
 deploy/compose/.env.example
 deploy/compose/compose.infrastructure.yaml
 deploy/compose/create-local-secrets.sh
 deploy/environments/.env.local.example
 services/pipeline/src/main/resources/application.yml
 services/task-control/.../ingestion/IngestionRecordAcceptedService.java
 services/task-control/.../ingestion/IngestionSourceRouteValidator.java
 services/task-control/.../ingestion/IngestionSourceRoutes.java
```

### 1.3 F1-06I 报告是否存在

**存在**：`docs/investigation/developer-edition/F1-06I-execution-report.md`（20052 B，2026-12-20 21:38）。同目录共 15 份阶段记录（F0、F1-02B1-R2/R3、F1-03、F1-04、F1-05、F1-06、F1-06A/B/C/E/G/H-01/I、macOS-manual-start-readiness）。

### 1.4 基线文档缺口（如实记录）

任务书引用的《数据平台纯净开发版——核心目标与不可偏离要求》**在仓库中不存在**。全仓检索 `纯净开发版`、`不可偏离`、`核心目标` 均无该文档。**本轮未虚构基线内容**，改用任务书正文中列明的判定口径执行。此点与 F1-02B1-R2 报告 §0 的记录一致，**需要用户确认该文档位置**。

---

## 2. 九个应用服务运行状态

### 2.1 逐服务核验

| 端口 | 服务 | PID | 监听 | `/actuator/health` | readiness | Nacos 注册 | healthy | 进程类型 |
|---|---|---|---|---|---|---|---|---|
| 8081 | gateway | 41831 | `*:8081` | `200 {"status":"UP"}` | UP | `gateway` | true | 宿主机 Java |
| 8082 | identity | 62521 | `*:8082` | `200 {"status":"UP"}` | UP | `identity` | true | 宿主机 Java |
| 8083 | platform-management | 39697 | `*:8083` | `200 {"status":"UP"}` | UP | `platform-management` | true | 宿主机 Java |
| 8084 | ingestion | 40014 | `*:8084` | `200 {"status":"UP"}` | UP | `ingestion` | true | 宿主机 Java |
| 8085 | pipeline | 39209 | `*:8085` | `200 {"status":"UP"}` | UP | `pipeline` | true | 宿主机 Java |
| 8086 | scheduler | 38924 | `*:8086` | `200 {"status":"UP"}` | UP | `scheduler` | true | 宿主机 Java |
| 8087 | task-control | 40319 | `*:8087` | `200 {"status":"UP"}` | UP | `task-control` | true | 宿主机 Java |
| 8088 | worker-runtime | 40648 | `*:8088` | `200 {"status":"UP"}` | UP | `worker-runtime` | true | 宿主机 Java |
| 8089 | data-service | 41014 | `*:8089` | `200 {"status":"UP"}` | UP | `data-service` | true | 宿主机 Java |

**九个服务全部判定：`RUNNING_HEALTHY`**（0 个 DEGRADED / STOPPED / UNKNOWN）。

### 2.2 判定依据（不只依赖 PID）

本轮的 `RUNNING_HEALTHY` 建立在**四层独立证据**上，而非"PID 存在即正常"：

1. **TCP 监听**：`lsof -nP -iTCP:<port> -sTCP:LISTEN` 九个端口各有独立 `java` 进程占用。
2. **HTTP 健康**：`curl /actuator/health` 九个均返回 `http=200`、`{"groups":["liveness","readiness"],"status":"UP"}`；`/actuator/health/readiness` 九个均 `{"status":"UP"}`。
3. **注册中心一致性**：`/nacos/v1/ns/instance/list` 九个服务各返回**恰好 1 个实例**，`healthy=true`、`enabled=true`、`ephemeral=true`，IP 均为 `192.168.0.190`（宿主机地址，非 Docker 网段 `172.18.x`）。
4. **进程身份**：九个进程均为 `java -XX:TieredStopAtLevel=1 -cp <...>/services/<svc>/target/classes:... com.mtx.dataplatform.<svc>.Application` —— 即 `spring-boot:run` 的宿主机进程，**不是容器**。

### 2.3 启动方式与 Profile

九个服务日志均含 `The following 1 profile is active: "local"`，启动耗时 1.254–2.571 秒，无 `ERROR` 级日志。

### 2.4 启动异常与告警（如实记录）

`ERROR` 计数为 **0**（九个日志全部）。三条 `WARN`：

| 服务 | WARN 内容 | 影响 |
|---|---|---|
| gateway | Spring Cloud LoadBalancer 使用默认缓存，建议生产用 Caffeine | 仅开发提示，无功能影响 |
| ingestion | `MissingRequestHeaderException: Required request header 'X-Source-Id'` | 历史请求缺少来源头，符合预期拒绝 |
| **task-control** | **`task-control.ingestion.routes 未配置任何来源路由：本服务不会把 Ingestion 事件转为任务`** | **⚠️ 功能性断链，见 §5** |

---

## 3. 基础设施状态

### 3.1 容器状态（`docker ps -a`，只读）

| 容器 | 状态 | 端口映射 |
|---|---|---|
| `data-platform-mysql-1` | **Up 14 hours (healthy)** | `127.0.0.1:3306->3306` |
| `data-platform-kafka-1` | **Up 14 hours (healthy)** | `127.0.0.1:19092->19092` |
| `data-platform-nacos-1` | **Up About an hour (healthy)** | `127.0.0.1:8848->8848`, `127.0.0.1:9848->9848` |
| **Doris** | **无容器** | — |
| 九个应用容器 | 全部 `Exited (137)` 约 1 小时前 | — （符合 F1-05B 的宿主机切换设计） |

### 3.2 连通性实测

| 目标 | 结果 |
|---|---|
| MySQL `127.0.0.1:3306` | ✅ REACHABLE |
| Kafka `127.0.0.1:19092` | ✅ REACHABLE |
| Nacos `127.0.0.1:8848` | ✅ REACHABLE |
| Nacos gRPC `127.0.0.1:9848` | ✅ REACHABLE（Nacos 2.x 客户端强制端口） |
| **Doris `192.168.0.198:9030`** | ✅ **REACHABLE**（外部 Alienware 主机，7.1 ms） |
| Doris 本地 `9030/8030/8040/9010` | ❌ 无监听（本地未起 Doris 容器，符合设计） |

> **重要**：Doris 本地无容器**不是故障**。三个 Doris 相关服务（platform-management / worker-runtime / data-service）的 `local` Profile 默认指向外部主机 `192.168.0.198:9030`，且 `DORIS_ENABLED` 默认 `false`。本轮实测该主机**可达**。

### 3.3 数据面实测（只读）

**MySQL 业务库**（`show databases`）：`data_service_db`、`ingestion_db`、`pipeline_db`、`platform_management_db`、`task_control_db`、`worker_runtime_db` 六个业务库**全部存在**，另有对应 `*_test_db` 与 `worker_runtime_claim_aware_it_db`。

**Kafka Topic**（`--list`）：`dp.task.execution-requested.v1`、`dp.task.execution-succeeded.v1`、`dp.task.execution-failed.v1`、`dp.task.execution-dead-letter.v1`、`dp.ingestion.record-accepted.v1`、`dp.ingestion.record-accepted-dead-letter.v1`、`dp.ingestion.business-event.v1` 及 `.it.v1` 隔离 Topic **全部存在**。另有三个历史遗留 Topic：`platform.ingestion.accepted.v1`、`platform.task.execute.v1`、`platform.worker.result.v1`。

### 3.4 配置地址一致性核验

| 服务 | 配置的连接地址 | 实际地址 | 一致性 |
|---|---|---|---|
| 六个 DB 服务 | `jdbc:mysql://127.0.0.1:3306/*` | `127.0.0.1:3306` | ✅ 一致 |
| task-control / worker-runtime / ingestion | `${KAFKA_BOOTSTRAP_SERVERS:127.0.0.1:19092}` | `127.0.0.1:19092` | ✅ 一致（运行时 env 已设为该值） |
| 九个服务 | `${NACOS_SERVER_ADDR:127.0.0.1:8848}` | `127.0.0.1:8848` | ✅ 一致（运行时 env 已设为该值） |
| platform-management / worker-runtime | `${DORIS_JDBC_URL:jdbc:mysql://192.168.0.198:9030/data_platform_poc}` | `192.168.0.198:9030` 可达 | ✅ 地址可达，但 `DORIS_ENABLED=false` 未启用 |
| **data-service** | **`application.yml` 与 `application-local.yml` 均无 `platform.doris` 配置块** | — | **⚠️ 缺口，见 P2-03** |

### 3.5 是否满足开发版启动要求

| 基础设施 | 是否满足 |
|---|---|
| MySQL | ✅ 满足（健康 + 六库齐全 + Flyway 已跑通） |
| Kafka | ✅ 满足（健康 + 10 个正式 Topic 齐全 + 消费组 lag=0） |
| Nacos | ✅ 满足（健康 + 8848/9848 双端口 + 九服务已注册） |
| Doris | ⚠️ **外部可达但未启用**（见 P1-08） |

---

## 4. 本地工程运行能力

### 4.1 十项逐条核验

| # | 检查项 | 结论 | 证据 |
|---|---|---|---|
| 1 | 统一本地启动入口 | ❌ **不存在** | 仓库内无 `start.sh` / `launch*.sh` / `Makefile`；`rg 'spring-boot:run' --glob '!docs/**'` 仅命中 `scripts/dev/env.sh` 的注释示例。实际启动器是 **`/tmp/f106b-launch.sh`（仓库外，重启即丢失）** |
| 2 | 可明确启动九个服务 | ⚠️ **仅 IDEA 内可** | `.run/1-identity.run.xml` … `9-gateway.run.xml` + `ALL-services.run.xml`；无 CLI 入口 |
| 3 | 统一停止入口 | ❌ **不存在** | 全仓无 `stop*.sh`；无 `kill` / `pkill` 封装 |
| 4 | 健康检查入口 | ❌ **不存在** | 无任何脚本遍历 8081–8089 探测 `/actuator/health`；`scripts/dev/config-check.sh` 只校验配置文件，**不探测运行时** |
| 5 | 启动顺序与依赖检查 | ❌ **不存在** | `.run/ALL-services.run.xml` 是 `CompoundRunConfigurationType`，`.run/README.md` 明确写"**不是依赖编排器**：IDEA 不保证成员启动顺序，也不等待前一个服务就绪" |
| 6 | 端口冲突检查 | ⚠️ **仅基础设施** | `scripts/dev/compose.sh` 对 Compose 服务集做 allow-list 校验；**对 8081–8089 无任何占用检测** |
| 7 | 识别服务启动失败 | ❌ **不存在** | 无退出码聚合、无日志扫描、无失败重试；`/tmp/f106b-launch.sh` 仅 `tee` 日志后 `exec bash -l` 保留窗口 |
| 8 | 不必要的手工操作 | ❌ **大量存在** | 七个密码/Token 需手工注入；依赖登录 shell 环境继承；需 `osascript` 手工开 Terminal 窗口；`PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` 等四个白名单外变量需在启动器内手工 `export` |
| 9 | 依赖 Terminal.app 特有行为 | ⚠️ **是** | F1-06I §4.2 记录重启经 `osascript` 在 Terminal.app 新窗口执行 launcher；launcher 末尾 `exec bash -l` 依赖交互式登录 shell |
| 10 | macOS 专属限制 | ⚠️ **存在** | ① `/var/lib/data-platform/*` 在 macOS **不可写**，必须靠 relaxed binding 覆盖为 `$HOME/.data-platform/*`；② JDK 需 Temurin 21；③ 脚本用 `stat -f` / `chmod` 语义。**Windows 侧已有 `.ps1` 平行实现**（compose.ps1 / config-check.ps1 / env.ps1 / secrets-gen.ps1 / dev-config.test.ps1），**但本轮未验收**，按任务约束不计入阻塞 |

### 4.2 现有脚本能力边界（`scripts/dev/`）

| 脚本 | 覆盖范围 | **不覆盖** |
|---|---|---|
| `env.sh` | 加载 `.env.local`，按 allow-list 导出变量 | 不启动服务 |
| `config-check.sh` | 静态校验 `.env.local` + secrets（6 类检查） | **不探测运行时**、不校验九服务 |
| `compose.sh` | 仅基础设施 Compose（含 allow-list 强制） | **禁止启动九服务**（设计如此） |
| `secrets-gen.sh` | 生成密钥与 secret 文件 | 不启动服务 |
| `tests/dev-config.test.sh` | 配置脚本单测 | 不覆盖运行时 |

**结论**：现有工具链**只覆盖"基础设施 + 配置生成"**，**完全不覆盖"九个应用服务的启停与健康"**。这是当前最大的工程能力缺口。

### 4.3 仓库自带配置校验实际失败（关键证据）

```bash
$ ./scripts/dev/config-check.sh ; echo "TRUE_EXIT=$?"
 1. Local config entry
  [FAIL] .env.local is missing (cp .env.local.example .env.local)
 2. Git ignore coverage
  [ OK ] .env.local is git-ignored
  [ OK ] deploy/compose/secrets/ is git-ignored
  [ OK ] .env.local.example is trackable
 3. Required variables in .env.local
  [FAIL] Cannot check variables: .env.local missing
 4. Secret files
  [FAIL] secrets/mysql_root_password is missing or empty
  [ OK ] secrets/ingestion_db_password is present and non-empty
  ...（其余 8 项 OK）
 6. Permissions
  [WARN] secrets directory mode is 755, expected 700
Summary
  [FAIL] Configuration check failed (failures=3 warnings=1)
TRUE_EXIT=1
```

**三重矛盾**（这三点同时成立，构成交付阻塞）：

1. **仓库文档规定的入口是 `.env.local`**（`scripts/dev/lib/dev-env.sh:72` `DP_ENV_FILE="$DP_REPO_ROOT/.env.local"`；`compose.sh:46` 硬性要求该文件存在）——但**该文件不存在**。
2. **实际生效的是 `deploy/compose/.env`**（1672 B，权限 600，21:35 更新）——这是被 `.env.local` 方案取代的**旧路径**，但仍被当前运行环境使用。
3. **`secrets/mysql_root_password` 缺失**，而 `config-check.sh` 与 `secrets-gen.sh` 都要求它存在；MySQL 当前实际是从 `deploy/compose/.env` 的 `MYSQL_ROOT_PASSWORD` 取值。

即：**当前跑起来的九服务，走的是仓库脚本既不承认、也无法复现的配置路径。**

---

## 5. 完整链路状态矩阵

> **判定口径**：必须同时满足「代码存在 + 配置存在 + 服务运行 + 实际请求验证成功」才可判 `IMPLEMENTED_AND_VERIFIED`。**配置存在不得替代链路通过**。本轮按约束 10 **未重复执行 F1-06 的认证验证**，该项引用 F1-06I 既有证据并标注来源。

| # | 链路 | 代码 | 配置 | 运行 | 实际验证 | **判定** |
|---|---|---|---|---|---|---|
| 1 | Gateway → Identity 认证 | ✅ | ✅ | ✅ | ✅ **F1-06I 已验**（Identity `succeeded 0→2`，`keyId=local-dev-key`） | **IMPLEMENTED_AND_VERIFIED**（引用 F1-06I，本轮未重跑） |
| 2 | Gateway → Platform Management | ✅ | ✅ | ✅ | ✅ **F1-06I 已验**（`published-version` 200，与直连 PM 逐字节一致；对照 404 `DATASET_NOT_PUBLISHED`） | **IMPLEMENTED_AND_VERIFIED**（仅 `published-version` 一条路由） |
| 3 | Ingestion → Kafka | ✅ `IngestionOutboxPublisher` | ✅ `dp.ingestion.record-accepted.v1` 存在 | ✅ | ⚠️ **本轮未发消息**；间接证据：`task-control.ingestion-record-accepted` 消费组 offset **20/16/15，lag=0**，证明历史确有真实消息流过 | **IMPLEMENTED_BUT_NOT_VERIFIED** |
| 4 | **Pipeline → Kafka** | ❌ **零 Kafka 代码** | ❌ 无 `spring-kafka` 依赖 | ✅（进程在跑，但无 Kafka 行为） | ❌ | **NOT_IMPLEMENTED** |
| 5 | **Pipeline → Doris** | ❌ **零 Doris 代码** | ❌ | — | ❌ | **NOT_IMPLEMENTED** |
| 6 | **Scheduler → Task Control** | ❌ **仅 `Application.java`** | ❌ 无 HTTP 客户端、无 `base-url` | ✅（空壳在跑） | ❌ | **NOT_IMPLEMENTED** |
| 7 | Task Control → Worker Runtime | ✅ `ExecutionRequestOutboxPublisher` | ✅ `dp.task.execution-requested.v1` | ✅ | ✅ 消费组 `worker-runtime.task-execution-requested` offset **193/205/185，lag=0**；Worker 已注册 Executor `[PIPELINE_EXECUTION, PAYMENT_OBSERVATION]`；F1-06B 已验 | **IMPLEMENTED_AND_VERIFIED** |
| 8 | **Worker Runtime → Data Service** | ❌ **零引用** | ❌ | — | ❌ | **NOT_IMPLEMENTED** |
| 9 | Data Service → Doris | ✅ `DorisPhysicalReader` / `DorisOdsOrderPhysicalReader` / `DorisOdsPaymentPhysicalReader` | ⚠️ **data-service 无 `platform.doris` 配置块**；`storage-profiles` 仅声明 `LOCAL_FILE` | ⚠️ `DORIS_ENABLED` 未设 → Reader **未装配** | ❌ | **PARTIALLY_IMPLEMENTED** |

### 5.1 关键链路缺口详解

**(A) Pipeline 是纯骨架 —— 第 4、5 条链路不可能通过**

```
services/pipeline/src/main/java/ 共 5 个文件：
  Application.java
  definition/PipelineDefinitionRepository.java
  definition/PipelineDefinitionController.java
  definition/PipelineDefinitionService.java
  definition/PipelineApiExceptionHandler.java
```

`rg -l 'kafka|Kafka|doris|Doris' services/pipeline/src/main/java/` → **0 命中**。
`pom.xml` 依赖仅：nacos-discovery、platform-contracts、platform-common-core、observability-starter、webmvc、jackson2、jdbc、mysql、flyway、actuator。**无 `spring-kafka`、无 Doris 驱动**。

即 Pipeline 目前**只是一个 Pipeline 定义注册表的 CRUD 服务**，不消费 Kafka、不写 Doris。

**(B) Scheduler 是空壳 —— 第 6 条链路不可能通过**

```java
// services/scheduler/src/main/java/.../Application.java 全文（去注释后）
@SpringBootApplication
public class Application {
    public static void main(String[] args) { SpringApplication.run(Application.class, args); }
}
```

`pom.xml` 无 `spring-kafka`、无 HTTP 客户端、无 `base-url` 配置；`src/main/resources` 仅 `application.yml`；**无 Flyway 迁移目录**。
`rg 'task-control|TaskControl|8087' services/scheduler/src/main/java/` → **0 命中**。

**(C) Task Control 来源路由为空 —— 第 3 条链路"断头"**

`services/task-control/src/main/resources/application.yml:85` → **`routes: {}`**

启动日志已明确告警：
```
WARN ... IngestionSourceRouteValidator : task-control.ingestion.routes 未配置任何来源路由：
本服务不会把 Ingestion 事件转为任务。如需接收外部事件，请在配置中登记 sourceId → pipeline/taskType。
```

**这意味着**：Ingestion 事件**能被消费**（offset 已推进到 20/16/15），但**不会被转成任务**。Ingestion → Kafka → Task Control 的链路**在 Task Control 内部终止**，无法继续流向 Worker。

> 注：工作区中已有未提交的 `IngestionSourceRouteContract.java` 及两个测试，`IngestionSourceRouteValidator` 也有改动（新增占位路由剔除逻辑），**说明修复正在进行中但尚未合入**。本轮按约束**未评估其正确性**，也**未运行测试**。

**(D) Worker Runtime → Data Service 完全不存在**

`rg 'data-service|DataService|8089' services/worker-runtime/src/main/` → **0 命中**。
Worker 只通过 `worker-runtime.input.ingestion.base-url`（→8084）向 Ingestion 反查原始载荷，**不调用 Data Service**。

**架构说明**：按 ADR-0005 / 架构文档，Worker 输出经「Manifest → PM 注册 → 发布指针 → Data Service 读取」的**间接**路径，而非直接调用。因此该"缺失"**可能是设计意图**。但需注意：本轮实测 **PM 的 `manifest-registration.enabled` 未设（默认 `false`）**，`LocalFilePhysicalOutputVerifier` **未装配**，该间接路径**同样未打通**。此项标记为 `NOT_IMPLEMENTED` 并列入 P1-09。

### 5.2 路径不一致（第 9 条链路的隐藏断点）

三个服务的输出/读取根目录**互不相同**：

| 服务 | 变量 | 实际值 |
|---|---|---|
| Worker Runtime（写） | `WORKER_OUTPUT_ROOT` | `/Users/waynegao/.data-platform/worker-output` |
| Data Service（读） | `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` | `/Users/waynegao/.data-platform/data-service` |
| Platform Management（读 Manifest） | `PLATFORM_MANIFEST_ROOT` | `/Users/waynegao/.data-platform/manifests` |

三个目录**当前均为空**（`ls` 无文件）。`.run/README.md` 明确写"三者是**相互独立**的目录……只有真实联调时才需要它们指向同一位置"。**即：默认配置下，Worker 写的文件 Data Service 读不到。** 这是**有意的隔离设计**，但**意味着开箱不具备端到端能力**，属 P2。

---

## 6. Developer Edition 交付差距

### 6.1 八项逐条核验

| # | 检查项 | 结论 | 说明 |
|---|---|---|---|
| 1 | 正式代码与正式配置是否齐全 | ⚠️ **部分** | 九个服务可编译运行；但 **Pipeline / Scheduler 为骨架**，Task Control 来源路由为空，data-service 缺 Doris 配置块 |
| 2 | mock / POC / 临时实现是否混入正式路径 | ✅ **未混入（默认全部关闭）** | `MockWorkerExecutor` → `@ConditionalOnProperty(worker-runtime.executor.mock.enabled, matchIfMissing=false)`；`MockPhysicalReader` → 无 `@Component`，仅测试构造；`platform.poc.bootstrap.enabled` 默认 `false`；`compose.doris-poc.yaml` 为独立 Compose 工程（`name: data-platform-doris-poc`），未纳入基础设施入口。**判定：POC 边界清晰，默认不可达** |
| 3 | 数据库初始化与迁移机制 | ✅ **可用** | 七个服务有 Flyway 迁移（platform-management 13 个、task-control 7 个、worker-runtime 6 个、ingestion 2 个、pipeline 1 个、data-service 1 个）；identity 与 scheduler **无 DB 依赖**（合理）；MySQL init 脚本 `01-create-databases.sh` + 4 个 upgrade 脚本创建六库；运行日志显示 Flyway 已成功执行 |
| 4 | 本地开发配置是否完整 | ❌ **不完整** | `.env.local` 缺失；`secrets/mysql_root_password` 缺失；`config-check.sh` 退出码 1；实际走的是旧路径 `deploy/compose/.env` |
| 5 | 密钥与敏感配置管理是否合理 | ⚠️ **基本合理，有 3 处瑕疵** | ✅ 全部 git-ignored（`.gitignore:40-41`、`:46`、`:61`）；✅ 多数 0600；⚠️ secrets 目录 **755**（应 700）；⚠️ `ingestion_db_password` **444**、`nacos-server.env` **644**、`platform.doris.datasource.password` **644**（同目录内权限不一致）；✅ 全仓已跟踪文件无明文 secret（F1-06I §8.2 已扫描 635 个文件） |
| 6 | 服务间通信是否具备可用性 | ⚠️ **部分可用** | ✅ Gateway→Identity、Gateway→PM、TaskControl→Worker 已验证；❌ Pipeline、Scheduler 无通信能力；⚠️ Ingestion→TaskControl 被空路由阻断 |
| 7 | Doris 读写链路是否满足最低要求 | ❌ **不满足** | 三个服务均有完整 Doris 读写代码（`DorisWorkerOutputWriterAdapter`、`DorisOdsOrder/PaymentWriter`、`DorisPhysicalOutputVerifier`、`DorisOdsOrder/PaymentPhysicalReader`），但 **`DORIS_ENABLED` 未启用**；**data-service 连配置块都没有**（需用 `PLATFORM_DORIS_ENABLED` 直绑）；`storage-profiles` 仅声明 `LOCAL_FILE`，与三个 Doris Reader 的 `@ConditionalOnProperty(platform.doris.enabled)` **存在装配冲突风险**（F1-04 §「P2 静默陷阱」已记录） |
| 8 | 明显影响开发的工程问题 | ❌ **存在** | 见 §7 的 P1 清单。最突出：**无统一启停入口、启动器在 `/tmp`、仓库自带配置校验失败** |

### 6.2 按任务约束明确排除的项（不计入本轮阻塞）

- ❌ 不引入 DDD
- ❌ 不扩展 Flink / Spark / HDFS / Hive / DolphinScheduler
- ❌ Windows / Ubuntu 兼容性**未验收**，**不列为本轮阻塞**（`.ps1` 平行实现已存在但本轮未执行）
- ❌ 不把旧系统 `trade-flow` 的能力当作 V2 已实现
- ❌ 不把未来扩展能力当成本轮交付要求

### 6.3 架构声明与实现差距（如实记录，不计入阻塞）

| 组件 | README/AGENTS 声明 | 实际实现 |
|---|---|---|
| Redis | "以 Redis 提供缓存与短期协调" | **零代码引用**（`rg 'redis\|Redis\|RedisTemplate' services/` → 0 命中） |
| XXL-JOB | "首期调度采用 XXL-JOB" | **零代码引用**（`rg 'xxl\|XxlJob'` 仅命中 docs） |

二者均为**架构方向声明**，README 已注明"以上为当前架构方向，不等同于所有组件和服务均已实现"。**不计入本轮交付阻塞**，列为 P3。

---

## 7. P0–P3 问题清单

> **说明**：以下均为**实测发现**，未将理论风险写成已发生故障。

### P0 — 安全或数据风险（必须立即处理）

**本轮未发现 P0 问题。**

具体核验：
- 已跟踪文件中无明文 secret（F1-06I 已扫描 635 个文件，本轮未发现新增）；
- `.env`、`.env.local`、`deploy/environments/.env.local`、`secrets/` 全部被 `.gitignore` 覆盖（`git check-ignore` 实测命中）；
- 未发现数据库被破坏、数据被误删、凭证泄漏。

> 唯一接近 P0 的是 **P2-02 的 secrets 目录 755**，但因 secrets 目录位于仓库内且已被 git 忽略、且同机无其他低权用户，**定级 P2 而非 P0**。

---

### P1 — 阻塞 Developer Edition 正式交付

#### P1-01　仓库自带的配置校验无法通过

| 项 | 内容 |
|---|---|
| **问题** | `scripts/dev/config-check.sh` 是仓库定义的配置权威校验器，当前**退出码 1**，4 FAIL / 1 WARN |
| **位置** | `scripts/dev/config-check.sh`；`scripts/dev/lib/dev-env.sh:72` |
| **证据** | §4.3 完整输出：`[FAIL] .env.local is missing`、`[FAIL] Cannot check variables`、`[FAIL] secrets/mysql_root_password is missing or empty`、`[WARN] secrets directory mode is 755`、`TRUE_EXIT=1` |
| **开发者影响** | 新人按文档执行第一步即失败，无法判断是环境问题还是文档问题；且失败原因（缺 `.env.local`）与实际可用配置（`deploy/compose/.env`）**指向不同文件** |
| **最低成本解决** | 二选一：① `cp .env.local.example .env.local` 并按现有 `deploy/compose/.env` 补全取值 + `secrets-gen.sh` 生成 `mysql_root_password`；② 若确定以 `deploy/compose/.env` 为准，则修正 `dev-env.sh:72` 的 `DP_ENV_FILE` 默认值并同步文档。**推荐 ①**，因 `.env.local` 是当前文档主线 |
| **是否需单独授权** | **是**（涉及创建含真实凭证的本地文件，且需决定唯一配置入口） |

#### P1-02　`secrets/mysql_root_password` 缺失

| 项 | 内容 |
|---|---|
| **问题** | `config-check.sh` 与 `secrets-gen.sh` 都要求该文件存在，实际缺失；MySQL 当前从 `deploy/compose/.env` 的 `MYSQL_ROOT_PASSWORD` 取值 |
| **位置** | `scripts/dev/lib/dev-env.sh:112`（`DP_REQUIRED_SECRET_FILES`）、`secrets-gen.sh:123,302`、`deploy/compose/secrets/` |
| **证据** | §4.3 `[FAIL] secrets/mysql_root_password is missing or empty`；`ls deploy/compose/secrets/` 无该文件；`compose.infrastructure.yaml:8` 用 `${MYSQL_ROOT_PASSWORD:?...}` 从环境取值 |
| **开发者影响** | 无法用 `secrets-gen.sh` 重建基础设施；若误执行 `secrets-gen.sh` 会生成**新** root 密码，与现有 MySQL 卷中已生效的密码**不一致**，导致 MySQL 无法连接 |
| **最低成本解决** | 从 `deploy/compose/.env` 的 `MYSQL_ROOT_PASSWORD` 值写入 `deploy/compose/secrets/mysql_root_password`（0600）。**注意：必须与现有卷内密码一致，不可重新生成** |
| **是否需单独授权** | **是**（涉及读写凭证，且操作不当会破坏现有 MySQL） |

#### P1-03　九个服务无统一启停与健康检查入口，启动器在仓库外

| 项 | 内容 |
|---|---|
| **问题** | 仓库内**没有**任何启动/停止/健康检查九服务的脚本。实际使用的启动器是 `/tmp/f106b-launch.sh`（2519 B，仓库外，**重启机器即丢失**） |
| **位置** | 缺失：仓库根/`scripts/`；实际：`/tmp/f106b-launch.sh` |
| **证据** | `rg --files \| rg -i 'launch\|start.*sh\|stop.*sh'` → **0 命中**；`rg -ln 'spring-boot:run' --glob '!docs/**' --glob '!*.md'` → 仅 `scripts/dev/env.sh` 注释；`ls -la /tmp/f106b-launch.sh` 存在且可执行 |
| **开发者影响** | **当前运行状态不可从仓库复现**。新开发者拿到仓库无法启动九服务；重启机器后需重建启动器。这是"能否交付"的核心判据 |
| **最低成本解决** | 把 `/tmp/f106b-launch.sh` 收敛为 `scripts/dev/services.sh`（支持 `start <svc>` / `stop <svc>` / `status` / `health`），复用 `dev-env.sh` 的白名单与密钥读取逻辑；补一份 `scripts/dev/README` 说明 |
| **是否需单独授权** | **否**（新增脚本，不改现有契约）；但若同时要调整 `dev-env.sh` 的 allow-list（纳入 4 个白名单外变量），**则需要授权** |

#### P1-04　Pipeline 服务为纯骨架，Kafka / Doris 链路不存在

| 项 | 内容 |
|---|---|
| **问题** | Pipeline 只有 5 个 Java 文件，全部是「Pipeline 定义注册表 CRUD」；**无任何 Kafka 或 Doris 代码与依赖** |
| **位置** | `services/pipeline/src/main/java/`（5 文件）、`services/pipeline/pom.xml` |
| **证据** | §5.1(A)：`rg -l 'kafka\|Kafka\|doris\|Doris' services/pipeline/src/main/java/` → **0**；pom 依赖清单无 `spring-kafka` |
| **开发者影响** | 「Pipeline → Kafka」「Pipeline → Doris」两条链路**根本无法实现**；任何依赖 Pipeline 执行的业务场景都无法开发 |
| **最低成本解决** | 先明确 Pipeline 首期职责边界（是"定义注册表"还是"执行编排"）。若首期只需定义注册表，则**从交付基线中移除这两条链路**，并在架构文档中明确；若需执行能力，则补齐 Kafka 消费 + Doris 写入 |
| **是否需单独授权** | **是**（涉及服务边界与架构决策，须先更新权威设计文档） |

#### P1-05　Scheduler 服务为空壳

| 项 | 内容 |
|---|---|
| **问题** | `Application.java` 之外**无任何业务代码**；无 HTTP 客户端、无 Kafka、无 `base-url`、无 Flyway 迁移 |
| **位置** | `services/scheduler/src/main/java/.../Application.java`、`services/scheduler/pom.xml` |
| **证据** | §5.1(B)：源码全文即一个 `@SpringBootApplication`；`rg 'task-control\|TaskControl\|8087' services/scheduler/src/main/java/` → **0** |
| **开发者影响** | 「Scheduler → Task Control」链路不存在；调度触发能力为零 |
| **最低成本解决** | 同 P1-04：先定 Scheduler 首期边界。若首期不做调度，明确移出交付基线；若要做，最小实现是「定时/手动触发 → 调用 Task Control 内部 API」 |
| **是否需单独授权** | **是**（涉及服务边界与首期范围） |

#### P1-06　Task Control 来源路由为空，Ingestion 链路断头

| 项 | 内容 |
|---|---|
| **问题** | `task-control.ingestion.routes: {}`，Ingestion 事件被消费但**不会转为任务** |
| **位置** | `services/task-control/src/main/resources/application.yml:85` |
| **证据** | ① 配置 `routes: {}`；② 启动 WARN：`未配置任何来源路由：本服务不会把 Ingestion 事件转为任务`；③ 消费组 offset 20/16/15（**已消费**）但无下游任务产生 |
| **开发者影响** | 从外部事件到任务执行的**整条主链路断开**；这是数据平台的核心业务闭环 |
| **最低成本解决** | 在 `application.yml` 登记至少一条真实路由（`sourceId → pipelineId + pipelineVersion + taskType`）。**前提**：需有一个**已发布**的 Pipeline 版本（依赖 P1-04 的边界决策） |
| **是否需单独授权** | **是**（修改正式配置，且需先确定 Pipeline 边界与 taskType） |

#### P1-07　Worker Runtime → Data Service 无直接链路

| 项 | 内容 |
|---|---|
| **问题** | Worker 完全不引用 Data Service |
| **位置** | `services/worker-runtime/src/main/java/`、`application.yml` |
| **证据** | `rg 'data-service\|DataService\|8089' services/worker-runtime/src/main/` → **0** |
| **开发者影响** | **可能不是缺陷**：按 ADR-0005，Worker 输出走「Manifest → PM 注册 → 发布指针 → Data Service 读取」间接路径。**但该间接路径本轮实测也未打通**（见 P1-08） |
| **最低成本解决** | 先确认架构意图。若为间接路径，则把本项与 P1-08 合并处理；若需直接调用，则补 HTTP 客户端 |
| **是否需单独授权** | **是**（需架构确认，避免误加违反边界的直连） |

#### P1-08　Worker 输出 → PM 注册 → Data Service 读取的间接路径未打通

| 项 | 内容 |
|---|---|
| **问题** | ① PM 的 `platform.publication.manifest-registration.enabled` 未设（默认 `false`）→ `LocalFilePhysicalOutputVerifier` 未装配；② 三个根目录互不相同且均为空；③ Data Service 未启用 Doris |
| **位置** | `services/platform-management/src/main/resources/application.yml:27`；三个服务的 `*_ROOT` 环境变量 |
| **证据** | §5.2 三目录表（`worker-output` / `data-service` / `manifests`，`ls` 全空）；`ps eww -p 39697` 无 `PLATFORM_MANIFEST_REGISTRATION_ENABLED`；`LocalFilePhysicalOutputVerifier` 的 `@ConditionalOnProperty(...manifest-registration.enabled=true)` |
| **开发者影响** | 「Worker 写 → PM 验 → Data Service 读」这条**平台最核心的数据交付路径**在默认配置下不通；开发者必须手工对齐三个目录并手工开启开关 |
| **最低成本解决** | 提供一份「端到端联调」配置模板：三目录指向同一根 + 开启 `PLATFORM_MANIFEST_REGISTRATION_ENABLED=true`；在启动脚本中作为 `--e2e` 模式提供 |
| **是否需单独授权** | **是**（修改多个服务配置，且需确认是否放宽默认隔离） |

---

### P2 — 影响开发体验或可靠性，但可继续开发

#### P2-01　存在两套并行的配置入口，实际生效的与文档规定的不一致

- **位置**：`scripts/dev/lib/dev-env.sh:72`（`.env.local`）vs `deploy/compose/.env`（实际使用）
- **证据**：`.env.local` **不存在**；`deploy/compose/.env` 存在（1672 B，0600，21:35 更新）
- **影响**：新人按文档走必然失败；维护者按实际路径走则绕过了仓库校验
- **解决**：收敛为唯一入口（见 P1-01），并在 `docs/development/idea-local-startup-guide.md` 与 `scripts/dev/` 中删除对旧路径的引用
- **授权**：是（涉及删除旧路径）

#### P2-02　secrets 目录与部分文件权限不一致

- **证据**：目录 `755`（期望 `700`）；`ingestion_db_password` `444`、`nacos-server.env` `644`、`platform.doris.datasource.password` `644`；其余 8 个为 `600`
- **影响**：`config-check.sh --strict` 会失败；同机其他用户可读部分凭证
- **解决**：`chmod 700 secrets/` + `chmod 600 secrets/*`；修正 `secrets-gen.sh` 使其生成的权限一致
- **授权**：否（纯权限调整，不读值）

#### P2-03　data-service 缺少 Doris 配置块，环境变量命名与其他服务不一致

- **证据**：`rg 'doris' services/data-service/src/main/resources/` → **0 命中**（既无 `platform.doris` 块，也无 `DORIS_ENABLED` 映射）；而 PM / worker-runtime 的 `application-local.yml` 均有完整 `platform.doris` 块。文档已承认此差异（`idea-local-startup-guide.md:245`：data-service **必须**用 `PLATFORM_DORIS_ENABLED`）
- **影响**：同一个 `DORIS_ENABLED` 对三个服务语义不同；`data-service` 需记住特殊变量名
- **解决**：为 data-service 补 `application-local.yml` 的 `platform.doris` 块，与其他两个服务对齐
- **授权**：是（改配置）

#### P2-04　`storage-profiles` 与 Doris Reader 存在装配冲突陷阱

- **证据**：`data-service/application-local.yml` 的 `storage-profiles` **仅声明 `LOCAL_FILE`**；三个 Doris Reader 的 `@ConditionalOnProperty(platform.doris.enabled=true)` 会装配它们；`PhysicalReaderRegistry` 做**双向强校验**：`"PhysicalReader is registered for an undeclared Storage Profile"`（`PhysicalReaderRegistry.java:41`）
- **影响**：若开发者按 `.env.local.example` 设 `DORIS_ENABLED=true`，data-service **启动即失败**，且错误信息不含修复指引。F1-04 与 `idea-local-startup-guide.md:31` 均已记录此"静默陷阱"
- **解决**：在 `application-local.yml` 的 `storage-profiles` 中同时声明三个 Doris profile（`doris-poc-events-v1`、`doris-ods-order-poc-v1`、`doris-ods-payment-poc-v1`，见 `compose.doris-poc.override.yaml`），或改为按 `platform.doris.enabled` 条件装配
- **授权**：是（改配置）

#### P2-05　无端口冲突检查、无启动失败识别

- **证据**：`scripts/dev/` 中无 `lsof` 调用、无 8081–8089 检测；无退出码聚合
- **影响**：端口被占用时启动静默失败或错连到旧进程
- **解决**：在 P1-03 的新脚本中加 `lsof -iTCP:<port> -sTCP:LISTEN` 前置检查 + 启动后 `/actuator/health` 轮询
- **授权**：否

#### P2-06　F1-06I 报告中的端口与服务对应关系有误

- **证据**：F1-06I §7.1 表格写 `8084 worker-runtime`、`8088 ingestion`；本轮实测 **8084=ingestion、8088=worker-runtime**（与 `application.yml` 的 `SERVER_PORT` 默认值、`.run/*.run.xml`、Nacos 注册三者一致）
- **影响**：若开发者按该报告排查，会看错服务
- **解决**：修正 F1-06I §7.1 表格（或在本报告旁注明）；F1-06I 已声明"不再更新"，建议在 F1-07 明确勘误即可
- **授权**：否

---

### P3 — 未来优化，不阻塞当前交付

| # | 问题 | 证据 | 说明 |
|---|---|---|---|
| P3-01 | Redis 未实现 | `rg 'redis\|Redis\|RedisTemplate' services/` → 0 命中 | 架构方向声明，README 已注明"不等同于均已实现" |
| P3-02 | XXL-JOB 未实现 | `rg 'xxl\|XxlJob'` 仅命中 docs | 同上 |
| P3-03 | Platform Management 无请求级日志 | F1-06I §6.5：三次请求前后日志行数不变（69→69）；`publication/pointer/*.java` 无 `log.info/debug` | 影响链路排障，但认证链路已用「PM 独有错误码」交叉证明 |
| P3-04 | Gateway 使用默认 LoadBalancer 缓存 | 启动 WARN | 仅开发提示，生产建议加 Caffeine |
| P3-05 | 存在三个历史遗留 Kafka Topic | `platform.ingestion.accepted.v1` / `platform.task.execute.v1` / `platform.worker.result.v1` | 未被当前代码引用，可择机清理 |
| P3-06 | 仓库存在孤儿容器与 Maven 缓存 | `docker ps -a` 显示 `vigorous_davinci`、`musing_meitner`、`mystifying_hofstadter` 等 | 按约束**本轮未清理** |

---

## 8. 当前是否具备程序员开始业务开发的条件

### **判定：不具备。存在 8 项 P1 级交付阻塞。**

**当前真实状态**：

| 维度 | 状态 |
|---|---|
| **能跑** | ✅ 九个服务 + MySQL/Kafka/Nacos 此刻确实健康运行 |
| **能认证** | ✅ Gateway → Identity → PM 已真实打通（F1-06I 证据） |
| **能复现** | ❌ **不能**。启动器在 `/tmp`，`config-check.sh` 失败，配置入口自相矛盾 |
| **能闭环** | ❌ **不能**。Ingestion 链路断头（空路由）、Pipeline/Scheduler 是骨架、Worker→DS 路径未打通 |
| **能扩展业务** | ⚠️ **部分能**。在已验证的 2 条链路上（认证 + 任务执行）可开发；跨 Pipeline / 调度 / Doris 的场景不能 |

**关键区分**（避免误导）：

- 「**九个服务在跑**」≠「**Developer Edition 可交付**」。前者是**一台机器上的瞬时状态**，后者要求**任何人从仓库出发可复现该状态**。
- 本轮最尖锐的发现是：**仓库定义的配置权威（`config-check.sh`）自己就是红的**，而实际运行环境走的是仓库不承认的旧路径。这意味着**当前的成功运行无法归因于仓库的正确性**。
- **Pipeline 与 Scheduler 是骨架**这一点，使得「数据平台」在架构图上的三层（接入 / 计算 / 服务）中，**计算层的两个服务是空的**。

**可以立即开始的部分**：若开发者的任务**限定在** Identity 认证、Platform Management 发布控制、Task Control 任务执行、Worker Runtime 执行器、Data Service 查询（LOCAL_FILE 路径）这五个服务的现有能力内，且**不触碰** Pipeline 执行、调度触发、Doris 读写，则**可以在当前环境上开发**。但这要求开发者**绕过仓库脚本**、直接使用 `/tmp` 启动器，**这是不可持续的**。

---

## 9. 推荐的下一项最小工作

### 推荐：**P1-03 —— 把九服务启停与健康检查收敛为仓库内脚本**

**理由**：

1. **它是唯一能同时降低 5 项 P1 成本的动作**：新增的 `scripts/dev/services.sh` 会成为承载 P1-01（配置入口）、P1-02（密钥加载）、P2-05（端口检查/失败识别）、P2-06（启动顺序）的**自然容器**。
2. **它不依赖任何未决的架构决策**。P1-04/P1-05/P1-06 都需要先定 Pipeline/Scheduler 边界，那需要用户授权与文档更新；P1-03 是纯工程收敛。
3. **它是"可复现性"的最小充分条件**。有了仓库内启动器，"这台机器能跑"才能变成"这个仓库能跑"，这是交付的定义。
4. **它零风险**：新增脚本，不改任何现有契约、不动任何配置语义、不启停任何当前运行的服务。

**最小范围**（建议单轮完成）：

```
scripts/dev/services.sh          # start <svc> | stop <svc> | status | health | logs <svc>
scripts/dev/lib/service-list.sh  # 九服务清单：名称/端口/模块路径/启动顺序
```

必须包含的四个能力（对应 §4.1 的失败项）：

- **前置端口检查**：`lsof -iTCP:<port> -sTCP:LISTEN`，占用则拒绝启动并打印占用者 PID
- **启动后健康轮询**：轮询 `/actuator/health` 直到 `UP` 或超时，超时即判失败并 dump 日志尾部
- **失败识别**：非零退出码 + 日志 `ERROR`/`APPLICATION FAILED TO START` 扫描
- **启动顺序**：基础设施就绪 → 无依赖服务 → 有依赖服务（`identity` → `platform-management`/`ingestion` → `pipeline`/`scheduler`/`task-control` → `worker-runtime`/`data-service` → `gateway`）

**明确不做**（避免范围蔓延）：不改 `dev-env.sh` 的 allow-list（若需要，单独授权）、不改任何 `application*.yml`、不动 `compose.sh`、不启停当前运行的服务。

**前置依赖**：P1-01 需先决定唯一配置入口（`.env.local` vs `deploy/compose/.env`）。**建议同轮一并处理，但需用户授权**。

---

## 10. 本轮未执行事项及其原因

| # | 未执行事项 | 原因 |
|---|---|---|
| 1 | 未重复执行 F1-06 的认证验证 | **任务约束 10** 明确禁止重复。§5 第 1、2 条引用 F1-06I 既有证据并标注来源 |
| 2 | 未发送任何 Kafka 消息 / 未发起任何业务写入 | **任务约束 §七**：不得为调查重新执行业务写入、提交消息或运行任务。§5 第 3 条因此只能判 `IMPLEMENTED_BUT_NOT_VERIFIED`，用消费组 offset 作间接证据 |
| 3 | 未启动/停止/重启任何服务或容器 | **任务约束 4、7、8** |
| 4 | 未执行 Maven 构建 / 测试 / 依赖下载 | **任务约束 5**。因此**未运行** `IngestionSourceRouteContractTest`、`IngestionSourceRouteCiContractTest` 等未提交测试 |
| 5 | 未执行 `docker compose up/down/restart` | **任务约束 7** |
| 6 | 未清理孤儿容器 / Maven 缓存 | **任务约束 8** |
| 7 | 未生成或轮换任何密钥 | **任务约束 6** |
| 8 | 未读取或输出 `.env` / secret / token / 密码 / 哈希明文 | **任务约束 6**。全文仅出现变量名与文件名 |
| 9 | **未查询 `published_dataset_pointer` 等业务表** | 该 `docker exec ... mysql` 调用被**策略拦截**（理由：任务约束禁止执行数据库查询/容器交互）。**如实标注为未验证**，不据此下任何结论。§5 第 2 条的 PM 发布状态引用 F1-06I 的既有响应体证据 |
| 10 | 未验证 Windows / Ubuntu 兼容性 | 任务约束明确"不把 Windows、Ubuntu 当前尚未验收列为本轮阻塞项"；且本轮为 macOS 只读调查 |
| 11 | 未评估工作区中未提交的 task-control 改动是否正确 | 任务约束 5 禁止运行测试；且本轮"只调查不实施"。§5.1(C) 仅记录其**存在** |
| 12 | 未验证 `.env.local` 若创建后的完整一致性 | 需创建文件，属状态修改，按约束记录为未验证 |

**环境说明**：`docker` CLI 在默认沙箱下被拒（`permission denied ... docker.sock`），`192.168.0.198:9030` 在受限网络下不可达。相关检查均在显式申请权限后完成，**仅执行只读命令**（`ps -a`、`kafka-topics --list`、`kafka-consumer-groups --describe`、`mysql -e "show databases"`），**未做任何写操作**。

---

## 11. 最终执行边界核验

| 核验项 | 结果 | 证据 |
|---|---|---|
| HEAD 是否未变化 | ✅ **未变化** | 执行前 `67ba644c1c37fa968dec22472f14dd37a7ba46bf` → 执行后 `67ba644c1c37fa968dec22472f14dd37a7ba46bf` |
| 分支是否未变化 | ✅ **未变化** | 执行前后均为 `feature/data-service-doris-reader` |
| 原有修改是否全部保留 | ✅ **全部保留** | 执行前后均为 `M`=10、`??`(展开)=31、stash=0、upstream 0/0 |
| 是否没有服务或容器被启停 | ✅ **未启停** | 九个 PID 全程未变（41831/62521/39697/40014/39209/38924/40319/40648/41014）；三个基础设施容器 ID 未变；未执行任何 `docker stop/start/restart/compose` |
| 是否没有凭证内容进入报告 | ✅ **无** | 全文仅出现**变量名**（`DORIS_ENABLED` 等）与**文件名**（`mysql_root_password` 等），无任何值、无任何哈希 |
| 本轮是否只有新增调查报告 | ✅ **是** | `git status` 新增仅 `docs/investigation/developer-edition/F1-07-execution-report.md`（该目录本身已是未跟踪状态） |
| 是否提交或推送 | ✅ **未提交、未推送** | 未执行 `git add/commit/push` |

**唯一副作用说明**：执行 `./scripts/dev/config-check.sh` 时，脚本只做**只读校验**（`test -f`、`stat`、`grep`），**不写任何文件**。输出被重定向到 `/tmp/f107-cc.txt`（仓库外，非敏感，仅含变量名与文件名）。此外读取了 `/tmp/f106b-*.log`（九个服务的既有日志）与 `/tmp/f106b-launch.sh`，均为只读。

---

## 12. 最终回答

### **当前 Developer Edition 仍然存在交付阻塞，不能交给程序员开始业务开发。**

**不是"能跑就算交付"。** 九个服务此刻确实全部 `RUNNING_HEALTHY`，认证链路也已真实打通，这是实打实的进展。但交付判据是**可复现性**与**能力完整性**，两者均不满足：

**阻塞一：不可复现（P1-01/02/03）**
启动九个服务的脚本在 `/tmp`，机器重启即丢失。仓库自带的配置校验器 `config-check.sh` **自己就是红的**（退出码 1）。文档规定的配置入口 `.env.local` 不存在，实际生效的 `deploy/compose/.env` 是仓库脚本不承认的旧路径。**任何人拿到这个仓库，都无法复现当前这个"健康的九服务"状态。**

**阻塞二：计算层是空的（P1-04/05）**
Pipeline 只有 5 个文件（定义注册表 CRUD），**零 Kafka、零 Doris 代码**。Scheduler 只有一个 `Application.java`。架构图上的「接入 → 计算 → 服务」三层中，**计算层的两个服务没有实现**。

**阻塞三：主链路断头（P1-06/08）**
`task-control.ingestion.routes: {}` —— Ingestion 事件能被消费（offset 已到 20/16/15），但**不会转成任务**，链路在 Task Control 内部终止。同时 Worker 输出 → PM 注册 → Data Service 读取的间接路径，因 `manifest-registration.enabled` 默认 `false` 且三个根目录互不相同而**未打通**。

**可以做什么**：如果业务开发**严格限定**在已实现的五个服务（Identity、Platform Management、Task Control、Worker Runtime、Data Service 的 LOCAL_FILE 路径）的现有能力内，且**不触碰** Pipeline 执行、调度触发、Doris 读写，那么在**当前这台机器上**可以开发。但这要求绕过仓库脚本、直接使用 `/tmp` 启动器——**这是技术债，不是交付**。

**建议的下一步**：先做 **P1-03（把启停与健康检查收敛为 `scripts/dev/services.sh`）**。它是唯一不依赖未决架构决策、且能同时降低 5 项 P1 成本的动作。P1-04/P1-05 需要先由用户确认 Pipeline 与 Scheduler 的首期边界（是否从交付基线中移除），**这需要单独授权与权威文档更新**。

**本轮未实施任何修复**，符合任务约束。
