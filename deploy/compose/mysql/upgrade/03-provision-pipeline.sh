#!/bin/bash
set -euo pipefail

# 为已有 MySQL 数据卷增量创建 Pipeline 独立数据库和账号；不触碰其他服务的数据。
validate_password() {
  local name="$1"
  local value="$2"
  if [[ ! "$value" =~ ^[A-Za-z0-9_-]+$ ]]; then
    echo "ERROR: ${name} contains unsupported characters" >&2
    exit 1
  fi
}

: "${MYSQL_ROOT_PASSWORD:?MYSQL_ROOT_PASSWORD is required}"
: "${PIPELINE_DB_PASSWORD:?PIPELINE_DB_PASSWORD is required}"
validate_password PIPELINE_DB_PASSWORD "$PIPELINE_DB_PASSWORD"

mysql --protocol=socket -uroot --password="$MYSQL_ROOT_PASSWORD" <<-SQL
CREATE DATABASE IF NOT EXISTS pipeline_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS pipeline_test_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'pipeline_app'@'%'
  IDENTIFIED BY '${PIPELINE_DB_PASSWORD}';
ALTER USER 'pipeline_app'@'%'
  IDENTIFIED BY '${PIPELINE_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'pipeline_test_app'@'%'
  IDENTIFIED BY '${PIPELINE_DB_PASSWORD}';
ALTER USER 'pipeline_test_app'@'%'
  IDENTIFIED BY '${PIPELINE_DB_PASSWORD}';

GRANT ALL PRIVILEGES ON pipeline_db.* TO 'pipeline_app'@'%';
GRANT ALL PRIVILEGES ON pipeline_test_db.* TO 'pipeline_test_app'@'%';
SQL

echo "Pipeline databases and accounts are provisioned."
