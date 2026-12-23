# E3-01-03：非 NULL 金额的真实 ODS → DWD 链路验证

> 文档类型：**执行记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E3-01-02 契约修复与 DWD 闭环](E3-01-02-ods-contract-fix-and-dwd-publication.md)
> 结论：**PASS** —— 四个金额字段在非 NULL 情况下完整往返

## 1. 执行前核验

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `90e7819c4051c5d94e1f02e5c2f9c1b4e1fd856f` |
| 工作区 | **28 个未提交文件**（E3-01 + E3-01-02 全部保留；默认 `git status` 折叠为 27 行） |
| ODS 基线 | 5 行 |
| DWD 基线 | 4 行 |

---

## 2. 合成订单与金额值

**新订单号**：`E3C-3D8B3C6852ED`（避免历史幂等冲突）

四个金额字段全部设置非 NULL 合成值，单位与含义明确：

| 字段 | 值（分） | 换算 | 含义 |
|---|---|---|---|
| `online_payment_cent` | **23456** | 234.56 元 | 用户在线支付金额 |
| `poi_receive_cent` | **18000** | 180.00 元 | 商家应收金额 |
| `logistics_fee_cent` | **650** | 6.50 元 | 配送费 |
| `platform_service_fee_cent` | **789** | 7.89 元 | 平台服务费 |

其他字段：`total=234.56`、`originalPrice=280.00`、`shippingFee=6.50`、`item_count=6`、`status=4`（官方「商家已接单」）。

**签名**：使用现有 `MeituanSignatureVerifier` 契约（参数名排序 → `url?joined+secret` → MD5），
未关闭验签。

---

## 3. 逐项验收结果

| # | 验收项 | 结果 | 证据 |
|---|---|---|---|
| 1 | 回调签名验证成功 | **PASS** | `HTTP 200 {"data":"ok"}`，`signature_status=VERIFIED` |
| 2 | Ingestion / Kafka / Task / Worker | **PASS** | ODS 行写入，任务创建并执行 |
| 3 | Doris ODS 四字段实际写入正确 | **PASS** | 见 §4.1 |
| 4 | 四字段未被当成 JSON 数字导致解析失败 | **PASS** | ODS 写入成功，**无** `OUTPUT_ROW_FIELD_REQUIRED` |
| 5 | ODS → DWD 转换成功 | **PASS** | DWD 行写入 |
| 6 | DWD 金额与 ODS 一致 | **PASS** | 见 §4.2 逐字段对比 |
| 7 | Manifest / Validation / Publication / Pointer | **PASS** | 见 §5 |
| 8 | Data Service 查询到 DWD | **PASS** | 见 §5.4 |
| 9 | 完整 ID 证据 | **PASS** | 见 §5.1 |

### 3.1 第 4 项是本任务的核心验证

L6 修复前，4 个 `Long` 字段非 NULL 时会序列化为 JSON **数字**，
`ClaimOutputContentParser` 只接受 `isTextual()` → 抛
`ODS_MEITUAN_ORDER_OUTPUT_ROW_FIELD_REQUIRED`。

**本次实测**：4 个字段全部非 NULL，ODS **写入成功**，Worker 无该错误。
这是 L6 修复在真实 dev 环境的端到端确认，而非仅单元测试。

---

## 4. Doris 实际数据

### 4.1 ODS 行

```
task_id                    83af9cc5038143df8a2592a5f0fe0dad
attempt_id                 139bf42393b44723a623d12ff6168547
order_id                   E3C-3D8B3C6852ED
raw_status                 4
total_amount_yuan          234.56
original_amount_yuan       280.00
shipping_fee_yuan          6.50
online_payment_cent        23456
poi_receive_cent           18000
logistics_fee_cent         650
platform_service_fee_cent  789
item_count                 6
```

### 4.2 ODS 与 DWD 逐字段对比（同一 SQL 查询）

```
type  order_id              online  poi_recv  logistics  platform  item  total
ODS   E3C-3D8B3C6852ED      23456   18000     650        789       6     234.56
DWD   E3C-3D8B3C6852ED      23456   18000     650        789       6     234.56
```

**四列完全一致，无精度损失、无单位混淆、无 NULL 误转。**

### 4.3 DWD 行完整内容

```
task_id                    ddfa568ac83f4646bd6231698064903e
attempt_id                 049a1bb55f9e45d392d16f71bbe0aa27
order_id                   E3C-3D8B3C6852ED
raw_status                 4
order_status               ACCEPTED
status_mapping_evidence    VERIFIED_OFFICIAL
total_amount_yuan          234.56
original_amount_yuan       280.00
shipping_fee_yuan          6.50
online_payment_cent        23456
poi_receive_cent           18000
logistics_fee_cent         650
platform_service_fee_cent  789
item_count                 6
source_task_id             83af9cc5038143df8a2592a5f0fe0dad
source_attempt_id          139bf42393b44723a623d12ff6168547
source_raw_payload_sha256  1b0139b5ff01a4b38675bf9ae643bddf12ea03e29c0bddc58b26df460394f7e0
```

**额外验证**：`raw_status=4` → `order_status=ACCEPTED` + `evidence=VERIFIED_OFFICIAL`
（与 `status=2 → UNVERIFIED + CONFLICT` 形成对照，证明状态映射按证据分级工作）。

---

## 5. 完整链路证据

### 5.1 关键 ID

| 项 | 值 |
|---|---|
| 合成订单号 | `E3C-3D8B3C6852ED` |
| ODS Task ID | `83af9cc5038143df8a2592a5f0fe0dad` |
| ODS Attempt ID | `139bf42393b44723a623d12ff6168547` |
| ODS 行内容摘要 | `1d03d663c710e498c3a9ce799aefa02f50b70ce992e967aec32efed60bb49c70` |
| Ingestion Record ID | `1d7c5106-fca8-49bb-9fab-3be84734eb6a` |
| DWD Task ID | `ddfa568ac83f4646bd6231698064903e` |
| DWD Attempt ID | `049a1bb55f9e45d392d16f71bbe0aa27` |
| Accepted Event ID | `c470eabb-19c6-4a9e-b6a7-4013ccf46453` |
| Write Intent ID | `0c3de825957742eb807363ecd0747dc2` |
| Manifest Digest | `f5d5b71b0f3d4413e050338c4a153e687fa3ae0eb79c8a434c638b53e0d48718` |
| Publication ID | `publication-f7fb237776828459d201c074156b47b9` |
| Dataset Version ID | `version-f7fb237776828459d201c074156b47b9` |
| **Pointer Revision** | **2** |

### 5.2 Manifest / Validation / Publication

| 环节 | 结果 |
|---|---|
| Write Intent | `0c3de825957742eb807363ecd0747dc2` |
| Manifest 登记 | `HTTP 200` |
| Validation | `HTTP 200` |
| Prepare Publication | `publication-f7fb237776828459d201c074156b47b9` |
| Publish | `HTTP 200`，`pointerRevision=2` |

### 5.3 Pointer

```json
{"pointerRevision": 2,
 "publicationId": "publication-f7fb237776828459d201c074156b47b9"}
```

> 注：`pointerRevision=2` 是因为 E3-01-02 已发布过 revision=1（NULL 数据）。
> 本次是非 NULL 数据的第二次发布，符合预期。

### 5.4 Data Service 查询响应

**请求**
```
POST /internal/datasets/dataset.example.dwd-meituan-order/queries/dwd-meituan-orders.search/versions/v1/execute
{"parameterValues":{"orderId":"E3C-3D8B3C6852ED"},
 "filterTemplateIds":["order-id-equals"],"sortTemplateIds":[],
 "pageNumber":1,"pageSize":10}
```

**响应（关键字段）**
```json
{
  "queryId": "dwd-meituan-orders.search",
  "pointerRevision": 2,
  "totalRows": 1,
  "rows": [{
    "field.order-id": "E3C-3D8B3C6852ED",
    "field.raw-status": "4",
    "field.order-status": "ACCEPTED",
    "field.status-mapping-evidence": "VERIFIED_OFFICIAL",
    "field.total-amount-yuan": 234.56,
    "field.original-amount-yuan": 280.00,
    "field.shipping-fee-yuan": 6.50,
    "field.online-payment-cent": 23456,
    "field.poi-receive-cent": 18000,
    "field.logistics-fee-cent": 650,
    "field.platform-service-fee-cent": 789,
    "field.item-count": 6,
    "field.source-task-id": "83af9cc5038143df8a2592a5f0fe0dad",
    "field.source-attempt-id": "139bf42393b44723a623d12ff6168547",
    "field.source-raw-payload-sha256": "1b0139b5..."
  }]
}
```

**四个金额字段在查询响应中均为 JSON 数字**（契约声明为 LONG），值正确。
**来源追溯三字段完整返回**。

---

## 6. 数据保全

| 表 | 验证前 | 验证后 |
|---|---|---|
| `ods_meituan_order` | 5 | **6** |
| `dwd_meituan_order` | 4 | **5** |

**未清理任何历史数据**（包括此前 4 行 DWD 与 5 行 ODS）。

---

## 7. 过程中观察到的无关错误

Worker 日志出现一次：

```
ODS_ROW_CONTENT_DIGEST_MISMATCH
  at OdsRowInputResolver.resolve(OdsRowInputResolver.java:79)
```

**判定为历史僵尸任务失败，与本次无关**：
- 该错误发生在 `resolveInputs()` 的摘要比对阶段
- 原因是残留的 RUNNING work item（`ac1f38b1`/`3086a049`/`83075ce7` 等）用旧的 `inputRef.version` 重试
- 本次新任务 `ddfa568a...` 摘要匹配，**执行成功**
- **未修改任何代码**

按任务要求「不处理其他遗留问题」，该僵尸任务未清理。

---

## 8. 范围遵守

| 限制 | 状态 |
|---|---|
| 不修改表结构 | **未修改** |
| 不清理历史数据 | **未清理**（ODS 6 / DWD 5） |
| 不处理其他遗留问题 | **未处理**（僵尸任务保留） |
| 不执行 Git commit / push | **未执行**（29 个文件保持未提交） |
| 不进入 Payment / Refund / E3-02 | **未进入** |
| 未盲目修改代码 | **未修改** |

---

## 9. Git 状态

| 项 | 值 |
|---|---|
| HEAD | `90e7819c4051c5d94e1f02e5c2f9c1b4e1fd856f`（未变） |
| 未提交变更 | **29 个文件**（执行前 28 个 + 本报告；`git status` 折叠为 28 行） |
| 提交/推送 | **无** |

---

## 10. 结论

# PASS

| 验收项 | 结果 |
|---|---|
| 签名验证 | **PASS** |
| Ingestion / Kafka / Task / Worker | **PASS** |
| ODS 四字段非 NULL 写入 | **PASS** |
| **未因 JSON 数字导致解析失败** | **PASS**（L6 修复端到端确认） |
| ODS → DWD 转换 | **PASS** |
| DWD 金额与 ODS 一致 | **PASS**（逐字段相同） |
| Manifest / Validation / Publication / Pointer | **PASS**（revision=2） |
| Data Service 查询 | **PASS** |
| 完整 ID 证据 | **PASS** |

**核心结论**：E3-01-02 的 L6 修复（4 个金额字段 `Long` → `String`）
**在真实 dev 环境、非 NULL 数据下得到端到端确认**。

此前 E3-01-02 的遗留项 L5（「非 NULL 场景只在单元测试验证」）**现已闭合**。

所有服务已停止。等待确认。
