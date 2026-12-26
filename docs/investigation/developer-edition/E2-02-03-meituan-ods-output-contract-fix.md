# E2-02-03：修复美团 ODS 输出契约

> 文档类型：**实施记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：E2-02-02 端到端验证（原文链接 `E2-02-02-meituan-ods-e2e-verification.md` **不存在**，编号跳号；实际验证记录为 [E2-02-04](E2-02-04-meituan-ods-e2e-verification.md)，见 [E5-08 核验 N-2](E5-08-developer-guide-consistency-review.md)）
> 状态：**已修复并验证（单元/契约层）**，未在 dev 环境重跑端到端

## 0. 执行前状态

| 项 | 值 |
|---|---|
| 分支 | `feature/developer-edition-example` |
| HEAD | `c612e30`（未变） |
| 保留的未提交文件 | `application-dev.yml`（新）、`WorkerExecutionPollingLoop.java`（诊断日志） |

---

## 1. 实际根因

### 1.1 不是 ObjectMapper 差异，而是**类型不匹配**

E2-02-02 的假设是「Spring 注入的 ObjectMapper 排除了 null 字段」。**该假设错误。**

用默认 `ObjectMapper` 直接复现，得到**同一条错误**，且只涉及一个字段：

```
java.lang.IllegalArgumentException: ODS_MEITUAN_ORDER_OUTPUT_ROW_FIELD_REQUIRED:item_count
    at ClaimOutputContentParser.parseSingleRowWithNullables(ClaimOutputContentParser.java:158)
```

**4 个 `*_cent` 字段完全正常**（序列化为 JSON `null` 且保留键），问题**只在 `item_count`**。

### 1.2 精确原因

```141:146:platform-contracts/src/main/java/com/mtx/dataplatform/contracts/ClaimOutputContentParser.java
            if (!value.isTextual()) {
                missing.add(column);
                continue;
            }
```

解析器**只接受 JSON 字符串**（`isTextual()`）。而 `MeituanOrderRow` 的 `item_count` 声明为 **`int`**：

- 序列化后是 JSON **数字** `4`
- `isTextual()` 返回 `false`
- 被归入 `missing` 列表
- 最终抛 `OUTPUT_ROW_FIELD_REQUIRED:item_count`

对比：`Long` 类型的 4 个 `*_cent` 字段在值为 `null` 时序列化为 JSON `null`，走 `value.isNull()` 分支，因在 `NULLABLE_COLUMNS` 中被正确接受。

### 1.3 为什么测试没发现

| 测试类 | 为何漏掉 |
|---|---|
| `MeituanOrderExecutorTest`（16 项） | **从不调用解析器**。只断言 Executor 返回 `SUCCEEDED`，未验证输出能否被 `ClaimOutputContentParser` 接受 |
| `OdsMeituanOrderOutputTypeWriterTest`（10 项） | 使用**手写 JSON** `"item_count":"4"`（字符串），从未使用 Executor 的真实输出 |
| `MeituanOrderExecutorTest` 的载荷 | 所有用例都提供 `onlinePayment`/`wmPoiReceiveCent`/`logisticsFee`/`foodShareFeeChargeByPoi` 四个键，**从未覆盖「四个全为 null」** |

即：**Executor 的真实输出从未被解析器验证过**，这是测试覆盖的结构性缺口。

---

## 2. 修复文件

### 2.1 生产代码（1 个）

**`services/worker-runtime/src/main/java/.../execution/executor/MeituanOrderExecutor.java`**

| 变更 | 内容 |
|---|---|
| `MeituanOrderRow.item_count` | `int` → **`String`** |
| 构造调用 | `itemCount` → `Integer.toString(itemCount)` |
| 类注释 | 补充说明「所有列必须是 JSON 字符串」及原因 |

```java
            Long platform_service_fee_cent,
            // 必须是字符串：解析器只接受 textual 值。见类注释。
            String item_count,
```

```java
                    platformServiceFeeCent,
                    // 转成字符串：解析器只接受 textual 值（见 MeituanOrderRow 的类注释）。
                    Integer.toString(itemCount),
                    orderCreatedAt,
```

**未修改**：
- 全局 `ObjectMapper`
- `ClaimOutputContentParser`（校验标准未放宽）
- ODS 表结构
- 字段契约（22 个业务列不变）

### 2.2 测试（1 个新增）

**`services/worker-runtime/src/test/java/.../execution/executor/MeituanOrderOutputContractTest.java`**（4 项）

专门覆盖此前缺失的组合：

| 测试 | 断言 |
|---|---|
| `fourNullableCentFieldsSerializeAsJsonNullAndKeepTheirKeys` | 4 个 `*_cent` 在来源缺失时保留键且为 JSON `null` |
| `itemCountIsPresentAndNumeric` | `item_count` 存在、非 null、**是 JSON 字符串**、值 `"4"` |
| `rowCarriesEveryBusinessColumnInDeclaredOrder` | 行对象恰好包含 22 个业务列，顺序与 `SCHEMA` 一致 |
| `productionParserAcceptsTheOutput` | **生产解析器成功解析 Executor 的真实输出** |

关键：载荷的 `poiReceiveDetail` 刻意**不含任何分值键**，复现 E2-02-02 的失败形态。

---

## 3. 修复前后 JSON 对比

### 修复前（`item_count` 为 `int`）

```json
{
  "output_type": "ODS_MEITUAN_ORDER_V1",
  "rows": [{
    "callback_type": "441",
    "order_id": "9000000000000000001",
    ...
    "online_payment_cent": null,
    "poi_receive_cent": null,
    "logistics_fee_cent": null,
    "platform_service_fee_cent": null,
    "item_count": 4,          ← JSON 数字，isTextual()=false
    ...
  }]
}
```

解析结果：`ODS_MEITUAN_ORDER_OUTPUT_ROW_FIELD_REQUIRED:item_count`

### 修复后（`item_count` 为 `String`）

```json
{
  "output_type": "ODS_MEITUAN_ORDER_V1",
  "rows": [{
    "callback_type": "441",
    "order_id": "9000000000000000001",
    ...
    "online_payment_cent": null,
    "poi_receive_cent": null,
    "logistics_fee_cent": null,
    "platform_service_fee_cent": null,
    "item_count": "4",        ← JSON 字符串，isTextual()=true
    ...
  }]
}
```

解析结果：成功，`item_count` → `"4"` → `OdsMeituanOrderOutputTypeWriter.parseItemCount()` → `4`（int）

### 字段总数与存在性

| 项 | 修复前 | 修复后 |
|---|---|---|
| 顶层键 | 2（`output_type`, `rows`） | 2（不变） |
| 行对象键数 | 22 | 22（不变） |
| `online_payment_cent` | 存在，`null` | 存在，`null` |
| `poi_receive_cent` | 存在，`null` | 存在，`null` |
| `logistics_fee_cent` | 存在，`null` | 存在，`null` |
| `platform_service_fee_cent` | 存在，`null` | 存在，`null` |
| **`item_count`** | **存在，数字 `4`** | **存在，字符串 `"4"`** |

**只有 `item_count` 的类型变化**，其余 21 列完全不变。

---

## 4. 测试执行数量及结果

### 4.1 修复后直接相关测试

```bash
./mvnw -B -ntp -o -pl services/worker-runtime -am test \
  -Dtest='MeituanOrderOutputContractTest,MeituanOrderExecutorTest,OdsMeituanOrderOutputTypeWriterTest'
```

```
Tests run:  4, Failures: 0, Errors: 0  -- MeituanOrderOutputContractTest（新增）
Tests run: 16, Failures: 0, Errors: 0  -- MeituanOrderExecutorTest
Tests run: 10, Failures: 0, Errors: 0  -- OdsMeituanOrderOutputTypeWriterTest
Tests run: 30, Failures: 0, Errors: 0
BUILD SUCCESS
```

**修复前**同一命令的结果：`MeituanOrderOutputContractTest.productionParserAcceptsTheOutput` 报 `ODS_MEITUAN_ORDER_OUTPUT_ROW_FIELD_REQUIRED:item_count`（1 error）。

### 4.2 扩展回归

```bash
./mvnw -B -ntp -o -pl platform-contracts,services/worker-runtime -am test \
  -Dtest='ClaimOutputContentParserTest,OdsMeituanOrderRowTest,OdsMeituanOrderReadModelTest,
          DorisMeituanOrderWriterTest,DorisWorkerOutputWriterAdapterMeituanOrderTest,
          MeituanOrderRegistrationTest,MeituanOrderOutputContractTest,
          MeituanOrderExecutorTest,OdsMeituanOrderOutputTypeWriterTest'
```

| 模块 | 结果 |
|---|---|
| `platform-contracts` | **28 / 28 通过**（含 `ClaimOutputContentParserTest` 7 项） |
| `worker-runtime` | **43 / 43 通过** |
| **合计** | **71 / 71 通过**，BUILD SUCCESS |

`ClaimOutputContentParser` 的 7 项测试**全部通过且未修改** —— 证明解析器的严格校验未被放宽。

---

## 5. 是否具备重新执行 E2-02-02 的条件

### 5.1 结论：**具备（代码层）**

| 前置条件 | 状态 |
|---|---|
| `item_count` 类型缺陷 | **已修复** |
| 生产解析器接受 Executor 输出 | **已由测试证明** |
| 4 个可空字段为 null 时保留键 | **已由测试证明** |
| 22 个业务列顺序正确 | **已由测试证明** |
| `ClaimOutputContentParser` 未放宽 | **已验证** |
| ODS 表结构未变 | **是** |
| `application-dev.yml` 路由保留 | **是** |
| `WorkerExecutionPollingLoop` 诊断日志保留 | **是** |

### 5.2 重跑前的必要步骤

1. **重新构建** `worker-runtime`（当前 jar 仍是修复前版本）
2. 启动 6 个服务（沿用 E2-02-02 的 `/tmp/e2e02/run*.sh` 模式）
3. 发送新的合成回调（**必须用新 `order_id`** —— 旧订单已触发幂等冲突）
4. 观察 Worker 是否 `SUCCEEDED` 且 Doris 新增行

### 5.3 仍未验证的部分

| # | 项 | 说明 |
|---|---|---|
| U1 | dev 环境端到端 | 本次**未启动服务、未发回调**（任务禁止） |
| U2 | Doris 实际写入 | 依赖 U1 |
| U3 | Publication / Pointer / Data Service | 依赖 U1；且据 VERIFY-09 该链路对美团数据集**零真实覆盖** |
| U4 | 真实美团报文 | 全部为合成数据 |

**因此**：本次修复解决了已确认的代码缺陷，但**不等于 E2-02-02 已通过**。端到端仍需重跑。

---

## 6. 附带发现（未修复，记录备查）

| # | 发现 | 影响 |
|---|---|---|
| F1 | `MeituanOrderExecutorTest` 从不调用 `ClaimOutputContentParser` | 测试无法发现「Executor 输出不可解析」这类缺陷。建议后续为每个 Executor 增加「输出→解析器」契约测试 |
| F2 | `OdsMeituanOrderOutputTypeWriterTest` 使用手写 JSON 而非 Executor 真实输出 | 同上 |
| F3 | `OdsMeituanOrderOutputTypeWriter` 用 `new ObjectMapper()`，而 `MeituanOrderExecutor` 注入 Spring 的 `ObjectMapper` | 两侧 mapper 可能不一致。当前无实际影响（解析只读文本值），但属潜在风险 |
| F4 | Spring Boot 4 的 `JacksonAutoConfiguration` 产出 `tools.jackson.databind.json.JsonMapper`（Jackson 3.x），与 `com.fasterxml.jackson.databind.ObjectMapper`（Jackson 2.x）并存 | 项目通过 `spring-boot-jackson2` 兼容层工作。本次未深入 |

---

## 7. 未提交的变更

按任务要求，以下均**未提交**：

```
 M services/worker-runtime/src/main/java/.../execution/WorkerExecutionPollingLoop.java   （E2-02-02 诊断日志）
 M services/worker-runtime/src/main/java/.../execution/executor/MeituanOrderExecutor.java （本次修复）
?? services/task-control/src/main/resources/application-dev.yml                          （E2-02-02 路由）
?? services/worker-runtime/src/test/java/.../executor/MeituanOrderOutputContractTest.java（本次新增测试）
```

**未修改**：数据库结构、全局 ObjectMapper、`ClaimOutputContentParser`、其他服务。
**未执行**：启动服务、发送回调、Git 提交。

---

## 8. 结论

# PASS（限代码修复与单元/契约验证）

| 验收项 | 结果 |
|---|---|
| 检查输出模型 Jackson 注解 | **PASS**（原无注解；问题不在注解而在字段类型） |
| 可空字段使用 `@JsonInclude(ALWAYS)` | **未采用** —— 实测 4 个可空字段本就正确保留键，无需该注解 |
| 不修改全局 ObjectMapper | **PASS** |
| 不在生产代码创建独立 ObjectMapper | **PASS**（未新增） |
| 不放宽 `ClaimOutputContentParser` 校验 | **PASS**（未修改，7 项测试通过） |
| 不改变 ODS 表结构与字段契约 | **PASS**（22 列不变，仅 `item_count` 的 JSON 类型从数字改为字符串） |
| `item_count` 问题解决 | **PASS**（根因定位为类型不匹配，已修复并验证） |
| 测试覆盖四项要求 | **PASS**（30 项 + 71 项回归全部通过） |

**核心判断**：E2-02-02 的失败**不是** ObjectMapper 的 null 处理问题，而是 `item_count` 被声明为 `int`、序列化为 JSON 数字，与解析器「只接受字符串」的约定冲突。修复方式是让该字段与其余 21 列保持一致的类型约定，而非放宽校验。
