# 06 端到端数据链路

图见 [06-end-to-end-data-lineage.mmd](06-end-to-end-data-lineage.mmd)。实线只用于本次运行证据能接上的段落。虚线是仓库设计或未完成核对的段落。

采集时间：2026-12-06 16:42–16:45 +0800，外加仓库 HEAD `240f117e`。

## 逐段

| 段 | 来源 | 目标 | 方式 | 处理应用 | 关键对象 | 状态 |
|---|---|---|---|---|---|---|
| 外部回调入口 | 调用方未在窗口内抓包 | Nginx `172.21.0.7:10000` | HTTP | Nginx 1.24.0 | `/order/`、`/payment/`、`/fzy/`、`/tb/`、`/mt/`、`/jd/` | VERIFIED 路由存在 |
| Nginx 到 Ingress | `trade_ingress_active` | `127.0.0.1:8125` | HTTP | `trade-ingress` `777-trade_ingress` | context-path `/trade-ingress` | VERIFIED。ping 经 18115 仍落到该实例 |
| 原文与来源事件 | Ingress | 本机 MySQL | JDBC 池健康为 UP | Ingress | 仓库表 `trade_storage*`、`trade_thirdparty_event`、`trade_order_event`、`trade_payment_event` | PARTIALLY_VERIFIED。池是 UP，表是否仍是这些名字没有重查 |
| 回调运输 | Ingress | Analytics | Kafka `172.21.0.8:9092`，代码另有 MySQL fallback | 两端 `kafkaDelay` UP | 代码 Topic `tradeIngress_thirdPartyCallbacks` | PARTIALLY_VERIFIED。Broker 在，Topic 全名未可靠列出 |
| 补拉唤醒 | Analytics | Analytics | 代码中的 `tradePickupDue` 延迟 Topic | Analytics | 生产 Metadata 解出 `tradeAnalytics_tradePickupDue_delay300s_dlt` | PARTIALLY_VERIFIED |
| 分析账本 | Analytics | 本机 MySQL `trade_analytics` | JDBC | Analytics `778-trade_analytics` | `analyticsDataSource` UP | PARTIALLY_VERIFIED。库名来自仓库 YAML |
| 事实写入 | Analytics | Doris | 健康检查 `dorisDataSource` UP；审计用户 `doris_rw` | Analytics | `dwd_trade_order_fact_v1` 等，见 13 | VERIFIED 当时有写入和查询 |
| 稳定视图 | 查询方 | Doris 视图 | 审计 SQL 文本中出现视图名 | 未区分客户端 | `dwd_trade_order_fact_current`、商品和优惠 current | PARTIALLY_VERIFIED。11 秒审计尾部出现这些名字 |
| Query 服务 | 总览写规划在 ai 主机 | Doris 只读 | HTTP | `trade-query` | trade 主机单元 inactive，8118 未监听 | BLOCKED。不能写成正在服务 |
| DW Ops | 浏览器或内网 | `172.21.0.7:8131` | HTTP | Python dwops | `/healthz` 返回 UP | VERIFIED 进程健康。它调用了哪些 Analytics API 没有抓 |
| Flink CDC | MySQL 或 `172.21.0.9` | Doris | 属性文件 | 未见进程 | shop / goods / member | NOT_FOUND on checked hosts |
| 下游 ruoyi | takeout 主机进程 | 未知 | 未知 | crm、mms、ssm、ois 在跑 | 代码里有 `ruoyiSsm_ssmCallback` 组名 | INFERRED |

## 四个平台的入口差异

Nginx 和控制器同时存在，所以入口映射是 `VERIFIED` 的路由，业务规则仍是 `INFERRED`。

| 平台 | 公网路径 | 控制器 | 仓库描述的后续动作 |
|---|---|---|---|
| 富智云堂食 / POS | `/order/`、`/payment/`、`/fzy/` | `OrderController` `/order/store-push`，`PaymentController` `/payment/store-push`，`FzyController` `/fzy/member_sync` | 回调直接形成来源事件。订单类型 `02` 外卖在进 Mapper 前排除，这是总览和分层笔记中的设计，不是本次报文证明 |
| 美团 | `/mt/{eventType}` GET 与 POST | `MeituanController` | 代运营确认类回调可触发详情补拉。V2 样本说明当前生产样本是非接单代运营，不是接单必接推送 |
| 淘宝闪购 | `/tb/acceptOrder` | `TaobaoController` | 新订单触发详情查询；稳定退款单号才写退款 |
| 京东 | `/jd/` POST | `JdController` | 回调只触发查询；详情和金额拆分之后写订单、商品、优惠；金融包写支付和退款 |

内部补拉路径不在公网 Nginx 的 10000 端口上，例如 `/internal/meituan/pickup`、`/internal/taobao/pickup`、京东 pickup。它们由 Analytics 经内网调用。本次没有抓这些内部调用。

## Doris 之后

11 秒审计里没有 `ods_`、`dws_`、`ads_` 表名。出现的是 `dwd_trade_*_fact_v1` 和少量 `*_current`。因此“生产查询停在 DWD current，而不是一套 ODS 到 ADS 的同名分层”与 2026-12-02 分层笔记一致，但只对这段审计尾部成立，状态 `PARTIALLY_VERIFIED`。

Query、报表和 ruoyi 谁在读这些视图，本次 `BLOCKED`。
