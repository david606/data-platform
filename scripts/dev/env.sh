#!/usr/bin/env bash
#
# Load .env.local into the current shell.
#
# Intended to be *sourced*, so the exported variables reach the caller:
#   source scripts/dev/env.sh
#   ./mvnw -pl services/gateway spring-boot:run
#
# Executing it instead of sourcing only affects a throwaway subshell, so the
# script detects that case and explains the mistake rather than exiting quietly.
#
# Only allow-listed names are exported; see scripts/dev/lib/dev-env.sh.

# Detect execution vs sourcing portably (bash and zsh both set these).
_dp_env_sourced=0
if [ -n "${BASH_VERSION:-}" ]; then
    [ "${BASH_SOURCE[0]}" != "${0}" ] && _dp_env_sourced=1
elif [ -n "${ZSH_VERSION:-}" ]; then
    case "${ZSH_EVAL_CONTEXT:-}" in *:file*) _dp_env_sourced=1 ;; esac
fi

if [ "$_dp_env_sourced" -eq 0 ]; then
    printf 'This script must be sourced, not executed:\n\n' >&2
    printf '  source scripts/dev/env.sh\n\n' >&2
    printf 'Executing it would export variables into a subshell that exits immediately.\n' >&2
    exit 1
fi

# Resolve this file's own path under bash *and* zsh. Bash cannot parse the
# zsh-only `${(%):-%x}` expansion, so the two cases must live in separate
# branches that the other shell never evaluates.
if [ -n "${BASH_VERSION:-}" ]; then
    _dp_env_self="${BASH_SOURCE[0]}"
elif [ -n "${ZSH_VERSION:-}" ]; then
    _dp_env_self="${(%):-%x}"
else
    _dp_env_self="$0"
fi
# shellcheck source=./lib/dev-env.sh
. "$(cd "$(dirname "$_dp_env_self")" && pwd)/lib/dev-env.sh" || {
    printf 'Cannot locate scripts/dev/lib/dev-env.sh from %s\n' "$_dp_env_self" >&2
    return 1 2>/dev/null || exit 1
}

_dp_loaded=0
_dp_missing=0

if dp_load_env_file "$DP_ENV_FILE"; then
    _dp_loaded=1
else
    return 1 2>/dev/null || exit 1
fi

# Report which required variables are absent, by name only. This is a hint, not
# a hard failure: `config-check.sh` is the authority and gives full detail.
#
# The list is split explicitly: zsh does not word-split an unquoted variable, so
# `for v in $DP_REQUIRED_VARS` would iterate once over the whole string and then
# read a nonsense variable name.
for _dp_var in $(printf '%s\n' "$DP_REQUIRED_VARS" | tr ' ' '\n'); do
    [ -n "$_dp_var" ] || continue
    eval "_dp_val=\"\${$_dp_var:-}\""
    if ! dp_value_is_valid "$_dp_val"; then
        dp_warn "$_dp_var is not set (run ./scripts/dev/config-check.sh)"
        _dp_missing=$((_dp_missing + 1))
    fi
done
unset _dp_var _dp_val

if [ "$_dp_missing" -eq 0 ]; then
    dp_ok "Loaded ${DP_ENV_FILE##*/}: ${_dp_loaded} file(s), all required variables present"
else
    dp_warn "Loaded ${DP_ENV_FILE##*/} with $_dp_missing required variable(s) missing"
fi

unset _dp_loaded _dp_missing _dp_env_self _dp_env_sourced
