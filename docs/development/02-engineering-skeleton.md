# 工程骨架初始化记录 V1.0

> 文档类型：工程实施记录（不是第二份工程结构设计）  
> 状态：初始代码骨架已提交；GitHub Actions 已完成一次 Java 21 + Maven 全量构建与九个应用上下文测试；Compose 配置验证已加入后续 CI，容器启动仍待验证  
> 权威依据：[工程结构与 Maven 模块设计 V1.0](01-engineering-structure.md)  
> 维护责任：工程负责人  
> 用途：记录首轮工程骨架实际创建范围、技术基线、验证状态和未完成事项。

## 1. 本轮交付

已在仓库根目录创建 Maven 聚合工程，包含：

- `platform-bom`：集中管理 Spring Boot 与内部模块依赖版本。
- `platform-contracts`：跨服务公开事件信封和 API 错误模型初始类型。
- `platform-common-core`：通用 CorrelationId 类型。
- `platform-observability-starter`：统一请求关联 ID Filter 自动配置。
- 九个应用模块：Gateway、Identity、Platform Management、Ingestion、Pipeline、Scheduler、Task Control、Worker Runtime、Data Service。
- `integration-tests`：后续跨服务集成测试聚合入口。
- `deploy/docker/Dockerfile.service`：按 Maven 模块参数构建独立应用镜像的通用 Dockerfile。
- `deploy/compose/compose.yaml`：九个应用的开发启动编排，端口绑定到本机 loopback。
- `.github/workflows/ci.yml`：Java 21 环境下执行 Maven reactor `clean verify` 的 CI 工作流。

九个应用均有独立 Spring Boot 启动类、独立端口配置、Actuator health/info 端点和最小上下文测试。

## 2. 当前技术基线

| 项目 | 当前选择 | 状态 |
|---|---|---|
| Java | 21 | 初始基线，需在开发/CI 环境核验 |
| Spring Boot | 4.2.0 | 初始依赖基线 |
| Maven | 3.9.9（容器构建镜像） | 镜像构建基线；开发机 Maven 版本仍需统一 |
| Web | Spring MVC | 九个应用的最小 HTTP 运行入口 |
| Health | Spring Boot Actuator | 暴露 health/info，启用 liveness/readiness probes |
| 请求关联 | `X-Correlation-Id` | Starter 自动生成/校验并写入 MDC |
| 容器 | Dockerfile + Compose | 已提交配置，尚未执行构建与启动验证 |

版本选择依据：
- Spring Boot 4.2.0 的系统要求为 Java 17 或更高版本，Maven 3.6.3 或更高版本。
- 本工程暂选 Java 21，作为首期 LTS 运行基线；没有使用非 LTS 的最新 Java 版本。
- 版本升级需在统一 BOM 中进行，并由 CI 验证。

## 3. 边界与本轮不包含项

本轮创建的是应用骨架，不是完整业务平台：

1. 九个服务尚无真实业务用例、业务数据表和 Repository。
2. MySQL、Redis、Kafka、Doris 尚未加入 Compose；应用当前不依赖这些基础设施，因此本轮 Compose 只用于验证九个 HTTP 应用能否启动。
3. Kafka Topic、消息 Schema 细节、数据库迁移、Doris 表模型、任务状态机和订单/支付/退款处理尚未实现。
4. Gateway 尚未配置真实路由和认证策略。
5. Identity 尚未实现用户、组织、角色和权限业务。
6. Platform Management 的 Platform、Resource、Metadata 包级边界将在业务实现时继续落实。
7. Dockerfile 采用通用构建参数；实际镜像构建尚未执行。
8. Maven Wrapper 文件尚未加入；当前 CI 使用 Runner 预装的 Maven。后续统一 Wrapper 后再切换开发命令。
9. 生产部署、密钥管理、服务间认证、HA、容量和网络策略均不在本轮验收范围。

## 4. 验证状态

| 验证项 | 状态 | 说明 |
|---|---|---|
| GitHub 文件写入 | 已完成 | 文件已写入 main 并通过仓库树核验 |
| 九个应用模块目录与启动类 | 已完成（静态核验） | 已核对模块路径和启动类存在 |
| 根 POM / BOM 结构 | 通过 | GitHub Actions 的 `mvn -B -ntp clean verify` 成功 |
| Java 编译 | 通过 | CI 使用 Java 21，Maven reactor 全量构建成功 |
| 单元/上下文测试 | 通过（基础上下文测试） | 九个应用各执行 1 个 Spring Boot 上下文测试，9/9 通过；尚无业务逻辑测试 |
| Spring Boot 服务启动 | 待执行 | 尚未启动任一应用进程 |
| Actuator health 检查 | 待执行 | 端点配置已提交，未实际请求 |
| Docker 镜像构建 | 待执行 | 未执行 Docker build |
| Compose 配置 | 通过 | GitHub Actions 中 `docker compose -f deploy/compose/compose.yaml config --quiet` 已成功；九服务容器启动仍待执行 |
| GitHub Actions CI | 已运行成功（基线提交） | 提交 `1dde34f` 对应的 `clean verify` 成功；九个应用和公共模块均为 SUCCESS。后续已增加 Compose 配置检查与同分支并发去重；Compose 配置检查在提交 `f70a807` 对应运行中已通过，完整 Maven 验证正在执行 |

**不得将静态文件存在描述为构建通过，也不得将配置存在描述为服务已经启动。**

## 5. 下一轮必须完成的工程验收

按顺序执行：

1. 生成并提交 Apache Maven Wrapper（优先采用官方 only-script 类型），固定 Maven 发行版和校验和。
2. 在 Java 21 + Maven Wrapper 环境执行 `./mvnw -B -ntp clean verify`，统一本地和 CI 构建入口。
3. 对九个应用分别执行独立构建，确认可执行 JAR 产物。
4. 启动九个服务，逐个检查 `/actuator/health`、`/actuator/health/liveness` 和 `/actuator/health/readiness`。
5. Compose 配置检查已通过；下一步构建并启动九个应用容器。
6. 根据实际验证结果更新本文状态，不得预先勾选通过。

通过上述验收后，再增加 MySQL、Redis、Kafka、Doris 的开发基础设施编排，并开始首个订单、支付、退款业务闭环。
