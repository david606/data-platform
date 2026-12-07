# 11 真实业务生命周期案例

## 结论

17:22 只读了三张事件表的主键尾部，没有把同一订单从回调连到 Doris，也没有读取 payload、姓名、电话或地址。完整生命周期仍然没有。

## 可以引用、但不能当成完整生命周期的材料

V2 仓库 `docs/integration/samples/meituan/` 在 2026-12-06 发布过脱敏生产 form。它们证明单类回调长什么样，没有把同一订单的回调、MySQL 行和 Doris 行串起来。

| 目标案例 | 状态 | 已有材料 | 缺口 |
|---|---|---|---|
| 普通订单完整生命周期 | PARTIALLY_VERIFIED | 主键尾部证明 17:22 仍在接收回调；美团非接单 form 仍是早先样本 | 没有同一订单从接收到 Doris 的变化 |
| 含优惠订单 | BLOCKED | 无新样本 | 未读优惠事实行 |
| 全额退款 | NOT_FOUND | 2026-12-06 样本清单对全额退款事件类型取最近 1 条，没有行 | 不是全历史证明 |
| 部分退款 | PARTIALLY_VERIFIED | 同一虚构退款号的 `part` 与 `agree` | 没有 MySQL / Doris 对照，也没有第二笔退款 |
| 多次退款 | NOT_FOUND | 样本清单写明没有两个不同 `refund_id` | 只覆盖那次抽取 |
| 支付失败后重试 | BLOCKED | 无 | 未查失败日志和支付表 |
| 重复回调 | BLOCKED | 总览有双键复用规则 | 没有生产重复样本 |
| 订单修改 | NOT_FOUND | 样本清单对 `orderInfoChanged` 取最近 1 条，没有行 | 同上 |
| 订单取消 | PARTIALLY_VERIFIED | 非接单 `status=9` 有 form | 没有 `deal_op_type`，不能代替接单取消推送 |
| 延迟或异常回调 | BLOCKED | 无 | 未查死信和隔离表 |

## 17:22 主键尾部

查询是 `id > MAX(id) - N`，走主键，没有扫全表。来源数字按 `SourceSystem` 枚举解读：1 富智云、2 淘宝闪购、3 美团外卖、4 京东秒送。枚举名来自代码，不是这次查出来的字典表。

| 表 | 窗口 | 看到的内容 |
|---|---|---|
| `trade_thirdparty_event` | 最大 id 向前 15 行，17:22:36–17:22:40 | 美团 `managedDeliveryStatus`、`managedCancelAndConfirmOrder`；淘宝 `source_event_type` 为 217、53、12；京东 `pushDeliveryStatus` |
| `trade_order_event` | 向前 5 行，17:22:19–17:22:22 | 5 行都是富智云 |
| `trade_payment_event` | 向前 5 行，17:20:51–17:20:52 | 5 行都是富智云 |

这 25 行不是全天分布，也不能合成一笔订单。订单事实表的唯一键以 `order_created_date` 开头，所以没有按订单号单独回表。金额、最终状态和 Doris 行都没有取。
