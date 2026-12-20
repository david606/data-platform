# F0 — Developer Edition 纯净正式开发版全仓库差距审计

> **文档类型**：只读调查记录（非权威，默认不加载）。不构成 ADR，不冻结任何架构决策。
> **状态**：Draft / 待评审。本文件只做只读审计，**未修改任何源码、配置、Compose、Dockerfile、`.run` 配置、文档或数据库**。
> **审计日期**：2026-12-20
> **审计基线**：分支 `feature/data-service-doris-reader`，HEAD `67ba644c1c37fa968dec22472f14dd37a7ba46bf`（`docs(dev): add IDEA local startup guide and shared run configurations`），与 `origin/feature/data-service-doris-reader` 同步（0 ahead / 0 behind）。
> **审计方式**：Git 仓库静态阅读 + 只读运行态探测（`docker ps` / `docker inspect` / `gh run view` / `./mvnw -v`）+ 已有构建与测试产物分析。**未编译、未运行测试、未启动或停止任何容器、未连接任何数据库、未执行任何 DDL/DML。**
> **审计范围**：413 个 Java 文件（main 229 / test 184）、15 个 Maven 模块、9 个应用服务、4 个共享模块、29 个 Flyway 迁移、6 个 Compose 文件、1 个 Dockerfile、8 个 Shell 脚本、1 个 CI 工作流、`docs/` 全部权威与调查文档、`.run/` 全部 13 个文件。
> **关联文档**：[业务开发就绪度审查 B0-01](../b0-01-business-development-readiness.md)、[Doris E2E CI 可行性评估 S5-01](../s5-01-doris-e2e-ci-feasibility.md)、[工程结构与 Maven 模块设计](../../development/01-engineering-structure.md)、[IDEA 本地启动指南](../../development/idea-local-startup-guide.md)、[业务扩展开发指南](../../development/business-extension-guide.md)。

> **修订记录**
>
> | 日期 | 依据 | 修订内容 |
> |---|---|---|
> | 2026-12-20 | **F1-01（Ingestion CI Route UUID 契约一致性修复）实证** | 否定本报告 §11.3 原推断「CI 导出的 `pipelineId` 不满足 Java UUID 校验」，改为「Compose 空默认值 `${VAR:-}` 导致的全空占位路由」。同步更正 §1.2、§11.5、P1-05、P2-14 中依赖该推断的表述。**原始推断保留在 §11.3，并标注为已被否定。** 其余章节未改动。 |

---

## 1. 执行摘要

### 1.1 一句话结论

**当前仓库是一个"控制面设计优秀、容器编排完整、但部署形态与 Developer Edition 目标完全相反"的 POC 成熟度工程。** 代码质量与扩展性基础好于预期，真正的差距不在业务逻辑，而在**部署形态（九服务容器化）、干净环境可启动性（Compose 变量缺失）、跨平台支持（零 Windows 能力）和验证可信度（CI 当前为红）** 四个维度。

### 1.2 分层判断

| 维度 | 就绪度 | 一句话依据 |
|---|---|---|
| 控制面设计（Write Intent / Manifest / Validation / Publication / Pointer） | **可复用，质量高** | 数据集无关、按 `datasetId` 参数化、失败关闭语义明确；CI 曾真实跑通 |
| 执行面（Claim / Lease / Heartbeat / Executor SPI） | **可复用** | Lease 续约、fencing token、心跳、抢占恢复均有实现与测试 |
| 查询面（Reader / Storage Profile） | **可复用，失败关闭** | `PhysicalReaderRegistry` 双向强校验，配置错误启动即失败 |
| **部署形态** | **完全不符目标** | 九个应用服务当前**全部以容器运行**，Compose 混合基础设施与应用 |
| **干净环境启动** | **不可用** | `docker compose config` 在当前 `.env` 下直接失败；密钥生成脚本缺 3 个必需文件 |
| **跨平台** | **仅 macOS 部分可用** | 零 Windows 文档、零 PowerShell 脚本、Doris 镜像锁 `linux/arm64` |
| **验证可信度** | **当前无绿色基线（确定性失败）** | HEAD `67ba644` 与 `2aa516e` 两次 CI 均 failure，同一错误码：`INGESTION_SOURCE_ROUTE_INVALID: cie2e: pipelineId must be a canonical UUID`。根因经 F1-01 实证为 **Compose 空默认值导致的全空占位路由**（见 §11.3） |
| 业务扩展 | **基本可用，仍有 2 处需改平台代码** | 13 步扩展清单中第 8、11 步必须改平台代码 |

### 1.3 关键数字

| 指标 | 数值 | 说明 |
|---|---|---|
| 应用服务容器化数量 | **9 / 9** | 与目标"0 / 9"直接冲突 |
| 生产代码中 `poc` 包/命名文件 | 11 个（main） | 见 §6 |
| 硬编码开发者局域网 IP 的测试类 | 21 个 | 全部指向 `192.168.0.198` |
| 具备 `dev`/`prod` Profile 的服务 | 2 / 9 | 且内容仅含 Doris 配置 |
| 宿主机启动脚本 | 0 | 无任何 start/stop/status 脚本 |
| Windows 相关文档/脚本 | 0 / 0 | 全仓零命中 |
| 本分支最后完成的 CI 结论 | **failure（连续 2 次，同一根因）** | Run [50598178779](https://github.com/david606/data-platform/actions/runs/50598178779)（HEAD）+ [50557976769](https://github.com/david606/data-platform/actions/runs/50557976769) |
| 现有 surefire 报告（本地，无密钥） | 1003 tests / 105 errors / 45 skipped | 失败根因是凭据缺失，不是代码缺陷（见 §12.3） |

---

## 2. Git 分支、HEAD 和工作区状态

### 2.1 基线事实

| 项 | 值 |
|---|---|
| 分支 | `feature/data-service-doris-reader` |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf`（短 `67ba644`） |
| 提交者 / 时间 | WayneGao / Sun Dec 20 15:46:35 2026 +0800 |
| 上游 | `origin/feature/data-service-doris-reader`，**0 ahead / 0 behind** |
| 远端 | `git@github.com:david606/data-platform.git` |
| 总提交数 | 1019 |
| 本地分支 | `architecture/data-write-publication-v1`、`feat/meituan-waimai-e2e`、`feature/data-service-doris-reader`*、`feature/platform-management-doris-poc`、`main` |

### 2.2 工作区状态（与任务描述存在差异，需澄清）

任务描述称"当前工作区存在尚未提交的本地改动"。**实测结果：已跟踪文件的工作区完全干净。**

```
$ git status --porcelain=v1
（空输出）
```

存在的是**被 `.gitignore` 排除的本地运行态**，不构成未提交改动：

| 路径 | 性质 | 说明 |
|---|---|---|
| `deploy/compose/.env` | 忽略 | 本地变量文件，含真实本机密码（不入库，符合预期） |
| `deploy/compose/secrets/` | 忽略 | 12 个本机密钥文件 |
| `deploy/environments/.env.local` | 忽略 | 本机 Doris 指向 |
| `.idea/` | 忽略 | IDE 本地配置 |
| `.pm-round5-jar-inspect/` | 未跟踪（因 `*.class` 规则被忽略） | 仓库根的一次性 jar 反编译残留 |
| `*/target/` | 忽略 | 构建产物 |

**审计处理**：全程未删除、未清理、未 stash 任何上述内容。`deploy/compose/.env` 与 `secrets/` 仅在核对**键名存在性**时读取，未输出任何值。

### 2.3 一个需要记录的矛盾

`HEAD` 提交只新增了 `.run/`、`.gitignore` 两行例外、`docs/README.md` 一行和 1093 行的 IDEA 指南（16 files, +1497）。而 `docs/development/idea-local-startup-guide.md` 自身第 13 节声称的基线是 `2aa516ec`，且正文多处描述与 `HEAD` 实际文件不一致（见 P2-08）。**文档自述的基线落后于实际 HEAD。**

---

## 3. 当前工程总体架构

### 3.1 Maven 结构（15 模块，实测）

```
data-platform (pom, 1.0.0-SNAPSHOT)
├── platform-bom                    Spring Boot 4.0.0 / Cloud 2025.1.0 / Alibaba 2025.1.0.0
├── platform-contracts              37 main 文件，含 JSON Schema、事件契约、JCS 规范化
├── platform-common-core            1 main 文件（CorrelationId）
├── platform-observability-starter  2 main 文件（MDC Filter + AutoConfiguration）
├── services/gateway                5 main / 4 test
├── services/identity               6 main / 3 test
├── services/platform-management   64 main / 42 test  ← 投入最大
├── services/ingestion             10 main / 6 test
├── services/pipeline               5 main / 2 test
├── services/scheduler              1 main / 1 test   ← 空壳
├── services/task-control          19 main / 19 test
├── services/worker-runtime        43 main / 48 test
├── services/data-service          36 main / 41 test
└── integration-tests              pom only，0 个 Java 文件   ← 空壳
```

规模：main 27,819 行 / test 35,901 行（测试行数高于主代码，属正面信号）。

### 3.2 技术基线核验（逐项实测）

| 项 | 任务声明 | 仓库实测 | 结论 |
|---|---|---|---|
| Java | 21 | `pom.xml:36 <java.version>21`、`maven.compiler.release=21`；`java -version` = Temurin 21.0.13.1 | **一致** |
| Spring Boot | 4.0.0 | 根 POM parent 4.0.0 | **一致** |
| Spring Cloud | 2025.1.0 | `platform-bom` 导入 | **一致** |
| Spring Cloud Alibaba | 2025.1.0.0 | `platform-bom` 导入 | **一致** |
| Maven Wrapper | 有 | `distributionType=only-script`，3.9.9，含 `distributionSha256Sum`；`./mvnw -v` → Maven 3.9.9 / Java 21 | **一致，且实测可用** |
| MySQL | 有 | `mysql:8.0.46`，6 个服务启用 Flyway | **一致** |
| Kafka | 有 | `apache/kafka:4.1.2` KRaft 单 broker，10 个预建 Topic | **一致** |
| Nacos | 有 | `nacos/nacos-server:v2.5.1`，**仅 Discovery，无 Config Center** | **部分一致** |
| Apache Doris | 有 | 独立 Compose `apache/doris:all-in-one-4.1.5`，**锁 `platform: linux/arm64`** | **部分一致** |
| Redis | 任务未列入必选，AGENTS.md 列为基线 | **全仓 0 处实现、0 处依赖、0 处 Compose** | **未接入** |
| XXL-JOB | 任务声明为调度目标 | **全仓 0 处依赖**；`scheduler` 仅 19 行启动类 | **未接入** |
| ODS/DWD/DIM/DWS/ADS | 目标分层 | 仅 `ods_order_poc` / `ods_payment_poc` 两张物理表；DWD/DIM/DWS/ADS **零实现** | **仅 ODS 雏形** |

### 3.3 服务间通信拓扑（实测自代码与配置）

```
                        ┌──────────────┐
   X-Api-Key ──────────►│   Gateway    │ 8081
                        │ CallerAuth   │
                        └──┬────────┬──┘
             HTTP /internal/auth/verify │ lb:// (Nacos)
                           ▼        ▼
                    ┌──────────┐  ┌──────────────────┐
                    │ Identity │  │ Ingestion  8084  │
                    │   8082   │  └────────┬─────────┘
                    └──────────┘           │ Outbox
                                           ▼
                                     ┌──────────┐
                                     │  Kafka   │
                                     └────┬─────┘
                                          ▼
                              ┌───────────────────────┐
                              │ Task Control    8087  │──HTTP──► Pipeline 8085
                              └───────────┬───────────┘
                                          │ Outbox → Kafka
                                          ▼
                              ┌───────────────────────┐
                              │ Worker Runtime  8088  │──HTTP──► Ingestion (raw payload)
                              └───────────┬───────────┘
                                          │ Outbox → Kafka
                                          ▼
                              ┌───────────────────────┐
                              │ Platform Mgmt   8083  │◄──HTTP── Data Service 8089
                              └───────────────────────┘
```

**关键观察**：Gateway 的 `/api/**` 是唯一外部入口，且使用**显式白名单路由**（`services/gateway/src/main/resources/application.yml`），`/internal/**` 与 `/actuator/**` 不经 Gateway 转发——这是设计上的优点。

---

## 4. 九个服务和共享模块分析

### 4.1 逐服务能力矩阵

| # | 服务 | main 类 | 端点 | 数据库 | Kafka | 独立可启动 | 实质实现 |
|---|---|---|---|---|---|---|---|
| 1 | Gateway | 5 | 3 | — | — | ✅ | API Key 认证过滤器 + 白名单路由 + ErrorController |
| 2 | Identity | 6 | 2 | **无 JDBC** | — | ✅ | 配置驱动的 API Key 校验（SHA-256 哈希，无持久化） |
| 3 | Platform Management | 64 | 14 | ✅ Flyway ×12 | — | ⚠️ 需密钥 | Write Intent / Manifest / Validation / Publication / Pointer / Read Contract |
| 4 | Ingestion | 10 | 3 | ✅ Flyway ×2 | ✅ 生产+消费 | ⚠️ 需密钥 | 幂等接入 + Outbox + raw payload 回放 |
| 5 | Pipeline | 5 | 9 | ✅ Flyway ×1 | — | ⚠️ 需密钥 | Pipeline 定义 + 不可变版本 + 发布 |
| 6 | **Scheduler** | **1** | **0** | — | — | ✅ | **空壳：只有 `main`，无任何调度实现** |
| 7 | Task Control | 19 | 4 | ✅ Flyway ×7 | ✅ 双消费者 | ⚠️ 需密钥 | 任务创建 + Inbox + Retry + DLT + Outbox + 结果接受 |
| 8 | Worker Runtime | 43 | 2 | ✅ Flyway ×6 | ✅ | ⚠️ 需密钥+目录 | Claim/Lease/Heartbeat + Runner + Executor SPI + Output Writer |
| 9 | Data Service | 36 | 5 | ✅ Flyway ×1 | — | ⚠️ 需密钥+目录 | Query Planner + Physical Reader 路由 + 超时/取消 |

### 4.2 共享模块质量评估

| 模块 | 评价 | 证据 |
|---|---|---|
| `platform-contracts` | **优秀**。37 个类承载事件信封、JSON Schema 校验、JCS 规范化、Dataset Read Contract、Query Definition、业务数据集 SPI。**不含业务规则**，符合 AGENTS.md 第 4 条。 | `JcsCanonicalizer`、`EventPayloadSchemaRegistry`、`DatasetReadContractDigestCalculator`、`catalog/BusinessDatasetDefinition` |
| `platform-common-core` | **极简且克制**：只有 1 个 `CorrelationId` 类。**没有变成"大杂烩"**，这一点做得比多数工程好。 | `platform-common-core/src/main/java/.../CorrelationId.java` |
| `platform-observability-starter` | **偏薄**：只有 `CorrelationIdFilter` + AutoConfiguration。无 metrics、无 tracing、无结构化日志、无错误码注册表。 | 见 §14 |

### 4.3 值得肯定的设计（可直接保留）

1. **失败关闭（fail-closed）贯穿全局**：`DatasetCatalog`、`PhysicalReaderRegistry`、`WorkerExecutorRegistry`、`WorkerOutputTypeRegistry` 四处注册表在重复/缺失/非法时**一律启动失败**，且诊断信息包含 Bean 名与修复开关。
2. **Claim 四元组不可变身份**：`task_id + attempt_id + fencing_token + claim_generation` 贯穿 Doris 写入、Manifest、Reader 读取，fencing 语义完整。
3. **物理写入后必须读回确认**：`DorisWorkerOutputWriterAdapter` 在 MySQL 登记独立提交后执行物理 INSERT，再读回校验，只有恰好一条且内容一致才写 Manifest。
4. **查询取消与超时边界明确**：`QueryExecutionDeadline` 按剩余预算向下取整为整秒设置 JDBC `setQueryTimeout`，不足一秒拒绝启动 SQL。
5. **Gateway 不信任客户端身份头**：`CallerAuthenticationFilter` 用包装请求**清除**客户端 `X-Caller-Id` 与 `X-Api-Key`，写入认证后的可信值。
6. **认证失败 401 与服务故障 503 严格区分**，Identity 不可用时**绝不放行**。

---

## 5. Docker 部署现状与目标差距

> 本节回答任务中的 **问题 C（重点）**。

### 5.1 当前部署结构（实测）

**运行态**（`docker ps`，只读）：

```
data-platform-gateway-1              Up 8 hours
data-platform-identity-1             Up 8 hours
data-platform-platform-management-1  Up 8 hours
data-platform-ingestion-1            Up 8 hours
data-platform-pipeline-1             Up 8 hours
data-platform-scheduler-1            Up 8 hours
data-platform-task-control-1         Up 8 hours
data-platform-worker-runtime-1       Up 8 hours
data-platform-data-service-1         Up 8 hours
data-platform-mysql-1                Up 8 hours (healthy)
data-platform-kafka-1                Up 8 hours (healthy)
data-platform-nacos-1                Up 8 hours (healthy)
data-platform-kafka-topic-init-1     Exited (0) 2 days ago
```

**九个应用服务 100% 以容器运行。** 当前 project 使用的 Compose 文件（从容器 label 读取）：

```
compose.infrastructure.yaml
compose.yaml
compose.doris-poc.override.yaml
compose.local.override.yaml
compose.worker-target.override.yaml
```

### 5.2 Compose 文件职责（实测）

| 文件 | 定义的服务 | 与目标的冲突 |
|---|---|---|
| `compose.infrastructure.yaml` | `mysql`、`kafka`、`kafka-topic-init` | ✅ 符合（纯基础设施） |
| `compose.yaml` | `nacos` **+ 九个应用服务** | ❌ **Nacos 属基础设施却放在应用编排里；九个应用必须移出** |
| `compose.doris-poc.yaml` | `doris` | ⚠️ 符合方向，但 `platform: linux/arm64` 限制平台 |
| `compose.doris-poc.override.yaml` | PM / Worker / DS 的 Doris 环境变量 | ❌ 应用服务专属 override |
| `compose.local.override.yaml` | worker-runtime 的 runner/mock 开关 | ❌ 应用服务专属 override |
| `compose.worker-target.override.yaml` | worker-runtime 钉死 task/attempt | ❌ 且文件头写 `Do not commit` 却已提交（P2-09） |

### 5.3 逐项回答任务问题 C

| # | 问题 | 结论 | 证据 |
|---|---|---|---|
| C1 | Compose 是否混合基础设施与九个应用服务？ | **是，且是核心问题** | `compose.yaml` 同时定义 `nacos` 与 `gateway`…`data-service` |
| C2 | 九个服务是否都有 Dockerfile？ | **是，共用一个通用 Dockerfile** | `deploy/docker/Dockerfile.service`，通过 `MODULE_PATH` + `ARTIFACT_ID` 构建 9 个镜像 |
| C3 | 是否有应用镜像构建任务？ | **有** | `compose.yaml` 每个服务 `build.context: ../..`；CI `docker compose up -d --build` |
| C4 | 是否有容器专属环境变量？ | **有，大量** | `SPRING_CONFIG_IMPORT: optional:configtree:/run/secrets/`、`PLATFORM_MANAGEMENT_DB_URL: jdbc:mysql://mysql:3306/...`、`KAFKA_BOOTSTRAP_SERVERS: kafka:9092`、`TASK_CONTROL_BASE_URL: http://task-control:8087`、`PLATFORM_MANAGEMENT_BASE_URL: http://platform-management:8083`、`WORKER_RUNTIME_INGESTION_BASE_URL: http://ingestion:8084`、`PLATFORM_MANIFEST_ROOT: /var/lib/data-platform/worker-output` |
| C5 | 是否依赖 Docker 内部 DNS？ | **是，且有两处写进了 `application.yml` 默认值** | `services/gateway/src/main/resources/application.yml:96` → `http://identity:8082/internal/auth/verify`；`services/task-control/src/main/resources/application.yml:55` → `http://pipeline:8085` |
| C6 | 是否依赖容器专属网络？ | **是** | 所有服务挂在 `data-platform_platform` bridge；MySQL/Kafka/Nacos 通过服务名寻址 |
| C7 | 九个服务是否可直接在宿主机运行？ | **部分可以，但需 7 个密钥 + 3 个目录 + 2 个地址覆盖** | 见 §9 |
| C8 | 是否存在只适用于容器环境的配置？ | **是** | 见 C4/C5；另有 `spring.config.import=configtree` 与 secret 文件映射（`target: spring.datasource.password`） |
| C9 | 如何将 Compose 收敛为纯基础设施编排？ | 见 §5.5 清单 | — |
| C10 | 是否有应用服务启动脚本仍要求 Docker？ | **是** | `deploy/poc/ods-publication-orchestrate.sh` 通过 `docker`/HTTP 调用编排；文档 §11.5 的"本地启动完整链路"就是 `docker compose up -d --build` |

### 5.4 目标部署结构

```
Compose（仅基础设施）
├── mysql          127.0.0.1:3306
├── kafka          127.0.0.1:19092（EXTERNAL listener）
├── kafka-topic-init（一次性）
├── nacos          127.0.0.1:8848
└── doris（可选）  127.0.0.1:9030 / 8030 / 8040

宿主机（JDK 21 / JVM）
├── gateway           8081   ← mvnw 或 IDEA
├── identity          8082
├── platform-management 8083
├── ingestion         8084
├── pipeline          8085
├── scheduler         8086
├── task-control      8087
├── worker-runtime    8088
└── data-service      8089
```

### 5.5 需要修改的配置和脚本清单（F2/F3 输入）

| 类型 | 路径 | 需要做什么 |
|---|---|---|
| Compose | `deploy/compose/compose.yaml` | **拆分**：`nacos` 移入 `compose.infrastructure.yaml`；九个应用服务整段删除 |
| Compose | `deploy/compose/compose.doris-poc.override.yaml` | 删除（应用专属 override 不再需要）；Doris 连接改由宿主机环境变量提供 |
| Compose | `deploy/compose/compose.local.override.yaml` | 删除 |
| Compose | `deploy/compose/compose.worker-target.override.yaml` | 删除（且它本不应提交） |
| Compose | `deploy/compose/compose.doris-poc.yaml` | 移除 `platform: linux/arm64`，或改为变量 + 文档说明 |
| Compose | `deploy/compose/compose.infrastructure.yaml` | **补 `secrets:` 段**（见 P1-08）；补 `nacos` 服务 |
| Dockerfile | `deploy/docker/Dockerfile.service` | Developer Edition 不再需要；可保留但必须移出默认路径，且补 `.dockerignore` |
| 配置 | `services/gateway/src/main/resources/application.yml:96` | 默认值改为 `http://127.0.0.1:8082/...` |
| 配置 | `services/task-control/src/main/resources/application.yml:55` | 默认值改为 `http://127.0.0.1:8085` |
| 配置 | `services/{platform-management,worker-runtime}/src/main/resources/application-local.yml` | 移除 `192.168.0.198` 默认值 |
| 脚本 | **新增** `scripts/dev/start-infra.sh`、`start-services.sh`、`stop-services.sh`、`status.sh` | 宿主机生命周期管理（当前 **0 个**） |
| 脚本 | `deploy/compose/create-local-secrets.sh` | 补生成 `pipeline_db_password`、`identity_gateway_token`、`identity_api_keys.yaml` |
| 脚本 | `deploy/compose/.env.example` | 补 `PIPELINE_DB_PASSWORD` 等缺失键 |
| CI | `.github/workflows/ci.yml` | 新增"宿主机九服务"作业，与现有容器作业并存或替换 |
| 文档 | `AGENTS.md:11`、`README.md:23` | "首期容器化部署"必须改写（P1-09） |

### 5.6 迁移风险

| 风险 | 说明 | 缓解 |
|---|---|---|
| **现有 CI 全链路作废** | 当前 CI 的全部 E2E 依赖 `docker compose up --build`；一旦应用服务移出 Compose，`ci.yml` 中 8 个验证步骤全部失效 | 必须先建立宿主机 E2E，再替换容器 E2E；不能同时删 |
| **共享卷语义丢失** | `worker-output-data` 命名卷被 Worker（写）、PM（读 Manifest）、DS（读输出）三处共享。宿主机模式下必须改为同一本地目录 | 统一 `WORKER_OUTPUT_ROOT` = `PLATFORM_MANIFEST_ROOT` = `local-file-root` |
| **secret 注入机制改变** | 容器用 configtree 把文件名映射为配置键（如 `platform.doris.datasource.password`）；宿主机只能靠环境变量或 `application-local.yml` | 定义统一的环境变量约定 |
| **端口冲突** | 8081–8089 当前被容器占用；切换期必然冲突 | `start-services.sh` 前置端口预检 |
| **Nacos 实例重复注册** | 容器实例与宿主机实例同名注册，`lb://` 可能打到容器 | 切换期用独立 `NACOS_NAMESPACE` 或先停容器 |
| **构建时间** | `Dockerfile.service` 每次 `COPY . .` + `mvn package`；无 `.dockerignore`，传输 `target/` 与 `.git` | 不再构建应用镜像即消失 |

---

## 6. POC / Mock / Fake / Fixture 分类清单

> 本节回答任务中的 **问题 A**。

### 6.1 分类总表

| 类别 | 定义 | 本仓库实例 | 是否进入正式运行路径 |
|---|---|---|---|
| **A. 正式实现** | 生产默认装配、无开关或开关默认开启、语义完整 | `DatasetCatalog`、`PhysicalReaderRegistry`、`WorkerExecutorRegistry`、`WorkerOutputTypeRegistry`、`QueryPlanner`、`QueryExecutionDeadline`、`DatasetPublicationService`、`WriteIntentService`、`ValidationRunExecutionCoordinator`、`PublishedPointerRepository`、`CallerAuthenticationFilter`、`IngestionOutboxPublisher`、`WorkerExecutionClaimRepository` | 是（保留） |
| **B. POC 业务实现** | 命名带 `poc`、物理表带 `_poc`、真实业务字段但语义明确限定 | `OdsOrderPocRow/ReadModel/DatasetDefinition`、`OdsOrderV2Poc*`、`OdsPaymentPoc*`、`WorkerOutputPocDatasetDefinition`、`PocReadModel`、`WorkerOutputContentContract`、`DorisOdsOrderWriter`、`DorisOdsPaymentWriter`、`DorisOdsOrderPhysicalReader`、`DorisOdsPaymentPhysicalReader`、`OrderWorkerExecutor`、`PaymentObservationExecutor`、`OdsOrderOutputTypeWriter`、`OdsPaymentOutputTypeWriter` | **是（默认装配）** |
| **C. POC 编排/工具** | 一次性验证工具，非运行路径 | `publication/poc/` 包 13 个类（`OdsPublicationOrchestrator*`、`JdkOdsPublicationApi`、`OdsPublicationCliPositionalArgs`…）、`deploy/poc/ods-publication-orchestrate.sh` + `.test.sh`、`deploy/compose/doris/*.sql` | 否（但打进 jar） |
| **D. Mock（生产代码中）** | 位于 `src/main` 的 Mock 语义实现 | `MockPhysicalReader`（data-service）、`MockWorkerExecutor`（worker-runtime） | **`MockPhysicalReader` 是**（见 6.3） |
| **E. Mock（仅测试）** | `src/test` 内 | `FakeOutputManifestResolver`、`StubIdentityServer`、`TestIngestionRawPayloadServer`、`DorisIntegrationTestIdentity` | 否 |
| **F. Fixture / 测试数据** | 样本报文、Schema 样例 | `docs/integration/samples/meituan/**`（12 个 `.form` 文件）、`platform-contracts/src/main/resources/schemas/` | 否（文档样本） |
| **G. 过渡兼容代码** | 明确标注 legacy | `DorisWorkerOutputWriter`（写 `poc_events`）、`DorisPhysicalReader`（读 `poc_events`）、`decodeLegacyRows`、`LEGACY_LOCATION_PREFIX`、`IngestionOutboxLegacyKafkaIntegrationTest`、`dp.ingestion.business-event.v1` Topic | **是**（`poc_events` 路径仍装配） |
| **H. 临时/实验** | 本地残留 | `.pm-round5-jar-inspect/`、`platform-contracts/platform-contracts/target/`、`deploy/compose/compose.worker-target.override.yaml` | 否（但后者被提交且在用） |

### 6.2 直接回答任务问题 A

**A1. 哪些生产代码仍然属于 POC？**

| 代码 | 位置 | 判断依据 |
|---|---|---|
| 全部 ODS Order / Payment 读写链路 | `platform-contracts/.../poc/`（11 个 main 类）、`DorisOdsOrderWriter`、`DorisOdsPaymentWriter`、`DorisOdsOrderPhysicalReader`、`DorisOdsPaymentPhysicalReader`、`OdsOrderOutputTypeWriter`、`OdsPaymentOutputTypeWriter` | 类名/包名/物理表名均带 `poc`；`OdsOrderPocRow` 只有 `order_id` 一个业务字段 |
| `OrderWorkerExecutor` | `worker-runtime/.../executor/OrderWorkerExecutor.java` | 注释自述 "First concrete pipeline executor"；输出仅 order_id |
| `PaymentObservationExecutor` | 同上 | 默认 `matchIfMissing = true`（P2-03），无 YAML 声明即生效 |
| 全部 POC 物理表 DDL | `deploy/compose/doris/ods_order_poc.sql`、`ods_payment_poc.sql` | 表名 `_poc`，`replication_allocation: 1`，BUCKETS 1 |
| POC 发布编排 CLI | `platform-management/.../publication/poc/` 13 个类 | 包名 `poc`；`OdsPublicationOrchestrator` 硬编码 ODS v1 datasetId |

**结论**：POC 不是"局部残留"，而是**当前唯一可运行的业务链路**。这是 F4 的核心工作量。

**A2. 哪些 Mock 可能进入正式运行路径？**

| Mock | 风险等级 | 分析 |
|---|---|---|
| **`MockPhysicalReader`** | **高（已进入）** | 虽不是 Spring Bean（`StorageProfileSpringConfigurationTest:46` 断言容器内无此 Bean），但 `DorisPhysicalReader:130`、`DorisOdsOrderPhysicalReader:121`、`DorisOdsPaymentPhysicalReader:130`、`LocalFilePhysicalReader:95` **全部委托给它**执行过滤/排序/分页。即：**所有生产 Reader 的查询语义引擎都叫 `MockPhysicalReader` 且位于 `src/main`** |
| `MockWorkerExecutor` | 低 | `havingValue="true", matchIfMissing=false`，且与 `OrderWorkerExecutor`（`havingValue="false"`）互斥，不会同时注册 |
| `FakeOutputManifestResolver` | 无 | 仅 `src/test` |
| `StubIdentityServer` | 无 | 仅 `src/test` |

**A3. 哪些临时配置或实验脚本需要清理？**

1. `deploy/compose/compose.worker-target.override.yaml` —— 文件头写 `Do not commit`，却已提交（commit `3267e22`），且**当前运行中的 project 正在使用它**，内部钉死了具体 `taskId=1e15f9e8…` / `attemptId=dd09a536…`。
2. `deploy/compose/compose.local.override.yaml` —— 仅切换两个布尔开关，属调试残留。
3. `.pm-round5-jar-inspect/` —— 仓库根的单文件 jar 反编译残留。
4. `platform-contracts/platform-contracts/target/` —— 嵌套路径残留。
5. `deploy/poc/ods-publication-orchestrate.sh` —— 硬编码 ODS v1，支付观察 POC 无对应脚本（`business-extension-guide.md:578` 已自述"其他开发人员无法用仓库内脚本一键复现"）。

**A4. 哪些功能只是接口存在，实际没有完整实现？**

| 功能 | 证据 |
|---|---|
| **Scheduler** | `services/scheduler/src/main/java/.../Application.java` 仅 19 行；0 个端点、0 处 XXL-JOB 依赖；注释自述"不代表调度执行闭环已实现" |
| **XXL-JOB Cron 调度** | 全仓 0 处 `xxl` 依赖（仅文档提及） |
| **Redis** | 全仓 0 处实现、0 处依赖 |
| **DWD / DIM / DWS / ADS** | 无任何表、无任何代码 |
| **退款业务** | `BusinessEventType` 有 `REFUND`，但无 Executor、无物理表、无 Reader |
| **Ingestion 验签** | `business-extension-guide.md:465` 自述"全仓 0 处签名校验实现" |
| **非 JSON 接入** | `IngestionEventService:59` 硬拒绝非 `application/json` |
| **Ingestion 路由 API** | 只能改 YAML/环境变量 + 重建服务；无运行时注册接口 |
| **数据集注册 API** | `DatasetReadContractController` 只读；注册只能靠启动期 bootstrap |
| **`integration-tests` 模块** | pom only，0 个 Java 文件 |
| **metrics / tracing** | 无 Micrometer registry、无 OpenTelemetry、无自定义 `HealthIndicator` |

**A5. 哪些功能存在代码实现但缺少有效测试？**

| 功能 | 测试缺口 |
|---|---|
| **Doris 全链路** | 21 个测试类由 `DORIS_IT_ENABLED` 门控 + 硬编码 `192.168.0.198` 并主动中止；**CI 零覆盖**；本地现有报告 45 skipped 中大部分属此 |
| **Scheduler** | 仅 1 个 `ApplicationContextTest` |
| **真实宿主机九服务启动** | 无任何自动化；`idea-local-startup-guide.md:870` 自述"九服务未实际启动" |
| **Windows / macOS / Ubuntu 跨平台** | 零测试、零 CI matrix |
| **Compose 收敛为纯基础设施** | 无（尚未发生） |
| **Ingestion 到 Doris 的完整跨服务链路** | CI 只覆盖到 `poc_events`（LOCAL_FILE + Doris legacy），不含 `ods_order_poc` / `ods_payment_poc` |

**A6. 哪些代码已经正式化，可以直接保留？**

- 四个注册表的**失败关闭 + 诊断信息**设计（`DatasetCatalog`、`PhysicalReaderRegistry`、`WorkerExecutorRegistry`、`WorkerOutputTypeRegistry`）。
- **Outbox / Inbox / Retry / DLT** 全链路（`IngestionOutboxPublisher`、`ExecutionRequestOutboxPublisher`、`OutboxPublisher`、`TaskExecutionInboxService`、`TaskExecutionConsumerRetryService`、`TaskExecutionDeadLetterService`）。
- **Claim / Lease / Heartbeat / 抢占恢复**（`WorkerExecutionClaimRepository.claimNext/renew`、`WorkerExecutionRunner.Heartbeat`、`WorkerExecutionPollingLoop`）。
- **Publication 状态机与 CAS Pointer**（`DatasetPublicationService`、`PublishedPointerRepository`、`PointerCompareAndSetResult`）。
- **Gateway 认证边界**（`CallerAuthenticationFilter` + `CallerAuthenticationClient`，401/503 分离）。
- **查询超时与取消**（`QueryExecutionDeadline`、`QueryCancellationContext`、`DorisPhysicalReader` 的 `setQueryTimeout` 预算计算）。
- **JCS 规范化与 Contract Digest**（`JcsCanonicalizer`、`DatasetReadContractDigestCalculator`）。
- **`platform-common-core` 的极简克制**。

### 6.3 特别关注项回答

**LOCAL_FILE Reader / Writer**

- Reader：`LocalFilePhysicalReader`，`@ConditionalOnProperty(platform.data-service.local-file-reader-enabled=true)`，仅在 `application-local.yml` 开启。
- Writer：`LocalWorkerOutputWriter`，**无条件 `@Component`**（无开关），构造期对 `worker-runtime.output.root` 执行 `Files.createDirectories`。默认 `/var/lib/data-platform/worker-output` —— **macOS 不可写、Windows 不存在**（P1-02）。
- 结论：**两者都是 POC 级实现，但 Writer 是默认装配且无开关**，属正式运行路径上的 POC 组件。

**Doris Reader / Writer**

- 全部由 `@ConditionalOnProperty(platform.doris.enabled=true)` 控制，**默认关闭**。
- 但 `application-local.yml` 里 `platform.doris.enabled` 的默认值是 `${DORIS_ENABLED:false}`，而 URL 默认值是 `192.168.0.198` —— **只要开发者 `export DORIS_ENABLED=true`，就会连到一个特定同事的局域网机器**（P1-03）。

**Mock Executor**

- `MockWorkerExecutor`：`havingValue="true", matchIfMissing=false` —— **隔离正确**。
- `PaymentObservationExecutor`：`havingValue="true", matchIfMissing=true` —— **默认开启**，且 `worker-runtime/src/main/resources/` 中**没有任何 `payment-observation` 配置**。属 POC 默认进入正式路径（P2-03）。

**Payment Observation vs Payment Transaction Ledger**

**区分是明确的，且已在三处硬编码声明**：

| 位置 | 声明 |
|---|---|
| `deploy/compose/doris/ods_payment_poc.sql:6-9` | "this table stores **PAYMENT OBSERVATIONS**, not payment transactions. Meituan Waimai order callbacks carry no payment transaction id; pay_type only means cash-on-delivery vs online. **Do not treat amount as a reconciled receipt.**" |
| `PaymentObservationExecutor` 类注释 | "只产出「支付观察」，**不得推断支付成功、不得生成支付流水、不得把订单总价当作已核实实收**" |
| `OdsPaymentPocRow` 字段 | 只有 `order_id`、`pay_type`、`amount`、`currency`，**无交易号、无支付状态、无对账标识** |

**结论：这一项做到了工程级自律，可直接保留为正式边界约定。** 唯一的遗留风险是 `amount` 字段名本身容易被误读为实收金额——建议在 F4 评估是否改名（如 `observed_amount`），但**不得在 F4 之前改动**（会改变 Contract Digest，使已发布数据不可读）。

**POC 专用 Profile**

- **不存在** `poc` profile。POC 靠三个开关表达：`platform.poc.bootstrap.enabled`、`platform.publication.manifest-registration.enabled`、`worker-runtime.runner.enabled`。
- `platform.poc.bootstrap.enabled` 这个名字本身把"POC"和"正式数据集登记"绑在一起 —— 新增正式数据集也必须打开一个叫 `poc` 的开关（P2 级命名债）。

**POC 专用 Compose Override**

- 3 个：`compose.doris-poc.yaml`、`compose.doris-poc.override.yaml`、`compose.local.override.yaml`（+1 个不应提交的 `compose.worker-target.override.yaml`）。

**测试专用配置**

- 6 个 `src/test/resources/application-test.yml`，全部：
  - 指向独立 `*_test_db`（`data_service_test_db`、`ingestion_test_db`、`pipeline_test_db`、`platform_management_test_db`、`task_control_test_db`、`worker_runtime_test_db`）✅
  - `spring.cloud.nacos.discovery.enabled=false` ✅
  - Kafka 使用 `.it.v1` 隔离 Topic + 独立消费组 ✅
  - `outbox.publisher.enabled=false` ✅
  - `platform.doris.enabled=false` ✅
  - 输出目录指向 `java.io.tmpdir` ✅
- **测试隔离设计质量高，可直接保留。**

---

## 7. 数据库与 Doris 正式化评估

> 本节回答任务中的 **问题 D**。

### 7.1 MySQL

| 检查项 | 结论 | 证据 |
|---|---|---|
| 能否从空库初始化全部 Schema？ | **能（6 个服务）** | 每个服务独立 `src/main/resources/db/migration/`，Flyway 在启动时自动迁移 |
| Schema 版本管理 | **有，Flyway** | 6 个服务引入 `spring-boot-starter-flyway` + `flyway-mysql` |
| 迁移脚本总数 | **29** | PM 12 / task-control 7 / worker-runtime 6 / ingestion 2 / pipeline 1 / data-service 1 |
| 版本连续性 | **PM 有缺口：V1, V2, V5–V14（缺 V3、V4）** | `git log --all` 查不到 V3/V4 的存在或删除记录（P2-06） |
| 数据库初始化 | **两层机制** | 全新卷：`mysql/init/01-create-databases.sh`（12 个库 + 10 个账号）；已有卷：`mysql/upgrade/*.sh` 4 个幂等脚本 |
| 基础数据初始化 | **仅 POC bootstrap** | `DatasetReadContractBootstrapConfiguration`、`QueryDefinitionBootstrapConfiguration`，代码驱动 + 开关门控；**无 SQL seed、无字典表、无系统参数表** |
| 数据库账号权限 | **按库隔离，但都是 `ALL PRIVILEGES`** | `GRANT ALL PRIVILEGES ON <db>.* TO '<svc>_app'@'%'` —— 无 DML-only 最小权限（P2-11） |
| 数据库升级机制 | **有，但需人工执行** | `docker compose exec mysql bash /opt/data-platform/mysql-upgrade/0X-*.sh`；CI 逐个执行验证幂等 |
| 异常恢复 | **无** | 无备份脚本、无恢复演练记录、无 `flyway repair` 流程文档 |
| 数据校验 | **有** | `ValidationRuleSetRegistryService`、`PhysicalOutputIntegrityValidationRule(V2)`、`ValidationRunExecutionCoordinator` |
| 数据发布 | **有** | `DatasetPublicationService` + `PublishedPointerRepository`（CAS） |
| 数据写入 | **有** | Outbox 模式 + 物理写入后读回确认 |

### 7.2 Doris

| 检查项 | 结论 | 证据 |
|---|---|---|
| 数据库初始化 | **缺失** | 全仓**无 `CREATE DATABASE data_platform_poc`**；`deploy/compose/doris/*.sql` 只有 2 个 `CREATE TABLE IF NOT EXISTS data_platform_poc.xxx` |
| 物理表初始化 | **部分** | 有 `ods_order_poc`、`ods_payment_poc`；**无 `poc_events` DDL**（仅在 `docs/investigation/doris-adapter/03-...md:424` 的文档片段中） |
| 表结构自动校验 | **有，强校验** | `DorisOdsOrderPhysicalReader.EXPECTED_SCHEMA` 逐列比对 `DESC` 结果（名称/类型/NULL/KEY），不一致即 `DORIS_ODS_ORDER_SCHEMA_MISMATCH` |
| 数据分层 | **仅 ODS** | DWD/DIM/DWS/ADS 零实现 |
| 数据写入 | **有** | `DorisWorkerOutputWriter`（legacy `poc_events`）、`DorisOdsOrderWriter`、`DorisOdsPaymentWriter` |
| 数据读取 | **有** | 3 个 `Doris*PhysicalReader` + `PhysicalReaderRegistry` 路由 |
| 数据校验 | **有** | `DorisPhysicalOutputVerifier`（按表硬编码分支）、`DorisPhysicalLocators`（白名单 3 张表） |
| 数据发布 | **有** | 与 MySQL 同一套 Publication/Pointer 机制 |
| 异常恢复 | **无** | 无 Doris 备份/恢复方案、无 FE/BE 故障处置文档 |
| 版本一致性 | **风险** | `compose.doris-poc.yaml` 用 `apache/doris:all-in-one-4.1.5`，但 `03-physical-version-isolation-poc-spec.md:417` 记录实际验证的是 `doris-4.0.7-rc02`（`192.168.0.198`）——**已验证环境与仓库声明的镜像不是同一个** |
| 跨平台 | **风险** | `platform: linux/arm64` 锁死架构 |

### 7.3 建议（不擅自实施）

| 建议 | 理由 | 归属阶段 |
|---|---|---|
| 为 Doris 增加 `deploy/infra/doris/init/01-create-database.sql` + `02-create-tables.sql` | 当前从空环境无法重建 Doris | F2 |
| 补 `poc_events` DDL，或明确标记该表为"只读历史，不再新建" | 消除"仓库无法重建运行依赖" | F2 / F4 |
| 统一 Doris 镜像版本与已验证版本 | 避免"镜像升级即行为变更" | F2 |
| 为 PM 的 V3/V4 缺口做决策：补空迁移或记录为"从未存在" | 防止已有卷 `validate` 失败 | F1 |
| 评估最小权限：应用账号只授 DML + 必要 DDL（Flyway 需要 DDL） | 当前 `ALL PRIVILEGES` 超出需要 | F1（可延后） |
| 建立本地数据恢复流程（`mysqldump` + 卷快照 + Doris 重建） | 当前零方案 | F5 |

---

## 8. 配置与密钥安全评估

### 8.1 密钥入库风险

| 检查 | 结论 | 证据 |
|---|---|---|
| 仓库是否包含真实密码/Token？ | **否** | `git ls-files` 无 `secrets/`、无 `.env`；启发式扫描 `git grep -E "(password\|secret\|token)\s*[:=]\s*['\"]?[A-Za-z0-9_-]{12,}"` 对非测试/非文档文件**零命中** |
| `.env` 是否被忽略？ | **是** | `.gitignore:32-33` `.env` / `.env.*`，并有 `!.env.example` 例外 |
| `secrets/` 是否被忽略？ | **是** | `.gitignore:41` `deploy/compose/secrets/` |
| `.run/` 是否含密钥？ | **否** | 13 个文件全部检查：只有 `SERVER_PORT`、`NACOS_*`、`KAFKA_BOOTSTRAP_SERVERS`、`*_BASE_URL`、`WORKER_OUTPUT_ROOT`、4 个布尔开关；**零密码、零 Token** |
| 文档是否泄漏密钥？ | **否** | IDEA 指南全篇使用 `<keyId>.<secret>`、`$HASH` 占位符；`business-extension-guide.md` 同理 |
| `.env.example` 是否含真实值？ | **否** | `KAFKA_CLUSTER_ID=abcdefghijklmnopqrstuv`（明显占位） |
| 真实密钥值出现在我的审计输出中？ | **否** | 所有密钥文件只核对**存在性与字节数**；`identity_api_keys.yaml` 的 `secret-hash` 已 `sed` 脱敏；`.env` 输出前已 `sed` 掩码 |

**结论：密钥入库风险 = 低。这一维度当前是干净的。**

### 8.2 配置优先级与本地加载

| 机制 | 现状 | 评价 |
|---|---|---|
| 配置来源 | `application.yml` → `application-{profile}.yml` → 环境变量 | 标准 Spring Boot |
| Profile 覆盖 | **仅 PM / worker-runtime / data-service 有 `application-local.yml`**；PM + worker-runtime 另有 `dev`/`prod`/`test` | 见 P1-07 |
| `spring.profiles.active` 默认值 | **九个服务均未声明** | 默认走 Spring `default` 组 |
| 容器 secret 注入 | `spring.config.import=optional:configtree:/run/secrets/` + `target: spring.datasource.password` | 容器专属机制 |
| 宿主机 secret 注入 | 只能靠环境变量（`.run/README.md` 推荐登录 shell export） | 无统一加载器 |
| IDEA 注入 | `.run/*.run.xml` 不含密钥；推荐 shell export 或 EnvFile 插件（**非仓库依赖**） | 依赖开发者手工配置 |

### 8.3 统一密钥加载机制 —— 缺失

**当前没有统一机制。** 一个开发者需要：

1. 手工 `export` 6 个数据库密码 + 1 个网关 Token（且 `pipeline` 用的是 `SPRING_DATASOURCE_PASSWORD` 而非 `PIPELINE_DB_PASSWORD`）；
2. 或安装第三方 IDEA 插件；
3. 或复制 `.env.local.example` 到 `.env.local` 并手工填值。

**而 `create-local-secrets.sh` 只生成 8 个文件，遗漏了 `compose.yaml` 明确要求的 3 个：**

| 必需 secret（`compose.yaml:289-311`） | `create-local-secrets.sh` 是否生成 |
|---|---|
| `nacos_username` / `nacos_password` | ✅ |
| `ingestion_db_password` | ✅ |
| `task_control_db_password` | ✅ |
| `worker_runtime_db_password` | ✅ |
| `platform_management_db_password` | ✅ |
| `data_service_db_password` | ✅ |
| **`pipeline_db_password`** | ❌ **未生成** |
| **`identity_gateway_token`** | ❌ **未生成** |
| **`identity_api_keys.yaml`** | ❌ **未生成** |

### 8.4 本地密钥模板

| 模板 | 存在 | 完整性 |
|---|---|---|
| `deploy/compose/.env.example` | ✅ | ❌ 缺 `MYSQL_ROOT_PASSWORD`、`PIPELINE_DB_PASSWORD`、全部 6 个 DB 密码、`NACOS_*` |
| `deploy/environments/.env.local.example` | ✅ | 只有 Doris 5 项 |
| `deploy/environments/.env.dev/test/prod.example` | ✅ | 同上 |
| `.run/.env.local.example` | ✅ | 列出 7 个必填变量（**唯一完整的模板**），但不含 DB URL |

### 8.5 误连生产环境的防护

| 防护 | 现状 |
|---|---|
| 默认不连生产 | ✅ 所有默认值是 `127.0.0.1` |
| `prod` profile 不含开发地址 | ✅ PM/worker-runtime 的 `application-prod.yml` 明确留空 `DORIS_JDBC_URL` |
| **`local` profile 默认连同事的局域网机器** | ❌ `192.168.0.198`（P1-03） |
| Doris 目标库白名单 | ✅ 三个 Reader 硬校验 `data_platform_poc`，不符即拒绝连接 |
| 生产库保护 | ✅ `ods_*.sql` 头注释明确 "never apply to legacy trade_warehouse" |
| 日志泄漏密钥 | ⚠️ `OdsPublicationLogSanitizer` 存在（好）；但 `nacos-server.env` 以 `env_file` 注入，若 Nacos 容器日志打印环境变量则会泄漏（未验证） |

### 8.6 结论

- **"仓库不含真实密钥" —— 达成。**
- **"统一密钥加载机制" —— 未达成。**
- **"不同开发人员可独立配置" —— 未达成**（`192.168.0.198` + 无统一加载器 + 3 个缺失的 secret 生成）。
- **"不同环境清晰隔离" —— 部分达成**（2/9 服务有 profile）。

---

## 9. 九服务宿主机运行能力评估

### 9.1 逐服务启动条件（实测自配置）

| 服务 | 端口 | 启动硬依赖 | 必需环境变量 | 必需目录 | 可独立 Debug |
|---|---|---|---|---|---|
| gateway | 8081 | Nacos | `IDENTITY_GATEWAY_TOKEN`（缺失则 `/api/**` 全 503） | — | ✅ |
| identity | 8082 | Nacos | `IDENTITY_GATEWAY_TOKEN`（须与 Gateway 同值） | — | ✅ |
| platform-management | 8083 | Nacos + MySQL | `PLATFORM_MANAGEMENT_DB_PASSWORD` | 可选 `PLATFORM_MANIFEST_ROOT` | ✅ |
| ingestion | 8084 | Nacos + MySQL + Kafka | `INGESTION_DB_PASSWORD`、`KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:19092` | — | ✅ |
| pipeline | 8085 | Nacos + MySQL | **`SPRING_DATASOURCE_PASSWORD`**（不是 `PIPELINE_DB_PASSWORD`） | — | ✅ |
| scheduler | 8086 | Nacos | — | — | ✅ |
| task-control | 8087 | Nacos + MySQL + Kafka | `TASK_CONTROL_DB_PASSWORD`、`KAFKA_BOOTSTRAP_SERVERS`、`TASK_CONTROL_PIPELINE_BASE_URL=http://127.0.0.1:8085` | — | ✅ |
| worker-runtime | 8088 | Nacos + MySQL + Kafka | `WORKER_RUNTIME_DB_PASSWORD`、`KAFKA_BOOTSTRAP_SERVERS`、**`WORKER_OUTPUT_ROOT`** | **必须可写** | ✅ |
| data-service | 8089 | Nacos + MySQL | `DATA_SERVICE_DB_PASSWORD` | `local` profile 需可写 `local-file-root` | ✅ |

### 9.2 逐项回答任务问题 8

| 检查项 | 结论 |
|---|---|
| 是否可独立启动 | **是**，九个都是独立 Spring Boot 启动类；但 6 个需要密钥，1 个（worker-runtime）还需目录覆盖 |
| 是否可独立 Debug | **是**，`.run/*.run.xml` 提供 9 个 `SpringBootApplicationConfigurationType` 配置 + 1 个 Compound |
| 是否可通过命令行运行 | **是**（`./mvnw -pl services/xxx spring-boot:run` 或 `java -jar target/xxx.jar`），但**无任何封装脚本**，且需手工 export 7 个变量（P1-11） |
| 是否依赖 IDEA | **否，但事实上依赖** —— 唯一成体系的启动方式是 `.run/` 配置；无 CLI 脚本、无文档化的 CLI 流程 |
| 是否依赖 Docker | **是（当前实际状态）** —— 九个服务正在容器里跑；且 8081–8089 被容器占用，IDEA 启动必报 `Port already in use` |
| 是否有统一配置规范 | **部分**：`spring.application.name`、`server.port=${SERVER_PORT:80xx}`、`management.endpoints.web.exposure.include: health,info`、`probes.enabled: true`、`info.service.*` 九服务一致 ✅；但密码变量名不一致（pipeline 例外）、profile 覆盖不一致 ❌ |
| 是否有健康检查 | **有**，但**仅 `/actuator/health`**：`liveness`/`readiness` 只反映 JDBC（有 JDBC 的 6 个服务），**不反映 Kafka 连通性、Nacos 注册状态、Doris 连通性**；无自定义 `HealthIndicator`（P2-10） |
| 是否有统一日志 | **部分**：`CorrelationIdFilter` 写入 MDC，但**无 logback 配置、无 `logging.pattern` 定制，MDC 键从未被渲染进日志**（P2-01） |
| 是否可以独立停止 | **是**（`Ctrl-C` / `kill`），但无统一 stop 脚本 |
| 是否有端口冲突 | **有（当前必然冲突）**：8081–8089 全部被本项目容器 LISTEN |
| 是否有服务依赖顺序要求 | **启动期**只有三类硬依赖（MySQL/Flyway、Nacos 注册、可写目录）；**运行期** HTTP 调用不阻塞启动。因此**顺序要求弱**，但 `data-service` 需 `platform-management` 已就绪才能查到 Pointer（否则请求时失败而非启动失败） |

### 9.3 两个硬阻塞（文档已识别，实测确认）

| 阻塞 | 证据 | 影响 |
|---|---|---|
| `worker-runtime` 的 `WORKER_OUTPUT_ROOT` 默认 `/var/lib/data-platform/worker-output` | `LocalWorkerOutputWriter` 构造期 `Files.createDirectories`；macOS 上 `/var/lib` 属 `root:wheel` | 启动失败 `Cannot initialize Worker output root` |
| `pipeline` 的 `spring.datasource.password` **无 `password` 键** | `services/pipeline/src/main/resources/application.yml` 的 `spring.datasource` 只有 `url`/`username`/`hikari` | 必须用 `SPRING_DATASOURCE_PASSWORD`，`PIPELINE_DB_PASSWORD` 无效 |

### 9.4 `.run` 配置实测一致性

| 检查项 | 结论 |
|---|---|
| 文件数 | 13（9 单服务 + 1 Compound + `.env.local.example` + `.gitignore` + `README.md`），全部已跟踪 |
| `type` | 9 × `SpringBootApplicationConfigurationType` + 1 × `CompoundRunConfigurationType` ✅ |
| `module` | 与 `pom.xml` artifactId 一致（含 `data-service` 不是 `data-service-service`）✅ |
| `SPRING_BOOT_MAIN_CLASS` | 9/9 与源码包路径一致 ✅ |
| `WORKING_DIRECTORY` | 9/9 = `$PROJECT_DIR$` ✅ |
| `ACTIVE_PROFILES` | 仅 PM / worker-runtime / data-service = `local` ✅ |
| 端口 | 8081–8089 与 `application.yml` 默认值一致 ✅ |
| **`ALTERNATIVE_JRE_PATH`** | **9/9 = `temurin-21`**（文档写的是 `21`，见 P2-08） |
| 密钥 | **0 处** ✅ |
| 是否被 IDEA 实际加载 | **待验证**（审计为只读，未启动 IDEA） |

---

## 10. Windows / macOS / Ubuntu 兼容性评估

> 本节回答任务中的 **问题 B**。**必须区分静态分析与实际操作系统验证。**

### 10.1 验证状态声明（先读）

| 平台 | 实际验证 | 说明 |
|---|---|---|
| **macOS** | **部分实际验证** | 本次审计在 macOS 26.7 (arm64) 上执行：`./mvnw -v` → Maven 3.9.9 / Temurin 21.0.13.1 ✅；`docker ps` / `docker inspect` 可读 ✅；`git` 操作 ✅。**未启动任何服务**，故"九服务在 macOS 宿主机启动"仍为**未验证** |
| **Windows** | **完全未验证（静态分析）** | 无 Windows 机器、无 CI matrix、无任何 Windows 文档 |
| **Ubuntu** | **部分间接验证** | CI `runs-on: ubuntu-latest` 曾跑通全链路，但**那是容器模式**，不是宿主机模式；且最近一次为 failure |

**明确声明：本报告不声称 Windows 或 Ubuntu 宿主机模式已经验证通过。**

### 10.2 逐项回答任务问题 B

| # | 问题 | macOS | Ubuntu | Windows |
|---|---|---|---|---|
| B1 | JDK 21 是否满足要求？ | ✅ 实测 `openjdk 21.0.13.1` Temurin，`JAVA_HOME` 指向 SDKMAN 21 | ⚠️ CI 用 `actions/setup-java@v4 temurin 21`（容器模式） | ⚠️ 静态：`java.version=21`，但**无安装文档**；`mvnw.cmd` 存在 |
| B2 | Maven Wrapper 是否正常？ | ✅ `./mvnw -v` → 3.9.9，退出码 0 | ⚠️ 未在宿主机验证（CI 用的是 `./mvnw`，但跑在容器构建里） | ⚠️ `mvnw.cmd` 存在（CRLF，8481 字节，mode 100644）；`distributionType=only-script` 需要 PowerShell 或 cmd；**未验证** |
| B3 | Shell / PowerShell 脚本是否完整？ | ⚠️ 8 个 bash 脚本可用；2 个提交为 mode 100644（需 `bash x.sh` 调用） | ⚠️ 同上 | ❌ **零 PowerShell 脚本**。8 个 bash 脚本在 Windows 需 Git Bash / WSL，**无任何文档说明** |
| B4 | 路径和文件权限是否兼容？ | ❌ **`/var/lib/data-platform/worker-output` 在 macOS 不可写**（`/var/lib` 属 `root:wheel`），影响 worker-runtime / data-service(local) / PM(manifest) 三处默认值 | ⚠️ `/var/lib` 可写（root），但普通用户仍需 sudo | ❌ **`/var/lib/...` 在 Windows 根本不存在**；`Files.createDirectories("/var/lib/...")` 会解析为当前盘符根目录 |
| B5 | 环境变量是否兼容？ | ✅ 全部 `${VAR:default}` 形式 | ✅ | ⚠️ `mvnw.cmd` 与 `.run.xml` 均用环境变量；但 `task-control` 的 routes 用 `TASKCONTROL_INGESTION_ROUTES_<SOURCE>_PIPELINEID`，relaxed binding 对含 `.`/`:`/`-` 的 key 有陷阱（`application.yml:60-66` 已自述） |
| B6 | 九个服务是否可以宿主机运行？ | ⚠️ **未验证**，理论上可行（需 7 密钥 + 3 目录 + 2 地址覆盖） | ⚠️ **未验证** | ❌ **高风险未验证**：路径、脚本、权限三重不兼容 |
| B7 | 基础设施是否可以通过 Docker Compose 启动？ | ❌ **当前失败**：`docker compose config` 报 `required variable PIPELINE_DB_PASSWORD is missing a value` | ❌ 同上 | ❌ 同上 + `platform: linux/arm64` 需模拟 |
| B8 | 是否存在平台专属依赖？ | ⚠️ `openssl`、`jq`、`awk`、`sed`（`create-local-secrets.sh`、`initialize-local-nacos-auth.sh`）；`bash 4+` 特性（`deploy/poc/*.sh` 已为 bash 3.2 做兼容） | ⚠️ 同上 | ❌ `openssl` 需额外安装；`jq` 需额外安装；`bash` 需 Git Bash；`sha256sum` 在 macOS 上是 `shasum -a 256`（CI 用 `sha256sum`，macOS 无此命令） |

### 10.3 关键跨平台阻塞（按严重度）

| 编号 | 阻塞 | 平台影响 | 证据 |
|---|---|---|---|
| X1 | `/var/lib/data-platform/worker-output` 三处默认值 | macOS ❌ / Windows ❌ / Ubuntu ⚠️ | `LocalWorkerOutputWriter`、`application-local.yml`（DS `local-file-root`）、`application.yml`（PM `PLATFORM_MANIFEST_ROOT`） |
| X2 | 零 Windows 文档与脚本 | Windows ❌ | `git grep -in "windows\|powershell"` → **0 命中** |
| X3 | Doris 镜像锁 `platform: linux/arm64` | Windows(x86) ❌ / Ubuntu(x86) ❌ | `deploy/compose/compose.doris-poc.yaml:9` |
| X4 | `sha256sum` 在 macOS 不存在（CI 用 `sha256sum`，本地需 `shasum -a 256`） | macOS ⚠️ | `ci.yml:108`、`business-extension-guide.md` 未提示差异 |
| X5 | 硬编码 `192.168.0.198` | 全部平台（非本机即失败） | 21 个测试类 + 2 个 `application-local.yml` |
| X6 | 8 个 bash 脚本 + 零 PowerShell | Windows ❌ | `deploy/compose/*.sh`、`deploy/poc/*.sh`、`mysql/init|upgrade/*.sh` |
| X7 | 两个脚本 mode 100644 | Linux/macOS ⚠️（`./x.sh` 失败，`bash x.sh` 可行） | `initialize-local-nacos-auth.sh`、`mysql/upgrade/01-*.sh`、`02-*.sh` |

---

## 11. 完整数据链路实现与验证证据

### 11.1 链路分段实现矩阵

| 环节 | 代码已实现 | 自动化测试覆盖 | 真实基础设施验证 |
|---|---|---|---|
| 数据接入（HTTP intake） | ✅ `IngestionEventController` + `IngestionEventService` | ✅ `IngestionEventControllerIntegrationTest`、`IngestionEventServiceReliabilityIntegrationTest` | ✅ CI（容器） |
| 幂等 | ✅ `X-Source-Id`+`X-Source-Instance-Id`+`X-Source-Event-Id` 三元组唯一约束 | ✅ 同上（`duplicate == true` 断言） | ✅ CI 步骤 415–566 |
| Outbox（Ingestion） | ✅ `IngestionOutboxStore` + `@Scheduled` `IngestionOutboxPublisher` | ✅ `IngestionOutboxKafkaIntegrationTest`、`IngestionOutboxFailureIntegrationTest` | ✅ CI |
| Kafka 消费（Task Control） | ✅ `IngestionRecordAcceptedKafkaConsumer` | ✅ `IngestionRecordAcceptedKafkaConsumerIntegrationTest`、`IngestionRecordAcceptedKafkaBrokerTakeoverIntegrationTest` | ✅ CI |
| 任务创建与分配 | ✅ `TaskExecutionService` + `ExecutionRequestOutboxPublisher` | ✅ `TaskExecutionServiceIntegrationTest`、`ExecutionRequestOutboxKafkaIntegrationTest` | ✅ CI |
| Worker Claim / Lease / Heartbeat | ✅ `WorkerExecutionClaimRepository.claimNext/renew`、`WorkerExecutionRunner.Heartbeat` | ✅ `WorkerExecutionClaimRepositoryIntegrationTest`、`WorkerExecutionRunnerTest`、`WorkerExecutionPollingLoopTest` | ✅ CI |
| 数据写入 | ✅ `LocalWorkerOutputWriter`、`DorisWorkerOutputWriterAdapter` | ✅ 多个 `*IntegrationTest` | ⚠️ **LOCAL_FILE：CI ✅ / Doris：仅本地人工** |
| Manifest | ✅ `LocalWorkerManifestWriter`、`OutputManifestParser`、`ManifestRegistrationService` | ✅ `OutputManifestParserTest`（18）、`ManifestRegistrationIntegrationTest` | ✅ CI |
| Validation | ✅ `ValidationRuleSetRegistryService`、`PhysicalOutputIntegrityValidationRule(V2)` | ✅ 多个 `*IntegrationTest` | ✅ CI（LOCAL_FILE 规则） |
| Publication | ✅ `DatasetPublicationPreparationService`、`DatasetPublicationService` | ✅ `DatasetPublicationServiceIntegrationTest`（11） | ✅ CI |
| Published Pointer | ✅ `PublishedPointerRepository`（CAS）+ `PublishedDatasetVersionController` | ✅ `PublishedPointerRepositoryIntegrationTest`（10） | ✅ CI |
| Data Service Query | ✅ `QueryExecutionService` + `QueryPlanner` + Reader 路由 | ✅ `QueryExecutionServiceTest`、`QueryPlannerTest`、`HttpFlowTest` | ✅ CI |
| Gateway 访问 | ✅ 白名单路由 + `CallerAuthenticationFilter` | ✅ `GatewayRoutingIntegrationTest`、`GatewayAuthenticationIntegrationTest` | ✅ CI |
| Identity 认证 | ✅ `ApiKeyAuthenticationService` + `InternalAuthenticationController` | ✅ `ApiKeyAuthenticationServiceTest`、`InternalAuthenticationControllerIntegrationTest` | ✅ CI |
| 重试与失败处理 | ✅ `TaskExecutionConsumerRetryService` + `TaskExecutionDeadlineService`(DLT) | ✅ `TaskExecutionConsumerRetryServiceIntegrationTest`、`TaskExecutionDeadLetterServiceTest` | ✅ CI（含进程重启恢复） |
| 故障恢复 | ✅ Lease 过期抢占、retry 持久化 | ✅ `TaskExecutionRequestedProcessRestartIntegrationTest` | ✅ CI 步骤 566–699 |

### 11.2 验证成熟度分级（严格区分）

| 级别 | 链路 | 证据 | 可信度 |
|---|---|---|---|
| **L5 真实完整 E2E 已通过（容器模式）** | Ingestion → Kafka → Task Control → Worker → PM → Pointer → DS 查询 | CI 步骤 415–566 + 699–905；**最近一次成功：Run [50501864097](https://github.com/david606/data-platform/actions/runs/50501864097)（2026-12-19 14:57）** | **高，但仅限 Docker 部署形态** |
| **L4 真实基础设施已通过（容器）** | MySQL / Kafka / Nacos（含认证） | 同上；Nacos 认证边界步骤 223–262 | 高 |
| **L3 Mock 测试通过** | Doris 读写全链路 | 多个 `*Test`（非 IntegrationTest） | 中 |
| **L2 仅本地人工验证** | 支付观察 POC 真实 Doris 全链路 | `business-extension-guide.md:580-595`（自述"本地人工执行"、"其他开发人员无法用仓库内脚本一键复现"） | **低（不可复现）** |
| **L2 仅本地人工验证** | ODS Order 真实 Doris 发布 | `deploy/poc/ods-publication-orchestrate.sh` + 文档 | 低 |
| **L1 当前尚未验证** | **九服务宿主机模式全链路** | 无任何自动化、无任何人工记录 | **零** |
| **L1 当前尚未验证** | **Windows 全链路** | 零 | **零** |
| **L1 当前尚未验证** | **Doris 在 CI 中** | S5-01 已评估，未实施 | **零** |

### 11.3 当前 CI 状态（关键风险）

| Run | 提交 | 结论 | 失败步骤 |
|---|---|---|---|
| [50598178779](https://github.com/david606/data-platform/actions/runs/50598178779) | `67ba644`（**当前 HEAD**） | **failure** | `Verify health, Nacos registration, and graceful deregistration` → **`Readiness failed: task-control`** |
| [50557976769](https://github.com/david606/data-platform/actions/runs/50557976769) | `2aa516e` | **failure** | 同一步骤、同一服务、同一根因 |
| [50501864097](https://github.com/david606/data-platform/actions/runs/50501864097) | — | success | — |
| [50498162390](https://github.com/david606/data-platform/actions/runs/50498162390) | — | success | — |
| [50495799672](https://github.com/david606/data-platform/actions/runs/50495799672) | — | success | — |
| [50487412362](https://github.com/david606/data-platform/actions/runs/50487412362) | — | success | — |
| [50486478079](https://github.com/david606/data-platform/actions/runs/50486478079) | — | failure | — |
| [50485193341](https://github.com/david606/data-platform/actions/runs/50485193341) | — | failure | — |

#### 根因已定位（可复现，两次运行一致）

从 `gh run view 50598178779 --log` 的 `Collect Compose logs on failure` 步骤提取到 task-control 容器的完整异常：

```
task-control-1 | Caused by: java.lang.IllegalStateException:
  INGESTION_SOURCE_ROUTE_INVALID: cie2e: pipelineId must be a canonical UUID
  — 期望 pipelineId 为 UUID、pipelineVersion 形如 v1、taskType 匹配 [A-Za-z0-9._:-]{1,64}、
    sourceId 匹配 [A-Za-z0-9][A-Za-z0-9._:-]{0,127}
  at com.mtx.dataplatform.taskcontrol.ingestion.IngestionSourceRouteValidator.afterPropertiesSet
      (IngestionSourceRouteValidator.java:106)
  at com.mtx.dataplatform.taskcontrol.Application.main(Application.java:12)
```

> **⚠️ 以下「原因果链」是 F0 的初步推断，已被 F1-01 实证否定。** 保留原文以记录审计过程与历史结论，**不得再作为已确认事实引用**。实证结论见本节末尾「F1-01 实证结论」。

**原因果链（F0 初步推断 —— 已被否定）**：

1. `ci.yml:415` 的 `Verify Ingestion to Task Control to Worker Runtime end-to-end flow` 步骤中，先通过 REST 创建 Pipeline 并取得真实 `pipelineId`（UUID），然后：
   ```
   export TASKCONTROL_INGESTION_ROUTES_CIE2E_PIPELINEID="$pipeline_id"
   export TASKCONTROL_INGESTION_ROUTES_CIE2E_PIPELINEVERSION="$pipeline_version"
   export TASKCONTROL_INGESTION_ROUTES_CIE2E_TASKTYPE="PIPELINE_EXECUTION"
   docker compose up -d --force-recreate task-control
   ```
2. 但**在这之前**，`ci.yml:264` 的 `Start all services` 已经用 `docker compose up -d --build` 启动了 task-control，且当时这三个环境变量为空（`compose.yaml:203-205` 的默认值是 `${...:-}`）。空值被 `IngestionSourceRouteValidator` 判定为"未配置"而只打 WARN（`ci.yml:00:15:29` 日志可见该 WARN），服务正常启动。
3. `--force-recreate` 重建时，三个变量已非空但 `pipelineId` 来自 `jq -er '.pipelineId'`。**若该值不是规范 UUID 格式**（例如大小写、格式或返回结构变化），`IngestionSourceRouteValidator:106` 抛 `INGESTION_SOURCE_ROUTE_INVALID`，**task-control 启动失败**。
4. 后续 `Verify health, Nacos registration, and graceful deregistration`（`ci.yml:304`）等待 90×2s 后报 `Readiness failed: task-control`。

**原判断（F0）**：这不是"偶发不稳定"，而是**两次连续运行（`2aa516e` 与 `67ba644`）在同一位置以同一错误码失败**。`IngestionSourceRouteValidator` 的"启动期失败关闭"设计本身是正确的（配置非法就该拒绝启动），问题在于**CI 提供的 `pipelineId` 不满足校验规则，而校验规则与 Pipeline 服务实际返回的 ID 格式之间存在不一致**。

**原判断附带的两点结论（逐点标注现状）**：
- **失败关闭语义真实生效**：该结论**仍然成立**，但触发它的不是「非法 pipelineId」，而是「全空占位路由」。原归因已被否定。
- **CI 脚本与校验规则已漂移，且无测试覆盖「CI 注入值 → validator 接受」**：该结论**仍然成立**，并在 F1-01 中作为结构性问题修复（见下）。

**原结论（仍成立）**：本分支当前没有绿色基线，且失败可稳定复现。任何"链路已通过"的表述都必须限定为"某个历史提交（`50487412362` 及更早）在容器模式下通过"。

#### F1-01 实证结论（2026-12-20，取代上述推断）

**否定原推断的三条证据**：

| # | 证据 | 来源 |
|---|---|---|
| 1 | CI 的 `pipelineId` 来自 Pipeline 服务的 `UUID.randomUUID().toString()`，即规范小写 UUID，不存在格式异常 | `services/pipeline/src/main/java/.../definition/PipelineDefinitionRepository.java`（`createDefinition`） |
| 2 | 用真实进程环境变量注入规范 UUID 后，Spring 绑定结果逐字相等，且 `IngestionSourceRouteValidator` **校验通过** | F1-01 探针实验：`routesMapBound=true value={cie2e=Route[pipelineId=3f2b1c9e-…, pipelineVersion=v1, taskType=PIPELINE_EXECUTION]}` → `validator PASSED` |
| 3 | 失败步骤 `Verify health, Nacos registration, and graceful deregistration`（`ci.yml:304`）**位于** route 变量导出步骤（`ci.yml:415`）**之前**，失败发生时这些变量根本尚未导出 | `.github/workflows/ci.yml` 步骤顺序 |

**实际根因（四环因果链，每环均有代码或时序证据）**：

1. `deploy/compose/compose.yaml:202-204` 用 `${VAR:-}` 声明可选 CI 路由。**即使宿主机完全不提供这三个变量，容器内仍会存在空字符串环境变量。**
2. `SystemEnvironmentPropertySource` 做 `_` → `.` 名称适配，于是三个空字符串被绑定成一条**真实存在**的 `cie2e` 路由，三个字段全为空（实测 `routesMapBound=true`，不是 unbound）。
3. `IngestionSourceRouteValidator` 只判断 `configured.isEmpty()`；这条空路由非空，于是进入格式校验，`isUuid("")` 返回 false → 抛 `INGESTION_SOURCE_ROUTE_INVALID`。
4. 时序证据决定性地排除了原推断：失败发生在 route 变量导出之前，只可能是 Compose 的空默认值。

**为何 `2aa516e` 才开始红**：`IngestionSourceRouteValidator` 在 `2aa516e` 才被引入（`1208ba2` 中不存在），而空默认值环境变量早在 `f27006e` 就已存在。校验器落地前空字符串无害，落地后立即变成致命错误——这解释了两次连续失败为何同点同码。

**修复结果（F1-01 已实施，未提交、未推送）**：

| 项 | 内容 |
|---|---|
| 新增共享契约 | `IngestionSourceRouteContract`（包级私有）：`SOURCE_ID` / `PIPELINE_VERSION` / `TASK_TYPE` 三个 Pattern + `isPipelineId` 等方法 |
| 消除重复定义 | 启动期校验 `IngestionSourceRouteValidator` 与运行期校验 `IngestionRecordAcceptedService.requireRoute` 共用同一契约 |
| 占位路由处理 | **仅当三个字段全为空**时视为「未配置」并剔除；**半配置与非法配置仍然失败关闭**（未放宽校验、未取消失败关闭） |
| 定向测试 | **35 项通过**（`IngestionSourceRouteContractTest` 10 + `IngestionSourceRouteCiContractTest` 6 + 既有 19） |
| 模块编译 | **通过**（`./mvnw -o -pl services/task-control -am -DskipTests compile`） |
| **尚未验证** | **真实容器启动未验证**（本轮禁止 Docker）；**CI 绿灯未验证**（未推送）。修复有效性目前由等价 Environment 的契约测试支撑，最终确认仍需一次真实 CI 运行 |

### 11.5 该失败对 Developer Edition 的含义

| 含义 | 说明 |
|---|---|
| **不能作为"链路已验证"的证据** | 当前 HEAD 的容器模式链路是**断的**（task-control 无法启动） |
| **但也不能据此否定链路质量** | 失败发生在**配置注入层**，不在业务逻辑层；历史 Run 50487412362 曾跑通全链路 |
| **暴露出 CI 与代码的契约漂移** | CI 用 shell 拼装配置字符串，validator 用 Java 正则校验，两者无共享契约、无测试保障。F1-01 已建立共享契约 `IngestionSourceRouteContract` 并补齐契约测试（见 §11.3） |
| **宿主机模式会继承同一风险** | 宿主机启动同样要注入 `TASKCONTROL_INGESTION_ROUTES_*`。F1-01 修复的是「全空占位路由」这一具体形态，宿主机路径**尚未实测**。**F3 必须把这条路径纳入验收** |

### 11.4 Doris 链路的特殊性

| 事实 | 证据 |
|---|---|
| 21 个测试类硬编码 `jdbc:mysql://192.168.0.198:9030/data_platform_poc` | `git grep -l "192.168.0.198" -- 'services/*/src/test/*'` → 21 |
| 全部由 `DORIS_IT_ENABLED` 门控，未设置即整类跳过 | 21 个类均含 `Assumptions`/`assumeTrue` |
| 目标库不符即**主动中止且不连接** | `business-extension-guide.md:539` |
| CI **从不**引用 `compose.doris-poc.yaml` | `COMPOSE_FILE` 只有 infrastructure + compose |
| 已验证的 Doris 版本 ≠ 仓库镜像版本 | `03-physical-version-isolation-poc-spec.md:417`（`doris-4.0.7-rc02`）vs `compose.doris-poc.yaml:8`（`4.1.5`） |

---

## 12. 测试和 CI 成熟度

### 12.1 测试规模（实测）

| 模块 | 测试类 | 测试方法（surefire） | errors | skipped |
|---|---|---|---|---|
| platform-contracts | 18 | 128 | 0 | 0 |
| services/platform-management | 41 | 235 | 88 | 10 |
| services/worker-runtime | 46 | 275 | 5 | 25 |
| services/data-service | 41 | 222 | 11 | 10 |
| services/task-control | 19 | 76 | 1 | 0 |
| services/gateway | 3 | 26 | 0 | 0 |
| services/identity | 3 | 23 | 0 | 0 |
| services/ingestion | 6 | 12 | 0 | 0 |
| services/pipeline | 2 | 5 | 0 | 0 |
| services/scheduler | 1 | 1 | 0 | 0 |
| **合计** | **180** | **1003** | **105** | **45** |

- `*IntegrationTest` 命名类：**66 个**
- `*IT` 命名类：**0 个**
- `integration-tests` 模块 Java 文件：**0 个**

### 12.2 测试分层（实测）

| 层级 | 存在 | 机制 |
|---|---|---|
| 单元测试 | ✅ | 纯 JUnit 5 + AssertJ，无 Spring 上下文 |
| 模块集成测试 | ✅ | `@SpringBootTest` + `@ActiveProfiles("test")` + 真实 MySQL/Kafka |
| 服务集成测试 | ✅ | 同模块内跨 Bean 集成 |
| 真实基础设施测试 | ✅（MySQL/Kafka） | 通过 `application-test.yml` 连 `*_test_db` |
| 真实 Doris E2E | ❌ | 门控 + 硬编码 IP，CI 零覆盖 |
| 跨平台测试 | ❌ | CI 只有 `ubuntu-latest` |
| **Failsafe 分离** | ❌ | **无 `maven-failsafe-plugin`；66 个 `*IntegrationTest` 全部由 surefire 在 `test` 阶段执行** |

### 12.3 关于 105 个 errors 的重要澄清

现有 surefire 报告（mtime `2026-12-20 10:21`）中的 105 个 errors **不是代码缺陷**，根因是**本地 `./mvnw verify` 未提供正确数据库凭据**：

```
Caused by: ... Unable to obtain connection from database:
  Access denied for user 'platform_management_test_app'@'172.18.0.1' (using password: YES)
```

`172.18.0.1` 是 Docker bridge 网关地址 —— 说明 MySQL 容器可达，但密码不匹配。同类错误出现在 `platform_management_test_app`、`task_control_app`、`worker_runtime_app`。

**这恰恰证明了 P1-05**：`./mvnw verify` 无法在干净环境一次跑通，且**仓库不保留 CI 的 surefire 报告作为可比对基线**。

### 12.4 CI 工作流评估

| 检查项 | 结论 | 证据 |
|---|---|---|
| 工作流数量 | **1** | `.github/workflows/ci.yml` |
| 作业数 | **1**（`verify`） | — |
| Runner | **仅 `ubuntu-latest`** | `ci.yml:19` |
| 触发分支 | 硬编码 4 个分支名 | `ci.yml:6-9`（含 `feat/08-04c-http-client-adr` 等历史分支） |
| Maven 构建 | ✅ `./mvnw -B -ntp clean verify` | `ci.yml:222` |
| Compose 校验 | ✅ `docker compose config --quiet` | `ci.yml:113` |
| 真实基础设施 E2E | ✅ 8 个验证步骤，覆盖极广 | 见 §11.1 |
| **静态检查** | ❌ **零** | 无 checkstyle / spotbugs / pmd |
| **依赖安全扫描** | ❌ **零** | 无 OWASP dependency-check / Dependabot 配置 |
| **覆盖率** | ❌ **零** | 无 jacoco |
| **测试报告归档** | ❌ **零** | 无 `actions/upload-artifact` |
| **跨平台矩阵** | ❌ **零** | — |
| **Doris 作业** | ❌ **零** | — |
| 依赖缓存 | ✅ `cache: maven` | `ci.yml:52` |
| 失败日志收集 | ✅ `if: failure()` 收集 Compose 日志 | `ci.yml:921` |
| 清理 | ✅ `docker compose down` + `rm -rf secrets` | `ci.yml:924-928` |

### 12.5 测试数据隔离（做得好）

| 隔离维度 | 机制 |
|---|---|
| 数据库 | 6 个独立 `*_test_db` |
| Kafka Topic | `.it.v1` 后缀（`dp.task.execution-requested.it.v1`、`dp.task.execution-succeeded.it.v1`、`dp.task.execution-failed.it.v1`） |
| Kafka 消费组 | `-it` 后缀（`worker-runtime.task-execution-requested-it`、`task-control.task-execution-results-it`） |
| 输出目录 | `java.io.tmpdir/data-platform-*-test` |
| Nacos | `discovery.enabled=false` |
| Outbox | `enabled=false` |
| Doris | `platform.doris.enabled=false` |

**这是本工程测试设计的亮点，应保留。**

---

## 13. 业务扩展能力

> 本节回答任务问题 9。

### 13.1 扩展点清单（实测）

| 扩展点 | 接口/机制 | 注册方式 | 需改平台代码？ |
|---|---|---|---|
| **Dataset** | `BusinessDatasetDefinition`（3 个方法） | `META-INF/services/com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition` + `ServiceLoader` | **否** ✅ |
| **Reader** | `RoutedPhysicalReader`（`storageEngine()` / `storageProfileId()` / `read()`） | Spring `@Component` + `@ConditionalOnProperty` | **否**，但需同步改 `storage-profiles` 配置 |
| **Writer** | `ClaimOutputTypeWriter`（`schema()` + 写入） | Spring `@Bean` 于 `DorisWorkerOutputConfiguration` | **是**（加一个 `@Bean`） |
| **Executor** | `WorkerExecutor`（`taskType()` + `execute()`） | Spring `@Component` + `@ConditionalOnProperty` | **否** ✅ |
| **Pipeline** | `PipelineDefinitionService` + 不可变版本 | REST API（`POST /internal/pipelines`） | **否** ✅ |
| **Ingestion 来源** | `task-control.ingestion.routes` 配置 | YAML / 环境变量 + **重建服务** | **否**，但需重启 |
| **Ingestion 事件类型** | `BusinessEventType` 枚举（3 个值） | **改枚举** + 改 Gateway 路由 | **是（两个平台文件）** |
| **Query Definition** | `QueryDefinition`（随 `BusinessDatasetDefinition` 声明） | 同 Dataset | **否** ✅ |
| **数据模型** | `ClaimOutputSchema` + 物理表 DDL | 手写 DDL + `ClaimOutputSchema` | **否**，但需手工建表 |
| **物理核验** | `PhysicalOutputVerifier` | — | **是（硬编码表白名单）** |

### 13.2 扩展完整性评分

`docs/development/business-extension-guide.md:48-66` 给出 13 步清单，其中 **2 步必须改平台代码**：

| 步 | 动作 | 是否改平台代码 | 实际评估 |
|---|---|---|---|
| 8 | 注册 Writer Bean | **是**（`DorisWorkerOutputConfiguration`） | 只加 `@Bean`，不涉及分派逻辑。**可通过 Spring 组件扫描消除** |
| 11 | PM 物理核验 | **是**（`DorisPhysicalOutputVerifier` 加分支 + `DorisPhysicalLocators` 加白名单） | **真实技术债**。`DorisPhysicalLocators.ALLOWED_TABLES = Set.of("poc_events", "ods_order_poc", "ods_payment_poc")` 是硬编码白名单，新增表必须改这一行 |

### 13.3 重复注册诊断（做得好）

| 注册表 | 重复时行为 | 诊断质量 |
|---|---|---|
| `DatasetCatalog` | `DUPLICATE_DATASET_DEFINITION:<id> declared by <A> and <B>` | ✅ 列出双方类名 |
| `PhysicalReaderRegistry` | `More than one PhysicalReader is registered for <Route>` / `No PhysicalReader is registered for configured Storage Profile <Route>` | ✅ 双向校验 |
| `WorkerExecutorRegistry` | `DUPLICATE_WORKER_EXECUTOR_TASK_TYPE:<type> [declared by <A> and <B>]; platform built-in executors share this taskType and are mutually exclusive via worker-runtime.executor.mock.enabled — set it explicitly...` | ✅ **最佳**：不仅报冲突，还给出修复开关 |
| `WorkerOutputTypeRegistry` | `DUPLICATE_WORKER_OUTPUT_TYPE` / `DUPLICATE_WORKER_OUTPUT_STORAGE_PROFILE` | ✅ |

### 13.4 版本兼容

| 机制 | 状态 |
|---|---|
| Contract Digest 不可原地升级 | ✅ `DatasetReadContractDigestCalculator` 计算后与声明比对，不符即启动失败 |
| Query 绑定 Contract 身份 | ✅ `QueryDefinitionContractValidator` |
| Schema 版本化 | ✅ `schemaVersion` + `WorkerOutputContentContract` v1/v2 双轨 |
| 事件 Schema 兼容 | ✅ `EventPayloadSchemaRegistry` + `platform-contracts/src/main/resources/schemas/` |
| 向后兼容旧输出 | ✅ `decodeLegacyRows`（v1）与 `decodeWorkerOutputV2`（v2）分派 |
| **破坏性变更检测** | ⚠️ 只有 Digest 比对，**无 CI 侧的"已发布契约不可变"回归检查** |

### 13.5 结论

**"通过清晰接口和注册机制扩展业务，而不需要随意修改多个核心模块" —— 基本达成，但未完全达成。**
新增一个 Dataset 需要：1 个 `BusinessDatasetDefinition` 实现 + 1 行 `META-INF/services` + 1 个 Executor + 1 个 Writer + 1 个 Reader + **2 处平台代码修改** + 1 个 Doris DDL + 1 处 Storage Profile 配置 + 1 处 Ingestion 路由配置。

---

## 14. 可观测性与故障恢复

### 14.1 逐项评估

| 检查项 | 状态 | 证据 / 缺口 |
|---|---|---|
| **日志格式** | ⚠️ **默认 Spring Boot 单行格式，无定制** | 全仓 0 个 `logback-spring.xml`、0 个 `logging.pattern.*` 配置 |
| **Trace ID / Correlation ID** | ❌ **写了但没显示** | `CorrelationIdFilter` 执行 `MDC.put("correlationId", ...)`，但**没有任何 log pattern 引用 `%X{correlationId}`**。Spring Boot 默认 pattern 不含 MDC → **日志里看不到 correlationId**（P2-01） |
| **健康检查** | ⚠️ 仅 `/actuator/health` | `probes.enabled: true`，但 `liveness`/`readiness` 只含 JDBC；无自定义 `HealthIndicator`；**Kafka/Nacos/Doris 连通性不反映**（P2-10） |
| **任务状态** | ✅ 完整 | `task_instance.status`、`task_accepted_execution_result`、`worker_execution_work_item.work_status` |
| **Kafka 消费状态** | ⚠️ 部分 | 有 `task_execution_consumer_retry`（`attempt_count`/`next_attempt_at`/`processing_status`）；**无 lag 指标、无消费组监控** |
| **Worker 心跳** | ✅ 完整 | `worker_execution_work_item.lease_until` + `renew()` + `Heartbeat` 线程 |
| **数据写入结果** | ✅ 完整 | 物理写入后读回确认（恰好一条 + 内容一致才写 Manifest） |
| **发布状态** | ✅ 完整 | Publication 状态机 + `dataset_published_pointer.pointer_revision` |
| **错误码** | ✅ 良好 | 大写蛇形 + 业务前缀（`DORIS_ODS_ORDER_SCHEMA_MISMATCH`、`RUNNER_LEASE_DURATION_INVALID`、`INGESTION_SOURCE_ROUTE_KEY_MISBOUND`） |
| **超时** | ✅ 优秀 | `QueryExecutionDeadline` + JDBC `setQueryTimeout` + Hikari `connection-timeout` 预算预留 |
| **重试** | ✅ 完整 | Consumer retry（持久化 + 进程重启恢复）、Outbox `poll-delay`/`lease-duration`/`send-timeout` |
| **故障隔离** | ✅ 良好 | Gateway 认证 401/503 分离；Identity 不可用不放行；PhysicalReader 路由失败关闭 |
| **本地诊断** | ⚠️ 仅文档 | `idea-local-startup-guide.md:743` 有一张 16 行故障排查表（质量高）；**无诊断脚本、无 `/actuator` 扩展端点** |
| **本地数据恢复** | ❌ **无** | 无备份脚本、无恢复流程、无卷快照方案 |

### 14.2 metrics / tracing

| 能力 | 状态 |
|---|---|
| Micrometer registry | ❌ 无（只有 `spring-boot-starter-actuator`，默认 `SimpleMeterRegistry`，不导出） |
| Prometheus endpoint | ❌ 未暴露（`exposure.include: health,info`） |
| OpenTelemetry / Sleuth | ❌ 无 |
| 结构化日志（JSON） | ❌ 无 |
| 审计日志 | ❌ 无（Publication 有 `actorId`/`correlationId` 字段，但未形成独立审计流） |

**`platform-observability-starter` 名为 "starter"，实际只有 2 个类。这是名不副实的模块。**

---

## 15. 文档与新开发者体验

> 本节回答任务问题 E。

### 15.1 文档清单（实测）

| 目录 | 文件数 | 权威性 | 评价 |
|---|---|---|---|
| 根 | `README.md`（46 行）、`AGENTS.md` | 权威 | ⚠️ 仍写"首期容器化部署"（P1-09） |
| `docs/` | `README.md`（121 行，文档治理） | 权威索引 | ✅ 治理规则清晰 |
| `docs/architecture/` | 11 个 | 权威（多为 Proposed） | ✅ 内容扎实；⚠️ 08–11 未进索引（P2-12） |
| `docs/decisions/` | 9 个 ADR | 1 Accepted / 7 Proposed / 1 Accepted | ✅ 状态标注清楚 |
| `docs/development/` | 4 个（2229 行） | 权威 + 派生 | ✅ 质量高；⚠️ IDEA 指南已过期 |
| `docs/integration/` | 3 个 + 12 个样本 | 权威 | ✅ |
| `docs/investigation/` | 40+ 个 | 记录（非权威） | ✅ 隔离得当 |

### 15.2 缺失的文档（任务 12 要求逐项核对）

| 要求 | 存在 | 说明 |
|---|---|---|
| README | ✅ | 但过短（46 行），未覆盖启动流程 |
| 架构说明 | ✅ | 11 篇 |
| **环境安装** | ❌ | 无 JDK/Maven/Docker 安装说明（IDEA 指南假设已装好） |
| 基础设施启动 | ⚠️ | `idea-local-startup-guide.md:117-129` 有命令，但**当前因缺 `PIPELINE_DB_PASSWORD` 不可执行** |
| 数据库初始化 | ⚠️ | 散落在 Compose 注释与 CI 脚本中；**无独立文档** |
| 密钥配置 | ⚠️ | `.run/README.md` 有，但只覆盖 IDEA 场景；**无统一文档** |
| 九服务启动 | ⚠️ | IDEA 指南覆盖，但自述"未实际启动"；**无 CLI 流程** |
| IDEA 调试 | ✅ | 1093 行，极其详尽；⚠️ 已过期（P2-08） |
| **命令行开发** | ❌ | **无任何 CLI 启动/停止/状态文档或脚本** |
| 测试指南 | ⚠️ | `business-extension-guide.md:497-540` 有 4 小节，但 `./mvnw verify` 实际跑不通 |
| **E2E 指南** | ❌ | 无独立文档；只有 CI 的 shell 脚本可作参考 |
| 故障排查 | ⚠️ | 只有 IDEA 场景的 16 行表格 |
| 业务扩展规范 | ✅ | `business-extension-guide.md`（603 行）质量很高，且诚实标注 2 处技术债 |
| **新开发者快速上手** | ❌ | **完全缺失**（无 quickstart / onboarding） |
| **Windows / Ubuntu 安装** | ❌ | **零** |

### 15.3 文档准确性问题（实测）

| 文档声明 | 实际 | 严重度 |
|---|---|---|
| `idea-local-startup-guide.md:319` `ALTERNATIVE_JRE_PATH = 21` | 实际 `.run/*.xml` 全部为 `temurin-21` | P2 |
| `idea-local-startup-guide.md:497` "本机 IDEA 只注册了 17 和 temurin-25，没有名为 21 的 SDK" | `.idea/misc.xml` 现在为 `project-jdk-name="temurin-21"` + `languageLevel="JDK_21"` | P2 |
| `idea-local-startup-guide.md:60-64` 引用 `.idea/misc.xml` 为 `languageLevel="JDK_25"` / `temurin-25` | 同上，已过期 | P2 |
| `idea-local-startup-guide.md:870` "九服务未实际启动" | 仍为真，但与"配置已生成"的叙述并列易被误读 | ⚠️ |
| `README.md:39` "开发应用编排：`deploy/compose/compose.yaml`" | 该文件同时含 Nacos 与九服务，表述掩盖了混合编排问题 | P3 |
| `docs/README.md:44-49` 声明 `governance/`、`records/` 目录 | 两目录**不存在** | P3 |

### 15.4 新开发者视角逐项走查（任务问题 E）

> 假设：完全干净的机器，无任何个人配置，第一次 clone。

| # | 步骤 | 结论 | 具体阻塞 |
|---|---|---|---|
| E1 | 准备 JDK 21 和 Maven Wrapper | **部分可行** | ✅ `./mvnw` 自带（only-script，无需预装 Maven）；✅ macOS 实测 `3.9.9 / 21.0.13.1`；❌ **无 JDK 安装文档**；❌ Windows 需自行解决 `mvnw.cmd` + JDK 安装 |
| E2 | 启动基础设施 | **不可行** | ❌ `docker compose config` 直接失败：`required variable PIPELINE_DB_PASSWORD is missing a value`；❌ `.env.example` 不含该键；❌ `create-local-secrets.sh` 不生成 `pipeline_db_password` |
| E3 | 初始化数据库 | **部分可行** | ✅ 全新卷由 `01-create-databases.sh` 自动建 12 库 + 10 账号；❌ 已有卷需手工执行 4 个 upgrade 脚本，**无文档说明何时该跑哪个** |
| E4 | 配置密钥 | **不可行（无单一命令）** | ❌ 需手工 `export` 7 个变量；❌ `pipeline` 用 `SPRING_DATASOURCE_PASSWORD` 而非 `PIPELINE_DB_PASSWORD`（反直觉，仅 IDEA 指南第 6.4.1 节说明）；❌ 3 个必需 secret 文件无生成脚本 |
| E5 | 编译工程 | **待验证** | 审计受只读约束，**未执行编译**。`target/` 产物 mtime 为 `2026-12-20 10:20`，说明近期构建过；11 个 jar 存在。**结论：静态看可行，实际未验证** |
| E6 | 启动九个服务 | **不可行（当前）** | ❌ 8081–8089 全部被容器占用；❌ 无 CLI 脚本；⚠️ IDEA 需 7 密钥 + 2 地址覆盖 + 3 目录覆盖；⚠️ `.run.xml` 引用 `temurin-21`，需该名字的 SDK 已注册 |
| E7 | 跑通真实数据链路 | **不可行（宿主机模式）** | ❌ 宿主机模式零验证；⚠️ 容器模式需先解决 E2；❌ 当前 CI 为红 |
| E8 | 独立 Debug | **可行（IDEA）** | ✅ 9 个 Run Configuration + Compound；⚠️ 需先注册 `temurin-21` SDK；⚠️ 需先释放端口 |
| E9 | 新增一个 Dataset | **可行但需改 2 处平台代码** | ✅ `BusinessDatasetDefinition` + `META-INF/services`；❌ `DorisWorkerOutputConfiguration` 加 Bean；❌ `DorisPhysicalOutputVerifier` + `DorisPhysicalLocators` 加分支；❌ 需手写 Doris DDL；❌ 需改 `storage-profiles` 配置 |
| E10 | 完成写入、校验、发布、查询 | **仅容器模式 + 仅人工** | ✅ 代码完整；✅ CI 曾跑通（容器）；❌ 宿主机模式未验证；❌ 无可复现脚本（支付观察）；⚠️ ODS Order 有脚本但硬编码 v1 |

**综合结论：新开发者当前无法独立完成从 clone 到跑通真实链路的完整流程。** 阻塞点集中在 E2（Compose 变量）、E4（密钥无统一入口）、E6（端口 + 无 CLI）、E7（宿主机模式零验证）。

---

## 16. P0 / P1 / P2 / P3 问题清单

> 统计：**P0 = 2，P1 = 12，P2 = 14，P3 = 6，合计 34 项。**

### P0（阻断 Developer Edition 建设或严重安全风险）

#### P0-01 九个应用服务全部容器化，Compose 混合基础设施与应用

| 项 | 内容 |
|---|---|
| **优先级** | P0 |
| **问题描述** | Developer Edition 的**不可协商约束**是"九个应用服务必须在宿主机以 JVM 运行，Compose 只管理基础设施"。当前实测：九个服务 100% 以容器运行，且 `compose.yaml` 同时定义 `nacos`（基础设施）与九个应用服务。 |
| **当前实现** | `docker ps` 显示 `data-platform-{gateway,identity,platform-management,ingestion,pipeline,scheduler,task-control,worker-runtime,data-service}-1` 全部 `Up 8 hours`；`deploy/compose/compose.yaml` 的 `services:` 段包含 `nacos` + 九个应用；当前 project 使用 5 个 Compose 文件叠加。 |
| **证据路径** | `deploy/compose/compose.yaml:28-278`；`deploy/compose/compose.infrastructure.yaml:1-133`；`deploy/docker/Dockerfile.service`；`docker ps` 只读输出；容器 label `com.docker.compose.project.config_files` |
| **影响范围** | 全部九个服务；全部 Compose 文件；CI 全链路；`AGENTS.md:11`、`README.md:23`、`docs/architecture/03-deployment-architecture.md:16,274` 的部署表述 |
| **为什么成立** | 目标明确写"不使用 Docker 部署九个应用服务 / 不使用 Docker Compose 编排九个应用服务 / 不要求开发人员构建或拉取应用服务镜像 / 最终 Compose 只管理基础设施"，并把此项声明为"不可协商的架构约束，而不是可选优化方案"。当前实现与该约束**逐条相反**。 |
| **建议处理方式** | 见 §5.5 清单：①`nacos` 移入 `compose.infrastructure.yaml`；②`compose.yaml` 中九个应用整段删除；③删除 3 个应用专属 override；④`Dockerfile.service` 移出默认路径；⑤新增宿主机 start/stop/status 脚本；⑥改写 AGENTS.md / README / 部署架构文档。 |
| **依赖条件** | 必须先完成 P0-02（密钥与变量可用），否则删掉容器后无替代启动路径。必须先建立宿主机 E2E，否则 CI 全链路失效。 |
| **验收标准** | ①`docker compose config` 只输出 mysql/kafka/kafka-topic-init/nacos/(doris)；②`docker ps` 中不再出现任何 `data-platform-*` 应用容器；③仓库中不存在任何应用镜像构建入口；④九个服务可由单一脚本在宿主机启动并全部 `readiness=UP`；⑤`grep -r "docker" scripts/dev/` 不出现应用服务。 |

#### P0-02 干净环境无法启动基础设施（Compose 变量缺失 + 密钥生成脚本不完整）

| 项 | 内容 |
|---|---|
| **优先级** | P0 |
| **问题描述** | 从干净 checkout 出发，按文档执行基础设施启动会**立即失败**。且即使补上变量，仍有 3 个必需 secret 文件没有任何生成机制。 |
| **当前实现** | ①`deploy/compose/.env` **不含** `PIPELINE_DB_PASSWORD`，而 `compose.infrastructure.yaml:16` 使用 `${PIPELINE_DB_PASSWORD:?PIPELINE_DB_PASSWORD is required}` → `docker compose config` 报 `error while interpolating services.mysql.environment.PIPELINE_DB_PASSWORD: required variable PIPELINE_DB_PASSWORD is missing a value`（**本次审计实测**）。②`create-local-secrets.sh` 生成 8 个文件，**不生成** `pipeline_db_password`、`identity_gateway_token`、`identity_api_keys.yaml`，而 `compose.yaml:289-311` 把这三个都声明为必需 secret。③`.env.example` 只有 4 个键，缺全部 DB 密码与 `MYSQL_ROOT_PASSWORD`。 |
| **证据路径** | `deploy/compose/compose.infrastructure.yaml:9-17`；`deploy/compose/compose.yaml:289-311`；`deploy/compose/create-local-secrets.sh:16-28`；`deploy/compose/.env`（键名核对）；`deploy/compose/.env.example`；实测命令 `docker compose --env-file .env config --quiet` |
| **影响范围** | 任何新开发者的第一步；CI 之所以能跑是因为 `ci.yml:26-31` 显式注入了全部 7 个密码（本地无此机制） |
| **为什么成立** | 任务要求"开发人员在干净环境下应能完成工程初始化"和"不得依赖某个开发人员的特殊本地配置"。当前本机容器能起来，只能说明**启动时 shell 里存在这些变量**（`.env` 现在缺 `PIPELINE_DB_PASSWORD` 但容器已在跑，即变量来自当时的 shell 环境）——这正是"依赖特殊本地配置"的直接证据。 |
| **建议处理方式** | ①`create-local-secrets.sh` 补齐 3 个缺失文件（`pipeline_db_password`、`identity_gateway_token`、`identity_api_keys.yaml` 模板）；②`.env.example` 补齐全部必需键（含 `MYSQL_ROOT_PASSWORD`、6 个 DB 密码、`PIPELINE_DB_PASSWORD`）；③提供单一入口 `scripts/dev/bootstrap-secrets.sh`；④文档给出"从零到 infra 就绪"的 5 条命令。 |
| **依赖条件** | 无（可最先做） |
| **验收标准** | ①在全新 clone（无 `.env`、无 `secrets/`）执行 bootstrap 脚本后，`docker compose config --quiet` 退出码 0；②`docker compose up -d` 后 mysql/kafka/nacos 全部 healthy；③`git status` 仍为空（所有生成物均被忽略）；④脚本幂等，重复执行不破坏已有密钥。 |

### P1（正式开发版冻结前必须解决）

#### P1-01 `application.yml` 中两处容器 DNS 默认值

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | 两个服务的 `application.yml` 把 Docker 服务名写为默认值，宿主机启动时必须覆盖，否则连接失败。 |
| **当前实现** | `gateway.auth.identity-verify-url` 默认 `http://identity:8082/internal/auth/verify`；`task-control.pipeline.base-url` 默认 `http://pipeline:8085`。 |
| **证据路径** | `services/gateway/src/main/resources/application.yml:96`；`services/task-control/src/main/resources/application.yml:55` |
| **影响范围** | gateway、task-control；宿主机模式；`docs/architecture/03-deployment-architecture.md:165` 明确写"不在代码中写死容器 IP" |
| **为什么成立** | 目标要求"应用服务通过宿主机可访问地址连接基础设施 / 不依赖 Docker 内部 DNS"。这两处默认值使"默认配置"在宿主机上必然不可用，属代码级容器耦合。 |
| **建议处理方式** | 默认值改为 `127.0.0.1`；容器模式通过环境变量显式覆盖（容器将成为少数场景）。 |
| **依赖条件** | 与 P0-01 同批 |
| **验收标准** | `grep -rn "http://identity\|http://pipeline\|nacos:8848\|mysql:3306\|kafka:9092" services/*/src/main/resources/*.yml` 零命中。 |

#### P1-02 `/var/lib/data-platform/worker-output` 三处默认路径不可跨平台

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | 三个服务默认写 `/var/lib/data-platform/...`。macOS 上 `/var/lib` 属 `root:wheel` 普通用户不可写；Windows 上该路径不存在。 |
| **当前实现** | `worker-runtime.output.root` 默认 `/var/lib/data-platform/worker-output`（`LocalWorkerOutputWriter` 构造期 `Files.createDirectories`，**无条件 `@Component`**）；`data-service` 的 `local-file-root` 在 `application-local.yml` 为字面量 `/var/lib/data-platform/worker-output`；`platform-management` 的 `platform.publication.manifest-registration.local.root` 默认同路径。 |
| **证据路径** | `services/worker-runtime/src/main/resources/application.yml`（`worker-runtime.output.root`）；`services/data-service/src/main/resources/application-local.yml`；`services/platform-management/src/main/resources/application.yml`（`PLATFORM_MANIFEST_ROOT`）；`LocalWorkerOutputWriter` 构造函数 |
| **影响范围** | worker-runtime（启动即失败）、data-service（local profile）、platform-management（开启 manifest-registration 时） |
| **为什么成立** | 任务要求"路径和文件权限是否兼容"且"干净环境下应能完成启动"。三个服务在本机全部不可用默认值，必须靠 `.run.xml` 覆盖——即"依赖特殊本地配置"。 |
| **建议处理方式** | 默认值改为 `${java.io.tmpdir}/data-platform/...` 或 `${user.home}/.data-platform/...`；`LocalWorkerOutputWriter` 增加 `@ConditionalOnProperty` 或延迟初始化，使目录不可写时**启动不失败**而在首次使用时失败并给出明确错误码。 |
| **依赖条件** | 无 |
| **验收标准** | 三服务在 macOS/Windows/Ubuntu 上以默认配置启动成功；`grep -rn "/var/lib/data-platform" services/` 零命中。 |

#### P1-03 `application-local.yml` 硬编码特定开发者的局域网 IP

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | PM 与 worker-runtime 的 `local` profile 把 Doris URL 默认值写为 `jdbc:mysql://192.168.0.198:9030/data_platform_poc`——这是某个开发者的 Alienware 机器地址。 |
| **当前实现** | `platform.doris.datasource.url: ${DORIS_JDBC_URL:jdbc:mysql://192.168.0.198:9030/data_platform_poc}`，`username: ${DORIS_USERNAME:root}`，`password: ${DORIS_PASSWORD:}`。 |
| **证据路径** | `services/platform-management/src/main/resources/application-local.yml:7`；`services/worker-runtime/src/main/resources/application-local.yml:7`；`deploy/compose/compose.doris-poc.override.yaml:8,18,36`；`deploy/environments/.env.local.example:7` |
| **影响范围** | 任何非该开发者的机器；`DORIS_ENABLED=true` 时会尝试连接陌生主机 |
| **为什么成立** | 任务要求"不同开发人员可以拥有独立本地配置"和"不得默认连接生产环境"。默认连到同事的局域网机器既不独立，也是安全隐患（未授权访问他人主机）。`docs/development/idea-local-startup-guide.md:151` 也记录该地址"不可达"。 |
| **建议处理方式** | 默认值改为空（与 `dev`/`prod` 一致，缺失即启动失败）；把 `192.168.0.198` 从所有 tracked 文件移除，只在被忽略的 `deploy/environments/.env.local` 中出现。 |
| **依赖条件** | 无 |
| **验收标准** | `git grep -n "192\.168\." -- 'services/*/src/main/*' 'deploy/compose/*.yaml' 'deploy/environments/*.example'` 零命中。 |

#### P1-04 零 Windows 支持路径

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | 目标是"正式支持 Windows / macOS / Ubuntu"，当前 Windows 能力为零。 |
| **当前实现** | ①`git grep -in "windows\|powershell\|\.ps1"` 在 `docs/`、`README.md`、`AGENTS.md` 中**零命中**；②8 个 Shell 脚本全为 bash，无 `.ps1`；③`deploy/compose/compose.doris-poc.yaml:9` 锁 `platform: linux/arm64`；④`create-local-secrets.sh` 依赖 `openssl`；⑤`initialize-local-nacos-auth.sh` 依赖 `jq`；⑥CI 用 `sha256sum`（macOS 无此命令）；⑦`.run/*.xml` 引用 `temurin-21`，无 Windows JDK 安装说明。 |
| **证据路径** | 见上；`mvnw.cmd`（存在，CRLF，未验证）；`.github/workflows/ci.yml:19`（`runs-on: ubuntu-latest`，无 matrix） |
| **影响范围** | 全部；任务明确要求"没有实际 Windows 机器验证时，不得声称 Windows 已经验证通过" |
| **为什么成立** | 目标把 Windows 列为"正式支持"平台。当前连安装文档都没有，属能力缺口而非验证缺口。 |
| **建议处理方式** | ①新增 `docs/development/platform-setup.md`，覆盖三平台 JDK 21 + Docker + Git Bash/WSL 说明；②提供 `scripts/dev/*.ps1` 等价脚本，或明确"Windows 使用 Git Bash"并验证；③`compose.doris-poc.yaml` 移除 `platform` 硬编码或改为 `${DORIS_PLATFORM:-linux/arm64}`；④CI 增加 `windows-latest` 与 `macos-latest` 的编译+单测作业（不必跑 E2E）。 |
| **依赖条件** | 需真实 Windows 机器或 CI runner 才能验收 |
| **验收标准** | ①三平台各自有安装+启动文档；②Windows 上 `.\mvnw.cmd -B -ntp -DskipTests package` 成功；③Windows 上基础设施可启动；④CI 有 3 平台编译矩阵且全绿。 |

#### P1-05 当前分支无绿色 CI 基线（根因已定位：Compose 空默认值产生的全空占位路由）

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | 本分支连续两次 CI 均为 **failure**（HEAD `67ba644` 与 `2aa516e`），失败位置与错误码完全相同，**可稳定复现**。仓库不归档测试报告，无法对比"上次绿/这次红"的差异。 |
| **当前实现** | 失败步骤 `Verify health, Nacos registration, and graceful deregistration`，日志 `Readiness failed: task-control`。根因（从 Compose 日志提取）：task-control 容器抛出 `java.lang.IllegalStateException: INGESTION_SOURCE_ROUTE_INVALID: cie2e: pipelineId must be a canonical UUID`，位置 `IngestionSourceRouteValidator.afterPropertiesSet(IngestionSourceRouteValidator.java:106)`。 |
| **根因（F1-01 实证，取代原推断）** | 原报告推断为「CI 导出的 `pipelineId` 不符合 UUID 格式」，**已被 F1-01 否定**。实际根因：`compose.yaml:202-204` 用 `${VAR:-}` 声明可选路由，宿主机未提供取值时容器内仍存在**空字符串**变量；Spring 将其绑定成一条字段全空的 `cie2e` 路由；校验器视其为已配置路由，因空 `pipelineId` 不符 UUID 格式而启动失败。时序佐证：失败步骤 `ci.yml:304` 早于变量导出步骤 `ci.yml:415`，失败时变量尚未导出。详见 §11.3。 |
| **证据路径** | `gh run view 50598178779 --log`（`Collect Compose logs on failure` 段）；`gh run view 50557976769 --log-failed`；`.github/workflows/ci.yml:304`、`:415-440`；`services/task-control/src/main/java/.../ingestion/IngestionSourceRouteValidator.java`；`deploy/compose/compose.yaml:202-204` |
| **影响范围** | 全部 CI；所有"链路已验证"的结论；宿主机模式（同样的环境变量注入路径） |
| **为什么成立** | 任务要求"不得把历史成功报告直接当成当前干净环境的验证结果"。当前不仅无当前绿色结果，最近两次还是**同一根因的确定性失败**。同时这暴露了 **CI shell 脚本与 Java 校验规则之间无共享契约、无测试保障**的结构性问题。 |
| **建议处理方式** | ~~①定位 `pipelineId` 实际返回格式与期望的差异~~（该方向已被 F1-01 否定，无需再做）；①**建立共享契约**：已由 F1-01 新增 `IngestionSourceRouteContract`，启动期与运行期共用（原建议「在 `platform-contracts` 定义常量」未采用——契约仅 task-control 内部使用，放公共模块会扩大耦合面）；②**补齐契约测试**：已由 F1-01 新增 `IngestionSourceRouteCiContractTest`，用与 CI 逐字相同的变量名和真实 `SystemEnvironmentPropertySource` 走绑定+校验；③CI 增加 `actions/upload-artifact` 归档 surefire XML 与 Compose 日志；④增加 `timeout-minutes` 与更细的失败定位输出。 |
| **依赖条件** | 无（可立即做） |
| **验收标准** | ①HEAD 的 CI 绿（**尚未验证，需推送后观察真实 Run**）；②存在覆盖"CI 注入格式 → validator 接受"的自动化测试（✅ F1-01 已交付）；③每次运行归档 surefire XML；④连续 3 次运行稳定绿；⑤失败时日志直接给出非法值的具体字段（而非只有汇总错误码）。 |

#### P1-06 Doris E2E 零 CI 覆盖，21 个测试类硬编码私有 IP

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | Doris 是技术基线组件，但真实 Doris 链路从未进入 CI；21 个测试类把目标地址硬编码为私有 IP 并在不符时主动中止，任何 CI 容器方案都无法复用。 |
| **当前实现** | 21 个测试类含 `192.168.0.198`；全部由 `DORIS_IT_ENABLED` 门控；`COMPOSE_FILE` 从不包含 `compose.doris-poc.yaml`；`compose.doris-poc.yaml` 锁 `linux/arm64`。 |
| **证据路径** | `git grep -l "192.168.0.198" -- 'services/*/src/test/*'`（21 个）；`.github/workflows/ci.yml:23`；`deploy/compose/compose.doris-poc.yaml:9`；[S5-01 报告](../s5-01-doris-e2e-ci-feasibility.md) |
| **影响范围** | Doris Reader/Writer/Verifier 全部；ODS Order/Payment 数据集；发布链路的物理核验 |
| **为什么成立** | 任务要求"真实 Doris E2E"作为独立验证层级，且"不得把 Mock 测试通过等同于真实基础设施链路通过"。当前 Doris 只有 L2（本地人工、不可复现）证据。 |
| **建议处理方式** | 按 S5-01 建议执行：①参数化 21 个测试类的目标地址（`DORIS_POC_JDBC_URL` 环境变量）；②CI 增加独立 Doris 作业，用 `compose.doris-poc.yaml`（去掉 `platform` 锁）+ 一次性库；③Doris DDL 纳入初始化脚本。 |
| **依赖条件** | 需先解决 P1-12（Doris 无 DDL）；需评估 CI 资源（Doris all-in-one 需 4GB+） |
| **验收标准** | ①CI 中 `DORIS_IT_ENABLED=true` 作业绿；②21 个测试类零硬编码 IP；③Doris 从空环境可完整重建。 |

#### P1-07 7/9 服务无环境 Profile 隔离

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | 只有 PM 与 worker-runtime 有 `dev`/`prod`/`test` profile，且内容仅含 Doris 配置。gateway/identity/ingestion/pipeline/scheduler/task-control/data-service 完全没有 profile 文件。 |
| **当前实现** | `ls services/*/src/main/resources/application-*.yml` → 仅 `platform-management`（dev/local/prod/test）与 `worker-runtime`（dev/local/prod/test）+ `data-service`（local）。九个服务均未声明 `spring.profiles.active` 默认值。 |
| **证据路径** | `services/*/src/main/resources/`；`git grep -n "spring.profiles" -- 'services/*/src/main/resources/*.yml'` → 零命中 |
| **影响范围** | 全部服务；"不同环境配置清晰隔离"要求 |
| **为什么成立** | 任务要求"不同环境配置清晰隔离"。当前无法表达"本地 / 开发 / 测试 / 生产"的差异，只能靠环境变量全集覆盖——这正是"依赖特殊本地配置"的根源。 |
| **建议处理方式** | 为九个服务建立统一 profile 骨架（`local`/`dev`/`prod`），明确每层覆盖哪些键；`prod` 必须不含任何 `127.0.0.1` 或开发地址。 |
| **依赖条件** | 与 P1-01、P1-03 同批 |
| **验收标准** | ①九服务均有 `application-local.yml` 与 `application-prod.yml`；②`prod` 中零开发地址；③文档列出每层覆盖项。 |

#### P1-08 MySQL healthcheck 假阳性

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | `compose.infrastructure.yaml` **没有 `secrets:` 段**，但 MySQL healthcheck 读 `/run/secrets/mysql_root_password`。实测容器 health 状态为 `healthy`，而 healthcheck 输出同时包含 `cat: /run/secrets/mysql_root_password: No such file or directory` 和 `Access denied for user 'root'@'127.0.0.1' (using password: NO)`，**退出码仍为 0**。 |
| **当前实现** | healthcheck：`MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" mysqladmin ping -h 127.0.0.1 -uroot`。`compose.infrastructure.yaml` 全文无 `secrets:` 键（`compose.yaml` 才有）。`mysqladmin ping` 在认证失败时仍返回 0。 |
| **证据路径** | `deploy/compose/compose.infrastructure.yaml:27-33`（healthcheck）与全文（无 `secrets:`）；`docker inspect data-platform-mysql-1` 的 `.State.Health.Log` |
| **影响范围** | 所有依赖 `depends_on: mysql: condition: service_healthy` 的服务；CI 的 `Wait for MySQL healthcheck` 步骤虽然额外校验了账号连通性，但 Compose 层的 `depends_on` 已被假信号欺骗 |
| **为什么成立** | 健康检查存在的意义是"真的可用"。当前它在**认证完全失败**的情况下仍报 healthy，且缺失的 secret 使这条检查永久无效。这会掩盖真实的数据库故障。 |
| **建议处理方式** | ①`compose.infrastructure.yaml` 补 `secrets:` 段（声明 `mysql_root_password`）；②healthcheck 改为验证**业务账号**连通性而非 `mysqladmin ping`，并显式 `test -s` 校验 secret 文件非空；③或改用 `mysql -e "SELECT 1"` 让认证失败返回非 0。 |
| **依赖条件** | 与 P0-02 同批 |
| **验收标准** | ①故意填错密码时容器变 `unhealthy`；②`/run/secrets/mysql_root_password` 存在且非空；③`depends_on: service_healthy` 不会在下游无法连接时放行。 |

#### P1-09 AGENTS.md / README 仍声明"首期容器化部署"，与不可协商约束冲突

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | 两份权威文档明确写"首期容器化部署"，与 Developer Edition 的"九服务必须宿主机运行"直接矛盾。AGENTS.md 是 agent 与开发者的首要上下文，会持续误导实现方向。 |
| **当前实现** | `AGENTS.md:11`："工程采用 Monorepo；服务应具备独立构建、启动、部署和扩容能力。**首期容器化部署**，Kubernetes 不作为强制前置条件。" `README.md:23`："**首期容器化部署**；Kubernetes 不作为首期强制前置条件。" `docs/architecture/03-deployment-architecture.md:16,17,274` 同样以容器为主体。 |
| **证据路径** | `AGENTS.md:11`；`README.md:23`；`docs/architecture/03-deployment-architecture.md:16-17, 27-30, 274-285` |
| **影响范围** | 全部后续开发；任何按 AGENTS.md 工作的 agent 或新成员 |
| **为什么成立** | 任务要求"请将此项视为不可协商的架构约束"。权威文档与约束冲突时，冲突本身就是缺陷——且 AGENTS.md 第 9 条要求"涉及服务边界或技术选型的重大变更，应先更新对应权威设计文档"。 |
| **建议处理方式** | 在 F1 更新 `AGENTS.md`、`README.md`、`docs/architecture/03-deployment-architecture.md`，明确"Developer Edition：九服务宿主机 JVM 运行，Compose 仅基础设施；容器化作为后续可选部署形态"。 |
| **依赖条件** | 无（文档变更不依赖代码） |
| **验收标准** | `grep -rn "首期容器化部署" AGENTS.md README.md docs/` 零命中；部署架构文档有明确的"Developer Edition 部署形态"章节。 |

#### P1-10 Scheduler 为空壳，XXL-JOB 与 Redis 零实现

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | 任务声明"当前以 XXL-JOB Cron 为目标"，但全仓 0 处 XXL-JOB 依赖；`scheduler` 服务只有 19 行启动类、0 个端点。Redis 在 AGENTS.md 中列为基线但零实现。 |
| **当前实现** | `services/scheduler/src/main/java/.../Application.java` 仅 `@SpringBootApplication` + `main`；类注释自述"当前工程骨架只建立应用入口，不代表调度执行闭环已实现"。`git grep -in xxl` 仅命中文档。`git grep -in redis -- '*.xml' '*.yml'` 零命中。 |
| **证据路径** | `services/scheduler/src/main/java/com/mtx/dataplatform/scheduler/Application.java`；`services/scheduler/pom.xml`（无 xxl/redis 依赖）；`services/scheduler/src/test/.../ApplicationContextTest.java`（唯一测试，只断言上下文加载） |
| **影响范围** | 调度能力；九服务中的 1 个；"技术基线"可信度 |
| **为什么成立** | 任务要求"以上版本和组件必须通过实际仓库核验，不要仅凭本任务描述认定当前实现已经符合要求"。核验结果是：**未实现**。同时 README/AGENTS 把 XXL-JOB 写成"采用"，属文档与实现不一致。 |
| **建议处理方式** | 二选一并明确记录为决策：①接入 XXL-JOB（引入依赖 + 调度配置 + 触发去重 + 与 Task Control 的边界）；②明确"Developer Edition 阶段 Scheduler 不承载调度，调度由 Task Control 的 Outbox 轮询承担"，并把 XXL-JOB 从"技术基线"降级为"后续演进"。**不得保持现状（空壳 + 文档宣称已采用）**。 |
| **依赖条件** | 需产品/架构决策 |
| **验收标准** | ①要么 `scheduler` 有真实 XXL-JOB 集成与测试；②要么 AGENTS.md/README/架构文档明确标注"未实现"，且 `scheduler` 从九服务清单中说明其当前职责（或合并）。 |

#### P1-11 零宿主机生命周期脚本

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | 目标是"支持 Maven Wrapper 命令行运行"和"应用服务的启动、停止和状态检查由宿主机工具负责"。当前仓库**没有任何** start/stop/status 脚本。 |
| **当前实现** | 仓库根只有 `mvnw` / `mvnw.cmd`；`deploy/` 下 8 个脚本全部是 secrets 生成、Nacos 初始化、MySQL 建库、POC 编排，**无一个是服务生命周期管理**。唯一成体系的启动方式是 `.run/*.run.xml`（IDEA）。 |
| **证据路径** | `find . -maxdepth 2 -name "*.sh" -not -path "./deploy/*"` → 仅 `mvnw`；`ls *.sh *.ps1 *.bat` → 零命中；`.run/` 13 个文件 |
| **影响范围** | 全部九个服务；CI 的宿主机模式（尚不存在）；新开发者 E6 |
| **为什么成立** | 目标明确"支持 Maven Wrapper 命令行运行"和"启动、停止和状态检查由宿主机工具负责"。当前只能靠 IDEA，等于"依赖 IDEA"，与目标冲突。 |
| **建议处理方式** | 新增 `scripts/dev/`：`start-infra.sh`（compose up 基础设施）、`start-services.sh`（按序启动九服务，含端口预检、密钥校验、日志重定向到 `.dev/logs/<svc>.log`、PID 文件）、`stop-services.sh`、`status.sh`（curl 九个 `/actuator/health/readiness`）、`tail.sh`。提供 `.ps1` 等价物或明确 WSL/Git Bash 路径。 |
| **依赖条件** | 依赖 P1-01、P1-02、P1-07（默认值必须先可用于宿主机） |
| **验收标准** | ①`scripts/dev/start-services.sh` 一条命令启动九服务并全部 readiness UP；②`status.sh` 输出九行状态；③`stop-services.sh` 干净停止且不留孤儿进程；④脚本在 macOS 与 Ubuntu 实测通过；⑤端口被占用时给出明确错误而非静默失败。 |

#### P1-12 Doris Schema 无法从仓库重建

| 项 | 内容 |
|---|---|
| **优先级** | P1 |
| **问题描述** | 仓库无 `CREATE DATABASE data_platform_poc`；`poc_events` 表（legacy 路径的实际写入目标）无 DDL 文件。从空 Doris 环境无法重建运行所需结构。 |
| **当前实现** | `deploy/compose/doris/` 只有 `ods_order_poc.sql`、`ods_payment_poc.sql`，两者都是 `CREATE TABLE IF NOT EXISTS data_platform_poc.xxx`，**假定库已存在**。`poc_events` 的 DDL 只出现在 `docs/investigation/doris-adapter/03-physical-version-isolation-poc-spec.md:424` 的文档片段里。`DorisWorkerOutputWriter` 与 `DorisPhysicalReader` 都硬编码 `data_platform_poc.poc_events`。 |
| **证据路径** | `deploy/compose/doris/*.sql`；`git grep -n "CREATE DATABASE" -- 'deploy/compose/doris/*'` 零命中；`services/worker-runtime/.../DorisWorkerOutputWriter.java:30`；`services/data-service/.../DorisPhysicalReader.java:52` |
| **影响范围** | Doris 全部读写；ODS Order/Payment 数据集；任何新环境的 Doris 初始化 |
| **为什么成立** | 任务要求"是否可以从空数据库初始化全部 Schema"。MySQL 做到了（Flyway），Doris 没做到。 |
| **建议处理方式** | ①新增 `deploy/infra/doris/init/01-create-database.sql`；②补 `poc_events` DDL 或明确标记该表为"只读历史，不再创建"（并同步移除 legacy 写入路径）；③提供 `scripts/dev/init-doris.sh`。 |
| **依赖条件** | 需先决策 legacy `poc_events` 路径的去留（F4） |
| **验收标准** | ①空 Doris 上执行一个脚本即可得到全部所需表；②`SHOW TABLES FROM data_platform_poc` 与代码引用完全一致；③CI 的 Doris 作业（P1-06）依赖该脚本。 |

### P2（建议在正式开发版阶段解决）

| 编号 | 问题 | 当前实现 | 证据路径 | 影响 | 建议 | 验收标准 |
|---|---|---|---|---|---|---|
| **P2-01** | **Correlation ID 写入 MDC 但日志不显示** | `CorrelationIdFilter` 执行 `MDC.put("correlationId", ...)`，但全仓无 `logback-spring.xml`、无 `logging.pattern.*`；Spring Boot 默认 pattern 不含 `%X{}` | `platform-observability-starter/.../CorrelationIdFilter.java:40`；`git grep -n "logging:" -- '*.yml'` 零命中 | 声称的"统一日志关联"实际不可用；跨服务排障只能靠 DB 字段 | 在 `platform-observability-starter` 提供 `logback-spring.xml`（或 `logging.pattern.console` 属性）加入 `%X{correlationId:-}` | 任意服务日志行包含 correlationId；跨服务调用链可 grep 追踪 |
| **P2-02** | **`MockPhysicalReader` 是生产代码但命名为 Mock** | 该类位于 `src/main`，被 4 个生产 Reader（Doris ×3、LocalFile）委托执行过滤/排序/分页/结果上限。它不是 Spring Bean（有测试断言），但语义上是共享查询引擎 | `services/data-service/.../reader/MockPhysicalReader.java`；`DorisPhysicalReader.java:130`；`LocalFilePhysicalReader.java:95`；`StorageProfileSpringConfigurationTest.java:46` | 命名误导；读者会以为它是测试替身；POC 清理时容易被误删（删了会让 4 个 Reader 编译失败） | 重命名为 `InMemoryQueryEvaluator` 或抽出 `QuerySemantics` 类，明确其"共享查询语义引擎"定位；`MockPhysicalReader` 仅保留为测试内的薄包装 | 生产代码中不再有 `Mock*` 命名的核心引擎；测试仍可构造合成行 |
| **P2-03** | **`PaymentObservationExecutor` 默认启用** | `@ConditionalOnProperty(prefix="worker-runtime.executor.payment-observation", name="enabled", havingValue="true", matchIfMissing=true)`；`worker-runtime/src/main/resources/` 中**无任何 `payment-observation` 配置** | `services/worker-runtime/.../executor/PaymentObservationExecutor.java:44-48` | POC Executor 默认进入正式路径；虽需路由配置才可达，但违反"正式运行路径不得默认依赖 Mock/POC" | 改为 `matchIfMissing=false`，并在 `application.yml` 显式声明（或仅在 POC profile 中开启） | 默认配置下 `WorkerExecutorRegistry` 只注册 `PIPELINE_EXECUTION`（Order）；`PAYMENT_OBSERVATION` 需显式开启 |
| **P2-04** | **无 `.dockerignore`，`COPY . .` 包含 target/.git/.idea** | `deploy/docker/Dockerfile.service:5` `COPY . .`；根目录无 `.dockerignore` | `deploy/docker/Dockerfile.service`；`ls .dockerignore` → 不存在 | 镜像构建慢、上下文巨大、可能把本地配置带入镜像层 | 若保留 Dockerfile，增加 `.dockerignore`（`**/target`、`.git`、`.idea`、`deploy/compose/secrets`、`.env*`） | 构建上下文 < 10MB；镜像内不含 secrets |
| **P2-05** | **业务扩展仍需改 2 处平台代码** | 步 8（`DorisWorkerOutputConfiguration` 加 `@Bean`）、步 11（`DorisPhysicalOutputVerifier` 加分支 + `DorisPhysicalLocators.ALLOWED_TABLES` 加表名） | `docs/development/business-extension-guide.md:48-66`（文档自述）；`DorisPhysicalLocators.java:19` | 新增业务类型无法"零平台改动" | 步 8：改用 `@Component` 扫描 `ClaimOutputTypeWriter`；步 11：让 `PhysicalOutputVerifier` 也走注册表（按 `ClaimOutputSchema` 分派），把表白名单移入 Writer 的自声明 | 新增 ODS 表时 0 处平台代码改动；现有 3 张表行为不变 |
| **P2-06** | **PM Flyway 版本缺口 V3/V4** | 磁盘上为 V1,V2,V5–V14（12 个文件）；`git log --all` 查不到 V3/V4 的存在或删除 | `services/platform-management/src/main/resources/db/migration/` | 若某环境曾应用 V3/V4，`validate` 会失败；若从未存在，编号跳跃本身无害但令人困惑 | 决策：补两个空迁移（`V3__noop.sql`）使序列连续，或在 `docs` 记录"V3/V4 从未存在"；不得直接重命名已有迁移 | `flyway validate` 在全新库与已有库均通过；迁移序列有书面说明 |
| **P2-07** | **无静态检查 / 依赖安全扫描 / 覆盖率** | 所有 `pom.xml` 零命中 checkstyle/spotbugs/pmd/dependency-check/jacoco；`ci.yml` 零相关步骤 | `git grep -n "checkstyle\|spotbugs\|pmd\|dependency-check\|enforcer\|jacoco" -- '*pom.xml'` 零命中 | 代码规范靠人工；依赖漏洞无感知；覆盖率未知 | F1/F2 引入 maven-enforcer（Java/Maven 版本）、spotbugs 或 checkstyle（最小规则集）、OWASP dependency-check（可非阻断）、jacoco（报告非门禁） | CI 有对应步骤且稳定；不因引入而阻塞现有构建 |
| **P2-08** | **IDEA 指南已过期** | 文档称 `ALTERNATIVE_JRE_PATH=21`，实际为 `temurin-21`；文档称 IDEA 无名为 21 的 SDK 且 Project SDK 为 `temurin-25`，实际 `.idea/misc.xml` 已为 `temurin-21` + `JDK_21`；文档自述基线为 `2aa516ec`，实际 HEAD 为 `67ba644` | `docs/development/idea-local-startup-guide.md:60-64, 319, 497`；`.run/1-identity.run.xml`；`.idea/misc.xml` | 新成员按文档操作会困惑 | F1 更新该文档至当前 HEAD；把"文档基线提交号"作为必须维护项 | 文档声明的 JRE 名、SDK 状态、基线提交与实测一致 |
| **P2-09** | **`compose.worker-target.override.yaml` 头写 "Do not commit" 但已提交且在用** | 文件第 1 行 `# Temporary local override for P0-02-04D-03B. Do not commit.`；内含具体 `taskId`/`attemptId`；已由 commit `3267e22` 提交；**当前运行中的 project 正在使用它** | `deploy/compose/compose.worker-target.override.yaml`；`git ls-files` 确认已跟踪；容器 label 确认在用 | 违反仓库自身规则；把一次性 POC 会话状态固化为共享配置 | F2 删除该文件；如需固定目标 task，改用被忽略的本地文件 | `git ls-files | grep worker-target` 零命中；文档不再引用 |
| **P2-10** | **健康检查只反映 JDBC** | 无自定义 `HealthIndicator`；`/actuator/health/readiness` 只含 DataSource；Kafka/Nacos/Doris 连通性不影响 readiness | `git grep -ln "HealthIndicator" -- '*.java'` 零命中；各服务 `application.yml` 的 `management` 段 | readiness 为 UP 时 Kafka 可能已断；编排器/脚本会误判 | 为 Kafka consumer、Nacos 注册、Doris 池增加 `HealthIndicator`；明确"就绪"的定义 | 停掉 Kafka 后 task-control/worker-runtime readiness 变 DOWN；恢复后变 UP |
| **P2-11** | **数据库账号为 `ALL PRIVILEGES`** | `GRANT ALL PRIVILEGES ON <db>.* TO '<svc>_app'@'%'`；无 DML-only 账号 | `deploy/compose/mysql/init/01-create-databases.sh`；`mysql/upgrade/*.sh` | 应用账号权限超出需要；若被攻破影响面更大 | 评估拆分：Flyway 用 DDL 账号，运行时用 DML 账号；或至少移除 `GRANT OPTION`/`SUPER` 类 | 应用运行时账号无 `DROP`/`ALTER` 权限（Flyway 例外，单独账号） |
| **P2-12** | **文档索引不完整** | `docs/README.md` 未登记 `architecture/08`–`11`（4 篇 Runner/Executor 设计）；声明存在 `governance/` 与 `records/` 目录但两目录不存在 | `docs/README.md:44-49, 60-71`；`ls docs/` | 权威文档不可发现；治理规则与实际结构不符 | 补登记 4 篇架构文档；删除或创建两个空目录的说明 | `docs/README.md` 覆盖全部 `docs/architecture/*.md`；目录声明与实际一致 |
| **P2-13** | **无新开发者快速上手文档** | 无 quickstart / onboarding / "5 分钟跑起来" | `git grep -il "快速上手\|getting started\|onboarding"` 零命中 | E1–E10 全流程需自行拼凑 | 新增 `docs/development/quickstart.md`：从 clone 到九服务 readiness UP 到一条查询成功的完整命令序列 | 一名未接触过仓库的开发者能在 30 分钟内完成，且文档中每条命令可直接复制执行 |
| **P2-14** | **CI shell 注入的配置与 Java 校验规则无共享契约**（F1-01 已部分修复） | `ci.yml` 用 `export TASKCONTROL_INGESTION_ROUTES_CIE2E_PIPELINEID=...` 拼装配置，`IngestionSourceRouteValidator` 用 Java 正则校验；两者原无共享定义，且**无测试覆盖"CI 产生的值能被 validator 接受"**。这是 P1-05 的结构性成因。**F1-01 已新增 `IngestionSourceRouteContract` 统一契约并补 `IngestionSourceRouteCiContractTest`，此项已修复；CI 归档与变量格式前置打印仍待做** | `.github/workflows/ci.yml:432-437`；`services/task-control/.../ingestion/IngestionSourceRouteValidator.java`；新增 `.../ingestion/IngestionSourceRouteContract.java`、`.../ingestion/IngestionSourceRouteCiContractTest.java` | 同类漂移会在宿主机模式、开发者本地重复出现 | ①~~在 `platform-contracts` 定义常量~~ → 改为 task-control 内部 `IngestionSourceRouteContract`（契约不跨服务，放公共模块会扩大耦合面）；②✅ 已增加契约测试，用与 CI 逐字相同的变量名与真实 `SystemEnvironmentPropertySource` 走绑定+校验；③CI 步骤在 `--force-recreate` 前打印并校验变量格式（待做） | ✅ 存在覆盖"CI 注入格式 → validator 接受"的自动化测试；✅ validator 与运行期校验共享同一份正则常量 |

### P3（后续优化，不阻断首次交付）

| 编号 | 问题 | 证据 | 建议 |
|---|---|---|---|
| **P3-01** | `integration-tests` 模块为空 pom（0 个 Java 文件） | `integration-tests/pom.xml`；`find integration-tests -name "*.java"` → 0 | 要么承载跨服务测试，要么删除模块以减少误导 |
| **P3-02** | 3 个 bash 入口脚本提交为 mode 100644 | `git ls-files -s` → `initialize-local-nacos-auth.sh`、`mysql/upgrade/01-*.sh`、`02-*.sh` 均为 100644 | `chmod +x` 或明确只支持 `bash x.sh` 调用 |
| **P3-03** | 仓库根存在一次性 jar 反编译残留 | `.pm-round5-jar-inspect/BOOT-INF/classes/.../DorisDataSourceConfiguration.class` | 删除；如需保留分析结论，写入调查文档而非留 class 文件 |
| **P3-04** | `platform-contracts/platform-contracts/target/` 嵌套残留目录 | `find platform-contracts -maxdepth 3 -type d` | 删除 |
| **P3-05** | 无覆盖率门禁与基线 | 无 jacoco | 先出报告，稳定后再设门禁 |
| **P3-06** | Compose secret 文件 chmod 444（组/其他可读），依赖父目录 0700 兜底 | `create-local-secrets.sh:31-40` | 记录为已知取舍；或改用 `uid/gid/mode`（Compose v2 支持性需验证） |

---

## 17. F1–F7 实施建议

> 基于实际审计结果重新评估。**阶段顺序有两处调整**（见 17.9）。

### F0：只读差距审计（本阶段，已完成）

| 项 | 内容 |
|---|---|
| **目标** | 建立证据充分的差距基线，为 F1–F7 提供依据 |
| **具体任务** | 全仓库静态阅读 + 只读运行态探测 + 已有产物分析；输出本报告 |
| **依赖条件** | 无 |
| **风险** | 只读约束导致部分结论为"待验证"（编译、DB 状态、IDEA 加载、容器内行为） |
| **验收标准** | 报告覆盖 12 个维度、20 个章节；每项结论有路径/类名/配置键证据；明确标注未验证项 |
| **是否必须完成才能进入下一阶段** | **是（已完成）** |

### F1：正式开发配置和安全基线

| 项 | 内容 |
|---|---|
| **目标** | 让"干净 checkout → 基础设施就绪 → 九服务可启动"这条路径**第一次真正可行**，并建立配置/密钥/文档的可信基线 |
| **具体任务** | ①补 `create-local-secrets.sh` 缺失的 3 个文件；②补 `.env.example` 全部必需键（P0-02）；③新增 `scripts/dev/bootstrap-secrets.sh` 单一入口；④修 MySQL healthcheck 假阳性（P1-08）；⑤两处容器 DNS 默认值改 `127.0.0.1`（P1-01）；⑥三处 `/var/lib/...` 默认值改跨平台路径（P1-02）；⑦移除 `192.168.0.198`（P1-03）；⑧建立九服务 profile 骨架（P1-07）；⑨补 correlationId 日志 pattern（P2-01）；⑩修 PM Flyway V3/V4 缺口（P2-06）；⑪更新 `AGENTS.md`/`README.md`/部署架构文档的"容器化"表述（P1-09）；⑫**修复 CI 确定性失败（P1-05）：定位 `pipelineId` 格式与 `IngestionSourceRouteValidator` 期望的差异，并补一个"CI 注入格式可被 validator 接受"的契约测试**；⑬CI 归档 surefire 报告与 Compose 日志 |
| **依赖条件** | 无（不依赖 F2/F3） |
| **风险** | 改动默认值可能影响现有容器行为（需同步验证）；profile 骨架若设计过重会增加维护成本 |
| **验收标准** | ①全新 clone + `bootstrap-secrets.sh` + 一条 compose 命令 → mysql/kafka/nacos healthy；②`docker compose config --quiet` 退出码 0；③`grep -rn "192.168.0.198\|/var/lib/data-platform\|http://identity:8082\|http://pipeline:8085" services/*/src/main/resources/` 零命中；④九服务均有 local/prod profile；⑤**HEAD CI 绿，且存在覆盖"CI 注入格式 → validator 接受"的自动化测试**；⑥日志含 correlationId |
| **是否必须完成才能进入下一阶段** | **是**。F2 的 Compose 重构和 F3 的宿主机启动都以"密钥与变量可用"为前提 |

### F2：基础设施正式化

| 项 | 内容 |
|---|---|
| **目标** | Compose **只**管理基础设施；Doris 可从空环境重建 |
| **具体任务** | ①`nacos` 移入 `compose.infrastructure.yaml`；②`compose.yaml` 中九个应用整段删除；③删除 `compose.doris-poc.override.yaml`、`compose.local.override.yaml`、`compose.worker-target.override.yaml`（P0-01、P2-09）；④`compose.doris-poc.yaml` 移除 `platform: linux/arm64`（P1-04）；⑤新增 Doris 初始化脚本：`CREATE DATABASE` + `poc_events` DDL 或标记（P1-12）；⑥统一 Doris 镜像版本与已验证版本；⑦`Dockerfile.service` 移出默认路径（保留为可选），补 `.dockerignore`（P2-04）；⑧基础设施健康检查全部改为"验证业务账号连通" |
| **依赖条件** | F1 完成 |
| **风险** | **现有 CI 的全部 E2E 依赖 `docker compose up --build`，本阶段会使其失效**。必须在 F5 之前建立替代，或在本阶段同步改造 CI 为"基础设施 compose + 宿主机服务" |
| **验收标准** | ①`docker compose config` 只含 mysql/kafka/kafka-topic-init/nacos/(doris)；②`grep -rn "build:" deploy/compose/` 零命中；③空 Doris 上一个脚本建出全部表；④三平台均可启动基础设施；⑤`docker ps` 无应用容器 |
| **是否必须完成才能进入下一阶段** | **是**。F3 的宿主机启动需要端口不被容器占用 |

### F3：九服务宿主机运行正式化

| 项 | 内容 |
|---|---|
| **目标** | 九服务可由命令行在宿主机启动/停止/查状态，全部 readiness UP，可独立 Debug |
| **具体任务** | ①新增 `scripts/dev/{start-infra,start-services,stop-services,status,tail,restart-one}.sh` + `.ps1` 等价物（P1-11）；②脚本含端口预检、密钥完整性校验、按序启动、PID 文件、日志分文件；③统一 `WORKER_OUTPUT_ROOT` = `PLATFORM_MANIFEST_ROOT` = DS `local-file-root` 为同一目录；④验证 `.run/*.xml` 与 `temurin-21` 一致并更新文档（P2-08）；⑤为 Kafka/Nacos/Doris 增加 `HealthIndicator`（P2-10）；⑥新增 `docs/development/quickstart.md`（P2-13） |
| **依赖条件** | F2 完成（端口释放）；F1 完成（默认值可用） |
| **风险** | 九进程并行启动时 Flyway 并发迁移与 Nacos 注册竞争；共享输出目录的权限问题 |
| **验收标准** | ①`start-services.sh` 一条命令九服务全 UP；②`status.sh` 输出九行且全 `UP`；③`stop-services.sh` 无孤儿进程；④每服务可单独 `restart-one.sh <svc>`；⑤macOS + Ubuntu 实测通过；⑥IDEA 九个配置可独立 Debug |
| **是否必须完成才能进入下一阶段** | **是**。F5 的真实 E2E 必须在目标拓扑上跑 |

### F4：POC 清理和正式实现收敛

| 项 | 内容 |
|---|---|
| **目标** | 明确隔离 POC 与正式实现；消除"POC 在默认路径"与"Mock 命名"问题 |
| **具体任务** | ①`MockPhysicalReader` 重命名为查询语义引擎（P2-02）；②`PaymentObservationExecutor` 改 `matchIfMissing=false`（P2-03）；③决策 legacy `poc_events` 路径去留（保留则补 DDL，废弃则移除写入并标记只读）；④把 `publication/poc/` 13 个类从主 jar 移出或明确标注为工具；⑤`platform.poc.bootstrap.enabled` 更名为数据集登记开关（去掉 `poc` 语义）；⑥实现 P2-05（Writer 组件扫描 + Verifier 走注册表），使业务扩展零平台改动；⑦Scheduler 决策落地（P1-10）；⑧删除 P3-01/P3-03/P3-04 残留 |
| **依赖条件** | F3 完成（需要可运行的宿主机环境验证改动） |
| **风险** | 重命名会影响 4 个 Reader 与多个测试；Verifier 注册表化可能改变失败关闭语义；`poc_events` 移除可能影响历史数据可读性 |
| **验收标准** | ①生产代码中无 `Mock*` 命名的核心组件；②默认配置下只注册正式 Executor；③新增一个 ODS 表 **0 处平台代码改动**；④现有 3 张表行为与测试不变；⑤POC 专用类有明确包名或移出主 jar |
| **是否必须完成才能进入下一阶段** | **否**（F5 可在 POC 仍存在的情况下验收真实链路）。但 F7 冻结前必须完成 |

### F5：真实端到端链路验收

| 项 | 内容 |
|---|---|
| **目标** | 在**宿主机九服务 + 容器基础设施**的目标拓扑上，跑通真实完整链路，并纳入 CI |
| **具体任务** | ①建立宿主机模式 E2E 脚本（复用 `ci.yml` 的验证逻辑，改为 curl 宿主机端口）；②CI 新增"宿主机九服务"作业（macOS 或 ubuntu runner + compose 基础设施）；③Doris E2E 参数化 21 个测试类 + 独立 Doris 作业（P1-06）；④新增 `docs/development/e2e-guide.md`；⑤把"支付观察 POC 人工验证"改写为可复现脚本 |
| **依赖条件** | F3 完成；F2 完成（Doris 可重建） |
| **风险** | 宿主机 E2E 的时序更脆弱（进程启动比容器慢/快不一致）；Doris 在 CI 资源需求高 |
| **验收标准** | ①CI 中宿主机作业绿，覆盖：Ingestion → Kafka → Task Control → Worker → PM → Pointer → DS → Gateway/Identity；②Doris 作业绿；③E2E 指南中每条命令可复制执行；④连续 3 次运行稳定 |
| **是否必须完成才能进入下一阶段** | **是**。F6 的干净环境验收必须有一条可信的 E2E 作为判定依据 |

### F6：Windows / macOS / Ubuntu 干净环境验收

| 项 | 内容 |
|---|---|
| **目标** | 三个平台各有一份"从零到链路通"的实际验证记录 |
| **具体任务** | ①准备三台干净环境（真机或一次性 VM）；②按 `quickstart.md` 逐条执行并记录；③CI 增加 3 平台编译+单测矩阵；④修复 Windows 特有的路径/脚本/权限问题（P1-04）；⑤输出三份验收记录（含命令与输出摘要） |
| **依赖条件** | F5 完成；**必须有真实 Windows 环境** |
| **风险** | Windows 的 Docker Desktop 资源、路径分隔符、`openssl`/`jq` 缺失、行尾符问题可能引出连锁修复 |
| **验收标准** | ①三平台各一份验收记录，全部步骤 PASS；②CI 3 平台矩阵绿；③**未在真实验证前不得声称 Windows 通过**；④每份记录标注执行日期、OS 版本、JDK 版本、Docker 版本 |
| **是否必须完成才能进入下一阶段** | **是**。这是"Developer Edition 冻结"的定义性门槛 |

### F7：Developer Edition 冻结

| 项 | 内容 |
|---|---|
| **目标** | 冻结可交付的 Developer Edition 基线 |
| **具体任务** | ①确认 P0/P1 全部关闭，P2 有明确处置（关闭或降级为已知限制并记录）；②更新全部权威文档至最终状态；③打 tag；④输出"Developer Edition 交付说明"（含已知限制、验收证据索引） |
| **依赖条件** | F1–F6 全部完成 |
| **风险** | P2 未清理干净导致"看起来完成但实际有坑" |
| **验收标准** | ①P0 = 0，P1 = 0；②P2 每项有结论（修复/降级+理由）；③三平台验收记录齐备；④CI 全绿且归档产物；⑤文档无过期声明 |
| **是否必须完成** | 终态 |

### 17.9 阶段顺序调整说明

相对任务给出的原始顺序，建议两处调整：

| 调整 | 理由 |
|---|---|
| **把"修复 CI 失败"并入 F1，而非留到 F5** | 当前无绿色基线，任何后续改动都无法判断是否引入回归。这是"先止血再手术" |
| **把"AGENTS.md / README 部署表述更新"并入 F1** | 权威文档与不可协商约束冲突会持续误导后续所有阶段。文档变更成本极低、收益极高 |

另有一处**不建议**调整：F4（POC 清理）仍应排在 F3 之后、F5 之前可并行。理由：POC 清理涉及重命名与语义调整，必须有可运行的宿主机环境才能验证"清理没破坏链路"；但 POC 清理不必阻塞 F5 验收。

---

## 18. Developer Edition 当前完成度评估

| 维度 | 权重（建议） | 当前完成度 | 加权得分 | 依据 |
|---|---|---|---|---|
| 跨平台（Windows/macOS/Ubuntu） | 15% | **15%** | 2.25 | macOS 部分可用；Ubuntu 仅容器模式间接验证；Windows 零 |
| 部署架构（九服务宿主机 + 基础设施 Compose） | 25% | **5%** | 1.25 | 九个服务 100% 容器化；Compose 混合编排 |
| 技术基线（Java 21 / Boot 4 / Cloud / Alibaba / Maven Wrapper） | 7% | **90%** | 6.30 | 版本全部一致且实测可用；Redis/XXL-JOB 未接入 |
| 工程纯净化（POC/Mock 隔离） | 9% | **40%** | 3.60 | 测试 Mock 隔离优秀；但 POC 是唯一业务链路，且 `MockPhysicalReader` 是生产引擎 |
| 数据库与存储正式化 | 8% | **55%** | 4.40 | MySQL Flyway 完整；Doris 无 DDL、无库初始化、无备份 |
| 配置与密钥管理 | 9% | **45%** | 4.05 | 无密钥入库 ✅；无统一加载器 ❌；3 个必需 secret 无生成 ❌ |
| 完整数据链路 | 9% | **70%** | 6.30 | 代码完整、历史 CI 曾跑通（容器）；宿主机模式零验证；**当前 CI 确定性失败** |
| 服务开发体验 | 5% | **50%** | 2.50 | IDEA 配置完整；无 CLI；端口被容器占用 |
| 业务扩展能力 | 5% | **70%** | 3.50 | 4 个注册表设计优秀；2 处仍需改平台代码 |
| 测试与 CI | 5% | **45%** | 2.25 | 180 类/1003 测试、隔离设计优秀；CI 确定性失败；无静态检查、无 Doris、无跨平台 |
| 可观测性与故障恢复 | 2% | **40%** | 0.80 | 错误码/超时/重试优秀；无 metrics/tracing；correlationId 不显示；无恢复方案 |
| 开发文档 | 1% | **55%** | 0.55 | 架构/扩展指南优秀；无 quickstart、无 Windows、IDEA 指南过期 |
| **合计** | **100%** | — | **37.75 / 100** | — |

### 18.1 分档判断

| 区间 | 含义 |
|---|---|
| 0–30 | 原型，不能称为开发版 |
| 30–50 | **有骨架和局部闭环，但基础设施/部署/验证不可信** ← **当前 37.75** |
| 50–75 | 可用开发版，存在需修补的缺口 |
| 75–90 | 成熟开发版 |
| 90–100 | 冻结基线 |

### 18.2 一句话定位

**当前是"POC 成熟度的高质量工程"，不是 Developer Edition。** 它的技术债不在业务逻辑，而在**部署形态、干净环境可启动性、跨平台和验证可信度**四项。这四项恰好是 Developer Edition 的全部定义性要求。

### 18.3 值得强调的是

- **没有任何严重安全漏洞**：无密钥入库、认证边界严格、失败关闭贯穿全局、Doris 目标库白名单、物理写入读回确认。这一维度比多数同期工程做得好。
- **控制面设计可以原样保留**：F1–F7 不需要重写 Publication/Claim/Outbox 逻辑。
- **测试隔离设计优秀**：6 个独立测试库 + 独立 Topic + 独立消费组 + 独立目录，这是可以直接作为团队规范的样板。

---

## 19. 是否具备进入 F1 的条件

### 19.1 结论

**是，具备进入 F1 的条件，且建议立即进入。**

### 19.2 判断依据

| 条件 | 状态 | 说明 |
|---|---|---|
| F0 审计完成且证据充分 | ✅ | 本报告 20 章、33 项问题、每项含证据路径 |
| P0 问题已识别且可解 | ✅ | 2 项 P0，均无需架构重写；P0-02 可在数小时内解决 |
| 目标架构清晰 | ✅ | §5.4 给出目标部署结构；§5.5 给出改动清单 |
| 关键依赖无外部阻塞 | ✅ | F1 全部任务不依赖 Windows 机器、不依赖 Doris 实例、不依赖产品决策 |
| 有可回退的基线 | ⚠️ | 工作区干净、HEAD 已推送；**但 CI 为确定性失败**（同一根因连续 2 次），回退判定需人工 |
| 风险可控 | ✅ | F1 全是配置/脚本/文档改动，不动业务逻辑 |

### 19.3 进入 F1 前建议先确认的 3 件事

| # | 事项 | 为什么需要确认 |
|---|---|---|
| 1 | **P0-01 的迁移策略**：先建宿主机路径再删容器，还是直接切换？ | 决定 F2 与 F3 是否可合并，以及 CI 是否会出现"全链路真空期" |
| 2 | **Scheduler / XXL-JOB 的定位**（P1-10） | 影响 F4 工作量与"九服务"清单是否成立。若 Scheduler 长期为空壳，"九个服务"的目标表述需重新审视 |
| 3 | **POC 数据集（`dataset.poc.*`）的去留** | 若 Developer Edition 需要"可运行的示例数据集"，则 POC 应升级为"示例数据集"而非删除；若不需要，F4 是删除而非重命名。这决定 F4 的工作方向 |

### 19.4 不建议现在就做的事

| 不做 | 理由 |
|---|---|
| 直接删除全部 POC | 当前 POC 是唯一可运行业务链路，删除后无任何可验收对象 |
| 引入 XXL-JOB / Redis | 无当前需求支撑，只会扩大故障面（B0-01 已有同样结论） |
| 重写控制面 | 控制面质量高，重写是浪费 |
| 引入 Kubernetes | 目标明确"不作为强制前置条件" |

---

## 20. 尚未验证事项和风险声明

### 20.1 明确未验证事项（不得视为通过）

| # | 事项 | 原因 | 建议验证方式 |
|---|---|---|---|
| U1 | **工程能否编译** | 只读约束禁止执行 `mvn compile`（审计中该命令被安全策略拒绝） | F1 中执行 `./mvnw -B -ntp -DskipTests package` |
| U2 | **`./mvnw verify` 能否通过** | 同上；且需要外部 MySQL + Kafka + 7 个密钥 | F1/F5 中在基础设施就绪后执行 |
| U3 | **九个服务能否在 macOS 宿主机启动** | 只读约束禁止启动服务 | F3 验收 |
| U4 | **九个服务能否在 Ubuntu 宿主机启动** | 无 Ubuntu 环境 | F6 验收 |
| U5 | **九个服务能否在 Windows 宿主机启动** | 无 Windows 环境 | F6 验收（**未验证前不得声称通过**） |
| U6 | **`.run/*.run.xml` 能否被 IDEA 正确加载并运行** | 只读约束；且需 `temurin-21` SDK 已注册 | F3 人工确认 |
| U7 | **当前 MySQL 各库的实际 Schema 版本** | 只读约束禁止连接数据库（审计中该操作被安全策略拒绝） | F1 用只读查询核对 `flyway_schema_history` |
| U8 | **PM 的 V3/V4 迁移是否曾应用过** | 同上 | F1 核对已有卷的 `flyway_schema_history` |
| U9 | **当前运行中的九个容器其业务链路是否健康** | 只读约束禁止调用容器内接口 | F1 前由负责人确认（`docker logs` 只读可做） |
| U10 | **MySQL healthcheck 假阳性的完整影响面** | 只读约束禁止执行容器内命令复现 | F1 修复后验证"错密码应变 unhealthy" |
| U11 | **Doris 实例是否可达** | 审计时未探测（`192.168.0.198` 属私有网络，且不应主动连接他人主机） | F5 在本地 Doris 上验证 |
| U12 | **`nacos-server.env` 是否会把密钥打印到 Nacos 日志** | 未检查容器日志 | F1 只读检查 `docker logs data-platform-nacos-1` |
| U13 | **HEAD 的 CI 是否通过** | **已确认：不通过**（Run 50598178779 = failure，根因见 §11.3）。但**修复方案是否有效**未验证 | F1 修复后重跑并确认绿 |
| U14 | **支付观察 POC 的真实 Doris 结果能否复现** | 无脚本、需真实 Doris | F5 建立可复现脚本后验证 |

### 20.2 审计操作限制遵守声明

| 限制 | 遵守情况 | 说明 |
|---|---|---|
| 不修改 Java 源码 | ✅ | 零修改 |
| 不修改配置文件 | ✅ | 零修改 |
| 不修改 Compose / Dockerfile | ✅ | 零修改 |
| 不修改 `.run` 配置 | ✅ | 零修改 |
| 不修改文档 | ✅ | **仅新增本报告一个文件**（任务明确授权） |
| 不删除 POC/Mock/Fixture | ✅ | 零删除 |
| 不修改数据库结构或数据 | ✅ | 未连接数据库（尝试连接被安全策略拒绝，已改记为"待验证"） |
| 不连接生产数据库 | ✅ | 未连接任何数据库 |
| 不启动/停止/删除/重建容器 | ✅ | 仅 `docker ps` / `docker inspect` 只读查询 |
| 不删除/清理 Docker Volume | ✅ | 零操作 |
| 不执行 `git reset/clean/stash/checkout/rebase` | ✅ | 仅 `status` / `log` / `ls-files` / `grep` / `check-ignore` / `show --stat` |
| 不提交或推送 | ✅ | 零提交、零推送 |
| 不输出真实密码/Token/私钥 | ✅ | 密钥文件只核对字节数；`.env` 输出前 `sed` 掩码；`identity_api_keys.yaml` 的 `secret-hash` 已脱敏 |
| 不启动新 E2E / 不修改运行环境 | ✅ | 零操作 |
| 保护未提交本地改动 | ✅ | 实测无未提交改动；被忽略的 `.env`/`secrets/`/`target/`/`.idea/` 全部未触碰 |

**另有三类操作被环境安全策略主动拦截，进一步保证了只读性**：

1. `./mvnw -B -ntp -DskipTests compile` — 被拒（"审计说明严格禁止构建或修改工程状态"）。
2. 使用 `secrets/` 中的密码连接 MySQL 查询 `flyway_schema_history` — 被拒（"读取原始数据库密码并连接数据库违反只读约束和密钥安全规则"）。
3. `docker exec ... mysqladmin ping` 复现 healthcheck — 被拒（"禁止运行、启动或检查活动 Docker 容器"）。

**这三项全部改为"待验证"记录，未尝试绕过。**

### 20.3 风险声明

1. **本报告基于 `67ba644` 的静态阅读。** 若工作区后续被修改，结论需重新核验。
2. **"当前 CI 为红"是确定性结论，不是时点结论。** HEAD `67ba644` 与 `2aa516e` 两次运行在同一位置以同一错误码失败（`INGESTION_SOURCE_ROUTE_INVALID: cie2e: pipelineId must be a canonical UUID`），根因已定位（见 §11.3）。任何"链路已通过"的引用都必须指明具体 Run ID 与提交。
3. **105 个测试 errors 不代表代码缺陷。** 根因是本地 `./mvnw verify` 缺少正确数据库凭据（`Access denied for user '*_app'@'172.18.0.1'`）。**不得据此判断测试质量。**
4. **Doris 链路结论可信度最低。** 唯一证据是本地人工验证 + 硬编码私有 IP 的测试类，且已验证版本（`doris-4.0.7-rc02`）与仓库镜像（`4.1.5`）不一致。
5. **未在 Windows 或 Ubuntu 宿主机上做任何实测。** 本报告对这两个平台的结论全部是静态分析，**不构成验证结论**。
6. **P0-01 的迁移存在"CI 全链路真空期"风险。** 现有 CI 的 8 个 E2E 步骤全部依赖容器编排；移除应用容器后这些步骤会失效。若先删后建，将出现一段时间无任何自动化链路验证——**这是 F2/F3 最大的实施风险**。
7. **`compose.worker-target.override.yaml` 正在被当前运行环境使用**，且钉死了具体 task/attempt ID。任何 Compose 改动都必须考虑这个活跃会话；审计期间未触碰。
8. **本报告不构成任何架构决策。** §17 的阶段划分与 §7.3/§13.5 的建议均为**提议**，需评审确认后才能进入权威文档。
9. **完成度评分（37.75/100）含主观权重。** 权重建议值可调整；分项依据均为实测，但加权方式需团队确认。

---

## 附录 A：审计覆盖的文件清单

### 构建与工程
`pom.xml`、`platform-bom/pom.xml`、`platform-contracts/pom.xml`、`platform-common-core/pom.xml`、`platform-observability-starter/pom.xml`、`services/*/pom.xml`（9）、`integration-tests/pom.xml`、`.mvn/wrapper/maven-wrapper.properties`、`mvnw`、`mvnw.cmd`、`.gitignore`、`AGENTS.md`、`README.md`

### 配置
`services/*/src/main/resources/application*.yml`（19 个）、`services/*/src/test/resources/application-test.yml`（6 个）、`.run/*`（13 个）、`deploy/compose/.env`（键名）、`deploy/compose/.env.example`、`deploy/environments/.env.{local,local.example,dev.example}`、`.idea/misc.xml`

### 部署
`deploy/compose/compose.infrastructure.yaml`、`compose.yaml`、`compose.doris-poc.yaml`、`compose.doris-poc.override.yaml`、`compose.local.override.yaml`、`compose.worker-target.override.yaml`、`deploy/docker/Dockerfile.service`、`deploy/compose/create-local-secrets.sh`、`initialize-local-nacos-auth.sh`、`mysql/init/01-create-databases.sh`、`mysql/upgrade/*.sh`（4）、`deploy/poc/*`（3）、`deploy/compose/doris/*.sql`（2）

### 迁移
29 个 Flyway 迁移（PM 12 / task-control 7 / worker-runtime 6 / ingestion 2 / pipeline 1 / data-service 1）

### 关键源码
`CorrelationIdFilter`、`PlatformObservabilityAutoConfiguration`、`CallerAuthenticationFilter`、`CallerAuthenticationClient`、`GatewayErrorController`、`ApiKeyAuthenticationService`、`ApiKeyCredentialRepository`、`InternalAuthenticationController`、`IngestionEventController`、`IngestionEventService`、`BusinessEventType`、`IngestionOutboxPublisher`、`PipelineDefinitionController`、`WriteIntentService`、`DatasetPublicationService`、`PublishedPointerRepository`、`ValidationRunExecutionCoordinator`、`ManifestRegistrationService`、`DorisPhysicalOutputVerifier`、`DorisPhysicalLocators`、`OutputManifestParser`、`LocalFileOutputManifestStore`、`TaskExecutionService`、`TaskExecutionInboxService`、`TaskExecutionConsumerRetryService`、`ExecutionRequestOutboxPublisher`、`WorkerExecutionClaimRepository`、`WorkerExecutionRunner`、`WorkerExecutionPollingLoop`、`WorkerExecutorRegistry`、`WorkerExecutor`、`MockWorkerExecutor`、`OrderWorkerExecutor`、`PaymentObservationExecutor`、`WorkerOutputTypeRegistry`、`DorisWorkerOutputWriterAdapter`、`LocalWorkerOutputWriter`、`LocalWorkerManifestWriter`、`QueryPlanner`、`QueryExecutionService`、`QueryExecutionDeadline`、`PhysicalReaderRegistry`、`PhysicalReader`、`MockPhysicalReader`、`LocalFilePhysicalReader`、`DorisPhysicalReader`、`DorisOdsOrderPhysicalReader`、`DorisOdsPaymentPhysicalReader`、`StorageProfileProperties`、`DatasetCatalog`、`BusinessDatasetDefinition`、`BusinessDatasets`、`DatasetReadContractBootstrapConfiguration`、`QueryDefinitionBootstrapConfiguration`、`DorisWorkerOutputConfiguration`、`DatasetCatalogConfiguration`（PM + DS）

### 测试
180 个 `*Test.java`、66 个 `*IntegrationTest.java`、180 个 surefire 报告（聚合统计）

### CI
`.github/workflows/ci.yml`（全文 928 行）；`gh run list` / `gh run view --log-failed`

### 文档
`docs/README.md`、`docs/architecture/*.md`（11）、`docs/decisions/*.md`（9）、`docs/development/*.md`（4）、`docs/integration/*.md`（3）、`docs/investigation/b0-01-*.md`、`docs/investigation/s5-01-*.md`、`docs/investigation/doris-adapter/03-*.md`

### 只读运行态探测
`docker ps -a`、`docker volume ls`、`docker inspect`（worker-runtime 环境变量**名**、mysql health 状态、compose project config_files）、`java -version`、`./mvnw -v`、`gh run list`、`gh run view`

---

## 附录 B：问题编号索引

| 编号 | 标题 | 级别 |
|---|---|---|
| P0-01 | 九个应用服务全部容器化，Compose 混合基础设施与应用 | P0 |
| P0-02 | 干净环境无法启动基础设施（Compose 变量缺失 + 密钥生成脚本不完整） | P0 |
| P1-01 | `application.yml` 中两处容器 DNS 默认值 | P1 |
| P1-02 | `/var/lib/data-platform/worker-output` 三处默认路径不可跨平台 | P1 |
| P1-03 | `application-local.yml` 硬编码特定开发者的局域网 IP | P1 |
| P1-04 | 零 Windows 支持路径 | P1 |
| P1-05 | 当前分支无绿色 CI 基线 | P1 |
| P1-06 | Doris E2E 零 CI 覆盖，21 个测试类硬编码私有 IP | P1 |
| P1-07 | 7/9 服务无环境 Profile 隔离 | P1 |
| P1-08 | MySQL healthcheck 假阳性 | P1 |
| P1-09 | AGENTS.md / README 仍声明"首期容器化部署" | P1 |
| P1-10 | Scheduler 为空壳，XXL-JOB 与 Redis 零实现 | P1 |
| P1-11 | 零宿主机生命周期脚本 | P1 |
| P1-12 | Doris Schema 无法从仓库重建 | P1 |
| P2-01 | Correlation ID 写入 MDC 但日志不显示 | P2 |
| P2-02 | `MockPhysicalReader` 是生产代码但命名为 Mock | P2 |
| P2-03 | `PaymentObservationExecutor` 默认启用 | P2 |
| P2-04 | 无 `.dockerignore`，`COPY . .` 包含 target/.git/.idea | P2 |
| P2-05 | 业务扩展仍需改 2 处平台代码 | P2 |
| P2-06 | PM Flyway 版本缺口 V3/V4 | P2 |
| P2-07 | 无静态检查 / 依赖安全扫描 / 覆盖率 | P2 |
| P2-08 | IDEA 指南已过期 | P2 |
| P2-09 | `compose.worker-target.override.yaml` 头写 "Do not commit" 但已提交且在用 | P2 |
| P2-10 | 健康检查只反映 JDBC | P2 |
| P2-11 | 数据库账号为 `ALL PRIVILEGES` | P2 |
| P2-12 | 文档索引不完整 | P2 |
| P2-13 | 无新开发者快速上手文档 | P2 |
| P2-14 | CI shell 注入的配置与 Java 校验规则无共享契约 | P2 |
| P3-01 | `integration-tests` 模块为空 pom | P3 |
| P3-02 | 3 个 bash 入口脚本提交为 mode 100644 | P3 |
| P3-03 | 仓库根存在一次性 jar 反编译残留 | P3 |
| P3-04 | `platform-contracts/platform-contracts/target/` 嵌套残留目录 | P3 |
| P3-05 | 无覆盖率门禁与基线 | P3 |
| P3-06 | Compose secret 文件 chmod 444 | P3 |

**统计：P0 = 2，P1 = 12，P2 = 14，P3 = 6，合计 34。**
