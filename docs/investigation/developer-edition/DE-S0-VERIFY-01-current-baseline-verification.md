# DE-S0-VERIFY-01 Developer Edition 当前基线快速核验

> **文档类型**：只读调查 / 阶段 0 核验记录（非权威，默认不加载）。不构成 ADR。  
> **状态**：Completed / 阶段 0 核验。  
> **核验日期**：2026-12-22  
> **核验 HEAD**：`4bff4be155a0471346e5124a56d66ad366e4117a`  
> **执行依据**：[DE-PLAN-01](DE-PLAN-01-corrected-minimal-implementation-plan.md)、[DE-REVIEW-01](DE-REVIEW-01-plan-quality-review.md)（条件通过，授权进入阶段 1）  
> **本轮明确未做**：未修改任何文件以外的本报告；未启动或停止服务；未跑测试；未迁移数据库；未提交或推送 Git。

---

## 1. Git 基线和工作区状态

| 项 | 实测 |
|---|---|
| 仓库 | `david606/data-platform`（`origin` = `git@github.com:david606/data-platform.git`） |
| 当前分支 | `feature/idea-developer-edition` |
| 本地 HEAD | `4bff4be155a0471346e5124a56d66ad366e4117a` |
| 远端跟踪分支 | `origin/feature/idea-developer-edition` |
| 远端 HEAD（本地 tracking ref） | `4bff4be155a0471346e5124a56d66ad366e4117a` |
| 与预期 `4bff4be` | **一致**（完整 SHA 如上） |
| 本地相对远端 | ahead 0 / behind 0 |
| 已跟踪改动 | 无 |
| 未跟踪可见文件 | 无（`git status --porcelain=v1 -uall` 为空） |
| stash | 0 |

本轮未执行 `git fetch`。结论基于当前本地 tracking ref，与上一轮推送后的远端 HEAD 声明一致。

磁盘上仍存在 `deploy/dev/verify-nine-services.sh`，已被 `.gitignore` 第 57 行忽略，因此不出现在 `git status` 中。该文件不是交付物，阶段 1 不得提交、删除或改名为正式脚本。

### 最近三个相关提交及文件范围

| SHA | 说明 | 文件 |
|---|---|---|
| `4bff4be` | `chore: ignore the local nine-services verification script` | `.gitignore` |
| `e059633` | `docs(investigation): add DE-REVIEW-01 plan quality review` | `docs/investigation/developer-edition/DE-REVIEW-01-plan-quality-review.md` |
| `d32ab9a` | `docs(investigation): add DE-PLAN-01 corrected minimal implementation plan` | `docs/investigation/developer-edition/DE-PLAN-01-corrected-minimal-implementation-plan.md` |

相对代码审计基线 `44121f8`，Java / Compose / 应用配置未变。后续提交只增加调查文档和 gitignore。

DE-REVIEW-01 当时记录的 HEAD 是 `d32ab9a`。本核验将其更新为 `4bff4be`。该差异是审查报告提交 + gitignore，不是代码回退。

---

## 2. 计划 / 审核文档与审核结论

`git ls-tree HEAD` 确认两份文档均在当前提交中：

- `docs/investigation/developer-edition/DE-PLAN-01-corrected-minimal-implementation-plan.md`
- `docs/investigation/developer-edition/DE-REVIEW-01-plan-quality-review.md`

DE-REVIEW-01 结论：**有条件通过。可以授权进入阶段 1。**

本核验采纳该结论，不再重开架构审查或计划评审。阶段 1 执行约束沿用 DE-REVIEW-01 第 10 节，并把其中“记录 HEAD=`d32ab9a`”替换为本核验的 `4bff4be`：

1. 阶段 1 默认走本机 Docker 基础设施 + IDEA，不走共享 dev。
2. S1-02 以“不启动应用容器”为验收；迁 Nacos 文件不是唯一合法实现。
3. 不修改保护清单中的可靠性实现。
4. 不提交、不删除被忽略的 `verify-nine-services.sh`。
5. DE-REVIEW-01 的 M4 / M5（LOCAL_FILE 三目录合一、Doris 隔离库名）不阻塞阶段 1。

---

## 3. Compose、CI 实际依赖关系

只读核对，未执行 `docker compose`。

| 文件 | 当前服务 | 阶段 1 处理 |
|---|---|---|
| `deploy/compose/compose.infrastructure.yaml` | `mysql`、`kafka`、`kafka-topic-init` | Developer Edition 默认基础设施。MySQL healthcheck 仍读未挂载的 `/run/secrets/mysql_root_password` |
| `deploy/compose/compose.yaml` | `nacos` + 九个应用：`gateway` `identity` `platform-management` `ingestion` `pipeline` `scheduler` `task-control` `worker-runtime` `data-service` | Nacos 与应用同文件。应用定义必须保留给 CI。DE 启动不得 `up` 这九个服务 |
| `deploy/compose/compose.doris-poc.yaml` | `doris` | 可选、独立项目名。阶段 1 默认不启动 |
| `deploy/docker/Dockerfile.service` | 九应用镜像构建 | 仅 CI / 容器路径使用 |
| `.github/workflows/ci.yml` | `COMPOSE_FILE=deploy/compose/compose.infrastructure.yaml:deploy/compose/compose.yaml`；`Start all services` 执行 `docker compose up -d --build` | **CI 依赖应用 Compose。不得删除 `compose.yaml` 或 `Dockerfile.service`** |

Nacos 当前定义在 `deploy/compose/compose.yaml` 第 29–58 行，端口 `8848/9848/9849`。单独解析 `compose.yaml` 会因应用 `depends_on: mysql` 失败，因此只起 Nacos 必须与 infrastructure 文件合并，并加 `--no-deps`。

阶段 1 只启动基础设施、不启动应用容器的最小命令（与 IDEA 启动指南 §3.3 及 DE-REVIEW-01 M3 一致）：

```bash
docker compose \
  -f deploy/compose/compose.infrastructure.yaml \
  --env-file deploy/compose/.env up -d mysql kafka kafka-topic-init

docker compose \
  -f deploy/compose/compose.infrastructure.yaml \
  -f deploy/compose/compose.yaml \
  --env-file deploy/compose/.env up -d --no-deps nacos
```

验收：`docker compose ps` 中没有九个应用容器；Nacos 8848/9848 可用。把 Nacos 迁入 infrastructure 文件可作为后续同一任务的可选实现，不是开工前置。

---

## 4. 阶段 1 任务与真实代码文件对应表

仅列影响阶段 1 的事项。不包含 Scheduler 业务、真实来源、正式模型和数仓。

| 任务 | 文件 | 当前事实 | 阶段 1 要做什么 |
|---|---|---|---|
| S1-01 MySQL healthcheck | `deploy/compose/compose.infrastructure.yaml` 第 26–32 行 | `MYSQL_PWD="$(cat /run/secrets/mysql_root_password)"`；`mysql` 服务无 `secrets:` | 改为读取容器环境变量 `MYSQL_ROOT_PASSWORD`。对照 `4e1d7c7` 写法。六个业务库可连通 |
| S1-02 基础设施边界 / Nacos | `compose.infrastructure.yaml`、`compose.yaml` | Nacos 与九应用同文件 | 提供不拉起应用的入口（上节命令即可）。不删除应用 Compose |
| S1-03 Kafka / Topic | `compose.infrastructure.yaml` 的 `kafka`、`kafka-topic-init` | Topic 预创建；宿主机 `19092` | 启动并确认 10 个 Topic。默认不改契约 |
| S1-04 Doris（P1，不阻塞） | `compose.doris-poc.yaml` | 独立 Compose，无 healthcheck | 阶段 1 只确认独立启动方式，默认不起 |
| S1-05 密钥脚本 | `deploy/compose/create-local-secrets.sh` | 已生成 mysql 根密码、五个业务库密码、Nacos 文件。**不生成** `pipeline_db_password`、`identity_gateway_token`、`identity_api_keys.yaml`、`platform.doris.datasource.password` | 补齐生成项；保持 secrets gitignore；重复执行不得盲目覆盖已有卷密码 |
| S1-06 env / lease | `deploy/environments/.env.local.example`、`.env.dev.example`；`services/worker-runtime/.../application.yml` 第 99–100 行 | 模板无 `WORKER_RUNTIME_RUNNER_LEASE_DURATION` / `HEARTBEAT_INTERVAL`；应用无默认值 | 在 **local** 模板补示例（如 `30s` / `5s`）。阶段 1 不默认打开 Runner |
| S1-07 本机可写目录 | `LocalWorkerOutputWriter` 默认 `/var/lib/...`；`application-local.yml` 写死同一路径；env 模板用 `<your-home>` | Worker 启动即创建输出根；Data Service `local` 也会初始化目录 | local env 给出绝对路径。三目录合一放到阶段 3，不阻塞阶段 1 启动 |
| S1-08 IDEA EnvFile | `.run/1-identity.run.xml` … `9-gateway.run.xml`、`ALL-services.run.xml` | 九个配置 EnvFile = `deploy/environments/.env.active` | 核验可加载。`select-environment.sh local` |
| S1-09 本机 env | gitignore 的 `.env.local` / `.env.dev` / `secrets/` | 个人文件不入库 | 填 local 密码与 Token；权限 `0600`。不提交 |
| S1-10 DE 入口文档 | `docs/development/idea-local-startup-guide.md` §3.3；根 `README.md` | 指南已有 `--no-deps nacos`；README 仍把 `compose.yaml` 写成开发应用编排 | 阶段 1 只改基础设施入口表述；完整口径放到阶段 5 |

CI 文件：`.github/workflows/ci.yml`。阶段 1 不改 CI trigger，不删应用 Compose。

---

## 5. 阶段 1 可直接执行的最小任务顺序

按 DE-REVIEW-01 修正后的最短路径，结合本基线：

1. **S1-01** 修 MySQL healthcheck，确认六个业务库账号可连（已有数据卷若缺库再跑 `deploy/compose/mysql/upgrade/*.sh`，不预先当独立任务）。
2. **S1-03** 与 **S1-02 并行**：Kafka Topic 初始化；用 `--no-deps nacos`（或等价入口）只起 Nacos，确认无应用容器。
3. **S1-10** 把该入口写进启动指南 / README 的基础设施节。保留 `compose.yaml` 给 CI。
4. **S1-05 → S1-06 → S1-07 → S1-08 → S1-09**：补密钥脚本、local env 的 lease/目录/宿主机地址、EnvFile、本机 `.env.local`。默认 `select-environment.sh local`。
5. S1-04 Doris 可并行确认文档，不插入关键路径。

阶段 1 允许修改的范围：`compose.infrastructure.yaml` healthcheck、基础设施启动入口（含可选 Nacos 归位）、`create-local-secrets.sh`、env 模板、本机 gitignore 文件、IDEA 启动文档中的基础设施命令。禁止改 Outbox / Inbox / Retry / DLT / Lease 语义 / fencing / Pointer。

---

## 6. 尚存阻断项

**没有阻止进入阶段 1 的阻断项。**

下列是阶段 1 **要做的缺口**，不是开工阻断：

- MySQL healthcheck 仍不可依赖。
- Nacos 仍与应用 Compose 同文件；无独立“只起基础设施”的专用 Compose 文件，但已有 `--no-deps` 命令。
- 密钥脚本缺 Pipeline / Identity / Doris 文件。
- env 模板缺 Runner lease / heartbeat。
- Data Service `local` 默认目录在本机通常不可写，需 env 覆盖。

下列明确 **不是** 阶段 1 阻断，也不得提前实施：Scheduler 业务、完整 IAM、真实来源、正式 ODS 模型、DWD/DIM/DWS/ADS、删除应用 Compose、把历史 CI 当成本 HEAD 验证。

本轮未启动 Docker、未跑 `./mvnw`、未做 health。这些不得当作通过或失败证据。

---

## 7. 是否允许进入阶段 1

**PASS：可以进入阶段 1。**

依据：

- 当前 HEAD 就是预期 `4bff4be`，与远端一致，工作区干净。
- DE-PLAN-01 与 DE-REVIEW-01 均在该 HEAD 中。
- 审核结论为有条件通过，且授权进入阶段 1；本核验完成了其中要求的缩短阶段 0。
- CI 仍依赖应用 Compose；阶段 1 已有不删除这些文件、只用基础设施入口的路径。
- 无代码级未知阻断；剩余工作就是阶段 1 任务本身。

可以直接开始阶段 1。不再增加总体审核轮次。
