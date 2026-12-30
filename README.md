# data-platform

全新建设的数据平台工程，采用微服务与分布式架构。工程遵循“先交付可运行闭环，再持续演进”的原则。

## 当前阶段

工程骨架和首个端到端最小 POC 已通过 GitHub Actions 验证。当前 POC 覆盖：

- MySQL 事务持久化、Kafka 跨服务消息、Nacos 2.5.1 服务发现。
- Task Control → Worker Runtime 的任务请求与结果接受。
- Worker 输出 → Manifest Registration → Validation → Publication → Published Pointer → Data Service 实际读取。
- CI 启用 Nacos 认证，并验证未认证请求被拒绝、有效 Token 请求成功。

> **CI 覆盖范围（E5-08 核验）**：CI 只启动 `compose.infrastructure.yaml` 与 `compose.yaml`（MySQL + Kafka + Nacos + 九服务），
> **不包含 Doris**。因此上述 POC 中的 Manifest → Publication → Data Service 读取链路在 CI 里走的是 **LOCAL_FILE 存储**，
> 不是真实 Doris。真实 Doris 读写由 `DORIS_IT_ENABLED` 门控的集成测试覆盖，**未纳入 CI**。
> 另：CI workflow 当前只在 `main`、`feat/08-04c-http-client-adr`、`architecture/data-write-publication-v1`、
> `feature/data-service-doris-reader` 四个分支触发，**不包含** `feature/developer-edition-example`。

POC 使用 CI 临时基础设施和 Mock Executor 生成的两条测试数据；不代表已接入真实业务数据源、Doris 或生产环境，也不代表完整数据平台能力已经交付。

**当前已交付的数据层能力**（dev 环境真实跑通，非规划）：ODS（订单 / 支付 / 美团订单 / 美团代运营部分退款观察 / 美团非接单配送 440 观察 / 美团出餐 855 与 969 观察 / 淘宝闪购 217 订单生效观察 / 富友订单推送观察 / 京东 newOrder 观察）、DWD（美团订单；淘宝闪购订单头，见接入契约 §9；淘宝闪购订单商品明细，见接入契约 §10；富友支付/退款来源事实，Dev E2E `DEV_E2E_ACCEPTED` 见支付契约 §11）、
DIM（美团订单状态）、DWS（美团订单按日状态汇总）、ADS（美团订单日订单量，单个指标）。
调度（`services/scheduler` 仅有启动类）**未实现**。440 / 855 / 969 的 dev 端到端使用测试密钥重算验签，**不是**真实美团平台验签。855 与 969 在 Doris 中是两行独立观察；Data Service 当前 Pointer 一次只暴露最新发布的那一行。
淘宝闪购 217 观察级 ODS 已在 2026-12-28 用合成样本完成 dev 端到端验收。该验收使用测试密钥重算验签，**不是**真实淘宝平台验签。
淘宝闪购订单详情主动查询 ODS（`dataset.example.taobao-order-detail-query`）由 217 事件触发独立 `taskType=TAOBAO_SHANGOU_ORDER_DETAIL_QUERY`。2026-12-29 Dev E2E（本机 `java -jar` + Mock HTTP）已跑通独立 ODS 发布与 Data Service 按 `orderId` 查询，证据等级 `SYNTHETIC_TEST`。真实淘宝 `getOrder` **UNVERIFIED**。
淘宝闪购订单商品明细 DWD（`dataset.example.dwd-taobao-shangou-order-item`）由手工 `DATA_TRANSFORM` `transformId=taobao-shangou-order-items` 读取已发布 getOrder ODS 与已发布订单头。2026-12-30 Dev E2E（本机 `java -jar` + Mock HTTP）已跑通套餐主行 + 5 个子项共 6 行发布与按 `orderId` 查询，证据等级 `SYNTHETIC_TEST`。真实淘宝 OpenAPI、官方字段和金额单位 **UNVERIFIED**。证据见 [淘宝接入契约](docs/integration/taobao-shangou-ingestion.md) §10。
淘宝闪购退款商品累计快照查询 ODS（`dataset.example.taobao-refund-food-query`）由通知 23/25/33/35/37/39 触发独立 `taskType=TAOBAO_SHANGOU_REFUND_FOOD_QUERY`，且要求同订单已持久化 217。第一阶段无锚点不补偿。2026-12-29 Dev E2E（本机 `java -jar` + Mock HTTP）：33/35/39 闭环含 Data Service；23/25/37 闭环至独立入站、任务成功与 Doris ODS（Pointer 未更新）。证据等级 `SYNTHETIC_TEST`。真实淘宝 `queryRefundFoodInfos` **UNVERIFIED**。证据见 [淘宝接入契约](docs/integration/taobao-shangou-ingestion.md) §8。
京东 newOrder 观察级 ODS 已接入独立 `sourceId=jd-waimai-new-order`；自动化测试与 2026-12-29 Dev E2E 均使用合成 Form 与测试密钥，证据等级 `SYNTHETIC_TEST`，**不是**真实京东平台验签。Dev E2E 结论为 `DEV_E2E_ACCEPTED`（见接入契约 §6）。newOrder 触发独立 `taskType=JD_WAIMAI_ORDER_DETAIL_QUERY` 写入 `ods_jd_order_detail_query`；订单头 DWD 由手工 `DATA_TRANSFORM` `transformId=jd-waimai-order-header` 生成。真实京东验签、真实 OpenAPI、其余 21 类消息、金额拆分/应结/AFS **未实现**。
富友支付推送观察级 ODS 已接入独立 `sourceId=fuiou-payment-push`、入口 `POST /payment/store-push`、表 `ods_fuiou_payment_push`。**不是**支付事实标准化，**不是**订单关联。自动化测试使用独立合成密钥，证据等级 `SYNTHETIC_TEST`，**不是**真实富友平台验签。Dev E2E 结论见 [富友支付推送接入契约](docs/integration/fuiou-payment-push-contract.md) §9。
富友订单推送观察级 ODS 已接入独立 `sourceId=fuiou-order-push`；**不是**堂食标准化，**不是**支付推送。候选订单头 DWD（`dataset.example.dwd-fuiou-candidate-order-header`，规则 `FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01`）由手工 `DATA_TRANSFORM` 读取已发布 ODS：`orderType=01` 进入，`02`/`03` 排除；堂食语义与金额/时间纪元均为 `UNCONFIRMED`。2026-12-30 Dev E2E `DEV_E2E_ACCEPTED`（本机 `java -jar` + 合成测试密钥，`SYNTHETIC_TEST`）；真实富友平台验签 **UNVERIFIED**。证据见 [富友订单推送接入契约](docs/integration/fuiou-order-push-ingestion.md) §7。不得把脱敏样本、合成测试密钥或 Dev ACK 写成真实富友平台验签。

## 架构方向

- Control Plane 与 Execution Plane 分离。
- 以 Apache Kafka 作为消息骨干，以 MySQL 承载事务数据，以 Redis 提供缓存与短期协调，以 Apache Doris 承载 OLAP。
- 数仓分层：ODS、DWD、DIM、DWS、ADS。
- 首期调度采用 XXL-JOB；未来按 DAG 需求评估 DolphinScheduler。
- 首期采用 Java 轻量计算；未来按实际负载评估 Flink/Spark。
- 首期容器化部署；Kubernetes 不作为首期强制前置条件。
- 首期业务范围覆盖订单、支付与退款。

以上为当前架构方向，不等同于所有组件和服务均已实现。

## 开发入口

开始工作前请阅读：
1. [AGENTS.md](AGENTS.md)：全局工程约束与协作规则。
2. [docs/README.md](docs/README.md)：文档索引、权威文档规则和上下文加载方式。

## 当前工程代码

- 根 Maven 聚合工程：`pom.xml`
- 九个应用模块：`services/`
- 公共模块：`platform-bom`、`platform-contracts`、`platform-common-core`、`platform-observability-starter`
- 开发应用编排：`deploy/compose/compose.yaml`
- 工程骨架实施与验收状态：[工程骨架初始化记录](docs/development/02-engineering-skeleton.md)

## 文档状态

架构、服务边界、部署、工程模块等设计将逐步形成权威文档。设计状态必须明确区分已批准、提议和待验证内容。
