#!/usr/bin/env bash
#
# Validate the Developer Edition local configuration.
#
# Checks (each reported independently, no short-circuit):
#   1. .env.local exists and is git-ignored.
#   2. Every required variable is present and non-empty.
#   3. Every required secret file exists and is non-empty.
#   4. No duplicate keys and no conflicting aliases in .env.local.
#   5. DB password variables match their Compose secret files.
#   6. Secret file permissions (skipped on Windows, reported as unverified).
#
# Never prints a value. Reports variable and file names only.
#
# Exit codes: 0 all checks pass, 1 at least one failure, 2 usage error.
#
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=./lib/dev-env.sh
. "$SCRIPT_DIR/lib/dev-env.sh"

STRICT=0
while [ $# -gt 0 ]; do
    case "$1" in
        --strict) STRICT=1 ;;
        --repo-root)
            shift
            [ $# -gt 0 ] || { dp_error "--repo-root requires a directory"; exit 2; }
            DP_REPO_ROOT="$(cd "$1" 2>/dev/null && pwd)" || {
                dp_error "--repo-root is not a directory: $1"; exit 2; }
            DP_ENV_FILE="$DP_REPO_ROOT/.env.local"
            DP_SECRETS_DIR="$DP_REPO_ROOT/deploy/compose/secrets"
            ;;
        -h|--help)
            cat <<'USAGE'
Usage: config-check.sh [--strict] [--repo-root DIR]

Validates .env.local and deploy/compose/secrets against the Developer Edition
requirements. Prints variable and file names only, never values.

  --strict      Treat warnings (permission drift, drift between .env.local and
                secret files) as failures.
  --repo-root   Check DIR instead of the repository this script is in.
USAGE
            exit 0 ;;
        *) dp_error "Unknown option: $1"; exit 2 ;;
    esac
    shift
done

FAILURES=0
WARNINGS=0

fail() { dp_error "$*"; FAILURES=$((FAILURES + 1)); }
warn() { dp_warn "$*"; WARNINGS=$((WARNINGS + 1)); }

# ---------------------------------------------------------------------------
# 1. .env.local presence
# ---------------------------------------------------------------------------

dp_head "1. Local config entry"

if [ -f "$DP_ENV_FILE" ]; then
    dp_ok ".env.local exists"
else
    fail ".env.local is missing (cp .env.local.example .env.local)"
fi

# ---------------------------------------------------------------------------
# 2. Git ignore coverage
#
# Uses `git check-ignore` so the answer reflects the real rules rather than a
# guess. Skipped outside a git work tree.
# ---------------------------------------------------------------------------

dp_head "2. Git ignore coverage"

if git -C "$DP_REPO_ROOT" rev-parse --git-dir >/dev/null 2>&1; then
    if git -C "$DP_REPO_ROOT" check-ignore -q "$DP_ENV_FILE" 2>/dev/null; then
        dp_ok ".env.local is git-ignored"
    else
        fail ".env.local is NOT git-ignored; a real secret file could be committed"
    fi
    if git -C "$DP_REPO_ROOT" check-ignore -q "$DP_SECRETS_DIR" 2>/dev/null; then
        dp_ok "deploy/compose/secrets/ is git-ignored"
    else
        fail "deploy/compose/secrets/ is NOT git-ignored"
    fi
    # The template must remain trackable or new developers get no starting point.
    template="$DP_REPO_ROOT/.env.local.example"
    if [ -f "$template" ]; then
        if git -C "$DP_REPO_ROOT" check-ignore -q "$template" 2>/dev/null; then
            fail ".env.local.example is git-ignored; the template cannot be shared"
        else
            dp_ok ".env.local.example is trackable"
        fi
    fi
else
    warn "Not a git work tree; ignore rules not verified"
fi

# ---------------------------------------------------------------------------
# 3. Required variables
# ---------------------------------------------------------------------------

dp_head "3. Required variables in .env.local"

if [ -f "$DP_ENV_FILE" ]; then
    parsed="$(dp_parse_env_file "$DP_ENV_FILE" 2>/dev/null)"

    # Duplicate keys are reported by the parser as warnings; re-scan here so a
    # duplicate becomes a hard failure under --strict.
    dupes="$(sed -n 's/^[[:space:]]*\([A-Za-z_][A-Za-z0-9_]*\)[[:space:]]*=.*/\1/p' "$DP_ENV_FILE" \
        | sort | uniq -d)"
    if [ -n "$dupes" ]; then
        for d in $dupes; do
            fail "Duplicate key in .env.local: $d"
        done
    else
        dp_ok "No duplicate keys"
    fi

    for var in $(printf '%s\n' "$DP_REQUIRED_VARS" | tr ' ' '\n'); do
        [ -n "$var" ] || continue
        value="$(printf '%s\n' "$parsed" | awk -F'\t' -v k="$var" '$1==k{print $2; exit}')"
        if dp_value_is_valid "$value"; then
            dp_ok "$var is set"
        else
            fail "$var is missing or empty (set it in .env.local)"
        fi
    done

    # The legacy pipeline alias must not coexist: two names for one credential is
    # exactly the ambiguity F1-02B1 removes.
    #
    # Read the raw file rather than the parsed map: the alias is deliberately
    # absent from the allow-list (so it is never exported), which means the
    # parser drops it before a map lookup could see it.
    legacy="$(sed -n 's/^[[:space:]]*SPRING_DATASOURCE_PASSWORD[[:space:]]*=[[:space:]]*//p' "$DP_ENV_FILE" | tail -n 1)"
    if dp_value_is_valid "$legacy"; then
        fail "SPRING_DATASOURCE_PASSWORD is set; use PIPELINE_DB_PASSWORD only (see F1-02B1)"
    fi
else
    fail "Cannot check variables: .env.local missing"
fi

# ---------------------------------------------------------------------------
# 4. Required secret files
# ---------------------------------------------------------------------------

dp_head "4. Secret files"

for name in $(printf '%s\n' "$DP_REQUIRED_SECRET_FILES" | tr ' ' '\n'); do
    [ -n "$name" ] || continue
    if dp_secret_file_is_valid "$name"; then
        dp_ok "secrets/$name is present and non-empty"
    else
        fail "secrets/$name is missing or empty (run scripts/dev/secrets-gen.sh)"
    fi
done

# nacos_username/nacos_password are only meaningful with auth enabled.
nacos_auth="$(printf '%s\n' "${parsed:-}" | awk -F'\t' '$1=="NACOS_AUTH_ENABLE"{print $2; exit}')"
if [ "$(printf '%s' "$nacos_auth" | tr 'A-Z' 'a-z')" = "true" ]; then
    for name in nacos_username nacos_password; do
        if dp_secret_file_is_valid "$name"; then
            dp_ok "secrets/$name is present (Nacos auth enabled)"
        else
            fail "secrets/$name is empty but NACOS_AUTH_ENABLE=true"
        fi
    done
fi

# ---------------------------------------------------------------------------
# 5. Consistency between .env.local and secret files
#
# The nine host processes read .env.local; containers read the secret files.
# A mismatch means the same service authenticates differently depending on how
# it was started, which is the failure mode this check exists to prevent.
#
# A mismatch is a hard failure, not a warning: there is no way to tell from the
# files alone which value an existing MySQL data volume expects, so the safe
# answer is to refuse rather than to pick one.
# ---------------------------------------------------------------------------

dp_head "5. .env.local vs secrets consistency"

if [ -f "$DP_ENV_FILE" ]; then
    drift=0
    checked=0
    for var in $(printf '%s\n' "$DP_MIRRORED_VARS" | tr ' ' '\n'); do
        [ -n "$var" ] || continue
        file_name="$(dp_secret_file_for_var "$var" 2>/dev/null)" || continue
        [ -f "$(dp_secret_path "$file_name")" ] || continue
        env_val="$(printf '%s\n' "$parsed" | awk -F'\t' -v k="$var" '$1==k{print $2; exit}')"
        file_val="$(cat "$(dp_secret_path "$file_name")" 2>/dev/null)"
        checked=$((checked + 1))
        if ! dp_value_is_valid "$env_val"; then
            continue   # already reported as a missing variable
        fi
        if [ "$env_val" != "$file_val" ]; then
            fail "$var differs from secrets/$file_name (host and container would use different credentials)"
            drift=$((drift + 1))
        fi
    done
    if [ "$drift" -eq 0 ] && [ "$checked" -gt 0 ]; then
        dp_ok "$checked credential(s) match their secret files"
    fi

    # The API key is the one pair that is not equal by construction: .env.local
    # holds "<keyId>.<secret>" and the file holds its SHA-256. Prove it by hash.
    api_key_plain="$(printf '%s\n' "$parsed" | awk -F'\t' '$1=="IDENTITY_API_KEYS_YAML"{print $2; exit}')"
    api_keys_file="$(dp_secret_path identity_api_keys.yaml)"
    if [ -f "$api_keys_file" ]; then
        if dp_value_is_valid "$api_key_plain"; then
            case "$api_key_plain" in
                *.*) ;;
                *) fail "IDENTITY_API_KEYS_YAML must be <keyId>.<secret>"; api_key_plain="" ;;
            esac
        fi
        if dp_value_is_valid "$api_key_plain"; then
            key_id="${api_key_plain%%.*}"
            key_secret="${api_key_plain#*.}"
            expected_hash="$(dp_sha256_hex "$key_secret")"
            # Only compare the hash on the line that belongs to this key id.
            actual_hash="$(awk -v id="$key_id" '
                /key-id:/ { inblock = index($0, id) > 0 }
                inblock && /secret-hash:/ { sub(/.*secret-hash:[[:space:]]*/, ""); print; exit }
            ' "$api_keys_file" 2>/dev/null)"
            if [ -z "$actual_hash" ]; then
                fail "secrets/identity_api_keys.yaml has no entry for key id '$key_id'"
            elif [ "$expected_hash" != "$actual_hash" ]; then
                fail "IDENTITY_API_KEYS_YAML secret does not match the hash in secrets/identity_api_keys.yaml (API calls would be rejected)"
            else
                dp_ok "IDENTITY_API_KEYS_YAML matches secrets/identity_api_keys.yaml"
            fi
        else
            fail "IDENTITY_API_KEYS_YAML is empty but secrets/identity_api_keys.yaml holds a key"
        fi
    fi

    # Nacos: only required once authentication is enabled.
    if [ "$(printf '%s' "$nacos_auth" | tr 'A-Z' 'a-z')" = "true" ]; then
        for pair in "NACOS_USERNAME:nacos_username" "NACOS_PASSWORD:nacos_password"; do
            var="${pair%%:*}"
            file_name="${pair##*:}"
            env_val="$(printf '%s\n' "$parsed" | awk -F'\t' -v k="$var" '$1==k{print $2; exit}')"
            file_val="$(cat "$(dp_secret_path "$file_name")" 2>/dev/null)"
            if ! dp_value_is_valid "$env_val"; then
                fail "$var is empty but NACOS_AUTH_ENABLE=true"
            elif [ "$env_val" != "$file_val" ]; then
                fail "$var differs from secrets/$file_name (Nacos auth is enabled)"
            else
                dp_ok "$var matches secrets/$file_name"
            fi
        done
    fi
fi

# ---------------------------------------------------------------------------
# 6. Permissions
#
# GNU stat and BSD stat need different flags. dp_file_mode tries both, so this
# works on macOS and on Linux (CI) without the empty-string false failure.
# ---------------------------------------------------------------------------

dp_head "6. Permissions"

if dp_is_windows; then
    warn "POSIX permissions not verifiable on this filesystem; ACLs must be checked manually"
else
    if [ -d "$DP_SECRETS_DIR" ]; then
        dir_mode="$(dp_file_mode "$DP_SECRETS_DIR")"
        if [ "$dir_mode" = "700" ]; then
            dp_ok "secrets directory is 700"
        else
            warn "secrets directory mode is ${dir_mode:-unknown}, expected 700"
        fi
    fi
    # 0444 is deliberate for container-mounted files (see dev-env.sh); anything
    # wider than 644 is a real exposure.
    for path in "$DP_SECRETS_DIR"/*; do
        [ -f "$path" ] || continue
        mode="$(dp_file_mode "$path")"
        case "$mode" in
            600|400|444|644) ;;
            *) warn "secrets/$(basename "$path") mode is ${mode:-unknown} (expected 600, or 444 for container mounts)" ;;
        esac
    done
    if [ -f "$DP_ENV_FILE" ]; then
        env_mode="$(dp_file_mode "$DP_ENV_FILE")"
        if [ "$env_mode" = "600" ]; then
            dp_ok ".env.local is 600"
        else
            warn ".env.local mode is ${env_mode:-unknown}, expected 600"
        fi
    fi
fi

# ---------------------------------------------------------------------------
# Summary
# ---------------------------------------------------------------------------

dp_head "Summary"
if [ "$FAILURES" -eq 0 ] && { [ "$WARNINGS" -eq 0 ] || [ "$STRICT" -eq 0 ]; }; then
    dp_ok "Configuration is usable (failures=$FAILURES warnings=$WARNINGS)"
    exit 0
fi
if [ "$FAILURES" -gt 0 ]; then
    dp_error "Configuration check failed (failures=$FAILURES warnings=$WARNINGS)"
    exit 1
fi
dp_error "Configuration check failed under --strict (warnings=$WARNINGS)"
exit 1
