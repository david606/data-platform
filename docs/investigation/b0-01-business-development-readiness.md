# B0-01 MTX Data Platform V2 业务开发就绪度快速审查

> 文档类型：调查记录（非权威，默认不加载），不构成 ADR，不冻结任何架构决策。
> 状态：Proposed（审查结论，待架构负责人确认）。本文件只做只读审查，未修改任何代码、测试、配置、CI 或数据库。
> 审查日期：2026-12-19
> 审查基线：分支 `feature/data-service-doris-reader`，HEAD `e7781ee4096a5f78e51955d34485be66f262e9ee`，工作区干净（S5-01 评估报告已按 S5-01A 提交归档）。
> 审查方式：Git 仓库静态阅读。**未编译、未运行测试、未启动任何容器、未连接 Doris、未执行 Dataset 或 Published Pointer 操作。**
> 审查范围：210 个 `src/main` Java 文件、165 个测试类、9 个服务模块、4 个共享模块、全部 Flyway 迁移、Compose 与 CI 配置、`docs/` 全部权威文档。
> 关联文档：[工程结构与 Maven 模块设计 V1.0](../development/01-engineering-structure.md)、[应用架构设计 V1.0](../architecture/02-application-architecture.md)、[ODS v2 订单查询业务接入指南](../integration/ods-v2-order-query-onboarding.md)、[S5-01 Doris E2E CI 可行性评估](s5-01-doris-e2e-ci-feasibility.md)。

---

## 1. 结论先行

**一句话结论：控制面骨架质量高、可复用；但「业务扩展面」目前是平台内部硬编码，不是业务开发接口。当前状态下程序员不能「直接」开始业务开发，需要一次有边界的「业务扩展使能」迭代。**

分层判断：

| 能力层 | 就绪度 | 依据 |
|---|---|---|
| 控制面（Write Intent / Manifest / Validation / Publication / Pointer） | **可复用** | 数据集无关，按 `datasetId` 参数化；CI 已真实跑通全链路 |
| 执行面（Claim / Runner / Executor SPI / Output Writer） | **可复用但有硬编码分派** | Executor SPI 是真扩展点；Output Writer 按 `output_type` 硬编码 if/else |
| 接入面（Ingestion） | **不可用于真实外部来源** | 只接受 `application/json`，无验签扩展点，路由绑定只能靠环境变量+重建容器 |
| 元数据面（Contract / Query Definition 注册） | **只有代码路径，无 API/配置路径** | 3 个 `@Configuration` 硬编码 bootstrap；契约控制器只读 |
| 查询面（Reader / Storage Profile） | **可扩展且失败关闭** | `PhysicalReaderRegistry` 双向强校验，新增 Reader 只需实现接口 + 配置 |
| 文档面（扩展指南） | **缺失** | 五类扩展场景零指南；现有文档与代码已有 4 处不一致 |

**P0 共 3 项**，全部集中在「业务扩展面」，没有一项是控制面设计缺陷。这意味着修复范围可控，不需要推倒重来。

---

## 2. 当前架构实际完成情况

### 2.1 已验证事实（可复现证据）

| 事实 | 证据 |
|---|---|
| Maven Reactor 15 个模块全部构建通过 | CI 步骤 `Verify reactor` = `./mvnw -B -ntp clean verify`，最近成功运行耗时 2m39s |
| 9 个服务可独立启动、注册 Nacos、优雅注销 | `ci.yml` 步骤 `Verify health, Nacos registration, and graceful deregistration` |
| 完整发布链路已在 CI 真实跑通 | `ci.yml` L699–905：Accepted Result → Write Intent → Manifest → Validation → Publish → Pointer → Data Service 查询 |
| Kafka 至少一次投递 + 重试持久化 + 进程重启恢复 | `ci.yml` 步骤 `Verify Task Control retry recovery after process restart` |
| Gateway 认证边界真实生效 | `ci.yml` L350–416：无凭证 401、`/internal/**` 404、`/actuator/env` 404 |
| Doris 真实读写链路存在但**零 CI 覆盖** | 14 个测试类由 `DORIS_IT_ENABLED` 门控；见 S5-01 报告 |
| 全部 165 个测试类分布 | contracts 13 / PM 40 / worker-runtime 41 / data-service 39 / task-control 17 / ingestion 6 / gateway 3 / identity 3 / pipeline 2 / scheduler 1 |

CI 总耗时 **10m42s**（[Run 50495799672](https://github.com/david606/data-platform/actions/runs/50495799672)）。

### 2.2 分层实现矩阵

| 分层 | 状态 | 说明 |
|---|---|---|
| Control Plane / Execution Plane 分离 | ✅ 已落实 | Platform Management 拥有发布权威；Worker Runtime 只持有 Claim 与本地结果 |
| MySQL 事务数据 | ✅ 已落实 | 每服务独立 Schema（`*_db`），独立 Flyway 目录，共 29 个迁移脚本 |
| Kafka 消息骨干 | ✅ 已落实 | Outbox/Inbox 模式，`acks=all` + `enable.idempotence=true` + `read_committed` |
| Nacos 服务发现 | ✅ 已落实 | 含认证，CI 验证未认证 403 |
| Doris OLAP | ⚠️ 部分 | 物理读写实现完整，但仅本地验证；无 CI；表 DDL 无自动化 |
| Redis | ❌ 未接入 | 全仓 0 处实现，仅文档提及 |
| XXL-JOB / 调度 | ❌ 未接入 | `scheduler` 只有 `Application.java`（1 个 main 类） |
| 数仓分层 ODS/DWD/DIM/DWS/ADS | ⚠️ 仅 ODS 雏形 | 只有 `ods_order_poc` 一张物理表，DWD/DIM/DWS/ADS 无任何实现 |
| 首期业务域（订单/支付/退款） | ⚠️ 仅订单最小投影 | `OdsOrderPocRow` 只有 `order_id` 一个业务字段；支付、退款无模型 |

### 2.3 代码规模分布（反映实际投入）

```
platform-management  65 main / 41 test   ← 控制面，投入最大
worker-runtime       37 main / 43 test   ← 执行面
data-service         36 main / 39 test   ← 查询面
task-control         18 main / 17 test
ingestion            10 main /  6 test
identity              6 main /  3 test
gateway               5 main /  4 test
pipeline              5 main /  2 test
scheduler             1 main /  1 test   ← 空壳
```

---

## 3. 9 个服务职责与边界

### 3.1 职责矩阵

| 服务 | 实际职责（代码证据） | 权威数据 | 对外接口 | 状态 |
|---|---|---|---|---|
| **gateway** | 6 条显式白名单路由；`CallerAuthenticationFilter` 调 Identity 换取可信 `callerId`；`GatewayErrorController` 统一 404/5xx | 无 | `/api/**`（唯一对外入口） | 完整 |
| **identity** | API Key 校验（配置加载，非数据库）；`InternalAuthenticationController` 供 Gateway 调用 | 凭证表（配置文件） | `POST /internal/auth/verify` | 最小可用；无用户/组织/角色 |
| **platform-management** | Write Intent、Manifest 注册、Validation、Publication、Published Pointer、Dataset Read Contract 注册、Doris 物理校验 | 发布控制全部状态 + 契约定义 | `/internal/write-intents`、`/internal/publications`、`/internal/datasets/{id}/read-contract`、`/published-version` | 完整 |
| **ingestion** | JSON 接入、原始 payload 留存、幂等登记、Outbox → Kafka | `ingestion_db` | `POST /internal/ingestion/events/{type}`、`GET .../raw-payload` | 完整但仅 JSON |
| **pipeline** | Pipeline Definition + 不可变 Version + 发布 | `pipeline_db` | `/internal/pipelines` CRUD | 完整 |
| **scheduler** | **无** | 无 | 无 | 空壳 |
| **task-control** | 消费 `ingestion.record.accepted` 建任务、执行请求 Outbox、消费执行结果、重试/DLT、Accepted Result 查询 | `task_control_db` | `/internal/tasks`、`/internal/tasks/{id}/attempts/{aid}/accepted-result` | 完整 |
| **worker-runtime** | Claim 领取、心跳续租、Executor 分派、输出写入（Local/Doris）、Outbox 提交结果 | `worker_runtime_db` + 输出卷/Doris | `/internal/executions/{taskId}/attempts/{attemptId}/results` | 完整 |
| **data-service** | 解析 Published Pointer、校验 Query Definition 与契约绑定、生成逻辑计划、路由 Reader、执行查询 | `data_service_db` | `POST /internal/datasets/{id}/queries/{qid}/versions/{v}/execute` | 完整 |

### 3.2 边界检查结果

| 检查项 | 结果 | 证据 |
|---|---|---|
| 跨服务 Maven 依赖 | ✅ **零违规** | 所有 `services/*/pom.xml` 只依赖 `platform-contracts`、`platform-common-core`、`platform-observability-starter` |
| 跨服务直连数据库 | ✅ **零违规** | 每服务独立 `*_DB_URL`；`application.yml` 中无他服务 Schema 引用 |
| 循环依赖 | ✅ 无 | 依赖图单向：contracts/common/observability → services |
| 共享 Repository | ✅ 无 | 仅 6 个 `*Repository`，全部属于各自服务 |
| 服务间通信 | ✅ 合规 | REST（`PlatformManagementBaseUrl`、`TASK_CONTROL_BASE_URL`、`TASK_CONTROL_PIPELINE_BASE_URL`）+ Kafka |
| JPA / MyBatis / Entity | ✅ 未引入 | 全仓 0 处 `@Entity`、`@Mapper`、`javax.persistence` |
| 数据库访问方式 | ⚠️ 单一但有约束 | 全部 `JdbcTemplate` + 手写 SQL，无 ORM；对新人门槛较高但一致 |

**结论：服务边界本身是健康的，没有出现职责混乱、循环依赖或跨库访问。这是本次审查最正面的发现。**

### 3.3 边界上的两处偏差

**偏差 A：Platform Management 缺少 `platform` 与 `resource` 包**

`docs/development/01-engineering-structure.md` L158 与 L302 要求 Platform Management 内保持 `platform` / `resource` / `metadata` 三个包边界。实际包结构为：

```
platformmanagement/
├── doris/          ← 技术适配
├── metadata/       ← 契约注册
├── publication/    ← 发布控制
├── taskcontrol/    ← 集成客户端
└── Application.java
```

`platform`（平台设置/租户）与 `resource`（数据源/连接配置）包不存在。文档承诺与代码不一致，属 P1（见 §7）。

**偏差 B：Scheduler 是空壳，但文档与 README 将其列为已建立的服务**

`services/scheduler/src/main/java/.../Application.java` 只有 19 行启动类，注释自陈「当前工程骨架只建立应用入口，不代表调度执行闭环已实现」。但 `README.md` L21 写「首期调度采用 XXL-JOB」，`docs/architecture/02-application-architecture.md` L35 将其列为 S07 逻辑服务。全仓 0 处 XXL-JOB 依赖。属 P1。

---

## 4. 五类业务扩展操作指南

> 本节全部结论来自实际代码阅读，每一步都标注真实文件路径与类名。**这些步骤目前在仓库中没有任何文档记录**——这正是 P0-3 的内容。

### 4.1 新增一个外部业务数据源

**现状判定：无受支持的扩展路径。** 原因有三，缺一不可。

**步骤（如果强行实施，实际需要做的全部动作）：**

1. **扩展事件类型枚举** — `services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/event/BusinessEventType.java`
   ```startLine:4:7:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/event/BusinessEventType.java
   public enum BusinessEventType {
       ORDER("ingestion.order.received"),
       PAYMENT("ingestion.payment.received"),
       REFUND("ingestion.refund.received");
   ```
   注意：新增枚举值**只影响 `ingestion_record.business_event_type` 列的存储**，不参与任何路由。

2. **新增 Gateway 路由** — `services/gateway/src/main/resources/application.yml` L24–85（`routes:` 块，现有 3 条 ingestion 路由在 L30/L37/L44）
   必须为每个事件类型写一条显式 `Path` + `RewritePath` 谓词（现有 3 条：ORDER / PAYMENT / REFUND）。设计上刻意不用路径变量，注释说明「新增事件族必须显式增加路由」。

3. **配置 Task Control 来源路由** — `services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionSourceRoutes.java`
   ```startLine:9:14:services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionSourceRoutes.java
   @ConfigurationProperties(prefix = "task-control.ingestion")
   public class IngestionSourceRoutes {
       private Map<String, Route> routes = new HashMap<>();

       public Map<String, Route> getRoutes() { return routes; }
       public void setRoutes(Map<String, Route> routes) { this.routes = routes == null ? new HashMap<>() : routes; }
   ```
   **关键发现：`task-control.ingestion.routes` 在任何 `application*.yml` 中都不存在。** 唯一的绑定方式是环境变量 + 重建容器。CI 的做法（`ci.yml` L433–437）：
   ```bash
   export TASKCONTROL_INGESTION_ROUTES_CIE2E_PIPELINEID="$pipeline_id"
   export TASKCONTROL_INGESTION_ROUTES_CIE2E_PIPELINEVERSION="$pipeline_version"
   export TASKCONTROL_INGESTION_ROUTES_CIE2E_TASKTYPE="PIPELINE_EXECUTION"
   docker compose up -d --force-recreate task-control
   ```
   而路由查找是**大小写敏感的精确 Map 查找**（`IngestionRecordAcceptedService.java` L116）：
   ```startLine:116:116:services/task-control/src/main/java/com/mtx/dataplatform/taskcontrol/ingestion/IngestionRecordAcceptedService.java
           IngestionSourceRoutes.Route route = routes.getRoutes().get(sourceId);
   ```
   `sourceId` 来自 `X-Source-Id` 请求头，必须与 Map key 逐字相等。**含 `.` 或 `-` 的 sourceId 无法可靠表达为环境变量 key**（Spring relaxed binding 会把 `.` 当分隔符），这是硬约束。

4. **先建 Pipeline 并发布版本** — `services/pipeline/src/main/java/com/mtx/dataplatform/pipeline/definition/PipelineDefinitionController.java`
   ```
   POST /internal/pipelines                      → 创建 definition
   POST /internal/pipelines/{id}/versions        → 创建不可变 version
   POST /internal/pipelines/{id}/versions/{v}/publish → 发布
   ```
   `IngestionRecordAcceptedService` 在事务前调用 `pipelineClient.requirePublished(pipelineId, pipelineVersion)`，未发布直接失败。

**阻塞点（P0-2）：**

| 阻塞 | 证据 | 影响 |
|---|---|---|
| 只接受 `application/json` | `IngestionEventService.java` L59–61：`if (!"application/json".equalsIgnoreCase(...)) throw new IllegalArgumentException("CONTENT_TYPE_UNSUPPORTED")` | 美团外卖回调是 `application/x-www-form-urlencoded`，**完全无法接入** |
| 无验签扩展点 | 全仓 0 处 `MD5` / `sig` / `signature` 验签实现 | 项目规划的首个真实来源无法完成「签名校验后接受」要求 |
| 路由绑定只能靠环境变量 + 重建容器 | 无 yml 配置；CI 用 `--force-recreate` | 新增来源需要运维动作，不是代码提交 |
| sourceId 大小写/字符集受限 | `getRoutes().get(sourceId)` 精确匹配；环境变量 key 不支持 `.` | 命名空间化的 sourceId 不可用 |

`docs/integration/meituan-waimai-ingestion.md` §7「第一轮工程验收」明确要求 form 接收、签名校验、`{"data":"ok"}` ACK —— **当前代码三项全部不具备**。这不是文档写错，而是该来源的接入从未开始。

### 4.2 新增一种业务数据类型

**分两种情形，路径完全不同：**

**情形 A：仅新增事件分类，不新增物理列**

1. `BusinessEventType` 增加枚举值（§4.1 步骤 1）
2. Gateway 增加路由（§4.1 步骤 2）

⚠️ **但下游完全不消费 `business_event_type`**。全仓检索确认：该字段只在 `ingestion_record` 的 INSERT 与幂等查询中使用，Task Control 的路由只看 `sourceId`。因此「新增业务数据类型」在现有设计中**不会产生任何下游行为差异**——必须同时新增 sourceId 路由才能区分。

**情形 B：新增物理行契约（需要新表 / 新列）**

参照 ODS Order 的完整实现，需新增：

1. `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/poc/OdsXxxPocRow.java`
   - 实现 `SCHEMA_DESCRIPTOR` 常量（字段名|类型|约束，逐行拼接）
   - 实现 `canonicalBytes()`（长度前缀 + 固定字段顺序，避免分隔符碰撞）
   - 实现 `schemaDigest()` / `contentDigest()`（`OdsOrderPocRow` 是可直接照抄的模板）
2. `platform-contracts/.../OdsXxxPocReadModel.java`（契约 + Query Definition）
3. Doris DDL（参照 `deploy/compose/doris/ods_order_poc.sql`）
4. Worker 输出类型 + Writer 分派（见下方阻塞）
5. PM 校验规则（若列结构不同于 `poc_events` / `ods_order_poc`）

**阻塞点（P0-1 的一部分）：Worker 输出类型分派是硬编码 if/else，不是注册表**

`services/worker-runtime/src/main/java/com/mtx/dataplatform/workerruntime/execution/DorisWorkerOutputWriterAdapter.java`：

```startLine:251:264:services/worker-runtime/src/main/java/com/mtx/dataplatform/workerruntime/execution/DorisWorkerOutputWriterAdapter.java
    private OdsOrderPocRow parseOdsOrder(
            String taskId, String attemptId, long fencingToken, long claimGeneration, String outputContent) {
        final JsonNode root;
        try {
            root = mapper.readTree(outputContent);
        } catch (IOException exception) {
            return null;
        }
        if (root == null || !root.isObject() || !root.has("output_type")) {
            return null; // 无版本标识的既有 POC 输出继续走兼容路径。
        }
        if (!OdsOrderPocRow.OUTPUT_TYPE.equals(text(root, "output_type"))) {
            throw new IllegalArgumentException("UNSUPPORTED_WORKER_OUTPUT_TYPE");
        }
```

新增第二种 `output_type` **必须修改这个类**，没有 SPI、没有注册表。对比之下 `WorkerExecutorRegistry` 和 `PhysicalReaderRegistry` 都是真正的注册表式扩展点 —— 这种不一致会让新人误以为「加个类就行」。

### 4.3 新增一个数据处理流程

**这是当前最干净的扩展点。**

**步骤：**

1. **实现 `WorkerExecutor`** — 参照 `services/worker-runtime/src/main/java/com/mtx/dataplatform/workerruntime/execution/executor/OrderWorkerExecutor.java`

```startLine:10:15:services/worker-runtime/src/main/java/com/mtx/dataplatform/workerruntime/execution/executor/WorkerExecutor.java
public interface WorkerExecutor {

    /** Exact task type this implementation can execute. */
    String taskType();

    /** Executes only after the Runner has resolved and verified all declared inputs. */
    WorkerExecutionResult execute(WorkerExecutionContext context);
}
```

2. **注册为 `@Component`** — `WorkerExecutorRegistry` 通过 Spring 注入 `List<WorkerExecutor>` 自动建索引，无需改 Registry。

3. **遵守三条硬约束**（`WorkerExecutorRegistry.java` L24–33）：
   - `taskType()` 必须匹配 `[A-Z][A-Z0-9_]{0,63}`
   - 重复 taskType 直接导致**应用启动失败**（`DUPLICATE_WORKER_EXECUTOR_TASK_TYPE`）
   - 未知 taskType 在运行期抛 `UnsupportedTaskTypeException`

4. **配置 route 的 taskType 与之匹配**（§4.1 步骤 3 的 `TASKTYPE`）

**⚠️ 隐蔽陷阱（P1）：现有两个 Executor 共用同一个 taskType，且互斥条件不对称**

| Executor | 条件 | taskType |
|---|---|---|
| `MockWorkerExecutor` | `worker-runtime.executor.mock.enabled=true` | `PIPELINE_EXECUTION` |
| `OrderWorkerExecutor` | `worker-runtime.executor.mock.enabled=false`（`matchIfMissing=true`） | `PIPELINE_EXECUTION` |

两者互斥靠一个布尔开关。**如果新 Executor 也用 `PIPELINE_EXECUTION`，在 mock 开启时三个 Bean 中两个同 taskType → 启动失败**；而报错信息是 `DUPLICATE_WORKER_EXECUTOR_TASK_TYPE:PIPELINE_EXECUTION`，不提示是哪个配置导致的。新人极易踩坑，且没有文档说明。

### 4.4 新增一个数据集

**现状判定：无 API、无配置路径，只有「复制平台内部硬编码类」一条路。** 这是 P0-1 的核心。

**实际必须做的 5 步：**

1. **定义契约** — `platform-contracts/.../poc/OdsXxxPocReadModel.java`
   参照 `OdsOrderV2PocReadModel.datasetReadContract()`：构造 `DatasetReadContract` → 用 `DatasetReadContractDigestCalculator` 计算 digest → 回填 `DatasetReadContractIdentity`。

2. **在 Platform Management 注册并发布** — 新建 `@Configuration` + `ApplicationRunner`
   参照 `services/platform-management/.../metadata/OdsOrderV2PocDatasetReadModelBootstrapConfiguration.java`：
   ```java
   var contract = OdsOrderV2PocReadModel.datasetReadContract();
   var registration = registry.registerDraft(contract);
   var published = registry.publish(contract.identity());
   ```
   生效条件：`platform.poc.bootstrap.enabled=true`。

3. **在 Data Service 注册并发布 Query Definition** — 新建 `@Configuration` + `ApplicationRunner`
   参照 `services/data-service/.../queryregistry/OdsOrderV2PocQueryDefinitionBootstrapConfiguration.java`：
   ```java
   var registration = registry.register(definition);
   registry.transitionLifecycle(datasetId, queryId, queryVersion, PUBLISHED, stateRevision);
   ```

4. **在 Data Service 声明 storage profile** — `platform.data-service.storage-profiles` 增加一项 `{storageEngine, storageProfileId}`

5. **重新部署 Platform Management + Data Service**

**证据：契约注册没有写入接口。** `services/platform-management/.../metadata/DatasetReadContractController.java` 只有：

```startLine:30:30:services/platform-management/src/main/java/com/mtx/dataplatform/platformmanagement/metadata/DatasetReadContractController.java
    @GetMapping("/{datasetId}/read-contract")
```

Data Service 的 `QueryDefinitionRegistryRepository` 也没有任何 `@RestController` 包装。**两处注册只能通过 Java 代码 + 重启完成。**

**一个必须继承的既有知识（有价值，应写入指南）：**

`OdsOrderV2PocReadModel` 的类注释记录了一条硬约束 —— 修改 `queryCapabilities.filterOperators` 会改变 Contract Digest，而 `dataset_version` 已 pin 旧 digest，`QueryExecutionService` 要求快照身份与 Query 绑定严格相等（`QueryDefinitionContractValidator.java` L18）。因此**不能原地升级契约，必须新建独立 datasetId**。这条知识如果丢失，新人一定会犯「给旧数据集加个过滤算子」的错，导致已发布数据不可读。

**次生问题（P2）：新数据集没有发布编排工具**

`services/platform-management/.../publication/poc/OdsPublicationOrchestrator.java` L66 硬编码：
```java
if (!OdsPublicationOrchestrationIds.ODS_DATASET_ID.equals(writeIntent.datasetId())) {
```
`OdsPublicationOrchestrationIds.ODS_DATASET_ID` = `dataset.poc.ods-orders`（v1）。因此 `deploy/poc/ods-publication-orchestrate.sh` **只能发布 ODS v1**，新数据集必须手写 REST 调用序列。

但底层控制面是数据集无关的：`WriteIntentService` 全程使用 `command.datasetId()`（L91/116/138/161/208/396），CI 已用原始 REST 为 `dataset.poc.orders` 跑通全链路。**所以「复用现有能力发布新数据集」是可行的，只是没有脚本封装。**

### 4.5 新增一个数据查询能力

**这是第二个干净的扩展点。**

**步骤：**

1. **扩展 Query Definition** — `platform-contracts/.../QueryDefinition.java` 的 `parameters` / `filterTemplates` / `sortTemplates` / `pagePolicy` / `executionLimits`
2. **扩展契约的 filterOperators** — `QueryCapability.FieldCapability(projectable, sortable, filterOperators)`；⚠️ 会改变 digest，须新建数据集（见 §4.4）
3. **实现 `RoutedPhysicalReader`** — 参照 `services/data-service/.../queryexecution/reader/DorisOdsOrderPhysicalReader.java`，实现 `storageEngine()` / `storageProfileId()` / `read(plan, deadline, cancellation)`
4. **配置 `platform.data-service.storage-profiles`** 与 Reader 严格对应

**关键约束（设计良好，应保留）：`PhysicalReaderRegistry` 是双向强校验**

```startLine:37:52:services/data-service/src/main/java/com/mtx/dataplatform/dataservice/queryexecution/reader/PhysicalReaderRegistry.java
        for (RoutedPhysicalReader reader : configuredReaders) {
            Objects.requireNonNull(reader, "configured reader");
            Route route = new Route(reader.storageEngine(), reader.storageProfileId());
            if (!allowedRoutes.containsKey(route)) {
                throw new IllegalStateException("PhysicalReader is registered for an undeclared Storage Profile " + route);
            }
            if (registered.putIfAbsent(route, reader) != null) {
                throw new IllegalStateException("More than one PhysicalReader is registered for " + route);
            }
        }

        for (Route route : allowedRoutes.keySet()) {
            if (!registered.containsKey(route)) {
                throw new IllegalStateException("No PhysicalReader is registered for configured Storage Profile " + route);
            }
```

配了 profile 没 Reader → 启动失败；有 Reader 没配 profile → 启动失败；重复 → 启动失败。**这是全仓最好的失败关闭设计，新人第一次配置就会遇到，需要文档明确说明。**

**Gateway 侧无需改动** —— `dataset-query-execute` 路由已用通配：
```yaml
- Path=/api/datasets/*/queries/*/versions/*/execute
```
新数据集/查询/版本自动可达。这是正确设计。

**查询执行链路的职责划分（新人需理解的最小模型）：**

```
QueryExecutionController  →  QueryExecutionService（固定快照 → 解析定义 → 校验 → 计划 → 派发）
                                   ├─ PublishedDatasetReadResolutionService（HTTP 调 PM）
                                   ├─ QueryDefinitionResolver（查 data_service_db）
                                   ├─ QueryRequestValidator（参数/模板/分页校验）
                                   ├─ QueryPlanner（契约绑定校验 + 物理成员）
                                   └─ PhysicalReaderRegistry → RoutedPhysicalReader
```

---

## 5. 工程规范检查结果

### 5.1 检查矩阵

| 规范项 | 结论 | 证据 | 级别 |
|---|---|---|---|
| Java 包结构 | ✅ 一致 | 按 `<service>/<domain>/` 分区，无 `util`/`common` 垃圾桶 | — |
| 模块组织 | ✅ 一致 | 9 服务 + 4 共享模块，无跨服务依赖 | — |
| API / DTO | ⚠️ 混合 | Controller 内嵌 `record` 请求/响应（`CreateTaskRequest`、`QueryRequest`），无独立 DTO 层 | P2 |
| Entity | ✅ 不存在 | 无 ORM，无 `@Entity` | — |
| Repository | ⚠️ 不一致 | 6 个 `*Repository` 中，4 个是类、2 个是接口语义（`OutputManifestResolver` 才是接口）；多数服务直接用 `JdbcTemplate` 不进 Repository | P1 |
| Service | ✅ 一致 | `@Service` + 构造函数注入 | — |
| **统一异常与错误码** | ❌ **未统一** | 见 §5.2 | **P1** |
| 参数校验 | ⚠️ 手写 | 0 处 `jakarta.validation`，全部 `if + throw new IllegalArgumentException("CODE")` | P1 |
| 日志 | ✅ 一致 | 17 个类用 `LoggerFactory.getLogger`，无 `System.out`（CLI 除外） | — |
| Trace | ⚠️ 仅 Correlation ID | `CorrelationIdFilter` 写 MDC + 响应头；**无 metrics、无 tracing** | P1 |
| 事务边界 | ⚠️ 两种风格 | 26 个类使用 `TransactionTemplate`，仅 `ExecutionRequestRegistrationService` 用 `@Transactional`（2 处） | P2 |
| 幂等与重试 | ✅ 设计完整 | 幂等键 + `FOR UPDATE` + Outbox lease + `attempt_count` + DLT | — |
| 配置管理 | ⚠️ 覆盖不均 | 见 §5.3 | P1 |
| 单元/集成测试 | ✅ 覆盖充分 | 165 个测试类，64 个 `*IntegrationTest` | — |
| 测试可运行性 | ❌ 门槛高 | 非 Doris IT 需真实 MySQL + Kafka，无自动跳过、无文档 | P1 |
| 中文注释 | ❌ 不一致 | 见 §6 | P1 |

### 5.2 统一异常与错误码：共享契约存在但零使用

`platform-contracts` 定义了跨服务错误契约：

```startLine:11:11:platform-contracts/src/main/java/com/mtx/dataplatform/contracts/ApiError.java
public record ApiError(String code, String message, String correlationId) {
```

**全仓 `src/main` 中 `contracts.ApiError` 的使用次数为 0。** 实际有 12 个服务各自定义了本地 `ApiError`：

| 形态 | 数量 | 位置示例 |
|---|---|---|
| `record ApiError(String code, String message)` | 11 | `QueryExecutionController`、`WriteIntentController`、`ManifestRegistrationController`… |
| `record ApiError(String code)` | 1 | `IngestionExceptionHandler.java` L21 |
| Spring `ProblemDetail` | 1 | `ExecutionResultExceptionHandler.java` |
| 直接返回 `Map<String,String>` | 1 | `GatewayErrorController.java` L51–73 |后果：
1. **`correlationId` 从不进入错误响应** —— 跨服务故障排查时无法从错误体串联日志，尽管 MDC 里已有该值。
2. **错误码无集中登记表** —— 全部是字符串字面量（`"QUERY_EXECUTION_TIMEOUT"`、`"INVALID_LIFECYCLE_TRANSITION"`、`"ROUTE_NOT_FOUND"`…），新人无法枚举，也无法判断复用还是新建。
3. **同一语义四种响应体形状** —— 业务方对接需要按服务分别适配。

`IngestionExceptionHandler` 是最典型的反例：它自己定义了单字段 `ApiError`，与共享契约签名都不同：

```startLine:10:21:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/event/IngestionExceptionHandler.java
    @ExceptionHandler(IngestionConflictException.class)
    public ResponseEntity<ApiError> conflict(IngestionConflictException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError(exception.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> badRequest(IllegalArgumentException exception) {
        String code = exception.getMessage() == null ? "INGESTION_REQUEST_INVALID" : exception.getMessage();
        return ResponseEntity.badRequest().body(new ApiError(code));
    }

    public record ApiError(String code) {}
```

**用异常 message 当错误码** —— 这会让任何 message 文案修改变成对外契约破坏。

### 5.3 配置管理：Profile 覆盖严重不均

| 服务 | `application.yml` | `-local` | `-dev` | `-test` | `-prod` |
|---|---|---|---|---|---|
| platform-management | ✅ | ✅ | ✅ | ✅ | ✅ |
| worker-runtime | ✅ | ✅ | ✅ | ✅ | ✅ |
| data-service | ✅ | ✅ | ❌ | ✅(test) | ❌ |
| gateway / identity / ingestion / pipeline / scheduler / task-control | ✅ | ❌ | ❌ | ❌ | ❌ |

`deploy/environments/.env.{dev,test,prod}.example` 全部只含 `DORIS_*` 变量，暗示「环境差异只有 Doris」，与实际不符（其他服务也有 DB/Kafka 差异）。

### 5.4 测试可运行性：新人第一道墙

- 165 个测试类中 64 个是 `*IntegrationTest`
- 非 Doris 的 IT 直接 `@SpringBootTest` + `@ActiveProfiles("test")`，默认连 `127.0.0.1:3306` 和 Kafka
- **无 `@EnabledIf`、无 `assumeTrue`、无 Testcontainers、无 H2**
- `pom.xml` 中 0 处 `surefire` / `failsafe` 配置，因此 `./mvnw verify` 会在没有 MySQL/Kafka 的机器上**直接失败**，而不是跳过

只有 Doris 相关 IT 有 `DORIS_IT_ENABLED` 门控。这个不一致会让新人误判「测试坏了」而不是「缺基础设施」。

### 5.5 重复代码：Doris 配置三份复制

`DorisProperties.java`、`DorisJdbcUrls.java`、`DorisDataSourceConfiguration.java` 在 platform-management、worker-runtime、data-service 各有一份。`diff` 结果显示三份 `DorisProperties` **仅类注释不同，逻辑完全一致**。

这是「服务边界优先于 DRY」的合理取舍（避免把 Doris 适配放进共享模块），但缺少一条注释说明这是**有意复制**，新人很可能误以为是遗漏并尝试合并。

---

## 6. 中文注释规范检查

### 6.1 量化结果

| 指标 | 数值 |
|---|---|
| `src/main` Java 文件总数 | **210** |
| 完全无中文（无 CJK 字符）的文件 | **55（26%）** |
| 无任何 Javadoc 的文件 | 8 |
| 使用 `<pre>` 中文块注释的文件 | 65（集中于 gateway 5/5、identity 6/6、PM 32/65） |

### 6.2 分布极不均衡

| 模块 | 中文覆盖 | 风格 |
|---|---|---|
| gateway | 5/5 ✅ | 统一 `<pre>` + 「用途：」+ 编号约束 |
| identity | 6/6 ✅ | 同上 |
| platform-management | 33/65 | 混合：publication 包规范，poc 包 5 个类无注释 |
| worker-runtime | 28/37 | 混合：Doris/Writer 有中文，executor/executionrequest 大量英文 |
| data-service | 34/36 | 混合：Doris/查询有中文，`QueryRequestValidator`/`QueryDefinitionCodec` 英文 |
| task-control | 9/18 | 混合 |
| **ingestion** | **0/10** ❌ | **全英文** |
| platform-contracts | 11/24 ⚠️ | 混合：POC 契约类有中文，通用契约类（`QueryDefinition`、`DatasetReadContract`、`FieldDefinition` 等）全英文 |
| scheduler | 1/1 ✅ | — |

**ingestion 是唯一一个完全没有中文注释的服务**，而它恰好是「新增外部业务数据源」时新人第一个要读的服务。示例：

```startLine:24:29:services/ingestion/src/main/java/com/mtx/dataplatform/ingestion/event/IngestionEventService.java
/**
 * Owns the intake transaction: immutable raw evidence and its Kafka publication intent
 * are committed together. Kafka is never called from this request transaction.
 */
```

这段英文注释信息量很高（说明了 Outbox 模式的核心约束），但对中文团队来说与 `AGENTS.md` 要求的「必要、准确、有价值的中文注释」不符。

### 6.3 结论

注释**质量**总体高（讲「为什么」而非「做什么」，如 `OdsOrderV2PocReadModel` 的 digest 变更说明、`WorkerExecutionRunner` 的 Claim 生命周期说明），但**语言与覆盖率不一致**。这是 P1：不影响正确性，但直接影响新人的阅读成本，且违反项目自定的注释规范。

---

## 7. 程序员上手所需资料

### 7.1 现有资料盘点

| 资料 | 存在 | 对「第一个业务功能」的帮助 |
|---|---|---|
| `README.md`（43 行） | ✅ | 只讲架构方向与 POC 边界，无操作步骤 |
| `AGENTS.md` | ✅ | 协作规则，非开发指南 |
| `docs/README.md` | ✅ | 文档索引，治理规则 |
| `docs/development/01-engineering-structure.md`（310 行） | ✅ | 模块边界权威；但 §3 承诺的 `scripts/`、`docs/governance/`、`docs/records/` **均不存在** |
| `docs/development/02-engineering-skeleton.md`（223 行） | ⚠️ | 记录 08-02 阶段状态，已被后续 60+ 提交超越（仍写「Gateway 尚未配置真实路由和认证策略」） |
| `docs/architecture/02`–`11` | ✅ | 设计权威，但多为 Proposed，且不含操作步骤 |
| `docs/integration/ods-v2-order-query-onboarding.md`（451 行） | ✅ | **唯一一份面向使用者的操作文档**，质量高 |
| `docs/integration/meituan-waimai-ingestion.md`（114 行） | ✅ | 真实来源接入契约，但对应能力未实现 |
| 服务级 README | ❌ | 9 个服务全部没有 |
| 「如何新增 X」指南 | ❌ | 5 类扩展场景全部没有 |
| 本地开发快速启动 | ❌ | 无 |
| 测试运行说明（需哪些基础设施） | ❌ | 无 |
| 错误码清单 | ❌ | 无 |

### 7.2 新人实际会卡在哪里（按发生顺序）

| # | 卡点 | 后果 |
|---|---|---|
| 1 | 不知道跑测试需要先起 MySQL + Kafka | `./mvnw verify` 失败，误判环境损坏 |
| 2 | 不知道 `PLATFORM_POC_BOOTSTRAP_ENABLED` 才能注册契约/查询 | 服务起来了但查询返回 `DATASET_NOT_PUBLISHED` |
| 3 | 不知道 `storage-profiles` 与 Reader 必须双向对应 | 启动失败，错误信息不含修复指引 |
| 4 | 不知道 `task-control.ingestion.routes` 只能靠环境变量 | 事件进来了但 `INGESTION_SOURCE_ROUTE_NOT_CONFIGURED` |
| 5 | 不知道两个 Executor 共用 `PIPELINE_EXECUTION` | 加 Executor 后启动失败，错误不指向配置 |
| 6 | 不知道改 filterOperators 会改 digest | 原地升级契约导致已发布数据不可读 |
| 7 | 不知道错误响应用哪种形状 | 新 API 又造一种 |

### 7.3 最需要补充的内容（按优先级）

1. **《业务扩展开发指南》**（一份文档，覆盖 §4 五类场景，含 §7.2 全部 7 个卡点）
2. **《本地开发环境与测试运行》**（哪些测试需要什么基础设施；如何只跑单测）
3. **《错误码与错误响应规范》**（统一 `ApiError` 用法 + 错误码登记表）
4. **参考实现切片**（§8 的 POC，作为可复制的模板）
5. **服务级 README**（每个服务的职责、端口、依赖、配置项、关键类）
6. **修正文档与代码的 4 处不一致**（§3.3、§5.3、§7.1、scheduler/Redis/XXL-JOB）

---

## 8. 最小真实业务 POC 建议

### 8.1 目标

不是再验证一次平台能力，而是**证明一个不了解平台内部的程序员，能按指南在 1–2 天内交付一个真实业务切片**。

### 8.2 建议 POC：支付观察数据集 `dataset.poc.ods-payments`

**为什么选这个：**

- 业务必要性有权威依据 —— `docs/integration/meituan-waimai-ingestion.md` §5.8 明确要求「订单、支付观察、支付流水、退款、退款状态分别建模」
- 不扩大业务范围 —— 支付是首期三个业务域之一，且是「观察」而非「流水」，符合文档对美团无交易号场景的约束
- 复用全部现有基础设施 —— 不引入任何新技术组件
- **刻意绕开 ingestion 的 form/验签缺口** —— 该缺口（P0-2）单独立项，不混入本 POC

**范围（严格限定）：**

| 维度 | 内容 |
|---|---|
| 数据来源 | 复用现有 `POST /internal/ingestion/events/PAYMENT` JSON 路径（不需要 form 支持） |
| 物理表 | 新增 `data_platform_poc.ods_payment_poc`，结构对齐 `ods_order_poc`（4 段 Claim 身份 + 业务列） |
| 业务字段 | `order_id`、`pay_type`、`amount`、`currency`、`input_ref`、`input_version`、`input_content_type`、`raw_payload_sha256` |
| 新 Executor | `PaymentObservationExecutor`，`taskType = "PAYMENT_OBSERVATION"`（**刻意不用 `PIPELINE_EXECUTION`**，避开 §4.3 陷阱） |
| 新数据集 | `dataset.poc.ods-payments`，独立 `contractId = poc.ods-payment` |
| 新查询 | `ods-payments.search`，能力与 v2 一致：`order_id` 可投影 + `EQUALS` 过滤 |
| 不包含 | 支付流水、退款、对账、调度、性能、Doris 多表 |

**必须触碰的文件（预计 9 个新增 + 3 个修改）：**

| 类型 | 路径 |
|---|---|
| 新增 | `platform-contracts/.../poc/OdsPaymentPocRow.java` |
| 新增 | `platform-contracts/.../poc/OdsPaymentPocReadModel.java` |
| 新增 | `services/worker-runtime/.../executor/PaymentObservationExecutor.java` |
| 新增 | `services/worker-runtime/.../output/DorisOdsPaymentWriter.java` |
| 新增 | `services/platform-management/.../metadata/OdsPaymentPocDatasetReadModelBootstrapConfiguration.java` |
| 新增 | `services/data-service/.../queryregistry/OdsPaymentPocQueryDefinitionBootstrapConfiguration.java` |
| 新增 | `services/data-service/.../reader/DorisOdsPaymentPhysicalReader.java` |
| 新增 | `deploy/compose/doris/ods_payment_poc.sql` |
| 新增 | 对应测试类（Row / ReadModel / Writer / Reader / Verifier） |
| **修改** | `services/worker-runtime/.../execution/DorisWorkerOutputWriterAdapter.java` ← **唯一的平台代码改动** |
| 修改 | `services/platform-management/.../publication/manifest/DorisPhysicalLocators.java`（新增表名常量） |
| 修改 | `services/data-service/src/main/resources/application-local.yml`（新增 storage profile） |

**这个 POC 会暴露的关键事实：**

`DorisWorkerOutputWriterAdapter` 必须改。这不是 POC 设计缺陷，而是**当前扩展面的真实形状** —— 该 POC 的第一项工作就是把这个 if/else 分派改成注册表式（参照同服务内 `WorkerExecutorRegistry` 的写法，约 30 行）。改完之后，「新增数据类型」才有可复制的模板。

**验收标准（全部可自动断言）：**

1. PAYMENT 事件经 Ingestion → Kafka → Task Control → Worker 后，`ods_payment_poc` 出现恰好 1 行
2. 相同 Claim 身份重试不产生第二行；不同内容被拒绝（`OutputConflictException`）
3. 经 Gateway `POST /api/datasets/dataset.poc.ods-payments/queries/ods-payments.search/versions/v1/execute` 返回该订单行
4. 不带 `X-Api-Key` 返回 401
5. `dataset.poc.ods-orders` 的 Published Pointer **完全未变**（隔离性证明）
6. 全链路可在 CI 的 `LOCAL_FILE` profile 下跑通（不依赖 Doris）

### 8.3 POC 成功后应固化的产出

- 《业务扩展开发指南》以本 POC 为唯一模板
- 错误码登记表（本 POC 新增的错误码入表）
- 统一 `ApiError` 用法示例

---

## 9. P0 / P1 / P2 问题清单

### P0 — 不解决就无法安全、正确地开展业务开发

| # | 问题 | 证据 | 为什么是 P0 | 最小修复 |
|---|---|---|---|---|
| **P0-1** | 新增数据集/查询能力**只能靠复制平台内部硬编码类**，无 API、无配置、无模板 | `DatasetReadContractController` 仅 `@GetMapping`；3 个 `*BootstrapConfiguration` 硬编码 `PocReadModel.datasetReadContract()`；`QueryDefinitionRegistryRepository` 无 Controller | 不是「成本高」，而是**没有受支持的路径**。任何业务数据集都必须由懂平台内部的人写 Java 并重启 2 个服务，且极易破坏 digest/pointer 不变量 | 短期：写《扩展指南》+ 参考实现；中期：为契约与 Query Definition 增加内部注册 API |
| **P0-2** | 新增外部业务数据源**无可用路径**：仅 JSON、无验签扩展点、路由靠环境变量+重建容器、sourceId 字符集受限 | `IngestionEventService` L59 拒绝非 JSON；全仓 0 处验签；`task-control.ingestion.routes` 不在任何 yml；`getRoutes().get(sourceId)` 精确匹配 | 项目自己规划的首个真实来源（美团，form + MD5 签名）**三项要求全部不具备**。业务开发第一步就断 | 短期：把 routes 落到 yml；中期：引入 `ContentTypeDecoder` 与 `SignatureVerifier` SPI |
| **P0-3** | 五类扩展场景**零文档**，新人必须反推 210 个平台内部类 | §4 全部结论无对应文档；§7.2 列出 7 个必踩卡点 | 与目标「让程序员直接基于骨架开发」直接冲突。即使 P0-1/P0-2 修好，没有指南仍然做不到 | 交付 §7.3 第 1–4 项 |

### P1 — 可以开始开发，但明显增加成本或维护风险

| # | 问题 | 证据 | 影响 |
|---|---|---|---|
| P1-1 | 共享 `contracts.ApiError` **零使用**，12 处本地定义 + 1 处 `ProblemDetail` + 1 处 `Map`；`correlationId` 从不进入错误响应 | §5.2 | 错误契约分裂；跨服务排障丢失关联 ID |
| P1-2 | 错误码全是字符串字面量，无登记表；`IngestionExceptionHandler` 用异常 message 当错误码 | L11–22 | 文案改动即破坏对外契约 |
| P1-3 | 0 处 `jakarta.validation`，全部手写校验 | §5.1 | 一致但无标准；新人不知该用哪种 |
| P1-4 | 中文注释覆盖 74%（55/210 无中文）；**ingestion 全英文（0/10）**，contracts 通用契约类全英文 | §6 | 违反 `AGENTS.md` 注释要求；新人阅读成本高 |
| P1-5 | 非 Doris 的 64 个 `*IntegrationTest` 无自动跳过，需真实 MySQL + Kafka；无 surefire 配置 | §5.4 | `./mvnw verify` 在干净机器直接失败 |
| P1-6 | `task-control.ingestion.routes` 只能靠环境变量；含 `.`/`-` 的 sourceId 无法表达 | §4.1 | 新增来源需运维介入 |
| P1-7 | 两个 Executor 共用 `PIPELINE_EXECUTION`，互斥靠单一布尔；重复 taskType 启动失败信息不指向配置 | §4.3 | 加 Executor 极易踩坑 |
| P1-8 | `DorisWorkerOutputWriterAdapter` 按 `output_type` 硬编码 if/else，与同服务内注册表式设计不一致 | L257–271 | 新人误判「加个类就行」 |
| P1-9 | Platform Management 缺 `platform` / `resource` 包；scheduler 空壳；Redis、XXL-JOB 零实现，但文档/README 列为基线 | §3.3 | 文档与代码不一致，误导技术选型判断 |
| P1-10 | Profile 覆盖严重不均：仅 2 个服务有 4 套 profile | §5.3 | 环境差异无处表达 |
| P1-11 | 无 metrics、无 tracing，仅 Correlation ID | §5.1 | 生产可观测性不足；业务开发时无性能基线 |
| P1-12 | `docs/development/02` 记录的是 08-02 阶段状态，已被 60+ 提交超越 | L47–57 | 新人读到过期边界描述 |

### P2 — 后续迭代完善即可

| # | 问题 | 证据 |
|---|---|---|
| P2-1 | 2 处通配符 import | `PipelineDefinitionController` L4、`TaskExecutionController` L7 |
| P2-2 | PM 迁移编号跳号（无 V3/V4） | `db/migration/` 有 V1/V2/V5–V14 |
| P2-3 | `integration-tests` 模块只有 `pom.xml`，无 `src/` | 文档 §7 要求它承载跨服务 IT |
| P2-4 | `scripts/`、`docs/governance/`、`docs/records/` 目录不存在但文档承诺 | `docs/development/01` §3 |
| P2-5 | `OdsPublicationOrchestrator` 硬编码 ODS v1 datasetId，无法发布新数据集 | L66、L337 |
| P2-6 | 5 个 PM `poc` 包类无 Javadoc | `OdsPublication{OrchestrationException,StepRecord,FailureType,OrchestrationRequest,OrchestrationResult}` |
| P2-7 | 事务风格两种（26 个类用 `TransactionTemplate` + 1 个类用 `@Transactional`） | §5.1 |
| P2-8 | DTO 内嵌 Controller，无独立 DTO 层 | `CreateTaskRequest`、`QueryRequest` |
| P2-9 | Doris 配置三份复制，无「有意复制」注释 | §5.5 |
| P2-10 | `DorisWorkerOutputWriter` / `DorisOdsOrderWriter` 的 SQL 直接拼表名，无法配置表名 | L30、L40 |

### 分级说明

**没有把以下内容升为 P0**（按任务要求避免架构偏好升级）：
- 无 DDD / 无独立 DTO 层 / 无 ORM —— 均为合理技术选择
- 通配符 import、跳号迁移、命名风格 —— 纯风格
- 缺少 metrics/tracing —— 属运维能力，不阻塞业务开发正确性
- Redis / XXL-JOB 未实现 —— 属「未开始」而非「做错了」

---

## 10. 最终结论

### 10.1 是否可以让程序员开始业务开发？

**不能「直接」开始；需要在 1 个短迭代内补齐使能条件后即可开始。**

分项回答：

| 问题 | 回答 |
|---|---|
| 服务边界是否清晰、可信赖？ | **是。** 零跨服务依赖、零跨库访问、零循环依赖。这是最扎实的部分 |
| 控制面是否可以放心复用？ | **是。** 数据集无关、CI 已验证、失败关闭设计到位 |
| 能否新增一个查询能力？ | **能。** Reader 注册表 + storage profile 是干净的扩展点 |
| 能否新增一个处理流程？ | **能，但有两个陷阱**（P1-7 共用 taskType、P1-8 硬编码分派） |
| 能否新增一个数据集？ | **不能按受支持路径做**（P0-1） |
| 能否接入一个真实外部来源？ | **不能**（P0-2） |
| 新人能否独立完成第一个业务功能？ | **不能**（P0-3） |

### 10.2 建议的下一步（不建议现在实施，等架构负责人确认）

按投入产出排序，全部为**有边界的小改动**，不需要架构调整：

| 优先级 | 动作 | 预估规模 |
|---|---|---|
| 1 | 写《业务扩展开发指南》，覆盖 §4 五类场景 + §7.2 七个卡点 | 1 份文档 |
| 2 | 实施 §8 POC（含 `DorisWorkerOutputWriterAdapter` 分派改造），作为唯一模板 | 9 新增 + 3 修改 |
| 3 | 把 `task-control.ingestion.routes` 落到 `application.yml`，消除环境变量依赖 | 1 个配置 + 1 个默认值 |
| 4 | 统一 `ApiError`：删 12 处本地定义，统一用 `contracts.ApiError` 并填充 `correlationId` | 12 个文件 + Gateway |
| 5 | 建立错误码登记表（文档 + 常量类） | 1 文档 + 1 类 |
| 6 | 给 64 个非 Doris IT 加门控（`IT_ENABLED` 或 `@Tag` + surefire exclude） | 64 个文件（机械改动） |
| 7 | 补 ingestion 与 contracts 通用契约类的中文注释 | 约 23 个文件 |
| 8 | 修正 4 处文档与代码不一致（scheduler/Redis/XXL-JOB/scripts） | 3 份文档 |

第 1–3 项完成后即可宣布「可开始业务开发」。第 4–8 项可在业务开发并行推进。

### 10.3 不建议现在做的事

| 不做 | 理由 |
|---|---|
| 引入元数据管理 UI / 通用 CRUD 平台 | 当前只有 3 个数据集，配置化收益小于复杂度 |
| 抽象通用 Schema 框架 | `WorkerOutputContentContract` 注释已明确「本类是单一 POC 契约的解码器，不是通用 Schema 框架」——这个克制是对的，应保持 |
| 引入 ORM / DDD 分层 | 现有 `JdbcTemplate` + 显式 SQL 与发布控制的 CAS/行锁语义高度耦合，换 ORM 风险大于收益 |
| 补齐 DWD/DIM/DWS/ADS 分层 | 只有一张 ODS 表时谈分层是空转；应先有第二个真实业务对象 |
| 接入 Redis / XXL-JOB | 当前无缓存与调度需求；POC 阶段引入只会增加故障面 |
| 把 Doris E2E 纳入 PR 门禁 | 见 S5-01 报告：应先做非阻塞探针，观测 2–4 周 |
| 合并三份 Doris 配置 | 服务边界优先于 DRY 是正确的；只需补一条「有意复制」注释 |

---

## 11. 本次审查的边界声明

- 未编译、未运行任何测试、未启动任何容器。
- 未连接 Doris 或任何数据库，未执行 SQL。
- 未创建、发布或回滚任何 Dataset，未读取或修改任何 Published Pointer。
- 未修改任何 Java 代码、测试、配置、CI、Compose 或数据库。
- 未执行 Git commit 或 push。
- 工作区保留 S5-01 报告及 S5-01A 提交，未覆盖、未清理。
- 除本文件外未新增其他文件；本文件**尚未登记到 [`docs/README.md`](../README.md) 索引**，待授权后补。
- 所有结论均基于静态代码阅读。**「未实现」的判断依据是全仓检索无对应符号，不代表运行时绝无该能力**；「已验证」的判断只引用 CI 运行记录与文档中的既有证据，本次未复跑。
