# DE-REVIEW-01 DE-PLAN-01 实施计划质量审查

> **文档类型**：只读调查 / 评审记录（非权威，默认不加载）。不构成 ADR，不修改 DE-PLAN-01。  
> **状态**：Draft / 待评审。  
> **审查日期**：2026-12-22  
> **审查对象**：[DE-PLAN-01 纠偏与最小实施计划](DE-PLAN-01-corrected-minimal-implementation-plan.md)（提交 `d32ab9a49c40f87f3fef75fd73cfd679cd4a43d9`）  
> **对照审计**：[DE-AUDIT-02](DE-AUDIT-02-latest-baseline-feature-gap-assessment.md)  
> **审查方式**：Git 基线核验 + 计划全文阅读 + 对照当前代码抽查关键路径。  
> **本轮明确未做**：未修改 Java / 配置 / Compose / 脚本 / 数据库 / 计划文档；未启动或停止服务；未运行有副作用的测试；未提交或删除 `deploy/dev/verify-nine-services.sh`；未提交 Git。

---

## 1. 总体结论

**有条件通过。**

DE-PLAN-01 已经把 Developer Edition 的最高执行基线转成可分阶段执行的计划，方向正确：先证明已有工程能运行，再补最小缺口，最后才扩展正式业务。它纠正了 DE-AUDIT-02 中过宽的 P1、跨平台、Scheduler / IAM / 数仓提前，以及把历史 SHA 当成本基线证据的问题。关键文件路径、模块职责和“已实现 / 未验证 / 未实现”三分法，与当前代码一致。

它还不能当作无注释的施工说明书。计划自身的 Git 元数据已经过期；阶段 1 的 Nacos 改造写成了“迁文件”而不是“不拉起应用容器”这一验收目标；阶段 2 没有钉死 local Docker 作为默认路径；阶段 3 / 4 的联调约束写得不够硬，按现有 env 模板或“新建隔离库”字面执行会失败。

这些是计划修订与执行约束，不是推倒重来。不必增加新的平台能力任务，也不必重写控制面。

**可以授权进入阶段 1**，前提见第 7 节。

---

## 2. 本轮基线

| 项 | 实测 |
|---|---|
| 仓库 | `david606/data-platform` |
| 分支 | `feature/idea-developer-edition` |
| 审查 HEAD | `d32ab9a49c40f87f3fef75fd73cfd679cd4a43d9` |
| 上游 | `origin/feature/idea-developer-edition` 仍停在 `68890f5`；本地超前 1 个提交 |
| 工作区已跟踪改动 | 无 |
| 未跟踪 | `deploy/dev/verify-nine-services.sh`（保持未跟踪，本轮未提交、未删除） |
| stash | 0 |
| 代码相对 `44121f8` | 仅两份调查文档：DE-AUDIT-02、DE-PLAN-01。Java / Compose / 配置未变 |

计划 §4.1 仍写 HEAD 为 `68890f5`，附录 A 仍写“未提交 Git”。这在编制当时成立，对当前 `d32ab9a` 已过期。阶段 0 必须按实施当日重做，不能把计划正文当 Git 事实。

---

## 3. 对 DE-AUDIT-02 纠偏是否到位

| 纠偏项 | 判断 |
|---|---|
| 去掉跨平台验收（C-01） | 到位。验收清单 11.6 已排除 |
| Docker 只部署基础设施（C-02） | 到位，且升为硬性验收。CI 应用 Compose 明确暂留 |
| Scheduler / IAM / 真实来源 / 数仓后置（C-03～C-06、C-11） | 到位。均在阶段 6 / P2 或暂缓清单 |
| 本基线未验证不等于代码缺陷（C-07、C-10） | 到位。历史 CI、2026-12-21 冒烟、`4e1d7c7` 均标无效 |
| 本机目录可写不是跨平台需求（C-08） | 到位 |
| 远端跟踪过期事实（C-09） | 纠偏正确。当前分支已跟踪远端；CI 仍不监听本分支，计划把它留在暂缓清单合理 |
| 不因纯净度先删 POC（C-12） | 到位。阶段 3 还要使用 bootstrap；S5-02 禁止删除被测试 / CI / 查询路径依赖的类 |
| 人工发布不得写成自动生产（C-14） | 到位 |
| P0/P1 去重（C-15） | 大体到位。S3-04 仍被标 P0，偏高 |

未把未验证误判为未实现：Pipeline、Claim/Lease、Doris Writer/Reader、IDEA `.run/` 均按“代码已在、本基线未跑”处理。Scheduler 业务能力才标未实现。这一点符合代码。

---

## 4. 代码抽查结果

下列计划陈述与当前代码一致：

| 计划判断 | 代码事实 |
|---|---|
| MySQL healthcheck 读未挂载密钥 | `deploy/compose/compose.infrastructure.yaml` 第 29 行仍是 `cat /run/secrets/mysql_root_password`；`mysql` 服务无 `secrets:` |
| Nacos 与九应用同文件 | `deploy/compose/compose.yaml` 同时定义 `nacos` 与 gateway…data-service |
| 密钥脚本缺 Pipeline / Identity / Doris | `create-local-secrets.sh` 生成 MySQL 根密码和五个业务库密码、Nacos 文件；不生成 `pipeline_db_password`、`identity_gateway_token`、`identity_api_keys.yaml`、`platform.doris.datasource.password` |
| env 模板缺 lease / heartbeat | `.env.local.example` / `.env.dev.example` 无 `WORKER_RUNTIME_RUNNER_LEASE_DURATION` / `HEARTBEAT_INTERVAL` |
| 默认路由空、Runner / Manifest / bootstrap 关闭 | Task Control `routes: {}`；Worker `runner.enabled` 默认 false；PM 两个开关默认 false |
| Data Service `local` 写死不可写根目录 | `application-local.yml`：`local-file-root: /var/lib/data-platform/worker-output` |
| 宿主机默认 Docker 服务名 | Gateway `http://identity:8082/...`；Task Control `http://pipeline:8085` |
| Scheduler 空壳 | 仅 `Application.java`，无 XXL-JOB |
| CI 仍起九应用容器 | `.github/workflows/ci.yml`：`COMPOSE_FILE=compose.infrastructure.yaml:compose.yaml`，`docker compose up -d --build` |
| 保护清单中的类存在 | `CallerAuthenticationFilter`、`ApiKeyAuthenticationService`、`IngestionOutboxPublisher`、`PipelineDefinitionController` / `PipelineDefinitionService`、`TaskExecutionService`、`TaskExecutionInboxService`、`TaskExecutionDeadLetterService`、`WorkerExecutionClaimRepository`、`WorkerExecutionRunner`、`WorkerExecutionPollingLoop`、`QueryExecutionController`、`PublishedDatasetReadResolutionController`、`DorisPhysicalOutputVerifier` |

LOCAL_FILE 写出路径也已核对：`platform.doris.enabled=false` 时，ClaimAware Writer 是 `LocalWorkerOutputWriter` 别名；`OrderWorkerExecutor` 产出含 `order_id` 的 JSON；`WorkerOutputContentContract` 允许未知字段。因此阶段 3 保持 `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED=false` 可以走 LOCAL_FILE，不必打开 Mock。这与当前 CI 口径一致，也与计划“默认不走 Mock”一致。

---

## 5. 必须修正的问题

不要求新增任务。应修订对应任务的验收标准 / 修改范围后再继续该阶段。

### M1. 计划 Git 元数据过期（阶段 0）

计划 §4.1 / 附录 A 仍写 HEAD `68890f5`、未提交 Git。当前 HEAD 已是 `d32ab9a`。

修订：实施开始时按 S0-01 重记分支、HEAD、工作区。不要把计划正文当实施日事实。代码基线仍是 `44121f8`。

### M2. 阶段 2 默认环境必须钉死为 local Docker（阶段 1 起约束）

当前本机 `.env.active` 指向 `.env.dev`。`application-dev.yml` 默认 `DORIS_ENABLED=true`，Data Service 声明三条 Doris storage-profile。若阶段 2 沿用 dev，Data Service 启动依赖共享 Doris `192.168.1.50:9030`，这不是 Developer Edition 的基础设施边界。

修订：阶段 1 / 2 默认路径为 `select-environment.sh local` + 本机 Docker MySQL / Kafka / Nacos。共享 dev 集群只作可选对照，不作为阶段 2 退出条件。

### M3. S1-02 的验收目标写偏了

硬性要求是：启动基础设施不得拉起任何应用容器。现有最小命令已经能做到：

```bash
docker compose -f deploy/compose/compose.infrastructure.yaml --env-file deploy/compose/.env up -d mysql kafka kafka-topic-init
docker compose -f deploy/compose/compose.infrastructure.yaml -f deploy/compose/compose.yaml --env-file deploy/compose/.env up -d --no-deps nacos
```

把 Nacos 迁入 `compose.infrastructure.yaml` 是更干净的实现，但不是唯一实现，且要同步处理 `compose.yaml` 去重、secrets、`depends_on` 和 CI 的 `COMPOSE_FILE`。

修订：S1-02 验收改为“只使用文档规定的基础设施入口后，`docker compose ps` 中没有九个应用容器；Nacos 8848/9848 可用”。迁文件可以作为同一任务的首选实现，失败时允许保留 `--no-deps nacos`，但不得把“文件搬家”本身当成目标。

### M4. 阶段 3 未写死 LOCAL_FILE 联调三条件（进入阶段 3 前必须补进计划）

按当前模板字面执行，闭环会断：

1. `.env.local.example` 把 `WORKER_OUTPUT_ROOT`、`PLATFORM_MANIFEST_ROOT`、`PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` 分成三个目录。PM 读 Manifest、Data Service 读对象，三者必须同一绝对路径。
2. LOCAL_FILE 查询对象是 `dataset.poc.orders` + `local-worker-output-v1`。`dataset.poc.ods-orders` 走 Doris，不是阶段 3。
3. 阶段 3 必须 `DORIS_ENABLED=false`。否则 ClaimAware Writer 切到 Doris Adapter，LOCAL_FILE 闭环被绕开。
4. `OrderWorkerExecutor` 要求原文 JSON 含文本字段 `order_id`，不是 `orderId`。
5. `sourceId` 含 `.` / `:` / `-` 时不能靠环境变量配路由。应使用简单 key，例如 `localdev`。

修订：把以上五条写入 S3-01 / S3-02 验收标准。不要为此新开任务。

### M5. 阶段 4 “新建隔离库”会撞上写死库名（进入阶段 4 前必须补进计划）

`DorisPhysicalOutputVerifier` 的 SQL 写死 `data_platform_poc.poc_events` / `ods_order_poc` / `ods_payment_poc`。S4-01 写“新建隔离库或隔离表前缀”若被理解成改库名，Writer / Verifier / Reader 会一起失败。

修订：默认隔离方式是独立 Doris 实例（`compose.doris-poc.yaml`），库名仍用 `data_platform_poc`，用独立实例和独立测试身份隔离，不碰共享 Pointer。不要先改库名。

---

## 6. 可优化但不阻塞的问题

1. 阶段 0 的五条 P0 可合并成一张核验清单，不必拆成五个工单。
2. S3-04（记录 POC 脚本边界）应降为 P1。它不阻塞链路，与 S3-03 部分重复。
3. S1-10 与 S5-03 都会改 README。阶段 1 只改基础设施入口；口径、POC/正式三分表放到阶段 5。
4. S2-01 把 `./mvnw -B -ntp clean verify` 作为 IDEA 启动前置偏重。集成测试依赖真实 MySQL / Kafka。建议拆成：先编译 / 打包以启动 IDEA；verify 记录真实结果，失败只开最小修复，不重写模块。
5. S1-01 → S1-02 不必串行。healthcheck 与 Nacos 入口可并行。
6. `ALL-services` Compound 不是阶段 2 退出条件。保持可选即可。
7. S1-07 改 `application-local.yml` 有价值，但 EnvFile 注入 `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` 时 Spring 环境变量通常已能覆盖。优先保证 env 绝对路径；改 yaml 占位符作为防漏。
8. 计划未写已有 MySQL 数据卷要跑 `deploy/compose/mysql/upgrade/*.sh`。S1-01“六个业务库可连通”已覆盖结果，实施时按失败再执行 upgrade，不必新任务。

---

## 7. 错误或重复任务

| 项 | 说明 |
|---|---|
| 无错误的能力重做任务 | 保护清单覆盖 Outbox、Inbox、Retry/DLT、Lease、Heartbeat、fencing、Published Pointer。阶段 1–4 默认只动 Compose / env / 密钥 / 文档 / 测试地址 |
| S3-03 与 S3-04 | 都在记录“发布不是自动生产能力”。保留 S3-03；S3-04 降级或并入验收记录 |
| S1-10 与 S5-03 的 README | 重复入口文档工作，按第 6.3 条切开 |
| 无“未验证当成未实现” | Pipeline、Doris、IDEA 启动均未被标成未实现 |
| 无过早删除 POC 的任务 | 阶段 5 明确禁止删除仍被依赖的代码；阶段 3 还依赖 POC bootstrap 与 `dataset.poc.orders` |

---

## 8. 缺失的关键任务

没有缺失到需要新增编号的任务。缺的是已有任务的硬约束，见 M2–M5。

明确不需要补的项：

- Scheduler 业务调度、完整 IAM、DWD/DIM/DWS/ADS、真实来源、自动发布：已正确后置。
- 跨平台兼容、备份：不在范围。
- Retry 进程重启恢复：属于可靠性回归，不是 Developer Edition 最短路径。
- 把 `verify-nine-services.sh` 正式化：文件头已写不提交；S0-04 已排除。

九服务 IDEA 启动（S2-02～S2-11）和 LOCAL_FILE 完整链路（S3-01～S3-02）均已在计划中，没有遗漏。

---

## 9. 修正后的最短实施顺序

不改阶段顺序。只把上述约束嵌进去：

1. **缩短的阶段 0**：确认 HEAD=`d32ab9a`，代码仍等于 `44121f8`，未跟踪脚本不入库，Compose/CI 依赖仍有效。
2. **S1-01**：修 MySQL healthcheck，六个业务库可连通。
3. **S1-02 / S1-03 / S1-10**：形成不会拉起应用容器的基础设施入口（迁 Nacos 或 `--no-deps nacos` 均可）；Kafka Topic 就绪。
4. **S1-05～S1-09**：密钥、lease、可写目录、`.env.local`、Run Configuration。默认 `select-environment.sh local`。
5. **S2-01 编译 + 九服务 IDEA 启动 + S2-11**。Scheduler 只记进程可运行。verify 记录真实结果，但不为无关 IT 失败重写平台。
6. **S3-01 / S3-02**：`DORIS_ENABLED=false`，三目录合一，简单 `sourceId`，`order_id` 报文，查询 `dataset.poc.orders`。发布记为人工 API。
7. **阶段 4**：独立 Doris 实例，库名保持 `data_platform_poc`，参数化测试地址，不碰共享 Pointer。
8. **阶段 5**：分类隔离 POC / Mock，更新入口文档。
9. **阶段 6 全部后置**。

---

## 10. 是否可以授权进入阶段 1

**可以。**

进入条件：

1. 先做缩短的阶段 0，记录当前 HEAD=`d32ab9a`。
2. 阶段 1 默认目标是本机 Docker 基础设施 + IDEA，不是共享 dev。
3. S1-02 以“不启动应用容器”为验收，不把迁文件当成唯一合法实现。
4. 不修改保护清单中的可靠性实现。
5. 不提交、不删除 `deploy/dev/verify-nine-services.sh`。
6. M4 / M5 必须在进入阶段 3 / 4 前写进计划或实施记录，不阻塞阶段 1 开工。

阶段 1 允许修改的范围仍限于：`compose.infrastructure.yaml` healthcheck、基础设施入口（含可选的 Nacos 归位）、`create-local-secrets.sh`、env 模板、本机 gitignore 文件、IDEA 启动文档中的基础设施命令。

---

## 11. 当前 Git 状态

```text
分支：feature/idea-developer-edition
HEAD：d32ab9a49c40f87f3fef75fd73cfd679cd4a43d9
相对 origin/feature/idea-developer-edition：ahead 1
已跟踪改动：无
未跟踪：deploy/dev/verify-nine-services.sh
```

本审查只新增本文件。计划文档未改。未提交 Git。
