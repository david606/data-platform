#!/bin/bash
set -euo pipefail

# dev 环境 MySQL 初始化脚本
# 用途：在共享 dev MySQL（192.168.1.50:3306）上创建平台服务数据库、应用账号和库级授权。
# 1. 与 deploy/compose/mysql/init/01-create-databases.sh 同源，但走 TCP 而不是本地 socket。
# 2. 只增不删：全部使用 IF NOT EXISTS；不 DROP 数据库、账号或数据。
# 3. 不在此处建表。各服务启动时由 Flyway 迁移。
# 4. 密码通过环境变量注入，并在 SQL 插值前限制字符集。

DEV_MYSQL_HOST="${DEV_MYSQL_HOST:-192.168.1.50}"
DEV_MYSQL_PORT="${DEV_MYSQL_PORT:-3306}"
DEV_MYSQL_ROOT_USER="${DEV_MYSQL_ROOT_USER:-root}"
SECRETS_DIR="${SECRETS_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../compose/secrets" && pwd)}"

validate_password() {
  local name="$1"
  local value="$2"
  if [[ ! "$value" =~ ^[A-Za-z0-9_-]+$ ]]; then
    echo "ERROR: ${name} contains unsupported characters" >&2
    exit 1
  fi
}

require_secret() {
  local name="$1"
  local file="$SECRETS_DIR/$name"
  if [[ ! -s "$file" ]]; then
    echo "ERROR: missing or empty secret file: ${file}" >&2
    exit 1
  fi
  tr -d '\n' < "$file"
}

: "${MYSQL_ROOT_PASSWORD:?MYSQL_ROOT_PASSWORD is required (dev root password)}"

INGESTION_DB_PASSWORD="$(require_secret ingestion_db_password)"
TASK_CONTROL_DB_PASSWORD="$(require_secret task_control_db_password)"
WORKER_RUNTIME_DB_PASSWORD="$(require_secret worker_runtime_db_password)"
PLATFORM_MANAGEMENT_DB_PASSWORD="$(require_secret platform_management_db_password)"
DATA_SERVICE_DB_PASSWORD="$(require_secret data_service_db_password)"
PIPELINE_DB_PASSWORD="$(require_secret pipeline_db_password)"

validate_password INGESTION_DB_PASSWORD "$INGESTION_DB_PASSWORD"
validate_password TASK_CONTROL_DB_PASSWORD "$TASK_CONTROL_DB_PASSWORD"
validate_password WORKER_RUNTIME_DB_PASSWORD "$WORKER_RUNTIME_DB_PASSWORD"
validate_password PLATFORM_MANAGEMENT_DB_PASSWORD "$PLATFORM_MANAGEMENT_DB_PASSWORD"
validate_password DATA_SERVICE_DB_PASSWORD "$DATA_SERVICE_DB_PASSWORD"
validate_password PIPELINE_DB_PASSWORD "$PIPELINE_DB_PASSWORD"

echo "Provisioning dev MySQL at ${DEV_MYSQL_HOST}:${DEV_MYSQL_PORT} ..."

MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql \
  --protocol=TCP \
  -h "$DEV_MYSQL_HOST" \
  -P "$DEV_MYSQL_PORT" \
  -u "$DEV_MYSQL_ROOT_USER" \
  --default-character-set=utf8mb4 <<-SQL
CREATE DATABASE IF NOT EXISTS ingestion_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS ingestion_test_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS task_control_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS task_control_test_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS worker_runtime_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS worker_runtime_test_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS worker_runtime_claim_aware_it_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS platform_management_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS platform_management_test_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS data_service_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS data_service_test_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS pipeline_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS pipeline_test_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'ingestion_app'@'%' IDENTIFIED BY '${INGESTION_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'task_control_app'@'%' IDENTIFIED BY '${TASK_CONTROL_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'worker_runtime_app'@'%' IDENTIFIED BY '${WORKER_RUNTIME_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'platform_management_app'@'%' IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'platform_management_test_app'@'%' IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'data_service_app'@'%' IDENTIFIED BY '${DATA_SERVICE_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'data_service_test_app'@'%' IDENTIFIED BY '${DATA_SERVICE_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'pipeline_app'@'%' IDENTIFIED BY '${PIPELINE_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'pipeline_test_app'@'%' IDENTIFIED BY '${PIPELINE_DB_PASSWORD}';

-- 已存在的账号同步为当前 secrets 中的密码，避免历史密码残留导致连接失败。
ALTER USER 'ingestion_app'@'%' IDENTIFIED BY '${INGESTION_DB_PASSWORD}';
ALTER USER 'task_control_app'@'%' IDENTIFIED BY '${TASK_CONTROL_DB_PASSWORD}';
ALTER USER 'worker_runtime_app'@'%' IDENTIFIED BY '${WORKER_RUNTIME_DB_PASSWORD}';
ALTER USER 'platform_management_app'@'%' IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';
ALTER USER 'platform_management_test_app'@'%' IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';
ALTER USER 'data_service_app'@'%' IDENTIFIED BY '${DATA_SERVICE_DB_PASSWORD}';
ALTER USER 'data_service_test_app'@'%' IDENTIFIED BY '${DATA_SERVICE_DB_PASSWORD}';
ALTER USER 'pipeline_app'@'%' IDENTIFIED BY '${PIPELINE_DB_PASSWORD}';
ALTER USER 'pipeline_test_app'@'%' IDENTIFIED BY '${PIPELINE_DB_PASSWORD}';

GRANT ALL PRIVILEGES ON ingestion_db.* TO 'ingestion_app'@'%';
GRANT ALL PRIVILEGES ON ingestion_test_db.* TO 'ingestion_app'@'%';
GRANT ALL PRIVILEGES ON task_control_db.* TO 'task_control_app'@'%';
GRANT ALL PRIVILEGES ON task_control_test_db.* TO 'task_control_app'@'%';
GRANT ALL PRIVILEGES ON worker_runtime_db.* TO 'worker_runtime_app'@'%';
GRANT ALL PRIVILEGES ON worker_runtime_test_db.* TO 'worker_runtime_app'@'%';
GRANT ALL PRIVILEGES ON worker_runtime_claim_aware_it_db.* TO 'worker_runtime_app'@'%';
GRANT ALL PRIVILEGES ON platform_management_db.* TO 'platform_management_app'@'%';
GRANT ALL PRIVILEGES ON platform_management_test_db.* TO 'platform_management_test_app'@'%';
GRANT ALL PRIVILEGES ON data_service_db.* TO 'data_service_app'@'%';
GRANT ALL PRIVILEGES ON data_service_test_db.* TO 'data_service_test_app'@'%';
GRANT ALL PRIVILEGES ON pipeline_db.* TO 'pipeline_app'@'%';
GRANT ALL PRIVILEGES ON pipeline_test_db.* TO 'pipeline_test_app'@'%';
SQL

echo "Databases and accounts provisioned. Verifying logins ..."

check_login() {
  local label="$1" user="$2" password="$3" database="$4"
  if MYSQL_PWD="$password" mysql --protocol=TCP -h "$DEV_MYSQL_HOST" -P "$DEV_MYSQL_PORT" \
      -u "$user" -D "$database" -N -B -e "SELECT 1" >/dev/null 2>&1; then
    echo "  ${label}: OK (${user}@${database})"
  else
    echo "  ${label}: FAIL (${user}@${database})" >&2
    return 1
  fi
}

check_login ingestion ingestion_app "$INGESTION_DB_PASSWORD" ingestion_db
check_login task-control task_control_app "$TASK_CONTROL_DB_PASSWORD" task_control_db
check_login worker-runtime worker_runtime_app "$WORKER_RUNTIME_DB_PASSWORD" worker_runtime_db
check_login platform-management platform_management_app "$PLATFORM_MANAGEMENT_DB_PASSWORD" platform_management_db
check_login data-service data_service_app "$DATA_SERVICE_DB_PASSWORD" data_service_db
check_login pipeline pipeline_app "$PIPELINE_DB_PASSWORD" pipeline_db

echo "dev MySQL provisioning completed."
