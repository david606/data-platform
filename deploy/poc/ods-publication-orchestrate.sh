#!/usr/bin/env bash
# Doris ODS Order 发布编排：默认 dry-run；只有传入 --execute 才会调用写接口。
# 不在脚本中硬编码凭证或 Doris 地址；通过环境变量传入服务 URL。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

EXECUTE_ARGS=()
PASS_ARGS=()
for arg in "$@"; do
  if [[ "$arg" == "--execute" ]]; then
    EXECUTE_ARGS+=(--execute)
  else
    PASS_ARGS+=("$arg")
  fi
done

if [[ ${#PASS_ARGS[@]} -lt 8 ]]; then
  echo "Usage: $0 [--execute] <taskId> <attemptId> <fencingToken> <acceptedEventId> \\" >&2
  echo "  <manifestSha256> <inputManifestRef> <inputManifestDigest> <pipelineId> [idempotencyKey] [correlationId]" >&2
  echo "Set TASK_CONTROL_BASE_URL and PLATFORM_MANAGEMENT_BASE_URL when services are not on localhost defaults." >&2
  exit 2
fi

"$ROOT/mvnw" -q -pl services/platform-management -DskipTests package

CP="$(cd services/platform-management && "$ROOT/mvnw" -q dependency:build-classpath -Dmdep.outputFile=/dev/stdout -DincludeScope=compile)"
# Bash 3.2 (macOS /bin/bash) treats "${array[@]}" on an empty array as unset under nounset;
# build one argv list so dry-run never expands an empty EXECUTE_ARGS.
CLI_ARGS=("${PASS_ARGS[@]}")
if [[ ${#EXECUTE_ARGS[@]} -gt 0 ]]; then
  CLI_ARGS=("${EXECUTE_ARGS[@]}" "${PASS_ARGS[@]}")
fi
java -cp "services/platform-management/target/classes:$CP" \
  com.mtx.dataplatform.platformmanagement.publication.poc.OdsPublicationOrchestratorCli \
  "${CLI_ARGS[@]}"