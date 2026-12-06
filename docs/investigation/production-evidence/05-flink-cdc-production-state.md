# 05 Flink CDC

## 结论

在已经登录的 trade 主机和 Doris 主机上，没有 Flink JobManager、TaskManager 或 CDC 作业进程。仓库里有四套 CDC 作业和指向生产地址的属性文件。这只能说明代码和配置存在，不能说明作业正在运行。

## 已检查的运行面

证据 PE-05-001，2026-12-06 16:42–16:45 +0800。

| 位置 | 看到的内容 | 状态 |
|---|---|---|
| `172.21.0.7` 进程与 systemd | 没有 Flink Java 进程，`/opt` 下没有名称含 flink 的目录 | NOT_FOUND |
| `172.21.0.2` 进程与 systemd | 没有 Flink 服务。用户 `flink` 的进程列表为空。`/home/flink` 存在且权限 `750`，目录内容读不了 | NOT_FOUND |
| `172.21.0.2` SSH 会话 | 有 `xp_flink_jump` 会话，开始于 2026-12-04 14:09。这是登录会话，不是 Flink 进程 | VERIFIED |
| `trade-goods-cdc-acceptance.service` | failed，启动于 2026-10-20 18:36:30，命令是一次性 Python `cdc_acceptance.py` | VERIFIED 它失败过。它不是 Flink 集群 |

ai 主机、supply 主机和 `172.21.0.8` 没有登录。作业是否在这些机器上，状态 `BLOCKED`。

## 仓库中的作业

状态全部是 `INFERRED`。来源是 `trade-flink-job` 模块，HEAD `240f117e`。

| 模块 | 属性文件中的来源 | Doris | server-id |
|---|---|---|---|
| `trade-cdc` | 旧交易 CDC，总览写明旧六张版本事实表 CDC 已废弃 | 未在本次重读全部属性 | 未重核 |
| `trade-shop-cdc` | `172.21.0.7:3306/trade_analytics`，用户 `flink_cdc` | `172.21.0.2:8030/trade_warehouse`，用户 `flink_sync` | `7601-7602` |
| `trade-goods-cdc` | 同上 | 同上 | `7701-7702` |
| `trade-member-cdc` 品牌会员 | `172.21.0.9:3306/mms_manage`，用户 `cdc_mms_ro` | 同上 | `7801-7802` |
| `trade-member-cdc` 门店会员 | `172.21.0.7:3306/trade_analytics`，用户 `flink_cdc` | 同上 | `7901-7902` |

属性文件没有写 Flink 版本、Checkpoint 间隔、重启策略和并行度。这些项对生产运行状态都是 `NOT_FOUND`。口令不在属性文件正文里的部分没有追查。

总览说：shop 六表、商品六表由 MySQL 维护，CDC 复制到 Doris；品牌会员从 `mms_manage.member_info` 复制到 `dwd_member_info_fact_v1`；门店会员从 `trade_analytics.dwd_store_member_info_fact` 复制。订单事实不靠这套 CDC，而靠 Analytics 写 Doris。该说法与本次 Doris 审计里出现的 `dwd_trade_*_fact_v1` 写入用户 `doris_rw` 相符，但 CDC 作业本身没有进程证据。

## 明确区分

- 配置中存在：shop、goods、member 三套属性，以及旧 `trade-cdc` 模块。
- 代码中存在：对应 Job 类和 Doris Sink。
- 生产正在运行：本次两台主机上未发现。
- 已停止：没有 Job 列表，不能把“没看到进程”写成“历史上曾经提交并已取消”。
