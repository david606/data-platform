#!/usr/bin/env bash
# 定向脚本测试：校验 ODS Publication CLI classpath 组装与参数行为。
# 不调用 Publication 写接口，不传入 --execute 给真实编排脚本。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$ROOT/deploy/poc/ods-publication-orchestrate.sh"
FAILURES=0

pass() {
  echo "PASS: $*"
}

fail() {
  echo "FAIL: $*" >&2
  FAILURES=$((FAILURES + 1))
}

assert_eq() {
  local expected="$1"
  local actual="$2"
  local message="$3"
  if [[ "$expected" == "$actual" ]]; then
    pass "$message"
  else
    fail "$message (expected='$expected' actual='$actual')"
  fi
}

assert_contains() {
  local haystack="$1"
  local needle="$2"
  local message="$3"
  case "$haystack" in
    *"$needle"*)
      pass "$message"
      ;;
    *)
      fail "$message (missing '$needle')"
      ;;
  esac
}

assert_not_contains() {
  local haystack="$1"
  local needle="$2"
  local message="$3"
  case "$haystack" in
    *"$needle"*)
      fail "$message (found '$needle')"
      ;;
    *)
      pass "$message"
      ;;
  esac
}

# shellcheck source=ods-publication-orchestrate.sh
source "$SCRIPT"

make_workspace_fixture() {
  local fixture="$1"
  mkdir -p \
    "$fixture/services/platform-management/target/classes/com/mtx/dataplatform/platformmanagement/publication/poc" \
    "$fixture/platform-contracts/target/classes/com/mtx/dataplatform/contracts/poc" \
    "$fixture/platform-common-core/target/classes/com/mtx/dataplatform/common" \
    "$fixture/platform-observability-starter/target/classes/com/mtx/dataplatform/observability"
  : > "$fixture/services/platform-management/target/classes/com/mtx/dataplatform/platformmanagement/publication/poc/OdsPublicationOrchestratorCli.class"
  : > "$fixture/platform-contracts/target/classes/com/mtx/dataplatform/contracts/poc/OdsOrderPocReadModel.class"
  : > "$fixture/platform-common-core/target/classes/com/mtx/dataplatform/common/CorrelationId.class"
  : > "$fixture/platform-observability-starter/target/classes/com/mtx/dataplatform/observability/CorrelationIdFilter.class"
}

echo "== bash -n =="
if /bin/bash -n "$SCRIPT" && /bin/bash -n "$0"; then
  pass "Bash 3.2 syntax check"
else
  fail "Bash 3.2 syntax check"
fi

echo "== default dry-run argument behavior =="
parse_orchestrate_args \
  task-1 attempt-1 7 event-1 \
  aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa \
  input://manifest \
  bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb \
  pipeline-1
assemble_cli_args
assert_eq "8" "${#CLI_ARGS[@]}" "dry-run keeps eight positional args"
assert_eq "task-1" "${CLI_ARGS[0]}" "dry-run first arg remains taskId"
assert_eq "pipeline-1" "${CLI_ARGS[7]}" "dry-run last required arg remains pipelineId"
case " ${CLI_ARGS[*]} " in
  *" --execute "*)
    fail "dry-run CLI args must not contain --execute"
    ;;
  *)
    pass "dry-run CLI args do not contain --execute"
    ;;
esac

echo "== --execute only when explicitly passed =="
parse_orchestrate_args \
  --execute \
  task-1 attempt-1 7 event-1 \
  aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa \
  input://manifest \
  bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb \
  pipeline-1 custom-idem custom-corr
assemble_cli_args
assert_eq "--execute" "${CLI_ARGS[0]}" "--execute is forwarded only when present"
assert_eq "custom-idem" "${CLI_ARGS[9]}" "idempotency key is preserved"
assert_eq "custom-corr" "${CLI_ARGS[10]}" "correlation id is preserved"

parse_orchestrate_args \
  task-1 attempt-1 7 event-1 \
  aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa \
  input://manifest \
  bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb \
  pipeline-1 --execute
assemble_cli_args
assert_eq "--execute" "${CLI_ARGS[0]}" "--execute is accepted even when not first"
assert_eq "task-1" "${CLI_ARGS[1]}" "positional args stay intact after relocating --execute"

echo "== missing workspace module artifacts fail closed =="
FIXTURE="$(mktemp -d "${TMPDIR:-/tmp}/ods-publication-cli-test.XXXXXX")"
cleanup() {
  rm -rf "$FIXTURE"
}
trap cleanup EXIT
make_workspace_fixture "$FIXTURE"

for missing in \
  "services/platform-management/target/classes/com/mtx/dataplatform/platformmanagement/publication/poc/OdsPublicationOrchestratorCli.class" \
  "platform-contracts/target/classes/com/mtx/dataplatform/contracts/poc/OdsOrderPocReadModel.class" \
  "platform-common-core/target/classes/com/mtx/dataplatform/common/CorrelationId.class" \
  "platform-observability-starter/target/classes/com/mtx/dataplatform/observability/CorrelationIdFilter.class"
do
  make_workspace_fixture "$FIXTURE"
  rm -f "$FIXTURE/$missing"
  if (
    ROOT="$FIXTURE"
    require_workspace_modules
  ); then
    fail "missing artifact should fail: $missing"
  else
    pass "missing artifact fails closed: $missing"
  fi
done

echo "== workspace modules present =="
make_workspace_fixture "$FIXTURE"
ROOT="$FIXTURE"
if require_workspace_modules; then
  pass "fixture workspace modules are accepted"
else
  fail "fixture workspace modules should be accepted"
fi

echo "== exclude internal SNAPSHOT jars and keep third-party deps =="
# Restore repository ROOT after fixture checks; classpath resolution uses the real reactor.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

RAW_CP="$(resolve_third_party_classpath)"
assert_contains "$RAW_CP" "com/mtx/dataplatform/" "raw Maven classpath still resolves internal artifacts from the local repository"
FILTERED_CP="$(filter_internal_snapshots "$RAW_CP")"
assert_not_contains "$FILTERED_CP" "com/mtx/dataplatform/" "filtered classpath excludes internal SNAPSHOT jars"
assert_contains "$FILTERED_CP" "jackson-databind-" "filtered classpath keeps jackson-databind"
assert_contains "$FILTERED_CP" "jackson-datatype-jsr310-" "filtered classpath keeps jackson-datatype-jsr310"
assert_contains "$FILTERED_CP" "java-json-canonicalization-" "filtered classpath keeps java-json-canonicalization"

FINAL_CP="$(build_cli_classpath)"
assert_contains "$FINAL_CP" "$ROOT/services/platform-management/target/classes" "final classpath includes platform-management classes"
assert_contains "$FINAL_CP" "$ROOT/platform-contracts/target/classes" "final classpath includes platform-contracts classes"
assert_contains "$FINAL_CP" "$ROOT/platform-common-core/target/classes" "final classpath includes platform-common-core classes"
assert_contains "$FINAL_CP" "$ROOT/platform-observability-starter/target/classes" "final classpath includes platform-observability-starter classes"
assert_not_contains "$FINAL_CP" "com/mtx/dataplatform/" "final classpath excludes local Maven internal SNAPSHOT jars"
assert_not_contains "$FINAL_CP" "$HOME/.m2/repository/com/mtx/dataplatform/" "final classpath excludes ~/.m2 internal SNAPSHOT jars"
assert_contains "$FINAL_CP" "jackson-databind-" "final classpath keeps third-party jackson-databind"

PREFIX="$(workspace_module_classpath)"
case "$FINAL_CP" in
  "$PREFIX":*)
    pass "workspace module outputs precede third-party dependencies"
    ;;
  *)
    fail "workspace module outputs precede third-party dependencies"
    ;;
esac

if validate_cli_classpath "$FINAL_CP"; then
  pass "final classpath validation succeeds"
else
  fail "final classpath validation succeeds"
fi

if (
  validate_cli_classpath ""
); then
  fail "empty classpath should fail"
else
  pass "empty classpath fails closed"
fi

LEAKED_CP="$FINAL_CP:$HOME/.m2/repository/com/mtx/dataplatform/platform-contracts/1.0.0-SNAPSHOT/platform-contracts-1.0.0-SNAPSHOT.jar"
if (
  validate_cli_classpath "$LEAKED_CP"
); then
  fail "classpath containing internal SNAPSHOT should fail"
else
  pass "classpath containing internal SNAPSHOT fails closed"
fi

if [[ "$FAILURES" -ne 0 ]]; then
  echo "ods-publication-orchestrate tests failed: $FAILURES" >&2
  exit 1
fi

echo "ods-publication-orchestrate tests passed"
