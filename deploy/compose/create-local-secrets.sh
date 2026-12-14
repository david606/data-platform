#!/usr/bin/env bash
set -euo pipefail

# 本地 Compose 凭据只用于开发环境；目录权限限制宿主机访问范围。
secret_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/secrets"
umask 077
mkdir -p "$secret_dir"
chmod 700 "$secret_dir"

write_secret() {
  local name="$1" value="$2"
  printf '%s' "$value" > "$secret_dir/$name"
  chmod 600 "$secret_dir/$name"
}

write_secret mysql_root_password "$(openssl rand -hex 24)"
write_secret ingestion_db_password "$(openssl rand -hex 24)"
write_secret task_control_db_password "$(openssl rand -hex 24)"
write_secret worker_runtime_db_password "$(openssl rand -hex 24)"
write_secret platform_management_db_password "$(openssl rand -hex 24)"
write_secret data_service_db_password "$(openssl rand -hex 24)"
write_secret nacos_username "local_nacos"
write_secret nacos_password "$(openssl rand -hex 24)"
# Nacos 2.5.1 官方镜像没有为这些服务端认证参数提供 *_FILE 环境变量。
# 使用官方支持的 init.d/custom.properties 文件注入，避免凭据进入容器环境变量。
nacos_token="$(openssl rand -base64 48 | tr -d '\n')"
nacos_identity_value="$(openssl rand -hex 24)"
write_secret nacos-server-auth.properties "$(printf 'nacos.core.auth.plugin.nacos.token.secret.key=%s\nnacos.core.auth.server.identity.key=%s\nnacos.core.auth.server.identity.value=%s\n' "$nacos_token" "nacosServerIdentity" "$nacos_identity_value")"

# 文件型 Compose Secret 在本地以只读 bind mount 实现，不能可靠应用
# Compose 声明的 uid/gid/mode；应用镜像以 UID 10001 运行，因此应用凭据文件
# 需要对容器内可读。宿主机 secrets 目录保持 0700，限制其他宿主机用户访问。
for name in \
  ingestion_db_password \
  task_control_db_password \
  worker_runtime_db_password \
  platform_management_db_password \
  data_service_db_password \
  nacos_username \
  nacos_password \
  nacos-server-auth.properties; do
  chmod 444 "$secret_dir/$name"
done

echo "Local Compose secret files created; host secret directory remains private."
