# E2-02-05：美团 ODS Example 收尾

> 文档类型：**执行记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E2-02-01](E2-02-01-meituan-e2e-prerequisites.md)、[E2-02-03](E2-02-03-meituan-ods-output-contract-fix.md)、[E2-02-04](E2-02-04-meituan-ods-e2e-verification.md)
> 目的：固化 E2-02 成果，为 E3 交接

## 1. 本次固化内容

| 文件 | 类型 | 说明 |
|---|---|---|
| `services/worker-runtime/.../execution/executor/MeituanOrderExecutor.java` | 修改 | `item_count` 类型修复（`int` → `String`） |
| `services/worker-runtime/.../execution/WorkerExecutionPollingLoop.java` | 修改 | 诊断日志增强（异常 message + 堆栈） |
| `services/worker-runtime/src/test/.../executor/MeituanOrderOutputContractTest.java` | 新增 | 输出契约测试（4 项） |
| `services/task-control/src/main/resources/application-dev.yml` | 新增 | dev 专属美团路由 |
| `docs/investigation/developer-edition/E2-02-01-*.md` | 新增 | 前置核验记录 |
| `docs/investigation/developer-edition/E2-02-03-*.md` | 新增 | 契约修复记录 |
| `docs/investigation/developer-edition/E2-02-04-*.md` | 新增 | E2E 验证记录 |
| `docs/investigation/developer-edition/E2-02-05-*.md` | 新增 | 本收尾记录 |

---

## 2. E2-02 交付摘要

### 2.1 端到端结果

**PASS** —— 全链路首次在真实 dev 环境贯通：

```
美团回调 → Ingestion → Kafka → Task Control → Worker → Doris ODS
        → Manifest → Validation → Publication → Pointer → Data Service
```

关键 ID 与证据见 [E2-02-04](E2-02-04-meituan-ods-e2e-verification.md)。

### 2.2 修复的缺陷

| 缺陷 | 根因 | 修复 |
|---|---|---|
| `ODS_MEITUAN_ORDER_OUTPUT_ROW_FIELD_REQUIRED:item_count` | `MeituanOrderRow.item_count` 声明为 `int`，序列化为 JSON 数字；`ClaimOutputContentParser` 只接受 `isTextual()` 的值，非文本被判为「字段缺失」 | 改为 `String`，与其余 21 列的类型约定一致 |
| Worker 执行失败无法定位 | `WorkerExecutionPollingLoop` 只记录异常类名，丢弃 message 与堆栈 | 日志改为包含 message + 异常链 |

### 2.3 测试缺口（已部分弥补）

E2-02-02 失败暴露的结构性问题：

- `MeituanOrderExecutorTest` **从不调用** `ClaimOutputContentParser`，只断言 `SUCCEEDED`
- `OdsMeituanOrderOutputTypeWriterTest` 使用**手写 JSON**（`"item_count":"4"`），从未使用 Executor 的真实输出

`MeituanOrderOutputContractTest` 已补上「Executor 真实输出 → 生产解析器」这一环，但**其他 Executor（Order / Payment）仍有同类缺口**，建议在 E3 或后续任务中统一补齐。

---

## 3. 两个配置项的核验与结论

### 3.1 `PLATFORM_POC_BOOTSTRAP_ENABLED`

| 项 | 值 |
|---|---|
| **配置键** | `platform.poc.bootstrap.enabled` |
| **定义位置** | `services/platform-management/src/main/resources/application.yml:21`<br>`services/data-service/src/main/resources/application.yml:23` |
| **默认值** | **`false`**（`${PLATFORM_POC_BOOTSTRAP_ENABLED:false}`） |
| **模板值** | `.env.dev.example:96` = `false`；`.env.local.example:80` = `false` |
| **Compose** | `compose.yaml:116,281` → `${PLATFORM_POC_BOOTSTRAP_ENABLED:-false}` |
| **CI** | `ci.yml:268` = **`true`**（并有断言验证容器实际收到该值） |
| **生效条件** | `@ConditionalOnProperty(prefix="platform.poc.bootstrap", name="enabled", havingValue="true")` 装配 `DatasetReadContractBootstrapConfiguration` |
| **实际作用** | 启动时遍历 `DatasetCatalog` 中全部 `BusinessDatasetDefinition`，对每个 Read Contract 执行 `registerDraft` + `publish` |

**重复启动行为（幂等）**：

| 机制 | 证据 |
|---|---|
| 主表 `INSERT IGNORE` | `DatasetReadContractRegistryService:61` |
| 版本已存在时校验摘要一致 | `verifySameVersion(...)`（`:65-67`） |
| 已 `PUBLISHED` 时跳过发布 | `if (stored == DRAFT) publish()`；`else if (stored != PUBLISHED) skip + warn` |

即：**重复启动不会产生新版本、不会改写已发布版本、不会复活已下线版本**。

**判定**：**属于初始化型配置，不是运行期必需**。

- 首次启动（或新增数据集后）需要设为 `true` 完成登记
- 登记完成后可改回 `false`，不影响已注册契约的读取与发布
- 若保持 `true`，每次启动都执行幂等的 register+publish，代价是启动多几次 DB 查询，无正确性风险

**dev 环境是否需要**：**需要，但仅需一次性执行**。当前 dev 的 `dataset_read_contract` 已包含 `dataset.example.meituan-order`，因此后续常规启动无需再开启。

### 3.2 `PLATFORM_MANIFEST_REGISTRATION_ENABLED`

| 项 | 值 |
|---|---|
| **配置键** | `platform.publication.manifest-registration.enabled` |
| **定义位置** | `services/platform-management/src/main/resources/application.yml:27` |
| **默认值** | **`false`** |
| **模板值** | `.env.dev.example:95` = `false`；`.env.local.example:79` = `false`；`compose/.env.example:18` = `false` |
| **Compose** | `compose.yaml:115` → `${PLATFORM_MANIFEST_REGISTRATION_ENABLED:-false}` |
| **CI** | `ci.yml:267` = **`true`** |
| **生效条件** | `ManifestRegistrationController` 与相关 Verifier/Validator 均标注 `@ConditionalOnProperty(... havingValue="true")` |
| **实际作用** | 装配 Manifest 登记 REST 接口与物理校验器；关闭时 `POST /internal/write-intents/{id}/manifest` 端点不存在 |

**重复启动行为**：该开关只控制 Bean 装配，不产生数据副作用，**天然幂等**。

**判定**：**属于运行期能力开关，不是初始化型配置**。

- 关闭时：Manifest 登记接口不可用，`prepare-publication` 无法推进
- 开启时：接口可用，可重复调用（Manifest 登记本身按 `writeIntentId` 幂等）

**dev 环境是否需要**：**需要** —— 只要 dev 上要执行任何 Publication 链路（包括 E3 及后续），就必须开启。这是**运行期能力**，不是一次性初始化。

### 3.3 结论

| 配置项 | 性质 | dev 是否需要 | 是否固化为所有环境默认 |
|---|---|---|---|
| `PLATFORM_POC_BOOTSTRAP_ENABLED` | **初始化型**（幂等） | **需要，一次性**。当前已执行完毕 | **不固化**。保持默认 `false`；新增数据集时临时开启一次 |
| `PLATFORM_MANIFEST_REGISTRATION_ENABLED` | **运行期能力** | **需要，持续** | **不固化为全局默认**。应由各环境显式开启（与 CI 现有做法一致） |

**未将任一配置固化为所有环境默认开启** —— 两个 `application.yml` 的默认值保持 `false`，模板文件保持 `false`，符合「不得直接固化」的要求。

**dev 环境的操作建议**（本次**未执行**，仅记录）：

- 若希望 dev 常规启动即可执行 Publication，应在 `deploy/environments/.env.dev` 中显式设置 `PLATFORM_MANIFEST_REGISTRATION_ENABLED=true`
- `PLATFORM_POC_BOOTSTRAP_ENABLED` 可保持 `false`（契约已注册完毕）

---

## 4. 数据保全

| 项 | 状态 |
|---|---|
| `ods_meituan_order` 行数 | **2**（VERIFY-08 的 1 行 + E2-02-04 的 1 行） |
| POC 表 | `1 / 0 / 0`（未变） |
| 历史 RUNNING work item | `ac1f38b1`、`3086a049` **未清理**（按任务要求） |
| `dataset_read_contract` | 已含 `dataset.example.meituan-order`（E2-02-04 注册） |

---

## 5. 针对性测试结果

```bash
./mvnw -B -ntp -o -pl services/worker-runtime -am test \
  -Dtest='MeituanOrderOutputContractTest,MeituanOrderExecutorTest,
          OdsMeituanOrderOutputTypeWriterTest,DorisMeituanOrderWriterTest'
```

```
Tests run:  4, Failures: 0, Errors: 0  -- MeituanOrderOutputContractTest
Tests run: 16, Failures: 0, Errors: 0  -- MeituanOrderExecutorTest
Tests run: 10, Failures: 0, Errors: 0  -- OdsMeituanOrderOutputTypeWriterTest
Tests run:  6, Failures: 0, Errors: 0  -- DorisMeituanOrderWriterTest
Tests run: 36, Failures: 0, Errors: 0
BUILD SUCCESS
```

**未重复执行无关的大规模测试。**

---

## 6. 交接给 E3 的注意事项

| # | 事项 |
|---|---|
| H1 | **Executor 输出契约测试缺口**：Order / Payment Executor 仍无「真实输出 → 生产解析器」测试，建议按 `MeituanOrderOutputContractTest` 的模式补齐 |
| H2 | **Publication 前置**：`PLATFORM_MANIFEST_REGISTRATION_ENABLED=true` 是运行期必需，dev 需显式配置 |
| H3 | **数据集契约注册**：新增数据集时需临时开启 `PLATFORM_POC_BOOTSTRAP_ENABLED=true` 完成登记 |
| H4 | **`item_count` 类型约定**：所有 ODS 输出列必须是 JSON 字符串，新增列时需遵守 |
| H5 | **历史僵尸 work item**：`ac1f38b1`、`3086a049` 仍为 RUNNING，若影响 E3 的 Worker 调度需单独清理 |
| H6 | **美团路由**：`meituan-waimai-order` → `MEITUAN_ORDER_OBSERVATION`，位于 `task-control/application-dev.yml` |

---

## 7. 结论

# PASS

| 验收项 | 结果 |
|---|---|
| E2-02-03 修复及测试已提交 | **PASS** |
| E2-02-04 E2E PASS 证据已归档 | **PASS** |
| 两个配置项处理方式有明确结论 | **PASS**（§3.3） |
| 未覆盖/丢失已有验证数据 | **PASS**（Doris 2 行、POC 表未变） |
| 不将配置固化为全局默认 | **PASS**（默认值仍为 `false`） |
| 未清理历史 RUNNING 任务 | **PASS** |
| 未修改数据库结构/业务代码/安全范围 | **PASS** |
