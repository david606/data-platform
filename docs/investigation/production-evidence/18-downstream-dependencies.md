# 18 下游依赖

| 下游 | 证据 | 状态 |
|---|---|---|
| DW Ops | `172.21.0.7:8131/healthz` UP。Nginx `18117` 把 `/trade-analytics/` 转到正在运行的 Analytics | VERIFIED 调用路径存在。未抓业务请求 |
| Analytics 调用 Ingress | 稳定入口 `18115` 只开放少量路径，其中有 `/trade-ingress/event/`。总览说回灌经这个入口读来源事件 | PARTIALLY_VERIFIED 入口存在 |
| trade-query | trade 主机单元 inactive，无安装目录，8118 未监听。总览写规划部署在 ai 主机 | BLOCKED。未登录 ai 主机 |
| 查询模板 / 企微机器人 / 日对账四个 GET | 总览和 Query 控制器存在 | INFERRED。Query 进程未在 trade 主机证实 |
| ruoyi-crm、mms、ssm、ois | `172.21.0.12` 上四个 prod Jar 在跑 | VERIFIED 进程。它们是否读 Doris 或回调 Topic，未查配置 |
| SSM 消费回调 | 测试和监控代码写消费组 `ruoyiSsm_ssmCallback` | INFERRED。生产组列表解析失败 |
| 外部报表 | 未见独立 BI 进程 | NOT_FOUND |
| 文件导出或订阅 | 本次没有找到运行中的导出作业 | NOT_FOUND |
| 人工运营 | DW Ops 是总览中的运营入口，进程健康 | PARTIALLY_VERIFIED |

时效：总览把实时链路写成秒级攒批（约 4–5 秒可领取，另有 60 秒重试档），日对账是 T+1 的 10:00。这是设计时效，不是测量到的端到端延迟。状态 `INFERRED`。

Nacos 日志里出现过 ruoyi 服务名。那不是“这些服务正在调用 Query”的证明。
