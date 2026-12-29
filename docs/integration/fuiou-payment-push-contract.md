# 富友支付推送观察级 ODS 接入契约

- 文档类型：业务接入权威文档（接入契约与当前实现边界）
- 主题归属：`docs/integration/`
- 权威性：权威。本文件描述接入边界与当前实现范围。
- 维护责任：工程负责人。回调路径、验签、ACK、字段或实现范围变化时必须同步本文。
- 适用范围：Developer Edition 支付推送观察级 ODS。不是订单推送，不是堂食标准化，不是支付/退款事实标准化。
- 生产结构证据：2026-12-29 对旧系统 `trade_flow` 的只读 BLOB 探测（`trade_payment_event` + `trade_storage_blob_*`）。样本为结构验证用脱敏稿，**不用于真实签名验证**。

## 1. 接口

| 项 | 规则 | 证据 |
|---|---|---|
| 方法与正文 | HTTP POST，JSON Body | 旧 `PaymentController.storePush`（`@RequestBody String`） |
| 本工程入口 | `POST /payment/store-push` | 与旧系统路径一致 |
| 与订单推送关系 | **独立入口**。不得与 `POST /order/store-push` 合并，不得用订单 JSON 补齐支付字段 | 旧 `OrderController` / `PaymentController`；Storage `content_type` 订单=1、支付=2 |

本仓库订单推送与支付推送是独立观察链路。支付推送 **不得** 复用订单 `sourceId` / `taskType` / ODS 表。

## 2. 已确认字段

证据等级：形态来自 2026-12-29 脱敏生产 JSON（`VERIFIED_PRODUCTION` 结构）；解析键与幂等来自旧 `FuiouPaymentPayloadParser` / `PaymentEventServiceImpl`（`VERIFIED_CODE`）。官方业务文案与单位为 `UNCONFIRMED`，见第 7 节。

| 字段 | 类型（生产） | 规则 | 证据 |
|---|---|---|---|
| `paySsn` | string，必填 | 支付事件键；旧 Ingress `thirdEventKey` | parser `/paySsn`；成功/退款样本均非空 |
| `payTm` | string，必填 | `yyyy-MM-dd HH:mm:ss`（19 位）。按 `Asia/Shanghai` 转 epoch ms 作为旧系统 `messageVersion`。**不是**订单推送里的 13 位数字 | parser；两份样本均为日期时间字符串 |
| `mchntCd` | string | 商户标识；旧系统按 payload 选择验签密钥 | `FuiouAccountConfigResolver.requireByPayload`；样本存在 |
| `keySign` | string | 32 位 hex MD5；验签字段 | `FuiouSignUtils`；样本中为占位，不是真实签名 |
| `payState` | string | 来源支付状态。已见表 `"1"`（支付成功）、`"2"`（退款）。不得写成已穷尽全部历史取值 | 生产样本 + 旧设计文档 |
| `payAmt` | JSON number（整数） | 金额数值；单位未确认 | 两份样本均为 int |
| `orderNo` | JSON number（整数） | 所属订单号；事件表写成字符串 `source_object_id`。允许为 0 的规则来自旧设计，本探测样本已改为 `0` 以免回放真实单号 | 生产类型为 number；值已脱敏 |
| `sourcePaySsn` | string | **成功样本键存在且值为空串 `""`**。退款样本为非空原支付流水（脱敏后占位）。接入须按空串处理，不得当成缺键 | 生产样本 |
| `refundTm` | string | 退款样本：`yyyy-MM-dd HH:mm:ss`。成功样本 **无此键** | 生产样本 |
| `refundAmt` | JSON number（整数） | 退款样本存在。成功样本 **无此键** | 生产样本 |
| `acntNoInfoList` | array of object | 结算账户列表；元素含 `custAcntTp`、`mchntCd`、`outAcntNm`、`outAcntNo`、`shopId`（元素内 `shopId` 为 string） | 两份样本 `len=1` |
| `fySettle` | JSON boolean | 成功样本 `true`，退款样本 `false`。不得当字符串处理 | 生产样本 |

其它生产根字段（结构须保留，语义未冻结）：`balanceDisAmt`、`bigCategory`、`channelTradeNo`、`channelType`、`faceAmt`、`feeAmt`、`giveAmt`、`memberCardNo`、`memberLevel`、`memberName`、`openId`、`orderInfoType`、`orderSource`、`orderType`、`payBatchNo`、`payMsg`、`payName`、`payType`、`phone`、`reserve1`、`shopId`（根上为 number）、`shopName`、`shopSettleType`、`smallCategory`、`thirdOrderNo`、`txnShopId`、`txnShopName`。

无 `pushType`、无 `orderDetailInfos`。支付报文里的 `orderType` **不得**按订单推送 `01/02/03` 解释。

结构验证样本（脱敏，长度可能与原文不同，**禁止用于真实验签**）：

- [payment-push-paystate-1.json](samples/fuiou/payment-push-paystate-1.json) — `payState="1"`，溯源事件 `trade_payment_event.id=21885346`
- [payment-push-paystate-2.json](samples/fuiou/payment-push-paystate-2.json) — `payState="2"`，溯源事件 `trade_payment_event.id=21885349`

## 3. 签名

算法对齐旧系统 `FuiouSignUtils`（与订单推送同一工具类，**入口与密钥选择独立**）：

1. 从原文切除 `keySign` 字段（保留其余空白与字段顺序，**不重新序列化**）。
2. 计算 `MD5(secret + 去掉 keySign 后的原始 JSON 文本)`，UTF-8，小写十六进制。
3. 与 `keySign` 比较，**忽略大小写**。

`secret` 由 `mchntCd` 对应商户配置选择（旧 `FuiouAccountConfigResolver`）。

**证据边界**：算法来自旧代码（`VERIFIED_CODE`）。脱敏样本已替换 `keySign`，**不能**回放真实验签。真实富友密钥与真实平台验签均为 `UNVERIFIED`。不得把本样本写成已通过富友验签。

## 4. ACK

旧系统 `FuiouResponse`（`VERIFIED_CODE`）：

| 结果 | 响应体 |
|---|---|
| 成功 | `{"resultCode":"000000","resultMsg":"成功"}` |
| 失败 | `{"resultCode":"999999","resultMsg":"<原因>"}` |

注释约定：非成功 `resultCode` 时富友会重试。新平台具体 ACK 时机、是否 HTTP 200、失败是否写入接入记录，须在实现阶段对照旧控制器验证，**本文不冻结新平台 ACK 行为**。

## 5. 幂等

对齐旧 `PaymentEventServiceImpl`（`VERIFIED_CODE`）：

- `sourceEventId` = `paySsn`（`source_system + third_event_key` 唯一）。
- 同一 `paySsn`、完整原文 SHA-256 相同：幂等复用已有事件。
- 同一 `paySsn`、SHA-256 不同：冲突失败（`PAYMENT_PAYLOAD_CONFLICT`），不得新建事件。
- **不使用**订单推送的 `keySign` + 版本幂等规则。
- **不做**状态覆盖或按 `payTm` 做版本更新；`payTm` 只用于解析消息版本，同一流水号不同正文一律冲突。

## 6. 业务边界

本功能只规划 **支付推送观察级 ODS**。明确不做：

- 不认定 `payState=1` 等同清算或到账。
- 不实现支付事实标准化（DWD/CDM）。
- 不实现退款资金事实。
- 不关联订单事实 / 订单推送。
- 不映射堂食或外卖。
- 不实现会员余额回查。
- 不实现富友 SaaS 主动补查。

## 7. 未确认事项

下列 **不得**写成已确认结论：

1. 真实富友平台验签。
2. 金额单位（分 vs 其它）。
3. `orderType`、`orderInfoType` 的官方语义（生产支付样本见 `orderType="00"`、`orderInfoType="03"`，未冻结）。
4. 历史 `payState` 及其它枚举的完整取值范围。
5. 支付与订单的业务关联规则（`orderNo` 仅作结构字段）。
6. 归档 BLOB 覆盖率与热存储以外正文是否仍可读。

## 8. 当前实现范围

| 项 | 值 |
|---|---|
| sourceId | `fuiou-payment-push` |
| taskType | `FUIOU_PAYMENT_PUSH_OBSERVATION` |
| ODS 表 | `ods_fuiou_payment_push` |
| datasetId | `dataset.example.fuiou-payment-push` |
| Storage Profile | `doris-example-fuiou-payment-push-v1` |
| 幂等键 | `sourceInstanceId=mchntCd`，`sourceEventId=paySsn` |
| 验签配置 | `ingestion.fuiou.payment.callback-secret` / `INGESTION_FUIOU_PAYMENT_CALLBACK_SECRET`；可按 `mchntCd` 覆盖 `merchant-secrets` |
| Dev 密钥 | 独立合成密钥，证据等级 `SYNTHETIC_TEST` |

ODS 保存 `pay_ssn`、`pay_tm`、`mchnt_cd`、`pay_state` 原文、`source_pay_ssn`（空串可规范为 NULL）、`refund_tm`/`refund_amt`（可空）、`fy_settle`（`true`/`false` 文本）、`acnt_no_info_list` JSON、`pay_amt`、`order_no` 原文、`raw_json` 与输入溯源。查询只开放按 `paySsn` 精确过滤。

现有 Ingestion 唯一约束 `(source_id, business_event_type, source_event_id)` 已支持：同一 `paySsn` 相同正文幂等复用，不同正文抛 `IngestionConflictException`，支付适配器映射为 `PAYMENT_PAYLOAD_CONFLICT` 与失败 ACK `999999`。未改其它来源幂等。

## 9. 验收等级（必须分列）

不另建支付验收手册。本切片的验收步骤与证据只定位在本节。不得与订单推送验收混写。不得把脱敏样本或合成密钥写成真实平台验签。

| 等级 | 状态 | 说明 |
|---|---|---|
| 自动化测试 | 实现会话已跑 Parser / Executor / Writer / ReadModel 等单元测试 | 脱敏样本结构 + 独立合成密钥 `synthetic-payment-secret-not-from-fuiou`。证据等级 `SYNTHETIC_TEST`。Spring MySQL IT **未跑**（本机无 `ingestion_test_db`） |
| Dev 环境 E2E | **2026-12-29 `DEV_E2E_ACCEPTED`** | 共享 Dev 基础设施；本机 `java -jar` 启动九个 Java 服务（**非 Docker**）；独立合成测试密钥；见下文 |
| 真实富友平台验签 | **UNVERIFIED** | 不得把合成密钥或脱敏样本写成真实验签 |
| Gateway 公网入口 | **UNVERIFIED** | 查询走 Data Service **内部接口** |

**2026-12-29 Dev E2E（本次实测；`DEV_E2E_ACCEPTED`；证据等级 `SYNTHETIC_TEST`）**：

只覆盖富友**支付推送观察级 ODS**（`sourceId=fuiou-payment-push`，`POST /payment/store-push`）。**不是**支付事实标准化，**不是**订单关联，**不是**订单推送验收。验签使用独立合成测试密钥，**不是**真实富友密钥。

| 项 | 事实 |
|---|---|
| 日期 | 2026-12-29 |
| 结论 | `DEV_E2E_ACCEPTED` |
| 环境 | 共享 Dev 基础设施（MySQL/Nacos/Doris `192.168.1.50`，Kafka `192.168.1.51`） |
| 九个 Java 服务 | 本机 `java -jar` 启动，**非 Docker** |
| 证据等级 | `SYNTHETIC_TEST` |
| 验签密钥 | 合成测试密钥 `synthetic-payment-secret-not-from-fuiou`（进程环境覆盖，未写入 `.env.dev`） |

验收结果：

| # | 项 | 结果 |
|---|---|---|
| 1 | 支付成功样本 ACK | PASS：HTTP 200，`resultCode=000000` |
| 2 | 退款样本 ACK | PASS：HTTP 200，`resultCode=000000` |
| 3 | 同一 `paySsn` 相同正文幂等 | PASS：复用 `ingestion_id=a4863e89-01f8-43bd-a662-f8af5563da3b`，记录仍为 1 |
| 4 | 同一 `paySsn` 不同正文冲突 | PASS：`resultCode=999999` / `PAYMENT_PAYLOAD_CONFLICT`，记录仍为 1 |
| 5 | 错误签名 | PASS：`resultCode=999999` / `verify sign failed.`，`ingestion_record` 不增加 |
| 6 | Kafka / Worker | PASS：outbox `PUBLISHED` 3 条；3 个 `FUIOU_PAYMENT_PUSH_OBSERVATION` 均为 `SUCCEEDED` |
| 7 | Doris ODS | PASS：`ods_fuiou_payment_push` 三行，见下表 |
| 8 | Manifest / Validation / Publication / Pointer | PASS：Validation `PASSED`；支付 Dataset Pointer rev 1→2 |
| 9 | Data Service 按 `paySsn` 精确查询 | PASS：内部接口，每次 `totalRows=1` |
| 10 | 不覆盖订单 Dataset Pointer | PASS：`dataset.example.fuiou-order-push` 仍为 pointerRevision **7** |

关键测试数据（按 `paySsn` 精确定位）：

| paySsn | payState | fySettle | Worker | Pointer |
|---|---|---|---|---|
| `E2E20261229PAY001` | `1` | `true`（文本） | `SUCCEEDED` | rev 1 |
| `E2E20261229PAY002` | `2` | `false`（文本） | `SUCCEEDED` | rev 2 |
| `E2E20261229PAY003` | `1` | `true` | `SUCCEEDED`（冲突探针的首次成功投递） | 未发布 |

补充事实：

- 成功样本 `sourcePaySsn` 空串在 ODS 收敛为 NULL；退款样本保留 `sourcePaySsn` / `refundTm`。
- Pointer **默认只暴露当前发布版本**对应的那一笔 Claim。`payState=1` 与 `payState=2` 是分别发布、分别查询验证的。
- **不得**描述为一次发布后当前 Pointer 同时查询到成功与退款两种报文。
- 支付 Dataset 与订单 Dataset 独立；订单 Pointer 未因本次支付发布而变化。

## 10. 支付与退款来源事实（独立 Dataset）

本切片在观察级 ODS 之上新增独立来源事实，**不是**统一支付模型，**不是**清算到账。

| 项 | 值 |
|---|---|
| 支付来源事实 | `dataset.example.dwd-fuiou-payment-source` / `dwd_fuiou_payment_source` / `FUIOU_PAYMENT_SOURCE_FACT_TRANSFORM` |
| 退款来源事实 | `dataset.example.dwd-fuiou-refund-source` / `dwd_fuiou_refund_source` / 同一 taskType，`payState=2` |
| 原支付验证 | 遍历支付 ODS **已发布**历史 Dataset Version 的 Manifest 成员 + Claim 读取。Pointer 切到 PAY002 后仍可读 PAY001。未发布行（如 PAY003）不得充当原支付 |
| 订单关联 | `order_association_kind=WEAK_ORDER_NO`。按 `orderNo` 查询是弱关联，不是可靠业务关联 |
| ODS Pointer | **不得修改**已验收的支付/订单 ODS Pointer |

`payState=1` **不得**解释为清算到账。`fy_settle` 仅保存来源文本。

任务需手工创建（与美团 DWD 相同），不会随支付回调自动触发。

## 11. 来源事实验收等级（必须分列）

| 等级 | 状态 | 说明 |
|---|---|---|
| 自动化测试 | **已通过（2026-12-29 幂等核验）** | Worker `FuiouPaymentSourceFactExecutorTest` / `DorisWorkerOutputWriterAdapterFuiouPaymentSourceFactTest` / `PublishedFuiouPaymentLookupTest`（`SYNTHETIC_TEST`）。Spring MySQL IT：`TaskExecutionServiceIntegrationTest` 6/0、`PublishedPointerRepositoryIntegrationTest` 11/0（本机连 `192.168.1.50` 测试库） |
| Dev 环境 E2E | **2026-12-29 `DEV_E2E_ACCEPTED`** | 本机 `java -jar` 九服务，非 Docker；见下文 |
| 真实富友平台验签 | **UNVERIFIED** | 不在本切片范围 |

**2026-12-29 来源事实 Dev E2E（`DEV_E2E_ACCEPTED`；证据等级 `SYNTHETIC_TEST`）**：

只覆盖富友支付/退款**来源事实**（独立 Dataset）。不是清算到账，不是统一支付模型，不是可靠订单关联。验签使用合成测试密钥。任务手工 `POST /internal/tasks`，`taskType=FUIOU_PAYMENT_SOURCE_FACT_TRANSFORM`。输入为既有 `ods-row://` 通道（dev/local 允许表增加 `ods_fuiou_payment_push`，列集按表分派，不是新查询架构）。

| 项 | 事实 |
|---|---|
| 日期 | 2026-12-29 |
| 结论 | `DEV_E2E_ACCEPTED` |
| 环境 | 共享 Dev 基础设施；本机 `java -jar`，**非 Docker** |
| 证据等级 | `SYNTHETIC_TEST` |
| 支付 ODS Pointer | 仍为 revision **2** / `version-880f9f12199f2f899025ca78cd26fba9`（未改） |
| 订单 ODS Pointer | 仍为 revision **7** / `version-c5e80780ae352bd5fe57242c872c33fb`（未改） |
| 已发布支付 ODS 版本 | `version-880f9f12199f2f899025ca78cd26fba9`（当前 Pointer）、`version-7691394d3d8c9c01804a3abe75d949bf`（历史 PAY001） |

验收结果：

| # | 项 | 结果 |
|---|---|---|
| 1 | PAY001 `payState=1` 支付来源事实 | PASS：任务 `70caef1a123c4a8498039ef1b0efa17f` `SUCCEEDED`；Validation `PASSED`；DWD Dataset Pointer rev **1** |
| 2 | PAY002 退款（`source_pay_ssn=REDACTED_SOURCE_PAY_SSN`） | PASS（失败关闭）：`FAILED` / `FUIOU_ORIGINAL_PAYMENT_NOT_PUBLISHED`。未把占位原支付流水当成 PAY001，未绕过存在性验证 |
| 3 | 历史原支付可读 | PASS：另投递未发布支付 ODS 的退款 `E2E20261229PAY004`（`sourcePaySsn=E2E20261229PAY001`），**不发布**支付 ODS。退款事实 `SUCCEEDED`；`original_dataset_version_id=version-7691394d3d8c9c01804a3abe75d949bf`（历史版本，不是当前 Pointer）；`original_task_id=975586a1d0254528ba6599fc8f9a873d`（PAY001 Claim） |
| 4 | Data Service 按 `paySsn` | PASS：`dwd-fuiou-payment-sources.search` `totalRows=1`，`payState=1`，`orderAssociationKind=WEAK_ORDER_NO` |
| 5 | 弱关联 `orderNo` 查询 | PASS：`dwd-fuiou-payment-sources.weak-order.search` `orderNo=0` `totalRows=1`。这是弱关联精确过滤，**不是**可靠订单关联 |
| 6 | 退款事实查询 | PASS：`dwd-fuiou-refund-sources.search` `paySsn=E2E20261229PAY004` `totalRows=1` |
| 7 | 不修改已验收 ODS Pointer | PASS：支付 rev 2、订单 rev 7 |

`payState=1` 仅表示来源支付成功观察，**不得**解释为清算到账。`fy_settle=true` 仅为来源文本。

未发布行（PAY003）未充当原支付。PAY002 因原支付流水不是已发布 `payState=1` 成员而失败关闭。

**2026-12-29 支付来源事实重复执行幂等（自动化，未重跑 Dev E2E）**：

现有任务幂等契约已覆盖同一 Claim 四元组重复执行：内容相同则跳过 Doris INSERT；任务 Accepted Result 第二次为 `DUPLICATE` 且仍 `SUCCEEDED`；错误 Revision 的 Pointer CAS 不改写兄弟 Dataset Pointer。物理 UNIQUE KEY 为 Claim 四元组，不是 `pay_ssn`。本切片未新建任务、未改业务代码。

| # | 项 | 结果 |
|---|---|---|
| 8 | 同一 Claim / 同一已发布 ODS 输入执行两次 | PASS：Executor 输出字节相同；Writer 第二次 `write` 次数为 0；Manifest `rowCount=1` |
| 9 | 原支付引用重复查找 | PASS：两次 `original_dataset_version_id` / Claim 身份一致 |
| 10 | 任务结果幂等 | PASS：第二次 `DUPLICATE`，`task_accepted_execution_result` 仍 1 行，`SUCCEEDED` |
| 11 | 已发布 DWD Pointer 不被错误覆盖；ODS Pointer 隔离 | PASS：支付 ODS 夹具 rev **2**、订单 ODS 夹具 rev **7**、DWD 夹具 rev **1** 在错误 CAS 后均不变 |

本次未验证边界：

- 真实富友平台验签：`UNVERIFIED`。
- 本切片未重跑 Dev E2E，未查询共享 Dev Doris 当前事实行。
- Gateway `X-Api-Key` 公网入口未验证。
- XXL-JOB / Scheduler：不在范围；任务为手工创建。
)
