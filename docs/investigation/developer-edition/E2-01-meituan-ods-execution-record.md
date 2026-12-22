# E2-01 执行记录：美团专属 ODS 示例

> 文档类型：阶段执行记录（**非权威**，按需追溯）
> 日期：2026-12-22
> 关联权威文档：[业务扩展开发指南](../../development/business-extension-guide.md)（§2、§3.6、§9）、[DE-EXAMPLE-P1 规格](DE-EXAMPLE-P1-specification.md)（§6、§7、§13）
> 维护责任：本记录只描述本次交付的实际状态与证据；规格变更以 P1 规格为准，平台能力变更以开发指南为准。

---

## 1. 执行前核验

| 项 | 期望 | 实际 |
|---|---|---|
| 分支 | `feature/developer-edition-example` | 一致 |
| HEAD | `6692a993fa5c335500e32a0ca58453453396e919` | 一致 |
| 工作区 | 干净 | 干净 |

## 2. 两个必须先决策的阻断点

执行前发现规格与代码存在两处冲突，已停止并取得决策后才实施。

### 2.1 B1「真正的 NULL」在代码中不存在

规格 §13.1 的 `ods_meituan_order` 有 6 个可空列，§13.2 要求
`parseSingleRowWithNullables` / `canonicalBytesNullable` / `nullableColumns()`。实测这三个名字
**只出现在规格文档，代码中 0 处**。既有 `parseSingleRow` 要求每列「存在 + 文本 + 非空白」，
`canonicalBytes` 用 `Objects.requireNonNull` 拒绝 null，因此可空列当时**无法写入**，而哨兵字符串被明令禁止。

**决策**：先实现 B1 的最小能力，再落完整列集。理由：Contract Digest 不可原地升级，
若先落「只含 NOT NULL 列」的契约，后续补可空列必须新建 datasetId，会留下一次性门。

### 2.2 订单族四类回调共用一个 sourceId

平台按 `sourceId` 精确路由到一个 `taskType`。美团 441 / 440 / 855 / 969 共用
`meituan-waimai-order`，但实测只有 441 携带订单事实：

| 回调 | 字段数 | `status` / `payType` / `total` / `ctime` |
|---|---|---|
| 441 订单状态 | 59–60 | 有 |
| 440 配送状态 | 20–21 | **无** |
| 855 出餐考核 | 9 | **无** |
| 969 出餐完成 | 6–7 | **无** |

440 / 855 / 969 必然到达订单 Executor，且即使有完整 NULL 支持也无法满足 `NOT NULL` 的订单必备列。

**决策**：订单 Executor 显式拒绝非 441 回调（稳定错误码
`MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED_<code>`），不补默认值、不静默成功。
与 E1 对 172 变体的既有拒绝方式一致。

## 3. 本次交付范围

- 只交付**订单** ODS。退款族当前没有 Executor，**未**配置路由，**未**建立退款数据集；
  退款事件不得伪装成订单事件。
- 未实现 DWD / DIM / DWS / ADS，未新增服务，未引入插件 / SPI / SDK。
- 未修改美团验签逻辑，未关闭 fail-closed 验签。
- 未修改 `dataset.poc.*` 与 `ods_order_poc` / `ods_payment_poc` 的契约、DDL 与数据。

## 4. 列集与规格的差异（必须知情）

规格 §13.1 按「441 全字段」设计。本次实现与其有两处刻意差异：

| 差异 | 原因 |
|---|---|
| 用 `raw_status` / `raw_pay_type` 保留来源原文，**不**设 `order_status` 标准枚举列 | 规格 §7.3 的 `status=2 → PENDING_ACCEPTANCE` 映射自身标为 `UNVERIFIED`；语义映射属 DWD 职责，ODS 只存来源事实 |
| **不设** `payment_transaction_id` 列 | 美团订单报文无支付交易号（`VERIFIED_SAMPLE`）。设一列恒为 NULL 只是占位，且易被误填 |

其余列与规格一致，含 `*_yuan` / `*_cent` 单位后缀与 6 个可空列。

## 5. 时间列使用 VARCHAR 而非 TIMESTAMP

`order_created_at` / `source_event_at` / `source_updated_at` 声明为 `VARCHAR(32)`，
存 ISO-8601 UTC 文本（如 `2026-12-06T06:43:23Z`）。

原因：Doris `DATETIME` 经 JDBC 往返会按会话时区重新格式化，读回值与写入值可能不同，
导致 Content Digest 核验失败。VARCHAR 存规范化文本是确定的，且摘要可复现。

## 6. 验证结果（真实执行）

### 6.1 单元测试

```bash
./mvnw -B -ntp -o -pl platform-contracts,services/worker-runtime,services/platform-management,services/data-service \
  -am test -Dtest='!*IntegrationTest' -Dsurefire.failIfNoSpecifiedTests=false
```

| 模块 | 结果 | 说明 |
|---|---|---|
| platform-contracts | **159 / 159 通过** | 含新增 `NullableClaimOutputTest`(10)、`OdsMeituanOrderRowTest`(11)、`OdsMeituanOrderReadModelTest`(10) |
| worker-runtime | 1 failure + 5 errors（**全部为基线既有**） | 新增 36 项全部通过；基线同样 1 failure + 5 errors |
| data-service | 0 failures + 11 errors（**全部为基线既有**） | 新增 9 项全部通过；基线同样 0 failures + 11 errors |
| platform-management | 1 failure + 1 error（**全部为基线既有**） | 新增 7 项全部通过 |

**基线对比方法**：在 `git worktree add /tmp/dp-base HEAD`（干净 HEAD）上运行同一命令，
失败测试集合与本轮完全一致。结论：本轮**未引入**测试回归。

基线失败原因（非本轮引入，已在 `business-extension-guide.md` §9 / §11 记录）：

- `*ApplicationContextTest`、`*RepositoryTest` 等需要真实 MySQL，本机凭据不足
  （`Access denied for user 'platform_management_test_app'`）；
- `DorisProfileConfigurationTest` / `DorisDataSourceConfigurationTest` 断言 dev profile 的
  `platform.doris.enabled=false`，而仓库中 `application-dev.yml` 实际为 `${DORIS_ENABLED:true}`；
- `DorisWorkerOutputWriterAdapterConcurrencyTest`、`RunnerConfigurationIsolationTest` 同样需要外部基础设施。

### 6.2 真实 Doris 集成测试

`DorisMeituanOrderWriterAdapterIntegrationTest` 已按既有约定由 `DORIS_IT_ENABLED` 门控。
本次**未执行**：`192.168.0.198:9030` 与 `192.168.1.50:9030` 均不可达（实测端口关闭）。

因此以下环节为 **UNVERIFIED**：

- 真实 Doris 建表与 `DESC` 与 `ClaimOutputSchema` 逐列一致；
- 真实 NULL 写入后读回仍为 NULL（而非 0）；
- Manifest → Validation → Publication → Pointer 的真实推进；
- Data Service 经真实 Pointer 查询返回 JSON `null`。

## 7. 已知遗留

1. `DorisPhysicalOutputVerifier` 现已有三处按表复制（order / payment / meituan-order）。
   按 `ClaimOutputSchema` 驱动的通用核验仍未抽象，重复成本已实际出现。
2. 可空列需要「Schema / DDL / `nullableColumns()`」三处一致，没有编译期强制，只能靠
   `DESC` 核验与测试兜住。
3. 440 / 855 / 969 在订单路由配置启用后会以
   `MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED_*` 失败。这是**刻意的失败关闭**，
   但在运营侧表现为「任务失败」，需在 E6 文档中说明。
4. 订单路由（`task-control.ingestion.routes`）**未**在本轮启用，因为缺少已发布 Pipeline 的 UUID。
   路由启用属于部署配置，不是代码交付物。
