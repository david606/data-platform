# ADR-0007：查询执行超时与取消边界

- **状态**：Proposed（待评审批准）
- **日期**：2026-12-12
- **决策范围**：Data Service 查询执行预算、物理读取超时、取消语义、超时错误映射与资源隔离
- **相关实现**：QueryDefinition.ExecutionLimits.timeoutMillis、QueryExecutionService、PhysicalReader
- **相关决策**：[ADR-0001：首期服务间 HTTP 客户端选型](ADR-0001-http-client-selection.md)

## 1. 背景

Query Definition 已声明 timeoutMillis。执行预算已进入 Publication HTTP 客户端和 PhysicalReader SPI；JDBC 驱动超时、查询取消和 HTTP 504 仍未完成。仅使用 Future 超时或线程中断包装同步 Reader，不能证明底层 JDBC/HTTP/存储请求已经停止；调用方收到超时响应时，后台工作仍可能占用连接、线程和存储资源。

在引入真实存储 Reader 前，需要明确超时预算与底层取消责任，避免把“HTTP 已返回超时”误认为“查询已停止”。

## 2. 决策问题

1. timeoutMillis 从查询请求的哪个阶段开始计时？
2. Query Definition 尚未解析、无法读取其 timeoutMillis 时，如何限制前置解析阶段？
3. Publication/Contract 解析、Query Definition 解析、计划生成和物理读取是否共用同一预算？
4. Data Service 如何把剩余预算传递给物理 Reader？
5. 超时后如何确认底层查询已取消，避免后台任务和连接泄漏？
6. 如何区分超时、客户端断开、适配器故障与普通查询失败？

## 3. 提议决策

### 3.1 单调时钟、前置保护上限与统一执行预算

- 每次 QueryExecutionService.execute 入口处立即记录单调时钟起点；不得使用系统墙上时钟计算耗时或判断截止时间。
- **Query Definition 解析前存在一个必要的配置前置保护上限**：因为 timeoutMillis 存储在 Query Definition 内，在解析完成前服务无法读取该值。Data Service 必须提供正数的服务级最大请求时长配置，并在 Publication/Contract 解析和 Query Definition 解析期间使用该上限限制可阻塞操作。该配置尚未实现，不能假定当前服务已经具备此保护。
- Query Definition 精确解析成功后，以 execute 入口记录的单调时钟起点为基准，计算 definitionDeadline = start + timeoutMillis。不得从 Query Definition 解析完成时重新开始完整的 timeoutMillis。
- 本次查询的有效截止时间为服务级前置保护截止时间与 definitionDeadline 中较早者。由此，Query Definition timeoutMillis 覆盖从 execute 入口开始的整个同步查询流程，而服务级配置同时限制尚未解析 Definition 时的前置阶段。
- 同一有效截止时间覆盖 Published Snapshot/Contract 解析、Query Definition 解析、请求校验、逻辑计划生成和物理读取，禁止每个阶段重新获得完整超时时间。
- Query Definition 解析成功后应立即检查以入口时刻为基准计算出的截止时间；若前置解析已耗尽该预算，不得继续校验、计划或物理读取。
- 在进入每个可阻塞阶段前计算剩余预算；预算耗尽后不得启动后续阶段。
- 依赖客户端（HTTP、JDBC、Doris 等）必须将剩余预算转换为其原生请求/语句超时。仅在外层等待线程上设置超时不构成底层超时实现。
- 所有剩余时间计算应避免溢出，并明确纳秒精度与毫秒配置之间的向下取整规则；剩余预算不足一个驱动可表达的时间单位时，不得将其向上取整成更长预算。

### 3.2 Reader 截止时间契约

- 后续演进 PhysicalReader SPI，使每次读取能够获得不可变的执行截止时间/剩余预算上下文。
- Reader 必须在提交物理请求前检查预算，并将剩余时间设置到驱动或服务端支持的超时参数。
- Reader 必须在执行期间响应截止时间，使用底层驱动提供的取消能力终止查询，并在返回前完成必要的取消确认与资源回收。
- 不支持可靠超时/取消的 Reader 不得注册为生产可用适配器；不得通过通用线程池包装将其标记为具备超时保障。
- Reader 返回后，Data Service 仍须再次检查截止时间，拒绝已经超过预算的迟到结果。

### 3.3 取消与资源回收

- 超时取消由具体 Reader/驱动适配器负责执行；Data Service 负责传递截止时间、识别超时并执行统一错误映射。
- 适配器必须定义取消成功、取消失败和取消结果未知的行为。取消结果未知时，不得将连接立即归还可复用连接池；应按驱动能力隔离或废弃相关连接，并记录不含凭据和敏感 SQL 参数的诊断信息。
- 不允许把 Thread.interrupt()、Future.cancel(true) 或 HTTP 请求返回 504 单独视为底层查询已停止的证据。
- 客户端断开连接可触发取消请求，但取消确认仍由 Reader 负责；客户端断开与执行超时应保持不同的内部原因码。

### 3.4 API 错误语义

- 执行预算耗尽映射为 HTTP 504，错误码 QUERY_EXECUTION_TIMEOUT。
- 客户端取消/断开不应伪装成服务端超时；内部记录独立取消原因，具体 HTTP 响应遵循 Web 容器连接生命周期。
- 适配器无法确认取消时，仍可向调用方返回超时，但必须记录取消状态未知并执行资源隔离；不得声称物理执行已停止。
- 超时不触发 Data Service 自动重试。查询是否可安全重试由调用方基于请求幂等性和业务语义决定。

### 3.5 与 POC 的关系

- 当前 Mock Reader 可用于验证截止时间传递、预算耗尽和错误映射，但 Mock 测试不能证明 Doris/JDBC 的真实取消能力。
- Doris Reader 开发前，必须在隔离 Doris 环境验证服务端语句超时、取消确认、连接池回收、超时后资源释放及并发压力下的隔离效果。
- Doris POC Gate 0 未通过前，不连接旧生产 Doris，不执行真实 Doris 查询验证。

## 4. 不在本 ADR 冻结的事项

- Doris JDBC Driver 的具体取消 API、超时参数和版本兼容性。
- 物理读取的最大并发数、队列等待时间和全局资源配额；应由独立资源治理设计确定。
- 客户端断开时各 Web 容器和代理的具体回调行为。
- 取消失败后的连接池具体处置参数和熔断阈值。
- 是否增加独立的查询执行状态持久化；首期同步 API 不因此自动引入异步任务模型。

## 5. 验收条件

1. 同一次查询的各阶段共享一个以 execute 入口为起点的单调时钟截止时间，不得重置预算。
2. Query Definition 解析前，服务级最大请求时长能够限制 Publication/Contract 与 Definition 解析阶段。
3. Query Definition 解析后，Definition timeoutMillis 以 execute 入口时刻为基准计算；若此时预算已耗尽，不再启动后续阶段。
4. 任一阶段开始前预算已耗尽时，不再启动下一阶段。
5. Reader 能收到剩余预算，并将其传递到真实驱动/服务端。
6. 真实适配器超时后能够取消底层查询，并验证取消确认和连接资源处置。
7. Reader 迟到返回时，Data Service 不向调用方返回成功结果。
8. API 对执行超时返回 HTTP 504 和 QUERY_EXECUTION_TIMEOUT。
9. 超时不会自动重试，也不会把取消未知误记为取消成功。
10. Mock 测试与真实 Doris 验证的证据边界明确区分。

## 6. 当前实现状态与前置工作

本 ADR 仍为待评审提议。截至 2026-12-12，执行预算已贯通 Publication HTTP 客户端和 PhysicalReader SPI。这不表示查询超时与取消能力已经完成。

已落地的部分：

- 服务级前置保护上限由 `QueryExecutionTimeoutProperties` 提供，配置键为 `platform.data-service.query-execution.max-request-duration`，默认 30 秒，合法范围 1 秒到 120 秒。`application.yml` 当前没有覆盖该默认值。
- `QueryExecutionService.execute` 在入口用单调时钟创建 `QueryExecutionDeadline`。Query Definition 解析成功后用 `withMaximumDuration` 按入口时刻收紧，不从解析完成时重新计算完整 `timeoutMillis`。
- 该入口 Deadline 的同一个实例传入 `PublishedDatasetReadResolutionService`，再传入 Publication 与 Contract 两个 HTTP 客户端。两次请求都在发起前重新读取剩余纳秒；剩余为零时不发起该次 HTTP。
- 生产传输使用 JDK `HttpClient.Builder.connectTimeout` 和 Spring Framework 7.0.1 `JdkClientHttpRequestFactory.setReadTimeout`。两者都设置为该次请求开始时的剩余 `Duration`，不使用固定超时，也不把剩余预算向上取整。
- 原因链中的 `HttpTimeoutException`（含 `HttpConnectTimeoutException`）归类为 `QueryExecutionTimeoutException`。连接拒绝、DNS 失败和 HTTP 状态错误保持原异常。HTTP 404 的既有业务语义保持不变。
- 测试注入的 `RestClient` 继续绑定 `MockRestServiceServer`，动态 JDK 请求工厂只走生产传输路径。
- `PhysicalReader.read` 接收逻辑计划和经 `withMaximumDuration` 收紧后的同一份 `QueryExecutionDeadline`。`QueryExecutionService` 在 Reader 调用处不再 `start` 新预算。Reader 返回后服务仍检查这份 Deadline，拒绝迟到结果。
- `MockPhysicalReader` 在读取合成行之前检查剩余预算；耗尽时抛出 `QueryExecutionTimeoutException`，不继续按 locator 取测试数据。locator 只定位合成行，不选择连接或凭据。`PhysicalReaderRegistry` 仍只按存储引擎和 Storage Profile 标识路由。

尚未落地，不能据此宣称超时机制已经完成：

- Spring 7.0.1 的 `JdkClientHttpRequestFactory` 在内部结束读取等待。本实现没有再包一层 Future、定时器或线程中断。请求结束后关闭本次 `HttpClient` 只释放为该次预算创建的客户端，不作为底层 HTTP 请求已被取消的证据。
- 仓库没有 Doris/JDBC Reader。Deadline 已传到 Reader，只能证明 SPI 收到预算；没有配置 JDBC 连接超时或 Statement 查询超时，没有调用 `Statement.cancel`，也没有验证服务端停止执行或连接归还连接池。
- 执行超时尚未映射为 HTTP 504 和 `QUERY_EXECUTION_TIMEOUT`。该映射留待后续独立任务。
- 独立的数据集读取解析 API 不在 QueryExecution 入口预算之内。
- Doris / JDBC 的语句超时、取消确认、连接回收和资源隔离尚未验证。

本 ADR 不授权连接旧生产 Doris，也不代表 Doris Reader 已具备开发或验证条件。
