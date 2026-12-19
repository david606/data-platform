#!/bin/bash
set -euo pipefail

# 为已有 MySQL 数据卷增量补建 Identity 数据库和应用账号。
# 本脚本只管理 identity_db / identity_app，不删除或修改其他服务的数据。
validate_password() {
  local name="$1"
  local value="$2"
  if [[ ! "$value" =~ ^[A-Za-z0-9_-]+$ ]]; then
    echo "ERROR: ${name} contains unsupported characters" >&2
    exit 1
  fi
}

: "${MYSQL_ROOT_PASSWORD:?MYSQL_ROOT_PASSWORD is required}"
: "${IDENTITY_DB_PASSWORD:?IDENTITY_DB_PASSWORD is required}"
validate_password IDENTITY_DB_PASSWORD "$IDENTITY_DB_PASSWORD"

# ALTER USER 使脚本在账号已存在时也能与当前 Secret 对齐；重复执行结果一致。
mysql --protocol=socket -uroot --password="$MYSQL_ROOT_PASSWORD" <<-SQL
CREATE DATABASE IF NOT EXISTS identity_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'identity_app'@'%'
  IDENTIFIED BY '${IDENTITY_DB_PASSWORD}';
ALTER USER 'identity_app'@'%'
  IDENTIFIED BY '${IDENTITY_DB_PASSWORD}';

GRANT ALL PRIVILEGES ON identity_db.* TO 'identity_app'@'%';
SQL

echo "Identity database and account are provisioned."
