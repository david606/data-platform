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
| 登录 | 17:20:33，`flink_cdc`@`%` 经本机隧道登录 `VM-0-7-ubuntu`。`SHOW GRANTS` 含 `trade_%` 上的 `SELECT`、`SHOW VIEW`，以及 `RELOAD`、`PROCESS`、`LOCK TABLES`、复制客户端、`BACKUP_ADMIN`、`EVENT`、`TRIGGER`。授权清单里没有 `INSERT`、`UPDATE`、`DELETE` | VERIFIED |

## 17:20 当前对象

`information_schema.TABLES` 在 2026-12-06 17:20 的汇总。`TABLE_ROWS` 是 InnoDB 估算，下面不引用。体积是 `DATA_LENGTH` / `INDEX_LENGTH` 之和。

| 库 | 基表 | 数据 | 索引 | 说明 |
|---|---|---|---|---|
| `trade_flow` | 215 | 149.98 GiB | 48.66 GiB | 15 张逻辑表 + `trade_storage_00`–`99` + `trade_storage_blob_00`–`99`。两组分表各自只有一个列签名 |
| `trade_analytics` | 43 | 82.34 GiB | 12.95 GiB | 无分表 |
| `trade_query` | 4 | 1.6 MiB | 约 112 KiB | `quality_template`、`quality_robot`、`quality_plan`、`quality_run`，创建时间都是 2026-12-03 19:17:51 |
| `oms` | 0 | — | — | 库名可见，这个账号的 `information_schema` 没有返回表 |

相对 11 月 23 日的 16 张 `trade_flow` 逻辑表，现在没有 `trade_analysis_event_outbox`、`trade_event_delivery_attempt_log`、`trade_event_delivery_task`，多了 `mtx_message_outbox` 和 `mtx_message_delivery`。`trade_analytics` 从 45 张变为 43 张：四张 `trade_analysis_quality_*` 已不在，多了 `mtx_message_consumer_watermark`（创建于 2026-12-02 15:48:52）和 `mtx_message_inbox`。`dim_region` 仍在。`dim_jd_account_anchor`、`dim_jd_account_binding`、`trade_ssm_group_sync_checkpoint` 仍不在。

已点名核对、状态为 VERIFIED 的列和索引：

- `trade_analysis_event_process.wait_dependency` 为 `varchar(192)`，索引 `idx_process_dependency (wait_dependency, status, outbox_id)`。
- `trade_analysis_order_state.latest_flush_revision` 和 `confirmed_flush_revision` 都是可空 `bigint`。

`trade-flow-analysis-outbox-drop-2026-12-02.sql` 里的 `DROP TABLE` 仍是注释。表已经不在，所以不能把这份文件写成删除动作本身。

`trade_flow` 逻辑表里数据最大的是 `trade_thirdparty_event`（13.06 GiB 数据、23.19 GiB 索引）。`trade_analytics` 数据最大的是 `trade_analysis_flush_task_payload`（39.76 GiB）。`trade_storage` 与 `trade_storage_blob` 模板表的 `DATA_LENGTH` 是 16 KiB，正文在 200 张分表里，分表数据合计 124.03 GiB。归档目录 `/mnt/storage_archive/trade-storage-archive` 这次没有上主机查看，仍是 `BLOCKED`。

## 历史结构，不能当成今天的 DDL

2026-11-23 14:01:46 的只读核验记录：

- `trade_flow`：16 张逻辑表 + `trade_storage_00`–`_99` + `trade_storage_blob_00`–`_99`，共 216 张基表，无视图。
- 逻辑表包括来源事件、支付事件、订单事件、第三方事件、Storage 模板、投递任务、失败日志、京东 Token、第三方配置、编号注册和保留控制。
- `trade_analytics`：45 张基表。订单归并在 `trade_analysis_order_state`。当时缺 `dim_jd_account_anchor`、`dim_jd_account_binding`、`trade_ssm_group_sync_checkpoint`，多一张 `dim_region`。
- 估算体积：`trade_flow` 逻辑表约 60 GiB 数据 + 69.5 GiB 索引；分表约 111.8 GiB 数据；`trade_analytics` 约 77.5 GiB 数据。`TABLE_ROWS` 是估算。
- 只读账号当时是 `flink_cdc`，对 `trade_%` 有 `SELECT`。`oms` 库名可见但看不到表。

12 月脚本点名对象的在库情况见上一节。历史体积数字不再当作当前体积。

## 职责划分（历史报告 + 当前总览）

| 类别 | 对象 | 状态 |
|---|---|---|
| 原始接入 | `trade_storage` / `trade_storage_blob` 及其 100+100 分表 | VERIFIED 对象仍在。列签名只证明组内一致 |
| 来源事件 | `trade_thirdparty_event`、`trade_order_event`、`trade_payment_event` | VERIFIED 表在。列清单仍是键、哈希和 Storage 指针，没有拆开的金额列 |
| 处理账本 | `trade_analytics` 中的 process、flush、fact write、pickup、backfill、dead letter | VERIFIED 这些表名仍在 |
| 维表维护源 | 门店、商品、品牌等 `dim_*` 在 MySQL；Doris 有同名副本 | 表名两边都在。CDC 进程本次 NOT_FOUND |
| 分析事实 | MySQL 没有 `dwd_trade_*_fact` | VERIFIED 这次返回的 MySQL 表名里没有这组事实表 |

总览写原文热内容 14 天后迁到本地归档，总保留 60 天，元数据永久保留。归档根目录配置为 `/mnt/storage_archive/trade-storage-archive`。目录是否存在、清理任务是否在跑，本次 `BLOCKED`。

`trade_query` 就在这台 MySQL 上，四张质量表已创建。trade 主机仍没有 Query 安装目录，服务进程是否在 ai 主机，`BLOCKED`。仓库脚本写的库名是 `trade-query`，线上库名是 `trade_query`。
