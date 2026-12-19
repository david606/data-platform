#!/usr/bin/env bash
# Doris ODS Order 发布编排：默认 dry-run；只有传入 --execute 才会调用写接口。
# 不在脚本中硬编码凭证或 Doris 地址；通过环境变量传入服务 URL。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

# CLI 运行时必须使用当前工作区编译产物，避免 ~/.m2 中过期的内部 SNAPSHOT。
WORKSPACE_MODULE_MARKERS=(
  "services/platform-management/target/classes|com/mtx/dataplatform/platformmanagement/publication/poc/OdsPublicationOrchestratorCli.class"
  "platform-contracts/target/classes|com/mtx/dataplatform/contracts/poc/OdsOrderPocReadModel.class"
  "platform-common-core/target/classes|com/mtx/dataplatform/common/CorrelationId.class"
  "platform-observability-starter/target/classes|com/mtx/dataplatform/observability/CorrelationIdFilter.class"
)

REQUIRED_THIRD_PARTY_MARKERS=(
  "jackson-databind-"
  "jackson-core-"
  "jackson-datatype-jsr310-"
  "java-json-canonicalization-"
)

die() {
  echo "ods-publication-orchestrate: $*" >&2
  exit 1
}

parse_orchestrate_args() {
  EXECUTE_ARGS=()
  PASS_ARGS=()
  local arg
  for arg in "$@"; do
    if [[ "$arg" == "--execute" ]]; then
      EXECUTE_ARGS+=(--execute)
    else
      PASS_ARGS+=("$arg")
    fi
  done
}

assemble_cli_args() {
  # Bash 3.2 (macOS /bin/bash) treats "${array[@]}" on an empty array as unset under nounset;
  # build one argv list so dry-run never expands an empty EXECUTE_ARGS.
  CLI_ARGS=("${PASS_ARGS[@]}")
  if [[ ${#EXECUTE_ARGS[@]} -gt 0 ]]; then
    CLI_ARGS=("${EXECUTE_ARGS[@]}" "${PASS_ARGS[@]}")
  fi
}

is_internal_snapshot_jar() {
  local entry="$1"
  case "$entry" in
    *com/mtx/dataplatform/*/1.0.0-SNAPSHOT/*.jar)
      return 0
      ;;
  esac
  return 1
}

append_classpath_entry() {
  local current="$1"
  local entry="$2"
  if [[ -z "$entry" ]]; then
    printf '%s' "$current"
    return 0
  fi
  if [[ -z "$current" ]]; then
    printf '%s' "$entry"
  else
    printf '%s' "$current:$entry"
  fi
}

workspace_module_classpath() {
  local classpath=""
  local spec
  local rel_dir
  for spec in "${WORKSPACE_MODULE_MARKERS[@]}"; do
    rel_dir="${spec%%|*}"
    classpath="$(append_classpath_entry "$classpath" "$ROOT/$rel_dir")"
  done
  printf '%s' "$classpath"
}

require_workspace_modules() {
  local spec
  local rel_dir
  local marker
  local dir
  for spec in "${WORKSPACE_MODULE_MARKERS[@]}"; do
    rel_dir="${spec%%|*}"
    marker="${spec#*|}"
    dir="$ROOT/$rel_dir"
    if [[ ! -d "$dir" ]]; then
      die "missing workspace module output directory: $dir"
    fi
    if [[ ! -f "$dir/$marker" ]]; then
      die "missing workspace module artifact: $dir/$marker"
    fi
  done
}

filter_internal_snapshots() {
  local input="$1"
  local filtered=""
  local remaining="$input"
  local entry
  while [[ -n "$remaining" ]]; do
    entry="${remaining%%:*}"
    if [[ "$remaining" == *:* ]]; then
      remaining="${remaining#*:}"
    else
      remaining=""
    fi
    if [[ -z "$entry" ]]; then
      continue
    fi
    if is_internal_snapshot_jar "$entry"; then
      continue
    fi
    filtered="$(append_classpath_entry "$filtered" "$entry")"
  done
  printf '%s' "$filtered"
}

classpath_contains_internal_snapshot() {
  local classpath="$1"
  local remaining="$classpath"
  local entry
  while [[ -n "$remaining" ]]; do
    entry="${remaining%%:*}"
    if [[ "$remaining" == *:* ]]; then
      remaining="${remaining#*:}"
    else
      remaining=""
    fi
    if is_internal_snapshot_jar "$entry"; then
      return 0
    fi
  done
  return 1
}

require_third_party_dependencies() {
  local classpath="$1"
  local marker
  local found
  for marker in "${REQUIRED_THIRD_PARTY_MARKERS[@]}"; do
    found=0
    case "$classpath" in
      *"$marker"*)
        found=1
        ;;
    esac
    if [[ "$found" -ne 1 ]]; then
      die "missing required third-party dependency matching: $marker"
    fi
  done
}

require_workspace_classpath_prefix() {
  local classpath="$1"
  local expected
  expected="$(workspace_module_classpath)"
  case "$classpath" in
    "$expected"|"$expected":*)
      ;;
    *)
      die "workspace module outputs must precede third-party dependencies"
      ;;
  esac
}

resolve_third_party_classpath() {
  local raw
  raw="$("$ROOT/mvnw" -q -f "$ROOT/pom.xml" -pl services/platform-management dependency:build-classpath -Dmdep.outputFile=/dev/stdout -DincludeScope=compile)"
  if [[ -z "$raw" ]]; then
    die "dependency:build-classpath returned an empty classpath"
  fi
  printf '%s' "$raw"
}

build_cli_classpath() {
  local third_party
  local classpath
  require_workspace_modules
  third_party="$(filter_internal_snapshots "$(resolve_third_party_classpath)")"
  require_third_party_dependencies "$third_party"
  classpath="$(append_classpath_entry "$(workspace_module_classpath)" "$third_party")"
  if [[ -z "$classpath" ]]; then
    die "final CLI classpath is empty"
  fi
  if classpath_contains_internal_snapshot "$classpath"; then
    die "internal SNAPSHOT JAR leaked into CLI classpath"
  fi
  require_workspace_classpath_prefix "$classpath"
  printf '%s' "$classpath"
}

validate_cli_classpath() {
  local classpath="$1"
  if [[ -z "$classpath" ]]; then
    die "final CLI classpath is empty"
  fi
  require_workspace_modules
  if classpath_contains_internal_snapshot "$classpath"; then
    die "internal SNAPSHOT JAR leaked into CLI classpath"
  fi
  require_third_party_dependencies "$classpath"
  require_workspace_classpath_prefix "$classpath"
}

main() {
  cd "$ROOT"

  parse_orchestrate_args "$@"
  if [[ ${#PASS_ARGS[@]} -lt 8 ]]; then
    echo "Usage: $0 [--execute] <taskId> <attemptId> <fencingToken> <acceptedEventId> \\" >&2
    echo "  <manifestSha256> <inputManifestRef> <inputManifestDigest> <pipelineId> [idempotencyKey] [correlationId]" >&2
    echo "Set TASK_CONTROL_BASE_URL and PLATFORM_MANAGEMENT_BASE_URL when services are not on localhost defaults." >&2
    exit 2
  fi

  "$ROOT/mvnw" -q -pl services/platform-management -am -DskipTests package

  local classpath
  classpath="$(build_cli_classpath)"
  validate_cli_classpath "$classpath"

  assemble_cli_args
  java -cp "$classpath" \
    com.mtx.dataplatform.platformmanagement.publication.poc.OdsPublicationOrchestratorCli \
    "${CLI_ARGS[@]}"
}

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  main "$@"
fi
