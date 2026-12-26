# Developer Edition 全工程清理审计

- 文档类型：**工程清理审计记录**（非权威）。不替代 `docs/architecture/`、`docs/development/` 中的权威条目。
- 审计日期：2026-12-26。
- 审计基线：分支 `feature/developer-edition-example`，HEAD `dc84341a94921ab0b8f704a6bc4867b7a3fa925b`（2026-12-26 10:54:50 +0800）。
- 审计方式：Git 静态阅读 + 引用计数 + 配置/脚本/测试交叉核对。**全程只读**。
- 明确未做：未修改任何源码/DDL/配置/文档；未删除、移动、重命名任何文件；未提交 Git；未清理既有工作区修改；未连接 MySQL/Kafka/Nacos/Doris；未使用 Docker 或 Compose。
- 与上一份报告的关系：[架构分离评估](architecture-separation-assessment.md) 解决「业务架构分离」，本文解决「工程清理」。**上一报告的 I-1、I-2、I-4、P-01～P-06 在本文中不实施、不借清理之名扩大改造。**

> 重要前提：本次审计发现**上一份架构分离报告的结论已部分过时**。仓库在 2026-12-25～26 已修复 I-2、I-3、I-4，并新增 ADS 层。本文在 §0 先给出差异，再进入清理清单。

---

## 0. 与上一份架构报告的差异（必须先读）

| 项 | 架构报告（2026-12-25） | 当前实际（HEAD `dc84341`） | 判定 |
|---|---|---|---|
| I-2 按表核验分支 | `DorisPhysicalOutputVerifier` 1052 行 / 8 个 verify 方法 | **106 行 / 0 个按表分支**；拆出 `PhysicalOutputVerifierPluginRegistry` + 5 个业务插件 | **已修复**（提交 `0bc6092` 起） |
| I-3 按表白名单 | `DorisPhysicalLocators.ALLOWED_TABLES` 固定 7 张 | **不持有任何表名**，白名单由 `allowedLocatorTables()` 参数传入 | **已修复** |
| I-4 业务契约在共享模块 | `platform-contracts` 54 文件中 25 个是业务文件 | 新增 `platform-contracts-example` 模块；`example` 包 18 个文件已迁出 | **已修复** |
| ADS 层 | 「未实现，全仓 0 处代码/表/数据集」 | **已实现**：`ads_meituan_order_daily_metric` 表 + Executor + Dataset + Reader + 5 个新文件 | **已实现**（P1-A4） |
| I-1 业务 SQL 在 `worker-runtime` | `DwdOrderDailyAggregateSource` 硬编码 `dwd_meituan_order` | 仍存在（`execution/dws/DwdOrderDailyAggregateSource.java:61-66`） | **未修复**（不在本次范围） |
| `OdsRowReference` 表名白名单 | 架构报告未覆盖 | `ALLOWED_TABLE = ^(ods_meituan_order)$` 硬编码在 `platform-contracts` | **仍存在**（P1-A4 记为唯一必须分离项，不在本次范围） |

> 结论：**I-2/I-3/I-4 的清理已完成，不需要再列入清理候选。** 本文的清理对象是「POC/Mock/遗留/文档」这一层，与架构侵入是两件事。

---

## 1. 审计范围与判定方法

### 1.1 判定方法

| 判定 | 方法 | 说明 |
|---|---|---|
| 是否被引用 | 对每个类名做全仓 `grep`（含 `.java`/`.yml`/`.yaml`/`.xml`/`.sh`/`.md`/`.py`/`.sql`/`.properties`/`.form`），排除自身定义文件 | 计数为 0 才进入「零引用」候选 |
| 是否 SPI 注册 | 检查 `META-INF/services`、`@Component`/`@Configuration`、`spring.factories`、`AutoConfiguration.imports` | **零引用但通过 SPI 注册的类不是死代码** |
| 是否配置注册 | 检查 `@ConditionalOnProperty` + 对应 `application*.yml` 开关 | 默认关闭的开关不等于死代码 |
| 是否被替代 | 检查是否有明确的取代声明（文档或注释） | 只有**明确声明**才记为「已被替代」 |

### 1.2 全工程规模

| 项 | 数量 |
|---|---|
| Java 文件总数 | 543（main 300 / test 243） |
| 测试类 | 235 |
| Maven 模块 | 15（含 `integration-tests`） |
| Doris DDL 文件 | 8（`deploy/compose/doris/` 7 + `deploy/dev/doris-poc-schema.sql` 1） |
| 已注册数据集 | 9（POC 4 + 美团 5） |
| 已注册 taskType | 7（含 `PIPELINE_EXECUTION`、`PAYMENT_OBSERVATION`） |
| 文档 `.md` 文件 | 133 |
| `docs/README.md` 索引条目 | 35 |

---

## 2. A 类：可明确删除

判定标准：**零引用 + 无 SPI 注册 + 无配置注册 + 有明确替代或纯临时**。

| # | 路径 | 当前用途 | 引用状态 | 替代证据 | 建议 | 删除影响 / 验收 |
|---|---|---|---|---|---|---|
| **A-1** | `deploy/dev/e5-01-03-start-services.sh`（68 行） | 早期启动 7 个 dev 服务 | **未被 git 跟踪**；仅被 3 份验收手册提及 | `E5-01-03-order-dws-minimal-implementation.md:580` **明确写「早期启动脚本（已被 run-services 取代）」** | **删除** | 无影响。验收：`grep -r "e5-01-03-start-services" .` 为空；3 份验收手册改为只引用 `run-services` |
| **A-2** | `docs/.DS_Store`、`docs/investigation/.DS_Store` | macOS 目录元数据 | 未被 git 跟踪（`.gitignore` 已含 `.DS_Store`） | 无 | **删除** | 无影响。验收：`find docs -name .DS_Store` 为空 |
| **A-3** | `deploy/environments/.env.local.bak-20261224-200132` | 2026-12-24 的 `.env.local` 备份 | 未被 git 跟踪（`.gitignore` 含 `.env.*`） | 现用文件 `deploy/environments/.env.local` 存在 | **删除** | 无影响。验收：`ls deploy/environments/*.bak-*` 为空 |

> A 类只有 3 项，且全部是**未跟踪文件**。这说明仓库内**已被提交的内容没有明显的纯垃圾**——所有已跟踪内容都至少被某个文档、测试或配置引用。这是本次审计最重要的发现之一。

---

## 3. B 类：需验证后删除

判定标准：零引用或弱引用，但存在「可能被外部使用」或「可能被文档依赖」的疑点，需人工确认。

| # | 路径 | 当前用途 | 引用状态 | 疑点 | 验证方法 | 建议 |
|---|---|---|---|---|---|---|
| **B-1** | `deploy/dev/e5-01-03-run-services.sh`（61 行） | 常驻启动 7 个 dev 服务，用于 E5-01-03 DWS 验收 | **未跟踪**；被 10 份 md 提及 | 与 `e5-05-start-services.sh` 功能高度重叠（`diff` 显示仅环境变量差异：前者开 `POC_BOOTSTRAP_ENABLED=true`，后者关） | 确认 E5-01-03 验收是否还需重跑；若 E5-05 已覆盖，可删 | **需验证**：若 E5 系列验收不再重跑，可删；否则保留 |
| **B-2** | `deploy/dev/e5-01-03-inject.py` | 注入真实美团回调的临时脚本 | **未跟踪**；被 11 份 md 提及 | **含合成密钥常量**（`E5-01-03 §1.2` 已记录） | 确认是否还有「重放真实回调」需求 | **需验证**：若保留，应至少把密钥改为必填环境变量 |
| **B-3** | `deploy/dev/e5-01-03-ods-digest.py` | 计算 ODS 行摘要，用于 DWS 独立重算核对 | **未跟踪**；被 11 份 md 提及 | 该能力已被 `E5-01-03` 的「纯 Python 独立重算」结论固化，脚本本身可能不再需要 | 确认是否还有「独立重算核对」需求 | **需验证** |
| **B-4** | `deploy/dev/e5-05-acceptance.py` | E5-04 历史版本查询的 HTTP 验收脚本 | **未跟踪**；被 9 份 md 提及 | 验收结论已固化在 `E5-05-historical-version-http-acceptance.md`（6/8 场景通过） | 确认是否还需重跑 6 场景 | **需验证** |
| **B-5** | `deploy/dev/e5-05-start-services.sh`（60 行） | 仅启动 platform-management + data-service，用于 E5-05 验收 | **未跟踪**；被 9 份 md 提及 | 与 B-1 重叠 | 同 B-1 | **需验证** |
| **B-6** | `deploy/dev/local-align-env.sh`（18 行） | 从 `.env.local` 逐行导出环境变量 | **未跟踪**；被 `idea-local-startup-guide.md:877` 与 `code-comment-chinese-localization-final-report.md` 提及 | 文档明写「脚本不提交」 | 确认 local↔dev 对齐验证是否还需重跑 | **需验证** |
| **B-7** | `deploy/dev/local-align-inventory.py` | local 环境数据盘点 | **未跟踪**；被 2 份 md 提及 | 同上 | 同上 | **需验证** |
| **B-8** | `deploy/dev/local-align-reset.py` | local 环境重置（含 `--apply`） | **未跟踪**；被 2 份 md 提及 | 同上 | 同上 | **需验证** |
| **B-9** | `deploy/dev/local-align-verify.sh` | 独立端口启动并验证 task-control + data-service | **未跟踪**；被 `idea-local-startup-guide.md:877` 提及 | 同上 | 同上 | **需验证** |
| **B-10** | `docs/acceptance/meituan-order-dev-configuration-recovery.md`（973 行） | E5-10 dev 配置恢复清单，基线 HEAD `b85761f` | 被 `docs/README.md` **未索引**；被 B-1~B-5 反向依赖 | 基线 HEAD 落后当前 4 个提交；内容与 E5-11 checklist 重叠 | 逐节比对 E5-10 与 E5-11，确认 E5-11 是否已完全覆盖 | **需验证**：若覆盖则删除或合并 |
| **B-11** | `docs/acceptance/meituan-order-dev-configuration-execution-checklist.md`（2258 行） | E5-11 dev 配置执行 checklist，基线 HEAD `2bf6ced` | 未被索引；被脚本反向依赖 | 基线 HEAD 落后当前；2258 行超长 | 确认是否仍作为当前操作依据 | **需验证** |
| **B-12** | `docs/acceptance/meituan-order-e2e-manual.md`（2212 行） | 美团订单端到端人工验收手册，基线 HEAD `b85761f` | 未被索引 | 基线 HEAD 落后；2212 行超长；引用 7 处未跟踪脚本 | 确认是否仍是当前验收依据 | **需验证** |
| **B-13** | `docs/acceptance/code-comment-chinese-localization-final-report.md`（234 行） | 代码注释中文化验收报告 | 未被索引 | 文档自述「结论仅对本报告下方 Git 基线有效；HEAD 变化后需重新核验」——当前 HEAD 已变化 | 确认中文化是否仍达标 | **需验证**：要么重新核验，要么标为历史记录 |

> B 类的共同特征：**全部是「未跟踪的临时脚本」或「未索引的验收文档」**。它们不入库的原因已在文档中说明（含合成密钥、本地路径），但**文档仍然引用它们**，形成「文档可读、脚本不可得」的断裂。

---

## 4. C 类：合并或更新

| # | 路径 | 问题 | 证据 | 建议 |
|---|---|---|---|---|
| **C-1** | `README.md:23` | 声称「ADS 与调度**未实现**」 | 实际 `ads_meituan_order_daily_metric` 表 + Executor + Dataset + Reader 均已存在（`deploy/compose/doris/ads_meituan_order_daily_metric.sql`、`AdsMeituanOrderDailyMetricExecutor`、`AdsMeituanOrderDailyMetricDatasetDefinition`、`DorisAdsMeituanOrderDailyMetricPhysicalReader`） | **更新**：改为「ADS 已实现最小示例；调度仍仅有启动类」 |
| **C-2** | `README.md:14-18` | 声称 CI 只在 4 个分支触发、不含当前分支 | 实测 `.github/workflows/ci.yml` 仍是那 4 个分支，**当前 `feature/developer-edition-example` 确实不在内** | **保留事实但更新措辞**：这是**真实缺口**，不是文档过期。建议补一句「当前分支无 CI 守门」 |
| **C-3** | `docs/development/business-extension-guide.md:657` | 声称 `doris-poc-schema.sql` 含 **7 张表**并逐一列举 | 实测 **8 张**（新增 `ads_meituan_order_daily_metric`） | **更新**：改为 8 张并补列名 |
| **C-4** | `docs/development/business-extension-guide.md:695` | 声称「接受 §9 的已知限制：**新增 ODS 表仍需在 Platform Management 增加一个核验分支**」 | 与同文件 `:558` **直接矛盾**：`:558` 已写明「已抽象，新增一张表只需新增一个 Plugin，不需要改分派链」 | **更新**：删除 `:695` 该句，改为「新增表只需新增 Plugin」 |
| **C-5** | `docs/investigation/developer-edition/E5-09-developer-edition-stage-assessment.md:89,168,430` | 多处声称「ADS 未实现 / 全仓 0 处代码」 | 已被 P1-A4 实现取代 | **更新**：加「历史记录，ADS 已于 P1-A4 实现」标注（保留原文，不改结论） |
| **C-6** | `docs/README.md` 索引 | 133 个 md 文件中 **68 个未被索引**（含 `docs/acceptance/` 4 份、`production-evidence/` 26 份、`doris-adapter/` 4 份、`DE-*` 13 份、`round-01/` 1 份等） | 见 §8 完整清单 | **更新**：按 `docs/README.md` 自定的「新增/删除/移动文档必须同一次修改索引」规则，补索引或明确标注「不索引」理由 |
| **C-7** | `deploy/compose/doris/` 与 `deploy/dev/doris-poc-schema.sql` | 两处 DDL 定义同一批表 | `deploy/compose/doris/*.sql` 7 个文件 + `deploy/dev/doris-poc-schema.sql` 1 个文件（含 8 张表） | **合并或明确关系**：注明「`doris-poc-schema.sql` 是全量合并版，`doris/` 目录是分表版；两者必须同步」 |
| **C-8** | `deploy/poc/README.md` | 描述 `dataset.poc.ods-orders` 编排流程 | 该数据集仍是 4 个 POC 数据集之一，但**生产默认 `PLATFORM_POC_BOOTSTRAP_ENABLED=false`** | **更新**：明确标注「POC 专用，生产默认关闭」 |

---

## 5. D 类：必须保留

判定标准：**被生产代码/测试/部署流程引用，或通过 SPI/配置注册生效**。

### 5.1 生产 POC（有真实用途，不是垃圾）

| # | 路径 | 为何保留 | 证据 |
|---|---|---|---|
| **D-1** | `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/poc/`（11 个类） | 4 个 POC 数据集仍在 `META-INF/services` 注册；`PocReadModel` 被引用 28 次、`OdsOrderPocRow` 24 次、`WorkerOutputContentContract` 16 次 | `platform-contracts/.../services/...BusinessDatasetDefinition` 前 4 行 |
| **D-2** | `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/poc/WorkerOutputContentContract.java` | **生产 Executor 与 Writer 都依赖它做内容校验**（`MockWorkerExecutor:54` 用它校验输出） | 16 处引用 |
| **D-3** | `services/platform-management/.../publication/poc/`（13 个类） | ODS 发布编排 CLI；`OdsPublicationOrchestratorCli` 被 `deploy/poc/ods-publication-orchestrate.sh:232` 调用 | 该脚本是**已提交**的（`git ls-files` 有 3 个文件） |
| **D-4** | `services/platform-management/.../manifest/LegacyPocEventVerificationPlugin.java` | `poc_events` 的旧版核验；由 `DorisPhysicalOutputVerifier:58` 直接构造，**是未注册表的默认回退** | `PhysicalOutputVerifierPluginRegistry:39` 注释明确说明它是白名单唯一固定项 |
| **D-5** | `services/platform-management/.../manifest/OdsOrderPocVerificationPlugin.java`<br>`OdsPaymentPocVerificationPlugin.java` | 两个 POC ODS 表的核验插件；`@Component` + `@ConditionalOnProperty(platform.doris.enabled)` | 被 5~6 处测试引用；`DorisVerificationPluginDataSourceTest` 显式验证数据源绑定 |
| **D-6** | `services/worker-runtime/.../executor/OrderWorkerExecutor.java` | `PIPELINE_EXECUTION` taskType 的**生产实现**（非 mock）；`@ConditionalOnProperty(mock.enabled=false, matchIfMissing=true)` 即**默认启用** | `application.yml:83` 默认 `false` → 该 Executor 默认生效 |
| **D-7** | `services/worker-runtime/.../executor/PaymentObservationExecutor.java` | `PAYMENT_OBSERVATION` taskType 的生产实现 | 同上模式 |
| **D-8** | `deploy/compose/doris/ods_order_poc.sql`、`ods_payment_poc.sql`、`deploy/dev/doris-poc-schema.sql` 中的 `poc_events` | 3 张 POC 表是 D-1/D-3/D-4/D-5 的物理载体 | — |

### 5.2 测试 Mock（不能删）

| # | 路径 | 为何保留 | 证据 |
|---|---|---|---|
| **D-9** | `services/data-service/.../reader/MockPhysicalReader.java` | **被 9 个生产 Reader 复用**：`DorisPhysicalReader:129`、`LocalFilePhysicalReader:95`、`DorisOdsOrderPhysicalReader:121`、`DorisOdsPaymentPhysicalReader:130`、`DorisMeituanOrderPhysicalReader:158`、`DorisDwdMeituanOrderPhysicalReader:158`、`DorisDimMeituanOrderStatusPhysicalReader:138`、`DorisDwsMeituanOrderStatusDailyPhysicalReader:144`、`DorisAdsMeituanOrderDailyMetricPhysicalReader:141` | 生产 Reader 用它复用「过滤/排序/分页/上限」逻辑，**避免形成第二套查询语义**（`DorisOdsOrderPhysicalReader:120` 注释） |
| **D-10** | `services/worker-runtime/.../executor/MockWorkerExecutor.java` | `@ConditionalOnProperty(worker-runtime.executor.mock.enabled=true, matchIfMissing=false)`，**默认关闭**；`compose.doris-poc.override.yaml:22` 显式开启；CI 显式关闭（`ci.yml`） | 8 处测试引用 |

> **D-9 是本次审计最容易被误删的项**：类名叫 `MockPhysicalReader`，位于 `main` 目录，但它是**生产代码的共享实现**，不是测试替身。删掉会让 9 个 Reader 各自复制一套分页/排序逻辑。这是「通过组合复用而非继承」的设计，类名误导性很强。

### 5.3 通过 SPI / 配置注册、零直接引用的类

| # | 路径 | 注册方式 | 说明 |
|---|---|---|---|
| **D-11** | `platform-observability-starter/.../PlatformObservabilityAutoConfiguration.java` | `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` | 零直接引用但**自动装配生效**；提供 `CorrelationIdFilter` |
| **D-12** | `services/gateway/.../auth/GatewayAuthenticationConfiguration.java` | `@Configuration` + `@Component` | 零直接引用但 Spring 扫描生效 |
| **D-13** | `services/ingestion/.../event/IngestionEventSchemaConfiguration.java` | `@Configuration` | 同上 |
| **D-14** | `services/ingestion/.../source/meituan/MeituanAdapterConfiguration.java` | `@Configuration` | 同上 |
| **D-15** | `services/pipeline/.../definition/PipelineApiExceptionHandler.java` | `@RestControllerAdvice` | 零直接引用但异常处理生效 |
| **D-16** | `services/task-control/.../execution/TaskControlEventSchemaConfiguration.java`<br>`TaskExecutionKafkaConsumerConfiguration.java`<br>`services/task-control/.../ingestion/IngestionConfiguration.java` | `@Configuration` | 同上 |
| **D-17** | `services/worker-runtime/.../executionrequest/WorkerRuntimeEventSchemaConfiguration.java`<br>`WorkerRuntimeKafkaErrorHandlerConfiguration.java` | `@Configuration` | 同上 |
| **D-18** | `platform-contracts-example/.../AdsMeituanOrderDailyMetricDatasetDefinition.java` | `META-INF/services` | 零直接引用但 ServiceLoader 发现；P1-A4 已实证真实发布通过 |

> **D-11 到 D-18 是本次审计的第二类高危误删对象**：8 个类零直接引用，但全部通过 Spring 注解或 `META-INF` 注册生效。**只按 `grep` 计数删代码会直接破坏启动。**

### 5.4 已提交的运维脚本

| # | 路径 | 为何保留 |
|---|---|---|
| **D-19** | `deploy/poc/ods-publication-orchestrate.sh` + `.test.sh` + `README.md` | 已 git 跟踪；`README.md` 明确说明默认 dry-run、`--execute` 才写 |
| **D-20** | `deploy/dev/provision-doris.sh`、`provision-mysql.sh`、`verify-nine-services.sh`（后者 gitignore） | 环境初始化入口，被 `business-extension-guide.md` 引用 |
| **D-21** | `deploy/compose/*.yaml`（6 个）、`create-local-secrets.sh`、`initialize-local-nacos-auth.sh` | 部署编排 |
| **D-22** | `services/scheduler/`（仅 `Application.java` + 1 测试） | 空壳但**是架构文档 S07 的部署单元占位**；删除会让 `compose.yaml` 的 9 服务编排失效 |

---

## 6. E 类：暂不处理

| # | 路径 | 为何不处理 |
|---|---|---|
| **E-1** | `docs/investigation/production-evidence/`（26 份 + 1 mmd + manifest） | 有明确历史价值（2026-12-06 对旧系统的只读调查）；`README.md` 已标注「不是 V2 架构基线」「日常开发不要默认加载」 |
| **E-2** | `docs/investigation/developer-edition/`（42 份） | 阶段执行记录，含真实环境证据（E2-02-04 全链路 PASS、E5-01-03 独立重算等）；删除会丢失可追溯证据 |
| **E-3** | `docs/investigation/adr-0008-review-round-01..07` | 第 1~7 轮评审记录；虽然 08~10 轮更完整，但前序轮次记录了被否决的方案，有决策追溯价值 |
| **E-4** | `docs/investigation/doris-adapter/`（4 份） | 物理版本隔离的选项分析；未索引但内容未被取代 |
| **E-5** | `docs/investigation/round-01/`（1 份） | U03 本地验证记录；未索引但唯一 |
| **E-6** | `docs/investigation/query-pagination-*.md`（2 份） | ADR-0008 配套分析；未索引但 ADR-0008 仍 Proposed |
| **E-7** | `docs/integration/samples/meituan/`（12 个 `.form` + 2 个 README） | 真实回调样本，用于验签回归；不可重建 |
| **E-8** | `services/scheduler/` 空壳 | 见 D-22；属「已规划未实现」，不是死代码 |
| **E-9** | `integration-tests/pom.xml`（仅 1 个空 pom） | 已在根 `pom.xml` 的 `<modules>` 中；删除需同时改根 pom，属结构变更 |
| **E-10** | `platform-bom/pom.xml` | 被根 pom 与 gateway 引用（`gateway/pom.xml:32` 注释提及） |

---

## 7. 重点区分：三类容易误判的对象

### 7.1 生产 POC vs 测试 Mock

| 对象 | 名称含 POC/Mock | 真实性质 | 判定 |
|---|---|---|---|
| `contracts/poc/` 11 个类 | 是 | **生产 POC**：4 个数据集在 `META-INF/services` 注册，生产默认 `PLATFORM_POC_BOOTSTRAP_ENABLED=false` 但代码路径完整 | 保留（D-1） |
| `publication/poc/` 13 个类 | 是 | **生产 POC**：CLI 被已提交脚本调用 | 保留（D-3） |
| `MockWorkerExecutor` | 是 | **测试替身**：`@ConditionalOnProperty(matchIfMissing=false)`，默认关闭 | 保留（D-10） |
| `MockPhysicalReader` | 是 | **生产共享实现**：被 9 个生产 Reader 复用 | 保留（D-9） |
| `OdsOrderPocVerificationPlugin` | 是 | **生产 POC**：`@Component` 生效 | 保留（D-5） |

**判定规则**：看 `@ConditionalOnProperty` 的 `matchIfMissing`。`matchIfMissing=false` → 测试替身；无该注解或 `matchIfMissing=true` → 生产代码。

### 7.2 无效文档 vs 有历史价值的调查记录

| 类别 | 判定 | 本次结论 |
|---|---|---|
| 与当前代码矛盾且无历史价值 | 更新或删除 | C-1、C-3、C-4（`README.md`、guide 的表数与限制声明） |
| 与当前代码矛盾但有历史价值 | 保留原文 + 加「已过时」标注 | C-5（E5-09 的 ADS 结论） |
| 基线 HEAD 落后但内容仍有效 | 保留 + 标注基线 | B-10~B-12（三份验收手册） |
| 未索引但内容唯一 | 补索引或标注「不索引」 | C-6（68 份） |
| 阶段执行记录（含真实证据） | **保留**，不清理 | E-1、E-2 |

### 7.3 真正死代码 vs 通过 SPI/反射/配置注册

本次扫描发现 **11 个零直接引用**的 main 类，逐一核查结果：

| 类 | 零引用 | 真实注册方式 | 结论 |
|---|---|---|---|
| `PlatformObservabilityAutoConfiguration` | 是 | `AutoConfiguration.imports` | **非死代码** |
| `GatewayAuthenticationConfiguration` | 是 | `@Configuration` | **非死代码** |
| `IngestionEventSchemaConfiguration` | 是 | `@Configuration` | **非死代码** |
| `MeituanAdapterConfiguration` | 是 | `@Configuration` | **非死代码** |
| `PipelineApiExceptionHandler` | 是 | `@RestControllerAdvice` | **非死代码** |
| `TaskControlEventSchemaConfiguration` | 是 | `@Configuration` | **非死代码** |
| `TaskExecutionKafkaConsumerConfiguration` | 是 | `@Configuration` | **非死代码** |
| `IngestionConfiguration` | 是 | `@Configuration` | **非死代码** |
| `WorkerRuntimeEventSchemaConfiguration` | 是 | `@Configuration` | **非死代码** |
| `WorkerRuntimeKafkaErrorHandlerConfiguration` | 是 | `@Configuration` | **非死代码** |
| `AdsMeituanOrderDailyMetricDatasetDefinition` | 是 | `META-INF/services` | **非死代码** |

**结论：全仓 300 个 main Java 文件中，零直接引用且无任何注册机制的真正死代码为 0 个。**

这是本次审计最重要的量化结论：**DE 的代码层面没有明显垃圾**。问题集中在文档层（§8）和未跟踪脚本层（B 类）。

---

## 8. 文档层完整清单

### 8.1 未被 `docs/README.md` 索引的 68 份（按目录分组）

| 目录 | 数量 | 性质 | 建议 |
|---|---|---|---|
| `docs/acceptance/` | 4 | 派生操作手册（未索引） | **补索引** + 标注基线 HEAD（见 B-10~B-13） |
| `docs/investigation/production-evidence/` | 26 | 历史调查记录 | **保留不索引**：`README.md` 已说明「不进入日常开发上下文」；建议在 `docs/README.md` 加一行「该目录整体不索引」 |
| `docs/investigation/developer-edition/` | 13（DE-* 系列） | 阶段计划/审计记录 | **保留**；其中 `DE-AUDIT-02` 基线 `44121f8` 已被 `DE-AUDIT-03` 取代，建议加交叉引用 |
| `docs/investigation/doris-adapter/` | 4 | 技术选型分析 | **补索引**（ADR-0005 配套） |
| `docs/investigation/adr-0008-review-round-01..07` | 7 | 评审前序轮次 | **保留不索引**；索引只列 08~10（已如此） |
| `docs/investigation/legacy-system-survey/R1..R6` | 6 | 现存系统调研 | **补索引**（README 已索引目录，但未逐份列出） |
| `docs/investigation/query-pagination-*.md` | 2 | ADR-0008 配套 | **补索引** |
| `docs/investigation/round-01/` | 1 | U03 验证记录 | **补索引或标注不索引** |
| `docs/investigation/b0-01-*.md` | 1 | 业务就绪度审查 | **补索引** |
| `docs/integration/samples/meituan/manifests/sample-inventory.md` | 1 | 样本清单 | **保留**（被 samples README 引用即可） |
| 其他 | 3 | — | 逐份确认 |

### 8.2 文档中的明确矛盾

| # | 位置 | 矛盾内容 | 建议 |
|---|---|---|---|
| **X-1** | `business-extension-guide.md:558` vs `:695` | `:558` 说「已抽象，不需要改分派链」；`:695` 说「新增 ODS 表仍需增加核验分支」 | **同一文件内自相矛盾**，必须改 `:695`（见 C-4） |
| **X-2** | `README.md:23` vs 实际代码 | README 说 ADS 未实现；代码有完整 ADS 链路 | 改 README（见 C-1） |
| **X-3** | `business-extension-guide.md:657` vs 实际 DDL | 说 7 张表；实际 8 张 | 改 guide（见 C-3） |
| **X-4** | `E5-09:89` vs `P1-A4` | E5-09 说 ADS 未实现；P1-A4 说已 COMPLETED | E5-09 加历史标注（见 C-5） |
| **X-5** | `E5-09:168` vs 实际 | E5-09 说「Doris 仅 7 张表」；实际 8 张 | 同上 |

### 8.3 文档完整性评估（针对任务第 5 项）

| 场景 | 是否有文档 | 完整性 |
|---|---|---|
| **开发** | 有：`AGENTS.md` + `business-extension-guide.md`（约 700 行）+ `01-engineering-structure.md` + `02-engineering-skeleton.md` | **完整**（但 guide 有 X-1 矛盾） |
| **本地启动** | 有：`idea-local-startup-guide.md`（约 950 行） | **完整**，但依赖 4 个未跟踪脚本（B-6~B-9） |
| **部署** | 有：`03-deployment-architecture.md` + `deploy/environments/README.md` + 6 个 compose 文件 | **完整** |
| **测试** | 部分：有 235 个测试类，但**无「如何跑测试」的独立文档** | **缺一份测试执行说明**（分散在 guide §11 与各记录中） |
| **验收** | 有：3 份验收手册（B-10~B-12）+ 4 份验收记录 | **完整但基线过期**（落后 4 个提交） |
| **POC 复现** | 有：`deploy/poc/README.md` | **完整**（已跟踪） |
| **故障排查** | 部分：散落在 `idea-local-startup-guide.md` §13 与各 investigation | **无集中入口** |

---

## 9. 建议的分批清理计划

### 9.1 批次划分原则

- **每批只做一类操作**，便于回滚。
- **先删无争议的，再动有争议的**。
- **每批都有可执行的验收命令**。
- 不把文档更新与代码删除混在一批（回滚粒度不同）。

### 9.2 批次

#### 第 1 批：无争议的未跟踪文件（A 类）

| 项 | 操作 |
|---|---|
| A-1 `e5-01-03-start-services.sh` | 删除（文档已声明被取代） |
| A-2 2 个 `.DS_Store` | 删除 |
| A-3 `.env.local.bak-20261224-200132` | 删除 |

**验收标准**：

```bash
find docs -name .DS_Store | wc -l          # 期望 0
ls deploy/dev/e5-01-03-start-services.sh 2>&1 | grep -c "No such file"   # 期望 1
ls deploy/environments/*.bak-* 2>&1 | grep -c "No such file"            # 期望 1
git status --porcelain | grep -c "^??"      # 期望仍为 10（B 类未动）
```

**风险**：无（全部未跟踪）。

---

#### 第 2 批：文档矛盾修正（C 类，只改文档）

| 项 | 操作 |
|---|---|
| C-1 `README.md:23` | ADS 改为「已实现最小示例」 |
| C-3 `guide:657` | 7 张表 → 8 张表 |
| C-4 `guide:695` | 删除「仍需增加核验分支」句 |
| C-5 `E5-09:89,168,430` | 加「历史记录，ADS 已于 P1-A4 实现」标注 |
| C-6 索引 | 补 `doris-adapter/`、`legacy-system-survey/R1..R6`、`b0-01`、`query-pagination-*` 索引；为 `production-evidence/` 与 `adr-0008-round-01..07` 加「整体不索引」说明 |
| C-7 DDL 关系 | 在 `deploy/dev/doris-poc-schema.sql` 头注释加「全量合并版，与 `deploy/compose/doris/` 必须同步」 |
| C-8 `deploy/poc/README.md` | 标注「POC 专用，生产默认关闭」 |

**验收标准**：

```bash
grep -c "ADS 与调度" README.md                        # 期望 0（已改写）
grep -c "仍需在 Platform Management 增加一个核验分支" docs/development/business-extension-guide.md   # 期望 0
grep -c "8 张表" docs/development/business-extension-guide.md   # 期望 1
grep -c "ads_meituan_order_daily_metric" docs/development/business-extension-guide.md   # 期望 ≥1
# 索引一致性
python3 - <<'EOF'
import re
idx = open('docs/README.md').read()
for f in ['doris-adapter/01','legacy-system-survey/R1','b0-01','query-pagination-key']:
    assert f in idx, f
print("OK")
EOF
```

**风险**：低（只改文档）。但 C-5 需保留原文不改结论，只加标注。

---

#### 第 3 批：验收手册基线更新（B-10~B-13）

| 项 | 操作 |
|---|---|
| B-13 `code-comment-chinese-localization-final-report.md` | 加「基线 HEAD 已过期，需重新核验」标注 |
| B-10/B-11/B-12 三份手册 | 逐份加「编制基线 HEAD `xxx`；当前 HEAD `dc84341`，4 个提交后未复核」标注 |
| 三份手册中引用的未跟踪脚本 | 每处引用改为「脚本未入库，需按 §x 重建」或直接内联关键命令 |

**验收标准**：

```bash
for f in docs/acceptance/*.md; do
  grep -q "编制基线" "$f" && echo "$f OK" || echo "$f MISSING"
done
grep -c "deploy/dev/e5-" docs/acceptance/meituan-order-e2e-manual.md   # 应全部带「未入库」说明
```

**风险**：低。但需人工确认「是否还要重跑这三份手册」。

---

#### 第 4 批：未跟踪脚本处置决策（B-1~B-9）

**这一批不建议自动执行**，需人工决策三选一：

| 选项 | 做法 | 适用 |
|---|---|---|
| ① 全部删除 | 依赖它们的文档改为「脚本已废弃，按文档内联命令操作」 | E5 系列验收不再重跑 |
| ② 入库并脱敏 | 移除合成密钥与硬编码路径，改为必填环境变量，纳入 `deploy/dev/` 版本管理 | 验收需可复现 |
| ③ 归档 | 移到 `docs/investigation/developer-edition/scripts/` 并明确「历史工具」 | 保留证据但不占运维入口 |

**验收标准（按选项）**：

- ①：`git status --porcelain | grep "^??" | grep -c deploy/dev` 期望 0；且文档中无失效引用
- ②：`grep -rn "synthetic-consumer-secret" deploy/dev/ | wc -l` 期望 0；`git status` 中脚本变为已跟踪
- ③：`ls deploy/dev/e5-*` 为空；`ls docs/investigation/developer-edition/scripts/` 有文件

**风险**：中。②会引入新入库文件（需 review）；③会改变目录结构（需同步索引）。

---

#### 第 5 批：测试与故障排查文档补全（第 5 项缺口）

| 项 | 操作 |
|---|---|
| 测试执行说明 | 在 `docs/development/` 新增或合并一份「如何跑测试」：`./mvnw test` 与 `./mvnw verify` 的差异、`DORIS_IT_ENABLED` 门控、需要真实 MySQL/Kafka 的测试清单 |
| 故障排查入口 | 把散落在 `idea-local-startup-guide.md` §13 的排查项抽成独立小节或索引 |

**验收标准**：

```bash
grep -c "DORIS_IT_ENABLED" docs/development/*.md      # 期望 ≥1
grep -c "如何跑测试\|测试执行" docs/README.md          # 期望 ≥1
```

**风险**：低（纯新增/整理）。注意遵守 `docs/README.md` 的「不新建重复文档」规则，优先合并到现有 `business-extension-guide.md` 或 `01-engineering-structure.md`。

---

### 9.3 批次依赖与顺序

```text
第 1 批（删未跟踪）  ── 无依赖，可先做
第 2 批（文档矛盾）  ── 无依赖，可与第 1 批并行
第 3 批（手册基线）  ── 依赖第 4 批的决策（脚本去留影响手册引用方式）
第 4 批（脚本决策）  ── 需人工决策，建议在第 3 批之前
第 5 批（补文档）    ── 依赖第 2 批（索引修正后才知道往哪补）
```

**推荐执行顺序**：1 → 2 → 4（人工决策）→ 3 → 5。

---

## 10. 汇总统计

| 分类 | 数量 | 说明 |
|---|---|---|
| **A 可明确删除** | 3 | 全部为未跟踪文件 |
| **B 需验证后删除** | 13 | 9 个未跟踪脚本 + 4 份未索引验收文档 |
| **C 合并或更新** | 8 | 5 处文档矛盾 + 1 处索引缺失 + 2 处关系说明 |
| **D 必须保留** | 22 | 生产 POC 8 + 测试 Mock 2 + SPI 注册 8 + 运维脚本 4 |
| **E 暂不处理** | 10 | 历史调查记录与已规划未实现项 |
| **真正死代码** | **0** | 300 个 main 类中零引用且无注册机制 = 0 |

### 10.1 三条关键结论

1. **代码层面没有垃圾**。11 个零引用类全部通过 Spring 注解或 `META-INF` 注册生效；`MockPhysicalReader` 虽名为 Mock 但被 9 个生产 Reader 复用。**只按 grep 计数删代码会直接破坏启动。**
2. **问题集中在未跟踪脚本**。9 个 `deploy/dev/` 脚本被 10+ 份文档引用，但都不在版本管理内，形成「文档可读、脚本不可得」的断裂。
3. **文档有 4 处硬矛盾**，其中 `business-extension-guide.md` 内部 `:558` 与 `:695` 直接冲突，会误导新接入者。

---

## 11. 本次审计的边界与未确认项

### 11.1 已核验（本次直接证据）

| 类别 | 内容 |
|---|---|
| 代码 | 300 个 main Java 文件的引用计数；11 个零引用类的注解/SPI 注册方式；9 个生产 Reader 对 `MockPhysicalReader` 的复用 |
| 配置 | 6 个 compose 文件、`application*.yml` 的 `mock`/`poc`/`storage-profiles` 开关；`.gitignore` 完整内容 |
| 脚本 | `deploy/dev/` 14 个脚本的 git 跟踪状态与文档引用；`deploy/poc/` 3 个已跟踪文件 |
| 文档 | 133 个 md 的索引覆盖（68 未索引）；4 处硬矛盾的行号定位 |
| DDL | 8 张表清单；`doris-poc-schema.sql` 与 `deploy/compose/doris/` 的重复关系 |

### 11.2 未确认（UNKNOWN）

| # | 项 | 原因 |
|---|---|---|
| U-1 | B-1~B-9 九个脚本是否还需要重跑 | 属业务决策，需 E5 系列负责人确认 |
| U-2 | 三份验收手册（B-10~B-12）是否仍是当前操作依据 | 需当前执行人确认 |
| U-3 | `docs/acceptance/` 是否应纳入 `docs/README.md` 索引 | `docs/README.md` 的目录职责表未列 `acceptance/`，属治理规则缺口 |
| U-4 | `integration-tests/pom.xml` 空模块的保留意图 | 无法从代码判断是「预留」还是「遗漏」 |
| U-5 | `scheduler` 空壳的保留期限 | 属架构决策（P-05），不在本次范围 |
| U-6 | 68 份未索引文档中是否有其他应删项 | 本次只做了分类，未逐份内容审查 |

### 11.3 明确不在本次范围

| 项 | 理由 |
|---|---|
| I-1（`DwdOrderDailyAggregateSource` 业务 SQL） | 任务明确禁止 |
| `OdsRowReference` 表名白名单参数化 | 属架构改造（P1-A4 已登记为必须分离项） |
| P-01～P-06 六项前置条件 | 任务明确禁止 |
| 删除 `scheduler` 空壳 | 属架构决策 |
| 修改 `platform-contracts` / `platform-contracts-example` 模块边界 | 属架构改造 |

---

## 12. 本文与权威文档的关系

| 关系 | 说明 |
|---|---|
| 不替代 | `docs/architecture/`、`docs/development/` 的任何条目 |
| 不构成 | 已批准的清理计划；所有「建议」均为提议，需人工确认 |
| 不改变 | 当前美团 Example 开发计划；未触碰任何 P1-A4 遗留项（G-1~G-4） |
| 可引用 | 本文的 A/B/C/D/E 分类与行号定位可作为后续清理批次的事实输入 |
| 维护触发 | 当第 1~5 批任一执行后，或新增/删除/移动 `docs/` 文件时，需重新核对 §8 索引清单 |
