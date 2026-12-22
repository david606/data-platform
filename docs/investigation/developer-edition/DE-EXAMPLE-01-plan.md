# DE-EXAMPLE-01：美团外卖端到端业务开发 Example 规划

> **文档类型**：只读调查 / 实施计划记录（非权威，默认不加载）。不构成 ADR，不冻结架构决策，不覆盖 `docs/architecture/` 与 `docs/development/` 中的权威设计。
> **状态：部分内容已被取代。** 本计划中的 `WAREHOUSE_TRANSFORM` 命名、Executor 直接访问数据库的描述、以及「零核心改动」表述已被 [DE-EXAMPLE-P1 规格](DE-EXAMPLE-P1-specification.md)（§3.3、§3.5、§8）取代。当前权威落点为该规格文件；本文件保留为规划过程记录。
> **主题归属**：在 MTX Data Platform Developer Edition 现有架构骨架上，规划一个可运行、可学习、可复制的美团外卖业务开发 Example（原 DE-BIZ-01 调整为 DE-EXAMPLE-01）。
> **权威性**：记录 / 计划。结论仅对本轮核验基准与只读窗口有效。计划状态为 **Proposed / 待审核**，未获批准前不得视为已冻结实施范围。
> **维护责任**：工程负责人。更新触发条件：任一阶段完成并回写真实状态，或 HEAD / 平台扩展点 / 证据集发生变化。
> **准入说明**：长期价值为「程序员照着能做完」的 E1～E6 阶段化实施契约，含真实代码路径、验收标准与证据缺口。现有 `DE-P0-02` 只回答「能否开始业务开发」，不回答「具体改哪些模块、按什么顺序、每阶段如何验收」；`DE-P0-01-*` 只证明 POC 闭环。故新增本文件。未改 `docs/README.md`（调查/计划记录默认不进入日常上下文）。
> **本轮明确未做**：未修改任何 Java / SQL / YAML / Shell / Compose / CI / 现有报告；未执行 DDL / DML；未启动、停止或重启任何服务；未操作 dev 运行数据；未创建业务表 / Topic / Dataset；未开发代码；未提交、未推送。

**状态口径（全篇统一）：**

| 状态 | 用法 |
|---|---|
| 已验证 | 当前 HEAD 有实现，且 DE-P0-01 系列有可复核的 dev 真实运行证据 |
| 有代码未验证 | 有实现与测试资产，缺本基线的真实运行证据 |
| 部分实现 | 有骨架或 POC 路径，不覆盖目标语义 |
| 未实现 | 已确认无实现。文档与样本不是实现 |

---

## 1. 执行前 Git 核验

| 项 | 实测 |
|---|---|
| 仓库 | `david606/data-platform`（`origin` = `git@github.com:david606/data-platform.git`） |
| 核验日期 | 2026-12-22 |
| 当前分支 | `feature/idea-developer-edition` |
| 当前 HEAD | `aec2ea3fac453e1120a36a4c6289bf61ec7b25c6` |
| HEAD 说明 | `docs(investigation): add DE-P0-02 business development readiness assessment` |
| 预期短 SHA | `aec2ea3` — **一致** |
| 远端跟踪 | `origin/feature/idea-developer-edition` |
| 与远端同步 | ahead 0 / behind 0（已 `git fetch origin`） |
| 工作区（核验前） | 干净；无已跟踪改动、无未跟踪可见文件 |
| 本轮是否切换分支 / 回退 | 否。HEAD 已含 DE-P0-01 系列与 DE-P0-02 文档提交，按任务要求「以实际 Git 状态为准」，未回退 |
| 本轮是否提交 / 推送 | 否 |

代码基线关系：`aec2ea3` 相对 `1a0138b`（DE-AUDIT-03 代码审计基准）仅新增 `docs/investigation/developer-edition/` 下的文档。**Java / SQL / YAML / Compose / CI 未变**，因此 DE-AUDIT-03 的代码缺口结论与 DE-P0-01 的运行证据在本 HEAD 同时成立。

---

## 2. 结论摘要

**计划可行，但 E3 / E4 存在一处必须先决策的架构硬约束（见 §5.3），不能按「直觉分层」直接开工。**

一句话结论：E1（美团接收适配器）与 E2（ODS Example）可以在**零平台核心改动**的前提下完成，因为平台已提供「来源适配 → 现有 Ingestion → Executor → Writer → 发布 → 查询」的全部扩展点；E4（DWD/DIM/DWS/ADS）**不能**用现有 Executor 链路完成，因为平台的读取路径只承认「一次 Claim = 一行、由 Manifest 逐行发布」的物理对象，没有「读整张 Doris 表」或「多行发布」的能力。

| 判断 | 结论 |
|---|---|
| 能否在**不改变平台通用核心**下完成 E1 | **能**。新增接收端 + 映射层，复用现有 Ingestion 事务与 Outbox |
| 能否在**不改变平台通用核心**下完成 E2 | **能**。新增 datasetId / 表 / Executor / Writer / Reader / 契约，符合 `business-extension-guide.md` 五扩展点 |
| 能否在**不改变平台通用核心**下完成 E3 | **能（仅规格与映射规则）**。标准模型作为 DWD 转换规则交付，不新建第三套物理层 |
| 能否在**不改变平台通用核心**下完成 E4 | **不能完全**。需要一处受控扩展：多行产出 / 整表读取 / 或「每行一个 Claim」的 N 任务展开（三选一，见 §5.3） |
| 能否在**不改变平台通用核心**下完成 E5 | **能（仅认证维度）**。数据集级授权（403）与查询审计表当前不存在，属未实现，不得写成已具备 |
| 需要改平台代码的扩展点 | ①`DorisPhysicalOutputVerifier` 新增核验分支；②`DorisPhysicalLocators` 表白名单；③（E4 专用）多行/整表读取能力 |

---

## 3. Example 总体目标与边界

### 3.1 目标

交付一个**基于现有 Developer Edition 骨架**的完整业务开发 Example，用真实业务场景、官方协议与脱敏真实报文，演示程序员如何从零把一个外部业务源接入平台并跑到可查询：

外部美团回调 → 接收与验签 → 原始留存 → Ingestion → Kafka → Task → Executor → Doris ODS → 标准模型 → 数仓分层 → Dataset 发布 → Gateway API Key 查询。

### 3.2 是 / 不是

| 是 | 不是 |
|---|---|
| 平台扩展点的**教学样例**，可复制到京东 / POS / 淘宝 | 独立于 Developer Edition 的演示系统 |
| 使用**官方协议**与**脱敏真实报文**，合成样本显式标注 | 生产级美团业务系统 |
| 每个阶段都有可执行验收标准与真实证据 | 架构演示：不建没有业务意义的表和任务 |
| 受控规模（单门店 / 单日 / 少量订单） | 全量回调类型、全量商品、多平台并行 |
| 复用已通过 DE-P0-01 验证的控制面 | 重新设计控制面 / 发布协议 / Pointer 语义 |

### 3.3 明确的非目标（本轮不规划为必做）

XXL-JOB / DolphinScheduler 调度平台、Flink / Spark、Redis、完整 IAM 与组织角色、DAG 引擎、通用数据质量平台、管理 UI、Kubernetes、多租户、京东 / POS / 淘宝适配器、生产上线参数。

---

## 4. 现有能力盘点（已验证 / 有代码未验证 / 未实现）

### 4.1 已验证（DE-P0-01 真实运行通过，本 HEAD 代码相同）

| 能力 | 关键代码路径 | 证据 |
|---|---|---|
| 内部 JSON 接入 + 原始留存 + Outbox 同事务 | `services/ingestion/.../event/IngestionEventService.java`、`IngestionEventController.java` | VERIFY §8.2、RESUME-01 §5 |
| Outbox → Kafka `dp.ingestion.record-accepted.v1` | `ingestion/outbox/IngestionOutboxPublisher.java` | VERIFY §8.3 |
| Task Control 消费 + Inbox + Task 创建 | `task-control/.../ingestion/IngestionRecordAcceptedService.java` | RESUME-01 §5（`taskId=3476549e…`） |
| 未配路由 → 5 次重试 → DLT | 同上 L116-117、`TaskExecutionConsumerRetryService` | VERIFY §8.4（`INGESTION_SOURCE_ROUTE_NOT_CONFIGURED`） |
| Worker 定向 Claim + Lease + Fencing | `worker-runtime/.../claim/WorkerExecutionClaimRepository.java`、`WorkerExecutionPollingLoop.java` | WORKER-01 §4–8 |
| Executor 执行（任务类型，非 DAG） | `worker-runtime/.../executor/OrderWorkerExecutor.java` | WORKER-01 §9 |
| Doris ODS 写入（Claim 四元组隔离） | `worker-runtime/.../output/DorisOdsOrderWriter.java` | WORKER-01 §10 |
| Write Intent → Manifest → Validation → Prepare → Publish → Pointer | `platform-management/.../publication/**` | PUBLISH-02、PUBLISH-03 |
| Data Service 按 Pointer 成员精确路由 Reader | `data-service/.../queryexecution/reader/PhysicalReaderRegistry.java` | PUBLISH-03 §7 |
| Doris 查询三方对账 | `DorisOdsOrderPhysicalReader` + Doris `SELECT` | PUBLISH-03 §8 |
| Gateway 认证拒绝边界（401 / 404） | `gateway/.../auth/CallerAuthenticationFilter.java` | VERIFY §8.1 |
| 未发布不可查询（404 `DATASET_NOT_PUBLISHED`） | `PublishedDatasetVersionResolver` | VERIFY §8.9 |

### 4.2 有代码但未完成本基线真实运行验证

| 能力 | 已有实现 | 缺的验证 | 是否阻塞 Example |
|---|---|---|---|
| Gateway **有效** API Key 正向查询 | 过滤器 + Identity 哈希仓库 + 集成测试 | DE-P0-01 未用合法明文调用成功（明文 caller 文件不存在） | 阻塞 E5 验收，不阻塞 E1–E4 |
| 支付观察 POC 全链路 | `PaymentObservationExecutor`、`DorisOdsPaymentWriter`、`DorisOdsPaymentPhysicalReader`、`ods_payment_poc.sql` | 指南 §12 为另一窗口人工验证，非本基线 Task | 否。它是 E2 的最佳模板 |
| Worker Heartbeat 续租 | Runner 装配 5s < lease 30s | 执行窗口约 362ms，未采到续租 | 否 |
| 第二 Worker 互斥 / 过期 Claim 接管 | Claim SQL + lease | DE-P0-01 禁止第二实例 | 否 |
| 本机 local 基础设施与 local Doris | `compose.infrastructure.yaml`、`compose.doris-poc.yaml` | 本轮不启动；local Doris 地址历史不可达 | 否（Example 在 dev 跑） |
| 本分支 CI | `ci.yml` 完整 E2E（LocalFile） | `on.push.branches` 不含本分支 | 否 |
| 180 个 `*Test` / 66 个 `*IntegrationTest` | 存在 | 本轮未执行 `mvn` | 否 |

### 4.3 未实现（Example 必须补的空白）

| 缺口 | 现状 | 证据 |
|---|---|---|
| 美团接收适配器 | 无 Java 包。仅 `docs/integration/meituan-waimai-ingestion.md` + 12 份脱敏样本 | 全仓 `*.java` 检索 `meituan\|waimai` 无业务实现 |
| 来源签名验证（任何来源） | 全仓无 HMAC/MD5 `sig` 验签实现 | `DE-P0-02` §3.1、`business-extension-guide.md` §8.4 |
| `application/x-www-form-urlencoded` 接入 | `IngestionEventService` L59-61 只接受 `application/json` | `CONTENT_TYPE_UNSUPPORTED` |
| 来源 ACK（`{"data":"ok"}`） | 成功返回 `IngestionReceipt` JSON | `IngestionReceipt.java` |
| 退款任何产物 | 0 个 Row / Contract / Executor / Writer / Reader / 表 | `platform-contracts/.../poc/` 无 Refund 类；`deploy/compose/doris/` 仅 2 张表 |
| 标准订单 / 支付流水 / 退款模型 | 仅有「支付观察」POC，且刻意声明不是流水 | `OdsPaymentPocRow` Javadoc |
| DWD / DIM / DWS / ADS | 全仓 0 处实现；Scheduler 为空壳 | `services/scheduler/.../Application.java` 仅启动类 |
| 多行产出 / 整表读取 | 一次 Claim 严格 1 行；Manifest 严格 1 成员 | 见 §5.3 |
| 数据集级访问授权（403） | 过滤器只认证不鉴权 | `CallerAuthenticationFilter` 无 ACL 分支 |
| 查询审计表 | 仅日志含 `keyId` / `callerId` | 无审计表 |

---

## 5. 六条决定方案形态的硬约束

以下全部为本轮从代码实测得出，是「能不能这样规划」的判断依据，不是推测。

### 5.1 Ingestion 只接受 JSON object

```59:61:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/event/IngestionEventService.java
        if (!"application/json".equalsIgnoreCase(baseContentType(contentType))) {
            throw new IllegalArgumentException("CONTENT_TYPE_UNSUPPORTED");
        }
```

并且 L74-77 要求 payload 必须是 JSON **object**（`PAYLOAD_JSON_OBJECT_REQUIRED`）。美团回调是 form，因此**必须**在适配器内完成「form → JSON object」转换，不能直连。

### 5.2 路由只按 `sourceId` 匹配，不含事件类型

```116:117:services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionRecordAcceptedService.java
        IngestionSourceRoutes.Route route = routes.getRoutes().get(sourceId);
        if (route == null) throw new IllegalStateException("INGESTION_SOURCE_ROUTE_NOT_CONFIGURED");
```

`Route` 只携带 `pipelineId / pipelineVersion / taskType`（`IngestionSourceRoutes.Route`），`business_event_type` 入库但不参与路由。

**推论（重要）**：一个 `sourceId` 只能对应**一个** `taskType`。美团订单、支付观察、退款若要走不同 Executor，**必须使用不同 `sourceId`**（如 `meituan-waimai-order` / `meituan-waimai-payment` / `meituan-waimai-refund`），由适配器按回调类型选择。这是零平台改动的可行做法；若坚持单 sourceId，则需扩展路由键为 `(sourceId, eventType)`，属平台核心变更，**本计划不采用**。

### 5.3 一次 Claim 严格等于一行物理记录（E4 的根因）

四处硬约束共同锁死「单行」语义：

| 约束 | 位置 | 内容 |
|---|---|---|
| Executor 输出正文解析 | `platform-contracts/.../ClaimOutputContentParser.java:76` | `rows.size() != 1` 直接拒绝 |
| Manifest 成员 | `worker-runtime/.../LocalWorkerManifestWriter.java:283` | `manifest.put("members", List.of(member))`，恒 1 成员 |
| 有类型 Manifest 行数 | 同上 `writeClaimRowManifest` | `rowCount` 硬编码 `1L` |
| PM 物理核验 | `DorisPhysicalOutputVerifier.java:229`、`:321` | `member.rowCount() != 1L` → mismatch |
| Reader 行数 | `DorisOdsOrderPhysicalReader.java:243` | `rowCount != 1` → violation |
| Locator 形态 | `DorisPhysicalLocators.java:65`、`DorisOdsOrderPhysicalReader.java:272` | 固定 5 段：`表/task/attempt/fencing/generation`，指向**一行** |

同时 `IngestionRawPayloadResolver.java:71` 要求 Executor 输入**恰好 1 个** `inputRef`，且只解析 `ingestion-record/{uuid}/raw-payload`。

**推论**：Executor 只能读「一条 Ingestion 原始报文」，不能读 Doris 表。因此 DWD/DIM/DWS/ADS 这类「多输入、多输出」的分层计算**无法**用现有 Executor 链路表达。这是 E4 必须单独决策的原因，不是实现细节。

唯一现存的「多行物理对象」是**遗留兼容路径**：`poc_events` + `worker-output-v2`（`{"rows":[...]}`），由 `DorisPhysicalReader.decodeWorkerOutputV2` 解码。但该契约在 `PocReadModel` 中被定义为「每行 `order_id` 为非空白 string」，且被 `business-extension-guide.md` §9 标为历史兼容，不适合承载 DWS/ADS。

### 5.4 新增 ODS 表必须改平台两处（已知技术债）

- `DorisPhysicalLocators.java:19` — `ALLOWED_TABLES = Set.of("poc_events","ods_order_poc","ods_payment_poc")` 硬编码白名单。
- `DorisPhysicalOutputVerifier.verify`（L81-111）— 按表名分支到 `verifyOdsOrder` / `verifyOdsPayment` / `verifyLegacyOutput`。

`business-extension-guide.md` §9 已如实记录：这是**唯一仍需改平台逻辑的扩展点**，抽象方案风险高于当前范围。E2 必须承担这部分改动。

### 5.5 Storage Profile 与 Reader 严格一一对应

`PhysicalReaderRegistry` 构造期双向校验：配了 Profile 没有 Reader → 启动失败；有 Reader 未声明 Profile → 启动失败；重复 → 启动失败。`WorkerOutputTypeRegistry` 另行拒绝两个 Writer 共用同一 Profile。

**推论**：E2 的 3 类输出需要 **3 个独立 Storage Profile**，并同步追加到 `services/data-service/src/main/resources/application-dev.yml` 的 `storage-profiles`（当前 4 条：`local-worker-output-v1`、`doris-poc-events-v1`、`doris-ods-order-poc-v1`、`doris-ods-payment-poc-v1`）。注意 `SPRING_APPLICATION_JSON` 写法是**整体替换**，不是追加。

### 5.6 Gateway 白名单 + 只有认证、没有授权

- 查询路由 `POST /api/datasets/*/queries/*/versions/*/execute` 使用通配，**新数据集自动可达，无需改 Gateway 配置**。
- 但新增**事件族**（如 `FULFILLMENT`）必须在 `services/gateway/src/main/resources/application.yml` 显式加路由——当前 ORDER / PAYMENT / REFUND 三条已逐条枚举。
- `CallerAuthenticationFilter` 只做认证：通过即转发，**无 403 授权分支**，`X-Caller-Id` 下游 `QueryExecutionController` 不消费。

**推论**：E5 的「未授权拒绝」在现状下只能等价于「未认证拒绝（401）」，不能宣称具备数据集级授权。必须如实标注。

---

## 6. E1～E6 现状、缺失与真实代码路径

### 6.1 E1：美团外卖接入 Example

**目标**：POST form 接收 → 官方 MD5 验签 → 原始报文留存 → 通知类型识别 → 映射为平台内部 JSON → 复用现有 Ingestion 事务 → 返回 `{"data":"ok"}`。幂等与乱序在适配层与 ODS 层分别处理。

| 子项 | 现状 | 真实代码路径 / 入口 |
|---|---|---|
| HTTP POST Form | **未实现** | 需新增 Controller；现有 `IngestionEventController` 只收 JSON（L32-46） |
| 官方签名验证 | **未实现** | 需新增；算法依据 `docs/integration/meituan-waimai-ingestion.md` §2 第 6 条 + 指南 p42 |
| 原始报文留存 | **部分实现**（仅 JSON 路径已验证） | `IngestionEventService.ingestInTransaction` L123-147 写 `ingestion_record.raw_payload`；`loadRawPayload` L158-164 |
| 通知类型识别 | **未实现** | 需按回调路径/字段识别；参考样本目录 `docs/integration/samples/meituan/` |
| 订单事件 | **部分实现** | `BusinessEventType.ORDER` + `OrderWorkerExecutor`（只认 `order_id`） |
| 支付事件 | **部分实现** | `BusinessEventType.PAYMENT` + `PaymentObservationExecutor`（认 `order_id`/`pay_type`/`amount`/`currency`） |
| 退款事件 | **未实现** | `BusinessEventType.REFUND` 存在，但无任何 Refund Executor / Row / 表 |
| 幂等 | **已验证**（平台层） | `uq_ingestion_record_idempotency(source_id, source_instance_id, business_event_type, source_event_id)`，`V2__add_source_instance_identity.sql` |
| 乱序 | **未实现** | 平台无事件时间/版本裁决；需在 ODS 或 DWD 层按来源时间处理 |
| ACK | **未实现** | 现有返回 `IngestionReceipt`（`IngestionReceipt.java`） |
| Outbox / Kafka | **已验证** | `ingestion_event_outbox` → `dp.ingestion.record-accepted.v1` |

**关键设计约束（E1 必须遵守）**

1. **原始 form 必须原样留存**，不能只存转换后的 JSON。`ingestion_record.raw_payload` 存的是转换后的 JSON，因此适配器需要**自己的原始留存表**（同库同事务优先）。
2. **不得把美团协议侵入平台核心**：新增代码放独立包（建议 `services/ingestion/.../source/meituan/`），不改 `event/` 下现有类。
3. **验签失败不得 ACK、不得写可信事实**。
4. **不猜测**：样本 `sig` 已被替换为 `REDACTED`，签名算法条文属 `VERIFIED_OFFICIAL`，但**未用真实密钥复核两次解码与空值拼接**（`meituan-waimai-payload-analysis.md` §4）。这是 E1 的最大证据缺口。
5. **嵌套 JSON 需二次解码**：本轮实测样本中 `wmAppOrderFoods`、`poiReceiveDetail`、`activity`、`food` 的值是**百分号编码后的 JSON 文本**，`parse_qsl` 解一层后仍是 `%5B%7B...`，必须再 `URLDecoder` 一次才能 `json.loads`。这是实现必踩点。

**样本覆盖范围（决定 E1 可验收边界）**

| 回调 | 样本 | 官方 | E1 能否验收 |
|---|---|---|---|
| 非接单订单状态 441（`status` 2/4/8/9） | 有 4 份 | docDetail/441 | **能** |
| 非接单配送状态 440 | 有 1 份（`logistics_status=20`） | docDetail/440 | **能** |
| 出餐状态 855 | 有 4 份 | docDetail/855 | **能** |
| 出餐完成 969 | 有 1 份 | docDetail/969 | **能** |
| 代运营部分退款 `notify_type=part` / `agree` | 有 2 份 | 接近 205 | **能（标注为代运营入口）** |
| 接单必接：已支付 172 / 取消 199 / 全额退款 202 / 部分退款 205 | **无** | 有 | **不能**，列为待补证据 |
| 退款 `reject` / `cancelRefund` / 到账结果 | **无** | 官方写明餐饮外卖不提供到账通知 | **不能** |
| 独立支付回调 | **无** | 无此回调 | 不建 |

### 6.2 E2：Doris ODS Example

**目标**：为订单 / 支付观察 / 退款建立三套独立 ODS 数据集，完整走通 Contract → Write Intent → Manifest → Validation → Publication → Data Service 查询。

| 子项 | 现状 | 真实代码路径 |
|---|---|---|
| 订单 ODS 表 | **部分实现**（POC 表，非正式模型） | `deploy/compose/doris/ods_order_poc.sql`、`deploy/dev/doris-poc-schema.sql` |
| 支付 ODS 表 | **部分实现**（POC 表） | `deploy/compose/doris/ods_payment_poc.sql` |
| 退款 ODS 表 | **未实现** | 需新增 DDL |
| Doris DDL | **部分实现** | 上述两文件 + `deploy/dev/doris-poc-schema.sql`（三张表） |
| Dataset Contract | **部分实现** | `OdsOrderPocReadModel`、`OdsOrderV2PocReadModel`、`OdsPaymentPocReadModel`；`META-INF/services` 4 行注册 |
| Write Intent | **已验证** | `POST /internal/write-intents`（`WriteIntentController`） |
| Manifest | **已验证** | `POST /internal/write-intents/{id}/manifest`（`ManifestRegistrationController`） |
| Validation | **已验证** | `POST /internal/write-intents/{id}/validation`，`ruleSetVersion=1`（`PocValidationRuleSetConfiguration`） |
| Publication | **已验证** | `.../prepare-publication`、`POST /internal/publications/{id}/publish` |
| Data Service 查询 | **已验证** | `POST /internal/datasets/{datasetId}/queries/{queryId}/versions/{v}/execute`（`QueryExecutionController`） |

**必须遵守的隔离规则**

- **不得改造 `ods_order_poc`**。它是 DE-P0-01 的验收资产（`taskId=3476549e…` 那一行仍被 PUBLISH-03 引用）。新业务用新表名，例如 `ods_meituan_order` / `ods_meituan_payment_observation` / `ods_meituan_refund`。
- **不得占用 `dataset.poc.*`**。新 `datasetId` 建议 `dataset.example.meituan-*`，避免与 POC 已发布 Digest / Pointer 冲突。
- **Contract Digest 不可原地升级**（`business-extension-guide.md` §3.1）。加字段或加过滤算子必须新建 datasetId。
- **一个 Storage Profile 只能对应一个 Writer**（§5.5）。

**每个 ODS 类型的最小改动清单（固定 13 项）**

| # | 动作 | 文件位置 | 改平台代码 |
|---|---|---|---|
| 1 | 物理行契约 + `ClaimOutputSchema` | `platform-contracts/.../example/OdsXxxRow.java` | 否 |
| 2 | Contract + Query Definition | `platform-contracts/.../example/OdsXxxReadModel.java` | 否 |
| 3 | 数据集声明 | `platform-contracts/.../example/OdsXxxDatasetDefinition.java` | 否 |
| 4 | 注册一行 | `platform-contracts/src/main/resources/META-INF/services/com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition` | 否 |
| 5 | Executor | `services/worker-runtime/.../executor/XxxExecutor.java` | 否 |
| 6 | 物理写入端口 | `services/worker-runtime/.../output/DorisXxxWriter.java` | 否 |
| 7 | 输出类型 Writer | `services/worker-runtime/.../output/OdsXxxOutputTypeWriter.java` | 否 |
| 8 | 注册 Writer Bean | `services/worker-runtime/.../doris/DorisWorkerOutputConfiguration.java` | **是**（加 `@Bean`） |
| 9 | 物理 Reader | `services/data-service/.../reader/DorisXxxPhysicalReader.java` | 否 |
| 10 | Storage Profile | `services/data-service/src/main/resources/application-dev.yml` | 否（配置） |
| 11 | PM 物理核验 | `DorisPhysicalOutputVerifier` + `DorisPhysicalLocators` | **是** |
| 12 | Doris DDL | `deploy/compose/doris/ods_xxx.sql` + `deploy/dev/doris-poc-schema.sql` | 否 |
| 13 | 来源路由 | `services/task-control/src/main/resources/application.yml` | 否（配置） |

> 建议：3 个 Reader 用**同一个参数化实现**注册 3 次（不同 profile / 表 / RowMapper），避免把「按表复制」的重复再放大三倍；现有 `DorisOdsOrderPhysicalReader` / `DorisOdsPaymentPhysicalReader` 的对称重复不必在本轮重构。

### 6.3 E3：统一订单、支付、退款标准模型 Example

**目标**：定义跨来源的标准订单 / 支付流水 / 退款流水模型，含字段映射、金额标准化、事件关系、重复与乱序规则。

**现状**：**未实现**。全仓无「标准订单 / 统一模型 / 金额域」实体；唯一可复用的是金额规范化：

```137:159:platform-contracts/src/main/java/com/mtx/dataplatform/contracts/poc/OdsPaymentPocRow.java
    public static String normalizeAmount(String rawAmount) {
        ...
        return value.setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString();
    }
```

**必须避免的重复开发**：

| 已有能力 | 不得重做 |
|---|---|
| 金额规范化（拒绝 >2 位小数、拒绝负数、上限校验） | 复用 `OdsPaymentPocRow.normalizeAmount` 的规则，不要写第二套 |
| 支付观察 vs 支付流水的边界 | `OdsPaymentPocRow` Javadoc 已声明「不是支付流水」；美团无支付交易号，不得伪造流水 |
| 幂等键 | 平台层 `(source_id, source_instance_id, business_event_type, source_event_id)` 已可用 |
| 来源时间戳 | 样本中 `ctime` / `timestamp` / `utime` / `order_confirm_time` 已存在，直接采用，不自行造时间 |

**关键业务结论（来自真实报文核验，不是推测）**

1. **美团非接单订单报文没有支付交易号**。`payType=2` 只表示在线支付（`meituan-waimai-payload-analysis.md` §7）。因此标准支付模型在美团链路上只能是 **PAYMENT_OBSERVATION**，`payment_transaction_id` 必须为 NULL 并显式标注缺失。
2. **退款必须关联原支付**（AGENTS.md 业务约束），但美团样本无原支付流水号 → 该关联在美团链路上**无法成立**。E3 必须在模型上留字段，在 Example 中显式记录为 NULL + 原因，**不得用订单号伪造关联**。
3. **`agree` 不是到账**（官方：退款推送不是到账通知）。退款状态机必须区分「申请 / 同意 / 驳回 / 撤销 / 到账」，美团只能提供前四者中的 `part` 与 `agree`。
4. **金额字段不可互换**：`total`（元，订单总价）≠ `poiReceiveDetail.onlinePayment`（分，用户在线支付款）≠ `poiReceiveDetail.wmPoiReceiveCent`（分，商家应收）≠ `shippingFee`（元）≠ `poiReceiveDetail.logisticsFee`（分）。同一笔金额的元/分两种表示**不能相加**。
5. **订单金额不能直接当支付流水**（旧 trade-flow 的做法已被明确拒绝）。

**落点决策（避免建第三套物理层）**：E3 的产出是**规格 + 映射规则 + 转换 SQL**，物理落地并入 E4 的 DWD 层。理由：标准模型与 DWD 明细在语义上高度重合，另建一层会产生三份重复事实，违反「同一事实只在一个权威位置维护」。

### 6.4 E4：DWD / DIM / DWS / ADS Example

**目标**：一个规模受控但完整可运行的数仓案例，明确每层输入、输出、表结构、计算方式、调度入口。

**现状**：**全层未实现**。`services/scheduler` 只有启动类；全仓无 `dwd_` / `dim_` / `dws_` / `ads_` 表或代码（历史生产证据中的 `dwd_trade_*` 属旧系统，不得当作本工程能力）。

| 层 | 输入 | 输出 | 计算方式 | 现状 |
|---|---|---|---|---|
| DWD | ODS 三表（Doris） | `dwd_meituan_order_detail` / `dwd_meituan_payment_observation` / `dwd_meituan_refund_detail` | Doris `INSERT OVERWRITE` + `SELECT` 清洗、标准化、去重 | 未实现 |
| DIM | ODS 订单内嵌 `wm_poi_name` / `app_poi_code` / `wmAppOrderFoods` | `dim_meituan_poi` / `dim_meituan_food` | 从 ODS 抽维，`UNIQUE KEY` upsert | 未实现 |
| DWS | DWD + DIM | `dws_meituan_poi_daily` | 按 `poi_code + dt` 聚合：订单数、GMV、商家应收、退款额 | 未实现 |
| ADS | DWS | `ads_meituan_poi_operation` | 经营指标：GMV 排名、退款率、客单价 | 未实现 |

**必须解决的执行入口问题（§5.3 的直接后果）**

现有 Executor 无法完成「读多表、写多行」。三个候选方案，**必须由审核者选定其一**：

| 方案 | 做法 | 平台改动 | 优点 | 缺点 |
|---|---|---|---|---|
| **A（推荐）** | 新增 Executor `DATA_TRANSFORM`（原计划名 `WAREHOUSE_TRANSFORM`，已废弃）：输入一条「转换命令」Ingestion 报文（JSON，含 `transformId` + `dt`），Executor 按 `transformId` 映射到**固定白名单 SQL**，执行 Doris `INSERT OVERWRITE`；Claim 输出是**一行运行记录**（transformId / dt / 影响行数 / 状态） | 新增 1 Executor + 1 输出类型（运行记录表）+ 1 张运行记录表 | 零分派逻辑改动；复用 Task / Fencing / 幂等 / 发布；运行可审计、可重放 | DWS 数据本身不进入 Dataset 查询面（仅运行记录可发布） |
| B | 新增「多行输出类型」：扩展 parser / manifest / verifier / reader 支持 `rows.size() > 1` | **平台核心 4 处改动** | DWS/ADS 可直接发布查询 | 触碰 §5.3 全部四处硬约束，风险最高，与「不重新设计平台」冲突 |
| C | 每个聚合行 = 一个 Claim = 一个 Task（N 任务展开） | 0 | 完全复用现有单行路径 | N 个 Task 打同一聚合结果；规模一变大就不可用；语义别扭 |

**推荐 A**，并把 ADS 的对外查询在 E5 中用**受控规模**解决：ADS 行数控制在个位数（如 3 个门店 × 1 天），若确需经 Gateway 查询，再单独评估方案 B 或 C 的最小实现。这样 E4 交付「可运行的数仓分层」，E5 交付「可查询的对外接口」，两件事不互相绑架。

**调度入口**：方案 A 下，触发方式为「Ingestion 一条 transform 命令报文 → Task → Executor」。这**就是**真实的调度入口（Task Control 权威），不需要 XXL-JOB。若要定时，再评估 Scheduler 最小实现——**本轮不规划**，避免把调度平台建设误当 Example 前置。

### 6.5 E5：Gateway API Key 外部查询 Example

**目标**：API Key 生成与配置 → 数据集访问授权 → Gateway 查询入口 → Data Service 查询 → 未授权拒绝 → 审计与异常处理。

| 子项 | 现状 | 真实代码路径 |
|---|---|---|
| API Key 生成与配置 | **有代码未验证** | `deploy/compose/create-local-secrets.sh` L119-147；`ApiKeyCredentialRepository`（只存 SHA-256） |
| 凭证格式 | **已验证** | `X-Api-Key: <keyId>.<secret>`（`ApiKeyAuthenticationService.parse`） |
| Gateway 查询入口 | **已验证（拒绝侧）** | `POST /api/datasets/*/queries/*/versions/*/execute`（`gateway/application.yml`） |
| Data Service 查询 | **已验证（内部）** | `QueryExecutionController` L37-43 |
| 未授权拒绝 | **仅认证维度已验证** | 401 `UNAUTHORIZED` / 503 `AUTHENTICATION_UNAVAILABLE`（`CallerAuthenticationFilter` L73-100） |
| 数据集访问授权（403） | **未实现** | 过滤器无 ACL 分支 |
| 审计 | **部分实现** | 仅日志 `keyId` / `callerId`，无审计表 |

**必须如实标注的边界**：

- E5 的「未授权拒绝」= **未认证拒绝**，不是数据集级授权。
- 「复用现有权限机制，不开发完整 IAM」→ 因此 E5 **不新增** ACL 表、角色模型。
- 查询审计若要落地，最小形态是「新增一张查询审计表 + 在 `QueryExecutionService` 记录 `callerId / datasetId / queryId / 结果行数 / 耗时`」。这属平台核心改动，**建议列为可选子项**，由审核者决定是否纳入 E5 范围。

### 6.6 E6：开发文档 Example

**目标**：程序员可照着完成的文档，必须映射真实代码、接口、Topic、表和运行入口。

| 文档 | 现状 | 缺口 |
|---|---|---|
| 业务 Example 总览 | 无 | 需新建（本计划 §3 / §6 可作为骨架） |
| 模块及目录结构 | 有 | `docs/development/01-engineering-structure.md` 可复用，需补 Example 模块位置 |
| 接入开发步骤 | **缺关键一页** | `business-extension-guide.md` §8.4 已承认：缺少「如何写来源适配器（form / 验签 / ACK → 现有 Ingestion）」的短路径 |
| 字段映射及标准化 | 有证据，无规格 | `meituan-waimai-payload-analysis.md` §5 字段矩阵可作输入，需转成映射表 |
| ODS 建表和发布 | 有 | `business-extension-guide.md` §4 步骤表可直接用 |
| 标准模型开发 | 无 | 依赖 E3 产出 |
| 数仓分层开发 | 无 | 依赖 E4 决策 |
| Gateway 查询开发 | 有 | `docs/integration/ods-v2-order-query-onboarding.md` 可作模板 |
| 测试、调试和验收 | 部分 | 需补 Example 专用验收清单与命令 |

**文档纪律**：`business-extension-guide.md` 是**权威**文档，Example 文档是**派生**材料，必须链接回权威文档，不得复制正文形成第二份事实源。

---

## 7. 真实业务数据与协议证据清单

状态口径沿用 `meituan-waimai-payload-analysis.md`：`VERIFIED_SAMPLE` / `VERIFIED_OFFICIAL` / `OFFICIAL_DOC_UNCONFIRMED` / `MISSING_SAMPLE` / `CONFLICT`。

### 7.1 真实脱敏样本（12 份，均在仓库）

| 文件 | 回调 | 关键字段 | 证据状态 |
|---|---|---|---|
| `order/non-accepting-order-status-2.form` | 441 | `status=2`、`payType=2`、`total=17.25`、`originalPrice=33.45`、`shippingFee=3.7`、60 字段 | `VERIFIED_SAMPLE`；`status=2` 与官方 441 文字 **CONFLICT** |
| `order/non-accepting-order-status-4.form` | 441 | `status=4` | `VERIFIED_SAMPLE` |
| `order/non-accepting-order-status-8.form` | 441 | `status=8`，无 `delivery_available` | `VERIFIED_SAMPLE` |
| `order/non-accepting-order-status-9.form` | 441 | `status=9`，无 `delivery_available` | `VERIFIED_SAMPLE` |
| `order/non-accepting-delivery-status.form` | 440 | `logistics_status=20`，21 字段 | `VERIFIED_SAMPLE` |
| `order/meal-assessment-food-done-1-on-time-2.form` | 855 | `food_done_status=1`、`on_time_status=2` | `VERIFIED_SAMPLE` |
| `order/meal-assessment-food-done-2-on-time-0.form` | 855 | `2/0` | `VERIFIED_SAMPLE` |
| `order/meal-assessment-food-done-2-on-time-1.form` | 855 | `2/1` | `VERIFIED_SAMPLE` |
| `order/meal-assessment-food-done-3-on-time-2.form` | 855 | `3/2` | `VERIFIED_SAMPLE` |
| `order/meal-done.form` | 969 | `source=0`，7 字段 | `VERIFIED_SAMPLE` |
| `refund/partial-refund-notify-part.form` | 代运营部分退款 | `notify_type=part`、`refund_id=80000000001`、`money=7.17`、`res_type=2` | `VERIFIED_SAMPLE`（非 205 必接入口的已证实样本） |
| `refund/partial-refund-notify-agree.form` | 同上 | `notify_type=agree`，同一 `refund_id` | `VERIFIED_SAMPLE` |

### 7.2 本轮实测的报文结构事实（供实现直接使用）

- 全部样本为 `application/x-www-form-urlencoded; charset=UTF-8`，`sig` 已替换为 `REDACTED`。
- **嵌套字段是二次编码**：`wmAppOrderFoods`（4 个商品）、`poiReceiveDetail`（16 个键）、`activity`、`food` 的值解一层后仍是 `%5B%7B...`，需再 `URLDecoder` 一次才是合法 JSON。
- `wmAppOrderFoods[]` 含 `appFoodCode`、`food_name`、`price`、`quantity`、`boxPrice`、`box_num`、`mtSkuId`、`mtSpuId`、`skuId`、`spec`、`unit` 等 → **DIM 商品维度的直接来源**。
- `poiReceiveDetail` 含 `onlinePayment`（分）、`wmPoiReceiveCent`（分）、`logisticsFee`（分）、`foodShareFeeChargeByPoi`（分）、`reconciliationExtras`（元，内含 JSON）、`actOrderChargeByMt` / `actOrderChargeByPoi`（数组）。
- 订单样本 60 字段、约 5–9 KB；历史上界观测到 77,224 bytes（未复测）。`ingestion.event.max-payload-bytes` 默认 1,048,576，容量充足。
- **无任何样本包含支付交易号、渠道流水号或原支付交易号**。

### 7.3 官方协议证据（`VERIFIED_OFFICIAL`）

| 结论 | 来源 | 备注 |
|---|---|---|
| 订单 / 配送 / 出餐回调为 POST form | 指南 p4、docDetail/172、175、178、441、440、855、969 | 取消 199 与退款 202/205 **未写 HTTP Method** → `OFFICIAL_DOC_UNCONFIRMED` |
| 成功 ACK 为 `{"data":"ok"}`，`data` 必填 | 各 docDetail 响应示例 | 指南 p4 明确：只返回 HTTP 200 或 `{"message":"ok"}` **不算成功** |
| 签名：除 `sig` 外按参数名字母序 `&` 连接，接 `请求URL + ? + 排序参数 + consumer_secret`，UTF-8 MD5 小写十六进制 | 指南 p42 | 验签写**两次解码**；空值也参与拼接 |
| 退款回调端口要求 80 或 8080 | 退款页 | 正式网络配置需单独核对 |
| 退款 `notify_type`：`part` / `agree` / `reject` / `cancelRefund` 为不同节点，`agree` 不是到账 | docDetail/205、202 | 餐饮外卖退款推送**不提供**到账成功/失败 |
| 接单与非接单必须不同 AppID，回调地址不可复用 | 指南 p46 | 决定 E1 只能验收非接单链路 |
| 已支付订单 172 为接单必接；已确认 175 已不再必接 | 指南 p4、docDetail/172 | — |

### 7.4 待补充证据（缺失即不得实现为「已支持」）

| 缺口 | 影响 | 补齐方式 |
|---|---|---|
| 接单 AppID 的 172 / 199 / 202 / 205 真实脱敏 form | 无法实现与验收接单必接链路、用户/客服取消区分（`deal_op_type`）、全额退款 | 在接单应用订阅对应回调后抓取 |
| 真实密钥下的签名复核（两次解码 + 空值拼接） | 验签实现可能对真实报文误判 | 用测试应用 `consumer_secret` 对原始 form 复算 |
| 重试次数 / 间隔 / 响应时限 | 幂等与超时策略只能保守设定 | 官方未写明，需实测或向美团确认 |
| 各回调的稳定事件 ID | 幂等键只能依赖组合键 | 需确认 `timestamp` 在重试时是否稳定 |
| `status=2` 在 441 的官方语义 | 样本与官方文字 **CONFLICT** | 需官方确认，不得自行解释 |
| 退款 `reject` / `cancelRefund` 报文 | 退款状态机不完整 | 抓取对应 `notify_type` |
| 同一订单两笔不同 `refund_id` | 多次退款聚合未验证 | 抓取真实多次退款 |
| 门店 / 商品主数据（`shopInfoChanged`） | DIM 维度只能从订单快照反推 | 订阅 `shopInfoChanged` 回调 |

---

## 8. E1～E6 依赖关系

```text
        ┌──────────────────────────────────────────┐
        │ P1 规格冻结（E3 映射规格 + 证据缺口清单） │
        └───────────────┬──────────────────────────┘
                        │ 字段/金额/幂等规则先定，否则 E1 映射与 E2 字段无法确定
                        ▼
        ┌──────────────────────────────────────────┐
        │ P2 E1 美团接收适配器                      │
        │ form → 验签 → 原文留存 → ACK → Ingestion  │
        └───────────────┬──────────────────────────┘
                        │ 产出 Ingestion 记录（sourceId 分族）
                        ▼
        ┌──────────────────────────────────────────┐
        │ P3 E2 ODS Example（订单 / 支付观察 / 退款）│
        └───────────────┬──────────────────────────┘
                        │ ODS 三表是 DWD 的唯一输入
                        ▼
        ┌──────────────────────────────────────────┐
        │ P4 E3+E4 标准模型与数仓分层               │
        └───────────────┬──────────────────────────┘
                        │ 需要一个已发布数据集做外部查询验收
                        ▼
        ┌──────────────────────────────────────────┐
        │ P5 E5 Gateway API Key 外部查询            │
        └───────────────┬──────────────────────────┘
                        ▼
        ┌──────────────────────────────────────────┐
        │ P6 E6 文档与端到端验收                    │
        └──────────────────────────────────────────┘
```

| 依赖 | 说明 | 可否并行 |
|---|---|---|
| P1 → P2 | 字段映射、金额口径、幂等键必须先定 | 否 |
| P2 → P3 | ODS Executor 需要真实形状的 JSON（由适配器产出） | 否 |
| P3 → P4 | DWD 读 ODS 三表 | 否 |
| P5 依赖 P3 | Gateway 查询可用 E2 的 ODS 数据集，**不强制**等 P4 | **P5 可与 P4 并行** |
| P6 依赖 P1–P5 | 文档必须映射已实现内容 | 否 |

**P5 可提前**：E5 只需一个已发布数据集。若 P4 决策（§6.4 方案 A/B/C）迟迟未定，E5 用 `dataset.example.meituan-order` 即可独立验收，不被 E4 绑架。

---

## 9. 分阶段实施计划（6 阶段）

### P1：规格冻结与证据补齐

**目标**：把「不确定」变成「有据可查或明确标注缺失」，避免后续阶段反复返工。

**最小修改范围**（仅文档）：
- 新增 `docs/integration/meituan-field-mapping.md`（或并入 `meituan-waimai-ingestion.md` 的新章节，优先后者以满足「同一主题唯一权威文档」）
- 内容：标准字段字典、金额口径表（元/分/精度/币种）、事件关系、幂等键候选、乱序规则、§7.4 缺口清单

**不做**：不改代码、不建表、不改配置。

**验收标准**：
1. 每个标准字段都能追溯到「官方文档章节」或「样本文件 + 字段名」或「显式标注为合成」。
2. 金额字段给出元/分/精度/是否可相加的明确结论，且与 `meituan-waimai-payload-analysis.md` §6 一致。
3. 幂等键候选给出稳定性论证；无法论证的标 `MISSING_SAMPLE`。
4. 缺口清单逐条给出「补齐方式」与「不补齐时 E1 的降级验收边界」。

### P2：E1 美团接收适配器

**最小修改范围**：

| 类型 | 路径 | 说明 |
|---|---|---|
| 新增 | `services/ingestion/.../source/meituan/MeituanCallbackController.java` | 接收 form；返回 `{"data":"ok"}` |
| 新增 | `.../source/meituan/MeituanSignatureVerifier.java` | MD5 验签（两次解码 + 空值拼接） |
| 新增 | `.../source/meituan/MeituanFormDecoder.java` | form 解析 + 嵌套 JSON 二次解码 |
| 新增 | `.../source/meituan/MeituanEventMapper.java` | 回调类型识别 + 映射为平台 JSON + 选 sourceId |
| 新增 | `.../source/meituan/MeituanRawCallbackStore.java` | 原始 form 留存（body bytes + content-type + params + sig 结果 + 解析状态） |
| 新增 | `services/ingestion/src/main/resources/db/migration/V3__create_meituan_raw_callback.sql` | 原始留存表 |
| 复用（不改） | `IngestionEventService`、`IngestionEventController` | 适配器转成 JSON 后调用现有内部入口 |

**关键决策（需审核确认）**：适配器放在 `services/ingestion` 内（保持九服务），还是新增第十个服务。**推荐前者**：避免跨服务 DB 访问（AGENTS.md 规则 3），且 DE-P0-02 §3.3 已建议「独立 Controller」。

**验收标准**：
1. 用仓库内一份脱敏 form（如 `non-accepting-order-status-2.form`）POST：验签失败 → 非 `{"data":"ok"}`、原始 body 已留存、无 Ingestion 记录。
2. 验签成功 → 返回 `{"data":"ok"}`；`ingestion_record` 有对应行；`payload_sha256` 可追溯；Outbox `PUBLISHED`。
3. 原始留存表能按 `order_id` / 回调类型查询，且 `sig` 值**不入库**。
4. 同一 form 重复 POST → 幂等，`ingestion_record` 仍 1 行。
5. 覆盖 441(status 2/4/8/9)、440、855、969、代运营部分退款 part/agree 共 12 份样本的解析（**不要求**全部走完 Task/Doris）。
6. 接单必接报文缺失时，代码**不假装支持**：对应分支返回明确「未支持」而非静默成功。

### P3：E2 ODS Example

**最小修改范围**：按 §6.2 的 13 项清单 × 3 类输出（订单 / 支付观察 / 退款）。

**额外平台改动（必须显式列出）**：
- `DorisPhysicalLocators.ALLOWED_TABLES` 增加 3 个表名
- `DorisPhysicalOutputVerifier.verify` 增加 3 个分支
- `services/data-service/src/main/resources/application-dev.yml` 增加 3 条 `storage-profiles`
- `services/task-control/src/main/resources/application.yml` 增加 3 条路由（对应 3 个 sourceId）

**验收标准**：
1. 3 张新 Doris 表 `DESC` 结果与各自 `ClaimOutputSchema` 逐列一致（名称/类型/NULL/KEY）。
2. 一条经适配器接入的美团订单报文，经 Task → Worker 落到 `ods_meituan_order`，Claim 四元组恰好 1 行。
3. 三类数据集各自完成：Write Intent `OPEN` → Manifest `OUTPUT_REGISTERED` → Validation `PASSED`（`ruleSetVersion=1`）→ Prepare `PREPARED` → Publish `COMMITTED`，Pointer `revision=1`。
4. Data Service 内部查询命中，返回字段与 Doris `SELECT` 一致。
5. **POC 未受影响**：`ods_order_poc` / `ods_payment_poc` 行数不变；`dataset.poc.ods-orders-v2` 的 Pointer `revision` 仍为 1；共享 `dataset.poc.ods-orders` 仍 404。
6. 支付观察行**不含**支付交易号字段值（NULL + 标注），退款行**不含**伪造的原支付关联。

### P4：E3 + E4 标准模型与数仓分层

**前置决策（必须先定）**：§6.4 的方案 A / B / C。

**方案 A 下的最小修改范围**：

| 类型 | 路径 | 说明 |
|---|---|---|
| 新增 | `deploy/compose/doris/dwd_meituan_order_detail.sql` 等 7 张表 DDL | DWD×3、DIM×2、DWS×1、ADS×1 |
| 新增 | `services/worker-runtime/.../executor/transform/DataTransformExecutor.java` | `taskType=DATA_TRANSFORM`（原计划名 `WAREHOUSE_TRANSFORM` 已废弃）；`transformId` → 固定 SQL 白名单；Executor 不直接操作数据库，职责下沉到 Engine + DataAccess |
| 新增 | `.../output/WarehouseRunRecordRow.java` + `DorisWarehouseRunRecordWriter.java` + `OdsWarehouseRunRecordOutputTypeWriter.java` | 运行记录作为 Claim 输出 |
| 新增 | `platform-contracts/.../example/WarehouseRunRecordReadModel.java` + `DatasetDefinition` | 运行记录数据集（可发布、可查询） |
| 新增 | `deploy/compose/doris/warehouse_run_record.sql` | 运行记录表 |
| 修改 | `DorisWorkerOutputConfiguration`（`@Bean`）、`DorisPhysicalLocators`、`DorisPhysicalOutputVerifier` | 同 §5.4 |
| 配置 | `application-dev.yml` storage profile、`task-control` 路由（sourceId 如 `meituan-warehouse`） | — |

**验收标准**：
1. 7 张表创建成功，`DESC` 符合设计。
2. 触发一次 `transformId=dwd_order` 的 Task：Claim `SUCCEEDED`，运行记录 1 行，DWD 表行数与 ODS 可对账（逐条 SQL 校验）。
3. 依赖顺序执行 `dwd → dim → dws → ads`，每步运行记录可查。
4. 重跑同一 `dt`：`INSERT OVERWRITE` 幂等，DWS/ADS 行数不翻倍。
5. DWS 指标可被 SQL 反算验证：`SUM(dwd.order_amount)` = `dws.gmv`（同门店同日）。
6. ADS 指标与 DWS 一致（如退款率 = 退款额 / GMV）。
7. 运行记录数据集发布成功且可查询（证明「分层计算有真实调度入口与可审计证据」）。

### P5：E5 Gateway API Key 外部查询

**最小修改范围**：
- **零代码**（若不含审计表）：由密钥持有人用现有脚本流程发放一个已登记 `keyId` 的明文（gitignore 目录），执行一次经 Gateway 的查询。
- **可选**：若审核批准审计表，新增 `data_service` 迁移 + `QueryExecutionService` 记录点（属平台核心改动，需单独批准）。

**验收标准**：
1. 无 `X-Api-Key` → 401 `UNAUTHORIZED`。
2. 错误 Key → 401。
3. 有效 Key → 200，`rows` 与内部 Data Service 查询结果、Doris `SELECT` 三方一致。
4. 未发布数据集 → 404 `DATASET_NOT_PUBLISHED`。
5. 经 Gateway 打 `/internal/**` → 404 `ROUTE_NOT_FOUND`。
6. 报告中**不得**出现明文 Key；**不得**把「认证通过」写成「已授权访问该数据集」。

### P6：E6 文档与端到端验收

**最小修改范围**：

| 类型 | 路径 | 说明 |
|---|---|---|
| 新增 | `docs/development/example-meituan-waimai/README.md` | Example 总览 + 目录 + 一键复现步骤 |
| 新增 | `docs/development/example-meituan-waimai/01-adapter.md` | E1 接入开发步骤（补 `business-extension-guide.md` §8.4 缺的那一页） |
| 新增 | `docs/development/example-meituan-waimai/02-ods.md` | ODS 建表与发布（指向指南 §4） |
| 新增 | `docs/development/example-meituan-waimai/03-warehouse.md` | DWD/DIM/DWS/ADS |
| 新增 | `docs/development/example-meituan-waimai/04-query.md` | Gateway 查询（指向 `ods-v2-order-query-onboarding.md`） |
| 修改 | `docs/README.md` | 登记上述文档为派生材料 |
| 修改 | `docs/development/business-extension-guide.md` §8.4 / §9 | 回写「来源适配器路径已实现」与新增扩展点事实 |

**验收标准**：
1. 文档中出现的每个类名、接口路径、Topic、表名、`taskType`、`sourceId` 都能在仓库中检索到。
2. 新开发者仅凭 Example 文档 + 启动指南，能列出：基础设施命令、九服务启动、联调开关、适配器为何不直连 `/api/ingestion`、如何新增第二类 ODS。
3. 文档明确区分「已验证 / 有代码未验证 / 未实现」，不出现「已支持」而无证据的表述。

---

## 10. 每阶段最小修改范围汇总

| 阶段 | 新增文件 | 修改文件 | 是否改平台核心 | 是否改 Doris | 是否改配置 |
|---|---|---|---|---|---|
| P1 | 1（文档） | 0 或 1（并入权威文档） | 否 | 否 | 否 |
| P2 | 6（4 Java + 1 迁移 + 1 测试） | 0 | 否 | 否 | 否 |
| P3 | ~30（3 类 × 契约/Executor/Writer/Reader/DDL + 测试） | 5（`DorisWorkerOutputConfiguration`、`DorisPhysicalLocators`、`DorisPhysicalOutputVerifier`、`application-dev.yml`、`task-control application.yml`） | **是（2 处，已知技术债）** | 是（3 张表） | 是（3 profile + 3 路由） |
| P4 | ~12（7 DDL + 3 Java + 契约 + 测试） | 3（同 P3 的两处 + `DorisWorkerOutputConfiguration`） | **是** | 是（7 张表 + 1 运行记录表） | 是（1 profile + 1 路由） |
| P5 | 0（或 2，含审计表） | 0（或 1） | 否（或 **是**） | 否 | 否 |
| P6 | 5（文档） | 2（`docs/README.md`、扩展指南） | 否 | 否 | 否 |

**平台核心改动的总量**：`DorisPhysicalLocators` + `DorisPhysicalOutputVerifier` 是不可避免的（`business-extension-guide.md` §9 已承认）。除此之外，P2 与 P5 为零核心改动。

---

## 11. 风险与待补充材料

### 11.1 高风险

| 风险 | 影响 | 缓解 |
|---|---|---|
| **§5.3 单行约束**导致 E4 无法按直觉实现 | 若强行用 Executor 做 DWD，会反复撞墙或被迫改平台核心 | P4 前必须先定方案 A/B/C；推荐 A |
| 验签未用真实密钥复核 | 真实回调可能全部验签失败，E1 上线即不可用 | P1 补齐真实密钥复算；E1 保留「验签失败但不丢原文」的降级路径 |
| 幂等键稳定性未知（`timestamp` 是否随重试变化） | 重复回调可能产生重复 ODS 行 | 组合键设计留可替换点；ODS 层用 Claim 四元组兜底；DWD 层按来源时间去重 |
| 接单必接报文缺失 | 只能验收非接单链路，Example 覆盖不完整 | 文档显式标注；不虚构 172/199/202/205 支持 |
| 每个 Claim 一个 Task，规模受限 | 大批量订单需 N 个 Task | Example 明确受控规模（单门店 / 单日 / 少量订单）；批量化列为后续 |

### 11.2 中风险

| 风险 | 缓解 |
|---|---|
| `sourceId` 分族（order/payment/refund 三个 sourceId）与业务直觉不符 | 在 P1 文档中解释原因（§5.2），并给出「未来扩展路由键」的备选方案 |
| 3 套 Reader 重复代码 | 参数化 Reader 单实现注册 3 次 |
| Storage Profile 与 Reader 双向强校验易踩 | 文档给出「改一处必须改另一处」的检查清单 |
| 新增表未同步 `deploy/dev/doris-poc-schema.sql` 与 `deploy/compose/doris/` | 两处必须同时改（现有两份 DDL 已存在此约束） |
| `SPRING_APPLICATION_JSON` 整体替换语义 | 文档明确「追加必须列出全部 Profile」 |

### 11.3 待补充材料

1. 接单 AppID 的 172 / 199 / 202 / 205 脱敏 form（含 `deal_op_type`）。
2. 真实 `consumer_secret` 下的验签复算记录（含空值与中文两次解码）。
3. 美团各回调的重试次数 / 间隔 / 响应时限。
4. 各回调的稳定事件 ID 或可证明稳定的组合键。
5. `status=2` 在 441 的官方语义澄清（当前 CONFLICT）。
6. 退款 `reject` / `cancelRefund` 报文。
7. 同一订单两笔不同 `refund_id` 的样本。
8. `shopInfoChanged` 回调（DIM 门店主数据来源）。
9. 一个有效 Gateway API Key 明文（由密钥持有人发放，不入仓库、不入报告）。

---

## 12. 最终开发顺序建议

**推荐顺序：P1 → P2 → P3 → P5 → P4 → P6**（即把 E5 提前到 E4 之前）。

理由：

1. **P5 只需一个已发布数据集**，P3 完成后即可独立验收，不被 P4 的方案决策阻塞。
2. **P4 是唯一需要架构决策的阶段**，把它推后可以给决策留时间，同时不空等。
3. **P6 必须最后**，因为文档要映射已实现内容；提前写会变成「设计文档冒充实现记录」。
4. 若审核者更看重「数仓分层」的完整性，则用 P1 → P2 → P3 → P4 → P5 → P6；两种顺序的 E1/E2 交付物完全相同。

**如果只能做一件事**：做 P2（E1 适配器）。它是整条链路的入口，也是 `business-extension-guide.md` §8.4 明确承认缺失的那一页；做完它，平台才第一次能接收真实外部来源。

**如果只能做两件事**：P2 + P3。这两阶段覆盖「外部数据接入 → ODS 落地 → Dataset 发布 → 内部查询」的完整闭环，且**零平台核心改动**（除已承认的两处白名单/核验分支）。

---

## 附录 A. 十个必答问题

| # | 问题 | 答案 |
|---|---|---|
| 1 | 哪些能力可直接复用？ | Ingestion JSON 事务 + Outbox、Kafka 投递与重试/DLT、Task 权威状态与 Fencing、Claim/Lease、Executor SPI、Writer/Reader 注册机制、Contract/Query 声明与 Bootstrap、Write Intent → Manifest → Validation → Publication → Pointer、Data Service 按 Pointer 精确路由、Gateway 认证过滤器。见 §4.1 |
| 2 | 哪些已通过 DE-P0-01 真实运行验证？ | §4.1 全表。核心是：JSON 接入 → MySQL/Outbox → Kafka → Task → 定向 Worker → Doris ODS → 人工发布 → Data Service 查询，三方对账为 Doris |
| 3 | 哪些有代码但缺运行验证？ | Gateway 有效 Key 正向查询、支付观察 POC 全链路、Heartbeat 续租、第二 Worker 互斥、local 基础设施与 local Doris、本分支 CI、180/66 测试未执行。见 §4.2 |
| 4 | 哪些尚未实现？ | 美团适配器、任何来源验签、form 接入、来源 ACK、退款全部产物、标准模型、DWD/DIM/DWS/ADS、多行/整表读取、数据集级授权、查询审计表、Scheduler 业务、多输入 Executor。见 §4.3 |
| 5 | 哪些只需配置或文档？ | 来源路由（`task-control.ingestion.routes`）、Storage Profile（`application-dev.yml`）、Pipeline 创建与发布（内部 API）、API Key 发放（脚本 + gitignore 明文）、字段映射规格（P1 文档）、Doris 建表脚本执行。见 §6.2 第 10/13 项、§6.5、§6.6 |
| 6 | 哪些 Example 必须新增代码？ | E1 适配器（6 个文件）；E2 三类 ODS（~30 文件 + 2 处平台改动）；E4 分层（7 DDL + Transform Executor + 运行记录类型 + 2 处平台改动）；E5 仅在批准审计表时新增。E3 与 E6 以规格/文档为主 |
| 7 | E1～E6 依赖关系？ | P1 → P2(E1) → P3(E2) → P4(E3+E4) → P6(E6)；P5(E5) 只依赖 P3，可与 P4 并行。见 §8 |
| 8 | 能否不改变平台通用核心完成？ | E1 能；E2 需 2 处已承认的技术债（locator 白名单 + 核验分支）；E3 能（规格）；E4 **不能完全**（§5.3 单行约束，需三选一决策）；E5 能（仅认证维度）。见 §2、§5 |
| 9 | 如何确保真实可运行又不冒充生产？ | ①只用仓库内脱敏真实样本与官方文档；②合成样本显式标注；③每阶段验收必须含「Doris SQL 对账」或「样本文件 → 记录」的可复核链路；④文档与报告强制区分四态（已验证/有代码未验证/部分实现/未实现）；⑤不占用 `dataset.poc.*` 与 `ods_*_poc`；⑥不宣称具备未实现的授权与审计 |
| 10 | 最小合理分阶段顺序？ | P1 规格 → P2 E1 → P3 E2 → P5 E5 → P4 E4 → P6 文档（见 §12）。若必须串行按 E 编号，则 P4 在 P5 之前 |

## 附录 B. 本轮检查的关键文件

**基线报告**：`DE-P0-02`、`DE-P0-01-VERIFY`、`DE-P0-01-RESUME-01`、`DE-P0-01-WORKER-01`、`DE-P0-01-PUBLISH-01/02/03`、`DE-AUDIT-03`、`DE-PLAN-01`、`b0-01-business-development-readiness`

**接入与协议**：`docs/integration/meituan-waimai-ingestion.md`、`meituan-waimai-payload-analysis.md`、`samples/meituan/README.md`、`samples/meituan/manifests/sample-inventory.md`、12 份 `.form` 样本

**权威开发文档**：`docs/development/business-extension-guide.md`、`01-engineering-structure.md`、`idea-local-startup-guide.md`、`docs/integration/ods-v2-order-query-onboarding.md`、`docs/README.md`

**代码（实测行号）**：
- `ingestion/event/IngestionEventService.java`（L59-61 仅 JSON、L74-77 仅 object、L123-147 原始留存+Outbox、L158-164 原文解析）
- `ingestion/event/IngestionEventController.java`、`IngestionReceipt.java`、`BusinessEventType.java`
- `task-control/ingestion/IngestionRecordAcceptedService.java`（L116-117 仅按 sourceId 路由）、`IngestionSourceRoutes.java`（L46 模式）、`IngestionSourceRouteValidator.java`
- `worker-runtime/execution/IngestionRawPayloadResolver.java`（L71 恰好 1 个输入、L78 ref 模式）
- `worker-runtime/execution/executor/{OrderWorkerExecutor,PaymentObservationExecutor,WorkerExecutorRegistry}.java`
- `worker-runtime/execution/{ClaimOutputTypeWriter,LocalWorkerManifestWriter,DorisWorkerOutputWriterAdapter}.java`
- `worker-runtime/doris/DorisWorkerOutputConfiguration.java`
- `platform-contracts/.../{ClaimOutputSchema,ClaimOutputContentParser,PublishedDatasetSnapshot,QueryCapability,FieldDefinition}.java`（parser L76 单行）
- `platform-contracts/.../poc/{OdsOrderPocRow,OdsOrderV2PocReadModel,OdsPaymentPocRow,OdsPaymentPocReadModel,PocReadModel}.java`（`normalizeAmount` L137-159）
- `platform-management/.../manifest/{DorisPhysicalLocators,DorisPhysicalOutputVerifier,ManifestRegistrationService}.java`（locator L19/L65、verifier L229/L321）
- `platform-management/.../publication/{WriteIntentService,DatasetPublicationService,DatasetPublicationPreparationService}.java`
- `data-service/.../queryexecution/{QueryExecutionController,QueryPlanner}.java`、`reader/{PhysicalReaderRegistry,DorisOdsOrderPhysicalReader,DorisOdsPaymentPhysicalReader,DorisPhysicalReader,LocalFilePhysicalReader,MockPhysicalReader}.java`（order reader L243/L272）
- `gateway/auth/CallerAuthenticationFilter.java`、`gateway/src/main/resources/application.yml`
- `identity/apikey/{ApiKeyAuthenticationService,ApiKeyCredentialRepository,InternalAuthenticationController}.java`
- `scheduler/Application.java`（空壳）

**配置与部署**：`deploy/compose/doris/ods_order_poc.sql`、`ods_payment_poc.sql`、`deploy/dev/doris-poc-schema.sql`、`deploy/environments/.env.dev.example`、`.env.local.example`、`deploy/compose/create-local-secrets.sh`、`services/data-service/src/main/resources/application-dev.yml`、`services/task-control/src/main/resources/application.yml`、`.github/workflows/ci.yml`、`.run/README.md`

## 附录 C. Git 状态保持

本文件为唯一新增路径。未修改任何 Java / SQL / YAML / Shell / Compose / CI / 现有报告。未执行 commit / push。计划结束时 `git status` 相对 `aec2ea3fac453e1120a36a4c6289bf61ec7b25c6` 仅新增本文件。

**停止点：计划已形成，等待审核。不自动提交、不推送、不开始 P1。**
