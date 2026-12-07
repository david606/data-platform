# ADR-0001：首期服务间 HTTP 客户端选型

- **状态**：Accepted（已批准；实现边界说明于 2026-12-06 补充）
- **日期**：2026-12-06
- **决策范围**：平台内部同步 HTTP 服务间调用
- **关联基线**：Java 21、Spring Boot 4.0.0、Spring Cloud 2025.1.0、Spring Cloud Alibaba 2025.1.0.0
- **选型 POC 依据**：[08-04B POC Run #8](https://github.com/david606/data-platform/actions/runs/47599715356)
- **选型 POC 提交**：`e6bcc678b3fd9763c2d0eece27e7a663160f9f1f`
- **正式 Starter 集成证据**：[Run #64](https://github.com/david606/data-platform/actions/runs/47613371628)，提交 `32699260b80902786740b547b00f1c484d393951`

## 1. 背景

平台已采用 Spring Boot 4、Spring Cloud 2025.1 和 Nacos 服务发现。服务间同步 HTTP 调用需要统一客户端技术，避免各服务自行选择客户端、重复实现服务发现、超时和关联上下文传播。

本 ADR 仅决定首期内部服务间同步 HTTP 客户端，不涉及外部平台回调入口、Kafka 消息通信、数据访问客户端或未来可能引入的 RPC 协议。

## 2. 候选方案

### A. Spring HTTP Service Clients

- Spring HTTP Service interface（`@HttpExchange`）定义调用契约；
- Spring RestClient 执行 HTTP 请求；
- Spring Cloud LoadBalancer 根据服务名选择实例；
- Nacos Discovery 提供服务实例。

### B. Spring Cloud OpenFeign

- `@FeignClient` 定义声明式客户端；
- Spring Cloud OpenFeign / Feign Core 执行请求；
- Spring Cloud LoadBalancer 根据服务名选择实例；
- Nacos Discovery 提供服务实例。

## 3. POC 选型验证结果

在独立 POC 工程中，两个方案均使用同一 Provider、同一服务名和相同 API 契约进行对照验证。

| 验收项 | HTTP Service Clients | OpenFeign |
|---|---|---|
| Nacos 服务名调用 | PASS | PASS |
| 两实例负载均衡 | PASS | PASS |
| JSON POST | PASS | PASS |
| POC Header 传递 | PASS | PASS |
| 上游 404 / 500 状态映射 | PASS | PASS |
| 2 秒读取超时映射为 504 | PASS | PASS |
| Provider 从 2 个实例缩减到 1 个后恢复调用 | PASS | PASS |

以上是选型 POC 的历史验证结果，不应解释为当前平台 Starter 已实现统一上游错误映射、超时状态转换或完整 W3C Trace Context 传播。正式 Starter 的当前实现与验收边界见第 5 节及 [集成验证报告](../development/04-nacos-service-discovery-integration-verification.md)。

## 4. 已批准决策

**首期标准采用 Spring HTTP Service Clients + RestClient + Spring Cloud LoadBalancer + Nacos Discovery。**

理由：

1. 使用 Spring Framework 提供的 HTTP Service interface 与 RestClient，减少额外客户端抽象层。
2. 与现有 Spring 技术基线一致，不需要在首期服务中再引入 OpenFeign / Feign Core。
3. POC 已验证服务名发现、负载均衡、JSON 请求、Header 传递、上游状态映射、读取超时和缩容后恢复。
4. 客户端接口、HTTP 执行器和负载均衡职责相对清晰，便于平台统一配置和测试。

**本决策已获批准，作为首期内部同步 HTTP 客户端技术标准。**

## 5. 首期实施约束与当前实现边界

1. 内部同步 HTTP 调用统一通过 Spring HTTP Service Clients，不允许业务代码自行拼接服务实例地址。
2. 使用 `@HttpExchange` 定义客户端接口；通过 RestClient 统一执行请求。
3. 服务名解析和实例选择由 Spring Cloud LoadBalancer + Nacos Discovery 完成；客户端组名与注册服务名一致，不配置固定实例 IP/端口。
4. 使用 Spring Boot HTTP Service Client 原生配置设置连接超时、读取超时；允许按下游服务组覆盖。具体生产值必须按调用链预算和下游 SLA 确定，POC 示例值不构成生产默认值。
5. 平台 Starter 当前负责传播 `X-Correlation-Id`：若调用线程 MDC 中存在 `correlationId`，且调用方未显式提供该 Header，则自动写入。调用方显式提供的 Header 优先保留；没有请求上下文时不自行生成关联 ID。
6. `X-Correlation-Id` 不等于 Trace ID。W3C Trace Context 的注入与传播由独立的 Micrometer Tracing / 对应观测能力负责；不得把本 Starter 的关联 ID 拦截器描述为完整分布式追踪实现。
7. 当前 Starter 不统一映射上游 4xx/5xx、连接失败或读取超时为平台业务错误码/HTTP 状态。HTTP Service Client 的调用方/API 层应依据自己的公开 API 契约处理上游响应和传输异常；统一错误模型需另行形成 API 契约并测试。
8. 不默认启用自动重试。只有明确满足幂等性、重试边界和总时限要求的调用，才允许单独配置重试策略。
9. 首期正式服务不引入 OpenFeign Starter。未来若出现明确需求，应通过新的 ADR 与对照验证调整，不把 POC 中的双客户端并存模式带入生产基线。
10. Starter 按需引入，不批量添加到所有服务；Gateway 内部路由继续使用 Gateway 路由与 LoadBalancer 集成，不将代理转发重复实现为普通出站 HTTP 客户端调用。

## 6. 当前尚未交付或验证的能力

以下能力不得仅凭本 ADR 或当前 CI 通过而宣称已经完成：

- OAuth2 / 服务身份认证与凭据轮换；
- TLS / mTLS 与证书管理；
- 熔断、并发隔离、限流及其与 LoadBalancer 的组合；
- 自动重试与幂等保护；
- 流式、大文件及长连接场景；
- 生产级指标、日志脱敏和分布式追踪完整性；
- 连接池容量、并发压力和长时间故障注入测试；
- 生产网络拓扑、容量和高可用 SLA 验收。

Nacos 首期职责仅为服务注册发现与配置管理；Nacos 鉴权与 RBAC 当前不纳入本阶段范围。后续如需扩大 Nacos 职责，应单独确认范围和决策。

## 7. 批准记录与后续工作

本 ADR 已由项目负责人于 2026-12-06 批准，状态为 **Accepted**。本次补充仅澄清正式 Starter 的实现边界，不改变已批准的客户端技术选型。

- 已建立平台 HTTP Client Starter，并完成自动配置与自定义拦截器退让测试；
- 已完成 Nacos Server 2.5.3 + Nacos Client 3.1.1 的 CI 集成验证；
- 已验证服务名调用、双实例负载均衡、Correlation ID 传播、Provider 生命周期及 Nacos 中断/恢复；
- 后续业务服务按需引入 Starter，并在真实业务调用场景补充契约级验收；
- Trace、安全、错误契约、重试、容量等能力按各自专项需求逐步建设，不作为本次 Starter 验收的隐含交付。

