#!/usr/bin/env bash
# 将 deploy/environments/.env.active 指向 local 或 dev 个人环境文件。
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENV_DIR="${REPO_ROOT}/deploy/environments"
ACTIVE="${ENV_DIR}/.env.active"

usage() {
  cat <<'EOF'
用法: deploy/scripts/select-environment.sh <local|dev|status>

  local   .env.active -> deploy/environments/.env.local
  dev     .env.active -> deploy/environments/.env.dev
  status  显示当前链接目标

IDEA 九个 Run Configuration 的 EnvFile 固定加载 .env.active。
切换后请停止并重新启动已在运行的服务。
EOF
}

require_target() {
  local name=$1
  local path="${ENV_DIR}/.env.${name}"
  if [[ ! -f "${path}" ]]; then
    echo "缺少 ${path}" >&2
    echo "请先: cp deploy/environments/.env.${name}.example deploy/environments/.env.${name}" >&2
    echo "并填写 deploy/compose/secrets/ 中的密码与令牌。" >&2
    exit 1
  fi
}

case "${1:-}" in
  local|dev)
    require_target "$1"
    ln -sf ".env.$1" "${ACTIVE}"
    echo "active -> deploy/environments/.env.$1"
    ;;
  status)
    if [[ -L "${ACTIVE}" ]]; then
      echo "active -> $(readlink "${ACTIVE}") ($(readlink -f "${ACTIVE}"))"
    elif [[ -f "${ACTIVE}" ]]; then
      echo "active is a regular file (expected symlink): ${ACTIVE}" >&2
      exit 1
    else
      echo "未设置 .env.active；请运行: ./deploy/scripts/select-environment.sh local" >&2
      exit 1
    fi
    ;;
  -h|--help|"")
    usage
    [[ -n "${1:-}" ]] || exit 1
    ;;
  *)
    usage >&2
    exit 1
    ;;
esac