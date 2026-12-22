# IDEA Run Configurations

本目录存放团队共享的 IntelliJ IDEA Run Configuration。设计说明见
[`docs/development/idea-local-startup-guide.md`](../docs/development/idea-local-startup-guide.md)。

## 文件

| 文件 | 内容 |
|---|---|
| `1-identity.run.xml` … `9-gateway.run.xml` | 九个服务的单服务配置，编号即推荐启动顺序 |
| `ALL-services.run.xml` | 九服务 Compound 配置 |
| `.gitignore` | 本目录的相对忽略规则 |

环境变量与密钥见 [`deploy/environments/README.md`](../deploy/environments/README.md)。

## 环境切换（local / dev）

1. 准备好 `deploy/environments/.env.local` 与 `.env.dev`（见 environments 目录 README）。
2. 执行：

   ```bash
   ./deploy/scripts/select-environment.sh local   # 本机 Docker + 127.0.0.1
   ./deploy/scripts/select-environment.sh dev     # 共享 dev 集群
   ```

3. 在 IDEA 中启动 `1-identity` … `9-gateway` 或 `ALL-services`。  
   切换 `select-environment.sh` 后需**停服再启**。

九个配置的 EnvFile 均指向 `deploy/environments/.env.active`；Run 内仅保留各服务 `SERVER_PORT` 与 JDK，避免内联变量覆盖 env 文件。

## EnvFile 插件

需安装第三方插件 *EnvFile*。未安装时需把密钥导出到登录 Shell，并由从终端启动的 IDEA 继承（见启动指南 §6.4）。

## 输出目录

local 默认路径在 `.env.local.example` 的「本机文件目录」一节；dev 在 `.env.dev.example` 中通常指向同一 `~/.data-platform/dev` 以便联调。

## Compound 配置

`ALL-services` 会并行启动九个服务。基础设施（MySQL / Kafka / Nacos）需先按指南单独启动。

## JDK

九个配置使用 `ALTERNATIVE_JRE_PATH=temurin-21`。若未注册该 SDK，在 `Project Structure → SDKs` 中添加 Temurin 21 并命名为 `temurin-21`（或改为与你本机一致的名称）。
