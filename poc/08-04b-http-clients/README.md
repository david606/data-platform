# 08-04B 双方案 HTTP Client POC

本目录是独立于正式 Maven Reactor 的临时验证工程，不属于正式服务模块。

## 基线

- Java 21
- Spring Boot 4.0.0
- Spring Cloud 2025.1.0
- Spring Cloud Alibaba 2025.1.0.0
- Nacos Server 2.5.1
- Nacos Client 由 SCA BOM 管理

## 两个 Consumer

| Consumer | 技术 |
|---|---|
| consumer-http | Spring HTTP Service Clients + RestClient + Spring Cloud LoadBalancer |
| consumer-feign | Spring Cloud OpenFeign + Spring Cloud LoadBalancer |

两者调用相同的 `poc-provider` 服务名、API 路径和 JSON 契约。Provider 以两个副本注册到同一个独立 Nacos。

## 本地运行

在本目录执行：

```bash
docker compose up -d --build --scale provider=2
```

访问：
- HTTP Service Clients: `http://127.0.0.1:18081/poc/probe`
- OpenFeign: `http://127.0.0.1:18082/poc/probe`
- Nacos: `http://127.0.0.1:18848/nacos`

清理：

```bash
docker compose down -v
```

## 自动验收

GitHub Actions 工作流在独立 POC 分支推送时运行，检查：
- Maven 依赖解析和构建；
- Nacos 注册两个 Provider 实例；
- 两个 Consumer 均通过服务名成功调用；
- 多实例负载均衡；
- JSON POST、请求 Header 传递；
- 4xx/5xx 映射；
- 读取超时；
- Provider 缩容后仍可调用。

实际结果以工作流日志和上传的 POC 结果工件为准。本 README 不预先宣称测试通过。
