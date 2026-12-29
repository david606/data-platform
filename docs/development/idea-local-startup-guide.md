# IDEA 本地启动指南（九服务）

> **文档类型**：派生说明（派生自各服务 `application*.yml`、`pom.xml`、`deploy/compose/` 与启动类代码）
> **主题归属**：开发环境本地启动
> **状态**：`.run/` 九服务 + Compound 已就绪；环境变量统一在 `deploy/environments/`，由 `deploy/scripts/select-environment.sh` 切换 local/dev。
> **维护责任**：工程负责人。**更新触发条件**：任一服务的 `server.port`、必需环境变量、Profile 文件、启动类或 Flyway 依赖发生变化，或 `.run/` 配置调整。
> **权威依据**：端口、Profile、环境变量一律以各服务 `src/main/resources/application*.yml` 为准；本文只做汇总，不重新定义契约。业务扩展流程见[业务扩展开发指南](business-extension-guide.md)；工程结构见[工程结构与 Maven 模块设计](01-engineering-structure.md)。

---

## 0. 快速开始（先读这一节）

1. 按第 3 节启动本机 **MySQL + Kafka + Nacos**（Nacos 需映射 **8848 与 9848**，见 `compose.yaml`）。
2. 准备环境文件并选择目标：

   ```bash
   cp deploy/environments/.env.local.example deploy/environments/.env.local
   # 从 deploy/compose/secrets/ 填入密码与 IDENTITY_GATEWAY_TOKEN
   ./deploy/scripts/select-environment.sh local
   ```

3. IDEA 安装 **EnvFile** 插件，运行 `.run/1-identity` … `9-gateway`（EnvFile 指向 `deploy/environments/.env.active`）。

常见阻塞：基础设施未就绪、`.env.active` 未创建、8081–8089 被 Compose 应用容器占用、`data-service` 在 `local` profile 下误开 Doris。详情见第 10 节。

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
- 若想保留 JDK 25 作为 IDE 默认，则必须在**每个 Run Configuration** 中显式设置 `JRE = 21`（本文第 6 节的 `.run.xml` 已用 `ALTERNATIVE_JRE_PATH=temurin-21` 表达）。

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

> **`compose.worker-target.override.yaml` 已于 2026-12-26 删除**（批次 1 清理）。它曾把 Worker 钉到某次 POC 的 Task/Attempt，文件头自述「不要提交」，且硬编码的 Task/Attempt 早已失效。定向执行请改用正式配置：`worker-runtime.runner.target-task-id` / `target-attempt-id` / `max-claims`（见 `services/worker-runtime/src/main/resources/application.yml` 的 `worker-runtime.runner` 段）。

### 3.2 端口与账号（核查自配置文件，非推测）

| 组件 | 宿主机地址 | 凭据来源 |
|---|---|---|
| MySQL | `127.0.0.1:3306` | root 密码在 `deploy/compose/.env` 的 `MYSQL_ROOT_PASSWORD`；应用账号密码在 `deploy/compose/secrets/*_db_password` |
| Kafka（EXTERNAL listener） | `127.0.0.1:19092` | 无认证；`KAFKA_AUTO_CREATE_TOPICS_ENABLE=false`，Topic 由 `kafka-topic-init` 预建 |
| Nacos | `127.0.0.1:8848` | `NACOS_AUTH_ENABLE=false`（当前 `.env`），无认证 |
| Doris（可选，Alienware） | `192.168.0.198:9030` — **E5-08 核验时已不可达，勿照抄** | 用户名 `root`，密码为空（`secrets/platform.doris.datasource.password` 为 0 字节） |
| Doris（可选，本机 Compose） | `127.0.0.1:9030` | 见 `compose.doris-poc.yaml` |

### 3.3 推荐启动方式（只起基础设施，不起应用容器）

九服务由 IDEA 运行，因此**只启动 MySQL + Kafka + Nacos**，避免 8081–8089 被容器占用：

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 1) MySQL + Kafka + Topic 初始化
docker compose \
  -f deploy/compose/compose.infrastructure.yaml \
  --env-file deploy/compose/.env up -d mysql kafka kafka-topic-init

# 2) 仅 Nacos（须与 infrastructure 合并解析，否则应用服务 depends_on mysql 会导致 compose 校验失败）
docker compose \
  -f deploy/compose/compose.infrastructure.yaml \
  -f deploy/compose/compose.yaml \
  --env-file deploy/compose/.env up -d --no-deps nacos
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

# Nacos：期望 OK / http=200；IDEA 在宿主机注册还需 gRPC 9848（compose 已映射）
curl -s http://127.0.0.1:8848/nacos/v1/console/health/readiness -w " http=%{http_code}\n"
nc -z 127.0.0.1 9848 && echo "nacos grpc 9848 OK" || echo "nacos grpc 9848 FAIL"

# IDEA 环境：local 或 dev（详见 deploy/environments/README.md）
./deploy/scripts/select-environment.sh local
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

`application-dev.yml` 目前存在于 `platform-management`、`worker-runtime` 与 `data-service`。前两者默认启用共享 dev Doris；`data-service` 同时声明 LOCAL_FILE 与八条 Doris storage profile（共九条）。`application-prod.yml` / `-test.yml` 仍只覆盖 Doris 开关，本地 `local` 启动不依赖这些 Profile。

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

IDEA 启动时，这些变量由 `deploy/environments/.env.active` 提供，不要再写进共享 `.run/*.run.xml`。local 与 dev 的完整模板分别是 `.env.local.example` 与 `.env.dev.example`。下表先列 **local** 建议值；dev 差异见第 13 节。

**共用（所有服务）**

| 变量 | local 建议值 | 说明 |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `local` | 仅 platform-management、worker-runtime、data-service 有 `application-local.yml` |
| `NACOS_SERVER_ADDR` | `127.0.0.1:8848` | 默认值已是此值；显式写出便于排查。宿主机注册还需要 Compose 映射 gRPC `9848` |
| `NACOS_DISCOVERY_ENABLED` | `true` | 设为 `false` 可完全离线启动（不注册，Gateway 的 `lb://` 路由随之失效） |
| `NACOS_NAMESPACE` / `NACOS_USERNAME` / `NACOS_PASSWORD` | 空 | 本机 Compose 默认 `NACOS_AUTH_ENABLE=false`，无需填。dev 需填写 `nacos` 账号 |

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
| `DORIS_ENABLED` / `DORIS_JDBC_URL` / `DORIS_USERNAME` / `DORIS_PASSWORD` | PM、worker-runtime、data-service 的 **local/dev Profile** 都读取这四个变量 | local 默认关闭；dev 默认开启共享集群 |
| `PLATFORM_DORIS_ENABLED` / `PLATFORM_DORIS_DATASOURCE_*` | Compose 覆盖里使用的 Spring 直接绑定名 | IDEA 的 EnvFile 走 `DORIS_*`，不要和 Compose 变量名混用 |

> **`IDENTITY_GATEWAY_TOKEN` 的坑**：`gateway.auth.gateway-token` 为空时，`CallerAuthenticationClient.verify()` 直接抛 `IdentityUnavailableException`（不发起请求），Gateway 对所有 `/api/**` 返回 **503**。identity 侧同理：`identity.internal-auth.gateway-token` 为空时一律拒绝。两侧必须同值。

> **identity 无内置凭证**：`identity.api-keys` 默认为空数组。不配置凭证时，任何 `X-Api-Key` 都会被拒（401）。本地若要打通 `/api/**`，需要按 `deploy/compose/.env.example` 注释生成 SHA-256 哈希并配置。现有 `secrets/identity_api_keys.yaml` 已含两个 `enabled: true` 的 key（`local-dev-key`、`s3-test-key`），但**明文 secret 未在仓库中**，无法反推。

### 4.5 为什么不能直接“点绿三角”

下表指直接运行各服务 `Application.main`、且**没有**加载 `.env.active` 的情况。使用 `.run/` 配置并安装 EnvFile 后，密码、目录和宿主机地址由 env 文件注入。

| 服务 | 直接运行的结果 | 原因 |
|---|---|---|
| identity | ✅ 成功 | 无数据库、无外部连接 |
| scheduler | ✅ 成功 | 无数据库、无外部连接 |
| gateway | ✅ 成功（但 `/api/**` 返回 503） | 缺少 `IDENTITY_GATEWAY_TOKEN` 时不放行，不影响启动 |
| pipeline | ❌ **失败** | `PIPELINE_DB_PASSWORD` 无默认值 |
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
| `.run/README.md` | Run Configuration 说明 | — |
| `deploy/environments/.env.*.example` | local/dev 全量环境模板（可提交） | 见 [`deploy/environments/README.md`](../../deploy/environments/README.md) |
| `deploy/environments/.env.active` | 符号链接 → `.env.local` 或 `.env.dev`（gitignore） | `./deploy/scripts/select-environment.sh` |

文件名前缀 `1-` … `9-` 与第 5 节启动顺序一致，IDEA 按名称排序时即按推荐顺序显示。

### 6.2 九个配置的共同约定

所有九个配置逐项核对一致：

| 项 | 值 |
|---|---|
| `type` | `SpringBootApplicationConfigurationType` |
| `ALTERNATIVE_JRE_PATH` | `temurin-21` |
| `ALTERNATIVE_JRE_PATH_ENABLED` | `true` |
| `WORKING_DIRECTORY` | `$PROJECT_DIR$`（仓库根，不是模块目录） |
| `SPRING_BOOT_MAIN_CLASS` | 与各服务 `Application.java` 的实际包名一致（已逐一比对源码路径） |
| `module` | Maven artifactId（不是目录名） |
| 内联 `env` | 仅各服务 `SERVER_PORT`（local/dev 端口一致） |
| EnvFile | `deploy/environments/.env.active`（由 `select-environment.sh` 指向 local 或 dev） |

`Working Directory` 用仓库根而非 `$MODULE_WORKING_DIR$`：工程内所有相对路径（如 `deploy/compose/secrets/`）都以仓库根为基准。

Nacos / Kafka / MySQL / Profile / 本机目录 / 服务间 URL 等均在 `deploy/environments/.env.local` 或 `.env.dev` 中维护（模板见 `*.example`），**不要**再写进共享 `.run/*.run.xml`，否则无法一键切换环境。

### 6.3 逐服务差异

| 服务 | module | 备注 |
|---|---|---|
| identity | `identity-service` | — |
| platform-management | `platform-management-service` | `SPRING_PROFILES_ACTIVE=local` 在 env 文件 |
| ingestion | `ingestion-service` | — |
| pipeline | `pipeline-service` | — |
| scheduler | `scheduler-service` | — |
| task-control | `task-control-service` | — |
| worker-runtime | `worker-runtime-service` | `application-local.yml` |
| data-service | `data-service` | module **不是** `data-service-service` |
| gateway | `gateway-service` | — |

### 6.4 环境与密钥

**`.run/*.run.xml` 不含密码**；Nacos、Kafka、MySQL URL、Profile、本机目录、服务间地址与密钥均在 `deploy/environments/.env.local` 或 `.env.dev`（结构与注释见 `*.example`）。

| 密钥变量 | 权威来源 |
|---|---|
| 六个 `*_DB_PASSWORD` 与 `PIPELINE_DB_PASSWORD` | `deploy/compose/secrets/*_db_password` |
| `IDENTITY_GATEWAY_TOKEN` | `deploy/compose/secrets/identity_gateway_token` |

```bash
cp deploy/environments/.env.local.example deploy/environments/.env.local
# 填密钥后：
./deploy/scripts/select-environment.sh local   # 或 dev
```

需 **EnvFile** 插件；切换环境后重启已运行服务。勿在共享 `.run/*.run.xml` 写密钥。详见 [`deploy/environments/README.md`](../../deploy/environments/README.md)。

### 6.5 本机目录与网络（在 env 文件中配置）

- **输出目录**：`WORKER_OUTPUT_ROOT`、`PLATFORM_MANIFEST_ROOT`、`PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` 在 `.env.local.example` 中默认三分目录；端到端联调时可临时改为同一路径（见 9.1）。
- **服务间 URL**：`GATEWAY_IDENTITY_VERIFY_URL`、`TASK_CONTROL_PIPELINE_BASE_URL` 等须在宿主机使用 `127.0.0.1`，已写入模板。
- **Kafka**：local 必须为 `127.0.0.1:19092`（EXTERNAL listener），不是容器内 `9092`。dev 使用 `192.168.1.51:9092`。

### 6.6 Doris（决策 D）

`data-service` 的 `local` Profile 把 `storage-profiles` 覆盖为**仅** `LOCAL_FILE`：

```yaml
platform:
  data-service:
    storage-profiles:
      - storage-engine: LOCAL_FILE
        storage-profile-id: local-worker-output-v1
```

而 `DorisPhysicalReader`、`DorisOdsOrderPhysicalReader`、`DorisOdsPaymentPhysicalReader` 三个 Bean 由 `@ConditionalOnProperty(prefix="platform.doris", name="enabled", havingValue="true")` 控制。`PhysicalReaderRegistry` 会双向强校验：声明了但无 Reader → 启动失败；Reader 存在但未声明 → 启动失败。

因此 local 的 `.env.local` 保持 `DORIS_ENABLED=false`，也不改 `storage-profiles`。九服务在无 Doris 的前提下可正常启动（Doris 只在真正查询 Doris 数据集时才需要）。dev 的 Doris 与 storage-profiles 见第 13.4 节。

`platform-management` 与 `worker-runtime` 的 `local` Profile 同样把 `platform.doris.enabled` 默认设为 `false`。

### 6.7 导入与 Compound 使用

**导入**：`.run/*.run.xml` 放在仓库根的 `.run/` 目录，IDEA 会在 Maven 导入后**自动识别**，无需手工操作。若未出现，`File → Reload All from Disk` 或重启 IDEA。

**运行单个服务**：右上角配置下拉框选择 `1-identity` 等，点绿色三角。九个配置互不依赖，可单独运行。

**运行九服务**：选择 `ALL-services`，点绿色三角。

**Compound 的边界（重要）**：

- `ALL-services` 会**并行**启动九个成员，IDEA **不保证顺序**，也**不等待**前一个服务就绪。
- 它**不是依赖编排器**。第 5 节的分层顺序是“推荐的启动次序”，不是 Compound 能保证的。
- 由于运行期 HTTP 调用不阻塞启动（见 5.2），并行启动在大多数情况下可用；但首次启动时 Flyway 迁移与 Nacos 注册会并发，日志交错属正常。
- 基础设施（MySQL / Kafka / Nacos）**不在** Compound 内，必须先按第 3 节单独启动。
- 若需要严格顺序，请按编号逐个启动，或使用外部编排。

### 6.8 JDK 21

九个配置使用 `ALTERNATIVE_JRE_PATH=temurin-21`。若 IDEA 未注册该 SDK：`File → Project Structure → SDKs` 添加 Temurin 21，名称与配置一致。建议 Project SDK / Language level 与 `maven.compiler.release=21` 对齐。

### 6.9 Git 与密钥

`.run/*.run.xml` 纳入版本库，**不得**写入密钥。个人环境文件 `.env.local`、`.env.dev`、`.env.active` 由根 `.gitignore` 排除；模板 `deploy/environments/*.example` 可提交。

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
| 8848 | Nacos HTTP | `127.0.0.1` | `compose.yaml` |
| 9848 / 9849 | Nacos gRPC（IDEA 注册必需） | `127.0.0.1` | `compose.yaml` |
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

`.env.local.example` / `.env.dev.example` 默认把链路开关设为 `false`（只保证服务能启动，不做端到端）。要走完整链路，需在当前个人 env 文件中**临时覆盖**以下值，然后重启服务：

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

**目录需要临时统一**：`.env.local.example` 默认把三个输出目录分开。端到端联调要求 Worker 写出的物理对象能被 PM 校验、被 DS 读取，因此联调前需把三者改为同一目录。dev 模板已经指向同一 `~/.data-platform/dev`。local 联调可改为例如：

| 服务 | 变量 | 联调值 |
|---|---|---|
| worker-runtime | `WORKER_OUTPUT_ROOT` | `/Users/<you>/.data-platform/e2e` |
| data-service | `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` | `/Users/<you>/.data-platform/e2e` |
| platform-management | `PLATFORM_MANIFEST_ROOT` | `/Users/<you>/.data-platform/e2e` |

EnvFile 不展开 `~`，必须写绝对路径。改完后重启相关服务。不要把联调开关写进共享 `.run/*.run.xml`。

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

> **状态订正（E5-08）**：本节此前记录「Worker Runner、Doris 物理写入与发布链路未验证」「dev Doris 物理读写未复验」。
> 这些能力此后已由 E2-02-04 / E3-01 / E4-01 / E5-01-03 / E5-05 / E5-06 在 dev 环境真实跑通。下表已更新；
> 历史记录保留在对应调查文档中，不以本表覆盖。

| 项 | 状态 |
|---|---|
| 上述链路在 CI 中跑通（含 Nacos 认证） | **已由仓库记录证实**（`docs/development/02-engineering-skeleton.md` 第 9 节，Build #734） |
| 上述链路在 IDEA 本地九进程模式下跑通 | **NOT VERIFIED**。local 模式本轮未重新做九服务启动验收 |
| IDEA 九服务连接共享 dev 基础设施 | 2026-12-21 冒烟通过，见第 13.6 节 |
| Worker Runner 领取与执行 | **dev 已跑通**（E2-02-04 全链路 PASS） |
| Doris 物理写入 | **dev 已跑通**（E2-02-04 ODS、E3-01 DWD、E4-01 DIM、E5-01-03 DWS） |
| 发布链路（Validation / Publication / Pointer） | **dev 已跑通**（E2-02-04 起，E5-05 复验含历史版本） |
| 真实 Doris 读写自动化测试 | **已执行**（E5-06 新增 16 项闭环 IT 全部通过，目标 `data_platform_poc`） |
| 真实服务 HTTP 验收（Gateway 入口） | **未验证**。E5-05 只验证了 `platform-management:8083` 与 `data-service:8089` 的内部 `/internal/**` 入口，**未经验证 Gateway 对外路径** |
| Compose 全量启动 | `deploy/compose/.env` 必须提供 MySQL 初始化所需密码，包括 `PIPELINE_DB_PASSWORD` |

---

## 10. 常见启动故障排查

| 现象 | 根因 | 处理 |
|---|---|---|
| `Port 8081 was already in use` | 九服务 Compose 容器仍占用 8081–8089 | `lsof -nP -iTCP:8081-8089 -sTCP:LISTEN` 确认后停容器 |
| EnvFile 报找不到 `.env.active` | 尚未执行 `select-environment.sh`，或个人 env 文件不存在 | 先复制 `*.example` 并填写密钥，再运行 `./deploy/scripts/select-environment.sh local` |
| `Could not resolve placeholder 'PIPELINE_DB_PASSWORD'` | `pipeline` 该占位符无默认值 | 在当前 `.env.local` / `.env.dev` 中填写，并确认 `.env.active` 已指向该文件 |
| `Could not resolve placeholder 'XXX_DB_PASSWORD'` | 数据源密码无默认值 | 从 `deploy/compose/secrets/*_db_password` 填入当前 env 文件 |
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
| Nacos `Client not connected, STARTING` | HTTP 8848 通但 gRPC **9848** 未映射 | `compose.yaml` 发布 `127.0.0.1:9848-9849`；勿用 dev 环境的凭据连无鉴权本机 Nacos（凭据见 `.env.dev`，风险见 E5-09 P0-3） |
| Nacos 注册失败 / 启动卡住 | `NACOS_SERVER_ADDR` 不可达 | 确认 8848/9848；或 `NACOS_DISCOVERY_ENABLED=false` 离线启动 |
| `lb://` 路由打到容器而非本地进程 | Nacos 中同名服务同时存在容器实例与宿主实例 | 停容器，或使用独立 `NACOS_NAMESPACE` |
| Kafka 消费不到消息 | local 用了 `9092`（容器内 listener），或 dev 仍指向本机 `19092` | local 宿主机用 `127.0.0.1:19092`；dev 用 `192.168.1.51:9092` |
| Kafka `UNKNOWN_TOPIC_OR_PARTITION` | `KAFKA_AUTO_CREATE_TOPICS_ENABLE=false`，Topic 未建 | 启动 `kafka-topic-init` 一次性任务 |
| Flyway `Validate failed: Detected applied migration not resolved locally` | 本地库版本高于当前分支的 migration | 切回对应分支，或使用独立 test 库；**不要 clean** |
| `Name for argument of type [java.lang.String] not specified` | 编译时缺 `-parameters` | 确认 Maven 编译参数为 `parameters=true`（根 POM 已配） |
| IDEA 运行报 `Unsupported class file major version` | Project SDK 为 25 但运行环境不一致 | 统一为 21（见 1.3） |
| `docker compose` 报 `required variable PIPELINE_DB_PASSWORD is missing` | `deploy/compose/.env` 缺该键（仅 `secrets/` 里有文件） | 按 `deploy/compose/.env.example` 把六个业务库密码和 `MYSQL_ROOT_PASSWORD` 一并写入 Compose `.env` |

---

## 11. 已知限制

- **Doris**：本机未起 Doris 时，保持 `.env.local` 中 `DORIS_ENABLED=false`；`data-service` 的 `local` profile 勿与 Doris 混开。
- **API Key**：`identity_api_keys.yaml` 仅存哈希；Gateway `/api/**` 联调需按 `deploy/compose/.env.example` 生成 `local-dev-key` 凭证。
- **Compose 与 IDEA 分工**：IDEA 跑九服务时勿让应用容器占用 `8081–8089`；基础设施容器可保留。

---

## 12. 历史核查记录

Round 1/2 的逐文件验收表、端口占用快照、`SPRING_DATASOURCE_PASSWORD` 与 `.run/.env.local` 说明**已过时**，不再维护。当前请以本文 §0、§3、§6、[deploy/environments/README.md](../../deploy/environments/README.md) 与 [.run/README.md](../../.run/README.md) 为准。

---

## 13. dev 环境运行（IDEA 连共享 dev 基础设施）

> **状态**：已落地并实测。九服务在 dev 基础设施上全部启动成功，接入冒烟通过；Worker Runner、Doris 物理写入与发布链路未验证。
> **适用**：希望九个服务仍在本机 IDEA 运行，但 MySQL / Nacos / Kafka / Doris 使用共享 dev 集群，而不是本机 Docker。

### 13.1 dev 端点

| 组件 | 地址 | 认证 |
|---|---|---|
| MySQL | `192.168.1.50:3306` | 各服务独立账号，密码来自 `deploy/compose/secrets/*_db_password` |
| Nacos | `192.168.1.50:8848`（gRPC `9848/9849`） | `nacos` / `nacos`，鉴权已开启 |
| Kafka | `192.168.1.51:9092`（PLAINTEXT） | 无认证 |
| Doris FE | `192.168.1.50:9030` | `root` / **空密码** |

> **Doris 密码必须留空**。dev Doris 未开启密码校验，但只接受空密码：`-p1111`、任意字符串都会返回 `ERROR 1045`。填了非空值会让三个服务连 Doris 失败。

### 13.2 一次性初始化

```bash
# 1) dev MySQL：建 6 个业务库 + 6 个 test 库 + 9 个独立账号（幂等，只增不删）
MYSQL_ROOT_PASSWORD=1111 ./deploy/dev/provision-mysql.sh

# 2) dev Doris：应用 deploy/dev/doris-poc-schema.sql（幂等 CREATE IF NOT EXISTS）
#    脚本执行后只断言前 3 张 POC 表（poc_events / ods_order_poc / ods_payment_poc）存在；
#    其余表（美团五层、ods_meituan_refund / ods_meituan_delivery / ods_meituan_meal、
#    ods_taobao_shangou_order、ods_fuiou_order_push）会被创建但脚本不校验，缺表时不会失败。
./deploy/dev/provision-doris.sh

# 3) 生成个人 dev 环境文件（已被 .gitignore 排除）
cp deploy/environments/.env.dev.example deploy/environments/.env.dev
chmod 600 deploy/environments/.env.dev
# 然后填入：NACOS_PASSWORD、6 个 *_DB_PASSWORD、IDENTITY_GATEWAY_TOKEN
# 值分别来自 deploy/compose/secrets/ 下的同名文件
```

两个脚本都只执行 `CREATE ... IF NOT EXISTS`，不 DROP 任何库、表、账号或数据。表结构由各服务启动时的 Flyway 创建，不在脚本里。

### 13.3 关键配置项（容易踩的四个）

`deploy/environments/.env.dev` 里有四项**必须显式设置**，它们的默认值在宿主机上不可用：

| 变量 | 为什么必须设 |
|---|---|
| `GATEWAY_IDENTITY_VERIFY_URL=http://127.0.0.1:8082/internal/auth/verify` | 默认是 `http://identity:8082/...`（Docker 服务名），本机不可解析。不设则 Gateway 对所有 `/api/**` 返回 `503 AUTHENTICATION_UNAVAILABLE` |
| `SPRING_CONFIG_ADDITIONAL_LOCATION=optional:file:./deploy/compose/secrets/identity_api_keys.yaml` | Compose 用 configtree 挂载 API Key 表，IDEA 启动没有这项。不设则 `identity.api-keys` 为空，任何 `X-Api-Key` 都返回 `401` |
| `TASK_CONTROL_PIPELINE_BASE_URL=http://127.0.0.1:8085` | 默认 `http://pipeline:8085` 不可解析 |
| `WORKER_RUNTIME_INGESTION_BASE_URL=http://127.0.0.1:8084` | 与上同理 |

另外 `SPRING_PROFILES_ACTIVE=dev` 对三个服务生效（`platform-management`、`worker-runtime`、`data-service` 有 `application-dev.yml`），其余六个没有该文件，行为不变。

### 13.4 data-service 的 storage-profiles（dev 专属）

`PhysicalReaderRegistry` 做**双向强校验**：声明的 Profile 没有对应 Reader Bean 会启动失败，Reader 存在但未声明也会启动失败。因此 `application-dev.yml` 必须显式声明全部四条：

```
LOCAL_FILE / local-worker-output-v1
DORIS      / doris-poc-events-v1
DORIS      / doris-ods-order-poc-v1
DORIS      / doris-ods-payment-poc-v1
```

`local` profile 只声明 `LOCAL_FILE`，不能直接复用；这也是 dev 单独建 profile 文件的原因。

### 13.5 在 IDEA 中启动

```bash
./deploy/scripts/select-environment.sh dev   # 或 local（本机 Docker）
./deploy/scripts/select-environment.sh status
```

九个 Run Configuration 固定加载 `deploy/environments/.env.active`；dev 与 local 的差异只在 `.env.dev` / `.env.local` 内容中。按 `1-identity` … `9-gateway` 启动，或运行 `ALL-services`。

dev 下三个输出目录通常在 `.env.dev` 中指向 `~/.data-platform/dev` 以便端到端联调；local 默认见 `.env.local.example`。

### 13.6 实测结果（2026-12-21）

在共享 dev 基础设施上完成九服务冒烟，结果如下：

| 验证项 | 结果 |
|---|---|
| 九服务 `/actuator/health` | **9/9 UP**（`{"status":"UP"}` http=200），启动到全绿约 16 秒 |
| dev Nacos 注册 | `{"count":9}`，九个服务名齐全 |
| Flyway 在 dev 库建表 | `platform_management_db` 14、`task_control_db` 11、`worker_runtime_db` 8、其余各 3 |
| Doris 连接池 | PM / Worker / Data Service 三个独立池均创建成功（`数据库=data_platform_poc`） |
| Gateway 无 API Key | `401` |
| Gateway 带 API Key 投递订单事件 | **`202 Accepted`**，返回真实 `ingestionId` / `eventId` |
| Kafka Topic | 服务自动创建 5 个（`dp.ingestion.record-accepted.v1`、`dp.task.execution-{requested,succeeded,failed}.v1`），均 3 分区 rf=1 |
| Outbox 投递 | `dp.ingestion.record-accepted.v1` 状态 `PUBLISHED`，已落到 partition 1 offset 0 |
| dev MySQL 落库 | `ingestion_db.ingestion_record` 1 行 |
| dev Doris 表 | `poc_events`、`ods_order_poc`、`ods_payment_poc` 三张齐全 |

**未验证**：Worker Runner 真实领取任务（`WORKER_RUNTIME_RUNNER_ENABLED` 默认 false）、Doris 物理写入与回读、发布链路。这些需要显式打开开关并配合 Mock Executor。

### 13.7 已知风险（dev 侧，未在本轮加固）

1. **Doris `root` / `admin` 空密码即可登录**，任何能访问 `9030` 的机器都有管理员权限。
2. **Kafka 完全开放**，无 SASL / ACL。
3. **Nacos 控制台为默认口令 `nacos`/`nacos`**，`server.identity.key` 仍是默认占位串。
4. **MySQL `max_connections=151`**：九服务共 6 个 Hikari 池（默认上限 10/池）+ Nacos 自身连接池，当前余量充足，但并发压测前需评估。

---

## 14. local 对齐 dev（dev 不可达时的替代方案）

> **状态**：已落地并实测（2026-12-24）。适用于「dev 集群不可达，但需要继续做美团全链路开发验收」。
> **能力边界**：代码、表结构、配置语义与 dev 等价；**dev 上的业务数据不回灌**，local 从零开始。

### 14.1 为什么用 dev profile 而不是 local profile

`local` profile 的 `data-service` 只声明 `LOCAL_FILE` 一条 `storage-profiles`，而
`PhysicalReaderRegistry` 做**双向强校验**（声明了没 Reader → 启动失败；有 Reader 没声明 → 启动失败）。
因此 local profile 一旦打开 `DORIS_ENABLED=true` 就无法启动。

dev profile 声明了全部 8 条 profile（`LOCAL_FILE` + 7 条 `DORIS`），正是「Doris 与本地文件同时可用」的形态。
所以对齐做法是：**沿用 dev 的 profile 与开关语义，只把地址换成本机可用的实例。**

### 14.2 三层差异与对齐方式

| 层 | dev | local 对齐后 | 是否等价 |
|---|---|---|---|
| 代码 | 同一分支 | 同一工作区 | 一致 |
| MySQL | `192.168.1.50:3306` | 本机 Compose `127.0.0.1:3306` | 库/账号/表结构一致（同源 `provision-mysql.sh` + Flyway） |
| Kafka | `192.168.1.51:9092` | 本机 `127.0.0.1:19092`（EXTERNAL listener） | 一致 |
| Nacos | `192.168.1.50:8848`，鉴权使用 `.env.dev` 中配置的凭据，详见 E5-09 P0-3 安全风险登记 | 本机 `127.0.0.1:8848`，无鉴权 | 配置项不同，行为等价 |
| Doris | `192.168.1.50:9030`，当时记录 8 张表 | `192.168.0.198:9030`，当时记录 7 张表 | **不完全一致**：该次对齐时 local 未建 ADS 表。**当前 schema** 另含观察级 `ods_meituan_meal` / `ods_taobao_shangou_order` / `ods_fuiou_order_push`（及 refund/delivery），补表见 14.3 |
| 业务数据 | 美团全链路真实数据 | 空表 | **不一致**，需重新跑 E2E 生成 |

### 14.3 Doris 补表

`192.168.0.198` 原本只有 3 张 POC 表（`poc_events` / `ods_order_poc` / `ods_payment_poc`）。
美团 **441 五层**补建（保留原核验流程，全部 `IF NOT EXISTS`，不触碰已有表）：

```bash
for f in ods_meituan_order dwd_meituan_order dim_meituan_order_status dws_meituan_order_status_daily ads_meituan_order_daily_metric; do
  mysql --protocol=TCP -h192.168.0.198 -P9030 -uroot \
    --default-character-set=utf8mb4 < "deploy/compose/doris/$f.sql"
done
```

观察级 ODS（**不是**五层数仓；淘宝/富友不是完整业务数仓）补建：

```bash
for f in ods_meituan_refund ods_meituan_delivery ods_meituan_meal ods_taobao_shangou_order ods_taobao_order_detail_query ods_taobao_refund_food_query ods_fuiou_order_push; do
  mysql --protocol=TCP -h192.168.0.198 -P9030 -uroot \
    --default-character-set=utf8mb4 < "deploy/compose/doris/$f.sql"
done
```

列数核对以各文件 `deploy/compose/doris/*.sql` 与 `deploy/dev/doris-poc-schema.sql` 为准。美团五层历史核对：`ods_meituan_order` 26、`dwd_meituan_order` 26、
`dim_meituan_order_status` 14、`dws_meituan_order_status_daily` 17（零可空）、
`ads_meituan_order_daily_metric` 见对应 SQL。观察级表结构见 `ods_meituan_meal.sql`、`ods_taobao_shangou_order.sql`、`ods_fuiou_order_push.sql`。

### 14.4 两个必须覆盖的配置

**① `.env.local` 里的 7 个 dev 专属变量**（`local` 模板原本没有）：

```
SPRING_PROFILES_ACTIVE=dev
INGESTION_MEITUAN_CONSUMER_SECRET / INGESTION_MEITUAN_REQUEST_URL / INGESTION_MEITUAN_REQUIRE_SIGNATURE
INGESTION_TAOBAO_APP_SECRET / INGESTION_TAOBAO_REQUEST_URL / INGESTION_TAOBAO_REQUIRE_SIGNATURE
INGESTION_FUIOU_CALLBACK_SECRET / INGESTION_FUIOU_REQUEST_URL / INGESTION_FUIOU_REQUIRE_SIGNATURE
WORKER_INGESTION_TOKEN
WORKER_RUNTIME_RUNNER_LEASE_DURATION / WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL / WORKER_RUNTIME_RUNNER_MAX_CONCURRENCY
```

`WORKER_RUNTIME_RUNNER_LEASE_DURATION` 与 `HEARTBEAT_INTERVAL` 在 `application.yml` 中**无默认值**，
开启 Runner 后缺失会抛 `RUNNER_LEASE_DURATION_INVALID` 导致启动失败。

**② task-control 的来源路由**

`task-control/application-dev.yml` 把 `meituan-waimai-order` 硬编码到 dev 的 Pipeline
`203cdb3f-0a84-430a-9973-c227736524e2 / v1`，本机不存在该 Pipeline，美团回调会在
`PIPELINE_VERSION_NOT_FOUND` 处确定性失败。

`sourceId` 含 `-`，无法用普通环境变量表达（relaxed binding 会吞掉分隔符），必须用
`SPRING_APPLICATION_JSON` 覆盖：

```bash
SPRING_APPLICATION_JSON={"task-control":{"ingestion":{"routes":{"meituan-waimai-order":{"pipeline-id":"<本机已 PUBLISHED 的 UUID>","pipeline-version":"v1","task-type":"MEITUAN_ORDER_OBSERVATION"}}}}}
```

本机 Pipeline 的创建方式（pipeline 服务需先启动）：

```bash
# 1. 建定义，取回 pipelineId
curl -X POST http://127.0.0.1:8085/internal/pipelines -H 'Content-Type: application/json' \
  -d '{"name":"meituan-order-local-align","description":"local 对齐 dev"}'
# 2. 建版本（snapshot 必须是合法 JSON）
curl -X POST http://127.0.0.1:8085/internal/pipelines/<pipelineId>/versions \
  -H 'Content-Type: application/json' \
  -d '{"snapshot":"{\"name\":\"meituan-order-local-align\",\"version\":1,\"taskType\":\"MEITUAN_ORDER_OBSERVATION\"}"}'
# 3. 发布（只有 PUBLISHED 才能被路由引用）
curl -X POST http://127.0.0.1:8085/internal/pipelines/<pipelineId>/versions/v1/publish
```

> 重建本机库会改变 `pipelineId`，必须同步更新 `.env.local` 中的 `SPRING_APPLICATION_JSON`。

### 14.5 验证结果（2026-12-24 实测）

> **历史阶段性操作**：下列验证用 `deploy/dev/local-align-verify.sh` 完成。该脚本是**本机临时脚本，已被 `.gitignore` 精确忽略，不在新克隆的仓库中**，因此不能作为可复现工具使用；本节仅记录当时的实测结论。

用 `deploy/dev/local-align-verify.sh` 在独立端口启动并验证（脚本不提交）：

| 验证项 | 结果 |
|---|---|
| task-control 启动 | `health=200`，`Ingestion source routes configured: [meituan-waimai-order]`，无 `INGESTION_SOURCE_ROUTE_*` 错误 |
| data-service 启动 | `health=200`，`dev` profile 生效，9 条 storage profile 双向强校验通过 |
| Doris 连接池 | `Data Service Doris 连接池已创建，数据库=data_platform_poc` + `Start completed`（真实连上 dev 集群） |
| 业务数据集发现 | 9 个：4 个 `dataset.poc.*` + 5 个 `dataset.example.*`（ODS/DWD/DIM/DWS/ADS 美团） |
| Doris 7 张表 | 全部存在，4 张美团表均为 0 行（数据从零开始） |

**未验证**：九服务在 IDEA 中按新 `.env.local` 完整重启后的全链路（美团回调 → ODS → DWD/DIM/DWS → 发布 → 查询）。
这需要重启 IDEA 中的服务并重跑 E2E 验收脚本。

### 14.6 切回 dev

dev 恢复可达后：

```bash
./deploy/scripts/select-environment.sh dev
```

`.env.dev` 未被本次改动触碰，内容完好。切换后需重启 IDEA 中全部服务。

### 14.7 数据清理（回到干净初始状态）

local 环境反复做验收后会积累大量测试数据，其中早期测试任务的 `inputRefs` 形如
`input/ack-uncertain` + `version="v1"`，不满足 `IngestionRawPayloadResolver` 的格式要求
（`ref` 必须是 `ingestion-record/<uuid>/raw-payload`，`version` 必须是 64 位小写 hex）。

一旦 Runner 被打开，这些脏 work item 会被领取、必然失败、租约到期后被重新领取，**无限循环**
并占满 `max-concurrency`，导致真实任务永远排不上队。因此需要在验收前把环境清干净。

**盘点（只读）**：

> **历史阶段性操作**：`deploy/dev/local-align-inventory.py` 是**本机临时脚本，已被 `.gitignore` 精确忽略，不在新克隆的仓库中**。新环境请用 `mysql`/`docker exec` 手工盘点，或自行按本文列出的库表清单编写查询。

```bash
python3 deploy/dev/local-align-inventory.py
```

输出六个业务库每张表的精确行数、Doris 七张表的行数、`~/.data-platform` 各目录文件数。

**清理**：

> **历史阶段性操作**：`deploy/dev/local-align-reset.py` 是**本机临时脚本，已被 `.gitignore` 精确忽略，不在新克隆的仓库中**。该脚本含 `DELETE` 语句并默认指向 `192.168.0.198`，**新环境不得直接复用**；如需清库请按下方「清理范围与边界」自行执行等价 SQL。

```bash
python3 deploy/dev/local-align-reset.py            # 预演，只打印
python3 deploy/dev/local-align-reset.py --apply    # 执行
```

清理范围与边界：

| 处理 | 不处理 |
|---|---|
| 六个业务库的全部业务表数据 | `flyway_schema_history`（删了服务无法启动） |
| Doris `data_platform_poc` 七张表 | 表结构、数据库、账号、授权 |
| `~/.data-platform/dev` 下的输出与 Manifest 文件 | `deploy/environments/`、`deploy/compose/secrets/` |
| — | `~/.data-platform/local-align-backup`（清理前备份） |

两个实现要点（都是踩过的坑）：

1. **`platform_management_db` 存在循环外键**（`dataset_write_intent` ↔ `dataset_validation_run` ↔
   `dataset_version`），任何纯 DELETE 排序都无法满足约束，会报 `ERROR 1451`。
   脚本在**同一事务内**临时 `SET FOREIGN_KEY_CHECKS=0`，提交后立刻恢复为 1；
   该变量是会话级，不影响其他连接，也不改约束定义。已验证执行后 `@@FOREIGN_KEY_CHECKS=1`、
   31 个外键约束完好。
2. **Doris 的 `information_schema.table_rows` 是估算值且有延迟**，清理后可能仍显示旧数字。
   盘点脚本对 Doris 改用精确 `SELECT COUNT(*)`。

**清理后必须重建 Pipeline**：`pipeline_db` 被清空后，`.env.local` 中
`SPRING_APPLICATION_JSON` 的 `pipeline-id` 会指向不存在的版本，美团回调将在
`PIPELINE_VERSION_NOT_FOUND` 处失败。重建步骤见 14.4，然后把新的 `pipelineId` 写回
`.env.local` 并重启 task-control。

**清理前的备份**在 `~/.data-platform/local-align-backup/`：`all-databases.sql`（MySQL 全量 INSERT）
与 `doris-<table>.tsv`（Doris 非空表的制表符导出）。需要回滚时按库导入即可。
