# 19 生产操作与安全边界

本次调查保持只读。下面只记录看到的控制方式，不记录口令。

| 项 | 结论 | 状态 |
|---|---|---|
| 数据库登录 | SSH 用户不能无密码进入 MySQL 或 Doris。exporter 客户端文件模式 `0600` | VERIFIED 拒绝。权限类别没有 `SHOW GRANTS` |
| 应用账号名 | 仓库 YAML 使用 `app_user_trade_flow`、`doris_rw`、`doris_read_only`、`flink_cdc`、`flink_sync` | INFERRED 相对运行 Jar。审计里当时的 Doris 用户只有 `doris_rw` |
| 配置注入 | 槽位目录有 `runtime.env`、`instance.env`，模式 `0600`，属主 root。没有读取 | VERIFIED 文件存在且不可读 |
| Nacos | 鉴权打开。配置库存于本机 MySQL `ry-config`。trade 应用仓库写的是 classpath 配置，不是 Nacos 下发 | PARTIALLY_VERIFIED |
| 日志 | Ingress 仓库配置按 10 MB 滚动，保留 30 天，总量上限 2 GB。是否就是运行中的 logback，未从进程确认 | INFERRED |
| 敏感字段 | 调查输出未保存顾客姓名、电话、地址、支付凭证和口令。V2 美团样本另行脱敏 | VERIFIED 对本目录 |
| 审计 | Doris `fe.audit.log` 世界可读，尾部含 SQL。本次只带走聚合后的表名和用户名 | VERIFIED 日志存在。保留天数 `NOT_FOUND` |
| 备份 | 主机上有目录 `/opt/trade-mysql-backup`。没有列备份是否成功 | PARTIALLY_VERIFIED 目录名 |
| 发布 | 蓝绿槽、发布号和 Ansible 管理的 Nginx 已在 02 记录。回滚步骤只存在于仓库部署文档 | INFERRED |
| 网络 | trade 主机有 `trade-db-guard` 与 `trade-ingress-guard`。Doris 有 `doris-ingress-guard`。Nacos 与 Kafka Console 有来源网段限制 | VERIFIED 单元或配置存在。规则全文没有整表导出 |
| 审批 | 没有看到工单系统 | NOT_FOUND |

没有扩大只读权限，没有读取 `0600` 环境文件。
