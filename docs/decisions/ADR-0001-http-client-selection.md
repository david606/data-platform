# ADR-0001：首期服务间 HTTP 客户端选型

- **状态**：Proposed（待批准）
- **日期**：2026-12-06
- **决策范围**：平台内部同步 HTTP 服务间调用
- **关联基线**：Java 21、Spring Boot 4.0.0、Spring Cloud 2025.1.0、Spring Cloud Alibaba 2025.1.0.0
- **验证依据**：[08-04B POC Run #8](https://github.com/david606/data-platform/actions/runs/47599715356)
- **验证提交**：`e6bcc678b3fd9763c2d0eece27e7a663160f9f1f`

## 1. 背景

平台已采用 Spring Boot 4、Spring Cloud 2025.1 和 Nacos 服务发现。服务间同步 HTTP 调用需要统一客户端技术，避免各服务自行选择客户端、重复实现服务发现、超时、Trace 传递和上游错误处理。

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

## 3. POC 验证结果

在独立 POC 工程中，两个方案均使用同一 Provider、同一服务名和相同 API 契约进行对照验证。

| 验收项 | HTTP Service Clients | OpenFeign |
|---|---|---|
| Nacos 服务名调用 | PASS | PASS |
| 两实例负载均衡 | PASS | PASS |
| JSON POST | PASS | PASS |
| Trace Header 传递 | PASS | PASS |
| 上游 404 / 500 状态映射 | PASS | PASS |
| 2 秒读取超时映射为 504 | PASS | PASS |
| Provider 从 2 个实例缩减到 1 个后恢复调用 | PASS | PASS |

完整执行记录与证据工件见关联 GitHub Actions。缩容检查等待客户端发现缓存收敛后再验收；该结果不代表实例下线后的零延迟切换承诺。

## 4. 建议决策

**建议首期标准采用 Spring HTTP Service Clients + RestClient + Spring Cloud LoadBalancer + Nacos Discovery。**

建议理由：

1. 使用 Spring Framework 提供的 HTTP Service interface 与 RestClient，减少额外客户端抽象层。
2. 与现有 Spring 技术基线一致，不需要在首期服务中再引入 OpenFeign / Feign Core。
3. POC 已验证服务名发现、负载均衡、JSON 请求、Header 传递、上游状态映射、读取超时和缩容后恢复。
4. 客户端接口、HTTP 执行器和负载均衡职责相对清晰，便于平台统一配置和测试。

**本节为待批准建议，不代表该技术选型已经成为已批准工程规范。**

## 5. 若批准，首期约束

1. 内部同步 HTTP 调用统一通过 Spring HTTP Service Clients，不允许业务代码自行拼接服务实例地址。
2. 使用 `@HttpExchange` 定义客户端接口；通过 RestClient 统一执行请求。
3. 服务名解析和实例选择由 Spring Cloud LoadBalancer + Nacos Discovery 完成。
4. 统一配置连接超时、读取超时；允许按下游服务配置覆盖默认值。
5. 统一传递 Trace 上下文；不得在业务方法中散落重复的 Header 处理代码。
6. 统一处理上游 HTTP 状态与传输异常：保留可识别的上游 4xx/5xx；连接或读取超时映射为网关语义对应的超时错误（建议 504），其他连接失败映射为 502。最终错误响应契约由平台 API 错误规范确定。
7. 不默认启用自动重试。只有明确满足幂等性、重试边界和总时限要求的调用，才允许单独配置重试策略。
8. 首期正式服务不引入 OpenFeign Starter。未来若出现明确需求，应通过新的 ADR 与对照验证调整，不把 POC 中的双客户端并存模式带入生产基线。

## 6. 尚未由本次 POC 覆盖的事项

以下能力不作为当前 POC 通过与否的判断条件，也不得仅凭本 ADR 宣称已经完成：

- OAuth2 / 服务身份认证与凭据轮换；
- TLS / mTLS 与证书管理；
- 熔断、并发隔离、限流及其与 LoadBalancer 的组合；
- 自动重试与幂等保护；
- 流式、大文件及长连接场景；
- 生产级指标、日志脱敏和分布式追踪完整性；
- 连接池容量、并发压力和故障注入测试。

在对应能力进入实施范围时，应分别补充配置基线和验收测试。

## 7. 批准条件与后续工作

本 ADR 当前为 **Proposed**。批准后再执行：

- 将选型约束更新到工程开发/架构权威文档；
- 在平台 BOM / 服务模块中引入统一客户端依赖；
- 建立平台级客户端配置与自动配置模块；
- 为 Trace 传播、错误映射、超时和服务名负载均衡补充正式集成测试；
- 在真实服务模块间完成一次端到端调用验证。

在批准之前，不向正式服务模块添加 HTTP Service Clients 或 OpenFeign 依赖，也不把本 ADR 标记为 Accepted。
