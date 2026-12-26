# R4：业务规则与统一业务模型分析

- 文档类型：调查记录（非权威）。证据时间 2026-12-25。
- 代码路径相对 `trade-flow` 根；`TA` = `trade-analytics/src/main/java/com/mtx/trade/analytics`。
- 每条规则标注「实现证据」（代码）或「数据证据」（生产实测）。

---

## 0. 结论先行

1. 统一业务模型（CDM）是**真实存在的**，不是文档构想：`CanonicalChangeSet` 有 13 个事实槽位，四渠道共用同一套 `Canonical*Mutation` 契约与同一套 `CdmEnums` 标准枚举。
2. 但**统一只在「事实形状」层面**。语义统一是逐渠道硬编码的：金额单位三种（元转分、已是分、字符串数字）、状态映射四套、版本编码三套语义。
3. 去重与新旧裁决是**双层**的：Reducer 层按 Domain 业务版本 + 内容指纹；Doris 层按 `meta_sink_sequence`。两层职责不同，不能互相替代。
4. 清洗层非常薄：只有一个「非法 Unicode 替换」步骤。真正的数据治理发生在 **Mapper 层**（缺值保持 NULL、非法值抛错、脱敏）。
5. 关联逻辑的核心风险是**父单缺失**，系统用两套机制处理：reduce 期 `OrderInitialRecordMissingException`（走长等待），write 期 `FactDependencyMissingException`（走任务重试）。

---

## 1. 转换流水线的实际实现

```text
Storage 原文（storageId + payloadSha256）
  → SourceEventEnvelopeFactory（预处理 + 封装 SourceEventEnvelope）
  → TradeSourceAdapterRegistry（按 SourceSystem 选 Adapter）
  → 来源 Adapter（按 ContentType 精确找 Handler，不扫描、不二次路由）
  → EventHandler（按来源聚合，如 MeituanTradeEventHandler）
  → FactMapper（按事实表拆分：Order / OrderItem / Discount / Payment / Refund / RefundItem / ...）
  → CanonicalChangeSet
  → CanonicalWriteCoordinator → CanonicalOrderReducer（Domain 版本裁决）
  → 冻结 FlushTask（不可变正文）
  → DorisCanonicalFactWriter（JDBC / Stream Load / Group Commit）
  → Doris *_vN → *_current
```

### 1.1 各渠道注册的 Handler 与产出事实

| 渠道 | Adapter | ContentType → Handler | Handler 声明的事实 |
|---|---|---|---|
| 美团 | `MeituanTradeSourceAdapter` | `ORDER(1)` → `MeituanTradeEventHandler` | ORDER, ORDER_ITEM, ORDER_DISCOUNT, PAYMENT, REFUND, REFUND_ITEM |
| 京东 | `JdTradeSourceAdapter` | `ORDER(1)` → `JdTradeEventHandler` | 同上 6 类 |
| 淘宝 | `TaobaoTradeSourceAdapter` | `ORDER(1)` → `TaobaoTradeEventHandler` | 同上 6 类 |
| 富智云 | `FuiouTradeSourceAdapter` | `ORDER(1)` → `FuiouOrderEventHandler`；`PAYMENT(2)` → `FuiouPaymentEventHandler` | ORDER, ORDER_ITEM, ORDER_DISCOUNT, REFUND_ITEM / PAYMENT, RECHARGE, REFUND |

**富智云是唯一有两个 Handler 的渠道**：订单推送和支付推送是两条独立链路，产出的事实集合不同。

### 1.2 事实产出的实际缺口（代码 + 数据双证）

| 事实 | 声明存在 | 实际产出 | 证据 |
|---|---|---|---|
| `COMPLAINT` | `CanonicalFactType` 有枚举、`VersionDomain` 有状态机 | **零产出**。`CanonicalComplaintMutation.builder` 全仓零调用；`complaint_status` 恒 `NONE` | 表 0 行；`DorisCanonicalFactWriter:8066` 固定写 `NONE` |
| `SETTLEMENT_ENTRY` | 有契约 | **不在事件流水线内**，只由 `PlatformBillFactMapper` 产出（京东/美团/淘宝） | 富智云 0 行 |
| `GROUP_BUY_VERIFICATION` | 有契约与回灌选择器 | **事件流水线拒绝**：Writer 显式抛「券核销仅支持富智云原始接口同步」 | `DorisCanonicalFactWriter:2813-2817` |
| `RECHARGE` | 有契约 | 仅富智云 PAYMENT 分流 | 表 77,559 行，全为 FZY |

---

## 2. 预处理（清洗层）

### 2.1 实际存在的步骤

`Preprocess` 是 Spring 注入的 `List<Preprocess>`，按注入顺序执行，共享一个 `PreprocessContext`（原文、文本形态、结果字节）。

| 步骤 | 行为 | 适用条件 |
|---|---|---|
| 字节层替换（工厂内，不是 `Preprocess`） | 非法 UTF-8 字节 → `'□'` | 总是 |
| `InvalidUnicodeStringCleaner`（继承 `JsonStringCleaner`） | 不成对的 UTF-16 代理字符 → `'□'`；合法代理对（emoji）保留 | payload 去前导空白后以 `{` 或 `[` 开头 |
| `JsonStringCleaner`（抽象基类） | 递归遍历对象字段与数组元素，对每个字符串调用子类 `clean()`；仅在内容真的变化时重新序列化 | 同上 |

**只有 `InvalidUnicodeStringCleaner` 一个实现**。表单报文、纯文本、顶层标量不走 JSON 清洗。

### 2.2 失败语义

任一步骤异常 → 整次预处理失败 → WARN 日志（只记 `outboxId/source/contentType/errorType`，不记 payload）→ **返回原始字节**，不返回部分清洗结果，不阻断后续处理。

Storage 中的原文与 SHA-256 **永不修改**。这是刻意的：清洗只影响「交给 Mapper 的字节」，不影响证据。

### 2.3 清洗层的真实作用范围

清洗层只处理**编码级损坏**。业务级的清洗（去空格、修金额、补默认值、修状态码）**不在这里**，而是在各渠道的 `*MapperSupport` 里，且大多是「保持 NULL 或抛错」而不是「修正」。

这条边界很重要：现存系统**不做脏数据修复**，只做「识别并拒绝」。被拒绝的数据靠接入失败审计 + 隔离审计保留。

---

## 3. 金额规范化

### 3.1 三种单位来源

| 渠道 | 报文单位 | 转换 | 证据 |
|---|---|---|---|
| 美团 | 元（字符串或数字） | `BigDecimal(...).movePointRight(2).setScale(0, HALF_UP).longValueExact()` | `JsonMapperSupport.yuanToCent:51-55` |
| 淘宝 | 元 | 同上 | `TaobaoOrderFactMapper:121-130` |
| 富智云 | **分** | 直接 `longValueExact()` | `FuiouOrderFactMapper:136-149` |
| 京东 | **分** | 直接 `longValue`，且 `<0` 视为 null | `JdMapperSupport.cents:34-37` |

### 3.2 缺值与非法值的处理规则（逐渠道）

| 渠道 | 缺失 | 非法（负数/溢出/格式错） |
|---|---|---|
| 美团 | 返回 `null`（不补 0） | **抛错**：`"美团商品金额无效: <field>"`；负数在取整前拒绝（`-0.001` 不会被当成 0） |
| 京东 | 返回 `null` | 返回 `null`（不抛错）；但 `goodsOriginalAmount` 任一行缺失则整值 null |
| 淘宝 | 返回 `null` | `discount_amount = max(0, original - paid)`，负数被夹到 0 |
| 富智云 | 返回 `null` | 返回 `null`（不抛错） |

**这是四渠道最关键的行为差异之一**：美团「非法即失败」，其他三家「非法即未知」。同样是脏数据，美团会让整条事件隔离，京东/淘宝/富智云会静默产出 NULL 金额。

### 3.3 聚合类金额的「完整性」规则

| 字段 | 规则 |
|---|---|
| `goods_original_amount`（美团） | 任一商品行缺 `original_price` 或 `quantity` → **整个字段 null**，不把部分合计当完整总额 |
| `packing_fee_amount`（美团） | 同上 |
| `goods_original_amount`（京东） | 商品集合不完整时 null；溢出时与 turnover 一起 null |
| `total_discount_amount`（美团） | 无 `activity` 数组 → null（不是 0）；显式空数组 → 0 |

### 3.4 营业额（turnover）是**计算列**，不是来源列

计算在 Reducer 层（`OrderTurnoverCalculator`），不在 Mapper：

| 渠道 | 公式 | 证据 |
|---|---|---|
| 富智云 | `order_discount_base_amount - user_delivery_fee_amount + Σ(PACKAGE_PRICE_DISCOUNT.benefit_amount)`（套餐调整有符号，原样参与） | 设计文档 §6.4 + 数据验证 |
| 淘宝 | `order_discount_base_amount - user_delivery_fee_amount` | 同上 |
| 美团（平台配送） | `order_discount_base_amount - user_delivery_fee_amount - 1对1急送原价` | 同上 |
| 美团（商家自配） | `order_discount_base_amount - 1对1急送原价`（不扣普通配送费） | 同上 |
| 京东 | `Σ(pdjPrice×skuCount) + ΣcanteenMoney + packagingMoney - 商家承担的餐盒/包装优惠(类型20,19)`，仅商家自配送再加顾客运费 | `JdTurnover` |

**生产实测验证**（2026-12-24 单日）：

| 渠道 | 订单数（turnover 非空） | 与公式完全一致 | 不一致 |
|---|---|---|---|
| 淘宝 | 16,436 | **16,436（100%）** | 0 |
| 富智云 | 81,931 | 81,931（含套餐项；仅用基础公式时 80,278 一致） | 1,653 需套餐项 |
| 美团 | 30,095 | 29,546（98.2%） | 549 |

美团 549 条不一致中：`MERCHANT_DELIVERY` 49 条全部走「不扣配送费」分支（与设计一致）；`PLATFORM_DELIVERY` 有 500 条 turnover **低于**基础公式，符合「再扣 1对1 急送原价」。差异值分布（`-300`、`-200`、`-280`、`-250`、`-660` 分等）与「急送原价」量级一致。

> 结论：营业额公式**在数据上成立**，且「急送原价」扣减是真实执行的，不是只写在文档里。

---

## 4. 状态标准化

标准枚举在 `CdmEnums`（`TA/common/canonical/contract/CdmEnums.java`），持久化用 `name()` 而非序号。

### 4.1 标准状态集合

| 枚举 | 取值 |
|---|---|
| `OrderStatus` | CREATED, PAID, ACCEPTED, COMPLETED, CANCELLED, INVALID, CLOSED |
| `PaymentStatus` | NONE, UNPAID, PARTIALLY_PAID, PAID, PARTIALLY_REFUNDED, FULLY_REFUNDED |
| `RefundStatus` | NONE, PROCESSING, SUCCESS, REJECTED, CLOSED（+ 退役的 PARTIAL/FULL） |
| `DeliveryStatus` | PROCESSING, DELIVERING, COMPLETED, CANCELLED, EXCEPTION |
| `FulfillmentStatus` | ORDERED, ACCEPTED, PREPARING, READY, COURIER_PICKED_UP, COMPLETED, CANCELLED |
| `ComplaintStatus` | NONE, PROCESSING, RESOLVED, CLOSED |
| `GroupBuyStatus` | NONE, NORMAL, EXCEPTION |
| `DataQualityStatus` | COMPLETE, PARTIAL, INVALID, PENDING_MAPPING |

### 4.2 各渠道状态映射

**美团**（`MeituanOrderFactMapper`）：

| Domain | 原值 → 标准值 |
|---|---|
| order_status | `status` 2→CREATED, 4→ACCEPTED, 8→COMPLETED, 9→CANCELLED；**未登记值抛错** |
| fulfillment_status | 同上状态 → ORDERED/ACCEPTED/COMPLETED/CANCELLED |
| delivery_status | `logistics_status` 0/5/10/15→PROCESSING, 20→DELIVERING, 40→COMPLETED, 100→CANCELLED, 200→EXCEPTION |
| fulfillment（出餐） | `food_done_status/on_time_status`：`1/2`→PREPARING，`2/0`、`2/1`→READY，`3/2`→保持 PREPARING（延迟信号，不伪造 READY）；未知抛错 |
| payment_status | `payType` 存在且 `=2` → PAID；存在但非 2 → UNPAID；缺失 → NONE |
| delivery_mode | `actual_logistics_type` 1→PLATFORM_DELIVERY, 2→MERCHANT_DELIVERY；已完成 + 有效 `logisticsCancelTime` + `logisticsCompletedTime=0` → MERCHANT_DELIVERY |

**京东**（`JdOrderFactMapper:38-107`）：

| Domain | 原值 → 标准值 |
|---|---|
| order_status | 31000/41000→CREATED, 31020→PAID, 32000/33040→ACCEPTED, 33060/90000→COMPLETED, 20020/20040→CANCELLED；**其他 → null（不抛错）** |
| delivery_mode | `deliveryCarrierNo` 9966/3587→PLATFORM, 2938→MERCHANT, 9999→PICKUP；其他 null |
| payment_status | `orderPayType=4` 且有 `orderPurchaseTime`，或 status=31020 → PAID；31000→UNPAID；其他 null |

**淘宝**（`TaobaoEventDefinitionProvider` 事件表驱动）：

| 事件码 | order/fulfillment | 取消/退款 |
|---|---|---|
| 12/14/15/17/18/217 | 订单与履约状态 | — |
| 20-26 | — | 取消流程 |
| 30-39 | — | 退款流程 |
| 51-76 | — | 配送状态 |
| 223 | PREORDER / PREPARATION_REMINDER | — |
| 233 | APPOINTMENT_CHANGED | — |

每个枚举值**必须有显式映射**，否则 `TaobaoEventDefinitionProvider` 构造期抛错（fail-fast）。

**富智云**（`FuiouSourceEnums` + `FuiouOrderFactMapper:299-321`）：

| `orderState` | 标准 OrderStatus | 说明 |
|---|---|---|
| 01 | CREATED | — |
| 02 | PAID | — |
| 03 | ACCEPTED | — |
| 04 | COURIER_PICKED_UP（fulfillment） | — |
| 05 / 06 | COMPLETED | 06 是备用完成码 |
| 77 | PAID（备用） | — |
| 88 | PRE_ORDER | 预订单 |
| 99 | COMPLETED（有 `finshTm`）否则 CLOSED | **关键分支**：99 无完成时间不能冒充完成 |
| 00 | CANCELLED | — |
| 其他 | UNKNOWN | — |

`orderPayState`：1→PAID，8→PARTIALLY_REFUNDED，9→FULLY_REFUNDED。

### 4.3 状态语义的三个陷阱（都在代码里可读）

1. **美团 `status=2` 的真实含义未确认**：新版 DWD 示例把 `status=2` 映射为 `UNVERIFIED` 并标 `CONFLICT`（`data-platform/deploy/compose/doris/dwd_meituan_order.sql` 注释），而现存系统映射为 `CREATED`。两个系统对同一状态码给出不同结论——这是**现存系统与 Developer Edition 的实质分歧**，不是实现细节。
2. **富智云 99 是「已退款」还是「已完成」取决于 `finshTm` 是否存在**：代码显式分叉，且要求「较新 99 缺 `finshTm` 不能撤销已接受的 COMPLETED/CANCELLED」。
3. **淘宝 `INVALID`（15/17）生产有 7,241 单**：这是「订单置为无效/强制无效」，不是「取消」。现存 SQL 模板的状态过滤 `IN ('ACCEPTED','PAID','CREATED','COMPLETED')` **不包含 INVALID**，因此这些单在所有营收类指标里被静默排除。

---

## 5. 版本与去重

### 5.1 版本编码（三套语义）

| 渠道 | 编码 | 语义 | 证据 |
|---|---|---|---|
| 美团 | `时间戳*1000 + rank` | 时间优先，同毫秒用状态 rank 分序 | `ComparableMessageVersionCodec.encodeTimestampThenRank` |
| 淘宝 | 同上，rank 1..6（配送阶段）或 0 | 同上 | `TaobaoCallbackAdapter:153-162` |
| 京东 | `epochMillis*1000 + tie` | 独立 codec，`Asia/Shanghai` 严格解析 | `JdCallbackMessageVersionCodec` |
| 富智云订单 | `rank*10^13 + 时间戳` | **状态优先**，同状态内按时间 | `FuiouOrderMessageVersionRules` |
| 富智云支付 | 裸 `epochMillis` | 无 rank | `FuiouPaymentPayloadParser` |

**两套方向相反的语义共存**：美团/淘宝/京东是「时间优先」，富智云订单是「状态优先」。这决定了「同一订单先收到完成、后收到创建」时两边的行为不同：前者按时间取后者（创建会覆盖完成，需额外状态机保护），后者按 rank 保留完成。

### 5.2 Domain 水位（每订单每域一个版本）

`VersionDomain`：`CORE, DETAIL, ORDER, FULFILLMENT, DELIVERY, DELIVERY_MODE, PAYMENT, PREORDER, CANCEL_FLOW, REFUND_FLOW, REFUND_SUMMARY, COMPLAINT`。

每个 Domain 在 `OrderState.accumulator_json` 内保存 `DomainWatermark(version, state, payloadSha256, eventId, storageId, snapshotSource, snapshotCompleteness, domainFingerprint)`。

Doris 侧对应列：`src_core_version`、`src_status_version`、`src_fulfillment_version`、`src_payment_version`、`src_refund_version`、`src_detail_version`，每列配一个 `*_payload_sha256`。

### 5.3 同版本冲突判定（`CanonicalOrderReducer:198-346`）

| 条件 | 结果 |
|---|---|
| `candidate.version > stored.version` | ACCEPT（状态机拒绝时记 WARN，仍接受） |
| `<` | STALE（计数后丢弃） |
| `==` 且事件身份完全相同 | ACCEPT（重放同事件） |
| `==` 且内容指纹相同 | DUPLICATE |
| `==` 且内容指纹不同 | **CONFLICT**（记入 `conflicts`） |
| 旧格式（v1）指纹无法确认 | 抛 `LegacyDomainFingerprintUnconfirmedException("SOURCE_PROOF_REQUIRED")` |

内容指纹 = 归一化 JSON 投影的 SHA-256，前缀 `"v2:"`；每个 Domain 有独立字段集（`CORE_FINGERPRINT_FIELDS`、`DETAIL_FINGERPRINT_FIELDS`、`DOMAIN_FIELDS`），排除易变身份字段。

聚合结论：无接受且有冲突 → `CONFLICT`；有接受且有冲突 → `ACCEPT_WITH_CONFLICT`。

### 5.4 账本状态与生产实际分布

`AnalysisProcessStatus`：`PROCESSING(0) RETRYING(1) SUCCESS(2) DEAD(3) BUFFERED(4) CONFLICT(5) SUCCESS_WITH_CONFLICT(6)`。

生产近 24h（VERIFIED）：

| 渠道 | SUCCESS | DEAD | CONFLICT | SUCCESS_WITH_CONFLICT | BUFFERED |
|---|---|---|---|---|---|
| 美团(3) | 866,310 | 9 | 2 | 1 | 0 |
| 淘宝(2) | 329,301 | 0 | 0 | 0 | 0 |
| 京东(4) | 238,718 | 0 | 0 | 0 | 0 |
| 富智云(1) | 503,689 | 0 | 0 | 0 | 0 |

**冲突率极低（24h 内 3 条）**，说明版本裁决在正常运行下几乎不产生同版本歧义。但历史上 `CONFLICT` 累计存在（DEAD 审计 46,157 条中 `BUSINESS_CONFLICT` 占 38,961）。

隔离审计的原因分布（全量 VERIFIED）：

| 原因 | 条数 |
|---|---|
| `BUSINESS_CONFLICT` | 38,961 |
| `PROCESSING_ATTEMPTS_EXHAUSTED` | 6,956 |
| `WRITER_ATTEMPTS_EXHAUSTED` | 3,910 |
| `UNKNOWN` | 119 |
| `PEL_DELIVERY_LIMIT` | 32 |

**81% 的隔离是业务冲突**，不是技术失败。这意味着「隔离」在这套系统里主要承担「数据矛盾的人工裁决」职责，而不是「重试耗尽」。

### 5.5 `state_token` CAS（OrderState 并发控制）

所有 OrderState 更新都以 `order_key = ? AND state_token = ?` 为条件，成功后生成新随机 UUID。这是纯乐观并发控制，**不是业务版本**（注释明确：「每次写入更换凭证，避免删除重建后旧读者覆盖新状态；它不表示来源业务版本」）。

条件更新还包括：`replay_owner IS NULL`、`dirty=0 AND flush_requested=0 AND active_flush_revision IS NULL`（发布重算状态时）。冲突重试最多 2 次。

### 5.6 幂等

| 层级 | 机制 |
|---|---|
| Ingress | Storage `uk_source_sha256`；事件表 `uk_event_version`；富智云支付 `uk_payment_business_event`（同键不同报文 → 硬失败） |
| Analytics 账本 | 以 `outbox_id` 为主键，`ensureLedger` 存在即不插；重复回调按 `(storage_id, payload_sha256, source_system, content_type, event_kind, source_event_id)` 定位 |
| 毫秒漂移容忍 | 重复回调接收时间**只差 1 毫秒**且其他身份全同时，沿用原账本（兼容来源表曾做亚毫秒进位） |
| Reducer | 同版本同指纹 → DUPLICATE；同版本同事件身份 → ACCEPT |
| Doris | `meta_sink_sequence <= :seq` 条件；Domain 版本 + 指纹条件 |
| Pickup | 每 `source_event_id` 一个任务；`subject_key` 共享预算不重置 |

---

## 6. 关联（子事实 → 父订单）

### 6.1 关联键

| 事实 | 父键 |
|---|---|
| 订单 | `(platform_code, platform_order_id, order_created_date)` |
| 商品 / 优惠 | 订单键 + 行键 |
| 支付 | `(payment_date, platform_code, platform_order_id, payment_id, payment_line_key)` |
| 退款 | `(refund_date, platform_code, refund_id)` + `platform_order_id` |
| 退款商品 | 退款键 + 行键 |
| 结算 | `(bill_date, platform_code, finance_order_id, entry_line_key)` |

### 6.2 行键生成（各渠道不同）

| 渠道 | 商品行键 |
|---|---|
| 美团 | `detailId` 优先；否则 `SHA-256(SPU|SKU|skuId|cart_id|spec|property|name)` + 出现序号 |
| 京东 | `skuId` |
| 淘宝 | `uniqueId`；否则 `itemId:skuId:index` |
| 富智云 | `detailNo`；否则 `ITEM_INDEX_n`；套餐子项 `PACKAGE_CHILD:<packageDetailNo>` |

### 6.3 父单缺失的两套机制

| 机制 | 触发点 | 行为 |
|---|---|---|
| `OrderInitialRecordMissingException` | reduce 期（历史无法重建完整订单） | 账本按「缺初始订单」走长等待：`INITIAL_ORDER_MAX_ATTEMPTS=10`，首次等 10 分钟，之后 30 分钟、每次 2 小时 |
| `FactDependencyMissingException` | write 期（Doris 里找不到父行） | 任务按普通重试；携带 `OrderDependency(platformCode, platformOrderId)` |

### 6.4 `wait_dependency` 的实际键格式

| 键 | 含义 |
|---|---|
| `PICKUP:<taskId>` | 等补拉任务 |
| `FLUSH:<taskId>` | 等写仓任务 |
| `ORDER:<PLATFORM>:<orderId>` | 等某订单的订单事实可见 |
| `WRITTEN:<orderKey>` | 等某订单已写仓 |
| `RECOVERY:REPLAY` / `RECOVERY:FLUSH:<taskId>` | 等恢复/回放 |

延迟写入时会**退回已预增的尝试次数并清租约**——即「等待」不算失败。这条规则很关键：它让「等前置」不会消耗失败预算。

---

## 7. 各渠道的业务特异规则（代码可读，非推测）

### 7.1 美团

| 规则 | 行为 |
|---|---|
| SKU12 降级 | `incmp_code==0` 且模块数组为空 → 完整；`incmp_code==-1` 且模块全为 12 → 仅 SKU 降级（可用金额与优惠，商品组继续逐行校验）；其他 → 丢弃查询字段 |
| 取消触发退款补查 | 仅当 `managedCancelAndConfirmOrder` 映射为 `CANCELLED + PAID`，且事件对象 ID 等于订单号时登记 `REFUND_DETAIL`（最多 8 次） |
| 全额退款补金额 | SUCCESS+FULL 退款且金额为空，且存在原收款时，订单累计退款取原实付 |
| 代理商配送部分退 | `sourceDeliveryMode == "1004"` 的部分退款**不冲减营业额** |
| 退款归属日 | `max(successTime, completedTime)` 的日期；全额退款若 `cancelledTime >= completedTime` 取取消日 |
| 1对1 急送原价 | 仅从详情 `poi_receive_detail`（整数分）或 `poi_receive_detail_yuan`（元转分）读取，两份不相加；急送全免也扣原价 |
| 商家收入 | 只取详情最外层 `wmPoiReceiveCent`（已是分），不取嵌套、不取回调、不按顾客实付推算 |
| 手机号脱敏 | 仅当匹配 `^\d{3}\d{4}\d{4}(_\d+)?$` 时保留前 3 后 4，中间 4 位换 `****`；不匹配则**丢弃为 NULL** |

### 7.2 京东

| 规则 | 行为 |
|---|---|
| 双查询强绑定 | `ORDER_DETAIL` 必须恰好对应同一回调的 1 个 `AMOUNT_SPLIT`，0 个或 >1 个都拒绝；反向亦然 |
| 拆分未完成时 | 抛 `JdQueryPendingException`（不算失败） |
| 仅详情无拆分 | 只写订单头，**不推进 detailVersion**（「商品和优惠尚未核实」） |
| AFS 售后 | 按**售后号**建任务；事件必须来自 `INSTANCE_SNAPSHOT` 原包，逐字节复核 Storage 双键；原包步骤顺序校验 `DETAIL, ORDER, SHOP, LIST, (RELATED_DETAIL|LOG)*, FINAL_LIST` |
| 退款 id | `"AFS:" + afsServiceOrder`；退款商品行键 `"SKU:" + wareId` |
| 销售行唯一性 | 退款商品必须唯一关联原销售行（7 元组），否则抛「无法唯一关联原销售行」 |
| 退款状态 | `afsServiceState` 32/114→SUCCESS；33/40/60/113→REJECTED；50→CLOSED；其余→PROCESSING；未登记→抛错 |
| 验签失败 | 返回成功 ACK（见 R2 §3.3） |

### 7.3 淘宝

| 规则 | 行为 |
|---|---|
| 217 是唯一订单锚点 | 217 = 订单生效，是唯一 `ORDER_DETAIL` 触发源，也是唯一能建立 `initialOrderEvidence` 的回调 |
| 退款商品快照 | 退款成功类事件（23/25/33/35/37/39）触发 `REFUND_FOOD_SNAPSHOT`；无 217 锚点时**拒绝启动** |
| 销售再证明 | 退款商品必须从冻结的 217 回调按 Storage 双键重读，并要求销售行独立证明商品 ID/SKU/数量/金额 |
| 223 备餐提醒 | 不创建、不解析门店身份 |
| 217 缺 `id` 的商品行 | 跳过并静默告警（不阻断订单） |

### 7.4 富智云

| 规则 | 行为 |
|---|---|
| `pushType=1` | 完整快照，拥有 CORE/DETAIL/PAYMENT/DELIVERY/DELIVERY_MODE/PREORDER |
| `pushType=3` | **不是快照**，不拥有 CORE/DETAIL；只拥有 REFUND_FLOW + REFUND_SUMMARY；商品行变逐项退款补丁 |
| `orderType=02` | 外卖，**在最前置过滤**，产出 `ignoredFuiouDelivery` 而非事实 |
| 充值识别 | `bigCategory=="02"` 优先，回退旧 `orderSource` 码 02/03/04/05/06/21 |
| 退款版本 | 用 `refundSsn` 中的 `yyyyMMddHHmmss` + 秒内序号（`%1000`），不用秒精度的 `refundTm` |
| 商品退款版本 | `encode(21, 流水号业务时间毫秒 + 秒内序号)`；旧报文回退 `encode(20, dishUpdTm)` |
| 会员余额退款补推 | `payState=2` + `payType=YFK` + `refundTm` 缺失 + `refundAmt=0` 时，用 `payTm`/`payAmt` 作为退款时间与金额，并记 WARN |
| 储值赠送返还 | 负 `balanceDisAmt` 取反作为返还额 |
| 套餐子项 | 退款推送**不展开**套餐子项 |

---

## 8. 营收归属日（`revenue_date`）

单一权威：`CanonicalOrderMutation.revenueDate()`。

| 渠道 | 规则 |
|---|---|
| 富智云 | `finshDate`（严格 10 位 ISO 日期，年份 > 0，否则 null） |
| 淘宝 | 未完成 → null；普通单 → 下单日；预约单 → 完成日 |
| 京东 | 完成日 |
| 美团 | `max(completedTime - 5小时, 下单日)` —— 凌晨 5 点切日，但不早于下单日 |

退款侧独立：美团用 Reducer 计算的 `meituanRevenueDate`；其余用 `successTime` 的日期。

**写仓路由有差异**：订单 INSERT 时写 `revenue_date`；ORDER Domain UPDATE 时**富智云该列被显式置空**，只有销售快照能写（`COALESCE(:fuiouFinishDate, revenue_date)`）。

---

## 9. 统一业务模型评估

### 9.1 真正统一的部分

| 维度 | 统一程度 | 说明 |
|---|---|---|
| 事实形状 | **高** | 13 个 `Canonical*Mutation` 契约，四渠道共用 |
| 标准枚举 | **高** | 一套 `CdmEnums`，持久化用 name |
| 分层命名 | **高** | `meta_*` / `src_*` / 无前缀 三段式，四渠道一致 |
| 溯源三元组 | **高** | 所有事实都带 `src_last_event_id/storage_id/payload_sha256` |
| 版本模型 | **中** | Domain 划分统一，但编码语义两套方向相反 |
| 金额语义 | **低** | 单位三种、缺值策略三种、完整性规则逐渠道不同 |
| 状态语义 | **低** | 四套映射，且美团 `status=2` 两系统结论不同 |
| 商品身份 | **极低** | 美团/淘宝内部商品 ID 基本全空（见 R3 §4.3） |
| 支付模型 | **极低** | 富智云逐笔流水 vs 其他三家订单级单行 |

### 9.2 统一模型的实际边界

统一模型能支撑的：**订单级汇总**（营业额、预计收入、订单数、客单价、渠道构成、门店排行、区域排行、时段分布）。

统一模型支撑不了的（必须按渠道分叉）：
- 支付方式分析（只有富智云有真实支付方式）
- 商品维度分析（美团/淘宝无内部商品 ID）
- 退款明细分析（`turnover_refund_amount` 在四渠道历史行上几乎全 NULL）
- 结算/净收入（只有外卖三渠道有结算科目；富智云走入金）
- 团购/会员（只有富智云有）

### 9.3 最值得继承的三条模型约束

1. **原文是唯一事实来源**：所有事实都能沿 `storageId + payloadSha256` 回到原始报文；事实表不承担「唯一真相」职责。这让「重算」成为可行操作，而不是灾难。
2. **业务版本与写入序号分离**：`src_*_version` 判业务新旧，`meta_sink_sequence` 只管输出顺序。混用会导致「用技术号冒充业务权威」这类不可恢复的错误。
3. **缺值就是 NULL，不补 0**：`PENDING_MAPPING` / `PENDING_PAYLOAD` 字段必须写 NULL 并把 readiness 设 false。这条规则让「数据完整性」可被查询识别（覆盖率查询），而不是被 0 掩盖。

---

## 10. 版本编码与状态语义的两处实现缺陷

以下两处在代码中可直接读到，且会影响跨渠道一致性判断，属于现存实现的客观事实（非推测）：

### 10.1 富智云支付版本是「裸 epoch 毫秒」，与订单版本不可比

| 对象 | 编码 | 数值量级（2026-12 附近） |
|---|---|---|
| 富智云订单 `pushType=1` | `10 * 10^13 + recUpdTm` | 约 `1.0 × 10^14` |
| 富智云订单 `pushType=3` | `20 * 10^13 + recUpdTm` | 约 `2.0 × 10^14` |
| 富智云支付 | `epochMillis(payTm)` | 约 `1.79 × 10^12` |

支付版本比订单版本小两个数量级。两者写入**不同的表**（`trade_payment_event` 的 `message_version` vs `trade_order_event` 的 `message_version`），因此当前不产生比较错误；但任何「跨表取最大 message_version」或「用统一版本号排序订单与支付」的后续实现都会得到错误结论。这条差异必须显式记录。

### 10.2 `ComparableMessageVersionCodec.encode` 的 `normalize` 会放大秒级时间戳

`encode(rank, ts)` 内部调用 `normalizeSourceTimestamp`：当 `ts < 10^10` 时视为秒并乘 1000。富智云订单传的是 `recUpdTm`（毫秒，13 位），不会触发；但若某渠道误传秒级时间戳，会被静默放大 1000 倍而不报错。京东为此**单独实现了一个 codec**（`JdCallbackMessageVersionCodec`），注释明确写「禁止公共 normalize 的量级猜测把 epoch 附近毫秒再次放大」——即已知该行为是风险点，用独立实现规避而非修复公共方法。

---

## 11. 影响后续设计的四项实现细节

以下四点不是「业务规则」，而是**决定能否正确重放/重算的机制细节**，分离时必须原样继承：

### 11.1 只有订单类事件走 Coordinator，富智云 PAYMENT 绕过

`CanonicalWriteCoordinator.coordinates(sourceSystem, contentType)` 对四渠道的 `ORDER` 都返回 true，但**富智云的非 ORDER 内容类型返回 false**。因此：

- 富智云 `PAYMENT` 事件不走 OrderState 裁决，直接进 `AnalysisFactWriteTaskService.enqueueFuiouPayment`。
- 结果是富智云支付事实与订单事实**没有共同的版本裁决点**。订单收入需要在支付/退款写入后再单独核算（这正是设计文档里「收退款先独立登记，收入另行计算」的机制原因）。

### 11.2 `meta_sink_sequence` 有两套生成公式

| 场景 | 公式 | 证据 |
|---|---|---|
| 订单协调事实（走 Coordinator） | 从 `8×10^18` 起的递增号，由 `assignRevision` 遍历冻结 JSON 逐节点写入 | `SINK_REVISION_BASE = 8_000_000_000_000_000_000L` |
| 非协调事实（富智云支付/充值/退款、淘宝/美团支付与退款） | `min(msgVersion, MAX/10^6) × 10^6 + (eventId mod 10^6)` | `JsonMapperSupport.sinkSequence(...)` |

第二套公式把**业务版本和事件 ID 拼进同一个技术号**。这意味着：这两类事实的 `meta_sink_sequence` 与订单事实的序号**不在同一数值空间**，跨类型比较无意义。任何「按 sink_sequence 全局排序」的实现都会出错。

### 11.3 脱敏是「存疑即丢弃」，不是「部分遮蔽」

| 渠道 | 规则 |
|---|---|
| 美团 | 手机号必须匹配 `^\d{3}\d{4}\d{4}(_\d+)?$`，否则**整列置 NULL**（不写未脱敏值） |
| 京东 | 手机号仅保留 11 位或已脱敏形态，其他记日志后置 NULL |
| 富智云 | 姓名/电话/卡号在 Mapper 内脱敏 |
| 淘宝 | 直接沿用平台已脱敏值，不二次处理 |

这条规则意味着**脱敏后的数据不可逆**，且「格式异常」与「来源未提供」在库里都表现为 NULL，无法区分。这对「数据质量统计」有直接影响：不能把 PII 列的非空率当作数据完整度指标。

### 11.4 消息合同门禁会静默丢弃旧格式

- 外卖三渠道（系统 2/3/4）的 **v1 合同报文被直接丢弃**（不是重试、不是隔离），未知 `schemaVersion` 则挂起并告警。
- 渠道开关 `AnalysisSourceScope.isEnabled` 为 false 时直接短路为 `SOURCE_DISABLED`，不写任何事实。

这两处都是「不产生事实也不报错」的路径。若未来做统一接入层，必须显式决定这类事件是丢弃、隔离还是降级，不能默认继承「静默丢弃」。

---

## 12. 本次未能确认（UNKNOWN）


| # | 项 | 原因 |
|---|---|---|
| U-1 | 美团 `status=2` 的官方语义 | 无官方文档；现存系统与 Developer Edition 结论不同，无法裁定 |
| U-2 | 淘宝 7,241 条 `INVALID` 订单的业务含义 | 只能看到状态值，无法看到平台原始事件链 |
| U-3 | 京东全部 `PARTIAL` 的根因分布 | 需逐单核对详情与拆分响应，未展开 |
| U-4 | `_swapbak` 表是否为 CDC 切换中间态 | 只能看到存在 |
| U-5 | 富智云 `orderOriginalAmount`/`orderAfterDiscountAmount` 是否可能在未来被映射 | 设计文档标注 `NULL_UNAVAILABLE`，属决策而非实现缺口 |
