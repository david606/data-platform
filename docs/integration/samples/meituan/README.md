# 美团外卖回调脱敏样本

- 文档类型：证据样本，不是接入契约，也不是已冻结字段映射。
- 维护：接入实现根据新的真实报文或官方文档变更时更新。
- 权威协议说明见 [美团外卖回调报文核验](../../meituan-waimai-payload-analysis.md)，接入边界见 [美团外卖首期接入契约与实施边界](../../meituan-waimai-ingestion.md)。

## 这些文件是什么

正文是 `application/x-www-form-urlencoded; charset=UTF-8`。复杂字段仍是 form 值里的 JSON 文本，并且保持抓到的百分号编码，没有改成整体 JSON。

样本来自历史业务库 `trade_flow.trade_thirdparty_event` 关联的原始请求体，接收日期为 2026-12-06 附近。历史系统把它们记在路径 `/mt/{eventType}`。这只说明该历史应用当时收到的正文，不代表新平台已经实现这些回调。

文件不是原始字节的拷贝。手机号、姓名、地址、门店名称、坐标、订单号、退款单号、应用门店编码和签名已替换。金额、状态、字段名、空值、字段缺失和嵌套结构按抓到的报文保留。同一发布集里，相同来源订单号会换成同一个虚构数字，便于对照「部分退款申请」和「同意」两条通知。

## 目录

| 路径 | 对应历史事件 | 官方文档 |
| --- | --- | --- |
| `order/non-accepting-order-status-2.form` | `managedCancelAndConfirmOrder`，`status=2` | [订单状态推送【非接单场景】](https://developer.waimai.meituan.com/home/docDetail/441) |
| `order/non-accepting-order-status-4.form` | 同上，`status=4` | 同上 |
| `order/non-accepting-order-status-8.form` | 同上，`status=8` | 同上 |
| `order/non-accepting-order-status-9.form` | 同上，`status=9` | 同上 |
| `order/non-accepting-delivery-status.form` | `managedDeliveryStatus`，`logistics_status=20` | [订单配送状态推送【非接单场景】](https://developer.waimai.meituan.com/home/docDetail/440) |
| `order/meal-assessment-food-done-*.form` | `mealAssessmentOperationPushUrl` | [推送订单出餐状态](https://developer.waimai.meituan.com/home/docDetail/855) |
| `order/meal-done.form` | `mealDone` | [推送订单出餐完成通知](https://developer.waimai.meituan.com/home/docDetail/969) |
| `refund/partial-refund-notify-part.form` | `partiallyRefundedOrderManaged`，`notify_type=part` | 字段接近 [推送部分退款信息（必接）](https://developer.waimai.meituan.com/home/docDetail/205)，但是历史代运营入口，不是该必接接口的已证实样本 |
| `refund/partial-refund-notify-agree.form` | 同上，`notify_type=agree`，与 part 样本同一退款单 | 同上 |
| `payment/README.md` | 无独立支付回调样本 | 支付观察只能来自订单报文 |

没有抓到的回调不在这里补文件。缺口见 [样本清单](manifests/sample-inventory.md)。
