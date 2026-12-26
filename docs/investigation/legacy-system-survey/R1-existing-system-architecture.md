# R1：现存系统全景架构图

- 文档类型：调查记录（非权威）。证据时间 2026-12-25。
- 证据来源：`trade-flow` 代码与设计文档、`ruoyi-ois` 代码、生产只读 MySQL / Doris 元数据与行数。

---

## 1. 一句话结构

现存系统是**两套独立部署的应用 + 两个共享数据库**：

```text
第三方平台 ──回调──> trade-ingress ──Kafka──> trade-analytics ──> Doris trade_warehouse
                        │                          │                      ▲
                        └──> MySQL trade_flow       └──> MySQL trade_analytics
                                                                    ▲
                          ruoyi-ois ──Feign──> trade-query ─────────┘
```

`trade-ingress` 只负责「验签 + 原文留存 + 来源事件 + 投递」，不做业务事实；`trade-analytics` 负责「取原文 → 适配 → 归约 → 写 Doris」。`trade-query` 是只读查询服务，`ruoyi-ois` 是面向业务方的报表与看板应用。

---

## 2. 运行时拓扑（VERIFIED，来自代码配置与只读探测）

| 主机 | 部署单元 | 说明 | 证据 |
|---|---|---|---|
| `trade` | `trade-ingress`（端口 8115，context-path `/trade-ingress`） | 多实例蓝绿；进程内装配 Storage Adapter，无独立 Storage JVM | `trade-ingress/src/main/resources/application.yml:2,6`；`docs/design/overview-storage.md`「当前没有独立 Storage 服务」 |
| `trade` | `trade-analytics`（端口 8117） | 多实例；共享 Redis 租约与写槽 | `trade-analytics/src/main/resources/nacos/trade-analytics-core.yaml:4` |
| `trade` | MySQL `trade_flow`（`<prod-mysql-host>:3306`） | Ingress/Storage 状态、来源事件、Outbox | `trade-ingress/src/main/resources/nacos/trade-ingress-infra-prod.yaml` |
| `trade` | MySQL `trade_analytics` | Analytics 账本、OrderState、Flush/Pickup 任务、主数据 MySQL 维护源 | `trade-analytics/src/main/resources/nacos/trade-analytics-infra-prod.yaml` |
| `trade` | Redis（`<prod-redis-host>:6379 DB0`） | Storage 写锁、跨实例租约、写槽、Doris 版本额度 | 同上 |
| `doris` | Apache Doris 4.0.7-rc02，FE 9030 / BE 8030+8040 | 单机单副本，`trade_warehouse` | 只读查询 `@@version_comment` 实测 `doris-4.0.7-rc02-35854e7e92a` |
| `ai` | `trade-query`（端口 8118） | 查询模板执行、主数据、质检 | `trade-query/src/main/resources/nacos/trade-query-core.yaml:4` |
| 独立 | `ruoyi-ois` | 报表/看板应用，Spring Cloud 微服务（Feign 调 `trade-query`） | `ruoyi-ois/src/main/java/org/dromara/ois/remote/FeignCExecute.java` |
| Kafka 主机 | Kafka（`<prod-kafka-host>:9092`） | 回调 Topic、内部通知 Topic | `trade-analytics/.../infra-prod.yaml` |
| `ng` | Nacos（`<prod-nacos-host>:8848`） | **仅服务发现，不作为配置中心**；生产配置随 Jar 从 classpath 加载 | `trade-ingress/src/main/resources/application-prod.yml`（`spring.config.import: classpath:nacos/*.yaml`） |

> 注意：仓库内的配置目录名叫 `nacos/`，但它**不是 Nacos 配置中心**，只是 classpath 内的 YAML 目录。这是历史命名。

### 2.1 存储足迹（VERIFIED，只读实测）

| 库 | 大小 | 主要表 |
|---|---|---|
| MySQL `trade_flow` | 228.25 GB | `trade_thirdparty_event` 6416 万、`trade_order_event` 2092 万、`trade_payment_event` 2109 万、`trade_source_query_event` 1275 万、`trade_storage_00..99` 各约 117 万、`trade_storage_blob_00..99`、`mtx_message_outbox` 89.9 万、`mtx_message_delivery` 104 万 |
| MySQL `trade_analytics` | 115.05 GB | `trade_analysis_pickup_task` 1513 万、`trade_analysis_event_process` 842 万、`trade_analysis_event_attempt_log` 738 万、`trade_analysis_flush_task_index` 582 万 + `_payload` 669 万、`trade_analysis_order_fact_index` 401 万 + `_anchor` 1108 万、`trade_analysis_order_state` 102 万、`trade_analysis_stream_dead_letter` 4.6 万 |
| MySQL `trade_query` | <0.01 GB | `quality_template` 1、`quality_plan` 1、`quality_run` 112 |
| Doris `trade_warehouse` | 约 13 GB（数据文件） | 31 张物理表 + 14 张视图；`dwd_trade_order_fact_v1` 6.63 GB / 1749 万行、`dwd_trade_order_item_fact_v1` 3.71 GB / 4858 万行 |

---

## 3. 全景架构图

```mermaid
flowchart TB
  subgraph EXT["第三方平台"]
    MT["美团外卖<br/>19 类回调"]
    JD["京东秒送<br/>22 类回调"]
    TB["淘宝闪购 / 饿了么<br/>51 类事件"]
    FZY["富智云 / 富友<br/>订单推送 + 支付推送"]
  end

  subgraph ING["trade-ingress :8115（多实例）"]
    direction TB
    CB["回调入口<br/>/mt/* /jd/djsw/* /tb/acceptOrder<br/>/order/store-push /payment/store-push"]
    SIGN["验签 Adapter<br/>MD5 / MD5+AES / MD5(keySign)"]
    STG["Storage 写<br/>storageId + payloadSha256"]
    EVT["来源事件<br/>trade_thirdparty_event<br/>trade_order_event / trade_payment_event"]
    PUB["回调投递<br/>Kafka + Core fallback"]
    OUTC["出站查询客户端<br/>订单详情/退款/门店/商品/账单/资金/会员/核销"]
    CB --> SIGN --> STG --> EVT --> PUB
    OUTC -.-> EXT
  end

  subgraph MYSQLF["MySQL trade_flow 228GB"]
    ST100[("trade_storage_00..99<br/>trade_storage_blob_00..99")]
    EVT100[("来源事件表<br/>+ 接入失败审计")]
    OUTBOX[("mtx_message_outbox<br/>mtx_message_delivery")]
  end

  subgraph KAFKA["Kafka"]
    TOPIC["tradeIngress_thirdPartyCallbacks<br/>5 分区 / 24h<br/>分区=来源编码 1..4"]
  end

  subgraph ANA["trade-analytics :8117（多实例）"]
    direction TB
    CON["消费 / 补拉<br/>处理账本 + 尝试审计"]
    PRE["预处理<br/>SourceEventEnvelopeFactory"]
    ADP["来源 Adapter + FactMapper<br/>Fuiou/Taobao/Meituan/Jd"]
    RED["Reducer / OrderState<br/>Domain 版本裁决 + 冲突审计"]
    FLUSH["FlushTask / FactWriteTask<br/>不可变正文 + 写仓版本"]
    WR["DorisCanonicalFactWriter<br/>JDBC / Stream Load / Group Commit"]
    CON --> PRE --> ADP --> RED --> FLUSH --> WR
  end

  subgraph MYSQLA["MySQL trade_analytics 115GB"]
    LEDGER[("处理账本 / 尝试审计<br/>DEAD 审计")]
    STATE[("trade_analysis_order_state<br/>state_token CAS")]
    TASKS[("FlushTask / FactWriteTask<br/>PickupTask / 回灌任务")]
    MASTER[("门店/商品/品牌主数据<br/>MySQL 为唯一维护源")]
  end

  subgraph CDC["Flink CDC 作业"]
    SHOPCDC["trade-shop-cdc<br/>6 张门店维表"]
    GOODSCDC["trade-goods-cdc<br/>6 张商品维表"]
    MEMBERCDC["trade-member-cdc<br/>品牌会员 + 门店会员"]
  end

  subgraph DORIS["Doris trade_warehouse（31 表 + 14 视图）"]
    DWD[("dwd_trade_*_v1<br/>订单/商品/优惠/支付/充值<br/>退款/退款商品/投诉/结算<br/>团购核销")]
    DIM[("dim_* 维表<br/>统一门店宽表/门店映射/归组<br/>商品目录/区划")]
    DWS[("dws_trade_order_settlement_v1<br/>dws_trade_shop_daily_reconciliation_v1")]
    VIEW["*_current 稳定视图"]
    DWD --> VIEW
    DIM --> VIEW
    DWS --> VIEW
  end

  subgraph QRY["查询与展示"]
    TQ["trade-query :8118<br/>MyBatis 动态 SQL 模板<br/>120 个模板 / 101 启用"]
    OIS["ruoyi-ois<br/>13 个 Controller<br/>首页/营收/团购/会员/大屏/账单"]
    DWOPS["DWOPS（Python）<br/>实时链路/回灌/隔离恢复"]
  end

  MT --> CB
  JD --> CB
  TB --> CB
  FZY --> CB
  STG --> ST100
  EVT --> EVT100
  PUB --> OUTBOX
  PUB --> TOPIC
  TOPIC --> CON
  CON --> LEDGER
  RED --> STATE
  FLUSH --> TASKS
  MASTER --> CDC
  CDC --> DIM
  WR --> DWD
  WR --> DWS
  VIEW --> TQ
  TQ --> OIS
  TQ --> DWOPS
  OIS -.->|"直连富友 SaaS<br/>会员/账单/台账"| EXT
```

---

## 4. 模块职责（VERIFIED，来自代码与 `docs/project-overview.md`）

| 模块 | Java 文件数 | 核心职责 | 关键事实 |
|---|---|---|---|
| `trade-common` | 135 | 跨模块异常、响应、枚举、协议、版本编码 | `SourceSystem`(0..4)、`PlatformCode`(FZY/TAOBAO/MEITUAN/JD)、`ComparableMessageVersionCodec`（`BASE=10^13`，`encode(rank,ts)` 与 `encodeTimestampThenRank(ts,rank)` 两种） |
| `trade-storage-api` | 11 | Storage 端口 | 只有 `StorageWriter` / `StorageReader` / DTO |
| `trade-storage-local` | 47 | 本地 MySQL 实现 | 100 分片（`sha256 % 100`），元数据永久 + BLOB 热 14 天 + 归档 60 天 |
| `trade-ingress` | 355 | 验签、原文、来源事件、投递、出站查询 | 37 个 Controller；四渠道不同构（见 R2） |
| `trade-analytics` | 1236 | 消费、适配、归约、写仓、回灌、主数据 | 主要复杂度集中于此 |
| `trade-query` | 153 | 模板维护/安全测试/执行、主数据只读、质检 | 执行入口 `POST /internal/query/execute` |
| `trade-flink-job/trade-shop-cdc` | — | 6 张门店维表 MySQL→Doris | 表清单硬编码在 `ShopDimensionCdcJob.TABLES` |
| `trade-flink-job/trade-goods-cdc` | — | 6 张商品维表 MySQL→Doris | `GoodsDimensionTable` 枚举 5 类 + 目录 |
| `trade-flink-job/trade-member-cdc` | — | 品牌会员 + 门店会员双 Source/Sink | 共用检查点，独立 Source |
| `trade-flink-job/trade-cdc` | — | 旧事件事实 CDC | 文档标注**废弃**，不发布 |

---

## 5. 运行时关键机制（VERIFIED，来自代码）

### 5.1 回调投递

- Topic `tradeIngress_thirdPartyCallbacks`，5 分区，保留 24 小时；**分区号 = 来源系统编码**（富智云 1 / 淘宝 2 / 美团 3 / 京东 4），0 号分区保留空置。证据：`trade-common/.../constants/TradeMessagingConstants.java`，分区映射注释见 `docs/project-overview.md` 第 3 节第 3 条。
- 运输为「Kafka 主 + Core MySQL Outbox/Inbox fallback」。fallback 由 `prod`/`test` profile 触发，单批 200 条。
- 投递前从 Storage 读回原文，`receivedTimestamp` 取 Storage 元数据而非发送时间。

### 5.2 事实写仓

- 订单类事件**不同步写 Doris**：先冻结为不可变 FlushTask（`trade_analysis_flush_task_index` + `_payload`），再由共享 Worker 领取写仓。证据：`CanonicalWriteCoordinator` 返回 `BUFFERED`/`HANDED_OFF`。
- 非订单类事实（富智云支付/充值/退款、账单页）走独立 `FactWriteTask`。
- 写入方式三选一：JDBC 条件 UPDATE、Stream Load、Doris 200ms 同步 Group Commit。物理写槽生产基准 6（`min 1 / max 6 / fixed 3`，见 `trade-analytics-runtime.yaml`）。
- 订单事实使用 `meta_sink_sequence` 作为 Doris MOW 的 sequence 列，但**业务新旧由 `src_*_version` 逐 Domain 判断**，`meta_sink_sequence` 只保证输出顺序覆盖。

### 5.3 调度

- **没有 XXL-JOB**（全仓无该依赖）。调度由 Spring `@Scheduled` + 自研 `mtx-scheduled` 的 `@ClusterScheduled` Redis 租约实现：生产代码共 50 个 `@Scheduled` 方法，其中 14 个带集群租约。
- 关键定时：每日 10:05 三平台账单拉取 + 门店日报；每 10 分钟富智云券核销同步；每 30 分钟门店会员同步；富友失败回调整点扫描。

### 5.4 观测

- Prometheus 指标名（导出后）：`trade_ingress_callback_requests_total`、`trade_ingress_callback_duration_seconds`、`trade_ingress_source_callback_duration_seconds`、`trade_ingress_callback_failures_total`、`trade_analytics_*`（写仓、写槽、积压、映射补偿）等。
- Grafana 2 套看板模板（`ops/grafana/monitor_conf/`）+ 告警规则（`ops/grafana/alerting/`）。
- DWOPS：独立 Python 应用（`ops/data_warehouse_ops`，51 个 py），提供三维消息流、回灌、隔离恢复、Pickup 报文查看。

---

## 6. OIS 侧结构（VERIFIED）

| 项 | 事实 | 证据 |
|---|---|---|
| 形态 | RuoYi-Cloud 的一个业务模块（`ruoyi-modules/ruoyi-ois`） | 目录结构 |
| 规模 | 351 个 Java 文件，22838 行 | `wc -l` 实测 |
| 最大类 | `OrderStatisticsService` 2888 行、`DashboardV2ServiceImpl` 1440 行、`DashboardOverViewServiceImpl` 1046 行 | 实测 |
| 对外 Controller | 13 个：订单统计、管理端统计、会员统计、结算、对账、报表、富友会员/总览/账单/钱包、导出 | `find ... *Controller.java` |
| 取数方式 | 除报表定义外，全部经 `FeignCExecute.execute(QueryRequest)` → `trade-query` → Doris | `remote/FeignCExecute.java` |
| 模板枚举 | `TradeAnalyticsTemplate` 共 **64** 个枚举项，`code` 即对端 `template_code`；仅 `HOME_ORDER_GROUP_LIST` 带 `version="4"` | 实测枚举计数 |
| 直连外部系统 | 富友 SaaS（会员、账单、台账）**绕过 Doris 直连**；本地表 `scs_revenue_trend` 由定时任务写分钟级趋势 | `fuiou/util/SaasApiClient.java`、`DashboardRevenueTrendJob` |
| 鉴权 | Feign 加 `InternalApiSignatureClient` 签名；`trade-query` 侧用独立密钥副本 | `nacos-prod/ois-runtime.yaml` |

---

## 7. 本次未能确认（UNKNOWN）

| # | 项 | 原因 |
|---|---|---|
| U-1 | Ingress / Analytics 当前实际在线实例数与蓝绿槽位 | 只读窗口内未探测 Nacos 注册列表（避免触碰配置中心） |
| U-2 | Kafka Topic 实际分区数与 Lag | 未连接 broker（无只读凭据），仅按代码与设计文档记录 |
| U-3 | `ruoyi-ois` 与 `trade-query` 的生产部署实例数 | 代码仓库不含部署描述 |
| U-4 | 各 Flink CDC 作业当前是否在跑、检查点位置 | 需 Flink REST，未接入 |
| U-5 | `trade_query` 库质检 112 次运行的结果分布 | 只读账号可查，但本次未展开（超出 R1 范围，见 R5） |
| U-6 | 归档目录实际占用与剩余 | 需主机文件系统访问，未接入 |

---

## 8. 与「ODS/DWD/DIM/DWS/ADS」五层的关系（重要）

现存系统**没有 ODS 层**。这是架构事实，不是命名差异：

| 层 | 现存系统实际形态 | 证据 |
|---|---|---|
| ODS | **不存在**。原文在 MySQL `trade_storage_*`（100 分片 BLOB + 永久元数据 + 文件归档），来源事件在 `trade_thirdparty_event` / `trade_order_event` / `trade_payment_event` / `trade_source_query_event` | Doris 内 `ods%` 表数量 = 0（`information_schema` 实测） |
| DWD | `dwd_trade_*_v1` 10 张统一事实 + `dwd_member_info_fact_v1`、`dwd_store_member_info_fact`、`dwd_fuiou_brand_deposit_v1`、`dwd_trade_group_buy_verification_fact_v1` | 见 R3 |
| DIM | `dim_*` 14 张（门店、商品、区划、归组、统一宽表） | 见 R3 |
| DWS | 2 张：`dws_trade_order_settlement_v1`、`dws_trade_shop_daily_reconciliation_v1` | 见 R3 |
| ADS | **不存在**。`ads%` 表数量 = 0；面向应用的聚合在 SQL 模板里实时计算，或由 OIS 在 Java 内二次计算 | 见 R5 |

因此「ODS/DWD/DIM/DWS/ADS 实际实现情况」的准确回答是：**Storage 原文层 + DWD + DIM + DWS（2 表）+ 无 ADS**。R3、R5 分别给出表级与指标级证据。
