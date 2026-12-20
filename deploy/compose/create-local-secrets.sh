#!/usr/bin/env bash
#
# Compatibility wrapper.
#
# The secret generation logic moved to scripts/dev/secrets-gen.sh in F1-02B1 so
# that there is exactly one implementation. This entry point is kept because
# existing docs and habits reference it, and it must not become a second,
# independently-behaving source of truth.
#
# Behaviour change worth knowing: this used to regenerate every secret on every
# run, which silently invalidated an existing MySQL data volume. It is now
# idempotent and only fills in what is missing. Use --force to rotate.
#
# Usage:
#   ./deploy/compose/create-local-secrets.sh [--force] [--confirm-fresh-env]
#
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd "$script_dir/../.." && pwd)"
target="$repo_root/scripts/dev/secrets-gen.sh"

if [ ! -f "$target" ]; then
    echo "ERROR: $target not found; cannot generate local secrets" >&2
    exit 1
fi

# Pass through only the arguments this wrapper understands, so a typo cannot be
# forwarded into a destructive --force path by accident.
for arg in "$@"; do
    case "$arg" in
        --force|--quiet|--confirm-fresh-env) ;;
        -h|--help) ;;
        *)
            echo "ERROR: unsupported argument: $arg" >&2
            echo "Usage: $0 [--force] [--confirm-fresh-env] [--quiet]" >&2
            exit 2
            ;;
    esac
done

exec bash "$target" "$@"
