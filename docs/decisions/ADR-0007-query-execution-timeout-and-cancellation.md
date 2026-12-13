# ADR-0007：查询执行超时与取消边界

- **状态**：Proposed（第 3 轮取消上下文设计审查后仍待批准）
- **日期**：2026-12-12
- **决策范围**：Data Service 查询执行预算、前置解析限时、物理读取超时、取消语义、超时错误映射与资源隔离
- **相关实现**：QueryDefinition.ExecutionLimits.timeoutMillis、QueryExecutionDeadline、QueryExecutionService、PhysicalReader
- **相关决策**：[ADR-0001：首期服务间 HTTP 客户端选型](ADR-0001-http-client-selection.md)

## 1. 背景

Query Definition 已声明 `timeoutMillis`。查询执行预算已从 `QueryExecutionService.execute` 入口创建，并传入 Publication/Contract HTTP 客户端和 PhysicalReader SPI；但预算传递不等于所有同步阶段都能被硬性终止。

当前仍有以下实现缺口：

- Query Definition 精确解析已将 Deadline 传入 Resolver/Repository，并在 JDBC Statement 上按剩余整秒数设置 query timeout；不足一秒时拒绝启动 SQL。该机制不限制连接池取连接等待，也尚未证明驱动超时后的服务端取消和连接回收。
- Hikari `connection-timeout` 只约束从连接池获取连接的等待，不等于 SQL 执行超时。
- 当前仓库没有 Doris/JDBC PhysicalReader，无法证明真实物理查询的驱动超时、取消确认或连接安全回收。
- `QueryExecutionController` 已将 `QueryExecutionTimeoutException` 映射为 HTTP 504 和 `QUERY_EXECUTION_TIMEOUT`；HTTP Flow 测试进一步验证 Definition JDBC 超时经真实 Service 归一化后到达 Controller。

仅使用 Future 超时或线程中断包装同步 Reader，不能证明底层 JDBC/HTTP/存储请求已经停止；调用方收到超时响应时，后台工作仍可能占用连接、线程和存储资源。

本 ADR 需要明确统一预算、各阶段的原生超时责任、取消与资源回收责任，以及对外错误语义。当前实现状态与设计目标必须分开描述。

## 2. 决策问题

1. `timeoutMillis` 从查询请求的哪个阶段开始计时？
2. Query Definition 尚未解析、无法读取其 `timeoutMillis` 时，如何限制前置解析阶段？
3. Publication/Contract 解析、Query Definition 解析、请求校验、计划生成和物理读取是否共用同一预算？
4. 如何将剩余预算传递到各阶段的原生客户端，而不是只在阶段前后检查？
5. 超时后如何确认底层查询已取消，避免后台任务和连接泄漏？
6. 如何区分超时、客户端断开、适配器故障与普通查询失败？
7. 对不支持可靠超时/取消的依赖或 Reader，如何限制其生产准入？

## 3. 提议决策

### 3.1 单调时钟、前置保护上限与统一执行预算

- 每次 `QueryExecutionService.execute` 入口处立即记录单调时钟起点；不得使用系统墙上时钟计算耗时或判断截止时间。
- Data Service 必须配置正数的服务级最大请求时长，作为 Query Definition 尚未解析时的前置预算上限。当前配置为 `platform.data-service.query-execution.max-request-duration`，默认 30 秒，允许范围 1 秒至 120 秒。
- Query Definition 精确解析成功后，以 execute 入口记录的单调时钟起点为基准，计算 Definition timeout 对应的有效预算；不得从 Definition 解析完成时重新开始完整的 `timeoutMillis`。
- 本次查询的有效预算不得超过服务级前置上限与 Definition `timeoutMillis` 中较短者。同一预算概念覆盖 Published Snapshot/Contract 解析、Query Definition 解析、请求校验、逻辑计划生成和物理读取，禁止每个阶段重新获得完整超时时间。
- 在进入每个可阻塞阶段前计算剩余预算；预算耗尽后不得启动后续阶段。
- **阶段前后检查不等于阶段内硬超时**：每个可能阻塞的 HTTP、JDBC 或物理存储调用，必须把剩余预算转换为该客户端/驱动支持的原生超时。若当前阶段尚未实现原生超时，服务只能在调用返回后发现预算已耗尽，不能声称调用已在预算内终止。
- Query Definition Repository 读取已纳入预算传递：Service 将入口 Deadline 传给 Resolver/Repository。Hikari `connection-timeout` 是连接池级固定等待上限，不能按单次请求动态修改；Repository 在借连接前保守预留完整连接等待上限（默认 1 秒）及至少一秒 JDBC 查询预算，预算不足时不启动连接获取。连接取得并创建 Statement 后，再按实际剩余整秒数向下取整设置 `Statement.setQueryTimeout`；不足一秒时不启动 SQL。该准入策略不等于动态中断连接池等待，也可能拒绝本可立即取得连接的请求。
- 所有剩余时间计算应避免溢出，并明确纳秒精度与毫秒配置之间的向下取整规则；剩余预算不足一个驱动可表达的时间单位时，不得将其向上取整成更长预算。
- Definition timeout 在解析成功后按入口时刻收紧预算；如果解析耗时已经耗尽有效预算，不得继续校验、计划或物理读取。

### 3.2 Reader 截止时间契约

- `PhysicalReader.read` 接收逻辑计划和从 execute 入口创建、经 Definition timeout 收紧后的 `QueryExecutionDeadline`。Reader 不得重新创建预算或重开完整时长。
- Reader 必须在创建连接或提交物理请求前检查预算；预算耗尽时不得访问存储。
- Reader 必须把剩余预算设置到驱动或服务端支持的原生超时参数，并在执行期间使用底层驱动提供的取消能力响应截止时间。
- Reader 必须在返回前处理取消结果并完成必要的资源回收。
- 不支持可靠超时/取消的 Reader 不得注册为生产可用适配器；不得通过通用线程池包装、`Future.cancel(true)` 或线程中断将其标记为具备超时保障。
- Reader 返回后，Data Service 仍须再次检查 Deadline，拒绝已经超过预算的迟到结果。
- Deadline 已传递、驱动超时已设置、取消 API 已调用、取消已确认、服务端执行已停止、连接已安全回收是不同证据等级，不得互相替代。

### 3.3 取消与资源回收

- 超时取消由具体 Reader/驱动适配器负责执行；Data Service 负责传递截止时间、识别超时并执行统一错误映射。
- 适配器必须定义取消成功、取消失败和取消结果未知的行为。取消结果未知时，不得将连接立即归还可复用连接池；应按驱动能力隔离或废弃相关连接，并记录不含凭据和敏感 SQL 参数的诊断信息。
- 不允许把 `Thread.interrupt()`、`Future.cancel(true)` 或 HTTP 请求返回 504 单独视为底层查询已停止的证据。
- 客户端断开连接可触发取消请求，但取消确认仍由 Reader 负责；客户端断开与执行超时应保持不同的内部原因码。
- 取消状态未知时可以向调用方返回超时，但必须记录取消状态未知并执行资源隔离；不得声称物理执行已停止。

### 3.4 API 错误语义

- 执行预算耗尽映射为 HTTP 504，错误码 `QUERY_EXECUTION_TIMEOUT`。
- 客户端取消/断开不应伪装成服务端超时；内部记录独立取消原因，具体 HTTP 响应遵循 Web 容器连接生命周期。
- 超时不触发 Data Service 自动重试。查询是否可安全重试由调用方基于请求幂等性和业务语义决定。
- HTTP 504 只表示服务端未能在约定预算内完成请求，不代表底层查询已停止；底层取消状态必须独立记录。

### 3.5 与 POC 的关系

- Mock Reader 可用于验证 Deadline 传递、预算耗尽、迟到结果拒绝和 API 错误映射，但 Mock 测试不能证明 JDBC/Doris 的真实超时或取消能力。
- Doris Reader 开发前，必须在隔离 Doris 环境验证服务端语句超时、取消确认、连接池回收、超时后资源释放及并发压力下的隔离效果。
- Doris POC Gate 0 未通过前，不连接旧生产 Doris，不执行真实 Doris 查询验证。
- 真实 Doris/JDBC 验证必须记录驱动与服务端版本、超时配置、取消调用结果、服务端停止执行证据、连接处置结果；不得只以客户端收到超时异常作为验收结论。

### 3.6 查询取消上下文与原因语义（第 3 轮设计审查）

取消上下文与 Deadline 分离。Deadline 只表达预算及其剩余时间；取消上下文表达一次执行是否收到取消请求及其原因。不得把 Deadline 本身改造成可变取消令牌，也不得让 Reader 根据 HTTP 异常自行推断客户端是否断开。

已增加独立的 QueryCancellationContext 和 QueryCancellationReason：

- EXECUTION_TIMEOUT：执行预算耗尽后由执行协调层发出的取消请求。
- CLIENT_DISCONNECTED：只有 HTTP/Servlet 生命周期适配层获得足够可信的断开信号时才能使用；不得把任意 IOException、响应已提交或异步请求完成事件直接等同于客户端断开。
- CALLER_CANCELLED：为后续平台内部调用方主动取消预留的原因；当前没有对应调用入口，不代表该能力已实现。

取消上下文应遵循以下契约：

1. 每次查询执行创建独立上下文，并沿执行链路传递；不得跨请求共享。
2. 取消请求是线程安全且幂等的。第一次成功写入的取消原因成为稳定原因，后续重复请求不得覆盖它。
3. 上下文只表达取消请求，不表达驱动取消已调用、取消已确认、服务端执行已停止或资源已安全回收。上述状态必须由具体 Reader/驱动适配器分别提供证据。
4. 执行协调层在阶段边界检查取消状态；取消已请求时不得启动后续阶段。预算耗尽时应先尝试以 EXECUTION_TIMEOUT 记录取消意图，再按既有超时异常语义终止协调流程。
5. Reader SPI 已演进为同时接收 QueryExecutionDeadline 与 QueryCancellationContext。Reader 必须在启动物理访问前检查二者，并在执行期间按驱动能力响应取消；无法确认取消结果时不得将资源标记为可安全复用。当前 Mock Reader 仅检查取消请求，不具备驱动取消能力。
6. HTTP 适配层只负责提供可信的取消信号，不直接调用 JDBC Statement.cancel，也不承担判断数据库端取消是否成功的责任。

建议的原因优先级不是跨原因覆盖规则：先到先记录。例如 Deadline 已先触发并记录 EXECUTION_TIMEOUT，之后才观察到连接断开时，不能把本次执行原因改写为 CLIENT_DISCONNECTED。若连接断开先被可靠观察到，则保留 CLIENT_DISCONNECTED；响应可能已不可写，不应尝试把它映射成 504。

当前 Data Service 使用同步 Spring MVC Controller，尚无异步请求生命周期接入，也没有可靠的执行期间客户端断开回调。因此本轮只确定取消上下文的领域边界，不批准任何“同步 Controller 可实时检测断开”的假设。是否采用 Servlet 异步请求，必须先通过实际容器集成测试证明回调语义、线程切换、超时与完成事件边界，再单独评审；不得仅为引入取消上下文而整体改造为异步模型。

当前已实现独立取消上下文类型、首次原因保留、执行阶段边界检查及 Reader SPI 传递；Mock Reader 会在合成数据处理边界检查取消状态。该实现不代表客户端断开信号接入、真实驱动取消、服务端停止执行或资源回收已实现。HTTP 断开信号接入仍作为独立后续工作，不应伪造来源。

## 4. 尚待明确的设计与准入问题

以下问题尚未形成足以冻结的完整决策，因此本 ADR 当前保持 Proposed：

1. **Query Definition MySQL 查询的完整预算边界**：Deadline 已从 Service 传到 Resolver/Repository。Repository 按 Hikari `connection-timeout` 配置，在借连接前预留完整连接等待上限（默认 1 秒）及至少一秒 JDBC 查询预算；预算不足时拒绝启动连接获取。连接取得并创建 Statement 后，按剩余整秒数设置 query timeout；`SQLTimeoutException` / Spring `QueryTimeoutException` 已归类为执行超时。该策略是保守准入，不会动态缩短 Hikari 的等待时间；驱动取消确认和连接安全回收仍需验证。
2. **取消未知时的连接处置契约**：原则上不得立即复用连接，但具体 JDBC 驱动、连接池及 Doris 行为需要隔离 POC 证据支持。
3. **真实 Reader 的生产准入证据**：必须定义哪些驱动能力和验证证据足以证明超时、取消与连接回收可靠，不能仅凭 SPI 接收 Deadline 放行。
4. **客户端断开取消信号来源**：同步 Spring MVC 当前没有已实现的执行期间断开回调。需通过实际 Servlet 容器集成测试评估异步请求生命周期事件是否足够可靠；不得将任意 I/O 异常或 onComplete 直接视为断开。
5. **取消上下文与 Reader SPI 演进**：已实现独立 QueryCancellationContext、原因先到先记录、阶段边界检查及 Reader SPI 传递；仍需评审实现与测试证据。取消请求与取消确认仍严格分离。

以下具体事项不在本 ADR 冻结：Doris JDBC Driver 的具体取消 API、驱动版本兼容矩阵、最大物理读取并发数、队列等待时间、全局资源配额、取消失败后的连接池参数与熔断阈值，以及是否引入独立查询执行状态持久化。

## 5. 验收条件与当前状态

| # | 验收条件 | 当前状态 | 证据边界 / 后续要求 |
|---|---|---|---|
| 1 | 同一次查询使用以 execute 入口为起点的单调时钟预算，不重置预算 | 部分完成 | Service 创建入口 Deadline；Publication/Contract HTTP、Definition Resolver/Repository 和 Reader 接收预算。JDBC Statement 设置整秒查询超时；连接池等待与 SQL 执行仍是两个独立阶段。 |
| 2 | Definition 解析前的服务级上限能限制前置阻塞操作 | 部分完成 | 配置默认 30 秒、范围 1～120 秒；Publication/Contract HTTP 按剩余预算设置传输超时；Definition JDBC Statement 按剩余整秒数设置 query timeout。不足一秒时拒绝启动 SQL；连接池取连接等待仍由独立连接池配置控制。 |
| 3 | Definition timeout 从 execute 入口时刻起算，解析后收紧预算 | 已完成（代码/测试范围） | `withMaximumDuration` 保留入口时刻；预算耗尽时后续阶段不应继续。 |
| 4 | 阶段开始前预算耗尽时，不再启动下一阶段 | 部分完成 | Service 在主要阶段边界检查预算；同步阶段内部尚未实现的原生超时不能被阶段边界检查中断。 |
| 5 | Reader 收到收紧后的 Deadline，并传递到真实驱动/服务端 | 部分完成 | PhysicalReader SPI 已接收 Deadline，Mock Reader 在读取前检查。仓库没有真实 Doris/JDBC Reader，驱动/服务端传递待验证。 |
| 6 | 真实适配器超时后取消底层查询，并验证取消确认和连接资源处置 | 未完成 / 待真实 Doris POC 验证 | 当前没有 Doris/JDBC Reader；没有 Statement query timeout、Statement.cancel、取消确认或连接安全回收证据。 |
| 7 | Reader 迟到返回时，Data Service 不返回成功结果 | 已完成（代码/测试范围） | Reader 返回后 Service 再次检查 Deadline；Mock/确定性测试不能证明底层任务已经停止。 |
| 8 | API 执行超时返回 HTTP 504 和 QUERY_EXECUTION_TIMEOUT | 已完成（代码/HTTP Flow 测试范围） | Controller 映射统一超时异常；HTTP Flow 测试覆盖 Definition JDBC、Published Snapshot HTTP 和 Dataset Read Contract HTTP 超时经真实 Service 归一化后返回 504。传输层使用确定性替身注入超时原因，不证明真实网络请求已取消。 |
| 9 | 超时不自动重试，取消未知不误记为取消成功 | 部分完成 / 待验证 | ADR 已规定语义；真实适配器的取消状态记录、资源隔离及无自动重试行为仍需测试。 |
| 10 | Mock 测试与真实 Doris 验证的证据边界明确 | 已完成（文档约束） | 本 ADR 明确区分 Deadline 传递、驱动超时、取消调用、取消确认、服务端停止和连接回收；真实 Doris 证据仍待 POC。 |

状态说明：
- **已完成（代码/测试范围）**仅表示当前代码和对应自动化测试覆盖了所述边界，不代表生产级端到端能力完成。
- **部分完成**表示存在代码实现，但仍有关键阶段或真实驱动能力未覆盖。
- **待真实 Doris POC 验证**必须在隔离环境完成，不得使用旧生产 Doris。
- 本表状态随代码与测试证据变化更新；不得仅因文档要求已写明而把实现验收标为完成。

## 6. 当前实现状态与证据

截至 2026-12-13，当前代码实现情况如下。

### 6.1 已实现

- 服务级预算配置由 `QueryExecutionTimeoutProperties` 提供，配置键为 `platform.data-service.query-execution.max-request-duration`，默认 30 秒，合法范围 1 秒到 120 秒。Data Service 的 `application.yml` 未覆盖该默认值。
- `QueryExecutionService.execute` 在入口使用单调时钟创建 `QueryExecutionDeadline`。Query Definition 解析成功后使用 `withMaximumDuration` 按入口时刻收紧预算，不从解析完成时重新开始完整 `timeoutMillis`。
- Query Definition 精确解析将入口 Deadline 传入 Resolver/Repository；Repository 在获取连接前检查剩余预算，并在创建 JDBC Statement 后再次计算剩余时间，按整秒向下取整设置 `Statement.setQueryTimeout`。不足一秒时拒绝启动 SQL。
- Repository Deadline 自动化测试覆盖了 Statement 创建后重新计算预算并向下取整（例如剩余 2.9 秒设置为 2 秒）、连接池获取失败但预算仍有剩余时保留资源获取异常、JDBC 超时原因链归类、连接等待期间预算耗尽的超时归类，以及 Statement 配置失败时关闭资源并保留 suppressed exception。Spring 集成测试还验证实际 Hikari DataSource 的 `connection-timeout` 与 Repository 注入值均为 1000ms。上述 Mockito 用例验证 Repository 的控制流和异常语义；Hikari 集成用例验证配置装配，不等同于真实连接池耗尽压力测试或真实驱动取消测试。
- Publication Snapshot 与 Contract 解析共用入口 Deadline。两次 HTTP 请求分别在发起前读取剩余预算；预算耗尽时不发起对应请求。
- Publication/Contract 生产 HTTP 传输使用 JDK `HttpClient.Builder.connectTimeout` 和 Spring Framework 7.0.1 `JdkClientHttpRequestFactory.setReadTimeout`，按请求开始时的剩余预算设置超时。每次请求结束后发起非阻塞客户端关闭；若客户端尚未终止则调用 `shutdownNow()`，不在请求线程等待清理，以免在 Deadline 耗尽后再叠加固定等待。JDK 文档将 `shutdownNow()` 定义为尽力立即关闭，不保证正在执行的操作一定终止，因此这不是远端请求取消或资源回收完成的证据。
- 原因链中的 `HttpTimeoutException`（包括 `HttpConnectTimeoutException`）归类为 `QueryExecutionTimeoutException`；连接拒绝、DNS 失败和 HTTP 状态错误保持原异常。HTTP 404 的既有业务语义保持不变。
- 测试注入的 `RestClient` 继续绑定 `MockRestServiceServer`；动态 JDK 请求工厂用于生产传输路径。
- `PhysicalReader.read` 接收逻辑计划和经 Definition timeout 收紧后的 Deadline。Service 不在 Reader 调用处重新创建预算。
- `MockPhysicalReader` 在读取合成行之前检查预算；耗尽时抛出 `QueryExecutionTimeoutException`，不继续按 locator 取测试数据。locator 只定位合成数据，不选择连接或凭据。
- Reader 返回后 Service 再次检查 Deadline，拒绝迟到结果。Reader Registry 仍只按存储引擎和 Storage Profile 标识路由。

### 6.2 尚未实现或尚无证据

- **Query Definition MySQL 查询仍未形成完整的端到端硬超时**：Resolver/Repository 已接收 Deadline。Repository 在借连接前按 Hikari `connection-timeout` 预留完整连接等待上限（默认 1 秒）和至少一秒 JDBC 查询预算；不足时拒绝启动连接获取。连接取得并创建 Statement 后，再按实际剩余整秒数设置 query timeout。但这只是保守准入，不能动态缩短 Hikari 等待；Statement 创建开销仍可能进一步消耗预算，且 JDBC 驱动超时不等于服务端执行停止或连接已安全回收。
- Data Service `application.yml` 中的 Hikari `connection-timeout: 1000` 是连接池借出连接的最长等待配置，单位毫秒；它不是 SQL 执行超时。Repository 读取该配置并预留完整等待窗口，不修改连接池全局参数。
- 仓库没有 Doris/JDBC PhysicalReader；没有配置 Doris JDBC 连接超时或 Statement 查询超时，没有调用 `Statement.cancel`，也没有服务端停止执行或连接安全回收的证据。
- HTTP 504 和 `QUERY_EXECUTION_TIMEOUT` 已实现，并由 Definition JDBC、Published Snapshot HTTP、Dataset Read Contract HTTP 三条 HTTP Flow 测试覆盖；这些测试不证明底层请求已取消。
- JDK HTTP 客户端清理已改为非阻塞关闭：请求线程发起 `shutdown()`，若尚未终止则发起 `shutdownNow()`，不等待客户端终止。该行为避免清理等待继续拉长 API 响应，但 JDK 仅承诺尽力关闭，不保证正在执行的操作一定终止；后台资源最终释放仍需运行时验证。
- 同步请求校验、计划生成和其他同步阶段的阶段前后 Deadline 检查，不等于阶段内可中断；需要按实际阻塞风险决定是否需要原生限时。
- 独立的数据集读取解析 API 不在 QueryExecution 入口预算之内。
- 本 ADR 不授权连接旧生产 Doris，也不代表 Doris Reader 已具备开发或验证条件。

## 6.3 本轮 CI 验证证据（2026-12-12）

- 提交：`011ee8083c5e79d569967805855427fe4ff918d9`（`test(data-service): strengthen query definition JDBC deadline coverage`）。
- GitHub Actions：[#619](https://github.com/david606/data-platform/actions/runs/48989589093)，Job `verify` 结果为 success。
- CI 在 Java 21 环境完成 Compose 配置校验、MySQL 启动与健康检查、Platform Management/Data Service 数据库初始化、Kafka 与 Task Execution Topic 初始化、Maven Reactor 验证，以及 Nacos 和全部服务启动后的健康检查、注册/注销和 Task Control → Worker Runtime 执行结果验收。
- 本轮新增测试覆盖 Repository 的 JDBC Deadline 预算计算、超时异常分类、Statement 清理异常保留，以及 Hikari 配置装配一致性。
- CI 通过只证明上述自动化测试和当前集成链路通过；不证明生产并发下连接池容量合理，不证明连接池耗尽时底层等待可被单次请求 Deadline 中断，也不证明 JDBC 驱动已取消服务端 SQL 或连接已安全回收。



### 6.4 HTTP 504 映射与请求链路验证（2026-12-12）

- 实现提交：`29110f7677caba42dfc2a9f75d9f401b63795e4f`（`feat(data-service): map query execution timeout to HTTP 504`）。
- Controller 将统一的 `QueryExecutionTimeoutException` 映射为 HTTP 504，错误码为 `QUERY_EXECUTION_TIMEOUT`；响应不暴露底层异常信息，也不声称底层查询已取消。
- GitHub Actions：[#621](https://github.com/david606/data-platform/actions/runs/48991527578)，Job `verify` 结果为 success；Compose、Maven Reactor、服务健康、Nacos 注册/注销及 Task Control → Worker Runtime 集成链路通过。
- HTTP Flow 测试通过真实 `QueryExecutionService` 和真实 Publication/Contract 客户端，分别覆盖 Published Snapshot 请求超时、Snapshot 成功后 Contract 请求超时，验证两条路径均归一化为 504。测试传输端口以确定性替身注入 `ResourceAccessException` / `HttpTimeoutException` 原因链；另验证连接拒绝类非超时异常不会被错误归类为执行超时。
- 该替身测试验证客户端、服务和 Controller 之间的异常映射，不验证 JDK 网络栈的真实连接/读取超时行为，也不证明底层 HTTP 请求已取消；更不证明 Doris 查询取消或连接安全回收。


### 6.10 Query Definition MySQL 连接池繁忙与恢复验证（2026-12-13）

- 测试提交：`a8e600407d3d6cbb5d45a05fd9207f550601345b`（`test(data-service): align isolated pool validation timeout`）。
- 新增隔离连接池测试，复用 CI 专用 MySQL 的连接参数，创建独立 HikariCP 池，最大连接数为 1、连接等待上限为 500ms；测试不连接生产数据库，也不修改应用生产连接池配置。
- 预算不足场景：先占满唯一连接，再以 1400ms Deadline 调用 Repository。当前预算准入策略要求剩余预算严格大于连接池固定等待上限与 1000ms JDBC 预留之和，因此该请求应在借连接前快速抛出 `QueryDefinitionLookupTimeoutException`；测试断言耗时小于 200ms、活动连接仍为 1 且没有等待连接的线程。
- 预算充足场景：持有唯一连接，以 5 秒 Deadline 发起查询。测试验证 Repository 不把 Hikari 固定等待超时误分类为请求 Deadline 超时，连接获取失败按资源获取异常返回；等待时间落在测试允许区间内，Deadline 尚未耗尽。归还占用连接后再次查询成功完成空结果解析，连接池活动连接数回到 0。
- GitHub Actions：[#644](https://github.com/david606/data-platform/actions/runs/49058911397)，Job `verify` 结果为 success。CI 完成 MySQL 启动与健康检查、数据库初始化、Kafka Topic 初始化、Maven Reactor 验证、Nacos/服务健康检查及 Task Control → Worker Runtime 集成验收。
- 证据边界：该测试证明当前 Repository 预算门禁可在连接池借用前拒绝预算不足的请求，并验证 Hikari 固定等待上限、资源失败分类和连接归还后的池恢复；不证明 Hikari 等待可被单次请求 Deadline 动态中断，不证明生产连接池容量配置合理，也不证明 JDBC Statement 超时后数据库服务端停止执行或连接已安全回收。

本轮结论：**Query Definition MySQL 连接池繁忙与连接归还后的恢复行为已在隔离 CI MySQL/HikariCP 场景通过自动化验证。请求级取消、驱动取消确认及超时后的连接安全回收仍未验证。**


### 6.11 QueryExecutionCancelledException 的 API 边界审查（2026-12-13）

本轮对当前 Query Execution Controller、执行协调层、取消上下文及其测试进行静态审查，结论如下：

- `QueryExecutionController` 目前只显式映射执行超时、请求校验失败、资源/定义不存在、契约冲突、Reader 不可用及 Reader 契约违反；没有为 `QueryExecutionCancelledException` 定义 HTTP 状态码或 API 错误码。
- `QueryExecutionService` 在阶段边界发现取消上下文已有原因时抛出 `QueryExecutionCancelledException`。当前执行入口创建全新的取消上下文；执行超时由独立的 `QueryExecutionTimeoutException` 路径处理，不应把两类异常合并。
- 当前生产链路没有可信的客户端断开事件适配器，也没有调用方主动取消接口。现有取消测试由测试 Reader 直接写入 `CLIENT_DISCONNECTED`，只验证协调层能够拒绝迟到结果，不证明真实客户端断开已接入。
- 因为当前没有可实施的取消来源和调用方协议，不新增 409、499、503 或 504 映射。尤其不能将通用取消映射为 504；504 专用于执行预算耗尽。
- 若 `QueryExecutionCancelledException` 在当前同步 Controller 中意外穿透，Spring 默认异常处理通常会按未处理服务端异常返回 500。该行为只是当前未定义路径的默认兜底，不构成正式的取消 API 契约；不能向调用方承诺 500 表示“取消成功”，也不能把它解释为底层操作已停止。
- 客户端已断开时通常不存在可用响应通道；服务端主动取消则必须先定义可验证的取消请求来源、身份/权限、幂等标识、执行关联方式、响应可写性及调用方可观察语义。只有这些契约明确后，才能决定是同步响应错误、独立取消资源/端点，还是仅记录内部终止状态。
- Reader 不得仅因捕获普通 I/O 异常或写响应失败就自行设置 `CLIENT_DISCONNECTED`；取消原因必须来自可信适配器。当前 `CALLER_CANCELLED` 仅是扩展枚举值，不代表已存在调用方取消 API。

本轮结论：**保持超时 504 与取消异常分离；当前不定义通用取消 HTTP 映射，不接入客户端断开或调用方取消 API。取消 API 契约属于后续独立设计项。**


### 6.12 ADR-0007 第三轮实现整体审查（2026-12-13）

审查范围：查询执行入口、Deadline 实现与传播、Publication HTTP 客户端、Query Definition JDBC Repository、Controller 异常映射、PhysicalReader SPI/Registry/Mock Reader，以及现有单元与集成测试。审查基于当前分支代码静态核验；未连接生产数据库或 Doris，未执行生产查询。

| 审查主题 | 结论 | 证据与边界 |
|---|---|---|
| Deadline 创建与单调时钟 | PASS | execute 入口先创建预算；使用 `System.nanoTime()`；收紧 Definition timeout 时保留入口起点与同一时钟，不重启完整预算。配置的前置保护上限为 1–120 秒。 |
| Deadline 跨阶段传播 | PASS | Published Snapshot、Read Contract、Query Definition JDBC 与 PhysicalReader 收到同一入口预算或其收紧版本；解析、校验、规划、Reader 选择及结果校验的关键边界均有状态检查。 |
| Publication HTTP 超时配置 | PASS（实现级） | 每次预算请求按当前剩余时间配置 JDK connect/read timeout；仅识别 `HttpTimeoutException` 原因链为执行超时，普通连接拒绝/DNS/I/O 错误保留原分类。真实网络取消和远端操作停止未获证明。 |
| Query Definition JDBC 预算 | PASS（当前边界） | 借连接前预留 Hikari 固定等待上限及至少 1 秒 JDBC 预算；Statement 创建后重算整秒 timeout；CI 已验证连接池繁忙提前拒绝、固定等待和归还连接后的恢复。没有验证真实 JDBC 超时后的服务端停止与连接安全回收。 |
| Reader SPI 取消传播 | PASS（接口/协调层） | Deadline 与 Cancellation Context 传入 Reader；Reader 返回后及结果校验后再次检查状态；取消原因首次写入优先。当前只有 Mock Reader，没有真实 Doris/JDBC Reader。 |
| Mock Reader 执行期间 Deadline 检查 | PASS（Mock 实现/测试范围） | 提交 `d10864ce1d9403e7ac346ece4742b5a4ed70cdab` 在成员处理、行过滤、过滤条件、排序比较及投影边界统一检查 Deadline 与取消上下文；新增可控单调时钟测试验证扫描期间预算耗尽后停止处理。GitHub Actions [#648](https://github.com/david606/data-platform/actions/runs/49065023967) success。该证据仅覆盖 Mock Reader，不代表真实 JDBC/Doris Reader 的驱动超时、取消确认或资源回收。 |
| Controller 超时与取消 API | PASS（当前契约） | 超时单独映射 HTTP 504 / `QUERY_EXECUTION_TIMEOUT`；取消异常没有正式 HTTP 映射，且当前没有可信客户端断开或调用方取消来源。不得将取消混为 504；默认 500 只是未处理异常兜底。 |
| 真实驱动取消与资源回收 | BLOCKED | 当前没有真实 Doris/JDBC PhysicalReader，也没有 Statement.cancel、驱动取消确认、服务端停止执行、超时后连接处置和客户端断开后 Reader 取消的端到端证据。Doris POC Gate 未通过前不得连接旧生产 Doris。 |

**本轮审查结论**：执行入口预算、跨阶段传递、HTTP/JDBC 预算应用、协调层结果拒绝机制，以及 Mock Reader 执行期间的 Deadline 检查，在当前实现范围内具备代码与 CI 证据。Mock Reader 的循环检查 GAP 已由提交 `d10864ce1d9403e7ac346ece4742b5a4ed70cdab` 修复，并经 GitHub Actions [#648](https://github.com/david606/data-platform/actions/runs/49065023967) 验证通过。真实驱动取消与资源回收仍为 BLOCKED。ADR-0007 保持 Proposed，不得宣称查询超时与取消整体完成。

**下一步**：进入 Doris POC Gate 审查，核验隔离环境、配置隔离、连接目标保护、数据与凭据边界、验证范围及 Gate 放行证据。Gate 0 未通过前不得连接旧生产 Doris，也不得执行生产 DDL、写入、压测或清理。Mock Reader 的修复不得作为真实 Doris 驱动取消证据。

## 7. 批准与后续工作

本 ADR 当前保持 **Proposed**。第 2 轮审查确认了统一预算、Reader 责任、取消证据分级和 API 错误语义的目标方向，但 Query Definition JDBC 查询的原生限时与取消未知时的资源处置仍存在待明确的设计问题，尚不满足批准条件。

批准前至少需要：
1. 评审已实现的 Query Definition Repository Deadline 传递和 JDBC Statement 超时契约，并明确连接池取连接等待如何纳入请求预算。
2. 明确真实 Reader 的生产准入条件，以及取消未知时连接隔离/废弃的最低要求。
3. 对客户端断开与服务端执行超时的责任边界形成可实施约定。
4. 复核已实现的取消上下文幂等、原因保留、阶段边界检查和 Reader SPI 传递测试；客户端断开与驱动取消仍需独立验证。

后续实现顺序建议：
1. Query Definition MySQL 连接池繁忙与连接归还后的恢复行为已在隔离 CI 场景验证（见 6.10）；仍未证明连接池等待可被单次请求 Deadline 动态中断，也未证明 JDBC 超时后的驱动取消、服务端停止执行或连接安全回收。
2. 取消上下文、原因枚举、阶段边界和 Reader SPI 传递已实现；取消异常当前不属于 HTTP API 契约（见 6.11）。未来若增加可信取消来源或调用方取消能力，先单独定义请求来源、授权、幂等、执行关联及响应语义，再决定 API 映射。
3. Servlet Async 生命周期已完成独立容器实验；当前 Tomcat 实验未证明客户端断开可在 Reader 执行期间及时到达。保持同步 Controller，不接入 `CLIENT_DISCONNECTED`；若未来更换容器、连接器或执行模型，再针对实际部署配置重新验证。
4. 在 Doris POC Gate 明确允许的隔离环境中，开发并验证 Doris/JDBC Reader 的连接超时、语句超时、取消确认、取消未知时的连接隔离及资源回收。Gate 未通过前不得连接旧生产 Doris。
5. 汇总真实驱动、服务端停止执行和连接处置证据，完成端到端预算与资源释放验收后，再评审本 ADR 的批准状态。

**在上述条件满足前，不得宣称查询超时与取消机制整体完成。**


### 6.5 JDK HTTP transport 与完整 CI 验证证据（2026-12-12）

- 非阻塞客户端清理实现提交：`acc4d3cf60f7a900635dbc6655cf89706c4b7f1d`（`fix(data-service): avoid blocking on HTTP client cleanup`）。请求完成后调用 `shutdown()`，客户端尚未终止时调用 `shutdownNow()`，不在请求线程调用 `awaitTermination()`。该实现只避免同步等待，不构成底层 HTTP 请求取消或资源最终回收的证明。
- 随后的语法修复提交：`321be8e24a43db0cc8fd803e231114526f80fadc`（`fix(data-service): remove extra transport class brace`）。
- 测试编译修复提交：`204ba8ff00657764b57989839a0ee1a8ed60dfdb`（`fix(data-service): declare HTTP cleanup test interruption`）。
- GitHub Actions：[#626](https://github.com/david606/data-platform/actions/runs/48998381664)，Job `verify` 结果为 success。
- CI 日志确认 Data Service 测试共 126 项，全部通过；其中 `JdkPublicationHttpTransportTest` 的 6 项测试全部通过。测试覆盖本次客户端关闭不等待、按剩余预算设置 connect/read timeout、真实本地 Socket 读取超时异常分类、连接拒绝区分，以及 HTTP 500/404 语义保持。
- 同一 CI 还完成 Compose 配置校验、MySQL/Kafka 初始化、Maven Reactor、Nacos 和全部服务健康检查、注册/注销，以及 Task Control → Worker Runtime 执行结果验收。
- 以上结果是隔离 CI 环境中的自动化证据，不证明 HTTP 底层交换一定停止，也不证明真实 Doris 查询取消、服务端停止执行或 JDBC 连接安全回收。


### 6.6 取消原因优先级与结果返回边界（2026-12-13）

- 审查修复提交：`26a47e1cf1d70c72ddf2b2521282ee1354d83011`（`fix(data-service): preserve first query cancellation reason`）。
- `QueryCancellationContext` 采用首次成功写入优先策略；执行协调层在阶段边界先检查已记录的取消原因，再检查 Deadline。这样当客户端断开等取消原因先被可信来源记录、随后预算也耗尽时，不会把先发生的取消原因改写成超时。
- 新增确定性测试：Reader 先记录 `CLIENT_DISCONNECTED`，再推进测试单调时钟使 Deadline 耗尽并返回结果；Service 必须抛出携带原始 `CLIENT_DISCONNECTED` 原因的取消异常。
- GitHub Actions：[#49052137829](https://github.com/david606/data-platform/actions/runs/49052137829)，Job `verify` 结果为 success。CI 覆盖 Compose 配置、MySQL、Kafka、Maven Reactor、Nacos/服务健康与 Task Control → Worker Runtime 集成验收。
- 后续审查发现，Reader 返回后的结果校验也是同步工作阶段。本轮在校验后、构造成功响应前增加最后一次执行状态检查。该检查只能拒绝检查时已经观察到的取消或超时，不能消除检查之后发生的并发取消竞态，也不能证明底层 Reader/驱动已停止。
- 当前 `CLIENT_DISCONNECTED` 仍没有 HTTP/Servlet 生命周期信号接入；测试通过直接操作取消上下文模拟已收到的信号，不代表真实网络断开检测已实现。
- `QueryExecutionCancelledException` 暂不映射为 HTTP 504。超时和取消是不同语义；在可信取消来源、响应可写性及 API 取消契约明确前，不新增可能误导调用方的状态码映射。
- Reader Registry 只负责按存储引擎与 Storage Profile 路由，不持有单次执行取消状态，也不负责取消底层驱动。取消请求的传播责任属于执行协调层与 Reader SPI；实际取消确认和资源处置属于具体 Reader/驱动适配器。



### 6.7 同步 Servlet 请求的客户端断开检测边界（2026-12-13）

本轮基于当前 Controller、Data Service 依赖和控制器测试进行静态核验，结论如下：

- `QueryExecutionController.execute` 是普通同步 Spring MVC Handler：直接调用 `QueryExecutionService.execute` 并返回结果对象。查询执行在当前请求处理调用栈内同步完成；Controller 没有返回 `Callable`、`DeferredResult`、`WebAsyncTask` 或其他异步返回类型，也没有显式启动 Servlet AsyncContext。
- Data Service 依赖 `spring-boot-starter-webmvc`，项目使用 Spring Boot 4.0.0。当前 Controller 测试使用 `MockMvcBuilders.standaloneSetup`，覆盖路由和异常映射，不启动真实 Servlet 容器，也没有模拟客户端在 Handler 执行期间断开 TCP 连接。
- Servlet 异步生命周期监听器依赖请求已进入异步处理模式。当前同步 Handler 没有可供本次查询执行订阅的异步生命周期；不能仅因 Servlet API 存在 `AsyncListener` 就推断同步请求可获得执行期间的客户端断开回调。
- 对同步响应而言，客户端断开通常只能在容器后续写响应时由 I/O 错误暴露；此时业务 Handler 可能已经执行完毕。即使响应写出阶段观察到异常，也不能反向证明 Reader/数据库操作在更早时刻已停止。
- `AsyncListener.onComplete` 表示异步请求处理完成，不是客户端断开的专用信号；`onTimeout` 表示异步请求超时，也不能单独证明客户端主动断开。普通 `IOException`、响应已提交、正常完成回调均不得直接映射为 `CLIENT_DISCONNECTED`。
- 因此，当前同步 Controller 不增加伪造的断开检测代码，不把 `CLIENT_DISCONNECTED` 接入 Servlet Filter、拦截器或全局异常处理器。该原因目前只保留为取消上下文的扩展值，只有未来可信适配器能够提供可验证信号时才允许设置。
- 若未来确需客户端断开时主动取消执行，应单独设计异步请求实验：使用真实嵌入式 Servlet 容器和真实网络客户端，在 Handler 阻塞期间关闭客户端连接，记录容器回调的类型、时序、线程、响应状态及取消传播结果；同时设置对照组，区分正常完成、服务端超时、客户端主动关闭和服务端写响应失败。只有实验能稳定区分这些情况，才可提出生产适配方案。
- 即使异步实验得到 `onError` 或其他容器事件，也必须验证它是否在 Reader 执行期间及时到达；不得把“最终观察到连接错误”扩大解释为“执行期间可靠检测”。底层 Reader 取消确认和资源回收仍属于独立验收项。

本轮结论：**当前同步 Spring MVC 形态下，不具备已验证的、可在查询执行期间可靠触发的客户端断开取消信号。保持同步模型，不新增 Servlet 生命周期代码。** 这是对当前证据的边界结论，不是对所有 Servlet 容器或异步模式能力的普遍否定。

### 6.8 同步 Servlet 真实 TCP 断开实验（2026-12-13）

- 实验提交：`8b196f24252345ff31434e686f3ad46944b1e581`（`test(data-service): probe synchronous servlet disconnect behavior`）。
- 新增 `SynchronousServletClientDisconnectIntegrationTest`，使用真实嵌入式 Tomcat、真实 TCP Socket 和同步 Servlet Handler。测试在 Handler 进入阻塞区间后主动关闭客户端连接，并在释放 Handler 前观察其执行状态。
- GitHub Actions：[#637](https://github.com/david606/data-platform/actions/runs/49054802202)，Job `verify` 结果为 success。日志确认该实验测试实际执行：1 项通过、0 失败；Data Service 共 133 项测试通过；Maven Reactor 构建成功。CI 还完成 Compose 配置、MySQL/Kafka 初始化、Nacos/服务健康检查及 Task Control → Worker Runtime 集成验收。
- 实验观察：客户端关闭后，在 300ms 观察窗口内 Handler 仍未退出，且没有被中断；释放测试闸门后 Handler 正常退出。该结果说明在本次 Tomcat/同步 Handler 实验条件下，客户端 TCP 断开不会自动终止正在执行的 Handler。
- 证据边界：本实验没有启用 Servlet Async，也没有注册异步生命周期监听器；没有测量容器内部所有连接事件、响应状态或 Reader/数据库取消行为。它只验证 Handler 在客户端断开后仍可继续执行，不证明所有 Tomcat 版本、连接器配置或其他 Servlet 容器的普遍行为。
- 当前结论不变：不得把同步响应写出阶段的 I/O 错误追溯解释为查询执行期间已收到断开信号；不将 `CLIENT_DISCONNECTED` 接入生产执行链路，不修改同步 Controller。

后续实验应单独评估 Servlet Async 模式：在隔离测试中增加正常完成、服务端异步超时、客户端主动关闭和服务端响应写失败等对照场景，记录监听器事件类型、发生时序、线程及取消上下文传播。只有能够稳定区分客户端主动断开，并证明信号在 Reader 执行期间及时到达，才讨论生产异步适配；该实验不得顺带改变当前业务 API 契约。


### 6.9 Servlet Async 生命周期真实容器对照实验（2026-12-13）

- 实验提交：`92465badb8c4b97f24466f414f3237d89aa2933c`（`test(data-service): probe async servlet disconnect lifecycle`）；补充对照提交：`35014dba79cea2dd4f7c9b19818e4e6c46f75668`（`test(data-service): add async servlet lifecycle control cases`）；请求报文修正提交：`57cd5a3e5b5a05a5cae6f3bfe9c59c6da8d0b27b`（`fix(data-service): correct async servlet probe request framing`）。
- 新增/扩展 `AsyncServletClientDisconnectIntegrationTest`，使用真实嵌入式 Tomcat 和 TCP Socket，覆盖异步请求正常完成、服务端异步超时、客户端主动断开，以及应用响应写出失败的对照。
- GitHub Actions：[#640](https://github.com/david606/data-platform/actions/runs/49057131853)，Job `verify` 结果为 success。Data Service 测试共 137 项，全部通过；Maven Reactor `BUILD SUCCESS`。
- 正常完成场景记录到 `onComplete`，没有观察到 `onError` 或 `onTimeout`。
- 服务端异步超时场景记录到 `onTimeout`，随后记录 `onComplete`。这验证了本次实验配置下服务端异步超时的独立生命周期事件。
- 客户端主动断开场景在响应写出前的观察窗口内，事件列表为空（`ASYNC_DISCONNECT_EVENTS_BEFORE_RESPONSE_WRITE=[]`）。服务端随后尝试写响应时，应用写出线程观察到 Tomcat `ClientAbortException`；之后容器回调记录 `onError: IOException`。因此，本次实验中的断开信号是在响应写出阶段才暴露，不是在异步业务工作执行期间及时到达。
- 应用响应写失败对照通过包装响应对象注入写出异常，记录到应用层 `IOException`，随后异步请求正常完成并记录 `onComplete`，未观察到 `onError`。这表明本测试注入的应用层写失败与客户端断开场景的容器事件表现不同；但该对照是应用层故障注入，不等价于网络栈、代理或真实连接器产生的所有写失败形态。
- 以上事件日志记录事件名、线程名和单调时钟时间值。它们可用于比较本次测试中的先后顺序，不构成跨线程时钟校准或所有容器实现的通用保证。
- 证据边界：实验使用当前 CI 中的嵌入式 Tomcat 与指定测试代码，不代表其他 Servlet 容器、Tomcat 版本、连接器参数、代理拓扑或真实生产网络必然表现相同。没有把 AsyncListener 的 `onError` 当作客户端断开的专用事件；它只在响应写出阶段、且本次断开场景中观察到。
- 本轮没有修改生产 Controller、API 契约或取消上下文，没有接入 `CLIENT_DISCONNECTED`，也没有证明 Reader/数据库驱动已停止或资源已回收。

本轮结论：**在本次验证的 Tomcat Async 模式下，客户端断开没有在异步业务工作执行期间及时触发 AsyncListener 事件；只有后续响应写出时才观察到写异常及 `onError`。因此当前证据不足以支持把 AsyncListener 事件接入生产查询取消链路。保持同步 Controller，不启用客户端断开取消。** 如未来采用不同容器/连接器或明确改变执行模型，应在对应部署配置下重做实验，而不能直接沿用本次结论。
