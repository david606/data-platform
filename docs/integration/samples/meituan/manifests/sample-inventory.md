# 美团外卖样本清单

核验日：2026-12-06。数量是当日 `trade_thirdparty_event`（`source_system=3`）的索引范围计数，截至查询时刻，不是历史总量。历史总量没有做全表计数。

## 已发布的真实报文

| 发布文件 | 历史 `source_event_type` | 当日约略条数 | 是否生产原文 | 脱敏 | 格式 |
| --- | --- | --- | --- | --- | --- |
| `order/non-accepting-order-status-2.form` | `managedCancelAndConfirmOrder` | 92233（含 status 2/4/8/9） | 是 | 是 | form，嵌套 JSON 仍编码在字段值内 |
| `order/non-accepting-order-status-4.form` | 同上 | 同上 | 是 | 是 | 同上。比 status 2 少部分空时间字段的差异以文件为准 |
| `order/non-accepting-order-status-8.form` | 同上 | 同上 | 是 | 是 | 无 `delivery_available` 字段 |
| `order/non-accepting-order-status-9.form` | 同上 | 同上 | 是 | 是 | 无 `delivery_available` 字段 |
| `order/non-accepting-delivery-status.form` | `managedDeliveryStatus` | 186422 | 是 | 是 | 本文件 `logistics_status=20` |
| `order/meal-assessment-food-done-1-on-time-2.form` | `mealAssessmentOperationPushUrl` | 59020 | 是 | 是 | `food_done_status=1`，`on_time_status=2` |
| `order/meal-assessment-food-done-2-on-time-0.form` | 同上 | 同上 | 是 | 是 | `2/0` |
| `order/meal-assessment-food-done-2-on-time-1.form` | 同上 | 同上 | 是 | 是 | `2/1` |
| `order/meal-assessment-food-done-3-on-time-2.form` | 同上 | 同上 | 是 | 是 | `3/2` |
| `order/meal-done.form` | `mealDone` | 29996 | 是 | 是 | 出餐完成通知 |
| `refund/partial-refund-notify-part.form` | `partiallyRefundedOrderManaged` | 486 | 是 | 是 | `notify_type=part` |
| `refund/partial-refund-notify-agree.form` | 同上 | 同上 | 是 | 是 | `notify_type=agree`，与 part 文件同一虚构退款单号 |

最近 500 条订单状态里看到 `status` 2、4、8、9。最近 500 条配送里看到 `logistics_status` 0、5、10、15、20、40、100、200。配送各状态的顶层字段名一致，只保留 `logistics_status=20` 这一份，避免把同一回调复制成多份。

另外看到 `shopInfoChanged`（当日 19 条）和 `shopBindInfoChanged`（2026-12-05 仍有记录）。它们不是订单、支付或退款报文，未收入本目录。

## 查过但没有记录的回调

对下列历史事件类型做了按类型索引的 `ORDER BY received_time DESC LIMIT 1`，没有行：

`acceptedOrder`、`confirmedOrder`、`completedOrder`、`canceledOrder`、`settledOrder`、`fullyRefundedOrder`、`partiallyRefundedOrder`、`orderDeliveryStatus`、`thirdDeliveryStatus`、`deliveryToSelfDelivery`、`orderInfoChanged`、`thirdDeliveryShopStatus`。

因此下列目标没有样本文件：

| 目标 | 状态 |
| --- | --- |
| 接单应用「推送已支付订单」 | MISSING_SAMPLE。需要接单应用上配置「推送订单URL」后抓 POST form |
| 接单应用「推送已确认订单」 | MISSING_SAMPLE。官方已写明不再必接 |
| 接单应用「推送已完成订单」 | MISSING_SAMPLE |
| 接单应用「推送用户或客服取消订单」 | MISSING_SAMPLE。非接单 `status=9` 不能代替，因为没有 `deal_op_type` |
| 全额退款 | MISSING_SAMPLE。需要接单应用的全额退款回调 |
| 部分退款 `reject`、`cancelRefund` | MISSING_SAMPLE。本次抽到的 rank 20 正文都是 `agree` |
| 退款到账成功或失败 | MISSING_SAMPLE。官方写明餐饮外卖退款推送不提供到账成功或失败 |
| 同一订单两笔不同 `refund_id` | MISSING_SAMPLE。已看到同一 `refund_id` 先 `part` 再 `agree` |
| 独立支付回调 | 缺少支付交易事实证据，不建文件 |

## 明确不采纳的材料

- 历史测试代码里的短 form（例如 `app_id=10194&order_id=123`）是测试桩，不是生产报文。
- `trade-flow/docs/runtime_example_data/order_detail_query/meituan.json` 是 `GET /api/v1/order/getOrderDetail` 的查询响应，字段名是 `original_price`、`poi_receive_detail`、`detail`、`extras`。它不能当作回调样本，也含有未脱敏的个人和门店信息，因此没有复制。
