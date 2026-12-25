#!/bin/bash
set -euo pipefail

# 在已有的 MySQL 数据卷上，为 Data Service 创建其私有数据库与账号。
# 本脚本只做增量、幂等操作，不会修改其他服务的 schema 或数据。
validate_password() {
  local name="$1"
  local value="$2"
  if [[ ! "$value" =~ ^[A-Za-z0-9_-]+$ ]]; then
    echo "ERROR: ${name} contains unsupported characters" >&2
    exit 1
  fi
}

: "${MYSQL_ROOT_PASSWORD:?MYSQL_ROOT_PASSWORD is required}"
: "${DATA_SERVICE_DB_PASSWORD:?DATA_SERVICE_DB_PASSWORD is required}"
validate_password DATA_SERVICE_DB_PASSWORD "$DATA_SERVICE_DB_PASSWORD"

mysql --protocol=socket -uroot --password="$MYSQL_ROOT_PASSWORD" <<-SQL
CREATE DATABASE IF NOT EXISTS data_service_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS data_service_test_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'data_service_app'@'%'
  IDENTIFIED BY '${DATA_SERVICE_DB_PASSWORD}';
ALTER USER 'data_service_app'@'%'
  IDENTIFIED BY '${DATA_SERVICE_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'data_service_test_app'@'%'
  IDENTIFIED BY '${DATA_SERVICE_DB_PASSWORD}';
ALTER USER 'data_service_test_app'@'%'
  IDENTIFIED BY '${DATA_SERVICE_DB_PASSWORD}';

GRANT ALL PRIVILEGES ON data_service_db.* TO 'data_service_app'@'%';
GRANT ALL PRIVILEGES ON data_service_test_db.* TO 'data_service_test_app'@'%';
SQL

echo "Data Service database and account are provisioned."
