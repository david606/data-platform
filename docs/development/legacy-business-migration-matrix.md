# 旧系统业务迁移矩阵

> 文档类型：**工程开发派生文档**（迁移规划依据）。不是架构权威文档，不冻结架构决策，不替代 `docs/architecture/`、`docs/decisions/` 中的权威内容，也不构成已批准的迁移方案。
> 状态：**Draft（待人工验收）**。所有「待核实」项均未取得证据，不得推断为已确认。
> 版本：V2（2026-12-28）。V1 规划对照保留；V2 只校正新平台富友承接口径：订单推送观察级接入，**不按堂食标准化业务归类**。
> 核验基线：`data-platform` 分支 `feature/developer-edition-example`，HEAD `e31f2d7`（工作区含未提交 P5 代码）。
> 上位/配套依据：
> - [平台能力与业务扩展边界清单](platform-capabilities-and-business-boundaries.md)（V5，含 §3.4 迁移证据纪律）
> - [富友订单推送接入契约](../integration/fuiou-order-push-ingestion.md)（新平台观察级 ODS 权威）
> - [业务扩展开发指南](business-extension-guide.md)（权威）
> 旧系统调查依据（非权威，本次复用不重复调查）：
> - [R1 现存系统全景架构](../investigation/legacy-system-survey/R1-existing-system-architecture.md)
> - [R2 四渠道接入清单](../investigation/legacy-system-survey/R2-four-channel-ingestion-inventory.md)
> - [R3 Doris 数据模型](../investigation/legacy-system-survey/R3-doris-data-model.md)
> - [R4 业务规则与统一模型](../investigation/legacy-system-survey/R4-business-rules-and-unified-model.md)
> - [R5 指标字典与血缘](../investigation/legacy-system-survey/R5-metric-dictionary-and-lineage.md)
> - [R6 能力差距](../investigation/legacy-system-survey/R6-capability-gap-vs-developer-edition.md)
> - [架构分离评估](../investigation/legacy-system-survey/architecture-separation-assessment.md)
> - [41 POS 堂食协议审查](../investigation/production-evidence/41-pos-dine-in-protocol-and-payload-audit.md)
> 维护责任：工程负责人。更新触发条件：任一业务迁移启动/完成、旧系统发生结构性变更、新平台承接范围变化、本矩阵任一证据路径失效。

---

## 0. 本文定位与证据纪律

### 0.1 本文做什么、不做什么

| 做 | 不做 |
|---|---|
| 复用 R1–R6 与架构分离评估的既有结论，建立三系统职责划分 | 重新做全仓库架构审计 |
| 建立四类存量业务的迁移矩阵 | 设计具体迁移技术方案 |
| 标出每项业务的证据状态与待核实项 | 声称任何业务「已迁移完成」（除美团示范范围） |
| 提出有依据的迁移顺序 | 预先指定某个业务必须是第二个 |

### 0.2 证据纪律（引用平台清单 §3.4）

> **旧系统业务已接入，是「迁移需求」和「业务事实」的依据，不是「新平台迁移完成」的证据。**

本文每项业务严格按四层独立验证，**不得用一层的证据推断另一层**：

| 层级 | 含义 | 本文标注 |
|---|---|---|
| **L-A** | 旧系统实际实现（代码 + 生产数据） | R1–R5 已覆盖，本文引用 |
| **L-B** | 新平台已有承接能力（平台机制） | 平台清单 §2，本文引用 |
| **L-C** | 尚未迁移的内容（差异清单） | 本文逐项列出 |
| **L-D** | 新平台真实迁移验收结果 | 美团 441 五层；美团若干观察 ODS；淘宝 217 观察；富友订单推送观察（均非真实验签，富友不是堂食标准化） |

### 0.3 状态词（沿用 R1–R6 口径）

| 状态 | 含义 |
|---|---|
| **VERIFIED** | 在代码或生产只读库中直接看到 |
| **PARTIALLY_VERIFIED** | 看到一部分，关键缺口仍在 |
| **INFERRED** | 只来自代码/配置/设计文档，未在运行实例核对 |
| **NOT_FOUND** | 本次范围内没找到 |
| **UNKNOWN** | 证据不足，明确不推断 |

---

## 1. 已找到的旧系统调查成果与 Git 历史

### 1.1 调查文档（本次直接复用，未重复调查）

| 文档 | 覆盖内容 | 证据时间 | 本次用途 |
|---|---|---|---|
| [R1](../investigation/legacy-system-survey/R1-existing-system-architecture.md) | 全景架构、部署单元、模块职责、存储足迹、**无 ODS 层的事实** | 2026-12-25 | §2 职责划分、§3 存储与转换 |
| [R2](../investigation/legacy-system-survey/R2-four-channel-ingestion-inventory.md) | 四渠道接入、验签、报文、事件键、消息版本、出站查询、限流、生产事件量 | 2026-12-25 | §4 逐业务现状、§5 跨业务差异 |
| [R3](../investigation/legacy-system-survey/R3-doris-data-model.md) | Doris 表清单、键模型、分区保留、**生产事实覆盖矩阵** | 2026-12-25 | §4 数据存储、§5 事实差异 |
| [R4](../investigation/legacy-system-survey/R4-business-rules-and-unified-model.md) | 转换流水线、清洗、金额规范化、状态标准化、版本去重、关联、渠道特异规则 | 2026-12-25 | §4 转换与指标、§5 语义差异 |
| [R5](../investigation/legacy-system-survey/R5-metric-dictionary-and-lineage.md) | 指标字典、公式、血缘、**口径不一致清单** | 2026-12-25 | §3 指标计算职责、§4 指标现状 |
| [R6](../investigation/legacy-system-survey/R6-capability-gap-vs-developer-edition.md) | 新旧能力差距、四类整体缺失、值得继承的规则与指标 | 2026-12-25 | §5 待迁移内容、§6 平台补齐 |
| [架构分离评估](../investigation/legacy-system-survey/architecture-separation-assessment.md) | 侵入点 I-1..I-7、目标边界、不建议的边界 | 2026-12-25 | §2.4 边界结论复用 |
| [41 POS 堂食协议审查](../investigation/production-evidence/41-pos-dine-in-protocol-and-payload-audit.md) | 旧系统富友 `orderType` 文案与堂食讨论；不代表新平台已标准化 | 2026-12-06 | §3.5 / §4.5 |

### 1.2 旧系统仓库与 Git 历史（本次只读核验）

| 仓库 | 路径 | 分支 | HEAD | 说明 |
|---|---|---|---|---|
| `trade-flow` | `/Users/waynegao/Workspace/projects/pbzProjects/trade-flow` | `main` | `2d56d39c` | 数据处理系统。与 R1 记录一致 |
| `sample_repository`（含 `ruoyi-ois` + `ois-ui`） | `/Users/waynegao/Workspace/projects/pbzProjects/sample_repository` | `master` | `8d2ac0de` | OIS 后端在 `ruoyi-modules/ruoyi-ois`；前端在 `ruoyi-ui/ois-ui` |

> **`docs/investigation/ois-actual-dependency-baseline.md` 的实际位置**：该文件**不在** `data-platform` 仓库，而在 **`sample_repository`** 仓库的 `docs/investigation/` 目录下（未纳入 Git 跟踪，mtime 2026-12-05）。本文的 OIS 依赖事实以该文件为准，并辅以本次对 `sample_repository` 代码的定向核验。**这一位置差异已登记在 §9。**

`trade-flow` 近期提交（只读 `git log`）：

```
2d56d39c fix(analytics): 区分美团同额活动补贴并支持科目 226 门店推广收支
e5e0b1f9 fix(analytics): 富智云收退款独立入仓，订单收入按原流水重试
d34529f7 fix(analytics): 门店日报预打款排除已取消订单的收退款及手续费
e6c97506 fix(query): 日报 preSettlement 返回扣费前金额，settlement 返回扣费后金额
8a7eb07f fix(recovery): 恢复富智云隔离订单收退款并核对美团旧门店绑定通知
```

> 提交信息本身即证据：**富智云收退款、门店日报、日报金额口径** 都是近期仍在维护的生产逻辑，说明这些是**活的存量业务**，不是历史遗留。

### 1.3 OIS 依赖基线（引自 `ois-actual-dependency-baseline.md`，2026-12-05）

该文件记录的是 OIS 的**依赖与技术栈事实**，不是业务职责。与迁移相关的关键结论：

| 项 | OIS 事实 | 对迁移的意义 |
|---|---|---|
| 形态 | 多模块仓库中的一个 jar 模块（`org.dromara:ruoyi-ois:2.6.2`），**不是独立仓库** | OIS 与数据平台**不可能共享 Maven 依赖**（不在同一 reactor） |
| 编译目标 | Java **17**（父 POM `java.version=17`） | 与数据平台 Java **21** 不同 |
| Spring Boot | **3.5.15** | 与数据平台 **4.0.0** 不同（差一个大版本） |
| Spring Framework | 6.2.19 | 数据平台为 Spring Boot 4 对应版本 |
| Spring Cloud | 2025.0.3 | 数据平台 2025.1.0 |
| Spring Cloud Alibaba | 2025.0.0.0 | 数据平台 2025.1.0.0 |
| Nacos Client | **2.5.1**（由 `ruoyi-common-alibaba-bom` 从 Alibaba BOM 的 3.0.3 覆盖） | 与 Nacos Server 共用需核对协议兼容 |
| Servlet 容器 | **Undertow 2.3.24.Final**（`tomcat-embed-core` 不在树上） | 与数据平台（默认 Tomcat）不同 |
| 跨服务调用 | OpenFeign 4.3.3 + LoadBalancer + `ruoyi-common-api-signature` | 与数据平台 REST/Kafka 契约不同 |
| 已知风险 | OkHttp 3.14.9 覆盖 Feign 期望的 4.12.0；bcprov 1.80.2 与 bcpkix 1.83 不一致 | OIS 侧既有技术债，**迁移不应继承** |

> **这份基线最重要的价值**：它以硬证据支撑了「**不共享依赖 Spring 内部实现的公共 JAR**」这一技术边界 —— 两端 Java 版本（17 vs 21）、Spring Boot 版本（3.5 vs 4.0）**差一个主版本**，共享 JAR 在技术上不可行，不只是「不应该」。

---

## 2. 三个系统的职责划分

### 2.1 系统清单

| 系统 | 形态 | 职责定位 | 本次核验方式 |
|---|---|---|---|
| **trade-flow** | Spring Cloud 多模块（`trade-ingress` / `trade-analytics` / `trade-query` + 存储模块 + Flink CDC） | **数据处理系统**：接入、原文留存、转换、写仓、查询服务 | 复用 R1–R6 + 定向代码核验 |
| **ruoyi-ois**（后端） | RuoYi-Cloud 业务模块（`ruoyi-modules/ruoyi-ois`，351 个 Java 文件） | **业务管理与报表后端**：订单统计、会员、结算、对账、导出 | 定向代码核验（Controller / Feign） |
| **ois-ui**（前端） | Vue + Vite（`ruoyi-ui/ois-ui`，包名 `ruoyi-ois-ui`） | **前端展示**：首页、营收、团购、会员、大屏、账单 | 定向代码核验（views / api） |
| **data-platform** | Spring Cloud 多模块（9 个服务 + 4 个公共模块） | **新数据平台**：接入、转换、发布、受治理查询 | 平台清单 V3 + 代码核验 |

### 2.2 trade-flow 职责（旧数据处理系统）

| 职责 | 承担模块 | 证据 | 状态 |
|---|---|---|---|
| 外部回调接入（验签、原文留存、来源事件） | `trade-ingress`（37 个 Controller） | R1 §4、R2 | VERIFIED |
| 原文存储 | `trade-storage-local`（MySQL 100 分片 + 文件归档） | R1 §2.1 | VERIFIED |
| 来源事件与幂等 | 4 张事件表（`trade_thirdparty_event` / `trade_order_event` / `trade_payment_event` / `trade_source_query_event`） | R2 §7.1 | VERIFIED |
| 可靠投递 | Kafka + MySQL Outbox/Inbox fallback | R1 §5.1 | VERIFIED |
| 主动补查（Pickup） | `trade-analytics` 补查子系统（8 种类型、1513 万任务） | R2 §7、R6 §3.2 | VERIFIED |
| 出站查询与限流 | `trade-ingress` 各渠道 Client + Redis 限流 | R2 §2.6/§3.5/§4.5/§5.5 | VERIFIED |
| 转换（Adapter → FactMapper → Reducer） | `trade-analytics/preparation/`（4 个 Adapter + 12 个 FactMapper） | R4 §1、本次核验 | VERIFIED |
| 状态裁决与并发 | `trade_analysis_order_state`（102 万行）+ `state_token` CAS + 12 个 `VersionDomain` | R4 §5、本次核验 `VersionDomain` | VERIFIED |
| 写仓 | `DorisCanonicalFactWriter`（JDBC / Stream Load / Group Commit） | R1 §5.2 | VERIFIED |
| 数仓转换（DWD/DIM/DWS） | Doris 31 张表 + 14 视图（**无 ODS、无 ADS**） | R1 §8、R3 | VERIFIED |
| 主数据维护 | MySQL 16 张表 + 3 个 Flink CDC 作业 | R1 §4、R6 §3.4 | VERIFIED |
| 指标定义与计算 | `trade-query` MyBatis 动态 SQL 模板（120 个 / 101 启用） | R5 §1 | VERIFIED |
| 调度 | 41 个 `@Scheduled`/`@ClusterScheduled`（R1 记 50 个，本次实测 41 个文件含注解） | R1 §5.3、本次核验 | VERIFIED（数量口径见注） |
| 对账与账单 | `PlatformBillDailyRegistrationTask`、`FuiouDepositDailyTask` | 本次核验 | VERIFIED |
| 历史回灌 | 64 分片、检查点、精确重放 | R6 §2.2 | VERIFIED |
| 运维（DWOPS） | Python 应用（51 个 py） | R1 §5.4 | VERIFIED |

> **注**：R1 记录「50 个 `@Scheduled` 方法」，本次 `rg` 统计为 41 个**文件**含注解（一个文件可含多个方法）。两者不矛盾，口径不同。本文采用「41 个文件」这一本次实测口径。

### 2.3 ruoyi-ois / ois-ui 职责（本次定向核验）

**OIS 后端（`ruoyi-modules/ruoyi-ois`，351 个 Java 文件）——13 个 Controller（实测）：**

| Controller | 职责域 |
|---|---|
| `OrderStatisticsController` | 订单统计 |
| `AdminOrderStatisticsController` | 管理端订单统计 |
| `AdminReconciliationController` | 管理端对账 |
| `SettleController` | 结算 |
| `ReportQueryController` | 报表查询 |
| `ExportTaskController` | 导出任务 |
| `OverviewController` | 总览/大屏 |
| `MemberController` / `MemberStatisticsController` / `MemberBalanceController` / `MemberCouponController` | 会员（统计/余额/券） |
| `BillController` | 账单 |
| `WalletController` | 钱包 |

**OIS 取数方式（关键边界）：**

- **除报表定义外，全部经 `FeignCExecute.execute(QueryRequest)` → `trade-query` → Doris。** 证据：`ruoyi-ois/.../remote/FeignCExecute.java`（`name = "trade-query"`，`path = "/trade-query"`，带 `InternalApiSignatureClient` 签名）。
- **例外：富友 SaaS 直连。** `ruoyi-ois/.../fuiou/` 下有 `OverviewService`、`MemberService`、`MemberBalanceService`、`MemberCouponService`、`SaasApiClient`、`FuiouSignUtil`、`MD5TUtil` 等，**绕过 Doris 直连富友 SaaS**（会员、账单、台账）。证据：本次 `rg` 实测 + R1 §6。
- **本地定时任务**：`DashboardRevenueTrendJob`（分钟级趋势写 `scs_revenue_trend`）、`ExportTaskCleanupJob`。

**ois-ui 前端（`ruoyi-ui/ois-ui`）——职责：**

- `src/views/ois/`（业务页面）、`src/views/user/`、`UnavailablePage.vue`
- `src/api/` 5 个模块：`ois.ts`、`member.ts`、`shop.ts`、`system.ts`、`menu.ts`
- 调用路径全部为 `/ois/api/**`（如 `/ois/api/admin/order/homeMetricsSale`、`/ois/api/admin/order/shopRank`、`/ois/api/order/groupBuyStatistics`、`/ois/api/admin/settle/reconciliation`）
- **前端不含业务计算逻辑** —— 它只渲染 OIS 后端返回的结果

### 2.4 data-platform 职责（新平台）

| 职责 | 承接状态 | 证据 |
|---|---|---|
| 外部回调接入（专用入口模式） | **已承接（仅美团）** | 平台清单 C-02 |
| 原始报文留存（Outbox 同事务） | **已承接** | C-01 |
| 来源路由（配置驱动） | **已承接** | C-03 |
| 任务权威状态与 Fencing | **已承接** | C-04 |
| Worker Claim/Lease 框架 | **已承接** | C-05 |
| Executor 扩展点 | **已承接（6 个业务实现）** | C-06 |
| 输入 scheme（3 种） | **已承接** | C-07 |
| 输出类型注册与幂等写入 | **已承接** | C-08 |
| 发布状态机（Manifest→Validation→Publication→Pointer） | **已承接（DE 领先旧系统）** | C-09 |
| 按表物理核验插件 | **已承接（DE 领先旧系统）** | C-10 |
| 质量规则扩展点 | **机制已承接，零业务规则** | C-11 |
| 数据集声明与登记 | **已承接** | C-12 |
| 受治理查询 | **已承接（无聚合）** | C-13 |
| 物理读取路由 | **已承接** | C-14 |
| Gateway + API Key | **已承接（公网入口未验收）** | C-15 |
| 内部服务认证 | **部分（仅原始报文路径）** | C-16 |
| Pipeline 版本 | **已承接（不承载 DAG）** | C-17 |
| **调度** | **未承接（空壳）** | C-18 / G-7 |
| **主动补查** | **未承接** | R6 §3.2 |
| **状态裁决与 OrderState** | **未承接** | R6 §3.3 |
| **主数据体系** | **未承接** | R6 §3.4 |
| **指标层** | **未承接** | R6 §3.3 |
| **出站查询/限流/Token** | **未承接（未来需求）** | 平台清单 §6.7.1 |

### 2.5 职责矩阵（三系统 × 九项职责）

| 职责 | trade-flow（现有） | OIS / ois-ui（现有） | data-platform（现有） | data-platform（目标） |
|---|---|---|---|---|
| **数据采集** | ✅ 全责（4 渠道回调 + 出站补查） | ❌ | ⚠️ 仅美团 441 回调 | ✅ 承接（需补 3 渠道 + 补查） |
| **原始数据留存** | ✅ 全责（100 分片 + 归档 + 生命周期） | ❌ | ⚠️ MySQL 三处明文，无分片/归档/TTL | ✅ 承接（需补生命周期） |
| **数据标准化** | ✅ 全责（12 FactMapper + 4 套状态映射） | ❌ | ⚠️ 仅美团订单（26 列 DWD） | ✅ 承接（需逐渠道实现） |
| **数据仓库转换** | ✅ 全责（Storage→DWD/DIM/DWS，无 ODS/ADS） | ❌ | ⚠️ 五层各 1 表（含 ODS，旧系统无此层） | ✅ 承接（层设计需决策） |
| **指标计算** | ✅ 全责（101 个 SQL 模板 + OIS 28 项 Java 计算） | ⚠️ **部分**（28 项 Java 侧二次计算） | ❌ 无指标层 | ✅ 承接（需建指标层） |
| **数据查询** | ✅ 全责（`trade-query` 模板引擎） | ❌（只消费） | ⚠️ 受治理查询，无聚合、无模板 | ✅ 承接（需决策模板化 or 契约化） |
| **业务管理** | ❌ | ✅ 全责（订单统计/结算/对账/导出/会员） | ❌ | ❌ **不承接**（保留 OIS） |
| **前端展示** | ❌ | ✅ 全责（ois-ui） | ❌ | ❌ **不承接**（保留 ois-ui） |
| **对外接口** | ✅ 内部 REST（`/internal/query/execute`） | ✅ 对外 REST（`/ois/api/**`）+ 富友 SaaS 直连 | ⚠️ Gateway `/api/datasets/**`（未验收） | ⚠️ 提供数据 API，**不替代 OIS 业务 API** |

**矩阵读法（关键边界）：**

1. **OIS 与 ois-ui 不被数据平台替代。** 它们承担「业务管理 + 前端展示」，是**数据平台的消费方**，不是迁移对象。
2. **富友 SaaS 直连是 OIS 的独立职责**，不经 Doris。迁移数据平台**不会**消除这条直连链路。
3. **data-platform 承接的是「数据采集 → 转换 → 指标 → 查询」这条链**，不是 OIS 的业务功能。
4. **指标计算存在跨系统分裂**：101 个在 SQL 模板（trade-flow），28 项在 OIS Java 侧。迁移时必须分别处理。

### 2.6 已复用的技术边界结论（引自架构分离评估，本次核对一致）

| 结论 | 出处 | 本次核对 |
|---|---|---|
| OIS 与数据平台**独立演进** | 架构分离评估 §8 | ✅ **一致且更强**：`sample_repository` 与 `data-platform` 是两个独立 Git 仓库，**无 Maven 依赖关系**（本次 `rg` 实测两端 POM 互不引用） |
| 通过**版本化 REST API / Kafka 事件**集成 | 架构分离评估 §8、AGENTS.md 第 3 条 | ✅ 一致：OIS 侧为 Feign + REST（`FeignCExecute` → `trade-query`）；数据平台为 REST + Kafka |
| **不共享依赖 Spring 内部实现的公共 JAR** | 架构分离评估 §8、AGENTS.md 第 3 条 | ✅ **一致，且技术上一票否决**：OIS Java 17 + Spring Boot 3.5.15；数据平台 Java 21 + Spring Boot 4.0.0。**主版本不同，共享 JAR 不可行**（见 §1.3） |
| 不建议按 ODS/DWD/DWS 分层切服务 | 架构分离评估 §8.4 | ✅ 一致：旧系统无 ODS 层，强行引入会把进程内调用变跨服务调用 |

> **新增事实（V1 本次核验）**：架构分离评估写作时未记录两端的 Spring 版本差异。本次通过 `ois-actual-dependency-baseline.md` + `data-platform/pom.xml` 实测确认：**OIS = Java 17 / Boot 3.5.15；data-platform = Java 21 / Boot 4.0.0**。这使「不共享 JAR」从「架构约定」升级为「技术约束」。**此为对历史结论的补充，不是推翻。**

---

## 3. 四类存量业务的旧系统现状

### 3.1 总览对照

| 维度 | 美团外卖 | 淘宝闪购外卖 | 京东外卖 | 富友 / 富智云 |
|---|---|---|---|---|
| **业务分类** | 外卖订单 | 外卖订单 | 外卖订单 | **旧系统调查曾按堂食渠道讨论**；新平台只承接**订单推送观察级 ODS**，**不按堂食标准化业务归类**，不推断 `orderType` |
| **旧系统状态** | 已接入，生产运行 | 已接入，生产运行 | 已接入，生产运行 | 已接入，生产运行 |
| **生产事件量（截至 2026-12-25）** | 3872 万（`trade_thirdparty_event`） | 1961 万 | 662 万 | 订单 2110 万 + 支付 2128 万（独立两表） |
| **接入模板** | 统一 `ThirdpartyCallbackIngressTemplate` | 统一模板 | 统一模板 | **手写内联**（不实现 Adapter） |
| **回调类型数** | 19 类（生产实际只用代运营 4 类） | 51 类 + UNKNOWN | 22 类 | 2 类（`pushType=1/3`） |
| **验签算法** | `MD5(URL?排序参数+secret)` 小写 | `MD5(排序 k=v 无分隔符+secret)` 大写 | `MD5(secret+排序参数+secret)` 大写 + AES | `MD5(secret+去掉keySign原文)` 小写 |
| **出站查询** | 有（订单详情/退款/门店/商品/账单） | 有（饿了么 OpenAPI） | 有（**双查询**：详情 + 金额拆分 + AFS） | 有（资金/入金/会员/券核销） |
| **出站限流** | **无** | **无**（仅 Token 缓存） | Redis 60s 冷却 + RPM | Redis 租约 + 500ms/1s |
| **事实类型（Mapper 数）** | 订单/商品/优惠/支付/退款/退款商品（6） | 订单/商品/优惠/支付/退款（5） | 订单/商品/优惠/支付/退款 + **AFS 售后**（6+） | 订单/商品/优惠/支付/**充值**/退款/退款商品（6） |
| **真实逐笔支付流水** | ❌（订单级收款一条） | ❌（订单级收款一条） | ❌（订单级收款一条） | ✅ **唯一有真实逐笔流水** |
| **订单生效锚点** | 441 非接单回调 | **217 唯一锚点** | `newOrder`(32000) | `pushType=1` |
| **退款/售后** | 部分退款回调（205） | 退单流程 30–39 | **AFS 独立原包**，与订单查询不同源 | 退款推送（`pushType=3`） |
| **调度依赖** | 账单/门店日报 | 账单/分店汇总 | 账单/结算 | **整点定时恢复推送**（07:00–23:00）+ 每日 02:00 历史扫描 |
| **生产事实行数（Doris）** | 见 R3 §4.1 覆盖矩阵 | 见 R3 §4.1 | 见 R3 §4.1 | 见 R3 §4.1 |

> 上表所有数字引自 [R2](../investigation/legacy-system-survey/R2-four-channel-ingestion-inventory.md) §7 与 [R3](../investigation/legacy-system-survey/R3-doris-data-model.md) §4（2026-12-25 只读实测）。本次未重新查询生产库。

### 3.2 美团外卖（旧系统）

| 项 | 内容 | 状态 |
|---|---|---|
| **数据接入方式** | `POST /mt/{eventType}`，19 类事件白名单；生产实际只用 `managedCancelAndConfirmOrder`(174,030/日)、`managedDeliveryStatus`(349,312/日)、`mealAssessmentOperationPushUrl`(110,984/日)、`mealDone`(56,225/日) | VERIFIED（R2 §2.2） |
| **订单与关联数据处理** | `MeituanTradeSourceAdapter` + `MeituanOrderFactMapper` / `MeituanOrderItemFactMapper` / `MeituanOrderDiscountFactMapper`；`MeituanOrderDetailNormalizer` 归一化；`MeituanRefundIdentityRecovery` 退款身份恢复 | VERIFIED（本次核验类清单 + R4 §3） |
| **支付** | `MeituanPaymentFactMapper` —— **订单级收款一条 `PRIMARY` 行**，非逐笔流水 | VERIFIED（R2 §0 第 5 条） |
| **退款/售后** | `MeituanRefundFactMapper` + `MeituanRefundItemFactMapper`；部分退款回调 205（762 条/日） | VERIFIED（R2 §2.2、R4） |
| **数据存储** | MySQL `trade_thirdparty_event` + `trade_storage_*`；Doris `dwd_trade_order_fact_v1` 等 | VERIFIED（R1 §2.1、R3） |
| **转换及指标计算** | Adapter → FactMapper → `CanonicalOrderReducer`（12 个 `VersionDomain`）→ FlushTask → Doris；指标在 `trade-query` SQL 模板 | VERIFIED（R4 §5、R5） |
| **定时/重试/异常** | `@ClusterScheduled` 账单拉取 + 门店日报；Pickup `ORDER_DETAIL`（173,333/日）+ `REFUND_DETAIL`（1,145/日）；失败审计 5 阶段 | VERIFIED（R2 §7.2、R1 §5.3） |
| **实际运行证据** | 3872 万来源事件；Doris 事实表有数据（R3 §4.1） | VERIFIED |

**美团渠道特异规则（必须继承，引自 R4 §7 / R6 §5.1）：**

- 营业额再扣**急送原价**（与其他渠道不同）
- 退款归属日 = `max(成功日, 完单日)`，**凌晨 5 点切日**；全额退且取消晚于完成时取取消日
- 同额活动补贴需区分科目 226（近期提交 `2d56d39c` 仍在修）

### 3.3 淘宝闪购外卖（旧系统）

| 项 | 内容 | 状态 |
|---|---|---|
| **数据接入方式** | `POST /tb/acceptOrder`，51 类事件 + UNKNOWN 预过滤；`message` 是**内嵌 JSON 字符串**需二次解析 | VERIFIED（R2 §4.1/§4.2） |
| **订单与关联数据处理** | `TaobaoTradeSourceAdapter` + `TaobaoEventClassifier` + `TaobaoOrderFactMapper` / `OrderItem` / `OrderDiscount`；`TaobaoSourceEnums` | VERIFIED（本次核验 + R4） |
| **支付** | `TaobaoPaymentFactMapper` —— **订单级收款一条 `PRIMARY`** | VERIFIED（R2 §0） |
| **退款/售后** | `TaobaoRefundFactMapper` + `TaobaoRefundSaleSourceReader`；退单流程 30–39（10 个状态） | VERIFIED（R2 §4.2、R4） |
| **数据存储** | `trade_thirdparty_event`（1961 万）+ Doris 统一事实 | VERIFIED（R1 §2.1） |
| **转换及指标计算** | 同美团路径；指标在 SQL 模板 | VERIFIED（R4、R5） |
| **定时/重试/异常** | 账单/分店汇总/余额流水；Pickup `ORDER_DETAIL`(31,768/日) + `REFUND_FOOD_SNAPSHOT`(510/日)；**无限流**，仅 Token 缓存（12h 刷新 + Redis 锁） | VERIFIED（R2 §4.5、§7.2） |
| **实际运行证据** | 1961 万来源事件；`trade_source_query_event` 214 万 | VERIFIED |

**淘宝特异规则（必须继承）：**

- **217（订单生效）是唯一订单生效锚点**，无 217 的退款事件无法独立成立
- 营业额**扣配送费**（与美团不同）
- `message` 内嵌 JSON 二次解析
- 账单应用 `appId` 在旧系统**硬编码 `99515203`**（R2 §4.5）—— 迁移时需改为配置

### 3.4 京东外卖（旧系统）

| 项 | 内容 | 状态 |
|---|---|---|
| **数据接入方式** | `POST /jd/djsw/{messageType}`，22 类；**无事件白名单**（未知类型「留存但不分析」）；支持 `encrypt_jd_param_json`（AES/CBC/NoPadding） | VERIFIED（R2 §3.1/§3.3） |
| **订单与关联数据处理** | `JdTradeSourceAdapter` + `JdOrderFactMapper` / `OrderItem` / `OrderDiscount`；**`JdOrderReceiptMapper`**（金额拆分回执）；`JdTurnover` 营业额计算 | VERIFIED（本次核验 + R4） |
| **支付** | `JdOrderReceiptMapper` —— 订单级收款；金额拆分来自**独立查询** | VERIFIED（R2 §3.2） |
| **退款/售后** | **AFS 独立原包**：`JdAfsRefundMapper` + `JdAfsSourcePackageReader` + `JdAfsRefundVisibilityService` + `JdAfsRefundCoordinator`；与订单查询**不同源** | VERIFIED（本次核验 + R2 §3.2） |
| **数据存储** | `trade_thirdparty_event`（662 万）+ Doris | VERIFIED |
| **转换及指标计算** | 同路径；`JdTurnover` 按**经营罗盘口径** | VERIFIED（R6 §5.1 规则 1） |
| **定时/重试/异常** | Pickup `ORDER_DETAIL`(71,551/日) + `AMOUNT_SPLIT`(71,562/日) + `SETTLEMENT_AMOUNT`(8,457/日) + `JD_AFS_INSTANCE`(295/日)；**双查询强绑定**；Redis 60s 冷却 + RPM 许可 | VERIFIED（R2 §3.5、§7.2） |
| **实际运行证据** | 662 万回调 + 672 万查询事件（**查询多于回调**） | VERIFIED |

**京东特异规则（必须继承）：**

- **每笔新订单固定发两次查询**（详情 + 金额拆分）→ 「一次查询出一份事实」的抽象**不成立**
- **验签失败返回成功 ACK**（避免京东重推）—— 与美团「失败不 ACK」**相反**
- AFS 售后原包与订单查询完全分离 → 退款事实血缘与订单不同源
- 营业额按经营罗盘口径（第三个不同口径）

### 3.5 富友 / 富智云（旧系统；不是新平台堂食标准化）

| 项 | 内容 | 状态 |
|---|---|---|
| **数据接入方式** | 三个独立入口：`POST /order/store-push`、`POST /payment/store-push`、`POST /fzy/member_sync`；**手写内联流水线**（不实现 `ThirdpartyCallbackAdapter`） | VERIFIED（R2 §5.1） |
| **订单与关联数据处理** | `FuiouTradeSourceAdapter` + `FuiouEventClassifier` + `FuiouOrderFactMapper` / `OrderItem` / `OrderDiscount`；`FuiouOrderVersionRules` 版本规则；`FuiouOrderBrandMissingException` | VERIFIED（本次核验） |
| **支付** | `FuiouPaymentFactMapper` —— **唯一有真实逐笔支付流水**；`FuiouFinancialSequence` 财务序列 | VERIFIED（R2 §0 第 5 条、本次核验） |
| **充值** | `FuiouRechargeFactMapper` —— **四渠道中唯一有充值事实** | VERIFIED（本次核验） |
| **退款/售后** | `FuiouRefundFactMapper` + `FuiouRefundItemFactMapper` + `FuiouRefundSourceReader` | VERIFIED |
| **数据存储** | **独立两表** `trade_order_event`(2110 万) / `trade_payment_event`(2128 万)，**不用** `trade_thirdparty_event` | VERIFIED（R1 §2.1、R2 §7.1 交叉验证） |
| **转换及指标计算** | 手写流水线 → FactMapper → Reducer → Doris；营业额**含套餐调整** | VERIFIED（R6 §5.1 规则 1） |
| **定时/重试/异常** | `FuiouRecoveryPushScheduled`：整点 07:00–23:00 扫当天失败推送，每日 02:00 扫历史；每轮 100 批、最多 200 页、6 次查询重试（5s 线性退避）；`@ClusterScheduled` + 自续期 Redis 锁；`FuiouDepositDailyTask` 每日入金 | VERIFIED（R2 §5.5、本次核验） |
| **堂食归属** | `orderType=01` 小程序堂食；`02` 外卖（被 `FuiouEventClassifier.isDelivery` 排除）；`03` 收银机支付（不能直接认定堂食） | **VERIFIED_CODE / 样本 NOT_FOUND**（41 号记录） |
| **实际运行证据** | 订单 2110 万 + 支付 2128 万；PE-11 观测到主键尾部有来源行 | **PARTIALLY_VERIFIED**（41 号记录明确：生产行无 `orderType`，不能分堂食/外卖/收银机） |

**富友特异规则（必须继承）：**

- **无统一 Adapter** —— 三处入口手写同一套步骤（这正是「无适配器抽象」的代价实证）
- 事件键**无命名空间**：订单用 `keySign` 原值、支付用 `paySsn` 原值
- 消息版本：订单 `rank*10^13+时间戳`，支付**裸 epoch 毫秒无 rank**
- 支付幂等键 `(source_system, third_event_key)` **不含版本**，同键不同报文 → 硬失败 `PAYMENT_PAYLOAD_CONFLICT`
- 营业额**含套餐调整**
- 充值事实只有富友有

> **堂食语义仍未冻结**：41 号记录当时写「堂食样本 NOT_FOUND」。PE-43（2026-12-28）已抽出脱敏生产订单 JSON，但 **`orderType` 官方定义与堂食归属仍为 UNCONFIRMED**。新平台只保存原始 `orderType`，不把本渠道计为堂食标准化业务。

---

## 4. 新平台承接情况（逐项对比）

### 4.1 图例

- **旧系统实现**：trade-flow 是否有该能力
- **新平台实现**：data-platform 是否有该能力
- **复用能力**：新平台可直接复用的平台机制编号（C-xx）
- **待迁移内容**：旧系统有、新平台无
- **证据等级**：L-A/L-B/L-C/L-D 四层状态

### 4.2 美团外卖

| 业务能力 | 旧系统实现 | 新平台实现 | 复用能力 | 待迁移内容 | 证据等级 |
|---|---|---|---|---|---|
| 回调接入 | ✅ 19 类 | ⚠️ **4 条路径，仅 441 完整解析** | C-02（模式） | 440/855/969 业务处理；172 接单回调 | L-A ✅ / L-B ✅ / L-C 部分 / L-D ✅（仅 441） |
| 原始留存 | ✅ 100 分片 + 归档 | ⚠️ MySQL 明文，无 TTL | C-01 | 分片、归档、生命周期 | L-A ✅ / L-B 部分 / L-C 是 / L-D 无 |
| 订单事实 | ✅ 109 列 + 6 Domain 版本 | ⚠️ **26 列，无版本、无溯源三元组** | C-06/C-08 | 版本水位、溯源三元组、字段扩充 | L-A ✅ / L-B 部分 / L-C 是 / L-D 部分 |
| 商品/优惠事实 | ✅ | ❌ | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 支付 | ⚠️ 订单级收款一条 | ❌（只有「支付观察」POC） | C-08 | 支付事实模型 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 退款 | ✅ 部分退款 + 退款商品 | ❌（回调路径已移除） | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 状态裁决 | ✅ 12 Domain + 内容指纹 + CAS | ❌（`status=2` 仅标 UNVERIFIED） | — | OrderState 体系 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 主动补查 | ✅ `ORDER_DETAIL` 17 万/日 | ❌ | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| DIM（门店/商品） | ✅ 14 张 | ⚠️ 仅状态维 1 张（门店维已论证不可构造） | C-14 | 主数据体系 + CDC | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| DWS | ✅ 2 张 | ⚠️ 1 张（按日状态汇总） | C-06 | 订单结算汇总、门店日对账 | L-A ✅ / L-B 部分 / L-C 是 / L-D ✅（1 张） |
| ADS | ❌（旧系统也无） | ❌ | — | 双方都缺 | — |
| 指标计算 | ✅ 101 模板 + 28 Java | ❌ | — | 指标层整体 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 查询 | ✅ 模板引擎 | ⚠️ 受治理查询（无聚合） | C-13 | 模板治理 or 契约化 | L-A ✅ / L-B 部分 / L-C 是 / L-D 部分 |
| 调度 | ✅ 41 文件 | ❌（空壳） | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 对账/账单 | ✅ 三平台 T-3 | ❌ | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 发布与物理核验 | ❌（视图直切） | ✅ **DE 领先** | C-09/C-10 | —（旧系统无此能力） | L-A ❌ / L-B ✅ / L-C 无 / L-D ✅ |

### 4.3 淘宝闪购外卖

| 业务能力 | 旧系统实现 | 新平台实现 | 复用能力 | 待迁移内容 | 证据等级 |
|---|---|---|---|---|---|
| 回调接入 | ✅ 51 类 + UNKNOWN | ❌ | C-01/C-02（模式） | 全部（含内嵌 JSON 二次解析） | L-A ✅ / L-B 部分 / L-C 全部 / L-D ❌ |
| 验签 | ✅ MD5 大写 | ❌ | — | 算法实现 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 事件分类 | ✅ 51 类 4 族 | ❌ | — | 全部；**撞 G-3**（单 sourceId 单 taskType 无法表达 4 族） | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 订单事实 | ✅ | ❌ | C-06/C-08 | 全部；**217 锚点**语义 | L-A ✅ / L-B 部分 / L-C 全部 / L-D ❌ |
| 支付 | ⚠️ 订单级收款 | ❌ | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 退款 | ✅ 退单 30–39 | ❌ | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 主动补查 | ✅ 详情 3.1 万/日 | ❌ | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| Token 管理 | ✅ 12h 刷新 + Redis 锁 | ❌ | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 指标/查询/调度 | ✅ | ❌ | C-13（部分） | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |

### 4.4 京东外卖

| 业务能力 | 旧系统实现 | 新平台实现 | 复用能力 | 待迁移内容 | 证据等级 |
|---|---|---|---|---|---|
| 回调接入 | ✅ 22 类 + AES | ❌ | C-01/C-02（模式） | 全部（含 AES 解密） | L-A ✅ / L-B 部分 / L-C 全部 / L-D ❌ |
| 验签 | ✅ MD5 大写 + AES | ❌ | — | 算法实现 + **失败返回成功 ACK 的反直觉规则** | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 事件分类 | ✅ 22 类 3 族 | ❌ | — | 全部；**撞 G-3** | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 订单事实 | ✅ + 金额拆分回执 | ❌ | C-06/C-08 | 全部；**双查询强绑定** | L-A ✅ / L-B 部分 / L-C 全部 / L-D ❌ |
| 支付/金额拆分 | ✅ 独立查询 | ❌ | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 退款/售后 | ✅ **AFS 独立原包** | ❌ | — | 全部；**退款血缘与订单不同源** | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 出站限流 | ✅ Redis 冷却 + RPM | ❌ | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 营业额口径 | ✅ 经营罗盘 | ❌ | — | 口径实现 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 指标/查询/调度 | ✅ | ❌ | C-13（部分） | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |

### 4.5 富友订单推送（观察级；不是堂食标准化）

> 新平台当前只承接 `POST /order/store-push` 观察级 ODS。**不得**把本切片写成堂食订单已迁移，也不得把 `orderType=01/02/03` 推断为堂食/外卖/收银。

| 业务能力 | 旧系统实现 | 新平台实现 | 复用能力 | 待迁移内容 | 证据等级 |
|---|---|---|---|---|---|
| 订单推送回调 | ✅ 手写流水线 | **观察级 ODS 已接入**（独立 sourceId/taskType/表） | C-01/C-02 模式 | 支付推送、会员入口未做 | L-A ✅ / L-B 部分 / L-C 两入口 / L-D Dev E2E（测试密钥，非真实验签） |
| 验签 | ✅ MD5 文本级切除 | ✅ 代码 + 测试密钥；**真实平台验签 UNVERIFIED** | — | 生产密钥比对 | L-A ✅ / L-B ✅（算法） / L-D SYNTHETIC_TEST |
| 事件键/版本 | ✅ 无命名空间 + 裸 epoch | 观察切片用 `keySign` 作 `sourceEventId` | C-01 | 支付幂等键不同构仍待核实 | L-A ✅ / L-B 部分 / L-C 支付侧 / L-D 观察切片 |
| 订单观察事实 | ✅ 完整订单事实 | **仅观察字段**（`orderNo`/`orderType` 原值/`pushType`/`recUpdTm`/`mchntCd`） | C-06/C-08 | 商品/优惠/状态标准化未做 | L-A ✅ / L-B 观察 / L-C 标准化 / L-D Dev E2E（01/02/03 分别发布查询） |
| **支付（逐笔流水）** | ✅ **唯一有真实逐笔** | ❌ | — | 全部；**模型与外卖三渠道不同构** | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| **充值** | ✅ 唯一有 | ❌ | — | 全部 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 退款 | ✅ + 退款商品 | ❌（订单推送 `pushType=3` 白名单存在，Dev E2E **未投递**成功样本） | — | 退款事实未做 | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 定时恢复推送 | ✅ 整点 + 每日 | ❌ | — | 全部（**依赖调度**） | L-A ✅ / L-B ❌ / L-C 是 / L-D ❌ |
| 会员/券核销 | ✅（部分经 OIS 直连 SaaS） | ❌ | — | 需先确定是否属数据平台职责 | L-A ✅ / L-B ❌ / L-C 待决策 / L-D ❌ |
| 堂食语义 | ⚠️ `orderType=01` 文案未复核 | **明确不做**：只保存原始 `orderType` | — | 不得在本切片推断堂食 | L-A **PARTIALLY** / L-B 观察不推断 / L-C 是 / L-D 不验收堂食 |

---

## 5. 跨业务差异（不得强行统一）

### 5.1 七项差异对照

| 差异维度 | 美团 | 淘宝闪购 | 京东 | 富友 / 富智云 |
|---|---|---|---|---|
| **① 来源协议与获取方式** | form/query string，二次 URL 解码 | JSON，`message` 内嵌 JSON 字符串 | form + 内嵌 JSON，可 AES | JSON，内嵌 `keySign`，文本级切除 |
| **② 订单事实来源及生效锚点** | 441 非接单回调 | **217 唯一锚点** | `newOrder`(32000) + 双查询 | `pushType=1` |
| **③ 订单状态** | 状态值 2/4/8/9（2 语义未确认） | 12/14/15/17/18 + 取消 20–26 + 退单 30–39 | 32000/20010/20020/... + 配送 12 状态 + AFS 27 状态 | `pushType` 1/3（无状态机） |
| **④ 支付流水与对账** | 订单级收款一条；对账靠账单 | 订单级收款一条；分店账单 | 订单级收款 + **金额拆分独立查询**；应结金额 | **真实逐笔流水** + 充值 + 品牌入金 |
| **⑤ 退款及售后** | 部分退款回调 205 | 退单流程 30–39 | **AFS 独立原包**（不同源） | 退款推送 `pushType=3` |
| **⑥ 商品与门店关联** | `wmAppOrderFoods` 内嵌 | 商品/门店 OpenAPI | SKU/SPU/套餐 + 门店 API | 商品目录 + 门店清单 SaaS |
| **⑦ 转换及指标口径** | 营业额再扣急送原价；退款日 `max(成功,完单)` 且 5 点切日 | 营业额扣配送费 | 营业额按经营罗盘 | 营业额含套餐调整 |

### 5.2 差异的迁移影响

| 差异 | 对迁移的影响 | 不可统一的原因 |
|---|---|---|
| ① 协议 | 每个渠道需独立适配器实现 | 验签算法四套、报文形态四种 |
| ② 锚点 | 订单事实的「生效」判定各不相同 | 淘宝无 217 的退款事件无法独立成立 |
| ③ 状态 | 状态映射表必须逐渠道独立 | 状态码集合无交集 |
| ④ 支付 | **支付模型不能统一** | 富友逐笔 vs 其余订单级，语义不同构 |
| ⑤ 退款 | **退款血缘不能统一** | 京东 AFS 与订单不同源 |
| ⑥ 商品门店 | 主数据体系必须覆盖多渠道映射 | 各渠道 ID 体系不同 |
| ⑦ 口径 | 指标定义必须按渠道分叉 | 营业额公式四套（R6 §5.1 规则 1） |

> **结论**：跨业务可统一的是**平台骨架**（接入骨架、任务状态、发布协议、查询治理），**不可统一**的是**业务语义**（状态、支付、退款、口径）。强行统一会制造错误语义 —— 这一点与平台清单 §8 N-8 一致。

---

## 6. 真正需要补齐的平台能力

> 本节只列**迁移视角下**必须补齐的平台能力。完整缺口分析见[平台清单 §3](platform-capabilities-and-business-boundaries.md)。

### 6.1 阻塞迁移的平台能力（按影响排序）

| # | 平台能力 | 为什么迁移必须 | 影响哪些业务 | 平台清单对应 |
|---|---|---|---|---|
| **M-1** | **调度** | 富友有整点恢复推送、三平台有 T-3 账单、门店日报需按日产出。无调度则迁移后**无法日常运行** | **全部四个业务** | G-7 |
| **M-2** | **主动补查（Pickup）** | 旧系统数据完整度**很大程度靠补查换来**：美团 17.3 万/日、京东 14.3 万/日、淘宝 3.2 万/日。无补查则迁移后**数据大面积缺失** | 美团、京东、淘宝（富友靠推送重放，形式不同） | 平台清单 §6.7.1（原 G-11，V2 降级）→ **迁移视角下应升回 P1** |
| **M-3** | **状态裁决与 OrderState** | 重复/乱序/并发回调在生产中必然发生。旧系统有 12 Domain + 内容指纹 + CAS，新平台无 | **全部四个业务** | R6 §3.3（平台清单未单列，属真实缺口） |
| **M-4** | **主数据体系** | 门店/商品/品牌跨渠道对齐。旧系统 16 张维护表 + 3 CDC；新平台只有 1 张状态维 | **全部四个业务** | R6 §3.4 |
| **M-5** | **指标层** | 101 个 SQL 模板 + 28 项 Java 计算。新平台无指标层 | **全部四个业务** | R6 §3.3 |
| **M-6** | **原始留存生命周期** | 旧系统 100 分片 + 归档 60 天 + 元数据永久；新平台明文无 TTL | **全部四个业务** | G-6 |
| **M-7** | **内部写端点认证** | 生产上线前置；迁移后写端点更多 | **全部四个业务** | G-5 |
| **M-8** | **回调适配器抽象** | 富友无 Adapter 是「无抽象」的代价实证；4 渠道 × 各自协议 | 京东、淘宝、富友（3 个新迁移） | G-2 |
| **M-9** | **路由二级分派** | 淘宝 4 族、京东 3 族无法用单 taskType 表达 | 淘宝（最严重）、京东 | G-3 |

### 6.2 不阻塞迁移的能力

| 能力 | 为什么不阻塞 | 平台清单对应 |
|---|---|---|
| G-1 ODS 表名锁死 | 可通过「只用 raw-payload scheme」绕过；且旧系统无 ODS 层，迁移可不必建 ODS | G-1（P1，条件触发） |
| G-8 Pointer 单值 | 影响多日趋势，不阻塞单业务迁移 | G-8 |
| G-10 转换骨架 | 影响效率，不阻塞可行性 | G-10 |
| G-4 业务质量规则 | 校验可先内联在 Executor | G-4 |

### 6.3 迁移视角与平台视角的差异（重要）

| 能力 | 平台清单（V3）判定 | 迁移视角判定 | 差异原因 |
|---|---|---|---|
| **出站查询/限流/Token（原 G-11）** | **降级为未来需求**（P-非当前缺口） | **应升为 P1（M-2）** | 平台视角看「当前业务不需要」；迁移视角看「旧系统靠它保证数据完整度，迁移后缺失会导致数据质量下降」。**两个视角都对，但结论不同** |
| **G-1 ODS 表名** | P1（条件触发） | **不阻塞**（可绕过 + 旧系统无 ODS） | 迁移可选「不建 ODS」路径 |

> **结论**：平台清单的缺口优先级（面向「平台自身完整性」）与迁移矩阵的补齐优先级（面向「迁移可行性」）**不完全一致**。两者需并列使用，不能互相替代。这是本次分析最重要的发现之一。

---

## 7. 迁移顺序建议

### 7.1 排序依据（不预设某个业务必须是第二个）

排序按三个可量化维度加权：

| 维度 | 说明 | 数据来源 |
|---|---|---|
| **旧系统复杂度** | 事件类型数、事实类型数、特殊规则数、是否需补查 | R2、R4 |
| **现有平台可复用度** | 与美团示范的相似度 | 平台清单 §2 |
| **迁移风险** | 支付模型差异、退款血缘、堂食语义未核验等 | 本文 §5 |

### 7.2 复杂度评估

| 业务 | 事件类型 | 事实类型 | 补查 | 特殊规则 | 与美团相似度 | 综合复杂度 |
|---|---|---|---|---|---|---|
| **淘宝闪购** | **51 类 + 4 族** | 5 | 需（2 类） | 217 锚点、内嵌 JSON、Token 刷新 | **中**（同为外卖、同为订单级收款） | **中高** |
| **京东** | 22 类 + 3 族 | 6+ | 需（4 类，**双查询**） | AES、**验签失败返成功**、AFS 独立源、经营罗盘口径 | **中低**（同为外卖，但双查询 + AFS 破坏「一次一事实」） | **高** |
| **富友 / 富智云** | 2 类（无状态机） | **6（含充值）** | 不需补查（靠推送重放） | 无 Adapter、无命名空间、**逐笔流水**、堂食语义未核验 | **低**（与外卖不同构；新平台不按堂食标准化承接） | **高（但事件类型最少）** |

### 7.3 建议顺序（含理由）

> **不预先指定富友一定是第二个。** 以下顺序按「复杂度 × 风险 × 可复用度」给出，并说明每个候选的适用条件。

#### 阶段 0：已完成 —— 美团示范业务

| 项 | 内容 |
|---|---|
| **迁移范围** | 441 非接单订单回调 → ODS → DWD → DIM（状态维）→ DWS（按日状态汇总）→ ADS（日订单量）→ 受治理查询 |
| **可复用能力** | 全部 18 项平台能力（C-01..C-18） |
| **新增业务实现** | 已实现：9 接入类 + 17 契约类 + 22 worker 类 + 5 插件 + 5 Reader |
| **必要的平台补齐** | 无（示范阶段） |
| **验收标准** | 已完成（P1-A4，26 项断言 PASS，2026-12-26） |
| **风险 / 遗留** | 仅 441；无支付流水；无退款；无调度；无指标层；Gateway 公网未验收（G-1） |

#### 阶段 1 候选 A：淘宝闪购外卖（**推荐优先评估**）

| 项 | 内容 |
|---|---|
| **为什么可能优先** | ① 同为**外卖订单**，与美团同业务域；② 同为**订单级收款**（支付模型相似）；③ 事实类型 5 个，少于京东和富友；④ 生产量 1961 万，业务价值高 |
| **迁移范围** | 51 类事件 → 订单/商品/优惠/支付/退款事实；217 锚点语义 |
| **可复用能力** | C-01/C-04/C-05/C-06/C-08/C-09/C-10/C-12/C-13/C-14/C-15/C-17 |
| **新增业务实现** | 回调入口（内嵌 JSON 二次解析）+ 验签（MD5 大写）+ 51 类事件分类（4 族）+ 5 个 FactMapper + Token 管理 |
| **必要的平台补齐** | **M-8 回调抽象**（第 2 个来源，抽取时机成熟）、**M-9 路由二级分派**（4 族必须）、**M-2 补查**（详情 3.2 万/日）、M-1 调度 |
| **验收标准** | 51 类事件可接收；217 锚点语义正确；订单/商品/优惠/支付/退款五类事实与旧系统逐行可比；查询结果一致 |
| **风险** | 事件类型最多（51），4 族语义复杂；Token 12h 刷新需调度；`appId` 硬编码需改配置 |

#### 阶段 1 候选 B：富友订单推送 / 支付 / 会员（**事件类型最少，但语义风险最高；当前仅观察级 ODS**）

| 项 | 内容 |
|---|---|
| **为什么可能优先** | ① **事件类型最少**（仅 `pushType=1/3`）；② 无状态机（订单状态语义简单）；③ 已有完整推送重放机制，不依赖补查 |
| **为什么可能延后** | ① **堂食语义未核验**（41 号记录：样本 NOT_FOUND、生产行无 `orderType`、文案未复核）；② **支付模型不同构**（唯一逐笔流水，与外卖三渠道不同）；③ **无 Adapter 可参照**（旧系统手写内联）；④ 有充值事实（第四类事实） |
| **迁移范围** | 3 入口 → 订单/商品/优惠/支付/充值/退款事实 |
| **可复用能力** | C-01/C-04/C-05/C-06/C-08/C-09/C-10/C-12/C-13/C-14/C-15/C-17 |
| **新增业务实现** | 3 个入口 + 文本级验签 + 堂食订单模型 + 6 个 FactMapper + 逐笔支付模型 |
| **必要的平台补齐** | **M-1 调度**（整点恢复推送强依赖）、**M-8 回调抽象**、**M-3 状态裁决**（逐笔支付并发）、M-6 留存 |
| **前置条件（硬性）** | **必须先补采堂食真实样本并复核 `orderType` 语义**，否则迁移设计无依据 |
| **验收标准** | 三入口可接收；逐笔支付流水与旧系统逐笔可比；充值事实正确；恢复推送可自动运行 |
| **风险** | **堂食语义未核验是最大风险**；逐笔支付模型需新建（无先例）；无 Adapter 参照 |

#### 阶段 1 候选 C：京东外卖（**复杂度最高**）

| 项 | 内容 |
|---|---|
| **为什么可能延后** | ① **双查询强绑定**（每单两次查询），任何「一次查询一事实」抽象不成立；② **AFS 售后独立原包**，退款血缘与订单不同源；③ **AES 解密**；④ 验签失败返成功（反直觉规则）；⑤ 生产量最小（662 万） |
| **迁移范围** | 22 类事件 → 订单/商品/优惠/支付/退款 + AFS 售后原包 |
| **可复用能力** | C-01/C-04/C-05/C-06/C-08/C-09/C-10/C-12/C-13/C-14/C-15/C-17 |
| **新增业务实现** | 回调 + AES + 验签（含反直觉 ACK）+ 22 类分类 + 金额拆分回执 + AFS 原包解析 + 6+ FactMapper |
| **必要的平台补齐** | **M-2 补查（最重）**：双查询 + AFS + 结算共 4 类，14.3 万/日；**M-8 回调抽象**；**M-9 路由分派**；M-1 调度；出站限流 |
| **验收标准** | 双查询结果可正确合并；AFS 退款独立可追溯；金额拆分与结算金额与旧系统一致 |
| **风险** | **双查询 + AFS 使「一次回调一事实」模型失效**；AES 解密需密钥治理；退款血缘复杂 |

### 7.4 建议的决策方式（不预设结论）

| 若… | 则建议顺序 |
|---|---|
| 优先**快速验证平台多业务能力** | **淘宝**优先（同业务域、同支付模型，最接近美团） |
| 优先**覆盖业务价值最大** | **淘宝**优先（1961 万 > 662 万） |
| 优先**补齐支付模型短板** | **富友**优先（唯一逐笔流水，可验证平台的支付建模能力）—— **但必须先补采堂食样本** |
| 优先**避开高风险** | **京东延后**（双查询 + AFS 破坏现有抽象） |

> **本文不指定唯一顺序。** 上述三个候选各有明确适用条件，需结合业务优先级与团队能力决策。**唯一确定的建议是：京东不宜作为第二个** —— 其双查询与 AFS 独立源会迫使平台抽象在设计未验证时就被这两条特殊规则主导。

---

## 8. 各阶段验收标准与风险汇总

| 阶段 | 迁移范围 | 可复用 | 新增实现 | 平台补齐 | 验收标准 | 主要风险 |
|---|---|---|---|---|---|---|
| **0（已完成）** | 美团 441 → 五层 → 查询 | 18 项全复用 | 已实现 | 无 | P1-A4 26 项 PASS | 覆盖窄（仅 441） |
| **1-A 淘宝** | 51 类 → 5 类事实 | 12 项 | 回调+验签+分类+5 Mapper+Token | M-1/M-2/M-8/M-9 | 五类事实逐行可比 | 51 类复杂、Token 刷新 |
| **1-B 富友** | 3 入口 → 6 类事实 | 12 项 | 3 入口+验签+堂食模型+6 Mapper | M-1/M-3/M-6/M-8 | 逐笔支付可比 | **堂食语义未核验** |
| **1-C 京东** | 22 类 → 6+ 类事实 | 12 项 | 回调+AES+金额拆分+AFS | M-1/M-2(重)/M-8/M-9 | 双查询合并正确 | 双查询+AFS 破坏抽象 |
| **2（未来新增）** | 美团团购 / 抖音团购 | 待评估 | 券核销模型 | 待评估 | 待定义 | 旧系统无参照，**无迁移基线** |

---

## 9. 本文档的已知限制

1. **未取得任何新的生产数据**：所有旧系统数字引自 R1–R5（2026-12-25 只读实测），本次未重新查询。
2. **`docs/investigation/ois-actual-dependency-baseline.md` 位于 `sample_repository` 而非 `data-platform`**：该文件在 `sample_repository/docs/investigation/` 下（未纳入 Git 跟踪，mtime 2026-12-05）。本文已据此核验 OIS 依赖栈（§1.3），并据其确认两端 Spring 基线差异。**若该文件后续被移入 data-platform 或更新，§1.3 需重新核对。**
3. **富友堂食语义仍未核验**：PE-43 已有脱敏订单 JSON，但官方 `orderType` 定义未冻结。新平台 **P5 只做订单推送观察级 ODS**，不把该切片验收为堂食标准化。
4. **V2 未重跑服务**：订单推送观察级 Dev E2E 引用 [富友接入契约](../integration/fuiou-order-push-ingestion.md)，本文编写时未复现。
5. **迁移顺序为建议，未决策**：§7 给出三个候选及适用条件，未指定唯一顺序。
6. **指标口径未逐条比对**：R5 已列出不一致清单，本文只引用结论，未逐指标对照新平台（新平台无指标层）。
7. **`trade-flow` 调度数量口径**：R1 记 50 个方法，本次实测 41 个文件含注解，口径不同已注明。
8. **OIS 的 28 项 Java 侧计算未逐项核验**：引自 R5 §3，本次未重新统计。

---

## 10. 与权威文档的关系

| 主题 | 权威文档 | 本文关系 |
|---|---|---|
| 平台能力与边界 | [platform-capabilities-and-business-boundaries.md](platform-capabilities-and-business-boundaries.md)（V5） | 本文引用其 §2/§3/§3.4，不重复 |
| 新增业务开发路径 | [business-extension-guide.md](business-extension-guide.md) | 迁移实现须遵循该指南 |
| 服务边界与通信 | [02-application-architecture.md](../architecture/02-application-architecture.md) | 本文 §2.5 职责矩阵以其边界为前提 |
| 旧系统调查 | R1–R6（`docs/investigation/legacy-system-survey/`） | 非权威，本文复用其结论并标注出处 |

**本文不冻结任何架构决策。** §7 迁移顺序为建议，需经评审确认。

---

## 11. 变更记录

| 日期 | 版本 | 变更 | 依据 |
|---|---|---|---|
| 2026-12-28 | V1 | 初版。复用 R1–R6 与架构分离评估，建立三系统职责划分（trade-flow / OIS+ois-ui / data-platform）、四类存量业务迁移矩阵、七项跨业务差异、9 项迁移阻塞能力（M-1..M-9）、三候选迁移顺序（不预设富友为第二）。补充核验 `ois-actual-dependency-baseline.md`（位于 `sample_repository`），据其确认 OIS = Java 17 / Boot 3.5.15 vs data-platform = Java 21 / Boot 4.0.0，将「不共享 JAR」从架构约定升级为技术约束 | R1–R6（2026-12-25）+ `sample_repository`/`trade-flow` 定向只读核验 |
| 2026-12-28 | **V2** | 校正新平台富友口径：订单推送观察级 ODS 已部分承接（Dev E2E，测试密钥）；**不按堂食标准化归类**；保留原始 `orderType`；支付/会员/DWD 仍未迁；堂食语义仍 UNCONFIRMED | 当前代码、[富友接入契约](../integration/fuiou-order-push-ingestion.md)、PE-43 |
