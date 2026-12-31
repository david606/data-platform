# 平台能力与业务扩展边界清单

> 文档类型：**工程开发派生文档**（能力清单与边界说明）。不是架构权威文档，不冻结架构决策，不替代 `docs/architecture/`、`docs/decisions/` 中的权威内容。
> 状态：**Draft（待人工验收）**。本文只记录核验到的事实与边界判断，不含新决策。
> 版本：**V8（2026-12-30）**。对照 HEAD `8aa7f143edbf210c3871e1a52bc285f2246feee4` 同步表白名单、`OdsRowTableSource`、Handler 收集与各项数量。V7 及更早修订点见 §11。
> **配套文档**：[旧系统业务迁移矩阵](legacy-business-migration-matrix.md)（规划对照；新平台富友承接以本文与 [富友接入契约](../integration/fuiou-order-push-ingestion.md) 为准，不按堂食标准化业务计）。
> 核验基线：分支 `feature/developer-edition-example`（**尚未合并 `main`**），HEAD `8aa7f143edbf210c3871e1a52bc285f2246feee4`。V8 **只改本文件与业务扩展指南**，未改代码 / DDL / 配置 / 测试，未提交 Git。
> 运行环境：**dev**（`192.168.1.50` 的 MySQL / Nacos / Doris，`192.168.1.51` 的 Kafka），以 `application-dev.yml` 与 `docs/acceptance/`、`docs/integration/` 中的记录为准。
> 上位依据：[业务扩展开发指南](business-extension-guide.md)（权威）、[应用架构](../architecture/02-application-architecture.md)、[工程结构](01-engineering-structure.md)。
> **业务事实**：四渠道以当前 HEAD、`application-dev.yml`、[美团](../integration/meituan-waimai-ingestion.md)、[淘宝闪购](../integration/taobao-shangou-ingestion.md)、[京东外卖](../integration/jd-new-order-ingestion.md)、[富友订单推送](../integration/fuiou-order-push-ingestion.md) 及根 [README.md](../../README.md) 为准。美团 441 五层手工链路另见 P1-A4 / E2–E5。《美团订单业务闭环现状核验报告》中与后续提交冲突的条目（仅 441、退款未实现、淘宝未接入）**不再作为当前事实**。
> 补充来源（非权威）：[P1-A4 关闭与美团示例复盘](../investigation/developer-edition/P1-A4-closeout-and-meituan-example-review.md)、[E5-02 架构复盘](../investigation/developer-edition/E5-02-meituan-order-example-architecture-review.md)、[R2 四渠道接入清单](../investigation/legacy-system-survey/R2-four-channel-ingestion-inventory.md)、[41 POS 堂食协议审查](../investigation/production-evidence/41-pos-dine-in-protocol-and-payload-audit.md)。
> 维护责任：工程负责人。更新触发条件：新增/移除平台扩展点、新增业务数据集、平台模块边界变化、本清单任一条证据路径失效。

---

## 0. 证据等级定义与本次核验范围

### 0.1 证据等级（全文严格区分，不得混用）

| 等级 | 含义 | 本文标注方式 |
|---|---|---|
| **L1 代码已实现** | 代码存在于**当前 HEAD** 源码路径，可被编译；不代表行为正确，**也不代表能力完整**，**也不代表已合并 `main`** | 「L1」+ 文件路径 |
| **L2 单元测试通过** | 本次在本地实际执行 `test -Dtest='!*IntegrationTest'` 并通过 | 「L2」+ 测试类名 + 本次实测计数 |
| **L3 集成测试通过** | 需要真实 MySQL / Kafka / Doris 的测试，且在 dev 或记录中真实执行通过 | 「L3」+ 测试类名 + 记录出处 |
| **L4 真实环境运行验证** | 九服务真实启动、真实外部回调、真实物理写入与查询 | 「L4」+ 记录出处 + 关键 ID |
| **L4-限** | **有真实运行证据，但存在适用范围限制**（如仅覆盖某类回调、仅手工触发、未验证自动编排） | 「L4-限」+ **限制说明**（必须写清边界） |
| **报告依据** | 来自《美团订单业务闭环现状核验报告》的结论，**本次未复现** | 「报告依据」+ 对应 R-n 编号 |
| **待核实** | 无证据、证据过期或无法复现 | 「待核实」，**不得推断为已实现** |

**四条判级纪律（V2 新增，用于消除 V1 的证据高估）：**

1. **SPI 存在 ≠ 能力完整。** 一个扩展点接口存在（L1），只能证明「有地方可以挂实现」，**不能**证明该能力对多业务可用。判定能力完整需同时满足：扩展点存在 + 至少一个真实实现 + 该实现有多业务复用证据。
2. **历史运行证据 ≠ 当前持续可用。** 按报告 R-9，历史测试报告不能替代本次真实运行验证。所有 L3/L4 一律标注记录日期，并注明「本次未复现」。
3. **链路跑通 ≠ 自动编排可用。** 按报告 R-3/R-5，五层数据链路曾真实跑通，但**逐层手工触发**，不能据此认定自动编排已实现。此类证据一律标 L4-限。
4. **单来源实现 ≠ 任意业务通用。** 美团示范只能证明美团可行。淘宝、京东、富友订单推送已作为后续来源复用同一条平台骨架（见 §0.5），证明「换来源、观察级 ODS、不改控制面状态机」成立；仍不能证明任意协议、任意数仓层、任意语义都零改动。团购、富友会员、京东其余 21 类消息等未迁部分必须单独标注。

### 0.2 V3 当时执行的验证（历史快照，V4 未重跑）

V3（HEAD `7f0f0cc`）当时仅执行单元测试（不启动服务、不连 dev 基础设施、不写数据库）。**V4 未重跑该命令**，下表保留为当时 L2 快照，不得写成 V4 新证据：

```bash
./mvnw -o -B -ntp \
  -pl services/data-service,services/platform-management,services/task-control,services/ingestion,services/gateway,services/identity,services/pipeline,services/scheduler \
  -am test -Dtest='!*IntegrationTest' -Dsurefire.failIfNoSpecifiedTests=false -Dmaven.test.failure.ignore=true
```

**实测结果（按模块，仅统计本次新生成的 surefire 报告）：**

| 模块 | 测试类 | 用例 | 失败 | 错误 | 跳过 | 结论 |
|---|---|---|---|---|---|---|
| `platform-contracts` | 21 | 153 | 0 | 0 | 0 | 全部通过 |
| `platform-contracts-example` | 7 | 64 | 0 | 0 | 0 | 全部通过 |
| `services/worker-runtime` | 46 | 352 | 3 | 5 | 0 | 8 项受环境阻塞，见下 |
| `services/data-service` | 38 | 237 | 0 | 11 | 0 | 11 项受环境阻塞 |
| `services/platform-management` | 29 | 194 | 0 | 1 | 1 | 1 项受环境阻塞 |
| `services/ingestion` | 7 | 59 | 0 | 3 | 0 | 3 项受环境阻塞 |
| `services/task-control` | 8 | 44 | 0 | 1 | 0 | 1 项受环境阻塞 |
| `services/gateway` | 1 | 1 | 0 | 0 | 0 | 通过 |
| `services/identity` | 2 | 14 | 0 | 0 | 0 | 通过 |
| `services/pipeline` | 1 | 1 | 0 | 1 | 0 | 受环境阻塞 |
| `services/scheduler` | 1 | 1 | 0 | 0 | 0 | 通过 |

**合计：161 个测试类 / 1120 个用例 / 失败 3 / 错误 22 / 跳过 1。**

**失败与错误的性质（已逐条核对根因，非代码缺陷）：**

- 全部失败/错误集中在 `@SpringBootTest` 上下文启动类（各服务 `ApplicationContextTest`、`DorisWorkerOutputWriterAdapterConcurrencyTest`、`RunnerConfigurationIsolationTest`、`MeituanOrderRegistrationTest` 等）。根因是 `FlywaySqlUnableToConnectToDbException: Communications link failure` 与 `Unstarted application context` —— **本机没有运行中的 MySQL**，而非逻辑断言失败。
- `QueryDefinitionRegistryRepositoryTest` 的 10 项错误同属上下文启动失败。
- 因此本次**未取得任何 L3 证据**。所有 L3 结论一律引用 dev 环境既有记录（`docs/investigation/`、`docs/acceptance/`），并标注记录日期。

> **重要约束**：本机直接运行 `./mvnw test` 时若不带 `-am`，`worker-runtime` 会因本地仓库缺少 `platform-contracts-example` 构件而出现 `NoClassDefFoundError: AdsMeituanOrderDailyMetricRow`。这是构建方式问题，不是代码缺陷；带 `-am` 后消失。

### 0.3 业务事实来源与《美团订单业务闭环现状核验报告》的纳入

#### 0.3.1 事实来源优先级

| 优先级 | 来源 | 性质 | 本文使用方式 |
|---|---|---|---|
| **① 当前代码与契约** | 当前 HEAD 源码、`application-dev.yml`、美团/淘宝/京东/富友接入契约、根 [README.md](../../README.md) | 权威现状 | **V4 起**凡「已实现到什么程度」以代码与这些契约为准；**V7** 以四渠道契约与 §0.5 为准 |
| **①b 历史报告** | **《美团订单业务闭环现状核验报告》** | 任务提供。**仓库中不存在同名文件** | **仅**作为 441 五层手工链路当时口径。与后续提交冲突的条目（仅 441、退款未实现、淘宝未接入）已过期 |
| ② 补充 | [P1-A4 关闭与美团示例复盘](../investigation/developer-edition/P1-A4-closeout-and-meituan-example-review.md)（2026-12-26） | 阶段记录，非权威 | 补充关键 ID、验收项明细、遗留问题 G-1..G-4 登记 |
| ③ 补充 | [E5-02 架构复盘](../investigation/developer-edition/E5-02-meituan-order-example-architecture-review.md)（2026-12-23） | 阶段记录，非权威 | 补充通用能力盘点、侵入点 I-1..I-4 识别 |
| ④ 参考 | [R2 四渠道接入清单](../investigation/legacy-system-survey/R2-four-channel-ingestion-inventory.md)（2026-12-25） | 旧系统只读调查，非权威 | **仅**用于说明各来源协议客观差异，**不**代表新平台能力 |
| ⑤ 参考 | [41 POS 堂食协议审查](../investigation/production-evidence/41-pos-dine-in-protocol-and-payload-audit.md)（2026-12-06） | 旧系统只读调查，非权威 | **仅**用于确认富友/富智云与堂食的归属关系（见 §6.3） |

> **仓库中不存在该报告文件，不代表该报告不可用。** 报告内容已由任务提供，本文将其作为业务事实依据纳入。这一区分很重要：文件缺失只影响「可点击追溯性」，不影响「事实可用性」。因此本文对美团业务的结论标注为「**报告依据**」，而非「仓库记录依据」。

#### 0.3.2 核验报告的关键事实（本文据此校准）

以下为报告给出的关键事实，本文全部章节据此校准。**任何与报告冲突的推断均已删除或降级。**

| # | 报告关键事实 | 对本文的影响 |
|---|---|---|
| R-1 | 回调、原始报文留存、Outbox/Kafka、Task Control、Worker Runtime **已有真实运行证据** | C-01/C-02/C-04/C-05 可维持 L4，但须标注「证据来自报告，非本次执行」 |
| R-2 | 订单解析与标准化**仅部分实现**，当时**不能认为所有订单类型都已接入** | **V4 仍成立「订单未全覆盖」**；但已不能写成「只有 441」。当前另有 440/855/969/退款 part·agree **观察级 ODS**（非统一订单状态、非全仓层） |
| R-3 | ODS/DWD/DIM/DWS/ADS **有过真实 dev 链路证据**，但**不能据此认定自动编排已经实现** | 五层闭环标注为「**手工触发的链路验证**」，非「自动编排」 |
| R-4 | **Scheduler 尚无实际调度实现** | C-18 / G-7 结论不变，但提升为「已被报告确认」而非「代码推断」 |
| R-5 | **ODS 到 ADS 的完整自动触发链路尚未实现** | §5.3「五层端到端闭环成立」必须限定为「**逐层手工触发**下成立」。**V3 更新**：441 的 **ODS → DWD 已实现自动发布**（Task Control 触发，见 §5.4）。**V4 更新（2026-12-31）**：**DWS → ADS 的任务创建与发布均已自动**。**V5 更新（2026-12-31）**：**DWD → DIM 的任务创建已自动**（`schemaVersion=3` 事件 → `PublicationCommittedDwdDimService`，幂等身份 `(task_type, ods_row_ref)`），DIM 发布复用既有 `MeituanDimPublicationTrigger`。**仍为手工的只剩 DIM → DWS 任务创建** |
| R-6 | **Publication 编排仍有业务专用限制** | C-09 限制项需补充「发布编排存在业务专用耦合」（`OdsPublicationOrchestrator` 硬编码 ODS v1） |
| R-7 | **DWS 输入发布边界、跨运行仲裁、多日版本管理存在限制** | G-8 维持；C-13 限制项补充「跨运行仲裁缺失」。**V9 更新**：DWS 输入已改为只读**已发布** DWD Manifest 成员（`PublishedDwdOrderDailySource`），未发布 DWD 行不再可见；跨运行仲裁与多日版本限制仍在 |
| R-8 | **支付与退款业务不能认定为完整实现** | **V4**：支付仍是观察、非流水；退款已有 **代运营部分退款 part/agree 观察级 ODS**，仍**不能**认定为完整退款业务 |
| R-9 | **历史测试报告不能替代本次真实运行验证** | §0.2 的 L3/L4 结论必须标注「引用历史记录，本次未复现」 |

#### 0.3.3 报告与阶段记录的差异标注

以下差异已逐条核对。**凡报告与阶段记录不一致处，以报告为准**，并在此保留差异说明以便追溯。

| # | 议题 | 核验报告口径 | 阶段记录口径 | 本文采用 | 差异性质 |
|---|---|---|---|---|---|
| D-1 | 五层闭环完成度 | 有真实 dev 链路证据，**但自动编排未实现** | P1-A4 表述为「五层端到端真实闭环已成立」 | **报告口径**：链路成立但**需手工逐层触发** | **表述差异**。P1-A4 的「闭环」指数据链路可走通，不含自动编排。本文明确区分二者 |
| D-2 | 订单接入完整度 | 解析与标准化**仅部分实现**，不能认为所有订单类型已接入 | P1-A4 表格逐层标「已实现」，未强调覆盖范围 | **报告口径 + V4 代码** | **范围差异**。P1-A4「已实现」= 该层链路存在。V4：441 有五层；440/855/969 为独立观察 ODS，**不得合并成统一订单状态** |
| D-3 | 支付业务 | **不能认定为完整实现** | P1-A4 标「支付观察（非支付流水）已实现」 | **一致**（措辞不同） | 无实质冲突。二者都否定「支付完整实现」。本文统一表述为「支付观察，非支付流水」 |
| D-4 | 退款业务 | **不能认定为完整实现** | P1-A4 标「未实现」；E5-07 核验的旧接入已移除 | **V4 代码** | **已过期「退款未实现」**。当前是新的观察级切片（part/agree），不是完整退款业务，也不是 E5-07 那套实现 |
| D-5 | Publication 编排 | **仍有业务专用限制** | P1-A4 未单列此项为遗留问题 | **报告口径**（补充为 C-09 限制） | **遗漏差异**。P1-A4 未登记，本文补入 |
| D-6 | DWS 跨运行仲裁 / 多日版本 | **存在限制** | E5-02/E5-03 已识别「`claim_generation` 不可跨 work_item 比较」；P1-A4 登记「多日趋势未实现」 | **一致** | 无冲突。本文已在 C-13 / G-8 记录 |
| D-7 | 证据时效 | **历史测试报告不能替代本次真实运行验证** | 阶段记录以当时执行为准 | **报告口径** | 本文所有 L3/L4 一律标注「历史记录，本次未复现」 |

> **对 D-1/D-2 的说明（重要）**：这两条不是「谁错了」，而是**「已实现」这个词的粒度不同**。P1-A4 的「已实现」= 该层代码与链路存在且曾跑通；报告的「部分实现」= 该层的业务覆盖面不完整、自动编排缺失。本文统一采用**更严格的报告口径**，并在所有相关位置显式区分「链路存在」与「能力完整」。

#### 0.3.4 本次核验的边界声明

- 未重新调查整个仓库。只读取完成分类所必需的代码与文档。
- 未启动或重启任何服务，未使用 Docker，未写数据库，未提交 Git，未修改任何 Java / DDL / 配置 / 其他文档。
- **V3/V5 当时未取得新的 L3 / L4。** V7 模块回归见 §0.5（dev 测试库 Failures/Errors=0，Doris IT 未跑），**仍不是**真实平台 L4。
- 未重新核验团购 / 抖音协议。富友堂食语义仍 UNCONFIRMED。

### 0.4 V5 历史能力基线（2026-12-28，HEAD `e31f2d7` + 当时未提交 P5）

本节是 **V5 当时快照，不是当前事实**。当时对照工作区代码与已有验收记录更新统计，**未启动服务、未重跑集成测试、未连生产平台**。证据分层如下（仅描述 V5 当时口径）：

| 层级 | 含义 | 当前适用 |
|---|---|---|
| **代码已实现** | `main` 源码与配置存在 | 美团 441/退款 part·agree/440/855/969、淘宝 217、**富友订单推送观察 ODS**、平台骨架 C-01..C-18 |
| **自动化测试存在** | 对应单测/集成测类在仓库中 | 三来源均有 Controller/Service/Writer/Reader 测试；本版未重跑 |
| **Dev 合成/脱敏数据端到端** | 九服务 + 测试密钥重算验签 + 合成或脱敏样本 | 美团 441 五层（P1-A4）；美团 440/855/969/退款观察 ODS（根 README）；淘宝 217（[淘宝接入契约](../integration/taobao-shangou-ingestion.md)）；富友订单推送（2026-12-28，[富友接入契约](../integration/fuiou-order-push-ingestion.md)；`orderType=01/02/03` 分别发布查询） |
| **真实平台验签** | 用生产密钥与真实回调验签 | **尚未验证**。美团、淘宝、富友现有 e2e **都不是**真实平台验签 |

**已被三个来源共同验证的平台能力**（调用链与配置，不是类名）：原始回调表 `ingestion_source_raw_callback`；`IngestionEventService` 同事务 Outbox；`sourceId` → `taskType` 路由（dev 已登记 **4 条美团 + 1 条淘宝 + 1 条富友 = 6 条**）；Task Control；Worker Claim / Executor 注册表；`WorkerOutputTypeRegistry`；独立 Doris Storage Profile；Manifest / 按表核验插件 / Publication / Pointer；Data Service Dataset + Reader。

**必须保持来源专属的部分**：回调协议与入口、验签算法、ACK 文本、字段与业务语义、ODS 表与 Executor。平台**没有**统一回调模板（G-2 **暂不抽取**，见 §3）。

> **V5/V6 基线已过期。** 上表「京东未写、淘宝仅 217、富友无 DWD、路由 6 条」不得当作当前事实。当前以 §0.5 与 §1.2 为准。

### 0.5 V7 四渠道现状与模块回归（2026-12-30，HEAD `c7eb18e`）

对照当前源码、DDL、接入契约、美团验收手册与 2026-12-30 模块测试。**本轮未重跑 Dev E2E、未执行真实 Doris IT、未连接生产、未使用 Docker。** 本分支成果**不是**已合并 `main`。

**证据分层（不得混用）：**

| 层级 | 含义 | 本 HEAD 适用 |
|---|---|---|
| **代码已实现** | 本 feature 分支 HEAD 源码与配置存在（**未合入 `main`**） | 四渠道切片见下表；平台骨架 C-01..C-18 |
| **自动化测试通过** | 2026-12-30 模块回归 Failures/Errors=0 | 见下「模块回归」；**不等于** Doris IT 通过 |
| **Dev 合成验收** | 本机 `java -jar` + 测试密钥/脱敏或合成样本 + 共享 Dev 中间件 | 各接入契约 `DEV_E2E_ACCEPTED` / 美团手册 §A；证据等级 `SYNTHETIC_TEST` |
| **真实平台验签 / 真实 OpenAPI** | 生产密钥或真实第三方 HTTP | **一律 UNVERIFIED** |

**四渠道 Developer Edition 闭环（当前事实）：**

| 渠道 | 代码 | 自动化测试 | Dev 合成验收 | 真实平台 | 闭环边界 |
|---|---|---|---|---|---|
| **美团外卖** | 441 ODS→DWD→DIM→DWS→ADS；440/855/969/退款 part·agree 观察 ODS | 有；2026-12-30 模块回归含 ingestion IT | 2026-12-29 手册 §A `DEV_E2E_ACCEPTED`（部分）；Gateway+API Key 仅美团 DWS query v2 有证据 | UNVERIFIED | DWD 及后续层**手工** `POST /internal/tasks` + 手工发布。Pointer 默认只暴露当前版本；855/969 共用 meal sourceId 时当前 Pointer 只见最新一行 |
| **淘宝闪购** | 217 观察 ODS；217 触发 getOrder ODS；退款商品查询 ODS（23/25/33/35/37/39，需 217 锚点）；订单头 DWD；商品明细 DWD | 有 | 217 / getOrder / 退款查询 / 头 DWD / 明细 DWD 均有契约内 `DEV_E2E_ACCEPTED`（合成 + Mock HTTP） | UNVERIFIED（验签与 OpenAPI） | DWD 为手工 `DATA_TRANSFORM`（`taobao-shangou-order-header` / `taobao-shangou-order-items`）+ 手工发布。默认 Pointer 只暴露当前发布版本；按 `orderId` 查询。未再发布时新单号当前 Pointer 可为 0 行 |
| **京东外卖** | newOrder 观察 ODS；newOrder 触发 `order/es/query` ODS；订单头 DWD | 有 | newOrder ODS 2026-12-29；详情 ODS 与头 DWD 2026-12-30（合成 Form + Mock HTTP） | UNVERIFIED | 手工 `DATA_TRANSFORM` `jd-waimai-order-header`。其余 21 类消息、金额拆分/应结/AFS **未实现**。Gateway **UNVERIFIED** |
| **富友 `orderType=01` 候选订单头** | 订单推送观察 ODS（01/02/03 原文入库）；候选头 DWD 仅 `01` 进入 | 有 | ODS 2026-12-29；候选头 2026-12-30 | UNVERIFIED | 规则 `FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01`：`02`/`03` 排除。`amount_unit` / `time_epoch` / 堂食语义均为 **UNCONFIRMED**，**不是**已确认堂食模型。手工 `DATA_TRANSFORM`。支付推送是独立切片，不是本闭环 |

**共同限制（四渠道都成立）：**

1. DWD 与 Dataset 发布**当前需要手工触发**（一 `sourceId` 一路由到观察 `taskType`；scheduler 空壳）。
2. Data Service **默认读当前 Pointer**；一次发布通常对应单次 Worker 输出。历史版本须钉 `datasetVersionId`。不得把「当前 Pointer 查询」写成全历史或多订单全集。
3. 合成密钥 / PE-43 脱敏样本 / Mock HTTP **不是**真实第三方平台验收。

**2026-12-30 模块回归（dev 测试库，非生产）：**

环境：MySQL `192.168.1.50:3306`（`ingestion_test_db` / `worker_runtime_test_db` / `platform_management_test_db` / `data_service_test_db`）；Kafka `192.168.1.51:9092`；**未**设 `DORIS_IT_ENABLED`；**未**执行真实 Doris Writer/Reader IT。

| 模块 | Tests | Skipped | 结果 |
|---|---|---|---|
| platform-contracts | 160 | 0 | SUCCESS |
| platform-contracts-example | 152 | 0 | SUCCESS |
| ingestion | 230 | 0 | SUCCESS |
| worker-runtime | 633 | 31 | SUCCESS |
| platform-management | 327 | 10 | SUCCESS |
| data-service | 326 | 39 | SUCCESS |
| **合计** | **1828** | **80** | **全部 BUILD SUCCESS；Failures/Errors = 0** |

80 项 Skip 是 `DORIS_IT_ENABLED` / Round6 Doris 探测等门控，**不代表** Doris 集成测试通过。契约模块在本机无 MySQL 时已绿；ingestion 及三服务 IT 在上述 dev 测试库上通过。

dev 路由（`services/task-control/src/main/resources/application-dev.yml`）当前 **11 条**：美团 4 + 淘宝 3 + 富友 2 + 京东 2。

---

## 1. 平台定位与目标

### 1.1 平台是什么

平台的职责是提供**架构骨架、基础能力与通用能力**；具体业务的数据接入、转换、整合、指标计算与查询由程序员在业务模块中基于平台骨架开发。

平台**不是**业务系统，也**不是**美团专用管道。美团订单是第一个业务示例（first example），不是平台唯一业务。

### 1.2 平台承接的目标范围

平台将逐步承接旧系统 `trade-flow` 的数据处理与分析职责。

**A1 修正（V3）：业务状态三分法。** 以下三态**互斥且必须逐业务标注**，不得混用：

| 状态 | 定义 | 判定依据 |
|---|---|---|
| **存量业务迁移** | 旧系统 `trade-flow` **已接入并在生产运行**，新平台尚未承接或仅部分承接 | 旧系统有接入代码 + 生产事件/事实数据 |
| **新平台已承接业务** | 新平台已完成该业务的接入、转换、发布与查询闭环（含验收证据） | 新平台有代码 + 真实运行验收记录 |
| **未来新增业务** | 旧系统**也没有**，属业务新增需求 | 旧系统无接入代码，或仅有非生产形态 |

| 业务大类 | 具体来源 | 旧系统（trade-flow）状态 | 新平台（data-platform）状态 | **三态归类** |
|---|---|---|---|---|
| **外卖订单** | 美团 | **已接入，生产运行** | **部分承接**：441 订单头 + 后续 DWD/DIM/DWS/ADS；440 配送观察 ODS；855/969 出餐观察 ODS；代运营退款 part/agree 观察 ODS。均非统一订单状态机 | **新平台已承接业务**（范围见 §5.4，不等于美团全量） |
| **外卖订单** | 淘宝闪购 | **已接入，生产运行** | **部分承接**：217 观察 ODS + getOrder ODS + 退款商品查询 ODS + 订单头/商品明细 DWD（手工 `DATA_TRANSFORM`）。合成 Dev E2E。**不是** 51 类全量，**不是**真实淘宝验签/OpenAPI | **存量业务迁移（部分承接）** |
| **外卖订单** | 京东 | **已接入，生产运行** | **部分承接**：newOrder 观察 ODS + `order/es/query` ODS + 订单头 DWD（手工 `DATA_TRANSFORM`）。合成 Dev E2E。其余消息/AFS/应结 **未做** | **存量业务迁移（部分承接）** |
| **堂食订单（旧系统归类）** | 富友 / 富智云 | **已接入，生产运行** | **部分承接**：订单推送观察 ODS + **`orderType=01` 候选订单头 DWD**（堂食语义 UNCONFIRMED）。**不是**已确认堂食模型。支付推送为独立切片。会员 **未做** | **存量业务迁移（部分承接）** |
| **团购数据** | 美团团购 | 未接入（旧系统美团仅外卖回调） | 未接入 | **未来新增业务** |
| **团购数据** | 抖音团购 | 未接入 | 未接入 | **未来新增业务** |

> **A1 关键纪律（不得违反）**：
> 1. **淘宝闪购、京东、富友是「存量业务迁移」，不是「尚未存在的新业务」。** 三者在旧系统均已接入并有生产数据（旧系统证据见 [R2](../investigation/legacy-system-survey/R2-four-channel-ingestion-inventory.md) §7.1：美团 3872 万、淘宝 1961 万、京东 662 万条来源事件；富智云订单 2110 万 + 支付 2128 万条）。把它们描述为「新业务」会低估迁移工作量与业务影响面。
> 2. **美团是「新平台已承接业务」，但承接范围仍有限** —— 441 有数仓后续层；440、855、969、退款 part/agree 只到**观察级 ODS**。支付仍无流水。不得把多种通知合成一个订单状态。不得因为美团已跑通就认定京东/富友已具备同等深度（京东无五层、无 Gateway 证据）。
> 2b. **淘宝/京东/富友均为部分承接**，见 §0.5；**不得**写成「未接入」或「迁移完成」。
> 3. **团购数据是「未来新增业务」** —— 旧系统与新平台都没有，不属迁移范围。

**接入形态（引自 R2 / 41 号记录，非本文核验）：**

| 来源 | 接入形态 |
|---|---|
| 美团 | form/query string 回调，MD5 验签 |
| 京东 | form + 内嵌 JSON（可 AES），MD5 大写验签 |
| 淘宝闪购 | JSON（`message` 内嵌 JSON 字符串），MD5 大写验签 |
| 富友 / 富智云 | JSON（内嵌 `keySign`），MD5 文本级切除验签；`orderType=01` 小程序堂食 |

**分类口径的三条硬约束：**

1. **富友是堂食订单，不是外卖订单。** 依据 [41 POS 堂食协议审查](../investigation/production-evidence/41-pos-dine-in-protocol-and-payload-audit.md)：富友 `orderType=01` 为「小程序堂食订单类型」，`orderType=02` 为外卖且被旧系统代码 `FuiouEventClassifier.isDelivery` **明确排除**，`orderType=03` 为收银机支付、不能直接认定为堂食订单。因此富友在本文中**唯一**归属为堂食订单来源。
2. **外卖订单 = 美团 / 京东 / 淘宝闪购三家。** 不得把富友并入外卖订单类别，即使其报文形态（JSON + 验签）与外卖渠道相似。
3. **团购数据 = 美团团购 / 抖音团购。** 团购是「先购后核销」模型，与外卖、堂食都不同构；美团团购与外卖同属美团集团但**是不同产品线、不同回调、不同数据模型**。

> **历史修正记录**：
> - V1 将富友标为「富友 / 富智云外卖」，并把「堂食订单（POS）」单列为来源未知的一类 → **V2 修正**为「富友 = 堂食订单」。
> - V2 仅区分「已接入 / 未接入」，未区分旧系统状态 → **V3（A1）修正**为三态，明确淘宝闪购/京东/富友是存量迁移而非新业务。
> - V3 仍写淘宝未接入、美团仅 441、富友未接入 → **V4 修正**为淘宝仅 217、美团观察切片已扩、富友暂停等真实样本、京东暂缓。
>
> 上表「接入形态」列引用旧系统记录，用于说明差异客观存在，**不代表**新平台已具备对应适配能力。

### 1.3 平台能力的分层口径（本文采用的分类基准）

本文按「换业务是否需要改平台代码」判定一项能力是否属于平台通用能力：

- **平台通用能力**：不含来源、订单、支付、退款等业务语义；新增一类业务时**零改动**或仅**声明式注册**即可复用。
- **业务扩展能力**：由程序员在业务模块实现，平台只提供扩展点契约。
- **平台缺口**：当前影响**多个**业务接入、处理、发布或查询的真实缺失能力。

判定依据是代码中的真实约束，不是文档描述。例如 `WorkerOutputTypeRegistry` 以 `output_type` 查表分派、`PhysicalOutputVerifierPluginRegistry` 以 `table()` 派生白名单 —— 这两处已无业务分支，故计为通用能力。`OdsRowReference` 表白名单已改为调用方传入的集合（Worker Runtime `worker-runtime.ods-row.allowed-tables`）。`OdsRowReader` 列集已下沉到 `OdsRowTableSource`；新表仍须新增 Source 并由 `DorisWorkerOutputConfiguration` 显式装配（详见 §3 G-1）。

---

## 2. 平台架构能力清单（已具备）

### 2.1 服务与模块总览

| 部署单元 | 模块 | main 类数 | 业务引用情况 |
|---|---|---|---|
| `platform-common-core` | 共享模块 | 1 | 零业务引用 |
| `platform-contracts` | 共享契约 | 42 | 表白名单已参数化；`OdsRowReader` 列集已下沉到 `OdsRowTableSource`，见 §3 G-1 |
| `platform-contracts-example` | 业务契约（示例） | 66 | 100% 业务（美团五层 + 观察 ODS + 淘宝/京东/富友 ODS 与 DWD 行契约） |
| `platform-observability-starter` | 共享模块 | 2 | 零业务引用 |
| `ingestion` | 执行面 | 39 | 通用入口 + `source/meituan/` 9 个类 + `source/taobao/` 8 个类 + `source/fuiou/` 8 个类 |
| `task-control` | 控制面 | 19 | Java 层零来源名引用 |
| `worker-runtime` | 执行面 | 132 | 框架 + 渠道 Executor/Writer + `DATA_TRANSFORM` Handler 收集；Lookup 与 ODS Source 仍由配置类显式装配 |
| `platform-management` | 控制面 | 92 | 状态机 + 按表核验插件 `@Component` 收集（见 C-10） |
| `data-service` | 数据服务 | 57 | 框架 + **21** 个业务 `Doris*PhysicalReader` + 2 个 POC Reader + 1 个公共 `DorisPhysicalReader` + `LocalFilePhysicalReader` |
| `gateway` | 入口 | 5 | 零业务引用 |
| `identity` | 控制面 | 6 | 零业务引用 |
| `pipeline` | 执行面 | 5 | 零业务引用 |
| `scheduler` | 控制面 | 1 | 零业务引用（**空壳**） |

> 类数由 `find ... -path "*main*" -name "*.java" | wc -l` 实测。

### 2.2 平台通用能力逐项清单

以下每项均给出：能力、所属模块、实现位置、程序员如何使用、证据、当前限制。

---

#### C-01 统一事件接入与原始报文可靠留存（Outbox）

- **所属模块**：`services/ingestion`
- **实现位置**：`IngestionEventController`（`/internal/ingestion/events/{ORDER|PAYMENT|REFUND}`）、`IngestionEventService`、`IngestionOutboxPublisher`、`IngestionOutboxStore`
- **程序员如何使用**：业务来源适配器**不得**直接写 Kafka 或 `ingestion_record`，只调用 `IngestionEventService.ingest(...)`。该方法在同一本地事务内写 `ingestion_record` + `ingestion_event_outbox`，请求事务内**从不**调用 Kafka。
- **关键机制**（代码可读）：
  - 幂等键：`UNIQUE KEY uq_ingestion_record_idempotency (source_id, business_event_type, source_event_id)`（`V1__create_ingestion_intake_tables.sql:17`）
  - 重复但正文摘要不同 → `IngestionConflictException`，不静默覆盖
  - 正文强制 JSON 对象：`PAYLOAD_JSON_OBJECT_REQUIRED`（`IngestionEventService:75`）
  - 单条上限 `ingestion.event.max-payload-bytes`，默认 1 MiB
- **证据**：**L1** + **L2**（`IngestionEventControllerTest`、`IngestionEventServiceTest` 等在 `services/ingestion` 本次 59 用例中通过）+ **L4-限**（报告 R-1 确认「回调、原始报文留存、Outbox/Kafka 已有真实运行证据」；E2-02-04 2026-12-23 真实回调全链路 PASS，**本次未复现**）
  - **等级说明**：能力**完整度**为「通用机制成立」。美团与淘宝 217 均调用同一 `ingest()`。`business_event_type` 仍仅 3 类、通用入口仍仅 JSON；外部回调仍必须走专用 Controller。
- **当前限制**：
  1. `business_event_type` 被 DDL CHECK 约束固定为 `('ORDER','PAYMENT','REFUND')`（`V1:20`）。新增事件族必须同时改枚举、CHECK 与 Gateway 路由。
  2. 通用入口 `consumes=application/json` **且**要求 5 个 `X-*` 头。非 JSON、无自定义头的外部回调**无法**走此入口，必须像美团那样另建专用 Controller。
  3. 原始报文以 `LONGBLOB` 明文存于 `ingestion_record.raw_payload`；PII 治理结论见 §3 G-6。

---

#### C-02 外部回调专用入口模式（协议适配隔离）

- **所属模块**：`services/ingestion`
- **实现位置**：`source/meituan/MeituanCallbackController`（form，`POST /internal/ingestion/meituan/callbacks/{notifyType}`）；`source/taobao/TaobaoCallbackController`（JSON，`POST /internal/ingestion/taobao/callbacks/order-effective`）；`source/fuiou/FuiouOrderPushController`（JSON，`POST /order/store-push`）
- **程序员如何使用**：为每种外部协议新建**独立 Controller**，保持原始 `byte[]` 接收，自行完成验签 → 类型识别 → 字段校验 → 映射为平台内部 JSON → 调用 `IngestionEventService.ingest()`。**不修改** `IngestionEventController`。
- **关键机制**：三个来源都遵守「原始留存 → 验签 → 识别 → 校验 → 映射 → Ingestion → **只有 Ingestion 提交成功后才 ACK**」。**ACK 文本来源专属**：美团 `{"data":"ok"|"fail"}`；淘宝 `{"message":"ok"}` / `400` / `fail.`；富友 `resultCode=000000` / `999999`。
- **证据**：**L1** + 自动化测试类存在 + **Dev 合成/脱敏 e2e**（美团 441/440/855/969/退款 part·agree、淘宝 217、富友订单推送，见根 README 与接入契约）。**真实平台验签尚未验证**。
  - **等级说明**：这是三个来源各自实现的**模式复用**，不是平台 SPI。不得把三种协议合成一套回调模板（G-2 暂不抽取）。
- **当前限制**：
  1. **这是「模式」而非「抽象」**：平台没有 `CallbackAdapter` SPI。美团 9 个类、淘宝 8 个类、富友 8 个类，结构相似但验签/解码/ACK **不同构**。
  2. 可复用部分是**调用 `IngestionEventService` 与留存表**，不是统一 adapter 契约。
  3. 三端 e2e 均使用**测试密钥重算验签**（富友另用 PE-43 脱敏样本），不等于生产验签。
  4. 美团订单头完整解析仍主要在 441；440/855/969/退款是**独立观察**，不是 441 的状态补丁。淘宝/京东/富友现状以 §0.5 为准；富友候选头 **不是**已确认堂食模型，支付推送是独立切片。

---

#### C-03 来源路由（配置驱动，精确匹配）

- **所属模块**：`services/task-control`
- **实现位置**：`IngestionSourceRoutes`（`task-control.ingestion.routes`）、`IngestionSourceRouteValidator`、`IngestionRecordAcceptedService`
- **程序员如何使用**：在 `application-dev.yml` 的 `task-control.ingestion.routes` 下登记 `sourceId → {pipeline-id, pipeline-version, task-type}`。dev 当前 **11 条**：美团 4（order/refund/delivery/meal）+ 淘宝 3（`taobao-shangou-order` / `taobao-shangou-order-detail-query` / `taobao-shangou-refund-food-query`）+ 富友 2（`fuiou-order-push` / `fuiou-payment-push`）+ 京东 2（`jd-waimai-new-order` / `jd-waimai-order-detail-query`）。
- **关键机制**（已实现的强校验，均启动期失败关闭）：
  - `sourceId` 精确匹配、大小写敏感，不做前缀/通配
  - YAML key 含 `.` / `:` 必须方括号转义，否则 `INGESTION_SOURCE_ROUTE_KEY_MISBOUND`（比对配置源原始 key 与绑定结果）
  - `pipelineId` 必须 UUID、版本形如 `v1`、`taskType` 与 `sourceId` 合法
  - `SOURCE_ID_PATTERN` 单点定义（`[A-Za-z0-9][A-Za-z0-9._:-]{0,127}`），启动期与运行期共用
- **证据**：**L1** + **L2**（`IngestionSourceRoutesTest`、`IngestionSourceRouteValidatorTest`、`IngestionSourceRoutesBindingTest`）+ **L4-限**（dev 真实路由生效，见 E2-02-04；**本次未复现**）
  - **等级说明**：多 `sourceId` 并行路由已在 **dev 配置与合成 e2e** 上验证（11 条，见 §0.5）。仍不是运行时动态路由。
- **当前限制**：
  1. **一个 `sourceId` 只能映射到一个 `taskType`**。`business_event_type` 入库但**不参与路由**。当前做法是**拆 sourceId**（美团 4 族、淘宝查询/退款查询、京东详情查询均独立 sourceId），而不是在同一 sourceId 上按 notifyType 二级分派。855 与 969 **共用** `meituan-waimai-meal`。
  2. 路由是**静态配置**，没有运行时管理 API。新增来源需要改 YAML 并重启。
  3. 拆 sourceId 可避开「多语义压进一个 Executor」，但 G-3 在「单入口多族且不愿拆 sourceId」时仍适用。

---

#### C-04 任务执行权威状态与结果裁决（Fencing）

- **所属模块**：`services/task-control`
- **实现位置**：`TaskExecutionService`、`TaskExecutionController`（`/internal/tasks`）、`TaskExecutionResultKafkaConsumer`、`TaskExecutionInboxService`、`TaskExecutionConsumerRetryService`、`TaskExecutionDeadLetterService`
- **程序员如何使用**：不需要写任何代码。只要在路由里指定 `task-type`，任务生命周期（创建 → 尝试分配 → 结果裁决 → 重试 → DLT）自动生效。
- **关键机制**（代码可读）：
  - 唯一权威状态在 `task-control` 自己的库（V1–V7 共 7 个 Flyway 迁移）
  - 结果接受前校验 task / attempt / 当前状态 / `fencingToken`；旧 attempt 结果不得改写全局状态
  - 重试分类记录在 `task_execution_consumer_retry`（`last_error_code` / `first_failed_at` / `DLT_PENDING`）
  - DLT 转发只有 **Broker 确认 + 本地 Ledger 记录成功** 后才提交源 Offset（`TaskExecutionDeadLetterService`）
- **证据**：**L1** + **L2**（`TaskExecutionServiceTest` 等，`services/task-control` 本次 44 用例）+ **L4-限**（报告 R-1 确认 Task Control 有真实运行证据；E2-02-04 真实链路中 Task Control 建任务并发布执行请求。**本次未复现**）
  - **等级说明**：主路径已覆盖美团多 sourceId 与淘宝 217。**重试分类与 DLT** 的历史证据见 [E5-07](../investigation/developer-edition/E5-07-refund-message-reliability-review.md)（当时退款**无路由**）；该文核验的接入已移除。**当前退款有独立路由与 Executor**，E5-07 的「无路由进 DLT」**不再描述当前退款主路径**。
- **当前限制**：
  1. **DLT Topic 无代码消费方**。消息可靠进入 DLT 并可查询 Ledger，但没有自动重放/告警消费者。
  2. 两个 Ledger（`task_execution_consumer_retry`、`task_execution_dead_letter`）**无 HTTP 查询入口**，只能查库。
  3. 未知退款形态仍显式失败（`MEITUAN_REFUND_NOTIFY_TYPE_UNSUPPORTED`），不是静默丢失。

---

#### C-05 Worker Claim / Lease / 轮询执行框架

- **所属模块**：`services/worker-runtime`
- **实现位置**：`WorkerExecutionRunner`、`WorkerExecutionClaimRepository`、`WorkerExecutionPollingLoop`、`RunnerClaimBudget`
- **程序员如何使用**：不需要写框架代码。新增业务只需实现 `WorkerExecutor`（见 C-06）。
- **关键机制**（代码可读，`WorkerExecutionRunner`）：
  - Runner 在 Executor 运行期间**从不持有数据库事务**
  - 心跳续租失败 → 标记 `leaseLost` → **抑制结果提交**（`stopAndGetCurrentClaim` 抛 `WORKER_EXECUTION_CLAIM_FENCED`），使孤立输出不可能变成已提交结果
  - 输入解析发生在快照加载之后、Executor 执行之前，不持事务
  - 按 `inputRef` scheme 分派解析器（见 C-07）
- **证据**：**L1** + **L2**（`WorkerExecutionRunnerTest`、`WorkerExecutionPollingLoopTest`、`WorkerOutputTypeRegistryTest`）+ **L4-限**（报告 R-1 确认 Worker Runtime 有真实运行证据；E2-02-04 真实链路中 Worker 领取并执行任务。**本次未复现**）
  - **等级说明**：真实运行证据覆盖「领取 → 执行 → 回传结果」主路径。**轮询循环为 opt-in 且默认关闭**，故「持续轮询运行」不属已验证范围。
- **当前限制**：
  1. 轮询循环是 **opt-in**（需显式开启），默认关闭。因此「自动持续消费」**未验证**。
  2. 无 metrics / tracing，仅 Correlation ID。
  3. 同一 Claim 重试幂等在 ADS 全链路**未验证**（P1-A4 遗留 G-3）。

---

#### C-06 Executor 扩展点（`WorkerExecutor` SPI）

- **所属模块**：`services/worker-runtime`
- **实现位置**：`WorkerExecutor`（接口）、`WorkerExecutorRegistry`、`WorkerExecutionContext`、`WorkerExecutionResult`
- **程序员如何使用**：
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
- **关键机制**（`WorkerExecutor` 的 Javadoc 即契约）：
  - Executor 拿到的是**不可变授权快照** + **已校验的只读输入字节**
  - **拿不到** Claim 凭据、仓储、数据库连接、输出 Writer、发布控制权
  - `WorkerExecutorRegistry` 启动期校验：`taskType` 必须匹配 `[A-Z][A-Z0-9_]{0,63}`；重复 `taskType` **直接启动失败**（不任选一个）
  - 冲突诊断会同时给出冲突 Bean 名与相关配置开关
- **证据**：**L1** + 2026-12-30 模块回归（§0.5）+ **既有 Dev 合成 e2e**（V7 **未重跑** Dev E2E）。Executor 含美团多层、淘宝观察/查询/DWD、京东观察/查询/DWD、富友推送与候选头、`DataTransformExecutor` 白名单。
  - **等级说明**：Executor **注册表**已被四渠道使用（不改控制面状态机）。具体 map 逻辑仍来源专属。不得把富友候选头写成已确认堂食模型。
- **当前限制**：
  1. **`PIPELINE_EXECUTION` 陷阱**：`MockWorkerExecutor` 与 `OrderWorkerExecutor` 共用该 taskType，靠 `worker-runtime.executor.mock.enabled` 互斥。新业务必须用独立 taskType。
  2. Executor 允许注入「无状态领域服务」，该服务可持有 `JdbcTemplate`（先例 `PublishedDwdOrderDailySource`、`AdsPublishedDwsOrderDailySource`）。**这条边界靠约定与代码评审维持，无编译期强制**。
  3. P1-A4 核验当时 6 个美团 Executor **零** `DataSource` / `JdbcTemplate` 真实注入。后续观察 Executor / 淘宝 Executor **V4 未逐个重核注入**，以代码评审约定为准。
  4. **`DATA_TRANSFORM` Handler 按接口收集**：生产 4 个 `DataTransformHandler`（淘宝头/明细、京东头、富友候选头）声明为 `@Component`；`DataTransformConfiguration` 收集 `List<DataTransformHandler>`。`DataTransformHandlerLookupFilter` 在全部 `BeanDefinitionRegistryPostProcessor` 完成注册后、实例化前按 Lookup **定义**是否存在决定是否保留该 Handler；缺少 Lookup 则移除并打日志，不阻止 Executor 装配。未注册 `transformId` 仍由 Executor 失败关闭为 `DATA_TRANSFORM_UNKNOWN`。**不是**开放任意转换引擎。
  5. **Lookup 与 ODS Source 仍显式装配**：`DorisWorkerOutputConfiguration` 仍 `@Bean` 声明淘宝/京东/富友 Lookup 以及 `MeituanOrderOdsRowSource` / `FuiouPaymentOdsRowSource`。不得把 Handler 收集写成「所有业务组件均已自动收集」。

---

#### C-07 输入引用 scheme 与解析器分派

- **所属模块**：`services/worker-runtime` + `platform-contracts`
- **实现位置**：`WorkerExecutionRunner.resolveInputs`、`IngestionRawPayloadResolver`、`OdsRowInputResolver` + `OdsRowReader`、`DwsWindowInputResolver`
- **程序员如何使用**：在 `inputRefs[].ref` 中使用对应 scheme；解析器由平台按 scheme 前缀自动选择，业务不改分派代码。

| scheme | 形态 | 解析器 | 用途 | 摘要校验 |
|---|---|---|---|---|
| `ingestion-record/{uuid}/raw-payload` | 平台生成 | `IngestionRawPayloadResolver` | 读原始报文 | 有 |
| `ods-row://{table}/{taskId}/{attemptId}/{fencingToken}/{claimGeneration}` | 业务构造 | `OdsRowInputResolver` | 读**恰好一行** ODS | 有（SHA-256） |
| `dws-window://{statDate}` | 业务构造 | `DwsWindowInputResolver` | 物化一个统计窗口参数 | 有（规范化 JSON 的 SHA-256） |

- **关键机制**：
  - 三个解析器**互不干扰**；未知 scheme 交给原始报文解析器，返回既有 `INGESTION_INPUT_REFERENCE_UNSUPPORTED`，不改变既有失败语义
  - **表白名单**由 Worker Runtime `worker-runtime.ods-row.allowed-tables` 配置（`local` / `dev` 已声明 `[ods_meituan_order, ods_fuiou_payment_push]`；`prod` / `test` 须按实际任务显式配置，未声明则全部拒绝）。增加白名单**不需要**修改硬编码表名
  - `OdsRowReader` **不再持有**固定 SELECT。列集由注入的 `OdsRowTableSource` 提供；当前显式装配 **2** 个 Source：`MeituanOrderOdsRowSource`（美团订单 26 列）、`FuiouPaymentOdsRowSource`（富友支付推送）。允许表名 ≠ 已有 Source。新表须新增 Source 并在 `DorisWorkerOutputConfiguration` 显式 `@Bean`。Claim 四元组只作绑定参数，**不存在拼接**；0 行 → `ODS_ROW_NOT_FOUND`，多行 → `ODS_ROW_AMBIGUOUS`（不静默取第一行）
  - `DwsWindowReference` 刻意**不含表名、不含规则版本、不含业务标识**，只认识 `windowType=STAT_DATE`
- **证据**：**L1** + **L2**（`OdsRowReferenceTest` 9、`OdsRowPropertiesConfigurationTest`、`OdsRowInputResolverTest`、`DwsWindowReferenceTest` 8、`DwsWindowInputResolverTest`、`IngestionRawPayloadResolverTest` 10）+ **L4-限**（`ods-row://` 与 `dws-window://` 在 dev DWD/DWS 真实执行中使用过；报告 R-1 确认 Worker Runtime 有真实运行证据。**本次未复现**）
  - **等级说明**：`ingestion-record/.../raw-payload` 已被美团与淘宝 217 使用。`ods-row://` 与 `dws-window://` 仍主要服务美团订单后续层。淘宝 217 **不使用** `ods-row://`（故不撞 G-1）。
- **当前限制**：
  1. **`OdsRowReference` 表白名单已参数化**：`parse(String, Set<String>)`，`null`/空集合失败关闭；允许表由 Worker Runtime `worker-runtime.ods-row.allowed-tables` 声明（`application-local.yml` / `application-dev.yml` 已列出 `ods_meituan_order` 与 `ods_fuiou_payment_push`）。**每个 Profile 须按实际会执行的 `ods-row://` 任务显式配置**；未配置则失败关闭。增加白名单**不需要**修改硬编码表名，也**不再改** `platform-contracts`。
  2. **列集已下沉**：`OdsRowReader` 按表分派 `OdsRowTableSource.selectSql()`。当前仅 2 个 Source，由 `DorisWorkerOutputConfiguration` **显式** `@Bean`，**不是**组件扫描。白名单中的表若没有对应 Source，读取时 `ODS_ROW_TABLE_UNSUPPORTED`。
  3. `dws-window://` 只支持 `STAT_DATE` 一种窗口类型，新增窗口类型必须显式扩展。

---

#### C-08 输出类型注册与幂等写入（`ClaimOutputTypeWriter` SPI）

- **所属模块**：`services/worker-runtime`
- **实现位置**：`ClaimOutputTypeWriter`（接口）、`WorkerOutputTypeRegistry`、`DorisWorkerOutputWriterAdapter`、`ClaimOutputSchema`、`ClaimRowCanonicalizer`
- **程序员如何使用**：实现三件套 —— ① 物理行契约（`implements CanonicalRow`，含 `canonicalBytes()` + `contentDigest()` 与一个 `ClaimOutputSchema` 常量）；② 物理写入端口与输出类型 Writer（`implements ClaimOutputTypeWriter`）；③ 将二者声明为 `@Component`，由 Spring 自动收集进 `WorkerOutputTypeRegistry`。
- **关键机制**（`ClaimOutputTypeWriter` Javadoc 即契约，顺序不可颠倒）：
  1. `parse`：把 Executor 输出正文解析成业务行；非法必须抛 `IllegalArgumentException` 带稳定错误码，**不能返回 null 冒充成功**
  2. `read`：按完整 Claim 四元组读已存在行（用于重试幂等与冲突判定）
  3. `insert`：**只做精确插入**，不实现「存在则更新」
  - 适配器逻辑：`read` 已存在且内容相同 → 跳过 insert（重试幂等）；已存在但内容不同 → `OutputConflictException`；不存在 → insert 后**必须读回确认**
  - `WorkerOutputTypeRegistry` 启动期拒绝：非法 output_type / 重复 output_type / **两个类型共用同一 Storage Profile**（会导致 Manifest 路由歧义）
  - `output_type` 存在但未注册 → `UNSUPPORTED_WORKER_OUTPUT_TYPE:<type>`，**不静默退回兼容路径**
- **可空列三处协同**（`ClaimOutputTypeWriter.nullableColumns()` 默认空集，既有行为完全不变）：
  | 位置 | 要求 |
  |---|---|
  | `ClaimOutputSchema.Column.nullable` | `true`，描述符写 `NULL` |
  | Doris DDL | 该列声明 `NULL` |
  | Writer | 覆盖 `nullableColumns()` |
  - 编码必须用 `ClaimRowCanonicalizer.canonicalBytesNullable`（`-1` 长度前缀）
  - **语义三分**：字段缺失 → 报错；JSON `null` / 空串 → NULL；可空声明**不得**扩大到 Claim 四元组、输入证据列或订单必备事实
- **证据**：**L1** + 测试类存在（**本次未执行，不得写成 L2 通过**）：`WorkerOutputTypeRegistryTest`、`NullableClaimOutputTest`、`ClaimOutputSchemaTest`、`ClaimOutputContentParserTest`、`ClaimRowCanonicalizer` 相关测试；业务侧现有 Writer 单测 `OdsMeituanOrderOutputTypeWriterTest`、`OdsMeituanRefundOutputTypeWriterTest`、`OdsMeituanDeliveryOutputTypeWriterTest`、`OdsMeituanMealOutputTypeWriterTest`、`DimMeituanOrderStatusOutputTypeWriterTest`、`DwsMeituanOrderStatusDailyOutputTypeWriterTest`、`AdsMeituanOrderDailyMetricOutputTypeWriterTest`、`OdsTaobaoShangouOrderOutputTypeWriterTest`、`OdsFuiouOrderPushOutputTypeWriterTest`。仓库中**没有** `DwdMeituanOrderOutputTypeWriterTest`，也**没有** POC `OdsOrderOutputTypeWriterTest` / `OdsPaymentOutputTypeWriterTest`。 **L4-限**（报告 R-1 确认 Worker Runtime 有真实运行证据。`execution/output` 下 `implements ClaimOutputTypeWriter` 共 **23** 个类（含 2 个 POC），均 `@Component`，由 `DorisWorkerOutputConfiguration` 扫描收集进 `WorkerOutputTypeRegistry`；对应 `Doris*Writer` 物理端口 **23** 个。旧文「6 / 12 个输出类型」过期，不得沿用。各类型是否都有 Dev 写入并读回，以接入契约为准；**本次未复现、未重跑测试**）
  - **等级说明**：重试幂等与内容冲突判定的真实路径只有 `DorisOdsPaymentWriterAdapterIntegrationTest`（`DORIS_IT_ENABLED` 门控，E5-06 记录）与美团链路。**ADS 全链路重试幂等未验证**（P1-A4 遗留 G-3）。
- **当前限制**：
  1. **Writer 不再改配置类逐个声明**：`ClaimOutputTypeWriter` 与物理 `Doris*Writer` 以 `@Component` 自动收集。`DorisWorkerOutputConfiguration` **仍显式**装配 Lookup、`OdsRowTableSource`、DWS/ADS 只读领域服务 —— **不是**所有业务组件都已自动收集。
  2. 可空列三处一致**无编译期强制**，只能靠 `DESC` 核验与测试兜住。
  3. `insert` 的幂等由适配器保证，业务 Writer 若自行实现 upsert 会破坏语义 —— 无机制阻止。

---

#### C-09 写入隔离与数据集发布状态机（Write Intent → Manifest → Validation → Publication → Pointer）

- **所属模块**：`services/platform-management`
- **实现位置**：`WriteIntentController`（`/internal/write-intents`）、`DatasetPublicationPreparationController`、`DatasetPublicationController`（`/internal/publications/{id}/publish`）、`ManifestRegistrationController`、`ValidationRunExecutionController`、`PublishedDatasetVersionController`
- **程序员如何使用**：按固定顺序调用内部接口，**不需要改控制面代码**：
  ```
  POST /internal/write-intents
  POST /internal/write-intents/{id}/manifest
  POST /internal/write-intents/{id}/validation       (ruleSetVersion="1")
  POST /internal/write-intents/{id}/prepare-publication
  POST /internal/publications/{id}/publish
  GET  /internal/datasets/{datasetId}/published-version
  ```
- **关键机制**：
  - 状态机唯一权威在 `platform-management` 库（V1–V14 共 12 个 Flyway 迁移，无 V3/V4，属历史重编号）
  - Pointer 推进使用 CAS（`PointerCompareAndSetResult`、`pointer_revision`）
  - Validation 在**真实物理核验**后才 PASSED（不是元数据自证）
  - 历史版本完整保留：`dataset_version` + `dataset_publication(COMMITTED/committed_at)` + `dataset_output_manifest`
- **证据**：**L1** + **L2**（`services/platform-management` 本次 194 用例）+ **L4-限**（[P1-A4](../investigation/developer-edition/P1-A4-closeout-and-meituan-example-review.md) 2026-12-26 ADS 全链路 PASS，含 `publication-71724daf…` / `version-71724daf…` / `pointer_revision=1`；报告 R-1 确认控制面有真实运行证据。**本次未复现**）
  - **等级说明（L4-限 的限制范围）**：真实运行证据覆盖**单数据集、单成员、手工逐层调用**的发布路径。按报告 R-3/R-5，**不能据此认定自动编排已实现**。
- **当前限制**：
  1. **ADR-0005 状态为 Proposed（未批准）**，但控制面主链路已实现并有 MySQL 集成测试。**文档状态与实现状态不一致**，属需要决策的事项。
  2. **Doris 物理版本隔离未完成**，PREPARED 恢复未完成（`docs/README.md` 对 06 号文档的状态标注）。
  3. Pointer 为**单值**：按日数据集每次发布覆盖前一天（P1-A4 §2「多日趋势未实现」）。历史版本可查（E5-04）但「当前版本」只保留一个。**报告 R-7 确认多日版本管理存在限制。**
  4. **发布编排存在业务专用限制（报告 R-6）**：`OdsPublicationOrchestrator` 硬编码 ODS v1 datasetId，发布脚本只能发布 ODS v1；新数据集需手工调接口。这意味着**发布编排本身不是数据集无关的**，与「控制面状态机数据集无关」是两件事 —— 前者是编排脚本，后者是状态机。
  5. **完整自动触发链路未实现（报告 R-5）**：ODS → ADS 需逐层手工调用 6 个内部接口，无调度驱动的端到端自动发布。**V3 更新（2026-12-31）**：美团 441 的 **ODS Task 成功 → ODS Publication COMMITTED** 已由 Task Control `MeituanOdsPublicationTrigger` 自动完成，COMMITTED 之后经 Outbox/Kafka 自动创建 DWD Task 并由 `MeituanDwdPublicationTrigger` 自动发布 DWD；DIM 由 `MeituanDimPublicationTrigger`、DWS 由 `MeituanDwsPublicationTrigger`、ADS 由 `MeituanAdsPublicationTrigger` 在**任务成功后**自动发布。**V4 更新（2026-12-31）**：**DWS → ADS 的任务创建也已自动** —— DWS Publication COMMITTED 在发布事务内写 `dataset_publication_event_outbox`（`schemaVersion=2`），经 Kafka 由 `PublicationCommittedDwsAdsService` 自动创建 `MEITUAN_ORDER_ADS_DAILY_METRIC`，幂等账本为 `task_publication_downstream_creation`，唯一身份 `(下游任务类型, upstream_publication_id)`。**V5 更新（2026-12-31）**：**DWD → DIM 的任务创建也已自动** —— DWD Publication COMMITTED 在同一发布事务内写 Outbox（`schemaVersion=3`），经 Kafka 由 `PublicationCommittedDwdDimService` 自动创建 `MEITUAN_ORDER_STATUS_DIM_TRANSFORM`；输入原样继承 DWD 发布登记的 `ods-row://` 引用与摘要；幂等账本为独立的 `task_dim_downstream_creation`，唯一身份 `(下游任务类型, ods_row_ref)`（`upstream_publication_id` 仅审计）；DIM 发布复用既有 `MeituanDimPublicationTrigger`。**仍未自动的只剩 DIM → DWS 的任务创建**，因此「ODS → ADS 全自动」仍不成立：缺的是这一段。

---

#### C-10 按表物理核验插件（`PhysicalOutputVerifierPlugin` SPI）

- **所属模块**：`services/platform-management`
- **实现位置**：`PhysicalOutputVerifierPlugin`（接口）、`PhysicalOutputVerifierPluginRegistry`、`DorisPhysicalLocators`。`implements PhysicalOutputVerifierPlugin` 共 **24** 个类：`@Component` 插件 **23** 个（`manifest/meituan/` 8、`taobao/` 5、`fuiou/` 5、`jd/` 3、POC 包 2），由 `DorisVerificationPluginConfiguration` 收集 `List` 进注册表；`LegacyPocEventVerificationPlugin` **不是**容器 Bean，由 `DorisPhysicalOutputVerifier` 直接 `new`。
- **程序员如何使用**：在业务包内新增一个 `implements PhysicalOutputVerifierPlugin` 的 `@Component`（`@ConditionalOnProperty(platform.doris.enabled)`），`table()` 返回物理表名。**不改** `DorisPhysicalOutputVerifier` 分派链，**不改**任何白名单常量。
- **关键机制**（这是本仓库最干净的一处抽象，值得作为其他缺口的模板）：
  - `PhysicalOutputVerifierPluginRegistry` 按 `plugin.table()` 索引；重复注册**直接启动失败**
  - `allowedLocatorTables()` = 全部已注册插件的 `table()` ∪ 旧版回退表 `poc_events`，是 `DorisPhysicalLocators` 白名单的**唯一来源**
  - 因此「能解析的定位符」与「能核验的表」在构造上**不可能不同步** —— 消除了「白名单漏改导致新表被 `PHYSICAL_LOCATOR_INVALID` 拒绝」这一失效模式
  - `DorisPhysicalLocators` 已**不持有**任何静态表名；白名单作为参数传入，`null` 视为空集合（全拒），**不退化为放行任意表名**
  - 未注册表仍走旧版 `poc_events` 回退，保持抽取前行为不变
- **证据**：**L1** + 测试类存在（**本次未执行，不得写成 L2 通过**）：`PhysicalOutputVerifierPluginRegistryTest`（覆盖淘宝 `OdsTaobaoShangouOrderVerificationPlugin` 与富友 `OdsFuiouOrderPushVerificationPlugin` 的 `table()` / 包名 / 注册清单）、`PhysicalOutputVerifierContractTest`；按表核验单测 `DorisPhysicalOutputVerifierOdsMeituanOrderTest`、`DorisPhysicalOutputVerifierDimMeituanOrderStatusTest`、`DorisPhysicalOutputVerifierDwsMeituanOrderStatusDailyTest`、`DorisPhysicalOutputVerifierAdsMeituanOrderDailyMetricTest`、`DorisPhysicalOutputVerifierOdsMeituanRefundTest`、`DorisPhysicalOutputVerifierOdsMeituanDeliveryTest`、`DorisPhysicalOutputVerifierOdsMeituanMealTest`、`DorisPhysicalOutputVerifierOdsTaobaoShangouOrderTest`。仓库中**没有** `DorisPhysicalOutputVerifierOdsFuiou*` 专用单测，也**没有** DWD 专用 `DorisPhysicalOutputVerifierDwd*` 单测；`DorisVerificationPluginDataSourceTest` 当前未装配淘宝/富友/退款/配送/出餐插件。 **L4-限**（P1-A4 实证：新增 `ads_meituan_order_daily_metric` 只加一个插件类，`DorisPhysicalLocators` 与分派链**零改动**，Validation 真实 PASSED；淘宝 217 见 [淘宝接入契约](../integration/taobao-shangou-ingestion.md) 2026-12-28 Dev 合成 e2e 的 Validation；富友见 [富友接入契约](../integration/fuiou-order-push-ingestion.md) 2026-12-29 `DEV_E2E_ACCEPTED` 的 Validation `PASSED`。上述均为历史/契约记录，**本次未复现**）
  - **等级说明**：注册与分派已被美团多表、淘宝 217（`OdsTaobaoShangouOrderVerificationPlugin`）与富友订单推送（`OdsFuiouOrderPushVerificationPlugin`）使用（**不改** `DorisPhysicalLocators` 白名单常量，**不改** `DorisPhysicalOutputVerifier`）。这证明跨来源挂插件可行；核验逻辑仍按表复制。
- **当前限制**：
  1. 每个插件仍是一份**按表定制的核验实现**。抽象的是**注册与分派**，不是**核验逻辑**。
  2. 业务侧按表核验插件数量已超过当年「第 8 张表」门禁，**仍未抽取**公共基类。这是效率债，**不阻塞**新表接入。

---

#### C-11 数据质量规则扩展点（`ValidationRule`）

- **所属模块**：`services/platform-management`
- **实现位置**：`ValidationRule`（接口）、`ValidationRuleRegistry`、`ValidationRuleSetRegistryService`、`PhysicalOutputIntegrityValidationRule`、`PhysicalOutputIntegrityV2ValidationRule`
- **程序员如何使用**：实现 `ValidationRule`（`ruleId()` / `ruleVersion()` / `evaluate(context)`）并注册为 Bean，再把 `ruleId + ruleVersion` 登记进 Rule Set。规则**只接收不可变上下文并返回结果**，不得访问发布控制 Repository、修改 Write Intent 或操作 Pointer。
- **关键机制**：按 `Rule ID + Version` **精确解析**，不执行动态类加载，**不提供 latest 或版本回退**；重复注册启动失败。
- **证据**：**L1** + **L2**（`ValidationRuleRegistryTest`、`ValidationRuleSetRegistryServiceIntegrationTest`、`PhysicalOutputIntegrityValidationRuleTest`、`PhysicalOutputIntegrityV2ValidationRuleTest`、`ValidationRunExecutionCoordinatorTest`）
  - **等级说明（SPI 存在 ≠ 能力完整）**：扩展点机制成立（L1+L2），但**没有任何业务质量规则实现**。按 §0.1 纪律 1，这**不是**「业务质量规则能力已具备」。
- **当前限制**：
  1. **只有 2 个规则实现**，且都是「物理输出完整性」。**没有任何业务质量规则**（如「金额必须 ≥ 0」「订单状态必须在封闭集内」）。这是本清单中**唯一一个「扩展点存在但零业务实现」**的能力。
  2. 规则集登记在 `PocValidationRuleSetConfiguration`（名字即暴露其 POC 性质），新增规则集需改该类。
  3. 规则执行失败只产生 `diagnostic_code`，没有「分级告警 vs 阻断发布」的区分。

---

#### C-12 数据集声明与启动期登记（`BusinessDatasetDefinition` SPI）

- **所属模块**：`platform-contracts` + `platform-management` + `data-service`
- **实现位置**：`BusinessDatasetDefinition`（接口）、`DatasetCatalog`、`META-INF/services` 注册文件
- **程序员如何使用**：实现 `BusinessDatasetDefinition`（`datasetId()` / `readContracts()` / `queryDefinitions()`），在 `META-INF/services/com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition` 追加一行全限定类名。**不需要**新建任何 `@Configuration`。
- **关键机制**（`DatasetCatalog` 启动期失败关闭，7 类校验）：
  1. 两个定义声明相同 `datasetId` → `DUPLICATE_DATASET_DEFINITION`
  2. 同一 `datasetId` 下契约或查询版本身份重复
  3. 定义的 `datasetId()` 与契约/查询携带的 `datasetId` 不一致
  4. 契约**不是 DRAFT** → `DATASET_DEFINITION_CONTRACT_MUST_BE_DRAFT`（发布是平台职责，业务不得自行宣布已发布）
  5. 契约 digest 与自身内容不符
  6. Query 未绑定本定义声明的契约，或超出契约字段能力（复用 `QueryDefinitionContractValidator`）
  7. 定义没有任何契约
- **模块拆分已落地**：`platform-contracts` 的 services 文件登记 **4** 个 POC 数据集；`platform-contracts-example` 登记 **21** 个业务数据集。ServiceLoader 会发现 classpath 上同名文件的**全部副本**。只有依赖 `platform-contracts-example` 的服务才能发现业务数据集。
- **证据**：**L1** + **L2**（`DatasetCatalogTest` 8、`OdsPaymentPocReadModelTest` 6、`OdsOrderPocReadModelTest` 3、`OdsMeituanOrderReadModelTest` 10 等）+ **L4-限**（`platform.poc.bootstrap.enabled=true` 时两个服务启动期自动登记并发布契约与查询，dev 环境已实际发生。**本次未复现**）
  - **等级说明**：POC 4 个 + 业务 21 个数据集声明已在 classpath。跨来源已通过 ServiceLoader 共存；**不**等于任意新来源自动具备查询契约。
- **当前限制**：
  1. **Contract Digest 不可原地升级**：字段集合、物理映射、`queryCapabilities` 全部参与 Digest；`dataset_version` 发布时已 pin 当时 Digest；`QueryExecutionService` 要求「已发布快照身份 == Query 绑定契约身份」**严格相等**。因此**不能**给已发布数据集加字段或加过滤算子，必须新建独立 datasetId。
  2. **`contractVersion` 与 `queryVersion` 是两个独立版本维度**，且 `QueryDefinition` 内嵌 `contractIdentity` —— 契约版本提升会连带改变 Query 内容摘要，`queryVersion` 必须一并提升。这是**最易遗漏**的一项（已导致 P1-A4 遗留 G-4）。
  3. 同版本号对应不同 Digest → `ContractVersionConflictException` / `QueryDefinitionVersionConflictException`，并在 bootstrap 开启时导致**服务启动失败**。

---

#### C-13 受治理查询执行（不暴露存储细节）

- **所属模块**：`services/data-service`
- **实现位置**：`QueryExecutionController`（`/internal/datasets/{id}/queries/{queryId}/versions/{v}/execute`）、`QueryExecutionService`、`QueryPlanner`、`QueryRequestValidator`、`QueryExecutionDeadline`
- **程序员如何使用**：在 `QueryDefinition` 中声明投影字段、参数、过滤模板、排序模板、分页策略、执行上限。请求**只含受治理的参数与模板选择，永远不含 SQL 或物理标识符**。
- **关键机制**（`QueryExecutionService`，顺序不可跳过）：
  1. 入口立即启动预算（前置解析耗时也计入）
  2. 先固定已发布快照，再按**完整 Contract Identity** 解析契约（两次 HTTP 共用入口 Deadline）
  3. 显式 `datasetVersionId` 必须落在被请求版本上，防静默串版
  4. Definition 的 timeout **从 execute 入口起算**，不是解析完成后重新计时
  5. 校验 `readContext.contractIdentity().equals(definition.contractIdentity())`，否则 `QueryDefinitionBindingException`
  6. Reader 返回后再次检查取消/超时（只拒绝迟到结果，**不证明**底层已取消）
  7. `validateReaderResult`：总行数不得超上限；分页行数必须等于期望值；每行字段集必须**精确等于**投影
- **过滤算子**：`EQUALS, NOT_EQUALS, IN, GREATER_THAN, GREATER_THAN_OR_EQUAL, LESS_THAN, LESS_THAN_OR_EQUAL, IS_NULL, IS_NOT_NULL, PREFIX`
- **证据**：**L1** + **L2**（`QueryExecutionServiceTest`、`QueryPlannerTest`、`QueryRequestValidatorTest`、`QueryExecutionDeadlineTest`、`QueryExecutionTimeoutPropertiesTest`、`QueryCancellationContextTest`、`QueryExecutionServiceVersionSelectionTest`、`QueryExecutionControllerVersionSelectionTest`）+ **L4-限**（[E5-05](../investigation/developer-edition/E5-05-historical-version-http-acceptance.md) 2026-12-23 真实 HTTP 验收 8 场景 6 通过；P1-A4 三查询变体均 200；报告 R-1 确认查询有真实运行证据。**本次未复现**）
  - **等级说明（L4-限 的限制范围）**：E5-05 明确有 2 个场景**未验证**（未发布版本、缺 Manifest 版本）；**Gateway 公网入口未验证**（P1-A4 G-1）。报告 R-7 确认跨运行仲裁存在限制。
- **当前限制**：
  1. **无聚合能力**：`QueryDefinition` 只有投影/过滤/排序/分页，**没有** `GROUP BY` / `SUM` / 窗口函数。聚合必须在 DWS/ADS 层预先算好（这正是 DWS/ADS 存在的原因）。
  2. **ADR-0007（查询超时与取消）状态 Proposed**：Definition JDBC Statement 限时已实现，但**连接池预算、真实 Reader 取消、504 未完成**。
  3. **ADR-0008（唯一键与稳定分页）未实现**：稳定全序与分页快照固定能力缺失。当前分页在数据变动时可能不稳定。
  4. 一次查询**不能跨多个 Storage Route**（`PhysicalReaderRegistry.resolve` 抛 `One query cannot span multiple storage routes`）。
  5. 受治理查询只消费**单个 Manifest 成员**，不做多行去重（E5-03 订正后的明确结论）。
  6. **跨运行仲裁缺失（报告 R-7）**：`claim_generation` 不可跨 work_item 比较、`task_id` 为随机 UUID，平台**无可靠跨独立运行结果排序依据**。这是 DWS/ADS 一致性收敛必须靠「业务值元组全等」而非「取最新」的根因。

---

#### C-14 物理读取路由（`RoutedPhysicalReader` + Storage Profile 双向强校验）

- **所属模块**：`services/data-service`
- **实现位置**：`RoutedPhysicalReader`（接口）、`PhysicalReaderRegistry`、`StorageProfileProperties`、`PhysicalReader`、`MockPhysicalReader`（过滤/排序/分页语义基准）
- **程序员如何使用**：实现 `RoutedPhysicalReader`（`storageEngine()` / `storageProfileId()` / `read(plan, deadline, cancellation)`），并在 `application-dev.yml` 的 `platform.data-service.storage-profiles` 声明对应 Profile。
- **关键机制**（`PhysicalReaderRegistry` 构造期双向强校验，任一不满足即启动失败）：
  - 配了 Profile 但没 Reader → `No PhysicalReader is registered for configured Storage Profile`
  - 有 Reader 但没配 Profile → `PhysicalReader is registered for an undeclared Storage Profile`
  - 重复 Profile 或重复 Reader → 启动失败
  - 路由身份**只有**引擎 + Profile，**不含 locator**，不根据 locator 选连接或凭据，Deadline 不属于路由输入
- **dev 环境当前声明多条 Storage Profile**（`services/data-service/src/main/resources/application-dev.yml`）：既有 POC / 美团五层，以及退款、配送、出餐、淘宝 217 等独立 Doris Profile。精确列表以该 YAML 为准。
- **证据**：**L1** + **L2**（`PhysicalReaderRegistryTest`、`PhysicalReaderRoutingSpringConfigurationTest`、`StorageProfileSpringConfigurationTest`、`MockPhysicalReaderTest`、`PhysicalReadResultTest`）+ **L4-限**（E5-05 真实 HTTP 查询经 `RoutedPhysicalReader` 读取；P1-A4 五层查询均经 Reader。**本次未复现**）
  - **等级说明**：真实运行证据覆盖 Doris 与 LOCAL_FILE 两条路由，**未覆盖跨存储引擎或第三类存储**。
- **当前限制**：
  1. **Reader 存在大量语义副本（G-10）**：`queryexecution/reader/` 下 **24** 个 `Doris*.java`（1 个公共 `DorisPhysicalReader` + **2** 个 POC Reader + **21** 个业务 Reader）。另有 `LocalFilePhysicalReader`。当年「第 8 个 Reader 前抽取基类」的门禁**已被超过，仍未抽取**。这是重复实现，**不阻塞**新表接入。
  2. `SPRING_APPLICATION_JSON` 会**整体替换**列表而非追加，新增 Profile 必须列全已有项。
  3. 投影值类型必须与契约声明一致（契约 `DECIMAL` 则投影必须 `BigDecimal`），否则数值过滤永远匹配不上 —— 无编译期检查。

---

#### C-15 通配路由与 API Key 认证（Gateway）

- **所属模块**：`services/gateway` + `services/identity`
- **实现位置**：`services/gateway/src/main/resources/application.yml`（路由白名单）、`CallerAuthenticationFilter`、`CallerAuthenticationClient`；`services/identity` 的 `ApiKeyAuthenticationService`、`InternalAuthenticationController`
- **程序员如何使用**：新数据集/查询/版本**自动可达**，无需改 Gateway 配置：
  ```
  POST /api/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute
  ```
  必须带 `X-Api-Key`，否则 401。
- **关键机制**（`CallerAuthenticationFilter`，安全点明确）：
  - 只拦截 `/api/**`；`/internal/**`、`/actuator/**` 与本过滤器无关
  - 缺失 `X-Api-Key` → 401；Identity 不可用 → **503，绝不放行**
  - 认证通过后用包装请求**清除**客户端自带的 `X-Caller-Id` 与 `X-Api-Key`，写入经认证的 `X-Caller-Id` —— **不信任客户端任何身份头**
  - API Key 与服务间令牌**都不会**出现在转发给下游的请求头里
  - 认证失败（401）与认证服务故障（503）严格区分
- **Gateway 路由是显式白名单**（不是 `/api/**` 通配）：`/internal/**` 与 `/actuator/**` **不**经 Gateway 转发；事件类型逐条枚举而非路径变量。
- **证据**：**L1** + **L2**（`CallerAuthenticationFilterTest`、`GatewayRoutingTest`、`ApiKeyAuthenticationServiceTest`、`services/identity` 本次 14 用例）+ **L4-待核实**（内部 API 路径已验证；**Gateway 公网入口 8081 + `X-Api-Key` 未执行**）
  - **等级说明（重要）**：按 §0.1 纪律 2 与报告 R-9，**不能**把 Gateway 描述为「已可用」。`CallerAuthenticationFilter` 的 L2 测试只证明过滤器逻辑正确，**不证明** 8081 入口在 dev 真实可达。P1-A4 遗留 G-1 明确为 NOT EXECUTED。
- **当前限制**：
  1. **Gateway 未验证对外可用性**：P1-A4 遗留 **G-1**，内部 API 已验证，公网入口（8081 + `X-Api-Key`）**NOT EXECUTED**。这是本清单中唯一「核心入口能力从未真实跑通」的项。
  2. 新增**事件族**（如 `DINGTALK`、`DOUYIN`）必须显式增加 Gateway 路由 —— 刻意不用路径变量，避免任意 `/api/ingestion/events/*` 穿透。

---

#### C-16 内部服务间认证（Ingestion 专用令牌）

- **所属模块**：`services/ingestion`
- **实现位置**：`RawPayloadAuthenticationFilter`、`InternalServiceTokenVerifier`、`InternalAccessAuditor`、`InternalAuthenticationConfiguration`
- **程序员如何使用**：读取原始报文时携带服务令牌；过滤器在进入 Controller 前完成认证与授权，Controller 只负责资源存在性判定与审计。
- **关键机制**：
  - **路径匹配即认证**，非 GET 返回 405（SEC-03 修复了「HEAD 绕过认证」缺陷）
  - 已认证但资源不存在 → 404，与「无权限」响应一致，但**审计可区分**（`Outcome.NOT_FOUND` vs `Outcome.ALLOWED`）
  - 审计记录调用方服务标识、记录 ID、结果、原因、方法与路径
- **证据**：**L1** + **L2**（`InternalServiceTokenVerifierTest`、`InternalAccessAuditorTest`）+ **L3-记录**（`RawPayloadAuthenticationFilterIntegrationTest`、`RawPayloadMethodBoundaryIntegrationTest` 存在于仓库；[SEC-01](../investigation/developer-edition/E2-01-SEC-01-service-authentication-implementation.md)/[SEC-03](../investigation/developer-edition/E2-01-SEC-03-head-authentication-boundary.md) 记录 10 项测试通过。**本次未执行**）
  - **等级说明**：这是本清单中**唯一**有明确「实现 → 测试 → 安全审查 → 缺陷修复」完整闭环记录的安全能力（SEC-02 发现 HEAD 绕过，SEC-03 修复）。
- **当前限制**：
  1. 只保护**原始报文读取**路径。`/internal/write-intents`、`/internal/publications/*`、`/internal/tasks`、`/internal/pipelines/*` **均无认证**（本次核验：全仓仅 `gateway` 与 `ingestion` 有 `OncePerRequestFilter`）。
  2. 见 §3 G-5。

---

#### C-17 Pipeline 不可变版本管理

- **所属模块**：`services/pipeline`
- **实现位置**：`PipelineDefinitionController`（`/internal/pipelines`）、`PipelineDefinitionService`、`PipelineDefinitionRepository`
- **程序员如何使用**：`POST /internal/pipelines` → `/versions` → `/versions/{v}/publish`；路由引用的版本必须已发布。
- **关键机制**：版本号 `v[1-9][0-9]{0,18}`；`createVersion` 以调用方提供的**原始字符串**计算摘要并持久化，**不**通过 ObjectMapper 重序列化（避免摘要漂移）；snapshot 必须是合法 JSON。
- **证据**：**L1** + **L2**（`PipelineDefinitionServiceTest`）+ **L3-记录**（`PipelineDefinitionIntegrationTest` 存在于仓库，**本次未执行**）
  - **等级说明**：dev 路由引用 `pipeline-id: 203cdb3f-…` 且事件处理成功，说明**「已发布版本门禁」在 dev 真实生效**；但 `PipelineDefinitionIntegrationTest` 本身本次未运行。故标为 L3-记录而非 L3。
- **当前限制**：
  1. **Pipeline 定义目前只是「已发布的 JSON 快照 + 版本号」**，`WorkerExecutionRunner` **不读取** Pipeline 内容做编排。它只被 `TaskControl` 用作「版本存在且已发布」的门禁（`PipelineVersionClient` 查 `pipeline:8085`）。
  2. 因此 **Pipeline 不承载 DAG / 步骤编排能力**。这是 ADR-0009 的实现边界，不是缺陷，但容易被误解。

---

#### C-18 观测基础（Correlation ID）

- **所属模块**：`platform-observability-starter`
- **实现位置**：`CorrelationIdFilter`、`PlatformObservabilityAutoConfiguration`、`platform-common-core` 的 `CorrelationId`
- **证据**：**L1**（2 个类，零业务引用）
- **当前限制**：**无 metrics、无 tracing**，只有 Correlation ID 贯穿。`/actuator` 只暴露 `health,info`，`env/beans/configprops` 保持关闭。

---

### 2.3 已具备能力的汇总矩阵（V2 校准：证据等级 + 能力完整度双列）

**读法**：「最高证据等级」表示**有多少证据**；「能力完整度」表示**证据覆盖到哪里**。二者必须分开看 —— 高证据等级不等于能力完整。

| 能力 | 扩展点类型 | 新增业务改动量 | 最高证据等级 | 能力完整度 | 完整度依据 |
|---|---|---|---|---|---|
| C-01 事件接入 + Outbox | 调用 API | 调用 `ingest()` | **L4-限** | 通用机制成立；仅 3 类事件、仅 JSON | 报告 R-1 + 代码约束 |
| C-02 回调专用入口 | **模式（非 SPI）** | 每来源一套 Controller（含京东 `JdNewOrderController`、淘宝查询/退款查询、富友订单/支付推送） | **L4-限** | 四渠道切片见 §0.5；**非统一模板**；合成密钥 e2e ≠ 生产验签 | §0.5 + 接入契约 |
| C-03 来源路由 | 配置 | 1 段 YAML / sourceId | **L4-限** | dev **11 条**路由；一个 sourceId 仍单 taskType | `application-dev.yml` |
| C-04 任务权威状态 | 零改动 | 0 | **L4-限** | 主路径已验证；DLT 路径待复核 | 报告 R-1 + E5-07 实现已移除 |
| C-05 Worker 框架 | 零改动 | 0 | **L4-限** | 主路径已验证；**轮询 opt-in 默认关闭** | 报告 R-1 + 代码 |
| C-06 Executor | **SPI** | 1 个类 | **L4-限** | 注册表已被四渠道 + `DATA_TRANSFORM` 使用；Handler 按接口收集，Lookup 缺失则不注册 | §0.5 + C-06 |
| C-07 输入 scheme | **SPI + 配置** | 新 ODS 表走 `ods-row://`：配置允许表 + 新增 `OdsRowTableSource` 并显式 `@Bean` | **L4-限** | 表白名单已参数化；列集已下沉，Source 仍显式装配 | C-07 正文 + G-1 |
| C-08 输出类型 Writer | **SPI（`@Component` 自动收集）** | 3 个类（行契约 + 物理写入端口 + OutputTypeWriter） | **L4-限** | 23 个 `ClaimOutputTypeWriter`；Lookup/ODS Source **仍显式** `@Bean`；ADS 重试幂等未验证 | C-08 正文 + §0.5 |
| C-09 发布状态机 | 调用 API | 6 次 HTTP | **L4-限** | 单数据集单成员手工逐层；**自动编排未实现** | 报告 R-3/R-5/R-6 |
| C-10 按表核验插件 | **SPI（最干净）** | 1 个类，**零平台改动** | **L4-限** | 美团多表 + 淘宝/京东/富友相关表已挂插件；核验逻辑仍复制 | 代码 + 合成/脱敏 e2e |
| C-11 质量规则 | **SPI + 规则集登记** | 1 个类 + 登记 | **L2** | **零业务规则实现** | 代码核验 |
| C-12 数据集声明 | **SPI + services 一行** | 1–3 个类 + 1 行 | **L4-限** | 4 POC + 21 业务数据集 | `platform-contracts-example` |
| C-13 受治理查询 | 声明式 | 声明 QueryDefinition | **L4-限** | 6/8 场景通过；2 场景未验证；Gateway 未验证 | E5-05 + P1-A4 G-1 |
| C-14 读取路由 | **SPI + 配置** | 1 个类（约 380 行）+ 1 段 YAML | **L4-限** | Doris + LOCAL_FILE 两条路由 | E5-05 + P1-A4 |
| C-15 Gateway | 零改动 | 0（新数据集自动可达） | **L4-限** | 美团 DWS query v2 有 2026-12-29 Dev Gateway+API Key 证据；淘宝/京东/富友 Gateway **UNVERIFIED**；**不是**生产公网 | 美团验收手册 §A + §0.5 |
| C-16 内部认证 | 零改动（仅原始报文路径） | 0 | **L3-记录** | 仅覆盖原始报文读取路径 | SEC-01/02/03 |
| C-17 Pipeline 版本 | 调用 API | 3 次 HTTP | **L3-记录** | 门禁生效；不承载 DAG | 代码 + dev 路由 |
| C-18 Correlation ID | 零改动 | 0 | **L1** | 仅 Correlation ID，无 metrics/tracing | 代码核验 |

**汇总（V2）**：

| 证据等级 | 数量 | 能力编号 |
|---|---|---|
| L4-限（有真实证据但范围受限） | 12 | C-01..C-10, C-12, C-13, C-14 |
| L4-待核实（核心入口未跑通） | 1 | C-15 |
| L3-记录（有集成测试记录，本次未执行） | 2 | C-16, C-17 |
| L2（仅单元测试，零真实实现或零业务实现） | 1 | C-11 |
| L1（仅代码） | 1 | C-18 |

> **关键校准结论**：V2 起没有任何一项可无保留标为 L4。V4 限制从「仅美团、仅 441」改为「合成密钥 / 手工编排 / 观察级范围 / 真实平台验签未做」。这不是能力退化，而是证据边界必须写清。

---

## 3. 平台通用能力缺口

**入选标准**（V2 收紧）：只列**同时满足**以下三条的真实缺口：

1. **影响多个业务来源或业务类型**（≥2 类，含未来计划接入的）；
2. **属于平台应提供的通用机制**（不含来源名、业务域名词、业务字段名）；
3. **第二类业务接入时一定会撞上**（不是「可能有用」，而是「不做就得改平台或被阻塞」）。

**明确排除**：某一业务尚未实现或只做到观察级（如完整退款流水、淘宝非 217 事件）、某一业务的数据模型缺失、未来业务才需要的出站查询 —— 这些归入 §4 / §5 / §6，**不计入当前平台缺口**。

按「是否阻塞第二类业务接入」排序。

---

### G-1 ODS→DWD 输入通道：表白名单已参数化，列集已下沉到 Source

> **现状订正**：表白名单已从 `platform-contracts` 静态常量改为 `parse(ref, allowedTables)` + Worker Runtime `worker-runtime.ods-row.allowed-tables`。Java 默认空集合（失败关闭）；`local` / `dev` 显式声明 `ods_meituan_order`、`ods_fuiou_payment_push`；`prod` / `test` **未内置**表名。`OdsRowReader` 不再持有 `SELECT_SQL`；列集在 `OdsRowTableSource` 实现中。**剩余缺口**：新表仍须新增 Source，并由 `DorisWorkerOutputConfiguration` 显式 `@Bean`（当前仅美团订单与富友支付推送 2 个）。

| 项 | 内容 |
|---|---|
| **五问复核** | ① 表名硬编码 **已解除**。② 列集已下沉到 Source，但 Source **不是**自动收集。③ 观察级 raw-payload 仍不走该通道。 |
| **结论** | 新增 ODS 表走 `ods-row://` **不再改** `platform-contracts`：配置允许表 + 实现 `OdsRowTableSource` + 在 `DorisWorkerOutputConfiguration` 显式注册。 |
| **为什么仍登记** | 防止任意表被 SELECT 的平台约束仍在，但允许表集合改由运行时显式声明；不得复用物理核验插件白名单。 |

#### G-1 逐业务影响（A2 核心：不泛化）

**先确认一个关键事实**：旧系统 `trade-flow` **根本没有 ODS 层**。据 [R1 §8](../investigation/legacy-system-survey/R1-existing-system-architecture.md) 实测：Doris 内 `ods%` 表数量 = 0，原文落在 MySQL `trade_storage_00..99` 分片。旧系统的分层是「Storage 原文 + DWD + DIM + DWS（2 表）+ 无 ADS」。

这意味着**迁移时「是否新建 ODS 表」是一个设计选择，不是必然**。G-1 的阻塞性取决于该选择。

| 业务 | 是否涉及新增 ODS 表？ | 是否走 ODS→DWD？ | G-1 是否阻塞？ | 依据 |
|---|---|---|---|---|
| **美团**（已承接） | 已建 `ods_meituan_order` | 是（`MeituanOrderDwdExecutor`） | **否**（已在白名单内） | 代码 |
| **京东外卖** | 已建 newOrder / `order/es/query` ODS | 订单头 DWD 走 **`DATA_TRANSFORM`**，不走 `ods-row://` | **当前不阻塞** G-1；金额拆分/AFS **未做** | §0.5 |
| **淘宝闪购** | 已建 217 / getOrder / 退款商品 ODS | 头/明细 DWD 走 **`DATA_TRANSFORM` 白名单** | **当前不阻塞** G-1 列集；其余 51 类未迁 | §0.5 |
| **富友 `orderType=01` 候选头** | 已建订单推送 ODS | 候选头 DWD 走 **`DATA_TRANSFORM`**；`02`/`03` 排除 | **当前不阻塞** G-1 列集；堂食语义 UNCONFIRMED | §0.5 |
| **美团团购 / 抖音团购**（未来新增） | 大概率是 | 大概率是 | **是**（但属未来业务，非当前迁移） | 推断 |

**三条可降低阻塞的现有机制（V3 新增核验）：**

1. **`ods-row://` 只是三种输入 scheme 之一**。`WorkerExecutionRunner.resolveInputs` 按 scheme 分派：`ingestion-record/.../raw-payload`（读原始报文）、`ods-row://`（读 ODS 一行）、`dws-window://`（统计窗口）。**新业务可以只用第一种 scheme**，直接从原始报文转换，完全不触发 `OdsRowReference`，因此**不撞 G-1**。
2. **`OdsRowReference` 的用途是「DWD 读 ODS 一行」**，不是接入本身。若某业务的 DWD 转换不需要读 ODS（例如一次性从原文解析出全部字段），G-1 不适用。
3. **列集已下沉，装配仍显式** —— `OdsRowReader` 按表查找 `OdsRowTableSource`。美团 26 列只存在于 `MeituanOrderOdsRowSource`，不是 Reader 全局锁。新表不能只改白名单，还要新增 Source 并显式注册。

**逐业务的实际影响（结论）：**

| 业务 | 实际影响 | 是否必须改平台核心代码 |
|---|---|---|
| 京东外卖 | 观察 ODS + 详情查询 ODS 已绕过 `ods-row://`。头 DWD 用 `DataTransformExecutor` + 渠道 Lookup。金额拆分二次查询与 AFS **未实现** | **当前切片不必须改契约** |
| 淘宝闪购 | 217 / getOrder / 退款查询同样绕过 G-1 列集；头/明细 DWD 走白名单 `DATA_TRANSFORM` | **当前切片不必须改契约** |
| 富友候选头 | 订单推送 ODS 走 raw-payload；候选头 DWD 走 `DATA_TRANSFORM`。支付/会员 **未并入本闭环** | **当前切片不必须改契约** |

> **现状**：表白名单参数化 **① 已实施**。列集下沉到 `OdsRowTableSource` **② 已实施**。淘宝 217 仍证明观察级 raw-payload 可以不走 `ods-row://`。
>
> **剩余**：新 `ods-row://` 表须新增 Source 并在 `DorisWorkerOutputConfiguration` 显式装配；不得写成 Source 已自动收集。

| 项 | 内容 |
|---|---|
| **已实施** | `OdsRowReference.parse(String, Set<String>)`；`OdsRowReader` 按 `OdsRowTableSource` 分派；dev 配置声明 `ods_meituan_order`、`ods_fuiou_payment_push`。 |
| **剩余缺口** | Source 仍由配置类显式 `@Bean`（当前 2 个）。新表不能只改 YAML。 |
| **优先级** | 表名与 Reader 内硬编码列集：**已关闭**。显式 Source 装配：P2 效率项，不阻塞当前切片。 |
| **证据** | L1（代码改动）。L2 以本次实施测试为准，不得沿用 V3/V4 计数。 |

---

### G-2 外部回调接入没有适配器抽象（**V4：暂不抽取**）

| 项 | 内容 |
|---|---|
| **五问复核** | ① 影响多个业务？是。② 属平台通用机制？部分 —— 留存与 `ingest()` 已通用；验签/ACK/字段仍来源专属。③ 只是某业务未实现？否。④ 第二类业务一定需要抽象？**否** —— 淘宝已用平行实现接入。⑤ 现在抽模板？**否**。 |
| **结论** | **识别为效率债，当前不抽取统一回调模板。** 淘宝 217 已证明：复制「专用 Controller + 调 Ingestion」即可接入第二来源，**不阻塞**。美团（form、二次 URL 解码、MD5 小写、`{"data":ok\|fail}`）与淘宝（JSON、`message` 嵌套、MD5 大写、`{"message":ok\|400\|fail.}`）**不同构**，此时抽模板会把差异藏进伪通用接口。 |
| **为什么仍记录** | 四渠道均已平行接入后，仍**不要抽象 ACK**。再评估是否抽最小顺序约束属后续优化，不是当前交付缺口。 |
| **影响哪些业务** | 团购等尚未接入的来源。四渠道切片 **已用平行 Controller 绕过**。 |
| **最小实现方案** | **现在不做。** 若将来抽取：只固定「留存 → 验签 → 识别 → 校验 → 映射 → ingest → ACK」顺序；验签、字段、ACK 仍由 adapter 决定。 |
| **优先级** | **不排期。** 第二个来源已接入且未抽取；与当年「两个实现时抽取」的设想相反，以协议差异为准。 |
| **证据** | L1：美团 9 类 + 淘宝 8 类，无共享 adapter 基类。 |

---

### G-3 一个 sourceId 只能映射一个 taskType，多业务语义无法分流

| 项 | 内容 |
|---|---|
| **五问复核** | ① **影响多个业务？是** —— 京东三族、淘宝四族、富友三入口。② **属平台通用机制？是** —— 路由是平台的路由，不是业务规则。③ **只是某业务未实现？否** —— 路由模型本身缺二级分派。④ **第二类业务一定需要？** **不一定** —— 若第二类业务的事件族单一，单 taskType 够用。⑤ **最小方案？** 可选二级分派键（见下）。 |
| **结论** | **模型限制仍在**（一个 sourceId → 一个 taskType），但**当前已用拆 sourceId 绕过美团多通知**。不是当前淘宝 217 的阻塞项。 |
| **为什么属于平台能力** | `IngestionSourceRoutes.Route` 只有 `(pipelineId, pipelineVersion, taskType)`。`business_event_type` 不参与路由。 |
| **当前实际配置** | 美团 4 个 sourceId（855/969 共用 meal）；淘宝 3；富友 2；京东 2。合计 **11 条**。Pointer 默认只暴露当前版本。 |
| **影响哪些业务** | 若京东三族、淘宝其余 50 类、富友三入口不愿拆 sourceId，才会把多族压进一个 Executor。 |
| **最小实现方案** | 可选二级分派键（仍不引入表达式引擎）。**当前不实施**。 |
| **优先级** | **条件触发**，非当前阻塞。 |
| **证据** | L1：`application-dev.yml` 11 条路由。 |

---

### G-4 业务质量规则为空

| 项 | 内容 |
|---|---|
| **五问复核** | ① **影响多个业务？是** —— 所有业务都需要质量规则。② **属平台通用机制？是** —— 规则挂载机制是平台的。③ **只是某业务未实现？** **部分是** —— 平台机制已存在（`ValidationRule`），缺的是「业务规则实现」和「规则分层」。④ **第二类业务一定需要？否** —— 新业务可继续把校验内联在 Executor 里。⑤ **最小方案？** 把既有内联断言上移（见下）。 |
| **结论** | **降级为「部分平台缺口 + 部分业务缺口」。** 平台侧机制已完整（不需要新 SPI）；业务侧零规则实现是**业务缺口**。整体优先级 **P2**。 |
| **为什么属于平台能力** | `ValidationRule` 扩展点已存在且设计良好（精确版本解析、无副作用约定、重复即启动失败），但**只有 2 个实现**，且都是「物理输出完整性」。平台提供了「业务质量规则该怎么挂」的机制，却没有任何业务规则先例。 |
| **影响哪些业务** | 全部。美团订单已有明确的业务约束可作为首批规则：金额非负、状态在封闭 5 值集内、`usable + not_usable == total` 恒等式、时间戳格式固定（`ISO_INSTANT_UTC` 正则）。这些**目前写在 Executor 里**（`DwsMeituanOrderStatusDailyRow.requireInvariants`、`DwdOrderDailyAggregateSource.requireFixedFormat`），而不是 Validation 层。 |
| **最小实现方案** | 把已有的 3–4 条 Executor 内联断言**上移**为 `ValidationRule` 实现（`ruleId` 如 `BUSINESS_AMOUNT_NON_NEGATIVE` / `BUSINESS_STATUS_CLOSED_SET`），登记为新的 Rule Set 版本。**不新增能力，只把既有校验放到正确的层**。同时补一条「阻断 vs 告警」的最小区分（当前只有 `diagnostic_code`）。 |
| **优先级** | **P2 —— 不阻塞接入，但影响数据可信度**。当前恒等式校验在 Executor 内已生效，只是位置不对、不可复用、不可按数据集配置。 |
| **证据** | L1（`ValidationRule`、`ValidationRuleRegistry`、`PocValidationRuleSetConfiguration`）+ L2（`ValidationRuleRegistryTest` 等）。恒等式位置：`DwsMeituanOrderStatusDailyRow.requireInvariants`、`DwdOrderDailyAggregateSource.requireFixedFormat`、`MeituanOrderStatusMapping`（封闭 5 值）。 |

---

### G-5 内部写端点无认证

| 项 | 内容 |
|---|---|
| **五问复核** | ① **影响多个业务？是** —— 所有业务的发布与任务创建都经这些端点。② **属平台通用机制？是** —— 服务间认证是平台安全基础能力。③ **只是某业务未实现？否** —— 平台安全层缺失。④ **第二类业务一定需要？** 接入层面不阻塞，但**生产上线一定阻塞**。⑤ **最小方案？** 复用 ingestion 已验证形态（见下）。 |
| **结论** | **确认属平台缺口，P0（生产阻塞级，非接入阻塞级）。** 需注意：它**不阻塞第二类业务接入**，但**阻塞任何生产上线**。 |
| **为什么属于平台能力** | 全仓只有 `gateway` 与 `ingestion` 有 `OncePerRequestFilter`。`/internal/write-intents`、`/internal/publications/{id}/publish`、`/internal/tasks`、`/internal/pipelines/*`、`/internal/datasets/*` **均无认证**。这些是**写端点**（创建 Write Intent、推进 Pointer、创建任务）。 |
| **影响哪些业务** | 全部。任何能访问服务端口的调用方都能创建 Write Intent 或推进发布指针。E5-09 已将其列为 P0 环境安全风险，且明确「调度器接入前必须先做」，否则调度器成为新的免认证入口。 |
| **最小实现方案** | 复用 `ingestion` 已验证的形态：服务间令牌 + 路径匹配即认证 + 访问审计。**不引入 OAuth / mTLS / Spring Security 全套**。同时收敛服务绑定（当前 `0.0.0.0`）。 |
| **优先级** | **P0 —— 生产上线前必须完成，且必须先于调度器接入**。 |
| **证据** | L1（本次核验：`rg -l "OncePerRequestFilter" services/*/src/main/java` 只命中 gateway 与 ingestion 两处；`services/task-control/src/main/resources/application.yml` 无 auth 配置）+ 记录（E5-09 P0 四项、[E2-01-VERIFY-11](../investigation/developer-edition/E2-01-VERIFY-11-pii-security-architecture.md) 提案未实施）。 |

---

### G-6 PII 明文重复存储、无访问控制与生命周期

| 项 | 内容 |
|---|---|
| **五问复核** | ① **影响多个业务？是** —— 任何来源的原始报文都含顾客信息。② **属平台通用机制？是** —— 留存策略与访问控制是平台级治理。③ **只是某业务未实现？否** —— 治理机制整体缺失。④ **第二类业务一定需要？** 接入不阻塞，生产阻塞。⑤ **最小方案？** A 级治理（见下）。 |
| **结论** | **确认属平台缺口，P0（生产阻塞级）。** 与 G-5 同批处理。 |
| **为什么属于平台能力** | 原始报文以明文存于 `ingestion_record.raw_payload`（LONGBLOB）；美团原始回调另存于 `ingestion_source_raw_callback`；ODS 表再次落业务字段。同一批 PII 在 MySQL 明文重复三处，无认证（见 G-5）、无审计（除原始报文读取）、无 TTL。 |
| **影响哪些业务** | 全部。任何来源的原始报文都会包含顾客信息。 |
| **最小实现方案** | 按 [E2-01-VERIFY-11](../investigation/developer-edition/E2-01-VERIFY-11-pii-security-architecture.md) 的 A/B/C 分级，最小集是 A 级：服务身份认证（= G-5）+ 数据库权限收敛 + 原始报文保留期声明。**不在本次范围，仅登记。** |
| **优先级** | **P0 —— 生产上线前**。与 G-5 同批。 |
| **证据** | 记录：[E2-01-VERIFY-10](../investigation/developer-edition/E2-01-VERIFY-10-pii-security-governance-audit.md)（2026-12-23 只读核验：13 个 PII 字段明文重复三处）、VERIFY-11（提案未实施）。本次未复核字段清单，**具体字段数以 VERIFY-10 为准，属待核实**。 |

---

### G-7 无调度能力（scheduler 空壳）

| 项 | 内容 |
|---|---|
| **五问复核** | ① **影响多个业务？是** —— 所有需「按日自动产出」的业务。② **属平台通用机制？是** —— 调度是平台控制面职责。③ **只是某业务未实现？否** —— `scheduler` 模块整体为空壳。④ **第二类业务一定需要？是（若需自动化）** —— 手工触发可绕过，但不构成可用产品。⑤ **最小方案？** 单 JobHandler（见下）。 |
| **结论** | **确认属平台缺口，P1，且被 G-5 阻塞。** 报告 R-4 已直接确认「Scheduler 尚无实际调度实现」，报告 R-5 确认「ODS 到 ADS 完整自动触发链路尚未实现」。 |
| **为什么属于平台能力** | `services/scheduler` 只有 1 个 `Application` 类 + 1 个 `ApplicationContextTest`。`pom.xml` 无 XXL-JOB 依赖。按日产出靠手工 `POST /internal/tasks`。 |
| **影响哪些业务** | 全部需要「按日/按小时自动产出」的业务。美团 DWS/ADS 已实现但只能手工触发；京东/淘宝/富友堂食的定时补查与对账同样依赖调度。 |
| **最小实现方案** | 单个 XXL-JOB `JobHandler`，只做一件事：在指定时刻调用 `POST /internal/tasks` 创建任务。**不引入 DAG 引擎**（当前链路是线性的）。**前置条件：G-5 必须先完成**，否则调度器成为新的免认证写入口。 |
| **优先级** | **P1 —— 但被 G-5 阻塞**。P1-A4 遗留 G-2；报告 R-4/R-5 直接确认。 |
| **证据** | L1（`services/scheduler/src/main/java/.../Application.java` 仅启动入口，Javadoc 自述「不代表调度执行闭环已实现」；`pom.xml` 无 xxl-job）+ **报告依据 R-4/R-5**。 |

---

### G-8 数据集「当前版本」单值，多统计日无法共存

| 项 | 内容 |
|---|---|
| **五问复核** | ① **影响多个业务？是** —— 所有按日/按周期产出的数据集。② **属平台通用机制？是** —— Pointer 是平台控制面模型。③ **只是某业务未实现？否** —— 模型层单值限制。④ **第二类业务一定需要？** 若第二类业务也是按日增量，**是**。⑤ **最小方案？** 需架构决策（见下）。 |
| **结论** | **确认属平台模型限制，当前版本成员受限。** 不是接入阻塞。855/969 合成 e2e 已实证：Pointer 推进后当前快照只暴露最新成员，历史行需钉 `datasetVersionId`。 |
| **为什么属于平台能力** | `dataset_published_pointer` 是单值行。「当前版本」一个；成员列表存在但当前发布实践常为**一版本一成员**。 |
| **影响哪些业务** | 按日 DWS/ADS；同一 ODS 上连续发布多行观察（出餐 855 后 969）。 |
| **最小实现方案** | 两条路径，**需决策**：(a) 保持 Pointer 单值，改为「一个数据集包含多成员」—— 每次发布追加当日成员，Pointer 指向包含全部历史的版本；(b) 引入「当前版本集合」语义。方案 (a) 与既有 Manifest 多成员设计更契合（`PublishedDatasetSnapshot.members()` 已是列表），但会改变「一版本一成员」的当前约束。**本项属架构决策，不在本文冻结。** |
| **优先级** | **P1 —— 多日趋势能力的前置**。P1-A4 §2 已登记「多日趋势未实现」；报告 R-7 确认限制存在。 |
| **证据** | L1（`PublishedPointerRepository`、`PublishedDatasetSnapshot` 的 `List<Member> members`）+ L4-限（E5-04/E5-05 历史版本可查；P1-A4 明确「一版本一成员；按日发布覆盖前一日」）+ **报告依据 R-7**。 |

---

### G-9 聚合查询能力缺失（**复核后：不属平台缺口，明确不做**）

| 项 | 内容 |
|---|---|
| **五问复核** | ① **影响多个业务？是**（业务上需要汇总）② **属平台通用机制？否** —— 聚合应在建模层物化，不是查询层通用机制。③ **只是某业务未实现？否** —— 是设计选择。④ **第二类业务一定需要？否** —— 可在 DWS/ADS 层物化。⑤ **最小方案？** 保持现状。 |
| **结论（V2 校准）** | **从「平台缺口」移出。** V1 把它列为 G-9 并标 P3「明确不做」，但既然明确不做，就**不应计入平台缺口清单** —— 否则会虚增缺口数量并误导优先级。V2 将其移入 §8「明确不做的过度设计事项」（N-5），此处仅保留说明与交叉引用。 |
| **为什么不属平台缺口** | `QueryDefinition` 只有投影/参数/过滤模板/排序模板/分页/执行上限，**无 `GROUP BY` / `SUM` / 窗口函数**。这是**刻意的设计选择**：查询层只做投影与过滤，聚合在 DWS/ADS 物化。加聚合算子会打开「谁都能执行任意聚合」的权限面，并与 ADR-0008 稳定分页语义冲突。 |
| **真正的缺失** | 不是「查询层缺聚合」，而是**「物化层的表达效率」**（每次新增指标都要新 taskType + Executor + Writer + Reader + 数据集）。这已在 G-10 中登记。 |
| **证据** | L1（`QueryDefinition` record 字段；`QueryPlanner` 无聚合概念）。 |

---

### G-10 转换链路缺少可复用的转换骨架

| 项 | 内容 |
|---|---|
| **五问复核** | ① **影响多个业务？是** —— 每类业务的每层转换都受影响。② **属平台通用机制？是** —— 骨架属平台，具体 map 属业务。③ **只是某业务未实现？否** —— 是平台缺少可复用结构。④ **第二类业务一定需要？不一定** —— 可以照抄美团逐层实现（虽然成本高）。⑤ **最小方案？** 两件小事（见下）。 |
| **结论（V4）** | **确认属效率债，非接入阻塞。** 「第 8 个 Reader 前抽取」门禁**已被超过**（当前 **21** 个业务 `Doris*PhysicalReader`），**仍未抽取**。四渠道继续复制 Reader/Writer/插件完成接入。 |
| **为什么属于平台能力** | 每次新表仍是「新 taskType + Executor + Writer + 插件 + Reader + 数据集」。平台提供零件，不是转换骨架。 |
| **影响哪些业务** | 全部的**实现效率**，不决定能否接入。 |
| **最小实现方案** | 仍不建议通用 `DATA_TRANSFORM`。抽 `AbstractDorisSnapshotReader` 属重构，**不与业务接入混做**。 |
| **优先级** | **P2，非当前必须。** 门禁过期不等于现在必须抽。 |
| **证据** | L1：`queryexecution/reader/` 24 个 `Doris*.java`（1 公共 + 2 POC + 21 业务）。 |

> **关于「每类业务约 30 个新类」的说明**：V1 曾在「影响哪些业务」中写「每个来源约 30 个新类」。该数字**已删除**，理由与替代口径见 §6.7。此处只保留「无骨架导致重复劳动」这一**定性结论**，不再给出未经证实的确定数字。

---

### 3.1 G-11 的重新归类（**V2 校准：从平台缺口降级为未来业务需求**）

V1 在 §6.8 新识别了 G-11「出站查询、限流与 Token 管理完全缺失」，并建议 P1。**按本任务「不要因为某项能力尚不存在就自动认定它是当前平台缺口」的要求，V2 重新复核：**

| 五问 | 复核结论 |
|---|---|
| ① 影响多个业务？ | **是（未来）** —— 京东、淘宝、富友堂食、抖音团购都需要。 |
| ② 属平台通用机制？ | **是（若建设）** —— 出站 HTTP、限流、Token 管理是通用技术能力。 |
| ③ 只是某业务未实现？ | **否** —— 平台完全没有此类能力。 |
| ④ **第二类业务接入时一定需要？** | **否** —— 取决于第二类业务的接入方式。**若只做「回调推送」而不做「主动补查」，则完全不需要**。 |
| ⑤ 最小方案？ | 受控出站 HTTP 封装 + 按 sourceId+endpoint 限流 + Token 存储刷新。 |

**V2 结论：G-11 不列为当前平台缺口，降级为「未来业务需求」，归入 §6.7 与 §7 的条件触发项。**

理由：
1. 平台当前业务（美团）**不需要**出站查询 —— 美团订单信息全部来自回调报文。
2. 「主动补查」是**各来源的业务需求**（京东要补金额拆分、淘宝要补账单、富友要补会员余额），不是平台固有职责。
3. 只有当**第二个业务确实需要主动补查**时，才构成平台缺口。在那之前建设属于**预先建设空壳**，违反 AGENTS.md「SPI/Adapter/Plugin 只在存在真实扩展点时引入」。
4. 但需**保留识别** —— 否则第二类业务接入时会临时发现，导致工期不可控。因此放在 §6.7 并给出触发条件。

---

### 3.2 缺口复核结论汇总（V2）

| 编号 | 缺口 | 复核结论 | 优先级 | 阻塞第二类业务接入 | 阻塞生产上线 |
|---|---|---|---|---|---|
| **G-1** | ODS→DWD：表白名单已参数化；列集已下沉到 Source | **表名与 Reader 内列集已关闭**；新表仍须显式 Source | **P2**（装配方式） | **条件性（仅新 `ods-row://` 表）** | 否 |
| **G-5** | 内部写端点无认证 | **确认平台缺口** | **P0** | 否 | **是** |
| **G-6** | PII 明文与生命周期 | **确认平台缺口** | **P0** | 否 | **是** |
| **G-2** | 回调无统一模板 | **暂不抽取**（两来源已平行实现） | 不排期 | 否 | 否 |
| **G-3** | sourceId 单 taskType | **模型限制仍在**；美团已拆 sourceId 绕过 | 条件触发 | 否 | 否 |
| **G-7** | Scheduler 无实际调度 | **确认**；手工触发可绕过 | P1（被 G-5 阻塞） | 否 | **是**（自动化产品） |
| **G-8** | Published Pointer 当前版本成员受限 | **真实限制**（855/969 已实证）；非接入阻塞 | P1（需决策） | 否 | 否 |
| **G-4** | 业务质量规则为空 | **拆分：平台机制已完整 + 业务零实现** | P2 | 否 | 否 |
| **G-10** | Physical Reader 重复实现 | **效率债**；第 8 个 Reader 门禁已超过仍未抽 | P2 | 否 | 否 |
| ~~G-9~~ | 聚合查询缺失 | **移出缺口清单** → §8 N-5 | — | — | — |
| ~~G-11~~ | 出站查询/限流/Token | **降级为未来业务需求** → §6.7 | — | 否（取决于接入方式） | 否 |

**汇总**：V1 的 11 项缺口经复核后为 **9 项确认平台缺口**（G-1..G-8、G-10）+ **1 项拆分**（G-4）+ **2 项移出**（G-9、G-11）。

**V4 关键变化**：
- 淘宝 217 已作为第二来源验证平台骨架；**G-2 暂不抽取**。
- **没有任何一项是「所有第二类业务必然阻塞」**。G-1 只在 ODS→DWD 读非白名单表时硬阻塞。
- 生产上线仍被 G-5、G-6、以及自动化产品所需的 G-7 阻塞。
- C-08 Writer 已 `@Component` 自动收集（不再改配置类）、ODS v1 `OdsPublicationOrchestrator` 硬编码、Scheduler 空壳：**适用条件见各节，不要写成当前业务接入的总阻塞。**

---

### 3.3 平台缺口 vs 业务缺口的边界判定表

为避免后续反复混淆，给出可直接套用的判定表：

| 现象 | 归类 | 判定理由 | 本文位置 |
|---|---|---|---|
| 美团完整退款业务未实现 | **业务缺口** | 已有 part/agree **观察级 ODS**；缺全额/`reject`/到账/与原支付关联/退款 DWD | §5.4 |
| 美团支付只有「观察」无流水 | **业务缺口** | 美团报文本身无支付交易号，属来源事实限制，非平台能力缺失 | §5.4 |
| 440/855/969 无订单头级标准化 | **业务边界** | 已有独立观察 ODS；**不得**并入 441 订单状态 | §5.4 |
| 淘宝未迁其余事件族 | **业务边界** | 217/getOrder/退款查询/头明细 DWD 已有；其余未迁 | §6.2 |
| 恒等式校验写在 Executor 里 | **业务缺口**（位置问题） | 平台 `ValidationRule` 机制已就绪；业务未使用 | G-4 |
| 新 `ods-row://` 表须显式 `OdsRowTableSource` | **平台缺口（剩余）** | 列集已下沉；Source 未自动收集 | G-1 |
| 内部写端点无认证 | **平台缺口** | 平台安全基础能力 | G-5 |
| PII 无生命周期 | **平台缺口** | 平台治理职责 | G-6 |
| 无调度 | **平台缺口** | 平台控制面职责 | G-7 |
| Pointer 单值 | **平台缺口** | 平台控制面模型 | G-8 |
| 出站查询/限流/Token | **未来业务需求** | 当前业务不需要；取决于第二类业务接入方式 | §6.7 |
| 查询层无聚合 | **明确不做** | 设计选择，聚合在物化层 | §8 N-5 |
| 转换链路无骨架 | **平台缺口（效率类）** | 平台缺可复用结构，但不阻塞接入 | G-10 |

---

### 3.4 迁移证据纪律（A3 新增）

本节确立「旧系统已接入」与「新平台已迁移完成」之间的证据边界。**这是本清单最重要的纪律之一，违反它会导致迁移进度被严重高估。**

#### 3.4.1 核心原则

> **旧系统业务已接入，是「迁移需求」和「业务事实」的依据，不是「新平台迁移完成」的证据。**

| 旧系统事实 | 能证明什么 | **不能证明什么** |
|---|---|---|
| 旧系统有该渠道的回调入口 | 该业务**真实存在**且有生产流量 | 新平台能接入该渠道 |
| 旧系统有该渠道的 FactMapper | 该业务的**字段语义已被理解** | 新平台的 Executor 已实现 |
| 旧系统有该渠道的生产事实数据 | 该业务的**数据规模与复杂度** | 新平台已产出等价数据 |
| 旧系统有该渠道的定时任务 | 该业务的**运行节律** | 新平台有调度能力 |

#### 3.4.2 每项业务必须分别验证的四层

不得用一层的证据推断另一层。**四层全部独立成立，才能称为「迁移完成」。**

| 层级 | 验证内容 | 验证方法 | 美团当前状态 |
|---|---|---|---|
| **L-A 旧系统实际实现** | 旧系统该业务做了什么、做到什么程度 | 读旧系统代码 + 生产数据（R1–R5 已覆盖） | **已验证**（R2 记录美团 3872 万事件） |
| **L-B 新平台已有承接能力** | 新平台是否具备承载该业务所需的平台机制 | 读新平台代码 + 平台能力清单 | **部分**（骨架具备，见 §2） |
| **L-C 尚未迁移的内容** | 明确列出「旧系统有、新平台无」的清单 | 逐项对比（见迁移矩阵） | **大量**（支付、退款、补查、调度、指标） |
| **L-D 新平台真实迁移验收结果** | 新平台是否**真实跑通**该业务 | 真实 dev 运行 + 验收记录 | 见 §0.5：四渠道 Developer Edition **合成** Dev E2E（契约 `DEV_E2E_ACCEPTED` / 美团手册）。**均非**真实平台验签。V7 **未重跑** Dev E2E。模块回归 ≠ Doris IT |

#### 3.4.3 禁止的表述

| 禁止表述 | 为什么禁止 | 正确表述 |
|---|---|---|
| 「淘宝闪购是待接入的新业务」或「淘宝未接入」 | 旧系统已生产；新平台已有 217 及后续切片 | 「淘宝是**存量迁移**；新平台见 §0.5，**不是** 51 类全量」 |
| 「淘宝闪购已迁移完成」 | 其余事件族未迁；OpenAPI 真实调用 UNVERIFIED | 「217 + getOrder + 退款商品查询 + 头/明细 DWD；不是全量」 |
| 「美团已迁移完成」 | 441 五层 + 若干观察 ODS，支付流水/全量退款/调度仍缺 | 「美团已完成 **441 数仓示范** 与 **440/855/969/退款观察切片**」 |
| 「平台已具备任意业务零改动能力」 | 协议/字段/ACK/语义仍来源专属 | 「骨架已被四渠道验证；专属部分仍须新代码」 |
| 「京东未接入 / 京东暂缓」 | 本分支已有 newOrder + 详情查询 + 头 DWD | 「京东是**部分承接**；其余消息/AFS **未做**；未合入 `main`」 |
| 「富友已接入」或「富友堂食已完成」或「候选头=堂食模型」 | 堂食语义 UNCONFIRMED；仅 `orderType=01` 进入候选头 | 「候选订单头 **不是**已确认堂食模型；`02`/`03` 排除」 |
| 「Dev 合成 e2e = 真实平台验签」 | 测试密钥重算 | 「代码/单测/合成 e2e 与真实验签必须分列」 |
| 「旧系统有该能力，新平台很快能补」 | 旧系统代码不能直接搬（架构不同） | 「旧系统有该能力，新平台需**重新实现**」 |
| 「迁移矩阵已确认」 | 矩阵是基于旧系统调查的**推导**，未经新平台验收 | 「迁移矩阵为**规划依据**，每项需独立验收」 |

#### 3.4.4 与 §0.1 证据等级的关系

本节是 §0.1 四条判级纪律在**迁移场景**下的具体化：

- §0.1 纪律 2「历史运行证据 ≠ 当前持续可用」→ 旧系统证据不能替代新平台验证（本 §3.4.2 L-A vs L-D）。
- §0.1 纪律 4「单来源实现 ≠ 任意业务通用」→ 四渠道切片不能推断团购或未迁事件族可无改动迁移。

**迁移矩阵文档**（[legacy-business-migration-matrix.md](legacy-business-migration-matrix.md)）严格按本节四层结构组织，每项业务独立标注 L-A..L-D 的证据状态。

---

## 4. 平台与业务代码边界

### 4.1 判定规则（可直接用于代码评审）

| 判定问题 | 归平台 | 归业务 |
|---|---|---|
| 是否含来源名称（美团/京东/淘宝/富友/抖音）？ | — | **业务** |
| 是否含业务域概念（订单/支付/退款/堂食/团购/核销）？ | — | **业务** |
| 是否含业务字段名（`order_id`、`payType`、`poi_code`）？ | — | **业务** |
| 是否只是「按标识查表 + 唯一性校验 + 失败关闭」？ | **平台** | — |
| 是否为「新增一种 X」提供注册与分派？ | **平台** | — |
| 是否决定「X 具体怎么算/怎么映射」？ | — | **业务** |
| 是否管理状态机、租约、fencing、Pointer？ | **平台** | — |
| 是否定义某个数据集的物理列与语义？ | — | **业务** |
| 是否提供通用编解码、摘要、规范化？ | **平台** | — |

### 4.2 业务侧必须实现的内容（清单）

以下内容**由程序员在业务模块中实现**，平台只提供扩展点契约：

| # | 业务职责 | 平台扩展点 | 美团示例实现 | 归属模块 |
|---|---|---|---|---|
| B-01 | **来源 API / 回调 / 协议适配** | 无 SPI（C-02 模式） | 美团 9 类；淘宝 8 类 | `ingestion` |
| B-02 | **原始报文解析** | 无（业务自定） | 美团 form 二次解码；淘宝 JSON + `message` 嵌套 | `ingestion` |
| B-03 | **验签算法** | 无（业务自定） | 美团 MD5 小写；淘宝 MD5 大写 | `ingestion` |
| B-04 | **回调类型识别与必要字段校验** | 无（业务自定） | 美团 `MeituanNotifyType`；淘宝仅接受 217 | `ingestion` |
| B-05 | **业务字段映射（来源 → 平台内部 JSON）** | `IngestionEventService.ingest` | `MeituanEventMapper.map` | `ingestion` |
| B-06 | **业务数据模型与物理行契约** | `CanonicalRow` + `ClaimOutputSchema` | `OdsMeituanOrderRow`、`DwdMeituanOrderRow`、`DimMeituanOrderStatusRow`、`DwsMeituanOrderStatusDailyRow`、`AdsMeituanOrderDailyMetricRow` | `platform-contracts-example` |
| B-07 | **业务 DDL** | 无（业务自定） | `deploy/compose/doris/*.sql` + `deploy/dev/doris-poc-schema.sql`（**24** 张 `CREATE TABLE`，两处必须一致） | 部署 |
| B-08 | **ODS / DWD / DIM / DWS / ADS 转换逻辑** | `WorkerExecutor` | 美团五层 + 退款/配送/出餐观察 + 淘宝 217 + 支付观察 | `worker-runtime` |
| B-09 | **转换所需的只读领域服务** | 允许注入（C-06 边界） | `PublishedDwdOrderDailySource`、`DwdOrderDailyAggregateSource`、`AdsPublishedDwsOrderDailySource` | `worker-runtime` |
| B-10 | **物理写入端口** | `ClaimOutputTypeWriter` | **23** 个 `@Component` OutputTypeWriter + **23** 个 Doris Writer | `worker-runtime` |
| B-11 | **业务质量规则** | `ValidationRule`（C-11，**当前为空**） | 目前内联在 Executor 中，**未**上移为规则 | — |
| B-12 | **按表物理核验** | `PhysicalOutputVerifierPlugin` | **23** 个 `@Component` 插件（美团 8 + 淘宝 5 + 富友 5 + 京东 3 + POC 包 2）；Legacy `poc_events` 非 Bean | `platform-management` |
| B-13 | **物理读取** | `RoutedPhysicalReader` | **21** 个业务 Doris Reader + 2 POC + 1 公共 `DorisPhysicalReader` + `LocalFilePhysicalReader` | `data-service` |
| B-14 | **Dataset Contract + Query Definition** | `BusinessDatasetDefinition` | **21** 个业务 `*DatasetDefinition`（另 4 个 POC） | `platform-contracts-example` |
| B-15 | **业务指标定义** | 声明式（QueryDefinition 投影） | `AdsMeituanOrderDailyMetricReadModel` | `platform-contracts-example` |
| B-16 | **状态语义映射** | 无（业务自定） | `MeituanOrderStatusMapping`（封闭 5 值 + 证据等级） | `platform-contracts-example` |
| B-17 | **来源路由登记** | 配置 | `application-dev.yml` **11 条**（4 美团 + 3 淘宝 + 2 富友 + 2 京东） | `task-control` |

### 4.3 平台侧禁止出现的内容

- 任何来源名称、业务域名词、业务字段名出现在 `platform-contracts`、`platform-common-core`、`platform-observability-starter`、`gateway`、`identity`、`pipeline`、`scheduler`。
- 平台分派代码中出现 `if (type.equals("MEITUAN"))` 这类分支。已核验：`WorkerOutputTypeRegistry`、`PhysicalOutputVerifierPluginRegistry`、`PhysicalReaderRegistry`、`WorkerExecutorRegistry`、`ValidationRuleRegistry` 五处注册表**均已无业务分支**。
- 平台模块直接访问业务物理表（除各 `OdsRowTableSource` 内的 SELECT，见 G-1）。

### 4.4 当前边界的真实薄弱点（如实记录）

| # | 薄弱点 | 位置 | 性质 |
|---|---|---|---|
| I-1 | `ods-row://` 允许表 | `OdsRowReference.parse(ref, allowedTables)` + `worker-runtime.ods-row.allowed-tables` | **已参数化**。剩余：显式 `OdsRowTableSource` → G-1 |
| I-2 | 新增输出类型曾需改平台配置类 | `DorisWorkerOutputConfiguration` | Writer 已 `@Component` 收集；**Lookup 与 ODS Source 仍显式 `@Bean`** |
| I-3 | 业务代码物理位于平台服务包内 | `worker-runtime/execution/*`、`data-service/queryexecution/reader`、`manifest/meituan` 与 `manifest/taobao` | 目录级耦合（依赖方向正确） |
| I-4 | Reader 语义副本 | `queryexecution/reader/` 24 个 `Doris*`（1 公共 + 2 POC + 21 业务） | 重复实现 → G-10 |
| I-5 | 业务契约与平台契约同模块 | `platform-contracts` 含 4 个 POC 数据集 | 已缓解（`platform-contracts-example` 已拆分业务数据集，ServiceLoader 按模块发现） |

---

## 5. 美团示例的扩展点说明

本节说明**现有代码如何用平台扩展点实现一个业务示例**，作为后续业务的参照。所有路径均已核验。

> **V4 限定**：本节描述**链路如何被平台扩展点承载**，不是「美团全量已迁移」。必须同时记住：
> 1. **441** 有订单头解析及后续 DWD/DIM/DWS/ADS。**440 / 855 / 969 / 退款 part·agree** 是**独立观察级 ODS**，字段与语义不同，**不得合成统一订单状态**。172 接单仍拒绝。
> 2. **五层链路可走通但自动编排未实现** —— 需逐层手工触发；`OdsPublicationOrchestrator` 仍硬编码 ODS v1。
> 3. **支付仍是观察不是流水**。退款**不是「未实现」**，而是**仅代运营部分退款观察**；完整退款业务未交付。
> 4. 现有端到端使用**测试密钥与合成/脱敏样本**，**不是**真实美团平台验签。

### 5.1 六条业务链路的扩展点使用

```
① 美团回调（form + MD5）
   POST /internal/ingestion/meituan/callbacks/{order-status|delivery-status|meal-assessment|meal-done}
   └─ MeituanCallbackController ──→ MeituanCallbackService（8 步：留存→验签→识别→校验→映射→Ingest→ACK）
        └─ MeituanEventMapper.map ──→ 内部 JSON
             └─ IngestionEventService.ingest ──→ ingestion_record + ingestion_event_outbox（同事务）
   扩展点使用：C-02（专用入口模式）+ C-01（Outbox）
   覆盖边界：order-status(441)→订单 ODS 及后续层；delivery-status(440)→配送观察 ODS；meal-assessment(855)/meal-done(969)→出餐观察 ODS（两行独立）；refund part/agree→退款观察 ODS。ACK 成功不等于写入同一张订单状态表。

② Kafka → Task Control
   ingestion.record.accepted ──→ IngestionRecordAcceptedService
        └─ 按 sourceId 查路由（订单/退款/配送/出餐各一条）──→ 对应 taskType
             └─ 建 Task + execution_request_outbox
   扩展点使用：C-03（配置驱动路由，1 段 YAML，零代码）

③ Worker 执行 ODS
   task.execution.requested ──→ WorkerExecutionRunner
        └─ inputRef scheme = ingestion-record/.../raw-payload
             └─ IngestionRawPayloadResolver（摘要校验）
                  └─ MeituanOrderExecutor（TASK_TYPE=MEITUAN_ORDER_OBSERVATION）
                       └─ 输出 output_type=ODS_MEITUAN_ORDER_V1
                            └─ OdsMeituanOrderOutputTypeWriter.parse（ClaimIdentity 注入四元组）
                                 └─ DorisMeituanOrderWriter.insert → 读回确认 → Manifest
   扩展点使用：C-05（框架）+ C-06（Executor）+ C-07（scheme ①）+ C-08（Writer）
   覆盖边界：`MeituanOrderExecutor` 只消化 441 订单观察。440/855/969/退款走**各自 Executor 与 ODS 表**，禁止补默认值伪装成订单头。

④ DWD 转换（读 ODS 一行）
   inputRef scheme = ods-row://ods_meituan_order/{taskId}/{attemptId}/{fencing}/{gen}
        └─ OdsRowInputResolver ──→ OdsRowReader.readOne（恰好一行 + SHA-256）
             └─ MeituanOrderDwdExecutor（TASK_TYPE=MEITUAN_ORDER_DWD_TRANSFORM）
                  └─ DwdMeituanOrderOutputTypeWriter → DorisDwdMeituanOrderWriter
   扩展点使用：C-07（scheme ②）← **此处撞上 G-1**
   状态映射：MeituanOrderStatusMapping（4/8/9 → VERIFIED_OFFICIAL；2 → UNVERIFIED/CONFLICT）
   覆盖边界：status=2 的语义仍是 UNVERIFIED（与官方文字冲突），不是「待接单」

⑤ DIM / DWS / ADS
   DIM：MeituanOrderStatusDimExecutor（taskType=MEITUAN_ORDER_STATUS_DIM_TRANSFORM），输入 ods-row://
   DWS：MeituanOrderDwsDailyAggregateExecutor（taskType=MEITUAN_ORDER_DWS_DAILY_AGGREGATE）
        inputRef scheme = dws-window://{statDate}
        └─ DwsWindowInputResolver（规范化 JSON 摘要校验）
             └─ PublishedDwdOrderDailySource（业务领域服务，持有 JdbcTemplate，只读**已发布** DWD Manifest 成员）
                  └─ DwdOrderDailyAggregateSource（纯函数聚合口径：时区/去重/分桶/证据摘要）
                  └─ 时区 Asia/Shanghai 左闭右开 + 五级去重排序 + 证据摘要
   ADS：MeituanOrderAdsDailyMetricExecutor（taskType=MEITUAN_ORDER_ADS_DAILY_METRIC）
        └─ AdsPublishedDwsOrderDailySource（只消费**已发布** DWS Manifest 成员 + 摘要核验 + 一致性收敛）
   扩展点使用：C-07（scheme ③）+ C-06（Executor 注入只读领域服务）+ C-13（ADS 消费已发布版本）
   覆盖边界：DWS 单版本单成员；ADS 只覆盖「日订单量」一个指标

⑥ 发布与查询
   Write Intent → Manifest 登记 → Validation（PhysicalOutputIntegrity + 按表插件）→ Publication → Pointer
        └─ manifest/meituan 与 taobao 按表插件（C-10）
   Data Service：Doris*PhysicalReader（C-14）+ QueryDefinition（C-13）
   Gateway：POST /api/datasets/{id}/queries/{q}/versions/{v}/execute（C-15，新数据集自动可达）
   覆盖边界：发布编排硬编码 ODS v1（报告 R-6）；DWD/发布当前手工触发；Data Service 默认当前 Pointer。美团 DWS query v2 Gateway 有 2026-12-29 Dev 证据；其余渠道 Gateway UNVERIFIED
```

### 5.2 美团示例对平台扩展点的实际消耗统计

| 扩展点 | 美团使用量 | 是否需要改平台代码 |
|---|---|---|
| `WorkerExecutor` | 美团多层 + 观察切片（见代码 `TASK_TYPE`） | 否 |
| `ClaimOutputTypeWriter` | 每表一套 | 否（`@Component` 自动收集） |
| `PhysicalOutputVerifierPlugin` | 美团 8 + 淘宝 5 + 富友 5 + 京东 3（全仓 `@Component` 23，含 2 个 POC 包插件） | **否**（注册表分派） |
| `RoutedPhysicalReader` | **21** 个业务 Doris Reader | 否（+ YAML Profile） |
| `BusinessDatasetDefinition` | **21** 个业务数据集 | 否（+ services 一行） |
| `ValidationRule` | **0 个业务规则** | — |
| 来源路由 | 11 条 YAML | 否 |
| `OdsRowReference` 白名单 | 由 Worker Runtime 配置声明（dev：`ods_meituan_order`、`ods_fuiou_payment_push`） | **否**（表名）；Source 仍显式装配 |

### 5.3 美团示例已证明的平台价值（**V2 校准：区分「证明了什么」与「没证明什么」**）

| 结论 | 证据 | V2 限定 |
|---|---|---|
| 控制面（Write Intent → Pointer）**数据集无关**，新增业务不改控制面 | 美团多层 + 观察切片 + 淘宝 217 复用同一状态机 | **状态机**数据集无关成立；**发布编排脚本**仍硬编码 ODS v1（C-09 / R-6） |
| `PhysicalOutputVerifierPlugin` 抽象**成立** | 新表只加插件类，分派链零改动 | 美团多表 + 淘宝 217 已挂插件；核验逻辑仍复制 |
| Executor 不接触数据库的约束**可遵守** | 业务 Executor 约定不注入 `DataSource` | 靠约定维持，无编译期强制 |
| 五层（ODS→DWD→DIM→DWS→ADS）**链路可走通** | P1-A4：26 项断言全 PASS，含真实 Doris 写入、Manifest、Validation、Publication、Pointer、Data Service 查询 | **V1 曾写「端到端真实闭环成立」，V2 按报告 R-3/R-5 改为「链路可走通」** —— 全部为**手工逐层触发**，自动编排未实现。**V3（2026-12-31）**：441 的 ODS→DWD 两段已自动（`MeituanOdsPublicationTrigger` / `MeituanDwdPublicationTrigger`），DIM/DWS/ADS 仍手工。**V4（2026-12-31）**：DWS→ADS 两段（任务创建 + 发布）均已自动；**V5（2026-12-31）**：DWD→DIM 的任务创建已自动（发布复用既有 `MeituanDimPublicationTrigger`），仍手工的只剩 DIM→DWS 任务创建 |
| 业务代码可集中在 `platform-contracts-example` | 17 个业务契约类已迁出 `platform-contracts` | 成立 |

> **V2 关键修正**：V1 的「五层端到端真实闭环成立」易被读成「自动编排可用」。按报告 R-3「不能据此认定自动编排已经实现」与 R-5「ODS 到 ADS 完整自动触发链路尚未实现」，V2 改为「链路可走通（手工逐层触发）」。这不是否定 P1-A4 的验收结论 —— P1-A4 验收的确实是数据链路，**不含调度编排**。

### 5.4 美团示例的完整度（**V2 新增：按报告口径逐项标注**）

| 层/能力 | 代码 | 测试 | 真实 dev 证据 | 覆盖范围与限制 |
|---|---|---|---|---|
| 回调接收 + 验签 + 幂等 | 有 | 有 | **Dev 合成 e2e** | 测试密钥；**非**真实美团验签。441/440/855/969/refund 路径均可 ACK |
| 原始报文留存 | 有 | 有 | **有**（报告 R-1 + 后续切片） | PII 明文，无 TTL（G-6） |
| Outbox / Kafka | 有 | 有 | **有** | — |
| Task Control | 有 | 有 | **有** | 美团 4 个 sourceId（855/969 共用 meal） |
| Worker Runtime | 有 | 有 | **有** | 轮询 opt-in 默认关闭 |
| 订单头解析与标准化 | 部分 | 有 | 部分 | **仅 441** 进入订单 ODS/DWD；不能认为所有订单类型已接入 |
| 441 ODS 及后续层 | 有 | 有 | **有**（P1-A4） | 手工逐层；自动编排无 | **V3**：441 ODS→DWD 两段已自动（Task Control 触发），DIM/DWS/ADS 仍手工 |
| 440 配送观察 ODS | 有 | 有 | Dev 合成 e2e（README，测试密钥） | 独立 sourceId/表；`logistics_status` 原样；**非**订单状态 |
| 855/969 出餐观察 ODS | 有 | 有 | Dev 合成 e2e（README，测试密钥） | 共用 meal sourceId；Doris 两行独立；Pointer 只暴露最新一行；**不得**把 969 当 855 完成态 |
| DWD | 有 | 有 | **有**（报告 R-3） | **仅 441 订单 ODS→DWD**；1 行；status=2 → UNVERIFIED |
| DIM | 有 | 有 | **有**（报告 R-3） | 2 行；门店维被真实数据否决 |
| DWS | 有 | 有 | **有**（报告 R-3） | 2 行；单版本单成员；跨运行仲裁缺失（R-7） |
| ADS | 有 | 有 | **有**（报告 R-3） | 1 行；仅「日订单量」一个指标 |
| **自动编排（ODS→ADS）** | **部分** | 有 | **无**（本次仅单元/集成测试） | **V3（2026-12-31）**：ODS→DWD 两段自动发布已实现（`MeituanOdsPublicationTrigger` 扫描 ODS Task 成功 → `POST /internal/meituan-ods-publications`；COMMITTED 后 Outbox→Kafka→DWD Task→`MeituanDwdPublicationTrigger`）；**DWD→DIM/DWS/ADS 仍未自动**，故 ODS→ADS 全自动仍不成立。Dev 运行态 E2E 尚未执行。**V5（2026-12-31）**：DWD→DIM 任务创建已自动并完成 Dev E2E（ODS→DWD→DIM 全自动，DIM 发布复用既有触发器），仍手工的只剩 DIM→DWS |
| 查询（Data Service） | 有 | 有 | **有** | 默认当前 Pointer。美团 DWS query v2 Gateway+API Key：2026-12-29 Dev E2E；**不是**生产公网 |
| **支付业务** | 观察 | 有 | 有（观察） | **报告 R-8：不能认定为完整实现**。只有「支付观察」，非支付流水；美团报文无支付交易号 |
| **退款业务** | 观察 ODS | 有 | Dev 合成 e2e（README） | **仅**代运营 `part`/`agree`；`agree`≠到账；无全额/`reject`/与原支付关联。E5-07 旧实现已移除 |
| 调度 | **无** | — | — | 报告 R-4：Scheduler 无实际调度实现 |

### 5.5 美团示例暴露的平台不足（已在 §3 登记）

| 暴露点 | 对应缺口 | 归类 |
|---|---|---|
| 新 `ods-row://` 表须显式 Source | G-1 | 列集已下沉；淘宝/京东/富友 DWD 已走 `DATA_TRANSFORM` 绕过 |
| 回调无统一模板 | G-2 | **暂不抽取**（淘宝已平行实现） |
| 一个 sourceId 仍只能一个 taskType | G-3 | 平台模型限制（美团已拆 sourceId） |
| 无业务质量规则，恒等式写在 Executor 里 | G-4 | 平台机制 + 业务未用 |
| Reader 重复实现 | G-10 | 效率债 |
| Pointer 当前成员受限 | G-8 | 平台限制（855/969 已碰到） |
| **440/855/969 无订单头 DWD** | — | **有意的观察边界**，不是漏做状态机 |
| **完整退款未实现** | — | **业务缺口**（观察切片已有） |
| **支付只有观察无流水** | — | **业务缺口**（来源事实限制） |

---

## 6. 未来业务复用分析

> **前置声明**：本节**不假设**不同来源的业务语义相同。以下分析中，凡涉及旧系统报文结构的描述均引自 [R2](../investigation/legacy-system-survey/R2-four-channel-ingestion-inventory.md)（2026-12-25）与 [41 POS 堂食协议审查](../investigation/production-evidence/41-pos-dine-in-protocol-and-payload-audit.md)（2026-12-06），二者均为**非权威记录**、对旧系统的只读核验，**不代表**新平台已具备对应能力，也不代表新平台应照搬旧系统语义。

### 6.0 本节采用的业务分类（任务指定，V2 统一）

| 业务大类 | 具体来源 | 小节 |
|---|---|---|
| **外卖订单** | 京东 | §6.1 |
| **外卖订单** | 淘宝闪购（部分承接，见 §0.5） | §6.2 |
| **堂食订单（旧系统归类）** | 富友（新平台：观察 ODS + `orderType=01` **候选**头；**不是**已确认堂食模型） | §6.3 |
| **团购数据** | 美团团购 | §6.5 |
| **团购数据** | 抖音团购 | §6.6 |
| （外卖订单补充说明） | 美团 / 京东 / 淘宝闪购横向对比 | §6.4 |

> **分类纪律（不可协商）**：
> 1. **旧系统调查把富友归堂食**；新平台**不得**把 `orderType=01` 候选头写成已确认堂食模型。不得把富友并入外卖。
> 2. **外卖订单 = 美团 / 京东 / 淘宝闪购三家**，不得并入富友。
> 3. **团购数据 = 美团团购 / 抖音团购**，与外卖、堂食均不同构；美团团购与美团外卖同集团但不同产品线。

### 6.1 京东外卖（**V7：newOrder + 详情查询 ODS + 订单头 DWD**）

| 维度 | 判断 |
|---|---|
| **新平台已实现** | `sourceId=jd-waimai-new-order` 观察 ODS；`jd-waimai-order-detail-query` 触发 `order/es/query` ODS；手工 `DATA_TRANSFORM` `jd-waimai-order-header`。入口见 [京东接入契约](../integration/jd-new-order-ingestion.md)。 |
| **已共同验证的平台能力** | 与美团/淘宝共用控制面骨架；渠道专属 Mock HTTP 仅用于 Dev 合成验收。 |
| **明确未实现** | 其余 21 类消息、金额拆分二次查询、AFS、应结、DIM/DWS/ADS、真实 OpenAPI、Gateway。 |
| **不可假设相同的语义** | 旧系统「每笔新订单固定两次查询（详情 + 金额拆分）」**本切片只做了详情查询**；不得写成双查询已完成。支付仍无逐笔流水。 |
| **证据边界** | 代码 + 模块回归 + 合成 Dev E2E（Form + Mock HTTP）。**真实京东验签/OpenAPI UNVERIFIED**。未合入 `main`。 |

### 6.2 淘宝闪购（**V7：217 + getOrder + 退款商品查询 + 头/明细 DWD**）

| 维度 | 判断 |
|---|---|
| **新平台已实现** | 217 观察 ODS；217 触发 getOrder ODS；退款商品查询 ODS（23/25/33/35/37/39，依赖 217 锚点）；订单头 DWD `taobao-shangou-order-header`；商品明细 DWD `taobao-shangou-order-items`。入口与 `DATA_TRANSFORM` 见 [淘宝接入契约](../integration/taobao-shangou-ingestion.md)。Data Service 按 `orderId` 查当前 Pointer。 |
| **已共同验证的平台能力** | 与美团共用控制面骨架；getOrder / 退款查询为**渠道专属** Executor + Mock HTTP（Dev）。 |
| **来源专属（不可平台化）** | JSON 协议、验签、ACK、`message.id`、217 锚点语义。 |
| **明确未实现** | 其余事件族、真实 Token/OpenAPI、DIM/DWS/ADS。**不得**表述为全量迁移完成。 |
| **G-1 / G-2 / G-3** | 观察 ODS 与 `DATA_TRANSFORM` DWD **不走** `ods-row://`。G-2 未抽取。全量四族才会重新碰到 G-3。 |
| **不可假设相同的语义** | 无 217 的退款查询不得独立成立。不得把 217 当成完整支付事实。 |
| **证据边界** | 代码 + 模块回归 + 合成 Dev E2E。**真实淘宝验签/OpenAPI UNVERIFIED**。DWD 与发布**手工**触发。 |

### 6.3 富友订单推送（**旧系统调查曾按堂食讨论；新平台不按堂食标准化承接**）

| 维度 | 判断 |
|---|---|
| **业务分类归属** | **旧系统调查**曾按堂食渠道讨论（41：`orderType=01` 文案为小程序堂食，`02` 外卖被排除，`03` 收银机支付不能直接认定堂食）。**新平台本切片不按堂食标准化归类**：只保存原始 `orderType`，不做堂食/外卖/收银推断。 |
| **可复用的平台能力** | C-01/C-04/C-05/C-09/C-12/C-15/C-17 复用；C-13/C-14 查询与读取新增 |
| **必须新增的业务实现** | 三个独立入口（订单推送、支付推送、会员变更）；验签（`MD5(secret + 去掉 keySign 后的原文)`，**文本级切除** —— 正则定位 + Jackson 流式回退，不是字段重序列化）；事件键（**无命名空间**，订单用 `keySign` 原值、支付用 `paySsn` 原值）；消息版本（订单 `rank*10^13 + 时间戳`，支付**裸 epoch 毫秒无 rank**）；**堂食订单模型**（桌台、就餐人数、开台/结账时间、服务费） |
| **暴露的平台缺口** | **G-2 最严重**：旧系统中富友是**唯一不实现统一 Adapter** 的渠道，三处入口手写同一套步骤 —— 这正是「无适配器抽象」的代价实证；**G-3**（订单/支付/会员三族）；**G-8**（富友是唯一有**真实逐笔支付流水**的渠道，一笔订单多笔支付，与外卖「订单级收款」模型不同构） |
| **不可假设相同的语义** | ① 支付幂等键 `(source_system, third_event_key)` **不含版本**，同键不同报文 → 硬失败 `PAYMENT_PAYLOAD_CONFLICT`；这与订单幂等键 `(source_system, third_event_key, message_version)` 不同。**平台 C-01 的幂等键是 `(source_id, business_event_type, source_event_id)`**，能否承载富友「同键不同版本」的语义**需验证，属待核实**。② **堂食无配送、无平台佣金、无外卖补贴**；金额构成与外卖完全不同构，不得套用外卖的 `shippingFee` / `platformServiceFee` 模型。 |
| **额外平台需求（非当前缺口）** | 出站查询（HMAC-SHA256 + `X-Token-Secret` 两套签名、Redis 租约限流、**整点定时恢复推送**）→ 见 §6.7 未来需求 |
| **迁移状态（必须遵守）** | **订单推送观察 ODS** 已接入。**候选订单头 DWD** 仅 `orderType=01`（规则 `FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01`）；`02`/`03` **排除**。金额单位、时间纪元、堂食语义均为 **UNCONFIRMED**，**不是**已确认堂食业务模型。支付推送是独立切片。会员 **未做**。证据：[富友接入契约](../integration/fuiou-order-push-ingestion.md)。 |
| **证据状态** | PE-43 脱敏样本 + 测试密钥。ODS 与候选头均有合成 Dev E2E。**真实富友验签 UNVERIFIED**。不得把候选头写成堂食标准化已完成。 |

### 6.4 外卖订单补充说明（美团 / 京东 / 淘宝闪购）

> **V2 说明**：V1 曾把「堂食订单（POS）」单列为 §6.4，与富友割裂。V2 已把富友归入堂食（§6.3），此处不再重复堂食分析。
>
> **外卖订单三家的共同点与差异点**（均引自 R2，旧系统记录）：
>
> | 维度 | 美团 | 京东 | 淘宝闪购 |
> |---|---|---|---|
> | 报文形态 | form/query string（二次 URL 解码） | form + 内嵌 JSON（可 AES） | JSON（`message` 是内嵌 JSON 字符串） |
> | 验签 | `MD5(URL?排序参数+secret)` 小写 | `MD5(secret+排序参数+secret)` **大写** | `MD5(排序 k=v 无分隔符+secret)` **大写** |
> | 消息版本 | `时间戳*1000+rank` | `epochMillis*1000+tie`（**独立 codec**） | `timestamp*1000+rank` |
> | 支付事实 | 订单级收款一条 `PRIMARY` | 订单级收款一条 `PRIMARY` | 订单级收款一条 `PRIMARY` |
> | 事实来源 | 回调 + 主动补查 | 回调 + **双查询（详情+金额拆分）** | 回调 + 主动补查 |
> | ACK 语义 | `{"data":"ok"}` / `{"data":"fail"}` | `{"code":"0"}` / 验签失败**返回成功 ACK** | `{"message":"ok"}` / `{"message":"fail."}` |
>
> **结论**：三家虽同属「外卖订单」，但报文、验签、版本编码、ACK 语义**全部不同构**。可复用的是平台骨架（C-01/03/04/05/09/12/15/17），**不可复用**的是任何业务语义与协议细节。

### 6.5 美团团购

| 维度 | 判断 |
|---|---|
| **业务分类归属** | **团购数据** |
| **可复用的平台能力** | C-01/C-03/C-04/C-05/C-06/C-08/C-09/C-10/C-12/C-13/C-14/C-15/C-17 |
| **必须新增的业务实现** | 团购券核销事件接入（**协议待核实**）；券/核销/退款三态模型（与订单状态机不同构）；核销门店维度 |
| **暴露的平台缺口** | **G-2**（团购回调与外卖回调是**不同产品线的回调**，签名与报文可能不同）；**G-3**（团购与外卖共用 `meituan-waimai-order` 会造成语义污染，必须独立 sourceId）；**G-4**（核销业务规则需要质量规则）；**G-8**（按日核销汇总） |
| **不可假设相同的语义** | 团购是**先购后核销**，没有「配送状态」「出餐状态」；一张券可部分退款；核销时间与购买时间分离。**不得复用外卖的 `order_status` 封闭 5 值集** |
| **与美团外卖的关系** | 同一集团、不同产品线、不同回调、不同数据模型。**唯一可复用的是「回调入口模式」这一代码结构**，不是任何业务语义 |
| **证据状态** | **待核实**。仓库无美团团购协议记录。旧系统 R2 记录美团只有外卖回调，**无团购** |

### 6.6 抖音团购

| 维度 | 判断 |
|---|---|
| **业务分类归属** | **团购数据** |
| **可复用的平台能力** | 同 6.5 的通用部分 |
| **必须新增的业务实现** | 抖音开放平台回调接入（**协议待核实**）；券核销模型；抖音特有的退款/撤销语义 |
| **暴露的平台缺口** | **G-2**（第三个团购类来源，**此时适配器抽象已是必需而非可选**）；**G-3**；出站查询（抖音通常需要 access_token 管理）→ §6.7 |
| **不可假设相同的语义** | 抖音团购与美团团购是**不同平台**，券生命周期、退款规则、结算口径均不同。**不得因为「都是团购」就共用数据模型** |
| **证据状态** | **待核实**。仓库与 R2 均无抖音记录 |

### 6.7 未来业务需求（**非当前平台缺口**）与类数口径说明

#### 6.7.1 出站查询 / 限流 / Token 管理（V1 的 G-11，V2 降级为未来需求）

| 项 | 内容 |
|---|---|
| **现状** | 平台**没有**通用出站 HTTP / 限流 / Token 存储。淘宝 getOrder、京东 `order/es/query` 是**渠道专属** Executor；Dev E2E 走 Mock HTTP，**真实 OpenAPI UNVERIFIED**。 |
| **谁需要（尚未做的）** | 京东金额拆分/AFS/应结、淘宝其余 OpenAPI、富友资金/会员、抖音团购。美团当前切片不需要出站。 |
| **为何不计入当前平台缺口** | 渠道已能在业务 Executor 内局部实现；提前建设通用出站违反扩展点纪律。 |
| **最小实现方案（届时）** | 受控出站 HTTP 封装（复用 ADR-0001 已批准客户端选型）+ 按 `sourceId + endpoint` 限流（Redis）+ Token 存储与刷新（Redis + 调度触发）。**不引入 SDK 生成、不做协议适配层。** |
| **证据** | L1（`rg -il "ratelimit|RateLimiter|TokenStore|access_token" services/*/src/main/java` **零命中**；出站 HTTP 客户端仅内部调用）+ R2（旧系统四渠道出站查询与限流清单，证明需求真实存在）。 |

#### 6.7.2 「每类业务约 30 个新类」结论的重新处理（**V2 删除该数字**）

**V1 的问题**：V1 在 G-10 与 §6.1 写过「每个来源约 30 个新类」。这个数字**没有可复核的统计口径**，且把「当前美团示例的组织方式」直接推断为「未来所有业务的固定类数量」。

**V2 的处理：删除该确定数字，改为定性描述 + 可复核的实测口径。**

**（1）美团示例的实测类数（可复核）**

| 模块 | 业务类数 | 说明 |
|---|---|---|
| `platform-contracts-example` | **17** | 5 层 × (Row + ReadModel + DatasetDefinition) = 15，+ 状态维度 2 个 |
| `ingestion/source/meituan` | **9** | Controller / Service / Mapper / FormDecoder / NotifyType / ProtocolException / RawCallbackRepository / SignatureVerifier / AdapterConfiguration |
| `worker-runtime`（executor + output + ads + dws） | **34 个文件** | 其中业务专属约 22（6 Executor + 6 OutputTypeWriter + 6 Doris Writer + 2 领域服务 + 2 输入解析相关），其余为平台框架类 |
| `platform-management/manifest/meituan` | **5** | 5 张表的按表核验插件 |
| `data-service`（业务 Reader） | **5** | 5 张表的物理 Reader |
| **美团业务专属合计** | **约 58 个业务类**（17 + 9 + 22 + 5 + 5） | 这是**美团做满五层**的实际规模 |

**（2）为什么这个数字不能外推为「每类业务 30 个」**

| 原因 | 说明 |
|---|---|
| **层数不同** | 美团做满 ODS→DWD→DIM→DWS→ADS 五层。若某业务只做 ODS 一层，业务类数约 17（9 接入 + 8 ODS 相关），**远少于 30**。 |
| **指标数不同** | 美团 ADS 只有 1 个指标。若某业务要 10 个指标，ADS 层类数会显著增加；反之可能不做 ADS。 |
| **可复用性未知** | 第二类业务能否复用 `platform-contracts-example` 的某些通用结构（如状态维度模式），**取决于该业务语义**，不能预设。 |
| **当前代码组织非最优** | 当前每层都是「新 taskType + 新 Executor + 新 Writer + 新 Reader + 新数据集」，这是 **G-10 缺口**的表现，不是应被固化的标准。若 G-10 补齐，新业务类数会下降。 |
| **协议复杂度差异大** | 美团只需处理 4 种回调且只有 1 种需完整解析。淘宝 51 种事件类型、京东 22 种 + AES + 双查询，接入层类数会明显高于美团。 |

**（3）V2 采用的定性表述**

> **新业务接入的实现规模，取决于三个变量：① 需要做到哪几层（ODS / +DWD / +DIM / +DWS / +ADS）；② 需要多少个指标与数据集；③ 来源协议的复杂度（事件类型数、验签复杂度、是否需主动补查）。**
>
> 以美团为参照：做满五层、单指标、中等协议复杂度时，业务专属类约 **58 个**（实测，可复核）。**该数字是美团的实测值，不是每类业务的预估下限或上限。** 只有在完成「层数 + 指标数 + 协议复杂度」三项确认后，才能对该业务给出类数估算。

**（4）可直接复用的实现（减少新业务工作量的部分）**

| 可直接复用 | 复用方式 | 是否需改平台 |
|---|---|---|
| 平台骨架 18 项能力（C-01..C-18） | 零改动或声明式 | 部分需（C-07 撞 G-1 的列结构；C-08 **不再**加配置类 `@Bean`） |
| `MeituanCallbackService` 的 8 步顺序约定 | 作为**设计参照**（不是代码复用） | 否 |
| `DwsWindowReference` / `DwsWindowInputResolver` | 若新业务也需按日窗口，**可直接复用** | 否 |
| `MockPhysicalReader` 的过滤/排序/分页语义 | **必须复用**（不得自写第二套） | 否 |
| `ClaimRowCanonicalizer` / `ClaimOutputContentParser` | **必须复用**（摘要口径一致） | 否 |
| `PhysicalOutputVerifierPlugin` 注册机制 | 加插件类即可 | 否 |
| `BusinessDatasetDefinition` + ServiceLoader | 加类 + 一行 services | 否 |
| `PublishedDwdOrderDailySource` 的「只读已发布成员 + 摘要核验」形态 | 作为**业务参照**（与 `AdsPublishedDwsOrderDailySource` 同构），语义需按新业务重写 | 否 |
| `DwdOrderDailyAggregateSource` 的时区/去重/证据摘要算法 | 作为**业务参照**，语义需按新业务重写 | 否 |

#### 6.7.3 复用结论汇总（V2 业务分类）

| 业务分类 | 具体来源 | 平台零改动可复用 | 需新增业务实现（定性） | 暴露的平台缺口 | 未来需求 |
|---|---|---|---|---|---|
| **外卖订单** | 美团 | 骨架已跑 | 441 五层 + 440/855/969/退款观察 ODS | G-1（仅 ODS→DWD 新表）、G-8、G-10、C-08 | — |
| **外卖订单** | 京东 | 骨架已跑（newOrder + 详情 ODS + 头 DWD） | 其余消息/AFS/金额拆分/应结未做 | G-3（若不愿拆 sourceId） | 真实 OpenAPI / 通用限流 Token **未做** |
| **外卖订单** | 淘宝闪购 | 骨架已跑（217 + getOrder + 退款查询 + 头/明细 DWD） | 其余事件族未迁 | G-2 暂不抽；全量时再看 G-3 | 真实 OpenAPI / Token 刷新 **未做** |
| **富友订单推送（不按堂食标准化计）** | 富友 | 骨架已跑（观察 ODS + `01` 候选头 DWD） | 堂食语义 UNCONFIRMED；支付/会员未并入本闭环 | G-2 仍不抽 | 真实验签 UNVERIFIED |
| **团购数据** | 美团团购 | C-01/03/04/05/06/08/09/10/12/13/14/15/17 | 团购回调 + 券核销模型 | **G-2, G-3, G-4, G-8** | 待核实 |
| **团购数据** | 抖音团购 | 同上 | 抖音回调 + 券核销模型 | **G-2（必需）, G-3** | 出站查询 + Token |

> **分类纪律**：富友**仅**归属堂食订单，不得并入外卖订单；美团团购与美团外卖**同集团但不同产品线**，不得共用数据模型；抖音团购与美团团购**不同平台**，不得因「都是团购」共用模型。

---

## 7. 后续开发优先级

排序原则：**先解除硬阻塞 → 再补生产必需 → 再做效率优化 → 最后明确不做**。

### 阶段 0：解除第二类业务接入的硬阻塞（P0）

| 顺序 | 事项 | 类型 | 规模 | 前置 | 验收标准 |
|---|---|---|---|---|---|
| 1 | **G-1 `OdsRowReader` 列集下沉**（表白名单已参数化） | 重构（列结构不同的 ODS 走 `ods-row://` 时必须） | Reader + 调用点 | 无 | 新增列结构不同的 ODS 表走 `ods-row://` 时不必改平台 Reader 列常量 |
| 2 | **G-5 内部写端点认证** + 服务绑定收敛 | 安全实现 | 4 个服务 + 共享组件 | 无 | 未携带令牌的 `/internal/write-intents`、`/internal/tasks`、`/internal/publications/*` 返回 401；`ingestion` 既有认证行为不变 |
| 3 | **G-6 PII 最小治理（A 级）** | 安全 + 生命周期 | 配置 + 保留期声明 | 与 2 同批 | 原始报文保留期明确；DB 权限收敛；无新增明文副本 |

### 阶段 1：第二个来源接入前必须评估（P1）

| 顺序 | 事项 | 类型 | 规模 | 前置 | 验收标准 |
|---|---|---|---|---|---|
| 4 | **G-2 统一回调模板** | **暂不抽取** | — | 第三个来源且协议仍可对齐时再评估 | 当前美团与淘宝平行实现已够用；**不要抽象 ACK** |
| 5 | **G-3 路由二级分派键** | 能力扩展 | 1 配置模型 + 1 解析点 | 接入「多语义族」来源时 | 同一 sourceId 下 3 个语义族可路由到 3 个 taskType；未登记取值显式失败；「调用方不能指定 taskType」约束不变 |
| 6 | **G-7 XXL-JOB 单 JobHandler** | 实现 | 1 Handler + 1 配置 | **G-5 必须先完成** | 指定时刻自动产出；重复触发不产生第二行 |
| 7 | **G-8 多统计日共存** | **架构决策** | 0 代码（先决策） | 需产品/架构确认 | 明确选 (a) 多成员单版本 还是 (b) 版本集合语义；决策后更新 ADR-0005 |
| 8 | **（条件触发）出站查询/限流/Token 最小集** | 新能力 | 3 组件 | **第二个业务确实需要主动补查时** | 见 §6.7.1。**不满足触发条件时不做** |

### 阶段 2：效率与质量（P2）

| 顺序 | 事项 | 类型 | 规模 | 前置 | 验收标准 |
|---|---|---|---|---|---|
| 9 | **G-10a `AbstractDorisSnapshotReader` 抽取** | 重构 | 1 基类 + 现有 Reader 改造 | **已超过第 8 个 Reader，仍未抽**；不与接入混做 | 抽取后行为不变；既有 Doris IT 全通过 |
| 10 | **G-4 业务质量规则上移** | 规则实现 | 3–4 个 Rule + 1 RuleSet 版本 | 无 | 金额非负、状态封闭集、恒等式、时间戳格式由 Validation 层校验；Executor 内联断言不重复 |
| 11 | **G-10b 单行转换骨架** | 抽象 | 1 骨架 + 试点 | 第二个来源接入后 | 新转换只需提供 `map` 纯函数 |
| 12 | **G-1 附带：`OdsRowTableSource` 自动收集** | 重构 | 配置类 | 列集下沉 **已完成** | 新 `ods-row://` 表不必改 `DorisWorkerOutputConfiguration` |

### 阶段 3：明确不做（P3，需记录原因以防反复提议）

| 事项 | 不做的理由 |
|---|---|
| **通用聚合查询（GROUP BY / 窗口函数）** —— 原 G-9 | 会打开「谁都能执行任意聚合」的权限面；与 ADR-0008 稳定分页语义冲突；聚合应在 DWS/ADS 物化层完成。**V2：已从缺口清单移出，见 §8 N-5** |
| 开放任意 `DATA_TRANSFORM`（无白名单） | 权限面问题。**已有**白名单 `DataTransformExecutor`（淘宝头/明细、京东头、富友候选头），**不是**任意 SQL |
| 业务 SDK / 独立业务模块拆分 | 美团与淘宝代码仍同仓同服务；拆模块成本高于收益 |
| Plugin / SPI 平台体系（动态类加载、生命周期） | 已有 5 个真实扩展点（Executor / OutputTypeWriter / VerifierPlugin / PhysicalReader / ValidationRule），够用；再加会引入不必要的复杂度 |
| Flink / Spark | 单日数据量远未到阈值 |
| DolphinScheduler / DAG 引擎 | 当前链路是线性的，无 DAG 需求 |
| 为 `QueryDefinition` 加算子 | 同「通用聚合查询」 |

---

## 8. 明确不做的过度设计事项

本节独立列出**当前不应建设**的内容，并给出可量化的触发条件，避免后续反复提议或提前建设。

| # | 不做的事项 | 为什么现在不做 | 何时重新评估（触发条件） |
|---|---|---|---|
| N-1 | **业务 SDK** | 美团与淘宝 217 仍共用同一套内部 API；尚无多业务模块消费方 | 出现 2 个以上**独立业务模块**需要共用客户端 |
| N-2 | **独立业务模块 / 独立部署单元** | 淘宝代码仍放在 ingestion/worker/data-service 包内；依赖方向正确 | 需要独立扩容或独立发布节奏时 |
| N-3 | **插件平台（Plugin 生命周期 / 动态类加载 / 独立配置文件）** | 已有 5 个「按标识查表 + 启动期唯一性校验 + 重复即失败」的注册表，形态统一、无需生命周期管理 | 出现「运行时热插拔」真实需求（当前所有扩展点都是启动期装配） |
| N-4 | **开放任意 `DATA_TRANSFORM`（无 transformId 白名单）** | 任意调用方执行任意转换，权限面不可控。**已实现**的是白名单 `DATA_TRANSFORM`（见 §0.5），不得把白名单写成通用转换引擎 | 出现无法用白名单 transformId 表达、又必须开放任意脚本/SQL 时再评估 |
| N-5 | **`QueryDefinition` 聚合算子（GROUP BY / SUM / 窗口）** | 权限面 + 与 ADR-0008 稳定分页语义冲突；聚合应在物化层完成 | 出现「无法预先物化、必须查询时聚合」的真实场景，**且** ADR-0008 已实现 |
| N-6 | **Flink / Spark** | 单日数据量远未到阈值；DWS 当前用「一次查询 + Java 聚合」，示例规模为个位数行 | 单日单表行数达到 Java 聚合不可承受的量级（需先测量，不预设阈值） |
| N-7 | **DolphinScheduler / DAG 引擎** | 当前链路是线性 ODS→DWD→DIM→DWS→ADS，无分支、无并行、无依赖图 | 出现真实 DAG 需求（多分支、条件依赖、跨数据集编排） |
| N-8 | **通用「业务语义统一模型」** | 四渠道语义客观不同构（支付：富友逐笔 vs 其余订单级；退款：京东 AFS 独立源；订单锚点：淘宝 217 唯一）。强行统一会制造错误语义 | **不建议**在任何阶段做。统一模型应在 ADS/指标层通过明确口径实现，而非在 ODS/DWD 层假装同构 |
| N-9 | **`PhysicalOutputVerifierPlugin` 公共基类** | 按表插件已超过当年「第 8 张」门禁，**仍未抽**；属效率债 | 与业务接入解耦后再评估；不是当前阻塞 |
| N-10 | **回调 ACK 语义抽象** | 四家 ACK 体与失败策略**根本不同**（京东验签失败刻意返回成功 ACK）。抽象 ACK 会隐藏关键差异 | **不建议**做。ACK 必须由每个 adapter 自行决定 |
| N-11 | **原始报文加密存储 / 字段级加密** | 需先有 G-5 认证与 G-6 生命周期；无认证的加密收益有限 | G-5、G-6 A 级完成后，按 E2-01-VERIFY-11 的 B/C 级评估 |
| N-12 | **多租户 / 多品牌隔离** | 当前无租户概念；旧系统品牌绑定在 `dim_brand_thirdparty`，不属首期 | 出现真实多品牌隔离需求 |

---

## 9. 本文档的已知限制

1. **V7 未重跑 Dev E2E、未启动九服务联调、未执行 Doris IT**。四渠道合成验收引用各接入契约与美团手册，**本文件编写时未复现**。
2. **真实平台验签与真实 OpenAPI 尚未验证**（美团/淘宝/京东/富友一律 UNVERIFIED）。合成密钥 / PE-43 / Mock HTTP **不是**第三方平台验收。
3. **Gateway**：仅美团 DWS query v2 有 2026-12-29 Dev 证据；淘宝/京东/富友 Gateway UNVERIFIED。**不是**生产公网。
4. **PII 字段清单未复核**：G-6 引用 E2-01-VERIFY-10，属待核实。
5. **富友堂食语义 UNCONFIRMED**：候选头仅 `orderType=01`，**不是**已确认堂食模型。
6. **DWD 与 Dataset 发布当前手工触发**。Data Service **默认只读当前 Pointer**（通常对应一次 Worker 输出 / 最新发布版本）；历史须钉 `datasetVersionId`。
7. **本分支尚未合并 `main`**。不得把 feature 成果写成已在主干交付。
8. **2026-12-30 模块回归** Failures/Errors=0、80 Skip；Skip **不代表** Doris IT 通过。未连接生产。
9. **§7 优先级为历史建议，V7 未新增架构任务、未冻结**。

---

## 10. 与权威文档的关系

| 主题 | 权威文档 | 本文关系 |
|---|---|---|
| 总体架构、Control/Execution Plane | [01-overall-architecture.md](../architecture/01-overall-architecture.md) | 本文 §1.1 引用其定位，不重新定义 |
| 服务边界、数据所有权、通信准则 | [02-application-architecture.md](../architecture/02-application-architecture.md) | 本文 §2.1、§4 引用其边界，不新增边界 |
| 扩展点标准开发路径 | [business-extension-guide.md](business-extension-guide.md) | **本文 §4.2、§5 是其能力清单视角的补充**；开发操作步骤以该指南为准 |
| 事件契约与 Kafka 规范 | [04-event-contract-and-kafka.md](../architecture/04-event-contract-and-kafka.md)（ADR-0002 Proposed） | 本文只记录「已实现部分」，不改变契约 |
| 数据集发布协议 | [05](../architecture/05-data-write-and-publication.md) / [06](../architecture/06-dataset-publication-control-contract.md)（ADR-0005 Proposed） | 本文 §2.2 C-09 记录实现现状；**文档 Proposed 与实现已落地的差异已在 C-09 限制中标注** |
| 查询超时与分页语义 | [ADR-0007](../decisions/ADR-0007-query-execution-timeout-and-cancellation.md) / [ADR-0008](../decisions/ADR-0008-dataset-unique-key-and-stable-pagination-ordering.md)（均 Proposed） | 本文 §2.2 C-13 记录未完成项，不推进决策 |

**本文不冻结任何架构决策。** §3 的「最小实现方案」与 §7 的优先级均为**建议**，需经评审确认。

---

## 11. 变更记录

| 日期 | 版本 | 变更 | 依据 |
|---|---|---|---|
| 2026-12-28 | V1 | 初版。基于 HEAD `7f0f0cc` 建立四类清单，执行 1120 个单元测试取得 L2 证据 | §0.2 实测 + 代码核验 |
| 2026-12-28 | **V2** | **校准版**：① 纳入《美团订单业务闭环现状核验报告》为首要业务事实依据，保留「仓库无同名文件」事实，补充 9 条关键事实与 7 条差异标注；② 新增 `L4-限` / `报告依据` 证据等级与四条判级纪律，18 项能力全部重新判级（无一项可无保留标 L4）；③ 11 项缺口逐项五问复核（9 项确认 + 1 项拆分 + 2 项移出），新增平台/业务缺口判定表；④ 业务分类统一为「外卖=美团/京东/淘宝闪购、堂食=富友、团购=美团/抖音」，修正 V1 把富友错归外卖；⑤ 删除「每类业务约 30 个类」的无依据数字，改为实测口径 | 核验报告 + 41 号 POS 记录 + 代码实测 |
| 2026-12-28 | **V3** | **A 阶段三项修正**：**A1** §1.2 改为「存量业务迁移 / 新平台已承接业务 / 未来新增业务」三态分类，明确淘宝闪购·京东·富友是存量迁移而非新业务；**A2** §3 G-1 限定阻塞范围（新增逐业务影响表，确认旧系统无 ODS 层、存在绕过路径、优先级 P0→P1 条件触发），§3.2 汇总同步修正；**A3** 新增 §3.4 迁移证据纪律（四层验证 L-A..L-D + 禁止表述表） | 旧系统 R1–R6 调查 + 代码核验 |
| 2026-12-28 | **V4** | 对照 HEAD `9ce9834` 纠正过期结论：美团 441 五层 + 440/855/969/退款观察 ODS；淘宝仅 217；两来源共同验证平台骨架；G-2 暂不抽取；G-1/G-8/G-10/C-08/编排器/Scheduler 写清适用条件；富友为第三候选且暂停 ODS；京东暂缓；合成 e2e ≠ 真实验签 | 当前代码、`application-dev.yml`、接入契约、根 README |
| 2026-12-28 | **V5** | 对照 HEAD `e31f2d7` + 未提交 P5：纠正 Dataset=10、业务 Reader=12、业务 Verifier=10、路由=6（4 美团+1 淘宝+1 富友）；富友订单推送观察 ODS 已接入且 Dev E2E 完成（测试密钥，非真实验签；Pointer 分别发布查询）；不把本切片计为堂食标准化 | 工作区代码、`application-dev.yml`、[富友接入契约](../integration/fuiou-order-push-ingestion.md)、根 README |
| 2026-12-29 | **V6** | 对照 HEAD `bc05a33`：C-02 补 `FuiouOrderPushController` 与三来源 ACK；C-06/C-10 覆盖美团+淘宝+富友；C-08 汇总表改为 `@Component` 自动收集（去掉过期「平台 @Bean / 仍须改配置类」） | 当前代码、[业务扩展指南](business-extension-guide.md)、接入契约 |
| 2026-12-30 | **V7** | 对照 HEAD `c7eb18e`（`feature/developer-edition-example`，**未合入 `main`**）：四渠道 Developer Edition 现状（美团 441 五层+观察 ODS；淘宝 217/getOrder/退款查询+头明细 DWD；京东 newOrder/详情查询+头 DWD；富友观察 ODS+`orderType=01` 候选头）；记录 2026-12-30 模块回归 1828/80 Skip SUCCESS；纠正「京东未接入/暂缓」「淘宝仅 217」「富友无 DWD」「路由 6 条」；明确合成≠真实验签、候选头≠堂食模型、DWD/发布手工、Pointer 当前版本、Doris IT 未跑 | 当前代码、DDL、四渠道接入契约、美团验收手册、2026-12-30 模块测试 |
| 2026-12-30 | **V8** | 对照 HEAD `8aa7f14`：表白名单已参数化；`OdsRowReader` 列集下沉到 `OdsRowTableSource`（2 个显式 Source）；`platform-contracts-example` 66 类 / 21 业务数据集；data-service 21 业务 Reader + 2 POC + 1 公共；Writer 23 + 核验插件 23 `@Component`；`DATA_TRANSFORM` Handler 按接口收集、缺 Lookup 不注册；Lookup/ODS Source **仍**由 `DorisWorkerOutputConfiguration` 显式装配；DDL 24 张表。未把计划写成已实现 | 当前源码、`application-*.yml`、`deploy/dev/doris-poc-schema.sql` |
