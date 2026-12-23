# E4-01：订单 DIM 最小实现（美团订单状态维度）

> 文档类型：**执行记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E3-01 DWD 示例](E3-01-dwd-meituan-order-example.md)、[E3-01-02 契约修复与发布闭环](E3-01-02-ods-contract-fix-and-dwd-publication.md)、[DE-EXAMPLE-01 计划](DE-EXAMPLE-01-plan.md) §6.4
> 状态：**已实现并在真实 dev 环境验证通过**

## 1. 执行前核验

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `54b30b3e63d43063f4141557ea4cedabf62b7260` |
| 工作区 | 干净 |
| 远端 | 与本地一致（ahead/behind `0 0`） |
| DIM 现状 | **全仓 0 处实现**（无 `dim_` 表、无 DIM 代码） |

---

## 2. 为什么选「订单状态」维度（关键判断）

任务要求「选择有真实数据依据、能够实际运行的最小订单维度」且「不因缺少业务证据而自行编造维度属性」。我先用 dev 真实数据检验了两个候选：

### 2.1 门店维度（`dim_meituan_poi`）—— 被数据否决

```
poi_code     poi_name
2000001      E2E02合成门店
2000001      E3C合成门店
2000001      E2E02D合成门店
2000001      NULL
```

**同一个 `poi_code` 对应三个不同的 `poi_name` 外加一条 NULL。** 也就是说，**一条订单快照无法确定 `poi_code → poi_name`**。

若据此建门店维度，只能挑其中一个名字当「主数据」，或按时间取最新——这两种做法都是**在没有主数据来源的情况下编造维度属性**。真正的主数据需要 `shopInfoChanged` 回调或门店主数据源，本任务范围外。

### 2.2 支付方式维度 —— 同样不成立

`payType` 的语义映射至今未验证（DWD 报告中记为遗留项 L3/L4，DWD 表只保留 `raw_pay_type` 原文）。据原文建维度等于把未验证语义当事实。

### 2.3 订单状态维度（`dim_meituan_order_status`）—— 唯一成立

| 判据 | 证据 |
|---|---|
| 是单条 ODS 行的纯函数 | `raw_status → order_status` 只依赖一个字段，无跨行依赖 |
| 有权威语义来源 | `DE-EXAMPLE-P1-specification.md` §7.3 逐值标注官方 441 文字与冲突项 |
| 有真实数据 | dev ODS 中同时存在 `raw_status=2`（冲突）与 `raw_status=4`（官方），两条分支都能实测 |
| 下游真实需要 | 任何消费 DWD 的一方都必须先回答「这个状态码能不能用于业务决策」 |

**维度定位**：它不是「订单事实」，而是**参照维度**——描述「一个状态码意味着什么、能否用于业务决策」。这正是 DIM 层应有的职责。

---

## 3. DIM 业务模型

### 3.1 一条 DIM 记录代表什么

> **一个状态码的含义，以及它的语义是否已确认、能否用于业务决策。**

它**不包含**订单号、金额、时间——那些是 DWD 的职责。

### 3.2 表结构（14 列）

`deploy/compose/doris/dim_meituan_order_status.sql`

| 分组 | 字段 | 说明 |
|---|---|---|
| Claim 身份（4） | `task_id` / `attempt_id` / `fencing_token` / `claim_generation` | UNIQUE KEY，物理行身份 |
| 维度键与值（3） | `raw_status` / `order_status` / `status_mapping_evidence` | 业务键 + 标准化值 + 证据等级 |
| 语义说明（2） | `status_description` / `business_usable` | 中文说明 + 可用性 |
| 规则追溯（2） | `spec_reference` / `mapping_rule_version` | 权威出处 + 规则版本 |
| 来源追溯（3） | `source_task_id` / `source_attempt_id` / `source_raw_payload_sha256` | 反查 ODS 与原始报文 |

### 3.3 状态纪律（与 DWD 完全一致）

| 原值 | 官方 441 文字 | `order_status` | `status_mapping_evidence` | `business_usable` |
|---|---|---|---|---|
| 4 | 商家已接单 | `ACCEPTED` | `VERIFIED_OFFICIAL` | **true** |
| 8 | 已完成 | `COMPLETED` | `VERIFIED_OFFICIAL` | **true** |
| 9 | 已取消 | `CANCELLED` | `VERIFIED_OFFICIAL` | **true** |
| **2** | **未列出（冲突）** | **`UNVERIFIED`** | **`CONFLICT`** | **false** |
| 其他 | — | `UNKNOWN` | `UNKNOWN` | **false** |

**`business_usable` 的准确含义**：只表示**该状态码的语义是否已确认**，由证据等级派生（仅 `VERIFIED_OFFICIAL` 为 true）。它**不表示**订单当前处于什么状态。`status=2` 的说明文字明确写「官方未列出且冲突，业务语义未确认」，**不含任何「待接单」推断**。

### 3.4 为什么无空值列

每个属性要么逐字来自来源行，要么由显式规则产生，不存在「缺失即未知」的列。因此本类型走**严格解析入口**（`parseSingleRow`），而不是可空入口。

### 3.5 物理身份与去重

物理行由 Claim 四元组唯一标识，与 DWD 的「一次观测一行」约束一致。**同一 `raw_status` 可能出现在多行**；消费方按 `raw_status` 去重并取最高 `mapping_rule_version`，平台不代为做跨 Claim 的 upsert（与 DWD 的 L1 遗留项同一约束，不在此处单独发明机制）。

---

## 4. 代码与集成清单

### 4.1 新增（10 个）

| 文件 | 作用 |
|---|---|
| `deploy/compose/doris/dim_meituan_order_status.sql` | DIM DDL（14 列 + 表级 COMMENT） |
| `platform-contracts/.../example/DimMeituanOrderStatusRow.java` | 行契约（SCHEMA / 规范化字节 / 校验） |
| `platform-contracts/.../example/MeituanOrderStatusDimension.java` | 维度语义规则（说明文字 + 可用性派生） |
| `platform-contracts/.../example/DimMeituanOrderStatusReadModel.java` | Dataset / Contract / Query |
| `platform-contracts/.../example/DimMeituanOrderStatusDatasetDefinition.java` | SPI 数据集声明 |
| `worker-runtime/.../executor/MeituanOrderStatusDimExecutor.java` | ODS → DIM 转换 |
| `worker-runtime/.../output/DimMeituanOrderStatusOutputTypeWriter.java` | 输出类型 |
| `worker-runtime/.../output/DorisDimMeituanOrderStatusWriter.java` | Doris 物理写入/读回 |
| `data-service/.../reader/DorisDimMeituanOrderStatusPhysicalReader.java` | 平台读取 |
| 5 个测试类 | 见 §6 |

### 4.2 修改（5 个）

| 文件 | 变更 |
|---|---|
| `META-INF/services/...BusinessDatasetDefinition` | 注册 DIM 数据集（+1 行） |
| `DorisWorkerOutputConfiguration.java` | 注册 Writer 与输出类型 Bean |
| `DorisPhysicalLocators.java` | 白名单加入 `dim_meituan_order_status` |
| `DorisPhysicalOutputVerifier.java` | 新增 `verifyDimMeituanOrderStatus` 分支 + SQL + schema + rowMapper |
| `application-dev.yml`（data-service） | 新增 `doris-example-dim-meituan-order-status-v1` Profile |

**复用而非新建**：`ods-row://` 读取通道、Manifest / Validation / Publication / Pointer、Data Service 查询链路全部复用现有实现，零改动。**未新增 SPI 框架、未新增插件机制、未改动 ODS/DWD 任何代码路径。**

### 4.3 唯一的平台改动（与 E2/E3 同类技术债）

`DorisPhysicalLocators` 白名单与 `DorisPhysicalOutputVerifier` 分支是**按表硬编码**的已知技术债（`business-extension-guide.md` §9 已记录）。本次沿用同一模式新增一处，**未抽象通用核验框架**——抽象的风险高于当前范围。

---

## 5. 表与字段 COMMENT

- 表级 COMMENT：**SET**
- 字段 COMMENT：**14 / 14**（实测 `information_schema`）

COMMENT 内容包含：业务含义、示例值、NULL 语义（本表无空值列，故无 NULL 说明）、`status=2` 为何不可用于业务决策、`business_usable` 的准确边界、以及「同一 raw_status 可能多行」的消费提示。

**COMMENT 不参与 schemaDigest / contentDigest / Manifest 核验**，因此后续编辑注释不会破坏已发布证据。

---

## 6. 测试结果

```bash
./mvnw -B -ntp -o -pl platform-contracts,services/worker-runtime,services/platform-management,services/data-service \
  -am test -Dtest='MeituanOrderStatusDimensionTest,DimMeituanOrderStatusRowTest,
          MeituanOrderStatusDimExecutorTest,DimMeituanOrderStatusOutputTypeWriterTest,
          DorisPhysicalOutputVerifierDimMeituanOrderStatusTest,DorisDwdMeituanOrderWriterTest,
          MeituanOrderDwdExecutorTest,MeituanOrderStatusMappingTest,OdsRowReferenceTest,
          ClaimOutputContentParserTest,OdsMeituanOrderRowTest,
          DorisPhysicalOutputVerifierOdsMeituanOrderTest,DorisMeituanOrderPhysicalReaderTest,
          DorisDwdMeituanOrderPhysicalReaderTest'
```

| 模块 | 结果 |
|---|---|
| platform-contracts | **43 / 43** |
| platform-management | **15 / 15** |
| worker-runtime | **29 / 29** |
| data-service | **9 / 9** |
| **合计** | **96 / 96 通过**，BUILD SUCCESS |

### 6.1 新增测试覆盖

| 测试类 | 项数 | 覆盖重点 |
|---|---|---|
| `MeituanOrderStatusDimensionTest` | 6 | 官方值可用、**`status=2` 不可用且说明不含「待接单」**、未知值保守、可用性仅由证据派生 |
| `DimMeituanOrderStatusRowTest` | 7 | 全列 NOT NULL、列序、布尔编码稳定、契约字段与物理列一一对应、只开放一个过滤算子 |
| `MeituanOrderStatusDimExecutorTest` | 9 | 两分支语义、**维度行不含订单事实**、规则出处与版本固定、生产解析器接受、列序、缺字段失败 |
| `DimMeituanOrderStatusOutputTypeWriterTest` | 11 | Claim 身份注入、布尔只接受 true/false、写入列序、读回/不存在/多行、Locator 形态 |
| `DorisPhysicalOutputVerifierDimMeituanOrderStatusTest` | 8 | Schema/摘要/字节/行数核验、**可空声明漂移被拒**、跨数据集伪装被拒、白名单与身份匹配 |

### 6.2 关于既有测试失败（如实说明）

全量 `./mvnw test` 在 `platform-management` 有 **88 errors + 1 failure**，`worker-runtime` 若干。**这些失败在基线 `54b30b3` 上完全相同**（已用 `git stash` 对照验证）：

- 根因：`Caused by: java.net.ConnectException: Connection refused` → Flyway 无法连接本地 MySQL（本机未运行 MySQL 容器）。属环境依赖，非代码缺陷。
- `DorisDataSourceConfigurationTest.profilesKeepDorisDisabledAndOnlyLocalHasTheAlienwareAddress` 同样在基线失败（环境变量 `DORIS_ENABLED=true` 影响），与本次改动无关。

**本次改动未引入任何新增失败**：上述 96 项针对性测试全绿。

---

## 7. dev 端到端真实运行

### 7.1 环境

- Doris `192.168.1.50:9030` / MySQL `3306` / Kafka `192.168.1.51:9092` / Nacos `8848`
- 6 个服务：pipeline(8085)、platform-management(8083)、ingestion(8084)、task-control(8087)、worker-runtime(8088)、data-service(8089)

### 7.2 启动注册证据

```
Registered Worker Executors: taskTypes=[MEITUAN_ORDER_DWD_TRANSFORM,
  MEITUAN_ORDER_STATUS_DIM_TRANSFORM, PAYMENT_OBSERVATION,
  PIPELINE_EXECUTION, MEITUAN_ORDER_OBSERVATION]
```

```
Business dataset definitions discovered: datasets=[... dataset.example.dim-meituan-order-status], contracts=8, queries=10
Published POC Dataset Read Contract bootstrap completed:
  datasetId=dataset.example.dim-meituan-order-status, status=PUBLISHED,
  contractDigest=efc88a3e324e71e29374031132f7f1973853f45cf3acfd8caf19f5fa73de1902
```

### 7.3 运行一：`raw_status=2`（冲突分支）

- 输入：`ods-row://ods_meituan_order/83075ce7.../ac6d9709.../1/26`（真实 ODS 行，含**非 NULL** 分值 1725/1299/370/456）
- Task：`5f81dacaea2d46eb8c346cd468b1a463` / Attempt：`4ac7993d66e140ee827736deb0d73923`
- 结果：**写入成功，2 秒内可查**

| 列 | 值 |
|---|---|
| `raw_status` | `2` |
| `order_status` | `UNVERIFIED` |
| `status_mapping_evidence` | `CONFLICT` |
| `business_usable` | `0`（false） |
| `status_description` | 官方 441 文字未列出该取值，且与官方文字冲突；业务语义未确认，不得据此判断订单状态 |
| `spec_reference` | `DE-EXAMPLE-P1-specification.md §7.3` |
| `mapping_rule_version` | `meituan-order-status/v1` |
| `source_task_id` | `83075ce7b37d40a4b9cf473ca882f7f0` |
| `source_attempt_id` | `ac6d970977ac4960a6af1d087852f747` |

### 7.4 运行二：`raw_status=4`（官方分支）

- 输入：`ods-row://ods_meituan_order/83af9cc5.../139bf423.../1/1`
- Task：`8f8d6371465d48c4bfbe1a0d1f2fc58f` / Attempt：`e0405aab99e247fbb9a3aa950d512df6`

| 列 | 值 |
|---|---|
| `raw_status` | `4` |
| `order_status` | `ACCEPTED` |
| `status_mapping_evidence` | `VERIFIED_OFFICIAL` |
| `business_usable` | `1`（true） |
| `status_description` | 商家已接单（官方 441 文字明确列出） |

**两个分支都已在真实 dev 环境跑通**，不是仅单测覆盖。

### 7.5 Manifest 证据（运行一）

```json
{"manifestId":"8b5f8444d06ce11e87f8f4e0e4bcbb25","manifestVersion":"2",
 "taskId":"5f81dacaea2d46eb8c346cd468b1a463","attemptId":"4ac7993d66e140ee827736deb0d73923",
 "members":[{"objectKey":"dim_meituan_order_status","logicalObjectId":"dim-meituan-order-status",
   "storageProfileId":"doris-example-dim-meituan-order-status-v1",
   "physicalLocator":"doris://data_platform_poc/dim_meituan_order_status/5f81daca.../4ac7993d.../1/1",
   "physicalObjectVersion":"sha256:a400cc20544d3c6c4c58cd1c2c8565ca1a0173977e230cee3c2d980e7a198449",
   "schemaDigest":"3bbf8c13927e3d9e689004787db6d6c40eb7763ad941c96129ee9e6c232ee850",
   "contentDigest":"a400cc20544d3c6c4c58cd1c2c8565ca1a0173977e230cee3c2d980e7a198449",
   "rowCount":1,"byteSize":452}]}
```

### 7.6 发布与查询链路

| # | 环节 | 结果 | 证据 |
|---|---|---|---|
| 1 | Write Intent | **200** | `writeIntentId=a48a833fdfcc41dbb60563b90d4931ac` |
| 2 | Manifest 登记 | **HTTP 200** | — |
| 3 | Validation | **PASSED** | `validationRunId=81c748a2e2b9495c99d496a17270d992`，`intentState=READY_TO_PUBLISH` |
| 4 | Prepare Publication | **PREPARED** | `publication-ffc31e211033f95ef91532413a7174f7` |
| 5 | Publish | **COMMITTED** | `pointerRevision=1` |
| 6 | Pointer | **指向正确版本** | `version-ffc31e211033f95ef91532413a7174f7` |
| 7 | Data Service 查询 | **HTTP 200** | 见下 |

查询响应（按 `rawStatus=2` 精确过滤）：

```json
{"queryId":"dim-meituan-order-statuses.search","queryVersion":"v1",
 "datasetId":"dataset.example.dim-meituan-order-status",
 "datasetVersionId":"version-ffc31e211033f95ef91532413a7174f7",
 "publicationId":"publication-ffc31e211033f95ef91532413a7174f7",
 "pointerRevision":1,"totalRows":1,
 "rows":[{
   "field.raw-status":"2",
   "field.order-status":"UNVERIFIED",
   "field.status-mapping-evidence":"CONFLICT",
   "field.status-description":"官方 441 文字未列出该取值，且与官方文字冲突；业务语义未确认，不得据此判断订单状态",
   "field.business-usable":false,
   "field.spec-reference":"DE-EXAMPLE-P1-specification.md §7.3",
   "field.mapping-rule-version":"meituan-order-status/v1",
   "field.source-task-id":"83075ce7b37d40a4b9cf473ca882f7f0",
   "field.source-attempt-id":"ac6d970977ac4960a6af1d087852f747",
   "field.source-raw-payload-sha256":"b53b15143c4faf906ad26cd5099d6ee7c0fd701eb82383f4fd17c8f60c88b143"}]}
```

`business-usable` 以 JSON **布尔** `false` 返回（不是字符串、不是 0），证明 BOOLEAN 列全链路类型正确。

### 7.7 数据保全

| 表 | 行数 | 说明 |
|---|---|---|
| `ods_meituan_order` | **6** | 与执行前一致，**未修改** |
| `dwd_meituan_order` | **5** | 与执行前一致，**未修改** |
| `dim_meituan_order_status` | **2** | 本次新增（2 次真实运行各 1 行） |

---

## 8. 遗留问题

| # | 事项 | 说明 |
|---|---|---|
| L1 | 同一 `raw_status` 多行未收敛 | 与 DWD 的「一次观测一行」同一约束。消费方按 `raw_status` 去重取最高 `mapping_rule_version`。真正的 upsert 需要跨 Claim 能力，未实现 |
| L2 | 门店 / 商品维度未建 | **数据证据不支持**（`poi_code=2000001` 对应 3 个不同 `poi_name` + 1 个 NULL）。需要 `shopInfoChanged` 等主数据源才能建，否则属编造 |
| L3 | `payType` 维度未建 | 语义映射未验证（沿用 DWD 遗留项 L3/L4），建维即编造 |
| L4 | `DorisPhysicalOutputVerifier` 已有五处按表复制 | 本次新增第五处。通用抽象仍未做，重复成本继续累积 |
| L5 | 无跨 Claim 的时间维度 | 本维度不随时间变化，无需 SCD；若未来需要「某状态码在某时间段的有效性」，需另行设计 |

**L2 是本任务最重要的负面结论**：不是「没来得及做门店维」，而是**现有数据不足以支撑门店维**。若强行实现，会交付一个看起来完整但语义错误的维度。

---

## 9. 结论

# PASS

| 验收标准 | 结果 |
|---|---|
| DIM 数据模型和业务含义明确 | **PASS**（14 列，语义见 §3） |
| DIM 转换任务能实际执行 | **PASS**（2 次真实运行，Task/Attempt ID 见 §7） |
| 数据成功写入 Doris | **PASS**（2 行） |
| 表和字段 COMMENT 完整 | **PASS**（表级 SET，字段 14/14） |
| 相关测试通过 | **PASS**（96/96；既有环境类失败与基线一致） |
| 通过平台发布和查询机制验证 | **PASS**（Manifest → Validation PASSED → Publication COMMITTED → Pointer rev1 → Query 200） |
| 提供真实 dev 证据与 Git 信息 | **PASS**（§7 + §10） |

**范围遵守**：只做订单 DIM；未开发 Payment / Refund / DWS / ADS / Gateway；未新增插件或 SPI 框架；未修改已验收的 ODS、DWD 数据与历史记录；未做无关重构。

所有服务已停止。等待确认，不进入 Payment、Refund 或 E3-02。
