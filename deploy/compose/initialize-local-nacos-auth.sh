#!/usr/bin/env bash
set -euo pipefail

# 开启 NACOS_AUTH_ENABLE=true 后，先启动 Nacos，再运行本脚本初始化/验证本地管理员凭据。
script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
secret_dir="$script_dir/secrets"
base_url="${NACOS_SERVER_URL:-http://127.0.0.1:8848}"
username="$(cat "$secret_dir/nacos_username")"
password="$(cat "$secret_dir/nacos_password")"

login() {
  curl -fsS --connect-timeout 5 --max-time 15 \
    -X POST "$base_url/nacos/v1/auth/login" \
    --data-urlencode "username=$username" \
    --data-urlencode "password=$password"
}

# 已初始化时直接验证登录；未初始化时通过 Nacos 2.5.x bootstrap API 设置管理员密码。
if ! login >/dev/null 2>&1; then
  bootstrap="$(curl -fsS --connect-timeout 5 --max-time 15 \
    -X POST "$base_url/nacos/v1/auth/users/admin" \
    --data-urlencode "password=$password")"
  jq -e --arg username "$username" '.username == $username' <<< "$bootstrap" >/dev/null
fi

login_response="$(login)"
access_token="$(jq -er '.accessToken' <<< "$login_response")"
test -n "$access_token"

if [ -n "${NACOS_ACCESS_TOKEN_FILE:-}" ]; then
  umask 077
  printf '%s' "$access_token" > "$NACOS_ACCESS_TOKEN_FILE"
fi

echo "Nacos administrator initialization/login verified."
