# macOS 宿主机手动启动可行性核验（只读）

> **文档类型**：调查记录 / 派生材料（**非权威**）。所有结论派生自当前工作区的 `application*.yml`、`pom.xml`、`deploy/compose/**`、源码与只读运行态探测，不重新定义任何契约。
> **主题归属**：Developer Edition 本地启动可行性。
> **状态**：核验完成。**未启动、未停止任何服务或容器；未修改代码、配置、数据库；未生成密钥；未提交。**
> **权威依据**：端口 / Profile / 环境变量以各服务 `src/main/resources/application*.yml` 为准；基础设施以 `deploy/compose/compose.infrastructure.yaml` 为准；本文只做汇总与判定。
> **维护责任**：工程负责人。**更新触发条件**：任一服务端口、必需环境变量、Profile、数据源写法、Compose 端口映射或 Nacos 客户端版本变化。
> **基线**：分支 `feature/data-service-doris-reader`，HEAD `67ba644c1c37fa968dec22472f14dd37a7ba46bf`（与 `origin/feature/data-service-doris-reader` 同步，ahead 0 / behind 0）。
> **索引登记**：本目录（`docs/investigation/developer-edition/`）整体为未跟踪状态，且既有 `F0-*`、`F1-02B1-R2/R3-*` 均未登记于 `docs/README.md`。本文沿用同一现状，**未修改** `docs/README.md`；是否纳入索引需单独决定。

---

## 0. 结论摘要（先读这一节）

**结论：按仓库当前状态，九个服务在 macOS 宿主机上「无法全部直接启动」。存在 1 个阻断全部九个服务的基础设施缺陷、1 个仅阻断 pipeline 的配置缺陷、2 个阻断特定服务的本机路径缺陷。**

| 级别 | 缺陷 | 影响范围 | 是否需要改仓库 |
|---|---|---|---|
| **P0 阻断（全部九个）** | Nacos 容器只发布了 `8848`，**未发布 gRPC 端口 `9848`**。nacos-client 3.1.1 的命名服务强制走 gRPC，宿主机连不上 → 注册抛异常 → 因 `failFast` 默认 `true` 而**启动失败** | 全部九个（gateway/identity/scheduler 也不例外） | **是**（Compose 端口，2 行） |
| **P0 阻断（pipeline）** | `pipeline` 的 `application.yml` **没有 `spring.datasource.password` 键**，而仓库脚本/模板统一使用 `PIPELINE_DB_PASSWORD`（且 `config-check` 显式**拒绝** `SPRING_DATASOURCE_PASSWORD`）。按仓库自身流程注入密码 → 密码为 `null` → 认证失败 → Flyway 失败 → 启动失败 | pipeline | **是**（1 行） |
| **P0 阻断（worker-runtime）** | `LocalWorkerOutputWriter` 是**无条件** `@Component`，构造期对 `${WORKER_OUTPUT_ROOT:/var/lib/data-platform/worker-output}` 执行 `Files.createDirectories`。macOS 上 `/var/lib` 属 `root:wheel` → `IllegalStateException: Cannot initialize Worker output root` | worker-runtime | 否（用环境变量绕过） |
| **P0 阻断（data-service）** | `local` Profile 启用 `local-file-reader-enabled: true`，`LocalFilePhysicalReader` 构造期对 `local-file-root`（默认同为 `/var/lib/...`）执行 `createDirectories` → `Cannot initialize local-file query root` | data-service（仅 `local` Profile） | 否（用环境变量绕过） |
| **P1 运行态** | `8081–8089` 九个端口**全部被本项目 Docker 容器占用**（12 个容器 Up 12 小时） | 全部九个 | 否（需人工停容器） |
| **P1 地址** | `gateway` → `http://identity:8082/...`、`task-control` → `http://pipeline:8085` 默认值只在 Docker 网络可解析 | gateway、task-control | 否（环境变量绕过） |
| **P1 鉴权** | `identity.api-keys` 默认空数组；`secrets/identity_api_keys.yaml` 只存哈希。且 `IDENTITY_API_KEYS_YAML` 环境变量**不会**绑定到 `identity.api-keys` | identity / gateway（`/api/**` 全 401） | 否（需提供配置文件） |

**已核验可用**：JDK 21（Temurin 21.0.13.1）、Maven Wrapper 3.9.9、`./mvnw -o compile` 全量编译通过、九个模块路径与启动类真实存在、MySQL 六库六账号从宿主机连通、六个库的 Flyway 版本与本地迁移文件**完全一致**、Kafka 14 个 Topic 已预建、Nacos HTTP `8848` 健康且已注册九个容器实例。

**最短修复路径**：补齐 Compose 的 `9848` 端口映射（2 行）+ 给 pipeline 加 `password` 键（1 行），其余全部通过环境变量与本机目录绕过，**不需要改动任何服务的 Java 代码**。

---

## 1. Git 状态（只读）

### 1.1 分支与 HEAD

| 项 | 值 |
|---|---|
| 当前分支 | `feature/data-service-doris-reader` |
| 上游 | `origin/feature/data-service-doris-reader`（ahead 0 / behind 0） |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` |
| HEAD 提交 | `docs(dev): add IDEA local startup guide and shared run configurations` |
| stash | 0 条 |

> **注意**：`docs/investigation/developer-edition/` 下既有的 `F1-02B1-R2`、`F1-02B1-R3` 两份报告自称基线为 `feature/developer-edition` @ `588753b8...`，与**当前实际分支/HEAD 均不一致**。这两份报告同时引用了仓库中**不存在**的权威文档 `F1-02B1-local-config-and-secrets.md`。本文档**未采信**这两份报告的任何结论，全部以当前工作区实际文件为准。

### 1.2 工作区状态（9 个修改 + 19 个未跟踪，0 暂存）

**已修改（未暂存，`M`）**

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

**未跟踪（`??`）**

```
 .env.local.example
 docs/investigation/developer-edition/F0-developer-edition-gap-assessment.md
 docs/investigation/developer-edition/F1-02B1-R2-execution-report.md
 docs/investigation/developer-edition/F1-02B1-R3-targeted-fix-report.md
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

本轮**未执行**任何 `git add` / `commit` / `push` / `reset` / `stash` / `checkout` / `clean`。上述 28 项在工作区中保持核验前的原样。

### 1.3 重要事实：`scripts/dev/**` 与 `.env.local.example` 尚未提交

仓库自带的本地启动工具链（`secrets-gen`、`config-check`、`env`、`compose` 及四个库/测试文件）**全部是未跟踪文件**。这意味着：

- 这些脚本的行为只代表**当前工作区**，不代表任何已提交基线；
- `pipeline` 密码变量的约定（`PIPELINE_DB_PASSWORD`）来自这些未提交脚本，而 `services/pipeline/src/main/resources/application.yml` 是**已提交**文件——两者的矛盾（见 §9.2）是一个真实且尚未解决的冲突。

---

## 2. 九个服务逐项核验

### 2.1 主表（12 项要求逐列对应）

| # | 服务 | Maven module（真实存在） | artifactId | 启动类 | 端口 | Profile |
|---|---|---|---|---|---|---|
| 1 | gateway | `services/gateway` | `gateway-service` | `com.mtx.dataplatform.gateway.Application` | 8081 | 无 |
| 2 | identity | `services/identity` | `identity-service` | `com.mtx.dataplatform.identity.Application` | 8082 | 无 |
| 3 | platform-management | `services/platform-management` | `platform-management-service` | `com.mtx.dataplatform.platformmanagement.Application` | 8083 | 有 `local` |
| 4 | ingestion | `services/ingestion` | `ingestion-service` | `com.mtx.dataplatform.ingestion.Application` | 8084 | 无 |
| 5 | pipeline | `services/pipeline` | `pipeline-service` | `com.mtx.dataplatform.pipeline.Application` | 8085 | 无 |
| 6 | scheduler | `services/scheduler` | `scheduler-service` | `com.mtx.dataplatform.scheduler.Application` | 8086 | 无 |
| 7 | task-control | `services/task-control` | `task-control-service` | `com.mtx.dataplatform.taskcontrol.Application` | 8087 | 无 |
| 8 | worker-runtime | `services/worker-runtime` | `worker-runtime-service` | `com.mtx.dataplatform.workerruntime.Application` | 8088 | 有 `local` |
| 9 | data-service | `services/data-service` | **`data-service`**（无 `-service` 后缀） | `com.mtx.dataplatform.dataservice.Application` | 8089 | 有 `local` |

- 九个 `Application.java` 路径均已用 `find` 逐一确认存在，包名与文件路径一致。
- 九个 `pom.xml` 的 `artifactId` 已逐一读取确认；`data-service` 的命名规律与其他八个不同，写启动命令时易错。
- 端口全部形如 `${SERVER_PORT:80xx}`，默认值即上表。
- **没有任何服务声明 `spring.profiles.active` 或 `spring.profiles.default`**（已 grep 全部 `application*.yml`，仅匹配到 `storage-profiles` 这一无关键）。不指定时运行 Spring 的 `default` 组。
- 仅 `platform-management`、`worker-runtime`、`data-service` 存在 `application-local.yml`。其余六个无 `local` Profile 文件，指定 `local` 也无对应配置。
- `platform-management` 与 `worker-runtime` 另有 `application-dev/prod/test.yml`，三者内容**仅**是 `platform.doris`（`enabled` 默认 `false`、URL/用户名默认空），不是本地启动所需。

### 2.2 数据源 / Kafka / Nacos / 服务间地址

| 服务 | 数据源 URL（默认） | 数据源密码占位符 | Kafka | 服务间 HTTP | 本地文件路径 |
|---|---|---|---|---|---|
| gateway | 无 JDBC | — | 无 | `GATEWAY_IDENTITY_VERIFY_URL` = **`http://identity:8082/internal/auth/verify`**（Docker 名） | 无 |
| identity | 无 JDBC | — | 无 | — | 无 |
| platform-management | `127.0.0.1:3306/platform_management_db` | `${PLATFORM_MANAGEMENT_DB_PASSWORD}` **无默认** | 无 | `TASK_CONTROL_BASE_URL` = `http://127.0.0.1:8087` ✅ | `PLATFORM_MANIFEST_ROOT` = `/var/lib/data-platform/worker-output` ⚠️ |
| ingestion | `127.0.0.1:3306/ingestion_db` | `${INGESTION_DB_PASSWORD}` **无默认** | `127.0.0.1:19092` ✅ | — | 无 |
| pipeline | `127.0.0.1:3306/pipeline_db` | **无 `password` 键**（见 §9.2） | 无 | — | 无 |
| scheduler | 无 JDBC | — | 无 | — | 无 |
| task-control | `127.0.0.1:3306/task_control_db` | `${TASK_CONTROL_DB_PASSWORD}` **无默认** | `127.0.0.1:19092` ✅ | `TASK_CONTROL_PIPELINE_BASE_URL` = **`http://pipeline:8085`**（Docker 名） | 无 |
| worker-runtime | `127.0.0.1:3306/worker_runtime_db` | `${WORKER_RUNTIME_DB_PASSWORD}` **无默认** | `127.0.0.1:19092` ✅ | `WORKER_RUNTIME_INGESTION_BASE_URL` = `http://127.0.0.1:8084` ✅ | `WORKER_OUTPUT_ROOT` = `/var/lib/data-platform/worker-output` ⚠️ |
| data-service | `127.0.0.1:3306/data_service_db` | `${DATA_SERVICE_DB_PASSWORD}` **无默认** | 无 | `PLATFORM_MANAGEMENT_BASE_URL` = `http://127.0.0.1:8083` ✅ | `local-file-root` = `/var/lib/data-platform/worker-output`（`local` Profile）⚠️ |

**Nacos 配置（九个服务完全一致）**

```yaml
spring.cloud.nacos.discovery:
  enabled:      ${NACOS_DISCOVERY_ENABLED:true}
  server-addr:  ${NACOS_SERVER_ADDR:127.0.0.1:8848}
  namespace:    ${NACOS_NAMESPACE:}
  username:     ${NACOS_USERNAME:}
  password:     ${NACOS_PASSWORD:}
```

- 默认地址**已经是** `127.0.0.1:8848`，宿主机可达。
- 当前 `deploy/compose/.env` 为 `NACOS_AUTH_ENABLE=false`，故**无需认证**；`secrets/nacos_username` 与 `secrets/nacos_password` 均为 0 字节，仅在开启认证时才需要。
- ⚠️ **仅 `8848` 可达，`9848`（gRPC）不可达**——这是全部九个服务的阻断点，详见 §9.1。

**Kafka Bootstrap Servers**：`ingestion`、`task-control`、`worker-runtime` 三处均为 `${KAFKA_BOOTSTRAP_SERVERS:127.0.0.1:19092}`，默认值已是宿主机可用地址 ✅。其余六个服务无 Kafka 依赖。

### 2.3 文件存储路径与目录可写性

三个 `/var/lib/data-platform/**` 默认值在 macOS 上**均不可用**（实测 `/var/lib` 为 `root:wheel drwxr-xr-x`，`/var/lib/data-platform` 不存在）：

| 服务 | 绑定属性 | 默认值 | 是否默认生效 | 是否可写 |
|---|---|---|---|---|
| worker-runtime | `worker-runtime.output.root` | `/var/lib/data-platform/worker-output` | **是**（`LocalWorkerOutputWriter` 无条件 `@Component`） | ❌ 阻断 |
| data-service | `platform.data-service.local-file-root` | `/var/lib/data-platform/worker-output` | **仅 `local` Profile**（`local-file-reader-enabled: true`） | ❌ 阻断（local） |
| platform-management | `platform.publication.manifest-registration.local.root` | `/var/lib/data-platform/worker-output` | **否**（`@ConditionalOnProperty(...manifest-registration.enabled=true)`，默认 `false`） | ✅ 默认不装配 |

### 2.4 条件装配的关键事实（决定“能否直接启动”）

| 组件 | 条件 | 默认 | 结论 |
|---|---|---|---|
| `LocalWorkerOutputWriter` | `@Component`（**无条件**） | 生效 | 构造期建目录 → 必须覆盖 `WORKER_OUTPUT_ROOT` |
| `LocalFilePhysicalReader` | `platform.data-service.local-file-reader-enabled=true` | `local` Profile 下为 `true` | 构造期建目录 → 必须覆盖读取根 |
| `LocalFileOutputManifestStore` / `LocalFilePhysicalOutputVerifier` | `platform.publication.manifest-registration.enabled=true` | `false` | 默认不装配，不阻断 |
| `WorkerExecutionPollingLoop` | `worker-runtime.runner.enabled=true` | `false` | 默认不装配；其 `lease-duration` / `heartbeat-interval` 是**无默认值**的 `@Value`，一旦启用必须提供 |
| `MockWorkerExecutor` | `worker-runtime.executor.mock.enabled=true` | `false` | 与 `OrderWorkerExecutor` 互斥 |
| `OrderWorkerExecutor` | `worker-runtime.executor.mock.enabled=false`，`matchIfMissing=true` | **生效** | 二者不会同时存在 |
| 三个 `DorisDataSourceConfiguration` | `platform.doris.enabled=true` | `false` | 默认不建连接池，Doris 不可达不阻断启动 |
| `PhysicalReaderRegistry` | 始终装配 | — | 双向强校验：声明了无 Reader、或有 Reader 未声明，**都会启动失败** |

### 2.5 能否直接通过 Maven 在 macOS 启动

| 服务 | 直接 `mvnw spring-boot:run` | 直接失败原因 |
|---|---|---|
| gateway | ❌ | Nacos gRPC 注册失败（§9.1） |
| identity | ❌ | Nacos gRPC 注册失败 |
| platform-management | ❌ | Nacos gRPC + `PLATFORM_MANAGEMENT_DB_PASSWORD` 无默认值 |
| ingestion | ❌ | Nacos gRPC + `INGESTION_DB_PASSWORD` 无默认值 |
| pipeline | ❌ | Nacos gRPC + 数据源密码无绑定（§9.2） |
| scheduler | ❌ | Nacos gRPC 注册失败 |
| task-control | ❌ | Nacos gRPC + `TASK_CONTROL_DB_PASSWORD` 无默认值 |
| worker-runtime | ❌ | Nacos gRPC + `WORKER_RUNTIME_DB_PASSWORD` + `WORKER_OUTPUT_ROOT` 不可写 |
| data-service | ❌ | Nacos gRPC + `DATA_SERVICE_DB_PASSWORD` + 读取根不可写 |

**九个服务全部无法“直接”启动**。其中 `identity`、`scheduler` 除 Nacos 外无任何其他依赖——只要 Nacos gRPC 打通，这两个可以零额外配置启动。

### 2.6 是否存在必须修复的 Docker 内部地址依赖

| 地址 | 出现位置 | 是否只在 Docker 网络可解析 | 处理 |
|---|---|---|---|
| `http://identity:8082/internal/auth/verify` | `services/gateway/.../application.yml` | **是** | 覆盖 `GATEWAY_IDENTITY_VERIFY_URL` |
| `http://pipeline:8085` | `services/task-control/.../application.yml` | **是** | 覆盖 `TASK_CONTROL_PIPELINE_BASE_URL` |
| `127.0.0.1:19092`（Kafka） | 三处 | 否（已正确） | 无需处理 |
| `127.0.0.1:8083/8084/8087`（服务间） | 三处 | 否（已正确） | 无需处理 |
| `127.0.0.1:3306`（MySQL） | 六处 | 否（已正确） | 无需处理 |
| `mysql:3306` / `kafka:9092` | **仅** `deploy/compose/compose.yaml`（容器内） | 是，但不影响宿主机 | 无需处理 |

**结论：只有 2 个 Docker 内部地址需要覆盖，且都可通过环境变量完成，无需改代码。**

---

## 3. 基础设施核验（只读，未启停任何容器）

### 3.1 当前运行态（`docker ps`，未做任何变更）

12 个容器，同一 Compose project `data-platform`，全部 `Up 12 hours`：

| 容器 | 状态 | 宿主机端口映射 |
|---|---|---|
| `data-platform-mysql-1` | Up (healthy) | `127.0.0.1:3306->3306` |
| `data-platform-kafka-1` | Up (healthy) | `127.0.0.1:19092->19092` |
| `data-platform-nacos-1` | Up (healthy) | `127.0.0.1:8848->8848` ⚠️ **无 9848** |
| `data-platform-gateway-1` | Up | `127.0.0.1:8081->8081` |
| `data-platform-identity-1` | Up | `127.0.0.1:8082->8082` |
| `data-platform-platform-management-1` | Up | `127.0.0.1:8083->8083` |
| `data-platform-ingestion-1` | Up | `127.0.0.1:8084->8084` |
| `data-platform-pipeline-1` | Up | `127.0.0.1:8085->8085` |
| `data-platform-scheduler-1` | Up | `127.0.0.1:8086->8086` |
| `data-platform-task-control-1` | Up | `127.0.0.1:8087->8087` |
| `data-platform-worker-runtime-1` | Up | `127.0.0.1:8088->8088` |
| `data-platform-data-service-1` | Up | `127.0.0.1:8089->8089` |

`docker compose ls` 显示该 project 由**五个**文件组成：
`compose.infrastructure.yaml`、`compose.yaml`、`compose.doris-poc.override.yaml`、`compose.local.override.yaml`、`compose.worker-target.override.yaml`。

> `compose.worker-target.override.yaml` 文件头标注 `Do not commit`，且钉住了具体 Task/Attempt。这是之前某次 POC 联调遗留的会话，Runner 已关闭（不会自动领取任务），但容器仍在运行。**结论：这些容器可能仍被复用，不应视为可随意清理的残留。**

### 3.2 MySQL

| 项 | 实际情况 |
|---|---|
| Compose 服务 | `compose.infrastructure.yaml` → `mysql`（`mysql:8.0.46`） |
| 宿主机映射 | `127.0.0.1:3306:3306`（仅回环） ✅ |
| 卷 | `data-platform-mysql-data`（外部命名卷） |
| 初始化 | `./mysql/init/01-create-databases.sh` 挂载到 `/docker-entrypoint-initdb.d`，**仅首次初始化数据目录时执行** |
| 升级 | `./mysql/upgrade/*.sh` 挂载到 `/opt/data-platform/mysql-upgrade`，需**显式执行**，不属于自动流程 |
| 库 | 6 个业务库 + 6 个 `*_test_db` |
| 账号 | 6 个应用账号 + 3 个 test 账号，`CREATE USER IF NOT EXISTS` + 库级 `GRANT ALL` |
| 密码来源 | 环境变量（`MYSQL_ROOT_PASSWORD` 等 7 个），非 Docker secret |
| 健康检查 | `MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqladmin ping` |

**只读连通性实测（全部 PASS）**

| 库 | 账号 | 结果 |
|---|---|---|
| `platform_management_db` | `platform_management_app` | ✅ OK |
| `ingestion_db` | `ingestion_app` | ✅ OK |
| `pipeline_db` | `pipeline_app` | ✅ OK |
| `task_control_db` | `task_control_app` | ✅ OK |
| `worker_runtime_db` | `worker_runtime_app` | ✅ OK |
| `data_service_db` | `data_service_app` | ✅ OK |
| root（用 `deploy/compose/.env` 的 `MYSQL_ROOT_PASSWORD`） | `root` | ✅ OK |

**Flyway 版本一致性（只读查询 `flyway_schema_history`）——完全一致，无 `Validate failed` 风险**

| 库 | 已应用版本 | 本地迁移文件数 | 一致 |
|---|---|---|---|
| `platform_management_db` | 1,2,5,6,7,8,9,10,11,12,13,14 | 12 | ✅ |
| `ingestion_db` | 1,2 | 2 | ✅ |
| `pipeline_db` | 1 | 1 | ✅ |
| `task_control_db` | 1–7 | 7 | ✅ |
| `worker_runtime_db` | 1–6 | 6 | ✅ |
| `data_service_db` | 1 | 1 | ✅ |

> `platform_management_db` 缺 `V3`、`V4` 是历史遗留跳号，与本地文件集一致，不是问题。

### 3.3 Kafka

| 项 | 实际情况 |
|---|---|
| Compose 服务 | `kafka`（`apache/kafka:4.1.2`，KRaft，单节点） |
| 宿主机映射 | `127.0.0.1:19092:19092`（EXTERNAL listener） ✅ |
| `KAFKA_LISTENERS` | `PLAINTEXT://:9092, CONTROLLER://:9093, EXTERNAL://:19092` |
| **`KAFKA_ADVERTISED_LISTENERS`** | **`PLAINTEXT://kafka:9092, EXTERNAL://localhost:19092`** |
| 自动建 Topic | `KAFKA_AUTO_CREATE_TOPICS_ENABLE=false` |
| Topic 初始化 | 一次性任务 `kafka-topic-init`，`depends_on: kafka: service_healthy`，`--create --if-not-exists` 预建 **10** 个 Topic，并校验分区数与副本数 |
| 默认分区 / 副本 | 3 / 1（可被 `TASK_EXECUTION_REQUEST_TOPIC_PARTITIONS` 等覆盖） |

> **`advertised.listeners` 结论**：宿主机客户端必须使用 `localhost:19092`（即 `127.0.0.1:19092`）。若误用 `9092`，broker 会把地址改写为 `kafka:9092`，宿主机无法解析 → 连接超时。当前三个服务的默认值已正确。

**只读 Topic 实测（14 个，含 4 个历史 Topic）**

预建 10 个：`dp.ingestion.record-accepted.v1`、`dp.ingestion.record-accepted-dead-letter.v1`、`dp.ingestion.business-event.v1`、`dp.task.execution-requested.v1`、`dp.task.execution-succeeded.v1`、`dp.task.execution-failed.v1`、`dp.task.execution-dead-letter.v1`、`dp.task.execution-requested.it.v1`、`dp.task.execution-succeeded.it.v1`、`dp.task.execution-failed.it.v1`。

另存在 4 个非本仓库定义的历史 Topic（`platform.ingestion.accepted.v1`、`platform.task.execute.v1`、`platform.worker.result.v1`、`__consumer_offsets`），不影响启动。

### 3.4 Nacos（关键）

| 项 | 实际情况 |
|---|---|
| Compose 服务 | `nacos`（`nacos/nacos-server:v2.5.1`，`MODE=standalone`） |
| 宿主机映射 | **`127.0.0.1:8848:8848` 仅此一条** ❌ |
| 认证 | `NACOS_AUTH_ENABLE=false`（当前 `.env`） |
| 卷 | `data-platform_nacos-data`（沿用旧 project 卷名） |
| 健康检查 | HTTP `8848/nacos/v1/console/health/readiness` |

**宿主机端口探测**

| 端口 | 结果 | 说明 |
|---|---|---|
| 8848 | **OPEN** | HTTP OpenAPI / 控制台 |
| **9848** | **CLOSED** | **Nacos 2.x/3.x 客户端 gRPC 端口** |
| 9849 | CLOSED | 集群 gRPC（单机不需要） |

**容器内监听（`docker exec ... netstat`，只读）**：`7848`、`8848`、`9848`、`9849` **全部在监听**——即 Nacos 服务端本身正常，缺的只是**宿主机端口发布**。

**客户端端口推导（已实测，非推测）**：nacos-client `3.1.1` 的 `GrpcSdkClient.rpcPortOffset()` 读 `Constants.SDK_GRPC_PORT_DEFAULT_OFFSET`，该常量实测值为 **`1000`**，故客户端连接 `serverAddr + 1000 = 9848`。

**HTTP 与 gRPC 的行为对比（同一时刻实测）**

```
curl http://127.0.0.1:8848/nacos/v1/ns/service/list   -> http=200（正常返回 9 个服务）
nacos-client getServicesOfServer(127.0.0.1:8848)      -> Client not connected, current status:STARTING
                                                         （连续 12 次、60 秒内全部失败）
nacos-client registerInstance(...)                    -> 抛 NacosException: Client not connected
```

**Nacos 中已注册的实例（HTTP 查询）**：9 个服务全部存在，但 IP 均为 Docker 网段 `172.18.0.x`——**是容器实例，不是宿主机实例**。

| 服务 | 实例 IP:端口 |
|---|---|
| gateway | `172.18.0.10:8081` |
| identity | `172.18.0.5:8082` |
| platform-management | `172.18.0.2:8083` |
| ingestion | `172.18.0.3:8084` |
| pipeline | `172.18.0.6:8085` |
| scheduler | `172.18.0.8:8086` |
| task-control | `172.18.0.7:8087` |
| worker-runtime | `172.18.0.11:8088` |
| data-service | `172.18.0.9:8089` |

> 含义：即使解决了 9848，宿主机服务注册后会与容器实例**同名并存**。Gateway 的 8 条 `lb://` 路由会轮询到 `172.18.0.x`（宿主机不可路由），表现为**间歇性失败**。本地联调必须停掉九个应用容器，或使用独立 `NACOS_NAMESPACE` 隔离。

### 3.5 Secret 文件注入方式

| 场景 | 注入方式 |
|---|---|
| **Docker（Compose）** | ① MySQL 密码走**环境变量**（`.env`）；② 应用密码走 Docker `secrets` + `SPRING_CONFIG_IMPORT=optional:configtree:/run/secrets/`，文件名映射为配置键；③ identity 的 API Key 走 `SPRING_CONFIG_ADDITIONAL_LOCATION=optional:file:/run/secrets/identity/api-keys.yaml` |
| **宿主机（Maven / IDEA）** | **无任何自动注入机制**。必须由 shell 环境变量或 Run Configuration 提供 |

**`deploy/compose/secrets/` 现状（只列大小，未读取任何值）**

| 文件 | 大小 | 备注 |
|---|---|---|
| `data_service_db_password` | 64 B | ✅ |
| `identity_api_keys.yaml` | 423 B | ✅ 含 2 个 `enabled: true` 的 key（`local-dev-key`、`s3-test-key`），**只存 SHA-256 哈希** |
| `identity_gateway_token` | 48 B | ✅ |
| `ingestion_db_password` | 64 B | ✅ |
| `nacos-server.env` | 69 B | ✅ 内容为注释占位（认证已关闭） |
| `nacos_password` | **0 B** | 认证关闭，当前不需要 |
| `nacos_username` | **0 B** | 同上 |
| `pipeline_db_password` | 23 B | ✅ |
| `platform.doris.datasource.password` | 0 B | Doris 密码为空，符合预期 |
| `platform_management_db_password` | 27 B | ✅ |
| `task_control_db_password` | 64 B | ✅ |
| `worker_runtime_db_password` | 64 B | ✅ |
| **`mysql_root_password`** | **不存在** | ❌ `scripts/dev/config-check.sh` 要求它存在；但 Compose 走 `.env` 的 `MYSQL_ROOT_PASSWORD`，故当前容器正常 |

### 3.6 现有容器能否复用

| 组件 | 能否直接复用 | 依据 |
|---|---|---|
| MySQL `3306` | ✅ **可以** | healthy；六账号从宿主机全部连通；Flyway 版本一致 |
| Kafka `19092` | ✅ **可以** | healthy；`advertised.listeners` 的 EXTERNAL 已指向 `localhost:19092`；14 Topic 已存在 |
| Nacos `8848` | ⚠️ **HTTP 可以，gRPC 不行** | `8848` 可达但 `9848` 未发布 → 宿主机客户端无法注册/订阅 |
| 九个应用容器 | ❌ **必须停止才能启动宿主机进程** | 独占 `8081–8089`（`lsof` 显示占用者为 `com.docker.backend` pid 1803） |

**只读结论：基础设施（MySQL / Kafka / Nacos）当前 healthy，无需重建；但 Nacos 必须补端口，九个应用容器必须停。**

---

## 4. 九个服务的启动命令

### 4.1 前置（一次）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 1) 确认 JDK 21（实测 openjdk 21.0.13.1 Temurin）
java -version
# 2) 确认 Maven Wrapper（实测 3.9.9，Java 21）
./mvnw -v
# 3) 编译（实测离线可完成，exit 0）
./mvnw -o -B -ntp -DskipTests compile
# 4) 加载本机配置到当前 shell
source scripts/dev/env.sh
```

### 4.2 九个启动命令（模块路径均已核验存在）

```bash
# 1) identity — 8082，无 DB / 无 Kafka
./mvnw -o -B -ntp -pl services/identity spring-boot:run

# 2) scheduler — 8086，无 DB / 无 Kafka
./mvnw -o -B -ntp -pl services/scheduler spring-boot:run

# 3) pipeline — 8085，MySQL（⚠️ 见 §9.2，密码绑定有缺陷）
./mvnw -o -B -ntp -pl services/pipeline spring-boot:run

# 4) platform-management — 8083，MySQL
./mvnw -o -B -ntp -pl services/platform-management spring-boot:run

# 5) ingestion — 8084，MySQL + Kafka
./mvnw -o -B -ntp -pl services/ingestion spring-boot:run

# 6) task-control — 8087，MySQL + Kafka
./mvnw -o -B -ntp -pl services/task-control spring-boot:run

# 7) worker-runtime — 8088，MySQL + Kafka + 可写输出目录
./mvnw -o -B -ntp -pl services/worker-runtime spring-boot:run

# 8) data-service — 8089，MySQL + local Profile
./mvnw -o -B -ntp -pl services/data-service spring-boot:run

# 9) gateway — 8081，Nacos（lb:// 依赖服务发现）
./mvnw -o -B -ntp -pl services/gateway spring-boot:run
```

**需要 `local` Profile 的三个服务**（`local` 只影响 Doris 与文件读取，不影响端口）：

```bash
./mvnw -o -B -ntp -pl services/platform-management spring-boot:run -Dspring-boot.run.profiles=local
./mvnw -o -B -ntp -pl services/worker-runtime       spring-boot:run -Dspring-boot.run.profiles=local
./mvnw -o -B -ntp -pl services/data-service         spring-boot:run -Dspring-boot.run.profiles=local
```

> 也可用 `SPRING_PROFILES_ACTIVE=local`（`.env.local.example` 即采用此方式）。**注意**：`source scripts/dev/env.sh` 会导出 `SPRING_PROFILES_ACTIVE=local`，从而让**九个**服务都激活 `local`；对无 `application-local.yml` 的六个服务无副作用，但会让 data-service 一定启用 `LOCAL_FILE` 读取器（进而要求读取根可写）。

> 环境变量也可用 `-Dspring-boot.run.jvmArguments` 或 `-Dspring-boot.run.arguments` 传入；用 shell 导出的方式最省事。

### 4.3 关于 `java -jar` 的备选路径

九个模块的 `target/*.jar` 已存在（`compile` 后为普通 jar；如需可执行 fat jar 需 `package`）。`deploy/docker/Dockerfile.service` 用的是 `package` 产物 `$MODULE_PATH/target/$ARTIFACT_ID-1.0.0-SNAPSHOT.jar`。宿主机上推荐直接用 `spring-boot:run`，避免 `package` 与 `install` 的时序问题。

---

## 5. 九个服务的准确启动顺序

### 5.1 分层顺序

```
第 0 层  基础设施：MySQL(3306) → Kafka(19092) + kafka-topic-init → Nacos(8848 + 9848)
第 1 层  无依赖：      identity(8082)、scheduler(8086)
第 2 层  仅 MySQL：    pipeline(8085)、platform-management(8083)
第 3 层  MySQL+Kafka： ingestion(8084) → task-control(8087) → worker-runtime(8088)
第 4 层  控制面可读：  data-service(8089)
第 5 层  入口：        gateway(8081)
```

### 5.2 顺序依据

- **启动期硬依赖只有三类**：MySQL（Flyway 在启动时执行）、Nacos（注册，且 `failFast=true` 会让失败变成启动失败）、可写目录（worker-runtime / data-service-local）。
- **运行期 HTTP 调用不阻塞启动**：gateway→identity、task-control→pipeline、data-service→platform-management、worker-runtime→ingestion 均为惰性调用，被调方未就绪时只在真正发请求时失败。
- 因此 **gateway 必须最后启动**（它需要 Nacos 里有下游实例才能路由），其余顺序只要满足“MySQL 先于六个 DB 服务”即可。
- `ingestion` 应在 `task-control` 之前：`task-control` 消费 `dp.ingestion.record-accepted.v1`，`ingestion` 是生产方。反之不会启动失败，但首次事件会积压。
- `worker-runtime` 在 `task-control` 之后：它消费 `dp.task.execution-requested.v1`。

### 5.3 严格顺序清单（含编号）

| 步 | 服务 | 端口 | 就绪判据 |
|---|---|---|---|
| 1 | identity | 8082 | `/actuator/health` = UP |
| 2 | scheduler | 8086 | 同上 |
| 3 | pipeline | 8085 | 同上（`readiness` 含 DB） |
| 4 | platform-management | 8083 | 同上 |
| 5 | ingestion | 8084 | 同上 |
| 6 | task-control | 8087 | 同上 |
| 7 | worker-runtime | 8088 | 同上 |
| 8 | data-service | 8089 | 同上 |
| 9 | gateway | 8081 | 同上 |

---

## 6. 每个服务所需的环境变量

### 6.1 共用（九个服务）

| 变量 | 建议值 | 缺失后果 |
|---|---|---|
| `NACOS_SERVER_ADDR` | `127.0.0.1:8848` | 默认值已正确 |
| `NACOS_DISCOVERY_ENABLED` | `true` | 设 `false` 可跳过注册（但 gateway 的 `lb://` 全部失效） |
| `NACOS_NAMESPACE` | 空 | 建议联调时设为独立命名空间，隔离容器实例 |
| `NACOS_USERNAME` / `NACOS_PASSWORD` | 空 | `NACOS_AUTH_ENABLE=false`，不需要 |
| `SPRING_PROFILES_ACTIVE` | `local`（可选） | 影响 PM / Worker / DS 的 Doris 与文件读取 |

### 6.2 按服务（**必填项缺失即启动失败**）

| 服务 | 变量 | 权威来源 |
|---|---|---|
| platform-management | `PLATFORM_MANAGEMENT_DB_PASSWORD` | `secrets/platform_management_db_password`（27 B） |
| ingestion | `INGESTION_DB_PASSWORD` | `secrets/ingestion_db_password`（64 B） |
| ingestion / task-control / worker-runtime | `KAFKA_BOOTSTRAP_SERVERS` | `127.0.0.1:19092`（默认已正确，建议显式写出） |
| pipeline | `PIPELINE_DB_PASSWORD` | `secrets/pipeline_db_password`（23 B）⚠️ **当前不生效**，见 §9.2 |
| task-control | `TASK_CONTROL_DB_PASSWORD` | `secrets/task_control_db_password`（64 B） |
| task-control | `TASK_CONTROL_PIPELINE_BASE_URL` | `http://127.0.0.1:8085`（默认是 `http://pipeline:8085`） |
| worker-runtime | `WORKER_RUNTIME_DB_PASSWORD` | `secrets/worker_runtime_db_password`（64 B） |
| worker-runtime | `WORKER_OUTPUT_ROOT` | **必填**，如 `$HOME/.data-platform/worker-output` |
| worker-runtime | `WORKER_RUNTIME_INGESTION_BASE_URL` | `http://127.0.0.1:8084`（默认已正确） |
| data-service | `DATA_SERVICE_DB_PASSWORD` | `secrets/data_service_db_password`（64 B） |
| data-service | `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` | 如 `$HOME/.data-platform/data-service` |
| data-service | `PLATFORM_MANAGEMENT_BASE_URL` | `http://127.0.0.1:8083`（默认已正确） |
| gateway | `GATEWAY_IDENTITY_VERIFY_URL` | `http://127.0.0.1:8082/internal/auth/verify` |
| gateway | `IDENTITY_GATEWAY_TOKEN` | `secrets/identity_gateway_token`（48 B） |
| identity | `IDENTITY_GATEWAY_TOKEN` | **必须与 gateway 完全一致** |

> **`WORKER_OUTPUT_ROOT` 与 `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` 的绑定机制不同，但都已实测确认可用**：
> - `WORKER_OUTPUT_ROOT` 是 `application.yml` 里的**显式占位符** `${WORKER_OUTPUT_ROOT:/var/lib/...}`，直接解析。
> - `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` 在 `application-local.yml` 中是**字面量** `local-file-root: /var/lib/...`，靠 Spring `SystemEnvironmentPropertySource` 的 relaxed binding 覆盖。已用 `StandardEnvironment` 实测：
>   ```
>   env PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT -> platform.data-service.local-file-root = <值>   ✅ 生效
>   ```

### 6.3 可选开关（默认关闭）

| 变量 | 默认 | 何时需要 |
|---|---|---|
| `PLATFORM_POC_BOOTSTRAP_ENABLED` | `false` | 验证查询链路（PM 登记 Read Contract、DS 登记 Query Definition） |
| `PLATFORM_MANIFEST_REGISTRATION_ENABLED` | `false` | 验证发布链路（启用 Manifest 登记 + Validation + 物理校验） |
| `PLATFORM_MANIFEST_ROOT` | `/var/lib/...` | 仅在上一项为 `true` 时需要，且须与 Worker 输出目录一致 |
| `WORKER_RUNTIME_RUNNER_ENABLED` | `false` | 需要真实领取任务时 |
| `WORKER_RUNTIME_RUNNER_LEASE_DURATION` | **空（无默认）** | 启用 Runner 后**必须**提供，如 `30s` |
| `WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL` | **空（无默认）** | 启用 Runner 后**必须**提供，如 `5s`，且必须 **小于** `lease-duration` |
| `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED` | `false` | `true`=Mock；`false`=真实 `OrderWorkerExecutor`（两者互斥，`matchIfMissing=true` 使 `false` 成为默认） |
| `DORIS_ENABLED` / `DORIS_JDBC_URL` / `DORIS_USERNAME` / `DORIS_PASSWORD` | `false` / 空 | PM 与 Worker 的 `local` Profile 读这四个 |
| `PLATFORM_DORIS_ENABLED` 等 | `false` | data-service **没有** local Doris 配置块，必须用 Spring 直接绑定名 |

> **`IDENTITY_GATEWAY_TOKEN` 的硬约束**：`gateway.auth.gateway-token` 为空时，`CallerAuthenticationClient.verify()` **直接抛** `IdentityUnavailableException("gateway token is not configured")`（已读源码确认），Gateway 对所有 `/api/**` 返回 503。identity 侧同理。两侧必须同值。

> **`IDENTITY_API_KEYS_YAML` 是一个陷阱**：它出现在 `.env.local.example`、`.run/.env.local.example`、`DP_AUTH_VARS` 中，但实测它**不会**绑定到 `identity.api-keys`：
> ```
> env IDENTITY_API_KEYS_YAML=<keyId>.<secret>
>   -> identity.api-keys      = null
>   -> identity.api-keys.yaml = <keyId>.<secret>     ← 绑到了一个标量键，不是列表
> ```
> 宿主机上要让 `/api/**` 通过鉴权，必须用 `SPRING_CONFIG_ADDITIONAL_LOCATION=file:<repo>/deploy/compose/secrets/identity_api_keys.yaml`（Compose 就是这么做的），而**不是**设这个变量。

---

## 7. 本机配置文件准备方法

### 7.1 方案 A（仓库推荐，当前**不可用**）

仓库推荐 `secrets-gen.sh` 生成单一入口 `<repo>/.env.local`，然后 `source scripts/dev/env.sh`。实测：

```
$ ls .env.local
ls: .env.local: No such file or directory
```

`.env.local` **不存在**，因此 `source scripts/dev/env.sh` 会直接失败。`config-check.sh` 实测 **3 项 FAIL**：

```
[FAIL] .env.local is missing (cp .env.local.example .env.local)
[FAIL] Cannot check variables: .env.local missing
[FAIL] secrets/mysql_root_password is missing or empty (run scripts/dev/secrets-gen.sh)
[WARN] secrets directory mode is 755, expected 700
[FAIL] Configuration check failed (failures=3 warnings=1)
```

> 注意：`secrets-gen.sh` 是**写操作**（会生成密钥），本轮按禁止事项**未执行**。若执行，`assert_generation_allowed()` 会检测 `data-platform-mysql-data` 卷**已存在**而**失败关闭**（除非显式传 `--confirm-fresh-env`）——这是正确行为，因为现有 MySQL 卷里的账号密码已经和 `secrets/` 一致。

### 7.2 方案 B（当前唯一可行，不生成任何新密钥）

**不要**运行 `secrets-gen.sh`（会尝试重新生成密码，与已有数据卷冲突风险）。改为从**已存在的** `secrets/` 文件读取：

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform
SEC="$PWD/deploy/compose/secrets"

export PLATFORM_MANAGEMENT_DB_PASSWORD="$(cat "$SEC/platform_management_db_password")"
export INGESTION_DB_PASSWORD="$(cat "$SEC/ingestion_db_password")"
export TASK_CONTROL_DB_PASSWORD="$(cat "$SEC/task_control_db_password")"
export WORKER_RUNTIME_DB_PASSWORD="$(cat "$SEC/worker_runtime_db_password")"
export DATA_SERVICE_DB_PASSWORD="$(cat "$SEC/data_service_db_password")"
export IDENTITY_GATEWAY_TOKEN="$(cat "$SEC/identity_gateway_token")"

# pipeline：见 §9.2。当前 application.yml 无 password 键，
# 只有 SPRING_DATASOURCE_PASSWORD 能真正生效（但被 config-check 判为 legacy）。
export SPRING_DATASOURCE_PASSWORD="$(cat "$SEC/pipeline_db_password")"

# 共用
export NACOS_SERVER_ADDR=127.0.0.1:8848
export NACOS_DISCOVERY_ENABLED=true
export KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:19092

# 宿主机地址覆盖（Docker 内部名 → 回环）
export GATEWAY_IDENTITY_VERIFY_URL=http://127.0.0.1:8082/internal/auth/verify
export TASK_CONTROL_PIPELINE_BASE_URL=http://127.0.0.1:8085
export WORKER_RUNTIME_INGESTION_BASE_URL=http://127.0.0.1:8084
export PLATFORM_MANAGEMENT_BASE_URL=http://127.0.0.1:8083
export TASK_CONTROL_BASE_URL=http://127.0.0.1:8087

# 可写目录（三者默认独立；端到端联调时改为同一目录）
export WORKER_OUTPUT_ROOT="$HOME/.data-platform/worker-output"
export PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT="$HOME/.data-platform/data-service"
export PLATFORM_MANIFEST_ROOT="$HOME/.data-platform/manifests"

# identity 的 API Key 凭证表（不是 IDENTITY_API_KEYS_YAML！）
export SPRING_CONFIG_ADDITIONAL_LOCATION="file:$SEC/identity_api_keys.yaml"
```

> 三个目录在服务启动时由 `Files.createDirectories` 自动创建，无需手工 `mkdir`。`$HOME` 下可写（实测 `/var/lib` 不可写、`$HOME` 可写）。

### 7.3 方案 C（IDEA）

`.run/` 下已有九个 Run Configuration + 一个 `ALL-services` Compound。核验结果：

| 项 | 状态 |
|---|---|
| 配置文件数量 | 9 个单服务 + 1 个 Compound |
| `module` 与 artifactId 一致 | ✅ 9/9（`data-service` 正确写作 `data-service`） |
| `SPRING_BOOT_MAIN_CLASS` 与源码一致 | ✅ 9/9 |
| `SERVER_PORT` 与 yml 默认值一致 | ✅ 9/9（8081–8089） |
| `ACTIVE_PROFILES` | ✅ 仅 PM / Worker / DS 为 `local` |
| `ALTERNATIVE_JRE_PATH` | `temurin-21`，且 `.idea/misc.xml` 的 `project-jdk-name` 也是 `temurin-21`、`languageLevel=JDK_21` → **一致，无“SDK 未注册”问题** |
| 敏感值 | ✅ 无任何密码 / Token（EnvFile 插件扩展为 `IS_ENABLED=false`） |
| 覆盖了 Docker 内部名 | ✅ gateway、task-control 均已改 `127.0.0.1` |
| 覆盖了不可写目录 | ✅ worker-runtime、data-service、PM 均指向 `$USER_HOME$/.data-platform/*` |

> **`.run/` 的缺口**：九个配置**都不包含**六个 DB 密码与 `IDENTITY_GATEWAY_TOKEN`（正确做法），但也没有配置 `SPRING_CONFIG_ADDITIONAL_LOCATION`，因此 identity 在 IDEA 下不会有任何 API Key 凭证。且 `IDENTITY_API_KEYS_YAML` 不在任何 `.run.xml` 中（即使加上也无效，见 §6.3）。
>
> 另外 `docs/development/idea-local-startup-guide.md` 已**过时**：它称 `ALTERNATIVE_JRE_PATH=21` 且 SDK 未注册、称 `.idea/misc.xml` 为 `JDK_25`/`temurin-25`——实测均已变为 `temurin-21`/`JDK_21`。该文档同时仍主张 `pipeline` 用 `SPRING_DATASOURCE_PASSWORD`，与 `scripts/dev/config-check.sh` 的“拒绝该变量”相矛盾。**该文档不可作为本轮依据。**

---

## 8. 检查命令

### 8.1 基础设施检查（全部只读）

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 容器状态
docker ps --format '{{.Names}}\t{{.Status}}\t{{.Ports}}'

# 端口可达性（关键：9848 必须 OPEN）
for p in 3306 19092 8848 9848 9849; do
  printf '%s ' $p; nc -z -G 1 127.0.0.1 $p && echo OPEN || echo CLOSED
done

# MySQL：六库六账号连通
for db in platform_management_db ingestion_db pipeline_db task_control_db worker_runtime_db data_service_db; do
  u="$(echo $db | sed 's/_db$//')_app"; f="$(echo $db | sed 's/_db$//')_db_password"
  printf '%-26s ' "$db"
  MYSQL_PWD="$(cat deploy/compose/secrets/$f)" \
    mysql --protocol=TCP -h127.0.0.1 -P3306 -u"$u" -D "$db" -N -B -e "SELECT 1" >/dev/null 2>&1 \
    && echo OK || echo FAIL
done

# MySQL：Flyway 已应用版本（应与本地迁移文件一致）
for db in platform_management_db ingestion_db pipeline_db task_control_db worker_runtime_db data_service_db; do
  u="$(echo $db | sed 's/_db$//')_app"; f="$(echo $db | sed 's/_db$//')_db_password"
  printf '%-26s ' "$db"
  MYSQL_PWD="$(cat deploy/compose/secrets/$f)" \
    mysql --protocol=TCP -h127.0.0.1 -P3306 -u"$u" -D "$db" -N -B \
    -e "SELECT GROUP_CONCAT(version ORDER BY CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1 AND version IS NOT NULL" 2>/dev/null
done

# Kafka：Topic 清单（期望 14 个，含 10 个预建）
docker exec data-platform-kafka-1 /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server localhost:9092 --list | sort

# Nacos：HTTP 健康 + 已注册服务（期望 count=9）
curl -s http://127.0.0.1:8848/nacos/v1/console/health/readiness -w " http=%{http_code}\n"
curl -s "http://127.0.0.1:8848/nacos/v1/ns/service/list?pageNo=1&pageSize=20" -w " http=%{http_code}\n"

# Nacos：容器内监听端口（期望 7848/8848/9848/9849）
docker exec data-platform-nacos-1 sh -c 'netstat -ltn 2>/dev/null || ss -ltn'

# 端口占用者（启动前必须为空）
lsof -nP -iTCP:8081-8089 -sTCP:LISTEN

# 本机配置检查（只读）
bash scripts/dev/config-check.sh
```

### 8.2 宿主机前置检查

```bash
java -version                                    # 期望 21.x
./mvnw -v                                        # 期望 Maven 3.9.9 + Java 21
./mvnw -o -B -ntp -DskipTests compile            # 期望 exit 0
test -w "$HOME" && echo "HOME writable"          # 三个输出目录的父目录
test -w /var/lib && echo "/var/lib writable" || echo "/var/lib NOT writable"   # 期望 NOT writable
```

---

## 9. 无法直接启动的具体原因

### 9.1 【P0·全部九个】Nacos gRPC 端口 9848 未发布到宿主机

**证据链（全部实测，非推断）**

1. `deploy/compose/compose.infrastructure.yaml` 的 `nacos.ports` **只有一条**：
   ```yaml
   ports:
     - "127.0.0.1:8848:8848"
   ```
2. 宿主机探测：`8848` OPEN，**`9848` CLOSED**，`9849` CLOSED。
3. 容器内探测：Nacos 进程**确实在监听** `7848/8848/9848/9849` → 服务端正常，缺的只是端口发布。
4. 客户端版本：`com.alibaba.nacos:nacos-client:3.1.1`（由 `spring-cloud-starter-alibaba-nacos-discovery:2025.1.0.0` 引入，`dependency:tree` 实测）。
5. 客户端端口推导：`GrpcSdkClient.rpcPortOffset()` 读 `Constants.SDK_GRPC_PORT_DEFAULT_OFFSET`，**实测值 `1000`** → 连接 `8848 + 1000 = 9848`。
6. 行为实测（同一时刻，HTTP 通而 gRPC 不通）：
   ```
   curl  http://127.0.0.1:8848/nacos/v1/ns/service/list   -> http=200
   nacos-client getServicesOfServer(...)                  -> Client not connected, current status:STARTING
                                                             （连续 12 次 / 60 秒全部失败）
   nacos-client registerInstance(...)                     -> NacosException: Client not connected
   ```
7. `NacosServiceRegistry.register()` 字节码确认：捕获异常后读 `isFailFast()`，为 `true` 时执行 `log.error` + `ReflectionUtils.rethrowRuntimeException`（抛出 → 上下文启动失败）；为 `false` 才只记 warn。
8. `NacosDiscoveryProperties` 构造函数字节码确认：`failFast` **默认 `iconst_1`（`true`）**。

**结论**：九个服务在宿主机启动时，`NacosServiceRegistry.register()` 必然抛异常，且 `failFast=true` 使其升级为**启动失败**。这是**唯一**能同时阻断 `identity` 与 `scheduler`（两者无 DB、无 Kafka）的原因。

**为什么容器里能跑**：容器之间走 `data-platform_platform` 网络，`172.18.0.x:9848` 直连，不经过宿主机端口映射。

### 9.2 【P0·pipeline】数据源密码键缺失，且仓库脚本与其冲突

**事实**

- `services/pipeline/src/main/resources/application.yml` 的 `spring.datasource` **只有** `url`、`username`、`hikari`，**没有 `password` 键**（已在当前分支与 `feature/developer-edition` 两个分支分别确认）。
- Spring 环境实测：
  ```
  env PIPELINE_DB_PASSWORD       -> spring.datasource.password = null
  env SPRING_DATASOURCE_PASSWORD -> spring.datasource.password = DUMMY
  ```
- 无密码连接实测：`ERROR 1045 (28000): Access denied for user 'pipeline_app'@'...' (using password: NO)`。
- 而仓库当前工作区的脚本与模板**统一使用 `PIPELINE_DB_PASSWORD`**：
  - `.env.local.example:70`、`.run/.env.local.example:31`
  - `scripts/dev/lib/dev-env.sh` 的 `DP_DB_VARS` / `DP_REQUIRED_VARS` / `DP_MIRRORED_VARS`
  - `scripts/dev/config-check.sh` 把它列为必需项，并**显式拒绝** `SPRING_DATASOURCE_PASSWORD`：
    ```
    fail "SPRING_DATASOURCE_PASSWORD is set; use PIPELINE_DB_PASSWORD only (see F1-02B1)"
    ```

**后果**：严格遵循仓库自身流程（注入 `PIPELINE_DB_PASSWORD`）→ 密码为 `null` → HikariCP 以空密码连接 → 认证失败 → Flyway 无法建连 → **pipeline 启动失败**。改用 `SPRING_DATASOURCE_PASSWORD` 能启动，但会被 `config-check.sh` 判为配置错误。

**为什么容器里能跑**：Compose 用 Docker secret 把 `secrets/pipeline_db_password` 挂到 `/run/secrets/spring.datasource.password`，经 `SPRING_CONFIG_IMPORT=optional:configtree:/run/secrets/` 直接注入 `spring.datasource.password`，**绕过了环境变量**。已在容器 `docker inspect` 中确认该挂载存在。

**这是本轮唯一“必须改仓库”的功能性缺陷。**

### 9.3 【P0·worker-runtime】输出根目录在 macOS 不可写

`LocalWorkerOutputWriter` 是**无条件** `@Component`，构造期执行：

```java
Path configuredRoot = Path.of(root).toAbsolutePath().normalize();
Files.createDirectories(configuredRoot);          // ← 此处失败
...
} catch (IOException | RuntimeException e) {
    throw new IllegalStateException("Cannot initialize Worker output root", e);
}
```

实测：`/var/lib` 为 `root:wheel drwxr-xr-x`，`/var/lib/data-platform` 不存在，普通用户无法创建 → `IllegalStateException` → 启动失败。

**绕过**：`WORKER_OUTPUT_ROOT=$HOME/.data-platform/worker-output`（`$HOME` 可写，已确认）。无需改代码。

### 9.4 【P0·data-service(local)】读取根目录在 macOS 不可写

`application-local.yml` 设 `local-file-reader-enabled: true`，`LocalFilePhysicalReader` 构造期对 `local-file-root` 执行 `Files.createDirectories` → `Cannot initialize local-file query root`。

**绕过**：`PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT=$HOME/.data-platform/data-service`（relaxed binding 已实测生效）。或者不激活 `local` Profile（但那样 `storage-profiles` 为空数组，查询能力不可用）。

> **注意 `PhysicalReaderRegistry` 的双向强校验**：`local` Profile 声明 `LOCAL_FILE/local-worker-output-v1`，必须有且仅有一个对应 Reader。若同时开 `PLATFORM_DORIS_ENABLED=true`，Doris Reader 会因“已注册但未声明”而**启动失败**。

### 9.5 【P1】端口 8081–8089 全部被容器占用

`lsof -nP -iTCP:8081-8089 -sTCP:LISTEN` 显示九个端口占用者均为 `com.docker.backend`（pid 1803）。宿主机进程会得到 `Port 8081 was already in use`。

**处理（需人工授权，本轮未执行）**：只停九个**应用**容器，保留 `mysql`/`kafka`/`nacos`：

```bash
docker compose \
  -f deploy/compose/compose.infrastructure.yaml \
  -f deploy/compose/compose.yaml \
  -f deploy/compose/compose.doris-poc.override.yaml \
  -f deploy/compose/compose.local.override.yaml \
  -f deploy/compose/compose.worker-target.override.yaml \
  stop gateway identity platform-management ingestion pipeline scheduler task-control worker-runtime data-service
```

> 用 `stop` 而非 `down`，保留容器与卷。停之前建议 `docker logs --tail 50 data-platform-worker-runtime-1` 确认无进行中的 POC 任务。

### 9.6 【P1】Docker 内部主机名

`gateway` 默认 `http://identity:8082/internal/auth/verify`、`task-control` 默认 `http://pipeline:8085`，在宿主机不可解析。**不阻断启动**（惰性调用），但会让对应链路必然失败。

**绕过**：环境变量覆盖（§6.2）。`.run/` 已覆盖这两项。

### 9.7 【P1】identity 无可用 API Key 凭证

- `identity.api-keys` 默认 `[]`（yml 中显式为空数组，注释说明“避免内置测试密钥被误当成生产默认值”）。
- `secrets/identity_api_keys.yaml` 含 2 个 `enabled: true` 的条目，但**只存 SHA-256 哈希**，明文不可反推。
- `IDENTITY_API_KEYS_YAML` 环境变量**不会**绑定到 `identity.api-keys`（实测绑到 `identity.api-keys.yaml` 标量键）。

**后果**：宿主机启动的 identity 对任何 `X-Api-Key` 都返回 401，`/api/**` 全链路不可用。

**绕过**：`SPRING_CONFIG_ADDITIONAL_LOCATION=file:<repo>/deploy/compose/secrets/identity_api_keys.yaml`（与 Compose 一致）。若还需要明文 secret，只能重新生成一组（属“生成密钥”，本轮禁止）。

### 9.8 【P2】`secrets/mysql_root_password` 缺失、`.env.local` 缺失

仅影响 `scripts/dev/config-check.sh`，**不影响**当前运行中的 Compose 栈（MySQL root 密码来自 `deploy/compose/.env`，实测可登录）。修复方式是补文件或调整脚本要求，不阻断服务启动。

### 9.9 【P2】`deploy/environments/.env.local` 是一个容易误用的旧文件

该文件存在，内容为：

```
SPRING_PROFILES_ACTIVE=local
DORIS_ENABLED=true
DORIS_JDBC_URL=jdbc:mysql://192.168.0.198:9030/data_platform_poc
DORIS_USERNAME=root
DORIS_PASSWORD=
DORIS_CONNECTION_TIMEOUT=5000
DORIS_IT_ENABLED=true
```

它与 Developer Edition 的单一入口 `<repo>/.env.local` **不是同一个文件**。若误 `source` 它，会打开 `DORIS_ENABLED=true`，进而让 data-service 的 `local` Profile 触发 `PhysicalReaderRegistry` 的“已注册但未声明”校验而**启动失败**。

> Doris 可达性实测：`192.168.0.198:9030` 当前 **OPEN**（与旧文档所称“不可达”不同），`127.0.0.1:9030` CLOSED。但默认 `enabled=false`，本轮不依赖。

---

## 10. 必须修改项与可暂时绕过项

### 10.1 必须修改（不改则无法达成“九服务全部在宿主机运行”）

| # | 修改项 | 文件 | 改动量 | 说明 |
|---|---|---|---|---|
| **M1** | Nacos 增加 gRPC 端口发布 | `deploy/compose/compose.infrastructure.yaml` | **+2 行** | 在 `nacos.ports` 下加 `"127.0.0.1:9848:9848"`（可选再加 `9849`）。**这是唯一阻断全部九个服务的缺陷。** 改后需重建 nacos 容器才能生效（属容器操作，本轮未执行） |
| **M2** | pipeline 数据源密码键 | `services/pipeline/src/main/resources/application.yml` | **+1 行** | 在 `spring.datasource` 下加 `password: ${PIPELINE_DB_PASSWORD}`，与其余五个服务写法一致。这是**推荐方案**（改 1 行代码配置，使仓库脚本、模板、`config-check` 的自洽性成立）。备选方案是反向改 4 个脚本/模板文件，改动面更大且与已提交的 Compose 约定冲突 |

> M1 与 M2 合计 **3 行**。二者都是“使配置自洽”，不是新增能力。

### 10.2 可暂时绕过（无需改仓库，仅需环境变量或人工操作）

| # | 项 | 绕过方式 | 代价 |
|---|---|---|---|
| **B1** | `/var/lib/data-platform/worker-output` 不可写 | `WORKER_OUTPUT_ROOT=$HOME/.data-platform/worker-output` | 无 |
| **B2** | data-service `local` 读取根不可写 | `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT=$HOME/.data-platform/data-service` | 无 |
| **B3** | `8081–8089` 被容器占用 | 人工 `docker compose ... stop` 九个应用容器 | 需授权；容器可 `start` 恢复 |
| **B4** | gateway → `identity:8082` | `GATEWAY_IDENTITY_VERIFY_URL=http://127.0.0.1:8082/internal/auth/verify` | 无 |
| **B5** | task-control → `pipeline:8085` | `TASK_CONTROL_PIPELINE_BASE_URL=http://127.0.0.1:8085` | 无 |
| **B6** | 六个 DB 密码无默认值 | 从 `secrets/*` 读入环境（§7.2） | 无（不生成新密钥） |
| **B7** | identity 无 API Key 凭证 | `SPRING_CONFIG_ADDITIONAL_LOCATION=file:.../identity_api_keys.yaml` | `/api/**` 仍需要明文 secret 才能调用 |
| **B8** | Nacos 中容器实例与宿主实例同名 | `NACOS_NAMESPACE=<独立命名空间>`，或停掉应用容器 | 无 |
| **B9** | 若 M1 暂不做 | `NACOS_DISCOVERY_ENABLED=false` | **九个服务可启动但完全不注册**；gateway 的 8 条 `lb://` 路由全部失效，跨服务调用退化为直连地址 |

> **B9 是一个重要退路**：如果短期不能改 Compose，`NACOS_DISCOVERY_ENABLED=false` 可以让九个进程都起来（因为 `@ConditionalOnNacosDiscoveryEnabled` 会跳过 `NacosServiceRegistryAutoConfiguration`，不触发注册）。但这不是“达成目标”——目标要求服务发现可用。

### 10.3 明确**不需要**修改的项（避免过度修复）

- 六个服务的 `${XXX_DB_PASSWORD}` 无默认值 —— 这是**有意的安全设计**，不是缺陷。
- `NACOS_USERNAME` / `NACOS_PASSWORD` 为空 —— 认证关闭时的正确状态。
- `/var/lib/data-platform/**` 的应用默认值 —— 生产/容器环境的正确默认值，应由环境变量覆盖，**不建议**改成 `$HOME`。
- `platform-management` 的 Manifest 根不可写 —— 默认 `manifest-registration.enabled=false`，相关 Bean 不装配，不阻断。
- Doris 相关配置 —— 默认关闭，不阻断。
- `WorkerExecutionPollingLoop` 的 `lease-duration` 无默认值 —— 只在 `runner.enabled=true` 时实例化，默认不触发。

---

## 11. 预计修改量

| 类别 | 文件数 | 行数 | 风险 |
|---|---|---|---|
| **M1** Nacos 端口 | 1 | +2 | 低。需重建 nacos 容器；`data-platform_nacos-data` 卷复用，服务注册信息为临时节点，重建后容器实例会重新注册 |
| **M2** pipeline 密码键 | 1 | +1 | 低。与其余五服务写法对齐；Compose 路径因 configtree 优先级更高而不受影响 |
| **合计（必须）** | **2** | **+3** | — |
| 环境变量脚本（可选，非必须） | 0–1 | 0（§7.2 可直接粘贴到 shell 或 `~/.zshrc`） | 低 |
| 文档同步（可选） | 1 | 若干 | 低。`docs/development/idea-local-startup-guide.md` 已过时（JDK 名称、pipeline 变量名），建议单独评审后更新 |

**不改动**：九个服务的任何 Java 代码、任何 `Application.java`、任何 Flyway 迁移、任何数据库结构、任何 `scripts/dev/**`（本轮只读）。

**若选择“零改仓库”路线**：可用 `NACOS_DISCOVERY_ENABLED=false`（B9）让九个进程启动，代价是服务发现与 gateway 路由完全不可用，**不满足任务目标**。因此 M1 实质上是必需的。

---

## 12. Git 最终状态

核验结束时（与本轮开始时**完全一致**，未做任何 Git 写操作）：

| 项 | 值 |
|---|---|
| 分支 | `feature/data-service-doris-reader` |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf`（未变更） |
| 上游同步 | ahead 0 / behind 0 |
| 暂存区 | **空** |
| 已修改未暂存 | **9** |
| 未跟踪 | **19**（+ 本次新增的本文档 = 20） |
| stash | 0 |
| Git 写操作 | **无**（无 `add` / `commit` / `push` / `reset` / `stash` / `checkout` / `clean`） |

本轮唯一写入的文件：

```
docs/investigation/developer-edition/macOS-manual-start-readiness.md   （新增）
```

**未修改**：任何 `services/**` 源码与 `application*.yml`、任何 `deploy/**`（Compose / secrets / 脚本）、任何 `scripts/**`、`.run/**`、`docs/README.md`、`.gitignore`、数据库、容器。

---

## 13. 本轮未执行 / 未验证事项（不得视为通过）

| 项 | 状态 | 说明 |
|---|---|---|
| 九个服务实际启动 | **NOT RUN** | 任务禁止启动服务。§2.5 的“无法启动”结论来自静态配置 + 独立的 Nacos/Spring/MySQL 探针，不是启动日志 |
| 停止九个应用容器 | **NOT RUN** | 需授权 |
| `secrets-gen.sh` | **NOT RUN** | 属生成密钥，任务禁止 |
| 任何数据库写操作 | **NOT RUN** | 仅 `SELECT` / `information_schema` / `flyway_schema_history` 只读查询 |
| 容器启停/重建 | **NOT RUN** | 仅 `docker ps` / `docker compose ls` / `docker inspect` / `docker exec netstat` / `kafka-topics --list`（全只读） |
| Doris 实际连接 | **NOT RUN** | 仅端口探测（`192.168.0.198:9030` OPEN） |
| 端到端业务链路 | **NOT RUN** | 依赖服务启动 |
| M1 / M2 修复后的启动验证 | **NOT RUN** | 属下一阶段 |
| Windows / PowerShell | **NOT RUN** | 本机无 Windows |

**一处需修正的历史陈述**：`docs/investigation/developer-edition/F0-developer-edition-gap-assessment.md` 与 `F1-02B1-R2` 报告称“Doris `192.168.0.198:9030` 不可达”。本轮实测该端口 **OPEN**。该差异可能源于时间点不同（Doris 主机可能已开机），不影响本文结论（Doris 默认关闭）。

---

## 14. 一句话总结

**基础设施（MySQL / Kafka）已就绪且可直接复用；Nacos 只差一个 `9848` 端口发布；pipeline 只差一个 `password` 键；worker-runtime 与 data-service 只需两个环境变量指向 `$HOME`。改 3 行、设 12 个环境变量、停 9 个容器，九个服务即可在 macOS 宿主机运行。**
