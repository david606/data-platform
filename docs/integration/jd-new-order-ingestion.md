# 京东 newOrder 观察级 ODS 接入契约与实施边界

- 文档类型：业务接入权威文档（接入契约与当前实现边界）
- 主题归属：`docs/integration/`
- 权威性：权威。调查证据见 [PE-39 京东外卖协议与报文完整性审查](../investigation/production-evidence/39-jd-waimai-protocol-and-payload-audit.md)，该调查记录不是本契约。
- 维护责任：工程负责人。回调路径、验签、ACK、字段或实现范围变化时必须同步本文。
- 适用范围：Developer Edition 观察级 ODS。只处理 `newOrder`。不是订单事实、不是配送、不是售后、不是主动查询。

## 1. 已核验业务含义

本切片只保存一次来源 `POST /jd/djsw/newOrder` 的观察事实。订单号取 `billId`，状态与时间取报文 `statusId`、`timestamp` 原文。`timestamp` 按旧系统合同为 `uuuu-MM-dd HH:mm:ss`。不映射平台订单状态，不触发订单详情/金额拆分查询，不生成订单事实。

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

本次未验证：真实京东平台验签；AES 密文路径 Dev 入口；`pushDeliveryStatus`；主动查询；订单事实。

## 7. 明确不做

- `pushDeliveryStatus` 及其余 20 类消息进入观察 ODS。
- 京东主动查询、Token、限流。
- 订单、支付、退款事实层。
- DWD / DIM / DWS / ADS。
- 通用插件、SPI、统一 ACK 抽象。
- 生产切流及真实京东验签。
