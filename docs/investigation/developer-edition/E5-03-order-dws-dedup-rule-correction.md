# E5-03：订单 DWS 去重规则订正

> 文档类型：**订正记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E5-02 架构复盘](E5-02-meituan-order-example-architecture-review.md)（P0-1 来源）、[E5-01-03 实现与验收](E5-01-03-order-dws-minimal-implementation.md)、[E5-01-02 方案评审](E5-01-02-order-dws-implementation-review.md)、[E5-01-01 现状核验](E5-01-01-order-dws-current-state-and-minimal-design.md)
> 状态：**已完成契约与文档订正**。本任务不修改 SQL 查询逻辑、Java 运行逻辑、表结构与数据库。

---

## 1. 任务性质与边界

这是**契约与文档订正**，不是业务功能开发。E5-02 §6.1.2 判定 DWS 的去重规则为 P0：规则本身无效，且被写入 DDL 注释与对外契约声明。

| 项目 | 处置 |
|---|---|
| DDL COMMENT / 表级 COMMENT | 订正 |
| `CompatibilityDeclaration` 声明文本 | 订正 |
| Row 契约类 Javadoc | 订正 |
| 历史记录中的规则描述 | 标注作废，保留原文 |
| SQL 查询逻辑 | **未修改** |
| Java 运行逻辑 | **未修改** |
| 表结构、字段、Key、索引 | **未修改** |
| 数据库 | **未修改** |
| 新字段 / 新排序机制 | **未引入** |
| 发布体系改造 | **未实施** |

---

## 2. 旧规则与失效原因

### 2.1 旧规则原文

```
-- Consumers MUST deduplicate by stat_date (max claim_generation, then max task_id).
```

中文版本：

```
同一 stat_date 可能因重跑存在多行，消费方应取最大 claim_generation（再取最大 task_id）的那一行。
```

### 2.2 为什么无效

| 事实 | 证据 |
|---|---|
| `claim_generation` **按 work_item 递增**，不是全局递增 | `WorkerExecutionClaimRepository`：`claim_generation = claim_generation + 1`；work_item 由 `(task_id, attempt_id)` 唯一标识，新建时为 0 |
| 两次独立运行 = 两个独立 task = 两个 work_item，**`claim_generation` 可能都是 1** | 同上 |
| `task_id` 是**随机 UUID**，不含时间顺序 | `TaskExecutionService`：`UUID.randomUUID().toString().replace("-", "")` |
| 受治理查询**只读单个 Manifest 成员**，看不到多行 | `QueryPlanner` 从单个 Manifest 取成员；`LocalWorkerManifestWriter` 恒传 `memberCount=1` |

**严格推论**：两次独立运行时「取最大 `claim_generation`」无法区分，「再取最大 `task_id`」退化为随机 UUID 的字典序比较，与「哪次更新」完全无关。该规则只在「同一 work_item 被重复 claim」这一窄场景下有效，而 E5-01-03 §5.2 实测的两行恰恰不是该场景。

---

## 3. 统一契约表述（当前生效）

以下表述已写入 DDL 注释、Row 契约 Javadoc 与 `CompatibilityDeclaration`：

1. **`claim_generation` 不能用于跨 work_item 的全局新旧排序**。它只在同一个 work_item 内递增，两次独立运行可能都是 1。
2. **随机 UUID 的 `task_id` 不代表执行时间顺序**，不能用于判断哪一行更新。
3. **当前不存在可靠的跨独立运行结果排序依据**。平台不提供行级新旧裁决。
4. **不得把任意一条记录描述为「最新有效结果」**。
5. **受治理查询只消费单个 Manifest 成员**：它只读取当前 Published Pointer 指向的 `dataset_version` 中的那一个成员，不返回多行，**不实现多行物理去重**。不得声称 API 已实现多物理行去重。
6. **直读物理表的消费方**须自行记录读取时刻的 `dataset_version` 与 Pointer revision；平台不代其判断新旧。
7. **不同 `aggregate_rule_version` 之间不得比较**（此约束继续有效）。

### 3.1 明确不做的事

本订正**不发明替代排序规则**。不引入 `aggregated_at` 之类的可排序列，不新增排序机制，不改造发布体系。E5-02 §6.1.4 已说明：若未来确有直读物理表的消费方，才需要新增真实可排序的时间列，**当前无此需求**。

---

## 4. 实际行为（如实说明，不作为排序依据）

- **写入**：`ClaimOutputTypeWriter.insert()` 只做精确插入，不实现存在则更新；幂等判定按 Claim 四元组。因此同一 `stat_date` 因重跑可存在多行。
- **发布**：一个 `dataset_version` 绑定一个 Manifest；Manifest 当前恒为单成员。
- **查询**：受治理路径解析当前 Published Pointer → 对应 `dataset_version` → 该版本的单个 Manifest 成员 → 物理表。返回行数不因物理表存在多行而增加。
- **可审计性**：DWS 行携带 `source_evidence_digest`（贡献行集合摘要）与 `dwd_row_count`（去重前行数），使「同口径不同结果」可解释；这不构成新旧排序。

---

## 5. 修改清单

| 文件 | 修改内容 |
|---|---|
| `deploy/compose/doris/dws_meituan_order_status_daily.sql` | 删除 `Consumers MUST deduplicate...` 指令，改为「无可靠新旧序」说明；订正 `task_id` / `claim_generation` 列注释；订正表级 COMMENT |
| `deploy/dev/doris-poc-schema.sql` | 同步上述三处（该文件与上者要求逐字一致） |
| `platform-contracts/.../DwsMeituanOrderStatusDailyReadModel.java` | 订正 `CompatibilityDeclaration` 声明文本 |
| `platform-contracts/.../DwsMeituanOrderStatusDailyRow.java` | 订正类 Javadoc 中的去重指令 |
| `docs/investigation/developer-edition/E5-01-01-...md` | 头部订正声明；§6.3 L3 行订正；§7.3 / §7.4 原文加订正说明 |
| `docs/investigation/developer-edition/E5-01-02-...md` | 头部订正声明；§3.6 L3 行订正；§3.7 / §3.8 原文加订正说明；R9 风险项更新 |
| `docs/investigation/developer-edition/E5-01-03-...md` | 头部订正声明；§5.2 注释订正（**实际观测结果未改动**） |
| `docs/investigation/developer-edition/E5-02-...md` | 头部后续说明；§6.1.2 原文引用加订正标注 |
| `docs/README.md` | 新增本文索引条目 |
| 本文 | 新增 |

### 5.1 结构性影响说明

`CompatibilityDeclaration.statement` 参与 Contract Digest 计算（`DatasetReadContractDigestCalculator` 将 `compatibility.statement` 纳入语义 JSON）。因此本订正会使 `dataset.example.dws-meituan-order-status-daily` 的 Contract Digest 变化。这是**文本订正的必要后果**，不是结构变更：

- 表结构、字段、类型、Key、索引**未变**，`schemaDigest` **未变**。
- 已发布证据（`contentDigest`、`source_evidence_digest`、行内容）**未受影响**：DDL 注释与契约声明均不参与 Manifest / content 校验。
- E5-01-03 记录的旧 `contractDigest`（`761b2f5b…58d3`）是**订正前的历史观测值**，保留不改。

---

## 6. 验证

| 项 | 方法 | 结果 |
|---|---|---|
| 旧规则全仓搜索 | `rg` 搜索 `max claim_generation`、`取最大 claim_generation`、`再取最大 task_id`、`deduplicate by stat_date` 等变体 | 仅剩历史记录中的原文引用（均已标注作废）与本文的引用 |
| DDL 结构未变 | `git diff` 仅触及注释行 | 列定义、类型、`UNIQUE KEY`、`DISTRIBUTED BY`、`PROPERTIES` 均未变 |
| Java 运行逻辑未变 | `git diff` 仅触及注释与声明字符串 | 无方法体、字段、校验逻辑变更 |
| SQL 查询逻辑未变 | `git diff` 无 SQL 语句变更 | 未变 |

**未执行**：未启动 Dev，未重跑 E5-01-03 验收，未执行 Doris 集成测试（本任务不涉及运行行为）。

---

## 7. 遗留

| # | 项 | 状态 |
|---|---|---|
| 1 | 物理表存在多行时如何选行 | **仍无答案**。本订正只删除错误承诺，不提供替代规则 |
| 2 | Pointer 单值导致按日数据集每次发布覆盖前一天 | E5-02 P1，**未处理** |
| 3 | 直读物理表需要真实时间列 | E5-02 §6.1.4 列为 P2，**当前无需求，未实施** |
| 4 | 其他层（ODS/DWD/DIM）同类规则 | DIM 的「按 `raw_status` 取最高 `mapping_rule_version`」不在本任务范围，未评估 |
