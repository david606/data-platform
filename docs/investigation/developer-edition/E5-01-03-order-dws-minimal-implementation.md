# E5-01-03：订单 DWS 最小功能实现与真实运行验收

> 文档类型：**执行记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E5-01-02 方案评审](E5-01-02-order-dws-implementation-review.md)、[E5-01-01 现状核验](E5-01-01-order-dws-current-state-and-minimal-design.md)、[E3-01 DWD](E3-01-dwd-meituan-order-example.md)、[E4-01 DIM](E4-01-dim-meituan-order-status.md)
> 状态：**已实现，并在真实 dev 环境完成端到端验收（含真实数据库查询核对）**
> **订正（E5-03，2026-12-23）**：本文 §5.2 注释曾把「同一 stat_date 多行」的处置表述为「消费方需按 `claim_generation` 去重」。该说法**已作废**，不是有效的新旧判定规则（见 [E5-03](E5-03-order-dws-dedup-rule-correction.md)）。**本文全部实际观测结果（计数、摘要、`contentDigest`、`source_evidence_digest`、表结构实测）保持不变，未篡改。**

---

## 1. 执行前核验

| 项 | 任务声明基线 | 实测值 | 结论 |
|---|---|---|---|
| 分支 | `feature/developer-edition-example` | `feature/developer-edition-example` | 一致 |
| HEAD | E5-01-02 评审报告提交 | `e4f8cdc`（`docs(example): review order DWS minimal design and settle open questions`） | 一致 |
| 工作区 | 干净 | `git status` → `nothing to commit, working tree clean` | 一致 |
| 本地/远端 | 无差异 | 分支行无 ahead/behind 标记 | 一致 |
| Dev Doris | 可用 | `192.168.1.50:9030` 连通，`data_platform_poc` 6 张表 | 可用 |
| Dev MySQL / Kafka / Nacos | 可用 | 3306 / 192.168.1.51:9092 / 8848 全部连通 | 可用 |

**基线未发生变化；未切换分支，未覆盖任何工作。**

### 1.1 文件名与任务描述的差异（已核对，不跳过）

任务描述中的 `E5-01-01-order-dws-current-state-investigation.md` 在仓库中实际为
`E5-01-01-order-dws-current-state-and-minimal-design.md`。已按仓库实际文件读取，未编造或跳过。

### 1.2 关键期望值的事前独立复核

实施前先用 Python 按 E5-01-02 §4.2③ 的算法独立重算 `source_evidence_digest`：

```
1fa16401467a43c487ef05e91441fce6|0573172846714cf483f6df6f3416fa94|1|1
7520c21f323f4a1198a1b98a17f3cd70|e59d0873eb084ce88172451a9360c7f3|1|1
a0a568d81df244b2b0985350388abb67|f1769104a5554d4ea15004b795b04e13|1|1
ddfa568ac83f4646bd6231698064903e|049a1bb55f9e45d392d16f71bbe0aa27|1|1
fff80a13fef745d2ab6cf0b49ae8ae79|27d627ccac1a4fcf86ae1a9e9fa68f04|1|4

sha256 = d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd   ← 与报告期望值完全一致
```

**该值在实现前即已独立复现**，因此后续 Java 实现一致不是「迁就实现」，而是双向印证。

---

## 2. 实际修改文件及原因

### 2.1 新增（22 个，含测试与部署）

| # | 文件 | 模块 | 原因 |
|---|---|---|---|
| 1 | `contracts/example/DwsMeituanOrderStatusDailyRow.java` | `platform-contracts` | 17 列行契约；`SCHEMA`、`canonicalBytes()`（零可空列走严格编码）、恒等式校验 |
| 2 | `contracts/example/DwsMeituanOrderStatusDailyReadModel.java` | `platform-contracts` | Read Contract（DRAFT + 计算 Digest）+ `QueryDefinition` |
| 3 | `contracts/example/DwsMeituanOrderStatusDailyDatasetDefinition.java` | `platform-contracts` | `BusinessDatasetDefinition` 实现 |
| 4 | `contracts/window/DwsWindowReference.java` | `platform-contracts` | `dws-window://{statDate}` 解析/格式化/`version` 计算 |
| 5 | `workerruntime/execution/dws/DwsWindowInputResolver.java` | `worker-runtime` | 校验 ref + 摘要 → 1 条输入（窗口描述 JSON） |
| 6 | `workerruntime/execution/dws/DwdOrderDailyAggregateSource.java` | `worker-runtime` | 只读领域服务：时区边界、聚合、摘要 |
| 7 | `workerruntime/execution/executor/MeituanOrderDwsDailyAggregateExecutor.java` | `worker-runtime` | `MEITUAN_ORDER_DWS_DAILY_AGGREGATE`，产出恰好一行 |
| 8 | `workerruntime/execution/output/DorisDwsMeituanOrderStatusDailyWriter.java` | `worker-runtime` | 表/列硬编码，`INSERT` 17 列，按四元组 `read` |
| 9 | `workerruntime/execution/output/DwsMeituanOrderStatusDailyOutputTypeWriter.java` | `worker-runtime` | `ClaimOutputTypeWriter`，走**严格** `parseSingleRow` |
| 10 | `dataservice/queryexecution/reader/DorisDwsMeituanOrderStatusDailyPhysicalReader.java` | `data-service` | 物理读取 + Manifest 证据核验 |
| 11 | `deploy/compose/doris/dws_meituan_order_status_daily.sql` | `deploy` | DWS DDL（17 列全带 COMMENT） |
| 12 | `platform-contracts/src/test/.../DwsMeituanOrderStatusDailyRowTest.java` | 测试 | 10 项 |
| 13 | `platform-contracts/src/test/.../DwsWindowReferenceTest.java` | 测试 | 8 项 |
| 14 | `worker-runtime/src/test/.../DwsWindowInputResolverTest.java` | 测试 | 5 项 |
| 15 | `worker-runtime/src/test/.../DwdOrderDailyAggregateSourceTest.java` | 测试 | 11 项 |
| 16 | `worker-runtime/src/test/.../MeituanOrderDwsDailyAggregateExecutorTest.java` | 测试 | 10 项 |
| 17 | `worker-runtime/src/test/.../DwsMeituanOrderStatusDailyOutputTypeWriterTest.java` | 测试 | 11 项 |
| 18 | `worker-runtime/src/test/.../DwsOutputContractTest.java` | 测试 | 3 项（真实输出→生产解析器） |
| 19 | `platform-management/src/test/.../DorisPhysicalOutputVerifierDwsMeituanOrderStatusDailyTest.java` | 测试 | 12 项 |
| 20 | `docs/investigation/developer-edition/E5-01-03-order-dws-minimal-implementation.md` | 文档 | 本报告 |

> 另有 2 个**临时验收脚本**（`deploy/dev/e5-01-03-*.{sh,py}`）仅用于本次 dev 运行，
> 见 §9「Git 变更」——它们不作为长期交付物，已从提交中排除。

### 2.2 修改（8 个，其中 7 个在 E5-01-02 §7.2 批准清单内 + 1 个必要缺陷修正）

| # | 文件 | 改动 | 是否在 §7.2 清单 |
|---|---|---|---|
| 1 | `platform-contracts/.../META-INF/services/...BusinessDatasetDefinition` | **+1 行** 数据集注册 | ✅ #13 |
| 2 | `worker-runtime/.../execution/WorkerExecutionRunner.java` | `resolveInputs` **+1 分支**（3 行）+ 构造器 +1 依赖 | ✅ #14 |
| 3 | `worker-runtime/.../doris/DorisWorkerOutputConfiguration.java` | **+3 `@Bean`**（DWS Writer、DWS 输出类型、聚合领域服务） | ✅ #15（多 1 个 Bean，见下注） |
| 4 | `data-service/src/main/resources/application-dev.yml` | `storage-profiles` **+1 项**，既有 7 项全部保留 | ✅ #16 |
| 5 | `platform-management/.../manifest/DorisPhysicalLocators.java` | `ALLOWED_TABLES` **+1**，新增常量 | ✅ #17 |
| 6 | `platform-management/.../manifest/DorisPhysicalOutputVerifier.java` | **+1 分支** + SELECT/DESC 常量 + expectedSchema + RowMapper | ✅ #18（第 6 次复制） |
| 7 | `deploy/dev/doris-poc-schema.sql` | **补 DWD / DIM / DWS 三层**建表 | ✅ #19（按 R5 建议一并补齐） |
| 8 | `deploy/compose/doris/dwd_meituan_order.sql` | **修正 `COMMENT` 子句位置** | ⚠️ 清单外，见 §2.3 |

> **注（#3 多出的 1 个 Bean）**：`DwdOrderDailyAggregateSource` 是只读领域服务，
> 同样只在 `platform.doris.enabled=true` 时有意义（需要真实 DWD 表），因此放在同一配置类。
> 它不引入新的平台分派逻辑，只是让 Spring 完成注入。

### 2.3 清单外的必要修正（必须说明原因，不隐瞒）

**`deploy/compose/doris/dwd_meituan_order.sql` 存在语法缺陷，已修正。**

- **现象**：该文件的 `COMMENT '...'` 写在 `DISTRIBUTED BY HASH(task_id) BUCKETS 1` **之后**。
  dev Doris 报错：`mismatched input 'COMMENT' expecting {<EOF>, ';'}`。
- **验证方式**：把表名替换为 `tmp_probe_dwd_meituan_order` 后单独执行该文件 → 同样报错；
  同目录 `dim_meituan_order_status.sql` / `ods_meituan_order.sql` 正常。
- **性质**：**基线既有缺陷，非本次引入**。DWD 表已存在于 dev Doris（E3-01 期间创建，
  当时可能手工调整过顺序），所以此前未暴露；但「全新环境一键 provision」会失败。
- **修正**：仅把 `COMMENT` 移到 `UNIQUE KEY (...)` 之后、`DISTRIBUTED BY` 之前，
  **不改任何列定义、类型、COMMENT 文本**。Doris 不接受 `COMMENT` 出现在 `DISTRIBUTED BY` 之后。
- **影响面**：只影响 DDL 文件的执行顺序，不影响已存在的物理表结构，也不影响任何 Digest
  （COMMENT 与 `schemaDigest` 无关）。`deploy/dev/doris-poc-schema.sql` 中新增的 DWD 段同样按正确顺序书写。
- **回归证据**：`deploy/dev/doris-poc-schema.sql` 现在可整文件重复执行成功（`IF NOT EXISTS` 幂等），
  四层表的 COMMENT 覆盖率实测为 26/26、26/26、14/14、17/17。

---

## 3. 订单 DWS 实现结构与调用链

### 3.1 分层（业务规则不侵入平台）

| 层 | 组件 | 位置 | 职责 | 是否平台代码 |
|---|---|---|---|---|
| 输入通道 | `DwsWindowReference` | `platform-contracts` | 解析/校验 `dws-window://{statDate}`，计算 `version` | 是（与 `OdsRowReference` 同构同位置） |
| 输入通道 | `DwsWindowInputResolver` | `worker-runtime/execution/dws/` | 校验 ref + 摘要，产出恰好 1 条输入 | 是 |
| 平台分派 | `WorkerExecutionRunner.resolveInputs` | `worker-runtime/execution/` | **仅按 scheme 前缀选解析器**（+3 行） | 是 |
| 业务 | `DwdOrderDailyAggregateSource` | `worker-runtime/execution/dws/` | 只读领域服务：时区边界、聚合、摘要 | 否（业务） |
| 业务 | `MeituanOrderDwsDailyAggregateExecutor` | `worker-runtime/execution/executor/` | 校验窗口、调领域服务、校验恒等式、序列化一行 | 否（业务） |

**通用解析器保持业务无关的证据**：`DwsWindowInputResolver` 只认识 `windowType=STAT_DATE`；
`DwsWindowInputResolverTest.resolvesExactlyOneJsonInputWithWindowDescription` 断言返回内容
**不含** `meituan` / `aggregate` / `dwd_meituan_order` 任一字样。
`aggregate_rule_version`（含时区）由 Executor 常量提供，**不进入 ref**。

### 3.2 真实调用链

```
POST /internal/tasks (taskType=MEITUAN_ORDER_DWS_DAILY_AGGREGATE,
                      inputRefs=[dws-window://2026-12-23, version=<sha256>])
  ↓ Task Control 创建 Task + Attempt（inputRefs 写入 context snapshot）
  ↓ Worker Runner claim
WorkerExecutionRunner.resolveInputs(snapshot)                    ← 本次唯一新增的平台分派
  ├─ ref 以 ods-row:// 开头   → OdsRowInputResolver（既有）
  ├─ ref 以 dws-window:// 开头 → DwsWindowInputResolver           ← 本次新增
  │     └─ 重算 sha256(规范化窗口 JSON)，与 inputRef.version 比对，不一致即 fail-closed
  └─ 其他                      → IngestionRawPayloadResolver（既有，未改动）
  ↓
MeituanOrderDwsDailyAggregateExecutor.execute(context)           ← 本次新增
  ├─ 校验窗口 JSON 恰好 2 字段、windowType=STAT_DATE、statDate 合法
  ├─ 调 DwdOrderDailyAggregateSource.aggregate(statDate)
  │     ├─ windowOf(statDate): Asia/Shanghai 自然日 → UTC 左闭右开区间（绑定参数）
  │     ├─ 一次 SELECT 读该日全部 DWD 行（只读 9 列）
  │     ├─ 五级去重排序键取每订单最新观测
  │     ├─ 状态分桶 + business_usable（复用 MeituanOrderStatusDimension.isBusinessUsable）
  │     └─ source_evidence_digest = sha256(Claim 四元组升序、竖线分隔、换行拼接)
  ├─ 校验 R8-a / R8-b 恒等式（不成立 → failed，不写行）
  └─ 零贡献行 → failed("MEITUAN_DWS_NO_DWD_ROWS_FOR_DATE")，不产出 0 行事实
  ↓
DwsMeituanOrderStatusDailyOutputTypeWriter.parse()               ← 本次新增
  ├─ 严格 parseSingleRow（非可空入口）
  └─ Claim 四元组由 ClaimIdentity 注入，Executor 不参与身份构造
  ↓
DorisDwsMeituanOrderStatusDailyWriter.write()
  └─ INSERT INTO data_platform_poc.dws_meituan_order_status_daily（17 列）
  ↓
Manifest → Validation（第 6 个 Verifier 分支）→ Publication → Pointer → Data Service 查询
```

### 3.3 六处关键约束的落地方式

| 约束（任务要求） | 落地方式 | 验证 |
|---|---|---|
| 解析器只识别 `windowType` + `statDate` | `DwsWindowReference.canonicalWindowJson` 固定 2 字段；Resolver 不解析业务 | `DwsWindowReferenceTest`、`DwsWindowInputResolverTest` |
| 不在通用解析器加入美团/订单/DWS 聚合规则 | 内容断言不含 `meituan`/`aggregate`/表名 | `DwsWindowInputResolverTest` |
| `WorkerExecutionRunner` 只加通用分派 | `resolveInputs` +1 个 `if (supports(ref))` 分支 | `WorkerExecutionRunnerTest` 2 项新用例 |
| 业务聚合规则在订单 DWS Executor | 聚合逻辑全在 Executor + 领域服务内 | `DwdOrderDailyAggregateSourceTest` |
| 统计时区 Asia/Shanghai | `BUSINESS_ZONE = ZoneId.of("Asia/Shanghai")`；Java 换算，不用 Doris `CONVERT_TZ` | 边界测试 + dev 实测（见 §4.2） |
| 时区编码进 `aggregate_rule_version`，不新增列 | `meituan-order-dws-daily/v1+Asia/Shanghai`，17 列中无时区列 | `DwsMeituanOrderStatusDailyRowTest` |
| `latest_source_event_at` 保留原始来源时间 | 直接取 DWD `MAX(source_event_at)`，**不做时区转换** | `2026-12-24` 行实测（见 §4.2） |
| `business_usable` 纯函数、不引入 DIM JOIN | 调 `MeituanOrderStatusDimension.isBusinessUsable(evidence)` | 全部 8 行 DWD 无一 JOIN |
| 零贡献行直接失败 | `Optional.empty()` → `MEITUAN_DWS_NO_DWD_ROWS_FOR_DATE` | dev 实测（见 §7.3） |
| 严格 `parseSingleRow` | `nullableColumns()` 返回空集；`parseSingleRow` | `DwsMeituanOrderStatusDailyOutputTypeWriterTest` |
| Row 用 `canonicalBytes` | 零可空列 → `canonicalBytes(List.of(...))` | `DwsMeituanOrderStatusDailyRowTest` |
| 全表不得有可空列 | 17 列全 `NOT_NULL`，三处一致（Schema/DDL/Writer） | `DESC` + 实测 17/17 `No` |
| 五级去重排序键完整实现 | `LATEST_OBSERVATION_FIRST`（5 级降序） | `deduplicationIsDeterministicWhenSourceEventAtTies` |

---

## 4. 测试数据如何通过真实 Ingestion 链路产生

**未执行任何 `INSERT INTO ods_meituan_order` / `dwd_meituan_order`。** 全部数据经真实回调入口产生。

### 4.1 链路与场景

```
POST /internal/ingestion/meituan/callbacks/order-status  (form-urlencoded + MD5 sig)
  → 原始报文留存（ingestion_source_raw_callback）
  → MD5 验签（合成密钥，证据等级 SYNTHETIC_TEST）
  → form → JSON 映射 → IngestionEventService.ingest（同事务写 record + outbox）
  → Kafka dp.ingestion.record-accepted.v1
  → Task Control（sourceId 路由 → taskType=MEITUAN_ORDER_OBSERVATION）
  → Worker：MeituanOrderExecutor → Doris ods_meituan_order
  → 再以 ods-row:// 建 DWD 任务 → MeituanOrderDwdExecutor → dwd_meituan_order
```

### 4.2 覆盖的四类场景（真实运行结果）

| 场景 | 订单号 | 做法 | 实测结果 |
|---|---|---|---|
| **同一订单的不同状态回调** | `E2E02D-FC372791BD4C` | 追加 `status=8`（COMPLETED），`timestamp=2026-12-23T06:30:00Z`（严格晚于既有 `03:28:21Z`） | ODS 6→7；DWD 5→6；该订单最新观测变为 `COMPLETED/VERIFIED_OFFICIAL` |
| **重复回调（同一次回调重复投递）** | 同上 | 原样再发一次（同 order/status/timestamp） | Ingestion **幂等吞掉**：`sourceEventId` 相同，ODS **未**新增行（仍 7） |
| **同一输入被重复 Claim 转换** | `E2E02D-FC372791BD4C` | 既有 4 行 DWD 共享 `source_task_id=b53849ce…` + 同一 `source_raw_payload_sha256` | 去重后仍计 1 单（见 §5.1 证明） |
| **跨 UTC 日期边界、不同统计日** | `E5B-BOUNDARY-NEXT` / `E5B-BOUNDARY-PREV` | NEXT: `ctime=2026-12-23T16:30:00Z`（UTC 日 12-23，北京 12-24 00:30）；PREV: `ctime=2026-12-22T16:30:00Z`（UTC 日 12-22，北京 12-23 00:30） | 分别落入 `stat_date=2026-12-24` 与 `2026-12-23`（见 §5.2） |

### 4.3 三种「重复」的严格区分（任务明确要求）

| 概念 | 判别依据 | 实测 |
|---|---|---|
| **同一回调的重复处理** | Ingestion 的 `sourceEventId`（业务键+回调类型+来源时间）相同 → 幂等，**不产生新 ODS 行** | 重复投递后 ODS 仍为 7 行 |
| **不同回调产生的状态观测** | 不同 ODS 行（`source_task_id` 不同）→ 同一订单的多次观测 | `b53849ce…`(status=2) 与 `fb9a6eee…`(status=8) |
| **不同订单** | 不同 `order_id` | `E2E02D…` / `E3C…` / `E5B-BOUNDARY-PREV` / `E5B-BOUNDARY-NEXT` |

---

## 5. 去重与统计结果（数据库查询核对）

### 5.1 去重证据：4 次重复 Claim 不等于 4 个业务回调

```sql
SELECT task_id, claim_generation, source_task_id, LEFT(source_raw_payload_sha256,8), raw_status, order_status, source_event_at
FROM dwd_meituan_order WHERE order_id='E2E02D-FC372791BD4C' ORDER BY source_event_at, task_id;
```

| task_id | gen | source_task_id | src_digest8 | raw_status | order_status | source_event_at |
|---|---|---|---|---|---|---|
| `1fa16401…` | 1 | `b53849ce…` | `3ede8f1d` | 2 | UNVERIFIED | 03:28:21Z |
| `7520c21f…` | 1 | `b53849ce…` | `3ede8f1d` | 2 | UNVERIFIED | 03:28:21Z |
| `a0a568d8…` | 1 | `b53849ce…` | `3ede8f1d` | 2 | UNVERIFIED | 03:28:21Z |
| `fff80a13…` | **4** | `b53849ce…` | `3ede8f1d` | 2 | UNVERIFIED | 03:28:21Z |
| `784244ab…` | 1 | `fb9a6eee…` | `fc785547` | **8** | **COMPLETED** | **06:30:00Z** |

**定性**：前 4 行的 `source_task_id` 与 `source_raw_payload_sha256` **完全相同** → 指向**同一条 ODS 行**，
是同一条 ODS 行被 **4 次独立 Claim 重复转换**（其中一次 `claim_generation=4`）。
第 5 行 `source_task_id` 不同 → 才是**真正的新回调**。

### 5.2 统计结果：DWS 实表 vs 独立推导

**DWS 实表（`dws_meituan_order_status_daily`，3 行）**

| stat_date | dwd_row_count | order_count_total | accepted | completed | cancelled | unverified | unknown | business_usable | not_usable | latest_source_event_at | source_evidence_digest |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 2026-12-23 | 7 | 3 | 2 | 1 | 0 | 0 | 0 | 3 | 0 | 2026-12-23T06:30:00Z | `f6a45049…a5d6` |
| 2026-12-23 | 7 | 3 | 2 | 1 | 0 | 0 | 0 | 3 | 0 | 2026-12-23T06:30:00Z | `f6a45049…a5d6` |
| 2026-12-24 | 1 | 1 | 1 | 0 | 0 | 0 | 0 | 1 | 0 | 2026-12-23T16:35:00Z | `3415ebd4…2e28` |

> 第一、二行是**同口径两次运行**（为走通发布链路重跑一次），`stat_date` 相同、
> `contentDigest` 与 `source_evidence_digest` **完全相同** → 证明聚合是确定性的（同一输入 → 同一结果），
> 也直观展示「同一 stat_date 可因重跑存在多行」。
>
> **[E5-03 订正]** 此处原写「消费方需按 `claim_generation` 去重」，该表述已作废：`claim_generation` 只在同一 work_item 内递增、不可跨 work_item 比较，`task_id` 是随机 UUID 不代表时间序，当前不存在可靠的跨独立运行结果排序依据。观测事实（两行 `contentDigest` 与 `source_evidence_digest` 完全相同）不变。

**独立推导（纯 Python 从 Doris 原始行重算，未使用 Java 代码）**

```
2026-12-23: dwd=7 total=3 acc=2 comp=1 unver=0 usable=3 latest=2026-12-23T06:30:00Z digest=f6a45049…a5d6
2026-12-24: dwd=1 total=1 acc=1 comp=0 unver=0 usable=1 latest=2026-12-23T16:35:00Z digest=3415ebd4…2e28
```

**逐字段完全相等。**

### 5.3 UTC 边界证据（本任务最关键的一条）

| 订单 | `order_created_at`（UTC） | UTC 日期 | 北京自然日 | 实际 `stat_date` |
|---|---|---|---|---|
| `E5B-BOUNDARY-PREV` | `2026-12-22T16:30:00Z` | 2026-12-22 | **2026-12-23 00:30** | **2026-12-23** ✅ |
| `E5B-BOUNDARY-NEXT` | `2026-12-23T16:30:00Z` | 2026-12-23 | **2026-12-24 00:30** | **2026-12-24** ✅ |

若按 UTC 切日，这两个订单会分别落到 `12-22` 和 `12-23`，**与实测结果不同**。
因此该测试真正区分了「UTC 切日」与「中国自然日切日」两种实现，而不是恰好相同。

**`latest_source_event_at` 未被篡改的证据**：`2026-12-24` 行的 `latest_source_event_at = 2026-12-23T16:35:00Z`，
其 UTC 日期（12-23）**不等于**该行的 `stat_date`（12-24）。这证明该列保留的是**原始来源时间**，
没有因为统计时区换算而被改写。

---

## 6. Doris 表结构与数据库查询结果

### 6.1 建表与结构一致性

`deploy/compose/doris/dws_meituan_order_status_daily.sql` 已在 dev Doris 执行成功。

`DESC` 实测 17 列，全部 `Null = No`（零可空列），KEY 顺序为 Claim 四元组：

```
task_id varchar(128) No true | attempt_id varchar(128) No true
fencing_token bigint No true | claim_generation bigint No true
stat_date varchar(10) No false | aggregate_rule_version varchar(64) No false
dwd_row_count bigint No false | order_count_total bigint No false
order_count_accepted/completed/cancelled/unverified/unknown bigint No false
order_count_business_usable / not_business_usable bigint No false
latest_source_event_at varchar(32) No false | source_evidence_digest char(64) No false
```

**与代码一致性的三处交叉验证**：
1. `ClaimOutputSchema.SCHEMA` 列名/类型/KEY/可空 17 列逐项匹配（`DwsMeituanOrderStatusDailyRowTest` 断言）；
2. `DorisPhysicalOutputVerifier.expectedDwsMeituanOrderStatusDailySchema()` 与 `DESC` 逐列相等
   （Validation 实际执行了 `DESC` 比对并通过 → 见 §7.2）；
3. `DorisDwsMeituanOrderStatusDailyPhysicalReader.EXPECTED_SCHEMA` 同样相等（查询实际读通了 → 见 §7.4）。

### 6.2 COMMENT 完整性（实测 `information_schema`）

| 表 | 列数 | 有 COMMENT 的列数 | 表级 COMMENT |
|---|---|---|---|
| `ods_meituan_order` | 26 | **26** | SET |
| `dwd_meituan_order` | 26 | **26** | SET |
| `dim_meituan_order_status` | 14 | **14** | SET |
| `dws_meituan_order_status_daily` | 17 | **17** | SET |

DWS 每个字段 COMMENT 均含：字段含义、使用场景、`NULL` 语义（本表无）、示例值；
关键列还写明易误解点（如 `dwd_row_count` 绝不是订单数、`UNVERIFIED ≠ 待接单`）。

### 6.3 `deploy/dev/doris-poc-schema.sql` 补齐

原文件只有 4 张表（缺 DWD / DIM / DWS，E5-01-02 R5 已记录）。本次补齐为 **7 张表**，
并实测**整文件可重复执行**（`IF NOT EXISTS` 幂等）：

```
dim_meituan_order_status  dwd_meituan_order  dws_meituan_order_status_daily
ods_meituan_order  ods_order_poc  ods_payment_poc  poc_events
```

全新环境现在可以一键 provision 四层结构。

---

## 7. 测试执行清单及通过/失败/未执行状态

### 7.1 单元 / 契约 / 回归测试

命令：

```bash
./mvnw -B -ntp -o -pl platform-contracts,services/worker-runtime,services/platform-management,services/data-service \
  -am test -Dtest='DwsMeituanOrderStatusDailyRowTest,DwsWindowReferenceTest,DwsWindowInputResolverTest,
    WorkerExecutionRunnerTest,DwdOrderDailyAggregateSourceTest,MeituanOrderDwsDailyAggregateExecutorTest,
    DwsMeituanOrderStatusDailyOutputTypeWriterTest,DwsOutputContractTest,
    DorisPhysicalOutputVerifierDwsMeituanOrderStatusDailyTest,DorisPhysicalOutputVerifierDimMeituanOrderStatusTest,
    DorisPhysicalOutputVerifierOdsMeituanOrderTest,MeituanOrderStatusMappingTest,OdsRowReferenceTest,
    ClaimOutputContentParserTest,OdsMeituanOrderRowTest,MeituanOrderDwdExecutorTest,MeituanOrderStatusDimExecutorTest,
    DwdMeituanOrderOutputTypeWriterTest,DimMeituanOrderStatusOutputTypeWriterTest,MeituanOrderOutputContractTest,
    DorisDwdMeituanOrderPhysicalReaderTest,DorisMeituanOrderPhysicalReaderTest,MeituanOrderStatusDimensionTest,
    OdsMeituanOrderReadModelTest,DimMeituanOrderStatusReadModelTest,DwdMeituanOrderRowTest,
    WorkerExecutionPollingLoopTest,MeituanOrderExecutorTest,MeituanOrderRegistrationTest,
    DorisWorkerOutputWriterAdapterMeituanOrderTest' -Dsurefire.failIfNoSpecifiedTests=false
```

| 模块 | 结果 |
|---|---|
| platform-contracts | **64 / 64** |
| platform-management | **27 / 27** |
| worker-runtime | **124 / 124** |
| data-service | **9 / 9** |
| **合计** | **224 / 224 通过**，BUILD SUCCESS |

**本次新增测试 70 项**，全部通过：

| 测试类 | 项数 | 覆盖重点 |
|---|---|---|
| `DwsMeituanOrderStatusDailyRowTest` | 10 | 17 列零可空、列序、KEY 顺序、规范化字节可复现、计数为负拒绝、`stat_date` 严格日历校验（`2026-02-30`）、`latest_source_event_at` 非空且固定格式、摘要 64 位小写十六进制、R8-a/R8-b |
| `DwsWindowReferenceTest` | 8 | 合法日期、`2026-02-30` 拒绝、非零填充拒绝、多余路径段/无表名段拒绝、窗口 JSON 固定 2 字段、`version` 恒定 |
| `DwsWindowInputResolverTest` | 5 | ref 数量≠1、摘要不匹配 fail-closed 且不返回内容、成功返回 1 条 `application/json`、**内容不含业务字样** |
| `DwdOrderDailyAggregateSourceTest` | 11 | **摘要复现 `d6dac498…`**、表一/表二期望值、去重改变状态归属但不改变订单数、并列 `source_event_at` 时五级键确定性、UTC 边界四组换算、绑定参数断言、空日返回 empty、查询失败独立错误码 |
| `MeituanOrderDwsDailyAggregateExecutorTest` | 10 | 恰好一行、**9 个计数列必须是 JSON 字符串**、零行→`MEITUAN_DWS_NO_DWD_ROWS_FOR_DATE`、非法日期返回 failed 不抛异常、窗口字段数/类型校验、R8-a/R8-b 违反即失败、查询失败与空日错误码区分、时间格式 fail-closed |
| `DwsMeituanOrderStatusDailyOutputTypeWriterTest` | 11 | Claim 身份注入、零可空声明、`output_type` 不匹配、多/少列拒绝、非文本值拒绝、计数为负/非数字拒绝、恒等式违反拒绝、恰好一行、Locator 形态、跨类型 insert 拒绝 |
| `DwsOutputContractTest` | 3 | **Executor 真实输出字节 → 生产解析器**、逐字段相等、9 列全为字符串、Digest 跨次稳定 |
| `DorisPhysicalOutputVerifierDwsMeituanOrderStatusDailyTest` | 12 | 正常核验、可空声明漂移拒绝、缺列拒绝、未找到、多行歧义、`contentDigest`/`byteSize` 篡改、`rowCount != 1`、跨数据集伪装拒绝、V2 规则拒绝、白名单、身份不匹配、非白名单表 |
| `WorkerExecutionRunnerTest`（新增 2 项） | 2 | `dws-window://` **调用 dwsWindowInputResolver 而非 rawPayloadResolver**；解析失败不进入 Executor、不提交结果 |

### 7.2 Dev 端到端（真实运行）

| # | 环节 | 结果 | 证据 |
|---|---|---|---|
| 1 | 7 服务启动（`WORKER_RUNTIME_RUNNER_ENABLED` / `DORIS_ENABLED` / bootstrap / manifest-registration 全开） | **PASS** | 全部 `/actuator/health` = 200 |
| 2 | Executor 注册 | **PASS** | `Registered Worker Executors: taskTypes=[…, MEITUAN_ORDER_DWS_DAILY_AGGREGATE, …]` |
| 3 | 数据集发现与契约发布 | **PASS** | `datasets=[…, dataset.example.dws-meituan-order-status-daily]`，`status=PUBLISHED`，`contractDigest=761b2f5b…58d3` |
| 4 | 真实 Ingestion 回调（跨状态） | **PASS** | `{"data":"ok"}`，`ingestion_id=eab07f63-…` |
| 5 | ODS 写入 | **PASS** | `ods_meituan_order` 6→7 |
| 6 | DWD 转换 | **PASS** | `dwd_meituan_order` 5→6（`status=8`/`COMPLETED`） |
| 7 | DWS 聚合写入 | **PASS** | `stat_date=2026-12-23` 行，9 计数与独立推导逐字段相等 |
| 8 | Manifest 登记 | **PASS** | `status=OUTPUT_REGISTERED`，`memberCount=1`，`storageProfileId=doris-example-dws-meituan-order-status-daily-v1` |
| 9 | **Validation（第 6 个 Verifier 分支）** | **PASS** | `result=PASSED`，`intentState=READY_TO_PUBLISH` |
| 10 | Publication 准备 | **PASS** | `status=PREPARED` |
| 11 | Publish 提交 | **PASS** | `pointerRevision=1` → 后续 `2` |
| 12 | Pointer 指向正确版本 | **PASS** | 成员 `physicalLocator` 指向 DWS 表、`rowCount=1`、`schemaDigest=78304cb4…` |
| 13 | Data Service 查询 | **PASS** | `HTTP 200`，`totalRows=1`，字段与 §5.2 逐项相等 |

### 7.3 零贡献行失败关闭（真实运行）

以 `dws-window://2026-12-25`（DWD 中无该日数据）建任务：

| 观测 | 结果 |
|---|---|
| Task/Attempt 状态 | `FAILED` |
| DWS 表行数 | **保持 2 行未增**（未产出 0 行事实） |
| 结论 | **PASS** —— 平台无法区分「该日无订单」与「上游未就绪」，因此失败而不是断言 0 |

### 7.4 未执行 / 未验证（如实标注，不写成通过）

| # | 项 | 状态 | 说明 |
|---|---|---|---|
| N1 | **Doris 集成测试（`DORIS_IT_ENABLED=true` 门控）** | **未执行** | 本次未新增 `DorisDwsMeituanOrderStatusDailyWriterAdapterIntegrationTest` 等门控测试类；DWS 的写入/读回/核验改由 §7.2 的**真实 dev 运行**覆盖（实际写表、实际 `DESC`、实际查询），但**没有**「同 Claim 重试幂等」与「不同内容冲突 → `OutputConflictException`」的自动化集成测试 |
| N2 | 全量 `./mvnw test` | **未执行** | 仅跑上述定向集合。基线已知存在依赖本地 MySQL 的环境类失败（见 E4-01 §6.2），与本次改动无关，未重复验证 |
| N3 | 真实美团回调验签 | **未验证** | 使用**合成密钥**（`SYNTHETIC_TEST`）。仓库无真实 `consumer_secret`（`NOT_AVAILABLE`），因此「实现与条文自洽」已验证，「与美团平台一致」**未验证** |
| N4 | 生产环境 | **未涉及** | 全部为 dev 环境（`data_platform_poc`），不得描述为生产业务验证 |
| N5 | DWD 数据冻结 / 快照一致性 | **未实现** | 见 §8.2 |

### 7.5 一次真实的配置阻塞（如实记录）

首次运行时 `WORKER_INGESTION_TOKEN` 未配置，Worker 读取原始报文返回 401
（`INGESTION_SERVICE_TOKEN_NOT_CONFIGURED`），导致首个 ODS 任务 `FAILED`。
补该环境变量后重启，链路贯通。**这是运行时配置缺失，未修改任何代码。**

另外 `WorkerExecutionRunner` 启用时必须显式提供 `lease-duration` 与 `heartbeat-interval`
（fail-closed 设计），缺省会导致启动失败 `RUNNER_LEASE_DURATION_INVALID`，已按 2m / 20s 配置。

---

## 8. 未完成事项与已知限制

### 8.1 未完成事项

| # | 事项 | 原因与影响 |
|---|---|---|
| L1 | **无调度能力** | `services/scheduler` 仍只有 `Application.java`。本次按日汇总靠**手工** `POST /internal/tasks`，按日自动汇总不在本期范围 |
| L2 | **Doris 集成测试缺位** | 见 §7.4 N1。写入幂等/冲突路径目前无自动化覆盖 |
| L3 | **单日行数上限未优化** | 聚合采用「一次查询读入该日全部 DWD 行 + Java 内聚合」。当前个位数行无影响；单日行数过大时需改为服务端聚合 + 可复现的行集合校验 |
| L4 | **一个已发布版本只含一个 Manifest 成员** | 实测发现：发布 `2026-12-23` 后查询 `2026-12-24` 返回 0 行，因为 `dataset_version` 只绑定单个 `manifest_id`（每个 Manifest 的 `memberCount=1`）。这是**现有平台设计**，不是本次缺陷；因此要让两个统计日同时可查，需平台具备多成员版本能力（或为每个统计日建独立 datasetId，但那会让 dataset 数量随日期增长）。本次验收分别发布了两个版本并各自查询通过 |
| L5 | 物理核验第 6 次复制 | 债务从 5 处增至 6 处。已记录抽象触发条件（第 7 张表，或出现第二处需同步改三处的需求） |
| L6 | 宽表状态列固化 | 新增状态值需新建 `datasetId`（Contract Digest 不可原地升级）。因枚举由代码封闭定义，代价可控 |

### 8.2 已知限制（不得被误读为已解决）

1. **数据范围无法冻结**：DWD 是可变表。同一 `statDate` 在 T1 与 T2 执行可能得到不同计数。
   本阶段**没有**实现 DWD 数据冻结或快照隔离，**不得声称已保证数据快照一致性**。
   替代做法是记录本次实际读了哪些行（`source_evidence_digest` + `dwd_row_count` + `latest_source_event_at`），
   使「同口径不同结果」**可审计、可解释**，而不是假装结果稳定。
2. **覆盖范围仅 DWD 已覆盖的订单**：当前 4 个订单，不是全量订单。
3. **`stat_date` 的业务含义仍需业务确认**：本次按 Asia/Shanghai 中国自然日（技术决策）。
   若业务要求「门店本地时区」，需改常量并提升 `aggregate_rule_version`，表结构与代码结构不变。
4. **文本字典序依赖固定时间格式**：区间过滤与去重排序依赖 `VARCHAR` 字典序等价时间序，
   仅在格式严格为 `YYYY-MM-DDTHH:MM:SSZ`（无小数秒）时成立。已用格式断言 fail-closed 保护。
5. **`UNVERIFIED` 不等于「待接单」**：本次数据中该桶已归零（因跨状态样本使最新观测变为 `COMPLETED`），
   但语义约束不变。

---

## 9. Git diff 检查结果

### 9.1 变更清单

**新增 20 个受版本管理的文件**（§2.1 的 1–20，不含临时脚本）。

**修改 8 个文件**（§2.2）。

**未纳入提交的临时验收脚本**（仅本地运行用，已从提交中排除）：
`deploy/dev/e5-01-03-start-services.sh`、`e5-01-03-run-services.sh`、
`e5-01-03-inject.py`、`e5-01-03-ods-digest.py`。

### 9.2 回归安全性核对

| 检查项 | 结果 |
|---|---|
| 既有 7 个 dataset 的 Contract Digest | **未变**（未触碰 ODS/DWD/DIM 的 ReadModel 与 Row） |
| `ClaimOutputContentParser` | **未修改**（其 7 项测试全部通过，校验标准未放宽） |
| `IngestionRawPayloadResolver` / `OdsRowInputResolver` / `OdsRowReader` | **未修改** |
| `ClaimRowCanonicalizer` | **未修改**（DWS 复用既有 `canonicalBytes`，未新增编码） |
| ODS / DWD / DIM 表结构与数据 | **未修改**（ODS/DWD 行数变化来自真实链路新增数据，非改表） |
| `DorisPhysicalOutputVerifier` 既有 5 个分支 | **未修改**（仅新增第 6 个分支；既有分支测试通过） |
| `WorkerExecutionRunner` 既有两类 scheme 行为 | **未变**（新增分支在 `ods-row://` 判断之后，未知 scheme 仍回退原始报文解析器） |

### 9.3 未做无关重构的确认

- 未抽象 `DorisPhysicalOutputVerifier`（Q5）
- 未新建 SPI / 插件框架 / `ExecutionInputResolver` 注册表
- 未实施 DDD / API-SDK / 架构骨架与业务代码拆分
- 未引入调度
- 未引入金额 / 门店 / 商品 / 支付 / 退款指标

---

## 10. source_evidence_digest 独立核对结果

| 统计日 | 贡献行数 | Java 实现产出 | 独立 Python 重算 | 一致 |
|---|---|---|---|---|
| 2026-12-23（补样本前，5 行） | 5 | `d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd`（单测固定） | `d6dac498…4fdd`（实施前独立算出） | ✅ |
| 2026-12-23（补样本后，7 行） | 7 | `f6a45049ac82953f28c0ecd5f190d07050c177001486307d7d84e908755ca5d6` | `f6a45049…a5d6` | ✅ |
| 2026-12-24（1 行） | 1 | `3415ebd41a3b478ce555e97b952a9e9e3eb7e3af938fb51eebc51df28e832e28` | `3415ebd4…2e28` | ✅ |

**未修改任何期望值来迁就实现**：`d6dac498…` 是实施前用 Python 按报告算法独立算出的，
Java 实现第一次跑通即产出该值（`DwdOrderDailyAggregateSourceTest.sourceEvidenceDigestReproducesIndependentlyComputedExpectation`）。

**可审计性**：`dwd_row_count` 与 `source_evidence_digest` 采用**同一范围**（去重前的全部贡献行），
因此摘要可反查到被计入行数的每一行。若两者口径不同，就无法解释「同口径不同结果」。

---

## 11. 文档技术债修正（business-extension-guide.md）

按 E5-01-02 §11.3 的最小修正方案执行，**未扩大为架构重构**：

| 修正 | 内容 | 结果 |
|---|---|---|
| §5.1.1 删除虚构类名 | 表格两处括注去掉 `DataTransformEngine` / `DataTransformRegistry`；删除整段「示例（`DATA_TRANSFORM`）」 | 全文 `DataTransform*` / `DorisTransform*` / `DATA_TRANSFORM` 命中数 **0** |
| §5.1.1 指向真实先例 | 新增段落指向 `OdsRowInputResolver` + `OdsRowReader`，并说明 DWS 的 `DwdOrderDailyAggregateSource` + `MeituanOrderDwsDailyAggregateExecutor` 即同一形态 | 已落地 |
| §9 物理核验数量 | 「三处（截至 `ods_meituan_order`）」→「**五处**（截至 E4-01）；E5-01-03 落地后为**六处**」 | 已修正 |
| §9 抽象触发条件 | 补「第 7 张表，或第二处需同步改三处」 | 已补 |

保留原有设计原则（允许注入无状态领域服务、禁止 Executor 注入 `DataSource`/`JdbcTemplate` 等），
仅删除不存在的类名。文档索引 `docs/README.md` 已加入 E5-01-03 条目。

---

## 12. 结论

# PASS（含 1 项未覆盖项与 1 项平台既有设计限制）

| 验收维度 | 结论 |
|---|---|
| `dws-window://` 输入通道（平台解析器业务无关） | **PASS** |
| 统计时区 Asia/Shanghai（含 UTC 边界真实样本） | **PASS** |
| 订单每日汇总（宽表，一日一行） | **PASS** |
| 五级去重（重复 Claim 与真实回调已区分） | **PASS** |
| 零贡献行失败关闭（不产出 0 行事实） | **PASS** |
| `source_evidence_digest` 与独立期望值一致 | **PASS**（3 组，含实施前独立算出的一组） |
| Doris Writer / Manifest / Verifier / Reader / 发布查询 | **PASS**（第 6 个 Verifier 分支实际执行并通过） |
| Doris Schema 与代码读写一致 | **PASS**（三处交叉验证 + 真实 `DESC`） |
| 四层表结构与 COMMENT 完整 | **PASS**（17/17、26/26、26/26、14/14；表级 COMMENT 全部 SET） |
| 定向测试 224 项 | **PASS** |
| Dev 真实端到端 + 数据库查询核对 | **PASS** |
| Doris 集成测试（幂等/冲突路径） | **未执行**（见 §7.4 N1，由真实运行覆盖但无自动化） |
| 生产验证 | **不适用**（全部 dev，不得描述为生产业务验证） |

**核心判断**：订单 DWS 示例已**真实跑通**，并能通过 Doris 数据库查询**独立验证**——
DWS 实表的 9 个计数、2 个时间/摘要字段与「纯 Python 从 DWD 原始行重算」的结果逐字段相等，
且 `2026-12-24` 这一行证明 UTC 日期边界与中国自然日边界被正确区分。

**必须同时知情的两点**：
1. **未实现 DWD 数据冻结**。同一 `statDate` 重跑可能得到不同计数；本实现用
   `source_evidence_digest` + `dwd_row_count` + `latest_source_event_at` 让差异**可审计**，
   但**不保证可复现**。
2. **一个已发布版本只含一个 Manifest 成员**（平台既有设计），因此两个统计日需分别发布。

---

## 13. Git 提交信息

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| Commit SHA | `451bda26c0d39fd183f875f237b69821b8660523` |
| Short SHA | `451bda2` |
| Commit Message | `feat(example): implement order DWS daily aggregate with real dev acceptance` |
| 变更规模 | 33 文件，+4581 / -10 |
| 父提交 | `e4f8cdc`（E5-01-02 评审报告） |

---

## 14. 提交与远端同步状态

| 项 | 结果 |
|---|---|
| 推送 | **成功**：`e4f8cdc..451bda2  feature/developer-edition-example -> feature/developer-edition-example` |
| 本地 vs 远端 | `git rev-list --left-right --count origin/...HEAD` → **`0  0`**（完全同步） |
| 分支状态 | `## feature/developer-edition-example...origin/feature/developer-edition-example`（无 ahead/behind 标记） |

### 14.1 提交后工作区状态（如实说明）

`git status` 仅剩 **4 个未跟踪的临时验收脚本**，已明确排除在提交之外：

```
?? deploy/dev/e5-01-03-inject.py          # 注入真实回调的临时脚本
?? deploy/dev/e5-01-03-ods-digest.py      # 计算 ODS 行摘要的临时脚本
?? deploy/dev/e5-01-03-run-services.sh    # 常驻启动 7 个服务的临时脚本
?? deploy/dev/e5-01-03-start-services.sh  # 早期启动脚本（已被 run-services 取代）
```

保留原因：它们含本地端口、合成密钥与运行路径，属一次性验收工具，不构成长期交付物
（符合 `docs/README.md`「一次性执行过程不进入长期上下文」）。**未跟踪，不影响仓库状态**。

### 14.2 服务状态

7 个 dev 服务**已全部停止**（`8082/8083/8084/8085/8087/8088/8089` 均返回 `000`）。
未清理 dev 环境中的历史僵尸 work item（沿用 E3-01-02 L2 的处理方式）。
