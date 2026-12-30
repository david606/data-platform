# 业务扩展开发指南

> 文档类型：工程开发权威文档（面向业务开发者的操作指南）
> 状态：V1.0（2026-12-29 订正入口与扩展路径，使其与当前代码一致）。本指南描述的能力全部已在代码中实现；支付观察 POC 曾在本地隔离环境对真实 Doris 完成**人工**端到端验证（结果与可复现范围见 §12）。**新增业务**以 `platform-contracts-example` 与专用回调入口为准，不要把新业务写进 `platform-contracts/.../poc`。
> 上位依据：[工程结构与 Maven 模块设计](01-engineering-structure.md)、[应用架构](../architecture/02-application-architecture.md)。
> 适用范围：在现有平台骨架上新增业务数据源、业务数据类型、Executor、Writer/Reader、Dataset Contract、Query Definition。
> 维护责任：平台能力（注册表、Bootstrap、校验规则）变更时必须同步更新本指南；示例路径与类名必须可编译、可检索。

---

## 1. 先读懂这张图：一次业务查询是怎么跑通的

```
外部来源
  │  ① 专用业务 Controller（不要走通用 JSON 入口）
  │     美团  POST /internal/ingestion/meituan/callbacks/{notifyType}
  │     淘宝  POST /internal/ingestion/taobao/callbacks/order-effective
  │     富友  POST /order/store-push
  │     京东  POST /jd/djsw/newOrder
  ▼
协议处理            原始字节留存 → 验签 → 类型识别 / 字段校验 → 映射为内部事件
  │                 调用 IngestionEventService.ingest()
  │                 仅 ingest 提交成功后才 ACK（ACK 文本来源专属）
  ▼
Ingestion           把内部事件与 Kafka 发布意图写进同一事务（Outbox）
  │  ② Kafka: ingestion.record.accepted
  ▼
Task Control        按 sourceId 查路由配置 → 校验 Pipeline 已发布 → 建 Task + 执行请求 Outbox
  │  ③ Kafka: task.execution.requested
  ▼
Worker Runtime      Claim 任务 → 解析输入 → Executor 产出业务行 → Writer 写物理存储 + Manifest
  │  ④ Worker 结果回传（Accepted Result）
  ▼
Platform Management  Write Intent → Manifest 登记 → Validation（按表插件核验）→ Publication → Pointer
  │  ⑤ Published Pointer
  ▼
Data Service        解析 Pointer + 契约 → 规划 → Reader 读取 → 过滤/分页 → 返回
```

通用 JSON 入口 `POST /internal/ingestion/events/{ORDER|PAYMENT|REFUND}`（`IngestionEventController`）仍只服务已带平台头的内部调用。外部回调**必须**走来源专用 Controller，不能画成、也不能实现成该通用入口。

**关键认知**：上面这条链路的**控制面**（Write Intent / Manifest / Validation / Publication / Pointer）是数据集无关的。新增业务类型时，你**不需要**改控制面，只需要在六个扩展点上各加一份声明或实现。

**六个扩展点与本指南章节对应关系**：

| 扩展点 | 你要做的事 | 章节 |
|---|---|---|
| Dataset Contract + Query Definition | 新增一个 `BusinessDatasetDefinition` + `META-INF/services` 一行 | §3、§4 |
| Executor | 实现 `WorkerExecutor`，用独立 taskType | §5 |
| Writer | 实现 `ClaimOutputTypeWriter`，加 `@Component`，由 Spring 自动收集 | §6 |
| Reader | 实现 `RoutedPhysicalReader` 并配置 Storage Profile | §7 |
| Ingestion | 专用 Controller + 协议适配（验签 / ACK / 原始回调留存）+ YAML 路由 | §8 |
| 物理核验 | 实现 `PhysicalOutputVerifierPlugin` 并声明为 `@Component` | §2 第 11 步、§9、§13 |

---

## 2. 新增业务数据类型的完整清单（先看这个）

以本仓库已实现的**业务示例**为模板（美团观察 / 淘宝 217 / 富友订单推送均在 `platform-contracts-example`）。支付观察 POC 仍在 `platform-contracts/.../poc/`，**只服务既有 POC 数据集，不是新增业务的落点**。

**新增一个业务输出类型，固定是下面这些改动，一个都不能少，也不需要更多**：

| # | 动作 | 文件位置 | 是否改平台代码 |
|---|---|---|---|
| 1 | 定义物理行契约 + Schema 声明 | `platform-contracts-example/.../example/OdsXxxRow.java` | 否 |
| 2 | 定义 Dataset Contract + Query Definition | `platform-contracts-example/.../example/OdsXxxReadModel.java` | 否 |
| 3 | 声明业务数据集 | `platform-contracts-example/.../example/OdsXxxDatasetDefinition.java` | 否 |
| 4 | 注册数据集（一行） | `platform-contracts-example/src/main/resources/META-INF/services/com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition` | 否 |
| 5 | 专用 Controller + 协议处理 | `services/ingestion/.../source/{source}/`：Controller、验签、Parser/Mapper、RawCallback 留存、CallbackService 调用 `IngestionEventService.ingest()` | 否 |
| 6 | 实现 Executor | `services/worker-runtime/.../executor/XxxExecutor.java` | 否 |
| 7 | 实现物理写入端口（`@Component`） | `services/worker-runtime/.../output/DorisXxxWriter.java` | 否（Spring 自动收集） |
| 8 | 实现输出类型 Writer（`@Component`） | `services/worker-runtime/.../output/OdsXxxOutputTypeWriter.java` | 否（Spring 自动收集；**不要**改 `DorisWorkerOutputConfiguration`） |
| 9 | 实现物理 Reader | `services/data-service/.../reader/DorisXxxPhysicalReader.java` | 否 |
| 10 | 配置 Storage Profile | `services/data-service/src/main/resources/application-dev.yml`（及本机 Doris override，如使用） | 否（配置） |
| 11 | 按表物理核验插件（`@Component`） | `services/platform-management/.../manifest/{source}/XxxVerificationPlugin.java` | 否（**不要**改 `DorisPhysicalOutputVerifier`） |
| 12 | Doris 物理表 DDL | `deploy/compose/doris/ods_xxx.sql` + `deploy/dev/doris-poc-schema.sql`（两处同名表必须一致） | 否 |
| 13 | Ingestion 路由配置 | `services/task-control/src/main/resources/application-dev.yml` 的 `task-control.ingestion.routes` | 否（配置） |

> Writer 与 Verifier 都靠 `@Component` 自动注册：`WorkerOutputTypeRegistry` 收集全部 `ClaimOutputTypeWriter`；`PhysicalOutputVerifierPluginRegistry` 按 `plugin.table()` 索引插件。新增类型**不改** `DorisWorkerOutputConfiguration`，**不改** `DorisPhysicalOutputVerifier` 分派链，也**不改**表名白名单常量。
>
> **若输出类型含可选字段**，还需按 §3.6 声明真正的 NULL：覆盖 `nullableColumns()`、DDL 与 Schema 同步标 `NULL`、Reader 避免 `Map.copyOf` / `getLong`。这属于同一份实现的组成部分，不是额外第 14 项。

---

## 3. 新增 Dataset Contract 与 Query Definition

### 3.1 先理解一条硬约束：Contract Digest 不可原地升级

`DatasetReadContract` 的字段集合、物理映射和 `queryCapabilities` 全部参与 Digest 计算（见 `DatasetReadContractDigestCalculator`）。而 `dataset_version` 在发布时已经 pin 了当时的 Digest，`QueryExecutionService` 要求「已发布快照身份 == Query 绑定的契约身份」严格相等。

**因此：**

- ❌ 不能给已发布数据集「加一个字段」「加一个过滤算子」——这会改变 Digest，导致已发布数据立刻不可读。
- ✅ 正确做法是**新建独立 datasetId + 独立 contractId**，与旧数据集并存。

这正是 `dataset.poc.ods-orders` 与 `dataset.poc.ods-orders-v2` 并存、以及 `dataset.poc.ods-payments` 独立存在的原因。

**版本号提升规则（必读）：**

凡参与 Contract Digest 计算的契约定义字段发生变化，包括 `statement`、`compatibility`、`capabilities` 等，**必须提升 `contractVersion`**。

- ❌ 禁止在同一个 `contractVersion` 下修改契约内容。同一版本号对应两个不同 Digest 会让登记幂等校验判定为冲突（`ContractVersionConflictException`），并在启用 bootstrap 时导致 Platform Management 与 Data Service 启动失败。
- ✅ 物理 schema 未变化时，**不要求**同步提升 `schemaVersion`：`schemaVersion` 描述的是物理列结构，语义说明类变更不应牵连它。
- 提示：`CompatibilityDeclaration.statement` 参与 Digest 计算，因此修正契约文字说明同样属于「必须提升 `contractVersion`」的情形。

**QueryDefinition 版本号提升规则（必读）：**

`QueryDefinition` 有**独立于契约的版本维度** `queryVersion`。凡参与 Query Definition 内容摘要计算的字段发生变化，**必须提升 `queryVersion`**，特别是：

- 查询语句（`outputFieldIds` 与字段投影）。
- 查询参数定义（`parameters`）。
- 返回字段定义。
- 查询能力声明（`filterTemplates`、`sortTemplates`、`pagePolicy`、`executionLimits`）。
- **`contractIdentity` 引用变化**——这是最易遗漏的一项。

- ❌ 禁止同一个 `queryVersion` 对应不同 `QueryDefinition` 内容。`QueryDefinitionRegistryRepository` 会把「同版本号不同摘要」判定为 `QueryDefinitionVersionConflictException`，并在启用 bootstrap 时导致 Data Service 启动失败。
- ⚠️ `contractVersion` 与 `queryVersion` 是**两个独立的版本维度，不能混为一谈**：`QueryDefinition` 内嵌 `contractIdentity`，因此契约版本提升会连带改变 Query Definition 的内容摘要，此时 `queryVersion` 也必须一并提升。反之，只改查询语句而不改契约时，只需提升 `queryVersion`。

### 3.2 写物理行契约

新增业务参照 `platform-contracts-example/src/main/java/com/mtx/dataplatform/contracts/example/`（例如 `OdsFuiouOrderPushRow`、`OdsTaobaoShangouOrderRow`、`OdsMeituanMealRow`）。支付观察 POC 行契约仍在 `platform-contracts/.../poc/OdsPaymentPocRow.java`，仅作既有 POC 对照，不要把新业务放进 `poc` 包。

要点：

1. **实现 `CanonicalRow`**（`canonicalBytes()` + `contentDigest()`）。写入端与验证端必须用同一套编码，否则摘要不一致会导致数据读不出来。
2. **声明一个 `ClaimOutputSchema` 常量**，把「输出类型 / 物理表 / 逻辑对象 / Storage Profile / Schema 描述符 / 列定义」集中在一处。构造时会校验列定义与描述符一致，防止两份事实漂移。
3. **Claim 四元组（`task_id`、`attempt_id`、`fencing_token`、`claim_generation`）必须是 KEY 列**，业务列是 VALUE 列。
4. **列顺序即规范化字节顺序**，调整顺序会改变所有已写入数据的 Content Digest。

```java
public record OdsPaymentPocRow(...) implements CanonicalRow {
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            "ODS_PAYMENT_OBSERVATION_POC_V1",   // output_type
            "ods_payment_poc",                  // 物理表
            "ods-payment-poc",                  // 逻辑对象
            "doris-ods-payment-poc-v1",         // Storage Profile
            "ods_payment_poc/v1\ntask_id|VARCHAR(128)|NOT_NULL|KEY\n...",  // Schema 描述符
            List.of(new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false), ...));

    @Override
    public byte[] canonicalBytes() {
        return ClaimRowCanonicalizer.canonicalBytes(List.of(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                orderId, payType, amount, currency, ...));
    }
}
```

> **业务语义必须写清楚**。支付观察行刻意声明「不是支付流水」，依据是 `docs/investigation/production-evidence/08-payment-business-rules.md`：美团外卖报文没有支付交易号，`payType` 只表示货到付款/在线支付。**不要**把订单总价当实收金额。这类约束必须写进类的 Javadoc，否则下一个接手的人一定会越界。

### 3.3 写 Dataset Contract

参照 `OdsPaymentPocReadModel.datasetReadContract()`。标准四步：

```java
// 1. 定义字段
FieldDefinition orderId = new FieldDefinition("field.order-id", "orderId",
        FieldDefinition.LogicalType.STRING, false, null, null);
FieldDefinition amount = new FieldDefinition("field.amount", "amount",
        FieldDefinition.LogicalType.DECIMAL, false, 18, 2);

// 2. 逻辑对象 + 物理映射（schemaDigest 必须来自同一个 SCHEMA 声明）
LogicalObjectDefinition logicalObject = new LogicalObjectDefinition(
        LOGICAL_OBJECT_ID, List.of(orderId, payType, amount, currency),
        new PhysicalMapping(TABLE, OdsPaymentPocRow.schemaDigest(),
                Map.of(ORDER_ID_FIELD, "order_id", AMOUNT_FIELD, "amount", ...)));

// 3. 查询能力：只开放真正需要的能力
QueryCapability capability = new QueryCapability(LOGICAL_OBJECT_ID, Map.of(
        ORDER_ID_FIELD, new QueryCapability.FieldCapability(
                true, false, Set.of(QueryCapability.FilterOperator.EQUALS)),
        AMOUNT_FIELD, new QueryCapability.FieldCapability(true, false, Set.of())));

// 4. 先算 Digest，再回填身份（否则 Registry 会因摘要不符拒绝登记）
DatasetReadContractIdentity placeholder = new DatasetReadContractIdentity(
        DATASET_ID, CONTRACT_ID, CONTRACT_VERSION, SCHEMA_VERSION, "0".repeat(64));
DatasetReadContract draft = new DatasetReadContract(placeholder, DatasetReadContract.Status.DRAFT, ...);
String digest = new DatasetReadContractDigestCalculator().calculate(draft);
```

**必须返回 `Status.DRAFT`**。发布是平台的职责，`DatasetCatalog` 会拒绝任何非 DRAFT 声明并让启动失败。

### 3.4 写 Query Definition

参数与过滤模板必须成对出现：

```java
new QueryDefinition(
        "ods-payments.search", "v1", contractIdentity, LOGICAL_OBJECT_ID,
        List.of(ORDER_ID_FIELD, PAY_TYPE_FIELD, AMOUNT_FIELD, CURRENCY_FIELD),   // 投影
        List.of(new QueryDefinition.ParameterDefinition(
                "orderId", FieldDefinition.LogicalType.STRING, false, 128, null)), // 参数（可选）
        List.of(new QueryDefinition.FilterTemplate(
                "order-id-equals", ORDER_ID_FIELD,
                QueryCapability.FilterOperator.EQUALS, "orderId")),               // 模板 → 参数
        List.of(),                                                                // 排序模板
        new QueryDefinition.PagePolicy(10, 100),
        new QueryDefinition.ExecutionLimits(100, 10_000, 1, 0));
```

- `maxFilterCount=1` 与契约只开放一个算子保持一致。
- 参数的 `logicalType` 必须与字段类型相同，否则 `QueryDefinitionContractValidator` 会拒绝。
- `DECIMAL` 字段请声明 `precision`/`scale`，与物理列一致（本例 `DECIMAL(18,2)`）。

### 3.5 声明并注册数据集

```java
public final class OdsPaymentPocDatasetDefinition implements BusinessDatasetDefinition {
    @Override public String datasetId() { return OdsPaymentPocReadModel.DATASET_ID; }
    @Override public List<DatasetReadContract> readContracts() {
        return List.of(OdsPaymentPocReadModel.datasetReadContract());
    }
    @Override public List<QueryDefinition> queryDefinitions() {
        return List.of(OdsPaymentPocReadModel.queryDefinition());
    }
}
```

然后在 `platform-contracts-example/src/main/resources/META-INF/services/com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition` 追加一行全限定类名。POC 数据集仍登记在 `platform-contracts` 的同名 services 文件；两份文件按模块拆分、内容不重叠。

**这一步之后，Platform Management 和 Data Service 都会在启动时自动登记并发布你的契约与查询**（需 `platform.poc.bootstrap.enabled=true`）。不需要新建任何 `@Configuration`，也不需要改平台代码。

启动期会校验（失败即启动失败，不会静默跳过）：

- datasetId 重复
- 同 datasetId 下契约或查询版本身份重复
- 声明中的 datasetId 与契约/查询携带的 datasetId 不一致
- 契约不是 DRAFT，或 Digest 与内容不符
- Query 未绑定本数据集声明的契约，或超出契约字段能力

### 3.6 可选字段：声明真正的 NULL（不适用于既有输出类型）

当来源报文确实可能<b>不提供</b>某个业务字段时，**不要**填 `"0"`、`""` 或 `"UNAVAILABLE"` 之类的哨兵值。
哨兵会与真实值混淆，且无法在查询侧区分「未提供」与「提供了 0」。正确做法是声明真正的 NULL。

**声明方式（三处必须一致，否则 `DESC` 核验或摘要核验会失败关闭）**：

| 位置 | 要求 |
|---|---|
| `ClaimOutputSchema` | 该列 `Column.nullable = true`，描述符写 `NULL` |
| Doris DDL | 该列声明 `NULL` |
| `ClaimOutputTypeWriter` | 覆盖 `nullableColumns()`，返回该列名集合 |

实现类还必须使用可空规范化编码 `ClaimRowCanonicalizer.canonicalBytesNullable(...)`，
解析使用 `ClaimOutputContentParser.parseSingleRowWithNullables(...)`（或直接复用 Writer 的
`nullableColumns()` 传参）。可空列用 {@code -1} 长度前缀编码 NULL，与非空输出类型的编码互不影响。

**语义边界（必须区分三者）**：

- 字段缺失 → 仍然报错。缺失是上游漏字段，不是合法的空值；
- JSON `null` / 空串 → NULL。空串只在可空列上被接受，并被收敛为 NULL；
- 可空声明**不得**扩大到 Claim 四元组、输入证据列或订单必备事实。

**可空列对 Reader 的影响（易踩）**：`Map.copyOf` 遇到 `null` 值会抛 NPE。含可空列的输出类型，
其 Reader 必须改用 `Collections.unmodifiableMap(new LinkedHashMap<>(values))`，并用
`getObject(column, Long.class)` 而不是 `getLong` 读取可空数值列（后者会把 NULL 静默读成 0）。

**示例**：`OdsMeituanOrderRow` / `OdsMeituanOrderOutputTypeWriter` / `DorisMeituanOrderPhysicalReader`
是本仓库唯一实现该能力的链路，可作为模板。既有 `ODS_ORDER_POC_V1` 与
`ODS_PAYMENT_OBSERVATION_POC_V1` 均未声明可空列，行为与改造前完全一致。

---

## 4. 发布与查询的完整流程（手工触发，用于验证）

`platform.poc.bootstrap.enabled=true` 只负责**登记契约与查询定义**，不负责**发布数据**。发布一份新数据需要按顺序调用以下内部接口。

> **关于脚本可复现性（重要）**：仓库中现有的 `deploy/poc/ods-publication-orchestrate.sh` 只覆盖 **ODS Order v1**，它硬编码了 `OdsPublicationOrchestrationIds.ODS_DATASET_ID`，**不能**用来发布支付观察或其他新数据集。仓库目前**没有**提交支付观察 POC 的发布编排脚本。下面的接口顺序可以直接手工调用，但不要假设存在一个现成脚本可以一键复现支付 POC。

| 步骤 | 接口 | 说明 |
|---|---|---|
| 1 | `POST /internal/write-intents` | 绑定 Accepted Result；`datasetId` 用你的新数据集 |
| 2 | `POST /internal/write-intents/{id}/manifest` | 提交 Worker Manifest 引用与原始字节摘要 |
| 3 | `POST /internal/write-intents/{id}/validation` | `ruleSetVersion` 用 `"1"`（物理完整性规则） |
| 4 | `POST /internal/write-intents/{id}/prepare-publication` | 得到 `publicationId` 与 `datasetVersionId` |
| 5 | `POST /internal/publications/{id}/publish` | 提交发布并推进 Pointer |
| 6 | `GET /internal/datasets/{datasetId}/published-version` | 核对 `publicationId`、`datasetVersionId`、`pointerRevision` |
| 7 | `POST /internal/datasets/{datasetId}/queries/{queryId}/versions/{v}/execute` | 查询 |

**Write Intent 的 `contractDigest` 必须从 Registry 已发布记录读取**，不要自己算：

```sql
SELECT LOWER(HEX(contract_digest)) FROM dataset_read_contract_version
WHERE dataset_id = 'dataset.poc.ods-payments' AND contract_id = 'poc.ods-payment'
  AND contract_version = 'v1' AND schema_version = 'ods-payment-poc-v1' AND status = 'PUBLISHED';
```

**对外查询入口（经 Gateway）**：

```
POST /api/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute
```

Gateway 路由 `/api/datasets/*/queries/*/versions/*/execute` 使用通配，**新数据集/查询/版本自动可达**，无需改 Gateway 配置。但必须带 `X-Api-Key`，否则 401。

---

## 5. 新增 Executor

### 5.1 实现

新增业务参照 `TaobaoShangouOrderExecutor`、`FuiouOrderPushExecutor` 或 `MeituanMealExecutor`。支付观察 POC 的 `PaymentObservationExecutor` 仅作既有 POC 对照。

```java
@Component
@ConditionalOnProperty(prefix = "worker-runtime.executor.my-type", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class MyExecutor implements WorkerExecutor {
    public static final String TASK_TYPE = "MY_TASK_TYPE";

    @Override public String taskType() { return TASK_TYPE; }
    @Override public WorkerExecutionResult execute(WorkerExecutionContext context) { ... }
}
```

职责边界（必须遵守）：

- ✅ 只做「输入校验 + 生成输出正文」。
- ❌ 不接触 Claim 凭证、数据库、输出 Writer、发布控制。存储与状态由 Runner 负责。
- 输入校验失败返回 `WorkerExecutionResult.failed(category, safeErrorCode)`，不要抛异常（异常会被当成系统故障）。
- 只有「编程错误」（如 taskType 不匹配、context 为 null）才抛 `IllegalArgumentException`。

#### 5.1.1 组合式 Executor 的允许形态

当一次任务需要「执行外部计算」（例如数据集之间的转换）时，Executor 可以注入**领域服务或引擎抽象**，但不得自己承担数据访问细节。判定标准：

| 允许 | 禁止 |
|---|---|
| 注入无状态、无 Claim 凭证、无发布权限的领域服务 | 注入 `DataSource`、`Connection`、`JdbcTemplate` |
| 注入按受控白名单解析的注册表 | 注入 Repository、Claim Token、Claim Generation、Runner ID |
| 由领域服务内部持有数据访问组件并封装 SQL / 连接 / 事务 | 在 Executor 内拼接 SQL、打开连接、管理事务 |
| 由 Executor 做参数校验、执行编排、生命周期衔接 | 由 Executor 直接写物理表或推进发布状态 |

**依据**：[Worker Executor SPI 最小实施说明](../architecture/09-worker-executor-spi-implementation.md) §2/§4 与 [Worker Runner 编排实现说明](../architecture/10-worker-runner-orchestrator-implementation.md) §3 已明确「Executor 不接触数据库、Repository、Claim 凭证」。本节只澄清「注入领域服务」属于允许形态，**不放宽**上述约束，也不需要修订 09 / 10。

**已实现的先例（请以真实代码为准，不要以类名猜测能力）**：`OdsRowInputResolver` + `OdsRowReader` 是当前唯一落地的 `ods-row://` 形态——解析器把受控 ref 变成经摘要校验的输入字节；**允许 ODS 表名**在 Worker Runtime 的 `worker-runtime.ods-row.allowed-tables` 配置。`OdsRowReader` 按 `OdsRowTableSource` 分派 SELECT（当前显式装配美团订单 26 列与富友支付推送 Source，**不是**自动收集）。Claim 四元组只作绑定参数。需要跨行聚合时，业务领域服务可持有 `JdbcTemplate`（同一形态），但 Executor 本身仍不得注入 `DataSource` / `JdbcTemplate`。订单 DWS 的 `DwdOrderDailyAggregateSource`（领域服务）+ `MeituanOrderDwsDailyAggregateExecutor`（Executor）即按此形态实现。

### 5.2 taskType 必须唯一——这里有一个必须知道的陷阱

平台内置两个 Executor **共用** `PIPELINE_EXECUTION`：

| Executor | 生效条件 | taskType |
|---|---|---|
| `MockWorkerExecutor` | `worker-runtime.executor.mock.enabled=true` | `PIPELINE_EXECUTION` |
| `OrderWorkerExecutor` | `worker-runtime.executor.mock.enabled=false`（缺省即此） | `PIPELINE_EXECUTION` |

如果你新增的 Executor 也用 `PIPELINE_EXECUTION`，在 mock 开启时会有两个 Bean 声明同一 taskType，**应用启动失败**。

因此：

1. **新业务类型请使用独立 taskType**（如 `PAYMENT_OBSERVATION`），彻底避开这个开关。
2. 如果确实发生冲突，`WorkerExecutorRegistry` 的报错现在会同时给出**冲突的 Bean 名**和**涉及的配置开关**：

```
DUPLICATE_WORKER_EXECUTOR_TASK_TYPE:PIPELINE_EXECUTION [declared by mockWorkerExecutor and orderWorkerExecutor];
platform built-in executors share this taskType and are mutually exclusive via
worker-runtime.executor.mock.enabled — set it explicitly to true or false, or use a distinct taskType for the new executor
```

3. 启动日志会列出已注册的 taskType 与归属 Bean，便于核对：

```
Registered Worker Executors: taskTypes=[PAYMENT_OBSERVATION, PIPELINE_EXECUTION]
  owners={PAYMENT_OBSERVATION=paymentObservationExecutor, PIPELINE_EXECUTION=orderWorkerExecutor}
```

**约束**：taskType 必须匹配 `[A-Z][A-Z0-9_]{0,63}`，且全局唯一。

---

## 6. 新增 Writer（输出类型）

### 6.1 实现三件套

**① 物理写入端口**（参照 `DorisOdsPaymentWriter`）：表名、列名固定在代码中，**不接受调用方传入 SQL 标识符**；提供 `write(row)` 与 `read(taskId, attemptId, fencingToken, claimGeneration)`。

**② 输出类型 Writer**（参照 `OdsPaymentOutputTypeWriter`）：

```java
public final class OdsMyOutputTypeWriter implements ClaimOutputTypeWriter {
    @Override public ClaimOutputSchema schema() { return OdsMyPocRow.SCHEMA; }

    @Override public CanonicalRow parse(String outputContent, ClaimIdentity identity) {
        Map<String, String> values = ClaimOutputContentParser.parseSingleRow(
                mapper, outputContent, OdsMyPocRow.OUTPUT_TYPE, BUSINESS_COLUMNS, "ODS_MY");
        return new OdsMyPocRow(identity.taskId(), identity.attemptId(), ...);
    }

    @Override public ReadResult read(ClaimIdentity identity) { ... }
    @Override public void insert(CanonicalRow row) { ... }
    @Override public String physicalLocator(ClaimIdentity identity) {
        return "doris://data_platform_poc/" + schema().table() + "/" + identity.taskId() + "/"
                + identity.attemptId() + "/" + identity.fencingToken() + "/" + identity.claimGeneration();
    }
}
```

**③ 声明为 Spring Bean**（物理写入端口与输出类型 Writer 都加 `@Component`，并限定仅在 Doris 启用时装配）：

```java
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisOdsMyWriter {
    @Autowired
    public DorisOdsMyWriter(@Qualifier("dorisDataSource") DataSource dataSource) { ... }
}

@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsMyOutputTypeWriter implements ClaimOutputTypeWriter {
    @Autowired
    public OdsMyOutputTypeWriter(DorisOdsMyWriter writer) {
        this(writer, new ObjectMapper());
    }
}
```

`DorisWorkerOutputConfiguration` 只保留平台通用 Bean，并自动收集 `ClaimOutputTypeWriter`。新增输出类型不再修改该配置类。

### 6.2 适配器已经不需要你改

`DorisWorkerOutputWriterAdapter` 现在只按 `output_type` 查表分派：

- `output_type` 缺失 → 走旧版不透明输出兼容路径（写 `poc_events`）。
- `output_type` 存在且已注册 → 交给对应 Writer。
- `output_type` 存在但**未注册** → 抛 `UNSUPPORTED_WORKER_OUTPUT_TYPE:<type>`，**不会**静默退回兼容路径（否则写错类型名的数据会看起来成功但读不出来）。

### 6.3 幂等语义（实现时必须理解）

适配器对每个 Claim 身份执行：

1. `read()` 判断是否已存在。
2. 已存在且内容相同 → 跳过 `insert`，直接写 Manifest（重试幂等）。
3. 已存在但内容不同 → 抛 `OutputConflictException`。
4. 不存在 → `insert()`，然后**必须读回确认**；只有读到恰好一条且内容一致才写 Manifest。

所以 `insert()` **只做精确插入，不要自己实现「存在则更新」**。

### 6.4 启动期失败关闭

`WorkerOutputTypeRegistry` 在启动时拒绝：

- output_type 格式非法
- 两个 Writer 声明同一 output_type
- 两个 Writer 声明同一 Storage Profile（Manifest 只带 Profile，共用会导致 Reader 无法区分物理表）

---

## 7. 新增 Reader

参照 `services/data-service/src/main/java/com/mtx/dataplatform/dataservice/queryexecution/reader/DorisOdsPaymentPhysicalReader.java`。

### 7.1 实现要点

- 实现 `RoutedPhysicalReader`：`storageEngine()`、`storageProfileId()`、`read(plan, deadline, cancellation)`。
- **Locator 只携带行身份**，不能决定数据库、表、连接或凭据；这些必须固定在 Reader 内或由受控 DataSource 提供。
- 读取前必须核验：Manifest Schema Digest、物理表实际结构（`DESC`）、单行性、`physicalObjectVersion`、`contentDigest`、`rowCount`、`byteSize`。
- 过滤、排序、分页**复用 `MockPhysicalReader`**，不要自己写第二套语义。
- **投影值类型必须与契约声明一致**。例如契约声明 `DECIMAL`，投影就必须是 `BigDecimal`，不能是 `String`（否则数值过滤永远匹配不上）。

### 7.2 Storage Profile 双向强校验（第一次配置必踩）

`PhysicalReaderRegistry` 在启动时双向校验：

- 配了 Profile 但没 Reader → 启动失败 `No PhysicalReader is registered for configured Storage Profile ...`
- 有 Reader 但没配 Profile → 启动失败 `PhysicalReader is registered for an undeclared Storage Profile ...`
- 重复 Profile 或重复 Reader → 启动失败

配置位置（本地 Doris POC）：

```yaml
# deploy/compose/compose.doris-poc.override.yaml
SPRING_APPLICATION_JSON: '{"platform":{"data-service":{"storage-profiles":[
  {"storage-engine":"LOCAL_FILE","storage-profile-id":"local-worker-output-v1"},
  {"storage-engine":"DORIS","storage-profile-id":"doris-poc-events-v1"},
  {"storage-engine":"DORIS","storage-profile-id":"doris-ods-order-poc-v1"},
  {"storage-engine":"DORIS","storage-profile-id":"doris-ods-payment-poc-v1"}]}}}'
```

> **注意**：`SPRING_APPLICATION_JSON` 会**整体替换**列表，不是追加。新增 Profile 时必须把已有 Profile 一并列出。

---

## 8. 新增业务数据源（Ingestion 路由）

### 8.1 正式配置方式

路由现在有正式配置位置：`services/task-control/src/main/resources/application.yml` 的 `task-control.ingestion.routes`。

```yaml
task-control:
  ingestion:
    routes:
      meituan-waimai:
        pipeline-id: 3f2b1c9e-...      # 必须是已发布 Pipeline 的 UUID
        pipeline-version: v1
        task-type: PIPELINE_EXECUTION
```

或环境变量覆盖（`sourceId` 全大写、无连字符时可用）：

```bash
TASKCONTROL_INGESTION_ROUTES_POS_PIPELINEID=...
TASKCONTROL_INGESTION_ROUTES_POS_PIPELINEVERSION=v1
TASKCONTROL_INGESTION_ROUTES_POS_TASKTYPE=PIPELINE_EXECUTION
```

### 8.2 四条必须知道的规则

1. **sourceId 是精确匹配，大小写敏感**，不做前缀或通配。事件头 `X-Source-Id` 必须与配置 key 逐字相等。

2. **YAML key 含 `.` 或 `:` 时必须用方括号转义**。Spring 把 Map 的 key 当成属性路径，不转义会**静默出错**（不报错、不告警）：

   | 写法 | 绑定结果 | 后果 |
   |---|---|---|
   | `e2e-order:` | `e2e-order` | 正确 |
   | `e2e.payment:` | **整条路由被丢弃** | 事件到达时 `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED` |
   | `"[e2e.payment]":` | `e2e.payment` | 正确 |
   | `"e2e:payment":` | 被改写成 `e2epayment` | 与来源侧永远匹配不上 |
   | `"[e2e:payment]":` | `e2e:payment` | 正确 |

   可直接复制的写法：

   ```yaml
   task-control:
     ingestion:
       routes:
         e2e-order:                        # 普通 key，无需转义
           pipeline-id: 3f2b1c9e-1111-2222-3333-444455556666
           pipeline-version: v1
           task-type: PIPELINE_EXECUTION
         "[e2e.payment]":                  # 含 "."，必须加方括号
           pipeline-id: 3f2b1c9e-1111-2222-3333-444455556666
           pipeline-version: v1
           task-type: PAYMENT_OBSERVATION
         "[e2e:refund]":                   # 含 ":"，同样必须加方括号
           pipeline-id: 3f2b1c9e-1111-2222-3333-444455556666
           pipeline-version: v2
           task-type: PAYMENT_OBSERVATION
   ```

   方括号内是 sourceId 原文，**不要**把方括号写进 `X-Source-Id`。含 `.`、`:` 的 sourceId 本身是合法的，不需要为了配置而改名。

   **写错会在启动期失败**：`IngestionSourceRouteValidator` 会比对「配置源里的原始 key」与「实际绑定出的 key」，一旦发现某个 key 被丢弃或改写，立即抛 `INGESTION_SOURCE_ROUTE_KEY_MISBOUND` 并给出转义示例，不会带病运行。

3. **环境变量无法可靠表达所有特殊字符的 sourceId**。relaxed binding 会把 `.`、`-`、`:` 当分隔符：`e2e-payment` 会变成 `e2epayment`，导致 `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED`。环境变量只适合 `POS`、`MEITUANWAIMAI` 这类纯字母数字 key；其余一律写 YAML。

4. **配置错误在启动期失败**。`IngestionSourceRouteValidator` 会校验 pipelineId 是 UUID、版本形如 `v1`、taskType 与 sourceId 合法；任何一条非法都会让服务启动失败并列出全部问题。sourceId 的合法口径由 `IngestionSourceRoutes.SOURCE_ID_PATTERN` 单点定义，启动期与运行期共用，不会出现「启动能过、运行被拒」。

### 8.3 完整接入步骤

1. **专用 Controller**：为外部协议新建独立入口（参照 `MeituanCallbackController`、`TaobaoCallbackController`、`FuiouOrderPushController`）。**不修改** `IngestionEventController`。用 `byte[]` 接收原始正文。
2. **协议处理**（在来源 `*CallbackService` 内，顺序不可颠倒）：
   - 原始回调留存（`*RawCallbackRepository`，写入后再验签）；
   - 来源专属验签（未配置且 `require-signature=true` 时失败关闭）；
   - 类型识别与字段校验；
   - 映射为平台内部 JSON；
   - 调用 `IngestionEventService.ingest()`；
   - **只有 ingest 提交成功后才返回成功 ACK**。ACK 文本来源专属（美团 `{"data":"ok"}`、淘宝 `{"message":"ok"}`、富友 `resultCode=000000`），不要套用另一来源的 ACK。
3. 先创建并发布 Pipeline 版本（`POST /internal/pipelines` → `/versions` → `/versions/{v}/publish`）。路由引用的版本必须已发布，否则事件处理会失败。
4. 在 YAML 登记 `sourceId → pipeline / taskType`（见 §8.1）。
5. 若需要新事件分类，扩展 `BusinessEventType` 枚举，并在 Gateway `application.yml` 增加一条显式路由（Gateway 刻意不用路径变量，新增事件族必须显式登记）。当前业务示例的 `business_event_type` 仍是 `ORDER`。

### 8.4 已知缺口（本轮未解决，不要误以为已支持）

> **本节状态（E5-08 核验后订正）**：本节曾列出「只接受 application/json」「没有验签扩展点」「美团 form 回调无法接入」三项缺口。这三项**均已由美团专属适配器解决**，不再成立。以下是当前真实缺口。

**已解决（不再是缺口）**：

| 曾记录为缺口 | 现状 | 证据 |
|---|---|---|
| 只接受 `application/json` | 通用入口 `IngestionEventController` 仍只接受 JSON；美团回调走**独立入口** `MeituanCallbackController`（`consumes=application/x-www-form-urlencoded`） | `MeituanCallbackController:49` |
| 没有验签扩展点 | 已有 `MeituanSignatureVerifier`，MD5 验签在生产路径默认开启（`require-signature: true`），未配置密钥时**失败关闭**并拒绝所有回调 | `MeituanSignatureVerifier`、`application.yml:67` |
| 美团 form 回调无法接入 | 已接入：`/internal/ingestion/meituan/callbacks/{notifyType}`，支持订单族 `order-status`/`delivery-status`/`meal-assessment`/`meal-done`，以及代运营部分退款 `refund`（仅样本已证实的 `part`/`agree`） | `MeituanNotifyType`、`MeituanCallbackService` |
| 440 配送只接入、未消费 | 已改为独立观察链路：`sourceId=meituan-waimai-delivery`、`taskType=MEITUAN_DELIVERY_OBSERVATION`、表 `ods_meituan_delivery`。`business_event_type` 仍是 `ORDER`。`logistics_status` 原样保存；不保存配送员个人信息 | `MeituanDeliveryExecutor`、`OdsMeituanDeliveryRow` |
| 855/969 出餐只接入、未消费 | 已改为独立观察链路：`sourceId=meituan-waimai-meal`、`taskType=MEITUAN_MEAL_OBSERVATION`、表 `ods_meituan_meal`。`business_event_type` 仍是 `ORDER`。855 与 969 共用链路但分别保存；不映射履约状态，不伪造出餐完成时间。**2026-12-28 dev 端到端已跑通**（测试密钥，不是真实美团验签）；当前 Pointer 一次只暴露最新一份观察，历史 855 需钉 `datasetVersionId` | `MeituanMealExecutor`、`OdsMeituanMealRow`；证据见 [美团外卖接入契约](../integration/meituan-waimai-ingestion.md) |
| 淘宝闪购 217 未接入 | 已改为独立观察链路：`sourceId=taobao-shangou-order`、`taskType=TAOBAO_SHANGOU_ORDER_OBSERVATION`、表 `ods_taobao_shangou_order`。只处理 217；订单号取 `message.id`；ACK 使用淘宝 `message` 协议。不推导订单状态。**2026-12-28 217 观察 dev 端到端已跑通**（测试密钥，不是真实淘宝验签）。订单详情主动查询见独立 `sourceId=taobao-shangou-order-detail-query`、`taskType=TAOBAO_SHANGOU_ORDER_DETAIL_QUERY`、表 `ods_taobao_order_detail_query`、`dataset.example.taobao-order-detail-query`。2026-12-29 Dev E2E（`java -jar` + Mock HTTP）已跑通，证据等级 `SYNTHETIC_TEST`；真实淘宝 getOrder `UNVERIFIED`。退款商品累计快照见独立 `sourceId=taobao-shangou-refund-food-query`、`taskType=TAOBAO_SHANGOU_REFUND_FOOD_QUERY`、表 `ods_taobao_refund_food_query`；第一阶段 23/25/33/35/37/39 且需 217 锚点，无锚点不补偿。2026-12-29 Dev E2E `DEV_E2E_ACCEPTED`（`java -jar` + Mock HTTP，`SYNTHETIC_TEST`）；真实淘宝 `queryRefundFoodInfos` `UNVERIFIED` | `TaobaoShangouOrderExecutor`、`TaobaoShangouOrderDetailQueryExecutor`、`OdsTaobaoShangouOrderRow`、`OdsTaobaoOrderDetailQueryRow`；证据见 [淘宝闪购 217 接入契约](../integration/taobao-shangou-ingestion.md) |
| 富友订单推送未接入 | 已改为独立观察链路：`sourceId=fuiou-order-push`、`taskType=FUIOU_ORDER_PUSH_OBSERVATION`、表 `ods_fuiou_order_push`（读契约 `ods-fuiou-order-push-v2`）。入口 `POST /order/store-push`。保留 `orderType`/`pushType` 原文，并保存候选订单头所需 `shop_id`/`order_state`/`order_amt`/`pay_amt`/`crt_tm`/`channel_type`/`pay_ssn` 原文。候选订单头 DWD：`DATA_TRANSFORM` `transformId=fuiou-dine-in-candidate-order-type-01`、表 `dwd_fuiou_candidate_order_header`、规则 `FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01`（`01` 进入，`02`/`03` 排除）；堂食语义 UNCONFIRMED。**2026-12-30 Dev 端到端 `DEV_E2E_ACCEPTED`**（`SYNTHETIC_TEST`，**不是**真实富友验签）。真实富友平台验签 **未验证** | `FuiouOrderPushExecutor`、`PublishedFuiouOrderLookup`、`OdsFuiouOrderPushRow`、`DwdFuiouCandidateOrderHeaderRow`；证据见 [富友订单推送接入契约](../integration/fuiou-order-push-ingestion.md) §6 / §7 |
| 京东 newOrder 未接入 | 已改为独立观察链路：`sourceId=jd-waimai-new-order`、`taskType=JD_NEWORDER_OBSERVATION`、表 `ods_jd_new_order`。入口 `POST /jd/djsw/newOrder`。保留 `billId`/`statusId`/`timestamp` 原文。验签失败按旧系统返回成功 ACK 但不写 `ingestion_record`。其它消息类型返回重试 ACK。**2026-12-29 Dev 端到端 `DEV_E2E_ACCEPTED`**（证据等级 `SYNTHETIC_TEST`：合成 Form + 测试密钥，**不是**真实京东验签）。订单详情主动查询见独立 `sourceId=jd-waimai-order-detail-query`、`taskType=JD_WAIMAI_ORDER_DETAIL_QUERY`、表 `ods_jd_order_detail_query`。订单头 DWD 见 `DATA_TRANSFORM` `transformId=jd-waimai-order-header`、表 `dwd_jd_waimai_order_header`。真实京东平台验签与真实 OpenAPI **未验证** | `JdNewOrderExecutor`、`JdWaimaiOrderDetailQueryExecutor`、`OdsJdNewOrderRow`、`OdsJdOrderDetailQueryRow`、`DwdJdWaimaiOrderHeaderRow`；证据见 [京东 newOrder 接入契约](../integration/jd-new-order-ingestion.md) |

**当前真实缺口**：

- **美团退款只交付代运营部分退款观察级 ODS**。`refund` 路径已接入独立 `sourceId=meituan-waimai-refund`、独立 `taskType=MEITUAN_REFUND_OBSERVATION`，ODS 表为 `ods_meituan_refund`。首期只接受已有样本的 `part` / `agree`；`agree` 只表示来源同意，不是到账成功。未实现：全额退款、`reject`/`cancelRefund`、接单 205、退款 DWD/指标、退款商品拆行、退款与原支付关联、支付交易号或到账状态。未知形态返回 `MEITUAN_REFUND_NOTIFY_TYPE_UNSUPPORTED`。历史调查见 [E5-07 退款链路可靠性核验](../investigation/developer-edition/E5-07-refund-message-reliability-review.md)（该文核验的旧实现已移除，当前实现是新的观察级切片）。
- **真实验签未与美团平台比对**。验签实现与官方条文自洽，且用合成密钥有 10 项测试；但仓库无真实 `consumer_secret`，因此「与美团平台一致」**未验证**。
- **淘宝闪购订单头 DWD 与商品明细 DWD 已交付最小闭环**（`DATA_TRANSFORM` + `transformId=taobao-shangou-order-header` / `taobao-shangou-order-items`），仍不含优惠/支付/退款 DWD。取消、其余通知、真实 OpenAPI 未实现。仓库无真实淘宝密钥与脱敏样本，因此「与淘宝平台一致」**未验证**。
- **富友候选订单头 DWD 不是已确认堂食订单**。`orderType=01` 仅按规则 ID 进入候选头；金额单位与时间纪元 `UNCONFIRMED`。商品明细、支付关联、把 03 合并到主单、堂食标准化仍未做。真实富友平台验签 **未验证**。
- **855 / 969 不做 DWD 出餐状态映射或跨通知裁决**。观察级 ODS 已交付；不得把 969 当成 855 的完成态，也不得在本层发明履约状态机。

---

## 9. 已知限制（必须读，避免误判）

| 限制 | 影响 | 现状 |
|---|---|---|
| **Platform Management 物理核验：已改为插件注册表，不再是「按表硬编码」** | 新增一张按表核验的表，只需新增一个 `PhysicalOutputVerifierPlugin` 实现并注册为 Bean；**不需要**改 `DorisPhysicalOutputVerifier` 的分派链，也**不需要**改任何白名单常量 | **已抽象（2026-12-25 `0bc6092` 起）**。`PhysicalOutputVerifierPluginRegistry` 按 `plugin.table()` 索引插件，`DorisPhysicalLocators` 的表名白名单由 `allowedLocatorTables()` 派生，本类已**不持有**任何静态表名。**2026-12-26 P1-A4 实证**：新增 `ads_meituan_order_daily_metric` 只新增 `AdsMeituanOrderDailyMetricVerificationPlugin`（业务包 `manifest/meituan/`）一个类，`DorisPhysicalLocators` 与分派链零改动，Validation 真实通过（`PHYSICAL_OUTPUT_INTEGRITY` PASSED、`diagnostic_code` 为空）。E5-08 记录的「七处 verify 方法 / `ALLOWED_TABLES` 7 张表」描述的是 `0bc6092` **之前**的状态，已作废 |
| **`ods-row://` 允许表必须在 Worker Runtime 显式声明** | 新业务若要用 `ods-row://` 读一张 ODS 表，在**会执行该任务的 Profile** 的 `worker-runtime.ods-row.allowed-tables` 加入表名（`local` / `dev` / `prod` 各自按需配置）。**不要**改 `platform-contracts`。Java 默认是空集合，未声明则全部拒绝 | **已参数化**。`OdsRowReference.parse(ref, allowedTables)` 不再内置表名；`application-local.yml` 与 `application-dev.yml` 已声明 `[ods_meituan_order, ods_fuiou_payment_push]`。`application-prod.yml` **未内置**表名。该列表**不是**物理核验插件白名单。列集在 `OdsRowTableSource`；当前 2 个 Source 由 `DorisWorkerOutputConfiguration` 显式 `@Bean`。新表还要新增 Source 并注册，不能只改 YAML |
| **可空列需要平台层三处协同** | 声明 NULL 需要同时改 `ClaimOutputSchema`、DDL 与 Writer 的 `nullableColumns()`；Reader 还必须避免 `Map.copyOf` 与 `getLong` | 已有可用模板（§3.6），但没有编译期强制「三处一致」，只能靠 `DESC` 核验与测试兜住 |
| Worker 结果 Topic 与执行请求 Topic 曾硬编码 | 无法做完全隔离的部署 | 本轮已改为可配置（`worker-runtime.outbox.publisher.succeeded-topic`、`task-control.kafka.execution-requested-topic`），默认值保持不变 |
| 非 Doris 集成测试需要真实 MySQL + Kafka | 干净机器上 `./mvnw verify` 会失败 | 既有状况，未在本轮改变；运行方法见 §11 |
| `OdsPublicationOrchestrator` 硬编码 ODS v1 datasetId | 发布脚本只能发布 ODS v1 | 新数据集需按 §4 手工调用内部接口 |
| 无 metrics / tracing | 仅 Correlation ID | 既有状况 |

---

## 10. 命名与代码规范（新增代码必须遵守）

- **中文注释**解释「职责、关键设计、易误解行为」，不要逐行翻译代码。
- 类与方法职责单一；一个类只做一件事（解析 / 写入 / 读取 / 声明）。
- 错误码语义明确、稳定，使用 `大写_下划线`，并带业务前缀（如 `ODS_PAYMENT_AMOUNT_SCALE_EXCEEDED`）。
- 日志必须带上下文（`taskId`、`attemptId`、`datasetId`），不要只打「失败」。
- 事务边界明确：跨服务调用不进本地事务；物理写入后必须读回确认。
- 幂等与重试行为要能从代码直接读出来（见 §6.3）。
- 新增代码必须有对应单元测试；涉及真实存储的必须有受开关门控的集成测试。

---

## 11. 本地开发、构建与测试

### 11.1 构建

```bash
./mvnw -B -ntp clean verify
```

> `verify` 包含需要真实 MySQL + Kafka 的集成测试。若本机没有基础设施，会失败——这是既有状况，不是代码坏了。

### 11.2 只跑单元测试（不需要任何外部基础设施）

```bash
./mvnw -B -ntp test -Dtest='!*IntegrationTest' -Dsurefire.failIfNoSpecifiedTests=false
```

### 11.3 跑完整 verify（需要本机 MySQL + Kafka）

测试通过环境变量读取库密码，密码文件在 `deploy/compose/secrets/`：

```bash
export PLATFORM_MANAGEMENT_DB_PASSWORD="$(cat deploy/compose/secrets/platform_management_db_password)"
export DATA_SERVICE_DB_PASSWORD="$(cat deploy/compose/secrets/data_service_db_password)"
export INGESTION_DB_PASSWORD="$(cat deploy/compose/secrets/ingestion_db_password)"
export TASK_CONTROL_DB_PASSWORD="$(cat deploy/compose/secrets/task_control_db_password)"
export WORKER_RUNTIME_DB_PASSWORD="$(cat deploy/compose/secrets/worker_runtime_db_password)"
export PIPELINE_DB_PASSWORD="$(cat deploy/compose/secrets/pipeline_db_password)"
./mvnw -B -ntp clean verify
```

### 11.4 真实 Doris 集成测试（默认跳过）

这些测试由 `DORIS_IT_ENABLED` 门控，未设置时整类跳过，不建立任何连接：

```bash
export DORIS_IT_ENABLED=true
# 地址必须按你的环境填写。192.168.0.198 是历史地址，E5-08 核验时已不可达，不要照抄。
export DORIS_JDBC_URL="jdbc:mysql://<doris-fe-host>:9030/data_platform_poc"
export DORIS_USERNAME=root
export DORIS_PASSWORD=""
./mvnw -B -ntp -pl platform-contracts,services/worker-runtime,services/data-service -am \
  test -Dtest='Doris*IntegrationTest' -Dsurefire.failIfNoSpecifiedTests=false
```

测试会校验目标库必须是 `data_platform_poc`，否则直接停止且不连接。

**数据隔离方式（E5-06 起）**：新增的 Writer → Reader 闭环测试（`DorisWriterReaderRoundTripIntegrationTest`、
`DorisOdsMeituanOrderWriterReaderRoundTripIntegrationTest`）每次运行生成新 `task_id`，写入前断言身份不存在，
`finally` 中按该 `task_id` 精确 `DELETE` 并断言零残留。**既有部分 IT 仍采用「固定身份 + 不清理」范式**，
两种范式并存，不要假设所有 Doris IT 都会自清理。

### 11.5 本地启动完整链路

```bash
docker compose -f deploy/compose/compose.yaml \
               -f deploy/compose/compose.doris-poc.override.yaml up -d --build
```

关键开关：

| 变量 | 作用 |
|---|---|
| `PLATFORM_POC_BOOTSTRAP_ENABLED=true` | 启动时登记并发布契约与查询定义 |
| `PLATFORM_MANIFEST_REGISTRATION_ENABLED=true` | 启用 Manifest 登记与 Validation |
| `WORKER_RUNTIME_RUNNER_ENABLED=true` | 启用 Worker 领取任务 |
| `WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED` | 必须显式设置；`true` 用 Mock，`false` 用真实 Executor |
| `DORIS_ENABLED` / `PLATFORM_DORIS_ENABLED` | 启用 Doris 读写 |

### 11.6 建物理表

```bash
# 主机按你的环境填写；192.168.0.198 已失效，不要照抄。
mysql -h <doris-fe-host> -P 9030 -u root < deploy/compose/doris/ods_payment_poc.sql
mysql -h <doris-fe-host> -P 9030 -u root -e "DESC data_platform_poc.ods_payment_poc;"
```

`DESC` 结果必须与 `ClaimOutputSchema` 的列定义逐列一致（名称、类型、NULL、KEY），否则 Reader 与 Verifier 都会拒绝。

**全量建表**：`deploy/dev/doris-poc-schema.sql` 当前包含 **24 张表**（与 `CREATE TABLE` 语句一致）：

| 分组 | 表 |
|---|---|
| POC | `poc_events`、`ods_order_poc`、`ods_payment_poc` |
| 美团 441 五层 | `ods_meituan_order`、`dwd_meituan_order`、`dim_meituan_order_status`、`dws_meituan_order_status_daily`、`ads_meituan_order_daily_metric` |
| 美团观察级 ODS | `ods_meituan_refund`、`ods_meituan_delivery`、`ods_meituan_meal` |
| 淘宝观察级 ODS | `ods_taobao_shangou_order` |
| 淘宝订单详情查询 ODS | `ods_taobao_order_detail_query` |
| 淘宝退款商品累计查询 ODS | `ods_taobao_refund_food_query` |
| 淘宝订单头 / 商品明细 DWD | `dwd_taobao_shangou_order_header`、`dwd_taobao_shangou_order_item` |
| 富友观察级 ODS | `ods_fuiou_order_push`、`ods_fuiou_payment_push` |
| 富友支付/退款来源事实 DWD | `dwd_fuiou_payment_source`、`dwd_fuiou_refund_source` |
| 富友候选订单头 DWD | `dwd_fuiou_candidate_order_header` |
| 京东观察级 ODS | `ods_jd_new_order` |
| 京东订单详情查询 ODS | `ods_jd_order_detail_query` |
| 京东订单头 DWD | `dwd_jd_waimai_order_header` |

对应单表 DDL 在 `deploy/compose/doris/*.sql`。注意 `deploy/dev/provision-doris.sh` 执行后 **只校验前 3 张 POC 表存在**，其余表虽会创建但脚本不做断言——缺表时脚本不会失败。

---

## 12. 参考实现：支付观察 POC 的验证证据

> **证据性质（先读这一段）**：下表是**本地人工执行**的验证结果，执行者手工调用内部接口并核对数据库。仓库中**没有**提交支付观察 POC 的发布编排脚本，因此**其他开发人员无法用仓库内脚本一键复现**这些结果。仓库里唯一存在的编排脚本 `deploy/poc/ods-publication-orchestrate.sh` 只服务 ODS Order v1，与支付观察无关。
>
> 可复现的部分是**测试代码**：`DorisOdsPaymentWriterAdapterIntegrationTest`、`DorisOdsPaymentPhysicalReaderIntegrationTest`、`DorisPhysicalOutputVerifierOdsPaymentTest` 在设置 `DORIS_IT_ENABLED=true` 并指向 `data_platform_poc` 后可以重跑（见 §11.4）。

支付观察 POC 是本指南的唯一模板，已在本地隔离环境对**真实 Doris** 跑通全链路：

| 验证点 | 结果 | 证据 |
|---|---|---|
| PAYMENT 事件经 Ingestion → Kafka → Task Control 建任务 | 通过 | `task_type=PAYMENT_OBSERVATION` |
| 来源路由由 YAML/环境变量配置生效 | 通过 | 路由在启动期校验通过并建任务 |
| Worker 写入真实 Doris | 通过 | `ods_payment_poc` 恰好 1 行，`amount=88.80` |
| Manifest 成员身份正确 | 通过 | `objectKey=ods_payment_poc`、`profile=doris-ods-payment-poc-v1` |
| Validation 含真实 Doris 物理核验 | 通过 | `validation=PASSED` |
| Publication + Pointer | 通过 | `pointerRevision=1`、`memberCount=1` |
| Data Service 按 `orderId` 查询 | 通过 | 返回 `pay-type=ONLINE`、`amount=88.8`、`currency=CNY` |
| 旧 ODS Order 数据集未受影响 | 通过 | 4 个既有 Contract Digest 逐字节一致 |
| 相同 Claim 身份重试幂等 / 不同内容冲突拒绝 | 通过 | `DorisOdsPaymentWriterAdapterIntegrationTest` |
| 支付行不写入 ODS Order 表 | 通过 | 隔离性断言 |

**与 Mock 的区分**：上述本地人工验证与 `DorisOdsPaymentWriterAdapterIntegrationTest`、`DorisOdsPaymentPhysicalReaderIntegrationTest`、`DorisPhysicalOutputVerifierOdsPaymentTest` 分别覆盖真实 Doris 与 Mock 两条路径；Mock 测试不建立任何 Doris 连接，真实测试未设置开关时整类跳过。

---

## 13. 你可以开始开发了吗？

**可以。** 前提是按本指南操作，并且：

- 新业务类型使用**独立 datasetId / 独立物理表 / 独立 Storage Profile / 独立 taskType**。
- 不修改任何已发布契约的正文（会改变 Digest，导致已发布数据不可读）。
- 新增按表核验的表时，**只需在业务包内新增一个 `PhysicalOutputVerifierPlugin` 实现**（`@Component` + `@ConditionalOnProperty(platform.doris.enabled)`），由 `PhysicalOutputVerifierPluginRegistry` 在启动期自动发现并索引；**不需要**改 `DorisPhysicalOutputVerifier` 的分派链，也**不需要**改任何表名白名单常量。详见 §9「Platform Management 物理核验」一行。

如果只需要「新增一个查询能力」或「新增一个处理流程」，完全不需要改平台代码。
