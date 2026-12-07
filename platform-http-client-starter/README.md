# Platform HTTP Client Starter

首期内部同步 HTTP 调用统一使用 Spring HTTP Service Clients + RestClient + Spring Cloud LoadBalancer。

## 使用方式

调用方服务显式引入本模块，并在自己的应用配置中注册客户端接口：

```java
@SpringBootApplication
@ImportHttpServices(group = "identity", types = IdentityClient.class)
public class Application {
}
```

接口由调用方服务拥有：

```java
public interface IdentityClient {
    @GetExchange("/internal/identity/ping")
    Map<String, String> ping();
}
```

客户端组名必须与 Nacos 服务名一致。未配置固定 `base-url` 时，Spring Cloud LoadBalancer 5.0 将组名解析为服务 ID 并进行实例选择。禁止将实例 IP/端口写入客户端接口或配置。

## 配置

使用 Spring Boot 4 原生属性，不再重复发明一套客户端超时属性：

```yaml
spring:
  http:
    clients:
      connect-timeout: ${HTTP_CONNECT_TIMEOUT:2s}
      read-timeout: ${HTTP_READ_TIMEOUT:3s}
    serviceclient:
      identity:
        connect-timeout: ${IDENTITY_CONNECT_TIMEOUT:2s}
        read-timeout: ${IDENTITY_READ_TIMEOUT:3s}
```

全局值是默认值，下游服务组可覆盖。生产值必须按调用链预算和下游 SLA 设置；以上仅为示例，不构成生产 SLA。

## 自动能力

- RestClient HTTP Service group 的服务发现/负载均衡由 Spring Cloud LoadBalancer 集成。
- 若当前线程存在由平台 Web 请求 Filter 建立的 `correlationId` MDC 项，自动传播 `X-Correlation-Id`。
- 本模块不自行创建固定地址客户端、不覆盖 Spring Boot 的 HTTP Service Client 属性模型。
- W3C Trace Context、OAuth2/mTLS、熔断、重试、限流、连接池容量仍由对应专项能力提供和验证；不得把 Correlation ID 当作 Trace ID。

## 边界

- HTTP Service 接口由调用方服务维护，不放入本模块或全局公共 DTO 模块。
- 本模块不定义业务错误码，也不将所有上游异常强制映射成统一 HTTP 状态；API 层按自身契约处理。
- 默认不启用自动重试。
- 不适用于 Gateway 内部路由转发；Gateway 应使用其路由与 LoadBalancer 集成，避免对代理链路重复做客户端负载均衡。


## 集成验收

工程级 Provider / Consumer 验收服务位于 `integration-tests/http-client-provider` 和 `integration-tests/http-client-consumer`，并由主 `deploy/compose/compose.yaml` 统一编排。Consumer 通过 `@ImportHttpServices(group = "http-client-test-provider")` 调用 Provider，不配置固定地址。

CI 使用 Nacos Server 2.5.3（与当前生产部署版本一致）独立验证以下行为：

- Provider 双实例注册和健康状态
- 仅通过服务名调用及双实例负载均衡
- 入站 `X-Correlation-Id` 经 MDC 自动传播到 Provider
- Provider 缩容后调用切换到健康实例，重启后重新注册
- Nacos 短暂不可用时，已有实例缓存仍可支撑调用；Nacos 恢复后服务重新注册
- 正常停止服务后从注册中心注销

上述是集成测试环境的验收项，不代表已验证生产环境容量、网络分区时长或生产级高可用 SLA。
