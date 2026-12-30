# 文档入口与治理规则

本文档是 `docs/` 下的唯一总索引，负责说明各类文档的归属、权威性、准入规则和加载方式。

## 文档治理规则

1. **唯一权威文档**：同一主题只能有一个当前权威文档。其他材料必须标明为历史记录、评审记录或派生材料，并链接权威文档。
2. **历史记录隔离**：历史调查、讨论纪要、旧方案和评审过程可以保留，但不作为默认开发上下文，也不能覆盖当前权威设计。
3. **新文档准入**：先判断是否有长期知识价值，再决定是否创建文件。新增文档必须通过下文的准入检查；能更新现有文档时，不新建重复文档。
4. **决策状态透明**：使用“已批准 / 提议 / 待验证 / 已废弃”等状态；未批准内容不得写成冻结决策。
5. **先交付后演进**：文档服务于工程实施，不要求所有细节设计完毕才允许开发。先定义足以支撑当前迭代的边界和验收条件。
6. **上下文成本可控**：文档应便于按任务选择性加载。避免在全局规则、索引和多个专题文档中重复正文；原始命令输出、完整依赖树和一次性调查过程不默认进入日常上下文。

## 新文档准入原则

创建任何新文档前，必须依次回答以下问题：

1. **长期价值**：是否包含未来多个迭代仍会使用的知识、稳定决策、必要证据或明确的责任约定？如果只是一次性讨论、临时排查过程或任务执行结果，默认不新建长期文档。
2. **现有归属**：是否已有同主题权威文档、索引或记录可以更新？可以合理更新时，必须优先更新，不另建平行文档。
3. **权威性**：拟新增内容属于权威设计、决策记录（ADR）、阶段/评审记录，还是派生说明？必须明确标注，不得让记录或派生材料看起来像权威规范。
4. **维护责任**：是否明确维护责任、适用范围和更新触发条件？无法说明谁/何时维护的易过期内容，不应成为长期基线。
5. **上下文成本**：是否需要进入默认加载路径？默认只允许 README、AGENTS 和本索引承担导航/全局规则；专题文档按任务加载，历史记录按需追溯。
6. **最小表达**：能否用链接、摘要、表格或证据定位表达，而不复制大段原文、命令输出、依赖树或其他文档内容？

### 准入结论

- **准入**：长期价值明确、现有文档无法合理承载、权威性与维护责任清楚，且上下文成本可控。创建后按目录职责归档，并在必要时更新本索引。
- **不准入**：不创建文件；将结论直接反馈在当前任务结果、PR/Commit 描述或已有文档的适当章节中。
- **待定**：先完成调研并在任务结果中说明候选位置和理由；未经确认不创建新的长期文档。

### 文档内容与 Token 控制

- 正文只保留决策、稳定事实、必要背景、约束、验收标准和证据定位。
- 不将 Maven `dependency:tree`、`effective-pom`、日志、完整 API 响应等原始输出直接粘贴进长期文档；只提取关键结论和可复核的命令/路径/提交引用。
- 不在 AGENTS.md 或 README 中复制专题文档正文；全局文件只保留规则和导航。
- 阶段记录如确有审计或追溯价值，放入 `records/`，标注日期、范围、状态及关联权威文档；默认不进入开发任务上下文。
- 同一事实只在一个权威位置完整维护，其他文档通过相对链接引用。
- 文档过期时优先更新、标记废弃或归档，不通过不断新增“最新版”文件来规避维护。

## 目录职责

| 目录 | 内容 | 默认加载 |
|---|---|---|
| `architecture/` | 当前总体、应用、部署、数据与技术架构权威文档 | 仅架构相关任务 |
| `decisions/` | 已批准及待决策的架构决策记录（ADR） | 涉及决策主题时 |
| `development/` | 工程开发、构建、测试、编码规范 | 开发任务按需 |
| `integration/` | 对外业务接入契约、报文核验记录与脱敏样本 | 接入相关任务 |
| `acceptance/` | 端到端人工验收手册、配置恢复清单等派生操作材料 | 验收执行时 |
| `investigation/` | 调查记录、评审过程、阶段证据（非权威，默认不加载） | 明确需要追溯时 |

> `governance/` 与 `records/` 是**目标**分类，尚未建立；当前治理规则仍由本文件与 `../AGENTS.md` 承载。
> 目录为目标分类；尚未建立或尚无内容的目录不代表相应规范已经完整落地。

## 当前权威入口

### 工程治理

- [工程全局规则](../AGENTS.md)：全局工程约束与协作规则。
- [工程概览](../README.md)：工程定位、架构方向和开发入口。
- [文档治理规则](README.md)：文档索引、权威文档规则、准入流程和上下文加载方式。

### 架构权威文档

| 文档 | 范围 | 状态 |
|---|---|---|
| [新工程总体架构设计 V1.0](architecture/01-overall-architecture.md) | 总体分层、Control Plane / Execution Plane、候选服务边界、技术方向、业务闭环和实施路线 | V1.0 基线 |
| [应用架构设计 V1.0](architecture/02-application-architecture.md) | 逻辑服务职责、数据所有权、REST/Kafka 通信、首期部署单元建议和业务数据链路 | V1.0 基线（部署组合待验证） |
| [部署架构设计 V1.0](architecture/03-deployment-architecture.md) | 首期部署单元、网络分区、持久化、安全、健康检查、扩缩容和演进路径 | V1.0 基线（生产参数待验证） |
| [事件契约与 Kafka 消息规范 V1.0](architecture/04-event-contract-and-kafka.md) | 平台内部事件信封、Kafka Header、Topic 目录、投递语义和 Schema 兼容规则 | ADR-0002 已批准；代码能力按 M1-02 分阶段交付，结果事件 Schema 尚未接线 |
| [数据写入与数据集发布架构专项 V1.0](architecture/05-data-write-and-publication.md) | Worker 输出隔离、Output Manifest、数据集版本、发布可见性与回滚 | Proposed（ADR-0005 未批准）；§19 实现状态快照为 2026-12-11，已过期 |
| [Dataset Publication Control 接口与状态机契约 V1.4](architecture/06-dataset-publication-control-contract.md) | 状态机、内部 REST、MySQL 逻辑持久化模型、发布事务、Doris 物理版本隔离候选与验证矩阵 | Proposed（ADR-0005 未批准）；控制面主链路已实现并有 MySQL 集成测试，Doris 物理链路与 PREPARED 恢复未完成 |
| [Dataset Publication Control MySQL 数据模型详细设计 V1.3](architecture/07-dataset-publication-control-mysql-data-model.md) | 九张逻辑表的字段、唯一约束、索引、幂等、事务/CAS、Flyway 迁移与验收矩阵 | Proposed / 待评审；V1–V14 Flyway 迁移已提交（无 V3/V4，属历史重编号） |
| [Worker Runner Work Item 与 Claim Repository 实施设计](architecture/08-worker-runner-claim-implementation-design.md) | Work Item 持久化、Claim Repository 与租约语义 | Draft（实施前设计，待评审） |
| [Worker Executor SPI 最小实施说明](architecture/09-worker-executor-spi-implementation.md) | Executor SPI 边界与「Executor 不接触数据库」约束 | Implemented；mock 已隔离到 `worker-runtime.executor.mock.enabled`（默认关闭） |
| [Worker Runner Orchestrator 实施说明](architecture/10-worker-runner-orchestrator-implementation.md) | 单项编排流程；不含队列轮询 | Implemented（one-item orchestration） |
| [Worker Runner Polling Loop 与生命周期实施说明](architecture/11-worker-runner-polling-loop-lifecycle.md) | 有界轮询循环、启停与生命周期；需显式开启 | Implemented（opt-in） |

### 决策记录（ADR）

| ADR | 决策主题 | 状态 |
|---|---|---|
| [ADR-0001：首期服务间 HTTP 客户端选型](decisions/ADR-0001-http-client-selection.md) | 内部同步 HTTP 客户端 | Accepted |
| [ADR-0002：平台事件契约与 Kafka 通信标准](decisions/ADR-0002-event-contract-and-kafka-standards.md) | 事件信封、Header、Schema、Topic 与 Key | Proposed |
| [ADR-0003：Kafka 消息可靠性与消费治理](decisions/ADR-0003-kafka-delivery-reliability-and-consumer-governance.md) | 投递、Outbox/Inbox、重试、DLT、消费组治理 | Proposed |
| [ADR-0004：任务执行权与结果裁决](decisions/ADR-0004-task-execution-authority-and-result-fencing.md) | 执行权、fencingToken 与结果接受 | Proposed |
| [ADR-0005：数据集写入与发布协议](decisions/ADR-0005-dataset-write-and-publication-protocol.md) | 写入隔离、Manifest、数据集版本、Published Pointer 与回滚 | Proposed |
| [ADR-0006：Worker Runtime 执行领取与 Runner 生命周期](decisions/ADR-0006-worker-runtime-execution-claim-and-runner-lifecycle.md) | Worker 本地 Claim、Runner 生命周期、恢复与 Executor SPI | Proposed |
| [ADR-0007：查询执行超时与取消边界](decisions/ADR-0007-query-execution-timeout-and-cancellation.md) | 查询预算、前置解析限时、Reader 超时/取消、资源回收与 API 错误语义 | Proposed（Definition JDBC Statement 限时已实现；连接池预算、真实 Reader 取消与 504 未完成） |
| [ADR-0008：Dataset Read Contract 唯一键与稳定分页排序语义](decisions/ADR-0008-dataset-unique-key-and-stable-pagination-ordering.md) | 逻辑对象唯一键、完整唯一性验证、稳定全序与分页快照固定 | Proposed；Schema 与实现设计评审中，稳定分页能力未实现 |
| [ADR-0009：Pipeline 定义与不可变版本管理](decisions/ADR-0009-pipeline-definition-and-immutable-versions.md) | Pipeline Definition、不可变快照、版本生命周期及 Task Control 精确版本引用 | Accepted；实现待完成 |

Proposed 表示待评审批准，不代表已经冻结或实现。ADR 状态变化时同步更新本表。

### 专题评审记录（非权威，按需加载）

**ADR-0008 完整评审演进（第 1–10 轮）**：同一决策的连续评审过程，按轮次顺序阅读；第 8–10 轮为最新结论。

- 第 1 轮 [架构审查](investigation/adr-0008-review-round-01.md)、第 2 轮 [复审](investigation/adr-0008-review-round-02.md)、第 3 轮 [复审](investigation/adr-0008-review-round-03.md)、第 4 轮 [复审](investigation/adr-0008-review-round-04.md)、第 5 轮 [复审](investigation/adr-0008-review-round-05.md)、第 6 轮 [复审](investigation/adr-0008-review-round-06.md)、第 7 轮 [复审](investigation/adr-0008-review-round-07.md)
- [ADR-0008 第 8 轮 MySQL Schema 与 Migration 准入设计](investigation/adr-0008-review-round-08.md)：Candidate / Obligation / Evidence 的增量 Schema、复合约束和迁移验收草案。
- [ADR-0008 第 9 轮 MySQL 复合约束可实现性审查](investigation/adr-0008-review-round-09.md)：复合外键 NULL 语义、Contract Digest 绑定、CHECK 三值逻辑及 DDL 失败恢复边界。
- [ADR-0008 第 10 轮 Migration 实施设计包](investigation/adr-0008-review-round-10.md)：逐表字段规格、复合键/FK、CHECK discriminator、候选 Migration 拆分、部署回滚边界及隔离 MySQL 验收矩阵。
- 前置调查：[查询分页排序稳定性审查](investigation/query-pagination-stability-review.md)、[分页稳定排序键契约方案比较](investigation/query-pagination-key-contract-options.md)。

**Doris 适配专项调查（4 份，非权威）**

- [流式装载与发布边界](investigation/doris-adapter/01-stream-load-and-publication-boundary.md)、[物理版本隔离方案比较](investigation/doris-adapter/02-physical-version-isolation-options.md)、[物理版本隔离 POC 规格](investigation/doris-adapter/03-physical-version-isolation-poc-spec.md)、[数据集版本快照语义](investigation/doris-adapter/04-dataset-version-snapshot-semantics.md)。

**U03 与历史基线核验**

- [U03 Platform Management MySQL 本地验证记录](investigation/round-01/U03-platform-management-mysql-local-verification.md)：首次 BLOCKED、第二次续跑实际执行的完整证据。
- [b0-01 业务开发就绪度核验](investigation/b0-01-business-development-readiness.md)：2026-12-21 只读核验，含 `contracts.ApiError` 零使用等结构性缺口清单。

### 工程开发权威文档

- [业务扩展开发指南](development/business-extension-guide.md)：新增业务数据源、数据类型、Executor、Writer/Reader、Dataset Contract、Query Definition 的标准扩展路径、发布查询流程、已知限制与本地构建测试方法。新增业务以 `platform-contracts-example` 与专用 Controller → `IngestionEventService.ingest()` 为准。
- [工程结构与 Maven 模块设计 V1.0](development/01-engineering-structure.md)：Monorepo 目录、共享模块、九个应用模块、依赖规则、测试与构建约定。
- [工程骨架初始化记录 V1.0](development/02-engineering-skeleton.md)：初始 Maven 模块、九个应用启动入口、技术基线，以及构建、进程健康检查、Compose 运行和 CI 验收结果。
- [IDEA 本地启动指南（九服务）](development/idea-local-startup-guide.md)：派生说明。九个服务的启动类、Maven module、默认 Profile、端口、必需环境变量、启动顺序、IDEA Run/Compound 配置方案、local/dev 环境切换、健康检查与故障排查。端口与变量以各服务 `application*.yml` 为准，本文只做汇总。环境文件说明见 [`deploy/environments/README.md`](../deploy/environments/README.md)。

### 业务接入文档

- [ODS v2 订单查询业务接入指南](integration/ods-v2-order-query-onboarding.md)：经 Gateway + API Key 查询已发布订单数据的接口契约、参数、错误码与 curl 示例，含 E5-04 历史版本查询（`datasetVersionId`）。对应当前代码实现，供业务开发人员直接使用。
- [美团外卖首期接入契约与实施边界](integration/meituan-waimai-ingestion.md)：美团回调路径、字段、验签与幂等边界的接入基线（部分字段待真实报文核验）。
- [淘宝闪购 217 接入契约与实施边界](integration/taobao-shangou-ingestion.md)：淘宝闪购 217 订单生效通知的 JSON/`message` 二次解析、MD5 大写验签、ACK 与观察级 ODS 边界；§7 为独立 getOrder 查询 ODS；§8 为退款商品累计快照查询（23/25/33/35/37/39，需 217 锚点）；§9 为订单头 DWD（`DATA_TRANSFORM`）；§10 为订单商品明细 DWD（`DATA_TRANSFORM`）。Dev E2E 证据定位见该文 §5 / §5.1 / §8 / §9 / §10；真实平台验签与真实 OpenAPI 未验证；无脱敏真实样本。不另建淘宝验收手册。
- [富友订单推送接入契约与实施边界](integration/fuiou-order-push-ingestion.md)：`POST /order/store-push`、MD5(secret+去掉 keySign 的原文)、ACK `resultCode=000000/999999`、观察级 ODS（`ods-fuiou-order-push-v2`）。保留 `orderType=01/02/03` 原始值，不映射堂食外卖收银。§7 为候选订单头 DWD（`DATA_TRANSFORM` `fuiou-dine-in-candidate-order-type-01`，堂食语义 UNCONFIRMED）。Dev E2E 证据定位见该文 §6 / §7；真实富友平台验签未验证。不另建富友验收手册。
- [富友支付推送接入契约与实施边界](integration/fuiou-payment-push-contract.md)：`POST /payment/store-push`、独立 `sourceId=fuiou-payment-push`、观察级 ODS；支付/退款来源事实与历史原支付引用见该文 §10–11（2026-12-29 Dev E2E `DEV_E2E_ACCEPTED`）。证据等级 `SYNTHETIC_TEST`；真实富友平台验签未验证。不另建支付验收手册。
- [京东 newOrder 接入契约与实施边界](integration/jd-new-order-ingestion.md)：`POST /jd/djsw/newOrder`、Form + 可选 AES、MD5 大写验签、验签失败仍成功 ACK、观察级 ODS；§8 为独立 `order/es/query` ODS；§9 为订单头 DWD（`DATA_TRANSFORM`）。Dev E2E 证据定位见该文 §6；真实京东平台验签与真实 OpenAPI 未验证。不另建京东验收手册。
- [美团外卖回调报文核验](integration/meituan-waimai-payload-analysis.md)：回调样本报文的逐字段核验记录。
- 脱敏样本：[样本说明](integration/samples/meituan/README.md)、[样本清单与缺口](integration/samples/meituan/manifests/sample-inventory.md)、[支付样本说明](integration/samples/meituan/payment/README.md)。12 份 `.form` 被 5 个 ingestion 测试类直接读取，属测试证据，不得删除。

### 端到端验收与派生操作材料

- [美团订单端到端人工验收操作手册](acceptance/meituan-order-e2e-manual.md)：派生操作手册。**当前编制基线** HEAD `dbb5a6b92`（2026-12-29 §A：Dev E2E + 分层 IT + 全仓 Maven 未通过）。2026-12-24 `b85761f0` 步骤为历史。路径与字段以 [美团外卖接入契约](integration/meituan-waimai-ingestion.md) 及当前代码为准。真实美团验签仍为 UNVERIFIED。
- [美团订单 Dev 环境配置恢复清单（E5-10）](acceptance/meituan-order-dev-configuration-recovery.md)：五项配置阻塞的性质、影响面与恢复顺序。
- [美团订单 Dev 环境配置恢复与验收执行 Checklist（E5-11）](acceptance/meituan-order-dev-configuration-execution-checklist.md)：逐项命令 → 预期结果 → 通过标准。与 E5-10 内容部分重叠，以本文件的执行步骤为准。
- [代码注释中文化最终验收报告](acceptance/code-comment-chinese-localization-final-report.md)：跨 5 批次、137 文件的批量注释治理验收证据与提交边界。

### 待建立的架构专项

- 数据架构：业务概念模型、数据流、分层模型、物理模型和质量规则仍需建立；数据写入与数据集发布已有独立提议专项，见 [数据写入与数据集发布架构专项 V1.0](architecture/05-data-write-and-publication.md)。
- 技术契约专项：API 契约和 Task Control 状态机仍待建立。Kafka 消息规范已有提议稿，见 [事件契约与 Kafka 消息规范 V1.0](architecture/04-event-contract-and-kafka.md)；该稿尚未批准，也尚未实现。

### 调查记录（非权威，默认不加载）

**Developer Edition 规划与阶段审计（DE-* 系列，按阶段顺序）**

- [DE-AUDIT-02 最新基线完整功能差距审计](investigation/developer-edition/DE-AUDIT-02-latest-baseline-feature-gap-assessment.md)、[DE-AUDIT-03 正式业务开发与生产上线缺口审计](investigation/developer-edition/DE-AUDIT-03-business-and-production-gap-assessment.md)：两轮完整能力盘点与缺口分级。
- [DE-S0-VERIFY-01 当前基线快速核验](investigation/developer-edition/DE-S0-VERIFY-01-current-baseline-verification.md)、[DE-P0-02 业务开发就绪度复核](investigation/developer-edition/DE-P0-02-business-development-readiness-assessment.md)、[DE-REVIEW-01 实施计划质量审查](investigation/developer-edition/DE-REVIEW-01-plan-quality-review.md)。
- [DE-PLAN-01 纠偏与最小实施计划](investigation/developer-edition/DE-PLAN-01-corrected-minimal-implementation-plan.md)：状态 Draft，部分内容已被 DE-EXAMPLE-P1 取代。
- [DE-EXAMPLE-01 美团端到端业务开发规划](investigation/developer-edition/DE-EXAMPLE-01-plan.md)：**部分内容已被取代**（`WAREHOUSE_TRANSFORM` 命名、Executor 直连数据库描述），当前落点为 DE-EXAMPLE-P1。
- [DE-EXAMPLE-P1 Example 规格冻结](investigation/developer-edition/DE-EXAMPLE-P1-specification.md)：E1–E6 的可执行规格，是 DE-EXAMPLE 系列的当前权威记录（非架构权威）。
- DE-P0-01 发布链路执行序列：[VERIFY](investigation/developer-edition/DE-P0-01-VERIFY.md) → [RESUME-01](investigation/developer-edition/DE-P0-01-RESUME-01.md) → [WORKER-01](investigation/developer-edition/DE-P0-01-WORKER-01.md) → [PUBLISH-01](investigation/developer-edition/DE-P0-01-PUBLISH-01.md) → [PUBLISH-02](investigation/developer-edition/DE-P0-01-PUBLISH-02.md) → [PUBLISH-03](investigation/developer-edition/DE-P0-01-PUBLISH-03.md)。

- [E2-01 美团专属 ODS 示例执行记录](investigation/developer-edition/E2-01-meituan-ods-execution-record.md)：2026-12-22 E2-01 的实际交付范围、两个阻断决策、列集与规格的差异、真实测试结果与未验证环节。
- [E2-01 VERIFY-09 原始报文证据链核验](investigation/developer-edition/E2-01-VERIFY-09-raw-payload-evidence-audit.md)：2026-12-23 只读核验美团原始报文留存与 ODS 追溯链。结论：留存机制正确，但从未在真实回调上端到端验证。
- [E2-01 VERIFY-10 PII 安全治理核验](investigation/developer-edition/E2-01-VERIFY-10-pii-security-governance-audit.md)：2026-12-23 只读核验 PII 存储、访问控制与生命周期。结论：13 个 PII 字段在 MySQL 明文重复三处，无认证、无审计、无 TTL。
- [E2-01 VERIFY-11 PII 安全架构设计](investigation/developer-edition/E2-01-VERIFY-11-pii-security-architecture.md)：2026-12-23 最小安全架构提案（未实施），含服务身份认证、数据生命周期分层、DB 权限模型与 A/B/C 实施分级。
- [E2-01 SEC-01 服务身份认证实施](investigation/developer-edition/E2-01-SEC-01-service-authentication-implementation.md)：2026-12-23 Worker → Ingestion 专用令牌、认证授权与访问审计的实现与测试结果。含 HEAD 缺陷已由 SEC-03 修复的说明。
- [E2-01 SEC-02 安全实现审查](investigation/developer-edition/E2-01-SEC-02-security-implementation-review.md)：2026-12-23 对 SEC-01 的只读代码审查。发现 P0（HEAD 认证绕过），已由 SEC-03 修复；保留审查时的历史判断。
- [E2-01 SEC-03 HEAD 认证边界修复](investigation/developer-edition/E2-01-SEC-03-head-authentication-boundary.md)：2026-12-23 修复 HEAD 绕过认证与授权的问题（路径匹配即认证，非 GET 返回 405），10 项测试通过。
- [E2-01 SEC-04 文档同步与提交前核验](investigation/developer-edition/E2-01-SEC-04-document-sync-and-commit-readiness.md)：2026-12-23 同步 SEC-01/02/03 文档、沉淀「认证过滤不得按 HTTP 方法放行」通用约束，并给出建议提交分组。
- [E2-02-01 美团 E2E 前置核验](investigation/developer-edition/E2-02-01-meituan-e2e-prerequisites.md)：2026-12-23 只读核验令牌配置、路由、Runner 与执行入口，识别 4 个阻塞项。
- [E2-02-03 美团 ODS 输出契约修复](investigation/developer-edition/E2-02-03-meituan-ods-output-contract-fix.md)：2026-12-23 定位 `item_count` 类型与解析器文本约定不一致，改为 String；补充「Executor 真实输出→生产解析器」契约测试。
- [E2-02-04 美团 ODS 端到端验证](investigation/developer-edition/E2-02-04-meituan-ods-e2e-verification.md)：2026-12-23 真实 dev 环境全链路 PASS（回调→Ingestion→Kafka→Task Control→Worker→Doris→Manifest→Validation→Publication→Pointer→Data Service），含全部关键 ID。
- [E2-02-05 美团 ODS Example 收尾](investigation/developer-edition/E2-02-05-meituan-ods-example-closeout.md)：2026-12-23 E2-02 交付摘要、两个配置项的定性与处理结论、交接 E3 的注意事项。
- [E3-01 订单 DWD 最小可运行示例](investigation/developer-edition/E3-01-dwd-meituan-order-example.md)：2026-12-23 DWD 订单模型（26 列）、ODS→DWD 转换、新增 ODS 单行读取能力，含 dev 真实写入证据。
- [E3-01-02 ODS 契约修复与 DWD 发布闭环](investigation/developer-edition/E3-01-02-ods-contract-fix-and-dwd-publication.md)：2026-12-23 修复 4 个金额字段的 JSON 字符串契约；补齐 DWD Dataset/Contract/Reader，Publication 与 Data Service 查询贯通。
- [E3-01-03 非 NULL 金额端到端验证](investigation/developer-edition/E3-01-03-non-null-cent-e2e-verification.md)：2026-12-23 四个金额字段非 NULL 时完整往返 ODS→DWD→查询，闭合 L5 遗留项。
- [E4-01 订单 DIM 最小实现](investigation/developer-edition/E4-01-dim-meituan-order-status.md)：2026-12-23 订单状态维度（14 列）；说明为何门店维被真实数据否决；dev 实测两分支并贯通发布与查询。
- [E5-01-01 订单 DWS 现状核验与最小实现设计](investigation/developer-edition/E5-01-01-order-dws-current-state-and-minimal-design.md)：2026-12-23 只读核验 DWS 完全未实现；实测 DWD 5 行仅 2 单（同一 ODS 行被 4 次重复转换）；选定「按日状态汇总」最小场景并给出 DDL、聚合口径、Executor/Writer 方案、复用清单、测试与 Dev 验收方案及 12 项风险。状态：设计建议，未实施。
- [E5-01-02 订单 DWS 方案评审与实施准备](investigation/developer-edition/E5-01-02-order-dws-implementation-review.md)：2026-12-23 对 E5-01-01 的正式评审。逐项决策五个开放问题（新增 `dws-window://` 输入通道；统计日改为 Asia/Shanghai；宽表；必须先补跨状态样本；批准物理核验第 6 次复制）；给出 17 列零可空列最终模型、时区边界换算、五级去重排序键、`source_evidence_digest` 精确算法与期望值、12 新增 + 7 修改的最小清单、测试与 Dev 验收方案；更正指南 §5.1.1 的五个虚构类与 §9「三处」为「五处」的文档漂移。状态：评审结论，未实施。
- [E5-01-03 订单 DWS 最小实现与真实运行验收](investigation/developer-edition/E5-01-03-order-dws-minimal-implementation.md)：2026-12-23 实现订单按日状态汇总 DWS（17 列零可空列）并完成 dev 端到端验收。真实 Ingestion 链路产生跨状态回调/重复回调/UTC 边界样本；DWS 实表计数与纯 Python 独立重算逐字段相等；`source_evidence_digest` 三组与独立期望值一致；Manifest→Validation（第 6 个 Verifier 分支）→Publication→Pointer→Data Service 查询贯通。含 Doris 集成测试未执行、DWD 数据未冻结、单版本单成员等限制说明。
- [E5-02 美团订单完整业务示例架构复盘](investigation/developer-edition/E5-02-meituan-order-example-architecture-review.md)：2026-12-23 只读复盘「外部回调→Data Service 查询」全链路。结论：24 项平台通用能力中 22 项新增业务零改动；业务专属能力 24 组，其中 12 组物理位于平台服务内但仅 2 处构成真实耦合（`DorisPhysicalOutputVerifier` 与 4 个 Reader）。发现 P0：`max claim_generation → max task_id` 去重规则跨 task 不可比、`task_id` 为随机 UUID，且受治理查询只读单 Manifest 成员，该规则不可实施。P1：历史版本不可查（Pointer 单值致按日数据集每次发布覆盖前一天）、退款回调无路由致 ACK 后丢事件、物理校验缺扩展点（第 7 次复制在即，Reader 为第 4 份 schema 副本）。架构分离结论：延后实施，按量化触发条件只抽 `PhysicalOutputVerifierPlugin`，不拆模块、不建 SDK。
- [E5-03 订单 DWS 去重规则订正](investigation/developer-edition/E5-03-order-dws-dedup-rule-correction.md)：2026-12-23 按 E5-02 P0-1 完成契约与文档订正。从 DWS DDL 注释（`deploy/compose/doris` 与 `deploy/dev` 两份）、`DwsMeituanOrderStatusDailyRow` Javadoc 与 `CompatibilityDeclaration` 中删除 `max claim_generation → max task_id` 去重指令，统一改为「`claim_generation` 不可跨 work_item 比较、随机 UUID `task_id` 不构成时间序、当前无可靠跨独立运行结果排序依据、受治理查询只消费单个 Manifest 成员且不做多行去重、不得把任一行描述为最新有效结果」。未改 SQL 查询逻辑、Java 运行逻辑、表结构、数据库，未引入新排序机制。历史记录中的旧规则保留原文并标注作废。
- [E5-04 历史数据集版本查询能力最小实现](investigation/developer-edition/E5-04-dataset-historical-version-query.md)：2026-12-23 按 E5-02 P1「历史版本不可查」完成最小实现。根因是解析入口以 `dataset_published_pointer` 单值行为驱动源，而非数据缺失。核验确认 `dataset_version` + `dataset_publication`(COMMITTED/committed_at) + `dataset_output_manifest` 已完整保留历史版本的契约、Manifest 与物理定位证据，故**未改数据库结构、未改 Pointer 单值设计、未改提交流程、未改默认查询语义**。新增可选 `datasetVersionId`（Platform Management `published-version` 查询参数、Data Service 查询请求体字段与两个读取解析 GET）。版本不存在/未发布/跨 Dataset/缺 Manifest 均明确失败且不回退当前版本，错误码可区分。含真实 MySQL 7 项集成测试、Data Service 21 项新增测试与全量回归，并对 dev 真实数据做只读解析验证（历史 DWD/DWS 物理行与当前版本确实不同）。未执行九服务真实 HTTP 端到端。
- [E5-05 历史版本查询真实 HTTP 验收](investigation/developer-edition/E5-05-historical-version-http-acceptance.md)：2026-12-23 对 E5-04 的 `datasetVersionId` 做真实服务 HTTP 验收（仅启动 platform-management:8083 与 data-service:8089）。8 个场景中 6 个通过：默认查询当前版本、显式当前版本与默认响应**字节级一致**（1409/1409/7080 字节）、显式历史版本真实返回历史数据（`stat_date` 由 2026-12-24 变 2026-12-23、`dwd_row_count` 由 1 变 7）、DWD 上复验「v2 已发布 v1 仍可查」、不存在版本与跨 Dataset 版本均返回同一个 404 `DATASET_VERSION_NOT_FOUND`（不泄露存在性）、空白版本 400。用 Manifest `physicalLocator` ↔ Doris Claim 四元组交叉验证查询结果确属指定版本。**未验证**「未发布版本」与「缺 Manifest 版本」两个场景：Dev 中 7 个版本全部 AVAILABLE 且各有 1 条 COMMITTED PUBLISH、8 个 Manifest 成员数全部匹配，制造测试条件会破坏既有数据，故如实标注为未覆盖。零源码改动、零 DDL、零数据写入，Pointer 与版本数前后逐字节相同。
- [E5-06 Doris Writer / Reader 集成测试补齐](investigation/developer-edition/E5-06-doris-writer-reader-integration-tests.md)：2026-12-23 在现有测试体系内补齐 Doris Writer → Reader 的真实闭环集成测试，未改生产代码、DDL 或数据。新增 2 个 `DORIS_IT_ENABLED` 门控测试类共 16 项（`poc_events` 9 项 + `ods_meituan_order` 7 项），覆盖正常写入并读取、多行、字段映射与类型、NULL 列（含 NULL vs 0）、空结果与缺失行、完整 Claim 四元组物理定位、证据漂移与连接失败异常；全部在 `192.168.1.50:9030/data_platform_poc` 真实执行并通过。隔离靠每次运行的新 `task_id` + `finally` 精确清理，实测零残留、未改动既有 9 行数据。**未闭合**：DWS 写入幂等/内容冲突路径仍无自动化 IT（E5-01-03 §7.4 N1 部分保留）；既有 `DorisMeituanOrderWriterAdapterIntegrationTest` 与 11 项 data-service 上下文测试因 MySQL 测试库凭据缺失失败，已证明为既有环境阻塞。唯一结构性改动为 `data-service` 的 `test` 作用域 `worker-runtime-service`（`classes` classifier）依赖，沿用 `ingestion` 先例。
- [E5-07 退款遗留链路可靠性核验](investigation/developer-edition/E5-07-refund-message-reliability-review.md)：2026-12-24 只读核验 `meituan-waimai-refund` 从接收到最终处置的完整链路。结论：**未发现静默丢失风险** —— ACK 严格晚于 `ingestion_record` + `ingestion_event_outbox` 同事务提交，所有失败路径返回 `{"data":"fail"}`；退款因 `sourceId=meituan-waimai-refund` 无路由而在 Task Control 确定性失败（`INGESTION_SOURCE_ROUTE_NOT_CONFIGURED`），经 5 次重试进入 DLT，`task_execution_consumer_retry`（`last_error_code`/`first_failed_at`/`DLT_PENDING`）与 `task_execution_dead_letter`（`CONFIRMED` + broker offset）三重可追踪。**订正 E5-02 G-1**：原文「业务事件丢失」不准确，应为「业务不可用但事件已可靠留存」，故其建议的「未支持类型不 ACK」并非必要。缺口（非静默丢失）：无退款路由/Executor、DLT Topic 无代码消费方、两个账本无 HTTP 查询入口、ACK 语义为「已接收」而非「已处理」。含 111 项真实 MySQL 测试全部通过，其中 3 项为本次新增的 `RefundRouteAbsenceReliabilityIntegrationTest`。零生产代码、零 DDL、零业务数据改动。**2026-12-25 后续变更**：美团退款接入实现已移除（退款路径现返回 `MEITUAN_CALLBACK_PATH_UNSUPPORTED`），该测试类随之删除；本文作为历史证据保留。
- [E5-08 Developer Edition 开发手册一致性核验](investigation/developer-edition/E5-08-developer-guide-consistency-review.md)：2026-12-24 核验开发手册与真实实现的一致性（深度核验 10 份 + 结构核验约 110 份）。发现 12 处不一致，修正 9 处（全部为文档），3 处仅记录。**最严重发现是「已实现写成未实现」**：业务扩展指南 §8.4 曾声称「只接受 JSON」「没有验签」「美团 form 回调无法接入」，三项均已实现（`MeituanCallbackController`、`MeituanSignatureVerifier`、`MeituanNotifyType`）。其余修正：物理核验分支六→七且抽象触发条件**已满足**、失效 Doris 地址 `192.168.0.198` 改占位符、启动指南「Worker/Doris/发布链路未验证」订正、Doris 表数三→七、onboarding 补 E5-04 历史版本查询（含 5 已验/2 未验/Gateway 未验的边界）、根 README 补 CI 不含 Doris 且不覆盖当前分支、索引补 6 份遗漏文档、修 1 个断链。含已实现/部分实现/未实现的完整能力区分。零生产代码、零 DDL、零数据改动。
- [E5-09 Developer Edition 阶段成果与剩余缺口盘点](investigation/developer-edition/E5-09-developer-edition-stage-assessment.md)：2026-12-24 基于代码、测试、只读环境探测与 E5-01..E5-08 结论的阶段性盘点。34 项能力总表（已实现 18 / 部分实现 5 / 未实现 10 / 未验证 1）；本次实际执行并取得 276 项测试通过证据（contracts 202 + worker 执行器 58 + 真实 Doris 闭环 16）；只读实测 MySQL 8.0.46、Nacos 2.5.1（默认口令返回 `globalAdmin`）、Doris `4.0.7-rc02`（`root@'%'` 空密码）、Kafka 匿名 Metadata 成功。**PhysicalOutputVerifierPlugin 决策为 C：等第二类业务出现后抽取，并以「再新增第 8 张按表核验表」作为强制前置门禁**。识别 9 项环境安全风险，其中 P0 四项（内部写端点免认证且服务绑定 `0.0.0.0`、Doris 空密码、Nacos 默认口令、Kafka 无 ACL）。下一阶段推荐 5 项任务，第一项为「内部端点认证边界 + 服务绑定收敛」。零生产代码、零 DDL、零数据、零配置、零凭据改动。
- [P1-A4 正式关闭与美团业务示例阶段复盘](investigation/developer-edition/P1-A4-closeout-and-meituan-example-review.md)：2026-12-26 将 P1-A4（ADS Dataset 登记及真实端到端发布）状态登记为 **COMPLETED**，HEAD `dc84341a`，26 项自动化断言全 PASS，源码/DDL/数据库改动为零；三个未执行项（Gateway API、XXL-JOB 调度、同 Claim 重试幂等）如实标注 NOT EXECUTED。同时做只读架构复盘：订单主链路 ODS→DWD→DIM→DWS→ADS 五层真实闭环成立，退款/调度/多日趋势仍缺。识别 5 处侵入点，唯一必须分离项是 `OdsRowReference` 在平台契约模块硬编码 `ods_meituan_order` 表名（`DorisPhysicalLocators` 已改为插件注册表派生，不再构成侵入）；6 个 Executor 零数据库注入。**遗留问题独立登记 4 项**：G-1 Gateway 验收、G-2 XXL-JOB 调度、G-3 同 Claim 重试幂等、G-4 DWS QueryDefinition v2 与已发布 v1 Dataset Version 契约绑定冲突（v1 查询正常，ADS 不受影响，均不属 P1-A4 失败）。零代码、零 DDL、零配置、零 Git 提交。
- [trade-flow 生产证据 V1](investigation/production-evidence/README.md)：2026-12-06 对旧系统的只读调查记录。结论带证据状态，不能当作 V2 架构基线。日常开发不要默认加载该目录。
  - 分册（按主题）：[证据清单](investigation/production-evidence/01-existing-evidence-inventory.md)、[部署拓扑](investigation/production-evidence/02-production-deployment-topology.md)、[Nacos 现状](investigation/production-evidence/03-nacos-production-state.md)、[消息中间件](investigation/production-evidence/04-message-middleware-production-state.md)、[Flink CDC](investigation/production-evidence/05-flink-cdc-production-state.md)、[端到端血缘](investigation/production-evidence/06-end-to-end-data-lineage.md)、[订单规则](investigation/production-evidence/07-order-business-rules.md)、[支付规则](investigation/production-evidence/08-payment-business-rules.md)、[退款规则](investigation/production-evidence/09-refund-business-rules.md)、[优惠与金额](investigation/production-evidence/10-promotion-and-amount-rules.md)、[真实生命周期案例](investigation/production-evidence/11-real-business-lifecycle-cases.md)、[MySQL 数据盘点](investigation/production-evidence/12-mysql-production-data-inventory.md)、[Doris 数据盘点](investigation/production-evidence/13-doris-production-data-inventory.md)、[同步与质量](investigation/production-evidence/14-data-sync-and-quality.md)、[调度与恢复](investigation/production-evidence/15-scheduler-and-recovery.md)、[幂等与异常](investigation/production-evidence/16-idempotency-and-exception-handling.md)、[监控与性能](investigation/production-evidence/17-monitoring-and-performance.md)、[下游依赖](investigation/production-evidence/18-downstream-dependencies.md)、[运维与安全](investigation/production-evidence/19-production-operations-and-security.md)、[V2 能力差距](investigation/production-evidence/20-v2-capability-gap-analysis.md)、[V2 开发优先级](investigation/production-evidence/21-v2-development-priorities.md)、[最终报告](investigation/production-evidence/22-final-investigation-report.md)、[美团协议审计](investigation/production-evidence/38-meituan-protocol-and-payload-audit.md)、[京东外卖协议审计](investigation/production-evidence/39-jd-waimai-protocol-and-payload-audit.md)、[淘宝闪购协议审计](investigation/production-evidence/40-taobao-shangou-protocol-and-payload-audit.md)、[POS 堂食协议审计](investigation/production-evidence/41-pos-dine-in-protocol-and-payload-audit.md)、[渠道接入证据对比](investigation/production-evidence/42-channel-integration-evidence-comparison.md)、[富友生产订单回调探测](investigation/production-evidence/43-fuiou-production-order-payload-probe.md)、[总清单](investigation/production-evidence/manifest.md)。
- [现存业务数据系统全景调研 R1–R6](investigation/legacy-system-survey/README.md)：2026-12-25 对 `trade-flow` + `ruoyi-ois` 与生产只读 MySQL / Doris 的现状调研，六份材料覆盖全景架构、四渠道接入、Doris 模型、业务规则与统一模型、指标字典与血缘、与 Developer Edition 的能力差距。只读，未改代码/DDL/数据；不代表业务架构分离方案。
  - 分册：[R1 全景架构](investigation/legacy-system-survey/R1-existing-system-architecture.md)、[R2 四渠道接入](investigation/legacy-system-survey/R2-four-channel-ingestion-inventory.md)、[R3 Doris 数据模型](investigation/legacy-system-survey/R3-doris-data-model.md)、[R4 业务规则与统一模型](investigation/legacy-system-survey/R4-business-rules-and-unified-model.md)、[R5 指标字典与血缘](investigation/legacy-system-survey/R5-metric-dictionary-and-lineage.md)、[R6 能力差距](investigation/legacy-system-survey/R6-capability-gap-vs-developer-edition.md)。
- [现存系统与 Developer Edition 架构分离评估](investigation/legacy-system-survey/architecture-separation-assessment.md)：2026-12-25 基于 R1–R6 与 DE 当前真实代码的架构对照。结论：**当前不具备业务架构分离条件**。识别 4 处业务侵入平台核心（I-1 业务 SQL 在 `worker-runtime`、I-2 按表核验分支、I-4 共享模块 46% 业务文件、I-6 平台配置类装配业务 Writer）、6 项硬前置、6 个已在用的 SPI。只做分析，未改任何代码/DDL/配置，未新建 SDK/SPI，不影响美团 Example 计划。**注：该报告 I-2/I-3/I-4 已于 2026-12-25～26 修复，ADS 已实现，详见下方清理审计 §0。**
- [Developer Edition 全工程清理审计](investigation/legacy-system-survey/engineering-cleanup-audit.md)：2026-12-26 HEAD `dc84341` 的只读清理审计。A 可删 3 / B 需验证 13 / C 合并更新 8 / D 必须保留 22 / E 暂不处理 10；**300 个 main 类中真正死代码为 0**。识别 4 处文档硬矛盾（含 `business-extension-guide.md:558` 与 `:695` 自相矛盾）、68 份未索引文档、9 个被 10+ 份文档引用但未入库的临时脚本。含 5 批清理计划与每批验收命令。只读，未删改任何文件。
- [S5-01 真实 Doris E2E CI 建设可行性评估](investigation/s5-01-doris-e2e-ci-feasibility.md)：2026-12-19 对「是否将真实 Doris E2E 纳入 CI」的只读评估。状态 Proposed，仅给出建议与前置风险，未实施 CI 改造，不代表已批准的 CI 方案。

## 文档新增检查

新增文档前，按“新文档准入原则”完成判断。至少记录：
- 长期价值与创建原因；
- 现有文档无法承载的理由；
- 文档类型（权威/决策/记录/派生）和主题归属；
- 维护责任及更新触发条件；
- 是否需要进入本索引，以及是否会增加默认上下文成本。

若准入结论为“不准入”，不得为了形式完整而创建文件。

## 维护责任

工程负责人维护本索引与文档分类；各主题负责人维护对应权威文档。目录和责任人未正式指定前，不得虚构具体个人或团队。
