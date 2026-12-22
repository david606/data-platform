# IDEA / CLI 环境变量（local 与 dev）

> **文档类型**：派生说明  
> **维护责任**：工程负责人  

## 文件

| 文件 | 是否提交 | 说明 |
|---|---|---|
| `.env.local.example` / `.env.dev.example` | 是 | 全量模板，章节结构一致 |
| `.env.local` / `.env.dev` | 否（gitignore） | 个人副本，从对应 `*.example` 复制并填写密钥 |
| `.env.active` | 否（gitignore） | 符号链接，指向当前使用的 `.env.local` 或 `.env.dev` |
| `../scripts/select-environment.sh` | 是 | 把 `.env.active` 切到 local 或 dev |

`deploy/compose/.env` 仅用于 Docker Compose 插值，与 IDEA 的 EnvFile **分开维护**。

## 一次性初始化

```bash
cp deploy/environments/.env.local.example deploy/environments/.env.local
cp deploy/environments/.env.dev.example deploy/environments/.env.dev
chmod 600 deploy/environments/.env.local deploy/environments/.env.dev
# 填写六个 *_DB_PASSWORD、PIPELINE_DB_PASSWORD、IDENTITY_GATEWAY_TOKEN、dev 的 NACOS_PASSWORD 等
# 密码来源：deploy/compose/secrets/
```

将 `<your-home>` 替换为本机家目录绝对路径（EnvFile 不展开 `~`）。

## 切换环境（IDEA 九服务共用）

```bash
./deploy/scripts/select-environment.sh local   # 或 dev
./deploy/scripts/select-environment.sh status
```

九个 Run Configuration 的 EnvFile 固定为 `deploy/environments/.env.active`。  
**切换后必须重启**已在 IDEA 中运行的服务。

## 验证

```bash
./deploy/scripts/select-environment.sh local
nc -z 127.0.0.1 3306 8848 9848 19092
```

详见 [IDEA 本地启动指南](../../docs/development/idea-local-startup-guide.md)。