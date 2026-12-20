# 九服务本地生命周期管理（`scripts/dev/services.sh`）

> **文档性质**：开发者使用说明（派生材料）。权威定义在脚本本身与
> [`services.sh`](../../../scripts/dev/services.sh)；本文不重新定义任何服务契约。
> **适用范围**：macOS 本地开发（宿主进程 + Docker 基础设施）。

## 1. 用途

为九个 Spring Boot 应用服务提供统一的本地生命周期入口：

| 命令 | 作用 |
|---|---|
| `preflight` | 启动前置检查，不启动任何东西 |
| `start` | 按依赖顺序启动，等每个服务健康后再启动下一个 |
| `stop` | 只停止**由本脚本启动**的服务 |
| `status` | 展示 PID、端口、进程身份校验结果、状态、日志位置 |
| `health` | 探测九个服务的 `/actuator/health` |

替代此前依赖 `/tmp/f106b-launch.sh`、Terminal.app 窗口和手工 PID 的做法。

## 2. 环境要求

- **Java 21**（`preflight` 会校验主版本）
- **Maven Wrapper**（仓库自带 `mvnw`，需可执行）
- **Bash 3.2 或更高**（macOS 自带即为 3.2.57，脚本按此兼容性编写）
- **Docker**（仅用于基础设施；本脚本**不**用 Docker 启动应用服务）
- 无额外运行时依赖：不需要 Python、Node.js、Homebrew 工具或 GNU coreutils

## 3. 配置前提

本脚本**直接读取** `deploy/compose/secrets/*`，**不依赖任何 `.env` 文件**。

必需 secret 文件（缺失时 `preflight` 会失败）：

```
identity_gateway_token
identity_api_keys.yaml
platform_management_db_password
ingestion_db_password
pipeline_db_password
task_control_db_password
worker_runtime_db_password
data_service_db_password
```

缺失时先用现有脚本生成：`./scripts/dev/secrets-gen.sh`。

> **注意（已知未解决的配置约定差异）**：仓库文档主线规定 `.env.local`，
> 但当前环境实际由 `deploy/compose/.env` 驱动。本脚本刻意**不**在这两者之间
> 做迁移或覆盖 —— 它绕开两者，直接读 secret 文件。该差异本身**尚未修复**，
> 详见 `F1-07` 与 `P1-03` 执行报告。

基础设施需先就绪（本脚本只检查连通性，不负责启动）：

```bash
./scripts/dev/compose.sh up -d mysql kafka kafka-topic-init nacos
```

## 4. 常用命令

```bash
# 启动前检查（推荐每次先跑）
./scripts/dev/services.sh preflight

# 启动全部九个服务（按依赖顺序，逐个等待健康）
./scripts/dev/services.sh start

# 只启动某几个
./scripts/dev/services.sh start identity gateway

# 查看状态
./scripts/dev/services.sh status

# 健康检查
./scripts/dev/services.sh health

# 停止全部（逆序）
./scripts/dev/services.sh stop

# 只停止某个
./scripts/dev/services.sh stop gateway
```

可从任意工作目录调用 —— 脚本按自身位置解析仓库根目录。

## 5. 启动顺序

```
identity(8082)  scheduler(8086)
        ↓
pipeline(8085)  platform-management(8083)
        ↓
ingestion(8084) → task-control(8087) → worker-runtime(8088)
        ↓
data-service(8089)
        ↓
gateway(8081)   ← 最后，其 lb:// 路由需要下游已注册到 Nacos
```

每个服务必须报告 `UP` 后才会启动下一个，避免依赖方看到空注册表。

## 6. 状态与日志位置

```
.run/local/services/<service>.state        运行状态（PID、主类、启动时间）
.run/local/services/logs/<service>.log     服务输出（追加写，不覆盖历史）
```

两处均已被 `.run/.gitignore` 的 `local/` 规则忽略，**不会进入 Git**。

状态文件是扁平 `KEY=VALUE`，不通过 `source` 加载，损坏的行无法执行任意代码。

## 7. 进程安全模型

`mvnw spring-boot:run` 会 fork 一个子 JVM（父进程是 Maven）。因此脚本记录
**两个 PID** 加应用 JVM 的启动时间，并且只有在以下三条**同时成立**时才认为
某个 PID 属于自己：

1. 进程存活；
2. 命令行包含预期主类；
3. 启动时间与启动时记录的值一致。

第 3 条是 PID 复用的防线：内核把 PID 分配给无关进程后，启动时间必然不同，
脚本会拒绝操作。

因此：

- **`stop` 绝不按端口 kill**，也**不只凭 PID 文件**杀进程；
- PID 被复用时**拒绝停止**（报 `FOREIGN_PROCESS`）；
- 超时后**报告未正常退出，不自动升级为 SIGKILL**。

`status` 的五种状态：

| 状态 | 含义 |
|---|---|
| `RUNNING` | 状态文件存在，PID 存活且身份校验通过 |
| `STOPPED` | 无状态文件（未由本脚本启动，或已干净停止） |
| `STALE_PID` | 状态文件存在，但 PID 已不存在 |
| `FOREIGN_PROCESS` | 状态文件存在，PID 存活但身份不匹配 |
| `UNKNOWN` | 状态文件损坏或字段缺失 |

## 8. 凭证处理

- 从 `deploy/compose/secrets/*` 读入并 export 到子进程环境；
- **从不打印**、**从不作为命令行参数**（argv 可被 `ps` 看到，环境变量不行）、
  **从不写入**状态文件或日志；
- `preflight` 只检查文件**存在且非空**，不读值、不回显。

## 9. 常见失败处理

| 现象 | 原因 | 处理 |
|---|---|---|
| `preflight` 报某 secret `missing or empty` | 未生成或文件为空 | `./scripts/dev/secrets-gen.sh` |
| `preflight` 报 `NOT reachable` | 基础设施未启动 | `./scripts/dev/compose.sh up -d mysql kafka kafka-topic-init nacos` |
| `start` 报 `already in use by a process not managed here` | 端口被其他进程（含旧启动器）占用 | 先确认占用者：`lsof -nP -iTCP:<port> -sTCP:LISTEN`。若确为旧实例，用 `kill -TERM <pid>` 手工停止后再 `start` |
| `start` 报 `did not become healthy within Ns` | 启动失败或超时 | 查看 `.run/local/services/logs/<svc>.log`；脚本会打印错误摘要。可提高 `DP_START_TIMEOUT` |
| `stop` 报 `did not exit within Ns` | 服务未响应 SIGTERM | 脚本不强制杀。检查日志后手工处理 |
| `status` 显示 `FOREIGN_PROCESS` | PID 被复用或状态文件不匹配 | 确认该 PID 实际是什么进程，然后手工清理状态文件 `.run/local/services/<svc>.state` |
| `status` 显示 `STALE_PID` | 服务已死但状态残留 | 直接 `stop <svc>` 会自动清理；或下次 `start` 时自动替换 |

## 10. 可调参数

| 变量 | 默认 | 说明 |
|---|---|---|
| `DP_START_TIMEOUT` | `180` | 等待单个服务健康的上限（秒） |
| `DP_STOP_TIMEOUT` | `30` | SIGTERM 后等待优雅退出的上限（秒） |
| `DP_STATE_DIR` | `.run/local/services` | 状态与日志目录 |
| `DP_LOG_DIR` | `$DP_STATE_DIR/logs` | 日志目录 |

## 11. 退出码

| 码 | 含义 |
|---|---|
| `0` | 成功 |
| `1` | 失败（preflight 未过、启动失败、健康检查未通过、拒绝停止等） |
| `2` | 用法错误（未知命令、无参数） |

## 12. 测试

```bash
./scripts/dev/tests/services.test.sh
```

测试**不会**停止或干扰当前正在运行的九个服务：所有进程身份、状态分类、
停止防护的验证都使用独立合成进程与临时目录，并在结束时清理。
