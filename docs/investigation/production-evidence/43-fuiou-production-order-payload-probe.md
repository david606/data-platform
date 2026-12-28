# 43 富友真实生产订单回调探测报告

- 文档类型：调查记录。不是 V2 接入契约，不是 ODS 设计冻结，不能覆盖 [41 POS 堂食协议审查](41-pos-dine-in-protocol-and-payload-audit.md) 中「接口副本未经官方复核」的结论。
- 探测日：2026-12-28。只读。未改旧系统代码、未写库、未补推、未 commit。
- 数据来源：本会话对生产 MySQL `trade_flow` 的轻量只读查询输出（见第 2 节）。仓库内原先没有独立探测结果文件，也没有 `docs/integration/samples/fuiou/`。本文件是对那次成功输出的整理，不重新探测。
- 明确排除：任务 567788（经隧道对 100 张 `trade_storage_*` 做 `GROUP BY content_storage_type` 全量统计，约 10 分钟后 SIGTERM，无输出）。其后成功的轻量脚本（最近 3,000 / 10,000 条事件 + 按 SHA 分表读 BLOB）才是正文依据。

## 证据等级

| 等级 | 含义 | 本文件用法 |
|---|---|---|
| VERIFIED_PRODUCTION | 生产库只读查询直接看到 | 事件条数、时间范围、最近样本的 `orderType`/`pushType`、BLOB 可读、脱敏结构 |
| VERIFIED_CODE | 旧 `trade-flow` 代码/DDL | 存储表、分片算法、回调链路、代码如何排除外卖 |
| INFERRED_COPY | 仓库接口副本 `trade-flow/docs/references/fuiou/api.md` | `orderType` 中文文案；未经富友官方复核 |
| UNCONFIRMED | 业务语义仍待确认 | 「01=堂食」「03=收银即堂食支付」等 |

## 1. 四个必须先回答的问题

| # | 问题 | 结论 | 等级 |
|---|---|---|---|
| 1 | 是否已经找到真实富友堂食订单样本？ | **找到了生产原文中 `orderType="01"` 的订单回调**（最近 10,000 条里 62 条；抽出过完整 JSON）。**不能**把该码直接写成已核实的「堂食餐单」：抽出的 `01` 样本商品名为「台卡支付」、`payType=JSAPI`、`channelType=00`，更像扫码/台卡支付快照，不是多菜品堂食单。 | 报文存在：VERIFIED_PRODUCTION；是否堂食餐单：UNCONFIRMED |
| 2 | 是否能可靠识别堂食与外卖？ | **能按报文 `orderType` 机械分桶**（生产近期仅见 `01`/`02`/`03`）。**不能**把分桶冻结成业务「堂食 vs 外卖」：`02` 有配送字段，与副本「外卖」及代码排除逻辑一致；`03` 是近期主力且带收银字段，副本写成收银机支付；`01` 占比极低且抽出样本不像典型堂食餐单。 | 分桶：VERIFIED_PRODUCTION；业务映射：UNCONFIRMED + INFERRED_COPY + VERIFIED_CODE |
| 3 | 是否具备设计 `ods_fuiou_order` 的业务依据？ | **不具备冻结堂食 ODS 列语义的依据。** 已具备：入口、存储位置、JSON 嵌套形状、近期类型 mix。**不具备**：官方类型文案、`01` 真实业务形态、`03` 与堂食订单的支付关联规则、金额单位与时间纪元、全历史类型占比、请求头。把 `01+02+03` 合成一张「堂食 ODS」会混入外卖。 | 结构可见：VERIFIED_PRODUCTION；开工冻结：否 |
| 4 | 还缺少哪些必须确认的字段或业务语义？ | 见第 10 节。优先：`orderType` 官方定义、`01` 与「台卡支付」关系、`03` 是否独立收银单、时间戳纪元、金额单位、`pushType` 是否只有 `1`/`3`、无 `source_object_id` 的历史行。 | — |

## 2. 探测范围与原始结果位置

| 项 | 内容 |
|---|---|
| 仓库 | data-platform 当时分支 `feature/developer-edition-example`，HEAD `f69231da`，工作区干净 |
| 旧系统代码 | `/Users/waynegao/Workspace/projects/pbzProjects/trade-flow`（只读） |
| 生产库 | 经 SSH Host `statistics`（`VM-0-7-ubuntu`）访问本机 MySQL `trade_flow`；账号只读 `flink_cdc`。本机直连 `172.21.0.7:3306` 当时不通 |
| 未执行 | INSERT/UPDATE/DELETE；100 分表全量 `content_storage_type` 汇总；归档文件批量读取；伪造样本 |
| 原始输出落点 | 本会话助手回复与终端输出，**未另存 JSON/CSV**。可复核语句见第 3、5 节。对话归档：[富友生产回调探测](../../../../.grok/agent-host-daemon/projects/Users-waynegao-Workspace-projects-learn-data-platform/agent-transcripts/7017c864-7ab2-467e-b28b-4ac9be71c049/7017c864-7ab2-467e-b28b-4ac9be71c049.jsonl)（仓库外路径，不进入日常开发加载） |

## 3. 2,156 万条：口径与来源

**口径（VERIFIED_PRODUCTION）**：`trade_flow.trade_order_event` 中 `source_system = 1`（代码：富友/富智云）的 **行数**，不是去重订单数，也不是仍热存储的 BLOB 数。

查询（2026-12-28，SSH `statistics` 上本地 mysql）：

```sql
SELECT COUNT(*) FROM trade_order_event WHERE source_system=1;
SELECT COUNT(*) FROM trade_payment_event WHERE source_system=1;
SELECT MIN(received_time), MAX(received_time)
  FROM trade_order_event WHERE source_system=1;
SELECT COUNT(*) FROM trade_order_event
  WHERE source_system=1 AND source_object_id IS NULL;
```

| 指标 | 结果 | 说明 |
|---|---|---|
| 富友订单事件 | **21,561,096** | 每次验签通过并落事件一行；同一 `orderNo` 可有多版本/`pushType` |
| 富友支付事件 | **21,749,273** | 独立入口 `POST /payment/store-push`，**不是**本报告的订单原文 |
| 订单 `received_time` | 2026-07-27 18:47:20.134 ～ 2026-12-28 15:32:19.655 | 查询窗口内仍在写入 |
| `source_object_id` 为空 | **2,116,923** | 历史 `LEGACY_UNROUTED`；不能按订单号关联 |

**不是**：全库 JSON 解析后的「堂食订单数」；不是 Storage BLOB 现存行数；不是去重 `orderNo`。

## 4. 存储位置与关联方式

VERIFIED_CODE（DDL `docs/sql/init/trade-flow-init.sql`，写入 `LocalStorageAdapter` / `OrderController.storePush`）。

```
POST /order/store-push  JSON Body
  → 验签（keySign，失败不写 Storage）
  → trade_storage_{00..99} 元数据 + trade_storage_blob_{00..99}.content 全文
  → FuiouOrderPayloadParser：orderNo / keySign / pushType+recUpdTm
  → trade_order_event.raw_id + payload_sha256
```

| 对象 | 保存 | 不保存 |
|---|---|---|
| 请求 JSON Body | 完整 UTF-8 字节，`MEDIUMBLOB` | — |
| `received_time` | Storage 与事件表 DATETIME(3) | — |
| `source_system` / `content_type` | 富友=1，订单=1 | — |
| HTTP 头、IP、Content-Type | — | **未保存**（控制器仅 `@RequestBody String`） |
| `keySign` | 在 Body 内原样保存 | 报告中输出为占位，不回放完整签名 |

**分片（VERIFIED_CODE）**：`shard = BigInteger(1, payload_sha256).mod(100)` → `trade_storage_{shard}` / `trade_storage_blob_{shard}`。查询必须带 `(id, payload_sha256)`。

**事件 → 原文**：`trade_order_event.raw_id` = Storage `id`。

**订单 → 支付（抽查，VERIFIED_PRODUCTION）**：同一 `source_object_id` 可命中 `trade_payment_event`；`raw_id` 不同（订单/支付各一份正文）。抽查 1 组：订单事件 id `21578231` 与支付事件 id `21754899` 同源对象键。对象键值不在此列出。

**可读性**：最近 3,000 条与最近 10,000 条订单事件对应 BLOB **全部可读**（`content_storage_type=1`）。更早行可能已归档到 `/mnt/storage_archive/trade-storage-archive`（主机目录存在；**未**做 100 表归档占比统计）。

## 5. `orderType` / `pushType` 分布

**全库 2,156 万条 JSON 未扫描。** 下表仅为 `ORDER BY id DESC` 的最近事件，且 BLOB 全部解析成功。

### 5.1 最近 3,000 条（VERIFIED_PRODUCTION）

| orderType | 条数 | pushType | 条数 |
|---|---|---|---|
| `03` | 1,903 | `1` | 2,950 |
| `02` | 1,082 | `3` | 50 |
| `01` | 15 | 其他 | 0（本窗口） |

### 5.2 最近 10,000 条（VERIFIED_PRODUCTION）

| orderType | 条数 | 占本窗口 |
|---|---|---|
| `03` | 6,353 | 63.5% |
| `02` | 3,585 | 35.9% |
| `01` | 62 | 0.6% |

| pushType | 条数 | 代码含义（VERIFIED_CODE，`FuiouOrderMessageVersionRules`） |
|---|---|---|
| `1` | 9,796 | 支付成功类推送，version rank=10 |
| `3` | 204 | 退款类推送，version rank=20 |
| 其他 | 0（本窗口） | 非 `1`/`3` 会在 Ingress 解析阶段失败 |

近期生产 **以收银机码 `03` 和外卖码 `02` 为主，`01` 很少**。不得把 2,156 万行整体称为堂食流量。

## 6. 订单类型与堂食 / 外卖

| 码 | 接口副本（INFERRED_COPY） | 代码（VERIFIED_CODE） | 生产报文观察（VERIFIED_PRODUCTION） |
|---|---|---|---|
| `01` | 「小程序堂食订单类型」 | 堂食处理路径会进入；非 `isDelivery` | 存在。抽出样本：`channelType=00`，`expressAmt=0`，`payType=JSAPI`，明细 `goodsName=台卡支付`。**未证明**是堂食菜品单 |
| `02` | 「外卖」 | `FuiouEventClassifier.isDelivery`：**排除出堂食 CDM** | 抽出样本：`channelType=21`，`expressAmt`/`deliverTm`/`contactMobile` 非空，`isThirdOrder=1`。与外卖特征一致 |
| `03` | 「收银机支付」 | 支付路径另有 `orderInfoType`；**不能直接当堂食订单** | 近期最多。抽出样本：`cashierId`、`channelType=01`、`openTableTm`、无配送费。是收银场景快照，**不是**已核实的堂食主单 |

因此：**识别外卖候选可以用 `orderType=02`（代码+报文形态一致）；识别「堂食餐单」不能只用 `01`，更不能把 `03` 算进去。**

## 7. 字段实际格式（来自抽出的生产 JSON）

等级：VERIFIED_PRODUCTION（三份 `01`/`02`/`03` 各一）。单位与纪元 UNCONFIRMED。

| 字段 | JSON 类型 | 生产形态 | 备注 |
|---|---|---|---|
| `orderType` | string | `"01"` `"02"` `"03"` | 两位数字串，不是整数 |
| `pushType` | string | `"1"` `"3"` | 不是 `"01"` |
| `orderState` | string | 如 `"03"` `"04"` `"05"` `"99"` | `99` 见于 `pushType=3` 抽查 |
| `orderNo` | **number** | 十位量级整数 | 事件表写成 VARCHAR `source_object_id` |
| `shopId` | number | 整数 | — |
| `mchntCd` | string | 商户号 | 报告脱敏 |
| `keySign` | string | 32 位 hex MD5 | 不输出真值 |
| `paySsn` | string | 非空（三份样本均有键） | 值脱敏；**未**对照支付回调原文 |
| `payAmt` / `orderAmt` / `orderDisAmt` / `expressAmt` 等 | number | 整数（偶有 `cashierDiscount` 为小数） | 副本倾向「分」；**本轮未向业务确认单位** |
| `goodsNumber` | number | 如 `1.0` `4.0` | 浮点 |
| `recUpdTm` / `crtTm` / `payTm` / `finshTm` 等 | number | 13 位毫秒量级，样例约 `1798443…` | **不是**已核对的 Unix 纪元；与 `finshDate="2026-12-28"` 并存 |
| `finshDate` | string | `"2026-12-28"` | 字段名拼写 `finsh` |
| `deliverTm` | string | `""` 或 `"立即送达"` | `02` 非空 |
| `phone` / `contactMobile` / `memberName` | string | 堂食/收银样本常 `""`；外卖样本有值 | 报告中一律脱敏 |
| `orderDetailInfos` | array of object | 商品行；含 `orderGoodsSpecs` `packageDetailList` 空数组 | 结构稳定出现 |
| 空值 | `""` / `0` / `[]` | 缺省是空串或 0，少见 JSON `null` | 保留原类型 |

## 8. 脱敏 JSON 样本

规则：保留字段名、类型、嵌套、空串/0/[] 和枚举原值；脱敏订单号、店名、手机、openid、流水、签名、商户号、姓名；**不发明字段**。下列为结构压缩稿（`02` 明细只保留形态，不列全部门店菜名）。

抽出定位（仅事件主键，便于内部复核，不含顾客信息）：

| orderType | `trade_order_event.id` | `pushType`（样本） |
|---|---|---|
| `03` | 21578089 | `1` |
| `02` | 21578088 | `1` |
| `01` | 21577953 | `1` |

关联：`event.raw_id` + `payload_sha256` → `trade_storage_blob_{sha256 无符号模 100}`。

### 8.1 `orderType=01`（完整字段集，明细 1 行）

```json
{
  "accountMemo": "",
  "appOpenId": "REDACTED",
  "cashReceivedAmt": 0,
  "cashierConfirmTm": 1798443730000,
  "cashierDisAmt": 2750,
  "cashierDisId": 244,
  "cashierDisName": "",
  "cashierDiscount": 100.0,
  "cashierId": "",
  "channelType": "00",
  "commentLevel": "01",
  "commentState": "0",
  "commentTm": -2209017943000,
  "contactMobile": "",
  "couponAmt": 0,
  "couponId": 0,
  "couponRealId": 0,
  "crtTm": 1798443729000,
  "deliverStartTm": 1798443729000,
  "deliverTm": "",
  "discountType": "00",
  "discountTypeExtra": "00",
  "expressAmt": 0,
  "expressCompany": "",
  "expressId": 0,
  "expressState": "0",
  "finshDate": "2026-12-28",
  "finshTm": 1798443729000,
  "fixedPriceAmt": 0,
  "freeConsumeAmt": 0,
  "fullMinusAmt": 0,
  "fullOrderDisAmt": 0,
  "groupPayDisAmt": 0,
  "groupPayNum": 0,
  "groupPayNumExtra": 0,
  "guestsCount": 1,
  "hasReverse": "0",
  "integral": 0,
  "integralDeductionAmt": 0,
  "invoiceAmt": 0,
  "invoiceState": "0",
  "isAccountOrder": "0",
  "isMealOrder": "0",
  "isMembership": "0",
  "isOrderLocked": "0",
  "isPadConfirm": "0",
  "isPrintSettleList": "0",
  "keySign": "REDACTED_MD5_32_HEX",
  "lunchBoxFee": 0,
  "maybeFinshTm": 1798443730000,
  "mchntCd": "REDACTED",
  "mchntExpressCost": 0,
  "mealCode": "443",
  "mealConfirmChannel": "00",
  "mealTm": 1798443729000,
  "memberDayDisAmt": 0,
  "memberLevelDisAmt": 0,
  "memberName": "",
  "memberPhone": "",
  "memberPoints": 0,
  "memberPriceDisAmt": 0,
  "mqttSendState": "2",
  "notInDiscountAmt": 0,
  "openTableTm": 1798443729000,
  "orderAddrId": 0,
  "orderAmt": 2750,
  "orderCancelReason": "",
  "orderComment": "",
  "orderDetailInfos": [
    {
      "addDishChannel": "",
      "avgPurchasePrice": 0,
      "calcModel": 0,
      "cashierDisPrice": 2750,
      "crtTm": 1798443730000,
      "detailNo": 0,
      "disDiscountReason": "",
      "dishCancelReason": "",
      "dishCashierId": "",
      "dishCashierMemo": "",
      "dishFuiouId": "",
      "dishHasFinish": "0",
      "dishHasHurried": "0",
      "dishPrintState": "0",
      "dishState": "1",
      "dishUpdTm": 1798443730000,
      "dishUserId": 0,
      "dishUserMemo": "",
      "goodsBarCode": "",
      "goodsBasePrice": 2750,
      "goodsBasket": "",
      "goodsCashierDiscount": 100.0,
      "goodsDisPrice": 2750,
      "goodsDisType": "0",
      "goodsEmployeeCommission": 0,
      "goodsId": 0,
      "goodsLunchBoxFee": 0,
      "goodsMemberDisAmt": 0,
      "goodsMemberPoints": 0,
      "goodsMemberPrice": 2750,
      "goodsName": "台卡支付",
      "goodsNumber": 1.0,
      "goodsPayAmt": 2750,
      "goodsPrice": 2750,
      "goodsPromotionWay": "",
      "goodsRealPayAmt": 2750,
      "goodsSalesCommission": 0,
      "goodsTotalRefundAmt": 0,
      "goodsUnit": "bi",
      "inPkgGooodsPrice": 0,
      "isDishConfirm": "1",
      "isOprByPad": "0",
      "isPackageGoods": "0",
      "isThirdOrder": "0",
      "isWeighGoods": "0",
      "kitchenPrint": "1",
      "markPrint": "",
      "mchntCd": "REDACTED",
      "orderGoodsSpecs": [],
      "orderNo": 0,
      "packageDetailList": [],
      "prePackageedAmt": 0,
      "printSerialNo": "",
      "promotionId": 0,
      "shopId": 0,
      "specDescList": "",
      "specIdList": "",
      "unionpayCouponId": "TPAY_GOODS"
    }
  ],
  "orderDisAmt": 2750,
  "orderNo": 0,
  "orderPayState": "1",
  "orderState": "03",
  "orderType": "01",
  "orderVersion": 2,
  "outUserId": "",
  "packagePriceDisAmt": 0,
  "payAmt": 2750,
  "payAmtExtra": 0,
  "payDeadlineTm": 1798444629000,
  "paySsn": "REDACTED",
  "payTm": 1798443729000,
  "payType": "JSAPI",
  "payTypeExtra": "",
  "phone": "",
  "platHongBao": 0,
  "promoterNo": "",
  "pushType": "1",
  "recUpdTm": 1798443730000,
  "refundTm": 1798443729000,
  "reverseTm": 1798443729000,
  "shopId": 0,
  "shopName": "REDACTED",
  "shopSettleType": "1",
  "singleGoodsDisAmt": 0,
  "specialCouponId": "",
  "specialMchntType": "",
  "tableFuiouId": "",
  "tableTermName": "",
  "termName": "",
  "thirdIsBaskets": "0",
  "thirdMchntIncome": 0,
  "thirdOrderNo": "",
  "timesCardDisAmt": 0,
  "tmFuiouId": "REDACTED",
  "unionpayDisAmt": 0,
  "userBalance": 0,
  "userId": 0,
  "userMemo": "REDACTED",
  "wipeZeroAmt": 0
}
```

说明：`orderNo`/`shopId`/`detailNo`/`goodsId` 在原文为非零数字，此处改为 `0` 以免回放真实标识；`goodsName`、`unionpayCouponId`、`payType`、`channelType` 保留生产原值，因为它们是类型证据不是顾客身份。

### 8.2 `orderType=02` 与 `03` 的差异要点（非伪造字段）

`02` 生产样本另见：`channelType="21"`，`expressAmt` 与 `mchntExpressCost` 为整数，`deliverTm="立即送达"`，`expressState="2"`，`contactMobile`/`phone` 非空，`isThirdOrder="1"`，`orderState="04"`，`payType` 为数字串渠道码，`platHongBao` 非零，明细含「餐盒费」行。

`03` 生产样本另见：`channelType="01"`，`cashierId` 非空，`cashierDiscount` 小数，`guestsCount=1`，`openTableTm` 有值，`expressAmt=0`，`orderState="05"`，`payType="WECHAT"`，多条真实菜品明细（名称已脱敏）。

`pushType=3`：最近窗口存在（10,000 条中 204）。抽查一条为 `orderType=02` 且 `orderState=99`。未再导出完整退款 JSON，避免扩大 PII 面。

## 9. 与第 41 号记录的关系

41（2026-12-06）当时：**报文 NOT_FOUND**，仅事件表尾部有富智云来源行且行上无 `orderType`。

本记录订正「正文不存在」：**热存储里有完整生产 JSON**，且近期行可读。不订正 41 的：接口副本非官方；`03` 不是堂食订单；不得把全部富友事件当堂食。

## 10. 仍必须确认（未在本次轻量探测关闭）

1. 富友官方当前文档中 `orderType` `01`/`02`/`03` 的定义（INFERRED_COPY 不能升级为 VERIFIED_OFFICIAL）。
2. 生产 `01` 以「台卡支付」为主还是以堂食菜品单为主；是否要单独建模。
3. `03` 与某一堂食主单的关联键（`orderNo` 是否就是那张堂食单，还是独立收银单）。
4. 金额单位（分 vs 其他）；`cashierDiscount` 百分比还是金额。
5. `*Tm` 毫秒的纪元 / 时区；负值 `commentTm` 含义。
6. `pushType` 历史是否出现过 `1`/`3` 以外的值（Ingress 会拒收）。
7. 订单回调 `paySsn` 与支付回调原文的对照（字段有，联查未做脱敏导出）。
8. 约 211 万无 `source_object_id` 的订单如何回补。
9. 归档介质占比与 60 天外正文是否仍可读（100 表汇总未完成）。
10. HTTP 请求头：旧系统未存，V2 若需要只能新采集。

## 11. 对 `ods_fuiou_order` 的约束（非设计稿）

允许作为后续设计输入的事实：回调是单层 JSON + `orderDetailInfos[]`；必须按 `orderType` 分流；原文在 Storage 分表；幂等键在代码侧是 `keySign` + 版本。

在业务确认第 10 节第 1–3 项之前：**暂停把富友做成堂食 ODS**；不得用合成报文冒充生产；不得把 2,156 万事件写成堂食订单基数。
