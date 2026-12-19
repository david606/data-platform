# S5-01 真实 Doris E2E CI 建设可行性评估

> 文档类型：调查记录（非权威，默认不加载），不构成 ADR，不冻结任何 CI 或 Doris 方案。
> 状态：Proposed（建议，待授权）。本文件只做只读调查与结论输出，未修改任何代码、测试、Workflow、Compose 或数据库。
> 调查日期：2026-12-19
> 调查基线：分支 `feature/data-service-doris-reader`，HEAD `f900c08890b8ed1f143668782612e168b241ad2b`，工作区干净，与 `origin/feature/data-service-doris-reader` 同步（0 ahead / 0 behind）。
> 调查方式：Git 仓库静态阅读 + GitHub Actions 运行记录只读查询 + Docker Hub 公开镜像元数据查询。**未连接任何 Doris 实例，未启动容器，未执行 E2E，未创建或发布 Dataset，未修改任何 Published Pointer。**
> 关联权威文档：[数据写入与数据集发布架构专项 V1.0](../architecture/05-data-write-and-publication.md)、[Dataset Publication Control 接口与状态机契约 V1.2](../architecture/06-dataset-publication-control-contract.md)、[ADR-0005](../decisions/ADR-0005-dataset-write-and-publication-protocol.md)。

---

## 1. 结论摘要

| 问题 | 结论 |
|---|---|
| 是否建议建设真实 Doris E2E CI | **建议建设**，但限定为「独立、非阻塞、可手动/定时触发的专用 Workflow」，不并入现有 PR 门禁 |
| 首选方案 | **方案 A + C 组合**：GitHub-hosted `ubuntu-latest` 上启动一次性 Doris 容器，放在独立 Workflow 中，不进入 `ci.yml` 主链路 |
| 是否纳入每次 PR | **否**。默认手动触发 + 每日定时；仅在改动命中 Doris 相关路径时可选触发。稳定运行 2–4 周后再评估是否升为 PR 必过项 |
| 是否需要独立环境/专用 Runner | **需要独立环境（一次性容器），不需要专用 Runner**。仓库当前没有任何 self-hosted runner，且仓库为公开仓库，引入 self-hosted runner 会带来明确的代码执行安全风险 |
| 最小可行范围 | 一个 Compose override（去 arm64 固定、改容器内地址）+ 一份 Doris 引导 DDL + 一个新 Workflow + 9 个测试类的目标地址参数化。**不改生产代码路径** |
| 现在不值得做的事 | 多 BE/高可用、容量与性能基线（DORIS-11）、Stream Load、权限隔离矩阵（DORIS-10）、Doris E2E 进 PR 必过门禁、self-hosted runner、Flink/Spark |
| 最大阻碍（非技术选型，而是代码耦合） | 9 个 Doris 集成测试类把目标地址硬编码为 `jdbc:mysql://192.168.0.198:9030/data_platform_poc` 并在不符时主动中止；不做参数化，任何 CI 容器方案都无法复用这些测试 |

**一句话结论**：技术上可行、成本上几乎为零（公开仓库的标准 Runner 不计费），真正的成本是「测试目标地址参数化 + Doris 引导数据准备 + 稳定性观测」，因此应当做，但应当先做成一个独立的、允许失败的探针 Workflow，而不是立刻变成阻塞门禁。

---

## 2. 当前 CI 实况（仓库证据）

### 2.1 Workflow 结构

只有一个 Workflow：[`.github/workflows/ci.yml`](../../.github/workflows/ci.yml)，`name: build`，单 Job `verify`，`runs-on: ubuntu-latest`。

- 触发：`push` / `pull_request`，分支白名单 `main`、`feat/08-04c-http-client-adr`、`architecture/data-write-publication-v1`、`feature/data-service-doris-reader`。
- 并发：`concurrency: maven-verify-${{ github.ref }}`，`cancel-in-progress: true`。
- 权限：`contents: read`（最小权限，正确）。
- 凭证：全部为**每次运行临时生成**的 CI 一次性值，不读 GitHub Secrets（`NACOS_ADMIN_PASSWORD`、`CI_GATEWAY_API_KEY` 均 `openssl rand` 生成后 `::add-mask::`）。

### 2.2 Compose 组成

```yaml
COMPOSE_FILE: deploy/compose/compose.infrastructure.yaml:deploy/compose/compose.yaml
```

| 文件 | 提供的服务 |
|---|---|
| `compose.infrastructure.yaml` | `mysql`（mysql:8.0.46）、`kafka`（apache/kafka:4.1.2）、`kafka-topic-init`（建 10 个 Topic） |
| `compose.yaml` | `nacos`（v2.5.1，启用认证）、9 个应用服务（gateway / identity / platform-management / ingestion / pipeline / scheduler / task-control / worker-runtime / data-service） |

**当前 CI 启动 MySQL、Kafka、Nacos —— 三者都启动，并且都做了真实健康/认证校验。** 但 **不启动 Doris**。

### 2.3 为什么当前 CI 没有 Doris

四个独立原因，缺一不可：

1. **Compose 组合里没有 Doris。** `COMPOSE_FILE` 只拼接 infrastructure + compose 两个文件；`compose.doris-poc.yaml` 从未被 CI 引用。
2. **唯一的 Doris 配置指向局域网主机。** `compose.doris-poc.override.yaml` 三个服务的 `PLATFORM_DORIS_DATASOURCE_URL` 全部是 `jdbc:mysql://192.168.0.198:9030/data_platform_poc`，这是开发者局域网内的 Alienware 机器，GitHub-hosted runner 不可达。
3. **测试默认关闭。** 14 个 Doris 集成测试类统一使用 `@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")`，CI 未设置该变量，全部 Skip。
4. **应用侧安全默认值。** `services/*/src/main/resources/application.yml` 中 `platform.doris.enabled: false`，`services/data-service/.../application.yml` 中 `storage-profiles: []`。即使容器里有 Doris，默认也不会连接。

`docs/integration/ods-v2-order-query-onboarding.md` 第 12 节已明确记录这一点：

> 当前 CI 的 Compose 配置只启动 `compose.infrastructure.yaml` 与 `compose.yaml`，不包含 Doris。因此 ODS v2 的真实端到端链路（含 Doris 读写）**仅在本地环境验证过，尚未纳入 CI 自动化验证**。

### 2.4 当前 CI 的时间与资源实况

以最近一次成功运行 [Run 50495799672](https://github.com/david606/data-platform/actions/runs/50495799672)（HEAD 的父提交 `dfc20b4`）为例，Job 总时长 **10 分 42 秒**（13:56:49 → 14:07:31）：

| 阶段 | 耗时 | 说明 |
|---|---:|---|
| Set up job / Checkout / Java 21 | ~4s | Maven 缓存命中 |
| 生成临时 Secret 文件 | 1s | openssl 生成 Nacos JWT、API Key |
| 启动 MySQL + 健康检查 | 37s | 健康检查含 6 个库 + 5 个账号连通性，且要求连续两次通过 |
| 建库/升级脚本（幂等校验） | 3s | 4 个 provision 步骤，其中 2 个故意重复执行验证幂等 |
| 启动 Kafka + 建 10 个 Topic | 51s | 轮询 `kafka-topic-init` 退出码 |
| `./mvnw -B -ntp clean verify` | **2m 39s** | 全量 Reactor 测试 |
| 启动 Nacos + 认证边界校验 | 19s | 未认证 403 / 已认证 200 |
| `docker compose up -d --build`（9 服务） | **3m 14s** | 含 9 个镜像的 Maven 打包与镜像构建 |
| 9 服务 readiness + Nacos 注册 | 15s | |
| Gateway 认证边界 | 1s | |
| Ingestion → Task Control → Worker Runtime E2E | 60s | |
| Task Control 重启后重试恢复 | **79s** | 含两次 stop/start 与 90 次轮询 |
| Task Control → Worker Runtime → Write Intent → Manifest → Validation → Publication → Pointer → Data Service | 17s | **这条链路已完整存在** |
| 收尾（日志、down、清 secret） | ~3s | `if: always()` |

另有 3 次失败运行（12:05、12:18 附近）证明该 Job 已有真实抖动面：Nacos 认证与 Gateway 凭证装配曾连续失败。

**关键观察**：Job 中已经存在一条完整的「Worker 输出 → Manifest → Validation → Publication → Published Pointer → Data Service 查询」E2E，只是存储实现是 `LOCAL_FILE`（`localmanifest://` / `localobject://`）。**Doris E2E 不是从零新建链路，而是把这条既有链路的存储 Profile 从 LOCAL_FILE 换成 DORIS。**

### 2.5 公开仓库带来的成本事实

`gh repo view` 结果为 `visibility: PUBLIC`、`isPrivate: false`。按 GitHub 公开仓库策略，标准 GitHub-hosted runner 的分钟数不计费。因此**方案 A 的直接运行成本约为 0**，成本项只剩 CI 排队时间与稳定性维护。这一点显著改变了方案比较的权重。

---

## 3. Doris 测试环境实况（仓库证据）

### 3.1 `compose.doris-poc.yaml`（独立本地 POC）

| 项 | 实际定义 | 对 CI 的影响 |
|---|---|---|
| 镜像 | `apache/doris:all-in-one-4.1.5`（版本固定，良好） | 可用；Docker Hub 显示 `amd64` 与 `arm64` 双架构，镜像约 **2.2 GiB** |
| 架构 | **`platform: linux/arm64` 硬固定** | **CI 阻碍**：`ubuntu-latest` 是 amd64，该字段会强制走 QEMU 模拟或直接失败。必须 override 掉 |
| 资源 | `cpus: 4.0`、`mem_limit: 4g`、`FE_HEAP=1024m`、`BE_HEAP=512m`、`BE_CONFIG_EXTRA=mem_limit = 40%` | 与标准 Runner（4 vCPU / 16 GiB）量级匹配，但会与 MySQL+Kafka+Nacos+9 服务争抢资源 |
| 端口 | `127.0.0.1:9030/8030/8040`，仅回环 | 对 CI 安全，但意味着**只能从宿主机访问，不能从容器网络按服务名访问** |
| 健康检查 | **文件中未定义 `healthcheck`** | 无法直接使用 `--wait`；需自行探测 `9030` 或 `8030` 就绪。文档第 14.2 节称「镜像内置健康检查」，但**该说法在仓库中无配置证据，需实测确认** |
| 持久化 | 两个命名卷 `doris-poc-fe-meta` / `doris-poc-be-storage` | 对 CI 反而是优点：可用 `down -v` 或直接用匿名卷实现「跑完即销毁」 |
| 拓扑 | 单容器 1 FE + 1 BE，单副本 | 只适合功能正确性，不能支撑 DORIS-11 容量性能结论 |
| 网络 | 独立 bridge `data-platform-doris-poc-network` | **不与平台默认网络互通**，服务无法按服务名访问 Doris |

**结论**：该文件是「开发者本机功能 POC」的配置，**不能原样复用到 CI**。复用需要三处 override：去 arm64、并入平台网络、地址改为容器内可达。

### 3.2 `compose.doris-poc.override.yaml`（三个服务接入 Doris）

- 启用 `platform-management`、`worker-runtime`、`data-service` 三个服务的 `PLATFORM_DORIS_ENABLED=true`，各自独立 DataSource（不共享连接池，符合架构约束）。
- `data-service` 用 `SPRING_APPLICATION_JSON` 显式声明 3 个 storage-profile：`local-worker-output-v1`、`doris-poc-events-v1`、`doris-ods-order-poc-v1`。
- **`WORKER_RUNTIME_RUNNER_ENABLED: "false"` 且 `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED: "true"`**，并固定了某个具体 `TARGET_TASK_ID` / `TARGET_ATTEMPT_ID`。这些是本地人工操作留下的固定身份，**CI 必须覆盖**。
- 密码走 Compose secret 文件 `platform.doris.datasource.password`，未入库（`.gitignore` 第 56 行覆盖 `deploy/compose/secrets/`）。
- `services/data-service/.../ComposeDorisPocOverrideConfigurationTest` 已用单测锁定了该文件的关键约束（3 个 profile、Runner 关闭、默认 Compose 不含 `192.168.0.198`）。**任何 CI override 都必须继续满足这些断言，否则现有单测会失败。**

### 3.3 版本与镜像固定策略

- 版本固定良好：`apache/doris:all-in-one-4.1.5`，不使用 `latest`。
- 但**实际被验证过的 Doris 并不是这个镜像**。`docs/investigation/doris-adapter/03-physical-version-isolation-poc-spec.md` 第 15.1 节记录：S3 阶段真实写入实测连接的是 `192.168.0.198:9030`，`SHOW FRONTENDS` 版本为 **`doris-4.0.7-rc02-35854e7e92a`**，FE 地址 `172.30.80.2`，且本机 `127.0.0.1:9030` 未监听 —— **即已验证环境与 `compose.doris-poc.yaml` 的 4.1.5 镜像不是同一个东西**。
- 这是本评估最重要的技术风险之一：**若 CI 使用 4.1.5 容器，则 CI 验证的是「另一个 Doris 版本」，不能宣称等价于 S3-02 的既有结论。** 需要显式决定：CI 用 4.1.5（对齐 compose）还是 4.0.7（对齐既有证据），并记录版本差异。

### 3.4 资源、启动耗时、稳定性

| 项 | 仓库证据 | 判断 |
|---|---|---|
| 镜像大小 | 2.2 GiB（Docker Hub 公开元数据） | 首次拉取在 CI 中可能 30s–2min，需计入时间预算 |
| 启动耗时 | **无仓库证据**。文档第 14.4 节明确写「尚未在用户 Mac 上拉取镜像、启动容器或核验 FE/BE 健康状态」 | **必须实测**，不得假设 |
| 运行稳定性 | 无仓库证据 | 需在独立 Workflow 中观测 2–4 周 |
| 磁盘占用 | 镜像 2.2 GiB + FE/BE 数据卷 + 既有 MySQL/Kafka/Nacos/9 服务镜像 + Maven 依赖 | **最高风险项**，见第 7 节 |

### 3.5 CI 无法直接复用的本地依赖（明确清单）

| 本地依赖 | 位置 | CI 阻塞原因 |
|---|---|---|
| Alienware Doris `192.168.0.198:9030` | 9 个测试类的 `POC_JDBC_URL` 常量 + 3 处 override | GitHub-hosted runner 不可达 |
| 测试目标地址硬断言 | 9 个测试类在 `static {}` 中比对完整 URL，不符即 `IllegalStateException` | 换任何地址都会主动中止 |
| `worker_runtime_claim_aware_it_db` | `ClaimAwareDorisAdapterSuccess/InsertFailureIntegrationTest` 默认 URL | **`deploy/compose/mysql/init` 与 `upgrade` 脚本均未创建该库**（已核对，NOT PROVISIONED） |
| `data_platform_poc.poc_events` DDL | **仓库无 DDL 文件**，只有文档中的 `SHOW CREATE TABLE` 输出 | 新 Doris 实例上该表不存在，Worker 写入会直接失败 |
| `data_platform_poc.ods_order_poc` DDL | `deploy/compose/doris/ods_order_poc.sql` 存在 | **但没有任何脚本自动应用它**，只能手工执行 |
| 固定 POC 身份 | `DorisWorkerOutputWriterAdapterIntegrationTest` 用 `dorisadpconfirmv20001` 等固定身份，且「内容不同则中止」 | 需要跨模块执行顺序：worker-runtime 先写，PM/Data Service 后读 |

---

## 4. E2E 测试能力盘点

### 4.1 可复用的自动化测试（14 个 `DORIS_IT_ENABLED` 门控类）

| 模块 | 测试类 | 能力 | 可复用性 |
|---|---|---|---|
| worker-runtime | `DorisConnectionIntegrationTest` | 连通性、版本、当前库 | ✅ 仅需地址参数化（无硬断言） |
| worker-runtime | `DorisWorkerOutputWriterIntegrationTest` | `poc_events` 原生写入/读取 | ✅ 无硬断言 |
| worker-runtime | `DorisWorkerOutputWriterAdapterIntegrationTest` | 真实 MySQL 登记 + Doris 写入 + 本地 Manifest，含重试幂等与内容冲突拒绝 | ⚠️ 需地址参数化 + 固定身份 |
| worker-runtime | `DorisOdsOrderWriterAdapterIntegrationTest` | ODS 表写入、同内容重试、不同内容拒绝、跨 Claim 同订单号、INSERT 异常后读回确认 | ⚠️ 需地址参数化 + ODS DDL |
| worker-runtime | `ClaimAwareDorisAdapterSuccess/InsertFailureIntegrationTest` | 真实 Claim 领取 → Spring 选出 Doris Adapter → 结果提交 | ⚠️ 需地址参数化 + **缺失的 MySQL 库** |
| worker-runtime | `DorisWorkerOutputWriterAdapterConcurrency/UncertainInsert/AmbiguousReadBack/InsertAndReadBackFailureIntegrationTest` | 并发、不确定写入、歧义读回、双重失败 | ⚠️ 需地址参数化 |
| platform-management | `DorisPhysicalOutputVerifierV2IntegrationTest` | v2 内容契约物理校验、摘要/行数漂移拒绝、不可达时 INDETERMINATE | ⚠️ 依赖 worker-runtime 先写入固定身份 |
| platform-management | `DorisPhysicalOutputVerifierOdsOrderIntegrationTest` | ODS Schema + 规范化行摘要校验 | ⚠️ 需地址参数化（硬断言完整 URL） |
| platform-management | `DorisPhysicalOutputVerifierIntegrationTest` | 旧版 `poc_events` 原文校验 | ✅ 无硬断言 |
| data-service | `DorisPhysicalReaderV2IntegrationTest` | v2 真实物理读取、v1/v2 分派、缺失行显式报错 | ⚠️ 依赖 worker-runtime 先写入固定身份 |

另有 `Round6DorisPhysicalConnectivityTest`，门控变量是 `PM_ROUND6_DORIS_PROBE`（与其他类不一致），属历史遗留探针。

### 4.2 目前依赖人工或本地环境的部分

| 环节 | 现状 | 证据 |
|---|---|---|
| ODS 发布编排 | `deploy/poc/ods-publication-orchestrate.sh` 默认 dry-run，需 `--execute`；要求先手工创建 Task 并等待 SUCCEEDED，再手工取 Accepted Result | `deploy/poc/README.md` 第 1 节「前置（在编排之外完成）」 |
| ODS 表创建 | 手工执行 `deploy/compose/doris/ods_order_poc.sql` | 仓库无自动化引用 |
| `poc_events` 表创建 | 手工（无 DDL 文件） | 仅文档第 15.2 节有 `SHOW CREATE TABLE` |
| 真实 Claim 领取 | 需要 `WORKER_RUNTIME_RUNNER_ENABLED=true` + 固定 `TARGET_TASK_ID`，本地 override 里反而被设为 `false` | `compose.doris-poc.override.yaml` |
| Doris 凭据 | 本地 secret 文件 | `deploy/compose/secrets/platform.doris.datasource.password` |

**重要发现**：CI 主链路（`ci.yml` 的「Verify Task Control to Worker Runtime execution and result acceptance」）**已经用 REST 自动完成了 Write Intent → Manifest → Validation → Prepare → Publish → Published Pointer → Data Service 查询的全过程**，无需人工介入。也就是说 **4.2 表中的「人工编排」并非 CI 化的必要条件** —— CI 可以直接复用既有 REST 流程，把存储 Profile 换成 Doris。这大幅降低了实施复杂度。

### 4.3 能否在 CI 中创建独立测试数据并自动清理

| 维度 | 结论 |
|---|---|
| 独立数据 | ✅ 可以。既有测试已用 `UUID` 后缀（`DorisIntegrationTestIdentity`）和 `GITHUB_RUN_ID` 后缀隔离身份 |
| 自动清理 | ⚠️ **现有设计明确「不清理」**：`DorisIntegrationTestIdentity` 注释写「测试数据和 Manifest 保留在 POC 环境中，不做清理」。多个测试类声明「不删除、不覆盖已有数据」 |
| 可行做法 | 用**一次性 Doris 容器 + 一次性 MySQL 卷**，把「清理」转化为「销毁环境」。这比写清理脚本更安全、更彻底，也不违反既有测试的「不删数据」约定 |
| 不应做的事 | 对共享 Doris 写清理脚本。DORIS-09 要求「仍被引用对象不被删除，删除结果可审计」，当前无任何实现 |

### 4.4 如何避免修改旧 Dataset / 影响共享环境 / 污染其他测试

| 风险 | 现状 | 结论 |
|---|---|---|
| 修改旧 Dataset | `dataset.poc.orders`（旧）与 `dataset.poc.ods-orders-v2`（新）是**完全独立**的 Dataset，各自独立 Pointer；bootstrap 类注释已明确「不会改变旧 Dataset 的发布指针」 | ✅ 隔离设计已存在 |
| 影响共享环境 | 现有 E2E 会**真实推进 Published Pointer**（`/internal/publications/{id}/publish`） | ⚠️ 只能跑在一次性环境；绝不能指向 `192.168.0.198` 或任何共享实例 |
| 污染其他测试 | 固定身份 `dorisadpconfirmv20001` 被 3 个模块共用；并发运行会互相干扰 | ⚠️ 一次性环境天然规避；共享环境必须串行 |

**这是「一次性容器」相对「共享自建 Runner」的核心优势**：Pointer、Dataset Version、固定测试身份、累积数据四类污染问题一次性消失。

### 4.5 如何验证「真实物理写入和读回」而非仅容器启动成功

现有测试已具备完整证据链，无需新增能力：

1. **写入侧**：`DorisWorkerOutputWriterAdapter` 在 INSERT 后**强制读回确认**（恰好一行 + 内容完全一致），INSERT 抛异常时也读回。这是 S3-02 实测得出的硬约束。
2. **物理侧**：`DorisPhysicalOutputVerifier` 用 `DESC` 校验真实列结构，比对 Schema Digest / Content Digest / Byte Size / Row Count，不可达时返回 `INDETERMINATE` 而非 `NOT_FOUND`。
3. **读取侧**：`DorisPhysicalReaderV2IntegrationTest` 直接走 Data Service 自己的 `dorisDataSource`，并断言 `dorisDataSource` 与元数据 `dataSource` **不是同一个池**，防止误连 MySQL 通过。
4. **端到端侧**：`ci.yml` 已断言 Published Pointer 的 `publicationId` / `datasetVersionId` / `pointerRevision` / `memberCount`，并断言 Data Service 返回的业务行字段 `field.order-id` 等于本次输入订单号。

**因此 CI 化的验收判据可以直接沿用：不新增断言体系，只把存储后端换成 DORIS 并保留全部既有断言。** 但需补一条当前缺失的强证据：**从容器外部（如 `mysql` 客户端或独立 JDBC 连接）直接 `SELECT` Doris 物理表**，证明数据确实落在 Doris 而非某个内存/Mock 路径。现有测试的读回都在应用进程内完成。

---

## 5. 方案比较

### 5.1 方案定义

| 方案 | 描述 |
|---|---|
| **A** | GitHub-hosted runner 中启动 Doris 容器（一次性） |
| **B** | 独立 self-hosted runner 运行 Doris E2E |
| **C** | 保持现有快速 CI 不变，额外增加手动触发 / 定时执行的 Doris E2E Workflow |
| **D** | 更低成本替代方案（见 5.3） |

### 5.2 对比矩阵

| 维度 | A（hosted + 容器） | B（self-hosted） | C（独立 Workflow） | 说明 |
|---|---|---|---|---|
| 实施复杂度 | 中 | **高** | 低（C 是 A 的编排形式，不是互斥方案） | B 需采购/维护机器、安装 runner、打补丁、监控 |
| 运行成本 | **≈0**（公开仓库标准 Runner 不计费） | 机器 + 电费 + 运维人力 | ≈0 | 公开仓库事实见 2.5 |
| 执行时间 | 预计 +5–10 min（镜像拉取 + FE/BE 启动 + Doris 测试） | 可预热，最快 | 与主 CI 并行，不拖慢 PR 反馈 | Doris 启动耗时**无仓库证据，需实测** |
| 稳定性 | 中（受 Runner 磁盘/内存与 Doris 冷启动影响） | 高（环境可控） | 中 | B 的唯一实质优势 |
| 故障排查成本 | 低（日志全在 Actions，环境可复现） | 中（需登录机器） | 低 | |
| 安全风险 | **低**（一次性、无持久凭证、仅回环端口） | **高** | 低 | 公开仓库 + self-hosted runner：fork PR 可在你的机器上执行任意代码，是公认的高危组合 |
| 维护成本 | 低（只维护 Workflow 与 override） | 高 | 低 | |
| 对现有 CI 影响 | 若并入 `ci.yml`：**明显**（+5–10 min，抖动面扩大，磁盘吃紧） | 无 | **无** | 决定性差异 |

### 5.3 方案 D 评估

| 候选 | 判断 |
|---|---|
| D1：在现有 `ci.yml` 内新增一个并行 Job（同一 Workflow，独立 `runs-on`） | **值得**。比新建 Workflow 文件更集中，且天然与主 Job 并行、互不阻塞。**推荐作为 C 的实现形式** |
| D2：只用 `docker run` 起 Doris，跑 14 个模块级集成测试，不跑全栈 | **值得，作为第一阶段**。成本最低，能覆盖「物理写入 + 校验 + 读取」核心风险，无需 9 服务与 Kafka |
| D3：用 Testcontainers 管理 Doris 生命周期 | **不建议现在做**。Doris 不是标准 JDBC 容器，all-in-one 需自定义启动与就绪探测；会引入新测试框架依赖，且与「不引入新技术组件」限制冲突 |
| D4：复用 GitHub Actions `services:` 容器 | **不可行**。`services:` 不支持自定义网络别名之外的复杂启动，且无法覆盖 arm64 与就绪探测需求 |
| D5：跑在 `192.168.0.198` 上（VPN / 隧道） | **明确否决**。GitHub-hosted runner 无法安全接入私网；把内网 Doris 暴露给 CI 是严重安全倒退，且会污染共享环境与 Pointer |
| D6：DuckDB / 内存数据库替身 | **明确否决**。无法验证 Doris 特有的 Unique Key Merge-on-Write 覆盖语义、FE→BE 重定向、`DESC` 列结构，等于把「真实 Doris 验证」退化为 Mock |

---

## 6. 最终推荐

### 6.1 明确回答八个问题

**1. 是否建议建设真实 Doris E2E CI？**

**建议建设。** 理由：

- 当前唯一被验证的完整数据链路（写入 → 校验 → 发布 → 查询）在 CI 中跑的是 `LOCAL_FILE`，Doris 路径**零 CI 覆盖**，已被 `docs/integration/ods-v2-order-query-onboarding.md` 第 12 节明确记录为验证缺口。
- 已有 14 个高价值集成测试被 `DORIS_IT_ENABLED` 长期关闭，**资产已存在但从未自动运行**，边际成本低。
- 公开仓库下标准 Runner 免费，直接成本约等于 0。
- Doris 是首期技术基线中的核心存储，其覆盖语义（Unique Key MoW 静默覆盖）已被证明是「必须用真实实例才能发现」的风险类别。

**2. 首选哪种方案？为什么？**

**方案 A 的实施形态 + 方案 C 的触发策略 + 方案 D2 的分阶段路径**，具体为：

> 在 `.github/workflows/` 下新增一个独立 Workflow（或 `ci.yml` 内的独立并行 Job），`runs-on: ubuntu-latest`，启动一次性 Doris 容器，通过 `DORIS_IT_ENABLED=true` 激活既有测试，`continue-on-error` 起步，不阻塞 PR。

不选 B 的决定性理由：
- 仓库当前 **self-hosted runner 数量为 0**，引入即新增一类需要长期运维的基础设施。
- 仓库是**公开仓库**，self-hosted runner 允许 fork PR 在自有机器上执行代码，属于公认高危配置；要安全使用需额外做 fork PR 审批、隔离网络、最小权限，成本远超收益。
- B 的唯一优势（稳定性/预热）在当前阶段不构成瓶颈：Doris E2E 不是高频门禁，冷启动多花 1–2 分钟可以接受。

**3. 是否应纳入每次 PR？**

**初期不纳入。** 触发策略分三阶段：

| 阶段 | 触发方式 | 阻塞性 | 退出条件 |
|---|---|---|---|
| 第一阶段（建议立即） | `workflow_dispatch` 手动 + 每日 `schedule` | `continue-on-error: true`（红但不阻塞） | 连续 10 次运行成功率 ≥ 90%，且 P95 耗时稳定 |
| 第二阶段 | 增加 `paths` 过滤：改动 `services/*/.../doris/**`、`**/*Doris*.java`、`deploy/compose/*doris*`、`platform-contracts/**/poc/**` 时自动触发 | 仍不阻塞 | 稳定运行 2–4 周 |
| 第三阶段（可选） | 升级为 PR 必过项 | 阻塞 | 只有在「Doris 相关改动已收敛、平均耗时 < 15 min」时才考虑 |

不立即进 PR 门禁的理由：主 CI 已有 10m42s 且近 24 小时内出现 3 次失败，再叠加一个冷启动、磁盘敏感、依赖固定测试身份的 Job，会让「PR 红了但不知道是谁的问题」成为常态，损害门禁可信度。

**4. 是否需要独立测试环境或专用 Runner？**

- **需要独立环境**：是，且必须是**每次运行新建的一次性容器 + 一次性 MySQL 卷**。这是唯一能同时规避 Published Pointer 污染、固定测试身份冲突、测试数据无限累积（`DorisIntegrationTestIdentity` 明确不清理）的方案。
- **需要专用 Runner**：否。标准 `ubuntu-latest` 足够。

**5. 最小可行实施范围是什么？**

四个交付物，全部是**新增文件 + 既有测试的目标地址参数化**，不改任何生产代码路径：

1. **`deploy/compose/compose.doris-ci.override.yaml`**（新增）
   - 覆盖 `platform: linux/arm64` → 删除或改为 `linux/amd64`
   - 将 Doris 并入平台网络，使 `platform-management` / `worker-runtime` / `data-service` 可通过服务名访问
   - 覆盖 `WORKER_RUNTIME_RUNNER_ENABLED=true`、`WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED=false`，并**清空** `TARGET_TASK_ID` / `TARGET_ATTEMPT_ID`
   - 端口改为容器内 `9030`，不映射到宿主回环（减少暴露面）
   - 资源上限下调（建议 `cpus: 2`、`mem_limit: 3g`、`FE_HEAP=768m`、`BE_HEAP=384m`），给 9 服务留余量

2. **`deploy/compose/doris/bootstrap-ci.sql`**（新增）
   - `CREATE DATABASE IF NOT EXISTS data_platform_poc`
   - `poc_events` 建表（DDL 从 `docs/investigation/doris-adapter/03-...-poc-spec.md` 第 15.2 节的 `SHOW CREATE TABLE` 反推，保持 Unique Key MoW + 四字段 Key + 单桶单副本）
   - 复用/内联 `ods_order_poc` 建表（来源 `deploy/compose/doris/ods_order_poc.sql`）
   - 只建 `data_platform_poc`，绝不建 `trade_warehouse`

3. **`.github/workflows/doris-e2e.yml`**（新增，或在 `ci.yml` 加并行 Job）
   - 启动 MySQL + Doris + 引导 SQL
   - 探测 Doris 就绪（**不能只看容器 running**，需 `SELECT 1` 或 FE readiness HTTP）
   - 补建缺失的 `worker_runtime_claim_aware_it_db` 及授权
   - 以 `DORIS_IT_ENABLED=true`、`DORIS_JDBC_URL=jdbc:mysql://doris:9030/data_platform_poc` 运行 `./mvnw -pl services/worker-runtime,services/platform-management,services/data-service -am verify`
   - 追加一条**独立 JDBC 断言**：从 MySQL 容器外部直接 `SELECT` Doris 物理表，证明数据真的落库
   - `if: always()` 收集 Doris FE/BE 日志 + `docker compose down -v`

4. **测试目标地址参数化**（修改 9 个测试类，**属 S5-02 实施范围，本次不做**）
   - 把 `static {}` 中的完整 URL 相等断言改为：协议必须 `jdbc:mysql://`、不得含 `@`、数据库必须 `data_platform_poc`、主机端口从环境读取
   - 保留「拒绝非 `data_platform_poc` 库」这一核心安全约束（不能放宽）
   - 保留「拒绝含凭据的 URL」约束

**分阶段建议**：

| 阶段 | 内容 | 产出 |
|---|---|---|
| S5-02a | 交付物 1+2+4，本地 `docker compose` 跑通 14 个测试 | 证明容器化 Doris 可承载既有测试 |
| S5-02b | 交付物 3 的第一阶段（手动 + 定时、`continue-on-error`） | 拿到真实启动耗时、成功率、磁盘占用数据 |
| S5-02c | 把既有 REST E2E 的存储 Profile 切到 DORIS（`doris-ods-order-poc-v1`），跑通全栈链路 | 完成 S3-02 链路的 CI 覆盖 |
| 后续 | 视 2–4 周稳定性数据决定是否加 `paths` 过滤或升级为门禁 | |

**6. 哪些工作不值得现在做？**

| 不做 | 理由 |
|---|---|
| 把 Doris E2E 立刻设为 PR 必过门禁 | 稳定性与耗时均未测量，会让门禁失信 |
| self-hosted runner | 公开仓库 + 无现成 runner，安全与运维成本过高 |
| 多 BE / 多副本 / 高可用验证 | all-in-one 单节点无法支撑；属生产部署专项，不是 E2E 正确性范畴 |
| DORIS-11 容量与性能基线 | 容器资源受限，结论不可外推；架构文档已明确「资源边界不明时只允许静态设计」 |
| Stream Load / FE→BE 重定向验证 | 当前实现走 JDBC INSERT，不是 Stream Load；为未使用的路径建 CI 无收益 |
| DORIS-10 权限隔离矩阵 | 需要多账号与授权体系，属安全专项；一次性容器里 root 空密码，验证无意义 |
| DORIS-09 清理与孤儿回收 | 一次性环境使清理问题消失；共享环境清理需先有审计实现 |
| Testcontainers / 新测试框架 | 违反「不引入新技术组件」，且收益不抵迁移成本 |
| 给 Doris 写清理脚本 | 与既有测试「不删数据」约定冲突，且无 DORIS-09 审计能力支撑 |
| 在 CI 中接入内网 Doris | 严重安全倒退，且污染共享 Pointer |

**7. 预计涉及哪些文件、Workflow 和基础设施？**

| 类型 | 路径 | 动作 |
|---|---|---|
| Workflow | `.github/workflows/doris-e2e.yml`（或 `ci.yml` 新增 Job） | 新增 |
| Compose | `deploy/compose/compose.doris-ci.override.yaml` | 新增 |
| DDL | `deploy/compose/doris/bootstrap-ci.sql` | 新增 |
| MySQL 引导 | `deploy/compose/mysql/init/01-create-databases.sh` | 新增 `worker_runtime_claim_aware_it_db` + 授权 |
| 测试（9 类） | `services/worker-runtime/.../{DorisWorkerOutputWriterAdapter,DorisOdsOrderWriterAdapter,ClaimAwareDorisAdapterSuccess,ClaimAwareDorisAdapterInsertFailure,DorisWorkerOutputWriterAdapterConcurrency,DorisWorkerOutputWriterAdapterUncertainInsert,DorisWorkerOutputWriterAdapterAmbiguousReadBack,DorisWorkerOutputWriterAdapterInsertAndReadBackFailure}IntegrationTest.java`、`services/platform-management/.../DorisPhysicalOutputVerifierOdsOrderIntegrationTest.java` | 目标地址参数化 |
| 单测守护 | `services/data-service/.../deploy/ComposeDorisPocOverrideConfigurationTest.java` | 新增断言以守护 CI override 不回归（可选） |
| 文档 | `docs/integration/ods-v2-order-query-onboarding.md` 第 12 节 | 实施后更新「CI 未覆盖」表述 |
| 基础设施 | GitHub-hosted `ubuntu-latest` | 无需新增 |
| 凭证 | 全部运行期临时生成 | 无需 GitHub Secrets |

**8. 实施前必须解决的风险和前置条件？**

按阻塞性排序：

| # | 风险/前置 | 严重度 | 说明与处置 |
|---|---|---|---|
| R1 | **9 个测试类硬编码 `192.168.0.198` 并主动中止** | **阻塞** | 不参数化则任何容器方案都跑不起来。必须改测试代码（S5-02） |
| R2 | **`platform: linux/arm64` 与 amd64 Runner 冲突** | **阻塞** | 必须 override；否则 QEMU 模拟会极慢或失败 |
| R3 | **Runner 磁盘不足** | **高** | 标准 Runner 磁盘有限；需叠加 2.2 GiB Doris 镜像 + 既有 4 类镜像 + 9 服务镜像 + Maven 依赖。**必须实测**；缓解：Doris Job 不构建 9 服务镜像（先做 D2 阶段） |
| R4 | **已验证版本（4.0.7-rc02）与镜像版本（4.1.5）不一致** | **高** | 必须显式决策并记录：CI 用 4.1.5（对齐 compose）需重新基线化结论；用 4.0.7 需确认镜像可得性 |
| R5 | **`poc_events` 无 DDL 文件** | **高** | 需从文档 `SHOW CREATE TABLE` 反推并纳入 `bootstrap-ci.sql`；反推有出错风险，需与既有列类型逐字比对 |
| R6 | **`worker_runtime_claim_aware_it_db` 未在 deploy 中创建** | **高** | 2 个测试类会直接失败；必须在 init 脚本中补齐 |
| R7 | **Doris 就绪探测无仓库证据** | 中 | compose 未定义 healthcheck；必须实现应用层探测（`SELECT 1`），不能依赖 `docker compose up -d` 返回 |
| R8 | **固定测试身份 `dorisadpconfirmv20001` 跨模块耦合** | 中 | 一次性环境 + Reactor 顺序（worker-runtime 在 data-service 之前）可满足；不可并行拆分 Job |
| R9 | **测试数据不清理** | 中 | 用 `down -v` 销毁环境；不要写清理脚本 |
| R10 | **既有单测会守护 override 文件** | 低 | `ComposeDorisPocOverrideConfigurationTest` 断言 3 个 profile 与 Runner 关闭；新增 CI override 时需确认不破坏它，或同步新增对应断言 |
| R11 | **公开仓库的 CI 安全** | 低（方案 A） | 一次性环境、无持久凭证、端口仅容器网络，风险可接受。**若改方案 B 则升为高危** |
| R12 | **资源争抢导致既有 E2E 抖动** | 中 | Doris 4 GiB 上限 + 9 服务在 16 GiB 内偏紧；建议下调 Doris 资源或分 Job 运行 |

---

## 7. 无法从仓库证据确认的问题

以下问题**无法**由当前仓库内容回答，实施前必须实测或由环境所有者确认。**不得凭推测写成结论。**

| # | 问题 | 为何无法确认 | 建议确认方式 |
|---|---|---|---|
| Q1 | Doris all-in-one 4.1.5 从冷启动到可接受 `SELECT` 的真实耗时 | 文档第 14.4 节明确「尚未启动容器」 | 本地 `time docker compose up` + 轮询 |
| Q2 | 该镜像是否内置 `HEALTHCHECK` | `compose.doris-poc.yaml` 未定义；文档第 14.2 节的说法在仓库中无配置证据 | `docker inspect --format '{{.Config.Healthcheck}}'` |
| Q3 | 标准 `ubuntu-latest` 在该 Job 组合下的实际可用磁盘 | 无运行期数据 | 在 Workflow 中加 `df -h` 采样 |
| Q4 | Doris 4.1.5 与已验证 4.0.7-rc02 在 Unique Key MoW 覆盖语义、`DESC` 输出格式上是否一致 | 仓库只记录了 4.0.7 的实测 | 在 4.1.5 上重跑第 15 节的 A/B/C 实验 |
| Q5 | `poc_events` 在 4.1.5 上按文档 DDL 建表后 `SHOW CREATE TABLE` 是否完全一致 | 无 4.1.5 实例 | 建表后 diff |
| Q6 | `all-in-one` 镜像默认是否已创建 `data_platform_poc` 库、root 是否空密码 | 仓库无记录 | 启动后 `SHOW DATABASES` |
| Q7 | 9 个服务 + Doris + MySQL + Kafka + Nacos 同机时，Doris 是否因内存压力 OOM | 无实测 | 首阶段就下调资源并观测 `docker stats` |
| Q8 | 现有 14 个测试在容器化 Doris 上的真实通过率 | 全部被 `DORIS_IT_ENABLED` 长期关闭，从未在非 Alienware 环境运行 | S5-02a 阶段本地跑一次 |
| Q9 | GitHub 对公开仓库标准 Runner 的免费策略是否适用于本项目组织 | 仓库可见性为 public，但计费策略属平台规则 | 由仓库所有者确认 |

---

## 8. 证据索引（供复核）

| 结论 | 证据位置 |
|---|---|
| CI 只拼接 2 个 Compose 文件 | `.github/workflows/ci.yml` L22 |
| CI 启动 MySQL / Kafka / Nacos | `ci.yml` L116、L196、L226 |
| CI 未设置 `DORIS_*` 环境变量 | `ci.yml` L21–45 全部 env |
| 既有完整发布链路已在 CI 中 | `ci.yml` L698–905 |
| CI 运行 10m42s | [Run 50495799672](https://github.com/david606/data-platform/actions/runs/50495799672) job 时间戳 |
| 仓库为公开仓库 | `gh repo view david606/data-platform` → `visibility: PUBLIC` |
| 无 self-hosted runner | `gh api .../actions/runners` → `total_count: 0` |
| Doris 镜像固定 4.1.5 + arm64 | `deploy/compose/compose.doris-poc.yaml` L7–8 |
| Doris 指向 192.168.0.198 | `deploy/compose/compose.doris-poc.override.yaml` L8、L18、L36 |
| 已验证版本实为 4.0.7-rc02 | `docs/investigation/doris-adapter/03-physical-version-isolation-poc-spec.md` §15.1 |
| 本地容器尚未启动验证 | 同上 §14.4 |
| 14 个测试被 `DORIS_IT_ENABLED` 关闭 | `rg -l "DORIS_IT_ENABLED\", matches" --glob '**/src/test/**'` → 14 个文件 |
| 9 个测试类硬断言 POC URL | 同批文件中含 `POC_JDBC_URL.equals(...)` / `EXPECTED_JDBC_URL.equals(...)` 者 |
| 测试数据不清理 | `DorisIntegrationTestIdentity` 类注释 |
| `poc_events` 无 DDL 文件 | 全仓 `CREATE TABLE` 检索无该表；仅文档 §15.2 |
| `ods_order_poc.sql` 未被自动应用 | 全仓检索 `ods_order_poc.sql` 无引用 |
| `worker_runtime_claim_aware_it_db` 未创建 | `deploy/compose/mysql/{init,upgrade}` 检索无结果 |
| 两个 ODS Dataset 独立 | `OdsOrderV2PocDatasetReadModelBootstrapConfiguration` 类注释 |
| Doris 默认关闭 | `services/*/src/main/resources/application.yml` 中 `platform.doris.enabled: false` |
| 既有 override 被单测守护 | `services/data-service/.../deploy/ComposeDorisPocOverrideConfigurationTest.java` |

---

## 9. 本次调查的边界声明

- 未启动任何容器（Doris、MySQL、Kafka、Nacos 均未启动）。
- 未连接 `192.168.0.198` 或任何 Doris 实例，未执行任何 SQL/DDL/Stream Load。
- 未创建、未发布、未回滚任何 Dataset，未修改任何 Published Pointer。
- 未修改任何 Java 代码、测试代码、Workflow、Compose、配置或数据库。
- 未执行 Git commit / push。
- 未引入任何新技术组件。
- 除本文件外，未新增其他文件。本文件已在 [`docs/README.md`](../README.md) 的「调查记录（非权威，默认不加载）」下登记索引（S5-01A，提交信息 `docs: add Doris E2E CI feasibility assessment`）。
