# E5-06：Doris Writer / Reader 集成测试补齐

> 文档类型：**验收记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E5-01-03 DWS 实现与验收](E5-01-03-order-dws-minimal-implementation.md)（§7.4 N1 / §8.1 L2 的 Doris IT 缺位来源）、[E5-02 架构复盘](E5-02-meituan-order-example-architecture-review.md)（Reader schema 副本债务）、[业务扩展开发指南](../../development/business-extension-guide.md)（Writer/Reader 扩展路径）
> 状态：**新增 2 个门控集成测试类、16 项测试，全部在真实 Doris 上执行并通过**。未修改任何生产代码、DDL 或数据库数据；未新增数据集或契约。

---

## 1. 执行前核验

| 项 | 任务声明 | 实测值 | 结论 |
|---|---|---|---|
| 分支 | `feature/developer-edition-example` | `feature/developer-edition-example` | 一致 |
| HEAD 完整 SHA | E5-05 提交 `0f16a7af171bb171235c1ec94fa855eaf39f361a` | `0f16a7af171bb171235c1ec94fa855eaf39f361a` | 一致 |
| 本地 vs 远端 | 同步 | `git rev-list --left-right --count HEAD...origin/feature/developer-edition-example` → `0  0` | 完全同步 |
| HEAD 提交标题 | E5-05 | `docs(example): record E5-05 historical dataset version HTTP acceptance` | 一致 |

### 1.1 任务开始前遗留的工作区内容（已原样保留）

`git status` 在任务开始前即为：

```
 M services/platform-management/src/main/java/.../publication/DatasetPublicationController.java
?? deploy/dev/e5-01-03-inject.py
?? deploy/dev/e5-01-03-ods-digest.py
?? deploy/dev/e5-01-03-run-services.sh
?? deploy/dev/e5-01-03-start-services.sh
?? deploy/dev/e5-05-acceptance.py
?? deploy/dev/e5-05-start-services.sh
```

上述 7 项**未被暂存、未被提交、未被修改、未被清理**。任务结束时 `git diff` 对该 Javadoc 文件的输出与任务开始时逐字相同（仅删除 `submit` 方法上的 Javadoc 注释块，替换为空行）。本次提交只包含本任务新增/修改的文件（见 §8）。

---

## 2. 现状核验结论

### 2.1 Writer 与 Reader 的实际实现入口

| 角色 | 类 | 模块 | 固定物理目标 |
|---|---|---|---|
| Writer（通用 Worker 输出） | `workerruntime/execution/output/DorisWorkerOutputWriter` | `services/worker-runtime` | `data_platform_poc.poc_events` |
| Writer（美团 ODS，含可空列） | `workerruntime/execution/output/DorisMeituanOrderWriter` | `services/worker-runtime` | `data_platform_poc.ods_meituan_order` |
| Reader（通用 Worker 输出） | `dataservice/queryexecution/reader/DorisPhysicalReader` | `services/data-service` | `data_platform_poc.poc_events` |
| Reader（美团 ODS） | `dataservice/queryexecution/reader/DorisMeituanOrderPhysicalReader` | `services/data-service` | `data_platform_poc.ods_meituan_order` |

两条链路的共同契约特征（决定了本任务能测什么）：

- 物理身份是 **Claim 四元组** `(task_id, attempt_id, fencing_token, claim_generation)`，即 Doris `UNIQUE KEY`。
- Locator 结构固定为 `doris://data_platform_poc/<table>/<task_id>/<attempt_id>/<fencing_token>/<claim_generation>`。
- 表名、列名、SQL 全部在代码中硬编码；调用方不能传入 SQL 标识符。
- Reader 在返回任何行之前必须核验：`DESC` Schema、`sha256:` 物理对象版本、`contentDigest`、`byteSize`、`rowCount`、Schema Digest。
- 连接配置只认 `platform.doris.*`，且 `DorisJdbcUrls.requirePocDatabase` 把库名硬限制为 `data_platform_poc`。

### 2.2 已有测试覆盖什么

| 类别 | 代表类 | 覆盖内容 |
|---|---|---|
| Mock JDBC 单元测试 | `DorisWorkerOutputWriterTest`（17 项）、`DorisPhysicalReaderTest`（12 项）、`DorisMeituanOrderPhysicalReaderTest`（8 项）、`DorisOdsPaymentPhysicalReaderTest`（9 项） | SQL 绑定、身份校验、字节上限、Locator 解析、错误码、可空列投影 |
| 真实 Doris 门控 IT（`DORIS_IT_ENABLED=true`） | 共 19 个类 | 连通性、写入、读回、并发、插入失败、歧义行、Manifest 注册、物理核验 |

### 2.3 缺少什么（本次要补的最小缺口）

1. **没有 Writer → Reader 的自动化闭环**。既有 IT 分为两类：
   - 只写：`DorisWorkerOutputWriterIntegrationTest` 写入后**用原生 JDBC** 读回，不经过 Reader。
   - 只读：`DorisPhysicalReaderV2IntegrationTest` **只读**，依赖另一个测试类预先写入的固定身份 `dorisadpconfirmv20001`，跨类顺序耦合。
2. **没有「测试自建数据 + 测试自行清理」的隔离范式**。既有 IT 普遍采用「固定身份 + 不清理 + 身份已存在则中止」，多次运行会累积证据行。
3. **`poc_events` 零可空列，契约允许的 NULL 列行为无真实覆盖**。E5-01-03 §7.4 N1 明确指出 DWS 的写入幂等/冲突路径无自动化 IT；同类缺口也存在于「可空列 NULL 往返」。
4. **E5-01-03 §7.4 N1 / §8.1 L2 记录的「Doris 集成测试缺位」** 需要一个可复用的最小自动化范式，而不是继续靠 dev 人工运行。

### 2.4 最小补齐方案（已实施）

在**现有测试体系内**新增两个门控集成测试类，不引入新框架、新基础设施、新抽象层：

- 复用既有门控变量 `DORIS_IT_ENABLED`、既有环境变量 `DORIS_JDBC_URL` / `DORIS_USERNAME` / `DORIS_PASSWORD`。
- 复用既有 `DorisDataSourceConfiguration`（生产用的连接池装配），不新建连接管理。
- 复用既有契约类（`PocReadModel`、`OdsMeituanOrderRow`、`OdsMeituanOrderReadModel`）生成摘要与计划，不写第二套字段定义。
- 唯一的结构性新增：`services/data-service/pom.xml` 增加一个 `test` 作用域的 `worker-runtime-service`（`classes` classifier）依赖，以便在同一测试内调用**真实 Writer**。这沿用了 `services/ingestion/pom.xml` 已有的同类做法，不进入运行时产物。

### 2.5 是否具备安全、隔离的真实 Doris 测试环境

**具备**，实测确认：

| 项 | 实测 |
|---|---|
| 目标实例 | `192.168.1.50:9030`，`SELECT VERSION()` → `5.7.99`，`@@version_comment` → `doris-4.0.7-rc02-35854e7e92a` |
| 目标库 | `data_platform_poc`（与 `DorisJdbcUrls.POC_DATABASE` 一致） |
| 账号权限 | `root`@`%`，`Node_priv,Admin_priv`，空密码（dev 既定风险，见 `idea-local-startup-guide.md` §dev） |
| 表 | `poc_events`、`ods_meituan_order`、`ods_order_poc`、`ods_payment_poc`、`dwd_meituan_order`、`dim_meituan_order_status`、`dws_meituan_order_status_daily` |
| 隔离手段 | 每次运行生成新 `task_id`（`e506<用途><16位随机>`），只读写该身份的行；结束按该 `task_id` 精确 `DELETE`；不建表、不改表、不执行 DDL |
| 共享数据保护 | 不触碰其它 `task_id` 的行；不按前缀/时间/表全量删除；断言「身份事先不存在」后才写入 |

**隔离边界说明（重要）**：本仓库的 Doris 只有 `data_platform_poc` 一个库，生产校验器把库名硬编码为该值。因此「隔离」不是靠独立测试库，而是靠**行级身份隔离 + 运行后自清理**。这一点与「独立测试库」有本质差别，已在 §7 已知限制中标注。

### 2.6 E5-01-03 中 Doris 自动化 IT 未完成的具体原因（复核结论）

E5-01-03 §7.4 N1 原文归因为「本次未新增门控测试类」，本次复核确认这**不是技术阻塞**，而是当时的范围取舍：

- 门控基础设施（`DORIS_IT_ENABLED`、`DorisIntegrationTestTarget`、`DorisDataSourceConfiguration`）在 E5-01-03 之前就已存在。
- DWS 的表、Writer、Reader 均已就绪，具备写 IT 的全部条件。
- 真正的技术约束只有一条：**DWS 的 Writer 与 Reader 分属两个 Maven 模块**，跨模块调用真实 Writer 需要额外测试依赖。E5-01-03 未引入该依赖，故用 dev 人工运行替代。
- 本次通过 `classes` classifier 的 `test` 依赖解决了该约束（沿用 `ingestion` 先例）。

---

## 3. 新增测试清单

### 3.1 `DorisWriterReaderRoundTripIntegrationTest`（9 项）

路径：`services/data-service/src/test/java/com/mtx/dataplatform/dataservice/queryexecution/reader/`
被测：`DorisWorkerOutputWriter`（真实写）→ `DorisPhysicalReader`（真实读）→ `poc_events`

| # | 测试方法 | 验证点 | 关键断言 |
|---|---|---|---|
| 1 | `writesOneRowAndReadsItBackThroughTheGovernedReader` | 正常写入并读取 | Writer 读回原文一致；Reader `totalRows=1`，投影 `field.order-id=E5-06-RT-001` |
| 2 | `readsEveryRowOfOneMultiRowPhysicalObject` | 多行数据 | `totalRows=3`，三行按内容顺序全部返回，不丢不重 |
| 3 | `mapsEachProjectedFieldToItsOwnColumnWithoutShiftingOrDropping` | 字段映射 | 4 个异构字段（String/int/boolean/中文）逐字段匹配；投影键顺序 = 计划顺序 |
| 4 | `rejectsANullBusinessKeyInsideTheRealPhysicalRow` | NULL 契约 | 真实行内 `order_id:null` → `WORKER_OUTPUT_ORDER_ID_NULL`，不当 0 行 |
| 5 | `returnsZeroRowsForAnEmptyRowsArrayInsteadOfFailingOrInventingRows` | 空结果 | `{"rows":[]}` → `totalRows=0`、`rows` 为空、不失败 |
| 6 | `rejectsAMissingPhysicalRowWithAnExplicitErrorInsteadOfAnEmptyResult` | 空结果（缺失行） | 未写入的身份 → `DORIS_OBJECT_NOT_FOUND`，不返回空结果 |
| 7 | `locatesExactlyTheWrittenRowAndNotAnotherClaimOfTheSameTask` | 物理定位 | locator 结构逐字匹配；`fencing_token+1` 的同 task 身份 → `DORIS_OBJECT_NOT_FOUND` |
| 8 | `rejectsManifestEvidenceThatDoesNotMatchTheRealRow` | 异常处理（证据漂移） | 错误摘要 → `DORIS_PHYSICAL_OBJECT_VERSION_MISMATCH`；错误行数 → `WORKER_OUTPUT_ROW_COUNT_MISMATCH` |
| 9 | `reportsAConnectionFailureInsteadOfFakingASuccessfulRead` | 异常处理（连接失败） | 指向 `127.0.0.1:1` → `IllegalStateException: DORIS_QUERY_FAILED`，不伪造成功 |

### 3.2 `DorisOdsMeituanOrderWriterReaderRoundTripIntegrationTest`（7 项）

路径同上。被测：`DorisMeituanOrderWriter`（真实写）→ `DorisMeituanOrderPhysicalReader`（真实读）→ `ods_meituan_order`

| # | 测试方法 | 验证点 | 关键断言 |
|---|---|---|---|
| 1 | `writesOneRowAndReadsItBackThroughTheGovernedReader` | 正常写入并读取 | Writer 读回 26 列整行 `isEqualTo` 原始行；Reader 投影逐字段相等 |
| 2 | `keepsContractNullableColumnsAsNullInsteadOfZeroOrEmptyString` | NULL 列 | 原生 JDBC 查 6 个可空列 `containsOnlyNulls()`；Reader 投影 6 列全为 `null` |
| 3 | `distinguishesNullFromZeroOnTheSameNullableColumn` | NULL vs 0 | 同一列：NULL 行 → `null`；0 行 → `0L`；元列 `17.25` vs `0.00` |
| 4 | `mapsDecimalAndIntegerColumnsToTheirDeclaredTypesWithoutShifting` | 类型映射 | `DECIMAL(18,2)`→`BigDecimal`、`INT`→`Integer`、`BIGINT`→`Long`；13 个投影键顺序一致 |
| 5 | `locatesExactlyTheWrittenRowByFullClaimIdentity` | 物理定位 | locator 逐字匹配；`fencing_token+1` → `DORIS_ODS_MEITUAN_ORDER_NOT_FOUND` |
| 6 | `rejectsManifestEvidenceThatDoesNotMatchTheRealRow` | 异常处理 | 篡改摘要 → `DORIS_ODS_MEITUAN_ORDER_CONTENT_DIGEST_MISMATCH` |
| 7 | `rejectsAMissingPhysicalRowWithAnExplicitError` | 空结果（缺失行） | 未写入 → `DORIS_ODS_MEITUAN_ORDER_NOT_FOUND` |

### 3.3 为什么是两个类而不是一个

`poc_events` 是**零可空列**的表（`output_content TEXT NOT NULL`），无法表达「契约允许的 NULL 列」。若只用它，§5.4「NULL 值」只能覆盖「业务键为 null 时拒绝」，无法覆盖「可空列 NULL 往返后仍是 NULL」。第二个类用 `ods_meituan_order`（6 个可空列）补齐该点，并顺带覆盖 `DECIMAL` / `INT` / `BIGINT` 类型映射与 `DESC` Schema 核验路径。

### 3.4 未新增的测试（有意不做）

| 未做项 | 原因 |
|---|---|
| DWS Writer 的「同 Claim 重试幂等」与「不同内容 → `OutputConflictException`」 | 该幂等/冲突逻辑位于 `DorisWorkerOutputWriterAdapter` + MySQL `worker_output_registration`，不是 Doris Writer 本身的能力。测试它需要真实 MySQL 注册表，属另一个环境依赖，超出「Doris Writer/Reader」范围。E5-01-03 §7.4 N1 的原始缺口因此**部分保留**（见 §7）。 |
| 并发写入同一身份 | 已有 `DorisWorkerOutputWriterAdapterConcurrencyIntegrationTest` 覆盖，不重复。 |
| `ods_order_poc` / `ods_payment_poc` / DWD / DIM / DWS 的读写闭环 | 结构与已覆盖的两个完全同构（E5-02 已指出这是第 6 次复制）。按「不为了凑测试数量」原则，先覆盖两种代表性形态（零可空列 + 多可空列），不复制到全部 7 张表。 |
| Doris 表结构变更检测 | 属 DDL 治理，不是 Writer/Reader 能力。 |

---

## 4. 测试使用的 Doris 环境及隔离方式

### 4.1 环境

```bash
DORIS_IT_ENABLED=true
DORIS_JDBC_URL=jdbc:mysql://192.168.1.50:9030/data_platform_poc
DORIS_USERNAME=root
DORIS_PASSWORD=
```

- 未设置 `DORIS_IT_ENABLED=true` 时，两个类**整类跳过**（实测 16 项全部 `Skipped`，不创建任何连接）。
- 类静态初始化块按「门控 → 必填项 → 库名」顺序校验，任何一项不满足都在**建立连接之前**抛错中止，与既有门控测试一致。

### 4.2 隔离方式

| 维度 | 做法 |
|---|---|
| 库 | 强制 `data_platform_poc`（与生产校验器同规则），连其它库直接中止 |
| 表 | 固定单表，不建表、不改表、不执行任何 DDL |
| 行 | 每次运行生成 `e506<用途><16位随机>` 作为 `task_id`；`attempt_id` 含用途标识 |
| 写入前 | 断言 `SELECT COUNT(*) WHERE task_id = ?` 为 0，绝不复用历史身份 |
| 读取范围 | 只读自己写入的那一个 Claim 四元组 |
| 清理 | `finally` 块内 `DELETE ... WHERE task_id = ?`，随后断言残留为 0 |
| 共享数据 | 不按前缀/时间/全表删除；不触碰其它 `task_id` 的行 |

### 4.3 清理有效性实测

```
运行前 poc_events 总行数 = 0（已清空我自己此前探测写入的行）
运行后 poc_events 总行数 = 0，e506 前缀残留 = 0
运行前 ods_meituan_order 总行数 = 9
运行后 ods_meituan_order 总行数 = 9，e506 前缀残留 = 0
```

即：新增测试**未在共享 Dev 库留下任何行**，也未改变既有 9 行的 `ods_meituan_order` 数据。

---

## 5. 实际执行命令与完整测试结果

### 5.1 新增测试（真实 Doris）

```bash
./mvnw -o -pl services/data-service test \
  -Dtest='DorisWriterReaderRoundTripIntegrationTest,DorisOdsMeituanOrderWriterReaderRoundTripIntegrationTest' \
  -Dsurefire.failIfNoSpecifiedTests=false
```

结果：

```
[INFO] Tests run: 7, Failures: 0, Errors: 0, Skipped: 0 -- in ...DorisOdsMeituanOrderWriterReaderRoundTripIntegrationTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0 -- in ...DorisWriterReaderRoundTripIntegrationTest
[INFO] Tests run: 16, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

### 5.2 门控关闭时的跳过行为

```bash
./mvnw -o -pl services/data-service test \
  -Dtest='DorisWriterReaderRoundTripIntegrationTest,DorisOdsMeituanOrderWriterReaderRoundTripIntegrationTest' \
  -Dsurefire.failIfNoSpecifiedTests=false
```

结果：

```
[WARNING] Tests run: 7, ... Skipped: 7  -- in ...DorisOdsMeituanOrderWriterReaderRoundTripIntegrationTest
[WARNING] Tests run: 9, ... Skipped: 9  -- in ...DorisWriterReaderRoundTripIntegrationTest
[WARNING] Tests run: 16, Failures: 0, Errors: 0, Skipped: 16
[INFO] BUILD SUCCESS
```

### 5.3 data-service 单元/Mock 测试回归

```bash
./mvnw -o -pl services/data-service test -Dtest='!*IntegrationTest' -Dsurefire.failIfNoSpecifiedTests=false
```

结果：`Tests run: 224, Failures: 0, Errors: 11`。

**这 11 个 Error 是既有环境阻塞，不是本次引入**，已用「撤回 pom 改动后重跑」的方式证明：

- 失败类：`ApplicationContextTest`、`QueryDefinitionRegistryRepositoryTest`。
- 根因：`Unable to obtain connection from database: Access denied for user 'data_service_test_app'@'172.18.0.1'`（Spring 上下文启动阶段 Flyway 迁移失败）。
- 撤回 `services/data-service/pom.xml` 的改动后重跑这两个类，**报错完全相同**，说明与本任务无关。
- 该阻塞在 E4-01 §6.2 已记录为「基线已知的依赖本地 MySQL 的环境类失败」。

### 5.4 既有 Doris IT 现状（如实记录）

```bash
DORIS_IT_ENABLED=true ... ./mvnw -o -pl services/worker-runtime test \
  -Dtest='DorisConnectionIntegrationTest,DorisWorkerOutputWriterIntegrationTest,DorisMeituanOrderWriterAdapterIntegrationTest'
```

| 测试类 | 结果 |
|---|---|
| `DorisConnectionIntegrationTest` | **PASS**（1/1） |
| `DorisWorkerOutputWriterIntegrationTest` | **PASS**（1/1） |
| `DorisMeituanOrderWriterAdapterIntegrationTest` | **FAIL**（1/1，`Failed to load ApplicationContext`，根因同为 MySQL 测试库凭据缺失） |

**结论**：该失败是既有环境阻塞（需要 `worker_runtime_test_db` 与 `worker_runtime_app` 凭据），与本次改动无关；本次未尝试修复，也未用 Mock 替代。

---

## 6. 关键测试数据及预期结果

### 6.1 `poc_events`（零可空列）

| 用例 | 写入内容 | 预期读取结果 |
|---|---|---|
| 正常 | `{"rows":[{"order_id":"E5-06-RT-001"}]}` | 1 行，`field.order-id=E5-06-RT-001` |
| 多行 | 3 个 `order_id`（MR-001/002/003） | 3 行，顺序一致 |
| 字段映射 | `order_id`(String)、`amount_cent`(int 1725)、`paid`(boolean true)、`note`(中文) | 四字段类型与值逐项相等，键顺序不变 |
| NULL 业务键 | `{"rows":[{"order_id":null}]}` | 抛 `WORKER_OUTPUT_ORDER_ID_NULL` |
| 空结果 | `{"rows":[]}` | `totalRows=0`，不抛错 |
| 缺失行 | 不写入，直接读 | 抛 `DORIS_OBJECT_NOT_FOUND` |
| 物理定位 | 写 `(task, attempt, 61, 1)` | 用 `(task, attempt, 62, 1)` 读 → `DORIS_OBJECT_NOT_FOUND` |
| 证据漂移 | 真实内容 + 声明摘要 `0`×64 | 抛 `DORIS_PHYSICAL_OBJECT_VERSION_MISMATCH` |
| 证据漂移 | 真实内容（1 行）+ 声明 `rowCount=2` | 抛 `WORKER_OUTPUT_ROW_COUNT_MISMATCH` |
| 连接失败 | 不涉及数据；`jdbc:mysql://127.0.0.1:1/...` | 抛 `IllegalStateException: DORIS_QUERY_FAILED` |

### 6.2 `ods_meituan_order`（6 个可空列）

| 用例 | 关键数据 | 预期读取结果 |
|---|---|---|
| 正常 | 26 列全有值，`total_amount_yuan=123.45` | Writer 读回整行 `isEqualTo` 原始行；Reader 投影逐字段相等 |
| NULL 列 | `poi_name`/4 个 `*_cent`/`source_updated_at` 均为 `null` | 原生 JDBC `containsOnlyNulls()`；Reader 投影 6 列全 `null` |
| NULL vs 0 | NULL 行 `online_payment_cent=null`；0 行 `=0` | 分别为 `null` 与 `0L`；元列 `17.25` vs `0.00` |
| 类型映射 | `123.45`(DECIMAL)、`5`(INT)、`12345`(BIGINT)、`"4"`(VARCHAR) | `BigDecimal("123.45")`、`5`、`12345L`、`"4"` |
| 物理定位 | 写 `(task, attempt, 62, 1)` | 用 `fencing_token=63` 读 → `DORIS_ODS_MEITUAN_ORDER_NOT_FOUND` |
| 证据漂移 | 真实内容 + 声明摘要 `0`×64 | 抛 `DORIS_ODS_MEITUAN_ORDER_CONTENT_DIGEST_MISMATCH` |
| 缺失行 | 不写入 | 抛 `DORIS_ODS_MEITUAN_ORDER_NOT_FOUND` |

---

## 7. 是否修改生产代码、DDL 或数据库

| 项 | 结论 |
|---|---|
| 生产 Java 代码 | **零改动** |
| Doris DDL / 表结构 | **零改动**，未执行任何 DDL |
| Doris 业务数据 | **零修改**：`ods_meituan_order` 运行前后均为 9 行；`poc_events` 运行前后均为 0 行；无 `e506` 残留 |
| MySQL | **零改动** |
| 数据集契约 / Manifest / Version / Publication / Pointer | **零改动** |
| Maven 依赖 | **1 处**：`services/data-service/pom.xml` 增加 `test` 作用域的 `worker-runtime-service`（`classes` classifier），沿用 `ingestion` 既有先例，不进入运行时产物 |
| 新增测试类 | 2 个（16 项） |
| 新增文档 | 本文 |

### 7.1 实施中发现并修正的测试自身缺陷（非生产缺陷）

实施过程中出现 3 次失败，**全部是测试代码自身错误，未修改任何生产逻辑**：

1. `ExceptionInInitializerError: ODS_MEITUAN_ORDER_TASKID_INVALID` —— 静态字段用空 `taskId` 构造契约行，被契约正确拒绝。改为在测试方法内用完整身份构造。
2. `ODS_MEITUAN_ORDER_POI_NAME_INVALID` —— 试图用空串表达「可空文本」的 0 值，但契约规定可空文本只能取 `NULL` 或非空值。改为该行文本列保持 `null`，只让数值列取 0。
3. 投影缺失 `field.source-updated-at` 导致断言找不到条目 —— 补入该投影。

第 2 条是一个**有价值的发现**：它证明契约对「可空文本」的约束比「可空数值」更严格（空串被拒绝），而该约束此前只有 Mock 测试覆盖。

---

## 8. 未执行测试及原因

| # | 项 | 状态 | 原因 |
|---|---|---|---|
| N1 | DWS Writer 的「同 Claim 重试幂等」与「不同内容 → `OutputConflictException`」 | **未执行** | 该逻辑在 `DorisWorkerOutputWriterAdapter` + MySQL `worker_output_registration`，不是 Doris Writer 本身能力；需要真实 MySQL 注册表，本机 `worker_runtime_test_db` 凭据不可用。E5-01-03 §7.4 N1 的这一具体缺口**仍然存在** |
| N2 | `DorisMeituanOrderWriterAdapterIntegrationTest`（既有） | **执行失败** | `Failed to load ApplicationContext`，根因为 MySQL 测试库凭据缺失（`worker_runtime_test_db`）。既有环境阻塞，非本次引入 |
| N3 | `ApplicationContextTest`、`QueryDefinitionRegistryRepositoryTest`（既有） | **执行失败（11 项）** | `Access denied for user 'data_service_test_app'`。已用「撤回 pom 后重跑」证明与本次改动无关 |
| N4 | `ods_order_poc` / `ods_payment_poc` / DWD / DIM / DWS 的读写闭环 | **未执行** | 与已覆盖两表结构同构；按「不凑数量」原则未复制。既有 IT 已分别覆盖其写入与读取（但非闭环） |
| N5 | 全量 `./mvnw test` | **未执行** | 基线存在既有的 MySQL 环境类失败，全量运行无法得到有效信号，且与本任务无关 |
| N6 | 九服务真实 HTTP 端到端 | **未涉及** | 本任务只验证 Writer/Reader 物理层，不涉及 HTTP 链路 |
| N7 | 生产环境 | **未涉及** | 全部为 dev 环境 `data_platform_poc`，不得描述为生产验证 |

---

## 9. 已知限制

1. **隔离靠行级身份，不靠独立测试库。**
   Doris 只有 `data_platform_poc` 一个库，且生产校验器把库名硬编码。若测试中途 JVM 崩溃（`finally` 未执行），会残留 `e506*` 行。当前靠「每次运行新随机后缀」避免冲突，但**不保证零残留**。这是本仓库既有的单库约束，不是本次引入。

2. **共享 Dev 库上存在历史测试行。**
   `ods_meituan_order` 现有 9 行来自既有 IT 的「不清理」范式（如 `dorismeituana52802ca429e49a7`）。本次新增测试不改动它们，但也说明仓库内**两种隔离范式并存**：旧范式「保留证据、不清理」，新范式「自建自清」。未统一，属遗留债务。

3. **`poc_events` 的 NULL 覆盖不完整。**
   该表零可空列，只能验证「业务键为 null 时拒绝」。契约允许的真正 NULL **列**行为由第二个类在 `ods_meituan_order` 上覆盖，不是在同一张表上。

4. **未验证「歧义行」在真实 Doris 上的行为。**
   `poc_events` 是 `UNIQUE KEY` 表，同一四元组物理上不可能有 2 行，因此 `DORIS_RESULT_AMBIGUOUS` 在真实 Doris 上**无法构造**。该分支只有 Mock 测试（`DorisPhysicalReaderTest`）覆盖。这是表模型的必然结果，不是测试疏漏。

5. **未验证 Doris 服务端超时/取消。**
   `QueryExecutionDeadline` 与 `Statement.setQueryTimeout` 的传递有单元测试，但「服务端确实停止执行」未被证明（ADR-0007 已记录该限制）。本任务未扩大范围。

6. **E5-01-03 §7.4 N1 的缺口只被部分闭合。**
   本次补齐了「Writer 写入 → Reader 读取」的自动化闭环与 NULL/空结果/定位/异常覆盖，但 **DWS 的写入幂等与内容冲突路径仍无自动化 IT**（见 §8 N1）。因此**不得**宣称 E5-01-03 §7.4 N1 已完全解决。

7. **`worker-runtime-service` 测试依赖是模块级耦合。**
   `data-service` 的测试现在编译依赖 `worker-runtime` 的 `classes` jar。这是 `ingestion` 已有的同类耦合，但它确实增加了模块间测试耦合度。若未来 `integration-tests` 模块（当前只有 `pom.xml`）承载跨服务 IT，应迁移过去。

---

## 10. 结论

| 维度 | 结论 |
|---|---|
| 单元测试 | 既有 224 项中 213 项通过；11 项因 MySQL 测试库凭据缺失失败（既有环境阻塞，已证明与本次无关） |
| Mock 测试 | 既有 Mock 类全部通过（`DorisWorkerOutputWriterTest` 17、`DorisPhysicalReaderTest` 12、`DorisMeituanOrderPhysicalReaderTest` 8 等） |
| **真实 Doris 集成测试** | **新增 16 项，16/16 通过**（`poc_events` 9 项 + `ods_meituan_order` 7 项），执行于 `192.168.1.50:9030/data_platform_poc` |
| Dev 环境人工核验 | 本任务**未使用**人工查询作为测试证据；仅用人工查询做隔离有效性与残留核验（§4.3） |
| 生产代码 / DDL / 数据 | 零改动 |

**E5-06 的真实 Doris 集成测试已执行并通过**（16/16），但**不是全部通过**：§8 的 N1（DWS 写入幂等/冲突）与 N2/N3（既有 MySQL 依赖测试）仍未覆盖或仍失败。不得将本任务描述为「Doris 测试全部通过」。

---

## 11. 复现步骤

```bash
# 1. 确认目标可达且库正确
mysql -h 192.168.1.50 -P 9030 -u root -e "SELECT VERSION(); SHOW TABLES FROM data_platform_poc;"

# 2. 构建（worker-runtime 的 classes jar 是 data-service 测试依赖）
./mvnw -o -q -pl services/worker-runtime -am -DskipTests install

# 3. 运行新增的真实 Doris 集成测试
DORIS_IT_ENABLED=true \
DORIS_JDBC_URL="jdbc:mysql://192.168.1.50:9030/data_platform_poc" \
DORIS_USERNAME=root \
DORIS_PASSWORD= \
./mvnw -o -pl services/data-service test \
  -Dtest='DorisWriterReaderRoundTripIntegrationTest,DorisOdsMeituanOrderWriterReaderRoundTripIntegrationTest' \
  -Dsurefire.failIfNoSpecifiedTests=false

# 4. 核验无残留
mysql -h 192.168.1.50 -P 9030 -u root -N -B \
  -e "SELECT COUNT(*) FROM data_platform_poc.poc_events WHERE task_id LIKE 'e506%';
      SELECT COUNT(*) FROM data_platform_poc.ods_meituan_order WHERE task_id LIKE 'e506%';"
# 预期两行都是 0
```
