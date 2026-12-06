# 39 京东外卖协议与报文完整性审查

- 文档类型：调查记录。不是 V2 接入契约。
- 审查日：2026-12-06。只读 `trade-flow` `240f117e`、本目录已有生产证据和仓库设计说明。没有重连生产库，没有京东脱敏报文。
- 证据等级见文末约定。代码存在不证明生产正在跑这条路径。

## 1. 结论摘要

京东外卖**不能**进入 V2 的订单、支付、退款标准化。旧系统 Ingress 代码实现的入口是 HTTP `POST /jd/djsw/{messageType}`，本仓库没有京东 MQ 消费者。这不能单独证明生产只使用 HTTP。回调本身不写订单事实；带状态版本的类型只触发后续订单或售后查询。V2 仓库没有京东原始报文。生产事件表只有主键尾部的一条类型名，不是完整报文，也不是全量流量。

可以考虑的只有原文留存：按 form 保存已验签的 `jd_param_json`。在拿到脱敏报文、并确认开放平台实际订阅的是 HTTP 而不是另一套 MQ 之前，不冻结字段和状态映射。

## 2. 调查范围和方法

复用 PE-02 的 Nginx 路由、PE-04 的 Kafka 缺口、PE-11 在 2026-12-06 17:22 的主键尾部。本轮阅读 `JdController`、`JdCallbackAdapter`、`JdCallbackContractType`、`JdCallbackSignatureVerifier`、`JdTradeEventHandler`。没有打开京东开放平台控制台，因此官方页面条文标 `BLOCKED`，不以仓库注释代替官方文档。

## 3. 官方协议证据

| 项 | 证据 | 等级 |
|---|---|---|
| HTTP 与 MQ 两套规范都可能存在 | 任务要求已说明京东文档同时有这两种模式。本轮没有打开官方页 | BLOCKED |
| 本仓库实现的模式 | `POST /jd/djsw/{messageType}`，`consumes` 为 `application/x-www-form-urlencoded`，响应 JSON | VERIFIED_CODE |
| 仓库内 MQ 消费者 | 源码检索没有京东 JMQ / RocketMQ 监听器 | NOT_FOUND |
| 生产是否还另有 MQ 订阅 | 没有开放平台配置导出 | BLOCKED |

不能因为代码只有 HTTP，就写成京东生产只使用 HTTP。只能说：旧系统这套 Ingress 实现并部署的是 HTTP，且生产事件表里出现过 HTTP 路径上的类型名。

## 4. 原始报文样本清单

V2 没有京东脱敏样本。测试代码里的 `app_key=app-1&sign=SIGN` 是桩，不是生产报文。

PE-11 只读到 `trade_thirdparty_event` 主键尾部一行 `source_system=4`、`source_event_type=pushDeliveryStatus`，时间 2026-12-06 17:22:39.873。没有请求体、请求头和签名。等级 `VERIFIED_PRODUCTION` 仅限这一行的类型名，不是报文。

需要补采的真实 form：`newOrder`、`userCancelOrder`、`pushDeliveryStatus`、`finishOrder`、`orderAdjust`、`newApplyAfterSaleBill`。每份保留脱敏后的 form 原文、`Content-Type`，以及 `encrypt_jd_param_json` 是否出现。不要保留 `app_secret` 和顾客信息。

## 5. 旧系统代码链路

1. Nginx `/jd/` 反代到 Ingress。PE-02，`VERIFIED_PRODUCTION` 的是路由，不是报文。
2. `JdController.gateway` 把路径变量当作消息类型，交给统一入库模板。
3. 验签读取 form。字段包括 `app_key`、`sign`、明文 `jd_param_json` 或密文 `encrypt_jd_param_json`。密文用 `AES/CBC/NoPadding` 解密后再参与签名。签名是参数名排序后与密钥拼接的 MD5 大写十六进制。`VERIFIED_CODE`。
4. 验签失败仍返回 `code=0,msg=success`，不写 Storage。保存或发布失败返回 `code=-10000,msg=business retry`。`VERIFIED_CODE`。
5. 验签通过后保存原始字节，并写来源事件。事件键含 `app_key` 与签名。是否进入分析由 `JdCallbackContract` 决定。
6. `JdTradeEventHandler` 对普通回调返回空变更集。订单、商品、优惠来自 `ORDER_DETAIL` 与 `AMOUNT_SPLIT` 查询事件；支付和退款分支来自 `JD_AFS_*` 与结算金额查询。`VERIFIED_CODE`。这是代码分支，不是官方业务定义。查询结果没有样本，售后或结算查询也不能写成退款到账。HTTP 通知本身不是完整订单事实。

`JdCallbackContractType` 里 `queryTrigger()` 为真的类型会带状态版本，包括 `newOrder`、`userCancelOrder`、`applyCancelOrder`、`pushDeliveryStatus`、`finishOrder`、`orderAdjust`、`newApplyAfterSaleBill`。售后三类走售后详情，不把售后单号当订单号。`orderFinish`、`storeCrud` 等 `ties` 为空，只做来源留存。这些状态码到版本号的表是代码合同，不是 V2 业务定义。

## 6. 生产运行态证据

| 现象 | 等级 |
|---|---|
| Nginx 暴露 `/jd/`，Ingress 进程在跑 | VERIFIED_PRODUCTION。来自 PE-02 |
| 17:22 事件表有一条 `pushDeliveryStatus` | VERIFIED_PRODUCTION。只有类型名 |
| 该条已被 Analytics 消费并写出 Doris 行 | NOT_FOUND |
| 开放平台当前订阅是 HTTP 还是 MQ | BLOCKED |
| Kafka Topic `thirdPartyCallbacks` 分区 4 的生产位点 | NOT_FOUND。PE-04 未核完 Topic 清单。分区号来自代码 `partitionFor(4)` |

## 7. 业务事件覆盖矩阵

| 业务 | 官方 | 样本 | 代码 | 生产结果 |
|---|---|---|---|---|
| 新订单 | BLOCKED | NOT_FOUND | `newOrder` 触发订单查询，回调本身不写事实 | NOT_FOUND |
| 用户取消 | BLOCKED | NOT_FOUND | `userCancelOrder` 触发查询 | NOT_FOUND |
| 取消审核 | BLOCKED | NOT_FOUND | `venderAuditApplyCancelOrder` 触发查询 | NOT_FOUND |
| 订单修改 | BLOCKED | NOT_FOUND | `orderInfoChange`、`orderAdjust` | NOT_FOUND |
| 配送 | BLOCKED | 只有类型名 `pushDeliveryStatus` | 触发查询，不直接写配送事实 | 仅尾部一行类型名。无正文，不是全量 |
| 完成 | BLOCKED | NOT_FOUND | `finishOrder` 触发查询；`orderFinish` 只留存 | NOT_FOUND |
| 支付 | BLOCKED | NOT_FOUND | 金融包查询写入，回调无支付交易号字段合同 | NOT_FOUND |
| 退款 | BLOCKED | NOT_FOUND | 售后消息触发售后查询，不把申请当成到账 | NOT_FOUND |
| 商品与金额 | BLOCKED | NOT_FOUND | 金额拆分查询缺 SKU 承担时留空 | NOT_FOUND |
| 门店 | BLOCKED | NOT_FOUND | `storeCrud` 只留存；门店目录是另一组内部查询 | NOT_FOUND |

## 8. 字段与金额语义

回调合同里的对象字段是 `billId`、`orderId` 或 `storeId`，时间字段多为 `timestamp`。它们标识通知对象，不是支付流水。`pushDeliveryStatus` 用 `orderId` 与 `deliveryStatusTime`。没有脱敏报文，不能确认这些字段在生产 form 里的类型和空值。

代码明确不把订单金额当成支付流水，也不把售后单号当成订单号。状态版本表不能直接当成 V2 状态机。

## 9. Kafka 与落库

生产者是 `trade-ingress` 的 `thirdPartyCallbacks`，京东分区为 4。`VERIFIED_CODE`。消费组名在代码测试里出现过 `tradeAnalytics_callback`，生产消费位点 `NOT_FOUND`。原始字节进 Storage，事件行进 `trade_thirdparty_event`。既有库清单里有 `dwd_trade_*`，没有京东样本到 Doris 行的对照。表存在不是本渠道的写入证据。

重复通知：同一 `app_key` 加同一签名构成事件键。验签失败被回成功，平台不会重推，这条消息可能丢失。保存失败回 `-10000`，要求平台重试。这两条都是 `VERIFIED_CODE`，没有生产重试日志。

## 10. 已确认问题和风险

- 验签失败回成功，和保存失败回重试，是两种相反的确认规则。
- 回调与订单事实之间隔着查询。查询失败时，来源行在而事实不在。
- 未知消息类型仍可能被保存为 capture，但不进入事实映射。
- 密文与明文两条 form 都在验签代码里，生产用哪一种没有样本。
- 17:22 的一条 `pushDeliveryStatus` 只证明类型名入库。它不是完整报文，也不是全天流量。

## 11. 尚缺失证据

见第 4 节补采清单。另缺开放平台应用的回调 URL、是否启用加密、订阅的消息名清单，以及一条 `newOrder` 从回调到订单查询再到 Doris 的对照。对照时只保留订单号哈希和状态，不保留个人信息。

## 12. V2 可实施范围

无。原文留存也要等一份真实 `newOrder` form 确认字段名后再写解析。当前只能把「HTTP form、先存原文、验签失败不得伪装成功」写成待验证约束，不能开工实现。

## 13. V2 暂缓标准化范围

全部订单、配送、支付、退款、商品金额和状态映射。

## 14. 下一步补证据

1. 京东开放平台该应用的消息接收地址：是 HTTP URL 还是 MQ。截取订阅名称，不要截取密钥。
2. 从 Ingress 访问日志或 Storage 导出上述六类消息各一份脱敏 form。
3. 对 `newOrder` 记录随后的订单查询是否发生，只记查询类型和结果码。

## 证据等级

`VERIFIED_OFFICIAL` 官方页，本轮没有。`VERIFIED_SAMPLE` 真实脱敏报文，本轮没有。`VERIFIED_CODE` 源码。`VERIFIED_PRODUCTION` 已有生产观察。`NOT_FOUND` 范围内没有。`BLOCKED` 需要控制台或未导出的报文。
