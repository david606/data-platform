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
: "${PLATFORM_MANAGEMENT_DB_PASSWORD:?PLATFORM_MANAGEMENT_DB_PASSWORD is required}"
validate_password PLATFORM_MANAGEMENT_DB_PASSWORD "$PLATFORM_MANAGEMENT_DB_PASSWORD"

# Explicitly invoked upgrade for an existing MySQL data volume.
# Does not drop databases, tables, users, or volumes.
mysql --protocol=socket -uroot --password="$MYSQL_ROOT_PASSWORD" <<-SQL
CREATE DATABASE IF NOT EXISTS platform_management_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

CREATE USER IF NOT EXISTS 'platform_management_app'@'%'
  IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';

ALTER USER 'platform_management_app'@'%'
  IDENTIFIED BY '${PLATFORM_MANAGEMENT_DB_PASSWORD}';

GRANT ALL PRIVILEGES ON platform_management_db.* TO 'platform_management_app'@'%';
SQL

echo "Platform Management database and account are provisioned."
