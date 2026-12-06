# 08-04C-04 Nacos 服务发现真实环境集成验证报告

- **状态**：CI 集成验收 PASS；运行时依赖树与生产鉴权仍待补充验证
- **日期**：2026-12-06
- **仓库**：`david606/data-platform`
- **PR**：[PR #4](https://github.com/david606/data-platform/pull/4)（Draft，未合并）
- **分支**：`feat/08-04c-http-client-starter`
- **已通过 CI 的 HEAD**：`51c3f5a68d009e78a67f93a59473df6f810fb179`
- **分支状态快照**：本次同步前 PR HEAD 为 `074c627c15d1aec6e080e4594c30fbe0671baabb`。其后续提交仅清理旧的独立 HTTP Client 测试 Compose 文件与脚本；当前生效测试拓扑仍由 `deploy/compose/compose.yaml` 和 `.github/workflows/ci.yml` 管理。
- **基线**：Java 21 / Spring Boot 4.0.0 / Spring Cloud 2025.1.0 / Spring Cloud Alibaba 2025.1.0.0

## 1. 结论摘要

本轮已完成仓库静态核验、官方兼容性核验，并在 PR #4 分支补齐 Nacos 3.3.0 的测试拓扑和 CI 自动化场景。

当前已取得最新 PR HEAD 对应的完整 GitHub Actions 成功记录。CI 已覆盖 Nacos 3.3.0 readiness、服务注册、Consumer 服务名调用、双 Provider 负载均衡、Correlation ID 传播、Provider 生命周期、Nacos 暂时不可用与恢复、服务注销。仍未完成的事项为运行时依赖树留证及生产鉴权/Namespace/最小权限验证：

1. 原仓库使用 Nacos Server 2.5.1，与 Spring Cloud Alibaba 2025.1.0.0 管理的 Nacos Client 3.1.1 及默认 `public` Namespace 配置存在版本/命名空间兼容风险。
2. 已将测试环境调整为 Nacos Server 3.3.0，并将健康检查、实例列表查询切换为 Nacos 3.x API。
3. 已补充双 Provider 实例、Consumer 服务名调用、负载均衡、Correlation ID 传播、实例停止/恢复，以及 Nacos 暂时不可用/恢复的 CI 验证步骤。
4. 当前 HEAD `51c3f5a68d009e78a67f93a59473df6f810fb179` 的 GitHub Actions Run `47602037972` 已完整成功；单一 CI Job 的所有步骤均成功，日志收集因无失败而跳过。

**因此 08-04C-04 的 CI 集成验收判定为 PASS；整体技术基线冻结仍需补齐运行时依赖树和生产鉴权专项验证。**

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
| Maven resolved dependency tree | 尚未生成并归档可审计证据 | TODO |
| 当前 HEAD 真实服务注册/发现 | Run `47602037972` 全部集成步骤成功 | PASS（CI） |

## 4. CI 自动化覆盖范围

当前 `.github/workflows/ci.yml` 已增加以下测试步骤：

| 测试编号 | 测试内容 | 当前证据状态 |
|---|---|---|
| T01 | Nacos 3.3.0 readiness | PASS（Run `47602037972`） |
| T02 | 九个业务服务及测试服务注册 | PASS（Run `47602037972`） |
| T03 | Nacos 实例列表与健康状态核验 | PASS（Run `47602037972`） |
| T04 | Consumer 通过服务名调用 Provider | PASS（Run `47602037972`） |
| T05 | 两个 Provider 实例负载均衡、Correlation ID 传播 | PASS（Run `47602037972`） |
| T06 | Provider 停止后的实例剔除、剩余实例调用、恢复注册 | PASS（Run `47602037972`） |
| T07 | Nacos 暂时停止时 Consumer readiness 与缓存实例调用、Nacos 恢复后重新注册 | PASS（Run `47602037972`） |
| T08 | 服务优雅停止及 Nacos 实例注销 | PASS（Run `47602037972`） |

CI 测试拓扑：
- Nacos Server 3.3.0；
- 九个正式应用服务；
- 两个独立 Provider 容器，共用 `http-client-test-provider` 服务名；
- 一个 Consumer，通过 `@ImportHttpServices` 和 HTTP Service Client 调用 Provider；
- Consumer 通过 `X-Correlation-Id` 请求头触发关联 ID 传播验证。

CI 中显式关闭 Nacos Client API 鉴权，仅用于隔离的临时测试环境。每次运行动态生成 Nacos token 和 Server identity 值。该测试不代表生产鉴权、账号权限、Namespace 隔离或密钥管理已通过。

## 5. GitHub Actions 证据

| Run | HEAD | 状态 | 验收用途 |
|---|---|---|---|
| [Run #33](https://github.com/david606/data-platform/actions/runs/47601572928) | `90716128...` | Cancelled | 早期迭代，不作为证据 |
| [Run #34](https://github.com/david606/data-platform/actions/runs/47601599787) | `4d913d47...` | Cancelled | 早期迭代，不作为证据 |
| [Run #35](https://github.com/david606/data-platform/actions/runs/47601609652) | `64c042df...` | Cancelled | 早期迭代，不作为证据 |
| [Run #36](https://github.com/david606/data-platform/actions/runs/47602037972) | `51c3f5a...` | **Success** | 当前集成验收证据 |

Run #36 的 Job `verify` 全部成功：
- Compose 配置校验：成功；
- `./mvnw -B -ntp clean verify`：成功；
- Nacos 与全部服务构建启动：成功；
- 集成验证脚本（readiness、注册、HTTP 调用、双实例负载均衡、Correlation ID、Provider 生命周期、Nacos 故障恢复、服务注销）：成功；
- Compose 清理：成功。

当前 PR HEAD 为 `51c3f5a68d009e78a67f93a59473df6f810fb179`，与 Run #36 的 HEAD 完全一致。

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

1. **运行时依赖树尚未归档**：Maven clean verify 成功，但需要单独生成可审计的 resolved dependency tree，并检查 Nacos Client 与 HTTP Client 依赖收敛。
2. **本机真实环境未核验**：本轮没有连接用户本地 Docker、Nacos 或 Mac 进程，不能声称完成本地真实环境测试。
3. **生产鉴权未验证**：CI 显式关闭 Client API 鉴权；生产开启鉴权、Namespace、账号和最小权限仍需单独验证。
4. **运行时依赖树未留证**：虽然 POM/BOM 静态基线正确，但当前 HEAD 的 Maven Reactor 和实际 resolved dependency tree 尚无完整成功证据。
5. **生产鉴权未验收**：CI 为隔离测试关闭 Client API 鉴权；生产开启鉴权、Namespace、账号和最小权限仍需单独验证。

## 8. 最终验收判定

**08-04C-04 CI 集成验收：PASS。** Run #36 在当前 PR HEAD 上完整成功，八项集成场景均通过。

**08-04C 技术基线冻结：暂缓。** 仍需完成：
- 归档 Maven resolved dependency tree，核对 Nacos Client 实际版本及依赖收敛；
- 确认 HTTP Client 路径未意外引入 OpenFeign；
- 单独设计并验证生产 Nacos 鉴权、Namespace 和最小权限。

PR #4 继续保持 Draft，不自动合并。08-05 暂不启动，先完成运行时依赖审计。
