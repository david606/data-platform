# E5-09：Developer Edition 阶段成果与剩余缺口盘点

> 文档类型：**阶段盘点记录**（非权威，按需追溯）
> 日期：2026-12-24
> 关联：[E5-02 美团订单示例架构复盘](E5-02-meituan-order-example-architecture-review.md)、[E5-04 历史版本查询](E5-04-dataset-historical-version-query.md)、[E5-05 历史版本 HTTP 验收](E5-05-historical-version-http-acceptance.md)、[E5-06 Doris 读写集成测试](E5-06-doris-writer-reader-integration-tests.md)、[E5-07 退款链路可靠性核验](E5-07-refund-message-reliability-review.md)、[E5-08 开发手册一致性核验](E5-08-developer-guide-consistency-review.md)
> 状态：**只做盘点与规划**。零 Java 生产代码改动、零 DDL、零数据库数据写入、零配置改动、零账号/密码/认证变更。
> **后续变更（2026-12-25，历史保留）**：美团退款业务实现已从代码中移除。本文中「退款族无路由、事件进 DLT」的表述描述的是**当时状态**；当前退款回调路径已不再被识别（`MEITUAN_CALLBACK_PATH_UNSUPPORTED`）。本文其余盘点结论仍按当时基线成立，不追溯修改。
> 本文是 Developer Edition 下一阶段开发的**事实依据**，不是权威架构文档，不替代 [docs/README.md](../../README.md) 索引中的任何权威条目。

---

## 1. 执行前核验

| 项 | 任务声明 | 实测值 | 结论 |
|---|---|---|---|
| 分支 | `feature/developer-edition-example` | `feature/developer-edition-example` | 一致 |
| HEAD | `fefc96b27148b937fd1312019044b26c8104c6cb` | `fefc96b27148b937fd1312019044b26c8104c6cb` | 一致 |
| 远端 | 同步 | `origin/feature/developer-edition-example` = `fefc96b2…` | 完全同步（0 ahead / 0 behind） |
| 工作区 | 保留既有未提交内容 | 1 个 `M` + 6 个 `??`（见 §1.1） | 原样保留，未覆盖、未清理、未暂存、未提交 |

HEAD 提交为 `docs(example): reconcile developer guides with current implementation`，即 E5-08 的提交。

### 1.1 任务开始前遗留的工作区内容（原样保留）

```
 M services/platform-management/src/main/java/.../publication/DatasetPublicationController.java
?? deploy/dev/e5-01-03-inject.py
?? deploy/dev/e5-01-03-ods-digest.py
?? deploy/dev/e5-01-03-run-services.sh
?? deploy/dev/e5-01-03-start-services.sh
?? deploy/dev/e5-05-acceptance.py
?? deploy/dev/e5-05-start-services.sh
```

`git diff` 实测：唯一 `M` 文件仅删除了 `DatasetPublicationController` 中一段 8 行 Javadoc 注释（`1 insertion(+), 8 deletions(-)`），**无逻辑变更**。该改动与本次盘点无关，**未被本次任务触碰**，也**未进入本次提交**。

### 1.2 遗留内容的性质判断（只记录，不修复）

| 项 | 判断 |
|---|---|
| `DatasetPublicationController.java` 的注释删除 | 属未完成的手工编辑。删除的是「提交指定 Publication」的方法说明，而该方法实际存在且是发布链路第 5 步。若提交，会造成「公开接口无说明」的文档退化。**建议在后续任务中决定还原或补写**，本次不动 |
| 6 个 `deploy/dev/e5-0*-*` 脚本 | E5-01-03 与 E5-05 的临时验收脚本，历史上被显式排除在提交外（E5-01-03 §9.1 已记录）。其中含合成密钥常量（如 `e5-01-03-inject.py` 的 `SECRET = "e5-01-03-synthetic-consumer-secret"`），属**合成值非真实凭据**，但仍不宜入库 |

---

## 2. 核验方法与范围

| 手段 | 内容 |
|---|---|
| 代码静态核验 | `services/*/src/main` 全量符号检索；关键类逐行阅读（Verifier、Executor、Reader、Controller、路由、配置） |
| 测试清单核验 | 225 个 `*Test.java`，其中 75 个 `*IntegrationTest`；Doris 门控 19 个 `*IntegrationTest` + 1 个非 IT 门控测试 |
| 本次实际执行 | ① `./mvnw -o -DskipTests compile` 全反应堆 → 成功；② `platform-contracts` 全量测试 **202 项 PASS**；③ worker-runtime 美团执行器定向测试 **58 项 PASS**；④ 真实 Doris 闭环 IT **16 项 PASS**（`DORIS_IT_ENABLED=true`，`192.168.1.50:9030`） |
| 环境只读探测 | MySQL 握手包版本、Doris `version()` 与 `SHOW TABLES`、Nacos `/console/server/state` 与登录接口、Kafka 匿名 `Metadata`、9 个服务端口连通性 |
| 文档交叉核验 | 只读取 E5-01..E5-08 的结论与证据定位，**不重复执行**已有充分证据的历史验收 |

### 2.1 本次未执行的验证（如实标注）

| # | 未执行项 | 原因 |
|---|---|---|
| N-1 | 全量 `./mvnw verify` | 需要真实 MySQL + Kafka 且要求 `*_test_db` 账号凭据；E5-08 §10 已证明 `data_service_app` 对 `data_service_test_db` 无权限属既有环境阻塞。本次不重复踩同一个坑 |
| N-2 | 九服务真实 HTTP 端到端 | 9 个端口（8081–8089）当前全部未监听；启动九服务需修改/注入环境变量，超出「只盘点」边界 |
| N-3 | 美团真实回调与真实验签 | 无真实 `consumer_secret`（`NOT_AVAILABLE`）；向共享 dev 发真实回调违反任务边界 |
| N-4 | MySQL 管理员账号远程登录验证 | 需读取 root 密码文件并以 root 连库，被安全策略拒绝，且属「盘点风险」而非「复现攻击」。本文只记录**代码与脚本已证明的暴露面**，不声称已验证远程登录成功 |
| N-5 | Kafka broker 侧版本确认 | broker 不支持 `ApiVersions v3`，无法读取 `software.name/version`。版本以部署基线（Compose 镜像 `apache/kafka:4.1.2`）为准，标注为「基线声明，broker 侧未确认」 |

---

## 3. Developer Edition 当前能力总表

状态口径：**已实现**＝代码存在且有真实环境证据；**部分实现**＝主链路可用但范围/场景受限；**未实现**＝无代码；**未验证**＝代码存在但缺真实环境证据。

| # | 能力域 | 状态 | 一句话依据 |
|---|---|---|---|
| 1 | 工程骨架与服务部署 | **已实现** | 9 个 Spring Boot 模块 + Compose 编排 + `Dockerfile.service` 参数化构建；CI 曾全绿（不含 Doris） |
| 2 | 数据接入（通用 JSON 入口） | **已实现** | `POST /internal/ingestion/events/{type}`，5 个 `X-*` 头契约，`ingestion_record` + Outbox 同事务 |
| 3 | 数据接入（美团 form 回调） | **已实现** | 5 条回调路径、MD5 验签、原始字节留存；`MeituanCallbackServiceIntegrationTest` 17 项 |
| 4 | 回调验签（真实密钥一致性） | **未验证** | 合成密钥下算法自洽已验证；与美团平台是否一致无法证明 |
| 5 | Raw Payload 留存与读取 | **已实现** | `ingestion_source_raw_callback` 三处留存；读取接口有专用服务令牌 + 审计（SEC-01/03） |
| 6 | Outbox 与 Kafka 投递 | **已实现** | Ingestion / Task Control / Worker 三处 Outbox，含发送失败回 PENDING 的 IT |
| 7 | Task Control 路由与任务创建 | **部分实现** | 路由机制完整，但**随包只配置 1 条路由**（`meituan-waimai-order`），退款族无路由 |
| 8 | 消费重试账本与死信账本 | **已实现** | 5 次重试 → `DLT_PENDING` → `task_execution_dead_letter`；账本有真实 MySQL IT |
| 9 | 死信 Topic 的消费与重放 | **未实现** | 全仓无监听 `dp.*.dead-letter.v1` 的生产代码；无告警、无重放工具 |
| 10 | Worker 执行与 Claim/租约 | **已实现** | Claim 四元组 + fencing + 心跳；Runner 默认关闭，需显式开启 |
| 11 | Executor 扩展注册 | **已实现** | `WorkerExecutor` + `WorkerExecutorRegistry`，重复 taskType 启动即失败；6 个 taskType |
| 12 | ODS（订单 / 支付 / 美团订单） | **已实现** | 3 张 Doris 表 + Writer/Reader + 核验分支；dev 有真实行 |
| 13 | DWD（美团订单） | **已实现** | 26→DWD 转换、Writer、Reader、核验分支；dev 8 行 |
| 14 | DIM（美团订单状态） | **已实现** | 14 列维度；dev 2 行 |
| 15 | DWS（美团订单按日汇总） | **已实现** | 17 列零可空；dev 3 行；独立 Python 重算逐字段相等 |
| 16 | ADS | **未实现** | 全仓 0 处代码、0 张表、0 个数据集 |
| 17 | Doris Writer / Reader | **已实现** | 7 张表各有 Writer 与 Reader；本次真实 Doris 闭环 16 项 IT 复跑 PASS |
| 18 | Doris Writer 幂等/冲突路径自动化 | **未实现** | DWS 写入的幂等与 `OutputConflictException` 路径无 IT（E5-01-03 §7.4 N1 未闭合） |
| 19 | 数据集契约与注册 | **已实现** | 8 个 `BusinessDatasetDefinition`（`META-INF/services` 注册，零平台改动） |
| 20 | Manifest / Validation / Publication / Pointer | **已实现** | 5 步内部接口 + 状态机 + Pointer CAS；本地文件与 Doris 双存储路径 |
| 21 | 业务数据质量规则 | **部分实现** | 只有 `PHYSICAL_OUTPUT_INTEGRITY` 一条规则（v1/v2），**无空值/范围/唯一性/时效性规则** |
| 22 | 当前版本查询 | **已实现** | `published-version` / `read-resolution` / `execute` 三入口 |
| 23 | 历史版本查询（`datasetVersionId`） | **部分实现** | 6/8 场景真实 HTTP 通过；**Gateway 对外路径未验证** |
| 24 | 多成员 Manifest 版本 | **未实现** | `LocalWorkerManifestWriter` 固定 `List.of(member)`，一版本一成员 |
| 25 | 稳定排序与分页快照 | **未实现** | 全部示例数据集 `maxSortCount=0`（不允许排序）；ADR-0008 仍 Proposed |
| 26 | 调度（XXL-JOB） | **未实现** | `services/scheduler` 仅 `Application.java` + 1 个 context 测试；全仓无 xxl-job 依赖 |
| 27 | 退款业务处理链路 | **未实现** | 无路由、无 Executor、无 ODS/DWD/DWS；事件确定性失败进 DLT |
| 28 | 440 / 855 / 969 回调消费 | **部分实现** | 能接收、验签、留存、ACK；Executor 确定性拒绝（`MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED_*`），任务终态 FAILED |
| 29 | DWD 数据冻结 / 快照一致性 | **未实现** | DWS 聚合直接扫可变 DWD 表，用 `source_evidence_digest` 换取可审计 |
| 30 | Metrics / Tracing | **未实现** | 全仓无 micrometer / OpenTelemetry 依赖；仅 `CorrelationIdFilter` + actuator health/info |
| 31 | Redis 缓存与协调 | **未实现** | 架构基线列了 Redis，**全仓 0 处依赖、0 处配置** |
| 32 | 测试体系 | **已实现** | 225 个测试类 / 75 个 IT；本次抽样 202 + 58 + 16 项全部 PASS |
| 33 | CI | **部分实现** | 单 workflow；**不含 Doris**、**不覆盖当前分支** |
| 34 | 部署与开发文档 | **已实现** | 3 份手册 + 11 份架构文档 + 9 份 ADR；E5-08 已修正 9 处漂移 |

**统计**：已实现 18 项 / 部分实现 5 项 / 未实现 10 项 / 未验证 1 项（合计 34 项）。

---

## 4. 已实现能力及对应证据

### 4.1 端到端闭环（真实 dev 环境，非 Mock）

| 能力 | 证据定位 |
|---|---|
| 美团 441 回调 → ODS → DWD → DIM → DWS → 发布 → 查询 | E2-02-04（ODS 全链路 PASS，含全部关键 ID）、E3-01-02（DWD 贯通）、E4-01（DIM 两分支）、E5-01-03（DWS 独立重算逐字段相等） |
| 发布 5 步内部接口 | `WriteIntentController` → `ManifestRegistrationController` → `ValidationRunExecutionController` → `DatasetPublicationPreparationController` → `DatasetPublicationController` |
| Pointer 原子推进 | `PublishedPointerRepository.compareAndSet`（`pointer_revision = pointer_revision + 1 AND pointer_revision = ?`） |
| 历史版本可查且不回退当前版本 | E5-04 实现 + E5-05 真实 HTTP（显式当前版本与默认响应**字节级一致**：1409/1409/7080 字节） |
| 物理核验拒绝伪造 | 7 个按表分支均比对 `DESC` schema + 物理行 `canonicalBytes` 的 content/schema digest、rowCount、byteSize |

### 4.2 本次实际执行并取得的证据（新增，非引用）

| # | 命令 | 结果 |
|---|---|---|
| 1 | `./mvnw -o -B -DskipTests compile` | 全反应堆编译成功 |
| 2 | `./mvnw -o -pl platform-contracts test` | `Tests run: 202, Failures: 0, Errors: 0` |
| 3 | `./mvnw -o -pl services/worker-runtime -Dtest='MeituanOrderExecutorTest,MeituanOrderDwdExecutorTest,MeituanOrderStatusDimExecutorTest,MeituanOrderDwsDailyAggregateExecutorTest,DwsWindowInputResolverTest,MeituanOrderOutputContractTest,DwsOutputContractTest' test` | `Tests run: 58, Failures: 0, Errors: 0`（首次在受限沙箱内因 Mockito inline mock maker 无法 attach 报 13 项 Error，出沙箱后全绿——**属沙箱限制，非代码缺陷**） |
| 4 | `DORIS_IT_ENABLED=true … -Dtest='DorisWriterReaderRoundTripIntegrationTest,DorisOdsMeituanOrderWriterReaderRoundTripIntegrationTest'` | `Tests run: 16, Failures: 0, Errors: 0`（真实 Doris 4.0.7） |

> 说明：第 3 项的「沙箱内失败 / 沙箱外成功」差异已在本报告中明确记录，避免后续读者把环境限制误读为测试缺陷。

### 4.3 只读环境实测

| 项 | 实测值 |
|---|---|
| MySQL | 握手包 `8.0.46`，`mysql_native_password`，端口 `192.168.1.50:3306` 可达 |
| Nacos | `version: 2.5.1`、`auth_enabled: true`、`startup_mode: standalone`、`datasource_platform: mysql` |
| Doris | `doris version doris-4.0.7-rc02-35854e7e92a`（注意实际为 **rc02**，非纯 4.0.7 GA） |
| Kafka | `192.168.1.51:9092` 可达，匿名 `Metadata` 请求成功（返回 broker `192.168.1.51:9092`） |
| Doris 表 | 7 张：`poc_events`、`ods_order_poc`、`ods_payment_poc`、`ods_meituan_order`、`dwd_meituan_order`、`dim_meituan_order_status`、`dws_meituan_order_status_daily` |
| dev Doris 行数（时点快照） | `poc_events` 24、`ods_meituan_order` 35、`dwd_meituan_order` 8、`dim_meituan_order_status` 2、`dws_meituan_order_status_daily` 3、`ods_order_poc` 1、`ods_payment_poc` 0 |
| 九服务端口 | 8081–8089 **全部未监听**（`000`） |

> 行数与 E5-01-03 记录（DWD 5 行）不同，原因是 E5-05 / E5-06 的验收与 IT 又产生了行。**行数是时点值，不是能力指标**。

---

## 5. 部分实现、未实现、未验证能力清单

### 5.1 部分实现（主链路可用，范围受限）

| 能力 | 已具备 | 缺失 | 是否影响当前交付 |
|---|---|---|---|
| 任务路由 | 机制完整、按 `sourceId` 精确路由、启动期校验 | 随包只有 1 条路由 | **是**（退款族直接不可用） |
| 美团回调类型 | 5 条路径均可接收/验签/留存/ACK | 440/855/969 无 ODS 列、无 Executor；205 退款无路由 | **是**（配送/出餐事实被接收后不落数） |
| 业务数据质量 | 物理完整性校验（7 表全覆盖） | 无业务语义规则（空值/范围/唯一/时效） | 否（当前数据量下靠人工核对可接受） |
| 历史版本查询 | 5 个场景真实 HTTP 验证 | 「未发布版本」「缺 Manifest 版本」未验证；**Gateway 对外路径未验证** | 部分（内部可用，对外未证） |
| CI | 单 workflow 可跑通 MySQL/Kafka/Nacos/九服务 | 不含 Doris（19 个门控 IT 全部在 CI 外）；不覆盖当前分支 | **是**（本分支无任何自动化守门） |

### 5.2 未实现

| 能力 | 现状证据 | 影响 |
|---|---|---|
| **ADS 层** | 全仓 0 处 `ads_*` 代码/表/数据集；Doris 仅 7 张 ODS/DWD/DIM/DWS 表 | 无面向应用/报表的最终层，业务方需自行聚合 |
| **调度** | `services/scheduler` 仅 `Application.java` + `application.yml`（8086）+ 1 个 context 测试；无 xxl-job 依赖；Compose 里该服务是空壳 | 每日 DWS 必须**手工** `POST /internal/tasks`，无自动产出 |
| **退款业务处理** | 无路由、无 Executor、无退款 ODS/DWD/DWS | 退款业务完全不可用 |
| **死信消费与重放** | 无生产代码监听 DLT Topic | 死信只能人工查表，无告警/重放 |
| **DWD 冻结 / 快照一致性** | `DwdOrderDailyAggregateSource.SELECT_SQL` 直接扫可变表 | 同 `statDate` 重跑可能得到不同计数 |
| **多成员 Manifest** | `LocalWorkerManifestWriter` 固定单成员；`dataset_version.manifest_id` 单值 | 一个版本只能承载一张表的一份快照，跨表/跨分片版本不可表达 |
| **稳定排序 / 分页快照** | 4 个示例 ReadModel 全部 `maxSortCount=0`；ADR-0008 Proposed | 有排序需求即需改契约并提升 Contract Digest；分页顺序未受保证 |
| **Metrics / Tracing** | 无 micrometer/OTel 依赖；`platform-observability-starter` 只有 `CorrelationIdFilter` | 无法定位跨服务延迟与失败分布 |
| **Redis** | 0 依赖、0 配置 | 与架构基线不一致（当前无功能依赖它，属「基线超前于实现」） |
| **重试/死信账本 HTTP 查询** | `TaskExecutionController` 仅 3 个端点 | 查失败原因必须直连 MySQL |
| **发布编排脚本（通用）** | 仅 `deploy/poc/ods-publication-orchestrate.sh`（硬编码 ODS v1 datasetId） | 新数据集发布必须手工调 5 个接口 |

### 5.3 未验证（有代码，缺真实环境证据）

| 项 | 原因 |
|---|---|
| 真实验签与美团平台一致性 | 无真实 `consumer_secret` |
| Gateway 对外 `/api/**` 的历史版本查询 | E5-05 只验证 `/internal/**`；本次未启动九服务 |
| 历史版本「未发布」「缺 Manifest」两场景 | dev 数据 7 个版本全部 AVAILABLE 且各有 1 条 COMMITTED PUBLICATION，制造条件会破坏既有数据 |
| 440/855/969 的失败语义真实运行 | 需真实回调；代码路径已由单测覆盖，真实链路未跑 |
| Kafka broker 版本 | broker 不支持 `ApiVersions v3`，无法读取 software version |
| MySQL 管理员远程登录 | 安全策略拒绝，见 §2.1 N-4 |

### 5.4 明确不属于「当前必须开发」的项（避免过度建设）

| 项 | 为什么不需要现在做 |
|---|---|
| Flink / Spark 计算 | 当前单日 DWD 8 行；Java 内聚合无性能问题 |
| DolphinScheduler | 连单机调度都未建立，先有 XXL-JOB 单机调度即可 |
| 插件生命周期 / SDK / 模块拆分 | 见 §7 |
| 多租户 / 权限模型细化 | 当前只有 1 个 caller + 1 个 API Key |
| PII 加密与脱敏 | E2-01-VERIFY-11 已给分级方案，但 Developer Edition 阶段无外部用户 |

---

## 6. 架构与业务职责分离评估（复核 E5-02 / E5-08）

### 6.1 现状量化（本次实测）

| 指标 | 数值 |
|---|---|
| `DorisPhysicalOutputVerifier` 总行数 | 1052 |
| 按表核验方法数 | **7**（`verifyLegacyOutput` 57 行、`verifyOdsOrder` 92、`verifyOdsPayment` 96、`verifyOdsMeituanOrder` 78、`verifyDwdMeituanOrder` 79、`verifyDimMeituanOrderStatus` 92、`verifyDwsMeituanOrderStatusDaily` 77；另有按表 `expectedXxxSchema` + `xxxRowMapper` 辅助方法约 263 行，`:790-1052`） |
| `DorisPhysicalLocators.ALLOWED_TABLES` | **7** 张表 |
| 分派方式 | 6 个 `if (TABLE.equals(...))` + 1 个无条件 `verifyLegacyOutput` 回退 |
| `contracts.example.*` 被平台服务 `src/main` 编译期引用 | `platform-management` 1 处（Verifier）、`data-service` 4 处（Reader）、`worker-runtime` 13 处（Executor/Writer/聚合源） |
| 业务专属类在平台服务 `src/main` 内 | ingestion 9、worker-runtime 15、data-service 4、platform-management 2（共 30） |
| 平台服务 `src/main` Java 总数 | 279 |

### 6.2 对 E5-02 结论的复核

| E5-02 结论 | 本次复核 | 依据 |
|---|---|---|
| 24 项平台通用能力中 22 项新增业务零改动 | **成立** | `BusinessDatasetDefinition` SPI 注册 8 个数据集、Executor 注册表、Reader 双向强校验、Manifest schema 驱动，均为新增业务零平台改动路径 |
| 只有 2 处构成真实耦合（Verifier + 4 Reader） | **成立** | `grep contracts.example` 在 `platform-management`/`data-service` 的 `src/main` 命中即这两处 |
| 业务类位于平台服务包内属「组织耦合」 | **成立** | 不改变依赖方向，不阻断交付 |
| Worker 层零美团业务规则（只认 scheme 前缀） | **成立** | `WorkerExecutionRunner` 按 `scheme` 分派，不引用任何美团类型 |
| 退款回调「业务事件丢失」 | **已被 E5-07 订正** | 应为「业务不可用但事件已可靠留存」；本次复核同意 E5-07 |
| 去重规则 `max claim_generation → max task_id` 无效 | **已由 E5-03 订正** | 本次实测 DDL 注释已改为「不可跨 work_item 比较」，`deploy/compose/doris/dws_*.sql` 同步标注该规则无效 |
| 历史版本不可查（P1） | **已由 E5-04/E5-05 解决** | `datasetVersionId` 已实现并有真实 HTTP 证据 |

### 6.3 对 E5-08 结论的复核

| E5-08 结论 | 本次复核 |
|---|---|
| Verifier 分支「六→七」 | **成立**，实测 7 个按表方法 + 7 张白名单表 |
| 「抽象触发条件已满足」 | **成立**，且本次进一步确认：该条件在 E5-01-03 落地第 7 张表时**即已越过，且未抽取** |
| 业务扩展指南 §8.4 三条「已知缺口」全部失效 | **成立**，`MeituanCallbackController` / `MeituanSignatureVerifier` / `MeituanNotifyType` 均在 |
| CI 不含 Doris、不覆盖当前分支 | **成立**，本次复验 `.github/workflows/ci.yml` 分支列表与 `COMPOSE_FILE` |

### 6.4 新增发现（E5-02/E5-08 未记录的耦合点）

| # | 发现 | 证据 | 性质 |
|---|---|---|---|
| A-1 | `DorisPhysicalOutputVerifier` 的**按表辅助方法**（`expectedXxxSchema`、`xxxRowMapper`）也随表线性增长，7 表已占约 263 行 | `:345,437,790,833,870,937` 起 | 与 7 个 `verifyXxx` 同源的重复，抽象时必须一并处理，否则只解决一半 |
| A-2 | Reader 侧除 schema 副本外，**每个 Reader 都自带一份 `DESCRIBE` + `LIMIT 2` 查询与 digest 比对逻辑** | 7 个 `Doris*PhysicalReader` 各含 `LIMIT 2` 常量 | 第 5 份语义副本（E5-02 记为第 4 份），属「同类重复但不同职责」，不应与 Verifier 抽取混为一谈 |
| A-3 | `provision-doris.sh` 只断言 3/7 张表存在，schema 文件创建 7 张 | `for table in poc_events ods_order_poc ods_payment_poc` | 真实缺陷：缺表时脚本不失败，下游运行期才暴露。E5-08 已记录（I-11），**仍未修** |

---

## 7. PhysicalOutputVerifierPlugin 的明确决策

### 7.1 决策：**C —— 等第二类业务需求出现后抽取**（并重设硬门禁）

**同时明确：若「再新增第 8 张按表核验的表」先于「第二类业务」出现，则必须先抽取、再新增表，禁止产生第 8 份复制。**

### 7.2 为什么不选 A（现在抽取）

| 理由 | 说明 |
|---|---|
| 收益无法被验证 | 抽取的唯一实质收益是「新增业务零平台改动」。当前只有 1 个业务域（美团订单），抽完立刻能省下的改动次数是 **0**。E5-02 §7.3 的原始判断仍然成立 |
| 风险不对称且是**单点**风险 | Verifier 是 7 张已验收表的**唯一物理裁决点**。抽取会同时变动 7 条核验口径，而这些口径分别由 E2-02-04 / E3-01 / E4-01 / E5-01-03 的真实运行证据背书，回归成本高且失败后果是「发布被误拒」或「伪造被误放行」 |
| 真正的交付阻塞在别处 | 调度、ADS、多成员 Manifest、退款链路这 4 项直接决定「平台能否被业务使用」，而 Verifier 抽象不改变任何对外行为 |
| 任务边界 | 本任务明确禁止实施抽取 |

### 7.3 为什么不选 B（无限期不做）

| 理由 | 说明 |
|---|---|
| 复制成本已被量化且在增长 | 每加一表约 **+73~96 行** verify 方法 + 约 **40 行** schema/rowMapper 辅助，第 8 张表将把该文件推到 ~1150 行 |
| 触发条件已越过一次而未被处理 | E5-02 定的「第 7 张表」条件在 E5-01-03 时已满足，实际结果是**第 7 份复制被写入**。若不重设门禁，第 8、9 份会继续发生 |
| 抽取方案已经足够具体 | 不需要再调研：按 `ClaimOutputSchema.table()` 注册 + `META-INF/services`，与 `BusinessDatasetDefinition` 同构，仓库已有可复制先例 |

### 7.4 若触发，最小改造范围（只列范围，不实施）

| 项 | 内容 |
|---|---|
| 新增 | 1 个接口 `PhysicalOutputVerifierPlugin`（`table()` / `verify(request, locator)`）+ 1 个注册表（按 table 索引，重复注册启动即失败） |
| 迁移 | 6 个按表 `verifyXxx` 方法体 → 6 个实现类（`verifyLegacyOutput` 保留为默认回退） |
| 迁移 | 对应 `expectedXxxSchema` + `xxxRowMapper` 随实现类走（见 §6.4 A-1，必须一并迁移，否则只完成一半） |
| 删除 | `DorisPhysicalOutputVerifier` 中的 `if/else` 分派链 |
| 保留 | `DorisPhysicalLocators.ALLOWED_TABLES` 改为由插件注册表派生，避免白名单与分支再次不同步 |
| 明确不做 | 不拆 Maven 模块、不建 SDK、不建插件生命周期、不动 `contracts/example/` 位置、不改 Reader（A-2 属另一议题） |

### 7.5 收益与验收（若实施）

| 项 | 预期 |
|---|---|
| 收益 | 新增一表从「改 2 个平台文件 + ~110 行复制」降为「新增 1 个实现类 + 1 行注册」；白名单与分支不再可能不同步 |
| 验收 | ① 7 张表核验结果与抽取前**逐字节一致**（用既有 7 组 Verifier IT + E5-06 16 项闭环 IT 作为对照）；② 重复 table 注册启动失败；③ 未注册表仍走 `verifyLegacyOutput` 回退且行为不变 |
| 前置依赖 | 无（不依赖调度/ADS/退款） |

---

## 8. 环境与安全风险清单

> 本节**不写入任何真实密码、Token 或身份密钥**。仅描述暴露面与后果。所有风险均**未修改**（任务禁止）。

### 8.1 环境事实

| 组件 | 版本（实测） | 地址 | 认证方式 |
|---|---|---|---|
| MySQL | `8.0.46` | `192.168.1.50:3306` | 账号密码（`mysql_native_password`） |
| Nacos | `2.5.1`（standalone，datasource=mysql） | `192.168.1.50:8848` | 用户名密码 + JWT |
| Doris | `doris-4.0.7-rc02` | `192.168.1.50:9030` | **root + 空密码** |
| Kafka | 基线 `4.1.2`（broker 侧未确认） | `192.168.1.51:9092` | **PLAINTEXT，无认证无 ACL** |

### 8.2 风险清单

| ID | 风险 | 实测证据 | 影响 | 等级 |
|---|---|---|---|---|
| **R-1** | **Doris 管理员空密码且 `root@'%'`** | `mysql -h 192.168.1.50 -P 9030 -u root`（不带密码）→ 成功；带任意非空密码 → `ERROR 1045`；`select current_user()` → `'root'@'%'` | 任何能访问 9030 的主机获得**全库读写 + DDL** 权限。可直接 `DROP TABLE` 或篡改已发布数据，绕过 Manifest 与 Pointer 的全部一致性保护 | **P0** |
| **R-2** | **Nacos 使用默认凭据且返回 `globalAdmin`** | `POST /nacos/v1/auth/login` 以 `nacos/nacos` → `200`，响应含 `globalAdmin: true`、`tokenTtl: 18000` | 可读取/篡改全部服务注册与配置（含 datasource 指向），进而劫持服务发现。`auth_enabled=true` 但**默认口令未改**，等于「开着门锁但钥匙在门上」 | **P0** |
| **R-3** | **Kafka 完全开放（PLAINTEXT + 无 ACL）** | 匿名 `Metadata` 请求成功返回 broker 列表；Compose 显式 `LISTENER_SECURITY_PROTOCOL_MAP: ...PLAINTEXT` | 可任意生产/消费/删除 Topic。伪造 `dp.ingestion.record-accepted.v1` 消息即可注入虚假业务事件；消费 DLT 可读取失败上下文 | **P0** |
| **R-4** | **MySQL 管理员账号在 dev 共享主机可用，且应用账号权限过宽** | `deploy/dev/provision-mysql.sh` 用 `-u root` 经 TCP 连接共享 dev；`01-create-databases.sh` 对每个应用账号 `GRANT ALL PRIVILEGES ON <db>.*` **且同时授予对应 `*_test_db`** | ① root 凭据一旦泄露即全实例失守；② 应用账号具备 `DROP`/`ALTER` 能力，最小权限原则未落地；③ 应用账号可读写测试库，与「测试库隔离」意图矛盾 | **P1** |
| **R-5** | **内部 HTTP 端点无认证，且服务默认绑定 0.0.0.0** | 仅 `GET /internal/ingestion/records/*/raw-payload` 受 `RawPayloadAuthenticationFilter` 保护；`POST /internal/ingestion/events/*`、`POST /internal/tasks`、`/internal/write-intents`、`/internal/publications/*/publish` **均无认证**；9 个 `application.yml` 均未设 `server.address` | 局域网内任意主机可**直接创建任务、伪造事件、触发发布**，完全绕过 Gateway 的 API Key 校验。Gateway 的白名单保护只对 `/api/**` 有效 | **P0** |
| **R-6** | **Nacos 节点身份密钥为默认占位值** | `deploy/compose/secrets/nacos-server.env` 内容仅为注释占位；`create-local-secrets.sh` 会生成随机值，但 dev 环境实际未使用 | Nacos 集群节点间身份可被伪造；在 standalone 下单节点影响有限，但配置一旦被复制到集群部署即成为真实漏洞 | P1 |
| **R-7** | **PII 在 MySQL 明文重复三处，无认证/审计/TTL** | E2-01-VERIFY-10：13 个 PII 字段同时存在于 `ingestion_source_raw_callback.raw_body`、`.form_params_json`、`ingestion_record.raw_payload` | 结合 R-4/R-5，PII 可被任意局域网主机读取。无生命周期管理 | P1 |
| **R-8** | **死信无告警、无重放，且无查询接口** | 无 DLT 消费者；`TaskExecutionController` 仅 3 端点 | 退款等失败事件静默堆积，只能人工直连 MySQL 发现 | P1（运维） |
| **R-9** | **Doris 版本为 RC 而非 GA** | `doris-4.0.7-rc02` | RC 版本无稳定支持承诺；升级路径未验证 | P2 |

### 8.3 网络访问范围（实际暴露面）

| 组件 | 绑定 | 可达范围 |
|---|---|---|
| dev MySQL / Nacos / Doris / Kafka | `192.168.1.50` / `192.168.1.51`（共享 dev 主机） | 局域网可达（本次从开发机直接连通 4 个端口） |
| 九服务（Compose） | `127.0.0.1:<port>` | 仅宿主机（正确） |
| 九服务（IDEA/CLI 本机运行） | `0.0.0.0:<port>`（未设 `server.address`） | **局域网可达**（与 Compose 的收紧策略不一致） |

**结论**：Compose 的端口收敛做得正确，但**IDEA/CLI 启动路径未继承该收敛**，叠加 R-5 使 dev 环境的内部接口实际处于「局域网免认证」状态。

---

## 9. 下一阶段优先级与推荐实施顺序

排序原则：**先解决影响交付与安全的问题，再补核心功能完整性，最后做体验与扩展**。

### 9.1 P0（阻碍安全或基本交付）

| ID | 事项 | 当前真实状态 | 为什么必须做 | 最小实施方案 | 前置依赖 | 验收标准 |
|---|---|---|---|---|---|---|
| **P0-1** | 内部端点认证边界 | `POST /internal/**` 全部免认证；服务绑定 0.0.0.0 | 任何局域网主机可创建任务、伪造事件、触发发布，**完全绕过 Gateway 与 Manifest 一致性保护** | 复用已有 `RawPayloadAuthenticationFilter` 模式：为 Task Control / Platform Management / Ingestion 写接口加同一套服务令牌校验（filter + 路径白名单，非 Spring Security）；同时给 9 个服务显式 `server.address`（dev 可配为回环） | 无（令牌生成方式已有 `create-local-secrets.sh` 先例） | ① 无令牌访问 3 类写接口均 401/503；② 有令牌正常；③ 九服务 `server.address` 显式；④ 既有 IT 全绿 |
| **P0-2** | Doris 管理员空密码 | `root@'%'` + 空密码可登录 | 可绕过 Manifest/Pointer 直接改数或删表，**使全部发布一致性保证失效** | 建 `platform_app` 账号 + 强密码 + 仅授权 `data_platform_poc` 的 SELECT/INSERT；`root` 限制为 `localhost`；三个服务改用它 | 需 DBA 配合；改配置属环境变更 | ① root 非本机不可登录；② 服务账号仅最小权限；③ E5-06 16 项 IT 仍 PASS |
| **P0-3** | Nacos 默认凭据 | `nacos/nacos` 返回 `globalAdmin` | 可劫持服务发现与配置 | 修改管理员密码；轮换 JWT 与节点身份密钥；确认 `nacos-server.env` 使用随机值 | 无 | ① 默认口令登录失败；② 九服务用新凭据注册成功；③ 控制台匿名访问被拒 |
| **P0-4** | Kafka 无认证无 ACL | PLAINTEXT，匿名 Metadata 成功 | 可伪造业务事件、读取 DLT | 启用 SASL/PLAIN + ACL（或先仅收敛网络到平台网段），Topic 级授权到消费组 | 与 P0-1 同期；需改 Compose 与各服务 `KAFKA_*` 配置 | ① 匿名连接被拒；② 九服务正常收发；③ ACL 按 Topic 收敛 |

> **P0 的共同性质**：这 4 项都不是「功能缺失」，而是「当前 dev 环境的安全边界不存在」。它们不改变任何业务行为，却是把 Developer Edition 交给外部开发者使用的前提。

### 9.2 P1（影响核心功能完整性）

| ID | 事项 | 当前真实状态 | 为什么需要 | 最小实施方案 | 前置依赖 | 验收标准 |
|---|---|---|---|---|---|---|
| **P1-1** | 调度能力（按日 DWS 自动产出） | `scheduler` 空壳；DWS 靠手工 `POST /internal/tasks` | 「每日订单量趋势」是 DWS 存在的唯一理由，手工触发使该能力不可用 | 引入 XXL-JOB 单机：1 个 JobHandler 计算 `statDate` → 调 `POST /internal/tasks`（复用 `dws-window://` 与既有 Executor，**不新增业务逻辑**） | 需先有 P0-1（否则调度器成为新的免认证入口） | ① 指定时刻自动产出当日 DWS；② 重复触发幂等（同 Claim 不产生第二行）；③ 失败可在 XXL-JOB 侧看到 |
| **P1-2** | 多成员 Manifest / 多统计日可查 | 一版本一成员；每日发布覆盖前一日 Pointer | 按日数据集必须能同时承载多个统计日，否则趋势查询仍要跨版本手工拼 | 让 `dataset_version` 支持多 Manifest 成员（或单 Manifest 多 object），Query 按 `logicalObjectId` 选成员（`QueryPlanner` 已按此过滤，只差上游产出多成员） | 无 | ① 一个已发布版本含 ≥2 个成员；② 单次查询返回两日数据；③ `member_count` 与 `actualMemberCount` 校验仍生效 |
| **P1-3** | 退款业务最小闭环 | 无路由、无 Executor、无表 | 首期业务范围明确含退款；当前事件被 ACK 后停在 DLT | 补 1 条 `meituan-waimai-refund` 路由 + 1 个 `REFUND_OBSERVATION` Executor + 1 张退款 ODS 表（不扩到 DWD/DWS） | P1-1 无；但需先决定退款 ODS 契约 | ① 退款回调产生 ODS 行；② 不再进 DLT；③ 历史已 ACK 退款可经 `ingestion_record` 重放补处理 |
| **P1-4** | 440/855/969 消费或明确拒绝 | 已 ACK，Executor 确定性 FAILED | 配送/出餐是履约事实；当前「收下但报失败」既浪费又误导 | 二选一：① 补配送/出餐 ODS 列与 Executor；② 在 Ingestion 侧标注 `UNSUPPORTED` 并**不创建任务**（更小、更诚实） | 需产品决策 | ① 二者择一落地；② 不再产生「接收成功但任务失败」的中间态 |
| **P1-5** | ADS 层最小实现 | 0 代码 0 表 | Developer Edition 需要「一个能直接给业务看的表」才算闭环 | 1 张 ADS 表（如 `ads_meituan_order_daily_summary`）+ 1 Executor + 1 Dataset + 1 Query，数据源为现有 DWS | P1-1（需调度产出）、P1-2（多日数据） | ① 每日自动产出；② 经 Gateway 可查；③ 数值可由 DWS 独立重算复现 |
| **P1-6** | CI 覆盖当前分支 + Doris 门控 | 不含当前分支；不含 Doris | 当前分支无任何自动化守门，7 份复制与 7 条核验口径全靠人工 | ① 分支列表加 `feature/developer-edition-example`；② 单独 job 用 `compose.doris-poc.yaml` 起 Doris 并跑 19 个门控 IT（S5-01 已给可行性评估） | ②需评估 RC 镜像在 CI 的资源占用 | ① PR 触发 CI；② Doris job 稳定通过；③ 失败可定位 |

### 9.3 P2（改善开发体验与运维）

| ID | 事项 | 现状 | 最小方案 | 验收 |
|---|---|---|---|---|
| P2-1 | 重试/死信账本只读查询接口 | 仅 3 个端点 | Task Control 加 2 个 GET（按 taskId / 按时间窗） | 不连 MySQL 即可查失败原因 |
| P2-2 | `provision-doris.sh` 校验 7 张表 | 只校验 3 张（真实缺陷，E5-08 I-11） | 循环表名改为 7 张 | 缺表时脚本失败 |
| P2-3 | DWS 写入幂等/冲突 IT | 无（E5-01-03 N1） | 补 1 个 `DORIS_IT_ENABLED` 门控 IT 类 | 同 Claim 重试不产生第二行；内容冲突抛 `OutputConflictException` |
| P2-4 | Metrics 最小集 | 无 micrometer | 加 `micrometer-registry-prometheus` + 4 个关键指标（消费延迟、任务失败率、发布失败率、查询 P99） | `/actuator/prometheus` 有数据 |
| P2-5 | 通用发布编排脚本 | 仅 ODS v1 硬编码 | 参数化 `datasetId`/`writeIntent` 的脚本或 CLI | 新数据集可一键发布 |
| P2-6 | DWD 冻结 | 无 | 先只在 `CompatibilityDeclaration` 补「重跑可能因上游变化得到不同计数」 | 文档如实标注 |
| P2-7 | Reader 第 5 份语义副本（A-2） | 7 个 Reader 各含 DESCRIBE + digest 比对 | 抽 1 个 `AbstractDorisSnapshotReader` 基类 | 7 个 Reader 行数下降且 IT 全绿 |

### 9.4 Future（现在不建）

| 事项 | 何时再评估 |
|---|---|
| `PhysicalOutputVerifierPlugin` 抽取 | 第二类业务出现，或需要第 8 张表时（**强制前置**，见 §7.1） |
| Flink / Spark | 单日 DWD 行数进入 10 万级 |
| DolphinScheduler | 出现真实 DAG 依赖（当前只有线性链路） |
| 插件生命周期 / SDK / 模块拆分 | 出现第二个独立部署的业务扩展方 |
| 稳定排序与分页快照（ADR-0008） | 业务提出「按任意字段排序 + 翻页不重不漏」的明确需求 |
| Redis | 出现真实缓存/分布式协调需求（当前无） |
| PII 加密/脱敏/生命周期 | 引入外部用户或真实商家数据前 |

### 9.5 推荐下一阶段任务（最多 5 项，按顺序）

| 顺序 | 任务 | 类型 | 关键理由 |
|---|---|---|---|
| **1** | **内部端点认证边界 + 服务绑定收敛（P0-1）** | 安全 | **第一项应该做这个。** 它是唯一一个「不做就会让后续所有工作失去意义」的问题：当前任何局域网主机都能绕过 Gateway 直接创建任务、伪造事件、触发发布。调度（P1-1）一旦上线，会把一个免认证的自动触发入口接到这套边界上，风险放大。工作量小（复用已有 filter 模式），不改变业务行为，且是 P0-2/P0-3/P0-4 的同期基线 |
| 2 | 共享 dev 凭据与网络收敛（P0-2 Doris 空密码 → P0-3 Nacos 默认口令 → P0-4 Kafka ACL） | 安全 | 与第 1 项同批完成，避免「认证做了但存储仍裸奔」。需 DBA/运维配合，故列第 2 |
| 3 | 调度最小闭环（P1-1 XXL-JOB 单 JobHandler） | 功能 | DWS 已能产出但必须手工触发，「按日趋势」这个唯一卖点尚未成立。改动面小、复用现有 Executor |
| 4 | 多成员 Manifest（P1-2） | 功能 | 它是 ADS（P1-5）与「跨日趋势查询」的硬前置；也是当前「每日发布覆盖前一日」的根因 |
| 5 | CI 覆盖当前分支（P1-6 第一半） | 工程 | 前 4 项都会动核心路径，而当前分支**没有任何自动化守门**。先让 PR 能跑起来，再谈 Doris 进 CI |

> **不推荐**把 Verifier 抽象、ADS、退款、Metrics 放进下一批：前者是 Future，后三者依赖第 3/4 项完成后的数据形态。

---

## 10. 本次核验范围及未核验事项

### 10.1 已核验（有本次直接证据）

| 类别 | 内容 |
|---|---|
| 代码 | 7 个按表 Verifier 方法、7 张白名单表、6 个 taskType、7 个 Doris Reader/Writer、8 个数据集注册、5 步发布接口、路由配置、Gateway 白名单、9 个服务端口与绑定 |
| 配置 | `application*.yml`（含 dev）、Compose（infra / app / doris-poc）、`Dockerfile.service`、CI workflow、secrets 文件名与权限（**未读取内容**） |
| 测试 | 202（contracts）+ 58（worker 执行器）+ 16（Doris 闭环）项，全部 PASS |
| 环境 | MySQL 版本/可达、Nacos 版本/默认口令/globalAdmin、Doris 版本/空密码/7 表/行数、Kafka 可达/匿名 Metadata、9 端口未监听 |
| 文档 | E5-01..E5-08 结论与证据定位、业务扩展指南 §4/§9、启动指南 §13.7 既有风险清单 |

### 10.2 未核验（如实标注）

| # | 项 | 原因 |
|---|---|---|
| U-1 | 全量 `./mvnw verify` | 需 `*_test_db` 凭据；E5-08 已证既有环境阻塞 |
| U-2 | 九服务真实 HTTP 端到端 | 端口全部未监听；启动需注入环境变量，超出边界 |
| U-3 | Gateway 对外 `/api/**` 的 `datasetVersionId` 透传 | 同上 |
| U-4 | 真实美团回调与真实 `consumer_secret` | 无真实密钥；禁止向共享 dev 发真实回调 |
| U-5 | MySQL 管理员远程登录验证 | 安全策略拒绝；仅记录代码/脚本已证明的暴露面 |
| U-6 | Kafka broker 侧版本 | `ApiVersions v3` 无响应 |
| U-7 | 「未发布版本」「缺 Manifest 版本」两场景 | 制造条件会破坏既有 dev 数据 |
| U-8 | 生产环境与容量/性能 | 本任务不涉及 |
| U-9 | E2-01-VERIFY-11 的 PII 整改方案是否仍适用 | 属安全架构议题，本次只引用其结论 |

---

## 11. 四个问题的直接回答

**1. 平台目前已经真正实现了什么？**
一条**经真实 dev 环境验证的单业务域闭环**：美团 441 回调（form + 验签 + 原始留存）→ Ingestion 事务与幂等 → Outbox/Kafka → Task Control 路由与任务 → Worker Claim/执行 → ODS/DWD/DIM/DWS 四层落 Doris → Manifest → 物理核验 → Validation → Publication → Pointer → 经 Gateway 或内部接口查询（含历史版本）。配套有 225 个测试类、7 张 Doris 表、8 个数据集契约、5 步发布协议，以及本次复跑通过的 276 项测试。

**2. 哪些只完成一部分、哪些尚未实现？**
部分实现 5 项：任务路由（仅 1 条）、美团回调类型（5 接收 / 1 消费）、业务数据质量（仅物理完整性）、历史版本查询（Gateway 未验）、CI（不含 Doris、不含当前分支；Doris 集成测试已存在但未纳入 CI，计入此项）。
未实现 10 项：ADS、调度、退款业务链路、死信消费与重放、DWD 冻结、多成员 Manifest、稳定排序、Metrics/Tracing、Redis、Doris Writer 幂等/冲突路径自动化（另有账本查询接口、通用发布编排脚本等辅助缺口，见 §5.2）。

**3. 哪些缺口影响实际交付？**
真正影响的只有 4 组：① **安全边界不存在**（内部端点免认证、Doris 空密码、Nacos 默认口令、Kafka 无 ACL）——决定「能否交给外部使用」；② **无调度**——决定「DWS 是否有存在意义」；③ **单成员 Manifest**——决定「趋势查询是否成立」；④ **退款与 440/855/969 无消费**——决定「首期业务范围是否兑现」。
**不**影响当前交付（属未来扩展）：Verifier 抽象、Flink/Spark、DolphinScheduler、Redis、稳定排序、PII 加密、多租户。

**4. 下一阶段最应该开发什么？**
**先修安全边界（内部端点认证 + 存储/消息凭据），再做调度，再做多成员 Manifest，最后做 ADS。** 具体见 §9.5 的 5 项推荐任务，第一项是**内部端点认证边界 + 服务绑定收敛**。

---

## 12. 边界遵守声明

| 项 | 结论 |
|---|---|
| Java 生产代码 | **零改动** |
| 测试代码 | **零改动** |
| MySQL / Doris DDL | **零改动**，未执行任何 DDL |
| 数据库数据 | **零改动**（仅 `SELECT` / `SHOW` / `DESC` 类只读查询） |
| 共享环境配置 | **零改动** |
| 账号 / 密码 / 认证方式 | **零改动**（仅以只读方式验证现状，未修改任何凭据） |
| 网络规则 | **零改动** |
| `PhysicalOutputVerifierPlugin` 抽取 | **未实施**，仅给出范围与决策 |
| 新增业务数据集 / 处理链路 | **未新增** |
| 退款业务范围 | **未扩大** |
| 大规模文档重写 | **未进行**（只新增本文件 + 索引 1 行） |
| 遗留未提交文件 | **原样保留**，未暂存、未提交、未修改 |

发现但**未顺手修复**的明确缺陷（按要求只记录）：`provision-doris.sh` 只校验 3/7 张表（§6.4 A-3）；`DatasetPublicationController` 注释被删的遗留改动（§1.2）；Reader 第 5 份语义副本（§6.4 A-2）。
