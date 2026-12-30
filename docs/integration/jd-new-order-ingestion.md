# 京东 newOrder 观察级 ODS 接入契约与实施边界

- 文档类型：业务接入权威文档（接入契约与当前实现边界）
- 主题归属：`docs/integration/`
- 权威性：权威。调查证据见 [PE-39 京东外卖协议与报文完整性审查](../investigation/production-evidence/39-jd-waimai-protocol-and-payload-audit.md)，该调查记录不是本契约。
- 维护责任：工程负责人。回调路径、验签、ACK、字段或实现范围变化时必须同步本文。
- 适用范围：Developer Edition。`newOrder` 观察级 ODS、由 newOrder 触发的独立 `order/es/query` ODS，以及订单头 DWD。不是配送、不是售后、不是金额拆分、不是应结金额。

## 1. 已核验业务含义

本切片保存一次来源 `POST /jd/djsw/newOrder` 的观察事实。订单号取 `billId`，状态与时间取报文 `statusId`、`timestamp` 原文。`timestamp` 按旧系统合同为 `uuuu-MM-dd HH:mm:ss`。观察 ODS 不映射平台订单状态。同一回调另外触发独立 `order/es/query`（§8）；订单头 DWD 见 §9。不拆金额、不查应结、不生成支付/退款事实。

证据等级：入口、验签算法、AES、ACK 来自旧 `trade-flow` 代码（`VERIFIED_CODE` / R2 / PE-39）。仓库内没有脱敏真实 `newOrder` form（`NOT_FOUND`）。官方开放平台页面本轮未打开（`BLOCKED`）。

## 2. 回调协议

| 项 | 已核验规则 | 证据 |
|---|---|---|
| 方法与正文 | HTTP POST，`application/x-www-form-urlencoded` | 旧 `JdController` |
| 本工程入口 | `POST /jd/djsw/newOrder` | 对齐旧系统路径，本切片只接 newOrder |
| Form 字段 | `app_key`、`sign`、明文 `jd_param_json` 与/或密文 `encrypt_jd_param_json`；二者同时出现时以密文解密结果为准 | 旧 `JdCallbackSignatureVerifier` 测试向量 |
| JSON 必填 | `billId`、`statusId`、`timestamp` | 旧 `JdCallbackContract`：状态取 `statusId`，时间取 `timestamp` |
| 其它消息 | `POST /jd/djsw/{messageType}` 返回重试 ACK，不入库 | 明确约定，避免误入订单 ODS |

## 3. 验签与可选 AES

规则对齐旧系统 `JdCallbackSignatureVerifier`：

1. 存在 `encrypt_jd_param_json` 时，用 `AES/CBC/NoPadding` 解密：key = appSecret 前 16 字符，IV = 后 16 字符，密文 Base64；解密结果 `trim()` 后作为 `jd_param_json`。并行明文即使同时出现也忽略。
2. 去掉 `sign` 与密文字段；其余参数按 key 排序后拼接 `key+value`（无分隔符）。
3. 计算 `MD5(appSecret + 拼接 + appSecret)`，UTF-8，大写十六进制。
4. 比较使用 `MessageDigest.isEqual`。

配置：`ingestion.jd.app-secret` / `INGESTION_JD_APP_SECRET`，`ingestion.jd.app-key` / `INGESTION_JD_APP_KEY`。未配置且 `require-signature=true` 时失败关闭。

**证据边界**：实现正确性只由合成 Form + 测试密钥证明。不得描述为真实京东平台验签。真实平台验签为 `UNVERIFIED`。

## 4. ACK

始终 HTTP 200，按响应体 `code/msg/data` 判定：

| 结果 | 响应体 |
|---|---|
| 成功 | `{"code":"0","msg":"success","data":""}` |
| 验签失败 | **同样的成功 ACK**（不写 `ingestion_record`） |
| 其它失败 | `{"code":"-10000","msg":"business retry","data":""}` |

不套用美团 `{"data":"ok"}`。成功 ACK（业务成功路径）只在 `IngestionEventService.ingest` 提交之后返回。验签失败的成功 ACK 是旧系统刻意行为，避免京东重推。

## 5. 当前实现范围

| 项 | 值 |
|---|---|
| sourceId | `jd-waimai-new-order` |
| taskType | `JD_NEWORDER_OBSERVATION` |
| ODS 表 | `ods_jd_new_order` |
| datasetId | `dataset.example.jd-new-order` |
| Storage Profile | `doris-example-jd-new-order-v1` |
| 幂等键 | `sourceInstanceId=app_key`，`sourceEventId=sign` |

ODS 只保存：`bill_id`、`source_status`（报文 `statusId` 原文）、`source_timestamp`（报文 `timestamp` 原文）、`message_type=newOrder`、`app_key`、`encrypted` 与输入溯源。查询只开放按 `billId` 精确过滤。

## 6. Dev 验收等级（必须分列，不得混用）

不另建京东长篇验收手册。自动化测试结论与 2026-12-29 Dev E2E 只定位在本节。入口与字段以 §2–§5 及 `JdNewOrderController` / `OdsJdNewOrderRow` 为准。不得把合成 Form 或测试密钥写成真实京东平台验签。

| 等级 | 状态 | 说明 |
|---|---|---|
| 自动化测试 | 已通过（实现会话记录） | 合成 Form + 测试密钥 `0123456789abcdef0123456789abcdef` / `app_key=jd-test-app-key`。证据等级 `SYNTHETIC_TEST`。**2026-12-29 Dev E2E 本次未重跑自动化测试** |
| Dev 环境 E2E | **2026-12-29 `DEV_E2E_ACCEPTED`** | 共享 Dev 基础设施；本机 `java -jar` 启动九个 Java 服务（**非 Docker**）；合成测试密钥；见下文 |
| 真实京东平台验签 | **UNVERIFIED** | 不得把合成 Form、测试密钥或 Dev ACK 描述成真实生产验签 |
| Gateway 公网入口 | **UNVERIFIED** | 查询走 Data Service **内部接口**；`X-Api-Key` 公网入口未验证 |

**2026-12-29 Dev E2E（本次实测；`DEV_E2E_ACCEPTED`；证据等级 `SYNTHETIC_TEST`）**：

| 项 | 事实 |
|---|---|
| 日期 | 2026-12-29 |
| 结论 | `DEV_E2E_ACCEPTED` |
| 环境 | 共享 Dev 基础设施（MySQL/Nacos/Doris `192.168.1.50`，Kafka `192.168.1.51`） |
| 九个 Java 服务 | 本机 `java -jar` 启动，**非 Docker** |
| 证据等级 | `SYNTHETIC_TEST` |
| 验签密钥 | 合成测试密钥；不得写成生产验签 |
| 样本 | 合成明文 Form；`billId=JD20261229E2E001`，`statusId=32000`，`timestamp=2026-09-01 18:29:58` |
| Pointer | `dataset.example.jd-new-order` revision **1**（该数据集首次发布） |

十二项验收结果（全部 `PASS`）：

| # | 项 | 结果 |
|---|---|---|
| 1 | HTTP 回调 ACK | PASS（HTTP 200，`code=0` / `msg=success`） |
| 2 | Ingestion 原始报文与事件 | PASS（1 条 `ingestion_record`；2 条 raw callback 同 `ingestion_id`） |
| 3 | 重复提交幂等 | PASS（未新增有效事件） |
| 4 | Kafka → Task Control | PASS（outbox `PUBLISHED`；inbox `TASK_CREATED`） |
| 5 | Claim 四元组与 taskType | PASS（`sourceId=jd-waimai-new-order`，`taskType=JD_NEWORDER_OBSERVATION`，fencing=1，claimGeneration=1） |
| 6 | Worker 京东 Executor | PASS（`SUCCEEDED`） |
| 7 | Doris `ods_jd_new_order` | PASS（1 行） |
| 8 | billId / statusId / timestamp 原文 | PASS |
| 9 | 报文摘要与溯源 | PASS（`input_ref` / `raw_payload_sha256` 与 ingestion `payload_sha256` 一致） |
| 10 | Manifest Validation | PASS（`result=PASSED`） |
| 11 | Publication / Pointer | PASS（revision 1） |
| 12 | Data Service `jd-new-orders.search` | PASS（`totalRows=1`，按 `billId` 精确查询） |

2026-12-29 未验证：真实京东平台验签；AES 密文路径 Dev 入口；`pushDeliveryStatus`。主动查询 ODS 与订单头 DWD 见 §8 / §9，验收证据等级以当次 Dev 实测为准。

## 7. 明确不做

- `pushDeliveryStatus` 及其余 20 类消息进入观察 ODS。
- 金额拆分、应结金额、AFS、商品明细、支付、退款。
- Redis 冷却与 RPM 许可（查询失败走既有任务重试）。
- 通用插件、SPI、统一 ACK 抽象。
- 生产切流及真实京东验签 / 真实 OpenAPI。

## 8. 订单详情主动查询观察 ODS

由 `newOrder` 事件触发，与原始观察解耦。

| 项 | 值 |
|---|---|
| sourceId | `jd-waimai-order-detail-query` |
| taskType | `JD_WAIMAI_ORDER_DETAIL_QUERY` |
| ODS 表 | `ods_jd_order_detail_query` |
| datasetId | `dataset.example.jd-order-detail-query` |
| Storage Profile | `doris-example-jd-order-detail-query-v1` |
| 查询动作 | `orderEsQuery`（旧系统 `order/es/query`） |
| 幂等键 | `sourceInstanceId=app_key`，`sourceEventId=sign`（与 newOrder 相同） |

触发方式：newOrder `ingest` 成功后，同一回调处理再写入独立查询入站记录，成功 ACK 发生在两条记录都提交之后。查询执行失败走既有任务重试，不再改写已返回的 ACK。

查询客户端：HTTP POST JSON `{"orderId":...}` 到配置的 `order-url`。`appKey/appSecret` 来自 `WORKER_JD_APP_KEY` / `WORKER_JD_APP_SECRET`，不写入代码或日志。自动化测试与 Dev E2E 使用 Mock HTTP，真实京东 OpenAPI `UNVERIFIED`。

Data Service 查询：`jd-order-detail-queries.search`，按 `orderId` 精确过滤。Pointer 与 `dataset.example.jd-new-order` 相互独立。

**2026-12-30 Dev E2E（`DEV_E2E_ACCEPTED`；证据等级 `SYNTHETIC_TEST`）**：共享 Dev 基础设施（MySQL/Nacos/Doris `192.168.1.50`，Kafka `192.168.1.51`）；本机 `java -jar`（非 Docker）+ 进程内 Mock `order/es/query`（`127.0.0.1:18082`）。合成 newOrder `billId=JD20261230E2E001` ACK `code=0` → 独立入站 `jd-waimai-order-detail-query` → `JD_WAIMAI_ORDER_DETAIL_QUERY` `SUCCEEDED` → Doris `ods_jd_order_detail_query` 1 行（HTTP 200，响应含 `orderStatus=32000`、`orderTotalMoney=12800`）→ Validation `PASSED` → Publication Pointer **1**。Data Service `jd-order-detail-queries.search` `totalRows=1`。真实京东 OpenAPI **UNVERIFIED**。

## 9. 订单头 DWD（最小闭环）

手工任务 `taskType=DATA_TRANSFORM`，`inputRefs` 为
`data-transform://jd-waimai-order-header/{orderId}`（version 为命令 JSON SHA-256）。
不新增渠道专属 taskType。

| 项 | 值 |
|---|---|
| 目标表 | `dwd_jd_waimai_order_header` |
| datasetId | `dataset.example.dwd-jd-waimai-order-header` |
| 查询 | `dwd-jd-waimai-order-headers.search`，按 `orderId` |
| 关联规则 | 命令 `orderId`、已发布 newOrder ODS `bill_id`、已发布详情 ODS `order_id` 与详情 JSON `orderId` 字符串全等 |
| 状态 | `raw_order_status` = 详情 JSON `orderStatus` 原文；映射规则 `ORDER_ES_QUERY_STATUS_PASSTHROUGH`；不得使用回调 `statusId` |
| 金额 | `total_price_cent` = 详情 JSON `orderTotalMoney`；单位分（`FEN`），证据 `VERIFIED_CODE`（旧系统 `JdMapperSupport.cents`）；口径 `ORDER_ES_QUERY_TOTAL_MONEY_NOT_SETTLEMENT`，不是应结金额 |
| 读取边界 | 只读已发布 Manifest 成员，不走未发布 `ods-row://` |

缺少已发布 newOrder 或有效详情、或 `billId` 与 `orderId` 不一致时任务失败，不写 DWD 行。重复执行同一 Claim 由既有 Writer 幂等。真实京东 OpenAPI **UNVERIFIED**。Dev 验收使用合成样本 + Mock HTTP，证据等级 `SYNTHETIC_TEST`。

**2026-12-30 Dev E2E（`DEV_E2E_ACCEPTED`；证据等级 `SYNTHETIC_TEST`）**：在 §8 已发布 newOrder Pointer **2** 与详情 Pointer **1** 之后，手工 `DATA_TRANSFORM` `data-transform://jd-waimai-order-header/JD20261230E2E001` `SUCCEEDED` → Validation `PASSED` → Publication `publication-05247e4aa6884c1646e756e215866910` Pointer **1**。Data Service `dwd-jd-waimai-order-headers.search`：`rawOrderStatus=32000`（详情 `orderStatus` 原文，不是回调单独当作状态机）、`ORDER_ES_QUERY_STATUS_PASSTHROUGH`、`totalPriceCent=12800`、`FEN`、`ORDER_ES_QUERY_TOTAL_MONEY_NOT_SETTLEMENT`、`VERIFIED_CODE`、`joinRule=BILL_ID_EQUALS_ORDER_ID`。重复转换仍 `SUCCEEDED`；再发布后 Pointer **2**，当前 Pointer 查询仍 `totalRows=1`（Doris 物理行 2 个不同 Claim）。对未发布订单号 `JD-MISMATCH-999` 转换失败 `JD_DWD_NEW_ORDER_NOT_PUBLISHED`。JSON `orderId` 与 `billId` 全等失败由单元测试覆盖（`DataTransformExecutorJdTest`）。真实京东 OpenAPI **UNVERIFIED**。
