# F1-02A：Developer Edition 密钥与配置体系只读盘点

| 属性 | 值 |
|---|---|
| 文档类型 | 调查记录（非权威，默认不加载） |
| 任务 | F1-02A 密钥与配置体系只读盘点 |
| 日期 | 2026-12-20 |
| 状态 | 只读调查完成；**未修改任何代码、配置、脚本或密钥** |
| 关联 | [F0 Developer Edition 差距评估](F0-developer-edition-gap-assessment.md) |
| 后续 | F1-02B 实施（需用户确认本报告 §11 的架构决策） |

> **本文不含任何真实密钥值。** 所有密码、Token、哈希只以「变量名 / 文件路径 / 字节长度 / 截断哈希前缀」形式出现。
> 证据分级标记：**【实证】** = 本次实际命令输出或代码阅读确认；**【推断】** = 依据代码/框架行为推导，未实机执行；**【未验证】** = 本轮不具备验证条件。

---

## 1. 调查范围与基线

### 1.1 仓库基线【实证】

| 项目 | 值 |
|---|---|
| 仓库 | `david606/data-platform`（`origin git@github.com:david606/data-platform.git`） |
| 分支 | `feature/developer-edition` |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf`（与任务预期 HEAD **一致**） |
| Spring Boot | `4.0.0`（`pom.xml:15`） |
| JDK | Temurin `21.0.13.1+2`（实测 `java -version`） |
| Maven Wrapper | `3.3.4`，distribution `apache-maven-3.9.9`（`.mvn/wrapper/maven-wrapper.properties`） |

### 1.2 工作区状态（调查前 = 调查后，未改动）【实证】

```
 M services/task-control/.../ingestion/IngestionRecordAcceptedService.java
 M services/task-control/.../ingestion/IngestionSourceRouteValidator.java
 M services/task-control/.../ingestion/IngestionSourceRoutes.java
?? docs/investigation/developer-edition/
?? services/task-control/.../ingestion/IngestionSourceRouteContract.java
?? services/task-control/.../ingestion/IngestionSourceRouteCiContractTest.java
?? services/task-control/.../ingestion/IngestionSourceRouteContractTest.java
```

上述 3 个已修改文件与 3 个未跟踪文件属于**其他任务的既有改动**，本轮全程未触碰。
`docs/investigation/developer-edition/` 在本轮开始前已含 F0 报告；本轮只**新增**本文一个文件。

### 1.3 盘点范围

| 类别 | 文件数 | 清单 |
|---|---|---|
| 服务主配置 `application.yml` | 9 | 九服务各一 |
| Profile 覆盖 `application-{profile}.yml` | 10 | PM ×4（local/dev/prod/test）、worker-runtime ×4、data-service ×1（local）、pipeline/ingestion 等无 |
| 测试配置 `src/test/resources/application-test.yml` | 6 | data-service、ingestion、pipeline、platform-management、task-control、worker-runtime |
| IDEA Run Configuration | 13 | `.run/`（9 单服务 + 1 Compound + README + .env.local.example + .gitignore） |
| Compose 文件 | 6 | `compose.yaml`、`compose.infrastructure.yaml`、`compose.local.override.yaml`、`compose.doris-poc.yaml`、`compose.doris-poc.override.yaml`、`compose.worker-target.override.yaml` |
| Shell 脚本 | 9 | `deploy/compose/*.sh` ×2、`mysql/init` ×1、`mysql/upgrade` ×4、`deploy/poc/*.sh` ×2 |
| 环境变量模板 | 6 | `deploy/compose/.env.example`、`deploy/environments/.env.{local,dev,test,prod}.example`、`.run/.env.local.example` |
| CI | 1 | `.github/workflows/ci.yml` |

**未读取、未复制、未展示任何真实密钥值。** 密钥文件仅核对**存在性、字节长度、文件权限**；`identity_api_keys.yaml` 仅输出结构骨架并将 `secret-hash` 替换为 `<REDACTED>`；`.env` 仅输出键名与值长度。

---

## 2. 九服务配置矩阵

### 2.1 总览【实证】

| # | 服务 | 端口 | 主配置行数 | Profile 文件 | 数据源 | Kafka | Nacos Discovery | Doris | 必需密钥 |
|---|---|---|---|---|---|---|---|---|---|
| 1 | Gateway | `${SERVER_PORT:8081}` | `application.yml` | 无 | — | — | ✅ | — | `IDENTITY_GATEWAY_TOKEN` |
| 2 | Identity | `${SERVER_PORT:8082}` | `application.yml` | 无 | — | — | ✅ | — | `IDENTITY_GATEWAY_TOKEN` |
| 3 | Platform Management | `${SERVER_PORT:8083}` | `application.yml` | local/dev/prod/test | MySQL + Flyway ×12 | — | ✅ | ✅（`platform.doris`） | `PLATFORM_MANAGEMENT_DB_PASSWORD` |
| 4 | Ingestion | `${SERVER_PORT:8084}` | `application.yml` | 无 | MySQL + Flyway ×2 | ✅ 生产+消费 | ✅ | — | `INGESTION_DB_PASSWORD` |
| 5 | Pipeline | `${SERVER_PORT:8085}` | `application.yml` | 无 | MySQL + Flyway ×1 | — | ✅ | — | **`SPRING_DATASOURCE_PASSWORD`** |
| 6 | Scheduler | `${SERVER_PORT:8086}` | `application.yml` | 无 | — | — | ✅ | — | **无** |
| 7 | Task Control | `${SERVER_PORT:8087}` | `application.yml` | 无 | MySQL + Flyway ×7 | ✅ 双消费者+生产 | ✅ | — | `TASK_CONTROL_DB_PASSWORD` |
| 8 | Worker Runtime | `${SERVER_PORT:8088}` | `application.yml` | local/dev/prod/test | MySQL + Flyway ×6 | ✅ | ✅ | ✅（`platform.doris`） | `WORKER_RUNTIME_DB_PASSWORD` |
| 9 | Data Service | `${SERVER_PORT:8089}` | `application.yml` | local | MySQL + Flyway ×1 | — | ✅ | ✅（`platform.doris`） | `DATA_SERVICE_DB_PASSWORD` |

### 2.2 逐服务配置事实

#### 2.2.1 Gateway（`services/gateway/src/main/resources/application.yml`）

- **无数据源、无 Kafka**。依赖仅 `spring-cloud-starter-gateway-server-webmvc`、`loadbalancer`、`nacos-discovery`（`services/gateway/pom.xml:28-49`）。
- 路由为**显式白名单**，不使用 `/api/**` 通配；`/internal/**` 与 `/actuator/**` 不经 Gateway 转发（同文件 `spring.cloud.gateway.server.webmvc.routes` 注释）。
- 认证配置块 `gateway.auth`（`application.yml:94-101`）：
  - `identity-verify-url: ${GATEWAY_IDENTITY_VERIFY_URL:http://identity:8082/internal/auth/verify}` — **默认值是容器 DNS 名 `identity`**
  - `gateway-token: ${IDENTITY_GATEWAY_TOKEN:}` — **空默认**
  - `request-timeout: ${GATEWAY_AUTH_REQUEST_TIMEOUT:2s}`
- **空 token 行为【实证】**：`CallerAuthenticationClient.verify()` 首行 `if (gatewayToken.isBlank()) throw new IdentityUnavailableException(...)`（`CallerAuthenticationClient.java:77-80`），过滤器映射为 **503 `AUTHENTICATION_UNAVAILABLE`**（`CallerAuthenticationFilter.java:86-90`）。**不放行**，安全回退正确。

#### 2.2.2 Identity（`services/identity/src/main/resources/application.yml`）

- **无数据源**（pom 无 jdbc/flyway）。API Key 凭证来自**配置**而非数据库。
- `identity.internal-auth.gateway-token: ${IDENTITY_GATEWAY_TOKEN:}`（`:19`）— 空默认。
- `identity.api-keys: []`（`:32`）— **空列表，无任何内置凭证**。
- **空 token 行为【实证】**：`InternalAuthenticationController.verify()` 首行 `if (gatewayToken.isBlank() || !constantTimeEquals(...)) return unauthorized()`（`InternalAuthenticationController.java:61-65`）→ **401**。恒定时间比较（`MessageDigest.isEqual`），防时序侧信道。
- **无 API Key 行为【实证】**：`api-keys: []` → 仓库 `size()==0` → 任意 keyId 查不到 → 401。启动日志打印 `Loaded 0 API key credential(s): []`（`ApiKeyCredentialRepository.java:60-61`），**只打 keyId，不打哈希/明文**。

#### 2.2.3 Platform Management

- `spring.datasource.password: ${PLATFORM_MANAGEMENT_DB_PASSWORD}`（`application.yml:5`）— **无默认值**。
- **`spring.flyway` 未在 `application.yml` 声明**，但 pom 含 `spring-boot-starter-flyway` + `flyway-mysql`（`pom.xml:53-59`），且存在 12 个 `db/migration/V*.sql`。Flyway 依赖 Boot 自动配置默认 `enabled=true`【推断】。
- `platform.poc.bootstrap.enabled: ${PLATFORM_POC_BOOTSTRAP_ENABLED:false}`
- `platform.integrations.task-control.base-url: ${TASK_CONTROL_BASE_URL:http://127.0.0.1:8087}`
- `platform.publication.manifest-registration.enabled: ${PLATFORM_MANIFEST_REGISTRATION_ENABLED:false}`
- `platform.publication.manifest-registration.local.root: ${PLATFORM_MANIFEST_ROOT:/var/lib/data-platform/worker-output}`
- Doris：`platform.doris.*` 仅在 Profile 文件；**`application-local.yml:7` 默认 URL 硬编码 `192.168.0.198:9030`、用户名默认 `root`、密码默认空**。

#### 2.2.4 Ingestion

- `spring.datasource.password: ${INGESTION_DB_PASSWORD}`（`:5`）— 无默认。
- `spring.kafka.bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:127.0.0.1:19092}` — 默认宿主机端口 **19092**（容器内映射端口）。
- 生产者 `acks: all` + `enable.idempotence: true`（`:13-18`）。
- `ingestion.outbox.publisher.enabled: ${INGESTION_OUTBOX_PUBLISHER_ENABLED:true}` — **默认开启**。
- 无 Profile 文件。

#### 2.2.5 Pipeline（⚠️ 配置不一致的关键点）

- `spring.datasource` 块只有 `url` / `username` / `hikari`，**没有 `password` 键**（`application.yml:1-6`）。
- **后果【实证】**：该服务实际读取 Spring Boot 标准属性 `spring.datasource.password`，对应环境变量 **`SPRING_DATASOURCE_PASSWORD`**；`PIPELINE_DB_PASSWORD` 对主配置**无效**。
- **Git 历史佐证【实证】**：`git log -p -S "password:"` 显示该文件自创建（`462346b`）起从未包含 `spring.datasource.password`，唯一 `password:` 命中是 `NACOS_PASSWORD`。
- `PIPELINE_DB_PASSWORD` **只在** `src/test/resources/application-test.yml:4` 生效。
- 这一"反直觉"命名已被 `.run/README.md:33-38`、`.run/.env.local.example:12-18` 明确记录，并标注"已用 Spring `StandardEnvironment` 实测确认"。
- **同一服务出现两个密码变量名**，是九服务中唯一的命名例外。

#### 2.2.6 Scheduler

- **完全无密钥依赖**：无数据源、无 Kafka（`services/scheduler/pom.xml:8-14` 仅 nacos-discovery + web + actuator）。
- `application.yml` 仅 `spring.application.name`、`spring.cloud.nacos.discovery.*`、`server.port`、actuator、info。

#### 2.2.7 Task Control

- `spring.datasource.password: ${TASK_CONTROL_DB_PASSWORD}`（`:5`）— 无默认。
- 消费者 `partition.assignment.strategy: RoundRobinAssignor`、`isolation.level: read_committed`、`enable-auto-commit: false`（`:12-21`）。
- **业务路由表 `task-control.ingestion.routes: {}`（`:85`）默认空**，配置注释（`:66-84`）明确记录 relaxed binding 陷阱：含 `.`/`:`/`-` 的 sourceId 不能用环境变量表达。
- `task-control.kafka.consumer-instance-id: ${TASK_CONTROL_CONSUMER_INSTANCE_ID:${HOSTNAME:task-control}}`（`:88`）— **嵌套占位符**，`HOSTNAME` 在 Windows 默认不存在 → 回落 `task-control`。

#### 2.2.8 Worker Runtime

- `spring.datasource.password: ${WORKER_RUNTIME_DB_PASSWORD}`（`:5`）— 无默认。
- `worker-runtime.output.root: ${WORKER_OUTPUT_ROOT:/var/lib/data-platform/worker-output}`（`:61`）— **默认路径在 macOS 不可写**【实证：`/var/lib` 属 `root:wheel`，`test -w` = NO】。
- `worker-runtime.runner.enabled: ${WORKER_RUNTIME_RUNNER_ENABLED:false}`（`:91`）；`lease-duration` / `heartbeat-interval` **默认空字符串**（`:94-95`）。
- `worker-runtime.executor.mock.enabled: ${WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED:false}`（`:74`）— **Mock 默认关闭，正确**。
- `worker-runtime.execution-result.http.enabled: ${WORKER_RUNTIME_LEGACY_RESULT_HTTP_ENABLED:false}`（`:65`）— 注释明确"Legacy endpoint has no Worker Claim credential"。
- Doris：`application-local.yml` 同样硬编码 `192.168.0.198` + `root` + 空密码。

#### 2.2.9 Data Service

- `spring.datasource.password: ${DATA_SERVICE_DB_PASSWORD}`（`:5`）— 无默认。
- `platform.data-service.storage-profiles: []`（`:30`）— 默认空，无物理存储适配器启用。
- `application-local.yml` 开启 `local-file-reader-enabled: true` 且 `local-file-root: /var/lib/data-platform/worker-output`（同样 macOS 不可写）。
- **容器内 `SPRING_PROFILES_ACTIVE` 由 Compose 注入为 `local`**（`compose.yaml:267`），宿主机的 IDEA 配置亦为 `local`。

### 2.3 九服务配置一致性

| 维度 | 一致性 | 证据 |
|---|---|---|
| `spring.application.name` | ✅ 9/9 声明 | 各 `application.yml` |
| `server.port` 用 `${SERVER_PORT:80xx}` | ✅ 9/9 | 同上 |
| `management.endpoints.web.exposure.include: health,info` | ✅ 9/9 | 同上 |
| `management.endpoint.health.probes.enabled: true` | ✅ 9/9 | 同上 |
| `info.service.name/version` | ✅ 9/9 | 同上 |
| Nacos discovery 五项（enabled/addr/namespace/user/pass） | ✅ 9/9 完全一致 | 同上 |
| 数据源密码变量命名 | ❌ **8 服务用 `<SERVICE>_DB_PASSWORD`，pipeline 用 `SPRING_DATASOURCE_PASSWORD`** | `pipeline/application.yml:1-6` |
| `spring.profiles.active` 声明 | ❌ **9/9 均未声明** | 全仓 `grep` 零命中（仅 `.run/*.xml` 与 CI 注入） |
| Profile 文件覆盖 | ❌ 仅 3/9 有（PM、worker-runtime、data-service） | `ls services/*/src/main/resources/application-*.yml` |

---

## 3. 七个必需密钥清单

> **依据**：`services/*/src/main/resources/application*.yml` 中**无默认值**的 `${...}` 占位符（实测 `grep -oE '\$\{[A-Za-z0-9_.\-]+\}'`，排除带 `:` 默认值者），与 `.run/.env.local.example`、`.run/README.md`、`compose.yaml` 交叉核对。
> **不是猜测**：五项由 YAML 占位符直接证明；pipeline 项由「`spring.datasource` 缺 `password` 键 + Spring 标准属性绑定」证明；Gateway Token 项由 `@Value` 默认空 + 代码空值分支证明。

| # | 环境变量名 | 所属服务 | 用途 | 必需 | 当前加载来源 | 默认值 | 硬编码 | 生成脚本 | 缺失时实际行为 | 安全回退 |
|---|---|---|---|---|---|---|---|---|---|---|
| 1 | `PLATFORM_MANAGEMENT_DB_PASSWORD` | Platform Management | 元数据库 `platform_management_app` 认证 | **是** | 宿主 env / Compose secret `platform_management_db_password` → configtree `spring.datasource.password` | **无** | 否 | ✅ `create-local-secrets.sh:20` | **启动失败**：`Could not resolve placeholder`（`application.yml:5`） | ✅ 快速失败 |
| 2 | `INGESTION_DB_PASSWORD` | Ingestion | 元数据库 `ingestion_app` 认证 | **是** | 同上（secret `ingestion_db_password`） | **无** | 否 | ✅ `:17` | **启动失败**（`:5`） | ✅ 快速失败 |
| 3 | `TASK_CONTROL_DB_PASSWORD` | Task Control | 元数据库 `task_control_app` 认证 | **是** | 同上（secret `task_control_db_password`） | **无** | 否 | ✅ `:18` | **启动失败**（`:5`） | ✅ 快速失败 |
| 4 | `WORKER_RUNTIME_DB_PASSWORD` | Worker Runtime | 元数据库 `worker_runtime_app` 认证 | **是** | 同上（secret `worker_runtime_db_password`） | **无** | 否 | ✅ `:19` | **启动失败**（`:5`） | ✅ 快速失败 |
| 5 | `DATA_SERVICE_DB_PASSWORD` | Data Service | 元数据库 `data_service_app` 认证 | **是** | 同上（secret `data_service_db_password`） | **无** | 否 | ✅ `:21` | **启动失败**（`:5`） | ✅ 快速失败 |
| 6 | **`SPRING_DATASOURCE_PASSWORD`** | Pipeline | 元数据库 `pipeline_app` 认证 | **是** | 宿主 env；Compose 下由 secret `pipeline_db_password` → configtree `spring.datasource.password` | **无**（键本身不存在） | 否 | ❌ **`create-local-secrets.sh` 不生成 `pipeline_db_password`** | **启动失败**（Spring 标准属性缺失，Flyway/DataSource 无法初始化）【推断：无该键时由 Boot 判定为无密码→认证失败，而非启动期占位符失败】 | ⚠️ **弱**：不像其他 5 项在启动期明确报"占位符未解析"，而是延迟到连接期认证失败 |
| 7 | `IDENTITY_GATEWAY_TOKEN` | **Gateway + Identity（必须同值）** | 服务间认证令牌（`X-Gateway-Token`） | **是**（功能必需） | 宿主 env；Compose 下 secret `identity_gateway_token` → configtree `gateway/auth/gateway-token` 与 `identity/internal-auth/gateway-token` | **空字符串** `""` | 否 | ❌ **`create-local-secrets.sh` 不生成** | **服务可启动**，但 Gateway 所有 `/api/**` → **503**；Identity `/internal/auth/verify` → **401** | ✅ **安全**：空值即拒绝，绝不放行（`CallerAuthenticationClient.java:77-80`、`InternalAuthenticationController.java:61-65`） |

### 3.1 附加必需密钥（非「七密钥」但运行必需）

| 变量/文件 | 归属 | 用途 | 必需性 | 生成脚本 | 缺失行为 |
|---|---|---|---|---|---|
| `MYSQL_ROOT_PASSWORD` | Compose MySQL（基础设施） | MySQL root 初始化与 healthcheck | **是**（`compose.infrastructure.yaml:9` 用 `:?` 强制） | ✅ `:16` | `docker compose config` **直接失败** |
| `PIPELINE_DB_PASSWORD` | Compose MySQL（基础设施） | 创建 `pipeline_app` 账号 | **是**（`compose.infrastructure.yaml:14` 用 `:?` 强制） | ❌ **不生成** | `docker compose config` **直接失败**【实证：`deploy/compose/.env` 无此键】 |
| `nacos_username` / `nacos_password` | Nacos（基础设施） | Nacos 认证 | 仅 `NACOS_AUTH_ENABLE=true` 时 | ✅ `:22-23` | 当前本机两文件均 **0 字节**，且 `.env` 中 `NACOS_AUTH_ENABLE=false` |
| `identity_api_keys.yaml` | Identity | API Key 凭证表（SHA-256 哈希） | 需业务 API 调用时 | ❌ **不生成** | `api-keys: []` → 全部 401 |
| `NACOS_AUTH_TOKEN` / `NACOS_AUTH_IDENTITY_KEY` / `NACOS_AUTH_IDENTITY_VALUE` | Nacos 容器 | Nacos JWT 与节点身份 | 仅开启认证时 | ✅ `:26-28` | 本机 `nacos-server.env` 仅含占位注释行 |
| `DORIS_PASSWORD` | PM / Worker / DS | Doris 连接 | 仅 `DORIS_ENABLED=true` 时 | ✅（生成 0 字节 `platform.doris.datasource.password`） | Doris 池不创建；启用后 `requireReady()` 抛异常 |

### 3.2 密钥生成脚本的实际覆盖缺口【实证】

`deploy/compose/create-local-secrets.sh` 实际写入 **9 个文件**（`:16-28`）：`mysql_root_password`、`ingestion_db_password`、`task_control_db_password`、`worker_runtime_db_password`、`platform_management_db_password`、`data_service_db_password`、`nacos_username`、`nacos_password`、`nacos-server.env`。

`compose.yaml:289-311` 声明 **11 个必需 secret**。缺口：

| Compose 声明 | 生成脚本 | 结论 |
|---|---|---|
| `pipeline_db_password` | ❌ | **缺失** |
| `identity_gateway_token` | ❌ | **缺失** |
| `identity_api_keys.yaml` | ❌ | **缺失** |
| `mysql_root_password` | ✅ 生成 | 但 `compose.infrastructure.yaml` **无 `secrets:` 段**，healthcheck 读不到【实证】 |
| 其余 6 个 DB 密码 + 2 个 Nacos | ✅ | 正常 |

> **CI 已补齐这三项**（`.github/workflows/ci.yml:73` 写 `pipeline_db_password`；`:100-111` 生成 `identity_gateway_token` 与 `identity_api_keys.yaml`）。
> **本地脚本未补齐** —— CI 与本地开发路径**不一致**，这是 F1-02B 的核心修复点之一。

---

## 4. 密钥加载来源与调用链

### 4.1 容器路径（Compose，当前实际运行的形态）

```
deploy/compose/secrets/<file>            （宿主，0700 目录 / 部分 0444）
        │  Compose `secrets:` + `target:`
        ▼
/run/secrets/<mapped-name>               （容器内）
        │  SPRING_CONFIG_IMPORT=optional:configtree:/run/secrets/     [compose.yaml:8]
        ▼
ConfigTreePropertySource
  · 文件名 → 配置键（`/` 与 `_` → `.`）
  · 例：platform_management_db_password → spring.datasource.password
        │
        ▼
application.yml 中的 ${...} 占位符 / Spring 标准属性
```

**映射明细【实证，`compose.yaml`】**：

| 服务 | secret source | target（configtree 文件名） | 落到配置键 |
|---|---|---|---|
| PM | `platform_management_db_password` | `spring.datasource.password` | `spring.datasource.password` |
| Ingestion | `ingestion_db_password` | `spring.datasource.password` | 同上 |
| Pipeline | `pipeline_db_password` | `spring.datasource.password` | 同上（**正好补上 YAML 缺的键**） |
| Task Control | `task_control_db_password` | `spring.datasource.password` | 同上 |
| Worker Runtime | `worker_runtime_db_password` | `spring.datasource.password` | 同上 |
| Data Service | `data_service_db_password` | `spring.datasource.password` | 同上 |
| Gateway | `identity_gateway_token` | `gateway/auth/gateway-token` | `gateway.auth.gateway-token` |
| Identity | `identity_gateway_token` | `identity/internal-auth/gateway-token` | `identity.internal-auth.gateway-token` |
| Identity | `identity_api_keys` | `identity/api-keys.yaml` | 经 `SPRING_CONFIG_ADDITIONAL_LOCATION` 作为独立 YAML 加载（`compose.yaml:92`） |
| 全服务 | `nacos_username`/`nacos_password` | `spring.cloud.nacos.discovery.username`/`password` | 同键 |

> ⚠️ **关键观察**：容器路径下，pipeline 的 `spring.datasource.password` 由 **configtree 直接提供**，**不经过** `PIPELINE_DB_PASSWORD` 环境变量。因此「pipeline 用 `SPRING_DATASOURCE_PASSWORD`」这一反直觉现象**只在宿主机/IDEA 路径下暴露**，在容器内被 configtree 掩盖。这正是 F0 与 `.run/README.md` 反复强调它的原因。

### 4.2 宿主机路径（Developer Edition 目标形态）

```
IDEA Run Configuration .run/N-xxx.run.xml
  ├── <envs> 显式值（端口、Nacos 地址、目录、开关）      ← 无任何密钥
  └── 继承 IDEA 进程环境（登录 shell export 的密钥）
        │
        ▼
JVM System Properties (-D)  ← 当前无任何 .run.xml 使用
        │
        ▼
OS 环境变量（.zshrc / .bashrc export）
        │
        ▼
application-{profile}.yml（仅 PM / Worker / DS）
        │
        ▼
application.yml
```

**当前实际状态【实证】**：

- `.run/*.run.xml` **零密钥**（9 个文件逐一核对 `<env>` 项，只有端口、Nacos 地址、目录、4 个布尔开关）。
- 密钥**只能**来自登录 shell `export`（`.run/README.md:40-53` 推荐方式），或第三方 EnvFile 插件（`net.ashald.envfile` 扩展在 9 个文件中均为 `IS_ENABLED=false`）。
- `.run/.env.local.example` 是**唯一完整的 7 项模板**（`.run/README.md:20-28`），但它只是模板，**没有任何代码或脚本读取它**。

### 4.3 调用链（密钥从配置到实际使用）

| 密钥 | 消费代码位置 | 校验强度 |
|---|---|---|
| 5 × DB 密码 | Spring Boot `DataSourceProperties` → Hikari（自动配置或 `DorisDataSourceConfiguration` 中显式重建） | 框架级；缺失即启动失败 |
| `SPRING_DATASOURCE_PASSWORD` | 同上（pipeline） | 同上，但缺失表现为连接期认证失败 |
| `IDENTITY_GATEWAY_TOKEN`（Gateway 侧） | `CallerAuthenticationClient.java:48`（`@Value`）→ `:77-80` 空值拦截 → `:88` 写入 `X-Gateway-Token` 头 | **强**：空值 → 503，恒定时间无泄露 |
| `IDENTITY_GATEWAY_TOKEN`（Identity 侧） | `InternalAuthenticationController.java:49`（`@Value`）→ `:61-65` 空值/不匹配 → 401 | **强**：`MessageDigest.isEqual` 恒定时间比较 |
| API Key 哈希 | `ApiKeyCredentialRepository.java:28`（`@ConfigurationProperties(prefix="identity")`）→ `ApiKeyCredential.parseSecretHash()` 强制 64 位小写 hex | **强**：格式错即 `IllegalArgumentException`；重复 keyId 即 `IllegalStateException` |
| API Key 明文比较 | `ApiKeyCredential.matches()`（`:59-64`）→ `MessageDigest.isEqual` | **强**：恒定时间 |
| Doris 密码 | `DorisProperties` → `DorisDataSourceConfiguration.dorisDataSource()` → `requireReady()` 仅校验 URL/用户名（`DorisProperties.java:55-61`），**不校验密码** | **中**：密码允许空（`DorisProperties.java:23` 注释"当前 local 的 root 没有密码"） |

---

## 5. Spring Profile 使用情况

### 5.1 声明情况【实证】

| 服务 | `spring.profiles.active` 默认值 | Profile 文件 | IDEA `ACTIVE_PROFILES` | Compose `SPRING_PROFILES_ACTIVE` |
|---|---|---|---|---|
| Gateway | **未声明** | 无 | 未设置 | 未设置 |
| Identity | **未声明** | 无 | 未设置 | 未设置 |
| Platform Management | **未声明** | local / dev / prod / test | `local` | 未设置 |
| Ingestion | **未声明** | 无 | 未设置 | 未设置 |
| Pipeline | **未声明** | 无 | 未设置 | 未设置 |
| Scheduler | **未声明** | 无 | 未设置 | 未设置 |
| Task Control | **未声明** | 无 | 未设置 | 未设置 |
| Worker Runtime | **未声明** | local / dev / prod / test | `local` | 未设置 |
| Data Service | **未声明** | local | `local` | `local`（`compose.yaml:267`） |

**结论：9/9 服务均未在配置文件中声明 `spring.profiles.active` 或 `spring.profiles.default`。** 不指定时运行 Spring `default` 组。

### 5.2 Profile 内容的真实作用域【实证】

`platform-management` 与 `worker-runtime` 的 `dev`/`prod`/`test` 三个 Profile 文件**内容完全相同**，仅声明 `platform.doris`：

```yaml
# application-dev.yml / -prod.yml / -test.yml（三份内容一致）
platform:
  doris:
    enabled: ${DORIS_ENABLED:false}
    datasource:
      url: ${DORIS_JDBC_URL:}
      username: ${DORIS_USERNAME:}
      password: ${DORIS_PASSWORD:}
      connection-timeout: ${DORIS_CONNECTION_TIMEOUT:5000}
```

即：**这三个 Profile 的唯一差异是"不提供 local 的 `192.168.0.198` 默认值"**，其余配置（数据源 URL、Kafka、Nacos、密钥变量）**完全没有按环境分化**。

### 5.3 Profile 体系的三个结构性问题

1. **Profile 只覆盖 Doris，不覆盖其他任何环境差异。** 数据源 URL、Kafka 地址、服务间地址全部靠环境变量，Profile 体系名不副实。
2. **`deploy/environments/.env.{local,dev,test,prod}.example` 也只含 `DORIS_*` 五项**（实测 5 键），暗示"环境差异只有 Doris"，与实际情况不符。
3. **`dev`/`prod`/`test` 从未被任何 IDEA 配置或 Compose 使用**，属于"存在但未被验证"的配置面。

### 5.4 Profile 与 local 语义的历史包袱

`data-service/application-local.yml:1` 注释与 `deploy/environments/.env.local.example:4` 明确写：**"Alienware 是 local 基础设施，不是独立 Profile"**。这使 `local` 同时承担"本机 Docker 基础设施"与"局域网 Alienware 主机"两种语义，是 P1-03（硬编码 `192.168.0.198`）的根因。

---

## 6. 配置优先级实际核验

### 6.1 项目实际的配置源清单【实证】

对全仓 `application*.yml` 逐项检索：

| 潜在配置源 | 是否存在于项目 | 证据 |
|---|---|---|
| `spring.config.import` | ❌ 主配置无；仅 Compose 以**环境变量** `SPRING_CONFIG_IMPORT` 注入 | `grep -rn "config.import"` 仅命中 `compose.yaml:8` |
| `spring.config.location` | ❌ 全仓零命中 | `grep` 零结果 |
| `spring.config.additional-location` | ❌ 主配置无；仅 Compose 环境变量（Identity 专用） | `compose.yaml:92` |
| `spring.profiles.active` / `.default` | ❌ 9/9 未声明 | §5.1 |
| `.mvn/maven.config` / `jvm.config` | ❌ **不存在**，`.mvn/` 只有 `wrapper/` | `find .mvn -type f` 仅 1 个文件 |
| `spring.application.json` 文件 | ❌ 不存在 | — |
| 自定义 `EnvironmentPostProcessor` / `ConfigData` 钩子 | ❌ 不存在 | `grep "EnvironmentPostProcessor"` 零命中；`platform-observability-starter` 的 `AutoConfiguration.imports` 不含配置源 |
| `SPRING_APPLICATION_JSON` | ⚠️ **仅 1 处**：`compose.doris-poc.override.yaml:41` 给 data-service 覆盖 `storage-profiles` 列表 | 见下 |

**结论：项目没有引入任何自定义配置源。** 因此实际生效顺序完全由 Spring Boot 4 默认链决定，**不存在项目自定义覆盖**。

### 6.2 实测验证（Spring `SystemEnvironmentPropertySource`）【实证】

用本机 `spring-core-6.2.6` + `spring-jcl-6.2.6` 直接实例化 `SystemEnvironmentPropertySource`，验证「环境变量名 → 配置键」的实际解析结果：

```
=== 显式占位符所对应的属性（项目实际用法） ===
PLATFORM_DORIS_DATASOURCE_URL    -> platform.doris.datasource.url              : OK
PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT -> platform.data-service.local-file-root : OK
SERVER_PORT                      -> server.port                                : OK
PLATFORM_DORIS_ENABLED           -> platform.doris.enabled                     : OK
WORKER_RUNTIME_RUNNER_LEASE_DURATION -> worker-runtime.runner.lease-duration    : OK
GATEWAY_AUTH_REQUEST_TIMEOUT     -> gateway.auth.request-timeout               : OK

=== 带下划线的属性段（最易出错处） ===
PLATFORM_DATA_SERVICE_LOCAL_FILE_READER_ENABLED
                                 -> platform.data-service.local-file-reader-enabled : OK

=== 反例：非显式占位符路径（relaxed binding 到标准属性） ===
PLATFORM_MANAGEMENT_DB_PASSWORD  -> spring.datasource.password                : NO MATCH
DATA_SERVICE_DB_PASSWORD         -> spring.datasource.password                : NO MATCH
SPRING_DATASOURCE_PASSWORD       -> spring.datasource.password                : OK  ← pipeline 走这条
```

**关键结论【实证】**：
1. 项目 90% 的配置采用**显式 `${VAR}` 占位符**，此时环境变量名是**逐字**匹配，与 relaxed binding 规则无关 —— 这就是 `PLATFORM_MANAGEMENT_DB_PASSWORD` 能生效的原因。
2. **pipeline 是唯一例外**：它没有占位符，走 relaxed binding 到标准属性，因此**只有 `SPRING_DATASOURCE_PASSWORD` 有效**，`PIPELINE_DB_PASSWORD` 在此处**确实无效**（`.run/README.md` 的说法得到独立验证）。

### 6.3 实际生效顺序

| 优先级 | 来源 | 生效范围 | 证据等级 |
|---|---|---|---|
| 1（最高） | 命令行 `--key=value` | 全部 | 【推断】Spring 默认；项目未禁用 |
| 2 | JVM System Properties `-Dkey=value` | 全部 | 【实证】`SystemEnvironmentPropertySource` 之上；**项目当前零使用** |
| 3 | OS 环境变量 | 全部 | 【实证】§6.2 |
| 4 | `SPRING_APPLICATION_JSON` | 仅 data-service（Compose Doris POC） | 【实证】`compose.doris-poc.override.yaml:41`；注释明确"replaces the indexed list as a whole" |
| 5 | `application-{profile}.yml`（profile 外置） | PM / Worker / DS | 【推断】框架默认 |
| 6 | `application.yml`（classpath） | 全部 | 【实证】文件存在 |
| 7（最低） | `application.properties` | **项目不存在** | 【实证】`find` 零命中 |

> **诚实声明**：第 1、5 项标为【推断】，因为本轮**未启动任何 Spring Boot 应用**（任务禁止启动服务）。第 3、4、6 项为本轮实证。**项目没有引入任何会改变该顺序的自定义配置源（§6.1 已穷举），因此该顺序与框架默认一致，不存在"项目特有优先级"。**

### 6.4 `optional:` 前缀的静默失效风险【实证】

两处 `optional:` 前缀会**吞掉缺失错误**：

| 位置 | 配置 | 缺失时行为 |
|---|---|---|
| `compose.yaml:8` | `SPRING_CONFIG_IMPORT: optional:configtree:/run/secrets/` | 目录缺失 → **不报错，静默跳过** → 所有密码为空 → 表现为"认证失败"而非"配置缺失" |
| `compose.yaml:92` | `SPRING_CONFIG_ADDITIONAL_LOCATION: optional:file:/run/secrets/identity/api-keys.yaml` | 文件缺失 → **不报错** → `api-keys: []` → 全部 401 |
| `compose.yaml` secrets 段 | 若 secret 源文件不存在 | Compose 层报错（非 optional） |

**风险**：容器内 `configtree` 目录不存在时，Spring 不会失败，而是让所有 `spring.datasource.password` 落空 → MySQL 认证失败。**故障现象被推迟且误导**（看起来像"密码错误"，实际是"密钥没挂载"）。

---

## 7. 跨平台问题清单

> **验证状态**：macOS = 本机实测；Ubuntu = 仅 CI 容器模式间接证据；Windows = **完全未验证**（静态分析）。

| # | 问题 | 影响平台 | 证据 | 等级 |
|---|---|---|---|---|
| X1 | 三处默认路径 `/var/lib/data-platform/worker-output` 在 macOS 不可写 | macOS ❌ / Windows ❌ / Ubuntu ⚠️ | `worker-runtime/application.yml:80`、`data-service/application-local.yml:5`、`platform-management/application.yml:29`；实测 `test -w /var/lib` = **NO**（`root:wheel`） | **P0** |
| X2 | 零 PowerShell 脚本、零 Windows 文档 | Windows ❌ | `git ls-files` 无 `.ps1`；`grep -i "windows\|powershell"` 在 `docs/`、`README.md`、`AGENTS.md` **零命中** | **P0** |
| X3 | 8 个 bash 脚本中 **2 个提交为 mode 100644**（不可执行） | macOS / Ubuntu | `git ls-files -s deploy/`：`create-local-secrets.sh` 与 `initialize-local-nacos-auth.sh` = `100644`；`deploy/poc/*.sh` = `100755` | **P1** |
| X4 | `sha256sum` 在 macOS 不存在（CI 用 `sha256sum`，macOS 需 `shasum -a 256`） | macOS ⚠️ | `.github/workflows/ci.yml:106`；`.env.example:21` 示例用 `shasum`，两处不一致 | **P2** |
| X5 | `openssl` 依赖（`create-local-secrets.sh` 全流程） | Windows ❌ | `create-local-secrets.sh:16-28`（8 处 `openssl rand`） | **P0** |
| X6 | `jq` 依赖（`initialize-local-nacos-auth.sh`） | Windows ❌ | `initialize-local-nacos-auth.sh:23,27` | **P1** |
| X7 | `bash` 4+ 特性（`[[ ]]`、`=~`、数组） | Windows ❌（需 Git Bash/WSL） | `create-local-secrets.sh:1`（`#!/usr/bin/env bash`）、`01-create-databases.sh:13`、`deploy/poc/*.sh:33,45,63` | **P0** |
| X8 | `Dockerfile.service` 与 Compose 用 `bash -ec` 入口 | Windows（Docker Desktop 内 Linux 容器，**不受影响**） | `compose.infrastructure.yaml:48` | — |
| X9 | `mvnw.cmd` 为 CRLF（正确），`mvnw` 为 LF（正确） | 全部 ✅ | `file mvnw mvnw.cmd` | 无问题 |
| X10 | **无 `.gitattributes`** → 跨平台 checkout 换行符不受控 | 全部 ⚠️ | `ls .gitattributes` = 不存在 | **P2** |
| X11 | 密钥文件权限：`secrets/` 目录实测 **`drwxr-xr-x`（755）**，脚本声明 `chmod 700` | macOS / Linux ⚠️ | `stat -f "%Sp" deploy/compose/secrets` = `drwxr-xr-x`；`create-local-secrets.sh:8` 意图 `chmod 700` —— **当前目录权限与脚本意图不符**（目录被重建或未执行脚本） | **P1** |
| X12 | 密钥文件权限混杂：4 个 `0600`、1 个 `0444`、1 个 `0644`、1 个 `0644` | 全部 ⚠️ | `ls -la deploy/compose/secrets/`：`ingestion_db_password`=`-r--r--r--`、`nacos-server.env`=`-rw-r--r--`、其余多为 `-rw-------` | **P2** |
| X13 | `NACOS_USERNAME`/`NACOS_PASSWORD` 环境变量在容器内由 configtree 提供，但 `.env` 中同名变量为空 | 全部 | `.env` 有 `NACOS_USERNAME=`/`NACOS_PASSWORD=`（len=0） | **P2** |
| X14 | Doris 镜像锁 `platform: linux/arm64` | Windows(x86) ❌ / Ubuntu(x86) ❌ | `compose.doris-poc.yaml:9` | **P1** |
| X15 | `192.168.0.198` 硬编码在 **4 个 tracked 文件**（3 处 override + 1 处 example） | 全部（非该网段即失败） | `compose.doris-poc.override.yaml:8,18,36`；`deploy/environments/.env.local.example:7`；另 2 处 `application-local.yml:7` | **P1** |
| X16 | 相对路径与工作目录：`.run/*.xml` 统一 `WORKING_DIRECTORY=file://$PROJECT_DIR$` | 全部 ✅ | 9/9 一致 | 无问题 |
| X17 | IDEA 与命令行一致性：**无任何 CLI 启动脚本** | 全部 ❌ | `deploy/` 下无 `run-*.sh`；F0 §E6 已记录 | **P0** |

### 7.1 macOS 实测补充

| 项 | 实测结果 |
|---|---|
| JDK | Temurin `21.0.13.1+2` ✅ |
| `/var/lib` 可写 | **NO**（`drwxr-xr-x root wheel`） |
| `/var/lib/data-platform` | **不存在** |
| `openssl` / `jq` | 系统自带可用 |
| `sha256sum` | **不存在**（需 `shasum -a 256`） |

### 7.2 Windows 特有风险（静态）

1. `Path.of("/var/lib/...")` 在 Windows 解析为**当前盘符根目录**下的 `\var\lib\...`（如 `C:\var\lib\...`），`Files.createDirectories` 可能成功但位置完全错误，且多盘符下行为不一致。
2. `HOSTNAME` 环境变量在 Windows 默认不存在 → `task-control.kafka.consumer-instance-id` 回落 `task-control`，多实例部署时会**产生相同 client.id**。
3. `.env` 文件与 Compose 变量插值在 Windows PowerShell 下需 `$env:VAR=` 语法，与 bash 完全不同。
4. IDEA `$USER_HOME$` 宏在 Windows 解析为 `C:\Users\<name>`，与 macOS `/Users/<name>` 语义一致 ✅。

---

## 8. 安全风险清单

> 本节**不复制任何泄漏内容**，只报告文件路径与风险类型。

### 8.1 高风险

| # | 风险 | 证据 | 说明 |
|---|---|---|---|
| S1 | **本地 `identity_api_keys.yaml` 含测试用途凭证**（`s3-test-key` / `s3-tester`，`expires-at: 2027-12-31`） | `deploy/compose/secrets/identity_api_keys.yaml`（结构已脱敏读取） | 该文件同时含 `local-dev-key`。**测试密钥已进入本地运行路径**。虽为哈希且文件被 Git 忽略，但缺少"测试凭证不得进入本地运行密钥库"的约束。**风险类型：测试密钥进入运行路径** |
| S2 | **`pipeline_db_password` 无生成机制**，但被 `compose.infrastructure.yaml:14` 以 `:?` 强制要求 | `create-local-secrets.sh` 未生成；`.env` 无此键 | 当前 `docker compose config` **必然失败**。开发者若临时手工填弱口令，会形成**弱密钥**。**风险类型：弱密钥 / 流程断裂** |
| S3 | **`identity_gateway_token` 无生成机制** | 同上 | 开发者若为"先跑起来"而填 `test`/`123456`，则该 Token 成为 Gateway↔Identity 唯一防线。**风险类型：弱密钥诱导** |
| S4 | **Doris `root` 账号密码为空** | `deploy/compose/secrets/platform.doris.datasource.password` = **0 字节**；`application-local.yml:8` 默认 `username: root`、`password:` 空 | 直连 `192.168.0.198:9030` 的 **root 无密码**。虽仅限 POC 库且 `DorisJdbcUrls` 白名单锁定 `data_platform_poc`，但**默认弱凭据**。**风险类型：默认密码 / 弱密钥** |
| S5 | **`compose.infrastructure.yaml` 无 `secrets:` 段**，healthcheck 却读 `/run/secrets/mysql_root_password` | `grep "^secrets:" compose.infrastructure.yaml` = **零命中**；`:28` healthcheck | healthcheck 在认证失败时 `mysqladmin ping` 仍返回 0 → **健康检查恒为 healthy**，掩盖真实故障。**风险类型：安全控制失效（非密钥泄漏）** |
| S6 | **`secrets/` 目录权限实测 755，与脚本 `chmod 700` 意图不符** | `stat` = `drwxr-xr-x`；脚本 `:8` = `chmod 700` | 同机其他用户可**列出**密钥文件名（文件本身多为 0600，内容不可读）。**风险类型：密钥文件权限不当** |
| S7 | **`nacos-server.env` 权限 0644**（其他密钥多为 0600） | `ls -la`：`-rw-r--r--` | 该文件含 `NACOS_AUTH_TOKEN`（JWT 签名密钥）与节点身份密钥。**风险类型：密钥文件权限不当** |

### 8.2 中风险

| # | 风险 | 证据 |
|---|---|---|
| S8 | **`optional:` 前缀使密钥缺失静默通过** | `compose.yaml:8,92`。configtree 目录缺失 → 所有密码为空 → 认证失败，而非启动期明确报错。**风险类型：静默失败** |
| S9 | **`NACOS_AUTH_ENABLE=false` 且 Nacos 无认证** | `.env` 中 `NACOS_AUTH_ENABLE`（len=5 → `false`）；`nacos_username`/`nacos_password` 均 0 字节。当前仅绑 `127.0.0.1:8848`（`compose.yaml:36`）缓解，但**无认证的服务发现**在多人开发机上等于开放注册中心。**风险类型：默认无认证** |
| S10 | **`192.168.0.198` 硬编码 + `root` 默认用户** | 4 个 tracked 文件 + 2 个 `application-local.yml`。任何人 clone 后启用 `local` profile 即尝试连接**他人局域网机器**。**风险类型：配置意外指向非授权主机** |
| S11 | **`.env` 中 `PLATFORM_MANAGEMENT_DB_PASSWORD` 长度 27，其余为 64** | `.env` 键名+长度核对：`PLATFORM_MANAGEMENT_DB_PASSWORD (len=27)` vs 其余 6 个 `(len=64)` | 27 字符**非 `openssl rand -hex 24`（应为 48）或 `-hex 32`（64）的标准产物**，疑为手工设置。虽仍满足 `[A-Za-z0-9_-]+` 校验，但**不符合生成脚本约定**，轮换时易遗漏。**风险类型：密钥来源不一致** |
| S12 | **`pipeline` 的密码变量名与其余 8 服务不一致** | `pipeline/application.yml:1-6` 无 `password` 键 | 运维/新人极易误用 `PIPELINE_DB_PASSWORD` 导致**静默使用空密码**（连接期才失败）。**风险类型：配置歧义导致弱凭据** |
| S13 | **测试密钥可能进入正式路径**：`identity.api-keys` 为**纯配置**，无"profile 隔离" | `identity/application.yml:20` `api-keys: []` | 若有人把本地 `identity_api_keys.yaml` 复制到共享环境，`s3-test-key` 会直接生效。**风险类型：测试密钥进入正式运行路径** |
| S14 | **`.idea/` 被忽略，但 `workspace.xml` 含本机路径** | `.gitignore:28`；`.idea/workspace.xml` 148 行，**零密钥命中**（实测 `grep` 无 password/token/secret） | 当前干净，但**无强制约束**。**风险类型：IDE 本地文件泄漏（当前未发生）** |

### 8.3 低风险 / 已正确防护（应记录为"做对了"）

| 项 | 结论 | 证据 |
|---|---|---|
| 真实密钥是否入库 | ✅ **否** | `git ls-files` 无 `secrets/`、无 `.env`；仅 `.example` 模板被跟踪 |
| `.env` 是否忽略 | ✅ 是 | `.gitignore:40` `.env` |
| `secrets/` 是否忽略 | ✅ 是 | `.gitignore:58` `deploy/compose/secrets/` |
| `.run/.env.local` 是否忽略 | ✅ 是 | `.run/.gitignore:5` |
| `.run/*.run.xml` 是否含密钥 | ✅ **零密钥** | 9 文件逐一核对 `<env>` |
| 日志是否输出密钥 | ✅ **否** | 全仓 `grep "log.*(password\|token\|secret\|apiKey)"` 仅 3 处，**全部只打 keyId 或状态**（`ApiKeyCredentialRepository.java:60`、`InternalAuthenticationController.java:62,73,85`） |
| Gateway Token 比较是否恒定时间 | ✅ 是 | `InternalAuthenticationController.java:97-105` `MessageDigest.isEqual` |
| API Key 是否只存哈希 | ✅ 是 | `ApiKeyCredential.parseSecretHash()` 强制 64 位 hex；`ApiKeyCredentialRepository` 注释明确"只保存 SHA-256 哈希" |
| 空 Token 是否退化为匿名 | ✅ **否** | `CallerAuthenticationClient.java:77-80` → 503；`InternalAuthenticationController.java:61-65` → 401 |
| Mock/Fake 是否误入生产 | ✅ 否 | `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED:false`（`application.yml:74`）；CI 显式设 `false`（`ci.yml:42`） |
| Doris 目标库白名单 | ✅ 是 | `DorisJdbcUrls.requirePocDatabase()` 强制 `data_platform_poc`，且拒绝 URL 内嵌用户名/密码 |
| 生产库保护 | ✅ 是 | `compose.doris-poc.override.yaml` 仅本地；`application-prod.yml` 的 Doris URL 为空 |
| 文档是否泄漏密钥 | ✅ 否 | 全篇 `<keyId>.<secret>`、`$HASH`、`<REDACTED>` 占位 |

### 8.4 安全风险总评

**「密钥不入 Git」这一维度当前是干净的**，且代码层的认证失败语义（空值即拒绝、恒定时间比较、只打 keyId）**实现质量高于一般 POC**。

风险集中在**运维与流程层**：
1. 密钥**生成脚本不完整**（3 项缺失）→ 诱导手工填弱值；
2. **Doris root 空密码** + 硬编码局域网地址；
3. **`optional:` 静默失败**掩盖真实故障；
4. **文件权限与脚本意图不一致**（目录 755）；
5. **测试凭证混入本地运行密钥库**。

---

## 9. 当前配置体系的主要问题

| # | 问题 | 本质 | 影响 |
|---|---|---|---|
| P1 | **无统一配置入口** | 开发者需手工 `export` 7 个变量，且 `pipeline` 用不同变量名 | IDEA、CLI、Maven Wrapper 三条路径配置方式各不相同 |
| P2 | **密钥生成脚本与 Compose 声明不一致** | `create-local-secrets.sh` 缺 3 项；`.env` 缺 `PIPELINE_DB_PASSWORD` | 干净环境**无法启动基础设施** |
| P3 | **`optional:` 吞掉缺失错误** | configtree 与 additional-location 均 `optional:` | 故障现象误导（"密码错"实为"没挂载"） |
| P4 | **Profile 体系名不副实** | 只覆盖 Doris；`dev`/`prod`/`test` 从未被使用 | 无法表达真实环境差异 |
| P5 | **容器与宿主机配置机制分叉** | 容器靠 configtree，宿主机靠环境变量 | pipeline 的密码变量名差异在容器内被掩盖，在宿主机暴露 |
| P6 | **默认路径不可跨平台** | `/var/lib/...` 在 macOS/Windows 不可用 | 三服务宿主机启动失败 |
| P7 | **`local` profile 语义过载** | 同时表示"本机 Docker"与"局域网 Alienware" | 硬编码 `192.168.0.198` |
| P8 | **零 CLI 启动能力** | 无 `run-*.sh` / `.ps1` | 事实依赖 IDEA |
| P9 | **无 Windows 支持** | 零 `.ps1`、零文档、依赖 `openssl`/`jq`/`bash` | Windows 开发者无法参与 |
| P10 | **变量命名不一致** | `pipeline` 用 `SPRING_DATASOURCE_PASSWORD` | 配置歧义 → 静默空密码 |
| P11 | **`create-local-secrets.sh` 非幂等** | 每次执行 `openssl rand` 覆盖全部密钥 | 重复执行会**破坏已有数据卷**的账号密码一致性（MySQL 数据卷已用旧密码初始化） |
| P12 | **`platform.doris.datasource.password` 为 0 字节且未被脚本生成** | 脚本不写该文件，但 override 引用它 | 首次使用时 Compose 报 secret 文件缺失 |

---

## 10. Developer Edition 正式配置体系建议

> 以下为**建议**，未获批准前不得视为已冻结决策。严格遵循任务 §4 的 11 条设计原则。

### 10.1 目标形态

```
仓库内（提交）                          仓库外（不提交，每开发者/每环境一份）
─────────────────────────────           ────────────────────────────────────
config/
  application-base.yml          ←──┐     ~/.data-platform/dev.env   （或项目内 .env.local，已忽略）
  application-local.yml         ←──┤              │
  application-dev.yml           ←──┤              │ 单一入口
  application-prod.yml          ←──┘              │
scripts/
  dev/bootstrap.sh   (macOS/Linux)                │
  dev/bootstrap.ps1  (Windows)                    │
  dev/run-service.sh / .ps1                       │
  dev/run-all.sh / .ps1                           │
  dev/secrets-gen.sh / .ps1                       │
```

### 10.2 核心设计决策（建议）

| 决策 | 建议 | 理由 |
|---|---|---|
| **单一配置入口** | `SPRING_CONFIG_ADDITIONAL_LOCATION=file:./config/`（**9 服务统一**），配合 `spring.config.import=optional:file:./config/application-${ENV}.yml` | 开发者**不需要改九份 `application.yml`**；仓库内 `config/` 只放非敏感默认值 |
| **单一密钥入口** | 一个 `.env.local`（已忽略），由 `bootstrap.sh/.ps1` 读取并 `export`；**IDEA 用 EnvFile 指向同一文件** | IDEA / CLI / `mvnw` 三者共享同一份；不依赖手工 `export` |
| **密钥命名统一** | 7 个变量名保持不变（`*_DB_PASSWORD` ×5 + `SPRING_DATASOURCE_PASSWORD` + `IDENTITY_GATEWAY_TOKEN`），但**在 `config/` 中为 pipeline 显式补 `spring.datasource.password: ${PIPELINE_DB_PASSWORD}`** | 消除 P10 歧义；同时保留 `SPRING_DATASOURCE_PASSWORD` 兼容 |
| **缺失即失败** | 所有密钥占位符**去掉默认值**；`configtree` 去掉 `optional:`；启动期 `@PostConstruct` 校验非空并 `throw` | 满足"缺少必需密钥时明确失败" |
| **路径可移植** | 三处 `/var/lib/...` 默认值改为 `${user.home}/.data-platform/{worker-output,manifests,data-service}` | 满足跨平台；容器内由 Compose 环境变量覆盖回 `/var/lib/...` |
| **`local` 语义拆分** | `local` = 本机 Docker 基础设施；**Alienware 地址移出所有 tracked 文件**，只允许在 `.env.local` 中出现 | 消除 P7 / S10 |
| **Profile 真实化** | `dev`/`prod`/`test` 补齐数据源 URL、Kafka、服务间地址的差异化默认值；或**删除**这三个 Profile 并改用 `ENV` 变量 | 消除"存在但未验证"的配置面 |
| **测试凭证隔离** | `identity_api_keys.yaml` 的本地版本**只允许 `local-dev-key`**；`s3-test-key` 移入 `src/test/resources` | 满足 S1 / S13 |
| **Windows 支持** | 提供 `.ps1` 等价脚本；密钥生成改用 **JDK 自带 `SecureRandom`** 的小型 Java 工具（或 PowerShell `RandomNumberGenerator`），**去掉 `openssl`/`jq` 硬依赖** | 满足 X2 / X5 / X6 |
| **脚本幂等** | `secrets-gen` 若文件已存在则**跳过**（除非 `--force`） | 修复 P11 |
| **文件权限** | 脚本显式 `chmod 700` 目录 + `chmod 600` 文件；`nacos-server.env` 也纳入 600 | 修复 S6 / S7 |

### 10.3 配置优先级（目标，显式声明）

建议在 `config/application-base.yml` 中**显式固定**，并在文档中声明：

```
1. 命令行参数 --key=value          （调试用）
2. JVM -Dkey=value                （调试用）
3. OS 环境变量（含 .env.local 导出）  ← 密钥唯一来源
4. config/application-${ENV}.yml   ← 环境差异
5. config/application-base.yml     ← 非敏感默认值
6. classpath application.yml       ← 服务内默认值
```

**明确禁止**：任何真实密钥出现在第 4/5/6 层。

### 10.4 与"不依赖容器内部 DNS"的兼容

| 当前默认值 | 问题 | 建议 |
|---|---|---|
| `gateway.auth.identity-verify-url: http://identity:8082/...` | 宿主机无法解析 `identity` | 改为 `http://127.0.0.1:8082/...`（与其余服务一致） |
| `task-control.pipeline.base-url: http://pipeline:8085` | 同上 | 改为 `http://127.0.0.1:8085` |
| 容器内 | 需要服务名 | Compose 显式覆盖（已有 `compose.yaml:109,264` 先例） |

**这一项是宿主机运行的必要修复**：当前 Gateway 与 Task Control 的**默认值都是容器 DNS 名**，宿主机不设变量即失败。

---

## 11. 需要用户确认的架构决策

| # | 决策点 | 选项 | 我的建议 |
|---|---|---|---|
| **D1** | 密钥统一入口的**物理位置** | (a) `config/` 目录 + `SPRING_CONFIG_ADDITIONAL_LOCATION`<br>(b) 仓库根 `.env.local` + 脚本 export<br>(c) 两者并存 | **(a)**：不依赖 shell 差异，IDEA/CLI 行为一致；`.env.local` 仅作 bootstrap 的输入 |
| **D2** | `pipeline` 的密码变量名 | (a) 保留 `SPRING_DATASOURCE_PASSWORD`（改文档）<br>(b) 在 YAML 补 `password: ${PIPELINE_DB_PASSWORD}`（改配置） | **(b)**：消除 8/9 与 1/9 的不一致，降低误用风险；但需保留 `SPRING_DATASOURCE_PASSWORD` 兼容期 |
| **D3** | `dev`/`prod`/`test` Profile 的存废 | (a) 补齐真实差异<br>(b) 删除，改用 `ENV` 变量<br>(c) 保留现状 | **(b)**：当前三个 Profile 内容相同且从未被使用，补齐成本高、价值低 |
| **D4** | Windows 支持范围 | (a) 一等公民（`.ps1` + JDK 生成密钥）<br>(b) 仅 WSL2/Git Bash<br>(c) 暂不支持 | **(b) 短期 + (a) 中期**：WSL2 成本最低，但需在文档中明确声明 |
| **D5** | Doris 本地形态 | (a) 继续用局域网 Alienware<br>(b) 全部改用 `compose.doris-poc.yaml`（本机）<br>(c) 两者都支持 | **(b)**：消除 `192.168.0.198` 与 `linux/arm64` 双重阻塞；Alienware 仅作可选覆盖 |
| **D6** | Doris root 空密码 | (a) 保持（POC 库 + 白名单）<br>(b) 强制设置密码 | **(b)**：即使 POC 也不应默认空密码；且 `platform.doris.datasource.password` 当前为 0 字节、无生成脚本 |
| **D7** | 基础设施 secret 注入方式 | (a) Compose `secrets:` + configtree<br>(b) 纯环境变量<br>(c) 混合 | **(c)**：基础设施（MySQL/Nacos）用 `secrets:`；应用服务统一用环境变量，避免 `optional:` 静默失败 |
| **D8** | 是否保留 `MYSQL_ROOT_PASSWORD` 在 `.env` | (a) 保留<br>(b) 移入 `secrets/` | **(b)**：当前 `.env` 有值但 `secrets/mysql_root_password` 不存在，两套来源并存是 S5 的根因 |
| **D9** | 是否引入 `spring-dotenv` 或 EnvFile 作为仓库依赖 | (a) 引入<br>(b) 不引入，靠脚本 | **(b)**：保持零插件依赖，与 `.run/README.md` 现有取向一致 |
| **D10** | 端口冲突处理（8081-8089 被容器占用） | (a) 文档要求先 `compose stop`<br>(b) 宿主机改用 9081-9089<br>(c) 脚本自动检测 | **(c)**：`run-all` 脚本预检端口并给出明确提示 |

---

## 12. 后续 F1-02B 实施建议

### 12.1 建议的 F1-02B 范围（按依赖顺序）

| 阶段 | 内容 | 前置 | 验收 |
|---|---|---|---|
| **B1** | 修复密钥生成完整性：`create-local-secrets.sh` 补 `pipeline_db_password`、`identity_gateway_token`、`identity_api_keys.yaml`（仅 `local-dev-key`）；改为**幂等**；`.env.example` 补齐全部键 | 无 | 全新 clone 执行脚本后，`docker compose config --quiet` 退出码 0 |
| **B2** | 修复 `compose.infrastructure.yaml` 缺 `secrets:` 段；healthcheck 改为验证业务账号并 `test -s` 校验文件非空 | B1 | 故意删除 secret 文件时 healthcheck 变 `unhealthy` |
| **B3** | 建立 `config/` 统一入口 + `SPRING_CONFIG_ADDITIONAL_LOCATION`；三处 `/var/lib/...` 改 `${user.home}/.data-platform/...` | D1、D4 确认 | 九服务在 macOS 宿主机仅靠 `config/` + 7 个环境变量启动成功 |
| **B4** | 修复 `gateway.auth.identity-verify-url` 与 `task-control.pipeline.base-url` 的容器 DNS 默认值 | B3 | 宿主机不设这两个变量时，`/api/**` 可正常认证 |
| **B5** | 统一 pipeline 密码变量（D2 决策后）；补齐或删除 `dev`/`prod`/`test`（D3） | D2、D3 确认 | `grep` 九服务密码变量命名一致 |
| **B6** | 跨平台脚本：`bootstrap.ps1` / `run-all.ps1`；去掉 `openssl`/`jq` 硬依赖；文件权限统一 600/700 | D4 确认 | Windows 上 `bootstrap.ps1` 生成全部密钥且 Compose 可启动 |
| **B7** | 移除 tracked 文件中的 `192.168.0.198`（D5 决策后） | D5 确认 | `git grep -n "192\.168\." -- 'services/*/src/main/*' 'deploy/compose/*.yaml'` 零命中 |
| **B8** | 文档更新：`idea-local-startup-guide.md`、`.run/README.md`、新增 `docs/development/local-secret-and-config.md` | B1-B7 | 文档与实际行为一致；无"已用 StandardEnvironment 实测确认"之类的旁证式说明 |

### 12.2 F1-02B 的硬性验收标准（建议）

1. **干净环境可启动**：全新 clone（无 `.env`、无 `secrets/`、无 `config/*.local.yml`）→ 执行 bootstrap → `docker compose config --quiet` = 0 → `up -d` → mysql/kafka/nacos 全部 `healthy`。
2. **宿主机可启动**：九服务在 macOS 与 Ubuntu 宿主机（不依赖容器 DNS、不依赖 `/var/lib`）全部启动成功。
3. **缺失即失败**：逐一删除 7 个密钥中的任意一个，对应服务**启动失败并给出明确错误**（不是 503/401 或认证失败）。
4. **零密钥入库**：`git grep` 对 7 个变量名在**非 example、非文档**文件中零命中真实值。
5. **权限一致**：`secrets/` = 700，全部密钥文件 = 600。
6. **无静默 optional**：`configtree` 与 `additional-location` 去掉 `optional:`，或补充显式启动期校验。

### 12.3 明确**不**属于 F1-02B 的内容

| 项 | 理由 |
|---|---|
| 引入 Vault / KMS / 云密钥管理 | Developer Edition 定位是本机开发，引入外部密钥服务违反"不依赖容器内部 DNS"与最小依赖原则 |
| 密钥轮换机制 | 当前无多环境、无生产部署，轮换无实际对象 |
| Doris 镜像版本统一 / `poc_events` DDL | 属 F2（F0 已分派） |
| Mock/Fake 设施清理 | 任务明确"不把 Mock/Fake 测试设施误当作生产配置问题"；当前 Mock 默认关闭，无需处理 |
| `spring-boot-starter-flyway` 与 PM 的 `spring.flyway` 未声明 | 属代码/依赖问题，且当前 Flyway 通过自动配置正常工作；如需显式化应单独建任务 |

### 12.4 风险提示

- **B1 的幂等改造会改变现有行为**：当前脚本每次覆盖全部密钥；改为幂等后，已存在旧密钥的环境不会被刷新。需在脚本中提示"如需轮换请 `--force`"。
- **B3 的 `config/` 方案需先确认 D1**，否则可能与 `.run/README.md` 现有的"登录 shell export"约定冲突。
- **B5 若选择修改 pipeline YAML**（D2-b），会改变容器内的配置解析路径（configtree 已提供该键），需回归 CI 的 pipeline 相关测试。
- **本报告未验证任何运行时行为**（未启动服务、未连接数据库、未操作 Docker）。上述所有"缺失时行为"中，标【推断】者需在 F1-02B 中以实测确认。

---

## 13. 结论摘要

| 维度 | 结论 |
|---|---|
| 基线 | ✅ HEAD `67ba644c` 与预期一致；工作区既有改动未被触碰 |
| 九服务配置 | ✅ 结构高度一致（端口、Nacos、actuator、info）；❌ 密码变量命名 8/9 一致、1/9 例外 |
| 七个密钥 | ✅ **已从代码与配置实证识别**，非猜测：5 × `*_DB_PASSWORD` + `SPRING_DATASOURCE_PASSWORD` + `IDENTITY_GATEWAY_TOKEN` |
| 密钥生成 | ❌ 脚本缺 3 项（`pipeline_db_password`、`identity_gateway_token`、`identity_api_keys.yaml`），CI 已补、本地未补 |
| 加载链路 | ✅ 容器 = configtree；宿主机 = 环境变量。两条路径机制不同，pipeline 差异在容器内被掩盖 |
| 配置优先级 | ✅ 项目无自定义配置源，顺序即框架默认；已实证环境变量→属性解析 |
| 跨平台 | ❌ `/var/lib` 三处默认值、零 PowerShell、`openssl`/`jq` 依赖、2 脚本不可执行、无 `.gitattributes` |
| 安全 | ✅ **密钥未入库、日志不泄密、空 Token 不放行、恒定时间比较**（实现质量高）<br>❌ 本地密钥库含测试凭证、Doris root 空密码、`optional:` 静默失败、目录权限 755 |
| 是否可进入 F1-02B | ✅ **建议进入**，但需先确认 §11 的 **D1、D2、D3、D5** 四项决策（其余可并行推进） |

---

## 附录 A：证据索引

| 主题 | 路径 | 关键位置 |
|---|---|---|
| 九服务主配置 | `services/*/src/main/resources/application.yml` | 各 `spring.datasource.password` 行 |
| pipeline 缺 password 键 | `services/pipeline/src/main/resources/application.yml` | `:1-6` |
| Profile 文件 | `services/{platform-management,worker-runtime}/src/main/resources/application-{local,dev,prod,test}.yml`；`services/data-service/.../application-local.yml` | 全文 |
| IDEA 配置 | `.run/*.run.xml`（9 单服务 + 1 Compound） | `<envs>`、`ACTIVE_PROFILES` |
| IDEA 说明 | `.run/README.md` | `:20-28`（7 密钥）、`:33-38`（pipeline 例外） |
| 7 密钥模板 | `.run/.env.local.example` | `:6-26` |
| 密钥生成脚本 | `deploy/compose/create-local-secrets.sh` | `:8`（`chmod 700`）、`:16-28`（生成清单）、`:32-45`（`chmod 444`） |
| Compose secret 声明 | `deploy/compose/compose.yaml` | `:8`（configtree）、`:92`（additional-location）、`:289-311`（11 secret）、`:267`（DS profile） |
| 基础设施 Compose | `deploy/compose/compose.infrastructure.yaml` | `:9-14`（`:?` 强制变量）、`:27-33`（healthcheck）；**无 `secrets:` 段** |
| Doris POC 覆盖 | `deploy/compose/compose.doris-poc.override.yaml` | `:8,18,36`（`192.168.0.198`）、`:41`（`SPRING_APPLICATION_JSON`）、`:48-49`（secret 引用） |
| `.env` 键名 | `deploy/compose/.env`（**已忽略，只读键名与长度**） | 见 §3.1、§8.2 S11 |
| 密钥目录权限 | `deploy/compose/secrets/`（**已忽略，只读文件名/长度/权限**） | 见 §7 X11/X12 |
| Gateway 认证 | `services/gateway/.../auth/CallerAuthenticationClient.java` | `:48`、`:77-80`、`:88` |
| Gateway 503 | `services/gateway/.../auth/CallerAuthenticationFilter.java` | `:86-90` |
| Identity 认证 | `services/identity/.../apikey/InternalAuthenticationController.java` | `:49`、`:61-65`、`:98-105` |
| API Key 仓库 | `services/identity/.../apikey/ApiKeyCredentialRepository.java` | `:28`、`:50-61` |
| API Key 校验 | `services/identity/.../apikey/ApiKeyCredential.java` | `:59-64`、`:75-86` |
| Doris 白名单 | `services/worker-runtime/.../doris/DorisJdbcUrls.java` | `:18-24`（`requirePocDatabase`） |
| Doris 密码允许空 | `services/worker-runtime/.../doris/DorisProperties.java` | `:23`（注释）、`:55-61`（`requireReady` 不校验密码） |
| CI 密钥生成 | `.github/workflows/ci.yml` | `:73`（pipeline）、`:100-111`（identity） |
| 忽略规则 | `.gitignore` | `:40-41`（`.env`）、`:43`（env.local）、`:55`（`.run/.env.local.example` 例外）、`:58`（`secrets/`） |
| 目录权限不符 | `deploy/compose/secrets`（`stat` = `drwxr-xr-x`） | 见 §7 X11 |
| Maven Wrapper | `.mvn/wrapper/maven-wrapper.properties` | 全文（3.3.4 / 3.9.9） |

## 附录 B：本轮执行的验证命令（可复核）

```bash
# 基线
git rev-parse HEAD && git status --short --branch
# 无默认值的占位符（7 密钥中的 5 项来源）
grep -ohE '\$\{[A-Za-z0-9_.\-]+\}' services/*/src/main/resources/application*.yml
# pipeline 缺 password 键
grep -n "password" services/pipeline/src/main/resources/application.yml
# 密钥生成脚本覆盖缺口
grep -n "write_secret" deploy/compose/create-local-secrets.sh
# Compose 强制变量
grep -n "PIPELINE_DB_PASSWORD" deploy/compose/compose.infrastructure.yaml
# 基础设施是否声明 secrets
grep -n "^secrets:" deploy/compose/compose.infrastructure.yaml
# 密钥文件权限（只读元数据）
ls -la deploy/compose/secrets/ && stat -f "%Sp" deploy/compose/secrets
# 忽略规则
git check-ignore -v deploy/compose/.env deploy/compose/secrets/identity_gateway_token
# 平台可写性（macOS）
test -w /var/lib && echo YES || echo NO
# 脚本可执行位
git ls-files -s deploy/ | grep "\.sh$"
# 硬编码局域网地址
grep -rn "192\.168\.0\.198" --include="*.yml" --include="*.yaml" --include="*.example" .
# 环境变量 → 属性 绑定实测（见 §6.2，使用本机 spring-core 6.2.6）
java -cp "<spring-core>:<spring-jcl>:." Probe2
```

> **本轮未执行**：任何服务启动、数据库连接、Docker/Compose 操作、密钥轮换、代码/配置/脚本修改、`git add`/`commit`/`push`。
