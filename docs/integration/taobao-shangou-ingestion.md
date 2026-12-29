# 淘宝闪购 217 接入契约与实施边界

- 文档类型：业务接入权威文档（接入契约与当前实现边界）
- 主题归属：`docs/integration/`
- 权威性：权威。调查证据见 [PE-40 淘宝闪购协议与报文完整性审查](../investigation/production-evidence/40-taobao-shangou-protocol-and-payload-audit.md)，该调查记录不是本契约。
- 维护责任：工程负责人。回调路径、验签、ACK、字段或实现范围变化时必须同步本文。
- 适用范围：Developer Edition 观察级 ODS。不是淘宝普通电商交易消息，也不是 51 类通知全量迁移。

## 1. 已核验业务含义

旧系统 `TaobaoEventType.TYPE_217` 的中文说明是「订单生效，店铺可以看到新订单」。217 是旧系统唯一的订单生效锚点。本切片只保存这一次来源通知的观察事实，不推导订单状态，不补查订单详情，不生成支付或商品事实。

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

本工程入口：`POST /internal/ingestion/taobao/callbacks/order-effective`。本入口只接受 217；其它类型返回失败 ACK，不沿用旧系统「未知类型直接确认且不入库」。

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
- 取消、退单、配送通知。
- Token 刷新、OpenAPI 补查。
- DWD、DWS、ADS 和业务指标。
- 把 217 通知当成完整订单或支付事实。
