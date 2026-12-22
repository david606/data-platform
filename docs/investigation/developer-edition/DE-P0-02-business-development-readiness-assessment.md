# DE-P0-02：Developer Edition 业务开发就绪度复核

> **文档类型**：只读调查记录（非权威，默认不加载）。不构成 ADR，不覆盖 `docs/architecture/` 与 `docs/development/` 中的权威设计。  
> **主题归属**：MTX Data Platform Developer Edition 是否具备程序员开始接入真实业务数据的条件。  
> **权威性**：记录。结论仅对下方核验基准与本轮只读窗口有效。  
> **维护责任**：一次性复核产物。代码、配置、CI 或 DE-P0-01 运行环境变更后需重跑，不得把本文当作持续基线。  
> **准入说明**：长期价值为当前 HEAD 对照 DE-P0-01 真实运行证据后的业务开发就绪分级。现有 `DE-AUDIT-03` 只做源码审计且无运行证据；`DE-P0-01-*` 证明了 POC JSON → Doris 发布查询闭环，但不回答“程序员能否开始真实来源接入”。现有文档无法承载本次分级。按任务要求只新增本文件，未改 `docs/README.md`（调查记录默认不进入日常上下文）。  
> **最高执行基线**：任务指定《数据平台纯净开发版——核心目标与不可偏离要求》。该文件**不在本仓库**；本轮以 `DE-PLAN-01` / `DE-REVIEW-01` 已转写的 Developer Edition 约束作为可核验代理：九服务 IDEA 独立启动、Docker 只部署基础设施、先证明已有闭环再扩展真实业务、不把 Mock/POC 当生产能力、不提前建设 IAM / DAG / DWD 全层。  
> **本轮明确未做**：未修改任何 Java / SQL / YAML / Shell / Compose / CI / 现有报告；未启动、停止或重启服务；未操作 dev 数据；未执行 DDL / DML / 发布；未读取或输出密钥明文；未重复 DE-P0-01 已完成的运行验证；未提交或推送 Git。

状态口径：

| 状态 | 用法 |
|---|---|
| 已有代码且真实运行通过 | 当前 HEAD 有实现，且 DE-P0-01 系列有可复核运行证据。本轮不降级为未验证 |
| 已有代码但未完成真实运行验证 | 有实现与测试/CI 设计，缺本基线的真实运行证据 |
| 仅有部分实现 | 框架或 POC 路径存在，不覆盖目标语义 |
| 尚未实现 | 已确认无实现。文档与样本不是实现 |

---

## 0. 执行前核验

| 项 | 实测 |
|---|---|
| 仓库 | `david606/data-platform`（`origin` = `git@github.com:david606/data-platform.git`） |
| 复核日期 | 2026-12-22 |
| 当前分支 | `feature/idea-developer-edition` |
| 当前 HEAD | `4380475ce4b424842f847dc71a597b99bf097d8d` |
| 预期短 SHA | `4380475` — **一致** |
| HEAD 说明 | `docs(investigation): add DE-P0-01-PUBLISH-03 independent dataset publish acceptance` |
| 远端跟踪 | `origin/feature/idea-developer-edition`，ahead 0 / behind 0 |
| 工作区 | 干净；`git status` 无已跟踪改动、无未跟踪可见文件 |
| 本轮是否切换分支 / 清理 / 改代码 | 否 |
| 本轮是否提交 / 推送 | 否 |

### 0.1 与 DE-AUDIT-03 / DE-P0-01 的代码关系

| 报告 | 记录 HEAD | 相对当前 HEAD |
|---|---|---|
| DE-AUDIT-03 | `1a0138bb078fae309eb6d4adc401a98dfb2f2f1a` | 之后 7 个 `docs(investigation)` 提交 |
| DE-P0-01-VERIFY | `e8b7b6bb4ed7ba542714785d6324bcad154644f8` | 仅文档 |
| DE-P0-01-RESUME-01 | `cd7f4a63096eb844e575a1e2d9a4b0ca85d370f2` | 仅文档 |
| DE-P0-01-WORKER-01 | `bcd1210c039f58da64660604fb48a2730902effb` | 仅文档 |
| DE-P0-01-PUBLISH-01 | `e72965097aa58bc3a554327460d939168eac8420` | 仅文档 |
| DE-P0-01-PUBLISH-02 | `a283e1e2e56d1ef54ce2eb20a4c0c594cac228b0` | 仅文档 |
| DE-P0-01-PUBLISH-03 | `13b302dfa60b50d8177a56bfba23d35b0e266b86` | 仅文档（本 HEAD 即该报告提交） |

`git diff --name-only 1a0138bb HEAD -- '*.java' '*.sql' '*.yml' '*.yaml' '*.xml' 'deploy/' '.github/' '.run/'` 为空。

**Java / SQL / YAML / Compose / CI 与 DE-AUDIT-03 审计基准完全一致。** DE-AUDIT-03 的代码缺口结论仍适用；DE-P0-01 把其中多段“已实现但未验证”升级为 **dev 真实运行通过**。本轮只做对照复核，不重跑链路。

CI 仍不监听本分支（`.github/workflows/ci.yml` 的 `on.push.branches` 为 `main`、`feat/08-04c-http-client-adr`、`architecture/data-write-publication-v1`、`feature/data-service-doris-reader`）。本 HEAD 没有 GitHub Actions 闭环证据。CI 默认走 LocalFile Manifest，**不能**替代 DE-P0-01 的 Doris 证据。

---

## 1. 最终结论

**READY WITH CONDITIONS。**

程序员可以开始真实业务接入开发。阻塞“开始开发”的平台闭环已经在 DE-P0-01 用真实 dev 基础设施跑通。尚未实现的美团 / 京东 / POS / 淘宝适配器是**第一批业务开发任务本身**，不是开始这些任务之前必须先交付的平台能力。

不得把本结论读成：

- 已经可以接收美团 / 京东 / POS / 淘宝官方回调；
- 已经具备正式生产上线条件；
- Gateway API Key 对外查询已经验收。

明确的非阻塞限制见第 7 节与第 5 节。若把“官方回调今天就能打进现有 `/api/ingestion/events/*` 并 ACK”当作开始条件，则会误判为 NOT READY。那是第一来源适配器的验收标准，不是 Developer Edition 底座的验收标准。

---

## A. 已经通过真实运行验收的能力

以下全部引用 DE-P0-01 系列，本轮未重跑。代码基准与当前 HEAD 相同。

隔离身份（整条链路共用）：

| 字段 | 值 |
|---|---|
| sourceId | `dep0verify` |
| taskId | `3476549eb5eb4b4798077dbbc37b310c` |
| attemptId | `744d531999a04e2f97387709bc1260cf` |
| fencingToken / claimGeneration | `1` / `1` |
| order_id | `DE-P0-01-RESUME-01-20261222T033219Z` |
| datasetId | `dataset.poc.ods-orders-v2`（独立 Pointer，未占用共享 `dataset.poc.ods-orders`） |

| 链路段 | 状态 | 证据 |
|---|---|---|
| 外部数据接入入口（内部 JSON） | 已有代码且真实运行通过 | [DE-P0-01-VERIFY](DE-P0-01-VERIFY.md) §8.2：`POST /internal/ingestion/events/ORDER` → 202；[DE-P0-01-RESUME-01](DE-P0-01-RESUME-01.md) §5：新事件 202，`ingestionId=74c03aac-…` |
| Ingestion 持久化 + Outbox | 已有代码且真实运行通过 | VERIFY §8.2 / RESUME-01 §5：`ingestion_record` 1 行 + SHA-256；Outbox `PUBLISHED` |
| Kafka 消息投递 | 已有代码且真实运行通过 | VERIFY：`dp.ingestion.record-accepted.v1` p1 offset 1；RESUME-01：offset **2**；Outbox 与 Task Control 消费位点交叉证明 |
| Task Control 消费、Inbox、Task 创建 | 已有代码且真实运行通过 | RESUME-01：Inbox `TASK_CREATED`，`taskId=3476549…`，消费账本 `PROCESSED` / `attempt_count=1`。VERIFY 的 DLT 路径也已证实：未配路由 → `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED` → 5 次重试 → DLT CONFIRMED |
| Worker Claim、Lease、Fencing | 已有代码且真实运行通过 | [DE-P0-01-WORKER-01](DE-P0-01-WORKER-01.md)：定向 `TARGET_TASK_ID` Claim，SQL 带 `AND task_id = ?`；`claim_generation=1`；fencing 全路径为 1；Task `RUNNING → SUCCEEDED` |
| Pipeline 执行（任务类型，非 DAG） | 已有代码且真实运行通过 | WORKER-01 §9：`OrderWorkerExecutor` 执行 `PIPELINE_EXECUTION`；Pipeline snapshot 仅为元数据钉住，**不是** DAG 引擎 |
| Doris ODS 写入 | 已有代码且真实运行通过 | WORKER-01 / [PUBLISH-01](DE-P0-01-PUBLISH-01.md)：`ods_order_poc` 对本 Claim 四元组恰好 1 行；Manifest `storageEngine=DORIS`，locator `doris://data_platform_poc/ods_order_poc/3476549…/744d5319…/1/1`。未把 LocalFile / Mock 查询冒充 Doris |
| Write Intent | 已有代码且真实运行通过 | [PUBLISH-02](DE-P0-01-PUBLISH-02.md) §7：`writeIntentId=b48ec819…`，`OPEN`，幂等重放同一 ID |
| Manifest | 已有代码且真实运行通过 | PUBLISH-02 §8：`OUTPUT_REGISTERED`，成员 `storageEngine=DORIS` / `doris-ods-order-poc-v1` |
| Validation | 已有代码且真实运行通过 | PUBLISH-02 §9：`ruleSetVersion=1`，`PHYSICAL_OUTPUT_INTEGRITY` PASSED；真实 Doris `DESC`/`SELECT` |
| Publication（Prepare） | 已有代码且真实运行通过 | PUBLISH-02 §10：`publication-5d258224…` `PREPARED`；Prepare **不**改可查询 Pointer |
| Publication（Publish）+ Published Pointer | 已有代码且真实运行通过 | [PUBLISH-03](DE-P0-01-PUBLISH-03.md) §4–5：单次 `POST .../publish` → `COMMITTED`，Pointer `revision=1`，成员 DORIS |
| Data Service 查询 | 已有代码且真实运行通过 | PUBLISH-03 §7–8：内部 `ods-orders-v2.search` v1 → `field.order-id` 与 Doris SQL 三方一致。**不是** Gateway 对外查询 |
| 九服务独立启动 + Nacos + 同一套 dev 基础设施 | 已有代码且真实运行通过 | VERIFY §3–4：九进程 `dev` profile，readiness UP；MySQL `192.168.1.50`、Kafka `192.168.1.51:9092`、Nacos `192.168.1.50:8848`、Doris `192.168.1.50:9030` |
| Ingestion 幂等 | 已有代码且真实运行通过 | VERIFY §9：重复 POST 200 + `duplicate=true`，记录仍 1 行 |
| 未发布不可查询 | 已有代码且真实运行通过 | VERIFY §8.9；PUBLISH-03 共享 Dataset 仍 404 |
| Pipeline 元数据发布 | 已有代码且真实运行通过 | VERIFY §8.4.1：`pipelineId=203cdb3f-…` `v1` PUBLISHED |
| Gateway 认证拒绝边界 | 已有代码且真实运行通过 | VERIFY §8.1：无 Key / 错 Key → 401；经 Gateway 打 `/internal/**` → 404。**有效 Key 正向路径未在 DE-P0-01 重放** |

Heartbeat 续租采样、过期 Claim 接管、多 Worker 互斥：**未在 DE-P0-01 采到**（执行窗口约 362ms，短于 5s heartbeat）。这不否定 Claim / Lease / Fencing 已通过，只说明续租未采样。见第 B 节。

---

## B. 已有代码但未充分验证的能力

不能笼统写成“未完成”。下表只列**缺哪一类验证**。

| 能力 | 已有实现 | 缺少的验证 | 是否阻塞开始业务开发 |
|---|---|---|---|
| Gateway 有效 API Key 接入 / 查询 | 过滤器、Identity 校验、白名单路由、集成测试、CI 设计；VERIFY 已证 401/404 | DE-P0-01 **未**用合法明文走 `POST /api/ingestion/events/ORDER` 或 `POST /api/datasets/.../execute`。本轮确认 gitignore 明文凭证文件当前不存在，见第 5 节 | 否。内部 Ingestion / Data Service 已通。列为独立后续验收 |
| Worker Heartbeat 续租 | Runner 装配 heartbeat；配置 5s < lease 30s | WORKER-01 执行短于 interval，**没有**租约窗口内的多次续租采样 | 否 |
| 过期 Claim 接管 / 第二 Worker 互斥 | Claim SQL + lease | DE-P0-01 禁止第二实例 | 否 |
| 本机 local 基础设施 | Compose MySQL/Kafka/Nacos + IDEA `.run/` | 本轮不启动。DE-P0-01 跑的是 **dev** 主机，不是本机 Docker | 否（local 与 dev 分开计） |
| local Doris | `compose.doris-poc.yaml`、local profile 默认关闭 | 任务已声明当前不可验证；不得用 dev Doris 冒充 | 否 |
| 本分支 CI | `ci.yml` 完整 E2E（LocalFile） | 不监听 `feature/idea-developer-edition`；本 HEAD 无 Actions 证据 | 否 |
| 自动化测试本轮执行 | 180 个 `*Test.java`，66 个 `*IntegrationTest.java`，16 个 `DORIS_IT_ENABLED` 门控类 | 本轮未跑 `mvn`；不把“测试类存在”写成通过 | 否 |
| Payment 观察 POC 全链路 | Executor / Writer / Reader / 表 DDL | 指南 §12 为**另一窗口人工 Doris 验证**，不是 DE-P0-01 本 Task。本轮不把它升级为本 HEAD 的 Doris 支付闭环 | 否（订单 POC 已够作模板） |
| 查询超时取消（ADR-0007 剩余） | Statement timeout + 30s 预算 | 无 `Statement.cancel` / 连接池回收的运行证据 | 否 |
| Flyway 在干净库 | 各服务自有 migration | 本轮未重建库。DE-P0-01 使用已有 dev 库 | 否（dev 已有表） |

---

## 2. 完整数据链路逐项（当前 HEAD）

| 段 | 状态 | 代码位置 | 说明 |
|---|---|---|---|
| 外部数据接入入口 | 仅有部分实现 | Gateway `application.yml` 白名单；`IngestionEventController` / `IngestionEventService` | 正式外部入口是 `POST /api/ingestion/events/{ORDER,PAYMENT,REFUND}`。DE-P0-01 真实跑通的是**内部** JSON 入口。无 form / 验签 / 来源 ACK |
| Ingestion 持久化 + Outbox | 已有代码且真实运行通过 | `IngestionEventService`；Flyway `ingestion_record` / `ingestion_event_outbox` | 只接受 `application/json` 对象（`CONTENT_TYPE_UNSUPPORTED`，约第 59–77 行） |
| Kafka 投递 | 已有代码且真实运行通过 | `IngestionOutboxPublisher` → `dp.ingestion.record-accepted.v1` | — |
| Task Control 消费 / Inbox / Task | 已有代码且真实运行通过 | `IngestionRecordAcceptedService`；`task-control.ingestion.routes` 默认 `{}` | 未配 sourceId 会 DLT（VERIFY 已证）。联调必须注入路由 |
| Worker Claim / Lease / Heartbeat / Fencing | 已有代码且真实运行通过（Heartbeat 续租除外） | `WorkerExecutionClaimRepository`；`WorkerExecutionPollingLoop` 默认 `enabled=false` | Runner 必须显式打开并给 lease/heartbeat |
| Pipeline 执行 | 仅有部分实现 | `OrderWorkerExecutor` / `PaymentObservationExecutor`；Pipeline 服务只提供不可变版本 | snapshot JSON **不**驱动转换。程序员若把映射写进 snapshot，运行时不会生效 |
| Doris ODS 写入 | 已有代码且真实运行通过 | `DorisOdsOrderWriter`；表 `ods_order_poc` | 当前是 POC 表，不是正式订单模型 |
| Write Intent / Manifest / Validation / Publication / Pointer | 已有代码且真实运行通过 | Platform Management 内部 API | **不会**在 Worker 成功后自动触发；Gateway 不暴露发布 API |
| Data Service 查询 | 已有代码且真实运行通过 | `QueryExecutionController`；`DorisOdsOrderPhysicalReader` | 内部接口已通；无 caller 授权。Gateway 查询见第 5 节 |

---

## 3. 真实业务接入能力

### 3.1 程序员接入一种新业务数据的开发路径

| 步骤 | 现状 | 判定 |
|---|---|---|
| 外部平台数据接入契约 | 美团有实施输入文档与脱敏样本；京东 / POS / 淘宝无对等契约 | 美团可开始写适配器；其余需先补契约 |
| 接入协议与请求校验 | Ingestion 强制 JSON 对象 + 平台头 `X-Source-Id` 等 | 官方回调不能直连现有入口 |
| 签名验证及身份识别 | 全仓 Java **无**来源 HMAC/MD5 `sig` 验签。Identity 只做平台 API Key | 尚未实现（适配器内实现） |
| 原始报文保存 | Ingestion 对 JSON 原始字节 + SHA-256 已运行通过 | 已有代码且真实运行通过（JSON 路径） |
| 幂等和重复消息 | `(source_id, source_instance_id, business_event_type, source_event_id)` 已运行通过 | 已有代码且真实运行通过 |
| 平台 ACK / 错误响应 | 成功返回 `IngestionReceipt` JSON，不是来源 ACK（如美团 `{"data":"ok"}`） | 尚未实现来源 ACK |
| 字段映射与标准化 | `OrderWorkerExecutor` 只认 `order_id`；`PaymentObservationExecutor` 认 `order_id`/`pay_type`/`amount`/`currency` | 仅有部分实现。真实报文会 `INPUT_VALIDATION` 失败 |
| Pipeline 配置和版本管理 | Pipeline CRUD + 不可变版本已运行通过；sourceId 路由需环境/YAML | 已有代码且真实运行通过（元数据）；执行期不解析 snapshot |
| 失败重试及 DLT | Task Control 消费重试 max-attempts=5 + DLT 已运行通过 | 已有代码且真实运行通过。无管理端重放 UI |
| Doris ODS 写入 | POC Order 表已运行通过 | 新业务需新表 + Writer，模板见扩展指南 |
| 发布和查询 | 人工内部 API 已运行通过 | 已有代码且真实运行通过。非自动 |

`docs/development/business-extension-guide.md` 给出的是 **新增内部数据集类型**（以支付观察 POC 为模板）的五扩展点，不是来源适配器模板。指南 §8.4 已写明：Ingestion 只接受 JSON、无验签、美团 form **当前无法直接接入**。这与代码一致，不得误读为已具备真实平台适配能力。

### 3.2 真实来源适配器现状（不得把 SPI / POC / 测试当适配器）

| 来源 | 状态 | 证据 |
|---|---|---|
| 美团外卖 | 尚未实现 | 无 Java 适配器包。仅 `docs/integration/meituan-waimai-ingestion.md`、`meituan-waimai-payload-analysis.md`、`docs/integration/samples/meituan/`。`application.yml` 中 `meituan-waimai` 是**注释样例路由**，不是已接入来源 |
| 京东外卖 | 尚未实现 | 无 Java / 文档契约 / 样本 |
| POS | 尚未实现 | 无 |
| 淘宝团购 | 尚未实现 | 无 |
| 通用 JSON 摄入 | 已有代码且真实运行通过 | DE-P0-01。这是平台内部契约，不是外卖/POS 适配 |

全仓 `*.java` 检索 `meituan|jingdong|taobao|waimai`：业务实现 0 处（仅支付观察 Javadoc 引用美团无支付交易号，以及路由测试/注释）。

### 3.3 为什么适配器缺失不构成“开始开发”的 P0

Developer Edition 目标是让程序员**在已验证底座上开发**第一来源适配，而不是平台先替他们写完适配器。

最小开发路径已经存在，且不需要先改控制面：

1. 新增来源接收端（建议独立 Controller，不要先做空 SPI 平台）：收 form → 原样留存 → 验签 → 来源 ACK → 映射为现有 Ingestion JSON 头与 body。
2. 按 `business-extension-guide.md` 增加独立 `datasetId` / Executor / Writer / Reader / Doris 表。
3. 为该 `sourceId` 配置已发布 Pipeline + `task-control.ingestion.routes`。
4. 沿用 DE-P0-01 已证明的人工发布 API，使 Data Service 可查。

把美团适配器列为 P0 **平台阻塞项**，会把业务开发工作误判成底座缺陷，并重复建设。它列为第 G 节第一优先级业务任务。

---

## 4. 程序员开发体验

调查口径：新开发人员能否**仅依据仓库内现有文档**完成下列事项。本轮不启动服务。

| 事项 | 现有文档 | 缺口 |
|---|---|---|
| 本地基础设施准备 | [IDEA 本地启动指南](../../development/idea-local-startup-guide.md) §3：只起 MySQL+Kafka+Nacos；[environments README](../../../deploy/environments/README.md)；`create-local-secrets.sh` | 指南与 `business-extension-guide.md` §11.5 仍给出 `docker compose ... compose.yaml` **拉起应用容器**的路径，和 DE 口径冲突 |
| 应用服务启动 | `.run/1-identity`…`9-gateway` + Compound；启动指南 §0 / §4 | 无仓库内 `scripts/dev/services.sh`（历史 F 系列脚本不在本分支）。IDEA 路径可用 |
| 配置连接 | `.env.local.example` / `.env.dev.example` + `select-environment.sh` | example **没有** `WORKER_RUNTIME_RUNNER_LEASE_DURATION` / `HEARTBEAT_INTERVAL`。复制 example 后打开 Runner 会启动失败。启动指南表格已写 30s/5s，example 未同步 |
| 新增业务接入模块 | 扩展指南覆盖数据集五扩展点；美团接入文档覆盖官方约束 | **缺少**“如何写来源适配器（form/验签/ACK → 现有 Ingestion）”的短路径。不要为此写架构手册，但缺这一页 |
| 新增 Pipeline 或执行逻辑 | 扩展指南 §5 / §8；Pipeline 内部 API | 必须写明 snapshot 首期只钉版本，映射放 Executor |
| 编写自动化测试 | 扩展指南 §10–§11；大量现成 `*Test` | IT 需要本机 MySQL+Kafka；Doris IT 硬编码 `192.168.0.198` 且默认跳过 |
| 在 dev 环境验证 | 启动指南 §13；DE-P0-01 报告 | 联调开关默认关；启动指南 §13.6 仍写“未验证 Worker/Doris/发布”，**落后于 DE-P0-01** |
| 查看执行状态和错误 | 各服务日志 + MySQL 表；CorrelationId | 无任务列表/失败查询 API；只能 SQL 或按已知 taskId 调 internal GET |
| 查询最终数据 | [ODS v2 查询接入指南](../../integration/ods-v2-order-query-onboarding.md) | 文档面向 Gateway+API Key；DE-P0-01 验证的是内部 8089。新开发者若无明文 Key，应按内部接口验证，文档未把这条降级路径写清楚 |

**缺失内容（具体，不扩写成手册）：**

1. 来源适配器最小步骤（接收端位置、原样留存、验签失败不 ACK、再调现有 Ingestion）。
2. env example 中的联调必填三项：Runner + lease + heartbeat（可保持默认 false，但必须给出键名与示例值）。
3. 扩展指南 §11.5 与 IDEA 指南的唯一启动口径：基础设施 Compose + IDEA 九服务。
4. 无明文 API Key 时用内部接口验证查询的说明。
5. 启动指南 §13.6 未同步 DE-P0-01 已通过项。

以上均为文档/模板摩擦，**不是**平台能力空洞。不把它们升级为 P0。

---

## 5. 开发和运行环境

### 5.1 dev

DE-P0-01-VERIFY 运行证据（2026-12-22，代码与本 HEAD 相同）：

| 组件 | 证据 | 判定 |
|---|---|---|
| MySQL | 六库应用账号 `SELECT DATABASE()`；主机 `dp`，8.0.46，`192.168.1.50:3306` | 已有代码且真实运行通过 |
| Nacos | `192.168.1.50:8848` 就绪；未认证 403；九服务各 1 个 healthy 实例 | 已有代码且真实运行通过 |
| Kafka | `192.168.1.51:9092`；Outbox 写出且被消费 | 已有代码且真实运行通过 |
| Doris | `192.168.1.50:9030` / `data_platform_poc`；Writer 写入 + Validation SELECT + Data Service 读回 | 已有代码且真实运行通过（功能，不只 TCP） |
| 九服务独立启动 | IDEA 子进程，`SPRING_PROFILES_ACTIVE=dev` | 已有代码且真实运行通过 |
| 真实运行和调试路径 | 内部 API + 定向 Worker + 人工发布 | 已有代码且真实运行通过 |
| 配置及密钥管理 | `.env.dev` + gitignore secrets；Runner/bootstrap 默认关，DE-P0-01 用进程环境叠加打开 | 仅有部分实现（模板默认不能一次跑通；机制可用） |

不得把 VERIFY 当时“开关未开导致链路在路由处断开”再写成当前能力失败：后续 RESUME/WORKER/PUBLISH 已在同一代码上打开开关并跑通。

### 5.2 local

| 组件 | 现状 | 判定 |
|---|---|---|
| MySQL / Kafka | `compose.infrastructure.yaml`；启动指南给出只起基础设施命令 | 已有代码但未完成真实运行验证（本轮不启动） |
| Nacos | 仍在含九应用的 `compose.yaml`；必须 `--no-deps nacos` | 已有代码但未完成真实运行验证。误 `up` 会占 8081–8089 |
| Doris 物理机 | `.env.local.example` 默认 `192.168.0.198:9030`；启动指南记录该地址曾不可达 | **当前不可验证**。不判定整个 local 不合格，也不用 dev Doris 冒充 |
| 九服务 IDEA 启动条件 | `.run/` + EnvFile → `.env.active`；JDK 21；密码来自 secrets | 已有代码但未完成真实运行验证（本轮不启动 IDEA） |
| 本地配置和密钥生成 | `create-local-secrets.sh` 生成库密码、Nacos、gateway token、API Key **哈希** yaml、可选明文 caller 文件 | 脚本已实现。本轮只确认文件是否存在，不读内容：`identity_api_keys.yaml` 存在；`identity_api_key.caller` **不存在**。yaml 已存在时脚本不会再写出明文 |

local 默认 `DORIS_ENABLED=false`，Data Service local profile 只有 LOCAL_FILE storage-profile。local 上查 Doris ODS 不是默认路径。

---

## 6. 正式工程质量

| 项 | 判定 | 说明 |
|---|---|---|
| Mock / POC 混入正式运行路径 | 受控，需纪律 | `MockWorkerExecutor` 仅 `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED=true` 装配，与 `OrderWorkerExecutor` 互斥；默认 false。DE-P0-01 Worker 走的是 Order Executor + Doris Writer。`MockPhysicalReader` 被 Doris Reader **复用过滤分页**，不是存储引擎；PUBLISH-03 已用 Snapshot `storageEngine=DORIS` + SQL 对账区分。POC 数据集（`dataset.poc.*`、`ods_order_poc`）是当前唯一已发布查询面，**验收资产，不是生产模型**。新业务必须新 datasetId / 新表 |
| 硬编码测试数据 / 测试专用配置 | 部分存在 | Mock 默认输出 `ORDER-POC-001`；16 个 Doris IT 写死 `192.168.0.198`；CI 用一次性密钥。默认应用路径不启用 Mock。`OdsPublicationOrchestrator` 硬编码 `dataset.poc.ods-orders`，DE-P0-01 正确避开，改走 v2 + 手工 API |
| 服务启动配置 | 基本清晰，有摩擦 | IDEA 指南完整；env example 缺 lease 键；Nacos 与应用同文件 |
| 数据库初始化及迁移 | 已有代码且真实运行通过（dev） | 六服务 Flyway；gateway/identity/scheduler 无库。本轮未在干净库重放 |
| 异常处理 / 日志 / 可观测性 | 仅有部分实现 | CorrelationId 有；无 Prometheus 业务指标、无查询审计表。VERIFY 对虚构 Write Intent 曾 500（P2 错误映射）。开发排障够用日志 + SQL，不够生产观测 |
| 自动化测试 | 资产存在，本轮未执行 | 180 / 66 / 16 如上。Gateway / Identity 认证有集成测试 |
| 安全或数据隔离 | 开发可接受，生产不足 | Gateway 认证拒绝已证；`/internal/**` 无认证，依赖网络隔离。Data Service **不读取** `X-Caller-Id`（`QueryExecutionController` 写明 trusted internal POC）。dev Doris `root` 空密码、Kafka 无 ACL 见启动指南 §13.7。DE-P0-01 用独立 dataset v2 隔离 Pointer，做法正确 |

不建议删除 POC / Mock / CI 编排：它们仍是验收与回归资产。纪律是：**默认关闭 Mock；新业务不用 `dataset.poc.*` 当生产模型；发布证据必须带 `storageEngine=DORIS`。**

---

## 7. Gateway 外部认证独立核验

DE-P0-01 已用 Data Service 内部接口完成 Doris 查询。本轮只调查，不获取、猜测或输出密钥，不修改认证配置，不进行未授权正向调用。

### 7.1 生成、配置、授权

| 环节 | 实现 | 位置 |
|---|---|---|
| 凭证格式 | `X-Api-Key: <keyId>.<secret>`，恰好一个 `.` | `ApiKeyAuthenticationService.parse` |
| 存储 | 只存 SHA-256；无 Identity 数据库 | `ApiKeyCredentialRepository`；`identity.api-keys` |
| 生成 | `create-local-secrets.sh`：随机 secret → yaml 哈希；明文写入 gitignore 的 `identity_api_key.caller`，**不打印** | `deploy/compose/create-local-secrets.sh` 约 119–147 行 |
| 加载 | IDEA：`SPRING_CONFIG_ADDITIONAL_LOCATION=optional:file:./deploy/compose/secrets/identity_api_keys.yaml` | env example |
| 服务间令牌 | Gateway 与 Identity 共享 `IDENTITY_GATEWAY_TOKEN`；为空则 `/api/**` 503 | `CallerAuthenticationFilter` / `InternalAuthenticationController` |
| 授权 | **只有认证，没有 403 授权分支**。通过即转发白名单 | 过滤器不读 dataset/query ACL |
| 轮换 | 同一 callerId 可并存两个 keyId | 仓库注释与单测 |

当前本机：哈希 yaml **存在**；明文 caller 文件 **不存在**。yaml 已存在时脚本跳过明文重建。因此本调查窗口**没有**可安全使用的合法测试明文。这与 VERIFY B5 一致，不是新回归。

IDEA 启动指南 §13.6（2026-12-21）曾记录带 API Key 的 Ingestion `202`。那是更早冒烟、且发生在 caller 文件可能仍存在的窗口。DE-P0-01-VERIFY（更严格、不读 secrets）将有效 Key 正向路径标为 BLOCKED。本轮**不**把 12-21 冒烟升级为当前 Gateway 查询验收。

### 7.2 外部正式接口与到 Data Service 的链路

Gateway 白名单（`services/gateway/src/main/resources/application.yml`）：

- `POST /api/ingestion/events/{ORDER,PAYMENT,REFUND}` → `lb://ingestion` 内部路径
- `POST /api/datasets/*/queries/*/versions/*/execute` → `lb://data-service`
- `GET` read-resolution / resolved-read-context / published-version / read-contract

不在白名单：Write Intent、Manifest、Validation、Publish、Pipeline、Task Control。外部调用方不能经 Gateway 发布。

链路：客户端 Key → Gateway 过滤器 → `POST /internal/auth/verify`（带 `X-Gateway-Token`）→ 包装请求只保留可信 `X-Caller-Id`，剥离 Key → 下游。Data Service 执行入口**不消费** `X-Caller-Id`。

### 7.3 认证、错误、审计

| 场景 | HTTP / code | 证据 |
|---|---|---|
| 无 Key / 错 Key / 禁用 / 过期 | 401 `UNAUTHORIZED` | 代码 + VERIFY 运行 + `GatewayAuthenticationIntegrationTest` |
| Identity 不可用或 token 空 | 503 `AUTHENTICATION_UNAVAILABLE` | 代码 + 集成测试 |
| `/internal/**` 经 Gateway | 404 `ROUTE_NOT_FOUND` | VERIFY |
| 审计 | 仅日志 `keyId`/`callerId`，无审计表 | 部分实现 |

测试资产：`GatewayAuthenticationIntegrationTest`、`GatewayRoutingIntegrationTest`、`ApiKeyAuthenticationServiceTest`、`InternalAuthenticationControllerIntegrationTest`。本轮未执行。

### 7.4 是否阻塞开始业务开发

**否。作为独立后续验收事项。**

理由：

1. 业务适配器开发与联调可走已验证的内部 Ingestion / Data Service，与 CI 后半段相同。
2. Gateway 拒绝未认证请求已经在 DE-P0-01 证实，安全默认关闭成立。
3. 正向 Key 路径缺的是**可交付的明文凭证与一次查询验收**，不是认证代码。
4. 即使走通 Gateway，Data Service 仍无查询 ACL；那是生产项，不是当前业务开发前置。

---

## C. 业务开发前必须完成的阻塞项（P0）

**无。**

复核后，没有必须先改代码/配置才能让程序员开始第一来源接入开发的底座空洞。

DE-AUDIT-03 当时的 P0（联调开关、真实 Doris 发布查询、可重复发布步骤）已被 DE-P0-01 在 **dev** 上用运行证据关闭。Worker Runner 默认关闭、路由默认空、bootstrap 默认关，属于**安全默认**，启动指南已列出打开方式；DE-P0-01 已证明打开后链路成立。它们不再是“尚未实现的平台能力”。

明确排除出 P0 的常见误判：

| 误判为 P0 的项 | 为什么不是 |
|---|---|
| 美团 / 京东 / POS / 淘宝适配器 | 这是第一批业务任务 |
| Gateway API Key 查询 | 独立验收；内部查询已通 |
| local Doris 不可验证 | 不否定 local 整体，也不否定 dev Doris |
| 自动发布 | 手工内部 API 已通，扩展指南 §4 即该路径 |
| Scheduler / XXL-JOB | 事件驱动首期不需要 |
| DWD/DIM/DWS/ADS、完整 IAM、DAG 引擎 | 非当前必需 |

---

## D. 可以并行或后续完成的事项（P1 / P2）

### P1（与第一来源开发并行，不应卡住开工）

| ID | 项 | 说明 |
|---|---|---|
| P1-01 | 第一来源适配器（建议美团外卖） | form 原样留存、MD5 验签、`{"data":"ok"}` ACK、映射现有 Ingestion 契约。依据 `docs/integration/meituan-waimai-ingestion.md` 与 samples。不要空插件平台 |
| P1-02 | 来源字段 → 新或现有 Executor 映射 | 真实报文不会带 POC `order_id` 形状；用独立 datasetId，不要改已发布 Digest |
| P1-03 | Gateway 有效 Key 查询验收 | 由持有密钥的人发放 gitignore 明文，或新增 keyId（不覆盖已有 yaml）。验收：`POST /api/datasets/dataset.poc.ods-orders-v2/queries/ods-orders-v2.search/versions/v1/execute` 与内部查询同一行。不改认证代码 |
| P1-04 | env example 补 lease/heartbeat 键名与示例值 | 保持默认 `RUNNER_ENABLED=false`。减少新开发者复制模板后启动失败 |
| P1-05 | 扩展指南口径对齐 | §11.5 改为 IDEA+基础设施；补半页“来源适配器最小路径”；启动指南 §13.6 同步 DE-P0-01 |
| P1-06 | 本分支纳入 CI 或保留手动 dev 验证策略 | CI 仍是 LocalFile，不能替代 Doris |

### P2（生产 / 运维，不阻塞当前业务开发）

查询 caller 白名单、发布 actor 审计表、任务失败只读 API、自动发布订阅、Heartbeat 续租采样、指标/告警、备份、internal 端口网络隔离、ADR-0007 取消语义、Pointer 回退 API、Refund 最小链路（若首期范围包含退款再提前）。

京东 / POS / 淘宝：第二来源，等第一来源适配模式稳定后再做。

---

## E. 暂不需要开发的事项

**已有实现、不要重做：**

- Ingestion JSON 事务 + Outbox + 幂等
- Kafka accepted / execution-requested / result + 消费重试 + DLT
- Task 权威状态、fencing、Accepted Result
- Worker Claim / 定向 Target Task ID / Executor SPI / Doris ODS Order Writer
- Pipeline 不可变版本（钉住，不做引擎）
- Write Intent → Manifest v2 → Validation → prepare → publish → Pointer CAS
- Data Service 按 Pointer 成员精确路由 Reader
- Gateway API Key 认证过滤器与 Identity 哈希仓库
- Flyway 分库、IDEA `.run/`、secrets 脚本、POC bootstrap

**未来扩展，现在不要开工：**

- DWD / DIM / DWS / ADS
- Scheduler / XXL-JOB / DolphinScheduler
- Redis
- 完整 IAM / 组织角色
- Pipeline snapshot 执行引擎 / DAG
- Resource 数据源管理台
- Kubernetes、Flink/Spark
- 通用 DQ 平台、OpenAPI 门户、管理 UI
- 为空而空的 SPI/插件平台

---

## F. 最终结论（三选一）

**2. READY WITH CONDITIONS**

证据与原因：

1. **底座闭环已在当前代码 + dev 真实基础设施跑通**（DE-P0-01-VERIFY → RESUME-01 → WORKER-01 → PUBLISH-01/02/03）：JSON 接入 → MySQL/Outbox → Kafka → Task → 定向 Worker → Doris ODS → 人工发布 → Data Service 查询，三方对账为 Doris，不是 LocalFile/Mock。
2. **程序员开始真实业务接入所需的扩展点已经存在**：Ingestion 契约、sourceId 路由、Executor SPI、Writer/Reader、独立 datasetId、发布控制面。扩展指南以支付观察 POC 为模板，可复制。
3. **真实平台适配器尚未实现**，这是开工后的第一项业务交付，不是开工前置。官方回调直连现有入口会失败——这是预期，不是底座未就绪。
4. **非阻塞限制**（必须写进开工约定）：Gateway 有效 Key 查询未验收；local Doris 不可验证；联调开关默认关闭；发布需手工内部 API；POC 表不是生产模型；Heartbeat 续租未采样；本分支无 CI。

选择 READY 会掩盖上述限制。选择 NOT READY 会把第一来源适配器误判成平台 P0，推迟已经具备条件的业务开发。

---

## G. 最小后续任务计划（最多 5 项）

按优先级。每项都可独立验收，不依赖未列任务。

### 1. DE-BIZ-01：美团外卖最小接收适配器

- **范围**：专用接收端（不要通用插件平台）。覆盖已核验的 form POST：原样留存原始 body/Content-Type、官方 MD5 验签、成功才返回来源 ACK、映射平台头后写入现有 Ingestion JSON 契约。失败签名拒绝且不 ACK。可用脱敏 samples，不要求一次覆盖全部回调类型。
- **验收**：用仓库内一份脱敏 form 样本：验签失败不落可信事实、不 ACK；验签成功则 Ingestion 记录可查、Outbox PUBLISHED、原始 SHA 可追溯。不把 Task/Doris 作为本任务必过项（可顺带到路由后的 Task，但不是本范围）。
- **依赖**：无代码依赖。输入文档：`docs/integration/meituan-waimai-ingestion.md` 与 `samples/meituan`。

### 2. DE-BIZ-02：美团订单观察 → 独立 ODS 数据集

- **范围**：独立 datasetId / 物理表 / Executor / Writer / Reader / Contract。禁止改 `dataset.poc.*` Digest。字段以来源已核验项为准，不得伪造支付流水。
- **验收**：一条映射后的内部 JSON 经现有链路落到 Doris 新表；Validation PASSED；独立 Pointer 发布；Data Service 内部查询命中；共享 `dataset.poc.ods-orders-v2` Pointer 不变。
- **依赖**：DE-BIZ-01 的 Ingestion 记录；DE-P0-01 已证明的发布步骤（PUBLISH-01 §10.1 可复用，换 datasetId）。

### 3. DE-GW-01：Gateway API Key 查询验收（独立，可不改代码）

- **范围**：由密钥持有人发放已登记 keyId 的明文（gitignore）。一次 `POST /api/datasets/dataset.poc.ods-orders-v2/queries/ods-orders-v2.search/versions/v1/execute`。不改认证实现，不把明文写入报告。
- **验收**：无 Key 401（已有）；有效 Key 200 且 `field.order-id` 与 DE-P0-01 行一致；Snapshot 仍为 DORIS。
- **依赖**：现有已发布 v2 Pointer（DE-P0-01-PUBLISH-03）。与 DE-BIZ-01 无依赖，可并行。

### 4. DE-DX-01：联调模板与扩展指南最小对齐（文档 / env example）

- **范围**：`.env.local.example` / `.env.dev.example` 增加 lease/heartbeat 键（默认仍不启用 Runner）；扩展指南 §11.5 改为 IDEA+基础设施；补“来源适配器最小路径”一小节；启动指南 §13.6 标注 DE-P0-01 已通过。不改 Java。
- **验收**：新开发者只读这三处即可列出：基础设施命令、九服务启动、联调三项开关、适配器不直连 `/api/ingestion` 的原因。
- **依赖**：无。

### 5. DE-CI-01（可选并行）：为工作分支决定验证入口

- **范围**：要么把 `feature/idea-developer-edition` 纳入现有 `ci.yml`，要么书面固定“以手动 dev Doris 验证为准、CI 只保证 LocalFile”。禁止把 CI LocalFile 绿当作 Doris 通过。
- **验收**：PR/分支有明确门禁策略；Doris IT 仍门控。
- **依赖**：无。不阻塞 DE-BIZ-01。

---

## 附录 A. 本轮检查的关键文件

- 本目录 DE-AUDIT-03、DE-P0-01-VERIFY / RESUME-01 / WORKER-01 / PUBLISH-01 / PUBLISH-02 / PUBLISH-03
- `DE-PLAN-01`、`DE-REVIEW-01`、`DE-S0-VERIFY-01`（基线代理，非重跑）
- Gateway：`CallerAuthenticationFilter`、`application.yml` 路由、`GatewayAuthenticationIntegrationTest`
- Identity：`ApiKeyAuthenticationService`、`ApiKeyCredentialRepository`、`InternalAuthenticationController`、`create-local-secrets.sh`
- Ingestion：`IngestionEventService`（JSON-only）
- Task Control：`application.yml` `routes: {}`
- Worker：`OrderWorkerExecutor`、`PaymentObservationExecutor`、`MockWorkerExecutor`
- Data Service：`QueryExecutionController`
- 文档：`business-extension-guide.md`、`idea-local-startup-guide.md`、`ods-v2-order-query-onboarding.md`、`meituan-waimai-ingestion.md`
- 环境：`.env.local.example`、`.env.dev.example`、`.github/workflows/ci.yml`

未读取任何 secret 文件内容。未连接 MySQL / Kafka / Nacos / Doris。未启动进程。

## 附录 B. Git 状态保持

复核结束时再次 `git status`：工作区相对 `4380475ce4b424842f847dc71a597b99bf097d8d` 仍干净。本文件为唯一拟新增路径。未执行 commit / push。
