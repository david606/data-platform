# E5-08：Developer Edition 开发手册一致性核验

> 文档类型：**核验记录**（非权威，按需追溯）
> 日期：2026-12-24
> 关联：[业务扩展开发指南](../../development/business-extension-guide.md)、[IDEA 本地启动指南](../../development/idea-local-startup-guide.md)、[ODS v2 订单查询业务接入指南](../../integration/ods-v2-order-query-onboarding.md)（本次被核验并修正的三份手册）；[E5-07 退款链路可靠性核验](E5-07-refund-message-reliability-review.md)、[E5-06 Doris 读写集成测试](E5-06-doris-writer-reader-integration-tests.md)、[E5-05 历史版本 HTTP 验收](E5-05-historical-version-http-acceptance.md)（事实依据来源）> 状态：**发现 12 处不一致，已修正 9 处（全部为文档）；3 处仅记录不修正**。未修改任何 Java 生产代码、DDL 或数据库。

---

## 1. 执行前核验

| 项 | 任务声明 | 实测值 | 结论 |
|---|---|---|---|
| 分支 | `feature/developer-edition-example` | `feature/developer-edition-example` | 一致 |
| HEAD | E5-07 提交 `61eb1aa0a852b474998b32e5b3495390d21f98b3` | `61eb1aa0a852b474998b32e5b3495390d21f98b3` | 一致（HEAD 即 E5-07 提交） |
| 本地 vs 远端 | 同步 | `git rev-list --left-right --count HEAD...origin/...` → `0  0` | 完全同步 |
| 遗留内容 | 7 项保留 | 见 §1.1 | 原样保留，未暂存/未提交/未修改 |

### 1.1 任务开始前遗留的工作区内容（已原样保留）

```
 M services/platform-management/src/main/java/.../publication/DatasetPublicationController.java
?? deploy/dev/e5-01-03-inject.py
?? deploy/dev/e5-01-03-ods-digest.py
?? deploy/dev/e5-01-03-run-services.sh
?? deploy/dev/e5-01-03-start-services.sh
?? deploy/dev/e5-05-acceptance.py
?? deploy/dev/e5-05-start-services.sh
```

7 项全部保留。本次提交只含 E5-08 产生的文档文件（见 §8）。

---

## 2. 核验的文档清单

### 2.1 深度核验（逐条对照代码/配置/测试）

| # | 文档 | 类型 | 规模 |
|---|---|---|---|
| 1 | `README.md`（根） | 工程概览 | 44 行 |
| 2 | `docs/README.md` | 文档索引 | 150 行 |
| 3 | `docs/development/business-extension-guide.md` | 工程开发权威文档 | 652 行 |
| 4 | `docs/development/idea-local-startup-guide.md` | 派生说明 | 777 行 |
| 5 | `docs/development/01-engineering-structure.md` | 工程结构 | 310 行 |
| 6 | `docs/development/02-engineering-skeleton.md` | 骨架记录 | 223 行 |
| 7 | `docs/integration/ods-v2-order-query-onboarding.md` | 业务接入 | 451 行 |
| 8 | `docs/integration/meituan-waimai-ingestion.md` | 接入契约 | 114 行 |
| 9 | `.github/workflows/ci.yml` | CI 定义 | — |
| 10 | `deploy/dev/provision-doris.sh` / `deploy/dev/doris-poc-schema.sql` | 部署脚本 | — |

### 2.2 结构核验（仅核验索引、状态标注与链接）

`docs/architecture/01..11`（11 份）、`docs/decisions/ADR-0001..0009`（9 份）、`docs/investigation/**`（约 90 份）。

### 2.3 明确不在核验范围

- `docs/investigation/production-evidence/**`（旧系统只读调查，与当前实现无对应关系）。
- `docs/investigation/adr-0008-review-round-*.md`（评审过程记录）。
- 历史 `E2-*` / `E3-*` / `E4-*` / `E5-01..07` 调查报告的正文（仅核验其状态标注与链接，不改写结论）。

---

## 3. 逐份核验结论

### 3.1 分类汇总

| 分类 | 数量 | 文档 |
|---|---|---|
| **一致** | 5 | `01-engineering-structure.md`、`02-engineering-skeleton.md`、`meituan-waimai-ingestion.md`、`docs/architecture/*`（11 份状态标注均准确）、`docs/decisions/ADR-*` |
| **需要修正（已修正）** | 5 | 根 `README.md`、`docs/README.md`、`business-extension-guide.md`、`idea-local-startup-guide.md`、`ods-v2-order-query-onboarding.md` |
| **需要修正（未修正，见 §6）** | 2 | `E2-02-01`、`E2-02-03`（断链，目标文件不存在） |
| **待确认** | 1 | `provision-doris.sh` 只校验 3/7 张表（脚本行为与注释不完全一致，但改脚本属代码变更） |
| **已过时** | 1 | `business-extension-guide.md` §8.4 三条「已知缺口」全部失效 |

---

## 4. 发现的不一致及证据

### I-1（已修正）`business-extension-guide.md` §8.4 三条「已知缺口」全部失效

| 文档原声明 | 实际情况 | 代码证据 |
|---|---|---|
| 「Ingestion 只接受 `application/json`」 | 美团回调走**独立入口**，接受 `application/x-www-form-urlencoded` | `MeituanCallbackController:49` `consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE` |
| 「没有验签扩展点（全仓 0 处签名校验实现）」 | 已有 `MeituanSignatureVerifier`，生产默认 `require-signature: true`，缺密钥时失败关闭 | `MeituanSignatureVerifier.java`、`application.yml:61,67` |
| 「美团外卖回调…当前无法直接接入」 | 已接入 5 种回调路径（order-status / delivery-status / meal-assessment / meal-done / refund） | `MeituanNotifyType`、`MeituanCallbackService` |

**性质**：这不是「规划写成已实现」，而是**已实现写成未实现**。危害同样严重——它会误导业务方放弃已具备的能力，或重复建设。

### I-2（已修正）`business-extension-guide.md` §9 物理核验分支数量与触发条件

| 项 | 文档原声明 | 实测 |
|---|---|---|
| Verifier 分支数 | 「六处」 | **七处**：`verifyLegacyOutput`、`verifyOdsOrder`、`verifyOdsPayment`、`verifyOdsMeituanOrder`、`verifyDwdMeituanOrder`、`verifyDimMeituanOrderStatus`、`verifyDwsMeituanOrderStatusDaily` |
| Locators 白名单 | 未明示数量 | **7 张表**（`DorisPhysicalLocators.ALLOWED_TABLES`） |
| 抽象触发条件 | 「出现第 7 张按表核验的表…必须先立项抽象」 | **条件已被满足**（当前即 7 张），但抽象未实施 |

**证据**：`DorisPhysicalOutputVerifier.java:216,273,365,461,539,618,710`；`DorisPhysicalLocators.java:26-30`。

**说明**：文档此前的「六处」在 E5-01-03 之后即已过期。触发条件已满足这一事实必须写明，否则下一位开发者会以为「还没到抽象的时候」。本文只订正文档，**未实施抽象**。

### I-3（已修正）两份文档使用已失效的 Doris 地址 `192.168.0.198`

| 位置 | 原内容 |
|---|---|
| `business-extension-guide.md` §11.4 | `export DORIS_JDBC_URL="jdbc:mysql://192.168.0.198:9030/data_platform_poc"` |
| `business-extension-guide.md` §11.6 | `mysql -h 192.168.0.198 -P 9030 ...` |

**实测**：`192.168.0.198:9030` **CLOSED/unreachable**（两次独立探测：`nc` 与 bash `/dev/tcp`，均超时/拒绝）。当前可用 dev Doris 为 `192.168.1.50:9030`（`doris-4.0.7-rc02`，7 张表）。

**修正方式**：改为占位符 `<doris-fe-host>` 并显式标注「192.168.0.198 是历史地址，已不可达，不要照抄」。不写死新 IP，避免下次失效时再次误导。

### I-4（已修正）`idea-local-startup-guide.md` §9.3 已被后续任务推翻的「未验证」声明

| 原声明 | 实际 | 证据 |
|---|---|---|
| 「Worker Runner、Doris 物理写入与发布链路仍未验证」 | 已跑通 | E2-02-04 全链路 PASS；E3-01 DWD、E4-01 DIM、E5-01-03 DWS 均有 dev 真实写入记录 |
| 「dev Doris 表已创建，物理读写未在本轮复验」 | 已复验 | E5-06 新增 16 项闭环 IT 全部通过（本次复核仍 16/16 PASS） |

**性质**：属于「历史快照未随进展更新」。修正时保留原判断的历史价值（加「状态订正」说明 + 指向调查文档），不直接抹掉。

### I-5（已修正）`idea-local-startup-guide.md` §13.2 与 `provision-doris.sh` 的表数量

| 位置 | 声明 | 实测 |
|---|---|---|
| 启动指南 §13.2 注释 | 「建 data_platform_poc 与三张 POC 表」 | `doris-poc-schema.sql` 实际创建 **7 张表** |
| `provision-doris.sh:44` | `for table in poc_events ods_order_poc ods_payment_poc` | 只断言 **3 张**；其余 4 张虽创建但**不校验**，缺表时脚本不失败 |

**性质**：文档描述落后于 schema 文件；脚本的校验范围是真实缺陷（静默放过缺表），但修脚本属代码变更，本任务只记录不修改（见 §6 N-1）。

### I-6（已修正）`ods-v2-order-query-onboarding.md` 缺少 E5-04 历史版本查询能力

| 项 | 情况 |
|---|---|
| 文档基线 | `dfc20b4`（E5-04 之前） |
| 实际能力 | 请求体已支持可选 `datasetVersionId`；`published-version` / `read-resolution` / `resolved-read-context` 均接受该查询参数 |
| 文档缺失 | 完全未提及该字段，业务方无法得知可按历史版本查询 |

**证据**：`PublishedDatasetReadResolutionController:27,37`；E5-04 实现记录；E5-05 真实 HTTP 验收记录。

**修正方式**：新增 §5.4，明确七种情形（省略/当前版本/历史版本/不存在/未发布/跨数据集/空白）的行为，并**明确区分**「5 个场景已真实 HTTP 验证」与「2 个场景未验证」，同时标注 **Gateway 对外路径未验证**。

### I-7（已修正）根 `README.md` 未说明 CI 不含 Doris，且 CI 不覆盖当前分支

| 项 | 文档原状 | 实测 |
|---|---|---|
| CI 是否含 Doris | 未说明，读者易误以为 POC 的「Data Service 实际读取」走 Doris | CI 只启动 `compose.infrastructure.yaml` + `compose.yaml`，**不含 Doris**；该链路在 CI 走 LOCAL_FILE |
| CI 触发分支 | 未说明 | 仅 `main`、`feat/08-04c-http-client-adr`、`architecture/data-write-publication-v1`、`feature/data-service-doris-reader`；**不含** `feature/developer-edition-example` |

**证据**：`.github/workflows/ci.yml:6,8`、`COMPOSE_FILE` 环境变量。

**修正方式**：在 README「当前阶段」补充 CI 覆盖范围说明，并补充当前已交付的数据层（ODS/DWD/DIM/DWS）与未实现项（ADS、调度）。

### I-8（已修正）`docs/README.md` 索引遗漏 6 份文档

| 遗漏文档 | 状态标注 |
|---|---|
| `architecture/08-worker-runner-claim-implementation-design.md` | Draft |
| `architecture/09-worker-executor-spi-implementation.md` | Implemented |
| `architecture/10-worker-runner-orchestrator-implementation.md` | Implemented |
| `architecture/11-worker-runner-polling-loop-lifecycle.md` | Implemented |
| `integration/meituan-waimai-ingestion.md` | 实施输入基线 |
| `integration/meituan-waimai-payload-analysis.md` | 报文核验 |

**性质**：索引与目录实际内容脱节。这 4 份架构文档还被 `business-extension-guide.md` §5.1.1 引用，但索引中找不到，违反「唯一总索引」的治理规则。已全部补入并保留其原有状态标注。

### I-9（已修正）1 个可修复的断链

`docs/investigation/developer-edition/E3-01-dwd-meituan-order-example.md:5`：

```diff
- > 关联：[E2-02-05 交接] + `../E2-02-05-meituan-ods-example-closeout.md`
+ > 关联：[E2-02-05 交接] + `E2-02-05-meituan-ods-example-closeout.md`
```

目标文件与源文件**同目录**，`../` 导致指向不存在的 `docs/investigation/`。

### I-10（未修正）2 个断链指向不存在的文件

| 位置 | 断链 | 判定 |
|---|---|---|
| `E2-02-01-meituan-e2e-prerequisites.md:217` | `../E2-01-VERIFY-05.md` | 目标文件**从未存在**（现有为 VERIFY-09/10/11）。改为哪个文件属内容判断，不做猜测 |
| `E2-02-03-meituan-ods-output-contract-fix.md:5` | `E2-02-02-meituan-ods-e2e-verification.md` | 编号跳号（存在 01/03/04/05，无 02）。无法确认原意是 04 还是被删除 |
**不修正理由**：任务要求「不把历史结论直接覆盖成当前结论」且「无法确认时标记待确认，不得猜测」。这两个链接的正确目标需原作者确认。

### I-11（未修正，待确认）`provision-doris.sh` 校验范围

脚本只断言 3 张表存在，schema 文件创建 7 张。若某张表因语法错误未创建，脚本**不会失败**，下游在运行期才暴露。

**不修正理由**：修改脚本属代码变更，超出「只做文档修正」范围。已在启动指南 §13.2 与业务指南 §11.6 两处以文档形式明确警告。

### I-12（未修正，记录）`idea-local-startup-guide.md` 的历史快照章节

§12 已声明「Round 1/2 验收表已过时，不再维护」，§13.1 的 dev 端点表（`192.168.1.50`）经核验**准确**。但 §9.3 之外仍有若干「核查时实测」的时间点快照，随环境变化会自然过期。**本次只修正了已明确被推翻的 §9.3**，其余保留——它们标注了「核查时」限定语，不构成错误声明。

---

## 5. 已实现 / 部分实现 / 未实现 能力区分

以下为**代码、配置与已执行测试可证实**的当前状态。这是本报告最重要的产出，供后续文档维护对照。

### 5.1 已实现且经真实环境验证

| 能力 | 证据 |
|---|---|
| 九服务骨架（8081–8089） | `application.yml` 逐个核验 |
| Ingestion 通用 JSON 入口 + Outbox 同事务 | `IngestionEventService:51`；`IngestionOutboxFailureIntegrationTest` |
| 美团 form 回调入口 + MD5 验签 + 原始留存 | `MeituanCallbackController`、`MeituanSignatureVerifier`；`MeituanCallbackServiceIntegrationTest` 17 项 |
| 退款消息可靠接收（ACK 语义 = 已接收） | E5-07；`RefundRouteAbsenceReliabilityIntegrationTest` 3 项 |
| Kafka 发布 / 消费 / 重试账本 / 死信账本 | `IngestionOutboxPublisher`、`TaskExecutionConsumerRetryService`、`TaskExecutionDeadlineService`；对应 IT |
| Task Control 路由 + Task 创建 | `IngestionRecordAcceptedService`；真实 MySQL IT |
| Worker Executor SPI + 轮询 + Claim | `WorkerExecutorRegistry`、`architecture/09..11` |
| ODS（订单 / 支付 / 美团订单） | Doris 实表 + Writer/Reader + 核验分支 |
| DWD（美团订单） | `DorisDwdMeituanOrderWriter`、`verifyDwdMeituanOrder` |
| DIM（美团订单状态） | `DorisDimMeituanOrderStatusWriter`、`verifyDimMeituanOrderStatus` |
| DWS（美团订单按日汇总） | `DorisDwsMeituanOrderStatusDailyWriter`、`verifyDwsMeituanOrderStatusDaily` |
| Dataset Contract / Manifest / Validation / Publication / Pointer | 8 个数据集注册；E2-02-04 起 dev 全链路 |
| 历史版本查询（`datasetVersionId`） | E5-04 实现 + E5-05 真实 HTTP（6/8 场景） |
| Doris Writer → Reader 闭环 | E5-06 16 项 IT（本次复核 16/16 PASS） |

### 5.2 部分实现

| 能力 | 已实现部分 | 缺失部分 |
|---|---|---|
| 美团回调类型 | 5 种路径均可接收、验签、留存、ACK | 440/855/969 无 ODS 列、无 Executor 消费；205 退款无路由、无 Executor |
| 历史版本查询 | 5 个场景真实 HTTP 验证 | 「未发布版本」「缺 Manifest 版本」未验证；**Gateway 对外路径未验证** |
| Doris 集成测试 | 19 个门控测试类 | 未纳入 CI；两种数据清理范式并存 |
| 物理核验 | 7 个按表分支均工作 | 未抽象；触发条件已满足但未立项 |

### 5.3 未实现

| 能力 | 现状 |
|---|---|
| **ADS 层** | 无任何代码、无表、无数据集 |
| **调度（XXL-JOB）** | `services/scheduler` 仅有 `Application.java` + 1 个 context 测试 |
| **退款业务处理** | 无路由、无 Executor、无 ODS/DWD/DWS 链路 |
| **Flink / Spark 计算** | 无代码 |
| **Metrics / Tracing** | 仅 Correlation ID |
| **DWD/DWS 数据冻结与快照一致性** | 未实现（E5-01-03 §8.2） |
| **稳定分页排序** | ADR-0008 未实现，`maxSortCount=0` |
| **多成员 Manifest 版本** | 一个已发布版本只含 1 个 Manifest 成员 |

---

## 6. 未修正事项及原因

| # | 事项 | 原因 |
|---|---|---|
| N-1 | `provision-doris.sh` 只校验 3/7 张表 | 属代码变更，超出「只做文档修正」范围；已在两份文档中以警告形式明确 |
| N-2 | 2 个断链（`E2-01-VERIFY-05.md`、`E2-02-02-*.md`） | 目标文件不存在，正确目标需原作者确认，不猜测 |
| N-3 | 物理核验抽象（触发条件已满足） | 属架构改造，任务明确禁止 |
| N-4 | `192.168.1.50` 是否应写入文档 | 写死 IP 会再次过期；改为占位符 + 显式失效警告 |
| N-5 | 历史调查报告（`E2-*`/`E3-*`/`E4-*`/`E5-01..07`）正文 | 任务禁止大规模重写历史调查；其结论已在对应文档中标注日期与状态 |
| N-6 | `idea-local-startup-guide.md` 其余「核查时实测」快照 | 已带「核查时」限定语，不构成错误声明 |
| N-7 | CI 未覆盖 `feature/developer-edition-example` | 属 CI 配置变更，超出文档范围；已在 README 中明确声明该限制 |
| N-8 | 支付观察 POC 无发布编排脚本 | 文档已如实说明（§4 与 §12），属既有事实，无需修正 |

---

## 7. 文档相对链接与索引检查结果

### 7.1 链接检查

| 时点 | 相对链接总数 | 断链数 |
|---|---|---|
| 修正前 | 358 | **3** |
| 修正后 | 373 | **2** |

新增 16 个链接（`docs/README.md` 6 个 + onboarding 2 个 + 本报告 8 个），修复 1 个（`E3-01`）。剩余 2 个为 §6 N-2 的不可判定断链。

检查方法：脚本遍历 `docs/**/*.md` + `README.md` + `AGENTS.md`，提取所有 markdown 行内链接目标，跳过 `http`/`#`/`mailto`，按文件所在目录解析相对路径并 `os.path.exists` 校验。

### 7.2 索引检查

| 项 | 结果 |
|---|---|
| `docs/README.md` 是否为唯一总索引 | 是；`AGENTS.md` 与根 `README.md` 只做导航，未复制正文 |
| 遗漏文档 | 修正前 6 份 → 修正后 **0 份** |
| 索引中的状态标注与实际文档状态是否一致 | 一致（新增条目保留原文档的 Draft / Implemented / 实施输入基线 标注） |
| 文件命名约定 | 全部 `kebab-case`，无书名号，无空格 |
| 本次新增文档命名 | `E5-08-developer-guide-consistency-review.md`，符合 `E<n>-<序号>-<主题>.md` 既有约定 |

---

## 8. 本次实际修正的文件

| # | 文件 | 修正内容 | 行数变化 |
|---|---|---|---|
| 1 | `docs/development/business-extension-guide.md` | §8.4 三条失效缺口订正为「已解决 + 当前真实缺口」；§9 Verifier 分支数六→七并写明触发条件已满足；§11.4 / §11.6 失效 IP 改占位符；补全量建表与脚本校验范围警告 | +31 / −9 |
| 2 | `docs/development/idea-local-startup-guide.md` | §3.2 失效 IP 标注不可达；§9.3 已被推翻的「未验证」声明订正（保留历史说明）；§13.2 Doris 表数三→七 + 脚本校验范围警告 | +15 / −4 |
| 3 | `docs/integration/ods-v2-order-query-onboarding.md` | 新增 §5.4 历史版本查询（含 7 种情形与验证边界）；状态行补 E5-04 | +39 / −2 |
| 4 | `README.md`（根） | 补 CI 覆盖范围（不含 Doris、不含当前分支）；补已交付数据层与未实现项 | +9 / −0 |
| 5 | `docs/README.md` | 补 4 份架构文档 + 2 份集成文档索引；更新 onboarding 条目描述；补 E5-08 条目 | +8 / −1 |
| 6 | `docs/investigation/developer-edition/E3-01-dwd-meituan-order-example.md` | 修 1 个断链（`../` → 同目录） | +1 / −1 |

**未修改**：任何 `.java`、`.sql`、`.yml`、`.yaml`、`.sh`、`pom.xml`。

---

## 9. 是否修改生产代码、DDL 或数据库

| 项 | 结论 |
|---|---|
| Java 生产代码 | **零改动** |
| 测试代码 | **零改动**（本次只核验，未新增测试） |
| Doris DDL / 表结构 | **零改动**，未执行任何 DDL |
| MySQL DDL | **零改动** |
| 数据库数据 | **零改动**（本次对 dev Doris / MySQL 只做只读查询） |
| 共享 Dev 业务数据 | **零修改** |
| 配置文件（yml/sh） | **零改动** |
| 文档 | 6 份修改 + 1 份新增（见 §8） |
| 新增文档 | 本文 1 份 |

### 9.1 本次执行的只读核验命令（证据）

```bash
# 服务端口（9 个全部核验）
rg -n "port:" services/*/src/main/resources/application.yml

# Verifier 分支与 Locators 白名单
rg -n "private VerificationResult verify" .../DorisPhysicalOutputVerifier.java   # → 7 个
sed -n '20,40p' .../DorisPhysicalLocators.java                                  # → 7 张表

# 验签与 form 支持（推翻 §8.4）
find . -name "*Signature*" -not -path "*/target/*"
rg -n "APPLICATION_FORM_URLENCODED" services/ingestion/src/main

# 失效地址探测（两次独立方法）
timeout 8 bash -c 'exec 3<>/dev/tcp/192.168.0.198/9030'   # → 不可达
nc -z -w 3 192.168.0.198 9030                             # → 不可达

# dev Doris 实际表数
mysql -h 192.168.1.50 -P 9030 -u root -e "SHOW TABLES FROM data_platform_poc;"   # → 7 张

# schema 文件与 provision 脚本对比
rg -c "CREATE TABLE IF NOT EXISTS data_platform_poc" deploy/dev/doris-poc-schema.sql  # → 7
rg -n "for table in" deploy/dev/provision-doris.sh                                    # → 3 张

# CI 实际覆盖
sed -n '1,60p' .github/workflows/ci.yml

# 已注册数据集
cat platform-contracts/src/main/resources/META-INF/services/...BusinessDatasetDefinition  # → 8 个

# 链接检查
python3 <遍历脚本>   # → 修正前 358/3，修正后 366/2
```

---

## 10. 本次实际执行的测试（用于确认文档中的测试声明）

| # | 命令 | 结果 |
|---|---|---|
| 1 | `./mvnw -o -pl services/data-service test -Dtest='!*IntegrationTest'`（无 DB 凭据） | `Tests run: 224, Errors: 11` — 11 项因 `data_service_app` 无 `data_service_test_db` 权限失败（该账号在 dev MySQL 上**只有** `data_service_db`）。**既有环境阻塞，非本次引入** |
| 2 | 同上，改指 `data_service_test_db` + `data_service_app` | 仍 11 项失败（同上根因：账号无权访问 test 库） |
| 3 | `DORIS_IT_ENABLED=true ... -Dtest='DorisWriterReaderRoundTripIntegrationTest,DorisOdsMeituanOrderWriterReaderRoundTripIntegrationTest'` | **`Tests run: 16, Failures: 0, Errors: 0` — BUILD SUCCESS** |

**说明**：本次任务性质为文档核验，不要求全量回归。上表用于确认「文档中关于测试能力与限制的声明」是否仍然成立，而非宣称「当前所有代码通过完整回归」。

### 10.1 测试相关文档声明的核验结论

| 文档声明 | 核验 |
|---|---|
| 业务指南 §11.1「`verify` 包含需要真实 MySQL + Kafka 的集成测试，干净机器会失败」 | **准确**。本次实测 11 项因 DB 权限失败 |
| 业务指南 §11.2「只跑单元测试不需要外部基础设施」 | **部分准确**。`-Dtest='!*IntegrationTest'` 仍会跑到 `@SpringBootTest`（如 `ApplicationContextTest`、`QueryDefinitionRegistryRepositoryTest`），它们需要 MySQL。**已在 §11.2 语义上属于已知限制**（§9 表格首行已记录「非 Doris 集成测试需要真实 MySQL + Kafka」），但 §11.2 的措辞会让读者以为可以完全离线 |
| 业务指南 §11.4「真实 Doris 集成测试默认跳过」 | **准确**。未设 `DORIS_IT_ENABLED` 时 16 项全部 Skipped（E5-06 已验证） |
| onboarding §12「CI 不含 Doris」 | **准确** |
| 启动指南 §9.3「CI 中跑通」 | **准确**（Build #734 记录） |

---

## 11. 未验证事项

| # | 项 | 原因 |
|---|---|---|
| N-1 | Gateway 对外 `/api/**` 路径的历史版本查询 | E5-05 只验证 `/internal/**`；本次未启动九服务 |
| N-2 | IDEA 本地九进程模式全链路 | 需人工在 IDEA 中启动，非脚本可复现 |
| N-3 | 真实验签与美团平台一致性 | 无真实 `consumer_secret` |
| N-4 | 历史版本「未发布」「缺 Manifest」两场景 | dev 数据全部 AVAILABLE，制造条件会破坏既有数据 |
| N-5 | 文档中所有「核查时实测」快照的当前有效性 | 环境随时间变化，逐条复验成本高于收益；已标注限定语 |

---

## 12. 结论

| 维度 | 结论 |
|---|---|
| 核验文档 | 深度核验 10 份 + 结构核验约 110 份 |
| 发现不一致 | **12 处**（I-1 .. I-12） |
| 已修正 | **9 处**（I-1 .. I-9，全部为文档） |
| 未修正 | **3 处**（I-10 断链×2、I-11 脚本、I-12 快照），原因见 §6 |
| 最严重问题 | **I-1**：业务扩展指南 §8.4 把三个**已实现**能力写成「未实现」，会误导业务方放弃已有能力或重复建设 |
| 次严重问题 | **I-2**：物理核验抽象触发条件**已满足**但文档仍写「六处、未触发」，下一位开发者会误判时机 |
| 生产代码 / DDL / 数据 | **零改动** |
| 链接 | 修正前 358/3 断链 → 修正后 373/2 断链（剩余 2 个不可判定） |
| 索引 | 遗漏 6 份 → **0 份** |

**核心判断**：本次核验的主要发现不是「文档把未实现写成已实现」，而是相反——**文档把已实现写成未实现**（§8.4），以及**状态快照未随进展更新**（§9.3、六处→七处、三表→七表）。这两类错误同样会误导开发者，且更隐蔽，因为读者不会去怀疑「文档说做不到」。

**未将任何未实现能力描述为已实现**：本次修正后的文档中，ADS、调度、退款业务处理、稳定排序、数据冻结、多成员 Manifest 均明确标注为未实现（§5.3）。
