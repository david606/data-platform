#!/bin/bash
set -euo pipefail

# MySQL 首次初始化脚本
# 用途：在全新 MySQL 数据目录初始化时创建平台服务数据库、应用账号和库级授权。
# 1. 该脚本由 MySQL 容器初始化机制执行，不用于升级已有数据卷。
# 2. 密码通过环境变量注入，并在 SQL 插值前限制字符集。
# 3. 数据库和账号使用 IF NOT EXISTS，允许初始化语句安全重入。

validate_password() {
  local name="$1"
  local value="$2"
  if [[ ! "$value" =~ ^[A-Za-z0-9_-]+$ ]]; then
    echo "ERROR: ${name} contains unsupported characters" >&2
    exit 1
  fi
}

: "${MYSQL_ROOT_PASSWORD:?MYSQL_ROOT_PASSWORD is required}"
: "${INGESTION_DB_PASSWORD:?INGESTION_DB_PASSWORD is required}"
: "${TASK_CONTROL_DB_PASSWORD:?TASK_CONTROL_DB_PASSWORD is required}"
: "${WORKER_RUNTIME_DB_PASSWORD:?WORKER_RUNTIME_DB_PASSWORD is required}"
: "${PLATFORM_MANAGEMENT_DB_PASSWORD:?PLATFORM_MANAGEMENT_DB_PASSWORD is required}"
: "${DATA_SERVICE_DB_PASSWORD:?DATA_SERVICE_DB_PASSWORD is required}"
: "${PIPELINE_DB_PASSWORD:?PIPELINE_DB_PASSWORD is required}"
: "${IDENTITY_DB_PASSWORD:?IDENTITY_DB_PASSWORD is required}"

validate_password INGESTION_DB_PASSWORD "$INGESTION_DB_PASSWORD"
validate_password TASK_CONTROL_DB_PASSWORD "$TASK_CONTROL_DB_PASSWORD"
validate_password WORKER_RUNTIME_DB_PASSWORD "$WORKER_RUNTIME_DB_PASSWORD"
validate_password PLATFORM_MANAGEMENT_DB_PASSWORD "$PLATFORM_MANAGEMENT_DB_PASSWORD"
validate_password DATA_SERVICE_DB_PASSWORD "$DATA_SERVICE_DB_PASSWORD"
validate_password PIPELINE_DB_PASSWORD "$PIPELINE_DB_PASSWORD"
validate_password IDENTITY_DB_PASSWORD "$IDENTITY_DB_PASSWORD"

mysql --protocol=socket -uroot --password="$MYSQL_ROOT_PASSWORD" <<-SQL
CREATE DATABASE IF NOT EXISTS ingestion_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS ingestion_test_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS task_control_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS task_control_test_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS worker_runtime_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS worker_runtime_test_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS platform_management_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS platform_management_test_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS data_service_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS data_service_test_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS pipeline_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS pipeline_test_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS identity_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'ingestion_app'@'%' IDENTIFIED BY '${INGESTION_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'task_control_app'@'%' IDENTIFIED BY '${TASK_CONTROL_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'worker_runtime_app'@'%' IDENTIFIED BY '${WORKER_RUNTIME_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'platform_management_app'@'%' IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'platform_management_test_app'@'%' IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'data_service_app'@'%' IDENTIFIED BY '${DATA_SERVICE_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'data_service_test_app'@'%' IDENTIFIED BY '${DATA_SERVICE_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'pipeline_app'@'%' IDENTIFIED BY '${PIPELINE_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'pipeline_test_app'@'%' IDENTIFIED BY '${PIPELINE_DB_PASSWORD}';
CREATE USER IF NOT EXISTS 'identity_app'@'%' IDENTIFIED BY '${IDENTITY_DB_PASSWORD}';

GRANT ALL PRIVILEGES ON ingestion_db.* TO 'ingestion_app'@'%';
GRANT ALL PRIVILEGES ON ingestion_test_db.* TO 'ingestion_app'@'%';
GRANT ALL PRIVILEGES ON task_control_db.* TO 'task_control_app'@'%';
GRANT ALL PRIVILEGES ON task_control_test_db.* TO 'task_control_app'@'%';
GRANT ALL PRIVILEGES ON worker_runtime_db.* TO 'worker_runtime_app'@'%';
GRANT ALL PRIVILEGES ON worker_runtime_test_db.* TO 'worker_runtime_app'@'%';
GRANT ALL PRIVILEGES ON platform_management_db.* TO 'platform_management_app'@'%';
GRANT ALL PRIVILEGES ON platform_management_test_db.* TO 'platform_management_test_app'@'%';
GRANT ALL PRIVILEGES ON data_service_db.* TO 'data_service_app'@'%';
GRANT ALL PRIVILEGES ON data_service_test_db.* TO 'data_service_test_app'@'%';
GRANT ALL PRIVILEGES ON pipeline_db.* TO 'pipeline_app'@'%';
GRANT ALL PRIVILEGES ON pipeline_test_db.* TO 'pipeline_test_app'@'%';
GRANT ALL PRIVILEGES ON identity_db.* TO 'identity_app'@'%';
SQL
