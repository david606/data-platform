#!/usr/bin/env bash
# Developer Edition — shared shell library.
#
# Responsibilities:
#   1. Locate the repo root and the single local config entry (<repo>/.env.local).
#   2. Parse .env.local into an allow-listed set of variables.
#   3. Read/write deploy/compose/secrets/* idempotently.
#   4. Report problems with variable/file names only — never values.
#
# Design notes that are easy to get wrong:
#   - This file is *sourced*, not executed. It must not call `exit`, and it must
#     not enable `set -e` for the caller (that would leak into run/check flows).
#   - Bash 3.2 (the macOS default) is the compatibility floor: no associative
#     arrays, no `mapfile`, no `${var,,}`. Use `tr` for case folding.
#   - macOS also ships zsh as the default login shell, so this file must resolve
#     its own path under zsh too. `BASH_SOURCE` is bash-only; the zsh equivalent
#     is `${(%):-%x}`. See _dp_source_path.
#   - Values are never echoed. Functions return only names, statuses and counts.

# Guard against double-sourcing (two files may both source this library).
if [ "${DP_DEV_ENV_LIB_LOADED:-}" = "1" ]; then
    return 0
fi
DP_DEV_ENV_LIB_LOADED=1

# ---------------------------------------------------------------------------
# Cross-shell self-path resolution
# ---------------------------------------------------------------------------

# Print the path of the file that is currently being sourced.
#
# bash sets BASH_SOURCE. zsh has no BASH_SOURCE, so it falls through to the
# zsh-only `${(%):-%x}` expansion. The expansion is *inside* a conditional so
# bash never has to parse it (bash would otherwise abort on the bad
# substitution before it could choose the other branch).
_dp_source_path() {
    if [ -n "${BASH_VERSION:-}" ]; then
        printf '%s' "${BASH_SOURCE[1]:-${BASH_SOURCE[0]}}"
    elif [ -n "${ZSH_VERSION:-}" ]; then
        printf '%s' "${(%):-%x}"
    else
        # Unknown shell: assume POSIX $0. Better than silently resolving to "".
        printf '%s' "${0}"
    fi
}

# Resolve a path that may be a symlink chain to its physical location.
_dp_resolve_path() {
    local p="$1" link
    while [ -L "$p" ]; do
        link="$(readlink "$p")"
        case "$link" in
            /*) p="$link" ;;
            *)  p="$(dirname "$p")/$link" ;;
        esac
    done
    printf '%s' "$p"
}

# ---------------------------------------------------------------------------
# Canonical paths
# ---------------------------------------------------------------------------

# Resolve the repo root from this file's location: scripts/dev/lib -> ../../..
_dp_dev_env_self="$(_dp_resolve_path "$(_dp_source_path)")"
_dp_dev_env_dir="$(cd "$(dirname "$_dp_dev_env_self")" 2>/dev/null && pwd)" || {
    # Cannot happen for a normally sourced file, but never resolve to "/".
    printf 'FATAL: cannot resolve the directory of %s\n' "$_dp_dev_env_self" >&2
    return 1 2>/dev/null || exit 1
}
DP_REPO_ROOT="$(cd "$_dp_dev_env_dir/../../.." && pwd)"
DP_ENV_FILE="$DP_REPO_ROOT/.env.local"
DP_SECRETS_DIR="$DP_REPO_ROOT/deploy/compose/secrets"

# ---------------------------------------------------------------------------
# Allow-list
#
# Only variables named here are exported from .env.local. Anything else in the
# file is ignored, which keeps a stray line from silently overriding an
# unrelated part of the environment.
#
# Names are grouped by consumer so the template and the checker can share one
# source of truth.
# ---------------------------------------------------------------------------

# Infrastructure (Docker Compose only; never exported to app services).
DP_INFRA_VARS="MYSQL_ROOT_PASSWORD KAFKA_CLUSTER_ID NACOS_AUTH_ENABLE NACOS_NAMESPACE"

# Service metadata shared by the nine host processes.
DP_COMMON_VARS="SPRING_PROFILES_ACTIVE SERVER_PORT NACOS_DISCOVERY_ENABLED NACOS_SERVER_ADDR NACOS_USERNAME NACOS_PASSWORD KAFKA_BOOTSTRAP_SERVERS"

# Per-service database passwords. Order matches the secret file names below.
DP_DB_VARS="MYSQL_ROOT_PASSWORD PLATFORM_MANAGEMENT_DB_PASSWORD INGESTION_DB_PASSWORD PIPELINE_DB_PASSWORD TASK_CONTROL_DB_PASSWORD WORKER_RUNTIME_DB_PASSWORD DATA_SERVICE_DB_PASSWORD"

# Service-to-service and API credentials.
DP_AUTH_VARS="IDENTITY_GATEWAY_TOKEN IDENTITY_API_KEYS_YAML"

# Optional Doris overrides (empty by default; local must not imply a fixed LAN IP).
DP_DORIS_VARS="DORIS_ENABLED DORIS_JDBC_URL DORIS_USERNAME DORIS_PASSWORD DORIS_CONNECTION_TIMEOUT"

# Everything that may be loaded from .env.local.
DP_ALLOWED_VARS="$DP_INFRA_VARS $DP_COMMON_VARS $DP_DB_VARS $DP_AUTH_VARS $DP_DORIS_VARS"

# Variables that must be present and non-empty for host-mode runs.
# MYSQL_ROOT_PASSWORD is required: the MySQL init scripts read it from the
# environment, so an empty value silently breaks database provisioning.
DP_REQUIRED_VARS="MYSQL_ROOT_PASSWORD PLATFORM_MANAGEMENT_DB_PASSWORD INGESTION_DB_PASSWORD PIPELINE_DB_PASSWORD TASK_CONTROL_DB_PASSWORD WORKER_RUNTIME_DB_PASSWORD DATA_SERVICE_DB_PASSWORD IDENTITY_GATEWAY_TOKEN"

# Secret files that must exist and be non-empty for Compose to start.
# nacos_username/nacos_password are intentionally excluded: they are only
# meaningful when NACOS_AUTH_ENABLE=true and are checked conditionally.
DP_REQUIRED_SECRET_FILES="mysql_root_password ingestion_db_password pipeline_db_password task_control_db_password worker_runtime_db_password platform_management_db_password data_service_db_password identity_gateway_token identity_api_keys.yaml nacos-server.env"

# Secret files that are only required when their feature is enabled.
DP_OPTIONAL_SECRET_FILES="nacos_username nacos_password platform.doris.datasource.password"

# ---------------------------------------------------------------------------
# Compose infrastructure boundary
#
# The Developer Edition runs the nine application services on the host with
# JDK 21. Only infrastructure may ever be started as containers, so the allowed
# service set is declared here once and enforced by both compose entry points.
#
# Nacos is infrastructure, not an application service: host services resolve it
# through NACOS_SERVER_ADDR, so it must be startable from this entry point.
# ---------------------------------------------------------------------------
DP_INFRA_SERVICES="mysql kafka kafka-topic-init nacos doris"

# The nine application services. Starting any of these as a container from the
# local entry point is the exact mistake the boundary exists to prevent.
DP_APP_SERVICES="gateway identity platform-management ingestion pipeline scheduler task-control worker-runtime data-service"

# The single supported infrastructure Compose file (fixed set, not overridable).
DP_INFRA_COMPOSE_FILE="$DP_REPO_ROOT/deploy/compose/compose.infrastructure.yaml"

# Named volume that holds the MySQL data directory. Used only for a read-only
# probe: no script in this repository creates, removes or recreates it.
DP_MYSQL_VOLUME="data-platform-mysql-data"

# Maps a password variable name to its Compose secret file name.
dp_secret_file_for_var() {
    case "$1" in
        MYSQL_ROOT_PASSWORD)             echo "mysql_root_password" ;;
        PLATFORM_MANAGEMENT_DB_PASSWORD) echo "platform_management_db_password" ;;
        INGESTION_DB_PASSWORD)           echo "ingestion_db_password" ;;
        PIPELINE_DB_PASSWORD)            echo "pipeline_db_password" ;;
        TASK_CONTROL_DB_PASSWORD)        echo "task_control_db_password" ;;
        WORKER_RUNTIME_DB_PASSWORD)      echo "worker_runtime_db_password" ;;
        DATA_SERVICE_DB_PASSWORD)        echo "data_service_db_password" ;;
        IDENTITY_GATEWAY_TOKEN)          echo "identity_gateway_token" ;;
        *)                               return 1 ;;
    esac
}

# Maps a secret file name back to the variable that should mirror it.
dp_var_for_secret_file() {
    case "$1" in
        mysql_root_password)             echo "MYSQL_ROOT_PASSWORD" ;;
        platform_management_db_password) echo "PLATFORM_MANAGEMENT_DB_PASSWORD" ;;
        ingestion_db_password)           echo "INGESTION_DB_PASSWORD" ;;
        pipeline_db_password)            echo "PIPELINE_DB_PASSWORD" ;;
        task_control_db_password)        echo "TASK_CONTROL_DB_PASSWORD" ;;
        worker_runtime_db_password)      echo "WORKER_RUNTIME_DB_PASSWORD" ;;
        data_service_db_password)        echo "DATA_SERVICE_DB_PASSWORD" ;;
        identity_gateway_token)          echo "IDENTITY_GATEWAY_TOKEN" ;;
        nacos_password)                  echo "NACOS_PASSWORD" ;;
        nacos_username)                  echo "NACOS_USERNAME" ;;
        *)                               return 1 ;;
    esac
}

# Variables whose value must be mirrored 1:1 between .env.local and a secret
# file. IDENTITY_API_KEYS_YAML is deliberately excluded: .env.local holds the
# plaintext "<keyId>.<secret>" while the file holds a SHA-256 hash, so the two
# are never equal and "consistency" has to be proven differently (the hash of
# the plaintext must match). NACOS_PASSWORD is conditional on auth being on.
DP_MIRRORED_VARS="MYSQL_ROOT_PASSWORD PLATFORM_MANAGEMENT_DB_PASSWORD INGESTION_DB_PASSWORD PIPELINE_DB_PASSWORD TASK_CONTROL_DB_PASSWORD WORKER_RUNTIME_DB_PASSWORD DATA_SERVICE_DB_PASSWORD IDENTITY_GATEWAY_TOKEN"

# ---------------------------------------------------------------------------
# Private temp-file handling
#
# The ordering here is the security property, not an implementation detail:
# a file that will hold a credential must be *created* with least privilege and
# verified, before any secret byte is written into it. Writing first and
# chmod-ing afterwards leaves a window where the credential is on disk with
# umask-derived permissions (typically 0644), and a crash inside that window
# leaves it there permanently.
#
# The same rule applies to the rename: every permission operation happens on
# the temp file, so a failure can be recovered by deleting the temp and leaving
# the original file — content and mode — exactly as it was.
# ---------------------------------------------------------------------------

# Create an empty sibling temp file for $1 with mode 0600 and print its path.
# Returns non-zero (and leaves nothing behind) when the mode cannot be proven.
dp_private_temp_for() {
    local target="$1" tmp mode
    tmp="$target.tmp.$$"
    rm -f "$tmp" 2>/dev/null

    # umask 077 in a subshell: the kernel creates the file 0600, so there is no
    # instant where it exists with wider permissions.
    if ! ( umask 077; : > "$tmp" ) 2>/dev/null; then
        rm -f "$tmp" 2>/dev/null
        return 1
    fi

    if ! dp_is_windows; then
        # Verify instead of trusting umask: a directory with a default ACL can
        # still yield a wider mode.
        mode="$(dp_file_mode "$tmp")"
        if [ "$mode" != "600" ]; then
            chmod 600 "$tmp" 2>/dev/null || { rm -f "$tmp" 2>/dev/null; return 1; }
            mode="$(dp_file_mode "$tmp")"
            if [ "$mode" != "600" ]; then
                rm -f "$tmp" 2>/dev/null
                return 1
            fi
        fi
    fi

    printf '%s' "$tmp"
}

# Atomically move a fully written temp file into place, enforcing $3 (default
# 0600) on the temp *before* the rename. On any failure the temp is removed and
# the destination keeps its previous content and mode.
#
# $4 (default 0) allows an empty temp file. Only placeholders that are empty by
# design (the local Doris password file) set it; for a real credential an empty
# temp means the writer failed silently and replacing a working file with it
# would destroy a valid configuration.
dp_commit_private_temp() {
    local tmp="$1" target="$2" mode="${3:-600}" allow_empty="${4:-0}"

    if [ "$allow_empty" -ne 1 ] && [ ! -s "$tmp" ]; then
        rm -f "$tmp" 2>/dev/null
        return 1
    fi

    if ! dp_is_windows; then
        if [ "$(dp_file_mode "$tmp")" != "$mode" ]; then
            chmod "$mode" "$tmp" 2>/dev/null || { rm -f "$tmp" 2>/dev/null; return 1; }
        fi
        if [ "$(dp_file_mode "$tmp")" != "$mode" ]; then
            rm -f "$tmp" 2>/dev/null
            return 1
        fi
    fi

    mv -f "$tmp" "$target" 2>/dev/null || { rm -f "$tmp" 2>/dev/null; return 1; }

    if ! dp_is_windows; then
        # rename(2) preserves the temp's mode, so this is a verification step,
        # not a repair step. Report rather than silently accept an exposure.
        if [ "$(dp_file_mode "$target")" != "$mode" ]; then
            return 1
        fi
    fi
    return 0
}

# ---------------------------------------------------------------------------
# .env.local writing
# ---------------------------------------------------------------------------

# Rewrite a single key in an existing .env.local, leaving every other line
# untouched (comments, ordering and the developer's own additions survive).
#
# The value is handed to awk through the environment, never through -v: POSIX
# awk runs escape processing on -v assignments, so a backslash in a secret
# would be silently rewritten ("\t" became a real tab). ENVIRON values are
# used verbatim. Nothing sensitive appears in the process argument list.
#
# Appends the key if it is absent. Returns non-zero on any write failure so the
# caller can fail closed instead of reporting a half-applied config as success.
#
# Ordering: the temp file is created 0600 *before* the secret is written, and
# all chmod work happens on the temp, so a permission failure leaves the
# original .env.local untouched.
dp_update_env_key() {
    local file="$1" key="$2" value="$3"
    [ -f "$file" ] || return 1

    local tmp
    tmp="$(dp_private_temp_for "$file")" || return 1

    if grep -qE "^[[:space:]]*${key}[[:space:]]*=" "$file" 2>/dev/null; then
        DP_KEY="$key" DP_VALUE="$value" awk '
            BEGIN { k = ENVIRON["DP_KEY"]; v = ENVIRON["DP_VALUE"] }
            $0 ~ "^[[:space:]]*" k "[[:space:]]*=" { print k "=" v; next }
            { print }
        ' "$file" > "$tmp" || { rm -f "$tmp"; return 1; }
    else
        cat "$file" > "$tmp" || { rm -f "$tmp"; return 1; }
        # printf, not echo: a value starting with "-" must not be an option.
        printf '%s=%s\n' "$key" "$value" >> "$tmp" || { rm -f "$tmp"; return 1; }
    fi

    dp_commit_private_temp "$tmp" "$file" 600 || return 1
    return 0
}


# ---------------------------------------------------------------------------
# Output helpers
#
# All messages go to stderr for diagnostics and stdout for machine-readable
# results, so `check` can be piped. Values are never included in either.
# ---------------------------------------------------------------------------

dp_info()  { printf '  %s\n' "$*"; }
dp_ok()    { printf '  [ OK ] %s\n' "$*"; }
dp_warn()  { printf '  [WARN] %s\n' "$*" >&2; }
dp_error() { printf '  [FAIL] %s\n' "$*" >&2; }
dp_head()  { printf '\n%s\n' "$*"; }

# ---------------------------------------------------------------------------
# Small utilities
# ---------------------------------------------------------------------------

dp_is_windows() {
    case "$(uname -s 2>/dev/null)" in
        CYGWIN*|MINGW*|MSYS*|Windows_NT) return 0 ;;
        *) return 1 ;;
    esac
}

dp_trim() {
    # Strip leading/trailing whitespace and a single pair of matching quotes.
    printf '%s' "$1" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' \
        -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'$/\1/"
}

dp_sha256_hex() {
    # Prefer the portable name; fall back to the GNU/coreutils name.
    if command -v shasum >/dev/null 2>&1; then
        printf '%s' "$1" | shasum -a 256 | awk '{print $1}'
    elif command -v sha256sum >/dev/null 2>&1; then
        printf '%s' "$1" | sha256sum | awk '{print $1}'
    else
        return 1
    fi
}

dp_rand_hex() {
    # $1 = number of random bytes; output is 2*$1 hex characters.
    local bytes="${1:-24}"
    if command -v openssl >/dev/null 2>&1; then
        openssl rand -hex "$bytes"
        return 0
    fi
    # Fallback: /dev/urandom is available on macOS, Linux and Git Bash.
    if [ -r /dev/urandom ]; then
        od -An -tx1 -N "$bytes" /dev/urandom | tr -d ' \n'
        return 0
    fi
    return 1
}

# A value is usable only if it is non-empty after trimming. Whitespace-only
# content (a classic half-written secret) must never count as valid.
dp_value_is_valid() {
    local v
    v="$(dp_trim "$1")"
    [ -n "$v" ]
}

# Print the permission bits of a path as octal (e.g. 700, 600).
#
# GNU stat and BSD stat disagree on the flag: GNU uses -c '%a', BSD/macOS uses
# -f '%Lp'. Trying the wrong one first prints an error to stderr and yields an
# empty string, which previously made every Linux permission check look like a
# failure. Try GNU first, then BSD, and only report the value that parsed.
dp_file_mode() {
    local path="$1" mode
    mode="$(stat -c '%a' "$path" 2>/dev/null)"
    if [ -z "$mode" ]; then
        mode="$(stat -f '%Lp' "$path" 2>/dev/null)"
    fi
    printf '%s' "$mode"
}

# ---------------------------------------------------------------------------
# .env.local parsing
# ---------------------------------------------------------------------------

# Parse .env.local into stdout as "NAME<TAB>VALUE" lines for allow-listed names
# only. Duplicate definitions are reported to stderr; the last one wins, which
# matches how Compose --env-file and shell `source` both behave.
#
# Kept separate from export so the checker can inspect without mutating state.
dp_parse_env_file() {
    local file="$1"
    [ -f "$file" ] || return 1

    local line name value seen_list=""
    while IFS= read -r line || [ -n "$line" ]; do
        # Tolerate CRLF: a .env.local written on Windows must still parse.
        line="${line%$'\r'}"
        # Skip blanks and comments.
        case "$line" in
            ''|'#'*) continue ;;
        esac
        # Only accept KEY=VALUE with a valid shell-ish identifier.
        case "$line" in
            *=*) ;;
            *) continue ;;
        esac
        name="$(printf '%s' "${line%%=*}" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//')"
        value="${line#*=}"
        case "$name" in
            ''|*[!A-Za-z0-9_]*) continue ;;
            [0-9]*) continue ;;
        esac
        # Allow-list gate.
        case " $DP_ALLOWED_VARS " in
            *" $name "*) ;;
            *) dp_warn "Ignoring unrecognised key in .env.local: $name"; continue ;;
        esac
        # Duplicate detection (allow-list is small, so a linear scan is fine).
        case " $seen_list " in
            *" $name "*)
                dp_warn "Duplicate definition in .env.local: $name (last value wins)"
                ;;
            *) seen_list="$seen_list $name" ;;
        esac
        printf '%s\t%s\n' "$name" "$(dp_trim "$value")"
    done < "$file"
}

# Print the trimmed value of one key from .env.local (empty when absent).
#
# The parser output is captured before awk sees it. Piping the parser straight
# into an awk that exits early makes the parser die of SIGPIPE, which surfaces
# as exit status 141 — harmless when the result was only assigned, but fatal
# once a caller checks the status (as the credential-adoption path now does).
dp_env_value() {
    local file="$1" key="$2" parsed
    parsed="$(dp_parse_env_file "$file" 2>/dev/null)" || parsed=""
    printf '%s\n' "$parsed" | awk -F'\t' -v k="$key" '$1==k{print $2; exit}'
    return 0
}

# Export allow-listed variables from .env.local into the current shell.
# Returns non-zero when the file is missing so callers can fail clearly.
dp_load_env_file() {
    local file="${1:-$DP_ENV_FILE}"
    if [ ! -f "$file" ]; then
        dp_error "Local config not found: ${file#"$DP_REPO_ROOT"/}"
        dp_info  "Create it from the template: cp .env.local.example .env.local"
        return 1
    fi

    local parsed name value
    parsed="$(dp_parse_env_file "$file")" || return 1

    # `while read` in a pipeline runs in a subshell, which would lose the
    # exports. Feed it from a here-string instead so exports persist.
    while IFS="$(printf '\t')" read -r name value; do
        [ -n "$name" ] || continue
        export "$name=$value"
    done <<EOF
$parsed
EOF
    return 0
}

# ---------------------------------------------------------------------------
# Secret file helpers
# ---------------------------------------------------------------------------

dp_secret_path() { printf '%s/%s' "$DP_SECRETS_DIR" "$1"; }

# A secret file is usable only when it exists and holds non-whitespace content.
dp_secret_file_is_valid() {
    local path
    path="$(dp_secret_path "$1")"
    [ -f "$path" ] || return 1
    dp_value_is_valid "$(cat "$path" 2>/dev/null)"
}

# Atomically write a secret: create a private temp file in the same directory,
# write into it, then rename. A crash mid-write therefore cannot leave a
# truncated "valid-looking" secret behind.
#
# Permissions are established on the temp file *before* the secret content is
# written into it (see dp_private_temp_for), so there is no window in which the
# credential exists on disk with umask-derived permissions.
#
# Every step is checked. A permission failure is fatal here (unlike a best-effort
# chmod) because a secret that lands 0644 is a real exposure, and because the
# caller must not report success when the file is not actually in place.
dp_write_secret_file() {
    local name="$1" content="$2" mode="${3:-600}" allow_empty="${4:-0}"
    local path tmp
    path="$(dp_secret_path "$name")"

    tmp="$(dp_private_temp_for "$path")" || {
        dp_error "Cannot create a private temp file for secret: $name"
        return 1
    }

    if ! printf '%s' "$content" > "$tmp" 2>/dev/null; then
        rm -f "$tmp" 2>/dev/null
        dp_error "Cannot write secret file: $name"
        return 1
    fi

    # Never claim success with a secret readable by other users.
    if ! dp_commit_private_temp "$tmp" "$path" "$mode" "$allow_empty"; then
        dp_error "Cannot set mode $mode on secret file: $name"
        return 1
    fi
    return 0
}

# Restrict the secrets directory to the current user. On Windows filesystems
# POSIX modes are not meaningful, so this is skipped and reported as such
# rather than pretending the restriction applied.
dp_harden_secrets_dir() {
    mkdir -p "$DP_SECRETS_DIR" || return 1
    if dp_is_windows; then
        dp_warn "POSIX permissions unavailable on this filesystem; secrets directory ACL not enforced by this script"
        return 0
    fi
    chmod 700 "$DP_SECRETS_DIR" 2>/dev/null || {
        dp_error "Cannot set mode 700 on ${DP_SECRETS_DIR#"$DP_REPO_ROOT"/}"
        return 1
    }
    return 0
}

# Probe whether the MySQL data volume exists, without touching it.
#
#   absent   the volume does not exist, so there is no account baked in
#   present  a volume exists; it may hold accounts created with older passwords
#   unknown  docker is missing or its daemon is unreachable, so this cannot be
#            answered. Callers must treat "unknown" as "not proven fresh".
#
# Only `volume ls` is used: it is read-only. Nothing here creates, removes or
# recreates a volume.
dp_mysql_volume_state() {
    local listing
    if ! command -v docker >/dev/null 2>&1; then
        printf 'unknown'
        return 0
    fi
    if ! listing="$(docker volume ls --format '{{.Name}}' 2>/dev/null)"; then
        printf 'unknown'
        return 0
    fi
    if printf '%s\n' "$listing" | grep -qx "$DP_MYSQL_VOLUME"; then
        printf 'present'
    else
        printf 'absent'
    fi
}

# Apply least-privilege mode to a secret file, skipping on Windows.
dp_restrict_secret_mode() {
    local name="$1" mode="${2:-600}"
    dp_is_windows && return 0
    chmod "$mode" "$(dp_secret_path "$name")" 2>/dev/null || return 1
    return 0
}

# Compose bind-mounts these files into containers running as UID 10001, and a
# 0600 root-owned file would be unreadable there. Locally the parent directory
# is 0700, so 0444 does not widen host exposure. Kept as an explicit, documented
# trade-off rather than an accident.
#
# Every file that Compose mounts into a service MUST go through this, otherwise
# the container cannot read its own credential.
dp_make_container_readable() {
    local name="$1"
    dp_is_windows && return 0
    chmod 444 "$(dp_secret_path "$name")" 2>/dev/null || return 1
    return 0
}
