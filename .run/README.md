# IDEA Run Configurations

本目录存放团队共享的 IntelliJ IDEA Run Configuration。设计说明见
[`docs/development/idea-local-startup-guide.md`](../docs/development/idea-local-startup-guide.md)。

## 文件

| 文件 | 内容 |
|---|---|
| `1-identity.run.xml` … `9-gateway.run.xml` | 九个服务的单服务配置，编号即推荐启动顺序 |
| `ALL-services.run.xml` | 九服务 Compound 配置 |
| `.env.local.example` | 每位开发人员本机密钥的模板，**不含真实值** |
| `.gitignore` | 本目录的相对忽略规则 |

## 一次性配置（每位开发人员）

这九个配置**不包含任何密码或 Token**。以下变量必须在启动前由本机提供，
否则对应服务会因占位符无法解析而启动失败：

```
PLATFORM_MANAGEMENT_DB_PASSWORD
INGESTION_DB_PASSWORD
TASK_CONTROL_DB_PASSWORD
WORKER_RUNTIME_DB_PASSWORD
DATA_SERVICE_DB_PASSWORD
SPRING_DATASOURCE_PASSWORD        # pipeline only — NOT PIPELINE_DB_PASSWORD
IDENTITY_GATEWAY_TOKEN
```

数据库密码的权威来源是 `deploy/compose/secrets/*_db_password`，
服务间令牌的权威来源是 `deploy/compose/secrets/identity_gateway_token`。

> **pipeline 的变量名与其他服务不同**：`services/pipeline/src/main/resources/application.yml`
> 的 `spring.datasource` 块没有 `password` 键，因此它读取 Spring Boot 标准属性
> `spring.datasource.password`，对应环境变量 `SPRING_DATASOURCE_PASSWORD`。
> `PIPELINE_DB_PASSWORD` 只对 `src/test/resources/application-test.yml` 生效。
> 已用 Spring `StandardEnvironment` 实测确认。

三种注入方式，按推荐顺序：

1. **登录 shell 环境（无插件依赖，推荐）**
   在 `~/.zshrc` 中加入：

   ```sh
   export PLATFORM_MANAGEMENT_DB_PASSWORD="$(cat <repo>/deploy/compose/secrets/platform_management_db_password)"
   # …其余四个 DB 密码同理
   export SPRING_DATASOURCE_PASSWORD="$(cat <repo>/deploy/compose/secrets/pipeline_db_password)"   # pipeline only
   export IDENTITY_GATEWAY_TOKEN="$(cat <repo>/deploy/compose/secrets/identity_gateway_token)"
   ```

   然后重启 IDEA（从终端启动
   `/Applications/IntelliJ IDEA.app/Contents/MacOS/idea .` 可确保继承环境）。
   IDEA 会为 Run Configuration 继承登录 shell 的环境变量。

2. **EnvFile 插件（可选，需自行安装）**
   安装第三方插件 *EnvFile*，在目标配置的 `EnvFile` 字段指向 `.run/.env.local`。
   该文件已被忽略，模板见 `.env.local.example`。**仓库不声明此插件依赖**，
   未安装时配置仍可运行，只是需要走方式 1 或 3。

3. **逐个配置手工填写（不推荐）**
   在 IDEA 的 `Environment variables` 中手工输入。注意 `.run/*.run.xml`
   是共享文件，一旦填入真实值就会进入版本库。

## 输出目录

三个服务在本机使用以下目录（不修改应用默认配置，仅由 Run Configuration 覆盖）：

| 服务 | 变量 | 值 |
|---|---|---|
| Worker Runtime | `WORKER_OUTPUT_ROOT` | `$USER_HOME$/.data-platform/worker-output` |
| Data Service | `PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT` | `$USER_HOME$/.data-platform/data-service` |
| Platform Management | `PLATFORM_MANIFEST_ROOT` | `$USER_HOME$/.data-platform/manifests` |

这些目录在服务启动时自动创建。三者是**相互独立**的目录：
Worker 写输出、Data Service 读输出、Platform Management 读 Manifest，
只有真实联调时才需要它们指向同一位置。

## Compound 配置

`ALL-services` 会并行启动九个服务。它**不是依赖编排器**：
IDEA 不保证成员启动顺序，也不等待前一个服务就绪。基础设施
（MySQL / Kafka / Nacos）不在其中，需先按指南单独启动。

## JDK

九个配置使用 `ALTERNATIVE_JRE_PATH=21`。若 IDEA 未注册名为 `21` 的 SDK，
需在 `Project Structure → SDKs` 中添加 Temurin 21（本机路径
`~/.sdkman/candidates/java/21.0.13.1+2-tem`），并把名称设为 `21`。
