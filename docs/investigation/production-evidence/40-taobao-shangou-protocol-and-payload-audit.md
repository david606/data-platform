# 40 淘宝闪购协议与报文完整性审查

- 文档类型：调查记录。不是 V2 接入契约。
- 审查日：2026-12-06。只读 `trade-flow` `240f117e` 和已有生产证据。没有淘宝开放平台控制台导出，没有脱敏报文。
- 这里的淘宝闪购是旧系统 `SourceSystem.TAOBAO` 与饿了么开放平台 SDK 查询，不是淘宝普通电商交易消息。

## 1. 结论摘要

淘宝闪购**不能**进入 V2 的订单、支付、退款标准化。代码里的通知是 HTTP JSON `POST /tb/acceptOrder`。通知体里的 `message` 不是完整订单。代码在后续调用 `OrderService.getOrder` 取订单，调用 `queryRefundFoodInfos` 取退款商品累计。代码还在查询快照上用 `onlinePaid` 和 `totalPrice` 合成 `ORDER_PAY:{订单号}`。这是代码映射，不是官方支付定义，也不是支付流水。生产只在事件表尾部见过类型码，没有正文，也不是全量流量。

V2 可以准备的只有「保存原始通知、未知类型直接确认且不入库」这一约束的设计笔记。没有真实 JSON 之前不写解析。

## 2. 调查范围和方法

复用 PE-02 的 `/tb/` 路由和 PE-11 的主键尾部。阅读 `TaobaoController`、`TaobaoEventType`、`TaobaoCallbackAdapter`、`TaobaoSignVerifier`、`ElemeApiClient`、`TaobaoTradeEventHandler`、支付和退款 Mapper。没有把饿了么 SDK 的方法名写成官方文档引文。

## 3. 官方协议证据

官方页面本轮没有打开，订阅清单 `BLOCKED`。

代码体现出的接入方式，`VERIFIED_CODE`：

- 只有一个公网路径 `GET/POST /tb/acceptOrder`。GET 直接返回 `{"message":"ok"}`。
- POST 正文按 JSON 解析。外层字段有 `type`、`message`、`signature`、`appId`、`timestamp`、`requestId`。
- `message` 再解析成 JSON 对象。类型 217 的订单号取 `message.id`，其他类型取 `message.orderId`。
- 验签调用的是 `verifyByType12`：去掉 `signature`，其余非空字段参与，MD5 后与签名忽略大小写比较。同文件还有 `verifyByType217`，接入路径没有调用它。
- 不在 `TaobaoEventType` 白名单的数字 `type` 直接返回成功，不验签、不入库。
- 签名失败返回 `{"message":"400"}`，其他失败返回 `{"message":"fail."}`。

`TaobaoEventType` 的中文说明写在源码里，来源是开发时抄录的平台含义，本轮不能标成 `VERIFIED_OFFICIAL`。已启用的码包括 12、14–15、17–18、20–26、30–39、51–76、217、223、233。催单、店铺、券、发票等码在枚举里被注释掉，入口会把它们当未知类型直接确认。

## 4. 原始报文样本清单

V2 没有淘宝闪购脱敏 JSON。测试桩不能当样本。

PE-11 在 2026-12-06 17:22:39–17:22:40 的 `trade_thirdparty_event` 尾部看到 `source_system=2` 的类型字符串 `217`、`53`、`12` 各至少一行。`VERIFIED_PRODUCTION` 只覆盖类型码和时间，没有 body。

需要补采：类型 217、12、18、14、30、33 各一份。保留外层 JSON 和 `message` 解码后的字段名。签名值替换。不要导出 token。同时标明该条之后有没有订单详情查询。

## 5. 旧系统代码链路

1. Nginx `/tb/` 指向 Ingress。路由是已有生产证据。
2. 白名单类型进入统一模板：验签、Storage、`trade_thirdparty_event`，再发 `thirdPartyCallbacks` 分区 2。
3. `TaobaoTradeEventHandler` 把回调的 `message` 和查询结果分成两条路径。查询事件才带商品、优惠和支付快照字段。
4. `ElemeApiClient` 用饿了么 SDK `OrderService.getOrder` 取订单，用 `queryRefundFoodInfos` 取退款商品累计。这是出站查询，不是推送正文。
5. 类型 223 只更新备餐状态，不创建门店。217 和详情快照要求门店身份。`VERIFIED_CODE`。
6. 退款商品快照必须是 `QUERY` 且 `sourceEventType=REFUND_FOOD_SNAPSHOT`，不能把 `goodsList` 当成销售明细。

事件键是 `appId` 加签名。配送 51–56 在版本号低位写入阶段顺序，避免相同时间戳互相覆盖。`VERIFIED_CODE`。

## 6. 生产运行态证据

Ingress 在跑，`/tb/` 已挂出。17:22 的主键尾部出现过类型码 217、53、12。`VERIFIED_PRODUCTION` 只到这些类型码。没有通知正文，没有对应的 `getOrder` 结果，没有 Doris 行，也不是全量流量。开放平台应用的 appId、已订消息列表 `BLOCKED`。Kafka 生产位点 `NOT_FOUND`。

## 7. 业务事件覆盖矩阵

| 业务 | 代码中的类型 | 样本 | 生产 | 处理 |
|---|---|---|---|---|
| 新订单可见 | 217 | 无 | 尾部类型码，无正文，非全量 | 通知只带订单号；完整订单来自查询 |
| 代码枚举称为商户接单 | 12。中文不是官方复核 | 无 | 尾部类型码，无正文，非全量 | 同上，通知不等于订单事实 |
| 完成 | 18 | 无 | NOT_FOUND | 代码有枚举。完成不是支付成功 |
| 取消和仲裁 | 14、15、17、20–26 | 无 | NOT_FOUND | 代码有枚举 |
| 配送 | 51–76。代码注释把 53 称为待取餐，不是官方定义 | 无 | 尾部有 53 的类型码，无正文 | 代码可更新状态；没有配送公司报文 |
| 备餐提醒 | 223 | 无 | NOT_FOUND | 不创建订单身份 |
| 支付 | 无独立支付消息 | 无 | NOT_FOUND | 查询快照 `onlinePaid=true` 时用 `totalPrice` 写 `ORDER_PAY:{订单号}` |
| 退款 | 30–39；稳定 `refundOrderId` 才写退款事实 | 无 | NOT_FOUND | 33、35、37、39 在代码里映射为 SUCCESS。这是来源状态，不是到账 |
| 商品金额 | 查询结果里的商品结构 | 无 | NOT_FOUND | 不能把通知 JSON 当成商品明细 |

## 8. 字段与金额语义

没有样本，以下只记录代码读取的名字，不定义业务口径：

- 外层：`type`、`message`、`signature`、`appId`、`timestamp`、`requestId`。
- 217 的订单号是 `message.id`，其他是 `message.orderId`。
- 退款事实要求 `refundOrderId`。没有它就不写退款行。
- 收款使用 `totalPrice` 和 `createdAt`，并且注释写明这不是银行交易号，也不是 `activeAt`。
- 退款累计查询使用 `refundedMoney`、`refundedUnit`、`uniqueId`。`quantityType` 不是 `UNIT` 的行会被跳过。

`totalPrice` 不能当成支付流水。退款类型映射出的 SUCCESS 不能当成资金到账。

## 9. Kafka 与落库

Topic 常量 `thirdPartyCallbacks`，淘宝分区 2。`VERIFIED_CODE`，生产 `NOT_FOUND`。原文进 Storage。查询结果是另一类事件，不覆盖通知原文。Doris 表存在于先前的库清单，没有淘宝行级证据。

未知类型返回成功且不入库，平台不会重推。这是代码里的丢弃，不是生产日志。

## 10. 已确认问题和风险

- 通知和订单详情是两种报文。把 217 的 `message` 当成完整订单会缺商品和金额。
- 验签实现固定走 type 12 的算法，type 217 的另一套函数没有接到入口上。生产尾部有一行 217 类型码，不能据此证明当时的签名算法，也不能排除该行来自更早版本。本轮不能区分。这一行也不是全量流量。
- 被注释的消息码会被直接确认并丢弃。
- 支付 ID 是合成的 `ORDER_PAY:` 前缀。

## 11. 尚缺失证据

开放平台应用名、环境、已订阅消息列表；第 4 节的六份 JSON；一份 217 与其后 `getOrder` 的字段对照；签名算法是否与当前官方一致。

## 12. V2 可实施范围

无解析实现。可以记录的约束是：一个 HTTP JSON 入口、先判断类型、未知类型的确认策略必须单独设计，不能默认丢弃。

## 13. V2 暂缓标准化范围

订单状态、支付、退款成功、商品和优惠。全部等真实通知 JSON 和对应查询 JSON。

## 14. 下一步补证据

1. 淘宝开放平台该闪购应用的消息订阅页，抄消息名称和类型码，不抄密钥。
2. 导出 217、12、53 的原始 JSON。53 已在生产尾部出现，优先它和 217。
3. 若 217 之后有订单查询，另存查询响应的字段名。两份文件都要脱敏。
4. 核对 `refundOrderId` 在退款消息里是否稳定出现。没有则不要设计退款事实。

## 证据等级

官方页 `BLOCKED`。脱敏样本 `NOT_FOUND`。类型码到达 `VERIFIED_PRODUCTION`。解析和查询分工 `VERIFIED_CODE`。
