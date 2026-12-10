# Worker Runner 第一批实施详细设计：Work Item Persistence 与 Claim Repository

- **状态**：Draft（实施前设计，待评审）
- **日期**：2026-12-10
- **适用 ADR**：[ADR-0006：Worker Runtime 执行领取与 Runner 生命周期](../decisions/ADR-0006-worker-runtime-execution-claim-and-runner-lifecycle.md)
- **基线分支**：`architecture/data-write-publication-v1`
- **设计基线 Commit**：`908790aa0a5976898f2ed0ff5314dd87549b17ed`
- **范围**：Work Item 持久化、请求登记事务、Claim/Takeover/Heartbeat、Claim Generation fencing、结果与 Outbox 原子提交、第一批集成测试
- **非目标**：真实 Pipeline 引擎、真实订单业务、Doris 写入、调度优先级、执行重试策略、Task Control 远程控制协议

## 1. 设计目标与约束

本设计把 Worker Runtime 当前链路：

`Task Control → Kafka → Inbox → Execution Registration`

扩展为：

`Task Control → Kafka → Inbox + Registration + Work Item → Runner Claim → Executor → Output Staging → Execution Result + Outbox`

首批只实现可恢复的执行工作登记和领取基础设施。Runner 可使用受控模拟 Executor 验证闭环，但不把模拟执行扩展成真实 Pipeline 能力。

必须遵守：

1. Task Control 仍是 Task、Attempt、全局执行权与结果接受的唯一权威；Worker 不访问 Task Control 数据库。
2. Task Control `fencingToken` 原样保存和回传；Worker Claim Generation 是独立的本地单调代次。
3. Registration 是不可变执行授权快照；Work Item 是 Worker 本地可变执行生命周期。
4. Kafka Listener 只做校验、Inbox/Registration/Work Item 持久化和 ACK，不执行 Executor。
5. MySQL 事务只覆盖本地状态；不得在执行期间持有数据库行锁。
6. Runner/Executor 按至少一次调用语义设计，不承诺 exactly-once 物理执行。
7. 所有最终本地状态提交必须通过 Claim Generation + Claim Token 条件校验。
8. 真实 MySQL 集成测试是并发正确性的验收依据，不能用纯 Mockito 替代。

## 2. Work Item 生命周期

### 2.1 状态

| 状态 | 含义 | 可领取性 |
|---|---|---|
| `READY` | 授权登记完成，尚未被 Runner 领取 | 可领取 |
| `CLAIMED` | 当前 Claim 已提交，尚未进入 Executor | 租约过期后可接管 |
| `RUNNING` | 当前 Claim 已开始调用 Executor | 租约过期后可接管 |
| `RESULT_REPORTED` | Worker Result 与 Outbox 已提交，Work Item 已终结 | 不可领取 |

首期不增加 `FAILED`、`CANCELLED`、`PAUSED` 等状态。执行成功或失败均以结果事件的 outcome 表达；Work Item 的 `RESULT_REPORTED` 只表示报告已在 Worker 本地持久化。

### 2.2 合法转换

| 当前状态 | 目标状态 | 触发方 | 必要条件 |
|---|---|---|---|
| 不存在 | `READY` | Registration Service | Inbox、Registration、Work Item 同事务插入 |
| `READY` | `CLAIMED` | Runner Claim Repository | 原子分配新 Generation、Token、Owner 和 Lease |
| `CLAIMED` | `RUNNING` | 当前 Runner | Generation/Token 匹配，租约尚未过期 |
| `CLAIMED` | `CLAIMED` | 新 Runner 接管 | 原 Lease 已过期，接管事务递增 Generation 并替换 Token |
| `RUNNING` | `CLAIMED` | 新 Runner 接管 | 原 Lease 已过期，接管事务递增 Generation 并替换 Token；新 Runner 必须重新进入 RUNNING |
| `RUNNING` | `RESULT_REPORTED` | 当前 Runner | 当前 Claim 校验通过，结果、Outbox、Work Item 同事务提交 |

不允许从 `RESULT_REPORTED` 回退。旧 Generation 不允许通过任何状态转换恢复有效性。接管不创建新的 Task Attempt，也不改变 Task Control 全局状态。

### 2.3 Claim Generation 与 Claim Token

- `claim_generation` 是 Work Item 范围内的单调递增整数，初始为 0；每次首次领取或接管都在事务内递增。
- `claim_token` 是每次领取生成的随机 UUID，用于证明当前调用者持有该次 Claim。
- Generation 用于输出物理命名空间和代际 fencing；Token 用于拒绝同一 Generation 凭证误用、过期调用或伪造持有者。
- 两者都不能替代 Task Control 的 `fencing_token`。
- Runner 进程标识 `runner_id` 用于诊断和持有者识别，不作为唯一 fencing 依据。

## 3. MySQL Work Item 表结构草案

建议新增 Worker Runtime Migration V3，逻辑表名 `worker_execution_work_item`。以下为字段与约束草案，实际 DDL 需在实现前按当前 MySQL 版本、Migration 命名和项目 SQL 风格复核。

```sql
CREATE TABLE worker_execution_work_item (
    work_item_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    registration_id BIGINT UNSIGNED NOT NULL,

    work_status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    available_at DATETIME(6) NOT NULL,

    claim_generation BIGINT UNSIGNED NOT NULL DEFAULT 0,
    claim_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    runner_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    claimed_at DATETIME(6) NULL,
    lease_until DATETIME(6) NULL,
    execution_started_at DATETIME(6) NULL,

    result_event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    result_reported_at DATETIME(6) NULL,

    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,

    PRIMARY KEY (work_item_id),
    UNIQUE KEY uq_worker_work_item_attempt (task_id, attempt_id),
    UNIQUE KEY uq_worker_work_item_registration (registration_id),
    UNIQUE KEY uq_worker_work_item_result_event (result_event_id),
    KEY idx_worker_work_item_ready (work_status, available_at, work_item_id),
    KEY idx_worker_work_item_lease (work_status, lease_until, work_item_id),

    CONSTRAINT chk_worker_work_item_status
        CHECK (work_status IN ('READY', 'CLAIMED', 'RUNNING', 'RESULT_REPORTED')),
    CONSTRAINT fk_worker_work_item_registration
        FOREIGN KEY (registration_id)
        REFERENCES worker_execution_registration (registration_id)
        ON DELETE RESTRICT,
    CONSTRAINT chk_worker_work_item_claim_fields
        CHECK (
            (work_status = 'READY'
                AND claim_generation = 0 AND claim_token IS NULL
                AND runner_id IS NULL AND claimed_at IS NULL AND lease_until IS NULL
                AND execution_started_at IS NULL AND result_event_id IS NULL
                AND result_reported_at IS NULL)
            OR
            (work_status = 'CLAIMED'
                AND claim_generation > 0 AND claim_token IS NOT NULL
                AND runner_id IS NOT NULL AND claimed_at IS NOT NULL
                AND lease_until IS NOT NULL AND execution_started_at IS NULL
                AND result_event_id IS NULL AND result_reported_at IS NULL)
            OR
            (work_status = 'RUNNING'
                AND claim_generation > 0 AND claim_token IS NOT NULL
                AND runner_id IS NOT NULL AND claimed_at IS NOT NULL
                AND lease_until IS NOT NULL AND execution_started_at IS NOT NULL
                AND result_event_id IS NULL AND result_reported_at IS NULL)
            OR
            (work_status = 'RESULT_REPORTED'
                AND claim_generation > 0 AND claim_token IS NULL
                AND runner_id IS NOT NULL AND claimed_at IS NOT NULL
                AND lease_until IS NULL AND execution_started_at IS NOT NULL
                AND result_event_id IS NOT NULL AND result_reported_at IS NOT NULL)
        )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
```

### 3.1 DDL 说明与待验证项

- `(task_id, attempt_id)` 唯一约束保证一个授权 Attempt 最多一个 Work Item。
- `registration_id` 唯一约束保证一个 Registration 不会被重复挂接到多个 Work Item。
- 建议建立 `registration_id → worker_execution_registration.registration_id` 外键并使用 `ON DELETE RESTRICT`：两表属于同一 Worker Runtime 数据库，Registration 是执行授权快照，不应在 Work Item 存续期间被删除。Repository 仍须校验 Registration 的 task_id/attempt_id 与 Work Item 一致，因为单列外键不能约束这组业务身份。
- `result_event_id` 唯一约束用于避免一个结果事件被多个 Work Item 绑定。MySQL 唯一索引允许多个 NULL。
- `available_at` 首期登记时写 DB UTC 当前时间；不实现未来调度或退避，只保留可扩展字段。
- `CLAIMED/RUNNING` 必须有完整 Claim 字段；`READY` 不得残留 Claim 字段。接管时直接替换 Claim 凭证，不先清空为 READY。
- 明确建议：`RESULT_REPORTED` 清空 `claim_token` 与 `lease_until`，因为 Token 是短期持有凭证，不应作为长期审计字段；保留 `claim_generation`、`runner_id`、`claimed_at`、`execution_started_at`、`result_event_id` 和 `result_reported_at` 作为执行审计信息。DDL CHECK 应明确表达四种状态的字段组合。
- 表结构不加入执行次数、重试次数、失败退避、取消状态、优先级或资源配额；这些不是首批决策。

## 4. Kafka 请求登记事务

### 4.1 首次合法事件

`ExecutionRequestRegistrationService.register(...)` 应在现有 `@Transactional` 事务内增加 Work Item 创建：

1. 计算原始消息 SHA-256。
2. 查询 eventId 是否已登记。
3. 若 eventId 已存在且原始摘要相同：必须确认对应 Registration 与 Work Item 均存在，且 task_id/attempt_id/event_id 关联一致后才返回 DUPLICATE；若任一缺失或关联不一致，抛出本地数据完整性异常，不得 ACK 成功掩盖不变量破坏。
4. 若 eventId 已存在但摘要不同：写 Quarantine，不创建 Work Item。
5. 查询 `(task_id, attempt_id)` 是否已被其他 event 授权。
6. 若 Attempt 已绑定其他 event：写 Quarantine，不创建 Work Item。
7. 序列化不可变执行上下文快照。
8. 插入 Inbox。
9. 插入 Registration 并取得 registration_id。
10. 插入 `READY` Work Item，Generation=0，Claim 字段为空，`available_at=UTC_TIMESTAMP(6)`。
11. 提交事务后 Listener 才 ACK。

> 注：本列表中的插入顺序为 Inbox → Registration → Work Item；三者始终属于同一个数据库事务。


Inbox、Registration、Work Item 必须同事务提交。任一插入失败，全部回滚。确定性契约冲突仍沿用现有 Quarantine 语义；数据库临时故障不得 ACK。

### 4.2 并发重复登记

Kafka 同一分区通常由同一消费者组内一个消费者顺序处理，但重平衡、重投和多分区事件仍可能造成并发事务竞争。唯一索引是最终防线。

若并发事务因唯一键冲突失败，应在事务边界外按已提交记录重新读取并分类：相同 Event ID + 相同原始摘要为重复；相同 Attempt 被其他 Event 占用为授权冲突。不能把所有 DuplicateKeyException 一律视为成功，也不能在已标记 rollback-only 的事务里继续写 Quarantine。

首批实现必须有真实 MySQL 并发登记测试覆盖此竞争；如采用独立事务处理 Quarantine，必须证明不会把部分 Inbox/Registration/Work Item 留在主事务中。

## 5. Claim Repository 协议

建议新增包：

`com.mtx.dataplatform.workerruntime.execution`

或按现有 `executionrequest` 与 `execution` 分层新增 `executionclaim` 子包。最终包名在代码实施时遵循项目现有结构，建议逻辑职责如下：

- `ExecutionWorkItemRepository`：登记后的只读查询和身份查询。
- `ExecutionClaimRepository`：Claim、Takeover、Start、Heartbeat 等本地领取权操作。
- `ExecutionWorkItem`：不可变读取模型。
- `ExecutionClaim`：领取凭证（workItemId/taskId/attemptId/fencingToken/claimGeneration/claimToken/runnerId/leaseUntil）。
- `ExecutionClaimService`：事务用例边界，避免 Controller/Listener 直接拼 SQL。
- 所有持久化使用 JdbcTemplate；Claim 事务用短事务和条件更新，避免把 Executor 调用放入 Repository。

### 5.1 Claim Next 事务

事务步骤：

1. 使用 Worker MySQL UTC 时钟筛选 `READY && available_at <= UTC_TIMESTAMP(6)`，以及 `CLAIMED/RUNNING && lease_until <= UTC_TIMESTAMP(6)` 的候选项。
2. 按确定性顺序 `available_at, work_item_id` 排序，`LIMIT 1 FOR UPDATE SKIP LOCKED`。
3. 读取当前 Generation，计算新 Generation = old + 1。
4. 生成新 Claim Token，写入 runner_id、claimed_at、lease_until，并将状态设为 CLAIMED。
5. UPDATE 必须包含候选 work_item_id 和旧 Generation/状态保护条件；受影响行数必须为 1，否则失败关闭。
6. 提交事务，返回完整 Claim。
7. 只有事务成功提交后，Runner 才可调用 Executor。

SQL 结构示意（非最终 SQL）：

```sql
SELECT work_item_id, task_id, attempt_id, claim_generation, work_status
FROM worker_execution_work_item
WHERE (work_status = 'READY' AND available_at <= UTC_TIMESTAMP(6))
   OR (work_status IN ('CLAIMED', 'RUNNING') AND lease_until <= UTC_TIMESTAMP(6))
ORDER BY available_at, work_item_id
LIMIT 1
FOR UPDATE SKIP LOCKED;
```

候选选择与更新必须处于同一事务。接管 CLAIMED/RUNNING 时不先执行额外释放事务，直接在锁内递增 Generation 并替换 Token，从而不存在“先释放、后领取”的无主窗口。

### 5.2 Start

Runner 开始调用 Executor 前，先通过条件更新将状态从 CLAIMED 改为 RUNNING：

- work_item_id 匹配；
- work_status 仍为 CLAIMED；
- claim_generation 匹配；
- claim_token 匹配；
- runner_id 匹配；
- lease_until 大于 DB 当前时间。

更新行数必须为 1。若更新为 0，Runner 已失去 Claim，不得启动 Executor。

### 5.3 Heartbeat / Renew

Heartbeat 仅允许当前 Claim 在租约未过期时续租：

- Generation、Token、runner_id 和状态必须匹配；
- `lease_until > UTC_TIMESTAMP(6)`；
- 新 lease_until 由 DB UTC 当前时间加上配置租约时长生成；
- 受影响行数必须为 1，否则当前 Runner 视为失去 Claim，停止继续产生可提交副作用。

首批可实现接口与可配置参数，但租约时长、续期间隔、连续失败阈值、最大执行时长仍由单独策略决策，不在本文设定生产数值。

租约到期但尚未被新 Claim 接管时，旧 Runner 也不得通过迟到 Heartbeat 复活原 Claim；必须由 Claim Next 接管并递增 Generation。

### 5.4 状态与 Claim 凭证校验

所有状态更新统一使用条件 SQL，而不是先 SELECT 后无条件 UPDATE。任何期望更新行数不等于 1 的情况均视为 CLAIM_LOST/CLAIM_FENCED，并阻止后续执行或提交。

Runner 本地缓存的 Claim 对象只是凭证快照，不代表当前仍有效；数据库条件更新才是裁决依据。

## 6. 输出写入与结果提交协议

### 6.1 物理输出命名空间

当前 `LocalWorkerOutputWriter` 使用 Task/Attempt/Task Control fencingToken 路径，不满足同一 Attempt 内 Runner Claim 接管隔离。必须改为至少包含：

`taskId / attemptId / taskControlFencingToken / claimGeneration`

的不可变物理命名空间。

- 每个 Generation 使用独立目录/对象前缀；Manifest 正文、Manifest ID、Manifest 引用和物理 Locator 都必须显式包含 Claim Generation，不能只把 Generation 隐含在文件路径中。
- 输出对象和暂存 Manifest 使用只创建、不覆盖语义。
- 旧 Generation 继续运行时，只能写自己的 Generation 前缀，不能覆盖新 Generation 对象。
- Worker 数据库结果事务校验 Claim 失败时，旧 Generation 对象成为不可引用的孤儿，不得被写入有效结果事件。
- 不允许仅靠“写之前查一次数据库 Claim”声称外部对象写入获得强 fencing；查询后仍可能发生接管竞态。安全性来自独立不可变命名空间 + 最终数据库提交校验，具备服务端 fencing 的存储适配器可进一步增强保证。

### 6.2 结果提交事务

Executor 返回结构化结果后，Runner 使用内部 Claim-aware 结果提交用例。事务至少完成：

1. 通过 `SELECT ... FOR UPDATE` 锁定 Work Item，并读取当前状态、Generation、Token、runner_id 和 lease_until。
2. 验证 `RUNNING + claim_generation + claim_token + runner_id` 匹配且租约未过期；不匹配立即失败，不写 Result/Outbox。
3. 检查该 `task_id + attempt_id` 是否已有 Execution Result；相同请求按明确的重复提交语义处理，不同内容按冲突处理。Work Item 已是 `RESULT_REPORTED` 时，不得重新执行普通 RUNNING 提交路径。
4. 插入 Worker Execution Result。
5. 插入 Worker Event Outbox。
6. 使用带状态、Generation、Token、runner_id 和 `lease_until > UTC_TIMESTAMP(6)` 条件的 UPDATE，将 Work Item 更新为 `RESULT_REPORTED`，写入 result_event_id/result_reported_at，并清空 claim_token/lease_until。更新行数必须为 1。
7. 提交事务。若第 6 步失败，前面 Result/Outbox 插入必须随事务整体回滚。

Work Item 状态、Execution Result 与 Outbox 三项数据库事实必须原子提交。初始 Claim 校验失败时不得插入 Result/Outbox；若最后的条件 UPDATE 不是 1 行，前序 Result/Outbox 插入必须随事务整体回滚。

文件/对象存储暂存写入不属于 MySQL 事务；如果数据库提交失败，允许留下 Generation 隔离的孤儿对象。后续是否清理孤儿对象属于独立保留/清理策略，不影响正确性，不在首批实现自动删除。

### 6.3 与现有 ExecutionResultService 的关系

当前 `ExecutionResultService.submit(taskId, attemptId, request)` 不接受 Worker Claim 凭证，也不校验 Work Item。Runner 不应直接调用该无 Claim 版本绕过 fencing。

建议把结果处理拆为：
- 内部 Claim-aware 方法：仅供 Runner 使用，接收 `ExecutionClaim`，在同一事务中完成 Work Item/Result/Outbox 原子提交。
- 当前 `ExecutionResultController` 暴露 `POST /internal/executions/{taskId}/attempts/{attemptId}/result`，调用不接收 Claim 凭证的旧 `ExecutionResultService.submit`。建议首批 Runner 实施时将该端点限定在明确的本地联调/测试 Profile，生产 Profile 禁用；Runner 只能调用 Claim-aware 内部用例。若业务确需保留生产 HTTP 入口，必须另行定义可信身份认证、Claim 凭证传递和相同的数据库 fencing，不能仅凭路径中的 task/attempt ID 或请求体 fencingToken 授权。

可复用现有 Envelope 序列化、摘要计算、Result/Outbox 写入逻辑，但最终写事务必须由 Claim-aware 用例统一拥有。

## 7. Runner 调用顺序

```text
Runner loop
  ├─ claimNext()                  // 短事务：READY 或过期 Claim → 新 Generation CLAIMED
  ├─ markRunning(claim)           // 短事务：校验 Claim，CLAIMED → RUNNING
  ├─ start heartbeat              // 续租；任何 fencing 失败即标记本地失权
  ├─ load immutable Registration  // 读取固定执行上下文
  ├─ resolve Executor              // 首期只注册受控模拟 Executor
  ├─ execute(context, claim scope)
  ├─ persist generation-scoped output/manifest
  └─ reportResult(claim, result)  // 短事务：Work Item + Result + Outbox 原子提交
```

Heartbeat 调度与执行线程如何组织（独立线程、调度器或受控任务）属于工程实现选择；必须保证失权信号可传递给 Executor，并且 Executor 不拥有 Repository/数据库连接。即使 Executor 忽略停止信号，Generation 隔离和最终提交 fencing 仍必须阻止旧结果成为有效结果。

## 8. 进程重启与恢复矩阵

| 崩溃位置 | 持久化状态 | 恢复行为 |
|---|---|---|
| Claim 前 | READY | 任一 Runner 正常领取 |
| Claim 事务提交后、Start 前 | CLAIMED | 租约过期后由新 Claim 接管 |
| RUNNING 后、Executor 完成前 | RUNNING | 租约过期后接管；Executor 可能再次调用 |
| 输出暂存写入后、结果事务前 | RUNNING + 孤儿 Generation 输出 | 新 Generation 独立写入；旧输出不可引用 |
| Result/Outbox/Work Item 事务提交后 | RESULT_REPORTED | 不再调用 Executor；Outbox Publisher 恢复投递 |
| Outbox 已发送但进程未观察到发送确认 | RESULT_REPORTED + Outbox 状态由 Publisher 恢复 | 沿用 Outbox 的稳定 Event ID 与投递幂等语义 |

此矩阵不定义执行重试次数、失败退避、人工终止或新 Attempt 创建策略。

## 9. 第一批实现拆分建议

建议按以下顺序实施，每一步均保留可运行测试：

### Batch 1A：Work Item Persistence

- 新增独立 V3 Migration。
- Registration Service 同事务创建 Work Item。
- 重复事件路径校验 Inbox/Registration/Work Item 完整性。
- 真实 MySQL 测试覆盖正常登记、事务回滚、重复事件和冲突事件。

### Batch 1B：Claim Repository

- 实现 Claim Next、Start、Heartbeat、Takeover。
- 所有 Claim 更新使用 Generation + Token 条件 fencing。
- 真实 MySQL 多线程/多连接并发测试，验证一个 Work Item 只有一个有效 Claim。
- 验证租约到期可接管、旧 Token 无法续租/Start/更新。

### Batch 1C：Claim-aware Result Commit

- 输出写入路径增加 Claim Generation。
- Execution Result + Outbox + Work Item RESULT_REPORTED 同事务。
- 真实 MySQL 测试验证旧 Claim 无法登记结果，任一写入失败整体回滚。
- 验证 RESULT_REPORTED 不可重新领取。

### Batch 1D：Runner + Mock Executor

- 最小 Runner 循环调用 Claim Repository 和 Executor SPI。
- 模拟 Executor 支持可控阻塞、成功、失败和停止信号。
- 进程重启与 Claim 接管集成测试。
- 不实现真实 Pipeline、Doris 写入或业务算子。

## 10. 验收测试矩阵

| ID | 场景 | 关键断言 | 测试类型 |
|---|---|---|---|
| WI-01 | 合法请求登记 | Inbox/Registration/Work Item 三者同时存在 | 真实 MySQL |
| WI-02 | Work Item 插入失败 | Inbox/Registration 同时回滚 | 真实 MySQL |
| WI-03 | 相同 Event 重投 | 不新增 Work Item | 真实 MySQL + Kafka |
| WI-04 | Event ID 内容冲突 | Quarantine；不产生第二 Work Item | 真实 MySQL + Kafka |
| WI-05 | 同 Attempt 不同 Event | Quarantine；原授权不变 | 真实 MySQL |
| CL-01 | 多 Runner 同时 Claim | 同一时刻仅一个有效 Generation/Token | 多连接真实 MySQL |
| CL-02 | 不同 Work Item 并发 Claim | 不因行锁造成全队列串行阻塞 | 多连接真实 MySQL |
| CL-03 | CLAIMED 租约过期接管 | Generation +1，Token 更换 | 真实 MySQL |
| CL-04 | RUNNING 租约过期接管 | 新 Generation 成为唯一有效 Claim | 真实 MySQL |
| CL-05 | 旧 Claim Heartbeat | 更新 0 行并失权 | 真实 MySQL |
| CL-06 | 旧 Claim Start/状态更新 | 更新 0 行并拒绝 | 真实 MySQL |
| CL-07 | Lease 到期但尚未接管 | 旧 Claim 不允许迟到续租 | 真实 MySQL |
| OUT-01 | 不同 Generation 写输出 | 路径完全隔离、互不覆盖 | 文件系统集成测试 |
| OUT-02 | 旧 Generation 结果提交 | 不写 Result/Outbox，不更新 Work Item | 真实 MySQL |
| OUT-03 | Result/Outbox 插入失败 | Work Item 不得变成 RESULT_REPORTED | 真实 MySQL |
| OUT-04 | Work Item 更新失败 | Result 与 Outbox 同时回滚 | 真实 MySQL |
| OUT-05 | 成功提交 | 三项事实同事务提交，Event ID 稳定 | 真实 MySQL |
| REC-01 | RESULT_REPORTED 重启恢复 | 不重新执行 Executor | JVM 进程重启 |
| REC-02 | RUNNING 中断后接管 | 新 Generation 执行；旧输出不可引用 | JVM + MySQL + 文件系统 |
| REC-03 | Outbox 发布后进程重启 | 不重复生成新的结果 Event ID | Kafka + MySQL |
| EX-01 | 模拟 Executor 成功/失败 | 结果经过 Claim-aware Result Commit | 端到端集成 |
| EX-02 | Executor 忽略停止信号 | 旧 Generation 仍不能提交有效结果 | 故障注入集成 |

## 11. 尚未冻结的设计项

以下内容明确留待独立评审，不以本设计文档暗中确定：

- 生产租约时长、Heartbeat 周期和连续续租失败阈值。
- Runner 最大并发、批量 Claim、资源配额和公平性。
- Worker 本地执行失败重试次数、退避、DLT 或人工干预流程。
- Task Control 取消/撤销执行权通知 Worker 的协议。
- Executor 中断后是否允许同一 Attempt 自动重新执行，以及不同 Executor 的幂等能力声明。
- 孤儿输出清理周期和保留策略。
- Executor 插件加载、类隔离和版本兼容策略。
- Work Item 归档、保留期限与分区策略。

## 12. 评审结论记录

- 当前状态：Draft，待评审。
- 本文是 ADR-0006 的实施细化，不取代 ADR-0006，也不自动使 ADR-0006/ADR-0004/ADR-0003 获批。
- 评审通过后，才按 Batch 1A → 1D 顺序开始 Migration 与代码实现。
- 本文档提交只表示设计草案已入库，不表示已完成实现或测试。


## 13. 第二轮架构审查记录（2026-12-10）

本轮基于分支 HEAD `3159f3ef38039c09fa0c616368d0826b726208ae` 审阅本设计草案及 Worker Runtime 当前 V1/V2 Migration、Registration Service、ExecutionResultController、ExecutionResultService、LocalWorkerOutputWriter 与 OutboxStore。审查结论为：设计方向可行，但原草案存在若干需要明确的数据库不变量与安全边界。以下修订已直接并入本文。

### 13.1 审查确认项

1. **Registration 主键类型已核实**：当前 V2 Migration 的 `registration_id` 为 `BIGINT UNSIGNED`，草案字段类型匹配。
2. **Task/Attempt 身份长度已核实**：当前 Registration 与 Result 表均使用 `VARCHAR(64)`，Work Item 草案一致。
3. **结果唯一性与 Work Item 粒度一致**：当前 Worker Result 对 `(task_id, attempt_id)` 唯一；Work Item 同样按该身份唯一，一个 Attempt 只允许一份 Worker 结果事实。
4. **当前 Registration Service 的重复分支尚不检查 Registration/Work Item 完整性**：其 eventId + payload digest 命中后直接返回 DUPLICATE。新增 Work Item 后必须先验证三项持久化事实和身份关联完整，否则可能把历史不完整数据静默当成已成功登记。
5. **当前 Output Writer 的 Manifest 身份未包含 Claim Generation**：仅将 Generation 放进目录路径还不够。Manifest ID、Manifest 正文、Manifest Ref 和 Physical Locator 均需包含 Generation，避免同一 Attempt 的不同 Claim 在逻辑身份层混淆。
6. **当前 Result Controller 是独立 HTTP 入口**：控制器路径为 `POST /internal/executions/{taskId}/attempts/{attemptId}/result`，当前请求只携带 Task Control fencingToken，不携带 Worker Claim Generation/Token；该入口不能继续作为 Runner 的结果提交通道。

### 13.2 本轮明确建议

| 议题 | 本轮建议 | 理由 |
|---|---|---|
| RESULT_REPORTED 是否保留 Claim Token | **不保留**；清空 Token 和 Lease，保留 Generation、Runner ID、关键时间戳与 Result Event ID | Claim Token 是短期持有凭证，不需要长期保存；审计信息由 Generation/Runner/事件引用提供 |
| Registration 外键 | **建立单列 FK**，`registration_id → worker_execution_registration.registration_id`，`ON DELETE RESTRICT` | 同一数据库内的授权快照应受引用完整性保护；另由 Repository 校验 task/attempt 身份一致 |
| HTTP Result 入口 | **仅保留在本地联调/测试 Profile**；生产 Profile 禁用，除非另行设计认证与 Claim fencing | 当前端点没有 Worker Claim 凭证，不能绕过 Runner 的最终提交校验 |
| Manifest Generation | **作为显式身份字段**，不仅是物理目录的一部分 | Manifest 是后续 Publication/Validation 的输入契约，逻辑身份必须可审计 |

### 13.3 事务与异常语义补充

- Registration 首次登记时，Inbox、Registration、Work Item 三者同事务；相同 Event ID + 相同摘要重投时，必须验证三者齐全且身份一致后才 ACK 为重复。
- Registration 并发唯一键冲突不能在已标记 rollback-only 的原事务中继续写 Quarantine。应在事务边界外重新读取分类，或采用经测试证明正确的独立事务方案。
- 结果事务先锁定 Work Item，再校验当前 Claim；Result、Outbox 插入后，最后以带租约有效条件的 UPDATE 将 Work Item 置为 RESULT_REPORTED 并清空 Claim Token/Lease。最终 UPDATE 不是 1 行时必须抛错并回滚前面插入。
- 当前 OutboxStore 的 Claim/Token 机制可作为短事务模式参考，但不能直接复用为 Work Item Repository；Work Item 还要维护 Attempt 执行状态、Generation 和结果事务边界。
- Claim Generation 必须进入 Manifest ID、Manifest 正文和所有可引用定位符。不同 Generation 的对象不可覆盖；旧 Generation 对象只允许成为不可引用的孤儿。

### 13.4 本轮不批准项与实施门禁

本轮只完善设计，不批准 ADR-0006，也不批准 Migration/Java 实施。开始 Batch 1A 前仍须完成以下确认：

1. 对 V3 DDL 在项目实际 MySQL 版本上执行验证，重点检查 CHECK、外键、索引及 Migration 顺序。
2. 明确 Registration/Work Item 是否采用外键级联删除；本轮建议 RESTRICT，禁止 CASCADE。
3. 明确并测试并发登记唯一键冲突后的分类与 Quarantine 事务处理。
4. 明确现有 HTTP 结果入口在生产 Profile 的禁用方式，并验证测试/本地联调不受影响。
5. 对 Claim Result Commit 做真实 MySQL 事务故障注入，证明 Work Item、Result、Outbox 原子回滚。
6. 对 Generation-aware Manifest 做兼容性评审，确保 Publication Control 消费方能保留并忽略/识别新增身份字段，而不是破坏既有 Manifest Schema。

**结论：** 本轮已将草案从“原则性可实现”推进到“可据此编写 Batch 1A 详细任务”的程度；仍需负责人批准设计后才开始 Migration 和代码。