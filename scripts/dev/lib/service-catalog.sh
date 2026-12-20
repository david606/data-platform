#!/usr/bin/env bash
# Developer Edition — nine-service catalog (single source of truth).
#
# Every value here was read from the repository, not guessed:
#   - module path  : <module> entry in the root pom.xml
#   - main class   : the class declaring `public static void main` under src/main/java
#   - port         : `server.port` default in services/<svc>/src/main/resources/application.yml
#   - layer        : dependency order documented in F1-04 §5.3
#
# Bash 3.2 is the compatibility floor (the macOS default). That rules out
# associative arrays, so the table is a flat `|`-separated list parsed with
# `while read`, and field lookup is a `case` per field.
#
# This file is *sourced*, never executed: it must not call `exit`.

# Ordered by startup layer, then by the F1-04 §5.3 sequence inside a layer.
# Changing this order changes `start` ordering, so keep it aligned with F1-04.
#
# Format: name|module|main-class|port|layer
dp_svc_table() {
    cat <<'TABLE'
identity|services/identity|com.mtx.dataplatform.identity.Application|8082|1
scheduler|services/scheduler|com.mtx.dataplatform.scheduler.Application|8086|1
pipeline|services/pipeline|com.mtx.dataplatform.pipeline.Application|8085|2
platform-management|services/platform-management|com.mtx.dataplatform.platformmanagement.Application|8083|2
ingestion|services/ingestion|com.mtx.dataplatform.ingestion.Application|8084|3
task-control|services/task-control|com.mtx.dataplatform.taskcontrol.Application|8087|3
worker-runtime|services/worker-runtime|com.mtx.dataplatform.workerruntime.Application|8088|3
data-service|services/data-service|com.mtx.dataplatform.dataservice.Application|8089|4
gateway|services/gateway|com.mtx.dataplatform.gateway.Application|8081|5
TABLE
}

# Print the service names in startup order.
dp_svc_names() {
    dp_svc_table | while IFS='|' read -r name _rest; do
        printf '%s\n' "$name"
    done
}

# Print one field of one service. Prints nothing and returns 1 for unknown names.
# Field names: module | main | port | layer
dp_svc_field() {
    _dp_want="$1"
    _dp_field="$2"
    dp_svc_table | while IFS='|' read -r name module main port layer; do
        if [ "$name" = "$_dp_want" ]; then
            case "$_dp_field" in
                module) printf '%s\n' "$module" ;;
                main)   printf '%s\n' "$main" ;;
                port)   printf '%s\n' "$port" ;;
                layer)  printf '%s\n' "$layer" ;;
                *)      return 1 ;;
            esac
            return 0
        fi
    done
}

# Exit 0 when the name is one of the nine services.
dp_svc_exists() {
    [ -n "$(dp_svc_field "$1" port)" ]
}

# Print all nine service names as "name port" lines, for iteration by callers
# that need both values without re-parsing the table.
dp_svc_name_port() {
    dp_svc_table | while IFS='|' read -r name _module _main port _layer; do
        printf '%s %s\n' "$name" "$port"
    done
}
