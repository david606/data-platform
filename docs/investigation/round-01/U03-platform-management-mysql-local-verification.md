# U03 Platform Management MySQL 本地验证记录

- **文档类型**：调查记录（非权威，默认不加载）
- **主题归属**：U03 Platform Management 独立 MySQL 接入的本地执行证据
- **维护责任**：本次验证执行记录；后续复验时更新本文件，不把结论写回架构权威文档
- **准入**：任务明确要求留下可追溯的执行证据。架构权威文档不能承载一次本地验证的通过、失败和未执行项。本记录不进入日常开发上下文。
- **验证日期**：2026-12-08
- **第一次验证结论**：**BLOCKED**。功能分支上的 U03 工程改动已核对，但本地缺少 `PLATFORM_MANAGEMENT_DB_PASSWORD`，且 Docker 守护进程未运行。数据库启动、升级、账号验证和 Maven 测试均未执行。第 1–9 节是这次验证的原文，后续续跑没有改写这些结论。
- **第二次续跑结论**：见第 10 节。前置条件满足后，MySQL、升级脚本、Schema、应用账号、权限隔离和 Maven 测试已实际执行。

## 1. 验证基本信息

| 项 | 结果 |
| --- | --- |
| 仓库 | david606/data-platform |
| 验证日期 | 2026-12-08 |
| 验证前分支 | `main` |
| 验证前提交 | `99e68b00c6d5eb38509660fdf8e0c38f3cd0f019` |
| 验证分支 | `architecture/data-write-publication-v1` |
| 验证提交 | `453c2df75fca50a3e05aa063152ec285581b5ee8` |
| 切换前工作区 | 干净，无未提交修改，无未跟踪文件 |
| 切换方式 | 本地无同名分支，执行 `git switch --track origin/architecture/data-write-publication-v1` |

未执行合并、推送、`git reset` 或 `git clean`。`main` 仍指向 `99e68b00c6d5eb38509660fdf8e0c38f3cd0f019`。

## 2. 分支检查

`git fetch origin` 后，远程分支 `origin/architecture/data-write-publication-v1` 存在。

`git rev-list --left-right --count main...origin/architecture/data-write-publication-v1` 的结果是 `0 81`：功能分支包含 `main` 的全部提交，并另有 81 个提交。没有把功能分支合并到 `main`。

指定的 12 个 U03 路径在 `main` 与功能分支之间均有差异，远程分支包含这些文件：

- `deploy/compose/compose.infrastructure.yaml`
- `deploy/compose/compose.yaml`
- `deploy/compose/mysql/init/01-create-databases.sh`
- `deploy/compose/mysql/upgrade/01-provision-platform-management.sh`
- `deploy/compose/.env.example`
- `services/platform-management/pom.xml`
- `services/platform-management/src/main/resources/application.yml`
- `.github/workflows/ci.yml`
- `docs/architecture/03-deployment-architecture.md`
- `docs/architecture/05-data-write-and-publication.md`
- `docs/architecture/06-dataset-publication-control-contract.md`
- `docs/decisions/ADR-0005-dataset-write-and-publication-protocol.md`

静态核对结果：

| 检查项 | 结论 | 证据 |
| --- | --- | --- |
| MySQL Compose 配置 | PASS | `mysql:8.0.46`，命名卷 `data-platform-mysql-data`，健康检查，init 与 upgrade 只读挂载 |
| 新卷初始化 | PASS | init 脚本创建 `platform_management_db` 和 `platform_management_app`，字符集 `utf8mb4` / `utf8mb4_0900_ai_ci` |
| 已有卷升级脚本 | PASS | 脚本存在，并挂载到容器内 `/opt/data-platform/mysql-upgrade/` |
| DataSource | PASS | JDBC 默认库为 `platform_management_db`，用户名 `platform_management_app`，密码只来自环境变量 |
| Flyway 依赖 | PASS | `spring-boot-starter-jdbc`、`mysql-connector-j`、`spring-boot-starter-flyway`、`flyway-mysql` 均在 `pom.xml` |
| CI 数据库检查 | PASS | CI 等待四个 Schema，并用 `platform_management_app` 执行 `SELECT 1`，随后执行一次 upgrade 脚本 |
| 架构文档一致性 | PASS | 部署文档 V1.2 描述独立 Schema、账号和显式 upgrade；ADR-0005 仍为 Proposed |
| 本地运行验证 | BLOCKED | 见第 3 节和第 4 节 |

升级脚本的可执行语句只有 `CREATE DATABASE IF NOT EXISTS`、`CREATE USER IF NOT EXISTS`、`ALTER USER` 和 `GRANT ALL PRIVILEGES ON platform_management_db.*`。脚本注释说明不会删除数据库、表、用户或数据卷；可执行语句中没有 `DROP DATABASE`、`DROP TABLE`、`TRUNCATE` 或 `DELETE`。授权范围是 `platform_management_db.*`。重复执行在静态上不会删除数据；`ALTER USER` 会把账号密码改成当前环境变量中的值。该幂等性没有在本地执行。

Platform Management 的 Compose 服务依赖 `mysql` 的 `service_healthy`。容器内 JDBC URL 指向 `jdbc:mysql://mysql:3306/platform_management_db`。用户名是 `platform_management_app`。密码使用 `${PLATFORM_MANAGEMENT_DB_PASSWORD:?...}`，Compose 文件和 `application.yml` 中没有硬编码生产密码。Hikari 显式设置了 `connection-timeout: 5000`，其余连接池参数使用框架默认值。运行时连接没有验证。

`services/platform-management` 下没有 Flyway migration 文件。这是本次允许的状态。没有创建 Dataset Publication Control 业务表。ADR-0005 保持 **Proposed（待评审批准）**。

## 3. 环境检查

| 项 | 结果 |
| --- | --- |
| Docker 客户端 | 29.8.0 |
| Docker Compose | v5.5.1 |
| Docker 守护进程 | **未运行**。连接 `unix:///Users/waynegao/.docker/run/docker.sock` 失败 |
| MySQL 镜像版本 | 配置文件为 `mysql:8.0.46`；运行中的镜像、容器和数据卷 **NOT VERIFIED** |
| 容器健康状态 | **NOT VERIFIED**。没有执行 `docker compose up` |
| `MYSQL_ROOT_PASSWORD` | 已配置 |
| `INGESTION_DB_PASSWORD` | 已配置 |
| `TASK_CONTROL_DB_PASSWORD` | 已配置 |
| `WORKER_RUNTIME_DB_PASSWORD` | 已配置 |
| `PLATFORM_MANAGEMENT_DB_PASSWORD` | **未配置** |
| `KAFKA_CLUSTER_ID` | 已配置 |
| `deploy/compose/.env` | 被 `.gitignore` 忽略，未进入 Git |

密码值没有打印，也没有写入本报告。没有覆盖 `.env` 中已有密码。

因为应用密码缺失，数据库启动和升级步骤已停止。即使补上密码，当前 Docker 守护进程未运行，仍然不能启动 MySQL。

## 4. 数据库验证

以下项目都 **NOT VERIFIED**，原因是前置条件不满足（**BLOCKED**）：

- MySQL 是否达到 healthy。
- `platform_management_db` 是否已经创建。
- `platform_management_app` 是否已经创建。
- 应用账号是否能够独立连接。
- 数据库授权是否成功。
- 升级脚本第一次和第二次执行的退出码。
- 升级脚本的实际幂等性。
- 四个 Schema 的实际字符集和排序规则。
- 原有业务 Schema、表和数据卷在升级后是否仍在。

没有执行：

- `docker compose up -d mysql`
- upgrade 脚本
- 任何管理账号或应用账号 SQL
- `docker compose down -v`
- `docker volume rm`

因此没有升级前清单，也不能做升级前后比较。只检查文件中的 `CREATE DATABASE` 语句，不能当成 Schema 已存在或数据完整性已通过。

## 5. 应用验证

| 项 | 结论 |
| --- | --- |
| JDBC URL | PASS（静态）：默认 `127.0.0.1:3306/platform_management_db`；Compose 覆盖为 `mysql:3306/platform_management_db` |
| 用户名 | PASS（静态）：`platform_management_app` |
| 密码来源 | PASS（静态）：`${PLATFORM_MANAGEMENT_DB_PASSWORD}`，无默认值 |
| Hikari | PASS（静态）：`connection-timeout: 5000` |
| Flyway 依赖 | PASS（静态） |
| Flyway migration 文件 | 不存在；本次允许，未创建 |
| DataSource 运行时解析 | **NOT VERIFIED** |
| Maven 构建 | **NOT VERIFIED** |
| 测试数量、失败、错误、跳过 | **NOT VERIFIED**。`./mvnw -pl services/platform-management -am test` 没有执行 |

没有执行 Maven，是因为本地应用密码缺失且 Docker 不可用。把一次必然无法连接数据库的构建记成通过或失败，都不能代表 U03 持久化接入结果。

## 6. 数据安全

| 项 | 结论 |
| --- | --- |
| 原有 Schema 是否保留 | **NOT VERIFIED**。没有连接数据库 |
| 原有表是否保留 | **NOT VERIFIED** |
| 原有数据卷是否保留 | **NOT VERIFIED**。没有列出卷，也没有删除卷 |
| 升级前后对比 | **未完成**。没有升级前快照，也没有执行升级 |
| 本次是否删除数据 | 没有执行删除命令 |

## 7. 权限隔离

应用账号的正向连接、查询，以及对其他 Schema 的负向权限，全部 **NOT VERIFIED**。没有使用 root 登录代替应用账号验证。

根据脚本可以推断、但本次不能标记为 PASS 的内容：

- init 和 upgrade 都只授予 `platform_management_db.*`。
- 脚本没有 `GRANT ALL ON *.*`。

已验证的运行时权限：无。

## 8. 风险和遗留问题

已完成：

- 确认远程功能分支存在且包含完整 U03 文件。
- 在干净工作区切换到该分支。
- 静态核对 Compose、init、upgrade、DataSource、Flyway 依赖、CI 和 ADR 状态。
- 确认本地 `.env` 缺少 `PLATFORM_MANAGEMENT_DB_PASSWORD` 后停止数据库操作。

未解决：

- 本地 `.env` 尚未配置 `PLATFORM_MANAGEMENT_DB_PASSWORD`。
- Docker 守护进程未运行。

尚未验证：

- MySQL healthy。
- Schema、账号、授权和升级脚本两次执行。
- 应用账号正向与负向权限。
- 升级前后数据一致性。
- `./mvnw -pl services/platform-management -am test`。
- Spring Boot 对 DataSource 的实际解析和启动连接。

后续工作依赖：

1. 由操作者在 `deploy/compose/.env` 中自行设置 `PLATFORM_MANAGEMENT_DB_PASSWORD`。字符集必须是 `[A-Za-z0-9_-]`。不要覆盖已有的其他密码，不要把 `.env` 提交。
2. 启动 Docker 守护进程。
3. 重新执行本验证的第六阶段至第十一阶段。
4. 仍不创建 Dataset Publication Control 业务 DDL，也不要把 ADR-0005 改为 Accepted。

## 9. 最终结论

| 范围 | 状态 |
| --- | --- |
| 功能分支和 U03 文件完整性 | PASS |
| Compose、init、upgrade、DataSource、Flyway 依赖的静态检查 | PASS |
| ADR-0005 仍为 Proposed | PASS |
| 未创建业务 DDL | PASS |
| MySQL 启动和 healthy | BLOCKED |
| Schema、账号、授权、幂等升级 | NOT VERIFIED |
| 权限隔离 | NOT VERIFIED |
| Maven 测试 | NOT VERIFIED |
| 升级前后数据一致性 | NOT VERIFIED |
| U03 已具备进入下一阶段的本地执行证据 | **BLOCKED** |

容器没有启动。不能把静态检查或 CI 文件内容当成这次本地验证通过。

## 10. 第二次续跑（2026-12-08）

续跑没有切换分支，没有合并，没有推送，没有删除数据卷。工作区在续跑开始时是干净的。

### 10.1 提交关系

| 项 | 值 |
| --- | --- |
| 第一次报告中的验证提交 | `453c2df75fca50a3e05aa063152ec285581b5ee8` |
| 续跑时 HEAD | `a77eaf120b0bc66f5c217979357847f1537fe37a` |
| 关系 | `453c2df` 是当前 HEAD 的祖先。两者之间只有 `a77eaf1`，该提交只新增本报告 |
| 续跑所在分支 | `architecture/data-write-publication-v1` |

第一次报告对应当时的 HEAD `453c2df`。当前报告文件已包含在 `a77eaf1` 中，续跑结果写在该提交之后的工作区修改里，还没有提交。U03 工程文件相对 `453c2df` 没有变化。

### 10.2 前置条件

| 项 | 状态 | 证据 |
| --- | --- | --- |
| 当前分支 | PASS | `architecture/data-write-publication-v1` |
| `PLATFORM_MANAGEMENT_DB_PASSWORD` | PASS | 已配置，字符集符合 `[A-Za-z0-9_-]`。值未打印 |
| Docker 守护进程 | PASS | Docker Desktop，服务端 29.8.0 |

### 10.3 MySQL 启动

`docker compose up -d mysql` 退出码 0。已有容器 `5fc4c5aed6a1` 被重建为 `43d8ca256364`，镜像 `mysql:8.0.46`。命名卷 `data-platform-mysql-data` 仍在，创建时间仍是 `2026-12-07T06:55:41Z`。新容器挂载了该卷、init 目录和 `/opt/data-platform/mysql-upgrade`。健康检查结果是 healthy，端口 `127.0.0.1:3306`。

### 10.4 升级脚本

升级前只读清单：存在 `ingestion_db`、`task_control_db`、`worker_runtime_db`，字符集 `utf8mb4`，排序规则 `utf8mb4_0900_ai_ci`。每库只有空的 `flyway_schema_history`，`COUNT(*)` 为 0。当时没有 `platform_management_db`，也没有 `platform_management_app`。

| 次数 | 退出码 | 输出 |
| --- | --- | --- |
| 第一次 | 0 | `Platform Management database and account are provisioned.` |
| 第二次 | 0 | 同一句成功信息 |

两次执行后，原有三个 Schema 和三张空表仍在。`platform_management_db` 已创建，字符集和排序规则与其他库一致。第二次执行没有删除 Schema、表或数据卷。幂等性：**PASS**。

### 10.5 Schema、账号和权限

| 检查 | 状态 | 证据 |
| --- | --- | --- |
| 四个 Schema 存在 | PASS | 升级后四库都在，字符集 `utf8mb4`，排序规则 `utf8mb4_0900_ai_ci` |
| 应用账号连接 | PASS | `platform_management_app@%` 连接到 `platform_management_db`，退出码 0 |
| 自身 Schema 基本操作 | PASS | 应用账号创建、写入、查询并删除临时表 `u03_priv_probe`。结束后 `SHOW TABLES` 为空 |
| 读取其他业务 Schema | PASS | 对三个库的 `flyway_schema_history` 均返回 `ERROR 1142`，用户是 `platform_management_app` |
| 读取 `mysql.user` | PASS | 同样被 `ERROR 1142` 拒绝 |
| 授权元数据 | PASS | `SHOW GRANTS` 为 `USAGE ON *.*` 和 `ALL PRIVILEGES ON platform_management_db.*`。`mysql.user` 中 Super、Grant、Create、Drop、File、Shutdown 均为 `N`。`mysql.db` 只有 `platform_management_db` |
| 对其他 Schema 的真实写入 | NOT VERIFIED | 按要求没有执行。根据授权元数据推断无权限，这个推断不是 PASS |

没有用 root 连接成功代替应用账号验证。root 只用于升级脚本和只读清单。

### 10.6 原有数据

| 检查 | 状态 |
| --- | --- |
| 原有三个 Schema 仍在 | PASS |
| 原有三张 `flyway_schema_history` 仍在，行数升级前后都是 0 | PASS |
| 数据卷 `data-platform-mysql-data` 仍在，创建时间未变 | PASS |
| 全量数据内容校验 | NOT VERIFIED |

这次有升级前清单，并比较了 Schema、表和既有表行数。既有表没有数据行，也没有做逻辑导出或校验和。不能把清单一致写成全部数据内容已经校验。

Maven 测试随后让 Flyway 在 `platform_management_db` 创建了 `flyway_schema_history`。该表有 0 行，没有业务迁移版本。原有三张表的行数仍是 0。

### 10.7 Maven 和 Flyway

命令：`./mvnw -pl services/platform-management -am test`

| 项 | 结果 |
| --- | --- |
| 构建 | **PASS**，`BUILD SUCCESS`，总时间 4.249 秒 |
| Java | 21.0.13.1 |
| Spring Boot | 4.0.0 |
| 测试 | Tests run: 1，Failures: 0，Errors: 0，Skipped: 0 |
| 测试类 | `ApplicationContextTest.applicationContextLoads` |
| Hikari | 已启动并加入一条 MySQL 连接 |
| Flyway | 连接到 `jdbc:mysql://127.0.0.1:3306/platform_management_db`，MySQL 8.0；校验 0 个 migration；创建历史表后报告 schema 为空且无需迁移 |
| migration 文件 | 仍然不存在。Flyway 发出 “No migrations found” 警告。这是允许状态 |
| JDBC 依赖、MySQL 驱动、Flyway、flyway-mysql | PASS，与第一次静态检查一致 |
| DataSource | PASS。密码无默认值，测试进程从环境变量取得密码，日志中的 JDBC URL 不含密码 |
| ADR-0005 | 仍为 Proposed |
| Dataset Publication Control 业务表 | 未创建 |

### 10.8 第二次结论

| 范围 | 状态 |
| --- | --- |
| Docker 与 MySQL healthy | PASS |
| 升级脚本两次执行 | PASS |
| 四个 Schema 和独立应用账号连接 | PASS |
| 权限隔离中的已执行检查 | PASS |
| 其他 Schema 的真实写入探测 | NOT VERIFIED |
| 原有 Schema、表、数据卷保留 | PASS |
| 全量数据内容校验 | NOT VERIFIED |
| Maven 测试 | PASS |
| Flyway 基础接入 | PASS |
| 业务 DDL | 未创建，允许 |
| 第一次验证的 BLOCKED 记录 | 保留，不改写 |
| U03 MySQL 接入是否具备进入下一阶段的本地执行证据 | **PASS** |

没有剩余 BLOCKED 项。未验证项是有意不做的跨库写入，以及没有数据行可做的全量内容校验。下一阶段仍应单独评审并增加 Flyway 业务迁移，不把 ADR-0005 改为 Accepted。
