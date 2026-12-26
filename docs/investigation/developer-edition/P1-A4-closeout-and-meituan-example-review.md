# P1-A4 正式关闭与美团业务示例阶段复盘

> 文档类型：**阶段记录**（非权威，按需追溯）。不是 ADR，不冻结架构决策，不替代 `docs/architecture/`、`docs/development/` 中的权威文档。
> 日期：2026-12-26
> 关联：[DE-EXAMPLE-P1 规格](DE-EXAMPLE-P1-specification.md)、[E5-02 架构复盘](E5-02-meituan-order-example-architecture-review.md)、[E5-09 阶段盘点](E5-09-developer-edition-stage-assessment.md)、[业务扩展开发指南](../../development/business-extension-guide.md)（权威）
> 状态：**P1-A4 COMPLETED**；本轮只做状态登记与只读复盘，未改业务代码 / DDL / 数据库 / 配置，未提交 Git。
> 维护责任：工程负责人。更新触发条件：P1-A4 证据目录失效、HEAD 变化、平台扩展点变化、遗留问题状态变化。

---

## 1. P1-A4 正式关闭

### 1.1 关闭状态

| 项 | 值 |
|---|---|
| 阶段 | **P1-A4：ADS Dataset 登记及真实端到端发布** |
| 状态 | **COMPLETED** |
| 完成日期 | 2026-12-26 |
| Git 分支 | `feature/developer-edition-example` |
| 最终 Git HEAD | `dc84341a94921ab0b8f704a6bc4867b7a3fa925b` |
| 证据目录 | `/tmp/dp-p1a4/p1a4/`（临时目录，非仓库内；失效后需重跑验收重建） |
| 自动化断言 | **26 项全部 PASS**（`16-independent-verification.txt`） |
| 本次源码修改 | **零** |
| 本次 DDL 修改 | **零** |
| 本次数据库结构修改 | **零** |

### 1.2 验收结论

| 验收项 | 标准 | 结果 | 关键证据 |
|---|---|---|---|
| ADS Dataset | 正式登记成功 | **PASS** | contract `example.ads-meituan-order-daily-metric` v1 `PUBLISHED` |
| ADS Worker | 真实执行成功 | **PASS** | task `1363e741c84c4194a752bd24629364f9` `SUCCEEDED` |
| DWS 输入 | 来自真实已发布版本 | **PASS** | 消费 `version-40aaba7f…` 的 1 个 Manifest 成员（全表该日 2 行） |
| Doris ADS | 实际写入数据 | **PASS** | `ads_meituan_order_daily_metric` 0 → 1 行 |
| Manifest | 正确生成 | **PASS** | `72cfa114…`，三方摘要一致 |
| Validation | 通过 | **PASS** | `PHYSICAL_OUTPUT_INTEGRITY` PASSED，`diagnostic_code=NULL` |
| Publication | COMMITTED | **PASS** | `publication-71724daf356d656285bff70ec69e9020` |
| Published Pointer | 指向正确版本 | **PASS** | `pointer_revision=1` → `version-71724daf…` |
| Data Service | 正式查询 HTTP 200 | **PASS** | 三个查询变体均 200 |
| 查询结果 | 与 Doris 实际数据一致 | **PASS** | 9 字段逐字段相等 |

**全链路判定：PASS。**

### 1.3 关键标识

| 项 | 值 |
|---|---|
| Task ID | `1363e741c84c4194a752bd24629364f9` |
| Attempt ID | `a745d5e5725b4cf6a2150f4f6ee8b0ac` |
| Write Intent | `7a840260153f4c349a1d6d19d22ea201` |
| Manifest ID | `72cfa114728b4d2b3332b5bf52cb0d8b` |
| Manifest 文件 SHA-256 | `77ebf5e1ac0c78b60b18428fa08558d2b9f00bd072cfb108bdf7901896ef6106` |
| ADS 行 contentDigest | `27a486a830d0be7e7b096aa095cbdda19f81bb9436f5875af4553667c90a15b0` |
| Validation Run | `7d8261191d2e4460a5567e7862ee1eab` |
| Publication ID | `publication-71724daf356d656285bff70ec69e9020` |
| Dataset Version ID | `version-71724daf356d656285bff70ec69e9020` |
| pointer_revision | `1` |
| DWS 输入版本 | `version-40aaba7f16b32b5482cceb7d1bf5d7f9`（rev 1，执行前后未变） |

### 1.4 未执行项目（不得视为通过）

| 项 | 状态 | 原因 |
|---|---|---|
| Gateway API 查询（经 8081 + `X-Api-Key`） | **NOT EXECUTED** | 本次走内部正式 API，未验证公网入口 |
| XXL-JOB 自动调度 | **NOT EXECUTED** | 仍为手工 `POST /internal/tasks`；调度器为空壳 |
| 同 Claim 重试幂等 | **NOT EXECUTED** | 未对本次 task 重放，未验证重试不产生第二行 |

### 1.5 执行期发现的运行态缺陷（已修复，非代码缺陷）

运行中的 `worker-runtime`（PID 26318，10:28 启动）其 jar 在 10:57 被重新打包，进程仍持有已被替换的 jar，导致 28 次 `NoClassDefFoundError: com.mysql.cj.protocol.ExportControlled`，且启动日志不含 `MEITUAN_ORDER_ADS_DAILY_METRIC`。

处理方式：仅重启 `worker-runtime`（环境变量与接管前一致），重启后 ADS Executor 注册成功、0 异常、Kafka 三组回到 Stable。**未改任何源码、配置或数据。** 该缺陷属「运行态 jar 漂移」，不是代码缺陷，但说明当前缺少「构建产物与运行进程一致性」的检查。

---

## 2. 美团完整业务示例完成度

| 层 | 能力 | 状态 | 真实证据 |
|---|---|---|---|
| 接入 | 美团回调接收 + 验签 + 幂等 | **已实现** | `MeituanCallbackController`、`MeituanSignatureVerifier`；真实验签未与美团平台比对 |
| ODS | 订单观测写入 Doris | **已实现** | `ods_meituan_order` 3 行 |
| DWD | 订单标准模型 | **已实现** | `dwd_meituan_order` 1 行 |
| DIM | 订单状态维度 | **已实现** | `dim_meituan_order_status` 2 行 |
| DWS | 按日状态汇总 | **已实现** | `dws_meituan_order_status_daily` 2 行 |
| ADS | 日订单量指标 | **已实现（本次闭环）** | `ads_meituan_order_daily_metric` 1 行 |
| 查询 | Data Service 受治理查询 | **已实现** | ODS/DWD/DIM/DWS/ADS 五层均可查 |
| 支付观察 | 支付语义观察（非支付流水） | **已实现** | `ods_payment_poc` |
| 退款 | 退款业务闭环 | **未实现** | 回调路径已移除，返回 `MEITUAN_CALLBACK_PATH_UNSUPPORTED` |
| 调度 | 按日自动产出 | **未实现** | `scheduler` 空壳 |
| 多日趋势 | 单版本多统计日 | **未实现** | 一版本一成员；按日发布覆盖前一日 |

**完成度结论**：**订单主链路五层（ODS→DWD→DIM→DWS→ADS）端到端真实闭环已成立**，这是 Developer Edition 的核心交付目标。退款、调度、多日趋势仍缺，属已登记的后续事项。

---

## 3. 平台通用能力清单

判定标准：不含美团 / 订单 / 支付等业务语义，换业务无需改动。

| 模块 | 通用能力 | 证据 |
|---|---|---|
| `platform-common-core` | 基础技术能力 | 零业务引用（已核验） |
| `platform-contracts` | 事件信封、Claim 规范化、Contract/Query 模型、Dataset 目录、`DwsWindowReference` | 40 个文件，仅 1 处业务硬编码（见 §5） |
| `platform-observability-starter` | 观测 | 零业务引用 |
| `ingestion`（通用入口） | JSON 事件接收、Outbox、Kafka 发布、幂等 | `IngestionEventController` |
| `task-control` | Task 权威状态、Fencing、Outbox、结果裁决、重试/DLT、来源路由（配置驱动） | Java 层零美团引用 |
| `worker-runtime`（框架） | Claim/Lease、轮询、`WorkerExecutor` SPI、`WorkerOutputTypeWriter` 注册、Manifest 写入 | `WorkerExecutionRunner`、`WorkerExecutorRegistry`、`WorkerOutputTypeRegistry` |
| `platform-management`（控制面） | Write Intent → Manifest → Validation → Publication → Pointer 全状态机 | `DatasetPublicationController` 等；`PhysicalOutputVerifierPlugin` 注册表 |
| `data-service`（框架） | Pointer 解析、`RoutedPhysicalReader` 注册、过滤/分页、历史版本查询 | `PhysicalReaderRegistry`、`QueryExecutionService` |
| `gateway` | 通配路由（`/api/datasets/*/queries/*/versions/*/execute`）、API Key 认证 | 零业务引用；新数据集自动可达 |
| `identity` / `pipeline` / `scheduler` | 认证、Pipeline 版本管理、调度（空壳） | 零业务引用 |

---

## 4. 美团业务专属能力清单

| 模块 | 业务专属实现 | 数量 |
|---|---|---|
| `platform-contracts-example` | ODS/DWD/DIM/DWS/ADS 五层 Row + ReadModel + DatasetDefinition，状态映射 | **17 个文件（100% 业务）** |
| `ingestion` | `source/meituan/` 适配器（回调控制器、验签、表单解码、事件映射、原始报文留存） | **9 个文件** |
| `worker-runtime` | 6 个 Executor + 6 个 OutputTypeWriter + 6 个 Doris Writer + 2 个领域服务 | **22 / 64 文件** |
| `platform-management` | `manifest/meituan/` 五个按表核验插件 | **5 个文件** |
| `data-service` | 5 个美团物理 Reader | **5 / 41 文件** |
| 配置 | `task-control` 来源路由、`data-service` Storage Profile | 配置驱动，非代码 |

**6 个 taskType**（全部业务专属，无通用 `DATA_TRANSFORM`）：
`MEITUAN_ORDER_OBSERVATION`、`PAYMENT_OBSERVATION`、`MEITUAN_ORDER_DWD_TRANSFORM`、`MEITUAN_ORDER_STATUS_DIM_TRANSFORM`、`MEITUAN_ORDER_DWS_DAILY_AGGREGATE`、`MEITUAN_ORDER_ADS_DAILY_METRIC`

---

## 5. 当前架构侵入点

只列真实代码位置，按影响排序。

| # | 侵入点 | 位置 | 性质 | 影响 |
|---|---|---|---|---|
| **I-1** | 平台通用契约硬编码美团表名 | `platform-contracts/.../ods/OdsRowReference.java:33` `ALLOWED_TABLE = ^(ods_meituan_order)$` | **真实侵入** | 新增第二类业务的 ODS→DWD 必须改 `platform-contracts`（平台模块）。这是本次复盘发现的唯一「业务进入平台契约」的硬编码 |
| **I-2** | 新增一张表需在平台配置类加 `@Bean` | `worker-runtime/.../doris/DorisWorkerOutputConfiguration.java`（19 个 `@Bean`） | 弱侵入 | 只加注册，不改分派逻辑；但文件本身属平台包 |
| **I-3** | 业务 Executor/Writer/Reader 物理位于平台服务包内 | `worker-runtime/execution/{executor,output,ads,dws}`、`data-service/queryexecution/reader`、`platform-management/manifest/meituan` | 目录级耦合 | 依赖方向正确（业务依赖平台），但无法独立部署/独立测试业务代码 |
| **I-4** | Reader 语义副本 | 7 个 `Doris*PhysicalReader`，3058 行，各自含 `DESCRIBE` + 摘要比对 | 重复实现 | 新增 Reader 需复制 ~380 行；已有 7 份 |
| **I-5** | 业务扩展指南 §9 仍描述「按表核验需改平台」 | `docs/development/business-extension-guide.md` §9 | **文档漂移** | 实际已由 `PhysicalOutputVerifierPlugin` 插件注册表自动发现（ADS 只加插件类，未改白名单）；文档需订正 |

**已不再构成的侵入（本次核验确认已修复）**：
- `DorisPhysicalLocators` 已无静态白名单，改为由插件注册表派生（`0bc6092`）
- `platform-common-core`、`gateway`、`identity`、`pipeline`、`scheduler` 零业务引用
- 6 个 Executor **零** `DataSource`/`JdbcTemplate` 真实注入（仅注释提及），B2 决策得到遵守

---

## 6. 必要分离建议（最小集）

### 6.1 必须分离

| 项 | 理由 | 最小改法 |
|---|---|---|
| **I-1 `OdsRowReference` 表名白名单** | 业务表名写在平台契约模块，第二类业务必须改平台 | 把 `ALLOWED_TABLE` 由静态常量改为**构造时传入的白名单集合**（与 `DorisPhysicalLocators` 已验证的做法同构），白名单值由各业务在自己的配置中声明。改动约 1 个类 + 调用点 |

### 6.2 暂时保留

| 项 | 理由 |
|---|---|
| **I-2 `DorisWorkerOutputConfiguration` 加 `@Bean`** | 只加注册不改逻辑；抽 SPI 需要 Spring 动态注册，收益不足以抵消复杂度 |
| **I-3 业务代码位于平台服务包内** | 依赖方向正确；模块拆分成本远高于当前收益。触发条件：出现第二类业务且需独立部署时再评估 |
| **I-4 Reader 副本** | 7 份是真实技术债，但抽基类属重构，非本次范围。触发条件：新增第 8 个 Reader 前先抽 `AbstractDorisSnapshotReader` |

### 6.3 可以复用（新业务直接复用，零改动）

| 能力 | 复用方式 |
|---|---|
| Task Control 全链路（Fencing / Outbox / 重试 / DLT） | 配置 `task-type` 即可 |
| Worker Claim/Lease/轮询 | 新增 Executor 即接入 |
| Write Intent → Manifest → Validation → Publication → Pointer | 直接调用既有内部 API |
| `PhysicalOutputVerifierPlugin` 注册表 | 新增插件类，白名单自动派生（ADS 已实证） |
| `RoutedPhysicalReader` + Storage Profile | 新增 Reader 类 + 配置 Profile |
| Dataset/Contract/QueryDefinition 声明 + Bootstrap | `META-INF/services` 加一行 |
| Gateway 通配路由 | 新数据集自动可达 |
| 历史版本查询（`datasetVersionId`） | 直接可用 |
| `DwsWindowReference` + `DwsWindowInputResolver` | 按日窗口输入通道，业务无关 |

### 6.4 暂不需要建设

| 项 | 理由 |
|---|---|
| 业务 SDK / 独立业务模块 | 只有一类业务，拆出去只是搬文件 |
| 通用 `DATA_TRANSFORM` 任务类型 | 当前 6 个独立 taskType 已满足；引入通用类型会带来「谁都能执行任意转换」的权限面 |
| Plugin / SPI 平台体系 | 已有 `WorkerExecutor` + `ClaimOutputTypeWriter` + `PhysicalOutputVerifierPlugin` + `RoutedPhysicalReader` 四个真实扩展点，够用 |
| Flink / Spark | 单日数据量远未到阈值 |
| DolphinScheduler / DAG 引擎 | 当前只有线性链路 |

---

## 7. 遗留问题登记

以下四项**独立登记**，均**不属于 P1-A4 ADS 全链路失败**。

| # | 问题 | 现状 | 影响面 | 验收标准 |
|---|---|---|---|---|
| **G-1** | Gateway API 验收 | **未验证**。内部 API 已验证，公网入口（8081 + `X-Api-Key`）未测 | 对外可用性未知 | 经 Gateway 查询 ADS 返回 200，结果与内部一致 |
| **G-2** | XXL-JOB 自动调度验收 | **未实现**。`scheduler` 空壳，按日产出靠手工 | 每日趋势能力不可用 | 指定时刻自动产出；重复触发不产生第二行 |
| **G-3** | 同 Claim 重试幂等验收 | **未验证**。E5-06 已覆盖 Doris Writer→Reader 幂等，但未覆盖 ADS 全链路重试 | 重试可能产生第二行 | 同 Claim 重放：不新增行，内容相同则幂等通过 |
| **G-4** | DWS QueryDefinition v2 与已发布 v1 Dataset Version 契约绑定冲突 | **真实存在**。已发布 `version-40aaba7f…` pin `contract v1`；Query v2 绑定 `contract v2`；调用 v2 返回 `409 PUBLISHED_CONTRACT_BINDING_CONFLICT`。**v1 查询正常** | 仅影响 DWS 的 v2 查询路径；**ADS 不受影响**（ADS 消费 DWS 物理 Manifest 成员，不经 DWS QueryDefinition） | v2 查询返回 200，或明确决定 v2 仅供未来版本使用 |

**G-4 成因**：`dc84341` 把 DWS QueryDefinition 提到 v2 以匹配 contract v2，但已发布数据版本仍 pin v1。`QueryExecutionService` 要求「已发布快照身份 == Query 绑定契约身份」严格相等。修复需重新发布一份 pin v2 契约的 DWS 版本，属独立决策。

---

## 8. 下一阶段最小实施计划

按「投入产出比 × 解除阻塞」排序，每项都是最小改动。

| 顺序 | 事项 | 类型 | 改动规模 | 前置 |
|---|---|---|---|---|
| 1 | **订正业务扩展指南 §9 文档漂移（I-5）** | 文档 | 1 段文字 | 无 |
| 2 | **G-4：决定 DWS v2 契约绑定处置**（重新发布 v2 版本，或明确 v2 仅供未来） | 决策 + 发布 | 0 代码 | 需产品/架构确认 |
| 3 | **G-1：Gateway API 验收** | 验收 | 0 代码 | 无 |
| 4 | **G-3：ADS 同 Claim 重试幂等验收** | 验收 | 0 代码 | 无 |
| 5 | **G-2：XXL-JOB 单 JobHandler 接入** | 实现 | 1 个 Handler + 1 处配置 | 建议先做 P0-1（内部端点认证），否则调度器成为新的免认证入口 |
| 6 | **I-1：`OdsRowReference` 白名单参数化** | 重构（必须分离项） | 1 类 + 调用点 | 建议在第二类业务接入前完成 |

**不建议现在做**：Reader 基类抽取、业务模块拆分、通用 `DATA_TRANSFORM`、SDK/插件体系、CI Doris 门控（需先评估资源）。

---

## 9. 本轮执行边界确认

| 项 | 实际 |
|---|---|
| 修改业务代码 | 否 |
| 修改 DDL | 否 |
| 修改数据库 | 否 |
| 修改配置 | 否 |
| 提交 Git | 否 |
| 清理工作区既有改动 | 否（`M`×3 + `??`×11 原样保留） |
| 使用 Docker | 否 |
| 新增文档 | 仅本文件（阶段记录，按 `docs/README.md` 准入：长期价值=阶段状态与遗留登记，现有文档无承载位置，权威性=记录，维护责任=工程负责人） |
