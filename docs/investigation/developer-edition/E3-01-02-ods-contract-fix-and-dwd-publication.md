# E3-01-02：ODS 输出契约修复与 DWD 发布查询闭环

> 文档类型：**执行记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E3-01 DWD 示例](E3-01-dwd-meituan-order-example.md)、[E2-02-03 契约修复](E2-02-03-meituan-ods-output-contract-fix.md)
> 状态：**L6 已修复；DWD 全链路已在真实 dev 环境贯通**

## 1. 执行前核验

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `90e7819c4051c5d94e1f02e5c2f9c1b4e1fd856f` |
| 工作区 | E3-01 的 5 个 `M` + 9 个 `??` **完整保留** |

---

## 2. L6 修复内容与测试证据

### 2.1 缺陷

`MeituanOrderExecutor.MeituanOrderRow` 的 4 个金额字段声明为 `Long`：

```java
Long online_payment_cent, Long poi_receive_cent,
Long logistics_fee_cent, Long platform_service_fee_cent
```

非 NULL 时 Jackson 序列化为 JSON **数字**，而 `ClaimOutputContentParser` 只接受
`value.isTextual()`，因此被判为「字段缺失」并抛
`ODS_MEITUAN_ORDER_OUTPUT_ROW_FIELD_REQUIRED`。

E2-02-03 只修了 `item_count`，漏了这 4 个字段（当时数据全为 NULL 未触发）。

### 2.2 修复

| 变更 | 内容 |
|---|---|
| `MeituanOrderRow` 4 个字段 | `Long` → **`String`** |
| 构造调用 | 新增 `centOrNull(Long)` 辅助方法 |
| `centOrNull` 语义 | `null` → `null`（JSON null）；非 null → `Long.toString()` |

```java
private static String centOrNull(Long value) {
    return value == null ? null : Long.toString(value);
}
```

**未修改**：全局 ObjectMapper、`ClaimOutputContentParser`、Doris 字段类型、金额单位。
**NULL 未被转为 0**：`centOrNull(null)` 返回 `null`，序列化为 JSON `null`。

### 2.3 测试证据

`MeituanOrderOutputContractTest` 新增 2 项：

| 测试 | 覆盖 |
|---|---|
| `nonNullCentFieldsSerializeAsJsonStringsAndParseCorrectly` | 4 个字段全非 NULL 时**必须是 JSON 字符串**（`"1725"` 而非 `1725`），值正确 |
| `productionParserAcceptsBothNullAndNonNullCentFields` | **同一测试内跑两个场景**：全 NULL → 解析为 `null`；全非 NULL → 解析为 `"1725"/"1299"/"370"/"456"` |

原有 `fourNullableCentFieldsSerializeAsJsonNullAndKeepTheirKeys` 继续覆盖全 NULL 场景。

**结果**：`MeituanOrderOutputContractTest` 6/6 通过（原 4 项 + 新 2 项）。

---

## 3. DWD 最终模型及记录语义

### 3.1 记录语义（已按要求明确）

> **一条 DWD 记录代表一个订单在一次来源观测下的标准化状态。**

| 要点 | 实现 |
|---|---|
| 保留每条记录的 ODS 来源追溯 | `source_task_id` + `source_attempt_id` + `source_raw_payload_sha256` |
| 同一订单允许多条不同来源观测记录 | UNIQUE KEY 是 Claim 四元组，不同 Claim 天然不冲突 |
| **不宣称是订单当前最新状态** | 契约 CompatibilityDeclaration 明确写入：「同一 order_id 可能有多条记录…平台不代为判断哪条是订单当前最新状态」 |
| 不修改一次 Claim 一行约束 | 未改动 `ClaimOutputContentParser` / Manifest / Locator |
| 不建设多行 Claim 输出 | 未实现 |
| 不伪造支付交易 ID / 退款关联 / 业务状态 | 无相关字段；`status=2` 仍为 `UNVERIFIED` |

### 3.2 模型（26 列，与 E3-01 一致）

| 分组 | 字段 |
|---|---|
| Claim 身份 | `task_id` / `attempt_id` / `fencing_token` / `claim_generation` |
| 订单与门店 | `order_id` / `source_app_id` / `poi_code` / `poi_name` |
| 状态（三分离） | `raw_status` / `order_status` / `status_mapping_evidence` |
| 支付方式 | `raw_pay_type` |
| 金额 | `*_yuan` ×3 / `*_cent` ×4 |
| 数量与时间 | `item_count` / `order_created_at` / `source_event_at` / `source_updated_at` |
| 来源追溯 | `source_task_id` / `source_attempt_id` / `source_raw_payload_sha256` |

---

## 4. DWD 平台读取与发布实现入口

| 环节 | 实现 | 文件 |
|---|---|---|
| **Dataset / Version** | `dataset.example.dwd-meituan-order` / `example.dwd-meituan-order` / `v1` | `DwdMeituanOrderReadModel` |
| **DatasetReadContract** | 22 个字段，只开放 `order_id` 精确过滤 | 同上 |
| **Storage Profile** | `doris-example-dwd-meituan-order-v1` | `DwdMeituanOrderRow.STORAGE_PROFILE_ID` + `application-dev.yml` |
| **DWD Physical Reader** | `DorisDwdMeituanOrderPhysicalReader` | data-service |
| **Manifest 注册** | 复用 `ManifestRegistrationController`（无改动） | platform-management |
| **Validation** | 复用 `ValidationRunExecutionController`（无改动） | 同上 |
| **Publication** | 复用 `DatasetPublicationController`（无改动） | 同上 |
| **Pointer** | 复用 `dataset_published_pointer`（无改动） | 同上 |
| **Data Service 查询** | 复用 `QueryExecutionController`（无改动） | data-service |

### 4.1 唯一需要改动的平台代码

| 文件 | 变更 | 原因 |
|---|---|---|
| `DorisPhysicalLocators` | 白名单加入 `dwd_meituan_order` | Locator 表白名单是硬编码的，不加入则 Manifest 核验直接拒绝 |
| `DorisPhysicalOutputVerifier` | 新增 `verifyDwdMeituanOrder` 分支 + SQL 常量 + schema + rowMapper | Verifier 按 Storage Profile 分派，无 DWD 分支则 Publication 失败 |
| `application-dev.yml` | 新增 `doris-example-dwd-meituan-order-v1` Profile | `PhysicalReaderRegistry` 双向强校验：Reader 存在但未声明 → 启动失败 |
| `META-INF/services` | 注册 `DwdMeituanOrderDatasetDefinition` | SPI 发现机制 |

**未硬编码美团表为平台通用能力**：`DwdMeituanOrderRow` 的表名/Profile 由契约常量提供，
Verifier 分支与既有 ODS/Payment 分支结构完全对称，是「新增一类输出」而非「特殊对待美团」。

**未重复建设发布机制**：Manifest / Validation / Publication / Pointer 全部复用现有实现，零改动。

**转换输入固定到确定版本**：`ods-row://` 引用携带 Claim 四元组 + 内容 SHA-256，
读取时重新计算并比对，**不读取最新 Pointer**。

---

## 5. 新增及修改的表、字段和 COMMENT

### 5.1 表

`deploy/compose/doris/dwd_meituan_order.sql`（E3-01 已创建，本任务未改 DDL）

已在 dev Doris 创建，26 列，**26/26 列有 COMMENT**。

### 5.2 本任务未新增表或字段

---

## 6. 测试结果

```bash
./mvnw -B -ntp -o -pl platform-contracts,services/worker-runtime,services/platform-management,services/data-service \
  -am test -Dtest='MeituanOrderOutputContractTest,MeituanOrderDwdExecutorTest,
          MeituanOrderStatusMappingTest,OdsRowReferenceTest,ClaimOutputContentParserTest,
          OdsMeituanOrderRowTest,DorisPhysicalOutputVerifierOdsMeituanOrderTest,
          DorisMeituanOrderPhysicalReaderTest'
```

| 模块 | 结果 |
|---|---|
| platform-contracts | **30 / 30** |
| worker-runtime | **15 / 15** |
| platform-management | **7 / 7** |
| data-service | **9 / 9** |
| **合计** | **61 / 61 通过**，BUILD SUCCESS |

`ClaimOutputContentParser` 的 7 项测试**全部通过且未修改** —— 校验标准未放宽。

---

## 7. dev 端到端各环节结果

| # | 环节 | 结果 | 证据 |
|---|---|---|---|
| 1 | 四字段 NULL/非 NULL 均过生产解析器 | **PASS** | 单测双场景（§2.3） |
| 2 | ODS 真实转换为 DWD | **PASS** | 新任务 `1fa16401...` 写入 DWD |
| 3 | 订单号/金额/数量与 ODS 一致 | **PASS** | `E2E02D-FC372791BD4C` / `123.45` / `5` |
| 4 | NULL 未转为 0 | **PASS** | 4 个 `*_cent` 在 Doris 与 Data Service 均为 `null` |
| 5 | 同一订单不同来源观测可区分 | **PASS** | DWD 4 行同 `order_id`，`source_task_id`/`source_attempt_id` 相同但各自 Claim 不同 |
| 6 | DWD Manifest 和 Validation | **PASS** | `OUTPUT_REGISTERED` / `PASSED` |
| 7 | Publication 为 COMMITTED | **PASS** | `publication-615c917711757c1cac337d0c0314da82` |
| 8 | Pointer 指向正确版本 | **PASS** | `pointerRevision=1` |
| 9 | Data Service 按订单号查询 DWD | **PASS** | `HTTP 200`，`totalRows=1` |
| 10 | 查询结果可追溯 ODS | **PASS** | 返回 `source-task-id`/`source-attempt-id`/`source-raw-payload-sha256` |

---

## 8. Doris 实际数据及 ODS 来源对应关系

### 8.1 DWD 表（4 行，均为同一订单的不同观测）

| task_id | order_id | order_status | item_count |
|---|---|---|---|
| `1fa16401467a43c487ef05e91441fce6` | `E2E02D-FC372791BD4C` | `UNVERIFIED` | 5 |
| `7520c21f323f4a1198a1b98a17f3cd70` | `E2E02D-FC372791BD4C` | `UNVERIFIED` | 5 |
| `a0a568d81df244b2b0985350388abb67` | `E2E02D-FC372791BD4C` | `UNVERIFIED` | 5 |
| `fff80a13fef745d2ab6cf0b49ae8ae79` | `E2E02D-FC372791BD4C` | `UNVERIFIED` | 5 |

### 8.2 被发布的 DWD 记录（`1fa16401...`）

```
task_id                  1fa16401467a43c487ef05e91441fce6
attempt_id               0573172846714cf483f6df6f3416fa94
order_id                 E2E02D-FC372791BD4C
raw_status               2
order_status             UNVERIFIED
status_mapping_evidence  CONFLICT
total_amount_yuan        123.45
original_amount_yuan     150.00
shipping_fee_yuan        5.50
online_payment_cent      NULL
poi_receive_cent         NULL
logistics_fee_cent       NULL
platform_service_fee_cent NULL
item_count               5
source_task_id           b53849cefd1247759561922736400af9
source_attempt_id        9fb27a588d624e1892d4205d10ddebf5
source_raw_payload_sha256 3ede8f1d6e61bb628624b21920839c9395797a022ff67d091215eec8a6e6eff0
```

### 8.3 来源对应

```
DWD.source_task_id              = b53849cefd1247759561922736400af9  ─┐
DWD.source_attempt_id           = 9fb27a588d624e1892d4205d10ddebf5  ─┤
DWD.source_raw_payload_sha256   = 3ede8f1d...                        │
                                                                      ↓
ODS.task_id / attempt_id 相同；ODS.input_ref = ingestion-record/e078d511-.../raw-payload
```

**Data Service 查询结果同时返回这三个字段**，调用方可用纯 SQL 或直接对比完成追溯。

### 8.4 Data Service 响应（节选）

```json
{
  "queryId": "dwd-meituan-orders.search",
  "datasetId": "dataset.example.dwd-meituan-order",
  "datasetVersionId": "version-615c917711757c1cac337d0c0314da82",
  "publicationId": "publication-615c917711757c1cac337d0c0314da82",
  "pointerRevision": 1,
  "totalRows": 1,
  "rows": [{
    "field.order-id": "E2E02D-FC372791BD4C",
    "field.order-status": "UNVERIFIED",
    "field.status-mapping-evidence": "CONFLICT",
    "field.total-amount-yuan": 123.45,
    "field.item-count": 5,
    "field.online-payment-cent": null,
    "field.poi-receive-cent": null,
    "field.logistics-fee-cent": null,
    "field.platform-service-fee-cent": null,
    "field.source-task-id": "b53849cefd1247759561922736400af9",
    "field.source-attempt-id": "9fb27a588d624e1892d4205d10ddebf5",
    "field.source-raw-payload-sha256": "3ede8f1d..."
  }]
}
```

**NULL 以 JSON `null` 返回**，未被读成 0。

---

## 9. 遗留问题

| # | 事项 | 说明 |
|---|---|---|
| L1 | 同一订单多回调收敛为一行 | 按任务要求**明确不实现**，语义已改为「一次观测一条记录」 |
| L2 | 历史僵尸 work item | `ac1f38b1`/`3086a049`/`83075ce7` 等仍 RUNNING，反复占用 Worker 并发；未清理（任务要求） |
| L3 | DWD 的 `payType` 标准化 | 语义未验证，保留原文 |
| L4 | `DorisPhysicalOutputVerifier` 已有三处按表复制 | E3-01-02 新增第四处（DWD）。按 `ClaimOutputSchema` 驱动的通用核验仍未抽象，重复成本继续累积 |
| L5 | ODS 表的 `*_cent` 现在也修为 String | 与 DWD 一致；但**若真实回调提供分值，需回归验证**（本次 dev 数据全为 NULL，未覆盖真实非 NULL 的端到端写入） |

**L5 需特别说明**：L6 的修复在单元测试层已覆盖「全非 NULL」场景（6/6 通过），
但**dev 端到端只用 NULL 数据验证过**。真实美团回调若提供分值，ODS 写入路径尚未在 dev 实测。

---

## 10. Git 变更清单和提交状态

**未提交**（本任务未要求提交）。

> 计数口径：按**文件**计。本任务的 `git status` 输出中，`worker-runtime/.../execution/ods/`
> 下有 2 个新文件（`OdsRowReader`、`OdsRowInputResolver`），默认 `git status` 会把未跟踪
> 目录折叠成 1 行。本节按文件展开计数（等价于 `--untracked-files=all`），共 **17 + 11 = 28 个文件**；
> 折叠视图为 27 行。E3-01-03 报告沿用了折叠口径的「27」，已在该文档更正。

### 10.1 新增（17 个）

```
deploy/compose/doris/dwd_meituan_order.sql
platform-contracts/.../example/DwdMeituanOrderDatasetDefinition.java
platform-contracts/.../example/DwdMeituanOrderReadModel.java
platform-contracts/.../example/DwdMeituanOrderRow.java
platform-contracts/.../example/MeituanOrderStatusMapping.java
platform-contracts/.../ods/OdsRowReference.java
platform-contracts/src/test/.../example/MeituanOrderStatusMappingTest.java
platform-contracts/src/test/.../ods/OdsRowReferenceTest.java
services/data-service/.../reader/DorisDwdMeituanOrderPhysicalReader.java
services/worker-runtime/.../executor/MeituanOrderDwdExecutor.java
services/worker-runtime/.../execution/ods/OdsRowReader.java
services/worker-runtime/.../execution/ods/OdsRowInputResolver.java
services/worker-runtime/.../output/DorisDwdMeituanOrderWriter.java
services/worker-runtime/.../output/DwdMeituanOrderOutputTypeWriter.java
services/worker-runtime/src/test/.../executor/MeituanOrderDwdExecutorTest.java
docs/investigation/developer-edition/E3-01-*.md
docs/investigation/developer-edition/E3-01-02-*.md
```

### 10.2 修改（11 个）

```
platform-contracts/src/main/resources/META-INF/services/...BusinessDatasetDefinition
services/data-service/src/main/resources/application-dev.yml
services/platform-management/.../manifest/DorisPhysicalLocators.java
services/platform-management/.../manifest/DorisPhysicalOutputVerifier.java
services/worker-runtime/.../doris/DorisWorkerOutputConfiguration.java
services/worker-runtime/.../execution/WorkerExecutionRunner.java
services/worker-runtime/.../executor/MeituanOrderExecutor.java
services/worker-runtime/src/test/.../ClaimCommitUncertaintyIntegrationTest.java
services/worker-runtime/src/test/.../WorkerExecutionPollingLoopTest.java
services/worker-runtime/src/test/.../WorkerExecutionRunnerTest.java
services/worker-runtime/src/test/.../MeituanOrderOutputContractTest.java
```

HEAD 仍为 `90e7819`，**未推送**。

---

## 11. 结论

# PASS

| 维度 | 结论 |
|---|---|
| L6 修复 | **PASS**（4 字段 String 化，双场景测试覆盖） |
| DWD 记录语义 | **PASS**（已明确为「一次观测一条」，契约写入限制声明） |
| DWD Dataset / Contract / Profile | **PASS** |
| DWD Physical Reader | **PASS** |
| Manifest / Validation / Publication / Pointer | **PASS**（全部复用现有机制） |
| Data Service 查询 | **PASS** |
| ODS 来源追溯 | **PASS**（三个追溯字段可查） |
| 针对性测试 | **PASS**（61/61） |
| dev 真实端到端 | **PASS**（10/10 环节） |

**真实链路已贯通**：美团 ODS → DATA_TRANSFORM → Doris DWD → Manifest → Validation → Publication → Pointer → Data Service。

**唯一需知情**：L6 的非 NULL 场景只在单元测试验证，dev 端到端仍用 NULL 数据（L5）。

所有服务已停止。等待确认，不进入 Payment、Refund 或 E3-02。
