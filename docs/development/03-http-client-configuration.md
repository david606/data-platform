# 08-04C-02：服务间 HTTP Client 配置规范（提议稿）

> **状态：Proposed，依赖 ADR-0001 获批后生效。**
> 适用范围：平台内部同步 HTTP 服务间调用。
> 技术候选：Spring HTTP Service Clients + RestClient + Spring Cloud LoadBalancer + Nacos Discovery。
> 关联决策：[ADR-0001 首期服务间 HTTP 客户端选型](../decisions/ADR-0001-http-client-selection.md)。
> 验证依据：[08-04B POC Run #8](https://github.com/david606/data-platform/actions/runs/47599715356)。

本文定义统一配置和代码组织约束，不表示相关 Starter 或正式服务依赖已经实现。

## 1. 目标与非目标

目标：
- 让服务只通过逻辑服务名调用下游，不感知实例 IP/端口；
- 统一 HTTP 客户端创建、超时、Trace/Observation、错误分类和测试方式；
- 下游服务可独立配置超时，避免业务代码散落客户端基础设施配置；
- 保持调用方拥有自己的客户端接口和业务语义。

非目标：
- 不把 HTTP 用作 Kafka 异步事件的替代品；
- 不统一封装所有业务请求/响应 DTO；
- 当前不引入自动重试、熔断、限流、OAuth2 Client、mTLS 或服务网格；
- 不承诺所有 HTTP 调用都必须经过 Gateway。

## 2. 配置架构建议

建议新增平台模块 `platform-http-client-starter`，作为可选基础设施 Starter，由需要发起内部 HTTP 调用的服务显式依赖。

职责：
1. 提供基于 Spring Boot HTTP Service Clients / RestClient 的统一配置入口；
2. 与 Spring Cloud LoadBalancer、Nacos Discovery 集成，按服务名选择实例；
3. 统一超时属性绑定、请求观测/Trace 传播和基础错误分类；
4. 提供可复用的测试支持，但不承载具体业务客户端接口。

不负责：
- 定义 Identity、Pipeline、Resource 等业务接口；
- 存储下游服务地址清单或实例地址；
- 处理业务授权、业务重试或业务补偿；
- 暴露可被所有服务共享的通用万能 HTTP 工具类。

正式依赖图建议：

```text
calling-service
  ├── platform-http-client-starter
  ├── platform-observability-starter
  └── nacos-discovery (only if required by service registration/discovery)
        |
        v
  HTTP Service interface (@HttpExchange)
        |
        v
  RestClient + Spring Cloud LoadBalancer
        |
        v
  Nacos service instances
```

是否由 `platform-http-client-starter` 传递引入 RestClient / LoadBalancer 依赖，需在正式模块实施时验证 Maven 依赖边界。调用服务不应同时自行重复声明同一套客户端基础设施依赖。

## 3. 客户端接口与归属

1. HTTP Service interface 由**调用方服务**拥有，放在调用方模块的 outbound/client/adaptor 类目录中。
2. 接口只描述调用方需要的下游操作，不复制下游服务内部实现类。
3. 使用 `@HttpExchange`、`@GetExchange`、`@PostExchange` 等 Spring HTTP Service 注解声明路径、方法和参数。
4. 客户端接口按下游逻辑服务分组注册，group 名称必须与 Nacos 注册的服务名一致。
5. 客户端接口不放入全局 `platform-common-core`；跨服务 DTO 仅在确有稳定公开契约时进入 `platform-contracts`。
6. 不允许业务代码自行拼接实例 IP、端口或从注册中心直接查询实例后发起请求。
7. 不允许在 Controller/业务方法中临时创建 RestClient；客户端创建与基础设施配置统一管理。

POC 已验证的注册方式为 `@ImportHttpServices(group = "<service-name>", types = ...)`。正式实现可沿用该方式，也可在多个客户端接口时评估统一扫描/注册机制；不得为追求自动扫描引入不必要的复杂框架。

## 4. 服务名与环境配置

- 客户端 group 使用稳定的逻辑服务名，例如 `identity-service`、`pipeline-service`。
- 服务名必须与服务注册配置一致；禁止使用 Docker Compose 容器名替代 Nacos 服务发现。
- 不同环境通过环境配置提供 Nacos 地址、Namespace、认证与网络参数；不得在代码中硬编码环境地址或凭据。
- 开发、集成测试、生产环境使用各自隔离的 Nacos Namespace/账号/权限；生产接入仍须遵循部署与安全审批。
- 下游服务没有注册可用实例时，应快速失败并返回明确的依赖不可用错误，不允许静默回退到固定地址。

## 5. 超时配置

采用“平台默认值 + 下游服务覆盖”的结构。建议配置结构：

```yaml
spring:
  http:
    serviceclient:
      <service-name>:
        connect-timeout: ${CONNECT_TIMEOUT}
        read-timeout: ${READ_TIMEOUT}
```

说明：
- 配置属性以 Spring Boot 4 HTTP Service Client 属性为基础；正式实现前通过配置绑定测试确认键名和单位。
- 每个下游服务必须显式给出连接超时与读取超时；数值按调用链预算、接口 SLA 和下游处理时延确定。
- 不在本规范中强制所有服务使用同一组毫秒数。POC 的 connect 3s / read 2s 仅是测试值，不是生产默认值。
- 读取超时必须小于调用方入口/任务的整体截止时间，并为序列化、业务处理和响应返回预留余量。
- 不允许业务代码随意覆盖全局超时；确需长耗时接口时，使用独立客户端组或明确的接口级策略，并评审总时限。
- 连接超时、读取超时和连接池获取等待时间是不同概念；若正式客户端采用连接池，必须单独定义池等待上限。

## 6. 错误分类与映射

基础设施层负责把 HTTP/传输异常分类为稳定的内部异常类型；服务 API 层再根据自身 API 错误契约决定对调用方返回的状态码和错误码。

| 场景 | 内部分类建议 | API 层处理原则 |
|---|---|---|
| 下游返回 4xx | UPSTREAM_CLIENT_ERROR | 保留可识别的下游状态/业务错误语义；不得直接透传敏感响应体 |
| 下游返回 5xx | UPSTREAM_SERVER_ERROR | 作为下游依赖失败处理；按本服务错误契约映射 |
| 建连超时 | UPSTREAM_CONNECT_TIMEOUT | 依赖不可用/超时 |
| 读取超时 | UPSTREAM_READ_TIMEOUT | 依赖处理超时 |
| DNS、连接拒绝、连接重置等 | UPSTREAM_CONNECTION_FAILURE | 依赖不可用 |
| 本地请求构造、序列化或配置错误 | HTTP_CLIENT_CONFIGURATION_ERROR | 作为本服务缺陷处理，不伪装成下游错误 |

约束：
1. 不把所有异常统一转换成 500；区分下游 HTTP 响应与本地传输异常。
2. 不把下游原始响应体、凭证、内部地址或堆栈直接返回外部调用方。
3. 对外 API 的 502/504 映射由 API 错误契约确定；POC 的 502/504 是验证策略，不等于所有内部调用场景的最终状态码已冻结。
4. 错误日志记录下游服务名、调用操作、错误分类、耗时与 Trace ID；不记录敏感请求/响应正文。

## 7. Trace、日志与指标

- 请求链路必须关联 Trace ID / Correlation ID。
- 生产实现优先使用 Spring Observation / Micrometer Tracing 的标准客户端观测与上下文传播机制；避免只依赖业务方法手动传递一个自定义 Header。
- 如需传播业务 Correlation ID，应使用明确的 Header 规范，并与 Trace Context 区分。
- 首期至少记录下游服务名、接口操作、HTTP 状态类别、结果分类和耗时。
- 指标标签不得使用订单号、用户 ID、完整 URL、Trace ID 等高基数字段。
- 日志禁止记录认证令牌、Cookie、密码、密钥和未经脱敏的业务敏感字段。
- POC 当前只验证显式 Trace Header 传递；W3C Trace Context、Span 关联和指标完整性仍需正式集成测试。

## 8. 重试、熔断与并发隔离

首期默认不自动重试。

只有同时满足以下条件才可在后续专项启用重试：
- 调用操作具备明确幂等语义或幂等键；
- 能区分可重试与不可重试错误；
- 有最大次数、退避策略和总截止时间；
- 不会放大下游故障或重复产生业务副作用。

熔断、限流、并发隔离和舱壁策略暂不由本 Starter 首期实现。出现明确容量或故障隔离需求后，另行评估 Spring Cloud CircuitBreaker 等方案，并进行组合验证，不在没有指标依据时预先叠加多套保护机制。

## 9. 安全要求

- 禁止在 URL、普通日志或异常消息中暴露密钥、令牌和敏感查询参数。
- 服务间身份认证方式（OAuth2 Client、签名令牌或 mTLS）尚未在本 POC 中验证，必须在生产服务互调前形成安全决策。
- TLS 信任链、证书轮换、密钥注入和最小权限由安全/部署基线统一定义。
- 客户端不得默认信任任意重定向目标；涉及跨域或外部 URL 的调用必须使用单独的外部 HTTP Client 策略，不与内部服务发现客户端混用。

## 10. 测试与验收基线

平台 Starter 与使用方服务至少覆盖：

| 测试类别 | 最低验收 |
|---|---|
| 服务发现 | 使用 Nacos 服务名调用，不依赖固定实例地址 |
| 负载均衡 | 多实例可被选中；实例下线后客户端最终收敛 |
| 请求契约 | GET/POST、JSON 序列化、参数和 Header 正确 |
| 超时 | 连接超时与读取超时分别验证 |
| 错误分类 | 下游 4xx/5xx 与连接失败/超时分类正确 |
| Trace | Trace Context 与业务 Correlation ID 分别验证 |
| 安全 | 凭证不进入日志；TLS/身份认证按生产安全方案测试 |
| 兼容性 | 在锁定的 Java / Boot / Cloud / SCA / Nacos 版本组合下运行 |
| 配置 | 默认值、下游覆盖、非法值与缺失配置行为明确 |

每个调用方服务应对自己的客户端适配器编写契约测试；平台 Starter 负责通用配置与基础设施集成测试。Mock 测试不能替代至少一条真实 Nacos + Provider 的集成测试。

## 11. 尚未冻结的实现选择

| 事项 | 当前处理 |
|---|---|
| HTTP Service Client 注册方式 | POC 使用 `@ImportHttpServices`；正式注册策略待实现验证 |
| RestClient 底层 RequestFactory / 连接池 | 不提前指定；按并发与资源测试选择 |
| 全平台默认超时值 | 待调用链预算确定 |
| W3C Trace Context / Observation 完整传播 | 待正式集成测试 |
| OAuth2 / mTLS | 待安全架构决策 |
| 熔断、限流、并发隔离 | 后续按需求评估 |
| 自动重试 | 首期关闭，后续逐场景审批 |
| 错误码与 API 响应结构 | 由 API 契约专项统一定义 |

## 12. 实施顺序

ADR-0001 获批后：
1. 建立 `platform-http-client-starter`，先实现最小自动配置与配置属性绑定；
2. 在一个调用方/Provider 服务对中验证真实 Nacos 服务名调用；
3. 加入超时、错误分类和 Trace Context 集成测试；
4. 通过后再让其他确有同步调用需求的服务按需引入；
5. 不要求九个服务为了形式统一而全部引入 HTTP Client Starter。
