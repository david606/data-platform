# 富友订单推送观察级 ODS 接入契约与实施边界

- 文档类型：业务接入权威文档（接入契约与当前实现边界）
- 主题归属：`docs/integration/`
- 权威性：权威。生产报文证据见 [PE-43](../investigation/production-evidence/43-fuiou-production-order-payload-probe.md)，该调查记录不是本契约。
- 维护责任：工程负责人。回调路径、验签、ACK、字段或实现范围变化时必须同步本文。
- 适用范围：Developer Edition 订单推送观察级 ODS。不是堂食标准化，不是支付推送，不是会员同步。

## 1. 已核验业务含义

本切片只保存一次来源 `POST /order/store-push` 的观察事实。`orderType` 保留报文原始值（生产可见 `01` / `02` / `03`），不映射堂食、外卖或收银。不合并 `payment/store-push`，不推导统一订单状态。

证据等级：入口、验签算法、ACK 与 `pushType` 白名单来自旧 `trade-flow` 代码（`VERIFIED_CODE`）。字段形态来自 PE-43 脱敏生产 JSON（`VERIFIED_PRODUCTION` 结构）。堂食语义仍为 `UNCONFIRMED`。

## 2. 回调协议

| 项 | 已核验规则 | 证据 |
|---|---|---|
| 方法与正文 | HTTP POST，JSON | 旧 `OrderController.storePush` |
| 本工程入口 | `POST /order/store-push` | 对齐旧系统路径 |
| 必填观察字段 | `orderNo`、`orderType`、`pushType`、`recUpdTm`、`mchntCd`、`keySign` | PE-43 + 旧解析器 |
| `pushType` | 只接受 `1` 与 `3`；其它值显式失败 | `FuiouOrderMessageVersionRules` |

## 3. 验签

规则对齐旧系统 `FuiouSignUtils`：

1. 从原文中切除 `keySign` 字段（保留其余空白与字段顺序，不重序列化）。
2. 计算 `MD5(secret + 去掉 keySign 的原文)`，UTF-8，小写十六进制。
3. 与 `keySign` 比较，忽略大小写。

配置：`ingestion.fuiou.callback-secret` / `INGESTION_FUIOU_CALLBACK_SECRET`。未配置且 `require-signature=true` 时失败关闭。

**证据边界**：实现正确性只由测试密钥 + PE-43 脱敏样本证明。不得描述为真实富友平台验签。真实平台验签为 `UNVERIFIED`。

## 4. ACK

始终 HTTP 200，按响应体 `resultCode` 判定：

| 结果 | 响应体 |
|---|---|
| 成功 | `{"resultCode":"000000","resultMsg":"成功"}` |
| 验签失败 | `{"resultCode":"999999","resultMsg":"verify sign failed."}` |
| 其它失败 | `{"resultCode":"999999","resultMsg":"<错误码>"}` |

不套用美团 `{"data":"ok"}`。成功 ACK 只在 `IngestionEventService.ingest` 提交之后返回。验签失败不写入 `ingestion_record`。

## 5. 当前实现范围

| 项 | 值 |
|---|---|
| sourceId | `fuiou-order-push` |
| taskType | `FUIOU_ORDER_PUSH_OBSERVATION` |
| ODS 表 | `ods_fuiou_order_push` |
| datasetId | `dataset.example.fuiou-order-push` |
| Storage Profile | `doris-example-fuiou-order-push-v1` |
| 幂等键 | `sourceInstanceId=mchntCd`，`sourceEventId=keySign` |

ODS 保存 Claim 四元组、`order_no`、`order_type`/`push_type` 原始值、`rec_upd_tm` 数字原文、`mchnt_cd`，以及候选订单头所需原文：`shop_id`、`order_state`、`order_amt`、`pay_amt`、`crt_tm`、`channel_type`、`pay_ssn`。金额单位与时间纪元不换算。不复制完整 `structured.order`，不保存联系人/会员/商品明细。查询只开放按 `orderNo` 精确过滤。当前读契约为 `ods-fuiou-order-push-v2` / 查询 `fuiou-order-pushes.search` `v2`。

## 6. Dev 验收等级（必须分列，不得混用）

不另建富友长篇验收手册。本切片的验收步骤与证据**只定位在本节**：自动化测试结论、2026-12-28 历史 Dev E2E、2026-12-29 `DEV_E2E_ACCEPTED`。入口与字段以 §2–§5 及 `FuiouOrderPushController` / `OdsFuiouOrderPushRow` 为准。不得把脱敏样本或测试密钥写成真实平台验签；不得把本切片写成堂食数仓或支付推送。

| 等级 | 状态 | 说明 |
|---|---|---|
| 自动化测试 | 已通过（2026-12-30 本轮） | PE-43 脱敏生产 JSON + 测试密钥 `synthetic-secret-not-from-fuiou`。证据等级 `SYNTHETIC_TEST`。覆盖 ODS 扩展字段、Published Lookup、候选订单头 Transformer/Writer |
| Dev 环境 E2E | **2026-12-29 `DEV_E2E_ACCEPTED`**（最新实测） | 共享 Dev 基础设施；本机 `java -jar` 启动九个 Java 服务（**非 Docker**）；合成测试密钥；见下文「2026-12-29」。**2026-12-28 为历史验收，不得与本次混写** |
| 真实富友平台验签 | **UNVERIFIED** | 不得把脱敏样本、合成测试密钥或 Dev ACK 描述成真实生产验签 |
| Gateway 公网入口 | **UNVERIFIED** | 2026-12-29 查询走 Data Service **内部接口**；`X-Api-Key` 公网入口未验证 |

**2026-12-28 Dev E2E（历史验收；测试密钥，证据等级 `SYNTHETIC_TEST`）**：

- 样本：PE-43 脱敏生产结构的 `order-push-01/02/03.json`。三份样本的 `orderType` 分别为 `01` / `02` / `03`；**三份样本的 `pushType` 均为 `1`**。
- 代码白名单仍只接受 `pushType=1` 与 `pushType=3`。不支持的 `pushType=2` 在 Dev 返回 `resultCode=999999`、`FUIOU_PUSH_TYPE_UNSUPPORTED:2`，**不写入** `ingestion_record`。
- **该次（2026-12-28）没有投递 `pushType=3` 的成功样本**；不得把 12-28 历史记录写成已覆盖 `pushType=3`。`pushType=3` 成功路径见 2026-12-29 实测。
- 错签：HTTP 200，`resultCode=999999` / `verify sign failed.`，`ingestion_record` 不增加。
- 正确签名的 01 / 02 / 03：均 `resultCode=000000`。Worker 三笔 `FUIOU_ORDER_PUSH_OBSERVATION` 均为 `SUCCEEDED`。
- Doris `ods_fuiou_order_push` 保存三行，`order_type` 分别为 `01` / `02` / `03`（均为原始值，无堂食/外卖/收银映射）。
- 三次独立 Manifest → Validation（`PASSED`）→ Publication → Pointer（revision 1→2→3）。
- Data Service 每次发布后按 `orderNo` 精确查询成功：`1000000001`→`01`，`1000000002`→`02`，`1000000003`→`03`。

**2026-12-29 Dev E2E（本次实测；`DEV_E2E_ACCEPTED`；证据等级 `SYNTHETIC_TEST`）**：

独立于 2026-12-28 历史验收。只覆盖富友**订单推送观察级 ODS**（`sourceId=fuiou-order-push`）。**不是**富友支付推送验收，**不是**堂食业务验收。验签使用合成测试密钥，**不是**真实富友密钥。

| 项 | 事实 |
|---|---|
| 日期 | 2026-12-29 |
| 结论 | `DEV_E2E_ACCEPTED` |
| 环境 | 共享 Dev 基础设施 |
| 九个 Java 服务 | 本机 `java -jar` 启动，**非 Docker**。验收后已停止本机九个服务 |
| 证据等级 | `SYNTHETIC_TEST` |
| 验签密钥 | 合成测试密钥；不得写成生产验签 |

九项验收结果（全部 `PASS`）：

| # | 项 | 结果 |
|---|---|---|
| 1 | HTTP 回调与 ACK | PASS |
| 2 | 原始事件留存 | PASS |
| 3 | 重复请求幂等 | PASS |
| 4 | Kafka 与任务路由 | PASS |
| 5 | Worker 执行 | PASS |
| 6 | Doris ODS 写入 | PASS |
| 7 | Manifest / Validation / Publication / Pointer | PASS |
| 8 | Data Service 查询 | PASS |
| 9 | `pushType=3` 成功路径 | PASS |

关键测试数据（按 `orderNo` 精确定位；不必展开全部 UUID）：

| orderNo | orderType | pushType | Worker | Pointer |
|---|---|---|---|---|
| `202612291001` | `01` | `1` | `SUCCEEDED` | rev 4 |
| `202612291002` | `02` | `1` | `SUCCEEDED` | rev 5 |
| `202612291003` | `03` | `1` | `SUCCEEDED` | rev 6 |
| `202612291004` | `01` | `3` | `SUCCEEDED` | rev 7 |

补充事实：

- 重放 `202612291001` 后复用原 `ingestion_id`，未重复创建 `ingestion_record`。
- 错签探针返回 `resultCode=999999`，没有新增 `ingestion_record`。
- 四条成功事件进入 Kafka，inbox disposition 为 `TASK_CREATED`。
- Validation 均为 `PASSED`。
- Data Service 按 `orderNo` 精确查询（内部接口），每次返回一条记录。
- Pointer 最终推进到 rev 7。默认仍只暴露当前发布版本；与下文 Pointer 语义一致。

本次未验证边界：

- 真实富友平台验签：`UNVERIFIED`。
- 本次未重跑自动化测试。
- Gateway `X-Api-Key` 公网入口未验证。

### Pointer 语义（不得误写）

- Pointer **默认只暴露当前发布版本**对应的那一笔 Claim。
- `orderType=01`、`02`、`03` 是**分别发布、分别查询**验证的。
- **不得**描述为一次发布后当前 Pointer 同时查询到三种 `orderType`。
- 查询历史发布版本必须显式传入对应 `datasetVersionId`；默认查询不会回退到上一版。

## 7. 候选订单头 DWD（orderType=01）

手工任务 `taskType=DATA_TRANSFORM`，`inputRefs` 为
`data-transform://fuiou-dine-in-candidate-order-type-01/{orderNo}`（version 为命令 JSON SHA-256）。
Lookup 只读已发布订单推送 ODS Manifest 成员，扫描全部已发布版本（不只当前 Pointer）；无法用当前 schema 解读的历史成员会被跳过。无已发布 ODS 时失败关闭，不写 DWD。

| 项 | 值 |
|---|---|
| 规则 ID | `FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01` |
| 过滤 | `orderType=01` 进入；`02`/`03` 排除（`FUIOU_DWD_ORDER_TYPE_EXCLUDED`）；其它值拒绝（`FUIOU_DWD_ORDER_TYPE_REJECTED`） |
| 目标表 | `dwd_fuiou_candidate_order_header` |
| datasetId | `dataset.example.dwd-fuiou-candidate-order-header` |
| 查询 | `dwd-fuiou-candidate-order-headers.search` `v1`，按 `orderNo` |
| 金额/时间 | `amount_unit`/`time_epoch` 固定 `UNCONFIRMED`；列保存 ODS 数字原文 |
| 堂食语义 | `UNCONFIRMED`。**不得**描述为已确认堂食订单 |

不把 `03` 合并到主单，不做支付关联、状态标准化或金额换算。

**2026-12-30 Dev E2E（`DEV_E2E_ACCEPTED`；证据等级 `SYNTHETIC_TEST`）**：共享 Dev 基础设施（MySQL/Doris `192.168.1.50`，Kafka `192.168.1.51`）；本机 `java -jar`（非 Docker）。合成订单推送密钥 `synthetic-secret-not-from-fuiou`，**不是**真实富友验签。`orderNo=202612301501` `orderType=01` ACK `000000` → ODS 含 `shop_id=0`/`order_amt=2750` 等原文并发布 schema `ods-fuiou-order-push-v2` → `DATA_TRANSFORM` `SUCCEEDED`（任务 `4c18517b83b94243b88e6cfd59f6bf1d`）→ Validation `PASSED` → Publication `publication-676fe00598a47345dad650aa2ef360d5` Pointer **1**。Data Service `dwd-fuiou-candidate-order-headers.search` `totalRows=1`：`source-order-type=01`、`amount-unit=UNCONFIRMED`、`time-epoch=UNCONFIRMED`、`dine-in-rule=FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01`。`202612301502`/`202612301503` 转换 `FAILED` / `FUIOU_DWD_ORDER_TYPE_EXCLUDED`，DWD 0 行。重复转换仍 `SUCCEEDED`；再发布 Pointer **2**，当前 Pointer 查询仍 `totalRows=1`（Doris 该订单号物理行 2 个 Claim）。默认 Pointer 只暴露当前发布版本；本次只验收按订单号查询。真实富友平台验签 **UNVERIFIED**。

## 8. 明确不做

- `payment/store-push`、`fzy/member_sync`、会员余额回查、富友 SaaS 主动补查。
- 商品明细、支付关联、对账、退款、DWS/ADS、自动调度。
- 堂食或外卖标准化、统一订单状态、金额换算、把 03 合并到主单。
- 统一 ACK 抽象、通用 Lookup 框架、公共 Adapter 模板、Scheduler。
