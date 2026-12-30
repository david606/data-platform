# 淘宝闪购 217 接入契约与实施边界

- 文档类型：业务接入权威文档（接入契约与当前实现边界）
- 主题归属：`docs/integration/`
- 权威性：权威。调查证据见 [PE-40 淘宝闪购协议与报文完整性审查](../investigation/production-evidence/40-taobao-shangou-protocol-and-payload-audit.md)，该调查记录不是本契约。
- 维护责任：工程负责人。回调路径、验签、ACK、字段或实现范围变化时必须同步本文。
- 适用范围：Developer Edition 观察级 ODS。不是淘宝普通电商交易消息，也不是 51 类通知全量迁移。

## 1. 已核验业务含义

旧系统 `TaobaoEventType.TYPE_217` 的中文说明是「订单生效，店铺可以看到新订单」。217 是旧系统唯一的订单生效锚点。本切片保存这一次来源通知的观察事实，不推导订单状态，不生成支付或商品事实。
订单详情由独立查询任务调用 `OrderService.getOrder` 写入另一张 ODS，见 §7。

证据等级：类型含义与接入行为来自旧 `trade-flow` 代码（`VERIFIED_CODE`）。仓库内没有脱敏真实 217 JSON（`NOT_FOUND`）。官方开放平台页面本轮未打开（`BLOCKED`）。

## 2. 回调协议

| 项 | 已核验规则 | 证据 |
|---|---|---|
| 方法与正文 | HTTP POST，JSON | 旧 `TaobaoController` / `TaobaoCallbackAdapter` |
| 外层字段 | `type`、`message`、`signature`、`appId`、`timestamp`、`requestId` | 同上 |
| `message` | 必须是 JSON 字符串，再解析为对象 | `TaobaoCallbackAdapter.parseMessage` |
| 217 订单号 | `message.id`，不是 `message.orderId` | `extractOrderId` |
| `shopId` | 旧接入层不把它列为 217 必填 | 旧接入测试报文可以只有 `message.id` |
| 时间 | 外层 `timestamp`；小于 `10_000_000_000` 按秒，否则按毫秒 | `ComparableMessageVersionCodec` |
| GET 探测 | 直接返回成功 ACK | 旧入口 |

本工程入口：`POST /internal/ingestion/taobao/callbacks/order-effective`。第一阶段接受 217 与退款通知 23/25/33/35/37/39。其它类型返回失败 ACK，不沿用旧系统「未知类型直接确认且不入库」，也不得 ACK 为已接入。

## 3. 验签

生产接入路径对包括 217 在内的已登记类型调用 `TaobaoSignVerifier.verifyByType12`，不调用同文件中未接入的 `verifyByType217`。

规则：

1. 去掉 `signature`。
2. 其余非空字段按 key 字典序拼接 `key=value`，无分隔符。
3. 值节点用 `asText()`，对象或数组用 `toString()`。
4. 末尾追加 `appSecret`。
5. UTF-8 MD5，大写十六进制。
6. 比较忽略大小写。

配置：`ingestion.taobao.app-secret` / `INGESTION_TAOBAO_APP_SECRET`。未配置且 `require-signature=true` 时失败关闭。

**证据边界**：实现正确性只由合成密钥测试证明。测试密钥验收不得描述为真实淘宝平台验签。真实平台验签为 `UNVERIFIED`。

## 4. ACK

始终 HTTP 200，按响应体判定：

| 结果 | 响应体 |
|---|---|
| 成功 | `{"message":"ok"}` |
| 验签失败 | `{"message":"400"}` |
| 其它失败 | `{"message":"fail."}` |

不套用美团 `{"data":"ok"}`。成功 ACK 只在 `IngestionEventService.ingest` 提交之后返回。

## 5. 当前实现范围

| 项 | 值 |
|---|---|
| sourceId | `taobao-shangou-order` |
| taskType | `TAOBAO_SHANGOU_ORDER_OBSERVATION` |
| ODS 表 | `ods_taobao_shangou_order` |
| datasetId | `dataset.example.taobao-shangou-order` |
| Storage Profile | `doris-example-taobao-shangou-order-v1` |
| 幂等键 | `sourceInstanceId=appId`，`sourceEventId={orderId}:217:{timestamp}` |

ODS 只保存已核实字段：`callback_type=217`、`order_id`、`source_app_id`、可空 `shop_id`、`request_id`、`source_event_at` 与输入溯源。一条有效 217 通知对应一条独立观察记录。

**2026-12-28 dev 验收**：合成 217 JSON 已跑通回调 → ACK → Ingestion → Worker → Doris ODS → Manifest → Validation → Publish → Data Service 按 `orderId` 查询；重复投递未产生第二条业务记录。该验收使用测试密钥，证据等级 `SYNTHETIC_TEST`，不得描述为真实淘宝平台验签。

## 5.1 Dev 验收证据定位

不另建淘宝长篇验收手册。本切片的 Dev E2E 证据与边界即上一节「2026-12-28 dev 验收」：范围仅 217 观察级 ODS，证据等级 `SYNTHETIC_TEST`。逐步命令若与当前代码不一致，以本契约 §2–§5 及 `TaobaoCallbackController` / `OdsTaobaoShangouOrderRow` 为准。真实平台验签见 §3，状态 `UNVERIFIED`。

## 6. 明确不做

- 51 类通知全量迁移。
- 取消、配送通知，以及上述六种以外的退款/其它通知类型。
- 逐笔退款 DWD、退款支付关联、退款业务宽表。
- 无 217 锚点退款通知的自动补偿（见 §8）。
- DWS、ADS 和业务指标。优惠、支付、退款 DWD 与统一四渠道订单事实。商品明细 DWD 见 §10。
- 把 217 通知当成完整订单或支付事实。
- 真实淘宝 OpenAPI 联调（当前 Token/getOrder/`queryRefundFoodInfos` 仅 Mock HTTP 验收，状态 `UNVERIFIED`）。

## 7. 订单详情主动查询观察 ODS

由 217 订单生效事件触发，与原始观察解耦。

| 项 | 值 |
|---|---|
| sourceId | `taobao-shangou-order-detail-query` |
| taskType | `TAOBAO_SHANGOU_ORDER_DETAIL_QUERY` |
| ODS 表 | `ods_taobao_order_detail_query` |
| datasetId | `dataset.example.taobao-order-detail-query` |
| Storage Profile | `doris-example-taobao-order-detail-query-v1` |
| 幂等键 | `sourceInstanceId=appId`，`sourceEventId` 与 217 相同 `{orderId}:217:{timestamp}` |

触发方式：217 `ingest` 成功后，同一回调处理再写入独立查询入站记录，成功 ACK 发生在两条记录都提交之后。查询执行失败走既有任务重试，不再改写已返回的 ACK。现有架构没有 Worker 写后自动建任务的通用钩子；查询任务不读取 217 ODS 行，`getOrder` 只需要 `order_id`。

查询客户端：OAuth `client_credentials` 取 Token，进程内缓存，到期前 60 秒刷新，getOrder 收到 401 后刷新并重试一次。`appKey/appSecret` 来自 `WORKER_TAOBAO_APP_KEY` / `WORKER_TAOBAO_APP_SECRET`，不写入代码或日志。自动化测试与 Dev E2E 使用 Mock HTTP，真实淘宝接口 `UNVERIFIED`。

Data Service 查询：`taobao-order-detail-queries.search`，按 `orderId` 精确过滤。不暴露 Doris 表直连。Pointer 与 `dataset.example.taobao-shangou-order` 相互独立。

**2026-12-29 Dev E2E**：本机 `java -jar` 七服务（非 Docker），合成 217 + 进程内 Mock Token/getOrder。闭环：217 ACK → 两条 ingestion 记录 → `TAOBAO_SHANGOU_ORDER_OBSERVATION` 与 `TAOBAO_SHANGOU_ORDER_DETAIL_QUERY` 均 SUCCEEDED → 独立 ODS 各 1 行 → Manifest → Validation PASSED → Publication。Data Service 按 `orderId` 查到 getOrder 原文；重复投递后 ingestion 与 Doris 仍各 1 行；查询结果发布后 217 Pointer 未变。证据等级 `SYNTHETIC_TEST`。真实淘宝 OAuth/`getOrder`：**UNVERIFIED**。

## 8. 退款商品累计快照查询（第一阶段）

由退款通知 23、25、33（餐厅同意退单）、35（客服仲裁同意退单）、37、39（商家部分售中退）触发，与 217 观察、getOrder 查询解耦。六种通知共用同一 `queryRefundFoodInfos` 查询链路，不另建查询体系。

| 项 | 值 |
|---|---|
| 入口 | 同一 `POST /internal/ingestion/taobao/callbacks/order-effective` |
| 订单号 | `message.orderId`，不得使用 217 的 `message.id` |
| sourceId | `taobao-shangou-refund-food-query` |
| taskType | `TAOBAO_SHANGOU_REFUND_FOOD_QUERY` |
| queryAction | `queryRefundFoodInfos` |
| ODS 表 | `ods_taobao_refund_food_query` |
| datasetId | `dataset.example.taobao-refund-food-query` |
| contractId / version | `example.taobao-refund-food-query` / **v2**（Compatibility 扩到 23/25/33/35/37/39 后 Digest 变化，v1 保留不覆盖；物理 `schemaVersion` 仍为 `ods-taobao-refund-food-query-v1`） |
| query | `taobao-refund-food-queries.search` **v2**（内嵌契约身份，与 contract v2 同步） |
| Storage Profile | `doris-example-taobao-refund-food-query-v1` |
| 幂等键 | `sourceInstanceId=appId`，`sourceEventId={orderId}:{type}:{timestamp}` |

**217 锚点**：只在 `ingestion_record` 中存在同订单、`source_id=taobao-shangou-order`、`record_status=ACCEPTED`、`source_event_id` 形如 `{orderId}:217:{timestamp}` 且载荷 `order_id` 匹配的记录时，才创建退款查询任务。217 入站在独立事务中提交，退款回调读已提交快照。并发下退款可能早于 217 提交：原文留存成功、正常 ACK、不创建查询任务，并记录 `TAOBAO_REFUND_QUERY_SKIPPED_NO_ORDER_ANCHOR`。**第一阶段没有无锚点补偿**，不得描述为已具备自动补偿。

查询失败走既有任务重试，不改写已经成功的通知 ACK。查询请求参数只有订单号。ODS 保存 `goodsList` 原文 JSON 与整包响应，不推导逐笔退款事实。Data Service 查询：`taobao-refund-food-queries.search`，按 `orderId` 精确过滤，只读已发布 Pointer。

**2026-12-29 Dev E2E（33/35/39；`DEV_E2E_ACCEPTED`；证据等级 `SYNTHETIC_TEST`）**：共享 Dev 基础设施（MySQL/Nacos/Doris `192.168.1.50`，Kafka `192.168.1.51`）；本机 `java -jar`（非 Docker）+ 进程内 Mock Token/`queryRefundFoodInfos`。先 217 再 33：ACK `{"message":"ok"}` → 独立 `taobao-shangou-refund-food-query` 入站 1 条 → `TAOBAO_SHANGOU_REFUND_FOOD_QUERY` SUCCEEDED → Dev Doris `ods_taobao_refund_food_query` 1 行（合成 `goodsList`）→ Manifest 登记 → Validation `PASSED` → Publication `COMMITTED` → Pointer revision **1**。Data Service `taobao-refund-food-queries.search` 按 `orderId` `totalRows=1`。重复 33 后 ingestion 仍 1 条。无 217 订单号 ACK 成功、`TAOBAO_REFUND_QUERY_SKIPPED_NO_ORDER_ANCHOR`、不建查询任务、Doris 0 行。217 仍同时写入独立 getOrder 入站（兼容）。真实淘宝 `queryRefundFoodInfos`：**UNVERIFIED**。

**2026-12-29 Dev E2E（补齐 23/25/37；`DEV_E2E_ACCEPTED` 至 Doris ODS；证据等级 `SYNTHETIC_TEST`）**：本机 `java -jar` 重启 ingestion/worker-runtime（非 Docker）+ 进程内 Mock Token/`queryRefundFoodInfos`。订单号 `80971803600232537`：先 217 再 23/25/37，ACK 均为 `{"message":"ok"}`；独立 `taobao-shangou-refund-food-query` 入站各 1 条且 `ACCEPTED`；`TAOBAO_SHANGOU_REFUND_FOOD_QUERY` 近窗 3 条 `SUCCEEDED`；Dev Doris `ods_taobao_refund_food_query` 三种 `trigger_notify_type` 各 1 行（合成 `goodsList`）。重复 23 后 ingestion 仍 1 条。无 217 订单号 `80971803600999023` ACK 成功、`TAOBAO_REFUND_QUERY_SKIPPED_NO_ORDER_ANCHOR`、查询入站 0、Doris 0 行。类型 12 ACK `{"message":"fail."}`。Data Service 当前 Pointer 仍为既有 revision **1**（2026-12-29 08:08 的 33 样本版本），按新订单号查询 `totalRows=0`，本轮未再提交 Write Intent/Publication。真实淘宝 `queryRefundFoodInfos`：**UNVERIFIED**。

## 9. 订单头 DWD（最小闭环）

手工任务 `taskType=DATA_TRANSFORM`，`inputRefs` 为
`data-transform://taobao-shangou-order-header/{orderId}`（version 为命令 JSON SHA-256）。
不新增渠道专属 taskType。

| 项 | 值 |
|---|---|
| 目标表 | `dwd_taobao_shangou_order_header` |
| datasetId | `dataset.example.dwd-taobao-shangou-order-header` |
| 查询 | `dwd-taobao-shangou-order-headers.search`，按 `orderId` |
| 关联规则 | 命令 `orderId`、已发布 217 ODS `order_id`（`message.id`）、已发布 getOrder ODS `order_id` 三者全等；217 `callback_type=217`；getOrder `query_action=getOrder` 且 HTTP `200` |
| 状态 | `raw_order_status` = getOrder JSON `status` 原文；映射规则 `GETORDER_STATUS_PASSTHROUGH`；证据 `UNVERIFIED` |
| 金额 | `total_price_cent` = getOrder JSON `totalPrice` 整数；单位记为分（`FEN`），官方单位 `UNVERIFIED`；口径 `GETORDER_TOTAL_PRICE_NOT_SETTLEMENT`，不是清算到账 |
| 读取边界 | 只读已发布 Manifest 成员（同富友/ADS），不走未发布 `ods-row://` |

缺少已发布 217 或有效 getOrder 时任务失败，不写 DWD 行。重复执行同一 Claim 由既有 Writer 幂等。真实淘宝 OpenAPI / 真实验签 **UNVERIFIED**。Dev 验收使用合成样本 + Mock HTTP，证据等级 `SYNTHETIC_TEST`。

**2026-12-30 Dev E2E（`DEV_E2E_ACCEPTED`；证据等级 `SYNTHETIC_TEST`）**：共享 Dev 基础设施；本机 `java -jar` 七服务（非 Docker）+ 进程内 Mock Token/getOrder。合成 217 `orderId=8097180360010136914` ACK `ok` → 已发布 217 ODS Pointer **3** 与 getOrder ODS Pointer **2**（Manifest schema v2、Validation `PASSED`、Publication `COMMITTED`）→ 手工 `DATA_TRANSFORM` `data-transform://taobao-shangou-order-header/{orderId}` SUCCEEDED → DWD Write Intent `071d28cdd6e9422dbb0d5347864672ad` Validation `PASSED` → Publication `publication-45bd83f36b0f4fea1cbbb0f9d7cc9d50` Pointer **1**。Data Service `dwd-taobao-shangou-order-headers.search` `totalRows=1`：`rawOrderStatus=valid`、`GETORDER_STATUS_PASSTHROUGH`、`totalPriceCent=12800`、`FEN`、`GETORDER_TOTAL_PRICE_NOT_SETTLEMENT`、`joinRule=ORDER_ID_EQUALS_217_AND_GETORDER`。重复 `DATA_TRANSFORM` 仍 `SUCCEEDED`。真实淘宝 OpenAPI / 真实验签：**UNVERIFIED**。

## 10. 订单商品明细 DWD（最小闭环）

手工任务 `taskType=DATA_TRANSFORM`，`inputRefs` 为
`data-transform://taobao-shangou-order-items/{orderId}`（version 为命令 JSON SHA-256）。
不新增渠道专属 taskType。

| 项 | 值 |
|---|---|
| 目标表 | `dwd_taobao_shangou_order_item` |
| datasetId | `dataset.example.dwd-taobao-shangou-order-item` |
| 查询 | `dwd-taobao-shangou-order-items.search`，按 `orderId` |
| 输入 | 仅已发布 getOrder ODS 与已发布订单头 DWD；不读取 217 原始观察行，不读取退款 ODS |
| 展开 | `groups[].items[]` 与套餐 `foodGroup[][]`；`subFoodGroupItem` 不展开 |
| 行类型 | `PRODUCT`、`PACKAGE_PARENT`、`PACKAGE_CHILD`、`PACKAGING` |
| 行键 | 主行优先 `uniqueId`，否则 `id:skuId:itemIndex`；子行 `父键:PACKAGE_CHILD:groupId:id:skuId` |
| 金额 | 保存源 JSON number 十进制值，单位 `SOURCE_JSON_NUMBER`，不转换为分；官方单位 `UNVERIFIED` |
| 套餐子项 | `PACKAGE_CHILD` 的 `line_amount`/`user_pay_amount` 强制 NULL，`owns_order_amount=false`，不计入订单金额 |
| 物理写入 | 一个 Claim 对应一个 ItemBatch 与 N 条物理行；Manifest `rowCount` 必须等于 N |

缺少已发布订单头或有效 getOrder、`groups` 缺失/非数组/展开为空、同 Claim 行键重复、非法金额、负数量或负价格、`DECIMAL(18,6)` 无法无损表示时任务失败。缺主行 `id` 时跳过该主行及其子项；全部跳过则失败。不保存商品名称。真实淘宝 OpenAPI / 官方字段与金额单位 **UNVERIFIED**。Dev 验收使用合成样本 + Mock HTTP，证据等级 `SYNTHETIC_TEST`。

**2026-12-30 Dev E2E（`DEV_E2E_ACCEPTED`；证据等级 `SYNTHETIC_TEST`）**：共享 Dev 基础设施；本机 `java -jar`（非 Docker）+ 进程内 Mock Token/getOrder。合成 217 `orderId=809718036012301230` ACK `ok` → 已发布 217 ODS Pointer **4** 与 getOrder ODS Pointer **3** → 订单头 `DATA_TRANSFORM` SUCCEEDED → Publication `publication-64377d8aa32cf451cb96215e3be83f47` Pointer **2** → 商品明细 `DATA_TRANSFORM` `data-transform://taobao-shangou-order-items/{orderId}` SUCCEEDED → Write Intent `023ed1368b0a4213972c86c629cf47a2` Manifest `rowCount=6`、Validation `PASSED` → Publication `publication-e62c3c9a3983914a8fdf262931a86570` Pointer **1**。Data Service `dwd-taobao-shangou-order-items.search` `totalRows=6`：1 条 `PACKAGE_PARENT`（`itemLineKey=syn-pkg-parent-1`，`lineAmount=12.5`，`ownsOrderAmount=true`）+ 5 条 `PACKAGE_CHILD`（`parentItemLineKey=syn-pkg-parent-1`，`lineAmount`/`userPayAmount` 为 NULL，`ownsOrderAmount=false`）。重复转换并发布后 Pointer **2**，查询仍 `totalRows=6`；该 Claim 物理行 6 条，Manifest `rowCount=6`。同订单退款 ODS 0 行。真实淘宝 OpenAPI / 真实验签：**UNVERIFIED**。
