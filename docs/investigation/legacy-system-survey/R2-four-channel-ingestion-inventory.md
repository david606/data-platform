# R2：四渠道数据接入及处理清单

- 文档类型：调查记录（非权威）。证据时间 2026-12-25。
- 代码路径均相对 `trade-flow` 仓库根；行号取自 HEAD `2d56d39`。
- 「生产实测」列来自只读 MySQL / Doris 查询。

---

## 0. 结论先行

1. **四渠道接入不同构**。美团、京东、淘宝走统一模板 `ThirdpartyCallbackIngressTemplate`（验签 → Storage → 解析 → 来源事件 → 投递）；富智云在 `OrderController` / `PaymentController` 内**手写同一套步骤**，不实现 `ThirdpartyCallbackAdapter`。
2. **事件表不同**。富智云订单/支付写入 `trade_order_event` / `trade_payment_event`；其余三家写入 `trade_thirdparty_event`。
3. **验签算法四套**：美团 MD5(URL?排序参数+secret)；京东 MD5(secret+排序参数+secret) 大写，支持 AES 加密包；淘宝 MD5(排序 k=v 无分隔符 + secret) 大写；富智云 MD5(secret + 去掉 keySign 的原文)。
4. **消息版本编码三套语义**：美团/淘宝用 `时间戳*1000+rank`；京东用 `epochMillis*1000+tie`（独立 codec，不复用公共编码器）；富智云订单用 `rank*10^13+时间戳`、支付用**裸 epoch 毫秒**（无 rank）。
5. **富智云是唯一有「真实逐笔支付流水」的渠道**；美团/京东/淘宝的支付事实都是「订单级收款」一条 `PRIMARY` 行。

---

## 1. 渠道总览

| 维度 | 美团 | 京东 | 淘宝闪购 | 富智云/富友 |
|---|---|---|---|---|
| `SourceSystem` 编码 | 3 | 4 | 2 | 1 |
| `PlatformCode` | `MEITUAN` | `JD` | `TAOBAO` | `FZY` |
| 是否用统一模板 | 是 | 是 | 是 | **否**（手写内联） |
| 回调入口 | `POST /mt/{eventType}` | `POST /jd/djsw/{messageType}` | `POST /tb/acceptOrder` | `POST /order/store-push`、`POST /payment/store-push`、`POST /fzy/member_sync` |
| 报文格式 | form/query string（二次 URL 解码） | form + 内嵌 JSON（可 AES） | JSON（`message` 是 JSON 字符串） | JSON（内嵌 `keySign`） |
| 事件表 | `trade_thirdparty_event` | `trade_thirdparty_event` | `trade_thirdparty_event` | `trade_order_event` / `trade_payment_event` |
| 出站限流 | **无** | Redis 60s 冷却 + RPM 许可 | **无** | Redis 租约 + 500ms/1s 间隔 |
| 事实覆盖 | 订单/商品/优惠/支付/退款/退款商品 | 订单/商品/优惠/支付/退款/退款商品 | 同左 | 订单/商品/优惠/支付/**充值**/退款/退款商品 |
| 结算/账单 | 有（账单→结算科目） | 有 | 有 | 品牌入金（非结算科目） |
| 团购券核销 | 无 | 无 | 无 | **有**（独立原始查询同步） |
| 会员 | 无 | 无 | 无 | **有**（门店会员 + 品牌会员） |

---

## 2. 美团（`SourceSystem=3`）

### 2.1 入口

| 方法 | 路径 | 行为 |
|---|---|---|
| GET | `/mt/{eventType}` | 事件类型须在白名单，否则 HTTP 404；只记日志并返回 `{"data":"ok"}`，**不验签、不落库** |
| POST | `/mt/{eventType}` | 白名单校验；**空 body 直接返回 `{"data":"ok"}`**（美团 HEAD 后发空 POST 做连通性探测，见代码注释）；非空进入统一模板 |

证据：`trade-ingress/src/main/java/com/mtx/trade/ingress/controller/MeituanController.java:38-64`。

### 2.2 支持的事件类型（19 个）

`MeituanCallbackEventType`（`trade-ingress/.../thirdparty/meituan/MeituanCallbackEventType.java:18-52`）：

| 事件 | 含义 | 生产近 24h 条数（VERIFIED） |
|---|---|---|
| `managedCancelAndConfirmOrder` | 代运营订单确认/完成/取消 | 174,030 |
| `managedDeliveryStatus` | 代运营配送状态 | 349,312 |
| `mealAssessmentOperationPushUrl` | 出餐考核推送 | 110,984 |
| `mealDone` | 出餐完成 | 56,225 |
| `partiallyRefundedOrderManaged` | 代运营部分退款 | 762 |
| `shopInfoChanged` | 门店资料变更 | 33 |
| `shopBindInfoChanged` | 门店绑定变更 | 1 |
| 其余 12 个（`acceptedOrder`/`confirmedOrder`/`completedOrder`/`settledOrder`/`canceledOrder`/`fullyRefundedOrder`/`partiallyRefundedOrder`/`orderInfoChanged`/`thirdDeliveryStatus`/`thirdDeliveryShopStatus`/`deliveryToSelfDelivery`/`orderDeliveryStatus`） | 传统订单/配送/退款回调 | 近 24h **0 条**（代码注释亦记录「截至 2026-09-03 未观察到」） |

> 这是重要事实：美团生产实际只用**代运营**事件族（`managed*` + `meal*`）。传统 `confirmedOrder`/`completedOrder` 白名单存在但无流量。

### 2.3 验签

- 算法：`MD5(公网回调URL + "?" + 排序后的 k=v 拼接 + appSecret)`，小写 hex，比较时忽略大小写。
- 签名基串必须用**第三方实际请求的公网 URL**（由 `callbackBaseUrl` + endpoint 拼接），不能用内部 context-path。
- 时间戳偏移容忍 **±600 秒**。
- 密钥来源：`trade_thirdparty_config` 按报文 `app_id` 查 `MEITUAN` 行；报文 `app_id` 必须等于配置 `appId`。
- 失败响应：`{"data":"400"}`；其他失败 `{"data":"err"}`。

证据：`MeituanSignVerifier.java:26-54`、`MeituanCallbackAdapter.java:34-36,72,120-156`。

### 2.4 报文与业务对象

- 报文：`application/x-www-form-urlencoded` 形态的扁平串，**每个值 URL 解码两次**（`MeituanCallbackPayloadCodec.decode` → `MeituanUtils.parseQueryStringRaw`）。
- 生产实样（只列非 PII 字段，取自 Storage 分片 18，`storageId=394519666040782848`）：

```text
order_id=1902446550014136430  status=2  payType=2  ctime=1798127984  utime=1798127984
total=29.14  originalPrice=52.34  shippingFee=5.0  delivery_time=1798157400
oneOneUrgentDelivery=0  oneOneUrgentDeliveryTag=0  actual_logistics_type=0  pre_logistics_type=1
sqtOrder=2  timestamp=1798128018  dinners_number=88  app_id=10292  app_poi_code=1853590
day_seq=3  wm_order_id_view=1902446550014136430  op_type=0  pick_type=0
（另含 wmAppOrderFoods / activity / poiReceiveDetail 三个 JSON 字符串字段，长度 2952 / 1012 / 1695）
```

- `source_object_id`：事件枚举声明的指针（订单类 `/order_id`，门店类 `/app_poi_code`）。
- `third_event_key`：`MEITUAN:<事件类型大写>:<appId>:<sig 大写>`。
- `message_version`：`normalize(timestamp) * 1000 + rank`；`normalize` 在时间戳 < 10^10 时视为秒并乘 1000。rank 规则见 §2.5。

### 2.5 消息版本与 Domain rank（关键业务语义）

`MeituanComparableVersionRules`（`trade-ingress/.../meituan/MeituanComparableVersionRules.java:16-45`）：

| 事件 | Domain | 时间字段 | 状态字段 → rank |
|---|---|---|---|
| `managedCancelAndConfirmOrder` | ORDER | `utime` | `status`: 2→20, 4→40, 8→80, 9→90 |
| `managedDeliveryStatus` | DELIVERY | `time` | `logistics_status`: 0→0, 5→5, 10→10, 15→15, 20→20, 40→40, 100→100, **200→1** |
| `mealAssessmentOperationPushUrl` | FULFILLMENT | `update_time` | `food_done_status/on_time_status`: `1/2`→10, `2/0`→20, `2/1`→21, `3/2`→19 |
| `partiallyRefundedOrderManaged` | REFUND_FLOW | `ctime` | `notify_type`: part→10, agree/reject/cancelRefund→20 |
| `partiallyRefundedOrder` | 固定 rank 20 | 传输 `timestamp` | — |
| `fullyRefundedOrder` | 固定 rank 30 | 传输 `timestamp` | — |
| 其他 | rank 0 | 传输 `timestamp` | — |

未登记的状态值 → 抛 `BusinessException("美团<domain>版本规则未登记状态")`，事件不会静默降级。

> `logistics_status=200`（配送异常）rank 被设为 1，刻意低于 0：允许「异常后恢复」用同时间戳覆盖。这是代码里可读到的设计意图。

### 2.6 出站查询客户端

| 类 | 官方接口 | 用途 | 限流 |
|---|---|---|---|
| `MeituanOrderDetailApiClient` | `/api/v1/order/getOrderDetail`、`/api/v1/wm/bill/list` | 订单详情、单店日账单页 | 无 |
| `MeituanPoiApiClient` | `/api/v1/poi/getids`、`/api/v1/poi/mget`、`/gw/api/v1/food/listAll` | 门店发现、门店详情（单次 ≤20 店）、商品目录 | 无 |
| `MeituanOrderRefundApiClient` | `/gw/api/v1/order/getBatchOrderRefundInfo` | 批量退款实例（单次 ≤20 单） | 无 |
| `MeituanPartRefundFoodsApiClient` | `/api/v1/order/getPartRefundFoods` | 当前可退商品 | 无 |

账号策略：优先 `appIdQuery/appSecretQuery`，仅在明确 803/806「目标不存在」时回退 `appId/appSecret`；账单使用第三组 `appIdBillQuery/appSecretBillQuery`。

---

## 3. 京东（`SourceSystem=4`）

### 3.1 入口

| 方法 | 路径 | 行为 |
|---|---|---|
| POST | `/jd/djsw/{messageType}` | `consumes=form-urlencoded`；**无事件类型白名单**，未知类型被「留存但不分析」；空 body 因模板先执行 `requirePayload` 而返回重试响应 `{"code":"-10000"}` |
| POST | `/jd/acceptToken` | 授权 Token 入库，不是业务回调 |

证据：`JdController.java:40-76`。

### 3.2 支持的回调类型（22 个）

`JdCallbackContractType`（`trade-ingress/.../jd/JdCallbackContractType.java:9-41`）：

| 分组 | 类型 | 是否进入分析 |
|---|---|---|
| 订单 | `newOrder`(32000→100)、`lockOrder`(20010→110)、`userCancelOrder`(20020→120)、`applyCancelOrder`(20030→130)、`venderAuditApplyCancelOrder`(20031/20032)、`orderInfoChange`(1→150)、`deliveryOrder`(33040→160)、`pickFinishOrder`(2→170)、`finishOrder`(33060→220)、`orderAdjust`(33080→230)、`orderAccounting`(330901→240) | 是（触发查询） |
| 配送 | `pushDeliveryStatus`（12 个状态码 → 200..211，`failType` 参与状态键） | 是 |
| 售后 | `newApplyAfterSaleBill`(10→300)、`newAfterSaleBill`(30/90/110→301)、`afterSaleBillStatus`(27 个状态→302) | 是（走 AFS 原包，**不是**订单双查询） |
| 仅留存 | `orderFinish`、`brandCreated`、`categoryInfoOper`、`djManageReason`、`newSku`、`updateSku`、`storeCrud` | 否（`ties` 为空 ⇒ `queryTrigger()==false`） |

生产近 24h 条数（VERIFIED）：`pushDeliveryStatus` 51,783、`categoryInfoOper` 22,171、`newOrder` 8,680、`pickFinishOrder` 8,537、`deliveryOrder` 8,474、`finishOrder` 8,457、`orderFinish` 8,457、`msChatMessage` 607、`afterSaleBillStatus` 234、`newApplyAfterSaleBill` 93、`newAfterSaleBill` 66、`orderInfoChange` 24。

### 3.3 验签

- 算法：`MD5(appSecret + 排序后 k=v 拼接 + appSecret)`，**大写** hex，`MessageDigest.isEqual` 比较。
- 支持 `encrypt_jd_param_json`：AES/CBC/NoPadding，key = appSecret 前 16 字符，IV = 后 16 字符，Base64 解码。
- **无时间戳偏移校验**（与美团不同）。
- 密钥来源：按报文 `app_key` 从 `trade_thirdparty_config` 精确查 `JD` 行（JSON 内 `appKey` 匹配）。
- **验签失败返回成功 ACK**（刻意如此：避免京东重推，但不落 Storage、不建事件）。

证据：`JdCallbackSignatureVerifier.java:26-29,78-104,119-168`、`JdCallbackAdapter.java:147-151`。

### 3.4 业务对象与版本

- `source_object_id`：契约声明的字段（订单类 `billId`，配送类 `orderId`，门店类 `storeId`）。
- `third_event_key`：`SHA-256(type|appKey|objectId|occurrenceTime[|state])`，前缀 `JD:V1:`（订单）/ `JD:AFS:V1:`（售后）/ `JD:CAP:V1:`（仅留存）。
- `message_version`：`epochMillis(业务时间, Asia/Shanghai) * 1000 + tie`。**使用独立 codec `JdCallbackMessageVersionCodec`，不复用公共 `ComparableMessageVersionCodec`**。
- 仅留存事件：`message_version = 0`，`source_object_id` = 事件键本身。

### 3.5 出站查询与限流

| 类 | 接口 | 用途 |
|---|---|---|
| `JdOrderApiClient` | `order/es/query`、`oassBussService/queryOassBussMoney`、`bill/orderShoudSettlementService`、`afs/getAfsSeriveOrderList`、`afs/getAfsService`、`afs/getServiceLogInfo` | 订单详情、金额拆分、应结金额、售后列表/详情/日志 |
| `JdShopApiClient` | `store/getStationsByVenderId`、`storeapi/getStoreInfoByStationNo`、`settlement/searchBillOrder` | 门店列表/详情、账单页 |
| `JdGoodsApiClient` | `PmsOpenSkuMainService/queryStoreSkuInfoList`、`pms/OpenSpuService/querySpuInfoList`、`PmsCaterPackageService/getPackageInfoByOuterSpuId` | SKU / SPU / 套餐 |

两套独立限流：
1. `JdOrderQueryCooldown`：平台返回 `10032`（限频）后，按 `appKey + 接口` 写 Redis 60 秒冷却；每次调用前读 TTL，有冷却则延期。
2. `JdShopQueryPermit`：按 `appKey + 官方路径` 的 RPM 换算最小间隔（`ceil(60000/rpm)` ms），`SET NX PX` 抢占。RPM 配置：门店列表 10、门店详情 30、SKU 30、SPU 30、套餐 30（`trade-ingress-thirdparty.yaml`）。

其他约束：AFS 列表硬上限 200 行、响应体上限 2 MiB、`Redirect.NEVER`。

---

## 4. 淘宝闪购（`SourceSystem=2`）

### 4.1 入口

| 方法 | 路径 | 行为 |
|---|---|---|
| GET | `/tb/acceptOrder` | 无条件返回 `{"message":"ok"}`（连通性探测） |
| POST | `/tb/acceptOrder` | 先做**非验签**的事件类型预过滤：`type` 为数字且映射到 `UNKNOWN` → 直接返回 `{"message":"ok"}`，不进 Storage；空 body/非 JSON 放行到模板，最终因 `requirePayload` 返回 `{"message":"fail."}` |

证据：`TaobaoController.java:30-41`、`TaobaoCallbackAdapter.java:52-70`。

### 4.2 支持的事件类型（51 个 + `UNKNOWN`）

`TaobaoEventType`（`trade-common/.../thirdparty/taobao/TaobaoEventType.java`）：

| 分组 | 码 |
|---|---|
| 订单/接单/取消 | 12 商户接单、14 订单被取消、15 置为无效、17 强制无效、18 订单完结 |
| 取消流程 | 20 用户申请取消、21 用户取消取消单、22 餐厅拒绝、23 餐厅同意、24 用户申请仲裁、25 客服同意、26 客服拒绝 |
| 退单流程 | 30 用户申请退单、31 用户取消退单、32 餐厅拒绝、33 餐厅同意、34 申请仲裁、35 客服同意、36 客服拒绝、37 自动退单成功、38 自动退单失败、39 商家部分售中退 |
| 配送 | 51..76（待分配配送商 → 系统异常，共 26 个） |
| 其他 | 217 订单生效、223 预订单备餐提醒、233 预订单修改时间 |

生产近 24h 条数（VERIFIED，前 10）：52→34,244、55→33,303、53→33,153、54→31,788、18→31,785、217→31,768、12→31,741、51→31,577、56→31,566、223→3,705。

### 4.3 验签

- 算法：`MD5(TreeMap 排序后 key=value 无分隔符拼接 + appSecret)`，大写 hex。
- 嵌套对象用 `value.toString()` 参与签名。
- **无时间戳偏移校验**。
- 密钥来源：按报文 `appId` 查 `TAOBAO` 配置；`sandbox=true` 时用 `testSecret`。

证据：`TaobaoSignVerifier.java:43-60,89-101`。

### 4.4 业务对象与版本

- 报文：JSON 对象，`message` 字段是 **JSON 字符串**，须再解析为对象。
- `source_object_id`：217 用 `message.id`，其余用 `message.orderId`。
- `third_event_key`：`TAOBAO:<type>:<appId>:<signature>`。
- `message_version`：`normalize(timestamp)*1000 + rank`，rank 为 1..6（配送类 51-56 阶段序），其余 0。

### 4.5 出站查询

`ElemeApiClient`（基于饿了么 OpenAPI SDK）：`getOrder`、`queryRefundFoodInfos`、`getShop`、`getItem/batchGetItems/queryItems`、`queryBranchOrdersNew`（分店明细）、`queryBranchBillsNew`（分店汇总）、`queryBalanceLog`（余额流水）。

- **无显式限流**；仅有 Token 缓存（最多 1 天或到期前 1 分钟）与 12 小时定时刷新（`ElemeTokenRegistry`，带 Redis 锁）。
- 生产账单应用 appId 硬编码 `99515203`。

---

## 5. 富智云 / 富友（`SourceSystem=1`）

### 5.1 入口（三处，均不实现统一 Adapter）

| 方法 | 路径 | 行为 |
|---|---|---|
| POST | `/order/store-push` | 订单推送；手写流水线（验签→Storage→解析→事件→投递→会员余额回查副作用） |
| POST | `/payment/store-push` | 支付推送；同一套手写流水线 |
| POST | `/fzy/member_sync` | 会员变更通知；**不验签、不落 Storage、不建事件**，只向 Kafka `fuiouStoreMemberRefresh` 发布回查条件 |

证据：`OrderController.java:43,88`、`PaymentController.java:40,85`、`FzyController.java:25,43-63`。

> 富智云回调若 body 为空，`@RequestBody String` 为必填，会由 Spring 抛 `HttpMessageNotReadableException` → 默认 400。模块内唯一的 `@RestControllerAdvice` 只处理 `StorageContentExpiredException`，因此**没有富智云专属的空 body 响应**。

### 5.2 支持的事件类型

没有枚举，靠报文字段区分：

- 订单推送：`pushType=1`（支付成功）、`pushType=3`（退款）。其他值 → `BusinessException("富友报文事件键、推送类型或消息版本格式错误")`。
- 支付推送：无类型门禁，要求 `paySsn` + `payTm`，`orderNo` 可选。

### 5.3 验签

- 算法：`MD5(secret + 去掉 keySign 字段后的原文)`，小写 hex，忽略大小写比较。
- 「去掉 keySign」是**文本级**操作：主路径用正则定位 `"keySign":"<32 hex>"` 并从原文中切除；回退路径用 Jackson 流式解析定位字符偏移，切除字段与相邻一个逗号。其余空白、字段顺序、编码完全保持原样。
- **无时间戳偏移校验**（报文内没有签名时间戳）。
- 密钥来源：从报文 `mchntCd` 解析 `FZY` 配置的 `callback.secret`。
- 失败响应：`{"resultCode":"999999","resultMsg":"verify sign failed.; requestId=..."}`。

证据：`FuiouSignUtils.java:23-52`、`FuiouAccountConfigResolver.java:21-43`。

### 5.4 业务对象与版本（四渠道中最特殊）

| 项 | 订单推送 | 支付推送 |
|---|---|---|
| `source_object_id` | `orderNo`（可空） | `orderNo`（可空） |
| `third_event_key` | **`keySign` 原值，无前缀、无命名空间** | **`paySsn` 原值** |
| `message_version` | `rank * 10^13 + normalize(recUpdTm)`；`pushType=1`→rank 10，`pushType=3`→rank 20 | **裸 epoch 毫秒**（`payTm` 按 `Asia/Shanghai` 解析），无 rank |
| 幂等键 | `(source_system, third_event_key, message_version)` | `(source_system, third_event_key)` **不含版本**；同键不同报文 → `PAYMENT_PAYLOAD_CONFLICT` 硬失败 |

> 因为富智云不复用 `ThirdpartyEventKey`，其事件键在四渠道中唯一没有平台命名空间。这是接入侧的实质差异，不是风格差异。

### 5.5 出站查询与限流

| 类 | 用途 |
|---|---|
| `FuiouHttpClient` + `FuiouService` | 门店资金账户、账户入金、品牌入金、失败推送记录、订单/支付重放（HMAC-SHA256 签名） |
| `FuiouSaasHttpClient` | 商品目录、门店清单、对账门店页、外卖授权、CRM 会员分页/单查/余额、券核销报表（`X-Token-Secret` 签名） |

限流 `FuiouRequestLimiter`：两个 Redis 键（恢复请求 / SaaS 请求），Lua `SET NX PX` 抢占并返回剩余 PTTL；等待方最多轮询 30 秒。恢复请求间隔 500ms，SaaS 请求完成后转 1 秒冷却。

定时恢复：`FuiouRecoveryPushScheduled` 每整点 07:00–23:00 扫描当天失败推送，每日 02:00 独立扫描历史；每轮批量 100、最多 200 页、6 次查询重试（5 秒线性退避），并带 `@ClusterScheduled` + 自续期 Redis 锁。

---

## 6. 统一接入模板的实际步骤（VERIFIED）

`ThirdpartyCallbackIngressTemplate.ingest(adapter, rawBody, endpoint, routeEventType)`（`trade-ingress/.../service/ThirdpartyCallbackIngressTemplate.java:55-155`）：

| # | 步骤 | 行为 | 失败后果 |
|---|---|---|---|
| 0 | 生成 `requestId`(UUID32) + payload SHA-256 | — | — |
| 1 | `requirePayload` | 空/空白 body → `BusinessException(PARAM_INVALID)` | 返回 `failureResponse()` |
| 2 | `adapter.verify(context)` | 平台验签 | `ThirdpartySignatureException` → `badSignatureResponse()`；其他异常 → `failureResponse()` |
| 3 | Storage 写入 | `storageId + payloadSha256` | 同上 |
| 3b | 京东专用校验 | Storage 摘要必须等于请求摘要 | `IllegalStateException` |
| 4 | `adapter.parseEvent` | 产出事件类型、对象 ID、事件键、消息版本 | 同上 |
| 5 | 落来源事件 | `trade_thirdparty_event`（或富智云两表） | 同上 |
| 6 | 投递 | Kafka（+ fallback） | 同上；**来源事件已提交，平台重推会复用** |
| 7 | 返回成功响应 | 各渠道不同 | — |

**关键设计**：Storage 写在解析之前。解析失败的真实报文仍由失败审计通过 `storageId + payloadSha256` 引用，不会变成无引用孤儿数据（类注释明确说明）。

### 6.1 失败审计

`trade_event_ingest_failure_log` 覆盖 5 个阶段：`SIGNATURE_VERIFY`、`STORAGE_PERSIST`、`EVENT_FIELD_PARSE`、`EVENT_PERSIST`、`KAFKA_PUBLISH`；以 `request_id + payload_sha256` 与服务日志关联。生产现有 3,655 条。

### 6.2 各渠道响应语义对照

| 场景 | 美团 | 京东 | 淘宝 | 富智云 |
|---|---|---|---|---|
| 成功 | `{"data":"ok"}` | `{"code":"0","msg":"success"}` | `{"message":"ok"}` | `{"resultCode":"000000","resultMsg":"成功"}` |
| 验签失败 | `{"data":"400"}` | **成功 ACK**（不落库） | `{"message":"400"}` | `{"resultCode":"999999"}` |
| 其他失败 | `{"data":"err"}` | `{"code":"-10000","msg":"business retry"}` | `{"message":"fail."}` | `{"resultCode":"999999"}` |
| 空 body | `{"data":"ok"}`（不进链路） | 重试响应 | `{"message":"fail."}` | Spring 400 |

> 京东「验签失败返回成功」是刻意的：避免平台持续重推，同时保证不产生任何事实。这条与「所有失败都要重试」的直觉相反，属于必须继承的业务规则。

---

## 7. 生产实测：各渠道来源事件量（VERIFIED）

### 7.1 全量（截至 2026-12-25 15:04）

| 表 | 渠道 | 全量条数 | 最早 `received_time` | 最新 `received_time` |
|---|---|---|---|---|
| `trade_thirdparty_event` | 美团(3) | 38,723,319 | 2026-08-22 15:00:01 | 2026-12-25 15:04:31 |
| `trade_thirdparty_event` | 淘宝(2) | 19,608,854 | 2026-08-05 16:47:00 | 2026-12-25 15:04:26 |
| `trade_thirdparty_event` | 京东(4) | 6,621,425 | 2026-09-02 11:29:21 | 2026-12-25 15:04:28 |
| `trade_order_event` | 富智云(1) | 21,100,469 | 2026-07-27 18:47:20 | 2026-12-25 15:04:20 |
| `trade_payment_event` | 富智云(1) | 21,284,993 | 2026-07-27 18:47:38 | 2026-12-25 15:02:45 |
| `trade_source_query_event` | 淘宝(2) | 2,147,664 | 2026-08-20 17:33:29 | 2026-12-25 15:03:54 |
| `trade_source_query_event` | 美团(3) | 3,998,675 | 2026-10-11 06:59:04 | 2026-12-25 15:04:29 |
| `trade_source_query_event` | 京东(4) | 6,721,300 | 2026-10-06 16:43:57 | 2026-12-25 15:04:05 |

由此可读出三条事实：

1. **接入时间线**：富智云最早（2026-07-27），淘宝次之（08-05），美团 08-22，京东最晚（09-02）。主动查询能力上线更晚——淘宝 08-20，京东 10-06，美团 10-11。
2. **`trade_source_query_event` 没有富智云行**：富智云的补查（订单/支付精确重放）不经过统一 Query Event 表，走的是 `trade_order_event` / `trade_payment_event` 的索引重读。这与 R1「富智云接入不同构」的结论一致。
3. **京东的查询事件（672 万）超过其回调事件（662 万）**：因为每笔新订单固定发两次查询（详情 + 金额拆分），查询侧写入量必然大于回调侧。

### 7.2 当日增量（2026-12-25 00:00 起）

| 表 | 渠道 | 条数 |
|---|---|---|
| `trade_thirdparty_event` | 美团(3) | 334,961 |
| `trade_thirdparty_event` | 淘宝(2) | 145,173 |
| `trade_thirdparty_event` | 京东(4) | 68,861 |
| `trade_order_event` | 富智云(1) | 115,942 |
| `trade_payment_event` | 富智云(1) | 116,770 |

主动查询事件按类型（近 24h）：

| 渠道 | 查询类型 | 条数 |
|---|---|---|
| 美团 | `ORDER_DETAIL` | 173,333 |
| 美团 | `REFUND_DETAIL` | 1,145 |
| 淘宝 | `ORDER_DETAIL` | 31,768 |
| 淘宝 | `REFUND_FOOD_SNAPSHOT` | 510 |
| 京东 | `AMOUNT_SPLIT` | 71,562 |
| 京东 | `ORDER_DETAIL` | 71,551 |
| 京东 | `SETTLEMENT_AMOUNT` | 8,457 |
| 京东 | `JD_AFS_INSTANCE_SNAPSHOT` | 295 |

> 观察：京东的 `AMOUNT_SPLIT` 与 `ORDER_DETAIL` 条数几乎 1:1，印证「每笔新订单固定发两次查询」的设计；美团 `ORDER_DETAIL` 量级最大，因为「回调缺价格/优惠即补拉」。

### 7.3 表分离的交叉验证与一条索引事实

对同一笔美团订单（`1902446550014136430`）分别查两张事件表：

| 查询 | 结果 | 结论 |
|---|---|---|
| `trade_thirdparty_event WHERE source_system=3 AND source_object_id='1902446550014136430'` | **11 行**（`managedCancelAndConfirmOrder` 3、`managedDeliveryStatus` 6、`mealAssessmentOperationPushUrl` 2） | 美团事件落在 `trade_thirdparty_event` |
| `trade_order_event WHERE source_object_id='1902446550014136430'`（不带 `source_system`） | **0 行** | 该表只装富智云订单事件，与渠道无交集 |

这组正/负证据共同确认了「美团与富智云不共用事件表」，比单看代码更直接。

同一查询还暴露一条索引事实：`trade_order_event` 的索引为 `PRIMARY(id)`、`uk_event_version(source_system, third_event_key, message_version)`、`uk_raw_id(raw_id)`、`idx_backfill_source_object_version(source_system, source_object_id, ...)`、`idx_backfill_source_route_page(source_system, route_bucket, received_time, id)`、`idx_received_time_id(received_time, id)`。**`source_object_id` 不是任何索引的前导列**，因此「只按订单号查」会全表扫描 2110 万行（本次耗时 65 秒）。凡按订单定位事件的路径都必须带 `source_system`，否则性能不可接受。

---

## 8. 平台配置存储（VERIFIED）

`trade_thirdparty_config`，主键语义为 `platform_code + platform_app_id`，**不含 `brand_id`**。生产 4 行（每平台 1 行）：

| 平台 | `platform_app_id` | `third_config` 的 JSON 键（只列键名，不含值） |
|---|---|---|
| FZY | 商户号 | `saas`, `callback`, `fuzhiyun` |
| TAOBAO | 应用 appKey | `appKey`, `sandbox`, `testKey`, `appSecret`, `appKeyBill`, `testSecret`, `appSecretBill`, `platformAppIdBill` |
| MEITUAN | 应用 appId | `appId`, `appName`, `appSecret`, `apiBaseUrl`, `appIdQuery`, `appIdBillQuery`, `appSecretQuery`, `callbackBaseUrl`, `appSecretBillQuery` |
| JD | **`venderId`（不是 appKey）** | `appKey`, `venderId`, `appSecret` |

- 读取缓存：进程内 `ConcurrentHashMap`，成功加载后缓存 **30 分钟**；无 DB 触发失效，只能等 TTL 或重启。
- 京东特殊：物理键是 `venderId`，按 `appKey` 查需要额外 SQL 匹配 JSON；两者必须指向同一行且 JSON 快照一致，否则拒绝。
- 品牌与账号的绑定关系**不在 Ingress**，在 Analytics 的 `dim_brand_thirdparty`（生产 4 行：FZY/JD/MEITUAN/TAOBAO 各 1）。

### 8.1 多凭据对（同一平台三套密钥）

配置里存在**同平台多组凭据**，用途严格分离，混用会导致平台侧鉴权失败或查不到数据：

| 平台 | 凭据对 | 用途 | 选择规则 |
|---|---|---|---|
| 美团 | `appId/appSecret` | 回调验签 | 按报文 `app_id` 精确匹配 |
| 美团 | `appIdQuery/appSecretQuery` | 订单详情、退款、门店、商品查询 | 优先使用；仅在明确 803/806「目标不存在」时回退 `appId/appSecret` |
| 美团 | `appIdBillQuery/appSecretBillQuery` | 日账单 | 独立第三组；两组都缺失时回退 `queryAccount()`，只设一组则报错 |
| 淘宝 | `appKey/appSecret` | 回调验签、常规查询 | `sandbox=true` 时改用 `testSecret` |
| 淘宝 | `appKeyBill/appSecretBill/platformAppIdBill` | 分店账单/汇总/余额流水 | 三者须同时存在且非空白，`platformAppIdBill` ≤128 字符 |

> 美团「三套凭据」是生产必需而非冗余：查询账号与回调账号在平台侧权限不同，回退条件被限制为「明确目标不存在」，避免因限频或权限错误误切账号。

### 8.2 内部查询端点的鉴权缺口

Ingress 暴露了大量 `/internal/**` 端点，但**并非全部签名保护**。按本次代码核验，以下端点为**无签名**：

| 端点 | 渠道 | 用途 |
|---|---|---|
| `GET /internal/meituan/catalog/shop-ids\|shops\|foods` | 美团 | 官方门店/商品探针 |
| `POST /internal/meituan/pickup/order-detail` | 美团 | 订单详情补查（另一个带签名的 `/capture` + `/accept` 才受保护） |
| `POST /internal/meituan/pickup/refund-detail` | 美团 | 退款详情补查 |
| `GET /internal/taobao/catalog/*`（7 个） | 淘宝 | 门店/商品探针 |
| `POST /internal/taobao/pickup/order-detail` | 淘宝 | 订单详情补查 |
| `GET /internal/fuiou/goods/list`、`GET /internal/fuiou/shops/list` | 富智云 | 商品/门店查询 |
| `POST /event/ack`、`POST /event/batch-ack` | 通用 | **直接把 `trade_order_event` / `trade_payment_event` 的 `acked` 从 0 翻到 1** |

其中 `POST /event/ack` 风险最高：它是富智云事件「已接管」的唯一标记，无签名意味着任何能访问端口的调用方都能把未处理的事件标记为已接管，使其不再被 Analytics 处理。这是一条**现存系统已存在的缺陷**，记录在此供后续架构设计参考。

---

## 9. 四渠道共性与差异（结论）

### 9.1 共性

1. 都走「验签 → 原文留存（双键）→ 来源事件 → 投递」的可靠接入骨架，原文是唯一事实来源。
2. 都使用「第三方业务版本」而非本地时间判断事件新旧；`event_id` 只用于追踪和稳定分页。
3. 都对「重复收到同一正文」做了幂等：Storage 复用双键并刷新接收时间，来源事件按唯一键冲突处理。
4. 都区分「正式事件」与「仅留存事件」：京东的 `CAP` 前缀、淘宝的 `UNKNOWN` 预过滤、美团的白名单外 404、富智云的 `pushType` 白名单，本质相同。
5. 出站查询结果都**不直接改事实**，而是先落 Query Event / 原包，再由 Analytics 裁决。

### 9.2 差异（按对后续架构的影响排序）

| 差异 | 影响 |
|---|---|
| 富智云无统一 Adapter、无事件键命名空间、支付版本无 rank | 若做统一接入抽象，富智云是唯一需要「适配器例外」的渠道 |
| 富智云有真实逐笔支付流水；其余三家只有订单级收款 | 支付/对账类指标无法跨渠道同构，见 R5 |
| 京东双查询（详情 + 金额拆分）强绑定 | 任何「一次查询出一份事实」的抽象都不成立 |
| 京东 AFS 售后原包与订单查询完全分离 | 退款事实的血缘与订单不同源 |
| 美团生产只用代运营事件族 | 传统事件分支是「代码存在但无流量」，不能按代码量估算能力 |
| 淘宝 217 是唯一的订单生效锚点 | 无 217 的退款事件无法独立成立 |
| 限流能力不均（仅京东、富智云有） | 统一调度/配额设计必须允许「无限流渠道」 |

---

## 10. 本次未能确认（UNKNOWN）

| # | 项 | 原因 |
|---|---|---|
| U-1 | 美团 `acceptedOrder` 等传统事件是否真的从未到达（除「近 24h 为 0」外） | 只查了近 24h；历史全量未统计（表 6416 万行，全表 group by 成本高） |
| U-2 | 京东 `msChatMessage` 的实际处理路径 | 只确认它被留存并转发 Kafka，未追其下游消费者 |
| U-3 | 淘宝 `223`/`233` 预订单事件的实际事实产出 | 只确认事件类型存在与生产有流量，未逐条核对映射结果 |
| U-4 | 富智云 `/fzy/member_sync` 在生产的调用量 | 该入口不落库，无计数可查 |
| U-5 | 各渠道验签密钥是否与平台侧一致 | 无法验证真实密钥，只能验证算法自洽 |
