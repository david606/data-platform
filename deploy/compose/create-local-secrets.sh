#!/usr/bin/env bash
set -euo pipefail

# Create disposable local Compose credentials; values are never printed.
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

echo "Local Compose secret files created with restrictive permissions."
