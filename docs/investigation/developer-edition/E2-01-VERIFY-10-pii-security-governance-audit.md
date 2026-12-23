# E2-01-VERIFY-10：PII 安全治理方案与实现边界核验

> 文档类型：**调查与设计**（非权威，待架构审查）
> 日期：2026-12-23
> 关联：[VERIFY-09 原始报文证据链核验](E2-01-VERIFY-09-raw-payload-evidence-audit.md)、[美团外卖首期接入契约与实施边界](../../integration/meituan-waimai-ingestion.md)
> 维护责任：本报告只描述当前实现事实与建议方案。**所有整改建议均未实施**，需架构审查后另行立项。
> 核验方式：**严格只读**。未修改代码、DDL、配置、数据库；未启动服务；未执行回调；未提交 Git。
> 敏感信息：**本报告不含任何真实 PII 值**，仅列出字段名与存储位置。

## 0. 执行环境

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `c9b6ff0ee8f58bfa80225cf65d9ec91cb08d22c5` |
| 工作区 | 执行前仅含 VERIFY-09 未跟踪报告（`??`），无其他未提交变更 |
| VERIFY-09 报告 | 存在（23486 字节），**本次未修改** |
| dev MySQL | `192.168.1.50:3306` / `ingestion_db` |
| dev Doris | `192.168.1.50:9030` / `data_platform_poc` |

---

## 1. PII 字段及存储位置清单

### 1.1 识别到的 PII 字段（13 个）

从 `docs/integration/samples/meituan/*/*.form` 的 **key 名**扫描（89 个 distinct key 中的 PII 子集），未读取值：

| # | 字段名 | 类别 | 可识别对象 |
|---|---|---|---|
| 1 | `recipient_name` | 姓名 | 收件人（自然人） |
| 2 | `recipient_phone` | 电话 | 收件人（自然人） |
| 3 | `recipient_phone_end` | 电话 | 收件人（末四位，仍可辅助定位） |
| 4 | `dispatcher_name` | 姓名 | 配送员（自然人） |
| 5 | `dispatcher_mobile` | 电话 | 配送员（自然人） |
| 6 | `dispatcher_mobile_end` | 电话 | 配送员（末四位） |
| 7 | `wm_poi_address` | 地址 | 商家门店（可定位经营场所） |
| 8 | `wm_poi_phone` | 电话 | 商家门店 |
| 9 | `wm_poi_name` | 名称 | 商家门店（间接可识别经营者） |
| 10 | `latitude` | 地理坐标 | 收货地点 |
| 11 | `longitude` | 地理坐标 | 收货地点 |
| 12 | `poiLatitude` | 地理坐标 | 门店位置 |
| 13 | `poiLongitude` | 地理坐标 | 门店位置 |

**说明**：`recipient_*` 与 `dispatcher_*` 属**强 PII**（直接识别自然人）；`latitude`/`longitude` 属**准标识符**（配合时间可定位住所）；`wm_poi_*` 属**商业主体信息**，但地址与电话在多数法域下同样受个人信息保护法规约束。

### 1.2 流转矩阵

| 存储位置 | 列 / 结构 | 是否含 PII | 形态 | 证据 |
|---|---|---|---|---|
| `ingestion_source_raw_callback` | `raw_body` (`LONGBLOB`) | **是，全量 13 个** | 美团原始 form 字节，原样 | `V3__create_meituan_raw_callback.sql` |
| `ingestion_source_raw_callback` | `form_params_json` (`LONGTEXT`) | **是，全量 13 个** | 解析后键值 JSON，**仅 `sig` 置空** | `MeituanCallbackService.safeParamsJson()` |
| `ingestion_record` | `raw_payload` (`LONGBLOB`) | **是，全量 13 个** | 映射后 JSON 的 `fields` 子对象 | `MeituanEventMapper.map()` 遍历 `form.values()` |
| `ingestion_event_outbox` | `event_payload` (`LONGTEXT`) | **否** | 仅 `ingestionRecordId`/`sourceId`/`sourceInstanceId`/`sourceEventId`/`payloadSha256`/`rawPayloadRef` | `IngestionEventService:105-110` |
| `data_platform_poc.ods_meituan_order` | 26 列 | **否** | 无任何 PII 列 | `information_schema` 核实 + `MeituanEventMapper` 只映射 26 个非 PII 字段 |
| 应用日志 | — | **否** | 仅 `rawCallbackId`/`notifyType`/`code`/`sourceEventId` | 见 §3.7 |
| Kafka 消息 | `dp.ingestion.record-accepted.v1` | **否** | 与 outbox 同结构 | `IngestionEventService:112-115` |
| JUnit 临时目录 | `manifest.json` | **否** | 仅 ODS 26 列 + 摘要 | `LocalWorkerManifestWriter` |

### 1.3 关键结论

**PII 在 MySQL 中三处明文重复存储**（`raw_body` + `form_params_json` + `raw_payload`），ODS 与消息层干净。

存储放大关系：

```
raw_body (美团原始 form 字节)
  ├─ form_params_json   [解析副本，仅 sig 置空 → PII 重复 1 次]
  └─ raw_payload        [映射副本，fields 全量 → PII 重复 1 次]
```

即同一份 PII 在库内存在 **3 份**。`form_params_json` 的 PII 与 `raw_body` **完全冗余**（无额外信息量），是纯粹的可删除副本。

---

## 2. 实际代码调用链及关键类、方法

### 2.1 PII 进入系统的路径

| 步骤 | 类 / 方法 | PII 状态 |
|---|---|---|
| ① 接收 | `MeituanCallbackController.receive()` → `byte[] rawBody` | 原始 form 字节含全量 PII |
| ② 原始留存 | `MeituanRawCallbackRepository.insertReceived()` | **写入 `raw_body`（PII 副本 1）** |
| ③ 解码 | `MeituanFormDecoder.decode(rawBody)` → `DecodedForm` | 内存中含全量 PII |
| ④ 验签 | `MeituanSignatureVerifier.verify()` | 使用参数串，不落库 |
| ⑤ 证据回填 | `MeituanRawCallbackRepository.markOutcome()` → `safeParamsJson(form)` | **写入 `form_params_json`（PII 副本 2）** |
| ⑥ 映射 | `MeituanEventMapper.map()` | 遍历 `form.values()` **全量写入 `fields`** |
| ⑦ Ingestion | `IngestionEventService.ingest(byte[] rawPayload)` | **写入 `ingestion_record.raw_payload`（PII 副本 3）** |
| ⑧ Outbox | `IngestionEventService.ingestInTransaction()` | 仅 ID 与摘要，**无 PII** |
| ⑨ Worker 取数 | `IngestionRawPayloadResolver.resolve()` → HTTP GET | 传输全量 PII（含副本 3） |
| ⑩ Executor | `MeituanOrderExecutor` | 只读 26 个非 PII 字段 |
| ⑪ ODS | `DorisMeituanOrderWriter.write()` | **无 PII** |

### 2.2 `safeParamsJson` 的实际脱敏范围（关键）

```java
// MeituanCallbackService.java:195-206
private String safeParamsJson(MeituanFormDecoder.DecodedForm form) {
    Map<String, String> safe = new java.util.TreeMap<>();
    form.values().forEach((name, value) -> safe.put(name,
            MeituanFormDecoder.SIGNATURE_PARAMETER.equals(name) ? "" : value));
    ...
}
```

**只对 `sig` 一个字段置空**，其余全部原样保留 —— 包括 13 个 PII 字段。命名 `safeParamsJson` 具误导性：它的「safe」仅指「不含签名值」。

### 2.3 `MeituanEventMapper.map()` 的 `fields` 构造

```java
// MeituanEventMapper.java:110-118
ObjectNode fields = root.putObject("fields");
for (Map.Entry<String, String> entry : new TreeMap<>(form.values()).entrySet()) {
    if (MeituanFormDecoder.SIGNATURE_PARAMETER.equals(entry.getKey())) {
        continue;   // 仅跳过 sig
    }
    fields.put(entry.getKey(), entry.getValue());
}
```

同样**只跳过 `sig`**，13 个 PII 字段全部进入 `ingestion_record.raw_payload`。

**注意**：这一设计有其正当理由 —— `fields` 是「来源事实的完整快照」，供审计与重解析使用。问题不在于「是否该存」，而在于「存多久、谁能读、是否加密」。

---

## 3. 安全能力核验结果

### 3.1 静态存储加密 — **FAIL**

| 检查项 | 结论 | 证据 |
|---|---|---|
| 数据库 TDE / 表空间加密 | **FAIL — 未实现** | 全仓无 `encrypt` / TDE 相关配置；dev MySQL 8.0 未启用 |
| 列级加密（应用侧） | **FAIL — 未实现** | `raw_body` 以 `setBytes()` 直接写入，无加密层 |
| 密钥管理 | **FAIL — 不存在** | 无 KMS / Vault 集成 |

**风险**：任何获得 MySQL 数据文件或备份的人可直接读取全部 PII 明文。

### 3.2 传输链路加密 — **FAIL**

| 检查项 | 结论 | 证据 |
|---|---|---|
| 应用到 MySQL | **FAIL** | `application.yml:3` 默认 `useSSL=false` |
| 应用到 Doris | **FAIL** | 同类配置，未启用 SSL |
| 应用到 Kafka | **UNVERIFIED** | 未发现 SSL/SASL 配置 |
| 服务间 HTTP | **FAIL** | `IngestionRawPayloadResolver` 使用 `http://` 默认 `http://127.0.0.1:8084`；无 TLS |
| 外部回调入口（美团 → ingestion） | **UNVERIFIED** | 仓库无对外暴露层配置；部署层是否终结 TLS 无法从代码判断 |
| 服务端 TLS | **FAIL — 未配置** | 全仓 `services/*/src/main/resources/` 无 `server.ssl` |

**风险**：`/internal/ingestion/records/{id}/raw-payload` 以明文 HTTP 传输含 PII 的 `raw_body`。

### 3.3 敏感字段脱敏 — **FAIL**

| 检查项 | 结论 | 证据 |
|---|---|---|
| 存储时脱敏 | **FAIL** | 三处副本均为明文 |
| 查询/展示时脱敏 | **FAIL** | 无任何读取侧的 masking 层 |
| 日志脱敏 | **PASS（部分）** | 见 §3.7，日志本身不含 PII，属「未泄露」而非「已脱敏」 |
| 已有的 `OdsPublicationLogSanitizer` | **不适用** | 仅匹配 `password\|passwd\|token\|secret\|authorization` 与 URL 内嵌凭证，**完全不覆盖 PII** |

### 3.4 数据访问权限及最小权限 — **FAIL**

| 检查项 | 结论 | 证据 |
|---|---|---|
| DB 账号最小权限 | **FAIL** | `ingestion_app` 对 `ingestion_db` 与 `ingestion_test_db` 均 `GRANT ALL PRIVILEGES`（实测 `SHOW GRANTS`） |
| 是否区分读写账号 | **FAIL** | 单一账号承担写入 + 读取 |
| 是否限制 `raw_body` 列访问 | **FAIL** | 无列级权限（MySQL 不支持原生列级 GRANT） |

实测：

```
GRANT USAGE ON *.* TO `ingestion_app`@`%`
GRANT ALL PRIVILEGES ON `ingestion_db`.* TO `ingestion_app`@`%`
GRANT ALL PRIVILEGES ON `ingestion_test_db`.* TO `ingestion_app`@`%`
```

**风险**：`ingestion_app` 可 `DROP TABLE`、可读取全部 PII、可修改原始证据（违反不可变要求）。

### 3.5 原始报文读取接口的认证与授权 — **FAIL**

接口：`GET /internal/ingestion/records/{ingestionRecordId}/raw-payload`

```java
// IngestionEventController.java:54-62
@GetMapping(path = "/records/{ingestionRecordId}/raw-payload")
public ResponseEntity<byte[]> resolveRawPayload(@PathVariable String ingestionRecordId) {
    IngestionEventService.RawPayload raw = service.loadRawPayload(ingestionRecordId);
    if (raw == null) return ResponseEntity.notFound().build();
    return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, raw.contentType())
            .header("X-Payload-SHA256", raw.sha256())
            .body(raw.bytes());
}
```

| 检查项 | 结论 | 说明 |
|---|---|---|
| 认证（Authentication） | **FAIL — 无** | 无 `@PreAuthorize`、无过滤器、无 API Key |
| 授权（Authorization） | **FAIL — 无** | 任何能访问者均可读取任意 `ingestionRecordId` |
| 调用方身份限制 | **FAIL — 无** | 不校验来源服务 |
| 访问审计 | **FAIL — 无** | 无审计日志（全仓搜索 `audit` 在 `services/` 生产代码零命中） |
| 读取范围限制 | **FAIL — 无** | 可按 ID 枚举；无租户/来源隔离 |
| 可被外部访问？ | **UNVERIFIED（取决于部署）** | 见 §3.6 |

### 3.6 `/internal` 的真实暴露面（不据 URL 判断）

| 层面 | 结论 | 证据 |
|---|---|---|
| Gateway 转发 | **PASS — 不转发** | `gateway/application.yml` 显式白名单，`/internal/**` 不在表中 |
| Compose 端口绑定 | **PASS（dev）** | `deploy/compose/compose.yaml:155` → `ports: ["127.0.0.1:8084:8084"]`，仅本机 |
| 应用监听地址 | **FAIL — 未限制** | `application.yml:32` 仅 `port: ${SERVER_PORT:8084}`，**未配置 `server.address`**，默认监听 `0.0.0.0` |
| 生产部署暴露 | **UNVERIFIED** | 仓库无生产编排；无法判断是否经 Ingress/Service 暴露 |

**关键判断**：`/internal` 前缀本身**不构成任何安全边界**。真正的边界是：① Gateway 不转发（已实现）；② Compose 绑 127.0.0.1（dev 已实现）；③ 应用层无鉴权（**缺失**）。任何能直接连到 `:8084` 的进程（同机其他容器、同 VPC 的其他 Pod、误配的端口暴露）均可读取全量 PII。

### 3.7 日志、异常、消息是否泄露 PII — **PASS**

| 位置 | 结论 | 证据 |
|---|---|---|
| `MeituanCallbackService` 的 4 处 `log.*` | **PASS** | 仅输出 `pathSegment` / `code` / `rawCallbackId` / `notifyType` / `sourceEventId`，**无 form 值** |
| 验签失败日志 | **PASS** | 明确注释「不记录任何签名值，只记录结论」 |
| 异常信息 | **PASS（基本）** | `safeCode(exception)` 只保留形如 `[A-Z][A-Z0-9_:.]{0,127}` 的错误码，否则降级为 `MEITUAN_INGESTION_FAILED` |
| Kafka 消息 | **PASS** | 仅 ID 与摘要 |
| Outbox | **PASS** | 同 Kafka |
| `mappingErrors` | **UNVERIFIED** | `MeituanEventMapper` 把解析错误写入 `mappingErrors` 子对象，其中是否可能包含原始值需逐个 `parseJsonField` 复核（本次未逐行审计） |

**注意**：日志 PASS 是「设计上没写」，不是「有脱敏机制拦截」。若未来有人加一行 `log.info("form={}", form)`，PII 会立即泄露且无任何拦截。

### 3.8 服务间身份认证 — **FAIL**

| 检查项 | 结论 | 证据 |
|---|---|---|
| Worker → Ingestion 取原始报文 | **FAIL — 无认证** | `HttpRequest.newBuilder(endpoint).timeout(timeout).GET().build()` —— 无任何 header |
| Task Control → Ingestion | **UNVERIFIED** | 未审计该链路 |
| mTLS | **FAIL — 无** | 全仓无 `clientAuth` / 证书配置 |
| API Key / OAuth | **FAIL — 无**（服务间） | `identity` 模块有 API Key，但仅用于 Gateway 对外，不用于服务间 |

**最严重的一处**：Worker 用**无认证的明文 HTTP GET** 拉取含 PII 的原始报文。

### 3.9 审计日志 — **FAIL**

全仓 `services/*/src/main/java` 搜索 `audit|access_log|AccessLog` **零命中**。

无任何记录回答：「谁在何时读取了哪条原始报文」。

---

## 4. 数据生命周期核验结果

| 检查项 | 结论 | 证据 |
|---|---|---|
| 保留期限配置 | **FAIL — 不存在** | 全仓 `retention|ttl|expire|purge` 在 `services/` + `deploy/` 的生产配置零命中（`lease_expires_at` 是任务租约，非数据保留） |
| 自动清理机制 | **FAIL — 不存在** | 无定时任务、无分区、无归档脚本 |
| 原始报文与派生 JSON 不同保留期 | **FAIL — 完全相同（均无期限）** | `raw_body` 与 `raw_payload` 均无任何期限 |
| 清理是否覆盖所有副本 | **FAIL — 无清理** | 若未来只清 `ingestion_record`，`raw_body` / `form_params_json` 仍留 PII |
| 误删保护 | **FAIL — 无** | 无软删除标记、无回收站 |
| 清理审计 | **FAIL — 无** | 无审计表 |
| 备份机制 | **UNVERIFIED** | 仓库无备份脚本；dev 环境备份策略未知 |
| 恢复与过期数据处理 | **FAIL — 无策略** | 无文档、无脚本 |

### 4.1 实际数据量（只读计数）

| 表 | 行数 | PII 副本数 |
|---|---|---|
| `ingestion_source_raw_callback` | **0** | 0 |
| `ingestion_record` | 3 | 3（但均为 `dev-smoke` / `dep0verify` 人工测试数据，**不含真实 PII**） |

**当前 dev 环境无真实 PII 积累**，但机制缺失意味着一旦接入真实回调，PII 将**无限累积**。

### 4.2 生命周期设计的关键缺口

`ingestion_record.raw_payload` 是 **Worker 重试与幂等的基础**：
- `IngestionRawPayloadResolver` 每次重试都重新 HTTP 拉取
- `WorkerOutputRegistrationRepository` 的不可变登记绑定 `content_sha256`
- 删除 `raw_payload` 会使**已进入重试队列的任务永久失败**

因此 **`ingestion_record` 不能简单按「PII 保留期」删除**，必须区分：
- `ingestion_source_raw_callback.raw_body`：纯证据，可在审计窗口后删除
- `ingestion_record.raw_payload`：运行时依赖，需与任务生命周期对齐

---

## 5. 当前风险及优先级

| # | 风险 | 严重度 | 影响 | 依据 |
|---|---|---|---|---|
| R1 | **原始报文接口无认证，明文 HTTP 传输** | **P0** | 任意可达进程可批量拉取含 PII 的原始报文；无审计无法追责 | §3.4 / §3.5 / §3.8 |
| R2 | **PII 无限期累积，无清理机制** | **P0** | 合规风险随时间线性上升；存储成本持续增长 | §4 |
| R3 | **PII 三处明文重复存储** | **P1** | 删除成本 ×3；泄露面 ×3；`form_params_json` 与 `raw_body` 完全冗余 | §1.2 |
| R4 | **DB 账号 ALL PRIVILEGES** | **P1** | 应用账号可删表、可篡改不可变证据 | §3.4 |
| R5 | **传输与静态均无加密** | **P1** | 数据文件或备份泄露即等于 PII 全泄露 | §3.1 / §3.2 |
| R6 | **无访问审计** | **P1** | 泄露发生后无法定位范围 | §3.9 |
| R7 | **应用监听 0.0.0.0 无限制** | **P2** | 依赖外部网络隔离兜底，边界脆弱 | §3.6 |
| R8 | **`safeParamsJson` 命名误导** | **P3** | 易被误认为已脱敏 | §2.2 |
| R9 | **`mappingErrors` 是否含原始值未确认** | **P3** | 潜在泄露点 | §3.7 |

---

## 6. 推荐目标架构

### 6.1 分层存储与保留策略

```
┌─────────────────────────────────────────────────────────────┐
│ L1 原始证据层  ingestion_source_raw_callback.raw_body       │
│    · 唯一权威原始字节，不可变                                │
│    · 加密存储（应用侧列加密或 TDE）                          │
│    · 保留期 = 审计窗口（由业务/合同/法规确定）               │
│    · 到期后：删除 raw_body，保留 raw_callback_id +          │
│      body_sha256 + 业务键（哈希锚点仍在）                    │
└─────────────────────────────────────────────────────────────┘
                          ↓ 解析
┌─────────────────────────────────────────────────────────────┐
│ L2 派生证据层  form_params_json                             │
│    · 建议【删除该列】或改为「脱敏版」                        │
│    · 理由：与 raw_body 信息冗余，无独立价值                  │
│    · 若保留：PII 字段脱敏，仅留结构与类型                    │
└─────────────────────────────────────────────────────────────┘
                          ↓ 映射
┌─────────────────────────────────────────────────────────────┐
│ L3 运行时输入层  ingestion_record.raw_payload               │
│    · 必须保留（重试/幂等依赖）                               │
│    · 保留期 = 任务生命周期（任务终态 + 重试窗口）            │
│    · 建议：PII 字段在此层【脱敏或移除】                      │
│      因为 Executor 只读 26 个非 PII 字段                     │
└─────────────────────────────────────────────────────────────┘
                          ↓ 执行
┌─────────────────────────────────────────────────────────────┐
│ L4 业务数据层  Doris ods_meituan_order                      │
│    · 已无 PII（现状正确）                                    │
│    · 长期保留，无需 PII 治理                                 │
└─────────────────────────────────────────────────────────────┘
```

### 6.2 关键设计决策：L3 是否可脱敏

**可以，且有强证据支持**：`MeituanOrderExecutor` 只读取 26 个字段（`order_id`、`total`、`ctime` 等），**完全不读** 13 个 PII 字段。

因此 L3 的 `fields` 子对象可安全地：
- **方案 A（推荐）**：白名单化 —— 只写 Executor 实际需要的字段
- **方案 B**：保留全量但 PII 字段替换为 `"[REDACTED]"`
- **方案 C**：保留全量明文，靠 L1 承担审计职责

方案 A 最彻底，但会削弱「来源事实完整快照」的可审计性。**建议 A + 保留 L1 作为唯一全量明文来源**。

### 6.3 服务间鉴权设计

```
Worker → Ingestion:
  GET /internal/ingestion/records/{id}/raw-payload
  Header: X-Internal-Token: <HMAC(serviceId, timestamp, path)>
  或 mTLS

Ingestion 侧:
  · 校验 token 的 serviceId 是否在允许列表
  · 校验 timestamp 偏差 < 60s（防重放）
  · 写审计记录（见 6.4）
  · 强制 HTTPS
```

### 6.4 访问审计设计

新增审计表（示意，不实现）：

| 列 | 说明 |
|---|---|
| `audit_id` | PK |
| `actor_service` | 调用方服务 ID |
| `ingestion_record_id` | 被读对象 |
| `action` | `READ_RAW_PAYLOAD` |
| `outcome` | `ALLOWED` / `DENIED` |
| `occurred_at` | 时间 |
| `request_id` | 追踪 ID |

**审计表本身不得含 PII**。

### 6.5 安全清理设计

```
清理任务（离线、可重入）:
  1. 按 raw_callback_id 分批选取超期记录
  2. 校验：关联任务是否已终态（避免误删运行时依赖）
  3. 软删除标记 → 观察期 → 物理删除 raw_body
  4. 每批写清理审计（batch_id, count, criteria, operator）
  5. 保留 body_sha256 作为「曾存在」的锚点
```

---

## 7. Developer Edition 必须完成的整改事项

按「是否阻塞进入下一阶段」判定。DE 的目标是可运行示例 + 安全基线，不是生产合规。

| # | 事项 | 理由 | 对应风险 |
|---|---|---|---|
| **DE-1** | 为 `/internal/ingestion/records/{id}/raw-payload` 增加服务间鉴权（共享密钥 + 时间戳，或 mTLS） | 当前完全裸奔；DE 已有多服务，不能靠网络隔离兜底 | R1 |
| **DE-2** | 为该接口增加访问审计（哪怕只写应用日志 + 结构化字段） | 无审计则 R1 无法追责 | R6 |
| **DE-3** | `ingestion_app` 权限收敛为 `SELECT, INSERT, UPDATE`（去掉 `DROP`/`ALTER`/`DELETE`） | 保护不可变证据 | R4 |
| **DE-4** | 删除 `ingestion_source_raw_callback.form_params_json` 或对其 PII 字段脱敏 | 与 `raw_body` 完全冗余，纯风险 | R3 |
| **DE-5** | 明确并文档化保留期策略（即使暂不实现清理） | 至少让后续实现有依据 | R2 |
| **DE-6** | 将 `safeParamsJson` 改名为 `signatureRedactedParamsJson` 或加注释澄清 | 防止误判已脱敏 | R8 |
| **DE-7** | 复核 `MeituanEventMapper.mappingErrors` 是否可能写入原始值 | 潜在泄露点 | R9 |
| **DE-8** | 为 DE 环境启用 `useSSL=true`（若 DB 支持）或明确文档化「DE 不加密」的边界 | 避免误以为已加密 | R5 |

**DE 可以暂不做的**：TDE、列级加密、完整清理任务、备份加密 —— 这些需要生产基础设施配合。

---

## 8. 未来生产增强事项

| # | 事项 | 前置依赖 |
|---|---|---|
| **P-1** | 数据库静态加密（TDE 或应用侧列加密 + KMS） | 密钥管理基础设施 |
| **P-2** | 全链路 TLS（应用↔DB、服务↔服务、外部↔入口） | 证书管理 |
| **P-3** | 实现分层的自动化保留与清理（L1 审计窗口、L3 任务生命周期） | DE-5 策略确定 |
| **P-4** | L3 `fields` 白名单化（只写 Executor 所需字段） | 确认 Executor 字段依赖稳定 |
| **P-5** | 完整访问审计 + 告警（异常批量读取、非工作时段读取） | DE-2 |
| **P-6** | 备份加密与恢复演练（含 PII 清理后的恢复验证） | P-1 |
| **P-7** | 数据主体权利响应能力（查询/删除某自然人的数据） | 需 PII 索引设计 |
| **P-8** | 重解析工具（读 L1 → 新版本映射 → 对照） | VERIFY-09 P1 的 `mappingVersion` 列 |

### 8.1 需要业务/法务确定的事项（本报告不代为决定）

| 事项 | 需要谁定 |
|---|---|
| 原始报文保留天数 | 业务 + 法务（依合同与适用法规） |
| 哪些 PII 字段「必须」保留原值 | 业务（是否有对账/纠纷处理需求） |
| 是否需要支持数据主体删除请求 | 法务 |
| 备份保留期是否与主库不同 | 法务 + 运维 |
| 跨地域存储限制 | 法务 |

**明确不决定具体天数**：本报告只提出「分层保留」结构，具体数值须由上述角色确定后填入配置。

---

## 9. 可执行的验收标准

| # | 验收项 | 验证方式 | 期望结果 |
|---|---|---|---|
| **AC-1** | 未认证请求不能读取原始报文 | `curl GET /internal/ingestion/records/{id}/raw-payload`（无 token） | `401` 或 `403`，**不返回 body** |
| **AC-2** | 未授权服务不能读取 | 用无效 serviceId 的 token 请求 | `403`，审计记 `DENIED` |
| **AC-3** | 授权服务能读取必要数据 | 用合法 token 请求 | `200` + `X-Payload-SHA256` 正确 |
| **AC-4** | 日志不泄露 PII | 触发验签失败、解析失败、Ingestion 失败；抓取全部日志 | 日志中不出现任何 13 个 PII 字段的值（可 grep 样本值验证） |
| **AC-5** | 异常不泄露 PII | 注入解析异常，检查 `failure_code` 与异常 message | 仅错误码，无原始值 |
| **AC-6** | 派生数据按策略脱敏 | 查询 `form_params_json`（若保留）或 `ingestion_record.raw_payload` | PII 字段为 `[REDACTED]` 或不存在 |
| **AC-7** | 过期清理不误删有效数据 | 构造「超期但任务未终态」的记录，跑清理 | 该记录**不被删除**；审计记录 skip 原因 |
| **AC-8** | 清理具备审计证据 | 跑一次清理 | 审计表有 `batch_id` / `count` / `criteria` / `operator` |
| **AC-9** | 原始摘要与 ODS 追溯仍正确 | 由 ODS `input_ref` 反查 → 校验 `body_sha256` → 比对 `payload_sha256` | 三层摘要关系可验证；清理 L1 后 `body_sha256` 仍可查（锚点保留） |
| **AC-10** | DB 账号不能删表 | 用 `ingestion_app` 执行 `DROP TABLE`（测试库） | 权限拒绝 |
| **AC-11** | 应用不监听 0.0.0.0（DE） | `netstat` / `ss` 检查 | 仅 `127.0.0.1` 或显式受控地址 |

**AC-4 的可执行化建议**：从样本中提取 PII 值作为「哨兵字符串」，在日志与异常中 grep，命中即失败。哨兵值**只存于测试代码**，不入仓库文档。

---

## 10. 实施顺序和依赖关系

```
阶段 1（可独立并行，DE 阻塞项）
├─ DE-3  DB 权限收敛          [无依赖，最低成本]
├─ DE-6  改名/注释澄清        [无依赖]
├─ DE-7  复核 mappingErrors   [无依赖，纯调查]
└─ DE-8  SSL 或文档化边界     [依赖 DB 支持]

阶段 2（DE 核心安全，必须完成）
├─ DE-1  服务间鉴权
│    └─ 依赖：无（可用共享密钥起步）
└─ DE-2  访问审计
     └─ 依赖：DE-1（审计需先有「允许/拒绝」判定）

阶段 3（数据面收敛）
├─ DE-4  删除/脱敏 form_params_json
│    └─ 依赖：确认无下游读取该列（已核实：仅测试用 find()）
└─ DE-5  保留期策略文档化
     └─ 依赖：业务/法务输入

阶段 4（生产增强，需基础设施）
├─ P-1 静态加密  → 依赖 KMS
├─ P-2 全链路 TLS → 依赖证书管理
├─ P-3 自动清理   → 依赖 DE-5 + DE-1（审计）
└─ P-4 L3 白名单化 → 依赖 DE-4 的字段依赖确认

阶段 5（长期能力）
└─ P-7 数据主体权利响应 → 依赖 P-3 + PII 索引设计
```

**关键路径**：`DE-1 → DE-2 → DE-5 → P-3`。若 DE-1/DE-2 未完成，后续任何清理机制都缺乏审计基础。

**无依赖可立即做**：DE-3、DE-6、DE-7。

---

## 11. 结论汇总

| 核验维度 | 结论 |
|---|---|
| PII 清单与流转 | **FAIL** — 13 个 PII 字段在 MySQL 三处明文重复；ODS 与消息层干净 |
| 静态存储加密 | **FAIL** — 无 |
| 传输链路加密 | **FAIL** — `useSSL=false`、服务间明文 HTTP、无 TLS |
| 敏感字段脱敏 | **FAIL** — 无；`safeParamsJson` 仅清 `sig` |
| 访问权限最小化 | **FAIL** — `ALL PRIVILEGES` |
| 原始报文接口认证 | **FAIL** — 完全无认证 |
| 原始报文接口授权 | **FAIL** — 无 |
| 服务间身份认证 | **FAIL** — Worker 无认证头 |
| 访问审计 | **FAIL** — 零命中 |
| 日志/异常/消息泄露 PII | **PASS** — 日志仅 ID 与错误码；消息仅 ID 与摘要 |
| 保留期限 | **FAIL** — 无 |
| 自动清理 | **FAIL** — 无 |
| 误删保护与清理审计 | **FAIL** — 无 |
| 备份与恢复策略 | **UNVERIFIED** — 仓库无证据 |
| ODS 无 PII | **PASS** — 26 列已核实 |

### 最重要的事实

1. **PII 在 MySQL 中明文重复 3 次，且永不删除。** `form_params_json` 与 `raw_body` 完全冗余，是纯粹的可删除风险面。
2. **`/internal/ingestion/records/{id}/raw-payload` 完全无认证、无审计，经明文 HTTP 传输。** `/internal` 前缀不构成安全边界；真正的边界只有 Gateway 白名单与 Compose 绑 127.0.0.1。
3. **`ingestion_record.raw_payload` 不能简单按 PII 保留期删除** —— 它是 Worker 重试与幂等的基础。生命周期设计必须分层：L1 证据可删、L3 运行时输入须与任务终态对齐。
4. **ODS 层已经干净**，这是当前实现的正确设计，应保持。

### 与 VERIFY-09 的关系

VERIFY-09 关注「原始报文是否完整留存且可追溯」，结论是**留存机制正确、取证链从未端到端验证**。
本报告关注「留存的 PII 是否被安全治理」，结论是**留存过于宽松且无任何治理机制**。

两者共同指向同一结构性判断：**证据留存设计是对的，围绕它的安全与生命周期控制几乎完全缺失。**

---

## 附录 A. 敏感信息处理声明

- 本报告**未**输出任何真实 PII 值（姓名、电话、地址、坐标）。
- PII 仅以**字段名**列出。
- **未**读取 `raw_body` / `raw_payload` 的实际内容。
- **未**输出数据库密码或完整连接凭据。
- **未**修改 VERIFY-09 报告。
- **未**清理 VERIFY-08 测试数据。

## 附录 B. 只读操作清单

| 操作 | 目标 |
|---|---|
| `git rev-parse` / `git log` / `git status` | 本地仓库 |
| `SHOW GRANTS` | `ingestion_app` |
| `information_schema.columns`（表名/列名/类型） | `ingestion_db`、`data_platform_poc` |
| `COUNT(*)` | `ingestion_record`、`ingestion_source_raw_callback` |
| 文件读取 | `services/ingestion/**`、`services/worker-runtime/**`、`services/gateway/**`、`deploy/**`、样本 **key 名**扫描 |

未执行任何 `INSERT` / `UPDATE` / `DELETE` / `DROP` / `TRUNCATE` / DDL。
