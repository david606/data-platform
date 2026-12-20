#!/usr/bin/env bash
#
# Generate local Compose secrets and the local config entry (.env.local).
#
# Contract:
#   - Idempotent by default. Existing valid secrets are preserved untouched.
#     Re-running this script must never invalidate a MySQL data volume whose
#     accounts were created with the previous passwords.
#   - Only missing or unusable (empty/whitespace) files are (re)generated.
#   - Regenerating an existing secret requires --force, which warns loudly
#     because it will break authentication against an existing data volume.
#   - No secret value is ever printed.
#
# Usage:
#   ./scripts/dev/secrets-gen.sh [--force] [--repo-root DIR] [--quiet]
#
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=./lib/dev-env.sh
. "$SCRIPT_DIR/lib/dev-env.sh"

FORCE=0
QUIET=0
# Explicit, human-supplied assertion that this is a brand-new environment with
# no pre-existing database. Required whenever freshness cannot be proven by
# probing for the MySQL data volume (see assert_generation_allowed).
FRESH_CONFIRMED=0

usage() {
    cat <<'USAGE'
Usage: secrets-gen.sh [options]

Creates deploy/compose/secrets/* and .env.local if they are missing.
Existing valid secrets are preserved. Nothing is printed that contains a secret.

Options:
  --force           Regenerate every secret, including existing ones.
                    WARNING: an existing MySQL data volume keeps the old
                    passwords, so containers will fail to authenticate after
                    this. Only use on a fresh volume or after dropping it.
  --confirm-fresh-env
                    Assert that no database has ever been provisioned here.
                    Only consulted when neither .env.local nor the secret files
                    hold a usable database password: in that situation a new
                    password is generated only if this environment is provably
                    new (no MySQL data volume) or this flag is given. Without
                    either, the script fails closed instead of silently
                    inventing credentials for an existing volume.
  --repo-root DIR   Operate on DIR instead of the repository this script is in.
                    Intended for isolated tests; never point it at a real env.
  --quiet           Suppress per-file progress lines (errors still print).
  -h, --help        Show this help.
USAGE
}

while [ $# -gt 0 ]; do
    case "$1" in
        --force) FORCE=1 ;;
        --confirm-fresh-env) FRESH_CONFIRMED=1 ;;
        --quiet) QUIET=1 ;;
        --repo-root)
            shift
            [ $# -gt 0 ] || { dp_error "--repo-root requires a directory"; exit 2; }
            DP_REPO_ROOT="$(cd "$1" 2>/dev/null && pwd)" || {
                dp_error "--repo-root is not a directory: $1"; exit 2; }
            DP_ENV_FILE="$DP_REPO_ROOT/.env.local"
            DP_SECRETS_DIR="$DP_REPO_ROOT/deploy/compose/secrets"
            ;;
        -h|--help) usage; exit 0 ;;
        *) dp_error "Unknown option: $1"; usage >&2; exit 2 ;;
    esac
    shift
done

say() { [ "$QUIET" -eq 1 ] || dp_info "$*"; }

# ---------------------------------------------------------------------------
# Preconditions
# ---------------------------------------------------------------------------

if ! command -v openssl >/dev/null 2>&1 && [ ! -r /dev/urandom ]; then
    dp_error "No secure random source available (need openssl or /dev/urandom)"
    exit 1
fi
if ! dp_sha256_hex "probe" >/dev/null 2>&1; then
    dp_error "No SHA-256 tool available (need shasum or sha256sum)"
    exit 1
fi

dp_head "Local secrets"
dp_harden_secrets_dir || exit 1
say "Target: ${DP_SECRETS_DIR#"$DP_REPO_ROOT"/}"

CREATED=0
KEPT=0
REGENERATED=0
ADOPTED=0
# Names of secret files (re)written by this run. .env.local is authoritative for
# values it already holds, *except* for these: a freshly generated secret must
# propagate, otherwise the host and the container disagree.
WROTE_SECRETS=""

# ---------------------------------------------------------------------------
# R3-01: .env.local is the authoritative credential source
#
# A missing secret file does NOT mean the password is unknown. If .env.local
# still holds a usable value, that value is the one an existing MySQL data
# volume was provisioned with, and it must be adopted rather than replaced.
# Generating a fresh password here would silently break a working database.
# ---------------------------------------------------------------------------

# Print the .env.local value backing a secret file name (empty when absent).
env_value_for_secret() {
    local file_name="$1" var
    var="$(dp_var_for_secret_file "$file_name" 2>/dev/null)" || return 1
    [ -f "$DP_ENV_FILE" ] || return 1
    dp_env_value "$DP_ENV_FILE" "$var" 2>/dev/null
}

# Database credentials baked into the MySQL data volume at first initialisation.
# These are the ones whose loss is unrecoverable, so they get the strict gate.
DP_VOLUME_BOUND_SECRETS="mysql_root_password ingestion_db_password pipeline_db_password task_control_db_password worker_runtime_db_password platform_management_db_password data_service_db_password"

# Decide whether generating a password is allowed when neither side has one.
#
# Freshness is only accepted when it can be demonstrated (no MySQL volume) or
# explicitly asserted (--confirm-fresh-env). Anything else fails closed: an
# existing volume whose password nobody remembers must be handled by a human,
# not by inventing a new credential.
assert_generation_allowed() {
    [ "$FORCE" -eq 1 ] && return 0
    [ "$FRESH_CONFIRMED" -eq 1 ] && return 0

    local state
    state="$(dp_mysql_volume_state)"
    case "$state" in
        absent)
            say "  no MySQL data volume found; treating this as a fresh environment"
            return 0
            ;;
        present)
            dp_error "No usable database password in .env.local or deploy/compose/secrets/,"
            dp_error "  but the MySQL data volume '$DP_MYSQL_VOLUME' already exists."
            dp_error "  Its accounts were created with passwords that cannot be recovered here."
            dp_error "  Restore the previous .env.local / secrets, or pass --confirm-fresh-env"
            dp_error "  if the volume holds no data you need. Refusing to invent credentials."
            return 1
            ;;
        *)
            dp_error "No usable database password in .env.local or deploy/compose/secrets/,"
            dp_error "  and the MySQL data volume state could not be determined"
            dp_error "  (docker unavailable or daemon unreachable)."
            dp_error "  Pass --confirm-fresh-env to assert that this is a new environment."
            return 1
            ;;
    esac
}

# Pre-flight gate: fail before writing anything, never halfway through.
#
# Only runs when a password would actually have to be invented, so a normal
# re-run on a complete setup never touches docker.
preflight_volume_bound_credentials() {
    [ "$FORCE" -eq 1 ] && return 0

    local name unprovisioned=""
    for name in $DP_VOLUME_BOUND_SECRETS; do
        dp_secret_file_is_valid "$name" && continue
        if dp_value_is_valid "$(env_value_for_secret "$name")"; then
            continue
        fi
        unprovisioned="$unprovisioned $name"
    done

    [ -n "$unprovisioned" ] || return 0

    dp_head "Fresh environment check"
    say "  no credential available for:$unprovisioned"
    assert_generation_allowed || return 1
    return 0
}

# ---------------------------------------------------------------------------
# Generic secret handling
# ---------------------------------------------------------------------------

# ensure_secret <file-name> <generator-fn> [container-readable]
#
# Resolution order, and why it matters:
#   1. A usable secret file wins (normal idempotent re-run).
#   2. A usable value in .env.local is adopted into the missing file. .env.local
#      is what an existing MySQL data volume was provisioned with, so it is the
#      authoritative record; generating a new password here would break it.
#   3. Only when neither side has a value is one generated, and only after the
#      fresh-environment gate has been satisfied.
# --force skips 1 and 2 and rotates, with a loud warning at the end.
#
# Returns 0 on success; any write or permission failure is fatal to the caller
# so a partially written secret set is never reported as complete.
ensure_secret() {
    local name="$1" generator="$2" container_readable="${3:-0}" volume_bound="${4:-0}"
    local existing existed=0 env_value

    [ -f "$(dp_secret_path "$name")" ] && existed=1

    if [ "$FORCE" -eq 0 ] && dp_secret_file_is_valid "$name"; then
        KEPT=$((KEPT + 1))
        say "  kept     $name"
        # A pre-existing file may carry the wrong mode (e.g. 0644). Fixing it is
        # not optional: the container must be able to read it and the host must
        # not expose it. Failure is fatal.
        if ! dp_restrict_secret_mode "$name" 600; then
            dp_error "Cannot restrict permissions on existing secret: $name"
            return 1
        fi
        if [ "$container_readable" -eq 1 ] && ! dp_make_container_readable "$name"; then
            dp_error "Cannot make secret readable by the container: $name"
            return 1
        fi
        return 0
    fi

    # R3-01: adopt the existing .env.local value before inventing a new one.
    if [ "$FORCE" -eq 0 ]; then
        env_value="$(env_value_for_secret "$name" 2>/dev/null)" || env_value=""
        if dp_value_is_valid "$env_value"; then
            if [ "$existed" -eq 1 ]; then
                dp_warn "Secret file $name is unusable but .env.local holds a value; restoring it"
            else
                say "  restored $name (from .env.local)"
            fi
            dp_write_secret_file "$name" "$env_value" 600 || return 1
            ADOPTED=$((ADOPTED + 1))
            # Not added to WROTE_SECRETS: both sides already agree, and marking
            # it as rewritten would make the mirror step treat it as newer truth.
            if [ "$container_readable" -eq 1 ] && ! dp_make_container_readable "$name"; then
                dp_error "Cannot make secret readable by the container: $name"
                return 1
            fi
            return 0
        fi
    fi

    # Nothing to adopt. Generation is only gated for credentials that a MySQL
    # data volume has already baked in; rotating those silently would break an
    # existing database. Other local-only credentials (Nacos password, gateway
    # token) can be regenerated without that risk.
    if [ "$volume_bound" -eq 1 ]; then
        if ! assert_generation_allowed; then
            dp_error "Refusing to generate a new value for: $name"
            return 1
        fi
    fi

    if [ "$existed" -eq 1 ] && [ "$FORCE" -eq 0 ]; then
        dp_warn "Replacing unusable (empty) secret: $name"
    fi

    existing="$("$generator")" || {
        dp_error "Failed to generate secret: $name"
        return 1
    }
    if ! dp_value_is_valid "$existing"; then
        dp_error "Generator produced an empty value for: $name"
        return 1
    fi
    dp_write_secret_file "$name" "$existing" 600 || return 1
    WROTE_SECRETS="$WROTE_SECRETS $name"

    # Decide the counter from the state *before* the write. Checking for the
    # file afterwards always succeeds, which used to label every --force write
    # as "regenerated" even in an empty directory.
    if [ "$existed" -eq 1 ]; then
        REGENERATED=$((REGENERATED + 1))
    else
        CREATED=$((CREATED + 1))
    fi
    say "  wrote    $name"
    if [ "$container_readable" -eq 1 ] && ! dp_make_container_readable "$name"; then
        dp_error "Cannot make secret readable by the container: $name"
        return 1
    fi
    return 0
}

gen_hex24() { dp_rand_hex 24; }
gen_hex32() { dp_rand_hex 32; }

# ---------------------------------------------------------------------------
# Database + Nacos secrets
#
# mysql_root_password is generated here so the MySQL init script and the
# application containers share one source. They previously diverged because the
# root password only existed in deploy/compose/.env.
# ---------------------------------------------------------------------------

# Fail closed *before* writing anything if a password would have to be invented
# for a database whose state cannot be proven fresh.
preflight_volume_bound_credentials || exit 1

for name in mysql_root_password ingestion_db_password pipeline_db_password \
            task_control_db_password worker_runtime_db_password \
            platform_management_db_password data_service_db_password; do
    ensure_secret "$name" gen_hex24 1 1 || exit 1
done

ensure_secret nacos_password gen_hex24 1 || exit 1

# nacos_username is a fixed identifier, not a secret, but Compose mounts it as a
# file. Empty is valid only while NACOS_AUTH_ENABLE=false.
if [ "$FORCE" -eq 0 ] && dp_secret_file_is_valid "nacos_username"; then
    KEPT=$((KEPT + 1))
    say "  kept     nacos_username"
else
    existed=0
    [ -f "$(dp_secret_path nacos_username)" ] && existed=1
    # Prefer the identifier already recorded in .env.local (same rule as the
    # passwords: the existing configuration is authoritative).
    nacos_user=""
    if [ "$FORCE" -eq 0 ]; then
        nacos_user="$(env_value_for_secret nacos_username 2>/dev/null)" || nacos_user=""
    fi
    [ -n "$nacos_user" ] || nacos_user="local_nacos"
    dp_write_secret_file nacos_username "$nacos_user" 600 || exit 1
    if [ "$existed" -eq 1 ]; then
        REGENERATED=$((REGENERATED + 1))
    else
        CREATED=$((CREATED + 1))
    fi
    say "  wrote    nacos_username"
fi
dp_make_container_readable nacos_username || exit 1

# ---------------------------------------------------------------------------
# Nacos server env
#
# The Nacos 2.5.1 image reads JWT and node-identity keys from environment
# variables supplied via env_file. Regenerating this file invalidates existing
# Nacos logins, so it follows the same idempotency rule.
# ---------------------------------------------------------------------------

if [ "$FORCE" -eq 0 ] && dp_secret_file_is_valid "nacos-server.env"; then
    KEPT=$((KEPT + 1))
    say "  kept     nacos-server.env"
else
    # Capture the pre-write state: checking after the write always finds the
    # file and mislabels every fresh creation as a regeneration.
    existed=0
    [ -f "$(dp_secret_path nacos-server.env)" ] && existed=1
    nacos_token="$(dp_rand_hex 48)" || exit 1
    nacos_identity_value="$(dp_rand_hex 24)" || exit 1
    content="$(printf 'NACOS_AUTH_TOKEN=%s\nNACOS_AUTH_IDENTITY_KEY=%s\nNACOS_AUTH_IDENTITY_VALUE=%s\n' \
        "$nacos_token" "nacosServerIdentity" "$nacos_identity_value")"
    dp_write_secret_file nacos-server.env "$content" 600 || exit 1
    if [ "$existed" -eq 1 ]; then REGENERATED=$((REGENERATED + 1)); else CREATED=$((CREATED + 1)); fi
    say "  wrote    nacos-server.env"
fi
dp_restrict_secret_mode nacos-server.env 600 || {
    dp_error "Cannot restrict permissions on nacos-server.env"
    exit 1
}

# ---------------------------------------------------------------------------
# Service-to-service token (Gateway <-> Identity)
#
# Empty here means every /api/** call returns 503, so it must be generated.
# ---------------------------------------------------------------------------

ensure_secret identity_gateway_token gen_hex24 1 || exit 1

# ---------------------------------------------------------------------------
# Local development API key
#
# Only a local development credential is provisioned. Test fixtures (for example
# s3-test-key) belong to test resources and must not appear in a developer's
# runtime credential store.
#
# The file stores a SHA-256 hash; the plaintext is written to .env.local so the
# developer can call the API. Both are local-only and git-ignored.
# ---------------------------------------------------------------------------

LOCAL_KEY_ID="local-dev-key"
LOCAL_CALLER_ID="local-dev-caller"
API_KEYS_FILE="identity_api_keys.yaml"

api_keys_file_valid() {
    local path
    path="$(dp_secret_path "$API_KEYS_FILE")"
    [ -f "$path" ] || return 1
    # Must contain at least one key-id and a 64-char lowercase hex hash.
    grep -q 'key-id:' "$path" 2>/dev/null || return 1
    grep -Eq 'secret-hash: [0-9a-f]{64}' "$path" 2>/dev/null || return 1
    return 0
}

# The plaintext for <keyId>.<secret> cannot be recovered from the file, which
# only stores a hash. So when the file is kept and .env.local is being written
# from scratch, the API key must be re-issued as a pair: rotate the hash and
# carry the new plaintext through. Otherwise .env.local would get an empty
# IDENTITY_API_KEYS_YAML and every API call would be rejected.
#
# When .env.local already exists and holds a plaintext for this key id, that
# plaintext is authoritative and is re-hashed into the file instead of rotating.
api_key_plaintext_from_env() {
    local value
    value="$(dp_env_value "$DP_ENV_FILE" IDENTITY_API_KEYS_YAML 2>/dev/null)"
    case "$value" in
        "$LOCAL_KEY_ID".*) printf '%s' "${value#"$LOCAL_KEY_ID".}" ;;
        *) return 1 ;;
    esac
}

write_api_keys_file() {
    local secret="$1" hash
    hash="$(dp_sha256_hex "$secret")" || return 1
    [ -n "$hash" ] || return 1
    local content
    content="$(printf 'identity:\n  api-keys:\n    - key-id: %s\n      caller-id: %s\n      secret-hash: %s\n      enabled: true\n      expires-at: 2037-12-31T00:00:00Z\n' \
        "$LOCAL_KEY_ID" "$LOCAL_CALLER_ID" "$hash")"
    dp_write_secret_file "$API_KEYS_FILE" "$content" 600
}

# Reset by default: only a plaintext produced or validated in this run may be
# written to .env.local.
LOCAL_API_KEY_PLAINTEXT=""

if [ "$FORCE" -eq 0 ] && api_keys_file_valid; then
    KEPT=$((KEPT + 1))
    say "  kept     $API_KEYS_FILE"
    dp_restrict_secret_mode "$API_KEYS_FILE" 600 || {
        dp_error "Cannot restrict permissions on $API_KEYS_FILE"
        exit 1
    }
    dp_make_container_readable "$API_KEYS_FILE" || {
        dp_error "Cannot make $API_KEYS_FILE readable by the container"
        exit 1
    }

    # Recover the plaintext only when .env.local exists and still carries it.
    #
    # The file stores a hash, so when .env.local is gone the plaintext is
    # unrecoverable: re-hashing is impossible and carrying nothing would write an
    # empty IDENTITY_API_KEYS_YAML. Re-issue the pair in that case, which keeps
    # host and container agreeing and leaves .env.local usable.
    recovered=""
    if [ -f "$DP_ENV_FILE" ]; then
        recovered="$(api_key_plaintext_from_env)" || recovered=""
    fi

    if [ -n "$recovered" ]; then
        expected="$(dp_sha256_hex "$recovered")"
        actual="$(sed -n 's/.*secret-hash: \([0-9a-f]\{64\}\).*/\1/p' "$(dp_secret_path "$API_KEYS_FILE")" | head -n 1)"
        if [ -n "$expected" ] && [ "$expected" = "$actual" ]; then
            # Verified pair: safe to carry into a rewritten .env.local.
            LOCAL_API_KEY_PLAINTEXT="$LOCAL_KEY_ID.$recovered"
        else
            dp_warn "$LOCAL_KEY_ID in .env.local does not match secrets/$API_KEYS_FILE"
            dp_warn "  Re-hashing the .env.local key so host and container agree."
            if write_api_keys_file "$recovered" \
                && dp_make_container_readable "$API_KEYS_FILE"; then
                WROTE_SECRETS="$WROTE_SECRETS $API_KEYS_FILE"
                LOCAL_API_KEY_PLAINTEXT="$LOCAL_KEY_ID.$recovered"
                say "  updated  $API_KEYS_FILE (re-hashed the .env.local key)"
            else
                dp_error "Cannot update $API_KEYS_FILE"
                exit 1
            fi
        fi
    else
        # No .env.local, so the plaintext behind the stored hash is gone. Issue a
        # new pair rather than leaving the host with an unusable (empty) key.
        api_secret="$(dp_rand_hex 32)" || exit 1
        dp_warn "No plaintext for $LOCAL_KEY_ID is available; re-issuing the API key"
        dp_warn "  Any client still using the previous key must be updated."
        if write_api_keys_file "$api_secret" \
            && dp_make_container_readable "$API_KEYS_FILE"; then
            WROTE_SECRETS="$WROTE_SECRETS $API_KEYS_FILE"
            LOCAL_API_KEY_PLAINTEXT="$LOCAL_KEY_ID.$api_secret"
            say "  updated  $API_KEYS_FILE (re-issued)"
        else
            dp_error "Cannot update $API_KEYS_FILE"
            exit 1
        fi
    fi
else
    # No usable file, or --force. If .env.local holds a plaintext for this key id
    # and we are not forcing, keep that plaintext and only rewrite the hash, so a
    # missing secrets file does not invalidate the credential the developer has.
    api_secret=""
    if [ "$FORCE" -eq 0 ] && [ -f "$DP_ENV_FILE" ]; then
        if recovered="$(api_key_plaintext_from_env)"; then
            api_secret="$recovered"
        fi
    fi

    existed=0
    [ -f "$(dp_secret_path "$API_KEYS_FILE")" ] && existed=1

    if [ -n "$api_secret" ]; then
        write_api_keys_file "$api_secret" || {
            dp_error "Cannot write $API_KEYS_FILE"
            exit 1
        }
        WROTE_SECRETS="$WROTE_SECRETS $API_KEYS_FILE"
        say "  wrote    $API_KEYS_FILE (re-hashed existing .env.local key)"
        LOCAL_API_KEY_PLAINTEXT="$LOCAL_KEY_ID.$api_secret"
    else
        api_secret="$(dp_rand_hex 32)" || exit 1
        write_api_keys_file "$api_secret" || {
            dp_error "Cannot write $API_KEYS_FILE"
            exit 1
        }
        WROTE_SECRETS="$WROTE_SECRETS $API_KEYS_FILE"
        say "  wrote    $API_KEYS_FILE"
        LOCAL_API_KEY_PLAINTEXT="$LOCAL_KEY_ID.$api_secret"
    fi

    if [ "$existed" -eq 1 ]; then
        REGENERATED=$((REGENERATED + 1))
    else
        CREATED=$((CREATED + 1))
    fi

    dp_make_container_readable "$API_KEYS_FILE" || {
        dp_error "Cannot make $API_KEYS_FILE readable by the container"
        exit 1
    }
fi

# ---------------------------------------------------------------------------
# Doris password placeholder
#
# The local Doris root account has no password today. Create the file empty-but-
# present so Compose can mount it; never treat it as a generated secret.
# ---------------------------------------------------------------------------

if [ ! -f "$(dp_secret_path "platform.doris.datasource.password")" ]; then
    # Empty by design, so the empty-content guard is explicitly relaxed here.
    dp_write_secret_file "platform.doris.datasource.password" "" 600 1 || exit 1
    say "  wrote    platform.doris.datasource.password (empty by design: local Doris root has no password)"
fi
# Compose mounts this file into three UID 10001 services when the Doris POC
# override is layered on, so 0600 would make it unreadable inside the container.
dp_make_container_readable "platform.doris.datasource.password" || {
    dp_error "Cannot make platform.doris.datasource.password readable by the container"
    exit 1
}

# ---------------------------------------------------------------------------
# .env.local
#
# Mirrors every generated DB password so the nine host processes and Compose
# read one value. When .env.local already exists its values are authoritative:
# secrets are aligned to it rather than the other way round, so a re-run cannot
# silently change a working setup.
# ---------------------------------------------------------------------------

write_env_local() {
    local target="$1"
    local root_pw ingestion_pw pipeline_pw task_pw worker_pw pm_pw ds_pw gw_token api_key

    root_pw="$(cat "$(dp_secret_path mysql_root_password)")"
    ingestion_pw="$(cat "$(dp_secret_path ingestion_db_password)")"
    pipeline_pw="$(cat "$(dp_secret_path pipeline_db_password)")"
    task_pw="$(cat "$(dp_secret_path task_control_db_password)")"
    worker_pw="$(cat "$(dp_secret_path worker_runtime_db_password)")"
    pm_pw="$(cat "$(dp_secret_path platform_management_db_password)")"
    ds_pw="$(cat "$(dp_secret_path data_service_db_password)")"
    gw_token="$(cat "$(dp_secret_path identity_gateway_token)")"

    if [ -n "$LOCAL_API_KEY_PLAINTEXT" ]; then
        api_key="$LOCAL_API_KEY_PLAINTEXT"
    else
        api_key="${IDENTITY_API_KEYS_YAML:-}"
    fi

    # A credential must never be able to break the line-oriented file format. A
    # newline in a value would silently inject extra keys into .env.local, so
    # reject it instead of writing a config that says something else than it
    # appears to.
    case "$api_key" in
        *"
"*)
            dp_error "IDENTITY_API_KEYS_YAML contains a newline; refusing to write .env.local"
            return 1
            ;;
    esac

    local tmp
    # The temp file is created 0600 before any credential is written into it,
    # and the final mode is enforced on the temp before the rename. A failure at
    # any point leaves the previous .env.local intact, mode included.
    tmp="$(dp_private_temp_for "$target")" || {
        dp_error "Cannot create a private temp file for ${target#"$DP_REPO_ROOT"/}"
        return 1
    }

    cat > "$tmp" <<EOF
# Developer Edition — single local config entry.
#
# Generated by scripts/dev/secrets-gen.sh. Git-ignored; never commit this file.
# Every value below is local-only. Regenerating requires --force, which will
# break authentication against an existing MySQL data volume.
#
# Load it in a shell:        source scripts/dev/env.sh
# Check it:                  ./scripts/dev/config-check.sh
# Use with Compose:          docker compose --env-file .env.local ...

# --- Infrastructure (Compose only) ---
MYSQL_ROOT_PASSWORD=$root_pw
KAFKA_CLUSTER_ID=abcdefghijklmnopqrstuv
NACOS_AUTH_ENABLE=false
NACOS_NAMESPACE=

# --- Shared service settings (host mode) ---
SPRING_PROFILES_ACTIVE=local
NACOS_DISCOVERY_ENABLED=true
NACOS_SERVER_ADDR=127.0.0.1:8848
KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:19092
NACOS_USERNAME=
NACOS_PASSWORD=

# --- Per-service database passwords ---
PLATFORM_MANAGEMENT_DB_PASSWORD=$pm_pw
INGESTION_DB_PASSWORD=$ingestion_pw
PIPELINE_DB_PASSWORD=$pipeline_pw
TASK_CONTROL_DB_PASSWORD=$task_pw
WORKER_RUNTIME_DB_PASSWORD=$worker_pw
DATA_SERVICE_DB_PASSWORD=$ds_pw

# --- Service-to-service and API credentials ---
IDENTITY_GATEWAY_TOKEN=$gw_token
IDENTITY_API_KEYS_YAML=$api_key

# --- Doris (optional; local must not imply a fixed LAN address) ---
DORIS_ENABLED=false
DORIS_JDBC_URL=
DORIS_USERNAME=
DORIS_PASSWORD=
DORIS_CONNECTION_TIMEOUT=5000
EOF

    # Permission enforcement happens on the temp file, before the rename, so
    # .env.local is never briefly replaced by a wider-mode file.
    if ! dp_commit_private_temp "$tmp" "$target" 600; then
        dp_error "Cannot write ${target#"$DP_REPO_ROOT"/} with mode 600"
        return 1
    fi
    return 0
}

dp_head "Local config entry"

# Any failure to make .env.local agree with the secrets is fatal. Reporting
# success while the host and the containers hold different passwords is exactly
# the failure mode this script exists to prevent.
ENV_SYNC_FAILED=0

if [ -f "$DP_ENV_FILE" ] && [ "$FORCE" -eq 0 ]; then
    say "  kept     .env.local (existing file is authoritative)"

    # The API key is the one credential whose two sides are not equal by
    # construction (.env.local holds plaintext, the file holds a hash), so it is
    # reconciled by hash rather than by value.
    env_api_key="$(dp_env_value "$DP_ENV_FILE" IDENTITY_API_KEYS_YAML 2>/dev/null)"
    if [ -z "$env_api_key" ]; then
        if [ -n "$LOCAL_API_KEY_PLAINTEXT" ]; then
            if dp_update_env_key "$DP_ENV_FILE" IDENTITY_API_KEYS_YAML "$LOCAL_API_KEY_PLAINTEXT"; then
                say "  updated  .env.local (IDENTITY_API_KEYS_YAML)"
            else
                dp_error "Cannot update IDENTITY_API_KEYS_YAML in .env.local"
                ENV_SYNC_FAILED=1
            fi
        else
            dp_error "IDENTITY_API_KEYS_YAML is empty in .env.local but secrets/$API_KEYS_FILE has a key"
            dp_error "  The plaintext cannot be recovered from the hash; delete .env.local and re-run, or pass --force to re-issue the key."
            ENV_SYNC_FAILED=1
        fi
    elif [ -n "$LOCAL_API_KEY_PLAINTEXT" ] && [ "$env_api_key" != "$LOCAL_API_KEY_PLAINTEXT" ]; then
        if dp_update_env_key "$DP_ENV_FILE" IDENTITY_API_KEYS_YAML "$LOCAL_API_KEY_PLAINTEXT"; then
            say "  updated  .env.local (IDENTITY_API_KEYS_YAML <- secrets/$API_KEYS_FILE)"
        else
            dp_error "Cannot update IDENTITY_API_KEYS_YAML in .env.local"
            ENV_SYNC_FAILED=1
        fi
    fi

    # A secret may have just been regenerated (missing or empty file). The
    # variable in .env.local must follow it, otherwise host processes and
    # containers would authenticate with different passwords.
    #
    # The list is split explicitly: zsh does not word-split unquoted expansions.
    for var in $(printf '%s\n' "$DP_MIRRORED_VARS" | tr ' ' '\n'); do
        [ -n "$var" ] || continue
        file_name="$(dp_secret_file_for_var "$var" 2>/dev/null)" || continue
        [ -f "$(dp_secret_path "$file_name")" ] || continue
        env_val="$(dp_env_value "$DP_ENV_FILE" "$var" 2>/dev/null)"
        file_val="$(cat "$(dp_secret_path "$file_name")" 2>/dev/null)"

        # Was this secret (re)written by the current run?
        rewritten=0
        case " $WROTE_SECRETS " in
            *" $file_name "*) rewritten=1 ;;
        esac

        if [ "$rewritten" -eq 1 ]; then
            # The file is the newer truth: it was just generated because it was
            # missing or empty, so a stale value in .env.local must follow it.
            if [ "$env_val" != "$file_val" ]; then
                if dp_update_env_key "$DP_ENV_FILE" "$var" "$file_val"; then
                    say "  updated  .env.local ($var <- secrets/$file_name)"
                else
                    dp_error "Cannot update $var in .env.local"
                    ENV_SYNC_FAILED=1
                fi
            fi
        elif [ -z "$env_val" ]; then
            # Present in the secrets dir but absent from .env.local: adopt it.
            if dp_update_env_key "$DP_ENV_FILE" "$var" "$file_val"; then
                say "  updated  .env.local ($var <- secrets/$file_name)"
            else
                dp_error "Cannot update $var in .env.local"
                ENV_SYNC_FAILED=1
            fi
        elif [ "$env_val" != "$file_val" ]; then
            # Both sides are non-empty and neither was just generated. Failing
            # closed is the only safe answer: guessing could break a data volume
            # whose accounts were created with one of the two values.
            dp_error "Drift: $var in .env.local differs from secrets/$file_name"
            dp_error "  Refusing to choose. Align them by hand, or run --force to rotate both"
            dp_error "  (which invalidates the existing MySQL data volume)."
            ENV_SYNC_FAILED=1
        fi
    done
else
    write_env_local "$DP_ENV_FILE" || exit 1
    say "  wrote    .env.local"
fi

# Nacos credentials live in the same .env.local file, but only matter once auth
# is on. Mirror them when the files are non-empty so a regenerated Nacos
# password cannot silently disagree with the host configuration.
nacos_auth="$(dp_env_value "$DP_ENV_FILE" NACOS_AUTH_ENABLE 2>/dev/null | tr 'A-Z' 'a-z')"
if [ "$nacos_auth" = "true" ]; then
    for pair in "NACOS_USERNAME:nacos_username" "NACOS_PASSWORD:nacos_password"; do
        var="${pair%%:*}"
        file_name="${pair##*:}"
        if ! dp_secret_file_is_valid "$file_name"; then
            dp_error "NACOS_AUTH_ENABLE=true but secrets/$file_name is empty"
            ENV_SYNC_FAILED=1
            continue
        fi
        env_val="$(dp_env_value "$DP_ENV_FILE" "$var" 2>/dev/null)"
        file_val="$(cat "$(dp_secret_path "$file_name")" 2>/dev/null)"
        if [ "$env_val" != "$file_val" ]; then
            if dp_update_env_key "$DP_ENV_FILE" "$var" "$file_val"; then
                say "  updated  .env.local ($var <- secrets/$file_name)"
            else
                dp_error "Cannot update $var in .env.local"
                ENV_SYNC_FAILED=1
            fi
        fi
    done
fi

if [ "$ENV_SYNC_FAILED" -ne 0 ]; then
    dp_error ".env.local could not be brought into agreement with deploy/compose/secrets/"
    dp_error "Host processes and containers would authenticate with different credentials."
    exit 1
fi

# ---------------------------------------------------------------------------
# Summary (counts only — never values)
# ---------------------------------------------------------------------------

dp_head "Summary"
dp_info "created=$CREATED kept=$KEPT regenerated=$REGENERATED adopted=$ADOPTED"

if [ "$FORCE" -eq 1 ] && [ "$REGENERATED" -gt 0 ]; then
    dp_warn "Secrets were regenerated. An existing MySQL data volume still holds the"
    dp_warn "old passwords and will reject these credentials. Recreate the volume"
    dp_warn "before starting containers, or restore the previous secrets."
fi

# Final guard: refuse to report success if any required file is still unusable.
missing=0
for name in $(printf '%s\n' "$DP_REQUIRED_SECRET_FILES" | tr ' ' '\n'); do
    [ -n "$name" ] || continue
    if ! dp_secret_file_is_valid "$name"; then
        dp_error "Required secret is missing or empty after generation: $name"
        missing=$((missing + 1))
    fi
done
if [ "$missing" -gt 0 ]; then
    dp_error "Generation incomplete ($missing required file(s) unusable)"
    exit 1
fi

# Content is not enough: a secret the container cannot read is just as broken as
# a missing one, and a world-readable one is an exposure. Verify the modes we
# just claimed to apply rather than trusting chmod's exit status alone.
if ! dp_is_windows; then
    bad_mode=0
    for name in $(printf '%s\n' "$DP_REQUIRED_SECRET_FILES" | tr ' ' '\n'); do
        [ -n "$name" ] || continue
        case "$name" in
            nacos-server.env) expected="600" ;;
            *)                expected="444" ;;
        esac
        mode="$(dp_file_mode "$(dp_secret_path "$name")")"
        if [ "$mode" != "$expected" ]; then
            dp_error "secrets/$name mode is $mode, expected $expected"
            bad_mode=$((bad_mode + 1))
        fi
    done
    dir_mode="$(dp_file_mode "$DP_SECRETS_DIR")"
    if [ "$dir_mode" != "700" ]; then
        dp_error "secrets directory mode is $dir_mode, expected 700"
        bad_mode=$((bad_mode + 1))
    fi
    env_mode="$(dp_file_mode "$DP_ENV_FILE")"
    if [ "$env_mode" != "600" ]; then
        dp_error ".env.local mode is $env_mode, expected 600"
        bad_mode=$((bad_mode + 1))
    fi
    if [ "$bad_mode" -gt 0 ]; then
        dp_error "Permissions were not applied correctly ($bad_mode problem(s))"
        exit 1
    fi
fi

dp_ok "All required local secrets are present and non-empty"
dp_info "Next: ./scripts/dev/config-check.sh"
exit 0
