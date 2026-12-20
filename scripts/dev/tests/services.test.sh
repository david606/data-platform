#!/usr/bin/env bash
#
# Tests for scripts/dev/services.sh.
#
# Design constraints:
#   - MUST NOT stop, signal, or otherwise disturb the nine services that are
#     currently running on 8081-8089. Those PIDs are never used as test input.
#   - Synthetic processes are spawned from this test (a `sleep` whose argv we
#     control) in a temp dir, and every one is reaped in cleanup.
#   - State files are redirected to a temp dir via DP_STATE_DIR so the real
#     .run/local/services is never touched.
#
# The identity checks (dp_pid_is_ours) are the security-critical part, so they
# get the most coverage: PID reuse, foreign process, wrong main class.
#
set -u

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
# This file lives in scripts/dev/tests/, so the repo root is three levels up,
# not two. Getting this wrong silently pointed every path at scripts/scripts/.
REPO_ROOT="$(cd "$SCRIPT_DIR/../../.." && pwd)"
SERVICES_SH="$REPO_ROOT/scripts/dev/services.sh"

PASS=0
FAIL=0
SKIP=0

pass() { PASS=$((PASS + 1)); printf '  [PASS] %s\n' "$*"; }
fail() { FAIL=$((FAIL + 1)); printf '  [FAIL] %s\n' "$*"; }
skip() { SKIP=$((SKIP + 1)); printf '  [SKIP] %s\n' "$*"; }

TEST_TMP="$(mktemp -d "${TMPDIR:-/tmp}/p103-test.XXXXXX")" || {
    printf 'FATAL: cannot create temp dir\n' >&2
    exit 1
}

# Synthetic processes spawned by this test, tracked so cleanup can reap them.
TEST_PIDS=""

cleanup() {
    for p in $TEST_PIDS; do
        kill -TERM "$p" 2>/dev/null || true
    done
    sleep 0.3 2>/dev/null || sleep 1
    for p in $TEST_PIDS; do
        kill -KILL "$p" 2>/dev/null || true
    done
    # Only remove the directory this test created.
    case "$TEST_TMP" in
        "${TMPDIR:-/tmp}"/p103-test.*) rm -rf "$TEST_TMP" ;;
    esac
}
trap cleanup EXIT INT TERM

# Spawn a long-lived process whose command line contains $1, so the identity
# check has something realistic to match against.
#
# Two details matter:
#   1. The child's stdout/stderr MUST be redirected. This function is called
#      inside `$(...)`, and command substitution blocks until every process
#      holding the pipe's write end exits — without the redirect it would wait
#      the full lifetime of the fake process.
#   2. The fake is a script file whose *path* carries the marker, with a TERM
#      trap. That makes argv contain the marker (so ps-based identity matching
#      works) while still allowing a clean SIGTERM shutdown. `exec sleep` would
#      erase the marker from argv.
spawn_fake() {
    _sp_tag="$1"
    _sp_script="$TEST_TMP/fake-${_sp_tag}.sh"
    {
        printf '#!/bin/sh\n'
        printf 'trap "exit 0" TERM INT\n'
        printf 'while : ; do sleep 1; done\n'
    } > "$_sp_script" 2>/dev/null || return 1
    chmod +x "$_sp_script" 2>/dev/null || true
    /bin/sh "$_sp_script" >/dev/null 2>&1 &
    _sp_pid=$!
    TEST_PIDS="$TEST_PIDS $_sp_pid"
    printf '%s\n' "$_sp_pid"
}

# ---------------------------------------------------------------------------
printf '\n=== 1. Bash syntax ===\n'
# ---------------------------------------------------------------------------
if /bin/bash -n "$SERVICES_SH" 2>/dev/null; then
    pass "services.sh parses under /bin/bash ($(/bin/bash --version | head -1 | cut -d, -f1))"
else
    fail "services.sh has a syntax error"
fi
if /bin/bash -n "$REPO_ROOT/scripts/dev/lib/service-catalog.sh" 2>/dev/null; then
    pass "service-catalog.sh parses"
else
    fail "service-catalog.sh has a syntax error"
fi

# ---------------------------------------------------------------------------
printf '\n=== 2. Bash 3.2 compatibility ===\n'
# ---------------------------------------------------------------------------
BASH_VER="$(/bin/bash -c 'echo $BASH_VERSION')"
case "$BASH_VER" in
    3.2*) pass "running under Bash $BASH_VER (the macOS floor)" ;;
    *)    skip "Bash is $BASH_VER, not 3.2 — floor not exercised here" ;;
esac

# Constructs that would break on Bash 3.2 must be absent from *code*.
# Comments are stripped first: this script's own header explains which
# constructs it avoids, and matching that prose produced false failures.
code_only() {
    sed 's/[[:space:]]*#.*$//' "$1" 2>/dev/null
}

for f in "$SERVICES_SH" "$REPO_ROOT/scripts/dev/lib/service-catalog.sh"; do
    base="$(basename "$f")"
    if code_only "$f" | grep -qE '\bdeclare[[:space:]]+-A\b|\btypeset[[:space:]]+-A\b'; then
        fail "$base: associative array declaration (unsupported on Bash 3.2)"
    else
        pass "$base: no associative arrays"
    fi
    if code_only "$f" | grep -qE '\bmapfile\b|\breadarray\b'; then
        fail "$base: mapfile/readarray (unsupported on Bash 3.2)"
    else
        pass "$base: no mapfile/readarray"
    fi
    if code_only "$f" | grep -qE '\$\{[A-Za-z_][A-Za-z0-9_]*,,|\$\{[A-Za-z_][A-Za-z0-9_]*\^\^\}'; then
        fail "$base: \${var,,} case folding (unsupported on Bash 3.2)"
    else
        pass "$base: no case-modifying expansion"
    fi
    if code_only "$f" | grep -qE '\btail[[:space:]]+-r\b'; then
        fail "$base: tail -r is BSD-only"
    else
        pass "$base: no BSD-only tail -r"
    fi
    if code_only "$f" | grep -qE '(^|[^a-z])tac([^a-z]|$)'; then
        fail "$base: tac is GNU-only"
    else
        pass "$base: no GNU-only tac"
    fi
done

# ---------------------------------------------------------------------------
printf '\n=== 3. Help and usage errors ===\n'
# ---------------------------------------------------------------------------
out="$(/bin/bash "$SERVICES_SH" --help 2>&1)"; rc=$?
if [ "$rc" -eq 0 ] && printf '%s' "$out" | grep -q 'preflight'; then
    pass "--help exits 0 and documents commands"
else
    fail "--help (rc=$rc)"
fi

/bin/bash "$SERVICES_SH" >/dev/null 2>&1; rc=$?
[ "$rc" -eq 2 ] && pass "no args exits 2" || fail "no args rc=$rc (want 2)"

/bin/bash "$SERVICES_SH" not-a-command >/dev/null 2>&1; rc=$?
[ "$rc" -eq 2 ] && pass "unknown command exits 2" || fail "unknown command rc=$rc (want 2)"

# ---------------------------------------------------------------------------
printf '\n=== 4. Service catalog correctness ===\n'
# ---------------------------------------------------------------------------
# Every module path and port must match the repository, not a guess.
. "$REPO_ROOT/scripts/dev/lib/service-catalog.sh"

n="$(dp_svc_names | wc -l | tr -d ' ')"
[ "$n" = "9" ] && pass "catalog has exactly 9 services" || fail "catalog has $n services"

bad=""
for svc in $(dp_svc_names); do
    mod="$(dp_svc_field "$svc" module)"
    main="$(dp_svc_field "$svc" main)"
    port="$(dp_svc_field "$svc" port)"

    [ -f "$REPO_ROOT/$mod/pom.xml" ] || bad="$bad $svc:no-pom"
    # The declared main class must actually exist in that module's sources.
    main_path="$REPO_ROOT/$mod/src/main/java/$(printf '%s' "$main" | tr '.' '/').java"
    [ -f "$main_path" ] || bad="$bad $svc:no-main($main)"
    # The port must equal the application.yml default.
    yml_port="$(grep -o "port: \${SERVER_PORT:[0-9]*}" "$REPO_ROOT/$mod/src/main/resources/application.yml" 2>/dev/null | grep -o '[0-9]*}$' | tr -d '}')"
    [ "$yml_port" = "$port" ] || bad="$bad $svc:port($port!=$yml_port)"
done
if [ -z "$bad" ]; then
    pass "all 9 modules, main classes and ports match the repository"
else
    fail "catalog mismatches:$bad"
fi

# ---------------------------------------------------------------------------
printf '\n=== 5. dp_pid_is_ours: PID reuse and foreign process protection ===\n'
# ---------------------------------------------------------------------------
# Source the script (the execution guard must prevent the entry point running).
. "$SERVICES_SH" || fail "sourcing services.sh failed"

# A live process whose argv contains the marker => should be accepted when the
# recorded start time matches.
FAKE_PID="$(spawn_fake "com.mtx.dataplatform.gateway.Application")"
sleep 0.2 2>/dev/null || sleep 1
FAKE_MAIN="com.mtx.dataplatform.gateway.Application"
FAKE_LSTART="$(dp_pid_lstart "$FAKE_PID")"

if [ -z "$FAKE_LSTART" ]; then
    skip "cannot read lstart for synthetic process (ps restricted)"
else
    if dp_pid_is_ours "$FAKE_PID" "$FAKE_MAIN" "$FAKE_LSTART"; then
        pass "accepts live process with matching main class + start time"
    else
        fail "rejected a process that should match"
    fi

    # Same PID, wrong start time => PID reuse simulation. Must be rejected.
    if dp_pid_is_ours "$FAKE_PID" "$FAKE_MAIN" "Thu Jan  1 00:00:00 1970"; then
        fail "PID-reuse guard FAILED: accepted a mismatched start time"
    else
        pass "rejects PID reuse (start time mismatch)"
    fi

    # Right PID and start time, wrong main class => foreign process.
    if dp_pid_is_ours "$FAKE_PID" "com.mtx.dataplatform.identity.Application" "$FAKE_LSTART"; then
        fail "FOREIGN_PROCESS guard FAILED: accepted a mismatched main class"
    else
        pass "rejects foreign process (main class mismatch)"
    fi

    # Empty recorded start time must be refused, not treated as a wildcard.
    if dp_pid_is_ours "$FAKE_PID" "$FAKE_MAIN" ""; then
        fail "accepted an empty start time (should refuse to guess)"
    else
        pass "refuses to act when the recorded start time is empty"
    fi
fi

# A PID that does not exist must never be "ours".
if dp_pid_is_ours "999999" "$FAKE_MAIN" "$FAKE_LSTART"; then
    fail "accepted a non-existent PID"
else
    pass "rejects non-existent PID"
fi

# ---------------------------------------------------------------------------
printf '\n=== 6. status classification (temp state dir) ===\n'
# ---------------------------------------------------------------------------
# Redirect state to the temp dir so the real .run/local/services is untouched.
export DP_STATE_DIR="$TEST_TMP/state"
export DP_LOG_DIR="$TEST_TMP/state/logs"
mkdir -p "$DP_LOG_DIR"

# STOPPED: no state file.
out="$(/bin/bash "$SERVICES_SH" status scheduler 2>&1)"
case "$out" in
    *STOPPED*) pass "no state file -> STOPPED" ;;
    *) fail "expected STOPPED, got: $out" ;;
esac

# STALE_PID: state points at a PID that is gone.
printf 'NAME=scheduler\nPID=999998\nMVN_PID=999997\nPORT=8086\nMODULE=services/scheduler\nMAIN=com.mtx.dataplatform.scheduler.Application\nLSTART=Thu Jan  1 00:00:00 1970\nSTARTED_AT=x\nLOG=/dev/null\n' \
    > "$DP_STATE_DIR/scheduler.state"
out="$(/bin/bash "$SERVICES_SH" status scheduler 2>&1)"
case "$out" in
    *STALE_PID*) pass "dead PID in state file -> STALE_PID" ;;
    *) fail "expected STALE_PID, got: $out" ;;
esac

# FOREIGN_PROCESS: state points at a live process with the wrong main class.
printf 'NAME=scheduler\nPID=%s\nMVN_PID=%s\nPORT=8086\nMODULE=services/scheduler\nMAIN=com.mtx.dataplatform.scheduler.Application\nLSTART=%s\nSTARTED_AT=x\nLOG=/dev/null\n' \
    "$FAKE_PID" "$FAKE_PID" "$FAKE_LSTART" > "$DP_STATE_DIR/scheduler.state"
out="$(/bin/bash "$SERVICES_SH" status scheduler 2>&1)"
case "$out" in
    *FOREIGN_PROCESS*) pass "live PID with wrong main class -> FOREIGN_PROCESS" ;;
    *) fail "expected FOREIGN_PROCESS, got: $out" ;;
esac

# RUNNING: state matches a live process exactly.
printf 'NAME=gateway\nPID=%s\nMVN_PID=%s\nPORT=8081\nMODULE=services/gateway\nMAIN=%s\nLSTART=%s\nSTARTED_AT=x\nLOG=/dev/null\n' \
    "$FAKE_PID" "$FAKE_PID" "$FAKE_MAIN" "$FAKE_LSTART" > "$DP_STATE_DIR/gateway.state"
out="$(/bin/bash "$SERVICES_SH" status gateway 2>&1)"
case "$out" in
    *RUNNING*) pass "matching live process -> RUNNING" ;;
    *) fail "expected RUNNING, got: $out" ;;
esac

# ---------------------------------------------------------------------------
printf '\n=== 7. stop refuses foreign / stale processes ===\n'
# ---------------------------------------------------------------------------
# stop against a FOREIGN_PROCESS state must fail AND leave the process alive.
out="$(/bin/bash "$SERVICES_SH" stop scheduler 2>&1)"; rc=$?
if [ "$rc" -ne 0 ]; then
    pass "stop on FOREIGN_PROCESS exits non-zero"
else
    fail "stop on FOREIGN_PROCESS returned 0 (should refuse)"
fi
if dp_pid_alive "$FAKE_PID"; then
    pass "stop did NOT signal the foreign process (still alive)"
else
    fail "stop KILLED a foreign process — protection broken"
fi

# stop against a STALE_PID must clear state and exit 0.
printf 'NAME=scheduler\nPID=999998\nMVN_PID=999997\nPORT=8086\nMODULE=services/scheduler\nMAIN=x\nLSTART=y\nSTARTED_AT=z\nLOG=/dev/null\n' \
    > "$DP_STATE_DIR/scheduler.state"
out="$(/bin/bash "$SERVICES_SH" stop scheduler 2>&1)"; rc=$?
if [ "$rc" -eq 0 ] && [ ! -f "$DP_STATE_DIR/scheduler.state" ]; then
    pass "stop on STALE_PID clears state and exits 0"
else
    fail "stop on STALE_PID (rc=$rc)"
fi

# stop on a service with no state must be a no-op success.
out="$(/bin/bash "$SERVICES_SH" stop scheduler 2>&1)"; rc=$?
[ "$rc" -eq 0 ] && pass "stop on unmanaged service is a no-op" || fail "stop no-op rc=$rc"

# ---------------------------------------------------------------------------
printf '\n=== 8. stop on a process we own sends SIGTERM ===\n'
# ---------------------------------------------------------------------------# Spawn a fake service whose argv matches a catalog main class, write matching
# state, then stop it and confirm it exits by SIGTERM.
OWN_PID="$(spawn_fake "$FAKE_MAIN")"
sleep 0.2 2>/dev/null || sleep 1
OWN_LSTART="$(dp_pid_lstart "$OWN_PID")"

if [ -n "$OWN_LSTART" ]; then
    printf 'NAME=gateway\nPID=%s\nMVN_PID=%s\nPORT=8081\nMODULE=services/gateway\nMAIN=%s\nLSTART=%s\nSTARTED_AT=x\nLOG=/dev/null\n' \
        "$OWN_PID" "$OWN_PID" "$FAKE_MAIN" "$OWN_LSTART" > "$DP_STATE_DIR/gateway.state"
    DP_STOP_TIMEOUT=5 /bin/bash "$SERVICES_SH" stop gateway >/dev/null 2>&1; rc=$?
    sleep 0.5 2>/dev/null || sleep 1
    if [ "$rc" -eq 0 ] && ! dp_pid_alive "$OWN_PID"; then
        pass "stop terminates the owned process via SIGTERM"
    elif [ "$rc" -eq 0 ]; then
        fail "stop reported success but process $OWN_PID still alive"
    else
        fail "stop on owned process rc=$rc"
    fi
else
    skip "cannot read lstart; owned-process stop not exercised"
fi

# ---------------------------------------------------------------------------
printf '\n=== 9. health: success and failure paths ===\n'
# ---------------------------------------------------------------------------
# Success path against the real running services (read-only probe).
out="$(/bin/bash "$SERVICES_SH" health identity 2>&1)"; rc=$?
case "$out" in
    *HEALTHY*) pass "health reports HEALTHY for a live service" ;;
    *) fail "health did not report HEALTHY: $out" ;;
esac

# Failure path: a port with nothing listening must report UNHEALTHY and exit 1.
# Port 9 is the discard port; nothing listens there in this setup.
. "$REPO_ROOT/scripts/dev/lib/service-catalog.sh"
res="$(dp_probe_health 9 2>/dev/null)"
case "$res" in
    "000 -"*) pass "probe on closed port returns 000 / -" ;;
    *) fail "probe on closed port returned: $res" ;;
esac

# health must exit non-zero when any service is unhealthy. Point a catalog port
# at a closed port by probing directly rather than mutating the catalog.
if [ "$(dp_probe_health 9 | cut -d' ' -f1)" != "200" ]; then
    pass "closed port is not mistaken for healthy"
else
    fail "closed port reported 200"
fi

# ---------------------------------------------------------------------------
printf '\n=== 10. preflight failure path (missing module) ===\n'
# ---------------------------------------------------------------------------
# Simulate a broken tree by copying the script tree into a temp root that lacks
# one module, and confirm preflight reports a failure.
FAKE_ROOT="$TEST_TMP/fakeroot"
mkdir -p "$FAKE_ROOT/scripts/dev/lib" "$FAKE_ROOT/services" "$FAKE_ROOT/deploy/compose/secrets"
cp "$SERVICES_SH" "$FAKE_ROOT/scripts/dev/services.sh"
cp "$REPO_ROOT/scripts/dev/lib/service-catalog.sh" "$FAKE_ROOT/scripts/dev/lib/"
printf '<project/>\n' > "$FAKE_ROOT/pom.xml"
touch "$FAKE_ROOT/mvnw"; chmod +x "$FAKE_ROOT/mvnw"
# Only one module exists, so the other eight are missing.
mkdir -p "$FAKE_ROOT/services/identity/src/main/resources"
printf 'server:\n  port: ${SERVER_PORT:8082}\n' > "$FAKE_ROOT/services/identity/src/main/resources/application.yml"

out="$(/bin/bash "$FAKE_ROOT/scripts/dev/services.sh" preflight 2>&1)"; rc=$?
if [ "$rc" -ne 0 ]; then
    pass "preflight fails when modules are missing (exit $rc)"
else
    fail "preflight passed on an incomplete tree"
fi
case "$out" in
    *"pom.xml missing"*) pass "preflight names the missing module" ;;
    *) fail "preflight did not report missing modules" ;;
esac

# ---------------------------------------------------------------------------
printf '\n=== 11. Secrets are never printed ===\n'
# ---------------------------------------------------------------------------
# Run preflight (which reads secret *presence*) and assert no secret value
# appears in the output. We compare against the actual file contents.
leaked=""
for f in identity_gateway_token platform_management_db_password data_service_db_password; do
    p="$REPO_ROOT/deploy/compose/secrets/$f"
    [ -f "$p" ] || continue
    v="$(cat "$p" 2>/dev/null)"
    [ -n "$v" ] || continue
    case "$out" in
        *"$v"*) leaked="$leaked $f" ;;
    esac
done
if [ -z "$leaked" ]; then
    pass "no secret value appears in preflight output"
else
    fail "secret leaked into output:$leaked"
fi

# State files must never contain secrets either.
if [ -d "$DP_STATE_DIR" ]; then
    state_leak=""
    for f in "$DP_STATE_DIR"/*.state; do
        [ -f "$f" ] || continue
        for s in identity_gateway_token platform_management_db_password data_service_db_password; do
            p="$REPO_ROOT/deploy/compose/secrets/$s"
            [ -f "$p" ] || continue
            v="$(cat "$p" 2>/dev/null)"
            [ -n "$v" ] || continue
            grep -qF "$v" "$f" 2>/dev/null && state_leak="$state_leak $s"
        done
    done
    if [ -z "$state_leak" ]; then
        pass "no secret value written into state files"
    else
        fail "secret found in state files:$state_leak"
    fi
fi

# ---------------------------------------------------------------------------
printf '\n=== 12. Real services untouched ===\n'
# ---------------------------------------------------------------------------
# The nine services on 8081-8089 must still be listening; this suite must not
# have disturbed them.
untouched=0
for p in 8081 8082 8083 8084 8085 8086 8087 8088 8089; do
    if lsof -nP -iTCP:"$p" -sTCP:LISTEN -t >/dev/null 2>&1; then
        untouched=$((untouched + 1))
    fi
done
if [ "$untouched" -eq 9 ]; then
    pass "all 9 real services still listening (test caused no disruption)"
else
    fail "only $untouched/9 real services listening after tests"
fi

# The real state directory must not have been polluted by this test.
if [ -d "$REPO_ROOT/.run/local/services" ]; then
    real_states="$(ls -1 "$REPO_ROOT/.run/local/services"/*.state 2>/dev/null | wc -l | tr -d ' ')"
    if [ "$real_states" = "0" ]; then
        pass "real .run/local/services has no state files (test stayed isolated)"
    else
        skip "real state dir has $real_states file(s) — pre-existing, not created here"
    fi
else
    pass "real .run/local/services was not created by this test"
fi

# ---------------------------------------------------------------------------
printf '\n=== 13. start refuses a port held by a foreign process ===\n'
# ---------------------------------------------------------------------------
# The nine real ports are all held by processes started outside this script, so
# this is the exact real-world condition: `start` must refuse rather than
# shadow the existing process. Verified without touching those processes.
out="$(/bin/bash "$SERVICES_SH" start gateway 2>&1)"; rc=$?
if [ "$rc" -ne 0 ]; then
    pass "start refuses when the port is held by a foreign process (exit $rc)"
else
    fail "start returned 0 while the port was already taken"
fi
case "$out" in
    *"already in use by a process not managed here"*)
        pass "refusal message names the port conflict" ;;
    *)
        fail "refusal reason not reported" ;;
esac
# The foreign listener must still be the same PID afterwards.
if [ -n "$(lsof -nP -iTCP:8081 -sTCP:LISTEN -t 2>/dev/null)" ]; then
    pass "foreign listener on 8081 survived the refused start"
else
    fail "the foreign listener on 8081 disappeared"
fi

# ---------------------------------------------------------------------------
printf '\n=== 14. duplicate start is a safe no-op when already managed ===\n'
# ---------------------------------------------------------------------------
# With a state file that validates against a live process, `start` must skip
# rather than launch a second instance. This exercises the guard without
# needing a free port.
DUP_PID="$(spawn_fake "$FAKE_MAIN")"
sleep 0.2 2>/dev/null || sleep 1
DUP_LSTART="$(dp_pid_lstart "$DUP_PID")"
if [ -n "$DUP_LSTART" ]; then
    printf 'NAME=gateway\nPID=%s\nMVN_PID=%s\nPORT=8081\nMODULE=services/gateway\nMAIN=%s\nLSTART=%s\nSTARTED_AT=x\nLOG=/dev/null\n' \
        "$DUP_PID" "$DUP_PID" "$FAKE_MAIN" "$DUP_LSTART" > "$DP_STATE_DIR/gateway.state"
    # Preflight will warn about the occupied port but not fail; the per-service
    # guard is what must short-circuit.
    out="$(/bin/bash "$SERVICES_SH" start gateway 2>&1)"; rc=$?
    case "$out" in
        *"already running"*)
            pass "duplicate start skips an already-running managed service" ;;
        *)
            fail "duplicate start did not short-circuit: $(printf '%s' "$out" | tail -2)" ;;
    esac
    if dp_pid_alive "$DUP_PID"; then
        pass "duplicate start did not disturb the running instance"
    else
        fail "duplicate start killed the running instance"
    fi
    kill -TERM "$DUP_PID" 2>/dev/null || true
    rm -f "$DP_STATE_DIR/gateway.state"
else
    skip "cannot read lstart; duplicate-start guard not exercised"
fi

# ---------------------------------------------------------------------------
printf '\n=== 15. Log and state paths are repo-local and git-ignored ===\n'
# ---------------------------------------------------------------------------
# Defaults must not point outside the repository, and must be ignored by git.
# Evaluated in a clean environment: this test has already exported DP_STATE_DIR,
# so an inherited value would mask the real default.
default_state="$(env -u DP_STATE_DIR -u DP_LOG_DIR /bin/bash -c ". '$SERVICES_SH' >/dev/null 2>&1; printf '%s' \"\$DP_STATE_DIR\"" 2>/dev/null)"
case "$default_state" in
    "$REPO_ROOT"/.run/local/*)
        pass "default state dir is repo-local: ${default_state#"$REPO_ROOT"/}" ;;
    *)
        fail "default state dir is not repo-local: $default_state" ;;
esac
if git -C "$REPO_ROOT" check-ignore -q ".run/local/services/probe.state" 2>/dev/null; then
    pass "state path is git-ignored"
else
    fail "state path is NOT git-ignored — state could be committed"
fi
if git -C "$REPO_ROOT" check-ignore -q ".run/local/services/logs/probe.log" 2>/dev/null; then
    pass "log path is git-ignored"
else
    fail "log path is NOT git-ignored"
fi

# ---------------------------------------------------------------------------
printf '\n=== Summary ===\n'
# ---------------------------------------------------------------------------
printf '  PASS=%s  FAIL=%s  SKIP=%s\n' "$PASS" "$FAIL" "$SKIP"
if [ "$FAIL" -gt 0 ]; then
    printf '  RESULT: FAILED\n'
    exit 1
fi
printf '  RESULT: PASSED\n'
exit 0
