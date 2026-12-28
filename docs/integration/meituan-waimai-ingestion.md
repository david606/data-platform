# 美团外卖首期接入契约与实施边界

- 状态：实施输入基线（部分字段待真实报文核验）
- 适用工程：MTX Data Platform（新工程）
- 来源：美团外卖商家技术合作中心
- 首期范围：订单、支付信息、退款信息的接收、原始留存、标准化和查询
- 明确不做：替代美团或商家交易系统执行接单、取消、支付、退款等交易操作
- 2026-12-06 报文核验记录：[美团外卖回调报文核验](meituan-waimai-payload-analysis.md)，脱敏样本在 [samples/meituan](samples/meituan/README.md)。该记录不是已冻结契约。
- **2026-12-28 实现状态说明（必须与下文区分）**：本文是**接入契约与实施边界**，描述官方约束与目标范围，不代表全部已实现。当前代码实现订单状态 441、**非接单配送观察级 ODS**（独立 `sourceId=meituan-waimai-delivery`，`taskType=MEITUAN_DELIVERY_OBSERVATION`，表 `ods_meituan_delivery`）、**出餐观察级 ODS**（独立 `sourceId=meituan-waimai-meal`，`taskType=MEITUAN_MEAL_OBSERVATION`，表 `ods_meituan_meal`，855 与 969 分别保存），以及**代运营部分退款观察级 ODS**（独立 `sourceId=meituan-waimai-refund`，仅已有样本的 `part` / `agree`）。440 / 855 / 969 的 `business_event_type` 仍是 `ORDER`。`logistics_status`、`food_done_status`、`on_time_status` 原样保存。`agree` 只表示来源同意，不是到账成功；本切片不发明支付交易号、到账状态、出餐完成时间或退款与原支付的关联。全额退款、`reject` / `cancelRefund`、接单 205 仍明确拒绝。当前实现状态以 [业务扩展开发指南](../development/business-extension-guide.md) §8.4 为准。
- **2026-12-28 440 dev 端到端（测试密钥）**：脱敏样本 `samples/meituan/order/non-accepting-delivery-status.form` POST `/delivery-status` 得到 `{"data":"ok"}`；`ingestion_record.source_id=meituan-waimai-delivery`；Worker `task_type=MEITUAN_DELIVERY_OBSERVATION` 且 `SUCCEEDED`，未出现 `MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED_440`；Doris `ods_meituan_delivery.raw_logistics_status=20`（样本原值）；Manifest / Validation / Publication / Pointer revision=1；Data Service 按 `orderId` 精确查询成功。验签使用 `.env.dev` 测试密钥重算 `sig`，**不是**真实美团平台验签。441 与退款已发布 Pointer 未变。
- **2026-12-28 855/969 出餐观察 dev 端到端（测试密钥）**：样本 `meal-assessment-food-done-1-on-time-2.form` POST `/meal-assessment`、`meal-done.form` POST `/meal-done`，均 `{"data":"ok"}`。`ingestion_record.source_id=meituan-waimai-meal`，`business_event_type=ORDER`，`signature_status=VERIFIED`。Worker 两次均为 `task_type=MEITUAN_MEAL_OBSERVATION` 且 `SUCCEEDED`，独立 Claim。Doris `ods_meituan_meal` 两行：855 `order_id=9000000000000000007`、`food_done_status=1`、`on_time_status=2`、`not_on_time_reason_type` 为 NULL、969 专属列为 NULL；969 `order_id=9000000000000011`、`raw_source=0`、`wm_order_id_view=900000000000000009`、855 专属列为 NULL。先后发布后 Pointer revision=1 再 =2。当前 Pointer（rev 2，单 member）按 `orderId` 查 969 返回 1 行；查 855 对当前快照返回 0 行（平台 Pointer 只暴露最新一份 Worker 输出）。钉住 855 的 `datasetVersionId=version-70c9d4cec3c6748cc43b469ffe225c31` 查询返回 1 行。验签使用 `.env.active` 测试密钥重算 `sig`，**不是**真实美团平台验签。441 / 440 / 退款 Pointer 与对应 ODS 行数未变。其余三份 855 样本变体本次未再走发布查询，由单测覆盖。

## 1. 实施目标

首期以美团外卖为第一个真实来源，打通：

美团外卖回调 → Ingestion → 原始消息可靠留存 → Kafka → Pipeline/Worker → Doris ODS/DWD → Data Service 查询。

平台只接收和分析来源事实。来源事实不完整时必须保留缺失状态和证据，不得推断或伪造支付流水、退款流水或金额。

## 2. 已核验的官方接入约束

以下结论来自美团外卖商家技术合作中心公开文档，具体门店、应用授权和生产回调配置仍需在实际商家应用中核对。

1. 官方订单推送方案包含已支付订单、已确认订单、已完成订单、用户/客服取消、全额退款、部分退款等不同推送类型。已支付订单推送为必接项且需要接单绑定；已确认订单推送已不再必接。不能只订阅一个订单状态回调就认为覆盖了订单、支付和退款全链路。
2. 接收已支付订单、用户或客服取消、全额退款、部分退款需要接单应用并完成门店接单绑定。非接单应用不能代替接单应用接收这些主推送，回调地址也不能复用。非接单另有「代运营订单确认完成取消回调」和「代运营订单配送回调」，字段名与接单推送不同。
3. 已核验写明协议的订单、配送、出餐回调使用 HTTP POST，`Content-Type` 为 `application/x-www-form-urlencoded; charset=UTF-8`。复杂对象或数组是 form 字段里的 JSON 字符串。取消和退款文档的响应示例也是 `{"data":"ok"}`，但这两类页面没有写 HTTP Method，不能从订单页的 POST 直接套用。
4. 已逐页看到响应示例 `{"data":"ok"}` 的回调，不能只返回 HTTP 200 或 `{"message":"ok"}`。指南第 4 页把这句话写在订单推送方案的注意事项里。非接单 441、440、855、969 各自写了 `data=ok`，但没有写「HTTP 200 不够」。
5. 指南第 4 页写明推送失败会重试；商家已在手机或 PC 端接单并改变状态时，平台可能不再重试该次推单。担心漏单时要同时接收相关状态推送，并用异常订单拉取兜底。该页没有给出重试次数和间隔。全额退款页另外要求退款消息和取消消息幂等，不依赖固定到达顺序。这句话没有推广到所有回调。
6. 签名规则在指南第 42 页：除 `sig` 外参数按名字母序连接，UTF-8 MD5 小写十六进制；推送验签写了两次解码，空值也要参与。退款页还记录回调地址端口使用 80 或 8080，正式网络配置时需单独核对。退款 `notify_type` 的 apply、agree、reject、cancelRefund 是不同节点，agree 不是到账。餐饮外卖退款推送不提供到账成功或失败。
7. 美团配送独立产品线的配送回调，不等同于美团外卖商家订单回调。本期只实现商家外卖订单来源。非接单配送状态 440 仍属于外卖开放平台，不并入配送独立产品线。

官方文档：
- 订单推送方案：https://developer.waimai.meituan.com/home/guide/4
- 接单与非接单授权：https://developer.waimai.meituan.com/home/guide/46
- 签名：https://developer.waimai.meituan.com/home/guide/42
- 退款推送的签名、参数排序及回调端口要求：https://developer.waimai.meituan.com/home/doc/market/19
- 已支付订单（必接，接单）：https://developer.waimai.meituan.com/home/docDetail/172
- 已确认订单（已不再必接）：https://developer.waimai.meituan.com/home/docDetail/175
- 用户或客服取消（必接）：https://developer.waimai.meituan.com/home/docDetail/199
- 全额退款（必接）：https://developer.waimai.meituan.com/home/docDetail/202
- 部分退款（必接）：https://developer.waimai.meituan.com/home/docDetail/205
- 非接单订单状态：https://developer.waimai.meituan.com/home/docDetail/441
- 非接单配送状态：https://developer.waimai.meituan.com/home/docDetail/440
- 订单信息修改回调：https://developer.waimai.meituan.com/home/docDetail/292

## 3. 事件分类与处理边界

| 来源事件类别 | 平台内部事件类别 | 处理要求 |
| --- | --- | --- |
| 已支付订单推送 | ORDER / PAYMENT_OBSERVATION | 原始消息独立留存；订单事实与支付观察分开。不能仅凭订单总价创建已核实支付流水 |
| 已确认、已完成订单推送 | ORDER_STATUS | 以来源事件时间、来源状态和版本信息处理乱序；不按到达顺序简单覆盖 |
| 用户/客服取消订单推送 | ORDER_STATUS / ORDER_CANCELLATION | 保留取消来源和时间；不能把取消直接等价为退款成功 |
| 全额、部分退款推送 | REFUND | 以来源退款标识建立独立退款事实；支持多次退款和状态更新 |
| 退款状态（成功/失败） | REFUND_STATUS | 作为退款生命周期状态处理，不与退款申请事件合并 |
| 配送、出餐状态 | FULFILLMENT_STATUS | 作为订单履约附属事实，不冒充订单、支付或退款事实 |

上表是平台内部分类，不是对美团全部官方事件名和 payload 字段的最终冻结。2026-12-06 已核实：当前生产样本属于非接单代运营回调，不能填到「已支付订单推送」这一行。每类事件的订阅项、字段、签名、ACK 和重试仍以该回调自己的官方页面和真实请求为准。

## 4. 真实样本已知情况与限制

2026-12-06 从历史生产库重新提取了原始 form，并对照当日官方页面核验。脱敏文件和字段矩阵见第 1 节链接。历史 trade-flow 的解析代码仍然只是调查输入。

已经按生产原文核实：
- 非接单代运营订单状态、配送状态、出餐考核、出餐完成是 form，不是整体 JSON。
- 订单状态样本含 `status` 2、4、8、9。官方 441 的状态说明只列了 4、8、9，因此 `status=2` 与 441 的文字冲突；它也不是接单必接 172 的样本，因为字段名是 `payType`、`originalPrice`、`poiReceiveDetail`，不是 172 的蛇形字段。
- 配送样本含 `logistics_status` 0、5、10、15、20、40、100、200。440 页没有给出完整枚举。
- 出餐考核样本覆盖 `food_done_status` 1、2、3 与 `on_time_status` 0、1、2，与 855 的说明一致。
- 代运营部分退款有 `notify_type=part` 和 `agree`，以及独立 `refund_id`。没有全额退款、驳回、用户撤销，也没有到账成功或失败报文。
- 订单和退款报文都没有支付交易号。`payType=2` 只表示在线支付。

仍未重新测量、因此继续待确认：
- 此前记录过 77,224 bytes 的原始 payload。本次抽到的订单正文约 5–9 KB。接收端仍不能用过小的固定请求体限制，但 77,224 这个上界本次没有再次量到。

旧 trade-flow 把订单 `total` 写成支付事实的做法不作为本平台依据。

## 5. V2 接入端必须遵守的规则

1. 原始请求体必须先可靠留存，再进行业务解析；解析失败也不能丢失原始证据。
2. 保存原始 body bytes、原始 Content-Type、收到的 form 参数、来源应用/门店标识（若存在）、接收时间、Correlation ID、签名校验结果和解析状态。
3. 对 form 参数先按协议解码；复杂字段单独 JSON 解析。保留原始字段名和值，不在原始层重命名或覆盖。
4. 签名校验必须在接受其为可信来源事实前完成。签名规则按当前官方文档实现；不得硬编码只签某几个已知参数。
5. 接收响应与异步处理分离：只有原始消息成功持久化并获得可靠处理凭据后，才能向美团返回成功 ACK。Kafka 投递失败时必须有可恢复的持久化状态，不能 ACK 后丢弃消息。
6. 幂等身份优先使用官方稳定事件 ID；若某类回调没有事件 ID，必须在读取真实字段后定义可证明稳定的组合键，不能预先猜测。
7. 处理乱序时保留每次来源观察；标准事实更新采用来源事件时间/来源版本及明确状态迁移规则，不以最后到达者无条件覆盖。
8. 订单、支付观察、支付流水、退款、退款状态分别建模。缺少真实支付交易标识或支付明细时，只能记录订单支付状态/金额观察，不得伪造独立支付流水。
9. 原始金额、币种、单位、精度和来源字段单独保留。已确认订单文档中的 `total` 是总价，`wmPoiReceiveCent` 是商家应收（单位分），二者不能互换；商家应收不是结算额。
10. 用户手机号、地址等个人信息按最小必要原则处理，不写入普通业务日志。

## 6. 当前阻塞项（完成后才冻结字段映射）

| 阻塞项 | 当前证据 | 下一步核验 |
| --- | --- | --- |
| 接单应用身份与门店绑定 | 已支付订单必接且需接单绑定；已确认订单推送已非必接。生产留存的是非接单代运营回调 | 确认要接入的是接单 AppID 还是现有非接单 AppID，以及已订阅的回调名 |
| 已支付订单真实请求 | 172 为接单必接推送，本次没有该 form。非接单样本有 `status=2`，字段名不属于 172 | 从接单应用的「推送订单URL」取得脱敏 form 后，才能映射 172 |
| 支付成功/失败及交易标识 | 172 与 441 都没有支付交易号。`pay_type` 官方写明非支付渠道 | 无交易 ID 时只保留 PAYMENT_OBSERVATION，不建支付流水 |
| 全额退款、退款驳回、用户撤销、到账结果 | 只有代运营部分退款的 part 与 agree。官方写明退款推送不是到账通知 | 从接单应用抓全额退款和 `reject`、`cancelRefund`。不要等待到账失败回调 |
| 用户与客服取消的区分 | 199 用 `deal_op_type`。非接单 `status=9` 没有这个字段 | 取得 199 的脱敏 form |
| 签名验证 | 指南第 42 页给出排序、MD5、两次解码和空值拼接。退款页另有 80 或 8080 端口要求。样本中的 `sig` 已删除，尚未用密钥复核 | 用测试应用密钥对原始 form 做一次验签，并在正式回调网络核对端口 |
| ACK 与重试 | 已查看的回调响应示例都是 `{"data":"ok"}`。重试次数、间隔、响应时限仍未在各页写明。取消和退款页未写 HTTP Method | 不把指南第 4 页的重试说明套到 441、440、855、969 |
| 订单详情补拉 | 指南第 4 页建议异常订单拉取兜底。查询响应字段名与回调不同 | 确认查询接口授权和限频；查询 JSON 不得混进回调解析 |

## 7. 第一轮工程验收

第一轮只交付一个可运行的美团回调接入纵向切片：

- 可接收真实格式的 POST form；
- 对原始请求进行持久化；
- 完成签名校验（以当前官方签名规则为准）；
- 重复回调不会重复生成接入记录；
- 返回美团要求的成功 ACK；
- Kafka 暂时不可用时不会出现 ACK 后消息丢失；
- 可按来源事件类型和订单标识查询接入记录；
- 使用已发布的脱敏 form 覆盖非接单订单状态、配送、出餐，以及代运营部分退款 part/agree 的观察级 ODS 接入；
- 没有支付交易号的报文只显示支付观察，不生成支付流水；尚未取得的接单必接报文保持缺失，不用代运营报文顶替。

本轮不提前建设全量调度 DAG、通用插件市场、复杂元数据血缘或多计算引擎能力。
