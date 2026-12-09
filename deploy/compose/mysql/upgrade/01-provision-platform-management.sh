#!/bin/bash
set -euo pipefail

# Platform Management 数据库账号升级脚本
# 用途：为已有 MySQL 数据卷补建或更新 Platform Management 数据库及应用账号。
# 1. 仅在需要升级既有数据卷时显式执行，不属于容器首次初始化流程。
# 2. 不删除数据库、表、账号或数据卷。
# 3. 密码通过环境变量提供，并在 SQL 插值前限制字符集。


# 校验密码字符集，避免密码插入 SQL 脚本时破坏语句结构。
validate_password() {
  local name="$1"
  local value="$2"

  if [[ ! "$value" =~ ^[A-Za-z0-9_-]+$ ]]; then
    echo "ERROR: ${name} contains unsupported characters" >&2
    exit 1
  fi
}

: "${MYSQL_ROOT_PASSWORD:?MYSQL_ROOT_PASSWORD is required}"
: "${PLATFORM_MANAGEMENT_DB_PASSWORD:?PLATFORM_MANAGEMENT_DB_PASSWORD is required}"
validate_password PLATFORM_MANAGEMENT_DB_PASSWORD "$PLATFORM_MANAGEMENT_DB_PASSWORD"

# 幂等补建数据库与应用账号，同步更新账号密码及数据库级授权。
mysql --protocol=socket -uroot --password="$MYSQL_ROOT_PASSWORD" <<-SQL
CREATE DATABASE IF NOT EXISTS platform_management_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE DATABASE IF NOT EXISTS platform_management_test_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'platform_management_app'@'%'
  IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';

ALTER USER 'platform_management_app'@'%'
  IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';

CREATE USER IF NOT EXISTS 'platform_management_test_app'@'%'
  IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';

ALTER USER 'platform_management_test_app'@'%'
  IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';

GRANT ALL PRIVILEGES ON platform_management_db.* TO 'platform_management_app'@'%';
GRANT ALL PRIVILEGES ON platform_management_test_db.* TO 'platform_management_test_app'@'%';
SQL

echo "Platform Management database and account are provisioned."
