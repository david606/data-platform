# F1-06 执行报告：macOS 宿主机九个 Java 服务启动与逐项验证

> **文档类型**：阶段执行记录（**派生材料**，非权威设计）。
> **最终结论**：**BLOCKED**。第 1–3 个服务（Identity / Scheduler / Pipeline）启动并逐项通过验收；第 4 个服务（Platform Management）因**本地 Maven 仓库构件过期**（`platform-contracts` jar 缺少已提交的 `DatasetCatalog` 等类）而启动失败。按任务书要求**立即停止后续服务启动**，未自行修复、未重启、未修改任何配置或代码。
> **依据**：[F1-04 宿主机启动计划](F1-04-host-start-plan.md)、[F1-05 执行报告](F1-05-execution-report.md)。
> **关联权威文档**：各服务 `services/*/src/main/resources/application*.yml`（端口/Profile/变量契约本体）、`platform-contracts/pom.xml`（构件定义本体）。本报告不重新定义任何契约。

---

## 0. 结论摘要

| 项 | 结果 |
|---|---|
| **最终判定** | **BLOCKED** |
| 成功启动并通过全部验收的服务 | **3 / 9** — Identity(8082)、Scheduler(8086)、Pipeline(8085) |
| 启动失败的服务 | **1** — Platform Management(8083)，`NoClassDefFoundError: DatasetCatalog` |
| 未尝试启动的服务 | **5** — Ingestion、Task Control、Worker Runtime、Data Service、Gateway |
| 失败根因 | `~/.m2/repository/com/mtx/dataplatform/platform-contracts/1.0.0-SNAPSHOT/*.jar` 构建于 **2026-12-19 21:10**，早于提交 `2aa516e`（**2026-12-20 08:12**）引入的 `contracts.catalog` 包。`-pl <module>` 单模块启动不参与 reactor，依赖从本地仓库解析 → 拿到旧 jar → `ClassNotFoundException` |
| 是否会扩散 | **是**。Platform Management 与 Data Service 引用 `catalog`；Worker Runtime 引用 `CanonicalRow`/`ClaimOutputSchema`/`ClaimOutputContentParser`。三者都会失败 |
| 基础设施是否受影响 | **否**。MySQL/Kafka/Nacos 容器 ID 与状态完全未变；卷 24 → 24 |
| 仓库是否被修改 | **否**。未改任何文件（本报告除外），未提交、未推送 |
| 是否需要额外授权才能继续 | **是**。修复需执行 `./mvnw -pl platform-contracts -am install`（向本地仓库写入构件），超出本任务授权范围 |

---

## 1. Git 分支、HEAD、执行前后工作区状态

### 1.1 执行前（实测）

| 项 | 值 |
|---|---|
| 分支 | `feature/data-service-doris-reader` |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` |
| 暂存区 | 空 |
| 已修改未暂存（`M`） | **10** |
| 未跟踪（`??`，`-uall` 展开） | **23** |
| stash | 0 |

**与 F1-05 报告结尾的一致性**：`M`=10、`??`=23 **完全一致**（23 = F1-05 结束时 22 + F1-05 报告自身）。**前置状态与报告一致，未触发「前置状态不一致」停止条件。**

### 1.2 执行后（实测）

| 项 | 执行前 | 执行后 | 变化 |
|---|---|---|---|
| 分支 | `feature/data-service-doris-reader` | 同 | **无** |
| HEAD | `67ba644c…` | `67ba644c…` | **无** |
| 暂存区 | 空 | 空 | **无** |
| `M` | 10 | **10** | **无** |
| `??` | 23 | **24** | **+1（本报告）** |

**Git 写操作：零。** 未执行 `add` / `commit` / `push` / `reset` / `stash` / `checkout` / `clean`。工作区除本报告外未新增、未修改、未删除任何文件。

---

## 2. 基础设施运行状态及容器 ID

### 2.1 执行前（只读核实）

| 容器 | 容器 ID（前 12） | 状态 | 判定 |
|---|---|---|---|
| `data-platform-mysql-1` | `476c1caaf75b` | `running (healthy)` | ✅ 符合预期 |
| `data-platform-kafka-1` | `2c47d21f48c1` | `running (healthy)` | ✅ 符合预期 |
| `data-platform-nacos-1` | `e333a5dbaaa8` | `running (healthy)` | ✅ 符合预期（F1-05 重建后的新 ID） |
| `data-platform-kafka-topic-init-1` | `c3ae5469d57d` | `exited (0)` | ✅ 符合预期 |

**端口**：`8848` OPEN、**`9848` OPEN**（F1-05A 成果仍生效）。

### 2.2 九个应用容器（执行前，均为 `exited`）

| 容器 | 状态 |
|---|---|
| gateway / identity / platform-management / ingestion / pipeline / scheduler / task-control / worker-runtime / data-service | 全部 `exited` |

### 2.3 孤儿容器（保留）

```
ORPHAN 669b26c81dae6356b7bcf96acbd627f9a787c0d39f4780a4e7beb9afec1f8d0f created /1a3ce021469a_data-platform-pipeline-1
```

✅ 保留，状态 `created`，未被触碰。

### 2.4 端口与进程前置检查

- `lsof -nP -iTCP:8081-8089 -sTCP:LISTEN` → **count=0**
- `nc` 探测 8081–8089 → **全部 CLOSED**
- `pgrep java` → 仅 1 个进程：IntelliJ IDEA 的 JPS 构建守护进程（`org.jetbrains.jps.cmdline.BuildMain`），**非本工程服务**

✅ 前置条件全部满足。

### 2.5 执行后（基础设施未变）

| 容器 | 容器 ID（前 12） | 状态 | 与执行前对比 |
|---|---|---|---|
| `data-platform-mysql-1` | `476c1caaf75b` | `running (healthy)` | **完全一致** |
| `data-platform-kafka-1` | `2c47d21f48c1` | `running (healthy)` | **完全一致** |
| `data-platform-nacos-1` | `e333a5dbaaa8` | `running (healthy)` | **完全一致** |
| `data-platform-kafka-topic-init-1` | `c3ae5469d57d` | `exited (0)` | **完全一致** |
| Volume 总数 | — | **24 → 24** | **未增未减** |

---

## 3. 工具链与启动参数核实

| 项 | 实测 |
|---|---|
| JDK | `openjdk 21.0.13.1` Temurin |
| Maven Wrapper | `Apache Maven 3.9.9`，Java 21.0.13.1 |
| 全量编译 | `./mvnw -o -B -ntp -DskipTests compile` → **BUILD SUCCESS**（15 个模块，0.93 s） |

**九个模块与 artifactId（逐一读取 `pom.xml`，非猜测）**

| 服务 | module | artifactId | 启动类 | 端口 |
|---|---|---|---|---|
| identity | `services/identity` | `identity-service` | `com.mtx.dataplatform.identity.Application` | 8082 |
| scheduler | `services/scheduler` | `scheduler-service` | `com.mtx.dataplatform.scheduler.Application` | 8086 |
| pipeline | `services/pipeline` | `pipeline-service` | `com.mtx.dataplatform.pipeline.Application` | 8085 |
| platform-management | `services/platform-management` | `platform-management-service` | `com.mtx.dataplatform.platformmanagement.Application` | 8083 |
| ingestion | `services/ingestion` | `ingestion-service` | `com.mtx.dataplatform.ingestion.Application` | 8084 |
| task-control | `services/task-control` | `task-control-service` | `com.mtx.dataplatform.taskcontrol.Application` | 8087 |
| worker-runtime | `services/worker-runtime` | `worker-runtime-service` | `com.mtx.dataplatform.workerruntime.Application` | 8088 |
| data-service | `services/data-service` | `data-service` | `com.mtx.dataplatform.dataservice.Application` | 8089 |
| gateway | `services/gateway` | `gateway-service` | `com.mtx.dataplatform.gateway.Application` | 8081 |

**健康检查地址（九个服务配置一致，已逐一确认 `probes.enabled: true`）**：
`http://127.0.0.1:<port>/actuator/health`、`/actuator/health/liveness`、`/actuator/health/readiness`

**Profile**：仅 `platform-management`、`worker-runtime`、`data-service` 有 `application-local.yml`。本次统一 `SPRING_PROFILES_ACTIVE=local`（对无 local 文件的六个服务无副作用）。

### 3.1 环境变量与密钥注入方式（遵守全部约束）

`<repo>/.env.local` **不存在**（`ls .env.local` → No such file）。按 F1-04 §6.2 的既定做法，直接从 `deploy/compose/secrets/` 读取，**未创建、未修改任何文件**。

每个服务的启动 shell 中注入：

```bash
SEC="$PWD/deploy/compose/secrets"
export <SERVICE>_DB_PASSWORD="$(cat "$SEC/<service>_db_password")"   # 真实密码，仅存于 shell 变量
export NACOS_SERVER_ADDR=127.0.0.1:8848
export NACOS_DISCOVERY_ENABLED=true
export SPRING_PROFILES_ACTIVE=local
```

**约束遵守证据**：

| 约束 | 遵守情况 |
|---|---|
| 不输出密码 | ✅ 仅打印长度（`token_len=48`、`pipeline_pw_len=23`、`pm_pw_len=27`），从未打印值 |
| 不写入命令行参数 | ✅ 全部经 shell `export`，未出现在 `mvnw` 参数中 |
| 不写入日志/报告/新文件 | ✅ 日志中无密码；本报告只出现变量名与长度 |
| 不使用空/dummy/占位密码 | ✅ 全部读取真实密钥文件 |
| 不修改 `.env`/`.env.local`/`secrets/` | ✅ 未创建 `.env.local`；`secrets/` 未触碰 |
| 不关闭服务发现 | ✅ `NACOS_DISCOVERY_ENABLED=true`，从未设为 false |
| 四个白名单外变量单独 export | ✅ 见 §3.2 |

### 3.2 四个白名单外变量（F1-04 §3.3 D1 的已知缺口）

`WORKER_OUTPUT_ROOT`、`PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT`、`GATEWAY_IDENTITY_VERIFY_URL`、`TASK_CONTROL_PIPELINE_BASE_URL` **不在** `scripts/dev/env.sh` 的 `DP_ALLOWED_VARS` 内。本次未依赖 `env.sh`（因 `.env.local` 不存在，该脚本会直接失败），而是在每个服务的启动 shell 中**直接 `export`**，绕开了白名单限制。

- 本次实际用到：`PLATFORM_MANIFEST_ROOT`（Platform Management，见 §4.4）
- 其余三个属于尚未启动的服务（Worker Runtime / Data Service / Gateway / Task Control），**未使用**

---

## 4. 九个服务的启动结果

> **启动方式**：每个服务一条独立命令，**串行执行，未并行**。全部使用 `./mvnw -o -B -ntp -pl services/<name> spring-boot:run`，输出重定向到 `/tmp/svc-<name>.log`（保留现场）。未引入 `nohup`、`launchd`、`systemd` 或任何进程管理机制。

### 4.1 服务 1：Identity — ✅ PASS

**启动命令**

```bash
export IDENTITY_GATEWAY_TOKEN="$(cat "$SEC/identity_gateway_token")"
export SPRING_CONFIG_ADDITIONAL_LOCATION="file:$SEC/identity_api_keys.yaml"
export NACOS_SERVER_ADDR=127.0.0.1:8848
export NACOS_DISCOVERY_ENABLED=true
export SPRING_PROFILES_ACTIVE=local
./mvnw -o -B -ntp -pl services/identity spring-boot:run
```

**进程与端口**

| 项 | 值 |
|---|---|
| PID | **32556** |
| 监听 | `java 32556 waynegao 77u IPv6 TCP *:8082 (LISTEN)` |

**启动日志关键行**

```
Starting Application using Java 21.0.13.1 with PID 32556 (.../services/identity/target/classes)
The following 1 profile is active: "local"
Tomcat initialized with port 8082 (http)
Loaded 2 API key credential(s): [local-dev-key, s3-test-key]
Tomcat started on port 8082 (http) with context path '/'
nacos registry, DEFAULT_GROUP identity 192.168.0.190:8082 register finished
Started Application in 1.34 seconds (process running for 1.503)
```

> **API Key 凭证已成功加载**（`local-dev-key`、`s3-test-key`），证明 `SPRING_CONFIG_ADDITIONAL_LOCATION` 指向 `identity_api_keys.yaml` 的做法有效——这是 F1-04 §3.3 D2 记录的陷阱（`IDENTITY_API_KEYS_YAML` 无效）的正确绕过方式。

**健康检查（真实 HTTP 响应）**

```
GET /actuator/health            → HTTP=200  {"groups":["liveness","readiness"],"status":"UP"}
GET /actuator/health/readiness  → HTTP=200  {"status":"UP"}
```

**Nacos 注册**

```json
{"instanceId":"192.168.0.190#8082##DEFAULT_GROUP@@identity","ip":"192.168.0.190","port":8082,
 "healthy":true,"enabled":true,"ephemeral":true,"clusterName":"DEFAULT"}
```

- ✅ IP = **`192.168.0.190`**（宿主机可达地址，非 Docker 网段）
- ✅ 端口 8082 正确
- ✅ `healthy=true`
- ✅ `grep '172.18.'` → **无匹配**

**判定：4 项检查全部通过。**

### 4.2 服务 2：Scheduler — ✅ PASS

**启动命令**

```bash
export NACOS_SERVER_ADDR=127.0.0.1:8848
export NACOS_DISCOVERY_ENABLED=true
export SPRING_PROFILES_ACTIVE=local
./mvnw -o -B -ntp -pl services/scheduler spring-boot:run
```

| 项 | 值 |
|---|---|
| PID | **32916** |
| 监听 | `8086`（`nc -z` → succeeded） |
| 健康检查 | `GET /actuator/health` → **HTTP=200** `{"groups":["liveness","readiness"],"status":"UP"}` |
| Nacos | `nacos registry, DEFAULT_GROUP scheduler 192.168.0.190:8086 register finished`；实例 `('192.168.0.190', 8086, healthy=True)` |
| 日志异常 | `ERROR` 计数 = **0** |

**判定：4 项检查全部通过。**

### 4.3 服务 3：Pipeline — ✅ PASS

**启动命令**

```bash
export PIPELINE_DB_PASSWORD="$(cat "$SEC/pipeline_db_password")"
export NACOS_SERVER_ADDR=127.0.0.1:8848
export NACOS_DISCOVERY_ENABLED=true
export SPRING_PROFILES_ACTIVE=local
./mvnw -o -B -ntp -pl services/pipeline spring-boot:run
```

| 项 | 值 |
|---|---|
| PID | **33261** |
| 监听 | `8085`（`nc -z` → succeeded） |
| 健康检查 | `GET /actuator/health` → **HTTP=200** `{"groups":["liveness","readiness"],"status":"UP"}` |
| Nacos | `nacos registry, DEFAULT_GROUP pipeline 192.168.0.190:8085 register finished`；实例 `('192.168.0.190', 8085, healthy=True)` |
| 日志异常 | `ERROR` 计数 = **0** |

**数据库连接证据（关键——验证 F1-03 的 P0-02 修复在宿主机真正生效）**

```
com.zaxxer.hikari.HikariDataSource : HikariPool-1 - Starting...
com.zaxxer.hikari.pool.HikariPool  : HikariPool-1 - Added connection com.mysql.cj.jdbc.ConnectionImpl@2bfc2f8b
com.zaxxer.hikari.HikariDataSource : HikariPool-1 - Start completed.
org.flywaydb.core.FlywayExecutor     : Database: jdbc:mysql://127.0.0.1:3306/pipeline_db?... (MySQL 8.0)
```

- ✅ Hikari 连接池成功建立并取得连接
- ✅ Flyway 成功连库（MySQL 8.0）
- ✅ **这是 F1-03 修复 `password: ${PIPELINE_DB_PASSWORD}` 的端到端证明**：在修复前，该服务注入 `PIPELINE_DB_PASSWORD` 会得到 `null` 密码 → `ERROR 1045` → 启动失败。本次以真实密码启动成功。

**判定：4 项检查全部通过。**

### 4.4 服务 4：Platform Management — ❌ **启动失败**

**启动命令**

```bash
export PLATFORM_MANAGEMENT_DB_PASSWORD="$(cat "$SEC/platform_management_db_password")"
export NACOS_SERVER_ADDR=127.0.0.1:8848
export NACOS_DISCOVERY_ENABLED=true
export SPRING_PROFILES_ACTIVE=local
export PLATFORM_MANIFEST_ROOT="$HOME/.data-platform/manifests"
./mvnw -o -B -ntp -pl services/platform-management spring-boot:run
```

**结果**：`MVN_EXIT=1`，进程在 **约 2.7 秒**内退出。端口 8083 **从未监听**（`nc -z 127.0.0.1 8083` → CLOSED），PID 33513 已随进程退出。

**错误（原始日志摘录，`/tmp/svc-pm.log`）**

```
2026-12-20T20:23:33.725  INFO 33513 --- [platform-management] [main] c.m.d.platformmanagement.Application :
    Starting Application using Java 21.0.13.1 with PID 33513
2026-12-20T20:23:33.727  INFO 33513 --- The following 1 profile is active: "local"
2026-12-20T20:23:33.998  WARN 33513 --- ConfigServletWebServerApplicationContext :
    Exception encountered during context initialization - cancelling refresh attempt:
    java.lang.IllegalStateException: Error processing condition on
    org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration.propertySourcesPlaceholderConfigurer
2026-12-20T20:23:34.010 ERROR 33513 --- o.s.boot.SpringApplication : Application run failed

java.lang.IllegalStateException: Error processing condition on ...propertySourcesPlaceholderConfigurer
Caused by: java.lang.IllegalStateException: Failed to introspect Class
    [com.mtx.dataplatform.platformmanagement.metadata.DatasetCatalogConfiguration]
    from ClassLoader [jdk.internal.loader.ClassLoaders$AppClassLoader@2c854dc5]
Caused by: java.lang.NoClassDefFoundError: com/mtx/dataplatform/contracts/catalog/DatasetCatalog
Caused by: java.lang.ClassNotFoundException: com.mtx.dataplatform.contracts.catalog.DatasetCatalog

[ERROR] Failed to execute goal org.springframework.boot:spring-boot-maven-plugin:4.0.0:run
    (default-cli) on project platform-management-service: Process terminated with exit code: 1
```

**错误分类**（对照任务书 §5.2 的检查项）：

| 检查项 | 结果 |
|---|---|
| 无启动失败 | ❌ **失败**：`Application run failed` |
| 无配置占位符解析失败 | ✅ 无（未出现 `PlaceholderResolutionException`） |
| 无数据库连接失败 | ✅ 无（未走到 DB 初始化阶段） |
| 无 Kafka 连接失败 | ✅ 无（该服务无 Kafka 依赖） |
| 无 Nacos gRPC 连接失败 | ✅ 无（未走到注册阶段） |

**这是类加载失败，不是环境变量、数据库或 Nacos 问题。**

**判定：FAIL → 按任务书要求立即停止后续服务启动。**

### 4.5 服务 5–9：未尝试启动（NOT RUN）

按任务书 §5「如果某个服务启动失败或验收不通过：立即停止后续服务启动」的要求，以下五个服务**未启动**：

| 序 | 服务 | 端口 | 状态 | 预期结果（基于根因分析） |
|---|---|---|---|---|
| 5 | Ingestion | 8084 | **NOT RUN** | 不引用缺失类 → 预计可启动（未验证） |
| 6 | Task Control | 8087 | **NOT RUN** | 不引用缺失类 → 预计可启动（未验证） |
| 7 | Worker Runtime | 8088 | **NOT RUN** | 引用 `CanonicalRow`/`ClaimOutputSchema`/`ClaimOutputContentParser` → **预计失败** |
| 8 | Data Service | 8089 | **NOT RUN** | 引用 `DatasetCatalog`/`BusinessDatasets` → **预计失败** |
| 9 | Gateway | 8081 | **NOT RUN** | 前八个未全部通过，**按任务书 §6 不得启动** |

> 表中「预期结果」是基于 §5 静态分析的推断，**明确标注为未验证**，不作为结论。

---

## 5. 失败根因分析（只读诊断，未做任何修复）

### 5.1 根因

**本地 Maven 仓库中的 `platform-contracts` 构件早于源码，缺少 `contracts.catalog` 等已提交的类。**

| 证据 | 值 |
|---|---|
| `~/.m2/.../platform-contracts-1.0.0-SNAPSHOT.jar` mtime | **2026-12-19 21:10:52** |
| `platform-contracts/src/.../catalog/DatasetCatalog.java` mtime | 2026-12-19 23:35 |
| `platform-contracts/src` 最新源文件 mtime | **2026-12-19 23:47** |
| 引入 `catalog` 包的提交 | `2aa516ec0e8f06a0f0f938838d53dcce16b48ce2`，**2026-12-20 08:12:17 +0800**，`feat: deliver business development ready data platform foundation` |
| 该提交是否为 HEAD 祖先 | **是**（`git merge-base --is-ancestor` → YES） |
| `git status platform-contracts/` | **空**（工作区干净，类已提交） |

**即：jar 构建于 12-19 21:10，而 `catalog` 包在 12-20 08:12 的提交中才进入 HEAD。jar 必然不含这些类。**

### 5.2 为什么 `compile` 成功但 `spring-boot:run` 失败

| 场景 | 依赖解析方式 | 结果 |
|---|---|---|
| `./mvnw compile`（全量 reactor） | Maven 按 reactor 顺序构建，`platform-contracts` 的产物取自 **`platform-contracts/target/classes`**（本次编译，含 59 个 class） | ✅ 成功 |
| `./mvnw -pl services/platform-management spring-boot:run`（单模块） | 不参与 reactor，`platform-contracts` 从 **`~/.m2` 的旧 jar**（48 个 class，无 `catalog`）解析 | ❌ `ClassNotFoundException` |

**这是 Maven 的既定行为，不是工程缺陷。** `-pl` 单模块构建始终从本地仓库解析兄弟模块，除非加 `-am`。

### 5.3 缺失类完整清单

对比 `platform-contracts/target/classes`（59 个 class）与已安装 jar（48 个 class），**jar 中缺失以下 14 个类**：

```
com.mtx.dataplatform.contracts.CanonicalRow
com.mtx.dataplatform.contracts.ClaimOutputContentParser
com.mtx.dataplatform.contracts.ClaimOutputSchema
com.mtx.dataplatform.contracts.ClaimOutputSchema$Column
com.mtx.dataplatform.contracts.ClaimRowCanonicalizer
com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition
com.mtx.dataplatform.contracts.catalog.BusinessDatasets
com.mtx.dataplatform.contracts.catalog.DatasetCatalog
com.mtx.dataplatform.contracts.poc.OdsOrderPocDatasetDefinition
com.mtx.dataplatform.contracts.poc.OdsOrderV2PocDatasetDefinition
com.mtx.dataplatform.contracts.poc.OdsPaymentPocDatasetDefinition
com.mtx.dataplatform.contracts.poc.OdsPaymentPocReadModel
com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow
com.mtx.dataplatform.contracts.poc.WorkerOutputPocDatasetDefinition
```

### 5.4 影响面（静态分析）

| 服务 | 引用的缺失类 | 预计能否启动 |
|---|---|---|
| identity | — | ✅ 已实测通过 |
| scheduler | — | ✅ 已实测通过 |
| pipeline | — | ✅ 已实测通过 |
| ingestion | — | 预计可（未验证） |
| task-control | — | 预计可（未验证） |
| **platform-management** | `DatasetCatalog`(2)、`BusinessDatasets`、`BusinessDatasetDefinition`、`OdsPaymentPocRow` | ❌ **已实测失败** |
| **worker-runtime** | `CanonicalRow`(4)、`ClaimOutputSchema`(5)、`ClaimOutputContentParser`(2)、`OdsPaymentPocRow`(3) | ❌ 预计失败 |
| **data-service** | `DatasetCatalog`(2)、`BusinessDatasets`、`BusinessDatasetDefinition`、`OdsPaymentPocRow` | ❌ 预计失败 |
| gateway | — | 预计可（未验证） |

> 这也解释了为何前三个服务能成功：它们虽然都声明了 `platform-contracts` 依赖，但**源码未引用**任何缺失类，因此类加载器从未尝试加载它们。

### 5.5 一个重要的方法论修正（对 F1-04 的补正）

**F1-04 §6.1 步骤 0 只要求执行 `./mvnw -o -B -ntp -DskipTests compile`。这不足以支撑 `-pl <module> spring-boot:run`。** 正确的前置条件是 `install`（把最新构件写入本地仓库），或启动时加 `-am`。

F1-04 报告在 §10.1 R12 中已把「`platform-contracts` 测试源文件比 jar 新」标注为「不影响 `spring-boot:run`（用 `target/classes` + 本地仓库主 jar）」——**该判断是错误的**：`-pl` 单模块运行**不使用** `target/classes`，而是使用本地仓库 jar。本报告修正此结论。

> **F1-04 报告本轮未修改**（任务只授权新增本报告）。此补正记录于此，供后续合并。

---

## 6. 未执行项目与原因（NOT RUN）

| 项 | 状态 | 原因 |
|---|---|---|
| 服务 5 Ingestion 启动 | **NOT RUN** | 按 §5「立即停止后续服务启动」 |
| 服务 6 Task Control 启动 | **NOT RUN** | 同上 |
| 服务 7 Worker Runtime 启动 | **NOT RUN** | 同上 |
| 服务 8 Data Service 启动 | **NOT RUN** | 同上 |
| 服务 9 Gateway 启动 | **NOT RUN** | 同上，且 §6 要求前八个全部通过 |
| **Gateway 专项验收**（路由验证、Nacos 发现验证） | **NOT RUN** | Gateway 未启动 |
| 任何路由 HTTP 请求验证 | **NOT RUN** | 同上 |
| 修复 `platform-contracts` 本地构件（`install`） | **NOT RUN** | **超出授权**：会向 `~/.m2` 写入构件。需明确授权 |
| 使用 `-am` 重新启动失败的服务 | **NOT RUN** | 属改变已核实的启动命令，需先报告 |
| 重启已失败的服务 | **NOT RUN** | 任务书明确禁止自动重启 |
| 停止已成功启动的三个服务 | **NOT RUN** | 任务书要求「保留故障服务日志和现场」，未清理现场 |
| 修改任何 Java / 配置 / Compose / Maven 文件 | **NOT RUN** | 任务禁止 |
| 修改 / 生成 / 轮换密钥 | **NOT RUN** | 任务禁止 |
| 启动或重建任何应用 Docker 容器 | **NOT RUN** | 任务禁止 |
| 停止 / 重建 / 删除 MySQL、Kafka、Nacos | **NOT RUN** | 任务禁止 |
| 删除容器、孤儿容器、数据卷 | **NOT RUN** | 任务禁止 |
| `docker compose down` / `--remove-orphans` | **NOT RUN** | 任务禁止 |
| 数据库写入 / DDL / 迁移 / 清理 | **NOT RUN** | 任务禁止（仅只读健康检查与 Nacos 查询） |
| `git add` / `commit` / `push` / 清理工作区 | **NOT RUN** | 任务禁止 |
| 业务 POC / 数据写入 / 完整业务 E2E | **NOT RUN** | 任务要求完成后停止，不进入下一阶段 |

---

## 7. 变更声明

**是否发生任何配置、代码、数据库、容器或密钥变更？**

| 类别 | 是否变更 | 证据 |
|---|---|---|
| Java 代码 | **否** | `git status` 的 `M` 数量 10 → 10 未变 |
| 业务配置 / application YAML | **否** | 同上 |
| Maven 配置（pom.xml） | **否** | 同上 |
| Compose 文件 | **否** | 同上 |
| `.env` / `.env.local` / `secrets/` | **否** | 未创建 `.env.local`；`secrets/` 未触碰 |
| 密钥（生成/轮换/修改） | **否** | 未执行任何密钥操作 |
| 数据库（写入/DDL/迁移/清理） | **否** | 仅只读健康检查；Flyway 在 pipeline 启动时执行了 `validate` 级别的检查，**未应用任何新迁移**（该库已是最新，见 F1-04 §10.2 的版本一致性核验） |
| Docker 容器 | **否** | 基础设施 ID 未变；九个应用容器仍 `exited`；孤儿仍 `created`；容器总数未变 |
| Docker Volume | **否** | 24 → 24 |
| Git（提交/推送） | **否** | 零写操作；HEAD 未变 |
| 工作区文件 | **仅新增本报告** | `??` 23 → 24 |

**唯一写入的文件**：

```
docs/investigation/developer-edition/F1-06-execution-report.md   （新增）
```

**保留的现场（未清理）**：

```
/tmp/svc-identity.log    6348 B
/tmp/svc-scheduler.log   6206 B
/tmp/svc-pipeline.log    7379 B
/tmp/svc-pm.log         10828 B   ← 故障现场
```

**仍在运行的进程（未停止，按要求保留现场）**：

| 服务 | 服务 PID | 端口 |
|---|---|---|
| Identity | 32556 | 8082 |
| Scheduler | 32916 | 8086 |
| Pipeline | 33261 | 8085 |

> 三者健康检查均为 HTTP 200，Nacos 注册均为 `192.168.0.190:80xx` 且 `healthy=true`。**未停止、未重启。**

---

## 8. 当前系统状态快照

| 组件 | 状态 |
|---|---|
| MySQL `476c1caaf75b` | `running (healthy)`，`127.0.0.1:3306` |
| Kafka `2c47d21f48c1` | `running (healthy)`，`127.0.0.1:19092` |
| Nacos `e333a5dbaaa8` | `running (healthy)`，`127.0.0.1:8848` + **`127.0.0.1:9848` OPEN** |
| Identity (宿主机) | `running`，PID 32556，`:8082`，health UP，Nacos `192.168.0.190:8082` healthy |
| Scheduler (宿主机) | `running`，PID 32916，`:8086`，health UP，Nacos `192.168.0.190:8086` healthy |
| Pipeline (宿主机) | `running`，PID 33261，`:8085`，health UP，Nacos `192.168.0.190:8085` healthy |
| Platform Management | **未运行**（启动失败），`:8083` CLOSED |
| Ingestion / Task Control / Worker Runtime / Data Service / Gateway | **未启动**，端口 CLOSED |
| Nacos 服务列表 | `count=3`：`identity`、`scheduler`、`pipeline` |
| Nacos 中的 Docker 网段实例 | **0 个**（`172.18.x` 无匹配） |
| 九个应用 Docker 容器 | 全部 `exited (137)`（F1-05 结果，未变） |
| 孤儿 Pipeline 容器 | `669b26c81dae…` `created`（保留） |
| Volume 总数 | 24 |

---

## 9. 可复核命令清单

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# --- Git 基线 ---
git rev-parse --abbrev-ref HEAD && git rev-parse HEAD
git status --porcelain -uall | grep -c '^??'

# --- 基础设施 ---
docker inspect data-platform-mysql-1 data-platform-kafka-1 data-platform-nacos-1 \
  --format '{{.Name}} {{.Id}} {{.State.Status}}'
nc -z -G 2 127.0.0.1 9848 && echo '9848 OPEN'
docker volume ls -q | wc -l

# --- 端口前置检查 ---
lsof -nP -iTCP:8081-8089 -sTCP:LISTEN

# --- 三个成功服务 ---
curl -s http://127.0.0.1:8082/actuator/health
curl -s http://127.0.0.1:8086/actuator/health
curl -s http://127.0.0.1:8085/actuator/health

# --- Nacos 注册（IP 必须是 192.168.0.190） ---
curl -s "http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName=identity"
curl -s "http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName=scheduler"
curl -s "http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName=pipeline"
curl -s "http://127.0.0.1:8848/nacos/v1/ns/service/list?pageNo=1&pageSize=50"

# --- 故障现场 ---
grep -nE 'NoClassDefFoundError|ClassNotFoundException|Application run failed' /tmp/svc-pm.log

# --- 根因复核：jar 早于源码 ---
ls -la ~/.m2/repository/com/mtx/dataplatform/platform-contracts/1.0.0-SNAPSHOT/*.jar
git log -1 --format='%ci %s' 2aa516e
unzip -l ~/.m2/repository/com/mtx/dataplatform/platform-contracts/1.0.0-SNAPSHOT/platform-contracts-1.0.0-SNAPSHOT.jar | grep -c 'catalog/'
```

---

## 10. 最终结论

### **BLOCKED**

**依据**：

1. **9 个服务中 3 个成功启动并通过全部逐项验收**（Identity、Scheduler、Pipeline），证明：
   - macOS 宿主机运行 JDK 21 的 Spring Boot 服务可行；
   - MySQL、Kafka、Nacos 均可从宿主机正常连接；
   - **Nacos 注册使用宿主机地址 `192.168.0.190`，无任何 Docker 网段 `172.18.x` 实例**（任务目标 3 达成）；
   - F1-03 的 pipeline 密码修复在宿主机端到端生效；
   - F1-04 记录的 `IDENTITY_API_KEYS_YAML` 陷阱绕过方式有效。

2. **第 4 个服务因本地 Maven 构件过期而启动失败**，且该缺陷会阻断 Platform Management、Worker Runtime、Data Service 三个服务。

3. **Gateway 未启动**，因此任务目标 4（Gateway 通过 Nacos 发现并访问后端）**未验证**。

4. 按任务书要求，失败后**立即停止**，未自行修复、未重启、未修改任何配置或代码。

### 解除阻塞所需的授权

需在以下两种方案中选择（**均未执行，等待指令**）：

| 方案 | 操作 | 影响 | 是否需要授权 |
|---|---|---|---|
| **A（推荐）** | `./mvnw -o -B -ntp -pl platform-contracts -am install -DskipTests` | 将最新 `platform-contracts`（含 catalog 包）写入 `~/.m2`。**不改任何仓库文件**，只更新本地 Maven 缓存 | 是（写 `~/.m2`，超出本任务授权） |
| B | 启动命令追加 `-am`，如 `./mvnw -o -B -ntp -pl services/platform-management -am spring-boot:run` | 每次启动都先构建依赖模块。**与 F1-04 已核实的启动命令不同**，且显著变慢 | 是（改变已核实的启动命令） |

> 方案 A 更贴近「不改启动命令」的原则，且只影响本地构建缓存。建议采纳 A，并在完成后从服务 4（Platform Management）继续，直至服务 9（Gateway）。

---

**未启动任何容器。未修改任何配置、代码、数据库或密钥。未提交或推送。等待下一步指令。**
