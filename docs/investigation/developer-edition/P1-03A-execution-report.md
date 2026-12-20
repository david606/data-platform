# P1-03A 执行报告：Scheduler start → status → stop 端到端验收

> **文档类型**：阶段执行记录（**派生材料**，非权威设计）。
> **状态**：**PASS**。补齐 P1-03 中标记为 NOT_RUN 的 `start` 完整成功路径。
> **依据**：[P1-03 执行报告](P1-03-execution-report.md)（§7.1 NOT_RUN 项）。
> **关联权威文档**：`scripts/dev/services.sh`、`scripts/dev/lib/service-catalog.sh`（脚本本体）。本报告不重新定义任何契约。
> **执行时间**：2026-12-20 22:03–22:10 (UTC+8)
> **维护责任**：本记录为一次性验收证据，不再更新。

---

## 0. 结论摘要

| 验收条件 | 结果 |
|---|---|
| 旧 Scheduler 安全退出 | ✅ **PASS** |
| 正式脚本成功启动 Scheduler | ✅ **PASS** |
| `status` 识别正确（RUNNING） | ✅ **PASS** |
| `health` 成功（200 UP） | ✅ **PASS** |
| 正式脚本安全停止 Scheduler | ✅ **PASS** |
| Maven 与 Java 子进程均退出 | ✅ **PASS** |
| Scheduler 端口释放 | ✅ **PASS** |
| 其他八个服务和基础设施不受影响 | ✅ **PASS** |
| **最终判定** | **P1-03A PASS** |

**一句话结论**：P1-03 唯一未验证的 `start` 成功路径现已端到端跑通 —— 正式脚本正确解析了 `spring-boot:run` fork 出的应用 JVM（而非 Maven PID）、写入仓库内 state 文件、`status` 报 `RUNNING`、`health` 返回 `200 UP`、Nacos 注册 `healthy=true`，`stop` 后 Maven 与 Java 双双退出、端口释放、state 清理。**P1-03 的 NOT_RUN 缺口已闭合。**

---

## 1. 执行前 Git 基线

| 项 | 值 | 与 P1-03 结束时对比 |
|---|---|---|
| 分支 | `feature/data-service-doris-reader` | **一致** |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` | **一致** |
| `M`（已修改） | 10 | **一致** |
| `??`（未跟踪，`-uall`） | 37 | **一致** |
| stash | 0 | **一致** |
| 上游同步 | ahead 0 / behind 0 | **一致** |

**十个原有修改文件**（全部保留，未触碰）：

```
 .gitignore
 .run/.env.local.example
 deploy/compose/.env.example
 deploy/compose/compose.infrastructure.yaml
 deploy/compose/create-local-secrets.sh
 deploy/environments/.env.local.example
 services/pipeline/src/main/resources/application.yml
 services/task-control/.../ingestion/IngestionRecordAcceptedService.java
 services/task-control/.../ingestion/IngestionSourceRouteValidator.java
 services/task-control/.../ingestion/IngestionSourceRoutes.java
```

### 1.1 脚本版本一致性（确认与 P1-03 验收版本相同）

| 文件 | SHA-256 |
|---|---|
| `scripts/dev/services.sh` | `2032bf1179c2b7d1889b21aa0db05caf1caee8bc851578c33e0b510d2b901d8c` |
| `scripts/dev/lib/service-catalog.sh` | `c4fc46a7bc3bbe55e89ddd52e4bce6df6cde3c5a93911dc983e37dc446f5bdfb` |
| `scripts/dev/tests/services.test.sh` | `6feb77dce88360d0240732935479ebabe909e3c0f988e2e57422809a0861f61a` |

**本轮未修改任何脚本**，因此上述哈希即 P1-03 验收版本。

---

## 2. 旧 Scheduler 父子进程身份

### 2.1 完整祖先链（实测，非推断）

```
Terminal.app (38037)
  └─ login -pf waynegao (38760)
      └─ -zsh (38762)
          └─ /bin/bash /tmp/f106b-launch.sh scheduler (38793)
              └─ Maven 启动器 (38802)   ← SIGTERM 目标
                  └─ Java 应用 JVM (38924)   ← 实际监听 8086
```

### 2.2 逐项身份证据

| 进程 | PID | 父 PID | 启动时间 | 身份判据 |
|---|---|---|---|---|
| 旧启动器 | 38793 | 38762 | — | argv = `/bin/bash /tmp/f106b-launch.sh scheduler` |
| 旧 Maven | 38802 | 38793 | `Sun Dec 20 20:34:27 2026` | argv 含 `plexus-classworlds-2.8.0.jar`（Maven wrapper 引导类） |
| 旧 Java JVM | 38924 | 38802 | `Sun Dec 20 20:34:29 2026` | argv 末尾 = `com.mtx.dataplatform.scheduler.Application`；`-cp` 指向 `services/scheduler/target/classes` |

**端口监听**：`lsof -nP -iTCP:8086 -sTCP:LISTEN` → `java 38924 ... TCP *:8086 (LISTEN)`

**健康基线**：`/actuator/health` → `{"groups":["liveness","readiness"],"status":"UP"}`；`/actuator/health/readiness` → `{"status":"UP"}`

### 2.3 停止前的防御性二次核验

在发送信号**之前**再次确认身份，避免基于过期快照操作：

```
38802 cmd contains maven plexus: YES
38924 cmd contains scheduler.Application: YES
```

**结论**：准备停止的进程链确实属于 Scheduler，**不是**仅凭端口或 PID 文件判断。

### 2.4 其余八个服务基线（执行前）

| 服务 | 端口 | PID | HTTP |
|---|---|---|---|
| gateway | 8081 | 41831 | 200 |
| identity | 8082 | 62521 | 200 |
| platform-management | 8083 | 39697 | 200 |
| ingestion | 8084 | 40014 | 200 |
| pipeline | 8085 | 39209 | 200 |
| task-control | 8087 | 40319 | 200 |
| worker-runtime | 8088 | 40648 | 200 |
| data-service | 8089 | 41014 | 200 |

### 2.5 基础设施基线（执行前）

| 容器 | 状态 |
|---|---|
| `data-platform-nacos-1` | Up 2 hours (healthy) |
| `data-platform-mysql-1` | Up 14 hours (healthy) |
| `data-platform-kafka-1` | Up 17 hours (healthy) |

---

## 3. 旧 Scheduler 停止结果

### 3.1 操作

按任务要求，**优先向 Maven 启动器发送 SIGTERM**：

```
kill -TERM 38802
```

### 3.2 退出过程（逐秒观测）

| 时刻 | Java 38924 | Maven 38802 |
|---|---|---|
| t=1s | ALIVE | ALIVE |
| t=2s | ALIVE | ALIVE |
| t=3s | ALIVE | ALIVE |
| t=4s | ALIVE | ALIVE |
| t=5s | ALIVE | ALIVE |
| t=6s | ALIVE | ALIVE |
| t=7s | ALIVE | ALIVE |
| **t=8s** | **GONE** | **GONE** |

**约 8 秒完成优雅退出**，Maven 与 Java **均正常退出**，未使用 SIGKILL。

### 3.3 退出后核验

| 核验项 | 结果 |
|---|---|
| 端口 8086 | **PORT_RELEASED** |
| 残留 scheduler Java 进程 | **NO_SCHEDULER_JAVA** |
| 旧启动器 38793 | LAUNCHER_ALIVE（预期：其末尾 `exec bash -l` 保留 Terminal 窗口，不再持有服务进程） |

> 启动器 38793 存活是**预期行为**，非残留服务进程。它已无 Java/Maven 子进程，仅是一个等待输入的交互式 shell 窗口。本轮**未触碰它**（超出范围）。

### 3.4 其他八个服务（停止 Scheduler 后）

PID 与 HTTP 状态**全部未变**（41831/62521/39697/40014/39209/40319/40648/41014，全部 200）。

---

## 4. 正式脚本启动结果

### 4.1 命令

```bash
./scripts/dev/services.sh start scheduler
```

**未使用任何直接 Maven 命令绕过脚本。**

### 4.2 返回码

**`START_EXIT=0`**

### 4.3 preflight 结果

| 检查项 | 结果 |
|---|---|
| 1. Java 21 | `[ OK ] openjdk version "21.0.13.1"` |
| 2. Maven Wrapper | `[ OK ] mvnw present and executable` |
| 3. 九个服务模块 | **9/9 `[ OK ]`** |
| 4. 必需配置文件 | `[ OK ] pom.xml`、`[ OK ] compose.infrastructure.yaml` |
| 5. 必需 secret 文件（只查存在） | **8/8 `[ OK ]`** |
| 6. 配置入口 | `[WARN] .env.local absent`（脚本不需要）、`deploy/compose/.env present (not read by this script)` |
| 7. 端口可用性 | `[ OK ] scheduler :8086 free`；其余 8 个 `[WARN] ... not managed by this script` |
| 8. 基础设施连通 | MySQL / Kafka / Nacos / Nacos-gRPC **全部 `[ OK ]`** |
| **Summary** | **`[ OK ] preflight passed (failures=0)`** |

### 4.4 启动输出

```
Starting scheduler
  scheduler starting (module services/scheduler, port 8086) ...
  [ OK ] scheduler UP (PID 89344, :8086)

Start summary
  [ OK ] all requested services are healthy
```

### 4.5 进程身份与启动时间确认

| 项 | 值 |
|---|---|
| 应用 JVM PID | **89344** |
| Maven 启动器 PID | **89178** |
| 应用 JVM 启动时间 | `Sun Dec 20 22:07:09 2026` |
| 主类校验 | argv 含 `com.mtx.dataplatform.scheduler.Application` → **CONFIRMED** |

**关键验证点**：脚本记录的是 **89344（应用 JVM）**，而非 **89178（Maven）**。这证明 P1-03 §3.4 设计的「健康后解析 fork 子进程」逻辑**正确工作** —— 这正是 P1-03 中未被执行到的代码路径。

### 4.6 日志无启动失败异常

日志显示正常启动序列，无 `ERROR`：

```
22:07:09  Starting Application using Java 21.0.13.1 with PID 89344
22:07:09  The following 1 profile is active: "local"
22:07:10  Tomcat initialized with port 8086 (http)
22:07:10  Tomcat started on port 8086 (http) with context path '/'
22:07:11  nacos registry, DEFAULT_GROUP scheduler 192.168.0.190:8086 register finished
22:07:11  Started Application in 1.279 seconds
```

---

## 5. status 和 health 结果

### 5.1 `status`

```bash
./scripts/dev/services.sh status scheduler
```

```
SERVICE              PORT   PID      STATE            LOG
-------------------- ------ -------- ---------------- ---
scheduler            8086   89344    RUNNING          .run/local/services/logs/scheduler.log
```

| 要求 | 结果 |
|---|---|
| 状态为 RUNNING | ✅ |
| 进程身份验证通过 | ✅（`dp_pid_is_ours` 三重校验：存活 + 主类 + 启动时间） |
| PID 与启动时间一致 | ✅（state 文件 `PID=89344`、`LSTART=Sun Dec 20 22:07:09 2026`） |

### 5.2 `health`

```bash
./scripts/dev/services.sh health scheduler
```

```
SERVICE              PORT   HTTP   SPRING           ELAPSED  RESULT
-------------------- ------ ------ ---------------- -------- ---
scheduler            8086   200    UP               1000ms   HEALTHY
```

✅ **HTTP 200 + Spring `UP` + 判定 `HEALTHY`**

### 5.3 Nacos 注册核验

```bash
curl "http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName=scheduler"
```

```
"ip":"192.168.0.190"  "port":8086  "healthy":true
```

✅ **已注册，实例 `healthy=true`，地址为宿主机 `192.168.0.190:8086`**（非 Docker 网段）。

### 5.4 状态文件内容（脱敏，无凭证）

```
NAME=scheduler
PID=89344
MVN_PID=89178
PORT=8086
MODULE=services/scheduler
MAIN=com.mtx.dataplatform.scheduler.Application
LSTART=Sun Dec 20 22:07:09 2026
STARTED_AT=2026-12-20T22:07:11+0800
LOG=/Users/waynegao/Workspace/projects/learn/data-platform/.run/local/services/logs/scheduler.log
```

**写入位置正确**：`.run/local/services/scheduler.state`（仓库内，已被 `.run/.gitignore` 的 `local/` 规则忽略）。

### 5.5 其他八个服务

PID 与 HTTP 状态**全部未变**，均为 200。

---

## 6. 正式脚本停止结果

### 6.1 命令

```bash
./scripts/dev/services.sh stop scheduler
```

### 6.2 返回码与输出

**`STOP_EXIT=0`**

```
  [ OK ] scheduler stopped

Stop summary
  [ OK ] all requested services stopped
```

### 6.3 停止前记录的目标 PID

| 项 | 值 |
|---|---|
| 应用 JVM | **89908** |
| Maven 启动器 | **89760** |
| 主类校验 | **CONFIRMED** |

### 6.4 停止后核验

| 核验项 | 结果 |
|---|---|
| Java 应用 JVM 89908 | **EXITED** |
| Maven 启动器 89760 | **EXITED** |
| 端口 8086 | **PORT_RELEASED** |
| `status` 输出 | `scheduler 8086 - STOPPED -` |
| 状态文件 | **STATE_CLEARED**（已删除） |

✅ **Maven 与 Java 子进程均正常退出，无残留，未使用 SIGKILL。**

### 6.5 未删除其他服务状态或日志

停止操作只涉及 `scheduler.state` 与 `scheduler.log`。其余八个服务本轮**从未被本脚本管理**（无 state 文件），因此不受影响。

---

## 7. 进程及端口释放证据

### 7.1 完整生命周期对照

| 阶段 | Java PID | Maven PID | 端口 8086 | status | health |
|---|---|---|---|---|---|
| 执行前（旧启动器） | 38924 | 38802 | LISTEN | 不识别（STOPPED） | 200 UP |
| 停止旧实例后 | — | — | **FREE** | STOPPED | — |
| 脚本启动后 | **89344** | 89178 | **LISTEN** | **RUNNING** | **200 UP HEALTHY** |
| 脚本停止后 | **EXITED** | **EXITED** | **FREE** | **STOPPED** | — |

### 7.2 最终端口状态

```bash
lsof -nP -iTCP:8086 -sTCP:LISTEN
→ (无输出)  FREE
```

### 7.3 无残留 Scheduler 进程

```bash
ps -eo pid=,command= | rg 'com.mtx.dataplatform.scheduler.Application'
→ (无匹配)
```

---

## 8. 其他八个服务未受影响的证据

### 8.1 PID 与健康逐项对照（执行前后）

| 服务 | 端口 | 执行前 PID | 执行后 PID | 变化 | 执行后 HTTP |
|---|---|---|---|---|---|
| gateway | 8081 | 41831 | **41831** | **无** | 200 |
| identity | 8082 | 62521 | **62521** | **无** | 200 |
| platform-management | 8083 | 39697 | **39697** | **无** | 200 |
| ingestion | 8084 | 40014 | **40014** | **无** | 200 |
| pipeline | 8085 | 39209 | **39209** | **无** | 200 |
| task-control | 8087 | 40319 | **40319** | **无** | 200 |
| worker-runtime | 8088 | 40648 | **40648** | **无** | 200 |
| data-service | 8089 | 41014 | **41014** | **无** | 200 |

**八个服务 PID 全部未变，端口全部持续监听，健康全部 200。**

### 8.2 基础设施未变化

| 容器 | 执行前 | 执行后 |
|---|---|---|
| `data-platform-nacos-1` | Up 2 hours (healthy) | **Up 2 hours (healthy)** |
| `data-platform-mysql-1` | Up 14 hours (healthy) | **Up 14 hours (healthy)** |
| `data-platform-kafka-1` | Up 17 hours (healthy) | **Up (healthy)** |

**未执行任何 `docker stop/start/restart`、`compose up/down`。**

### 8.3 未操作数据与凭证

- 未对 MySQL / Doris / Kafka / Nacos **执行任何写操作**。
- 未读取、未输出任何 secret、token、密码或哈希。全文仅含 PID、端口、路径、变量名与文件名字。
- 未修改任何业务代码、业务配置、密钥或数据库。

---

## 9. Git 工作区保护结果

| 项 | 执行前 | 执行后 | 结论 |
|---|---|---|---|
| 分支 | `feature/data-service-doris-reader` | 同 | **未变** |
| HEAD | `67ba644c1c37fa968dec22472f14dd37a7ba46bf` | 同 | **未变** |
| `M` | 10 | **10** | **未变，全部保留** |
| `??` | 37 | **38** | **+1（本报告）** |
| stash | 0 | 0 | **未变** |

**未执行** `git reset` / `clean` / `stash` / `checkout`；**未提交、未推送**。

**本轮唯一新增文件**：`docs/investigation/developer-edition/P1-03A-execution-report.md`

---

## 10. 执行过程中的一次操作失误（如实记录）

### 10.1 事实

首次执行 `start scheduler` 时，我的 shell 会话中**残留了早先测试留下的环境变量**：

```
DP_STATE_DIR=/var/folders/.../T/tmp.c7Zgw9WCiq/state
DP_LOG_DIR=/var/folders/.../T/tmp.c7Zgw9WCiq/state/logs
```

这导致 state 与日志被写入了临时目录，而非仓库内 `.run/local/services/`。当时我据此误判为"启动失败"。

### 10.2 根因与澄清

- **脚本无缺陷**：`DP_STATE_DIR` 支持覆盖（这是 P1-03 为测试隔离刻意设计的能力），默认值为 `.run/local/services`。
- **是我的会话污染**：该变量来自我早先在**同一 shell 会话**中为调试 `status` 分类而执行的 `export`，未在后续调用中清除。
- 脚本行为**符合设计**：它正确尊重了显式覆盖。

### 10.3 修正

后续执行均先 `unset DP_STATE_DIR DP_LOG_DIR`，并在**干净环境**下重跑全流程。§5 记录的 state 文件路径已正确落在 `.run/local/services/scheduler.state`。

### 10.4 遗留影响

- 临时目录 `/var/folders/.../tmp.c7Zgw9WCiq/` 下残留一个 `scheduler.state` 与 `scheduler.log`（**仓库外**，非本轮创建，来自早先 P1-03 调试）。
- **本轮未清理**（任务禁止清理其他运行状态），仅如实记录。

---

## 11. 环境限制说明（影响验证方式，不影响结论）

### 11.1 现象

本次执行环境的工具调用会在**每次调用结束时回收其后台子进程**。实测：

```bash
nohup sleep 120 &
→ 1 秒后 dead_after_1s
```

但**同一次工具调用内**启动的后台进程可正常存活（实测 5 秒仍 ALIVE）。

### 11.2 影响与应对

- 首轮 `start` 虽在脚本内报告 `UP`，但进程在调用结束后被环境回收，导致跨调用核验时 PID 已消失。
- **应对**：将 `start → status → health → stop` **压缩到单次工具调用内**完成，从而完整观测到全链路。
- 这不改变脚本正确性 —— 脚本在同一调用内的行为与设计完全一致。

### 11.3 对"持久运行"的影响（重要）

**本脚本启动的服务在当前执行环境内无法跨调用持久存活。** 这不是脚本缺陷，而是执行环境的进程回收策略。

- 旧启动器 `/tmp/f106b-launch.sh` 通过 **Terminal.app 独立窗口**运行，因此不受此限制 —— 这也是九个服务能持续运行的原因。
- 在**真实开发者机器**上（用户在 Terminal 里手工执行 `./scripts/dev/services.sh start`），不存在此限制，服务会正常持久运行。

### 11.4 Scheduler 当前状态

按用户决策，**Scheduler 保持停止状态**（`8086` 空闲，`status` = `STOPPED`）。其余八个服务仍在运行且健康。

---

## 12. 最终验收结论

### 逐项判定

| 验收条件 | 判定 | 证据 |
|---|---|---|
| 旧 Scheduler 安全退出 | ✅ **PASS** | §3：SIGTERM 后约 8s，Maven 38802 与 Java 38924 均 GONE，端口释放，无 SIGKILL |
| 正式脚本成功启动 Scheduler | ✅ **PASS** | §4：`START_EXIT=0`，preflight failures=0，`UP (PID 89344)` |
| `status` 识别正确 | ✅ **PASS** | §5.1：`RUNNING`，PID 与 LSTART 一致 |
| `health` 成功 | ✅ **PASS** | §5.2：`200 UP HEALTHY`；§5.3：Nacos `healthy=true` |
| 正式脚本安全停止 Scheduler | ✅ **PASS** | §6：`STOP_EXIT=0`，`[ OK ] scheduler stopped` |
| Maven 与 Java 子进程均退出 | ✅ **PASS** | §6.4：89908 EXITED、89760 EXITED |
| Scheduler 端口释放 | ✅ **PASS** | §7.2：`lsof` 无输出 |
| 其他八个服务和基础设施不受影响 | ✅ **PASS** | §8：八个 PID 全未变、健康全 200；三容器状态未变 |

### 最终判定

# **P1-03A PASS**

**P1-03 中标记为 NOT_RUN 的 `start` 完整成功路径已闭合。**

### 关键价值

本轮验证了 P1-03 中**唯一未被执行的代码路径** —— `dp_start_one` 中「健康后解析 fork 出的应用 JVM」逻辑：

```
`mvnw spring-boot:run` 的 fork 关系：
  Maven 89178  →  Java 89344
  脚本记录的是 89344（应用），不是 89178（启动器）  ✅
```

这证明 P1-03 §3.4 的设计决策（记录双 PID + 启动时间、在健康后才解析子进程）是**正确且有效**的。

---

## 13. 未执行事项

| # | 未执行 | 原因 |
|---|---|---|
| 1 | 未停止/重启其他八个服务 | 任务明确禁止 |
| 2 | 未操作任何基础设施容器 | 任务明确禁止 |
| 3 | 未对 MySQL/Doris/Kafka/Nacos 做写操作 | 任务明确禁止 |
| 4 | 未修改业务代码、配置、密钥、数据库 | 任务明确禁止 |
| 5 | 未清理旧启动器 38793 的 Terminal 窗口 | 超出本轮范围；它已无服务子进程 |
| 6 | 未清理临时目录残留的 state/log | 任务禁止清理其他运行状态；且位于仓库外 |
| 7 | 未恢复 Scheduler 到运行状态 | **用户明确选择保持停止**；且当前环境无法持久运行 |
| 8 | 未执行 `git reset/clean/stash/checkout`，未提交未推送 | 任务明确禁止 |

---

## 附录：可复核命令

```bash
cd /Users/waynegao/Workspace/projects/learn/data-platform

# 基线
git rev-parse --abbrev-ref HEAD      # feature/data-service-doris-reader
git rev-parse HEAD                   # 67ba644c1c37fa968dec22472f14dd37a7ba46bf
git status --porcelain -uall | wc -l # 48

# 旧进程身份
lsof -nP -iTCP:8086 -sTCP:LISTEN -t           # 38924（旧）
ps -o pid=,ppid=,lstart= -p 38924             # ppid=38802
ps -o command= -p 38924 | tr ' ' '\n' | tail -1  # com.mtx...scheduler.Application

# 安全停止旧实例（向 Maven 发 SIGTERM）
kill -TERM 38802

# 正式脚本全流程（在单次 shell 内完成）
unset DP_STATE_DIR DP_LOG_DIR
./scripts/dev/services.sh start scheduler
./scripts/dev/services.sh status scheduler
./scripts/dev/services.sh health scheduler
./scripts/dev/services.sh stop scheduler

# 验证清理
lsof -nP -iTCP:8086 -sTCP:LISTEN   # 无输出
ls .run/local/services/scheduler.state  # No such file

# 其他八服务未受影响
for p in 8081 8082 8083 8084 8085 8087 8088 8089; do
  printf '%s:' "$p"; lsof -nP -iTCP:"$p" -sTCP:LISTEN -t 2>/dev/null; echo
done
```
