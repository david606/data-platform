# 02 MySQL 数据库基线核验

- 文档类型：调查记录。不是架构权威文档，不能覆盖 `docs/architecture/`、`docs/development/` 或 `docs/integration/`。
- 调查对象：本仓库 `feat/meituan-waimai-e2e`，HEAD `9697732b7f0512c074054f0ec6d44d45adc83a75`（`9697732`）。工作区在调查开始时干净。
- 调查时间：2026-12-07。范围是 U04 Ingestion、U07 Task Control、U08 Worker Runtime 的 MySQL 依赖、配置、持久化代码、脚本、Compose 与测试。顺带核对了全仓 POM，确认其他模块也没有数据库依赖。
- 与本目录旧系统证据的关系：本文件不是 [PE-02](02-production-deployment-topology.md)，也不是 [PE-12](12-mysql-production-data-inventory.md)。旧系统 `trade_flow` 的库表不能当作 V2 已有表。
- 本次动作：只读查看源码、POM、配置、Compose，并离线执行一次过滤后的 `dependency:tree`。没有改 Java/POM/Compose，没有执行 SQL，没有连接数据库，没有启动或停止容器，没有改 Nacos。
- 维护：落地数据库依赖、迁移脚本或 Compose MySQL 后，应更新本记录中的状态。本文件不进入日常开发上下文。`docs/README.md` 与本目录 `README.md`、`manifest.md` 本次未改。

## 状态词

| 状态 | 含义 |
|---|---|
| VERIFIED | 本次直接核对了当前仓库文件或本次离线依赖解析 |
| PARTIALLY_VERIFIED | 看到了一部分，关键缺口还在 |
| INFERRED | 只来自设计文档或历史记录，本次没有在当前代码或运行实例上核对 |
| NOT_FOUND | 本次范围内没找到 |
| BLOCKED | 权限或调查限制使该项不能查 |
| NOT_APPLICABLE | 当前工程没有这项对象 |

设计文档中的目标、接口和空壳不能单独标成已实现。

## 1. 核验结论摘要

当前工程不具备 MySQL 持久化基础。

`feat/meituan-waimai-e2e` 上的 U04、U07、U08 仍是可启动骨架：每个服务只有启动类、一份 `application.yml` 和一个关闭 Nacos Discovery 的上下文测试。三个服务以及 `integration-tests` 的解析依赖树中没有 MySQL 驱动、Spring JDBC、Spring Data JDBC、MyBatis、JPA/Hibernate、HikariCP、Flyway、Liquibase、Testcontainers 或 H2。仓库中没有 `spring.datasource`、JDBC URL、`.sql`、Flyway/Liquibase 迁移或 MySQL Compose 服务。

`platform-bom` 通过导入 `spring-boot-dependencies:4.0.0` 管理了上述多数构件的版本。版本被管理不等于依赖已被声明，也不等于功能已实现。

应用架构 V1.0 已写明接入记录、任务状态和执行尝试的所有权，以及首期可共用一个 MySQL 实例、按服务划分 Schema 或表命名空间。这些是设计约束，本仓库还没有对应的表、Repository 或事务实现。美团接入说明里的“原始请求先持久化再 ACK”同样尚未落地。

## 2. Maven 依赖清单

版本基线以当前 POM 为准：Java 21，Spring Boot `4.0.0`，Spring Cloud `2025.1.0`，Spring Cloud Alibaba `2025.1.0.0`。根 POM 的 parent 是 `spring-boot-starter-parent:4.0.0`。`platform-bom` 再导入 `spring-boot-dependencies:4.0.0`、`spring-cloud-dependencies:2025.1.0` 和 `spring-cloud-alibaba-dependencies:2025.1.0.0`。

本次命令：

```text
./mvnw -B -ntp -o -pl services/ingestion,services/task-control,services/worker-runtime,integration-tests -am dependency:tree -Dincludes=com.mysql,org.mariadb,org.springframework:spring-jdbc,org.springframework.boot:spring-boot-starter-jdbc,org.springframework.boot:spring-boot-starter-data-jdbc,org.springframework.boot:spring-boot-starter-data-jpa,org.springframework.data:spring-data-jdbc,org.mybatis,com.baomidou,org.hibernate.orm,org.hibernate,com.zaxxer,org.flywaydb,org.liquibase,org.testcontainers,com.h2database
```

2026-12-07 11:47:41 +0800 结束，BUILD SUCCESS。八个参与模块的过滤树都为空。空树表示这些坐标既不是直接依赖，也不是传递依赖，测试范围同样没有。

本地 `services/*/target` 里 2026-12-04 的 Surefire 报告使用的是 Spring Boot 4.2.0，且 classpath 中没有 Nacos。那份构建产物与当前 HEAD 的 POM 不一致，不作为本次依赖结论。

### 2.1 已声明的直接依赖

U04 `services/ingestion/pom.xml`、U07 `services/task-control/pom.xml`、U08 `services/worker-runtime/pom.xml` 的直接依赖相同：

| 坐标 | 范围 | 版本来源 |
|---|---|---|
| `com.alibaba.cloud:spring-cloud-starter-alibaba-nacos-discovery` | compile | Spring Cloud Alibaba BOM `2025.1.0.0` |
| `com.mtx.dataplatform:platform-contracts` | compile | `platform-bom` 的 `1.0.0-SNAPSHOT` |
| `com.mtx.dataplatform:platform-common-core` | compile | 同上 |
| `com.mtx.dataplatform:platform-observability-starter` | compile | 同上 |
| `org.springframework.boot:spring-boot-starter-webmvc` | compile | Spring Boot BOM `4.0.0` |
| `org.springframework.boot:spring-boot-starter-actuator` | compile | Spring Boot BOM `4.0.0` |
| `org.springframework.boot:spring-boot-starter-test` | test | Spring Boot BOM `4.0.0` |

`integration-tests/pom.xml` 只有 parent 和 `packaging=pom`，没有依赖，也没有测试源码。

根 POM 与 `platform-bom` 都没有数据库坐标。`platform-common-core` 没有依赖。`platform-contracts` 没有依赖。`platform-observability-starter` 只依赖 `platform-common-core` 和 `spring-boot-starter-webmvc`。其余六个应用模块的直接依赖与上面三个服务相同，同样没有数据库坐标。

Nacos Discovery Starter `2025.1.0.0` 的直接依赖包含 `nacos-client:3.1.1`。该 client POM 及其 `nacos-client-basic:3.1.1` POM 中没有 MySQL、JDBC 或连接池坐标。过滤后的依赖树与这一阅读结果一致。

### 2.2 数据库相关构件

| 构件 | 声明 | 传递引入 | 实际使用 | 仅测试依赖 | 版本管理位置 |
|---|---|---|---|---|---|
| MySQL JDBC `com.mysql:mysql-connector-j` | 无 | 无 | 无 Java 引用 | 无 | `spring-boot-dependencies:4.0.0` 管理 `9.5.0` |
| Spring JDBC `spring-boot-starter-jdbc` / `spring-jdbc` | 无 | 无 | 无 | 无 | starter 版本 `4.0.0`；`spring-jdbc` 由 Spring Framework BOM `7.0.1` 管理 |
| Spring Data JDBC `spring-boot-starter-data-jdbc` / `spring-data-jdbc` | 无 | 无 | 无 | 无 | starter `4.0.0`；`spring-data-jdbc:4.0.0` 由 `spring-data-bom:2025.1.0` 管理 |
| MyBatis / MyBatis-Plus | 无 | 无 | 无 | 无 | 当前 Spring Boot BOM 与 `platform-bom` 都没有这两项 |
| JPA / Hibernate `spring-boot-starter-data-jpa` / `hibernate-core` | 无 | 无 | 无 | 无 | starter `4.0.0`；`hibernate-core` `7.1.8.Final` |
| HikariCP | 无单独声明 | 无 | 无 | 无 | `7.0.2`。只有声明 JDBC starter 后才会进入 classpath |
| Flyway `flyway-core` / `flyway-mysql` | 无 | 无 | 无迁移调用 | 无 | `flyway.version` `11.14.1`；BOM 中另有 `flyway-mysql` |
| Liquibase `liquibase-core` | 无 | 无 | 无 | 无 | `5.0.1` |
| Testcontainers MySQL | 无 | 无 | 无测试代码 | 无 | `testcontainers.version` `2.0.2`，BOM 含 `testcontainers-mysql` |
| H2 | 无 | 无，包括 test scope | 无 | 无 | `2.4.240` |

`spring-boot-starter-test` 已声明且只在测试范围。它的存在不带来 H2、Testcontainers 或 JDBC。

## 3. 数据库配置清单

三个服务各有一份 `src/main/resources/application.yml`。全仓没有 `application.yaml`、`application-*.yml`、`bootstrap.yml`、`bootstrap.yaml` 或其他 profile 文件。

三份文件的数据库相关项均为空。实际内容是应用名、Nacos Discovery 和服务端口：

| 服务 | 文件 | 应用名 | 端口默认值 | 已有环境变量 |
|---|---|---|---|---|
| U04 | `services/ingestion/src/main/resources/application.yml` | `ingestion` | `SERVER_PORT` 默认 `8084` | `NACOS_DISCOVERY_ENABLED`、`NACOS_SERVER_ADDR`、`NACOS_NAMESPACE`、`NACOS_USERNAME`、`NACOS_PASSWORD` |
| U07 | `services/task-control/src/main/resources/application.yml` | `task-control` | 默认 `8087` | 同上 |
| U08 | `services/worker-runtime/src/main/resources/application.yml` | `worker-runtime` | 默认 `8088` | 同上 |

仓库内这些键的默认值：Discovery 开启，Nacos 地址 `127.0.0.1:8848`，namespace、username、password 为空。本文不记录任何已填凭据。全仓 Java、YAML 和 properties 中没有 `spring.datasource`、JDBC URL、驱动类名、Hikari、多数据源、`spring.config.import` 或 Nacos Config 注解。

配置覆盖关系目前只有两层：

1. 各服务 classpath 上的单份 `application.yml`。
2. Compose 覆盖 Nacos 地址为 `nacos:8848`，并传入 `JAVA_TOOL_OPTIONS` 与同一组 `NACOS_*`。见 `deploy/compose/compose.yaml` 的 `x-app-defaults`。

没有数据源配置可被 profile、Nacos Config 或 Compose 覆盖。`docs/development/02-engineering-skeleton.md` 写明首期只接入 Discovery，不引入 Nacos Config。当前代码与该记录一致。

`deploy/compose/.env.example` 只有 Nacos 认证和 namespace 键，密码键为空。其中没有数据库名、数据库用户或 JDBC URL。`deploy/docker/Dockerfile.service` 只打包服务 JAR，没有数据库环境变量。

## 4. U04 / U07 / U08 持久化现状

三个服务的源码树都只有启动类。没有 `api`、`application`、`domain`、`infrastructure` 包，没有实体、Repository、Mapper、DAO、事务管理器或测试替身。

`platform-contracts` 的 `PlatformEventEnvelope` 是跨服务事件信封，包含 `eventId` 和 `schemaVersion`。它不是表映射，也没有被三个服务引用。

### 4.1 U04 Ingestion

| 检查项 | 状态 | 证据 |
|---|---|---|
| 原始报文实体或模型 | NOT_FOUND | 仅有 `services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/Application.java` |
| 接收记录 | NOT_FOUND | 同上，无其他生产代码 |
| Outbox | NOT_FOUND | 全仓 Java 无 Outbox 类型 |
| Repository / Mapper / DAO | NOT_FOUND | 无对应类型或 Spring Data 注解 |
| 事务边界 | NOT_FOUND | 无 `@Transactional`、事务管理器或 JDBC 调用 |
| 幂等约束 | NOT_FOUND | 无唯一键、幂等存储或重复请求处理代码 |

`docs/integration/meituan-waimai-ingestion.md` 第 5、7 节要求先持久化原始 body、签名结果和幂等身份，再返回 ACK。这是接入规则，当前模块没有实现。

架构所有权见 `docs/architecture/02-application-architecture.md`：S05 拥有接入记录、原始消息接收状态和接入幂等键；可靠发布可采用 MySQL Inbox/Outbox 或等效实现。该节是设计，不是已交付实现。

### 4.2 U07 Task Control

| 检查项 | 状态 | 证据 |
|---|---|---|
| 任务实例持久化 | NOT_FOUND | 仅有 `services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/Application.java` |
| 任务状态管理 | NOT_FOUND | 无状态机、状态字段或状态更新代码 |
| 任务 Outbox | NOT_FOUND | 无 Outbox 类型或发布表 |
| 任务唯一性约束 | NOT_FOUND | 无表、唯一索引或去重代码 |
| 事务边界 | NOT_FOUND | 无事务代码 |

架构 S08 的所有权是任务实例及其生命周期状态。Worker 可以持有执行尝试，全局任务状态只能由 Task Control 决定。这一边界尚未有持久化代码。

### 4.3 U08 Worker Runtime

| 检查项 | 状态 | 证据 |
|---|---|---|
| 执行记录持久化 | NOT_FOUND | 仅有 `services/worker-runtime/src/main/java/com/mtx/dataplatform/workerruntime/Application.java` |
| 重复命令处理 | NOT_FOUND | 无命令消费、去重键或幂等判断 |
| 执行结果持久化 | NOT_FOUND | 无结果模型或写入代码 |
| 事务边界 | NOT_FOUND | 无事务代码 |

架构 S09 的所有权是执行尝试、局部运行结果和执行指标。当前没有这些对象的代码。

## 5. 数据库表与迁移清单

全仓没有 `.sql` 文件，没有 `db/migration`、`changelog` 或初始化脚本目录。因此：

| 对象 | 状态 |
|---|---|
| 数据库名 | NOT_FOUND |
| 表名、字段、类型 | NOT_FOUND |
| 主键、唯一约束、索引 | NOT_FOUND |
| Flyway 版本 | NOT_APPLICABLE，迁移工具和脚本都不存在 |
| Liquibase changelog | NOT_FOUND |
| 重复或冲突的表定义 | NOT_APPLICABLE，没有表定义可比对 |

旧系统调查里的 `trade_flow`、`trade_analytics`、`trade_query` 属于另一份生产证据，不是本仓库脚本，也不能列入 V2 已有表。

## 6. 本地 Compose 数据库环境

证据文件：`deploy/compose/compose.yaml`。本次没有执行 `docker compose`，也没有查询本机 Docker daemon。结论只覆盖仓库里的编排定义。

| 检查项 | 状态 | 证据 |
|---|---|---|
| MySQL 服务 | NOT_FOUND | `services` 下只有 Nacos 和九个应用 |
| MySQL 镜像与版本 | NOT_FOUND | 无 MySQL image |
| MySQL 数据卷 | NOT_FOUND | `volumes` 只有 `nacos-data` |
| MySQL 健康检查 | NOT_FOUND | 编排中没有任何 `healthcheck` |
| 初始化脚本挂载 | NOT_FOUND | 无 SQL 挂载 |
| 数据库和用户环境变量 | NOT_FOUND | 应用环境只有 `JAVA_TOOL_OPTIONS` 和 `NACOS_*` |
| U04 / U07 / U08 的数据库连接 | NOT_FOUND | 三服务使用 `x-app-defaults`，`depends_on` 只有 `nacos` |
| 网络 | VERIFIED | 网络 `platform`，driver `bridge`。这不是数据库网络隔离 |

Nacos 使用镜像 `nacos/nacos-server:v2.5.1`，`MODE=standalone`，数据卷 `/home/nacos/data`。编排没有把 MySQL 主机、库名或账号传给 Nacos。Nacos 进程实际使用的嵌入式存储本次没有观察，状态保持为未在运行实例上核对。

`docs/architecture/03-deployment-architecture.md` 与 `docs/development/02-engineering-skeleton.md` 已记录 MySQL 尚未进入 Compose。本次文件核对与该记录一致。

## 7. 测试覆盖情况

| 测试 | 代码是否存在 | 本次是否执行 | 是否覆盖持久化 |
|---|---|---|---|
| U04 `ApplicationContextTest` | 存在。`@SpringBootTest`，只关闭 Nacos Discovery，测试方法为空 | 本次未执行 | 否 |
| U07 `ApplicationContextTest` | 同上 | 本次未执行 | 否 |
| U08 `ApplicationContextTest` | 同上 | 本次未执行 | 否 |
| Repository 测试 | NOT_FOUND | 未执行 | 否 |
| MySQL 集成测试 | NOT_FOUND。`integration-tests` 无源码 | 未执行 | 否 |
| Testcontainers | NOT_FOUND | 未执行 | 否 |
| H2 或其他替代库 | NOT_FOUND | 未执行 | 否 |
| 事务回滚、唯一约束、并发幂等 | NOT_FOUND | 未执行 | 否 |

因此，MySQL 真实集成测试不存在，也不存在“已执行成功”的结果。

当前 `.github/workflows/ci.yml` 的触发分支是 `main` 和 `feat/08-04c-http-client-adr`，不包含 `feat/meituan-waimai-e2e`。该 workflow 会做 `clean verify` 和 Compose 健康检查，其中没有数据库断言。本次没有查询 GitHub Actions，不能把历史 CI 写成这个 SHA 的数据库验收。

`docs/development/02-engineering-skeleton.md` 记录过更早阶段的上下文测试和 Nacos 健康检查通过。那些记录证明的是骨架能启动，不是持久化测试。本地 2026-12-04 的 Surefire 文本显示三个上下文测试当时为 1 通过、0 失败，但 classpath 属于 Spring Boot 4.2.0，不能代表当前 HEAD。

## 8. 差距清单

| 编号 | 问题 | 状态 | 说明 |
|---|---|---|---|
| G1 | 三个服务已具备可运行的 MySQL 持久化 | NOT_FOUND | 无驱动、无配置、无代码、无表 |
| G2 | MySQL 驱动与 JDBC 栈已声明并进入 classpath | NOT_FOUND | 版本仅存在于导入的 Spring Boot BOM |
| G3 | MyBatis 或 JPA 已实现持久化 | NOT_FOUND | 坐标未被 BOM 管理或未被声明；无映射代码 |
| G4 | Flyway 或 Liquibase 已管理 schema | NOT_FOUND | 工具未声明，仓库无迁移 |
| G5 | `spring.datasource` 与连接池已配置 | NOT_FOUND | 三服务及全仓应用配置都没有 |
| G6 | Nacos 向三个服务下发数据源 | NOT_FOUND | 只有 Discovery，无 Config |
| G7 | U04 原始报文、接收记录、Outbox、幂等约束 | NOT_FOUND | 设计文档有要求，代码没有 |
| G8 | U07 任务实例、状态、Outbox、唯一性 | NOT_FOUND | 同上 |
| G9 | U08 执行记录、重复命令处理、执行结果 | NOT_FOUND | 同上 |
| G10 | 服务内事务边界已存在 | NOT_FOUND | 无事务代码；架构禁止跨服务共享事务 |
| G11 | V2 库表脚本已存在且无冲突 | NOT_FOUND | 没有脚本，冲突比对不适用 |
| G12 | Compose 已提供 MySQL、卷、健康检查和初始化 | NOT_FOUND | 只编排了 Nacos 与九个应用 |
| G13 | 三个服务已连接该 MySQL | NOT_FOUND | 无 URL，依赖关系只有 Nacos |
| G14 | 本机 Docker 上是否另有 MySQL 容器 | BLOCKED | 本次按限制未查询 Docker daemon |
| G15 | MySQL 集成测试已执行成功 | NOT_FOUND | 测试代码不存在；本次未跑测试 |
| G16 | 上下文加载测试覆盖了数据库 | NOT_FOUND | 现有测试只加载 Spring 上下文 |
| G17 | 首期共用一个 MySQL 实例 | INFERRED | 应用架构 V1.0 写了该原则；仓库还没有实例 |
| G18 | 按服务划分 Schema、账号和迁移责任的具体方案 | INFERRED | 架构写明原则，并标明具体方案待确定 |
| G19 | 旧生产库表可直接作为 V2 基线 | NOT_APPLICABLE | PE-12 是旧系统证据，本仓库没有对应 DDL |

## 9. 下一步实施建议

以下是建议，不是本次决策，也没有在本调查中实施。物理库名、账号和表字段仍需在数据设计中确定后再改代码。

1. 需要新增 MySQL 依赖。三个服务在真正落库时应显式声明 `spring-boot-starter-jdbc` 与 `mysql-connector-j`。版本继续交给已经导入的 Spring Boot BOM，不在各模块手写版本。HikariCP 会随 JDBC starter 进入 classpath，不必单独声明。当前仓库没有 MyBatis 或 JPA 代码，也没有已批准的 ORM 决策；在出现真实映射需求前，不要同时引入 MyBatis、MyBatis-Plus 和 Hibernate。
2. 需要引入一种迁移工具。架构要求每个服务维护自己的迁移脚本，而仓库现在没有任何脚本。建议使用 Flyway，并带上 BOM 中已管理的 MySQL 模块；三个服务各自保存迁移历史。Liquibase 与 Flyway 二选一即可。
3. 需要统一配置方式，同时保持数据源分属各服务。统一的是键名和环境变量注入方式，例如各服务自己的 URL、用户名和密码都从环境变量读取，仓库只保留不含真实口令的示例。不要把三个服务的连接放进 `platform-common-core`，也不要在这一步引入 Nacos Config；当前基线明确只使用 Discovery。
4. U04、U07、U08 首期可以共用一个 MySQL 实例。这与应用架构 V1.0 的部署原则一致，适合本地 Compose 先增加一个独立 MySQL 服务、持久化卷和健康检查。共用实例不表示可以共用表或共用事务。
5. 三个服务应使用独立 Schema，并配套独立账号和各自的 Flyway 历史。架构允许“独立 Schema”或“至少独立表命名空间、账号和迁移责任”，具体命名仍待数据设计确定。独立 Schema 能把所有权和迁移失败隔离开，符合现有边界。
6. 表的责任按已有所有权划分，此阶段只建议责任，不建议抄写旧库 DDL：
   - U04 负责原始报文体、接收记录、接入幂等键和接入 Outbox。订单、支付、退款的标准事实不属于 Ingestion。
   - U07 负责任务实例、权威状态、租约和任务命令 Outbox。任务是否创建、是否重试、是否完成，只由这里决定。
   - U08 负责执行尝试和本服务写出的执行结果。重复命令在这里去重。Worker 不写 Task Control 的状态表。
7. 需要重点设计的事务都在单个服务内部：
   - U04：同一次本地事务写入原始报文、接收记录、幂等键和 Outbox；成功后再 ACK。Kafka 发送失败必须仍能从 Outbox 恢复。重复回调命中唯一约束时返回已接收结果，不再插入第二份记录。
   - U07：创建任务、唯一业务键和待发布命令放在同一本地事务。状态迁移和租约更新使用本服务事务。迟到或重复结果要有明确的状态机规则。
   - U08：执行尝试按命令或尝试标识唯一插入；执行结果与尝试记录在本服务事务内提交。向 Task Control 报告结果走 REST 或事件，不加入对方数据库事务。
8. 测试应随表一起补：每个拥有表的服务用 Testcontainers MySQL 验证迁移、唯一约束、事务回滚和重复请求。`integration-tests` 现在是空模块，端到端验收再放到那里。不要用 H2 代替这些约束测试。
9. 旧系统 `trade_flow` 的表结构和生产 MySQL 8.0.45 只作为业务证据。V2 建表时单独设计，不整库复制旧 DDL。

## 证据定位

- 根 POM：`pom.xml`
- BOM：`platform-bom/pom.xml`
- 服务 POM：`services/ingestion/pom.xml`、`services/task-control/pom.xml`、`services/worker-runtime/pom.xml`
- 集成模块：`integration-tests/pom.xml`
- 配置：三个服务的 `src/main/resources/application.yml`
- 启动类与上下文测试：三个服务 `Application.java`、`ApplicationContextTest.java`
- 编排：`deploy/compose/compose.yaml`、`deploy/compose/.env.example`、`deploy/docker/Dockerfile.service`
- 设计约束：`docs/architecture/02-application-architecture.md` 第 3 节与第 5 节，`docs/architecture/03-deployment-architecture.md` 第 5、9 节，`docs/integration/meituan-waimai-ingestion.md` 第 5、7 节
- 已有骨架记录：`docs/development/02-engineering-skeleton.md` 第 3、7 节
