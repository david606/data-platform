# 03 Nacos 生产状态

只覆盖服务注册和配置管理是否存在。没有登录控制台，没有导出配置正文，没有改命名空间或权限。

## 已核实

证据 PE-03-001。2026-12-06 16:42:58 +0800，在 `VM-0-17-ubuntu`（`172.21.0.17`）本机请求 `http://127.0.0.1:8848/nacos/v1/console/server/state`。

| 项 | 结果 | 状态 |
|---|---|---|
| 版本 | `2.5.3` | VERIFIED |
| 模式 | `standalone`，`nacos.standalone=true` | VERIFIED |
| 进程 | Java 17.0.19，Jar 在 `/home/ubuntu/software/nacos-server`，命令行启动时间显示 2026-08-04 | VERIFIED |
| 鉴权 | `auth_enabled=true`。服务列表接口返回 403 `user not found!` | VERIFIED |
| 控制台数据源 | `spring.datasource.platform=mysql`，`db.num=1`，JDBC 指向本机 `127.0.0.1:3306/ry-config` | VERIFIED。用户名是配置里的 `root`。口令未记录 |
| 配置保留 | 状态接口给出 `config_retention_days=30` | VERIFIED |
| Nginx | `location /nacos/` 反代到 `127.0.0.1:8848/nacos/`，允许 `182.200.0.0/16` 和 `10.1.1.0/24` | VERIFIED |

未认证的命名空间接口返回：

| 命名空间 ID | 显示名 | configCount |
|---|---|---|
| 空（public） | public | 1 |
| `dev` | 开发环境 | 16 |
| `prod` | 生产环境 | 20 |

这只说明 Nacos 里存着这么多配置。它不说明 trade-flow 正在读取它们。

## 应用实际怎么用 Nacos

证据 PE-03-002，来自仓库 `application-prod.yml`，状态 `INFERRED`，因为没有把运行中的 Jar 解出来和仓库逐字节对比。

Ingress、Analytics、Query 的生产文件都是：

- `spring.cloud.nacos.discovery.server-addr: 172.21.0.17`
- `namespace: prod`
- `group: DEFAULT_GROUP`
- 用户名和口令来自环境变量，仓库不写值
- `spring.config.import` 指向 `classpath:nacos/*.yaml`

Analytics 目录说明写明：`nacos/` 只是历史目录名，生产不连接 Nacos Config。这与本次看到的 classpath 导入方式一致，但是“运行中的进程没有拉取 Nacos 配置”仍是 `INFERRED`。没有读进程环境，也没有读 Nacos 配置历史。

两个正在运行的应用，Actuator 的 `discoveryComposite.discoveryClient` 都是 UP。这证明它们当时连上了某个发现客户端并自认为健康。由于服务列表接口 403，不能列出实例 IP、端口和健康实例数。

## 命名日志里出现过的服务名

`naming-server.log` 整个文件只有约 23 KB。尾部时间停在 2026-12-05，服务名出现过 `trade-ingress`、`trade-analytics`、`trade-query`、`ruoyi-ssm`、`ruoyi-ois`、以及更早计数里的 `ruoyi-gateway`、`ruoyi-system`、`ruoyi-resource`。

同一秒级窗口里，这些名字旁边既有无法归类的行，也有包含 `remove` 的行。日志没有解析出 `ip:port`。因此：

- 不能把 12 月 5 日的 `remove` 写成“服务已下线”。Ingress 和 Analytics 在 12 月 6 日仍是 UP。
- 不能把日志里的 `trade-query` 写成“Query 正在注册”。trade 主机上的 Query 单元是 inactive。
- 当前完整实例表状态是 `BLOCKED`。

## 未获取

- `prod` 的 20 个 Data ID、Group 和变更历史。
- 配置正文中的数据库、Redis、Kafka 地址。trade-flow 仓库自己的生产 YAML 已单独记录，那不是 Nacos 下发结果。
- 谁订阅了谁。发现关系只知道两个运行中的 trade 应用打开了 discovery。
