# MTX Data Platform Developer Edition — 美团订单端到端人工验收操作手册

> **文档类型**：派生操作手册（Acceptance Runbook）
> **适用范围**：`dev` 环境，本机 `java -jar` 启动服务（**非 Docker / Compose 应用容器**）
> **编制日期**：2026-12-24；**当前 HEAD 复跑**：2026-12-29
> **编制基线（当前）**：分支 `feature/developer-edition-example`，HEAD `dbb5a6b92fd15bb4a48f9d35dffebef6b2af53c2`
> **历史编制基线**：`b85761f019d7ae010dd2b2b61a84fcaeebfb3bab`（2026-12-24）。下文 §1.2 起逐步命令多数仍可用，但 **§1.1 停止条件、§14 ADS 未实现、§17 N1/N8 已过期**。以 **§A 2026-12-29 实测** 与 [美团外卖接入契约](../integration/meituan-waimai-ingestion.md) 为准。
> **证据等级**：单元 / Mock ≠ 真实 Doris IT ≠ Dev E2E ≠ 全仓 Maven ≠ 真实美团平台验签。不得把其中一种写成另一种。本轮 Dev E2E = `SYNTHETIC_TEST`（脱敏样本 + `.env.dev` 测试密钥）。真实平台验签 = `UNVERIFIED`。
> **维护责任**：工程负责人。任何服务端口、路由、表结构、配置项变化后必须同步本手册。
> **权威来源**：路径、字段、表名以当前代码与接入契约为准；§A 以外的历史实测表不改写成当前结果。

---

## A. 2026-12-29 当前 HEAD Dev E2E 实测（必须先读）

> **2026-12-31 追加：DWD → DIM 自动建任务 Dev E2E 证据**见 §A.7（本节其余内容为 2026-12-29 基线，未改动）。

本轮只跑 **Dev**，本机已有 `java -jar` 服务（ingestion/worker/task-control/platform-management/data-service/identity/pipeline 在验收开始时已 UP；gateway 后补启动；scheduler 未作为业务依赖）。**未访问生产库**。DWS query v2 契约注释与单元测试为工作区未提交改动，不改变发布链业务逻辑。测试订单号独立，未删除既有 Doris 行；发布会 **前进 Pointer**，历史版本仍可通过 `datasetVersionId` 查询。

| 等级 | 本轮结论 |
|---|---|
| 全仓 Maven | **未通过**（2026-12-29，对当前 HEAD + 工作区）：Tests run **1913**，Failures **13**，Errors **190**，Skipped **1**。失败分类见 §A.6，**不能**写成回归通过 |
| 单元 / Mock | DWS Catalog query **v2**、Writer 同 Claim 同内容/不同内容（Mock）已跑通，见 §A.5 |
| 真实 Doris IT | Writer 同 Claim 同内容/不同内容 **PASS**（`DorisMeituanOrderWriterAdapterIntegrationTest`，3/0/0）。**不是**全链路 Executor 重试 |
| Result Service IT | 精确重复提交 **PASS**（测试 MySQL `worker_runtime_test_db`）：首次 `CREATED`、重复 `DUPLICATE`、Outbox 仍 1 |
| Dev E2E | **部分 `DEV_E2E_ACCEPTED`**：回调/ODS/441 五层写入与发布、Data Service（含 DWS **query v2**）、Gateway 带 Key 查询已实测 |
| 全链路同 Claim Executor 重试 | **未验证**（无安全 HTTP 入口；未杀进程、未重放 Kafka） |
| 真实美团验签 | **UNVERIFIED** |

独立测试号：`order_id=900000029122941001`（441）、`900000029122940001`（440）、`900000029122855001`（855）、`900000029122969001`（969）、`refund_id=800000029122901` / `order_id=900000029122994001`（part+agree）。

### A.1 环境与人工触发点

1. 载入 `deploy/environments/.env.dev`（不要 `source`，见 §1.4）。
2. 九服务用 **非 Docker** `java -jar`（或 IDEA EnvFile）。本轮未重启已健康的 7 个服务。
3. **必须人工触发（无 Scheduler）**：
   - 观察 ODS：回调后由 Task Control 路由自动建 `MEITUAN_*_OBSERVATION` 任务。
   - 441 DWD/DIM/DWS/ADS：`POST http://127.0.0.1:8087/internal/tasks`。
   - 每层发布：`POST /internal/write-intents` → `/manifest` → `/validation`（`ruleSetVersion=1`）→ `/prepare-publication` → `/internal/publications/{id}/publish`。

> **2026-12-31 更新（441 订单 ODS 发布已自动）**：`MEITUAN_ORDER_OBSERVATION` 成功后，Task Control 的
> `MeituanOdsPublicationTrigger` 会自动调用 `POST http://127.0.0.1:8083/internal/meituan-ods-publications`，
> 由 Platform Management 复用同一套 WriteIntent → Manifest → Validation → Prepare → Publish 完成 ODS 发布，
> 并把进度写回 `task_ingestion_event_inbox.ods_publication_status`。因此**本节的 441 ODS 手工发布步骤不再是必需**，
> 仅在排障或需要显式重放时使用；手工再调一次不会产生第二条 Publication（幂等键与 Pointer CAS 兜底）。

> **2026-12-31 更新（DIM / DWS / ADS 发布已自动，任务创建仍手工）**：`MEITUAN_ORDER_STATUS_DIM_TRANSFORM`、
> `MEITUAN_ORDER_DWS_DAILY_AGGREGATE`、`MEITUAN_ORDER_ADS_DAILY_METRIC` 成功后，分别由
> `MeituanDimPublicationTrigger` / `MeituanDwsPublicationTrigger` / `MeituanAdsPublicationTrigger`
> 自动调用 `POST /internal/meituan-{dim,dws,ads}-publications` 完成发布，进度分别记录在
> `task_dim_publication_progress` / `task_dws_publication_progress` / `task_ads_publication_progress`。
> 每层的 WriteIntent → Manifest → Validation → Prepare → Publish 手工链路已不再必需，
> 仅在排障或需要显式重放时使用；重复触发不会产生第二条 Publication。
> 其它观察层（440/855/969/退款）**仍未自动发布**，仍按本节手工执行。

> **2026-12-31 更新（DWS → ADS 任务创建已自动）**：DWS Publication COMMITTED 现在会在**发布事务内**
> 写入 `dataset_publication_event_outbox`（`schemaVersion=2`），经 Kafka 由 Task Control 的
> `PublicationCommittedDwsAdsService` 自动创建一条 `MEITUAN_ORDER_ADS_DAILY_METRIC` 任务，
> 再由既有 `MeituanAdsPublicationTrigger` 自动发布。
> 因此**「DWS → ADS」这一段不再需要手工 `POST /internal/tasks`**；
> 幂等账本为 `task_publication_downstream_creation`，唯一身份 `(下游任务类型, upstream_publication_id)`。
> **仍未自动**：DWD → DIM 与 DIM → DWS 的任务创建，仍按本节手工执行。
> 相关配置：`task-control.meituan-order-ads.pipeline-id`（未配置时消费失败关闭并重试，不会静默跳过）。

签名：用 `INGESTION_MEITUAN_CONSUMER_SECRET` 与 **配置中的** `INGESTION_MEITUAN_REQUEST_URL`（当前为 `http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status`，**所有路径共用这一 URL 参与 MD5**）替换样本 `sig=REDACTED`。实现与 `MeituanSignatureVerifier` 一致：参数名排序、值两次解码、`url + "?" + joined + secret`。

### A.2 回调命令模板

```bash
# 将脱敏 .form 替换独立 order_id/refund_id 后重算 sig，再 POST
curl -sS --noproxy '*' -m 20 \
  -H 'Content-Type: application/x-www-form-urlencoded; charset=UTF-8' \
  --data-binary @signed.form \
  "http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/{order-status|delivery-status|meal-assessment|meal-done|refund}"
# 预期：HTTP 200，body 恰好 {"data":"ok"}
```

### A.3 本轮实测结果（2026-12-29 16:44–16:45 +08）

证据目录：`~/.data-platform/acceptance/2026-12-29-meituan-head-e2e/`（不入库）。

| 项 | 结果 | 关键证据 |
|---|---|---|
| 441 ACK / 幂等 / ODS | **PASS** | ACK `{"data":"ok"}`；重复 POST 后 `ingestion_record` 仍 1；Worker `74c6e562e1354afc89f35ed46e45e187` SUCCEEDED；Doris `ods_meituan_order` 1 行 |
| 440 | **PASS** | Worker `430210430ff945c489ccb31a6095b2ea`；`ods_meituan_delivery` 1 行 |
| 855 | **PASS** | Worker `a43def0f31f641c7a50a7ae394956e8e`；`ods_meituan_meal` 855 一行 |
| 969 | **PASS** | Worker `c68c537df285490ca749db2bf189d56e`；与 855 独立行 |
| 退款 part / agree | **PASS** | Worker `08d05074…` / `bfe742fc…`；`raw_notify_type` part=1、agree=1 |
| 观察 ODS 发布 + Data Service | **PASS** | 441/440 Pointer rev **2**；meal/refund Pointer 先 855/part 再 969/agree，当前只暴露最新一行；855 钉 `datasetVersionId=version-29126ea39bab0e490eb04d2ee0fb59db` 查到 1 行 |
| DWD | **PASS** | 人工任务 `8adcf3f03b3245328b03a6dfea2be297`；发布 `version-b8d19661d08ece8909691ab02a6d43d0` pointerRevision **2**；查询 `totalRows=1`，`order-status=UNVERIFIED`（status=2） |
| DIM | **PASS** | 任务 `660d42ac65d348eab7b54680a23b0110`；发布 pointerRevision **2**；查询 `rawStatus=2` `totalRows=1` |
| DWS 写入/发布 | **PASS** | 人工任务 `c78b474e59234e8b9091b8407932175b`，`stat_date=2026-12-06`，Doris `order_count_total=1`；发布 pointerRevision **2** |
| DWS Data Service 查询 | **PASS（query v2）** | Pointer pin `contractVersion=v2` digest `d0564a27…`；`…/queries/…/versions/v2/execute` HTTP 200 `totalRows=1`，字段与 Doris Claim 行 `c78b474e…` 一致。手册旧命令 query **v1** 对当前 Pointer 返回 409 `PUBLISHED_CONTRACT_BINDING_CONFLICT`（v1 绑定历史 digest `761b2f5b…`），属查询版本钉错，不是字段映射失败。Catalog 现仅暴露 query v2（与 `CONTRACT_VERSION` 同步）；单元测试锁定该绑定 |
| ADS | **PASS** | 人工任务 `c4ac54334ef141bea0db7f8de26006ec`；查询 `totalRows=1`，字段与 Doris 一致（1/0/1） |
| 全链路同 Claim Executor 重试 | **未验证** | Task Control 无保持同一 Claim 四元组的再执行入口；`POST /internal/tasks` 与 `/attempts` 都会换 identity。不得用杀进程/改库/重放消息冒充 |
| Writer 同 Claim（分层） | **PASS（Mock + 真实 Doris IT）** | 见 §A.5；**不是**全链路重试 |
| Result Service 精确重复 | **PASS（测试 MySQL IT）** | 见 §A.5 |
| Gateway + API Key | **PASS（Dev E2E）** | 后补 `java -jar` gateway：`8081` health 200。无 Key：HTTP **401** `UNAUTHORIZED`。带 Dev API Key：DWS query **v2** HTTP **200**，`totalRows=1`，`pointerRevision=2`，`datasetVersionId=version-7972fac034a82d41c38425cb560cbc92`，字段与内部 `8089` 及 Doris Claim `c78b474e…` 一致。Key 明文不入库 |

历史 Pointer 未被删除：例如 ODS 订单从 rev 1 `version-379c5fbff56d3190d20bb1925e6968fc` 前进到 rev 2，旧版本仍在 `dataset_version`。

### A.4 可重复执行要点

- 换一组新的 `90000002912…` 订单号，避免幂等撞上本轮 `source_event_id`。
- DWD/DIM 的 `ods-row://` version 必须是 `OdsRowReader.toJson` 的 SHA-256（§10.2 脚本），不能用 `raw_payload_sha256`。
- DWS/ADS 输入：`dws-window://{statDate}`，version = `{"windowType":"STAT_DATE","statDate":"YYYY-MM-DD"}` 的 SHA-256（无换行）。
- 美团 Validation 必须 `ruleSetVersion=1`。
- DWS 查询必须用 Catalog 的 **query v2**（与 Pointer `contractVersion=v2` 同身份）。query v1 绑定历史 digest，对当前 Pointer 稳定 409，不得关掉绑定校验。
- **不要**把 Pointer 前进理解成「覆盖删除旧业务行」；旧 Claim 行仍在 Doris。

### A.5 分层自动化（不得与 §A.3 Dev E2E 混写）

| 项 | 证据类型 | 结果 | 命令 / 类 |
|---|---|---|---|
| DWS Catalog 仅 query v2 | 单元 | PASS（2/0/0） | `DwsMeituanOrderStatusDailyReadModelTest`（工作区未提交） |
| query v1 vs 已发布 v2 Pointer | 单元 Mock | PASS | `QueryExecutionServiceTest#shouldRejectStaleDwsQueryV1WhenPublishedPointerPinsContractV2` |
| Writer 同 Claim 同内容跳过插入 | Mock | PASS | `DorisWorkerOutputWriterAdapterTest#skipsInsertWhenDorisAlreadyHasTheSameContent` |
| Writer 同 Claim 不同内容冲突 | Mock | PASS | `DorisWorkerOutputWriterAdapterTest#rejectsDifferentExistingDorisContentBeforeRegistration` |
| Writer 同 Claim 同内容 / 不同内容 | **真实 Doris IT** | PASS（3/0/0） | `DorisMeituanOrderWriterAdapterIntegrationTest`；`DORIS_IT_ENABLED=true`，`192.168.1.50:9030/data_platform_poc`；新 `task_id`，不 DELETE 历史行；冲突路径原金额 `17.25` 未覆盖 |
| Result 精确重复提交 | **测试 MySQL IT** | PASS（1/0/0） | `ClaimAwareExecutionResultServiceIntegrationTest#commitsResultOutboxAndReportedStateTogetherAndSupportsExactRetry`：首次 `CREATED`，重复 `DUPLICATE`，Outbox 仍 1，work item `RESULT_REPORTED`。物理 Writer 为测试探针，**不是**业务 Doris 双写证明 |

未跑硬编码 `192.168.0.198` 的 `DorisWorkerOutputWriterAdapterIntegrationTest` / `DorisOdsPaymentWriterAdapterIntegrationTest`（目标不是当前 Dev Doris）。

### A.6 全仓 Maven（2026-12-29，当前 HEAD）

命令（dev 测试库 + Kafka `192.168.1.51:9092` + `DORIS_IT_ENABLED=true`，**未**设 `SPRING_PROFILES_ACTIVE=dev`）：

```bash
./mvnw -B -ntp test --fail-never
```

**BUILD FAILURE**（platform-management、worker-runtime、ingestion、data-service）。

**Tests run: 1913　Failures: 13　Errors: 190　Skipped: 1**

通过模块示例：contracts、contracts-example、gateway、identity、pipeline（5）、scheduler、task-control（79，含 Kafka IT）。`QueryExecutionServiceTest` 21/21、`DwsMeituanOrderStatusDailyReadModelTest` 2/2 通过。失败**不能**归因于本次未提交的 DWS 注释/测试。

| 类别 | 说明 |
|---|---|
| 环境 | ingestion 大量 IT：`Too many connections`（共享 dev MySQL 连接打满） |
| 既有测试配置 | 一批 Doris IT 把目标写死为 `192.168.0.198`，dev 实际是 `192.168.1.50`，静态初始化失败；V2 verifier/reader 因此 `NOT_FOUND` |
| 既有测试上下文 | worker 全量 `ApplicationContext`：test profile 关 Doris 后缺 ADS/DWS 相关 Bean |
| 共享测试数据 | `FuiouPaymentCallbackServiceIntegrationTest.invalidSignatureDoesNotWriteStorage`：共享 `ingestion_test_db` 残留行 |
| 门控跳过 | `Round6DorisPhysicalConnectivityTest`（未设 `PM_ROUND6_DORIS_PROBE`）→ Skipped 1 |

**不得**把「部分模块绿」或「Writer IT 绿」写成全仓回归通过。

### A.7 DWD → DIM 自动建任务 Dev E2E（2026-12-31，非 Docker）

**范围**：`feat(dim): auto-create task from dwd publication`。只验证 DWD Publication COMMITTED
自动创建 `MEITUAN_ORDER_STATUS_DIM_TRANSFORM`；DIM → DWS 不在本次范围。

**运行态**：本机 `java -jar`（task-control 8087、platform-management 8083、worker-runtime 8088、
ingestion 8084 已 UP），MySQL `192.168.1.50`、Kafka `192.168.1.51:9092`、Doris `192.168.1.50`。
**未使用 Docker / Docker Compose**。`task-control` 重启后 Flyway 应用 `V15`（`create task dim downstream creation`）。

**触发方式**：只发送真实美团 441 回调（`POST /internal/ingestion/meituan/callbacks/order-status`，
MD5 验签通过）。**未人工调用任何 Task 创建 API 或 Publication API**；ODS→DWD→DIM 全部由既有触发器
与新消费者自动完成。

| 环节 | 证据 |
|---|---|
| 回调 ACK | `HTTP 200 {"data":"ok"}` |
| ODS Task | `0301d192324e4931ad47a79d1de21de1` `MEITUAN_ORDER_OBSERVATION` → `SUCCEEDED` |
| DWD Task（自动） | `3615eb3455164ad68470d0072f6359ad` `MEITUAN_ORDER_DWD_TRANSFORM` → `SUCCEEDED` |
| DWD Publication（自动） | `publication-0d1a4eb1342375f375485de41e95296c` → `COMMITTED` |
| DWD 登记输入事实 | `ods-row://ods_meituan_order/0301d192.../79ef2176.../1/1`，digest `d6e692eeb7135ab5...` |
| DIM Task（本次新增，自动） | `cb13f91bf6644b94867dc43cead0b27b` `MEITUAN_ORDER_STATUS_DIM_TRANSFORM` → `SUCCEEDED` |
| DIM Task 输入 | **逐字等于** DWD 登记输入（同一 ref，同一 digest `d6e692ee...`），pipeline `203cdb3f...` / `v1` |
| DIM 幂等账本 | `task_dim_downstream_creation`：`(MEITUAN_ORDER_STATUS_DIM_TRANSFORM, ods-row://.../1/1)` → `TASK_CREATED` |
| DIM Publication（复用既有触发器） | `publication-36b79bff425009dca1113d98ce6bb210` → `COMMITTED`；`task_dim_publication_progress` = `COMPLETED` |

**重复投递 / 同一 ods_row_ref 被不同 DWD Publication 引用**：向真实 dev Kafka 投递一条
`schemaVersion=3` 事件，`publicationId=publication-e2e-dup-1798714047`、**相同** `ods_row_ref`。

| 观察项 | 结果 |
|---|---|
| 消费重试账本 | partition 0 / offset 3 → `PROCESSED`，`attempt_count=1`，`last_error_code=NULL` |
| `task_dim_downstream_creation` | 仍 **1** 行（`upstream_publication_id` 保留首次触发的 `publication-0d1a4eb1...`，仅审计） |
| DIM Task 数 | 仍 **4**（未新增） |

另用一条**不同** `ods_row_ref` 投递（`publication-e2e-noconfig-1798714068`）验证不过度去重：
新建 1 条账本行 + 1 个 DIM Task，总数变 5/6。证明幂等粒度是 `ods_row_ref` 而非「全局只建一个」。

**失败关闭（Pipeline 未配置）**：以 `TASK_CONTROL_MEITUAN_DIM_TASK_CREATION_PIPELINE_ID=""` 重启
task-control，再投递一条新 `ods_row_ref` 的 v3 事件（partition 2 / offset 5）：

| 观察项 | 结果 |
|---|---|
| 消费错误码 | `MEITUAN_ORDER_DIM_ROUTE_NOT_CONFIGURED`（失败关闭，未静默跳过） |
| 重试后状态 | `DLT_PENDING` → `task_execution_dead_letter` `forwarding_status=CONFIRMED`（11:04:30） |
| 该 `ods_row_ref` 的账本行 | **0**（未留下错误账本记录） |
| 新增 DIM Task | **0** |

**既有链路回归（同一 Dev 环境）**：ODS→DWD 与 DWS→ADS 的既有事件在同一次运行中全部
`PROCESSED`（partition 0 的 4 条、partition 1 的 5 条），无新增 DLT。
`dp.dataset.publication-committed.v1` 唯一一条历史 DLT（partition 2 / offset 4，
`MEITUAN_ORDER_ADS_ROUTE_NOT_CONFIGURED`，09:53:53）**早于本次变更**，与本次无关。

**未覆盖 / 风险**：Dev E2E 只走 441 单条回调，未覆盖多订单批量与跨分区并发；「进程重启恢复」
在自动化 IT 中以新建服务实例验证，Dev 侧只做了服务重启后账本仍判重复的间接观察；
DIM → DWS 仍为手工，本次未实现也未验收。

---

## 0. 阅读前必读：本文的边界与诚实声明

### 0.1 本文做什么

提供一份**可由开发人员逐步复制执行**的手册，用于验证一笔合成美团订单从 HTTP 回调进入数据平台，到最终通过 Data Service 查询的完整链路，并在每一步给出：

- 可复制的 macOS 命令；
- 预期结果；
- 失败时的检查方向；
- 安全停止条件。

### 0.2 本文不做什么

| 禁止项 | 本文的处理方式 |
|---|---|
| 使用 Docker / Docker Compose | 全部命令只针对本机已运行进程与远程 dev 中间件 |
| 重启或 kill 服务 | 只读探测 + 必要时**停止并交还人工**，绝不重启 |
| 清理日志 / 临时目录 / 数据目录 | 证据只追加写入 `~/.data-platform/acceptance/`，不删除任何既有内容 |
| 覆盖用户工作区修改 | 本文不修改任何代码、DDL、配置；不执行 `git checkout/stash/clean` |
| 直接向 MySQL 插入测试订单 | 订单只通过 HTTP 回调产生 |
| 跳过 Ingestion 伪造 Kafka 消息 | 所有 Kafka 消息只能由 Outbox 发布器产生 |
| 修改生产数据 | 仅 `data_platform_poc`（Doris）与 dev 各服务库 |
| 输出 / 要求粘贴密码、secret、Token | 全部通过本机环境变量读取；命令只判断"是否存在"，不打印值 |
| 为验收临时开 Actuator 或降低验签要求 | 明确禁止；缺失配置时本文选择**停止**，而不是放宽 |
| 修改代码 / DDL / 配置 / 部署状态 | 只新增本手册 |

### 0.3 三个必须区分的状态

本文反复强调，以下三者**不可互相替代**：

1. **数据已写入 Doris** —— 物理行存在，可用 SQL 查到；
2. **数据已发布** —— Manifest 登记 + Validation 通过 + Publication COMMITTED + Pointer 前进；
3. **数据可通过服务查询** —— Data Service / Gateway 按受控契约返回结果。

只有第 3 个状态成立，才算"业务可用"。第 1 个状态成立但第 2 个未完成，是当前 dev 环境的**常见中间态**。

---

## 1. 环境基线核验（必须先执行）

### 1.1 核验 Git 分支与 HEAD

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform
git rev-parse --abbrev-ref HEAD
git rev-parse HEAD
git status --porcelain=v1 --untracked-files=all
```

**预期结果**（2026-12-29 当前基线）：

```
feature/developer-edition-example
dbb5a6b92fd15bb4a48f9d35dffebef6b2af53c2
```

工作区应 **clean**（无未提交业务改动）。2026-12-24 基线 `b85761f0` 及当时脏工作区 **不再作为停止条件**。

> **停止条件**：若分支不是 `feature/developer-edition-example`，或 HEAD 不是任务指定提交，**停止执行**。不要在错误基线上做验收，也不要用 `git checkout` 切换分支。

### 1.2 核验九服务进程与端口

```bash
for p in 8081 8082 8083 8084 8085 8086 8087 8088 8089; do
  printf '%-6s %s\n' "$p" "$(curl -s --noproxy '*' -o /dev/null -m 3 -w '%{http_code}' "http://127.0.0.1:$p/actuator/health")"
done
```

**预期结果**：九个端口全部 `200`（`8086` 为 scheduler，仅健康检查，无业务能力）。

| 端口 | 服务 | 本次验收中的角色 |
|---|---|---|
| 8081 | gateway | 对外 `/api/**` 受控入口（API Key 认证） |
| 8082 | identity | API Key 校验（被 Gateway 调用） |
| 8083 | platform-management | 发布控制面：Write Intent / Manifest / Validation / Publication / Pointer |
| 8084 | ingestion | 美团回调接入、原始证据留存、Outbox |
| 8085 | pipeline | Pipeline 定义与不可变版本（Task Control 校验用） |
| 8086 | scheduler | **仅有启动类，无调度实现** |
| 8087 | task-control | 事件→任务、执行权与结果裁决 |
| 8088 | worker-runtime | 领取任务、执行 Executor、写 Doris、产出 Manifest |
| 8089 | data-service | 受控查询执行与物理读取 |

### 1.3 核验 dev 中间件连通性

```bash
for hp in 192.168.1.50:3306 192.168.1.50:9030 192.168.1.50:8848 192.168.1.51:9092; do
  h=${hp%%:*}; p=${hp##*:}
  printf '%-22s ' "$hp"
  nc -z -G 3 "$h" "$p" >/dev/null 2>&1 && echo OPEN || echo CLOSED
done
```

**预期结果**：四行全部 `OPEN`（MySQL 3306、Doris 9030、Nacos 8848、Kafka 9092）。

> **停止条件**：任一 `CLOSED` 时停止。中间件不可用会让后续步骤产生大量无意义失败。

### 1.4 载入 dev 环境变量（后续所有命令依赖）

本文所有命令都假设已在**当前 shell**执行过下面这段载入逻辑。**不要用 `source`**：`.env.dev` 里的 JDBC URL 含 `&`，`source` 会解析失败。

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

load_env() {
  local f="${1:-deploy/environments/.env.active}"
  [ -f "$f" ] || { echo "ENV FILE NOT FOUND: $f" >&2; return 1; }
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in ''|\#*) continue ;; esac
    local key=${line%%=*} val=${line#*=}
    case "$key" in *[!A-Za-z0-9_]*) continue ;; esac
    export "$key=$val"
  done < "$f"
}
load_env

# JDBC URL 解析（用于 mysql 客户端）
db_host() { printf '%s' "$1" | sed -E 's#^jdbc:mysql://([^:/]+):([0-9]+)/.*#\1#'; }
db_port() { printf '%s' "$1" | sed -E 's#^jdbc:mysql://[^:/]+:([0-9]+)/.*#\1#'; }
db_name() { printf '%s' "$1" | sed -E 's#^jdbc:mysql://[^:/]+:[0-9]+/([^?]+).*#\1#'; }

# 通用只读查询（表格输出，适合人读）：q <jdbcUrl> <user> <password> <sql>
# 注意：必须显式 -D 选库，否则 SQL 里的未限定表名会报 "No database selected"。
q() {
  local url="$1" u="$2" p="$3" sql="$4"
  MYSQL_PWD="$p" mysql --protocol=TCP \
    -h "$(db_host "$url")" -P "$(db_port "$url")" -D "$(db_name "$url")" -u "$u" \
    --connect-timeout=5 -t -e "$sql"
}

# Doris 查询（dev Doris 使用 root + 空密码）
qd() { MYSQL_PWD="${DORIS_PASSWORD:-}" mysql --protocol=TCP \
  -h "$(db_host "$DORIS_JDBC_URL")" -P "$(db_port "$DORIS_JDBC_URL")" \
  -D "$(db_name "$DORIS_JDBC_URL")" \
  -u "${DORIS_USERNAME:-root}" --connect-timeout=5 -t -e "$1"; }

# 各库快捷方式（表格输出，适合人读）
q_ing()  { q "$INGESTION_DB_URL"          "$INGESTION_DB_USERNAME"          "$INGESTION_DB_PASSWORD"          "$1"; }
q_tc()   { q "$TASK_CONTROL_DB_URL"       "$TASK_CONTROL_DB_USERNAME"       "$TASK_CONTROL_DB_PASSWORD"       "$1"; }
q_wr()   { q "$WORKER_RUNTIME_DB_URL"     "$WORKER_RUNTIME_DB_USERNAME"     "$WORKER_RUNTIME_DB_PASSWORD"     "$1"; }
q_pm()   { q "$PLATFORM_MANAGEMENT_DB_URL" "$PLATFORM_MANAGEMENT_DB_USERNAME" "$PLATFORM_MANAGEMENT_DB_PASSWORD" "$1"; }
q_ds()   { q "$DATA_SERVICE_DB_URL"       "$DATA_SERVICE_DB_USERNAME"       "$DATA_SERVICE_DB_PASSWORD"       "$1"; }

# 标量取值（无表头、无边框、单值）：用于 shell 变量赋值
# 必须用 -N -B：加 -t 时第 2 行是表头，取不到值。同样必须 -D 选库。
s() {
  local url="$1" u="$2" p="$3" sql="$4"
  MYSQL_PWD="$p" mysql --protocol=TCP \
    -h "$(db_host "$url")" -P "$(db_port "$url")" -D "$(db_name "$url")" -u "$u" \
    --connect-timeout=5 -N -B -e "$sql" 2>/dev/null | head -1
}
s_ing() { s "$INGESTION_DB_URL"           "$INGESTION_DB_USERNAME"           "$INGESTION_DB_PASSWORD"           "$1"; }
s_tc()  { s "$TASK_CONTROL_DB_URL"        "$TASK_CONTROL_DB_USERNAME"        "$TASK_CONTROL_DB_PASSWORD"        "$1"; }
s_wr()  { s "$WORKER_RUNTIME_DB_URL"      "$WORKER_RUNTIME_DB_USERNAME"      "$WORKER_RUNTIME_DB_PASSWORD"      "$1"; }
s_pm()  { s "$PLATFORM_MANAGEMENT_DB_URL" "$PLATFORM_MANAGEMENT_DB_USERNAME" "$PLATFORM_MANAGEMENT_DB_PASSWORD" "$1"; }
s_d()   { MYSQL_PWD="${DORIS_PASSWORD:-}" mysql --protocol=TCP \
            -h "$(db_host "$DORIS_JDBC_URL")" -P "$(db_port "$DORIS_JDBC_URL")" \
            -u "${DORIS_USERNAME:-root}" --connect-timeout=5 -N -B -e "$1" 2>/dev/null | head -1; }
```

**自检**（预期各返回一行值）：

```bash
echo "ingestion db : $(s_ing 'SELECT DATABASE()')"
echo "doris db     : $(s_d 'SELECT DATABASE()')"
echo "dwd tasks    : $(s_tc "SELECT COUNT(*) FROM task_instance WHERE task_type='MEITUAN_ORDER_DWD_TRANSFORM'")"
```

**说明**：`MYSQL_PWD` 只存在于当前进程环境，不出现在命令行参数里，也不会被 `ps` 看到。

> **安全提示**：不要执行 `env | grep PASSWORD`、`set -x`、`bash -x` 之类的命令，那会把密钥打印到终端或日志。本文所有命令都不打印任何密钥值。

### 1.5 建立证据目录（只新增，不删除）

```bash
export ACCEPT_HOME="$HOME/.data-platform/acceptance"
export RUN_ID="$(date +%Y%m%d-%H%M%S)"
export ACCEPT_DIR="$ACCEPT_HOME/$RUN_ID"
mkdir -p "$ACCEPT_DIR"
echo "本次验收证据目录: $ACCEPT_DIR"
```

**说明**：所有采集到的命令输出写入 `$ACCEPT_DIR`。该目录在仓库之外，不进入 Git，也不影响 `~/.data-platform/dev`（Worker 输出根目录）。

---

## 2. 能力现状总表（必须先读，避免误判）

下表是 **2026-12-24 编制时**的能力快照。**2026-12-31 起第 15 行（ADS）已按当前 HEAD 更新为「已实现 + 任务成功后自动发布」**，其余行仍保留编制时口径。行 10/16/21/23 相对当前 HEAD 已过期（退款观察 ODS 已交付、本轮 Dev 进程已开 runner/Manifest、Gateway 已用 Dev Key 查通）。**当前结论以 §A 与 §10.6 为准**，本表其余行不改写成 2026-12-29 结果。`health UP` 与"配置文件存在"都不构成链路通过。

| # | 环节 | 代码状态 | 需要运行验证 | 依据 |
|---|---|---|---|---|
| 1 | 美团回调 HTTP 入口 | 已实现 | 是 | `MeituanCallbackController` `POST /internal/ingestion/meituan/callbacks/{notifyType}` |
| 2 | Content-Type 校验（form） | 已实现 | 是 | `MeituanCallbackService.isFormContentType` |
| 3 | 原始回调字节留存 | 已实现 | 是 | `ingestion_source_raw_callback.raw_body` + `body_sha256` |
| 4 | MD5 验签 | 已实现 | 是（合成密钥） | `MeituanSignatureVerifier`；真实平台验签为 **UNVERIFIED** |
| 5 | form 解析 + 按字段白名单二次解码 | 已实现 | 是 | `MeituanFormDecoder` |
| 6 | 441 必填字段与类型校验 | 已实现 | 是 | `MeituanNotifyType.ORDER_STATUS` |
| 7 | 业务记录 + Outbox 同事务 | 已实现 | 是 | `IngestionEventService.ingestInTransaction` |
| 8 | Outbox → Kafka | 已实现 | 是 | `IngestionOutboxPublisher`，Topic `dp.ingestion.record-accepted.v1` |
| 9 | Task Control 按 sourceId 路由建任务 | 已实现 | 是 | `IngestionSourceRoutes` + `application-dev.yml` 路由 `meituan-waimai-order` |
| 10 | Worker 领取与执行 | 已实现 | 是（**当前进程 runner 关闭**，见 §3.4） | `WorkerExecutionPollingLoop` 受 `worker-runtime.runner.enabled` 门控 |
| 11 | ODS 写 Doris | 已实现 | 是 | `MeituanOrderExecutor` → `DorisMeituanOrderWriter` |
| 12 | DWD 写 Doris | 已实现 | 是（**需手工建任务**，见 §10） | `MeituanOrderDwdExecutor`，taskType `MEITUAN_ORDER_DWD_TRANSFORM` |
| 13 | DIM 写 Doris | 已实现 | 是（**需手工建任务**） | `MeituanOrderStatusDimExecutor`，taskType `MEITUAN_ORDER_STATUS_DIM_TRANSFORM` |
| 14 | DWS 写 Doris | 已实现 | 是（**需手工建任务**；任务成功后自动发布，见 §10.5） | `MeituanOrderDwsDailyAggregateExecutor`，taskType `MEITUAN_ORDER_DWS_DAILY_AGGREGATE` |
| 15 | **ADS** | **已实现** | 是（**需手工建任务**；任务成功后自动发布，见 §10.6） | `MeituanOrderAdsDailyMetricExecutor`，taskType `MEITUAN_ORDER_ADS_DAILY_METRIC` |
| 16 | Manifest 登记 | 已实现 | 是（**当前进程未启用**，见 §3.4） | `ManifestRegistrationController` 受 `platform.publication.manifest-registration.enabled` 门控 |
| 17 | Validation | 已实现 | 是（同上） | `ValidationRunExecutionController`，Rule Set `DATA_PLATFORM_POC/2` |
| 18 | Publication 提交 | 已实现 | 是 | `DatasetPublicationController` `POST /internal/publications/{id}/publish` |
| 19 | Published Pointer | 已实现 | 是 | `dataset_published_pointer.pointer_revision` |
| 20 | Data Service 查询（内部） | 已实现 | 是 | `QueryExecutionController` |
| 21 | Gateway 查询（对外） | 已实现 | **受限**：需要 API Key 明文，仓库中不存在（见 §13） | `gateway.auth` + `identity.api-keys` |
| 22 | 调度（按日自动汇总） | **未实现** | — | `services/scheduler` 仅有 `Application.java` |
| 23 | 退款回调全链路 | **未实现** | 否 | 美团退款业务实现已移除；`refund` 路径返回 `MEITUAN_CALLBACK_PATH_UNSUPPORTED`（见 §17.3 N8） |

### 2.1 已实现但容易被误认为"已通过"的点

- **Ingestion 只产出一条订单记录**：441 报文中的支付观察字段（`poiReceiveDetail`）随订单报文保留，但**不会**单独产出 PAYMENT 事件。见 `MeituanNotifyType` 类注释。
- **一个 sourceId 只能路由到一个 taskType**：`meituan-waimai-order` 只路由到 `MEITUAN_ORDER_OBSERVATION`。因此 DWD / DIM / DWS **不会自动触发**，必须按 §10 手工建任务。
- **一个已发布版本只含一个 Manifest 成员**：每个 `dataset_version` 绑定单个 `manifest_id`，`memberCount=1`。因此不同 `stat_date` 需要分别发布。

---

## 3. 前置条件一：运行时配置核验（本文最关键的一节）

### 3.1 为什么不能靠 `application.yml` 或启动脚本推断

当前运行中的 Ingestion 使用哪一套 `ingestion.meituan.*` 配置，**无法从仓库文件推断**，原因有三：

1. `services/ingestion/src/main/resources/application.yml` 中三项都是**环境变量占位符**：

   ```yaml
   ingestion:
     meituan:
       consumer-secret: ${INGESTION_MEITUAN_CONSUMER_SECRET:}
       request-url:     ${INGESTION_MEITUAN_REQUEST_URL:}
       require-signature: ${INGESTION_MEITUAN_REQUIRE_SIGNATURE:true}
   ```

   占位符的实际值来自进程环境、`-D` 参数、`SPRING_APPLICATION_JSON`、外部配置文件等，**任何一项都可能覆盖**。

2. `deploy/dev/e5-01-03-run-services.sh` 等脚本里内联了一个**合成密钥字面量**（仅用于历史一次性验收，本文不复制该值），它未被 `deploy/environments/.env.dev` 引用。IDEA 的 Run Configuration（`.run/3-ingestion.run.xml`）只注入 `SERVER_PORT=8084` 与 `deploy/environments/.env.active` 这一份 env 文件。**不得假设当前服务使用脚本中的合成密钥。**

3. Actuator 只暴露 `health,info`，`/actuator/env` 与 `/actuator/configprops` 返回 404（实测）。`MeituanCallbackService` 虽有 `signatureConfigured()` 方法，但**没有任何 Controller 暴露它**。

### 3.2 方法 A：零写入探测（进程环境 + 配置源穷举）

**该方法不产生任何写入**，但只能给出"是否可能已配置"的判断，不能给出配置值的正确性。

```bash
# 1) 定位 ingestion 进程
ING_PID="$(pgrep -f 'com\.mtx\.dataplatform\.ingestion\.Application' | head -1)"
echo "ingestion pid = ${ING_PID:-NOT_FOUND}"
```

```bash
# 2) 检查进程环境里是否存在美团相关键（只看键是否存在，不打印值）
for k in INGESTION_MEITUAN_CONSUMER_SECRET INGESTION_MEITUAN_REQUEST_URL INGESTION_MEITUAN_REQUIRE_SIGNATURE; do
  printf '%-40s %s\n' "$k" "$(ps -Eww -p "$ING_PID" | tr ' ' '\n' | grep -cE "^${k}=")"
done
```

```bash
# 3) 检查 JVM -D 参数里是否有同名属性
ps -p "$ING_PID" -o command= | tr ' ' '\n' | grep -iE '^-D.*(meituan|ingestion\.meituan)' || echo "no -D meituan property"
```

```bash
# 4) 检查其它配置源（Spring Boot 默认还会读工作目录下的 ./config/ 与 ./application.yml）
cd /Users/waynegao/Workspace/projects/learn/data-platform
ls -d config 2>/dev/null || echo "no ./config directory"
ls application.yml 2>/dev/null || echo "no ./application.yml"
echo "SPRING_APPLICATION_JSON present: $(ps -Eww -p "$ING_PID" | tr ' ' '\n' | grep -c '^SPRING_APPLICATION_JSON=')"
echo "SPRING_CONFIG_ADDITIONAL_LOCATION = $(ps -Eww -p "$ING_PID" | tr ' ' '\n' | grep '^SPRING_CONFIG_ADDITIONAL_LOCATION=' | cut -d= -f2-)"
```

**2026-12-24 实测结果**：

| 检查项 | 结果 |
|---|---|
| `INGESTION_MEITUAN_CONSUMER_SECRET` 在进程环境 | **0（不存在）** |
| `INGESTION_MEITUAN_REQUEST_URL` 在进程环境 | **0（不存在）** |
| `INGESTION_MEITUAN_REQUIRE_SIGNATURE` 在进程环境 | **0（不存在）** |
| `-D` 美团属性 | 无 |
| `./config/`、`./application.yml` | 均不存在 |
| `SPRING_APPLICATION_JSON` | 不存在 |
| `SPRING_CONFIG_ADDITIONAL_LOCATION` | 仅 `optional:file:./deploy/compose/secrets/identity_api_keys.yaml`（不含美团配置） |
| `deploy/environments/.env.dev` 中的 `*MEITUAN*` 键 | **0 个**（40 个键，无一与美团相关） |

**结论（方法 A）**：当前进程极可能 `consumer-secret` 为空、`request-url` 为空、`require-signature=true`（默认值）。此时**所有美团回调都会被拒绝**，错误码 `MEITUAN_SIGNATURE_NOT_CONFIGURED`。

> 方法 A 的局限：它证明的是"进程环境与已知配置源里没有该键"。理论上仍存在我们未枚举的注入方式（例如启动后通过不可变系统属性注入）。因此**必须用方法 B 做一次运行时确认**。

### 3.3 方法 B：证据表探针（推荐，最小成本，一次刻意失败的请求）★

**原理**：`MeituanCallbackService` 在验签/解析失败时，会把结论写进 `ingestion_source_raw_callback`：

- `request_uri` 列保存**服务端配置的 `request-url` 原值**（不信任客户端 Host 头）→ 直接回答"request-url 是否与回调 URL 一致"；
- `failure_code` 列区分 `MEITUAN_SIGNATURE_NOT_CONFIGURED` / `MEITUAN_SIGNATURE_MISSING` / `MEITUAN_SIGNATURE_INVALID` → 回答"consumer-secret 是否配置"；
- `signature_status` 列的 `SKIPPED` 只会在"密钥未配置且 `require-signature=false`"时出现 → 回答"require-signature 是否开启"。

**这是当前代码唯一能在不重启、不暴露密钥的前提下，同时回答三个问题的运行时手段。**

#### 3.3.1 探针的设计（为什么它不会产生业务数据）

探针请求体**只带 `order_id` 一个字段**，故意缺少其余必填字段。这样无论验签结论如何，处理链都会在进入 Ingestion **之前**终止：

| 分支 | 终止位置 | 是否写 `ingestion_record` |
|---|---|---|
| 密钥未配置 + require=true | ④ 验签 | 否 |
| 密钥已配置 + 无 sig | ④ 验签 | 否 |
| 密钥已配置 + sig 错 | ④ 验签 | 否 |
| 密钥未配置 + require=false | ⑤ 字段校验（缺 `app_id`） | 否 |

**因此该探针只会写入 1 行 `ingestion_source_raw_callback`，不会产生 `ingestion_record`、不会产生 Kafka 消息、不会写入 Doris。**

#### 3.3.2 执行探针

```bash
PROBE_ORDER="E2E-PROBE-$(date +%s)-$RANDOM"

curl -sS --noproxy '*' -m 10 \
  -o "$ACCEPT_DIR/probe-response.json" -w 'HTTP %{http_code}\n' \
  -X POST "http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status" \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  --data-urlencode "order_id=$PROBE_ORDER"

echo "--- response body ---"
cat "$ACCEPT_DIR/probe-response.json"; echo
echo "PROBE_ORDER=$PROBE_ORDER"
```

**预期 HTTP 状态**：`200`（该接口对任何失败都返回 200，只在响应体里区分成败）。
**预期响应体**：`{"data":"fail"}` —— 这正是"未通过验签/字段校验"的预期结果。

> 如果返回 `{"data":"ok"}`，说明该探针被当作有效回调接受了。**立即停止**：这说明验签被完全跳过，环境与本文假设不符，需人工确认配置。

#### 3.3.3 读取探针写入的证据行

```bash
q_ing "SELECT
         raw_callback_id,
         notify_type,
         request_uri,
         signature_status,
         parse_status,
         failure_code,
         received_at
       FROM ingestion_source_raw_callback
       WHERE business_key = '$PROBE_ORDER'
       ORDER BY received_at DESC LIMIT 1"
```

```bash
# 断言：探针没有产生 ingestion_record
q_ing "SELECT COUNT(*) AS probe_ingestion_records
       FROM ingestion_record
       WHERE raw_payload LIKE CONCAT('%', '$PROBE_ORDER', '%')"
```

**预期**：`probe_ingestion_records = 0`。

### 3.4 判定矩阵（把探针结果映射成结论）

把 §3.3.3 查到的 `request_uri` / `signature_status` / `failure_code` 代入下表：

| `signature_status` | `failure_code` | `request_uri` | 结论 | 下一步 |
|---|---|---|---|---|
| `REJECTED` | `MEITUAN_SIGNATURE_NOT_CONFIGURED` | 空串 | **密钥未配置**，`require-signature=true` | **停止**，见 §3.5 |
| `REJECTED` | `MEITUAN_SIGNATURE_MISSING` | 非空 | **密钥已配置**，请求缺 `sig` | 继续；`request_uri` 即签名必须使用的 URL |
| `REJECTED` | `MEITUAN_SIGNATURE_INVALID` | 非空 | **密钥已配置**，签名错误 | 继续；用 `request_uri` 重算签名 |
| `SKIPPED` | `MEITUAN_FIELD_MISSING:*` | 空串 | **密钥未配置且 `require-signature=false`**，验签被跳过 | 可用，但证据等级仅为 `SKIPPED`，**不得**作为验签通过的证据 |

**关键结论**：

1. **`request_uri` 列就是权威的 `request-url`**。用它和 `http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status` 逐字比较，即可回答"request-url 是否与回调 URL 一致"。历史数据中该列值为 `http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status`（11 行全部一致），但这属于**上一批进程**的配置，本次必须重新确认。
2. **`require-signature=false` 并不会放宽已配置密钥的校验**。代码分支是：

   ```java
   case VERIFIED -> "VERIFIED";
   case NOT_CONFIGURED -> requireSignature ? "REJECTED" : "SKIPPED";
   default -> "REJECTED";   // SIGNATURE_MISSING 与 REJECTED 一律拒绝
   ```

   即：该开关**只影响"密钥缺失时是否放行"**，绝不会让错误签名通过。这是刻意设计，不允许为验收把它关掉。

### 3.5 若密钥未配置：处置选项（本文不代为执行）

**不要**为了继续验收而关闭验签，也**不要**重启服务。请按下列顺序处理：

| 选项 | 内容 | 是否属于本文范围 | 影响 |
|---|---|---|---|
| **A** | 由启动服务的人（服务所有者）确认密钥来源，并在**明确授权重启**的前提下，向 Ingestion 进程注入 `INGESTION_MEITUAN_CONSUMER_SECRET` 与 `INGESTION_MEITUAN_REQUEST_URL` 后重启 | **否**（需要重启授权） | 重启会中断正在执行的 Claim；未完成 work item 依赖租约过期后由 runner 接管 |
| **B** | 承认当前进程无法接收任何带签名的回调，本次验收**在 §3 处终止**，改为验证"拒绝路径"本身 | 是 | 可验证安全边界（失败关闭），但无法验证正向链路 |
| **C** | 使用 §3.4 中 `SKIPPED` 分支继续（需要 `require-signature=false`，同样需要重启） | 否 | 证据等级降为 `SKIPPED`，**不得**记为"验签通过" |

> **本文的立场**：选择 **B**，除非服务所有者明确给出 A 的授权。原因：把"未验证"写成"已验证"是本工程明令禁止的行为（`AGENTS.md` 第 7 条）。

### 3.6 另外两个必须核验的运行时开关

这两个开关直接决定链路能否走完，且都**不是**"配置文件里有就生效"。

#### 3.6.1 Worker Runner 是否开启

```bash
WR_PID="$(pgrep -f 'com\.mtx\.dataplatform\.workerruntime\.Application' | head -1)"
for k in WORKER_RUNTIME_RUNNER_ENABLED WORKER_RUNTIME_RUNNER_LEASE_DURATION WORKER_RUNTIME_RUNNER_HEARTBEAT_INTERVAL; do
  printf '%-42s %s\n' "$k" "$(ps -Eww -p "$WR_PID" | tr ' ' '\n' | grep -cE "^${k}=")"
done
```

**逻辑判定（比看环境变量更可靠）**：

- `worker-runtime.runner.enabled` 默认 `false`；
- 一旦为 `true`，`WorkerExecutionPollingLoop` 构造器**强制要求** `lease-duration` 与 `heartbeat-interval` 非空，缺失会在启动期抛 `RUNNER_LEASE_DURATION_INVALID`；
- 因此：**服务能正常启动 + 三个环境变量都不存在 ⇒ runner 必定为 `false`**。

**零写入的旁证**（观察是否有人在消费）：

```bash
q_wr "SELECT
        SUM(work_status='READY')   AS ready,
        SUM(work_status='RUNNING') AS running,
        MAX(claimed_at)            AS last_claimed_at,
        MAX(result_reported_at)    AS last_result_at
      FROM worker_execution_work_item"
```

**2026-12-24 实测**：`ready=0, running=1, last_claimed_at=2026-12-23 08:11:55, last_result_at=2026-12-23 08:09:19`。
当前进程于 2026-12-24 13:14:40 启动，此后**没有任何 claim 活动** → 与"runner 关闭"一致。

> **结论**：`runner=false` 时，回调能进 Kafka、Task Control 能建任务、Worker 能注册 Work Item（`READY`），但**永远没有人领取执行**，Doris 不会新增任何行。此时 §5 之后的步骤都会"卡在第 4 层"。

#### 3.6.2 Manifest 登记能力是否启用

`ManifestRegistrationController` 与 `ValidationRunExecutionController` 都带 `@ConditionalOnProperty(prefix="platform.publication.manifest-registration", name="enabled", havingValue="true")`，未启用时**路由根本不存在**。

**零副作用探测法**：对一个"只接受 POST"的路径发 **GET**。

- 路径已注册 → Spring 返回 **405 Method Not Allowed**；
- 路径未注册 → 返回 **404 Not Found**。

```bash
for u in \
  "/internal/write-intents" \
  "/internal/write-intents/x/manifest" \
  "/internal/write-intents/x/validation" \
  "/internal/write-intents/x/prepare-publication" \
  "/internal/publications/x/publish"
do
  printf '%-48s %s\n' "$u" "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' "http://127.0.0.1:8083$u")"
done
```

**2026-12-24 实测结果**：

| 路径 | 状态码 | 解读 |
|---|---|---|
| `/internal/write-intents` | **405** | 已注册（Write Intent 创建始终可用） |
| `/internal/write-intents/x/manifest` | **404** | **未注册** ⇒ Manifest 登记**未启用** |
| `/internal/write-intents/x/validation` | **404** | **未注册** ⇒ Validation 执行**未启用** |
| `/internal/write-intents/x/prepare-publication` | **405** | 已注册（准备发布始终可用，但前置状态无法达到） |
| `/internal/publications/x/publish` | **405** | 已注册（最终提交始终可用） |

> **结论**：当前进程 `platform.publication.manifest-registration.enabled=false`。
> **影响**：`OUTPUT_REGISTERED` 状态无法达到，因此 Validation 无法执行、`READY_TO_PUBLISH` 无法达到、Publication 无法创建。**§11 的发布链路在当前进程上不可能走通。**
> 该开关同样需要重启才能改变（属于 §3.5 选项 A 的同一类操作）。

#### 3.6.3 其余开关的判定

| 开关 | 默认 | 是否影响本次链路 | 判定方法 |
|---|---|---|---|
| `platform.poc.bootstrap.enabled` | `false` | 不影响 | 契约与查询定义**已**在库中为 `PUBLISHED`（见 §11.1 自检），无需 bootstrap |
| `worker-runtime.executor.mock.enabled` | `false` | 不影响 | mock 与 `OrderWorkerExecutor` 争用 `PIPELINE_EXECUTION`，美团用独立 taskType，不受影响 |
| `ingestion.outbox.publisher.enabled` | `true` | 影响（必须为 true） | 用 §7 的 outbox 状态观察 |
| `task-control.outbox.publisher.enabled` | `true` | 影响 | 同上 |
| `worker.outbox.publisher.enabled` | `true` | 影响 | 同上 |

### 3.7 §3 的放行结论（请逐项打勾后继续）

| 前置条件 | 要求 | 实测（2026-12-24） | 是否放行 |
|---|---|---|---|
| 九服务 health | 全部 200 | 全部 200 | ✅ |
| dev 中间件 | 全部 OPEN | 全部 OPEN | ✅ |
| Ingestion `consumer-secret` | 已配置 | **未配置**（§3.2 + §3.3 探针） | ❌ |
| Ingestion `request-url` | 与回调 URL 一致 | 历史证据为 `http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status`；**本次进程需用 §3.3.3 重新确认** | ⚠️ |
| `require-signature` | `true` | `true`（默认，未被覆盖） | ✅ |
| `WORKER_INGESTION_TOKEN` | 已配置 | **未配置**（§8.4 探测返回 503） | ❌ |
| Worker Runner | `enabled=true` + lease/heartbeat | **false** | ❌ |
| Manifest 登记 | `enabled=true` | **false**（§3.6.2 探测返回 404） | ❌ |
| Gateway API Key 明文 | 可用 | **仓库中不存在** | ❌ |

> **当前真实结论**：在 2026-12-24 13:14 启动的这批进程上，**正向端到端链路无法完成**。五个 ❌ 全部需要"注入配置 + 重启服务"，属于本文明确排除的操作。
>
> 本文因此提供两条路径：
> - **路径 1（推荐）**：先由服务所有者完成 §3.5 选项 A 的授权重启（需一次性注入 `INGESTION_MEITUAN_CONSUMER_SECRET`、`INGESTION_MEITUAN_REQUEST_URL`、`WORKER_INGESTION_TOKEN`、`WORKER_RUNTIME_RUNNER_ENABLED=true` + lease/heartbeat、`PLATFORM_MANIFEST_REGISTRATION_ENABLED=true`），再执行 §5 → §13。
> - **路径 2（当前可执行）**：执行 §5 至 §8 的**拒绝路径与接入层验证**，如实记录"链路在第 4 层（Worker）之前即因配置缺失而终止"，并保留 §3 的判定证据。
>
> **注意**：即使完成路径 1 的注入，`ingestion_source_raw_callback.request_uri` 仍必须与客户端签名使用的 `request-url` **逐字一致**，否则验签必然失败。请始终以 §3.3.3 的探针结果为准，而不是假设某个默认值。

---

## 4. 验收变量与公共约定

### 4.1 贯穿全链路的追踪键

| 键 | 产生位置 | 用途 |
|---|---|---|
| `order_id` | 由本手册生成，全程唯一 | 贯穿 MySQL / Doris / Manifest / 查询 |
| `sourceEventId` | `order_id + ":" + notify_type + ":" + timestamp` | Ingestion 幂等键的一部分 |
| `ingestion_id` | `ingestion_record.ingestion_id` | 关联原始报文与 Outbox |
| `task_id` / `attempt_id` | Task Control 生成 | 关联 Worker / Claim / Manifest |
| Claim 四元组 | `(task_id, attempt_id, fencing_token, claim_generation)` | Doris 物理定位与 Manifest 校验的唯一身份 |
| `manifest_id` / `validation_run_id` / `publication_id` / `dataset_version_id` | 发布控制面 | 关联发布证据链 |

### 4.2 本轮验收变量

```bash
# 一次性生成，写入当前 shell；后续所有命令复用
export E2E_ORDER_ID="E2E-$(date +%Y%m%d%H%M%S)-$RANDOM"
export E2E_APP_ID="10001"              # 合成 app_id（与历史验收一致）
export E2E_POI_CODE="2000001"          # 合成 app_poi_code
export E2E_POI_NAME="E2E合成门店"
export E2E_STATUS="4"                  # 4 → ACCEPTED / VERIFIED_OFFICIAL
export E2E_PAY_TYPE="2"
export E2E_TOTAL="123.45"
export E2E_ORIGINAL="150.00"
export E2E_SHIPPING="5.50"
export E2E_CTIME="$(date -u +%s)"
export E2E_TS="$((E2E_CTIME + 120))"

echo "E2E_ORDER_ID = $E2E_ORDER_ID"
echo "E2E_CTIME    = $E2E_CTIME"
echo "E2E_TS       = $E2E_TS"
```

> **为什么必须用新订单号**：Ingestion 幂等唯一键是 `(source_id, source_instance_id, business_event_type, source_event_id)`。若沿用历史订单号且 `timestamp` 相同，会被幂等吞掉（`duplicate=true`），不产生新 ODS 行——这不是失败，但会让"新增一行"的断言失效。

> **为什么 `status=4`**：`4` 在官方 441 文字中明确为"商家已接单"，映射 `ACCEPTED` / `VERIFIED_OFFICIAL`（`MeituanOrderStatusMapping`）。`status=2` 会映射为 `UNVERIFIED` / `CONFLICT`，那是**正确行为**但不利于观察"业务可用"分支。

---

## 5. S1：构造并发送合成美团 441 回调

### 5.1 必须先核验的实现细节（不得猜测）

本节的签名算法严格按下列实现编写，逐条对应代码：

| 规则 | 代码位置 | 具体行为 |
|---|---|---|
| 参数来源 | `MeituanSignatureVerifier.sign` | 只用 **form 参数**（`form.rawParams()`）；**不合并 query 参数** |
| 排除参数 | 同上 | 跳过 `sig` |
| 取值 | 同上 | 每个参数取 **原始未解码值**，再 `decodeTwiceForSignature`（两次解码） |
| 排序 | 同上 | 按**原始参数名**字母序（`Comparator.comparing(Map.Entry::getKey)`），不重命名 |
| 拼接 | 同上 | `k=v` 用 `&` 连接；**空值必须写成 `k=`**，不得跳过 |
| 最终明文 | 同上 | `requestUrl + "?" + joined + consumerSecret` |
| 摘要 | 同上 | UTF-8 MD5，**小写**十六进制；比较时对传入 `sig` 先 `trim().toLowerCase()` |
| 两次解码 | `MeituanFormDecoder.percentDecode` | 第一次 `plusAsSpace=true`（`+`→空格）；第二次 **`plusAsSpace=false`**（只解 `%`，不解 `+`） |
| URL 来源 | `MeituanCallbackService` 构造器 | 来自服务端配置 `ingestion.meituan.request-url`，**不信任客户端 Host 头** |

**三个已知不确定性（必须如实记录，不得当作已解决）**：

1. 当前实现**只对 form 参数签名**，官方条文提到 query 与 form 都参与。二者同时存在时行为**未验证**。
2. `consumer_secret` 是否需 URL 编码**未确定**；当前实现**按原文直接拼接，不编码**。
3. 合成密钥验签成功**不代表**真实美团生产验签成功。真实平台验签等级为 `UNVERIFIED`（仓库无真实密钥，样本 `sig` 均为 `REDACTED`）。

### 5.1.1 真实报文与合成报文的编码差异（实测发现，必须理解）

本手册编制时用仓库内 12 份真实脱敏样本（`docs/integration/samples/meituan/`）反推了美团的编码深度，结论如下：

| 字段类型 | 真实报文编码深度 | 举例（原始字节 → 两次解码后） |
|---|---|---|
| 标量字段（`order_id`、`wm_poi_name`、`total` 等） | **1 次** | `%E7%A4%BA...` → `示例门店` |
| 嵌套 JSON 字段（`poiReceiveDetail`、`wmAppOrderFoods`、`activity`） | **2 次**（`%25` 前缀） | `%255B%257B...` → `[{"...` |
| 字面量 `+` | **1 次** | `%2B` → `+` |

实测校验结果：对标量字段，"两次解码后再 `quote_plus` 一次" 与原始字节**逐字相同**；对 `poiReceiveDetail` / `activity`，需要"两次解码后再编码**两次**"才还原；而 `wmAppOrderFoods` 中的 `+` 只被编码一次（这正是 `MeituanFormDecoder` 第二次解码必须 `plusAsSpace=false` 的原因，否则 `🥇招牌+🥇破包` 会被静默改成 `🥇招牌 🥇破包`）。

**对本手册脚本的影响（重要）**：

§5.2 的脚本对**所有**字段只编码**一次**。这仍然是正确的，因为：

- 服务端会做**两次解码**，而对一个只编码一次的值，第二次解码是**幂等空操作**（解码后已无 `%XX` 序列）；
- 因此"编码一次 + 服务端解码两次"与"编码两次 + 解码两次"得到相同结果；
- 脚本内置的 `SELF-CHECK`（`decode_twice(encoded) == original`）会**逐字段验证**这一点，任何不满足的字段立即中止发送。

**唯一必须避免的情况**：合成值里出现**字面量 `%`**（如 `50%`）。此时单次编码为 `50%25`，两次解码会先得 `50%` 再触发 `MEITUAN_FORM_ESCAPE_INVALID`。本手册的默认合成值（订单号、门店名、金额、JSON）**均不含 `%`**；若你修改了这些值，请保留 `%` 之外的字符集。

> 这条差异也说明：**合成报文能通过验签，只证明"实现与条文自洽"**，不证明"与真实美团报文完全一致"。真实报文的编码细节仍属 `UNVERIFIED`。

### 5.2 生成签名并发送（脚本）

把下面内容保存为 `$ACCEPT_DIR/send-callback.py`（**不写入仓库**）：

```bash
cat > "$ACCEPT_DIR/send-callback.py" <<'PY'
#!/usr/bin/env python3
"""发送一条合成美团 441 订单状态回调。

严格复现 MeituanFormDecoder.percentDecode 与 MeituanSignatureVerifier.sign：
  - 第一次解码 + → 空格；第二次只解 %（不解 +）
  - 除 sig 外按原始参数名字母序 & 连接，空值写 k=
  - md5(requestUrl + "?" + joined + consumerSecret) 小写十六进制

密钥与 requestUrl 只从环境变量读取；不打印密钥，不打印完整签名。
"""
import hashlib
import json
import os
import sys
import urllib.parse
import urllib.request

SECRET = os.environ.get("INGESTION_MEITUAN_CONSUMER_SECRET", "")
REQUEST_URL = os.environ.get("INGESTION_MEITUAN_REQUEST_URL", "")
POST_URL = os.environ.get("E2E_POST_URL", "http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status")

if not SECRET:
    sys.exit("REFUSED: INGESTION_MEITUAN_CONSUMER_SECRET is empty in this shell "
             "(the client side needs the same secret the server uses)")
if not REQUEST_URL:
    sys.exit("REFUSED: INGESTION_MEITUAN_REQUEST_URL is empty. "
             "Set it to the value of ingestion_source_raw_callback.request_uri (see manual 3.3.3)")


def percent_decode(value, plus_as_space):
    """逐字符复现 Java 实现。"""
    out = bytearray()
    i = 0
    n = len(value)
    while i < n:
        ch = value[i]
        if ch == "%":
            if i + 2 >= n:
                raise ValueError("MEITUAN_FORM_ESCAPE_INVALID")
            out.append(int(value[i + 1:i + 3], 16))
            i += 3
            continue
        if ch == "+" and plus_as_space:
            out.append(0x20)
            i += 1
            continue
        out.extend(ch.encode("utf-8"))
        i += 1
    return out.decode("utf-8")


def decode_twice(raw):
    return percent_decode(percent_decode(raw, True), False)


def sign(raw_pairs):
    signed = [(k, decode_twice(v)) for k, v in raw_pairs if k != "sig"]
    signed.sort(key=lambda kv: kv[0])
    joined = "&".join(f"{k}={v}" for k, v in signed)
    plain = REQUEST_URL + "?" + joined + SECRET
    return hashlib.md5(plain.encode("utf-8")).hexdigest(), joined


def build_params():
    order_id = os.environ["E2E_ORDER_ID"]
    ts = os.environ["E2E_TS"]
    ctime = os.environ["E2E_CTIME"]
    foods = [{"app_food_code": f"F{i}", "quantity": 1} for i in range(3)]
    return [
        ("order_id", order_id),
        ("app_id", os.environ["E2E_APP_ID"]),
        ("app_poi_code", os.environ["E2E_POI_CODE"]),
        ("wm_poi_name", os.environ["E2E_POI_NAME"]),
        ("status", os.environ["E2E_STATUS"]),
        ("payType", os.environ["E2E_PAY_TYPE"]),
        ("total", os.environ["E2E_TOTAL"]),
        ("originalPrice", os.environ["E2E_ORIGINAL"]),
        ("shippingFee", os.environ["E2E_SHIPPING"]),
        ("ctime", ctime),
        ("utime", ts),
        ("timestamp", ts),
        ("notify_type", "441"),
        ("wmAppOrderFoods", json.dumps(foods, separators=(",", ":"), ensure_ascii=False)),
        ("poiReceiveDetail", json.dumps(
            {"onlinePayment": "12345", "wmPoiReceiveCent": "9000",
             "logisticsFee": "550", "foodShareFeeChargeByPoi": "456"},
            separators=(",", ":"), ensure_ascii=False)),
    ]


def main():
    params = build_params()
    # 编码一次（与真实美团 form 提交一致）。
    # 注意：不能用 urllib.parse.urlencode(dict(raw_pairs)) —— 那会把已编码的值再编码一次
    # （%E5 → %25E5），导致服务端两次解码后得到 %E5... 而不是原值，签名必然失败。
    raw_pairs = [(k, urllib.parse.quote_plus(v, safe="")) for k, v in params]

    # 自检：两次解码必须回到原值，否则签名口径与实现不一致
    for (k, v), (rk, rv) in zip(params, raw_pairs):
        back = decode_twice(rv)
        if back != v:
            sys.exit(f"SELF-CHECK FAILED for field {k}: decoded={back!r} expected={v!r}")

    sig, joined = sign(raw_pairs)
    # 手工拼接：已编码值原样进入 body，不再二次编码
    body = ("&".join(f"{k}={v}" for k, v in raw_pairs) + f"&sig={sig}").encode("utf-8")

    print(f"order_id     = {os.environ['E2E_ORDER_ID']}")
    print(f"requestUrl   = {REQUEST_URL}")
    print(f"signedFields = {len(params)}  (sig excluded from signing)")
    print(f"sig          = <redacted, {len(sig)} hex chars>")
    print(f"POST {POST_URL}  body={len(body)} bytes")

    req = urllib.request.Request(
        POST_URL, data=body,
        headers={"Content-Type": "application/x-www-form-urlencoded"},
        method="POST")
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            text = resp.read().decode("utf-8")
            print(f"HTTP {resp.status}  body={text}")
            with open(os.path.join(os.environ["ACCEPT_DIR"], "s1-response.json"), "w") as f:
                f.write(text)
            if '"ok"' not in text:
                print("RESULT: NOT ACKNOWLEDGED (see ingestion_source_raw_callback.failure_code)")
                sys.exit(3)
            print('RESULT: ACKNOWLEDGED {"data":"ok"}')
    except urllib.error.HTTPError as e:
        print(f"HTTP {e.code}  body={e.read().decode('utf-8', 'replace')}")
        sys.exit(4)


if __name__ == "__main__":
    main()
PY
echo "script written to $ACCEPT_DIR/send-callback.py"
```

### 5.3 执行 S1

```bash
# 客户端需要与服务端相同的密钥与 requestUrl。
# 若服务端未配置（§3.4 判定为 NOT_CONFIGURED），此处无法继续 —— 这正是 §3.5 选项 B 的分支。
export INGESTION_MEITUAN_CONSUMER_SECRET="$(read -rs -p 'consumer-secret (输入不回显): ' v && printf '%s' "$v"; echo >&2)"
export INGESTION_MEITUAN_REQUEST_URL="$(s_ing "SELECT request_uri FROM ingestion_source_raw_callback WHERE business_key='$PROBE_ORDER' ORDER BY received_at DESC LIMIT 1")"
echo "requestUrl 取自探针证据: $INGESTION_MEITUAN_REQUEST_URL"

python3 "$ACCEPT_DIR/send-callback.py"
```

**说明**：

- 用 `read -rs` 输入密钥，**不回显、不进 shell 历史、不出现在命令行参数**；
- `request-url` 直接取 §3.3.3 探针写入的 `request_uri`，保证与服务端配置逐字一致（这是签名能通过的前提）；
- 脚本不打印密钥与完整签名，只打印长度。

**预期结果**：

```
order_id   = E2E-20261224153012-12345
requestUrl = http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status
signedFields = 15  (sig excluded from signing)
sig        = <redacted, 32 hex chars>
POST http://127.0.0.1:8084/internal/ingestion/meituan/callbacks/order-status  body=NNN bytes
HTTP 200  body={"data":"ok"}
RESULT: ACKNOWLEDGED {"data":"ok"}
```

**失败处理**：

| 现象 | 含义 | 检查方向 |
|---|---|---|
| 脚本 `REFUSED` | 客户端未拿到密钥/URL | 回到 §3.4；不要在密钥未知时硬编码猜测 |
| `SELF-CHECK FAILED` | 参数值含 `%` 或跨两次解码不稳定 | 改用不含 `%` 的合成值（本文默认值已避开） |
| HTTP 200 + `{"data":"fail"}` | 服务端拒绝 | 查 `failure_code`（§6.1） |
| HTTP 415 | Content-Type 不被接受 | 必须 `application/x-www-form-urlencoded` |
| HTTP 405 | 方法错误 | 必须 `POST` |
| 连接失败 | 服务未监听 | 回 §1.2 |

**安全停止条件**：

- 连续 3 次 `{"data":"fail"}` 且 `failure_code` 相同 → 停止重试，按 §6.1 定位，**不要**通过关闭验签来"解决"。
- 出现 `duplicate=true`（§6.2）→ 说明该 `sourceEventId` 已存在，换新 `E2E_ORDER_ID` 重来。

---

## 6. S2：Ingestion 层核对（原始证据 + 业务记录 + Outbox）

### 6.1 原始回调证据

```bash
q_ing "SELECT
         raw_callback_id,
         source_id,
         source_instance_id,
         notify_type,
         business_key,
         request_uri,
         signature_status,
         parse_status,
         ingestion_id,
         failure_code,
         received_at
       FROM ingestion_source_raw_callback
       WHERE business_key = '$E2E_ORDER_ID'
       ORDER BY received_at DESC LIMIT 3"
```

**正常结果**（成功路径）：

| 列 | 期望值 |
|---|---|
| `source_id` | `meituan-waimai-order` |
| `source_instance_id` | `10001-2000001`（`app_id-app_poi_code`） |
| `notify_type` | `441` |
| `request_uri` | 与服务端 `request-url` 一致 |
| `signature_status` | `VERIFIED`（合成密钥）/ `SKIPPED`（未验签，证据等级低） |
| `parse_status` | `INGESTED` |
| `ingestion_id` | 非空 UUID |
| `failure_code` | `NULL` |

```bash
# 原始字节完整性自检：body_sha256 必须等于 raw_body 的 SHA-256
q_ing "SELECT raw_callback_id,
              body_sha256,
              SHA2(raw_body, 256) AS recomputed,
              (body_sha256 = SHA2(raw_body, 256)) AS ok,
              LENGTH(raw_body) AS bytes,
              (JSON_EXTRACT(form_params_json, '$.sig') = '') AS sig_blanked
       FROM ingestion_source_raw_callback
       WHERE business_key = '$E2E_ORDER_ID'
       ORDER BY received_at DESC LIMIT 1"
```

**预期**：`ok=1`、`sig_blanked=1`（`form_params_json.sig` 被置空，符合"签名值不入库"的设计）。

**失败处理**：

| `signature_status` | `failure_code` | 含义 | 处理 |
|---|---|---|---|
| `REJECTED` | `MEITUAN_SIGNATURE_NOT_CONFIGURED` | 服务端无密钥 | 回 §3.5 |
| `REJECTED` | `MEITUAN_SIGNATURE_MISSING` | 请求缺 `sig` | 检查脚本是否把 `sig` 放进 body |
| `REJECTED` | `MEITUAN_SIGNATURE_INVALID` | 签名不符 | **最常见原因是 `request-url` 不一致**：用 §6.1 的 `request_uri` 覆盖客户端的 `INGESTION_MEITUAN_REQUEST_URL` 重发；其次检查参数排序/空值/两次解码 |
| `REJECTED` | `MEITUAN_CONTENT_TYPE_UNSUPPORTED` | Content-Type 错 | 必须 form |
| `PARSE_FAILED` | `MEITUAN_FIELD_MISSING:*` | 缺必填字段 | 对照 §5.1 字段清单 |
| `PARSE_FAILED` | `MEITUAN_FIELD_TYPE_MISMATCH:*` | 类型不符 | `status/payType` 整数；`total/originalPrice/shippingFee` 小数；`ctime/timestamp` 秒级 epoch |
| `PARSE_FAILED` | `MEITUAN_CALLBACK_VARIANT_UNSUPPORTED` | 报文混入 172 字段（`pay_type`/`original_price`/`poi_receive_detail`） | 删除这些字段 |
| `PARSE_FAILED` | `MEITUAN_FORM_DUPLICATE_PARAMETER` | 重复参数名 | 去重 |
| `PARSE_FAILED` | `MEITUAN_MAPPING_FAILED` | JSON 映射失败 | 检查 `wmAppOrderFoods` 是否为合法 JSON 数组 |

### 6.2 业务记录（`ingestion_record`）

```bash
q_ing "SELECT
         ingestion_id, event_id, source_id, source_instance_id,
         business_event_type, source_event_id,
         occurred_at, received_at,
         payload_sha256,
         CHAR_LENGTH(raw_payload) AS payload_bytes,
         record_status
       FROM ingestion_record
       WHERE source_instance_id = '$E2E_APP_ID-$E2E_POI_CODE'
         AND source_event_id LIKE '$E2E_ORDER_ID:%'
       ORDER BY received_at DESC LIMIT 3"
```

**预期**：

- `business_event_type = ORDER`
- `source_event_id = <order_id>:441:<timestamp>`（`notify_type` 存在时用其值，否则用官方编号 `441`）
- `payload_sha256` 为 64 位小写十六进制
- `record_status = ACCEPTED`

```bash
# 同一 sourceEventId 重复投递应被幂等吞掉：计数应为 1
q_ing "SELECT COUNT(*) AS same_event_rows
       FROM ingestion_record
       WHERE source_instance_id = '$E2E_APP_ID-$E2E_POI_CODE'
         AND source_event_id = '$E2E_ORDER_ID:441:$E2E_TS'"
```

**预期**：`1`。若为 `2`，说明幂等键未生效（**属缺陷，记录后停止**）。

> 注意：同一订单不同 `timestamp` 的回调会产生**不同** `source_event_id`，因此是多行——这是"多次观测"，不是重复。

### 6.3 Outbox 与 Kafka 投递

```bash
q_ing "SELECT
         o.outbox_id, o.event_id, o.topic, o.kafka_key,
         o.delivery_status, o.attempt_count,
         o.broker_partition, o.broker_offset,
         o.last_error_code, o.published_at
       FROM ingestion_event_outbox o
       JOIN ingestion_record r ON r.event_id = o.event_id
       WHERE r.source_event_id = '$E2E_ORDER_ID:441:$E2E_TS'"
```

**预期**：

- `topic = dp.ingestion.record-accepted.v1`
- `kafka_key = ingestion_id`
- `delivery_status = PUBLISHED`
- `broker_partition` / `broker_offset` 非空（**这是消息真的进了 Kafka 的唯一直接证据**）
- `last_error_code = NULL`

**失败处理**：

| 现象 | 含义 | 处理 |
|---|---|---|
| 查不到行 | Ingestion 事务未提交 | 回 §6.2；若 §6.2 有行而此处无，属事务缺陷，记录并停止 |
| `PENDING` 超过 30 秒 | 发布器未运行或 Kafka 不可达 | 查 §1.3 Kafka；确认 `ingestion.outbox.publisher.enabled` |
| `IN_FLIGHT` 长期不变 | 租约未过期或发布器卡住 | 等 `lease-duration`（默认 30s）后再看 |
| `QUARANTINED` | 契约校验失败（路由/身份不匹配） | 查 `last_error_code`，属平台缺陷，记录并停止 |
| `PUBLISHED` 但 `broker_offset` 为空 | 不可能（代码同时写入） | 视为异常，记录 |

---

## 7. S3：Kafka → Task Control

> **本节不需要 kafka 客户端工具**。本机未安装 `kcat` / `kafka-console-consumer`，因此改为读取两个服务各自的**入站记录**（它们都保存了 broker 的 topic/partition/offset，等价于"消费到了哪条消息"）。

### 7.1 Task Control 的入站事实

```bash
q_tc "SELECT
        i.event_id, i.ingestion_record_id, i.source_id, i.source_instance_id,
        i.source_event_id, i.disposition, i.task_id,
        i.received_at, i.processed_at
      FROM task_ingestion_event_inbox i
      WHERE i.source_event_id = '$E2E_ORDER_ID:441:$E2E_TS'"
```

**预期**：

- `disposition = TASK_CREATED`
- `task_id` 非空

**失败处理**：

| 现象 | 含义 | 检查方向 |
|---|---|---|
| 无行 | 消息未被消费 | 确认 Task Control 消费组 `task-control.ingestion-record-accepted` 在线；查 `task_execution_consumer_retry` |
| 无行且 retry 表有行 | 消费失败在重试 | 读 `last_error_code` |
| `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED` | 路由未配置 | 检查 `task-control` 是否以 `dev` profile 启动（路由在 `application-dev.yml`），见 §7.3 |
| `PIPELINE_VERSION_NOT_PUBLISHED` | Pipeline 版本非 PUBLISHED | 见 §7.3 |
| `PIPELINE_VERSION_NOT_FOUND` | 版本不存在 | 见 §7.3 |
| `EVENT_ID_PAYLOAD_CONFLICT` | 同 eventId 不同内容 | 属异常，记录并停止 |

```bash
# 失败重试与死信账本（只在失败时有行）
q_tc "SELECT consumer_group_id, source_topic, source_partition, source_offset,
              event_id, attempt_count, processing_status, last_error_code, first_failed_at
       FROM task_execution_consumer_retry
       ORDER BY updated_at DESC LIMIT 10"
```

### 7.2 任务与执行上下文

```bash
export E2E_TASK_ID="$(s_tc "SELECT task_id FROM task_ingestion_event_inbox WHERE source_event_id='$E2E_ORDER_ID:441:$E2E_TS'")"
echo "E2E_TASK_ID = $E2E_TASK_ID"
```

```bash
q_tc "SELECT t.task_id, t.task_type, t.status,
              t.current_attempt_id, t.current_fencing_token,
              t.created_at, t.updated_at,
              a.status AS attempt_status, a.completed_at
       FROM task_instance t
       LEFT JOIN task_attempt a ON a.task_id = t.task_id
       WHERE t.task_id = '$E2E_TASK_ID'"
```

```bash
q_tc "SELECT pipeline_id, pipeline_version, input_refs_json, resource_refs_json, correlation_id
       FROM task_execution_context_snapshot WHERE task_id = '$E2E_TASK_ID'"
```

**预期**：

- `task_type = MEITUAN_ORDER_OBSERVATION`
- `pipeline_id = 203cdb3f-0a84-430a-9973-c227736524e2`，`pipeline_version = v1`
- `input_refs_json` 形如 `[{"ref":"ingestion-record/<ingestion_id>/raw-payload","version":"<payload_sha256>"}]`
- 初始 `status = RUNNING`，执行完成后变为 `SUCCEEDED` / `FAILED`

### 7.3 路由与 Pipeline 前置自检（只读）

```bash
# 路由指向的 Pipeline 版本必须是 PUBLISHED
curl -sS --noproxy '*' -m 5 \
  "http://127.0.0.1:8085/internal/pipelines/203cdb3f-0a84-430a-9973-c227736524e2/versions/v1" | python3 -m json.tool
```

**预期**：`"status": "PUBLISHED"`。

```bash
# 确认当前进程以 dev profile 启动（路由定义在 application-dev.yml）
TC_PID="$(pgrep -f 'com\.mtx\.dataplatform\.taskcontrol\.Application' | head -1)"
ps -Eww -p "$TC_PID" | tr ' ' '\n' | grep '^SPRING_PROFILES_ACTIVE='
```

**预期**：`SPRING_PROFILES_ACTIVE=dev`。若为空或非 `dev`，路由为 `routes: {}`，回调必然以 `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED` 失败。

### 7.4 执行请求 Outbox → Worker

```bash
q_tc "SELECT event_id, event_type, topic, task_id, attempt_id, fencing_token,
              delivery_status, attempt_count, broker_partition, broker_offset,
              last_error_code, published_at
       FROM task_execution_request_outbox
       WHERE task_id = '$E2E_TASK_ID'"
```

**预期**：`topic = dp.task.execution-requested.v1`，`delivery_status = PUBLISHED`，`broker_offset` 非空。

```bash
# Worker 侧确认收到该执行请求（含 broker 位点，等价于"消费到了"）
q_wr "SELECT event_id, task_id, attempt_id, source_topic, source_partition, source_offset,
             processing_status, received_at
      FROM worker_execution_request_inbox
      WHERE task_id = '$E2E_TASK_ID'"
```

**预期**：`processing_status = REGISTERED`，`source_topic = dp.task.execution-requested.v1`。

> **本节即"Kafka 环节已通过"的证据链**：`ingestion_event_outbox.broker_offset`（生产）→ `task_ingestion_event_inbox`（消费）→ `task_execution_request_outbox.broker_offset`（再生产）→ `worker_execution_request_inbox.source_offset`（再消费）。

---

## 8. S4：Worker 领取与执行

### 8.1 前置：runner 必须开启

见 §3.6.1。若 `runner=false`，本节**必然停在"Work Item 一直 READY"**，这是配置缺失而非代码缺陷。

### 8.2 Work Item 与 Claim

```bash
q_wr "SELECT w.work_item_id, w.task_id, w.attempt_id, w.work_status,
             w.claim_generation, w.runner_id,
             w.claimed_at, w.lease_until, w.execution_started_at,
             w.result_event_id, w.result_reported_at,
             r.fencing_token, r.pipeline_id, r.pipeline_version
      FROM worker_execution_work_item w
      JOIN worker_execution_registration r ON r.registration_id = w.registration_id
      WHERE w.task_id = '$E2E_TASK_ID'"
```

**预期**（成功路径）：`work_status = RESULT_REPORTED`，`claim_generation >= 1`，`result_event_id` 非空，`result_reported_at` 非空。

**失败处理**：

| `work_status` | 含义 | 处理 |
|---|---|---|
| 无行 | 执行请求未注册 | 回 §7.4 |
| `READY` 超过 2 分钟 | **无人领取**：runner 关闭 | 回 §3.6.1；这是当前 dev 的实际情况 |
| `CLAIMED` 卡住 | 领取后未进入 RUNNING | 查 runner 日志；租约过期后应被接管 |
| `RUNNING` 且 `lease_until` 已过期 | 执行中断（进程被杀） | 等租约过期由 runner 接管；**不要**手工改库 |
| `RUNNING` 且 `claim_generation` 持续增长 | 反复失败重试 | 查 `worker_execution_result` 与 `safe_error_code` |

### 8.3 执行结果与失败原因

```bash
q_wr "SELECT execution_result_id, task_id, attempt_id, fencing_token,
             outcome, request_sha256, event_id, created_at
      FROM worker_execution_result
      WHERE task_id = '$E2E_TASK_ID'"
```

```bash
# Task Control 侧的权威裁决（Accepted Result）
q_tc "SELECT task_id, attempt_id, fencing_token, event_id, outcome,
              output_manifest_ref, result_digest,
              failure_category, safe_error_code, accepted_at
       FROM task_accepted_execution_result
       WHERE task_id = '$E2E_TASK_ID'"
```

**预期**：`outcome = SUCCEEDED`，`output_manifest_ref` 形如 `localmanifest://<taskId>/<attemptId>/<fencingToken>/<claimGeneration>/manifest.json`，`result_digest` 为 64 位十六进制。

**常见失败码**：

| `safe_error_code` | 含义 | 处理 |
|---|---|---|
| `MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED_440` / `_855` / `_969` | 非 441 报文进入订单 Executor | 只用 441 回调 |
| `MEITUAN_ORDER_ORDER_ID_INVALID` | 根层 `order_id` 缺失 | 检查 mapper 输出 |
| `MEITUAN_ORDER_AMOUNT_SCALE_EXCEEDED` / `_AMOUNT_NEGATIVE` | 金额精度/符号非法 | 金额最多 2 位小数且非负 |
| `INGESTION_INPUT_REFERENCE_UNSUPPORTED` | `inputRef` scheme 未知 | 检查 Task 的 `inputRefs` |
| `INGESTION_SERVICE_TOKEN_NOT_CONFIGURED` | Worker 读原始报文被拒（503） | `WORKER_INGESTION_TOKEN` 未配置（见 §8.4） |
| `UNAUTHORIZED` | 同上，令牌不匹配 | 两端令牌必须同值 |
| `WORKER_EXECUTOR_NOT_FOUND:*` | taskType 无对应 Executor | 检查 `worker-runtime.executor.*.enabled` |

### 8.4 Worker 读取原始报文的认证状态（只读探测）

Worker 通过 `GET /internal/ingestion/records/{id}/raw-payload` 取原始报文，该接口受服务令牌保护。

```bash
# 用一个不存在的 ingestionId 探测认证层（不会读到任何数据）
printf 'no-token         -> %s\n' "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' \
  'http://127.0.0.1:8084/internal/ingestion/records/00000000-0000-0000-0000-000000000000/raw-payload')"
printf 'with-bogus-token -> %s\n' "$(curl -s --noproxy '*' -m 5 -o /dev/null -w '%{http_code}' \
  -H 'X-Service-Id: worker-runtime' -H 'X-Service-Token: probe-not-a-real-token' \
  'http://127.0.0.1:8084/internal/ingestion/records/00000000-0000-0000-0000-000000000000/raw-payload')"
```

**结果解读**：

| 返回 | 含义 |
|---|---|
| `503 AUTHENTICATION_UNAVAILABLE` | 服务端**未配置** `WORKER_INGESTION_TOKEN` → Worker 必然读不到原始报文 |
| `401 UNAUTHORIZED` | 服务端已配置令牌，本次请求令牌错误（预期） |
| `200` | **异常**：认证被绕过，立即停止并上报 |

**2026-12-24 实测**：两种请求均返回 `503` → 当前 Ingestion **未配置** `WORKER_INGESTION_TOKEN`。
**影响**：即使 runner 开启，`MEITUAN_ORDER_OBSERVATION` 任务也会因无法读取原始报文而失败（`INGESTION_SERVICE_TOKEN_NOT_CONFIGURED`）。这是 §3 之外的**第四个**缺失配置。

---

## 9. S5：Doris ODS 层验收

### 9.1 物理行是否存在

```bash
qd "SELECT task_id, attempt_id, fencing_token, claim_generation,
           callback_type, order_id, source_app_id, poi_code, poi_name,
           raw_status, raw_pay_type,
           total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
           online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
           item_count, order_created_at, source_event_at, source_updated_at,
           input_ref, input_version, input_content_type, raw_payload_sha256
    FROM data_platform_poc.ods_meituan_order
    WHERE order_id = '$E2E_ORDER_ID'"
```

**正常结果示例**（字段语义以 DDL COMMENT 为准）：

| 列 | 期望 |
|---|---|
| `callback_type` | `441` |
| `order_id` | `$E2E_ORDER_ID` |
| `source_app_id` / `poi_code` | `10001` / `2000001` |
| `poi_name` | `E2E合成门店` |
| `raw_status` / `raw_pay_type` | `4` / `2`（来源原文，未标准化） |
| `total_amount_yuan` / `original_amount_yuan` / `shipping_fee_yuan` | `123.45` / `150.00` / `5.50`（固定 2 位小数） |
| `online_payment_cent` / `poi_receive_cent` / `logistics_fee_cent` / `platform_service_fee_cent` | `12345` / `9000` / `550` / `456`（本次探针报文提供了这些字段） |
| `item_count` | `3`（`wmAppOrderFoods` 数组长度） |
| `order_created_at` / `source_event_at` | ISO-8601 UTC 文本，如 `2026-12-24T07:30:00Z` |
| `input_ref` | `ingestion-record/<ingestion_id>/raw-payload` |
| `input_version` | 等于 `ingestion_record.payload_sha256` |
| `raw_payload_sha256` | 64 位小写十六进制 |

**关键判据（不得混淆）**：

- `*_yuan` 是元（`DECIMAL(18,2)`），`*_cent` 是分（`BIGINT`），**两者不得相加**；
- 若来源未提供某金额，该列必须是 `NULL`，**不能是 0**。

```bash
# NULL 与 0 必须可区分：对本次报文，四个 cent 列应为非 NULL
qd "SELECT order_id,
           online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
           (online_payment_cent IS NULL) AS op_is_null
    FROM data_platform_poc.ods_meituan_order
    WHERE order_id = '$E2E_ORDER_ID'"
```

### 9.2 行数变化（写入前/后对比）

```bash
# 建议在 S1 之前先记录一次基线
qd "SELECT COUNT(*) AS ods_rows FROM data_platform_poc.ods_meituan_order"
```

**预期**：S1 成功且 Worker 执行成功后，行数 **+1**。

> **2026-12-24 基线实测（`COUNT(*)` 精确值，非 `information_schema` 估算）**：
>
> | Doris 表 | 行数 |
> |---|---|
> | `poc_events` | 1 |
> | `ods_order_poc` | 1 |
> | `ods_payment_poc` | 0 |
> | `ods_meituan_order` | **9** |
> | `dwd_meituan_order` | **8** |
> | `dim_meituan_order_status` | **2** |
> | `dws_meituan_order_status_daily` | **3** |
>
> 采集命令（供复核）：
>
> ```bash
> qd "SELECT 'poc_events' t, COUNT(*) c FROM poc_events
>     UNION ALL SELECT 'ods_order_poc', COUNT(*) FROM ods_order_poc
>     UNION ALL SELECT 'ods_payment_poc', COUNT(*) FROM ods_payment_poc
>     UNION ALL SELECT 'ods_meituan_order', COUNT(*) FROM ods_meituan_order
>     UNION ALL SELECT 'dwd_meituan_order', COUNT(*) FROM dwd_meituan_order
>     UNION ALL SELECT 'dim_meituan_order_status', COUNT(*) FROM dim_meituan_order_status
>     UNION ALL SELECT 'dws_meituan_order_status_daily', COUNT(*) FROM dws_meituan_order_status_daily"
> ```
>
> **注意**：`information_schema.tables.table_rows` 对 Doris 是估算值（编制本手册时曾读到 `ods_meituan_order=42`，实际 `COUNT(*)` 为 9）。**行数断言必须用 `COUNT(*)`**。

### 9.3 失败处理

| 现象 | 含义 | 检查方向 |
|---|---|---|
| 无行，但 `worker_execution_result.outcome=SUCCEEDED` | 写入路径异常 | 查 `DorisWorkerOutputWriterAdapter` 日志、`worker_output_registration` |
| 无行，且 `outcome=FAILED` | Executor 校验失败 | 看 `safe_error_code`（§8.3） |
| 无行，`work_status=READY` | runner 关闭 | §3.6.1 |
| 有行但 `*_cent` 为 0 | **缺陷**：NULL 被写成 0 | 记录并停止；对照 `MeituanOrderExecutor.centOrNull` |
| 有行但金额为 `123.450000` 之类 | 精度异常 | 对照 `OdsMeituanOrderRow.normalizeAmount`（scale 固定 2） |

---

## 10. S6：DWD / DIM / DWS 分层验收

### 10.1 重要前提：这三层不会自动触发

平台硬约束：**Task Control 只按 `sourceId` 精确路由到一个 `taskType`**。`meituan-waimai-order` 只路由到 `MEITUAN_ORDER_OBSERVATION`（写 ODS）。因此：

- DWD / DIM / DWS 必须**手工创建任务**（调用 Task Control 内部 API）；
- 这不是"伪造消息"，而是平台既有的任务创建入口（E3/E4/E5 验收记录即用此路径）；
- 这些操作**会写入业务数据**（Doris 新行 + MySQL 任务记录），每步都标注副作用。

### 10.2 生成 `inputRefs` 的摘要（必须精确，不能猜）

| 层 | `inputRefs[0].ref` | `inputRefs[0].version` |
|---|---|---|
| DWD / DIM | `ods-row://ods_meituan_order/<taskId>/<attemptId>/<fencingToken>/<claimGeneration>` | 该 ODS 行内容 JSON 的 SHA-256 |
| DWS | `dws-window://<statDate>` | 规范化窗口 JSON 的 SHA-256 |

**DWS 的 `version` 可离线精确计算**（本文已实测复现，与库中记录一致）：

```bash
# 规范化窗口 JSON：字段顺序固定，恰好 2 个字段，无换行
stat_date="2026-12-24"
printf '%s' "{\"windowType\":\"STAT_DATE\",\"statDate\":\"$stat_date\"}" | shasum -a 256 | cut -d' ' -f1
```

**预期**（`2026-12-23` 的实测值，用于自检算法）：`07c5bd33f78b25d7a5ddab3c23e7df52155eaff5f0046870522f0794e1136475`。
该值与库中 `task_execution_context_snapshot.input_refs_json` 记录的 `version` **逐字相同**，证明算法复现正确。

> **注意**：`printf '%s'`（无换行）。若误用 `echo` 会多一个 `\n`，摘要完全不同。

**ODS 行摘要**必须逐字节复现 `OdsRowReader.toJson` 的手写序列化（字段顺序固定、NULL 写成 `null`、数字列不加引号）。用下面的脚本生成（**只读**）：

```bash
cat > "$ACCEPT_DIR/ods-row-digest.py" <<'PY'
#!/usr/bin/env python3
"""复现 OdsRowReader.toJson 的字节序列并计算 SHA-256。

用法：ods-row-digest.py <order_id> [task_id]
  - 省略 task_id 时取该 order_id 下 task_id 最大的那一行（仅用于人工挑选）
  - 作为 DWD/DIM 任务输入时，必须传入目标 ODS 行的 task_id

字段顺序、NULL 表示、数字/字符串区分必须与 Java 完全一致。
stdout 输出规范化 JSON；stderr 输出 DIGEST=<sha256>。
"""
import hashlib, json, os, subprocess, sys

if len(sys.argv) < 2:
    sys.exit("usage: ods-row-digest.py <order_id> [task_id]")
ORDER_ID = sys.argv[1]
TASK_ID = sys.argv[2] if len(sys.argv) > 2 else None

COLS = [
    ("task_id", "str"), ("attempt_id", "str"), ("fencing_token", "num"),
    ("claim_generation", "num"), ("callback_type", "str"), ("order_id", "str"),
    ("source_app_id", "str"), ("poi_code", "str"), ("poi_name", "str"),
    ("raw_status", "str"), ("raw_pay_type", "str"),
    ("total_amount_yuan", "str"), ("original_amount_yuan", "str"),
    ("shipping_fee_yuan", "str"),
    ("online_payment_cent", "num"), ("poi_receive_cent", "num"),
    ("logistics_fee_cent", "num"), ("platform_service_fee_cent", "num"),
    ("item_count", "num"),
    ("order_created_at", "str"), ("source_event_at", "str"), ("source_updated_at", "str"),
    ("input_ref", "str"), ("input_version", "str"), ("input_content_type", "str"),
    ("raw_payload_sha256", "str"),
]

select = ", ".join(
    f"IFNULL({c}, '@@NULL@@')" if t == "str" else f"IFNULL(CAST({c} AS CHAR), '@@NULL@@')"
    for c, t in COLS)

where = f"order_id='{ORDER_ID}'"
if TASK_ID:
    where += f" AND task_id='{TASK_ID}'"
sql = f"SELECT {select} FROM data_platform_poc.ods_meituan_order WHERE {where} ORDER BY task_id DESC LIMIT 1"

out = subprocess.run(
    ["mysql", "--protocol=TCP",
     "-h", os.environ["DORIS_HOST"], "-P", os.environ["DORIS_PORT"],
     "-u", os.environ.get("DORIS_USERNAME", "root"), "-N", "-B", "-e", sql],
    capture_output=True, text=True,
    env={**os.environ, "MYSQL_PWD": os.environ.get("DORIS_PASSWORD", "")})
if out.returncode != 0:
    sys.exit("doris query failed: " + out.stderr[:400])

row = out.stdout.rstrip("\n").split("\t")
if len(row) != len(COLS):
    sys.exit(f"no row or column count mismatch: got {len(row)} expected {len(COLS)}")

parts = []
for (name, kind), val in zip(COLS, row):
    if val == "@@NULL@@":
        parts.append(json.dumps(name) + ":null")
    elif kind == "num":
        parts.append(json.dumps(name) + ":" + val)
    else:
        parts.append(json.dumps(name) + ":" + json.dumps(val, ensure_ascii=False))
payload = "{" + ",".join(parts) + "}"
print(payload)
print("DIGEST=" + hashlib.sha256(payload.encode("utf-8")).hexdigest(), file=sys.stderr)
PY

export DORIS_HOST="$(db_host "$DORIS_JDBC_URL")"
export DORIS_PORT="$(db_port "$DORIS_JDBC_URL")"
python3 "$ACCEPT_DIR/ods-row-digest.py" "$E2E_ORDER_ID"
```

**算法自检（用一条已知 ODS 行验证脚本，只读）**：

```bash
python3 "$ACCEPT_DIR/ods-row-digest.py" "E3C-3D8B3C6852ED" 2>&1 >/dev/null
```

**预期**：输出的 `DIGEST=` 应等于该 ODS 行被 DWD 任务引用时记录的 `version`。可用下面命令对照：

```bash
q_tc "SELECT t.task_type, c.input_refs_json
      FROM task_instance t JOIN task_execution_context_snapshot c ON c.task_id = t.task_id
      WHERE t.task_type = 'MEITUAN_ORDER_DWD_TRANSFORM'
      ORDER BY t.created_at DESC LIMIT 3"
```

**本手册编制时已实测**：对 `task_id=d9779417172f40a1a95ddb2d051b8b2d` 的 ODS 行，脚本算出
`3141e619162f94fa82236f4d2915e43a5e7ea013ba89f28ee13b7ebd5c7bec92`，与该任务
`task_execution_context_snapshot.input_refs_json` 中记录的 `version` **逐字相同**，证明算法复现正确。

> **注意**：`input_version` 列是**原始报文**的 SHA-256，与"ODS 行内容摘要"是**两个不同的值**，不要混用。

### 10.3 创建 DWD 任务（会产生业务数据）

**副作用**：Task Control 新增 1 条 `task_instance` + `task_attempt` + `context_snapshot` + `execution_request_outbox`；Worker 领取后新增 1 行 `dwd_meituan_order`；`worker_execution_result` + `worker_event_outbox` 各 1 行。

```bash
# 1) 取该 ODS 行的 Claim 四元组（DWD 只读一条 ODS 行）
qd "SELECT task_id, attempt_id, fencing_token, claim_generation
    FROM data_platform_poc.ods_meituan_order
    WHERE order_id = '$E2E_ORDER_ID' ORDER BY task_id DESC LIMIT 1"
```

把上一步的四个值手工填入下面变量（**不要**用 SQL 拼接字符串，避免注入面）：

```bash
export ODS_TASK_ID='<上一步 task_id>'
export ODS_ATTEMPT_ID='<上一步 attempt_id>'
export ODS_FENCING='<上一步 fencing_token>'
export ODS_GEN='<上一步 claim_generation>'

export ODS_ROW_REF="ods-row://ods_meituan_order/$ODS_TASK_ID/$ODS_ATTEMPT_ID/$ODS_FENCING/$ODS_GEN"
export ODS_ROW_VERSION="$(python3 "$ACCEPT_DIR/ods-row-digest.py" "$E2E_ORDER_ID" 2>&1 >/dev/null | sed 's/^DIGEST=//')"

echo "ref     = $ODS_ROW_REF"
echo "version = $ODS_ROW_VERSION"
```

```bash
# 2) 创建任务（taskType 必须与 Worker 已注册的 Executor 逐字相等）
curl -sS --noproxy '*' -m 10 -X POST "http://127.0.0.1:8087/internal/tasks" \
  -H 'Content-Type: application/json' \
  -d "{
    \"taskType\": \"MEITUAN_ORDER_DWD_TRANSFORM\",
    \"pipelineId\": \"203cdb3f-0a84-430a-9973-c227736524e2\",
    \"pipelineVersion\": \"v1\",
    \"inputRefs\": [{\"ref\": \"$ODS_ROW_REF\", \"version\": \"$ODS_ROW_VERSION\"}],
    \"resourceRefs\": [],
    \"correlationId\": \"e2e-dwd-$E2E_ORDER_ID\"
  }" | tee "$ACCEPT_DIR/s6-dwd-task.json" | python3 -m json.tool
```

**预期响应**：

```json
{
  "taskId": "<64 位十六进制>",
  "attemptId": "<64 位十六进制>",
  "fencingToken": 1,
  "status": "RUNNING",
  "eventId": "<uuid>"
}
```

```bash
export DWD_TASK_ID="$(python3 -c "import json;print(json.load(open('$ACCEPT_DIR/s6-dwd-task.json'))['taskId'])")"
echo "DWD_TASK_ID = $DWD_TASK_ID"
```

**失败处理**：

| 响应 | 含义 | 处理 |
|---|---|---|
| `400 inputRefs...` | 引用为空或版本为 `latest` | 版本必须是内容摘要，不能写 `latest` |
| `400 pipelineVersion must be immutable` | 传了 `latest` | 用 `v1` |
| `400` 且提到 `fencingToken` | 非正整数 | 从 Doris 取原值 |
| 任务创建成功但 `FAILED` | Executor 拒绝输入 | 看 `safe_error_code`；`ODS_ROW_CONTENT_DIGEST_MISMATCH` 说明 version 算错 |

**`ODS_ROW_CONTENT_DIGEST_MISMATCH` 的排查顺序**：

1. 确认 ODS 行未被再次写入（同一 Claim 四元组只有一行）；
2. 确认脚本字段顺序与 `OdsRowReader.SELECT_SQL` 完全一致（26 列）；
3. 确认数字列未加引号、`NULL` 写成 `null`、中文未转义为 `\uXXXX`；
4. 用 §10.2 的自检行验证脚本本身没坏。

### 10.4 创建 DIM 任务（会产生业务数据）

同 §10.3，仅改 `taskType`：

```bash
curl -sS --noproxy '*' -m 10 -X POST "http://127.0.0.1:8087/internal/tasks" \
  -H 'Content-Type: application/json' \
  -d "{
    \"taskType\": \"MEITUAN_ORDER_STATUS_DIM_TRANSFORM\",
    \"pipelineId\": \"203cdb3f-0a84-430a-9973-c227736524e2\",
    \"pipelineVersion\": \"v1\",
    \"inputRefs\": [{\"ref\": \"$ODS_ROW_REF\", \"version\": \"$ODS_ROW_VERSION\"}],
    \"resourceRefs\": [],
    \"correlationId\": \"e2e-dim-$E2E_ORDER_ID\"
  }" | tee "$ACCEPT_DIR/s6-dim-task.json" | python3 -m json.tool
```

### 10.5 创建 DWS 任务（会产生业务数据）

**副作用**：新增 1 行 `dws_meituan_order_status_daily`（`stat_date` 为汇总日）。该 Executor **只读已发布的 DWD**（`PublishedDwdOrderDailySource`：只按 DWD 已发布 Manifest 成员精确读取，并核验 schema/content 摘要），因此必须先有**已发布**的 DWD 行，否则会以 `MEITUAN_DWS_NO_PUBLISHED_DWD_ROWS_FOR_DATE` 失败（失败关闭，不产出 0 行事实）。未发布的 DWD 物理行不参与汇总。

**任务成功后会自动发布**：`MeituanDwsPublicationTrigger` 扫描到 SUCCEEDED 且结果已被接受的 DWS 任务后，会请求 `POST /internal/meituan-dws-publications`，走既有 WriteIntent → Manifest → Validation → Prepare → Publish 链路，进度记录在 `task_dws_publication_progress`。**注意：DWD Publication COMMITTED 目前不会自动创建 DWS 任务**，本任务仍需手工创建。

```bash
# 统计日 = 订单创建时间（ISO-8601 UTC）换算到 Asia/Shanghai 的自然日
export ODS_CREATED_AT="$(s_d "SELECT order_created_at FROM data_platform_poc.ods_meituan_order WHERE order_id='$E2E_ORDER_ID' ORDER BY task_id DESC LIMIT 1")"
echo "order_created_at = $ODS_CREATED_AT"

export STAT_DATE="$(printf '%s' "$ODS_CREATED_AT" | python3 -c "
import sys, datetime
raw = sys.stdin.read().strip()
dt = datetime.datetime.fromisoformat(raw.replace('Z', '+00:00'))
print(dt.astimezone(datetime.timezone(datetime.timedelta(hours=8))).strftime('%Y-%m-%d'))
")"
export WINDOW_VERSION="$(printf '%s' "{\"windowType\":\"STAT_DATE\",\"statDate\":\"$STAT_DATE\"}" | shasum -a 256 | cut -d' ' -f1)"
echo "STAT_DATE      = $STAT_DATE"
echo "WINDOW_VERSION = $WINDOW_VERSION"
```

**自检**：`WINDOW_VERSION` 必须是 64 位小写十六进制；对 `2026-12-23` 应得到
`07c5bd33f78b25d7a5ddab3c23e7df52155eaff5f0046870522f0794e1136475`（本手册已用库中真实记录核对过）。

```bash
curl -sS --noproxy '*' -m 10 -X POST "http://127.0.0.1:8087/internal/tasks" \
  -H 'Content-Type: application/json' \
  -d "{
    \"taskType\": \"MEITUAN_ORDER_DWS_DAILY_AGGREGATE\",
    \"pipelineId\": \"203cdb3f-0a84-430a-9973-c227736524e2\",
    \"pipelineVersion\": \"v1\",
    \"inputRefs\": [{\"ref\": \"dws-window://$STAT_DATE\", \"version\": \"$WINDOW_VERSION\"}],
    \"resourceRefs\": [],
    \"correlationId\": \"e2e-dws-$E2E_ORDER_ID\"
  }" | tee "$ACCEPT_DIR/s6-dws-task.json" | python3 -m json.tool
```

### 10.6 创建 ADS 任务（会产生业务数据）

**副作用**：新增 1 行 `ads_meituan_order_daily_metric`（`stat_date` 为统计日）。该 Executor **只读已发布的 DWS**
（`AdsPublishedDwsOrderDailySource`：只按 DWS 已发布 Manifest 成员精确读取，并核验 schema/content 摘要），
因此必须先有**已发布**的 DWS 行，否则会以 `MEITUAN_ADS_NO_PUBLISHED_DWS_INPUT` 失败
（失败关闭，绝不产出 `order_count_total=0` 的虚假零值）。未发布的 DWS 物理行不参与指标计算。

**任务成功后会自动发布**：`MeituanAdsPublicationTrigger` 扫描到 SUCCEEDED 且结果已被接受的 ADS 任务后，
会请求 `POST /internal/meituan-ads-publications`，走既有 WriteIntent → Manifest → Validation → Prepare → Publish
链路，进度记录在 `task_ads_publication_progress`。

**任务本身也已自动创建（2026-12-31 起）**：DWS Publication COMMITTED 会在发布事务内写入
`dataset_publication_event_outbox`（`schemaVersion=2`），经 Kafka 由 Task Control 的
`PublicationCommittedDwsAdsService` 自动创建 ADS 任务。因此**本节手工创建命令不再是必需**，
仅用于排障或需要显式重放。自动创建的关键事实：

- `correlationId` 等于上游 `publicationId`；
- `inputRefs` 直接取自上游 `dataset_write_intent.input_manifest_ref` 与 `input_manifest_digest`，
  即 `dws-window://{statDate}` 与该窗口描述的 SHA-256，**不重新推导**；
- 幂等账本 `task_publication_downstream_creation`，唯一身份 `(MEITUAN_ORDER_ADS_DAILY_METRIC, publicationId)`，
  按 Publication 去重而不是按日期；重复投递、并发消费与进程重启都不会产生第二个任务。

**自动创建核对**：

```bash
q_tc "SELECT downstream_task_type, upstream_publication_id, disposition, task_id, received_at, processed_at
      FROM task_publication_downstream_creation ORDER BY received_at DESC LIMIT 5"
q_tc "SELECT i.task_id, i.task_type, i.status, s.correlation_id, s.input_refs_json
      FROM task_instance i JOIN task_execution_context_snapshot s ON s.task_id = i.task_id
      WHERE i.task_type = 'MEITUAN_ORDER_ADS_DAILY_METRIC'
      ORDER BY i.created_at DESC LIMIT 3"
```

预期：每个 DWS Publication 恰好一行账本，`disposition='TASK_CREATED'` 且 `task_id` 非空；
`correlation_id` 等于该 Publication 的 `publication_id`。

手工创建命令（排障/重放用，与自动创建等价，重复执行不会产生第二个任务）：

```bash
curl -sS --noproxy '*' -m 10 -X POST "http://127.0.0.1:8087/internal/tasks" \
  -H 'Content-Type: application/json' \
  -d "{
    \"taskType\": \"MEITUAN_ORDER_ADS_DAILY_METRIC\",
    \"pipelineId\": \"203cdb3f-0a84-430a-9973-c227736524e2\",
    \"pipelineVersion\": \"v1\",
    \"inputRefs\": [{\"ref\": \"dws-window://$STAT_DATE\", \"version\": \"$WINDOW_VERSION\"}],
    \"resourceRefs\": [],
    \"correlationId\": \"e2e-ads-$E2E_ORDER_ID\"
  }" | tee "$ACCEPT_DIR/s7-ads-task.json" | python3 -m json.tool
```

**ADS 自动发布进度核对**：

```bash
q_tc "SELECT task_id, attempt_id, status, attempts, next_attempt_at
      FROM task_ads_publication_progress ORDER BY created_at DESC LIMIT 5"
```

预期：该 ADS 任务一行，`status='COMPLETED'`，`attempts=0`。
若仍为 `OPEN` 且 `attempts>0`，说明 Platform Management 侧发布未通过，
应先查 `dataset_write_intent.status` 与 Validation 结果，而不是重试任务。

### 10.7 分层数据核对

```bash
# ODS
qd "SELECT COUNT(*) AS ods_rows FROM data_platform_poc.ods_meituan_order WHERE order_id='$E2E_ORDER_ID'"

# DWD：一条 DWD 行 = 一个订单的一次来源观测（不是"最新状态"）
qd "SELECT task_id, attempt_id, order_id, raw_status, order_status, status_mapping_evidence,
           total_amount_yuan, item_count, source_event_at,
           source_task_id, source_attempt_id, source_raw_payload_sha256
    FROM data_platform_poc.dwd_meituan_order WHERE order_id='$E2E_ORDER_ID'"

# DIM：一条 DIM 行 = 一个状态码的含义与可用性（维度，非事实）
qd "SELECT raw_status, order_status, status_mapping_evidence, business_usable,
           status_description, mapping_rule_version, source_task_id
    FROM data_platform_poc.dim_meituan_order_status WHERE source_task_id='$ODS_TASK_ID'"

# DWS：一行 = 一个统计日（Asia/Shanghai）的汇总
qd "SELECT stat_date, aggregate_rule_version, dwd_row_count,
           order_count_total, order_count_accepted, order_count_completed,
           order_count_cancelled, order_count_unverified, order_count_unknown,
           order_count_business_usable, order_count_not_business_usable,
           latest_source_event_at, source_evidence_digest
    FROM data_platform_poc.dws_meituan_order_status_daily
    WHERE stat_date='$STAT_DATE'"
```

**正常结果要点**：

| 层 | 关键判据 |
|---|---|
| DWD | `raw_status=4` → `order_status=ACCEPTED`、`status_mapping_evidence=VERIFIED_OFFICIAL`；`source_task_id/source_attempt_id` 指回 ODS 行 |
| DIM | `raw_status=4` → `business_usable=true`；`mapping_rule_version=meituan-order-status/v1` |
| DWS | `aggregate_rule_version=meituan-order-dws-daily/v1+Asia/Shanghai`；`order_count_total` 是**去重后订单数**；`dwd_row_count` 是**去重前 DWD 行数**，二者不可混用 |

**DWS 恒等式自检**（必须成立）：

```bash
qd "SELECT stat_date,
           order_count_total,
           (order_count_accepted + order_count_completed + order_count_cancelled
            + order_count_unverified + order_count_unknown) AS status_sum,
           (order_count_business_usable + order_count_not_business_usable) AS usability_sum
    FROM data_platform_poc.dws_meituan_order_status_daily
    WHERE stat_date='$STAT_DATE'"
```

**预期**：`status_sum = order_count_total` 且 `usability_sum = order_count_total`。任一不成立即为缺陷，停止并记录。

### 10.8 重要限制（必须如实记录，不得当成通过）

1. **DWS 不保证可复现**：DWD 是可变表，同一 `stat_date` 在不同时刻重跑可能得到不同计数。本阶段**没有** DWD 冻结或快照隔离。`source_evidence_digest` + `dwd_row_count` + `latest_source_event_at` 只是让差异**可审计**。
2. **同一 `stat_date` 可能有多行**（重跑）。平台**没有**可靠的跨独立运行排序依据：`claim_generation` 只在同一 work_item 内递增，`task_id` 是随机 UUID。**不得**把任意一行描述为"最新有效结果"。
3. **`UNVERIFIED` 不等于"待接单"**：它表示美团 `status=2` 与官方 441 文字冲突、语义未确认。
4. **DWS 覆盖范围仅限 DWD 已覆盖的订单**，不等于全量订单。

---

## 11. S7：Manifest / Validation / Publication / Published Pointer

> **前置**：§3.6.2 的探测结果必须是 **405**（控制器已注册）。若为 **404**，本节**无法执行**，只能记录"能力未启用"。

### 11.1 前置自检（只读）

```bash
# 契约必须已 PUBLISHED（否则 Write Intent 会被拒绝）
q_pm "SELECT dataset_id, contract_id, contract_version, schema_version, status,
              LOWER(HEX(contract_digest)) AS contract_digest
       FROM dataset_read_contract_version
       WHERE dataset_id LIKE 'dataset.example%'
       ORDER BY dataset_id"
```

**预期**（2026-12-24 实测）：

| dataset_id | contract_digest（小写） | status |
|---|---|---|
| `dataset.example.meituan-order` | `8017314a1b66084108ca9f3c6921a644b61d8d03ce5937ab42c372638132dc8f` | PUBLISHED |
| `dataset.example.dwd-meituan-order` | `ee3f868197039e11cab747616a74a4156973061c80aacab7e2836b7c00d5d1b9` | PUBLISHED |
| `dataset.example.dim-meituan-order-status` | `efc88a3e324e71e29374031132f7f1973853f45cf3acfd8caf19f5fa73de1902` | PUBLISHED |
| `dataset.example.dws-meituan-order-status-daily` | `761b2f5bc3666f883687bad8c27b48e0fd7408fe44be9aba86b5689197b658d3` | PUBLISHED |

> 若某数据集不是 `PUBLISHED`，需要 `platform.poc.bootstrap.enabled=true` 重启后自动登记——**属重启操作，本文不执行**。

### 11.2 记录写入前的 Pointer 基线（必须，用于证明"确实前进了"）

```bash
q_pm "SELECT dataset_id, current_dataset_version_id, current_publication_id, pointer_revision, updated_at
      FROM dataset_published_pointer
      WHERE dataset_id IN ('dataset.example.meituan-order','dataset.example.dwd-meituan-order',
                           'dataset.example.dim-meituan-order-status','dataset.example.dws-meituan-order-status-daily')"
```

**2026-12-24 实测基线**：

| dataset_id | pointer_revision |
|---|---|
| `dataset.example.meituan-order` | 1 |
| `dataset.example.dwd-meituan-order` | 2 |
| `dataset.example.dim-meituan-order-status` | 1 |
| `dataset.example.dws-meituan-order-status-daily` | 2 |

### 11.3 创建 Write Intent（会产生控制面数据）

**副作用**：新增 1 行 `dataset_write_intent`（`OPEN`）+ 1 行 `dataset_publication_state_transition`（`WRITE_INTENT_CREATED`）。**不写 Doris，不改 Pointer。**

```bash
# 从 Worker 的 Accepted Result 取执行身份（必须是 SUCCEEDED）
q_tc "SELECT task_id, attempt_id, fencing_token, event_id, outcome, output_manifest_ref, result_digest
      FROM task_accepted_execution_result WHERE task_id='$DWD_TASK_ID'"
```

```bash
export ACC_TASK_ID="$DWD_TASK_ID"
export ACC_ATTEMPT_ID='<上一步 attempt_id>'
export ACC_FENCING='<上一步 fencing_token>'
export ACC_EVENT_ID='<上一步 event_id>'

# 输入引用与摘要取自该任务的执行上下文快照（真实值，非编造）
export INPUT_REF="$(s_tc "SELECT JSON_UNQUOTE(JSON_EXTRACT(input_refs_json,'\$[0].ref')) FROM task_execution_context_snapshot WHERE task_id='$ACC_TASK_ID'")"
export INPUT_DIGEST="$(s_tc "SELECT JSON_UNQUOTE(JSON_EXTRACT(input_refs_json,'\$[0].version')) FROM task_execution_context_snapshot WHERE task_id='$ACC_TASK_ID'")"
echo "inputManifestRef    = $INPUT_REF"
echo "inputManifestDigest = $INPUT_DIGEST"
```

```bash
export E2E_DATASET_ID='dataset.example.dwd-meituan-order'
export E2E_CONTRACT_ID='example.dwd-meituan-order'
export E2E_CONTRACT_VERSION='v1'
export E2E_SCHEMA_VERSION='dwd-meituan-order-v1'
export E2E_CONTRACT_DIGEST='ee3f868197039e11cab747616a74a4156973061c80aacab7e2836b7c00d5d1b9'
export E2E_IDEMPOTENCY_KEY="e2e-dwd-$E2E_ORDER_ID"

curl -sS --noproxy '*' -m 15 -X POST "http://127.0.0.1:8083/internal/write-intents" \
  -H 'Content-Type: application/json' \
  -d "{
    \"datasetId\": \"$E2E_DATASET_ID\",
    \"taskId\": \"$ACC_TASK_ID\",
    \"attemptId\": \"$ACC_ATTEMPT_ID\",
    \"fencingToken\": $ACC_FENCING,
    \"eventId\": \"$ACC_EVENT_ID\",
    \"callerScope\": \"e2e-manual\",
    \"idempotencyKey\": \"$E2E_IDEMPOTENCY_KEY\",
    \"pipelineId\": \"203cdb3f-0a84-430a-9973-c227736524e2\",
    \"pipelineVersion\": \"v1\",
    \"inputManifestRef\": \"$INPUT_REF\",
    \"inputManifestDigest\": \"$INPUT_DIGEST\",
    \"contractId\": \"$E2E_CONTRACT_ID\",
    \"contractVersion\": \"$E2E_CONTRACT_VERSION\",
    \"outputSchemaVersion\": \"$E2E_SCHEMA_VERSION\",
    \"contractDigest\": \"$E2E_CONTRACT_DIGEST\",
    \"actorId\": \"e2e-manual\"
  }" | tee "$ACCEPT_DIR/s7-write-intent.json" | python3 -m json.tool
```

**预期**：`status=OPEN`，`writeIntentId` 为 32 位十六进制，`expectedPointerRevision` 等于 §11.2 的基线值。

```bash
export E2E_INTENT_ID="$(python3 -c "import json;print(json.load(open('$ACCEPT_DIR/s7-write-intent.json'))['writeIntentId'])")"
echo "E2E_INTENT_ID = $E2E_INTENT_ID"
```

**失败处理**：

| 响应 | 含义 | 处理 |
|---|---|---|
| `409 EXECUTION_RESULT_NOT_ACCEPTED` | Task Control 查不到该四元组结果 | 核对 `taskId/attemptId/fencingToken/eventId` 是否来自同一次 SUCCEEDED |
| `409 WRITE_INTENT_CONFLICT` | 该执行身份已绑定其它 Intent | 换一个已成功的 task，或按 §11.2 核对是否已完成过发布 |
| `400 INVALID_WRITE_INTENT` | 字段格式错 | `contractDigest`/`inputManifestDigest` 必须 64 位十六进制；`idempotencyKey` ≤128 |
| `500 ContractVersionNotFoundException` | 契约未登记 | 回 §11.1 |

### 11.4 登记 Manifest（会产生控制面数据）

**副作用**：新增 1 行 `dataset_output_manifest` + 每成员 1 行 `dataset_manifest_object`；Intent 状态 `OPEN → OUTPUT_REGISTERED`；新增 1 条状态迁移。**不写 Doris。**

```bash
# Manifest 引用形如：
#   localmanifest://<taskId>/<attemptId>/<fencingToken>/<claimGeneration>/manifest.json
# 直接取 Accepted Result 里的原值，不自行拼接。
export MANIFEST_REF="$(s_tc "SELECT output_manifest_ref FROM task_accepted_execution_result WHERE task_id='$ACC_TASK_ID'")"
echo "manifest ref = $MANIFEST_REF"

# 本地文件路径 = 受控根目录 + 引用中的路径段（两者一一对应）
export MANIFEST_PATH="$WORKER_OUTPUT_ROOT/${MANIFEST_REF#localmanifest://}"
echo "manifest path = $MANIFEST_PATH"

# manifestDigest 必须是对 Manifest 原始字节的 SHA-256（不是 resultDigest，也不是 contentDigest）
export MANIFEST_DIGEST="$(shasum -a 256 "$MANIFEST_PATH" | cut -d' ' -f1)"
echo "manifest sha  = $MANIFEST_DIGEST"
```

> **路径对应关系（来自代码，不是猜测）**：
> `LocalWorkerManifestWriter.attemptDirectory` 写入 `<WORKER_OUTPUT_ROOT>/<taskId>/<attemptId>/<fencingToken>/<claimGeneration>/manifest.json`；
> `LocalFileOutputManifestStore.resolve` 读取 `<platform.publication.manifest-registration.local.root>/<taskId>/<attemptId>/<fencingToken>/[claimGeneration]/manifest.json`。
> 在 dev 中 `WORKER_OUTPUT_ROOT` 与 `PLATFORM_MANIFEST_ROOT` 指向同一目录（`/Users/waynegao/.data-platform/dev`），因此两者一致。
> 若两者不同，`ManifestNotFoundException` 会明确报"引用不存在"，不会静默通过。

```bash
curl -sS --noproxy '*' -m 20 -X POST \
  "http://127.0.0.1:8083/internal/write-intents/$E2E_INTENT_ID/manifest" \
  -H 'Content-Type: application/json' \
  -d "{
    \"manifestRef\": \"$MANIFEST_REF\",
    \"manifestDigest\": \"$MANIFEST_DIGEST\",
    \"actorId\": \"e2e-manual\"
  }" | tee "$ACCEPT_DIR/s7-manifest.json" | python3 -m json.tool
```

**预期**：`status=OUTPUT_REGISTERED`，`memberCount=1`，`manifestSchemaVersion="2"`。

**失败处理**：

| 响应 | 含义 | 处理 |
|---|---|---|
| `404`（且 §3.6.2 探测也是 404） | **能力未启用** | 停止；需重启并开启开关 |
| `409 MANIFEST_DIGEST_MISMATCH` | 摘要不匹配 | 必须对 Manifest **原始字节**取 SHA-256；注意路径中的 `claim_generation` 段 |
| `409 MANIFEST_REFERENCE_MISMATCH` | `manifestRef` 与 Accepted Result 不一致 | 直接用 Accepted Result 的 `outputManifestRef` |
| `409 EXECUTION_RESULT_NOT_SUCCEEDED` | 执行未成功 | 不能为失败结果发布 |
| `503 TASK_CONTROL_UNAVAILABLE` | 无法回查 Accepted Result | 确认 8087 在线 |
| `400 ...manifestVersion 2...` | Manifest 不是 v2 | 新登记只接受 `manifestVersion=2` |

### 11.5 执行 Validation（会产生控制面数据）

**副作用**：新增 `dataset_validation_run` + `dataset_validation_rule_result`；Intent 状态 `OUTPUT_REGISTERED → READY_TO_PUBLISH`（通过时）。**会真实读取 Doris 并比对 `DESC`。**

```bash
# 美团数据集使用 ruleSetVersion=1（见下方说明）；2 只适用于 poc_events 的 worker-output
curl -sS --noproxy '*' -m 60 -X POST \
  "http://127.0.0.1:8083/internal/write-intents/$E2E_INTENT_ID/validation" \
  -H 'Content-Type: application/json' \
  -d "{
    \"actorId\": \"e2e-manual\",
    \"correlationId\": \"e2e-validation-$E2E_ORDER_ID\",
    \"ruleSetVersion\": \"1\"
  }" | tee "$ACCEPT_DIR/s7-validation.json" | python3 -m json.tool
```

**预期**：`result=PASSED`，`intentState=READY_TO_PUBLISH`。

```bash
q_pm "SELECT validation_run_id, write_intent_id, manifest_id, rule_set_id, rule_set_version,
             run_status, result, required_rule_count, passed_rule_count,
             failed_rule_count, indeterminate_rule_count, started_at, completed_at
      FROM dataset_validation_run WHERE write_intent_id='$E2E_INTENT_ID'"
```

**为什么必须用 `ruleSetVersion=1`**：

- `DATA_PLATFORM_POC/1` 引用 `PhysicalOutputIntegrityValidationRule`（`RULE_VERSION="1"`），调用 `verifier.verify(...)`；
- `DATA_PLATFORM_POC/2` 引用 `PhysicalOutputIntegrityV2ValidationRule`（`RULE_VERSION="2"`），调用 `verifier.verifyWorkerOutputV2(...)`；
- 而 `DorisPhysicalOutputVerifier.verify` 在 `workerOutputV2=true` 且表为 `ods_meituan_order` / `dwd_meituan_order` / `dim_meituan_order_status` / `dws_meituan_order_status_daily` 时，**一律返回 `WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED`**；
- 结论：v2 规则集只对 `poc_events`（`worker-output`）有效，美团四层必须用 `1`。

**失败处理**：

| 结果 | 含义 | 检查方向 |
|---|---|---|
| `FAILED` + `WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED` | 用了 `ruleSetVersion=2` | 改为 `1` 重试（同一 Intent 可重入） |
| `FAILED` + `PHYSICAL_LOCATOR_INVALID` | Locator 格式或表不在允许集合内 | 允许表名由 `PhysicalOutputVerifierPluginRegistry.allowedLocatorTables()` 派生（已注册插件 + 旧版回退表），不再有静态 `ALLOWED_TABLES` 常量 |
| `FAILED` + `EXECUTION_IDENTITY_MISMATCH` | Locator 的 Claim 四元组与 Intent 不一致 | 检查是否用了别的 task 的 Manifest |
| `FAILED` + schema 不一致 | Doris 表结构与代码期望不同 | 对目标表执行 `DESC`，与 `DorisPhysicalOutputVerifier` 的 expected schema 比对 |
| `FAILED` + `contentDigest` 不一致 | 物理行内容与 Manifest 不符 | 检查是否有人改过 Doris 行 |
| `INDETERMINATE` | 存储暂时不可读 | 查 Doris 连通性后重试（幂等） |
| `409 WRITE_INTENT_STATE_CONFLICT` | 状态不对（未登记 Manifest） | 回 §11.4 |

### 11.6 准备 Publication（会产生控制面数据）

**副作用**：新增 `dataset_version`（`PREPARED`）+ `dataset_publication`（`PREPARED`）；Intent `READY_TO_PUBLISH → PUBLISHING`。**不改 Pointer。**

```bash
curl -sS --noproxy '*' -m 20 -X POST \
  "http://127.0.0.1:8083/internal/write-intents/$E2E_INTENT_ID/prepare-publication" \
  -H 'Content-Type: application/json' \
  -d '{"actorId":"e2e-manual"}' \
  | tee "$ACCEPT_DIR/s7-prepare.json" | python3 -m json.tool
```

**预期**：`status=PREPARED`，返回 `publicationId` 与 `datasetVersionId`。

```bash
export E2E_PUBLICATION_ID="$(python3 -c "import json;print(json.load(open('$ACCEPT_DIR/s7-prepare.json'))['publicationId'])")"
echo "E2E_PUBLICATION_ID = $E2E_PUBLICATION_ID"
```

**失败处理**：`409 PUBLICATION_PRECONDITION_FAILED` 表示 Validation 未通过或 Pointer 快照已变化 → 回 §11.5 与 §11.2。

### 11.7 提交发布（改 Pointer，最关键的写操作）

**副作用**：`dataset_publication.status → COMMITTED`（写 `committed_at`）、`dataset_version.content_state → AVAILABLE`、`dataset_published_pointer` 前进 1 个 revision。**这是唯一改变"对外可见数据版本"的操作。**

```bash
curl -sS --noproxy '*' -m 20 -X POST \
  "http://127.0.0.1:8083/internal/publications/$E2E_PUBLICATION_ID/publish" \
  | tee "$ACCEPT_DIR/s7-publish.json" | python3 -m json.tool
```

**预期**：

```json
{
  "publicationId": "...",
  "datasetId": "dataset.example.dwd-meituan-order",
  "datasetVersionId": "version-...",
  "pointerRevision": <基线+1>,
  "committedAt": "..."
}
```

### 11.8 四层发布证据核对

```bash
# 1) Publication 是否 COMMITTED
q_pm "SELECT publication_id, dataset_id, publication_type, status, expected_pointer_revision,
              target_dataset_version_id, previous_dataset_version_id, committed_at
       FROM dataset_publication WHERE publication_id='$E2E_PUBLICATION_ID'"

# 2) Dataset Version 是否 AVAILABLE
q_pm "SELECT dataset_version_id, dataset_id, dataset_version, manifest_id,
              content_state, contract_version, created_at
       FROM dataset_version WHERE write_intent_id='$E2E_INTENT_ID'"

# 3) Pointer 是否前进了 1
q_pm "SELECT dataset_id, current_dataset_version_id, current_publication_id, pointer_revision, updated_at
       FROM dataset_published_pointer WHERE dataset_id='$E2E_DATASET_ID'"

# 4) 状态迁移是否留痕
q_pm "SELECT aggregate_type, aggregate_id, transition_no, from_state, to_state,
              reason_code, actor_id, occurred_at
       FROM dataset_publication_state_transition
       WHERE aggregate_id IN ('$E2E_INTENT_ID','$E2E_PUBLICATION_ID')
       ORDER BY occurred_at"
```

**预期**：`status=COMMITTED`、`content_state=AVAILABLE`、`pointer_revision` 比 §11.2 基线 **+1**、迁移链为
`OPEN → OUTPUT_REGISTERED → READY_TO_PUBLISH → PUBLISHING → COMMITTED`。

**失败处理**：

| 现象 | 含义 | 处理 |
|---|---|---|
| `409 POINTER_REVISION_CONFLICT` | 期间有别的发布推进了 Pointer | **不要**自动重试覆盖；重新从 §11.2 取基线，评估是否需要新建 Intent |
| `400 INVALID_PUBLICATION` | Publication 不存在或状态非法 | 回 §11.6 |
| `COMMITTED` 但 `pointer_revision` 未变 | **缺陷** | 记录并停止 |
| `COMMITTED` 但 `content_state != AVAILABLE` | **缺陷** | 记录并停止 |

### 11.9 用只读接口复核（不依赖 SQL）

```bash
curl -sS --noproxy '*' -m 10 \
  "http://127.0.0.1:8083/internal/datasets/$E2E_DATASET_ID/published-version" | python3 -m json.tool
```

**预期**：`datasetVersionId` / `publicationId` / `pointerRevision` 与 §11.7 响应一致，`memberCount=1`。

---

## 12. S8：Data Service 受控查询（内部入口）

### 12.1 为什么先走内部入口

`/internal/**` 不经 Gateway，也**没有认证**（当前 POC 的已知安全边界，见 `AGENTS.md` 与 E5-09 记录）。它用于验证"平台能否按已发布契约读取数据"，与"对外是否受控"是两件事。

### 12.2 读取解析（只读）

```bash
curl -sS --noproxy '*' -m 10 \
  "http://127.0.0.1:8089/internal/datasets/$E2E_DATASET_ID/read-resolution" | python3 -m json.tool
```

```bash
curl -sS --noproxy '*' -m 10 \
  "http://127.0.0.1:8089/internal/datasets/$E2E_DATASET_ID/resolved-read-context" | python3 -m json.tool
```

**预期**：返回的 `datasetVersionId` / `publicationId` / `pointerRevision` 与 §11.7 一致。

### 12.3 执行查询（只读）

```bash
curl -sS --noproxy '*' -m 30 -X POST \
  "http://127.0.0.1:8089/internal/datasets/dataset.example.dwd-meituan-order/queries/dwd-meituan-orders.search/versions/v1/execute" \
  -H 'Content-Type: application/json' \
  -d "{
    \"parameterValues\": {\"orderId\": \"$E2E_ORDER_ID\"},
    \"filterTemplateIds\": [\"order-id-equals\"],
    \"sortTemplateIds\": [],
    \"pageNumber\": 1,
    \"pageSize\": 10
  }" | tee "$ACCEPT_DIR/s8-query.json" | python3 -m json.tool
```

**预期**：

- `totalRows = 1`
- `rows[0]["field.order-id"] = $E2E_ORDER_ID`
- `field.order-status = ACCEPTED`，`field.status-mapping-evidence = VERIFIED_OFFICIAL`
- `field.total-amount-yuan = 123.45`（JSON 数字）
- `field.item-count = 3`
- `datasetVersionId` / `publicationId` / `pointerRevision` 与 §11.7 一致

**其他数据集的最小查询命令**（参数名各不相同，均取自代码）：

```bash
# ODS：参数 orderId，模板 order-id-equals
curl -sS --noproxy '*' -m 30 -X POST \
  "http://127.0.0.1:8089/internal/datasets/dataset.example.meituan-order/queries/meituan-orders.search/versions/v1/execute" \
  -H 'Content-Type: application/json' \
  -d "{\"parameterValues\":{\"orderId\":\"$E2E_ORDER_ID\"},\"filterTemplateIds\":[\"order-id-equals\"],\"sortTemplateIds\":[],\"pageNumber\":1,\"pageSize\":10}"

# DIM：参数 rawStatus，模板 raw-status-equals
curl -sS --noproxy '*' -m 30 -X POST \
  "http://127.0.0.1:8089/internal/datasets/dataset.example.dim-meituan-order-status/queries/dim-meituan-order-statuses.search/versions/v1/execute" \
  -H 'Content-Type: application/json' \
  -d "{\"parameterValues\":{\"rawStatus\":\"$E2E_STATUS\"},\"filterTemplateIds\":[\"raw-status-equals\"],\"sortTemplateIds\":[],\"pageNumber\":1,\"pageSize\":10}"

# DWS：参数 statDate，模板 stat-date-equals。当前 Catalog 与 Pointer 均为 contract/query **v2**；
# 调用 v1 会对当前 Pointer 返回 409 PUBLISHED_CONTRACT_BINDING_CONFLICT。
curl -sS --noproxy '*' -m 30 -X POST \
  "http://127.0.0.1:8089/internal/datasets/dataset.example.dws-meituan-order-status-daily/queries/dws-meituan-order-status-daily.search/versions/v2/execute" \
  -H 'Content-Type: application/json' \
  -d "{\"parameterValues\":{\"statDate\":\"$STAT_DATE\"},\"filterTemplateIds\":[\"stat-date-equals\"],\"sortTemplateIds\":[],\"pageNumber\":1,\"pageSize\":10}"
```

### 12.3.1 必须理解的"单成员"限制（实测确认，极易误判为缺陷）

**一个已发布的 `dataset_version` 只绑定一个 Manifest，而该 Manifest 只含 1 个成员（`memberCount=1`），该成员由 Claim 四元组定位到 Doris 的恰好一行。**

因此受控查询返回的是"被发布的那一行"，**不是**"该表所有匹配行"。

**实测证据（2026-12-24）**：

| 观察 | 值 |
|---|---|
| `dim_meituan_order_status` 物理行数 | **2**（`raw_status` 分别为 `2` 和 `4`） |
| DIM 已发布版本的 `memberCount` | **1** |
| 查询 `rawStatus=4` | `totalRows = 0` |
| 查询不带过滤 | `totalRows = 1`（返回 `raw_status=2` 那一行） |

**结论**：`rawStatus=4` 查到 0 行**不是缺陷**，而是"该行从未被发布"。要查询它，必须为该 ODS/DIM 行单独建任务并单独发布一个版本。

**排查方法**：任何"物理表有行但查询查不到"的情况，先比对物理行与已发布成员的 Locator：

```bash
# 物理行（全部）
qd "SELECT raw_status, order_status FROM dim_meituan_order_status"

# 已发布成员指向的 Claim 四元组（只有一个）
curl -sS --noproxy '*' -m 10 \
  "http://127.0.0.1:8089/internal/datasets/dataset.example.dim-meituan-order-status/resolved-read-context" \
  | python3 -c "import json,sys; d=json.load(sys.stdin); [print(m['physicalLocator']) for m in d['snapshot']['members']]"
```

只有当物理行的 Claim 四元组等于已发布成员的 Locator 时，该行才可被查询。

> 同类现象也适用于 ODS / DWD / DWS：**"数据已写入 Doris" ≠ "数据可通过服务查询"**。这正是本文 §0.3 强调三个状态必须分开记录的原因。

### 12.4 失败处理

| 错误码 | HTTP | 含义 | 处理 |
|---|---|---|---|
| `DATASET_NOT_PUBLISHED` | 404 | 该数据集还没有已发布版本 | 回 §11 |
| `DATASET_VERSION_NOT_FOUND` | 404 | 指定版本不存在或跨数据集 | 用默认（不传 `datasetVersionId`） |
| `QUERY_DEFINITION_NOT_FOUND` | 404 | `queryId`/`queryVersion` 错 | 对照 §12.3 的字面值 |
| `PUBLISHED_CONTRACT_BINDING_CONFLICT` | 409 | 查询定义与已发布 Pointer 的契约身份不完全相等 | 先核 Pointer 的 `contractVersion`/`contractDigest` 是否与 `queryVersion` 绑定身份一致。DWS 当前 Pointer 为 **v2**，手册旧命令 **v1** 会稳定 409，不是字段映射失败，也不得关闭校验 |
| `PHYSICAL_READER_UNAVAILABLE` | 503 | Storage Profile 无 Reader | 检查 `application-dev.yml` 的 `storage-profiles` |
| `PHYSICAL_READER_CONTRACT_VIOLATION` | 502 | 物理数据与契约不一致 | **不要重试**；记录并停止 |
| `UNKNOWN_PARAMETER` / `UNKNOWN_FILTER_TEMPLATE` | 400 | 参数名/模板名错 | 对照 §12.3 |
| `TOO_MANY_SORT` | 400 | 传了排序模板 | `sortTemplateIds` 必须 `[]` |
| `QUERY_EXECUTION_TIMEOUT` | 504 | 超出 10s 预算 | 降低 `pageSize`；不代表服务端已取消 |

### 12.5 三个状态必须分开记录

| 状态 | 判定依据 | 本次结论 |
|---|---|---|
| 数据已写入 Doris | §9.1 / §10.7 能查到行 | 由执行结果填写 |
| 数据已发布 | §11.8 的 `COMMITTED` + `AVAILABLE` + `pointer_revision+1` | 由执行结果填写 |
| 数据可通过服务查询 | §12.3 返回 `totalRows >= 1` 且字段正确 | 由执行结果填写 |

---

## 13. S9：Gateway 对外查询（当前受限）

### 13.1 认证链路

```
客户端 --X-Api-Key--> Gateway(:8081) --X-Gateway-Token--> Identity(:8082) /internal/auth/verify
                                                    └──> 返回可信 callerId
Gateway --X-Caller-Id--> Data Service / Platform Management（内部 /internal 路径）
```

### 13.2 零成本前置探测（只读）

```bash
# 未携带 API Key 必须被拒绝
printf 'no-key execute        -> %s\n' "$(curl -s --noproxy '*' -m 6 -o /dev/null -w '%{http_code}' \
  -X POST "http://127.0.0.1:8081/api/datasets/$E2E_DATASET_ID/queries/dwd-meituan-orders.search/versions/v1/execute" \
  -H 'Content-Type: application/json' -d '{}')"
printf 'no-key published-ver   -> %s\n' "$(curl -s --noproxy '*' -m 6 -o /dev/null -w '%{http_code}' \
  "http://127.0.0.1:8081/api/datasets/$E2E_DATASET_ID/published-version")"
```

**预期**：两者均为 `401`（`UNAUTHORIZED`）。若返回 `200`，说明认证被绕过，**立即停止并上报**。
（2026-12-24 实测：均为 `401`。）

### 13.3 真正的 Gateway 查询

**2026-12-29 Dev E2E**：已用 Dev API Key 完成 DWS query v2，见 §A.3。明文不入库、不写入本手册。

**2026-12-24 编制时**当时无法执行的原因（历史，保留）：

**原因（必须如实记录）**：Gateway 需要 `X-Api-Key: <keyId>.<secret>` 形式的**明文密钥**。而：

- `deploy/compose/secrets/identity_api_keys.yaml` 只保存 `secret-hash`（SHA-256），**不可逆推出明文**；
- 生成明文的一次性文件 `deploy/compose/secrets/identity_api_key.caller` **在当前工作区不存在**（实测 `NO`）；
- `deploy/environments/.env.dev` 中没有任何 API Key 相关键。

因此：**在不向任何人索取密钥明文的前提下，Gateway 路径无法完成验收。** 这与"服务健康"无关，是凭证可得性问题。

**若服务所有者愿意提供密钥**（由本人输入，不回显、不入库）：

```bash
read -rs -p 'X-Api-Key (输入不回显): ' MTX_API_KEY; echo >&2
curl -sS --noproxy '*' -m 20 -X POST \
  "http://127.0.0.1:8081/api/datasets/$E2E_DATASET_ID/queries/dwd-meituan-orders.search/versions/v1/execute" \
  -H 'Content-Type: application/json' \
  -H "X-Api-Key: $MTX_API_KEY" \
  -d "{\"parameterValues\":{\"orderId\":\"$E2E_ORDER_ID\"},\"filterTemplateIds\":[\"order-id-equals\"],\"sortTemplateIds\":[],\"pageNumber\":1,\"pageSize\":10}" \
  | python3 -m json.tool
unset MTX_API_KEY
```

**预期**：与 §12.3 响应一致（`totalRows=1`，字段相同）。

### 13.4 Gateway 失败处理

| 状态 | 错误码 | 含义 | 处理 |
|---|---|---|---|
| 401 | `UNAUTHORIZED` | 无/无效凭证 | 检查 `X-Api-Key` 格式必须恰有一个 `.` |
| 503 | `AUTHENTICATION_UNAVAILABLE` | Identity 不可用或 `IDENTITY_GATEWAY_TOKEN` 未配置 | 查 8082；确认 Gateway 与 Identity 的令牌同值 |
| 404 | `ROUTE_NOT_FOUND` | 路径未登记 | Gateway 只登记固定白名单路由（见 `gateway/application.yml`），方法必须匹配 |

> **注意**：Gateway **不转发** `/internal/**` 与 `/actuator/**`。因此 §12 的内部入口不能通过 8081 访问。

---

## 14. ADS 层：本手册基线时未实现，现已交付（本节需按新基线复核）

> **基线说明（2026-12-26 补记）**：本节结论针对本手册编制基线 HEAD `b85761f0`（2026-12-24）。
> 在该基线上 ADS 层确实不存在。此后 `3e30441`（新增首个 ADS 指标）与 `P1-A4` 已交付 ADS，
> 本节以下证据表**已过期**，保留原文仅作历史对照；当前 ADS 状态以
> [P1-A4 关闭与美团示例复盘](../investigation/developer-edition/P1-A4-closeout-and-meituan-example-review.md) 为准。
> **本手册尚未按新基线复核 ADS 的操作步骤**，因此仍不提供 ADS 查询命令。

基线时的证据（历史）：

| 检查项 | 基线结果 |
|---|---|
| `ads_*` Doris 表 | 无（`deploy/compose/doris/` 仅 `ods_*`/`dwd_*`/`dim_*`/`dws_*`/`poc_events`） |
| `data_platform_poc` 实际表 | 7 张：`poc_events`、`ods_order_poc`、`ods_payment_poc`、`ods_meituan_order`、`dwd_meituan_order`、`dim_meituan_order_status`、`dws_meituan_order_status_daily` |
| ADS Dataset 定义 | 无（`META-INF/services/...BusinessDatasetDefinition` 仅注册 8 个，无 ADS） |
| ADS Executor / Writer / Reader | 无 |
| 物理定位符允许表名 | 7 张表，无 ADS |

基线时 ADS 缺失的清单（现已全部补齐）：Doris 表 + Dataset/Contract/QueryDefinition + Executor +
OutputTypeWriter + PhysicalReader + Verifier 插件 + `storage-profiles` 声明。
当前 ADS 物理定位符允许表名由 `PhysicalOutputVerifierPluginRegistry.allowedLocatorTables()` 派生，
新增 `ads_meituan_order_daily_metric` 只新增一个插件类，平台分派链零改动。

---

## 15. 失败速查表（按层定位）

| 层 | 观察点 | 表 / 接口 | 最常见原因 |
|---|---|---|---|
| L1 入口 | HTTP 200 + `{"data":"ok"}` | `POST /internal/ingestion/meituan/callbacks/order-status` | Content-Type 非 form；路径段拼错 |
| L2 验签 | `signature_status` | `ingestion_source_raw_callback` | 密钥未配置；`request-url` 与服务端不一致 |
| L3 解析 | `parse_status` / `failure_code` | 同上 | 必填字段缺失；类型不符；JSON 字段非法 |
| L4 持久化 | 行数 | `ingestion_record` / `ingestion_event_outbox` | 事务回滚；幂等冲突（payload 不同但 sourceEventId 相同） |
| L5 Kafka | `delivery_status` + `broker_offset` | 两个 outbox 表 | 发布器关闭；broker 不可达；契约校验失败进 QUARANTINED |
| L6 路由 | `disposition` | `task_ingestion_event_inbox` | profile 非 dev；Pipeline 版本非 PUBLISHED |
| L7 执行 | `work_status` | `worker_execution_work_item` | **runner 关闭**（当前实际）；租约过期；令牌未配置 |
| L8 写入 | `outcome` / `safe_error_code` | `worker_execution_result`、`task_accepted_execution_result` | Executor 校验失败；Doris 不可达 |
| L9 发布 | `status` | `dataset_write_intent` / `dataset_publication` | Manifest 登记未启用（当前实际）；Validation 未通过；Pointer 冲突 |
| L10 查询 | HTTP + `totalRows` | `POST /internal/datasets/.../execute` | 未发布；参数/模板名错；Reader 未声明 |
| L11 对外 | HTTP 401/200 | `POST http://127.0.0.1:8081/api/...` | API Key 不可得（当前实际） |

---

## 16. 收尾：证据归档与报告

### 16.1 一键汇总关键 ID

```bash
{
  echo "=== E2E acceptance summary  $(date -Iseconds) ==="
  echo "git_branch   = $(git rev-parse --abbrev-ref HEAD)"
  echo "git_head     = $(git rev-parse HEAD)"
  echo "order_id     = $E2E_ORDER_ID"
  echo "stat_date    = ${STAT_DATE:-N/A}"
  echo "ods_task_id  = ${ODS_TASK_ID:-N/A}"
  echo "dwd_task_id  = ${DWD_TASK_ID:-N/A}"
  echo "write_intent = ${E2E_INTENT_ID:-N/A}"
  echo "publication  = ${E2E_PUBLICATION_ID:-N/A}"
} | tee "$ACCEPT_DIR/summary.txt"
```

### 16.2 证据清单

```bash
ls -la "$ACCEPT_DIR"
```

应包含：`probe-response.json`、`s1-response.json`、`s6-*.json`、`s7-*.json`、`s8-query.json`、`summary.txt`、`send-callback.py`、`ods-row-digest.py`。

### 16.3 收尾检查（不得跳过）

```bash
# 1) 工作区仍只有原有的 1 个修改 + 6 个未跟踪文件（本手册不得新增仓库内文件）
git status --porcelain=v1 --untracked-files=all

# 2) 未重启任何服务（进程启动时间应仍是 IDEA 启动时刻）
for pid in $(pgrep -f 'com\.mtx\.dataplatform'); do
  printf '%s %s\n' "$pid" "$(ps -p "$pid" -o lstart=)"
done
```

**预期**：`git status` 输出与 §1.1 **完全一致**（新增本手册除外——本手册是本任务唯一允许的新增文件，位于 `docs/acceptance/`）；所有进程启动时间不变。

---

## 17. 附录：已知限制与未实现清单（必须随报告提交）

### 17.1 本文编制时实测的环境阻塞（4 项）

| # | 阻塞 | 证据 | 影响 | 解除方式 |
|---|---|---|---|---|
| B1 | Ingestion 未配置 `consumer-secret` | 进程环境无该键；`.env.dev` 无该键；`/actuator/env` 404 | 所有回调被拒（`MEITUAN_SIGNATURE_NOT_CONFIGURED`） | 注入配置 + **重启**（需授权） |
| B2 | Ingestion 未配置 `WORKER_INGESTION_TOKEN` | 探测返回 `503 AUTHENTICATION_UNAVAILABLE` | Worker 读不到原始报文，ODS 任务必失败 | 注入配置 + **重启**（需授权） |
| B3 | Worker Runner 关闭 | 环境无 `WORKER_RUNTIME_RUNNER_ENABLED`；`max_claimed_at=2026-12-23 08:11` | 任务永不被领取 | 注入 `enabled=true` + lease + heartbeat + **重启**（需授权） |
| B4 | Manifest 登记未启用 | `GET /internal/write-intents/x/manifest` → **404**（已注册路径应 405） | 无法登记/验证/发布 | 注入 `PLATFORM_MANIFEST_REGISTRATION_ENABLED=true` + **重启**（需授权） |

### 17.2 与代码无关的凭证可得性限制（1 项）

| # | 限制 | 说明 |
|---|---|---|
| B5 | Gateway API Key 明文不可得（编制时） | 仓库只存 `secret-hash`。**2026-12-29** 已用 Dev 环境既有 Key 完成查询（§A.3）；明文仍不入库 |

### 17.3 能力性未实现（不属于阻塞，属于范围）

| # | 项 | 状态 |
|---|---|---|
| N1 | ADS 层 | **已实现**（2026-12-26 起代码存在；2026-12-29 HEAD Dev E2E 已发布并查询，见 §A） |
| N2 | 调度（按日自动汇总） | **未实现**（`services/scheduler` 仅启动类）；DWS 靠手工建任务 |
| N3 | DWD 数据冻结 / 快照隔离 | **未实现**；同一 `stat_date` 重跑可能得到不同计数 |
| N4 | 一个版本含多个 Manifest 成员 | **未实现**；每个版本 `memberCount=1` |
| N5 | 真实美团平台验签 | **未验证**（合成密钥，等级 `SYNTHETIC_TEST`；真实为 `UNVERIFIED`） |
| N6 | query 参数参与签名 | **未实现**（当前只用 form 参数） |
| N7 | `consumer_secret` URL 编码规则 | **未确定**（当前按原文拼接，不编码） |
| N8 | 退款回调端到端 | **观察级 ODS 已实现**（part/agree，2026-12-29 Dev E2E PASS）。全额退款、`reject`/`cancelRefund`、退款 DWD **仍未实现** |
| N9 | `/internal/**` 认证 | **未实现**（除 Worker 读原始报文一处）；不可暴露到不可信网络 |
| N10 | CI 覆盖 | 当前 CI **不含 Doris**，且不覆盖 `feature/developer-edition-example` 分支 |

### 17.4 报告必须写清的区分

提交验收报告时，请对每一项明确标注：

- ✅ **已由本次运行验证**（附命令与输出）；
- ⚠️ **代码已实现但本次未运行**（说明原因）；
- ❌ **未实现**；
- 🚫 **因环境阻塞未执行**（引用 B1–B5）。

**不得**把"服务 health UP""配置文件存在""代码存在"写成"链路已通过"。

---

## 18. 建议的人工验收执行顺序

```
第 0 步  §1 环境基线（git / 端口 / 中间件 / 载入变量 / 证据目录）
第 1 步  §3 运行时配置核验 ★ 决定后面能走多远
          3.2 方法 A（零写入）
          3.3 方法 B（一次失败探针，写 1 行证据）
          3.6 三个开关探测
          3.7 逐项打勾，记录放行/终止结论
第 2 步  §4 生成 E2E_ORDER_ID 等变量
第 3 步  §9.2 记录 Doris 行数基线（写入前）
第 4 步  §5 发送合成回调  → §6 逐层核对（原始证据 / 业务记录 / Outbox）
第 5 步  §7 Kafka → Task Control（含路由与 Pipeline 自检）
第 6 步  §8 Worker 领取与执行（先确认 runner 状态）
第 7 步  §9 Doris ODS 验收（行数 +1、NULL 与 0 可区分）
第 8 步  §10 DWD / DIM / DWS（手工建任务；含摘要算法自检）
第 9 步  §11 Manifest → Validation → Publication → Pointer
第 10 步 §12 Data Service 内部查询
第 11 步 §13 Gateway 对外查询（受限；无明文密钥则记录为 B5）
第 12 步 §14 ADS（记录为未实现）
第 13 步 §16 证据归档 + §17 限制清单
```

**中断原则**：任何一步出现"数据被写错""幂等失效""认证被绕过""Pointer 异常前进"这四类现象之一，**立即停止**，保留现场（不清理、不回滚、不重启），先出报告再决定后续动作。

---

## 19. 变更记录

| 日期 | 变更 | 依据 |
|---|---|---|
| 2026-12-29 | 当前 HEAD `dbb5a6b92`：§A 补齐五层 E2E、发布链、DWS v1/v2、Gateway Key、Writer/Result 分层、全仓 Maven 1913/13/190/1；全链路同 Claim 重试与真实验签仍未验证。未大规模重写历史步骤 | 本轮验收 |
| 2026-12-24 | 首版。基于 `b85761f` 的代码、DDL 与 dev 实测环境编制 | 本文件 §1–§17 |

### 19.1 索引登记

已登记于 [docs/README.md](../README.md)「端到端验收与派生操作材料」。当前索引描述编制基线 HEAD `dbb5a6b92` 与 §A 实测。

### 19.2 维护触发条件

出现下列任一变化时，本文必须同步更新，否则会误导执行者：

| 变化 | 需更新的章节 |
|---|---|
| 美团回调路径或 `notifyType` 取值变化 | §5.1、§6 |
| `MeituanSignatureVerifier` 签名口径变化（含 query 合并、secret 编码） | §5.1、§5.1.1、§5.2 脚本 |
| `MeituanFormDecoder` 白名单字段或解码次数变化 | §5.1.1、§5.2 脚本 |
| `ingestion_source_raw_callback` 表结构变化 | §3.3、§6.1 |
| Kafka Topic 名称变化 | §6.3、§7.1、§7.4 |
| Task Control 路由配置（`application-dev.yml`）变化 | §7.3、§10 |
| Worker Executor 的 `taskType` 或 `inputRefs` scheme 变化 | §10.2–§10.6 |
| Doris 四层表结构变化 | §9.1、§10.7 |
| 发布控制面接口路径或规则集版本变化 | §11.4–§11.7 |
| Dataset / QueryId / 参数名变化 | §12.3 |
| Gateway 路由白名单或认证方式变化 | §13 |
| ADS 层落地 | 删除 §14 的"未实现"结论，补充 ADS 章节 |
