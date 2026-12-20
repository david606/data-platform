#!/usr/bin/env bash
#
# Run Docker Compose with the Developer Edition local config.
#
# Compose does NOT read .env.local automatically. It looks for a file literally
# named `.env` next to the compose file (or the project directory), so this
# wrapper passes --env-file explicitly. This is the only supported way to start
# infrastructure from the repository root.
#
# ---------------------------------------------------------------------------
# Infrastructure boundary
# ---------------------------------------------------------------------------
# The nine application services run on the host with JDK 21 and must never be
# started as containers from this entry point. Three layers enforce that:
#
#   1. The base file set is a FIXED single file (compose.infrastructure.yaml).
#      It cannot be replaced: DP_COMPOSE_FILE is rejected unless it names that
#      exact file, so the boundary cannot be swapped out.
#   2. Extra files are opt-in via DP_COMPOSE_EXTRA_FILES, but are not trusted by
#      name. The *resolved service set* is read back from Compose and every
#      service must be on the infrastructure allow-list.
#   3. The allow-list check is by service name, so renaming a file to something
#      innocuous does not help: `gateway` is rejected whatever file defines it.
#
# Nacos is infrastructure, not an application service: host services resolve it
# through NACOS_SERVER_ADDR, so it is on the allow-list.
#
# Usage:
#   ./scripts/dev/compose.sh up -d mysql kafka kafka-topic-init nacos
#   ./scripts/dev/compose.sh ps
#   ./scripts/dev/compose.sh config --services
#   DP_COMPOSE_EXTRA_FILES=deploy/compose/compose.doris-poc.yaml \
#     ./scripts/dev/compose.sh up -d doris
#
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=./lib/dev-env.sh
. "$SCRIPT_DIR/lib/dev-env.sh"

if ! command -v docker >/dev/null 2>&1; then
    dp_error "docker CLI not found in PATH"
    exit 1
fi

if [ ! -f "$DP_ENV_FILE" ]; then
    dp_error "Local config not found: .env.local"
    dp_info  "Create it first: ./scripts/dev/secrets-gen.sh"
    exit 1
fi

PROJECT_NAME="${DP_COMPOSE_PROJECT:-data-platform}"

# ---------------------------------------------------------------------------
# 1. Fixed base file set
#
# DP_COMPOSE_FILE exists only as a compatibility shim. Accepting an arbitrary
# replacement would let a caller point the "infrastructure" entry point at
# compose.yaml (all nine services) or at any other file, which is exactly the
# bypass this wrapper is supposed to make impossible. So it is accepted only
# when it resolves to the one supported file, and rejected otherwise.
# ---------------------------------------------------------------------------
if [ -n "${DP_COMPOSE_FILE:-}" ]; then
    requested="$DP_COMPOSE_FILE"
    case "$requested" in
        /*) ;;
        *)  requested="$DP_REPO_ROOT/$requested" ;;
    esac
    if [ "$requested" != "$DP_INFRA_COMPOSE_FILE" ]; then
        dp_error "DP_COMPOSE_FILE is not supported: the infrastructure entry point"
        dp_error "  always loads deploy/compose/compose.infrastructure.yaml."
        dp_error "  Requested: $DP_COMPOSE_FILE"
        dp_error "  Use DP_COMPOSE_EXTRA_FILES to layer additional infrastructure files."
        exit 2
    fi
fi

# Bash arrays (supported by Bash 3.2) so a path containing spaces stays one
# argument. The previous string-based construction word-split on spaces.
COMPOSE_FILES=()
COMPOSE_FILES+=("$DP_INFRA_COMPOSE_FILE")

if [ ! -f "$DP_INFRA_COMPOSE_FILE" ]; then
    dp_error "Compose file not found: deploy/compose/compose.infrastructure.yaml"
    exit 2
fi

# ---------------------------------------------------------------------------
# 2. Opt-in extra infrastructure files
# ---------------------------------------------------------------------------
append_compose_file() {
    local compose_file="$1" resolved
    case "$compose_file" in
        /*) resolved="$compose_file" ;;
        *)  resolved="$DP_REPO_ROOT/$compose_file" ;;
    esac
    if [ ! -f "$resolved" ]; then
        dp_error "Compose file not found: ${compose_file}"
        return 1
    fi
    COMPOSE_FILES+=("$resolved")
}

if [ -n "${DP_COMPOSE_EXTRA_FILES:-}" ]; then
    # Split on ':' to match Compose's own COMPOSE_FILE convention, but only on
    # the separator: paths themselves are never re-split, so a directory with a
    # space survives.
    while IFS= read -r compose_file; do
        [ -n "$compose_file" ] || continue
        append_compose_file "$compose_file" || exit 2
    done <<EOF
$(printf '%s' "$DP_COMPOSE_EXTRA_FILES" | tr ':' '\n')
EOF
fi

# ---------------------------------------------------------------------------
# 3. Build the argument array
#
# An array, not a string: `docker compose ... $ARGS` would word-split, and the
# repository path may contain spaces. `set --` is not used either, because it
# would overwrite the script's own "$@" and drop the subcommand.
# ---------------------------------------------------------------------------
COMPOSE_ARGS=(compose --project-name "$PROJECT_NAME" --env-file "$DP_ENV_FILE")
for compose_file in "${COMPOSE_FILES[@]}"; do
    COMPOSE_ARGS+=(-f "$compose_file")
done

# ---------------------------------------------------------------------------
# 4. Allow-list validation of the resolved service set
#
# File names are not evidence: any file may define any service. The only
# trustworthy answer comes from Compose itself, so the effective service list is
# read back and checked before anything is started. This runs for `config` too,
# which is how the test suite proves the boundary holds.
# ---------------------------------------------------------------------------
service_is_allowed() {
    case " $DP_INFRA_SERVICES " in
        *" $1 "*) return 0 ;;
        *) return 1 ;;
    esac
}

verify_infrastructure_only() {
    local services service violations="" compose_err

    if ! services="$(docker "${COMPOSE_ARGS[@]}" config --services 2>/tmp/dp-compose-err.$$)"; then
        compose_err="$(head -n 3 /tmp/dp-compose-err.$$ 2>/dev/null)"
        rm -f /tmp/dp-compose-err.$$ 2>/dev/null
        dp_error "Cannot resolve the Compose service set; refusing to continue."
        dp_error "  The file set is not resolvable against the infrastructure base."
        dp_error "  Application-level overrides (e.g. compose.doris-poc.override.yaml)"
        dp_error "  need the application compose file as their base, which this entry"
        dp_error "  point deliberately never loads."
        [ -n "$compose_err" ] && dp_error "  Compose said: $compose_err"
        return 1
    fi
    rm -f /tmp/dp-compose-err.$$ 2>/dev/null

    for service in $services; do
        [ -n "$service" ] || continue
        service_is_allowed "$service" || violations="$violations $service"
    done

    if [ -n "$violations" ]; then
        dp_error "Refusing to run: the compose file set defines application services:$violations"
        dp_error "  Only infrastructure may run in containers: $DP_INFRA_SERVICES"
        dp_error "  The nine application services run on the host with JDK 21."
        return 1
    fi
    return 0
}

if ! verify_infrastructure_only; then
    exit 2
fi

exec docker "${COMPOSE_ARGS[@]}" "$@"
