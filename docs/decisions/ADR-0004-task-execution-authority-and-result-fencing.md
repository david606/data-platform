# ADR-0004：任务执行权与结果裁决

- **状态**：Proposed（待评审批准）
- **日期**：2026-12-08
- **决策范围**：Task Control 执行权唯一性、attemptId、fencingToken、执行结果接受与迟到/重复/冲突裁决
- **上位依据**：[总体架构](../architecture/01-overall-architecture.md)、[应用架构](../architecture/02-application-architecture.md)
- **专项依据**：[事件契约与 Kafka 消息规范 V1.0](../architecture/04-event-contract-and-kafka.md)
- **相关决策**：[ADR-0002：平台事件契约与 Kafka 通信标准](ADR-0002-event-contract-and-kafka-standards.md)、[ADR-0003：Kafka 消息可靠性与消费治理](ADR-0003-kafka-delivery-reliability-and-consumer-governance.md)、[ADR-0005：数据集写入与发布协议](ADR-0005-dataset-write-and-publication-protocol.md)

## 1. 背景

Task Control 是任务实例全局状态的唯一权威；Worker Runtime 负责执行，不拥有全局任务状态。分布式执行中可能发生 Worker 暂停、网络隔离、租约过期、重新分发、旧 Worker 恢复以及结果事件迟到或重复。

仅依赖租约时间戳、Worker 本地时钟或 Kafka 消息到达顺序，无法防止旧执行尝试在新执行权生效后覆盖任务状态。必须明确执行权授予、撤销、结果接受和并发裁决规则。

## 2. 决策问题

1. 哪个服务有权授予、撤销和裁决任务执行权？
2. 如何唯一标识一次执行尝试并阻止旧 Worker 的迟到结果？
3. 租约到期、结果到达和重新分发并发时，以什么顺序决定胜负？
4. Worker 通过什么通道报告执行结果？
5. 接受执行结果与 Doris 数据集对外可见之间是什么关系？

## 3. 提议决策

### 3.1 Task Control 是唯一执行权与任务状态权威

- 只有 Task Control 可以创建任务全局状态、授予/撤销执行权、决定是否重新分发以及接受执行结果。
- Worker 可以维护自己的执行尝试记录、局部运行状态和指标，但不得直接修改任务全局状态。
- Scheduler 通过 REST 请求 Task Control 创建计划任务，不直接向 Worker 发布执行命令。
- Worker 领取、续租、心跳、取消和查询等控制操作走 REST；执行结果只通过 Kafka 事件报告。
- REST 不提交执行结果，也不修改任务全局状态。

### 3.2 attemptId 与 fencingToken

每次执行授权携带：

- `taskId`：任务实例标识。
- `attemptId`：本次执行尝试的唯一标识。
- `fencingToken`：Task Control 为该 task 单调递增分配的执行权令牌。
- `leaseExpiresAt`：租约截止时间，用于诊断与执行端主动停止工作的参考，不作为结果有效性的唯一判断依据。

规则：

1. 每次授予新 attempt 或撤销旧执行权时，Task Control 递增 fencingToken。
2. 同一 task 的 fencingToken 不得复用、回退或由 Worker 生成。
3. Worker 只能原样使用并回传执行请求中的 attemptId 和 fencingToken。
4. 令牌分配、当前 attempt、租约和执行请求 Outbox 必须在 Task Control 同一本地事务中提交。
5. Task Control 的数据库/服务端时钟是租约权威时钟；Worker 本地时间只用于日志和诊断。

### 3.3 重新分发与旧令牌失效

Task Control 回收过期执行权时，必须在一个本地事务中锁定任务，确认租约已到期，撤销旧令牌、递增 fencingToken、创建新 attempt 并写入新的执行请求 Outbox。

新执行权事务提交后，旧令牌永久失效。Worker 本地仍在运行、旧结果仍在网络中或旧消息稍后到达，都不能恢复旧执行权。

租约到期本身不自动判定已提交结果无效：如果结果接受事务先于撤销/重新分发事务完成，结果可以被接受；如果撤销/新令牌事务先提交，旧结果必须被拒绝。两个事务必须通过任务行锁/版本检查串行化，不能同时获胜。

### 3.4 结果接受规则

Task Control 收到 `task.execution.succeeded` 或 `task.execution.failed` 后，在单个本地事务中锁定任务和当前执行权，依次检查：

1. `eventId` 是否已处理；重复事件不再次产生副作用。
2. 消息 Key、信封 subject 和 Payload 中的 `taskId` 是否一致，任务是否存在。
3. `attemptId` 是否属于该 `taskId`。
4. `attemptId` 与 `fencingToken` 是否同时匹配当前未撤销执行权。
5. 当前任务状态是否仍允许接受该 attempt 的结果。

通过全部检查后，Task Control 按自己的状态机接受执行结论，并在同一事务中写入状态变化和后续 Outbox 事件。

不满足时：

- 旧 attempt/旧令牌：持久化拒绝记录，不改变任务全局状态。
- 当前状态不再接受的迟到结果：持久化迟到记录，不改变任务全局状态。
- 同一 attempt 的重复结果：相同结论只记录幂等命中；冲突结论记录冲突，不覆盖首次已接受结果。
- 身份字段不一致或无法解析：按消息格式/身份错误处理，进入可靠性治理流程。

拒绝记录、冲突记录和 Inbox 写入必须处于同一事务，避免重复投递产生重复审计或副作用。

### 3.5 执行结果不等于数据集发布

`task.execution.succeeded` 表示 Worker 报告该次执行尝试完成，Task Control 接受该 attempt 的执行结论；它不证明最终数据集已经发布或对外可见。

Worker 输出必须按 `taskId + attemptId` 隔离为不可变或暂存结果。在 Task Control 接受该 attempt 结果前，不得覆盖对外可见的最终数据集。若写入目标必须原位更新，写入端也必须校验并拒绝旧 `fencingToken`。

Doris 暂存、结果清单校验、最终发布、回滚和可见性切换协议不在本 ADR 中决定，必须由独立的数据写入/Doris 专项定义。该专项完成前，不得把成功事件当作数据已对外发布的证明。

## 4. 不在本 ADR 冻结的事项

- Task Control 完整任务状态机及状态名称。
- 执行租约时长、续租频率、最大 attempt 数和取消流程。
- Worker 执行器并发模型、资源隔离和进程终止机制。
- Doris 暂存表、发布指针、事务/版本切换、回滚和数据集可见性协议。
- Outbox/Inbox 的物理 DDL 与具体实现。
- 任务重试策略和人工重跑权限。

上述事项须由 Task Control、Worker Runtime 和数据写入专项分别定义，不能通过本 ADR 推断为已经实现。

## 5. 影响与约束

- Task Control 是唯一任务全局状态写入责任方。
- Worker 只执行和报告，不直接写入任务全局状态。
- 所有执行请求与结果事件必须携带 taskId、attemptId 和 fencingToken。
- 结果接受与执行权撤销必须通过同一任务权威存储串行化。
- Worker 输出隔离是防止旧尝试覆盖数据的必要条件；单靠结果事件校验不能撤销已发生的外部写入。
- 本 ADR 不替代数据写入专项，也不声称 Doris 发布协议已交付。

## 6. 验收条件

1. Task Control 授予新 attempt 时 fencingToken 单调递增且不可复用。
2. Worker 无法自行生成、递增或修改 fencingToken。
3. 旧 Worker 在新执行权生效后提交结果，Task Control 必须拒绝且不改变全局状态。
4. 结果接受与过期执行权回收并发时，数据库事务串行化，只能有一个合法结果。
5. 相同 eventId 重复投递不会重复迁移任务状态。
6. 同一 attempt 的相同结果幂等；冲突结果被记录但不覆盖首次接受结论。
7. 迟到结果、旧令牌结果和身份不匹配结果都有持久化审计记录。
8. Worker 输出按 taskId + attemptId 隔离；旧 attempt 无法覆盖已发布数据集。
9. 执行成功事件与数据集发布状态分离，Doris 发布协议由独立专项验收。

## 7. 评审记录

- 当前状态：Proposed，尚未批准。
- 批准人、批准日期和评审结论：待项目负责人确认。
- Task Control 状态机、租约参数和 Doris 发布协议继续独立设计。
