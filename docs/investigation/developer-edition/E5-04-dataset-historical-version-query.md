# E5-04：历史数据集版本查询能力最小实现

> 文档类型：**实现与验收记录**（非权威，按需追溯）
> 日期：2026-12-23
> 关联：[E5-02 架构复盘](E5-02-meituan-order-example-architecture-review.md)（P1「历史版本不可查」来源）、[E5-01-03 DWS 实现与验收](E5-01-03-order-dws-minimal-implementation.md)、[E5-03 去重规则订正](E5-03-order-dws-dedup-rule-correction.md)
> 状态：**已实现并完成真实数据库验证**。未修改发布模型、数据库结构与默认查询语义。

---

## 1. 原问题与根因

### 1.1 现象

`dataset_published_pointer` 每个 Dataset 只有一行，只保存**当前**版本。历史版本虽已发布成功，但没有任何查询入口能按版本读取，导致按日数据集（如 `dataset.example.dws-meituan-order-status-daily`）每次发布新版本后，前一天的版本在查询侧彻底不可达。

### 1.2 根因（代码级）

| 环节 | 事实 |
|---|---|
| `PublishedDatasetVersionResolver.resolveInSnapshot` | SQL 以 `dataset_published_pointer` 为驱动表，`LEFT JOIN dataset_version ON v.dataset_version_id = p.current_dataset_version_id`。版本只能来自 Pointer。 |
| `PublishedDatasetVersionController` | 唯一入口 `GET /internal/datasets/{datasetId}/published-version`，无版本参数；Javadoc 明确「不允许调用方指定 Version/Manifest」。 |
| `PlatformManagementPublishedDatasetClient` | 只拼该固定路径，无版本选择能力。 |
| `PublishedDatasetReadResolutionService` / `QueryExecutionService` | 只接受 `datasetId`，链路无版本维度。 |

即：**能力缺失在解析入口的查询驱动源，而不在数据留存**。数据一直在库里，只是没有按版本读取的路径。

---

## 2. 实际数据模型（基于真实库结构核验）

结论先行：**现有数据模型能够安全识别历史已发布版本，无需任何 DDL 变更。**

### 2.1 相关表与关键约束

| 表 | 与历史版本相关的字段 | 说明 |
|---|---|---|
| `dataset_version` | `dataset_version_id`(PK)、`dataset_id`、`dataset_version`、`write_intent_id`、`manifest_id`、`manifest_digest`、`schema_version`、`contract_id`、`contract_version`、`contract_digest`、`content_state` | 每个版本独立持久化，不随 Pointer 推进删除。`content_state ∈ {PREPARED, AVAILABLE, QUARANTINED}`。唯一键 `uq_dataset_version_name(dataset_id, dataset_version)`、`uq_dataset_version_intent(write_intent_id)`。 |
| `dataset_publication` | `publication_id`(PK)、`target_dataset_version_id`、`previous_dataset_version_id`、`expected_pointer_revision`、`status`、`committed_at`、`publication_type` | `status ∈ {PREPARED, COMMITTED, CONFLICTED, FAILED}`；`publication_type ∈ {PUBLISH, ROLLBACK}`。`committed_at` 仅提交时写入。索引 `idx_publication_target(dataset_id, target_dataset_version_id)` 支持按版本反查。 |
| `dataset_output_manifest` | `manifest_id`(PK)、`write_intent_id`、`manifest_digest`、`manifest_schema_version`、`member_count` | 与版本通过 `(write_intent_id, manifest_id)` 复合外键关联。`uq_manifest_intent(write_intent_id)` 保证一个 Intent 至多一个 Manifest。 |
| `dataset_manifest_object` | `manifest_id`、`object_key`、`logical_object_id`、`physical_locator`、`physical_object_version`、`schema_digest`、`content_digest`、`row_count`、`byte_size`、`storage_engine`、`storage_profile_id` | Manifest 成员，历史版本的物理定位证据完整保留。 |
| `dataset_published_pointer` | `dataset_id`(PK)、`current_dataset_version_id`、`current_publication_id`、`pointer_revision` | **单值设计未改动**。 |
| `dataset_read_contract_version` | `(dataset_id, contract_id, contract_version, schema_version)`(PK)、`canonical_content`、`status` | 契约按精确身份登记，`DEPRECATED/RETIRED` 仍可 `resolveExact`，历史版本的契约可解析。 |

### 2.2 逐项确认（任务要求特别确认的四点）

| 待确认事项 | 核验结果 | 证据 |
|---|---|---|
| 历史版本是否仍然存在 | **是** | dev 库 `dataset_version` 共 7 行，全部 `AVAILABLE`；`dataset.example.dwd-meituan-order` 与 `dataset.example.dws-meituan-order-status-daily` 各有 2 个版本。 |
| 历史版本能否关联到原始 Manifest | **是** | `dataset_version.(write_intent_id, manifest_id)` → `dataset_output_manifest`，4 个历史/当前版本均命中且 `member_count = 实际成员数 = 1`，`version.manifest_digest = manifest.manifest_digest`。 |
| 能否区分已成功发布与未发布/失败/准备中 | **是** | 判据：`dataset_version.content_state = 'AVAILABLE'` **且** 存在 `publication_type='PUBLISH' AND status='COMMITTED' AND committed_at IS NOT NULL` 的 Publication。dev 库实测每个版本恰好对应 1 条 COMMITTED PUBLISH（`GROUP BY ... HAVING count <> 1` 返回空集）。 |
| 当前查询是否依赖 Pointer 才能拿到 Manifest | **是（默认路径）** | 默认解析以 Pointer 为驱动表；这是本次要**保留**的行为。 |
| 历史查询能否复用现有 Reader 与执行路径 | **是** | 只需产出结构相同的 `PublishedDatasetSnapshot`，`QueryPlanner` → `PhysicalReaderRegistry` → 各 `Doris*PhysicalReader` 完全复用，未改动任何 Reader。 |

### 2.3 关键推论：`pointerRevision` 如何表达历史版本

`PublishedDatasetSnapshot.pointerRevision` 在历史版本上没有「当前值」可用。采用的表达是：

```
historicalPointerRevision = publication.expected_pointer_revision + 1
```

含义是**该版本首次成为当前版本时的 Pointer Revision**，由 CAS 语义保证（`pointer_revision = pointer_revision + 1` 且要求 `= expected`）。dev 实测与真实推进完全一致：dwd 首个版本 `expected=0 → 1`，第二个版本 `expected=1 → 2`。

这不是数据库里独立存储的列，而是由不可变的 Publication 快照推导。已在文档 §7 列为已知限制。

---

## 3. API 设计

### 3.1 选择：可选参数，而非新端点

三处入口都用**可选参数**扩展，省略参数时请求形态与语义完全不变：

| 入口 | 变更 |
|---|---|
| Platform Management `GET /internal/datasets/{datasetId}/published-version` | 新增可选查询参数 `datasetVersionId` |
| Data Service `POST /internal/datasets/{datasetId}/queries/{queryId}/versions/{queryVersion}/execute` | 请求体新增可选字段 `datasetVersionId` |
| Data Service `GET /internal/datasets/{datasetId}/read-resolution`、`/resolved-read-context` | 新增可选查询参数 `datasetVersionId` |

**为何不新增端点**：既有路径已经表达「解析该 Dataset 的一个已发布版本」，版本维度是其自然参数；新增端点会形成两条需要长期同步的语义。查询执行入口沿用请求体字段而非 query 参数，与该 API 现有风格一致（该端点全部输入都在 body，路径只承载身份）。

### 3.2 错误语义

Platform Management 内部接口：

| 情形 | HTTP | code |
|---|---|---|
| 版本不存在，或不属于该 Dataset | 404 | `DATASET_VERSION_NOT_FOUND` |
| 版本存在但未成功发布（`content_state ≠ AVAILABLE` 或无 COMMITTED PUBLICATION） | 409 | `DATASET_VERSION_NOT_PUBLISHED` |
| 已发布但 Manifest 缺失 / 摘要不一致 / 成员数不符 | 409 | `DATASET_VERSION_MANIFEST_INCONSISTENT` |

Data Service 对外（`/internal/datasets/{datasetId}/queries/...`）：

| 情形 | HTTP | code |
|---|---|---|
| 版本不存在或不属于该 Dataset | 404 | `DATASET_VERSION_NOT_FOUND` |
| 尚未成功发布 | 404 | `DATASET_VERSION_NOT_PUBLISHED` |
| 已发布但 Manifest 不可用 | 404 | `DATASET_VERSION_MANIFEST_UNAVAILABLE` |
| `datasetVersionId` 为空白字符串 | 400 | `INVALID_DATASET_VERSION_ID` |

> 说明：Data Service 侧三类拒绝统一用 404，与同控制器既有 `DATASET_NOT_PUBLISHED → 404` 保持一致；区分靠 `code` 而非状态码。Platform Management 侧用 409 表达「状态不允许」，因为它在控制面语义上确实是状态冲突。

**跨 Dataset 的版本标识不泄露存在性**：`dataset_version` 按 `(dataset_id, dataset_version_id)` 查询，其他 Dataset 的版本与不存在的版本返回同一个 `DATASET_VERSION_NOT_FOUND`。

### 3.3 查询规则实现对照

| 规则 | 实现位置 |
|---|---|
| 不指定 `datasetVersionId`：完全保持 Pointer 行为 | `PublishedDatasetVersionResolver.resolve` 未改动；`PublishedDatasetReadResolutionService.findPublished` 在 `datasetVersionId == null` 时仍调用原有 2 参方法；`QueryExecutionService` 在 `datasetVersionId == null` 时仍调用原有 2 参 `resolveContext` |
| 指定版本：只查该已发布版本 | `resolveVersionInSnapshot` |
| 不存在的版本：明确返回 | `DatasetVersionNotFoundException` → 404 |
| 未发布/失败版本：拒绝 | `content_state` 检查 + COMMITTED PUBLISH 检查 → `DatasetVersionNotPublishedException` |
| 版本不属于请求数据集：拒绝 | SQL 带 `dataset_id = ?` 条件 |
| 缺 Manifest/物理数据：明确失败，不静默回退 | `DatasetVersionManifestException`；数据侧 `MANIFEST_UNAVAILABLE` |
| 不允许绕过权限控制 | 未新增任何认证旁路，详见 §5 |
| 结果能识别实际使用的版本 | `QueryExecutionResult.datasetVersionId` 既有字段回显；客户端与执行服务双重校验「返回版本 = 请求版本」 |

---

## 4. 实现方案

### 4.1 变更清单

**Platform Management**

| 文件 | 变更 |
|---|---|
| `publication/pointer/PublishedDatasetVersionResolver.java` | 新增 `resolveVersion(datasetId, datasetVersionId)`；抽出共用的 `loadMembers(manifestId)`；新增 3 个内部 record（`VersionFacts`、`VersionPublicationFacts`、`ManifestFacts`）与 3 个异常类型。默认 `resolve` 路径逻辑未变。 |
| `publication/pointer/PublishedDatasetVersionController.java` | `resolve` 增加可选 `datasetVersionId`；新增 3 个 `@ExceptionHandler`。 |

**Data Service**

| 文件 | 变更 |
|---|---|
| `publication/PlatformManagementPublishedDatasetClient.java` | 新增 3 参 `findPublished(datasetId, datasetVersionId, deadline)`；解析 409 错误码为 `DatasetVersionRejectedException`；校验返回版本等于请求版本。既有 1/2 参重载保留。 |
| `publication/PublishedDatasetReadResolutionService.java` | 新增 `resolveVersion`、`resolveContext(datasetId, datasetVersionId)`、3 参 `resolveContext`；新增 `DatasetVersionNotQueryableException` 与 `DatasetVersionRejectionReason` 枚举；空白版本前置拒绝。 |
| `publication/PublishedDatasetReadResolutionController.java` | 两个 GET 增加可选 `datasetVersionId`；新增拒绝映射。 |
| `queryexecution/QueryRequestValidator.java` | `QueryRequest` 增加第 6 个分量 `datasetVersionId`；保留 5 参兼容构造器；空白值抛 `INVALID_DATASET_VERSION_ID`。 |
| `queryexecution/QueryExecutionService.java` | 按是否指定版本分流解析入口；新增「解析结果版本必须等于请求版本」校验。 |
| `queryexecution/QueryExecutionController.java` | 三类拒绝映射为可区分的错误码。 |

### 4.2 未改动（明确边界）

- `dataset_published_pointer` 单值设计、`DatasetPublicationService.publish` 提交流程、`DatasetPublicationPreparationService`：**零改动**。
- 所有 `Doris*PhysicalReader`、`QueryPlanner`、`PhysicalReaderRegistry`：**零改动**，历史查询复用同一执行路径。
- **数据库结构零变更**：未新增 migration。
- 未引入 SPI/插件体系；未实现多 Manifest 成员发布；未实现 DWS 多物理行去重；未改美团业务 Executor。

### 4.3 关键实现细节

1. **单一只读快照**：`resolveVersion` 与默认解析共用 `REPEATABLE READ` 只读事务模板，版本、Publication、Manifest、成员在同一快照内读取，避免读到「版本已提交但成员未可见」的中间态。
2. **Manifest 关联不靠 `manifest_id` 单键**：与提交路径一致，使用 `(write_intent_id, manifest_id)` 复合条件，避免跨 Intent 的 Manifest 串用。
3. **双重版本校验**：客户端校验 HTTP 响应版本 == 请求版本；`QueryExecutionService` 再校验一次，防止中间层替换导致串版。
4. **不静默回退**：任何版本级失败都以异常上抛。`DatasetVersionNotQueryableException` 不会被 `orElseThrow` 之外的路径转换为「当前版本」。

---

## 5. 兼容性与权限

### 5.1 兼容性

| 维度 | 结论 |
|---|---|
| 默认查询行为 | **完全不变**。未传 `datasetVersionId` 时，请求 URL、调用链、异常语义与 HEAD 一致。 |
| HTTP 契约 | 新增字段均为**可选**；既有请求体/URL 继续合法。 |
| 既有测试 | `PublishedDatasetReadResolutionServiceTest`、`QueryExecutionServiceTest`、`QueryExecutionControllerTest` 等全部通过，未修改其断言。 |
| 既有 404 语义 | 默认路径 `DATASET_NOT_PUBLISHED` 不变；仅新增版本的专属 code。 |
| Gateway | 无需改动。`Path` 谓词不含查询串，`RewritePath` 保留 query（既有 `GatewayRoutingIntegrationTest` 已断言 query 透传）；查询执行入口用 POST body。 |

### 5.2 权限与租户

- 未新增任何认证/授权旁路。`datasetVersionId` 只影响**同一 Dataset 内选哪个版本**，不能跨 Dataset：解析 SQL 强制 `dataset_id = ?`，且 Data Service 侧再次校验 `snapshot.datasetId()`。
- 对外入口仍在 Gateway 的 `/api/**` 认证过滤器之后（`CallerAuthenticationFilter`），内部 `/internal/**` 不被 Gateway 路由。
- **如实说明**：当前代码库**不存在 Dataset 级细粒度授权**（Data Service 与 Platform Management 均未读取 `X-Caller-Id` 做授权判定）。因此「不允许通过指定版本绕过权限控制」在当前基线上是**平凡成立**——原本就没有版本级或 Dataset 级授权可被绕过。这不代表已具备 Dataset 级授权能力，见 §7。

---

## 6. 测试证据

### 6.1 实际执行的测试

**真实 MySQL 集成测试**（`platform_management_test_db`，真实 Preparation + Publication 提交路径，未伪造 COMMITTED 状态）
`PublishedDatasetVersionResolverHistoricalVersionIntegrationTest` — **7/7 通过**

| 用例 | 覆盖要求 |
|---|---|
| `shouldKeepDefaultPointerResolutionUnchangedAfterSecondPublication` | ① 默认查询仍读当前 Pointer |
| `shouldResolveCurrentVersionIdenticallyThroughExplicitVersionQuery` | ② 显式指定当前版本与默认结果一致（`isEqualTo` 整体相等） |
| `shouldResolveHistoricalVersionAfterANewerVersionWasPublished` | ③④ 发布新版本后旧版本仍可查；`pointerRevision` 保留为 1；成员 locator 为旧版本自身 |
| `shouldRejectUnknownDatasetVersion` | ⑤ 不存在版本被拒 |
| `shouldRejectVersionOwnedByAnotherDataset` | ⑦ 其他数据集版本被拒（同 `DatasetVersionNotFoundException`） |
| `shouldRejectPreparedButUnpublishedVersion` | ⑥ 未发布（PREPARED）版本被拒 |
| `shouldRejectPublishedVersionWhoseManifestMembersAreMissing` | ⑧ 删除 Manifest 成员后明确失败，且默认查询仍返回当前版本（证明未回退） |

**Data Service 单元/HTTP 测试**

| 测试类 | 结果 | 覆盖 |
|---|---|---|
| `PublishedDatasetVersionScopedReadResolutionTest` | **11/11** | 默认请求形态不变；显式版本作为 query 参数；404→空；409→拒绝；响应版本不符→异常；历史版本走自身 Contract Identity；未知/未发布/缺 Manifest 三态区分；空白版本前置拒绝 |
| `QueryExecutionServiceVersionSelectionTest` | **4/4** | 未指定版本走原入口；指定版本走版本入口；计划与结果携带实际版本；不可查询版本不触达 Reader |
| `QueryExecutionControllerVersionSelectionTest` | **6/6** | body 中 `datasetVersionId` 透传与回显；缺省保持默认；三种拒绝码；空白版本 400 |

**回归测试**

| 范围 | 结果 |
|---|---|
| `services/data-service` 全量 | **BUILD SUCCESS**（含 `QueryExecutionServiceTest` 20/20、`QueryPlannerTest` 9/9、`QueryRequestValidatorTest` 10/10、`PublishedDatasetReadResolutionServiceTest`、`QueryExecutionControllerTest` 5/5、HTTP 集成测试） |
| `services/platform-management` 全量 | 269 tests，**1 failure 为既有失败**（见 §6.3），其余全绿 |

### 6.2 真实 dev 数据库验证（只读）

对 `192.168.1.50/platform_management_db` 执行只读解析（临时验证类，验证后已删除，未提交）：

```
[DEV] default current dwd:    version=version-f7fb2377... pub=publication-f7fb2377... rev=2
                              locator=doris://data_platform_poc/dwd_meituan_order/ddfa568a.../049a1bb5.../1/1
[DEV] explicit historical dwd: version=version-615c9177... pub=publication-615c9177... rev=1
                              locator=doris://data_platform_poc/dwd_meituan_order/1fa16401.../05731728.../1/1
[DEV] dws current=version-3fa82a51...  historical=version-c52cdcda...  hist_rev=1
```

同时确认历史版本的**物理数据仍然存在且与当前版本不同**（Doris 只读）：

| 数据集 | 历史版本物理行 | 当前版本物理行 |
|---|---|---|
| `dwd_meituan_order` | `order_id=E2E02D-FC372791BD4C`, `UNVERIFIED` | `order_id=E3C-3D8B3C6852ED`, `ACCEPTED` |
| `dws_meituan_order_status_daily` | `stat_date=2026-12-24`, `dwd_row_count=1` | `stat_date=2026-12-23`, `dwd_row_count=7` |

即「历史版本查询」返回的是**真正不同的历史数据**，而非当前数据的副本。未修改任何 dev 数据。

### 6.3 既有失败（与本任务无关）

`DorisDataSourceConfigurationTest.profilesKeepDorisDisabledAndOnlyLocalHasTheAlienwareAddress` 失败。已用 `git stash` 暂存本次全部改动、在**未修改的 HEAD `5750088`** 上复跑，同样失败 → **确认为既有失败，非本次引入**。未修复（超出本任务边界）。

---

## 7. 未验证事项与已知限制

### 7.1 未验证

1. **未执行真实 HTTP 端到端**：未启动九服务、未通过 Gateway 实际发起带 `datasetVersionId` 的查询请求。真实数据库验证覆盖到控制面解析层（含物理 locator 存在性人工核对），未覆盖「Data Service 进程 → Platform Management 进程 → Doris」的完整网络链路。
2. **未执行 Doris 集成测试**：`DorisPhysicalReaderV2IntegrationTest`、`DorisOdsPaymentPhysicalReaderIntegrationTest` 在本次运行中被 skip（依赖真实 Doris 的测试默认关闭），与本次改动无关。
3. **未验证并发**：未测试「历史版本查询」与「同时发布新版本」的并发竞争。设计上依赖 `REPEATABLE READ` 只读快照，但未实测。
4. **未验证 `ROLLBACK` 类型 Publication**：schema 允许 `publication_type='ROLLBACK'`，但代码中**尚无任何 ROLLBACK 写入路径**。历史解析只接受 `PUBLISH`，因此若未来实现回滚，需重新评估该判定。
5. **未验证 `QUARANTINED` 版本**：`content_state` 存在该取值但当前无写入路径，解析会以 `DATASET_VERSION_NOT_PUBLISHED` 拒绝。

### 7.2 已知限制

1. **`pointerRevision` 为推导值**：历史版本的 `pointerRevision = expected_pointer_revision + 1`，不是独立存储列。它表示「该版本成为当前版本时的 Revision」，与当前 Pointer Revision 无关。若未来出现「同一版本被重复发布」或回滚，该推导需要复核。
2. **同版本多条 COMMITTED Publication 时取 `committed_at` 最新者**：SQL 以 `ORDER BY committed_at DESC, publication_id LIMIT 1` 兜底。当前 schema 无约束保证唯一，dev 实测为 1:1。这是防御性写法，不代表已支持重复发布。
3. **未实现 Dataset 级授权**：见 §5.2。指定版本不会绕过任何授权，因为当前没有该层能力。
4. **Manifest 仍为单成员**：本次未扩展多 Manifest 成员发布，与 E5-03 结论一致。
5. **不实现多物理行去重**：历史版本查询同样只消费该版本 Manifest 的成员，不做跨版本或跨行的「取最新」裁决。

---

## 8. 结论

现有数据模型（`dataset_version` + `dataset_publication` + `dataset_output_manifest`）**已经完整保留**历史已发布版本的版本身份、契约身份、Manifest 与物理定位证据，能够安全区分「已成功发布」与「未发布/失败/准备中」。因此本任务按最小实现完成，**未修改发布模型、未修改数据库结构、未改变默认查询语义**。

历史版本查询复用既有 Reader 与查询执行路径，仅新增一条「按显式版本解析快照」的读取分支。
