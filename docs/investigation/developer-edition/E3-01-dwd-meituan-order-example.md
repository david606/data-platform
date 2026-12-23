# E3-01：订单 DWD 最小可运行示例

> 文档类型：**执行记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E2-02-05 交接](../E2-02-05-meituan-ods-example-closeout.md)、[DE-EXAMPLE-01 计划](DE-EXAMPLE-01-plan.md) §5.3
> 状态：**已实现并在真实 dev 环境验证通过**

## 1. 执行前核验

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD（执行前） | `90e7819c4051c5d94e1f02e5c2f9c1b4e1fd856f` |
| 工作区 | 干净 |
| 远端 | 与本地一致 |

### 1.1 关键发现：任务目标链路与现有架构冲突

`DATA_TRANSFORM` **在代码库中不存在**（全仓 0 命中）。现有只有 3 个 taskType：
`PIPELINE_EXECUTION`、`PAYMENT_OBSERVATION`、`MEITUAN_ORDER_OBSERVATION`。

`DE-EXAMPLE-01-plan.md` §5.3 明确记录：

> Executor 只能读「一条 Ingestion 原始报文」，不能读 Doris 表。因此 DWD/DIM/DWS/ADS 这类
> 「多输入、多输出」的分层计算**无法**用现有 Executor 链路表达。

**已取得决策**：采用「新增最小通用 ODS 单行读取能力」的方向，让 DWD Executor 真正从
Doris ODS 读取数据。这是本任务唯一修改平台核心的地方。

---

## 2. 实现的 DWD 订单模型

### 2.1 一条 DWD 记录代表什么

**一个美团订单号在某个观测点的最新已知状态**，由**一条 ODS 物理行**逐字段派生。

**重要限制（必须知情）**：现有「一次 Claim = 一行」约束不允许跨 Claim 聚合，因此当前实现是
**逐 ODS 行一对一转换**——一条 ODS 记录产生一条 DWD 记录。同一订单若被多次回调，会产生多条
DWD 记录（各自对应一次回调）。**「同一订单多回调收敛为一行」未实现**，见 §8 遗留事项。

### 2.2 字段设计（26 列）

| 分组 | 字段 | 来源 | 说明 |
|---|---|---|---|
| Claim 身份（4） | `task_id` / `attempt_id` / `fencing_token` / `claim_generation` | 本次 Claim | UNIQUE KEY |
| 订单标识（2） | `order_id` / `source_app_id` | ODS 透传 | `order_id` 是业务自然键 |
| 门店（2） | `poi_code` / `poi_name` | ODS 透传 | `poi_name` 可空 |
| **状态（3）** | `raw_status` / `order_status` / `status_mapping_evidence` | ODS + 映射 | 见 §2.3 |
| 支付方式（1） | `raw_pay_type` | ODS 透传 | 未标准化 |
| 金额（3+4） | `*_yuan` ×3 / `*_cent` ×4 | ODS 透传 | 元与分不得相加 |
| 数量（1） | `item_count` | ODS 透传 | 商品件数 |
| 时间（3） | `order_created_at` / `source_event_at` / `source_updated_at` | ODS 透传 | ISO-8601 UTC |
| **来源追溯（3）** | `source_task_id` / `source_attempt_id` / `source_raw_payload_sha256` | ODS | 见 §2.4 |

### 2.3 状态：原文与标准化严格分离

| 原值 | 官方 441 文字 | `order_status` | `status_mapping_evidence` |
|---|---|---|---|
| 4 | 商家已接单 | `ACCEPTED` | `VERIFIED_OFFICIAL` |
| 8 | 已完成 | `COMPLETED` | `VERIFIED_OFFICIAL` |
| 9 | 已取消 | `CANCELLED` | `VERIFIED_OFFICIAL` |
| **2** | **未列出（与官方冲突）** | **`UNVERIFIED`** | **`CONFLICT`** |
| 其他 | — | `UNKNOWN` | `UNKNOWN` |

**为什么 `status=2` 不映射为 `PENDING_ACCEPTANCE`**：`DE-EXAMPLE-P1-specification.md` §7.3
明确标注该值 `CONFLICT` 且「本规格不自行解释该语义」。把推断固化成业务事实会让下游无法
区分「已验证」与「猜测」。因此保留 `UNVERIFIED` 并显式输出 `CONFLICT` 证据等级。

**当前真实 ODS 数据的 `raw_status` 均为 `2`，因此 DWD 的 `order_status` 是 `UNVERIFIED`。
这是正确行为，不是缺陷。**

### 2.4 来源追溯

`source_task_id` + `source_attempt_id` 精确指向生成该 DWD 行的 ODS 物理行
（Claim 四元组中的两个字段），`source_raw_payload_sha256` 继续指向 ingestion 原始证据。
**DWD → ODS → 原始报文** 三级追溯完整，不依赖额外映射表。

### 2.5 刻意不设的字段

| 不设 | 原因 |
|---|---|
| `payment_transaction_id` | 美团订单报文无此字段；用 `order_id` 顶替是伪造 |
| 任何退款关联列 | 退款属独立数据集，强行塞入会混淆业务边界 |
| 标准化 `pay_type` | `payType` 的语义映射未验证，保留原文 |

---

## 3. ODS → DWD 的真实代码入口和执行链路

```
POST /internal/tasks (taskType=MEITUAN_ORDER_DWD_TRANSFORM, inputRefs=[ods-row://...])
  ↓
Task Control 创建 Task + Attempt
  ↓
Worker Runner claim
  ↓
WorkerExecutionRunner.resolveInputs(snapshot)          ← 本任务新增的分派点
  ├─ ref 以 ods-row:// 开头 → OdsRowInputResolver
  │    └─ OdsRowReader.readOne(OdsRowReference)        ← 本任务新增的读能力
  │         └─ SELECT ... FROM data_platform_poc.ods_meituan_order
  │              WHERE task_id=? AND attempt_id=? AND fencing_token=? AND claim_generation=?
  │         └─ 手写稳定 JSON + SHA-256，与 inputRef.version 比对
  └─ 其他 → IngestionRawPayloadResolver（既有行为，未改动）
  ↓
MeituanOrderDwdExecutor.execute(context)               ← 本任务新增的 Executor
  └─ 逐字段透传 + 状态映射 + 金额/时间规范化
  ↓
DwdMeituanOrderOutputTypeWriter.parse()                ← 本任务新增的 OutputTypeWriter
  └─ Claim 四元组由 ClaimIdentity 注入
  ↓
DorisDwdMeituanOrderWriter.write()                     ← 本任务新增的 Writer
  └─ INSERT INTO data_platform_poc.dwd_meituan_order
```

### 3.1 新增文件

| 文件 | 作用 |
|---|---|
| `platform-contracts/.../example/DwdMeituanOrderRow.java` | DWD 行契约（26 列 + 规范化） |
| `platform-contracts/.../example/MeituanOrderStatusMapping.java` | 状态映射与证据等级 |
| `platform-contracts/.../ods/OdsRowReference.java` | `ods-row://` 引用格式与安全校验 |
| `worker-runtime/.../execution/ods/OdsRowReader.java` | 按 Claim 四元组读 ODS 一行 |
| `worker-runtime/.../execution/ods/OdsRowInputResolver.java` | 把 ODS 行转为 Executor 输入 |
| `worker-runtime/.../execution/executor/MeituanOrderDwdExecutor.java` | ODS → DWD 转换 |
| `worker-runtime/.../execution/output/DorisDwdMeituanOrderWriter.java` | DWD 物理写入 |
| `worker-runtime/.../execution/output/DwdMeituanOrderOutputTypeWriter.java` | DWD 输出类型 |
| `deploy/compose/doris/dwd_meituan_order.sql` | DWD DDL（26 列全带 COMMENT） |

### 3.2 修改文件

| 文件 | 变更 |
|---|---|
| `WorkerExecutionRunner.java` | 新增 `resolveInputs()` 按 ref scheme 分派；构造器新增 `OdsRowInputResolver` 参数 |
| `DorisWorkerOutputConfiguration.java` | 注册 `DorisDwdMeituanOrderWriter`、`DwdMeituanOrderOutputTypeWriter`、`OdsRowReader` |
| 3 个测试类 | 更新 Runner 构造器调用 |

**未修改**：`IngestionRawPayloadResolver`、`ClaimOutputContentParser`、全局 ObjectMapper、任何既有 DDL。

---

## 4. 新增表、字段及 COMMENT

`deploy/compose/doris/dwd_meituan_order.sql`，26 列，**全部带 COMMENT**（实测
`information_schema` 中 26/26 非空）。

表 COMMENT 说明：一条 DWD 记录是**一条 ODS 行**的 DWD 投影，由同一 Claim 四元组标识；
不包含 ODS 之外的任何事实；状态与金额纪律写在文件头。

字段 COMMENT 要点：

| 字段 | COMMENT 关键内容 |
|---|---|
| `raw_status` | 「逐字保留，不做语义推断。示例：2。下游判断状态应使用 order_status 并参考 status_mapping_evidence」 |
| `order_status` | 完整映射规则 + 「2→UNVERIFIED（与官方文字冲突，不猜测）」 |
| `status_mapping_evidence` | 三个取值及含义 + 「CONFLICT 表示值不可直接用于业务决策」 |
| `total_amount_yuan` | 「单位元…与 *_cent 列为同一笔金额的不同表示，不得相加」 |
| `online_payment_cent` | 「单位分…可为 NULL 表示来源未提供，NULL 不等于 0」 |
| `source_task_id` | 「用于从 DWD 反查 ODS 来源」 |

---

## 5. 测试结果

### 5.1 新增测试

| 测试类 | 项数 | 覆盖重点 |
|---|---|---|
| `MeituanOrderStatusMappingTest` | 5 | 官方值映射、**`status=2` 不得猜成 `PENDING_ACCEPTANCE`**、未知值、空白拒绝 |
| `OdsRowReferenceTest` | 7 | 格式解析、**表名允许列表**、非法身份/数值拒绝、物理 Locator 同构 |
| `MeituanOrderDwdExecutorTest` | 9 | 透传一致性、状态分离、**NULL 不变 0**、来源追溯、**输出经生产解析器**、22 列顺序、缺失字段失败、任务类型不匹配 |

### 5.2 执行结果

```bash
./mvnw -B -ntp -o -pl platform-contracts,services/worker-runtime -am test \
  -Dtest='MeituanOrderStatusMappingTest,OdsRowReferenceTest,MeituanOrderDwdExecutorTest,
          MeituanOrderOutputContractTest,MeituanOrderExecutorTest,WorkerExecutionRunnerTest,
          WorkerExecutionPollingLoopTest,ClaimOutputContentParserTest,OdsMeituanOrderRowTest'
```

```
platform-contracts:  30 / 30 通过
worker-runtime:      53 / 53 通过
合计:                83 / 83 通过
BUILD SUCCESS
```

**未修改 `ClaimOutputContentParser`，其 7 项测试全部通过** —— 校验标准未被放宽。

---

## 6. dev 环境实际运行结果及数据证据

### 6.1 执行步骤

1. 在 dev Doris 应用 DWD DDL → 表创建成功（26 列，26 个 COMMENT）
2. 启动 6 个服务（pipeline / platform-management / ingestion / task-control / worker-runtime / data-service）
3. 用 Java 精确计算 ODS 行摘要：`2a6ca07f3d21a8664c0fb14bfc8380a6700dbeefb0a19d2f93c08f1c1dd45708`
4. `POST /internal/tasks` 创建 `MEITUAN_ORDER_DWD_TRANSFORM` 任务
5. 轮询 DWD 表

### 6.2 结果：PASS

**DWD 表最终 3 行**（3 次验证运行各产生 1 行）：

| task_id | order_id | item_count |
|---|---|---|
| `7520c21f323f4a1198a1b98a17f3cd70` | `E2E02D-FC372791BD4C` | 5 |
| `a0a568d81df244b2b0985350388abb67` | `E2E02D-FC372791BD4C` | 5 |
| `fff80a13fef745d2ab6cf0b49ae8ae79` | `E2E02D-FC372791BD4C` | 5 |

**完整行内容**（`7520c21f...`）：

```
task_id                  7520c21f323f4a1198a1b98a17f3cd70
attempt_id               e59d0873eb084ce88172451a9360c7f3
fencing_token            1
claim_generation         1
order_id                 E2E02D-FC372791BD4C
source_app_id            10001
poi_code                 2000001
poi_name                 E2E02D合成门店
raw_status               2
order_status             UNVERIFIED
status_mapping_evidence  CONFLICT
raw_pay_type             2
total_amount_yuan        123.45
original_amount_yuan     150.00
shipping_fee_yuan        5.50
online_payment_cent      NULL
poi_receive_cent         NULL
logistics_fee_cent       NULL
platform_service_fee_cent NULL
item_count               5
order_created_at         2026-12-23T03:26:21Z
source_event_at          2026-12-23T03:28:21Z
source_updated_at        2026-12-23T03:28:21Z
source_task_id           b53849cefd1247759561922736400af9
source_attempt_id        9fb27a588d624e1892d4205d10ddebf5
source_raw_payload_sha256 3ede8f1d6e61bb628624b21920839c9395797a022ff67d091215eec8a6e6eff0
```

### 6.3 逐项验收

| # | 验收项 | 结果 | 证据 |
|---|---|---|---|
| 1 | ODS 订单能转换为 DWD 订单 | **PASS** | 3 行写入成功 |
| 2 | 订单号、金额、商品数量与 ODS 一致 | **PASS** | `123.45 / 150.00 / 5.50 / 5` 与 ODS 完全相同 |
| 3 | NULL 字段未被错误转换 | **PASS** | 4 个 `*_cent` 全为 `NULL`，非 0 |
| 4 | 来源状态与标准化状态未混淆 | **PASS** | `raw_status=2` 与 `order_status=UNVERIFIED` 并存，另有 `CONFLICT` 证据列 |
| 5 | 重复执行不产生错误重复记录 | **PARTIAL** | 见 §6.4 |
| 6 | DWD 数据能被平台读取机制查询 | **NOT VERIFIED** | 见 §8 L2 |
| 7 | 能追溯 DWD 对应的 ODS 来源 | **PASS** | `source_task_id`/`source_attempt_id` 精确指向 ODS 行 |

### 6.4 关于「重复执行」（第 5 项）

**观察到的行为**：同一 ODS 行被 3 个不同 Claim 各转换一次，产生 3 条 DWD 记录。

**这是设计事实而非缺陷**：DWD 的 UNIQUE KEY 是 Claim 四元组（与 ODS 一致），
因此不同 Claim 天然不冲突。同一 Claim 内重复执行是幂等的（由
`WorkerOutputRegistrationRepository` 的不可变登记保证）。

**但它确实意味着**：无法用「一个 order_id 一行」的方式查询 DWD。
「同订单多回调收敛」需要跨 Claim 聚合能力，现有架构不支持，见 §8 L1。

---

## 7. DWD 记录与 ODS 来源的对应关系

```
DWD: dwd_meituan_order
  task_id              = 7520c21f323f4a1198a1b98a17f3cd70   ← DWD 自己的 Claim
  source_task_id       = b53849cefd1247759561922736400af9   ─┐
  source_attempt_id    = 9fb27a588d624e1892d4205d10ddebf5   ─┤
  source_raw_payload_sha256 = 3ede8f1d...                    │
                                                              ↓
ODS: ods_meituan_order
  task_id              = b53849cefd1247759561922736400af9
  attempt_id           = 9fb27a588d624e1892d4205d10ddebf5
  order_id             = E2E02D-FC372791BD4C
  raw_payload_sha256   = 3ede8f1d6e61bb628624b21920839c9395797a022ff67d091215eec8a6e6eff0
                                                              ↓
Ingestion: ingestion_record
  input_ref            = ingestion-record/e078d511-05a2-47ea-bdc6-1e2e049dbbdc/raw-payload
```

**三级追溯可通过纯 SQL 完成**，不需要额外映射表。

---

## 8. 尚未完成的事项及真实阻塞原因

| # | 事项 | 阻塞原因 | 影响 |
|---|---|---|---|
| **L1** | **同一订单多回调收敛为一行 DWD** | 现有「一次 Claim = 一行」约束（`ClaimOutputContentParser` 拒绝 `rows.size()!=1`、Manifest 恒 1 成员、PM 核验 `rowCount!=1` 即 mismatch、Locator 固定 5 段）不支持跨 Claim 聚合 | DWD 中同一 `order_id` 可能有多行。需单独立项决定「多行产出」能力 |
| **L2** | **DWD 数据经平台读取机制查询** | 未创建 DWD 的 `DatasetReadContract` / Reader / Storage Profile。任务范围限定「订单转换」，未扩展到发布链路 | DWD 目前只能直连 Doris 查询，不能走 Data Service |
| **L3** | DWD 的 Publication / Pointer | 依赖 L2 | 同上 |
| L4 | `payType` 标准化 | 语义映射未验证（与 `status` 同类问题） | 保留原文，未猜测 |
| L5 | 历史僵尸 work item | `ac1f38b1`、`3086a049`、`83075ce7` 等仍 RUNNING，反复被 claim 占用 Worker 并发 | 每次验证需等其 lease 过期；未清理（按任务要求） |
| L6 | ODS 输出的 `*_cent` 非 null 时序列化为数字 | `OdsMeituanOrderOutputTypeWriter` 的 `item_count` 已修为 String，但 4 个 `Long` 字段仍序列化为 JSON 数字 | 若来源提供分值，ODS 写入会失败。本次数据全为 NULL 未触发。**这是 E2-02-03 修复不完整的地方** |

---

## 9. Git 状态

**未提交**（本任务只做实现与验证，未要求提交）。

```
新增:
  platform-contracts/.../example/DwdMeituanOrderRow.java
  platform-contracts/.../example/MeituanOrderStatusMapping.java
  platform-contracts/.../ods/OdsRowReference.java
  platform-contracts/src/test/.../example/MeituanOrderStatusMappingTest.java
  platform-contracts/src/test/.../ods/OdsRowReferenceTest.java
  services/worker-runtime/.../execution/ods/OdsRowReader.java
  services/worker-runtime/.../execution/ods/OdsRowInputResolver.java
  services/worker-runtime/.../execution/executor/MeituanOrderDwdExecutor.java
  services/worker-runtime/.../execution/output/DorisDwdMeituanOrderWriter.java
  services/worker-runtime/.../execution/output/DwdMeituanOrderOutputTypeWriter.java
  services/worker-runtime/src/test/.../executor/MeituanOrderDwdExecutorTest.java
  deploy/compose/doris/dwd_meituan_order.sql
  docs/investigation/developer-edition/E3-01-dwd-meituan-order-example.md

修改:
  services/worker-runtime/.../execution/WorkerExecutionRunner.java
  services/worker-runtime/.../doris/DorisWorkerOutputConfiguration.java
  services/worker-runtime/src/test/.../WorkerExecutionRunnerTest.java
  services/worker-runtime/src/test/.../WorkerExecutionPollingLoopTest.java
  services/worker-runtime/src/test/.../ClaimCommitUncertaintyIntegrationTest.java
```

---

## 10. 结论

# PASS WITH ISSUES

| 维度 | 结论 |
|---|---|
| DWD 模型定义 | **PASS**（26 列，全字段有真实来源或明确计算依据） |
| ODS → DWD 转换 | **PASS**（真实 dev 写入成功） |
| 状态纪律 | **PASS**（原文保留 + 标准化 + 证据等级三分离，`status=2` 未猜测） |
| NULL 纪律 | **PASS**（4 个 cent 保持 NULL） |
| 来源追溯 | **PASS**（三级追溯可用纯 SQL 完成） |
| 针对性测试 | **PASS**（83/83） |
| dev 真实运行 | **PASS**（3 行实际写入，数据逐字段核对） |
| 多回调收敛 | **FAIL**（架构约束，未实现） |
| 平台读取机制查询 | **NOT VERIFIED**（未创建 DWD 数据集/Reader，超出任务范围） |

**核心判断**：DWD 转换链路已真实跑通，数据正确。但「一个订单一行」的收敛语义与
「DWD 可经平台查询」两项未达成，前者受现有架构约束，后者超出本次任务范围。
