# IDEA 本地启动指南（九服务）

> **文档类型**：派生说明（派生自各服务 `application*.yml`、`pom.xml`、`deploy/compose/` 与启动类代码）
> **主题归属**：开发环境本地启动
> **状态**：Round 1 已生成九个 IDEA Run Configuration 与一个 Compound 配置（`.run/`），并完成 XML 校验、配置核对与敏感值扫描。**九服务未实际启动**，配置生成不等于启动成功。
> **核查基线**：分支 `feature/data-service-doris-reader`，HEAD `2aa516ec0e8f06a0f0f938838d53dcce16b48ce2`。
> **维护责任**：工程负责人。**更新触发条件**：任一服务的 `server.port`、必需环境变量、Profile 文件、启动类或 Flyway 依赖发生变化，或 `.run/` 配置调整。
> **权威依据**：端口、Profile、环境变量一律以各服务 `src/main/resources/application*.yml` 为准；本文只做汇总，不重新定义契约。业务扩展流程见[业务扩展开发指南](business-extension-guide.md)；工程结构见[工程结构与 Maven 模块设计](01-engineering-structure.md)。

---

## 0. 核查结论摘要（先读这一节）

> **Round 1 已落地**：九个 Run Configuration 与 `ALL-services` Compound 已生成在 `.run/`（见第 6 节）。这些配置**只包含非敏感环境变量**，密码与 Token 需按 6.4 由本机注入。九服务**尚未实际启动验证**。

在 IDEA 中直接点击九个启动类的 `main` 运行，**只有 3 个能一次启动成功**：`identity`、`scheduler`、`gateway`（gateway 能启动，但 `/api/**` 因缺令牌返回 503）。其余六个需要显式提供环境变量，其中 `worker-runtime` 与 `pipeline` 各有一处默认值本身不可用的硬阻塞。

使用 `.run/` 中的配置后，六个“必配”密码变量仍需由本机注入（6.4），但两个硬阻塞已被配置覆盖：

- `worker-runtime` 的 `WORKER_OUTPUT_ROOT` → `$USER_HOME$/.data-platform/worker-output`（已写入配置）。
- `data-service` 的读取根目录 → `$USER_HOME$/.data-platform/data-service`（已写入配置）。
- `pipeline` 的 `PIPELINE_DB_PASSWORD` 属于密钥，**不能**写入共享配置，必须走 6.4 的本机注入。

| 阻塞级别 | 问题 | 影响服务 |
|---|---|---|
| **P0 硬阻塞** | `worker-runtime` 的 `LocalWorkerOutputWriter` 是无条件 `@Component`，构造期对 `/var/lib/data-platform/worker-output` 执行 `Files.createDirectories`。macOS 上 `/var/lib` 属 `root:wheel`，普通用户无写权限 → `IllegalStateException: Cannot initialize Worker output root` → **启动失败**。必须覆盖 `WORKER_OUTPUT_ROOT`。 | worker-runtime |
| **P0 硬阻塞** | `pipeline` 的 `application.yml` 中 `spring.datasource.password: ${PIPELINE_DB_PASSWORD}` **没有默认值**，且 `deploy/compose/.env` 中**也没有** `PIPELINE_DB_PASSWORD`（该变量只存在于 `secrets/pipeline_db_password` 文件）。占位符无法解析 → **启动失败**。 | pipeline |
| **P1 必配** | 4 个服务的数据源密码占位符无默认值：`PLATFORM_MANAGEMENT_DB_PASSWORD`、`INGESTION_DB_PASSWORD`、`TASK_CONTROL_DB_PASSWORD`、`WORKER_RUNTIME_DB_PASSWORD`、`DATA_SERVICE_DB_PASSWORD`。缺任一项即启动失败。 | platform-management、ingestion、task-control、worker-runtime、data-service |
| **P1 必配** | `gateway` 的 `GATEWAY_IDENTITY_VERIFY_URL` 默认值是 `http://identity:8082/...`，`task-control` 的 `TASK_CONTROL_PIPELINE_BASE_URL` 默认值是 `http://pipeline:8085`。这两个主机名**只在 Docker 网络内可解析**，宿主机上必须改为 `127.0.0.1`。 | gateway、task-control |
| **P2 端口冲突** | 核查时 `127.0.0.1:8081–8089` **全部被正在运行的 Docker 容器占用**（九服务 Compose 环境）。IDEA 启动前必须先停掉容器，否则 `Port 8081 was already in use`。 | 全部 |
| **P2 静默陷阱** | `data-service` 在 `local` Profile 下把 `storage-profiles` 覆盖为仅含 `LOCAL_FILE`。此时若再开 `PLATFORM_DORIS_ENABLED=true`，三个 Doris Reader 会因「已注册但未声明」而让启动失败。 | data-service |

**另一处已存在的配置缺口（不是本地启动问题，但会导致 Compose 失败）**：`deploy/compose/.env` 缺少 `PIPELINE_DB_PASSWORD`，因此 `docker compose -f compose.infrastructure.yaml -f compose.yaml ...` 在变量插值阶段即报 `required variable PIPELINE_DB_PASSWORD is missing a value`。本轮未修复。

---

## 1. IDEA 导入步骤

### 1.1 前置版本

| 项 | 要求 | 当前机器实测 |
|---|---|---|
| JDK | **21**（`maven.compiler.release=21`） | `openjdk 21.0.13.1` Temurin，`JAVA_HOME` 指向 SDKMAN 的 `21.0.13.1+2-tem` |
| Maven | 由 Wrapper 提供 **3.9.9**（`only-script`，无 `maven-wrapper.jar`） | `./mvnw -v` → `Apache Maven 3.9.9`，退出码 0 |
| Spring Boot | 4.0.0（由根 POM parent 固定） | — |
| IDEA | 需支持 Spring Boot 4 / Java 21 的版本 | 本机为 `IU-261.27258.48` |

### 1.2 导入

1. `File → Open`，选择仓库根目录 `/Users/waynegao/Workspace/projects/learn/data-platform`（即包含根 `pom.xml` 的目录）。**不要**单独打开 `services/xxx` 子目录，否则模块间依赖会解析失败。
2. IDEA 自动识别为 Maven 工程。若未识别：右键根 `pom.xml → Add as Maven Project`。
3. 等待 Maven 导入完成。`annotationProcessing` 与 `-parameters` 已在 `.idea/compiler.xml` 中登记，无需手工配置。
4. 确认 Maven 使用的是 Wrapper：`Settings → Build Tools → Maven → Maven home path` 选择 **Use Maven wrapper**（对应 `./mvnw`，3.9.9）。本机预装的 Maven 版本不是 3.9.9，不作为验收入口。

### 1.3 JDK 配置（重要）

当前 `.idea/misc.xml` 登记的是：

```xml
<component name="ProjectRootManager" version="2" languageLevel="JDK_25"
           default="true" project-jdk-name="temurin-25" project-jdk-type="JavaSDK" />
```

即 **Project SDK 是 JDK 25**，与工程基线 Java 21 不一致。编译能通过（`release=21` 会限制语言级别），但运行时行为、`--enable-preview` 语义和 JDK 内部模块可见性都会与 CI 不同。建议：

- `File → Project Structure → Project`：**SDK 改为 21（Temurin 21）**，`Language level` 设为 `21`。
- `Project Structure → Modules`：确认九个服务模块的 `Module SDK` 继承 Project SDK（不要单独覆盖为 25）。
- 若想保留 JDK 25 作为 IDE 默认，则必须在**每个 Run Configuration** 中显式设置 `JRE = 21`（本文第 4 节的 `.run.xml` 已用 `ALTERNATIVE_JRE_PATH` 表达）。

### 1.4 Maven 编译参数

根 POM 的 `maven-compiler-plugin` 配置为 `release=21` + `parameters=true`。`-parameters` 是必需的：多个 Controller 使用 `@PathVariable` / `@RequestParam` 而不写显式名字，缺 `-parameters` 会在运行期抛 `IllegalArgumentException: Name for argument not specified`。IDEA 的 Maven 导入会自动带入该配置，**不要手工关闭**。

---

## 2. JDK / Maven 配置校验命令

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform
./mvnw -v                       # 期望 Maven 3.9.9 + Java 21
java -version                   # 期望 21.x
./mvnw -B -ntp -q -DskipTests package   # 期望 BUILD SUCCESS
```

若 `./mvnw` 报 `JAVA_HOME` 相关错误，先 `export JAVA_HOME=$(/usr/libexec/java_home -v 21)`。

---

## 3. 基础设施启动步骤

### 3.1 Compose 文件分工（核查自 `deploy/compose/`）

| 文件 | 作用 | 是否必需 |
|---|---|---|
| `compose.infrastructure.yaml` | MySQL 8.0.46、Kafka 4.1.2（KRaft）、`kafka-topic-init` 一次性建 Topic | **必需** |
| `compose.yaml` | Nacos 2.5.1 + 九个应用容器（`build` + `ports 127.0.0.1:808x`） | 只用其中的 `nacos` |
| `compose.doris-poc.yaml` | 独立 Doris all-in-one（`name: data-platform-doris-poc`，独立网络/卷） | 仅在需要真实 Doris 时 |
| `compose.doris-poc.override.yaml` | 给 PM / Worker / DS 注入 Alienware Doris 与 `SPRING_APPLICATION_JSON` | 可选 |
| `compose.local.override.yaml` | 仅覆盖 Worker runner/mock 开关 | 可选 |
| `compose.worker-target.override.yaml` | 临时钉住某个 Task/Attempt（文件头标注 Do not commit） | 不建议 |

### 3.2 端口与账号（核查自配置文件，非推测）

| 组件 | 宿主机地址 | 凭据来源 |
|---|---|---|
| MySQL | `127.0.0.1:3306` | root 密码在 `deploy/compose/.env` 的 `MYSQL_ROOT_PASSWORD`；应用账号密码在 `deploy/compose/secrets/*_db_password` |
| Kafka（EXTERNAL listener） | `127.0.0.1:19092` | 无认证；`KAFKA_AUTO_CREATE_TOPICS_ENABLE=false`，Topic 由 `kafka-topic-init` 预建 |
| Nacos | `127.0.0.1:8848` | `NACOS_AUTH_ENABLE=false`（当前 `.env`），无认证 |
| Doris（可选，Alienware） | `192.168.0.198:9030` | 用户名 `root`，密码为空（`secrets/platform.doris.datasource.password` 为 0 字节） |
| Doris（可选，本机 Compose） | `127.0.0.1:9030` | 见 `compose.doris-poc.yaml` |

### 3.3 推荐启动方式（只起基础设施，不起应用容器）

九服务由 IDEA 运行，因此**只启动 MySQL + Kafka + Nacos**，避免 8081–8089 被容器占用：

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 1) MySQL + Kafka + Topic 初始化
docker compose \
  -f deploy/compose/compose.infrastructure.yaml \
  --env-file deploy/compose/.env up -d mysql kafka kafka-topic-init

# 2) 仅 Nacos（compose.yaml 里其它服务不指定就不会启动）
docker compose \
  -f deploy/compose/compose.yaml \
  --env-file deploy/compose/.env up -d nacos
```

> `compose.yaml` 的 `x-app-defaults` 引用了九个应用服务，但 `up -d nacos` 只启动 `nacos` 及其依赖。MySQL/Kafka 已由第 1 步提供，不要在第二步重复加 `mysql kafka`（两个文件的卷名不同）。

### 3.4 就绪校验

```bash
# MySQL：期望 6 个业务库各能连上
for db in ingestion_db task_control_db worker_runtime_db platform_management_db data_service_db pipeline_db; do
  MYSQL_PWD="$(cat deploy/compose/secrets/${db%_db}_db_password)" \
    mysql --protocol=TCP -h127.0.0.1 -P3306 -u"${db%_db}_app" -D "$db" -N -B -e "SELECT 1" >/dev/null \
    && echo "$db OK" || echo "$db FAIL"
done
# 注意：pipeline_db 的账号名是 pipeline_app，上面的 ${db%_db}_app 对 pipeline_db 会得到 pipeline_app，成立。

# Kafka：期望列出 10 个预建 Topic
docker compose -f deploy/compose/compose.infrastructure.yaml exec kafka \
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list

# Nacos：期望 OK / http=200
curl -s http://127.0.0.1:8848/nacos/v1/console/health/readiness -w " http=%{http_code}\n"
```

> 核查时实测：MySQL `3306` OPEN、Kafka `19092` OPEN、Nacos `8848` OPEN 且返回 `OK`；`192.168.0.198:9030` **不可达**（Doris 未启动）。六个应用账号用对应 secret 文件均能连通，说明已有数据卷中的账号密码与 `secrets/` 一致。

### 3.5 Flyway 现状

Flyway 由**六个**服务启用（同时具备 `spring-boot-starter-flyway` + `flyway-mysql`）：`platform-management`、`ingestion`、`pipeline`、`task-control`、`worker-runtime`、`data-service`。`gateway`、`identity`、`scheduler` 无 JDBC 依赖，不会连接数据库。

服务启动时 Flyway 自动迁移。核查时各库已应用版本：`platform_management_db` 14 张表、`task_control_db` 11 张、`worker_runtime_db` 8 张、其余各 3 张。**不要手工执行 `flyway clean`**。

---

## 4. 九个服务启动配置

### 4.1 完整清单（逐项核查自代码与配置）

| # | 服务 | 启动类（完整类名） | Maven module / artifactId | 默认 Profile | 有 local Profile | HTTP 端口 |
|---|---|---|---|---|---|---|
| 1 | gateway | `com.mtx.dataplatform.gateway.Application` | `services/gateway` / `gateway-service` | 无（Spring `default`） | **无** | `8081` |
| 2 | identity | `com.mtx.dataplatform.identity.Application` | `services/identity` / `identity-service` | 无 | **无** | `8082` |
| 3 | platform-management | `com.mtx.dataplatform.platformmanagement.Application` | `services/platform-management` / `platform-management-service` | 无 | **有** `application-local.yml`（仅 Doris） | `8083` |
| 4 | ingestion | `com.mtx.dataplatform.ingestion.Application` | `services/ingestion` / `ingestion-service` | 无 | **无** | `8084` |
| 5 | pipeline | `com.mtx.dataplatform.pipeline.Application` | `services/pipeline` / `pipeline-service` | 无 | **无** | `8085` |
| 6 | scheduler | `com.mtx.dataplatform.scheduler.Application` | `services/scheduler` / `scheduler-service` | 无 | **无** | `8086` |
| 7 | task-control | `com.mtx.dataplatform.taskcontrol.Application` | `services/task-control` / `task-control-service` | 无 | **无** | `8087` |
| 8 | worker-runtime | `com.mtx.dataplatform.workerruntime.Application` | `services/worker-runtime` / `worker-runtime-service` | 无 | **有**（仅 Doris） | `8088` |
| 9 | data-service | `com.mtx.dataplatform.dataservice.Application` | `services/data-service` / `data-service`（注意不是 `-service` 后缀） | 无 | **有**（LOCAL_FILE 读取） | `8089` |

**没有任何服务在配置文件中声明 `spring.profiles.active` 或 `spring.profiles.default`**，因此不指定 Profile 时运行的是 Spring 的 `default` 组。端口全部通过 `${SERVER_PORT:80xx}` 表达，默认值即上表。

`application-dev.yml` / `-prod.yml` / `-test.yml` 在 `platform-management` 与 `worker-runtime` 下各存在一份，但内容相同：只声明 `platform.doris`（且 `enabled` 默认 `false`、URL/用户名默认空）。这三个 Profile 不是本地启动所需。

### 4.2 各服务依赖与默认关闭项

| 服务 | 启动期硬依赖 | 运行期调用对象 | 默认关闭的组件 |
|---|---|---|---|
| gateway | Nacos（Discovery） | `identity`（`/internal/auth/verify`） | — |
| identity | Nacos | — | — |
| platform-management | Nacos、MySQL（Flyway） | `task-control`（`TASK_CONTROL_BASE_URL`，默认 `127.0.0.1:8087`） | `platform.poc.bootstrap.enabled=false`；`platform.publication.manifest-registration.enabled=false`（连带关闭 Manifest 登记、Validation、Verifier 等 8 个 Bean） |
| ingestion | Nacos、MySQL、Kafka | — | `ingestion.outbox.publisher.enabled` 默认 **true** |
| pipeline | Nacos、MySQL | — | — |
| scheduler | Nacos | — | — |
| task-control | Nacos、MySQL、Kafka | `pipeline`（`TASK_CONTROL_PIPELINE_BASE_URL`，默认 `http://pipeline:8085`） | `task-control.ingestion.routes: {}` 空路由（启动只告警，不失败）；`outbox.publisher.enabled` 默认 true |
| worker-runtime | Nacos、MySQL、Kafka | `ingestion`（默认 `127.0.0.1:8084`） | `worker-runtime.runner.enabled=false`；`worker-runtime.executor.mock.enabled=false`；`execution-result.http.enabled=false`；`platform.doris.enabled=false` |
| data-service | Nacos、MySQL | `platform-management`（默认 `127.0.0.1:8083`） | `platform.data-service.local-file-reader-enabled` 默认 false（仅 local Profile 开启）；`platform.poc.bootstrap.enabled=false`；`platform.doris.enabled=false` |

### 4.3 端口冲突核查

九服务默认端口 `8081–8089` 互不重复，**服务之间无端口冲突**。但核查时这九个端口**全部处于 LISTEN 状态且占用者是 Docker**（`com.docker.backend`），即本机正在运行九服务 Compose 环境。IDEA 启动前必须：

```bash
# 先确认占用者，再决定是否停止（本轮未执行停止操作）
lsof -nP -iTCP:8081-8089 -sTCP:LISTEN
```

若确认是 `data-platform` 的容器，用 `docker compose -f deploy/compose/compose.yaml stop gateway identity platform-management ingestion pipeline scheduler task-control worker-runtime data-service` 释放端口。

### 4.4 环境变量清单

**共用（所有服务）**

| 变量 | 建议值 | 说明 |
|---|---|---|
| `NACOS_SERVER_ADDR` | `127.0.0.1:8848` | 默认值已是此值；显式写出便于排查 |
| `NACOS_DISCOVERY_ENABLED` | `true` | 设为 `false` 可完全离线启动（不注册，Gateway 的 `lb://` 路由随之失效） |
| `NACOS_NAMESPACE` / `NACOS_USERNAME` / `NACOS_PASSWORD` | 空 | 当前 `.env` 为 `NACOS_AUTH_ENABLE=false`，无需填 |

**按服务（缺一即启动失败，或功能不可用）**

| 服务 | 变量 | 值来源 |
|---|---|---|
| platform-management | `PLATFORM_MANAGEMENT_DB_PASSWORD` | `deploy/compose/secrets/platform_management_db_password` |
| ingestion | `INGESTION_DB_PASSWORD` | `secrets/ingestion_db_password` |
| ingestion / task-control / worker-runtime | `KAFKA_BOOTSTRAP_SERVERS` | `127.0.0.1:19092`（**不要用 9092**，那是容器内 listener） |
| pipeline | `PIPELINE_DB_PASSWORD` | `secrets/pipeline_db_password`（**无默认值，必填**） |
| task-control | `TASK_CONTROL_DB_PASSWORD` | `secrets/task_control_db_password` |
| task-control | `TASK_CONTROL_PIPELINE_BASE_URL` | `http://127.0.0.1:8085`（默认 `http://pipeline:8085` 在宿主机不可解析） |
| worker-runtime | `WORKER_RUNTIME_DB_PASSWORD` | `secrets/worker_runtime_db_password` |
| worker-runtime | `WORKER_OUTPUT_ROOT` | **必填**，例如 `$HOME/data/worker-output`。默认 `/var/lib/data-platform/worker-output` 在 macOS 上不可写 |
| data-service | `DATA_SERVICE_DB_PASSWORD` | `secrets/data_service_db_password` |
| gateway | `GATEWAY_IDENTITY_VERIFY_URL` | `http://127.0.0.1:8082/internal/auth/verify`（默认 `http://identity:8082/...` 不可解析） |
| gateway | `IDENTITY_GATEWAY_TOKEN` | `deploy/compose/secrets/identity_gateway_token`（48 字节，非空） |
| identity | `IDENTITY_GATEWAY_TOKEN` | **与 Gateway 必须完全一致**，否则认证全部 401 |

**可选开关（默认关闭，本地验证链路时才需要）**

| 变量 | 作用 | 何时开 |
|---|---|---|
| `PLATFORM_POC_BOOTSTRAP_ENABLED=true` | PM 登记 Dataset Read Contract；DS 登记并发布 Query Definition | 需要验证查询链路时 |
| `PLATFORM_MANIFEST_REGISTRATION_ENABLED=true` | PM 启用 Manifest 登记 + Validation + 物理输出校验 | 需要验证发布链路时 |
| `WORKER_RUNTIME_RUNNER_ENABLED=true` | 启用 Worker 领取轮询 | 需要真实领取任务时 |
| `WORKER_RUNTIME_RUNNER_LEASE_DURATION` | **无默认值**，启用 Runner 后必须提供，例如 `30s` | 同上 |
| `WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL` | **无默认值**，且必须 **小于** `lease-duration`，例如 `5s` | 同上 |
| `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED` | `true` 用 Mock，`false` 用真实 Executor。注意 `OrderWorkerExecutor` 是 `havingValue="false"`，Mock 是 `"true"`，二者互斥且**必须显式二选一** | 二选一 |
| `PLATFORM_MANIFEST_ROOT` | PM 读取 Manifest 的根目录，默认 `/var/lib/data-platform/worker-output` | 开启 manifest-registration 时必须与 `WORKER_OUTPUT_ROOT` 指向同一目录 |
| `DORIS_ENABLED` / `DORIS_JDBC_URL` / `DORIS_USERNAME` / `DORIS_PASSWORD` | PM 与 worker-runtime 的 **local Profile** 读取这四个变量 | 需要真实 Doris 时 |
| `PLATFORM_DORIS_ENABLED` / `PLATFORM_DORIS_DATASOURCE_*` | data-service **没有** local Doris 配置块，必须用这组 Spring 直接绑定名 | data-service 需要 Doris 时 |

> **`IDENTITY_GATEWAY_TOKEN` 的坑**：`gateway.auth.gateway-token` 为空时，`CallerAuthenticationClient.verify()` 直接抛 `IdentityUnavailableException`（不发起请求），Gateway 对所有 `/api/**` 返回 **503**。identity 侧同理：`identity.internal-auth.gateway-token` 为空时一律拒绝。两侧必须同值。

> **identity 无内置凭证**：`identity.api-keys` 默认为空数组。不配置凭证时，任何 `X-Api-Key` 都会被拒（401）。本地若要打通 `/api/**`，需要按 `deploy/compose/.env.example` 注释生成 SHA-256 哈希并配置。现有 `secrets/identity_api_keys.yaml` 已含两个 `enabled: true` 的 key（`local-dev-key`、`s3-test-key`），但**明文 secret 未在仓库中**，无法反推。

### 4.5 为什么不能直接“点绿三角”

| 服务 | 直接运行的结果 | 原因 |
|---|---|---|
| identity | ✅ 成功 | 无数据库、无外部连接 |
| scheduler | ✅ 成功 | 无数据库、无外部连接 |
| gateway | ✅ 成功（但 `/api/**` 返回 503） | 缺少 `IDENTITY_GATEWAY_TOKEN` 时不放行，不影响启动 |
| pipeline | ❌ **失败** | `PIPELINE_DB_PASSWORD` 无默认值且 `.env` 未提供 |
| platform-management | ❌ 失败 | `PLATFORM_MANAGEMENT_DB_PASSWORD` 无默认值 |
| ingestion | ❌ 失败 | `INGESTION_DB_PASSWORD` 无默认值 |
| task-control | ❌ 失败 | `TASK_CONTROL_DB_PASSWORD` 无默认值 |
| worker-runtime | ❌ **失败（两处）** | `WORKER_RUNTIME_DB_PASSWORD` 无默认值；`WORKER_OUTPUT_ROOT` 指向不可写路径 |
| data-service | ❌ 失败 | `DATA_SERVICE_DB_PASSWORD` 无默认值 |

---

## 5. 服务启动顺序

### 5.1 分层顺序

```
第 0 层  基础设施：MySQL(3306) → Kafka(19092) + kafka-topic-init → Nacos(8848)
第 1 层  无依赖服务：identity(8082)、scheduler(8086)
第 2 层  仅基础设施依赖：pipeline(8085)、platform-management(8083)、ingestion(8084)
第 3 层  需要 Kafka 消费/生产：task-control(8087)、worker-runtime(8088)
第 4 层  需要控制面可读：data-service(8089)
第 5 层  入口：gateway(8081)
```

### 5.2 依赖方向说明

- **启动期**只有三类硬依赖：MySQL（Flyway 迁移在启动时执行）、Nacos（注册）、可写目录（worker-runtime / data-service local / PM manifest）。
- **运行期**的 HTTP 调用（gateway→identity、task-control→pipeline、data-service→platform-management、worker-runtime→ingestion）**不阻塞启动**，被调方未就绪时只在真正发起请求时失败。
- 因此 `gateway` 可以最后启动，`data-service` 在 `platform-management` 之后启动即可。

---

## 6. IDEA Run Configuration（已生成）

### 6.1 已生成的文件与路径

九个单服务配置 + 一个 Compound 配置已写入仓库根的 `.run/` 目录：

| 文件（实际路径） | 服务 | 端口 |
|---|---|---|
| `.run/1-identity.run.xml` | identity | 8082 |
| `.run/2-platform-management.run.xml` | platform-management | 8083 |
| `.run/3-ingestion.run.xml` | ingestion | 8084 |
| `.run/4-pipeline.run.xml` | pipeline | 8085 |
| `.run/5-scheduler.run.xml` | scheduler | 8086 |
| `.run/6-task-control.run.xml` | task-control | 8087 |
| `.run/7-worker-runtime.run.xml` | worker-runtime | 8088 |
| `.run/8-data-service.run.xml` | data-service | 8089 |
| `.run/9-gateway.run.xml` | gateway | 8081 |
| `.run/ALL-services.run.xml` | 九服务 Compound | — |
| `.run/.env.local.example` | 本机密钥模板（**无真实值**，可提交） | — |
| `.run/.gitignore` | 本目录相对忽略规则 | — |
| `.run/README.md` | 一次性配置说明 | — |

文件名前缀 `1-` … `9-` 与第 5 节启动顺序一致，IDEA 按名称排序时即按推荐顺序显示。

### 6.2 九个配置的共同约定

所有九个配置逐项核对一致：

| 项 | 值 |
|---|---|
| `type` | `SpringBootApplicationConfigurationType` |
| `ALTERNATIVE_JRE_PATH` | `21` |
| `ALTERNATIVE_JRE_PATH_ENABLED` | `true` |
| `WORKING_DIRECTORY` | `$PROJECT_DIR$`（仓库根，不是模块目录） |
| `SPRING_BOOT_MAIN_CLASS` | 与各服务 `Application.java` 的实际包名一致（已逐一比对源码路径） |
| `module` | Maven artifactId（不是目录名） |
| `NACOS_SERVER_ADDR` | `127.0.0.1:8848` |
| `NACOS_DISCOVERY_ENABLED` | `true` |

`Working Directory` 用仓库根而非 `$MODULE_WORKING_DIR$`：工程内所有相对路径（如 `deploy/compose/secrets/`）都以仓库根为基准。

### 6.3 逐服务差异（仅列出与共同约定不同之处）

| 服务 | module | Active Profiles | 额外环境变量 |
|---|---|---|---|
| identity | `identity-service` | 无 | — |
| platform-management | `platform-management-service` | `local` | `TASK_CONTROL_BASE_URL=http://127.0.0.1:8087`<br>`PLATFORM_MANIFEST_ROOT=$USER_HOME$/.data-platform/manifests`<br>`PLATFORM_MANIFEST_REGISTRATION_ENABLED=false`<br>`PLATFORM_POC_BOOTSTRAP_ENABLED=false` |
| ingestion | `ingestion-service` | 无 | `KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:19092` |
| pipeline | `pipeline-service` | 无 | — |
| scheduler | `scheduler-service` | 无 | — |
| task-control | `task-control-service` | 无 | `KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:19092`<br>`TASK_CONTROL_PIPELINE_BASE_URL=http://127.0.0.1:8085` |
| worker-runtime | `worker-runtime-service` | `local` | `KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:19092`<br>`WORKER_OUTPUT_ROOT=$USER_HOME$/.data-platform/worker-output`<br>`WORKER_RUNTIME_INGESTION_BASE_URL=http://127.0.0.1:8084`<br>`WORKER_RUNTIME_RUNNER_ENABLED=false`<br>`WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED=false` |
| data-service | `data-service` | `local` | `PLATFORM_MANAGEMENT_BASE_URL=http://127.0.0.1:8083`<br>`PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT=$USER_HOME$/.data-platform/data-service`<br>`PLATFORM_POC_BOOTSTRAP_ENABLED=false` |
| gateway | `gateway-service` | 无 | `GATEWAY_IDENTITY_VERIFY_URL=http://127.0.0.1:8082/internal/auth/verify` |

`Active Profiles` 只对 `platform-management`、`worker-runtime`、`data-service` 填 `local`，因为只有这三个服务存在 `application-local.yml`。其余六个服务没有 local Profile，填了也没有对应文件。

> **注意**：`data-service` 的 module 是 `data-service`，**不是** `data-service-service`。这一点与其他八个的命名规律不同。

### 6.4 密钥注入（决策 A）

**`.run/*.run.xml` 中不包含任何密码或 Token。** 九个配置只写非敏感变量。

以下七个变量必须在启动前由本机提供，否则对应服务因占位符无默认值而**启动失败**：

| 变量 | 权威来源 | 影响服务 |
|---|---|---|
| `PLATFORM_MANAGEMENT_DB_PASSWORD` | `deploy/compose/secrets/platform_management_db_password` | platform-management |
| `INGESTION_DB_PASSWORD` | `deploy/compose/secrets/ingestion_db_password` | ingestion |
| `PIPELINE_DB_PASSWORD` | `deploy/compose/secrets/pipeline_db_password` | pipeline（**变量名见下方警告**） |
| `TASK_CONTROL_DB_PASSWORD` | `deploy/compose/secrets/task_control_db_password` | task-control |
| `WORKER_RUNTIME_DB_PASSWORD` | `deploy/compose/secrets/worker_runtime_db_password` | worker-runtime |
| `DATA_SERVICE_DB_PASSWORD` | `deploy/compose/secrets/data_service_db_password` | data-service |
| `IDENTITY_GATEWAY_TOKEN` | `deploy/compose/secrets/identity_gateway_token` | gateway + identity（必须同值） |

**推荐方案：登录 shell 环境（无插件依赖）**

> **Round 2 修正（重要）**：`pipeline` 的变量名不是 `PIPELINE_DB_PASSWORD`。`services/pipeline/src/main/resources/application.yml` 的 `spring.datasource` 块**只有 `url`、`username`、`hikari`，根本没有 `password` 键**，因此该服务实际使用 Spring Boot 的标准属性 `spring.datasource.password`，对应的环境变量是 **`SPRING_DATASOURCE_PASSWORD`**。`PIPELINE_DB_PASSWORD` 只出现在 `src/test/resources/application-test.yml`，仅对测试生效。
>
> 已用 Spring `StandardEnvironment` 实测确认：
> ```
> env PIPELINE_DB_PASSWORD        -> spring.datasource.password = null
> env SPRING_DATASOURCE_PASSWORD  -> spring.datasource.password = DUMMY
> ```
> Compose 之所以不需要这个变量，是因为它用 Docker secret 直接把 `spring.datasource.password` 以 configtree 形式挂载进容器，绕过了环境变量。**从 IDEA 启动 pipeline 时必须用 `SPRING_DATASOURCE_PASSWORD`。**

每位开发人员做一次，把变量从 `secrets/` 文件读入登录 shell：

```sh
# 追加到 ~/.zshrc（或 ~/.bash_profile）
DP_SECRETS="/Users/waynegao/Workspace/projects/learn/data-platform/deploy/compose/secrets"
export PLATFORM_MANAGEMENT_DB_PASSWORD="$(cat "$DP_SECRETS/platform_management_db_password")"
export INGESTION_DB_PASSWORD="$(cat "$DP_SECRETS/ingestion_db_password")"
export SPRING_DATASOURCE_PASSWORD="$(cat "$DP_SECRETS/pipeline_db_password")"   # 仅 pipeline 用
export TASK_CONTROL_DB_PASSWORD="$(cat "$DP_SECRETS/task_control_db_password")"
export WORKER_RUNTIME_DB_PASSWORD="$(cat "$DP_SECRETS/worker_runtime_db_password")"
export DATA_SERVICE_DB_PASSWORD="$(cat "$DP_SECRETS/data_service_db_password")"
export IDENTITY_GATEWAY_TOKEN="$(cat "$DP_SECRETS/identity_gateway_token")"
```

> 全局导出 `SPRING_DATASOURCE_PASSWORD` 会影响**所有**服务（它们都会读到这个标准属性）。本工程其余五个服务在自己的 `application.yml` 中显式声明了 `spring.datasource.password: ${XXX_DB_PASSWORD}`，占位符优先级更高，因此不会被误覆盖；但若将来新增服务未显式声明，会静默继承这个值。更稳妥的做法是把该变量只放进 pipeline 的 Run Configuration（见 6.4.1）。

然后**从终端启动 IDEA**（`/Applications/IntelliJ IDEA.app/Contents/MacOS/idea .`）使其继承环境；已运行的 IDEA 需重启。IDEA 会为 Run Configuration 继承登录 shell 的环境变量。

`secrets/` 目录已被根 `.gitignore` 的 `deploy/compose/secrets/` 规则忽略，因此这些值不会进入版本库。

**可选方案：EnvFile 插件**

若偏好文件式管理，可自行安装第三方插件 *EnvFile*，在目标配置的 `EnvFile` 字段指向 `.run/.env.local`。模板为 `.run/.env.local.example`（已提交，无真实值）。

- 该插件**不是本仓库的声明依赖**，仓库不引入、不要求安装。
- `.run/.env.local` 已被 `.run/.gitignore` 忽略。
- 未安装插件时配置仍可正常运行，只是需要走上面的 shell 方案。

**不推荐：逐个配置手工填写**

在 IDEA 的 `Environment variables` 中直接输入真实值。`.run/*.run.xml` 是共享文件，一旦填写就会进入版本库。若确有需要，请改用 `.run/local/`（已忽略）下的私有副本。

### 6.4.1 pipeline 的密码变量（Round 2 补充）

`.run/4-pipeline.run.xml` 只含非敏感变量，因此密码需另行注入。由于 pipeline 的主配置**没有** `spring.datasource.password` 键，唯一生效的方式是提供标准属性：

| 方式 | 做法 | 影响范围 |
|---|---|---|
| A（推荐） | 在 `.run/4-pipeline.run.xml` 的 `envs` 中加 `<env name="SPRING_DATASOURCE_PASSWORD" value="..."/>` | 仅 pipeline，但值会进版本库 → **禁止** |
| B（推荐） | 复制为私有配置放到 `.run/local/`（已忽略），在其中设置 `SPRING_DATASOURCE_PASSWORD` | 仅本机、仅 pipeline |
| C | 登录 shell 导出 `SPRING_DATASOURCE_PASSWORD` | 全局；其余五服务因显式占位符优先级更高而不受影响 |

无论哪种方式，都**不要**把值写进共享的 `.run/4-pipeline.run.xml`。

### 6.5 三个本地输出目录（决策 B）

**不修改任何服务的应用默认配置。** 默认值 `/var/lib/data-platform/...` 在 macOS 上不可写（`/var/lib` 属 `root:wheel`），因此由 Run Configuration 覆盖：

| 服务 | 环境变量 | 值 | 绑定来源 |
|---|---|---|---|
| Worker Runtime | `WORKER_OUTPUT_ROOT` | `$USER_HOME$/.data-platform/worker-output` | `application.yml` 显式占位符 `${WORKER_OUTPUT_ROOT:/var/lib/...}` |
| Data Service | `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` | `$USER_HOME$/.data-platform/data-service` | `application-local.yml` 中 `local-file-root` 是**字面量、无占位符**，靠 Spring relaxed binding 覆盖 |
| Platform Management | `PLATFORM_MANIFEST_ROOT` | `$USER_HOME$/.data-platform/manifests` | `application.yml` 显式占位符 `${PLATFORM_MANIFEST_ROOT:/var/lib/...}` |

> **`PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` 的绑定关系已实测确认**，不是推测。`application-local.yml` 写的是 `local-file-root: /var/lib/data-platform/worker-output`（纯字面量），但 Spring 的 `SystemEnvironmentPropertySource` 会把 `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` 映射为 `platform.data-service.local-file-root` 并**优先于** YAML。已用 Spring 7.1.0 的 `StandardEnvironment` 做最小验证：
>
> ```
> resolve(platform.data-service.local-file-root) = /home/u/.data-platform/data-service
> ```

三个目录在服务启动时由 `Files.createDirectories` 自动创建，无需手工 `mkdir`。

**三者是相互独立的目录**，语义不同：

- Worker 往 `worker-output` 写输出与 Manifest；
- Data Service 从 `data-service` 读物理输出（仅 `local` Profile 的 `LOCAL_FILE` reader）；
- Platform Management 从 `manifests` 读 Manifest（仅在 `PLATFORM_MANIFEST_REGISTRATION_ENABLED=true` 时装配）。

只有做真实端到端联调时，才需要把 Worker 输出目录与 Data Service 读取目录、PM 的 Manifest 根目录**指向同一位置**。本轮按决策保持三者独立，因此端到端联调前需临时统一（见 9.1）。

### 6.6 网络地址（决策 C）

宿主机启动时，两个默认指向 Docker 服务名的地址必须改为本机：

| 变量 | 默认值（Docker 内） | Run Configuration 值 | 依据 |
|---|---|---|---|
| `GATEWAY_IDENTITY_VERIFY_URL` | `http://identity:8082/internal/auth/verify` | `http://127.0.0.1:8082/internal/auth/verify` | identity 端口 `8082`，路径取自 `CallerAuthentication.INTERNAL_VERIFY_PATH` |
| `TASK_CONTROL_PIPELINE_BASE_URL` | `http://pipeline:8085` | `http://127.0.0.1:8085` | pipeline 端口 `8085` |

另有三个服务间地址的默认值**已经是** `127.0.0.1`，无需覆盖，但仍显式写出以避免歧义：

- `TASK_CONTROL_BASE_URL`（PM → Task Control）：`http://127.0.0.1:8087`
- `PLATFORM_MANAGEMENT_BASE_URL`（DS → PM）：`http://127.0.0.1:8083`
- `WORKER_RUNTIME_INGESTION_BASE_URL`（Worker → Ingestion）：`http://127.0.0.1:8084`

`KAFKA_BOOTSTRAP_SERVERS` 必须是 `127.0.0.1:19092`（EXTERNAL listener），**不能用 `9092`**——那是容器内 listener。

### 6.7 Doris（决策 D）

`data-service` 的 `local` Profile 把 `storage-profiles` 覆盖为**仅** `LOCAL_FILE`：

```yaml
platform:
  data-service:
    storage-profiles:
      - storage-engine: LOCAL_FILE
        storage-profile-id: local-worker-output-v1
```

而 `DorisPhysicalReader`、`DorisOdsOrderPhysicalReader`、`DorisOdsPaymentPhysicalReader` 三个 Bean 由 `@ConditionalOnProperty(prefix="platform.doris", name="enabled", havingValue="true")` 控制。`PhysicalReaderRegistry` 会双向强校验：声明了但无 Reader → 启动失败；Reader 存在但未声明 → 启动失败。

因此本轮配置**不设置** `PLATFORM_DORIS_ENABLED`，也不修改 `storage-profiles`。九服务在无 Doris 的前提下可正常启动（Doris 只在真正查询 Doris 数据集时才需要）。

`platform-management` 与 `worker-runtime` 的 `local` Profile 同样把 `platform.doris.enabled` 默认设为 `false`，本轮配置也未覆盖，行为一致。

### 6.8 导入与 Compound 使用

**导入**：`.run/*.run.xml` 放在仓库根的 `.run/` 目录，IDEA 会在 Maven 导入后**自动识别**，无需手工操作。若未出现，`File → Reload All from Disk` 或重启 IDEA。

**运行单个服务**：右上角配置下拉框选择 `1-identity` 等，点绿色三角。九个配置互不依赖，可单独运行。

**运行九服务**：选择 `ALL-services`，点绿色三角。

**Compound 的边界（重要）**：

- `ALL-services` 会**并行**启动九个成员，IDEA **不保证顺序**，也**不等待**前一个服务就绪。
- 它**不是依赖编排器**。第 5 节的分层顺序是“推荐的启动次序”，不是 Compound 能保证的。
- 由于运行期 HTTP 调用不阻塞启动（见 5.2），并行启动在大多数情况下可用；但首次启动时 Flyway 迁移与 Nacos 注册会并发，日志交错属正常。
- 基础设施（MySQL / Kafka / Nacos）**不在** Compound 内，必须先按第 3 节单独启动。
- 若需要严格顺序，请按编号逐个启动，或使用外部编排。

### 6.9 JDK 21 的注册（必要前置）

九个配置都写了 `ALTERNATIVE_JRE_PATH=21`。**本机 IDEA 当前只注册了 `17` 和 `temurin-25`，没有名为 `21` 的 SDK**，因此首次运行会报找不到 JDK。

一次性处理：`File → Project Structure → SDKs → +  → Add JDK`，选择

```
/Users/waynegao/.sdkman/candidates/java/21.0.13.1+2-tem
```

并把 SDK 名称设为 **`21`**（与配置中的值逐字一致）。之后建议同时把 `Project SDK` 从当前的 `temurin-25` 改为 `21`，使 IDE 与工程基线（`maven.compiler.release=21`）一致。

### 6.10 落盘与 Git 影响

`.run/` 未被根 `.gitignore` 忽略，因此共享配置会被 Git 跟踪。为避免把个人密钥带进版本库，已做两层防护：

1. **根 `.gitignore`** 增加例外 `!.run/.env.local.example`，使模板可提交（否则会被既有的 `.env.*` 规则误伤）。
2. **`.run/.gitignore`** 使用相对本目录的规则忽略：
   - `.env.local`（个人密钥文件）
   - `local/`（个人私有配置目录）

已用 `git check-ignore` 逐项验证（结果见第 12 节）。

---

## 7. 端口清单

| 端口 | 服务 / 组件 | 绑定 | 来源 |
|---|---|---|---|
| 3306 | MySQL | `127.0.0.1` | `compose.infrastructure.yaml` |
| 8081 | gateway | 全接口 | `${SERVER_PORT:8081}` |
| 8082 | identity | 全接口 | `${SERVER_PORT:8082}` |
| 8083 | platform-management | 全接口 | `${SERVER_PORT:8083}` |
| 8084 | ingestion | 全接口 | `${SERVER_PORT:8084}` |
| 8085 | pipeline | 全接口 | `${SERVER_PORT:8085}` |
| 8086 | scheduler | 全接口 | `${SERVER_PORT:8086}` |
| 8087 | task-control | 全接口 | `${SERVER_PORT:8087}` |
| 8088 | worker-runtime | 全接口 | `${SERVER_PORT:8088}` |
| 8089 | data-service | 全接口 | `${SERVER_PORT:8089}` |
| 8848 | Nacos | `127.0.0.1` | `compose.yaml` |
| 9030 | Doris FE（MySQL 协议） | `127.0.0.1`（本机 Compose）或 `192.168.0.198` | `compose.doris-poc.yaml` |
| 19092 | Kafka EXTERNAL listener | `127.0.0.1` | `compose.infrastructure.yaml` |
| 8030 / 8040 | Doris FE HTTP / BE | `127.0.0.1` | `compose.doris-poc.yaml` |
| 9092 / 9093 | Kafka PLAINTEXT / CONTROLLER | **仅容器网络** | `compose.infrastructure.yaml` |

> `Dockerfile.service` 中的 `EXPOSE 8080` 只是镜像元数据，实际监听 8081–8089。

---

## 8. 服务健康检查方法

### 8.1 Actuator 端点（九个服务一致）

`management.endpoints.web.exposure.include: health,info`，且 `management.endpoint.health.probes.enabled: true`，因此每个服务有三个可用端点：

| 端点 | 语义 |
|---|---|
| `/actuator/health` | 聚合状态 |
| `/actuator/health/liveness` | 进程存活 |
| `/actuator/health/readiness` | 就绪（含 DB 检查，因为 JDBC 是 `health` 的 contributor） |
| `/actuator/info` | 服务名与版本 |

一键检查：

```bash
for p in 8081 8082 8083 8084 8085 8086 8087 8088 8089; do
  printf "%s " "$p"
  curl -s --max-time 3 "http://127.0.0.1:$p/actuator/health" -w " http=%{http_code}\n"
done
```

期望九个都是 `{"status":"UP"} http=200`。**不要经过本机 HTTP 代理**，直接请求 `127.0.0.1`。

### 8.2 注意事项

- `readiness` 在 MySQL 不可达时会变 `DOWN`，这是预期行为，可用于判断 Flyway/连接池是否真的连上了。
- `gateway` 的 `/actuator/**` **不经过**认证过滤器（`CallerAuthenticationFilter.shouldNotFilter` 只放行 `/api/` 前缀以外的路径），因此无需 `X-Api-Key`。
- `gateway` 的 `/actuator/**` 也**不会**被转发到下游：`application.yml` 的 routes 表中没有 `/actuator`。
- `management.info.env.enabled: false`，`/actuator/info` 只返回 `info.service.*` 静态值。

### 8.3 Nacos 注册校验

```bash
curl -s "http://127.0.0.1:8848/nacos/v1/ns/service/list?pageNo=1&pageSize=20"
# 期望 count=9，doms 含九个服务名
curl -s "http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName=gateway"
# 期望 hosts 中有一个 healthy=true 的实例，ip 为本机局域网 IP，port 8081
```

> 核查时 Nacos 中已有九个服务注册，实例 IP 形如 `172.18.0.10`（Docker 网段）——那是**容器实例**。IDEA 启动的服务会注册为宿主机 IP，同名服务会出现两个实例，`lb://` 轮询可能打到容器上。本地调试建议先停容器，或把 `NACOS_NAMESPACE` 设为独立命名空间隔离。

---

## 9. 完整业务链路验证步骤

以下步骤对应仓库当前已实现的能力。每一步都给出**真实存在的接口**（核查自 Controller 的 `@RequestMapping`），不含推测。

### 9.1 前置：打开必要开关

`.run/` 中的九个配置默认把链路开关设为 `false`（只保证服务能启动，不做端到端）。要走完整链路，需**临时覆盖**以下值：

| 服务 | 开关 | 默认（已生成） | 端到端所需 |
|---|---|---|---|
| platform-management | `PLATFORM_POC_BOOTSTRAP_ENABLED` | `false` | `true`（登记 Dataset Read Contract） |
| platform-management | `PLATFORM_MANIFEST_REGISTRATION_ENABLED` | `false` | `true`（启用 Manifest 登记与 Validation） |
| data-service | `PLATFORM_POC_BOOTSTRAP_ENABLED` | `false` | `true`（登记并发布 Query Definition） |
| worker-runtime | `WORKER_RUNTIME_RUNNER_ENABLED` | `false` | `true` |
| worker-runtime | `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED` | `false` | `true`（先用 Mock 打通） |
| worker-runtime | `WORKER_RUNTIME_RUNNER_LEASE_DURATION` | **未设置** | `30s` |
| worker-runtime | `WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL` | **未设置** | `5s` |

> `WORKER_RUNTIME_RUNNER_LEASE_DURATION` 与 `HEARTBEAT_INTERVAL` 在 `application.yml` 中**没有默认值**（`${...:}` 为空）。启用 Runner 后若不提供，`WorkerExecutionPollingLoop` 构造期抛 `RUNNER_LEASE_DURATION_INVALID`，服务启动失败。两者必须同时设置，且 `heartbeat-interval < lease-duration`。

**目录需要临时统一**：6.5 生成的三个配置把输出目录设为三个**独立**目录（按决策 B）。但端到端联调要求 Worker 写出的物理对象能被 PM 校验、被 DS 读取，因此联调前需把三者改为同一目录，例如：

| 服务 | 变量 | 联调值 |
|---|---|---|
| worker-runtime | `WORKER_OUTPUT_ROOT` | `$USER_HOME$/.data-platform/e2e` |
| data-service | `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` | `$USER_HOME$/.data-platform/e2e` |
| platform-management | `PLATFORM_MANIFEST_ROOT` | `$USER_HOME$/.data-platform/e2e` |

建议用 IDEA 的 `Copy Configuration` 复制出 `7-worker-runtime-e2e` 等私有副本（或放在已忽略的 `.run/local/`），不要直接改动共享配置。

### 9.2 步骤

**① 校验 bootstrap 生效**

```bash
# PM：期望日志出现 "Published POC Dataset Read Contract bootstrap completed"
# DS：期望日志出现 "Published Query Definition bootstrap completed"
```

数据库中应有已发布记录（核查时已存在，说明曾跑通）：

```sql
-- data_service_db
SELECT dataset_id, query_id, query_version, status FROM query_definition_version;
-- 实测：dataset.poc.ods-orders/ods-orders.search/{v1,v2}、
--       dataset.poc.ods-orders-v2/ods-orders-v2.search/v1、
--       dataset.poc.orders/orders.search/{v1,v2,v3}，全部 PUBLISHED

-- platform_management_db
SELECT * FROM dataset_published_pointer;
-- 实测含 dataset.poc.ods-orders、dataset.poc.ods-orders-v2、dataset.poc.orders
```

**② 通过 Gateway 提交事件（验证鉴权 + 路由 + Ingestion）**

```bash
curl -i -X POST "http://127.0.0.1:8081/api/ingestion/events/ORDER" \
  -H "X-Api-Key: <keyId>.<secret>" \
  -H "X-Source-Id: <sourceId>" \
  -H "X-Source-Instance-Id: local-1" \
  -H "X-Source-Event-Id: $(uuidgen)" \
  -H "X-Occurred-At: $(date -u +%Y-%m-%dT%H:%M:%SZ)" \
  -H "Content-Type: application/json" \
  --data @<payload.json>
```

期望 `202 Accepted`（重复投递为 `200 OK`）。

- 无 `X-Api-Key` → `401`
- `IDENTITY_GATEWAY_TOKEN` 为空 → `503`
- `task-control.ingestion.routes` 未配置该 `sourceId` → 事件被消费但 `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED`

**③ 确认 Task Control 建任务**

```bash
# 直接打 Task Control 内部接口（不经 Gateway）
curl -s -X POST "http://127.0.0.1:8087/internal/tasks" \
  -H "Content-Type: application/json" \
  -d '{"taskType":"PIPELINE_EXECUTION","pipelineId":"<uuid>","pipelineVersion":"v1",
       "inputRefs":[...],"correlationId":"local-verify"}'
# 期望 201 + TaskAssignment
```

**④ 确认 Worker 领取并执行**

`WORKER_RUNTIME_RUNNER_ENABLED=true` 时，`WorkerExecutionPollingLoop` 会按 `poll-delay` 轮询。期望日志 `Worker Runner polling started`，随后输出写入 `WORKER_OUTPUT_ROOT`。

`taskType` 必须与已注册 Executor 精确匹配：

| Executor | taskType | 生效条件 |
|---|---|---|
| `MockWorkerExecutor` | `PIPELINE_EXECUTION` | `worker-runtime.executor.mock.enabled=true` |
| `OrderWorkerExecutor` | `PIPELINE_EXECUTION` | `worker-runtime.executor.mock.enabled=false` |
| `PaymentObservationExecutor` | `PAYMENT_OBSERVATION` | `worker-runtime.executor.payment-observation.enabled=true` |

> `MockWorkerExecutor` 与 `OrderWorkerExecutor` **同为 `PIPELINE_EXECUTION` 且互斥**（`true` / `false`），因此不会出现重复 taskType 的启动失败。

**⑤ 取 Accepted Result**

```bash
curl -s "http://127.0.0.1:8087/internal/tasks/{taskId}/attempts/{attemptId}/accepted-result?fencingToken=<n>&eventId=<id>"
```

**⑥ 创建 Write Intent 并登记 Manifest**

```bash
# 6.1 创建 Write Intent
curl -s -X POST "http://127.0.0.1:8083/internal/write-intents" \
  -H "Content-Type: application/json" -d @write-intent.json

# 6.2 登记 Manifest（需 PLATFORM_MANIFEST_REGISTRATION_ENABLED=true）
curl -s -X POST "http://127.0.0.1:8083/internal/write-intents/{writeIntentId}/manifest" \
  -H "Content-Type: application/json" -d @manifest-registration.json
```

Manifest 的 SHA-256 必须由**服务端**对原始文件计算后比对，不能由客户端伪造。`localmanifest://` 引用要求 PM 的 `PLATFORM_MANIFEST_ROOT` 与 Worker 的 `WORKER_OUTPUT_ROOT` 指向同一目录。

**⑦ 发布并验证 Published Pointer**

```bash
curl -s -X POST "http://127.0.0.1:8083/internal/write-intents/{writeIntentId}/prepare-publication"
curl -s -X POST "http://127.0.0.1:8083/internal/publications/{publicationId}/publish"
curl -s "http://127.0.0.1:8083/internal/datasets/{datasetId}/published-version"
```

**⑧ 经 Gateway 执行查询（验证端到端读）**

```bash
curl -s -X POST \
  "http://127.0.0.1:8081/api/datasets/dataset.poc.orders/queries/orders.search/versions/v3/execute" \
  -H "X-Api-Key: <keyId>.<secret>" \
  -H "Content-Type: application/json" \
  -d '{"pageSize":10}'
```

Gateway 会 RewritePath 到 `/internal/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute`。Data Service 依次解析 Published Pointer（PM）→ Read Contract（PM）→ Physical Reader（LOCAL_FILE）。

**⑨ 也可直接验证 Data Service 读取解析**

```bash
curl -s "http://127.0.0.1:8089/internal/datasets/dataset.poc.orders/read-resolution"
curl -s "http://127.0.0.1:8089/internal/datasets/dataset.poc.orders/resolved-read-context"
```

### 9.3 已验证 vs 未验证

| 项 | 状态 |
|---|---|
| 上述链路在 CI 中跑通（含 Nacos 认证） | **已由仓库记录证实**（`docs/development/02-engineering-skeleton.md` 第 9 节，Build #734） |
| 上述链路在 IDEA 本地九进程模式下跑通 | **NOT VERIFIED**。本轮为只读核查，未启动任何服务 |
| 真实 Doris 读写 | **NOT VERIFIED**。`192.168.0.198:9030` 核查时不可达 |
| `PIPELINE_DB_PASSWORD` 缺失下的 Compose 全量启动 | **不可行**，变量插值即失败 |

---

## 10. 常见启动故障排查

| 现象 | 根因 | 处理 |
|---|---|---|
| `Port 8081 was already in use` | 九服务 Compose 容器仍占用 8081–8089 | `lsof -nP -iTCP:8081-8089 -sTCP:LISTEN` 确认后停容器 |
| `Could not resolve placeholder 'PIPELINE_DB_PASSWORD'` | `pipeline` 该占位符无默认值 | 在 Run Configuration 中设置该变量 |
| `Could not resolve placeholder 'XXX_DB_PASSWORD'` | 五个服务的数据源密码无默认值 | 从 `deploy/compose/secrets/*_db_password` 取值填入 |
| `Cannot initialize Worker output root` | `/var/lib/data-platform/worker-output` 在 macOS 上不可写 | 设 `WORKER_OUTPUT_ROOT=$HOME/data/worker-output` |
| `Cannot initialize local-file query root` | data-service `local` Profile 的 `local-file-root` 指向不可写路径 | 加 VM 参数 `-Dplatform.data-service.local-file-root=$HOME/data/worker-output` |
| `Cannot initialize local Manifest root directory` | PM 的 `PLATFORM_MANIFEST_ROOT` 不可写 | 设为可写目录，且与 Worker 输出目录一致 |
| `No PhysicalReader is registered for configured Storage Profile` | `storage-profiles` 声明了但没有对应 Reader Bean | 检查 `platform.doris.enabled` 与 `local-file-reader-enabled` 是否与声明匹配 |
| `PhysicalReader is registered for an undeclared Storage Profile` | **data-service 的 `local` Profile 只声明 `LOCAL_FILE`，但又开了 Doris** | 要么关 Doris，要么用 `SPRING_APPLICATION_JSON` 把三个 Doris profile 一并声明（参见 `compose.doris-poc.override.yaml`） |
| `RUNNER_LEASE_DURATION_INVALID` / `RUNNER_CONFIGURATION_INVALID` | 启用 Runner 但 `lease-duration` / `heartbeat-interval` 为空，或 heartbeat ≥ lease | 两者都显式设置，且 `heartbeat < lease` |
| `INVALID_RUNNER_LEASE_CONFIGURATION` | 同上，来自 `WorkerExecutionRunner` 的二次校验 | 同上 |
| `RUNNER_TARGET_ATTEMPT_REQUIRES_TASK` | 只设了 `target-attempt-id` | 同时设 `target-task-id` |
| Gateway 对所有 `/api/**` 返回 503 | `gateway.auth.gateway-token` 为空 → 不发起认证调用 | 设 `IDENTITY_GATEWAY_TOKEN`，并与 identity 同值 |
| Gateway 返回 401 但 key 看起来正确 | identity 的 `api-keys` 为空，或哈希不匹配 | 按 `.env.example` 用 SHA-256 重新生成；确认 `enabled: true` 且未过期 |
| Nacos 注册失败 / 启动卡住 | `NACOS_SERVER_ADDR` 不可达 | 确认 8848 可连；或 `NACOS_DISCOVERY_ENABLED=false` 离线启动 |
| `lb://` 路由打到容器而非本地进程 | Nacos 中同名服务同时存在容器实例与宿主实例 | 停容器，或使用独立 `NACOS_NAMESPACE` |
| Kafka 消费不到消息 | 用了 `9092`（容器内 listener） | 宿主机必须用 `127.0.0.1:19092` |
| Kafka `UNKNOWN_TOPIC_OR_PARTITION` | `KAFKA_AUTO_CREATE_TOPICS_ENABLE=false`，Topic 未建 | 启动 `kafka-topic-init` 一次性任务 |
| Flyway `Validate failed: Detected applied migration not resolved locally` | 本地库版本高于当前分支的 migration | 切回对应分支，或使用独立 test 库；**不要 clean** |
| `Name for argument of type [java.lang.String] not specified` | 编译时缺 `-parameters` | 确认 Maven 编译参数为 `parameters=true`（根 POM 已配） |
| IDEA 运行报 `Unsupported class file major version` | Project SDK 为 25 但运行环境不一致 | 统一为 21（见 1.3） |
| `docker compose` 报 `required variable PIPELINE_DB_PASSWORD is missing` | `deploy/compose/.env` 缺该键（仅 `secrets/` 里有文件） | 在 `.env` 中补 `PIPELINE_DB_PASSWORD`（本轮未修改） |

---

## 11. 未解决的环境依赖

以下事项**本轮无法解决**，需要决策或额外准备：

1. **`/var/lib/data-platform/worker-output` 在 macOS 上不可写**。这是 Unix 目录权限，不是工程缺陷，但意味着 worker-runtime、data-service（local）、PM（manifest-registration）三个服务的默认路径**在本机全部不可用**，必须用环境变量覆盖。是否要把默认值改成 `${user.home}` 下路径，属于配置变更，需单独评审。
2. **`deploy/compose/.env` 缺 `PIPELINE_DB_PASSWORD`**。Compose 全量启动当前直接失败。补齐前，`docs/development/business-extension-guide.md` §11.5 的“一键启动”命令不可用。
3. **`pipeline` 的 `application.yml` 缺 `password` 默认值**，与其他五个服务的写法不一致（其他五个都是 `${XXX_DB_PASSWORD}` 无默认值，但 pipeline 连 `username` 有默认而 `password` 没有，且测试配置 `application-test.yml` 里用的变量名是 `PIPELINE_DB_PASSWORD`）。是否统一，需评审。
4. **Doris 不可达**：`192.168.0.198:9030` 与 `127.0.0.1:9030` 均未监听。所有 Doris 相关 Reader/Writer/IT 无法本地验证。
5. **IDEA Project SDK 为 25，与基线 21 不一致**。影响本地运行与 CI 的一致性。
6. **`identity.api-keys` 无可用明文**。`secrets/identity_api_keys.yaml` 只存哈希，无法反推 secret，因此 `/api/**` 全链路在本地需要重新生成一组凭证。
7. **`IDENTITY_GATEWAY_TOKEN` 的注入方式未定**：写进 `.run.xml` 会提交明文，不写则需 IDE 插件或登录 shell 环境。需要你选择。

---

## 12. 本轮实际检查的文件

### 构建与工程
- `pom.xml`、`services/*/pom.xml`（九个）、`platform-observability-starter/pom.xml`
- `.mvn/wrapper/maven-wrapper.properties`、`mvnw`（执行 `-v`）
- `.idea/misc.xml`、`.idea/compiler.xml`、`.idea/workspace.xml`（只读 RunManager 段）
- `.gitignore`

### 各服务配置与启动类
- `services/{gateway,identity,scheduler}/src/main/resources/application.yml`
- `services/{platform-management,worker-runtime}/src/main/resources/application{,-dev,-local,-prod,-test}.yml`
- `services/{ingestion,pipeline,task-control}/src/main/resources/application.yml`
- `services/data-service/src/main/resources/application{,-local}.yml`
- `services/*/src/test/resources/application-test.yml`（六个）
- `services/*/src/main/java/com/mtx/dataplatform/*/Application.java`（九个）
- 关键条件装配类：`WorkerExecutionPollingLoop`、`LocalWorkerOutputWriter`、`LocalFilePhysicalReader`、`LocalFileOutputManifestStore`、`LocalFilePhysicalOutputVerifier`、`PhysicalReaderRegistry`、`DorisDataSourceConfiguration`（DS/PM/Worker 各一）、`DorisProperties`、`ApiKeyCredentialRepository(Initializer)`、`CallerAuthenticationClient`、`CallerAuthenticationFilter`、`IngestionSourceRouteValidator`、`QueryDefinitionBootstrapConfiguration`、`DatasetReadContractBootstrapConfiguration`
- 全部 Controller 的 `@RequestMapping` / `@(Get|Post|Put)Mapping`

### 部署与文档
- `deploy/compose/compose.yaml`、`compose.infrastructure.yaml`、`compose.doris-poc.yaml`、`compose.doris-poc.override.yaml`、`compose.local.override.yaml`、`compose.worker-target.override.yaml`
- `deploy/compose/.env`、`.env.example`、`deploy/environments/.env.local(.example)`
- `deploy/compose/mysql/init/01-create-databases.sh`、`deploy/compose/mysql/upgrade/*.sh`（四个）
- `deploy/compose/secrets/*`（只检查文件存在性与字节数，`identity_api_keys.yaml` 的 `secret-hash` 已脱敏）
- `deploy/poc/README.md`
- `README.md`、`AGENTS.md`、`docs/README.md`、`docs/development/02-engineering-skeleton.md`、`docs/development/business-extension-guide.md`（§11）、`docs/investigation/round-01/U03-platform-management-mysql-local-verification.md`
- `.github/workflows/ci.yml`（只 grep 环境变量用法）
- `platform-contracts` 中 `PocReadModel` / `OdsOrderPocReadModel` / `OdsOrderV2PocReadModel` / `OdsPaymentPocReadModel` / `OdsOrderPocRow` / `OdsPaymentPocRow` / `CallerAuthentication`

### 只读运行态探测（未启动/停止任何服务）
- `lsof -nP -iTCP -sTCP:LISTEN`（确认 8081–8089 被 Docker 占用）
- `nc -z` 探测 3306 / 19092 / 8848 / 9030 / `192.168.0.198:9030`
- `curl` Nacos readiness 与 service list；`curl` 8081/8089 `/actuator/health`（均 200）
- `mysql` 只读查询：`information_schema` 库表计数、`query_definition_version`、`dataset_published_pointer`；六个应用账号 `SELECT 1` 连通性
- `git rev-parse` / `git status --porcelain -uall`（干净）/ `git check-ignore`

---

## 13. Round 1 落地记录与验收

### 13.1 本轮新增与修改的文件

| 文件 | 类型 | 说明 |
|---|---|---|
| `.run/1-identity.run.xml` … `.run/9-gateway.run.xml` | 新增（9） | 九个单服务 Spring Boot 配置 |
| `.run/ALL-services.run.xml` | 新增 | 九服务 Compound 配置 |
| `.run/.gitignore` | 新增 | 本目录相对忽略规则 |
| `.run/.env.local.example` | 新增 | 本机密钥模板，无真实值 |
| `.run/README.md` | 新增 | 一次性配置说明 |
| `.gitignore` | 修改 | 新增 `!.run/.env.local.example` 例外（+2 行） |
| `docs/development/idea-local-startup-guide.md` | 修改 | 第 0、6、9.1、13 节改为落地后的实际内容 |
| `docs/README.md` | 修改 | 上一轮已登记本文档索引（本轮未再改） |

**未改动**：任何 `services/**` 源码与 `application*.yml`、`deploy/**`（Compose、secrets、脚本）、数据库。

### 13.2 验收结果

| 验收项 | 方法 | 结果 |
|---|---|---|
| XML 格式 | 逐个 `xml.etree.ElementTree.parse` 十个 `.run.xml` | **PASS**，10/10 解析成功 |
| 模块名 | 比对 `configuration/module/@name` 与 `pom.xml` artifactId | **PASS**，9/9 一致 |
| 启动类 | 比对 `SPRING_BOOT_MAIN_CLASS` 与源码文件路径 | **PASS**，9/9 文件存在且包名一致 |
| 端口 | 比对 `SERVER_PORT` 与 `application.yml` 默认值 | **PASS**，9/9 一致（8081–8089） |
| Profile | 比对 `ACTIVE_PROFILES` 与该服务是否存在 `application-local.yml` | **PASS**，仅 PM/Worker/DS 为 `local` |
| JDK | 检查 `ALTERNATIVE_JRE_PATH=21` 且 `ENABLED=true` | **PASS**，9/9 |
| Working Directory | 检查 `WORKING_DIRECTORY=$PROJECT_DIR$` | **PASS**，9/9 |
| 敏感值扫描 | 用 16 个真实密钥值（6 个 DB 密码 + `.env` 6 项 + gateway token + 2 个 API Key 哈希）逐字扫描 `.run/` 与本文档 | **PASS**，0 命中 |
| 敏感变量赋字面值 | 正则扫描 `name="*(PASSWORD\|TOKEN\|SECRET\|API_KEY)*"` 且值非空 | **PASS**，`.run/` 中不存在此类变量 |
| `.gitignore` 规则 | 对 14 条路径逐个 `git check-ignore` | **PASS**，见 13.3 |

### 13.3 `.gitignore` 验证矩阵

| 路径 | 期望 | 实测 |
|---|---|---|
| `.run/1-identity.run.xml` … `.run/9-gateway.run.xml` | 可跟踪 | TRACKABLE |
| `.run/ALL-services.run.xml` | 可跟踪 | TRACKABLE |
| `.run/.gitignore` | 可跟踪 | TRACKABLE |
| `.run/README.md` | 可跟踪 | TRACKABLE |
| `.run/.env.local.example` | 可跟踪 | TRACKABLE（靠根 `.gitignore` 的 `!` 例外） |
| `.run/.env.local` | 忽略 | IGNORED |
| `.run/local/**` | 忽略 | IGNORED |

> 注意：根 `.gitignore` 的 `.env.*` 规则会连带忽略 `.run/.env.local.example`，必须靠新增的 `!.run/.env.local.example` 例外才能提交。该例外已验证生效。

### 13.4 尚未验证的事项

以下均为**未执行**，不得视为通过：

1. **九服务未实际启动**。本轮不启动服务，因此“配置可启动”只是静态推断，不是运行结果。
2. **IDEA 未加载过这些配置**。XML 结构按 IDEA 的 `ProjectRunConfigurationManager` 格式编写并通过 XML 校验，但未在 IDEA 中实际导入运行。
3. **`ALTERNATIVE_JRE_PATH=21` 尚未可用**。本机 IDEA 只注册了 `17` 与 `temurin-25`，需先按 6.9 注册名为 `21` 的 SDK，否则首次运行报找不到 JDK。
4. **`$USER_HOME$` 宏未被 IDEA 解析验证**。该宏是 IDEA 支持的路径变量，但本轮未在运行期确认其展开结果。
5. **环境变量注入链路未端到端验证**。登录 shell → IDEA 继承 → 子进程可见，这条链路未实测。
6. **`.run/.env.local.example` 未被 Git 实际暂存**。仅用 `git check-ignore` 与 `git add -n` 验证了可跟踪性，未执行 `git add`。
7. **端到端业务链路未验证**（依赖服务启动，本轮不做）。
8. **Doris 相关能力未验证**（本轮按决策 D 不启用）。

---

## 14. Round 2 环境预检结果

> 本轮只做环境检查、目录准备与文档同步。**未启动任何应用服务，未停止/重启/删除任何容器，未连接或修改数据库，未提交。**
> 基线：`feature/data-service-doris-reader` @ `2aa516ec0e8f06a0f0f938838d53dcce16b48ce2`。

### 14.1 R2-01 JDK 21：安装 PASS，IDEA 注册 **FAIL**

| 检查项 | 预期 | 实测 | 结论 |
|---|---|---|---|
| JDK 安装路径 | `~/.sdkman/candidates/java/21.0.13.1+2-tem` | 存在 | **PASS** |
| Java 版本 | `21.0.13.1` | `openjdk 21.0.13.1` / `Temurin-21.0.13.1+2` | **PASS** |
| Shell 实际使用 | 21 | `java -version` = 21.0.13.1（SDKMAN `current` 指向 21） | **PASS** |
| IDEA 注册名为 `21` 的 SDK | 存在 | **不存在** | **FAIL** |
| IDEA 已注册的 SDK | — | `17`、`temurin-25`、`temurin-25 (2)` | — |
| Project SDK | `21` | `temurin-25`（`languageLevel=JDK_25`） | **不符** |
| Run Configuration JDK 引用 | `21` | 九个配置均为 `ALTERNATIVE_JRE_PATH=21` | 配置正确，但**目标 SDK 缺失** |

**结论**：JDK 21 已安装且 shell 默认使用，但 IDEA **没有注册名为 `21` 的 SDK**。九配置引用 `21` 会解析失败。

**需用户在 IDEA 界面执行（本轮未擅自修改 IDE 全局配置）**：

1. `File → Project Structure → SDKs → +  → Add JDK…`
2. 选择 `/Users/waynegao/.sdkman/candidates/java/21.0.13.1+2-tem`
3. 把 SDK 名称改为 **`21`**（必须逐字一致，配置用的是这个名字）
4. 建议同时把 `Project` 页的 `SDK` 从 `temurin-25` 改为 `21`，`Language level` 改为 `21`

### 14.2 R2-02 Run Configuration 导入：XML 层 PASS，**IDEA 导入待用户确认**

| 检查项 | 结果 |
|---|---|
| `.run/` 文件数量 | 9 个 SpringBoot + 1 个 Compound + `.gitignore` + `.env.local.example` + `README.md` |
| XML 可解析 | **PASS**，10/10 |
| `type` 正确 | **PASS**（9 个 `SpringBootApplicationConfigurationType`，1 个 `CompoundRunConfigurationType`） |
| module 与 `pom.xml` artifactId 一致 | **PASS**，9/9（含 `data-service` 未被误写为 `data-service-service`） |
| 启动类与源码一致 | **PASS**，9/9 |
| Working Directory | **PASS**，9/9 = `$PROJECT_DIR$` |
| JDK 引用 | 9/9 = `21`（但 SDK 未注册，见 14.1） |
| Profile | **PASS**：仅 PM / Worker / DS 为 `local`，其余留空 |
| 端口 | **PASS**：8081–8089 与各 `application.yml` 默认值一致 |
| Compound 成员数 | **PASS**，9 个，名称与九个单服务配置逐一对应 |

**IDEA 是否已实际加载：待用户在 IDEA 界面确认。** 证据如下，均为间接证据，不能等同于导入验证：

- IDEA 进程在运行（PID 19922，启动于 8:28 AM）。
- `.idea/workspace.xml` 的 `RunManager` 段仍只有旧的 9 条 `Application` / `Application (1..8)` 自动生成配置，**没有** `1-identity` … `9-gateway` 或 `ALL-services`。
- `workspace.xml` mtime 为 `10:42`，早于 `.run/` 文件的 `10:46`。
- IDEA 日志目录中搜索不到这些配置名。

推断：IDEA 是在 `.run/` 生成**之前**启动的，尚未扫描到新配置。需要 `File → Reload All from Disk` 或重启 IDEA，之后确认配置下拉框出现这 10 项。

> **明确标记**：XML 格式检查 ≠ IDEA 导入验证。本项状态为 **待用户在 IDEA 界面确认**。

### 14.3 R2-03 IDEA 宏展开：静态推断 PASS，**运行时展开待验证**

| 宏 | 静态解析值 | 依据 |
|---|---|---|
| `$PROJECT_DIR$` | `/Users/waynegao/Workspace/projects/learn/data-platform` | 仓库根（含根 `pom.xml`） |
| `$USER_HOME$` | `/Users/waynegao` | `$HOME` |

三个输出目录的静态展开结果：

```
$USER_HOME$/.data-platform/worker-output  ->  /Users/waynegao/.data-platform/worker-output
$USER_HOME$/.data-platform/data-service   ->  /Users/waynegao/.data-platform/data-service
$USER_HOME$/.data-platform/manifests      ->  /Users/waynegao/.data-platform/manifests
```

两个宏都是 IDEA 内置的路径变量，静态解析结果如上。但**宏在运行期的实际展开未验证**（需启动服务或查看运行日志）。

**用户手动验证步骤**（不启动服务）：

1. IDEA 中打开 `Run → Edit Configurations…`，选中 `7-worker-runtime`。
2. 展开 `Environment variables`，观察 `WORKER_OUTPUT_ROOT` 是否显示为展开后的绝对路径；或在 `Working directory` 字段右侧确认显示的是仓库根绝对路径。
3. 或启动任一配置后，在运行窗口首行查看 IDEA 打印的 `Working directory` 与命令行。

**明确标记**：宏运行时展开 **待验证**，未修改任何共享配置。

### 14.4 R2-04 环境变量与密钥注入：Shell 层 **全部未设置**

**七个必填变量在变量名、绑定位置、文件存在性上的核实结果**（不显示任何值）：

| 变量 | 绑定位置（源码核实） | Shell 是否设置 | `secrets/` 文件 |
|---|---|---|---|
| `PLATFORM_MANAGEMENT_DB_PASSWORD` | `platform-management/application.yml:5` | **UNSET** | 存在，非空（27 B） |
| `INGESTION_DB_PASSWORD` | `ingestion/application.yml:5` | **UNSET** | 存在，非空（64 B） |
| `SPRING_DATASOURCE_PASSWORD` | pipeline **主配置无 password 键**，用标准属性 | **UNSET** | `pipeline_db_password` 存在，非空（23 B） |
| `TASK_CONTROL_DB_PASSWORD` | `task-control/application.yml:5` | **UNSET** | 存在，非空（64 B） |
| `WORKER_RUNTIME_DB_PASSWORD` | `worker-runtime/application.yml:5` | **UNSET** | 存在，非空（64 B） |
| `DATA_SERVICE_DB_PASSWORD` | `data-service/application.yml:5` | **UNSET** | 存在，非空（64 B） |
| `IDENTITY_GATEWAY_TOKEN` | `gateway/application.yml:99` **和** `identity/application.yml:19`（必须同值） | **UNSET** | 存在，非空（48 B） |

补充检查：

- `~/.zshrc`、`~/.zprofile`、`~/.bash_profile` 中**均没有**这七个变量的 `export`。
- `~/.zshenv`、`~/.profile` 不存在。
- 七个 `secrets/` 源文件全部存在且非空，因此值本身可用，只是**尚未导出到环境**。

**Shell 检查 vs IDEA 子进程实测的区分**：

- 已确认的是 **Shell 层**：当前登录 shell 中七个变量全部 UNSET，且 rc 文件未配置。
- **未确认**的是 **IDEA 子进程继承**：IDEA 于 8:28 启动，早于任何配置改动，其进程环境未知。本轮不启动服务，无法观测 Java 子进程的实际环境。

**明确标记**：IDEA 子进程继承 **待验证**。

**后续手动验证方案**（不启动服务）：

1. 在 `~/.zshrc` 中按 6.4 导出七个变量（注意 pipeline 用 `SPRING_DATASOURCE_PASSWORD`）。
2. **完全退出 IDEA**，从终端执行 `/Applications/IntelliJ IDEA.app/Contents/MacOS/idea .` 重新启动。
3. 在 IDEA 内置 Terminal 执行 `env | grep -E 'DB_PASSWORD|GATEWAY_TOKEN' | cut -d= -f1`，应列出七个变量名（`cut` 保证不打印值）。
4. 若要确认 Java 子进程，可启动任意一个服务后在运行窗口检查，或用 `ps eww -p <pid>` 查看进程环境（**本轮不执行**）。

### 14.5 R2-05 本地目录：已创建，可写

| 目录 | 检查前 | 当前 | 属主 | 权限 | 可写 |
|---|---|---|---|---|---|
| `~/.data-platform` | 不存在 | 已创建 | `waynegao:staff` | `drwxr-xr-x` | 是 |
| `~/.data-platform/worker-output` | 不存在 | 已创建 | `waynegao:staff` | `drwxr-xr-x` | **是** |
| `~/.data-platform/data-service` | 不存在 | 已创建 | `waynegao:staff` | `drwxr-xr-x` | **是** |
| `~/.data-platform/manifests` | 不存在 | 已创建 | `waynegao:staff` | `drwxr-xr-x` | **是** |

- 当前用户：`waynegao`。
- 父目录 `~` 可写，因此 `~/.data-platform` 创建成功。
- 三个目录创建后均为空，**未清理、未覆盖、未删除任何已有数据**（创建前均不存在）。
- 未在沙箱内创建（沙箱禁止写 `$HOME`），已在授权下于沙箱外执行 `mkdir -p`。

> 注：`/var/lib/data-platform/...`（应用默认值）在 macOS 上仍不可写，这是设计上要覆盖的原因，本轮未改动应用默认配置。

### 14.6 R2-06 端口与 Docker 占用：**全部被本项目容器占用**

| 端口 | 占用进程 | PID | 归属 | 容器 | 状态 |
|---|---|---|---|---|---|
| 8081 | `com.docker.backend` | 1803 | Docker | `data-platform-gateway-1` | Up 3 hours |
| 8082 | `com.docker.backend` | 1803 | Docker | `data-platform-identity-1` | Up 3 hours |
| 8083 | `com.docker.backend` | 1803 | Docker | `data-platform-platform-management-1` | Up 3 hours |
| 8084 | `com.docker.backend` | 1803 | Docker | `data-platform-ingestion-1` | Up 3 hours |
| 8085 | `com.docker.backend` | 1803 | Docker | `data-platform-pipeline-1` | Up 3 hours |
| 8086 | `com.docker.backend` | 1803 | Docker | `data-platform-scheduler-1` | Up 3 hours |
| 8087 | `com.docker.backend` | 1803 | Docker | `data-platform-task-control-1` | Up 3 hours |
| 8088 | `com.docker.backend` | 1803 | Docker | `data-platform-worker-runtime-1` | Up 3 hours |
| 8089 | `com.docker.backend` | 1803 | Docker | `data-platform-data-service-1` | Up 3 hours |
| 19092 | `com.docker.backend` | 1803 | Docker | `data-platform-kafka-1` | Up 3 hours (healthy) |
| 8848 | `com.docker.backend` | 1803 | Docker | `data-platform-nacos-1` | Up 3 hours (healthy) |

端口映射全部为 `127.0.0.1:<port>-><port>/tcp`（仅回环）。另有 `3306`（MySQL，healthy）未在本次检查范围但同样被占用。

**Compose project 识别**：

- project 名：`data-platform`（全部 12 个容器同一 project）。
- `com.docker.compose.project.working_dir` = `<repo>/deploy/compose`。
- config files（gateway / nacos 一致）：
  ```
  compose.infrastructure.yaml
  compose.yaml
  compose.doris-poc.override.yaml
  compose.local.override.yaml
  compose.worker-target.override.yaml
  ```

**判断**：

1. **全部属于当前 `data-platform` 项目**，不是其他项目。
2. 启动参数包含 `compose.worker-target.override.yaml`——该文件头标注 `Do not commit`，并钉住了具体的 Task/Attempt（`1e15f9e8…` / `dd09a536…`），且 `WORKER_RUNTIME_RUNNER_ENABLED=false`。这是**之前某次 POC 联调留下的会话**，Runner 已关闭、不会自动领取任务，但容器仍在运行。
3. 因此这九个容器**可能仍被上次 POC 任务或后续验证复用**，不宜视为可随意停止的残留。

**建议（等待明确授权后才可执行，本轮未执行任何停止操作）**：

- 若 Round 3 要在 IDEA 中启动九服务，必须先释放 8081–8089，否则必然 `Port already in use`。
- 最小影响方案：只停九个**应用**容器，保留 `mysql` / `kafka` / `nacos` 继续为 IDEA 提供服务：
  ```sh
  docker compose \
    -f deploy/compose/compose.infrastructure.yaml \
    -f deploy/compose/compose.yaml \
    -f deploy/compose/compose.doris-poc.override.yaml \
    -f deploy/compose/compose.local.override.yaml \
    -f deploy/compose/compose.worker-target.override.yaml \
    stop gateway identity platform-management ingestion pipeline scheduler task-control worker-runtime data-service
  ```
  （`stop` 而非 `down`，保留容器与卷，可随时 `start` 恢复。）
- 停之前建议先确认没有正在进行的 POC 任务：`docker logs --tail 50 data-platform-worker-runtime-1`。
- **需要你明确授权**后才能执行。

### 14.7 本轮文档变更

| 文件 | 变更 |
|---|---|
| `docs/development/idea-local-startup-guide.md` | 6.4 节修正 `PIPELINE_DB_PASSWORD` → `SPRING_DATASOURCE_PASSWORD` 并加实测证据；新增 6.4.1 节（pipeline 密码注入三种方式）；新增第 14 节（本节，Round 2 全部结果） |

未改动：`.run/**`、`services/**`、`deploy/**`、数据库、`.gitignore`。

### 14.8 Round 2 未解决问题

1. **IDEA 未注册名为 `21` 的 SDK**（阻塞 Round 3）。需用户按 14.1 操作。
2. **IDEA 未加载 `.run/` 配置**（阻塞 Round 3）。需 `Reload All from Disk` 或重启 IDEA。
3. **七个密钥变量未导出到 shell**（阻塞六个 DB 服务 + gateway 鉴权）。需按 6.4 配置。
4. **pipeline 密码变量名与 Round 1 文档不一致**，已在本轮修正；`.run/4-pipeline.run.xml` 本身无需改动（它不含密码）。
5. **8081–8089 被本项目九个容器占用**（阻塞 Round 3）。需授权后停止应用容器。
6. **IDEA 宏运行时展开、IDEA 子进程环境继承均未实测**。

### 14.9 进入 Round 3 的前置条件

逐服务启动前，以下五项必须全部满足：

| # | 前置条件 | 当前状态 |
|---|---|---|
| 1 | IDEA 注册名为 `21` 的 SDK，且 Project SDK 为 21 | ❌ 待用户操作 |
| 2 | IDEA 已加载 `.run/` 十个配置 | ❌ 待用户操作 |
| 3 | 七个密钥变量已导出，且 IDEA 从终端重启继承 | ❌ 待用户操作 |
| 4 | 8081–8089 已释放（停九个应用容器，保留基础设施） | ❌ 待用户授权 |
| 5 | `~/.data-platform/{worker-output,data-service,manifests}` 存在且可写 | ✅ 已完成 |

基础设施（MySQL 3306、Kafka 19092、Nacos 8848）当前 healthy，Round 3 可直接复用，无需重启。
