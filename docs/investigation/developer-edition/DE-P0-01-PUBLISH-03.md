# DE-P0-01-PUBLISH-03：独立 Dataset 正式发布与端到端查询验收

> **文档类型**：运行验收记录（非权威，默认不加载）。不构成 ADR，不覆盖 `docs/architecture/` 与 `docs/development/` 中的权威设计。  
> **主题归属**：Developer Edition P0-01 独立 Dataset 正式 Publish → Data Service Doris 查询 → SQL 对账。  
> **权威性**：记录。结论仅对本 HEAD 与本轮发布窗口有效。  
> **维护责任**：一次性验收产物。代码、配置、CI 或控制面/物理数据变更后需重跑，不得把本文当作持续基线。  
> **准入说明**：长期价值为本 HEAD 对照真实 Publication 的正式发布与三方对账证据。`DE-P0-01-PUBLISH-02` 只证明 Prepare，不能替代本轮 Publish 与查询。按任务要求只新增本文件，未改 `docs/README.md`，不提交、不推送。  
> **本轮明确未做**：未修改 Java / SQL / YAML / Compose / CI / 服务配置；未启动或重启任何服务；未启动 Worker Runtime；未重复 Ingestion / Task / Attempt / Doris 写入；未执行 DDL；未发布共享 Dataset；未回滚或 Unpublish；未调用 Gateway（无需为通过测试改认证）；未使用 `ods-publication-orchestrate.sh`；未绕过 Service 直写库；未自动提交 Git。

关联：

- [DE-P0-01-PUBLISH-01](DE-P0-01-PUBLISH-01.md)
- [DE-P0-01-PUBLISH-02](DE-P0-01-PUBLISH-02.md)
- [DE-P0-01-WORKER-01](DE-P0-01-WORKER-01.md)

状态口径：

| 状态 | 用法 |
|---|---|
| PASS | 该环节已用正式 API / 只读 SQL 证明 |
| BLOCKED | 缺少不可替代前置（例如认证密钥），已完成部分不得写成完整通过 |
| FAIL | 身份不一致、隔离被破坏、查询走了错误存储引擎，或发布状态异常 |
| NOT RUN | 按禁止事项或范围未执行，不是能力否定 |

---

## 1. 最终结论

**OVERALL PASS。**

| 项 | 状态 |
|---|---|
| 正式 Publish | **PASS** |
| 独立 Dataset Pointer | **PASS** |
| 共享 Dataset 隔离 | **PASS** |
| Data Service Doris 查询 | **PASS** |
| Data Service / Pointer / Doris SQL 三方一致 | **PASS** |
| 完整发布验收 | **PASS** |

`dataset.poc.ods-orders-v2` 已正式发布：Publication `COMMITTED`，Intent `PUBLISHED`，Version `AVAILABLE`，Pointer `revision=1` 指向本版本。Data Service 内部查询命中该版本，Manifest 成员 `storageEngine=DORIS` / `storageProfileId=doris-ods-order-poc-v1`，返回 `field.order-id=DE-P0-01-RESUME-01-20261222T033219Z`。Doris 四元组仍恰好 1 行且 `order_id` 相同。共享 Dataset 仍 404 `DATASET_NOT_PUBLISHED`。

本结论**不是**生产验收，也**不是** Gateway 对外查询验收。

---

## 2. Git 基线

| 项 | 实测 |
|---|---|
| 仓库 | `david606/data-platform` |
| 核验日期 | 2026-12-22 |
| 当前分支 | `feature/idea-developer-edition` |
| 当前 HEAD | `13b302dfa60b50d8177a56bfba23d35b0e266b86` |
| HEAD 说明 | `docs(investigation): add DE-P0-01-PUBLISH-02 independent dataset publish prepare evidence` |
| 预期短 SHA | `13b302d` |
| 工作区（执行前） | 干净；与 `origin/feature/idea-developer-edition` 同步 |
| Worker Runtime | **未运行**。8088 无监听 |
| 本轮是否修改正式代码或配置 | 否 |
| 本轮是否提交 / 推送 | 否（按任务要求由用户审核后决定） |

Java / SQL / YAML / Compose / CI 相对 `13b302d` 无改动。

---

## 3. 发布前只读核验

服务 PID 与 PUBLISH-02 相同，本轮未启动/停止：PM `36039:8083`、Task Control `36038:8087`、Data Service `36040:8089`，readiness 均为 200。

| 对象 | 要求 | 实测 | 判定 |
|---|---|---|---|
| Publication `publication-5d2582248f66d0970a6c2da79dd87f53` | `PREPARED` | GET 200：`publicationStatus=PREPARED`，`datasetId=dataset.poc.ods-orders-v2`，`committedAt=null`，`currentPointerRevision=0`，`currentDatasetVersionId=null` | PASS |
| Write Intent `b48ec8192a17450aa70d996e4269281f` | `PUBLISHING` | 同一 GET：`intentStatus=PUBLISHING` | PASS |
| Manifest `61af7a6f4d79bd6ac62ec11ded3b7e99` | `OUTPUT_REGISTERED`，DORIS，`doris-ods-order-poc-v1` | Reconciliation：`manifestMemberCount=1`；本地 Manifest SHA-256 `495fdcd5…e159a0`，`manifestId` 相同，`storageEngine=DORIS`，`storageProfileId=doris-ods-order-poc-v1` | PASS |
| Validation `9846caf1c9564b3c971afdecd965dcde` | `PASSED`，`ruleSetVersion=1` | Reconciliation：`validationRunStatus=COMPLETED`，`validationResult=PASSED`（PUBLISH-02 已固定该 Run 与 ruleSetVersion=1） | PASS |
| Pointer v2 | 尚未可查询 | GET 404 `DATASET_NOT_PUBLISHED` | PASS |
| Pointer 共享 | 未被占用 | GET 404 | PASS |
| Doris 四元组 | 恰好 1 行，指定 `order_id` | `matching_rows=1`，全表 1 行，`order_id=DE-P0-01-RESUME-01-20261222T033219Z` | PASS |

前置全部满足，允许执行唯一 Publish。

---

## 4. 正式 Publish（本阶段唯一写操作）

请求（只调用一次，未重试）：

```http
POST http://127.0.0.1:8083/internal/publications/publication-5d2582248f66d0970a6c2da79dd87f53/publish
```

HTTP 200。`X-Correlation-Id: 2dc9f079-91a5-4ff2-aa27-201b91710de8`。

```json
{
  "publicationId": "publication-5d2582248f66d0970a6c2da79dd87f53",
  "datasetId": "dataset.poc.ods-orders-v2",
  "datasetVersionId": "version-5d2582248f66d0970a6c2da79dd87f53",
  "pointerRevision": 1,
  "committedAt": "2026-12-22T11:53:48.034247"
}
```

**Publish API 返回成功不能单独作为通过证据。** 下列只读 GET 才作为 Pointer 与状态权威。

---

## 5. 发布后控制面关联

### 5.1 Publication GET

`GET /internal/publications/publication-5d2582248f66d0970a6c2da79dd87f53` → HTTP 200：

| 字段 | 值 |
|---|---|
| publicationStatus | **COMMITTED** |
| intentStatus | **PUBLISHED** |
| datasetId | `dataset.poc.ods-orders-v2` |
| targetDatasetVersionId | `version-5d2582248f66d0970a6c2da79dd87f53` |
| currentPointerRevision | **1** |
| currentDatasetVersionId | `version-5d2582248f66d0970a6c2da79dd87f53` |
| currentPublicationId | `publication-5d2582248f66d0970a6c2da79dd87f53` |
| committedAt | `2026-12-22T11:53:48.034247` |

判定：**PASS**

### 5.2 Reconciliation（只读，未改状态）

`publicationStatus=COMMITTED`，`intentStatus=PUBLISHED`，`versionContentState=AVAILABLE`，`validationResult=PASSED`，成员 1=1，Pointer 指向本 Publication / Version。`classification=ALREADY_COMMITTED`（已提交事实诊断，不是业务失败）。

### 5.3 Published Pointer（独立 GET，权威）

`GET /internal/datasets/dataset.poc.ods-orders-v2/published-version` → HTTP 200：

| 字段 | 值 | 与 Prepare 身份 |
|---|---|---|
| datasetId | `dataset.poc.ods-orders-v2` | 匹配 |
| datasetVersionId | `version-5d2582248f66d0970a6c2da79dd87f53` | 匹配 |
| publicationId | `publication-5d2582248f66d0970a6c2da79dd87f53` | 匹配 |
| pointerRevision | **1** | 从 0 推进 |
| manifestId | `61af7a6f4d79bd6ac62ec11ded3b7e99` | 匹配 |
| manifestDigest | `495fdcd57a4b2357279ca21b03f2d94d702d0c0034cb517991138e96d9e159a0` | 匹配 |
| contractId / version / digest | `poc.ods-order-v2` / `v1` / `53b918de…3c48` | 匹配 |
| member.storageEngine | **DORIS** | 匹配 |
| member.storageProfileId | `doris-ods-order-poc-v1` | 匹配 |
| member.physicalLocator | `doris://data_platform_poc/ods_order_poc/3476549eb5eb4b4798077dbbc37b310c/744d531999a04e2f97387709bc1260cf/1/1` | 匹配本四元组 |
| member.rowCount | 1 | 匹配 |

判定：**PASS**。版本 ID、Publication ID、Manifest ID 一致；Pointer 指向该已发布版本。

---

## 6. 共享 Dataset 隔离

本轮写 API 仅上述一次 `.../publications/publication-5d2582248f66d0970a6c2da79dd87f53/publish`，该 Publication 绑定 `dataset.poc.ods-orders-v2`。未创建新 Intent / Publication，未对 `dataset.poc.ods-orders` 发任何写请求。

| 检查 | 发布前 | 发布后 | 判定 |
|---|---|---|---|
| PM `GET .../dataset.poc.ods-orders/published-version` | 404 | **404** `DATASET_NOT_PUBLISHED` | PASS |
| Data Service `GET .../read-resolution` | （本轮发布前未查） | **404** `Dataset has no published version` | PASS |
| Data Service execute `ods-orders.search` v2 | — | **404** `DATASET_NOT_PUBLISHED` | PASS |
| `dataset.poc.orders` / `ods-payments` Pointer | 404 | 404 | PASS |

共享 Dataset 仍不可查询，查询状态与发布前一致（未发布）。判定：**PASS**

本轮未再扫 MySQL 全表（不从进程环境提取库密码）。隔离结论以正式 GET/POST 为准：共享 Dataset 没有可查询 Pointer，也没有被本次 Publication 引用。

---

## 7. Data Service 查询

入口为 **Data Service 内部正式查询接口**（与 CI / PUBLISH-01 §10.1 相同），不是 Gateway：

```http
POST http://127.0.0.1:8089/internal/datasets/dataset.poc.ods-orders-v2/queries/ods-orders-v2.search/versions/v1/execute
```

该接口不要求 API Key。未猜测、重建或修改认证配置。Gateway 对外查询 **NOT RUN**。

请求：

```json
{
  "parameterValues": { "orderId": "DE-P0-01-RESUME-01-20261222T033219Z" },
  "filterTemplateIds": ["order-id-equals"],
  "sortTemplateIds": [],
  "pageNumber": 1,
  "pageSize": 10
}
```

HTTP 200。`X-Correlation-Id: ba898ae0-9e6a-498a-a842-90ea1771e189`。

```json
{
  "queryId": "ods-orders-v2.search",
  "queryVersion": "v1",
  "datasetId": "dataset.poc.ods-orders-v2",
  "datasetVersionId": "version-5d2582248f66d0970a6c2da79dd87f53",
  "publicationId": "publication-5d2582248f66d0970a6c2da79dd87f53",
  "pointerRevision": 1,
  "pageNumber": 1,
  "pageSize": 10,
  "rows": [
    { "field.order-id": "DE-P0-01-RESUME-01-20261222T033219Z" }
  ],
  "totalRows": 1
}
```

存储引擎证据（查询 JSON 本身不回传 engine；权威在 Data Service 解析到的 Snapshot）：

1. Data Service `GET /internal/datasets/dataset.poc.ods-orders-v2/read-resolution` 与 PM Pointer 相同：成员 `storageEngine=DORIS`，`storageProfileId=doris-ods-order-poc-v1`，locator 为上述 `doris://...` 四元组。
2. `PhysicalReaderRegistry` 按 `(storageEngine, storageProfileId)` 精确路由，无 LOCAL_FILE 兜底。`DORIS` + `doris-ods-order-poc-v1` → `DorisOdsOrderPhysicalReader`。
3. 该 Reader 对 `data_platform_poc.ods_order_poc` 执行 `DESC` + 四元组 `SELECT ... LIMIT 2`，不是读本地 `worker-output.json`。
4. 查询结果 `datasetVersionId` / `publicationId` / `pointerRevision` 与 Pointer 完全一致。

Contract 只投影 `field.order-id`，因此行内没有 task/attempt 列。任务身份可从 Snapshot locator 与 Doris SQL 核对，不从查询行伪造。

判定：**PASS**。不是 LOCAL_FILE 冒充。

---

## 8. Doris SQL 三方核对

只读 SQL（发布后、查询后再执行一次）：

```sql
SELECT task_id, attempt_id, fencing_token, claim_generation, order_id
FROM data_platform_poc.ods_order_poc
WHERE task_id='3476549eb5eb4b4798077dbbc37b310c'
  AND attempt_id='744d531999a04e2f97387709bc1260cf'
  AND fencing_token=1
  AND claim_generation=1;
```

| 核对 | 结果 |
|---|---|
| 四元组行数 | **1**（全表亦 1） |
| Doris `order_id` | `DE-P0-01-RESUME-01-20261222T033219Z` |
| Data Service `field.order-id` | 相同 |
| Data Service `datasetVersionId` | `version-5d2582248f66d0970a6c2da79dd87f53` |
| Pointer `datasetVersionId` | 相同 |
| Data Service `publicationId` / `pointerRevision` | 与 Pointer 相同 |
| Snapshot locator | 同一四元组 `doris://.../1/1` |

未 INSERT / UPDATE / DELETE，未重复 Worker。判定：**PASS**

---

## 9. 分项状态总表

| 项 | 状态 | 证据要点 |
|---|---|---|
| Git 基线 | PASS | 分支正确，HEAD=`13b302d…`，工作区干净 |
| 发布前对象状态 | PASS | PREPARED / PUBLISHING / PASSED / Doris 1 行 |
| 正式 Publish | PASS | 单次 POST 200，随后 GET 证明 COMMITTED |
| Pointer 指向已发布版本 | PASS | revision=1，三 ID 一致，成员 DORIS |
| 共享 Dataset 未受影响 | PASS | 仍 404；共享查询仍未发布 |
| Data Service Doris 查询 | PASS | 内部 execute 200；Snapshot DORIS；命中已发布版本 |
| Doris SQL | PASS | 四元组 1 行，`order_id` 一致 |
| 三方一致性 | PASS | Pointer = 查询元数据 = Doris 业务字段 |
| Gateway API Key 查询 | NOT RUN | 本轮用 Data Service 内部接口；未改认证 |
| 回滚 / Unpublish | NOT RUN | 禁止且无 API |
| Worker / 重复写入 | NOT RUN | 8088 仍无监听 |

无 BLOCKED、无 FAIL。因此完整发布验收为 **PASS**，而不是 `PUBLISH PASS / QUERY BLOCKED`。

---

## 10. 数据与配置变更

| 类别 | 是否变更 |
|---|---|
| Java / SQL / YAML / Shell / Compose / CI | 否 |
| 服务配置 / 进程 / Worker | 否 |
| Doris 表数据 | 否（仅 SELECT） |
| Dataset Contract / Query Definition | 否 |
| 控制面（唯一写） | 是：该 Publication `PREPARED→COMMITTED`；Intent `PUBLISHING→PUBLISHED`；Version `PREPARED→AVAILABLE`；v2 Pointer `rev 0 空 → rev 1` 指向本版本 |
| 共享 Dataset 控制面 | 否（按正式 GET） |
| Git | 仅新增本报告文件；**未提交、未推送** |

---

## 11. 尚未执行 / 不在本轮范围

1. Gateway `POST /api/datasets/.../execute` + `X-Api-Key`。
2. 生产环境。
3. 回滚、二次发布、并发 Publish。
4. Heartbeat / 多 Worker。
5. 用 MySQL 再扫共享 Dataset 的 Intent/Publication 表（本轮以 REST 隔离证据为准）。

**停止点：验收报告已形成，等待用户审核是否提交 Git。**
