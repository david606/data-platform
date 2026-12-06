# 08-04C-04 Nacos 服务发现与 HTTP Service Clients CI 集成验证报告

- **状态**：CI 集成验收 PASS；生产环境部署验收未执行
- **日期**：2026-12-06
- **仓库**：`david606/data-platform`
- **PR**：[PR #4](https://github.com/david606/data-platform/pull/4)（Draft / Open，未合并）
- **分支**：`feat/08-04c-http-client-starter`
- **实现集成验证基线**：`32699260b80902786740b547b00f1c484d393951`（Run #64）
- **文档修订后完整回归 HEAD**：`192ddba9d56d04db2bf3c19b7c8b2ac1cd30bc6f`（Run #67）
- **技术基线**：Java 21 / Spring Boot 4.0.0 / Spring Cloud 2025.1.0 / Spring Cloud Alibaba 2025.1.0.0
- **Nacos Server**：`nacos/nacos-server:v2.5.3`
- **Nacos Client**：`com.alibaba.nacos:nacos-client:3.1.1`（CI resolved dependency tree 实证）

## 1. 最终结论

**08-04C-04 CI 集成验收：PASS。**

当前有效证据：

1. [Run #61](https://github.com/david606/data-platform/actions/runs/47611982704)：提交 `8c130ed7f5402eb897a71c9ce44f5c2a2a9d3c76`，`completed / success`。验证 Nacos Server 2.5.3 与 Nacos Client 3.1.1 在当前 Compose / CI 拓扑下的配置、服务注册发现和 HTTP Client 集成链路。
2. [Run #62](https://github.com/david606/data-platform/actions/runs/47612947969)：提交 `c88da9d2319ccf6f0beec79ae3c102b124720b28`，`completed / success`。在拦截器默认 Bean 支持自定义 Bean 退让修复后再次通过集成验证。
3. [Run #64](https://github.com/david606/data-platform/actions/runs/47613371628)：提交 `32699260b80902786740b547b00f1c484d393951`，`completed / success`。这是 Starter 实现及回归测试基线的完整验证，覆盖本报告第 3 节列出的全部检查。
4. [Run #67](https://github.com/david606/data-platform/actions/runs/47613900778)：提交 `192ddba9d56d04db2bf3c19b7c8b2ac1cd30bc6f`，`completed / success`。在 ADR、集成报告和文档索引修订后，再次通过完整 Compose 集成工作流；确认文档修订未破坏构建、服务启动、Nacos 注册发现、HTTP 调用、负载均衡和生命周期验收。

Run #63 因后续提交触发并发工作流而被取消（`cancelled`），不是失败。实现行为验收以 Run #64 为基线，文档修订后的最新完整回归以 Run #67 为准。

**结论边界：** Run #64 验证 Starter 实现及回归测试；Run #67 验证文档修订后的当前 HEAD 仍通过完整 GitHub Actions Compose 工作流。以上均不代表生产服务器部署、生产网络拓扑、容量、长时间故障或生产级高可用 SLA 已经验收。

## 2. 技术兼容性与测试拓扑

- Nacos Server 固定为 `nacos/nacos-server:v2.5.3`，与当前生产服务器部署版本一致。
- Nacos Client 解析版本为 `3.1.1`。
- CI 使用独立 Compose 环境，Nacos 以 standalone 模式启动。
- CI 显式关闭 Nacos 鉴权，以聚焦服务注册发现和配置管理链路；Nacos 鉴权与 RBAC 不属于本阶段范围。
- Provider 两个容器共用 `http-client-test-provider` 服务名；Consumer 通过 Spring HTTP Service Clients 按服务名调用，不配置 Provider 固定 IP/端口。
- 九个正式应用服务同时纳入启动、健康检查和注册验证。

## 3. Run #64 验收覆盖

| 编号 | 验证内容 | Run #64 |
|---|---|---|
| T01 | Compose 配置校验 | PASS |
| T02 | Maven Reactor / `clean verify` | PASS |
| T03 | HTTP Client Starter 与 Gateway 依赖树生成和归档 | PASS |
| T04 | Nacos 2.5.3 readiness 与配置初始化 | PASS |
| T05 | Nacos 配置导入 | PASS |
| T06 | Provider / Consumer 配置动态刷新 | PASS |
| T07 | 九个正式服务健康检查和 Nacos 注册 | PASS |
| T08 | 双 Provider 实例健康注册 | PASS |
| T09 | Consumer 通过 Nacos 服务名调用 Provider | PASS |
| T10 | 双 Provider 实例负载均衡 | PASS |
| T11 | `X-Correlation-Id` 端到端传播 | PASS |
| T12 | Provider 停止后实例剔除、调用收敛到存活实例 | PASS |
| T13 | Provider 重启和重新注册 | PASS |
| T14 | Nacos 暂时不可用期间已有实例缓存调用 | PASS |
| T15 | Nacos 恢复后服务重新注册和调用恢复 | PASS |
| T16 | 服务停止及注册注销 | PASS |
| T17 | Compose 环境清理 | PASS |

Run #64 的失败日志收集步骤因无失败而 skipped；Compose 清理步骤成功。工作流最终状态为 `completed / success`。

## 4. 依赖树审计

### 4.1 证据来源

- Workflow Run：[Run #64](https://github.com/david606/data-platform/actions/runs/47613371628)
- Artifact：`resolved-dependency-trees`
- Artifact ID：`15972975029`
- Artifact SHA-256：`d06b27fd473bc368b051b426e99ca71e1b5d67d1af21054de41bd42d25718227`
- 保留期限：截至 2027-01-05（以 GitHub Artifact 实际保留策略为准）

### 4.2 已审计文件

- `platform-http-client-starter/target/http-client-starter-dependency-tree.txt`
- `services/gateway/target/gateway-dependency-tree.txt`

CI 依赖树检查确认：
- Nacos Client 为 `3.1.1`；
- Starter 和 Gateway 两份依赖树均未发现 `spring-cloud-starter-openfeign` 或 `spring-cloud-openfeign-core`。

该审计仅覆盖上述两份依赖树，不应扩大解释为仓库所有模块的全部依赖均已逐一审计。

## 5. 当前 Nacos 职责与范围边界

首期 Nacos 仅承担：
- 服务注册与发现；
- 配置管理及动态刷新。

当前不纳入：
- Nacos 鉴权与 RBAC；
- Nacos 作为统一身份或权限系统；
- 其他管理、安全和治理能力。

CI 中的 Nacos 鉴权关闭与当前阶段范围一致，不将其表述为生产安全验收通过。生产环境部署、网络和容量验收仍需在目标环境中另行执行。

## 6. Starter 实现边界

当前 Starter 提供：
- Spring HTTP Service Clients + RestClient + Spring Cloud LoadBalancer 集成；
- 通过 Nacos 服务名发现 Provider；
- 当前 MDC 存在 `correlationId` 时传播 `X-Correlation-Id`；
- 调用方显式设置该 Header 时保留调用方值；
- 自定义 `CorrelationIdClientHttpRequestInterceptor` Bean 时，默认 Bean 自动退让。

当前 Starter 不宣称提供：
- W3C Trace Context 完整传播（由独立 Micrometer Tracing / 观测能力负责）；
- 统一上游 HTTP 状态和传输异常映射；
- 自动重试、熔断、限流、OAuth2/mTLS；
- 生产连接池容量或生产级 HA 保证。

详细选型和实施约束见 [ADR-0001](../decisions/ADR-0001-http-client-selection.md)；使用说明见 [Platform HTTP Client Starter README](../../platform-http-client-starter/README.md)。

## 7. 最终验收判定

- **Nacos Server 2.5.3 + Nacos Client 3.1.1 CI 集成：PASS。**
- **HTTP 服务名发现与双实例负载均衡：PASS。**
- **配置导入与动态刷新：PASS。**
- **Correlation ID 传播及自定义拦截器退让：PASS。**
- **Provider 与 Nacos 生命周期/故障恢复：PASS。**
- **已审计依赖树未引入 OpenFeign：PASS（限本报告列出的两份依赖树）。**
- **生产环境部署、容量和 HA SLA：NOT YET VERIFIED。**
- **Nacos 鉴权与 RBAC：不在当前阶段范围内。**

PR #4 保持 Draft / Open，不自动合并。
