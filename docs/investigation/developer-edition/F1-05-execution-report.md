# F1-05 执行报告：macOS 宿主机运行环境切换

> **文档类型**：阶段执行记录（**派生材料**，非权威设计）。
> **状态**：F1-05A 与 F1-05B **均已执行并通过验收**。未删除任何容器或 Volume，未执行 `down`，未修改任何仓库文件、密钥、数据库或 Java 代码，未提交。
> **依据**：[F1-04 宿主机启动计划](F1-04-host-start-plan.md)（§7.2 的 Nacos 重建方案、§8.3 的容器停止方案）。
> **关联权威文档**：`deploy/compose/compose.infrastructure.yaml`（Nacos 端口定义本体）、`deploy/compose/compose.yaml`（Compose project 定义本体）。本报告不重新定义任何契约。

---

## 0. 结论摘要

**两项受控操作全部完成，验收全部通过。**

| 阶段 | 操作 | 结果 |
|---|---|---|
| **F1-05A** | 只重建 `data-platform-nacos-1` | ✅ 新容器 `e333a5db…` 替代旧容器 `ee5d8d18…`；`9848` 已发布；**Java gRPC 客户端验证通过**（含订阅推送）；数据卷与命名空间保留；MySQL/Kafka 容器 ID 未变 |
| **F1-05B** | 逐个停止九个应用容器 | ✅ 九个全部 `exited`；`8081–8089` 全部释放；三个基础设施容器 ID 与 05A 完成后一致；Volume 数量 24 → 24；孤儿容器保留 |

**关键验证结论**：
- `9848` 从 **CLOSED → OPEN**，且**不只 TCP**：真实 `nacos-client` 3.1.1 完成了服务查询、实例查询与**订阅推送**，`RESULT=GRPC_CLIENT_VERIFIED`。
- **负向对照**证明探针非误报：指向未监听端口时客户端抛 `ErrCode:-401, ErrMsg: Client not connected, current status:STARTING`——与 F1-04 记录的失败模式完全一致。
- MySQL（`476c1caa…`）与 Kafka（`2c47d21f…`）的容器 ID、`StartedAt`、`RestartCount` **逐项未变**。

---

## 1. 执行前后 Git 状态

### 1.1 执行前（实测）

| 项 | 值 |
|---|---|
| 分支 | `feature/data-service-doris-reader` |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` |
| 上游同步 | ahead 0 / behind 0 |
| 暂存区 | 空 |
| 已修改未暂存（`M`） | **10** |
| 未跟踪（`??`，`-uall` 展开） | **22** |
| stash | 0 |

**与 F1-04 报告的差异**：**无**。`M`=10、`??`=22 与 F1-04 结尾记录完全一致（22 = F1-04 的 21 + F1-04 报告自身）。**基线未被他人改动。**

### 1.2 执行后（实测）

| 项 | 执行前 | 执行后 | 变化 |
|---|---|---|---|
| 分支 | `feature/data-service-doris-reader` | 同 | **无** |
| HEAD | `67ba644c…` | `67ba644c…` | **无** |
| 暂存区 | 空 | 空 | **无** |
| `M` | 10 | **10** | **无** |
| `??` | 22 | **23** | **+1（本报告）** |
| stash | 0 | 0 | **无** |

> **`??` 从 22 → 23 的唯一原因**：本轮新增了本报告 `F1-05-execution-report.md`。除该文件外，22 个既有未跟踪文件**全部原样保留**，无一被清理或覆盖。

**Git 写操作：零。** 未执行 `add` / `commit` / `push` / `reset` / `stash` / `checkout` / `clean`。

### 1.3 文件级未变更证据

| 对象 | 证据 |
|---|---|
| `deploy/compose/.env` | mtime 仍为 `Dec 19 10:44`，大小 1494 B |
| `deploy/compose/secrets/` 全部 12 个文件 | mtime 全部未变（最早 `Dec 16 14:12`，最新 `Dec 19 21:30`） |
| Compose YAML / application YAML / Java / 脚本 | 未触碰（`git status` 的 `M` 数量未变） |

---

## 2. 执行前容器身份核实（不依赖名称猜测）

**核实方法**：对每个容器读取 `docker inspect` 的 `.Id`（完整 64 位）、`.Config.Image`、`.State.Status`、`.NetworkSettings.Ports`，以及三个 Compose 标签 `com.docker.compose.project` / `.service` / `.project.working_dir` / `.project.config_files`。身份判定以**标签 + 镜像 + 端口**三者交叉确认，不使用容器名。

### 2.1 执行前全量清单

| 容器名 | 容器 ID（前 12） | 镜像 | 状态 | 端口 | service 标签 | 分类 |
|---|---|---|---|---|---|---|
| `data-platform-mysql-1` | `476c1caaf75b` | `mysql:8.0.46` | running | `3306→127.0.0.1:3306` | `mysql` | **基础设施** |
| `data-platform-kafka-1` | `2c47d21f48c1` | `apache/kafka:4.1.2` | running | `19092→127.0.0.1:19092` | `kafka` | **基础设施** |
| `data-platform-nacos-1` | `ee5d8d186932` | `nacos/nacos-server:v2.5.1` | running | `8848→127.0.0.1:8848`（**无 9848**） | `nacos` | **基础设施** |
| `data-platform-kafka-topic-init-1` | `c3ae5469d57d` | `apache/kafka:4.1.2` | **exited (0)** 2 天前 | — | `kafka-topic-init` | 基础设施（一次性任务，已完成） |
| `data-platform-gateway-1` | `902b707ab764` | `data-platform-gateway` | running | `8081` | `gateway` | **应用** |
| `data-platform-identity-1` | `d2001e66ddbb` | `data-platform-identity` | running | `8082` | `identity` | **应用** |
| `data-platform-platform-management-1` | `bd16da9bde8d` | `data-platform-platform-management` | running | `8083` | `platform-management` | **应用** |
| `data-platform-ingestion-1` | `54321b7b7905` | `data-platform-ingestion` | running | `8084` | `ingestion` | **应用** |
| `data-platform-pipeline-1` | `1a3ce021469a` | `729385c2529a` | running | `8085` | `pipeline` | **应用** |
| `data-platform-scheduler-1` | `33f118f7751e` | `data-platform-scheduler` | running | `8086` | `scheduler` | **应用** |
| `data-platform-task-control-1` | `a135734cc481` | `data-platform-task-control` | running | `8087` | `task-control` | **应用** |
| `data-platform-worker-runtime-1` | `f746c3e5ed78` | `data-platform-worker-runtime` | running | `8088` | `worker-runtime` | **应用** |
| `data-platform-data-service-1` | `f0bad1ae2789` | `data-platform-data-service` | running | `8089` | `data-service` | **应用** |
| `1a3ce021469a_data-platform-pipeline-1` | `669b26c81dae` | `data-platform-pipeline` | **created**（未运行） | — | `pipeline` | **孤儿（必须保留）** |
| `musing_meitner` | `e97850434d26` | `apache/kafka:4.1.2` | exited (255) 5 天前 | — | *无标签* | 与本项目无关 |
| `mystifying_hofstadter` | `b28f56b5994f` | `mysql:8.0.46` | exited (1) 6 天前 | — | *无标签* | 与本项目无关 |
| `vigorous_davinci` | `d97014c38737` | `nacos/nacos-server:v2.5.1` | exited (1) 6 天前 | — | *无标签* | 与本项目无关 |

**与 F1-04 报告的一致性核对**：容器数量、名称、ID、镜像、状态、端口、Compose project（`data-platform`）、孤儿容器均**与 F1-04 完全一致**。三个无标签容器确认与本项目无关（无 `com.docker.compose.*` 标签）。**未发现差异，未触发停止条件。**

### 2.2 一个必须记录的命名陷阱

`docker inspect 1a3ce021469a` **不会**解析到孤儿容器，而是解析到**运行中的** `data-platform-pipeline-1`（其 ID 恰好以 `1a3ce021469a` 开头）。孤儿容器的**名字**是 `1a3ce021469a_data-platform-pipeline-1`（Docker 在重名时给新容器加旧容器 ID 前缀），但其**真实 ID** 是 `669b26c81dae…`。

> **本报告一律用完整 64 位 ID 引用孤儿容器**，避免此歧义。F1-04 报告中的「`1a3ce021469a_data-platform-pipeline-1`」是名字而非 ID，本轮已澄清。

### 2.3 Nacos 容器使用的 Compose 配置

`docker inspect data-platform-nacos-1` 的 `com.docker.compose.project.config_files` 标签：

```
compose.infrastructure.yaml, compose.yaml, compose.doris-poc.override.yaml
```

**是三个文件，不是五个。** 这与 F1-04 报告推测的「五个文件」不同——F1-04 依据的是 `docker compose ls` 的输出（那是 project 的**当前**文件集合），而容器标签记录的是**创建该容器时**实际使用的文件集合。

> **这一点至关重要**：`compose.local.override.yaml` 与 `compose.worker-target.override.yaml` 只覆盖 `worker-runtime` 的环境变量，对 `nacos` 无任何影响。因此用三个文件重建 Nacos 与原容器**完全等价**，且更贴近原容器的真实来源。本轮据此选择三文件集合。

**卷名解析（重建前用 `docker compose config` 实测）**：

```
volumes:
  nacos-data:
    name: data-platform_nacos-data
```

与运行中容器的挂载 `volume data-platform_nacos-data -> /home/nacos/data` **完全一致**，无卷名漂移风险。

### 2.4 MySQL / Kafka 的精确身份与 Volume 绑定

| 容器 | 完整 ID | Volume 绑定 | StartedAt | RestartCount |
|---|---|---|---|---|
| `data-platform-mysql-1` | `476c1caaf75b1b345926c4229aab59c465cd9eb02ac4c838ec2cc3a4a5ffc4db` | `data-platform-mysql-data → /var/lib/mysql`；另有 2 个 bind：`mysql/init → /docker-entrypoint-initdb.d`、`mysql/upgrade → /opt/data-platform/mysql-upgrade` | `2026-12-19T23:40:11.593970917Z` | 0 |
| `data-platform-kafka-1` | `2c47d21f48c18f26d500cffaf198c65d9ef9f69543dd32815bfbc12ae7ae24bf` | `data-platform-kafka-data → /var/lib/kafka/data`；另有 2 个匿名卷：`/etc/kafka/secrets`、`/mnt/shared/config` | `2026-12-19T23:40:11.532272542Z` | 0 |

### 2.5 执行前的端口与注册状态

- 宿主机 `8848`：**OPEN**；`9848`：**CLOSED**（阻断点确认）。
- `lsof -nP -iTCP:8081-8089 -sTCP:LISTEN`：九个端口占用者均为 `com.docke`（Docker Desktop backend）。
- Nacos 命名空间：仅 `public`（`namespace=""`，`configCount=0`）。
- Nacos 服务列表：`count=9`，九个服务名齐全。
- Nacos 实例：九个均为 `172.18.0.x:80xx`，`healthy=true`，`ephemeral=true`。

---

## 3. F1-05A：只重建 Nacos

### 3.1 环境变量准备（未修改 `.env`）

**问题**：`deploy/compose/.env` 缺 `PIPELINE_DB_PASSWORD`，而 `compose.infrastructure.yaml:14` 用 `${PIPELINE_DB_PASSWORD:?PIPELINE_DB_PASSWORD is required}` 强制要求。任何以该文件为 `--env-file` 的 Compose 命令都会立即报错退出。

**处理（严格遵守「不修改 .env」与「不使用明文占位密码」）**：

```bash
export PIPELINE_DB_PASSWORD="$(cat deploy/compose/secrets/pipeline_db_password)"
```

- ✅ **复用项目既有统一密钥入口**：`deploy/compose/secrets/pipeline_db_password` 正是 `scripts/dev/lib/dev-env.sh` 中 `dp_secret_file_for_var PIPELINE_DB_PASSWORD` 映射的权威文件。
- ✅ **未使用占位密码**：读的是真实密码（23 字节，与 `config-check.sh` 的校验一致）。
- ✅ **未在命令参数、日志或本报告中显示真实值**：仅通过 shell 变量注入；报告只记录 `len=23`。
- ✅ **未修改 `.env`**：mtime 保持 `Dec 19 10:44`。
- ✅ **未绕过配置检查**：变量确实被提供，`:?` 断言正常通过。

> 验证：补齐后 `docker compose ... config --services` 正常输出 `kafka / kafka-topic-init / mysql / nacos`；不补齐时报 `required variable PIPELINE_DB_PASSWORD is missing a value`。

### 3.2 Dry-run 确认（Docker Compose v5.5.1 支持 `--dry-run`）

```bash
docker compose --project-name data-platform --env-file deploy/compose/.env \
  -f deploy/compose/compose.infrastructure.yaml \
  -f deploy/compose/compose.yaml \
  -f deploy/compose/compose.doris-poc.override.yaml \
  up -d --no-deps --force-recreate --dry-run nacos
```

**输出（完整）**：

```
 Container data-platform-nacos-1 Recreate
 Container data-platform-nacos-1 Recreated
 Container ee5d8d186932_data-platform-nacos-1 Starting
 Container ee5d8d186932_data-platform-nacos-1 Started
```

**判定：计划只涉及 Nacos。** 无 `mysql`、无 `kafka`、无 `kafka-topic-init`、无任何应用服务。**未出现 `Network ... Creating`**（说明不会新建网络，网络已存在，无孤立网络风险）。

> 附注：dry-run 中 `ee5d8d186932_data-platform-nacos-1` 是 Compose 预演的**新容器名**（沿用 Docker 的重名加前缀规则），不代表任何真实操作。

### 3.3 实际重建

```bash
export PIPELINE_DB_PASSWORD="$(cat deploy/compose/secrets/pipeline_db_password)"
docker compose --project-name data-platform --env-file deploy/compose/.env \
  -f deploy/compose/compose.infrastructure.yaml \
  -f deploy/compose/compose.yaml \
  -f deploy/compose/compose.doris-poc.override.yaml \
  up -d --no-deps --force-recreate nacos
```

**输出**：

```
 Container data-platform-nacos-1 Recreate
 Container data-platform-nacos-1 Recreated
 Container data-platform-nacos-1 Starting
 Container data-platform-nacos-1 Started
```

**`EXIT=0`**，耗时约 2.5 秒。

**逐条对照任务书要求**：

| 要求 | 实际 |
|---|---|
| 不使用整个项目的 `up --force-recreate` | ✅ 显式指定服务 `nacos` + `--no-deps` |
| 不执行 `down` | ✅ 未执行 |
| 不删除 Volume | ✅ 未执行任何 `volume rm`；卷数量 24 → 24 |
| 不使用 `--remove-orphans` | ✅ 未使用 |
| 不修改镜像版本或环境配置 | ✅ 镜像仍 `nacos/nacos-server:v2.5.1`；`environment` 仍为 `MODE=standalone`、`NACOS_AUTH_ENABLE=false` |
| 保留现有 Nacos 数据卷 | ✅ 仍挂载 `data-platform_nacos-data → /home/nacos/data` |
| 孤儿 Pipeline 容器不清理 | ✅ 未出现清理；孤儿仍在（§6） |

---

## 4. F1-05A 验收（逐项）

### 4.1 验收 1：原容器已被同一 Compose service 的新容器替代

| 项 | 重建前 | 重建后 | 判定 |
|---|---|---|---|
| 容器 ID | `ee5d8d186932844ad5c2fff5c48592c5141ab99cab7b88b7f2a3a132e8895ab8` | `e333a5dbaaa85747960545b1e52c572a80f59acdbb141905ae5ba9931c1481e9` | ✅ **已替代** |
| `com.docker.compose.service` | `nacos` | `nacos` | ✅ **同一 service** |
| `com.docker.compose.project` | `data-platform` | `data-platform` | ✅ 同一 project |
| `config_files` | infra + compose + doris-poc | infra + compose + doris-poc | ✅ 一致 |
| 镜像 | `nacos/nacos-server:v2.5.1` | `nacos/nacos-server:v2.5.1` | ✅ 未变 |
| 网络 / IP | `data-platform_platform` = `172.18.0.4` | `data-platform_platform` = `172.18.0.4` | ✅ 一致（IP 复用） |
| 卷挂载 | `data-platform_nacos-data → /home/nacos/data` | 同 | ✅ 未变 |

### 4.2 验收 2：新容器正常运行

```
POST_NACOS_STATE=running
POST_NACOS_STARTED=2026-12-20T12:15:32.838453678Z
```

`docker ps` 显示 `data-platform-nacos-1  Up About a minute (healthy)`。

### 4.3 验收 3：宿主机 `localhost:8848` HTTP 可访问

```
curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8848/nacos/v1/console/health/readiness
attempt=1 http=502      ← 容器刚启动，standalone 初始化中
attempt=2 http=200      ← 就绪
```

✅ **HTTP 200**。（首次 502 属 standalone 启动的预期中间态，未视为失败。）

### 4.4 验收 4：宿主机 `localhost:9848` TCP 可连接

| 项 | 重建前 | 重建后 |
|---|---|---|
| 宿主机 `9848` | **CLOSED** | **OPEN**（`nc -z` → `succeeded!`） |
| 宿主机 `8848` | OPEN | OPEN |
| 宿主机 `9849` | CLOSED | **CLOSED**（未新增，符合最小化原则） |
| `docker inspect` 端口 | `{"8848/tcp":[{HostIp:127.0.0.1,HostPort:8848}]}` | `{"8848/tcp":[{"HostIp":"127.0.0.1","HostPort":"8848"}],"9848/tcp":[{"HostIp":"127.0.0.1","HostPort":"9848"}]}` |

✅ **`9848` 已发布且绑定 `127.0.0.1`（仅回环，无新增暴露面）。**

### 4.5 验收 5：真实 Nacos Java 客户端 gRPC 验证（不只 TCP）

> **本节是任务书特别强调的项。以下证据来自真实 `nacos-client` 3.1.1，不是 TCP 探测。**

**方法**：用 `./mvnw -o -pl services/identity dependency:build-classpath -DincludeScope=runtime` 取得项目**真实运行时 classpath**（8433 字节，含 `nacos-client:3.1.1`、gRPC、shaded netty），编写并编译一个探针类，直接调用 Nacos 公开 API。

**探针执行的三步**（逐步加强证据强度）：

1. `getServicesOfServer(1, 50)` — 服务列表查询，验证 gRPC 请求/响应通路。
2. `getAllInstances("identity")` — 实例查询，验证命名服务的真实数据读取。
3. `subscribe("identity", listener)` — **订阅推送**，验证服务端主动推送（gRPC 双向流），比单纯请求/响应更强。

**实际输出（原始）**：

```
STEP1_getServicesOfServer=OK count=9
STEP1_services=[task-control, identity, scheduler, data-service, pipeline, gateway, worker-runtime, platform-management, ingestion]
STEP2_getAllInstances_identity=OK count=1
STEP2_instance=172.18.0.5:8082 healthy=true ephemeral=true
STEP3_subscribe_event=received instances=1
STEP3_subscribe=OK
TOTAL_ELAPSED_MS=555
RESULT=GRPC_CLIENT_VERIFIED
```

✅ **`RESULT=GRPC_CLIENT_VERIFIED`**。总耗时 555 ms，无重试、无超时。

**负向对照（证明探针不是误报）**：把同一探针指向 `127.0.0.1:8849`（无监听，对应 gRPC 端口 9849 也未发布）：

```
Exception in thread "main" ErrCode:-401, ErrMsg: Client not connected, current status:STARTING
```

这正是 F1-04 记录在案的失败模式（`Client not connected`）。**同一份代码、同一份 classpath，8848 成功、8849 失败 ⇒ 探针确实在验证 gRPC 连接，而非假阳性。**

> **结论表述的严格性**：`nc -z 9848` 只证明 TCP 握手；上面的 `GRPC_CLIENT_VERIFIED` 证明 nacos-client 完成了 gRPC 通道建立、服务端注册信息拉取与订阅推送。二者不可混同，本报告分开记录。

**残余观察（不影响判定）**：探针结束时 Nacos shaded gRPC 打印了一条 `Received trailers on closed stream: Metadata(){2}`。这是客户端 `shutDown()` 关闭流的正常日志，发生在 `RESULT=` 之后，不影响任何结论。

### 4.6 验收 6：Nacos 原有配置、命名空间、服务注册数据仍然存在

| 项 | 重建前 | 重建后 | 判定 |
|---|---|---|---|
| 命名空间 | `[{"namespace":"","namespaceShowName":"public","configCount":0}]` | **完全相同** | ✅ 保留 |
| 服务名列表 | `count=9`，九个服务 | **`count=9`，九个服务，名称完全一致** | ✅ 保留 |
| 配置数量 | `configCount=0`（本就无配置） | `configCount=0` | ✅ 一致 |
| 数据卷目录 | `/home/nacos/data/{connection,derby-data,naming,protocol,tps}`，含 `derby-data/seg0`、`service.properties` | 同一卷重新挂载 | ✅ 保留 |

**服务注册的时序证据**（重要，避免误读）：

| 时点 | `count` | 说明 |
|---|---|---|
| 重建后立即（attempt 1） | 2（`gateway`, `identity`） | 客户端快速重连 |
| 约 5 秒后（attempt 1 of next loop） | **9** | 全部重连完成 |
| F1-05B 停止应用容器后 | **9**（服务名仍在），但**每服务 `instances=0`** | 临时实例随客户端断开而清除 |

> **如何正确理解**：Nacos 的**服务注册数据是临时实例（`ephemeral=true`）**，其存在依赖客户端心跳。容器重建 → 客户端重连 → 重新注册，**服务名与命名空间作为持久数据保留**。F1-05B 停掉应用容器后实例归零，**这是预期行为，不是数据丢失**：持久数据（命名空间、服务名定义）仍在，实例由客户端在线状态决定。
> 因此「原有数据仍存在」的准确表述是：**命名空间与持久元数据完好，临时实例按设计随客户端上下线而变化**。

### 4.7 验收 7：MySQL 和 Kafka 的容器 ID、状态、Volume 未改变

| 项 | 重建前 | 重建后 | 判定 |
|---|---|---|---|
| MySQL 容器 ID | `476c1caaf75b…ffc4db` | `476c1caaf75b…ffc4db` | ✅ **完全相同** |
| MySQL 状态 / StartedAt / Restarts | `running` / `2026-12-19T23:40:11.593970917Z` / 0 | 同 | ✅ **未重启** |
| Kafka 容器 ID | `2c47d21f48c1…ae24bf` | `2c47d21f48c1…ae24bf` | ✅ **完全相同** |
| Kafka 状态 / StartedAt / Restarts | `running` / `2026-12-19T23:40:11.532272542Z` / 0 | 同 | ✅ **未重启** |
| MySQL Volume | `data-platform-mysql-data` | 同 | ✅ 未变 |
| Kafka Volume | `data-platform-kafka-data` | 同 | ✅ 未变 |
| Volume 总数 | 24 | **24** | ✅ 未增未减 |

**数据完整性抽查（只读）**：
- Kafka Topic：14 个（含 `__consumer_offsets`）**全部仍在**。
- MySQL 数据库：17 个（6 业务库 + 6 test 库 + `worker_runtime_claim_aware_it_db` + 4 系统库）**全部仍在**。

### 4.8 验收 8：九个应用容器未被意外重建或停止

重建 Nacos 后立即核对（**F1-05B 执行前**）：

| 容器 | ID（前 12） | 状态 | StartedAt |
|---|---|---|---|
| gateway | `902b707ab764` | running | `2026-12-19T23:41:17.163683462Z` |
| identity | `d2001e66ddbb` | running | `2026-12-19T23:41:21.697910256Z` |
| platform-management | `bd16da9bde8d` | running | `2026-12-19T23:41:16.792971295Z` |
| ingestion | `54321b7b7905` | running | `2026-12-19T23:41:17.099637587Z` |
| pipeline | `1a3ce021469a` | running | `2026-12-19T23:41:16.133849836Z` |
| scheduler | `33f118f7751e` | running | `2026-12-19T23:41:16.910243712Z` |
| task-control | `a135734cc481` | running | `2026-12-19T23:41:24.138141507Z` |
| worker-runtime | `f746c3e5ed78` | running | `2026-12-19T23:41:17.227336128Z` |
| data-service | `f0bad1ae2789` | running | `2026-12-19T23:41:17.032364378Z` |

✅ **九个容器 ID 与 `StartedAt` 与执行前完全一致**——既未被重建，也未被重启。

> **`RestartCount` 的说明**：执行前九个应用容器的 `RestartCount` 为 2–3，`StartedAt` 为 `2026-12-19T23:41:xx`。这些计数**在 F1-05 开始前就已存在**（源于更早的 Nacos 不可用期，`restart: unless-stopped` 反复重启），**不是本轮造成的**。判定依据是 `StartedAt` 未变，而非 `RestartCount` 为 0。

**F1-05A 验收结论：8 项全部通过。进入 F1-05B。**

---

## 5. F1-05B：停止九个应用容器

### 5.1 再次核实目标（停之前）

用**完整 64 位 ID** 逐个 `docker inspect`，同时校验 `service` 与 `project` 标签：

```
902b707ab764dc1822ca61f7bfcd1d55159834a0fa3afad64317b9b5285b83e2|/data-platform-gateway-1|running|svc=gateway|proj=data-platform
d2001e66ddbbd3259f3b01db2712e8b035eca268a519ab345612636d08fc59c6|/data-platform-identity-1|running|svc=identity|proj=data-platform
bd16da9bde8de14985900156c733aa5e30e7cfcddb976dd0aa3ea5ea72d9c8b0|/data-platform-platform-management-1|running|svc=platform-management|proj=data-platform
54321b7b7905d68a7ce8dc39e943d004f3f94dbebe58ee46c4a104f9550fc151|/data-platform-ingestion-1|running|svc=ingestion|proj=data-platform
1a3ce021469a234eef56fd92a896029391af2015a1fccb109aa6506d163107ad|/data-platform-pipeline-1|running|svc=pipeline|proj=data-platform
33f118f7751e8dc0a6b19715721beafeabd1657b79e6c527519afb2066f11e70|/data-platform-scheduler-1|running|svc=scheduler|proj=data-platform
a135734cc4817d387b8c99b50345a1a846184480e0dd66755550ee5b42707555|/data-platform-task-control-1|running|svc=task-control|proj=data-platform
f746c3e5ed789f23e8d29e17972457092db5545b27e8b9940f49b40afd9971b6|/data-platform-worker-runtime-1|running|svc=worker-runtime|proj=data-platform
f0bad1ae278974358848da05ff64baa6baa1e56c5643e6359a8bcd12ceb5d423|/data-platform-data-service-1|running|svc=data-service|proj=data-platform
```

九个 ID 与 service 标签一一对应，全部 `running`，全部 `proj=data-platform`。

**明确排除（未操作）**：`data-platform-mysql-1`、`data-platform-kafka-1`、`data-platform-nacos-1`、`data-platform-kafka-topic-init-1`、孤儿 `669b26c81dae…`、三个无标签历史容器。

### 5.2 停止操作（逐个精确 ID）

按 F1-04 的启动顺序逆序执行（gateway 最后启、最先停）：

| 序 | 服务 | 命令 | 结果 |
|---|---|---|---|
| 1 | identity | `docker stop d2001e66ddbb…` | `d2001e66ddbb…` |
| 2 | scheduler | `docker stop 33f118f7751e…` | `33f118f7751e…` |
| 3 | pipeline | `docker stop 1a3ce021469a…` | `1a3ce021469a…` |
| 4 | platform-management | `docker stop bd16da9bde8d…` | `bd16da9bde8d…` |
| 5 | ingestion | `docker stop 54321b7b7905…` | `54321b7b7905…` |
| 6 | task-control | `docker stop a135734cc481…` | `a135734cc481…` |
| 7 | worker-runtime | `docker stop f746c3e5ed78…` | `f746c3e5ed78…` |
| 8 | data-service | `docker stop f0bad1ae2789…` | `f0bad1ae2789…` |
| 9 | gateway | `docker stop 902b707ab764…` | `902b707ab764…` |

九个命令全部返回容器 ID（`docker stop` 成功语义），总耗时约 29 秒。

**未使用**：`docker compose down`、`docker compose stop`（无精确范围）、`docker stop $(docker ps -q)`、任何名称通配批量停止。**全部为逐个完整 ID 精确停止。**

### 5.3 F1-05B 验收（逐项）

#### 验收 1：九个目标应用容器全部停止

| 服务 | 状态 | ExitCode | FinishedAt |
|---|---|---|---|
| gateway | `exited` | 137 | `2026-12-20T12:17:15.419932295Z` |
| identity | `exited` | 137 | `2026-12-20T12:16:49.622685214Z` |
| platform-management | `exited` | 137 | `2026-12-20T12:16:59.306111927Z` |
| ingestion | `exited` | 137 | `2026-12-20T12:17:02.54106372Z` |
| pipeline | `exited` | 137 | `2026-12-20T12:16:56.0898298Z` |
| scheduler | `exited` | 137 | `2026-12-20T12:16:52.86576509Z` |
| task-control | `exited` | 137 | `2026-12-20T12:17:05.76049943Z` |
| worker-runtime | `exited` | 137 | `2026-12-20T12:17:08.9891515Z` |
| data-service | `exited` | 137 | `2026-12-20T12:17:12.203597419Z` |

✅ 九个全部 `exited`。

> **ExitCode 137 = 128 + 9（SIGKILL）**，是 `docker stop` 在 10 秒优雅期后强制终止的**标准结果**，属正常，不是异常退出。各服务的 `StartedAt` 仍为 `2026-12-19T23:41:xx`（未变），说明容器**未被重建**，只是被停止。

#### 验收 2：九个应用服务的宿主机端口已释放

```
lsof -nP -iTCP:8081-8089 -sTCP:LISTEN   →  count=0（无任何输出）
nc -z 127.0.0.1 <port>:
8081 CLOSED   8082 CLOSED   8083 CLOSED   8084 CLOSED   8085 CLOSED
8086 CLOSED   8087 CLOSED   8088 CLOSED   8089 CLOSED
```

✅ 九个端口全部释放，`lsof` 零占用。

#### 验收 3：MySQL、Kafka、Nacos 均保持运行

```
docker ps:
data-platform-nacos-1|Up About a minute (healthy)
data-platform-mysql-1|Up 13 hours (healthy)
data-platform-kafka-1|Up 13 hours (healthy)
```

✅ 三个基础设施容器均 `running (healthy)`。

#### 验收 4：三个基础设施容器 ID 与 F1-05A 完成后一致

| 容器 | F1-05A 完成后 | F1-05B 完成后 | 判定 |
|---|---|---|---|
| MySQL | `476c1caaf75b` | `476c1caaf75b` | ✅ 一致 |
| Kafka | `2c47d21f48c1` | `2c47d21f48c1` | ✅ 一致 |
| Nacos | `e333a5dbaaa8` | `e333a5dbaaa8` | ✅ 一致（重建后的新 ID 保持不变） |

✅ **三个 ID 全部一致，F1-05B 未影响基础设施。**

#### 验收 5：所有 Volume 仍存在

| 时点 | `docker volume ls -q \| wc -l` |
|---|---|
| 执行前 | 24 |
| F1-05A 后 | 24 |
| F1-05B 后 | **24** |

`data-platform-mysql-data`、`data-platform-kafka-data`、`data-platform_nacos-data`、`data-platform_worker-output-data` **全部仍在**。

✅ 未删除、未重建任何 Volume。

#### 验收 6：孤儿 Pipeline 容器仍保留

```
ID   = 669b26c81dae6356b7bcf96acbd627f9a787c0d39f4780a4e7beb9afec1f8d0f
NAME = /1a3ce021469a_data-platform-pipeline-1
STATE= created
CREATED = 2026-12-17T11:02:00.401126294Z
SERVICE = pipeline
PROJECT = data-platform
```

✅ **孤儿容器完整保留**：ID 未变、状态仍为 `created`、创建时间未变。未被删除、未被启动、未被清理。

#### 验收 7：不存在意外停止的非目标容器

执行后全量状态：

| 容器 | 状态 | 是否预期 |
|---|---|---|
| `data-platform-mysql-1` | Up 13 hours (healthy) | ✅ 预期运行 |
| `data-platform-kafka-1` | Up 13 hours (healthy) | ✅ 预期运行 |
| `data-platform-nacos-1` | Up About a minute (healthy) | ✅ 预期运行（05A 重建） |
| `data-platform-kafka-topic-init-1` | Exited (0) 2 days ago | ✅ 预期（本轮前即为 exited，未操作） |
| 九个应用容器 | Exited (137) | ✅ 预期（本轮目标） |
| 孤儿 `669b26c81dae` | Created | ✅ 预期（保留） |
| `musing_meitner` / `mystifying_hofstadter` / `vigorous_davinci` | Exited (255/1/1) 5–6 天前 | ✅ 预期（本轮前即为 exited，未操作） |

✅ **无任何非目标容器被意外停止。** 执行前 `running` 的 12 个容器中，3 个基础设施仍 `running`，9 个应用按计划停止，无一例外。

**F1-05B 验收结论：7 项全部通过。**

---

## 6. 操作前后容器 ID 与状态总表

| 容器 | 操作前 ID | 操作前状态 | 操作后 ID | 操作后状态 | 变化 |
|---|---|---|---|---|---|
| `data-platform-mysql-1` | `476c1caaf75b…` | running | `476c1caaf75b…` | running (healthy) | **无** |
| `data-platform-kafka-1` | `2c47d21f48c1…` | running | `2c47d21f48c1…` | running (healthy) | **无** |
| `data-platform-nacos-1` | `ee5d8d186932…` | running | `e333a5dbaaa8…` | running (healthy) | **已重建（F1-05A）** |
| `data-platform-kafka-topic-init-1` | `c3ae5469d57d…` | exited (0) | `c3ae5469d57d…` | exited (0) | **无** |
| `data-platform-gateway-1` | `902b707ab764…` | running | `902b707ab764…` | exited (137) | **已停止（F1-05B）** |
| `data-platform-identity-1` | `d2001e66ddbb…` | running | `d2001e66ddbb…` | exited (137) | **已停止** |
| `data-platform-platform-management-1` | `bd16da9bde8d…` | running | `bd16da9bde8d…` | exited (137) | **已停止** |
| `data-platform-ingestion-1` | `54321b7b7905…` | running | `54321b7b7905…` | exited (137) | **已停止** |
| `data-platform-pipeline-1` | `1a3ce021469a…` | running | `1a3ce021469a…` | exited (137) | **已停止** |
| `data-platform-scheduler-1` | `33f118f7751e…` | running | `33f118f7751e…` | exited (137) | **已停止** |
| `data-platform-task-control-1` | `a135734cc481…` | running | `a135734cc481…` | exited (137) | **已停止** |
| `data-platform-worker-runtime-1` | `f746c3e5ed78…` | running | `f746c3e5ed78…` | exited (137) | **已停止** |
| `data-platform-data-service-1` | `f0bad1ae2789…` | running | `f0bad1ae2789…` | exited (137) | **已停止** |
| 孤儿 `1a3ce021469a_data-platform-pipeline-1` | `669b26c81dae…` | created | `669b26c81dae…` | created | **无（保留）** |
| `musing_meitner` | `e97850434d26…` | exited (255) | `e97850434d26…` | exited (255) | **无** |
| `mystifying_hofstadter` | `b28f56b5994f…` | exited (1) | `b28f56b5994f…` | exited (1) | **无** |
| `vigorous_davinci` | `d97014c38737…` | exited (1) | `d97014c38737…` | exited (1) | **无** |

**统计**：17 个容器中，**1 个重建**（nacos）、**9 个停止**（应用）、**7 个完全未变**（mysql、kafka、topic-init、孤儿、3 个历史容器）。**0 个删除。**

---

## 7. 未执行项目与失败项

### 7.1 失败项

**无。** F1-05A 8 项验收、F1-05B 7 项验收**全部通过**，无一项失败，未触发任何停止条件。

### 7.2 未执行项目（本轮明确未做）

| 项 | 状态 | 说明 |
|---|---|---|
| 启动任何 Java 服务 | **NOT RUN** | 任务要求完成后停止，等待下一步指令 |
| 停止 / 重建 / 删除 MySQL | **NOT RUN** | 任务禁止。容器 ID 与 StartedAt 未变 |
| 停止 / 重建 / 删除 Kafka | **NOT RUN** | 任务禁止。容器 ID 与 StartedAt 未变 |
| 删除任何容器 | **NOT RUN** | 任务禁止。容器总数 17 → 17 |
| 删除 / 清理 / 重建任何 Volume | **NOT RUN** | 任务禁止。卷数量 24 → 24 |
| `docker compose down` / `down --remove-orphans` | **NOT RUN** | 任务禁止 |
| 清理孤儿 Pipeline 容器 | **NOT RUN** | 任务禁止。孤儿完整保留 |
| 修改 `deploy/compose/.env` | **NOT RUN** | 任务禁止。改用 shell 变量注入。mtime 未变 |
| 修改 / 生成密钥 | **NOT RUN** | `secrets/` 全部 12 个文件 mtime 未变 |
| 数据库写入 / 迁移 / 清理 | **NOT RUN** | 仅只读 `SHOW DATABASES` 与 `kafka-topics --list` |
| 修改 Java 代码 / 业务配置 / Maven 配置 | **NOT RUN** | `git status` 的 `M` 数量未变 |
| `git add` / `commit` / `push` | **NOT RUN** | 零 Git 写操作 |
| 清理工作区 | **NOT RUN** | 10 个 `M` + 22 个 `??` 原样保留 |
| `data-platform-kafka-topic-init-1` 的任何操作 | **NOT RUN** | 本轮前即为 `exited (0)`，无需操作 |
| 三个无标签历史容器的任何操作 | **NOT RUN** | 与本项目无关 |

### 7.3 需要后续注意的事项（非本轮失败）

| # | 事项 | 说明 |
|---|---|---|
| A1 | `9848` 现已在宿主机 OPEN，**但尚未有真实应用服务借此启动验证** | 探针已用真实 nacos-client 验证 gRPC 可用；九个服务的实际启动验证属下一阶段 |
| A2 | Nacos 中九个服务的**实例数为 0**（服务名保留） | 这是 F1-05B 停止应用容器后的**预期结果**。宿主机服务启动后会重新注册为 `192.168.0.190:80xx`，届时 gateway 的 `lb://` 只会解析到宿主机实例，**不再有 `172.18.0.x` 的干扰**（F1-04 §8.4 的风险已通过本轮操作消除） |
| A3 | 九个应用容器处于 `exited (137)`，可用 `docker start <ID>` 原样恢复 | 容器未被删除，`StartedAt` 未变，恢复后仍是同一容器。**本轮未做恢复操作** |
| A4 | 恢复容器时需注意：`docker start` 会让 `172.18.0.x` 实例重新出现在 Nacos | 若届时宿主机进程也在运行，F1-04 §8.4 的实例并存问题会重现。联调结束后再恢复容器更安全 |
| A5 | `deploy/compose/.env` 仍缺 `PIPELINE_DB_PASSWORD` | 本轮用 shell 变量绕过，未改文件。后续任何 Compose 操作仍需同样处理，或另行授权补该键 |
| A6 | `secrets/` 目录权限仍为 `755`（期望 `700`） | F1-04 已记录，本轮未处理（属修改密钥目录权限，超出授权） |

---

## 8. 停止确认

- ✅ 只重建了 **1 个**容器（nacos），只停止了 **9 个**已核实身份的应用容器
- ✅ 未删除任何容器（17 → 17）
- ✅ 未删除、清理或重建任何 Volume（24 → 24）
- ✅ 未执行 `docker compose down`、未使用 `--remove-orphans`
- ✅ MySQL 与 Kafka 的容器 ID、`StartedAt`、`RestartCount`、Volume 绑定**全部未变**
- ✅ 孤儿 Pipeline 容器（`669b26c81dae…`）**完整保留**
- ✅ `9848` 已生效，并通过**真实 Java gRPC 客户端**验证（含负向对照）
- ✅ Nacos 命名空间与服务名等持久数据保留；临时实例按设计随客户端上下线变化
- ✅ 九个应用端口 `8081–8089` 全部释放，`lsof` 零占用
- ✅ 未修改 `.env`、`secrets/`、Compose YAML、application YAML、Java 代码、脚本
- ✅ 未执行任何数据库写入、迁移或清理
- ✅ 未 `add` / `commit` / `push`；Git 基线除新增本报告外完全未变（`M`=10 不变，`??` 22 → 23 仅因本报告）
- ✅ 本轮唯一写入文件：`docs/investigation/developer-edition/F1-05-execution-report.md`（新增）
- ✅ 临时文件已清理：`/tmp/f105-probe/`（探针源码与 class）、`/tmp/f105-cp.txt`（classpath）

**未启动任何 Java 服务。等待下一步指令。**
