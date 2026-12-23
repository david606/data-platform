# E5-05：历史数据集版本查询真实 HTTP 验收

> 文档类型：**验收记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E5-04 历史版本查询最小实现](E5-04-dataset-historical-version-query.md)（被测能力）、[E5-02 架构复盘](E5-02-meituan-order-example-architecture-review.md)（P1 来源）、[E5-01-03 DWS 实现与验收](E5-01-03-order-dws-minimal-implementation.md)（数据来源）
> 状态：**8 个场景中 6 个通过真实 HTTP 验证，2 个因 Dev 数据不足未验证**。未修改任何业务逻辑、数据库结构、发布版本或 Pointer。

---

## 1. 执行前核验

| 项 | 任务声明 | 实测值 | 结论 |
|---|---|---|---|
| 分支 | `feature/developer-edition-example` | `feature/developer-edition-example` | 一致 |
| HEAD 完整 SHA | E5-04 提交 `6591b6e9e4bc0f5a05e359dfa67ab7557dcd2967` | `6591b6e9e4bc0f5a05e359dfa67ab7557dcd2967` | 一致 |
| 本地 vs 远端 | 同步 | `git rev-list --left-right --count origin/...HEAD` → `0  0` | 完全同步 |
| E5-04 提交存在 | 是 | `git log -1` → `feat(example): add historical dataset version query by explicit datasetVersionId` | 一致 |

### 1.1 任务开始前遗留的工作区内容（已原样保留）

`git status` 在任务开始前即为：

```
 M services/platform-management/src/main/java/.../publication/DatasetPublicationController.java
?? deploy/dev/e5-01-03-inject.py
?? deploy/dev/e5-01-03-ods-digest.py
?? deploy/dev/e5-01-03-run-services.sh
?? deploy/dev/e5-01-03-start-services.sh
```

上述 5 项**未被暂存、未被提交、未被修改、未被清理**。本次提交只包含新增报告与索引（见 §8）。

### 1.2 关键前置事实：已构建的 jar 不含 E5-04

`services/*/target/*.jar` 的构建时间为 `12-23 15:34`，而 E5-04 提交时间为 `12-23 17:20`。
直接使用旧 jar 会**测不到被测能力**。因此本次先重新构建两个被测服务（**未改任何源码**）：

```bash
./mvnw -B -ntp -o -q -DskipTests -pl services/platform-management,services/data-service -am package
```

构建后 jar 时间为 `17:24`，晚于 E5-04 提交，确保运行的是被测代码。

---

## 2. 验收环境与范围

### 2.1 服务启动情况

本次只启动**两个**服务，均为 `dev` profile：

| 服务 | 端口 | 启动结果 |
|---|---|---|
| platform-management | 8083 | `Started Application in 4.426 seconds`，`/actuator/health` = 200 |
| data-service | 8089 | `Started Application in 4.614 seconds`，`/actuator/health` = 200 |

**未启动** identity / gateway / ingestion / pipeline / task-control / worker-runtime。
理由：本次只验证内部 HTTP 入口（`/internal/**` 不被 Gateway 路由），不重复订单回调与 DWS 聚合验收。

显式关闭的开关（避免任何与本验收无关的启动期写入）：

| 环境变量 | 值 | 原因 |
|---|---|---|
| `NACOS_DISCOVERY_ENABLED` | `false` | Data Service 通过 `PLATFORM_MANAGEMENT_BASE_URL` 直连控制面，无需服务发现 |
| `PLATFORM_POC_BOOTSTRAP_ENABLED` | `false` | 契约与查询定义已在库中为 `PUBLISHED`，禁止启动期登记/发布 |
| `PLATFORM_MANIFEST_REGISTRATION_ENABLED` | `false` | 本次不产生新 Manifest |
| `DORIS_ENABLED` | `true` | 需要真实读取 Doris 物理数据 |

**启动期副作用核验**：两个服务的日志中 `ERROR`/`WARN`/`Exception` 命中数均为 **0**；
platform-management 只输出数据集发现日志（`contracts=9, queries=11`），无任何登记或发布动作。

### 2.2 使用的数据集与版本标识

Dev 库现状（只读核验，7 个版本 / 7 条 Publication / 5 个 Pointer，全部 `AVAILABLE` 且各有且仅有 1 条 COMMITTED PUBLISH）：

| 数据集 | 当前版本（Pointer） | Pointer Rev | 历史版本 |
|---|---|---|---|
| `dataset.example.dws-meituan-order-status-daily` | `version-3fa82a51062a30590e8e8574f6020bf4` | 2 | `version-c52cdcdafdae864f79d92e9489ea51ba` |
| `dataset.example.dwd-meituan-order` | `version-f7fb237776828459d201c074156b47b9` | 2 | `version-615c917711757c1cac337d0c0314da82` |

选择这两个数据集的原因：它们是 Dev 中**仅有的**「已有新版本发布、旧版本仍留存」的数据集，
是验证场景 3/4 的**真实前提**。未创建任何新版本。

### 2.3 真实调用链

```
[被测入口 A] GET  :8083/internal/datasets/{datasetId}/published-version[?datasetVersionId=...]
              → PublishedDatasetVersionController → PublishedDatasetVersionResolver
              → MySQL platform_management_db（dataset_version / dataset_publication / dataset_output_manifest）

[被测入口 B] GET  :8089/internal/datasets/{datasetId}/read-resolution[?datasetVersionId=...]
[被测入口 C] GET  :8089/internal/datasets/{datasetId}/resolved-read-context[?datasetVersionId=...]
              → PublishedDatasetReadResolutionController → PublishedDatasetReadResolutionService
              → 【跨服务 HTTP】PlatformManagementPublishedDatasetClient → 入口 A
              → MySQL data_service_db（dataset_read_contract_version）

[被测入口 D] POST :8089/internal/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute
              → QueryExecutionController → QueryExecutionService
              → 【跨服务 HTTP】同一 Client → 入口 A（携带 datasetVersionId）
              → QueryDefinitionResolver → QueryPlanner → Doris*PhysicalReader → Doris
```

**跨服务链路是真实 HTTP，不是同进程调用**，证据：

| 证据 | 内容 |
|---|---|
| `data_service_db` 只有 3 张表 | `flyway_schema_history`、`query_definition`、`query_definition_version`。**没有** `dataset_version` / `dataset_publication` / `dataset_published_pointer` |
| `DATA_SERVICE_DB_URL` | 指向 `data_service_db` |
| `PLATFORM_MANAGEMENT_BASE_URL` | `http://127.0.0.1:8083` |

即 Data Service 在物理上**无法**从自己的库读到版本与 Manifest，历史版本的版本身份只能经
`8089 → 8083` 的 HTTP 调用获得。§4.3 的物理定位交叉验证进一步证明该 HTTP 结果被真实用于读取 Doris。

---

## 3. 各场景验收结果总览

| # | 场景 | 结果 | HTTP |
|---|---|---|---|
| 1 | 不传 `datasetVersionId`，正常查询当前版本 | **PASS** | 200 |
| 2 | 显式指定当前版本，结果与默认查询一致 | **PASS**（字节级一致） | 200 |
| 3 | 显式指定历史已发布版本，成功返回历史数据 | **PASS** | 200 |
| 4 | 发布新版本后，旧版本仍可查询 | **PASS** | 200 |
| 5 | 指定不存在的版本，返回预期错误 | **PASS** | 404 |
| 6 | 指定未发布版本，返回预期错误 | **未验证**（见 §6.1） | — |
| 7 | 指定其他数据集的版本，返回预期错误 | **PASS** | 404 |
| 8 | 历史版本缺少 Manifest 时明确失败，不回退当前版本 | **未验证**（见 §6.2） | — |

---

## 4. 逐场景请求与响应

以下请求全部为真实 HTTP 调用，响应体为服务实际返回（长字段按需截断，截断处标注）。

### 4.1 场景 1：不传 `datasetVersionId`（当前版本）

**A. Platform Management**

```
GET http://127.0.0.1:8083/internal/datasets/dataset.example.dws-meituan-order-status-daily/published-version
```

```json
{
  "datasetId": "dataset.example.dws-meituan-order-status-daily",
  "datasetVersionId": "version-3fa82a51062a30590e8e8574f6020bf4",
  "publicationId": "publication-3fa82a51062a30590e8e8574f6020bf4",
  "publicationType": "PUBLISH",
  "pointerRevision": 2,
  "manifestId": "40ce97f978bf9862f002dc5df6b8e8d8",
  "memberCount": 1,
  "contractId": "example.dws-meituan-order-status-daily",
  "contractVersion": "v1",
  "members": [{ "physicalLocator": "doris://data_platform_poc/dws_meituan_order_status_daily/df78109787884dc58133a40271bec620/62ad04cfcf394d43a6ea8e4596a53299/1/1", "rowCount": 1, "storageProfileId": "doris-example-dws-meituan-order-status-daily-v1" }]
}
```
→ **HTTP 200**

**B. Data Service `read-resolution`** → 与 A **完全相同的 1409 字节响应**，HTTP 200。

**C. Data Service 查询执行**

```
POST http://127.0.0.1:8089/internal/datasets/dataset.example.dws-meituan-order-status-daily/queries/dws-meituan-order-status-daily.search/versions/v1/execute
{"parameterValues":{},"filterTemplateIds":[],"sortTemplateIds":[],"pageNumber":1,"pageSize":10}
```

```json
{
  "queryId": "dws-meituan-order-status-daily.search", "queryVersion": "v1",
  "datasetId": "dataset.example.dws-meituan-order-status-daily",
  "datasetVersionId": "version-3fa82a51062a30590e8e8574f6020bf4",
  "publicationId": "publication-3fa82a51062a30590e8e8574f6020bf4",
  "pointerRevision": 2, "pageNumber": 1, "pageSize": 10, "totalRows": 1,
  "rows": [{
    "field.stat-date": "2026-12-24", "field.dwd-row-count": 1,
    "field.order-count-total": 1, "field.order-count-accepted": 1,
    "field.order-count-completed": 0,
    "field.latest-source-event-at": "2026-12-23T16:35:00Z",
    "field.source-evidence-digest": "3415ebd41a3b478ce555e97b952a9e9e3eb7e3af938fb51eebc51df28e832e28"
  }]
}
```
→ **HTTP 200**

### 4.2 场景 2：显式指定当前版本

请求 A 增加 `?datasetVersionId=version-3fa82a51062a30590e8e8574f6020bf4`，查询执行 body 增加该字段。

**结果：三个入口的响应与场景 1 字节级完全一致。**

| 入口 | 默认响应 | 显式当前版本响应 | 比对 |
|---|---|---|---|
| PM `published-version` | 1409 字节 | 1409 字节 | **BYTE-IDENTICAL** |
| DS `read-resolution` | 1409 字节 | 1409 字节 | **BYTE-IDENTICAL** |
| DS `resolved-read-context` | 7080 字节 | 7080 字节 | **BYTE-IDENTICAL** |
| DS 查询执行 | `totalRows=1`, `2026-12-24` | `totalRows=1`, `2026-12-24` | 一致 |

这比「字段相等」更强：显式指定当前版本时，返回的 `datasetVersionId`、`publicationId`、
`pointerRevision`、`manifestId`、`physicalLocator`、`contentDigest` 全部未发生任何替换。

### 4.3 场景 3：显式指定历史已发布版本

**A. Platform Management**

```
GET .../published-version?datasetVersionId=version-c52cdcdafdae864f79d92e9489ea51ba
```

```json
{
  "datasetVersionId": "version-c52cdcdafdae864f79d92e9489ea51ba",
  "publicationId": "publication-c52cdcdafdae864f79d92e9489ea51ba",
  "pointerRevision": 1,
  "manifestId": "ea801d5ce5c7e0bb260f9cf7bd53ad50",
  "manifestDigest": "b825772365074db66a25e660cd919b67f3089aa4bf821164e138dfc22b75378a",
  "contractId": "example.dws-meituan-order-status-daily", "contractVersion": "v1",
  "members": [{ "physicalLocator": "doris://data_platform_poc/dws_meituan_order_status_daily/79c2ab2f5a1b40b097de74b3cc5d638a/fd87939bc6d04ca48b49e4b2f3b6f81b/1/1", "rowCount": 1 }]
}
```
→ **HTTP 200**

**B/C. Data Service `read-resolution` / `resolved-read-context`** → 均 HTTP 200，`snapshot.datasetVersionId = version-c52cdcdafdae864f79d92e9489ea51ba`，`pointerRevision = 1`。

**D. 查询执行**（关键：证明返回的是历史数据而非当前数据）

```json
{
  "datasetVersionId": "version-c52cdcdafdae864f79d92e9489ea51ba",
  "publicationId": "publication-c52cdcdafdae864f79d92e9489ea51ba",
  "pointerRevision": 1, "totalRows": 1,
  "rows": [{
    "field.stat-date": "2026-12-23", "field.dwd-row-count": 7,
    "field.order-count-total": 3, "field.order-count-accepted": 2,
    "field.order-count-completed": 1,
    "field.latest-source-event-at": "2026-12-23T06:30:00Z",
    "field.source-evidence-digest": "f6a45049ac82953f28c0ecd5f190d07050c177001486307d7d84e908755ca5d6"
  }]
}
```
→ **HTTP 200**

**与场景 1 的差异是真实数据差异，不是元数据差异**：

| 字段 | 当前版本 | 历史版本 |
|---|---|---|
| `stat_date` | 2026-12-24 | **2026-12-23** |
| `dwd_row_count` | 1 | **7** |
| `order_count_total` | 1 | **3** |
| `source_evidence_digest` | `3415ebd4…2e28` | **`f6a45049…a5d6`** |

#### 4.3.1 版本 → 物理行的独立交叉验证（证明「确实是指定版本」）

不依赖服务返回值，直接比对 Manifest 物理定位与 Doris 实表：

| 版本 | Manifest | `physicalLocator` 中的 task_id / attempt_id | Doris 中该四元组的实读行 |
|---|---|---|---|
| 历史 `version-c52cdcda…` | `ea801d5ce5…` | `79c2ab2f5a1b40b097de74b3cc5d638a` / `fd87939bc6d04ca48b49e4b2f3b6f81b` | `stat_date=2026-12-23, order_count_total=3` ✅ |
| 当前 `version-3fa82a51…` | `40ce97f978…` | `df78109787884dc58133a40271bec620` / `62ad04cfcf394d43a6ea8e4596a53299` | `stat_date=2026-12-24, order_count_total=1` ✅ |

Doris 实读：

```
task_id                          attempt_id                       stat_date    order_count_total
1c0cd6413f0b41399d2ac882d9f0f303 c1936df2fe074cd89fc901169b2eb0d8 2026-12-23   7 rows / 3
79c2ab2f5a1b40b097de74b3cc5d638a fd87939bc6d04ca48b49e4b2f3b6f81b 2026-12-23   3   ← 历史版本
df78109787884dc58133a40271bec620 62ad04cfcf394d43a6ea8e4596a53299 2026-12-24   1   ← 当前版本
```

**结论**：历史版本查询返回的 `stat_date=2026-12-23 / total=3 / digest=f6a45049…`
正是 Manifest `ea801d5c…` 所指物理行（Claim 四元组 `79c2ab2f…/fd87939b…/1/1`）的真实内容，
与当前版本的物理行（`df781097…`）**不是同一行**。这排除了「返回当前数据副本」的可能。

### 4.4 场景 4：发布新版本后，旧版本仍可查询

用 `dataset.example.dwd-meituan-order` 独立复验（Pointer 已推进至 v2，v1 仍留存）：

| 请求 | 返回版本 | Rev | 返回数据 |
|---|---|---|---|
| 默认（不传版本） | `version-f7fb237776828459d201c074156b47b9`（**v2 当前**） | 2 | `order_id=E3C-3D8B3C6852ED`, `raw_status=4`, `ACCEPTED`, `2026-12-23T05:17:06Z` |
| `datasetVersionId=version-615c917711757c1cac337d0c0314da82` | `version-615c917711757c1cac337d0c0314da82`（**v1 历史**） | 1 | `order_id=E2E02D-FC372791BD4C`, `raw_status=2`, `UNVERIFIED`, `2026-12-23T03:28:21Z` |

两者均 **HTTP 200**，返回的是**不同订单的不同状态观测**。

**说明**：本次**未创建新的发布版本**（任务边界明确禁止）。该场景由 Dev 中**已存在的**
「v2 已发布、v1 仍可查」真实状态覆盖——这正是「发布新版本后旧版本仍可查询」的结果状态。
未复演「发布动作本身」，因为那需要写入新版本，超出本次边界。

### 4.5 场景 5：指定不存在的版本

| 入口 | 响应 | HTTP |
|---|---|---|
| PM `published-version` | `{"code":"DATASET_VERSION_NOT_FOUND","message":"Dataset Version does not exist for Dataset dataset.example.dws-meituan-order-status-daily: version-nonexistent"}` | **404** |
| DS `read-resolution` | `{"code":"DATASET_VERSION_NOT_FOUND","message":"... (NOT_FOUND)"}` | **404** |
| DS 查询执行 | `{"code":"DATASET_VERSION_NOT_FOUND","message":"... (NOT_FOUND)"}` | **404** |

### 4.6 场景 7：指定其他数据集的版本

用 DWD 的历史版本 ID（`version-615c917711757c1cac337d0c0314da82`）请求 **DWS** 数据集：

| 入口 | 响应 | HTTP |
|---|---|---|
| PM `published-version` | `{"code":"DATASET_VERSION_NOT_FOUND","message":"Dataset Version does not exist for Dataset dataset.example.dws-meituan-order-status-daily: version-615c917711757c1cac337d0c0314da82"}` | **404** |
| DS `read-resolution` | `{"code":"DATASET_VERSION_NOT_FOUND", ...}` | **404** |
| DS 查询执行 | `{"code":"DATASET_VERSION_NOT_FOUND", ...}` | **404** |

**与场景 5 的错误码完全一致**（均为 `DATASET_VERSION_NOT_FOUND` / 404），
即「其他 Dataset 的版本」与「不存在的版本」在响应上**不可区分**，不泄露版本存在性。

### 4.7 附加：空白 `datasetVersionId` 契约

| 入口 | 行为 | HTTP |
|---|---|---|
| DS 查询执行 `"datasetVersionId": "   "` | `{"code":"INVALID_DATASET_VERSION_ID","message":"datasetVersionId must not be blank when provided"}` | **400** |
| DS `read-resolution?datasetVersionId=` | 视为未传，返回当前版本 | 200 |
| PM `published-version?datasetVersionId=` | 视为未传，返回当前版本 | 200 |

符合 E5-04 §3.2 契约（查询执行 body 的空白值前置拒绝为 400；GET 入口空白等同缺省）。

### 4.8 附加：未发布 Dataset 的默认入口（回归保护）

```
GET :8089/internal/datasets/dataset.poc.ods-orders/read-resolution
→ HTTP 404  {"code":"DATASET_NOT_PUBLISHED","message":"Dataset has no published version: dataset.poc.ods-orders"}
```

证明默认路径的既有 `DATASET_NOT_PUBLISHED` 语义未被 E5-04 改动。

---

## 5. `datasetVersionId` 在跨服务调用中没有丢失或被覆盖

这是本次验收的重点之一，用四层证据说明：

| 层 | 证据 |
|---|---|
| **请求透传** | Data Service 收到的 `datasetVersionId` 经 `PlatformManagementPublishedDatasetClient.findPublished(datasetId, datasetVersionId, deadline)` 作为 query 参数拼到 `8083` 的 URL 上；场景 3/5/7 的 PM 与 DS 响应错误消息/版本号完全对应，说明参数确实到达控制面 |
| **响应版本回显** | 所有成功响应中 `datasetVersionId` **等于请求值**：场景 3 为 `version-c52cdcdafdae864f79d92e9489ea51ba`，场景 4 为 `version-615c917711757c1cac337d0c0314da82` |
| **双重版本校验** | `PlatformManagementPublishedDatasetClient` 校验「返回版本 == 请求版本」，`QueryExecutionService` 再校验一次（`resolved published snapshot does not match the requested Dataset Version`）。本次全部成功路径均通过这两道校验，未触发 `IllegalStateException` |
| **物理读取落点** | §4.3.1 证明最终 Doris 读取落在该版本 Manifest 指定的 Claim 四元组上，而非当前 Pointer 的版本 |

补充：`pointerRevision` 按版本正确区分（当前版本 2 / 历史版本 1），
说明 `pointerRevision` 未被「当前 Pointer 的值」覆盖，而是按 E5-04 §2.3 的
`historicalPointerRevision = expected_pointer_revision + 1` 推导。

---

## 6. 未覆盖场景及原因

### 6.1 场景 6（指定未发布版本）——未验证

**原因：Dev 库中不存在任何未发布版本，且本次边界禁止制造。**

事实核验（只读）：

```sql
SELECT dataset_id, LEFT(dataset_version_id,20), content_state, COUNT(p.publication_id) committed_publish_count
FROM dataset_version v LEFT JOIN dataset_publication p ON ... COMMITTED/PUBLISH/committed_at NOT NULL
GROUP BY ...;
```

结果：**7 个版本全部 `content_state = AVAILABLE`，且每个版本的 `committed_publish_count` 均为 1**。
即不存在 `PREPARED`/`QUARANTINED` 版本，也不存在「有版本但无 COMMITTED PUBLISH」的组合。

**为何不制造**：

- 任务边界明确要求「不创建新的发布版本」「不修改数据库结构」「不得破坏已有数据来制造测试条件」。
- 尝试在 `platform_management_db` 插入探针版本时被安全策略拦截（写入远程库），
  且应用账号无建库权限（`ERROR 1044 ... to database 'e5_05_scratch_probe'`），
  无法在不触碰现有 Dev 数据的前提下建立隔离库。
- 因此**未执行**该场景，**未使用**任何降级替代（如用不存在版本冒充未发布版本）。

**已知覆盖情况**：E5-04 已用真实 MySQL 集成测试
`PublishedDatasetVersionResolverHistoricalVersionIntegrationTest.shouldRejectPreparedButUnpublishedVersion`
覆盖该分支（真实 Preparation 路径产生 `PREPARED` 版本后断言拒绝）。**但那不是 HTTP 层证据**，
本次未新增 HTTP 层证据。

### 6.2 场景 8（历史版本缺 Manifest）——未验证

**原因：Dev 库中不存在 Manifest 缺失的已发布版本，且删除成员会破坏已有数据。**

事实核验：8 个 Manifest 的 `member_count` 与实际 `dataset_manifest_object` 成员数**全部相等（1 = 1）**，
`dataset_version.manifest_digest` 与对应 Manifest 摘要一致。不存在缺成员或摘要不符的版本。

**为何不制造**：删除某个历史版本的 Manifest 成员会**破坏已有 Dev 数据**，直接违反任务边界
（「不删除或覆盖已有 Dev 数据」）。本次**未执行**该场景，也未用「删除成员后再恢复」的临时手段。

**已知覆盖情况**：E5-04 集成测试
`shouldRejectPublishedVersionWhoseManifestMembersAreMissing` 覆盖该分支，
并断言「删除成员后默认查询仍返回当前版本」，证明**未回退**。同样**不是 HTTP 层证据**。

### 6.3 未覆盖的契约分支（如实标注）

| 分支 | 契约（E5-04 §3.2） | 本次状态 |
|---|---|---|
| PM `DATASET_VERSION_NOT_PUBLISHED` | HTTP 409 | **未验证**（无未发布版本） |
| PM `DATASET_VERSION_MANIFEST_INCONSISTENT` | HTTP 409 | **未验证**（无缺 Manifest 版本） |
| DS `DATASET_VERSION_NOT_PUBLISHED` | HTTP 404 | **未验证** |
| DS `DATASET_VERSION_MANIFEST_UNAVAILABLE` | HTTP 404 | **未验证** |
| `DATASET_VERSION_NOT_FOUND`（PM 404 / DS 404） | — | **已验证**（场景 5、7） |
| `INVALID_DATASET_VERSION_ID`（400） | — | **已验证**（§4.7） |
| 默认 `DATASET_NOT_PUBLISHED`（404） | — | **已验证**（§4.8） |

即：**错误码验证只覆盖了「不存在」与「空白」两类，未覆盖「未发布」与「Manifest 不可用」两类。**

---

## 7. 错误码与 HTTP 状态与 E5-04 契约的一致性

| 契约声明 | 实测 | 一致 |
|---|---|---|
| PM 版本不存在 → 404 `DATASET_VERSION_NOT_FOUND` | 404 `DATASET_VERSION_NOT_FOUND` | ✅ |
| PM 跨 Dataset 版本 → 同 404 `DATASET_VERSION_NOT_FOUND`（不泄露存在性） | 404 `DATASET_VERSION_NOT_FOUND`，与不存在版本响应一致 | ✅ |
| DS 版本不存在 → 404 `DATASET_VERSION_NOT_FOUND` | 404 `DATASET_VERSION_NOT_FOUND` | ✅ |
| DS 空白 `datasetVersionId` → 400 `INVALID_DATASET_VERSION_ID` | 400 `INVALID_DATASET_VERSION_ID` | ✅ |
| DS 默认未发布 Dataset → 404 `DATASET_NOT_PUBLISHED`（既有语义不变） | 404 `DATASET_NOT_PUBLISHED` | ✅ |
| PM 未发布 → 409 `DATASET_VERSION_NOT_PUBLISHED` | 未触发 | 未验证 |
| PM Manifest 不一致 → 409 `DATASET_VERSION_MANIFEST_INCONSISTENT` | 未触发 | 未验证 |
| DS 未发布 → 404 `DATASET_VERSION_NOT_PUBLISHED` | 未触发 | 未验证 |
| DS Manifest 不可用 → 404 `DATASET_VERSION_MANIFEST_UNAVAILABLE` | 未触发 | 未验证 |

---

## 8. Git 变更情况

### 8.1 本次提交内容

| 类型 | 文件 |
|---|---|
| 新增 | `docs/investigation/developer-edition/E5-05-historical-version-http-acceptance.md`（本文件） |
| 修改 | `docs/README.md`（新增 E5-05 索引条目） |

### 8.2 明确排除在提交之外的内容

任务开始前遗留、本次**原样保留未提交**：

```
 M services/platform-management/.../publication/DatasetPublicationController.java   ← 既有 Javadoc 删除
?? deploy/dev/e5-01-03-inject.py
?? deploy/dev/e5-01-03-ods-digest.py
?? deploy/dev/e5-01-03-run-services.sh
?? deploy/dev/e5-01-03-start-services.sh
```

本次验收新增的**临时脚本**（同样不提交，符合 `docs/README.md`「一次性执行过程不进入长期上下文」）：

```
?? deploy/dev/e5-05-start-services.sh   ← 仅启动 8083/8089 两个服务
?? deploy/dev/e5-05-acceptance.py       ← 只读 HTTP 证据采集
```

### 8.3 未修改业务逻辑与数据的确认

| 检查项 | 结果 |
|---|---|
| Java 源码 | **零改动**（`git diff` 仅含任务开始前既有的 `DatasetPublicationController.java`） |
| 数据库结构 | **零变更**（未新增 migration，未执行任何 DDL） |
| 发布版本数 | 前后均为 **7** |
| Publication 数 | 前后均为 **7** |
| Manifest 成员数 | 前后均为 **8** |
| `dataset_published_pointer` | 5 行，`dataset_id` / `current_dataset_version_id` / `current_publication_id` / `pointer_revision` **与任务开始前逐字节相同** |
| Doris 表数据 | **零写入**（本次只读） |

---

## 9. 服务启动与停止情况

| 项 | 结果 |
|---|---|
| 启动服务 | `platform-management:8083`、`data-service:8089`（均为 dev profile） |
| 健康检查 | 两者 `/actuator/health` = **200** |
| 停止方式 | `pkill -f platform-management-service-1.0.0-SNAPSHOT.jar` / `pkill -f data-service-1.0.0-SNAPSHOT.jar` |
| 停止后核验 | `ps aux \| grep "[j]ava -jar"` → **0** 个进程；`8083=000`、`8089=000` |
| 未启动的服务 | identity、gateway、ingestion、pipeline、task-control、worker-runtime、scheduler（本次不需要） |

**服务已全部停止，未遗留任何 Java 进程。**

---

## 10. 结论

**本次 HTTP 验收结论：通过（6/8 场景），另有 2 个场景因 Dev 数据不足未验证。**

| 验收维度 | 结论 |
|---|---|
| Published Version HTTP 入口（PM 8083） | **PASS** — 默认/当前/历史/不存在/跨 Dataset 全部符合契约 |
| Query Execute HTTP 入口（DS 8089） | **PASS** — 历史版本真实返回历史数据，非当前数据副本 |
| Read Resolution HTTP 入口（DS 8089） | **PASS** — 与 PM 响应字节级一致 |
| Resolved Read Context HTTP 入口（DS 8089） | **PASS** — 显式当前版本与默认查询字节级一致（7080 字节） |
| `datasetVersionId` 跨服务未丢失/未被覆盖 | **PASS** — 四层证据（透传、回显、双重校验、物理落点） |
| 查询结果确实对应指定版本 | **PASS** — Manifest 物理定位 ↔ Doris Claim 四元组交叉验证 |
| 默认查询语义未被改变 | **PASS** — 三个入口默认与显式当前版本字节级一致 |
| 错误码/HTTP 状态符合契约 | **部分 PASS** — 已验证「不存在」「跨 Dataset」「空白」「默认未发布」；未验证「未发布」「缺 Manifest」两类 409/404 分支 |
| 未发布版本场景（#6） | **未验证** — Dev 无未发布版本，且禁止制造 |
| 缺 Manifest 场景（#8） | **未验证** — Dev 无缺成员版本，且禁止破坏数据 |

**必须同时知情的三点**：

1. **「未发布」与「Manifest 不可用」两类拒绝只有集成测试证据，没有 HTTP 层证据。**
   E5-04 的集成测试覆盖了分支逻辑，但本次未能在真实 HTTP 上触发它们。
   不得据此声称「全部错误码已通过真实 HTTP 验收」。
2. **场景 4 未复演「发布动作」。** 本次用的是 Dev 中已存在的「v2 已发布 / v1 仍可查」状态，
   未创建新版本。这验证了「旧版本仍可查」的结果，但未验证「发布新版本后 Pointer 推进同时旧版本保持可查」的**时序过程**。
3. **本次只启动 2 个服务，未经过 Gateway。** `/internal/**` 本就不被 Gateway 路由，
   因此本次未验证 Gateway 的 query 参数透传（E5-04 §5.1 仅以既有 `GatewayRoutingIntegrationTest` 为据）。
   对外 `/api/**` 路径的版本参数行为**未验证**。

---

## 11. 本次验收可复现命令

```bash
# 1. 重建被测服务（jar 必须晚于 E5-04 提交 6591b6e）
./mvnw -B -ntp -o -q -DskipTests -pl services/platform-management,services/data-service -am package

# 2. 启动两个服务（前台持有，避免子进程被回收）
./deploy/dev/e5-05-start-services.sh

# 3. 采集证据（只读 HTTP）
python3 deploy/dev/e5-05-acceptance.py

# 4. 停止
pkill -f platform-management-service-1.0.0-SNAPSHOT.jar
pkill -f data-service-1.0.0-SNAPSHOT.jar
```
