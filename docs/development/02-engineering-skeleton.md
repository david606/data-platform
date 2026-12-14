# 工程骨架初始化记录 V1.0

> 文档类型：工程实施记录（不是第二份工程结构设计）  
> 状态：08-02 初始代码骨架验收完成。08-03C 已在 PR #1 分支完成 Spring 技术基线调整与 Nacos Discovery 接入；对应 GitHub Actions 全量构建、容器启动、九服务健康检查、Nacos 注册和优雅注销均已通过。PR 尚未合并，生产 Nacos 接入仍未实施。  
> 权威依据：[工程结构与 Maven 模块设计 V1.0](01-engineering-structure.md)  
> 维护责任：工程负责人  
> 用途：记录首轮工程骨架实际创建范围、技术基线、验证状态和未完成事项。

## 1. 本轮交付

已在仓库根目录创建 Maven 聚合工程，包含：

- `platform-bom`：集中管理 Spring Boot 与内部模块依赖版本。
- `platform-contracts`：跨服务公开事件信封和 API 错误模型初始类型。
- `platform-common-core`：通用 CorrelationId 类型。
- `platform-observability-starter`：统一请求关联 ID Filter 自动配置。
- 九个应用模块：Gateway、Identity、Platform Management、Ingestion、Pipeline、Scheduler、Task Control、Worker Runtime、Data Service。
- `integration-tests`：后续跨服务集成测试聚合入口。
- `deploy/docker/Dockerfile.service`：按 Maven 模块参数构建独立应用镜像的通用 Dockerfile。
- `deploy/compose/compose.yaml`：九个应用与独立 Nacos Server 2.5.1 的开发启动编排；应用端口和 Nacos 8848 端口仅绑定到本机 loopback。
- `.github/workflows/ci.yml`：Java 21 环境下执行 Maven reactor `clean verify` 的 CI 工作流。构建命令已切换为 `./mvnw`。
- Apache Maven Wrapper（only-script）：`mvnw`、`mvnw.cmd`、`.mvn/wrapper/maven-wrapper.properties`。未提交 Wrapper JAR。

九个应用均有独立 Spring Boot 启动类、独立端口配置、Actuator health/info 端点和最小上下文测试。本记录不表示订单、支付、退款业务已经实现。

## 2. 当前技术基线

| 项目 | 当前选择 | 状态 |
|---|---|---|
| Java | 21 | 本地验收使用 Temurin 21.0.13.1；CI 仍由 `actions/setup-java` 安装 Temurin 21。机器默认 JDK 仍是 25，验收时通过 `JAVA_HOME` 指定 21 |
| Spring Boot | 4.0.0 | 08-03C 验收通过；PR #1 尚未合并 |
| Spring Cloud | 2025.1.0 | 由平台 BOM 统一管理；08-03C 验收通过 |
| Spring Cloud Alibaba | 2025.1.0.0 | 正式 GA 兼容线；08-03C 验收通过 |
| Nacos Client | 由 Spring Cloud Alibaba BOM 管理 | 不在服务 POM 中手工覆盖版本 |
| Nacos Server | 2.5.1 | 独立开发/集成测试实例；九服务注册与注销验收通过；生产 Namespace、账号和权限隔离待接入时核验 |
| Maven | 3.9.9 | Wrapper 与容器构建镜像均为 3.9.9。本机预装 Maven 是 3.9.6，不作为验收入口 |
| Web | Spring MVC | 九个应用的最小 HTTP 运行入口 |
| Health | Spring Boot Actuator | 暴露 health/info，启用 liveness/readiness probes |
| 请求关联 | `X-Correlation-Id` | Starter 自动生成/校验并写入 MDC |
| 容器 | Dockerfile + Compose | 九个镜像已构建，九个容器已启动并通过 Actuator 检查，检查后已 `down` |

版本选择依据：
- Spring Boot 4.2.0 的系统要求为 Java 17 或更高版本，Maven 3.6.3 或更高版本。
- 本工程暂选 Java 21，作为首期 LTS 运行基线；没有使用非 LTS 的最新 Java 版本。
- 版本升级需在统一 BOM 中进行，并由 CI 验证。

## 3. 边界与本轮不包含项

本轮创建的是应用骨架，不是完整业务平台：

1. 九个服务尚无真实业务用例、业务数据表和 Repository。
2. MySQL、Redis、Kafka、Doris 尚未加入 Compose；Nacos 2.5.1 已作为服务发现基础设施加入开发编排。
3. Kafka Topic、消息 Schema 细节、数据库迁移、Doris 表模型、任务状态机和订单/支付/退款处理尚未实现。
4. Gateway 尚未配置真实路由和认证策略。
5. Identity 尚未实现用户、组织、角色和权限业务。
6. Platform Management 的 Platform、Resource、Metadata 包级边界将在业务实现时继续落实。
7. Dockerfile 仍使用构建镜像自带的 `mvn`。镜像 `maven:3.9.9-eclipse-temurin-21` 内的 Maven 已核验为 3.9.9。该镜像没有 `unzip`，Wrapper 在缺少 `unzip` 时会改下载 `.tar.gz`，而 `distributionSha256Sum` 校验的是官方 `.zip`，直接把构建命令改成 `./mvnw` 会在校验和阶段失败。因此没有为了统一命令而安装额外软件包或放宽校验。
8. `EXPOSE 8080` 只是镜像元数据。容器内 Tomcat 实际监听 8081–8089，与 Compose 宿主机端口映射一致。
9. 生产部署、密钥管理、服务间认证、HA、容量和网络策略均不在本轮验收范围。

## 4. 验证状态

| 验证项 | 状态 | 说明 |
|---|---|---|
| GitHub 文件写入 | 已完成 | 文件已写入 main 并通过仓库树核验 |
| 九个应用模块目录与启动类 | 已完成（静态核验） | 已核对模块路径和启动类存在 |
| Maven Wrapper | 通过 | only-script 3.3.4，发行版 3.9.9，已配置并核验 SHA-256。`./mvnw -version` 退出码 0，输出 Maven 3.9.9 与 Java 21.0.13.1 |
| 根 POM / BOM 结构与全量构建 | 通过 | 重试后的 `./mvnw -B -ntp clean verify` 退出码 0，15/15 模块 SUCCESS |
| Java 编译与上下文测试 | 通过 | 同上一次全量构建，九个应用各 1 个上下文测试通过 |
| 九个应用独立构建 | 通过 | 每个模块 `./mvnw -B -ntp -pl <模块> -am clean package` 退出码均为 0，并生成预期可执行 JAR |
| Spring Boot 进程启动 | 通过 | 九个 JAR 以独立进程监听 8081–8089，均出现 `Started Application`，日志无 ERROR / Exception |
| Actuator HTTP 检查 | 通过 | 九个服务 × 三个端点，27/27 为 HTTP 200 且 JSON `status` 为 `UP` |
| Docker 镜像构建 | 通过 | `docker compose -f deploy/compose/compose.yaml build` 退出码 0，九个镜像均构建成功 |
| Compose 配置 | 通过 | `docker compose -f deploy/compose/compose.yaml config --quiet` 退出码 0 |
| Compose 容器运行 | 通过 | `up -d` 退出码 0。九个容器状态为 running，无重启；容器内端口与宿主机映射一致；27 个 Actuator 检查通过。随后 `down`（未使用 `-v`）退出码 0 |
| GitHub Actions CI（08-02） | 通过 | 提交 `d285fff` 的运行 [47359322120](https://github.com/david606/data-platform/actions/runs/47359322120) 结论为 success；该记录仅对应 08-02 骨架阶段，不代表 08-03C 集成验收。 |

**不得将静态文件存在描述为构建通过，也不得将配置存在描述为服务已经启动。**

## 5. Maven Wrapper

使用 `maven-wrapper-plugin:3.3.4` 生成 only-script Wrapper，固定参数 `-Dmaven=3.9.9 -Dtype=only-script`。

提交文件：

- `mvnw`（macOS/Linux 可执行）
- `mvnw.cmd`
- `.mvn/wrapper/maven-wrapper.properties`

未提交 `maven-wrapper.jar`。属性为：

```properties
wrapperVersion=3.3.4
distributionType=only-script
distributionUrl=https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.9/apache-maven-3.9.9-bin.zip
distributionSha256Sum=4ec3f26fb1a692473aea0235c300bd20f0f9fe741947c82c1234cefd76ac3a3c
```

校验和来源：从 Maven Central 下载 `apache-maven-3.9.9-bin.zip`，其 SHA-512 与 Central 发布的 `.sha512` 以及 Apache 官方 `downloads.apache.org` 上的 `.sha512` 一致，均为 `8beac8d11ef208f1e2a8df0682b9448a9a363d2ad13ca74af43705549e72e74c9378823bf689287801cbbfc2f6ea9596201d19ccacfdfb682ee8a2ff4c4418ba`。上表 SHA-256 是对这份已核对 zip 计算的结果。Central 没有提供该 zip 的 `.sha256` 文件。`./mvnw -version` 能启动，说明 Wrapper 也接受了该校验和。

`./mvnw -version` 实际输出：Apache Maven 3.9.9，Java 21.0.13.1，Eclipse Adoptium，退出码 0。

## 6. 08-02 运行验收记录

验收环境：macOS，Temurin 21.0.13.1，Docker Engine 29.8.0，Compose v5.5.1。验收开始时 Docker daemon 未运行，启动 Docker Desktop 后 `docker info` 成功。没有引入 MySQL、Redis、Kafka、Doris。

### 6.1 全量构建

第一次 `./mvnw -B -ntp clean verify` 退出码 1。`platform-contracts` 解析 `maven-filtering:3.5.0` 时出现 `Remote host terminated the handshake`，其余模块 SKIPPED。这是依赖下载失败，不是测试失败。

同命令重试退出码 0。15 个模块均为 SUCCESS：`platform-bom`、`data-platform`、`platform-contracts`、`platform-common-core`、`platform-observability-starter`、九个应用、`integration-tests`。九个应用上下文测试均为 Tests run: 1, Failures: 0, Errors: 0。

### 6.2 九个独立构建

命令形式：`./mvnw -B -ntp -pl <模块路径> -am clean package`。九次退出码均为 0。

| 模块 | JAR | 结果 |
|---|---|---|
| services/gateway | gateway-service-1.0.0-SNAPSHOT.jar | 存在，22,339,405 字节，Spring Boot 可执行 JAR |
| services/identity | identity-service-1.0.0-SNAPSHOT.jar | 存在，22,339,394 字节，Spring Boot 可执行 JAR |
| services/platform-management | platform-management-service-1.0.0-SNAPSHOT.jar | 存在，22,339,525 字节，Spring Boot 可执行 JAR |
| services/ingestion | ingestion-service-1.0.0-SNAPSHOT.jar | 存在，22,339,393 字节，Spring Boot 可执行 JAR |
| services/pipeline | pipeline-service-1.0.0-SNAPSHOT.jar | 存在，22,339,384 字节，Spring Boot 可执行 JAR |
| services/scheduler | scheduler-service-1.0.0-SNAPSHOT.jar | 存在，22,339,395 字节，Spring Boot 可执行 JAR |
| services/task-control | task-control-service-1.0.0-SNAPSHOT.jar | 存在，22,339,442 字节，Spring Boot 可执行 JAR |
| services/worker-runtime | worker-runtime-service-1.0.0-SNAPSHOT.jar | 存在，22,339,463 字节，Spring Boot 可执行 JAR |
| services/data-service | data-service-1.0.0-SNAPSHOT.jar | 存在，22,339,373 字节，Spring Boot 可执行 JAR |

每个 JAR 的 `Main-Class` 为 `org.springframework.boot.loader.launch.JarLauncher`，`Spring-Boot-Version` 为 4.2.0。文件名与 Dockerfile 的 `ARTIFACT_ID` 一致。`target` 中没有 `original-*.jar`。

### 6.3 进程启动与 27 次 HTTP 检查

启动前 8081–8089 均未被监听。使用 Temurin 21 依次启动九个 JAR。九个进程都打印 `Started Application`，日志没有 `ERROR`、`Exception` 或 `APPLICATION FAILED TO START`。

每个端点都直接请求 `127.0.0.1`，不经过本机 HTTP 代理。HTTP 200 且 JSON `status` 为 `UP` 记为通过。

| 服务 | 端口 | /actuator/health | /actuator/health/liveness | /actuator/health/readiness |
|---|---|---|---|---|
| gateway | 8081 | 200 UP | 200 UP | 200 UP |
| identity | 8082 | 200 UP | 200 UP | 200 UP |
| platform-management | 8083 | 200 UP | 200 UP | 200 UP |
| ingestion | 8084 | 200 UP | 200 UP | 200 UP |
| pipeline | 8085 | 200 UP | 200 UP | 200 UP |
| scheduler | 8086 | 200 UP | 200 UP | 200 UP |
| task-control | 8087 | 200 UP | 200 UP | 200 UP |
| worker-runtime | 8088 | 200 UP | 200 UP | 200 UP |
| data-service | 8089 | 200 UP | 200 UP | 200 UP |

27/27 通过。检查结束后进程已停止，九个端口已释放，没有残留应用进程。

### 6.4 Docker 与 Compose

`docker compose -f deploy/compose/compose.yaml config --quiet` 退出码 0。

`docker compose -f deploy/compose/compose.yaml build` 退出码 0。九个镜像均命名成功，镜像内 Maven `package` 均为 `BUILD SUCCESS`。构建命令仍是镜像内的 `mvn`，版本为 3.9.9。

`docker compose -f deploy/compose/compose.yaml up -d` 退出码 0。`docker compose ps` 显示九个容器均为 `Up` / `running`，退出码 0，没有重启。宿主机映射为 `127.0.0.1:8081–8089` 到容器同端口。日志确认 Tomcat 分别监听 8081、8082、8083、8084、8085、8086、8087、8088、8089。

容器运行期间再次请求 27 个 Actuator 端点，结果与进程检查相同：27/27 为 HTTP 200 且 `status` 为 `UP`。日志没有 `ERROR`、`Exception` 或启动失败。

`docker compose -f deploy/compose/compose.yaml down` 退出码 0。未使用 `-v`。容器和网络已删除，8081–8089 已释放。

## 7. 尚未通过或尚未执行

1. MySQL、Redis、Kafka、Doris 仍未纳入开发编排。
2. 订单、支付、退款业务闭环仍未实现。

08-02 的本地构建、进程、Compose 和本次 Wrapper CI 均已按实际结果通过。下一步才是补充开发基础设施，并开始首个业务闭环。


## 8. 08-03C Spring 基线与 Nacos Discovery 实施记录

本节记录 08-03C 的实施范围；它不覆盖或改写第 6 节的 08-02 历史验收结果。

### 8.1 目标基线

| 项目 | 目标值 |
|---|---|
| Java | 21 |
| Spring Boot | 4.0.0 |
| Spring Cloud | 2025.1.0 |
| Spring Cloud Alibaba | 2025.1.0.0 |
| Nacos Client | 由 Spring Cloud Alibaba BOM 管理 |
| Nacos Server | 2.5.1 |

### 8.2 实施边界

- 根工程和平台 BOM 统一管理 Spring Boot、Spring Cloud、Spring Cloud Alibaba 版本。
- 九个微服务均直接引入 spring-cloud-starter-alibaba-nacos-discovery，由 BOM 管理依赖版本。
- 九个服务保留各自现有 spring.application.name，作为 Nacos 服务名。
- Nacos 地址、Namespace、用户名和密码通过环境变量注入；代码和仓库不保存生产地址或真实凭据。
- 普通 Spring 上下文测试显式关闭 Discovery，避免单元测试依赖外部 Nacos；Compose 集成验收使用真实 Nacos 2.5.1 并验证注册、健康实例和优雅注销。
- 首期只接入 Discovery，不引入 Nacos Config 或 OpenFeign。
- Compose DNS 仅用于容器连接 Nacos Server，不作为服务间发现机制。
- 开发环境默认关闭 Nacos 认证并只绑定 loopback；需要验证认证时通过本地 .env 提供专用测试密钥和账号，禁止复用生产凭据。

### 8.3 验收状态

| 验收项 | 状态 | 证据/边界 |
|---|---|---|
| POM 与 BOM 版本调整 | 通过 | CI Maven 全量 Reactor `clean verify` 成功 |
| 九个服务 Discovery Starter | 通过 | 九个服务均完成镜像构建与启动 |
| 九个服务 Nacos 环境配置 | 通过 | 九服务在独立 Nacos 2.5.1 中注册为健康实例 |
| Nacos Server 2.5.1 Compose | 通过 | CI 容器环境启动并通过 readiness 检查 |
| 九服务健康检查 | 通过 | 九个服务 Actuator readiness 全部通过 |
| 九服务 Nacos 注册与实例健康 | 通过 | CI 查询 Nacos 实例列表并确认每个服务存在健康实例 |
| 优雅关闭与实例注销 | 通过 | 停止九个服务后，CI 确认每个服务的实例列表为空 |
| Nacos 认证边界 | CI 已验证 | Build #734 启用认证；未认证请求返回 403，有效 Token 请求成功，管理员初始化/登录通过 |
| 生产 Nacos 接入 | 未实施 | 需独立 Namespace、账号、权限和网络审批 |


## 9. 08-04 端到端最小 POC 与 Nacos 认证验收

本节只记录当前 CI 已实际验证的闭环，不代表生产部署或完整数据平台交付。

- **提交**：`1deeecc7f8b3d6208ea924dff7b561dcd65dc193`（修正 Nacos 2.5.1 Secret 环境变量注入）。
- **CI**：[Build #734](https://github.com/david606/data-platform/actions/runs/49198138005)，结论 `success`。
- **环境**：CI 临时 Compose 环境，MySQL、Kafka、Nacos 2.5.1 与平台应用；CI 显式开启 Nacos 认证，JWT Token、节点身份值和管理员密码均为临时生成值。
- **认证验收**：管理员初始化/登录成功；未认证请求返回 403；携带有效 Token 的请求成功；服务注册、健康实例检查和优雅注销通过。
- **执行闭环**：Task Control Outbox → Kafka → Worker Runtime → Worker Outbox → Kafka → Task Control Accepted Result；随后创建 Write Intent、注册 Worker Output Manifest、完成物理输出校验、提交 Publication 并验证 Published Pointer；Data Service 成功读取 Worker 实际输出的两条 CI 测试数据。
- **明确边界**：Worker 使用 CI Mock Executor；未接入真实 POS/外卖等业务数据源、Doris 或生产基础设施；不据此宣称生产 Secret 管理、生产认证授权或完整数据平台已交付。

本轮更新 README 与本记录，不新增文档；后续优先推进最小 POC 的真实组件适配与验收，不扩展无关功能。
