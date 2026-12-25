# E5-07：退款遗留链路可靠性核验

> 文档类型：**核验记录**（非权威，按需追溯）
> 日期：2026-12-24
> 关联：[E5-02 架构复盘](E5-02-meituan-order-example-architecture-review.md)（§6.2 G-1 / §6.3 P1-2 的原始判断，本文对其措辞作订正）、[E5-06 Doris 读写集成测试](E5-06-doris-writer-reader-integration-tests.md)（前一任务）、[业务扩展开发指南](../../development/business-extension-guide.md)（路由配置规则）
> 状态：**未发现静默丢失风险**。退款消息在 Ingestion 侧可靠持久化后才 ACK；在 Task Control 侧因无路由而确定性失败，经 5 次重试后进入 DLT 并留下可追踪账本记录。**但 E5-02 G-1 的「业务事件丢失」表述不准确，本文订正**。
>
> **后续变更（2026-12-25，历史保留）**：美团退款业务实现已从代码中移除 —— `MeituanNotifyType` 不再登记 `refund` 路径与 `meituan-waimai-refund` sourceId，退款专属字段校验、映射分支与相关测试一并删除；`RefundRouteAbsenceReliabilityIntegrationTest` 随之移除。因此本文描述的「退款回调可被接收并 ACK 后进入 DLT」的**当前行为已不成立**：现在退款回调路径会被直接判为 `MEITUAN_CALLBACK_PATH_UNSUPPORTED` 并返回 `{"data":"fail"}`，不落库。本文其余关于 ACK 时序、Outbox 同事务、重试与 DLT 账本的通用结论仍然有效，作为历史证据保留。

---

## 1. 执行前核验

| 项 | 任务声明 | 实测值 | 结论 |
|---|---|---|---|
| 分支 | `feature/developer-edition-example` | `feature/developer-edition-example` | 一致 |
| HEAD 基于 E5-06 | `d063ce8` | `d063ce814911baf191f0908b44f82f7e5a7117b2` | 一致（HEAD 即 E5-06 提交） |
| 本地 vs 远端 | 同步 | `git rev-list --left-right --count HEAD...origin/...` → `0  0` | 完全同步 |
| 遗留内容 | 7 项保留 | 见 §1.1 | 原样保留，未暂存/未提交/未修改 |

### 1.1 任务开始前遗留的工作区内容（已原样保留）

```
 M services/platform-management/src/main/java/.../publication/DatasetPublicationController.java
?? deploy/dev/e5-01-03-inject.py
?? deploy/dev/e5-01-03-ods-digest.py
?? deploy/dev/e5-01-03-run-services.sh
?? deploy/dev/e5-01-03-start-services.sh
?? deploy/dev/e5-05-acceptance.py
?? deploy/dev/e5-05-start-services.sh
```

E5-06 任务开始前遗留的 7 项全部保留。本次提交只含 E5-07 新增文件（见 §9）。

---

## 2. 退款消息真实调用链路

### 2.1 完整链路（含代码入口）

```
① 美团 POST /internal/ingestion/meituan/callbacks/refund
   └─ MeituanCallbackController.receive()                    [Controller:52]
      · 只接收 byte[]，不解析（保留原始字节用于 SHA-256 与验签复算）
      · 始终 HTTP 200，成败只体现在响应体 {"data":"ok"} / {"data":"fail"}

② MeituanCallbackService.handle()                            [Service:80]
   ① 识别类型      MeituanNotifyType.fromPathSegment("refund")
                   → REFUND, officialCode=205, sourceId=meituan-waimai-refund
                   未知路径 → 不落库、不 ACK 成功
   ② 原始留存      MeituanRawCallbackRepository.insertReceived()
                   → INSERT ingestion_source_raw_callback（独立事务，先提交）
   ③ 解析 form     MeituanFormDecoder.decode()
   ④ 验签          MeituanSignatureVerifier.verify()
   ⑤ 字段校验      MeituanNotifyType.requireFields()（退款必需 order_id/refund_id/
                   notify_type/res_type/ctime/timestamp，notify_type 限 part|agree|reject|cancelRefund）
   ⑥ 映射          MeituanEventMapper.map() → 平台 JSON
   ⑦ Ingestion     IngestionEventService.ingest()
   ⑧ 回填 + ACK    markIngested() → CallbackResult.accepted() → {"data":"ok"}

③ IngestionEventService.ingest()                             [Service:51]
   单个 MySQL 事务内：
     INSERT ingestion_record（含 raw_payload 原始字节、payload_sha256）
     INSERT ingestion_event_outbox（delivery_status=PENDING, topic=dp.ingestion.record-accepted.v1）
   幂等键：(source_id, source_instance_id, source_event_id, business_event_type)

④ IngestionOutboxPublisher.publishPending()                  [Publisher:52]
   @Scheduled 轮询，claimNext() 用 FOR UPDATE SKIP LOCKED 领取
   → Kafka send(dp.ingestion.record-accepted.v1, key=ingestionId)
   → markPublished() / markRetry() / markQuarantined()

⑤ IngestionRecordAcceptedKafkaConsumer.consume()             [Consumer:81]
   claim() 领 Retry Ledger → processClaimed()
   业务事务提交后才 acknowledgment.acknowledge()

⑥ IngestionRecordAcceptedService.processInternal()           [Service:68]
   route = routes.getRoutes().get(sourceId)                  [Service:118]
   if (route == null) throw INGESTION_SOURCE_ROUTE_NOT_CONFIGURED   ← 退款在此失败
   → 否则：pipelineClient.requirePublished() → 同一事务内
     INSERT task_ingestion_event_inbox + createTask() + UPDATE disposition=TASK_CREATED

⑦ Worker：WorkerExecutorRegistry.resolve(taskType)           [Registry:82]
   未注册的 taskType → UnsupportedTaskTypeException
```

### 2.2 关键事实：退款族的 sourceId 与订单族分离

`MeituanNotifyType` 明确把两族分开，且注释说明了原因（Task Control 只按 `sourceId` 精确路由到一个 `taskType`）：

```216:222:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/source/meituan/MeituanNotifyType.java
        ORDER("meituan-waimai-order", "ORDER"),
        /** 退款族：205 part/agree。 */
        REFUND("meituan-waimai-refund", "REFUND");
```

---

## 3. ACK 的具体发生位置与触发条件

### 3.1 唯一的成功 ACK 位置

```186:188:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/source/meituan/MeituanCallbackService.java
        // ⑧ 只有 Ingestion 提交成功后才回填并 ACK
        rawCallbacks.markIngested(rawCallbackId, receipt.ingestionId());
        return CallbackResult.accepted(rawCallbackId, receipt);
```

**触发条件**：`ingestion.ingest(...)` 正常返回（即 `ingestion_record` 与 `ingestion_event_outbox` 已在同一事务内提交）。任何异常都走 `ingestionFailed()` 返回 `{"data":"fail"}`。

### 3.2 所有失败路径均不返回成功 ACK

| 失败点 | 返回 | 是否落原始证据 |
|---|---|---|
| 未知回调路径 | `fail` (`MEITUAN_CALLBACK_PATH_UNSUPPORTED`) | 否（连类型都无法确定） |
| 非 form Content-Type | `fail` (`MEITUAN_CONTENT_TYPE_UNSUPPORTED`) | 否 |
| form 解析失败 | `fail` | 是（`PARSE_FAILED`） |
| 验签失败 / 未配置密钥 | `fail` (`MEITUAN_SIGNATURE_*`) | 是（`PARSE_FAILED`） |
| 字段缺失/类型不符 | `fail`（具体码） | 是（`PARSE_FAILED`） |
| 映射失败 | `fail` (`MEITUAN_MAPPING_FAILED`) | 是 |
| **Ingestion 提交失败** | **`fail`**（`safeCode`） | 是（`PARSED` + 错误码） |

关键代码：

```174:186:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/source/meituan/MeituanCallbackService.java
        final IngestionReceipt receipt;
        try {
            receipt = ingestion.ingest(type.source().sourceId(), sourceInstanceId, sourceEventId,
                    BusinessEventType.valueOf(type.source().businessEventType()), occurredAt,
                    "application/json; charset=utf-8", "meituan-" + rawCallbackId, payload);
        } catch (RuntimeException exception) {
            // Ingestion 失败不得 ACK，让美团重试；原始证据已留存，可据此复盘。
```

**结论**：ACK 严格晚于可靠持久化。不存在「Raw Payload 保存失败仍 ACK 成功」或「Outbox 保存失败仍 ACK 成功」的路径。

---

## 4. 持久化与状态关系

| 环节 | 存储 | 关键字段 | 状态可见性 |
|---|---|---|---|
| Raw Payload（证据） | `ingestion_source_raw_callback` | `raw_body`, `body_sha256`, `signature_status`, `parse_status`, `failure_code` | 可查；`parse_status` ∈ RECEIVED / PARSED / PARSE_FAILED |
| Raw Payload（业务） | `ingestion_record.raw_payload` | `payload_sha256`, `record_status=ACCEPTED` | 可查；`loadRawPayload()` 可还原原始字节 |
| Outbox | `ingestion_event_outbox` | `delivery_status` ∈ PENDING / IN_FLIGHT / PUBLISHED / QUARANTINED, `attempt_count`, `last_error_code` | 可查；失败有退避重试（`POW(2, n)` 上限 300s） |
| Kafka | `dp.ingestion.record-accepted.v1` | envelope + headers | 可消费 |
| 消费重试账本 | `task_execution_consumer_retry` | `processing_status` ∈ PROCESSING / RETRY_WAIT / DLT_PENDING / DLT_CONFIRMED / PROCESSED, `attempt_count`, `first_failed_at`, `last_error_code` | 可查；**这是退款失败的核心可追踪记录** |
| 死信账本 | `task_execution_dead_letter` | `forwarding_status` ∈ PENDING / PROCESSING / CONFIRMED, `dlt_record_id`, `last_error_code`, broker topic/partition/offset | 可查；Broker 确认后写 `CONFIRMED` |
| Task Inbox | `task_ingestion_event_inbox` | `disposition` ∈ PROCESSING / TASK_CREATED | 退款**不产生**该行（事务回滚） |

### 4.1 三种「成功」的严格区分

| 事实 | 含义 | 不能推断 |
|---|---|---|
| `{"data":"ok"}` | Ingestion 事务已提交 | ❌ 不等于退款业务已处理 |
| Outbox `PUBLISHED` | Kafka 已确认写入 | ❌ 不等于 Task Control 已创建任务 |
| `TASK_CREATED` | Task Control 已建任务 | ❌ 不等于 Worker 已转换业务数据 |

---

## 5. 是否存在可执行退款路由

### 5.1 结论：**不存在**

| 检查项 | 结果 |
|---|---|
| `task-control/src/main/resources/application.yml` | `routes: {}`（空占位） |
| `task-control/src/main/resources/application-dev.yml` | 仅 1 条：`meituan-waimai-order` → `MEITUAN_ORDER_OBSERVATION` |
| `deploy/compose/compose.yaml` 环境变量路由 | 仅 `TASKCONTROL_INGESTION_ROUTES_CIE2E_*` |
| 全仓库 `meituan-waimai-refund` 出现在配置中 | **0 处**（仅出现在 `MeituanNotifyType` 常量与测试断言） |
| Worker 已注册 taskType | `PIPELINE_EXECUTION`、`PAYMENT_OBSERVATION`、`MEITUAN_ORDER_OBSERVATION`、`MEITUAN_ORDER_DWD_TRANSFORM`、`MEITUAN_ORDER_STATUS_DIM_TRANSFORM`、`MEITUAN_ORDER_DWS_DAILY_AGGREGATE` — **无任何退款类型** |
| 退款 Executor | **不存在** |

### 5.2 退款消息的实际处置结果（真实 MySQL 证据）

新增测试 `RefundRouteAbsenceReliabilityIntegrationTest` 用真实 `task_control_test_db` 验证：

| 断言 | 结果 |
|---|---|
| `service.process(refundEvent)` 抛 `IllegalStateException` | ✅ 消息 `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED` |
| `taskExecution.createTask()` 从未被调用 | ✅ `verify(never())` |
| `pipelineClient.requirePublished()` 从未被调用 | ✅ 路由缺失是第一道拦截 |
| `task_ingestion_event_inbox` 无任何退款行 | ✅ 整笔事务回滚，无半成功痕迹 |
| 对照实验：补上路由后同一消息 `TASK_CREATED` | ✅ 证明缺口在**路由配置**，不在传输/投递/消费机制 |

**因此退款消息不会「被伪装成处理成功」**：它在 Task Control 侧是确定性失败，不是静默成功。

### 5.3 失败后的完整可追踪链

```
退款回调 → Ingestion ACK 成功（已持久化）
         → Outbox PUBLISHED
         → Task Control 消费 → INGESTION_SOURCE_ROUTE_NOT_CONFIGURED
         → task_execution_consumer_retry:
              attempt_count 1..5, processing_status=RETRY_WAIT,
              first_failed_at 记录, last_error_code=INGESTION_SOURCE_ROUTE_NOT_CONFIGURED
         → 达到 max-attempts(5) → processing_status=DLT_PENDING
         → TaskExecutionDeadLetterService.forward()
              → Kafka dp.ingestion.record-accepted-dead-letter.v1
              → task_execution_dead_letter.forwarding_status=CONFIRMED + broker offset
         → 源 Offset 才被 acknowledge
```

该链路已有既有测试佐证：`DE-P0-01-VERIFY.md` §8.4 记录了真实运行的 `attempt_count=5`、`processing_status=DLT_PENDING`、`last_error_code=INGESTION_SOURCE_ROUTE_NOT_CONFIGURED`，并注明「未配置 sourceId 的失败路径 → 5 次重试 → DLT | PASS」。

---

## 6. 是否存在静默丢失风险

### 6.1 结论：**未发现静默丢失风险**

逐项对照任务给出的 C 类定义（「返回成功 ACK，但没有可靠持久化、没有后续处理路由，也没有明确失败或待处理状态」）：

| C 类必要条件 | 实测 | 判定 |
|---|---|---|
| 返回成功 ACK | 是 | — |
| **但**没有可靠持久化 | **否** — `ingestion_record` + `ingestion_event_outbox` 同事务提交，且额外保留 `ingestion_source_raw_callback` 原始字节 | ❌ 不成立 |
| **但**没有后续处理路由 | 部分：无业务路由 | ⚠️ 成立 |
| **但**没有明确失败或待处理状态 | **否** — `task_execution_consumer_retry.last_error_code` + `DLT_PENDING` + `task_execution_dead_letter` 三重可查 | ❌ 不成立 |

**结论：不满足 C 类定义，故不构成静默丢失。**

### 6.2 对 E5-02 G-1 / P1-2 表述的订正（重要）

E5-02 原文写「退款回调会被 Ingestion **ACK 成功**，随后 Task Control 抛 `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED` → **美团已收到成功 ACK 但业务事件丢失**」。

本次核验确认前半段成立，**但「业务事件丢失」不准确**：

- 事件**没有丢失**：`ingestion_record.raw_payload` 完整保留原始字节，`ingestion_event_outbox` 标记 `PUBLISHED`，`task_execution_consumer_retry` 与 `task_execution_dead_letter` 记录了失败与死信确认。
- 准确表述应为：**「退款业务不可用；事件已可靠留存并留下确定性失败记录，但没有任何消费方会把它恢复成任务」**。
- E5-02 建议的「在适配层对未支持类型不 ACK 成功」在**当前语义下并非必要**，因为不 ACK 会让美团无限重试同一报文（Ingestion 侧已成功，重试只会产生幂等 duplicate），既不能产生业务处理，又放大流量。**真正需要的不是改 ACK 语义，而是补路由 + Executor，或显式声明「已接收但不支持」的业务状态。**

本文保留 E5-02 原文不作改写（历史记录），仅在此标注订正。

### 6.3 仍然存在的真实缺口（不是静默丢失，但需明确责任边界）

| # | 缺口 | 性质 | 影响 |
|---|---|---|---|
| R-1 | **退款路由与 Executor 均不存在** | 能力缺失 | 退款业务完全不可用；事件最终停在 DLT |
| R-2 | **DLT Topic 无任何消费方** | 运维缺口 | 死信只能靠人工查 `task_execution_dead_letter` 表或直接消费 Topic；无自动告警、无重放工具 |
| R-3 | **重试账本与死信账本无 HTTP 查询入口** | 可观测性缺口 | `TaskExecutionController` 只有 `POST /internal/tasks`、`POST /{taskId}/attempts`、`GET /{taskId}/attempts/{attemptId}/accepted-result`；查退款失败必须直连 MySQL |
| R-4 | **退款回调当前会消耗美团重试配额后「成功」** | 语义歧义 | 美团收到 `{"data":"ok"}` 后会停止重推。若后续补了 Executor，**已 ACK 的历史退款不会自动补处理**，需要人工从 `ingestion_record` 重放 |
| R-5 | **`ingestion_source_raw_callback.parse_status` 只到 `PARSED`** | 状态粒度 | 该表不反映「已进入 Task Control 但无路由」，追踪必须跨库关联 `task_execution_consumer_retry` |

R-4 是本次核验中最需要业务方知晓的一条：**ACK 语义是「已可靠接收」，不是「已处理」**，而美团按前者停止重推。这与「不把 Raw Payload 保存成功等同于退款业务处理成功」的要求一致，但必须在业务侧形成明确预期。

---

## 7. 已有测试与本次实际执行的测试

### 7.1 本次实际执行的测试（全部真实 MySQL，非 Mock）

测试库为共享 dev MySQL `192.168.1.50:3306` 上的**隔离测试库** `ingestion_test_db` / `task_control_test_db`，使用各服务应用账号。未使用业务库 `ingestion_db` / `task_control_db`。

| # | 测试类 | 项数 | 结果 | 覆盖 |
|---|---|---|---|---|
| 1 | `MeituanCallbackServiceIntegrationTest` | 17 | **PASS** | 含「退款报文映射为 REFUND 事件族并使用独立 sourceId」、验签失败拒绝、未知路径不落库、幂等、冲突不 ACK、Outbox 可被既有机制领取 |
| 2 | `MeituanEventMapperTest` | 23 | **PASS** | 退款族 `sourceId` / 业务键 `refund_id` |
| 3 | `MeituanFormDecoderTest` | 12 | **PASS** | form 解析 |
| 4 | `MeituanSignatureVerifierSyntheticTest` | 10 | **PASS** | 验签算法（合成密钥） |
| 5 | `IngestionEventServiceReliabilityIntegrationTest` | 6 | **PASS** | 含「order / payment / refund 走同一接入路径」、幂等、并发唯一、Outbox 重试与租约 fencing |
| 6 | `IngestionOutboxFailureIntegrationTest` | 1 | **PASS** | **Broker 发送失败时 intake 事实不丢、状态回 PENDING、attempt_count 递增** |
| 7 | `IngestionSourceRouteValidatorTest` | 10 | **PASS** | 路由配置校验 |
| 8 | `IngestionRecordAcceptedServiceTest` | 9 | **PASS** | 含「Pipeline 未发布时不开启本地事务」「任务创建失败时 Inbox 与 Task 一起回滚」 |
| 9 | `IngestionSourceRoutesBindingTest` | 9 | **PASS** | YAML key 转义与静默丢弃检测 |
| 10 | `IngestionRecordAcceptedKafkaConsumerIntegrationTest` | 1 | **PASS** | 真实 Kafka 消费链路 |
| 11 | `TaskExecutionConsumerRetryServiceIntegrationTest` | 6 | **PASS** | 含「最后一次失败转入 DLT 且不再发起新尝试」、租约接管 fencing、业务事务内完成 |
| 12 | `TaskExecutionDeadLetterServiceTest` | 4 | **PASS** | DLT 转发、Broker 确认后写 Ledger、并发租约 |
| 13 | **`RefundRouteAbsenceReliabilityIntegrationTest`（本次新增）** | 3 | **PASS** | 见 §5.2、§7.2 |

合计：**111 项，全部通过**。

### 7.2 本次新增测试

`services/task-control/src/test/java/com/mtx/dataplatform/taskcontrol/ingestion/RefundRouteAbsenceReliabilityIntegrationTest.java`（3 项，真实 MySQL）

| 测试 | 验证点 |
|---|---|
| `refundEventWithoutRouteFailsDeterministicallyAndLeavesNoTask` | 退款事件无路由 → `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED`；不创建任务、不校验 Pipeline、不写 Inbox |
| `refundRouteIsNotConfiguredByDefaultInAnyShippedProfile` | 反向保护：随包配置不含退款路由；若将来加入，该断言失败以提示同步补 Executor 与测试 |
| `refundEventWithRouteStillReachesTaskCreationSoTheGapIsRouteNotTransport` | 对照实验：补路由后同一消息 `TASK_CREATED`，证明缺口在路由配置而非传输机制 |

该测试只写隔离测试库、按自建 `eventId` / `ingestionRecordId` / `sourceEventId` 精确清理，不触碰业务库。

### 7.3 既有测试已覆盖、本次未重复执行的场景

| 场景 | 既有覆盖 | 是否本次执行 |
|---|---|---|
| 退款消息 5 次重试 → DLT CONFIRMED | `DE-P0-01-VERIFY.md` §8.4 真实运行记录 | 未重跑（需要真实 Kafka + 完整服务栈） |
| 真实美团回调端到端 | `E2-02-04` 真实运行记录 | 未执行（任务禁止发送真实退款回调） |
| 真实验签（真实 `consumer_secret`） | 无 | 未验证（见 §8） |

---

## 8. 未验证事项及原因

| # | 项 | 状态 | 原因 |
|---|---|---|---|
| N1 | 真实美团退款回调端到端 | **未验证** | 任务明确禁止向共享 Dev 发送真实退款回调。全部验证使用合成签名与仓库内样本报文 |
| N2 | 真实验签（真实 `consumer_secret`） | **未验证** | 仓库无真实密钥（`NOT_AVAILABLE`）。验签算法有 `MeituanSignatureVerifierSyntheticTest`（10 项）覆盖，但「与美团平台一致」未证明。E5-02 G-2 同此 |
| N3 | 退款消息 5 次重试 → DLT 的**真实运行**复现 | **未复现** | 需要完整服务栈（Ingestion + Kafka + Task Control）。本次以真实 MySQL 的账本测试（#11、#12）证明状态机语义，未跑真实计时重试。历史证据见 `DE-P0-01-VERIFY.md` §8.4 |
| N4 | DLT Topic 是否有运维消费方 | **核验为「无代码消费方」** | 全仓库无监听 `dp.ingestion.record-accepted-dead-letter.v1` 的 `@KafkaListener`。是否有外部运维工具消费**未知** |
| N5 | 退款 ODS / DWD / DWS 数据链路 | **不涉及** | 任务禁止开发退款业务 |
| N6 | 生产环境 | **未涉及** | 全部为 dev 环境隔离测试库 |
| N7 | `ingestion_source_raw_callback` 与 Task Control 账本的跨库关联查询 | **未执行** | 两库物理分离，无跨库查询能力；本次只分别核验两侧状态 |

---

## 9. 缺陷判断与最小修复建议

### 9.1 是否存在「静默丢失」缺陷

**不存在。** 依据见 §6.1。

### 9.2 建议的最小修复（未实施，需批准）

任务允许「确认存在明确静默丢失缺陷时提出最小修复方案」。本次**未发现**该缺陷，因此以下建议均属**超出本任务范围的改进项**，仅作记录，未实施：

| 建议 | 范围 | 是否属最小修复 |
|---|---|---|
| **S-1**：在 `application-dev.yml` 为 `meituan-waimai-refund` 增加路由 + 在 Worker 注册一个「仅记录、不产业务数据」的 `REFUND_OBSERVATION` Executor | 配置 + 1 个 Executor + 1 个 Writer | ❌ 属退款业务开发，任务禁止 |
| **S-2**：把「已接收但不支持」做成显式业务状态（如 `ingestion_record.record_status=UNSUPPORTED`），使退款在 Ingestion 侧即被标注而非走完 5 次重试 | 修改通用 Ingestion 状态机 | ❌ 需改通用消息机制，任务要求先停止并报告 |
| **S-3**：为 `task_execution_consumer_retry` / `task_execution_dead_letter` 增加只读查询接口 | Task Control 新增 2 个 GET 端点 | ⚠️ 可独立做，但与「退款可靠性」非强相关 |
| **S-4**：为 DLT Topic 增加告警或重放工具 | 运维能力 | ❌ 属新基础设施 |

**建议**：本任务不做任何修复。若业务方要求「退款回调不能静默停在 DLT」，最小路径是 S-1（补路由 + 占位 Executor），但那已属退款业务范围，需单独立项。

---

## 10. 结论

| 维度 | 结论 |
|---|---|
| 退款消息真实调用链路 | 见 §2，7 段全部有代码入口 |
| ACK 位置与触发条件 | `MeituanCallbackService:188`，仅当 `ingestion.ingest()` 成功提交后；所有失败路径返回 `fail` |
| 持久化与状态关系 | 见 §4，六层状态均可查 |
| 是否存在可执行退款路由 | **否**（§5.1），Worker 无任何退款 taskType |
| **是否存在静默丢失风险** | **未发现**（§6.1）。ACK 晚于可靠持久化；无路由导致确定性失败 + 重试账本 + DLT 账本三重可追踪 |
| E5-02 G-1 表述 | **需订正**：「业务事件丢失」不准确，应为「业务不可用但事件已可靠留存」 |
| 已有测试 / 本次执行 | 111 项全部通过（§7.1），其中 3 项为本次新增 |
| 未验证事项 | 真实回调端到端、真实验签、真实计时重试（§8） |
| 缺陷 | 未发现静默丢失；存在 5 项能力/可观测性缺口（§6.3 R-1..R-5） |

**最终判断：未发现静默丢失风险。** 退款消息被可靠接收、可靠持久化、可追踪地失败，不会被伪装成业务处理成功。但退款业务能力确实缺失（R-1），且 ACK 语义（「已接收」而非「已处理」）需要业务方明确知晓（R-4）。

---

## 11. 复现步骤

```bash
# 前置：dev MySQL 可达（192.168.1.50:3306），隔离测试库已存在

# 1. Ingestion 侧（退款识别、验签、ACK 位置、Outbox）
INGESTION_TEST_DB_URL="jdbc:mysql://192.168.1.50:3306/ingestion_test_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8" \
INGESTION_TEST_DB_USERNAME=ingestion_app \
INGESTION_DB_PASSWORD="$(cat deploy/compose/secrets/ingestion_db_password)" \
./mvnw -o -pl services/ingestion test \
  -Dtest='MeituanCallbackServiceIntegrationTest,IngestionEventServiceReliabilityIntegrationTest,IngestionOutboxFailureIntegrationTest' \
  -Dsurefire.failIfNoSpecifiedTests=false

# 2. Task Control 侧（路由缺失语义、重试账本、DLT）
TASK_CONTROL_TEST_DB_URL="jdbc:mysql://192.168.1.50:3306/task_control_test_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8" \
TASK_CONTROL_TEST_DB_USERNAME=task_control_app \
TASK_CONTROL_DB_PASSWORD="$(cat deploy/compose/secrets/task_control_db_password)" \
./mvnw -o -pl services/task-control test \
  -Dtest='RefundRouteAbsenceReliabilityIntegrationTest,IngestionRecordAcceptedServiceTest,TaskExecutionConsumerRetryServiceIntegrationTest,TaskExecutionDeadLetterServiceTest' \
  -Dsurefire.failIfNoSpecifiedTests=false

# 3. 人工核验退款失败的可追踪记录（只读）
mysql -h 192.168.1.50 -P 3306 -u task_control_app -p task_control_db -N -B -e "
  SELECT source_id, processing_status, attempt_count, last_error_code, first_failed_at
  FROM task_execution_consumer_retry
  WHERE last_error_code = 'INGESTION_SOURCE_ROUTE_NOT_CONFIGURED' LIMIT 10;"
```
