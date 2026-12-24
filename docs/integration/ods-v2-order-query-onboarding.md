# ODS v2 订单查询业务接入指南

- 状态：S4 首版业务接入文档；基线 `dfc20b4`，E5-08 核验后补充 E5-04 历史版本查询能力（`datasetVersionId`）与验证边界说明
- 面向读者：需要查询订单数据的业务开发人员
- 覆盖范围：经 Gateway 使用 API Key 查询 ODS v2 已发布订单数据（含按历史版本查询）
- 明确不覆盖：数据写入、数据集发布、调度、其他数据集的查询

> 本文所有接口路径、字段名、错误码均取自当前仓库代码实现，未使用推测值。
> 若代码变更，本文需同步更新；发现不一致时以代码为准。

## 1. 平台查询能力概述

平台提供受控的数据集查询能力。业务方**不直接连接数据库**，而是通过 Gateway 调用平台已发布的查询定义。

当前可供业务使用的能力：

| 能力 | 数据集 | 查询 ID | 说明 |
|---|---|---|---|
| 订单精确查询 | `dataset.poc.ods-orders-v2` | `ods-orders-v2.search` | 按订单号精确查询，支持分页 |
| 订单列表查询 | `dataset.poc.ods-orders-v2` | `ods-orders-v2.search` | 不传过滤条件时的全量分页查询 |

**重要概念**：查询读取的是**已发布的不可变快照**，不是 Doris 表的实时内容。每次响应都会返回本次查询实际命中的数据集版本与发布指针信息（见第 6 节），业务方可据此判断数据新鲜度。

### 1.1 与旧数据集的隔离关系

平台存在两个独立的订单数据集：

| 数据集 | 查询能力 | 状态 |
|---|---|---|
| `dataset.poc.ods-orders` | 只能全量分页，**不支持按订单号过滤** | 旧版本，保持兼容 |
| `dataset.poc.ods-orders-v2` | 支持按订单号精确过滤 | **业务方应使用这个** |

两者是**完全独立**的 Dataset：

- 有不同的 Dataset ID 与 Contract ID
- 有各自的已发布指针（Published Pointer）与发布版本
- 互不影响：v2 的发布不会改变旧数据集的任何状态

**业务方新接入请使用 v2。** 旧数据集仅为历史兼容保留。

## 2. 接入架构与调用链路

```
业务系统
  │
  │  HTTPS + X-Api-Key
  ▼
Gateway (:8081)  ── 认证 ──▶ Identity（校验凭证，返回可信 callerId）
  │
  │  转发并附加 X-Caller-Id
  ▼
Data Service (:8089)
  │
  ├─ 解析已发布指针（Published Pointer）
  ├─ 按完整身份解析 Dataset Read Contract
  ├─ 校验 Query Definition 与契约绑定
  └─ 读取物理数据（Doris / 本地存储）
  │
  ▼
返回查询结果
```

业务方**只需知道 Gateway 地址**，不需要也无法直接访问 Data Service。

## 3. API Key 认证

### 3.1 凭证形式

```http
X-Api-Key: <keyId>.<secret>
```

- `keyId` 是公开的凭证标识，可出现在日志中
- `secret` 是平台发放的高熵随机串，**不得写入代码仓库或日志**
- 中间用英文句点 `.` 分隔

### 3.2 凭证申请与轮换

凭证由平台侧配置发放，业务方不自行生成。轮换流程：

1. 平台为同一调用方新增一个 `keyId`
2. 业务方切换到新凭证
3. 平台禁用或等待旧凭证到期

新旧凭证可短期并存，切换期间不会中断。

### 3.3 认证失败与业务参数错误的区别

| 场景 | HTTP | 错误码 | 责任方 |
|---|---|---|---|
| 未携带 `X-Api-Key` | 401 | `UNAUTHORIZED` | 业务方：补凭证 |
| 凭证无效/已禁用/已过期 | 401 | `UNAUTHORIZED` | 业务方：检查凭证 |
| 认证服务不可用 | 503 | `AUTHENTICATION_UNAVAILABLE` | 平台侧：稍后重试 |
| 查询参数不合法 | 400 | 见第 9 节 | 业务方：修正参数 |

**401 与 400 是不同层面的问题**：401 表示"你不被允许调用"，400 表示"你被允许调用但请求写错了"。排查时先看状态码。

> **注意**：认证服务不可用时平台**默认拒绝**（503），不会放行。这是刻意设计，避免认证故障时出现未受控访问。

## 4. 查询 API 契约

### 4.1 端点

```http
POST /api/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute
```

| 路径参数 | 值 |
|---|---|
| `datasetId` | `dataset.poc.ods-orders-v2` |
| `queryId` | `ods-orders-v2.search` |
| `queryVersion` | `v1` |

**必须使用 POST**。该方法以外的方法不会被路由，返回 404。

### 4.2 请求头

| 头 | 必填 | 说明 |
|---|---|---|
| `Content-Type` | 是 | 固定 `application/json` |
| `X-Api-Key` | 是 | 见第 3 节 |

业务方**不需要**自行设置 `X-Caller-Id`。即使设置了也会被 Gateway 覆盖为认证后的可信值。

### 4.3 请求体

```json
{
  "parameterValues": { "orderId": "MTX-S3-POC-20261219-001" },
  "filterTemplateIds": ["order-id-equals"],
  "sortTemplateIds": [],
  "pageNumber": 1,
  "pageSize": 10
}
```

## 5. 请求参数说明

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `parameterValues` | object | **是** | 查询参数键值对；无过滤时传 `{}`，不可为 `null` |
| `filterTemplateIds` | array | **是** | 启用的过滤模板 ID 列表；无过滤时传 `[]`，不可为 `null` |
| `sortTemplateIds` | array | **是** | 排序模板 ID 列表；当前数据集**不支持排序**，必须传 `[]` |
| `pageNumber` | integer | 否 | 页码，从 1 开始；省略时默认 1；小于 1 报错 |
| `pageSize` | integer | 否 | 每页条数；省略时默认 10；上限 100 |
| `datasetVersionId` | string | 否 | **按指定历史数据版本查询**（E5-04 新增）。省略时查当前已发布版本；传入时只查该版本。见 §5.4 |

### 5.4 历史版本查询（可选）

默认查询读取的是**当前已发布指针**指向的版本。若需要读取某个确定的历史版本（例如复现某天的结果），
可在请求体中传入 `datasetVersionId`：

```json
{
  "parameterValues": { "orderId": "MTX-S3-POC-20261219-001" },
  "filterTemplateIds": ["order-id-equals"],
  "sortTemplateIds": [],
  "pageNumber": 1,
  "pageSize": 10,
  "datasetVersionId": "version-5b2e8730aa1f4eb22aad901666ae6578"
}
```

行为约束（均已实现）：

| 情形 | 结果 |
|---|---|
| 省略 `datasetVersionId` | 查当前已发布版本（默认行为，与旧版本兼容） |
| 传入当前版本 ID | 结果与省略时**字节级一致** |
| 传入历史版本 ID | 只读该版本的 Manifest 与物理数据 |
| 版本 ID 不存在 | `404 DATASET_VERSION_NOT_FOUND`，**不回退**当前版本 |
| 版本存在但未发布 | 明确失败，**不回退**当前版本 |
| 版本属于另一个数据集 | `404 DATASET_VERSION_NOT_FOUND`（不泄露存在性） |
| 空白字符串 | `400` |

**验证边界（重要）**：「不存在版本」「跨数据集版本」「空白值」「显式当前版本 == 默认响应」「显式历史版本返回历史数据」
五个场景已经过**真实 HTTP 验证**（`platform-management:8083` 与 `data-service:8089` 的 `/internal/**` 入口）。
「未发布版本」与「缺 Manifest 版本」两个场景**未验证**——dev 环境全部版本均为 AVAILABLE 且各有 COMMITTED 发布记录，
制造这些条件需要破坏既有数据。详见 [E5-05 历史版本查询真实 HTTP 验收](../investigation/developer-edition/E5-05-historical-version-http-acceptance.md)。

**Gateway 对外路径未验证**：上述 HTTP 验收只覆盖内部 `/internal/**` 入口，**未**经 Gateway 的
`/api/datasets/...` 对外路径验证。业务接入前请与平台确认 Gateway 层行为。

### 5.1 `parameterValues` 支持的参数

当前 ODS v2 查询只接受一个参数：

| 参数名 | 类型 | 必填 | 约束 |
|---|---|---|---|
| `orderId` | string | 否 | 长度 ≤ 128；不得为 `null`；用于精确匹配订单号 |

- 参数为**可选**：不传时退化为全量分页查询
- 传入未登记的参数名会返回 `UNKNOWN_PARAMETER`
- 传入非字符串类型（如数字 `12345`）会返回 `INVALID_PARAMETER_TYPE`

### 5.2 `filterTemplateIds` 支持的模板

| 模板 ID | 作用 | 依赖参数 |
|---|---|---|
| `order-id-equals` | 按 `orderId` 精确匹配 | `orderId` |

- 最多使用 **1 个**过滤模板（`maxFilterCount=1`），超出返回 `TOO_MANY_FILTER`
- 传入未登记的模板 ID 返回 `UNKNOWN_FILTER_TEMPLATE`
- 同一模板重复传入返回 `DUPLICATE_FILTER`

### 5.3 排序限制

`sortTemplateIds` **必须为空数组**。该数据集未开放任何排序模板（`maxSortCount=0`），传入任意值都会返回 `TOO_MANY_SORT`。

如需稳定排序，请在业务侧对结果自行处理；或联系平台评估增加排序能力。

## 6. 响应结构说明

### 6.1 成功响应（HTTP 200）

```json
{
  "queryId": "ods-orders-v2.search",
  "queryVersion": "v1",
  "datasetId": "dataset.poc.ods-orders-v2",
  "datasetVersionId": "version-5b2e8730aa1f4eb22aad901666ae6578",
  "publicationId": "publication-5b2e8730aa1f4eb22aad901666ae6578",
  "pointerRevision": 1,
  "pageNumber": 1,
  "pageSize": 10,
  "rows": [
    { "field.order-id": "MTX-S3-POC-20261219-001" }
  ],
  "totalRows": 1
}
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `queryId` / `queryVersion` | string | 回显本次执行的查询定义 |
| `datasetId` | string | 回显数据集标识 |
| `datasetVersionId` | string | **本次查询命中的数据版本** |
| `publicationId` | string | 本次查询命中的发布记录 |
| `pointerRevision` | integer | 已发布指针版本号，单调递增 |
| `pageNumber` / `pageSize` | integer | 回显实际生效的分页参数 |
| `rows` | array | 数据行；可能为空数组 |
| `totalRows` | integer | **过滤后、分页前**的匹配总行数 |

### 6.2 行字段命名

行内的键是**契约中的字段 ID**，不是数据库列名：

| 响应键 | 含义 |
|---|---|
| `field.order-id` | 订单号 |

业务方解析时请按 `field.order-id` 取值，不要假设为 `orderId` 或 `order_id`。

### 6.3 空结果

查询不存在的订单时返回 **HTTP 200**，`rows` 为空数组，`totalRows` 为 0：

```json
{
  "queryId": "ods-orders-v2.search",
  "queryVersion": "v1",
  "datasetId": "dataset.poc.ods-orders-v2",
  "datasetVersionId": "version-5b2e8730aa1f4eb22aad901666ae6578",
  "publicationId": "publication-5b2e8730aa1f4eb22aad901666ae6578",
  "pointerRevision": 1,
  "pageNumber": 1,
  "pageSize": 10,
  "rows": [],
  "totalRows": 0
}
```

**"查不到"不是错误**。请以 `totalRows == 0` 判断无匹配，不要按 404 处理。

## 7. 分页与字段投影

### 7.1 分页

- `pageNumber` 从 1 开始
- 省略 `pageNumber` 默认 1，省略 `pageSize` 默认 10
- `pageSize` 上限 100，超出返回 `INVALID_PAGE_SIZE`
- `totalRows` 是**过滤后的总匹配数**，可据此计算总页数：`ceil(totalRows / pageSize)`
- 请求页码超出范围时返回空 `rows`，`totalRows` 仍为实际总数

### 7.2 字段投影

当前数据集只投影一个字段：`field.order-id`。

投影字段由 Query Definition 固定，**调用方无法指定**要返回哪些字段。这是刻意的设计：业务方不能通过参数改变查询的字段集合，避免绕过契约约束。

如需更多字段，需平台侧扩展契约与查询定义。

## 8. 超时与异常处理

### 8.1 超时

该查询定义的执行预算为 **10 秒**（`timeoutMillis=10000`）。

超时返回：

```json
{ "code": "QUERY_EXECUTION_TIMEOUT", "message": "Query execution exceeded its time budget" }
```

HTTP 状态码 **504**。

> 超时表示请求未在预算内完成，**不代表服务端已确认取消**。重试前请评估是否需要缩小查询范围。

### 8.2 重试建议

| 状态码 | 是否可重试 | 说明 |
|---|---|---|
| 400 | ❌ 不可 | 参数错误，重试结果相同 |
| 401 | ❌ 不可 | 凭证问题，需先修正凭证 |
| 404 | ❌ 不可 | 路径或查询定义不存在 |
| 409 | ❌ 不可 | 契约绑定冲突，需平台侧处理 |
| 502 | ⚠️ 谨慎 | 物理读取契约冲突，通常不可通过重试解决 |
| 503 | ✅ 可 | 认证服务暂不可用，建议指数退避 |
| 504 | ⚠️ 谨慎 | 超时，建议降低页大小或稍后重试 |

建议重试策略：对 503/504 最多重试 2–3 次，指数退避（1s、2s、4s），总耗时不超过 30 秒。

## 9. 错误码及处理建议

### 9.1 认证层（Gateway 返回）

| 错误码 | HTTP | 含义 | 处理建议 |
|---|---|---|---|
| `UNAUTHORIZED` | 401 | 缺少或无效凭证 | 检查 `X-Api-Key` 是否正确、是否已过期 |
| `AUTHENTICATION_UNAVAILABLE` | 503 | 认证服务不可用 | 稍后重试；持续失败联系平台 |
| `ROUTE_NOT_FOUND` | 404 | 路径未登记 | 检查 URL 路径与方法 |

### 9.2 查询层（Data Service 返回）

**参数校验类（400）**

| 错误码 | 含义 | 处理建议 |
|---|---|---|
| `UNKNOWN_PARAMETER` | 传入了未登记的参数名 | 只使用 `orderId` |
| `MISSING_PARAMETER` | 缺少必填参数 | 当前 `orderId` 为可选，一般不会出现 |
| `NULL_PARAMETER` | 参数值为 `null` | 传字符串或不传该参数 |
| `INVALID_PARAMETER_TYPE` | 参数类型不符（如传了数字） | 订单号必须为字符串 |
| `INVALID_PARAMETER_SIZE` | 参数超出长度限制 | 订单号长度 ≤ 128 |
| `NULL_PARAMETER_ITEM` | 数组参数含 `null` 元素 | 检查数组内容 |
| `AMBIGUOUS_PARAMETER_USAGE` | 同一参数被不同算子使用 | 当前数据集只开放一个算子，一般不会出现 |
| `DUPLICATE_FILTER` / `DUPLICATE_SORT` | 模板 ID 重复 | 去重 |
| `TOO_MANY_FILTER` / `TOO_MANY_SORT` | 超出模板数量上限 | 过滤最多 1 个；排序必须为 0 个（传 `[]`） |
| `UNKNOWN_FILTER_TEMPLATE` | 未登记的过滤模板 | 只使用 `order-id-equals` |
| `UNKNOWN_SORT_TEMPLATE` | 未登记的排序模板 | 当前先被数量上限拦截，返回 `TOO_MANY_SORT` |
| `INVALID_PAGE_NUMBER` | 页码小于 1 | 从 1 开始 |
| `INVALID_PAGE_SIZE` | 页大小非法 | 1–100 |

**资源与状态类**

| 错误码 | HTTP | 含义 | 处理建议 |
|---|---|---|---|
| `QUERY_DEFINITION_NOT_FOUND` | 404 | 查询定义版本不存在 | 检查 `queryId` / `queryVersion` |
| `DATASET_NOT_PUBLISHED` | 404 | 数据集尚无已发布版本 | 联系平台确认发布状态 |
| `QUERY_DEFINITION_NOT_EXECUTABLE` | 409 | 查询定义不可执行 | 联系平台 |
| `PUBLISHED_CONTRACT_BINDING_CONFLICT` | 409 | 查询绑定与已发布契约不匹配 | 联系平台 |
| `PHYSICAL_READER_UNAVAILABLE` | 503 | 物理读取器不可用 | 稍后重试 |
| `PHYSICAL_READER_CONTRACT_VIOLATION` | 502 | 物理数据与契约不一致 | 联系平台，**不要重试** |
| `QUERY_EXECUTION_TIMEOUT` | 504 | 超出执行预算 | 见 8.2 |

## 10. curl 调用示例

以下示例中的 API Key 为占位值，请替换为平台实际发放的凭证。

### 10.1 按订单号精确查询

```bash
curl -sS -X POST \
  'http://127.0.0.1:8081/api/datasets/dataset.poc.ods-orders-v2/queries/ods-orders-v2.search/versions/v1/execute' \
  -H 'Content-Type: application/json' \
  -H 'X-Api-Key: <your-key-id>.<your-secret>' \
  -d '{
    "parameterValues": { "orderId": "MTX-S3-POC-20261219-001" },
    "filterTemplateIds": ["order-id-equals"],
    "sortTemplateIds": [],
    "pageNumber": 1,
    "pageSize": 10
  }'
```

预期响应：`totalRows: 1`，`rows` 含该订单。

### 10.2 查询不存在的订单（空结果）

```bash
curl -sS -X POST \
  'http://127.0.0.1:8081/api/datasets/dataset.poc.ods-orders-v2/queries/ods-orders-v2.search/versions/v1/execute' \
  -H 'Content-Type: application/json' \
  -H 'X-Api-Key: <your-key-id>.<your-secret>' \
  -d '{
    "parameterValues": { "orderId": "ORDER-NOT-EXIST" },
    "filterTemplateIds": ["order-id-equals"],
    "sortTemplateIds": [],
    "pageNumber": 1,
    "pageSize": 10
  }'
```

预期响应：**HTTP 200**，`rows: []`，`totalRows: 0`。

### 10.3 全量分页查询（不带过滤）

```bash
curl -sS -X POST \
  'http://127.0.0.1:8081/api/datasets/dataset.poc.ods-orders-v2/queries/ods-orders-v2.search/versions/v1/execute' \
  -H 'Content-Type: application/json' \
  -H 'X-Api-Key: <your-key-id>.<your-secret>' \
  -d '{
    "parameterValues": {},
    "filterTemplateIds": [],
    "sortTemplateIds": [],
    "pageNumber": 1,
    "pageSize": 10
  }'
```

### 10.4 查询已发布版本信息

用于确认数据集当前的发布状态与指针版本：

```bash
curl -sS \
  'http://127.0.0.1:8081/api/datasets/dataset.poc.ods-orders-v2/published-version' \
  -H 'X-Api-Key: <your-key-id>.<your-secret>'
```

## 11. 业务开发人员接入注意事项

### 11.1 必须遵守

1. **不要把 API Key 写进代码仓库**。使用环境变量或配置中心注入。
2. **不要把 API Key 打进日志**。打印请求时请脱敏。
3. **不要直连 Data Service 端口**（8089）或 Doris。这些是内部接口，未经认证保护，且随时可能变更。
4. **按 `totalRows` 判断有无数据**，不要依赖 404。
5. **`sortTemplateIds` 必须传空数组**，当前不支持排序。

### 11.2 容易误解的点

| 误解 | 实际情况 |
|---|---|
| "查的是数据库实时数据" | 查的是**已发布快照**，可能有发布延迟 |
| "查不到应该返回 404" | 返回 200 + `rows: []` |
| "行字段名是 `orderId`" | 是 `field.order-id` |
| "可以指定返回哪些字段" | 投影字段由查询定义固定 |
| "可以用 `orderId` 做模糊匹配" | 只支持精确匹配（`EQUALS`） |
| "v2 和旧数据集是同一份数据的新版本" | 两个独立 Dataset，各自有独立发布指针 |

### 11.3 数据新鲜度判断

响应的 `datasetVersionId` 与 `pointerRevision` 标识本次查询命中的快照。若业务方缓存了结果，可用这两个字段判断快照是否更新：

- `pointerRevision` 变化 → 数据集有了新的发布
- `datasetVersionId` 变化 → 命中了不同的数据版本

### 11.4 安全边界

- Gateway 只暴露 `/api/**` 下的显式登记路由
- `/internal/**` 与 `/actuator/**` 不通过 Gateway 暴露
- 客户端自行提交的 `X-Caller-Id` 会被 Gateway 覆盖为认证后的可信值
- API Key 不会被转发给下游服务

## 12. 验证状态说明

本文档描述的接口行为来自以下验证：

| 验证类型 | 状态 | 说明 |
|---|---|---|
| 代码级核对 | ✅ 已完成 | 所有路径、字段、错误码取自当前代码 |
| 本地真实调用 | ✅ 已完成 | 经 Gateway + API Key 实际调用成功 |
| 本地真实 Doris | ✅ 已完成 | ODS v2 数据真实写入并查询验证 |
| **CI 自动化验证** | ❌ **未覆盖** | **CI 环境不含 Doris 服务** |

**重要说明**：当前 CI 的 Compose 配置只启动 `compose.infrastructure.yaml` 与 `compose.yaml`，不包含 Doris。因此 ODS v2 的真实端到端链路（含 Doris 读写）**仅在本地环境验证过，尚未纳入 CI 自动化验证**。

这意味着：本文档描述的接口在本地环境可用，但 CI 无法捕获 ODS v2 相关的回归。后续接入前建议与平台侧确认当前部署环境的验证状态。

## 13. 待确认事项

以下内容本文档无法从代码中完全确认，需与平台侧核实：

1. **生产环境地址与端口**。文档示例使用 `127.0.0.1:8081`，实际环境地址需平台提供。
2. **凭证发放流程**。代码中凭证通过配置文件注入，实际发放与轮换的运维流程未在代码中体现。
3. **查询延迟 SLA**。代码只定义了 10 秒执行预算，未定义端到端延迟承诺。
4. **数据集覆盖范围**。当前只有 ODS v2 订单数据集支持按订单号查询，其他业务域尚未开放。
