# 13 Doris 生产数据

## 本次复核

证据 PE-13-001，2026-12-06 16:42–16:45 +0800，`VM-0-2-ubuntu` / `172.21.0.2`。

| 项 | 结果 | 状态 |
|---|---|---|
| 安装 | `/opt/doris/current` 指向 `apache-doris-4.0.7-bin-x64` | VERIFIED |
| 产品版本 | FE 指标 `doris_fe_version{version="doris-4.0.7-rc02", short_hash="35854e7e92a"}` | VERIFIED。与 11 月 23 日字符串的产品版本和短哈希一致 |
| 进程 | `doris-fe` 与 `doris-be` 自 2026-12-02 12:54 起 running | VERIFIED |
| Java | FE 使用 OpenJDK 17.0.19，堆 `-Xms4096m -Xmx6144m` | VERIFIED |
| 端口 | FE `8030`、`9010`、`9020`、`9030`、`8070`；BE `8040`、`8050`、`8060`、`9050`、`9060` | VERIFIED |
| 网络 | `priority_networks = 172.21.0.2/32` | VERIFIED |
| BE 健康 | `http://172.21.0.2:8040/api/health` 返回 OK | VERIFIED |
| 内存与合并 | `mem_limit = 50%`；`be_custom.conf` 中累积合并和 Base 合并线程都是 2 | VERIFIED。与仓库部署说明一致 |
| 管理接口 | `/rest/v2/manager/cluster/cluster_info/conn_info` 返回 401 | BLOCKED |
| MySQL 协议 | 本机 `ubuntu` 连接 `9030` 被拒绝 | BLOCKED。没有 `SHOW CREATE TABLE`、`SHOW PARTITIONS`、`SHOW FRONTENDS` |
| FE `/api/bootstrap` | HTTP 200，但 version 和端口字段是空值 | 该接口不能用来证明版本。版本以 FE 指标为准 |

## 当时正在被访问的表

`fe.audit.log` 尾部约 1.5 MB，时间 2026-12-06 16:45:42 至 16:45:53。摘录时去掉了字符串字面量，只统计标识符。333 行全部带用户 `doris_rw`。语句粗分类：select 293、insert 18、update 11、show 1。

出现的业务标识符：

| 名字 | 尾部计数 | 说明 |
|---|---|---|
| `trade_warehouse` | 674 | 库名 |
| `dwd_trade_order_item_fact_v1` | 383 | 物理表 |
| `dwd_trade_order_fact_v1` | 122 | 物理表 |
| `dwd_trade_refund_item_fact_v1` | 53 | 物理表 |
| `dwd_trade_order_discount_fact_v1` | 51 | 物理表 |
| `dwd_trade_payment_fact_v1` | 25 | 物理表 |
| `dwd_trade_refund_fact_v1` | 20 | 物理表 |
| `dwd_trade_complaint_fact_v1` | 10 | 物理表 |
| `dwd_trade_settlement_entry_fact_v1` | 10 | 物理表 |
| `dwd_trade_order_fact_current` | 8 | 视图名出现在 SQL 文本中 |
| `dwd_trade_order_item_fact_current` | 8 | 同上 |
| `dwd_trade_order_discount_fact_current` | 8 | 同上 |

这 11 秒不能代表全库对象，也不能代表没有别的用户。它能说明：现行写入账号 `doris_rw` 当时在写并查询 CDM 事实表；current 是被查询的名字；尾部没有 `ods_`、`dws_`、`ads_`。

`update` 出现 11 次。没有 SQL 正文，不能区分这是显式 UPDATE 还是审计对导入的分类。Unique Key / Merge-on-Write 因此仍是 `BLOCKED`。

## 历史对象清单

2026-11-23 报告：`trade_warehouse` 基表 26 张、视图 11 个；`SELECT VERSION()` 的 `5.7.99` 是协议兼容号。视图定义当时要从 `information_schema.views` 读。该清单今天没有重导。12 月 4 日 Doris SQL 是否已执行，`BLOCKED`。

仓库写明物理事实版本是 `v1`，查询走 `*_current`。生产 Analytics YAML 写 `doris-facts-physical-version: v1`，`target-modes.v1: STREAM_LOAD`，默认模式 `JDBC`。运行中的 `dorisDataSource` 为 UP，与“Analytics 正在使用这条连接”一致。Stream Load 是否在那 11 秒内发生，审计分类没有单独的 stream 关键字，状态 `NOT_FOUND`。

## 分层

生产命名里有 `dwd_` 和 `dim_` 的历史设计。本次审计尾部只看到 `dwd_trade_*`。没有证据表明 ODS、DWS、ADS 已经建成独立层。旧 Flink 版本表是否还在，本次 `BLOCKED`。
