# E5-01-02 订单 DWS 最小实现方案评审与实施准备

> 文档类型：评审记录（非权威，默认不加载）
> 状态：**只读核验 + 方案评审结论**。本阶段未修改任何 Java 代码、SQL/DDL、配置或数据库数据，未启动或重启任何服务，未创建测试业务数据。
> 适用范围：E5-01-03 实施输入。文中「代码/数据证据」「设计决策」「待验证」严格分节标注。
> **订正（E5-03，2026-12-23）**：本文 §3.6 的 L3「消费方取最大 `claim_generation`，再取最大 `task_id`」去重规则**已作废**，不是有效的新旧判定规则。理由与统一表述见 [E5-03 订正记录](E5-03-order-dws-dedup-rule-correction.md) 与 [E5-02 §6.1.2](E5-02-meituan-order-example-architecture-review.md)。本文其余评审结论保持原样。
> 上位依据：[业务扩展开发指南](../../development/business-extension-guide.md)、[数据写入与数据集发布架构专项](../../architecture/05-data-write-and-publication.md)。
> 评审对象：[E5-01-01 订单 DWS 现状核验与最小实现设计](E5-01-01-order-dws-current-state-and-minimal-design.md)。

---

## 1. 执行基线

| 项目 | 任务声明基线 | 实测值 | 结论 |
|---|---|---|---|
| 仓库 | `mtx-data-platform` | `git@github.com:david606/data-platform.git` | 一致 |
| 分支 | `feature/developer-edition-example` | `feature/developer-edition-example` | 一致 |
| HEAD | `c3dc11e7b378cf85cd09668323be7e435783fe86` | `c3dc11e7b378cf85cd09668323be7e435783fe86` | 一致 |
| 工作区 | 干净 | `git status --porcelain` 输出 0 行 | 一致 |
| 本地/远端差异 | 无 | 分支行无 ahead/behind 标记 | 一致 |

HEAD 提交即 E5-01-01 报告提交（`docs(example): verify order DWS current state and record minimal design`，2 文件 +784 行）。

**基线未发生变化；未切换分支，未覆盖任何工作。** 本报告是唯一新增文件。

### 1.1 本阶段核验方法

不依赖 E5-01-01 的摘要，逐项回到**代码与真实数据**复核。所有数据查询均为 `SELECT` / `DESC` / `SHOW` / `information_schema` 只读访问（Dev Doris `192.168.1.50:9030/data_platform_poc`）。

### 1.2 E5-01-01 结论复核结果

| E5-01-01 的关键论断 | 复核结论 | 证据 |
|---|---|---|
| DWS 完全未实现 | **成立** | `META-INF/services` 仅 7 行且无 DWS；`implements WorkerExecutor` 6 个实现（含 mock）无 DWS；`implements ClaimOutputTypeWriter` 5 个无 DWS；`rg -i dws` 在代码中 0 命中（仅 README/AGENTS 命中无关词） |
| DWD 5 行仅 2 个 `order_id` | **成立** | `COUNT(*)=5`，`COUNT(DISTINCT order_id)=2` |
| 4 行指向同一条 ODS 行 | **成立** | 4 行的 `source_task_id` / `source_attempt_id` / `source_raw_payload_sha256` 三者完全相同（`b53849ce…` / `9fb27a58…` / `3ede8f1d…`），`task_id` 四者不同 |
| 4 个 ODS 订单无 DWD 行 | **成立** | ODS 6 个 `order_id`，LEFT JOIN DWD 后 4 个 `has_dwd=0` |
| DIM 覆盖 `raw_status {2,4}` 与 DWD 完全匹配 | **成立** | DIM 2 行，DWD 的 `DISTINCT raw_status` = {2,4} |
| 指南 §5.1.1 的 5 个转换组件不存在 | **成立** | 全仓排除 `docs/` 与 `target/` 后 `rg` 对 5 个类名 0 命中；`DATA_TRANSFORM` 字面量 0 命中 |
| 平台强制「一次 Claim 恰好一行」 | **成立** | `ClaimOutputContentParser:116` `rows.size() != 1` → `OUTPUT_MUST_CONTAIN_EXACTLY_ONE_ROW` |
| 物理核验按表复制已三处 | **不成立（已过时）** | 代码实为 **5 处**：`verifyOdsOrder` / `verifyOdsPayment` / `verifyOdsMeituanOrder` / `verifyDwdMeituanOrder` / `verifyDimMeituanOrderStatus`。指南 §9 未随 E3-01、E4-01 更新（见 §5.2） |

> 结论：E5-01-01 的事实性论断可采信；仅「物理核验三处」一项已被后续迭代追平为 5 处，属文档滞后而非调查错误。

---

## 2. 五个开放问题逐项评审

E5-01-01 §13.3 列出五个开放问题。以下逐项给出**已有代码证据 → 设计选择 → 选择理由 → 验收方法**。

### 2.1 Q1：是否批准新增 `dws-window://` 输入 scheme？

#### 2.1.1 已有代码证据（当前输入通道的真实约束）

| 约束 | 代码位置 | 具体行为 |
|---|---|---|
| C1 输入只能是一行 | `OdsRowReader.readOne` | 按 Claim 四元组 `WHERE task_id=? AND attempt_id=? AND fencing_token=? AND claim_generation=?`；0 行抛 `ODS_ROW_NOT_FOUND`，多行抛 `ODS_ROW_AMBIGUOUS` |
| C2 现有 scheme 无法指向 DWD | `OdsRowReference:33` | `ALLOWED_TABLE = Pattern.compile("^(ods_meituan_order)$")`，仅一张表 |
| C3 解析器按**第一个** inputRef 的 scheme 二选一分派 | `WorkerExecutionRunner.resolveInputs`（约 149–157 行） | `if (OdsRowInputResolver.supports(first.ref())) → odsRowInputResolver`；否则 `rawPayloadResolver` |
| C4 未知 scheme 落到原始报文解析器并被拒绝 | `IngestionRawPayloadResolver:35-36` | `REF_PATTERN` 只接受 `^ingestion-record/{uuid}/raw-payload$`，其余抛 `INGESTION_INPUT_REFERENCE_UNSUPPORTED` |
| C5 `inputRefs` 不得为空 | `TaskExecutionService.validateReferences(..., required=true)`；`ExecutionRegistrationSnapshotLoader.validatePayload` | 空列表在 Task 创建期与 Worker 快照加载期**双重**拒绝 |
| C6 `inputRefs` 必须恰好 1 条才能被行解析器接受 | `OdsRowInputResolver.resolve` | `snapshot.inputRefs().size() != 1` → `ODS_ROW_INPUT_REFERENCE_COUNT_INVALID` |
| C7 `version` 必须是非空、非 `latest`、≤128 字符 | `task.execution.requested/v1.schema.json` `$defs.immutableReference` | `pattern: "^(?![Ll][Aa][Tt][Ee][Ss][Tt]$).+$"`，`maxLength: 128` |
| C8 `resourceRefs` 可为空且**没有任何解析器消费** | `TaskExecutionService.validateReferences(..., required=false)` | 只做长度校验后原样进入快照；`resolveInputs` 完全不读取它 |

#### 2.1.2 候选方案比较

| 方案 | 平台改动 | 能否真实运行 | 语义是否诚实 | 结论 |
|---|---|---|---|---|
| A. 复用 `ods-row://` 指向 DWD 行 | 改 `ALLOWED_TABLE` + 改读取器为多行 | ❌ | ❌ | 拒绝：破坏 C1「一行」语义，等于把批量读取塞进单行通道 |
| B. 仅用 `resourceRefs` 传 `statDate` | 0 | ❌ | ✅ | 拒绝：C5 要求 `inputRefs` 非空，而任何放入 `inputRefs` 的现有 scheme 都会被 C3/C4 拒绝，Executor 永远跑不到 |
| C. 用一条无关的 `ods-row://` 占位，`statDate` 走 `resourceRefs` | 0 | ✅ | ❌ | 拒绝：任务声明了一个并不存在的输入依赖，会强制一次无意义的 ODS 读取与摘要校验，且审计上等于说谎。**这是「改动最少」但不诚实的方案，明确不采纳** |
| D. **新增 `dws-window://` + 解析器 + Runner 三分支** | 3 行（Runner）+ 2 个新类 | ✅ | ✅ | **采纳** |
| E. 新增 scheme + 把解析器重构为 `List<ExecutionInputResolver>` 注册表 | 中等 | ✅ | ✅ | 暂不采纳：仅 3 个 scheme 时抽象收益低于改动风险，违反「不预先建设框架」 |

#### 2.1.3 决策 Q1

> **批准新增 `dws-window://` scheme。** 采用方案 D。

- **格式**：`dws-window://{statDate}`，`statDate` 必须匹配 `^\d{4}-\d{2}-\d{2}$` 且是合法日历日（用 `LocalDate.parse` 的严格模式校验，拒绝 `2026-02-30`）。
- **`version` 语义**：该窗口描述的**内容摘要** = `sha256(规范化窗口 JSON 字节)`，小写十六进制。解析器读取后重新计算并比对，不一致即失败——与 `OdsRowInputResolver` 的「摘要不匹配就拒绝」完全同一纪律（证据：`OdsRowInputResolver:78-81`）。
- **规范化窗口 JSON（字段顺序固定，恰好 2 个字段）**：
  ```json
  {"windowType":"STAT_DATE","statDate":"2026-12-23"}
  ```
  解析器用字符串拼接按固定顺序构造（不依赖 `ObjectMapper` 的字段顺序），Executor 用 `ObjectMapper` 解析并校验「恰好 2 个字段 + `windowType` 相等 + `statDate` 合法」。
- **无表名段**：ref 中不含表名，因此**不引入新的表名注入面**（对比 `ods-row://{table}/...` 需要白名单）。
- **平台解析器保持业务无关**：`DwsWindowInputResolver` 只认识 `windowType=STAT_DATE`，不认识「美团」「DWS」「聚合规则版本」。规则版本由 Executor 常量提供（`aggregate_rule_version`），**不进入 ref**。这是「DWS 业务逻辑不侵入通用 Worker」的具体落地方式。
- **Runner 改动**：`resolveInputs` 增加一个分支（在 `ods-row://` 判断之后、回退原始报文之前）：
  ```java
  if (first != null && DwsWindowInputResolver.supports(first.ref())) {
      return dwsWindowInputResolver.resolve(snapshot);
  }
  ```
- **失败语义不变**：未识别 scheme 仍回退 `rawPayloadResolver`，既有 ODS 链路的错误码一字不变（证据：`WorkerExecutionRunner:119-122` 的注释已声明该约定）。

#### 2.1.4 验收方法

1. `DwsWindowReferenceTest`：合法日期解析成功；`2026-02-30` 拒绝；`2026-1-1`（非零填充）拒绝；`dws-window://2026-12-23/extra` 拒绝；`version` 计算对同一输入恒定。
2. `DwsWindowInputResolverTest`：`inputRefs.size()!=1` → `DWS_WINDOW_INPUT_REFERENCE_COUNT_INVALID`；摘要不匹配 → `DWS_WINDOW_CONTENT_DIGEST_MISMATCH`；成功时返回 1 条 `ResolvedExecutionInput`，`contentType` 为 `application/json`。
3. `WorkerExecutionRunnerTest` 增补：`inputRefs[0]` 为 `dws-window://` 时**调用的是 `dwsWindowInputResolver` 而非 `rawPayloadResolver`**（用 `verify(...)` 断言，与既有 `ods-row://` 用例同构）。
4. 回归：既有 `ingestion-record/...` 与 `ods-row://...` 两类用例全部保持通过。

---

### 2.2 Q2：统计日按 UTC 还是 Asia/Shanghai？

#### 2.2.1 已有代码证据

| 事实 | 证据 |
|---|---|
| `order_created_at` / `source_event_at` 是 **UTC ISO-8601 文本**，非 DATE | `DwdMeituanOrderRow.normalizeInstant`：`Instant.parse(trimmed).toString()`，恒带 `Z`；DWD DDL 声明 `VARCHAR(32)` |
| 值源自 Unix 秒 | DWD DDL COMMENT：「原始来源字段 `ctime`，Unix 秒」/「`timestamp`」；`normalizeInstant` 先判 `[0-9]{1,12}` 走 `Instant.ofEpochSecond` |
| 因此**不会出现小数秒** | `Instant.ofEpochSecond` 与 `Instant.parse` 的 `.toString()` 对整数秒恒输出 `YYYY-MM-DDTHH:MM:SSZ`（实测长度 20） |
| 当前样本全部落在同一 UTC 日 | 5 条 DWD 行 `order_created_at` ∈ [`2026-12-23T03:26:21Z`, `2026-12-23T05:14:06Z`] |

#### 2.2.2 为什么必须显式决策

`stat_date` 的语义是「**业务统计日**」。UTC 与 Asia/Shanghai 相差 8 小时：UTC 分桶会把 `16:00Z–24:00Z` 的订单（= 北京时间次日 `00:00–08:00`）算到前一天。对一家中国外卖业务，按 UTC 切日的「每日订单量」在跨日边界上是错的。

**同时必须承认**：当前样本 `03:26Z–05:14Z` = 北京时间 `11:26–13:14`，两种口径给出**完全相同**的 `stat_date=2026-12-23`。因此该选择**无法被现有数据验证**，只能靠推理与成本比较。

#### 2.2.3 决策 Q2

> **采用 Asia/Shanghai 作为业务统计日时区。**

- **理由 1（业务正确性）**：UTC 切日会把夜间订单归错日，这不是精度问题而是语义错误。
- **理由 2（纠错成本不对称）**：口径错误只能在有跨日样本时暴露；届时修正必须提升 `aggregate_rule_version`，历史行与新行不可比。**现在改零成本，以后改要重算。**
- **理由 3（可验证性）**：时区换算是纯函数，可用构造时间戳在单元测试中完整验证，**不需要真实跨日数据**。因此「样本不足」不构成推迟决策的理由。
- **状态标注**：本决策为**技术决策**，`stat_date` 的业务含义（是否确为下单日、是否应按门店本地时区）仍需业务确认。业务若否决，只需改常量 + 提升 `aggregate_rule_version`，表结构与代码结构不变。
- **不引入时区列**：时区是「随规则版本恒定的元数据」，用 `aggregate_rule_version` 承载即可，避免新增一列永不独立变化的字段：
  ```
  aggregate_rule_version = "meituan-order-dws-daily/v1+Asia/Shanghai"
  ```
- **实现纪律**：时区换算与 UTC 边界计算在**领域服务内用 Java 完成**（`ZoneId.of("Asia/Shanghai")`），SQL 只做 UTC 文本区间过滤，不使用 Doris 的 `CONVERT_TZ`。理由：避免依赖 Doris 函数版本差异，且边界值成为可断言的绑定参数。

#### 2.2.4 边界换算（可手算，写入验收）

`stat_date = 2026-12-23`，`Asia/Shanghai`：

```
[2026-12-22T16:00:00Z, 2026-12-23T16:00:00Z)     -- 左闭右开
```

当前 5 条 DWD 行（`03:26:21Z` … `05:14:06Z`）全部落在区间内 → `dwd_row_count = 5`，与 E5-01-01 §10.4 期望值一致。

#### 2.2.5 文本序的边界条件（必须记录的前置条件）

区间过滤形如 `WHERE order_created_at >= ? AND order_created_at < ?`，这是对 `VARCHAR(32)` 的**字典序**比较。字典序等价于时间序**仅在格式严格固定**时成立。实测反例：

```
t0 = 2026-12-23T16:00:00Z      (len 20)
t1 = 2026-12-23T16:00:00.500Z  (len 24)
t0.isBefore(t1) == true，但 lex(t0, t1) == +1   ← 字典序与时间序相反
```

即**一旦出现小数秒，字典序与时间序不一致**。本数据集不出现小数秒（见 §2.2.1），因此该前置条件成立。为防静默失效，在领域服务中**断言**区间边界与读回的时间列均匹配 `^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$`，不匹配即 fail-closed。该断言同时保护 §7.3 的去重排序键。

#### 2.2.6 验收方法

1. `DwdOrderDailyAggregateSourceTest`：`stat_date=2026-12-23` → 绑定参数恰为 `2026-12-22T16:00:00Z` 与 `2026-12-23T16:00:00Z`（断言 `PreparedStatement` 实参）。
2. 边界单元测试：`2026-12-22T15:59:59Z` 归入 `2026-12-22`；`2026-12-22T16:00:00Z` 归入 `2026-12-23`；`2026-12-23T15:59:59Z` 归入 `2026-12-23`；`2026-12-23T16:00:00Z` 归入 `2026-12-24`。
3. 非法时间格式 → 返回 `MEITUAN_DWS_TIMESTAMP_FORMAT_UNSUPPORTED`，不静默参与排序。

---

### 2.3 Q3：宽表（状态透视成列）还是长表（每状态一任务）？

#### 2.3.1 已有代码证据

| 约束 | 证据 |
|---|---|
| 一次 Claim 输出**恰好一行** | `ClaimOutputContentParser:116` `rows.size() != 1` → `_OUTPUT_MUST_CONTAIN_EXACTLY_ONE_ROW` |
| Manifest 行数固定为 1 | `LocalWorkerManifestWriter.writeClaimRowManifest` 末尾实参 `1L` |
| 物理核验要求恰好一行 | `DorisPhysicalOutputVerifier` 各分支 `rows.size() != 1` → `RESULT_AMBIGUOUS` |
| 写后读回按 Claim 四元组 | `ClaimOutputTypeWriter.read` / `DorisWorkerOutputWriterAdapter.insertAndConfirmTyped` |
| 状态枚举是**封闭**的 5 值 | `MeituanOrderStatusMapping`：`OFFICIAL` = {4→ACCEPTED, 8→COMPLETED, 9→CANCELLED}，`CONFLICTING` = {2→UNVERIFIED}，其余 → `UNKNOWN` |

#### 2.3.2 比较

| 方案 | 每次 Claim 行数 | 满足一行约束 | 每统计日任务数 | 结论 |
|---|---|---|---|---|
| 长表（`stat_date × order_status` 一行） | 1 | ✅ | **5**（状态枚举基数） | 可行，但任务数随枚举线性增长，且 5 个任务必须全部成功才能得到一天的完整汇总 |
| **宽表（`stat_date` 一行，状态透视成列）** | **1** | ✅ | **1** | **采纳** |

#### 2.3.3 决策 Q3

> **采纳宽表**：一行 = 一个统计日。

- **理由**：在「一次 Claim 一行」的硬约束下，宽表把「一天的完整汇总」压成一次原子 Claim，避免 5 个任务的部分成功导致口径残缺；这也是 DWS/ADS 层的标准形态。
- **接受的代价**：状态枚举固化为列。新增状态值需新建 `datasetId`（`DatasetReadContract` 的 Digest 绑定 `schemaVersion` 与字段集合，不可原地升级——`DatasetCatalog:82-84` 要求定义必须是 `DRAFT` 且 digest 与内容自洽）。
- **代价为何可控**：枚举由 `MeituanOrderStatusMapping` **代码封闭定义**，新增状态必须改代码，改代码时必然同步改表，不会出现「数据里冒出第 6 个状态而表没有列」的静默缺口。这一条已在 §7.2 的 R8 恒等式中显式兜底。
- **未采纳的第三种形态**：「只输出总量，不拆状态」。放弃，因为状态拆分是 DIM（E4-01）存在的意义，也是本示例唯一有区分度的维度。

#### 2.3.4 验收方法

`DwsMeituanOrderStatusDailyOutputTypeWriterTest` + `DwsOutputContractTest`：断言 Executor 真实输出正文经生产解析器 `parseSingleRow` 成功，且 `rows` 数组长度为 1；断言列集合恰好 13 个业务列（无多余、无缺失）。

---

### 2.4 Q4：是否必须先补一个「同订单多次不同状态回调」样本？

#### 2.4.1 已有代码与数据证据

| 事实 | 证据 |
|---|---|
| 每个 `order_id` 目前只有 **1 个** `distinct raw_status` | ODS 每单 1 行（6 个 `order_id` / 6 行）；DWD 的 4 条重复行状态完全相同 |
| 因此「取最新观测」的去重逻辑在当前数据上**不改变任何结论** | 4 条重复行按任一排序键取 `rn=1`，结果状态均为 `UNVERIFIED` |
| 也就是说去重代码即使写错，当前数据也测不出来 | 同上 |

#### 2.4.2 决策 Q4

> **必须补，但不在本阶段补，且必须通过真实链路产生。**

- **必须补**：去重排序键是 DWS 唯一有真实业务后果的逻辑（决定订单归入哪个状态桶）。没有跨状态样本，该逻辑**未经真实数据检验**，E5-01-03 不能声称 DWS 已验证。
- **不在本阶段补**：本阶段任务边界明确「不创建测试业务数据」。创建样本属 E5-01-03 工作。
- **必须走真实链路**：通过 `POST /internal/ingestion/events/ORDER` 注入第二条同 `orderId`、不同 `status` 的回调，让其经 Ingestion → Task Control → Worker → DWD 自然生成第二行 DWD。**禁止**直接 `INSERT INTO dwd_meituan_order`：那会伪造 Claim 四元组与 `source_raw_payload_sha256`，破坏可追溯性，也使 DWS 的 `source_evidence_digest` 失去意义。
- **样本的判别力（这是关键）**：新回调的 `source_event_at` 必须**严格晚于**已有观测。若新回调状态为 `8`（`COMPLETED`，`VERIFIED_OFFICIAL`），则去重生效后的期望变化是：

  | 字段 | 补样本前 | 补样本后 | 说明 |
  |---|---|---|---|
  | `order_count_total` | 2 | **2**（不变） | 同一订单，去重后仍是 2 |
  | `dwd_row_count` | 5 | **6** | 多一条 DWD 行 |
  | `order_count_unverified` | 1 | **0** | `E2E02D…` 的最新观测已不是 `UNVERIFIED` |
  | `order_count_completed` | 0 | **1** | 归入最新状态 |
  | `order_count_business_usable` | 1 | **2** | `COMPLETED` 为 `VERIFIED_OFFICIAL` |

  **若实现未去重，`order_count_total` 会变成 3、`unverified` 仍为 1** —— 这是不可混淆的判别信号。**这正是验收要抓的东西。**

#### 2.4.3 验收方法

1. 补样本前，先记录基线期望值（§8.5 表一）。
2. 补样本后，用 SQL 独立核算 `dwd_row_count` / `distinct order_id` / 每订单最新状态，与 DWS 行逐字段比对（§8.5 表二）。
3. 断言 `order_count_total` 仍为 2 —— 若为 3 则判定「去重未生效」，任务失败。
4. 回归：ODS 行数 6→7、DWD 行数 5→6，DIM 行数不变（`raw_status` 集合未扩展）。

---

### 2.5 Q5：批准第 N 次按表复制物理核验，还是先抽象？

#### 2.5.1 已有代码证据

`DorisPhysicalOutputVerifier` 现有**五个**按表分支（`verifyOdsOrder`、`verifyOdsPayment`、`verifyOdsMeituanOrder`、`verifyDwdMeituanOrder`、`verifyDimMeituanOrderStatus`），每个分支都重复同一套裁决序列：Manifest 证据完整性 → `DESC` 结构比对 → 恰好一行 → `physicalObjectVersion` / `contentDigest` / `schemaDigest` / `rowCount` / `byteSize` 五连校验。

新增 DWS 表将是**第 6 次**复制。

#### 2.5.2 决策 Q5

> **批准复制，本阶段不抽象。**

- **理由 1（任务边界）**：本阶段明确「不在本阶段抽象通用 Verifier」，且「不实施通用架构重构」。
- **理由 2（风险不对称）**：抽象需要引入「由 `ClaimOutputSchema` 驱动的通用核验」，而 `DorisPhysicalOutputVerifier` 与 `DorisPhysicalLocators` 是**已验收数据的唯一物理裁决点**。改造它会使既有 5 张表的核验口径同时变动，风险远高于一次复制。
- **理由 3（复制是机械的）**：6 个分支的差异只有表名、列集合、`Row` 类型和可空列读取方式，复制不引入判断力，错误可被 `DESC` 比对立刻暴露（结构不符即 `SCHEMA_MISMATCH`）。
- **债务记录**：债务从 5 处增至 6 处，已写入 §10 风险 R6，并明确「抽象应单独立项，不在 DWS 任务内顺手做」。
- **抽象触发条件（预先声明，避免无限推迟）**：当出现**第 7 张**按表核验的表，或出现第二处需要同步修改这三处（`Row`/`Locators`/`Verifier`）的需求时，必须先立项抽象再新增表。

#### 2.5.3 验收方法

`DorisPhysicalOutputVerifierDwsMeituanOrderStatusDailyTest`：构造正确 Manifest → `verified`；篡改 `contentDigest` → `CONTENT_DIGEST_MISMATCH`；篡改 `byteSize` → `BYTE_SIZE_MISMATCH`；`rowCount != 1` → `ROW_COUNT_MISMATCH`；`DESC` 少一列 → `SCHEMA_MISMATCH`；locator 表名不在白名单 → `PHYSICAL_LOCATOR_INVALID`。

---

### 2.6 五个开放问题决策汇总

| # | 问题 | 决策 | 与 E5-01-01 建议的差异 |
|---|---|---|---|
| Q1 | 新增 `dws-window://` | **批准**（方案 D）；解析器业务无关，只承载 `windowType + statDate` | 细化：ref 中不含规则版本；明确否决「占位 ods-row」方案 |
| Q2 | UTC 还是 Asia/Shanghai | **Asia/Shanghai**；时区编码进 `aggregate_rule_version`；不新增时区列 | **改为 Asia/Shanghai**（E5-01-01 建议「先按 UTC」） |
| Q3 | 宽表还是长表 | **宽表** | 一致 |
| Q4 | 是否先补跨状态样本 | **必须补**，在 E5-01-03 通过真实 ingestion 链路产生 | 一致，但明确了「禁止直接 INSERT」与判别信号 |
| Q5 | 第 6 次按表复制 | **批准复制，不抽象**；记录抽象触发条件 | 一致，但更正了「第 4 次」为「第 6 次」 |

---

## 3. DWS 最终数据模型

### 3.1 命名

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
| `aggregate_rule_version` | `meituan-order-dws-daily/v1+Asia/Shanghai` |

### 3.2 粒度与主键

> **业务粒度**：一行 = 一个统计日（`stat_date`，`Asia/Shanghai` 业务日）的订单汇总。
> **物理身份**：Claim 四元组 `(task_id, attempt_id, fencing_token, claim_generation)`。

`stat_date` 只是 VALUE 列而非物理键。这不是设计疏忽，而是平台约束的直接后果：`ClaimOutputTypeWriter` 明确「`insert()` 只做精确插入，不实现存在则更新」，`DorisWorkerOutputWriterAdapter` 的幂等判定按 Claim 四元组。**同一 `stat_date` 可因重跑存在多行**；该多行问题的处置规则见 §3.6 的 L3（**已由 E5-03 订正**）。

### 3.3 字段定义（17 列，零可空列）

| # | 字段 | 类型 | NULL | 角色 | 业务含义 |
|---|---|---|---|---|---|
| 1 | `task_id` | `VARCHAR(128)` | NOT NULL | KEY | 生成该 DWS 行的 Claim 任务 ID |
| 2 | `attempt_id` | `VARCHAR(128)` | NOT NULL | KEY | Claim 执行尝试 ID |
| 3 | `fencing_token` | `BIGINT` | NOT NULL | KEY | 防脑裂令牌，>0 |
| 4 | `claim_generation` | `BIGINT` | NOT NULL | KEY | Claim 代次，>0 |
| 5 | `stat_date` | `VARCHAR(10)` | NOT NULL | VALUE | 业务统计日（Asia/Shanghai），`YYYY-MM-DD` |
| 6 | `aggregate_rule_version` | `VARCHAR(64)` | NOT NULL | VALUE | 汇总规则版本，含时区 |
| 7 | `dwd_row_count` | `BIGINT` | NOT NULL | VALUE | 参与汇总的 DWD **物理行数（去重前）** |
| 8 | `order_count_total` | `BIGINT` | NOT NULL | VALUE | 去重后订单数（= `COUNT(DISTINCT order_id)`） |
| 9 | `order_count_accepted` | `BIGINT` | NOT NULL | VALUE | 最新观测状态为 `ACCEPTED` 的订单数 |
| 10 | `order_count_completed` | `BIGINT` | NOT NULL | VALUE | `COMPLETED` |
| 11 | `order_count_cancelled` | `BIGINT` | NOT NULL | VALUE | `CANCELLED` |
| 12 | `order_count_unverified` | `BIGINT` | NOT NULL | VALUE | `UNVERIFIED`（**不是待接单**） |
| 13 | `order_count_unknown` | `BIGINT` | NOT NULL | VALUE | `UNKNOWN` |
| 14 | `order_count_business_usable` | `BIGINT` | NOT NULL | VALUE | `status_mapping_evidence = VERIFIED_OFFICIAL` 的订单数 |
| 15 | `order_count_not_business_usable` | `BIGINT` | NOT NULL | VALUE | 证据等级为 `CONFLICT` 或 `UNKNOWN` 的订单数 |
| 16 | `latest_source_event_at` | `VARCHAR(32)` | NOT NULL | VALUE | 参与汇总的 DWD 行中**最晚**的 `source_event_at` |
| 17 | `source_evidence_digest` | `CHAR(64)` | NOT NULL | VALUE | 贡献行 Claim 四元组集合的 SHA-256 |

**相比 E5-01-01 的两处调整**：

1. `latest_observation_at` 由可空改为 `latest_source_event_at` **NOT NULL**。原因见 §3.5：空统计日直接失败，不产出行，因此不存在「无观测时间」的行。这**消除了唯一的可空列**，使 Writer 可走严格的 `parseSingleRow`（而非 `parseSingleRowWithNullables`）、Row 可用 `canonicalBytes`（而非 `canonicalBytesNullable`）、Reader/Verifier 无需 `getObject(..., String.class)`。**代码量与失败面同时减少。**
2. 明确 `latest_source_event_at` 与 `source_evidence_digest` 的取值集合均为**去重前的全部贡献行**，与 `dwd_row_count` 口径一致（E5-01-01 未明确该范围）。

### 3.4 状态分类与业务可用性指标

**状态分桶（5 列，恒等式）**：

```
order_count_total = order_count_accepted + order_count_completed + order_count_cancelled
                  + order_count_unverified + order_count_unknown          -- R8-a
```

**业务可用性（2 列，独立概念）**：

```
order_count_business_usable + order_count_not_business_usable = order_count_total   -- R8-b
```

**关于这两列是否冗余（必须说明）**：当前映射规则下 `VERIFIED_OFFICIAL ⟺ order_status ∈ {ACCEPTED, COMPLETED, CANCELLED}`（证据：`MeituanOrderStatusMapping` 的 `OFFICIAL` 三值全部 `VERIFIED_OFFICIAL`，`CONFLICTING` 与 `UNKNOWN` 均非），因此此刻 `business_usable = accepted + completed + cancelled` **在数值上恒成立**。

**仍然保留两列**，理由是它们编码的是**不同概念**（证据等级 vs 状态桶），而这个恒等关系正是 R8-b 要断言的**不变量**：

- 若未来某状态变为 `VERIFIED_OFFICIAL` 但不在三桶内，R8-b 会**立刻失败**，暴露映射漂移；
- 若把两列删掉、靠消费方自己加总，则同一漂移会**静默算错**。

即：保留冗余列是为了让「概念分离」在物理层可见并**可断言**，不是为了多存两个数。

### 3.5 数据为空时的处理

> **决策：零贡献行 → 任务失败，不产出 DWS 行。**

- 失败码：`WorkerExecutionResult.failed("TRANSFORM_VALIDATION", "MEITUAN_DWS_NO_DWD_ROWS_FOR_DATE")`。
- **理由**：平台**无法区分**「该日确实没有订单」与「DWD 尚未就绪 / 上游失败 / 日期传错」。产出一行 `order_count_total=0` 等于**凭空断言一个业务事实**，而这正是本工程在 `UNVERIFIED`、金额、门店维度上一贯拒绝的做法（`MeituanOrderStatusDimension:84-86` 的失败关闭、`ClaimOutputContentParser` 的「缺失 ≠ null」纪律）。
- **代价**：无法表达「已验证的零单日」。本期无调度（R11），任务靠手工创建，此代价无实际影响；待引入按日调度时再评估是否需要「零单日」语义（届时须新增区分字段，而非复用 0）。
- **连带收益**：`latest_source_event_at` 因此恒有值，全表零可空列（§3.3）。

### 3.6 重复订单的处理（三层，缺一不可）

| 层 | 机制 | 目的 | 证据 |
|---|---|---|---|
| **L1 查询去重** | `ROW_NUMBER() OVER (PARTITION BY order_id ORDER BY …) = 1` | 决定**订单归入哪个状态桶** | §7.3 |
| **L2 显式暴露** | 同时输出 `dwd_row_count`（去重前）与 `order_count_total`（去重后） | 让重复**可见**而非被掩盖 | 二者差值即重复规模 |
| **L3 消费方去重** | ~~同一 `stat_date` 取**最大 `claim_generation`**，再取最大 `task_id` 的那一行~~ **已作废（E5-03）** | 原意是抵消平台无跨 Claim upsert，但该规则不成立：`claim_generation` 只在同一 work_item 内递增、不可跨 work_item 比较，`task_id` 是随机 UUID 不代表时间序；当前不存在可靠的跨独立运行结果排序依据 | `ClaimOutputTypeWriter`「只做精确插入」；`WorkerExecutionClaimRepository` 按 work_item 递增；`TaskExecutionService` 用随机 UUID |

> **E5-03 订正**：上表 L3 已作废。`aggregate_rule_version` 不同不得比较这一约束继续有效；受治理查询只消费单个 Manifest 成员，不返回多行，也不做多行去重。统一表述见 [E5-03](E5-03-order-dws-dedup-rule-correction.md)。

**必须澄清一处易误解点**：L1 的去重**不改变订单数**。`COUNT(DISTINCT order_id)` 在去重前后完全相同；去重只改变「该订单算哪个状态」。E5-01-01 §6.2 R4「订单数按去重后的 `order_id` 计数」措辞容易让人以为去重影响计数。**真正会导致计数错误的是用 DWD 行数当订单数**（5 vs 2），这一点必须靠 R8-a 与 `dwd_row_count` / `order_count_total` 的双列暴露来防。

### 3.7 表级 COMMENT

```
美团订单按日状态汇总表（示例数据集，DWS 层）。一行代表一个业务统计日（stat_date，时区 Asia/Shanghai）的订单汇总。
订单数按 order_id 去重后统计，状态取该订单当日最晚来源事件（source_event_at）对应的标准化状态；dwd_row_count 保留去重前的
DWD 物理行数，用于观察重复规模（同一 ODS 行可能被多次 Claim 重复转换，因此 dwd_row_count 通常大于 order_count_total，
二者不可混用，dwd_row_count 绝不是订单数）。状态分桶固定为 ACCEPTED/COMPLETED/CANCELLED/UNVERIFIED/UNKNOWN；
UNVERIFIED 表示美团 status=2 与官方 441 文字冲突、业务语义未确认，绝不等于「待接单」，下游必须结合
order_count_business_usable 判断是否可用于业务决策。本表不含任何金额指标（金额语义未经业务确认），不含门店与商品维度。
统计范围仅为 DWD 已覆盖的订单，不等于全量订单。物理行由 Claim 四元组唯一标识，同一 stat_date 可能因重跑存在多行，
~~消费方应取最大 claim_generation（再取最大 task_id）的那一行，~~且不得跨 aggregate_rule_version 比较。
```

> **E5-03 订正**：上面 §3.7 表级 COMMENT 中的去重句已作废（保留删除线仅为记录当时方案）。当前生效表述见 `deploy/compose/doris/dws_meituan_order_status_daily.sql` 与 [E5-03](E5-03-order-dws-dedup-rule-correction.md)。

### 3.8 Doris DDL（E5-01-03 落地内容，本阶段未执行）

```sql
-- MTX Data Platform DWS Meituan order daily status summary (Developer Edition example, E5-01-03).
-- Scope is restricted to data_platform_poc; never apply to legacy trade_warehouse.
--
-- Business grain: one row = one business statistical day (Asia/Shanghai).
-- Physical identity: one row belongs to one immutable Worker Claim identity, because the platform
-- write path is "exactly one row per Claim" and performs no cross-Claim upsert.
-- Consumers MUST deduplicate by stat_date (max claim_generation, then max task_id).
-- ^^^ [E5-03 订正] 上一行规则已作废：claim_generation 不可跨 work_item 比较，task_id 是随机 UUID，
--     不代表执行时间顺序。当前不存在可靠的跨独立运行结果排序依据。生效表述见 E5-03 与当前 DDL。
--
-- Deduplication discipline (critical):
--   * order_count_* count DISTINCT order_id after keeping the latest observation per order.
--   * dwd_row_count is the PRE-deduplication DWD row count, exposed so duplicate transformation of
--     the same ODS row stays visible instead of hidden. It is never the order count.
--   * Deduplication changes status attribution, NOT the order count.
--
-- Status discipline: UNVERIFIED means Meituan status=2 contradicts the official 441 text and its
-- business meaning is unconfirmed. It must never be read as "pending acceptance".
--
-- Deliberately absent: no amount columns, no poi dimension (poi_code -> poi_name does not hold),
-- no product dimension, no payment/refund linkage.
--
-- Coverage: only orders already covered by DWD. ODS-only orders are not counted.
CREATE TABLE IF NOT EXISTS data_platform_poc.dws_meituan_order_status_daily (
    task_id                          VARCHAR(128) NOT NULL COMMENT '生成该 DWS 行的 Worker Claim 任务 ID，Claim 四元组之一。示例：b53849cefd1247759561922736400af9',
    attempt_id                       VARCHAR(128) NOT NULL COMMENT '生成该 DWS 行的执行尝试 ID，Claim 四元组之一。示例：9fb27a588d624e1892d4205d10ddebf5',
    fencing_token                    BIGINT NOT NULL COMMENT '防脑裂令牌，Claim 四元组之一，必须大于 0。示例：1',
    claim_generation                 BIGINT NOT NULL COMMENT 'Claim 代次，Claim 四元组之一，必须大于 0。示例：1',
    stat_date                        VARCHAR(10) NOT NULL COMMENT '业务统计日，时区 Asia/Shanghai，格式 YYYY-MM-DD，由 DWD 的 order_created_at 按该时区派生。它是本表的业务粒度。示例：2026-12-23',
    aggregate_rule_version           VARCHAR(64) NOT NULL COMMENT '汇总规则版本，含业务时区。去重键、状态分桶、日期派生方式或时区变化时必须提升，便于下游识别历史行使用的规则。示例：meituan-order-dws-daily/v1+Asia/Shanghai',
    dwd_row_count                    BIGINT NOT NULL COMMENT '参与本次汇总的 DWD 物理行数（去重前）。同一 ODS 行可能被多次 Claim 重复转换，因此该值通常大于 order_count_total，二者不可混用，也绝不可当作订单数。示例：5',
    order_count_total                BIGINT NOT NULL COMMENT '去重后的订单数，等于当日 distinct order_id 数量。示例：2',
    order_count_accepted             BIGINT NOT NULL COMMENT '最新观测状态为 ACCEPTED（商家已接单，官方 441 文字明确列出）的订单数。示例：1',
    order_count_completed            BIGINT NOT NULL COMMENT '最新观测状态为 COMPLETED（已完成，官方 441 文字明确列出）的订单数。示例：0',
    order_count_cancelled            BIGINT NOT NULL COMMENT '最新观测状态为 CANCELLED（已取消，官方 441 文字明确列出）的订单数。示例：0',
    order_count_unverified           BIGINT NOT NULL COMMENT '最新观测状态为 UNVERIFIED 的订单数。该状态对应美团 status=2，与官方 441 文字冲突、业务语义未确认，绝不等于「待接单」，不得据此判断订单进度。示例：1',
    order_count_unknown              BIGINT NOT NULL COMMENT '最新观测状态为 UNKNOWN（官方文字未列出的取值）的订单数。示例：0',
    order_count_business_usable      BIGINT NOT NULL COMMENT '状态语义已确认（status_mapping_evidence=VERIFIED_OFFICIAL）的订单数，可直接用于业务决策。示例：1',
    order_count_not_business_usable  BIGINT NOT NULL COMMENT '状态语义未确认（CONFLICT 或 UNKNOWN）的订单数，不得用于业务决策。与 order_count_business_usable 之和等于 order_count_total。示例：1',
    latest_source_event_at           VARCHAR(32) NOT NULL COMMENT '参与汇总的 DWD 行中最晚的来源事件时间，ISO-8601 UTC 文本。示例：2026-12-23T05:17:06Z',
    source_evidence_digest           CHAR(64) NOT NULL COMMENT '贡献行的 Claim 四元组按 (task_id, attempt_id, fencing_token, claim_generation) 升序、以竖线分隔并用换行拼接后的 SHA-256（64 位小写十六进制），用于审计复现本次汇总的来源集合。示例：d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd'
)
UNIQUE KEY (
    task_id,
    attempt_id,
    fencing_token,
    claim_generation
)
DISTRIBUTED BY HASH(task_id) BUCKETS 1
COMMENT '美团订单按日状态汇总表（示例数据集，DWS 层）。一行代表一个业务统计日（stat_date，时区 Asia/Shanghai）的订单汇总。订单数按 order_id 去重后统计，状态取该订单当日最晚来源事件（source_event_at）对应的标准化状态；dwd_row_count 保留去重前的 DWD 物理行数，用于观察重复规模（同一 ODS 行可能被多次 Claim 重复转换，因此 dwd_row_count 通常大于 order_count_total，二者不可混用，dwd_row_count 绝不是订单数）。状态分桶固定为 ACCEPTED/COMPLETED/CANCELLED/UNVERIFIED/UNKNOWN；UNVERIFIED 表示美团 status=2 与官方 441 文字冲突、业务语义未确认，绝不等于「待接单」，下游必须结合 order_count_business_usable 判断是否可用于业务决策。本表不含任何金额指标（金额语义未经业务确认），不含门店与商品维度。统计范围仅为 DWD 已覆盖的订单，不等于全量订单。物理行由 Claim 四元组唯一标识，同一 stat_date 可能因重跑存在多行，消费方应取最大 claim_generation（再取最大 task_id）的那一行，且不得跨 aggregate_rule_version 比较。'
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
```

结构纪律与 DWD 完全一致（`UNIQUE KEY` 以 Claim 四元组开头且顺序一致、`BUCKETS 1`、`merge_on_write`），因此 `DorisPhysicalOutputVerifier` 的既有裁决序列可原样复用。

---

## 4. 多行输入读取方案

### 4.1 分层（为什么不把 DWS 逻辑放进 Worker）

| 层 | 组件 | 位置 | 职责 | 是否平台代码 |
|---|---|---|---|---|
| 输入通道 | `DwsWindowReference` | `platform-contracts` | 解析/校验 `dws-window://{statDate}`，计算 `version` 摘要 | 是（契约层，与 `OdsRowReference` 同构同位置） |
| 输入通道 | `DwsWindowInputResolver` | `worker-runtime/execution/dws/` | 校验 ref + 摘要，产出**恰好一条** `ResolvedExecutionInput`（内容 = 窗口描述 JSON） | 是 |
| 业务 | `DwdOrderDailyAggregateSource` | `worker-runtime/execution/dws/` | 只读领域服务：持有 `JdbcTemplate`，执行聚合 SQL，返回聚合结果 | 否（业务代码） |
| 业务 | `MeituanOrderDwsDailyAggregateExecutor` | `worker-runtime/execution/executor/` | 校验窗口参数、调用领域服务、校验恒等式、序列化**恰好一行** | 否（业务代码） |

**关键边界**：`DwsWindowInputResolver` **不读 DWD**。它只把「统计日」这个参数物化成一个可校验摘要的字节块。**DWD 的读取范围、去重、分桶全部在业务领域服务内**，因此通用 Worker 代码里没有任何「美团 / 订单 / 状态桶」概念。这是指南 §5.1.1 允许形态（「注入无状态领域服务，由领域服务内部持有数据访问组件」）的合规落地——注意该节的**原则**有效，但**示例类名无效**（§5.1）。

### 4.2 三个"如何"

**① 如何指定 DWD 数据集和读取范围？**
数据集在代码中固定为 `data_platform_poc.dwd_meituan_order`（与 `OdsRowReader` 同一纪律：表名与列名硬编码，不接受调用方传入）。读取范围**不是**由 ref 描述，而是由 `statDate` 经 §2.2 的时区换算成 `[startUtc, endUtc)` 两个**绑定参数**确定。ref 里没有表名段、没有行范围段、没有 SQL 片段。

**② 如何保证同一次任务读取的数据范围固定？**
分为「参数固定」与「数据固定」两层，必须分开陈述，不可混为一谈：

- **参数固定：已由平台免费保证。** `inputRefs` 在 Task 创建时写入 `task_execution_context_snapshot`；`allocateNextAttempt` 重新发事件时**复用快照中的 `inputRefs`**（证据：`TaskExecutionService.allocateNextAttempt` 调用 `loadContext(taskId)` 后原样透传 `context.inputRefs()`）。因此**同一 task 的所有 attempt 的 `statDate` 与 `version` 不可能漂移**。Worker 侧 `ExecutionRegistrationSnapshotLoader` 还会把注册表记录与快照 payload 逐字段比对。
- **数据固定：本阶段无法保证，必须如实声明。** DWD 是可变表（持续有新 Claim 写入）。同一 `statDate` 在 T1 与 T2 执行可能得到不同计数。平台没有任何机制能冻结一张 Doris 表的历史切片，引入快照隔离或数据版本化属于重大架构变更，不在本阶段范围。

**因此本方案对"数据固定"的回答是**：不冻结数据，而是**记录本次实际读了哪些行**（`source_evidence_digest` + `dwd_row_count` + `latest_source_event_at`），使「同口径不同结果」**可审计、可复现、可解释**，而不是假装结果稳定。这与工程既有纪律一致：能验证的写进数据，不能保证的写进 COMMENT 与风险表。

**③ 如何记录输入快照和来源追溯信息？**
三条互补证据，缺一不可：

| 证据 | 位置 | 作用 |
|---|---|---|
| `inputRefs[0] = {ref: "dws-window://2026-12-23", version: "<sha256>"}` | `task_execution_context_snapshot`（MySQL）+ Manifest | 固定**口径参数**；`version` 是窗口描述的内容摘要，防篡改 |
| `source_evidence_digest` | DWS 物理行 | 固定**实际读取的行集合**；可据此反查全部贡献行 |
| `aggregate_rule_version` | DWS 物理行 | 固定**口径规则**（含时区）；跨版本不比较 |

`source_evidence_digest` 的精确算法（必须逐字实现，否则不可复现）：

```
1. 取该 statDate 区间内全部 DWD 行的 (task_id, attempt_id, fencing_token, claim_generation)
2. 按 (task_id, attempt_id, fencing_token, claim_generation) 升序排序，字符串比较、数字按数值比较
3. 每行格式化为 "{task_id}|{attempt_id}|{fencing_token}|{claim_generation}"
4. 用 "\n" 连接（行间，无尾随换行）
5. 对 UTF-8 字节取 SHA-256，输出 64 位小写十六进制
```

**按当前真实数据独立核算的期望值**（用 Python 按上述规则重算，供实现比对）：

```
1fa16401467a43c487ef05e91441fce6|0573172846714cf483f6df6f3416fa94|1|1
7520c21f323f4a1198a1b98a17f3cd70|e59d0873eb084ce88172451a9360c7f3|1|1
a0a568d81df244b2b0985350388abb67|f1769104a5554d4ea15004b795b04e13|1|1
ddfa568ac83f4646bd6231698064903e|049a1bb55f9e45d392d16f71bbe0aa27|1|1
fff80a13fef745d2ab6cf0b49ae8ae79|27d627ccac1a4fcf86ae1a9e9fa68f04|1|4

sha256 = d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd
```

> **待验证**：该值由独立重算得到，**尚未由 Java 实现产生**。E5-01-03 必须让 Java 实现复现此值，并用测试固定。若不一致，须先确认是规则文字歧义还是实现偏差，**不得**通过改测试期望值来"对齐"。

### 4.3 Executor 职责边界

✅ 允许：校验 `statDate` 格式与合法性、解析窗口 JSON（恰好 2 字段）、调用 `DwdOrderDailyAggregateSource`、校验 R8-a / R8-b 恒等式、序列化输出、输入非法时返回 `failed`。

❌ 禁止：注入 `DataSource` / `Connection` / `JdbcTemplate`、拼接 SQL、写物理表、推进发布状态、接触 Claim 凭证、感知 `task_id` 等身份字段（身份由 `DwsMeituanOrderStatusDailyOutputTypeWriter.parse` 从 `ClaimIdentity` 注入，与 DWD 完全一致——证据：`DwdMeituanOrderOutputTypeWriter:56-63`）。

### 4.4 未采纳的更简方案（记录以备复核）

| 方案 | 为何不采纳 |
|---|---|
| 复用 `ods-row://` 指向 DWD | 违反「一行」语义（C1），且需改白名单与读取器，改动量不比新 scheme 小 |
| 仅用 `resourceRefs` | `inputRefs` 非空约束（C5）使 Executor 永远不可达 |
| 用无关 `ods-row://` 占位 + `resourceRefs` 传日期 | 平台改动为 0，但**任务声明了虚假的输入依赖**，并强制一次无意义的 ODS 读取。语义不诚实，明确否决 |
| 把 DWD 行读进 `ResolvedExecutionInput` | 会把「读哪些行、如何去重」搬进平台解析器，正是要避免的「DWS 逻辑侵入 Worker」；且输入体积无界 |

---

## 5. 订单去重与统计规则

### 5.1 真实数据事实（物理记录数 vs 业务订单数）

| 表 | 物理行数 | `DISTINCT order_id` | 说明 |
|---|---|---|---|
| `ods_meituan_order` | **6** | **6** | 每单一行 |
| `dwd_meituan_order` | **5** | **2** | 5 行仅 2 单；4 行重复 |
| `dim_meituan_order_status` | 2 | （2 个 `raw_status`） | 维度表 |

**这组数字就是 DWS 必须去重的全部理由**：`COUNT(*)` 得 5，真实订单数 2。

### 5.2 同一订单重复 Claim 的处理

4 条 `E2E02D-FC372791BD4C` 行的身份：

| `task_id`（前 8） | `attempt_id`（前 8） | `claim_generation` | `source_task_id`（前 8） | `source_attempt_id`（前 8） | `source_raw_payload_sha256`（前 8） |
|---|---|---|---|---|---|
| `1fa16401` | `05731728` | 1 | `b53849ce` | `9fb27a58` | `3ede8f1d` |
| `7520c21f` | `e59d0873` | 1 | `b53849ce` | `9fb27a58` | `3ede8f1d` |
| `a0a568d8` | `f1769104` | 1 | `b53849ce` | `9fb27a58` | `3ede8f1d` |
| `fff80a13` | `27d627cc` | **4** | `b53849ce` | `9fb27a58` | `3ede8f1d` |

**定性（实际证据，非推断）**：三列来源标识**完全相同** → 4 行指向**同一条 ODS 物理行**；4 个 `task_id` 不同、其中一个 `claim_generation=4` → 同一条 ODS 行被 **4 次独立 Claim 重复转换**。

**这不是「同一订单多次状态回调」**。回调次数会体现为 ODS 行数增加；这里 ODS 对该订单只有 1 行。

**成因**：DWD 的物理唯一键是 Claim 四元组，`order_id` 只是 VALUE 列；平台层不做跨 Claim 收敛（`ClaimOutputTypeWriter`：「`insert()` 只做精确插入，不实现存在则更新」）。**这是平台级约束，不是 DWD 的缺陷。**

### 5.3 同一订单多次状态回调的处理

当前样本**不存在**该情形（§2.4）。规则按「未来会发生」定义，并声明其未经真实数据检验：

- **去重键**：`order_id`
- **排序键（严格确定性，不依赖数据库物理顺序）**：
  ```
  ORDER BY source_event_at DESC,
           task_id        DESC,
           attempt_id     DESC,
           fencing_token  DESC,
           claim_generation DESC
  ```
  主键 `source_event_at` 表达「最晚来源事件」；四个后缀键保证**完全相同的 `source_event_at`** 也能收敛到唯一行。原 E5-01-01 只列三级（`source_event_at, source_task_id, task_id`），**不足以覆盖并列**：同一次重复转换可能产生相同 `source_event_at`，而 `source_task_id` 相同、`task_id` 不同（已由 §5.2 数据证实），因此三级在理论上仍可能并列。补齐为五级是**必要修正**。
- **未去重/去重错误的表现**：见 §2.4.2 的判别表。

### 5.4 状态统计规则

| 编号 | 规则 |
|---|---|
| R1 | 事实来源**仅** `dwd_meituan_order`。不以 ODS 为事实来源（ODS 无标准化状态）。 |
| R2 | `stat_date` = `order_created_at` 按 `Asia/Shanghai` 换算后的日期；区间 `[statDate 00:00 +08:00, statDate+1 00:00 +08:00)` 转 UTC 后作为绑定参数。 |
| R3 | 去重键 `order_id`，排序键见 §5.3，取 `rn=1`。 |
| R4 | `order_count_total = COUNT(DISTINCT order_id)`。**严禁**用 DWD 行数当订单数。 |
| R5 | 状态归属取去重后该行的 `order_status`。 |
| R6 | `business_usable` 由该行 `status_mapping_evidence` 经 `MeituanOrderStatusDimension.isBusinessUsable(...)` 判定，**不重写映射**。 |
| R7 | 状态分桶固定 5 个：`ACCEPTED` / `COMPLETED` / `CANCELLED` / `UNVERIFIED` / `UNKNOWN`。落在枚举外的（理论上不可能，因 `MeituanOrderStatusMapping` 封闭）计入 `UNKNOWN` 并记异常日志。 |
| R8 | 恒等式必须成立：R8-a（5 桶之和 = total）、R8-b（usable + not = total）。任一不成立 → 任务失败，不写行。 |
| R9 | 金额一律不参与。本期无任何金额列。 |
| R10 | 覆盖范围 = **DWD 已覆盖的订单**。当前 2 单；4 个 ODS-only 订单不在统计内。此限制写入表 COMMENT。 |

### 5.5 未确认状态的处理（本设计最容易被做错的一处）

| 事实 | 证据 |
|---|---|
| `raw_status=2` 映射为 `UNVERIFIED`，证据等级 `CONFLICT` | `MeituanOrderStatusMapping.CONFLICTING = {"2" → "UNVERIFIED"}` |
| 其 `business_usable = false` | `MeituanOrderStatusDimension.isBusinessUsable`：仅 `VERIFIED_OFFICIAL` 为 true |
| DIM 与 DWD 对该取值结论一致 | DIM 实测行：`2 / UNVERIFIED / CONFLICT / business_usable=0`；DWD 实测行：`2 / UNVERIFIED / CONFLICT` |
| 说明文字明确「不得据此判断订单状态」 | DIM `status_description` |

**规则**：

1. `UNVERIFIED` **必须单列一桶**，不得并入 `ACCEPTED` 或任何「进行中」桶。
2. **禁止**将 `raw_status=2` 解释为「待接单」——`MeituanOrderStatusMapping` 的类注释已明示「把 2 写成 PENDING_ACCEPTANCE 会把未经验证的推断固化成业务事实」。
3. `order_count_not_business_usable` 必须与 `order_count_unverified` 相互印证：当前 `unverified=1` 且 `not_usable=1`。
4. 下游若只读 `order_count_total` 而不读 `order_count_business_usable`，会把一个语义未确认的订单当成正常订单。**这就是保留 §3.4 两列的目的。**

### 5.6 是否关联 DIM

> **决策：DWS 不读取 `dim_meituan_order_status`。**

- **理由**：DIM 的 `business_usable` 与 `status_description` 都是 `raw_status` 的纯函数，且 DWD 已经内嵌了同源派生的 `order_status` 与 `status_mapping_evidence`（证据：`MeituanOrderStatusDimension.describe` 调 `MeituanOrderStatusMapping.map`；`MeituanOrderDwdExecutor` 也调同一方法）。因此 `business_usable` 可由 DWD 的 `status_mapping_evidence` **等价计算**，无需 JOIN。
- **收益**：少一次 JOIN、少一套 DIM 侧去重（DIM 同样存在 Claim 重复问题，同样需要 `ROW_NUMBER`）、少一个失败模式（DIM 未命中时 fail-closed 取 false 的分支）。
- **代价与记录**：本最小场景**不使用 DIM 表**。这是如实结论，不掩饰。若未来 DWS 需要 DIM 独有的内容（如 `status_description` 落表），再引入 JOIN 并显式定义去重。
- **不重写映射**：判定仍调用 `MeituanOrderStatusDimension.isBusinessUsable(...)` 这一共享静态方法，**不在领域服务里另写 `evidence.equals("VERIFIED_OFFICIAL")`**，避免出现第二份事实。

---

## 6. 输入快照及追溯方案

见 §4.2③ 的三条证据表与摘要算法。补充两点工程约束：

1. **`version` 必须在建任务时算好并固定**，不能由 Worker 现算。因为 `inputRefs` 在 Task 创建期写入快照，Worker 只做校验。因此需要一个可复用的构造入口（`DwsWindowReference.format(statDate)` + `DwsWindowReference.version(statDate)`），供建任务脚本/测试使用。
2. **摘要不匹配必须 fail-closed**，错误码 `DWS_WINDOW_CONTENT_DIGEST_MISMATCH`，且**不返回内容**（与 `OdsRowInputResolver:78-81` 同一纪律）。

---

## 7. 最小代码修改清单

### 7.1 新增文件（12 个）

| # | 文件 | 模块 | 说明 |
|---|---|---|---|
| 1 | `contracts/example/DwsMeituanOrderStatusDailyRow.java` | `platform-contracts` | 17 列行契约 + `SCHEMA` + `canonicalBytes()`（**无**可空列，用 `ClaimRowCanonicalizer.canonicalBytes`） |
| 2 | `contracts/example/DwsMeituanOrderStatusDailyReadModel.java` | `platform-contracts` | Read Contract（`DRAFT` + 计算 Digest）+ `QueryDefinition` |
| 3 | `contracts/example/DwsMeituanOrderStatusDailyDatasetDefinition.java` | `platform-contracts` | `BusinessDatasetDefinition` 实现 |
| 4 | `contracts/window/DwsWindowReference.java` | `platform-contracts` | `dws-window://{statDate}` 解析/格式化/`version` 计算（与 `OdsRowReference` 同位置同风格） |
| 5 | `execution/dws/DwsWindowInputResolver.java` | `worker-runtime` | 校验 ref + 摘要 → 1 条 `ResolvedExecutionInput`（窗口描述 JSON） |
| 6 | `execution/dws/DwdOrderDailyAggregateSource.java` | `worker-runtime` | 只读领域服务：时区边界换算、聚合 SQL、摘要计算 |
| 7 | `execution/executor/MeituanOrderDwsDailyAggregateExecutor.java` | `worker-runtime` | `taskType = MEITUAN_ORDER_DWS_DAILY_AGGREGATE`，产出恰好一行 |
| 8 | `execution/output/DorisDwsMeituanOrderStatusDailyWriter.java` | `worker-runtime` | 表/列硬编码，`INSERT` 17 列，按四元组 `read` |
| 9 | `execution/output/DwsMeituanOrderStatusDailyOutputTypeWriter.java` | `worker-runtime` | `ClaimOutputTypeWriter` 实现，走**严格** `parseSingleRow` |
| 10 | `queryexecution/reader/DorisDwsMeituanOrderStatusDailyPhysicalReader.java` | `data-service` | 与 `DorisDwdMeituanOrderPhysicalReader` 同构 |
| 11 | `deploy/compose/doris/dws_meituan_order_status_daily.sql` | `deploy` | §3.8 的 DDL |
| 12 | `docs/...`（本报告） | — | 已交付 |

### 7.2 修改文件（7 个，逐项需批准）

| # | 文件 | 改动 | 性质 |
|---|---|---|---|
| 13 | `platform-contracts/.../META-INF/services/...BusinessDatasetDefinition` | **+1 行** | 数据集注册 |
| 14 | `worker-runtime/.../execution/WorkerExecutionRunner.java` | `resolveInputs` **+1 分支**（约 3 行）+ 构造器新增 1 个依赖 | **平台代码**（Q1 已批准） |
| 15 | `worker-runtime/.../doris/DorisWorkerOutputConfiguration.java` | **+2 `@Bean`**（`dorisDwsMeituanOrderStatusDailyWriter`、`dwsMeituanOrderStatusDailyOutputTypeWriter`） | 装配（沿用既有形态，`WorkerOutputTypeRegistry` 自动收集） |
| 16 | `data-service/src/main/resources/application-dev.yml` | `storage-profiles` **+1 项**（`doris-example-dws-meituan-order-status-daily-v1`），须保留全部既有 7 项 | 配置（`PhysicalReaderRegistry` 双向强校验，漏一项即启动失败） |
| 17 | `platform-management/.../manifest/DorisPhysicalLocators.java` | `ALLOWED_TABLES` **+1**，新增常量 | **平台代码**（Q5 已批准） |
| 18 | `platform-management/.../manifest/DorisPhysicalOutputVerifier.java` | **+1 分支** + `+1 SELECT/DESC 常量` + `+1 expectedSchema` + `+1 RowMapper` | **平台代码**（第 6 次复制，Q5 已批准） |
| 19 | `deploy/dev/doris-poc-schema.sql` | **+ DWS 建表**（建议同时补 DWD/DIM，见 R5） | 部署 |

> **注意 #16**：`WorkerExecutionRunner` 的构造器改动会波及 3 处测试构造点（`WorkerExecutionRunnerTest:48`、`WorkerExecutionPollingLoopTest:180`、`ClaimCommitUncertaintyIntegrationTest:69`），需同步更新——这是该方案唯一的测试连带成本，须在工时估算中计入。

### 7.3 明确不做的事

- 不抽象 `DorisPhysicalOutputVerifier`（Q5）
- 不新建 SPI / 插件框架 / `ExecutionInputResolver` 注册表（方案 E 暂不采纳）
- 不改 ODS / DWD / DIM 的任何已验收代码、表结构或契约 Digest
- 不改金额、门店、商品、支付、退款相关任何内容
- 不引入调度（`services/scheduler` 仍只有 `Application.java`，R11）

---

## 8. 测试方案

### 8.1 单元测试（无外部依赖）

| 测试类 | 覆盖点 |
|---|---|
| `DwsMeituanOrderStatusDailyRowTest` | 17 列构造校验；计数为负拒绝；`stat_date` 格式/长度校验；`source_evidence_digest` 必须 64 位小写十六进制；`canonicalBytes()` 稳定性；`contentDigest()` 可复现 |
| `DwsWindowReferenceTest` | 合法日期；`2026-02-30` 拒绝；非零填充拒绝；多余路径段拒绝；`version` 对同一 `statDate` 恒定 |
| `DwsWindowInputResolverTest` | ref 数量 ≠1；摘要不匹配；成功返回 1 条且 `contentType=application/json` |
| `MeituanOrderDwsDailyAggregateExecutorTest` | R8-a / R8-b 恒等式；**零行 → `MEITUAN_DWS_NO_DWD_ROWS_FOR_DATE`**；非法 `statDate` → `failed` 而非抛异常；输出恰好一行 |
| `DwdOrderDailyAggregateSourceTest` | 时区边界绑定参数（§2.2.6 四个边界）；去重排序键五级；时间格式断言失败关闭；摘要算法对固定输入产生固定值 |
| `DwsMeituanOrderStatusDailyOutputTypeWriterTest` | 严格列集（多一列/少一列均拒绝）；`output_type` 不匹配拒绝；非文本值拒绝 |
| `DwsMeituanOrderStatusDailyReadModelTest` | Digest 稳定；非 `DRAFT` 被 `DatasetCatalog` 拒绝；仅 `stat_date` 开放 `EQUALS` |

### 8.2 契约测试（**不可省略**，本项目已两次踩坑）

`DwsOutputContractTest`：把 Executor 的**真实输出字节**直接喂给生产解析器 `DwsMeituanOrderStatusDailyOutputTypeWriter.parse()`，断言解析成功且字段逐一相等。

**特别断言**：**全部计数列必须以 JSON 字符串输出**。证据：`ClaimOutputContentParser` 只接受 `value.isTextual()`，非文本值会被判为「字段缺失」并抛 `_OUTPUT_ROW_FIELD_REQUIRED`。这是 E2-02-03（`item_count`）与 E3-01 已两次踩过的同类缺陷。

### 8.3 集成测试（`DORIS_IT_ENABLED=true` 门控）

| 测试类 | 覆盖点 |
|---|---|
| `DorisDwsMeituanOrderStatusDailyWriterAdapterIntegrationTest` | 真实写入 → 读回确认；同 Claim 重试幂等；不同内容冲突 → `OutputConflictException` |
| `DorisDwsMeituanOrderStatusDailyPhysicalReaderIntegrationTest` | Manifest 证据核验；投影类型一致（计数为 `LONG`） |
| `DorisPhysicalOutputVerifierDwsMeituanOrderStatusDailyTest` | `DESC` 结构核验；单行性；摘要核验；五类 mismatch 分支 |

### 8.4 回归测试（必须全绿）

- 既有 7 个 dataset 的 Contract Digest 逐字节未变
- `WorkerExecutionRunnerTest` / `WorkerExecutionPollingLoopTest` / `ClaimCommitUncertaintyIntegrationTest` 在构造器变更后仍通过
- `OdsRowReferenceTest`、`IngestionRawPayloadResolverTest` 不变

### 8.5 期望值（可手算）

**表一：补跨状态样本前**（当前真实数据，`stat_date=2026-12-23`）

| 字段 | 期望值 | 推导 |
|---|---|---|
| `dwd_row_count` | **5** | 区间内全部 DWD 行 |
| `order_count_total` | **2** | `distinct order_id` |
| `order_count_accepted` | **1** | `E3C-3D8B3C6852ED`（`raw_status=4`） |
| `order_count_unverified` | **1** | `E2E02D-FC372791BD4C`（`raw_status=2`） |
| `order_count_completed` / `cancelled` / `unknown` | **0 / 0 / 0** | 无对应数据 |
| `order_count_business_usable` | **1** | `ACCEPTED` 行 |
| `order_count_not_business_usable` | **1** | `UNVERIFIED` 行 |
| `latest_source_event_at` | **`2026-12-23T05:17:06Z`** | 5 行中 `MAX(source_event_at)` |
| `source_evidence_digest` | **`d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd`** | §4.2③ 算法独立重算 |

恒等式：`1+0+0+1+0 = 2` ✅；`1+1 = 2` ✅

**表二：补跨状态样本后**（Q4，新回调 `status=8`）

| 字段 | 期望值 | 判据 |
|---|---|---|
| `dwd_row_count` | **6** | 多一条 DWD 行 |
| `order_count_total` | **2** | **若为 3 则去重失效** |
| `order_count_unverified` | **0** | 该订单最新观测已不是 `UNVERIFIED` |
| `order_count_completed` | **1** | 归入最新状态 |
| `order_count_business_usable` | **2** | 两单均为 `VERIFIED_OFFICIAL` |
| `order_count_not_business_usable` | **0** | 同上 |
| `latest_source_event_at` | 新回调的 `source_event_at` | 严格晚于 `2026-12-23T05:17:06Z` |
| `source_evidence_digest` | **变化** | 贡献行集合改变 |

---

## 9. Dev 真实验收方案

### 9.1 前置

1. 建表：执行 §3.8 DDL；`DESC` 结果必须与 `ClaimOutputSchema` 逐列一致（名称、类型、NULL、KEY 顺序）。
2. `deploy/dev/doris-poc-schema.sql` 同步加入 DWS（并建议补齐 DWD/DIM，R5）。
3. `application-dev.yml` 的 `storage-profiles` 加入新 Profile，**保留全部既有 7 项**（`PhysicalReaderRegistry` 双向强校验）。

### 9.2 执行链路（复用既有 7 步内部接口）

| 步 | 动作 | 期望 |
|---|---|---|
| 1 | 启动 9 服务（`WORKER_RUNTIME_RUNNER_ENABLED=true`、`DORIS_ENABLED=true`、`PLATFORM_POC_BOOTSTRAP_ENABLED=true`） | 启动日志出现 `taskTypes=[…, MEITUAN_ORDER_DWS_DAILY_AGGREGATE]` 与 `DWS_MEITUAN_ORDER_STATUS_DAILY_V1` |
| 2 | `POST /internal/tasks`：`taskType=MEITUAN_ORDER_DWS_DAILY_AGGREGATE`，`inputRefs=[{ref:"dws-window://2026-12-23", version:"<sha256>"}]` | 创建成功，返回 `taskId` / `attemptId` / `fencingToken=1` |
| 3 | Worker 执行 → 写 Doris + Manifest | `dws_meituan_order_status_daily` **恰好 1 行** |
| 4 | `/internal/write-intents` → `/manifest` → `/validation`（`ruleSetVersion="2"`） | `validation=PASSED` |
| 5 | `/prepare-publication` → `/publications/{id}/publish` | `pointerRevision` 递增、`memberCount=1` |
| 6 | `GET /internal/datasets/dataset.example.dws-meituan-order-status-daily/published-version` | 返回 `publicationId` / `datasetVersionId` / `pointerRevision` |
| 7 | `POST /api/datasets/dataset.example.dws-meituan-order-status-daily/queries/dws-meituan-order-status-daily.search/versions/v1/execute`（带 `X-Api-Key`，`statDate=2026-12-23`） | 返回 1 条，字段值与 §8.5 表一**逐项相等** |

### 9.3 验收判定

- [ ] 物理表恰好 1 行，17 列齐全，零可空列
- [ ] `order_count_total=2` 且 `dwd_row_count=5`（**证明去重生效且重复可见**）
- [ ] `order_count_unverified=1` 且**未**计入 `order_count_business_usable`
- [ ] R8-a / R8-b 恒等式成立
- [ ] `source_evidence_digest` = `d6dac498…4fdd`
- [ ] Validation `PASSED`、Pointer 推进、Data Service 可查
- [ ] **Q4 跨状态样本已补**，且 §8.5 表二逐项成立（含 `order_count_total` 仍为 2）

### 9.4 回归检查（必须）

- [ ] 既有 7 个 dataset 的 Contract Digest 逐字节未变
- [ ] ODS / DWD / DIM 行数符合预期（补样本前 6/5/2；补样本后 7/6/2）
- [ ] 既有 Data Service 查询（`orderId` / `rawStatus`）仍可用
- [ ] 既有 `ingestion-record/...` 与 `ods-row://...` 两类任务仍可执行

---

## 10. 风险及未解决问题

| # | 风险 | 等级 | 说明与处置 |
|---|---|---|---|
| **R1** | DWD 同 ODS 行重复转换（5 行 / 2 单） | **高** | 根因是平台「无跨 Claim upsert」。DWS 只能靠查询去重 + 双列暴露缓解，**不能修复**。建议 E5 之后单独立项评估「DWD 业务键收敛」，**不在本阶段顺手改** |
| **R2** | 跨状态样本缺失，去重逻辑未经真实检验 | **高** | Q4 已决策必须补。补样本前 E5-01-03 **不得声称 DWS 已验证** |
| **R3** | 数据范围无法冻结 | **中** | DWD 可变，同一 `statDate` 重跑可能不同。已用 `source_evidence_digest` + `aggregate_rule_version` 使其**可审计**，但不保证**可复现**。真实快照隔离属架构变更，不在范围 |
| R4 | 4 个 ODS 订单无 DWD 行 | 中 | DWS 口径仅覆盖 2 单。已写入表 COMMENT；**不得宣称「全量订单」** |
| R5 | `deploy/dev/doris-poc-schema.sql` 仅 4 张表 | 中 | 实测缺 DWD/DIM。全新环境无法一键 provision。建议 E5-01-03 一并补齐 DWD/DIM/DWS |
| R6 | 物理核验第 **6** 次按表复制 | 中 | 债务加重。已声明抽象触发条件（第 7 张表，或三处需同步修改的第二类需求） |
| R7 | 宽表状态列固化 | 中 | 新增状态需新建 datasetId。因枚举由代码封闭定义，代价可控；已在文档写明 |
| R8 | 文档漂移：指南 §5.1.1 的 5 个类不存在 | 中 | 见 §11。**必须修正**，否则持续误导后续开发 |
| R9 | 同 `stat_date` 重跑产生多行 | 中 | 平台无 upsert。原拟用 L3 消费方去重缓解，但**该规则已由 E5-03 判定无效**；当前不存在可靠的跨独立运行结果排序依据。契约 `CompatibilityDeclaration` 已按 E5-03 显式声明 |
| R10 | 文本字典序依赖固定时间格式 | **中** | 已实测：出现小数秒时字典序与时间序相反（§2.2.5）。当前数据无小数秒，但须用格式断言 fail-closed 保护 |
| R11 | 无调度能力 | 低 | `services/scheduler` 仅 `Application.java`。本期靠手工建任务，按日自动汇总**不在本期范围** |
| R12 | 时区决策未经业务确认 | **中** | Q2 已按 Asia/Shanghai 决策，但业务含义（下单日 / 门店本地时区）需业务签字。若否决，改常量 + 提升 `aggregate_rule_version` |
| R13 | `WorkerExecutionRunner` 构造器变更波及 3 处测试 | 低 | 已知连带成本，见 §7.2 注 |
| R14 | `DwdMeituanOrderRow` 类注释与实现矛盾 | 低 | 类注释称「按 `order_id` 收敛为一行」，实际与 `MeituanOrderDwdExecutor` 的「一对一转换」及 5 行/2 单数据冲突。建议后续修正注释（非本任务） |

### 10.1 未解决问题

| # | 问题 | 归属 |
|---|---|---|
| U1 | 跨状态样本的具体注入参数（第二回调的 `status` 取值、`timestamp` 偏移） | E5-01-03 执行前确定 |
| U2 | `stat_date` 业务含义最终确认（下单日 vs 门店本地时区） | 业务 |
| U3 | 是否引入按日调度（XXL-JOB Handler） | E5 之后独立立项 |

---

## 11. 文档技术债：指南 §5.1.1

### 11.1 核对结论

`docs/development/business-extension-guide.md` §5.1.1（第 291–304 行）引用的五个组件：

```
DataTransformExecutor
DataTransformRegistry
DataTransformEngine
DorisTransformEngine
DorisTransformDataAccess
```

**全仓排除 `docs/` 与 `target/` 后 `rg` 命中数均为 0**；字面量 `DATA_TRANSFORM` 亦为 0 命中。

**该节是能力承诺，不是已实现事实。** 其中「示例（`DATA_TRANSFORM`）」段落与表格两处括注（`（如 DataTransformEngine）`、`（如 DataTransformRegistry）`）都指向不存在的类。

### 11.2 附带发现的第二处漂移

指南 §9 第 525 行称「截至 `ods_meituan_order` 已有**三处**按表复制（order / payment / meituan-order）」。实测 `DorisPhysicalOutputVerifier` 已有**五处**（新增 `verifyDwdMeituanOrder`、`verifyDimMeituanOrderStatus` 未回写）。DWS 落地后为六处。

### 11.3 最小修正方案（不扩大为架构重构）

**修正一（§5.1.1）**：删除虚构类名，保留原则。

- 表格两处括注改为原则性表述，不举具体类：
  - 「注入无状态、无 Claim 凭证、无发布权限的领域服务（如 `DataTransformEngine`）」→「注入无状态、无 Claim 凭证、无发布权限的领域服务」
  - 「注入按受控白名单解析的注册表（如 `DataTransformRegistry`）」→「注入按受控白名单解析的注册表」
- 删除整段「**示例（`DATA_TRANSFORM`）**：…」。
- 补一句**指向真实先例**的说明（这是本节的真正价值）：
  > 已实现的先例是 `OdsRowInputResolver` + `OdsRowReader`：解析器只负责把受控 ref 变成经摘要校验的输入字节，表名与列名在代码中固定，Claim 四元组只作绑定参数。需要跨行聚合时，业务领域服务可持有 `JdbcTemplate`（同一形态），但 Executor 本身仍不得注入 `DataSource` / `JdbcTemplate`。

**修正二（§9 第 525 行）**：把「三处」改为「五处」，并补一句「截至 E4-01」。这是纯事实订正，不改变结论。

**范围约束**：只改这两处，**不**重构指南结构、**不**新增章节、**不**改其他小节。修正属 E5-01-03 的文档同步项，或单独立一个文档订正任务——**本阶段不修改**（任务边界禁止改现有文件）。

---

## 12. E5-01-03 实施任务说明

### 12.1 目标

按 §3 数据模型、§4 输入通道、§5 统计规则、§7 文件清单，实现并验收订单 DWS 最小闭环。

### 12.2 建议实施顺序

| 阶段 | 内容 | 退出条件 |
|---|---|---|
| P1 契约层 | 文件 1–4（Row / ReadModel / DatasetDefinition / DwsWindowReference）+ 注册 | `DwsMeituanOrderStatusDailyRowTest`、`DwsWindowReferenceTest` 绿 |
| P2 输入通道 | 文件 5 + `WorkerExecutionRunner` 分支 + 3 处测试构造点更新 | `DwsWindowInputResolverTest`、`WorkerExecutionRunnerTest` 绿；既有两类 scheme 回归绿 |
| P3 聚合与 Executor | 文件 6–7 | `DwdOrderDailyAggregateSourceTest`、`MeituanOrderDwsDailyAggregateExecutorTest` 绿；**摘要复现 `d6dac498…`** |
| P4 Writer | 文件 8–9 + 2 个 `@Bean` | `DwsMeituanOrderStatusDailyOutputTypeWriterTest`、`DwsOutputContractTest` 绿 |
| P5 建表与读取 | 文件 10–11 + `ALLOWED_TABLES` + Verifier 分支 + `storage-profiles` | 3 个 Doris 集成测试绿 |
| P6 补跨状态样本 | 经 `POST /internal/ingestion/events/ORDER` 注入同 `orderId`、`status=8`、更晚 `timestamp` 的回调 | DWD 行数 5→6；`order_count_total` 仍为 2 |
| P7 发布与验收 | §9 的 7 步 + §9.3 全部勾选 | 表一 / 表二逐项相等 |
| P8 文档同步 | 本报告结论回写；§11.3 的两处指南订正 | 指南不再引用不存在的类 |

### 12.3 实施前置（必须在 P1 之前完成）

- [ ] 业务确认 `stat_date` 时区（U2）。若否决 Asia/Shanghai，先改 §2.2 决策再开工，**不要实现完再改**。
- [ ] 确认 `deploy/dev/doris-poc-schema.sql` 是否在本次一并补齐 DWD/DIM（R5）。
- [ ] 批准 §7.2 的 7 个修改文件，特别是 #14（`WorkerExecutionRunner`）与 #18（Verifier 第 6 次复制）。

### 12.4 禁止事项（延续 E5-01-02 边界）

- 不抽象 `DorisPhysicalOutputVerifier`
- 不直接 `INSERT` DWD 造样本（必须走真实 ingestion 链路）
- 不改 ODS / DWD / DIM 已验收代码、契约 Digest、表结构
- 不引入金额 / 门店 / 商品 / 支付 / 退款指标
- 不引入调度
- 不把「数据范围未冻结」描述成「已保证可复现」

### 12.5 完成判定

- §9.3 与 §9.4 全部勾选
- §8.5 表一、表二逐项相等
- 五个开放问题的决策在实现中**逐条可追溯**（Q1→`DwsWindowInputResolver`；Q2→时区边界绑定参数；Q3→宽表 13 业务列；Q4→表二；Q5→Verifier 第 6 分支）
- 未修改任何已验收能力

---

## 13. 范围遵守声明

**本阶段只做只读核验与方案评审，未产生任何代码、数据或配置变更。**

- ❌ 未修改 Java 代码、SQL/DDL、配置
- ❌ 未修改数据库（全部为 `SELECT` / `DESC` / `SHOW` / `information_schema` 只读查询）
- ❌ 未创建数据库表
- ❌ 未创建测试业务数据
- ❌ 未启动或重启任何服务（仅用 `mysql` 只读查询连通性）
- ❌ 未实施 DWS
- ❌ 未抽象通用 Verifier
- ❌ 未修改 ODS / DWD / DIM 已验收能力
- ❌ 未修改 `business-extension-guide.md`（§11 仅给出最小修正方案）
- ❌ 未切换分支、未覆盖工作区

**证据性质说明**：§1.2、§5.1、§5.2、§11.1、§11.2 的事实来自 2026-12-23 对本仓库 HEAD `c3dc11e` 的代码核验与对 Dev Doris 的只读查询，命令与结果已内联。§2、§3、§4、§6–§12 为**评审结论与设计决策**；标注「待验证」的条目（§4.2③ 的摘要期望值）需在 E5-01-03 由真实实现确认。

**下一阶段起点**：HEAD `c3dc11e7b378cf85cd09668323be7e435783fe86` + 本报告。
