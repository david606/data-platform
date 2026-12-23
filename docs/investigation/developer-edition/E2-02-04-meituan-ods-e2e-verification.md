# E2-02-04：美团 ODS 端到端链路重新验证（真实 dev）

> 文档类型：**执行记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E2-02-01 前置核验](E2-02-01-meituan-e2e-prerequisites.md)、[E2-02-03 契约修复](E2-02-03-meituan-ods-output-contract-fix.md)
> 结论：**PASS** —— 美团 ODS 全链路首次在真实 dev 环境贯通

## 1. 环境与基线

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `c612e30e44d14fdf211817ba857cc43b50053223` |
| dev MySQL | `192.168.1.50:3306` |
| dev Doris | `192.168.1.50:9030` / `data_platform_poc` |
| dev Kafka | `192.168.1.51:9092` |
| 验证前 `ods_meituan_order` 行数 | **1**（VERIFY-08 遗留） |

**合成数据声明**：全部使用合成订单与合成签名密钥，无真实 PII、无真实美团回调。

---

## 2. 端到端结果

| # | 环节 | 结果 | 证据 |
|---|---|---|---|
| 1 | 美团回调接收 | **PASS** | `HTTP 200 {"data":"ok"}`，`signature_status=VERIFIED` |
| 2 | 原始报文留存 | **PASS** | `ingestion_id=e078d511-05a2-47ea-bdc6-1e2e049dbbdc` |
| 3 | Kafka → Task Control | **PASS** | `disposition=TASK_CREATED` |
| 4 | Task / Attempt | **PASS** | 见 §3 |
| 5 | Worker 读取原始报文 | **PASS** | SEC-01 认证生效（有令牌 200 / 无令牌 401） |
| 6 | Executor 输出经生产解析器 | **PASS** | 无 `OUTPUT_ROW_FIELD_REQUIRED` |
| 7 | Worker 执行结果 | **PASS** | `outcome=SUCCEEDED`，`work_status=RESULT_REPORTED` |
| 8 | Doris ODS 写入 | **PASS** | 1 行 → **2 行** |
| 9 | Manifest | **PASS** | `OUTPUT_REGISTERED` |
| 10 | Validation | **PASS** | `result=PASSED` |
| 11 | Publication | **PASS** | `COMMITTED` |
| 12 | Pointer | **PASS** | **`pointerRevision=1`** |
| 13 | Data Service 查询 | **PASS** | `HTTP 200`，返回完整订单，NULL 为 JSON `null` |

---

## 3. 关键 ID

| 项 | 值 |
|---|---|
| 合成订单号 | `E2E02D-FC372791BD4C` |
| Ingestion ID | `e078d511-05a2-47ea-bdc6-1e2e049dbbdc` |
| Task ID | `b53849cefd1247759561922736400af9` |
| Attempt ID | `9fb27a588d624e1892d4205d10ddebf5` |
| Fencing Token / Claim Generation | `1` / `1` |
| Accepted Event ID | `7736c6d0-126b-412f-8f37-da702f148776` |
| Write Intent ID | `028c954d22e74400a1d1cdf025df29a9` |
| Manifest ID | `6dcb4971866ba45fb732786de9887b17` |
| Manifest Digest | `c87b0703d3b9e0013de6c0fbb738f21b981614c38591acb31c32b2d2b1f2e87f` |
| Validation Run ID | `f63eab0b065849f0b38902287670e20f` |
| Publication ID | `publication-b9713b40b89607b0b54e28c08dd54729` |
| Dataset Version ID | `version-b9713b40b89607b0b54e28c08dd54729` |
| Pointer Revision | `1` |
| Contract Digest | `8017314a1b66084108ca9f3c6921a644b61d8d03ce5937ab42c372638132dc8f` |

---

## 4. Doris 实际记录

```
task_id                     b53849cefd1247759561922736400af9
attempt_id                  9fb27a588d624e1892d4205d10ddebf5
order_id                    E2E02D-FC372791BD4C
callback_type               441
source_app_id               10001
poi_code                    2000001
poi_name                    E2E02D合成门店
raw_status                  2
raw_pay_type                2
total_amount_yuan           123.45
original_amount_yuan        150.00
shipping_fee_yuan           5.50
online_payment_cent         NULL
poi_receive_cent            NULL
logistics_fee_cent          NULL
platform_service_fee_cent   NULL
item_count                  5
order_created_at            2026-12-23T03:26:21Z
source_event_at             2026-12-23T03:28:21Z
source_updated_at           2026-12-23T03:28:21Z
input_ref                   ingestion-record/e078d511-05a2-47ea-bdc6-1e2e049dbbdc/raw-payload
```

**关键验证点**：

| 项 | 说明 |
|---|---|
| `item_count = 5` | E2-02-03 修复生效（发送 5 个商品） |
| 4 个 `*_cent` 全为 `NULL` | 来源未提供，未被读成 0 |
| `*_yuan` 与 `*_cent` 并存 | 未混淆单位 |

### 行数变化

| 表 | 验证前 | 验证后 |
|---|---|---|
| `ods_meituan_order` | 1 | **2** |
| `ods_order_poc` | 1 | 1（未变） |
| `ods_payment_poc` | 0 | 0（未变） |
| `poc_events` | 0 | 0（未变） |

---

## 5. Data Service 查询

**请求**

```
POST /internal/datasets/dataset.example.meituan-order/queries/meituan-orders.search/versions/v1/execute
Content-Type: application/json

{
  "parameterValues": {"orderId": "E2E02D-FC372791BD4C"},
  "filterTemplateIds": ["order-id-equals"],
  "sortTemplateIds": [],
  "pageNumber": 1,
  "pageSize": 10
}
```

**响应（关键字段）**

```json
{
  "queryId": "meituan-orders.search",
  "queryVersion": "v1",
  "datasetId": "dataset.example.meituan-order",
  "datasetVersionId": "version-b9713b40b89607b0b54e28c08dd54729",
  "publicationId": "publication-b9713b40b89607b0b54e28c08dd54729",
  "pointerRevision": 1,
  "totalRows": 1,
  "rows": [{
    "field.order-id": "E2E02D-FC372791BD4C",
    "field.total-amount-yuan": 123.45,
    "field.item-count": 5,
    "field.online-payment-cent": null,
    "field.poi-receive-cent": null,
    "field.logistics-fee-cent": null,
    "field.platform-service-fee-cent": null
  }]
}
```

**NULL 以 JSON `null` 返回**，未被读成 0。

---

## 6. 验证过程中发现的两个配置阻塞

| # | 阻塞 | 根因 | 处理 |
|---|---|---|---|
| B1 | Write Intent 返回 `500 ContractVersionNotFoundException: example.meituan-order/v1` | `PLATFORM_POC_BOOTSTRAP_ENABLED` 未启用，契约未注册到 DB | 设为 `true` 后重启 platform-management，契约自动登记并发布 |
| B2 | Manifest 登记失败 | `PLATFORM_MANIFEST_REGISTRATION_ENABLED` 未启用，`ManifestRegistrationController` 未装配 | 设为 `true` |

**两者均为运行时配置，未修改任何代码或仓库文件**（仅追加到临时 env 脚本）。

配置项的定性与处理结论见 [E2-02-05](E2-02-05-meituan-ods-example-closeout.md) §3。

---

## 7. 遗留事项

| # | 事项 | 说明 |
|---|---|---|
| L1 | 历史 RUNNING work item | `ac1f38b1`、`3086a049` 为 E2-02-02 遗留（进程被杀导致 lease 过期），**本次未清理**，不影响验证 |
| L2 | 数据集 bootstrap 副作用 | 本次注册了 `dataset.example.meituan-order` 契约到 `dataset_read_contract`，属预期 |
| L3 | 配置未固化 | 两个开关仅存在于临时 env 脚本，未写入 `.env.dev` —— 见 E2-02-05 §3 结论 |

---

## 8. 结论

# PASS

美团 ODS 端到端链路（回调 → Ingestion → Kafka → Task Control → Worker → Doris → Manifest → Validation → Publication → Pointer → Data Service）**首次在真实 dev 环境完整贯通**。

E2-02-03 的 `item_count` 类型修复经实际数据验证有效。
