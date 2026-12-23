# E2-01-VERIFY-11：PII 安全架构约束与最小实施方案设计

> 文档类型：**架构设计提案**（待架构审查，**未实现、未验证**）
> 日期：2026-12-23
> 关联：[VERIFY-09 原始报文证据链核验](E2-01-VERIFY-09-raw-payload-evidence-audit.md)、[VERIFY-10 PII 安全治理核验](E2-01-VERIFY-10-pii-security-governance-audit.md)、[DE-EXAMPLE-01 计划](DE-EXAMPLE-01-plan.md)
> 维护责任：本报告为设计输入。**任何方案在审查通过并实施前，不得描述为已具备的安全能力。**
> 核验方式：只读。未修改代码、DDL、配置、数据库；未提交 Git。

## 0. 执行环境

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `c9b6ff0ee8f58bfa80225cf65d9ec91cb08d22c5` |
| 工作区 | 仅含 VERIFY-09 / VERIFY-10 两个未跟踪报告（`??`），无其他变更 |
| 前置报告 | VERIFY-09（23486 字节）、VERIFY-10（30780 字节）均存在，**本次未修改** |

---

## 1. 当前安全架构现状

### 1.1 已有能力（PASS）

| 能力 | 状态 | 证据 |
|---|---|---|
| Gateway → Identity 内部认证有服务间令牌 | **PASS** | `InternalAuthenticationController`：`X-Gateway-Token` + `constantTimeEquals`，**未配置即拒绝** |
| 令牌为空时 fail-closed | **PASS** | `if (gatewayToken.isBlank() \|\| !constantTimeEquals(...)) return unauthorized();` |
| API Key 只存 SHA-256 | **PASS** | `ApiKeyCredentialRepository` 注释「只保存 SHA-256 哈希」 |
| 凭证格式解析集中在 Identity | **PASS** | `ApiKeyAuthenticationService.parse()`，Gateway 只转发 |
| 认证失败不区分「keyId 不存在」与「secret 错误」 | **PASS** | `ApiKeyAuthenticationService:45-52` |
| 日志不含 secret | **PASS** | 只记 `keyId`；`log.info("... keyId={}", parsed.keyId())` |
| Gateway 不转发 `/internal/**` | **PASS** | `gateway/application.yml` 显式白名单 |
| 美团验签 fail-closed | **PASS** | `require-signature: ${...:true}`，未配置密钥则拒绝 |
| `sig` 不建列、不写日志、`form_params_json` 中置空 | **PASS** | `safeParamsJson` + `V3` DDL |
| ODS 不含 PII | **PASS** | 26 列已核实 |
| Kafka 消息不含 PII | **PASS** | `IngestionEventService:105-110` 仅 ID 与摘要 |

### 1.2 缺失能力（FAIL）

| 能力 | 状态 | 证据 |
|---|---|---|
| 服务间身份认证（除 Gateway→Identity 外） | **FAIL** | `IngestionRawPayloadResolver` 的 `HttpRequest` **无任何 header** |
| 原始报文接口认证/授权/审计 | **FAIL** | `resolveRawPayload()` 无 `@PreAuthorize`、无过滤器 |
| 访问审计 | **FAIL** | 全仓 `audit\|access_log` 生产代码零命中 |
| 数据生命周期（TTL/清理） | **FAIL** | 生产配置零命中 |
| 传输加密 | **FAIL** | `useSSL=false`；服务间明文 HTTP |
| 静态加密 | **FAIL** | 无 TDE、无列加密 |
| DB 最小权限 | **FAIL** | 全部 `GRANT ALL PRIVILEGES`（`01-create-databases.sh:70-81`） |
| 脱敏机制 | **FAIL** | `safeParamsJson` 仅清 `sig` |

### 1.3 结构性事实（设计必须正视）

| # | 事实 | 证据 |
|---|---|---|
| S1 | **Flyway 复用应用账号**，无独立迁移账号 | 六个服务均未配置 `spring.flyway.user/password`；`data-service`/`pipeline` 显式 `flyway.enabled: true` 但未指定账号 |
| S2 | **`ingestion_record.raw_payload` 是 Worker 重试与幂等的运行时依赖** | `IngestionRawPayloadResolver.resolve()` 每次重试都重新 HTTP 拉取 |
| S3 | **Executor 只读 26 个非 PII 字段**，完全不读 13 个 PII 字段 | `MeituanOrderExecutor:195-241` |
| S4 | **九个服务通过 `deploy/environments/.env.active` 注入环境变量** | `.run/7-worker-runtime.run.xml` 的 `net.ashald.envfile` 插件 |
| S5 | **已存在可复用的服务间令牌模式** | `IDENTITY_GATEWAY_TOKEN` + `constantTimeEquals` + 空值拒绝 |
| S6 | **已有 Claim 凭证机制**（`claimToken`）用于 Worker→Task Control | `ClaimAwareExecutionResultService` |
| S7 | **PII 在 MySQL 明文重复 3 处** | `raw_body` + `form_params_json` + `raw_payload` |

---

## 2. PII 分类和数据流

### 2.1 PII 分类（复核 VERIFY-10 的 13 个字段）

VERIFY-10 将所有坐标字段一并归入 PII。**本报告修正该分类**：坐标的敏感性取决于其指向对象。

#### A 类：个人身份信息（强 PII）

| 字段 | 指向 | 敏感性 | 判断依据 |
|---|---|---|---|
| `recipient_name` | 收件人（自然人） | **高** | 直接识别自然人 |
| `recipient_phone` | 收件人 | **高** | 直接识别自然人 |
| `recipient_phone_end` | 收件人 | **中** | 末四位，配合其他信息可关联 |
| `dispatcher_name` | 配送员（自然人） | **高** | 直接识别自然人（员工） |
| `dispatcher_mobile` | 配送员 | **高** | 直接识别自然人（员工） |
| `dispatcher_mobile_end` | 配送员 | **中** | 末四位 |

#### B 类：个人位置关联信息（准标识符）

| 字段 | 指向 | 敏感性 | 判断依据 |
|---|---|---|---|
| `latitude` / `longitude` | **收货地点** | **高** | 收货地址坐标 = 自然人住所/工作地位置。与 `order_id` 或时间戳结合可定位个人 |

**注意**：`latitude`/`longitude` 是否为「收货地址」需**代码或样本验证**。当前仅从字段名推断 —— 该判断标记 **UNVERIFIED**，需在实际样本中确认这两个字段的语义（可能是门店坐标的别名）。

#### C 类：商业主体信息（非个人 PII）

| 字段 | 指向 | 敏感性 | 判断依据 |
|---|---|---|---|
| `wm_poi_name` | 商家门店名称 | **低** | 公开商业信息 |
| `wm_poi_address` | 商家门店地址 | **低-中** | 经营场所地址，通常公开；但若为个体工商户可能关联自然人 |
| `wm_poi_phone` | 商家门店电话 | **低-中** | 经营联系电话 |
| `poiLatitude` / `poiLongitude` | **门店位置** | **低** | 商业经营场所坐标，非个人住所 |

**修正说明**：VERIFY-10 将 `poiLatitude`/`poiLongitude` 与 `latitude`/`longitude` 等同处理不准确。前者是**门店经营地址**（商业信息），后者才是**收货地址**（个人位置）。二者的治理要求应不同。

**仍需确认（UNVERIFIED）**：
- `latitude`/`longitude` 的确切语义（收货地 / 骑手实时位置 / 门店位置）
- `wm_poi_address` 是否可能为个体工商户的居住地址

### 2.2 数据流

```
美团回调 (form, 含全部 13 个 PII 字段)
  │
  ├─► [L1] ingestion_source_raw_callback.raw_body        ← 全量 PII 明文（原始字节）
  │
  ├─► [L2] ingestion_source_raw_callback.form_params_json ← 全量 PII 明文（仅 sig 置空）
  │                                                          ⚠ 与 L1 完全冗余
  └─► [L3] ingestion_record.raw_payload.fields            ← 全量 PII 明文（Mapper 遍历 form.values()）
                                                             ⚠ 但 Executor 只用 26 个非 PII 字段
        │
        ├─► Kafka / Outbox                                ← 仅 ID + 摘要（无 PII）✓
        │
        └─► [L4] Doris ods_meituan_order                  ← 无 PII ✓
```

**结论**：PII 的必要性逐层递减，但当前存储逐层复制。

---

## 3. 最小安全目标架构

### 3.1 设计原则

| 原则 | 说明 |
|---|---|
| **复用已有模式** | 服务间认证复用 `IDENTITY_GATEWAY_TOKEN` 的「共享令牌 + 恒定时间比较 + 空值拒绝」模式，不引入 IAM/OAuth2/OIDC |
| **不新增服务** | 不引入密钥管理服务、审计服务、策略中心 |
| **不阻塞 IDEA 调试** | 所有凭证经 `.env.active` 注入，与现有 `IDENTITY_GATEWAY_TOKEN` 同机制 |
| **默认拒绝** | 凭证未配置 = 拒绝，不退化为匿名（沿用现有 `gateway-token` 语义） |
| **最小字段暴露** | 敏感接口只返回调用方必需的数据 |
| **可替换** | 认证层抽象为单一 `ServiceAuthenticator` 接口，未来可换 IAM 实现 |

### 3.2 目标架构图

```
┌──────────────────────────────────────────────────────────────┐
│ 调用方（Worker Runtime）                                       │
│   配置：WORKER_RUNTIME_SERVICE_TOKEN=<token>                  │
│   请求：GET /internal/ingestion/records/{id}/raw-payload       │
│         Header: X-Service-Id: worker-runtime                   │
│         Header: X-Service-Token: <token>                       │
└──────────────────────────────────────────────────────────────┘
                          ↓
┌──────────────────────────────────────────────────────────────┐
│ Ingestion                                                     │
│  ServiceAuthenticationFilter                                  │
│    1. 读 X-Service-Id / X-Service-Token                       │
│    2. 查配置的允许服务表（serviceId → token）                  │
│    3. constantTimeEquals 比较                                  │
│    4. 未配置 / 不匹配 → 401，写审计                            │
│    5. 通过 → 注入 ServicePrincipal，写审计（ALLOWED）          │
│                                                               │
│  resolveRawPayload()                                          │
│    · 校验 ServicePrincipal 是否在「允许读原始报文」集合        │
│    · 不存在 → 404（不区分「无权限」与「不存在」防枚举）        │
│    · 通过 → 返回字节 + X-Payload-SHA256                       │
└──────────────────────────────────────────────────────────────┘
```

---

## 4. 服务身份认证方案

### 4.1 认证方式选择

| 方案 | 优点 | 缺点 | 结论 |
|---|---|---|---|
| **A. 共享密钥（每服务一个 token）** | 实现最简单；复用现有 `constantTimeEquals` 模式；无需新基础设施 | token 轮换需重启；无自动过期 | **选用**（DE 阶段） |
| B. HMAC 签名（token + timestamp + path） | 防重放；token 不直接传输 | 实现复杂度上升；时钟同步要求 | **未来增强**（B 类） |
| C. mTLS | 最强 | 需证书管理基础设施 | **生产增强**（C 类） |
| D. OAuth2 / OIDC / IAM | 完整 | 明确禁止；超出 DE 范围 | **不采用** |

**决策**：DE 阶段采用 **方案 A**，但接口抽象为可替换的 `ServiceAuthenticator`。

### 4.2 凭证定义

| 项 | 设计 |
|---|---|
| 凭证形态 | 每服务一个高熵随机串（≥32 字节 base64url） |
| 配置键 | `platform.internal-auth.services.<serviceId>.token` |
| 环境变量 | 由 `.env.active` 注入，例如 `WORKER_RUNTIME_SERVICE_TOKEN` |
| 存储 | **不写入代码**；仅 env / 受保护配置文件 |
| 允许列表 | `platform.internal-auth.services.<serviceId>.allowed-endpoints`（可选，默认按接口硬编码） |
| 轮换 | 支持双 token（current + previous）并存的过渡期 |

### 4.3 传递方式

```
Header: X-Service-Id: worker-runtime
Header: X-Service-Token: <token>
```

**不复用** `X-Gateway-Token`：后者语义是「Gateway 专属」，混用会让 Gateway 令牌泄露面扩大到所有服务。

**契约落点**：新增 `platform-contracts/src/main/java/com/mtx/dataplatform/contracts/auth/ServiceAuthentication.java`（常量 + `ServicePrincipal` record），与现有 `CallerAuthentication` 并列。

### 4.4 验证位置

**单一位置**：Ingestion 侧的 `ServiceAuthenticationFilter`（`OncePerRequestFilter`）。

- 只作用于 `/internal/**` 路径（`shouldNotFilter` 排除 `/actuator/**`、`/internal/ingestion/meituan/callbacks/**`）
- **美团回调路径必须排除**：外部美团无法提供内部令牌
- 验证通过后注入 `request.setAttribute(SERVICE_PRINCIPAL, principal)`

### 4.5 失败处理

| 场景 | 响应 | 审计 |
|---|---|---|
| 无 `X-Service-Id` | `401 UNAUTHORIZED` | `DENIED`（reason=`MISSING_SERVICE_ID`） |
| 服务未在允许列表 | `401 UNAUTHORIZED` | `DENIED`（reason=`UNKNOWN_SERVICE`） |
| token 不匹配 | `401 UNAUTHORIZED` | `DENIED`（reason=`INVALID_TOKEN`） |
| 服务端未配置任何 token | `503 AUTHENTICATION_UNAVAILABLE` | `DENIED`（reason=`AUTH_NOT_CONFIGURED`） |
| 通过但无权读该资源 | `404 NOT_FOUND` | `DENIED`（reason=`NOT_PERMITTED`） |
| 资源不存在 | `404 NOT_FOUND` | `ALLOWED` + `NOT_FOUND` |

**关键**：`401` 与 `404` 的区分 —— 未认证返回 `401`（明确告知需认证），已认证但无权/不存在统一返回 `404`（防资源枚举）。

### 4.6 配置方式（三环境）

| 环境 | 注入方式 |
|---|---|
| **IDEA 独立启动** | `.run/*.run.xml` 已启用 `net.ashald.envfile` 读 `deploy/environments/.env.active`；新增键自动生效，**无需改 Run Configuration** |
| **local（Compose）** | `deploy/compose/compose.yaml` 增加 `secrets:` 或 `environment:` |
| **dev** | `deploy/environments/.env.dev` 增加对应键 |

**兼容性验证**：现有 `IDENTITY_GATEWAY_TOKEN` 已在 `.env.dev.example:79` 以此方式工作，证明该机制可用。

---

## 5. 原始报文接口安全方案

### 5.1 接口定义（不变）

```
GET /internal/ingestion/records/{ingestionRecordId}/raw-payload
```

**接口契约不变**，仅在服务端增加鉴权层。Worker 侧需增加请求头。

### 5.2 调用方身份验证

- 由 §4 的 `ServiceAuthenticationFilter` 统一处理
- 仅 `worker-runtime` 在允许读取原始报文的服务列表中
- 其他服务（即使认证通过）访问该路径 → `404`

### 5.3 读取权限验证

**最小实现**：硬编码允许列表

```
platform.internal-auth.raw-payload-readers = worker-runtime
```

**不做**：按 `source_id` / 租户的数据级授权（当前无此需求，且 E5 的授权能力本身未实现 —— 见 `DE-EXAMPLE-01-plan.md` §5.6）。

### 5.4 数据访问范围限制

| 限制 | 实现 |
|---|---|
| 只能按 `ingestionRecordId` 精确读取 | 现有行为，保持 |
| 不能列出/枚举 | 无 list 接口，保持 |
| 不能跨来源 | `ingestion_record` 无跨来源概念，暂不限制（记录为 C 类增强） |
| 响应大小上限 | 现有 `maxBytes`（10 MiB），保持 |

### 5.5 访问审计内容

**最小实现**：结构化应用日志（不新增表）

```
level=INFO event=RAW_PAYLOAD_ACCESS
  serviceId=worker-runtime
  ingestionRecordId=<uuid>
  outcome=ALLOWED|DENIED|NOT_FOUND
  reason=<code>
  requestId=<correlation>
```

**约束**：审计日志**不得**包含 `raw_body` 内容、PII 值、token。

**B 类增强**：写入独立审计表（`internal_access_audit`），支持查询与告警。

### 5.6 各场景处理

| 场景 | 状态码 | 响应体 | 审计 |
|---|---|---|---|
| 未认证（无 token） | `401` | `{"code":"UNAUTHORIZED"}` | `DENIED` |
| 未授权（非 reader） | `404` | `{"code":"NOT_FOUND"}` | `DENIED` |
| 资源不存在 | `404` | `{"code":"NOT_FOUND"}` | `NOT_FOUND` |
| 认证+授权通过 | `200` | 字节 + `X-Payload-SHA256` | `ALLOWED` |
| 认证服务未配置 | `503` | `{"code":"AUTHENTICATION_UNAVAILABLE"}` | `DENIED` |

### 5.7 Worker 调用方式调整

**当前**（`IngestionRawPayloadResolver:85-87`）：

```java
HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(timeout).GET().build();
```

**改为**：

```java
HttpRequest request = HttpRequest.newBuilder(endpoint)
        .timeout(timeout)
        .header("X-Service-Id", serviceId)          // 来自配置，默认 "worker-runtime"
        .header("X-Service-Token", serviceToken)    // 来自环境变量
        .GET().build();
```

**配置新增**：

```yaml
worker-runtime:
  input:
    ingestion:
      service-id: ${WORKER_RUNTIME_SERVICE_ID:worker-runtime}
      service-token: ${WORKER_RUNTIME_SERVICE_TOKEN:}
```

**空 token 时行为**：启动时**不**失败（保持 IDEA 可启动），但首次取数会得到 `401`，并在日志中明确提示「未配置服务间令牌」。这是刻意的取舍 —— 启动不阻塞，运行时明确失败。

**更严格选项**：`service-token` 为空时构造期抛异常（fail-fast）。**建议不采用**，因为会让未配置该变量的开发者在启动九个服务时全部失败。

### 5.8 明确不依赖的措施

| 措施 | 为何不足 |
|---|---|
| `/internal` 路径前缀 | 不构成安全边界（VERIFY-10 §3.6） |
| Gateway 不转发 | 只防经 Gateway 的外部流量；直连 `:8084` 仍可达 |
| Compose 绑 `127.0.0.1` | 仅 dev；生产编排未知；同机其他容器仍可访问 |
| 应用监听 `0.0.0.0` | 现状如此，需显式配置 `server.address` 才算加固 |

---

## 6. 数据生命周期方案

### 6.1 分层职责与生命周期

| 层 | 数据 | 用途 | 是否必要 | 删除约束 | 生命周期管理 |
|---|---|---|---|---|---|
| **L1** | `ingestion_source_raw_callback.raw_body` | 唯一权威原始字节；验签复盘；重解析基础 | **必要** | 不可在任务活跃期删除 | 审计窗口后删除 `raw_body`，**保留** `raw_callback_id` + `body_sha256` + `business_key` 作为「曾存在」锚点 |
| **L2** | `ingestion_source_raw_callback.form_params_json` | 解析后键值快照 | **不必要**（与 L1 完全冗余） | 无下游读取（`find()` 仅测试用） | **建议直接删除该列**；若保留则必须脱敏 PII |
| **L3** | `ingestion_record.raw_payload` | **Worker 重试与幂等的运行时依赖** | **必要** | 不可在任务未终态时删除 | 与任务生命周期对齐：任务终态 + 重试窗口后删除 |
| **L4** | `data_platform_poc.ods_meituan_order` | 业务结构化数据 | **必要** | 无 PII | 长期保留；按业务数据治理 |
| **L5** | 数据库备份 | 灾备 | 必要 | — | 备份加密；备份保留期独立于主库（需法务确认） |

### 6.2 关键约束：L3 不能按 PII 期限删除

**证据**：`IngestionRawPayloadResolver.resolve()` 在每次 Worker 重试时重新 HTTP 拉取 `raw_payload`。若 `raw_payload` 已删除：
- 已进入重试队列的任务**永久失败**（`INGESTION_RAW_PAYLOAD_HTTP_404`）
- 幂等校验 `content_sha256` 无法重算

**因此**：L3 的删除条件必须是「任务终态 且 超过重试窗口」，而非「PII 保留期到期」。

**推荐实现**：`ingestion_record` 增加 `retention_eligible_at`（任务终态时写入），清理任务只删 `retention_eligible_at < now - window` 的行。

### 6.3 L3 的 PII 可否提前移除

**可以，且证据充分**：`MeituanOrderExecutor` 只读取 26 个字段，**完全不读** 13 个 PII 字段（`MeituanOrderExecutor:195-241`）。

三个选项：

| 选项 | 做法 | 优点 | 缺点 |
|---|---|---|---|
| **A（推荐）** | `fields` 白名单化：只写 Executor 需要的字段 | PII 从 L3 彻底消失；存储减少 | 失去「来源事实完整快照」；重解析需回 L1 |
| B | PII 字段替换为 `"[REDACTED]"` | 保留结构；实现简单 | 字段仍存在，易被误用 |
| C | 保持现状 | 无改动 | PII 继续累积 |

**建议 A**，理由：L1 已承担全量证据职责，L3 只是运行时输入，无需完整快照。

**风险**：若未来 Executor 需要新字段，需同时改 L3 白名单与 L1 解析 —— 这是**刻意的耦合**，用于强制「新增字段必须显式声明」。

### 6.4 重解析能力保护

| 需求 | 保障 |
|---|---|
| 用历史原始报文重解析 | L1 `raw_body` 在审计窗口内保留 |
| 更换解析版本不覆盖原始证据 | L1 不可变（现有 `UPDATE` 不含 `raw_body`） |
| 追踪原始报文 / 解析版本 / ODS 关系 | 需将 `mappingVersion` 从 JSON 提升为列（VERIFY-09 P1 建议） |

**缺口**：当前无重解析工具，`mappingVersion` 埋在 JSON 内。属 B 类增强。

### 6.5 备份与其他副本

| 副本 | 治理要求 |
|---|---|
| MySQL 物理备份 | 加密；保留期独立；**清理 L1/L3 后备份中仍存在 PII**（需在备份保留期设计中考虑） |
| Doris 备份 | 无 PII，无需特殊处理 |
| 日志归档 | 已确认日志不含 PII（VERIFY-10 §3.7） |
| 开发机本地副本 | `.env.active` 含 DB 密码 → 开发机可直连读 PII（**组织性风险，非技术可解**） |

### 6.6 需业务/合规输入的事项（**本报告不代为决定**）

| 事项 | 需谁定 | 影响 |
|---|---|---|
| L1 审计窗口天数 | 业务 + 法务 | 清理任务参数 |
| L3 重试窗口天数 | 运维（与任务 SLA 对齐） | 清理任务参数 |
| 备份保留期 | 法务 + 运维 | 备份策略 |
| 哪些 PII 字段「必须」保留原值 | 业务（是否有对账/纠纷需求） | L1 是否可脱敏 |
| 是否需支持数据主体删除请求 | 法务 | 需 PII 索引设计 |
| 跨地域存储限制 | 法务 | 部署架构 |

---

## 7. 数据库权限模型

### 7.1 现状问题

`deploy/compose/mysql/init/01-create-databases.sh:70-81` 对全部九个账号执行 `GRANT ALL PRIVILEGES`。

**实测**（VERIFY-10）：

```
GRANT ALL PRIVILEGES ON `ingestion_db`.* TO `ingestion_app`@`%`
GRANT ALL PRIVILEGES ON `ingestion_test_db`.* TO `ingestion_app`@`%`
```

**后果**：应用账号可 `DROP TABLE`、可篡改 `raw_body`（破坏不可变证据）、可 `DELETE` 全部数据。

### 7.2 关键约束：Flyway 复用应用账号（S1）

**事实**：六个服务均未配置 `spring.flyway.user/password`。`data-service` 与 `pipeline` 显式 `flyway.enabled: true` 但未指定账号 → Flyway 使用 `spring.datasource` 账号。

**因此不能简单移除 `ALTER`/`CREATE`/`DROP`** —— 否则 Flyway 启动即失败。

### 7.3 账号职责设计

| 账号类型 | 用途 | 所需权限 | 使用场景 |
|---|---|---|---|
| **`<service>_app`**（运行） | 应用运行时 | `SELECT, INSERT, UPDATE, DELETE`（按需） | 服务进程 |
| **`<service>_migrator`**（迁移） | Flyway | `SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, DROP, REFERENCES` | 仅迁移时 |
| **`<service>_readonly`**（只读） | 排障/报表 | `SELECT` | 人工排查 |
| **`admin`**（运维） | DDL/DBA | 全库 + `GRANT OPTION` | 人工运维 |
| **`<service>_test_app`**（测试） | 集成测试 | 同 migrator（需建表） | `mvn test` |

### 7.4 各服务实际权限需求

| 服务 | 迁移数 | 运行期需要的写权限 | 备注 |
|---|---|---|---|
| `ingestion` | 3 | `ingestion_record` INSERT、`ingestion_source_raw_callback` INSERT+UPDATE、`ingestion_event_outbox` INSERT+UPDATE | **不应有 DELETE**（证据不可删） |
| `task-control` | 7 | inbox/outbox/retry/DLT 的 INSERT+UPDATE | 有 DLT 转发，可能需要状态更新 |
| `worker-runtime` | 6 | `worker_output_registration` INSERT、`worker_execution_*` INSERT+UPDATE | 登记表不可变，不应有 UPDATE |
| `platform-management` | 12 | validation/publication/pointer 的 INSERT+UPDATE | — |
| `data-service` | 1 | 无写入（纯读） | **应只有 SELECT** |
| `pipeline` | 1 | pipeline 定义 CRUD | 可能需要 DELETE |
| `identity` | 0 | API Key 表读（+ 初始化写） | — |

### 7.5 迁移路径（最小改造）

**阶段 1（不破坏现有）**：仅收敛 `ingestion_app`
- 去掉 `DROP`、`ALTER`、`CREATE`、`INDEX`、`REFERENCES`
- 保留 `SELECT, INSERT, UPDATE`
- **但** Flyway 需要 `CREATE`/`ALTER` → 必须先拆出 `ingestion_migrator`

**阶段 2**：为 `ingestion` 引入独立迁移账号
- `spring.flyway.user=${INGESTION_MIGRATOR_USERNAME}`
- `spring.flyway.password=${INGESTION_MIGRATOR_PASSWORD}`
- `ingestion_app` 收敛为 DML-only

**阶段 3**：其余服务按同模式推进

### 7.6 对 IDEA 的影响

新增两个环境变量（`*_MIGRATOR_USERNAME` / `*_MIGRATOR_PASSWORD`）到 `.env.active`。Run Configuration **无需修改**（envfile 插件自动读取）。

**但**：开发者本地 MySQL 若未创建 migrator 账号，服务启动会失败。需在 `01-create-databases.sh` 同步创建，并在 `docs/development/idea-local-startup-guide.md` 说明。

### 7.7 明确不做

- 不做列级权限（MySQL 不支持原生列级 GRANT）
- 不做行级安全（RLS）
- 不引入外部授权服务

---

## 8. 加密边界

### 8.1 现状

| 链路 | 现状 | 证据 |
|---|---|---|
| 服务 → MySQL | `useSSL=false` | `application.yml` 各服务 |
| 服务 → Doris | 未启用 SSL | 同类配置 |
| 服务 → Kafka | 未配置 SSL/SASL | `UNVERIFIED` |
| Worker → Ingestion | `http://` 明文 | `WORKER_RUNTIME_INGESTION_BASE_URL=http://127.0.0.1:8084` |
| 美团 → Ingestion | `UNVERIFIED` | 仓库无对外暴露层配置 |
| MySQL 存储 | 未加密 | 无 TDE 配置 |
| 备份 | `UNVERIFIED` | 仓库无备份脚本 |

### 8.2 分级要求

| 项 | DE 必须 | DE 环境限制 | 生产增强 |
|---|---|---|---|
| **服务间传输加密** | **必须**：Worker→Ingestion 至少支持 HTTPS 配置项 | 本地 Compose 无证书，可继续 `http://127.0.0.1`，但**配置项必须存在且文档化** | 全链路 mTLS |
| **DB 连接加密** | **应当**：提供 `useSSL=true` 配置开关 | dev MySQL 8.0 支持自签证书；若未配置可保留 `false` 但**必须文档化边界** | 强制 `useSSL=true` + 证书校验 |
| **DB 存储加密** | **不必**（DE） | 需 KMS/基础设施 | TDE 或应用侧列加密 |
| **备份加密** | **不必**（DE） | 无备份机制 | 备份加密 + 恢复演练 |

### 8.3 不得夸大的表述

- 当前 **无任何加密能力**。配置项 `useSSL` 存在但值为 `false`，**不构成「已支持加密」**。
- 新增 HTTPS 配置项**不等于**已启用加密。
- 任何加密能力在**实际配置并验证**前，状态必须标记 `UNVERIFIED`。

---

## 9. 对现有工程及 E1～E6 的影响

### 9.1 接口契约

| 接口 | 是否修改 | 说明 |
|---|---|---|
| `GET /internal/ingestion/records/{id}/raw-payload` | **路径与响应不变**，新增请求头要求 | Worker 侧需同步改调用 |
| `POST /internal/auth/verify` | 不变 | 复用现有模式 |
| 其他 `/internal/**` | **B 类阶段**逐步覆盖 | A 类只覆盖原始报文接口 |

### 9.2 数据库表结构

| 变更 | 类型 | 是否必须 |
|---|---|---|
| 删除 `form_params_json` | DDL（A 类） | 是（推荐） |
| `ingestion_record.retention_eligible_at` | DDL（B 类） | 否（清理实现时） |
| `mapping_version` 提升为列 | DDL（B 类） | 否（重解析时） |
| 新增 `internal_access_audit` 表 | DDL（B 类） | 否（审计落库时） |

**A 类阶段只需一处 DDL**：删除 `form_params_json`。

### 9.3 Worker 重试、幂等、重解析

| 能力 | 影响 | 说明 |
|---|---|---|
| Worker 重试 | **无影响** | `raw_payload` 保留策略不变 |
| 幂等（`content_sha256`） | **无影响** | 登记表不变 |
| 重解析 | **无影响**（当前不支持，未来依赖 L1） | L1 保留策略需与重解析需求对齐 |

### 9.4 九个服务独立启动

| 影响 | 说明 |
|---|---|
| **不阻塞启动** | 服务令牌为空时**不 fail-fast**，只在调用时 401 |
| **需新增 env 变量** | 通过 `.env.active` 注入，`net.ashald.envfile` 自动加载 |
| **Ingestion 需新增过滤器** | 纯 Spring 配置，不改变启动顺序 |

### 9.5 IDEA Run Configuration

**无需修改任何 `.run/*.run.xml`**。理由：九个配置均已启用 `net.ashald.envfile` 读 `deploy/environments/.env.active`（见 `.run/7-worker-runtime.run.xml:16-21`）。新增变量只需加到 `.env.active` 指向的文件。

**唯一注意**：若采用「fail-fast on empty token」方案，则需修改配置。本方案**不采用** fail-fast。

### 9.6 local / dev 部署

| 环境 | 变更 |
|---|---|
| `local`（Compose） | `compose.yaml` 增加环境变量；`01-create-databases.sh` 增加 migrator 账号 |
| `dev` | `.env.dev` 增加键；MySQL 需手工创建 migrator 账号 |
| `IDEA` | `.env.active` → `.env.dev` 或 `.env.local` 增加键 |

### 9.7 E1～E6 开发顺序

| 阶段 | 影响 | 说明 |
|---|---|---|
| **E1**（美团接入） | **已基本完成**；A 类安全项应在 E1 收尾时补齐 | 原始报文接口鉴权属 E1 的自然延伸 |
| **E2**（ODS Example） | **无阻塞** | 已完成 Writer/ODS；A 类安全项不改变 ODS 契约 |
| **E3**（标准模型） | 无影响 | 纯映射规则 |
| **E4**（DWD/DIM/DWS/ADS） | 无影响 | 多行产出问题独立于安全 |
| **E5**（查询授权） | **A 类不解决 E5 缺口** | E5 的数据集级授权（403）仍未实现，见 `DE-EXAMPLE-01-plan.md` §5.6 |
| **E6**（运维文档） | 需补充安全运维章节 | 凭证轮换、审计查询 |

**结论**：A 类安全项**不阻塞** E2～E6，可与 E2 并行推进。

---

## 10. A/B/C 三类实施清单

### A. 当前必须确定的架构约束（不实现即不得使用真实 PII）

| # | 事项 | 优先级 | 涉及模块/文件 | DB 变更 | 前置依赖 | 验收标准 | 阻塞其他开发？ |
|---|---|---|---|---|---|---|---|
| **A-1** | 服务间认证契约与过滤器 | **P0** | `platform-contracts/.../auth/ServiceAuthentication.java`（新增）、`ingestion/.../ServiceAuthenticationFilter.java`（新增） | 否 | 无 | 无 token 请求返回 401 | 否 |
| **A-2** | 原始报文接口鉴权 + 审计日志 | **P0** | `IngestionEventController`、`ServiceAuthenticationFilter` | 否 | A-1 | 未授权服务返回 404；日志含 `serviceId`/`outcome` | 否 |
| **A-3** | Worker 侧携带服务令牌 | **P0** | `IngestionRawPayloadResolver`、`worker-runtime/application.yml` | 否 | A-1 | 携带正确 token 返回 200 | 否 |
| **A-4** | 删除 `form_params_json` | **P1** | `V3__create_meituan_raw_callback.sql` 新增迁移；`MeituanCallbackService`、`MeituanRawCallbackRepository` | **是** | 确认无下游读取（已核实：`find()` 仅测试用） | 该列不存在；测试改用 `raw_body` | 否 |
| **A-5** | `ingestion_app` 权限收敛（引入 migrator 账号） | **P1** | `01-create-databases.sh`、`application.yml`（flyway.user） | 是（账号） | 无 | 应用账号无法 `DROP TABLE`；Flyway 正常启动 | **是**（若不做迁移账号拆分，则无法收敛） |
| **A-6** | 保留期策略文档化（不实现清理） | **P1** | `docs/` 权威文档 | 否 | 业务/法务输入 | 文档明确 L1/L3/L5 保留策略与依据 | 否 |
| **A-7** | `safeParamsJson` 改名/澄清 | **P2** | `MeituanCallbackService` | 否 | 无 | 名称不再暗示「已脱敏」 | 否 |
| **A-8** | 复核 `mappingErrors` 是否含原始值 | **P2** | `MeituanEventMapper` | 否 | 无 | 确认或修复 | 否 |
| **A-9** | 明确「DE 不加密」边界文档化 | **P2** | `docs/` | 否 | 无 | 文档明确当前无加密、DE 阶段接受该风险 | 否 |

**A 类关键路径**：`A-1 → A-2 → A-3`。`A-5` 是唯一有跨模块依赖的项（需同时改 Flyway 配置）。

**A 类的核心判断**：**A-1/A-2/A-3 完成前，不得让真实美团回调进入任何共享环境。** 因为一旦有真实 PII 落库，当前无认证的读取接口即刻成为实际泄露通道。

### B. 使用真实个人信息前必须完成的安全实现

| # | 事项 | 优先级 | 涉及模块 | DB 变更 | 前置依赖 | 验收标准 |
|---|---|---|---|---|---|---|
| **B-1** | L3 `fields` 白名单化（只写 Executor 所需字段） | **P0** | `MeituanEventMapper` | 否 | 确认 Executor 字段依赖稳定 | L3 无 PII 字段 |
| **B-2** | 访问审计落库（`internal_access_audit` 表） | **P1** | 新增迁移 + Repository | 是 | A-2 | 可按 `serviceId`/时间查询审计 |
| **B-3** | L1 自动清理（审计窗口后删 `raw_body`，保留锚点） | **P1** | 新增清理任务 + `retention_eligible_at` 列 | 是 | A-6 策略确定 | 超期记录 `raw_body` 为 NULL，`body_sha256` 保留 |
| **B-4** | L3 自动清理（任务终态 + 重试窗口） | **P1** | 新增清理任务 | 是 | A-6 | 活跃任务不受影响 |
| **B-5** | 服务间 HMAC 签名（防重放） | **P2** | `ServiceAuthenticationFilter` | 否 | A-1 | 重放请求被拒 |
| **B-6** | 重解析工具 + `mapping_version` 列 | **P2** | `MeituanEventMapper`、新增工具 | 是 | A-4 | 可用历史 `raw_body` 重跑并比对 |
| **B-7** | 全链路 HTTPS（含 DB `useSSL=true`） | **P2** | 各服务 `application.yml` | 否 | 证书基础设施 | 抓包不可见明文 |
| **B-8** | DB 最小权限全面落地（七服务） | **P2** | `01-create-databases.sh` | 是（账号） | A-5 模式验证 | 各服务运行账号无 DDL 权限 |

### C. 后续生产化增强

| # | 事项 | 优先级 | 前置依赖 |
|---|---|---|---|
| **C-1** | 数据库静态加密（TDE 或应用侧列加密 + KMS） | P1 | 密钥管理基础设施 |
| **C-2** | mTLS 替代共享令牌 | P1 | 证书管理 |
| **C-3** | 备份加密 + 恢复演练 | P1 | C-1 |
| **C-4** | 审计告警（异常批量读取、非工作时段） | P2 | B-2 |
| **C-5** | 数据主体权利响应（查询/删除某自然人） | P2 | B-3 + PII 索引 |
| **C-6** | 数据集级授权（E5 缺口） | P2 | 独立立项 |
| **C-7** | 统一 IAM 接入（替换 `ServiceAuthenticator`） | P3 | C-2 |

---

## 11. 验收标准

| # | 验收项 | 验证方式 | 期望 | 对应项 |
|---|---|---|---|---|
| AC-1 | 未认证请求不能读取原始报文 | `curl` 无 `X-Service-Token` | `401`，无 body | A-1 |
| AC-2 | 未授权服务不能读取 | 用合法 token 但非 reader 服务 | `404` | A-2 |
| AC-3 | 授权服务能读取 | `worker-runtime` + 正确 token | `200` + `X-Payload-SHA256` 正确 | A-3 |
| AC-4 | 认证服务未配置时拒绝 | 清空所有 token | `503`，非放行 | A-1 |
| AC-5 | 审计记录完整 | 触发 ALLOWED/DENIED/NOT_FOUND | 日志含 `serviceId`/`outcome`/`ingestionRecordId` | A-2 |
| AC-6 | 审计不含 PII | grep 日志 | 无 13 个 PII 字段值、无 token | A-2 |
| AC-7 | 日志/异常不泄露 PII | 触发验签/解析/Ingestion 失败 | 仅错误码 | 现状保持 |
| AC-8 | `form_params_json` 已删除 | `information_schema.columns` | 无该列 | A-4 |
| AC-9 | 应用账号不能删表 | `ingestion_app` 执行 `DROP TABLE`（测试库） | 权限拒绝 | A-5 |
| AC-10 | Flyway 正常迁移 | 空库启动 ingestion | 3 个迁移成功 | A-5 |
| AC-11 | 清理不误删活跃任务 | 构造「超期但任务未终态」记录 | 不删除，审计记 skip 原因 | B-3/B-4 |
| AC-12 | 清理有审计 | 跑一次清理 | 审计含 batch/count/criteria | B-3/B-4 |
| AC-13 | ODS 追溯仍正确 | 由 `input_ref` 反查 → 校验摘要 | 三层摘要关系可验证 | B-3 |
| AC-14 | 九个服务仍可 IDEA 启动 | 逐个启动 | 全部 readiness UP | A-1 |
| AC-15 | L3 无 PII | 查询 `ingestion_record.raw_payload` | 无 13 个 PII 字段 | B-1 |

**AC-6 可执行化**：从样本提取 PII 值作为哨兵字符串（**仅存于测试代码**），在日志与异常中 grep，命中即失败。

---

## 12. 需要业务、法务或运维确认的事项

| # | 事项 | 需谁确认 | 阻塞哪些项 |
|---|---|---|---|
| Q-1 | L1 原始报文审计窗口天数 | 业务 + 法务 | B-3 |
| Q-2 | L3 重试窗口天数（与任务 SLA 对齐） | 运维 | B-4 |
| Q-3 | 备份保留期 | 法务 + 运维 | C-3 |
| Q-4 | 哪些 PII 字段必须保留原值（对账/纠纷需求） | 业务 | B-1 的字段白名单 |
| Q-5 | 是否需支持数据主体删除请求 | 法务 | C-5 |
| Q-6 | `latitude`/`longitude` 的确切语义（收货地/骑手位置/门店） | 业务 + 接入方 | PII 分类最终确认 |
| Q-7 | `wm_poi_address` 是否可能为个体工商户居住地址 | 业务 | PII 分类最终确认 |
| Q-8 | DE 阶段是否接受「明文存储 + 明文传输」的书面风险确认 | 架构 + 安全 | A-9 文档化 |
| Q-9 | 跨地域存储限制 | 法务 | 部署架构 |
| Q-10 | 共享令牌的轮换周期与责任人 | 运维 | A-1 运维流程 |

---

## 13. 最终架构审查结论

### 13.1 总体判断

**当前架构在「证据留存」上设计正确，在「安全治理」上几乎完全缺失。** 二者不对称：留存机制精心设计（原始先于解析、不可覆盖、摘要分层），但围绕它的认证、授权、审计、生命周期控制全部缺失。

### 13.2 核心架构决策（本报告建议）

| # | 决策 | 理由 |
|---|---|---|
| **D1** | 服务间认证采用**共享密钥 + 恒定时间比较 + 空值拒绝**，不引入 IAM | 复用 `IDENTITY_GATEWAY_TOKEN` 已验证的模式；零新基础设施；IDEA 无需改配置 |
| **D2** | 凭证经 `.env.active` 注入，**不 fail-fast** | 保证九个服务可独立启动；未配置时运行时明确 401 |
| **D3** | 原始报文接口**只允许 `worker-runtime`** 读取 | 当前唯一真实调用方；最小暴露面 |
| **D4** | 未授权与不存在统一返回 `404` | 防资源枚举 |
| **D5** | **删除 `form_params_json`** | 与 `raw_body` 完全冗余；无下游读取；纯风险 |
| **D6** | **L3 `fields` 白名单化**（B 类） | Executor 不读 PII；L1 承担全量证据职责 |
| **D7** | **L3 清理条件 = 任务终态 + 重试窗口**，非 PII 期限 | `raw_payload` 是重试与幂等的运行时依赖 |
| **D8** | DB 权限按「运行 / 迁移 / 只读 / 运维 / 测试」五类拆分，**先拆 migrator 再收敛 app** | Flyway 复用 app 账号，不能直接移除 DDL 权限 |
| **D9** | 加密在 DE 阶段**只要求配置项存在并文档化边界**，不要求实际启用 | 本地无证书基础设施；不得把「配置项存在」写成「已加密」 |
| **D10** | 坐标字段**分类治理**：`latitude`/`longitude`（收货地）按 PII，`poiLatitude`/`poiLongitude`（门店）按商业信息 | 二者敏感性不同，不应等同 |

### 13.3 最关键的一条

**在 A-1 / A-2 / A-3 完成前，不得让真实美团回调进入任何共享环境。**

理由：一旦真实 PII 落库，当前**无认证、无审计、明文 HTTP** 的 `/internal/ingestion/records/{id}/raw-payload` 即刻成为实际泄露通道。这不是理论风险 —— 接口可按 UUID 枚举，且无任何访问记录。

### 13.4 状态声明

| 项 | 状态 |
|---|---|
| 本报告的全部方案 | **未实现、未验证** |
| 当前是否存在服务间认证（除 Gateway→Identity） | **FAIL** |
| 当前是否存在原始报文接口鉴权 | **FAIL** |
| 当前是否存在访问审计 | **FAIL** |
| 当前是否存在任何加密 | **FAIL** |
| 当前是否存在数据生命周期管理 | **FAIL** |
| 当前 PII 是否在 ODS 中 | **PASS**（不存在） |
| 当前日志是否泄露 PII | **PASS**（不泄露） |
| 当前原始报文是否完整留存且不可覆盖 | **PASS** |

### 13.5 建议的推进顺序

```
第 1 步（可立即做，无依赖）
  A-7  safeParamsJson 改名
  A-8  复核 mappingErrors
  A-9  文档化「DE 不加密」边界

第 2 步（安全边界核心，必须连续完成）
  A-1  服务间认证契约 + 过滤器
  A-2  原始报文接口鉴权 + 审计日志
  A-3  Worker 携带令牌
  ── 至此方可允许真实回调进入共享环境 ──

第 3 步（数据面收敛）
  A-4  删除 form_params_json
  A-5  拆分 migrator 账号 + 收敛 app 权限
  A-6  保留期策略文档化

第 4 步（B 类，真实 PII 使用前）
  B-1  L3 白名单化
  B-2  审计落库
  B-3  L1 清理
  B-4  L3 清理

第 5 步（生产增强）
  C-1 ~ C-7
```

**第 2 步是唯一的安全闸门。** 在此之前，所有其他优化都不改变「PII 可被匿名读取」这一事实。

---

## 附录 A. 只读操作清单

| 操作 | 目标 |
|---|---|
| `git rev-parse` / `git log` / `git status` | 本地仓库 |
| 文件读取 | `services/identity/**`、`services/ingestion/**`、`services/worker-runtime/**`、`services/gateway/**`、`.run/**`、`deploy/**`、`platform-contracts/**`、VERIFY-09/10 报告、`DE-EXAMPLE-01-plan.md` |
| `SHOW GRANTS`（VERIFY-10 已执行，本次复用结论） | `ingestion_app` |

未执行任何 `INSERT` / `UPDATE` / `DELETE` / `DROP` / `TRUNCATE` / DDL。
未读取或输出任何真实 PII 值。
未修改 VERIFY-09 / VERIFY-10 报告。
未清理任何数据。
未提交或推送 Git。

## 附录 B. 本报告与 VERIFY-10 的差异

| 项 | VERIFY-10 | 本报告 |
|---|---|---|
| 坐标分类 | 13 个字段统一视为 PII | 拆分为：收货地坐标（PII）/ 门店坐标（商业信息） |
| 迁移账号 | 仅指出 `ALL PRIVILEGES` 问题 | 指出 Flyway 复用 app 账号，**不能直接移除 DDL 权限**，须先拆 migrator |
| L3 清理 | 建议「任务终态对齐」 | 明确给出 `retention_eligible_at` 列设计，并说明为何不能按 PII 期限删 |
| IDEA 影响 | 未展开 | 确认 `.run/*.run.xml` 无需修改（envfile 插件） |
| 加密要求 | 列为 FAIL | 明确 DE 阶段只要求「配置项存在 + 边界文档化」，不要求启用 |
| E1–E6 影响 | 未分析 | 确认 A 类不阻塞 E2–E6，但**不解决 E5 授权缺口** |
