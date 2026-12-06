# 38 美团外卖协议与原始报文完整性审查

- 文档类型：调查记录。不是 V2 接入契约，不能覆盖 [美团外卖首期接入契约与实施边界](../../integration/meituan-waimai-ingestion.md)。
- 审查日：2026-12-06。本轮只读已有文档、已发布脱敏样本和 `trade-flow` `240f117e` 的源码。没有重抓样本，没有连接生产数据库，没有改业务代码。
- 代码基线：`trade-flow` `240f117e`，工作区干净。样本发布提交是 V2 `92bc6fa`。

## 结论

美团外卖**还不具备**把订单、支付、退款整条链路冻结后进入 V2 接入开发的证据条件。

已经齐的只有非接单代运营回调的原文形态：官方页面、脱敏 form、`POST /mt/{eventType}` 白名单能对上。阻断进入标准化开发的项是：

1. 接单必接的已支付订单、用户或客服取消、全额退款、部分退款正式报文都没有样本。非接单 `status=2` 与官方 441 的状态说明冲突，不能顶替 [docDetail/172](https://developer.waimai.meituan.com/home/docDetail/172)。
2. 已核验的订单和退款报文都没有支付交易号。旧系统却把 `managedCancelAndConfirmOrder` 的 `total` 写成 `paymentId=ORDER_PAY:{订单号}` 的收款事实。这条映射不能继承。
3. 四份订单样本的 `wmAppOrderFoods` 只有 `price`，没有 `original_price` 和 `actual_price`。旧系统商品映射拒绝把 `price` 当成原价，因此这些回调本身写不出商品金额。
4. 发布样本的 `sig` 已替换，请求头没有保留。签名算法尚未用真实密钥复核。
5. V2 没有已定义的标准字段字典。接入契约里的字段映射仍写着待真实报文核验。

可以先做的只有契约第 7 节已经划出的原文留存切片，并且仍然不能把 `total` 写成支付流水，也不能用代运营报文填接单必接接口。

## 1. 已有证据清单

| 材料 | 位置 | 本轮用法 | 不能当成 |
|---|---|---|---|
| 接入边界 | `docs/integration/meituan-waimai-ingestion.md` | 官方约束和 V2 规则的已有结论 | 已冻结字段映射 |
| 报文核验 | `docs/integration/meituan-waimai-payload-analysis.md` | 官方页面与样本差异。本轮没有重开官方网页 | 生产处理日志 |
| 样本清单 | `docs/integration/samples/meituan/manifests/sample-inventory.md` | 有样本和明确没有行的事件类型 | 历史总量 |
| 12 份脱敏 form | `docs/integration/samples/meituan/` | 本轮重新解析了字段名和嵌套层级 | 原始 HTTP 报文 |
| 旧系统入口 | `MeituanController`、`MeituanCallbackEventType`、`MeituanCallbackAdapter` | 接收、验签、解析 | 生产调用成功 |
| 旧系统业务映射 | `MeituanTradeEventHandler` 及各 FactMapper | 代码里的字段赋值 | Doris 中的某一行 |
| Kafka | `TradeMessagingConstants.ThirdpartyCallback` | 代码中的 Topic 名和分区规则 | 生产 Topic 已存在。PE-04 没有核完 Topic 清单 |
| V2 标准字段 | `docs/architecture/` 与接入契约 | 没有美团字段字典 | 已有映射 |

## 2. 消息类型矩阵

证据等级里，`VERIFIED_OFFICIAL` 沿用 2026-12-06 报文核验对官方页面的记录；`VERIFIED_SAMPLE` 是本轮重读发布文件；`VERIFIED_CODE` 只说明 `240f117e` 源码有这条路径。Kafka 列的生产侧一律未核实。

| 场景 | 官方名称 | 文档 | 脱敏样本 | 接收入口 | 解析代码 | Kafka | 最终业务处理 | 等级 |
|---|---|---|---|---|---|---|---|---|
| 订单创建 | 推送已支付订单，配置名「推送订单URL」 | [172](https://developer.waimai.meituan.com/home/docDetail/172)，`status=2` 为用户支付完成待接单 | 无 | 白名单有 `acceptedOrder` | Analytics 不识别该事件名，变更集为空 | 代码会发 `thirdPartyCallbacks` 分区 3 | 无 | 官方有、样本无。不能用下面一行顶替 |
| 订单创建的非接单观察 | 非接单订单状态，`managedCancelAndConfirmOrder`，`status=2` | [441](https://developer.waimai.meituan.com/home/docDetail/441) 的状态说明只列 4、8、9 | `order/non-accepting-order-status-2.form` | `POST /mt/managedCancelAndConfirmOrder` | `orderState("2")` 写成 `CREATED` | 同上，代码路径 | 订单、优惠、以及把 `total` 写成收款。商品金额因缺价不写 | CONFLICT。样本有 2，441 正文没有 2 |
| 订单修改 | 订单信息修改，`orderInfoChanged` | [292](https://developer.waimai.meituan.com/home/docDetail/292) | 清单写明按类型取最近 1 条没有行 | 白名单有 | Analytics 不识别，变更集为空 | 代码会发 | 无 | 官方有、样本无。441 的 `op_type` 不是这个回调 |
| 订单确认或接单 | 推送已确认订单，`confirmedOrder` | [175](https://developer.waimai.meituan.com/home/docDetail/175)，指南第 4 页写明已不再必接 | 无 | 白名单有 | Analytics 不识别 | 代码会发 | 无 | 独立确认推送没有样本 |
| 订单确认的非接单观察 | 同上非接单回调，`status=4` | 441 写 4 为商家已接单 | `non-accepting-order-status-4.form` | 同上非接单入口 | `orderState("4")` 写成 `ACCEPTED` | 代码路径 | 同 status=2 的订单映射 | VERIFIED_SAMPLE + VERIFIED_CODE。不是 175 的报文 |
| 订单取消 | 推送用户或客服取消，`canceledOrder` | [199](https://developer.waimai.meituan.com/home/docDetail/199)，`deal_op_type` | 无 | 白名单有 | Analytics 不识别 | 代码会发 | 无 | 官方有、样本无 |
| 订单取消的非接单观察 | 非接单 `status=9` | 441 写 9 为已取消。样本没有 `deal_op_type` | `non-accepting-order-status-9.form` | 非接单入口 | `orderState("9")` 写成 `CANCELLED` | 代码路径 | 只得到取消状态，没有操作人 | PARTIALLY。不能代替 199 |
| 订单完成 | 推送已完成订单，`completedOrder` | [178](https://developer.waimai.meituan.com/home/docDetail/178) | 无 | 白名单有 | Analytics 不识别 | 代码会发 | 无 | 官方有、样本无 |
| 订单完成的非接单观察 | 非接单 `status=8` | 441 写 8 为已完成 | `non-accepting-order-status-8.form` | 非接单入口 | `orderState("8")` 写成 `COMPLETED` | 代码路径 | 同订单映射 | VERIFIED_SAMPLE + VERIFIED_CODE。不是 178 的报文 |
| 支付通知 | 已核验的订单推送方案里没有独立支付回调 | 172 与 441 都写明支付类型不是支付渠道 | `payment/README.md` 明确不建文件 | 无独立路径 | `MeituanPaymentFactMapper` 不读支付回调，只读订单 `total` | 随订单回调走同一 Topic | 代码会生成收款事实；没有生产支付行对照 | 独立支付通知在已核验范围内 NOT_APPLICABLE |
| 退款申请 | 推送部分退款，`partiallyRefundedOrder`，`notify_type=part` | [205](https://developer.waimai.meituan.com/home/docDetail/205) | 无接单入口样本 | 白名单有 `partiallyRefundedOrder` | Analytics 不识别该事件名 | 代码会发 | 无 | 官方有、接单样本无 |
| 退款申请的代运营观察 | `partiallyRefundedOrderManaged`，`notify_type=part` | 字段接近 205，清单写明不是 205 的已证实样本 | `refund/partial-refund-notify-part.form` | `POST /mt/partiallyRefundedOrderManaged` | `notify_type=part` 写成退款处理中 | 代码路径 | 退款主事实和退款商品 | VERIFIED_SAMPLE + VERIFIED_CODE。不是 205 |
| 退款结果 | 205 的 `agree`、`reject`、`cancelRefund`。官方写明不是到账成功或失败 | [205](https://developer.waimai.meituan.com/home/docDetail/205)、[202](https://developer.waimai.meituan.com/home/docDetail/202) | 只有代运营 `agree`。`reject`、`cancelRefund`、全额退款都没有 | 全额退款白名单有 `fullyRefundedOrder`，Analytics 不识别 | `agree` 被写成 `RefundFactStatus.SUCCESS` | 代码路径 | 代码把同意当成退款成功，不是到账 | PARTIALLY。到账结果 NOT_APPLICABLE：官方写明餐饮外卖退款推送不提供到账成功或失败 |
| 配送 | 非接单配送，`managedDeliveryStatus` | [440](https://developer.waimai.meituan.com/home/docDetail/440) | 只保留 `logistics_status=20` 一份。清单记录最近 500 条还有 0、5、10、15、40、100、200 | 白名单有 | `deliveryState` 覆盖这 8 个值 | 代码路径 | 只更新履约，不写支付或退款 | VERIFIED_SAMPLE 仅 status=20 的字段集合。枚举全表官方页未给出 |
| 出餐考核 | `mealAssessmentOperationPushUrl` | [855](https://developer.waimai.meituan.com/home/docDetail/855) | 四份，覆盖 `food_done_status` 1/2/3 与 `on_time_status` 0/1/2 | 白名单有 | `mapMealAssessment` | 代码路径 | 履约附属 | VERIFIED_SAMPLE + VERIFIED_CODE |
| 出餐完成 | `mealDone` | [969](https://developer.waimai.meituan.com/home/docDetail/969) | `order/meal-done.form` | 白名单有 | 入口只解析 `order_id`。Analytics 没有这个事件分支 | 代码会发 | 变更集为空 | 样本和入口有，业务处理 NOT_FOUND |
| 门店变更 | `shopInfoChanged`、`shopBindInfoChanged` | 白名单描述指向门店消息。本轮没有重核对应官方页 | 未收入样本目录。清单记录当日 `shopInfoChanged` 19 条，绑定变更在 2026-12-05 仍有记录 | 白名单有，对象指针是 `app_poi_code` | Analytics 不识别 | 代码会发 | 无订单事实 | 生产有记录的结论来自既有清单，本轮未重查 |

接单配送 [169](https://developer.waimai.meituan.com/home/docDetail/169)、三方配送和美配转自配在白名单里，样本清单对 `orderDeliveryStatus`、`thirdDeliveryStatus`、`deliveryToSelfDelivery` 的最近 1 条查询没有行。它们不是本轮要假设存在的订单主链路。

## 3. 官方协议与真实报文差异

本轮没有重下官方页面，差异全部来自已发布核验加上对 12 份文件的结构重读。

| 点 | 已有结论 | 本轮重读 |
|---|---|---|
| 报文形态 | 非接单回调是 form，不是整体 JSON | 12 份文件都是 `key=value&...`。没有 `POST` 行，没有 `Content-Type` 头 |
| 嵌套 | 复杂字段是 form 值里的 JSON | 订单样本的 `wmAppOrderFoods`、`activity`、`poiReceiveDetail` 经两次 URL 解码后能解析成 JSON。文件仍保留抓到的百分号编码，没有被整理成 DTO |
| 两套订单推送 | 441 用驼峰和 `wmAppOrderFoods`；172 用蛇形和 `detail` | 四份订单样本只有 441 这一套字段名 |
| `status=2` | 441 状态说明没有 2，172 有 2 但没有样本 | status 2 文件的字段名仍是 `payType`、`originalPrice`、`wmAppOrderFoods` |
| 商品价 | 核验记录没有单列商品行缺价 | 四份订单样本的商品对象都没有 `original_price`、`actual_price`，有 `price` |
| 状态 8、9 | 无 `delivery_available` | 顶层字段数 59；status 2 和 4 是 60 |
| 部分退款 | 样本有 205 参数表没有的 `incmp_code`、`incmp_modules`、`ctime` | part 与 agree 的顶层字段都是 17 个，商品对象字段名一致 |
| 签名 | 样本 `sig` 已替换，算法条文在指南第 42 页 | 文件里的值是 `REDACTED`，不能复核 |
| 响应 | 已查看页面的示例是 `{"data":"ok"}` | 样本目录没有响应体。代码返回 `data=ok`、`data=400`、`data=err` |

脱敏替换了手机号、姓名、地址、门店名、坐标、订单号、退款单号、门店编码和签名。金额、状态、字段名、空数组和字段缺失按原记录保留。因此这些文件能审查结构，不能当作未改动的原始字节，也不能重做验签。

## 4. 原始字段映射表

旧系统回调没有美团专用 DTO。`MeituanCallbackPayloadCodec` 把 form 解成 `ObjectNode`，字段名保持原文。下表的「业务字段」是 `Canonical*Mutation` 里的赋值。V2 没有同名标准字段，全部待定义。没有代码赋值的格写「待确认」，不按名字猜测。

| 原始字段 | 出现位置 | 旧系统业务字段 | V2 | 证据 |
|---|---|---|---|---|
| `order_id` | 订单、配送、出餐、退款样本 | `platformOrderId`；入口对象 ID 也取它 | 待定义 | VERIFIED_SAMPLE + VERIFIED_CODE |
| `wm_order_id_view` | 订单、出餐、配送样本 | 待确认。映射代码没有读它 | 待定义 | 样本有，代码未用 |
| `app_poi_code` | 上述样本 | `platformShopId` | 待定义 | VERIFIED_CODE |
| `app_id` | 样本都有 | 验签配置选择；商品行 `sourceMerchantCode` | 待定义 | VERIFIED_CODE |
| `status` | 四份订单样本 | `2/4/8/9` → `CREATED/ACCEPTED/COMPLETED/CANCELLED`，并写入 `sourceOrderStatus` | 待定义 | VERIFIED_CODE。`status=2` 与 441 冲突 |
| `op_type` | 四份订单样本均为 0 | 待确认。订单映射没有读它 | 待定义 | 不能当成取消操作人 |
| `wmAppOrderFoods` | 四份订单样本 | 有数组且价格齐全才写商品事实 | 待定义 | 本批样本价格不齐全，见下行 |
| `wmAppOrderFoods[].original_price`、`actual_price` | 四份订单样本都没有 | 原价、现价只认这两个名字。`price` 被注释排除 | 待定义 | 样本缺失。不能把 `price` 映射过去 |
| `wmAppOrderFoods[].quantity`、`boxPrice`、`box_num` | 四份订单样本有 | 数量、包装费。`box_num` 不再乘数量 | 待定义 | VERIFIED_SAMPLE + VERIFIED_CODE。因整行缺原价，`detailReady` 为假，本回调不写商品行 |
| `wmAppOrderFoods[].mtSpuId`、`mtSkuId`、`detailId` | 样本有 | `platformItemId`、`platformSkuId`、行键优先 `detailId` | 待定义 | VERIFIED_CODE。同上，本回调不落商品事实 |
| `originalPrice` | 订单样本 | `orderOriginalAmount` 与 `orderDiscountBaseAmount`，元转分 | 待定义 | VERIFIED_CODE |
| `activity[].reduceFee`、`poiCharge`、`mtCharge`、`type` | status 2 样本有 | 优惠额、商家承担、平台承担、优惠类型 | 待定义 | VERIFIED_CODE。子字段单位仍是既有核验里的 OFFICIAL_DOC_UNCONFIRMED |
| `total` | 订单样本 | `orderAfterDiscountAmount` 与 `userPayAmount`；`payType=2` 时再写入收款 `paidAmount` | 待定义 | 订单金额是代码映射。收款事实是旧系统行为，V2 契约禁止继承 |
| `shippingFee` | 订单样本 | `userDeliveryFeeAmount` | 待定义 | VERIFIED_CODE |
| `poiReceiveDetail.onlinePayment`、`wmPoiReceiveCent`、`logisticsFee` | 订单样本有 | 订单回调映射没有读这些嵌套字段。详情查询路径才把根上的 `wmPoiReceiveCent` 写入 `merchantEstimatedIncomeAmount` | 待定义 | 样本有。回调映射待确认，不能从查询字段倒推 |
| `payType` | 四份订单样本均为 2 | `sourcePaymentStatus`；`2` 得到 `PaymentStatus.PAID`，并作为收款事实条件 | 待定义 | 它不是支付交易号，也不是支付渠道 |
| `ctime` | 订单样本；退款样本也有 | 订单创建时间；在线支付时兼作 `paidTime`。退款申请时间 | 待定义 | VERIFIED_CODE。订单支付时间不是独立支付完成时间 |
| `refund_id` | part 与 agree 为同一虚构号 | 与 `order_id` 拼成 `refundId` | 待定义 | VERIFIED_SAMPLE + VERIFIED_CODE。不是支付交易号 |
| `notify_type` | part、agree | `part` 处理中，`agree` 成功，`reject` 驳回，`cancelRefund` 关闭 | 待定义 | 后两个没有样本。`agree` 不是到账 |
| `money` | 退款样本 | `refundAmount`，元转分 | 待定义 | VERIFIED_CODE。既有核验写明空串不是 0；这两份样本不是空串 |
| `res_type` | 两份退款样本均为 2 | 代运营回调的退款状态取 `notify_type`，不取 `res_type`。`res_type` 只在退款详情查询映射里使用 | 待定义 | 回调路径待确认 |
| `food[].count`、`refund_price`、`mt_sku_id` | 退款样本有 | `refundQuantity`、退款金额、`platformSkuId` | 待定义 | VERIFIED_CODE |
| `logistics_status` | 配送样本为 20 | 履约状态。代码登记了 0、5、10、15、20、40、100、200 | 待定义 | 只有 20 有发布文件 |
| `food_done_status`、`on_time_status` | 四份出餐考核 | 拼成状态键后写履约 | 待定义 | VERIFIED_CODE |
| `mealDone` 的 `source` | 出餐完成样本有该字段 | 待确认。没有读取代码 | 待定义 | 样本有，处理无 |

内部订单 ID、支付状态流水号、退款到账状态在这批原文里没有对应字段。不补空映射。

## 5. 旧系统接收和处理链路

代码链路如下。除样本已证明的入口报文外，其余步骤没有生产调用证明。

1. Nginx 将 `/mt/` 转到 Ingress。这是此前生产证据里的路由，不是本轮新查。
2. `MeituanController` 只接受白名单事件。空 POST 直接返回 `{"data":"ok"}`，不入库。
3. 非空 POST 把原始字符串交给 `ThirdpartyCallbackIngressTemplate`。先两次 URL 解码并验签，再按字节写入 Storage，然后写 `trade_thirdparty_event`。
4. `analysisEligible` 对美团默认是 true。非京东来源会调用 `ThirdpartyCallbackKafkaPublisher`，Topic 常量是 `thirdPartyCallbacks`，发布系统 `trade-ingress`，美团分区号是 3。生产 Topic 清单没有核完。
5. `MeituanTradeEventHandler` 只处理 `managedCancelAndConfirmOrder`、`partiallyRefundedOrderManaged`、`managedDeliveryStatus`、`mealAssessmentOperationPushUrl`，以及内部的订单详情和退款详情查询。`mealDone`、`acceptedOrder`、`canceledOrder`、`fullyRefundedOrder`、`orderInfoChanged` 进入后得到空变更集。
6. 订单回调在商品原价和现价不齐时不写商品事实。支付映射另把 `total` 写成收款。退款 `agree` 写成退款成功。
7. Doris 事实表存在，采集时 `doris_rw` 在写这些表。没有把某一份美团样本对到某一行。

验签实现是：去掉 `sig`，参数名排序后拼 `url?key=value...secret`，UTF-8 MD5 小写十六进制。解码在验签前做了两次。指南第 42 页的空值参与和两次解码尚未用未脱敏原文复核。失败响应是 `{"data":"400"}` 或 `{"data":"err"}`。

## 6. 尚缺失的证据

- 接单应用「推送订单URL」「推送用户或客服取消订单」「推送全额退款信息」「推送部分退款信息」的脱敏 form。
- 同一非接单订单从 `status` 2 到 4、8 或 9 的成套报文，以及它在 Doris 中的订单、商品、收款、退款行。本轮禁止再查生产库。
- 部分退款 `reject`、`cancelRefund`，以及同一订单的第二个 `refund_id`。
- `original_price` 与 `actual_price` 是否会在别的回调订阅下出现。当前四份样本没有。订单详情查询 JSON 是另一份接口，不能补进回调样本。
- 原始 HTTP 请求头、`Content-Type`、响应体，以及未替换的 `sig`。密钥不能进入仓库。
- `thirdPartyCallbacks` 在生产 Kafka 上的分区、保留时间和消费位点。
- `mealDone` 进入后被丢弃，是代码结论，没有生产消费日志。
- V2 标准订单、支付、退款字段。

## 7. V2 要继承和要避开的问题

继承这些已经由样本和官方页钉住的约束：

- 先存原始 form 字节，再解析。嵌套 JSON 单独解码，原始字段名不改。
- 接单与非接单是两套 AppID、两套字段名，回调地址不能复用。
- 成功 ACK 使用 `{"data":"ok"}`。空探测请求不入库。
- 订单、支付观察、退款分开。没有支付交易号就只有支付观察。
- `notify_type=agree` 不是到账。`status=9` 不能提供 `deal_op_type`。
- 金额单位按字段保留。`total` 与 `onlinePayment` 是元和分的对应观察，不能相加。

避开旧系统这些做法：

- 不要把 `total` 写成 `ORDER_PAY:{订单号}` 收款事实。
- 不要把 `price` 填进原价或现价。
- 不要把 `agree` 或 `res_type=2` 写成到账成功。
- 不要用 `status=2` 的代运营 form 实现 172，也不要用 `status=9` 实现 199。
- 不要把白名单里收到、但 Analytics 直接丢弃的事件当成已经处理。`mealDone` 就是这样。
- 不要把订单详情查询响应混进回调解析。

## 8. 下一步最小补充证据

仍不要全量回扫生产表。每项只取一份脱敏 form 或一条不含个人信息的对照。

| 顺序 | 要补的证据 | 原因 |
|---|---|---|
| 1 | 确认要接入的是接单 AppID 还是现有非接单 AppID，以及已订阅的回调名 | 不决定这个，字段映射无法冻结 |
| 2 | 若走接单：172、199、202、205 各一份脱敏 form，保留字段名和 `sig` 的有无，不保留密钥 | 当前主链路样本都不是这些接口 |
| 3 | 用测试应用密钥对一份未脱敏原文做一次验签，结果只记成功或失败 | 现在样本不能验 |
| 4 | 若继续用非接单样本做商品：找到带 `original_price` 和 `actual_price` 的回调，或明确商品金额只来自详情查询 | 现有四份订单样本写不出商品金额 |
| 5 | 定义 V2 的订单、支付观察、退款字段后，再把第 4 节待定义列填上 | 现在没有目标字段 |

在 1 和 2 完成之前，不把美团订单、支付、退款标准化列入可开发范围。原文留存切片仍以接入契约第 7 节为准。
