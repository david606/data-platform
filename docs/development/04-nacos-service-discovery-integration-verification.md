# 08-04C-04 Nacos 服务发现与 HTTP Service Clients 集成验证报告

- **状态**：CI 集成验收 PASS；生产鉴权与真实部署环境验收待完成
- **日期**：2026-12-06
- **仓库**：`david606/data-platform`
- **PR**：[PR #4](https://github.com/david606/data-platform/pull/4)（Draft / Open，未合并）
- **分支**：`feat/08-04c-http-client-starter`
- **本报告证据 HEAD**：`d4ace4c49d57a51d4cda1532949eabd53d7760cd`
- **技术基线**：Java 21 / Spring Boot 4.0.0 / Spring Cloud 2025.1.0 / Spring Cloud Alibaba 2025.1.0.0
- **Nacos Server**：`nacos/nacos-server:v3.3.0`
- **Nacos Client**：`com.alibaba.nacos:nacos-client:3.1.1`（CI resolved dependency tree 实证）

## 1. 最终结论

**08-04C-04 CI 集成验收：PASS。**

PR #4 分支上连续两轮完整 GitHub Actions 验证均成功：

1. Run #44：HEAD `1c593dd52a3f5f7fb40d5e48496bd028b038ea40`，`completed / success`。
2. Run #45：HEAD `d4ace4c49d57a51d4cda1532949eabd53d7760cd`，`completed / success`。

Run #45 对应当前 PR HEAD，完整执行了 Compose 配置校验、Maven Reactor 验证、依赖树生成与归档、Nacos 和全部服务启动、服务注册/发现/负载均衡/生命周期集成探针及 Compose 清理。

本轮已实际检查 Run #45 生成的 Maven resolved dependency tree，确认：

- `spring-boot-starter-restclient:4.0.0`
- `spring-cloud-starter-loadbalancer:5.0.0`
- `spring-cloud-loadbalancer:5.0.0`
- `com.alibaba.cloud:spring-cloud-starter-alibaba-nacos-discovery:2025.1.0.0`
- `com.alibaba.nacos:nacos-client:3.1.1`
- 两份已审计 dependency tree 均未发现 OpenFeign / `spring-cloud-openfeign` 相关依赖。

**结论边界：** 这证明当前 PR 分支的 CI 构建、依赖解析及无鉴权 Nacos + HTTP Service Clients 集成链路通过；不代表生产鉴权、生产网络拓扑、密钥管理或用户本地环境已经验收。

## 2. 技术兼容性基线

Spring Cloud Alibaba 官方版本矩阵中，2025.1.0.0 对应 Spring Boot 4.0.x、Spring Cloud 2025.1.x，Nacos Client 为 3.1.1。当前仓库采用的版本与该矩阵一致。

原测试环境曾使用 Nacos Server 2.5.1，并使用空 Namespace（public）配置。当前测试拓扑已统一切换到 Nacos Server 3.3.0，以匹配 Spring Cloud Alibaba 2025.x 对 public/空 Namespace 场景的要求。

参考：
- [Spring Cloud Alibaba 2025.x 版本说明](https://sca.aliyun.com/docs/2025.x/overview/version-explain/)
- [Spring Cloud Alibaba Nacos Quick Start](https://sca.aliyun.com/docs/2025.x/user-guide/nacos/quick-start/)
- [Nacos 3.3 升级与客户端兼容性说明](https://nacos.io/en/docs/latest/manual/admin/upgrading/)

## 3. CI 测试拓扑与覆盖范围

测试拓扑包括：

- Nacos Server 3.3.0；
- 九个正式应用服务；
- 两个独立 Provider 容器，共用 `http-client-test-provider` 服务名；
- 一个 Consumer，通过 Spring HTTP Service Clients 调用 Provider；
- Consumer 使用 `X-Correlation-Id` 验证关联 ID 传播。

| 编号 | 验证内容 | Run #44 | Run #45 |
|---|---|---|---|
| T01 | Compose 配置校验 | PASS | PASS |
| T02 | Maven Reactor / `clean verify` | PASS | PASS |
| T03 | 依赖树生成与 Artifact 上传 | PASS | PASS |
| T04 | Nacos readiness 与服务注册 | PASS | PASS |
| T05 | Consumer 按服务名调用 Provider | PASS | PASS |
| T06 | 双 Provider 实例负载均衡 | PASS | PASS |
| T07 | Correlation ID 传播 | PASS | PASS |
| T08 | Provider 停止、剔除、恢复注册 | PASS | PASS |
| T09 | Nacos 暂时不可用及恢复 | PASS | PASS |
| T10 | 服务优雅停止及实例注销 | PASS | PASS |
| T11 | Compose 环境清理 | PASS | PASS |

Run #45 的关键步骤均为 success。失败日志收集步骤因无失败而 skipped，Compose 清理步骤成功。

## 4. 实际依赖树审计

### 4.1 证据来源

- Workflow Run： [Run #45](https://github.com/david606/data-platform/actions/runs/47603964683)
- Artifact：`resolved-dependency-trees`
- Artifact ID：`15967509760`
- Artifact 文件：`run-45-resolved-dependency-trees.zip`
- Artifact SHA-256：`4505567c03bedbeab12d440037432b40fe5610ab9e4d1051990a0fe9037ab0a9`

### 4.2 已检查文件

- `platform-http-client-starter/target/http-client-starter-dependency-tree.txt`
- `services/gateway/target/gateway-dependency-tree.txt`

### 4.3 审计结果

| 依赖 | 实际解析版本 | 结论 |
|---|---:|---|
| Spring Boot RestClient Starter | 4.0.0 | PASS |
| Spring Cloud LoadBalancer Starter | 5.0.0 | PASS |
| Spring Cloud LoadBalancer | 5.0.0 | PASS |
| Spring Cloud Alibaba Nacos Discovery Starter | 2025.1.0.0 | PASS |
| Nacos Client | 3.1.1 | PASS |
| OpenFeign | 未发现 | PASS |

该审计针对上述两份模块依赖树，不应扩大解释为仓库每个模块、每种运行环境的所有依赖都已逐一审计。

## 5. Nacos API 与鉴权测试边界

CI 使用 Nacos 3.x API：

| 用途 | API |
|---|---|
| Console readiness | `/v3/console/health/readiness` |
| 服务实例列表 | `/nacos/v3/client/ns/instance/list?serviceName=...` |

CI 当前显式关闭 Nacos Client API 鉴权，以验证服务发现和 HTTP 调用链路本身。测试环境会动态生成 Nacos token 与 Server identity 值；这不等同于对生产凭据管理的验收。

以下事项仍未通过本轮 CI 验证：

1. Client API、Admin API、Console API 三类鉴权开启后的独立行为；
2. 应用运行账号与管理员账号分离；
3. Namespace 与服务资源级 RBAC 权限边界；
4. 未授权注册、查询、管理请求的拒绝行为；
5. Secret 注入、凭据轮换和生产集群网络隔离；
6. Nacos gRPC 端口在目标部署网络中的连通性。

Nacos 内置鉴权应按官方安全说明用于可信内部网络中的访问控制，不应视为可替代网络隔离的强安全边界。生产方案需单独完成安全设计和验证。

参考：
- [Nacos Authorization](https://nacos.io/en/docs/latest/manual/admin/auth/)
- [Nacos Access Credentials](https://nacos.io/en/docs/latest/manual/user/auth/)
- [Nacos Java SDK Usage](https://nacos.io/en/docs/latest/manual/user/java-sdk/usage/)

## 6. GitHub Actions 证据

| Run | HEAD | 结论 | 作用 |
|---|---|---|---|
| [Run #44](https://github.com/david606/data-platform/actions/runs/47603458407) | `1c593dd52a3f5f7fb40d5e48496bd028b038ea40` | **Success** | 完整集成验证 |
| [Run #45](https://github.com/david606/data-platform/actions/runs/47603964683) | `d4ace4c49d57a51d4cda1532949eabd53d7760cd` | **Success** | 超时保护及最新 HEAD 验证 |

Run #45 在 CI 探针中增加了 curl 连接超时和总请求超时，并增加阶段日志标记，降低探针无限等待风险。Run #45 对应当前 PR HEAD。

## 7. 本阶段交付与未完成事项

### 已完成

- Nacos 测试服务端升级到 3.3.0；
- CI 验证 Nacos readiness、服务注册/发现、HTTP Service Client 调用、负载均衡、关联 ID 传播、Provider 生命周期、Nacos 故障恢复及服务注销；
- Maven resolved dependency tree 生成、归档和实际版本核验；
- 确认已审计的 HTTP Client 模块和 Gateway 依赖树未引入 OpenFeign；
- CI 集成探针加入请求超时保护。

### 尚未完成

- 生产 Nacos 鉴权、Namespace、RBAC 和最小权限设计及自动化验收；
- 本机 Docker/Nacos 真实环境验证；
- 目标生产环境网络、gRPC 端口、Secret 管理和凭据轮换验证。

## 8. 最终验收判定

- **08-04C-04 CI 集成验收：PASS。**
- **运行时依赖树审计：PASS（限本报告列出的两份模块依赖树）。**
- **HTTP Client 不引入 OpenFeign：PASS（限本报告列出的两份模块依赖树）。**
- **生产鉴权与部署验收：NOT YET VERIFIED。**
- **08-04C 整体技术基线冻结：暂缓，等待生产鉴权方案及对应验证。**

PR #4 保持 Draft / Open，不自动合并。完成鉴权专项设计与带鉴权 CI 验证前，不将生产安全验收标记为通过。
