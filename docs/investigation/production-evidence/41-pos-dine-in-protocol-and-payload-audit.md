# 41 POS 堂食协议与报文完整性审查

- 文档类型：调查记录。不是 V2 接入契约。
- 审查日：2026-12-06。只读 `trade-flow` `240f117e` 的富友接入代码、仓库内 `docs/references/fuiou/api.md`，以及已有生产证据。没有富友控制台，没有脱敏报文。

## 1. 结论摘要

这套旧系统里的堂食入口不是一套抽象 POS 协议。公网订单和支付回调使用富友签名，业务名在仓库里写作富智云。订单类型 `02` 被代码标成旧外卖聚合，不进入堂食事实。产品版本号没有找到。

因此堂食**不能**进入 V2 标准化。也还不能开工解析。厂商可以确定到富友/富智云这一条集成，版本和真实报文字段仍然是首要缺口。没有证据表明还存在第二家 POS。没有证据也不能排除门店另有未接入的收银系统。

## 2. 调查范围和方法

先找厂商，再看协议。检索 Ingress 控制器、`fuioupay` 包、`FuiouSourceEnums`、`FuiouEventClassifier`、`FuiouPaymentFactMapper`，以及总览里的接口说明。PE-02 提供 `/order/`、`/payment/`、`/fzy/` 路由。PE-11 提供 17:22 前后富智云订单事件和支付事件的存在，不提供正文。

`docs/references/fuiou/api.md` 是仓库保存的接口说明副本。本轮没有向富友核对它是否仍是当前版本，所以它不是 `VERIFIED_OFFICIAL`。

## 3. 厂商、产品和集成方式

| 项 | 结果 | 等级 |
|---|---|---|
| 厂商 | 代码包 `fuioupay`，邮件域名和文档标题指向富友 | VERIFIED_CODE。文档副本与代码一致 |
| 产品名 | 仓库称富智云。总览写 SaaS 查询主机 `https://api.mxipos.com/sp` | 产品名 VERIFIED_CODE。该主机是否仍是生产地址 NOT_FOUND |
| 产品版本 | 接口说明开头没有版本号 | NOT_FOUND。这是冻结协议前的首要缺口 |
| 部署 | 回调打到 trade 主机 Nginx，再进 Ingress。没有单独的 POS 中间服务被本轮看到 | 路由 VERIFIED_PRODUCTION。中间服务 NOT_FOUND |
| 集成方式 | 富友配置商户的推送地址后 HTTP 推送。订单 `POST /order/store-push`，支付 `POST /payment/store-push` | VERIFIED_CODE。生产配置页 BLOCKED |
| 其他 POS 厂商 | 本仓库没有第二套堂食回调 | NOT_FOUND |

接口副本写明 `orderType`：`01` 小程序堂食，`02` 外卖，`03` 收银机支付。`channelType` 另有扫码点餐、收银机，以及多种外卖渠道码。堂食事实不能覆盖 `02`。代码 `SourceOrderType.DELIVERY` 的说明与此一致，并在 `FuiouEventClassifier.isDelivery` 排除订单 `orderType=02`。支付回调用 `orderInfoType` 或业务类别判断，缺失时不把未知类型当成外卖丢掉。`VERIFIED_CODE`。

## 4. 原始报文样本清单

V2 没有富智云订单或支付的脱敏正文。PE-11 在 17:22:19–17:22:22 看到 5 条 `trade_order_event`，来源都是富智云；17:20:51–17:20:52 看到 5 条 `trade_payment_event`，来源也都是富智云。`VERIFIED_PRODUCTION` 只说明这两张表当时有新行，不知道 `orderType` 是堂食还是外卖。

需要补采：

- 一笔 `orderType=01` 的订单推送原文。
- 一笔 `orderType=03` 的收银机订单推送原文。
- 一笔支付成功和一笔退款支付推送，保留 `paySsn` 的存在与否，替换流水值。
- 若存在 `payTypeExtra` 非空的组合支付，单独一份。没有这种报文就不要假设组合支付存在。

请求体在代码里是字符串，验签前先拆签名段。Content-Type 未在控制器注解里限定。补采时要带上实际请求头。

## 5. 旧系统代码链路

1. 验签失败直接返回失败，此时还没有 Storage。接口副本和 `FuiouResponse` 注释写 `000000` 为成功，其他为失败且富友会重试。注释是代码，重试行为没有生产日志。
2. 验签通过后写 Storage，再写 `trade_order_event` 或 `trade_payment_event`，然后发 `thirdPartyCallbacks`。富智云分区号是 1。
3. `FuiouOrderEventHandler` 见到 `orderType=02` 走忽略分支，不进堂食 CDM。
4. 支付映射读取 `paySsn` 作为 `paymentId`，`payAmt` 作为金额，`payTm` 作为支付时间，`payState` 区分成功、已退款和未知。退款字段来自同一支付报文的 `refundTm` 等，不是另一条退款申请消息。`VERIFIED_CODE`。
5. 会员同步是 `/fzy/member_sync`，不是订单协议。

订单状态码在 `FuiouSourceEnums`：`00` 取消，`01` 创建，`02` 已支付，`03` 已接单，`05` 完成，`99` 关闭或结束。这些中文是代码注释，和接口副本一致，仍缺真实报文核对。

## 6. 生产运行态证据

Nginx 三个路径在 PE-02 已核实。订单事件表和支付事件表在 17:20–17:22 有富智云新行。没有堂食过滤后的行，没有 Doris 堂食事实对照，没有富友商户后台的推送地址截图。Kafka 位点 `NOT_FOUND`。

## 7. 业务事件覆盖矩阵

| 业务 | 接口副本 | 代码 | 样本 | 生产结果 |
|---|---|---|---|---|
| 堂食创建 | `orderState=01`，`orderType=01` 或 `03` | 有映射；`02` 排除 | NOT_FOUND | 只有未区分类型的订单事件行 |
| 修改 | 同一订单推送的字段变化 | 未见单独的修改消息类型 | NOT_FOUND | NOT_FOUND |
| 取消 | `orderState=00` | 有枚举 | NOT_FOUND | NOT_FOUND |
| 完成 | `orderState=05`，完成时间字段在副本中叫 `finshTm` | 有枚举 | NOT_FOUND | NOT_FOUND |
| 支付成功 | `pushType=1`，`paySsn`，`payType` | 支付表独立入口，`paySsn` 作流水号 | NOT_FOUND | 支付事件行存在，不知是否成功 |
| 组合支付 | 副本有 `payTypeExtra`、`payAmtExtra`，并写可能为空 | 代码读取额外支付字段的范围本轮未逐项重放 | NOT_FOUND | 不能假设存在 |
| 退款 | 订单副本有 `pushType=3`；支付映射把 `payState` 已退款写成退款事实 | 退款挂在支付报文上 | NOT_FOUND | 不能把退款申请当成到账。这里甚至还没有申请报文 |
| 商品 | 副本后部有菜品列表字段，本轮不摘未核对的列 | 堂食商品映射存在于富智云订单处理 | NOT_FOUND | NOT_FOUND |
| 金额 | 副本区分 `orderAmt`、`orderDisAmt`、`payAmt`，并写 `orderAmt` 只做记录 | 支付金额用 `payAmt` | NOT_FOUND | 三个金额不能互换 |
| 门店 | `shopId`、`mchntCd` | 富智云门店映射和堂食归组是另一套维表 | NOT_FOUND | 归组刷新是设计说明，不是本次运行记录 |

## 8. 字段与金额语义

在拿到报文前，只保留接口副本里已经写明、且和代码冲突与否尚未发现的区分：

- `orderAmt` 是打折前记录，副本写明没有实际结算意义。
- `orderDisAmt` 是不含快递费和若干优惠的原单金额。
- `payAmt` 是实付。
- `paySsn` 是支付流水号。这是三个渠道里唯一在接口说明和支付映射里同时出现的来源支付标识。仍然没有样本证明生产推送带了它。
- `orderType=02` 不是堂食。
- 完成不等于支付成功。支付看支付推送的 `payState`，不看订单 `orderState=05`。

## 9. Kafka 与落库

订单和支付分表。Topic 与另外三个平台共用 `thirdPartyCallbacks`，分区 1。`VERIFIED_CODE`。生产 Topic `NOT_FOUND`。Doris 堂食或富智云事实行 `NOT_FOUND`。

## 10. 已确认问题和风险

- 把富智云订单流全体当成堂食，会混入 `orderType=02`。
- 没有版本号，接口副本可能过期。
- 支付和退款共用支付推送。没有独立的退款到账通知被本轮找到。
- 组合支付只在接口副本出现，不能写成已上线能力。

## 11. 尚缺失证据

产品版本；富友商户后台的推送 URL；第 4 节四类脱敏正文；一条同时含 `orderNo` 与 `paySsn` 的对照；`orderType=01` 与 `03` 是否都要进 V2。

## 12. V2 可实施范围

无。厂商已经窄到富友/富智云，但版本和报文都缺，解析会把接口副本当成生产。

## 13. V2 暂缓标准化范围

堂食订单状态、实付、支付流水、退款、组合支付、商品明细、门店映射。

## 14. 下一步补证据

1. 向富友或现有商户后台确认产品名称和接口版本文档日期。
2. 导出一笔堂食订单和它的支付推送。核对 `paySsn` 是否非空。
3. 若 7 天内的支付推送没有 `payTypeExtra`，把组合支付标成当前材料中不存在，而不是可选能力。

## 证据等级

接口副本不是官方网站复核。代码路径 `VERIFIED_CODE`。事件行存在 `VERIFIED_PRODUCTION`。报文 `NOT_FOUND`。版本 `NOT_FOUND`。
