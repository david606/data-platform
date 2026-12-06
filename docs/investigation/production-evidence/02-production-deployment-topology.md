# 02 生产部署拓扑与应用运行状态

采集时间：2026-12-06 16:42:34–16:45:55 +0800。方式：只读 SSH，查看进程、监听端口、systemd、Jar Manifest、Nginx 生效配置和本机 HTTP。没有重启、没有改配置。

窗口结束前没有检查 supply 主机和 ai 主机。

## 已看到的主机

| 主机名 | 内网地址 | 系统 | 本次看到的角色 | 状态 |
|---|---|---|---|---|
| `VM-0-7-ubuntu` | `172.21.0.7` | Ubuntu 24.04.4，内核 6.8.0-134 | MySQL、Redis、Ingress、Analytics、DW Ops、Nginx | VERIFIED |
| `VM-0-2-ubuntu` | `172.21.0.2` | Ubuntu 24.04.4 | Doris FE 与 BE 同机 | VERIFIED |
| `VM-0-17-ubuntu` | `172.21.0.17` | 未完整记录发行版 | Nginx、Nacos 2.5.3 | VERIFIED |
| `VM-0-12-ubuntu` | `172.21.0.12` | 未完整记录发行版 | ruoyi-crm / mms / ssm / ois | VERIFIED |
| `172.21.0.8` | 同地址 | 未登录 | Kafka `9092` 与 Console 代理 `18082` 端口可连通 | PARTIALLY_VERIFIED |

`172.21.0.8` 没有对应的 SSH 别名。只从 `172.21.0.12` 和 `172.21.0.7` 做了 TCP 连通和 Kafka ApiVersions / Metadata，没有登录该机器。

## 实际运行的 trade-flow 进程

证据 PE-02-001，时间 2026-12-06 16:45:55 +0800，`GET /ping` 返回 200。

| 服务 | systemd | 状态 | 启动 | 发布标识 | 实例 | 端口 | Java |
|---|---|---|---|---|---|---|---|
| trade-ingress | `trade-ingress@green` | running | 2026-12-05 17:48:02 | `777-trade_ingress` | `trade_ingress--server_trade--green` | 8125 | `/usr/bin/java` 17.0.21.1，`-Xms1024m -Xmx1024m` |
| trade-analytics | `trade-analytics@blue` | running | 2026-12-05 18:17:59 | `778-trade_analytics` | `trade_analytics--server_trade--blue` | 8117 | 同一 JDK，`-Xms2048m -Xmx2048m` |
| dwops | `xp-python-dwops` | running | 2026-12-05 17:05:27 | 未从 `/healthz` 读到发布号 | 进程 `app.py` | `172.21.0.7:8131` | Python 3.12.3，响应 `DWOpsPlatform/1.0` |

两个 Java 进程的用户都是 `xp_application_runner`。Jar Manifest：`Implementation-Version: 1.0.0-SNAPSHOT`，`Spring-Boot-Version: 3.3.5`。Jar 内没有 `git.properties`，所以发布号不能对回 Git SHA。

健康检查只保留了状态名，没有保存可能含连接信息的 details：

- Ingress 根状态 UP。`db.dataSource`、`db.storageDataSource`、`db.storageActualDataSource`、`discoveryComposite`、`diskSpace`、`idWorker`、`kafkaDelay`、`redis`、`readinessState` 都是 UP。
- Analytics 根状态 UP。另外 `db.analyticsDataSource`、`db.dorisDataSource`、`db.goodsDataSource`、`db.shopDataSource` 为 UP，Redis 也为 UP。
- Ingress 发号：global `datacenterId=1, workerId=4`，storage `datacenterId=2, workerId=4`，状态 ACTIVE 且 `issuing=true`。
- Analytics 发号：global `datacenterId=4, workerId=4`，ACTIVE 且 `issuing=true`。
- 环境字段是 `prod`。

## 同机存在但没在跑的槽位

| 单元 | 状态 | 磁盘上的发布号 | 说明 |
|---|---|---|---|
| `trade-ingress@blue` | inactive | `772-trade_ingress` | Jar 还在，端口 8115 连接失败 |
| `trade-analytics@green` | inactive | `777-trade_analytics` | Jar 还在，端口 8127 连接失败 |
| `trade-query@blue` / `@green` | inactive | 主机上没有 `/opt/trade-query` | 不是“查询服务正在另一槽运行” |
| `trade-pipeline@blue` / `@green` | inactive | 单元文件存在 | 本次没有对应 Java 进程 |

这和仓库当前 YAML 一致的地方：Analytics `server.port` 是 8117。不一致的地方：Ingress YAML 写的是 8115，生产绿槽实际监听 8125。生效 Nginx 把入口指到 8125 和 8117，不是历史备份里常见的 8115 / 8127。

## 生效入口

证据 PE-02-002。`/etc/nginx/conf.d/trade-ingress.conf` 标明由 Ansible 管理。Nginx `1.24.0`。

公网回调地址是 `172.21.0.7:10000`，同时监听 `127.0.0.1:10000`。反代到 `127.0.0.1:8125`：

| 外部路径 | 应用路径 |
|---|---|
| `/order/` | `/trade-ingress/order/` |
| `/payment/` | `/trade-ingress/payment/` |
| `/fzy/` | `/trade-ingress/fzy/` |
| `/tb/` | `/trade-ingress/tb/` |
| `/mt/` | `/trade-ingress/mt/` |
| `/jd/` | `/trade-ingress/jd/` |

`127.0.0.1:18115` 只暴露 Ingress 的 ping、drain-probe、readiness 和 `/trade-ingress/event/`。`127.0.0.1:18117` 反代整个 `/trade-analytics/` 到 `127.0.0.1:8117`。`GET http://127.0.0.1:18115/trade-ingress/ping` 返回的仍是绿槽 `777-trade_ingress`。

这些路径证明四个平台入口和富智云订单、支付、会员同步入口都挂在当前 Ingress 上。它不证明采集窗口内每个路径都有外部流量。

## 同机基础设施

| 组件 | 证据 | 状态 |
|---|---|---|
| MySQL Community Server 8.0.45 | `mysqld --version` 与 `mysqld_exporter` 的 `mysql_version_info` | VERIFIED。`mysql_up 1`。`mysql.service` 自 2026-08-20 15:59 起处于 running。监听 IPv6 `3306` / `33060`。`ubuntu` 无密码登录被拒绝 |
| Redis 7.0.5 | `redis-server --version` | VERIFIED。`redis-server.service` 自 2026-07-27 09:49 起 running。`127.0.0.1:6379` 返回 `NOAUTH`。没有继续尝试口令 |
| 监控端口 | `/proc/net/tcp6` | `9100`、`9104`、`9121` 在监听。只读了 MySQL exporter 的版本和 uptime 指标 |

MySQL uptime 指标 `9334006` 秒，和 8 月 20 日启动一致。

## 其他已看到的 Java 进程

`VM-0-12-ubuntu` 上，采集时这些进程在跑，都是 `xp_application_runner`，`--spring.profiles.active=prod`：

- `/opt/xp-deploy/ruoyi-crm/slots/green/app.jar`
- `/opt/xp-deploy/ruoyi-mms/slots/green/ruoyi_mms.jar`
- `/opt/xp-deploy/ruoyi-ssm/slots/blue/app.jar`
- `/opt/xp-deploy/ruoyi-ois/slots/green/app.jar`

它们不是 trade-flow 模块。是否调用 Query 或 Doris，本次没有从这些进程的配置核实，见 [18-downstream-dependencies.md](18-downstream-dependencies.md)。

## 代码里有、本次运行里没看到的模块

`trade-common`、`trade-storage-api`、`trade-storage-local` 是库，不是独立进程。Storage 由 Ingress 健康检查里的 storage 数据源 UP 间接说明已装配。`trade-query` 和 `trade-flink-job` 在已检查的两台业务主机上没有运行进程。Query 是否在未检查的 ai 主机上，状态是 `BLOCKED`。
