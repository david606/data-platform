# DE-PLAN-01 Developer Edition 纠偏与最小实施计划

> **文档类型**：只读调查 / 实施计划记录（非权威，默认不加载）。不构成 ADR，不冻结架构决策。  
> **状态**：Draft / 待评审。本文件只编制计划，不实施代码或配置变更。  
> **编制日期**：2026-12-22  
> **计划基线**：分支 `feature/idea-developer-edition`，当前 HEAD `68890f55a6cdbfc722b49cbfc80c51d689f33fbb`  
> **代码审计基线**：`44121f859f701f2559b4c45ec9d42103e98583f9`  
> **关联审计**：[DE-AUDIT-02 最新基线完整功能差距审计](DE-AUDIT-02-latest-baseline-feature-gap-assessment.md)  
> **相关派生说明**：[IDEA 本地启动指南](../../development/idea-local-startup-guide.md)、[业务扩展开发指南](../../development/business-extension-guide.md)  
> **本轮明确未做**：未修改 Java / 配置 / Compose / 脚本 / 数据库；未启动或停止服务；未运行有副作用的测试；未创建分支；未提交 Git。  
> **维护责任**：工程负责人。更新触发条件：实施阶段完成后回写真实状态，或 HEAD / 交付边界再次变化。

---

## 1. 计划摘要

当前工程已经具备九服务代码边界、IDEA 启动配置、控制面与可靠性机制。它还不是已经在本基线验证通过、可供程序员直接开发真实业务的正式 Developer Edition。

本计划按固定顺序推进：

1. 先确认基线与证据有效性。
2. 再收敛基础设施与 IDEA 启动环境。
3. 再逐个验证九服务 IDEA 启动。
4. 再用已有代码跑通 LOCAL_FILE 完整链路。
5. 再做隔离的 Doris 真实读写。
6. 再收敛纯净 Developer Edition 文档与临时实现边界。
7. 最后才安排真实业务扩展。

核心原则：先证明已有工程能运行，再补最小缺口，最后扩展正式业务。已实现的 Gateway、Identity API Key、Ingestion、Pipeline、Task Control、Worker、Platform Management、Data Service、Kafka 可靠性与 Flyway 分库迁移一律保留，只允许核验、补配置和必要修复。

最短路径见第 10 节。阶段 0 到阶段 3 是业务开发前的硬前置。阶段 6 的 Scheduler、真实来源、正式模型与数仓分层全部后置。

---

## 2. 纠偏后的交付目标

Developer Edition 交付为正式、纯净、可运行的开发版本，满足：

1. 九个应用服务均可通过 IDEA 独立启动和调试。
2. Docker / Docker Compose 只部署基础设施：MySQL、Kafka、Nacos、Doris。
3. 基础设施启动入口独立、清晰；启动基础设施不会拉起任何应用容器。
4. 数据库、密钥、环境配置具备正式开发使用条件。
5. 完整数据链路在本基线真实跑通，并区分 LOCAL_FILE、Doris、人工发布 API 与自动化发布。
6. 程序员能在现有架构上按扩展点开发业务。
7. 已实现并验证过的可靠性机制全部保留。
8. Mock / POC 临时实现不作为正式生产实现交付；历史证据和测试设施保留。

当前验收范围明确排除：

- Windows / macOS / Ubuntu 跨平台兼容性。
- 完整 IAM、多租户、Kubernetes、Flink / Spark / DolphinScheduler。
- 为补齐 Scheduler 业务职责而提前建设调度闭环。

当前实际开发环境中的目录可写性、配置正确性、密钥完整性和本机路径仍然必须处理。这些属于本机可运行条件。

---

## 3. 对 DE-AUDIT-02 的纠偏清单

审计报告本身仍可作为差距线索。下列条目按当前任务口径纠偏后执行。旧报告中的运行结论一律不直接当作当前 HEAD 事实。

| 编号 | 原审计表述 | 纠偏后口径 |
|---|---|---|
| C-01 | 将 Windows 支持列为 P2-07，并把跨平台写入交付判断 | 跨平台兼容已取消，从交付目标和验收清单移除。本机目录可写、配置正确仍要处理。 |
| C-02 | 应用 Compose 仍可用，列为 P1-01 | Docker 只部署基础设施升级为硬性验收条件。九服务不得以 Docker / Compose 作为 Developer Edition 部署方式。 |
| C-03 | 完成度判断把 Scheduler、真实来源、DWD/DIM/DWS/ADS 与底座缺口并列 | 这些属于阶段 6 扩展项。基础链路验证完成前不提前实施。 |
| C-04 | P1-03 Scheduler 标为 P1 | 降为阶段 6 / P2。Scheduler 启动成功只证明进程可运行。 |
| C-05 | P1-10 完整 Identity 标为 P1 | 最小 API Key 保留。完整 IAM 暂缓，不阻塞当前 JSON 接入验证。 |
| C-06 | P1-04 / P1-05 / P1-06 / P1-07 标为 P1 | 全部后置到阶段 6。先验证现有 JSON + POC 链路。 |
| C-07 | P0-01 把“本基线未验证”写成缺陷式 P0 | 保留为阶段 0–3 的验证任务。它是交付前置，本身通常不要求重写业务代码。 |
| C-08 | P0-04 写成“默认目录在 macOS 不可写” | 问题本质是本机可写目录与配置正确性。env 模板已给出用户目录占位，但默认 yml、`<your-home>` 占位、Data Service `local` Profile 写死路径仍需收敛。 |
| C-09 | P1-13 写“当前分支无远端跟踪” | 该事实已过期。当前分支已跟踪 `origin/feature/idea-developer-edition`。CI 仍未监听本分支，验证入口缺口仍在。 |
| C-10 | 将 2026-12-21 冒烟、历史 CI、其他 SHA 的 Doris 验证当作能力旁证 | 这些证据全部不能当作当前 HEAD 验收结果。只能作为“代码曾经在其他提交上跑通过”的对照。 |
| C-11 | 建议“九服务都有业务职责就要补 Scheduler” | 取消该前提。九服务 IDEA 可启动即可进入链路验证。 |
| C-12 | 纯净度要求容易被理解成立即删除 POC / Mock | 阶段 5 只隔离、标注、避免把临时实现写成正式生产能力。仍被测试、CI 或现有链路依赖的代码不得删除。 |
| C-13 | 文档把 Compose 全量 `up` 当作本地完整链路入口 | Developer Edition 入口改为：只起基础设施 + IDEA 九服务。`compose.yaml` 中的应用定义先保留给 CI，待确认依赖后再决定是否收缩。 |
| C-14 | 发布自动化 P1-08 容易被提前 | 阶段 3 先接受人工调用发布 API。自动化发布放到链路证实之后，且不得把 POC 脚本包装成生产能力。 |
| C-15 | P0 / P1 存在优先级重叠：P0-02 与 P1-11、P0-04 与 env 模板、P1-01 与 P1-02 / P2-17 | 本计划按阶段重编号，合并重复项，并写明依赖。 |

审计中仍然成立、本轮静态复核确认的事实：

- 代码相对 `44121f8` 没有业务变化；`68890f5` 只新增了审计报告。
- MySQL healthcheck 仍读取未挂载的 `/run/secrets/mysql_root_password`。
- Nacos 仍定义在同时包含九个应用的 `compose.yaml` 中。
- `create-local-secrets.sh` 仍不生成 Pipeline / Identity / Doris 密钥文件。
- env 模板仍缺少 Runner lease / heartbeat。
- Task Control 默认路由仍为空；Runner、Manifest、POC bootstrap 默认关闭。
- 发布仍需在 Accepted Result 之后手工或用 POC 脚本调用内部 API。
- 16 个 Doris 集成测试仍受 `DORIS_IT_ENABLED` 门控，且多份测试写死 `192.168.0.198`。
- Scheduler 仍只有启动类。
- CI 仍通过 Compose 构建并启动九个应用容器。

---

## 4. 当前真实基线

### 4.1 Git 与工作区

| 项 | 本轮实测 |
|---|---|
| 仓库 | `david606/data-platform`（`origin` = `git@github.com:david606/data-platform.git`） |
| 分支 | `feature/idea-developer-edition` |
| 当前 HEAD | `68890f55a6cdbfc722b49cbfc80c51d689f33fbb` |
| HEAD 说明 | `docs(investigation): add DE-AUDIT-02 latest baseline feature gap assessment` |
| 代码审计基线 | `44121f859f701f2559b4c45ec9d42103e98583f9` |
| `44121f8..68890f5` | 仅新增 `docs/investigation/developer-edition/DE-AUDIT-02-latest-baseline-feature-gap-assessment.md` |
| 上游 | `origin/feature/idea-developer-edition`，与本地一致 |
| 已跟踪文件改动 | 无 |
| 未跟踪文件 | `deploy/dev/verify-nine-services.sh`（文件头写明本机临时验证用，不提交） |
| stash | 0 |
| 本机 JDK | Temurin 21.0.13.1 |
| IDEA Project SDK | `.idea/misc.xml` 为 `temurin-21` / `JDK_21`（目录被 gitignore，只代表本机） |

因此：

- **原审计基线** = `44121f8` 的代码与配置。
- **当前实际 HEAD** = `68890f5`，代码与审计基线相同，只多了一份审计文档。
- **已经解决的差距**：相对审计报告，分支远端跟踪关系已经建立。其余代码差距均未因新提交被修复。
- **新出现的差距**：无新的代码回归。本轮额外观察到本机运行态与文档漂移，见 4.4。

实施开始时必须重新执行阶段 0。若届时 HEAD 已离开 `68890f5`，先重做差距对照，再进入阶段 1。

### 4.2 已实现、禁止重做的能力

下列能力在当前代码中已经存在。后续只核验、补配置、做必要修复。

| 能力 | 代码位置 |
|---|---|
| Gateway 路由与入口认证 | `services/gateway`：`Application.java`、`auth/CallerAuthenticationFilter.java`、`application.yml` |
| Identity 最小 API Key 认证 | `services/identity`：`ApiKeyAuthenticationService.java`、`InternalAuthenticationController.java` |
| Ingestion 幂等接入、原文留存、Outbox | `services/ingestion`：`IngestionEventController`、`IngestionEventService`、`IngestionOutboxPublisher`；Flyway V1/V2 |
| Pipeline 定义与不可变版本 API | `services/pipeline`：`PipelineDefinitionController`、`PipelineDefinitionService`；`V1__create_pipeline_definition_registry.sql` |
| Task Control 状态机、Inbox、Retry、DLT、fencing | `services/task-control`：`TaskExecutionService`、Inbox / Retry / DLT 服务；Flyway V1–V7 |
| Worker Claim、Lease、Heartbeat、Executor SPI、Outbox | `services/worker-runtime`：`WorkerExecutionClaimRepository`、`WorkerExecutionRunner`、`WorkerExecutionPollingLoop`、`OutboxPublisher` |
| Platform Management 发布状态机、Manifest、Validation、Published Pointer | `services/platform-management` 内部发布 API 与 Flyway V1–V14 |
| Data Service Pointer、Read Contract、Reader 注册与查询 | `services/data-service`：`QueryExecutionController`、`PublishedDatasetReadResolutionController`、LOCAL_FILE / Doris Reader |
| Kafka 幂等生产及 `read_committed` 消费 | 各服务 `application.yml` 的 producer / consumer 配置 |
| Flyway 分服务数据库迁移 | 六个带库服务的 `src/main/resources/db/migration/` |
| IDEA 九服务 Run Configuration | `.run/1-identity.run.xml` … `.run/9-gateway.run.xml`、`.run/ALL-services.run.xml` |

### 4.3 三种状态必须分开

| 状态 | 含义 | 当前例子 |
|---|---|---|
| 代码已经存在 | 仓库中有实现，本轮只静态确认 | 九服务启动类、`.run/`、发布状态机、Claim / Lease |
| 当前基线未验证 | 代码在，但 `68890f5` / `44121f8` 没有本轮运行证据 | IDEA 九服务启动、LOCAL_FILE 闭环、Doris 读写、`./mvnw verify` |
| 确实尚未实现 | 代码与配置都没有对应能力 | Scheduler 调度、真实来源 form/验签/ACK、正式订单支付退款模型、DWD/DIM/DWS/ADS、自动发布编排 |

### 4.4 本轮额外观察到的当前事实

这些观察只描述编制计划时的工作区与本机状态，不构成验收通过。

1. `.env.active` 当前指向 `.env.dev`。
2. 本机 `8081–8089` 有 9 个 Java 进程在监听，进程形态符合 IDEA / Spring Boot 本地启动。本轮未调用 health，未确认这些进程对应哪一次编译，也未把它记为阶段 2 通过。
3. 本机 `3306` / `8848` / `19092` / `9030` 当前无监听。本轮 `docker info` 失败。local Docker 基础设施是否可立即使用，留到阶段 1 实测。
4. `deploy/compose/secrets/` 已有 Pipeline、Identity、Doris 等文件，但没有 `mysql_root_password`。Compose 插值走 `deploy/compose/.env` 的 `MYSQL_ROOT_PASSWORD`。
5. `.env.local` 权限为 `0644`，`.env.dev` 为 `0600`。
6. `.env.dev` 未列出 Runner / Manifest / bootstrap / Mock 开关，运行时回落到应用默认关闭。
7. `.env.local` 与两份 example 都没有 `WORKER_RUNTIME_RUNNER_LEASE_DURATION` / `WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL`。
8. `docs/development/idea-local-startup-guide.md` §1.3 仍写本机 Project SDK 为 JDK 25；当前本机 `.idea/misc.xml` 已是 Temurin 21。该段已过时。
9. 根 `README.md` 仍把 Compose 写成开发应用编排入口，并写 POC 使用 Mock Executor。
10. `docs/development/business-extension-guide.md` §11.5 仍用 `docker compose ... compose.yaml` 启动完整链路；§13 仍写“你可以开始开发了吗？可以。”

### 4.5 历史验收证据有效性

| 证据 | 对应提交 / 环境 | 对当前 HEAD 是否有效 |
|---|---|---|
| DE-AUDIT-02 静态审计 | 代码 `44121f8`，报告提交 `68890f5` | 静态结论可对照；其中“无远端跟踪”已过期 |
| IDEA 指南 §13.6 的 2026-12-21 九服务冒烟 | 当时 HEAD 不是 `44121f8`，且未验证 Runner / Doris 写入 / 发布 | 无效，必须在当前 HEAD 重做 |
| 启动指南引用的 CI Build #734 | 更早的容器 POC | 无效 |
| `feature/data-service-doris-reader` 的 `4e1d7c7` CI | 其他分支，不是本基线祖先 | 无效。只可参考其 MySQL healthcheck 修法 |
| 业务扩展指南 §12 支付观察人工 Doris 验证 | 其他时间、其他机器、人工调用 | 无效。且目标地址写死 Alienware |
| 当前本机 8081–8089 Java 进程 | 编制计划时的运行观察 | 无效。未做 health、链路和 SHA 绑定 |
| 本轮 `./mvnw` / 启动 / 连库 | 未执行 | 无本基线运行证据 |

---

## 5. 分阶段实施任务表

状态口径：

- **已实现**：代码或配置已在当前基线存在。
- **未验证**：已实现，但当前 HEAD 没有运行证据。
- **部分实现**：主路径在，但缺关键配置、入口或闭环条件。
- **未实现**：代码与配置均无。

优先级口径：

- **P0**：不完成就不能宣布 Developer Edition 可运行，或会直接阻断九服务启动 / 现有链路验证。
- **P1**：Developer Edition 纯净交付、Doris 验证或文档口径需要，但不先于 LOCAL_FILE 闭环。
- **P2**：基础链路之后的业务扩展或可暂缓工程项。

### 5.1 阶段 0：基线确认

本阶段不做代码修改。

#### S0-01 确认当前分支、HEAD 与工作区

| 字段 | 内容 |
|---|---|
| 所属阶段 | 0 |
| 当前状态 | 未验证（本计划编制时已做一次只读核验，实施开始时必须重做） |
| 实际代码位置 | 仓库根 Git 元数据 |
| 必要性 | 防止在错误分支、脏工作区或已漂移 HEAD 上实施 |
| 前置依赖 | 无 |
| 修改范围 | 无 |
| 明确禁止 | 不创建分支，不提交，不清理未跟踪文件 |
| 验收标准 | 记录分支、HEAD、上游、`git status`、未跟踪文件清单 |
| 验收证据 | `git rev-parse HEAD`、`git status -sb`、`git log -1` |
| 风险 | 把未跟踪脚本或本机 env 误纳入交付 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S0-02 确认已有能力与当前差距

| 字段 | 内容 |
|---|---|
| 所属阶段 | 0 |
| 当前状态 | 未验证 |
| 实际代码位置 | 九服务模块、`deploy/`、`.run/`、第 4.2 节所列文件 |
| 必要性 | 防止把已有控制面和可靠性机制重新开发一遍 |
| 前置依赖 | S0-01 |
| 修改范围 | 无 |
| 明确禁止 | 不改 Java、配置、Compose、脚本 |
| 验收标准 | 形成“已实现 / 未验证 / 部分实现 / 未实现”对照表，并与第 8 节保护清单一致 |
| 验收证据 | 静态阅读记录；必要时对照本计划第 4、8 节 |
| 风险 | 把 Scheduler 空壳或 POC 链路误判为正式业务能力 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S0-03 判定历史验收证据是否仍然有效

| 字段 | 内容 |
|---|---|
| 所属阶段 | 0 |
| 当前状态 | 未验证 |
| 实际代码位置 | `docs/development/idea-local-startup-guide.md`、`docs/development/business-extension-guide.md`、历史 CI 记录 |
| 必要性 | 其他 SHA 的通过结果不能代替当前 HEAD 验收 |
| 前置依赖 | S0-01 |
| 修改范围 | 无 |
| 明确禁止 | 不把历史冒烟写成当前已交付 |
| 验收标准 | 第 4.5 节每条证据都被标为有效或无效，并给出理由 |
| 验收证据 | 提交号、日期、验证范围对照表 |
| 风险 | 跳过阶段 2 / 3 的真实复验 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S0-04 排除未交付本机产物

| 字段 | 内容 |
|---|---|
| 所属阶段 | 0 |
| 当前状态 | 部分实现 |
| 实际代码位置 | 未跟踪文件 `deploy/dev/verify-nine-services.sh`；gitignore 的 `.env.local` / `.env.dev` / `secrets/` |
| 必要性 | 该脚本会启动进程、访问共享 dev 基础设施，且含本机地址与临时探测逻辑 |
| 前置依赖 | S0-01 |
| 修改范围 | 无。实施阶段也不把它当作正式交付物，除非另开任务评审 |
| 明确禁止 | 不提交该脚本；不把它写成九服务验收工具 |
| 验收标准 | 交付清单不包含该未跟踪脚本；个人 env 与 secrets 继续不入库 |
| 验收证据 | `git status --porcelain=v1 -uall` |
| 风险 | 把临时脚本中的共享环境口令探测带进正式文档或仓库 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S0-05 判定 Compose、CI 与文档依赖后再决定文件去留

| 字段 | 内容 |
|---|---|
| 所属阶段 | 0 |
| 当前状态 | 部分实现 |
| 实际代码位置 | `deploy/compose/compose.yaml`、`compose.infrastructure.yaml`、`compose.doris-poc.yaml`、`compose.doris-poc.override.yaml`、`compose.local.override.yaml`、`deploy/docker/Dockerfile.service`、`.github/workflows/ci.yml`（`compose.worker-target.override.yaml` 已于 2026-12-26 删除） |
| 必要性 | CI 当前 `COMPOSE_FILE=compose.infrastructure.yaml:compose.yaml`，并执行 `docker compose up -d --build` 启动九应用。这些文件仍被 CI 使用，不能先删 |
| 前置依赖 | S0-01、S0-02 |
| 修改范围 | 无。本任务只形成去留结论，供阶段 1 / 5 执行 |
| 明确禁止 | 不删除 `compose.yaml`、`Dockerfile.service`、POC override、CI 工作流 |
| 验收标准 | 每个 Compose / Docker 文件都标明：基础设施、CI 应用路径、POC 临时、或待隔离 |
| 验收证据 | 文件用途表；CI 中 `COMPOSE_FILE` 与 `Start all services` 步骤引用 |
| 风险 | 误删 CI 仍依赖的应用 Compose，导致现有验证工作流中断 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

**阶段 0 退出条件**：分支 / HEAD / 工作区已记录；代码基线与当前 HEAD 差异已说明；历史证据有效性已判定；未跟踪临时脚本未纳入交付；Compose / CI 依赖已摸清。无代码修改。

### 5.2 阶段 1：基础设施与启动环境收敛

目标：只启动基础设施，不启动任何应用容器；九个应用由 IDEA 启动。

#### S1-01 修复 MySQL Compose healthcheck

| 字段 | 内容 |
|---|---|
| 所属阶段 | 1 |
| 当前状态 | 部分实现 |
| 实际代码位置 | `deploy/compose/compose.infrastructure.yaml` 第 26–32 行；对照提交 `4e1d7c7` 已改为读取 `MYSQL_ROOT_PASSWORD` |
| 必要性 | 当前 healthcheck 读取 `/run/secrets/mysql_root_password`，但 `mysql` 服务没有 `secrets:` 挂载。CI 的 `Wait for MySQL healthcheck` 依赖该检查。基础设施健康状态目前不可依赖 |
| 前置依赖 | S0-05 |
| 修改范围 | 仅 `deploy/compose/compose.infrastructure.yaml` 的 healthcheck。优先复用 `4e1d7c7` 的环境变量写法 |
| 明确禁止 | 不改 MySQL 初始化脚本语义，不改业务库账号模型，不把应用服务写进该文件以外的新运行方式 |
| 验收标准 | `docker compose ... up -d mysql` 后，MySQL 能变为 `healthy`；六个业务库可用对应账号连通 |
| 验收证据 | `docker inspect` 健康状态；按启动指南用应用账号执行 `SELECT 1` |
| 风险 | 改错 healthcheck 会导致 CI 与本地基础设施一起失败 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S1-02 将 Nacos 归入独立基础设施 Compose

| 字段 | 内容 |
|---|---|
| 所属阶段 | 1 |
| 当前状态 | 部分实现 |
| 实际代码位置 | Nacos 定义在 `deploy/compose/compose.yaml`；基础设施文件目前只有 MySQL / Kafka / `kafka-topic-init` |
| 必要性 | 当前只起 Nacos 必须合并两个 Compose 文件。不带服务过滤的合并 `up` 会把九个应用容器一起拉起，违反 Docker 边界 |
| 前置依赖 | S0-05、S1-01 |
| 修改范围 | 最小方案：把现有 `nacos` 服务、端口 `8848/9848/9849`、healthcheck、`nacos-data` 卷和 `secrets/nacos-server.env` 迁入 `compose.infrastructure.yaml`；`compose.yaml` 中应用继续 `depends_on nacos`，供 CI 合并使用。同步更新 IDEA 启动指南中的启动命令 |
| 明确禁止 | 不删除 `compose.yaml` 中的九应用定义；不改 Nacos 镜像版本；不在基础设施文件中加入任何应用服务 |
| 验收标准 | 只使用基础设施 Compose 即可启动 MySQL + Kafka + Topic 初始化 + Nacos；`docker compose ps` 中没有 gateway / identity 等应用容器；Nacos readiness 成功，9848 可连通 |
| 验收证据 | 基础设施 `up` 命令、`docker compose ps`、Nacos readiness curl、端口检查 |
| 风险 | Compose 合并后出现重复服务名或网络名不一致；CI 若仍引用旧文件组合会启动失败 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

最小改造命令目标形态：

```bash
docker compose \
  -f deploy/compose/compose.infrastructure.yaml \
  --env-file deploy/compose/.env up -d
```

该命令完成后只应出现基础设施容器。Doris 继续使用独立的 `compose.doris-poc.yaml`，不并入默认基础设施，以免无 Doris 需求时强拉起重资源服务。

#### S1-03 验证 Kafka 启动与 Topic 初始化

| 字段 | 内容 |
|---|---|
| 所属阶段 | 1 |
| 当前状态 | 未验证 |
| 实际代码位置 | `deploy/compose/compose.infrastructure.yaml` 的 `kafka` 与 `kafka-topic-init` |
| 必要性 | `KAFKA_AUTO_CREATE_TOPICS_ENABLE=false`，Topic 未建则链路中断。宿主机必须走 `19092` |
| 前置依赖 | S1-01 |
| 修改范围 | 默认不改代码。若初始化失败，只修基础设施脚本或文档中的启动命令 |
| 明确禁止 | 不改 Topic 名称契约，不打开自动建 Topic 作为正式方案 |
| 验收标准 | Kafka healthy；预创建脚本列出的 10 个 Topic 都存在，分区与副本符合配置 |
| 验收证据 | `kafka-topics.sh --list` / `--describe` 输出摘要 |
| 风险 | 复用旧数据卷时，已有 Topic 分区数不一致会导致 init 失败 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S1-04 明确 Doris 可选基础设施启动方式

| 字段 | 内容 |
|---|---|
| 所属阶段 | 1 |
| 当前状态 | 部分实现 |
| 实际代码位置 | `deploy/compose/compose.doris-poc.yaml`、`deploy/dev/provision-doris.sh`、`deploy/dev/doris-poc-schema.sql` |
| 必要性 | 阶段 4 需要真实 Doris。当前 Compose 锁 `linux/arm64`、无 healthcheck，且 IDEA 使用 `DORIS_*`、Compose override 使用 `PLATFORM_DORIS_*` |
| 前置依赖 | S0-05 |
| 修改范围 | 阶段 1 只确认独立启动命令和就绪探测方法。healthcheck 若补，只改 `compose.doris-poc.yaml`。地址参数化放到 S4-02 |
| 明确禁止 | 不把 Doris 并入会默认拉起的应用 Compose；不在本阶段改 Writer / Reader 业务代码 |
| 验收标准 | 文档给出独立启动、端口、就绪探测和“默认基础设施启动不包含 Doris”的说明 |
| 验收证据 | `compose.doris-poc.yaml` 独立 `up` 后 `9030` 可探测；或明确记录本机暂用哪一个隔离 Doris |
| 风险 | 误连共享 `data_platform_poc` 并推进已发布 Pointer |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

#### S1-05 补齐干净环境密钥生成

| 字段 | 内容 |
|---|---|
| 所属阶段 | 1 |
| 当前状态 | 部分实现 |
| 实际代码位置 | `deploy/compose/create-local-secrets.sh`；缺失项对照 `deploy/compose/compose.yaml` secrets 与 `.env.example` 注释 |
| 必要性 | 脚本目前不生成 `pipeline_db_password`、`identity_gateway_token`、`identity_api_keys.yaml`、`platform.doris.datasource.password`。干净机器无法按脚本一次备齐 IDEA / Compose 所需密钥 |
| 前置依赖 | S0-05 |
| 修改范围 | 只扩展 `create-local-secrets.sh` 的生成项与权限处理；保持 `deploy/compose/secrets/` gitignore |
| 明确禁止 | 不把密钥写入 Git；不改 Identity 校验算法；不在文档中写入真实密钥 |
| 验收标准 | 在空 secrets 目录执行脚本后，Compose 与 IDEA 所需文件齐全；API Key 文件只含哈希 |
| 验收证据 | 生成后的文件名清单与权限；脚本可重复执行策略需事先定义（覆盖或跳过） |
| 风险 | 重复执行覆盖已有本机密钥，导致已初始化 MySQL 卷密码不匹配 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S1-06 对齐 env 模板中的 lease、开关与宿主机地址

| 字段 | 内容 |
|---|---|
| 所属阶段 | 1 |
| 当前状态 | 部分实现 |
| 实际代码位置 | `deploy/environments/.env.local.example`、`.env.dev.example`、`deploy/compose/.env.example`；对照 `services/worker-runtime/src/main/resources/application.yml`、`services/gateway/src/main/resources/application.yml`、`services/task-control/src/main/resources/application.yml` |
| 必要性 | 启用 Runner 后 lease / heartbeat 无默认值，缺失会导致 Worker 启动失败。Gateway 默认 `http://identity:8082/...`、Task Control 默认 `http://pipeline:8085`，宿主机必须靠 EnvFile 覆盖 |
| 前置依赖 | S0-02 |
| 修改范围 | 两份 IDEA env 模板补上 lease / heartbeat 示例值，以及链路开关说明。`.env.example` 继续只服务 Compose 插值。宿主机 URL 已在模板中，保持必填 |
| 明确禁止 | 不改 fencing / lease 校验语义；不把 Runner 默认改为开启 |
| 验收标准 | 从 example 复制并替换路径后，IDEA 启动九服务不再依赖口头补充变量；启用 Runner 时模板已给出 `30s` / `5s` 这类合法示例 |
| 验收证据 | 模板 diff；阶段 2 启动日志中无 placeholder 解析失败 |
| 风险 | 示例值被误当成生产参数；EnvFile `IS_SUBST=false`，模板不能写 `$HOME` 或 `~` |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S1-07 保证 Worker / Manifest / Data Service 本机可写目录

| 字段 | 内容 |
|---|---|
| 所属阶段 | 1 |
| 当前状态 | 部分实现 |
| 实际代码位置 | `LocalWorkerOutputWriter` 默认 `/var/lib/data-platform/worker-output`；`application-local.yml` 中 Data Service `local-file-root` 写死同一路径；env 模板使用 `<your-home>` 占位 |
| 必要性 | Worker 启动即创建输出根目录。Data Service 在 `local` Profile 下启用 LOCAL_FILE Reader，也会初始化根目录。默认路径在当前开发机不可写。Manifest 目录在打开登记开关后同样必须可写 |
| 前置依赖 | S1-06 |
| 修改范围 | 最小方案：env 模板继续要求绝对路径；`application-local.yml` 的 Data Service 根目录改为读取 `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT`，与 `application-dev.yml` 对齐。应用默认值可保留给容器路径，但 IDEA 模板必须给出可写绝对路径 |
| 明确禁止 | 不改 Manifest / 输出文件的不可变写入语义；不把三个目录的校验逻辑重写 |
| 验收标准 | 使用 local 或 dev EnvFile 启动 Worker 与 Data Service 时，不再因为默认 `/var/lib/...` 失败；三目录按模板创建成功 |
| 验收证据 | 启动日志；目录存在且可写 |
| 风险 | local 与 dev 目录不一致会导致 Worker 写出后 Data Service 读不到 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S1-08 核验 IDEA EnvFile 与九个 Run Configuration

| 字段 | 内容 |
|---|---|
| 所属阶段 | 1 |
| 当前状态 | 未验证 |
| 实际代码位置 | `.run/*.run.xml`、`.run/README.md`、`deploy/scripts/select-environment.sh`、`deploy/environments/.env.active` |
| 必要性 | 九个配置已静态存在，主类、模块名、EnvFile 路径本轮已核对；当前 HEAD 没有 IDEA 实际加载证据 |
| 前置依赖 | S1-06、S1-07 |
| 修改范围 | 默认不改 `.run/`。若发现主类或模块名错误再修对应 xml |
| 明确禁止 | 不把密钥写进 `.run.xml`；不改服务端口约定 |
| 验收标准 | 九个配置都指向 `deploy/environments/.env.active`；`select-environment.sh local` 后文件存在；EnvFile 插件可加载 |
| 验收证据 | `.run` 静态核对表；阶段 2 实际启动记录 |
| 风险 | 未安装 EnvFile 时服务会缺密码或落到 Docker 服务名默认值 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S1-09 收敛本机密钥与 env 文件权限及缺失项

| 字段 | 内容 |
|---|---|
| 所属阶段 | 1 |
| 当前状态 | 部分实现 |
| 实际代码位置 | 本机 `deploy/environments/.env.local`、`.env.dev`、`deploy/compose/secrets/`、`deploy/compose/.env` |
| 必要性 | 这是当前开发机可运行条件。`.env.local` 现为 `0644` 且含数据库密码；secrets 目录缺少 `mysql_root_password` 文件；`.env.dev` 缺少链路开关 |
| 前置依赖 | S1-05、S1-06 |
| 修改范围 | 只处理本机 gitignore 文件权限与缺项，不提交这些文件 |
| 明确禁止 | 不把个人 env / secrets 加入 Git |
| 验收标准 | 个人 env 权限为 `0600`；IDEA 所需密码、Token、目录、宿主机 URL 已填写；当前选用的 local 或 dev 文件与对应 example 键名同构 |
| 验收证据 | `stat` 权限；键名对照，不输出秘密值 |
| 风险 | 误把秘密写入计划文档或提交 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 是 |

#### S1-10 固化基础设施启动入口并保留 CI 应用 Compose

| 字段 | 内容 |
|---|---|
| 所属阶段 | 1 |
| 当前状态 | 部分实现 |
| 实际代码位置 | `deploy/compose/`、`docs/development/idea-local-startup-guide.md` §3、根 `README.md` |
| 必要性 | Developer Edition 必须有一条不会启动应用容器的基础设施入口。CI 仍依赖应用 Compose，所以本阶段保留这些文件 |
| 前置依赖 | S1-02、S1-03 |
| 修改范围 | 启动文档与 README 入口改为“只起基础设施 + IDEA”。`compose.yaml`、`Dockerfile.service` 暂留 |
| 明确禁止 | 不把九应用改回 Compose 作为 DE 启动方式；不在未改 CI 前删除应用 Compose |
| 验收标准 | 按文档执行后只有基础设施容器；8081–8089 不被应用容器占用 |
| 验收证据 | 启动命令、`docker compose ps`、`lsof` 端口占用 |
| 风险 | 文档仍引导 `compose.yaml up --build`，开发者会再次拉起应用容器 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

**阶段 1 退出条件**：MySQL healthcheck 可用；Kafka Topic 已初始化；Nacos 归入可独立启动的基础设施；密钥脚本可支撑干净环境；env 模板含 lease、目录和宿主机地址；IDEA Run Configuration 可加载；按文档启动基础设施时没有任何应用容器。

### 5.3 阶段 2：九服务 IDEA 启动验证

启动顺序按现有 `.run/` 编号：Identity → Platform Management → Ingestion → Pipeline → Scheduler → Task Control → Worker Runtime → Data Service → Gateway。每个服务单独记录。Scheduler 启动成功只证明进程可运行。

阶段 2 默认保持链路开关关闭：Runner / Manifest / bootstrap 关闭，Mock 关闭。本阶段验证“能启动、能连基础设施、能注册”，不验证完整业务闭环。

#### S2-01 当前 SHA 构建验证

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | 根 `pom.xml` 与全部模块 |
| 必要性 | 当前 HEAD 没有 `./mvnw` 记录。IDEA 启动前需要确认本基线可编译 |
| 前置依赖 | 阶段 1 退出；本机 MySQL / Kafka 可供集成测试使用 |
| 修改范围 | 无。失败后再按失败点开修复任务 |
| 明确禁止 | 不借构建失败之名重写模块；Doris IT 继续默认跳过 |
| 验收标准 | `./mvnw -B -ntp clean verify` 给出真实成功或失败结果并归档 |
| 验收证据 | 命令、退出码、失败模块摘要 |
| 风险 | 集成测试依赖真实 MySQL / Kafka，基础设施未就绪会失败 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S2-02 Identity IDEA 独立启动

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | `services/identity`，`.run/1-identity.run.xml`，端口 `8082` |
| 必要性 | Gateway 入口认证依赖 Identity |
| 前置依赖 | S1-08、S1-09、基础设施 Nacos 就绪 |
| 修改范围 | 无，除非启动失败且根因是配置缺口 |
| 明确禁止 | 不重做 API Key 认证，不在本阶段做完整 IAM |
| 验收标准 | IDEA 启动成功；`/actuator/health` 为 UP；Nacos 出现 `identity` |
| 验收证据 | 启动日志、health 响应、Nacos 实例列表 |
| 风险 | `SPRING_CONFIG_ADDITIONAL_LOCATION` 未指向 API Key 文件时，服务能起来但认证全部 401 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S2-03 Scheduler IDEA 独立启动

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | `services/scheduler/src/main/java/com/mtx/dataplatform/scheduler/Application.java`，`.run/5-scheduler.run.xml`，端口 `8086` |
| 必要性 | 九服务都要能用 IDEA 启动。当前没有业务调度实现 |
| 前置依赖 | S1-08、Nacos 就绪 |
| 修改范围 | 无 |
| 明确禁止 | 不把启动成功写成调度能力已实现；不在本阶段接入 XXL-JOB |
| 验收标准 | IDEA 启动成功；health UP；Nacos 出现 `scheduler`。验收记录必须写明“仅启动，无调度闭环” |
| 验收证据 | 启动日志、health、Nacos |
| 风险 | 把空壳服务误报为调度已交付 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S2-04 Platform Management IDEA 独立启动

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | `services/platform-management`，`.run/2-platform-management.run.xml`，端口 `8083` |
| 必要性 | 发布控制与查询解析依赖该服务 |
| 前置依赖 | S1-07、MySQL `platform_management_db`、Nacos |
| 修改范围 | 无，除非 Flyway 或数据源配置失败 |
| 明确禁止 | 不重写发布状态机 |
| 验收标准 | 启动成功；Flyway 迁移完成；health UP；Nacos 注册成功。本阶段保持 Manifest / bootstrap 关闭 |
| 验收证据 | 启动日志中的 Flyway 版本、health、Nacos |
| 风险 | 打开 Manifest 后若目录不可写会启动失败 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S2-05 Ingestion IDEA 独立启动

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | `services/ingestion`，`.run/3-ingestion.run.xml`，端口 `8084` |
| 必要性 | 接入与 Outbox 是链路起点 |
| 前置依赖 | MySQL `ingestion_db`、Kafka `19092`、Nacos |
| 修改范围 | 无 |
| 明确禁止 | 不改 JSON 原文留存与幂等语义 |
| 验收标准 | 启动成功；health UP；能连 MySQL 与 Kafka；Nacos 注册成功 |
| 验收证据 | 启动日志、health、Nacos |
| 风险 | 误用 Kafka `9092` 会导致宿主机连不上 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S2-06 Pipeline IDEA 独立启动

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | `services/pipeline`，`.run/4-pipeline.run.xml`，端口 `8085` |
| 必要性 | Task Control 创建任务前要校验已发布 Pipeline 版本 |
| 前置依赖 | MySQL `pipeline_db`、`PIPELINE_DB_PASSWORD`、Nacos |
| 修改范围 | 无 |
| 明确禁止 | 不把 Pipeline 当空壳重做 |
| 验收标准 | 启动成功；Flyway 完成；health UP；Nacos 注册成功 |
| 验收证据 | 启动日志、health、Nacos |
| 风险 | 缺少 `PIPELINE_DB_PASSWORD` 会直接启动失败 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S2-07 Task Control IDEA 独立启动

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | `services/task-control`，`.run/6-task-control.run.xml`，端口 `8087` |
| 必要性 | 任务状态权威服务 |
| 前置依赖 | MySQL、Kafka、Nacos、Pipeline 已启动；`TASK_CONTROL_PIPELINE_BASE_URL` 指向 `127.0.0.1:8085` |
| 修改范围 | 无。默认空路由允许启动，只告警 |
| 明确禁止 | 不改 Inbox / Retry / DLT / fencing |
| 验收标准 | 启动成功；health UP；Nacos 注册成功。记录默认路由为空，此时接入事件还不会变成任务 |
| 验收证据 | 启动日志、health、Nacos |
| 风险 | 仍使用默认 `http://pipeline:8085` 时，后续建任务会失败 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S2-08 Worker Runtime IDEA 独立启动

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | `services/worker-runtime`，`.run/7-worker-runtime.run.xml`，端口 `8088` |
| 必要性 | 执行面进程必须能在 IDEA 下独立调试 |
| 前置依赖 | S1-07、MySQL、Kafka、Nacos、可写 `WORKER_OUTPUT_ROOT` |
| 修改范围 | 无。本阶段保持 Runner 关闭 |
| 明确禁止 | 不重写 Claim / Lease / Heartbeat |
| 验收标准 | 启动成功；health UP；Nacos 注册成功。记录 Runner 默认关闭 |
| 验收证据 | 启动日志、health、Nacos |
| 风险 | 输出目录不可写会在 Bean 初始化阶段失败 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S2-09 Data Service IDEA 独立启动

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | `services/data-service`，`.run/8-data-service.run.xml`，端口 `8089` |
| 必要性 | 查询面进程必须能独立启动 |
| 前置依赖 | S1-07、MySQL、Nacos、Platform Management；local 或 dev Profile |
| 修改范围 | 无 |
| 明确禁止 | 不重写 Reader 注册与失败关闭逻辑 |
| 验收标准 | 启动成功；health UP；Nacos 注册成功。local Profile 只启用 LOCAL_FILE；dev Profile 需同时满足 Doris Reader 与 storage-profiles 双向校验 |
| 验收证据 | 启动日志、health、Nacos |
| 风险 | local Profile 下误开 Doris，或 storage-profiles 与 Reader 不一致，会启动失败 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S2-10 Gateway IDEA 独立启动

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | `services/gateway`，`.run/9-gateway.run.xml`，端口 `8081` |
| 必要性 | 业务入口必须能在 IDEA 下独立调试 |
| 前置依赖 | Identity 已启动；`GATEWAY_IDENTITY_VERIFY_URL` 与 `IDENTITY_GATEWAY_TOKEN` 已配置；Nacos 就绪 |
| 修改范围 | 无 |
| 明确禁止 | 不重写白名单路由与入口认证 |
| 验收标准 | 启动成功；health UP；Nacos 注册成功 |
| 验收证据 | 启动日志、health、Nacos |
| 风险 | Token 为空时 `/api/**` 返回 503；Identity 地址仍是 Docker 服务名时认证不可用 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S2-11 九服务健康检查、Nacos 与服务间调用

| 字段 | 内容 |
|---|---|
| 所属阶段 | 2 |
| 当前状态 | 未验证 |
| 实际代码位置 | 九服务 `/actuator/health`；Gateway → Identity；Task Control → Pipeline；Data Service → Platform Management |
| 必要性 | 单服务起来不等于 Developer Edition 可联调 |
| 前置依赖 | S2-02 至 S2-10 |
| 修改范围 | 无 |
| 明确禁止 | 不把本任务结果写成完整数据链路已跑通 |
| 验收标准 | 9/9 health UP；Nacos 九服务齐全；无 API Key 访问 Gateway 业务接口返回 401；带合法 Key 且 Identity 可用时认证链路可到达后端。服务间地址全部走宿主机回环或 Nacos，而不是容器内主机名 |
| 验收证据 | health 汇总、Nacos 列表、401 响应、必要的内部调用日志 |
| 风险 | Nacos 中同时存在旧容器实例时，`lb://` 可能打到错误实例 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

**阶段 2 退出条件**：当前 SHA 构建结果已记录；九服务均可由 IDEA 独立启动并完成配置加载、数据库 / Kafka / Nacos 连接和 health 检查；服务间关键调用可达。Scheduler 仅记录启动成功。完整数据链路仍未在本阶段宣布跑通。

### 5.4 阶段 3：现有完整链路验证

优先使用已有代码。本阶段只证明现有 LOCAL_FILE 链路在 IDEA 模式下可复现。

目标链路：

```text
Ingestion → Kafka → Task Control → Worker Runtime → Writer
  → Accepted Result → Manifest → Validation → Publication
  → Published Pointer → Data Service Query
```

#### S3-01 准备 LOCAL_FILE 联调配置

| 字段 | 内容 |
|---|---|
| 所属阶段 | 3 |
| 当前状态 | 部分实现 |
| 实际代码位置 | Task Control `application.yml` 的 `routes: {}`；Worker Runner 开关；PM Manifest / bootstrap 开关；Pipeline 发布 API |
| 必要性 | 默认配置下接入事件不会变成任务，Worker 不领取，发布 Bean 不启用 |
| 前置依赖 | 阶段 2 退出 |
| 修改范围 | 优先只改本机 env / 本地路由配置：一条可复制 `sourceId` 路由、已发布 Pipeline、Runner + lease、Manifest、bootstrap、Mock=false。能用环境变量表达的，不改可靠性代码 |
| 明确禁止 | 不改 fencing、Inbox、Outbox、Pointer 事务；不把默认生产配置改成永久打开 POC 开关 |
| 验收标准 | 本地联调配置可复制；服务在打开开关后仍能启动；路由 `sourceId` 与请求头一致 |
| 验收证据 | 使用的 env 键名清单、Pipeline 发布结果、启动日志 |
| 风险 | 在共享 dev 库打开 Runner 可能领取到别人的任务 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S3-02 验证 LOCAL_FILE 完整链路

| 字段 | 内容 |
|---|---|
| 所属阶段 | 3 |
| 当前状态 | 未验证 |
| 实际代码位置 | Gateway / Ingestion / Task Control / Worker / Platform Management / Data Service 现有主路径 |
| 必要性 | Developer Edition 必须证明已有代码能跑通，而不是先开发新功能 |
| 前置依赖 | S3-01 |
| 修改范围 | 无。失败后只修阻塞该链路的最小配置或缺陷 |
| 明确禁止 | 不在本任务开发正式业务模型、真实来源或自动发布 |
| 验收标准 | 一条 JSON 事件经 Gateway 接入后，能形成任务、被 Worker 领取并写出 LOCAL_FILE；Accepted Result 可查询；人工调用 Manifest / Validation / Publication API 后 Pointer 可见；Data Service / Gateway 能读到对应行 |
| 验收证据 | 接入 202、taskId、Accepted Result、publication / pointer 响应、查询响应。全程使用隔离 `sourceId` 与测试数据 |
| 风险 | 误用共享已发布数据集或推进共享 Pointer |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S3-03 区分人工发布 API 与自动化发布

| 字段 | 内容 |
|---|---|
| 所属阶段 | 3 |
| 当前状态 | 部分实现 |
| 实际代码位置 | Platform Management 内部发布 API；当前没有 Accepted Result 后的自动编排 |
| 必要性 | 现有闭环依赖人工或脚本调用内部 API。把它写成自动发布会误导交付判断 |
| 前置依赖 | S3-02 |
| 修改范围 | 无代码。只在验收记录中标明发布触发方式 |
| 明确禁止 | 不把人工 curl 或 POC 脚本描述为自动化生产能力 |
| 验收标准 | 阶段 3 记录明确写出：发布由人工调用内部 API 完成；自动发布仍未实现 |
| 验收证据 | 验收记录中的步骤列表 |
| 风险 | 文档口径再次把 POC 操作写成平台自动能力 |
| 优先级 | P0 |
| 是否阻塞业务开发 | 是 |

#### S3-04 记录 POC 编排脚本的证据边界

| 字段 | 内容 |
|---|---|
| 所属阶段 | 3 |
| 当前状态 | 部分实现 |
| 实际代码位置 | `deploy/poc/ods-publication-orchestrate.sh`、`services/platform-management/.../publication/poc/` |
| 必要性 | 该脚本只服务 ODS Order POC，默认 dry-run，且依赖人工准备 Accepted Result |
| 前置依赖 | S3-02 |
| 修改范围 | 无。可选用该脚本辅助人工发布，但必须按其真实边界记录 |
| 明确禁止 | 不把该脚本升级为正式发布服务；不删除它，因为现有 POC 文档仍引用 |
| 验收标准 | 若使用脚本，记录 dry-run / `--execute`、数据集范围和人工前置步骤 |
| 验收证据 | 脚本输出摘要与人工步骤 |
| 风险 | 在共享环境执行 `--execute` 推进 Pointer |
| 优先级 | P0 |
| 是否阻塞业务开发 | 否 |

**阶段 3 退出条件**：LOCAL_FILE 链路在当前 HEAD、IDEA 九进程模式下跑通；发布方式被明确记录为人工 API 或 POC 脚本；Doris 链路尚未在本阶段宣布完成。

### 5.5 阶段 4：Doris 真实读写验证

#### S4-01 准备隔离 Doris 库与测试数据

| 字段 | 内容 |
|---|---|
| 所属阶段 | 4 |
| 当前状态 | 未验证 |
| 实际代码位置 | `compose.doris-poc.yaml`、`deploy/dev/provision-doris.sh`、`deploy/compose/doris/*.sql` |
| 必要性 | 现有 POC 表和共享 Pointer 不能被这次验证破坏 |
| 前置依赖 | 阶段 3 退出、S1-04 |
| 修改范围 | 新建隔离库或隔离表前缀；不改已发布契约 Digest |
| 明确禁止 | 不在共享 `data_platform_poc` 上做会改 Pointer 的试验，除非事先确认该库就是专用隔离环境 |
| 验收标准 | 验证目标库与共享已发布数据分离；有回滚或丢弃方案 |
| 验收证据 | 目标 JDBC URL 中的库名、建表记录 |
| 风险 | 连到 `192.168.0.198` 或 `192.168.1.50` 的共享库 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

#### S4-02 参数化写死的机器地址

| 字段 | 内容 |
|---|---|
| 所属阶段 | 4 |
| 当前状态 | 部分实现 |
| 实际代码位置 | 16 个 `DORIS_IT_ENABLED` 测试类中的 `POC_JDBC_URL`；`application-local.yml` 与 `.env.local.example` 的 `192.168.0.198`；`compose.doris-poc.override.yaml` |
| 必要性 | 写死 Alienware 地址使隔离验证和后续 CI 都无法复用现有测试 |
| 前置依赖 | S4-01 |
| 修改范围 | 最小方案：测试改为读取 `DORIS_JDBC_URL` 等环境变量，保留“目标库名必须匹配”的保护；local 默认地址改为本机或显式占位。先改测试与模板，不改 Writer / Reader 业务语义 |
| 明确禁止 | 不借参数化之名重写 Doris Writer / Reader / Verifier |
| 验收标准 | 不设置开关时测试仍跳过；设置隔离 URL 后测试指向该 URL，而不再强制 `192.168.0.198` |
| 验收证据 | 测试配置说明与一次指向隔离库的执行记录 |
| 风险 | 去掉库名保护后误连共享库 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

#### S4-03 验证 Worker Doris Writer

| 字段 | 内容 |
|---|---|
| 所属阶段 | 4 |
| 当前状态 | 未验证 |
| 实际代码位置 | `DorisOdsOrderWriter`、`DorisOdsPaymentWriter`、`DorisWorkerOutputWriter` |
| 必要性 | 代码已存在，当前 HEAD 没有真实写入证据 |
| 前置依赖 | S4-01、S4-02、阶段 3 的任务领取路径可用 |
| 修改范围 | 无，除非写入失败暴露配置缺陷 |
| 明确禁止 | 不重写 Claim 感知写入与幂等语义 |
| 验收标准 | 在隔离库中，Worker 能写入对应 POC 表，重复相同 Claim 身份保持幂等 |
| 验收证据 | 写入前后行数、task/attempt 身份、Manifest 成员 |
| 风险 | 写入共享表污染已有 POC 数据 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

#### S4-04 验证 Platform Management 物理核验

| 字段 | 内容 |
|---|---|
| 所属阶段 | 4 |
| 当前状态 | 未验证 |
| 实际代码位置 | `DorisPhysicalOutputVerifier`、`DorisPhysicalLocators` |
| 必要性 | 发布前必须能对 Doris 物理对象做真实核验 |
| 前置依赖 | S4-03 |
| 修改范围 | 无 |
| 明确禁止 | 不在本阶段做通用核验框架 |
| 验收标准 | 对隔离库中的真实写入对象，Validation 能给出通过或失败的真实结果 |
| 验收证据 | Validation 响应与核验日志 |
| 风险 | 核验 SQL 仍指向写死库名 `data_platform_poc`，隔离方案必须与此兼容或先做最小库名配置 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

#### S4-05 验证 Data Service Doris Reader 与发布后查询

| 字段 | 内容 |
|---|---|
| 所属阶段 | 4 |
| 当前状态 | 未验证 |
| 实际代码位置 | `DorisPhysicalReader`、`DorisOdsOrderPhysicalReader`、`DorisOdsPaymentPhysicalReader` |
| 必要性 | 只有写入没有回读，不能证明 Doris 链路可用 |
| 前置依赖 | S4-04 |
| 修改范围 | 无 |
| 明确禁止 | 不重写 Pointer → Contract → Reader 失败关闭 |
| 验收标准 | 隔离数据集发布后，Data Service / Gateway 能按已发布 Pointer 读到 Doris 行 |
| 验收证据 | read-resolution、查询响应、Pointer 版本 |
| 风险 | 查询打到共享已发布数据集，误判为本次写入结果 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

#### S4-06 保护共享数据与已发布 Pointer

| 字段 | 内容 |
|---|---|
| 所属阶段 | 4 |
| 当前状态 | 未验证 |
| 实际代码位置 | Platform Management Published Pointer；共享 Doris / MySQL |
| 必要性 | 阶段 4 的失败模式是污染共享环境 |
| 前置依赖 | S4-01 |
| 修改范围 | 无 |
| 明确禁止 | 不对共享 Pointer 做试验性 publish / rollback |
| 验收标准 | 验证前后，共享数据集 Pointer 与关键行数无非预期变化 |
| 验收证据 | 验证前后 Pointer 与行数对照 |
| 风险 | 使用 dev 共享库时最容易发生 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

**阶段 4 退出条件**：隔离 Doris 上完成 Writer、物理核验、Reader 和发布后查询；共享 Pointer 与共享数据未被破坏；写死地址的最小修改方案已落地或被明确记录为仍阻塞项。

### 5.6 阶段 5：纯净 Developer Edition 收敛

#### S5-01 区分正式平台能力与 POC 临时实现

| 字段 | 内容 |
|---|---|
| 所属阶段 | 5 |
| 当前状态 | 部分实现 |
| 实际代码位置 | `platform-contracts/.../poc/*`、`MockWorkerExecutor`、`PaymentObservationExecutor`、`OrderWorkerExecutor`、`publication/poc/*`、`deploy/poc/*` |
| 必要性 | 当前是正式控制面 + POC 业务链路的混合体。交付口径必须分开 |
| 前置依赖 | 阶段 3 退出；阶段 4 若本轮要交付 Doris，则一并纳入 |
| 修改范围 | 先出分类清单，再决定隔离方式 |
| 明确禁止 | 不把 POC 数据集改名为正式业务数据集来“完成纯净” |
| 验收标准 | 每项临时实现都被标为：测试设施、POC 样例、或待替换业务实现 |
| 验收证据 | 分类表 |
| 风险 | 把仍被 CI 使用的 POC bootstrap 直接删掉 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

#### S5-02 隔离 Mock / POC 生产实现并保留测试设施

| 字段 | 内容 |
|---|---|
| 所属阶段 | 5 |
| 当前状态 | 部分实现 |
| 实际代码位置 | `MockWorkerExecutor` 默认关闭；`compose.doris-poc.override.yaml` 默认 `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED=true`（`compose.worker-target.override.yaml` 已于 2026-12-26 删除） |
| 必要性 | Developer Edition 要求临时实现不作为正式生产实现。删除前必须确认测试、CI、现有链路依赖 |
| 前置依赖 | S5-01、S0-05 |
| 修改范围 | 最小方案：保持 Mock 默认关闭；修正会默认打开 Mock 的 override 说明或默认值；将临时钉任务 override 标为非交付并评估是否移出默认路径。`MockPhysicalReader` 作为查询语义复用先保留 |
| 明确禁止 | 不删除仍被单测、CI 或 LOCAL_FILE 查询路径依赖的类 |
| 验收标准 | 默认启动不走 Mock Executor；文档不再把 Mock / POC 写成正式生产实现；被保留的测试设施有明确用途 |
| 验收证据 | 默认配置核对、分类后的保留清单 |
| 风险 | 误删导致现有测试或 CI 失败 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

#### S5-03 更新入口文档与开发指南

| 字段 | 内容 |
|---|---|
| 所属阶段 | 5 |
| 当前状态 | 部分实现 |
| 实际代码位置 | 根 `README.md`、`docs/README.md`、`docs/development/idea-local-startup-guide.md`、`docs/development/business-extension-guide.md` |
| 必要性 | 程序员若只读 README 或扩展指南，会按 Compose 启动应用，并高估“已经可以直接开发真实业务” |
| 前置依赖 | 阶段 2、阶段 3 的真实结果；S1-10 |
| 修改范围 | 只更新与当前代码和本轮验证结果一致的入口说明。架构文档 04–07 的“未实现”状态按实际代码校正，但不在本任务重写架构 |
| 明确禁止 | 不把未跑通的能力写成已交付；不把阶段 6 能力写成当前可用 |
| 验收标准 | README 不再把 Compose 作为 DE 应用启动入口；IDEA 指南与当前 env / 基础设施命令一致；扩展指南区分 POC 模板与正式业务未实现项 |
| 验收证据 | 文档 diff 与相对链接检查 |
| 风险 | 文档更新再次超前于真实验证 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

#### S5-04 明确正式能力、未实现能力与后续扩展能力

| 字段 | 内容 |
|---|---|
| 所属阶段 | 5 |
| 当前状态 | 部分实现 |
| 实际代码位置 | 入口文档与本计划第 8、9、11 节 |
| 必要性 | 避免把启动成功、POC 查询、人工发布分别误报为调度、正式业务和自动发布 |
| 前置依赖 | S5-03 |
| 修改范围 | 文档 |
| 明确禁止 | 不新增与现有权威文档平行的第二套能力清单而不加链接 |
| 验收标准 | 入口文档能回答：现在能开发什么、必须遵守哪些 POC 限制、哪些能力明确未实现 |
| 验收证据 | 更新后的能力三分表 |
| 风险 | 清单与代码再次漂移 |
| 优先级 | P1 |
| 是否阻塞业务开发 | 否 |

**阶段 5 退出条件**：临时实现已分类并完成最小隔离；默认路径不走 Mock；入口文档与当前验证结果一致；正式 / 未实现 / 后续扩展边界清楚。

### 5.7 阶段 6：真实业务开发准备

本阶段全部排在现有完整链路通过之后。下列任务只立项，不在基础链路验证前开工。

#### S6-01 正式业务契约

| 字段 | 内容 |
|---|---|
| 所属阶段 | 6 |
| 当前状态 | 未实现 |
| 实际代码位置 | 当前仅有 `platform-contracts/.../poc/*` |
| 必要性 | 程序员需要正式契约才能离开 POC 模板 |
| 前置依赖 | 阶段 3 退出；建议阶段 5 文档口径已更新 |
| 修改范围 | 新建正式 dataset / contract，不改已发布 POC Digest |
| 明确禁止 | 不修改已发布 POC 契约正文 |
| 验收标准 | 正式契约可登记、可发布、Digest 稳定 |
| 验收证据 | 契约登记与发布记录 |
| 风险 | 改旧 Digest 导致已发布数据不可读 |
| 优先级 | P2 |
| 是否阻塞业务开发 | 否 |

#### S6-02 真实外部来源接入

| 字段 | 内容 |
|---|---|
| 所属阶段 | 6 |
| 当前状态 | 未实现 |
| 实际代码位置 | 当前 `IngestionEventService` 只接受 `application/json` |
| 必要性 | 真实来源如 form 报文目前进不来 |
| 前置依赖 | S6-01、阶段 3 |
| 修改范围 | Ingestion / Gateway 增量适配 |
| 明确禁止 | 不改已验收的 JSON 原文留存语义 |
| 验收标准 | 指定真实来源的报文能被接收并留下原文 |
| 验收证据 | 接入响应与原文记录 |
| 风险 | 把来源适配写进现有 JSON 主路径导致回归 |
| 优先级 | P2 |
| 是否阻塞业务开发 | 否 |

#### S6-03 来源验签、ACK 与适配

| 字段 | 内容 |
|---|---|
| 所属阶段 | 6 |
| 当前状态 | 未实现 |
| 实际代码位置 | 全仓无验签实现；`docs/integration/meituan-waimai-ingestion.md` 所描述能力尚未落地 |
| 必要性 | 真实来源通常要求验签和固定 ACK |
| 前置依赖 | S6-02 |
| 修改范围 | 来源适配层 |
| 明确禁止 | 不把未实现文档写成已交付接口 |
| 验收标准 | 验签失败拒绝；成功按来源契约 ACK |
| 验收证据 | 正反用例 |
| 风险 | 验签密钥处理不当 |
| 优先级 | P2 |
| 是否阻塞业务开发 | 否 |

#### S6-04 字段映射与标准化

| 字段 | 内容 |
|---|---|
| 所属阶段 | 6 |
| 当前状态 | 未实现 |
| 实际代码位置 | 查询侧有 `PhysicalMapping`；Executor 目前直接读 JSON 字段；Pipeline snapshot 不驱动映射 |
| 必要性 | 否则每接一个来源都要改平台处理代码 |
| 前置依赖 | S6-01、S6-02 |
| 修改范围 | 先定义最小映射契约，再接到 Worker |
| 明确禁止 | 不重写 Pipeline 注册表 |
| 验收标准 | 新增字段映射不必改控制面状态机 |
| 验收证据 | 映射配置与产出行对照 |
| 风险 | 过早做成通用 ETL 平台 |
| 优先级 | P2 |
| 是否阻塞业务开发 | 否 |

#### S6-05 正式 ODS 业务模型

| 字段 | 内容 |
|---|---|
| 所属阶段 | 6 |
| 当前状态 | 未实现 |
| 实际代码位置 | 当前只有 `ods_order_poc`、`ods_payment_poc`、`poc_events` |
| 必要性 | 现有投影不是正式订单 / 支付模型 |
| 前置依赖 | S6-01、S6-04 |
| 修改范围 | 新表、新 Writer / Reader、新核验分支 |
| 明确禁止 | 不把 POC 表直接改名为正式表并继续沿用 POC 语义 |
| 验收标准 | 正式 ODS 表可写入、核验、发布、查询 |
| 验收证据 | DDL、发布与查询记录 |
| 风险 | 与现有硬编码核验分支纠缠 |
| 优先级 | P2 |
| 是否阻塞业务开发 | 否 |

#### S6-06 订单、支付、退款业务数据

| 字段 | 内容 |
|---|---|
| 所属阶段 | 6 |
| 当前状态 | 部分实现 |
| 实际代码位置 | Ingestion 已有 `ORDER` / `PAYMENT` / `REFUND`；`OrderWorkerExecutor` 只投影 `order_id`；`PaymentObservationExecutor` 是支付观察；REFUND 无 Executor |
| 必要性 | 工程范围包含这三类业务，且退款必须关联原支付 |
| 前置依赖 | S6-05 |
| 修改范围 | 正式业务处理与关系模型 |
| 明确禁止 | 不把支付观察 POC 写成正式支付入账 |
| 验收标准 | 订单、支付可按正式模型落地；退款能关联原支付；一笔订单多笔支付可表达 |
| 验收证据 | 业务样例数据与查询结果 |
| 风险 | 在没有关系模型时提前做报表层 |
| 优先级 | P2 |
| 是否阻塞业务开发 | 否 |

#### S6-07 DWD / DIM / DWS / ADS

| 字段 | 内容 |
|---|---|
| 所属阶段 | 6 |
| 当前状态 | 未实现 |
| 实际代码位置 | 无对应表、Writer、Reader |
| 必要性 | 属于数仓分层后续建设 |
| 前置依赖 | S6-06 |
| 修改范围 | 后续专项 |
| 明确禁止 | 不在 ODS 闭环前建设分层任务 |
| 验收标准 | 单独立项后再定 |
| 验收证据 | 后续专项验收 |
| 风险 | 提前扩大范围，阻塞 Developer Edition 收口 |
| 优先级 | P2 |
| 是否阻塞业务开发 | 否 |

#### S6-08 Scheduler 业务能力

| 字段 | 内容 |
|---|---|
| 所属阶段 | 6 |
| 当前状态 | 未实现 |
| 实际代码位置 | `services/scheduler` 仅有启动类；无 XXL-JOB 依赖与 Compose |
| 必要性 | 定时触发是后续能力。当前事件驱动链路可以先不依赖它 |
| 前置依赖 | 阶段 3 退出 |
| 修改范围 | 后续专项：最小触发契约与 Task Control 的边界 |
| 明确禁止 | 不为了“九服务都有业务职责”提前接入调度；不把 Scheduler 启动成功写成调度已实现 |
| 验收标准 | 单独立项后，能按调度触发创建任务，且任务状态仍以 Task Control 为权威 |
| 验收证据 | 后续专项验收 |
| 风险 | 调度与 Task Control 职责混淆 |
| 优先级 | P2 |
| 是否阻塞业务开发 | 否 |

**阶段 6 退出条件**：本计划不把阶段 6 作为 Developer Edition 首期收口条件。阶段 6 每项完成后单独验收。

---

## 6. 任务依赖关系

### 6.1 必须串行

```text
S0-01 → S0-02 / S0-03 / S0-04 / S0-05
S0-05 → S1-01 → S1-02 → S1-03 → S1-10
S1-05 → S1-09
S1-06 → S1-07 → S1-08 → 阶段 2
阶段 1 退出 → S2-01 与九服务启动
S2-02 … S2-10 → S2-11
阶段 2 退出 → S3-01 → S3-02 → S3-03 / S3-04
阶段 3 退出 → 阶段 4
S4-01 → S4-02 → S4-03 → S4-04 → S4-05
S4-01 → S4-06
阶段 3 退出 → 阶段 5
阶段 3 与阶段 5 之后 → 阶段 6
S6-01 → S6-02 → S6-03
S6-01 → S6-04 → S6-05 → S6-06 → S6-07
```

### 6.2 可以并行

| 并行组 | 任务 | 条件 |
|---|---|---|
| 阶段 0 对照 | S0-02、S0-03、S0-04 | S0-01 完成后 |
| 阶段 1 配置 | S1-05、S1-06 | 不互相改同一文件时可并行；S1-07 等 S1-06 |
| 阶段 1 基础设施 | S1-03 与 S1-04 | MySQL / Kafka 文件与 Doris 文件独立 |
| 阶段 2 启动 | Identity 与 Scheduler 可先起 | 其余服务按数据库 / 下游依赖启动 |
| 阶段 3 记录 | S3-03 与 S3-04 | S3-02 完成后 |
| 阶段 4 保护 | S4-06 与 S4-02 之后的验证并行盯梢 | 验证全程有效 |
| 阶段 5 | S5-01 与文档草稿 | 必须以阶段 2 / 3 真实结果为准，不能先写满 |

### 6.3 关键依赖说明

- 没有 S1-02，基础设施启动仍可能误拉起应用容器。
- 没有 S1-06 / S1-07，Worker 与 Data Service 在本机很可能无法启动，或 Runner 一打开就失败。
- 没有 S3-01 的路由和开关，阶段 2 的“服务都起来了”仍然跑不通接入到任务。
- S4-04 受 `DorisPhysicalOutputVerifier` 写死 `data_platform_poc` 库名约束，隔离方案必须先对齐这一点。
- CI 在 S0-05 被确认仍依赖应用 Compose，因此 S1-10 只改 DE 入口，不删 CI 文件。

---

## 7. 每阶段验收标准

| 阶段 | 退出条件 |
|---|---|
| 0 | 基线、差距、证据有效性、未交付产物、Compose / CI 依赖全部书面确认；无代码修改 |
| 1 | 只靠基础设施 Compose 拉起 MySQL / Kafka / Nacos；无应用容器；密钥、env、可写目录、IDEA Run Configuration 就绪 |
| 2 | 当前 SHA 构建结果已记录；九服务 IDEA 启动、health、Nacos、关键服务间调用通过；Scheduler 只记启动 |
| 3 | LOCAL_FILE 完整链路在 IDEA 模式下跑通；发布方式被如实记录为人工或 POC 脚本 |
| 4 | 隔离 Doris 完成写、核验、读、发布后查询；共享 Pointer 未被破坏 |
| 5 | 临时实现已分类隔离；入口文档与真实验证一致；正式 / 未实现 / 后续扩展已分开 |
| 6 | 不作为首期 DE 收口条件；各项单独立项验收 |

---

## 8. 已有能力保护清单

以下功能绝对不能重做。只允许验证、补配置、修阻塞缺陷。

1. Gateway 白名单路由与入口 API Key 认证。
2. Identity 最小 API Key 校验与内部 verify 接口。
3. Ingestion 幂等接入、原文留存、Outbox。
4. Pipeline 定义、不可变版本、发布 / 退役内部 API。
5. Task Control 状态机、Inbox、Retry、DLT、结果接受、fencing。
6. Worker Claim、Lease、Heartbeat、Executor SPI、结果 Outbox。
7. Platform Management 发布状态机、Manifest、Validation、Published Pointer。
8. Data Service 按 Pointer 解析、Read Contract、Reader 注册失败关闭与查询执行。
9. Kafka 幂等生产与 `read_committed` 消费。
10. Flyway 分服务数据库迁移。
11. 九服务独立启动类、端口约定与现有 `.run/` 配置。

保护方式：阶段 1 到阶段 4 的修改范围默认落在 Compose、env 模板、密钥脚本、文档和测试地址参数化。若必须改 Java，先证明是阻塞缺陷，再做最小修复。

---

## 9. 暂缓事项清单

下列工作明确暂缓，不进入阶段 0 到阶段 5 的最短路径：

| 事项 | 原审计编号 | 暂缓原因 |
|---|---|---|
| Windows / 跨平台兼容 | P2-07 | 已取消交付要求 |
| Scheduler 业务调度 | P1-03 | 事件链路可先运行；启动成功不等于调度实现 |
| 完整 IAM | P1-10 | 最小 API Key 已够当前验证 |
| 真实来源 form / 验签 / ACK | P1-04 | 先跑通现有 JSON 闭环 |
| 正式订单 / 支付 / 退款模型 | P1-05、P2-14 | 先证明现有链路 |
| 字段映射与标准化 | P1-06 | 后置到阶段 6 |
| DWD / DIM / DWS / ADS | P1-07 | 不阻塞 ODS 验证 |
| 自动发布编排 | P1-08 | 阶段 3 先接受人工 API |
| 当前分支纳入 CI | P1-13 | 先完成本地 IDEA 验证；CI 改造另开，且不得先删应用 Compose |
| Redis | P2-01 | 当前闭环不依赖 |
| Platform / Resource 包边界 | P2-02 | 仅设计 |
| 物理核验通用化 | P2-03 | 新表阶段再做 |
| 稳定分页 ADR-0008 | P2-04 | 非首期阻塞 |
| 查询超时取消 ADR-0007 | P2-05 | 非首期阻塞 |
| metrics / tracing | P2-06 | 非首期阻塞 |
| Hikari 超时不一致 | P2-09 | 观察项 |
| 空 `integration-tests` 模块 | P2-10 | 骨架残留 |
| 管理 API 经 Gateway 暴露 | P3-01 | 非当前交付必需 |
| 多租户与审计日志 | P3-02 | 非当前交付必需 |
| Kubernetes | P3-03 | 非首期强制 |
| Flink / Spark / DolphinScheduler | P3-04 | 未来评估 |

可暂缓但需登记的本机事项：`.env.local` 权限、个人 env 与 example 同构。它们在 S1-09 处理，不提交 Git。

---

## 10. 最短实施顺序

按阶段顺序执行，不回头做架构重设计：

1. **S0-01 → S0-05**：冻结基线，判定证据和文件依赖。
2. **S1-01 → S1-02 → S1-03 → S1-10**：先让基础设施可独立、可健康检查地启动。
3. **S1-05 → S1-06 → S1-07 → S1-08 → S1-09**：补齐密钥、模板、目录和 IDEA 加载条件。
4. **S2-01 → 按 `.run/` 顺序启动九服务 → S2-11**：只证明能启动和联通。
5. **S3-01 → S3-02 → S3-03**：用已有代码跑通 LOCAL_FILE 闭环，并如实记录人工发布。
6. **S4-01 → S4-02 → S4-03 → S4-04 → S4-05，同时执行 S4-06**：隔离验证 Doris。
7. **S5-01 → S5-04**：收敛纯净口径和入口文档。
8. **阶段 6 全部后置**。

阶段 1 中，S1-04 Doris 启动方式确认可以和 S1-03 并行，但不插入 LOCAL_FILE 闭环之前的关键路径。  
S1-09 可与阶段 2 准备并行，但九服务启动前必须完成当前所用 env 的填写。

---

## 11. Developer Edition 最终验收清单

全部满足后，才能宣布 Developer Edition 达到本计划的首期交付目标。

### 11.1 基线与证据

- [ ] 验收记录绑定明确的分支与 HEAD。
- [ ] 历史其他 SHA 的结果未被当作本次通过证据。
- [ ] 未跟踪临时脚本未纳入交付。

### 11.2 Docker 边界

- [ ] Docker / Compose 只运行 MySQL、Kafka、Nacos、可选 Doris。
- [ ] 基础设施启动入口独立，执行后没有应用容器。
- [ ] 九个应用服务均未以 Docker / Compose 作为本次 Developer Edition 部署方式。
- [ ] CI 若仍使用应用 Compose，已被明确标为 CI 路径，并与 DE 入口分离。

### 11.3 IDEA 九服务

- [ ] Identity、Scheduler、Platform Management、Ingestion、Pipeline、Task Control、Worker Runtime、Data Service、Gateway 均可由 IDEA 独立启动和调试。
- [ ] 配置来自 EnvFile / 本机 env，数据库、Kafka、Nacos 连接成功。
- [ ] 9/9 `/actuator/health` 为 UP，Nacos 注册齐全。
- [ ] Scheduler 验收记录写明无业务调度实现。

### 11.4 完整链路

- [ ] LOCAL_FILE 链路在本基线跑通：接入 → 任务 → Worker 写出 → Accepted Result → Manifest → Validation → Publication → Pointer → 查询。
- [ ] 发布触发方式被记录为人工 API 或 POC 脚本，没有被写成自动发布。
- [ ] Doris 链路若纳入本次交付，必须在隔离库完成写、核验、读、发布后查询。
- [ ] 共享已发布 Pointer 与共享数据未被破坏。

### 11.5 配置与纯净度

- [ ] 干净环境可生成所需密钥，秘密不入库。
- [ ] 本机输出 / Manifest / 查询目录可写。
- [ ] 默认不启用 Mock Executor。
- [ ] POC / Mock 被标为临时或测试设施，没有被写成正式生产实现。
- [ ] README、IDEA 启动指南、业务扩展指南与当前入口和验证结果一致。

### 11.6 明确不纳入本次验收

- [ ] 跨平台兼容。
- [ ] Scheduler 业务调度。
- [ ] 完整 IAM。
- [ ] 真实外部来源、正式订单支付退款模型、DWD / DIM / DWS / ADS。
- [ ] 自动发布生产能力。

程序员在首期验收通过后，可以基于现有 JSON 接入和已验证控制面，按扩展指南做受控的 POC 级扩展。真实业务开发仍以阶段 6 完成为前提。

---

## 12. 任务统计

| 项 | 数量 |
|---|---|
| 阶段 | 7（阶段 0–6） |
| 任务 | 48 |
| P0 | 28 |
| P1 | 12 |
| P2 | 8 |
| 阻塞业务开发 | 28（S0-01～S3-03，以及 S1-09；S3-04 不阻塞） |

P0 任务：S0-01～S0-05，S1-01、S1-02、S1-03、S1-05、S1-06、S1-07、S1-08、S1-10，S2-01～S2-11，S3-01～S3-04。  
P1 任务：S1-04、S1-09，S4-01～S4-06，S5-01～S5-04。  
P2 任务：S6-01～S6-08。

---

## 附录 A. 本轮只读核验摘要

| 命令 / 动作 | 结果 |
|---|---|
| `git rev-parse --abbrev-ref HEAD` | `feature/idea-developer-edition` |
| `git rev-parse HEAD` | `68890f55a6cdbfc722b49cbfc80c51d689f33fbb` |
| `git status -sb` | 跟踪远端且一致；未跟踪 `deploy/dev/verify-nine-services.sh` |
| `git diff --name-status 44121f8..68890f5` | 仅新增 DE-AUDIT-02 报告 |
| 阅读 Compose / env / `.run/` / 关键 yml / CI | 完成 |
| 启动或停止服务 | 未执行 |
| `./mvnw` / 业务测试 / 连库 | 未执行 |
| 修改代码、配置、脚本、Compose、数据库 | 未执行 |
| Git 提交 | 未执行 |

## 附录 B. Compose 文件用途判断

| 文件 | 当前用途 | 本计划处理 |
|---|---|---|
| `deploy/compose/compose.infrastructure.yaml` | MySQL、Kafka、Topic 初始化 | 保留并扩展为默认基础设施入口，纳入 Nacos |
| `deploy/compose/compose.yaml` | Nacos + 九应用容器；CI 合并使用 | Nacos 迁出后，应用定义暂留给 CI；DE 文档不再把它当启动入口 |
| `deploy/compose/compose.doris-poc.yaml` | 可选本地 Doris | 保留为独立基础设施 |
| `deploy/compose/compose.doris-poc.override.yaml` | 给容器注入 Alienware Doris，默认打开 Mock | 不作为 DE 默认路径；阶段 5 处理默认 Mock |
| `deploy/compose/compose.local.override.yaml` | 覆盖 Worker runner / mock 开关 | 仅 CI / 容器路径可能使用，DE 不依赖 |
| `deploy/compose/compose.worker-target.override.yaml` | 临时钉任务，文件头要求不提交但已被跟踪 | **已于 2026-12-26 删除**（引用为 0、Task/Attempt 已失效、定向执行改由 `worker-runtime.runner.target-*` 承载） |
| `deploy/docker/Dockerfile.service` | CI 构建应用镜像 | 保留给 CI，不作为 DE 启动方式 |
