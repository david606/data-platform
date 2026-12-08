#!/bin/bash
set -euo pipefail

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

validate_password INGESTION_DB_PASSWORD "$INGESTION_DB_PASSWORD"
validate_password TASK_CONTROL_DB_PASSWORD "$TASK_CONTROL_DB_PASSWORD"
validate_password WORKER_RUNTIME_DB_PASSWORD "$WORKER_RUNTIME_DB_PASSWORD"
validate_password PLATFORM_MANAGEMENT_DB_PASSWORD "$PLATFORM_MANAGEMENT_DB_PASSWORD"

mysql --protocol=socket -uroot --password="$MYSQL_ROOT_PASSWORD" <<-SQL
CREATE DATABASE IF NOT EXISTS ingestion_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE DATABASE IF NOT EXISTS task_control_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE DATABASE IF NOT EXISTS worker_runtime_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE DATABASE IF NOT EXISTS platform_management_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'ingestion_app'@'%'
  IDENTIFIED BY '${INGESTION_DB_PASSWORD}';

CREATE USER IF NOT EXISTS 'task_control_app'@'%'
  IDENTIFIED BY '${TASK_CONTROL_DB_PASSWORD}';

CREATE USER IF NOT EXISTS 'worker_runtime_app'@'%'
  IDENTIFIED BY '${WORKER_RUNTIME_DB_PASSWORD}';

CREATE USER IF NOT EXISTS 'platform_management_app'@'%'
  IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';

GRANT ALL PRIVILEGES ON ingestion_db.* TO 'ingestion_app'@'%';
GRANT ALL PRIVILEGES ON task_control_db.* TO 'task_control_app'@'%';
GRANT ALL PRIVILEGES ON worker_runtime_db.* TO 'worker_runtime_app'@'%';
GRANT ALL PRIVILEGES ON platform_management_db.* TO 'platform_management_app'@'%';
SQL
