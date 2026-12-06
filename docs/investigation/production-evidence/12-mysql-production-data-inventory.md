# 12 MySQL 生产数据

## 本次复核

证据 PE-12-001，2026-12-06 16:45 左右，主机 `VM-0-7-ubuntu` / `172.21.0.7`。

| 项 | 结果 | 状态 |
|---|---|---|
| 版本 | MySQL Community Server 8.0.45 | VERIFIED。与 2026-11-23 报告相同 |
| 进程 | `mysql.service` 自 2026-08-20 15:59 起 running。exporter `mysql_up 1`，uptime 约 9334006 秒 | VERIFIED |
| 监听 | IPv6 `3306` 与 `33060`。socket `/run/mysqld/mysqld.sock` 存在 | VERIFIED |
| 应用连通 | Ingress 三个数据源 UP；Analytics 的 analytics、storage、goods、shop 数据源 UP | VERIFIED 池健康。JDBC URL 没有从进程打印 |
| 仓库指向 | Ingress `127.0.0.1:3306/trade_flow`；Analytics `127.0.0.1:3306/trade_analytics`；用户名都是 `app_user_trade_flow` | INFERRED 相对运行中的 Jar |
| 登录 | `ubuntu` 无密码被拒绝。没有读取 exporter 的 `0600` 客户端配置，也没有尝试其他口令 | BLOCKED |

因此库清单、表清单、索引、分表数量、行数和保留策略都没有在本次重查。

## 历史结构，不能当成今天的 DDL

2026-11-23 14:01:46 的只读核验记录：

- `trade_flow`：16 张逻辑表 + `trade_storage_00`–`_99` + `trade_storage_blob_00`–`_99`，共 216 张基表，无视图。
- 逻辑表包括来源事件、支付事件、订单事件、第三方事件、Storage 模板、投递任务、失败日志、京东 Token、第三方配置、编号注册和保留控制。
- `trade_analytics`：45 张基表。订单归并在 `trade_analysis_order_state`。当时缺 `dim_jd_account_anchor`、`dim_jd_account_binding`、`trade_ssm_group_sync_checkpoint`，多一张 `dim_region`。
- 估算体积：`trade_flow` 逻辑表约 60 GiB 数据 + 69.5 GiB 索引；分表约 111.8 GiB 数据；`trade_analytics` 约 77.5 GiB 数据。`TABLE_ROWS` 是估算。
- 只读账号当时是 `flink_cdc`，对 `trade_%` 有 `SELECT`。`oms` 库名可见但看不到表。

12 月 SQL 脚本是否已执行，见 [01-existing-evidence-inventory.md](01-existing-evidence-inventory.md)。状态 `BLOCKED`。

## 职责划分（历史报告 + 当前总览）

| 类别 | 对象 | 状态 |
|---|---|---|
| 原始接入 | `trade_storage` / `trade_storage_blob` 及其 100+100 分表 | 历史 VERIFIED，当前未重查 |
| 来源事件 | `trade_thirdparty_event`、`trade_order_event`、`trade_payment_event` | 同上。事件表存键和 Storage 指针，不存拆开的金额列 |
| 处理账本 | `trade_analytics` 中的 process、flush、fact write、pickup、backfill、dead letter | 同上 |
| 维表维护源 | 门店、商品、品牌等 `dim_*` 在 MySQL；Doris 是副本 | 总览 INFERRED。CDC 进程本次 NOT_FOUND |
| 分析事实 | 不在 MySQL 作为现行订单事实 | 与 Doris 审计一致，仍未重查 MySQL 是否还有旧事实表 |

总览写原文热内容 14 天后迁到本地归档，总保留 60 天，元数据永久保留。归档根目录配置为 `/mnt/storage_archive/trade-storage-archive`。目录是否存在、清理任务是否在跑，本次 `BLOCKED`。

Query 还有独立库 `trade_query` 的设计。trade 主机没有 Query 安装目录。该库是否在别的实例上，`BLOCKED`。
