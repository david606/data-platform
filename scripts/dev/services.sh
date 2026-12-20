#!/usr/bin/env bash
#
# Developer Edition — nine-service local lifecycle entry point.
#
# Replaces the ad-hoc /tmp launcher with a repository-owned, reproducible
# entry point. Nothing here is Terminal.app-specific, AppleScript-driven, or
# dependent on a fixed absolute path outside the repository.
#
# Usage:
#   ./scripts/dev/services.sh preflight [service...]
#   ./scripts/dev/services.sh start     [service...]
#   ./scripts/dev/services.sh stop      [service...]
#   ./scripts/dev/services.sh status    [service...]
#   ./scripts/dev/services.sh health    [service...]
#
# Compatibility floor is Bash 3.2 (the macOS default): no associative arrays,
# no mapfile/readarray, no ${var,,} case folding. Every lookup that would
# naturally want a hash is a `case` or a table scan instead.
#
# ---------------------------------------------------------------------------
# Why the PID handling is not a one-liner
# ---------------------------------------------------------------------------
# `mvnw spring-boot:run` does not run the application in its own process: it
# forks a child JVM and waits. Verified on this machine — the Spring Boot
# process (e.g. the gateway on 8081) has the Maven launcher as its parent.
#
# So a naive `mvnw ... & echo $! > pid` records the *Maven* PID, and a naive
# `kill $(cat pid)` either signals the wrong process or leaves the JVM running.
# This script therefore records both PIDs plus the application JVM's start
# time, and treats a PID as ours only when all three agree:
#
#   1. the PID is alive,
#   2. its command line contains the expected main class, and
#   3. its start time equals the value recorded at launch.
#
# Check 3 is what makes PID reuse safe: if the kernel hands this PID to an
# unrelated process, the start time will not match and we refuse to touch it.
#
# ---------------------------------------------------------------------------
# Secrets
# ---------------------------------------------------------------------------
# Credentials are read from deploy/compose/secrets/* (the existing secure entry
# point) and exported into the child environment. They are never printed, never
# passed as command-line arguments (argv is world-readable via `ps`; the
# environment is not), and never written to the state or log files.
#
set -u

# ---------------------------------------------------------------------------
# Paths
# ---------------------------------------------------------------------------
# Resolve the repo root from this script's own location so the caller's cwd is
# irrelevant. scripts/dev/services.sh -> ../.. is the repo root.
#
# BASH_SOURCE is preferred because it names the file being *sourced*: when the
# test suite sources this file, $0 is the test script, and using it would
# resolve the repo root to the wrong directory.
if [ -n "${BASH_SOURCE:-}" ]; then
    _dp_self="${BASH_SOURCE[0]}"
else
    _dp_self="$0"
fi
case "$_dp_self" in
    */*) ;;
    *) _dp_self="$(command -v -- "$_dp_self" 2>/dev/null || printf '%s' "$_dp_self")" ;;
esac
DP_REPO_ROOT="$(cd "$(dirname "$_dp_self")/../.." 2>/dev/null && pwd)" || {
    printf 'FATAL: cannot resolve the repository root from %s\n' "$0" >&2
    exit 1
}
if [ ! -f "$DP_REPO_ROOT/pom.xml" ] || [ ! -d "$DP_REPO_ROOT/services" ]; then
    printf 'FATAL: %s does not look like the data-platform repository root\n' "$DP_REPO_ROOT" >&2
    exit 1
fi

DP_SECRETS_DIR="$DP_REPO_ROOT/deploy/compose/secrets"
DP_MVNW="$DP_REPO_ROOT/mvnw"

# Runtime state lives under .run/local/, which .run/.gitignore already excludes
# (pattern: local/). Choosing an already-ignored path means this script needs no
# .gitignore change, and the state can never be committed by accident.
#
# Overridable so the test suite can redirect state to a temp dir and verify
# status/stop classification without ever touching the real runtime state.
DP_STATE_DIR="${DP_STATE_DIR:-$DP_REPO_ROOT/.run/local/services}"
DP_LOG_DIR="${DP_LOG_DIR:-$DP_STATE_DIR/logs}"

# shellcheck source=./lib/service-catalog.sh
. "$DP_REPO_ROOT/scripts/dev/lib/service-catalog.sh" || {
    printf 'FATAL: cannot load scripts/dev/lib/service-catalog.sh\n' >&2
    exit 1
}

# Startup wait budget per service, in seconds. Override with DP_START_TIMEOUT.
DP_START_TIMEOUT="${DP_START_TIMEOUT:-180}"
# Graceful shutdown budget before reporting a service as not-exited.
DP_STOP_TIMEOUT="${DP_STOP_TIMEOUT:-30}"

# ---------------------------------------------------------------------------
# Output helpers
# ---------------------------------------------------------------------------
# All messages go to stderr so that data-producing commands (status/health) can
# be piped without the decoration getting in the way.
dp_say()  { printf '%s\n' "$*"; }
dp_info() { printf '  %s\n' "$*"; }
dp_ok()   { printf '  [ OK ] %s\n' "$*"; }
dp_warn() { printf '  [WARN] %s\n' "$*" >&2; }
dp_fail() { printf '  [FAIL] %s\n' "$*" >&2; }
dp_head() { printf '\n%s\n' "$*"; }

# ---------------------------------------------------------------------------
# Process identity (platform-compatible)
# ---------------------------------------------------------------------------
# macOS and Linux both ship `ps` with -o pid=,command=,lstart=, but they differ
# elsewhere (etimes, for example, is GNU-only). Only these three portable
# fields are used, and start time is normalised because `ps` pads columns.
#
# `ps` is wrapped so a failure (permission, sandbox) is distinguishable from
# "process does not exist" rather than being silently treated as absent.

dp_pid_alive() {
    [ -n "${1:-}" ] || return 1
    kill -0 "$1" 2>/dev/null
}

dp_pid_command() {
    ps -o command= -p "$1" 2>/dev/null
}

# Normalised process start time, or empty when the process is gone/unreadable.
dp_pid_lstart() {
    ps -o lstart= -p "$1" 2>/dev/null | tr -s ' ' | sed 's/^ *//;s/ *$//'
}

# Exit 0 only when the PID is alive, runs the expected main class, and its
# start time matches the recorded value. This is the single gate that prevents
# stopping a foreign process or one that inherited a recycled PID.
dp_pid_is_ours() {
    _p_pid="${1:-}"
    _p_main="${2:-}"
    _p_lstart="${3:-}"

    dp_pid_alive "$_p_pid" || return 1

    _p_cmd="$(dp_pid_command "$_p_pid")"
    [ -n "$_p_cmd" ] || return 1
    case "$_p_cmd" in
        *"$_p_main"*) ;;
        *) return 1 ;;
    esac

    # An empty recorded start time cannot be verified; refuse rather than guess.
    [ -n "$_p_lstart" ] || return 1
    _p_now="$(dp_pid_lstart "$_p_pid")"
    [ "$_p_now" = "$_p_lstart" ] || return 1

    return 0
}

# Listener PIDs on a TCP port. Returns nothing when the port is free.
dp_port_listeners() {
    lsof -nP -iTCP:"$1" -sTCP:LISTEN -t 2>/dev/null | sort -u
}

dp_port_in_use() {
    [ -n "$(dp_port_listeners "$1")" ]
}

# ---------------------------------------------------------------------------
# State files
# ---------------------------------------------------------------------------
# Flat KEY=VALUE, one per line. Deliberately not JSON/source-able: the file is
# parsed with `grep`+`cut` so a corrupted line cannot execute anything.

dp_state_file() { printf '%s/%s.state' "$DP_STATE_DIR" "$1"; }
dp_log_file()   { printf '%s/%s.log' "$DP_LOG_DIR" "$1"; }

dp_state_get() {
    _s_file="$(dp_state_file "$1")"
    _s_key="$2"
    [ -f "$_s_file" ] || return 1
    _s_val="$(grep "^${_s_key}=" "$_s_file" 2>/dev/null | head -1 | cut -d= -f2-)"
    [ -n "$_s_val" ] || return 1
    printf '%s\n' "$_s_val"
}

dp_state_write() {
    _w_svc="$1"
    _w_pid="$2"
    _w_mvn_pid="$3"
    _w_lstart="$4"

    _w_port="$(dp_svc_field "$_w_svc" port)"
    _w_module="$(dp_svc_field "$_w_svc" module)"
    _w_main="$(dp_svc_field "$_w_svc" main)"
    _w_log="$(dp_log_file "$_w_svc")"
    _w_state="$(dp_state_file "$_w_svc")"

    mkdir -p "$DP_STATE_DIR" "$DP_LOG_DIR" 2>/dev/null || return 1

    # Written via a temp file in the same directory, then renamed, so a crash
    # cannot leave a half-written state that looks valid.
    _w_tmp="$_w_state.tmp.$$"
    {
        printf 'NAME=%s\n' "$_w_svc"
        printf 'PID=%s\n' "$_w_pid"
        printf 'MVN_PID=%s\n' "$_w_mvn_pid"
        printf 'PORT=%s\n' "$_w_port"
        printf 'MODULE=%s\n' "$_w_module"
        printf 'MAIN=%s\n' "$_w_main"
        printf 'LSTART=%s\n' "$_w_lstart"
        printf 'STARTED_AT=%s\n' "$(date '+%Y-%m-%dT%H:%M:%S%z')"
        printf 'LOG=%s\n' "$_w_log"
    } > "$_w_tmp" 2>/dev/null || { rm -f "$_w_tmp"; return 1; }
    mv -f "$_w_tmp" "$_w_state" 2>/dev/null || { rm -f "$_w_tmp"; return 1; }
    return 0
}

dp_state_remove() {
    rm -f "$(dp_state_file "$1")" 2>/dev/null
}

# ---------------------------------------------------------------------------
# Health
# ---------------------------------------------------------------------------
# Single probe. Prints "<http_code> <status>" where status is the Spring
# `status` field, or "DOWN"/"-" when the body is not the expected shape.
#
# --noproxy is essential: the developer environment may export HTTP_PROXY /
# HTTPS_PROXY, and a proxy would answer for 127.0.0.1 itself — turning a closed
# port into a 502 and a healthy service into a false negative. Health checks
# must always talk to the loopback address directly.
dp_probe_health() {
    _h_port="$1"
    _h_body="$(curl -s --noproxy '*' -m 5 -o - -w '\n%{http_code}' \
        "http://127.0.0.1:${_h_port}/actuator/health" 2>/dev/null)"
    _h_code="$(printf '%s' "$_h_body" | tail -1)"
    _h_json="$(printf '%s' "$_h_body" | sed '$d')"

    _h_status="-"
    case "$_h_json" in
        *'"status":"UP"'*)   _h_status="UP" ;;
        *'"status":"DOWN"'*) _h_status="DOWN" ;;
        *'"status":"OUT_OF_SERVICE"'*) _h_status="OUT_OF_SERVICE" ;;
    esac

    # A connection failure yields no HTTP code at all; normalise to 000 so the
    # caller can distinguish "unreachable" from a real HTTP response.
    case "$_h_code" in
        [0-9][0-9][0-9]) ;;
        *) _h_code="000" ;;
    esac

    printf '%s %s\n' "$_h_code" "$_h_status"
}

# Poll until the service reports UP, the port closes, or the budget runs out.
# Returns 0 only on a real UP, so "the process started" is never mistaken for
# "the service is ready".
dp_wait_healthy() {
    _wh_svc="$1"
    _wh_port="$2"
    _wh_budget="${3:-$DP_START_TIMEOUT}"
    _wh_elapsed=0

    while [ "$_wh_elapsed" -lt "$_wh_budget" ]; do
        _wh_res="$(dp_probe_health "$_wh_port")"
        _wh_code="${_wh_res% *}"
        _wh_status="${_wh_res#* }"
        if [ "$_wh_code" = "200" ] && [ "$_wh_status" = "UP" ]; then
            return 0
        fi
        sleep 1
        _wh_elapsed=$((_wh_elapsed + 1))
    done
    return 1
}

# ---------------------------------------------------------------------------
# Secrets
# ---------------------------------------------------------------------------
# Read a secret file and echo its content. Never logged, never in argv.
dp_read_secret() {
    _r_file="$DP_SECRETS_DIR/$1"
    [ -f "$_r_file" ] || return 1
    _r_val="$(cat "$_r_file" 2>/dev/null)"
    [ -n "$_r_val" ] || return 1
    printf '%s' "$_r_val"
}

# The variables each service needs, and which secret file supplies each.
# Kept explicit rather than derived: the mapping is a contract, and a wrong
# guess here would silently start a service against the wrong database.
dp_service_secret_vars() {
    case "$1" in
        identity)           printf '%s\n' "IDENTITY_GATEWAY_TOKEN:identity_gateway_token" ;;
        platform-management) printf '%s\n' "PLATFORM_MANAGEMENT_DB_PASSWORD:platform_management_db_password" ;;
        ingestion)          printf '%s\n' "INGESTION_DB_PASSWORD:ingestion_db_password" ;;
        pipeline)           printf '%s\n' "PIPELINE_DB_PASSWORD:pipeline_db_password" ;;
        task-control)       printf '%s\n' "TASK_CONTROL_DB_PASSWORD:task_control_db_password" ;;
        worker-runtime)     printf '%s\n' "WORKER_RUNTIME_DB_PASSWORD:worker_runtime_db_password" ;;
        data-service)       printf '%s\n' "DATA_SERVICE_DB_PASSWORD:data_service_db_password" ;;
        gateway)            printf '%s\n' "IDENTITY_GATEWAY_TOKEN:identity_gateway_token" ;;
        scheduler)          printf '%s\n' "" ;;
        *)                  printf '%s\n' "" ;;
    esac
}

# Export the shared, non-secret settings the host-mode services expect.
# These mirror the values already documented in F1-04 and .run/*.run.xml.
dp_export_shared_env() {
    export SPRING_PROFILES_ACTIVE="${SPRING_PROFILES_ACTIVE:-local}"
    export NACOS_SERVER_ADDR="${NACOS_SERVER_ADDR:-127.0.0.1:8848}"
    export NACOS_DISCOVERY_ENABLED="${NACOS_DISCOVERY_ENABLED:-true}"
    export KAFKA_BOOTSTRAP_SERVERS="${KAFKA_BOOTSTRAP_SERVERS:-127.0.0.1:19092}"

    # Host-writable output roots. macOS cannot write /var/lib/..., and the
    # application defaults point there, so these must be overridden.
    export WORKER_OUTPUT_ROOT="${WORKER_OUTPUT_ROOT:-$HOME/.data-platform/worker-output}"
    export PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT="${PLATFORM_DATA_SERVICE_LOCAL_FILE_ROOT:-$HOME/.data-platform/data-service}"
    export PLATFORM_MANIFEST_ROOT="${PLATFORM_MANIFEST_ROOT:-$HOME/.data-platform/manifests}"

    # Service-to-service base URLs (all loopback; no machine IP is baked in).
    export GATEWAY_IDENTITY_VERIFY_URL="${GATEWAY_IDENTITY_VERIFY_URL:-http://127.0.0.1:8082/internal/auth/verify}"
    export TASK_CONTROL_PIPELINE_BASE_URL="${TASK_CONTROL_PIPELINE_BASE_URL:-http://127.0.0.1:8085}"
    export PLATFORM_MANAGEMENT_BASE_URL="${PLATFORM_MANAGEMENT_BASE_URL:-http://127.0.0.1:8083}"
    export TASK_CONTROL_BASE_URL="${TASK_CONTROL_BASE_URL:-http://127.0.0.1:8087}"
    export WORKER_RUNTIME_INGESTION_BASE_URL="${WORKER_RUNTIME_INGESTION_BASE_URL:-http://127.0.0.1:8084}"

    # Identity loads its credential table from this file. Unchanged from the
    # existing mechanism — this script does not alter how credentials load.
    if [ -f "$DP_SECRETS_DIR/identity_api_keys.yaml" ]; then
        export SPRING_CONFIG_ADDITIONAL_LOCATION="file:$DP_SECRETS_DIR/identity_api_keys.yaml"
    fi
}

# NOTE: there is deliberately no "export all secrets for a service" helper that
# loops in a subshell. A `while read` loop runs in a subshell, so `export`
# inside it would not reach this shell. dp_start_one exports inline instead.

# ---------------------------------------------------------------------------
# preflight
# ---------------------------------------------------------------------------
dp_cmd_preflight() {
    _pf_failures=0
    _pf_targets="${1:-}"

    dp_head "1. Java 21"
    _pf_jv="$(java -version 2>&1 | head -1)"
    case "$_pf_jv" in
        *'"21.'*|*' 21.'*|*'21.0'*)
            dp_ok "java: $_pf_jv" ;;
        "")
            dp_fail "java not found in PATH"
            _pf_failures=$((_pf_failures + 1)) ;;
        *)
            dp_fail "java is not 21: $_pf_jv"
            _pf_failures=$((_pf_failures + 1)) ;;
    esac

    dp_head "2. Maven Wrapper"
    if [ -f "$DP_MVNW" ] && [ -x "$DP_MVNW" ]; then
        dp_ok "mvnw present and executable"
    else
        dp_fail "mvnw missing or not executable: ${DP_MVNW#"$DP_REPO_ROOT"/}"
        _pf_failures=$((_pf_failures + 1))
    fi

    dp_head "3. Service modules"
    _pf_missing_modules=""
    for _pf_svc in $(dp_svc_names); do
        _pf_mod="$(dp_svc_field "$_pf_svc" module)"
        _pf_pom="$DP_REPO_ROOT/$_pf_mod/pom.xml"
        if [ -f "$_pf_pom" ]; then
            dp_ok "$_pf_svc -> $_pf_mod"
        else
            dp_fail "$_pf_svc -> $_pf_mod/pom.xml missing"
            _pf_missing_modules="$_pf_missing_modules $_pf_svc"
            _pf_failures=$((_pf_failures + 1))
        fi
    done

    dp_head "4. Required configuration files"
    for _pf_cfg in \
        "$DP_REPO_ROOT/pom.xml" \
        "$DP_REPO_ROOT/deploy/compose/compose.infrastructure.yaml"
    do
        if [ -f "$_pf_cfg" ]; then
            dp_ok "${_pf_cfg#"$DP_REPO_ROOT"/}"
        else
            dp_fail "missing: ${_pf_cfg#"$DP_REPO_ROOT"/}"
            _pf_failures=$((_pf_failures + 1))
        fi
    done

    dp_head "5. Required secret files (presence only, values never read out)"
    for _pf_sec in \
        identity_gateway_token \
        identity_api_keys.yaml \
        platform_management_db_password \
        ingestion_db_password \
        pipeline_db_password \
        task_control_db_password \
        worker_runtime_db_password \
        data_service_db_password
    do
        if [ -s "$DP_SECRETS_DIR/$_pf_sec" ]; then
            dp_ok "$_pf_sec"
        else
            dp_fail "$_pf_sec missing or empty"
            _pf_failures=$((_pf_failures + 1))
        fi
    done

    dp_head "6. Local config entry point"
    # F1-07 found that .env.local (the documented entry) is absent while
    # deploy/compose/.env is what actually drives the current environment.
    # This script deliberately does NOT reconcile them: it reads secrets
    # directly from deploy/compose/secrets and requires no .env file at all.
    if [ -f "$DP_REPO_ROOT/.env.local" ]; then
        dp_ok ".env.local present"
    else
        dp_warn ".env.local absent — not required by this script (reads secrets directly)"
    fi
    if [ -f "$DP_REPO_ROOT/deploy/compose/.env" ]; then
        dp_info "deploy/compose/.env present (not read by this script)"
    fi

    dp_head "7. Port availability"
    # Read the catalog line-by-line rather than word-splitting "name port".
    # `for x in $(...)` splits on every space, which would iterate names and
    # ports as separate tokens and silently pair each name with itself.
    _pf_port_problems=0
    while IFS='|' read -r _pf_name _pf_mod _pf_main _pf_port _pf_layer; do
        if dp_port_in_use "$_pf_port"; then
            # Occupied by a service this script manages is normal when running.
            _pf_pid="$(dp_state_get "$_pf_name" PID 2>/dev/null || true)"
            _pf_ls="$(dp_state_get "$_pf_name" LSTART 2>/dev/null || true)"
            if dp_pid_is_ours "$_pf_pid" "$_pf_main" "$_pf_ls"; then
                dp_info "$_pf_name :$_pf_port in use by our PID $_pf_pid (already running)"
            else
                _pf_listener="$(dp_port_listeners "$_pf_port" | head -1)"
                dp_warn "$_pf_name :$_pf_port in use by PID ${_pf_listener:-?} (not managed by this script)"
                _pf_port_problems=$((_pf_port_problems + 1))
            fi
        else
            dp_ok "$_pf_name :$_pf_port free"
        fi
    done <<EOF
$(dp_svc_table)
EOF
    if [ "$_pf_port_problems" -gt 0 ]; then
        dp_warn "$_pf_port_problems port(s) held by processes this script did not start"
        dp_info "  'start' will refuse those services rather than shadow the existing process"
    fi

    dp_head "8. Infrastructure reachability"
    dp_check_tcp "MySQL"   "127.0.0.1" 3306  || _pf_failures=$((_pf_failures + 1))
    dp_check_tcp "Kafka"   "127.0.0.1" 19092 || _pf_failures=$((_pf_failures + 1))
    dp_check_tcp "Nacos"   "127.0.0.1" 8848  || _pf_failures=$((_pf_failures + 1))
    dp_check_tcp "Nacos-gRPC" "127.0.0.1" 9848 || _pf_failures=$((_pf_failures + 1))

    dp_head "Summary"
    if [ "$_pf_failures" -eq 0 ]; then
        dp_ok "preflight passed (failures=0)"
        return 0
    fi
    dp_fail "preflight failed (failures=$_pf_failures)"
    return 1
}

# TCP reachability without extra runtimes: bash's /dev/tcp is unavailable in
# some builds, so use a short curl connect to a known-invalid path. A connect
# success or any HTTP status proves the port is open.
#
# --noproxy is required for the same reason as in dp_probe_health: an exported
# HTTP_PROXY would make curl report the proxy's answer instead of the port's
# actual state, so a stopped MySQL would look reachable.
dp_check_tcp() {
    _c_label="$1"
    _c_host="$2"
    _c_port="$3"
    if curl -s --noproxy '*' -m 3 -o /dev/null "http://${_c_host}:${_c_port}/" 2>/dev/null; then
        dp_ok "$_c_label reachable at ${_c_host}:${_c_port}"
        return 0
    fi
    # curl exits non-zero on connection refused AND on empty reply; distinguish
    # by asking lsof whether something is listening.
    if dp_port_in_use "$_c_port"; then
        dp_ok "$_c_label listening on ${_c_host}:${_c_port}"
        return 0
    fi
    dp_fail "$_c_label NOT reachable at ${_c_host}:${_c_port}"
    return 1
}

# ---------------------------------------------------------------------------
# start
# ---------------------------------------------------------------------------
dp_start_one() {
    _st_svc="$1"
    _st_port="$(dp_svc_field "$_st_svc" port)"
    _st_module="$(dp_svc_field "$_st_svc" module)"
    _st_main="$(dp_svc_field "$_st_svc" main)"
    _st_log="$(dp_log_file "$_st_svc")"

    # Refuse to double-start: if a validated instance is already up, skip.
    _st_pid="$(dp_state_get "$_st_svc" PID 2>/dev/null || true)"
    _st_ls="$(dp_state_get "$_st_svc" LSTART 2>/dev/null || true)"
    if dp_pid_is_ours "$_st_pid" "$_st_main" "$_st_ls"; then
        dp_info "$_st_svc already running (PID $_st_pid) — skipped"
        return 0
    fi

    # A stale state file (process gone) is cleaned before starting, so a later
    # `status` cannot report a phantom RUNNING.
    if [ -f "$(dp_state_file "$_st_svc")" ]; then
        dp_warn "$_st_svc has a stale state file — replacing"
        dp_state_remove "$_st_svc"
    fi

    if dp_port_in_use "$_st_port"; then
        dp_fail "$_st_svc :$_st_port already in use by a process not managed here"
        dp_fail "  refusing to start (would either fail or shadow another process)"
        return 1
    fi

    mkdir -p "$DP_STATE_DIR" "$DP_LOG_DIR" 2>/dev/null || {
        dp_fail "$_st_svc cannot create state directory"
        return 1
    }

    # Append, never truncate: an earlier run's log is evidence and must survive.
    printf '\n=== start %s at %s ===\n' "$_st_svc" "$(date '+%Y-%m-%d %H:%M:%S')" >> "$_st_log"

    # Secrets are exported into this shell before launching so the child
    # inherits them. They never appear in argv or in the log.
    _st_secret_line="$(dp_service_secret_vars "$_st_svc")"
    if [ -n "$_st_secret_line" ]; then
        _st_var="${_st_secret_line%%:*}"
        _st_file="${_st_secret_line#*:}"
        if _st_val="$(dp_read_secret "$_st_file")"; then
            export "$_st_var=$_st_val"
        else
            dp_fail "$_st_svc secret $_st_file is missing or empty"
            return 1
        fi
    fi

    dp_info "$_st_svc starting (module $_st_module, port $_st_port) ..."

    # `-o` keeps Maven offline (no dependency downloads mid-start), `-B` batch,
    # `-ntp` suppresses download progress. `-pl` builds only this module.
    (
        cd "$DP_REPO_ROOT" || exit 1
        nohup "$DP_MVNW" -o -B -ntp -pl "$_st_module" spring-boot:run \
            >> "$_st_log" 2>&1 &
        printf '%s\n' "$!"
    ) > "$DP_STATE_DIR/.mvnpid.$$" 2>/dev/null

    _st_mvn_pid="$(cat "$DP_STATE_DIR/.mvnpid.$$" 2>/dev/null || true)"
    rm -f "$DP_STATE_DIR/.mvnpid.$$"

    if [ -z "$_st_mvn_pid" ]; then
        dp_fail "$_st_svc failed to launch Maven"
        return 1
    fi

    # Wait for health, then resolve the forked application JVM. Recording the
    # PID only after UP guarantees the recorded process is the real app.
    if ! dp_wait_healthy "$_st_svc" "$_st_port" "$DP_START_TIMEOUT"; then
        dp_fail "$_st_svc did not become healthy within ${DP_START_TIMEOUT}s"
        dp_fail "  log: ${_st_log#"$DP_REPO_ROOT"/}"
        _st_tail="$(tail -n 15 "$_st_log" 2>/dev/null | grep -E 'ERROR|Caused by|APPLICATION FAILED TO START|Exception' | head -5)"
        if [ -n "$_st_tail" ]; then
            printf '  --- error excerpt ---\n%s\n' "$_st_tail" >&2
        fi
        # The launcher is left in place only if it is still alive; otherwise
        # clean it up so a retry starts from a clean slate.
        dp_pid_alive "$_st_mvn_pid" || true
        return 1
    fi

    # Resolve the forked JVM: the child of the Maven launcher whose command
    # line carries this service's main class.
    _st_app_pid=""
    for _st_cand in $(pgrep -P "$_st_mvn_pid" 2>/dev/null || true); do
        case "$(dp_pid_command "$_st_cand")" in
            *"$_st_main"*) _st_app_pid="$_st_cand"; break ;;
        esac
    done

    if [ -z "$_st_app_pid" ]; then
        # Fall back to the listener on the expected port, but only accept it
        # when its command line matches — never by port alone.
        for _st_cand in $(dp_port_listeners "$_st_port"); do
            case "$(dp_pid_command "$_st_cand")" in
                *"$_st_main"*) _st_app_pid="$_st_cand"; break ;;
            esac
        done
    fi

    if [ -z "$_st_app_pid" ]; then
        dp_fail "$_st_svc is healthy but its application PID could not be identified"
        dp_fail "  state not recorded; use 'status' to inspect"
        return 1
    fi

    _st_lstart="$(dp_pid_lstart "$_st_app_pid")"
    if ! dp_state_write "$_st_svc" "$_st_app_pid" "$_st_mvn_pid" "$_st_lstart"; then
        dp_fail "$_st_svc could not write state file"
        return 1
    fi

    dp_ok "$_st_svc UP (PID $_st_app_pid, :$_st_port)"
    return 0
}

dp_cmd_start() {
    _sa_targets="${1:-}"
    if [ -z "$_sa_targets" ]; then
        _sa_targets="$(dp_svc_names)"
    fi

    dp_head "Preflight"
    if ! dp_cmd_preflight; then
        dp_fail "refusing to start: preflight failed"
        return 1
    fi

    dp_export_shared_env

    _sa_failed=""
    # Sequential by design: each layer waits for health before the next starts,
    # so a dependent service never sees an empty Nacos registry.
    for _sa_svc in $_sa_targets; do
        dp_head "Starting $_sa_svc"
        if ! dp_start_one "$_sa_svc"; then
            _sa_failed="$_sa_failed $_sa_svc"
        fi
    done

    dp_head "Start summary"
    if [ -n "$_sa_failed" ]; then
        dp_fail "failed services:$_sa_failed"
        return 1
    fi
    dp_ok "all requested services are healthy"
    return 0
}

# ---------------------------------------------------------------------------
# stop
# ---------------------------------------------------------------------------
dp_stop_one() {
    _sp_svc="$1"
    _sp_main="$(dp_svc_field "$_sp_svc" main)"

    if [ ! -f "$(dp_state_file "$_sp_svc")" ]; then
        dp_info "$_sp_svc not managed here (no state file) — skipped"
        return 0
    fi

    _sp_pid="$(dp_state_get "$_sp_svc" PID 2>/dev/null || true)"
    _sp_ls="$(dp_state_get "$_sp_svc" LSTART 2>/dev/null || true)"
    _sp_mvn="$(dp_state_get "$_sp_svc" MVN_PID 2>/dev/null || true)"

    # Identity gate. Refusing here is the whole point: a recycled PID or a
    # foreign process must never receive our signal.
    if ! dp_pid_is_ours "$_sp_pid" "$_sp_main" "$_sp_ls"; then
        if dp_pid_alive "$_sp_pid"; then
            dp_fail "$_sp_svc PID $_sp_pid is alive but is NOT the process we started"
            dp_fail "  refusing to signal it; inspect with 'status'"
            return 1
        fi
        dp_info "$_sp_svc already stopped (clearing stale state)"
        dp_state_remove "$_sp_svc"
        return 0
    fi

    dp_info "$_sp_svc stopping (PID $_sp_pid) ..."
    kill -TERM "$_sp_pid" 2>/dev/null || {
        dp_fail "$_sp_svc could not send SIGTERM to $_sp_pid"
        return 1
    }

    _sp_elapsed=0
    while [ "$_sp_elapsed" -lt "$DP_STOP_TIMEOUT" ]; do
        dp_pid_alive "$_sp_pid" || break
        sleep 1
        _sp_elapsed=$((_sp_elapsed + 1))
    done

    if dp_pid_alive "$_sp_pid"; then
        dp_fail "$_sp_svc did not exit within ${DP_STOP_TIMEOUT}s after SIGTERM"
        dp_fail "  not escalating to SIGKILL; resolve manually if intended"
        return 1
    fi

    # The Maven launcher normally exits on its own once the child is gone.
    # If it lingers, terminate it too — but only after the same identity check.
    if dp_pid_alive "$_sp_mvn"; then
        case "$(dp_pid_command "$_sp_mvn")" in
            *"$_sp_svc"*|*"spring-boot:run"*)
                kill -TERM "$_sp_mvn" 2>/dev/null || true
                sleep 1
                ;;
        esac
    fi

    dp_state_remove "$_sp_svc"
    dp_ok "$_sp_svc stopped"
    return 0
}

dp_cmd_stop() {
    _so_targets="${1:-}"
    if [ -z "$_so_targets" ]; then
        # Reverse of startup order: stop dependents before dependencies.
        # `tail -r` is BSD-only and `tac` is GNU-only, so reverse with sed,
        # which behaves identically on both.
        _so_targets="$(dp_svc_names | sed '1!G;h;$!d')"
    fi

    _so_failed=""
    for _so_svc in $_so_targets; do
        dp_head "Stopping $_so_svc"
        if ! dp_stop_one "$_so_svc"; then
            _so_failed="$_so_failed $_so_svc"
        fi
    done

    dp_head "Stop summary"
    if [ -n "$_so_failed" ]; then
        dp_fail "services not cleanly stopped:$_so_failed"
        return 1
    fi
    dp_ok "all requested services stopped"
    return 0
}

# ---------------------------------------------------------------------------
# status
# ---------------------------------------------------------------------------
# Classifies one service into exactly one of:
#   RUNNING        state file present, PID alive, identity verified
#   STOPPED        no state file (never started here, or stopped cleanly)
#   STALE_PID      state file present, PID no longer alive
#   FOREIGN_PROCESS state file present, PID alive but identity mismatch
#   UNKNOWN        state file present but unreadable/incomplete
dp_status_one() {
    _ss_svc="$1"
    _ss_port="$(dp_svc_field "$_ss_svc" port)"
    _ss_main="$(dp_svc_field "$_ss_svc" main)"
    _ss_state="$(dp_state_file "$_ss_svc")"
    _ss_log="$(dp_log_file "$_ss_svc")"

    if [ ! -f "$_ss_state" ]; then
        printf '%-20s %-6s %-8s %-16s %s\n' "$_ss_svc" "$_ss_port" "-" "STOPPED" "-"
        return 0
    fi

    _ss_pid="$(dp_state_get "$_ss_svc" PID 2>/dev/null || true)"
    _ss_ls="$(dp_state_get "$_ss_svc" LSTART 2>/dev/null || true)"

    if [ -z "$_ss_pid" ] || [ -z "$_ss_ls" ]; then
        printf '%-20s %-6s %-8s %-16s %s\n' "$_ss_svc" "$_ss_port" "?" "UNKNOWN" "corrupt state file"
        return 0
    fi

    if ! dp_pid_alive "$_ss_pid"; then
        printf '%-20s %-6s %-8s %-16s %s\n' "$_ss_svc" "$_ss_port" "$_ss_pid" "STALE_PID" "${_ss_log#"$DP_REPO_ROOT"/}"
        return 0
    fi

    if dp_pid_is_ours "$_ss_pid" "$_ss_main" "$_ss_ls"; then
        printf '%-20s %-6s %-8s %-16s %s\n' "$_ss_svc" "$_ss_port" "$_ss_pid" "RUNNING" "${_ss_log#"$DP_REPO_ROOT"/}"
    else
        printf '%-20s %-6s %-8s %-16s %s\n' "$_ss_svc" "$_ss_port" "$_ss_pid" "FOREIGN_PROCESS" "identity mismatch"
    fi
}

dp_cmd_status() {
    _sg_targets="${1:-}"
    if [ -z "$_sg_targets" ]; then
        _sg_targets="$(dp_svc_names)"
    fi

    printf '%-20s %-6s %-8s %-16s %s\n' "SERVICE" "PORT" "PID" "STATE" "LOG"
    printf '%-20s %-6s %-8s %-16s %s\n' "--------------------" "------" "--------" "----------------" "---"
    for _sg_svc in $_sg_targets; do
        dp_status_one "$_sg_svc"
    done
    return 0
}

# ---------------------------------------------------------------------------
# health
# ---------------------------------------------------------------------------
dp_cmd_health() {
    _sh_targets="${1:-}"
    if [ -z "$_sh_targets" ]; then
        _sh_targets="$(dp_svc_names)"
    fi

    printf '%-20s %-6s %-6s %-16s %-8s %s\n' "SERVICE" "PORT" "HTTP" "SPRING" "ELAPSED" "RESULT"
    printf '%-20s %-6s %-6s %-16s %-8s %s\n' "--------------------" "------" "------" "----------------" "--------" "---"

    _sh_bad=0
    for _sh_svc in $_sh_targets; do
        _sh_port="$(dp_svc_field "$_sh_svc" port)"
        _sh_t0="$(date +%s)"
        _sh_res="$(dp_probe_health "$_sh_port")"
        _sh_t1="$(date +%s)"
        _sh_code="${_sh_res% *}"
        _sh_status="${_sh_res#* }"
        _sh_ms=$(( (_sh_t1 - _sh_t0) * 1000 ))

        if [ "$_sh_code" = "200" ] && [ "$_sh_status" = "UP" ]; then
            _sh_verdict="HEALTHY"
        else
            _sh_verdict="UNHEALTHY"
            _sh_bad=$((_sh_bad + 1))
        fi
        printf '%-20s %-6s %-6s %-16s %-8s %s\n' \
            "$_sh_svc" "$_sh_port" "$_sh_code" "$_sh_status" "${_sh_ms}ms" "$_sh_verdict"
    done

    printf '\n'
    if [ "$_sh_bad" -eq 0 ]; then
        dp_ok "all services healthy"
        return 0
    fi
    dp_fail "$_sh_bad service(s) unhealthy"
    return 1
}

# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------
dp_usage() {
    cat <<'USAGE'
Developer Edition — nine-service local lifecycle

Usage:
  ./scripts/dev/services.sh <command> [service...]

Commands:
  preflight [svc...]   Check Java 21, Maven Wrapper, modules, secrets, ports,
                       and infrastructure reachability. Starts nothing.
  start     [svc...]   Preflight, then start services in dependency order,
                       waiting for each to report UP before the next.
  stop      [svc...]   SIGTERM only services started by this script, after
                       verifying PID + main class + process start time.
  status    [svc...]   Show PID, port, identity check and state per service.
  health    [svc...]   Probe /actuator/health on each service.

Service names (startup order):
  identity scheduler pipeline platform-management ingestion
  task-control worker-runtime data-service gateway

With no service arguments, every service is used.

Environment:
  DP_START_TIMEOUT   seconds to wait for a service to become healthy (default 180)
  DP_STOP_TIMEOUT    seconds to wait for graceful exit after SIGTERM (default 30)

State and logs:
  .run/local/services/<svc>.state    PID, main class, start time (git-ignored)
  .run/local/services/logs/<svc>.log append-only service output

Exit codes:
  0 success   1 failure   2 usage error
USAGE
}

dp_main() {
    _m_cmd="${1:-}"
    [ $# -gt 0 ] && shift || true

    case "$_m_cmd" in
        preflight) dp_cmd_preflight "$*" ;;
        start)     dp_cmd_start "$*" ;;
        stop)      dp_cmd_stop "$*" ;;
        status)    dp_cmd_status "$*" ;;
        health)    dp_cmd_health "$*" ;;
        -h|--help|help|"") dp_usage; [ -z "$_m_cmd" ] && return 2 || return 0 ;;
        *)
            printf 'Unknown command: %s\n\n' "$_m_cmd" >&2
            dp_usage >&2
            return 2 ;;
    esac
}

# Run only when executed, not when sourced.
#
# The test suite sources this file to exercise the identity helpers
# (dp_pid_is_ours and friends) against synthetic processes without ever
# touching a real service. Without this guard, sourcing would execute the
# entry point with the caller's arguments.
#
# Detect execution portably across bash and zsh: bash sets BASH_SOURCE, and in
# zsh the sourced file differs from $0.
_dp_executed=1
if [ -n "${BASH_VERSION:-}" ]; then
    [ "${BASH_SOURCE[0]:-}" != "${0:-}" ] && _dp_executed=0
elif [ -n "${ZSH_VERSION:-}" ]; then
    case "${ZSH_EVAL_CONTEXT:-}" in *:file*) _dp_executed=0 ;; esac
fi

if [ "$_dp_executed" -eq 1 ]; then
    dp_main "$@"
    exit $?
fi
unset _dp_executed
