#!/bin/bash
set -euo pipefail

# dev 环境 Doris 初始化脚本
# 用途：在共享 dev Doris（192.168.1.50:9030）上创建 data_platform_poc 库与三张 POC 表。
# 1. 只执行 CREATE ... IF NOT EXISTS；不删除库、表或数据。
# 2. 不修改 Doris 账号与鉴权。dev Doris 当前 root 为空密码，这是已知风险，见
#    docs/development/idea-local-startup-guide.md 的 dev 环境一节。
# 3. 执行后用 SHOW TABLES 断言三张表存在，缺一即失败退出。

DEV_DORIS_HOST="${DEV_DORIS_HOST:-192.168.1.50}"
DEV_DORIS_PORT="${DEV_DORIS_PORT:-9030}"
DEV_DORIS_USER="${DEV_DORIS_USER:-root}"
DEV_DORIS_PASSWORD="${DEV_DORIS_PASSWORD:-}"
SCHEMA_FILE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/doris-poc-schema.sql"

if [[ ! -f "$SCHEMA_FILE" ]]; then
  echo "ERROR: schema file not found: ${SCHEMA_FILE}" >&2
  exit 1
fi

doris_sql() {
  MYSQL_PWD="$DEV_DORIS_PASSWORD" mysql \
    --protocol=TCP \
    -h "$DEV_DORIS_HOST" \
    -P "$DEV_DORIS_PORT" \
    -u "$DEV_DORIS_USER" \
    --default-character-set=utf8mb4 \
    -N -B -e "$1"
}

echo "Provisioning dev Doris at ${DEV_DORIS_HOST}:${DEV_DORIS_PORT} ..."

MYSQL_PWD="$DEV_DORIS_PASSWORD" mysql \
  --protocol=TCP \
  -h "$DEV_DORIS_HOST" \
  -P "$DEV_DORIS_PORT" \
  -u "$DEV_DORIS_USER" \
  --default-character-set=utf8mb4 < "$SCHEMA_FILE"

echo "Schema applied. Verifying tables ..."

missing=0
for table in poc_events ods_order_poc ods_payment_poc; do
  if doris_sql "SHOW TABLES FROM data_platform_poc LIKE '${table}'" | grep -qx "$table"; then
    echo "  ${table}: OK"
  else
    echo "  ${table}: MISSING" >&2
    missing=1
  fi
done

if [[ "$missing" -ne 0 ]]; then
  echo "ERROR: one or more POC tables are missing" >&2
  exit 1
fi

echo "dev Doris provisioning completed."
