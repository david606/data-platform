# E5-01-01 订单 DWS 现状核验与最小实现设计

> 文档类型：调查记录（非权威，默认不加载）
> 状态：**只读核验 + 设计建议**。本阶段未修改任何 Java 代码、SQL/DDL、配置或数据库数据，未启动任何服务。
> 适用范围：E5-01-02 实施输入。文中「实际证据」与「设计建议」「待验证」严格分节标注。
> **订正（E5-03，2026-12-23）**：本文原 L3「消费方取最大 `claim_generation`，再取最大 `task_id`」去重规则**已作废**，不是有效的新旧判定规则。理由与统一表述见 [E5-03 订正记录](E5-03-order-dws-dedup-rule-correction.md) 与 [E5-02 §6.1.2](E5-02-meituan-order-example-architecture-review.md)。本文其余核验数据与设计内容保持原样。
> 上位依据：[业务扩展开发指南](../../development/business-extension-guide.md)、[数据写入与数据集发布架构专项](../../architecture/05-data-write-and-publication.md)。
> 前序记录：[E3-01 DWD](../developer-edition/E3-01-dwd-meituan-order-example.md)、[E4-01 DIM](../developer-edition/E4-01-dim-meituan-order-status.md)。

---

## 1. 执行前 Git 基线

| 项目 | 任务声明基线 | 实测值 | 结论 |
|---|---|---|---|
| 分支 | `feature/developer-edition-example` | `feature/developer-edition-example` | 一致 |
| HEAD | `f81599ac1ca61eeafcf56ffd924e64a2d4b038b3` | `f81599ac1ca61eeafcf56ffd924e64a2d4b038b3` | 一致 |
| 工作区 | 干净 | `git status --porcelain` 输出 0 行 | 一致 |
| 本地/远端差异 | 无 | `git rev-list --left-right --count origin/...HEAD` → `0  0` | 一致 |

HEAD 提交即 E4-01 文档提交（`docs(example): record Meituan order status DIM implementation and real dev evidence`，2 文件 +330 行）。

**基线未发生变化，未切换分支、未覆盖任何工作。**

补充：`git remote -v` 指向 `git@github.com:david606/data-platform.git`，与任务无关，仅记录。

---

## 2. DWS 现状核验结果

### 2.1 结论：**完全未实现**（不是「部分实现」，也不是「仅有接口或预留」）

判定方式：不依赖类名或文档，逐项核对**实际调用链与物理对象**。

| 核验项 | 结果 | 证据 |
|---|---|---|
| DWS 数据集（`BusinessDatasetDefinition`） | **不存在** | `META-INF/services/...BusinessDatasetDefinition` 仅 7 行，无任何 DWS 条目 |
| 已注册 datasetId | **7 个，无 DWS** | `dataset.poc.orders`、`dataset.poc.ods-orders`、`dataset.poc.ods-orders-v2`、`dataset.poc.ods-payments`、`dataset.example.meituan-order`、`dataset.example.dwd-meituan-order`、`dataset.example.dim-meituan-order-status` |
| 订单汇总模型（Row/Contract） | **不存在** | `platform-contracts/.../example/` 下仅 ODS/DWD/DIM 三套 Row + ReadModel |
| DWS Executor | **不存在** | `implements WorkerExecutor` 仅 5 个：`MockWorkerExecutor`、`OrderWorkerExecutor`、`MeituanOrderExecutor`、`PaymentObservationExecutor`、`MeituanOrderDwdExecutor`、`MeituanOrderStatusDimExecutor` |
| 已注册 taskType | **5 个，无 DWS** | `PIPELINE_EXECUTION`、`MEITUAN_ORDER_OBSERVATION`、`PAYMENT_OBSERVATION`、`MEITUAN_ORDER_DWD_TRANSFORM`、`MEITUAN_ORDER_STATUS_DIM_TRANSFORM` |
| Doris DWS Writer | **不存在** | `execution/output/` 下 5 个 `Doris*Writer`，无 DWS |
| DWS 输出类型 Writer | **不存在** | `WorkerOutputTypeRegistry` 可注册项无 DWS 输出类型 |
| DWS Dataset Definition / 查询契约 | **不存在** | 7 个 ReadModel 中无 DWS |
| DWS 物理表 | **不存在** | Dev Doris `SHOW TABLES FROM data_platform_poc` → 6 张表，无 DWS |
| DWS Reader | **不存在** | `reader/` 下 5 个 `Doris*PhysicalReader`，无 DWS |
| DWS DDL 文件 | **不存在** | `find . -iname "*dws*"` 返回空 |
| DWS 测试 | **不存在** | 24 个 Meituan 相关测试，无 DWS |

Dev Doris 实际表清单（实际证据）：

```
dim_meituan_order_status
dwd_meituan_order
ods_meituan_order
ods_order_poc
ods_payment_poc
poc_events
```

### 2.2 顺带发现的文档漂移（影响 DWS 设计，必须记录）

[业务扩展开发指南](../../development/business-extension-guide.md) §5.1.1「组合式 Executor 的允许形态」以 `DATA_TRANSFORM` 为示例，并列举 `DataTransformExecutor` / `DataTransformRegistry` / `DataTransformEngine` / `DorisTransformEngine` / `DorisTransformDataAccess`。

**实测：上述 5 个类在代码中 0 处出现**（`rg` 全仓排除 `docs/` 后为空）。该节是**能力承诺而非已实现事实**。

对本任务的影响：**不能**把 `DATA_TRANSFORM` 当作已存在的聚合执行器复用。但它确立的**约束原则仍然有效且可直接采用**——「Executor 可注入无状态领域服务，由领域服务内部持有数据访问组件」，这正是 DWS 聚合读 DWD 的合规形态（见 §8.3）。

---

## 3. ODS、DWD、DIM 实际数据证据

数据源：Dev Doris `192.168.1.50:9030/data_platform_poc`（`root` / 空密码）。**全部为只读 `SELECT`/`DESC`/`SHOW`，未执行任何写操作。**

> 说明：初次端口探测因沙箱网络限制显示「全部关闭」，经 `full_network` 复测确认 **Dev 基础设施实际可用**（Doris 9030 / MySQL 3306 / Nacos 8848 均连通，ping 4.5ms）。不存在「服务或数据库不可用」的阻塞。

### 3.1 行数（与任务声明基线一致）

| 表 | 行数 |
|---|---|
| `ods_meituan_order` | **6** |
| `dwd_meituan_order` | **5** |
| `dim_meituan_order_status` | **2** |
| `ods_order_poc` | 1 |
| `ods_payment_poc` | 0 |
| `poc_events` | 0 |

### 3.2 DWD 实际数据（关键：5 行 ≠ 5 个订单）

| order_id | raw_status | order_status | evidence | total_amount_yuan | item_count | order_created_at |
|---|---|---|---|---|---|---|
| `E2E02D-FC372791BD4C` | 2 | `UNVERIFIED` | `CONFLICT` | 123.45 | 5 | 2026-12-23T03:26:21Z |
| `E2E02D-FC372791BD4C` | 2 | `UNVERIFIED` | `CONFLICT` | 123.45 | 5 | 2026-12-23T03:26:21Z |
| `E2E02D-FC372791BD4C` | 2 | `UNVERIFIED` | `CONFLICT` | 123.45 | 5 | 2026-12-23T03:26:21Z |
| `E2E02D-FC372791BD4C` | 2 | `UNVERIFIED` | `CONFLICT` | 123.45 | 5 | 2026-12-23T03:26:21Z |
| `E3C-3D8B3C6852ED` | 4 | `ACCEPTED` | `VERIFIED_OFFICIAL` | 234.56 | 6 | 2026-12-23T05:14:06Z |

聚合事实：

```
dwd_rows = 5        distinct_order_id = 2
```

### 3.3 重复数据定性（本任务最重要的数据证据）

4 条 `E2E02D-FC372791BD4C` 行的 Claim 身份：

| task_id（前 8） | attempt_id（前 8） | claim_generation | source_task_id | source_attempt_id | source_raw_payload_sha256（前 8） |
|---|---|---|---|---|---|
| `1fa16401` | `05731728` | 1 | `b53849ce…` | `9fb27a58…` | `3ede8f1d` |
| `7520c21f` | `e59d0873` | 1 | `b53849ce…` | `9fb27a58…` | `3ede8f1d` |
| `a0a568d8` | `f1769104` | 1 | `b53849ce…` | `9fb27a58…` | `3ede8f1d` |
| `fff80a13` | `27d627cc` | 4 | `b53849ce…` | `9fb27a58…` | `3ede8f1d` |

结构化验证：

```
order_id              dwd_rows  distinct_task  distinct_src_task  distinct_src_attempt  distinct_src_digest
E2E02D-FC372791BD4C   4         4              1                  1                     1
E3C-3D8B3C6852ED      1         1              1                  1                     1
```

**结论（实际证据，非推断）**：这 4 行**指向同一条 ODS 物理行**（`source_task_id`、`source_attempt_id`、`source_raw_payload_sha256` 全部相同），业务列逐字段完全一致（按全部 20 个业务列 `GROUP BY` 后仍只有 1 组、`n=4`）。

因此它们是**同一条 ODS 行被 4 次独立 Claim 重复转换**的结果（4 个不同 `task_id`，其中一次 `claim_generation=4`），**不是 4 次状态回调，也不是 4 笔订单**。

### 3.4 重复的成因（代码证据）

`MeituanOrderDwdExecutor` 的 Javadoc 与实际行为一致地承认了这一点：

```
本 Executor 不做「同一订单多次回调收敛」……当前实现是逐 ODS 行一对一转换：
一条 ODS 记录产生一条 DWD 记录
```

DWD 的物理唯一键是 **Claim 四元组**（`task_id, attempt_id, fencing_token, claim_generation`），而 `order_id` 只是 VALUE 列。因此**同一业务订单可因重复执行而产生多行**，平台层不做跨 Claim 收敛（`ClaimOutputTypeWriter` 的幂等判定按 Claim 四元组，`insert()` 明确「只做精确插入，不实现存在则更新」）。

**这是平台级约束，不是 DWD 的实现缺陷。**

### 3.5 DWD 与 ODS 的覆盖缺口

ODS 有 6 个不同 `order_id`，DWD 只覆盖 2 个。**4 个 ODS 订单从未生成 DWD 行**：

```
E2E02-ORDER-6C6A4D695DA2
E2E02B-4438D3C0305A
E2E02C-8AA7DB243C97
ORDER-MEITUAN-IT-001
```

（`ORDER-MEITUAN-IT-001` 是 2026-12-06 的早期集成测试数据，`raw_payload_sha256` 为全 `c` 的占位值，不属于本示例链路。）

**含义：DWS 若以 DWD 为唯一事实来源，统计口径天然只覆盖 2 个订单，而非 ODS 的 6 个。这必须在口径中写明，不能默认为「全量订单」。**

### 3.6 DIM 实际数据

| raw_status | order_status | evidence | business_usable | mapping_rule_version |
|---|---|---|---|---|
| 2 | `UNVERIFIED` | `CONFLICT` | **false** | `meituan-order-status/v1` |
| 4 | `ACCEPTED` | `VERIFIED_OFFICIAL` | **true** | `meituan-order-status/v1` |

`status_description` 对 `raw_status=2` 明确写为「官方 441 文字未列出该取值，且与官方文字冲突；业务语义未确认，不得据此判断订单状态」。

**状态识别能力确认（实际证据）**：

- DIM 覆盖 `raw_status` ∈ {2, 4}，恰好等于 DWD 中出现的全部 `raw_status` 取值 → **当前样本可 100% 关联，无未命中**。
- DWD 已内嵌 `order_status` + `status_mapping_evidence`（与 DIM 同源于 `MeituanOrderStatusMapping`），因此 DIM 对 DWS 的**增量价值只有 `business_usable` 与 `status_description`**——这两个字段 DWD 没有。这是保留 DIM 关联的唯一正当理由。

### 3.7 字段类型（实际 `DESC` 结果，摘要）

| 层 | 关键字段 | 实际类型 | 对 DWS 的影响 |
|---|---|---|---|
| DWD | `order_created_at` | `varchar(32)` | **不是 DATE**，日期分桶需从 ISO-8601 文本截取前 10 位 |
| DWD | `source_event_at` | `varchar(32)` | 同上；用于去重排序时是**文本序**（ISO-8601 UTC 定长，文本序等价时间序） |
| DWD | `order_status` | `varchar(32)` | 状态分桶键 |
| DWD | `total_amount_yuan` | `decimal(18,2)` | 存在，但**不作为本期指标**（见 §4.3） |
| DWD | `online_payment_cent` 等 4 列 | `bigint` NULL | 可空，NULL ≠ 0 |
| DIM | `business_usable` | `boolean` | 可直接分桶 |

### 3.8 门店维度证据（沿用 E4-01 结论，未改变）

`poi_code = 2000001` 对应 3 个不同 `poi_name`（`E2E02合成门店` / `E3C合成门店` / `E2E02D合成门店`）+ 1 个 NULL。

**一条订单快照无法确定 `poi_code → poi_name`。** 且 `poi_code` 当前只有 1 个取值，无维度区分度。E4-01 已据此否决门店维，本任务**不重新引入**。

---

## 4. 当前订单数据能否支撑 DWS 的判断

### 4.1 结论：**能支撑一个最小场景；但样本不足以验证多维度/多周期汇总**

| 判断项 | 结论 | 依据 |
|---|---|---|
| 是否存在可用于汇总的可靠业务字段 | **是，但仅限「订单数 + 状态」** | `order_id`（业务自然键，去重依据）、`order_status`（标准化状态）、`status_mapping_evidence`/`business_usable`（可用性闸门）、`order_created_at`（日期分桶） |
| 订单状态能否通过 DIM 正确识别 | **是** | DIM 覆盖 {2,4}，与 DWD 全部 `raw_status` 完全匹配 |
| 是否存在重复数据 | **是，且严重** | 5 行 DWD 仅 2 个订单；4 行为同一 ODS 行重复转换（§3.3） |
| 是否存在缺失数据 | **是** | 4 个 ODS 订单无 DWD 行（§3.5） |
| 业务语义是否有无法确认项 | **是** | `raw_status=2` 语义 `CONFLICT`，`business_usable=false`；`payType` 无已验证映射 |
| 样本是否足以验证最小汇总 | **仅够「最小」** | 2 个订单、1 个日期、2 个状态、1 个门店；无跨日、无状态流转、无多门店 |

### 4.2 样本的关键局限（必须写入口径，不得回避）

1. **无状态流转**：每个 `order_id` 只有 1 个 `distinct raw_status`（ODS 每单 1 行）。因此**无法验证「订单最新状态」语义**——去重逻辑在当前数据上恰好不改变任何状态结论，测不出正确性。
2. **单日**：全部订单 `order_created_at` 落在 `2026-12-23`。日期维度**有结构无区分度**。
3. **金额不可信**：`raw_status=2` 的订单 `online_payment_cent` 等 4 个分值列全为 NULL，且金额语义未经业务确认（`total_amount_yuan` 是订单总额，**不是实收**）。
4. **重复行会污染朴素计数**：直接 `COUNT(*)` 得 5，真实订单数 2。**DWS 若不做去重就是错的**。

### 4.3 明确拒绝的指标（附理由）

| 拒绝的指标 | 理由 |
|---|---|
| 金额类（GMV / 实收 / 客单价） | `total_amount_yuan` 是订单总额非实收；4 个分值列在关键订单上为 NULL；金额语义未经业务确认。任务明确「不得把未经验证的金额字段当作可靠指标」 |
| 「待接单订单数」 | `raw_status=2` 语义 `CONFLICT`，任务明确「不得把状态码 2 推断成待接单」。任何把 2 计入「待接单」的设计都违反此约束 |
| 门店维度汇总 | `poi_code → poi_name` 不成立（§3.8）；且仅 1 个 `poi_code` 无区分度 |
| 商品维度汇总 | DWD 无商品明细，仅 `item_count`（件数）。任务明确禁止擅自补充商品维度 |
| 订单转化率 / 完成率 | 需状态流转序列，当前数据每个订单只有 1 个状态观测 |
| 支付/退款相关汇总 | 超出本阶段范围（任务明确禁止） |

---

## 5. 最小业务场景及选择理由

### 5.1 选定场景

> **按统计日期汇总的订单数，并按标准化订单状态与状态语义可用性拆分。**

即「某一天有多少个订单，其中各状态分别多少，其中多少个状态语义已确认」。

### 5.2 选择理由

1. **有真实数据支撑**：2 个订单、2 个状态、1 个日期，全部字段来自已落库的真实 DWD/DIM 行，无需伪造。
2. **直接可用**：`order_id` 去重 + `order_status` 分组，不依赖任何未验证语义。
3. **强制面对重复问题**：口径必须显式去重，恰好把 §3.3 的缺陷暴露在设计层而非掩盖。
4. **尊重状态证据纪律**：同时输出「状态语义可用 / 不可用」拆分，使 `UNVERIFIED` 不会被下游误当业务状态——这是 DIM 存在的意义。
5. **不引入禁止维度**：不涉及门店、商品、支付、退款、金额。
6. **可验证**：期望值可手算（见 §10.3），验收判定明确。

### 5.3 为什么采用「宽表（按状态透视成列）」而非「长表（一行一状态）」

这是本设计**唯一影响形态的关键决策**，由平台硬约束推导而来：

`ClaimOutputContentParser` 强制 **一次 Claim 恰好一行**：

```
OUTPUT_MUST_CONTAIN_EXACTLY_ONE_ROW
```

且 `ClaimOutputTypeWriter.read()`、`DorisPhysicalOutputVerifier`（`RESULT_AMBIGUOUS`）、Manifest `rowCount` 均按「Claim 四元组 → 恰好一行」成立。

| 方案 | 每次 Claim 行数 | 是否满足平台约束 | 任务数 | 结论 |
|---|---|---|---|---|
| 长表（`stat_date × order_status` 一行） | 1 | ✅ | **每个状态值一个任务**（当前 2 个） | 可行但任务数随状态枚举增长 |
| **宽表（`stat_date` 一行，状态透视成列）** | **1** | ✅ | **每天一个任务**（当前 1 个） | **推荐** |

宽表方案下「一个 Claim = 一个统计日 = 恰好一行」，与平台约束天然吻合，且是 DWS/ADS 层的标准宽表形态。

**代价（须接受）**：状态枚举被固化为列。新增状态值需**新建 datasetId**（Contract Digest 不可原地升级，见指南 §3.1）。因状态枚举由 `MeituanOrderStatusMapping` 封闭定义（`ACCEPTED`/`COMPLETED`/`CANCELLED`/`UNVERIFIED`/`UNKNOWN`），该代价可控。

---

## 6. 统计口径和数据粒度

### 6.1 数据粒度

> **一行 = 一个统计日期（`stat_date`，UTC）的订单汇总。**

### 6.2 统计口径（逐条可执行）

| 编号 | 规则 | 说明 |
|---|---|---|
| R1 | 事实来源**仅** `dwd_meituan_order` | 不以 ODS 为事实来源（ODS 是原始报文层，无标准化状态） |
| R2 | 统计日期 `stat_date = SUBSTR(order_created_at, 1, 10)` | `order_created_at` 为 ISO-8601 UTC 文本；取前 10 位得 `YYYY-MM-DD` |
| R3 | **去重键 = `order_id`**，取「最新观测」 | 按 `source_event_at DESC, source_task_id DESC, task_id DESC` 排序取 `rn=1`；三级排序保证**确定性**（不依赖数据库物理顺序） |
| R4 | 订单数按去重后的 `order_id` 计数 | **严禁**用 DWD 行数当订单数 |
| R5 | 状态归属取去重后该行的 `order_status` | 不使用去重前的任一行 |
| R6 | `business_usable` 由 DIM 按 `raw_status` 关联取得 | DIM 多行时取最高 `mapping_rule_version`；**DIM 无匹配则 fail-closed 取 `false`** |
| R7 | 状态分桶固定 5 个 | `ACCEPTED` / `COMPLETED` / `CANCELLED` / `UNVERIFIED` / `UNKNOWN`；落在枚举外的计为 `UNKNOWN` 并记录异常日志 |
| R8 | 恒等式必须成立 | `order_count_total = accepted + completed + cancelled + unverified + unknown`；`business_usable + not_business_usable = total` |
| R9 | 金额一律不参与 | 本期无任何金额列 |
| R10 | 覆盖范围 = **DWD 已覆盖的订单** | 当前仅 2 个订单；4 个 ODS-only 订单不在统计内（§3.5）。此限制写入表 COMMENT |

### 6.3 重复数据处理策略（三层，缺一不可）

| 层 | 策略 | 目的 |
|---|---|---|
| **L1 查询去重** | R3 的 `ROW_NUMBER() OVER (PARTITION BY order_id ORDER BY …)` | 消除同订单多观测，保证订单数正确 |
| **L2 显式暴露** | 输出 `dwd_row_count`（去重前行数）与 `order_count_total`（去重后） | 让「5 行 vs 2 单」的重复**可见而非被掩盖**；差值即重复规模 |
| **L3 消费方去重** | 平台无跨 Claim upsert，同一 `stat_date` 可因重跑产生多行 | ~~消费方按 `stat_date` 取**最大 `claim_generation`，再取最大 `task_id`** 的那一行~~ **已作废（E5-03）**：`claim_generation` 只在同一 work_item 内递增，不能跨 work_item 比较；`task_id` 是随机 UUID，不代表执行时间顺序。当前不存在可靠的跨独立运行结果排序依据，不得判定「最新行」 |

> **E5-03 订正**：上表 L3 原规则已作废，统一表述见 [E5-03](E5-03-order-dws-dedup-rule-correction.md)。`aggregate_rule_version` 不同不得比较这一约束继续有效。

**L3 是平台约束的必然结果，不是设计偷懒。** `ClaimOutputTypeWriter` 明确「`insert()` 只做精确插入，不实现存在则更新」，因此 DWS 与 DWD 一样无法在物理层对业务键做 upsert。

### 6.4 适用范围与不适用范围

**适用**：单日内按状态看订单量的趋势；识别「多少订单的状态语义尚不可信」。

**不适用**：金额/GMV 分析；门店或商品分析；订单状态流转/转化率；跨口径（不同 `aggregate_rule_version`）的时间序列对比；作为「全量订单」口径（仅覆盖 DWD 已覆盖部分）。

---

## 7. DWS 表结构设计

### 7.1 命名

| 项目 | 值 |
|---|---|
| 物理表 | `dws_meituan_order_status_daily` |
| datasetId | `dataset.example.dws-meituan-order-status-daily` |
| contractId | `example.dws-meituan-order-status-daily` |
| contractVersion / queryVersion | `v1` |
| schemaVersion | `dws-meituan-order-status-daily-v1` |
| logicalObjectId | `dws-meituan-order-status-daily` |
| Storage Profile | `doris-example-dws-meituan-order-status-daily-v1` |
| output_type | `DWS_MEITUAN_ORDER_STATUS_DAILY_V1` |
| taskType | `MEITUAN_ORDER_DWS_DAILY_AGGREGATE` |
| queryId | `dws-meituan-order-status-daily.search` |

### 7.2 字段定义（17 列）

| # | 字段 | 类型 | NULL | 角色 | 业务含义 | 示例 |
|---|---|---|---|---|---|---|
| 1 | `task_id` | `VARCHAR(128)` | NOT NULL | KEY | 生成该 DWS 行的 Claim 任务 ID | `b53849cefd1247759561922736400af9` |
| 2 | `attempt_id` | `VARCHAR(128)` | NOT NULL | KEY | Claim 执行尝试 ID | `9fb27a588d624e1892d4205d10ddebf5` |
| 3 | `fencing_token` | `BIGINT` | NOT NULL | KEY | 防脑裂令牌，>0 | `1` |
| 4 | `claim_generation` | `BIGINT` | NOT NULL | KEY | Claim 代次，>0 | `1` |
| 5 | `stat_date` | `VARCHAR(10)` | NOT NULL | VALUE | 统计日期，UTC，`YYYY-MM-DD` | `2026-12-23` |
| 6 | `aggregate_rule_version` | `VARCHAR(64)` | NOT NULL | VALUE | 汇总规则版本，口径变化必须提升 | `meituan-order-dws-daily/v1` |
| 7 | `dwd_row_count` | `BIGINT` | NOT NULL | VALUE | 参与汇总的 **DWD 行数（去重前）** | `5` |
| 8 | `order_count_total` | `BIGINT` | NOT NULL | VALUE | 去重后订单数 | `2` |
| 9 | `order_count_accepted` | `BIGINT` | NOT NULL | VALUE | `order_status=ACCEPTED` 的订单数 | `1` |
| 10 | `order_count_completed` | `BIGINT` | NOT NULL | VALUE | `order_status=COMPLETED` | `0` |
| 11 | `order_count_cancelled` | `BIGINT` | NOT NULL | VALUE | `order_status=CANCELLED` | `0` |
| 12 | `order_count_unverified` | `BIGINT` | NOT NULL | VALUE | `order_status=UNVERIFIED`（语义冲突，**不是待接单**） | `1` |
| 13 | `order_count_unknown` | `BIGINT` | NOT NULL | VALUE | `order_status=UNKNOWN` | `0` |
| 14 | `order_count_business_usable` | `BIGINT` | NOT NULL | VALUE | `business_usable=true` 的订单数 | `1` |
| 15 | `order_count_not_business_usable` | `BIGINT` | NOT NULL | VALUE | `business_usable=false` 的订单数 | `1` |
| 16 | `latest_observation_at` | `VARCHAR(32)` | **NULL** | VALUE | 该日参与汇总订单的**最晚** `source_event_at`；无订单时为 NULL | `2026-12-23T05:17:06Z` |
| 17 | `source_evidence_digest` | `CHAR(64)` | NOT NULL | VALUE | 贡献行 Claim 四元组按字典序拼接后的 SHA-256（小写十六进制），用于审计可复现 | `a3f1…`（64 位） |

**设计说明**

- 第 1–4 列为 Claim 四元组，是**物理身份**（Doris `UNIQUE KEY` 必须以其开头且顺序一致），与 DWD/DIM 完全一致。
- `stat_date` 是**业务粒度**，但只是 VALUE 列——因为物理唯一性由 Claim 四元组承担。这是平台约束的直接体现，消费方需按 L3 规则去重。
- 唯一可空列仅 `latest_observation_at`（无订单的日期无观测时间）。**必须**同时满足：`ClaimOutputSchema.Column.nullable=true`、DDL 声明 `NULL`、Writer 覆盖 `nullableColumns()`、使用 `canonicalBytesNullable`、Reader 用 `getObject(..., String.class)` 且避免 `Map.copyOf`（指南 §3.6）。
- 无金额列，无门店列，无商品列，无支付/退款列。

### 7.3 表级 COMMENT

```
美团订单按日状态汇总表（示例数据集，DWS 层）。一行代表一个统计日期（stat_date，UTC）的订单汇总：
订单数按 order_id 去重后统计，dwd_row_count 保留去重前的 DWD 行数以便观察重复规模（同一 ODS 行可能被多次 Claim 重复转换，
因此 dwd_row_count 通常大于 order_count_total，二者不可混用）。状态分桶固定为 ACCEPTED/COMPLETED/CANCELLED/UNVERIFIED/UNKNOWN；
UNVERIFIED 表示美团 status=2 与官方 441 文字冲突、业务语义未确认，绝不等于「待接单」，下游必须结合 order_count_business_usable 判断。
本表不含任何金额指标（金额语义未经业务确认），不含门店与商品维度。统计范围仅为 DWD 已覆盖的订单，不等于全量订单。
物理行由 Claim 四元组唯一标识，同一 stat_date 可能因重跑存在多行，~~消费方应取最大 claim_generation（再取最大 task_id）的那一行，~~
且不得跨 aggregate_rule_version 比较。
```

> **E5-03 订正**：上面这段表级 COMMENT 中的去重句已作废（保留删除线仅为记录当时草案）。`claim_generation` 不可跨 work_item 比较，`task_id` 不构成时间序，当前不存在可靠的跨独立运行结果排序依据。当前生效表述见 `deploy/compose/doris/dws_meituan_order_status_daily.sql` 与 [E5-03](E5-03-order-dws-dedup-rule-correction.md)。

### 7.4 Doris DDL 设计

```sql
-- MTX Data Platform DWS Meituan order daily status summary (Developer Edition example, E5-01-02).
-- Scope is restricted to data_platform_poc; never apply to legacy trade_warehouse.
--
-- Business grain: one row = one statistical date (UTC).
-- Physical identity: one row belongs to one immutable Worker Claim identity, because the
-- platform write path is "exactly one row per Claim" and performs no cross-Claim upsert.
-- Consumers MUST deduplicate by stat_date (max claim_generation, then max task_id).
-- ^^^ [E5-03 订正] 上一行规则已作废：claim_generation 不可跨 work_item 比较，task_id 是随机 UUID，
--     不代表执行时间顺序。当前不存在可靠的跨独立运行结果排序依据。生效表述见 E5-03 与当前 DDL。
--
-- Deduplication discipline (critical):
--   * order_count_* count DISTINCT order_id after keeping the latest observation per order.
--   * dwd_row_count is the PRE-deduplication DWD row count. It is deliberately exposed so
--     that duplicate transformation of the same ODS row stays visible instead of hidden.
--   * Never treat dwd_row_count as the order count.
--
-- Status discipline: UNVERIFIED means Meituan status=2 contradicts the official 441 text and
-- its business meaning is unconfirmed. It must never be read as "pending acceptance".
-- order_count_business_usable / order_count_not_business_usable expose that split explicitly.
--
-- Deliberately absent: no amount columns (amount semantics are unverified), no poi dimension
-- (poi_code -> poi_name does not hold), no product dimension, no payment/refund linkage.
--
-- Coverage: only orders already covered by DWD. ODS-only orders are not counted.
CREATE TABLE IF NOT EXISTS data_platform_poc.dws_meituan_order_status_daily (
    task_id                          VARCHAR(128) NOT NULL COMMENT '生成该 DWS 行的 Worker Claim 任务 ID，Claim 四元组之一。示例：b53849cefd1247759561922736400af9',
    attempt_id                       VARCHAR(128) NOT NULL COMMENT '生成该 DWS 行的执行尝试 ID，Claim 四元组之一。示例：9fb27a588d624e1892d4205d10ddebf5',
    fencing_token                    BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1',
    claim_generation                 BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1',
    stat_date                        VARCHAR(10) NOT NULL COMMENT '统计日期，UTC，格式 YYYY-MM-DD，由 DWD 的 order_created_at 前 10 位派生。它是本表的业务粒度。示例：2026-12-23',
    aggregate_rule_version           VARCHAR(64) NOT NULL COMMENT '汇总规则版本。口径（去重键、状态分桶、日期派生方式）变化时必须提升，便于下游识别历史行使用的规则。示例：meituan-order-dws-daily/v1',
    dwd_row_count                    BIGINT NOT NULL COMMENT '参与本次汇总的 DWD 物理行数（去重前）。同一 ODS 行可能被多次 Claim 重复转换，因此该值通常大于 order_count_total，二者不可混用，也不得当作订单数。示例：5',
    order_count_total                BIGINT NOT NULL COMMENT '去重后的订单数，按 order_id 去重并保留每个订单最新观测后计数。示例：2',
    order_count_accepted             BIGINT NOT NULL COMMENT '标准化状态为 ACCEPTED（商家已接单，官方 441 文字明确列出）的订单数。示例：1',
    order_count_completed            BIGINT NOT NULL COMMENT '标准化状态为 COMPLETED（已完成，官方 441 文字明确列出）的订单数。示例：0',
    order_count_cancelled            BIGINT NOT NULL COMMENT '标准化状态为 CANCELLED（已取消，官方 441 文字明确列出）的订单数。示例：0',
    order_count_unverified           BIGINT NOT NULL COMMENT '标准化状态为 UNVERIFIED 的订单数。该状态对应美团 status=2，与官方 441 文字冲突、业务语义未确认，绝不等于「待接单」，不得据此判断订单进度。示例：1',
    order_count_unknown              BIGINT NOT NULL COMMENT '标准化状态为 UNKNOWN（官方文字未列出的取值）的订单数。示例：0',
    order_count_business_usable      BIGINT NOT NULL COMMENT '状态语义已确认（status_mapping_evidence=VERIFIED_OFFICIAL，business_usable=true）的订单数，可直接用于业务决策。示例：1',
    order_count_not_business_usable  BIGINT NOT NULL COMMENT '状态语义未确认（CONFLICT 或 UNKNOWN）的订单数，不得用于业务决策。与 order_count_business_usable 之和等于 order_count_total。示例：1',
    latest_observation_at            VARCHAR(32) NULL COMMENT '该统计日参与汇总订单中最晚的来源事件时间，ISO-8601 UTC 文本。可为 NULL 表示该日无任何订单。示例：2026-12-23T05:17:06Z',
    source_evidence_digest           CHAR(64) NOT NULL COMMENT '贡献行的 Claim 四元组按字典序拼接后的 SHA-256（64 位小写十六进制），用于审计复现本次汇总的来源集合。示例：3f9a1c2b4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
DISTRIBUTED BY HASH(task_id) BUCKETS 1
COMMENT '美团订单按日状态汇总表（示例数据集，DWS 层）。一行代表一个统计日期（stat_date，UTC）的订单汇总：订单数按 order_id 去重后统计，dwd_row_count 保留去重前的 DWD 行数以便观察重复规模（同一 ODS 行可能被多次 Claim 重复转换，因此 dwd_row_count 通常大于 order_count_total，二者不可混用）。状态分桶固定为 ACCEPTED/COMPLETED/CANCELLED/UNVERIFIED/UNKNOWN；UNVERIFIED 表示美团 status=2 与官方 441 文字冲突、业务语义未确认，绝不等于「待接单」，下游必须结合 order_count_business_usable 判断。本表不含任何金额指标（金额语义未经业务确认），不含门店与商品维度。统计范围仅为 DWD 已覆盖的订单，不等于全量订单。物理行由 Claim 四元组唯一标识，同一 stat_date 可能因重跑存在多行，消费方应取最大 claim_generation（再取最大 task_id）的那一行，且不得跨 aggregate_rule_version 比较。'
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
```

> **E5-03 订正**：上述草案 DDL 中的表级 `COMMENT` 仍含已作废的去重句（保留原文以便追溯）。当前生效表述见 `deploy/compose/doris/dws_meituan_order_status_daily.sql` 与 [E5-03](E5-03-order-dws-dedup-rule-correction.md)。

> **待验证**：`source_evidence_digest` 要求 Executor 对贡献行集合做稳定排序后计算 SHA-256。排序键必须完全确定（建议 `task_id, attempt_id, fencing_token, claim_generation` 字典序），否则同一数据重跑会产生不同摘要。E5-01-02 需以测试固定该行为。

---

## 8. 转换逻辑设计

### 8.1 DWD / DIM → DWS 转换关系

```
dwd_meituan_order                     dim_meituan_order_status
   │  (按 stat_date 过滤)                 │  (按 raw_status 关联)
   │                                     │
   ├─ ROW_NUMBER() OVER (PARTITION BY order_id
   │      ORDER BY source_event_at DESC,
   │               source_task_id DESC,
   │               task_id DESC) = 1
   │  → 每订单最新观测
   │                                     │
   └──────────────┬──────────────────────┘
                  │  LEFT JOIN ON raw_status
                  ▼
          聚合 (GROUP BY stat_date)
                  │
                  ▼
      dws_meituan_order_status_daily
                (1 行 / 统计日)
```

### 8.2 聚合 SQL（逻辑口径，供 Executor 的领域服务实现）

```sql
WITH latest_per_order AS (
    SELECT order_id,
           raw_status,
           order_status,
           status_mapping_evidence,
           source_event_at,
           task_id, attempt_id, fencing_token, claim_generation,
           SUBSTR(order_created_at, 1, 10) AS stat_date,
           ROW_NUMBER() OVER (
               PARTITION BY order_id
               ORDER BY source_event_at DESC, source_task_id DESC, task_id DESC
           ) AS rn
    FROM data_platform_poc.dwd_meituan_order
    WHERE SUBSTR(order_created_at, 1, 10) = ?      -- 绑定参数，不接受拼接
),
dim_latest AS (
    SELECT raw_status, business_usable,
           ROW_NUMBER() OVER (PARTITION BY raw_status
                              ORDER BY mapping_rule_version DESC) AS rn
    FROM data_platform_poc.dim_meituan_order_status
),
joined AS (
    SELECT l.order_id, l.order_status,
           COALESCE(d.business_usable, FALSE) AS business_usable
    FROM latest_per_order l
    LEFT JOIN dim_latest d
           ON d.raw_status = l.raw_status AND d.rn = 1
    WHERE l.rn = 1
)
SELECT
    COUNT(*)                                                              AS order_count_total,
    SUM(CASE WHEN order_status = 'ACCEPTED'   THEN 1 ELSE 0 END)          AS order_count_accepted,
    SUM(CASE WHEN order_status = 'COMPLETED'  THEN 1 ELSE 0 END)          AS order_count_completed,
    SUM(CASE WHEN order_status = 'CANCELLED'  THEN 1 ELSE 0 END)          AS order_count_cancelled,
    SUM(CASE WHEN order_status = 'UNVERIFIED' THEN 1 ELSE 0 END)          AS order_count_unverified,
    SUM(CASE WHEN order_status = 'UNKNOWN'    THEN 1 ELSE 0 END)          AS order_count_unknown,
    SUM(CASE WHEN business_usable             THEN 1 ELSE 0 END)          AS order_count_business_usable,
    SUM(CASE WHEN NOT business_usable         THEN 1 ELSE 0 END)          AS order_count_not_business_usable
FROM joined;
```

`dwd_row_count` 与 `latest_observation_at`、`source_evidence_digest` 需额外一次查询（同一 `stat_date` 的原始行数 / `MAX(source_event_at)` / 贡献四元组集合）。

**安全约束**：`stat_date` 必须作为**绑定参数**，不得拼接进 SQL；表名与列名在代码中固定，与 `OdsRowReader` 同一纪律。

### 8.3 Executor 与 Writer 最小实现方案

#### 8.3.1 分层的必要性（平台硬约束）

DWS 必须读**多条** DWD 行，而现有输入通道只能给**一条**：

| 约束 | 证据 | 后果 |
|---|---|---|
| `OdsRowReader.readOne` 按 Claim 四元组读**恰好一行**，0 行/多行均报错 | `ODS_ROW_NOT_FOUND` / `ODS_ROW_AMBIGUOUS` | 无法用现有通道批量读 DWD |
| `OdsRowReference.ALLOWED_TABLE` 只允许 `ods_meituan_order` | `Pattern.compile("^(ods_meituan_order)$")` | 现有 scheme **无法指向** `dwd_meituan_order` |
| `WorkerExecutionRunner.resolveInputs` 按**第一个** inputRef 的 scheme 选一个解析器 | 代码固定两分支 | 新增 scheme 必须改这里（平台代码） |
| `inputRefs` 不得为空 | `payload.inputRefs() == null \|\| isEmpty()` → invalid | 不能只靠 `resourceRefs` 传参 |

因此 Executor 需要一个**受控的批量读取领域服务**——这正是指南 §5.1.1 允许的形态（「注入无状态领域服务，由领域服务内部持有数据访问组件」）。**不新建框架，不新增 SPI。**

#### 8.3.2 三个组件

| 组件 | 职责 | 是否平台代码 |
|---|---|---|
| `MeituanOrderDwsAggregateExecutor` | 校验窗口参数、调用领域服务、产出**恰好一行**、校验恒等式 | 否（业务代码） |
| `DwdOrderAggregationSource` | 只读领域服务：持有 `JdbcTemplate`，执行 §8.2 SQL，返回聚合结果；封装 SQL/连接/事务 | 否（业务代码） |
| `DwsWindowReference` + `DwsWindowInputResolver` | 新增 `dws-window://{statDate}` 输入引用与解析器，把统计日交给 Executor | **是（worker-runtime）** |

**为什么必须新增输入 scheme**：`inputRefs` 不能为空，而现有两个 scheme（`ingestion-record://`、`ods-row://`）语义都不适用。沿用 E3-01 引入 `ods-row://` 的同一模式，是最小且已被验证过的扩展路径。

`DwsWindowReference` 设计要点（与 `OdsRowReference` 同构）：

- 格式：`dws-window://{statDate}`，`statDate` 必须匹配 `^\d{4}-\d{2}-\d{2}$` 且是合法日历日。
- `version` 语义：窗口定义的摘要（建议 `sha256("meituan-order-dws-daily/v1|" + statDate)`），供 `inputRefs[].version` 固定，防止执行期窗口被替换。
- 无表名段 → 不引入新的表名注入面。

`WorkerExecutionRunner.resolveInputs` 增加一个分支（约 3 行）：识别 `dws-window://` → 交给 `DwsWindowInputResolver`。**这是本设计对平台代码的改动之一，必须在 E5-01-02 明确批准。**

#### 8.3.3 Executor 职责边界（遵循既有纪律）

✅ 允许：校验 `statDate` 合法、调用 `DwdOrderAggregationSource`、校验 R8 恒等式、序列化输出。
❌ 禁止：注入 `DataSource`/`Connection`/`JdbcTemplate`、拼接 SQL、写物理表、推进发布状态、接触 Claim 凭证。
输入非法返回 `WorkerExecutionResult.failed(category, safeErrorCode)`，不抛异常。

#### 8.3.4 输出类型 Writer

`DwsMeituanOrderStatusDailyOutputTypeWriter implements ClaimOutputTypeWriter`：

- `schema()` → `DwsMeituanOrderStatusDailyRow.SCHEMA`
- `nullableColumns()` → `Set.of("latest_observation_at")`
- `parse()` → `ClaimOutputContentParser.parseSingleRowWithNullables(...)`（因有可空列）
- `read()` / `insert()` / `physicalLocator()` → 与 `DwdMeituanOrderOutputTypeWriter` 结构对称，locator 形如 `doris://data_platform_poc/dws_meituan_order_status_daily/{taskId}/{attemptId}/{fencingToken}/{claimGeneration}`

`DorisDwsMeituanOrderStatusDailyWriter`：表名/列名硬编码，`INSERT` 17 列，`read()` 按 Claim 四元组，可空列用 `setObject(index, null)` / `getObject(..., String.class)`。

**Bean 注册**：`DorisWorkerOutputConfiguration` 加 2 个 `@Bean`（`dorisDwsMeituanOrderStatusDailyWriter`、`dwsMeituanOrderStatusDailyOutputTypeWriter`）。

### 8.4 Dataset Definition 与查询契约设计

`DwsMeituanOrderStatusDailyReadModel`（与 `DwdMeituanOrderReadModel` 同构）：

- 17 个 `FieldDefinition`：`task_id` 等 4 个 Claim 列**不暴露**为业务字段（与 DWD/DIM 一致，DWD 也只在物理层保留）；对外字段为 `stat_date`、`aggregate_rule_version`、7 个计数、`latest_observation_at`、`source_evidence_digest`。
- 类型映射：计数列 → `LogicalType.LONG`；`stat_date`/`aggregate_rule_version`/`latest_observation_at`/`source_evidence_digest` → `STRING`；`latest_observation_at` 声明 `nullable=true`。
- `QueryCapability`：仅开放 `stat_date` 的 `EQUALS` 过滤（与 DWD 只开放 `order_id`、DIM 只开放 `raw_status` 的策略一致）；其余字段仅可投影。**不开放排序**（`sortable=false`），因 `ADR-0008` 稳定分页能力未实现。
- `CompatibilityDeclaration` 必须写明：本表为 DWD 已覆盖订单的口径、`dwd_row_count` 不是订单数、`UNVERIFIED ≠ 待接单`、需按 `stat_date` 去重、无金额语义。
- 契约必须返回 `Status.DRAFT`，Digest 由 `DatasetReadContractDigestCalculator` 计算后回填（指南 §3.3）。

`QueryDefinition`：`dws-meituan-order-status-daily.search` / `v1`，投影全部业务字段，参数 `statDate`（`STRING`，可选，maxLength=10），过滤模板 `stat-date-equals`，`maxFilterCount=1`，`PagePolicy(10, 100)`，`ExecutionLimits(100, 10_000, 1, 0)`。

`DwsMeituanOrderStatusDailyDatasetDefinition implements BusinessDatasetDefinition` + 在 `META-INF/services/...BusinessDatasetDefinition` **追加一行**。

---

## 9. 现有平台能力复用清单

**不新建框架。以下全部复用，零改动：**

| 能力 | 复用方式 | 改动 |
|---|---|---|
| Manifest 登记 | `ManifestRegistrationService` + `LocalWorkerManifestWriter.writeClaimRowManifest`（默认 `rowCount=1`） | 无 |
| Validation | `PhysicalOutputIntegrityV2ValidationRule` + 固定规则集 `DATA_PLATFORM_POC/2` | 无 |
| Publication / Pointer | `DatasetPublicationPreparationService` + `DatasetPublicationService` | 无 |
| Data Service 查询 | `QueryExecutionService` + `PhysicalReaderRegistry` + `MockPhysicalReader`（过滤/排序/分页复用） | 无 |
| Gateway 路由 | `/api/datasets/*/queries/*/versions/*/execute` 通配 | 无 |
| 契约登记与启动校验 | `DatasetCatalog` + `platform.poc.bootstrap.enabled=true` | 无 |
| 输出类型分派 | `WorkerOutputTypeRegistry` 按 `output_type` 查表 | 无（仅注册新 Bean） |
| Claim 幂等与写后读回 | `DorisWorkerOutputWriterAdapter`（已存在，无需改） | 无 |
| 状态映射规则 | `MeituanOrderStatusMapping` / `MeituanOrderStatusDimension` | 无（DWS 直接复用，不重写映射） |

**必须改动的平台代码（3 处，已知且必须批准）：**

| # | 位置 | 改动 | 性质 |
|---|---|---|---|
| 1 | `WorkerExecutionRunner.resolveInputs` | 增加 `dws-window://` 分派分支 | 新输入通道（沿用 `ods-row://` 先例） |
| 2 | `DorisPhysicalLocators` | `ALLOWED_TABLES` 加 `dws_meituan_order_status_daily` | 指南 §9 已记录的既有技术债 |
| 3 | `DorisPhysicalOutputVerifier` | 增加 `verifyDwsMeituanOrderStatusDaily` 分支 | 同上（第 4 处按表复制，债务加重） |

> 第 2、3 项是**指南 §9 明确记录的未抽象技术债**：「Platform Management 物理核验按表硬编码……截至 `ods_meituan_order` 已有三处按表复制」。本任务**不抽象** `DorisPhysicalOutputVerifier`（任务明确禁止），只做第 4 次复制并如实记录债务加重。

---

## 10. 最小测试方案

### 10.1 单元测试（无外部依赖）

| 测试类 | 覆盖点 |
|---|---|
| `DwsMeituanOrderStatusDailyRowTest` | 17 列构造校验；`canonicalBytes()` 稳定性；可空列 `latest_observation_at` 为 NULL 时摘要正确；计数为负时拒绝；`stat_date` 格式校验 |
| `MeituanOrderDwsAggregateExecutorTest` | **恒等式 R8**（`total = 5 状态之和`、`business_usable + not = total`）；非法 `statDate` 返回 failed 而非抛异常；**恰好一行**输出；空结果日（0 订单）行为 |
| `DwsWindowReferenceTest` | 格式解析；非法日期拒绝；非法字符拒绝；`version` 确定性 |
| `DwdOrderAggregationSourceTest`（Mock `JdbcTemplate`） | SQL 绑定参数；去重 `ROW_NUMBER` 排序键；DIM 未命中时 fail-closed 为 `business_usable=false` |
| `DwsMeituanOrderStatusDailyOutputTypeWriterTest` | 严格列集；可空列解析；`output_type` 不匹配拒绝 |
| `DwsMeituanOrderStatusDailyReadModelTest` | Digest 稳定；契约非 DRAFT 时 Catalog 拒绝；`stat_date` 仅开放 `EQUALS` |

### 10.2 契约测试（关键，防「Executor 真实输出 ≠ 生产解析器」）

参照 E2-02-03 的教训：**必须有测试把 Executor 的真实输出字节喂给生产解析器**。

`DwsOutputContractTest`：Executor 产出 → `DwsMeituanOrderStatusDailyOutputTypeWriter.parse()` → 断言成功且字段逐一相等。

**特别断言**：所有计数列必须以 **JSON 字符串**输出（解析器只接受 `textual` 值）——这是 E2-02-03 与 E3-01 已两次踩过的坑。

### 10.3 集成测试（`DORIS_IT_ENABLED=true` 门控）

`DorisDwsMeituanOrderStatusDailyWriterAdapterIntegrationTest`：真实写入 → 读回确认 → 同 Claim 重试幂等 → 不同内容冲突拒绝（`OutputConflictException`）。
`DorisDwsMeituanOrderStatusDailyPhysicalReaderIntegrationTest`：Manifest 证据核验 + 投影类型一致。
`DorisPhysicalOutputVerifierDwsMeituanOrderStatusDailyTest`：`DESC` 结构核验 + 单行性 + 摘要核验。

### 10.4 期望值（可手算，用于验收对账）

以当前 Dev 数据（2 个订单 / 5 条 DWD 行 / `stat_date=2026-12-23`）为输入：

| 字段 | 期望值 | 推导 |
|---|---|---|
| `stat_date` | `2026-12-23` | 两单 `order_created_at` 均在此日 |
| `dwd_row_count` | **5** | 该日全部 DWD 行 |
| `order_count_total` | **2** | `distinct order_id` |
| `order_count_accepted` | **1** | `E3C-3D8B3C6852ED` |
| `order_count_unverified` | **1** | `E2E02D-FC372791BD4C` |
| `order_count_completed` / `cancelled` / `unknown` | **0 / 0 / 0** | 无对应数据 |
| `order_count_business_usable` | **1** | `ACCEPTED` 行 |
| `order_count_not_business_usable` | **1** | `UNVERIFIED` 行 |
| `latest_observation_at` | `2026-12-23T05:17:06Z` | `MAX(source_event_at)` |

**恒等式校验**：`1+0+0+1+0 = 2` ✅；`1+1 = 2` ✅

该期望值已用 SQL 在 Dev Doris 上实测确认（见 §3.3 与 §4 的聚合查询）。

---

## 11. Dev 环境真实验收方案

### 11.1 前置

1. 建表：`mysql -h 192.168.1.50 -P 9030 -u root < deploy/compose/doris/dws_meituan_order_status_daily.sql`
2. `DESC` 核验必须与 `ClaimOutputSchema` 逐列一致（名称、类型、NULL、KEY 顺序）。
3. **同时**把 DWS DDL 加入 `deploy/dev/doris-poc-schema.sql`（见 §12 风险 R5）。

### 11.2 执行链路（复用现有 7 步内部接口）

| 步骤 | 动作 | 期望 |
|---|---|---|
| 1 | 启动 9 服务（`WORKER_RUNTIME_RUNNER_ENABLED=true`、`DORIS_ENABLED=true`、`PLATFORM_POC_BOOTSTRAP_ENABLED=true`） | 启动日志出现 `Registered Worker Executors: taskTypes=[…, MEITUAN_ORDER_DWS_DAILY_AGGREGATE]` 与 `DWS_MEITUAN_ORDER_STATUS_DAILY_V1` |
| 2 | `POST /internal/tasks`：`taskType=MEITUAN_ORDER_DWS_DAILY_AGGREGATE`，`inputRefs=[{ref:"dws-window://2026-12-23", version:"<sha256>"}]` | 任务创建成功 |
| 3 | Worker 执行 → 写 Doris + Manifest | `dws_meituan_order_status_daily` **恰好 1 行** |
| 4 | `POST /internal/write-intents` → `/manifest` → `/validation`（`ruleSetVersion="2"`） | `validation=PASSED` |
| 5 | `POST /internal/write-intents/{id}/prepare-publication` → `/publications/{id}/publish` | `pointerRevision=1`、`memberCount=1` |
| 6 | `GET /internal/datasets/dataset.example.dws-meituan-order-status-daily/published-version` | 返回 `publicationId` / `datasetVersionId` / `pointerRevision` |
| 7 | `POST /api/datasets/dataset.example.dws-meituan-order-status-daily/queries/dws-meituan-order-status-daily.search/versions/v1/execute`（带 `X-Api-Key`，参数 `statDate=2026-12-23`） | 返回 1 条，字段值与 §10.4 **逐项相等** |

### 11.3 验收判定

- [ ] 物理表恰好 1 行，17 列齐全
- [ ] `order_count_total=2`、`dwd_row_count=5`（**证明去重生效且重复可见**）
- [ ] `order_count_unverified=1` 且**未**计入 `order_count_business_usable`
- [ ] 恒等式 R8 成立
- [ ] Validation PASSED、Pointer 推进、Data Service 可查
- [ ] ODS(6)/DWD(5)/DIM(2) 行数与既有发布状态**未改变**

### 11.4 回归检查（必须）

- [ ] 既有 7 个 dataset 的 Contract Digest 逐字节未变
- [ ] ODS/DWD/DIM 三张表行数不变（6/5/2）
- [ ] 既有 Data Service 查询（`orderId` / `rawStatus`）仍可用

---

## 12. 未解决问题及风险

| # | 风险 | 等级 | 说明与建议 |
|---|---|---|---|
| **R1** | **DWD 存在同 ODS 行的重复转换**（5 行 / 2 单） | **高** | 根因是平台「无跨 Claim upsert」。DWS 只能靠查询去重缓解，不能修复。建议在 E5 之后单独立项评估「DWD 业务键收敛」，不要在本阶段顺手改 |
| **R2** | 样本无状态流转，去重逻辑**测不出正确性** | **高** | 每订单仅 1 个状态观测。当前去重恰好不改变结论。**必须**在 E5-01-02 构造至少 1 个「同订单 2 次不同状态回调」的样本，否则 DWS 核心逻辑未经真实检验 |
| **R3** | 4 个 ODS 订单无 DWD 行 | 中 | DWS 口径仅覆盖 2 单。已写入表 COMMENT；不得宣称「全量订单」 |
| **R4** | 日期为 `VARCHAR` 文本且为 UTC | 中 | `stat_date` 由文本截取，非真正 DATE；UTC 与业务时区（Asia/Shanghai）差 8 小时，跨日边界会错分。**待验证**：业务统计日是否应按本地时区。建议本期先按 UTC 并在口径中声明 |
| **R5** | `deploy/dev/doris-poc-schema.sql` 缺 DWD/DIM 表 | 中 | 实测该文件仅含 4 张表（`poc_events`、`ods_order_poc`、`ods_payment_poc`、`ods_meituan_order`），**DWD/DIM 未纳入**。全新环境无法一键 provision。E5-01-02 应补齐 DWD/DIM/DWS |
| **R6** | 物理核验第 4 次按表复制 | 中 | `DorisPhysicalOutputVerifier` 债务加重。本任务**禁止**抽象，如实记录 |
| **R7** | 宽表状态列固化 | 中 | 新增状态需新建 datasetId（Digest 不可原地升级）。因枚举封闭，可接受；但须在文档写明 |
| **R8** | 文档漂移：`DATA_TRANSFORM` 系列类不存在 | 中 | 指南 §5.1.1 引用的 5 个类全仓 0 处。本设计**未依赖**它们，但该节会持续误导后续开发。建议单独任务修正指南 |
| **R9** | 同 `stat_date` 重跑产生多行 | 中 | 平台无 upsert。已用 L3 消费方去重规则 + `aggregate_rule_version` 缓解；需在查询契约中显式声明 |
| **R10** | `source_evidence_digest` 稳定性 | 低 | 依赖贡献行排序键完全确定。需契约测试固定 |
| **R11** | 无调度能力 | 低 | `services/scheduler` 仅有 `Application.java`，无 XXL-JOB Handler。本期靠手工 `POST /internal/tasks`；按日自动汇总**不在本期范围** |
| **R12** | `payType` 无已验证映射 | 低 | 已排除在 DWS 之外（不建支付方式维度） |

### 12.1 顺带发现的既有文档不一致（非本任务引入，仅记录）

`DwdMeituanOrderRow` 类 Javadoc 声称「DWD 按 `order_id` 收敛为一行」，而 `MeituanOrderDwdExecutor` 的 Javadoc 与实际行为均明确「逐 ODS 行一对一转换，不收敛」。**Row 的 Javadoc 与实现矛盾**，且与 §3.3 的实测数据（同 `order_id` 4 行）直接冲突。建议后续修正 Row Javadoc。

---

## 13. 下一阶段实施任务（E5-01-02）

> 本阶段**不启动** E5-01-02，以下仅为可执行的输入。

### 13.1 最小实现文件清单（14 个新增 + 5 个修改）

**新增（platform-contracts，4）**

1. `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/example/DwsMeituanOrderStatusDailyRow.java`
2. `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/example/DwsMeituanOrderStatusDailyReadModel.java`
3. `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/example/DwsMeituanOrderStatusDailyDatasetDefinition.java`
4. `platform-contracts/src/test/java/com/mtx/dataplatform/contracts/example/DwsMeituanOrderStatusDailyRowTest.java`

**新增（worker-runtime，5）**

5. `services/worker-runtime/.../execution/dws/DwsWindowReference.java`
6. `services/worker-runtime/.../execution/dws/DwsWindowInputResolver.java`
7. `services/worker-runtime/.../execution/dws/DwdOrderAggregationSource.java`
8. `services/worker-runtime/.../execution/executor/MeituanOrderDwsAggregateExecutor.java`
9. `services/worker-runtime/.../execution/output/DorisDwsMeituanOrderStatusDailyWriter.java` + `DwsMeituanOrderStatusDailyOutputTypeWriter.java`（同包两文件）

**新增（data-service，1）**

10. `services/data-service/.../queryexecution/reader/DorisDwsMeituanOrderStatusDailyPhysicalReader.java`

**新增（DDL，1）**

11. `deploy/compose/doris/dws_meituan_order_status_daily.sql`

**新增（测试，5）**

12. `MeituanOrderDwsAggregateExecutorTest.java`
13. `DwsWindowReferenceTest.java`
14. `DwdOrderAggregationSourceTest.java`
15. `DwsOutputContractTest.java`（Executor 真实输出 → 生产解析器）
16. `DorisDwsMeituanOrderStatusDailyWriterAdapterIntegrationTest.java`

**修改（5，必须逐项批准）**

17. `platform-contracts/src/main/resources/META-INF/services/com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition`（+1 行）
18. `services/worker-runtime/.../doris/DorisWorkerOutputConfiguration.java`（+2 `@Bean`）
19. `services/worker-runtime/.../execution/WorkerExecutionRunner.java`（`resolveInputs` +1 分支）
20. `services/data-service/src/main/resources/application-dev.yml`（storage-profiles +1 项，**整体替换列表**，须保留全部既有项）
21. `services/platform-management/.../manifest/DorisPhysicalLocators.java`（+1 表）+ `DorisPhysicalOutputVerifier.java`（+1 `verify*` 分支）

**配置/部署（2）**

22. `deploy/dev/doris-poc-schema.sql`（补 DWS；建议同时补 DWD/DIM，见 R5）
23. `services/task-control/src/main/resources/application.yml` 或环境变量：`MEITUAN_ORDER_DWS_DAILY_AGGREGATE` 路由（仅当需要事件驱动时；本期可手工建任务）

### 13.2 实施顺序（建议）

1. 契约层（Row → ReadModel → DatasetDefinition → 注册）→ 跑 `DwsMeituanOrderStatusDailyRowTest` / `DwsMeituanOrderStatusDailyReadModelTest`
2. 输入通道（`DwsWindowReference` + Resolver + Runner 分支）→ 跑 `DwsWindowReferenceTest`
3. 聚合领域服务 + Executor → 跑 `DwdOrderAggregationSourceTest` / `MeituanOrderDwsAggregateExecutorTest` / `DwsOutputContractTest`
4. Writer + Bean 注册 → 跑 `DwsMeituanOrderStatusDailyOutputTypeWriterTest`
5. 建表 + Reader + Platform 核验 → 跑 3 个 Doris 集成测试
6. 发布链路 7 步 + Dev 验收（§11）

### 13.3 E5-01-02 必须先解决的开放问题

| # | 问题 | 需谁决策 |
|---|---|---|
| Q1 | 是否批准新增 `dws-window://` 输入 scheme（改动 `WorkerExecutionRunner`）？替代方案？ | 架构/负责人 |
| Q2 | 统计日按 **UTC** 还是 **Asia/Shanghai**？（影响跨日归属） | 业务 |
| Q3 | 是否接受「宽表 + 状态列固化」而非「长表 + 每状态一任务」？ | 架构/负责人 |
| Q4 | 是否先补一个「同订单多次不同状态回调」样本（R2）再验收？ | 负责人（**建议必须先补**） |
| Q5 | 是否批准第 4 次按表复制物理核验（R6），还是先抽象？ | 负责人（本阶段禁止抽象，故只能复制） |

---

## 14. 范围遵守声明

**本阶段只做只读核验与设计，未产生任何代码/数据变更。**

- ❌ 未修改 Java 代码、SQL/DDL、配置
- ❌ 未修改数据库数据（全部为 `SELECT` / `DESC` / `SHOW`）
- ❌ 未创建数据库表
- ❌ 未启动或重启任何服务（仅用 `nc`/`ping`/`mysql` 只读探测连通性）
- ❌ 未开发 DWS、ADS、Payment、Refund、门店维度、商品维度
- ❌ 未抽象 `DorisPhysicalOutputVerifier`
- ❌ 未实施架构骨架与业务代码分离
- ❌ 未新增 SPI / SDK / 插件框架
- ❌ 未切换分支、未覆盖工作区（`git status --porcelain` 仍为 0 行，仅新增本报告）

**证据性质说明**：§3 全部数据来自 2026-12-23 对 Dev Doris `192.168.1.50:9030` 的只读查询，命令与结果已内联在文中。§5–§13 为**设计建议**，未经验证；标注「待验证」的条目需在 E5-01-02 落实。

**下一阶段起点**：HEAD `f81599ac1ca61eeafcf56ffd924e64a2d4b038b3` + 本报告。
