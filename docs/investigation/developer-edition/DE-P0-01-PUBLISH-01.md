# DE-P0-01-PUBLISH-01：Doris 数据发布与查询链路只读预检

> **文档类型**：只读调查 / 发布预检记录（非权威，默认不加载）。不构成 ADR，不覆盖 `docs/architecture/` 与 `docs/development/` 中的权威设计。  
> **主题归属**：Developer Edition P0-01 Doris Writer → 正式发布 → Data Service Doris 查询。  
> **权威性**：记录。结论仅对下方核验基准与本轮只读窗口有效。  
> **维护责任**：一次性预检产物。代码、配置、CI 或 dev 数据变更后需重跑，不得把本文当作持续基线。  
> **准入说明**：长期价值为本 HEAD 对照真实 Task 的发布就绪证据、阻塞点与最小可验证执行方案。现有 `DE-P0-01-WORKER-01` 只证明 Writer 路径，不能替代发布预检。按任务要求只新增本文件，未改 `docs/README.md`。  
> **本轮明确未做**：未修改 Java / SQL / YAML / Compose / CI / Git；未启动或停止任何服务；未启动 Worker Runtime；未发送测试事件；未重复执行 Worker；未对 Doris 执行 INSERT/UPDATE/DELETE/DDL；未创建或修改 Write Intent / Manifest / Publication / Pointer / Contract / Query Definition。

关联：

- [DE-AUDIT-03](DE-AUDIT-03-business-and-production-gap-assessment.md)
- [DE-P0-01-VERIFY](DE-P0-01-VERIFY.md)
- [DE-P0-01-RESUME-01](DE-P0-01-RESUME-01.md)
- [DE-P0-01-WORKER-01](DE-P0-01-WORKER-01.md)

状态口径：

| 状态 | 用法 |
|---|---|
| PASS | 该环节的**实现与当前数据**已足以进入正式发布流程，或该环节本身已经完成 |
| BLOCKED | 缺少实现、缺少不可替代前置，或现有 API 无法在不绕过正式流程的前提下安全完成 |
| NOT RUN | 本轮按禁止事项未执行；不是能力否定 |

三个状态必须分开，不得混用：

| 状态 | 本轮事实 |
|---|---|
| Writer 已成功写入 Doris | **是**。`ods_order_poc` 对本 Claim 四元组恰好 1 行 |
| Write Intent 已创建 | **否**。`dataset_write_intent` 全表 0 行 |
| Write Intent 已完成验证 | **否**。无 Validation Run；验证是独立步骤，不是 Intent 创建 |

---

## 1. 执行前检查

| 项 | 实测 |
|---|---|
| 仓库 | `david606/data-platform` |
| 核验日期 | 2026-12-22 |
| 当前分支 | `feature/idea-developer-edition` |
| 当前 HEAD | `e72965097aa58bc3a554327460d939168eac8420` |
| HEAD 说明 | `docs(investigation): add DE-P0-01-WORKER-01 targeted worker execution evidence` |
| 远端跟踪 | `origin/feature/idea-developer-edition`，ahead 0 / behind 0 |
| 工作区（预检前） | 干净 |
| Worker Runtime | **未运行**。8088 无监听；无 `workerruntime.Application` 进程 |
| 本轮是否启动/停止服务 | 否 |
| 本轮是否提交 / 推送 | 否 |

### 1.1 报告与代码版本一致性

| 报告 | 记录 HEAD | 相对当前 HEAD |
|---|---|---|
| DE-AUDIT-03 | `1a0138bb078fae309eb6d4adc401a98dfb2f2f1a` | 之后仅 4 个 `docs(investigation)` 提交 |
| DE-P0-01-VERIFY | `e8b7b6bb4ed7ba542714785d6324bcad154644f8` | 仅文档 |
| DE-P0-01-RESUME-01 | `cd7f4a63096eb844e575a1e2d9a4b0ca85d370f2` | 仅文档 |
| DE-P0-01-WORKER-01 | `bcd1210c039f58da64660604fb48a2730902effb` | 仅文档 |

`git diff --name-only 1a0138bb HEAD -- '*.java' '*.sql' '*.yml' '*.yaml' '*.xml' 'deploy/' '.github/'` 为空。  
**Java / SQL / YAML / Compose / CI 与 DE-AUDIT-03 审计基准完全一致。** 四份报告的代码结论仍适用于本 HEAD；运行证据以本轮只读查询为准。

### 1.2 本轮仍在监听的服务（只读，未改）

Worker 已在 WORKER-01 结束时 SIGTERM。其余服务仍是 RESUME-01 之后的 PID：

| 服务 | PID | 端口 | readiness |
|---|---|---|---|
| platform-management | 36039 | 8083 | 200 |
| task-control | 36038 | 8087 | 200 |
| data-service | 36040 | 8089 | 200 |

PM 进程仍带 `PLATFORM_POC_BOOTSTRAP_ENABLED=true`、`PLATFORM_MANIFEST_REGISTRATION_ENABLED=true`、`PLATFORM_MANIFEST_ROOT=/Users/waynegao/.data-platform/dev`。Data Service 仍带 `PLATFORM_POC_BOOTSTRAP_ENABLED=true`。

---

## 2. 总评

**现有工程已经具备 Doris ODS 正式发布与 Doris 查询的实现。** 本 Task 的物理行、Accepted Result、本地 Manifest v2（`storageEngine=DORIS`）和 POC Contract 均已就绪。控制面 Write Intent / Manifest / Publication / Pointer 仍为 0，这是**尚未执行正式发布**，不是 Writer 失败。

真正需要单独审批的，不是“能不能发”，而是**把哪一个 Dataset 的 Published Pointer 从“未发布”推进到可查询**。

推荐隔离方案：**使用已有独立 Dataset `dataset.poc.ods-orders-v2`**，不新增代码，不改 `dataset.poc.ods-orders` 的 Pointer。  
禁止用 `deploy/poc/ods-publication-orchestrate.sh --execute` 代替手工步骤：该编排硬编码 `dataset.poc.ods-orders`。

```text
已完成（WORKER-01 + 本轮只读复核）
  Doris Writer → ods_order_poc 1 行（Claim 四元组）
  Worker Result SUCCEEDED + Outbox SENT
  Task Control Accepted Result SUCCEEDED
  本地 Manifest v2 storageEngine=DORIS

尚未执行（正式控制面）
  Write Intent OPEN
  Manifest OUTPUT_REGISTERED
  Validation PASSED → READY_TO_PUBLISH
  prepare-publication → PREPARED（仍不改 Pointer）
  POST .../publish → COMMITTED + Pointer CAS
  Data Service 按 Pointer 成员走 DorisOdsOrderPhysicalReader
  Doris SQL 按同一四元组对账
```

---

## 3. 环节判定表

| 环节 | 现状 | 代码证据 | 阻塞 | 下一步 |
|---|---|---|---|---|
| Doris Writer | **PASS** | `DorisOdsOrderWriter`、`DorisWorkerOutputWriterAdapter`、`OdsOrderOutputTypeWriter`；本轮 `DESC`/`SELECT` 复核 1 行 | 无。Doris 与 Worker Result / Outbox **不是**同一事务，但本 Task 三方当前一致 | 不得再 INSERT；发布只引用本行 |
| Dataset Contract | **PASS** | `OdsOrderPocReadModel` / `OdsOrderV2PocReadModel`；Registry 5 条 PUBLISHED；`schemaDigest` 与 Manifest 一致 | Contract **不能**表达 Storage Engine / Locator；逻辑主键不是物理 UNIQUE KEY。不阻止本行发布 | 绑定 `dataset.poc.ods-orders-v2`（推荐）或 `dataset.poc.ods-orders` |
| Write Intent | **PASS**（能力就绪，实例未建） | `WriteIntentController` `POST /internal/write-intents`；`WriteIntentService` | 当前 0 行。创建会 `initialize` 目标 Dataset 的 Pointer 行（rev=0，仍不可查询） | 用户确认 datasetId 后补建；Worker **不会**在执行时创建 Intent |
| Manifest | **PASS**（能力就绪，未登记） | `ManifestRegistrationController`；空 POST 400 来自 `manifestRef must not be blank`；新登记强制 `manifestVersion=2` | 必须先有 OPEN Intent；登记**不会**发布、**不会**改 Pointer | Intent 创建后提交 `localmanifest://.../manifest.json` + 文件 SHA-256 |
| Publication | **PASS**（能力就绪，未执行） | `DatasetPublicationPreparationController`；`DatasetPublicationService.publish` | 前置：Intent `READY_TO_PUBLISH` + Validation PASSED。`prepare` 只建 PREPARED 记录 | 先 prepare，再由用户单独确认后 publish |
| Published Pointer | **PASS**（仓库就绪，当前未发布） | `PublishedPointerRepository` CAS；`PublishedDatasetVersionResolver` 要求 COMMITTED+AVAILABLE | 全表 0 行。四个 POC Dataset 均 404 `DATASET_NOT_PUBLISHED`。**只有** `POST /internal/publications/{id}/publish` 会把新版本变成可查询版本 | 选独立 Dataset 做首次 publish；无回退 API |
| Data Service | **PASS**（能力就绪，查询 NOT RUN） | `QueryExecutionController`；`PhysicalReaderRegistry` 按 `(storageEngine, storageProfileId)` 精确路由；`DorisOdsOrderPhysicalReader` | 未发布不可查（已复核 404）。dev 同时启用 LOCAL_FILE，但路由不兜底 | 发布后必须断言成员 `storageEngine=DORIS`，并用 Doris SQL 对账 |

---

## 4. P0-01 Doris Writer 实际写入结果

审查对象（唯一）：

- `taskId=3476549eb5eb4b4798077dbbc37b310c`
- `attemptId=744d531999a04e2f97387709bc1260cf`
- `fencingToken=1`
- `claimGeneration=1`

### 4.1 `ods_order_poc` 实际表结构

本轮只读 `DESC` / `SHOW CREATE TABLE`，与 `deploy/compose/doris/ods_order_poc.sql` 及 `OdsOrderPocRow.SCHEMA` 一致：

| 列 | 类型 | Null | Key |
|---|---|---|---|
| task_id | varchar(128) | No | true（UNIQUE KEY） |
| attempt_id | varchar(128) | No | true |
| fencing_token | bigint | No | true |
| claim_generation | bigint | No | true |
| order_id | varchar(128) | No | false |
| input_ref | varchar(512) | No | false |
| input_version | varchar(256) | No | false |
| input_content_type | varchar(128) | No | false |
| raw_payload_sha256 | char(64) | No | false |

引擎：`ENGINE=OLAP`，`UNIQUE KEY(task_id, attempt_id, fencing_token, claim_generation)`，`DISTRIBUTED BY HASH(task_id) BUCKETS 1`，`enable_unique_key_merge_on_write=true`。

存储定位（Writer / Manifest / Reader 共用正式格式）：

```text
doris://data_platform_poc/ods_order_poc/{taskId}/{attemptId}/{fencingToken}/{claimGeneration}
```

本行 locator：

```text
doris://data_platform_poc/ods_order_poc/3476549eb5eb4b4798077dbbc37b310c/744d531999a04e2f97387709bc1260cf/1/1
```

白名单解析：`DorisPhysicalLocators` 只允许库 `data_platform_poc`、表 `poc_events` / `ods_order_poc` / `ods_payment_poc`。

### 4.2 本行完整字段

本轮 `SELECT`（恰好 1 行）：

| 字段 | 值 |
|---|---|
| task_id | `3476549eb5eb4b4798077dbbc37b310c` |
| attempt_id | `744d531999a04e2f97387709bc1260cf` |
| fencing_token | `1` |
| claim_generation | `1` |
| order_id | `DE-P0-01-RESUME-01-20261222T033219Z` |
| input_ref | `ingestion-record/74c03aac-b07b-4159-931f-f69e5c7434b0/raw-payload` |
| input_version | `1356b3acf936b0a782ece9dcd1488e54fa88e7a67505d7910b75db2128fa26a1` |
| input_content_type | `application/json` |
| raw_payload_sha256 | `1356b3acf936b0a782ece9dcd1488e54fa88e7a67505d7910b75db2128fa26a1` |

`taskId` / `attemptId` / `fencingToken` / `claimGeneration` **均已持久化**。  
全表行数：`ods_order_poc=1`（仅本 Task），`poc_events=0`，`ods_payment_poc=0`。无重复写入。

### 4.3 幂等、事务与失败处理

顺序固定在 `DorisWorkerOutputWriterAdapter.persistTypedOutput`：

1. 按 Claim 四元组读回；已存在且内容不同 → `OutputConflictException`。
2. `WorkerOutputRegistrationRepository.register`：**独立 REQUIRES_NEW 事务先提交** MySQL 不可变内容摘要。唯一键 `(task_id, attempt_id, fencing_token, claim_generation)`；同内容幂等，不同内容拒绝。
3. 仅当 Doris 尚无该身份时 `INSERT`；失败后仍读回，读到恰好一行且内容相等才算成功。
4. 再写本地 Manifest v2。

Doris UNIQUE KEY + Merge-on-Write 下，相同四元组的再次 INSERT 是 upsert，不是 SQL 唯一键冲突。真正的幂等边界是 **MySQL 登记 + 读回确认**，不是 Doris 约束单独保证。

`jdbc.update` 返回行数**不被**当作成功证据（`DorisOdsOrderWriter` 注释原文）。

### 4.4 Worker Result、Outbox SENT 与 Doris 的一致性边界

本轮只读复核：

| 存储 | 事实 |
|---|---|
| `worker_output_registration` | 1 行，四元组匹配，`content_sha256=20699d825527680e28d21c03baf2db037580305004d78e0caf6dea145080dbe8` |
| `worker_execution_result` | 1 行，`outcome=SUCCEEDED`，`event_id=90ca53a6-fedb-49ac-827d-91c500bc0551` |
| `worker_event_outbox` | 同 event，`task.execution.succeeded`，`SENT` |
| Task Control `task_accepted_execution_result` | `SUCCEEDED`，同一 `outputManifestRef` / `resultDigest` |
| 本地 Manifest | 存在，v2，`storageEngine=DORIS` |
| Doris | 同一四元组 1 行 |

**边界（不是本 Task 的当前矛盾）：**

- 三者**没有**分布式事务。
- 成功路径是：MySQL 登记提交 → Doris INSERT+读回 → Manifest → 然后才报 SUCCEEDED → Outbox SENT → Task Control ACCEPTED。
- 因此：**Accepted Result SUCCEEDED 表示当时 persist 已成功**；不能反过来说 Outbox SENT 会原子保证 Doris 永远存在。
- 本 Task 当前三方一致，可以作为正式登记输入。

---

## 5. P0-02 Dataset Contract

POC Bootstrap 后 Registry 实有 **4 个 Dataset、5 条 Contract**（与 RESUME-01 一致，本轮只读复核 digest 相同）：

| datasetId | contractId | version | schemaVersion | status | digest |
|---|---|---|---|---|---|
| dataset.poc.orders | poc.worker-output | v1 | worker-output-v1 | PUBLISHED | `6be4120a…dc88` |
| dataset.poc.orders | poc.worker-output | v2 | worker-output-v2 | PUBLISHED | `8f99d8ef…2006` |
| dataset.poc.ods-orders | poc.ods-order | v1 | ods-order-poc-v1 | PUBLISHED | `80208bd6d597361b59c766e734ca33974d62e7284673b76cd45e6fc2e3b3c112` |
| dataset.poc.ods-orders-v2 | poc.ods-order-v2 | v1 | ods-order-poc-v2 | PUBLISHED | `53b918decf1cc697b49caaec789b59efd99e1ae52cd0d02192a6866337353c48` |
| dataset.poc.ods-payments | poc.ods-payment | v1 | ods-payment-poc-v1 | PUBLISHED | `81f6946b…fb6847` |

`ods_order_poc` **已经有对应 Contract**：`dataset.poc.ods-orders` 与 `dataset.poc.ods-orders-v2`。二者 `physicalMapping.physicalObjectName=ods_order_poc`，`schemaDigest=063363bd6ddd9b3552f4b3433228717c6c761c6e833a94bbc260486f37b5f63a`，与本行 Manifest 的 `schemaDigest` **完全相同**。

### 5.1 `dataset.poc.orders` v1 / v2 差异

这是 **Worker Output / `worker-output.json`** 路径，不是 `ods_order_poc`。

- v1：`worker-output-v1`，模拟输出原文契约。
- v2：`worker-output-v2`，要求 JSON object + `rows` 数组；Query `orders.search` v3 绑定 v2。
- 物理对象名 `worker-output.json`，不是 Doris ODS 表。

**不得**把本行登记到 `dataset.poc.orders`。

### 5.2 ODS v1 / v2 差异

| 项 | dataset.poc.ods-orders | dataset.poc.ods-orders-v2 |
|---|---|---|
| contractId | poc.ods-order | poc.ods-order-v2 |
| schemaVersion | ods-order-poc-v1 | ods-order-poc-v2 |
| 物理表 / schemaDigest | 相同，都是 `ods_order_poc` | 相同 |
| 逻辑字段 | 仅 `field.order-id` → `order_id` STRING NOT NULL | 相同 |
| filterOperators | 空集 | `{EQUALS}` |
| Query | `ods-orders.search` v1/v2（无过滤） | `ods-orders-v2.search` v1（`orderId` + `order-id-equals`） |
| Pointer | **独立** | **独立** |

v2 存在的原因写在 `OdsOrderV2PocReadModel`：给 order_id 增加 EQUALS 会改 Contract Digest，不能原地升级已 pin digest 的 Dataset。

### 5.3 本行是否满足 Contract

满足发布/读取所需的最小投影：

- `order_id` 非空，长度 38，类型可映射 STRING / VARCHAR(128)。
- 物理 schemaDigest 与 Contract 绑定一致。
- 行数 1，与 Manifest `rowCount=1` 一致。

精确差异（按设计存在，不是表损坏）：

| Contract 表达 | 物理表 |
|---|---|
| 只投影 `order_id` | 另有 8 列（Claim 四元组 + input_* + digest） |
| 无 uniqueKeys / 主键声明（ADR-0008 未落地） | UNIQUE KEY 是 Claim 四元组，**不是** `order_id` |
| `PhysicalMapping` 无 storageEngine / locator | 引擎与 locator 只存在于 Manifest member |
| 不声明 UNIQUE KEY Merge-on-Write | 表属性 `enable_unique_key_merge_on_write=true` |

结论：Contract **能绑定**这张表的 schema digest，**不能**单独表达 “DORIS + locator”。那是 Manifest 的职责。不需要为了发布去改 Contract。

---

## 6. P0-03 Write Intent

### 6.1 API

`POST /internal/write-intents`（`WriteIntentController`）。不在 Gateway 白名单。

请求体（`CreateWriteIntentRequest`）必填：

`datasetId, taskId, attemptId, fencingToken>0, eventId, callerScope, idempotencyKey(≤128), pipelineId, pipelineVersion, inputManifestRef, inputManifestDigest(64 hex), contractId, contractVersion, outputSchemaVersion, contractDigest(小写 64 hex), actorId`

空白字段 → 400 `INVALID_WRITE_INTENT`（`{name} must not be blank`）。

### 6.2 创建语义

`WriteIntentService.create`：

1. 幂等键 `(caller_scope, idempotency_key)` 先查；同摘要返回原 Intent，不同摘要 409 `WRITE_INTENT_CONFLICT`。
2. `contractRegistry.resolveForBinding`：Contract 必须已 PUBLISHED 且 digest 精确匹配。
3. **事务外**向 Task Control 查 Accepted Result；必须四元组 + eventId 命中，且 `outcome=SUCCEEDED`，且带 `outputManifestRef` / `resultDigest`。
4. 本地事务：`pointerRepository.initialize(datasetId)` → 锁 Pointer → `INSERT dataset_write_intent` `status=OPEN`。
5. **调用方不能提交 Worker 输出引用**；`worker_output_manifest_ref` 只从 Accepted Result 写入。

唯一约束：`(dataset_id, task_id, attempt_id)`、`(caller_scope, idempotency_key)`。同一 Task/Attempt 对同一 Dataset 不能换幂等键再开第二个 Intent；**可以对另一个 datasetId 再开**（因此必须只选一个目标 Dataset）。

### 6.3 状态机（与 Writer 无关）

```text
OPEN
  → OUTPUT_REGISTERED     Manifest 登记
  → VALIDATING            Validation 开始
  → READY_TO_PUBLISH      Validation PASSED
  → PUBLISHING            prepare-publication
  → PUBLISHED             publish 提交 Pointer
旁路：
  Validation FAILED  → REJECTED
  Validation 不确定  → 停在 OUTPUT_REGISTERED
  Pointer 预期失效   → CONFLICTED
```

创建接口**只产生 OPEN**。OPEN ≠ 已验证。

### 6.4 与 Task / Attempt / Worker Result / Outbox 的关联

必须绑定 Task Control **Accepted Result**，不是 Worker 表、不是 Outbox。本 Task 已具备：

```json
{
  "taskId": "3476549eb5eb4b4798077dbbc37b310c",
  "attemptId": "744d531999a04e2f97387709bc1260cf",
  "fencingToken": 1,
  "eventId": "90ca53a6-fedb-49ac-827d-91c500bc0551",
  "outcome": "SUCCEEDED",
  "outputManifestRef": "localmanifest://3476549eb5eb4b4798077dbbc37b310c/744d531999a04e2f97387709bc1260cf/1/1/manifest.json",
  "resultDigest": "6f6e9ed067db72b4da0b6448fe1bbf042989b7ebdf53853fd5826590e4d9fed5"
}
```

Pipeline / 输入（`task_execution_context_snapshot`）：

- `pipelineId=203cdb3f-0a84-430a-9973-c227736524e2`
- `pipelineVersion=v1`
- `input_refs_json=[{"ref":"ingestion-record/74c03aac-b07b-4159-931f-f69e5c7434b0/raw-payload","version":"1356b3acf936b0a782ece9dcd1488e54fa88e7a67505d7910b75db2128fa26a1"}]`

### 6.5 Writer 是否必须在执行时创建 Intent？事后补建？

| 问题 | 答案 |
|---|---|
| Writer 执行时是否创建 Write Intent？ | **否**。Executor / Writer 不调用 PM。 |
| 是否允许执行结束后补建？ | **是**。这是正式路径（CI 与 `business-extension-guide.md` §4）。 |
| 是否支持已有 Doris 写入结果的正式登记？ | **是**。条件是 Accepted Result SUCCEEDED + 受控 Manifest 引用仍然可读。本 Task 满足。 |

VERIFY 对虚构身份 `POST /internal/write-intents` 曾返回 500：那是错误映射问题（P2），不是本 Task 缺 Accepted Result。本轮未重放该探测。

副作用：首次为某 `datasetId` 创建 Intent 时会插入 `dataset_published_pointer`（rev=0，version/publication 为空）。`PublishedDatasetVersionResolver` 对 rev=0 或空 version 仍返回 404 `DATASET_NOT_PUBLISHED`。**不可查询，但已经是控制面写入。**

---

## 7. P0-04 Manifest Registration

### 7.1 API 与空 POST 400 的真实条件

`POST /internal/write-intents/{writeIntentId}/manifest`  
装配条件：`platform.publication.manifest-registration.enabled=true`（当前 PM 已开）。未装配时是 Spring 404，不是本错误码。

请求体只有 3 个字段：`manifestRef`, `manifestDigest`, `actorId`。**禁止**客户端提交成员明细。

RESUME-01 对不存在的 Intent 发空 POST，得到 400 `INVALID_MANIFEST_REGISTRATION`，`manifestRef must not be blank`。本轮按禁止事项未重放。代码路径：

`ManifestRegistrationController` → `IllegalArgumentException` → 400 `INVALID_MANIFEST_REGISTRATION`。

`ManifestRegistrationService.validate` 在**任何远程调用和 Intent 查询之前**执行：

1. `writeIntentId` / `manifestRef` / `actorId` 非空。
2. 长度：id≤64、ref≤512、actor≤64，且必须是 ASCII。
3. `manifestDigest` 必须匹配 `[0-9a-fA-F]{64}`。

空 `{}` 在 Intent 是否存在之前就会因 `manifestRef == null` 失败。这**不能**解释为“Manifest 功能不可用”；相反，它证明 Bean 已装配。

### 7.2 通过校验之后的真实规则

1. Intent 必须存在，且状态为 `OPEN` 或已是 `OUTPUT_REGISTERED`（后者仅允许完全相同内容重试）。
2. 请求 `manifestRef` **必须等于** Intent 固定的 `worker_output_manifest_ref`（来自 Accepted Result）。
3. 再查 Task Control：SUCCEEDED、身份、输出引用、resultDigest 必须仍匹配。
4. Resolver 只接受 `localmanifest://`（`LocalFileOutputManifestStore`），根目录 `PLATFORM_MANIFEST_ROOT`。当前为 `/Users/waynegao/.data-platform/dev`，文件存在。
5. digest 对 **Resolver 返回的原始 bytes** 计算，不重序列化 JSON。
6. Parser：新登记 **必须** `manifestVersion=2`（显式 `storageEngine` + `storageProfileId`）；locator 必须属于本 Attempt。`doris://` 走 `DorisPhysicalLocators`，`localobject://` 走本地规则。
7. 本地事务同时写入 `dataset_output_manifest` + 全部 `dataset_manifest_object` + Intent `OPEN→OUTPUT_REGISTERED`。失败回滚，不留部分成员。
8. **不**跑 Validation，**不**创建 Publication / Dataset Version，**不**修改 Pointer，**不**访问 Doris。

### 7.3 本 Task 的 Manifest 文件

路径：`/Users/waynegao/.data-platform/dev/3476549eb5eb4b4798077dbbc37b310c/744d531999a04e2f97387709bc1260cf/1/1/manifest.json`  
文件 SHA-256（登记必须用这个，**不是** Accepted Result 的 `resultDigest`）：

`495fdcd57a4b2357279ca21b03f2d94d702d0c0034cb517991138e96d9e159a0`

要点：`manifestVersion=2`，`storageEngine=DORIS`，`storageProfileId=doris-ods-order-poc-v1`，`logicalObjectId=ods-order-poc`，`rowCount=1`，`byteSize=346`，locator 即第 4 节格式。

---

## 8. P0-05 Dataset Publication 与 Pointer（最高风险）

控制面计数（本轮只读，全为 0）：

`dataset_write_intent=0`，`dataset_output_manifest=0`，`dataset_publication=0`，`dataset_version=0`，`dataset_published_pointer=0`，`dataset_validation_run=0`。

四个 POC Dataset 的 `GET /internal/datasets/{id}/published-version` 均为 404 `DATASET_NOT_PUBLISHED`。

### 8.1 哪个 API 改什么

| API | 写什么 | 是否改变 Published Pointer | 是否成为可查询版本 |
|---|---|---|---|
| `POST /internal/write-intents` | Intent OPEN；可能 **INSERT** pointer 行 rev=0 | 插入空 Pointer 行，**不指向版本** | 否（resolver 视 rev=0 为未发布） |
| `POST .../manifest` | Manifest + Intent OUTPUT_REGISTERED | 否 | 否 |
| `POST .../validation` | Validation Run；PASSED 则 Intent READY_TO_PUBLISH | 否 | 否 |
| `POST .../prepare-publication` | Dataset Version PREPARED + Publication PREPARED；Intent PUBLISHING | **否** | 否 |
| **`POST /internal/publications/{publicationId}/publish`** | Publication COMMITTED；Version AVAILABLE；Intent PUBLISHED；**Pointer CAS** | **是** | **是** |
| `GET .../published-version` | 只读 | 否 | 否 |
| `GET .../publications/{id}` 与 `/reconciliation` | 只读 | 否 | 否 |

没有 `rollback` / `restore` / `unpublish` 的 Java API（`platform-management/src/main/java` 无匹配）。架构稿中的 rollback 路径**未实现**。

### 8.2 Publication 事务与前置

`prepare`（`DatasetPublicationPreparationService`）：

- 只接受 `READY_TO_PUBLISH`。
- 再核验 selected Validation：COMPLETED + PASSED，Manifest digest / 成员数一致。
- Pointer 必须仍等于 Intent 创建时的 `expected_pointer_revision` / `expected_dataset_version_id`；否则 Intent → CONFLICTED，**不创建** Publication。
- 同一事务插入 Version + Publication（PREPARED）并推进 Intent → PUBLISHING。
- publicationId / versionId 由 writeIntentId 确定性派生，重试收敛到同一身份。

`publish`（`DatasetPublicationService.publishInTransaction`）：

- 锁顺序：Pointer → Intent → Publication → Dataset Version。
- 必须是 PREPARED 的 PUBLISH；Intent 必须 PUBLISHING。
- 再次核验 Validation PASSED 与 Manifest。
- `PublishedPointerRepository.compareAndSet(datasetId, expectedRevision, versionId, publicationId)`：仅当 revision 匹配时 `pointer_revision+1` 并写入 current version/publication。
- 同一事务把 Version→AVAILABLE、Publication→COMMITTED、Intent→PUBLISHED。
- 冲突：发布事务回滚，再用独立事务把 Publication/Intent 标 CONFLICTED；HTTP 409 `POINTER_REVISION_CONFLICT`。**禁止**用冲突诊断值自动覆盖 Pointer。
- 重复提交同一 publicationId：若已 COMMITTED，幂等返回原结果。

首次发布与后续发布：代码路径相同。当前 Pointer 不存在/rev=0 且 current version 为空，属于**该 Dataset 的第一次正式发布**。后续发布必须在 Intent 创建时拍下的 revision 上 CAS；并发会 CONFLICTED，没有自动重试。

### 8.3 独立 Dataset 与共享 Pointer

| datasetId | 能否隔离本测试 | 首次 publish 的影响 |
|---|---|---|
| **dataset.poc.ods-orders-v2** | **能**。已有独立 Contract + Query；Pointer 目前不存在 | 只推进 **v2** Pointer。`dataset.poc.ods-orders` 仍 404 |
| dataset.poc.ods-orders | 能发，但是共享 POC Dataset | 该 Dataset 从“未发布”变为全局可查询，查询到本 1 行 Manifest 成员 |
| dataset.poc.orders | **不能**。Worker Output 契约，物理对象不是 `ods_order_poc` | 会走错误存储语义 |
| dataset.poc.ods-payments | **不能**。支付表/契约 | 校验会失败 |
| 全新 datasetId | **现有 API 不能创建**。唯一入口是 `BusinessDatasetDefinition` SPI + Bootstrap，需要改 Java 并重启 | — |

Data Service **不会** `SELECT * FROM ods_order_poc`。它只读 Published Snapshot 里 Manifest 成员的 locator。因此即使用共享 `ods-orders` 发布，查询面也是这一行 Claim，不是整表扫描。风险是 **Pointer 被占用**：别人再查该 Dataset 会看到本测试版本，且无法 API 回退。

`OdsPublicationOrchestrator` / `ods-publication-orchestrate.sh` 硬编码 `OdsOrderPocReadModel.DATASET_ID`（`dataset.poc.ods-orders`）。隔离方案**不要**走该脚本的 `--execute`。

---

## 9. P0-06 Data Service Doris Query

### 9.1 入口与解析路径

1. `POST /internal/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute`（内部，无 API Key）。  
   Gateway：`POST /api/datasets/*/queries/*/versions/*/execute`（需 `X-Api-Key`）。
2. `QueryExecutionService`：先 `PublishedDatasetReadResolutionService` → PM `GET /internal/datasets/{id}/published-version`。未发布 404 `DATASET_NOT_PUBLISHED`（本轮已复核）。
3. 用 Snapshot 上的完整 Contract Identity 精确取 Contract，校验 Manifest 成员与逻辑对象 / schemaDigest。
4. `QueryDefinitionResolver` 取 Data Service 已登记 Query（本轮 `ods-orders-v2.search` v1 PUBLISHED）。
5. `QueryPlanner` 把 Snapshot **成员原样**拷入计划，包括 `storageEngine` / `storageProfileId` / locator。调用方不能传物理标识或 SQL。
6. `PhysicalReaderRegistry.resolve`：计划内所有成员必须是同一 `(storageEngine, storageProfileId)`；未登记路由直接失败，**没有默认 Reader，没有 LOCAL_FILE 兜底**。

### 9.2 LOCAL_FILE 与 DORIS 同时启用时的选择规则

dev profile（`services/data-service/src/main/resources/application-dev.yml`）同时登记：

- `LOCAL_FILE` / `local-worker-output-v1`
- `DORIS` / `doris-poc-events-v1`
- `DORIS` / `doris-ods-order-poc-v1`
- `DORIS` / `doris-ods-payment-poc-v1`

选择键是 Manifest 成员，不是“哪个 Bean 碰巧在”。本行 Manifest 是 `DORIS` + `doris-ods-order-poc-v1` → `DorisOdsOrderPhysicalReader`。只有成员被登记成 LOCAL_FILE 才会走 `LocalFilePhysicalReader`。

误选风险：把 Worker Output LOCAL_FILE Manifest 发到错误 Dataset。本方案用 ODS Manifest v2 + Validation 规则集 **1**（`PhysicalOutputIntegrityValidationRule` 调 `DorisPhysicalOutputVerifier.verify`，会真实 `SELECT ods_order_poc`）。规则集 **2** 是 Worker Output v2，对 `ods_order_poc` locator 返回 `WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED`，**不能**用于本行。

### 9.3 Doris Reader SQL

`DorisOdsOrderPhysicalReader`：

- `DESC data_platform_poc.ods_order_poc`，列结构必须与代码 EXPECTED_SCHEMA 一致。
- `SELECT ... FROM data_platform_poc.ods_order_poc WHERE task_id=? AND attempt_id=? AND fencing_token=? AND claim_generation=? LIMIT 2`
- 0 行 / >1 行 / digest、rowCount、byteSize 与 Manifest 不符 → Reader 契约失败，不会返回“看起来成功”的空页冒充 Doris。
- 读到行后复用 `MockPhysicalReader` 做过滤分页。这是查询语义复用，**不是**存储引擎。对账时仍必须看成员 `storageEngine=DORIS` 和 Doris `SELECT`。

### 9.4 权限、审计、错误

- 内部执行入口无 API Key、无查询审计表。
- 对外查询走 Gateway 认证；本轮仍无明文 Key，内部 8089 可作为验证入口（与 CI 后半段相同）。
- 超时：`QueryExecutionTimeoutException` → 504 `QUERY_EXECUTION_TIMEOUT`。注释写明这不证明底层 JDBC 已取消。
- 无查询级 ACL。

### 9.5 对账方法（发布后执行，本轮未跑）

1. `GET /internal/datasets/{datasetId}/published-version`：`pointerRevision>=1`，`memberCount=1`，成员 `storageEngine=DORIS`，`storageProfileId=doris-ods-order-poc-v1`，locator 为本四元组。
2. Data Service execute：`rows[0]."field.order-id" == DE-P0-01-RESUME-01-20261222T033219Z`。
3. 只读 Doris：

```sql
SELECT order_id, task_id, attempt_id, fencing_token, claim_generation
FROM data_platform_poc.ods_order_poc
WHERE task_id='3476549eb5eb4b4798077dbbc37b310c'
  AND attempt_id='744d531999a04e2f97387709bc1260cf'
  AND fencing_token=1
  AND claim_generation=1;
```

三者必须一致。禁止只凭查询 JSON 判过。

---

## 10. P0-07 最小可行发布方案

**不需要新增代码。** 优先用已有独立 Dataset `dataset.poc.ods-orders-v2`。本 Doris 行可以正式登记；Write Intent 通过 Accepted Result 关联，不需要 Worker 再跑。

### 10.1 每一步（全部为内部 API）

以下请求是预检设计，**本轮未发送**。

**目标 Dataset（推荐）：** `dataset.poc.ods-orders-v2`  
**改变共享 `dataset.poc.ods-orders` Pointer？** 否。  
**改变 v2 Pointer？** 仅第 5 步。

#### 0. 只读确认（可随时重复）

```bash
curl -sS "http://127.0.0.1:8087/internal/tasks/3476549eb5eb4b4798077dbbc37b310c/attempts/744d531999a04e2f97387709bc1260cf/accepted-result?fencingToken=1&eventId=90ca53a6-fedb-49ac-827d-91c500bc0551"
curl -sS "http://127.0.0.1:8083/internal/datasets/dataset.poc.ods-orders-v2/published-version"
# 期望 404 DATASET_NOT_PUBLISHED
```

#### 1. 创建 Write Intent（需用户确认：会插入 v2 的空 Pointer 行）

预期：`status=OPEN`。不改可查询版本。

```json
{
  "datasetId": "dataset.poc.ods-orders-v2",
  "taskId": "3476549eb5eb4b4798077dbbc37b310c",
  "attemptId": "744d531999a04e2f97387709bc1260cf",
  "fencingToken": 1,
  "eventId": "90ca53a6-fedb-49ac-827d-91c500bc0551",
  "callerScope": "dep0publish",
  "idempotencyKey": "dep0publish-intent-3476549eb5eb4b4798077dbbc37b310c",
  "pipelineId": "203cdb3f-0a84-430a-9973-c227736524e2",
  "pipelineVersion": "v1",
  "inputManifestRef": "ingestion-record/74c03aac-b07b-4159-931f-f69e5c7434b0/raw-payload",
  "inputManifestDigest": "1356b3acf936b0a782ece9dcd1488e54fa88e7a67505d7910b75db2128fa26a1",
  "contractId": "poc.ods-order-v2",
  "contractVersion": "v1",
  "outputSchemaVersion": "ods-order-poc-v2",
  "contractDigest": "53b918decf1cc697b49caaec789b59efd99e1ae52cd0d02192a6866337353c48",
  "actorId": "dep0publish"
}
```

```bash
curl -sS -X POST http://127.0.0.1:8083/internal/write-intents \
  -H 'Content-Type: application/json' -d @write-intent.json
```

#### 2. 登记 Manifest（需确认：写控制面，不改 Pointer）

预期：`status=OUTPUT_REGISTERED`，`memberCount=1`。

```json
{
  "manifestRef": "localmanifest://3476549eb5eb4b4798077dbbc37b310c/744d531999a04e2f97387709bc1260cf/1/1/manifest.json",
  "manifestDigest": "495fdcd57a4b2357279ca21b03f2d94d702d0c0034cb517991138e96d9e159a0",
  "actorId": "dep0publish"
}
```

```bash
curl -sS -X POST "http://127.0.0.1:8083/internal/write-intents/{writeIntentId}/manifest" \
  -H 'Content-Type: application/json' -d @manifest.json
```

#### 3. Validation（需确认：对 Doris **只读** SELECT）

必须 `ruleSetVersion=1`。预期：`result=PASSED`，`intentState=READY_TO_PUBLISH`。

```json
{
  "actorId": "dep0publish",
  "correlationId": "dep0publish-validation-3476549eb5eb4b4798077dbbc37b310c",
  "ruleSetVersion": "1"
}
```

```bash
curl -sS -X POST "http://127.0.0.1:8083/internal/write-intents/{writeIntentId}/validation" \
  -H 'Content-Type: application/json' -d @validation.json
```

#### 4. prepare-publication（需确认：创建 PREPARED 记录，**不**切换 Pointer）

```json
{ "actorId": "dep0publish" }
```

```bash
curl -sS -X POST "http://127.0.0.1:8083/internal/write-intents/{writeIntentId}/prepare-publication" \
  -H 'Content-Type: application/json' -d '{"actorId":"dep0publish"}'
```

预期：`status=PREPARED`，返回 `publicationId`、`datasetVersionId`。  
此时 `GET published-version` 仍应 404。

#### 5. publish（**必须单独确认**：唯一会让新版本成为正式可查询版本的调用）

```bash
curl -sS -X POST "http://127.0.0.1:8083/internal/publications/{publicationId}/publish"
```

预期：`pointerRevision=1`。随后：

```bash
curl -sS "http://127.0.0.1:8083/internal/datasets/dataset.poc.ods-orders-v2/published-version"
```

同时确认：

```bash
curl -sS "http://127.0.0.1:8083/internal/datasets/dataset.poc.ods-orders/published-version"
# 仍须 404
```

#### 6. Data Service 查询 + Doris 对账

```json
{
  "parameterValues": { "orderId": "DE-P0-01-RESUME-01-20261222T033219Z" },
  "filterTemplateIds": ["order-id-equals"],
  "sortTemplateIds": [],
  "pageNumber": 1,
  "pageSize": 10
}
```

```bash
curl -sS -X POST \
  "http://127.0.0.1:8089/internal/datasets/dataset.poc.ods-orders-v2/queries/ods-orders-v2.search/versions/v1/execute" \
  -H 'Content-Type: application/json' -d @query.json
```

期望：`totalRows=1` 且 `field.order-id` 等于上表 order_id；Published Snapshot 成员 `storageEngine=DORIS`；Doris `SELECT` 同四元组同 `order_id`。

### 10.2 若坚持发 `dataset.poc.ods-orders`

把第 1 步换成：

- `datasetId=dataset.poc.ods-orders`
- `contractId=poc.ods-order`
- `outputSchemaVersion=ods-order-poc-v1`
- `contractDigest=80208bd6d597361b59c766e734ca33974d62e7284673b76cd45e6fc2e3b3c112`

查询改为 `ods-orders.search` v2（无过滤，`parameterValues` 空对象）。  
**这会占用共享 Dataset 的第一次 Pointer。** 无 API 回退。必须用户明确接受。

### 10.3 若要求品牌新的隔离 datasetId

现有 REST **不能**安全创建。最小开发项：

1. 新增 `BusinessDatasetDefinition` + Read Model + SPI 一行。
2. 重启 PM / Data Service（`PLATFORM_POC_BOOTSTRAP_ENABLED=true`）登记契约与 Query。
3. 再走第 1–6 步。

这不是绕过发布流程，而是扩展目录。本预检**不实施**。没有该开发时，用 `dataset.poc.ods-orders-v2` 已经足够隔离 Pointer。

---

## 11. 需要用户单独审批的操作清单

按风险从低到高。本轮全部未执行。

| # | 操作 | 是否改共享 `dataset.poc.ods-orders` | 是否改可查询版本 | 审批点 |
|---|---|---|---|---|
| A | 选定目标 Dataset = `dataset.poc.ods-orders-v2`（推荐）或共享 `ods-orders` | 仅后者 | 否 | 必须先选 |
| B | `POST /internal/write-intents` | 否（若选 v2） | 否 | 会插入该 Dataset 空 Pointer 行 |
| C | `POST .../manifest` | 否 | 否 | 写控制面 |
| D | `POST .../validation` | 否 | 否 | Doris 只读 SELECT |
| E | `POST .../prepare-publication` | 否 | 否 | 创建 PREPARED Publication |
| F | **`POST .../publications/{id}/publish`** | 否（若选 v2） | **是** | **最高风险；无回退 API** |
| G | Data Service execute + Doris SELECT 对账 | 否 | 否 | 只读 |

明确不要批的操作：启动 Worker、重复跑本 Task、Doris 写、改 Contract、用编排脚本 `--execute` 打到 `dataset.poc.ods-orders`、把本行发到 `dataset.poc.orders`、Validation 使用 `ruleSetVersion=2`。

---

## 12. 最终问答

1. **完整发布链路是否已实现？** 是。控制面 API、状态机、Pointer CAS、Doris Reader 路由均在代码中，且本环境开关已打开。尚未对该 Task **执行**发布。
2. **本次 Doris 记录能否正式发布？** 能。Accepted Result、Manifest v2、Contract、物理行一致。
3. **最小化步骤？** 见 §10.1（v2 Dataset，6 个内部 API + 对账）。
4. **是否需要新增代码？** 否（使用 `dataset.poc.ods-orders-v2`）。只有在拒绝使用全部现有 POC Dataset 时才需要 SPI。
5. **独立 Dataset 隔离？** 有：`dataset.poc.ods-orders-v2`。不能通过现有 API 再造一个全新 ID。
6. **共享 Pointer 影响？** 发 v2：不影响 `dataset.poc.ods-orders` / `orders` / `ods-payments`。发 `ods-orders`：该共享 Dataset 第一次成为可查询，且无法 API 回退。物理表仍只有本 1 行，查询也只读 Manifest locator，不是整表。
7. **最终 Doris 查询验证？** Snapshot `storageEngine=DORIS` + Data Service 行 + 第 9.5 节 SQL。三者缺一不可。
8. **用户审批清单？** 见 §11，尤其 F。
9. **尚未执行 / 尚未验证？** Write Intent、Manifest 登记、Validation、prepare、publish、Pointer CAS、Data Service 查询、Gateway API Key 查询、Heartbeat 续租、并发 Worker、生产环境、版本回退。

---

## 13. 本轮未改变的环境事实

- 未启动/停止服务，8088 仍无监听。
- Doris 仅 `DESC` / `SHOW CREATE TABLE` / `SELECT`；行数仍为 1。
- PM 控制面发布相关表仍为 0。
- Git 在写入本文件前干净；本文件为新增调查记录。

**停止点：只提交本报告，不自动开始发布。**
