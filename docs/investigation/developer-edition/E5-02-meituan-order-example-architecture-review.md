# E5-02：美团订单完整业务示例架构复盘

> 文档类型：**调查/复盘记录**（非权威，默认不加载）
> 日期：2026-12-23
> 关联：[E5-01-03 实现与验收](E5-01-03-order-dws-minimal-implementation.md)、[E5-01-02 方案评审](E5-01-02-order-dws-implementation-review.md)、[E5-01-01 现状核验](E5-01-01-order-dws-current-state-and-minimal-design.md)、[业务扩展开发指南](../../development/business-extension-guide.md)、[数据写入与数据集发布架构专项](../../architecture/05-data-write-and-publication.md)
> 状态：**只读复盘**。本阶段未修改任何业务代码、DDL、配置或数据库，未启动任何服务，未重跑端到端验收。
> **后续**：本文 P0-1 已在 [E5-03](E5-03-order-dws-dedup-rule-correction.md) 中按本文建议完成契约与文档订正。本文中出现的 `max claim_generation → max task_id` 均为**被判定为无效的原文引用**，用于记录订正前状态，不再代表当前有效规则。
> 范围：以已完成的 E5-01-03 订单 DWS 为基础，沿「外部回调 → Data Service 查询」完整链路复盘平台通用能力与业务实现的边界。

---

## 1. 执行环境与 Git 基线

### 1.1 核验结果

| 项 | 任务声明 | 实测值 | 结论 |
|---|---|---|---|
| 分支 | `feature/developer-edition-example` | `feature/developer-edition-example` | 一致 |
| HEAD 完整 SHA | — | `75d78fca0cf5c24a794f0586930e78ea6cd286ae` | 记录 |
| HEAD 提交 | E5-01-03 文档提交 | `docs(example): record E5-01-03 commit SHA and remote sync status` | 一致 |
| E5-01-03 核心实现提交 | `451bda26c0d39fd183f875f237b69821b8660523` | `451bda2 feat(example): implement order DWS daily aggregate with real dev acceptance` | 一致，且为 HEAD 的父提交 |
| E5-01-03 文档提交 | `75d78fc` | `75d78fca0cf5c24a794f0586930e78ea6cd286ae` | 一致 |
| 本地/远端同步 | 无差异 | `git rev-list --left-right --count HEAD...origin/feature/...` → `0  0` | 完全同步 |

**未切换分支，未重置，未覆盖任何工作。**

### 1.2 工作区状态（如实记录，与 E5-01-03 收尾时不同）

`git status --porcelain` 实测输出：

```
 M services/platform-management/src/main/java/com/mtx/dataplatform/platformmanagement/publication/DatasetPublicationController.java
?? deploy/dev/e5-01-03-inject.py
?? deploy/dev/e5-01-03-ods-digest.py
?? deploy/dev/e5-01-03-run-services.sh
?? deploy/dev/e5-01-03-start-services.sh
```

| 项 | 定性 | 处理 |
|---|---|---|
| `DatasetPublicationController.java` 修改 | **纯注释删除**：删掉了一段重复的 Javadoc 块（原文件在 `submit` 方法上叠了两段 `<pre>` 注释，其中第一段与本类其他方法重复）。`git diff` 仅 `-8` 行注释、`+1` 空行，**无任何代码逻辑变更** | **不属于本任务范围，未触碰、未提交**。本报告不将其视为基线缺陷 |
| 4 个 `deploy/dev/e5-01-03-*` 脚本 | E5-01-03 报告 §9.1 与 §14.1 已明确声明为「一次性验收工具，不作为长期交付物，已从提交中排除」 | 与既有记录一致，未改动 |

> **对本次复盘的影响**：被修改的文件是 Publication 控制器，处于本报告 §2 链路中「Publication」一段。因其改动仅为删除重复注释，**不影响任何被复盘的行为与结论**。本报告全部结论基于 `git show 75d78fc:<path>` 等价的已提交内容核验。

### 1.3 基线规模（用于后续定量对比）

| 模块 | Java 文件数（不含 target） |
|---|---|
| `platform-contracts` | 81 |
| `services/worker-runtime` | 125 |
| `services/platform-management` | 109 |
| `services/data-service` | 82 |
| `services/ingestion` | 39 |
| `services/task-control` | 38 |
| `services/gateway` / `identity` / `pipeline` / `scheduler` | 9 / 9 / 7 / 2 |

---

## 2. 完整业务链路及实际代码映射

链路与「平台通用 / 美团专属」的逐段判定。**所有判定均给出代码位置**，不依据报告推断。

### 2.1 总览

```
① 外部回调      MeituanCallbackController          [业务适配，位于 ingestion 服务内]
② Ingestion     IngestionEventService              [平台通用]
③ 验签与幂等    MeituanSignatureVerifier + DB 唯一键 [验签=业务，幂等=平台]
④ 原始报文保存  MeituanRawCallbackRepository        [业务表，通用事务语义]
⑤ Kafka         IngestionOutboxPublisher           [平台通用]
⑥ Task/Attempt  TaskExecutionService               [平台通用]
⑦ Worker        WorkerExecutionRunner              [平台通用 + 3 个 scheme 分支]
⑧ ODS           MeituanOrderExecutor + Writer      [业务]
⑨ DWD           MeituanOrderDwdExecutor            [业务]
⑩ DWS           MeituanOrderDwsDailyAggregateExecutor [业务]
⑪ Manifest      LocalWorkerManifestWriter          [平台通用]
⑫ Validation    DorisPhysicalOutputVerifier        [平台通用，但按表硬编码 ← 关键耦合]
⑬ Publication   DatasetPublicationService          [平台通用]
⑭ Pointer       PublishedPointerRepository          [平台通用]
⑮ Data Service  QueryExecutionService + Reader     [通用骨架 + 业务 Reader]
```

### 2.2 逐段说明

#### ① 外部回调入口

- **实际入口**：`services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/source/meituan/MeituanCallbackController.java:30-61`
- **主要职责**：以 `byte[]` 接收原始字节（不用框架 form 绑定，因为要复算签名与留存原文），始终返回 HTTP 200 + `{"data":"ok"|"fail"}`，委派 `MeituanCallbackService`。
- **平台通用？** ❌ **业务专属**。它是美团协议适配器，位于**平台服务 `ingestion` 的包内**（`source/meituan/`）。
- **含美团业务规则？** ✅ 是。路径段承载回调类型（`441/440/855/969/205`）、ACK 体格式、Content-Type 仅接受 form。
- **跨模块不合理依赖？** 见 §5.2（属「代码组织耦合」）。
- **真实运行验证？** ✅ 是。E5-01-03 §4.1 记录经此入口注入真实回调，ODS 6→7、DWD 5→6。

#### ② Ingestion 事务

- **实际入口**：`IngestionEventService.ingest(...)`（`event/IngestionEventService.java:50-95`）
- **主要职责**：`ingestion_record`（原始报文 + SHA-256）与 `ingestion_event_outbox` **在同一事务**提交；Kafka 从不在请求事务内调用（`outbox/IngestionOutboxPublisher` 异步投递）。幂等键为 `(source_id, source_instance_id, source_event_id, business_event_type)`，冲突时比对 `payload_sha256`（`:190-195`）。
- **平台通用？** ✅ **是**，完全业务无关：`sourceId` / `eventType` 均为入参，代码中无任何美团字样。
- **含美团业务规则？** ❌ 否。
- **真实运行验证？** ✅ 是（E5-01-03 重复回调被幂等吞掉，ODS 未新增）。

#### ③ 验签与幂等

- **验签**：`MeituanSignatureVerifier`（`source/meituan/MeituanSignatureVerifier.java`）。MD5 实现，算法条文 `VERIFIED_OFFICIAL`，但**真实密钥 `NOT_AVAILABLE`**，正确性仅由**合成密钥**测试证明（`:22-31` 类注释已如实声明）。
- **编排**：`MeituanCallbackService.handle`（`:82-190`）严格顺序：识别类型 → 原始留存先提交 → 解析 form → 验签 → 字段校验 → 映射 → Ingestion → **Ingestion 成功后才 ACK**。
- **平台通用？** 验签 ❌ 业务；幂等 ✅ 平台（DB 唯一键 + 摘要比对）。
- **含美团业务规则？** ✅ 验签算法、`app_id + app_poi_code` 组合实例标识（`MeituanEventMapper.sourceInstanceId`）、`sourceEventId = 业务键:notify_type:timestamp`（`:194-200`）。
- **真实运行验证？** ⚠️ **部分**。合成密钥路径已跑通；**真实美团平台验签未验证**（见 §6.4）。

#### ④ 原始报文保存

- **实际入口**：`MeituanRawCallbackRepository.insertReceived(...)`，DDL `services/ingestion/src/main/resources/db/migration/V3__create_meituan_raw_callback.sql`
- **主要职责**：`ingestion_source_raw_callback` 表独立留存原始字节、`raw_body_sha256`、验签结论、业务键索引。
- **关键设计**：原始留存**先于**验签提交，因此解析/验签失败也不丢证据；`sig` 值置空不入库（`MeituanCallbackService:197-206`）。
- **平台通用？** ⚠️ **半通用**：表名与列含美团语义（`notify_type`、`app_poi_code`），但「原始证据独立于消息持久化」的模式是通用的。
- **真实运行验证？** ✅ 表已实际写入（E5-01-03 §4.1）。

#### ⑤ Kafka

- **实际入口**：`IngestionOutboxPublisher`；Topic `dp.ingestion.record-accepted.v1`
- **平台通用？** ✅ 是。
- **真实运行验证？** ✅ 是。

#### ⑥ Task / Attempt

- **实际入口**：`TaskExecutionService`（`services/task-control/.../execution/TaskExecutionService.java`）
- **主要职责**：按 `sourceId` 精确路由 → 校验 Pipeline 已发布 → 建 `task_instance` + `task_execution_context_snapshot`（冻结 `inputRefs`）→ 写 `task_execution_request_outbox`。`allocateNextAttempt`（`:90-123`）**复用快照中的 `inputRefs`**。
- **平台通用？** ✅ 是。代码中无美团字样；路由由 YAML 配置驱动（`services/task-control/src/main/resources/application-dev.yml:14-20`）。
- **含美团业务规则？** ❌ 代码否；**配置含**（`meituan-waimai-order → MEITUAN_ORDER_OBSERVATION`）。
- **真实运行验证？** ✅ 是。

#### ⑦ Worker Runner

- **实际入口**：`WorkerExecutionRunner`（`services/worker-runtime/.../execution/WorkerExecutionRunner.java`）
- **主要职责**：Claim → 加载快照 → **按 `inputRef` scheme 选解析器**（`:157-167`）→ 调 Executor → 结果提交（fenced）。
- **平台通用？** ✅ 是，但**分派是硬编码 if 链**（见 §5.4）：
  ```
  ods-row://     → OdsRowInputResolver
  dws-window://  → DwsWindowInputResolver
  其他           → IngestionRawPayloadResolver
  ```
- **含美团业务规则？** ❌ **否**。这是本次 DWS 实现中边界最干净的一处：分派只认 scheme 前缀，注释（`:121-127`）明确声明不含窗口语义与业务标识。
- **真实运行验证？** ✅ 是（`WorkerExecutionRunnerTest` 断言 `dws-window://` 走 DWS 解析器而非原始报文解析器）。

#### ⑧ ODS

- **实际入口**：`MeituanOrderExecutor`（`TASK_TYPE = MEITUAN_ORDER_OBSERVATION`）+ `DorisMeituanOrderWriter` + `OdsMeituanOrderOutputTypeWriter`
- **平台通用？** ❌ **业务专属**（美团 26 列宽表）。
- **含美团业务规则？** ✅ 是（金额单位、`poiReceiveDetail` 解析、可空列声明）。
- **真实运行验证？** ✅ 是。

#### ⑨ DWD

- **实际入口**：`MeituanOrderDwdExecutor`（`MEITUAN_ORDER_DWD_TRANSFORM`）+ `DorisDwdMeituanOrderWriter`
- **输入通道**：`ods-row://{table}/{claim 四元组}`（`OdsRowReference.ALLOWED_TABLE` 仅 `ods_meituan_order`）
- **平台通用？** ❌ 业务专属。但**输入通道通用**：`OdsRowReader` 表名硬编码、Claim 四元组作绑定参数、读后复算 SHA-256 与 `inputRef.version` 比对（`OdsRowInputResolver:78-81`）。
- **真实运行验证？** ✅ 是。

#### ⑩ DWS（本次复盘核心）

- **Executor**：`MeituanOrderDwsDailyAggregateExecutor`（`MEITUAN_ORDER_DWS_DAILY_AGGREGATE`）
  - 职责：校验窗口 JSON **恰好 2 字段** → 校验 `windowType=STAT_DATE` → 调领域服务 → 校验 R8-a/R8-b 恒等式 → 序列化**恰好一行**。**不注入** `DataSource`/`JdbcTemplate`（`:24-30` 明示）。
- **领域服务**：`DwdOrderDailyAggregateSource`（`execution/dws/DwdOrderDailyAggregateSource.java`）
  - 持有 `JdbcTemplate`，**表名与列名硬编码**（`SELECT_SQL:61-69`），`statDate` 只作绑定参数。
  - 时区：`Asia/Shanghai` 自然日 → UTC 左闭右开区间，**Java 换算不用 Doris `CONVERT_TZ`**（`:120-133`）。
  - 一次查询读入该日全部 DWD 行 → Java 内聚合，使 `dwd_row_count` / `latest_source_event_at` / `source_evidence_digest` **构造上必然同源**（`:34-44` 说明理由）。
  - 五级去重排序键（`:88-95`）。
- **输入通道**：`DwsWindowReference`（`platform-contracts/.../window/`）+ `DwsWindowInputResolver`
  - **业务无关性可验证**：`DwsWindowReference.canonicalWindowJson` 固定 2 字段，`DwsWindowInputResolverTest` 断言返回内容不含 `meituan`/`aggregate`/`dwd_meituan_order`。
- **平台通用？** Executor/领域服务 ❌ 业务；`DwsWindowReference` + `DwsWindowInputResolver` ✅ 通用（与 `OdsRowReference` 同构同位置）。
- **真实运行验证？** ✅ 是，且由**纯 Python 独立重算**逐字段核对（E5-01-03 §5.2）。

#### ⑪ Manifest

- **实际入口**：`LocalWorkerManifestWriter.writeClaimRowManifest`（`:117-133`）→ `writeManifest(..., rowCount = 1L)`
- **平台通用？** ✅ 是。物理身份全部由 `ClaimOutputSchema` 提供，**新增输出类型无需在平台内新增 Manifest 分支**（`:110-115` 明示）。
- **关键限制**：`writeClaimRowManifest` **恒传 `1L`**（`:133`），且 `manifest.put("members", List.of(member))`（`:283`）恒为单成员。这是 §6.3 的根因之一。
- **真实运行验证？** ✅ 是（`status=OUTPUT_REGISTERED`、`memberCount=1`）。

#### ⑫ Validation

- **实际入口**：`DorisPhysicalOutputVerifier`（`services/platform-management/.../publication/manifest/`）
- **主要职责**：Manifest 证据完整性 → `DESC` 结构比对 → 恰好一行 → `physicalObjectVersion` / `contentDigest` / `schemaDigest` / `rowCount` / `byteSize` 五连校验。
- **平台通用？** ⚠️ **判定逻辑通用，但实现按表复制**：`verifyOdsOrder` / `verifyOdsPayment` / `verifyOdsMeituanOrder` / `verifyDwdMeituanOrder` / `verifyDimMeituanOrderStatus` / `verifyDwsMeituanOrderStatusDaily` 共 **6 个业务分支**，每个约 65–90 行高度重复。
- **含美团业务规则？** ⚠️ **编译期直接依赖**：文件头 `import` 了 4 个业务行契约（`:6-9`）：
  ```6:9:services/platform-management/src/main/java/com/mtx/dataplatform/platformmanagement/publication/manifest/DorisPhysicalOutputVerifier.java
  import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
  import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
  import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
  import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
  ```
- **真实运行验证？** ✅ 是（第 6 个分支实际执行，`result=PASSED`）。

#### ⑬ Publication

- **实际入口**：`DatasetPublicationService.publish` → `publishInTransaction`（`:338-473`）
- **主要职责**：固定锁顺序 Pointer → Intent → Publication → Dataset Version → Validation；CAS 推进 Pointer；同事务更新 Version/Publication/Intent + 状态审计。
- **平台通用？** ✅ **完全通用**。全文件无任何业务字样，仅按 `dataset_id` / `publication_id` 操作。
- **真实运行验证？** ✅ 是（`pointerRevision=1→2`）。

#### ⑭ Pointer

- **实际入口**：`PublishedPointerRepository.compareAndSet`（`:136-156`）
- **语义**：**单值替换**——一个 `dataset_id` 只有一行 Pointer，指向**唯一** `current_dataset_version_id`。
- **平台通用？** ✅ 是。
- **真实运行验证？** ✅ 是。

#### ⑮ Data Service 查询

- **实际入口**：`QueryExecutionService.execute`（`:105-176`）
- **主要职责**：固定已发布快照 → 精确解析 Query Definition → 校验参数 → 生成逻辑计划 → 交 Reader → 校验投影字段完全匹配。
- **通用骨架？** ✅ 是（`:19-33` 明确不暴露存储细节、不做隐式 Reader 选择）。
- **业务 Reader**：`DorisDwsMeituanOrderStatusDailyPhysicalReader`（`:51-64`）按 **Claim 四元组**读**恰好一行**，并核验 Manifest 证据。
- **关键限制**：`plan.members()` 来自**单个 Manifest 的成员列表**（`QueryPlanner:66-72`），而该 Manifest `memberCount=1` → **查询永远只可能返回 1 行**。
- **真实运行验证？** ✅ 是（`HTTP 200`、`totalRows=1`、字段逐项相等）。

---

## 3. 平台通用能力清单

以下能力**不含任何美团语义**，新增业务可直接复用、无需修改。

| # | 能力 | 代码位置 | 复用方式 |
|---|---|---|---|
| G1 | Ingestion 事务 + Outbox | `ingestion/event/IngestionEventService.java` | 入参驱动，零改动 |
| G2 | Ingestion 幂等（四元唯一键 + 摘要冲突） | 同上 `:190-195`；DDL `V1/V2` | 零改动 |
| G3 | Kafka 投递与 Outbox 重试 | `ingestion/outbox/`、`task-control/.../outbox` | 零改动 |
| G4 | Task/Attempt 生命周期与 `inputRefs` 冻结 | `TaskExecutionService.allocateNextAttempt:90-123` | 零改动 |
| G5 | Worker Claim / 租约 / fencing / 心跳 | `WorkerExecutionRunner` + `WorkerExecutionClaimRepository` | 零改动 |
| G6 | 输入解析器按 scheme 分派 | `WorkerExecutionRunner.resolveInputs:157-167` | **每新增 scheme +1 分支** |
| G7 | 单行输入通道（摘要 fail-closed） | `OdsRowInputResolver` + `OdsRowReader` | 零改动（表名需在白名单内） |
| G8 | 统计窗口输入通道（业务无关） | `DwsWindowReference` + `DwsWindowInputResolver` | 零改动 |
| G9 | 输出类型 SPI（`ClaimOutputTypeWriter`） | `execution/ClaimOutputTypeWriter.java` | 新增实现 + 1 个 `@Bean` |
| G10 | 输出类型注册表与冲突检测 | `WorkerOutputTypeRegistry` | 零改动 |
| G11 | 写入幂等（read→insert→read-back，冲突抛异常） | `DorisWorkerOutputWriterAdapter` | 零改动 |
| G12 | 规范化字节编码（含 NULL 变体） | `ClaimRowCanonicalizer` | 零改动 |
| G13 | Schema 声明与 Digest（自校验一致性） | `ClaimOutputSchema` | 零改动 |
| G14 | Manifest 生成（Schema 驱动，无新分支） | `LocalWorkerManifestWriter.writeClaimRowManifest` | 零改动 |
| G15 | 输出正文严格解析（恰好一行/恰好列集） | `ClaimOutputContentParser.parseSingleRow` | 零改动 |
| G16 | Manifest 登记与成员持久化 | `ManifestRegistrationService` | 零改动 |
| G17 | Validation 规则集/执行/生命周期 | `publication/validation/` | 零改动（规则集按表选） |
| G18 | Publication 事务与 Pointer CAS | `DatasetPublicationService`、`PublishedPointerRepository` | 零改动 |
| G19 | 已发布快照解析与契约绑定校验 | `PublishedDatasetVersionResolver`、`PublishedDatasetReadResolutionService` | 零改动 |
| G20 | 查询规划/参数校验/分页/超时/取消 | `QueryExecutionService`、`QueryPlanner`、`QueryRequestValidator` | 零改动 |
| G21 | 过滤/排序/分页统一语义复用 | `MockPhysicalReader` | 零改动 |
| G22 | 数据集声明 SPI（`BusinessDatasetDefinition` + `META-INF/services`） | `contracts/catalog/` | **+1 行注册，零平台改动** |
| G23 | Gateway 通配路由（新数据集自动可达） | `services/gateway/src/main/resources/application.yml:53-59` | 零改动 |
| G24 | Storage Profile 双向强校验 | `PhysicalReaderRegistry` | 需声明新 Profile |

**G22 是本次复盘最重要的正面证据**：仓库**已经有一个可用的 SPI 先例**——新增数据集只需新增 `BusinessDatasetDefinition` 实现 + `META-INF/services` 一行（实测 8 行注册，含 4 个 example 数据集），**不需要修改平台代码**。这说明「平台骨架 + 业务插件」在本仓库并非空想，而是已经部分落地。

---

## 4. 美团业务专属能力清单

| # | 能力 | 代码位置 | 是否在平台服务内 |
|---|---|---|---|
| B1 | 回调 Controller（路径即类型） | `ingestion/source/meituan/MeituanCallbackController.java` | **是**（`ingestion`） |
| B2 | 回调编排（留存→验签→映射→Ingestion） | `source/meituan/MeituanCallbackService.java` | **是** |
| B3 | MD5 验签算法 | `source/meituan/MeituanSignatureVerifier.java` | **是** |
| B4 | form 解码与二次解码 | `source/meituan/MeituanFormDecoder.java` | **是** |
| B5 | 回调类型枚举与 sourceId 选择 | `source/meituan/MeituanNotifyType.java` | **是** |
| B6 | 美团字段 → 平台 JSON 映射 | `source/meituan/MeituanEventMapper.java` | **是** |
| B7 | 原始回调证据仓储 | `source/meituan/MeituanRawCallbackRepository.java` + `V3` DDL | **是** |
| B8 | ODS 行契约（26 列，含可空金额） | `contracts/example/OdsMeituanOrderRow.java` | contracts（契约层，合理） |
| B9 | DWD 行契约（26 列） | `contracts/example/DwdMeituanOrderRow.java` | contracts |
| B10 | DIM 行契约（14 列） | `contracts/example/DimMeituanOrderStatusRow.java` | contracts |
| B11 | DWS 行契约（17 列） | `contracts/example/DwsMeituanOrderStatusDailyRow.java` | contracts |
| B12 | 状态映射规则（441 文本语义） | `contracts/example/MeituanOrderStatusMapping.java` | contracts |
| B13 | 状态维度语义与 `business_usable` | `contracts/example/MeituanOrderStatusDimension.java` | contracts |
| B14 | ODS Executor | `worker-runtime/execution/executor/MeituanOrderExecutor.java` | **是**（`worker-runtime`） |
| B15 | DWD Executor | `executor/MeituanOrderDwdExecutor.java` | **是** |
| B16 | DIM Executor | `executor/MeituanOrderStatusDimExecutor.java` | **是** |
| B17 | DWS Executor | `executor/MeituanOrderDwsDailyAggregateExecutor.java` | **是** |
| B18 | DWS 聚合领域服务（时区/去重/摘要） | `execution/dws/DwdOrderDailyAggregateSource.java` | **是** |
| B19 | 4 个 Doris 物理 Writer | `execution/output/Doris*Meituan*.java` | **是** |
| B20 | 4 个输出类型 Writer | `execution/output/*Meituan*OutputTypeWriter.java` | **是** |
| B21 | 4 个 Dataset Read Contract + Query Definition | `contracts/example/*ReadModel.java` | contracts |
| B22 | 4 个 Doris 物理 Reader | `data-service/.../reader/Doris*Meituan*.java` | **是**（`data-service`） |
| B23 | 6 个 Verifier 中的 4 个美团分支 | `platform-management/.../DorisPhysicalOutputVerifier.java:461-808` | **是**（`platform-management`） |
| B24 | 5 个 Doris DDL 文件 | `deploy/compose/doris/*meituan*.sql` | deploy |

**统计**：业务专属能力约 24 组，其中 **12 组物理位于平台服务的 `src/main` 内**（B1–B7、B14–B20、B22、B23）。

**量化证据**（各平台服务 `src/main` 下提到 `meituan` 的文件数，实测）：

| 服务 | 文件数 | 说明 |
|---|---|---|
| `services/ingestion` | **11** | `source/meituan/` 8 个类 + 适配器配置/测试辅助 |
| `services/worker-runtime` | **15** | 4 Executor + 8 output + 聚合领域服务 + 装配 |
| `services/data-service` | **5** | 4 Reader + `application-dev.yml` Profile |
| `services/platform-management` | **2** | `DorisPhysicalOutputVerifier` + `DorisPhysicalLocators` |
| `services/task-control` | 0（代码）/ 1（YAML） | 仅路由配置含 `meituan-waimai-order` |
| `services/gateway` / `pipeline` / `identity` / `scheduler` | **0** | 完全业务无关 |

合计 **33 个业务相关文件散落在 4 个平台服务的 `src/main`**。这是 §5.2 O-1 的量化依据：**代码组织层面业务与平台混居，但依赖方向未违规**。

---

## 5. 平台与业务边界问题

按任务要求分为四类。每项给出证据、影响与处置建议。

### 5.1 已经存在的实际耦合（编译期 / 运行期硬依赖）

#### C-1【P1】Platform Management 编译期依赖业务行契约

**证据**：
```3:6:services/platform-management/src/main/java/com/mtx/dataplatform/platformmanagement/publication/manifest/DorisPhysicalOutputVerifier.java
import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
```
外加 `:170-213` 的 6 路 if/else 分派与 `:790-808` 的 `expectedDwsMeituanOrderStatusDailySchema()` 等 6 份 `List<ColumnSchema>`。

**影响**：
- 新增第 7 张表必须同时改 `DorisPhysicalLocators.ALLOWED_TABLES`（`:25-29`）与 `DorisPhysicalOutputVerifier`（新增分支 + SELECT 常量 + DESC 常量 + expectedSchema + RowMapper，实测 DWS 分支约 **166 行**）。
- 这是**唯一一处「新增业务必须改平台核心逻辑」的真实耦合**，也是指南 §9 已如实记录的债务。

**处置建议**：见 §7。**现在不改**，但需先补齐一个防御性缺口（见 C-2）。

#### C-2【P2】新增白名单表若漏加分派分支，会静默落入 legacy 校验路径

**证据**：`DorisPhysicalOutputVerifier.verify(...)` 的末尾是无条件回退：
```213:213:services/platform-management/src/main/java/com/mtx/dataplatform/platformmanagement/publication/manifest/DorisPhysicalOutputVerifier.java
        return verifyLegacyOutput(request, location, workerOutputV2);
```

**影响**：若有人只往 `ALLOWED_TABLES` 加了表名、忘了加 `if` 分支，校验会去查 `data_platform_poc.poc_events`，返回 `DORIS_OBJECT_NOT_FOUND`。**是失败关闭（不会误判 PASS）**，但错误码完全误导排查方向。属可接受的低风险，但应在加表 checklist 中写明。

**处置建议**：P2，不改代码；在 §9 抽象触发条件旁补一句「加白名单必须同步加分支」。

#### C-3【P1】Data Service 4 个 Reader 各自硬编码 `EXPECTED_SCHEMA`

**证据**：`DorisDwsMeituanOrderStatusDailyPhysicalReader.java:75-92` 等 4 个美团 Reader 各有一份 `List<ColumnSchema>`，与 `ClaimOutputSchema`、DDL、Verifier `expectedSchema` 构成**同一份事实的第 4 份副本**。

**影响**：改一列要在 4 处同步（`Row` 契约 / DDL / Verifier / Reader），漏一处即 `SCHEMA_MISMATCH` 启动期或查询期失败。E5-01-02 §2.5 记录为「三处」，实测是**四处**（Reader 未被计入）。

**处置建议**：P1，随 C-1 的 SPI 抽取一并解决，不单独动手。

### 5.2 只是代码组织上的耦合（可迁移，不影响依赖方向）

#### O-1【P1】美团业务类放在平台服务的 `src/main` 包内

**证据**：
- `services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/source/meituan/`（8 个类）
- `services/worker-runtime/.../execution/executor/Meituan*.java`（4 个）
- `services/worker-runtime/.../execution/output/*Meituan*.java`（8 个）
- `services/worker-runtime/.../execution/dws/DwdOrderDailyAggregateSource.java`
- `services/data-service/.../reader/Doris*Meituan*.java`（4 个）

**影响**：**不影响运行**，也不违反依赖方向（这些类只依赖 `platform-contracts` 的通用抽象 + 自己的业务契约）。实测各平台服务 `src/main` 中提及 `meituan` 的文件数：`ingestion` 11、`worker-runtime` 15、`data-service` 5、`platform-management` 2，合计 **33 个**；而 `gateway`/`pipeline`/`identity`/`scheduler` 为 **0**。真实代价是：
1. 平台服务的 `src/main` 体积与构建时间随业务线性增长（`worker-runtime` 已 125 个文件）；
2. 「哪些是平台、哪些是业务」只能靠**包名与类名前缀**区分，没有构建期强制；
3. 删除某个业务需要人工辨认，无法整包移除。

**处置建议**：**P2，暂不处理**。这是**命名/分包**问题，不是架构问题。只有当第二个业务出现、且两个业务的类开始互相 import 时，才升级为必须处理。

#### O-2【P2】`WorkerExecutionRunner` 的 scheme 分派是硬编码 if 链

**证据**：
```159:167:services/worker-runtime/src/main/java/com/mtx/dataplatform/workerruntime/execution/WorkerExecutionRunner.java
            if (first != null && OdsRowInputResolver.supports(first.ref())) {
                return odsRowInputResolver.resolve(snapshot);
            }
            if (first != null && DwsWindowInputResolver.supports(first.ref())) {
                return dwsWindowInputResolver.resolve(snapshot);
            }
        }
        return rawPayloadResolver.resolve(snapshot);
```
外加构造器每加一个 scheme 就多一个依赖参数，波及其 3 处测试构造点。

**影响**：新增第 4 种输入 scheme 必须改这个平台类。但**这是「受控扩展点」而非「业务泄漏」**——分支体只做「选哪个解析器」，不含任何业务判断。E5-01-02 Q1 明确否决了 `List<ExecutionInputResolver>` 注册表方案（3 个 scheme 时抽象收益低于风险）。

**处置建议**：**P2，维持现状**。触发条件：出现第 4 个 scheme，或该构造器参数超过 7 个时，再抽注册表。

### 5.3 当前合理且不需要处理的依赖

| # | 依赖 | 为何合理 |
|---|---|---|
| R-1 | `platform-management` / `data-service` 依赖 `platform-contracts` | contracts 是**共享契约模块**，不是业务实现。`ClaimOutputSchema`、`CanonicalRow`、`ClaimRowCanonicalizer` 是通用技术能力 |
| R-2 | `contracts/example/` 存放美团契约 | 契约与业务规则（状态映射）天然属于业务，放在 contracts 模块内以独立包隔离是合理的。`MeituanOrderStatusDimension` 被 DWD/DIM/DWS **三处共享**，若拆到各服务会产生 3 份漂移 |
| R-3 | DWS Executor 依赖 `MeituanOrderStatusDimension.isBusinessUsable` | 复用同一份事实，**避免第二份映射**（E5-01-02 §5.6 明确决策） |
| R-4 | `DwdOrderDailyAggregateSource` 持有 `JdbcTemplate` | 指南 §5.1.1 允许形态：**领域服务**持数据访问，**Executor** 不持。实测 Executor 确实无 `DataSource` 注入 |
| R-5 | Task Control 路由写在 `application-dev.yml` | 配置驱动，非代码耦合。`meituan-waimai-order → MEITUAN_ORDER_OBSERVATION` 是**配置**，换业务只改 YAML |
| R-6 | Gateway 通配路由 | `/api/datasets/*/queries/*/versions/*/execute` 已通配，新数据集自动可达（实测无需改 Gateway） |

### 5.4 未来业务扩展时可能出现的问题

| # | 问题 | 触发条件 | 预判严重度 |
|---|---|---|---|
| F-1 | 第 7 张表：Verifier 分支第 7 次复制（~166 行）+ Locators 白名单 + Reader 第 5 份 schema | **已接近**（现有 6 个业务分支 + legacy = 7 个白名单项） | **P1，应在此前完成抽象** |
| F-2 | 第二个业务的数据集若与美团共用 `storageProfileId`，启动期被 `WorkerOutputTypeRegistry` 拒绝 | 复制粘贴时漏改 Profile | 低（有启动期失败关闭） |
| F-3 | 两个业务需要**同一 `sourceId` 不同 `taskType`** | 如美团结算与订单都来自同一来源 | 中（Task Control 只按 `sourceId` 精确路由，需改平台路由键） |
| F-4 | 新业务的输出类型需要**多行/批次** | 如「一次 Claim 写一个分区的 N 行」 | **高**（`ClaimOutputContentParser` 硬性要求恰好一行，见 §6.3） |
| F-5 | 新业务需要**跨表 JOIN** | 如 DWS 关联 DIM | 中（领域服务可自行 JOIN，但表名须在白名单/硬编码内） |

### 5.5 逐条回答任务提出的 7 个重点检查项

| # | 检查项 | 结论 | 证据 |
|---|---|---|---|
| 1 | 平台核心模块是否直接依赖美团业务类 | **是，1 处**：`platform-management` 的 Verifier 与 `data-service` 的 4 个 Reader | §5.1 C-1、C-3 |
| 2 | Worker 是否包含美团订单业务规则 | **否**（Runner 层）；规则在 `executor/` 与 `dws/` 业务类中 | `WorkerExecutionRunner:157-167` 仅 scheme 分派 |
| 3 | Input Resolver 是否含业务字段/表名/规则 | **否**。`DwsWindowInputResolver` 只认 `windowType`；`OdsRowInputResolver` 只认白名单表名（表名来自 `OdsRowReference` 常量，非调用方传入） | `DwsWindowInputResolver:37-40`、`OdsRowInputResolver:40-42` |
| 4 | 公共契约是否出现不应存在的订单业务字段 | **否**。`platform-contracts` 通用包（`ClaimOutputSchema`/`CanonicalRow`/`QueryDefinition`/`PlatformEventEnvelope`）无业务字段；业务字段全在 `contracts/example/` 与 `contracts/poc/` 独立包 | 目录实测 |
| 5 | Doris 通用读写能力是否与美团表结构耦合 | **是，且是最重的耦合**：`DorisPhysicalOutputVerifier` 与 4 个 Reader 硬编码列名/类型/可空性 | §5.1 C-1、C-3 |
| 6 | Manifest/Validation/Publication/Pointer/Data Service 是否依赖美团实现 | Manifest ✅ 通用；Publication ✅ 通用；Pointer ✅ 通用；Data Service 骨架 ✅ 通用；**Validation ❌ 依赖**；**Data Service Reader ❌ 依赖** | 见 §2 ⑪–⑮ |
| 7 | 新增其他业务是否必须修改平台核心代码 | **是，2 个文件**：`DorisPhysicalLocators` + `DorisPhysicalOutputVerifier`（另需在 `DorisWorkerOutputConfiguration` 加 `@Bean`，属装配非逻辑） | 实测 DWS 提交改动 |

---

## 6. 四项已知问题的复盘结论

### 6.1 DWS 同一统计日存在多条物理记录

#### 6.1.1 事实核验

| 事实 | 证据 |
|---|---|
| 物理身份 = Claim 四元组，`stat_date` 只是 VALUE 列 | DDL `UNIQUE KEY (task_id, attempt_id, fencing_token, claim_generation)`；`DwsMeituanOrderStatusDailyRow:26-28` |
| 写入端**只做精确插入**，无跨 Claim upsert | `ClaimOutputTypeWriter` 接口注释：`insert()` 只做一次精确插入；实测 6 个 Writer **无任何 `UPDATE` 语句** |
| 同一 `stat_date` 重跑确实产生多行 | E5-01-03 §5.2 实测：`2026-12-23` 有 **2 行**，`contentDigest` 与 `source_evidence_digest` **完全相同** |

#### 6.1.2 关键发现：文档化的去重规则无效（P0）

**证据一**：DDL 与契约文本都指示消费方去重：
```
-- Consumers MUST deduplicate by stat_date (max claim_generation, then max task_id).
```
（`deploy/compose/doris/dws_meituan_order_status_daily.sql:7`；同样文字见 `DwsMeituanOrderStatusDailyRow:26-28` 与 `DwsMeituanOrderStatusDailyReadModel:190-192` 的 `CompatibilityDeclaration`）

> **[E5-03 订正]** 以上为**订正前的原文引用**，用于保留证据。该规则已在 E5-03 中从 DDL 注释、`DwsMeituanOrderStatusDailyRow` 与 `CompatibilityDeclaration` 三处删除，替换为「当前不存在可靠的跨独立运行结果排序依据」。详见 [E5-03](E5-03-order-dws-dedup-rule-correction.md)。

**证据二**：`claim_generation` 是**按 work_item 递增**，不是全局递增：
```349:349:services/worker-runtime/src/main/java/com/mtx/dataplatform/workerruntime/execution/claim/WorkerExecutionClaimRepository.java
                    claim_generation = claim_generation + 1,
```
work_item 由 `(task_id, attempt_id)` 唯一标识（`V3__create_worker_execution_work_item.sql:19` `UNIQUE KEY uq_worker_work_item_attempt (task_id, attempt_id)`），新建时 `claim_generation = 0`（`ExecutionRequestRegistrationService:135-139`）。

**证据三**：`task_id` 是**随机 UUID**：
```291:291:services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/execution/TaskExecutionService.java
    private static String id() { return UUID.randomUUID().toString().replace("-", ""); }
```

**推论（严格）**：两次独立运行 = 两个独立 task = 两个 work_item = **两行 `claim_generation` 都是 1**。此时「取最大 `claim_generation`」无法区分，「再取最大 `task_id`」退化为**随机 UUID 的字典序比较**，与「哪次更新」**完全无关**。

> **该规则不能可靠选出最新结果。** 它只在「同一 work_item 被重复 claim」的场景下有效，而 E5-01-03 §5.2 的两行恰恰**不是**该场景。

**证据四**：更关键的是——**受治理查询路径根本看不到多行**。`QueryPlanner` 的成员来自单个 Manifest：
```66:72:services/data-service/src/main/java/com/mtx/dataplatform/dataservice/queryexecution/QueryPlanner.java
        List<PhysicalMember> members = readContext.snapshot().members().stream()
                .filter(member -> member.logicalObjectId().equals(definition.logicalObjectId()))
```
而该 Manifest `memberCount=1`（`LocalWorkerManifestWriter:133` 恒传 `1L`）。因此 `totalRows` 恒为 1，**消费方在 API 层永远拿不到两行**，无从「去重」。

#### 6.1.3 结论：这是**平台数据集版本模型问题**，不是 DWS 实现问题

| 维度 | 判定 |
|---|---|
| DWS 聚合逻辑是否有错 | **无错**。同一输入 → 同一输出，`source_evidence_digest` 完全一致，已由 Python 独立重算证明 |
| 是否存在统一、明确的有效结果选择规则 | **名义上有，实际无效**（`claim_generation` 跨 task 不可比 + 受治理路径不可见） |
| 问题归属 | **平台通用数据集版本模型**：物理行按 Claim 隔离 + 无跨 Claim 收敛 + Manifest 单成员 + Pointer 单值 |
| 是否 DWS 独有 | **否**。ODS/DWD/DIM 同样存在（E5-01-01 §3.3 实测 DWD 5 行仅 2 单） |

#### 6.1.4 最小修复方向（不引入新发布机制）

**不建议**改写入端做 upsert（会破坏「物理行 = 不可变 Claim」这一已验收语义，且 `ClaimOutputTypeWriter` 接口契约明令禁止）。

**建议分两步，均不新建发布体系**：

1. **【P0，纯文档/契约订正，零代码】** 把 `max claim_generation → max task_id` 替换为**指向 Pointer 的权威表述**：
   > 受治理查询以 **Published Pointer 当前指向的 `dataset_version`** 为唯一权威；`claim_generation` 是 work_item 内代次，**不可跨 task 比较**，`task_id` 为随机 UUID，**不构成时间序**。直接读物理表的场景必须自行记录读取时刻的 Pointer Revision，不得用四元组推断新旧。
   
   同时修正 `CompatibilityDeclaration` 与 DDL 注释。**这是当前最高性价比的修复**：消除一条会误导消费方的错误指令。

2. **【P2，等真有直连物理表需求时】** 若未来确有绕过 API 直读物理表的消费方，才需要新增一个**真实可排序的时间列**（如 `aggregated_at`，由 Executor 从可信时钟写入）。**当前无此需求，不做**。

### 6.2 DWD 数据没有冻结

#### 6.2.1 三层区分（任务要求明确区分）

| 层次 | 是否固定 | 证据 |
|---|---|---|
| **参数固定** | ✅ **已固定** | `inputRefs` 在建 Task 时写入 `task_execution_context_snapshot`；`allocateNextAttempt` 重新发事件时**原样透传** `context.inputRefs()`（`TaskExecutionService:114-116`、`:141-150`）。同一 task 的所有 attempt 的 `statDate` 与 `version` 不可能漂移 |
| **输入引用固定** | ⚠️ **DWS 场景不适用** | `dws-window://` 的 `version` 是**窗口描述的摘要**（`DwsWindowReference.version` = `sha256(规范化窗口 JSON)`），只固定「查哪一天」，**不固定「读到哪些行」**。对比 `ods-row://` 的 `version` 是**行内容摘要**，确实固定了那一行 |
| **实际数据固定** | ❌ **未固定，也不存在机制** | `DwdOrderDailyAggregateSource.SELECT_SQL` 是按时间区间扫**可变表** `dwd_meituan_order`。Doris 表持续有新 Claim 写入，无快照隔离、无版本化、无读一致性保证 |

#### 6.2.2 实际影响范围

**不只影响 DWS**。任何「按范围读取其他表」的转换都受影响：

| 任务类型 | 是否受影响 | 原因 |
|---|---|---|
| ODS（读原始报文） | ❌ 不受影响 | 输入是 `ingestion_record` 中**不可变**的原始报文，`version` 即内容摘要 |
| DWD（读 ODS 一行） | ❌ 不受影响 | `ods-row://` 按 Claim 四元组读**恰好一行**，行不可变，`version` 校验内容摘要 |
| DIM（读 ODS 一行） | ❌ 不受影响 | 同上 |
| **DWS（读 DWD 区间）** | ✅ **受影响** | 区间扫描可变表，无快照 |

**结论**：这是**第一个**「范围读取」型任务，因此第一次暴露该问题。未来任何同类聚合任务都会继承。

#### 6.2.3 结论与最小修复方向

- 当前实现的**替代做法是正确的**：不假装可复现，而是记录 `source_evidence_digest`（读了哪些行）+ `dwd_row_count`（多少行）+ `latest_source_event_at`（最晚观测），使「同口径不同结果」**可审计、可解释**。这是工程上诚实且足够的选择。
- **不建议**现在做数据快照/版本化——那是重大架构变更（需要 Doris 侧 MV/分区快照或读时快照语义），远超当前业务需要。
- **建议 P2**：在契约 `CompatibilityDeclaration` 中把「同 `stat_date` 不同 `source_evidence_digest` 是**正常且预期**的」写成显式声明，而不是只写在执行记录里。当前 `CompatibilityDeclaration` 已提「同一 stat_date 可能因重跑存在多行」，但**未说明「重跑可能因上游数据变化而得到不同计数」**——这两件事不同，需分别声明。

### 6.3 一个发布版本只能包含一个 Manifest 成员

#### 6.3.1 事实核验：这是**双层限制**

| 层 | 限制 | 证据 | 性质 |
|---|---|---|---|
| **Manifest 模型** | `OutputManifest` 已支持 `List<Member>`，解析器接受非空数组 | `OutputManifest.java:21`、`OutputManifestParser:104-164` | **模型有能力** |
| **Manifest 写入** | `writeClaimRowManifest` 恒传 `1L`（`:133`）；`members` 恒为 `List.of(member)`（`:283`） | `LocalWorkerManifestWriter` | **实现缺口** |
| **dataset_version** | `manifest_id` 是**单值列** + `UNIQUE KEY uq_dataset_version_intent (write_intent_id)` | `V1__create_dataset_publication_control_tables.sql:134`、`:142` | **Schema 限制** |
| **manifest 表** | `UNIQUE KEY uq_manifest_intent (write_intent_id)` → 一个 Intent 只能一个 Manifest | 同上 `:49` | **Schema 限制** |
| **Pointer** | 单行单值，指向**唯一** current version | `PublishedPointerRepository.compareAndSet` | **产品语义** |

#### 6.3.2 是设计限制还是实现缺口？

**两者兼有，但以设计限制为主**：

- **设计限制（有意为之，合理）**：`write_intent` 是「一次 Claim 的结果交付」，天然对应一个 Manifest；`dataset_version` 绑定单个 Manifest，使「版本 = 一份可原子验证的物理事实集合」。这个模型对「一次 Claim 一行」的场景是**正确且自洽的**。
- **实现缺口（未实现而非不能实现）**：Manifest 模型本身支持多成员，若要让一个版本覆盖多个统计日，需要「多 Claim 结果合并为一个 Manifest」的概念——**当前不存在**（`write_intent` 与 Claim 是 1:1）。

#### 6.3.3 实际影响（比报告所述更严重）

E5-01-03 §8.1 L4 记录了「两个统计日需分别发布」。但**Pointer 是单值替换**，因此：

> 发布 `2026-12-24` 后，`2026-12-23` **立即不可查**——`QueryExecutionService` 只解析当前 Pointer（`PublishedDatasetReadResolutionService.findPublished` → 当前 pointer），**没有按 `datasetVersionId` 查询历史的入口**。

这意味着：**按日汇总的数据集，每次发布都会让前一天的数据从 API 上消失**。对「每日订单量趋势」这一最基础的业务诉求，当前模型**不可用**。

**这不是「多统计日一次性发布」的问题，而是「历史版本不可查询」的问题**——后者影响所有按分区/按日累积的数据集，不限于 DWS。

#### 6.3.4 当前是否值得修改？

| 方案 | 改动量 | 是否引入复杂发布体系 | 评价 |
|---|---|---|---|
| A. 多成员 Manifest（多 Claim 合并） | 大：需新概念「结果聚合单元」，改 write_intent 模型 | ✅ 是 | **不做**。违反「不为抽象而抽象」 |
| B. 为每个统计日建独立 datasetId | 小，但 dataset 数量随日期线性增长 | ❌ 否 | **不做**。污染数据集目录 |
| **C. 增加「按指定 `datasetVersionId` 查询」入口** | **中**：`QueryExecutionService` 增加一个可选版本参数，`PublishedDatasetVersionResolver` 已有按 version 查询的能力 | ❌ 否 | **推荐方向**。复用现有表，不新建发布机制 |
| D. 维持现状，消费方自行记录 version | 零 | ❌ | 当前可行，但 API 不提供历史查询入口 |

**建议**：**P1，下一阶段立项评估方案 C**。理由：它**不新建发布体系**（复用 `dataset_version` / `dataset_manifest_object` 现有数据），只是给查询增加「显式指定已发布版本」的能力，且该能力对**所有**数据集都有价值（ADR-0008 的稳定分页/快照固定诉求与此同源）。**本阶段不实施**。

### 6.4 示例数据覆盖范围有限

#### 6.4.1 证据分级（严格区分，不美化）

| 能力 | 证据等级 | 具体证据 |
|---|---|---|
| 回调 → Ingestion → Kafka → Task Control → Worker → ODS | **真实 Dev 运行** | E5-01-03 §4.1：`ingestion_id=eab07f63-…`，ODS 6→7 |
| Ingestion 幂等（重复回调吞掉） | **真实 Dev 运行** | 重复投递后 ODS 仍 7 行 |
| ODS → DWD 转换 | **真实 Dev 运行** | DWD 5→6，`status=8`/`COMPLETED` |
| DWD → DWS 聚合（含时区边界） | **真实 Dev 运行 + 独立重算** | DWS 3 行；9 计数与纯 Python 重算逐字段相等 |
| 五级去重（跨状态样本） | **真实 Dev 运行** | `order_count_total` 仍为 2（未去重会是 3） |
| 零贡献行失败关闭 | **真实 Dev 运行** | `dws-window://2026-12-25` → `FAILED`，DWS 表未增行 |
| Manifest → Validation → Publication → Pointer | **真实 Dev 运行** | `PASSED` / `PREPARED` / `pointerRevision 1→2` |
| Data Service 查询 | **真实 Dev 运行** | `HTTP 200`、`totalRows=1`、逐字段相等 |
| Doris 表结构/COMMENT | **真实 Dev 查询** | 17/17、26/26、26/26、14/14 列有 COMMENT |
| 聚合/契约/Writer/Verifier 逻辑 | **单元测试（合成数据）** | 224 项定向测试通过 |
| 美团验签算法 | **合成密钥（`SYNTHETIC_TEST`）** | `MeituanSignatureVerifierSyntheticTest` |
| **真实美团平台验签** | ❌ **未验证** | `consumer_secret` = `NOT_AVAILABLE`；样本 `sig` 全为 `REDACTED` |
| **Doris 写入幂等/冲突集成测试** | ❌ **未执行** | E5-01-02 §8.3 规划的 3 个 IT 类**均未创建**（实测 `find . -name '*Dws*IntegrationTest*'` 为空） |
| 全量 `./mvnw test` | ❌ **未执行** | 仅跑定向集合 |
| 生产环境 | ❌ **未涉及** | 全部 `data_platform_poc` |

#### 6.4.2 覆盖范围的具体边界

- 订单数：**4 个订单**（`E2E02D…`、`E3C…`、`E5B-BOUNDARY-PREV`、`E5B-BOUNDARY-NEXT`），不是全量。
- ODS 6 个订单中 **4 个无 DWD 行**，因此 DWS 只统计 DWD 已覆盖的部分。
- 状态桶：实际覆盖 `UNVERIFIED`（status=2）与 `ACCEPTED`/`COMPLETED`（status=4/8）；**`CANCELLED`(9) 与 `UNKNOWN` 无真实样本**。
- 回调类型：仅 `441`（order-status）有真实链路；`440`/`855`/`969`/`205` **从未端到端跑过**。

#### 6.4.3 会影响下一阶段真实业务开发的缺口

| # | 缺口 | 为何影响下一阶段 |
|---|---|---|
| G-1 | **退款路由未配置** | `MeituanNotifyType` 会产出 `sourceId=meituan-waimai-refund`（`MeituanNotifyType:221`），但 `task-control` 的 `application-dev.yml` **只有 `meituan-waimai-order`**（实测仅 1 条路由）。退款回调会被 Ingestion **ACK 成功**，随后 Task Control 抛 `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED`（`IngestionRecordAcceptedService:118`）→ **美团已收到成功 ACK 但业务事件丢失**。见 P1-2 |
| G-2 | **真实验签未验证** | 上线前必须用真实 `consumer_secret` 与真实回调样本验证；当前只能保证「实现与条文自洽」 |
| G-3 | **DWS Doris 集成测试缺位** | 同 Claim 重试幂等、不同内容冲突（`OutputConflictException`）两条关键路径**无自动化覆盖**，只能靠人工 dev 运行 |
| G-4 | **无调度** | `services/scheduler` 只有 `Application.java`（实测 1 个类）。按日汇总靠**手工** `POST /internal/tasks`，无法自动产出每日数据 |
| G-5 | **历史版本不可查** | 见 §6.3.3，直接阻断「每日趋势」类查询 |
| G-6 | **440/855/969 回调未验证** | 美团实际会推送配送与出餐消息；这些回调**能被接收和 ACK**，但没有对应 ODS 列与 Executor 消费路径 |

---

## 7. 架构分离必要性评估

### 7.1 逐项回答任务提出的 5 个问题

| # | 问题 | 结论 |
|---|---|---|
| 1 | 当前模块边界是否足够支持继续接入业务？ | **是，但已接近极限**。§3 的 G1–G24 中 **22 项零改动可复用**，只有 G6（scheme 分派）与「Verifier/Locators/Reader」两处需改平台代码。再接入 1–2 个业务仍可行 |
| 2 | 新增第二个业务时，预计需要修改哪些平台代码？ | **2 个文件**：`DorisPhysicalLocators`（+1 白名单）、`DorisPhysicalOutputVerifier`（+1 分支，~166 行）。另需 `DorisWorkerOutputConfiguration` +1 `@Bean`（装配，非逻辑）、`application-dev.yml` +1 Storage Profile（配置） |
| 3 | 是否真的需要 API / SPI / SDK / 插件机制？ | **只需要「一个」SPI，不需要 SDK，不需要插件平台**。具体见 §7.2 |
| 4 | 是否只需调整少量职责边界即可解决？ | **是**。核心问题不是「模块没拆开」，而是「物理校验缺少一个扩展点」 |
| 5 | 是否存在暂时不处理也不会阻碍功能交付的问题？ | **是**。除 C-1 外的全部耦合（O-1/O-2/C-2/C-3）都不阻碍当前功能交付 |

### 7.2 关键判断：需要的是「一个 SPI」，不是「工程级分离」

**正面证据**：仓库**已有一个可工作的 SPI 先例**——`BusinessDatasetDefinition` + `META-INF/services`。新增数据集只需：
1. 新增 `BusinessDatasetDefinition` 实现；
2. `META-INF/services/...BusinessDatasetDefinition` **+1 行**。

Platform Management 与 Data Service 启动时自动登记并发布，**零平台代码改动**（指南 §3.5 已文档化，实测 8 行注册）。这说明「平台骨架 + 业务扩展」的模式**已经成立**，缺的不是架构分离，而是**把同样的模式应用到物理校验上**。

**对比表**：

| 扩展点 | 当前机制 | 新增业务是否改平台 | 已有 SPI 先例？ |
|---|---|---|---|
| Dataset Contract + Query Definition | `META-INF/services` | ❌ 否 | ✅ **已落地** |
| Executor | `@Component` + `WorkerExecutorRegistry` | ❌ 否 | ✅ 已落地 |
| OutputTypeWriter | `@Bean` + `WorkerOutputTypeRegistry` | ⚠️ 需在 `DorisWorkerOutputConfiguration` 加 `@Bean` | ✅ 已落地 |
| **物理校验（Verifier）** | **硬编码 if/else + 白名单** | ✅ **是（唯一）** | ❌ **无** |
| 物理读取（Reader） | `@Component` + `RoutedPhysicalReader` | ❌ 否（但 schema 副本重复） | ✅ 已落地 |

**因此结论是**：只需为「物理校验」补一个与 `BusinessDatasetDefinition` 同构的 SPI，例如 `PhysicalOutputVerifierPlugin`（按 `ClaimOutputSchema.table()` 注册），即可把「新增业务必改平台」降为零。**不需要** API 层、SDK、插件生命周期、独立仓库或工程级模块拆分。

### 7.3 明确结论：**延后实施，且届时只做窄范围 SPI 抽取**

| 维度 | 判断 |
|---|---|
| **现在实施？** | ❌ **不建议** |
| **延后实施？** | ✅ **建议，且已接近触发点** |
| **暂不实施？** | ❌ 不建议无限推迟 |

**不建议现在做的理由**：

1. **任务边界**：本任务明确「只做架构复盘，不实施架构拆分」。
2. **风险不对称**：`DorisPhysicalOutputVerifier` 是**已验收 6 张表的唯一物理裁决点**。改造它会使全部既有核验口径同时变动。E5-01-02 Q5 已记录该判断，本复盘复核后**同意**。
3. **收益尚未兑现**：当前只有 **1 个业务域**（美团订单）。抽取 SPI 的直接收益（「新增业务零改动」）在只有一个业务时**无法被验证**——这违反「不为抽象而抽象」。
4. **有更紧急的问题**：§6.1.2（去重规则无效，P0）与 §6.4.3 G-1（退款路由缺失导致数据丢失，P1）**比架构抽取更影响真实业务**。

**建议的触发条件（在既有条件上收紧并量化）**：

> 满足**任一**即必须先立项抽取 `PhysicalOutputVerifierPlugin` SPI，再新增表：
> 1. 需要新增**第 7 张**按表核验的表（现有 6 张）；**或**
> 2. 需要**同时修改 `Row` 契约 / DDL / Verifier / Reader 四处**的第二类需求出现（现有副本实测为 **4 处**，非指南所记 3 处）；**或**
> 3. 出现**第二个业务域**（非美团订单），且其表需要进 `ALLOWED_TABLES`。

**抽取范围（明确限定，防止扩大）**：

- ✅ 只抽 `DorisPhysicalOutputVerifier` 的按表分支 → 按 `ClaimOutputSchema` 驱动的通用核验 + `META-INF/services` 插件注册。
- ✅ 顺带消除 Reader 的第 4 份 schema 副本（C-3）。
- ❌ **不**拆模块、**不**建 SDK、**不**建插件生命周期、**不**引入 DDD、**不**移动 `contracts/example/` 的位置。

---

## 8. 当前真实功能缺口

按「是否会阻断真实业务」排序。

| # | 缺口 | 现状 | 阻断什么 |
|---|---|---|---|
| GAP-1 | **去重/版本选择规则无效** | DDL/契约指示「max claim_generation → max task_id」，但 `claim_generation` 跨 task 不可比、`task_id` 为随机 UUID | 直连物理表的消费方**必然选错**；且受治理路径根本不暴露多行，规则不可实施 |
| GAP-2 | **退款回调被 ACK 但业务事件丢失** | `sourceId=meituan-waimai-refund` 无路由配置 | 退款业务**完全不可用**，且失败发生在 ACK 之后（静默丢数据） |
| GAP-3 | **历史版本不可查询** | Pointer 单值；无按 `datasetVersionId` 查询入口 | 「每日订单量趋势」类查询**不可用**（每次发布覆盖前一天） |
| GAP-4 | **无调度** | `services/scheduler` 仅 `Application.java` | 无法自动产出每日 DWS；必须手工建任务 |
| GAP-5 | **DWS Doris 集成测试缺位** | E5-01-02 §8.3 规划的 3 个 IT 类均未创建 | 幂等/冲突两条路径无自动化回归保护 |
| GAP-6 | **真实验签未验证** | 仅合成密钥 | 上线前必须补真实密钥验证 |
| GAP-7 | **440/855/969 回调无消费路径** | 能被接收 ACK，但无对应 ODS 列与 Executor | 配送/出餐数据被接收后丢弃 |
| GAP-8 | **无全量回归基线** | 全量 `./mvnw test` 未执行（依赖本地 MySQL/Kafka） | 无法证明「未破坏既有能力」的自动化结论 |

---

## 9. 下一阶段优先级建议

### 9.1 P0（阻碍现有功能正确运行或存在明显数据正确性风险）

| ID | 问题 | 证据 | 影响 | 建议处理 |
|---|---|---|---|---|
| **P0-1** | DWS 去重规则（`max claim_generation → max task_id`）**不是有效的新旧判定规则** | `dws_meituan_order_status_daily.sql:7`；`WorkerExecutionClaimRepository:349`（按 work_item 递增）；`TaskExecutionService:291`（UUID）；`QueryPlanner:66-72`（只读单 Manifest） | 消费方按文档执行会**选错行**；且受治理 API 根本返回不了多行，规则不可实施 | **纯文档/契约订正，零代码**：改为「以 Published Pointer 为唯一权威；`claim_generation` 不可跨 task 比较；`task_id` 不构成时间序」。同步修正 DDL 注释与 `CompatibilityDeclaration` |

> **P0-1 是本复盘唯一 P0**。它不改代码、不改 DDL 结构，只改**会误导人的文字**，但该文字正被写入 DDL 注释与对外契约声明，属「明显数据正确性风险」。

### 9.2 P1（影响下一阶段真实业务接入，应优先解决）

| ID | 问题 | 证据 | 影响 | 建议处理 |
|---|---|---|---|---|
| **P1-1** | 历史版本不可查询（Pointer 单值 + 无按版本查询入口） | `PublishedPointerRepository.compareAndSet`；`PublishedDatasetReadResolutionService.findPublished` 只取当前 pointer | 每日数据集每次发布覆盖前一天，**趋势查询不可用** | 立项评估「查询接受显式 `datasetVersionId`」（方案 C）。**不新建发布体系**，复用 `dataset_version`/`dataset_manifest_object` |
| **P1-2** | 退款回调无路由 → ACK 后丢事件 | `MeituanNotifyType:221` 产出 `meituan-waimai-refund`；`task-control/application-dev.yml` 仅 1 条 `meituan-waimai-order` 路由；`IngestionRecordAcceptedService:118` 抛异常 | 退款业务不可用，且**美团已收到成功 ACK**（数据丢失而非可重试） | **配置 + 契约决策**：要么补路由与退款 Executor，要么在适配层对未支持类型**不 ACK 成功**（当前会 ACK）。后者更小、更安全 |
| **P1-3** | 物理校验缺扩展点，新增业务必改平台 2 文件 | `DorisPhysicalOutputVerifier:170-213`；`DorisPhysicalLocators:25-29` | 第 7 张表将产生第 7 次复制（~166 行） | **按 §7.3 触发条件**立项抽取 `PhysicalOutputVerifierPlugin` SPI。**本阶段不做** |
| **P1-4** | DWS Doris 集成测试缺位（幂等/冲突） | `find . -name '*Dws*IntegrationTest*'` 为空；E5-01-02 §8.3 规划 3 类 | 关键写入路径无自动化回归 | 补 `DorisDwsMeituanOrderStatusDailyWriterAdapterIntegrationTest` 等，`DORIS_IT_ENABLED` 门控 |
| **P1-5** | 无调度能力 | `services/scheduler` 仅 `Application.java` | 无法自动产出每日数据 | 立项（XXL-JOB Handler），**不在本轮** |
| **P1-6** | 真实美团验签未验证 | `consumer_secret = NOT_AVAILABLE` | 上线阻断项 | 拿到真实密钥与样本后验证；在此之前不得声称验签已验证 |

### 9.3 P2（暂时不影响功能，可在后续迭代）

| ID | 问题 | 证据 | 建议处理 |
|---|---|---|---|
| P2-1 | Verifier 白名单与分支可能不同步 | `DorisPhysicalOutputVerifier:214` 无条件回退 legacy | 在加表 checklist 中写明「加白名单必须加分支」；可考虑加启动期断言 |
| P2-2 | 业务类位于平台服务包内（O-1） | `ingestion/source/meituan/`、`worker-runtime/execution/executor/Meituan*` 等 | 等第二个业务域出现再分包 |
| P2-3 | `WorkerExecutionRunner` scheme 分派为 if 链（O-2） | `:157-167` | 等第 4 个 scheme 或构造器 >7 参数时抽注册表 |
| P2-4 | DWD 数据未冻结（§6.2） | `DwdOrderDailyAggregateSource.SELECT_SQL` 扫可变表 | 保持现状（已用 `source_evidence_digest` 使其可审计）；在 `CompatibilityDeclaration` 补「重跑可能因上游变化得到不同计数」 |
| P2-5 | 440/855/969 回调被接收但无消费路径 | `MeituanNotifyType` 5 类型，仅 441 有完整链路 | 明确产品决策：暂不支持则不应 ACK 成功 |
| P2-6 | `task_id` 为随机 UUID，不能表达时间序 | `TaskExecutionService:291` | 若未来需要「按运行先后」排序，应使用真实时间戳列而非 UUID |
| P2-7 | 无全量回归基线 | 全量 `./mvnw test` 未执行 | 建立隔离 CI 环境（关联 S5-01 评估） |

---

## 10. 验证证据与未验证事项

### 10.1 本报告的证据性质

| 类别 | 说明 |
|---|---|
| **代码证据** | 全部结论均基于对 HEAD `75d78fc` 的**实际源码阅读**，引用精确文件与行号。未依据任何报告的转述 |
| **数据证据** | 引用 E5-01-03 已记录的 Dev 运行结果（**本次未重跑**，符合任务边界） |
| **DDL 证据** | 引用 `services/*/src/main/resources/db/migration/*.sql` 与 `deploy/compose/doris/*.sql` 实际内容 |
| **未做** | 未连接 Dev Doris/MySQL，未启动任何服务，未执行任何 SQL，未重跑端到端验收 |

### 10.2 本阶段执行的核验命令（可复核）

```bash
git rev-parse --abbrev-ref HEAD
git rev-parse HEAD
git status --porcelain=v1
git rev-list --left-right --count HEAD...origin/feature/developer-edition-example
git log -1 --format='%H %ad %s' 451bda26c0d39fd183f875f237b69821b8660523
git log -1 --format='%H %ad %s' 75d78fc
git show --stat --format='%H%n%s' 451bda26c0d39fd183f875f237b69821b8660523
rg -il 'meituan' services/platform-management/src/main services/data-service/src/main
rg -n 'import com\.mtx\.dataplatform\.contracts\.example\.' services/
rg -c 'private VerificationResult verify[A-Z]' .../DorisPhysicalOutputVerifier.java   # → 7（含主 verify）
rg -n 'claim_generation = claim_generation \+ 1' .../WorkerExecutionClaimRepository.java
find . -name '*Dws*IntegrationTest*.java' -o -name '*Dws*IT.java'                     # → 空
```

### 10.3 未验证事项（不得当作已验证）

| # | 项 | 状态 |
|---|---|---|
| N1 | 真实美团平台验签 | **未验证**（无真实 `consumer_secret`） |
| N2 | 440 / 855 / 969 / 205 回调端到端 | **未验证**（仅 441 跑通） |
| N3 | DWS 写入幂等 / 内容冲突集成测试 | **未执行且未创建** |
| N4 | 全量 `./mvnw test` | **未执行** |
| N5 | `CANCELLED`(9) 与 `UNKNOWN` 状态桶真实数据 | **无样本** |
| N6 | 生产环境 | **未涉及** |
| N7 | DWD 数据冻结/快照一致性 | **未实现**（§6.2） |
| N8 | 历史版本查询 | **能力不存在**（§6.3） |

---

## 11. 最终结论

### 11.1 四个核心问题的直接回答

**1. 哪些代码是真正的平台通用能力？**
§3 的 **24 项**（G1–G24）。其中 **22 项新增业务零改动即可复用**。最关键的通用资产是：Ingestion 事务+幂等（G1/G2）、Task/Attempt 的 `inputRefs` 冻结（G4）、输出类型 SPI（G9/G10）、Manifest 的 Schema 驱动生成（G14）、Publication 事务与 Pointer CAS（G18）、查询规划与统一过滤语义（G20/G21）、以及**已落地的 `BusinessDatasetDefinition` SPI（G22）**。

**2. 哪些代码属于美团订单业务专属实现？**
§4 的 **24 组**（B1–B24）。其中 **12 组物理位于平台服务 `src/main` 内**，但**只有 2 处构成真实耦合**（Verifier 与 Reader 的编译期依赖）。

**3. 平台通用能力与业务实现之间是否存在不合理耦合？**
**存在，但只有一处是「不合理」的**：
- **真耦合（P1）**：`DorisPhysicalOutputVerifier` 与 4 个 Reader 编译期依赖 `contracts.example.*`，且 Verifier 有 6 份按表复制的分支。
- **组织耦合（P2）**：业务类放在平台服务包内，不影响依赖方向。
- **合理依赖**：`contracts` 作为共享契约模块、领域服务持有 `JdbcTemplate`、复用 `MeituanOrderStatusDimension` 避免第二份事实。
- **最关键的一处「干净」**：`WorkerExecutionRunner` 的分派只认 scheme 前缀，**Worker 层零美团业务规则**——这是本次实现最成功的设计。

**4. 是否已经有必要实施架构骨架与业务开发分离？**
**没有必要做「工程级分离」，但需要「一个窄范围 SPI」。**
理由：仓库已有 `BusinessDatasetDefinition` SPI 先例，证明「平台骨架 + 业务扩展」模式成立；缺的只是把同一模式用到物理校验上。当前只有 1 个业务域，抽取收益无法被验证，而改造会同时变动 6 张已验收表的核验口径。**结论：延后实施，按 §7.3 的量化触发条件启动，届时只抽 `PhysicalOutputVerifierPlugin`，不拆模块、不建 SDK、不建插件生命周期。**

**5. 当前最值得优先补齐的实际功能缺口是什么？**
按序：**(1) 去重规则订正（P0）→ (2) 历史版本可查（P1）→ (3) 退款回调不丢数据（P1）**。这三项都直接影响「数据是否可被正确消费」，优先级高于架构抽取与调度建设。

### 11.2 对 E5-01-03 结论的复核

| E5-01-03 的论断 | 本复盘复核 |
|---|---|
| 订单 DWS 已真实跑通并可独立验证 | **成立**，证据链完整 |
| DWD 数据未冻结，不保证可复现 | **成立**，且本报告进一步明确「参数固定 / 引用固定 / 数据固定」三层区分 |
| 一个发布版本只含一个 Manifest 成员 | **成立**，但本报告发现**更严重的后果**：Pointer 单值使历史统计日**从 API 上消失**，不只是「需分别发布」 |
| 消费方按 `max claim_generation → max task_id` 去重 | **不成立**（本报告 P0-1）。该规则跨 task 不可比，`task_id` 为随机 UUID |

### 11.3 总体判断

美团订单示例已在**真实 Dev 环境跑通完整闭环**，且**平台通用能力的主体边界是清晰的**——24 项通用能力中 22 项新增业务零改动。当前的主要风险**不在架构，而在四处具体的功能与契约缺陷**：

1. 一条**会误导消费方**的去重规则被写进了 DDL 注释与对外契约（P0）；
2. **历史版本不可查**使按日数据集无法支撑趋势查询（P1）；
3. **退款回调在 ACK 之后丢事件**（P1）；
4. 物理校验的**第 7 次复制已近在眼前**，且 Reader 的第 4 份 schema 副本未被计入既有债务记录（P1）。

**架构分离不是当前瓶颈，先把这四项补齐，再按量化触发条件做窄范围 SPI 抽取。**

---

## 12. 范围遵守声明

**本阶段只做只读复盘，未产生任何代码、数据或配置变更。**

- ❌ 未修改任何 Java 代码、SQL/DDL、YAML 配置
- ❌ 未修改数据库（未连接 Dev Doris/MySQL，未执行任何 SQL）
- ❌ 未启动或重启任何服务
- ❌ 未重跑 E5-01-03 端到端验收
- ❌ 未实施模块拆分、API/SPI/SDK 或插件机制
- ❌ 未修改任何已有验收结果
- ❌ 未触碰工作区中既有的 `DatasetPublicationController.java` 注释修改与 4 个临时脚本
- ✅ 唯一新增文件：本报告
- ✅ 唯一其他变更：`docs/README.md` 索引 +1 行

**本报告为「记录」类文档，非权威设计。** 其中 §6.1.4、§6.3.4、§7.3、§9 为**建议与待决策事项**，未经批准不得视为已冻结决策。
