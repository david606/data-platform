# E2-01-VERIFY-09：美团原始报文留存与 ODS 证据链只读核验

> 文档类型：**执行记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联权威文档：[业务扩展开发指南](../../development/business-extension-guide.md)、[美团外卖首期接入契约与实施边界](../../integration/meituan-waimai-ingestion.md)、[美团外卖回调报文核验](../../integration/meituan-waimai-payload-analysis.md)
> 维护责任：本记录只描述本次只读核验的实际发现；接入契约变更以 `meituan-waimai-ingestion.md` 为准。
> 核验方式：**严格只读**。未修改代码、DDL、配置、数据库；未启动服务；未执行回调；未提交 Git。

## 0. 执行环境

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `c9b6ff0ee8f58bfa80225cf65d9ec91cb08d22c5 docs(doris): add Meituan ODS table and column comments` |
| 工作区 | 干净（执行前后一致） |
| dev Doris | `192.168.1.50:9030` / `data_platform_poc` / `doris-4.0.7-rc02-35854e7e92a` |
| dev MySQL | `192.168.1.50:3306` / `ingestion_db` |

---

## 1. 实际代码调用链

### 1.1 回调接收 → 原始留存 → Ingestion → ODS

| 步骤 | 类 / 方法 | 关键行为 |
|---|---|---|
| ① HTTP 入口 | `MeituanCallbackController.receive(String, String, byte[])` | 以 `byte[]` 接收，**不**经框架 form 绑定，保住原始字节 |
| ② 类型识别 | `MeituanCallbackService.handle()` → `MeituanNotifyType.fromPathSegment()` | 未知路径直接拒绝，不落库 |
| ③ **原始留存（先提交）** | `MeituanCallbackService.handle()` → `MeituanRawCallbackRepository.insertReceived()` | 独立事务写入 `ingestion_source_raw_callback.raw_body`（`LONGBLOB`）+ `body_sha256` |
| ④ form 解析 | `MeituanFormDecoder.decode(byte[])` | 失败 → `markOutcome(PARSE_FAILED)`，原始字节仍在 |
| ⑤ 验签 | `MeituanSignatureVerifier.verify()` | 失败 → `markOutcome(REJECTED)`，原始字节仍在 |
| ⑥ 字段校验 | `MeituanNotifyType.requireFields()` + `MeituanEventMapper.*` | 失败 → `markOutcome(PARSE_FAILED)` |
| ⑦ **映射为平台 JSON** | `MeituanEventMapper.map()` → `ObjectMapper.writeValueAsBytes()` | **重新序列化**，得到新的 `byte[] payload` |
| ⑧ Ingestion 事务 | `IngestionEventService.ingest(..., byte[] rawPayload)` | 写 `ingestion_record.raw_payload`（此时已是**映射后 JSON**）+ `ingestion_event_outbox`，同事务 |
| ⑨ 回填关联 | `MeituanRawCallbackRepository.markIngested(rawCallbackId, ingestionId)` | 建立 `raw_callback_id ↔ ingestion_id` 映射 |
| ⑩ Kafka 发布 | `IngestionOutboxPublisher`（异步） | 投递 `dp.ingestion.record-accepted.v1` |
| ⑪ 任务创建 | `IngestionRecordAcceptedService.process()` | 校验 `rawPayloadRef == "ingestion-record/{recordId}/raw-payload"`，创建 `ImmutableReference(rawPayloadRef, payloadSha256)` |
| ⑫ Worker 取数 | `IngestionRawPayloadResolver.resolve()` | HTTP GET `/internal/ingestion/records/{id}/raw-payload`，校验 `X-Payload-SHA256` |
| ⑬ ODS 写入 | `MeituanOrderExecutor` → `DorisMeituanOrderWriter.write()` | 把 `input.ref()` / `input.version()` / `input.contentType()` / `sha256(content)` 写入 ODS |

### 1.2 摘要计算的三处不同口径

| 位置 | 计算对象 | 代码 |
|---|---|---|
| `ingestion_source_raw_callback.body_sha256` | **美团原始 form 字节** | `MeituanCallbackService.sha256(rawBody)` |
| `ingestion_record.payload_sha256` | **映射后 JSON 字节** | `IngestionEventService.sha256(rawPayload)`（入参已是 mapped payload） |
| `ods_meituan_order.raw_payload_sha256` | **映射后 JSON 字节**（与上者相同） | `MeituanOrderExecutor`: `sha256(input.content())` |

**这是本次核验最关键的结构性事实**：ODS 的 `raw_payload_sha256` 与 `ingestion_record.payload_sha256` 同源，都是**映射后 JSON**，**不是**美团原始报文摘要。

---

## 2. 原始报文存储位置和数据结构

### 2.1 两张表的职责区分（代码已明确记录）

`services/ingestion/src/main/resources/db/migration/V3__create_meituan_raw_callback.sql` 第 3–5 行原文：

> 为什么必须独立成表：`ingestion_record.raw_payload` 保存的是「转换后的 JSON」，
> 不是美团回调的原始 form 字节。验签、字段解码、失败复盘都需要可回溯的原始字节，
> 因此适配器必须自己留存一份原始请求。

| 维度 | `ingestion_source_raw_callback` | `ingestion_record` |
|---|---|---|
| 存储内容 | **美团原始 form 字节** | **映射后平台 JSON** |
| 列 | `raw_body LONGBLOB` | `raw_payload LONGBLOB` |
| 摘要列 | `body_sha256`（对原始字节） | `payload_sha256`（对映射 JSON） |
| 主键 | `raw_callback_id CHAR(36)` | `ingestion_id CHAR(36)` |
| 业务键 | `business_key`（order_id / refund_id） | `source_event_id` |
| 关联列 | `ingestion_id`（成功回填） | — |
| 写入时机 | 解析**之前** | 解析**之后** |
| 事务 | 独立事务（`transactions.executeWithoutResult`） | 与 outbox 同事务 |
| 解析后副本 | `form_params_json`（`sig` 置空） | `fields`（全量 form 键值，**含 PII**） |

### 2.2 实际数据现状

| 表 | 行数 | 说明 |
|---|---|---|
| `ingestion_source_raw_callback` | **0** | 无任何美团回调原始证据 |
| `ingestion_record` | **3** | 全部为人工测试数据 |

`ingestion_record` 三行（仅元数据，未读取内容）：

| source_id | business_event_type | content_type | payload_bytes | received_at |
|---|---|---|---|---|
| `dev-smoke` | ORDER | application/json | 27 | 2026-12-21 08:38:52 |
| `dep0verify` | ORDER | application/json | 47 | 2026-12-22 03:17:46 |
| `dep0verify` | ORDER | application/json | 50 | 2026-12-22 03:32:19 |

**无 `meituan-*` 来源记录**。即：**从未有真实美团回调进入本 dev 环境**。

---

## 3. 原始报文保存、读取和摘要计算机制

### 3.1 保存（PASS）

| 检查项 | 结论 | 证据 |
|---|---|---|
| 保存原始请求字节还是重序列化 JSON | **原始字节** | `MeituanCallbackController` 用 `byte[]` 接参；`insertReceived` 直接 `setBytes(rawBody)` |
| 原始内容是否可能被覆盖 | **不可覆盖** | `markOutcome` / `markIngested` 的 `UPDATE` 语句均**不含** `raw_body` 列；注释明确「不改写 `raw_body`」 |
| 原始内容与解析字段是否分别保存 | **分别保存** | `raw_body`（原始）+ `form_params_json`（解析后，`sig` 置空） |
| 摘要计算方式 | SHA-256 over 原始字节 | `MeituanCallbackService.sha256(rawBody)`，`HexFormat` 小写十六进制 |

### 3.2 失败路径留存（PASS）

| 失败场景 | 原始报文是否留存 | 证据 |
|---|---|---|
| Content-Type 非 form | **不留存** | 早于 `insertReceived` 返回 `MEITUAN_CONTENT_TYPE_UNSUPPORTED` |
| 未知 notifyType 路径 | **不留存** | 早于 `insertReceived` 返回 |
| form 解析失败 | **留存** | `insertReceived` 已提交 → `markOutcome(PARSE_FAILED)` |
| 验签失败 / 缺签名 | **留存** | 同上 → `markOutcome(REJECTED)` |
| 字段校验失败 | **留存** | 同上 → `markOutcome(PARSE_FAILED)` |
| 映射失败 | **留存** | 同上 → `MEITUAN_MAPPING_FAILED` |
| Ingestion 事务失败 | **留存** | 同上 → `safeCode(exception)`，不 ACK |

设计意图正确：**原始留存先于一切解析与验签**。仅「类型/Content-Type 都无法识别」的请求不落库 —— 这是合理的最小化留存。

### 3.3 读取（PASS）

`IngestionEventController.resolveRawPayload()`：

```java
@GetMapping(path = "/records/{ingestionRecordId}/raw-payload")
public ResponseEntity<byte[]> resolveRawPayload(@PathVariable String ingestionRecordId)
```

返回 `Content-Type` 与 `X-Payload-SHA256` 头，供 Worker 校验。

### 3.4 摘要完整性（PASS，实测）

对 `ingestion_record` 全部 3 行校验 `payload_sha256 = SHA2(raw_payload, 256)`：

```
3455a827-...  1
74c03aac-...  1
ba4bd282-...  1
```

全部匹配，存储字节与摘要一致。

---

## 4. ODS `input_ref` 的实际解析结果

### 4.1 生成规则（PASS，代码证据）

```
ingestion-record/{ingestionId}/raw-payload
```

`IngestionEventService.java:103`：

```java
String rawPayloadRef = "ingestion-record/" + ingestionId + "/raw-payload";
```

`IngestionRawPayloadResolver.REF_PATTERN` 强制 UUID 格式：

```java
"^ingestion-record/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})/raw-payload$"
```

### 4.2 实际数据（FAIL，测试构造值）

`data_platform_poc.ods_meituan_order` 唯一一行（VERIFY-08 测试数据）：

| 列 | 值 |
|---|---|
| `task_id` | `dorismeituana52802ca429e49a7` |
| `input_ref` | `ingestion-record/meituan-it-1/raw-payload` |
| `input_version` | `v1` |
| `raw_payload_sha256` | `cccc…cccc`（64 个 `c`） |

**该 `input_ref` 无法解析**：

| 检查 | 结果 |
|---|---|
| `meituan-it-1` 是否为合法 UUID | **否** |
| `ingestion_record` 中是否存在该 id | **否**（`COUNT(*) = 0`） |
| `ingestion_record` 中是否有 `meituan-*` 来源 | **否**（仅 `dep0verify` ×2、`dev-smoke` ×1） |
| `input_version` 是否满足 `[0-9a-f]{64}` | **否**（值为 `v1`） |

按 `IngestionRawPayloadResolver` 的逻辑，该行若被用于真实 Worker 取数，会在 `<clinit>` 后的 `resolve()` 处以 `INGESTION_INPUT_REFERENCE_INVALID` 失败。

**结论**：ODS 中**当前不存在任何可追溯的真实回调证据**。这是测试数据的固有属性（`DorisMeituanOrderWriterAdapterIntegrationTest` 的 `OUTPUT` 常量硬编码了 `input_ref` 与 `raw_payload_sha256`），**不得**当作真实回调证据。

### 4.3 `input_version` 的真实含义（PASS）

| 层 | 值 | 含义 |
|---|---|---|
| Task Control 创建 | `payloadSha256` | 映射后 JSON 的 SHA-256 |
| Worker 校验 | 与 `X-Payload-SHA256` 头比对 | 防传输漂移 |
| ODS 存储 | 同值 | 即「内容摘要」，**非业务版本号** |

`input_version` 命名有误导性，实际是内容摘要。VERIFY-07 已在其 COMMENT 中注明。

---

## 5. 原始报文与 ODS 记录的可追溯性证据

### 5.1 设计上的追溯链（PASS，代码可证）

```
ods_meituan_order.input_ref
  └─ "ingestion-record/{ingestionId}/raw-payload"
       └─ ingestion_record.ingestion_id          [可查]
            └─ ingestion_record.payload_sha256    [= ODS.raw_payload_sha256]
       └─ ingestion_source_raw_callback.ingestion_id  [反向关联存在]
            └─ ingestion_source_raw_callback.raw_body   [美团原始字节]
            └─ ingestion_source_raw_callback.body_sha256 [原始字节摘要]
```

`markIngested(rawCallbackId, ingestionId)` 建立了 **raw_callback → ingestion** 的单向关联。因此理论上可以：

1. 由 ODS `input_ref` → `ingestion_record` → 按 `ingestion_id` 查 `ingestion_source_raw_callback.ingestion_id` → 取 `raw_body`；
2. 校验 `SHA2(raw_body) == body_sha256`；
3. 重跑 `MeituanFormDecoder` + `MeituanEventMapper` 得到新映射结果，与 `ingestion_record.raw_payload` 对比。

### 5.2 实际可追溯性（UNVERIFIED）

| 检查 | 结果 |
|---|---|
| ODS 中是否存在真实回调记录 | **否**（唯一一行是测试数据，`input_ref` 不可解析） |
| `ingestion_source_raw_callback` 是否有数据 | **否**（0 行） |
| 是否有任何 `meituan-*` 来源的 `ingestion_record` | **否** |
| 端到端追溯是否曾被实际验证 | **无证据** |

**因此：设计上的追溯链成立，但从未在真实回调上被验证过。** 这是本报告最重要的 UNVERIFIED 项。

### 5.3 反向查询的索引支持（PASS）

| 索引 | 用途 |
|---|---|
| `idx_raw_callback_business (business_key, notify_type, received_at)` | 按 `order_id` 查原始报文 |
| `idx_raw_callback_source (source_id, notify_type, received_at)` | 按来源+类型查 |
| `ingestion_record` PK `ingestion_id` | 由 `input_ref` 直达 |
| `ingestion_source_raw_callback.ingestion_id` | **无独立索引**（见 §7 缺陷 D2） |

---

## 6. PII 和生命周期治理风险

### 6.1 PII 实际存在（FAIL）

从 `docs/integration/samples/meituan/order/*.form` 的 **key 名**（未读取值）扫描出 9 个 PII 相关字段：

| 字段名 | 类型 |
|---|---|
| `recipient_name` | 收件人姓名 |
| `recipient_phone` / `recipient_phone_end` | 收件人电话（完整 / 后四位） |
| `dispatcher_name` | 骑手姓名 |
| `dispatcher_mobile` / `dispatcher_mobile_end` | 骑手手机（完整 / 后四位） |
| `wm_poi_address` | 门店地址 |
| `wm_poi_phone` | 门店电话 |
| `wm_poi_name` | 门店名称（间接可识别） |

### 6.2 PII 落库位置

| 位置 | 是否含 PII | 依据 |
|---|---|---|
| `ingestion_source_raw_callback.raw_body` | **是（完整明文）** | 原始 form 字节原样保存 |
| `ingestion_source_raw_callback.form_params_json` | **是（完整明文，仅 `sig` 置空）** | `safeParamsJson` 只清 `sig` |
| `ingestion_record.raw_payload` | **是（完整明文）** | `MeituanEventMapper.map()` 的 `fields` 子对象写入**全部** form 键值（仅跳过 `sig`） |
| `ods_meituan_order` | **否** | 26 列经 `information_schema` 核实无任何 PII 列；Mapper 也不产出 PII 到 ODS 字段 |

即：**PII 在 MySQL 中至少三处明文重复存储，ODS 干净。**

### 6.3 治理缺失

| 治理项 | 状态 | 说明 |
|---|---|---|
| 保留期限（TTL / retention） | **FAIL — 完全没有** | 全仓 `services/ingestion/src` + `deploy/` 搜索 `retention|ttl|purge|cleanup|archive` 零命中（仅测试类有 `DELETE`） |
| 自动清理机制 | **FAIL — 没有** | 无定时任务、无分区、无归档策略 |
| 脱敏 / 加密 | **FAIL — 没有** | `raw_body` 与 `form_params_json` 均为明文 |
| 访问控制 | **FAIL — 没有** | `services/ingestion/src/main/java` 内无 `SecurityFilterChain` / `ApiKey` / 认证过滤器；`/internal/ingestion/records/{id}/raw-payload` **无任何鉴权** |
| 审计日志 | **UNVERIFIED** | 未发现针对原始报文读取的审计记录 |
| 网络隔离 | **部分** | Gateway `application.yml` 明确不转发 `/internal/**`；但服务本身监听端口无鉴权 |

**风险定级**：这是当前最严重的治理缺陷。`ingestion_source_raw_callback` 与 `ingestion_record` 会无限累积包含收件人姓名/电话/地址的明文数据，且读取接口无鉴权、无审计。

### 6.4 已有的正确做法（PASS）

| 做法 | 证据 |
|---|---|
| `sig` 值不单独建列 | `V3` DDL 无 sig 列 |
| `sig` 值不写日志 | `MeituanCallbackService` 只记录结论码 |
| `form_params_json` 中 `sig` 置空 | `safeParamsJson` |
| 日志不含原始报文 | `log.warn` 只输出 `rawCallbackId` / `notifyType` / `code` |
| ODS 不含 PII | 26 列已核实 |

---

## 7. 当前实现的优点、缺陷及架构风险

### 7.1 优点（PASS）

| # | 优点 | 证据 |
|---|---|---|
| A1 | **原始留存先于解析与验签** | `insertReceived` 在 `decode` / `verify` 之前，独立事务 |
| A2 | **原始字节与解析结果分表分列** | `raw_body` vs `form_params_json`；两张表职责不同 |
| A3 | **`raw_body` 不可变** | 所有 `UPDATE` 均不含 `raw_body` |
| A4 | **摘要口径分层明确** | 三处摘要各对不同字节，无混淆 |
| A5 | **失败路径不丢证据** | 7 种失败场景中 5 种保留原始报文 |
| A6 | **取证链路设计完整** | raw_callback → ingestion → ODS 有双向关联字段 |
| A7 | **幂等与冲突处理严格** | `uq_ingestion_record_idempotency` + `receiptOrConflict` 摘要比对 |
| A8 | **ODS 不落 PII** | 26 列无 PII，Mapper 不映射 PII 到 ODS |
| A9 | **`sig` 全链路治理** | 不建列、不写日志、置空 |

### 7.2 缺陷（FAIL）

| # | 缺陷 | 影响 | 证据 |
|---|---|---|---|
| D1 | **ODS `raw_payload_sha256` 不是美团原始报文摘要** | 无法用 ODS 列直接验证原始报文完整性；必须经 `ingestion_id` 跳转 | `MeituanOrderExecutor: sha256(input.content())`，`input.content()` 是映射后 JSON |
| D2 | **`ingestion_source_raw_callback.ingestion_id` 无索引** | 由 ODS 反查原始报文时全表扫描 | `V3` DDL 仅有 2 个 KEY，均不含 `ingestion_id` |
| D3 | **无保留期限与清理机制** | 原始报文含 PII 明文无限累积 | 全仓零命中 |
| D4 | **`/internal/ingestion/records/{id}/raw-payload` 无鉴权** | 任何能访问该端口的进程可读取含 PII 的原始报文 | 无 Security 配置 |
| D5 | **PII 在 MySQL 三处明文重复** | 存储放大、删除困难、合规风险 | `raw_body` + `form_params_json` + `ingestion_record.raw_payload` |
| D6 | **无重解析能力** | 无法用历史原始报文重跑新解析版本 | 见 §8 |
| D7 | **`input_version` 命名误导** | 易被当作业务版本号 | 实际为 SHA-256 |

### 7.3 架构风险

| # | 风险 | 说明 |
|---|---|---|
| R1 | **双份原始数据无一致性校验** | `raw_body` 与 `ingestion_record.raw_payload` 是不同字节，代码中**没有**任何逻辑校验「映射后 JSON 确实由该 raw_body 派生」。若 Mapper 版本变更或存在 bug，两者会静默不一致且无告警 |
| R2 | **PII 生命周期完全缺失** | 无 TTL、无脱敏、无访问审计。随数据量增长，合规与存储风险线性上升 |
| R3 | **取证链路从未端到端验证** | 设计完整但 0 真实数据。任何环节的隐性缺陷（如 `markIngested` 未执行、Kafka 丢消息）都不会被发现 |
| R4 | **`ingestion_source_raw_callback` 与 Ingestion 事务边界不同** | 原始留存先提交、Ingestion 后提交。若 Ingestion 失败，`raw_callback` 停留在 `PARSED` 且 `ingestion_id` 为 NULL —— 可查询但无下游。这是**刻意的**，但需要运维知晓「PARSED 且 ingestion_id IS NULL」= 需人工复盘 |
| R5 | **测试数据可能污染取证判断** | VERIFY-08 写入的 `input_ref=ingestion-record/meituan-it-1/raw-payload` 格式看似合法但不可解析。任何按 `input_ref` 前缀统计真实回调的查询都会被它误导 |

---

## 8. 是否满足长期追溯和重新解析要求

| 要求 | 结论 | 说明 |
|---|---|---|
| 长期追溯（原始报文可找回） | **部分满足** | 链路字段齐备、索引部分可用（D2 缺陷）。但 PII 无限累积使「长期」本身成为风险 |
| 使用历史原始报文重新解析 | **FAIL — 不支持** | 全仓无任何代码读取 `raw_body` 做重解析。`MeituanRawCallbackRepository.find()` 仅供测试断言，未被生产代码调用 |
| 更换解析版本而不覆盖原始证据 | **部分满足** | `raw_body` 不可变（正确），且 `MeituanEventMapper.MAPPING_VERSION = 1` 写入了映射后 JSON 的 `mappingVersion` 字段。但**没有**「同一 raw_callback 多个 mapping 版本」的存储结构，重解析结果无处存放 |
| 追踪原始报文 / 解析版本 / ODS 记录三者关系 | **FAIL — 断链** | `raw_callback → ingestion` 有字段关联；`ingestion → ODS` 通过 `input_ref` 关联；但 **`mappingVersion` 只存在于 `ingestion_record.raw_payload` 内部 JSON 里，未提取为列**，无法高效按版本查询。且 ODS 无 `mapping_version` 列 |

**关键缺口**：`mappingVersion` 埋在 JSON 内部，不是可索引列。这使得「哪些 ODS 行是用 v1 解析的」无法用 SQL 回答。

---

## 9. 后续必须完成的事项及优先级

| 优先级 | 事项 | 对应缺陷 | 说明 |
|---|---|---|---|
| **P0** | 为 `ingestion_source_raw_callback.ingestion_id` 建索引 | D2 | 反查链路当前全表扫描 |
| **P0** | 明确 PII 保留期限并实现清理机制 | D3 / D5 / R2 | 合规硬要求。需先定策略（TTL 天数、是否脱敏后保留、是否归档） |
| **P0** | 为 `/internal/**` 增加服务间鉴权 | D4 | 当前任意进程可读含 PII 原始报文 |
| **P1** | 增加 `raw_body` 与 `ingestion_record.raw_payload` 的派生一致性校验 | R1 | 例如在 Ingestion 时校验「映射结果可由 raw_body 复现」，或在巡检任务中比对 |
| **P1** | 将 `mappingVersion` 提升为 `ingestion_record` 独立列，并在 ODS 增加 `mapping_version` 列 | §8 缺口 | 使解析版本可索引、可查询 |
| **P1** | 端到端验证一次真实美团回调的完整取证链 | §5.2 / R3 | 当前 0 真实数据，所有追溯结论均为设计推断 |
| **P2** | 增加重解析工具（读 `raw_body` → 新版本映射 → 对照 `ingestion_record`） | D6 | 需先有 §P1 的版本列才可落地 |
| **P2** | 在 ODS 增加明确的 `source_payload_sha256` 或在文档中显著说明 `raw_payload_sha256` 的口径 | D1 / D7 | 避免误用为「原始报文摘要」 |
| **P2** | 修正 `input_version` 命名或文档化其真实含义 | D7 | 已在 VERIFY-07 COMMENT 中缓解，但代码层仍误导 |
| **P3** | 评估 PII 脱敏后留存方案（保留结构、脱敏值） | D5 | 长期方案，需业务确认哪些字段需原值 |

---

## 10. 结论汇总

| 核验项 | 结论 |
|---|---|
| 1. 原始报文接收（原始字节 vs 重序列化） | **PASS** — `ingestion_source_raw_callback.raw_body` 存原始字节 |
| 2. 原始报文存储 | **PASS**（结构）/ **FAIL**（生命周期与访问控制） |
| 3. ODS `input_ref` 引用关系 | **PASS**（规则正确）/ **FAIL**（实际数据不可解析，为测试构造值） |
| 4. 重新解析能力 | **FAIL** — 完全不支持 |
| 5. 存储职责划分 | **PASS**（职责清晰）/ **FAIL**（PII 三处重复） |
| 6. 端到端真实取证验证 | **UNVERIFIED** — 无任何真实美团回调数据 |

### 最重要的三个事实

1. **原始报文确实被完整留存，且不可覆盖。** 这是当前实现的核心优点，代码与 DDL 均有明确证据。
2. **ODS 的 `raw_payload_sha256` 不是美团原始报文摘要**，而是映射后 JSON 的摘要。ODS 与美团原始字节之间隔了 `ingestion_record` 一层跳转。
3. **整条取证链从未在真实回调上被验证过。** dev 环境 `ingestion_source_raw_callback` 为 0 行，ODS 唯一一行是测试构造值（`input_ref` 不可解析）。任何「美团 ODS 证据链已通过」的表述都不成立。

### 对 E2-01 验收的影响

本核验**不改变** VERIFY-08 的结论边界。VERIFY-08 通过的是 Writer / 读回 / NULL 往返 / Claim 幂等 / Manifest，**不包含**原始报文取证链。美团 ODS 的「真实回调 → 原始留存 → ODS 可追溯」仍需在接入真实回调后单独验证。

---

## 附录 A. 本次未读取的敏感内容

按任务要求，本报告**未**输出任何：
- 原始报文正文
- 姓名、电话、地址的具体值
- `sig` 签名值
- 数据库密码或完整连接凭据

PII 字段仅以**字段名**形式列出，用于说明治理风险范围。

## 附录 B. 只读操作清单

| 操作 | 目标 |
|---|---|
| `git rev-parse` / `git log` / `git status` | 本地仓库 |
| `SELECT COUNT(*)` / 元数据查询 | `ingestion_db`（`ingestion_record`、`ingestion_source_raw_callback`） |
| `SELECT ... information_schema.columns` | `data_platform_poc.ods_meituan_order` |
| `SHA2(raw_payload, 256)` 比对 | `ingestion_record`（只读摘要校验） |
| 文件读取 | `services/ingestion/**`、`services/worker-runtime/**`、`services/task-control/**`、DDL、样本 key 名 |

未执行任何 `INSERT` / `UPDATE` / `DELETE` / `DROP` / `TRUNCATE` / DDL。
