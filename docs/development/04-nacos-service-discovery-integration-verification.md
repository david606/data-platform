# 08-04C-04 Nacos 服务发现真实环境集成验证报告

- **状态**：BLOCKED（最新提交尚未完成 CI 集成验收）
- **日期**：2026-12-06
- **仓库**：`david606/data-platform`
- **PR**：[PR #4](https://github.com/david606/data-platform/pull/4)（Draft，未合并）
- **分支**：`feat/08-04c-http-client-starter`
- **代码/配置核验 HEAD**：`52b5b069e42f1cc2e4a40318f4c3c2a00c3edfc7`
- **分支状态快照**：本次同步前 PR HEAD 为 `074c627c15d1aec6e080e4594c30fbe0671baabb`。其后续提交仅清理旧的独立 HTTP Client 测试 Compose 文件与脚本；当前生效测试拓扑仍由 `deploy/compose/compose.yaml` 和 `.github/workflows/ci.yml` 管理。
- **基线**：Java 21 / Spring Boot 4.0.0 / Spring Cloud 2025.1.0 / Spring Cloud Alibaba 2025.1.0.0

## 1. 结论摘要

本轮已完成仓库静态核验、官方兼容性核验，并在 PR #4 分支补齐 Nacos 3.3.0 的测试拓扑和 CI 自动化场景。

当前不能判定真实集成验收通过，原因是：

1. 原仓库使用 Nacos Server 2.5.1，与 Spring Cloud Alibaba 2025.1.0.0 管理的 Nacos Client 3.1.1 及默认 `public` Namespace 配置存在版本/命名空间兼容风险。
2. 已将测试环境调整为 Nacos Server 3.3.0，并将健康检查、实例列表查询切换为 Nacos 3.x API。
3. 已补充双 Provider 实例、Consumer 服务名调用、负载均衡、Correlation ID 传播、实例停止/恢复，以及 Nacos 暂时不可用/恢复的 CI 验证步骤。
4. 这些变更尚未在当前 HEAD 上获得一次完整、成功的 GitHub Actions 运行结果。现有 Run #35 使用旧提交 `64c042df7def05743605837dc355bd31b2e893be`，不能作为当前版本验收证据。

**因此本报告结论为 BLOCKED，而不是 PASS。**

## 2. 官方兼容性核验

### 2.1 Spring 技术基线

Spring Cloud Alibaba 官方版本矩阵确认：

- Spring Cloud Alibaba 2025.1.0.0 对应 Spring Boot 4.0.x、Spring Cloud 2025.1.x。
- 该版本对应的 Nacos Client 版本为 3.1.1。
- Nacos 3.x 服务端兼容 3.x 客户端。

参考：
- [Spring Cloud Alibaba 2025.x 版本说明](https://sca.aliyun.com/docs/2025.x/overview/version-explain/)
- [Nacos 3.3 升级与客户端兼容性说明](https://nacos.io/en/docs/latest/manual/admin/upgrading/)

### 2.2 原 Nacos 2.5.1 配置问题

原 `deploy/compose/compose.yaml` 使用 `nacos/nacos-server:v2.5.1`，而服务配置的 Namespace 为空。Spring Cloud Alibaba 2025.x 官方快速开始文档要求：使用 `public` 或空字符串 ID 的 Namespace 时，应升级至 Nacos Server 3.x。

参考：[Spring Cloud Alibaba Nacos Quick Start](https://sca.aliyun.com/docs/2025.x/user-guide/nacos/quick-start/)

### 2.3 Nacos 3.x API

已按 Nacos 3.x 官方 API 调整 CI：

| 用途 | API |
|---|---|
| Console readiness | `http://nacos:8080/v3/console/health/readiness` |
| 服务实例列表 | `http://nacos:8848/nacos/v3/client/ns/instance/list?serviceName=...` |

Nacos 3.x readiness 返回统一响应中的 `data=ok`；实例列表位于 `data` 数组，不再使用旧脚本中的 `hosts` 结构。

参考：
- [Nacos Console API](https://nacos.io/docs/latest/manual/admin/console-api/)
- [Nacos Client API](https://nacos.io/docs/latest/manual/user/open-api/)

## 3. 当前仓库静态核验

| 项目 | 核验结果 | 状态 |
|---|---|---|
| Root Maven POM | Boot 4.0.0 / Cloud 2025.1.0 / SCA 2025.1.0.0 | PASS（静态） |
| Platform BOM | 导入 Spring Boot、Spring Cloud、Spring Cloud Alibaba BOM | PASS（静态） |
| HTTP Client Starter | RestClient + Spring Cloud LoadBalancer；未引入 OpenFeign | PASS（静态） |
| Nacos Client 版本 | 由 Spring Cloud Alibaba BOM 管理，官方矩阵为 3.1.1 | PASS（官方矩阵） |
| Nacos Server 镜像 | Compose 已调整为 3.3.0 | PASS（静态） |
| Nacos 3.x readiness/API | CI 已切换到 3.x 接口与响应结构 | PASS（静态） |
| Maven resolved dependency tree | 当前 HEAD 尚无完整 CI 结果 | BLOCKED |
| 当前 HEAD 真实服务注册/发现 | 当前 HEAD 尚无完整 CI 结果 | BLOCKED |

## 4. CI 自动化覆盖范围

当前 `.github/workflows/ci.yml` 已增加以下测试步骤：

| 测试编号 | 测试内容 | 当前证据状态 |
|---|---|---|
| T01 | Nacos 3.3.0 readiness | NOT RUN（当前 HEAD） |
| T02 | 九个业务服务及测试服务注册 | NOT RUN（当前 HEAD） |
| T03 | Nacos 实例列表与健康状态核验 | NOT RUN（当前 HEAD） |
| T04 | Consumer 通过服务名调用 Provider | NOT RUN（当前 HEAD） |
| T05 | 两个 Provider 实例负载均衡、Correlation ID 传播 | NOT RUN（当前 HEAD） |
| T06 | Provider 停止后的实例剔除、剩余实例调用、恢复注册 | NOT RUN（当前 HEAD） |
| T07 | Nacos 暂时停止时 Consumer readiness 与缓存实例调用、Nacos 恢复后重新注册 | NOT RUN（当前 HEAD） |
| T08 | 服务优雅停止及 Nacos 实例注销 | NOT RUN（当前 HEAD） |

CI 测试拓扑：
- Nacos Server 3.3.0；
- 九个正式应用服务；
- 两个独立 Provider 容器，共用 `http-client-test-provider` 服务名；
- 一个 Consumer，通过 `@ImportHttpServices` 和 HTTP Service Client 调用 Provider；
- Consumer 通过 `X-Correlation-Id` 请求头触发关联 ID 传播验证。

CI 中显式关闭 Nacos Client API 鉴权，仅用于隔离的临时测试环境。每次运行动态生成 Nacos token 和 Server identity 值。该测试不代表生产鉴权、账号权限、Namespace 隔离或密钥管理已通过。

## 5. GitHub Actions 证据

| Run | HEAD | 状态 | 是否可用于当前验收 |
|---|---|---|---|
| [Run #33](https://github.com/david606/data-platform/actions/runs/47601572928) | `90716128...` | Cancelled | 否 |
| [Run #34](https://github.com/david606/data-platform/actions/runs/47601599787) | `4d913d47...` | Cancelled | 否 |
| [Run #35](https://github.com/david606/data-platform/actions/runs/47601609652) | `64c042df...` | 当时 In Progress | 否；不是当前 HEAD，且不包含最后追加的 Nacos 故障恢复测试 |

本次同步前 PR HEAD 为 `074c627c15d1aec6e080e4594c30fbe0671baabb`；Nacos/CI 测试代码与配置基线为 `52b5b069e42f1cc2e4a40318f4c3c2a00c3edfc7`。截至本报告编写时，未取得该代码/配置基线对应的完整 CI 成功记录。

## 6. 本轮已提交的变更

以下提交均位于 PR #4 分支，没有合并到 main：

| Commit | 内容 |
|---|---|
| `dedfb718` | Compose 测试环境切换至 Nacos Server 3.3.0，加入双 Provider/Consumer 测试服务及 Nacos Console 端口 |
| `067e8811` | CI 增加 Nacos 3.x readiness、实例注册、HTTP 服务发现、负载均衡和生命周期验证 |
| `90716128` | 增加 Consumer HTTP 探针端点，暴露实际 Provider Client 调用 |
| `4d913d47` | 部署架构文档更新为 Nacos 3.3.0 |
| `64c042df` | 补充 Nacos 3.3 本地测试鉴权参数说明 |
| `52b5b069` | CI 增加 Nacos 暂时不可用及恢复后的重新注册验证 |
| `c6005e62` | 补充 Nacos 与 HTTP Service Clients 集成测试拓扑说明 |

PR #4 仍为 Draft，未合并；main 未因本轮操作而修改。

## 7. 未完成事项与风险

1. **当前 HEAD 的完整 CI 尚未通过**：不能将 Compose 配置正确等同于 Nacos 服务已经启动并完成注册。
2. **本机真实环境未核验**：本轮没有连接用户本地 Docker、Nacos 或 Mac 进程，不能声称完成本地真实环境测试。
3. **生产鉴权未验证**：CI 显式关闭 Client API 鉴权；生产开启鉴权、Namespace、账号和最小权限仍需单独验证。
4. **运行时依赖树未留证**：虽然 POM/BOM 静态基线正确，但当前 HEAD 的 Maven Reactor 和实际 resolved dependency tree 尚无完整成功证据。
5. **Nacos 故障恢复语义需以 CI 实测为准**：缓存实例可用性、Consumer readiness 和客户端重新注册必须以运行结果判定。

## 8. 最终验收判定

**08-04C-04：BLOCKED。**

解除 BLOCKED 的必要条件：

- 当前 PR HEAD 对应的 GitHub Actions 完整运行成功；
- Maven Reactor 构建成功；
- Nacos 3.3.0 readiness 成功；
- 九个服务及测试服务均成功注册；
- Consumer 真实通过服务名调用 Provider；
- 两个 Provider 实例均被负载均衡调用；
- Correlation ID 成功传播；
- 实例停止、恢复及注销测试通过；
- Nacos 暂时不可用及恢复测试通过；
- 取得运行时依赖树并确认没有意外引入 OpenFeign 或业务系统旧 Spring 依赖。

在上述证据齐备之前，不进入 08-05，不合并 PR #4。
