# DE-P0-01-PUBLISH-02：独立 Dataset 发布准备

> **文档类型**：运行执行记录（非权威，默认不加载）。不构成 ADR，不覆盖 `docs/architecture/` 与 `docs/development/` 中的权威设计。  
> **主题归属**：Developer Edition P0-01 独立 Dataset 正式发布前控制面准备。  
> **权威性**：记录。结论仅对本 HEAD 与本轮控制面写入窗口有效。  
> **维护责任**：一次性执行产物。代码、配置、CI 或控制面数据变更后需重跑，不得把本文当作持续基线。  
> **准入说明**：长期价值为本 HEAD 对照真实 Task / Doris 行的 Write Intent → Validation → Manifest → Publication Prepare 证据。现有 `DE-P0-01-PUBLISH-01` 只证明发布就绪，不能替代本轮正式 API 执行。按任务要求只新增本文件，未改 `docs/README.md`。  
> **本轮明确未做**：未修改 Java / SQL / YAML / Compose / CI；未启动 Worker Runtime；未重复执行 Worker；未对 Doris 执行 INSERT/UPDATE/DELETE/DDL；未调用 `POST /internal/publications/{publicationId}/publish`；未更新 Published Pointer；未发布共享 Dataset；未修改 Dataset Contract / Query Definition；未执行 Data Service 正式查询；未使用 `ods-publication-orchestrate.sh --execute`；未绕过 Service 直接写库；未自动提交 Git。

关联：

- [DE-P0-01-PUBLISH-01](DE-P0-01-PUBLISH-01.md)
- [DE-P0-01-WORKER-01](DE-P0-01-WORKER-01.md)
- [DE-P0-01-RESUME-01](DE-P0-01-RESUME-01.md)

状态口径：

| 状态 | 用法 |
|---|---|
| PASS | 本轮控制面准备已完成，且 Published Pointer 仍未成为可查询版本 |
| BLOCKED | 缺少不可替代前置，或现有 API 无法在不绕过正式流程的前提下安全完成 |
| FAIL | 数据身份不一致、记录状态异常，或本轮操作破坏了隔离约束 |

**PASS 仅表示发布准备完成，不代表数据集已经正式发布。**

---

## 1. 最终结论

**PASS。**

目标 Dataset `dataset.poc.ods-orders-v2` 已完成：

`Write Intent OPEN` → `Manifest OUTPUT_REGISTERED` → `Validation PASSED / READY_TO_PUBLISH` → `Publication PREPARED`

Published Pointer **未被创建为可查询版本**。`GET /internal/datasets/{id}/published-version` 对 v2 与共享 Dataset 仍返回 404 `DATASET_NOT_PUBLISHED`。共享 Dataset `dataset.poc.ods-orders` 的 Write Intent / Publication / Pointer 行数仍为 0。Worker Runtime 未运行。未进入 Publish 阶段。

---

## 2. Git 基线

| 项 | 实测 |
|---|---|
| 仓库 | `david606/data-platform` |
| 核验日期 | 2026-12-22 |
| 当前分支 | `feature/idea-developer-edition` |
| 当前 HEAD | `a283e1e2e56d1ef54ce2eb20a4c0c594cac228b0` |
| HEAD 说明 | `docs(investigation): add DE-P0-01-PUBLISH-01 Doris publication precheck` |
| 基线要求 | 不低于 `a283e1e` |
| 实测 | HEAD **等于** `a283e1e`；`git merge-base --is-ancestor a283e1e HEAD` 成立 |
| 远端跟踪 | `origin/feature/idea-developer-edition`，ahead 0 / behind 0 |
| 工作区（执行前） | 干净 |
| 本轮是否修改正式代码或配置 | 否 |
| 本轮是否提交 / 推送 | 否 |

`git diff --name-only a283e1e HEAD -- '*.java' '*.sql' '*.yml' '*.yaml' '*.xml' 'deploy/' '.github/'` 为空。  
**Java / SQL / YAML / Compose / CI 与 PUBLISH-01 预检时的代码基线一致。**

---

## 3. 执行前检查

| # | 检查项 | 实测 | 判定 |
|---|---|---|---|
| 1 | 仓库分支 / HEAD / 工作区 | 见第 2 节 | 通过 |
| 2 | 分支 `feature/idea-developer-edition` | 是 | 通过 |
| 3 | 基线不低于 `a283e1e` | HEAD = `a283e1e` | 通过 |
| 4 | 读取 `DE-P0-01-PUBLISH-01.md` | 已读；本轮按其中 §10.1 独立 Dataset 方案执行到 Prepare | 通过 |
| 5 | Worker Runtime 未运行 | 8088 无监听；无 `workerruntime.Application` 进程 | 通过 |
| 6 | Doris 四元组恰好一行 | 见第 4 节 | 通过 |
| 7 | Accepted Result、Manifest v2、Dataset Contract | 见第 5 节 | 通过 |
| 8 | 是否已有本 Task/Attempt 的 Write Intent / Validation / Publication | 全表 0 行 | 通过，需新建 |
| 9 | 目标 Dataset Pointer | `GET .../dataset.poc.ods-orders-v2/published-version` → 404 | 通过，尚未发布 |
| 10 | 共享 Dataset 不会被触碰 | 执行前 `dataset.poc.ods-orders` Pointer 404；本轮只对 v2 发 API | 通过 |

执行前控制面计数（只读 MySQL）：

| 表 | 行数 |
|---|---|
| `dataset_write_intent` | 0 |
| `dataset_output_manifest` | 0 |
| `dataset_manifest_object` | 0 |
| `dataset_publication` | 0 |
| `dataset_version` | 0 |
| `dataset_published_pointer` | 0 |
| `dataset_validation_run` | 0 |

四个 POC Dataset 的 `GET /internal/datasets/{id}/published-version` 在执行前均为 404 `DATASET_NOT_PUBLISHED`。

仍在监听且 readiness=200 的服务（PID 与 PUBLISH-01 相同，本轮未启动/停止）：

| 服务 | PID | 端口 |
|---|---|---|
| platform-management | 36039 | 8083 |
| task-control | 36038 | 8087 |
| data-service | 36040 | 8089 |

**未发现数据身份不一致、异常存量记录或与 PUBLISH-01 预检不符的目标 Dataset。允许继续。**

---

## 4. Doris 数据身份核验

审查对象（唯一）：

- `taskId=3476549eb5eb4b4798077dbbc37b310c`
- `attemptId=744d531999a04e2f97387709bc1260cf`
- `fencingToken=1`
- `claimGeneration=1`

只读 `SELECT`（执行前与 Prepare 后各一次）：

| 字段 | 值 |
|---|---|
| matching_rows | **1** |
| `ods_order_poc` 全表 | **1** |
| `poc_events` | 0 |
| `ods_payment_poc` | 0 |
| `order_id` | `DE-P0-01-RESUME-01-20261222T033219Z` |
| `input_ref` | `ingestion-record/74c03aac-b07b-4159-931f-f69e5c7434b0/raw-payload` |
| `input_version` / `raw_payload_sha256` | `1356b3acf936b0a782ece9dcd1488e54fa88e7a67505d7910b75db2128fa26a1` |

物理 locator：

```text
doris://data_platform_poc/ods_order_poc/3476549eb5eb4b4798077dbbc37b310c/744d531999a04e2f97387709bc1260cf/1/1
```

本轮未对 Doris 执行写操作。Prepare 后四元组仍恰好 1 行，`order_id` 未变。

---

## 5. Accepted Result、Manifest v2、Dataset Contract

### 5.1 Task Control Accepted Result

`GET /internal/tasks/.../accepted-result?fencingToken=1&eventId=90ca53a6-fedb-49ac-827d-91c500bc0551` → HTTP 200：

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

MySQL `task_accepted_execution_result` 同行一致。`worker_output_registration` 四元组匹配，`content_sha256=20699d825527680e28d21c03baf2db037580305004d78e0caf6dea145080dbe8`。

Pipeline：`GET /internal/pipelines/203cdb3f-0a84-430a-9973-c227736524e2/versions/v1` → HTTP 200，`status=PUBLISHED`。

### 5.2 本地 Manifest v2

路径：`/Users/waynegao/.data-platform/dev/3476549eb5eb4b4798077dbbc37b310c/744d531999a04e2f97387709bc1260cf/1/1/manifest.json`  
文件 SHA-256（登记必须用这个，**不是** `resultDigest`）：

`495fdcd57a4b2357279ca21b03f2d94d702d0c0034cb517991138e96d9e159a0`

要点：`manifestId=61af7a6f4d79bd6ac62ec11ded3b7e99`，`manifestVersion=2`，`storageEngine=DORIS`，`storageProfileId=doris-ods-order-poc-v1`，`logicalObjectId=ods-order-poc`，`rowCount=1`，`schemaDigest=063363bd6ddd9b3552f4b3433228717c6c761c6e833a94bbc260486f37b5f63a`，locator 即第 4 节。

### 5.3 Dataset Contract

`GET /internal/datasets/dataset.poc.ods-orders-v2/read-contract?...digest=53b918decf1cc697b49caaec789b59efd99e1ae52cd0d02192a6866337353c48` → HTTP 200：

| 项 | 值 |
|---|---|
| datasetId | `dataset.poc.ods-orders-v2` |
| contractId | `poc.ods-order-v2` |
| contractVersion | `v1` |
| schemaVersion | `ods-order-poc-v2` |
| status | `PUBLISHED` |
| physicalObjectName | `ods_order_poc` |
| schemaDigest | `063363bd6ddd9b3552f4b3433228717c6c761c6e833a94bbc260486f37b5f63a`（与 Manifest 相同） |

共享 Dataset Contract 仍为 `poc.ods-order` / `ods-order-poc-v1` / digest `80208bd6…c112`，本轮未请求修改。

---

## 6. API 执行顺序说明

任务叙述顺序是 Write Intent → Validation → Manifest → Prepare。  
**已实现状态机不允许在 OPEN 状态跑 Validation**（需要已登记 Manifest）。权威执行顺序与 `business-extension-guide.md` §4、CI 及 PUBLISH-01 §10.1 一致：

```text
POST /internal/write-intents
POST /internal/write-intents/{id}/manifest
POST /internal/write-intents/{id}/validation   (ruleSetVersion=1)
POST /internal/write-intents/{id}/prepare-publication
```

本轮按该正式顺序执行。未调用 publish。

`ruleSetVersion=1`：POC 规则集 `DATA_PLATFORM_POC/1` 仅含 required 规则 `PHYSICAL_OUTPUT_INTEGRITY/1`，走 `DorisPhysicalOutputVerifier.verify`（真实 `DESC` + `SELECT ods_order_poc`）。  
`ruleSetVersion=2` 对应 Worker Output 路径，对 `ods_order_poc` locator 会返回 `WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED`，本轮未使用。

---

## 7. Write Intent

### 7.1 创建前幂等检查

- `dataset_write_intent` 全表 0 行。
- 不存在 `(caller_scope=dep0publish, idempotency_key=dep0publish-intent-3476549eb5eb4b4798077dbbc37b310c)`。
- 不存在本 `taskId/attemptId` 对 `dataset.poc.ods-orders-v2` 或共享 Dataset 的 Intent。

因此 **新建**，不是复用已有正确记录。

### 7.2 请求

`POST http://127.0.0.1:8083/internal/write-intents`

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

身份全部来自 Accepted Result / Doris 行 / PUBLISH-01 预检，未伪造 `taskId`、`attemptId`、`fencingToken` 或 generation。

### 7.3 结果

HTTP 200。`X-Correlation-Id: ab4cc467-6d9a-4361-9809-dd7e4a18b897`。

```json
{
  "writeIntentId": "b48ec8192a17450aa70d996e4269281f",
  "datasetId": "dataset.poc.ods-orders-v2",
  "taskId": "3476549eb5eb4b4798077dbbc37b310c",
  "attemptId": "744d531999a04e2f97387709bc1260cf",
  "fencingToken": 1,
  "acceptedEventId": "90ca53a6-fedb-49ac-827d-91c500bc0551",
  "expectedPointerRevision": 0,
  "expectedDatasetVersionId": null,
  "status": "OPEN",
  "createdAt": "2026-12-22T11:47:41.753131"
}
```

同一请求立即重放：HTTP 200，**同一** `writeIntentId` / `createdAt` / `status=OPEN`（幂等复用）。

关联核实：`datasetId`、四元组、`acceptedEventId`、Contract 身份均与请求一致。创建后 v2 `GET published-version` 仍 404（插入的是 rev=0 空 Pointer 行，resolver 视为未发布）。

---

## 8. Manifest Registration

### 8.1 请求

`POST http://127.0.0.1:8083/internal/write-intents/b48ec8192a17450aa70d996e4269281f/manifest`

```json
{
  "manifestRef": "localmanifest://3476549eb5eb4b4798077dbbc37b310c/744d531999a04e2f97387709bc1260cf/1/1/manifest.json",
  "manifestDigest": "495fdcd57a4b2357279ca21b03f2d94d702d0c0034cb517991138e96d9e159a0",
  "actorId": "dep0publish"
}
```

创建前不存在 Manifest 行。`manifestRef` 等于 Accepted Result 的 `outputManifestRef`。

### 8.2 结果

HTTP 200。`X-Correlation-Id: 4f651562-b93d-4e08-8146-6ef80e113d82`。

```json
{
  "writeIntentId": "b48ec8192a17450aa70d996e4269281f",
  "manifestId": "61af7a6f4d79bd6ac62ec11ded3b7e99",
  "manifestRef": "localmanifest://3476549eb5eb4b4798077dbbc37b310c/744d531999a04e2f97387709bc1260cf/1/1/manifest.json",
  "manifestDigest": "495fdcd57a4b2357279ca21b03f2d94d702d0c0034cb517991138e96d9e159a0",
  "manifestSchemaVersion": "2",
  "memberCount": 1,
  "status": "OUTPUT_REGISTERED",
  "registeredAt": "2026-12-22T11:47:49.16407"
}
```

同一请求重放：HTTP 200，同一 `manifestId` / `registeredAt`。

控制面成员行（只读核实，非直写）：

| 列 | 值 |
|---|---|
| object_key | `ods_order_poc` |
| logical_object_id | `ods-order-poc` |
| storage_engine | **DORIS** |
| storage_profile_id | `doris-ods-order-poc-v1`（dev Doris ODS Order profile） |
| physical_locator | 第 4 节真实 locator |
| row_count | 1 |

`manifestId` 与本地文件 `manifestId` 相同。未改 Pointer。共享 Dataset 无 Manifest。

---

## 9. Validation

### 9.1 请求

`POST http://127.0.0.1:8083/internal/write-intents/b48ec8192a17450aa70d996e4269281f/validation`

```json
{
  "actorId": "dep0publish",
  "correlationId": "dep0publish-validation-3476549eb5eb4b4798077dbbc37b310c",
  "ruleSetVersion": "1"
}
```

### 9.2 结果

HTTP 200。`X-Correlation-Id: 1a201e96-ef6f-461f-a292-a843abc93659`。

```json
{
  "validationRunId": "9846caf1c9564b3c971afdecd965dcde",
  "writeIntentId": "b48ec8192a17450aa70d996e4269281f",
  "result": "PASSED",
  "intentState": "READY_TO_PUBLISH"
}
```

控制面 `dataset_validation_run`：

| 项 | 值 |
|---|---|
| validation_run_id | `9846caf1c9564b3c971afdecd965dcde` |
| rule_set_id | `DATA_PLATFORM_POC` |
| rule_set_version | **1** |
| run_status | `COMPLETED` |
| result | `PASSED` |
| required / passed / failed / indeterminate | 1 / 1 / **0** / **0** |
| contract_version | `v1`（Intent 绑定的 `poc.ods-order-v2`） |
| manifest_id | `61af7a6f4d79bd6ac62ec11ded3b7e99` |

逐规则结果：

| rule_id | rule_version | required | result | diagnostic_code | diagnostic_ref | evaluated_count | failed_count |
|---|---|---|---|---|---|---|---|
| `PHYSICAL_OUTPUT_INTEGRITY` | 1 | true | **PASSED** | NULL | NULL | 1 | 0 |

**错误：无。警告：无。** 未降低规则，未修改 Contract。该规则对 Manifest 成员调用 `DorisPhysicalOutputVerifier.verify`，针对本四元组 `ods_order_poc` 做只读 `DESC`/`SELECT`。Intent 已固定 `selected_validation_run_id` 为本 Run。

Prepare 后 Pointer 仍 404。

---

## 10. Publication Prepare

### 10.1 请求

`POST http://127.0.0.1:8083/internal/write-intents/b48ec8192a17450aa70d996e4269281f/prepare-publication`

```json
{ "actorId": "dep0publish" }
```

该 API 只访问 Platform Management 本地控制库，不调用 Task Control / Doris，不切换 Pointer。副作用可确认，因此执行。

### 10.2 结果

HTTP 200。`X-Correlation-Id: 9557bfc4-d811-4821-afc8-459958c268b9`。

```json
{
  "writeIntentId": "b48ec8192a17450aa70d996e4269281f",
  "publicationId": "publication-5d2582248f66d0970a6c2da79dd87f53",
  "datasetVersionId": "version-5d2582248f66d0970a6c2da79dd87f53",
  "datasetVersion": "intent-5d2582248f66d0970a6c2da79dd87f53",
  "status": "PREPARED",
  "expectedPointerRevision": 0
}
```

同一请求重放：HTTP 200，同一 `publicationId` / `datasetVersionId` / `status=PREPARED`。

`GET /internal/publications/publication-5d2582248f66d0970a6c2da79dd87f53`：

| 字段 | 值 |
|---|---|
| publicationId | `publication-5d2582248f66d0970a6c2da79dd87f53` |
| datasetId | `dataset.poc.ods-orders-v2` |
| publicationType | `PUBLISH` |
| publicationStatus | **PREPARED** |
| intentStatus | **PUBLISHING** |
| targetDatasetVersionId | `version-5d2582248f66d0970a6c2da79dd87f53` |
| expectedPointerRevision | 0 |
| currentPointerRevision | **0** |
| currentDatasetVersionId | **null** |
| currentPublicationId | **null** |
| committedAt | **null** |

只读对账 `GET .../reconciliation`：控制面事实一致（Validation `COMPLETED/PASSED`，Manifest 成员 1=1，Version `content_state=PREPARED`）。`classification=RECOVERY_BLOCKED`，`reason=Control-plane facts are consistent, but physical output verification is unavailable`。这是 **PREPARED 崩溃恢复诊断码**，该接口本身不重跑 Doris 物理校验，**不是** Prepare 失败，也不是发布已提交。代码与集成测试对 PREPARED + Pointer rev 匹配的期望分类即为此值。

关联核实：

| 关联 | 值 | 匹配 |
|---|---|---|
| Dataset | `dataset.poc.ods-orders-v2` | 是 |
| Manifest | `61af7a6f4d79bd6ac62ec11ded3b7e99` | 是 |
| Validation | `9846caf1c9564b3c971afdecd965dcde` | 是（Intent `selected_validation_run_id`） |
| Write Intent | `b48ec8192a17450aa70d996e4269281f` | 是 |
| Dataset Version schema/contract | `ods-order-poc-v2` / `v1` | 是 |

---

## 11. Pointer 前后状态对比

| Dataset | 执行前 GET | 执行前表行 | 执行后 GET | 执行后表行 |
|---|---|---|---|---|
| `dataset.poc.ods-orders-v2` | 404 `DATASET_NOT_PUBLISHED` | 0 | 404 `DATASET_NOT_PUBLISHED` | 1 行：`pointer_revision=0`，`current_dataset_version_id=NULL`，`current_publication_id=NULL` |
| `dataset.poc.ods-orders` | 404 | 0 | 404 | **0** |
| `dataset.poc.orders` | 404 | 0 | 404 | **0** |
| `dataset.poc.ods-payments` | 404 | 0 | 404 | **0** |

v2 Pointer 行是 Write Intent `initialize()` 的空行，**不是**已发布版本。resolver 对 rev=0 / 空 version 仍返回未发布。Prepare **没有** CAS 推进 Pointer。`committed_at` 仍为空。

---

## 12. 共享 Dataset 未受影响的证据

目标始终是 `dataset.poc.ods-orders-v2`。所有写 API 的路径参数 / body 均未包含 `dataset.poc.ods-orders`。未使用 `ods-publication-orchestrate.sh`。

执行后只读计数：

| 对象 | `dataset.poc.ods-orders-v2` | `dataset.poc.ods-orders` |
|---|---|---|
| `dataset_write_intent` | 1 | **0** |
| `dataset_published_pointer` | 1（rev=0 空行） | **0** |
| `dataset_publication` | 1（PREPARED） | **0** |
| `dataset_version` | 1（PREPARED） | **0** |
| GET published-version | 404 | **404** |

共享 Contract 仍可按原 digest 精确读取，未被修改。

---

## 13. 阶段 A 暂停核对

| 项 | 结果 |
|---|---|
| Publication 已准备就绪 | 是。`status=PREPARED`，Intent `PUBLISHING` |
| Published Pointer 仍未创建或更新为可查询版本 | 是。GET 仍 404；v2 仅有 rev=0 空行 |
| 共享 Dataset 完全未受影响 | 是。见第 12 节 |
| Worker Runtime 未启动 | 是。8088 无监听 |
| 未执行 Data Service 正式查询 | 是 |
| 未自动进入 Publish | 是。未调用 `POST /internal/publications/{id}/publish` |

本轮记录的稳定身份：

| 字段 | 值 |
|---|---|
| publicationId | `publication-5d2582248f66d0970a6c2da79dd87f53` |
| datasetId | `dataset.poc.ods-orders-v2` |
| manifestId | `61af7a6f4d79bd6ac62ec11ded3b7e99` |
| writeIntentId | `b48ec8192a17450aa70d996e4269281f` |
| validationId | `9846caf1c9564b3c971afdecd965dcde` |
| Publication 状态 | `PREPARED` |
| Pointer 状态 | v2 `revision=0` 且无 current version/publication；查询面未发布 |

---

## 14. 尚未验证的事项

以下均按本轮禁止事项 **未执行**，不是本轮 FAIL：

1. `POST /internal/publications/{publicationId}/publish` 与 Pointer CAS（`pointerRevision` 从 0→1）。
2. Data Service 按 Published Snapshot 走 `DorisOdsOrderPhysicalReader` 的正式查询。
3. Gateway + API Key 对外查询。
4. 发布后 Doris SQL 与查询 JSON 三方对账。
5. 共享 Dataset 在正式 Publish 之后仍保持 404（本轮已证明 Prepare 不改它；Publish 后需再证）。
6. Heartbeat 续租、并发 Worker、生产环境、版本回退（无 rollback API）。
7. Reconciliation 接口的 `RECOVERY_BLOCKED` 不重跑物理校验；物理完整性以 Validation Run 为准，本轮已 PASSED。

---

## 15. 本轮未改变的环境事实

- 未启动/停止服务；Worker 仍未运行。
- Doris 仅 `SELECT`；行数仍为 1。
- 未修改 Java / SQL / YAML / Compose / CI / Contract / Query Definition。
- Git 在写入本文件前干净；本文件为新增调查记录，不自动提交。

**停止点：发布准备完成。等待单独确认后才能执行正式 Publish。**
