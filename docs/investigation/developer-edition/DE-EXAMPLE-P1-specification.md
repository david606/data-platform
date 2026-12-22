# DE-EXAMPLE-P1：Developer Edition Example 规格冻结

> **文档类型**：只读调查 + 实施规格（记录 / 派生材料）。不是 ADR，不冻结架构决策，不覆盖 `docs/architecture/`、`docs/development/`、`docs/integration/` 中的权威文档。
> **主题归属**：在 MTX Data Platform Developer Edition 现有骨架上，把美团外卖业务 Example 的 E1–E6 冻结为可执行、可验收的规格。
> **权威性**：规格记录。所有结论绑定下方 HEAD 与实测代码行号。计划状态 **Approved（规格冻结）/ 待实施**。三个阻断决策已于 `DE-EXAMPLE-P1-DECISION` 关闭，结论见 §3.5；未批准前不构成实施授权。
> **决策回写**：本文件已于 DE-EXAMPLE-P1-DECISION 轮次回写 B1（真正的 NULL）、B2（Executor 不直接操作数据库）、B3（合成验签 + `UNVERIFIED`）。受影响章节：§3.5（新增）、§5.4、§8.3、§8.4、§13.2、§15.1、§19。
> **P2 实测回写（P2-BUGFIX-01）**：P2 实施与审核发现三处规格与代码事实不一致，已按实测证据修订本文件：①§5.5 与 §7.1.4 的 `reason` 解码次数由「1 次」纠正为「2 次」；②§5.3 与新增 §5.3.1 明确「映射结果根层必须含业务键」，并记录该缺陷曾导致下游 `ORDER_ID_INVALID`；③新增 §5.3.2（个人信息未脱敏入库的边界）与 §5.3.3（退款族当前无可执行 taskType，不得配置路由）。以上均为证据驱动的纠正，不改变 E1–E6 的范围与阶段顺序。
> **上位文档**：[DE-EXAMPLE-01 规划](DE-EXAMPLE-01-plan.md)（本文件细化并纠正其 §6.4 方案命名）、[业务扩展开发指南](../../development/business-extension-guide.md)（权威）、[美团外卖首期接入契约与实施边界](../../integration/meituan-waimai-ingestion.md)（权威）、[美团外卖回调报文核验](../../integration/meituan-waimai-payload-analysis.md)（证据）。
> **维护责任**：工程负责人。更新触发条件：HEAD 变化、平台扩展点变化、样本集或官方协议变化、任一阶段完成并回写真实状态。
> **准入说明**：长期价值为「E1–E6 逐阶段可执行契约 + 真实代码映射 + 证据分级 + 验收标准」。`DE-EXAMPLE-01-plan.md` 只到「计划」粒度，且其中 `WAREHOUSE_TRANSFORM` 命名已被本轮决策替换为 `DATA_TRANSFORM`，需要一份可执行的冻结版本。未改 `docs/README.md`（调查/规格记录默认不进入日常上下文）。
> **本轮明确未做**：未修改任何 Java / SQL / DDL / DML / YAML / Shell / Compose / CI / 现有报告；未启动、停止或重启任何服务；未连接 MySQL / Kafka / Nacos / Doris；未写业务数据；未发布 Dataset；未创建业务测试数据；未新增应用服务；未实施 P2–P6；未提交、未推送 Git。

---

## 1. 任务背景与目标

### 1.1 背景

`DE-P0-02` 的结论是 **READY WITH CONDITIONS**：平台底座（JSON 接入 → MySQL/Outbox → Kafka → Task → Worker → Doris ODS → 人工发布 → Data Service 查询）已在 dev 真实基础设施上跑通，程序员可以开始第一来源接入开发。但**没有任何真实来源适配器**，也**没有任何数仓分层**。

`DE-EXAMPLE-01-plan.md` 给出了六阶段计划。本文件把该计划冻结为规格，并完成三项在计划阶段无法定论的工作：

1. 用实测代码行号确认「哪些是可直接复用的既有能力、哪些必须新增、哪些必须改平台核心」。
2. 把 `WAREHOUSE_TRANSFORM` 正式更名为 `DATA_TRANSFORM`，并给出与现有 `taskType` / 执行链路的兼容性分析。
3. 把证据从旧的五态（`VERIFIED_SAMPLE` / `VERIFIED_OFFICIAL` / `INFERRED` / `CONFLICT` / `MISSING_SAMPLE`）统一迁移到本任务规定的五态（见 §9）。

### 1.2 目标

产出一个**完整、真实场景、可运行、可学习、可扩展**的业务 Example 规格，使后续 P2–P6 的程序员能够：

- 明确每个阶段改哪些文件、改到什么程度、是否触碰平台核心；
- 明确每个阶段的验收命令与验收断言；
- 明确哪些业务事实有证据、哪些是合成、哪些根本没有数据；
- 明确哪些设计在现有代码下**做不到**，以及最小代价的替代路径。

### 1.3 非目标

替代美团或商家交易系统执行接单、取消、支付、退款；生产级美团业务系统；全量回调类型；多平台并行（京东 / POS / 淘宝）；Flink / Spark；XXL-JOB / DolphinScheduler；完整 IAM；DAG 引擎；管理 UI；Kubernetes；多租户；通用数据质量平台。

---

## 2. 执行前 Git 核验

| 项 | 实测 | 与预期 |
|---|---|---|
| 仓库 | `david606/data-platform` | — |
| 核验日期 | 2026-12-22 | — |
| 当前分支 | `feature/idea-developer-edition` | **一致** |
| 当前 HEAD | `3089b2a884e2069757b13e4d0ad51d64d1ec792a` | **一致** |
| HEAD 说明 | `docs(investigation): add DE-EXAMPLE-01 meituan business example plan` | — |
| `git status --porcelain` | 空（无已跟踪改动、无未跟踪可见文件） | **一致** |
| 是否切换分支 / 回退 | 否 | — |
| 是否提交 / 推送 | 否 | — |

工作区干净，分支与 HEAD 与任务指定基线逐字一致，本轮调查按预期开始，未发生任何需要停止并报告的差异。

### 2.1 与既有报告的关系

| 报告 | 记录 HEAD | 相对当前 HEAD |
|---|---|---|
| `DE-EXAMPLE-01-plan.md` | `aec2ea3` | 当前 HEAD 即其提交 |
| `DE-P0-02-business-development-readiness-assessment.md` | `4380475` | 之后 1 个 `docs(investigation)` 提交 |
| `DE-P0-01-PUBLISH-03.md` | `13b302d` | 之后 2 个 `docs(investigation)` 提交 |

`git log` 显示 `3089b2a` 之前全部为 `docs(investigation)` 文档提交。**Java / SQL / YAML / Compose / CI 与 `DE-P0-02` 的代码基准一致**，因此 `DE-AUDIT-03` 的代码缺口结论与 `DE-P0-01` 系列的运行证据在本 HEAD 同时成立。

**本分支不在 CI 触发列表**（`.github/workflows/ci.yml` L5-8 的 `branches` 为 `main`、`feat/08-04c-http-client-adr`、`architecture/data-write-publication-v1`、`feature/data-service-doris-reader`）。本 HEAD 无 GitHub Actions 证据。CI 默认走 LocalFile Manifest，**不能**替代 Doris 证据。

---

## 3. 已确认决策（不得重新讨论）

### 3.1 阶段顺序

| 序 | 阶段 | 交付物 | 依赖 |
|---|---|---|---|
| 1 | **P1** | 本规格文件 | — |
| 2 | **P2 / E1** | 美团数据接入 Adapter（`services/ingestion` 内） | P1 |
| 3 | **P3 / E2** | Doris ODS Example（订单 / 支付观察 / 退款） | P2 |
| 4 | **P5 / E5** | Gateway API Key 查询 + 授权 + 审计 | P3 |
| 5 | **P4 / E3+E4** | 统一模型 + 数仓分层 + `DATA_TRANSFORM` | P3 |
| 6 | **P6 / E6** | 开发手册与端到端文档 | P2–P5 |

P5 只依赖 P3（需要一个已发布数据集），可与 P4 并行。

### 3.2 E1 Adapter 位置

Adapter 位于 **现有 `services/ingestion`** 内部，**不新增第十个应用服务**。当前 `pom.xml` L24-33 已固定九个应用模块 + `integration-tests`，本轮不改变该结构。

理由（代码事实）：`IngestionEventService` 与 `ingestion_record` / `ingestion_event_outbox` 属同一 MySQL 库与同一事务边界。跨服务调用会引入分布式事务或跨服务 DB 访问，违反 `AGENTS.md` 规则 3。

### 3.3 `DATA_TRANSFORM` 命名

正式采用 **`DATA_TRANSFORM`**，替代 `WAREHOUSE_TRANSFORM`。

| 要求 | 落实 |
|---|---|
| 表示数据集之间的数据转换任务 | 名称不含存储 / 引擎字样 |
| 不绑定 Doris 或任何计算引擎 | 执行器实现是「Doris 执行器」；taskType 是「转换任务」 |
| 为 Doris / Flink / Spark 保留扩展 | 同一 taskType 下按 `engine` 字段分派执行器（§7.4） |
| 不改变现有 Ingestion 任务语义 | `PIPELINE_EXECUTION` / `PAYMENT_OBSERVATION` 完全不动（§7.2） |

**命名口径核验（实测）**：`taskType` 在四处被校验，规则一致为 `[A-Za-z0-9._:-]{1,64}`（Task Control）与 `[A-Z][A-Z0-9_]{0,63}`（Worker Registry）：

```57:57:services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionSourceRouteValidator.java
    private static final Pattern TASK_TYPE = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
```

```57:59:services/worker-runtime/src/main/java/com/mtx/dataplatform/workerruntime/execution/executor/WorkerExecutorRegistry.java
            if (executor == null || executor.taskType() == null
                    || !executor.taskType().matches("[A-Z][A-Z0-9_]{0,63}")) {
                throw new IllegalStateException("INVALID_WORKER_EXECUTOR_TASK_TYPE:" + owner);
```

`DATA_TRANSFORM`（13 字符，全大写 + 下划线）同时满足两侧，无需放宽任何正则。

**与现有三个 taskType 的关系**：

| taskType | 归属 Bean | 生效条件 | 本轮是否改动 |
|---|---|---|---|
| `PIPELINE_EXECUTION` | `MockWorkerExecutor` / `OrderWorkerExecutor`（互斥） | `worker-runtime.executor.mock.enabled` | **不动** |
| `PAYMENT_OBSERVATION` | `PaymentObservationExecutor` | `worker-runtime.executor.payment-observation.enabled`（默认 true） | **不动** |
| `DATA_TRANSFORM` | `DataTransformExecutor`（新增） | 新增开关（建议默认 false） | 新增 |

### 3.4 E5 查询安全

E5 必须覆盖：API Key 身份认证；Dataset 级授权；未认证 401；已认证无权限 403；有权限可查询；查询审计。

调用方身份必须由服务端验证 API Key 后确定，**不得信任客户端自行提交的 `X-Caller-Id`**。不建设完整 IAM。

### 3.5 三个阻断决策（DE-EXAMPLE-P1-DECISION 正式结论）

本节是本轮决策回写的**权威落点**。§13.2、§8.4、§5.4 与 §15.1 中标注为「待决策」的内容，以本节结论为准；与本节冲突的旧表述均已按本节改写。

#### 3.5.1 B1：NULL 语义 —— 采用真正的 NULL 支持（已决策）

**正式决策：**

| 项 | 结论 |
|---|---|
| NULL 支持 | **采用真正的 NULL**，不采用哨兵字符串 |
| 可空范围 | **只允许 Schema 明确声明可空的字段**传入 NULL |
| 哨兵字符串 | **禁止**作为 NULL 的替代 |
| 现有非空约束 | **不得全局取消**；既有 `parseSingleRow` 与 `canonicalBytes` 行为完全不变 |

**实现口径**：新增独立入口，**不放宽**既有入口。

- 解析：新增 `ClaimOutputContentParser.parseSingleRowWithNullables(...)`，接收「可空列集合」；仅对集合内列接受 `null` 或 `""` 并映射为 `null`；集合外列仍要求「存在 + 文本 + 非空白」。既有 `parseSingleRow` 一字不改。
- 规范化：新增 `ClaimRowCanonicalizer.canonicalBytesNullable(...)`，用**长度前缀 `-1`** 编码 NULL，与既有「非负长度 + UTF-8 字节」编码区分。既有 `canonicalBytes` 一字不改，已发布摘要零影响。
- Writer：`ClaimOutputTypeWriter` 新增 default 方法 `nullableColumns()`，默认返回空集；仅声明可空的输出类型覆盖它。`DorisWorkerOutputWriterAdapter` 按「是否声明可空列」选择解析入口。
- 数据库列定义：可空业务列在 Doris DDL 与 `ClaimOutputSchema.Column.nullable` 中同步声明为 `NULL`；Claim 四元组 KEY 列与输入证据列保持 `NOT NULL`。
- Reader：`PhysicalReadResult` 已允许字段值为 null（其 Javadoc 明确「字段值允许为 null，以表达存储层的 NULL 值」），但 `DorisOdsOrderPhysicalReader` L224 与 `DorisOdsPaymentPhysicalReader` L241 使用 `Map.copyOf(values)`，**遇到 null 会抛 NPE**。可空列的输出类型必须改用 `Collections.unmodifiableMap(new LinkedHashMap<>(values))`。
- 查询模型：`FieldDefinition.nullable=true` 表示该字段可能返回 null；`QueryDefinitionContractValidator` 不校验 nullable，**无需改动**。查询响应中 NULL 序列化为 JSON `null`，不得转为 `""` 或 `"NULL"`。

**完整兼容要求（六处必须同步）**：

1. **解析**：新增可空入口，既有入口不变（`platform-contracts`）。
2. **规范化**：新增 `-1` 长度前缀编码，既有编码不变（`platform-contracts`）。
3. **Writer**：`nullableColumns()` 默认空集，按声明分派（`worker-runtime`）。
4. **数据库列定义**：Doris DDL 与 `ClaimOutputSchema` 的 `nullable` 必须一致，否则 `DESC` 核验失败。
5. **Reader**：可空列必须避免 `Map.copyOf`，否则 NULL 触发 NPE（`data-service`）。
6. **查询模型**：`FieldDefinition.nullable` 声明与返回 `null` 语义一致，不做隐式转换。

**禁止事项**：不得把 `""` 当 NULL 落库；不得在 API 返回哨兵值；不得为了支持 NULL 而放宽 `parseSingleRow`（会影响已发布数据集）；不得把可空声明扩大到 Claim 四元组。

#### 3.5.2 B2：`DATA_TRANSFORM` 数据访问职责 —— Executor 不直接操作数据库（已决策）

**正式决策（职责分层）：**

| 组件 | 职责 | 禁止 |
|---|---|---|
| `DataTransformExecutor` | 任务入口、参数校验、执行编排、生命周期衔接 | **不直接操作数据库**；不持有 DataSource / Connection；不拼 SQL |
| `DataTransformEngine` | 定义转换执行抽象（`execute(Definition, Command) → EngineResult`） | 不绑定具体引擎 |
| `DorisTransformEngine` | Doris 专属转换实现 | 不承担 Task / Claim / 发布职责 |
| 数据访问组件（`DorisTransformDataAccess`） | 封装 SQL、连接、事务、读写细节 | 不接受调用方传入 SQL 片段或表名 |
| `DataTransformRegistry` | `transformId → Definition` 白名单 | 未知 id 明确失败 |

**现有 SPI 规范核验结论（关键）**：现有规范**已经支持**这种职责隔离，不需要扩大 Executor 权限。依据：

- `docs/architecture/09-worker-executor-spi-implementation.md` §2：「`WorkerExecutor` 声明精确的 `taskType`，并接收只读的 `ExecutionSnapshot`」；§4：「Executor 只收到不可变 Registration Snapshot，不接收 Claim Token、Claim Generation、Runner ID 或 Repository」。
- `docs/architecture/10-worker-runner-orchestrator-implementation.md` §3「事务与副作用边界」明确：「**Executor 不接触 Claim Token、Claim Generation、Runner ID、数据库、Repository、输出目录或发布指针**」。
- `docs/development/business-extension-guide.md` §5.1：「✅ 只做「输入校验 + 生成输出正文」；❌ 不接触 Claim 凭证、数据库、输出 Writer、发布控制」。

**因此：`DataTransformExecutor` 不注入 `dorisDataSource`，改为注入 `DataTransformEngine`。** 数据库访问下沉到 `DorisTransformEngine` 内部持有的数据访问组件。这样：

- 不触碰任何现有 SPI 条文，**无需修订 09 / 10 的权威约束**；
- 与 `business-extension-guide.md` §5.1 的「Executor 不接触数据库」一致；
- `WorkerExecutionContext` 不需要传递 DataSource 或连接，快照不可变性保持；
- 为 Flink / Spark 保留扩展位：新增 `FlinkTransformEngine` / `SparkTransformEngine` 实现同一 `DataTransformEngine` 接口，Executor 与 Registry 均不改。

**最小必要规范修订（唯一一处，且是补充而非放宽）**：在 `business-extension-guide.md` §5.1 增加一段「组合式 Executor 的允许形态」，说明：

- Executor 可以注入**无状态、无 Claim 凭证、无发布权限**的领域服务或引擎抽象；
- 数据库、连接、事务、SQL 细节必须封装在该引擎/数据访问组件内部；
- Executor 仍不得持有 `DataSource`、`Connection`、Repository、Claim 凭证或发布指针。

这属于**澄清既有边界的允许形态**，不是放宽权限。**不修改** `09-worker-executor-spi-implementation.md` 与 `10-worker-runner-orchestrator-implementation.md` 的约束条文。

**七项必须明确的机制**（详见 §8）：

| # | 机制 | 结论 |
|---|---|---|
| 1 | 多输入 Dataset | 现有 `inputRefs` 是 `List<ImmutableReference>`，契约支持多输入；但 `IngestionRawPayloadResolver` L71 只接受 1 个。本阶段用「**单条转换命令报文**携带 `inputTaskIds` 列表」表达多输入，不改解析器 |
| 2 | 输入版本固定 | 命令载荷显式列出 `inputTaskIds`，SQL 用 `WHERE task_id IN (...)` 参数化绑定；`input_task_ids_digest` 记录证据 |
| 3 | 多行处理 | Executor 处理任意行数；输出仍严格 1 行运行记录（`ClaimOutputContentParser` 单行约束不变） |
| 4 | 多输出 Dataset | **不支持**；每次转换写 1 张目标表 + 1 条运行记录。多表写入拆成多个 `transformId` |
| 5 | Task / Attempt / Fencing / Lease / Heartbeat | **完全复用**，零改动 |
| 6 | 幂等、重试、失败恢复 | Claim 级复用；转换级靠 `INSERT OVERWRITE` + 输入固定保证可重算；**至少一次语义，不宣称 exactly-once** |
| 7 | Manifest / Validation / Publication / Pointer | **完全复用**，但仅针对运行记录（1 成员） |

#### 3.5.3 B3：真实签名验证 —— 接受合成测试 + `UNVERIFIED` 标注（已决策）

**正式决策：**

| 项 | 结论 |
|---|---|
| 合法真实测试密钥 | **当前没有**，接受该事实 |
| 合成密钥 | **允许**用于实现逻辑测试 |
| 合成测试证据等级 | **只能是 `SYNTHETIC_TEST`** |
| 真实平台验签 | **继续标记 `UNVERIFIED`** |
| 是否可宣称真实美团验签通过 | **不得宣称** |
| 是否阻塞其他 Example 阶段 | **不阻塞** |
| 必须在何处体现 | **E1 验收报告**必须显式标注 |

**E1 验收报告必须包含的固定表述**（P2 交付时逐字使用）：

> 本轮验签验证使用合成密钥，证据等级 `SYNTHETIC_TEST`。真实美团平台签名验证为 `UNVERIFIED`，原因是当前没有合法真实测试密钥，且仓库内 12 份样本的 `sig` 均为 `REDACTED`。本结论不代表真实美团回调可被成功验签。

**禁止事项**：不得把合成密钥测试写成「验签通过」；不得用「实现自洽」暗示「与平台一致」；不得在 E1 验收报告中省略该标注；不得把该 `UNVERIFIED` 视为 P2 失败（它是证据缺口，不是实现缺陷）。

---

## 4. 现状盘点：复用 / 新增 / 必须改核心

### 4.1 可直接复用（不改代码）

| 能力 | 代码位置 | 证据等级 |
|---|---|---|
| Ingestion 事务（原始留存 + Outbox 同事务） | `services/ingestion/.../event/IngestionEventService.java` L123-147 | VERIFIED_SAMPLE（`DE-P0-01-VERIFY` §8.2） |
| 原始报文按摘要解析 | 同上 L158-164；`IngestionEventController` L53-61 | VERIFIED_SAMPLE |
| Outbox → Kafka `dp.ingestion.record-accepted.v1` | `ingestion/outbox/IngestionOutboxPublisher.java` L51-76 | VERIFIED_SAMPLE |
| 来源幂等唯一键 | `ingestion_record` `uq_ingestion_record_idempotency(source_id, source_instance_id, business_event_type, source_event_id)`（`V2__add_source_instance_identity.sql`） | VERIFIED_SAMPLE |
| Task Control 消费 + Inbox + Task 创建 | `task-control/.../ingestion/IngestionRecordAcceptedService.java` L124-173 | VERIFIED_SAMPLE |
| 消费重试 + DLT | `TaskExecutionConsumerRetryService`；`task-control.kafka.retry.max-attempts=5` | VERIFIED_SAMPLE |
| Task/Attempt/Fencing 权威状态 | `task-control/.../execution/TaskExecutionService.java` L53-89、L90-124 | VERIFIED_SAMPLE |
| Claim / Lease / Generation / 接管 | `worker-runtime/.../claim/WorkerExecutionClaimRepository.java` L45-127 | VERIFIED_SAMPLE |
| Heartbeat 续租 | `WorkerExecutionRunner.Heartbeat` L168-231 | 有代码未验证（执行窗口短于 5s，未采样到续租） |
| Executor SPI + 唯一 taskType 注册 | `WorkerExecutorRegistry` L42-73 | VERIFIED_SAMPLE |
| 单行输出类型 SPI + 注册表 | `ClaimOutputTypeWriter`、`WorkerOutputTypeRegistry` | VERIFIED_SAMPLE |
| Claim-aware 结果提交（两段事务 + 物理写入夹在中间） | `ClaimAwareExecutionResultService` L52-85 | VERIFIED_SAMPLE |
| Write Intent → Manifest → Validation → Prepare → Publish → Pointer | `platform-management/.../publication/**` | VERIFIED_SAMPLE（`DE-P0-01-PUBLISH-02/03`） |
| Data Service 按 Pointer 成员精确路由 Reader | `data-service/.../reader/PhysicalReaderRegistry.java` L23-53 | VERIFIED_SAMPLE |
| Gateway 认证过滤器（401 / 503） | `gateway/.../auth/CallerAuthenticationFilter.java` L73-100 | VERIFIED_SAMPLE |
| Identity API Key 校验（SHA-256，无明文） | `identity/.../apikey/ApiKeyAuthenticationService.java`、`ApiKeyCredentialRepository.java` | 有代码未验证（无可用明文正向调用） |

### 4.2 必须新增（不触碰既有行为）

见 §5–§8 各阶段清单。

### 4.3 必须修改的平台核心（不可避免，且已在权威文档中承认）

| # | 位置 | 改动 | 为什么不可避免 |
|---|---|---|---|
| M1 | `platform-management/.../manifest/DorisPhysicalLocators.java` L19 | `ALLOWED_TABLES` 白名单增加新表名 | 硬编码 `Set.of(LEGACY_TABLE, ODS_ORDER_TABLE, ODS_PAYMENT_TABLE)`；不在白名单的 locator 直接 `PHYSICAL_LOCATOR_INVALID` |
| M2 | `platform-management/.../manifest/DorisPhysicalOutputVerifier.java` L81-111 | `verify` 增加按表名分支 + 该表的 `expectedSchema()` | 按表名 if/else，且 `expectedSchema()` / `expectedPaymentSchema()` 是硬编码列清单（L243-253、L335-349） |
| M3 | `worker-runtime/.../doris/DorisWorkerOutputConfiguration.java` | 每个新输出类型加一个 `@Bean` | 注册表按 Bean 收集；不加 Bean 则 `UNSUPPORTED_WORKER_OUTPUT_TYPE` |
| M4 | `services/data-service/src/main/resources/application-dev.yml` | `storage-profiles` 追加（注意 `SPRING_APPLICATION_JSON` 是整体替换） | `PhysicalReaderRegistry` 双向强校验：配了 Profile 无 Reader → 启动失败；有 Reader 无 Profile → 启动失败 |

`business-extension-guide.md` §9 已如实记录 M1/M2 是「唯一仍需改平台逻辑的扩展点」，并说明抽象方案风险高于当前范围。本规格沿用该结论，不额外抽象。

> **纠正 `DE-EXAMPLE-01-plan.md` §6.2 第 8 项的表述**：计划把「注册 Writer Bean」列为「改平台代码 = 是」。严格说这是**加一个 Bean 声明**，不含分派逻辑（`DorisWorkerOutputWriterAdapter` L118-124 只按 `output_type` 查表）。本规格把它归为「装配扩展」，与 M1/M2 的「逻辑分支修改」区分开，避免把改动量算大。

---

## 5. E1：美团数据接入 Example

### 5.1 当前接入入口（实测）

| 入口 | 方法 / 路径 | 约束 | 位置 |
|---|---|---|---|
| 外部（经 Gateway） | `POST /api/ingestion/events/{ORDER\|PAYMENT\|REFUND}` | 逐条枚举，无通配 | `gateway/src/main/resources/application.yml` L27-52 |
| 内部 | `POST /internal/ingestion/events/{eventType}` | 需要五个 `X-*` 头 | `IngestionEventController` L31-52 |
| 原始报文读取 | `GET /internal/ingestion/records/{id}/raw-payload` | 返回 `X-Payload-SHA256` | 同上 L53-61 |

**四条硬约束（实测，决定 E1 的形态）**：

1. **只接受 `application/json`**：

```59:61:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/event/IngestionEventService.java
        if (!"application/json".equalsIgnoreCase(baseContentType(contentType))) {
            throw new IllegalArgumentException("CONTENT_TYPE_UNSUPPORTED");
        }
```

2. **body 必须是 JSON object**：

```74:77:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/event/IngestionEventService.java
        if (rawPayloadNode == null || !rawPayloadNode.isObject()) {
            throw new IllegalArgumentException("PAYLOAD_JSON_OBJECT_REQUIRED");
        }
```

3. **路由只按 `sourceId` 精确匹配，`Route` 只携带三个字段**：

```116:118:services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionRecordAcceptedService.java
        IngestionSourceRoutes.Route route = routes.getRoutes().get(sourceId);
        if (route == null) throw new IllegalStateException("INGESTION_SOURCE_ROUTE_NOT_CONFIGURED");
```

`Route` 定义为 `record Route(String pipelineId, String pipelineVersion, String taskType)`（`IngestionSourceRoutes.java` L63）。**`business_event_type` 入库但不参与路由。**

4. **成功返回 `IngestionReceipt` JSON，不是美团 ACK**：`IngestionEventController` L51 返回 `202`/`200` + `IngestionReceipt` 结构体。

**推论（必须写进实现约定）**：一个 `sourceId` 只能对应**一个** `taskType`。美团订单 / 支付观察 / 退款要走不同 Executor，**必须使用不同 `sourceId`**。若坚持单 `sourceId`，需把路由键扩展为 `(sourceId, eventType)`，属平台核心变更，**本规格不采用**。

### 5.2 Adapter 准确代码位置

新增包：`services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/source/meituan/`

| 新增类 | 职责 | 不做什么 |
|---|---|---|
| `MeituanCallbackController` | 接收 `POST` form，返回 `{"data":"ok"}` | 不解析业务字段 |
| `MeituanSignatureVerifier` | MD5 验签（排序、两次解码、空值参与） | 不写库 |
| `MeituanFormDecoder` | form 解析 + **选择性**二次解码 + 嵌套 JSON 解析 | 不做字段重命名 |
| `MeituanCallbackClassifier` | 按回调路径 / 字段识别通知类型，选 `sourceId` | 不做金额换算 |
| `MeituanEventMapper` | 映射为平台内部 JSON object | 不推断缺失值 |
| `MeituanRawCallbackStore` | 原始 form 原样留存（body bytes + Content-Type + 参数 + 验签结果 + 解析状态） | 不存 `sig` 明文值 |
| `MeituanRawCallbackRepository` | 上述表的读写 | — |
| `V3__create_meituan_raw_callback.sql` | 原始留存表 DDL | — |

**为什么必须有自己的原始留存表**：`ingestion_record.raw_payload` 存的是**转换后的 JSON**（`IngestionEventService` L139 `statement.setBytes(10, rawPayload)`），不是美团原始 form。任务要求「真实业务协议、脱敏真实样本和合成测试数据必须严格区分」，原始 form 必须可回溯。

**为什么不改 `event/` 下现有类**：`IngestionEventService` 的 JSON-only 校验是既有契约，被 `IngestionEventServiceReliabilityIntegrationTest` 等覆盖。适配器在**外部**完成 form → JSON object 转换后再调用现有服务，属零核心改动。

### 5.3 外部报文接收与解析流程

```text
POST form
  → ① 原样读取 body bytes + Content-Type
  → ② 原始留存（status=RECEIVED，同库事务）
  → ③ form 解析（parse_qsl 语义：decode 一次）
  → ④ 签名校验（§5.4）
       失败 → 留存 status=SIGNATURE_REJECTED，返回非 ok，不产生 Ingestion
  → ⑤ 通知类型识别 → 选 sourceId + BusinessEventType
  → ⑥ 嵌套字段选择性二次解码（§5.5）
  → ⑦ 映射为平台内部 JSON object（**根层必须含业务键**：订单族 `order_id`，退款族 `refund_id`）
  → ⑧ 调用 IngestionEventService.ingest(...)（现有事务 + Outbox）
       成功 → 留存 status=INGESTED + ingestionId
  → ⑨ 返回 {"data":"ok"}
```

**ACK 时序约束（必须遵守）**：只有第 ⑧ 步成功提交后，才允许返回 `{"data":"ok"}`。`IngestionEventService` 在**同一事务**内写 `ingestion_record` 与 `ingestion_event_outbox`（L123-152），因此「已 ACK 但消息丢失」在当前设计中不会发生。

**失败语义**：

| 场景 | 返回 | 是否写 Ingestion |
|---|---|---|
| 验签失败 | 非 `{"data":"ok"}`（建议 HTTP 200 + `{"data":"fail"}`，理由见 §10 风险 R1） | 否 |
| 通知类型不支持 | 非 ok | 否 |
| 字段缺失 / 类型非法 | 非 ok | 否 |
| Ingestion 提交失败 | 非 ok（让美团重试） | 否（事务回滚） |
| 重复回调（同幂等键同摘要） | `{"data":"ok"}` | 否（返回 `duplicate=true` 的既有记录） |
| 重复回调（同幂等键不同摘要） | 非 ok（`IngestionConflictException` → 409） | 否 |

### 5.3.1 映射结果的根层业务键契约（P2-BUGFIX-01 回写）

**为什么必须写清**：下游 `OrderWorkerExecutor`（`services/worker-runtime/.../executor/OrderWorkerExecutor.java` L79-84）读取的是**根层** `document.get("order_id")`，不是嵌套结构里的同名值。若适配器只把 `order_id` 放进 `fields`，Ingestion 与 Outbox 会正常成功，但 Task 进入 Executor 后必然以 `ORDER_ID_INVALID` 失败——P2 首轮实现即踩此缺陷，且当时的单元测试只断言到 Ingestion/Outbox，未能发现。

**契约要求**：

| 业务族 | 根层必须含 | 取值来源 | 缺失处理 |
|---|---|---|---|
| 订单族（441 / 440 / 855 / 969） | `order_id` | 报文同名原始字段 | 明确拒绝，不生成事件 |
| 退款族（205 part/agree） | `refund_id` | 报文同名原始字段 | 明确拒绝，不生成事件 |

**约束**：

- 业务键**只从来源报文同名字段读取**，不得从无关字段推导，不得伪造（例如不得用 `order_id` 冒充支付交易号）。
- 缺失或空白即拒绝，稳定错误码 `MEITUAN_BUSINESS_KEY_MISSING`。
- `fields` 与 `structured` 结构保留：`fields` 承载「原始字段名 → 解码后文本」，`structured` 承载白名单字段的 JSON 解析结果。三层职责不得混用。

**测试要求**：必须有测试把真实样本经 `MeituanFormDecoder → MeituanEventMapper → OrderWorkerExecutor` 串联验证，且调用**真实** Executor，不得仅用 Mapper 单元测试替代。对应实现见 `MeituanOrderExecutorContractTest`。

### 5.3.2 个人信息的入库边界（P2 实测，未脱敏）

**当前事实**：适配器**不对个人信息做脱敏**。`recipient_phone`、`recipient_name`、`wm_poi_phone`、`wm_poi_address` 等字段以原文写入：

- `ingestion_record.raw_payload`（转换后的平台 JSON）；
- `ingestion_source_raw_callback.raw_body`（原始 form 字节，唯一权威证据）；
- `ingestion_source_raw_callback.form_params_json`（仅 `sig` 置空）。

**已满足**：接入契约 §5 第 10 条要求「不写入普通业务日志」——适配器日志只记录 `rawCallbackId` / `notifyType` / 错误码，不打印任何个人信息或报文正文。

**未满足**：P1 与接入契约均未要求「入库脱敏」，当前实现也未做。仓库内 12 份样本本身已脱敏，因此该边界在 Example 范围内不构成数据泄露，但**接入真实生产流量前必须单独决策**：脱敏在留存层做还是查询层做、原始证据是否允许保留明文、留存期与访问控制如何设定。

**不得**据此声称「个人信息治理已完成」。

### 5.3.3 退款族当前没有可执行 taskType（P2 实测）

退款族映射结果的根层业务键是 `refund_id`。但现有两个 Executor 的输入契约都按 `order_id` 校验：

| Executor | taskType | 读取的业务键 |
|---|---|---|
| `OrderWorkerExecutor` | `PIPELINE_EXECUTION` | `order_id` |
| `PaymentObservationExecutor` | `PAYMENT_OBSERVATION` | `order_id` |

仓库内**没有** `REFUND_OBSERVATION` 或任何退款专用 Executor（P1 §6.1 已将其列为 E2/P3 待新增）。

**因此**：

- 退款事件可以正常接入 Ingestion 并进入 Outbox（P2 已验证）；
- 但**不得**在 `task-control.ingestion.routes` 中把 `meituan-waimai-refund` 配置成可执行路由——无论指向哪个现有 taskType 都会在 Executor 阶段失败；
- 在退款 Executor 就绪前，退款族的路由配置必须留空，并在配置注释中说明原因。

### 5.4 官方协议与签名验证流程

**算法条文（`VERIFIED_OFFICIAL`，来源指南第 42 页）**：

1. 除 `sig` 外，参数按**参数名字母序**用 `&` 连接；
2. 拼接 `请求URL + "?" + 排序参数串 + consumer_secret`；
3. UTF-8 MD5，取**小写十六进制**；
4. 验签写**两次解码**（先 UTF-8，再解码仍编码着的中文）；
5. **没有值的参数也要参与拼接**；
6. query 与 form 参数都参与签名。

**实现要求**：

- 不得硬编码只签某几个已知参数（`meituan-waimai-ingestion.md` §5 第 4 条）；
- 必须按**原始参数名**排序，不得先重命名；
- 空值必须以「`key=`」形式参与，不得跳过；
- `sig` 值**不得入库**、不得写日志（`meituan-waimai-payload-analysis.md` §5 `sig` 行）；
- 验签失败不得 ACK、不得写可信事实。

**证据状态（关键，不得美化）**：

| 项 | 状态 | 说明 |
|---|---|---|
| 算法条文 | `VERIFIED_OFFICIAL` | 指南第 42 页 |
| 两次解码 + 空值拼接的真实密钥复核 | **`UNVERIFIED`** | 12 份样本 `sig` 全为 `REDACTED`（实测），无法复算 |
| 合成测试密钥下的实现自测 | `SYNTHETIC_TEST` | 只能证明「实现自洽」，**不能**证明与美团一致 |
| 真实 `consumer_secret` | `NOT_AVAILABLE` | 仓库内无，且不得索取或落盘 |

**B3 正式决策（见 §3.5.3）**：接受当前没有合法真实测试密钥的事实。

| 项 | 决策 |
|---|---|
| 合成密钥 | **允许**用于实现逻辑测试 |
| 合成测试证据等级 | **只能是 `SYNTHETIC_TEST`** |
| 真实平台验签 | **继续标记 `UNVERIFIED`** |
| 是否可宣称真实美团验签通过 | **不得宣称** |
| 是否阻塞其他 Example 阶段 | **不阻塞** |
| 必须体现位置 | **E1 验收报告** |

**E1 验收报告必须逐字包含**：

> 本轮验签验证使用合成密钥，证据等级 `SYNTHETIC_TEST`。真实美团平台签名验证为 `UNVERIFIED`，原因是当前没有合法真实测试密钥，且仓库内 12 份样本的 `sig` 均为 `REDACTED`。本结论不代表真实美团回调可被成功验签。

**不得**把合成测试等同于真实平台签名验证；**不得**因该 `UNVERIFIED` 判定 P2 失败（它是证据缺口，不是实现缺陷）。

### 5.5 参数校验、异常处理与嵌套字段解码（本轮实测纠正）

**本轮实测结论（推翻「所有嵌套字段都要解两次」的粗略说法）**：

对 12 份样本逐一执行 `parse_qsl` → `unquote` → `json.loads`，结果如下。

| 字段 | 出现样本 | decode#1 后形态 | decode#2 后 | 需要解码次数 |
|---|---|---|---|---|
| `wm_poi_name`、`recipient_name`、`caution`、`wm_poi_address` | 订单 | **已是可读中文**（如 `示例门店`） | 再解会破坏 | **1 次（即 parse_qsl 已足够）** |
| `reason` | 2 份退款 | `%E5%B0%91...`（**仍是百分号编码**） | `少送错送` 可读中文 | **2 次**（P2 实测纠正，见下） |
| `poiReceiveDetail` | 4 份订单 | `%7B%22actOrder...` | `{"actOrder...}` 合法 JSON | **2 次** |
| `wmAppOrderFoods` | 4 份订单 | `%5B%7B%22food_name%22...` | `[{"food_name":"🍆招牌茄子包...` 合法 JSON | **2 次** |
| `activity` | 4 份订单 | `%5B%7B%22poiCharge%22...` | `[{"poiCharge":3.2,...` 合法 JSON | **2 次** |
| `food` | 2 份退款 | `%5B%7B%22app_food_code%22...` | `[{"app_food_code":"「精选辣椒油」"...` 合法 JSON | **2 次** |
| `order_tag_list`、`incmp_modules`、`fetch_pictures`、`delivery_pictures` | 配送 / 退款 | `%5B%5D` / `%5B12%5D` | `[]` / `[12]` 合法 JSON | **2 次** |
| `reconciliationExtras` | 4 份订单 | 在 `poiReceiveDetail` 内层仍是 **JSON 字符串** | `json.loads` 成功（`technicalServiceFee` 等 9 个键） | **3 次（2 次解码 + 1 次内层 JSON 解析）** |
| `pictures` | 2 份退款 | **空字符串** | 仍为空，**不是 JSON** | **0 次（必须容忍空值）** |

**实现要求**：

1. **不得对全部字段统一解两次**。`wm_poi_name` 等标量字段解两次会破坏中文（`示例门店` → 乱码）。
2. 必须按**字段名白名单**决定是否二次解码。白名单分两组：
   - **二次解码后是 JSON**：`poiReceiveDetail`、`wmAppOrderFoods`、`activity`、`food`、`order_tag_list`、`incmp_modules`、`fetch_pictures`、`delivery_pictures`；
   - **二次解码后仍是纯文本**：`reason`。
3. `reconciliationExtras` 必须在内层再 `json.loads` 一次。
4. `pictures` 等字段可能为空字符串，解析器必须区分「空 → 空数组」与「非法 → 报错」，**不得**把空值当 0 或默认值。
5. 解析失败不得让原始报文丢失（先留存，再解析）。
6. **两次解码必须用两种不同规则**（P2 实测补充，易踩点）：第一次是标准 form 解码，`+` 表示空格；第二次**只能解百分号，不能把 `+` 当空格**。样本 `wmAppOrderFoods` 的 `tagName` 原始字节为 `%2B`，第一次解码后成为字面量 `+`；若第二次仍按 form 规则处理，`"🥇招牌+🥇破包"` 会被静默改成 `"🥇招牌 🥇破包"`，属数据损坏。

> **`reason` 纠正说明（P2 实测，`VERIFIED_SAMPLE`）**：本表最初把 `reason` 与 `wm_poi_name` 一并归入「只解一次」。P2 实现时对两份退款样本逐字节复核，`reason` 的原始值为
> `%25E5%25B0%2591%25E9%2580%2581%25E9%2594%2599%25E9%2580%2581`，`parse_qsl` 解一次后仍是 `%E5%B0%91...`，必须再解一次才得到 `少送错送`。
> 因此 `reason` 属于「二次解码后仍是纯文本」的特例。该纠正已由 `MeituanFormDecoderTest#refundReasonRequiresTwoDecodes` 锁定。

**空值实测（与签名「空值也参与拼接」直接相关）**：

| 样本 | 空值字段 |
|---|---|
| `meal-assessment-food-done-1/2/3`（3 份） | `not_on_time_reason_type` |
| `non-accepting-delivery-status` | `third_order_id`、`cancel_reason` |
| `refund/partial-refund-notify-part`、`agree` | `pictures` |
| 其余 | 无空值 |

这证明真实报文中**确实存在空值字段**，验签实现必须让它们以 `key=` 参与拼接。但**空值 + 两次解码的组合仍未用真实密钥复核**（`UNVERIFIED`）。

### 5.6 原始报文保存

新增表 `ingestion_source_raw_callback`（`V3__create_meituan_raw_callback.sql`）最小字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| `raw_callback_id` | `CHAR(36)` PK | UUID |
| `source_id` | `VARCHAR(128)` | 如 `meituan-waimai-order` |
| `source_instance_id` | `VARCHAR(128)` | 美团 `app_id` + `app_poi_code` 组合 |
| `notify_type` | `VARCHAR(64)` | 识别出的回调类型（如 `441` / `440` / `855` / `969` / `part` / `agree`） |
| `request_uri` | `VARCHAR(512)` | 参与验签的请求 URL |
| `content_type` | `VARCHAR(128)` | 原始 Content-Type |
| `raw_body` | `LONGBLOB` | **原始 form 字节**，不重编码 |
| `body_sha256` | `CHAR(64)` | 便于对账 |
| `form_params_json` | `LONGTEXT` | 解析后的参数（**`sig` 置空**） |
| `signature_status` | `VARCHAR(16)` | `VERIFIED` / `REJECTED` / `SKIPPED` |
| `parse_status` | `VARCHAR(16)` | `RECEIVED` / `PARSED` / `PARSE_FAILED` / `INGESTED` |
| `ingestion_id` | `CHAR(36)` NULL | 关联 `ingestion_record` |
| `failure_code` | `VARCHAR(128)` NULL | 稳定错误码 |
| `received_at` | `DATETIME(6)` | — |

**约束**：`sig` 的**值**不得入库；只允许 `signature_status` 表达结果。`raw_body` 是唯一权威原始证据。

### 5.7 Contract 匹配 / Outbox / Kafka / Task 链路

E1 **不新增** Contract 概念。链路完全复用：

```text
MeituanCallbackController
  → MeituanRawCallbackStore（原始留存，独立事务先提交）
  → MeituanSignatureVerifier
  → MeituanEventMapper（form → 平台 JSON object）
  → IngestionEventService.ingest(...)  ← 既有事务：ingestion_record + ingestion_event_outbox
  → IngestionOutboxPublisher → Kafka dp.ingestion.record-accepted.v1
  → IngestionRecordAcceptedService（按 sourceId 查路由）
  → TaskExecutionService.createTask(taskType = route.taskType)
  → Task Control Outbox → Kafka dp.task.execution.requested.v1
```

**Pipeline 前置条件**：`IngestionRecordAcceptedService` L121 调用 `pipelineClient.requirePublished(route.pipelineId(), route.pipelineVersion())`。因此必须先创建并发布 Pipeline 版本：

```text
POST /internal/pipelines                        → 201
POST /internal/pipelines/{id}/versions          → 201 (DRAFT)
POST /internal/pipelines/{id}/versions/{v}/publish → 200 (PUBLISHED)
```

（`PipelineDefinitionController` L16/L33/L52）

### 5.8 幂等与重试行为

| 层级 | 机制 | 位置 | 状态 |
|---|---|---|---|
| 平台幂等 | `uq_ingestion_record_idempotency(source_id, source_instance_id, business_event_type, source_event_id)` | `V2__add_source_instance_identity.sql` | VERIFIED_SAMPLE |
| 幂等冲突 | 同键不同 `payload_sha256` → `IngestionConflictException` → 409 | `IngestionEventService` L190-195 | VERIFIED_SAMPLE |
| Kafka 消费幂等 | `task_ingestion_event_inbox` 按 `event_id` 去重 + 摘要比对 | `IngestionRecordAcceptedService` L102-114、L137-159 | VERIFIED_SAMPLE |
| 消费重试 | `max-attempts=5` → DLT | `application.yml` L120-121 | VERIFIED_SAMPLE |
| Worker 执行幂等 | Claim 四元组 + 读回确认 + `OutputConflictException` | `DorisWorkerOutputWriterAdapter` L165-177 | VERIFIED_SAMPLE |
| 乱序 | **平台无事件时间/版本裁决** | — | **未实现** |

**`source_event_id` 稳定性（`UNVERIFIED`）**：平台幂等键依赖 `source_event_id`。美团样本中的候选是 `timestamp`，但**官方未写明重试时 `timestamp` 是否稳定**。若不稳定，同一回调的重试会产生新 `ingestion_record` 行。

**缓解（E1 必须做）**：适配器内增加**第二道幂等**，用「业务自然键 + 通知类型 + 来源时间」生成稳定的 `sourceEventId`：

- 订单 / 配送 / 出餐：`order_id + notifyType + timestamp`
- 退款：`refund_id + notify_type + timestamp`

并把美团原始 `timestamp` 与 `app_id`、`app_poi_code` 一并留存，便于事后判定。这**不改变**平台幂等键语义，只在适配层生成更稳定的值。

### 5.9 真实报文与合成测试数据的边界

| 类别 | 来源 | 允许用途 | 禁止用途 |
|---|---|---|---|
| 真实脱敏报文 | `docs/integration/samples/meituan/` 12 份 `.form` | 解析 / 映射 / 验收输入 | 声称已通过真实签名验证 |
| 合成测试数据 | P2 新增测试夹具 | 单元测试、边界值、异常分支 | 出现在验收报告的成功证据中 |
| 生产原文 | **不在仓库** | — | 不得引入 |

**必须在 P2 代码与测试中显式区分**：测试类命名用 `*SyntheticTest` 或测试方法名带 `synthetic`；验收报告必须逐条标注证据来源。

---

## 6. E2：Doris ODS Example

### 6.1 ODS 数据集定义

三类输出，**各自独立** datasetId / 物理表 / Storage Profile / taskType / sourceId：

| 类型 | datasetId（建议） | 物理表（建议） | Storage Profile | taskType | sourceId |
|---|---|---|---|---|---|
| 订单 | `dataset.example.meituan-order` | `ods_meituan_order` | `doris-example-meituan-order-v1` | `PIPELINE_EXECUTION`（或新 `MEITUAN_ORDER_OBSERVATION`） | `meituan-waimai-order` |
| 支付观察 | `dataset.example.meituan-payment` | `ods_meituan_payment_observation` | `doris-example-meituan-payment-v1` | `PAYMENT_OBSERVATION` | `meituan-waimai-payment` |
| 退款 | `dataset.example.meituan-refund` | `ods_meituan_refund` | `doris-example-meituan-refund-v1` | `REFUND_OBSERVATION`（新增） | `meituan-waimai-refund` |

**隔离红线**：

- **不得改造 `ods_order_poc`**。它是 `DE-P0-01` 验收资产（`taskId=3476549e…` 那一行仍被 `PUBLISH-03` 引用）。
- **不得占用 `dataset.poc.*`**。避免与已发布 Digest / Pointer 冲突。
- **Contract Digest 不可原地升级**（`business-extension-guide.md` §3.1）：加字段或加过滤算子必须新建 datasetId。
- **一个 Storage Profile 只能对应一个 Writer**（`WorkerOutputTypeRegistry` L52-57 启动期拒绝）。

### 6.2 Doris 表结构

DDL 必须**同时**落在两处（现有约束，`deploy/compose/doris/*.sql` 与 `deploy/dev/doris-poc-schema.sql` 已各自存在同名表）：

| 位置 | 用途 |
|---|---|
| `deploy/compose/doris/ods_meituan_*.sql` | Compose / CI |
| `deploy/dev/doris-poc-schema.sql` | dev 集群 |

**表结构模板**（以订单为例，沿用既有 ODS 形态）：

```sql
CREATE TABLE IF NOT EXISTS data_platform_poc.ods_meituan_order (
    task_id             VARCHAR(128) NOT NULL,
    attempt_id          VARCHAR(128) NOT NULL,
    fencing_token       BIGINT NOT NULL,
    claim_generation    BIGINT NOT NULL,
    -- 业务列（见 §8 映射）
    order_id            VARCHAR(128) NOT NULL,
    ...
    input_ref           VARCHAR(512) NOT NULL,
    input_version       VARCHAR(256) NOT NULL,
    input_content_type  VARCHAR(128) NOT NULL,
    raw_payload_sha256  CHAR(64) NOT NULL
)
UNIQUE KEY (task_id, attempt_id, fencing_token, claim_generation)
DISTRIBUTED BY HASH(task_id) BUCKETS 1
PROPERTIES (
    "replication_allocation" = "tag.location.default: 1",
    "enable_unique_key_merge_on_write" = "true"
);
```

**约束**：`DESC` 结果必须与 `ClaimOutputSchema` 的列定义**逐列一致**（名称 / 类型 / NULL / KEY），否则 `DorisPhysicalOutputVerifier` L200-203 与 `DorisOdsOrderPhysicalReader` L138-141 都会拒绝。

### 6.3 数据写入路径与 Writer 复用

```text
Executor（校验 + 生成 {"output_type":..., "rows":[{...}]}）
  → DorisWorkerOutputWriterAdapter.persistForClaim
      ① ClaimOutputTypeWriter.outputTypeOf → 解析 output_type
      ② WorkerOutputTypeRegistry.resolve → 选 Writer
      ③ writer.parse → ClaimOutputContentParser.parseSingleRow（严格单行）
      ④ writer.read → 幂等判定
      ⑤ registrationRepository.register（MySQL 不可变登记）
      ⑥ writer.insert → Doris INSERT
      ⑦ writer.read 读回确认（恰好 1 行且内容一致）
      ⑧ writer.writeManifest → Manifest v2 单成员
```

**复用方式**：3 类输出共用同一 `DorisWorkerOutputWriterAdapter`（**不改**），只新增各自的 `ClaimOutputTypeWriter` 实现 + `DorisXxxWriter` 物理端口 + `@Bean` 注册。

**`ClaimOutputContentParser` 的严格性（实测，决定 E2/E3 的所有字段设计）**：

```67:67:platform-contracts/src/main/java/com/mtx/dataplatform/contracts/ClaimOutputContentParser.java
        if (root.size() != 2) {
```

```76:76:platform-contracts/src/main/java/com/mtx/dataplatform/contracts/ClaimOutputContentParser.java
        if (rows == null || !rows.isArray() || rows.size() != 1 || !rows.get(0).isObject()) {
```

```88:92:platform-contracts/src/main/java/com/mtx/dataplatform/contracts/ClaimOutputContentParser.java
        for (String column : businessColumns) {
            JsonNode value = row.get(column);
            if (value == null || !value.isTextual() || value.textValue().isBlank()) {
                missing.add(column);
                continue;
            }
            values.put(column, value.textValue());
```

**结论（对 E3 有决定性影响）**：该解析器要求
- 根对象**恰好 2 个字段**；
- `rows` **恰好 1 个元素**；
- 每个业务列**必须存在、必须是文本、且非空白**。

因此**任何业务列都不能为 NULL 或空串**。`ClaimRowCanonicalizer.canonicalBytes` L38-40 也 `Objects.requireNonNull` 拒绝 null。

`ClaimOutputSchema.Column.nullable` 存在，但**只参与描述符比对与 `DESC` 核验**，不改变写入/读取路径。

> 该类 Javadoc L24-27 已明确：「若未来需要多行或可选字段，应新增独立解析入口，而不是放宽本类并影响已发布数据。」这是新增可空列 / 多行输出的**唯一被认可路径**。

### 6.4 数据校验（Validation）

| 项 | 复用 | 说明 |
|---|---|---|
| Rule Set | `DATA_PLATFORM_POC` / version `1` | `PocValidationRuleSetConfiguration` L22-23；`ruleSetVersion="1"` 即可覆盖新表，因为规则本身与表无关 |
| 规则实现 | `PhysicalOutputIntegrityValidationRule` | 逐成员调用 `PhysicalOutputVerifier` |
| 物理核验分派 | `RoutingPhysicalOutputVerifier` L64-77 | 按 locator scheme 路由到 `DorisPhysicalOutputVerifier` |
| locator 白名单 | `DorisPhysicalLocators` L19 | **必须改（M1）** |
| 表结构核验 | `DorisPhysicalOutputVerifier.expectedSchema()` L243-253 | **必须改（M2）** |

**核验不通过的错误码（实测，验收时可直接断言）**：`DORIS_ODS_ORDER_SCHEMA_MISMATCH`、`DORIS_ODS_ORDER_NOT_FOUND`、`DORIS_ODS_ORDER_RESULT_AMBIGUOUS`、`ROW_COUNT_MISMATCH`、`BYTE_SIZE_MISMATCH`、`CONTENT_DIGEST_MISMATCH`、`PHYSICAL_OBJECT_VERSION_MISMATCH`、`PHYSICAL_LOCATOR_INVALID`。

### 6.5 Manifest 注册 → Publication → Published Pointer

完全复用既有内部 API（`business-extension-guide.md` §4 已记录，`DE-P0-01-PUBLISH-02/03` 已运行验证）：

| 步 | 接口 | 位置 |
|---|---|---|
| 1 | `POST /internal/write-intents` | `WriteIntentController` L21/L43 |
| 2 | `POST /internal/write-intents/{id}/manifest` | `ManifestRegistrationController` L24/L44 |
| 3 | `POST /internal/write-intents/{id}/validation` | `ValidationRunExecutionController` L24/L34 |
| 4 | `POST /internal/write-intents/{id}/prepare-publication` | `DatasetPublicationPreparationController` L21/L32 |
| 5 | `POST /internal/publications/{id}/publish` | `DatasetPublicationController` L21/L67 |
| 6 | `GET /internal/datasets/{datasetId}/published-version` | `PublishedDatasetVersionController` L20/L29 |
| 7 | `POST /internal/datasets/{datasetId}/queries/{q}/versions/{v}/execute` | `QueryExecutionController` L22/L36 |

**`contractDigest` 必须从 Registry 读取，不得自行计算**（`business-extension-guide.md` §4）：

```sql
SELECT LOWER(HEX(contract_digest)) FROM dataset_read_contract_version
WHERE dataset_id = 'dataset.example.meituan-order' AND contract_id = '...'
  AND contract_version = 'v1' AND schema_version = '...' AND status = 'PUBLISHED';
```

**已知限制**：`OdsPublicationOrchestrator` 硬编码 `OdsPublicationOrchestrationIds.ODS_DATASET_ID`（`business-extension-guide.md` §9）。仓库内**没有**可用于新数据集的一键编排脚本，必须手工按上表调用。

### 6.6 Data Service 查询

- Storage Profile 必须追加到 `services/data-service/src/main/resources/application-dev.yml`（当前 4 条：`local-worker-output-v1`、`doris-poc-events-v1`、`doris-ods-order-poc-v1`、`doris-ods-payment-poc-v1`）。
- `PhysicalReaderRegistry` L45-52 双向强校验，缺一即启动失败。
- Reader 必须复用 `MockPhysicalReader` 的过滤 / 排序 / 分页语义（`DorisOdsOrderPhysicalReader` L120 已示范），不得另写一套。
- **投影值类型必须与契约一致**：契约声明 `DECIMAL` 就必须返回 `BigDecimal`（`business-extension-guide.md` §7.1）。

### 6.7 E2 最小改动清单（每类输出固定 13 项）

| # | 动作 | 位置 | 改核心 |
|---|---|---|---|
| 1 | 物理行契约 + `ClaimOutputSchema` | `platform-contracts/.../example/OdsMeituanXxxRow.java` | 否 |
| 2 | Contract + Query Definition | `.../example/OdsMeituanXxxReadModel.java` | 否 |
| 3 | 数据集声明 | `.../example/OdsMeituanXxxDatasetDefinition.java` | 否 |
| 4 | 注册一行 | `platform-contracts/src/main/resources/META-INF/services/...BusinessDatasetDefinition` | 否 |
| 5 | Executor | `worker-runtime/.../executor/MeituanXxxExecutor.java` | 否 |
| 6 | 物理写入端口 | `worker-runtime/.../output/DorisMeituanXxxWriter.java` | 否 |
| 7 | 输出类型 Writer | `worker-runtime/.../output/OdsMeituanXxxOutputTypeWriter.java` | 否 |
| 8 | 注册 Bean | `DorisWorkerOutputConfiguration` | **M3**（装配） |
| 9 | 物理 Reader | `data-service/.../reader/DorisMeituanXxxPhysicalReader.java` | 否 |
| 10 | Storage Profile | `data-service/src/main/resources/application-dev.yml` | **M4**（配置） |
| 11 | 物理核验 | `DorisPhysicalOutputVerifier` + `DorisPhysicalLocators` | **M1 + M2（逻辑）** |
| 12 | Doris DDL | `deploy/compose/doris/*.sql` + `deploy/dev/doris-poc-schema.sql` | 否 |
| 13 | 来源路由 | `task-control/src/main/resources/application.yml` | 否（配置） |

> **建议**：3 个 Reader 用**同一个参数化实现**注册 3 次（不同 profile / 表 / RowMapper），避免把「按表复制」再放大三倍。既有 `DorisOdsOrderPhysicalReader` / `DorisOdsPaymentPhysicalReader` 的对称重复不在本轮重构。

---

## 7. E3 / E4：统一模型与数仓分层（含 `DATA_TRANSFORM` 技术设计）

### 7.1 四类模型

#### 7.1.1 美团原始订单模型（来源事实，不做语义推断）

来源：`non-accepting-order-status-*.form`（441 非接单），60 / 59 字段。

实测关键字段（`non-accepting-order-status-2.form`）：

| 字段 | 实测值 | 单位 | 证据 |
|---|---|---|---|
| `order_id` | `9000000000000000001` | — | VERIFIED_SAMPLE |
| `status` | `2` | 枚举 | VERIFIED_SAMPLE（与官方 441 文字 **冲突**，见 §10 R4） |
| `payType` | `2` | 枚举（1 货到付款 / 2 在线支付） | VERIFIED_SAMPLE |
| `total` | `17.25` | **元** | VERIFIED_SAMPLE |
| `originalPrice` | `33.45` | **元** | VERIFIED_SAMPLE |
| `shippingFee` | `3.7` | **元** | VERIFIED_SAMPLE |
| `phf_ssf` | `0.0` | 元（春节服务费） | VERIFIED_SAMPLE |
| `ctime` / `timestamp` / `utime` | `1796539403` / `1796539415` / `1796539411` | Unix 秒 | VERIFIED_SAMPLE |
| `op_type` | `0` | 枚举（是否修改） | VERIFIED_SAMPLE |
| `wm_poi_name` | `示例门店` | 文本 | VERIFIED_SAMPLE |
| `app_poi_code` | `2000001` | — | VERIFIED_SAMPLE |
| `app_id` | `10001` | — | VERIFIED_SAMPLE |
| `poiReceiveDetail` | 嵌套 JSON，16 键 | 混合 | VERIFIED_SAMPLE |
| `wmAppOrderFoods` | 嵌套 JSON，4 个商品 | 混合 | VERIFIED_SAMPLE |
| `activity` | 嵌套 JSON，2 条优惠 | 元 | VERIFIED_SAMPLE |

`poiReceiveDetail` 实测 16 键（全部保留原样）：

`actOrderChargeByConsumerSize`、`actOrderChargeByMt`、`actOrderChargeByMtSize`、`actOrderChargeByPoi`、`actOrderChargeByPoiSize`、`donateAmount`、`foodShareFeeChargeByPoi`、`giftDetails`、`giftDetailsSize`、`logisticsFee`、`modifyAddressFee`、`oneToOneDeliveryOriginFee`、`onlinePayment`、`reconciliationExtras`、`userPay1v1DeliveryFee`、`wmPoiReceiveCent`

实测金额（status=2 样本）：

| 字段 | 值 | 单位 |
|---|---|---|
| `onlinePayment` | `1725` | 分（= `total` 17.25 元） |
| `wmPoiReceiveCent` | `1299` | 分（商家应收） |
| `logisticsFee` | `370` | 分（= `shippingFee` 3.7 元） |
| `foodShareFeeChargeByPoi` | `456` | 分（平台服务费） |
| `reconciliationExtras` | `{"technicalServiceFee":0.96,"slaFee":0.0,"feeDis":1.0,"chargeMode":4,"performanceServiceFee":3.6,"priceFee":0.0,"commissionAllowanceFee":0.0,"pdbChargeFee":0.0,"distanceFee":3.6}` | **元**（内层 JSON） |

#### 7.1.2 标准订单模型（DWD 层，非第三套物理层）

| 标准字段 | 类型 | 来源 | 缺失处理 |
|---|---|---|---|
| `order_id` | STRING(128) | `order_id` | 必填，缺失即拒绝 |
| `source_app_id` | STRING(64) | `app_id` | 必填 |
| `poi_code` | STRING(64) | `app_poi_code` | 必填 |
| `poi_name` | STRING(256) NULL | `wm_poi_name` | 缺失 → NULL |
| `order_status` | STRING(32) | `status` 映射（§7.3） | 未知枚举 → `UNKNOWN`，保留原值到 `raw_status` |
| `raw_status` | STRING(16) | `status` 原文 | 必填 |
| `pay_type` | STRING(32) | `payType` 映射 | 未知 → `UNKNOWN` |
| `total_amount_yuan` | DECIMAL(18,2) | `total` | 必填 |
| `original_amount_yuan` | DECIMAL(18,2) | `originalPrice` | 必填 |
| `shipping_fee_yuan` | DECIMAL(18,2) | `shippingFee` | 必填 |
| `online_payment_cent` | BIGINT NULL | `poiReceiveDetail.onlinePayment` | 缺失 → NULL |
| `poi_receive_cent` | BIGINT NULL | `poiReceiveDetail.wmPoiReceiveCent` | 缺失 → NULL |
| `logistics_fee_cent` | BIGINT NULL | `poiReceiveDetail.logisticsFee` | 缺失 → NULL |
| `platform_service_fee_cent` | BIGINT NULL | `poiReceiveDetail.foodShareFeeChargeByPoi` | 缺失 → NULL |
| `order_created_at` | TIMESTAMP | `ctime` | 必填 |
| `source_event_at` | TIMESTAMP | `timestamp` | 必填 |
| `source_updated_at` | TIMESTAMP NULL | `utime` | 缺失 → NULL |
| `item_count` | INT | `wmAppOrderFoods` 数组长度 | 空数组 → 0 |

#### 7.1.3 支付观察模型（**不是支付流水**）

**核心业务结论（`VERIFIED_SAMPLE`，12 份样本实测）**：**没有任何样本包含支付交易号、渠道流水号或原支付交易号。**

| 标准字段 | 类型 | 来源 | 约束 |
|---|---|---|---|
| `order_id` | STRING(128) | `order_id` | 必填 |
| `pay_type` | STRING(32) | `payType` 映射（`1`→`CASH_ON_DELIVERY`，`2`→`ONLINE`） | 必填 |
| `observed_amount_cent` | BIGINT NULL | `poiReceiveDetail.onlinePayment` | 缺失 → NULL |
| `currency` | CHAR(3) | 固定 `CNY` | 必填（官方未给币种字段，见 §10 R7） |
| `payment_transaction_id` | STRING(128) **NULL** | **无来源** | **必须允许 NULL** |
| `payment_transaction_absence_reason` | STRING(64) | 固定 `SOURCE_PROVIDES_NO_TRANSACTION_ID` | 必填 |

**强制约束**：

1. `payment_transaction_id` **必须允许 NULL**。
2. **不得**用 `order_id` 伪造支付交易 ID。
3. 只表达样本实际支持的支付观察信息；**不得**推断支付成功、不得生成支付流水、不得把订单总价当已核实实收。
4. `OdsPaymentPocRow` Javadoc L15-21 已声明该边界，E3 必须继承该纪律。

#### 7.1.4 退款模型

来源：`partial-refund-notify-part.form` / `agree.form`（同一 `refund_id=80000000001`、同一 `order_id=9000000000000000012`）。

实测字段：

| 字段 | part 值 | agree 值 | 说明 |
|---|---|---|---|
| `refund_id` | `80000000001` | `80000000001` | 退款申请单号（**不是支付交易号**） |
| `order_id` | `9000000000000000012` | 同 | — |
| `notify_type` | `part` | `agree` | 节点标识 |
| `money` | `7.17` | `7.17` | 元（官方：优先商家应收，取不到可能是用户侧金额或空串） |
| `res_type` | `2` | `2` | 申请处理结果 0–8，**不是到账状态** |
| `ctime` | `1796538930` | `1796538930` | — |
| `timestamp` | `1796538931` | `1796538930` | — |
| `food` | 3 个商品，含 `refund_price`（元）、`origin_food_price`（元） | 同 | 嵌套 JSON |
| `reason` | `少送错送` | 同 | **中文，需解两次**（见 §5.5 纠正说明） |
| `pictures` | 空串 | 空串 | **不是 JSON** |
| `incmp_code` | `-1` | `-1` | 205 参数表无此字段 |
| `incmp_modules` | `[12]` | `[12]` | 205 参数表无此字段 |
| `order_tag_list` | `[]` | `[]` | — |
| `is_appeal` | `0` | `0` | — |

**退款状态机（只能表达样本支持的节点）**：

```text
part（发起） → agree（同意） → [reject（驳回） | cancelRefund（用户撤销）] → 到账（不提供）
                 ↑ 只有 part 与 agree 有样本
```

| 标准字段 | 类型 | 来源 | 约束 |
|---|---|---|---|
| `refund_id` | STRING(128) | `refund_id` | 必填，退款事实主键 |
| `order_id` | STRING(128) | `order_id` | 必填 |
| `refund_status` | STRING(32) | `notify_type` 映射 | `part`→`APPLIED`、`agree`→`APPROVED`；其余 `UNKNOWN` |
| `raw_notify_type` | STRING(32) | `notify_type` 原文 | 必填 |
| `result_code` | INT NULL | `res_type` | 缺失 → NULL |
| `refund_amount_yuan` | DECIMAL(18,2) NULL | `money` | **空串 → NULL，不是 0** |
| `original_payment_transaction_id` | STRING(128) **NULL** | **无来源** | **必须 NULL** |
| `refund_payment_link_absence_reason` | STRING(64) | 固定 `SOURCE_PROVIDES_NO_ORIGINAL_PAYMENT_ID` | 必填 |
| `refund_created_at` | TIMESTAMP | `ctime` | 必填 |

**强制约束（`AGENTS.md` 业务约束 vs 数据现实的冲突，必须如实记录）**：

- `AGENTS.md` 要求「退款必须关联原支付」。
- 美团样本**没有原支付流水号**。
- 因此该关联在美团链路上**无法成立**。E3 必须在模型上留字段，在 Example 中显式记录为 NULL + 原因，**不得用订单号伪造关联**，**不得宣称已建立退款与原始支付交易之间的可靠关联**。
- `agree` **不是到账**。官方写明餐饮外卖退款推送不提供到账成功或失败，因此不存在可等待的退款失败回调。

### 7.2 原始字段 → 标准字段映射（含 NULL / 缺失处理）

| 原始 | 标准 | 转换规则 | NULL / 缺失 |
|---|---|---|---|
| `total`（元，字符串） | `total_amount_yuan` DECIMAL(18,2) | `new BigDecimal(v).setScale(2, UNNECESSARY)` | 缺失 → 拒绝整条 |
| `poiReceiveDetail.onlinePayment`（分，整数） | `online_payment_cent` BIGINT | 原值 | 缺失 / 空 → NULL |
| `shippingFee`（元） | `shipping_fee_yuan` | 同 `total` | 缺失 → 拒绝 |
| `wmAppOrderFoods`（JSON 数组） | `item_count` INT | 数组长度 | 缺失 / `[]` → 0 |
| `status`（int） | `order_status` + `raw_status` | 查表（§7.3） | 未知 → `UNKNOWN`，原值入 `raw_status` |
| `notify_type`（string） | `refund_status` + `raw_notify_type` | 查表 | 未知 → `UNKNOWN` |
| `money`（string） | `refund_amount_yuan` | 空串 → NULL；非空 → BigDecimal(2) | 空串 → NULL，**不是 0** |
| `ctime` / `timestamp`（Unix 秒） | TIMESTAMP | `Instant.ofEpochSecond` | 缺失 → 拒绝 |
| `wm_poi_name` | `poi_name` | 原文（只解一次） | 缺失 → NULL |
| 无来源 | `payment_transaction_id` | 固定 NULL | 恒 NULL |
| 无来源 | `original_payment_transaction_id` | 固定 NULL | 恒 NULL |

**金额精度纪律（继承 `OdsPaymentPocRow.normalizeAmount` L137-159）**：

- 解析为 `BigDecimal`；
- 拒绝负数（`_AMOUNT_NEGATIVE`）；
- 拒绝 `> 2` 位小数（`_AMOUNT_SCALE_EXCEEDED`），**不静默四舍五入**；
- 上限 `9999999999999999.99`；
- 输出固定 2 位小数（`"12.5"` / `"12.50"` / `"12.500"` → `"12.50"`）。

**元 / 分不可混用（`VERIFIED_SAMPLE`）**：

| 不可互换 / 不可相加 | 原因 |
|---|---|
| `total`（元） vs `onlinePayment`（分） | 同一笔用户侧金额的两种表示 |
| `shippingFee`（元） vs `logisticsFee`（分） | 同上 |
| `wmPoiReceiveCent`（分） | 已是商家应收，不能再减 `foodShareFeeChargeByPoi` |
| `package_bag_fee`（元） vs `package_bag_money`（分） | 不同字段（本次样本都没有） |
| `phf_ssf`（元） | 春节服务费，不是配送费 |
| `extras`（172 根字段） vs `activity`（441） | 不同回调的不同字段名 |

### 7.3 状态转换规则

**订单状态**（`status`）：

| 原值 | 官方 441 文字 | 样本 | 标准值 |
|---|---|---|---|
| `2` | **未列出** | 有（4 份中 1 份） | `PENDING_ACCEPTANCE`（**推断，标 `UNVERIFIED`**） |
| `4` | 商家已接单 | 有 | `ACCEPTED` |
| `8` | 已完成 | 有 | `COMPLETED` |
| `9` | 已取消 | 有 | `CANCELLED` |
| 其他 | — | 无 | `UNKNOWN` |

`status=2` 与官方 441 文字**冲突**（`meituan-waimai-payload-analysis.md` §5 `status` 行标注 `CONFLICT`）。本规格**不自行解释**该语义，标准值标为 `UNVERIFIED`，保留 `raw_status` 原值。

**支付方式**（`payType`）：

| 原值 | 标准值 |
|---|---|
| `1` | `CASH_ON_DELIVERY` |
| `2` | `ONLINE` |
| 其他 | `UNKNOWN` |

**退款节点**（`notify_type`）：

| 原值 | 标准值 | 是否到账 |
|---|---|---|
| `part` | `APPLIED` | 否 |
| `agree` | `APPROVED` | **否** |
| `reject` | `REJECTED` | 否（无样本） |
| `cancelRefund` | `CANCELLED_BY_USER` | 否（无样本） |
| 其他 | `UNKNOWN` | — |

### 7.4 数据质量校验（DWD 层）

| 规则 | 断言 | 失败处理 |
|---|---|---|
| 金额可解析 | `total` / `originalPrice` / `shippingFee` 能 `BigDecimal` 解析且 `scale ≤ 2` | 整条拒绝 |
| 金额非负 | 所有金额 ≥ 0 | 整条拒绝 |
| 主键非空 | `order_id` / `refund_id` 非空 | 整条拒绝 |
| 时间可解析 | `ctime` / `timestamp` 是合法 Unix 秒 | 整条拒绝 |
| 枚举可识别 | 状态值在映射表内 | 保留原值 + `UNKNOWN`，**不拒绝** |
| 元/分不混算 | 无跨单位求和 | 静态检查（SQL 评审） |
| 无伪造交易号 | `payment_transaction_id IS NULL` 且原因字段非空 | 违反即失败 |
| 退款无伪造关联 | `original_payment_transaction_id IS NULL` 且原因字段非空 | 违反即失败 |

---

## 8. `DATA_TRANSFORM` 技术设计

### 8.1 现状核验：九个必答问题

以下全部为本轮实测代码结论，不是推测。

| # | 问题 | 结论 | 代码证据 |
|---|---|---|---|
| 1 | Worker 是否支持多个输入数据集？ | **不支持** | `IngestionRawPayloadResolver` L71 要求 `inputRefs().size() == 1`；L78-81 只接受 `ingestion-record/{uuid}/raw-payload` |
| 2 | 是否支持多个输入版本固定？ | **契约上支持，执行上不支持** | `TaskExecutionRequestedPayload` 的 `inputRefs` 是 `List<ImmutableReference>`，每个 ref 自带 `version`，且存进 `task_execution_context_snapshot`（不可变）；但解析器只接受 1 个 |
| 3 | 是否支持多行读取和处理？ | **读取不支持，处理可任意** | Executor 只拿到 1 份 payload 字节；但 Executor 内部可自行读取任意数据源（当前 Executor 都没有 DataSource） |
| 4 | 是否支持多个输出数据集？ | **不支持** | `LocalWorkerManifestWriter` L283 `manifest.put("members", List.of(member))` 恒 1 成员 |
| 5 | 是否支持独立的数据转换执行记录？ | **当前无，需新增输出类型** | 需新增 `ClaimOutputTypeWriter` + 表 |
| 6 | 如何关联 Task / Attempt / Fencing / Lease / Heartbeat？ | **完全复用** | `WorkerExecutionClaimRepository`；`WorkerExecutionRunner` L105-121；`ClaimAwareExecutionResultService` L52-85 |
| 7 | 如何实现幂等、失败重试、故障恢复？ | **Claim 级可复用；转换级需 SQL 幂等** | `DorisWorkerOutputWriterAdapter` L165-177 读回确认；`WorkerExecutionRunner` 过期 Claim 由 `claimNext` 接管 |
| 8 | 如何注册 Manifest / Validation / Publication / Pointer？ | **完全复用**，但只针对 1 个成员 | §6.5 |
| 9 | 如何确保一次转换读取的输入版本固定？ | **现有机制无法固定 Doris 表快照**，需在命令载荷中显式固定物理行 | §8.5 |

**结论**：`DE-EXAMPLE-01-plan.md` §6.4 的「方案 A 零核心改动」表述**不成立**，必须修正为「零分派逻辑改动，但需要新增执行器 + 输出类型 + 2 处白名单/核验分支 + 一处 Executor 职责边界扩展」。本规格如实记录。

### 8.2 为什么现有 Executor 不能直接做 DWD

四处硬约束共同锁死「一次 Claim = 一行」：

| 约束 | 位置 | 内容 |
|---|---|---|
| 输出正文解析 | `ClaimOutputContentParser` L76 | `rows.size() != 1` 直接拒绝 |
| Manifest 成员 | `LocalWorkerManifestWriter` L283 | `List.of(member)`，恒 1 成员 |
| 有类型 Manifest 行数 | 同上 L133 | `rowCount` 硬编码 `1L` |
| PM 物理核验 | `DorisPhysicalOutputVerifier` L229、L321 | `member.rowCount() != 1L` → `ROW_COUNT_MISMATCH` |
| Reader 行数 | `DorisOdsOrderPhysicalReader` L243 | `rowCount != 1` → violation |
| Locator 形态 | `DorisPhysicalLocators` L65、`DorisOdsOrderPhysicalReader` L272 | 固定 5 段，指向**一行** |
| Executor 输入 | `IngestionRawPayloadResolver` L71 | 恰好 1 个 `inputRef` |

**唯一现存的多行物理对象**是遗留兼容路径：`poc_events` + `worker-output-v2`（`{"rows":[...]}`）。

- 写入侧：`DorisWorkerOutputWriterAdapter` L118-120，`output_type` 缺失即走该路径；
- Manifest 侧：`writeWorkerOutputV2Manifest`，`rowCount = content.rowCount()`（**不是 1**）；
- 核验侧：`WorkerOutputV2Verification` L33-45 接受任意 `rowCount`；
- 读取侧：`DorisPhysicalReader.decodeWorkerOutputV2` L224-234 接受任意 `rowCount`；
- locator 表 `poc_events` 在 `ALLOWED_TABLES` 内（`DorisPhysicalLocators` L19）。

**但该路径被三个条件限制**：① 每行必须有非空白 `order_id`（`WorkerOutputContentContract`）；② 物理表固定 `poc_events`，与 `dataset.poc.orders` 共用，会造成污染；③ `business-extension-guide.md` §9 标注为历史兼容。

**因此**：把它作为新业务 DWS/ADS 的承载方式是**不合适的**，本规格不采用（详见 §8.7 方案对比）。

### 8.3 方案 A 定义（本规格采用）

**新增 `taskType = DATA_TRANSFORM` 的执行能力，输入一条「转换命令」Ingestion 报文，输出一行「转换运行记录」。**

```text
Ingestion（JSON 转换命令：transformId + dt + inputTaskIds + ...）
  → Task（taskType=DATA_TRANSFORM，inputRefs=[转换命令报文]）
  → Worker Claim / Lease / Heartbeat / Fencing（完全复用）
  → DataTransformExecutor（参数校验 + 编排 + 生命周期衔接；不持有 DataSource）
       ① 解析命令
       ② transformId → DataTransformRegistry 解析 Definition（未知 id 明确失败）
       ③ engine 字段 → 选 DataTransformEngine 实现（当前仅 DORIS）
       ④ 调 engine.execute(definition, command)
            → DorisTransformEngine
                → DorisTransformDataAccess（封装连接 / 事务 / 读写）
                → 执行 Definition 内固定 SQL 的 INSERT OVERWRITE（参数化绑定 inputTaskIds）
                → 采集受影响行数 + 目标表行数（对账）
       ⑤ 输出 1 行运行记录 {"output_type":"DATA_TRANSFORM_RUN_V1","rows":[{...}]}
  → ClaimOutputTypeWriter（新增）→ Doris transform_run_record 表
  → Manifest / Validation / Publication / Pointer（完全复用，1 成员）
  → Data Service 可查询「转换运行记录」数据集
```

**职责分层要点**：Executor 只做「入口 + 校验 + 编排」，数据库细节全部在 `DorisTransformDataAccess` 内。因此**无需**让 Executor 持有 `dorisDataSource`，也**无需**修订现有 SPI 约束（见 §3.5.2 与 §8.4）。

**能力边界（必须如实写入文档）**：

- ✅ 转换本身真实执行，DWD / DIM / DWS / ADS 表被真实写入；
- ✅ 每次转换有独立、可审计、可发布的运行记录；
- ✅ 复用 Task / Attempt / Fencing / Lease / Heartbeat / 幂等 / 失败恢复；
- ❌ **转换结果表（dwd/dim/dws/ads）本身不进入 Dataset 查询面**。只有「运行记录」可发布可查。
- 若需要直接查询 DWS/ADS 数据行，必须另走 §8.7 的方案 B/D，属超出本阶段范围。

### 8.4 可直接复用 / 必须新增 / 必须修改

#### 可直接复用（零改动）

| 能力 | 位置 |
|---|---|
| 转换命令接入 + 原始留存 + Outbox | `IngestionEventService` L123-152 |
| 路由 `sourceId → taskType` | `IngestionRecordAcceptedService` L117 |
| Task / Attempt / Fencing / 上下文快照 / 执行请求 Outbox | `TaskExecutionService` L53-124 |
| Claim / Lease / Generation / 过期接管 | `WorkerExecutionClaimRepository` L45-127 |
| Heartbeat 续租 | `WorkerExecutionRunner` L168-231 |
| Executor 注册（唯一 taskType） | `WorkerExecutorRegistry` L42-73 |
| 两段事务 + 物理写入夹在中间 | `ClaimAwareExecutionResultService` L52-85 |
| 输出类型注册表 + 适配器分派 | `WorkerOutputTypeRegistry`、`DorisWorkerOutputWriterAdapter` L118-124 |
| 读回确认 + 冲突拒绝 | 同上 L226-268 |
| Manifest / Validation / Prepare / Publish / Pointer | §6.5 |
| Reader 过滤 / 排序 / 分页语义 | `MockPhysicalReader` |

#### 必须新增

| 文件 | 职责 |
|---|---|
| `worker-runtime/.../executor/transform/DataTransformExecutor.java` | `taskType=DATA_TRANSFORM`；参数校验 + 编排 + 生命周期衔接；**不注入 DataSource** |
| `worker-runtime/.../executor/transform/DataTransformCommand.java` | 命令模型（`transformId`、`dt`、`inputTaskIds`、`engine`） |
| `worker-runtime/.../executor/transform/DataTransformDefinition.java` | 单个转换定义（`transformId`、`engine`、目标表、依赖、SQL 标识） |
| `worker-runtime/.../executor/transform/DataTransformRegistry.java` | `transformId → Definition` 白名单；重复即启动失败；未知 id 明确失败 |
| `worker-runtime/.../executor/transform/DataTransformEngine.java` | 引擎抽象接口（`execute(Definition, Command) → EngineResult`） |
| `worker-runtime/.../executor/transform/DorisTransformEngine.java` | Doris 实现；内部持有 `DorisTransformDataAccess` |
| `worker-runtime/.../executor/transform/DorisTransformDataAccess.java` | 封装 SQL、连接、事务、读写；SQL 由 `DataTransformDefinition` 固定，不接受调用方传入 |
| `worker-runtime/.../executor/transform/TransformRunRecordRow.java`（或放 contracts） | 运行记录物理行契约 + `ClaimOutputSchema` |
| `worker-runtime/.../output/DorisTransformRunRecordWriter.java` | 物理写入端口 |
| `worker-runtime/.../output/DataTransformRunRecordOutputTypeWriter.java` | 输出类型 Writer |
| `platform-contracts/.../example/TransformRunRecordReadModel.java` | 运行记录 Contract + Query |
| `platform-contracts/.../example/TransformRunRecordDatasetDefinition.java` | 数据集声明 + `META-INF/services` 一行 |
| `data-service/.../reader/DorisTransformRunRecordPhysicalReader.java` | 物理 Reader |
| `deploy/compose/doris/dwd_meituan_*.sql` 等 | 7 张分层表 DDL |
| `deploy/compose/doris/transform_run_record.sql` | 运行记录表 DDL |
| `deploy/dev/doris-poc-schema.sql` | 同步上述 DDL |
| `worker-runtime/.../doris/DataTransformConfiguration.java` | 装配 Registry / Engine / DataAccess / Executor；**DataSource 注入到 DataAccess，不注入 Executor** |

#### 必须修改的现有核心（最小集）

| # | 文件 | 改动 | 性质 |
|---|---|---|---|
| T1 | `DorisPhysicalLocators` L19 | `ALLOWED_TABLES` 增加 `transform_run_record` | 白名单 |
| T2 | `DorisPhysicalOutputVerifier` L81-111 + 新 `expectedTransformRunRecordSchema()` | 增加一个分支 + 列清单 | 分派逻辑 |
| T3 | `DorisWorkerOutputConfiguration` | 增加 2 个 `@Bean`（物理端口 + 输出类型） | 装配 |
| T4 | `services/data-service/src/main/resources/application-dev.yml` | `storage-profiles` 增加 1 条 | 配置 |
| T5 | `services/task-control/src/main/resources/application.yml` | `routes` 增加 1 条（如 `meituan-warehouse`） | 配置 |

#### 职责分层（B2 已决策：Executor 不直接操作数据库）

**决策见 §3.5.2。** 现有 SPI 规范**已经支持**该隔离，无需扩大 Executor 权限。

| 组件 | 职责 | 禁止 |
|---|---|---|
| `DataTransformExecutor` | 任务入口、参数校验、执行编排、生命周期衔接 | **不持有 DataSource / Connection**；不拼 SQL；不接触 Claim 凭证 |
| `DataTransformEngine` | 转换执行抽象 | 不绑定具体引擎 |
| `DorisTransformEngine` | Doris 转换实现，内部持有数据访问组件 | 不承担 Task / Claim / 发布职责 |
| `DorisTransformDataAccess` | 封装 SQL、连接、事务、读写细节 | 不接受调用方传入 SQL 片段或表名 |
| `DataTransformRegistry` | `transformId → Definition` 白名单 | 未知 id 明确失败 |

**规范依据（实测）**：

- `docs/architecture/09-worker-executor-spi-implementation.md` §2 / §4：Executor 只接收只读 `ExecutionSnapshot`，不接收 Repository。
- `docs/architecture/10-worker-runner-orchestrator-implementation.md` §3：**「Executor 不接触 Claim Token、Claim Generation、Runner ID、数据库、Repository、输出目录或发布指针。」**
- `docs/development/business-extension-guide.md` §5.1：「❌ 不接触 Claim 凭证、数据库、输出 Writer、发布控制。」

**因此不需要修订 09 / 10 的约束条文**。唯一需要的是在 `business-extension-guide.md` §5.1 补一段「组合式 Executor 的允许形态」（Executor 可注入无状态、无 Claim 凭证、无发布权限的领域服务/引擎抽象；数据库细节封装在其内部）。这是**澄清允许形态**，不是放宽权限。

**未来扩展位**：新增 `FlinkTransformEngine` / `SparkTransformEngine` 实现同一 `DataTransformEngine` 接口；Executor 与 Registry 均不改。

**不接受**在 `WorkerExecutionContext` 中传递 DataSource 或连接（会破坏快照不可变性），也**不接受**把数据库访问放进 Executor。

### 8.5 输入版本固定（问题 9 的具体答案）

**问题本质**：Doris ODS 表是 `UNIQUE KEY ... merge-on-write`，且 `ods_*` 表**没有业务时间戳列**（只有 Claim 四元组 + `input_ref` 等）。因此无法用 `WHERE received_at < X` 固定快照。

**方案（本规格采用）**：**在转换命令载荷中显式列出输入物理行身份**。

```json
{
  "transformId": "dwd_meituan_order",
  "dt": "2026-12-06",
  "engine": "DORIS",
  "inputTaskIds": ["3476549eb5eb4b4798077dbbc37b310c", "..."],
  "inputSelector": "EXPLICIT_CLAIM_IDS"
}
```

SQL 用 `WHERE task_id IN (...)` 精确固定读取的物理行：

```sql
INSERT OVERWRITE TABLE data_platform_poc.dwd_meituan_order_detail
SELECT ... FROM data_platform_poc.ods_meituan_order
WHERE task_id IN (/* 由命令载荷注入，参数化绑定 */)
  AND dt = ?;
```

**优点**：

- 真正固定版本：同一命令重跑读到完全相同的行集合；
- 不依赖时间戳、不依赖 Pointer（Doris 表不受 Pointer 约束）；
- 与「受控规模」（单门店 / 单日 / 少量订单）一致。

**限制（必须写明）**：

- 规模受 `IN` 列表长度限制，**不适合大批量**；
- 命令载荷大小受 `ingestion.event.max-payload-bytes`（默认 1,048,576）限制；
- 上游需要「选择输入」的动作，本阶段由人工构造命令报文完成，**不做自动编排**（不做 Scheduler / DAG）。

**备选（记录但本阶段不采用）**：给 ODS 表加单调递增的 `source_received_at` 列并做水位线；需要改 ODS 表结构与 Executor，属更大改动。

### 8.6 幂等、失败重试与故障恢复

| 场景 | 行为 | 保证级别 |
|---|---|---|
| 同 Claim 重试（结果提交前崩溃） | 过期 Claim 被 `claimNext` 接管，`claim_generation + 1`，新 attempt 重跑转换 | **至少一次** |
| 转换 SQL 重跑 | `INSERT OVERWRITE ... WHERE dt=?` 覆盖同分区，结果确定（输入已固定） | 幂等（同 dt 同输入） |
| 运行记录重试 | 按 Claim 四元组读回确认；同内容跳过，不同内容 `OutputConflictException` | 幂等 |
| 两个 attempt 并发执行 | Fencing 保证只有当前 attempt 能提交结果；但**两个 attempt 都可能执行 SQL** | 结果正确，**有重复计算开销** |
| 转换成功但结果提交失败 | 目标表已被覆盖（真实副作用），运行记录未提交 → 该 Claim 无 Accepted Result，不可发布 | 已知窗口，需在文档标注 |
| 结果提交成功但 Manifest 未登记 | 目标表与运行记录都在；需人工补 Manifest 步骤 | 需人工，非自动 |

**必须记录的关键事实**：`ClaimAwareExecutionResultService` L64-66 明确「Physical output persistence is deliberately outside MySQL transactions」。因此**任何物理副作用都不在事务保护内**。`DATA_TRANSFORM` 的 `INSERT OVERWRITE` 属此类副作用，必须接受「至少一次 + 结果可重算」语义，**不得宣称 exactly-once**。

**恢复动作（人工，本阶段不自动化）**：

1. 用 `task_id` + `dt` 查 `transform_run_record`；
2. 若目标表已覆盖但无运行记录，重发同一转换命令（新 Task）；
3. 用目标表行数与 ODS 对账 SQL 验证结果。

### 8.7 方案对比（记录，便于审核者复核选择）

| 方案 | 做法 | 核心改动 | DWS/ADS 可直接查询 | 结论 |
|---|---|---|---|---|
| **A（采用）** | 新增 `DATA_TRANSFORM`，输出运行记录 | 新增执行器 + 输出类型 + T1–T5 + 1 处约定扩展 | **否** | ✅ 采用 |
| B | 扩展 parser / manifest / verifier / reader 支持 `rows.size() > 1` | 触碰 §8.2 全部硬约束 | 是 | ❌ 与「不重新设计平台」冲突 |
| C | 每聚合行 = 1 Claim = 1 Task（N 任务展开） | 0 | 是 | ❌ N 任务打同一聚合结果，语义别扭 |
| D | 复用 `poc_events` + `worker-output-v2` 多行路径 | 0 | 是 | ❌ 污染 `dataset.poc.orders` 物理表；每行强制 `order_id`；权威文档标注为历史兼容 |

> **方案 D 的诚实说明**：它在技术上确实能承载多行并可发布可查（`WorkerOutputV2Verification` L33-45 接受任意 `rowCount`）。但把业务 DWS 行写进 `poc_events` 会与已发布的 `dataset.poc.orders` 共用物理表，破坏隔离；且 `WorkerOutputContentContract` 要求每行有非空白 `order_id`。因此**不采用**。若未来要给 DWS 一个可查面，正确做法是给 DWS 表单独建 Reader + 走 M1/M2，而不是复用 `poc_events`。

### 8.8 分层职责与表设计

| 层 | 输入 | 输出表 | 计算方式 | 转换定义 |
|---|---|---|---|---|
| **ODS** | 美团回调 | `ods_meituan_order` / `ods_meituan_payment_observation` / `ods_meituan_refund` | 每 Claim 1 行（E2） | 无（E1+E2） |
| **DWD** | ODS 三表（按 `inputTaskIds` 固定） | `dwd_meituan_order_detail` / `dwd_meituan_payment_observation` / `dwd_meituan_refund_detail` | 清洗 + 标准化 + 类型转换 + 金额单位统一 | `dwd_meituan_order` 等 3 个 |
| **DIM** | ODS 订单内嵌 `wm_poi_name` / `app_poi_code` / `wmAppOrderFoods` | `dim_meituan_poi` / `dim_meituan_food` | 抽维 + `UNIQUE KEY` upsert | `dim_meituan_poi` / `dim_meituan_food` |
| **DWS** | DWD + DIM | `dws_meituan_poi_daily` | 按 `poi_code + dt` 聚合：订单数、GMV、商家应收、退款额 | `dws_meituan_poi_daily` |
| **ADS** | DWS | `ads_meituan_poi_operation` | 经营指标：GMV、退款率、客单价 | `ads_meituan_poi_operation` |

**执行顺序**：`dwd_* → dim_* → dws_* → ads_*`。每次一个转换命令、一个 Task、一条运行记录。依赖通过**人工按序提交命令**保证，**不做 DAG 编排**（明确非目标）。

**DIM 的诚实限制**：门店 / 商品主数据只能从订单快照反推（`shopInfoChanged` 回调**无样本**，`NOT_AVAILABLE`）。因此 DIM 是「观测到的维」，不是权威主数据。必须写入文档。

### 8.9 必要持久化记录

| 表 | 库 | 用途 | DDL 位置 |
|---|---|---|---|
| `transform_run_record` | Doris `data_platform_poc` | 每次转换一行运行记录（可发布可查） | `deploy/compose/doris/transform_run_record.sql` + `deploy/dev/doris-poc-schema.sql` |
| `dwd_*` / `dim_*` / `dws_*` / `ads_*` | Doris `data_platform_poc` | 分层数据（**不进 Dataset 查询面**） | 同上 |

**`transform_run_record` 字段**（Claim 四元组为 KEY）：

| 列 | 类型 | 说明 |
|---|---|---|
| `task_id` / `attempt_id` / `fencing_token` / `claim_generation` | — | KEY（Claim 四元组） |
| `transform_id` | `VARCHAR(64)` | 如 `dwd_meituan_order` |
| `engine` | `VARCHAR(32)` | `DORIS` / 未来 `FLINK` / `SPARK` |
| `dt` | `VARCHAR(16)` | 分区日期 |
| `target_table` | `VARCHAR(128)` | 目标物理表 |
| `input_row_count` | `BIGINT` | 输入行数（按 `inputTaskIds` 统计） |
| `affected_row_count` | `BIGINT` | `INSERT OVERWRITE` 影响行数 |
| `target_row_count` | `BIGINT` | 转换后目标表总行数（对账用） |
| `run_status` | `VARCHAR(16)` | `SUCCEEDED` |
| `input_selector` | `VARCHAR(32)` | `EXPLICIT_CLAIM_IDS` |
| `input_task_ids_digest` | `CHAR(64)` | 输入 Task ID 列表的 SHA-256（固定证据） |
| `started_at` / `finished_at` | `DATETIME(6)` | — |
| `input_ref` / `input_version` / `input_content_type` / `raw_payload_sha256` | — | 输入证据链（与既有 ODS 一致） |

> **注意**：`run_status` 固定 `SUCCEEDED`，因为失败时 Executor 返回 `WorkerExecutionResult.failed(...)`，不产生输出行（`ClaimAwareExecutionResultService` L303-312 规定失败结果不得携带输出）。失败事实由 Task 状态 + `worker_execution_result` 表达，**不写运行记录行**。这一点必须在文档中写清，避免误以为「运行记录表就是全量执行历史」。

---

## 9. E5：Gateway API Key 查询、授权与审计

### 9.1 现状核验（实测）

| 子项 | 现状 | 代码位置 |
|---|---|---|
| 凭证格式 | `X-Api-Key: <keyId>.<secret>`，恰好一个 `.` | `ApiKeyAuthenticationService.parse` L75-89 |
| 凭证存储 | 配置项 `identity.api-keys`，只存 SHA-256 | `ApiKeyCredentialRepository` L34-70 |
| 生成 | `create-local-secrets.sh` L119-147；明文写 gitignore 的 `identity_api_key.caller`，不打印 | 实测脚本 |
| 服务间令牌 | `IDENTITY_GATEWAY_TOKEN`；为空则 Identity 拒绝所有内部认证 | `InternalAuthenticationController` L60-64 |
| Gateway 认证 | 只做认证；**无 403 授权分支** | `CallerAuthenticationFilter` L73-100 |
| 身份传递 | 包装请求剥离客户端 `X-Api-Key` / `X-Caller-Id` / `X-Gateway-Token`，写入可信 `X-Caller-Id` | 同上 L119-167 |
| 下游是否消费身份 | **Data Service 完全不读 `X-Caller-Id`**（`rg` 在 `services/data-service/src/main` 结果为空） | 实测 |
| 查询审计表 | **不存在**（`rg -i audit --glob '*.sql'` 结果为空） | 实测 |
| 审计现状 | 仅 Identity 日志含 `keyId` / `callerId`（`InternalAuthenticationController` L84） | 实测 |
| Gateway 查询路由 | `POST /api/datasets/*/queries/*/versions/*/execute`（通配，新数据集自动可达） | `gateway/application.yml` L54-59 |

**必须如实标注的边界**：

- 当前**只有 401 未认证拒绝**，**没有**数据集级授权（403）。
- **不得**把 `X-Caller-Id` 当成客户端可信身份；它只在「经 Gateway 且 Gateway 已剥离客户端同名头」时可信。
- **不得**把现状描述成「已具备完整授权能力」。

### 9.2 API Key 配置与保存

沿用现状，**不新增数据库**：

```yaml
identity:
  api-keys:
    - key-id: example-meituan-reader
      caller-id: example-meituan-caller
      secret-hash: <64 位小写十六进制 SHA-256>
      enabled: true
      expires-at: 2027-12-31T00:00:00Z
```

- 明文只在发放时存在，写入 gitignore 的 `deploy/compose/secrets/identity_api_key.caller`；
- **不得**把明文写入仓库、文档、日志、报告；
- 轮换：同 `callerId` 并存新旧两个 `keyId`，旧的禁用或等过期。

**已知阻塞（实测）**：`create-local-secrets.sh` L145-149 在 `identity_api_keys.yaml` 已存在时**不会**重建明文。若该 yaml 已存在而 caller 文件不存在，明文不可恢复，必须新增一个 `keyId`（不改已有 yaml 内容，追加一条）。这是 E5 验收的第一个操作步骤。

### 9.3 服务端如何验证 API Key 与识别调用方

```text
客户端 X-Api-Key: <keyId>.<secret>
  → Gateway CallerAuthenticationFilter
       缺失 / 空白 → 401 UNAUTHORIZED
  → POST identity /internal/auth/verify  (X-Gateway-Token)
       token 不匹配 → 401（Identity 侧拒绝）→ Gateway 映射 401
       Identity 不可达 / token 未配置 → 503 AUTHENTICATION_UNAVAILABLE
       secret 不匹配 / 禁用 / 过期 → 401
       成功 → 200 {callerId, keyId, expiresAt}
  → Gateway 包装请求：剥离 X-Api-Key / 客户端 X-Caller-Id / X-Gateway-Token
       写入可信 X-Caller-Id: <callerId>
  → 下游
```

**调用方身份的唯一可信来源**是 Identity 的 `authenticate` 结果（`ApiKeyAuthenticationService` L45-62），它返回 `AuthenticatedCaller(callerId, keyId, expiresAt)`。

### 9.4 Dataset 级授权设计（403，新增）

#### 9.4.1 授权判定位置

**放在 Data Service**，理由：

- datasetId 在 Data Service 路径中已存在（`QueryExecutionController` L36）；
- Gateway 是 Spring Cloud Gateway（webmvc）应用，**无数据库**，加 ACL 存储会引入新依赖；
- 授权需要与「已发布数据集」事实结合，Data Service 已有 `PublishedDatasetReadResolutionService`。

#### 9.4.2 新增表（`data_service` 库）

```sql
-- V2__create_dataset_caller_grant.sql
CREATE TABLE dataset_caller_grant (
    dataset_id  VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    caller_id   VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    enabled     TINYINT(1) NOT NULL DEFAULT 1,
    granted_at  DATETIME(6) NOT NULL,
    revoked_at  DATETIME(6) NULL,
    PRIMARY KEY (dataset_id, caller_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

**最小字段，不做角色 / 组织 / 通配**（不建设完整 IAM）。授权 = 一行存在且 `enabled=1`。

#### 9.4.3 三条路径

| 路径 | 条件 | HTTP | 错误码 |
|---|---|---|---|
| 未认证 | 无 `X-Caller-Id`（未过 Gateway 或 Gateway 未注入） | **401** | `UNAUTHORIZED` |
| 已认证无权限 | `dataset_caller_grant` 无对应启用行 | **403** | `DATASET_ACCESS_DENIED` |
| 有权限 | 有启用行 → 继续执行查询 | 200 | — |

#### 9.4.4 防止伪造 `X-Caller-Id`

**威胁**：`/internal/**` 当前无认证，直连 Data Service 可伪造 `X-Caller-Id`。

**最小缓解（必须实现）**：Gateway → Data Service 之间增加一个共享服务令牌头 `X-Platform-Internal-Token`（与 `IDENTITY_GATEWAY_TOKEN` 独立的新密钥）。

| 请求 | 判定 |
|---|---|
| 有 `X-Caller-Id` 且 `X-Platform-Internal-Token` 正确 | 接受，按该 caller 授权 |
| 有 `X-Caller-Id` 但 token 缺失 / 错误 | **401 `UNAUTHORIZED`**（拒绝伪造） |
| 无 `X-Caller-Id` 且无 token | **401 `UNAUTHORIZED`** |

**实施位置**：

- Gateway：新增过滤器（或扩展现有过滤器）在转发前写入 `X-Platform-Internal-Token`；token 从 `gateway.platform.internal-token` 配置读取，**不得硬编码**。
- Data Service：新增 `CallerAuthorizationInterceptor`（`HandlerInterceptor` 或 Filter）作用于 `/internal/datasets/{datasetId}/**`，做上述三态判定 + 审计。

**诚实标注**：这仍依赖**共享密钥 + 网络隔离**，不是 mTLS 或签名请求。生产级需要更强的服务间认证，属后续项。

#### 9.4.5 授权数据如何写入

本阶段**不做管理 API**，用一条 SQL 种子（P5 执行时手工插入，不进 Flyway，避免把示例授权固化进迁移）：

```sql
INSERT INTO dataset_caller_grant (dataset_id, caller_id, enabled, granted_at)
VALUES ('dataset.example.meituan-order', 'example-meituan-caller', 1, UTC_TIMESTAMP(6));
```

> 若审核者要求可重复部署，可改为 Flyway `R__` 可重复迁移；本规格建议**不**固化，因为示例授权与真实密钥绑定。

### 9.5 查询审计表与最小字段

```sql
-- V3__create_query_access_audit.sql
CREATE TABLE query_access_audit (
    audit_id          CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    caller_id         VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    key_id            VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    dataset_id        VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    query_id          VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    query_version     VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    outcome_status    VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    denial_reason     VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    result_row_count  BIGINT NULL,
    pointer_revision  BIGINT NULL,
    dataset_version_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    trace_id          VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    duration_ms       BIGINT NULL,
    occurred_at       DATETIME(6) NOT NULL,
    PRIMARY KEY (audit_id),
    KEY idx_query_audit_caller_time (caller_id, occurred_at),
    KEY idx_query_audit_dataset_time (dataset_id, occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

**字段与任务要求的对应**：

| 要求 | 字段 |
|---|---|
| 服务端识别的调用方身份 | `caller_id`（来自 Gateway 认证结果）+ `key_id` |
| Dataset | `dataset_id`（+ `query_id` / `query_version`） |
| 查询结果状态 | `outcome_status`（`SUCCESS` / `DENIED` / `UNAUTHORIZED` / `ERROR`）+ `denial_reason` |
| 时间 | `occurred_at`（+ `duration_ms`） |
| Trace 信息 | `trace_id`（= `X-Correlation-Id`，无分布式追踪，见 §10 R8） |

**禁止写入**：API Key 明文 / secret / 哈希；业务行数据（订单号、金额、收货人等）；请求 body；SQL。

`key_id` 是否算敏感？`ApiKeyAuthenticationService` 注释 L19 明确「不记录明文 secret，只记录 keyId」，`InternalAuthenticationController` L84 也记录 keyId。因此 `key_id` 可入库。

### 9.6 审计失败是否影响查询

**决策：fail-closed（审计写入失败则拒绝返回查询结果）**。

理由：

1. E5 的验收标准包含「查询审计记录」，fail-open 会让验收在审计缺失时仍显示成功，违背可验收性；
2. 示例规模极小（单门店 / 单日 / 少量订单），审计写入是单行 INSERT，失败概率低；
3. 安全审计缺口的代价高于一次查询失败。

**实现**：`outcome_status` 为 `SUCCESS` 时，先在同一请求内写入审计行（独立事务），提交成功后才返回查询结果；写入失败 → `503 AUDIT_UNAVAILABLE`。

**权衡记录**：若未来查询量上升，应改为异步批量 + 失败重试队列；届时需重新评估 fail-open/closed。本阶段明确选择 fail-closed 并在文档标注。

### 9.7 如何防止 API Key 明文泄露

| 措施 | 位置 |
|---|---|
| 只存 SHA-256 | `ApiKeyCredentialRepository`（`secret-hash`） |
| 不记录 secret | `ApiKeyAuthenticationService` L19、`InternalAuthenticationController` L81 |
| 转发前剥离 `X-Api-Key` | `CallerAuthenticationFilter.AuthenticatedRequest` L119-167 |
| 明文只落 gitignore 文件 | `create-local-secrets.sh` L145 |
| 报告 / 文档不含明文 | 本规格、P5 报告 |
| 审计表不含 Key | §9.5 |

**E5 验收报告必须遵守**：不出现明文 Key，不出现 secret 哈希；只允许出现 `keyId` 与 `callerId`。

### 9.8 真实 API 调用验收

**前置**：P3 已完成，`dataset.example.meituan-order` 已发布（Pointer `revision=1`）；`dataset_caller_grant` 已插入；`identity.api-keys` 已有启用凭证且持有明文。

```bash
# ① 无 Key → 401
curl -sS -o /dev/null -w '%{http_code}\n' -X POST \
  'http://127.0.0.1:8081/api/datasets/dataset.example.meituan-order/queries/meituan-order.search/versions/v1/execute' \
  -H 'Content-Type: application/json' -d '{"parameterValues":{},"filterTemplateIds":[],"sortTemplateIds":[],"pageNumber":1,"pageSize":10}'

# ② 错误 Key → 401
curl -sS -o /dev/null -w '%{http_code}\n' ... -H 'X-Api-Key: bogus.bogus' ...

# ③ 有效 Key 但未授权数据集 → 403
curl -sS -o /dev/null -w '%{http_code}\n' ... -H "X-Api-Key: $(cat deploy/compose/secrets/identity_api_key.caller)" \
  'http://127.0.0.1:8081/api/datasets/dataset.poc.ods-orders-v2/queries/ods-orders-v2.search/versions/v1/execute'

# ④ 有效 Key + 已授权 → 200
curl -sS -X POST \
  'http://127.0.0.1:8081/api/datasets/dataset.example.meituan-order/queries/meituan-order.search/versions/v1/execute' \
  -H 'Content-Type: application/json' \
  -H "X-Api-Key: $(cat deploy/compose/secrets/identity_api_key.caller)" \
  -d '{"parameterValues":{"orderId":"9000000000000000001"},"filterTemplateIds":["order-id-equals"],"sortTemplateIds":[],"pageNumber":1,"pageSize":10}'

# ⑤ 直连 Data Service 伪造 X-Caller-Id → 401
curl -sS -o /dev/null -w '%{http_code}\n' -X POST \
  'http://127.0.0.1:8089/internal/datasets/dataset.example.meituan-order/queries/meituan-order.search/versions/v1/execute' \
  -H 'X-Caller-Id: forged' -H 'Content-Type: application/json' -d '...'

# ⑥ 审计行断言
# SELECT caller_id, dataset_id, outcome_status, trace_id FROM query_access_audit ORDER BY occurred_at DESC LIMIT 10;
```

**三方对账（必须）**：查询返回行 == 内部 Data Service 查询行 == Doris `SELECT` 行。任一不一致即失败。

---

## 10. E6：程序员开发手册

### 10.1 手册必须让程序员能做到的 12 件事

| # | 能力 | 依据的权威文档 | 现状 |
|---|---|---|---|
| 1 | 理解完整业务链路 | `business-extension-guide.md` §1 图 | 有，需补 E1 前置段 |
| 2 | 找到每个模块的代码入口 | `01-engineering-structure.md` | 有 |
| 3 | 新增一个数据源 Adapter | **缺** | `business-extension-guide.md` §8.4 已承认「缺少如何写来源适配器」 |
| 4 | 新增 Contract | `business-extension-guide.md` §3 | 有 |
| 5 | 新增数据集和 Doris 表 | `business-extension-guide.md` §2 / §4 | 有 |
| 6 | 新增 Executor | `business-extension-guide.md` §5 | 有 |
| 7 | 新增 `DATA_TRANSFORM` 任务 | **缺** | 本规格 §8 是唯一来源，P6 需转成操作步骤 |
| 8 | 新增标准模型和映射 | **缺** | 本规格 §7 是唯一来源 |
| 9 | 完成数据发布 | `business-extension-guide.md` §4 | 有 |
| 10 | 开发 Gateway 查询接口 | `ods-v2-order-query-onboarding.md` | 有，需补 403/审计 |
| 11 | 编写和运行测试 | `business-extension-guide.md` §11 | 有 |
| 12 | 本地启动并验证完整 Example | `idea-local-startup-guide.md` | 有，§13.6 落后于 `DE-P0-01` |

### 10.2 P6 交付物

| 类型 | 路径 | 说明 |
|---|---|---|
| 新增 | `docs/development/example-meituan-waimai/README.md` | Example 总览 + 目录 + 一键复现步骤 |
| 新增 | `docs/development/example-meituan-waimai/01-adapter.md` | E1 接入步骤（补 §8.4 缺的那一页） |
| 新增 | `docs/development/example-meituan-waimai/02-ods.md` | ODS 建表与发布（指向 §4） |
| 新增 | `docs/development/example-meituan-waimai/03-warehouse.md` | `DATA_TRANSFORM` + DWD/DIM/DWS/ADS |
| 新增 | `docs/development/example-meituan-waimai/04-query.md` | Gateway 查询 + 403 + 审计 |
| 修改 | `docs/README.md` | 登记上述为派生材料 |
| 修改 | `docs/development/business-extension-guide.md` §8.4 / §9 | 回写「来源适配器路径已实现」「Executor 职责边界扩展已批准」 |

### 10.3 文档纪律

- `business-extension-guide.md` 是**权威**；Example 文档是**派生**，必须链接回权威，不得复制正文形成第二份事实源。
- 手册中每个类名、接口路径、Topic、表名、`taskType`、`sourceId` 都必须能在仓库检索到。
- 手册必须区分「已验证 / 有代码未验证 / 部分实现 / 未实现」，不得出现无证据的「已支持」。

---

## 11. 现有代码模块映射（P1–P6 汇总）

### 11.1 应用模块

| 服务 | 端口 | E1 | E2 | E3/E4 | E5 |
|---|---|---|---|---|---|
| `ingestion` | 8084 | **主** | — | — | — |
| `task-control` | 8087 | 路由 | 路由 | 路由 | — |
| `worker-runtime` | 8088 | — | Executor/Writer | **主** | — |
| `platform-management` | 8083 | — | 核验/发布 | 核验/发布 | — |
| `data-service` | 8089 | — | Reader | Reader | **主** |
| `gateway` | 8081 | 路由 | — | — | **主** |
| `identity` | 8082 | — | — | — | **主** |
| `pipeline` | 8085 | 前置（发布版本） | — | — | — |
| `scheduler` | 8086 | — | — | — | — |

### 11.2 共享模块

| 模块 | 承载 |
|---|---|
| `platform-contracts` | 物理行契约、`ClaimOutputSchema`、Contract、Query Definition、`META-INF/services` 注册 |
| `platform-common-core` | 通用技术能力（不放业务规则） |
| `platform-bom` / `platform-observability-starter` | 依赖管理 / 观测（本轮不用） |

### 11.3 关键类映射（含行号）

| 关注点 | 类 | 行 |
|---|---|---|
| 接入校验（JSON-only） | `ingestion/event/IngestionEventService` | L59-61、L74-77 |
| 原始留存 + Outbox | 同上 | L123-152 |
| 原文读取 | 同上 | L158-164 |
| 来源路由（仅 sourceId） | `taskcontrol/ingestion/IngestionRecordAcceptedService` | L117-118 |
| 路由配置绑定 | `taskcontrol/ingestion/IngestionSourceRoutes` | L46、L63 |
| 启动期路由校验 | `taskcontrol/ingestion/IngestionSourceRouteValidator` | L52-53、L191-206 |
| Task 创建 | `taskcontrol/execution/TaskExecutionService` | L53-89 |
| 下一 Attempt | 同上 | L90-124 |
| Claim | `workerruntime/execution/claim/WorkerExecutionClaimRepository` | L45-127 |
| Runner 主流程 | `workerruntime/execution/WorkerExecutionRunner` | L105-121 |
| Executor 注册 | `workerruntime/execution/executor/WorkerExecutorRegistry` | L42-73 |
| 输入解析（恰好 1 个） | `workerruntime/execution/IngestionRawPayloadResolver` | L71 |
| 单行解析 | `contracts/ClaimOutputContentParser` | L67、L76、L88-92 |
| 单成员 Manifest | `workerruntime/execution/LocalWorkerManifestWriter` | L133、L283 |
| 输出分派 | `workerruntime/execution/DorisWorkerOutputWriterAdapter` | L118-124、L226-268 |
| 输出类型注册 | `workerruntime/execution/output/WorkerOutputTypeRegistry` | L37-59 |
| 结果提交（两段事务） | `workerruntime/execution/ClaimAwareExecutionResultService` | L52-85 |
| locator 白名单 | `platformmanagement/.../manifest/DorisPhysicalLocators` | L19、L65 |
| 物理核验分派 | `platformmanagement/.../manifest/DorisPhysicalOutputVerifier` | L81-111、L229、L321 |
| 表结构核验 | 同上 | L243-253、L335-349 |
| 核验路由 | `platformmanagement/.../manifest/RoutingPhysicalOutputVerifier` | L64-77 |
| locator 路由 | `platformmanagement/.../manifest/RoutingAttemptPhysicalLocatorValidator` | L28-42 |
| Manifest 登记 | `platformmanagement/.../manifest/ManifestRegistrationService` | L88-147 |
| Validation 上下文 | `platformmanagement/.../validation/ValidationRuleContextSnapshotLoader` | L52-188 |
| 认证过滤器 | `gateway/auth/CallerAuthenticationFilter` | L73-100、L119-167 |
| 内部认证 | `identity/apikey/InternalAuthenticationController` | L56-88 |
| Key 校验 | `identity/apikey/ApiKeyAuthenticationService` | L45-62 |
| 查询执行 | `dataservice/queryexecution/QueryExecutionService` | L104-175 |
| 查询入口 | `dataservice/queryexecution/QueryExecutionController` | L36-43 |
| Reader 注册（双向校验） | `dataservice/queryexecution/reader/PhysicalReaderRegistry` | L23-53 |
| ODS Reader 示例 | `dataservice/.../reader/DorisOdsOrderPhysicalReader` | L243、L272 |

### 11.4 配置映射

| 配置 | 文件 | 当前值 |
|---|---|---|
| 来源路由 | `services/task-control/src/main/resources/application.yml` | `routes: {}`（L93） |
| Storage Profiles | `services/data-service/src/main/resources/application-dev.yml` | 4 条（L20-27） |
| Runner 开关 | `services/worker-runtime/src/main/resources/application.yml` | `enabled: false`（L97） |
| lease / heartbeat | 同上 | **空**（L99-100），必须显式提供 |
| Mock Executor | 同上 | `enabled: false`（L79） |
| POC bootstrap | `services/platform-management/src/main/resources/application.yml` | `false`（L21） |
| Manifest 登记 | 同上 | `false`（L27） |
| API Keys | `services/identity/src/main/resources/application.yml` | `api-keys: []`（L34） |
| Gateway 内部 token | `services/gateway/src/main/resources/application.yml` | `gateway-token: ${IDENTITY_GATEWAY_TOKEN:}`（L99） |

---

## 12. 各阶段依赖关系

```text
P1 规格（本文件）
 │  字段 / 金额 / 幂等 / 证据缺口先定
 ▼
P2 E1 美团接入 Adapter（services/ingestion 内）
 │  产出 ingestion_record（sourceId 分族）
 ▼
P3 E2 Doris ODS × 3（订单 / 支付观察 / 退款）
 │  ODS 三表是 DWD 的唯一输入
 ├──────────────────────────┐
 ▼                          ▼
P5 E5 查询 + 403 + 审计      P4 E3+E4 标准模型 + DATA_TRANSFORM
（只需 1 个已发布数据集）      （依赖 P3 的 ODS 三表）
 │                          │
 └────────────┬─────────────┘
              ▼
        P6 E6 文档与端到端验收
```

| 依赖 | 说明 | 可并行 |
|---|---|---|
| P1 → P2 | 字段映射、金额口径、幂等键必须先定 | 否 |
| P2 → P3 | ODS Executor 需要真实形状的 JSON | 否 |
| P3 → P4 | DWD 读 ODS 三表 | 否 |
| **P3 → P5** | 只需一个已发布数据集 | **P5 与 P4 可并行** |
| P4 → P6 | 文档必须映射已实现内容 | 否 |
| P5 → P6 | 同上 | 否 |

**P5 可提前的硬依据**：E5 只需 `dataset.example.meituan-order` 已发布，不依赖 DWD/DWS/ADS。

---

## 13. 业务字段与模型映射总表

### 13.1 三类输出的物理列（E2）

**`ods_meituan_order`**（Claim 四元组 + 业务列 + 输入证据）：

`order_id`、`source_app_id`、`poi_code`、`poi_name`(NULL)、`order_status`、`raw_status`、`pay_type`、`total_amount_yuan`、`original_amount_yuan`、`shipping_fee_yuan`、`online_payment_cent`(NULL)、`poi_receive_cent`(NULL)、`logistics_fee_cent`(NULL)、`platform_service_fee_cent`(NULL)、`order_created_at`、`source_event_at`、`source_updated_at`(NULL)、`item_count`

**`ods_meituan_payment_observation`**：

`order_id`、`pay_type`、`observed_amount_cent`(NULL)、`currency`、`payment_transaction_id`(**NULL**)、`payment_transaction_absence_reason`、`observed_at`

**`ods_meituan_refund`**：

`refund_id`、`order_id`、`refund_status`、`raw_notify_type`、`result_code`(NULL)、`refund_amount_yuan`(NULL)、`original_payment_transaction_id`(**NULL**)、`refund_payment_link_absence_reason`、`refund_created_at`

### 13.2 NULL 列的落地要求（B1 已决策：采用真正的 NULL）

**实测结论**：`ClaimOutputContentParser` L88-92 要求每个业务列「存在 + 文本 + 非空白」，`ClaimRowCanonicalizer` L38-40 拒绝 null。**既有入口无法写入或读取真正的 NULL。**

但 §7.1 的支付观察 / 退款模型**必须有** `payment_transaction_id IS NULL` 与 `original_payment_transaction_id IS NULL`。

**决策（见 §3.5.1）**：采用**真正的 NULL**，通过**新增独立入口**实现，不放宽既有入口。

| 层 | 具体要求 | 是否改既有行为 |
|---|---|---|
| 解析 | 新增 `ClaimOutputContentParser.parseSingleRowWithNullables(mapper, content, outputType, businessColumns, nullableColumns, errorCodePrefix)`；仅 `nullableColumns` 内接受 `null` / `""` → `null` | 否（新增方法） |
| 规范化 | 新增 `ClaimRowCanonicalizer.canonicalBytesNullable(values)`；NULL 用长度前缀 `-1` 编码 | 否（新增方法） |
| Writer | `ClaimOutputTypeWriter` 新增 `default Set<String> nullableColumns() { return Set.of(); }`；适配器据此选解析入口 | 是（新增 default 方法，默认行为不变） |
| Doris DDL | 可空业务列声明 `NULL`；Claim 四元组与输入证据列保持 `NOT NULL` | 是（仅新表） |
| `ClaimOutputSchema` | 可空列 `Column.nullable = true`，且描述符写 `NULL`；必须与 DDL 逐列一致 | 是（仅新 Schema） |
| Verifier | `expectedSchema()` 中可空列 `nullable=true`，否则 `DESC` 核验失败 | 是（仅新表分支） |
| Reader | 可空列**必须避免 `Map.copyOf`**（L224 / L241 遇 null 抛 NPE），改用 `Collections.unmodifiableMap(new LinkedHashMap<>(values))` | 是（新 Reader 或既有 Reader 的可空列分支） |
| 查询模型 | `FieldDefinition.nullable=true`；NULL 序列化为 JSON `null`，不转 `""` / `"NULL"` | 否（`QueryDefinitionContractValidator` 不校验 nullable） |

**禁止**：用 `""` 或哨兵字符串（如 `"UNAVAILABLE"`）代替 NULL；放宽 `parseSingleRow`；把可空声明扩大到 Claim 四元组或输入证据列；全局取消现有非空约束。

**必须的测试**（P4 交付）：① NULL 与空串区分；② NULL 与字段缺失区分；③ 可空列为 NULL 时 `canonicalBytesNullable` 与 `contentDigest` 稳定可复现；④ Reader 返回 null 值不抛 NPE；⑤ 非可空列传 `null` 仍被拒绝。

### 13.3 金额单位纪律（写进 DWD SQL 与文档）

| 物理列 | 单位 | 禁止 |
|---|---|---|
| `total_amount_yuan` / `original_amount_yuan` / `shipping_fee_yuan` / `refund_amount_yuan` | **元**（DECIMAL 18,2） | 与 `*_cent` 相加 |
| `online_payment_cent` / `poi_receive_cent` / `logistics_fee_cent` / `platform_service_fee_cent` / `observed_amount_cent` | **分**（BIGINT） | 与 `*_yuan` 相加 |
| `reconciliationExtras` 内层 | **元** | 与分相加 |

列名后缀 `_yuan` / `_cent` 是**强制**的，作为静态检查依据。

---

## 14. 证据分类矩阵

本任务规定的五态：`VERIFIED_OFFICIAL` / `VERIFIED_SAMPLE` / `SYNTHETIC_TEST` / `UNVERIFIED` / `NOT_AVAILABLE`。

### 14.1 E1 证据

| # | 事实 | 状态 | 依据 |
|---|---|---|---|
| 1 | 订单 / 配送 / 出餐回调为 POST form，`application/x-www-form-urlencoded; charset=UTF-8` | VERIFIED_OFFICIAL | 指南 p4、docDetail/441、440、855、969 |
| 2 | 取消 199 / 退款 202、205 的 HTTP Method **未写** | VERIFIED_OFFICIAL（记录「未写明」这一事实本身） | docDetail/199、202、205 |
| 3 | 成功 ACK 为 `{"data":"ok"}`，`data` 必填；只返回 HTTP 200 或 `{"message":"ok"}` 不算成功 | VERIFIED_OFFICIAL | 指南 p4 + 各 docDetail 响应示例 |
| 4 | 签名算法：除 `sig` 外按名字母序 `&` 连接，接 `URL + ? + 排序串 + consumer_secret`，UTF-8 MD5 小写十六进制 | VERIFIED_OFFICIAL | 指南 p42 |
| 5 | 验签写两次解码；空值也参与拼接 | VERIFIED_OFFICIAL | 指南 p42 |
| 6 | **签名算法已用真实密钥验证** | **UNVERIFIED** | 12 份样本 `sig` 全为 `REDACTED`（实测） |
| 7 | **空值 + 两次解码组合已用真实密钥验证** | **UNVERIFIED** | 同上；样本中确有 6 处空值字段 |
| 8 | **两阶段 URL 解码有真实样本证据** | **VERIFIED_SAMPLE** | 本轮实测：4 份订单的 3 个嵌套字段、2 份退款的 4 个字段均需 2 次解码；`reconciliationExtras` 需 3 次 |
| 9 | 标量字段（`wm_poi_name` 等）**不得**二次解码 | **VERIFIED_SAMPLE** | 本轮实测：decode#1 后已可读中文 |
| 10 | `pictures` 为空串且**不是** JSON | **VERIFIED_SAMPLE** | 本轮实测 |
| 11 | 嵌套字段白名单（8 个） | VERIFIED_SAMPLE | 本轮实测 |
| 12 | 订单样本 60 / 59 字段 | VERIFIED_SAMPLE | 本轮实测（`parse_qsl` 计数） |
| 13 | 配送样本 21 字段 | VERIFIED_SAMPLE | 本轮实测 |
| 14 | 出餐考核 9 字段 / 出餐完成 7 字段 | VERIFIED_SAMPLE | 本轮实测 |
| 15 | 退款样本 17 字段 | VERIFIED_SAMPLE | 本轮实测 |
| 16 | **完整订单通知场景（172 / 199 / 202 / 205）** | **NOT_AVAILABLE** | `sample-inventory.md` 明确 `MISSING_SAMPLE` |
| 17 | 退款 `reject` / `cancelRefund` 样本 | **NOT_AVAILABLE** | 同上 |
| 18 | 退款到账成功 / 失败样本 | **NOT_AVAILABLE** | 官方写明不提供 |
| 19 | 独立支付回调 | **NOT_AVAILABLE** | 官方无此回调 |
| 20 | `shopInfoChanged`（门店主数据）样本 | **NOT_AVAILABLE** | 目录未收录（当日 19 条，未脱敏发布） |
| 21 | 重试次数 / 间隔 / 响应时限 | **UNVERIFIED** | 官方未写明 |
| 22 | 各回调稳定事件 ID | **UNVERIFIED** | `timestamp` 在重试时是否稳定未知 |
| 23 | `status=2` 在 441 的语义 | **UNVERIFIED**（与官方文字冲突） | 样本有 `2`，官方 441 只列 4/8/9 |
| 24 | 美团回调端口 80 / 8080 要求 | VERIFIED_OFFICIAL | 退款页 |
| 25 | 接单与非接单必须不同 AppID，回调地址不可复用 | VERIFIED_OFFICIAL | 指南 p46 |
| 26 | 验签实现（合成密钥） | SYNTHETIC_TEST | P2 将交付 |

### 14.2 E2 证据

| # | 事实 | 状态 | 依据 |
|---|---|---|---|
| 27 | ODS 写入 → Manifest → Validation → Publish → Pointer 全链路可运行 | VERIFIED_SAMPLE | `DE-P0-01-WORKER-01`、`PUBLISH-02/03` |
| 28 | 支付观察 POC 全链路（真实 Doris） | VERIFIED_SAMPLE（另一窗口人工验证） | `business-extension-guide.md` §12 |
| 29 | `DorisPhysicalLocators` 表白名单硬编码 3 张 | VERIFIED_SAMPLE（代码实测） | L19 |
| 30 | `DorisPhysicalOutputVerifier` 按表名分支 | VERIFIED_SAMPLE（代码实测） | L81-111 |
| 31 | Storage Profile 与 Reader 双向强校验 | VERIFIED_SAMPLE（代码实测） | `PhysicalReaderRegistry` L45-52 |
| 32 | `ClaimOutputContentParser` 强制单行且非空 | VERIFIED_SAMPLE（代码实测） | L67、L76、L88-92 |
| 33 | 新表在 dev Doris 上的实际 `DESC` | **UNVERIFIED** | 本轮不连接 Doris，未建表 |

### 14.3 E3 证据

| # | 事实 | 状态 | 依据 |
|---|---|---|---|
| 34 | 12 份样本**无**支付交易号 / 渠道流水号 / 原支付交易号 | **VERIFIED_SAMPLE** | `meituan-waimai-payload-analysis.md` §7 + 本轮全字段复核 |
| 35 | `payType=2` 只表示在线支付，非支付渠道 | VERIFIED_OFFICIAL + VERIFIED_SAMPLE | docDetail/172 + 4 份样本 |
| 36 | 金额单位：`total`/`originalPrice`/`shippingFee` 为元；`onlinePayment`/`wmPoiReceiveCent`/`logisticsFee`/`foodShareFeeChargeByPoi` 为分 | VERIFIED_OFFICIAL + VERIFIED_SAMPLE | 441 + 数值对应关系（17.25 元 = 1725 分） |
| 37 | `reconciliationExtras` 为元且内层是 JSON | VERIFIED_SAMPLE | 本轮实测 |
| 38 | 退款 `refund_id` 独立于订单号 | VERIFIED_SAMPLE | `80000000001` vs `9000000000000000012` |
| 39 | `agree` / `res_type=2` **不是**到账 | VERIFIED_OFFICIAL | docDetail/205 + 退款页 |
| 40 | 退款与原始支付的可靠关联 | **NOT_AVAILABLE** | 无原支付流水号 |
| 41 | 订单状态 `status=2` 的业务含义 | **UNVERIFIED** | 官方未列，样本有 |
| 42 | `deal_op_type`（取消操作人） | **NOT_AVAILABLE** | 199 无样本 |
| 43 | 同一订单两笔不同 `refund_id` | **NOT_AVAILABLE** | 只看到同一 `refund_id` 的 part → agree |
| 44 | 样本 `order_id` 长度不一致（16–19 位） | VERIFIED_SAMPLE（脱敏副作用） | 本轮实测：`9000000000000011` / `900000000000000009` 等 |

### 14.4 E4 证据

| # | 事实 | 状态 | 依据 |
|---|---|---|---|
| 45 | 一次 Claim 严格 1 行（四处硬约束） | VERIFIED_SAMPLE（代码实测） | §8.2 |
| 46 | Executor 输入恰好 1 个 ref | VERIFIED_SAMPLE（代码实测） | `IngestionRawPayloadResolver` L71 |
| 47 | Manifest 恒 1 成员 | VERIFIED_SAMPLE（代码实测） | `LocalWorkerManifestWriter` L283 |
| 48 | 多行路径仅 `poc_events` + `worker-output-v2` | VERIFIED_SAMPLE（代码实测） | `DorisPhysicalReader` L224-234 |
| 49 | Task/Attempt/Fencing/Lease/Heartbeat 可复用 | VERIFIED_SAMPLE | `DE-P0-01-WORKER-01` |
| 50 | `DATA_TRANSFORM` 端到端可运行 | **UNVERIFIED** | 未实现，P4 交付 |
| 51 | Doris `INSERT OVERWRITE` 幂等性（同 dt 同输入） | **UNVERIFIED** | 未在目标 Doris 版本实测 |
| 52 | Doris JDBC 返回 `affectedRowCount` 语义 | **UNVERIFIED** | 未实测 |
| 53 | DWD/DIM/DWS/ADS 表结构 | **UNVERIFIED** | 未建表 |
| 54 | Executor 访问数据库 | **部分实现**（约定禁止，需批准） | `business-extension-guide.md` §5.1 |

### 14.5 E5 证据

| # | 事实 | 状态 | 依据 |
|---|---|---|---|
| 55 | 无 Key / 错 Key → 401 | VERIFIED_SAMPLE | `DE-P0-01-VERIFY` §8.1 + 集成测试 |
| 56 | Identity 不可用 → 503 | VERIFIED_SAMPLE | 代码 + 集成测试 |
| 57 | `/internal/**` 经 Gateway → 404 | VERIFIED_SAMPLE | `DE-P0-01-VERIFY` §8.1 |
| 58 | 有效 Key 正向查询 | **有代码未验证** | `DE-P0-02` §7.1：明文 caller 文件不存在 |
| 59 | 数据集级授权（403） | **未实现** | 过滤器无 ACL 分支（实测） |
| 60 | Data Service 消费 `X-Caller-Id` | **未实现** | `rg` 结果为空（实测） |
| 61 | 查询审计表 | **未实现** | `rg audit --glob '*.sql'` 为空（实测） |
| 62 | 凭证格式 `<keyId>.<secret>` | VERIFIED_SAMPLE | `ApiKeyAuthenticationService.parse` |
| 63 | 只存 SHA-256 | VERIFIED_SAMPLE | `ApiKeyCredentialRepository` |
| 64 | `create-local-secrets.sh` 明文不可重建 | VERIFIED_SAMPLE | 脚本 L145-149 |
| 65 | 分布式 Trace | **NOT_AVAILABLE** | 仅有 `X-Correlation-Id`，无 tracing |

### 14.6 证据缺口 → 补齐方式

| 缺口 | 补齐方式 | 不补齐时的降级验收 |
|---|---|---|
| 真实密钥验签 | 用测试应用 `consumer_secret` 对原始 form 复算 | E1 只验收合成密钥；真实验签标 `UNVERIFIED` |
| 172 / 199 / 202 / 205 样本 | 接单 AppID 订阅对应回调后抓取脱敏 form | E1 只覆盖非接单链路；文档显式标注 |
| `reject` / `cancelRefund` | 同上 | 退款状态机只到 `APPROVED` |
| 同一订单多 `refund_id` | 抓取真实多次退款 | 不做多退款聚合验收 |
| 重试次数 / 间隔 | 实测或向美团确认 | 保守设定，不宣称已对齐 |
| 稳定事件 ID | 确认 `timestamp` 是否随重试变化 | 适配层组合键 + 文档标注 |
| `status=2` 语义 | 官方确认 | 标 `UNVERIFIED`，保留 `raw_status` |
| `shopInfoChanged` | 订阅该回调 | DIM 仅从订单快照反推，标注「观测维」 |
| 有效 Gateway 明文 Key | 由密钥持有人发放（gitignore） | E5 正向路径 `BLOCKED` |

---

## 15. 未解决问题与风险

### 15.1 原阻断项 —— 已全部决策关闭

三个阻断项已在 `DE-EXAMPLE-P1-DECISION` 中决策，**不再阻塞后续阶段**。结论详见 §3.5。

| ID | 原问题 | 决策 | 落地位置 | 状态 |
|---|---|---|---|---|
| **B1** | NULL 列无法落地（解析器拒绝空值 vs 任务要求必须 NULL） | 采用真正的 NULL；只允许 Schema 声明可空的字段传入 NULL；禁止哨兵字符串；不放宽既有非空约束 | §3.5.1、§13.2 | **已关闭** |
| **B2** | `DATA_TRANSFORM` 的 Executor 与「不接触数据库」约定冲突 | Executor 不直接操作数据库；职责下沉到 `DataTransformEngine` + `DorisTransformDataAccess`；现有 SPI 规范已支持，无需扩大 Executor 权限 | §3.5.2、§8.3、§8.4 | **已关闭** |
| **B3** | 无合法真实测试密钥，验签真实性未知 | 接受现状；合成密钥测试只标 `SYNTHETIC_TEST`；真实验签继续标 `UNVERIFIED`；不阻塞其他阶段 | §3.5.3、§5.4 | **已关闭** |

**剩余待办（不阻断开工，但必须执行）**：

| 项 | 说明 | 归属阶段 |
|---|---|---|
| `business-extension-guide.md` §5.1 补「组合式 Executor 的允许形态」 | B2 要求的唯一文档补充，澄清而非放宽 | P4 前 |
| E1 验收报告固定标注 `UNVERIFIED` | B3 要求的强制表述 | P2 |
| 可空列的六处同步落地 + 5 项测试 | B1 要求的完整兼容 | P4 |

### 15.2 高风险

| ID | 风险 | 影响 | 缓解 |
|---|---|---|---|
| R1 | 验签失败返回非 200 可能触发美团重试风暴 | 若返回 5xx，美团会重试失败报文 | 建议验签失败返回 **HTTP 200 + `{"data":"fail"}`**，并在文档说明理由（美团只看 `data` 字段） |
| R2 | `DATA_TRANSFORM` 的 `INSERT OVERWRITE` 在事务外 | 崩溃窗口内目标表已覆盖但无运行记录 | 接受「至少一次 + 可重算」；文档写明恢复步骤（§8.6） |
| R3 | `sourceId` 分族（order / payment / refund 三个）与直觉不符 | 配置容易写错 | 在 P6 文档解释原因；`IngestionSourceRouteValidator` 启动期校验兜底 |
| R4 | `status=2` 与官方冲突 | 状态映射可能错 | 保留 `raw_status`；标准值标 `UNVERIFIED`；不自行解释 |
| R5 | 每个 Claim 一个 Task | 大批量订单需 N 个 Task | Example 受控规模（单门店 / 单日 / 少量订单）；批量化列为后续 |
| R6 | 幂等键依赖 `timestamp` 稳定性 | 重复回调可能产生重复 ODS 行 | 适配层组合键（§5.8）；DWD 层按 `order_id + source_event_at` 去重 |
| R7 | 币种无来源字段 | `currency` 只能固定 `CNY` | 文档标注「平台设定，非来源字段」 |
| R8 | 无分布式 Trace | 审计只有 `trace_id` = `X-Correlation-Id` | 明确写「非分布式追踪」；后续接入 tracing 时扩展 |

### 15.3 中风险

| ID | 风险 | 缓解 |
|---|---|---|
| R9 | 3 套 Reader 重复代码 | 参数化 Reader 单实现注册 3 次 |
| R10 | Storage Profile 双向强校验易踩 | 文档给出「改一处必须改另一处」检查清单 |
| R11 | DDL 必须同时改两处（`deploy/compose/doris/` + `deploy/dev/`） | 检查清单 + P6 文档 |
| R12 | `SPRING_APPLICATION_JSON` 整体替换语义 | 文档明确「追加必须列出全部 Profile」 |
| R13 | 本分支不在 CI | 手动 dev Doris 验证；P6 文档写明 |
| R14 | `OdsPublicationOrchestrator` 硬编码 ODS v1 datasetId | 手工调用内部 API；文档给出完整顺序 |
| R15 | 审计 fail-closed 可能降低可用性 | 本阶段规模小；后续改异步时重新评估 |
| R16 | 授权用共享密钥 + 网络隔离 | 文档标注非生产级服务间认证 |

---

## 16. 各阶段验收标准

### P1（本文件）

1. 分支、HEAD、工作区状态与任务指定基线一致，且已记录。
2. 文档含任务要求的 12 项内容。
3. 每个「现有能力」结论都有文件 + 行号或报告引用。
4. 每个业务事实都有 §14 的五态标注之一。
5. 未修改任何非文档文件。

### P2（E1）

1. 用 `non-accepting-order-status-2.form` POST：**合成密钥**验签成功 → 返回 `{"data":"ok"}`；`ingestion_record` 有对应行；`payload_sha256` 可追溯；Outbox `PUBLISHED`。
2. 篡改 `sig` → 验签失败 → 返回非 ok；`ingestion_source_raw_callback.signature_status=REJECTED`；**无** `ingestion_record`。
3. 原始留存表可按 `order_id` / 通知类型查询；`sig` 值**不入库**。
4. 同一 form 重复 POST → 幂等，`ingestion_record` 仍 1 行。
5. 覆盖 12 份样本的解析（**不要求**全部走完 Task / Doris）。
6. 嵌套字段二次解码按白名单生效；标量字段中文**未损坏**（断言 `wm_poi_name == "示例门店"`）。
7. `pictures` 空串被正确处理（非 JSON、非 0）。
8. 接单必接报文缺失时，代码返回明确「未支持」，**不静默成功**。
9. 报告中真实密钥验签标 `UNVERIFIED`，且包含 §3.5.3 规定的固定表述（逐字）。
10. **根层业务键契约（P2-BUGFIX-01 补充）**：订单族映射结果根层含 `order_id`，退款族根层含 `refund_id`；必须有测试把真实样本经 `MeituanFormDecoder → MeituanEventMapper → OrderWorkerExecutor` 串联，并调用**真实** Executor 断言 `SUCCEEDED`。仅用 Mapper 单元测试**不构成**该条验收。

### P3（E2）

1. 3 张新 Doris 表 `DESC` 与各自 `ClaimOutputSchema` 逐列一致。
2. 一条经适配器接入的美团订单报文，经 Task → Worker 落到 `ods_meituan_order`，Claim 四元组恰好 1 行。
3. 三类数据集各自完成：Write Intent `OPEN` → Manifest `OUTPUT_REGISTERED` → Validation `PASSED`（`ruleSetVersion=1`）→ Prepare `PREPARED` → Publish `COMMITTED`，Pointer `revision=1`。
4. Data Service 内部查询命中，返回字段与 Doris `SELECT` 一致。
5. **POC 未受影响**：`ods_order_poc` / `ods_payment_poc` 行数不变；`dataset.poc.ods-orders-v2` Pointer `revision` 仍为 1；`dataset.poc.ods-orders` 仍 404。
6. 支付观察行 `payment_transaction_id IS NULL` 且原因字段非空；退款行 `original_payment_transaction_id IS NULL` 且原因字段非空。

### P4（E3 + E4）

1. 7 张分层表 + 1 张运行记录表创建成功，`DESC` 符合设计。
2. 触发 `transformId=dwd_meituan_order`：Claim `SUCCEEDED`，运行记录 1 行，DWD 行数与 ODS 可对账。
3. 按 `dwd → dim → dws → ads` 顺序执行，每步运行记录可查。
4. 重跑同一 `dt` 同一输入：`INSERT OVERWRITE` 幂等，DWS / ADS 行数不翻倍。
5. DWS 指标可被 SQL 反算：`SUM(dwd.total_amount_yuan)` = `dws.gmv`（同门店同日）。
6. ADS 指标与 DWS 一致（如退款率 = 退款额 / GMV）。
7. 运行记录数据集发布成功且可查询。
8. **输入版本固定可证**：同一命令重跑两次，`input_task_ids_digest` 相同且目标表行数相同。
9. 文档明确「转换结果表不进 Dataset 查询面」。
10. **B1 落地验收**：可空列声明与 Doris `DESC` 的 `Null` 列一致；`payment_transaction_id` / `original_payment_transaction_id` 落库为 SQL `NULL`（`IS NULL` 可命中），**不是** `""` 或哨兵值；查询响应返回 JSON `null`；§13.2 规定的 5 项测试全部通过。
11. **B2 落地验收**：`DataTransformExecutor` 的构造器**不含** `DataSource` / `Connection` / Repository 参数；数据库访问只出现在 `DorisTransformDataEngine` / `DorisTransformDataAccess` 内；`DataTransformEngine` 接口不依赖 Doris 类型；`business-extension-guide.md` §5.1 已补「组合式 Executor 的允许形态」。
12. **`DATA_TRANSFORM` 命名一致性**：代码、配置、文档、运行记录 `task_type` 均为 `DATA_TRANSFORM`，仓库内 `WAREHOUSE_TRANSFORM` 零命中（除历史记录中明确标注为「旧名」的引用）。

### P5（E5）

1. 无 `X-Api-Key` → 401 `UNAUTHORIZED`。
2. 错误 Key → 401。
3. 有效 Key + **未授权**数据集 → 403 `DATASET_ACCESS_DENIED`。
4. 有效 Key + 已授权 → 200，`rows` 与内部 Data Service 查询、Doris `SELECT` 三方一致。
5. 未发布数据集 → 404 `DATASET_NOT_PUBLISHED`。
6. 直连 Data Service 伪造 `X-Caller-Id` → 401。
7. `query_access_audit` 对 3/4 两条路径各 1 行，含 `caller_id` / `dataset_id` / `outcome_status` / `trace_id` / `occurred_at`。
8. 审计表**不含** API Key 明文 / secret / 哈希，**不含**业务数据。
9. 报告中不出现明文 Key。

### P6（E6）

1. 文档中每个类名、接口路径、Topic、表名、`taskType`、`sourceId` 都能在仓库检索到。
2. 新开发者仅凭 Example 文档 + 启动指南，能列出：基础设施命令、九服务启动、联调开关、适配器为何不直连 `/api/ingestion`、如何新增第二类 ODS。
3. 文档区分「已验证 / 有代码未验证 / 部分实现 / 未实现」，无「已支持」而无证据的表述。
4. `docs/README.md` 已登记新文档为派生材料。
5. `business-extension-guide.md` §8.4 / §9 已回写真实状态。

---

## 17. 推荐实施顺序与范围边界

### 17.1 推荐顺序

**P1 → P2 → P3 → P5 → P4 → P6**

理由：

1. P5 只需一个已发布数据集，P3 完成即可独立验收，不依赖 P4 的转换能力。
2. B1 / B2 已决策关闭（§3.5），P4 不再需要等待架构决策；仍建议排在 P5 之后，因为 P4 是改动量最大、核心改动最多的阶段，先让 E5 交付一个完整的外部查询闭环更利于尽早暴露问题。
3. P6 必须最后，因为文档要映射已实现内容；提前写会变成「设计文档冒充实现记录」。

若审核者更看重数仓分层完整性，可用 **P1 → P2 → P3 → P4 → P5 → P6**；两种顺序的 E1 / E2 交付物完全相同。

### 17.2 范围边界（每阶段）

| 阶段 | 新增文件 | 修改文件 | 改平台核心 | 改 Doris | 改配置 |
|---|---|---|---|---|---|
| P1 | 1（本文件） | 0 | 否 | 否 | 否 |
| P2 | ~9（6 Java + 1 迁移 + 2 测试） | 0 | **否** | 否 | 否 |
| P3 | ~32（3 类 × 契约/Executor/Writer/Reader/DDL + 测试） | 5 | **是**（M1/M2 逻辑 + M3/M4 装配/配置） | 是（3 张表） | 是（3 profile + 3 路由） |
| P4 | ~16（8 DDL + 8 Java + 契约 + 测试） | 5 | **是**（M1/M2/M3 + T5） | 是（8 张表） | 是（1 profile + 1 路由） |
| P5 | ~5（2 迁移 + 2 Java + 1 测试） | 3（Gateway 过滤器 + Data Service 拦截器装配 + 配置） | **是**（新增授权与审计能力） | 否 | 是（2 个新密钥） |
| P6 | 5（文档） | 2 | 否 | 否 | 否 |

**平台核心改动总量**：M1（locator 白名单）+ M2（核验分支）是 E2/E4 不可避免的；E5 新增授权 / 审计属**新能力**而非改造既有逻辑。P2 是唯一**零核心改动**的阶段。

### 17.3 明确不做（本轮与后续都不做，除非单独批准）

- 通用插件平台 / SPI 框架抽象
- DAG 引擎 / 调度平台（XXL-JOB、DolphinScheduler）
- Flink / Spark 执行器（`DATA_TRANSFORM` 只留 `engine` 扩展位，不实现）
- 完整 IAM / 角色 / 组织 / 通配授权
- 管理 UI / OpenAPI 门户
- 自动发布订阅（Worker 成功后自动走发布流程）
- 批量任务展开（每订单一个 Task 的批量化）
- 分布式追踪
- Kubernetes / 多租户
- 京东 / POS / 淘宝适配器

---

## 18. 本轮只读边界自检

| 禁止项 | 是否遵守 | 证据 |
|---|---|---|
| 修改 Java 代码 | ✅ 未改 | 仅读取；`git status` 无 Java 变更 |
| 修改 SQL / DDL / DML | ✅ 未改 | 仅读取 |
| 修改配置文件 | ✅ 未改 | 仅读取 |
| 修改数据库 | ✅ 未连接 | 未执行任何 JDBC / mysql |
| 修改 Kafka Topic | ✅ 未操作 | 未连接 |
| 修改 Nacos 配置 | ✅ 未操作 | 未连接 |
| 修改 Doris 表 | ✅ 未操作 | 未连接 |
| 启动 / 停止 / 重启服务 | ✅ 未操作 | 未启动任何进程 |
| 执行真实业务数据写入 | ✅ 未操作 | — |
| 发布 Dataset | ✅ 未操作 | — |
| 创建业务测试数据 | ✅ 未操作 | — |
| 新增应用服务 | ✅ 未新增 | `pom.xml` 未改 |
| 提前实施 P2–P6 | ✅ 未实施 | 仅写规格 |
| 提交或推送 Git | ✅ 未操作 | 无 commit / push |

**本轮实际执行的命令类型**：`git rev-parse` / `git status` / `git log`（只读）、`ls` / `find` / `rg` / `cat`（只读文件查看）、`python3`（对仓库内**已脱敏样本文件**做本地解析，不写文件、不连网络）。

`python3` 脚本只读取 `docs/integration/samples/meituan/` 下的 12 份 `.form` 并打印解析结果，**未写入任何文件**。

---

## 19. 结论

1. **E1–E6 全部有明确的实施与验收方案**（§5–§10、§16）。
2. **`DATA_TRANSFORM` 与现有 `taskType` / 执行链路已完成兼容性分析**（§3.3、§8.1–§8.4）：命名合法、注册机制兼容、三个既有 taskType 不受影响；方案 A **不是零核心改动**，需要新增执行器 + 引擎 + 数据访问组件 + 输出类型 + M1/M2/M3/M4。
3. **E5 覆盖认证、授权、401、403、成功与审计**（§9），且明确记录当前只有 401、无 403、无审计表。
4. **所有业务证据已按五态分类**（§14），并给出缺口补齐方式与降级验收边界。
5. **三个阻断决策已全部关闭**（§3.5）：
   - **B1**：采用**真正的 NULL**；只允许 Schema 明确声明可空的字段传入 NULL；禁止哨兵字符串；不放宽既有非空约束。六处兼容要求见 §13.2。
   - **B2**：`DataTransformExecutor` **不直接操作数据库**；职责下沉到 `DataTransformEngine` + `DorisTransformDataAccess`。现有 SPI 规范（`09` §2/§4、`10` §3、扩展指南 §5.1）**已支持**该隔离，**无需扩大 Executor 权限**，仅需在扩展指南补一段「组合式 Executor 的允许形态」。
   - **B3**：接受无真实测试密钥；合成密钥测试只标 `SYNTHETIC_TEST`；真实平台验签继续标 `UNVERIFIED`；不宣称真实验签通过；不阻塞其他阶段，但必须体现在 E1 验收报告。
6. **本轮严格保持只读边界**（§18）。

**关键纠正（相对 `DE-EXAMPLE-01-plan.md`）**：

| 计划表述 | 本规格实测结论 |
|---|---|
| 方案 A「零核心改动」 | **不成立**。需 M1/M2/M3/M4 + 引擎/数据访问分层 |
| 「嵌套字段需二次解码」（普遍表述） | **过度概括**。标量字段解两次会破坏中文；必须按字段名白名单 |
| 「注册 Writer Bean = 改平台代码」 | 属**装配扩展**，与 M1/M2 的逻辑分支修改应区分 |
| E3「标准模型 + 映射规则 + 转换 SQL」 | NULL 落地已决策为「新增可空入口」（§13.2） |
| E5「可选审计表」 | 本规格将其列为**必做**（任务要求「查询审计记录」），并明确 fail-closed |
| `WAREHOUSE_TRANSFORM` | 统一为 **`DATA_TRANSFORM`**（§3.3） |
| Executor 直接访问数据库 | **已否决**。改为 Engine + DataAccess 分层（§3.5.2） |

**停止点：规格与决策回写已完成，等待审核。不自动开始 P2，不提交、不推送。**
