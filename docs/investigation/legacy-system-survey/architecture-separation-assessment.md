# 现存系统与 MTX Data Platform Developer Edition 架构分离评估

- 文档类型：**架构评估记录**（非权威设计）。不替代 `docs/architecture/` 中的任何权威条目，不构成已批准的分离方案。
- 评估日期：2026-12-25。
- 依据：
  - 现存系统调研 R1–R6（`docs/investigation/legacy-system-survey/`）。
  - **Developer Edition 当前真实代码**，HEAD `ca138e75112744a0a4cde5ce7e8f208d07a99468`，本次逐文件核验。
  - 现存系统代码，HEAD `2d56d39ce999b6b880dcfc35e43d6b96380e9699`，按需抽查。
- 边界：未修改任何代码、数据库、配置或运行环境。未实施任何架构改造。未新建 SDK/API/SPI。

> 本文的每一条「已实现 / 未实现 / 不合理」结论都附代码路径或实测数字。设计文档只用于交叉核对，不作为「已实现」的依据。

---

## 0. 结论摘要

| 问题 | 结论 |
|---|---|
| 现在是否具备业务架构分离条件 | **不具备** |
| 主要障碍 | ① 平台核心仍有 4 处按表/按业务的硬编码；② 业务规则放在 9 个服务共同依赖的 `platform-contracts` 模块里；③ 调度、指标层、主数据体系整体不存在 |
| 最小分离范围（若强行推进） | 只能分离「接入适配」这一层，且需先解决 `platform-contracts` 的业务污染 |
| 最该先做的一件事 | 修 `DorisPhysicalOutputVerifier` 的按表分支（E5-09 自定的门禁条件已触发且已越过一次） |
| 明确不该现在做 | 拆 Maven 模块、建 SDK、建插件生命周期、把 101 个指标模板搬进 DE、按 ODS/DWD/DWS 分层拆服务 |

---

## 1. 现存系统与 Developer Edition 能力对照表

图例：**有** = 生产可用且有数据 / 代码完整；**部分** = 代码存在但范围受限；**无** = 不存在；**未验证** = 代码存在但缺真实环境证据。

### 1.1 数据接入与渠道适配

| 能力 | 现存系统 | Developer Edition | 证据 |
|---|---|---|---|
| 通用 JSON 接入入口 | 有（4 张来源事件表） | 有（`POST /internal/ingestion/events/{ORDER\|PAYMENT\|REFUND}`，5 个 `X-*` 头） | DE `IngestionEventController:44-58` |
| 多平台验签 | 有（4 套算法：MD5 三种变体 + AES） | 部分（仅美团 MD5，且未与真实平台密钥比对） | R2 §2.3–§5.3；DE `MeituanSignatureVerifier` |
| 外部协议适配独立入口 | 有（`/mt/{type}`、`/jd/djsw/{type}`、`/tb/acceptOrder`、`/order/store-push`） | 有（`/internal/ingestion/meituan/callbacks/{notifyType}`，独立 Controller） | DE `MeituanCallbackController:26-30`，类注释明确说明「为什么单独一个 Controller」 |
| 原始报文留存 | 有（100 分片 MySQL + 文件归档 + 永久元数据 + 双键定位） | 部分（`ingestion_record.raw_payload` LONGBLOB + `ingestion_source_raw_callback.raw_body`，**无分片、无归档、无 TTL**） | DE `V1__create_ingestion_intake_tables.sql:11`、`V3__create_meituan_raw_callback.sql:24` |
| 接入幂等 | 有（Storage `uk_source_sha256` + 事件表唯一键 + 冲突审计） | 有（`uq_ingestion_record_idempotency(source_id, business_event_type, source_event_id)` + `uq_ingestion_outbox_event`） | DE `V1:17-18` |
| 可靠投递 | 有（Kafka + Core MySQL Outbox/Inbox fallback，200/批，水位表） | 部分（Outbox 有，**无 Inbox、无 HTTP 补拉 fallback、无消费水位**） | DE `ingestion_event_outbox` 状态机含 `QUARANTINED` |
| 主动补查（Pickup） | 有（8 种类型、1513 万任务、租约 + 预算 + 依赖唤醒） | **无** | R2 §7；DE 全仓无 pickup 概念 |
| 出站限流 | 部分（京东 RPM+60s 冷却、富智云 Redis 租约；美团/淘宝无） | **无** | R2 §3.5、§4.5、§5.5 |
| 接入失败审计 | 有（5 阶段 + `request_id + sha256` 关联，生产 3,655 条） | 部分（`ingestion_source_raw_callback` 有 `signature_status`/`parse_status`/`failure_code`） | DE `V3:33-37` |
| 第三方配置管理 | 有（`trade_thirdparty_config` + 30 分钟缓存 + 京东双键校验） | **无**（凭据走环境变量/配置） | R2 §8 |

### 1.2 原始数据存储与标准化

| 能力 | 现存系统 | Developer Edition | 证据 |
|---|---|---|---|
| 原文与元数据分离 | 有（元数据永久 + BLOB 热 14 天 + 归档 60 天） | **无**（原文直接存 MySQL LONGBLOB，无生命周期） | DE `V1:11` |
| 原文双键定位 | 有（`storageId + payloadSha256` 强制） | 部分（`payload_sha256` 有，但读取只按 `ingestion_id`） | DE `V1:12`；`IngestionEventController:62` |
| 预处理/清洗扩展点 | 有（`Preprocess` SPI，但只有 1 个实现：非法 Unicode 替换） | **无** | R4 §2 |
| 标准化（Mapper 层） | 有（12 个 FactMapper + 4 套 `*MapperSupport`） | 部分（`MeituanEventMapper` 1 个） | R4 §3 |
| 金额单位规范化 | 有（3 种单位 + 逐渠道缺值策略） | 部分（`OdsMeituanOrderRow.normalizeAmount`，元/分双列并存） | DE `MeituanOrderExecutor:167-170` |

### 1.3 订单、支付、退款模型

| 能力 | 现存系统 | Developer Edition | 证据 |
|---|---|---|---|
| 统一事实契约 | 有（`CanonicalChangeSet` 13 槽位 + `CdmEnums` 7 套标准枚举） | **无**（无 Canonical 模型；ODS/DWD 各一张固定列表） | R4 §1、§4 |
| 订单模型 | 有（109 列，含 6 个 Domain 版本 + 溯源三元组） | 部分（`dwd_meituan_order` 26 列，无版本、无溯源三元组，只有 `source_raw_payload_sha256`） | DE `deploy/compose/doris/dwd_meituan_order.sql` |
| 支付模型 | 有（逐笔流水，富智云真实多笔） | **无** | R3 §4.1；DE 无支付事实表 |
| 退款模型 | 有（退款 + 退款商品 2 表，四渠道） | **无**（美团退款回调当前返回 `MEITUAN_CALLBACK_PATH_UNSUPPORTED`） | `business-extension-guide.md:8.4` |
| Domain 版本裁决 | 有（12 个 Domain + 内容指纹 + 冲突审计） | **无** | R4 §5 |
| 并发 CAS | 有（`state_token` 乐观锁 + 12 种条件更新） | 部分（Claim 四元组 + `fencing_token`，但**只保护单次执行，不保护业务事实新旧**） | DE `WorkerExecutionClaimRepository:482` |

### 1.4 Doris 读写能力

| 能力 | 现存系统 | Developer Edition | 证据 |
|---|---|---|---|
| Doris 写入 | 有（JDBC 条件 UPDATE / Stream Load / Group Commit 三路） | 有（JDBC 精确插入 + 读回确认） | DE `DorisWorkerOutputWriterAdapter:109-220` |
| 写入幂等 | 有（`meta_sink_sequence` + Domain 版本条件） | 有（先 `read` 判存在，内容同则跳过，不同抛 `OutputConflictException`） | DE `ClaimOutputTypeWriter` 类注释 |
| 物理读回核验 | 有（业务读回，按订单） | 有（`DorisPhysicalOutputVerifier`，比对 schema/内容/行数/字节数） | DE 1052 行 |
| Doris 读取 | 有（`trade-query` 模板引擎 + 12 个 `dim_*` mapper） | 有（`PhysicalReader` + 4 个按表 Reader） | DE `PhysicalReaderRegistry` |
| 分区与保留 | 有（75 日分区、原文 60 天、事件 180 天、自动清理） | **无**（POC 表不分日期，无 TTL） | R3 §6 |
| 数据版本隔离 | 部分（`*_vN` + `*_current` 视图，`ALTER VIEW` 直切） | **有且更强**（Manifest + Publication + Pointer，含历史版本查询） | 见 §4 领先项 |

### 1.5 数仓转换执行机制

| 能力 | 现存系统 | Developer Edition | 证据 |
|---|---|---|---|
| 转换执行单元 | 有（Kafka 消费 → Adapter → Reducer → FlushTask → Writer） | 有（Task Control → Worker Claim → Executor → Writer） | 双方结构不同但都完整 |
| 执行权与 fencing | 有（`lease_owner` 即 fencing token） | 有（`task_id + attempt_id + fencing_token + claim_generation` 四元组） | DE 更严格 |
| 转换定义版本化 | **无**（转换逻辑在代码里，改代码即改逻辑） | 有（Pipeline Definition + 版本 + 发布） | DE `pipeline/definition/` |
| 调度 | 有（50 个 `@Scheduled` + 14 个 `@ClusterScheduled` Redis 租约） | **无**（`scheduler` 只有 `Application.java`；无 xxl-job、无 Redis 依赖） | 见 §5 |
| 跨任务依赖编排 | 有（`wait_dependency` 6 种键 + 依赖唤醒） | **无** | R4 §6.4 |

### 1.6 DWD / DIM / DWS / ADS

| 层 | 现存系统 | Developer Edition | 证据 |
|---|---|---|---|
| ODS | **无**（原文在 MySQL 分片，Doris 无 `ods_*`） | 有（`ods_meituan_order`、`ods_order_poc`、`ods_payment_poc`） | R1 §8；DE `deploy/compose/doris/` |
| DWD | 有（10 张交易事实 + 4 张主数据/快照表） | 部分（`dwd_meituan_order` 1 张，26 列） | R3 §1.1 |
| DIM | 有（14 张） | 部分（`dim_meituan_order_status` 1 张，14 列；门店维已被真实数据否决） | E4-01 |
| DWS | 有（2 张：订单结算汇总、门店日对账） | 部分（`dws_meituan_order_status_daily` 1 张，17 列零可空） | E5-01-03 |
| ADS | **无** | **无** | 双方 `ads_*` 表数均为 0 |

### 1.7 指标定义与计算

| 能力 | 现存系统 | Developer Edition | 证据 |
|---|---|---|---|
| 指标定义存放 | MySQL `trade_analysis_query_template`（120 行 / 101 启用 / 64 被 OIS 引用） | **无** | R5 §4.8 |
| 指标计算方式 | MyBatis 动态 SQL 渲染后打 Doris | **无**（`data-service` 无任何 `SUM(`/`GROUP BY`） | 实测 `grep` 为空 |
| 指标治理 | 有（模板 CRUD/审核/发布/安全测试/执行计划/质检） | **无** | R5 §1 |
| 指标口径一致性 | **差**（同一指标多套口径，见 R5 §4） | 不适用 | R5 §4 |

### 1.8 数据补采、重试、对账

| 能力 | 现存系统 | Developer Edition | 证据 |
|---|---|---|---|
| 主动补采 | 有（8 种 Pickup，1513 万任务） | **无** | R2 §7 |
| 消费重试账本 | 有（账本 + 尝试审计 + DEAD 审计 46,157 条） | 有（`task_execution_consumer_retry` + `task_execution_dead_letter`） | DE `TaskExecutionConsumerRetryService:69-115` |
| 死信消费与重放 | 有（DWOPS 隔离恢复、按订单重算） | **无**（DLT Topic 无生产代码监听） | E5-07、E5-09 |
| 账单对账 | 有（三平台 T-3 账单 + 门店日报 + 订单结算汇总） | **无** | R3 §1.2 |
| 数据修正 | 有（按订单重算、整单重建、日期回灌） | **无** | R5 §5.1 |

### 1.9 Gateway 查询服务

| 能力 | 现存系统 | Developer Edition | 证据 |
|---|---|---|---|
| 对外查询入口 | 有（`trade-query` + OIS 13 个 Controller） | 有（Gateway 7 条路由 → `data-service` 4 条 + `platform-management` 2 条） | DE `gateway/application.yml:25-92` |
| 入口鉴权 | 有（内部 HMAC 签名 + `X-APP-ID`/`X-Secret`） | 有（`CallerAuthenticationFilter` + Identity 服务） | DE `gateway/auth/` |
| 查询契约治理 | 有（模板审核 + 安全测试 + 计划保护） | 有（`DatasetReadContract` 不可变版本 + Contract Digest） | DE 更严格 |
| 分页/排序 | 有（部分模板有 `COUNT(*) OVER()`，部分没有） | **无**（`maxSortCount=0`，稳定分页 ADR-0008 仍 Proposed） | E5-09 #25 |
| 业务聚合 | 有（SQL 模板内现算） | **无**（`data-service` 只按 Claim 读行） | 实测 |

---

## 2. 平台通用能力清单

判定标准：**不含任何渠道名、业务字段名、业务状态码**，且新增第二个渠道时无需修改。

| # | 能力 | 实现位置 | 通用性证据 | 状态 |
|---|---|---|---|---|
| G-01 | 接入幂等登记 | `ingestion_record` + `uq_ingestion_record_idempotency` | 三列唯一键与渠道无关 | 已实现 |
| G-02 | Outbox 可靠投递 | `ingestion_event_outbox` + `IngestionOutboxPublisher` | 状态机 `PENDING/IN_FLIGHT/PUBLISHED/QUARANTINED` 与渠道无关 | 已实现 |
| G-03 | 原始报文留存 | `ingestion_record.raw_payload` + `payload_sha256` | 字节 + 摘要，与格式无关 | 已实现（缺生命周期） |
| G-04 | 业务事件类型门禁 | `BusinessEventType`（ORDER/PAYMENT/REFUND） | 三个交易域，不绑定渠道 | 已实现 |
| G-05 | 任务执行权威与 fencing | `WorkerExecutionClaimRepository` 四元组 | `taskId/attemptId/fencingToken/claimGeneration` | 已实现 |
| G-06 | 任务状态机与重试 | `TaskExecutionService` + `TaskExecutionConsumerRetryService` | 与业务无关 | 已实现 |
| G-07 | Executor 扩展点 | `WorkerExecutor` + `WorkerExecutorRegistry` | 按 `taskType` 精确匹配，重复注册启动失败 | 已实现 |
| G-08 | 输出类型扩展点 | `ClaimOutputTypeWriter` + `WorkerOutputTypeRegistry` | 按 `output_type` 查表分派，**无 if/else** | 已实现 |
| G-09 | 输出行结构声明 | `ClaimOutputSchema`（table/logicalObject/profile/columns/digest 一处声明） | 三端共用（Writer/Verifier/Reader） | 已实现 |
| G-10 | 写入幂等 + 冲突检测 | `DorisWorkerOutputWriterAdapter:137-220` | 先读后写，内容同跳过、不同抛异常 | 已实现 |
| G-11 | 物理输出核验端口 | `PhysicalOutputVerifier` 接口 + `RoutingPhysicalOutputVerifier` | 按 locator scheme 路由（localobject/doris） | 接口已实现，实现体按表分支 |
| G-12 | 校验规则扩展点 | `ValidationRule` + `ValidationRuleRegistry` | 按 `ruleId + ruleVersion` 精确解析 | 已实现 |
| G-13 | 数据集声明扩展点 | `BusinessDatasetDefinition` + `META-INF/services` | 启动期唯一性校验，8 个注册 | 已实现 |
| G-14 | Read Contract 版本化 | `DatasetReadContract` + Digest 计算 | 不可变，改字段必须升版本 | 已实现 |
| G-15 | 发布状态机 | Write Intent → Manifest → Validation → Publication → Pointer | 5 步 + CAS 推进 | 已实现 |
| G-16 | 历史版本查询 | `datasetVersionId` 解析 | 不存在的版本明确失败，不回退 | 已实现（Gateway 路径未验证） |
| G-17 | 读取路由 | `PhysicalReaderRegistry` | 按 `storageEngine + storageProfileId` 双向强校验 | 已实现 |
| G-18 | Gateway 入口鉴权 | `CallerAuthenticationFilter` + Identity | 与业务无关 | 已实现 |
| G-19 | Gateway 路由 | 7 条显式路由，逐条枚举事件类型 | 无渠道名 | 已实现 |
| G-20 | 查询计划与超时 | `QueryPlanner` + `QueryExecutionDeadline` | `grep Meituan` = 0 | 已实现 |

> **通用能力的关键观察**：G-07 到 G-13 这 7 个扩展点**已经形成了可用的 SPI 骨架**，且都是「按标识查表 + 启动期唯一性校验 + 重复即失败」的同一模式。这说明「平台不感知具体业务」的设计意图是真实落地过的，不是纸面设计。

---

## 3. 业务专属能力清单

判定标准：**包含渠道名、平台状态码、平台字段名，或只对单一渠道成立**。

### 3.1 现存系统中的业务专属能力

| # | 能力 | 位置 | 为何专属 |
|---|---|---|---|
| B-01 | 四渠道验签算法 | `trade-ingress/.../thirdparty/{meituan,jd,taobao,fuioupay}/` | 4 套不同算法与签名基串 |
| B-02 | 事件类型白名单 | `MeituanCallbackEventType`(19)、`JdCallbackContractType`(22)、`TaobaoEventType`(51) | 平台私有码表 |
| B-03 | 消息版本编码 | `MeituanComparableVersionRules`、`JdCallbackMessageVersionCodec`、`FuiouOrderMessageVersionRules` | 三套方向相反的语义 |
| B-04 | 状态码映射 | `MeituanOrderFactMapper:468-582`、`JdOrderFactMapper:38-107`、`FuiouSourceEnums` | 平台私有码 → 标准值 |
| B-05 | 金额公式 | `OrderTurnoverCalculator`、`JdTurnover`、`MeituanRefundTurnover` | 每渠道一套营业额公式 |
| B-06 | 业务特异规则 | 美团 SKU12 降级、京东双查询绑定、淘宝 217 锚点、富智云 pushType 语义 | 见 R4 §7 |
| B-07 | 营收归属日 | `CanonicalOrderMutation.revenueDate()` | 四渠道四种规则 |
| B-08 | 出站 API 客户端 | 4 组共 13 个客户端类 | 平台私有接口 |
| B-09 | 主数据来源 | 富智云 SaaS、京东官方门店、美团 poi、淘宝 shop | 平台私有资料接口 |
| B-10 | 101 个指标 SQL | `trade_analysis_query_template` | 含大量渠道硬编码（`platform_code='FZY'`） |

### 3.2 Developer Edition 中的业务专属能力

| # | 能力 | 位置 | 文件数 |
|---|---|---|---|
| B-DE-01 | 美团回调协议适配 | `services/ingestion/.../source/meituan/` | 9 |
| B-DE-02 | 美团订单 ODS Executor | `MeituanOrderExecutor.java`（406 行） | 1 |
| B-DE-03 | 美团 DWD/DIM/DWS Executor | `MeituanOrderDwdExecutor`(292)、`MeituanOrderStatusDimExecutor`(179)、`MeituanOrderDwsDailyAggregateExecutor`(221) | 3 |
| B-DE-04 | 美团 4 张表的输出 Writer | `OdsMeituanOrderOutputTypeWriter` 等 8 个文件 | 8 |
| B-DE-05 | 美团 4 个物理 Reader | `Doris*MeituanOrderPhysicalReader` | 4 |
| B-DE-06 | 美团状态映射与证据等级 | `MeituanOrderStatusMapping`、`MeituanOrderStatusDimension` | 2 |
| B-DE-07 | 美团 4 个数据集契约 | `contracts/example/*DatasetDefinition` | 4 |
| B-DE-08 | 美团 DWS 聚合 SQL | `DwdOrderDailyAggregateSource:61-66` | 1 |
| B-DE-09 | 美团物理核验分支 | `DorisPhysicalOutputVerifier` 内 4 个 `verifyXxxMeituanXxx` 方法 | 1（共享文件） |

**合计**：DE 平台服务 222 个 Java 文件中，**30 个含美团引用**（13.5%）；`platform-contracts` 54 个文件中，**14 个在 `example` 包**（26%）。

---

## 4. Developer Edition 已实现 / 未实现 / 已领先

### 4.1 已实现（有代码 + 有真实环境证据）

| 能力 | 证据 |
|---|---|
| 接入 → Outbox → Kafka → Task Control → Worker → Doris → Manifest → Validation → Publication → Pointer → 查询 | E2-02-04 全链路 PASS |
| 8 个数据集契约注册（4 POC + 4 美团） | `META-INF/services/...BusinessDatasetDefinition` 8 行 |
| 6 个 taskType（`MEITUAN_ORDER_OBSERVATION`、`MEITUAN_ORDER_DWD_TRANSFORM`、`MEITUAN_ORDER_STATUS_DIM_TRANSFORM`、`MEITUAN_ORDER_DWS_DAILY_AGGREGATE`、`PAYMENT_OBSERVATION`、`PIPELINE_EXECUTION`） | `grep TASK_TYPE =` |
| 7 张 Doris POC 表 | `deploy/compose/doris/*.sql` |
| 历史版本查询 | E5-04/E5-05（6/8 场景真实 HTTP 通过） |
| 物理输出核验（7 个按表分支） | `DorisPhysicalOutputVerifier` 8 个 verify 方法（含 1 个 legacy 回退） |

### 4.2 未实现（无代码）

| 能力 | 实测 |
|---|---|
| 调度 | `services/scheduler` 只有 `Application.java`；无 xxl-job 依赖；无 `@Scheduled` |
| Redis 协调 | 全仓 0 处 Redis 依赖（`grep spring-boot-starter-data-redis` 为空） |
| 指标层 | `data-service` 内 `grep "SUM(\|GROUP BY\|AVG("` 为空 |
| ADS | `ads_*` 表 0 张 |
| 退款业务 | 回调路径返回 `MEITUAN_CALLBACK_PATH_UNSUPPORTED` |
| 主动补采 | 无 pickup 概念 |
| 死信消费/重放 | 无 DLT 监听代码 |
| 主数据体系 | 只有 1 张状态维表，无门店/商品/品牌主数据 |
| 指标/追踪 | 无 micrometer/OTel 依赖 |
| 稳定分页排序 | 4 个示例 ReadModel 全部 `maxSortCount=0` |

### 4.3 DE 已领先（现存系统没有）

| 能力 | DE 实现 | 现存系统对应物 |
|---|---|---|
| 数据集发布协议 | Manifest → Validation → Publication → Pointer | 无（`ALTER VIEW` 直切） |
| 物理输出核验 | 7 表比对 schema + 行数 + 内容摘要 + 字节数 | 无（只做业务读回） |
| 不可变版本留证 | `dataset_version` + `dataset_publication` + `dataset_output_manifest` | 无（重算即覆盖） |
| 历史版本可查 | `datasetVersionId` | 无 |
| Pipeline 定义版本化 | `pipeline_definition` 表 + 版本发布 | 无（转换逻辑在代码里） |
| Executor/Writer/Verifier 三套 SPI | 见 G-07/08/11/12 | 无对应抽象 |

> **这是本次评估最重要的判断**：DE 的这些能力在现存系统里「没有也不影响生产」，因为现存系统是**单一 Writer 直连 Doris**，不需要跨进程结果裁决。一旦业务架构分离成多服务，这些能力就从「可选」变成「必需」。DE 恰好已经具备——这是分离时唯一不需要补的基础。

---

## 5. 当前平台缺失能力清单

按「是否阻塞业务架构分离」分类。

### 5.1 阻塞分离（必须先补）

| # | 缺失能力 | 为何阻塞分离 | 现状证据 |
|---|---|---|---|
| M-01 | 调度与分布式协调 | 分离后每个业务工程都要自己的调度；无统一调度会导致任务重复执行或漏执行 | `scheduler` 空壳；无 Redis |
| M-02 | 跨任务依赖编排 | 多服务后「等前置完成」是常态（现存系统有 6 种 `wait_dependency` 键） | DE 无此概念 |
| M-03 | 业务事实级版本裁决 | 分离后同一订单可能被多个服务写；无 Domain 版本会导致互相覆盖 | DE 只有执行级 fencing，无事实级版本 |
| M-04 | 主数据与身份体系 | 分离后跨渠道对齐依赖统一门店/商品身份；DE 完全没有 | 只有 1 张状态维表 |
| M-05 | 平台核心的按表硬编码 | 新增业务表必须改平台服务，分离后变成跨工程改动 | 见 §6 |

### 5.2 不阻塞分离但影响业务可用

| # | 缺失能力 | 影响 |
|---|---|---|
| M-06 | 指标层 | 分离后指标归属不明（放平台还是业务工程） |
| M-07 | 主动补采 | 数据完整度无法保证 |
| M-08 | 死信消费与重放 | 失败事件只能人工查表 |
| M-09 | 原文生命周期 | 存储会无界增长 |
| M-10 | 可观测性 | 跨服务故障无法定位 |
| M-11 | 稳定分页排序 | 查询能力受限（ADR-0008 仍 Proposed） |

---

## 6. 当前架构中的业务侵入问题

本节是本次评估的核心。所有结论均有代码证据。

### 6.1 侵入点总览

| # | 侵入点 | 位置 | 严重度 | 证据 |
|---|---|---|---|---|
| **I-1** | 业务 SQL 硬编码在平台服务 | `worker-runtime/.../execution/dws/DwdOrderDailyAggregateSource.java:61-66` | **高** | `FROM data_platform_poc.dwd_meituan_order WHERE order_created_at >= ?` |
| **I-2** | 按表核验分支 | `platform-management/.../DorisPhysicalOutputVerifier.java`（1052 行，8 个 verify 方法） | **高** | 每加一张表 +73~96 行 |
| **I-3** | 按表白名单 | `platform-management/.../DorisPhysicalLocators.java:23-27` | 中 | `ALLOWED_TABLES` 固定 7 张 |
| **I-4** | 业务契约放在共享模块 | `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/example/`（14 个文件） | **高** | 9 个服务全部依赖 `platform-contracts` |
| **I-5** | 按表物理 Reader | `data-service/.../reader/Doris*MeituanOrderPhysicalReader.java`（4 个） | 中 | 每个 15–20 处美团引用 |
| **I-6** | 业务 Writer 装配 | `worker-runtime/.../doris/DorisWorkerOutputConfiguration.java`（31 处美团引用） | 中 | 平台配置类装配业务 Writer |
| I-7 | 美团回调适配 | `ingestion/.../source/meituan/`（9 个文件） | **低** | 包内聚，未被平台引用 |

### 6.2 I-1：业务 SQL 在平台服务（最严重）

```java
// services/worker-runtime/.../execution/dws/DwdOrderDailyAggregateSource.java:61-66
static final String SELECT_SQL = """
        SELECT task_id, attempt_id, fencing_token, claim_generation,
        ...
        FROM data_platform_poc.dwd_meituan_order
        WHERE order_created_at >= ?
        """;
```

问题性质：

1. **表名硬编码**：`dwd_meituan_order` 是业务表，写在 `worker-runtime`（平台服务）里。
2. **类名也是业务名**：`DwdOrderDailyAggregateSource` 名字通用，但内部只处理美团。
3. **无法复用**：第二个渠道的 DWS 聚合必须复制这个类，或改这个类。
4. **违反 AGENTS.md 第 4 条**：「公共模块只承载真正通用的技术能力，不放置业务规则」。

这条比 I-2 更严重，因为 I-2 至少是「平台校验业务产物」（职责上勉强合理），而 I-1 是「平台执行业务计算」。

### 6.3 I-2：按表核验分支（已被自己定的门禁判定为越界）

`DorisPhysicalOutputVerifier` 结构：

| 方法 | 行数（约） | 表 |
|---|---|---|
| `verifyLegacyOutput` | 57 | `poc_events` |
| `verifyOdsOrder` | 92 | `ods_order_poc` |
| `verifyOdsPayment` | 96 | `ods_payment_poc` |
| `verifyOdsMeituanOrder` | 78 | `ods_meituan_order` |
| `verifyDwdMeituanOrder` | 79 | `dwd_meituan_order` |
| `verifyDimMeituanOrderStatus` | 92 | `dim_meituan_order_status` |
| `verifyDwsMeituanOrderStatusDaily` | 77 | `dws_meituan_order_status_daily` |

分派方式：6 个 `if (TABLE.equals(...))` + 1 个无条件 `verifyLegacyOutput` 回退。

E5-09 §7.1 已明确记录：「**若『再新增第 8 张按表核验的表』先于『第二类业务』出现，则必须先抽取、再新增表，禁止产生第 8 份复制**」。当前正好 7 张表、8 个方法（含 legacy），门禁尚未被越过——但**只差一张表**。

### 6.4 I-4：业务契约污染共享模块（结构性风险）

```
platform-contracts/src/main/java/com/mtx/dataplatform/contracts/
├── (root)        22 个文件  ← 通用契约
├── poc/          11 个文件  ← POC 示例（非通用）
├── example/      14 个文件  ← 美团业务（非通用）
├── catalog/       3 个文件  ← 通用
├── auth/          2 个文件  ← 通用
├── ods/           1 个文件  ← 半通用（`OdsRowReference` 类注释明确「当前只允许 ods_meituan_order」）
└── window/        1 个文件  ← 通用（`DwsWindowReference` 只含 statDate）
```

关键事实：

- **9 个服务全部依赖 `platform-contracts`**（`grep -l` 实测）。
- 其中 `example` 包 14 个文件 + `poc` 包 11 个文件 = **25 个业务/示例文件**，占 54 个文件的 46%。
- `MeituanOrderStatusMapping` 在共享模块里，且内含业务状态码 `4/8/9/2`。
- `OdsRowReference` 在共享模块里，且**表名白名单只允许 `ods_meituan_order`**。

后果：任何分离出的业务工程如果要改美团契约，改的是**所有服务共享的模块**。这与「业务工程独立演进」直接冲突。

### 6.5 I-6：平台配置类装配业务 Writer

`DorisWorkerOutputConfiguration`（31 处美团引用）在 `worker-runtime` 的 `doris/` 包（平台基础设施包）里装配 4 个美团 Writer。按 `ClaimOutputTypeWriter` 的设计意图，Writer 应通过 Spring 自动发现（`List<ClaimOutputTypeWriter>` 注入 `WorkerOutputTypeRegistry`），不需要平台配置类显式声明。

**这是「设计已对、装配未跟上」的典型**：`WorkerOutputTypeRegistry` 的构造器就是 `List<ClaimOutputTypeWriter>`，说明它预期自动发现；但配置类仍然显式 `@Bean` 每个业务 Writer。

### 6.6 回答第 8 问：美团 Example 是否存在业务逻辑进入平台核心

**是。** 量化：

| 指标 | 数值 |
|---|---|
| 平台服务 Java 文件总数 | 222 |
| 含美团引用的文件数 | **30（13.5%）** |
| 严重侵入点 | **4 处**（I-1、I-2、I-4、I-6） |
| 其中「业务计算在平台服务内」 | **1 处**（I-1，业务 SQL） |
| 共享模块业务文件占比 | **46%**（25/54） |

但必须同时说明**边界**：

- **I-7（美团回调适配 9 个文件）不是侵入**。它内聚在 `source/meituan/` 包内，平台不引用它；`MeituanCallbackController` 的类注释还专门解释了「为什么单独一个 Controller」。这是**正确的隔离示范**。
- **G-07 到 G-13 的 SPI 是真实有效的**。新增业务时这些扩展点确实不需要改平台代码（E5-02 已量化：24 项通用能力中 22 项新增业务零改动）。
- 因此结论是「**部分业务逻辑进入了平台核心，但不是全面失守**」，具体是 I-1/I-2/I-4/I-6 四处，其中 I-1 必须修。

---

## 7. 需要保留的现有业务规则

以下规则有**代码 + 生产数据双证**，分离时必须原样继承（不可「重构得更优雅」而改变语义）。

### 7.1 现存系统的规则

| # | 规则 | 证据 | 为何必须保留 |
|---|---|---|---|
| R-01 | 营业额按渠道分叉计算 | 数据验证：淘宝 100%、富智云 100%、美团 98.2% 与公式一致 | 跨渠道统一公式会算错 |
| R-02 | 美团营业额再扣「1对1 急送原价」 | 生产 549 条不一致中，商家自配 49 条走另一分支、平台配送 500 条低于基础公式 | 急送原价是真金白银 |
| R-03 | 退款归属日独立于退款日期 | 美团 `max(成功日, 完单日)` 且凌晨 5 点切日 | 影响按日汇总 |
| R-04 | 缺值写 NULL，不补 0 | `PENDING_MAPPING` 字段写 NULL + readiness=false | 补 0 会让「未知」与「真实零」无法区分 |
| R-05 | 业务版本与写入序号分离 | `src_*_version` 判新旧，`meta_sink_sequence` 只管顺序 | 混用造成不可恢复错误 |
| R-06 | 等待不消耗失败预算 | 依赖未就绪时退回已预增尝试次数 | 否则「等前置」会被误判为失败 |
| R-07 | 原文是唯一事实来源 | 所有事实可沿 `storageId + payloadSha256` 回溯 | 使重算成为可行操作 |
| R-08 | 验签失败不等于业务失败 | 京东验签失败返回成功 ACK 但不落库 | 避免平台持续重推 |
| R-09 | 幂等按「来源 + 业务键 + 业务版本」三层 | Storage/事件/账本/Reducer/Doris 五层 | 重复回调必然发生 |

### 7.2 Developer Edition 已建立、需保留的规则

| # | 规则 | 证据 |
|---|---|---|
| R-10 | 不把未验证推断固化为业务事实 | `MeituanOrderStatusMapping` 把 `status=2` 映射为 `UNVERIFIED` 而非 `PENDING_ACCEPTANCE`，并在 `status_mapping_evidence` 记 `CONFLICT` |
| R-11 | 执行身份四元组不可绕过 | `PhysicalOutputVerifier.VerificationRequest` 构造器强制校验 `taskId/attemptId/fencingToken/claimGeneration` |
| R-12 | 物理核验不得默认放行 | `PhysicalOutputVerifier` 类注释：「没有真实 Verifier 时不得把 Manifest 登记视为物理验证通过」 |
| R-13 | Contract Digest 不可原地升级 | `business-extension-guide.md:3.1` |
| R-14 | 一个 Storage Profile 只能由一个输出类型拥有 | `WorkerOutputTypeRegistry:53-57` 启动期拒绝 |

> **R-10 与现存系统存在直接冲突**：现存系统把美团 `status=2` 映射为 `CREATED`，DE 映射为 `UNVERIFIED`。这是**实质分歧**，分离时必须显式裁定，不能默认任一方。

---

## 8. 推荐的目标工程边界

### 8.1 边界划分原则

依据本次代码核验，唯一可靠的分界标准是：**「新增第二个渠道时，这个能力是否需要修改」**。

- 不需要改 → 平台通用能力（G 系列）
- 需要改 → 业务专属能力（B 系列）

### 8.2 推荐边界（4 个，不是 12 个）

```text
┌─────────────────────────────────────────────────────────┐
│ 平台核心（不感知任何渠道名）                              │
│  G-01..G-06 接入幂等/Outbox/原文/事件类型/执行权/状态机    │
│  G-14..G-19 契约版本/发布状态机/历史版本/读取路由/网关     │
│  SPI 端口：G-07 Executor, G-08 Writer, G-11 Verifier,    │
│            G-12 ValidationRule, G-13 DatasetDefinition,  │
│            G-17 Reader                                   │
└───────────────────────┬─────────────────────────────────┘
                        │ 通过 SPI 注册
        ┌───────────────┼───────────────┬──────────────┐
        ▼               ▼               ▼              ▼
┌──────────────┐ ┌─────────────┐ ┌────────────┐ ┌────────────┐
│ 渠道接入工程  │ │ 业务事实工程 │ │ 指标工程    │ │ 主数据工程  │
│ B-01..B-02   │ │ B-03..B-07  │ │ B-10       │ │ B-09       │
│ B-08         │ │ B-DE-02..05 │ │ 101 模板    │ │ 16 张维表   │
│ 验签/码表/API │ │ 状态/金额/规则│ │ 口径+血缘   │ │ 门店/商品   │
└──────────────┘ └─────────────┘ └────────────┘ └────────────┘
```

### 8.3 各边界的事实依据

| 边界 | 依据 | 边界内必须保留 |
|---|---|---|
| **平台核心** | G-07~G-13 已证明「按标识查表」模式可行；G-14~G-19 已真实运行 | 四元组校验、启动期唯一性、失败关闭 |
| **渠道接入** | 四渠道验签/码表/版本编码完全不同（R2 §9.2） | 原文双键、事件幂等、失败阶段审计 |
| **业务事实** | 营业额/状态/归属日逐渠道不同（R4 §3、§4、§8） | Domain 版本、内容指纹、缺值 NULL |
| **指标** | 101 个模板含大量渠道硬编码（R5 §4.5） | 口径版本、覆盖率披露 |
| **主数据** | MySQL 是唯一维护源 + 3 个 CDC（R3 §1.3） | 维护源与副本权责不可混 |

### 8.4 明确不建议的边界

| 不建议 | 理由（事实） |
|---|---|
| 按 ODS/DWD/DWS 分层拆服务 | 现存系统**没有 ODS 层**（原文在 MySQL 分片），Doris 第一层就是 `dwd_*`。强行引入 ODS 服务会把「原文读取」从进程内调用变成跨服务调用，而原文读取在回灌路径上是最热操作 |
| 按 12 个逻辑服务拆（架构文档的 S01–S12） | 其中 S03 Platform、S04 Resource、S11 Metadata、S12 Observability 在 DE 中**均无独立实现**（`platform-management` 一个模块承担了前三个）。按文档拆等于先建 4 个空服务 |
| 拆 Maven 模块 | 当前 `platform-contracts` 已有 46% 业务文件；拆模块不能解决污染，只会把污染分散到更多模块 |
| 建插件生命周期 | `WorkerExecutor`/`ClaimOutputTypeWriter`/`ValidationRule` 三个 SPI 已在用，无需额外的插件框架 |

---

## 9. 是否需要 SDK / API / SPI，以及实际必要性

### 9.1 逐项判定

| 机制 | 是否已存在 | 实际必要性 | 结论 |
|---|---|---|---|
| **SPI（进程内扩展点）** | **已存在 6 个且都在用** | **必要** | 保留，不新建 |
| **API（跨服务 REST）** | 已存在（Gateway 7 条 + 内部端点） | 必要 | 保留，按需扩展 |
| **SDK（对外提供开发包）** | 不存在 | **不必要** | 现在不做 |

### 9.2 为什么 SPI 不需要新建

已有 6 个 SPI，模式统一（按标识查表 + 启动期唯一性 + 重复失败）：

| SPI | 注册方式 | 唯一性校验 | 证据 |
|---|---|---|---|
| `WorkerExecutor` | Spring `List<>` 注入 | `taskType` 重复即抛 | `WorkerExecutorRegistry:55-63` |
| `ClaimOutputTypeWriter` | Spring `List<>` 注入 | `output_type` + `storageProfileId` 双唯一 | `WorkerOutputTypeRegistry:48-57` |
| `PhysicalOutputVerifier` | `@Primary` 路由 + scheme 分派 | 未知 scheme 直接拒绝 | `RoutingPhysicalOutputVerifier:route()` |
| `ValidationRule` | Spring `List<>` 注入 | `ruleId + ruleVersion` 重复即抛 | `ValidationRuleRegistry:28-35` |
| `BusinessDatasetDefinition` | `META-INF/services` | `datasetId` 跨实现唯一 | `DatasetCatalog` 构造期校验 |
| `PhysicalReader` | Spring `List<>` 注入 | `storageEngine + profile` 双向强校验 | `PhysicalReaderRegistry:36-50` |

这 6 个已经覆盖了「新增业务」的全部真实扩展点。**再加一层 SDK 只是给这 6 个套壳**。

### 9.3 为什么 SDK 现在不必要

| 理由 | 事实 |
|---|---|
| 没有外部开发者 | 当前只有 1 个业务域（美团订单），1 个调用方 |
| 没有第二实现 | 每个 SPI 都只有 1–4 个实现，且都是同一工程内 |
| 会固化错误抽象 | 在 I-1/I-2/I-4 未修之前抽 SDK，等于把业务耦合封装进对外契约 |
| 成本不可回收 | 现存系统 2,018 个 Java 文件里没有任何 SDK 概念，说明「无 SDK 也能跑生产」 |

**唯一例外**：如果将来 `platform-contracts` 要独立发布（例如给外部业务团队用），那时才需要区分「通用契约包」与「业务契约包」。这是**模块拆分**问题，不是 SDK 问题。

---

## 10. 最小化架构分离实施建议

### 10.1 建议排序（只列事实依据，不排工期）

| 顺序 | 事项 | 为何是「最小」 | 前置依赖 |
|---|---|---|---|
| 1 | 修 I-1：把业务 SQL 从 `DwdOrderDailyAggregateSource` 移出 | 这是**唯一一处「平台执行业务计算」**，其他侵入点都是「平台校验业务产物」 | 无 |
| 2 | 修 I-2：抽 `PhysicalOutputVerifierPlugin`（E5-09 已给完整范围） | 门禁条件已触发且已越过一次，第 8 张表随时可能出现 | 无 |
| 3 | 修 I-4：把 `contracts/example` 移出共享模块 | 9 个服务共同依赖业务文件，是结构性风险 | 需先确认「业务契约放哪」 |
| 4 | 修 I-6：让业务 Writer 走自动发现 | 设计已支持（`List<ClaimOutputTypeWriter>`），只需删配置类的显式 `@Bean` | 无 |
| 5 | 补 M-01 调度 | 任何「按日产出」都依赖它 | 需先定调度引擎（XXL-JOB） |

### 10.2 每项的最小范围

**第 1 项（I-1）**

- 现状：`DwdOrderDailyAggregateSource` 在 `worker-runtime`（平台），SQL 硬编码 `dwd_meituan_order`。
- 最小改法：把这个类**整体**移到业务归属位置（与 `MeituanOrderDwsDailyAggregateExecutor` 同包），平台只保留「按 `dws-window://` 输入读取」的通用能力。
- 验收：`worker-runtime` 的 `execution/dws/` 包内不再出现业务表名。

**第 2 项（I-2）**

- 范围（E5-09 §7.4 已定，此处只引用不复述细节）：1 个接口 + 1 个注册表 + 6 个按表方法迁移 + 白名单改由注册表派生。
- 验收：7 张表核验结果与抽取前逐字节一致；重复 `table()` 注册启动失败；未注册表仍走 `verifyLegacyOutput` 回退。

**第 3 项（I-4）**

- 现状：`platform-contracts` 54 个文件，`example`(14) + `poc`(11) = 25 个业务/示例文件。
- 最小改法：新建一个业务契约模块（如 `platform-contracts-example`），把两个包移出；9 个服务按需依赖。
- 风险：这是**唯一需要动依赖图**的改动，会影响所有服务的 `pom.xml`。
- **建议先只做「判定」，不急着做「搬迁」**：先明确「业务契约的归属模块叫什么、谁维护」，再动代码。

**第 4 项（I-6）**

- 现状：`DorisWorkerOutputConfiguration` 显式 `@Bean` 4 个美团 Writer。
- 最小改法：删掉显式声明，靠 Spring 组件扫描发现 `@Component` 的 Writer。
- 验收：4 个 `output_type` 仍注册成功（`WorkerOutputTypeRegistry` 日志可见）。

### 10.3 不建议纳入「最小范围」

| 事项 | 理由 |
|---|---|
| 把 101 个指标模板搬进 DE | 模板含大量渠道硬编码（`platform_code='FZY'`），搬迁等于把现存系统的口径问题复制过来 |
| 建 Canonical 事实模型 | DE 当前是「一表一契约」的窄模型，引入 13 槽位 Canonical 是大改造 |
| 引入 Redis 做分布式协调 | 当前单实例可跑通全链路，无真实并发需求 |
| 建 ODS 服务 | 现存系统没有 ODS 层；DE 的 ODS 是 Doris 表不是服务 |
| 拆 Maven 模块（除第 3 项） | 与「不为架构整洁而重构」冲突 |

---

## 11. 分离前必须完成的前置条件

### 11.1 硬前置（不满足则分离会失败）

| # | 前置条件 | 判定标准 | 当前状态 |
|---|---|---|---|
| P-01 | 平台核心无业务计算 | `worker-runtime` 平台包内 `grep "FROM data_platform_poc.dwd_meituan"` 为空 | **未满足**（I-1 存在） |
| P-02 | 平台核心无按表硬编码 | 新增第 8 张表不需要改 `platform-management` | **未满足**（I-2 存在，只差一张表） |
| P-03 | 共享模块无业务契约 | `platform-contracts` 内 `grep -r "meituan\|Meituan"` 为空 | **未满足**（14 个 example 文件 + `OdsRowReference` 白名单） |
| P-04 | 业务事实版本裁决有权威 | 同一订单被两个服务写时，有确定的胜负规则 | **未满足**（DE 只有执行级 fencing） |
| P-05 | 调度归属明确 | 「谁触发每日 DWS」有唯一答案 | **未满足**（`scheduler` 空壳） |
| P-06 | 门店/商品身份可用 | 跨渠道事实能对齐到同一实体 | **未满足**（无主数据体系） |

### 11.2 软前置（影响质量但不阻塞）

| # | 前置条件 | 当前状态 |
|---|---|---|
| P-07 | 可观测性（跨服务延迟与失败分布） | 无 micrometer |
| P-08 | 死信消费与重放 | 无 DLT 监听 |
| P-09 | 原文生命周期 | 无 TTL |
| P-10 | 稳定分页排序 | ADR-0008 Proposed |
| P-11 | 美团 `status=2` 语义裁定 | **两系统结论冲突**（R-10 与现存系统） |

### 11.3 前置条件之间的依赖

```text
P-01 (业务SQL移出)  ──┐
P-02 (按表分支抽取) ──┼──> 平台核心才「干净」 ──> 才能谈分离
P-03 (契约模块拆分) ──┘

P-04 (事实版本裁决) ──┐
P-05 (调度归属)     ──┼──> 多服务写入才「正确」 ──> 才能保证数据不坏
P-06 (主数据身份)   ──┘

P-11 (status=2 裁定) ────> 影响 P-04（同一状态两个服务理解不同）
```

---

## 12. 五个问题的直接回答

### 1. 现在是否已经具备业务架构分离条件？

**不具备。**

理由（三条，均为代码事实）：

1. **平台核心仍有业务计算**：`DwdOrderDailyAggregateSource` 在 `worker-runtime` 内硬编码 `FROM data_platform_poc.dwd_meituan_order`（I-1）。分离后这段 SQL 属于哪个工程无法回答。
2. **共享模块 46% 是业务文件**：`platform-contracts` 54 个文件中 25 个是 `example`/`poc`（I-4）。9 个服务全部依赖它，分离后任一业务改契约都要改共享模块。
3. **缺三个基础子系统**：调度（`scheduler` 只有 1 个启动类）、事实版本裁决（只有执行级 fencing）、主数据身份（只有 1 张状态维表）。

### 2. 如果不具备，还缺少什么？

按阻塞程度排序：

| 缺什么 | 具体缺口 | 证据 |
|---|---|---|
| 平台核心「零业务」 | I-1 业务 SQL、I-2 按表分支、I-3 表白名单 | §6 |
| 共享模块「零业务」 | I-4 14 个 example 文件 + `OdsRowReference` 白名单 | §6.4 |
| 调度能力 | `scheduler` 空壳；无 xxl-job、无 Redis | §5.1 M-01 |
| 事实级版本裁决 | DE 只有 `fencing_token`（保护单次执行），无 Domain 版本（保护事实新旧） | §5.1 M-03 |
| 跨任务依赖编排 | DE 无 `wait_dependency` 等价物 | §5.1 M-02 |
| 主数据身份 | 无门店/商品/品牌主数据体系 | §5.1 M-04 |
| 业务规则裁定 | 美团 `status=2` 两系统结论冲突 | §7 R-10、P-11 |

### 3. 如果具备，最小分离范围是什么？

当前不具备，但**若假设 P-01~P-03 已修**，最小可分离范围是**只有「渠道接入」这一层**：

| 可分离 | 依据 | 现状 |
|---|---|---|
| 渠道接入（验签/码表/出站 API/原始报文格式） | I-7 已证明可行：`ingestion/source/meituan/` 9 个文件内聚，平台不引用 | **已具备条件** |

其余三层（业务事实、指标、主数据）**都不可分离**：

| 不可分离 | 原因 |
|---|---|
| 业务事实 | 依赖 P-04（事实版本裁决）与 P-06（身份），DE 均无 |
| 指标 | DE 完全无指标层（`data-service` 内 `grep SUM(` 为空） |
| 主数据 | DE 只有 1 张状态维表 |

> 即：**当前唯一「已经可以分离」的是渠道接入层**，而这一层恰好是现存系统已经做得最干净的部分（`source/{meituan,jd,taobao,fuioupay}` 四包）。这是一个有价值的结论：**接入层的分离模式已被两个系统各自验证过，不需要再设计。**

### 4. 哪些工作必须先完成？

按依赖顺序，**六项硬前置**：

| 顺序 | 工作 | 为什么必须先做 | 能否跳过 |
|---|---|---|---|
| 1 | I-1：业务 SQL 移出 `worker-runtime` | 唯一一处「平台执行业务计算」 | 不能 |
| 2 | I-2：抽 `PhysicalOutputVerifierPlugin` | 门禁已触发，第 8 张表随时出现 | 不能 |
| 3 | I-4：判定并拆分业务契约模块 | 9 服务共同依赖业务文件 | 不能 |
| 4 | P-11：裁定美团 `status=2` 语义 | 影响后续所有状态映射 | 不能 |
| 5 | P-04：建立事实级版本裁决 | 多服务写入的正确性基础 | 不能 |
| 6 | P-05：调度归属明确 + 落地 | 每日产出依赖它 | 不能 |

其中 1、2、4 是**最小可做集合**（都不需要动依赖图），3 需要动 `pom.xml`，5、6 是新建能力。

### 5. 哪些工作明确不应该现在做？

| 不该做 | 理由（事实依据） |
|---|---|
| **建 SDK** | 6 个 SPI 已覆盖全部真实扩展点；只有 1 个业务域、1 个调用方；在 I-1/I-2/I-4 未修前抽 SDK 等于把耦合封装进对外契约 |
| **建插件生命周期/框架** | 三个 SPI 已在用且模式统一（查表 + 唯一性 + 失败关闭），不需要额外框架 |
| **按 12 个逻辑服务拆分** | 其中 4 个（Platform/Resource/Metadata/Observability）在 DE 中无独立实现 |
| **按 ODS/DWD/DWS 分层拆服务** | 现存系统没有 ODS 层；原文读取在回灌路径上最热，服务化会变成跨服务调用 |
| **拆 Maven 模块（除 P-03 契约模块）** | 与「不为架构整洁而重构」冲突；当前模块边界已能表达职责 |
| **把 101 个指标模板搬进 DE** | 模板含大量渠道硬编码，搬迁等于复制现存系统的口径问题（R5 §4 列了 20 项不一致） |
| **建 Canonical 13 槽位模型** | DE 当前是「一表一契约」窄模型，引入 Canonical 是大改造 |
| **引入 Redis / Flink / Spark** | 当前单实例可跑通全链路；无真实并发或吞吐需求 |
| **给现存系统补 DE 的发布协议** | 现存系统是单 Writer 直连 Doris，不需要跨进程结果裁决；这是「不需要」而非「缺失」 |

---

## 13. 本次评估的边界与未确认项

### 13.1 已核验（有本次直接证据）

| 类别 | 内容 |
|---|---|
| 代码结构 | 9 个服务 222 个 Java 文件；`platform-contracts` 54 个文件、6 个子包；30 个文件含美团引用 |
| 6 个 SPI | `WorkerExecutor`、`ClaimOutputTypeWriter`、`PhysicalOutputVerifier`、`ValidationRule`、`BusinessDatasetDefinition`、`PhysicalReader` 的接口定义与注册表实现 |
| 4 个侵入点 | I-1 业务 SQL 行号、I-2 8 个 verify 方法行号、I-3 白名单 7 张表、I-4 文件清单、I-6 配置类 |
| 缺失能力 | `scheduler` 空壳、无 Redis/xxl-job/micrometer 依赖、`data-service` 无聚合 SQL、无 ADS 表 |
| 现存系统规模 | R1–R6 的生产只读实测数据 |

### 13.2 未确认（UNKNOWN）

| # | 项 | 原因 |
|---|---|---|
| U-1 | 美团 `status=2` 的官方语义 | 无官方文档；两系统结论冲突，本次无法裁定 |
| U-2 | `contracts/example` 拆分后的模块命名与维护责任 | 属组织决策，非技术事实 |
| U-3 | 现存系统 101 个指标中哪些真正被业务使用 | 需访问日志，未提供 |
| U-4 | DE 分离后各工程的实际部署与容量 | 属方案设计，本次不做 |
| U-5 | 分离后「谁拥有订单事实」的最终答案 | 依赖 P-04 的裁决机制，本次未设计 |
| U-6 | 现存系统的实际 SLO | 需监控历史，未提供 |

---

## 14. 本文与权威文档的关系

| 关系 | 说明 |
|---|---|
| 不替代 | `docs/architecture/01~11` 的任何条目 |
| 不构成 | 已批准的架构决策；本文所有「建议」均为提议状态 |
| 不改变 | 当前美团 Example 的开发计划（E5 系列） |
| 可引用 | 本文的代码证据（I-1~I-7、G-01~G-20、P-01~P-11）可作为后续 ADR 的事实输入 |
| 维护触发 | 当 I-1~I-7 任一被修复，或新增第 8 张按表核验表时，需重新评估 |
