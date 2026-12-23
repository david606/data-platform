#!/usr/bin/env bash
set -euo pipefail

# 生成本机 Compose / IDEA 开发凭据。
# 1. 只写入缺失文件；已存在的 Secrets 一律不覆盖、不删除。
# 2. 使用 openssl 读取操作系统 CSPRNG，不使用固定密码或硬编码 token。
# 3. 不把真实密钥打印到终端。
# 4. 默认目录为本脚本旁的 secrets/；可用 DATA_PLATFORM_SECRETS_DIR 覆盖（仅供隔离验证）。

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
secret_dir="${DATA_PLATFORM_SECRETS_DIR:-$script_dir/secrets}"

command -v openssl >/dev/null 2>&1 || {
  echo "ERROR: openssl is required to generate local secrets" >&2
  exit 1
}

umask 077
mkdir -p "$secret_dir" || {
  echo "ERROR: failed to create secret directory: $secret_dir" >&2
  exit 1
}
chmod 700 "$secret_dir" || {
  echo "ERROR: failed to restrict secret directory permissions: $secret_dir" >&2
  exit 1
}

rand_hex() {
  local bytes="$1"
  local value
  value="$(openssl rand -hex "$bytes")" || {
    echo "ERROR: openssl rand failed" >&2
    exit 1
  }
  if [[ -z "$value" ]]; then
    echo "ERROR: openssl rand returned an empty value" >&2
    exit 1
  fi
  printf '%s' "$value"
}

sha256_hex() {
  printf '%s' "$1" | openssl dgst -sha256 | awk '{print $NF}'
}

restrict_file() {
  local path="$1"
  chmod 600 "$path" || {
    echo "ERROR: failed to set 0600 on $path" >&2
    exit 1
  }
}

# 文件已存在则跳过（含空文件）。缺失时写入 $2。
# 第三个参数为 true 时允许写入空内容（Doris 空密码）。
write_if_missing() {
  local name="$1"
  local value="$2"
  local allow_empty="${3:-false}"
  local path="$secret_dir/$name"

  if [[ -e "$path" ]]; then
    if [[ ! -f "$path" ]]; then
      echo "ERROR: secret path exists but is not a regular file: $path" >&2
      exit 1
    fi
    restrict_file "$path"
    echo "skip existing $name"
    return 0
  fi

  if [[ "$allow_empty" != "true" && -z "$value" ]]; then
    echo "ERROR: refusing to write empty secret: $name" >&2
    exit 1
  fi

  printf '%s' "$value" > "$path" || {
    echo "ERROR: failed to write $path" >&2
    exit 1
  }
  restrict_file "$path"
  echo "created $name"
}

write_if_missing mysql_root_password "$(rand_hex 24)"
write_if_missing ingestion_db_password "$(rand_hex 24)"
write_if_missing task_control_db_password "$(rand_hex 24)"
write_if_missing worker_runtime_db_password "$(rand_hex 24)"
write_if_missing platform_management_db_password "$(rand_hex 24)"
write_if_missing data_service_db_password "$(rand_hex 24)"
write_if_missing pipeline_db_password "$(rand_hex 24)"
write_if_missing nacos_username "local_nacos"
write_if_missing nacos_password "$(rand_hex 24)"

# Nacos 2.5.1 官方镜像通过环境变量读取 JWT 与节点身份密钥。
# 直接写入文件，避免 $(...) 截掉末尾换行。
if [[ ! -e "$secret_dir/nacos-server.env" ]]; then
  nacos_token="$(openssl rand -base64 48 | tr -d '\n')" || {
    echo "ERROR: openssl rand -base64 failed" >&2
    exit 1
  }
  nacos_identity_value="$(rand_hex 24)"
  printf 'NACOS_AUTH_TOKEN=%s\nNACOS_AUTH_IDENTITY_KEY=%s\nNACOS_AUTH_IDENTITY_VALUE=%s\n' \
    "$nacos_token" "nacosServerIdentity" "$nacos_identity_value" \
    > "$secret_dir/nacos-server.env" || {
    echo "ERROR: failed to write $secret_dir/nacos-server.env" >&2
    exit 1
  }
  restrict_file "$secret_dir/nacos-server.env"
  echo "created nacos-server.env"
  unset nacos_token nacos_identity_value
else
  write_if_missing nacos-server.env "unused"
fi

# Gateway 与 Identity 共享的服务间令牌。约定与 CI / .env.example 一致：openssl rand -hex 24。
write_if_missing identity_gateway_token "$(rand_hex 24)"

# Worker → Ingestion 专用服务令牌（E2-01-SEC-01）。与 identity_gateway_token 严格分离。
# 同一份文件被 ingestion 与 worker-runtime 共同挂载，保证两端自动同值。
write_if_missing worker_ingestion_token "$(rand_hex 32)"

# Identity API Key 表只保存 SHA-256 哈希。明文写入 gitignore 目录下的 caller 文件，不打印。
if [[ ! -e "$secret_dir/identity_api_keys.yaml" ]]; then
  api_secret="$(rand_hex 32)"
  api_secret_hash="$(sha256_hex "$api_secret")"
  if [[ ! "$api_secret_hash" =~ ^[0-9a-f]{64}$ ]]; then
    echo "ERROR: SHA-256 hash is not 64 lowercase hex characters" >&2
    exit 1
  fi
  cat > "$secret_dir/identity_api_keys.yaml" <<EOF
identity:
  api-keys:
    - key-id: local-dev-key
      caller-id: local-dev-caller
      secret-hash: ${api_secret_hash}
      enabled: true
      expires-at: 2027-12-31T00:00:00Z
EOF
  restrict_file "$secret_dir/identity_api_keys.yaml"
  echo "created identity_api_keys.yaml"
  write_if_missing identity_api_key.caller "local-dev-key.${api_secret}"
  unset api_secret api_secret_hash
else
  write_if_missing identity_api_keys.yaml "unused"
  if [[ -e "$secret_dir/identity_api_key.caller" ]]; then
    write_if_missing identity_api_key.caller "unused"
  else
    echo "skip identity_api_key.caller (yaml already exists; plaintext is not recoverable)"
  fi
fi

# local / 共享 Doris 当前使用 root 空密码。Compose configtree 需要该文件存在，空文件即空密码。
# 不得写入随机密码，否则与现网 Doris 认证不一致。
write_if_missing platform.doris.datasource.password "" true

echo "Local secret files are ready; existing files were not overwritten."
echo "Host secret directory remains private (0700); secret files are 0600."
