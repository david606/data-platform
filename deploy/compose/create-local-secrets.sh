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
# Identity 是后续新增的独立账号；保留已存在的值，避免此脚本单独旋转该账号密码。
if [[ ! -s "$secret_dir/identity_db_password" ]]; then
  write_secret identity_db_password "$(openssl rand -hex 24)"
fi
# OAuth2 bootstrap credentials and signing keys are stable across script reruns.
[[ -s "$secret_dir/identity_bootstrap_admin_username" ]] || write_secret identity_bootstrap_admin_username "platform-admin"
[[ -s "$secret_dir/identity_bootstrap_admin_password" ]] || write_secret identity_bootstrap_admin_password "$(openssl rand -hex 32)"
[[ -s "$secret_dir/identity_service_client_secret" ]] || write_secret identity_service_client_secret "$(openssl rand -hex 32)"
if [[ ! -s "$secret_dir/identity_jwk_private_key" || ! -s "$secret_dir/identity_jwk_public_key" ]]; then
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$secret_dir/identity_jwk_private_key"
  openssl pkey -in "$secret_dir/identity_jwk_private_key" -pubout -out "$secret_dir/identity_jwk_public_key"
fi
write_secret nacos_username "local_nacos"
write_secret nacos_password "$(openssl rand -hex 24)"
# Nacos 2.5.1 官方 Docker 启动脚本要求通过环境变量提供 JWT 与节点身份密钥。
# Compose env_file 从本地受限文件注入，避免把密钥写入版本库或公开配置文件。
nacos_token="$(openssl rand -base64 48 | tr -d '\n')"
nacos_identity_value="$(openssl rand -hex 24)"
write_secret nacos-server.env "$(printf 'NACOS_AUTH_TOKEN=%s\nNACOS_AUTH_IDENTITY_KEY=%s\nNACOS_AUTH_IDENTITY_VALUE=%s\n' "$nacos_token" "nacosServerIdentity" "$nacos_identity_value")"

# 文件型 Compose Secret 在本地以只读 bind mount 实现，不能可靠应用
# Compose 声明的 uid/gid/mode；应用镜像以 UID 10001 运行，因此应用凭据文件
# 需要对容器内可读。宿主机 secrets 目录保持 0700，限制其他宿主机用户访问。
for name in \
  ingestion_db_password \
  task_control_db_password \
  worker_runtime_db_password \
  platform_management_db_password \
  data_service_db_password \
  identity_db_password \
  identity_bootstrap_admin_username \
  identity_bootstrap_admin_password \
  identity_service_client_secret \
  identity_jwk_private_key \
  identity_jwk_public_key \
  nacos_username \
  nacos_password \
  nacos-server.env; do
  chmod 444 "$secret_dir/$name"
done

echo "Local Compose secret files created; host secret directory remains private."
