# 美团外卖回调报文核验

- 文档类型：证据记录。不是权威接入契约，不得标成已冻结或已批准。
- 核验日：2026-12-06。
- 样本：[脱敏样本](samples/meituan/README.md)、[清单](samples/meituan/manifests/sample-inventory.md)。
- 接入边界仍以 [美团外卖首期接入契约与实施边界](meituan-waimai-ingestion.md) 为准；本文只补充已经核对过的报文和官方页面。
- 官方页面均来自美团外卖商家开放平台 `developer.waimai.meituan.com`。未引用企业版、美团配送独立产品和其它业务线。

可信状态：`VERIFIED_SAMPLE` 真实报文已证实，`VERIFIED_OFFICIAL` 官方文档已证实，`INFERRED` 仅能推断，`UNKNOWN` 未知，`CONFLICT` 来源冲突，`MISSING_SAMPLE` 缺少真实样本。官方页面没有写明的协议点记为 `OFFICIAL_DOC_UNCONFIRMED`，不并入可信状态列，写在对应接口说明里。

## 1. 搜索范围

只读检查了：

- 新平台 `docs/integration/`。
- 历史工程 `/Users/waynegao/Workspace/projects/pbzProjects/trade-flow`：没有 `payload-samples/meituan/`。回调入口是 `MeituanController` 的 `POST /mt/{eventType}`，白名单在 `MeituanCallbackEventType`。测试代码里的 form 是桩数据。
- 历史工程 `docs/runtime_example_data/`：有订单详情查询 JSON，没有回调 form 目录。
- 生产 MySQL `trade_flow.trade_thirdparty_event` 与分表 `trade_storage_blob_*`。原文在热 BLOB 中，按 SHA-256 分表。Doris `trade_warehouse` 只有汇总事实，没有原始 form。

历史工程代码和 Doris 事实没有当成新平台能力，也没有当成官方协议。

## 2. 样本结论

发布了 12 份脱敏生产 form。它们都是历史应用实际收到的请求体，经过脱敏，签名已换成 `REDACTED`。

2026-12-06 截至查询时的生产条数：`managedCancelAndConfirmOrder` 92233，`managedDeliveryStatus` 186422，`mealAssessmentOperationPushUrl` 59020，`mealDone` 29996，`partiallyRefundedOrderManaged` 486，`shopInfoChanged` 19。这不是历史总量。

最近 500 条非接单订单状态里有 `status` 2、4、8、9。最近 500 条配送里有 `logistics_status` 0、5、10、15、20、40、100、200。抽到的部分退款通知只有 `notify_type=part` 和 `agree`。

没有生产记录、因此没有样本的类型：接单已支付、已确认、已完成、用户或客服取消、全额退款、普通部分退款入口、退款驳回、用户撤销退款、退款到账失败、独立支付回调。

## 3. 两套订单推送不能合并

历史生产走的是非接单代运营回调，不是接单应用必接推送。字段名不同，不能因为都有「订单状态」就当成同一种报文。

| 对比 | 接单必接 / 订单推送方案 | 本次生产样本 |
| --- | --- | --- |
| 官方文档 | [推送已支付订单（必接）](https://developer.waimai.meituan.com/home/docDetail/172) 等 | [订单状态推送【非接单场景】](https://developer.waimai.meituan.com/home/docDetail/441) |
| 回调配置名称 | 「推送订单URL」 | 「代运营订单确认完成取消回调URL」 |
| 商品 | `detail` | `wmAppOrderFoods` |
| 优惠 | `extras` | `activity` |
| 对账对象 | `poi_receive_detail` | `poiReceiveDetail` |
| 金额字段 | `original_price`、`shipping_fee`、`pay_type` | `originalPrice`、`shippingFee`、`payType` |
| 本次真实报文 | MISSING_SAMPLE | 有，`status` 2/4/8/9 |

[指南第 46 页](https://developer.waimai.meituan.com/home/guide/46) 写明：接单与非接单必须使用不同 AppID。非接单不能接收「推送已支付订单」「推送用户或客服取消订单」「推送全额退款信息」「推送部分退款信息」，也不能复用接单回调地址。

## 4. 官方接口核验

下表只记录该页自己写明的内容。某一页的 ACK 或重试不套用到没有写这句话的页面。

| 回调 | 文档 | Method 与 Content-Type | ACK | 重试 | 补偿 | 应用要求 |
| --- | --- | --- | --- | --- | --- | --- |
| 推送已支付订单（必接） | [docDetail/172](https://developer.waimai.meituan.com/home/docDetail/172) | 该页写明 HTTP POST，`application/x-www-form-urlencoded; charset=UTF-8` | `{"data":"ok"}`，`data` 必填且示例为 ok | 该页未写次数和间隔。指南第 4 页订单推送方案写了失败会重试，并写只返回 HTTP 200 或 `{"message":"ok"}` 不算成功 | 指南第 4 页写可用异常订单拉取兜底 | 接单绑定；配置「推送订单URL」 |
| 推送已确认订单 | [docDetail/175](https://developer.waimai.meituan.com/home/docDetail/175) | 同页写明 POST form | `{"data":"ok"}` | 同 172，本页未单列重试次数 | 同指南第 4 页的漏单说明 | 指南第 4 页写明已不再必接 |
| 推送已完成订单 | [docDetail/178](https://developer.waimai.meituan.com/home/docDetail/178) | 同页写明 POST form | `{"data":"ok"}` | 本页未单列重试次数 | OFFICIAL_DOC_UNCONFIRMED | 标题无「必接」 |
| 推送用户或客服取消订单（必接） | [docDetail/199](https://developer.waimai.meituan.com/home/docDetail/199) | 本页没有写 HTTP Method 或 Content-Type。文档 `method` 代码与出站接口混用，不能当成 Method。OFFICIAL_DOC_UNCONFIRMED | 响应示例 `{"data":"ok"}`，参数表没有把 `data` 标成必填 | 本页未写。指南第 4 页的重试段落覆盖订单推送方案清单，清单含本接口，但没有次数 | OFFICIAL_DOC_UNCONFIRMED | 接单；必接 |
| 推送全额退款信息（必接） | [docDetail/202](https://developer.waimai.meituan.com/home/docDetail/202) | HTTP Method：OFFICIAL_DOC_UNCONFIRMED，原因同 199 | 响应示例 `{"data":"ok"}`，必填标记为空 | 本页要求退款消息和取消消息幂等，不依赖固定到达顺序。重试次数 OFFICIAL_DOC_UNCONFIRMED | 本页写明到账以账单为准，推送不是到账通知 | 接单；必接 |
| 推送部分退款信息（必接） | [docDetail/205](https://developer.waimai.meituan.com/home/docDetail/205) | HTTP Method：OFFICIAL_DOC_UNCONFIRMED | 响应示例 `{"data":"ok"}`，必填标记为空 | 本页要求按 `notify_type` 幂等。重试次数 OFFICIAL_DOC_UNCONFIRMED | 对账以账单为准 | 接单；必接 |
| 推送订单配送状态 | [docDetail/169](https://developer.waimai.meituan.com/home/docDetail/169) | 该页写明 POST form | `{"data":"ok"}`，`data` 必填 | 重试次数 OFFICIAL_DOC_UNCONFIRMED | OFFICIAL_DOC_UNCONFIRMED | 接单推送方案中的配送状态，不是非接单 440 |
| 订单状态推送【非接单场景】 | [docDetail/441](https://developer.waimai.meituan.com/home/docDetail/441) | 该页写明 POST form | `{"data":"ok"}`，`data` 必填 | 本页未写重试。不能套用指南第 4 页 | 本页未写主动查询。OFFICIAL_DOC_UNCONFIRMED | 非接单；配置「代运营订单确认完成取消回调URL」 |
| 订单配送状态推送【非接单场景】 | [docDetail/440](https://developer.waimai.meituan.com/home/docDetail/440) | 该页写明 POST form | `{"data":"ok"}`，`data` 必填 | 本页未写重试 | OFFICIAL_DOC_UNCONFIRMED | 非接单；「代运营订单配送回调URL」 |
| 推送订单出餐状态 | [docDetail/855](https://developer.waimai.meituan.com/home/docDetail/855) | 该页写明 POST form | `{"data":"ok"}` | 本页未写重试 | OFFICIAL_DOC_UNCONFIRMED | 「出餐考核消息推送URL」。没有出餐考核时间则不推送 |
| 推送订单出餐完成通知 | [docDetail/969](https://developer.waimai.meituan.com/home/docDetail/969) | 该页写明 POST form | `{"data":"ok"}` | 本页未写重试 | OFFICIAL_DOC_UNCONFIRMED | 「订单出餐完成回调URL」。与 855 不是同一个回调 |

[指南第 4 页](https://developer.waimai.meituan.com/home/guide/4) 订单推送方案还列出催单、结算、隐私号降级等推送。那些不在本次样本范围内。

签名见 [指南第 42 页](https://developer.waimai.meituan.com/home/guide/42)，单独记录，不从某一类回调的参数表推断：

- 只支持 GET、POST。POST 的 Content-Type 只支持 `x-www-form-urlencoded`。query 和 form 参数都参与签名。
- 除 `sig` 外按参数名字母序用 `&` 连接，再接 `请求URL + ? + 排序参数 + consumer_secret`，MD5 后取小写十六进制。
- 出站示例要求中文保持原文、不单独转码，并区分大小写。
- 消息验签写的是两次解码：先 UTF-8，再解码仍然编码着的中文。没有值的参数也要拼接。
- 空值与两次解码的组合尚未用真实密钥和原始 `sig` 复核。样本里的 `sig` 已删除，所以签名实现仍是 OFFICIAL_DOC_UNCONFIRMED 的验证缺口，算法条文本身是 VERIFIED_OFFICIAL。

## 5. 字段核验矩阵

单位以官方该字段说明为准。样本只证明这个字段在该类报文里出现过，不证明所有订单都会出现。

| 字段 | 回调类型 | 原始类型 | 业务含义 | 单位 | 必填性 | 证据来源 | 可信状态 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `status` | 非接单订单状态 441 | int | 官方只列出 4 商家已接单、8 已完成、9 已取消 | 枚举 | 官方必填 | docDetail/441；样本含 2/4/8/9 | CONFLICT。样本有 2，441 的状态说明没有 2 |
| `status` | 已支付订单 172 | int | 2 用户支付完成待接单；4 已接单；8 已完成；9 已取消 | 枚举 | 官方必填 | docDetail/172 | VERIFIED_OFFICIAL。MISSING_SAMPLE |
| `payType` | 非接单订单状态 441 | int | 1 货到付款，2 在线支付 | 枚举 | 官方必填 | 441；四份订单样本均为 2 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `pay_type` | 已支付订单 172 | int | 1 货到付款，2 在线支付，并写明非支付渠道 | 枚举 | 官方必填 | docDetail/172 | VERIFIED_OFFICIAL。MISSING_SAMPLE。与 `payType` 不是同一字段名 |
| `total` | 非接单订单状态 441 | double | 订单总价，含 1 对 1 急送费 | 元 | 官方必填 | 441；status 2 样本为 17.25 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `total` | 已支付订单 172 | double | 总价，含 1 对 1 急送费 | 元 | 官方必填 | docDetail/172 | VERIFIED_OFFICIAL。MISSING_SAMPLE |
| `originalPrice` | 非接单订单状态 441 | double | 订单原价，含 1 对 1 急送费 | 元 | 官方必填 | 441；status 2 样本为 33.45 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `original_price` | 已支付订单 172 | double | 原价，含 1 对 1 急送费 | 元 | 官方必填 | docDetail/172 | VERIFIED_OFFICIAL。MISSING_SAMPLE。不能与 `originalPrice` 混名 |
| `shippingFee` | 非接单订单状态 441 | double | 门店配送费，不含 1 对 1 急送费 | 元 | 官方必填 | 441；status 2 样本为 3.7 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `shipping_fee` | 已支付订单 172 | float | 门店配送费，不含 1 对 1 急送费 | 元（页内未再写「元」，与 441 同义描述） | 官方必填 | docDetail/172 | VERIFIED_OFFICIAL。MISSING_SAMPLE |
| `poiReceiveDetail.onlinePayment` | 非接单订单状态 441 | long | 在线支付款，含顾客支付的 1 对 1 急送费 | 分 | 官方非必填 | 441；status 2 样本为 1725，与 `total` 17.25 元数值对应 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL。不能与 `total` 相加 |
| `poiReceiveDetail.wmPoiReceiveCent` | 非接单订单状态 441 | long | 商家应收款 | 分 | 官方非必填 | 441；status 2 样本为 1299 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL。不是结算额，也不是 `total` |
| `poiReceiveDetail.logisticsFee` | 非接单订单状态 441 | long | 配送费 | 分 | 官方非必填 | 441；status 2 样本为 370，与 `shippingFee` 3.7 元数值对应 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL。不能再加一次 `shippingFee` |
| `poiReceiveDetail.foodShareFeeChargeByPoi` | 非接单订单状态 441 | long | 商品分成，即平台服务费 | 分 | 官方非必填 | 441；样本有该整数 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `poiReceiveDetail.reconciliationExtras` | 非接单订单状态 441 | string，内含 JSON | 技术服务费、履约服务费等扩展费 | 元 | 官方非必填 | 441；样本需再解一次 JSON | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `poiReceiveDetail.actOrderChargeByConsumer` | 非接单订单状态 441 | list | 顾客预付明细，神抢手场景灰度 | 分 | 官方非必填 | 441；本次 status 2 样本该数组为空 | VERIFIED_OFFICIAL。本次样本没有非空元素 |
| `wmPoiReceiveCent` | 已支付订单 172 根字段 | long | 商家应收 | 分 | 官方非必填 | docDetail/172 根参数 | VERIFIED_OFFICIAL。MISSING_SAMPLE。与 441 里嵌套的 `poiReceiveDetail.wmPoiReceiveCent` 不是同一路径 |
| `package_bag_fee` | 172 与 441 | double | 订单维度打包费总额 | 元 | 官方非必填 | 两页都有说明，并写明不能替代打包袋结算字段 | VERIFIED_OFFICIAL。本次 441 样本没有该字段 |
| `package_bag_money` | 已支付订单 172 | int | 打包袋结算金额 | 分 | 官方非必填 | docDetail/172 | VERIFIED_OFFICIAL。MISSING_SAMPLE。与 `package_bag_fee` 不是同一金额 |
| `phf_ssf` | 非接单订单状态 441 | double | 拼好饭春节服务费 | 元 | 官方非必填，开关开启才返回 | 441；四份订单样本均为 0.0 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `activity[].reduceFee` | 非接单订单状态 441 | 样本为数字 | 一条优惠的减免额 | 元（与同层金额观察一致；官方子字段单位未在本次摘录中单独再写） | 官方活动数组非必填 | 样本 status 2 有 3.2 与 13.0 | VERIFIED_SAMPLE。子字段单位 OFFICIAL_DOC_UNCONFIRMED |
| `extras` | 已支付订单 172 | list | 优惠信息与可能的骑手应付款混在同一数组 | 优惠额为元 | 官方必填 | docDetail/172 | VERIFIED_OFFICIAL。MISSING_SAMPLE。不能当成 441 的 `activity` |
| `consumer_prepays` | 已支付订单 172 根字段 | list&lt;string&gt; | 与 `extras` 优惠明细顺序对应的顾客预付金额字符串 | 与 `extras.consumer_prepay` 同口径 | 官方非必填，灰度 | docDetail/172 | VERIFIED_OFFICIAL。MISSING_SAMPLE。441 没有这个根字段 |
| `order_id` | 441 / 440 / 855 / 969 / 205 | long | 订单 ID | 无 | 官方必填 | 样本均有；发布文件已替换 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `refund_id` | 部分退款 205；代运营部分退款样本 | long | 退款申请单唯一标识 | 无 | 官方非必填 | 205；part 与 agree 样本是同一个值 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL。它不是支付交易号 |
| `notify_type` | 部分退款 205 | string | part 发起，agree 确认，reject 驳回，cancelRefund 用户撤销。agree 不是到账 | 枚举 | 官方必填 | 205；样本只有 part 与 agree | VERIFIED_OFFICIAL。reject 与 cancelRefund 为 MISSING_SAMPLE |
| `money` | 部分退款 205 | string | 部分退款金额。优先商家应收，取不到时可能是用户侧金额或空串。空串不是 0 | 元，先按文本 | 官方必填 | 205；part 样本为 7.17 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL。不能直接当用户实退 |
| `res_type` | 部分退款 205 | int | 申请处理结果 0–8，不是到账状态 | 枚举 | 官方必填 | 205；抽到的 part/agree 样本均为 2 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `food` | 部分退款样本 / 205 | list，form 内 JSON | 退款商品。`refund_price`、`origin_food_price` 官方单位元 | 元 | 官方必填 | 205；样本有该数组 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `deal_op_type` | 用户或客服取消 199 | string | 1 用户，2 商家端，3 客服，4 BD，5 系统，6 技术合作中心 | 枚举 | 官方必填 | docDetail/199 | VERIFIED_OFFICIAL。MISSING_SAMPLE |
| `op_type` | 非接单订单状态 441 | int | 订单是否修改：0 未修改，1 修改 | 枚举 | 官方必填 | 441；样本为 0 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL。不是取消操作人 |
| `logistics_status` | 非接单配送 440 | int | 配送状态 | 枚举正文本次页面只有字段名 | 官方必填 | 440；样本见 0/5/10/15/20/40/100/200 | VERIFIED_SAMPLE。枚举全表 OFFICIAL_DOC_UNCONFIRMED |
| `food_done_status` | 出餐状态 855 | int | 1 待出餐，2 已出餐，3 未出餐 | 枚举 | 官方必填 | 855；四份样本覆盖 1、2、3 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `on_time_status` | 出餐状态 855 | int | 0 超时，1 未超时，2 未上报出餐 | 枚举 | 官方必填 | 855；样本有 0、1、2 | VERIFIED_SAMPLE，VERIFIED_OFFICIAL |
| `sig` | 出餐完成 969 的参数表；签名指南覆盖推送验签 | string | 签名 | 无 | 969 标为必填 | 969；所有已发布样本原本都有 `sig` | VERIFIED_SAMPLE，VERIFIED_OFFICIAL。值不得入库 |
| `delivery_available`、`is_third_shipping`、`poiLatitude`、`poiLongitude` | 非接单订单样本 | 样本为数字或缺失 | 441 当前根参数表没有这些名字。status 2/4 有 `delivery_available`，status 8/9 整个字段不存在 | 未知 | 未知 | 仅样本 | VERIFIED_SAMPLE。官方含义 OFFICIAL_DOC_UNCONFIRMED |
| `incmp_code`、`incmp_modules`、`ctime` | 代运营部分退款样本 | 样本有值 | 205 当前参数表没有这些根字段 | 未知 | 未知 | 仅样本 | VERIFIED_SAMPLE。与 205 的字段集合 CONFLICT |
| `apply_role`、`poi_can_appeal`、`user_apply_type` | 部分退款 205 | 官方有类型 | 灰度字段 | 枚举 | 官方非必填 | docDetail/205 | VERIFIED_OFFICIAL。本次样本没有，不能写成缺失即默认值 |

没有出现支付交易号、渠道流水号或原支付交易号。172 的 `channel` 是订单来源属性，默认不推送，不是支付渠道。205 和 202 的参数名里没有原支付流水。

## 6. 金额关系

同一份 status 2 样本里：`originalPrice` 33.45 元减两条 `activity.reduceFee`（3.2 与 13.0）等于 `total` 17.25 元；`onlinePayment` 1725 分与 `total` 数值对应；`logisticsFee` 370 分与 `shippingFee` 3.7 元数值对应；`wmPoiReceiveCent` 1299 分小于 `total`。这只是这一单的观察，不是可复用的换算公式。

不能相加或互换的金额：

- `total` 与 `onlinePayment` 是同一笔用户侧金额的元和分，不能加总。
- `shippingFee` 与 `logisticsFee` 同样不能加总。
- `wmPoiReceiveCent` 已是商家应收，不能再减一遍 `foodShareFeeChargeByPoi` 或活动承担。
- `package_bag_fee`（元，打包费）和 `package_bag_money`（分，打包袋结算）不是同一个字段。本次回调样本两者都没有。餐盒费在商品行的 `boxPrice` 与 `box_num`。
- `phf_ssf` 是春节服务费，不是配送费。
- `consumer_prepays` 只属于 172 根节点。441 里对应的是 `poiReceiveDetail.actOrderChargeByConsumer`，灰度且本次为空。
- `extras` 只属于 172。441 的优惠数组叫 `activity`。查询接口里的 `extras` 又是另一份响应，不能填进回调样本。

## 7. 支付和退款标识

订单回调没有独立支付交易标识。`payType=2` 只说明在线支付。缺少支付交易事实证据，不能生成支付流水。

退款样本有独立的 `refund_id`，并带原 `order_id`、`money`、`notify_type`、`res_type` 和 `ctime`。同一 `refund_id` 先 `part` 再 `agree`，说明一个退款申请至少有两条通知。没有看到同一订单的第二个 `refund_id`。没有原支付交易号。`agree` 和 `res_type=2` 都不是到账成功。官方写明餐饮外卖退款推送不提供到账成功或失败，所以不存在可等待的退款失败回调样本。

取消来源不能从非接单 `status=9` 判断。`op_type` 只表示订单有没有被修改。用户或客服的区分在 199 的 `deal_op_type`，该回调没有样本。

## 8. 能否开始写 Ingestion

可以开始的只有非接单这条已有原文的接收与留存：441、440、855、969，以及代运营部分退款里已经见到的 `part`/`agree`。原始 form 要按字段名原样保存，签名按指南第 42 页实现，但还要用测试应用的真实密钥验证两次解码和空值。

不能开始的部分：接单必接的已支付、取消、全额退款和部分退款正式报文；支付流水；退款到账；把 `status=2` 的代运营报文当成 172。这些仍是缺口。要补样本，需要在接单 AppID 上分别订阅「推送订单URL」「推送用户或客服取消订单」「推送全额退款信息」「推送部分退款信息」，再抓脱敏后的原始 form。驳回和用户撤销退款也要从部分退款回调里按 `notify_type` 另抓。
