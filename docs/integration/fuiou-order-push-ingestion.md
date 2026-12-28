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

ODS 只保存：`order_no`、`order_type` 原始值、`push_type` 原始值、`rec_upd_tm` 数字原文、`mchnt_cd` 与输入溯源。查询只开放按 `orderNo` 精确过滤。

## 6. Dev 验收等级（必须分列，不得混用）

| 等级 | 状态 | 说明 |
|---|---|---|
| 自动化测试 | 已通过（实现会话记录） | PE-43 脱敏生产 JSON + 测试密钥 `synthetic-secret-not-from-fuiou`。证据等级 `SYNTHETIC_TEST` |
| Dev 环境 E2E | 已完成（2026-12-28） | 九服务 Dev 环境；测试密钥重算验签；见下文 |
| 真实富友平台验签 | **UNVERIFIED** | 不得把脱敏样本或测试密钥描述成真实生产验签 |

**2026-12-28 Dev E2E（测试密钥，证据等级 `SYNTHETIC_TEST`）**：

- 样本：PE-43 脱敏生产结构的 `order-push-01/02/03.json`。三份样本的 `orderType` 分别为 `01` / `02` / `03`；**三份样本的 `pushType` 均为 `1`**。
- 代码白名单仍只接受 `pushType=1` 与 `pushType=3`。不支持的 `pushType=2` 在 Dev 返回 `resultCode=999999`、`FUIOU_PUSH_TYPE_UNSUPPORTED:2`，**不写入** `ingestion_record`。
- **本次 Dev E2E 没有投递 `pushType=3` 的成功样本**，不得写成「`pushType=1` 与 `3` 都已在 Dev 跑通」。
- 错签：HTTP 200，`resultCode=999999` / `verify sign failed.`，`ingestion_record` 不增加。
- 正确签名的 01 / 02 / 03：均 `resultCode=000000`。Worker 三笔 `FUIOU_ORDER_PUSH_OBSERVATION` 均为 `SUCCEEDED`。
- Doris `ods_fuiou_order_push` 保存三行，`order_type` 分别为 `01` / `02` / `03`（均为原始值，无堂食/外卖/收银映射）。
- 三次独立 Manifest → Validation（`PASSED`）→ Publication → Pointer（revision 1→2→3）。
- Data Service 每次发布后按 `orderNo` 精确查询成功：`1000000001`→`01`，`1000000002`→`02`，`1000000003`→`03`。

### Pointer 语义（不得误写）

- Pointer **默认只暴露当前发布版本**对应的那一笔 Claim。
- `orderType=01`、`02`、`03` 是**分别发布、分别查询**验证的。
- **不得**描述为一次发布后当前 Pointer 同时查询到三种 `orderType`。
- 查询历史发布版本必须显式传入对应 `datasetVersionId`；默认查询不会回退到上一版。

## 7. 明确不做

- `payment/store-push`、`fzy/member_sync`、会员余额回查、富友 SaaS 主动补查。
- DWD / DIM / DWS / ADS。
- 堂食或外卖标准化、统一订单状态。
- 统一 ACK 抽象、公共 Adapter 模板、G-1 / G-3、Scheduler。
