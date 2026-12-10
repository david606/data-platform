# ADR-0006：Worker Runtime 执行领取与 Runner 生命周期

- **状态**：Proposed（待评审批准）
- **日期**：2026-12-10
- **决策范围**：Worker Runtime 执行工作项、持久化 Claim、Runner 生命周期、Worker 本地 Fencing、进程重启恢复与 Executor SPI
- **上位依据**：[总体架构](../architecture/01-overall-architecture.md)、[应用架构](../architecture/02-application-architecture.md)
- **相关决策**：[ADR-0002：平台事件契约与 Kafka 通信标准](ADR-0002-event-contract-and-kafka-standards.md)、[ADR-0003：Kafka 消息可靠性与消费治理](ADR-0003-kafka-delivery-reliability-and-consumer-governance.md)、[ADR-0004：任务执行权与结果裁决](ADR-0004-task-execution-authority-and-result-fencing.md)、[ADR-0005：数据集写入与发布协议](ADR-0005-dataset-write-and-publication-protocol.md)

## 1. 背景

Worker Runtime 已经实现执行请求 Kafka 消费、Inbox 幂等、执行授权 Registration 持久化，以及执行结果和 Outbox 发布路径。但当前没有独立的 Runner、持久化执行领取队列或 Executor SPI。Kafka Listener 完成登记后，尚无受控的后续执行闭环。

现有 Task Control 与 Worker Outbox 已使用 MySQL InnoDB 事务和 `SELECT ... FOR UPDATE SKIP LOCKED` 实现并发 Claim。该实现证明当前技术栈具备持久化领取的基础，但 Outbox 发布任务与 Pipeline 执行任务具有不同的生命周期、故障边界和副作用，不能直接共用 Outbox 状态表或 Repository。

本 ADR 提出 Worker Runtime 内部的执行工作项和 Runner 生命周期方案。它不改变 Task Control 对全局任务状态和执行权的唯一所有权，也不冻结尚未确定的租约时长、续期频率或重试策略。

## 2. 决策问题

1. 执行授权登记后，如何可靠地产生可领取的本地执行工作？
2. 如何在多 Runner 实例之间并发领取，且进程重启后可恢复？
3. 如何区分 Task Control 的全局执行权 Fencing Token 与 Worker 本地领取凭证？
4. 旧 Runner 在租约接管后恢复，如何阻止其修改当前执行状态或产生可发布输出？
5. 执行器如何扩展，而不让 Runner 依赖具体 Pipeline 业务实现？
6. 执行完成、结果报告和 Task Control 接受结果之间如何保持语义边界？

## 3. 提议决策

### 3.1 职责与数据所有权

- Task Control 是 Task、Attempt、全局状态、执行权授予/撤销和结果接受的唯一权威；具体结果裁决规则以经批准的 ADR-0004 为准。在 ADR-0004 获批前，本 ADR 不定义或替代其尚未冻结的全局裁决细则。
- Worker Runtime 只拥有自身的执行登记、执行工作项、领取状态和本地运行诊断；不得访问或修改 Task Control 数据库，不得自行创建、重分配或终结全局 Task/Attempt。
- Worker Runtime 仅在自己的数据库内管理 Runner Claim。Runner Claim 不等同于 Task Control 执行租约，也不授予新的全局执行权。
- Kafka Listener 只负责验证消息、幂等登记及持久化执行工作项，不执行 Pipeline，不在 Listener 线程内等待长任务。
- Runner 负责领取、调度、执行器调用、执行过程协调和结果报告；Executor 负责执行具体工作，不拥有 Worker 数据库或 Task Control 状态写权限。
- Worker 执行结果仍通过现有 Execution Result + Outbox 路径报告。结果 Outbox 已持久化只表示 Worker 已可靠地产生报告，不表示 Task Control 已接受结果，更不表示数据集已发布。

### 3.2 Registration 与 Work Item 分离

保留现有 `worker_execution_registration` 作为不可变执行授权登记，不将可变的 Runner 状态、租约和领取者字段追加到该表。

新增 Worker 自有的持久化执行工作项（逻辑名称 `worker_execution_work_item`）：

- 每个有效的 `taskId + attemptId` 最多对应一个逻辑 Work Item。
- Work Item 引用 Registration，并保存执行调度所需的最小状态与时间信息；不可变执行上下文仍以 Registration 中的快照为准，避免重复维护两份可变上下文。
- Registration 与 Work Item 必须在同一个 Worker 本地数据库事务中创建。若 Work Item 创建失败，Registration 和 Inbox 对应业务写入必须一起回滚，不能出现“已确认接收但没有可恢复执行工作”的状态。
- 相同 eventId、相同原始内容的重复投递必须幂等命中现有 Registration/Work Item，不得创建第二个 Work Item。
- eventId 内容冲突、同一 task/attempt 身份冲突或其他确定性契约错误继续走现有 Quarantine 路径，不得生成可执行 Work Item。
- 建议对 `(task_id, attempt_id)` 建立唯一约束，并对可领取状态、调度时间及稳定排序键建立适当索引。最终字段类型、索引和 DDL 在实现设计中验证，不由本 ADR 冻结。

### 3.3 Worker 本地执行生命周期

建议 Work Item 首期逻辑状态为：

| 状态 | 含义 |
|---|---|
| `READY` | 已持久化登记，等待 Runner 领取 |
| `CLAIMED` | 已有当前 Claim 持有者，尚未确认进入执行 |
| `RUNNING` | 当前 Claim 持有者已开始调用 Executor |
| `RESULT_REPORTED` | 执行结果及对应报告 Outbox 已在 Worker 本地事务中持久化 |

状态只描述 Worker 本地工作项生命周期，不映射或替代 Task Control 的 Task/Attempt 全局状态。

建议的正常路径：

`READY → CLAIMED → RUNNING → RESULT_REPORTED`

执行成功或失败都可以进入 `RESULT_REPORTED`；具体执行结论保存在结果报告中。Worker 本地状态不得把“结果已报告”表述成“全局任务已成功/失败”。

租约过期、Claim 接管、Runner 进程崩溃属于领取权变化，不应被建模成新的 Task Attempt。是否需要额外的暂停、取消、终止或人工处置状态，留待生命周期和运维专项确定；首期不以状态膨胀代替可恢复的 Claim 协议。

### 3.4 Claim 事务与并发控制

提议使用 Worker Runtime 自己的 MySQL/InnoDB 数据库实现持久化领取：

1. 在一个短事务中，按明确的公平排序规则选择一条可领取 Work Item。
2. 使用行锁与 `SKIP LOCKED` 或经验证的等价并发机制，避免多个 Runner 同时取得同一条待领取记录。
3. 在同一事务中更新领取者身份、领取代次/令牌、租约信息和本地状态。
4. 提交事务后才允许 Runner 开始执行；不得在 Pipeline 执行期间持有数据库行锁。
5. 执行状态变更、续租、结果登记及释放操作必须再次验证当前 Claim 身份；更新行数不符合预期时必须失败关闭。
6. Claim 查询必须有确定性排序和有界批量策略，不能依赖 MySQL 返回行的偶然顺序。

Claim 的具体 SQL、隔离级别、索引、批量大小和并发压测结果属于实现验收，不应仅凭现有 Outbox 测试推定 Runner 已具备同等正确性。

### 3.5 双层 Fencing：全局执行权与本地领取权

必须区分两个独立令牌：

**Task Control `fencingToken`**

- 由 Task Control 生成并随执行请求传递。
- 标识同一 Task 的全局执行权代次。
- Worker 只能原样保存和回传，不得生成、递增或修改。
- Task Control 按 ADR-0004 决定某个 Attempt 的结果是否仍有权被接受。

**Worker Runner Claim Generation/Token**

- 由 Worker Runtime 在本地 Claim 事务中生成或递增。
- 标识同一个 Task/Attempt 当前由哪一代 Runner Claim 持有。
- 只保护 Worker 本地 Work Item、执行过程登记、输出登记和结果报告生成路径。
- 不得传递给 Task Control 作为全局执行权，也不得替代事件中的 `fencingToken`。

本 ADR 提议每个 Work Item 使用单调递增的本地 Claim Generation，且每次新领取或租约接管都必须原子递增。实现可以附带不可猜测的 Claim Token 作为持有者证明，但其必要性和存储方式在实现设计中确定。旧 Generation 的 Runner 即使恢复，也不得更新当前 Work Item、续租、登记最终 Manifest 或提交结果 Outbox。

### 3.6 输出隔离与旧 Runner 副作用

仅在完成时检查 Claim Token 不足以阻止旧 Runner 在接管后继续写外部存储。因此提议：

- 执行输出在物理上至少按 `taskId + attemptId + Claim Generation` 隔离，或采用经验证具有等价隔离保证的写入协议。不同 Generation 不得共享可覆盖的输出对象或 Manifest 路径。当前 `LocalWorkerOutputWriter` 只按 `taskId + attemptId + Task Control fencingToken` 组织路径，尚不满足此要求，Runner 实施时必须扩展写入接口和物理命名空间。
- Output Writer 必须把 Claim Generation 纳入输出对象与 Manifest 身份；Worker 数据库中的最终结果登记事务还必须以当前 Work Item 状态、Claim Generation/Token 为条件执行。由于文件/对象存储写入与 MySQL 事务无法天然原子提交，允许旧 Generation 留下不可变、不可引用的孤儿暂存对象，但旧 Generation 绝不能登记有效 Manifest 引用或写入结果 Outbox。外部写入目标若支持服务端 fencing，应在写入端校验单调递增 Generation；否则必须使用 Generation 独立命名空间及幂等/隔离协议。
- 最终 Manifest 只能由当前有效 Claim 生成并登记；旧 Claim 的输出即使物理存在，也不能被登记为本次有效执行结果或进入发布流程。
- 写入适配器不能提供 Claim 校验或物理隔离能力时，不得假定数据库状态检查可以撤销已经发生的外部副作用；该适配器必须提供独立的幂等/隔离保证，或暂不允许用于可重试的并发执行。
- Task Control 的全局 `fencingToken` 仍由 Publication Control 按 ADR-0005/ADR-0004 相关规则核对；Worker 本地 Claim Generation 不取代该校验。

### 3.7 租约、续期与接管边界

本 ADR 只确定机制边界，不冻结数值策略：

- 租约时间由 Worker Runtime 数据库权威时钟计算，不使用 Runner 主机本地时钟作为接管裁决依据。
- 续租必须携带当前 Claim Generation/Token，并且只能由当前持有者成功续租。
- 租约到期表示其他 Runner 可以尝试接管，不应仅凭本地计时器就认定旧 Claim 已被新 Claim 取代。
- 只有接管事务提交并递增 Claim Generation 后，旧 Generation 才确定失效。
- 租约到期与接管事务提交之间，当前 Generation 的状态必须按最终确认的并发规则处理；不得出现两个 Generation 都能提交最终结果的窗口。
- 租约时长、续期频率、最大续期失败容忍、执行超时、宽限期、接管等待和告警阈值均待单独评审及故障注入验证。
- 不得直接复制 Outbox 的 `Duration.ofMinutes(1)` 等测试参数作为 Runner 生产租约。

### 3.8 进程重启与恢复

- Work Item、当前 Claim Generation 和执行状态必须持久化，不能只保存在 Runner 内存队列。
- 进程重启后，Runner 从数据库重新发现 `READY` 工作及符合接管条件的未完成工作；不得仅依赖 Kafka 重放来恢复已经登记的任务。
- `RESULT_REPORTED` 不得重新调用 Executor；应依赖现有 Outbox Publisher 恢复尚未发布的结果事件。将 Work Item 置为 `RESULT_REPORTED`、写入 Worker Execution Result 和对应 Outbox 必须在同一个 Worker 本地数据库事务中完成，并在该事务内再次校验当前 Claim Generation/Token。
- 对 `CLAIMED/RUNNING` 工作的恢复必须经过租约与 Claim 接管协议，不能简单将所有记录重置为 `READY`。
- 重启恢复不自动创建新的 Task Attempt；是否重新执行同一 Attempt、如何处理不可恢复的执行器现场，以及何时向 Task Control 报告失败，须遵守 Task Control 授权并由后续策略定义。
- Runner/Executor 调用语义按至少一次（at-least-once）设计，不承诺 exactly-once 物理执行。租约接管和进程恢复可能导致同一 Attempt 被再次调用；若 Executor 无法安全恢复中断现场，必须采用可证明的重新执行隔离、幂等键/幂等副作用协议，或报告受控失败，不能静默假定执行从断点继续。

### 3.9 Executor SPI 与扩展边界

Runner 通过稳定的 Executor SPI 调用具体执行能力。提议的接口职责包括：

- 声明可处理的任务类型/执行能力及兼容版本。
- 接收不可变执行上下文、输入/资源引用、执行身份和受控运行上下文。
- 接收取消/停止信号及受控进度报告能力。
- 返回结构化执行结果、输出引用和受控错误分类。

Executor 不应直接获得 Worker Repository、Task Control 数据库连接或发布指针写权限；执行上下文中的 Pipeline、Input、Resource 引用必须保持不可变并按需解析。具体 Java 接口、SPI 注册方式、插件隔离级别、类加载策略和版本兼容机制留待工程设计，不在本 ADR 中定义。

首期可提供一个最小本地/模拟 Executor 验证 Runner 闭环，不在此阶段实现真实订单业务、完整 Pipeline 引擎或复杂脚本执行环境。

## 4. 不在本 ADR 冻结的事项

- Work Item 最终 DDL、字段类型、索引、分区和数据保留期限。
- 租约时长、续期频率、超时、宽限期和接管参数。
- Runner 实例标识生成、Claim Token 的具体编码及批量领取大小。
- 最大并发数、资源配额、队列公平性和优先级策略。
- Task Control 取消/撤销执行权如何通知 Worker，以及 Worker 如何及时停止旧 Attempt。
- Executor SPI 的最终 Java 类型、插件发现、隔离、加载与版本兼容策略。
- Executor 中断后的恢复/重执行语义及外部副作用补偿。
- Worker 本地执行失败是否重试、何时报告失败，以及 Task Control 的 Attempt 重分配策略。
- 生产环境 Runner 水平扩缩容、容量、告警和运维操作。
- ADR-0003 仍为 Proposed；其普通 Kafka 消费重试台账、次数和退避策略不自动成为 Runner 执行重试策略。

上述事项需要独立实现设计、评审和真实 MySQL/Kafka 故障验证，不得从 Outbox 当前实现或测试参数推断已批准。

## 5. 影响与约束

- Worker Listener 与 Runner 解耦；Listener 不执行长任务。
- Registration 保持不可变授权登记职责；Work Item 承担本地可变执行生命周期。
- Task Control 的全局 Task/Attempt 状态仍是唯一权威，Worker 不跨服务写库。
- Task Control `fencingToken` 与 Worker Claim Generation/Token 永不混用。
- Worker 结果 Outbox 只负责可靠报告；结果是否接受由 Task Control 决定。
- Worker Claim 接管不得隐式创建新 Attempt，也不得改变全局任务状态。
- 旧 Runner 的物理输出不得覆盖或成为当前 Claim 的有效 Manifest。
- 本 ADR 获批不代表 Runner、租约、Executor SPI 或真实 Pipeline 已经实现。

## 6. 验收条件

1. 首次合法执行请求在 Inbox、Registration、Work Item 同一事务内持久化；事务失败时三者均不留下部分状态。
2. 相同事件重投不会产生重复 Work Item；冲突事件不会产生可执行工作。
3. 多 Runner 并发领取同一批工作时，每个 Work Item 同一时刻只有一个有效 Claim Generation。
4. Claim 状态、持有者和 Generation 在数据库事务中原子更新；数据库锁不会跨越实际 Executor 执行过程。
5. 旧 Claim 在新 Generation 接管提交后，不能续租、改变 Work Item 状态、登记 Manifest 或写入结果 Outbox。
6. Task Control 的 `fencingToken` 在 Worker 全流程中原样保留，Worker 本地 Claim Generation 不影响 Task Control 的结果裁决。
7. 旧 Claim 的物理输出不能覆盖新 Claim 的输出，也不能被登记为有效 Manifest。
8. Worker 进程在领取前、领取后、执行中和结果 Outbox 提交后分别崩溃，均可按持久化状态恢复；已报告结果不得再次执行 Executor。
9. Kafka Listener 不执行 Executor；消费成功仅在登记事务提交后发生。
10. 执行成功/失败报告经过现有 Outbox 发布路径，Worker 不直接修改 Task Control 全局状态。
11. 使用真实 MySQL 进行并发 Claim、租约接管、旧 Claim fencing、事务回滚和进程重启集成测试；不能仅以 Mockito 测试替代。
12. 使用可控的模拟 Executor 完成端到端闭环，并证明新增 Executor 不需要修改 Runner 核心调度代码。
13. 模拟在外部输出写入后、结果数据库事务前发生 Claim 接管；旧 Generation 可以留下不可引用的孤儿对象，但不得登记有效 Manifest、Worker Result 或 Outbox。
14. 验证 `RESULT_REPORTED`、Worker Execution Result 与 Outbox 在同一事务中提交；任一写入失败时全部回滚，且旧 Claim 无法完成该事务。
15. 验证 Executor 至少一次调用语义：执行期间进程崩溃后可能再次调用时，幂等/隔离约束能够阻止重复副作用污染当前有效输出。

## 7. 评审记录

- 当前状态：Proposed，尚未批准。
- 批准人、批准日期和评审结论：待项目负责人确认。
- 本 ADR 仅提出 Worker Runtime Claim 与 Runner 生命周期边界；租约数值、重试策略、取消协议及 Executor 插件实现继续独立评审。

## 8. 架构评审补充与实施门禁

本节记录对当前代码基线的评审结论，是本 ADR 后续实施拆分的约束补充；不代表 ADR 已获批准。

### 8.1 当前代码差距

1. 当前 `LocalWorkerOutputWriter.persist(taskId, attemptId, fencingToken, outputContent)` 不接收 Worker Claim Generation，输出路径按 Task Control fencingToken 命名。同一 Attempt 内发生 Runner Claim 接管时，无法凭现有路径隔离两个 Runner 的物理输出。
2. 当前 `ExecutionResultService.submit(...)` 不接收 Worker Claim 凭证，也不核验 Work Item 当前 Generation。其文件写入发生在结果数据库事务之前，不能据此证明调用者在输出写入或结果登记时仍持有 Claim。
3. 当前 Worker Execution Result 与 Outbox 在一个事务中提交，但未来 Work Item 状态尚不存在；实施时必须把 Work Item 的 `RESULT_REPORTED` 条件更新并入同一事务，不能形成三个事实各自提交的窗口。
4. 当前 Registration Service 只原子写入 Inbox 和 Registration。新增 Work Item 必须加入同一事务，并保留重复事件与确定性冲突的既有语义。
5. 当前代码没有可证明的 Executor exactly-once 能力。Runner 接管只保证数据库中单一有效 Claim，不会强制终止暂停或网络隔离中的旧 JVM，也不能撤销已经发出的外部副作用。

### 8.2 结果与输出提交协议的强制边界

- 执行器产出的暂存对象必须按本地 Claim Generation 隔离；Task Control `fencingToken` 仍保留为独立的全局执行权身份，不能拿来代替本地 Generation。
- 外部对象/文件写入可先于 MySQL 事务发生，但只能产生不可变、Generation 隔离的暂存对象。若后续 Claim 校验失败，该对象只能成为不可引用的孤儿，不能生成可被结果事件引用的有效 Manifest。
- 最终结果事务必须锁定或条件更新 Work Item，校验状态仍允许提交且 Claim Generation/Token 匹配；同一事务中写入 Execution Result、Outbox，并将 Work Item 更新为 `RESULT_REPORTED`。任何一步失败都必须整体回滚。
- 不能只在进入 Executor 前校验一次 Claim，也不能只在 Runner 内存中判断 Claim 有效。所有最终状态提交都必须由 Worker 数据库条件更新进行 fencing。
- 对无法提供服务端 fencing 的外部系统，必须通过每代独立命名空间、不可变对象、幂等操作及“仅当前 Generation 可登记引用”实现隔离。不能声称数据库 Claim 能撤销已发生的外部副作用。

### 8.3 至少一次执行语义

Runner 调用 Executor 按至少一次语义设计。进程崩溃、租约接管或结果提交前失联可能导致相同 Attempt 被再次调用；本地 Claim Generation 解决的是当前写权限和提交权，不是物理执行 exactly-once。Executor 必须声明其副作用幂等性/隔离能力；不具备安全重入能力的执行器，在恢复策略未明确前不得自动重新执行。

### 8.4 依赖 ADR 状态

当前分支中的 ADR-0004 与 ADR-0003 均为 Proposed。ADR-0006 可以提出 Worker 本地机制，但不得将这些 Proposed 文档中的规则表述为已批准的全局执行权裁决或消息重试政策。若后续 ADR-0004 决策发生变化，必须重新核对本 ADR 的结果提交与 Attempt 失效边界。

### 8.5 实施门禁

在上述差距通过设计和测试方案评审前，不进入 Runner 实施。第一批实现设计必须明确：

1. Registration + Inbox + Work Item 的单事务登记边界；
2. Work Item Claim 的数据库条件与 Generation 单调递增方式；
3. Generation 隔离的 Output Writer 接口和物理命名空间；
4. Execution Result + Outbox + Work Item 的单事务完成协议；
5. 至少一次 Executor 调用下的幂等/隔离约束；
6. 真实 MySQL 并发与故障注入测试矩阵。
